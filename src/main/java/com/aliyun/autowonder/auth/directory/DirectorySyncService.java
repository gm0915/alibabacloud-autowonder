package com.aliyun.autowonder.auth.directory;

import com.aliyun.autowonder.json.JSON;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

@Service
public class DirectorySyncService {
    @org.springframework.beans.factory.annotation.Autowired private DirectoryProposalDao proposals;
    @org.springframework.beans.factory.annotation.Autowired private DirectoryAuditService audits;
    @org.springframework.beans.factory.annotation.Autowired private DirectorySchemaService schemas;
    @org.springframework.beans.factory.annotation.Autowired private DirectoryPageStore pages;

    @org.springframework.beans.factory.annotation.Autowired
    private DirectoryLoginSubjectService loginSubjects;

    @org.springframework.beans.factory.annotation.Autowired
    private DirectoryScheduleService scheduling;

    private final DirectorySourceService sources;
    private final DirectoryConfigurationService configs;
    private final DirectoryWriteDao dao;
    private final NativeDirectoryPullService nativePull;
    private final LdapDirectoryPullService ldapPull;
    private final DirectoryPublishService publisher;
    private final TransactionTemplate transaction;

    public DirectorySyncService(
            DirectorySourceService sources,
            DirectoryConfigurationService configs,
            DirectoryWriteDao dao,
            NativeDirectoryPullService nativePull,
            LdapDirectoryPullService ldapPull,
            DirectoryPublishService publisher,
            PlatformTransactionManager manager) {
        this.sources = sources;
        this.configs = configs;
        this.dao = dao;
        this.nativePull = nativePull;
        this.ldapPull = ldapPull;
        this.publisher = publisher;
        this.transaction = new TransactionTemplate(manager);
    }

    public Map<String, Object> check(Long id) {
        var source = sources.findRequired(id);
        var config = configs.required(id);
        Map<String, Object> result;
        Map<String, Object> metadata;
        if ("SCIM".equals(source.getSourceType())) {
            if (source.getCredentialHash() == null) throw DirectoryMappingService.invalid();
            metadata = schemas.inspect(source, config, null);
            result =
                    Map.of(
                            "version",
                            config.getVersion(),
                            "status",
                            "SUCCEEDED",
                            "objects",
                            0,
                            "users",
                            0,
                            "organizations",
                            0);
        } else {
            var pulled = pull(source, config);
            publisher.publish(id, config.getVersion(), pulled, true);
            metadata = schemas.inspect(source, config, pulled);
            result =
                    Map.of(
                            "version",
                            config.getVersion(),
                            "status",
                            "SUCCEEDED",
                            "objects",
                            pulled.objects().size(),
                            "users",
                            pulled.users().size(),
                            "organizations",
                            pulled.objects().stream()
                                    .filter(o -> "ORG".equals(o.getObjectType()))
                                    .count());
        }
        transaction.executeWithoutResult(
                status -> {
                    dao.lockSource(id);
                    var current = configs.required(id);
                    if (!Objects.equals(current.getVersion(), config.getVersion()))
                        throw DirectoryMappingService.invalid();
                    loginSubjects.reindex(id);
                    schemas.cache(id, current.getVersion(), metadata);
                    current.setCheckedVersion(current.getVersion());
                    dao.saveConfiguration(current);
                });
        return result;
    }

    public DirectoryRunDO run(Long id, boolean preview, Long operator) {
        var source = sources.findRequired(id);
        var config = configs.required(id);
        if ("SCIM".equals(source.getSourceType())) throw DirectoryMappingService.invalid();
        if (!preview && !Integer.valueOf(1).equals(source.getEnabled()))
            throw DirectoryMappingService.invalid();
        if (!preview && proposals.openCount(id) > 0) {
            var previous = dao.runs(id);
            if (!previous.isEmpty()) return previous.getFirst();
            var blocked = new DirectoryRunDO();
            blocked.setSourceId(id);
            blocked.setMode("FULL");
            blocked.setStatus("PENDING_REVIEW");
            blocked.setStartedAt(new Date());
            blocked.setCreatedBy(operator);
            dao.insertRun(blocked);
            blocked.setFinishedAt(new Date());
            blocked.setStatsJson(JSON.toJSONString(Map.of("category", "PENDING_REVIEW")));
            dao.finishRun(blocked);
            return blocked;
        }
        if (!preview && scheduling.nextRetry(id) != null) {
            var previous = dao.runs(id);
            if (!previous.isEmpty()) return previous.getFirst();
            throw DirectoryMappingService.invalid();
        }
        long retryAfter = 0;
        String owner = UUID.randomUUID().toString();
        transaction.executeWithoutResult(
                status -> {
                    dao.lockSource(id);
                    dao.ensureLease(id);
                    if (dao.claimLease(id, owner) != 1)
                        throw new DirectoryLeaseUnavailableException();
                });
        String generation = pages.begin(id, config.getVersion());
        var run = new DirectoryRunDO();
        run.setSourceId(id);
        run.setMode(preview ? "PREVIEW" : "FULL");
        run.setStatus("RUNNING");
        run.setStartedAt(new Date());
        run.setCreatedBy(operator);
        dao.insertRun(run);
        try {
            DirectoryAuditService.run(run.getId());
            DirectoryPageStore.activate(id, generation);
            Map<String, Object> result =
                    publisher.publishLeased(
                            id, config.getVersion(), pull(source, config), preview, owner);
            run.setStatus(result.get("status").toString());
            run.setStatsJson(JSON.toJSONString(result));
        } catch (RuntimeException exception) {
            run.setStatus("FAILED");
            if (exception instanceof DirectoryUpstreamException upstream)
                retryAfter = upstream.retryAfterSeconds();
            if (exception instanceof DirectoryUpstreamException upstream
                    && java.util.Set.of("CREDENTIAL_REJECTED", "PERMISSION_DENIED")
                            .contains(upstream.category())) {
                var paused =
                        new com.aliyun.autowonder.auth.directory.dto.UpdateDirectorySourceRequest();
                paused.setEnabled(0);
                sources.updateSource(id, paused);
            }
            run.setStatsJson(
                    JSON.toJSONString(
                            Map.of(
                                    "category",
                                    exception instanceof DirectoryUpstreamException upstream
                                            ? upstream.category()
                                            : "DIRECTORY_READ_OR_PUBLISH_FAILED",
                                    "version",
                                    config.getVersion())));
        }
        DirectoryAuditService.run(null);
        DirectoryPageStore.clearContext();
        if (!"FAILED".equals(run.getStatus())) pages.complete(id, generation);
        dao.releaseLease(id, owner);
        run.setFinishedAt(new Date());
        dao.finishRun(run);
        DirectoryAuditService.run(run.getId());
        try {
            if (audits != null)
                audits.write(
                        id,
                        null,
                        config.getVersion(),
                        "RUN_FINISHED",
                        null,
                        null,
                        null,
                        run.getStatus());
        } finally {
            DirectoryAuditService.run(null);
        }
        if (!preview) {
            Object interval = configs.config(config).getOrDefault("syncIntervalMinutes", 60);
            scheduling.completed(
                    id,
                    run.getStatus(),
                    interval instanceof Number n ? n.intValue() : 60,
                    retryAfter);
        }
        return run;
    }

    public List<DirectoryProposalDO> proposals(Long id) {
        sources.findRequired(id);
        return proposals.list(id);
    }

    public Map<String, Object> approve(Long id, String proposalId, Long operator) {
        var proposal = proposals.find(id, proposalId);
        if (proposal == null || !"PENDING_REVIEW".equals(proposal.getStatus()))
            throw DirectoryMappingService.invalid();
        return publisher.approve(
                id, proposalId, pull(sources.findRequired(id), configs.required(id)), operator);
    }

    public List<DirectoryRunDO> runs(Long id) {
        sources.findRequired(id);
        return dao.runs(id);
    }

    private DirectoryPullResult pull(DirectorySourceDO source, DirectoryConfigurationDO row) {
        var c = configs.config(row);
        String secret = configs.secret(row);
        return Set.of("LDAP", "AD").contains(source.getSourceType())
                ? ldapPull.pull(source, c, secret)
                : nativePull.pull(source, c, secret);
    }
}
