package com.aliyun.autowonder.websocket;

import com.aliyun.autowonder.json.JSONObject;
import com.aliyun.autowonder.artifact.ArtifactService;
import com.aliyun.autowonder.artifact.ArtifactOwnerRef;
import com.aliyun.autowonder.artifact.dto.ReportArtifactRequest;
import com.aliyun.autowonder.dispatch.DispatchService;
import com.aliyun.autowonder.dispatch.DispatchPauseService;
import com.aliyun.autowonder.dispatch.HandoffResult;
import com.aliyun.autowonder.dispatch.HandoffService;
import com.aliyun.autowonder.dispatch.DispatchDO;
import com.aliyun.autowonder.dispatch.ExecutionSourceType;
import com.aliyun.autowonder.executor.ExecutorRegistry;
import com.aliyun.autowonder.executor.ExecutorDispatchSnapshot;
import com.aliyun.autowonder.executor.ExecutorService;
import com.aliyun.autowonder.executor.ProviderModelCatalogService;
import com.aliyun.autowonder.guidance.GuidanceService;
import com.aliyun.autowonder.guidance.InteractionWorkflowService;
import com.aliyun.autowonder.redis.RedisManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.test.util.ReflectionTestUtils;
import com.aliyun.autowonder.scheduledtask.compat.ScheduledTaskCapabilityGuard;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;

import javax.websocket.Session;
import javax.websocket.RemoteEndpoint;

import java.util.List;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.apache.logging.log4j.core.layout.PatternLayout;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class InboundFrameRouterTest {

    private DispatchService dispatchService;
    private ArtifactService artifactService;
    private PresenceManager presenceManager;
    private HandoffService handoffService;
    private DispatchDrainScheduler drainScheduler;
    private DispatchPauseService pauseService;
    private GuidanceService guidanceService;
    private InboundFrameRouter router;
    private ScheduledTaskCapabilityGuard capabilityGuard;



    private com.aliyun.autowonder.dispatch.DispatchResultCoordinator stubAcceptedDecision() {
        var coordinator=mock(com.aliyun.autowonder.dispatch.DispatchResultCoordinator.class);
        router.setResultCoordinator(coordinator);
        JSONObject ack=JSONObject.parseObject("{\"type\":\"TASK_RESULT_ACK\",\"accepted\":true}");
        when(coordinator.handle(eq(100L),eq(1L),any())).thenReturn(
                new com.aliyun.autowonder.dispatch.DispatchResultCoordinator.Outcome(ack,null));
        return coordinator;
    }

    @Test
    void taskResultDebugLogSegmentIsRecordedAfterResultProcessing() throws Exception {
        com.aliyun.autowonder.debuglog.DebugLogService debugLogService =
                mock(com.aliyun.autowonder.debuglog.DebugLogService.class);
        router.setDebugLogService(debugLogService);
        RemoteEndpoint.Basic basicRemote = mock(RemoteEndpoint.Basic.class);
        when(dispatchService.artifactOwnerForInbound(100L, 55L))
                .thenReturn(new com.aliyun.autowonder.artifact.ArtifactOwnerRef(
                        ExecutionSourceType.WORKITEM, 200L));
        stubAcceptedDecision();

        router.route(sessionWithBasic(1L, 10L, 100L, basicRemote),
                "{\"type\":\"TASK_RESULT\",\"dispatchId\":55,\"success\":true,\"resultSummary\":\"done\","
                        + "\"debugLog\":{\"status\":\"UPLOADED\",\"channel\":\"DIRECT\",\"sizeBytes\":123,"
                        + "\"sha256\":\"abc\",\"truncated\":false}}");

        ArgumentCaptor<JSONObject> cap = ArgumentCaptor.forClass(JSONObject.class);
        verify(debugLogService).recordTaskResultReport(eq(100L), eq(1L), eq(55L), cap.capture());
        org.junit.jupiter.api.Assertions.assertEquals("UPLOADED", cap.getValue().getString("status"));
        org.junit.jupiter.api.Assertions.assertEquals("DIRECT", cap.getValue().getString("channel"));
        verify(basicRemote).sendText(argThat(text -> text.contains("TASK_RESULT_ACK")
                && text.contains("\"accepted\":true")));
    }

    @Test
    void debugLogRecordingFailureNeverBlocksResultAck() throws Exception {
        com.aliyun.autowonder.debuglog.DebugLogService debugLogService =
                mock(com.aliyun.autowonder.debuglog.DebugLogService.class);
        router.setDebugLogService(debugLogService);
        doThrow(new RuntimeException("db down")).when(debugLogService)
                .recordTaskResultReport(anyLong(), anyLong(), anyLong(), any());
        RemoteEndpoint.Basic basicRemote = mock(RemoteEndpoint.Basic.class);
        when(dispatchService.artifactOwnerForInbound(100L, 55L))
                .thenReturn(new com.aliyun.autowonder.artifact.ArtifactOwnerRef(
                        ExecutionSourceType.WORKITEM, 200L));
        stubAcceptedDecision();

        router.route(sessionWithBasic(1L, 10L, 100L, basicRemote),
                "{\"type\":\"TASK_RESULT\",\"dispatchId\":55,\"success\":true,\"resultSummary\":\"done\","
                        + "\"debugLog\":{\"status\":\"UPLOADED\"}}");

        verify(basicRemote).sendText(argThat(text -> text.contains("\"accepted\":true")));
    }

    @Test
    void debugLogRecordingFailureWarnsWithReasonToken() throws Exception {
        com.aliyun.autowonder.debuglog.DebugLogService debugLogService =
                mock(com.aliyun.autowonder.debuglog.DebugLogService.class);
        router.setDebugLogService(debugLogService);
        doThrow(new RuntimeException("db down")).when(debugLogService)
                .recordTaskResultReport(anyLong(), anyLong(), anyLong(), any());
        RemoteEndpoint.Basic basicRemote = mock(RemoteEndpoint.Basic.class);
        when(dispatchService.artifactOwnerForInbound(100L, 55L))
                .thenReturn(new com.aliyun.autowonder.artifact.ArtifactOwnerRef(
                        ExecutionSourceType.WORKITEM, 200L));
        stubAcceptedDecision();

        // Issue 2：catch-all warn 补 reason token，与服务侧措辞一致、供 grep 统一。
        List<String> warns = captureRouterWarns(() -> router.route(
                sessionWithBasic(1L, 10L, 100L, basicRemote),
                "{\"type\":\"TASK_RESULT\",\"dispatchId\":55,\"success\":true,\"resultSummary\":\"done\","
                        + "\"debugLog\":{\"status\":\"UPLOADED\"}}"));

        assertTrue(warns.stream().anyMatch(m -> m.contains("debug log report ignored")
                        && m.contains("dispatchId=55")
                        && m.contains("reason=DEBUG_LOG_REPORT_IGNORED")),
                "catch-all warn 必须带 reason token：" + warns);
        verify(basicRemote).sendText(argThat(text -> text.contains("\"accepted\":true")));
    }

    @Test
    void taskResultWithoutDebugLogSegmentDoesNotTouchDebugService() {
        com.aliyun.autowonder.debuglog.DebugLogService debugLogService =
                mock(com.aliyun.autowonder.debuglog.DebugLogService.class);
        router.setDebugLogService(debugLogService);
        RemoteEndpoint.Basic basicRemote = mock(RemoteEndpoint.Basic.class);
        // owner 必须非空：否则 guard 在 owner==null 处短路，测不到「段缺失」这条路径
        when(dispatchService.artifactOwnerForInbound(100L, 55L))
                .thenReturn(new com.aliyun.autowonder.artifact.ArtifactOwnerRef(
                        ExecutionSourceType.WORKITEM, 200L));
        stubAcceptedDecision();

        router.route(sessionWithBasic(1L, 10L, 100L, basicRemote),
                "{\"type\":\"TASK_RESULT\",\"dispatchId\":55,\"success\":true,\"resultSummary\":\"done\"}");

        verifyNoInteractions(debugLogService);
    }

    /** 捕获 InboundFrameRouter 在 action 执行期间产生的 WARN 级格式化消息。 */
    @Test
    void legacyRetryableResultDoesNotAckAndDeleteTheOldRuntimeOutbox() throws Exception {
        var coordinator=mock(com.aliyun.autowonder.dispatch.DispatchResultCoordinator.class);
        router.setResultCoordinator(coordinator);
        var recovery=mock(com.aliyun.autowonder.dispatch.DispatchRecoveryService.class);
        router.setRecovery(recovery);
        when(recovery.cancelRequested(anyLong(),anyLong())).thenReturn(true);
        when(coordinator.handle(eq(100L),eq(1L),any())).thenAnswer(call ->
                com.aliyun.autowonder.dispatch.DispatchResultCoordinator.retry(call.getArgument(2),"RESULT_UPGRADE_REQUIRED"));
        RemoteEndpoint.Basic remote=mock(RemoteEndpoint.Basic.class);
        router.route(sessionWithBasic(1L,10L,100L,remote),"{\"type\":\"TASK_RESULT\",\"dispatchId\":55,\"success\":true}");
        verify(coordinator).handle(eq(100L),eq(1L),argThat(frame -> frame.getLongValue("dispatchId")==55));
        verifyNoInteractions(dispatchService,handoffService,recovery);
        verify(remote,never()).sendText(anyString());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void decidedResultReturnsPersistedHandoffAndAckWithoutRunningBusinessLogic(boolean legacy) throws Exception {
        var coordinator=mock(com.aliyun.autowonder.dispatch.DispatchResultCoordinator.class);
        router.setResultCoordinator(coordinator);
        JSONObject ack=JSONObject.parseObject("{\"type\":\"TASK_RESULT_ACK\",\"accepted\":false,\"disposition\":\"REJECTED\"}");
        JSONObject handoff=JSONObject.parseObject("{\"type\":\"TASK_HANDOFF_RESULT\",\"downstreamDispatchId\":56}");
        when(coordinator.handle(eq(100L),eq(1L),any())).thenReturn(
                new com.aliyun.autowonder.dispatch.DispatchResultCoordinator.Outcome(ack,handoff));
        RemoteEndpoint.Basic remote=mock(RemoteEndpoint.Basic.class);
        JSONObject input=JSONObject.parseObject("{\"type\":\"TASK_RESULT\",\"dispatchId\":55}");
        if (!legacy) { input.put("resultProtocolVersion",2); input.put("resultId","b55aa1a7-43d5-4452-b39a-278554b67942"); }
        router.route(sessionWithBasic(1L,10L,100L,remote),input.toJSONString());
        JSONObject expected=legacy ? JSONObject.parseObject("{\"type\":\"TASK_RESULT_ACK\",\"dispatchId\":55,\"accepted\":false}") : ack;
        verify(remote).sendText(argThat(text -> expected.equals(JSONObject.parseObject(text))));
        assertEquals("REJECTED", ack.getString("disposition"));
        verify(remote).sendText(handoff.toJSONString());
        verifyNoInteractions(dispatchService,handoffService);
    }

    @Test
    void canceledGuidanceWithoutDispatchIdCannotApplyLateWorkflowPlan() {
        var recovery = mock(com.aliyun.autowonder.dispatch.DispatchRecoveryService.class);
        router.setRecovery(recovery);
        when(recovery.cancelRequested(100L, 42L)).thenReturn(true);
        router.route(session(1L, 10L, 100L), "{\"type\":\"TASK_GUIDANCE_ACK\",\"guidanceId\":77,\"status\":\"APPLIED\",\"workflowPlan\":{}}");
        verify(guidanceService, never()).acknowledge(anyLong(), anyLong(), anyLong(), anyString(), any(), any());
        verifyNoInteractions(handoffService, artifactService);
    }

    @BeforeEach
    void setUp() {
        dispatchService = mock(DispatchService.class);
        artifactService = mock(ArtifactService.class);
        presenceManager = mock(PresenceManager.class);
        handoffService = mock(HandoffService.class);
        drainScheduler = mock(DispatchDrainScheduler.class);
        pauseService = mock(DispatchPauseService.class);
        guidanceService = mock(GuidanceService.class);
        when(guidanceService.bindingForInboundAcknowledgement(100L, 1L, 77L))
                .thenReturn(new GuidanceService.InboundAcknowledgementBinding(42L,
                        new ArtifactOwnerRef(ExecutionSourceType.WORKITEM, 200L)));
        capabilityGuard = mock(ScheduledTaskCapabilityGuard.class);
        router = new InboundFrameRouter(dispatchService, artifactService, presenceManager,
                handoffService, drainScheduler, pauseService, guidanceService);
        ReflectionTestUtils.setField(router, "capabilityGuard", capabilityGuard);
        when(presenceManager.publishHeartbeat(anyLong(), anyLong(), any(), any(), anyCollection(),
                any(), any())).thenReturn(PresenceManager.SessionMutationResult.APPLIED);
    }

    @Test
    void inventoryHeartbeatAcceptsWideCapacityAndDynamicInventoryLimits() throws Exception {
        Session ws = mock(Session.class);
        var es = new ExecutorSession(1L, 10L, 100L, 1, ws);
        var ids = java.util.stream.LongStream.rangeClosed(1, 60).boxed().toList();
        var json = new JSONObject();
        json.put("type", "HEARTBEAT");
        json.put("maxConcurrentDispatches", 9999);
        json.put("protocolFeatures", java.util.List.of("dispatch_inventory_v1"));
        json.put("runningDispatchIds", ids);
        json.put("ownedDispatchIds", ids);
        json.put("runningConversationTurnIds", ids);
        json.put("dispatchInventoryReady", true);

        router.route(es, json.toJSONString());

        ArgumentCaptor<ExecutorDispatchSnapshot> snapshot = ArgumentCaptor.forClass(ExecutorDispatchSnapshot.class);
        verify(presenceManager).publishHeartbeat(eq(1L), eq(10L), eq(es.getSessionId()), snapshot.capture(),
                anyCollection(), isNull(), isNull());
        assertEquals(9999, snapshot.getValue().capacity());
        assertEquals(60, snapshot.getValue().runningDispatchIds().size());
        assertEquals(60, snapshot.getValue().ownedDispatchIds().size());
        verify(ws, never()).close();
    }

    @Test
    void inventoryHeartbeatRejectsCapacityAboveTheWideLimit() throws Exception {
        Session ws = mock(Session.class);
        var es = new ExecutorSession(1L, 10L, 100L, ws);
        router.route(es, heartbeat("maxConcurrentDispatches", 10000));
        verify(ws).close();
        verify(presenceManager).recordProtocolError(eq(1L), eq(10L), eq(es.getSessionId()),
                startsWith("EXECUTOR_PROTOCOL_INCOMPATIBLE:"));
    }

    @Test
    void inventoryHeartbeatRejectsInventoryBeyondTheDynamicLimit() throws Exception {
        Session ws = mock(Session.class);
        var es = new ExecutorSession(1L, 10L, 100L, ws);
        var ids = java.util.stream.LongStream.rangeClosed(1, 61).boxed().toList();
        router.route(es, heartbeat("maxConcurrentDispatches", 60, "runningDispatchIds", ids));
        verify(ws).close();
        verify(presenceManager).recordProtocolError(eq(1L), eq(10L), eq(es.getSessionId()),
                startsWith("EXECUTOR_PROTOCOL_INCOMPATIBLE:"));
    }

    @Test
    void inventoryHeartbeatRejectsNonNumericCapacity() throws Exception {
        Session ws = mock(Session.class);
        var es = new ExecutorSession(1L, 10L, 100L, ws);
        router.route(es, heartbeat("maxConcurrentDispatches", "ten"));
        verify(ws).close();
        verify(presenceManager).recordProtocolError(eq(1L), eq(10L), eq(es.getSessionId()),
                startsWith("EXECUTOR_PROTOCOL_INCOMPATIBLE:"));
    }

    @Test
    void legacyHeartbeatTruncatesRunningDispatchesAtTheHistoricalLimit() {
        var ids = java.util.stream.LongStream.rangeClosed(1, 51).boxed().toList();
        var json = new JSONObject();
        json.put("type", "HEARTBEAT");
        json.put("runningDispatchIds", ids);
        var es = session(1L, 10L, 100L);

        router.route(es, json.toJSONString());

        ArgumentCaptor<ExecutorDispatchSnapshot> snapshot = ArgumentCaptor.forClass(ExecutorDispatchSnapshot.class);
        verify(presenceManager).publishHeartbeat(eq(1L), eq(10L), eq(es.getSessionId()), snapshot.capture(),
                isNull(), isNull(), isNull());
        assertEquals(50, snapshot.getValue().runningDispatchIds().size());
    }

    @Test
    void legacyHeartbeatReadsConversationTurnObjects() {
        var json = new JSONObject();
        json.put("type", "HEARTBEAT");
        json.put("runningConversationTurns", java.util.List.of(java.util.Map.of("turnId", 77)));
        var es = session(1L, 10L, 100L);

        router.route(es, json.toJSONString());

        ArgumentCaptor<ExecutorDispatchSnapshot> snapshot = ArgumentCaptor.forClass(ExecutorDispatchSnapshot.class);
        verify(presenceManager).publishHeartbeat(eq(1L), eq(10L), eq(es.getSessionId()), snapshot.capture(),
                isNull(), isNull(), isNull());
        assertEquals(java.util.Set.of(77L), snapshot.getValue().runningConversationTurnIds());
    }

    private String heartbeat(Object... fields) {
        JSONObject json = new JSONObject();
        json.put("type", "HEARTBEAT");
        json.put("maxConcurrentDispatches", 1);
        json.put("protocolFeatures", java.util.List.of("dispatch_inventory_v1"));
        json.put("runningDispatchIds", java.util.List.of());
        json.put("ownedDispatchIds", java.util.List.of());
        json.put("runningConversationTurnIds", java.util.List.of());
        json.put("dispatchInventoryReady", true);
        boolean ownedExplicit = false;
        for (int i = 0; i < fields.length; i += 2) {
            String key = (String) fields[i];
            json.put(key, fields[i + 1]);
            if ("ownedDispatchIds".equals(key)) ownedExplicit = true;
        }
        if (!ownedExplicit && json.get("runningDispatchIds") instanceof java.util.Collection<?>) {
            json.put("ownedDispatchIds", json.get("runningDispatchIds"));
        }
        return json.toJSONString();
    }

    private ExecutorSession session(long executorId, long agentId, long tenantId) {
        return new ExecutorSession(executorId, agentId, tenantId, mock(Session.class));
    }

    private ExecutorSession sessionWithBasic(long executorId, long agentId, long tenantId,
            RemoteEndpoint.Basic basicRemote) {
        Session session = mock(Session.class);
        when(session.isOpen()).thenReturn(true);
        when(session.getBasicRemote()).thenReturn(basicRemote);
        return new ExecutorSession(executorId, agentId, tenantId, session);
    }

    private LeaseRoutingFixture leaseRoutingFixture() {
        RedisManager redisManager = mock(RedisManager.class);
        java.util.Map<Object, Object> values = new java.util.HashMap<>();
        when(redisManager.get(any())).thenAnswer(invocation -> values.get(invocation.getArgument(0)));
        doAnswer(invocation -> {
            values.put(invocation.getArgument(0), invocation.getArgument(1));
            return true;
        }).when(redisManager).set(any(), any(), anyInt());
        doAnswer(invocation -> {
            values.remove(invocation.getArgument(0));
            return 1L;
        }).when(redisManager).del(any());

        ExecutorRegistry registry = spy(new ExecutorRegistry(redisManager));
        DispatchService service = new DispatchService(null, null, null, null, null, null, null,
                null, null, null, null, null, null, registry);
        InboundFrameRouter registryRouter = new InboundFrameRouter(service, artifactService,
                presenceManager, handoffService, drainScheduler, pauseService, guidanceService);
        return new LeaseRoutingFixture(registryRouter, registry);
    }

    private record LeaseRoutingFixture(InboundFrameRouter router, ExecutorRegistry registry) {
    }

    @Test
    void taskResultReplyUsesTheSameSerializedBasicWriterAsDispatchFrames() throws Exception {
        RemoteEndpoint.Async asyncRemote = mock(RemoteEndpoint.Async.class);
        RemoteEndpoint.Basic basicRemote = mock(RemoteEndpoint.Basic.class);
        Session ws = mock(Session.class);
        when(ws.getAsyncRemote()).thenReturn(asyncRemote);
        when(ws.getBasicRemote()).thenReturn(basicRemote);
        when(ws.isOpen()).thenReturn(true);
        var coordinator = mock(com.aliyun.autowonder.dispatch.DispatchResultCoordinator.class);
        router.setResultCoordinator(coordinator);
        JSONObject ack = JSONObject.parseObject("{\"type\":\"TASK_RESULT_ACK\",\"dispatchId\":55,\"accepted\":true}");
        when(coordinator.handle(eq(100L),eq(1L),any())).thenReturn(
                new com.aliyun.autowonder.dispatch.DispatchResultCoordinator.Outcome(ack,null));

        router.route(new ExecutorSession(1L, 10L, 100L, ws),
                "{\"type\":\"TASK_RESULT\",\"dispatchId\":55,\"success\":true,\"resultSummary\":\"done\"," +
                        "\"checkpointReceiptVersion\":1,\"checkpointSeq\":7,\"checkpointSha256\":\"sha256:abc\"}");

        verify(basicRemote).sendText(argThat(text -> text.contains("TASK_RESULT_ACK")
                && text.contains("55")));
        verify(asyncRemote, never()).sendText(anyString());
    }

    @Test
    void reconnectAfterContainerRestartHasFreshHeartbeatIdentity() {
        Session before = mock(Session.class);
        Session after = mock(Session.class);
        when(before.getId()).thenReturn("0");
        when(after.getId()).thenReturn("0");
        var replacement = new ExecutorSession(1L, 10L, 100L, after);
        router.route(new ExecutorSession(1L, 10L, 100L, before), heartbeat());
        router.route(replacement, heartbeat());
        router.route(replacement, heartbeat());

        var ids = ArgumentCaptor.forClass(String.class);
        var snapshots = ArgumentCaptor.forClass(ExecutorDispatchSnapshot.class);
        verify(presenceManager, times(3)).publishHeartbeat(eq(1L), eq(10L), ids.capture(),
                snapshots.capture(), any(), any(), any());
        var published = ids.getAllValues();
        assertEquals(published, snapshots.getAllValues().stream().map(ExecutorDispatchSnapshot::sessionId).toList());
        org.junit.jupiter.api.Assertions.assertNotEquals(published.get(0), published.get(1));
        assertEquals(published.get(1), published.get(2));
    }

    @Test
    void computeInventoryValidSubsetRetainsOwners() {
        var es = session(1L, 10L, 100L);
        router.route(es, heartbeat(
                "runningConversationTurnIds", List.of(10L, 20L),
                "computingConversationTurnIds", List.of(10L),
                "protocolFeatures", List.of("dispatch_inventory_v1", "CONVERSATION_COMPUTE_INVENTORY_V1")));
        ArgumentCaptor<ExecutorDispatchSnapshot> snapshot = ArgumentCaptor.forClass(ExecutorDispatchSnapshot.class);
        verify(presenceManager).publishHeartbeat(eq(1L), eq(10L), eq(es.getSessionId()), snapshot.capture(), any(), isNull(), isNull());
        assertEquals(java.util.Set.of(10L), snapshot.getValue().capacityConversationTurnIds());
        assertEquals(java.util.Set.of(10L,20L), snapshot.getValue().runningConversationTurnIds());
    }

    @Test
    void malformedComputeInventoryFallsBackWithoutClosingSession() throws Exception {
        for (Object invalid : List.of(List.of(30L), List.of(10L,10L), List.of(-1L), List.of("10"),
                List.of(1.5), "[]", java.util.Collections.nCopies(51,10L))) {
            reset(presenceManager);
            ExecutorSession es = session(1L, 10L, 100L);
            router.route(es, heartbeat("runningConversationTurnIds", List.of(10L,20L),
                    "computingConversationTurnIds", invalid,
                    "protocolFeatures", List.of("dispatch_inventory_v1", "CONVERSATION_COMPUTE_INVENTORY_V1")));
            ArgumentCaptor<ExecutorDispatchSnapshot> snapshot = ArgumentCaptor.forClass(ExecutorDispatchSnapshot.class);
            verify(presenceManager).publishHeartbeat(eq(1L), eq(10L), eq(es.getSessionId()), snapshot.capture(), any(), isNull(), isNull());
            assertEquals(java.util.Set.of(10L,20L), snapshot.getValue().capacityConversationTurnIds());
            verify(es.getSession(), never()).close();
        }
    }

    @Test
    void heartbeatWithoutInventoryProtocolRemainsOnlineWithoutAuthoritativeReconciliation() throws Exception {
        Session ws = mock(Session.class);
        when(ws.getId()).thenReturn("legacy-session");
        var reconciler = mock(com.aliyun.autowonder.dispatch.DispatchRuntimeReconciler.class);
        router.setRuntimeReconciler(reconciler);

        var es = new ExecutorSession(1L, 10L, 100L, 10, ws);
        router.route(es,
                "{\"type\":\"HEARTBEAT\",\"maxConcurrentDispatches\":10,"
                        + "\"runningDispatchIds\":[55,56],\"runningConversationTurnIds\":[77]} ");

        ArgumentCaptor<ExecutorDispatchSnapshot> snapshot = ArgumentCaptor.forClass(ExecutorDispatchSnapshot.class);
        verify(presenceManager).publishHeartbeat(eq(1L), eq(10L), eq(es.getSessionId()),
                snapshot.capture(), isNull(), isNull(), isNull());
        assertFalse(snapshot.getValue().inventoryReady());
        assertEquals(java.util.Set.of(55L, 56L), snapshot.getValue().runningDispatchIds());
        verify(dispatchService).renewActiveLeases(100L, 1L, java.util.List.of(55L, 56L));
        verify(drainScheduler).request(10L);
        verify(reconciler, never()).request(anyLong(), anyLong(), anyLong(), anyString());
        verify(ws, never()).close();
    }

    @Test
    void legacyHeartbeatWithoutConversationReportPreservesUnknownActivity() {
        var es = session(1L, 10L, 100L);
        router.route(es, "{\"type\":\"HEARTBEAT\"}");
        ArgumentCaptor<ExecutorDispatchSnapshot> snapshot = ArgumentCaptor.forClass(ExecutorDispatchSnapshot.class);
        verify(presenceManager).publishHeartbeat(eq(1L), eq(10L), eq(es.getSessionId()),
                snapshot.capture(), isNull(), isNull(), isNull());
        assertFalse(snapshot.getValue().hasConversationActivityReport());
    }

    @Test
    void legacyHeartbeatWithEmptyConversationReportPreservesKnownIdleActivity() {
        var es = session(1L, 10L, 100L);
        router.route(es,
                "{\"type\":\"HEARTBEAT\",\"runningConversationTurnIds\":[]}");
        ArgumentCaptor<ExecutorDispatchSnapshot> snapshot = ArgumentCaptor.forClass(ExecutorDispatchSnapshot.class);
        verify(presenceManager).publishHeartbeat(eq(1L), eq(10L), eq(es.getSessionId()),
                snapshot.capture(), isNull(), isNull(), isNull());
        assertTrue(snapshot.getValue().hasConversationActivityReport());
        assertTrue(snapshot.getValue().runningConversationTurnIds().isEmpty());
    }

    @Test
    void heartbeatPreservesCapabilitiesBeyondLegacyTwentyEntryLimit() {
        var features = new java.util.ArrayList<String>();
        for (int i = 0; i < 20; i++) features.add("CAPABILITY_" + i);
        features.add("EXECUTOR_UPDATE_V1");
        var es = session(1L, 10L, 100L);
        router.route(es, heartbeat("protocolFeatures", features));
        verify(presenceManager).publishHeartbeat(eq(1L), eq(10L), eq(es.getSessionId()), any(),
                eq(features), isNull(), isNull());
    }

    @Test
    void heartbeatCapabilityParsingRemainsBounded() {
        var features = new java.util.ArrayList<String>();
        for (int i = 0; i < 80; i++) features.add("CAPABILITY_" + i);
        var es = session(1L, 10L, 100L);
        router.route(es, heartbeat("protocolFeatures", features));
        verify(presenceManager).publishHeartbeat(eq(1L), eq(10L), eq(es.getSessionId()), any(),
                eq(features.subList(0, 64)), isNull(), isNull());
    }

    @Test
    void heartbeatRoutesProtocolFeaturesWithoutRequiringActivityReport() {
        var es = session(1L, 10L, 100L);
        router.route(es,
                heartbeat("protocolFeatures", java.util.List.of(
                        "dispatch_inventory_v1", "AGENT_ENVIRONMENT_VARIABLES_V1")));

        verify(presenceManager).publishHeartbeat(eq(1L), eq(10L), eq(es.getSessionId()), any(),
                eq(java.util.List.of("dispatch_inventory_v1", "AGENT_ENVIRONMENT_VARIABLES_V1")),
                isNull(), isNull());
    }

    @Test
    void inventoryHeartbeatStoresCurrentSessionSnapshotAndRefreshesCapacity() {
        Session ws = mock(Session.class);
        when(ws.getId()).thenReturn("session-1");
        ExecutorSession es = new ExecutorSession(1L, 10L, 100L, 1, ws);

        router.route(es, "{\"type\":\"HEARTBEAT\",\"maxConcurrentDispatches\":10,"
                + "\"protocolFeatures\":[\"dispatch_inventory_v1\"],"
                + "\"runningDispatchIds\":[55],\"ownedDispatchIds\":[55,56],"
                + "\"runningConversationTurnIds\":[77],\"dispatchInventoryReady\":true}");

        ArgumentCaptor<ExecutorDispatchSnapshot> snapshot = ArgumentCaptor.forClass(ExecutorDispatchSnapshot.class);
        verify(presenceManager).publishHeartbeat(eq(1L), eq(10L), eq(es.getSessionId()),
                snapshot.capture(), eq(java.util.List.of("dispatch_inventory_v1")), isNull(), isNull());
        assertEquals(es.getSessionId(), snapshot.getValue().sessionId());
        assertEquals(10, snapshot.getValue().capacity());
        assertEquals(java.util.Set.of(55L), snapshot.getValue().runningDispatchIds());
        assertEquals(java.util.Set.of(55L, 56L), snapshot.getValue().ownedDispatchIds());
        assertTrue(snapshot.getValue().inventoryReady());
        verify(dispatchService).renewActiveLeases(100L, 1L, java.util.List.of(55L));
    }

    @Test
    void staleSessionHeartbeatIsClosedBeforeAnyDownstreamEffects() throws Exception {
        Session ws = mock(Session.class);
        when(ws.getId()).thenReturn("session-old");
        when(presenceManager.publishHeartbeat(anyLong(), anyLong(), any(), any(), anyCollection(),
                any(), any())).thenReturn(PresenceManager.SessionMutationResult.STALE_SESSION);

        router.route(new ExecutorSession(1L, 10L, 100L, 1, ws), heartbeat());

        verify(ws).close();
        verify(dispatchService, never()).renewActiveLeases(anyLong(), anyLong(), any());
        verify(drainScheduler, never()).request(anyLong());
    }

    @Test
    void readyInventoryRequestsSessionFencedReconciliationInsteadOfDirectDrain() {
        Session ws = mock(Session.class);
        when(ws.getId()).thenReturn("session-1");
        var reconciler = mock(com.aliyun.autowonder.dispatch.DispatchRuntimeReconciler.class);
        router.setRuntimeReconciler(reconciler);

        var es = new ExecutorSession(1L, 10L, 100L, 1, ws);
        router.route(es,
                "{\"type\":\"HEARTBEAT\",\"maxConcurrentDispatches\":10,"
                        + "\"protocolFeatures\":[\"dispatch_inventory_v1\"],"
                        + "\"runningDispatchIds\":[],\"ownedDispatchIds\":[],"
                        + "\"runningConversationTurnIds\":[],\"dispatchInventoryReady\":true}");

        verify(reconciler).request(100L, 1L, 10L, es.getSessionId());
        verify(drainScheduler, never()).request(anyLong());
    }

    @Test
    void authenticatedManagedHeartbeatReconcilesOwnedIdleDispatchWithoutRenewingLegacyLeases() {
        Session ws = mock(Session.class);
        when(ws.getId()).thenReturn("managed-session");
        var ownership = mock(com.aliyun.autowonder.dispatch.ExecutionOwnershipService.class);
        when(ownership.isManagedBinding(100L, 1L)).thenReturn(true);
        router.setManagedExecution(ownership, null);
        var reconciler = mock(com.aliyun.autowonder.dispatch.DispatchRuntimeReconciler.class);
        router.setRuntimeReconciler(reconciler);
        var session = new ExecutorSession(1L, 10L, 100L, 1, ws);
        session.setManagedPrincipal(new com.aliyun.autowonder.dispatch.ExecutionWorkerAuthFilter.WorkerPrincipal(
                100L, 1L, 90L, 2L, "test"));

        router.route(session, """
                {"type":"HEARTBEAT","maxConcurrentDispatches":1,"protocolFeatures":["dispatch_inventory_v1"],
                 "runningDispatchIds":[],"ownedDispatchIds":[55],"runningConversationTurnIds":[],"dispatchInventoryReady":true}
                """);

        verify(reconciler).request(100L, 1L, 10L, session.getSessionId());
        router.route(session, """
                {"type":"HEARTBEAT","maxConcurrentDispatches":1,"protocolFeatures":["dispatch_inventory_v1"],
                 "runningDispatchIds":[],"ownedDispatchIds":[],"runningConversationTurnIds":[],"dispatchInventoryReady":true}
                """);
        verify(reconciler, times(2)).request(100L, 1L, 10L, session.getSessionId());
        verify(dispatchService, never()).renewActiveLeases(anyLong(), anyLong(), any());
    }

    @Test
    void completeInventoryRejectsRunningDispatchMissingFromOwnedSet() throws Exception {
        Session ws = mock(Session.class);
        when(ws.getId()).thenReturn("session-1");
        ExecutorSession es = new ExecutorSession(1L, 10L, 100L, 1, ws);

        router.route(es, "{\"type\":\"HEARTBEAT\",\"maxConcurrentDispatches\":10,"
                + "\"protocolFeatures\":[\"dispatch_inventory_v1\"],"
                + "\"runningDispatchIds\":[55],\"ownedDispatchIds\":[],"
                + "\"runningConversationTurnIds\":[],\"dispatchInventoryReady\":true}");

        verify(ws).close();
        verify(presenceManager, never()).publishHeartbeat(anyLong(), anyLong(), any(), any(),
                anyCollection(), any(), any());
        verify(dispatchService, never()).renewActiveLeases(anyLong(), anyLong(), any());
    }

    @Test
    void heartbeatRecordsReportedRuntimeVersion() {
        var es = session(1L, 10L, 100L);
        router.route(es,
                heartbeat("version", "0.2.152"));

        verify(presenceManager).publishHeartbeat(eq(1L), eq(10L), eq(es.getSessionId()), any(),
                anyCollection(), eq("0.2.152"), isNull());
    }

    @Test
    void heartbeatWithoutVersionPassesNullThroughToPresence() {
        var es = session(1L, 10L, 100L);
        router.route(es, heartbeat());

        verify(presenceManager).publishHeartbeat(eq(1L), eq(10L), eq(es.getSessionId()), any(),
                anyCollection(), isNull(), isNull());
    }

    @Test
    void heartbeatRejectedByTombstoneSkipsVersionRecording() {
        when(presenceManager.publishHeartbeat(eq(1L), eq(10L), any(), any(), anyCollection(),
                any(), any())).thenReturn(PresenceManager.SessionMutationResult.DELETED);

        router.route(session(1L, 10L, 100L),
                heartbeat("version", "0.2.152"));

        verify(presenceManager).publishHeartbeat(eq(1L), eq(10L), any(), any(),
                anyCollection(), eq("0.2.152"), isNull());
    }

    @Test
    void heartbeatRecordsReportedModel() {
        var es = session(1L, 10L, 100L);
        router.route(es,
                heartbeat("model", "qoder3-coder-plus"));

        verify(presenceManager).publishHeartbeat(eq(1L), eq(10L), eq(es.getSessionId()), any(),
                anyCollection(), isNull(), eq("qoder3-coder-plus"));
    }

    @Test
    void heartbeatWithoutModelPassesNullThroughToPresence() {
        var es = session(1L, 10L, 100L);
        router.route(es, heartbeat());

        verify(presenceManager).publishHeartbeat(eq(1L), eq(10L), eq(es.getSessionId()), any(),
                anyCollection(), isNull(), isNull());
    }

    @Test
    void heartbeatRejectedByTombstoneSkipsModelRecording() {
        when(presenceManager.publishHeartbeat(eq(1L), eq(10L), any(), any(), anyCollection(),
                any(), any())).thenReturn(PresenceManager.SessionMutationResult.DELETED);

        router.route(session(1L, 10L, 100L),
                heartbeat("model", "qoder3-coder-plus"));

        verify(presenceManager).publishHeartbeat(eq(1L), eq(10L), any(), any(),
                anyCollection(), isNull(), eq("qoder3-coder-plus"));
    }

    @Test
    void heartbeatWithExplicitEmptyRunningDispatchIdsPassesKnownEmptyLease() {
        router.route(session(1L, 10L, 100L),
                heartbeat("runningDispatchIds", java.util.List.of()));

        verify(dispatchService).renewActiveLeases(100L, 1L, java.util.List.of());
    }

    @Test
    void heartbeatWithStringifiedRunningDispatchIdsIsRejected() throws Exception {
        Session ws = mock(Session.class);
        var es = new ExecutorSession(1L, 10L, 100L, ws);
        router.route(es,
                heartbeat("runningDispatchIds", "[]"));
        verify(ws).close();
        verify(presenceManager).recordProtocolError(eq(1L), eq(10L), eq(es.getSessionId()), startsWith("EXECUTOR_PROTOCOL_INCOMPATIBLE:"));
    }

    @Test
    void heartbeatWithNonnumericRunningDispatchIdIsRejected() throws Exception {
        Session ws = mock(Session.class);
        var es = new ExecutorSession(1L, 10L, 100L, ws);
        router.route(es,
                heartbeat("runningDispatchIds", java.util.List.of("not-a-number")));
        verify(ws).close();
        verify(presenceManager).recordProtocolError(eq(1L), eq(10L), eq(es.getSessionId()), startsWith("EXECUTOR_PROTOCOL_INCOMPATIBLE:"));
    }

    @Test
    void heartbeatRejectedByTombstoneClosesSessionAndSkipsDownstream() throws Exception {
        Session ws = mock(Session.class);
        ExecutorSession es = new ExecutorSession(1L, 10L, 100L, ws);
        when(presenceManager.publishHeartbeat(eq(1L), eq(10L), any(), any(), anyCollection(),
                any(), any())).thenReturn(PresenceManager.SessionMutationResult.DELETED);

        router.route(es, heartbeat());

        verify(ws).close();
        verify(dispatchService, never()).renewActiveLeases(anyLong(), anyLong(), any());
        verify(drainScheduler, never()).request(anyLong());
    }

    @Test
    void taskAckCallsOnAck() {
        router.route(session(1L, 10L, 100L), "{\"type\":\"TASK_ACK\",\"dispatchId\":55}");
        verify(dispatchService).onAck(100L, 55L);
        verify(guidanceService).deliverQueuedForDispatch(100L, 55L);
    }

    @Test
    void taskPausedRequiresDurableCheckpointReceipt() {
        when(pauseService.onPaused(100L, 1L, 55L, 42L, "sha256:abc")).thenReturn(true);
        router.route(session(1L, 10L, 100L),
                "{\"type\":\"TASK_PAUSED\",\"dispatchId\":55," +
                        "\"checkpointSeq\":42,\"checkpointSha256\":\"sha256:abc\"}");
        verify(pauseService).onPaused(100L, 1L, 55L, 42L, "sha256:abc");
        verify(guidanceService).requeueDeliveredForDispatch(100L, 55L);
    }

    @Test
    void taskPausedWithoutDurableReceiptAcknowledgesWithoutConfirmingTheCheckpoint() throws Exception {
        RemoteEndpoint.Basic basicRemote = mock(RemoteEndpoint.Basic.class);
        when(pauseService.onPaused(100L, 1L, 55L, 42L, "sha256:abc")).thenReturn(false);

        router.route(sessionWithBasic(1L, 10L, 100L, basicRemote),
                "{\"type\":\"TASK_PAUSED\",\"dispatchId\":55," +
                        "\"checkpointSeq\":42,\"checkpointSha256\":\"sha256:abc\"}");

        verify(basicRemote).sendText(argThat(text -> text.contains("\"accepted\":false")
                && !text.contains("pauseCheckpointConfirmed")));
        verify(guidanceService, never()).requeueDeliveredForDispatch(anyLong(), anyLong());
    }

    @Test
    void taskPauseFailedRecordsFailure() {
        router.route(session(1L, 10L, 100L),
                "{\"type\":\"TASK_PAUSE_FAILED\",\"dispatchId\":55," +
                        "\"error\":\"checkpoint upload failed\"}");
        verify(pauseService).onPauseFailed(100L, 1L, 55L, "checkpoint upload failed");
    }

    @Test
    void guidanceAckUpdatesDurableGuidance() {
        router.route(session(1L, 10L, 100L),
                "{\"type\":\"TASK_GUIDANCE_ACK\",\"guidanceId\":77,\"status\":\"APPLIED\"}");
        verify(guidanceService).acknowledge(100L, 1L, 77L, "APPLIED", null, null);
    }

    @Test
    void scheduledGuidanceAckWithoutDispatchIdFailsBeforeAcknowledgementWhenUnavailable() {
        when(guidanceService.bindingForInboundAcknowledgement(100L, 1L, 77L))
                .thenReturn(new GuidanceService.InboundAcknowledgementBinding(88L,
                        new ArtifactOwnerRef(ExecutionSourceType.SCHEDULED_TASK_RUN, 200L)));
        doThrow(new BizException(ErrorCode.SCHEDULED_TASK_SCHEMA_NOT_READY))
                .when(capabilityGuard).requireAvailable("daemon");

        BizException failure = assertThrows(BizException.class, () -> router.route(
                session(1L, 10L, 100L),
                "{\"type\":\"TASK_GUIDANCE_ACK\",\"guidanceId\":77,\"status\":\"APPLIED\"}"));

        assertEquals("30006", failure.getCode());
        verify(guidanceService, never()).acknowledge(anyLong(), anyLong(), anyLong(),
                any(), any(), any());
    }

    @Test
    void workitemGuidanceAckWithoutDispatchIdDoesNotCallScheduledGuard() {
        when(guidanceService.bindingForInboundAcknowledgement(100L, 1L, 77L))
                .thenReturn(new GuidanceService.InboundAcknowledgementBinding(42L,
                        new ArtifactOwnerRef(ExecutionSourceType.WORKITEM, 200L)));

        router.route(session(1L, 10L, 100L),
                "{\"type\":\"TASK_GUIDANCE_ACK\",\"guidanceId\":77,\"status\":\"APPLIED\"}");

        verify(guidanceService).acknowledge(100L, 1L, 77L, "APPLIED", null, null);
        verifyNoInteractions(capabilityGuard);
    }

    @Test
    void scheduledGuidanceAckIgnoresUnrelatedWorkitemDispatchIdBeforeAnySideEffect() {
        InteractionWorkflowService workflowService = mock(InteractionWorkflowService.class);
        InboundFrameRouter workflowRouter = new InboundFrameRouter(dispatchService, artifactService,
                presenceManager, handoffService, drainScheduler, pauseService, guidanceService,
                workflowService, null, null);
        ReflectionTestUtils.setField(workflowRouter, "capabilityGuard", capabilityGuard);
        when(guidanceService.bindingForInboundAcknowledgement(100L, 1L, 77L))
                .thenReturn(new GuidanceService.InboundAcknowledgementBinding(88L,
                        new ArtifactOwnerRef(ExecutionSourceType.SCHEDULED_TASK_RUN, 200L)));
        when(dispatchService.artifactOwnerForInbound(100L, 42L))
                .thenReturn(new ArtifactOwnerRef(ExecutionSourceType.WORKITEM, 42L));
        doThrow(new BizException(ErrorCode.SCHEDULED_TASK_SCHEMA_NOT_READY))
                .when(capabilityGuard).requireAvailable("daemon");

        BizException failure = assertThrows(BizException.class, () -> workflowRouter.route(
                session(1L, 10L, 100L),
                "{\"type\":\"TASK_GUIDANCE_ACK\",\"guidanceId\":77,\"dispatchId\":42," +
                        "\"status\":\"APPLIED\",\"workflowPlan\":{\"targetAgentId\":40044}}"));

        assertEquals("30006", failure.getCode());
        verify(dispatchService, never()).artifactOwnerForInbound(100L, 42L);
        verify(guidanceService, never()).acknowledge(anyLong(), anyLong(), anyLong(),
                any(), any(), any());
        verifyNoInteractions(workflowService);
    }

    @Test
    void availableScheduledGuidanceAckRejectsMismatchedFrameDispatchIdBeforeWorkflow() {
        InteractionWorkflowService workflowService = mock(InteractionWorkflowService.class);
        InboundFrameRouter workflowRouter = new InboundFrameRouter(dispatchService, artifactService,
                presenceManager, handoffService, drainScheduler, pauseService, guidanceService,
                workflowService, null, null);
        ReflectionTestUtils.setField(workflowRouter, "capabilityGuard", capabilityGuard);
        when(guidanceService.bindingForInboundAcknowledgement(100L, 1L, 77L))
                .thenReturn(new GuidanceService.InboundAcknowledgementBinding(88L,
                        new ArtifactOwnerRef(ExecutionSourceType.SCHEDULED_TASK_RUN, 200L)));

        BizException failure = assertThrows(BizException.class, () -> workflowRouter.route(
                session(1L, 10L, 100L),
                "{\"type\":\"TASK_GUIDANCE_ACK\",\"guidanceId\":77,\"dispatchId\":42," +
                        "\"status\":\"APPLIED\",\"workflowPlan\":{\"targetAgentId\":40044}}"));

        assertEquals(ErrorCode.NO_PERMISSION.getCode(), failure.getCode());
        verifyNoInteractions(workflowService);
        verify(guidanceService, never()).acknowledge(anyLong(), anyLong(), anyLong(),
                any(), any(), any());
    }

    @Test
    void unresolvedGuidanceAckFailsClosedBeforeAnyClientDispatchSideEffect() {
        InteractionWorkflowService workflowService = mock(InteractionWorkflowService.class);
        InboundFrameRouter workflowRouter = new InboundFrameRouter(dispatchService, artifactService,
                presenceManager, handoffService, drainScheduler, pauseService, guidanceService,
                workflowService, null, null);
        ReflectionTestUtils.setField(workflowRouter, "capabilityGuard", capabilityGuard);
        when(guidanceService.bindingForInboundAcknowledgement(100L, 1L, 77L)).thenReturn(null);

        BizException failure = assertThrows(BizException.class, () -> workflowRouter.route(
                session(1L, 10L, 100L),
                "{\"type\":\"TASK_GUIDANCE_ACK\",\"guidanceId\":77,\"dispatchId\":42," +
                        "\"status\":\"APPLIED\",\"workflowPlan\":{\"targetAgentId\":40044}}"));

        assertEquals(ErrorCode.NO_PERMISSION.getCode(), failure.getCode());
        verify(dispatchService, never()).artifactOwnerForInbound(anyLong(), anyLong());
        verify(guidanceService, never()).acknowledge(anyLong(), anyLong(), anyLong(),
                any(), any(), any());
        verifyNoInteractions(workflowService, capabilityGuard);
    }

    @Test
    void workflowGuidanceAckPublishesSuccessOnlyAfterFormalDispatchIsCreated() {
        InteractionWorkflowService workflowService = mock(InteractionWorkflowService.class);
        InboundFrameRouter workflowRouter = new InboundFrameRouter(dispatchService, artifactService,
                presenceManager, handoffService, drainScheduler, pauseService, guidanceService,
                workflowService, null, null);
        DispatchDO formal = new DispatchDO();
        formal.setId(88L);
        when(workflowService.applyFromExecutor(eq(100L), eq(1L), eq(42L), any())).thenReturn(formal);

        workflowRouter.route(session(1L, 10L, 100L),
                "{\"type\":\"TASK_GUIDANCE_ACK\",\"guidanceId\":77,\"dispatchId\":42," +
                        "\"status\":\"APPLIED\",\"replyMarkdown\":\"收到，已转入正式工作流程。\"," +
                        "\"workflowPlan\":{\"targetAgentId\":40044,\"targetStepHint\":\"冲突上下文获取与复现\"}}");

        InOrder order = inOrder(workflowService, guidanceService);
        order.verify(workflowService).applyFromExecutor(eq(100L), eq(1L), eq(42L), any());
        order.verify(guidanceService).acknowledge(100L, 1L, 77L, "APPLIED", null,
                "收到，已转入正式工作流程。");
    }

    @Test
    void workflowGuidanceAckExposesRoutingFailureInsteadOfPublishingFalseSuccess() {
        InteractionWorkflowService workflowService = mock(InteractionWorkflowService.class);
        InboundFrameRouter workflowRouter = new InboundFrameRouter(dispatchService, artifactService,
                presenceManager, handoffService, drainScheduler, pauseService, guidanceService,
                workflowService, null, null);
        when(workflowService.applyFromExecutor(eq(100L), eq(1L), eq(42L), any())).thenReturn(null);

        workflowRouter.route(session(1L, 10L, 100L),
                "{\"type\":\"TASK_GUIDANCE_ACK\",\"guidanceId\":77,\"dispatchId\":42," +
                        "\"status\":\"APPLIED\",\"replyMarkdown\":\"收到，已转入正式工作流程。\"," +
                        "\"workflowPlan\":{\"targetAgentId\":40044,\"targetStepHint\":\"interaction\"}}");

        verify(guidanceService).acknowledge(eq(100L), eq(1L), eq(77L), eq("FAILED"),
                contains("正式工作流程创建失败"), isNull());
        verify(guidanceService, never()).acknowledge(anyLong(), anyLong(), anyLong(), eq("APPLIED"),
                any(), any());
    }

    @Test
    void managedTerminalProgressNeverDeliversQueuedGuidance() {
        JSONObject report = JSONObject.parseObject("""
                {"type":"TASK_PROGRESS","dispatchId":"55","runtimeEvent":{"eventType":"dispatch.failed"}}
                """);
        when(dispatchService.onProgress(eq(100L), eq(1L), eq(55L), any())).thenReturn(true);
        router.recordTerminalProgress(session(1, 10, 100), report);
        verify(dispatchService).onProgress(eq(100L), eq(1L), eq(55L), any());
        verifyNoInteractions(guidanceService);
    }

    @Test
    void taskProgressCallsOnProgress() {
        when(dispatchService.onProgress(eq(100L), eq(1L), eq(55L), any())).thenReturn(true);
        router.route(session(1L, 10L, 100L), "{\"type\":\"TASK_PROGRESS\",\"dispatchId\":55}");
        verify(dispatchService).onProgress(eq(100L), eq(1L), eq(55L), any());
        verify(guidanceService).deliverQueuedForDispatch(100L, 55L);
    }

    @Test
    void rejectedProgressDoesNotDeliverQueuedGuidance() {
        router.route(session(1L, 10L, 100L), "{\"type\":\"TASK_PROGRESS\",\"dispatchId\":55}");
        verify(dispatchService).onProgress(eq(100L), eq(1L), eq(55L), any());
        verifyNoInteractions(guidanceService);
    }

    @Test
    void taskProgressPassesRuntimeEventFrame() {
        router.route(session(1L, 10L, 100L),
                "{\"type\":\"TASK_PROGRESS\",\"dispatchId\":55,\"resultSummary\":\"step.started\",\"stepOrder\":3}");
        verify(dispatchService).onProgress(eq(100L), eq(1L), eq(55L), argThat(json ->
                "step.started".equals(json.getString("resultSummary")) && json.getInteger("stepOrder") == 3));
    }



















    @Test
    void v2ResultWithoutDecisionStorageIsRetryableAndKeepsItsIdentity() throws Exception {
        RemoteEndpoint.Basic remote = mock(RemoteEndpoint.Basic.class);
        router.route(sessionWithBasic(1L, 10L, 100L, remote),
                "{\"type\":\"TASK_RESULT\",\"dispatchId\":55,\"success\":true,"
                + "\"checkpointReceiptVersion\":1,\"resultProtocolVersion\":2,"
                + "\"resultId\":\"b55aa1a7-43d5-4452-b39a-278554b67942\"}");
        verify(remote).sendText(argThat(text -> text.contains("\"disposition\":\"RETRYABLE\"")
                && text.contains("\"retryable\":true")
                && text.contains("b55aa1a7-43d5-4452-b39a-278554b67942")));
        verifyNoInteractions(handoffService);
    }





    @Test
    void taskBusyReturnsOwnedDispatchToPending() {
        router.route(session(1L, 10L, 100L),
                "{\"type\":\"TASK_BUSY\",\"dispatchId\":55,\"reason\":\"AT_CAPACITY\"}");

        verify(dispatchService).onBusy(100L, 1L, 55L);
    }

    @Test
    void artifactUploadedCallsRecord() {
        when(dispatchService.artifactOwnerForInbound(100L, 55L))
                .thenReturn(new ArtifactOwnerRef(ExecutionSourceType.WORKITEM, 200L));
        String json = "{\"type\":\"ARTIFACT_UPLOADED\",\"dispatchId\":55,\"workitemId\":200," +
                "\"name\":\"patch.diff\",\"artifactType\":\"PATCH\",\"ossRef\":\"oss://x\",\"size\":1024}";
        router.route(session(1L, 10L, 100L), json);

        ArgumentCaptor<ReportArtifactRequest> cap = ArgumentCaptor.forClass(ReportArtifactRequest.class);
        verify(artifactService).record(cap.capture(), eq(100L),
                eq(new ArtifactOwnerRef(ExecutionSourceType.WORKITEM, 200L)));
        ReportArtifactRequest req = cap.getValue();
        assertEquals(55L, req.getDispatchId());
        assertEquals(200L, req.getWorkitemId());
        assertEquals("patch.diff", req.getName());
        assertEquals("PATCH", req.getType());
        assertEquals("oss://x", req.getOssRef());
        assertEquals(1024L, req.getSize());
        verifyNoInteractions(capabilityGuard);
    }

    @Test
    void scheduledArtifactFrameFailsBeforeScheduledArtifactServiceWhenUnavailable() {
        when(dispatchService.artifactOwnerForInbound(100L, 55L))
                .thenReturn(new ArtifactOwnerRef(ExecutionSourceType.SCHEDULED_TASK_RUN, 200L));
        doThrow(new BizException(ErrorCode.SCHEDULED_TASK_SCHEMA_NOT_READY))
                .when(capabilityGuard).requireAvailable("daemon");

        assertThrows(BizException.class, () -> router.route(session(1L, 10L, 100L),
                "{\"type\":\"ARTIFACT_UPLOADED\",\"dispatchId\":55,\"workitemId\":200}"));

        verifyNoInteractions(artifactService);
    }



    @Test
    void workitemProgressResolvesDurableSourceWithoutScheduledGuard() {
        when(dispatchService.artifactOwnerForInbound(100L, 55L))
                .thenReturn(new ArtifactOwnerRef(ExecutionSourceType.WORKITEM, 200L));

        router.route(session(1L, 10L, 100L),
                "{\"type\":\"TASK_PROGRESS\",\"dispatchId\":55}");

        verify(dispatchService).onProgress(eq(100L), eq(1L), eq(55L), any());
        verifyNoInteractions(capabilityGuard);
    }

    @Test
    void taskHandoffCallsHandle() throws Exception {
        RemoteEndpoint.Basic basicRemote = mock(RemoteEndpoint.Basic.class);
        when(handoffService.handle(100L, 200L, 55L, "Alice", "HUMAN"))
                .thenReturn(HandoffResult.human(42L, "REQUESTED_HUMAN"));

        router.route(sessionWithBasic(1L, 10L, 100L, basicRemote),
                "{\"type\":\"TASK_HANDOFF\",\"dispatchId\":55,\"workitemId\":200,\"to\":\"Alice\",\"toType\":\"HUMAN\"}");

        verify(handoffService).handle(100L, 200L, 55L, "Alice", "HUMAN");
        verify(basicRemote).sendText(argThat(text -> text.contains("TASK_HANDOFF_RESULT")
                && text.contains("HUMAN_ASSIGNED") && text.contains("REQUESTED_HUMAN")));
    }











    @Test
    void unknownTypeIsIgnored() {
        router.route(session(1L, 10L, 100L), "{\"type\":\"UNKNOWN\"}");
        verifyNoInteractions(dispatchService, artifactService, presenceManager, handoffService);
    }

    @Test
    void malformedJsonIsIgnored() {
        router.route(session(1L, 10L, 100L), "not json at all");
        verifyNoInteractions(dispatchService, artifactService, presenceManager, handoffService);
    }

    @Test
    void inventoryHeartbeatPersistsHeartbeatAndPassesKnownEmptyLease() {
        ExecutorService executorService = mock(ExecutorService.class);
        InboundFrameRouter routerWithExecSvc = new InboundFrameRouter(dispatchService, artifactService,
                presenceManager, handoffService, drainScheduler, pauseService, guidanceService,
                null, null, null, null, executorService);
        routerWithExecSvc.route(session(1L, 10L, 100L), heartbeat());

        verify(executorService).persistHeartbeatIfNeeded(1L, 100L);
        verify(dispatchService).renewActiveLeases(eq(100L), eq(1L), eq(java.util.List.of()));
    }

    @Test
    void heartbeatRejected_skipsPersistHeartbeat() throws Exception {
        ExecutorService executorService = mock(ExecutorService.class);
        InboundFrameRouter routerWithExecSvc = new InboundFrameRouter(dispatchService, artifactService,
                presenceManager, handoffService, drainScheduler, pauseService, guidanceService,
                null, null, null, null, executorService);
        Session ws = mock(Session.class);
        ExecutorSession es = new ExecutorSession(1L, 10L, 100L, ws);
        when(presenceManager.publishHeartbeat(eq(1L), eq(10L), any(), any(), anyCollection(),
                any(), any())).thenReturn(PresenceManager.SessionMutationResult.DELETED);

        routerWithExecSvc.route(es, heartbeat());

        verify(executorService, never()).persistHeartbeatIfNeeded(anyLong(), anyLong());
        verify(ws).close();
    }

    @Test
    void heartbeatAccepted_nullExecutorService_doesNotFail() {
        assertDoesNotThrow(() ->
                router.route(session(1L, 10L, 100L), heartbeat()));
        verify(dispatchService).renewActiveLeases(eq(100L), eq(1L), eq(java.util.List.of()));
    }

    @Test
    void acceptedHeartbeatRequestsProviderCatalogRefreshAfterNormalHeartbeatWork() {
        ProviderModelCatalogService catalogService = mock(ProviderModelCatalogService.class);
        router.setProviderModelCatalogService(catalogService);
        router.route(session(1L, 10L, 100L), heartbeat());

        InOrder order = inOrder(dispatchService, drainScheduler, catalogService);
        order.verify(dispatchService).renewActiveLeases(100L, 1L, java.util.List.of());
        order.verify(drainScheduler).request(10L);
        order.verify(catalogService).requestRefreshForExecutor(1L);
    }

    @Test
    void rejectedHeartbeatDoesNotRequestProviderCatalogRefresh() {
        ProviderModelCatalogService catalogService = mock(ProviderModelCatalogService.class);
        router.setProviderModelCatalogService(catalogService);
        when(presenceManager.publishHeartbeat(eq(1L), eq(10L), any(), any(), anyCollection(),
                any(), any())).thenReturn(PresenceManager.SessionMutationResult.DELETED);

        router.route(session(1L, 10L, 100L), heartbeat());

        verifyNoInteractions(catalogService);
    }

    @Test
    void heartbeatWithActiveDispatchesDoesNotRequestProviderCatalogRefresh() {
        ProviderModelCatalogService catalogService = mock(ProviderModelCatalogService.class);
        router.setProviderModelCatalogService(catalogService);
        router.route(session(1L, 10L, 100L),
                heartbeat("runningDispatchIds", java.util.List.of(55L)));

        verifyNoInteractions(catalogService);
    }

    @Test
    void catalogResultFrameDelegatesToProviderCatalogService() {
        ProviderModelCatalogService catalogService = mock(ProviderModelCatalogService.class);
        router.setProviderModelCatalogService(catalogService);

        router.route(session(1L, 10L, 100L),
                "{\"type\":\"QODER_MODEL_CATALOG_RESULT\",\"requestId\":\"request-1\",\"provider\":\"qoder\","
                        + "\"success\":true,\"models\":[{\"id\":\"qmodel\",\"name\":\"Qwen\"}]}");

        verify(catalogService).complete(eq(100L), eq(1L), argThat(frame ->
                "request-1".equals(frame.getString("requestId"))
                        && "qoder".equals(frame.getString("provider"))));
    }









    private static final String REPLAYED_RESULT =
            "{\"type\":\"TASK_RESULT\",\"dispatchId\":55,\"success\":true}";

    @Test
    void closedTransportBeforeCommitCallbackKeepsDecisionWithoutSendingAck() throws Exception {
        var coordinator = stubAcceptedDecision();
        var transport = ackTransport("closed-before-commit");
        var committed = routeBeforeCommit(transport);
        assertEquals(1, committed.size());
        verify(coordinator).handle(eq(100L), eq(1L), any());
        verifyNoInteractions(transport.remote());
        transport.open().set(false);

        var events = captureRouterEvents(() -> committed.forEach(TransactionSynchronization::afterCommit));

        assertTrue(events.isEmpty(), "a closed transport cannot receive an ACK and is not a send failure");
        verifyNoInteractions(transport.remote());
        verify(coordinator, times(1)).handle(eq(100L), eq(1L), any());
    }

    @Test
    void transportClosingDuringAckSendDoesNotCreateWarning() throws Exception {
        var coordinator = stubAcceptedDecision();
        var transport = ackTransport("close-during-send");
        doAnswer(call -> {
            transport.open().set(false);
            throw new IllegalStateException("transport closed during send");
        }).when(transport.remote()).sendText(anyString());
        var committed = routeBeforeCommit(transport);
        verifyNoInteractions(transport.remote());

        var events = captureRouterEvents(() -> committed.forEach(TransactionSynchronization::afterCommit));

        assertTrue(events.isEmpty());
        verify(transport.remote(), times(1)).sendText(contains("TASK_RESULT_ACK"));
        verify(coordinator, times(1)).handle(eq(100L), eq(1L), any());
    }

    @Test
    void openTransportIllegalStateSendFailureStillWarns() throws Exception {
        stubAcceptedDecision();
        var transport = ackTransport("still-open");
        var failure = new IllegalStateException("invalid write state on an open transport");
        doThrow(failure).when(transport.remote()).sendText(anyString());
        var committed = routeBeforeCommit(transport);

        var events = captureRouterEvents(() -> committed.forEach(TransactionSynchronization::afterCommit));

        assertTrue(transport.open().get());
        assertEquals(1, events.size());
        assertEquals(Level.WARN, events.get(0).getLevel());
        assertSame(failure, events.get(0).getThrown());
        assertTrue(events.get(0).getMessage().getFormattedMessage().startsWith("result ack send failed"));
    }

    @Test
    void ioFailureIsNotSilencedEvenWhenTheTransportCloses() throws Exception {
        stubAcceptedDecision();
        var transport = ackTransport("io-failure");
        var failure = new IOException("unclassified transport write failed");
        doAnswer(call -> {
            transport.open().set(false);
            throw failure;
        }).when(transport.remote()).sendText(anyString());
        var committed = routeBeforeCommit(transport);

        var events = captureRouterEvents(() -> committed.forEach(TransactionSynchronization::afterCommit));

        assertEquals(1, events.size());
        assertEquals(Level.WARN, events.get(0).getLevel());
        assertSame(failure, events.get(0).getThrown());
    }

    @Test
    void closedTransportDoesNotSwallowResultHandlingFailure() {
        var coordinator = stubAcceptedDecision();
        var transport = ackTransport("closed-with-business-failure");
        transport.open().set(false);
        var failure = new IllegalStateException("durable result handling failed");
        when(coordinator.handle(eq(100L), eq(1L), any())).thenThrow(failure);

        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> router.route(transport.executor(), REPLAYED_RESULT)));

        verify(coordinator).handle(eq(100L), eq(1L), any());
        verifyNoInteractions(transport.remote());
    }

    @Test
    void resultReplayUsesOnlyTheNewCurrentTransportAfterTheOldSendCloses() throws Exception {
        var coordinator = stubAcceptedDecision();
        var registry = new SessionRegistry();
        router.setFrameScheduler(new InboundFrameScheduler(
                registry, Runnable::run, Runnable::run, Runnable::run, 16));
        var old = ackTransport("old-closing");
        var replacement = ackTransport("replacement");
        registry.register(old.executor());
        doAnswer(call -> {
            old.open().set(false);
            throw new IllegalStateException("old transport closed during send");
        }).when(old.remote()).sendText(anyString());
        var committed = routeBeforeCommit(old);

        assertTrue(captureRouterEvents(
                () -> committed.forEach(TransactionSynchronization::afterCommit)).isEmpty());
        registry.register(replacement.executor());
        verifyNoInteractions(replacement.remote());

        router.route(replacement.executor(), REPLAYED_RESULT);

        verify(old.remote(), times(1)).sendText(anyString());
        verify(replacement.remote(), times(1)).sendText(argThat(text -> {
            JSONObject ack = JSONObject.parseObject(text);
            return "TASK_RESULT_ACK".equals(ack.getString("type"))
                    && ack.getLongValue("dispatchId") == 55L
                    && Boolean.TRUE.equals(ack.getBoolean("accepted"));
        }));
        verify(coordinator, times(2)).handle(eq(100L), eq(1L),
                argThat(frame -> frame.getLongValue("dispatchId") == 55L));
    }

    private AckTransport ackTransport(String id) {
        var socket = mock(Session.class);
        var remote = mock(RemoteEndpoint.Basic.class);
        var open = new AtomicBoolean(true);
        when(socket.getId()).thenReturn(id);
        when(socket.isOpen()).thenAnswer(call -> open.get());
        when(socket.getBasicRemote()).thenReturn(remote);
        return new AckTransport(remote, open, new ExecutorSession(1L, 10L, 100L, socket));
    }

    private List<TransactionSynchronization> routeBeforeCommit(AckTransport transport) {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            router.route(transport.executor(), REPLAYED_RESULT);
            return List.copyOf(TransactionSynchronizationManager.getSynchronizations());
        } finally {
            TransactionSynchronizationManager.clear();
        }
    }

    private record AckTransport(RemoteEndpoint.Basic remote, AtomicBoolean open,
                                ExecutorSession executor) {}

    /** 捕获 InboundFrameRouter 在 action 执行期间产生的 WARN 级格式化消息。 */
    private static List<String> captureRouterWarns(Runnable action) {
        return captureRouterEvents(action).stream()
                .filter(event -> event.getLevel() == Level.WARN)
                .map(event -> event.getMessage().getFormattedMessage())
                .toList();
    }

    private static List<LogEvent> captureRouterEvents(Runnable action) {
        Logger logger = (Logger) LogManager.getLogger(InboundFrameRouter.class);
        Level previousLevel = logger.getLevel();
        CapturingAppender appender = new CapturingAppender();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.WARN);
        try {
            action.run();
        } finally {
            logger.removeAppender(appender);
            logger.setLevel(previousLevel);
            appender.stop();
        }
        return List.copyOf(appender.events);
    }

    private ExecutorSession managedDeliverySession(Long workerGeneration) {
        Session ws = mock(Session.class);
        when(ws.getId()).thenReturn("managed-delivery-session");
        var session = new ExecutorSession(1L, 10L, 100L, 1, ws);
        if (workerGeneration != null) {
            session.setManagedPrincipal(new com.aliyun.autowonder.dispatch.ExecutionWorkerAuthFilter.WorkerPrincipal(
                    100L, 1L, 90L, workerGeneration, "test"));
        }
        return session;
    }

    private void stubManagedBinding() {
        var ownership = mock(com.aliyun.autowonder.dispatch.ExecutionOwnershipService.class);
        when(ownership.isManagedBinding(100L, 1L)).thenReturn(true);
        router.setManagedExecution(ownership, null);
    }

    @Test
    void managedTerminalDeliveryDiagnosticIsIngestedWithoutExecutionGrantForOwnActiveDispatch() {
        stubManagedBinding();
        ExecutorSession session = managedDeliverySession(2L);
        when(dispatchService.artifactOwnerForInbound(100L, 55L)).thenReturn(
                new ArtifactOwnerRef(ExecutionSourceType.WORKITEM, 200L));
        when(dispatchService.ownsActiveDispatchForDiagnostic(100L, 1L, 55L)).thenReturn(true);
        JSONObject frame = JSONObject.parseObject("{\"type\":\"TASK_PROGRESS\",\"dispatchId\":55,"
                + "\"runtimeEvent\":{\"eventType\":\"upload.delivery_failed\","
                + "\"eventId\":\"delivery-diagnostic:test\"}}");

        ReflectionTestUtils.invokeMethod(router, "routeManagedFrame", session, frame);

        verify(dispatchService).onProgress(eq(100L), eq(1L), eq(55L), any(JSONObject.class));
    }

    @Test
    void managedTerminalDeliveryDiagnosticRejectsDispatchNotOwnedByThisExecutor() {
        stubManagedBinding();
        ExecutorSession session = managedDeliverySession(2L);
        when(dispatchService.artifactOwnerForInbound(100L, 55L)).thenReturn(
                new ArtifactOwnerRef(ExecutionSourceType.WORKITEM, 200L));
        when(dispatchService.ownsActiveDispatchForDiagnostic(100L, 1L, 55L)).thenReturn(false);
        JSONObject frame = JSONObject.parseObject("{\"type\":\"TASK_PROGRESS\",\"dispatchId\":55,"
                + "\"runtimeEvent\":{\"eventType\":\"upload.delivery_failed\"}}");

        assertThrows(SecurityException.class,
                () -> ReflectionTestUtils.invokeMethod(router, "routeManagedFrame", session, frame));
        verify(dispatchService, never()).onProgress(anyLong(), anyLong(), anyLong(), any());
    }

    @Test
    void managedTerminalDeliveryDiagnosticRequiresDispatchTarget() {
        stubManagedBinding();
        ExecutorSession session = managedDeliverySession(2L);
        JSONObject frame = JSONObject.parseObject("{\"type\":\"TASK_PROGRESS\","
                + "\"runtimeEvent\":{\"eventType\":\"upload.delivery_failed\"}}");

        SecurityException error = assertThrows(SecurityException.class,
                () -> ReflectionTestUtils.invokeMethod(router, "routeManagedFrame", session, frame));
        assertTrue(error.getMessage().contains("delivery diagnostic target required"));
    }

    @Test
    void managedTerminalDeliveryDiagnosticRequiresManagedPrincipal() {
        stubManagedBinding();
        ExecutorSession session = managedDeliverySession(null);
        JSONObject frame = JSONObject.parseObject("{\"type\":\"TASK_PROGRESS\",\"dispatchId\":55,"
                + "\"runtimeEvent\":{\"eventType\":\"upload.delivery_failed\"}}");

        assertThrows(SecurityException.class,
                () -> ReflectionTestUtils.invokeMethod(router, "routeManagedFrame", session, frame));
    }

    @Test
    void managedNonDiagnosticProgressStillRequiresExecutionGrant() {
        stubManagedBinding();
        ExecutorSession session = managedDeliverySession(2L);
        JSONObject frame = JSONObject.parseObject("{\"type\":\"TASK_PROGRESS\",\"dispatchId\":55,"
                + "\"runtimeEvent\":{\"eventType\":\"upload.started\"}}");

        SecurityException error = assertThrows(SecurityException.class,
                () -> ReflectionTestUtils.invokeMethod(router, "routeManagedFrame", session, frame));
        assertTrue(error.getMessage().contains("managed execution proof required"));
    }

    private static final class CapturingAppender extends AbstractAppender {
        private final List<LogEvent> events = new java.util.ArrayList<>();

        private CapturingAppender() {
            super("inbound-frame-router-test", null, PatternLayout.createDefaultLayout(), true,
                    Property.EMPTY_ARRAY);
        }

        @Override
        public void append(LogEvent event) {
            events.add(event.toImmutable());
        }
    }
}
