package com.aliyun.autowonder.auth.directory;

import com.aliyun.autowonder.auth.federation.ExternalIdentity;
import com.aliyun.autowonder.auth.federation.FederationConnectionDO;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;

import org.springframework.stereotype.Service;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Base64;
import java.util.Objects;
import java.util.UUID;

/** 目录与登录只通过受信的连接、租户和稳定主体汇合，不使用展示属性。 */
@Service
public class DirectoryLoginIdentityResolver {
    @org.springframework.beans.factory.annotation.Autowired
    private DirectoryLoginSubjectService subjectPolicies;

    @org.springframework.beans.factory.annotation.Autowired
    private DirectoryLoginSubjectDao subjects;

    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.transaction.PlatformTransactionManager transactionManager;

    private final DirectorySourceDao sources;
    private final DirectoryWriteDao dao;
    private final DirectoryLifecycleService lifecycle;

    public DirectoryLoginIdentityResolver(
            DirectorySourceDao sources,
            DirectoryWriteDao dao,
            DirectoryLifecycleService lifecycle) {
        this.sources = sources;
        this.dao = dao;
        this.lifecycle = lifecycle;
    }

    public Long resolve(ExternalIdentity identity, FederationConnectionDO connection) {
        if (identity == null
                || connection == null
                || !Objects.equals(identity.providerId(), connection.getId()))
            throw new BizException(ErrorCode.FEDERATION_IDENTITY_CONFLICT);
        var source = sources.findByConnectionId(connection.getId());
        if (source == null) return null;
        if (subjectPolicies == null || subjects == null)
            return resolveNative(source, identity, connection);
        var policy = subjectPolicies.policy(source, connection);
        if (policy == null || !Objects.equals(policy.issuer(), identity.issuer()))
            throw DirectoryLoginSubjectService.pending();
        var subject =
                subjects.identity(
                        connection.getId(),
                        DirectoryConfigurationService.digest(identity.issuer()),
                        DirectoryConfigurationService.digest(identity.subject()));
        if (subject == null) {
            if (policy.nativeIdentity()) return resolveNative(source, identity, connection);
            if (subjects.count(source.getId()) == subjects.managed(source.getId())) return null;
            throw DirectoryLoginSubjectService.pending();
        }
        if (!Objects.equals(subject.getSourceId(), source.getId())
                || !subject.getIssuer().equals(identity.issuer())
                || !subject.getSubject().equals(identity.subject()))
            throw DirectoryLoginSubjectService.conflict();
        var link = dao.link(source.getId(), subject.getUserExternalId());
        if (link == null || lifecycle.isSuspended(link.getUserId()))
            throw new BizException(ErrorCode.FEDERATION_ACCOUNT_DISABLED);
        return link.getUserId();
    }

    private Long resolveNative(
            DirectorySourceDO source,
            ExternalIdentity identity,
            FederationConnectionDO connection) {
        if (!Objects.equals(source.getSourceType(), connection.getProtocol())
                || !Objects.equals(source.getTenantScope(), identity.issuer()))
            throw DirectoryLoginSubjectService.pending();
        String externalId = directoryId(source.getSourceType(), identity.subject());
        var link = dao.link(source.getId(), externalId);
        if (link == null) {
            var object = dao.object(source.getId(), "USER", externalId);
            if (object != null && Integer.valueOf(0).equals(object.getActive()))
                throw new BizException(ErrorCode.FEDERATION_ACCOUNT_DISABLED);
            return null;
        }
        if (lifecycle.isSuspended(link.getUserId()))
            throw new BizException(ErrorCode.FEDERATION_ACCOUNT_DISABLED);
        return link.getUserId();
    }

    public <T> T inSourceTransaction(
            FederationConnectionDO connection, java.util.function.Supplier<T> action) {
        var source = sources.findByConnectionId(connection.getId());
        if (source == null) return action.get();
        var transaction =
                new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        transaction.setIsolationLevel(
                org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        return transaction.execute(
                status -> {
                    dao.lockSource(source.getId());
                    return action.get();
                });
    }

    static String directoryId(String type, String subject) {
        if (!"AD".equals(type)) return subject;
        try {
            return LdapDirectoryPullService.guid(Base64.getUrlDecoder().decode(subject));
        } catch (RuntimeException exception) {
            throw new BizException(ErrorCode.FEDERATION_IDENTITY_CONFLICT);
        }
    }

    static String loginSubject(String type, String externalId) {
        if (!"AD".equals(type)) return externalId;
        try {
            UUID guid = UUID.fromString(externalId);
            byte[] bytes = new byte[16];
            ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
            buffer.putInt((int) (guid.getMostSignificantBits() >>> 32));
            buffer.putShort((short) (guid.getMostSignificantBits() >>> 16));
            buffer.putShort((short) guid.getMostSignificantBits());
            buffer.order(ByteOrder.BIG_ENDIAN).putLong(guid.getLeastSignificantBits());
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        } catch (RuntimeException exception) {
            throw new BizException(ErrorCode.FEDERATION_IDENTITY_CONFLICT);
        }
    }
}
