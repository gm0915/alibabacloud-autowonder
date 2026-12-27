package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.approval.ApprovalAdmissionGuard;
import com.aliyun.autowonder.approval.ApprovalService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.guidance.GuidanceService;
import com.aliyun.autowonder.guidance.InteractionWorkflowService;
import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.json.JSONObject;
import com.aliyun.autowonder.scheduledtask.compat.ScheduledTaskCapabilityGuard;
import com.aliyun.autowonder.sdlc.SdlcStepDO;
import com.aliyun.autowonder.workitem.WorkitemDO;
import com.aliyun.autowonder.workitem.WorkitemDao;
import com.aliyun.autowonder.workitem.WorkitemService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Real result/workflow transactions, including the transactional WorkitemService proxy. */
class DispatchInteractionApprovalTransactionTest {
    @ParameterizedTest
    @CsvSource({"SIDE_INTERACTION,false", "SIDE_INTERACTION,true", "CANONICAL_INTERACTION,false", "CANONICAL_INTERACTION,true"})
    void deniedWorkflowPlanCommitsOldResultWithoutAnyNewReworkSideEffect(String mode, boolean legacy) {
        Fixture f = new Fixture(mode, false, 1);
        JSONObject input = f.input(legacy, true);

        JSONObject ack = f.coordinator.handle(100, 1, input).ack();

        f.assertCommitted(ack, "SUCCEEDED");
        assertEquals(1, f.countDispatches());
        verify(f.dispatches, never()).enqueueInteractionRework(anyLong(), anyLong(), anyLong(), anyLong(), any(), anyLong(), any(), anyLong());
        verify(f.pauses, never()).requestPause(anyLong(), anyLong(), anyLong(), anyLong());
        verify(f.workitemTarget, never()).tryRebindForInteractionRework(anyLong(), anyLong(), anyLong(), anyLong(), anyLong(), anyLong(), any());
        verifyNoInteractions(f.publisher);
        assertEquals(ack.toJSONString(), f.coordinator.handle(100, 1, input).ack().toJSONString());
        assertEquals(1, f.countDecisions());
        // The explicit user entry still rejects; only result-side planning is non-throwing.
        assertThrows(BizException.class, () -> f.workitems.rebindForInteractionRework(100, 200, 20, 8, 81, 7));
        assertEquals("SUCCEEDED", f.status(55));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void completedWhilePausingCommitsPauseReceiptWithoutReleasingAnUnapprovedWaiter(boolean legacy) {
        Fixture f = new Fixture(null, true, 1);
        JSONObject input = f.input(legacy, false);

        JSONObject ack = f.coordinator.handle(100, 1, input).ack();

        f.assertCommitted(ack, "PAUSED");
        assertEquals("COMPLETED_WHILE_PAUSING", ack.getString("reasonCode"));
        assertEquals("WAITING_FOR_PAUSE", f.status(56));
        verify(f.dispatches, never()).releaseInteractionRework(anyLong(), anyLong());
        verify(f.workitemTarget, never()).tryRebindForInteractionRework(anyLong(), anyLong(), anyLong(), anyLong(), anyLong(), anyLong(), any());
        verifyNoInteractions(f.publisher);
        assertEquals(ack.toJSONString(), f.coordinator.handle(100, 1, input).ack().toJSONString());
        assertEquals(1, f.countDecisions());
    }

    @Test
    void aFreshRebindRefusalDoesNotMarkTheSharedResultTransactionRollbackOnly() {
        Fixture f = new Fixture("CANONICAL_INTERACTION", false, 3);

        JSONObject ack = f.coordinator.handle(100, 1, f.input(false, true)).ack();

        f.assertCommitted(ack, "SUCCEEDED");
        assertEquals("WAITING_FOR_PAUSE", f.status(56));
        verify(f.workitemTarget).tryRebindForInteractionRework(100, 200, 20, 8, 81, 0, 56L);
        verify(f.dispatches, never()).releaseInteractionRework(anyLong(), anyLong());
        verifyNoInteractions(f.publisher);
        assertEquals(3, f.preflightCalls.get());
    }

    @Test
    void allowedWorkflowPlanStillRebindsAndReleasesTheNewExecution() {
        Fixture f = new Fixture("SIDE_INTERACTION", false, Integer.MAX_VALUE);

        JSONObject ack = f.coordinator.handle(100, 1, f.input(false, true)).ack();

        f.assertCommitted(ack, "SUCCEEDED");
        assertEquals("PENDING", f.status(56));
        verify(f.workitemTarget).tryRebindForInteractionRework(100, 200, 20, 8, 81, 0, 56L);
        verify(f.dispatches).releaseInteractionRework(100, 56);
        verify(f.publisher).publishEvent(any(Object.class));
    }

    @Test
    void closedWaiterCleanupStillCommitsWhenNewExecutionApprovalIsMissing() {
        Fixture f = new Fixture(null, true, 1);
        var recovery = mock(DispatchRecoveryService.class);
        when(recovery.canReleasePauseWaiter(any())).thenReturn(true);
        when(recovery.closed(100L, 200L)).thenReturn(true);
        f.workflows.setRecovery(recovery);

        JSONObject ack = f.coordinator.handle(100, 1, f.input(false, false)).ack();

        f.assertCommitted(ack, "PAUSED");
        assertEquals("CANCELED", f.status(56));
        assertEquals(0, f.preflightCalls.get(), "housekeeping does not require new execution approval");
        verify(f.dispatches, never()).releaseInteractionRework(anyLong(), anyLong());
        verifyNoInteractions(f.publisher);
    }

    private static final class Fixture {
        final JdbcTemplate jdbc;
        final DispatchDao dispatchDao = mock(DispatchDao.class);
        final DispatchService dispatches = mock(DispatchService.class);
        final DispatchPauseService pauses = mock(DispatchPauseService.class);
        final WorkitemDao items = mock(WorkitemDao.class);
        final ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        final AtomicInteger preflightCalls = new AtomicInteger();
        final WorkitemService workitemTarget;
        final WorkitemService workitems;
        final InteractionWorkflowService workflows;
        final DispatchResultCoordinator coordinator;

        Fixture(String mode, boolean pausing, int denyFromCall) {
            var source = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
            jdbc = new JdbcTemplate(source);
            var transactions = new DataSourceTransactionManager(source);
            jdbc.execute("CREATE TABLE dispatch(id BIGINT PRIMARY KEY,tenant_id BIGINT,workitem_id BIGINT,executor_id BIGINT,status VARCHAR(32),resume_mode VARCHAR(32),agent_id BIGINT,sdlc_step_id BIGINT,version INT,result_summary VARCHAR(128))");
            jdbc.execute("CREATE TABLE workitem(id BIGINT PRIMARY KEY,tenant_id BIGINT,assignee_ref BIGINT,sdlc_id BIGINT,current_step_id BIGINT,version INT)");
            jdbc.execute("CREATE TABLE workitem_execution_control(tenant_id BIGINT,workitem_id BIGINT,closed INT DEFAULT 0,PRIMARY KEY(tenant_id,workitem_id))");
            jdbc.execute("CREATE TABLE dispatch_result_decision(tenant_id BIGINT,dispatch_id BIGINT,result_id VARCHAR(36),executor_id BIGINT,payload_sha256 VARCHAR(64),checkpoint_seq BIGINT,checkpoint_sha256 VARCHAR(80),failure_category VARCHAR(128),disposition VARCHAR(16),reason_code VARCHAR(64),ack_json VARCHAR(8000),handoff_json VARCHAR(8000),PRIMARY KEY(tenant_id,dispatch_id,result_id))");
            jdbc.update("INSERT INTO workitem VALUES(200,100,20,8,81,1)");
            jdbc.update("INSERT INTO dispatch VALUES(55,100,200,1,?,?,20,81,1,NULL)", pausing ? "PAUSING" : "RUNNING", mode);
            if (pausing) insertWaiter("waitForDispatchId=55");
            when(dispatchDao.findById(anyLong())).thenAnswer(call -> load(call.getArgument(0)));
            when(dispatchDao.listByWorkitem(100L, 200L)).thenAnswer(call -> jdbc.query(
                    "SELECT id FROM dispatch ORDER BY id", (row, index) -> load(row.getLong(1))));
            when(dispatches.isInteractionDispatch(any())).thenCallRealMethod();
            when(items.findByIdForUpdate(200L, 100L)).thenAnswer(call -> item());
            when(items.findById(200L)).thenAnswer(call -> item());
            var resolver = mock(AgentSdlcResolver.class);
            when(resolver.resolveSdlcId(100L, 20L)).thenReturn(8L);
            SdlcStepDO step = new SdlcStepDO(); step.setId(81L);
            when(resolver.resolveStep(100L, 8L, "81", null)).thenReturn(step);
            var approvals = mock(ApprovalService.class);
            when(approvals.executionPreflight(100L, 200L)).thenReturn(new ApprovalService.ExecutionPreflight(true, true, null, "discussion"));
            when(approvals.executionPreflight(100L, 200L, 20L, 8L)).thenAnswer(call ->
                    preflightCalls.incrementAndGet() >= denyFromCall
                            ? new ApprovalService.ExecutionPreflight(true, false, "EXECUTION_CONFIG_CHANGED", "discussion")
                            : new ApprovalService.ExecutionPreflight(true, true, null, "discussion"));
            var guard = new ApprovalAdmissionGuard(approvals);
            workitemTarget = spy(new WorkitemService(items, null, null, null, null, null, null,
                    null, null, dispatchDao, null, null, resolver, null, null, null, null, null, null, null, null, publisher));
            workitemTarget.setExecutionApprovalGuard(guard);
            ProxyFactory proxy = new ProxyFactory(workitemTarget);
            proxy.setProxyTargetClass(true);
            proxy.addAdvice(new TransactionInterceptor(transactions, new AnnotationTransactionAttributeSource()));
            workitems = (WorkitemService) proxy.getProxy();
            workflows = new InteractionWorkflowService(dispatchDao, dispatches, pauses, resolver, workitems, publisher, transactions, items);
            workflows.setExecutionApprovalGuard(guard);
            when(dispatches.onResult(100L, 1L, 55L, true, null, null, false, false, null)).thenAnswer(call -> {
                jdbc.update("UPDATE dispatch SET status='SUCCEEDED' WHERE id=55"); return true;
            });
            when(pauses.onCompletedWhilePausing(100L, 1L, 55L, 7L, "sha256:abc")).thenAnswer(call -> {
                if (!pausing) return DispatchPauseService.CompletionDisposition.NOT_PAUSING;
                jdbc.update("UPDATE dispatch SET status='PAUSED' WHERE id=55");
                return DispatchPauseService.CompletionDisposition.PAUSED;
            });
            when(dispatches.enqueueInteractionRework(eq(100L), eq(200L), eq(20L), eq(81L), any(), eq(55L), any(), eq(0L)))
                    .thenAnswer(call -> { insertWaiter(null); return load(56); });
            when(dispatches.releaseInteractionRework(100L, 56L)).thenAnswer(call ->
                    jdbc.update("UPDATE dispatch SET status='PENDING' WHERE id=56 AND status='WAITING_FOR_PAUSE'") == 1);
            when(dispatches.cancelWaitingInteractionRework(100L, 56L)).thenAnswer(call ->
                    jdbc.update("UPDATE dispatch SET status='CANCELED' WHERE id=56 AND status='WAITING_FOR_PAUSE'") == 1);
            var store = spy(new DispatchResultStore(jdbc, transactions));
            doNothing().when(store).requireReady();
            var checkpoints = mock(DispatchCheckpointService.class);
            when(checkpoints.matchesCompletionReceipt(eq(100L), eq(55L), anyString(), eq(7L), eq("sha256:abc"))).thenReturn(true);
            coordinator = new DispatchResultCoordinator(store, dispatchDao, dispatches, checkpoints, pauses,
                    mock(DispatchRecoveryService.class), mock(HandoffService.class), mock(GuidanceService.class),
                    workflows, mock(ScheduledTaskCapabilityGuard.class));
        }

        void insertWaiter(String barrier) {
            jdbc.update("INSERT INTO dispatch VALUES(56,100,200,1,'WAITING_FOR_PAUSE','COMMENT_REWORK',20,81,1,?)", barrier);
        }

        WorkitemDO item() {
            return jdbc.queryForObject("SELECT * FROM workitem WHERE id=200", (row, index) -> {
                WorkitemDO result = new WorkitemDO(); result.setId(200L); result.setTenantId(100L);
                result.setAssigneeType("AGENT"); result.setAssigneeRef(row.getLong("assignee_ref"));
                result.setSdlcId(row.getLong("sdlc_id")); result.setCurrentStepId(row.getLong("current_step_id"));
                result.setVersion(row.getInt("version")); return result;
            });
        }

        DispatchDO load(long id) {
            return jdbc.query("SELECT * FROM dispatch WHERE id=?", (row, index) -> {
                DispatchDO result = new DispatchDO(); result.setId(row.getLong("id"));
                result.setTenantId(row.getLong("tenant_id")); result.setWorkitemId(row.getLong("workitem_id"));
                result.setExecutorId(row.getLong("executor_id")); result.setStatus(row.getString("status"));
                result.setResumeMode(row.getString("resume_mode")); result.setAgentId(row.getLong("agent_id"));
                result.setSdlcStepId(row.getLong("sdlc_step_id")); result.setVersion(row.getInt("version"));
                result.setResultSummary(row.getString("result_summary")); result.setSourceType(ExecutionSourceType.WORKITEM.name());
                return result;
            }, id).stream().findFirst().orElse(null);
        }

        JSONObject input(boolean legacy, boolean plan) {
            JSONObject input = JSON.parseObject("{\"dispatchId\":55,\"success\":true,\"checkpointSeq\":7,\"checkpointSha256\":\"sha256:abc\"}");
            if (!legacy) { input.put("resultProtocolVersion", 2); input.put("resultId", UUID.randomUUID().toString()); }
            if (plan) input.put("workflowPlan", JSON.parseObject("{\"targetAgentId\":20,\"targetStepId\":\"81\"}"));
            return input;
        }

        void assertCommitted(JSONObject ack, String expectedStatus) {
            assertEquals("ACCEPTED", ack.getString("disposition"), ack.toJSONString());
            assertFalse(ack.getBooleanValue("retryable"));
            assertEquals(expectedStatus, status(55));
            assertEquals(1, countDecisions());
            assertEquals("ACCEPTED", jdbc.queryForObject("SELECT disposition FROM dispatch_result_decision", String.class));
            assertEquals(20L, item().getAssigneeRef());
            assertEquals(81L, item().getCurrentStepId());
        }

        String status(long id) { return jdbc.queryForObject("SELECT status FROM dispatch WHERE id=?", String.class, id); }
        int countDispatches() { return jdbc.queryForObject("SELECT COUNT(*) FROM dispatch", Integer.class); }
        int countDecisions() { return jdbc.queryForObject("SELECT COUNT(*) FROM dispatch_result_decision", Integer.class); }
    }
}
