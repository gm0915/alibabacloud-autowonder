package com.aliyun.autowonder.auth.directory;

import com.aliyun.autowonder.auth.directory.dto.*;
import com.aliyun.autowonder.auth.federation.FederationConnectionDao;
import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.security.crypto.SecretCrypto;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@Service
public class DirectoryConfigurationService {
    private static final Set<String> TYPES =
            Set.of("DINGTALK", "FEISHU", "WECOM", "SCIM", "LDAP", "AD");
    // 凭据有独立只写入口，白名单阻止秘密混入可回读 JSON。
    private static final Set<String> CONFIG_KEYS =
            Set.of(
                    "loginIssuer",
                    "loginSubjectPath",
                    "loginSubjectEncoding",
                    "incrementalMode",
                    "fullReconcileHours",
                    "eventReceiverId",
                    "attributePriority",
                    "appId",
                    "rootDepartmentId",
                    "userIdType",
                    "departmentIdType",
                    "authoritative",
                    "batchDisableLimit",
                    "batchDisableRatio",
                    "syncIntervalMinutes",
                    "url",
                    "bindDn",
                    "userBaseDn",
                    "groupBaseDn",
                    "organizationBaseDn",
                    "userFilter",
                    "groupFilter",
                    "organizationFilter",
                    "stableIdAttribute",
                    "groupMemberAttribute");
    @org.springframework.beans.factory.annotation.Autowired private DirectoryAuditService audits;
    @org.springframework.beans.factory.annotation.Autowired private DirectoryEventDao events;

    @org.springframework.beans.factory.annotation.Autowired
    private com.aliyun.autowonder.branding.PlatformBrandingService branding;

    @org.springframework.beans.factory.annotation.Autowired
    private DirectoryLoginSubjectDao loginSubjects;

    @org.springframework.beans.factory.annotation.Autowired private DirectoryScheduleDao schedule;
    private final DirectoryWriteDao dao;
    private final DirectorySourceService sources;
    private final FederationConnectionDao connections;
    private final SecretCrypto keys;
    private final DirectoryMappingService mappings;

    public DirectoryConfigurationService(
            DirectoryWriteDao dao,
            DirectorySourceService sources,
            FederationConnectionDao connections,
            SecretCrypto keys,
            DirectoryMappingService mappings) {
        this.dao = dao;
        this.sources = sources;
        this.connections = connections;
        this.keys = keys;
        this.mappings = mappings;
    }

    @Transactional
    public DirectorySourceVO create(CreateDirectorySourceRequest request) {
        if (request == null
                || request.getName() == null
                || request.getName().isBlank()
                || request.getName().trim().length() > 128
                || !TYPES.contains(request.getSourceType())
                || request.getTenantScope() == null
                || request.getTenantScope().isBlank()
                || request.getTenantScope().length() > 255) throw DirectoryMappingService.invalid();
        dao.lockAuthority(); // 同时串行化连接归属的检查与建立。
        if (request.getConnectionId() != null
                && (connections.findById(request.getConnectionId()) == null
                        || sources.listSourceDetails().stream()
                                .anyMatch(
                                        s ->
                                                request.getConnectionId()
                                                        .equals(s.getConnectionId()))))
            throw DirectoryMappingService.invalid();
        DirectorySourceDO source = new DirectorySourceDO();
        source.setName(request.getName().trim());
        source.setSourceType(request.getSourceType());
        source.setTenantScope(request.getTenantScope().trim());
        source.setConnectionId(request.getConnectionId());
        source.setEnabled(0);
        dao.insertSource(source);
        DirectoryConfigurationDO row = new DirectoryConfigurationDO();
        row.setSourceId(source.getId());
        row.setVersion(1L);
        row.setConfigJson("{}");
        row.setMappingsJson(JSON.toJSONString(defaultMappings(source.getSourceType())));
        dao.saveConfiguration(row);
        dao.saveConfigurationHistory(row);
        if (audits != null)
            audits.write(source.getId(), null, 1L, "SOURCE_CREATED", null, null, null, null);
        return sources.getSource(source.getId());
    }

    public Map<String, Object> current(Long sourceId) {
        var source = sources.findRequired(sourceId);
        DirectoryConfigurationDO row = required(sourceId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sourceId", sourceId);
        if (schedule != null) out.put("schedule", schedule.state(sourceId));
        if (events != null) {
            var eventCredential = events.credential(sourceId);
            out.put(
                    "eventCredentialConfigured",
                    eventCredential != null
                            && eventCredential.getTokenRef() != null
                            && !eventCredential.getTokenRef().isBlank());
        }
        if (branding != null)
            out.put(
                    "eventCallbackUrl",
                    branding.effectivePublicBaseUrl() + "/api/directory/events/" + sourceId);
        out.put("version", row.getVersion());
        out.put("checkedVersion", row.getCheckedVersion());
        out.put("config", config(row));
        if (source != null && source.getConnectionId() != null) {
            boolean associated;
            try {
                associated =
                        DirectoryLoginSubjectService.policyFor(
                                        source,
                                        connections.findById(source.getConnectionId()),
                                        config(row))
                                != null;
            } catch (RuntimeException invalid) {
                associated = false;
            }
            out.put("loginSubjectMappingConfigured", associated);
            out.put("loginSubjectMappingRequired", !associated);
        }
        out.put("mappings", rules(row));
        out.put("credentialConfigured", row.getCredentialRef() != null);
        return out;
    }

    @Transactional
    public Map<String, Object> save(Long sourceId, DirectoryConfigurationRequest request) {
        Long authority = dao.lockAuthority();
        DirectorySourceDO source = dao.lockSource(sourceId);
        if (source == null) throw DirectoryMappingService.invalid();
        DirectoryConfigurationDO row = required(sourceId);
        if (request == null || !Objects.equals(request.getExpectedVersion(), row.getVersion()))
            throw DirectoryMappingService.invalid();
        Map<String, Object> config =
                request.getConfig() == null ? config(row) : request.getConfig();
        if (!CONFIG_KEYS.containsAll(config.keySet()) || JSON.toJSONString(config).length() > 32768)
            throw DirectoryMappingService.invalid();
        if (loginSubjects != null && loginSubjects.count(sourceId) > 0)
            for (String key : List.of("loginIssuer", "loginSubjectPath", "loginSubjectEncoding"))
                if (!Objects.equals(config(row).get(key), config.get(key)))
                    throw DirectoryLoginSubjectService.conflict();
        var rules = request.getMappings() == null ? rules(row) : request.getMappings();
        if (source.getConnectionId() != null)
            DirectoryLoginSubjectService.policyFor(
                    source, connections.findById(source.getConnectionId()), config);
        rules = mappings.normalizeRules(rules);
        mappings.validate(source.getSourceType(), rules);
        if (Set.of("LDAP", "AD").contains(source.getSourceType())
                && config.get("stableIdAttribute") != null
                && !Objects.equals(
                        config.get("stableIdAttribute"),
                        source.getSourceType().equals("AD") ? "objectGUID" : "entryUUID"))
            throw DirectoryMappingService.invalid();
        if (Boolean.TRUE.equals(config.get("authoritative"))) {
            if (authority != null && !authority.equals(sourceId))
                throw DirectoryMappingService.invalid();
            dao.authority(sourceId);
        } else if (sourceId.equals(authority)) {
            // 交接不能隐式抹去已有停用依据，先完成显式接管/恢复。
            dao.authority(null);
        }
        if (Boolean.TRUE.equals(request.getClearCredential())) {
            if (request.getCredential() != null && !request.getCredential().isBlank())
                throw DirectoryMappingService.invalid();
            row.setCredentialRef(null);
        } else if (request.getCredential() != null && !request.getCredential().isBlank())
            row.setCredentialRef(keys.encrypt(request.getCredential()));
        row.setVersion(row.getVersion() + 1);
        row.setCheckedVersion(null);
        row.setConfigJson(JSON.toJSONString(config));
        row.setMappingsJson(JSON.toJSONString(rules));
        dao.saveConfiguration(row);
        dao.saveConfigurationHistory(row);
        if (loginSubjects != null) loginSubjects.version(sourceId, row.getVersion());
        if (Integer.valueOf(1).equals(source.getEnabled())) {
            source.setEnabled(0);
            sourceDaoPause(source);
        }
        if (audits != null)
            audits.write(
                    sourceId,
                    null,
                    row.getVersion(),
                    "CONFIGURATION_UPDATED",
                    null,
                    null,
                    null,
                    null);
        return current(sourceId);
    }

    private void sourceDaoPause(DirectorySourceDO source) {
        sources.updateSource(source.getId(), pause());
    }

    private UpdateDirectorySourceRequest pause() {
        var r = new UpdateDirectorySourceRequest();
        r.setEnabled(0);
        return r;
    }

    @Transactional
    public Map<String, Object> rollback(Long sourceId, Long version, Long expectedVersion) {
        DirectoryConfigurationDO old = dao.historicalConfiguration(sourceId, version);
        if (old == null) throw DirectoryMappingService.invalid();
        var request = new DirectoryConfigurationRequest();
        request.setExpectedVersion(expectedVersion);
        request.setConfig(config(old));
        request.setMappings(rules(old));
        return save(sourceId, request);
    }

    public DirectoryConfigurationDO required(Long sourceId) {
        var row = dao.configuration(sourceId);
        if (row == null) throw DirectoryMappingService.invalid();
        return row;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> config(DirectoryConfigurationDO row) {
        return (Map<String, Object>) (Map<?, ?>) JSON.parseObject(row.getConfigJson());
    }

    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> rules(DirectoryConfigurationDO row) {
        return (List<Map<String, Object>>) (List<?>) JSON.parseArray(row.getMappingsJson());
    }

    String secret(DirectoryConfigurationDO row) {
        if (row.getCredentialRef() == null) throw DirectoryMappingService.invalid();
        return keys.decrypt(row.getCredentialRef());
    }

    @Transactional
    public Map<String, Object> issueToken(Long id, String baseUrl) {
        DirectorySourceDO source = dao.lockSource(id);
        if (source == null || !"SCIM".equals(source.getSourceType()))
            throw DirectoryMappingService.invalid();
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        String hint = "****" + token.substring(token.length() - 4);
        dao.credential(id, digest(token), hint);
        // 新令牌使之前预检失效，旧令牌摘要被原子替换。
        var config = required(id);
        config.setCheckedVersion(null);
        dao.saveConfiguration(config);
        if (audits != null)
            audits.write(
                    id, null, config.getVersion(), "CREDENTIAL_ROTATED", null, null, null, null);
        return Map.of(
                "token", token, "baseUrl", baseUrl + "/api/scim/v2/" + id, "credentialHint", hint);
    }

    @Transactional
    public void revokeToken(Long id) {
        sources.findRequired(id);
        dao.lockSource(id);
        dao.credential(id, null, null);
        if (audits != null)
            audits.write(
                    id,
                    null,
                    required(id).getVersion(),
                    "CREDENTIAL_REVOKED",
                    null,
                    null,
                    null,
                    null);
    }

    static String digest(String value) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public List<Map<String, Object>> defaultMappings(String type) {
        String id =
                switch (type) {
                    case "DINGTALK", "WECOM" -> "userid";
                    case "FEISHU" -> "user_id";
                    case "LDAP" -> "entryUUID";
                    case "AD" -> "objectGUID";
                    default -> "id";
                };
        List<Map<String, Object>> rules = new ArrayList<>();
        rules.add(
                Map.of(
                        "target",
                        "externalId",
                        "sourcePath",
                        id,
                        "transform",
                        "NONE",
                        "emptyPolicy",
                        "REJECT"));
        String name =
                switch (type) {
                    case "SCIM" -> "name.formatted";
                    case "LDAP", "AD" -> "displayName";
                    default -> "name";
                };
        rules.add(
                Map.of(
                        "target",
                        "nickname",
                        "sourcePath",
                        name,
                        "transform",
                        "TRIM",
                        "emptyPolicy",
                        "KEEP"));
        rules.add(
                Map.of(
                        "target",
                        "email",
                        "sourcePath",
                        switch (type) {
                            case "SCIM" -> "emails[type eq \"work\"].value";
                            case "LDAP", "AD" -> "mail";
                            default -> "email";
                        },
                        "transform",
                        "TRIM",
                        "emptyPolicy",
                        "KEEP"));
        rules.add(
                Map.of(
                        "target",
                        "phone",
                        "sourcePath",
                        switch (type) {
                            case "SCIM" -> "phoneNumbers[primary].value";
                            case "LDAP", "AD" -> "telephoneNumber";
                            default -> "mobile";
                        },
                        "transform",
                        "TRIM",
                        "emptyPolicy",
                        "KEEP"));
        if (Set.of("DINGTALK", "FEISHU", "WECOM").contains(type))
            rules.add(
                    Map.of(
                            "target",
                            "departmentIds",
                            "sourcePath",
                            switch (type) {
                                case "FEISHU" -> "department_ids";
                                case "WECOM" -> "department";
                                default -> "dept_id_list";
                            },
                            "transform",
                            "NONE",
                            "emptyPolicy",
                            "KEEP"));
        rules.add(
                Map.of(
                        "target",
                        "managerId",
                        "sourcePath",
                        switch (type) {
                            case "DINGTALK" -> "manager_userid";
                            case "FEISHU" -> "leader_user_id";
                            case "WECOM" -> "direct_leader";
                            case "SCIM" -> ScimService.ENTERPRISE + ":manager.value";
                            default -> "managerId";
                        },
                        "transform",
                        "NONE",
                        "emptyPolicy",
                        "KEEP"));
        if (Set.of("DINGTALK", "WECOM").contains(type))
            rules.add(
                    Map.of(
                            "target",
                            "primaryDepartmentId",
                            "sourcePath",
                            type.equals("DINGTALK") ? "main_dept_id" : "main_department",
                            "transform",
                            "NONE",
                            "emptyPolicy",
                            "KEEP"));
        return rules;
    }
}
