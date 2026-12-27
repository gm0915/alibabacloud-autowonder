package com.aliyun.autowonder.executor;

import com.aliyun.autowonder.runtimeinstance.RuntimeInstanceDO;
import com.aliyun.autowonder.runtimeinstance.RuntimeInstanceDao;
import com.aliyun.autowonder.websocket.PresenceManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ManagedExecutorAvailabilityTest {

    RuntimeInstanceDao runtimeInstances;
    PresenceManager presence;
    ManagedExecutorAvailability availability;

    @BeforeEach
    void setUp() {
        runtimeInstances = mock(RuntimeInstanceDao.class);
        presence = mock(PresenceManager.class);
        availability = new ManagedExecutorAvailability(runtimeInstances, presence);
    }

    private static ExecutorDO executor(long id, String mode, Long runtimeInstanceId) {
        ExecutorDO row = new ExecutorDO();
        row.setId(id);
        row.setTenantId(100L);
        row.setManagementMode(mode);
        row.setRuntimeInstanceId(runtimeInstanceId);
        return row;
    }

    private static RuntimeInstanceDO instance(long id, String lifecycle, String admission) {
        RuntimeInstanceDO row = new RuntimeInstanceDO();
        row.setId(id);
        row.setTenantId(100L);
        row.setLifecycleState(lifecycle);
        row.setAdmissionState(admission);
        return row;
    }

    @Test
    void evaluate_isDispatchableOnlyWhenRuntimeIsReadyOpenAndManagerOnline() {
        ExecutorDO managed = executor(1L, "managed", 11L);
        when(runtimeInstances.listByIds(100L, Set.of(11L)))
                .thenReturn(List.of(instance(11L, "READY", "OPEN")));
        when(presence.runtimeManagersOnline(100L, Set.of(11L))).thenReturn(Map.of(11L, true));

        ManagedExecutorAvailability.Availability status = availability.evaluate(100L, List.of(managed)).get(1L);

        assertTrue(status.dispatchable());
        assertNull(status.unavailableReason());
        assertEquals(Boolean.TRUE, status.runtimeManagerOnline());
        assertEquals("READY", status.runtimeLifecycleState());
        assertEquals("OPEN", status.runtimeAdmissionState());
    }

    @Test
    void evaluate_reportsManagerOffline() {
        ExecutorDO managed = executor(1L, "managed", 11L);
        when(runtimeInstances.listByIds(100L, Set.of(11L)))
                .thenReturn(List.of(instance(11L, "READY", "OPEN")));
        when(presence.runtimeManagersOnline(100L, Set.of(11L))).thenReturn(Map.of(11L, false));

        ManagedExecutorAvailability.Availability status = availability.evaluate(100L, List.of(managed)).get(1L);

        assertFalse(status.dispatchable());
        assertEquals(ManagedExecutorAvailability.REASON_RUNTIME_MANAGER_OFFLINE, status.unavailableReason());
        assertEquals(Boolean.FALSE, status.runtimeManagerOnline());
    }

    @Test
    void evaluate_reportsLifecycleNotReady() {
        ExecutorDO managed = executor(1L, "managed", 11L);
        when(runtimeInstances.listByIds(100L, Set.of(11L)))
                .thenReturn(List.of(instance(11L, "DEGRADED", "OPEN")));
        when(presence.runtimeManagersOnline(100L, Set.of(11L))).thenReturn(Map.of(11L, true));

        ManagedExecutorAvailability.Availability status = availability.evaluate(100L, List.of(managed)).get(1L);

        assertFalse(status.dispatchable());
        assertEquals(ManagedExecutorAvailability.REASON_RUNTIME_NOT_READY, status.unavailableReason());
        assertEquals("DEGRADED", status.runtimeLifecycleState());
        assertEquals("OPEN", status.runtimeAdmissionState());
    }

    @Test
    void evaluate_reportsAdmissionClosed() {
        ExecutorDO managed = executor(1L, "managed", 11L);
        when(runtimeInstances.listByIds(100L, Set.of(11L)))
                .thenReturn(List.of(instance(11L, "READY", "CLOSED")));
        when(presence.runtimeManagersOnline(100L, Set.of(11L))).thenReturn(Map.of(11L, true));

        ManagedExecutorAvailability.Availability status = availability.evaluate(100L, List.of(managed)).get(1L);

        assertFalse(status.dispatchable());
        assertEquals(ManagedExecutorAvailability.REASON_RUNTIME_ADMISSION_CLOSED, status.unavailableReason());
        assertEquals("READY", status.runtimeLifecycleState());
        assertEquals("CLOSED", status.runtimeAdmissionState());
    }

    @Test
    void evaluate_reportsNotReadyWhenRuntimeInstanceIsMissing() {
        ExecutorDO managed = executor(1L, "managed", 11L);
        when(runtimeInstances.listByIds(100L, Set.of(11L))).thenReturn(List.of());
        when(presence.runtimeManagersOnline(100L, Set.of(11L))).thenReturn(Map.of());

        ManagedExecutorAvailability.Availability status = availability.evaluate(100L, List.of(managed)).get(1L);

        assertFalse(status.dispatchable());
        assertEquals(ManagedExecutorAvailability.REASON_RUNTIME_NOT_READY, status.unavailableReason());
        assertNull(status.runtimeManagerOnline());
        assertNull(status.runtimeLifecycleState());
        assertNull(status.runtimeAdmissionState());
    }

    @Test
    void evaluate_treatsManagedRowWithoutRuntimeInstanceIdAsNotReady() {
        ExecutorDO managed = executor(1L, "managed", null);

        ManagedExecutorAvailability.Availability status = availability.evaluate(100L, List.of(managed)).get(1L);

        assertFalse(status.dispatchable());
        assertEquals(ManagedExecutorAvailability.REASON_RUNTIME_NOT_READY, status.unavailableReason());
        verifyNoInteractions(runtimeInstances, presence);
    }

    @Test
    void evaluate_deduplicatesRuntimeInstanceLookupsAndSkipsInvalidRows() {
        ExecutorDO first = executor(1L, "managed", 11L);
        ExecutorDO second = executor(2L, "managed", 11L);
        RuntimeInstanceDO row = instance(11L, "READY", "OPEN");
        RuntimeInstanceDO nullId = new RuntimeInstanceDO();
        when(runtimeInstances.listByIds(100L, Set.of(11L)))
                .thenReturn(Arrays.asList(row, null, nullId));
        when(presence.runtimeManagersOnline(100L, Set.of(11L))).thenReturn(Map.of(11L, true));

        Map<Long, ManagedExecutorAvailability.Availability> result =
                availability.evaluate(100L, Arrays.asList(first, second));

        assertEquals(2, result.size());
        assertTrue(result.get(1L).dispatchable());
        assertTrue(result.get(2L).dispatchable());
        verify(runtimeInstances, times(1)).listByIds(100L, Set.of(11L));
        verify(presence, times(1)).runtimeManagersOnline(100L, Set.of(11L));
    }

    @Test
    void evaluate_ignoresLegacyAndInvalidExecutors() {
        ExecutorDO legacy = executor(1L, "legacy", null);
        ExecutorDO missingId = executor(2L, "managed", 11L);
        missingId.setId(null);

        assertTrue(availability.evaluate(100L, List.of(legacy)).isEmpty());
        assertTrue(availability.evaluate(100L, Arrays.asList(null, legacy, missingId)).isEmpty());
        assertTrue(availability.evaluate(100L, null).isEmpty());
        assertTrue(availability.evaluate(100L, List.of()).isEmpty());
        verifyNoInteractions(runtimeInstances, presence);
    }
}
