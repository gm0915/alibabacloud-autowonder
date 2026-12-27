package com.aliyun.autowonder.dispatch.autopilot;

import com.aliyun.autowonder.dispatch.autopilot.AutopilotModels.Config;
import com.aliyun.autowonder.redis.RedisManager;
import org.junit.jupiter.api.Test;

import java.util.Date;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

class AutopilotSchedulerTest {

    private final AutopilotStore store = mock(AutopilotStore.class);
    private final AutopilotService service = mock(AutopilotService.class);
    private final RedisManager redisManager = mock(RedisManager.class);
    private final AutopilotScheduler scheduler = new AutopilotScheduler(store, service, redisManager);

    @Test
    void skipsWhenStoreNotReadyOrNoEnabledWorkspaces() {
        when(store.isReady()).thenReturn(false);
        scheduler.pollEnabledWorkspaces();
        verifyNoInteractions(service, redisManager);

        when(store.isReady()).thenReturn(true);
        when(store.listEnabledConfigs()).thenReturn(List.of());
        scheduler.pollEnabledWorkspaces();
        verifyNoInteractions(service, redisManager);
    }

    @Test
    void skipsWorkspaceWithinPollInterval() {
        when(store.isReady()).thenReturn(true);
        Config recent = new Config(10015L, true, AutopilotModels.MODE_LIVE, 30, 3, 180, 3,
                true, 3, List.of(), List.of(), ScopeConfigHelper.defaultScope(),
                null, null, new Date(), null);
        when(store.listEnabledConfigs()).thenReturn(List.of(recent));

        scheduler.pollEnabledWorkspaces();

        verifyNoInteractions(service, redisManager);
    }

    @Test
    void runsDueWorkspaceUnderLockAndReleasesLock() {
        when(store.isReady()).thenReturn(true);
        Config dueNullTick = Config.defaultFor(10015L);
        Config dueOldTick = new Config(10016L, true, AutopilotModels.MODE_LIVE, 20, 3, 180, 3,
                true, 3, List.of(), List.of(), ScopeConfigHelper.defaultScope(),
                null, null, new Date(System.currentTimeMillis() - 120_000L), null);
        when(store.listEnabledConfigs()).thenReturn(List.of(dueNullTick, dueOldTick));
        when(redisManager.tryAcquireLock(anyString(), anyString(), eq(90_000L))).thenReturn(true);

        scheduler.pollEnabledWorkspaces();

        verify(service).runTick(eq(10015L), isNull(), eq("scheduled"), eq(true));
        verify(service).runTick(eq(10016L), isNull(), eq("scheduled"), eq(true));
        verify(redisManager, times(2)).releaseLock(anyString(), anyString());
    }

    @Test
    void skipsLockedWorkspaceAndSwallowsTickFailureAfterReleasingLock() {
        when(store.isReady()).thenReturn(true);
        when(store.listEnabledConfigs()).thenReturn(List.of(
                Config.defaultFor(10015L), Config.defaultFor(10016L)));
        when(redisManager.tryAcquireLock(anyString(), anyString(), eq(90_000L)))
                .thenReturn(false, true);
        when(service.runTick(eq(10016L), isNull(), eq("scheduled"), anyBoolean()))
                .thenThrow(new IllegalStateException("boom"));

        scheduler.pollEnabledWorkspaces();

        verify(service, never()).runTick(eq(10015L), isNull(), eq("scheduled"), anyBoolean());
        verify(service).runTick(eq(10016L), isNull(), eq("scheduled"), eq(true));
        verify(redisManager, times(1)).releaseLock(anyString(), anyString());
    }

    private static final class ScopeConfigHelper {
        static AutopilotModels.ScopeConfig defaultScope() {
            return AutopilotModels.ScopeConfig.defaultScope();
        }
    }
}
