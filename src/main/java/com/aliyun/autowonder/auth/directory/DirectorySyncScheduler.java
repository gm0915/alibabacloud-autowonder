package com.aliyun.autowonder.auth.directory;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Date;

/** 仅显式启用的拉取源；跨节点租约由运行服务数据库边界裁决。 */
@Component
public class DirectorySyncScheduler {
    private static final org.slf4j.Logger LOG =
            org.slf4j.LoggerFactory.getLogger(DirectorySyncScheduler.class);

    @org.springframework.beans.factory.annotation.Autowired
    private DirectoryScheduleService scheduling;

    @org.springframework.beans.factory.annotation.Autowired private DirectoryProposalDao proposals;
    private final DirectorySourceDao sources;
    private final DirectoryWriteDao writes;
    private final DirectoryConfigurationService configurations;
    private final DirectorySyncService sync;

    public DirectorySyncScheduler(
            DirectorySourceDao sources,
            DirectoryWriteDao writes,
            DirectoryConfigurationService configurations,
            DirectorySyncService sync) {
        this.sources = sources;
        this.writes = writes;
        this.configurations = configurations;
        this.sync = sync;
    }

    @Scheduled(fixedDelay = 60000, initialDelay = 60000)
    public void tick() {
        for (var source : sources.listAll()) {
            if (!Integer.valueOf(1).equals(source.getEnabled())
                    || "SCIM".equals(source.getSourceType())) continue;
            try {
                var config = writes.configuration(source.getId());
                if (config == null || !config.getVersion().equals(config.getCheckedVersion()))
                    continue;
                Object value =
                        configurations.config(config).getOrDefault("syncIntervalMinutes", 60);
                if (!(value instanceof Number number) || number.intValue() < 5) continue;
                long elapsed =
                        source.getLastSuccessfulSyncAt() == null
                                ? Long.MAX_VALUE
                                : new Date().getTime() - source.getLastSuccessfulSyncAt().getTime();
                if (proposals.openCount(source.getId()) > 0) continue;
                if (scheduling.ready(
                        source.getId(), number.intValue(), source.getLastSuccessfulSyncAt()))
                    sync.run(source.getId(), false, null);
            } catch (DirectoryLeaseUnavailableException leased) {
                // 其他节点持有来源租约属于正常并发调度，不记为业务失败。
            } catch (RuntimeException exception) {
                // 不记录秘密、人员属性或供应方响应。
                LOG.warn(
                        "Directory scheduling failed: sourceId={}, category={}",
                        source.getId(),
                        exception.getClass().getSimpleName());
            }
        }
    }
}
