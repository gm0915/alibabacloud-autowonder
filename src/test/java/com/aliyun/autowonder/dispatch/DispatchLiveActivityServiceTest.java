package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.json.JSONObject;
import com.aliyun.autowonder.executor.ExecutorRegistry;
import com.aliyun.autowonder.executor.ExecutorDispatchSnapshot;
import java.util.Optional;
import java.util.Set;
import com.aliyun.autowonder.dispatch.dto.DispatchLiveActivityVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DispatchLiveActivityServiceTest {

    private DispatchDao dispatchDao;
    private DispatchRuntimeEventDao eventDao;
    private DispatchLiveActivityMetrics metrics;
    private DispatchLiveActivityService service;
    private ExecutorRegistry executorRegistry;

    @BeforeEach
    void setUp() {
        dispatchDao = mock(DispatchDao.class);
        eventDao = mock(DispatchRuntimeEventDao.class);
        metrics = mock(DispatchLiveActivityMetrics.class);
        executorRegistry = mock(ExecutorRegistry.class);
        service = new DispatchLiveActivityService(dispatchDao, eventDao, metrics, executorRegistry);
    }

    @Test
    void unchangedDeltaStillRefreshesRuntimeHealth() {
        DispatchDO dispatch = buildDispatch(1L, 100L, 1001L);
        dispatch.setExecutorId(44L);
        when(dispatchDao.findById(1L)).thenReturn(dispatch);
        when(eventDao.listByDispatchAfterId(100L, 1L, 5L)).thenReturn(List.of());
        when(executorRegistry.currentDispatchSnapshot(44L)).thenReturn(Optional.of(snapshot(Set.of(1L), Set.of(1L))),
                Optional.of(snapshot(Set.of(), Set.of(1L))), Optional.empty());
        DispatchLiveActivityVO running = service.get(100L, 1L, 5L, null);
        assertFalse(running.isChanged());
        assertEquals("RUNNING", running.getRuntimeState());
        assertEquals("RECOVERING", service.get(100L, 1L, 5L, null).getRuntimeState());
        assertEquals("UNKNOWN", service.get(100L, 1L, 5L, null).getRuntimeState());
    }

    @Test
    void missingExecutorOrUnownedInventoryIsUnknownAndTerminalDispatchIsInactive() {
        DispatchDO dispatch = buildDispatch(1L, 100L, 1001L);
        when(dispatchDao.findById(1L)).thenReturn(dispatch);
        assertEquals("UNKNOWN", service.get(100L, 1L).getRuntimeState());
        dispatch.setExecutorId(44L);
        when(executorRegistry.currentDispatchSnapshot(44L)).thenReturn(Optional.of(snapshot(Set.of(), Set.of())));
        assertEquals("UNKNOWN", service.get(100L, 1L).getRuntimeState());
        dispatch.setStatus("SUCCEEDED");
        assertNull(service.get(100L, 1L).getRuntimeState());
    }

    private ExecutorDispatchSnapshot snapshot(Set<Long> running, Set<Long> owned) {
        return new ExecutorDispatchSnapshot("session", 2, true, true, running, owned, Set.of(), Set.of(), null, System.currentTimeMillis());
    }

    @Test
    void getReturnsActionsForValidDispatch() {
        DispatchDO dispatch = buildDispatch(1L, 100L, 1001L);
        when(dispatchDao.findById(1L)).thenReturn(dispatch);
        when(eventDao.listLiveActivityWindow(eq(100L), eq(1L), anyInt(), anyLong())).thenReturn(List.of(
                buildEvent("step.started", 1L, "开始编码"),
                buildEvent("bash.completed", 2L, "npm test passed")
        ));

        DispatchLiveActivityVO result = service.get(100L, 1L);
        assertNotNull(result);
        assertEquals(1L, result.getDispatchId());
        assertEquals(2, result.getTotalActions());
        assertFalse(result.getActions().isEmpty());
        assertTrue(result.isChanged());
        assertFalse(result.isAwaitingRuntime());
        // No rows were dropped and none sit outside the window, so the bounded-window meter stays put.
        verify(metrics, never()).windowBounded();
        verify(eventDao, never()).listByDispatchInArrivalOrder(anyLong(), anyLong());
    }

    @Test
    void getReturnsAwaitingRuntimeWhenNoEvents() {
        DispatchDO dispatch = buildDispatch(1L, 100L, 1001L);
        when(dispatchDao.findById(1L)).thenReturn(dispatch);
        when(eventDao.listLiveActivityWindow(eq(100L), eq(1L), anyInt(), anyLong())).thenReturn(List.of());

        DispatchLiveActivityVO result = service.get(100L, 1L);
        assertTrue(result.isAwaitingRuntime());
        assertTrue(result.getActions().isEmpty());
        assertFalse(result.isTruncated());
    }

    @Test
    void getFiltersDeniedEventTypes() {
        DispatchDO dispatch = buildDispatch(1L, 100L, 1001L);
        when(dispatchDao.findById(1L)).thenReturn(dispatch);
        when(eventDao.listLiveActivityWindow(eq(100L), eq(1L), anyInt(), anyLong())).thenReturn(List.of(
                buildEvent("agent.message", 1L, "secret model output"),
                buildEvent("llm.completion", 2L, "raw tokens"),
                buildEvent("step.started", 3L, "visible action")
        ));

        DispatchLiveActivityVO result = service.get(100L, 1L);
        assertEquals(1, result.getTotalActions());
        assertEquals("visible action", result.getActions().get(0).getSummary());
        verify(metrics, times(2)).filteredRead(anyString());
    }

    @Test
    void getWithAfterSeqReturnsOnlyNewerEvents() {
        DispatchDO dispatch = buildDispatch(1L, 100L, 1001L);
        when(dispatchDao.findById(1L)).thenReturn(dispatch);
        when(eventDao.listByDispatchAfterId(100L, 1L, 1L)).thenReturn(List.of(
                buildEvent("bash.started", 2L, "new")
        ));

        DispatchLiveActivityVO result = service.get(100L, 1L, 1L, null);
        assertTrue(result.isChanged());
        assertEquals(1, result.getTotalActions());
        verify(metrics).backfill();
        verify(eventDao, never()).listByDispatchInArrivalOrder(anyLong(), anyLong());
    }

    @Test
    void getWithAfterSeqReturnsChangedFalseWhenNoNew() {
        DispatchDO dispatch = buildDispatch(1L, 100L, 1001L);
        when(dispatchDao.findById(1L)).thenReturn(dispatch);
        when(eventDao.listByDispatchAfterId(100L, 1L, 5L)).thenReturn(List.of());

        DispatchLiveActivityVO result = service.get(100L, 1L, 5L, null);
        assertFalse(result.isChanged());
        assertTrue(result.getActions().isEmpty());
    }

    @Test
    void getRespectsLimitAndMarksTruncated() {
        DispatchDO dispatch = buildDispatch(1L, 100L, 1001L);
        when(dispatchDao.findById(1L)).thenReturn(dispatch);
        List<DispatchRuntimeEventDO> events = new java.util.ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            events.add(buildEvent("step.progress", (long) i, "event " + i));
        }
        when(eventDao.listLiveActivityWindow(eq(100L), eq(1L), anyInt(), anyLong())).thenReturn(events);

        DispatchLiveActivityVO result = service.get(100L, 1L, null, 3);
        assertTrue(result.isTruncated());
        assertEquals(3, result.getActions().size());
        assertEquals(10, result.getTotalActions());
    }

    @Test
    void firstPageReadsOnlyTheBoundedWindowWithLookaheadProtection() {
        DispatchDO dispatch = buildDispatch(1L, 100L, 1001L);
        when(dispatchDao.findById(1L)).thenReturn(dispatch);
        when(eventDao.listLiveActivityWindow(eq(100L), eq(1L), anyInt(), anyLong())).thenReturn(List.of());

        service.get(100L, 1L, null, 100);
        // A page of 100 actions scans four raw rows per action, below the hard cap.
        verify(eventDao).listLiveActivityWindow(100L, 1L, 400, DispatchLiveActivityService.WINDOW_MAX_BYTES);

        service.get(100L, 1L, null, 200);
        // The hard cap stops a maximum-size page from scanning four full pages.
        verify(eventDao).listLiveActivityWindow(100L, 1L, DispatchLiveActivityService.MAX_SCAN_ROWS,
                DispatchLiveActivityService.WINDOW_MAX_BYTES);
        verify(eventDao, never()).listByDispatchInArrivalOrder(anyLong(), anyLong());
    }

    @Test
    void firstPageMarksTruncatedWhenOlderEventsExistOutsideTheWindow() {
        DispatchDO dispatch = buildDispatch(1L, 100L, 1001L);
        when(dispatchDao.findById(1L)).thenReturn(dispatch);
        DispatchRuntimeEventDO oldest = buildEvent("step.started", 1L, "first visible");
        oldest.setOlderId(7L);
        when(eventDao.listLiveActivityWindow(eq(100L), eq(1L), anyInt(), anyLong())).thenReturn(List.of(
                oldest, buildEvent("step.completed", 2L, "second visible")));

        DispatchLiveActivityVO result = service.get(100L, 1L);
        assertTrue(result.isTruncated());
        assertFalse(result.isAwaitingRuntime());
        assertEquals(2, result.getTotalActions());
        assertEquals(2L, result.getLastSeq());
        // Older rows sit outside the window even though nothing was dropped from the projection,
        // so the window-bounded read is still counted.
        verify(metrics).windowBounded();
    }

    @Test
    void firstPageWithOnlyDeniedEventsAndOlderHistoryIsNotAwaiting() {
        DispatchDO dispatch = buildDispatch(1L, 100L, 1001L);
        when(dispatchDao.findById(1L)).thenReturn(dispatch);
        DispatchRuntimeEventDO denied = buildEvent("agent.message", 4L, "raw model output");
        denied.setOlderId(3L);
        when(eventDao.listLiveActivityWindow(eq(100L), eq(1L), anyInt(), anyLong()))
                .thenReturn(List.of(denied));

        DispatchLiveActivityVO result = service.get(100L, 1L);
        assertEquals(0, result.getTotalActions());
        assertTrue(result.getActions().isEmpty());
        assertTrue(result.isTruncated());
        // Older rows exist but are outside the window, so a bounded first page cannot prove the
        // runtime never reported a displayable action.
        assertFalse(result.isAwaitingRuntime());
        verify(metrics).filteredRead("agent.message");
    }

    @Test
    void actionTypeCategorizesEventPrefixes() {
        assertEquals("CONTEXT_PREPARE", DispatchLiveActivityService.actionType("package.loaded", new JSONObject()));
        assertEquals("REPO_PREPARE", DispatchLiveActivityService.actionType("repo.cloned", new JSONObject()));
        assertEquals("SDLC_STEP", DispatchLiveActivityService.actionType("step.started", new JSONObject()));
        assertEquals("COMMAND", DispatchLiveActivityService.actionType("bash.completed", new JSONObject()));
        assertEquals("MCP_CALL", DispatchLiveActivityService.actionType("mcp.tool_called", new JSONObject()));
        assertEquals("ARTIFACT", DispatchLiveActivityService.actionType("artifact.uploaded", new JSONObject()));
        assertEquals("SESSION", DispatchLiveActivityService.actionType("session.started", new JSONObject()));
        assertEquals("MODEL_TURN", DispatchLiveActivityService.actionType("turn.completed", new JSONObject()));
        assertEquals("SUBAGENT", DispatchLiveActivityService.actionType("subagent.spawned", new JSONObject()));
        assertEquals("DISPATCH", DispatchLiveActivityService.actionType("dispatch.started", new JSONObject()));
        assertNull(DispatchLiveActivityService.actionType("agent.message", new JSONObject()));
        assertNull(DispatchLiveActivityService.actionType("llm.raw", new JSONObject()));
        assertNull(DispatchLiveActivityService.actionType("guidance.human", new JSONObject()));
        assertNull(DispatchLiveActivityService.actionType(null, new JSONObject()));
    }

    @Test
    void toolActionTypeCategorizesTools() {
        assertEquals("SEARCH_READ", DispatchLiveActivityService.toolActionType("Read"));
        assertEquals("SEARCH_READ", DispatchLiveActivityService.toolActionType("grep"));
        assertEquals("FILE_EDIT", DispatchLiveActivityService.toolActionType("Edit"));
        assertEquals("FILE_EDIT", DispatchLiveActivityService.toolActionType("Write"));
        assertEquals("COMMAND", DispatchLiveActivityService.toolActionType("Bash"));
        assertEquals("MCP_CALL", DispatchLiveActivityService.toolActionType("mcp__autowonder__get_workitem"));
        assertEquals("SKILL", DispatchLiveActivityService.toolActionType("Skill"));
        assertEquals("SUBAGENT", DispatchLiveActivityService.toolActionType("Agent"));
        assertEquals("TOOL", DispatchLiveActivityService.toolActionType("UnknownTool"));
        assertEquals("TOOL", DispatchLiveActivityService.toolActionType(null));
    }

    @Test
    void actionStatusMapsCorrectly() {
        assertEquals("FAILED", DispatchLiveActivityService.actionStatus("bash.failed", new JSONObject(), "exit 1"));
        assertEquals("FAILED", DispatchLiveActivityService.actionStatus("step.failed", new JSONObject(), null));
        assertEquals("RUNNING", DispatchLiveActivityService.actionStatus("step.started", new JSONObject(), null));
        assertEquals("COMPLETED", DispatchLiveActivityService.actionStatus("bash.completed", new JSONObject(), null));
        assertEquals("PAUSED", DispatchLiveActivityService.actionStatus("session.interrupted", new JSONObject(), null));
        assertEquals("RESUMED", DispatchLiveActivityService.actionStatus("session.resumed", new JSONObject(), null));
        assertEquals("CANCELLED", DispatchLiveActivityService.actionStatus("step.cancelled", new JSONObject(), null));
        assertEquals("RUNNING", DispatchLiveActivityService.actionStatus("step.progress", new JSONObject(), null));
        assertEquals("INFO", DispatchLiveActivityService.actionStatus("repo.status", new JSONObject(), null));
    }

    @Test
    void actionStatusFromDetailField() {
        JSONObject detail = new JSONObject();
        detail.put("status", "failed");
        assertEquals("FAILED", DispatchLiveActivityService.actionStatus("step.progress", detail, null));

        detail.put("status", "paused");
        assertEquals("PAUSED", DispatchLiveActivityService.actionStatus("step.progress", detail, null));
    }

    @Test
    void isDisplayableFiltersCorrectly() {
        assertTrue(DispatchLiveActivityService.isDisplayable("step.started"));
        assertTrue(DispatchLiveActivityService.isDisplayable("bash.completed"));
        assertTrue(DispatchLiveActivityService.isDisplayable("completion_requested"));
        assertFalse(DispatchLiveActivityService.isDisplayable("agent.message"));
        assertFalse(DispatchLiveActivityService.isDisplayable("llm.completion"));
        assertFalse(DispatchLiveActivityService.isDisplayable("guidance.human"));
        assertFalse(DispatchLiveActivityService.isDisplayable("comment.added"));
        assertFalse(DispatchLiveActivityService.isDisplayable(null));
        assertFalse(DispatchLiveActivityService.isDisplayable(""));
    }

    @Test
    void handoffEventsAreDisplayableAndCategorized() {
        assertTrue(DispatchLiveActivityService.isDisplayable("handoff.submitted"));
        assertEquals("HANDOFF", DispatchLiveActivityService.actionType("handoff.submitted", new JSONObject()));
        assertEquals("已提交交接", DispatchLiveActivityService.label("HANDOFF", "handoff.submitted"));
        assertEquals("交接已接收", DispatchLiveActivityService.label("HANDOFF", "handoff.accepted"));
        assertEquals("交接处理", DispatchLiveActivityService.label("HANDOFF", "handoff.unknown"));
    }

    @Test
    void chainOfThoughtEventTypesAreDenied() {
        assertFalse(DispatchLiveActivityService.isDisplayable("agent.thinking"));
        assertFalse(DispatchLiveActivityService.isDisplayable("turn.reasoning"));
        assertFalse(DispatchLiveActivityService.isDisplayable("agent.chain_of_thought"));
        assertNull(DispatchLiveActivityService.actionType("agent.thinking", new JSONObject()));
        assertNull(DispatchLiveActivityService.actionType("turn.reasoning", new JSONObject()));
        // A normal reasoning-turn lifecycle event without a chain-of-thought marker stays visible.
        assertTrue(DispatchLiveActivityService.isDisplayable("turn.completed"));
        assertEquals("MODEL_TURN", DispatchLiveActivityService.actionType("turn.completed", new JSONObject()));
    }

    @Test
    void toActionReturnsNullForDeniedEvents() {
        DispatchDO dispatch = buildDispatch(1L, 100L, 1001L);
        DispatchRuntimeEventDO event = buildEvent("agent.message", 1L, "secret");
        assertNull(service.toAction(dispatch, event));
    }

    @Test
    void toActionSanitizesSensitiveSummary() {
        DispatchDO dispatch = buildDispatch(1L, 100L, 1001L);
        DispatchRuntimeEventDO event = buildEvent("bash.completed", 1L, "token=sk-abcdefghijklmnopqrstuvwxyz123456");
        DispatchLiveActivityVO.Action action = service.toAction(dispatch, event);
        assertNotNull(action);
        assertFalse(action.getSummary().contains("sk-abcdefghijklmnopqrstuvwxyz123456"));
    }

    @Test
    void labelReturnsChineseDescriptions() {
        assertEquals("准备任务包与上下文", DispatchLiveActivityService.label("CONTEXT_PREPARE", "package.loaded"));
        assertEquals("准备工作仓库", DispatchLiveActivityService.label("REPO_PREPARE", "repo.cloned"));
        assertEquals("执行命令", DispatchLiveActivityService.label("COMMAND", "bash.started"));
        assertEquals("开始执行", DispatchLiveActivityService.label("DISPATCH", "dispatch.started"));
        assertEquals("检索或读取代码", DispatchLiveActivityService.label("SEARCH_READ", "agent.tool_use"));
    }

    @Test
    void loadedCapabilitiesAreCompletedPreparationRatherThanRunningCalls() {
        DispatchDO dispatch = buildDispatch(1L, 100L, 1001L);
        String[][] cases = {
                {"skill.loaded", "SKILL_LOAD", "已加载 Skill"},
                {"plugin.loaded", "PLUGIN_LOAD", "已加载 Plugin"},
                {"mcp.loaded", "MCP_LOAD", "已加载 MCP 服务"},
                {"skill.invoked", "SKILL", "调用 Skill"},
                {"mcp.call", "MCP_CALL", "调用 MCP 工具"}
        };
        for (String[] testCase : cases) {
            DispatchRuntimeEventDO event = buildEvent(testCase[0], 1L, null);
            event.setDetailJson("{\"name\":\"example\"}");
            DispatchLiveActivityVO.Action action = service.toAction(dispatch, event);
            assertEquals(testCase[1], action.getActionType(), testCase[0]);
            assertEquals(testCase[2] + " · example", action.getSummary(), testCase[0]);
            assertEquals(testCase[0].endsWith(".loaded") ? "COMPLETED" : "RUNNING", action.getStatus());
        }
        for (String tool : List.of("Skill", "mcp__autowonder__get_workitem")) {
            DispatchRuntimeEventDO event = buildEvent("agent.tool_use", 2L, null);
            JSONObject detail = new JSONObject();
            detail.put("tool", tool);
            event.setDetailJson(detail.toJSONString());
            DispatchLiveActivityVO.Action action = service.toAction(dispatch, event);
            assertEquals(tool.equals("Skill") ? "SKILL" : "MCP_CALL", action.getActionType());
            assertEquals("RUNNING", action.getStatus());
        }
    }

    @Test
    void exhaustedArtifactDeliveryFailureProjectsDeliveryAndFencesOlderUploadAction() {
        DispatchDO dispatch = buildDispatch(1L, 100L, 1001L);
        when(dispatchDao.findById(1L)).thenReturn(dispatch);
        DispatchRuntimeEventDO uploadStarted = buildEvent("upload.started", 1L, null);
        DispatchRuntimeEventDO failure = buildEvent("upload.delivery_failed", 2L, null);
        failure.setDetailJson("{\"attempt\":1,\"code\":\"ARTIFACT_RECEIPT_RETRY_EXHAUSTED\",\"reason\":\"NON_JSON\","
                + "\"httpStatus\":200,\"contentType\":\"text/html\",\"attempts\":6,\"maxAttempts\":6,"
                + "\"autoRetryStopped\":true}");
        when(eventDao.listLiveActivityWindow(eq(100L), eq(1L), anyInt(), anyLong())).thenReturn(List.of(uploadStarted, failure));

        DispatchLiveActivityVO result = service.get(100L, 1L);

        assertNull(result.getCurrentAction());
        assertNotNull(result.getDelivery());
        assertEquals("FAILED", result.getDelivery().getState());
        assertEquals("ARTIFACT_RECEIPT_RETRY_EXHAUSTED", result.getDelivery().getCode());
        assertEquals(6, result.getDelivery().getAttempts());
        assertEquals(6, result.getDelivery().getMaxAttempts());
        assertTrue(result.getDelivery().isAutoRetryStopped());
        assertNotNull(result.getDelivery().getLastFailureAt());
        assertTrue(result.getDelivery().getMessage().contains("产物交付失败"));
        DispatchLiveActivityVO.Action newest = result.getActions().get(0);
        assertEquals("upload.delivery_failed", newest.getEventType());
        assertEquals("ARTIFACT", newest.getActionType());
        assertEquals("FAILED", newest.getStatus());
        assertEquals("产物交付失败，自动重试已停止 · NON_JSON", newest.getSummary());
    }

    @Test
    void deliveryFenceOnlyHidesOlderArtifactActionsAndKeepsNewerRunningWork() {
        DispatchDO dispatch = buildDispatch(1L, 100L, 1001L);
        when(dispatchDao.findById(1L)).thenReturn(dispatch);
        DispatchRuntimeEventDO uploadStarted = buildEvent("upload.started", 1L, null);
        DispatchRuntimeEventDO failure = buildEvent("upload.delivery_failed", 2L, null);
        failure.setDetailJson("{\"attempt\":1,\"attempts\":6,\"maxAttempts\":6,\"reason\":\"NON_JSON\"}");
        DispatchRuntimeEventDO laterWork = buildEvent("bash.started", 3L, "继续其他动作");
        when(eventDao.listLiveActivityWindow(eq(100L), eq(1L), anyInt(), anyLong())).thenReturn(List.of(uploadStarted, failure, laterWork));

        DispatchLiveActivityVO result = service.get(100L, 1L);

        assertNotNull(result.getDelivery());
        assertNotNull(result.getCurrentAction());
        assertEquals("bash.started", result.getCurrentAction().getEventType());
    }

    @Test
    void deliveryDiagnosticIgnoresOtherAttemptsAndTerminalDispatches() {
        DispatchDO dispatch = buildDispatch(1L, 100L, 1001L);
        when(dispatchDao.findById(1L)).thenReturn(dispatch);
        DispatchRuntimeEventDO previousAttempt = buildEvent("upload.delivery_failed", 1L, null);
        previousAttempt.setDetailJson("{\"attempt\":2,\"attempts\":6,\"maxAttempts\":6,\"reason\":\"NON_JSON\"}");
        when(eventDao.listLiveActivityWindow(eq(100L), eq(1L), anyInt(), anyLong())).thenReturn(List.of(previousAttempt));
        assertNull(service.get(100L, 1L).getDelivery());

        DispatchRuntimeEventDO currentAttempt = buildEvent("upload.delivery_failed", 2L, null);
        currentAttempt.setDetailJson("{\"attempt\":1,\"attempts\":6,\"maxAttempts\":6,\"reason\":\"NON_JSON\"}");
        dispatch.setStatus("SUCCEEDED");
        when(eventDao.listLiveActivityWindow(eq(100L), eq(1L), anyInt(), anyLong())).thenReturn(List.of(currentAttempt));
        assertNull(service.get(100L, 1L).getDelivery());
    }

    @Test
    void laterSuccessfulUploadClearsDeliveryProjection() {
        DispatchDO dispatch = buildDispatch(1L, 100L, 1001L);
        when(dispatchDao.findById(1L)).thenReturn(dispatch);
        DispatchRuntimeEventDO failure = buildEvent("upload.delivery_failed", 1L, null);
        failure.setDetailJson("{\"attempt\":1,\"code\":\"ARTIFACT_RECEIPT_RETRY_EXHAUSTED\",\"reason\":\"NON_JSON\"}");
        DispatchRuntimeEventDO delivered = buildEvent("upload.completed", 2L, null);
        when(eventDao.listLiveActivityWindow(eq(100L), eq(1L), anyInt(), anyLong())).thenReturn(List.of(failure, delivered));

        DispatchLiveActivityVO result = service.get(100L, 1L);

        assertNull(result.getDelivery());
        assertNull(result.getCurrentAction());
    }

    @Test
    void deliveryFailureWithoutOptionalDetailUsesControlledDefaults() {
        DispatchDO dispatch = buildDispatch(1L, 100L, 1001L);
        when(dispatchDao.findById(1L)).thenReturn(dispatch);
        DispatchRuntimeEventDO failure = buildEvent("upload.delivery_failed", 1L, null);
        failure.setDetailJson("{}");
        failure.setEventTime(null);
        when(eventDao.listLiveActivityWindow(eq(100L), eq(1L), anyInt(), anyLong())).thenReturn(List.of(failure));

        DispatchLiveActivityVO.Delivery delivery = service.get(100L, 1L).getDelivery();

        assertNotNull(delivery);
        assertEquals("ARTIFACT_RECEIPT_RETRY_EXHAUSTED", delivery.getCode());
        assertEquals(0, delivery.getAttempts());
        assertEquals(0, delivery.getMaxAttempts());
        assertNull(delivery.getLastFailureAt());
        assertTrue(delivery.getMessage().contains("UNKNOWN"));
    }

    @Test
    void newerArtifactUploadAfterFailureRemainsCurrent() {
        DispatchDO dispatch = buildDispatch(1L, 100L, 1001L);
        when(dispatchDao.findById(1L)).thenReturn(dispatch);
        DispatchRuntimeEventDO failure = buildEvent("upload.delivery_failed", 1L, null);
        failure.setDetailJson("{\"attempt\":1,\"attempts\":6,\"maxAttempts\":6,\"reason\":\"NON_JSON\"}");
        DispatchRuntimeEventDO nextUpload = buildEvent("upload.started", 2L, null);
        when(eventDao.listLiveActivityWindow(eq(100L), eq(1L), anyInt(), anyLong())).thenReturn(List.of(failure, nextUpload));

        DispatchLiveActivityVO result = service.get(100L, 1L);

        assertNotNull(result.getDelivery());
        assertNotNull(result.getCurrentAction());
        assertEquals("upload.started", result.getCurrentAction().getEventType());
    }

    @Test
    void deliveryFailureTypeRecognitionIsCaseInsensitiveAndNullSafe() {
        assertTrue(DispatchLiveActivityService.isDeliveryFailure("UPLOAD.DELIVERY_FAILED"));
        assertFalse(DispatchLiveActivityService.isDeliveryFailure("upload.failed"));
        assertFalse(DispatchLiveActivityService.isDeliveryFailure(null));
    }

    @Test
    void failedSetModelWithEmptyCatalogReportsModelCredentialStageAndFullSuffix() {
        DispatchDO dispatch = buildDispatch(1L, 100L, 1001L);
        dispatch.setStatus(DispatchStatus.FAILED);
        dispatch.setError("qoder could not switch to model \"dfmodel\": session/set_model: "
                + "Invalid or unavailable model; this session exposed no models, so the Qoder model "
                + "catalog was unavailable when the session was created (provider=qoder "
                + "requested_model=dfmodel executor_version=v0.2.163)");
        dispatch.setGmtModified(new Date());
        when(dispatchDao.findById(1L)).thenReturn(dispatch);
        // A repo.* action left RUNNING is exactly what used to mask the real failure stage.
        when(eventDao.listLiveActivityWindow(eq(100L), eq(1L), anyInt(), anyLong())).thenReturn(List.of(
                buildEvent("repo.clone_started", 1L, "cloning repository")));

        DispatchLiveActivityVO result = service.get(100L, 1L);

        assertNull(result.getCurrentAction());
        DispatchLiveActivityVO.Failure failure = result.getFailure();
        assertNotNull(failure);
        assertEquals("FAILED", failure.getState());
        assertEquals("agent_error.provider_auth_or_access", failure.getCategory());
        assertEquals("MODEL_CATALOG_EMPTY", failure.getStage());
        assertTrue(failure.isCatalogEmpty());
        assertFalse(failure.isRetryable());
        assertTrue(failure.isManualActionRequired());
        assertTrue(failure.getMessage().contains("this session exposed no models"));
        assertTrue(failure.getMessage().contains("executor_version=v0.2.163"));
        assertNotNull(failure.getOccurredAt());
    }

    @Test
    void failedSetModelWithPopulatedCatalogReportsModelUnavailable() {
        DispatchDO dispatch = buildDispatch(1L, 100L, 1001L);
        dispatch.setStatus(DispatchStatus.FAILED);
        dispatch.setError("qoder could not switch to model \"dfmodel\": session/set_model: "
                + "Invalid or unavailable model; models available to this session: qmodel_a, qmodel_b");
        when(dispatchDao.findById(1L)).thenReturn(dispatch);
        when(eventDao.listLiveActivityWindow(eq(100L), eq(1L), anyInt(), anyLong())).thenReturn(List.of());

        DispatchLiveActivityVO.Failure failure = service.get(100L, 1L).getFailure();

        assertNotNull(failure);
        assertEquals("agent_error.model_not_found_or_unavailable", failure.getCategory());
        assertEquals("MODEL_UNAVAILABLE", failure.getStage());
        assertFalse(failure.isCatalogEmpty());
        assertTrue(failure.getMessage().contains("models available to this session: qmodel_a, qmodel_b"));
    }

    @Test
    void deltaReadCarriesModelFailureWithoutNewActions() {
        DispatchDO dispatch = buildDispatch(1L, 100L, 1001L);
        dispatch.setStatus(DispatchStatus.FAILED);
        dispatch.setError("qoder could not switch to model \"dfmodel\": session/set_model: "
                + "Invalid or unavailable model; this session exposed no models");
        when(dispatchDao.findById(1L)).thenReturn(dispatch);
        when(eventDao.listByDispatchAfterId(100L, 1L, 9L)).thenReturn(List.of());

        DispatchLiveActivityVO result = service.get(100L, 1L, 9L, null);

        assertFalse(result.isChanged());
        assertNotNull(result.getFailure());
        assertEquals("MODEL_CATALOG_EMPTY", result.getFailure().getStage());
    }

    @Test
    void pendingModelCredentialFailoverProjectsDiagnosisBeforeTheRetry() {
        DispatchDO dispatch = buildDispatch(1L, 100L, 1001L);
        dispatch.setStatus(DispatchStatus.PENDING);
        when(dispatchDao.findById(1L)).thenReturn(dispatch);
        DispatchRuntimeEventDO failover = buildEvent("dispatch.executor_failover", 2L,
                "Runtime 44 执行失败，正在切换其他在线 Runtime");
        failover.setDetailJson("{\"executorId\":44,\"failureCategory\":\"agent_error.provider_auth_or_access\","
                + "\"failureScope\":\"EXECUTOR\",\"retrying\":true,\"error\":\"qoder could not switch to model "
                + "\\\"dfmodel\\\": session/set_model: Invalid or unavailable model; this session exposed no models, "
                + "so the Qoder model catalog was unavailable when the session was created\"}");
        when(eventDao.listLiveActivityWindow(eq(100L), eq(1L), anyInt(), anyLong())).thenReturn(List.of(
                buildEvent("repo.clone_started", 1L, "cloning repository")));
        when(eventDao.findLatestByDispatchAndType(100L, 1L, "dispatch.executor_failover")).thenReturn(failover);

        DispatchLiveActivityVO result = service.get(100L, 1L);

        DispatchLiveActivityVO.Failure failure = result.getFailure();
        assertNotNull(failure);
        assertEquals("MODEL_CATALOG_EMPTY", failure.getStage());
        assertEquals("agent_error.provider_auth_or_access", failure.getCategory());
        assertTrue(failure.isCatalogEmpty());
        assertTrue(failure.isManualActionRequired());
        assertTrue(failure.getMessage().contains("this session exposed no models"));
        assertNull(result.getCurrentAction());
        verify(eventDao, never()).listByDispatchInArrivalOrder(anyLong(), anyLong());
    }

    @Test
    void pendingModelCredentialFailoverOutsideBoundedWindowKeepsDiagnosisAndSuppressesStaleAction() {
        DispatchDO dispatch = buildDispatch(1L, 100L, 1001L);
        dispatch.setStatus(DispatchStatus.PENDING);
        when(dispatchDao.findById(1L)).thenReturn(dispatch);
        DispatchRuntimeEventDO staleRepo = buildEvent("repo.clone_started", 1L, "cloning repository");
        staleRepo.setOlderId(700L);
        when(eventDao.listLiveActivityWindow(eq(100L), eq(1L), anyInt(), anyLong()))
                .thenReturn(List.of(staleRepo));
        DispatchRuntimeEventDO failover = buildEvent("dispatch.executor_failover", 2L,
                "Runtime 44 执行失败，正在切换其他在线 Runtime");
        failover.setDetailJson("{\"executorId\":44,\"failureCategory\":\"agent_error.provider_auth_or_access\","
                + "\"failureScope\":\"EXECUTOR\",\"retrying\":true,\"error\":\"qoder could not switch to model "
                + "\\\"dfmodel\\\": session/set_model: Invalid or unavailable model; this session exposed no models, "
                + "so the Qoder model catalog was unavailable when the session was created\"}");
        when(eventDao.findLatestByDispatchAndType(100L, 1L, "dispatch.executor_failover")).thenReturn(failover);
        when(eventDao.findLatestByDispatchAndType(100L, 1L, "upload.delivery_failed")).thenReturn(null);

        DispatchLiveActivityVO result = service.get(100L, 1L);

        DispatchLiveActivityVO.Failure failure = result.getFailure();
        assertNotNull(failure);
        assertEquals("MODEL_CATALOG_EMPTY", failure.getStage());
        assertEquals("agent_error.provider_auth_or_access", failure.getCategory());
        assertTrue(failure.getMessage().contains("this session exposed no models"));
        // The stale repo.* action stays visible in the feed but never becomes the current stage.
        assertNull(result.getCurrentAction());
        assertTrue(result.isTruncated());
        assertFalse(result.isAwaitingRuntime());
        verify(eventDao).findLatestByDispatchAndType(100L, 1L, "dispatch.executor_failover");
        verify(eventDao, never()).listByDispatchInArrivalOrder(anyLong(), anyLong());
    }

    @Test
    void deltaReadCarriesPendingModelFailoverOutsideWindow() {
        DispatchDO dispatch = buildDispatch(1L, 100L, 1001L);
        dispatch.setStatus(DispatchStatus.PENDING);
        when(dispatchDao.findById(1L)).thenReturn(dispatch);
        when(eventDao.listByDispatchAfterId(100L, 1L, 9L)).thenReturn(List.of());
        DispatchRuntimeEventDO failover = buildEvent("dispatch.executor_failover", 2L, "switch runtime");
        failover.setDetailJson("{\"failureCategory\":\"agent_error.model_not_found_or_unavailable\",\"error\":\"qoder could "
                + "not switch to model \\\"dfmodel\\\": session/set_model: Invalid or unavailable model; "
                + "models available to this session: qmodel_a\"}");
        when(eventDao.findLatestByDispatchAndType(100L, 1L, "dispatch.executor_failover")).thenReturn(failover);

        DispatchLiveActivityVO result = service.get(100L, 1L, 9L, null);

        assertFalse(result.isChanged());
        assertNotNull(result.getFailure());
        assertEquals("MODEL_UNAVAILABLE", result.getFailure().getStage());
        assertTrue(result.getFailure().getMessage().contains("models available to this session: qmodel_a"));
        assertNull(result.getCurrentAction());
        assertFalse(result.isTruncated());
        assertFalse(result.isAwaitingRuntime());
    }

    @Test
    void pendingDispatchWithoutFailoverHasNoModelDiagnosis() {
        DispatchDO dispatch = buildDispatch(1L, 100L, 1001L);
        dispatch.setStatus(DispatchStatus.PENDING);
        when(dispatchDao.findById(1L)).thenReturn(dispatch);
        when(eventDao.listLiveActivityWindow(eq(100L), eq(1L), anyInt(), anyLong())).thenReturn(List.of());

        DispatchLiveActivityVO result = service.get(100L, 1L);

        assertNull(result.getFailure());
        assertNull(result.getCurrentAction());
        assertTrue(result.isAwaitingRuntime());
        assertFalse(result.isTruncated());
    }

    @Test
    void pendingFailoverWithUnrelatedCategoryHasNoModelDiagnosis() {
        DispatchDO dispatch = buildDispatch(1L, 100L, 1001L);
        dispatch.setStatus(DispatchStatus.PENDING);
        when(dispatchDao.findById(1L)).thenReturn(dispatch);
        DispatchRuntimeEventDO olderModelFailover = buildEvent("dispatch.executor_failover", 1L, "switch runtime");
        olderModelFailover.setDetailJson("{\"failureCategory\":\"agent_error.provider_auth_or_access\",\"error\":\"qoder could "
                + "not switch to model \\\"dfmodel\\\": session/set_model: Invalid or unavailable model; this session exposed no models\"}");
        when(eventDao.listLiveActivityWindow(eq(100L), eq(1L), anyInt(), anyLong()))
                .thenReturn(List.of(olderModelFailover));
        DispatchRuntimeEventDO failover = buildEvent("dispatch.executor_failover", 2L, "switch runtime");
        failover.setDetailJson("{\"failureCategory\":\"agent_error.provider_server_error\",\"error\":\"got HTTP 503\"}");
        when(eventDao.findLatestByDispatchAndType(100L, 1L, "dispatch.executor_failover")).thenReturn(failover);

        assertNull(service.get(100L, 1L).getFailure());
    }

    @Test
    void runningDispatchAfterFailoverDoesNotShowTheOldDiagnosis() {
        DispatchDO dispatch = buildDispatch(1L, 100L, 1001L);
        dispatch.setStatus(DispatchStatus.RUNNING);
        when(dispatchDao.findById(1L)).thenReturn(dispatch);
        DispatchRuntimeEventDO failover = buildEvent("dispatch.executor_failover", 1L, "switch runtime");
        failover.setDetailJson("{\"failureCategory\":\"agent_error.provider_auth_or_access\",\"error\":\"qoder could not "
                + "switch to model \\\"dfmodel\\\": session/set_model: Invalid or unavailable model; this session exposed no models\"}");
        when(eventDao.listLiveActivityWindow(eq(100L), eq(1L), anyInt(), anyLong())).thenReturn(List.of(failover));

        assertNull(service.get(100L, 1L).getFailure());
    }

    @Test
    void unrelatedTerminalFailureKeepsNoModelDiagnosis() {
        DispatchDO dispatch = buildDispatch(1L, 100L, 1001L);
        dispatch.setStatus(DispatchStatus.FAILED);
        dispatch.setError("SDLC_STEP_GATE_FAILED: evidence missing");
        when(dispatchDao.findById(1L)).thenReturn(dispatch);
        when(eventDao.listLiveActivityWindow(eq(100L), eq(1L), anyInt(), anyLong())).thenReturn(List.of(
                buildEvent("repo.clone_started", 1L, "cloning repository")));

        DispatchLiveActivityVO result = service.get(100L, 1L);

        assertNull(result.getFailure());
        assertNull(result.getCurrentAction());
    }

    private DispatchDO buildDispatch(long id, long tenantId, long workitemId) {
        DispatchDO dispatch = new DispatchDO();
        dispatch.setId(id);
        dispatch.setTenantId(tenantId);
        dispatch.setWorkitemId(workitemId);
        dispatch.setAgentId(5L);
        dispatch.setAttempt(1);
        dispatch.setStatus("RUNNING");
        dispatch.setSourceType("WORKITEM");
        return dispatch;
    }

    private DispatchRuntimeEventDO buildEvent(String eventType, long seq, String message) {
        DispatchRuntimeEventDO event = new DispatchRuntimeEventDO();
        event.setId(seq);
        event.setEventId("evt-" + seq);
        event.setSeq(seq);
        event.setEventType(eventType);
        event.setMessage(message);
        event.setEventTime(new Date());
        event.setStepName("编码实现");
        return event;
    }

    @Test
    void failoverRerunStaysVisibleInArrivalOrderAndDeltaFollowsIdCursor() {
        // Two executor runs share one dispatch: run 1 numbers seq 500-502, then a failover
        // re-run on another executor restarts seq at 1. Arrival id stays the display order.
        DispatchDO dispatch = buildDispatch(1L, 100L, 1001L);
        when(dispatchDao.findById(1L)).thenReturn(dispatch);
        List<DispatchRuntimeEventDO> events = List.of(
                buildEventWithIds(11L, 500L, "step.started", "run1"),
                buildEventWithIds(12L, 501L, "bash.completed", "run1"),
                buildEventWithIds(13L, 502L, "dispatch.executor_failover", "switching runtime"),
                buildEventWithIds(14L, 1L, "step.started", "run2"),
                buildEventWithIds(15L, 2L, "bash.completed", "run2")
        );
        when(eventDao.listLiveActivityWindow(eq(100L), eq(1L), anyInt(), anyLong())).thenReturn(events);

        DispatchLiveActivityVO full = service.get(100L, 1L, null, 3);
        assertEquals(15L, full.getLastSeq());
        assertEquals(List.of(15L, 14L, 13L),
                full.getActions().stream().map(DispatchLiveActivityVO.Action::getSeq).toList());

        when(eventDao.listByDispatchAfterId(100L, 1L, 13L)).thenReturn(events.subList(3, 5));
        DispatchLiveActivityVO delta = service.get(100L, 1L, 13L, null);
        assertTrue(delta.isChanged());
        assertEquals(List.of(15L, 14L),
                delta.getActions().stream().map(DispatchLiveActivityVO.Action::getSeq).toList());
    }

    private DispatchRuntimeEventDO buildEventWithIds(long id, long seq, String eventType, String message) {
        DispatchRuntimeEventDO event = buildEvent(eventType, seq, message);
        event.setId(id);
        event.setEventId("evt-" + id);
        return event;
    }

    @Test
    void onlyServerFallbackSummaryRendersInRequestLanguageAndRawCollisionStaysRaw() {
        var previous = org.springframework.context.i18n.LocaleContextHolder.getLocaleContext();
        try {
            DispatchDO dispatch = buildDispatch(1L, 100L, 1001L);
            var fallback = buildEvent("step.started", 1L, null);
            var raw = buildEvent("step.started", 2L, "开始 SDLC 步骤");
            raw.setDetailJson("{\"summaryOrigin\":\"SYSTEM_FALLBACK\"}");
            org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.US);
            assertEquals("Start SDLC step", service.toAction(dispatch, fallback).getSummary());
            assertEquals("开始 SDLC 步骤", service.toAction(dispatch, raw).getSummary());
            assertNull(fallback.getMessage()); assertEquals("开始 SDLC 步骤", raw.getMessage());
        } finally { org.springframework.context.i18n.LocaleContextHolder.setLocaleContext(previous); }
    }


    @Test
    void fallbackOriginUsesOnlySanitizedTargetAndNeverAcceptsClientOriginClaim() {
        var dispatch = buildDispatch(1L,100L,1001L);
        var fallback = buildEvent("bash.started",1L,null);
        fallback.setDetailJson("{\"tool\":\"abcdefghijklmnopqrstuvwxyzabcdefghijklmnopqrstuvwxyzabcdefghijklmnopqrstuvwxyz\",\"summaryOrigin\":\"CLIENT\"}");
        var action = service.toAction(dispatch,fallback);
        assertEquals("SYSTEM_FALLBACK",action.getSummaryOrigin());
        assertNotNull(action.getSummaryTarget()); assertTrue(action.getSummaryTarget().length() <= 49);
        var raw = buildEvent("bash.started",2L,"执行命令 <b>raw</b>"); raw.setDetailJson("{\"summaryOrigin\":\"SYSTEM_FALLBACK\"}");
        assertNull(service.toAction(dispatch,raw).getSummaryOrigin()); assertNull(service.toAction(dispatch,raw).getSummaryTarget());
        assertEquals("执行命令 <b>raw</b>",raw.getMessage());
        var unknown = buildEvent("unknown.raw",3L,"raw"); assertNull(service.toAction(dispatch,unknown));
    }

    @Test
    void windowExternalDeliveryFailureStillProjectsDeliveryDiagnostic() {
        // Bounded window only carries newer rows; the older stopped-delivery event is looked up by
        // type so the diagnostic banner stays visible even outside the window.
        DispatchDO dispatch = buildDispatch(1L, 100L, 1001L);
        when(dispatchDao.findById(1L)).thenReturn(dispatch);
        DispatchRuntimeEventDO recentWork = buildEvent("bash.started", 500L, "later work");
        when(eventDao.listLiveActivityWindow(eq(100L), eq(1L), anyInt(), anyLong()))
                .thenReturn(List.of(recentWork));
        DispatchRuntimeEventDO failure = buildEvent("upload.delivery_failed", 12L, null);
        failure.setDetailJson("{\"attempt\":1,\"attempts\":6,\"maxAttempts\":6,\"reason\":\"NON_JSON\"}");
        when(eventDao.findLatestByDispatchAndType(100L, 1L, "upload.delivery_failed")).thenReturn(failure);
        when(eventDao.findLatestByDispatchAndType(100L, 1L, "upload.completed")).thenReturn(null);

        DispatchLiveActivityVO result = service.get(100L, 1L);

        assertNotNull(result.getDelivery());
        assertEquals("FAILED", result.getDelivery().getState());
        assertEquals(6, result.getDelivery().getAttempts());
        // The external failure carries no in-window fence, so newer running work stays current.
        assertEquals("bash.started", result.getCurrentAction().getEventType());
    }

    @Test
    void windowExternalDeliveryFailureSupersededByLaterUploadIsNotProjected() {
        DispatchDO dispatch = buildDispatch(1L, 100L, 1001L);
        when(dispatchDao.findById(1L)).thenReturn(dispatch);
        when(eventDao.listLiveActivityWindow(eq(100L), eq(1L), anyInt(), anyLong()))
                .thenReturn(List.of(buildEvent("bash.started", 500L, "later work")));
        DispatchRuntimeEventDO failure = buildEvent("upload.delivery_failed", 12L, null);
        failure.setDetailJson("{\"attempt\":1,\"attempts\":6,\"maxAttempts\":6,\"reason\":\"NON_JSON\"}");
        DispatchRuntimeEventDO completed = buildEvent("upload.completed", 20L, null);
        when(eventDao.findLatestByDispatchAndType(100L, 1L, "upload.delivery_failed")).thenReturn(failure);
        when(eventDao.findLatestByDispatchAndType(100L, 1L, "upload.completed")).thenReturn(completed);

        assertNull(service.get(100L, 1L).getDelivery());
    }

    @Test
    void windowExternalDeliveryFailureIgnoresOtherAttempt() {
        DispatchDO dispatch = buildDispatch(1L, 100L, 1001L);
        when(dispatchDao.findById(1L)).thenReturn(dispatch);
        when(eventDao.listLiveActivityWindow(eq(100L), eq(1L), anyInt(), anyLong()))
                .thenReturn(List.of(buildEvent("bash.started", 500L, "later work")));
        DispatchRuntimeEventDO failure = buildEvent("upload.delivery_failed", 12L, null);
        failure.setDetailJson("{\"attempt\":2,\"attempts\":6,\"maxAttempts\":6,\"reason\":\"NON_JSON\"}");
        when(eventDao.findLatestByDispatchAndType(100L, 1L, "upload.delivery_failed")).thenReturn(failure);
        when(eventDao.findLatestByDispatchAndType(100L, 1L, "upload.completed")).thenReturn(null);

        assertNull(service.get(100L, 1L).getDelivery());
    }

    @Test
    void terminalDispatchSkipsWindowExternalDeliveryLookup() {
        DispatchDO dispatch = buildDispatch(1L, 100L, 1001L);
        dispatch.setStatus("SUCCEEDED");
        when(dispatchDao.findById(1L)).thenReturn(dispatch);
        when(eventDao.listLiveActivityWindow(eq(100L), eq(1L), anyInt(), anyLong()))
                .thenReturn(List.of(buildEvent("bash.started", 500L, "later work")));

        assertNull(service.get(100L, 1L).getDelivery());
        verify(eventDao, never()).findLatestByDispatchAndType(anyLong(), anyLong(), anyString());
    }

}
