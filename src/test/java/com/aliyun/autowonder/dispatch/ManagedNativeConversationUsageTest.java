package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.json.JSONObject;
import com.aliyun.autowonder.runtimeinstance.ManagedCompatibilityGate;
import com.aliyun.autowonder.runtimeinstance.ManagedProtocol.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ManagedNativeConversationUsageTest {
    final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    final AtomicLong currentGeneration = new AtomicLong(3);
    final ManagedExecutionGrant proofs = new ManagedExecutionGrant(new byte[32], Clock.systemUTC());
    final ExecutionFenceVerifier fences = new ExecutionFenceVerifier(jdbc, proofs,
            new ManagedCompatibilityGate(true, () -> true, Set.of("v1")));
    final ExecutionWorkerAuthFilter.WorkerPrincipal worker =
            new ExecutionWorkerAuthFilter.WorkerPrincipal(10, 40, 50, 3, "worker-credential");
    final ExecutionFence fence = new ExecutionFence(Decimal.of(40), Decimal.of(3), Decimal.of(5),
            null, Decimal.of(80), Decimal.of(1));
    final String capsule = proofs.issueResultOrigin(new ManagedResultOrigin(
            new InstanceRef("installation", Decimal.of(50), Decimal.of(10), Decimal.of(10)), fence,
            new ExecutionOwnershipService.ExecutionScope("reservation", "/private/conversation", "operation"),
            null, null, "b".repeat(64)));
    final ManagedConversationReceiptService service = new ManagedConversationReceiptService(jdbc, proofs, fences,
            new DataSourceTransactionManager(new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID(), "sa", "")));

    @org.junit.jupiter.api.BeforeEach void binding() {
        when(jdbc.queryForObject(anyString(), eq(Integer.class))).thenReturn(2);
        when(jdbc.queryForObject(anyString(), eq(Integer.class), anyString())).thenReturn(1);
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<Map<String, Object>>>any(),
                eq(10L), anyLong())).thenAnswer(call -> {
            String sql = call.getArgument(0);
            if (sql.contains("FROM runtime_instance")) return List.of(Map.of("installation_id", "installation"));
            if (sql.contains("FROM executor")) return List.of(Map.of("management_mode", "managed",
                    "runtime_instance_id", 50L, "worker_generation", currentGeneration.get(), "token_ref", "worker-credential", "is_deleted", 0));
            if (sql.contains("SELECT conversation_id")) return List.of(Map.of("conversation_id", 70L));
            throw new AssertionError(sql);
        });
    }

    JSONObject frame() {
        var frame = new JSONObject();
        frame.put("type", "CONVERSATION_TURN_USAGE");
        frame.put("conversationId", 70L); frame.put("turnId", 80L); frame.put("dispatchAttempt", 1);
        frame.put("conversationDeliveryProtocolVersion", 1); frame.put("eventSeq", 1L); frame.put("chunkIndex", 0);
        frame.put("resultOriginCapsule", capsule);
        frame.put("usage", new JSONObject(Map.of("provider", "qoder", "credits", 1.0)));
        frame.put("nativeUsageScopes", List.of(Map.of("resultOriginSha256", ManagedGenerationReceiptVerifier.sha(capsule),
                "sourceKey", "a".repeat(64), "callId", "call-1", "sessionId", "session-1", "sourceScopeSha256", "c".repeat(64))));
        return frame;
    }

    void owner(long generation, long epoch, int attempt) {
        when(jdbc.queryForList(anyString(), eq(10L), eq(70L), eq(80L))).thenReturn(List.of(Map.of(
                "owner_executor_id", 40L, "owner_worker_generation", generation, "execution_epoch", epoch,
                "dispatch_attempt", attempt, "status", "CANCELED")));
    }

    @Test void originalOwnerCanReportCostsAfterCancellationWithoutWritingTerminalReceipt() {
        owner(3, 5, 1);
        var writes = new AtomicInteger();
        Runnable apply = () -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            writes.incrementAndGet();
        };
        assertTrue(service.receive(worker, frame(), apply, () -> fail("not a terminal replay"), () -> fail("not an event")));
        assertTrue(service.receive(worker, frame(), apply, () -> fail("not a terminal replay"), () -> fail("not an event")));
        assertEquals(2, writes.get(), "existing cumulative upsert must receive replay safely");
        verify(jdbc, times(2)).queryForList(anyString(), eq(10L), eq(70L), eq(80L));
        assertTrue(mockingDetails(jdbc).getInvocations().stream().noneMatch(call ->
                call.getMethod().getName().equals("update") || call.getArgument(0).toString().contains("managed_receipt")),
                "usage must not write or consume a terminal receipt");
    }

    @Test void sameGenerationUsageRejectsChangedOwnerAndAttempt() {
        for (long[] changed : new long[][]{{4, 5, 1}, {3, 6, 1}, {3, 5, 2}}) {
            owner(changed[0], changed[1], (int) changed[2]);
            assertThrows(SecurityException.class, () -> service.receive(worker, frame(),
                    () -> fail("changed owner wrote costs"), () -> fail("replay"), () -> fail("event")));
        }
    }

    @Test void usageReceiptCannotGrantActionsOrLaunderMissingScope() {
        owner(3, 5, 1);
        var missing = frame(); missing.remove("nativeUsageScopes");
        assertThrows(SecurityException.class, () -> service.receive(worker, missing,
                () -> fail("missing scope wrote costs"), () -> {}, () -> {}));
        var negative = frame(); negative.put("usage", new JSONObject(Map.of("provider", "qoder", "credits", -1)));
        assertThrows(SecurityException.class, () -> service.receive(worker, negative,
                () -> fail("invalid costs accepted"), () -> {}, () -> {}));
    }

    com.aliyun.autowonder.runtimeinstance.RuntimeInstanceOperationDO transition(Object scopes) throws Exception {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper()
                .setSerializationInclusion(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL);
        var source = new WorkerSnapshot(Decimal.of(40), Decimal.of(3), "worker-3.service", "birth-three",
                "/owned/root", Decimal.of(1), "STOPPED", List.of(), List.of(), "installation");
        var target = new WorkerSnapshot(Decimal.of(40), Decimal.of(4), "worker-4.service", "birth-four",
                "/owned/root", Decimal.of(1), "IDLE", List.of(), List.of(), "installation");
        var boot = new BootRecord(Decimal.of(1), "sha256:"+"d".repeat(64), "sha256:"+"d".repeat(64), null, "CLOSED");
        var closed = List.of(Map.of("source", source, "unitInactive", true, "nativeProducersClosed", true, "usageTransferred", true));
        var op = new com.aliyun.autowonder.runtimeinstance.RuntimeInstanceOperationDO();
        op.setTenantId(10L); op.setRuntimeInstanceId(50L); op.setOperationType("RECOVER"); op.setPhase("COMMITTED");
        op.setFrozenInventory(mapper.writeValueAsString(Map.of("workerTransition", Map.of("targetExecutorId", "40", "expectedGeneration", "3"))));
        var original = proofs.verifyResultOrigin(capsule);
        op.setReceipt(mapper.writeValueAsString(Map.of(
                "workerPreparation", closed, "sourceBootRecord", boot, "ack", Map.of("workerGeneration", "4"),
                "completion", Map.of("workers", List.of(target), "actualBootRecord", boot),
                "retainedOrigins", List.of(Map.of("fence", fence, "resultOriginSha256", ManagedGenerationReceiptVerifier.sha(capsule),
                        "scopeSha256", ManagedGenerationReceiptVerifier.hash(original.executionScope()), "stopReceiptId", "confirmed-stop",
                        "stopReceiptSha256", "e".repeat(64))), "retainedResults", List.of(), "retainedNativeUsages", scopes)));
        var operations = mock(com.aliyun.autowonder.runtimeinstance.RuntimeInstanceOperationDao.class);
        when(operations.findByRequest(10L, 50L, "recover-native")).thenReturn(op);
        service.setGenerationReceipts(new ManagedGenerationReceiptVerifier(operations));
        return op;
    }

    @Test void recoveredUsageRequiresAllOriginalCallsAndDoesNotAuthorizeANewAck() throws Exception {
        currentGeneration.set(4); owner(3, 5, 2); // A new attempt must not erase fees of the frozen original attempt.
        var successor = new ExecutionWorkerAuthFilter.WorkerPrincipal(10, 40, 50, 4, "worker-credential");
        var original = frame();
        var first = ((List<?>)original.get("nativeUsageScopes")).getFirst();
        var second = Map.of("resultOriginSha256", ManagedGenerationReceiptVerifier.sha(capsule), "sourceKey", "a".repeat(64),
                "callId", "call-2", "sessionId", "session-1", "sourceScopeSha256", "d".repeat(64));
        original.put("nativeUsageScopes", List.of(first, second));
        original.put("storageHandoffReceipt", "worker:recover-native");
        var op = transition(original.get("nativeUsageScopes"));
        assertNotNull(ManagedGenerationReceiptVerifier.transition(op, 40));
        var writes = new AtomicInteger();
        assertTrue(service.receive(successor, original, writes::incrementAndGet, () -> fail("ACK replay"), () -> fail("event")));
        assertEquals(1, writes.get());
        for (Object invalid : List.of(List.of(first), List.of(first, first), List.of(first, second, second))) {
            var changed = new JSONObject(original); changed.put("nativeUsageScopes", invalid);
            assertThrows(SecurityException.class, () -> service.receive(successor, changed,
                    () -> fail("incomplete scope accepted"), () -> {}, () -> {}));
        }
        var ack = new JSONObject(original); ack.put("type", "CONVERSATION_TURN_ACK"); ack.put("status", "FAILED");
        assertThrows(SecurityException.class, () -> service.receive(successor, ack, () -> fail("new ACK accepted"), () -> {}, () -> {}));
        op.setPhase("DRAINING");
        assertThrows(SecurityException.class, () -> service.receive(successor, original, () -> fail("uncommitted handoff"), () -> {}, () -> {}));
    }

    @Test void realTerminalAfterSyntheticFailureConfirmsOnlyMatchingStop() {
        var ack = frame();
        ack.put("type", "CONVERSATION_TURN_ACK");
        ack.put("status", "CANCELED");
        when(jdbc.queryForObject(contains("managed_receipt"), eq(Integer.class))).thenReturn(1);
        when(jdbc.queryForList(anyString(), eq(10L), eq(70L), eq(80L))).thenReturn(List.of(Map.of(
                "owner_executor_id", 40L, "owner_worker_generation", 3L, "execution_epoch", 5L,
                "dispatch_attempt", 1, "status", "FAILED")));
        Runnable forbidden = () -> fail("never re-apply completed business turn");
        var confirmations = new AtomicInteger();
        assertThrows(SecurityException.class, () -> service.receive(worker, ack, forbidden, confirmations::incrementAndGet, forbidden));
        when(jdbc.update(contains("UPDATE agent_conversation_elicitation"), eq(10L), eq(70L), eq(80L),
                eq(40L), eq(1), eq(ManagedGenerationReceiptVerifier.sha(capsule)))).thenReturn(1);
        assertTrue(service.receive(worker, ack, forbidden, confirmations::incrementAndGet, forbidden));
        assertEquals(1, confirmations.get());
        verify(jdbc).update(contains("SET managed_receipt"), anyString(), eq(10L), eq(80L));
    }
}
