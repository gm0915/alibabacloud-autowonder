package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.agent.AgentDao;
import com.aliyun.autowonder.agent.AgentVersionDao;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.redis.RedisManager;
import com.aliyun.autowonder.taskpackage.TaskPackager;
import com.aliyun.autowonder.workitem.WorkitemDO;
import com.aliyun.autowonder.workitem.WorkitemDao;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DispatchCheckpointRestoreTest {
    DispatchDao dao; WorkitemDao workitems; DispatchCheckpointService checkpoints; DispatchRuntimeEventDao runtimeEvents;
    DispatchRecoveryService recovery; ExecutionOwnershipService ownership;
    DispatchWorkflowSnapshotStore snapshots; DispatchService service;
    DispatchDO source, intermediate, latest; WorkitemDO item;
    DispatchWorkflowSnapshotStore.Snapshot original;

    @BeforeEach void setup() {
        dao = mock(DispatchDao.class); workitems = mock(WorkitemDao.class); checkpoints = mock(DispatchCheckpointService.class);
        recovery = mock(DispatchRecoveryService.class); ownership = mock(ExecutionOwnershipService.class);
        snapshots = mock(DispatchWorkflowSnapshotStore.class); var redis = mock(RedisManager.class);
        runtimeEvents=mock(DispatchRuntimeEventDao.class);
        service = spy(new DispatchService(dao, runtimeEvents, workitems,
                mock(AgentDao.class), mock(AgentVersionDao.class), mock(ExecutorSelector.class),
                mock(PackageContextAssembler.class), mock(TaskPackager.class), mock(DispatchTransport.class),
                mock(SdlcDriver.class), redis, checkpoints));
        service.setRecoveryService(recovery); service.setExecutionOwnership(ownership);
        ReflectionTestUtils.setField(service, "workflowSnapshots", snapshots);
        when(redis.tryAcquireLock(anyString(), anyString(), anyLong())).thenReturn(true);
        doReturn(false).when(service).runPending(anyLong());
        source = row(55L, 300L, DispatchStatus.PAUSED);
        intermediate = row(57L, 301L, DispatchStatus.TIMEOUT); intermediate.setResumeMode("COMMENT_REWORK");
        intermediate.setDeliverySourceDispatchId(55L);
        latest = row(58L, 301L, DispatchStatus.PAUSED); latest.setResumeMode("RECOVERY"); latest.setResumeFromDispatchId(57L);
        when(dao.findById(55L)).thenReturn(source); when(dao.findById(57L)).thenReturn(intermediate);
        when(dao.findById(58L)).thenReturn(latest); when(dao.listByWorkitem(100L, 200L)).thenReturn(List.of(source, intermediate, latest));
        when(dao.findManagedById(eq(100L), anyLong())).thenAnswer(call -> {
            var base = dao.findById(call.getArgument(1));
            if (base == null) return null;
            var managed = new DispatchDO(); org.springframework.beans.BeanUtils.copyProperties(base, managed);
            managed.setExecutionEpoch(1L); managed.setOwnerWorkerGeneration(2L); return managed;
        });
        original = snapshot(55L, 300L, "same instruction");
        when(snapshots.require(source)).thenReturn(original);
        when(snapshots.require(latest)).thenReturn(snapshot(57L, 301L, "same instruction"));
        var checkpoint = new DispatchCheckpointDO(); checkpoint.setCheckpointSeq(7L); checkpoint.setSha256("a".repeat(64));
        checkpoint.setProvider("qca"); checkpoint.setProviderSessionId("original-native-session");
        when(checkpoints.latest(100L, 55L)).thenReturn(checkpoint);
        item = new WorkitemDO(); item.setId(200L); item.setTenantId(100L); item.setAssigneeType("AGENT");
        item.setAssigneeRef(400L); item.setSdlcId(77L); item.setCurrentStepId(301L); item.setVersion(5);
        when(workitems.findById(200L)).thenReturn(item);
        when(workitems.updateSdlcAndStep(200L, 100L, 77L, 300L, 5, 9L)).thenReturn(1);
        when(ownership.lockAcceptedStopForCommit(eq(100L), anyLong(), isNull())).thenReturn(true);
        when(recovery.transition(any(), eq(DispatchStatus.CANCELED), any(), any(), any(), any(), any())).thenReturn(1);
        when(dao.findMaxAttempt(100L, 200L, 300L)).thenReturn(3);
        doAnswer(call -> { call.<DispatchDO>getArgument(0).setId(59L); return null; }).when(recovery).insert(any());
    }

    @Test void restoresOriginalFrozenEntryAndCheckpointInsteadOfTheEmptyReplacement() {
        var result = service.restoreFromDispatch(100L, 200L, 58L, 55L, 9L);
        assertEquals(59L, result.getId()); assertEquals(4, result.getAttempt());
        assertEquals(300L, result.getSdlcStepId()); assertEquals(401L, result.getAgentVersionId());
        assertEquals(55L, result.getResumeFromDispatchId()); assertEquals(55L, result.getDeliverySourceDispatchId());
        assertEquals("RECOVERY", result.getResumeMode()); assertEquals("continue:58:restore:55", result.getIdempotencyKey());
        assertEquals(DispatchStatus.PENDING, result.getStatus());
        assertEquals(DispatchStatus.CANCELED, source.getStatus()); assertEquals(DispatchStatus.CANCELED, latest.getStatus());
        verify(workitems).updateSdlcAndStep(200L, 100L, 77L, 300L, 5, 9L);
        verify(ownership).lockAcceptedStopForCommit(100L, 55L, null);
        verify(ownership).lockAcceptedStopForCommit(100L, 57L, null);
        verify(ownership).lockAcceptedStopForCommit(100L, 58L, null);
        verify(service).runPending(59L);
        when(dao.findByIdempotencyKey(100L, result.getIdempotencyKey())).thenReturn(result);
        assertSame(result, service.restoreFromDispatch(100L, 200L, 58L, 55L, 9L));
        verify(recovery, times(1)).insert(any()); verify(service, times(1)).runPending(59L);
    }

    @Test void aNewApprovalForAnotherTargetRejectsBothRestoreInputsBeforeCheckpointSideEffects() {
        var guard = mock(com.aliyun.autowonder.approval.ApprovalAdmissionGuard.class);
        service.setExecutionApprovalGuard(guard);
        var rejection = BizException.keyed(com.aliyun.autowonder.common.error.ErrorCode.CONFLICT,
                "approval.error.execution_blocked.configuration_changed", new Object[0], "EXECUTION_CONFIG_CHANGED");
        doThrow(rejection).when(guard).requireExecutionStart(100L, 200L, 400L, 77L);

        assertSame(rejection, assertThrows(BizException.class, () -> service.restoreFromDispatch(100, 200, 58, 55, 9)));
        assertSame(rejection, assertThrows(BizException.class, () -> service.restoreFromReconstructedCheckpoint(
                100, 200, 58, 55, 9, new byte[]{1}, "a".repeat(64))));

        assertEquals(DispatchStatus.PAUSED, source.getStatus());
        assertEquals(DispatchStatus.PAUSED, latest.getStatus());
        verify(guard, times(2)).requireExecutionStart(100, 200);
        verifyNoInteractions(checkpoints);
        verify(recovery, never()).transition(any(), any(), any(), any(), any(), any(), any());
        verify(recovery, never()).insert(any());
        verify(workitems, never()).updateSdlcAndStep(anyLong(), anyLong(), anyLong(), anyLong(), anyInt(), anyLong());
    }

    @Test void legacySourceCannotUseManagedExplicitRestoreEvenWithAValidCheckpoint() {
        source.setExecutionEpoch(null);
        doReturn(source).when(dao).findManagedById(100L, 55L);
        for (String provider : List.of("qoder", "qca")) {
            checkpoints.latest(100L, 55L).setProvider(provider);
            var error = assertThrows(BizException.class,
                    () -> service.restoreFromDispatch(100L, 200L, 58L, 55L, 9L));
            assertTrue(error.getMessage().contains("SOURCE_MANAGED_OWNER"));
            noWrites();
        }
    }

    @Test void missingPhysicalStopDoesNotCancelOrRebindAnything() {
        when(ownership.lockAcceptedStopForCommit(100L, 57L, null)).thenReturn(false);
        var error = assertThrows(BizException.class, () -> service.restoreFromDispatch(100L, 200L, 58L, 55L, 9L));
        assertEquals("dispatch.recovery.source_not_stopped", error.getMessageKey());
        noWrites(); assertEquals(DispatchStatus.PAUSED, source.getStatus());
    }

    @Test void actualGenericMapperOmitsEpochButManagedProjectionRestoresWithPhysicalStops() throws Exception {
        var ds = new org.springframework.jdbc.datasource.DriverManagerDataSource(
                "jdbc:h2:mem:" + java.util.UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new org.springframework.jdbc.core.JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE dispatch(id BIGINT PRIMARY KEY,tenant_id BIGINT,source_type VARCHAR(32),workitem_id BIGINT,"
                + "sdlc_step_id BIGINT,agent_id BIGINT,agent_version_id BIGINT,executor_id BIGINT,package_oss_ref VARCHAR(255),"
                + "status VARCHAR(32),attempt INT,idempotency_key VARCHAR(128),result_summary VARCHAR(255),error VARCHAR(255),"
                + "resume_from_dispatch_id BIGINT,delivery_source_dispatch_id BIGINT,resume_mode VARCHAR(32),debug_log_enabled BOOLEAN,"
                + "gmt_create TIMESTAMP,gmt_modified TIMESTAMP,creator_id BIGINT,modifier_id BIGINT,is_deleted INT DEFAULT 0,version INT DEFAULT 0,"
                + "execution_epoch BIGINT,owner_worker_generation BIGINT,lease_expires_at TIMESTAMP,provider_config_snapshot VARCHAR(255))");
        jdbc.update("INSERT INTO dispatch(id,tenant_id,source_type,workitem_id,sdlc_step_id,agent_id,agent_version_id,executor_id,status,attempt,execution_epoch,owner_worker_generation) "
                + "VALUES(55,100,'WORKITEM',200,300,400,401,9,'PAUSED',1,7,2)");
        var config = new org.apache.ibatis.session.Configuration(new org.apache.ibatis.mapping.Environment(
                "recovery", new org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory(), ds));
        config.setDatabaseId("autowonder-source-aware");
        try (var stream = getClass().getResourceAsStream("/mapping/DispatchDao.xml")) {
            new org.apache.ibatis.builder.xml.XMLMapperBuilder(stream, config, "recovery.xml", config.getSqlFragments()).parse();
        }
        try (var session = new org.apache.ibatis.session.SqlSessionFactoryBuilder().build(config).openSession(true)) {
            var real = session.getMapper(DispatchDao.class);
            source = real.findById(55L);
            assertNull(source.getExecutionEpoch(), "the legacy-compatible query intentionally omits managed columns");
            var managed = real.findManagedById(100L, 55L); assertEquals(7L, managed.getExecutionEpoch());
            when(dao.findById(55L)).thenReturn(source); doReturn(managed).when(dao).findManagedById(100L, 55L);
            when(dao.listByWorkitem(100L, 200L)).thenReturn(List.of(source, intermediate, latest));
            when(snapshots.require(source)).thenReturn(original);
            var result = service.restoreFromDispatch(100L, 200L, 58L, 55L, 9L);
            assertEquals(55L, result.getResumeFromDispatchId());
            verify(ownership).lockAcceptedStopForCommit(100L, 55L, null);
        }
    }

    @Test void absentGenericEpochNeverSkipsAnotherManagedOwnersStopReceipt() {
        source.setExecutionEpoch(null); intermediate.setExecutionEpoch(null); latest.setExecutionEpoch(null);
        when(ownership.lockAcceptedStopForCommit(100L, 57L, null)).thenReturn(false);
        var error = assertThrows(BizException.class, () -> service.restoreFromDispatch(100L, 200L, 58L, 55L, 9L));
        assertEquals("dispatch.recovery.source_not_stopped", error.getMessageKey()); noWrites();
    }

    @Test void unknownOrForeignManagedOwnershipCannotAuthorizeRestore() {
        doReturn(null).when(dao).findManagedById(100L, 55L);
        assertThrows(BizException.class, () -> service.restoreFromDispatch(100L, 200L, 58L, 55L, 9L)); noWrites();
        var foreign = row(55L, 300L, DispatchStatus.PAUSED); foreign.setExecutorId(999L);
        doReturn(foreign).when(dao).findManagedById(100L, 55L);
        assertThrows(BizException.class, () -> service.restoreFromDispatch(100L, 200L, 58L, 55L, 9L)); noWrites();
    }

    @Test void reconstructsOnlyMissingStoppedCheckpointAndPreservesTheOriginalReceipt() throws Exception {
        var raw=StoppedCheckpointReconstructionTest.archive("");String sha=StoppedCheckpointReconstructionTest.sha(raw);
        when(checkpoints.latest(100L,55L)).thenReturn(null);
        var owner=StoppedCheckpointReconstructionTest.owner();owner.setSdlcStepId(300L);owner.setStatus(DispatchStatus.PAUSED);
        doReturn(owner).when(dao).findManagedById(100L,55L);
        when(checkpoints.pinnedQcaSession(100L,55L)).thenReturn("native-session");
        var previous=new DispatchRuntimeEventDO();previous.setDetailJson("{\"checkpointSeq\":6}");
        when(runtimeEvents.findLatestByDispatchAndType(100L,55L,"runtime.checkpoint_saved")).thenReturn(previous);
        doAnswer(call->{
            org.apache.ibatis.session.ResultHandler<DispatchRuntimeEventDO> handler=call.getArgument(3);
            var event=new DispatchRuntimeEventDO();event.setEventType("step.completed");event.setStepId(300L);
            var context=new org.apache.ibatis.executor.result.DefaultResultContext<DispatchRuntimeEventDO>();context.nextResultObject(event);handler.handleResult(context);return null;
        }).when(runtimeEvents).streamForProgress(eq(100L),eq(200L),eq(List.of(55L)),any());
        var saved=new DispatchCheckpointDO();saved.setSha256(sha);
        when(checkpoints.store(eq(source),eq(7L),eq("qca"),eq("native-session"),eq(StoppedCheckpointReconstruction.RUNTIME),eq("301"),any(byte[].class))).thenReturn(saved);
        when(ownership.lockAcceptedStopForCommit(100L,57L,null)).thenReturn(false);
        assertThrows(BizException.class,()->service.restoreFromReconstructedCheckpoint(100L,200L,58L,55L,9L,raw,sha));
        verify(checkpoints,never()).store(any(),anyLong(),any(),any(),any(),any(),any(byte[].class));noWrites();
        when(ownership.lockAcceptedStopForCommit(100L,57L,null)).thenReturn(true);
        var result=service.restoreFromReconstructedCheckpoint(100L,200L,58L,55L,9L,raw,sha);
        assertEquals(55L,result.getResumeFromDispatchId());
        var order=inOrder(ownership,checkpoints,recovery);
        order.verify(ownership).lockAcceptedStopForCommit(100L,58L,null);
        order.verify(checkpoints).store(eq(source),eq(7L),eq("qca"),eq("native-session"),eq(StoppedCheckpointReconstruction.RUNTIME),eq("301"),any(byte[].class));
        order.verify(recovery).transition(eq(source),eq(DispatchStatus.CANCELED),any(),any(),any(),any(),any());
        verify(checkpoints,never()).confirmPauseReceipt(anyLong(),anyLong(),anyLong(),anyLong(),anyString());
    }

    @Test void followsTheRecordedInteractionWhenReworkClearedItsNativeResumeLink() {
        // Changing workflow entry intentionally cleared native session reuse.
        // Delivery context retained an older predecessor, so neither ordinary
        // dispatch parent names the actual checkpoint source any longer.
        intermediate.setResumeFromDispatchId(null);
        intermediate.setDeliverySourceDispatchId(null);
        intermediate.setIdempotencyKey("interaction-rework:56");
        var interaction = row(56L, 300L, DispatchStatus.FAILED);
        interaction.setResumeMode("SIDE_INTERACTION");
        interaction.setResumeFromDispatchId(55L);
        when(dao.findById(56L)).thenReturn(interaction);
        when(dao.listByWorkitem(100L, 200L)).thenReturn(List.of(source, interaction, intermediate, latest));
        var result = service.restoreFromDispatch(100L, 200L, 58L, 55L, 9L);
        assertEquals(55L, result.getResumeFromDispatchId());
        verify(ownership).lockAcceptedStopForCommit(100L, 56L, null);
    }

    @Test void interactionProvenanceRejectsForeignWorkerAndUnrelatedFormalRows() {
        intermediate.setResumeFromDispatchId(null); intermediate.setDeliverySourceDispatchId(null);
        intermediate.setIdempotencyKey("interaction-rework:56");
        var interaction = row(56L, 300L, DispatchStatus.FAILED);
        interaction.setResumeMode("SIDE_INTERACTION"); interaction.setResumeFromDispatchId(55L);
        interaction.setAgentId(999L); when(dao.findById(56L)).thenReturn(interaction);
        assertThrows(BizException.class, () -> service.restoreFromDispatch(100L, 200L, 58L, 55L, 9L)); noWrites();
        interaction.setAgentId(400L); interaction.setResumeMode("RECOVERY");
        assertThrows(BizException.class, () -> service.restoreFromDispatch(100L, 200L, 58L, 55L, 9L)); noWrites();
        interaction.setResumeMode("SIDE_INTERACTION"); intermediate.setIdempotencyKey("interaction-rework:59");
        assertThrows(BizException.class, () -> service.restoreFromDispatch(100L, 200L, 58L, 55L, 9L)); noWrites();
    }

    @Test void incompatibleOrFencedWorkflowCannotBorrowAnOldSession() {
        when(snapshots.require(latest)).thenReturn(snapshot(57L, 301L, "changed instruction"));
        assertThrows(BizException.class, () -> service.restoreFromDispatch(100L, 200L, 58L, 55L, 9L)); noWrites();
        when(snapshots.require(latest)).thenReturn(snapshot(57L, 301L, "same instruction"));
        when(snapshots.fenced(source)).thenReturn(true);
        assertThrows(BizException.class, () -> service.restoreFromDispatch(100L, 200L, 58L, 55L, 9L)); noWrites();
    }

    @Test void missingCheckpointOrChangedAssigneeRejectsBeforeMutation() {
        var c = checkpoints.latest(100L, 55L); when(checkpoints.latest(100L, 55L)).thenReturn(null);
        assertThrows(BizException.class, () -> service.restoreFromDispatch(100L, 200L, 58L, 55L, 9L)); noWrites();
        when(checkpoints.latest(100L, 55L)).thenReturn(c); item.setAssigneeRef(999L);
        assertThrows(BizException.class, () -> service.restoreFromDispatch(100L, 200L, 58L, 55L, 9L)); noWrites();
    }

    @Test void sourceMustBeSameSubjectAndReachableThroughVerifiedDeliveryLineage() {
        source.setTenantId(999L);
        assertThrows(BizException.class, () -> service.restoreFromDispatch(100L, 200L, 58L, 55L, 9L)); noWrites();
        source.setTenantId(100L); intermediate.setDeliverySourceDispatchId(54L);
        assertThrows(BizException.class, () -> service.restoreFromDispatch(100L, 200L, 58L, 55L, 9L)); noWrites();
    }

    @Test void runningSideInteractionAndNewerFormalExecutionBlockExplicitRestore() {
        var side = row(59L, 301L, DispatchStatus.RUNNING); side.setResumeMode("SIDE_INTERACTION");
        when(dao.listByWorkitem(100L, 200L)).thenReturn(List.of(source, intermediate, latest, side));
        assertThrows(BizException.class, () -> service.restoreFromDispatch(100L, 200L, 58L, 55L, 9L)); noWrites();
        side.setResumeMode("RECOVERY"); side.setStatus(DispatchStatus.FAILED);
        assertThrows(BizException.class, () -> service.restoreFromDispatch(100L, 200L, 58L, 55L, 9L)); noWrites();
    }

    private void noWrites() {
        verify(recovery, never()).insert(any()); verify(recovery, never()).transition(any(), any(), any(), any(), any(), any(), any());
        verify(workitems, never()).updateSdlcAndStep(anyLong(), anyLong(), anyLong(), anyLong(), anyInt(), anyLong());
        verify(service, never()).runPending(anyLong());
    }
    private DispatchDO row(long id, long step, String status) {
        var r = new DispatchDO(); r.setId(id); r.setTenantId(100L); r.setWorkitemId(200L); r.setAgentId(400L);
        r.setSdlcStepId(step); r.setStatus(status); r.setExecutorId(9L); r.setExecutionEpoch(1L); r.setAttempt(1); r.setVersion(0);
        return r;
    }
    private DispatchWorkflowSnapshotStore.Snapshot snapshot(long round, long step, String instruction) {
        String document = JSON.toJSONString(Map.of("sdlcId", "77", "currentStepId", Long.toString(step),
                "steps", List.of(Map.of("id", "300", "instruction", instruction), Map.of("id", "301", "instruction", "deliver"))));
        return new DispatchWorkflowSnapshotStore.Snapshot(round, null, 77L, step, 401L, document, "sha", null);
    }
}
