package com.aliyun.autowonder.dispatch.autopilot;

import com.aliyun.autowonder.dispatch.autopilot.AutopilotModels.Config;
import com.aliyun.autowonder.redis.RedisManager;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/**
 * Multi-node safe background scheduler that drives all workspaces with Autopilot enabled.
 */
@Component
@RequiredArgsConstructor
public class AutopilotScheduler {

    private static final Logger log = LoggerFactory.getLogger(AutopilotScheduler.class);
    private static final String LOCK_PREFIX = "autopilot:workspace-tick:";
    private static final long LOCK_TTL_MS = 90_000L;

    private final AutopilotStore store;
    private final AutopilotService service;
    private final RedisManager redisManager;

    @Scheduled(fixedDelayString = "${autowonder.autopilot.scan-ms:10000}",
            initialDelayString = "${autowonder.autopilot.initial-delay-ms:15000}")
    public void pollEnabledWorkspaces() {
        if (!store.isReady()) {
            return;
        }
        List<Config> enabled = store.listEnabledConfigs();
        if (enabled.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        for (Config cfg : enabled) {
            if (cfg.lastTickAt() != null) {
                long elapsedMs = now - cfg.lastTickAt().getTime();
                long intervalMs = Math.max(10L, cfg.pollIntervalSeconds()) * 1000L;
                if (elapsedMs < intervalMs) {
                    continue;
                }
            }
            runWorkspaceWithLock(cfg.tenantId());
        }
    }

    private void runWorkspaceWithLock(long tenantId) {
        String lockKey = LOCK_PREFIX + tenantId;
        String lockOwner = UUID.randomUUID().toString();
        if (!redisManager.tryAcquireLock(lockKey, lockOwner, LOCK_TTL_MS)) {
            return;
        }
        try {
            service.runTick(tenantId, null, "scheduled", true);
        } catch (Exception ex) {
            log.error("Autopilot scheduled tick failed tenant={}", tenantId, ex);
        } finally {
            redisManager.releaseLock(lockKey, lockOwner);
        }
    }
}
