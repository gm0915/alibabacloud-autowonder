package com.aliyun.autowonder.insights.participation;

import com.aliyun.autowonder.workspace.WorkspaceDO;
import com.aliyun.autowonder.workspace.WorkspaceDao;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

@Component
public class HumanAgentParticipationSnapshotScheduler implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(HumanAgentParticipationSnapshotScheduler.class);

    // One nightly batch, independent of the bounded on-demand queue. Never queue a second night.
    private final ThreadPoolExecutor nightly = new ThreadPoolExecutor(0, 1, 60, TimeUnit.SECONDS,
            new SynchronousQueue<>(), Thread.ofPlatform().daemon().name("participation-nightly").factory());

    private final WorkspaceDao workspaceDao;
    private final HumanAgentParticipationRefreshService refreshService;
    private final HumanAgentParticipationProperties properties;

    public HumanAgentParticipationSnapshotScheduler(WorkspaceDao workspaceDao,
                                                     HumanAgentParticipationRefreshService refreshService,
                                                     HumanAgentParticipationProperties properties) {
        this.workspaceDao = workspaceDao;
        this.refreshService = refreshService;
        this.properties = properties;
    }

    @Scheduled(cron = "${autowonder.insights.human-agent.cron:0 0 3 * * *}",
               zone = "${autowonder.insights.human-agent.timezone:Asia/Shanghai}")
    public void nightlyRebuild() {
        List<WorkspaceDO> tenants = workspaceDao.listActive();
        nightly.execute(() -> refreshAll(tenants));
    }

    private void refreshAll(List<WorkspaceDO> tenants) {
        log.info("Participation nightly rebuild starting tenants={}", tenants.size());
        for (WorkspaceDO tenant : tenants) {
            if (Thread.currentThread().isInterrupted()) return;
            try {
                long tenantId = tenant.getId();
                ZoneId zone = refreshService.zoneFor(tenantId);
                LocalDate dataThrough = LocalDate.now(zone).minusDays(1);
                // Reuse the synchronous refresh and its existing per-workspace Redis lock.
                refreshService.refresh(tenantId, dataThrough);
            } catch (RuntimeException failure) {
                log.warn("Nightly participation refresh failed tenantId={}", tenant.getId(), failure);
            }
        }
    }

    @Override
    public void destroy() {
        nightly.shutdownNow();
    }
}
