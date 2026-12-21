package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.aiusage.DispatchAiUsageDao;
import com.aliyun.autowonder.aiusage.DispatchAiUsageService;
import com.aliyun.autowonder.aiusage.dto.TaskUsageReportRequest;
import com.aliyun.autowonder.artifact.ArtifactDao;
import com.aliyun.autowonder.runtimeinstance.ManagedCompatibilityGate;
import com.aliyun.autowonder.runtimeinstance.ManagedProtocol.*;
import com.aliyun.autowonder.storage.ObjectStorage;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ManagedUsageReceiptTest {
    @Test
    void canceledUsageRequiresSignedOriginalOwnerAndWritesOnlyUsageInsideReceiptTransaction() {
        var jdbc = mock(JdbcTemplate.class);
        var epoch = new AtomicLong(5L);
        when(jdbc.queryForObject(anyString(), eq(Integer.class))).thenReturn(2);
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<Map<String, Object>>>any(),
                eq(10L), anyLong())).thenAnswer(call -> {
            String sql = call.getArgument(0);
            if (sql.contains("FROM runtime_instance")) return List.of(Map.of("installation_id", "installation"));
            if (sql.contains("FROM executor")) return List.of(Map.of("management_mode", "managed",
                    "runtime_instance_id", 50L, "worker_generation", 3L, "token_ref", "encrypted-worker", "is_deleted", 0));
            if (sql.contains("FROM dispatch")) return List.of(Map.of("source_type", "WORKITEM",
                    "workitem_id", 20L, "agent_id", 30L, "executor_id", 40L, "owner_worker_generation", 3L,
                    "execution_epoch", epoch.get(), "attempt", 1, "is_deleted", 0));
            throw new AssertionError(sql);
        });
        var proofs = new ManagedExecutionGrant(new byte[32], Clock.systemUTC());
        var fences = new ExecutionFenceVerifier(jdbc, proofs,
                new ManagedCompatibilityGate(true, () -> true, Set.of("v1")));
        var dataSource = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID(), "sa", "");
        fences.configureTransactions(new DataSourceTransactionManager(dataSource));
        var usage = mock(DispatchAiUsageDao.class);
        var dispatches = mock(DispatchDao.class);
        var artifacts = mock(ArtifactDao.class);
        var storage = mock(ObjectStorage.class);
        var service = new DispatchAiUsageService(usage, dispatches, artifacts, storage);
        ReflectionTestUtils.setField(service, "executionFences", fences);
        var worker = new ExecutionWorkerAuthFilter.WorkerPrincipal(10L, 40L, 50L, 3L, "encrypted-worker");
        var instance = new InstanceRef("installation", Decimal.of(50), Decimal.of(10), Decimal.of(10));
        var fence = new ExecutionFence(Decimal.of(40), Decimal.of(3), Decimal.of(5), Decimal.of(99), null, Decimal.of(1));
        var origin = new ManagedResultOrigin(instance, fence,
                new ExecutionOwnershipService.ExecutionScope("reservation", "/private/task99", "operation99"),
                null, null, "b".repeat(64));
        String capsule = proofs.issueResultOrigin(origin);
        var canceled = new DispatchDO();
        canceled.setId(99L); canceled.setTenantId(10L); canceled.setWorkitemId(20L);
        canceled.setAgentId(30L); canceled.setExecutorId(40L); canceled.setStatus("CANCELED");
        when(dispatches.findByIdForUpdate(10L, 99L)).thenReturn(canceled);
        doAnswer(call -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            return null;
        }).when(usage).upsert(any());
        var entry = new TaskUsageReportRequest.TaskUsageEntry();
        entry.setProvider("qoder"); entry.setModel("auto"); entry.setInputTokens(10L); entry.setCredits(1.5);

        assertEquals(1, service.recordManagedTaskUsage(worker, 99L, capsule, List.of(entry)));
        verify(usage).upsert(argThat(row -> row.getTenantId() == 10L && row.getDispatchId() == 99L));
        verify(dispatches).findByIdForUpdate(10L, 99L);
        verifyNoMoreInteractions(dispatches, usage);
        verifyNoInteractions(artifacts, storage);
        clearInvocations(dispatches, usage);

        entry.setInputTokens(0L);
        var nativeScopes = List.of(new com.aliyun.autowonder.runtimeinstance.RuntimeWorkerLifecycleService.PendingNativeUsage(
                ManagedGenerationReceiptVerifier.sha(capsule), "a".repeat(64), "call", "session", "c".repeat(64)));
        assertEquals(1, service.recordManagedNativeTaskUsage(worker, 99L, capsule, nativeScopes, List.of(entry)));
        verify(usage).upsert(argThat(row -> row.getTenantId() == 10L && row.getDispatchId() == 99L));
        verify(dispatches).findByIdForUpdate(10L, 99L);
        verifyNoMoreInteractions(dispatches, usage);
        clearInvocations(dispatches, usage);

        epoch.set(6L);
        assertThrows(SecurityException.class, () -> service.recordManagedNativeTaskUsage(worker, 99L, capsule, nativeScopes, List.of(entry)));
        assertThrows(SecurityException.class, () -> service.recordManagedTaskUsage(worker, 99L, capsule, List.of(entry)));
        assertThrows(SecurityException.class, () -> service.recordManagedTaskUsage(worker, 100L, capsule, List.of(entry)));
        assertThrows(SecurityException.class, () -> service.recordManagedTaskUsage(worker, 99L, null, List.of(entry)));
        assertThrows(SecurityException.class, () -> service.recordManagedTaskUsage(
                new ExecutionWorkerAuthFilter.WorkerPrincipal(11L, 40L, 50L, 3L, "encrypted-worker"),
                99L, capsule, List.of(entry)));
        assertThrows(SecurityException.class, () -> service.recordManagedTaskUsage(
                new ExecutionWorkerAuthFilter.WorkerPrincipal(10L, 40L, 50L, 4L, "encrypted-worker"),
                99L, capsule, List.of(entry)));
        verifyNoInteractions(dispatches, usage, artifacts, storage);
    }
}
