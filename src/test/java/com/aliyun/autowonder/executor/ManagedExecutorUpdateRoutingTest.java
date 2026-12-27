package com.aliyun.autowonder.executor;

import static org.mockito.Mockito.*;

import com.aliyun.autowonder.branding.PlatformBrandingService;
import com.aliyun.autowonder.json.JSONObject;
import com.aliyun.autowonder.redis.RedisManager;
import com.aliyun.autowonder.runtimeinstance.RuntimeInstanceOperationService;
import com.aliyun.autowonder.websocket.*;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.*;

class ManagedExecutorUpdateRoutingTest {
    @Test
    void everyEntryUsesPersistedManagedModeAndNeverSendsLegacyUpgrade() {
        var dao = mock(ExecutorDao.class);
        var tasks = mock(ExecutorUpdateTaskDao.class);
        var registry = mock(ExecutorRegistry.class);
        var presence = mock(PresenceManager.class);
        var operations = mock(RuntimeInstanceOperationService.class);
        var branding = mock(PlatformBrandingService.class);
        when(branding.recommendedRuntimeVersion()).thenReturn("1.2.3");
        var row = new ExecutorDO();
        row.setId(11L);
        row.setTenantId(7L);
        row.setRuntimeInstanceId(21L);
        row.setManagementMode("managed");
        when(dao.findById(11L)).thenReturn(row);
        when(dao.listAll(eq(7L), any())).thenReturn(List.of(row));
        var identity = new ExecutorDO(); identity.setId(row.getId());
        when(dao.listForVersionScan()).thenReturn(List.of(identity));
        when(dao.listForManagementScan(0, 200)).thenReturn(List.of(row));
        var service =
                new ExecutorUpdateService(
                        dao,
                        tasks,
                        registry,
                        presence,
                        mock(RedisManager.class),
                        mock(SessionRegistry.class),
                        branding,
                        false);
        ReflectionTestUtils.setField(service, "runtimeOperations", operations);
        service.updateOne(11, 7, 1L);
        service.updateAll(7, List.of(), 1L);
        var session = mock(ExecutorSession.class);
        when(session.getExecutorId()).thenReturn(11L);
        when(session.getTenantId()).thenReturn(7L);
        var heartbeat = new JSONObject();
        heartbeat.put("version", "1.0.0");
        service.onHeartbeat(session, heartbeat);
        service.onUpgradeResult(session, new JSONObject());
        service.scanAndDeliver();
        verify(operations, times(2)).requestUpgradeForBinding(row, null);
        verify(operations, times(2)).requestAutomaticUpgradeForBinding(row);
        ReflectionTestUtils.setField(service, "managedAutoUpdateEnabled", false);
        service.onHeartbeat(session, heartbeat);
        service.scanAndDeliver();
        verify(operations, times(2)).requestAutomaticUpgradeForBinding(row);
        verify(tasks, never()).insert(any());
        verify(tasks, never()).findActiveByExecutor(anyLong(), anyLong());
        verify(presence, never()).recordVersion(anyLong(), anyString());
    }

    @Test
    void unavailableManagedEntryDoesNotAbortLegacyEntriesInMixedBatch() {
        var dao = mock(ExecutorDao.class);
        var tasks = mock(ExecutorUpdateTaskDao.class);
        var operations = mock(RuntimeInstanceOperationService.class);
        var branding = mock(PlatformBrandingService.class);
        when(branding.recommendedRuntimeVersion()).thenReturn("1.2.3");
        var managed = new ExecutorDO();
        managed.setId(11L);
        managed.setTenantId(7L);
        managed.setManagementMode("managed");
        managed.setRuntimeInstanceId(21L);
        var legacy = new ExecutorDO();
        legacy.setId(12L);
        legacy.setTenantId(7L);
        legacy.setManagementMode(null);
        when(dao.listAll(eq(7L), any())).thenReturn(List.of(managed, legacy));
        when(operations.requestUpgradeForBinding(managed, null))
                .thenThrow(
                        new com.aliyun.autowonder.runtimeinstance.ManagedCompatibilityGate
                                .Unavailable("disabled"));
        var service =
                new ExecutorUpdateService(
                        dao,
                        tasks,
                        mock(ExecutorRegistry.class),
                        mock(PresenceManager.class),
                        mock(RedisManager.class),
                        mock(SessionRegistry.class),
                        branding,
                        true);
        ReflectionTestUtils.setField(service, "runtimeOperations", operations);
        var result = service.updateAll(7, List.of(), 1L);
        org.junit.jupiter.api.Assertions.assertEquals(1, result.getScheduled());
        org.junit.jupiter.api.Assertions.assertEquals(1, result.getSkipped().size());
        verify(tasks).insert(argThat(row -> row.getExecutorId() == 12));
    }

    @Test
    void staleLegacyUpgradeForManagedBindingDoesNotStarveTheBoundedSweep() {
        var dao = mock(ExecutorDao.class);
        var tasks = mock(ExecutorUpdateTaskDao.class);
        var branding = mock(PlatformBrandingService.class);
        var managed = new ExecutorDO();
        managed.setId(11L);
        managed.setTenantId(7L);
        managed.setManagementMode("managed");
        var legacy = new ExecutorDO();
        legacy.setId(12L);
        legacy.setTenantId(7L);
        when(dao.findById(11L)).thenReturn(managed);
        when(dao.findById(12L)).thenReturn(legacy);
        var old = new ExecutorUpdateTaskDO();
        old.setId(21L);
        old.setTenantId(7L);
        old.setExecutorId(11L);
        var next = new ExecutorUpdateTaskDO();
        next.setId(22L);
        next.setTenantId(7L);
        next.setExecutorId(12L);
        when(tasks.listDeliverable(any(), anyInt())).thenReturn(List.of(old, next));
        var service =
                new ExecutorUpdateService(
                        dao,
                        tasks,
                        mock(ExecutorRegistry.class),
                        mock(PresenceManager.class),
                        mock(RedisManager.class),
                        mock(SessionRegistry.class),
                        branding,
                        false);
        service.scanAndDeliver();
        verify(tasks).postpone(eq(21L), any());
        verify(tasks).postpone(eq(22L), any());
        verify(tasks, never()).recordFailure(anyLong(), any(), any(), any());
        verify(tasks, never()).markDelivered(anyLong(), any(), any());
    }
}
