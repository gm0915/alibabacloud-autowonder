package com.aliyun.autowonder.auth.directory;

import com.aliyun.autowonder.auth.federation.FederatedIdentityDao;
import com.aliyun.autowonder.auth.federation.FederationConnectionDO;
import com.aliyun.autowonder.auth.federation.FederationConnectionDao;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.json.JSON;

import org.springframework.stereotype.Service;

import java.util.*;

@Service
public class DirectoryLoginSubjectService {
    static final String EXTENSION =
            "urn:autowonder:params:scim:schemas:extension:identity:2.0:User";

    record Policy(
            Long connectionId,
            String issuer,
            String path,
            String encoding,
            boolean nativeIdentity) {}

    private final DirectoryLoginSubjectDao dao;
    private final DirectoryConfigurationService configs;
    private final FederationConnectionDao connections;
    private final FederatedIdentityDao identities;
    private final DirectoryWriteDao writes;
    private final DirectoryMappingService mappings;
    private final DirectoryObjectDao objects;
    private final DirectoryReferenceDao references;

    public DirectoryLoginSubjectService(
            DirectoryLoginSubjectDao dao,
            DirectoryConfigurationService configs,
            FederationConnectionDao connections,
            FederatedIdentityDao identities,
            DirectoryWriteDao writes,
            DirectoryMappingService mappings,
            DirectoryObjectDao objects,
            DirectoryReferenceDao references) {
        this.dao = dao;
        this.configs = configs;
        this.connections = connections;
        this.identities = identities;
        this.writes = writes;
        this.mappings = mappings;
        this.objects = objects;
        this.references = references;
    }

    Policy policy(DirectorySourceDO source, FederationConnectionDO connection) {
        return policyFor(source, connection, configs.config(configs.required(source.getId())));
    }

    static Policy policyFor(
            DirectorySourceDO source,
            FederationConnectionDO connection,
            Map<String, Object> config) {
        if (connection == null) return null;
        String path = DirectoryMappingService.text(config.get("loginSubjectPath")),
                issuer = DirectoryMappingService.text(config.get("loginIssuer")),
                encoding =
                        DirectoryMappingService.text(
                                config.getOrDefault("loginSubjectEncoding", "NONE"));
        boolean nativeIdentity = Objects.equals(source.getSourceType(), connection.getProtocol());
        boolean implicitNative = path == null && nativeIdentity;
        String expectedIssuer = connection.getIssuer();
        if ("FEISHU".equals(connection.getProtocol())
                && "open_id".equals(connection.getSubjectClaim()))
            expectedIssuer = expectedIssuer + ":app:" + connection.getClientId();
        if (path == null
                && nativeIdentity
                && Objects.equals(source.getTenantScope(), expectedIssuer)) {
            path =
                    switch (source.getSourceType()) {
                        case "DINGTALK", "WECOM" -> "userid";
                        case "FEISHU" -> "user_id";
                        case "LDAP" -> "entryUUID";
                        case "AD" -> "objectGUID";
                        default -> null;
                    };
            issuer = expectedIssuer;
            if ("AD".equals(source.getSourceType())) encoding = "AD_GUID_BASE64URL";
        }
        if (path == null || issuer == null || !issuer.equals(expectedIssuer)) return null;
        Set<String> allowed =
                switch (source.getSourceType()) {
                    case "SCIM" -> Set.of("externalId", EXTENSION + ":stableSubject");
                    case "LDAP" -> Set.of("entryUUID");
                    case "AD" -> Set.of("objectGUID");
                    case "DINGTALK", "WECOM" -> Set.of("userid");
                    case "FEISHU" -> Set.of("user_id", "open_id");
                    default -> Set.of();
                };
        if (!allowed.contains(path)
                || !Set.of("NONE", "AD_GUID_BASE64URL", "AD_GUID_BASE64", "AD_GUID_TEXT_UPPERCASE")
                        .contains(encoding)
                || !"AD".equals(source.getSourceType()) && !"NONE".equals(encoding))
            throw DirectoryMappingService.invalid();
        if ("FEISHU".equals(source.getSourceType())
                && "open_id".equals(path)
                && !Objects.equals(config.get("appId"), connection.getClientId()))
            throw DirectoryMappingService.invalid();
        return new Policy(connection.getId(), issuer, path, encoding, implicitNative);
    }

    DirectoryLoginSubjectDO prepare(DirectorySourceDO source, DirectoryObjectDO object) {
        if (source.getConnectionId() == null) return null;
        var connection = connections.findById(source.getConnectionId());
        if (connection == null) throw pending();
        var policy = policy(source, connection);
        if (policy == null) return null;
        var raw = NativeDirectoryPullService.map(JSON.parseObject(object.getAttributesJson()));
        Object value = mappings.readValue(raw, policy.path());
        if (value == null) {
            references.unresolved(
                    source.getId(),
                    object.getExternalId(),
                    policy.path(),
                    "LOGIN_SUBJECT",
                    configs.required(source.getId()).getVersion());
            return null;
        }
        if (!(value instanceof String subject) || subject.isBlank() || subject.length() > 1024)
            throw DirectoryMappingService.invalid();
        subject = encode(source.getSourceType(), subject, policy.encoding());
        var existing = dao.object(source.getId(), object.getExternalId());
        if (existing != null
                && (!existing.getSubject().equals(subject)
                        || !existing.getIssuer().equals(policy.issuer())
                        || !existing.getConnectionId().equals(policy.connectionId())))
            throw conflict();
        var identity = identities.findBinding(policy.connectionId(), policy.issuer(), subject);
        var link = writes.link(source.getId(), object.getExternalId());
        if (identity != null
                && link != null
                && !Objects.equals(identity.getUserId(), link.getUserId())) throw conflict();
        if (existing != null) return existing;
        var row = new DirectoryLoginSubjectDO();
        row.setSourceId(source.getId());
        row.setConnectionId(policy.connectionId());
        row.setIssuer(policy.issuer());
        row.setIssuerHash(DirectoryConfigurationService.digest(policy.issuer()));
        row.setSubject(subject);
        row.setSubjectHash(DirectoryConfigurationService.digest(subject));
        row.setUserExternalId(object.getExternalId());
        row.setConfigVersion(configs.required(source.getId()).getVersion());
        try {
            dao.insert(row);
        } catch (org.springframework.dao.DuplicateKeyException duplicate) {
            throw conflict();
        }
        return row;
    }

    @org.springframework.transaction.annotation.Transactional
    public void reindex(Long sourceId) {
        var source = writes.lockSource(sourceId);
        if (source == null) throw DirectoryMappingService.invalid();
        for (var object : objects.listBySource(sourceId))
            if ("USER".equals(object.getObjectType())) prepare(source, object);
    }

    static String encode(String type, String value, String encoding) {
        if (encoding.equals("NONE")) return value;
        if (!type.equals("AD")) throw DirectoryMappingService.invalid();
        String url = DirectoryLoginIdentityResolver.loginSubject(type, value);
        return switch (encoding) {
            case "AD_GUID_BASE64URL" -> url;
            case "AD_GUID_BASE64" ->
                    Base64.getEncoder().encodeToString(Base64.getUrlDecoder().decode(url));
            case "AD_GUID_TEXT_UPPERCASE" -> value.toUpperCase(Locale.ROOT);
            default -> throw DirectoryMappingService.invalid();
        };
    }

    static BizException pending() {
        return BizException.keyed(
                ErrorCode.FEDERATION_CONFIG_INVALID,
                "directory.login_subject_link_required",
                null,
                "Directory login subject association requires administrator evidence");
    }

    static BizException conflict() {
        return BizException.keyed(
                ErrorCode.FEDERATION_IDENTITY_CONFLICT,
                "directory.login_subject_conflict",
                null,
                "Directory login subject association conflicts with an existing account");
    }
}
