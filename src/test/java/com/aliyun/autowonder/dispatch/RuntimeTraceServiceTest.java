package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.dispatch.dto.RuntimeActivityTimelineVO;
import com.aliyun.autowonder.dispatch.dto.RuntimeTraceVO;
import com.aliyun.autowonder.runtimeinstance.ManagedCompatibilityGate;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Arrays;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RuntimeTraceServiceTest {
    @Test
    void nativeCreditsOnlyEventsRollUpAcrossSpansTurnsAndSessionsWithoutProxyDoubleCount() {
        DispatchDao dispatches = mock(DispatchDao.class);
        DispatchRuntimeEventDao events = mock(DispatchRuntimeEventDao.class);
        when(dispatches.findById(44L)).thenReturn(dispatch(44L, 1L));
        when(events.listTracePage(1L, 44L, null, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES))
                .thenReturn(List.of(
                        event(1, "llm.usage", "2026-07-30T10:00:00Z", "{\"sessionId\":\"s1\",\"turnId\":\"t1\",\"spanId\":\"m1\",\"source\":\"QODER_NATIVE\",\"credits\":0.5}"),
                        event(2, "llm.usage", "2026-07-30T10:00:01Z", "{\"sessionId\":\"s1\",\"turnId\":\"t1\",\"spanId\":\"m2\",\"credits\":0.25}"),
                        event(3, "llm.usage", "2026-07-30T10:00:02Z", "{\"sessionId\":\"s2\",\"turnId\":\"t2\",\"spanId\":\"m3\",\"credits\":1.25}"),
                        event(4, "llm.usage", "2026-07-30T10:00:03Z", "{\"sessionId\":\"s2\",\"turnId\":\"t2\",\"spanId\":\"proxy\",\"source\":\"TOKEN_PROXY\",\"credits\":9}")));
        RuntimeTraceVO trace = new RuntimeTraceService(dispatches, events, fallback(),
                new ManagedCompatibilityGate(true, () -> true, java.util.Set.of("v1"))).get(1L, 44L);
        assertTrue(trace.getTokenUsage().isAvailable());
        assertEquals(0, trace.getTokenUsage().getTotalTokens());
        assertEquals(2D, trace.getTokenUsage().getCredits());
        assertEquals("QODER_NATIVE", trace.getTokenUsage().getSource());
        assertEquals("AVAILABLE", trace.getTokenUsage().getAvailability());
        var first = trace.getSessions().stream().filter(s -> "s1".equals(s.getSessionId())).findFirst().orElseThrow();
        assertEquals(.75D, first.getTokenUsage().getCredits());
        assertEquals("AVAILABLE", first.getTokenUsage().getAvailability());
        assertEquals(.75D, first.getTurns().getFirst().getTokenUsage().getCredits());
        assertEquals("AVAILABLE", first.getTurns().getFirst().getTokenUsage().getAvailability());
        assertEquals(.5D, first.getTurns().getFirst().getSpans().getFirst().getTokenUsage().getCredits());
        assertEquals("AVAILABLE", first.getTurns().getFirst().getSpans().getFirst().getTokenUsage().getAvailability());
    }

    @Test
    void malformedNativeCreditsNeverEraseOrInflateValidUsage() {
        DispatchDao dispatches = mock(DispatchDao.class);
        DispatchRuntimeEventDao events = mock(DispatchRuntimeEventDao.class);
        when(dispatches.findById(44L)).thenReturn(dispatch(44L, 1L));
        when(events.listTracePage(1L, 44L, null, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES))
                .thenReturn(List.of(
                        event(1, "llm.usage", "2026-07-30T10:00:00Z", "{\"sessionId\":\"s\",\"turnId\":\"t\",\"spanId\":\"one\",\"credits\":0.5}"),
                        event(2, "llm.usage", "2026-07-30T10:00:01Z", "{\"sessionId\":\"s\",\"turnId\":\"t\",\"spanId\":\"two\",\"credits\":-1}"),
                        event(3, "llm.usage", "2026-07-30T10:00:02Z", "{\"sessionId\":\"s\",\"turnId\":\"t\",\"spanId\":\"three\",\"credits\":\"NaN\"}"),
                        event(4, "llm.usage", "2026-07-30T10:00:03Z", "{\"sessionId\":\"s\",\"turnId\":\"t\",\"spanId\":\"four\",\"inputTokens\":3}")));
        RuntimeTraceVO trace = new RuntimeTraceService(dispatches, events, fallback(),
                new ManagedCompatibilityGate(true, () -> true, java.util.Set.of("v1"))).get(1L, 44L);
        assertEquals(.5D, trace.getTokenUsage().getCredits());
        assertEquals(3, trace.getTokenUsage().getTotalTokens());
    }

    @Test
    void onlyCompleteTracesUseDispatchAccountingAndHistoryRetainsTheHeadCursor() {
        DispatchDao dispatches = mock(DispatchDao.class);
        DispatchRuntimeEventDao events = mock(DispatchRuntimeEventDao.class);
        RuntimeTraceUsageFallback usage = mock(RuntimeTraceUsageFallback.class);
        RuntimeTraceService service = new RuntimeTraceService(dispatches, events, usage, new ManagedCompatibilityGate(true, () -> true, java.util.Set.of("v1")));
        when(dispatches.findById(44L)).thenReturn(dispatch(44L, 1L));
        when(events.latestArrivalId(1L, 44L)).thenReturn(11L);
        DispatchRuntimeEventDO oldest = event(2, "step.started", "2026-07-30T10:00:00Z", "{}");
        DispatchRuntimeEventDO latest = event(11, "step.failed", "2026-07-30T10:00:01Z", "{}");
        latest.setOlderId(2L);
        when(events.listTracePage(1L, 44L, null, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES))
                .thenReturn(List.of(latest));
        when(events.listTracePage(1L, 44L, 11L, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES))
                .thenReturn(List.of(oldest));

        RuntimeTraceVO.TokenUsage dispatchTotal = new RuntimeTraceVO.TokenUsage();
        dispatchTotal.setCredits(3.5D);
        when(usage.dispatchTotal(1L, 44L)).thenReturn(dispatchTotal);
        RuntimeTraceVO partial = service.get(1L, 44L);
        assertEquals(11L, partial.getLastSeq());
        assertEquals(3.5D, partial.getDispatchTokenUsage().getCredits());
        assertFalse(partial.getTokenUsage().isAvailable());
        assertEquals(11L, service.get(1L, 44L, null, 11L).getLastSeq());
        assertEquals(11L, service.getLogWindow(1L, 44L, null, 2L).getLastSeq());
        latest.setOlderId(null);
        latest.setOmittedPayloadBytes(RuntimeTraceService.PAGE_BYTES + 1);
        service.get(1L, 44L);
        org.mockito.Mockito.verify(usage, org.mockito.Mockito.never()).apply(org.mockito.Mockito.anyLong(),
                org.mockito.Mockito.anyLong(), org.mockito.Mockito.any());

        latest.setOmittedPayloadBytes(null);
        RuntimeTraceVO complete = service.get(1L, 44L);
        org.mockito.Mockito.verify(usage).apply(1L, 44L, complete);
    }

    @Test
    void admittedQcaDispatchDoesNotUseProxyAccountingOnPagesWithoutProviderEvents() {
        DispatchDao dispatches = mock(DispatchDao.class);
        DispatchRuntimeEventDao events = mock(DispatchRuntimeEventDao.class);
        RuntimeTraceUsageFallback usage = mock(RuntimeTraceUsageFallback.class);
        when(dispatches.findById(44L)).thenReturn(dispatch(44L, 1L));
        when(events.isQcaDispatch(1L, 44L)).thenReturn(true);
        when(events.latestArrivalId(1L, 44L)).thenReturn(20L);
        when(events.listTracePage(1L, 44L, 20L, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES))
                .thenReturn(List.of(event(1, "step.started", "2026-07-30T10:00:00Z", "{}")));
        RuntimeTraceVO trace = new RuntimeTraceService(dispatches, events, usage, new ManagedCompatibilityGate(true, () -> true, java.util.Set.of("v1"))).get(1L, 44L, null, 20L);
        assertEquals(20L, trace.getLastSeq());
        assertFalse(trace.getTokenUsage().isAvailable());
        assertNull(trace.getDispatchTokenUsage());
        org.mockito.Mockito.verifyNoInteractions(usage);
    }

    @Test
    void unavailableLegacySchemaNeverQueriesQcaDispatchSnapshot() {
        DispatchDao dispatches = mock(DispatchDao.class);
        DispatchRuntimeEventDao events = mock(DispatchRuntimeEventDao.class);
        RuntimeTraceUsageFallback usage = mock(RuntimeTraceUsageFallback.class);
        ManagedCompatibilityGate gate = new ManagedCompatibilityGate(true, () -> false, java.util.Set.of("v1"));
        when(dispatches.findById(44L)).thenReturn(dispatch(44L, 1L));
        when(events.listTracePage(1L, 44L, null, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES))
                .thenReturn(List.of(event(1, "step.started", "2026-07-30T10:00:00Z", "{}")));

        RuntimeTraceVO trace = new RuntimeTraceService(dispatches, events, usage, gate).get(1L, 44L);

        assertEquals(1, trace.getEvents().size());
        org.mockito.Mockito.verify(events, org.mockito.Mockito.never())
                .isQcaDispatch(org.mockito.Mockito.anyLong(), org.mockito.Mockito.anyLong());
        org.mockito.Mockito.verify(usage).apply(1L, 44L, trace);
    }

    @Test
    void unauthorizedTenantNeverQueriesQcaDispatchOrCompatibilityGate() {
        DispatchDao dispatches = mock(DispatchDao.class);
        DispatchRuntimeEventDao events = mock(DispatchRuntimeEventDao.class);
        RuntimeTraceUsageFallback usage = mock(RuntimeTraceUsageFallback.class);
        ManagedCompatibilityGate gate = new ManagedCompatibilityGate(true, () -> {
            throw new AssertionError("unauthorized request reached the compatibility gate");
        }, java.util.Set.of("v1"));
        when(dispatches.findById(44L)).thenReturn(dispatch(44L, 2L));
        RuntimeTraceService service = new RuntimeTraceService(dispatches, events, usage, gate);

        assertThrows(com.aliyun.autowonder.common.error.BizException.class, () -> service.get(1L, 44L));

        org.mockito.Mockito.verify(events, org.mockito.Mockito.never())
                .isQcaDispatch(org.mockito.Mockito.anyLong(), org.mockito.Mockito.anyLong());
        org.mockito.Mockito.verifyNoInteractions(events, usage);
    }

    @Test
    void unexpectedCompatibilityFailureIsNotTreatedAsLegacySchema() {
        DispatchDao dispatches = mock(DispatchDao.class);
        DispatchRuntimeEventDao events = mock(DispatchRuntimeEventDao.class);
        RuntimeTraceUsageFallback usage = mock(RuntimeTraceUsageFallback.class);
        IllegalStateException failure = new IllegalStateException("unexpected schema detector failure");
        ManagedCompatibilityGate gate = new ManagedCompatibilityGate(true, () -> {
            throw failure;
        }, java.util.Set.of("v1"));
        when(dispatches.findById(44L)).thenReturn(dispatch(44L, 1L));
        when(events.listTracePage(1L, 44L, null, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES))
                .thenReturn(List.of());
        RuntimeTraceService service = new RuntimeTraceService(dispatches, events, usage, gate);

        assertEquals(failure, assertThrows(IllegalStateException.class, () -> service.get(1L, 44L)));
        org.mockito.Mockito.verify(events, org.mockito.Mockito.never())
                .isQcaDispatch(org.mockito.Mockito.anyLong(), org.mockito.Mockito.anyLong());
        org.mockito.Mockito.verifyNoInteractions(usage);
    }

    @Test
    void omittedQcaPacketsKeepByteMetadataWithoutInventingGenericToolObservations() {
        DispatchDao dispatches = mock(DispatchDao.class);
        DispatchRuntimeEventDao events = mock(DispatchRuntimeEventDao.class);
        RuntimeTraceUsageFallback usage = mock(RuntimeTraceUsageFallback.class);
        when(dispatches.findById(44L)).thenReturn(dispatch(44L, 1L));
        DispatchRuntimeEventDO model = event(1, "llm.completed", "2026-07-30T10:00:00Z", "not parsed");
        model.setOmittedPayloadBytes(RuntimeTraceService.PAGE_BYTES + 1);
        DispatchRuntimeEventDO tool = event(2, "mcp.result", "2026-07-30T10:00:01Z", "not parsed");
        tool.setOmittedPayloadBytes(RuntimeTraceService.PAGE_BYTES + 2);
        when(events.listTracePage(1L, 44L, null, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES))
                .thenReturn(List.of(model, tool));
        String routing = "{\"provider\":\"qca\",\"sessionId\":\"s\",\"turnId\":\"t\",\"spanId\":\"omitted\",\"status\":\"succeeded\"}";
        when(events.selectOmittedTraceRouting(1L, 44L, 1L)).thenReturn(routing);
        when(events.selectOmittedTraceRouting(1L, 44L, 2L)).thenReturn(routing);
        RuntimeTraceVO trace = new RuntimeTraceService(dispatches, events, usage, new ManagedCompatibilityGate(true, () -> true, java.util.Set.of("v1"))).get(1L, 44L);
        assertEquals(RuntimeTraceService.PAGE_BYTES + 1, trace.getEvents().get(0).getDetail().get("originalPayloadBytes"));
        assertEquals(Boolean.TRUE, trace.getEvents().get(0).getDetail().get("truncated"));
        assertTrue(trace.getSessions().get(0).getTurns().get(0).getSpans().isEmpty());
        assertTrue(trace.getSessions().get(0).getTurns().get(0).getObservations().isEmpty());
        assertFalse(trace.getTokenUsage().isAvailable());
        org.mockito.Mockito.verifyNoInteractions(usage);
    }

    @Test
    void logWindowIsBoundedAndUsesArrivalIdsAcrossExecutorRestarts() {
        DispatchDao dispatchDao = mock(DispatchDao.class);
        DispatchRuntimeEventDao eventDao = mock(DispatchRuntimeEventDao.class);
        when(dispatchDao.findById(44L)).thenReturn(dispatch(44L, 1L));
        List<DispatchRuntimeEventDO> rows = new java.util.ArrayList<>();
        for (long id = 102; id <= 301; id++) {
            DispatchRuntimeEventDO row = event(1, "agent.message", "2026-07-30T10:00:00Z", "{\"contentSummary\":\"raw\"}");
            row.setId(id);
            rows.add(row);
        }
        rows.get(0).setOlderId(101L);
        when(eventDao.latestArrivalId(1L, 44L)).thenReturn(301L);
        when(eventDao.listTracePage(1L, 44L, null, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES)).thenReturn(rows);
        RuntimeTraceService service = new RuntimeTraceService(dispatchDao, eventDao, fallback(), new ManagedCompatibilityGate(true, () -> true, java.util.Set.of("v1")));
        RuntimeTraceVO window = service.getLogWindow(1L, 44L, null, null);
        assertEquals(200, window.getEvents().size());
        assertEquals(301L, window.getLastSeq());
        assertEquals(102L, window.getNextBeforeId());
        assertEquals("raw", window.getEvents().get(0).getDetail().get("contentSummary"));
        assertFalse(service.getLogWindow(1L, 44L, 301L, null).isChanged());
        org.mockito.Mockito.verify(eventDao).listTracePage(1L, 44L, null, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES);
        assertThrows(com.aliyun.autowonder.common.error.BizException.class,
                () -> service.getLogWindow(2L, 44L, null, null));
    }

    @Test
    void projectsStoredEventsWithoutAnotherTraceTable() {
        DispatchDao dispatchDao = mock(DispatchDao.class);
        DispatchRuntimeEventDao eventDao = mock(DispatchRuntimeEventDao.class);
        DispatchDO dispatch = new DispatchDO();
        dispatch.setId(44L);
        dispatch.setTenantId(1L);
        when(dispatchDao.findById(44L)).thenReturn(dispatch);
        DispatchRuntimeEventDO source = new DispatchRuntimeEventDO();
        source.setId(7L);
        source.setEventId("44:7");
        source.setSeq(7L);
        source.setEventType("bash.call");
        source.setDetailJson("{\"runtimeId\":\"rt1\",\"provider\":\"codex\",\"sessionId\":\"s1\",\"turnId\":\"t1\",\"spanId\":\"span1\"}");
        when(eventDao.listTracePage(1L, 44L, null, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES)).thenReturn(List.of(source));

        RuntimeTraceVO trace = new RuntimeTraceService(dispatchDao, eventDao, fallback(), new ManagedCompatibilityGate(true, () -> true, java.util.Set.of("v1"))).get(1L, 44L);

        assertEquals(44L, trace.getDispatchId());
        assertEquals("44:7", trace.getEvents().get(0).getEventId());
        assertEquals("t1", trace.getEvents().get(0).getDetail().get("turnId"));
        assertEquals("rt1", trace.getRuntimeId());
        assertEquals("s1", trace.getSessions().get(0).getSessionId());
        assertEquals("t1", trace.getSessions().get(0).getTurns().get(0).getTurnId());
        assertEquals("span1", trace.getSessions().get(0).getTurns().get(0).getSpans().get(0).getSpanId());
    }

    @Test
    void foldsSessionTurnsToolsAndUsageWithoutDoubleCounting() {
        DispatchDao dispatchDao = mock(DispatchDao.class);
        DispatchRuntimeEventDao eventDao = mock(DispatchRuntimeEventDao.class);
        DispatchDO dispatch = dispatch(45L, 1L);
        when(dispatchDao.findById(45L)).thenReturn(dispatch);
        when(eventDao.listTracePage(1L, 45L, null, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES)).thenReturn(List.of(
                event(1, "step.started", "2026-07-30T10:00:00Z", "{\"stepId\":\"implementation\",\"stepName\":\"Implementation\"}"),
                event(2, "session.started", "2026-07-30T10:00:01Z", "{\"runtimeId\":\"rt1\",\"provider\":\"codex\",\"sessionId\":\"s1\"}"),
                event(3, "turn.started", "2026-07-30T10:00:02Z", "{\"sessionId\":\"s1\",\"turnId\":\"t1\",\"spanId\":\"t1:llm\"}"),
                event(4, "llm.started", "2026-07-30T10:00:02Z", "{\"sessionId\":\"s1\",\"turnId\":\"t1\",\"spanId\":\"t1:llm\",\"model\":\"gpt-5\"}"),
                event(5, "bash.call", "2026-07-30T10:00:03Z", "{\"sessionId\":\"s1\",\"turnId\":\"t1\",\"spanId\":\"call-1\",\"callId\":\"call-1\",\"tool\":\"bash\",\"inputSummary\":\"pnpm test\"}"),
                event(6, "bash.result", "2026-07-30T10:00:05Z", "{\"sessionId\":\"s1\",\"turnId\":\"t1\",\"spanId\":\"call-1\",\"callId\":\"call-1\",\"tool\":\"bash\",\"status\":\"ok\",\"durationMs\":1500,\"outputSummary\":\"26 passed\"}"),
                event(7, "llm.usage", "2026-07-30T10:00:06Z", "{\"sessionId\":\"s1\",\"turnId\":\"t1\",\"spanId\":\"t1:llm\",\"model\":\"gpt-5\",\"inputTokens\":1200,\"outputTokens\":300,\"reasoningTokens\":80,\"cacheReadTokens\":400}"),
                event(8, "llm.completed", "2026-07-30T10:00:07Z", "{\"sessionId\":\"s1\",\"turnId\":\"t1\",\"spanId\":\"t1:llm\",\"durationMs\":5000}"),
                event(9, "turn.completed", "2026-07-30T10:00:08Z", "{\"sessionId\":\"s1\",\"turnId\":\"t1\",\"spanId\":\"t1:llm\",\"durationMs\":6000}"),
                event(10, "session.interrupted", "2026-07-30T10:00:09Z", "{\"sessionId\":\"s1\",\"reason\":\"paused\",\"checkpointSeq\":18}"),
                event(11, "session.resumed", "2026-07-30T10:01:00Z", "{\"sessionId\":\"s1\",\"mode\":\"resume\"}"),
                event(12, "turn.started", "2026-07-30T10:01:01Z", "{\"sessionId\":\"s1\",\"turnId\":\"t2\",\"spanId\":\"t2:llm\"}"),
                event(13, "llm.usage", "2026-07-30T10:01:04Z", "{\"sessionId\":\"s1\",\"turnId\":\"t2\",\"spanId\":\"t2:llm\",\"inputTokens\":500,\"outputTokens\":100}"),
                event(14, "turn.interrupted", "2026-07-30T10:01:05Z", "{\"sessionId\":\"s1\",\"turnId\":\"t2\",\"spanId\":\"t2:llm\",\"durationMs\":4000}"),
                event(15, "session.interrupted", "2026-07-30T10:01:06Z", "{\"sessionId\":\"s1\",\"reason\":\"paused\"}")));

        RuntimeTraceVO trace = new RuntimeTraceService(dispatchDao, eventDao, fallback(), new ManagedCompatibilityGate(true, () -> true, java.util.Set.of("v1"))).get(1L, 45L, null);

        assertTrue(trace.isChanged());
        assertEquals(15L, trace.getLastSeq());
        assertEquals(2100L, trace.getTokenUsage().getTotalTokens());
        assertTrue(trace.getTokenUsage().isAvailable());
        assertEquals(1700L, trace.getTokenUsage().getInputTokens());
        assertEquals(400L, trace.getTokenUsage().getOutputTokens());
        assertEquals(80L, trace.getTokenUsage().getReasoningTokens());
        RuntimeTraceVO.Session session = trace.getSessions().get(0);
        assertEquals("INTERRUPTED", session.getStatus());
        assertEquals(2, session.getTurns().size());
        assertEquals(65_000L, session.getDurationMs());
        assertEquals(2100L, session.getTokenUsage().getTotalTokens());
        RuntimeTraceVO.Turn first = session.getTurns().get(0);
        assertEquals("implementation", first.getStepId());
        assertEquals("Implementation", first.getStepName());
        assertEquals("COMPLETED", first.getStatus());
        assertEquals(6000L, first.getDurationMs());
        assertEquals(1500L, first.getTokenUsage().getTotalTokens());
        RuntimeTraceVO.Span bash = first.getSpans().stream()
                .filter(span -> "BASH".equals(span.getKind())).findFirst().orElseThrow();
        assertEquals("COMPLETED", bash.getStatus());
        assertEquals(1500L, bash.getDurationMs());
        assertEquals("pnpm test", bash.getInputSummary());
        assertEquals("26 passed", bash.getOutputSummary());
        assertEquals(2, session.getBoundaries().stream()
                .filter(boundary -> "INTERRUPTED".equals(boundary.getKind())).count());
        assertEquals(1, session.getBoundaries().stream()
                .filter(boundary -> "RESUMED".equals(boundary.getKind())).count());
    }

    @Test
    void preservesFullPromptsAndToolPayloadAndMarksMissingQoderUsageUnavailable() {
        DispatchDao dispatchDao = mock(DispatchDao.class);
        DispatchRuntimeEventDao eventDao = mock(DispatchRuntimeEventDao.class);
        when(dispatchDao.findById(48L)).thenReturn(dispatch(48L, 1L));
        when(eventDao.listTracePage(1L, 48L, null, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES)).thenReturn(List.of(
                event(1, "session.started", "2026-07-30T10:00:00Z", "{\"sessionId\":\"qoder-session\",\"provider\":\"qoder\"}"),
                event(2, "turn.started", "2026-07-30T10:00:01Z", "{\"sessionId\":\"qoder-session\",\"turnId\":\"turn-1\",\"prompt\":\"full user prompt\",\"systemPrompt\":\"full system prompt\"}"),
                event(3, "bash.call", "2026-07-30T10:00:02Z", "{\"sessionId\":\"qoder-session\",\"turnId\":\"turn-1\",\"spanId\":\"call-1\",\"tool\":\"Bash\",\"input\":{\"command\":\"pwd\",\"Authorization\":\"Bearer raw\"}}"),
                event(4, "bash.result", "2026-07-30T10:00:03Z", "{\"sessionId\":\"qoder-session\",\"turnId\":\"turn-1\",\"spanId\":\"call-1\",\"tool\":\"Bash\",\"status\":\"completed\",\"output\":\"/workspace\\n\",\"durationMs\":1000}"),
                event(5, "llm.started", "2026-07-30T10:00:01Z", "{\"sessionId\":\"qoder-session\",\"turnId\":\"turn-1\",\"spanId\":\"turn-1:llm\",\"model\":\"qmodel_latest\"}"),
                event(6, "agent.message", "2026-07-30T10:00:03Z", "{\"providerEvent\":true,\"sessionId\":\"qoder-session\",\"turnId\":\"turn-1\",\"spanId\":\"turn-1:llm\",\"content\":\"hello \"}"),
                event(7, "agent.message", "2026-07-30T10:00:03Z", "{\"providerEvent\":true,\"sessionId\":\"qoder-session\",\"turnId\":\"turn-1\",\"spanId\":\"turn-1:llm\",\"content\":\"world\"}"),
                event(8, "agent.tool_use", "2026-07-30T10:00:03Z", "{\"sessionId\":\"qoder-session\",\"turnId\":\"turn-1\",\"spanId\":\"skill-1\",\"tool\":\"Skill\",\"input\":{\"skill\":\"verify\",\"args\":\"run tests\"}}"),
                event(9, "agent.tool_result", "2026-07-30T10:00:04Z", "{\"sessionId\":\"qoder-session\",\"turnId\":\"turn-1\",\"spanId\":\"skill-1\",\"tool\":\"Skill\",\"status\":\"completed\",\"output\":\"done\",\"durationMs\":900}"),
                event(10, "agent.message", "2026-07-30T10:00:04Z", "{\"sessionId\":\"qoder-session\",\"turnId\":\"turn-1\",\"spanId\":\"internal\",\"content\":\"runtime diagnostic\"}"),
                event(11, "turn.completed", "2026-07-30T10:00:04Z", "{\"sessionId\":\"qoder-session\",\"turnId\":\"turn-1\",\"durationMs\":3000}")));

        RuntimeTraceVO trace = new RuntimeTraceService(dispatchDao, eventDao, fallback(), new ManagedCompatibilityGate(true, () -> true, java.util.Set.of("v1"))).get(1L, 48L);

        RuntimeTraceVO.Turn turn = trace.getSessions().get(0).getTurns().get(0);
        assertEquals(4_000L, trace.getSessions().get(0).getDurationMs());
        assertEquals("full user prompt", turn.getPrompt());
        assertEquals("full system prompt", turn.getSystemPrompt());
        assertFalse(turn.getTokenUsage().isAvailable());
        assertFalse(trace.getTokenUsage().isAvailable());
        RuntimeTraceVO.Span bash = turn.getSpans().stream().filter(span -> "BASH".equals(span.getKind())).findFirst().orElseThrow();
        assertEquals("pwd", ((java.util.Map<?, ?>) bash.getInput()).get("command"));
        assertEquals("Bearer raw", ((java.util.Map<?, ?>) bash.getInput()).get("Authorization"));
        assertEquals("/workspace\n", bash.getOutput());
        RuntimeTraceVO.Span provider = turn.getSpans().stream().filter(span -> "PROVIDER".equals(span.getKind())).findFirst().orElseThrow();
        assertEquals("hello world", provider.getContent());
        assertEquals(1, turn.getSpans().stream().filter(span -> "PROVIDER".equals(span.getKind())).count());
        RuntimeTraceVO.Span skill = turn.getSpans().stream().filter(span -> "SKILL".equals(span.getKind())).findFirst().orElseThrow();
        assertEquals("verify", skill.getName());
        assertEquals(900L, skill.getDurationMs());
        assertEquals("done", skill.getOutput());
    }

    @Test
    void returnsLightweightUnchangedResponseAfterKnownSequence() {
        DispatchDao dispatchDao = mock(DispatchDao.class);
        DispatchRuntimeEventDao eventDao = mock(DispatchRuntimeEventDao.class);
        when(dispatchDao.findById(46L)).thenReturn(dispatch(46L, 1L));
        when(eventDao.latestArrivalId(1L, 46L)).thenReturn(4L);

        RuntimeTraceVO trace = new RuntimeTraceService(dispatchDao, eventDao, fallback(), new ManagedCompatibilityGate(true, () -> true, java.util.Set.of("v1"))).get(1L, 46L, 4L);

        assertFalse(trace.isChanged());
        assertEquals(4L, trace.getLastSeq());
        org.mockito.Mockito.verify(eventDao, org.mockito.Mockito.never())
                .listTracePage(1L, 46L, null, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES);
        assertTrue(trace.getEvents().isEmpty());
        assertTrue(trace.getSessions().isEmpty());
    }

    @Test
    void treatsResumeOfTheSameProviderSessionAsContinuityNotFork() {
        DispatchDao dispatchDao = mock(DispatchDao.class);
        DispatchRuntimeEventDao eventDao = mock(DispatchRuntimeEventDao.class);
        when(dispatchDao.findById(47L)).thenReturn(dispatch(47L, 1L));
        when(eventDao.listTracePage(1L, 47L, null, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES)).thenReturn(List.of(
                event(1, "session.resumed", "2026-07-30T10:00:00Z",
                        "{\"sessionId\":\"s1\",\"parentSessionId\":\"s1\"}")));

        RuntimeTraceVO trace = new RuntimeTraceService(dispatchDao, eventDao, fallback(), new ManagedCompatibilityGate(true, () -> true, java.util.Set.of("v1"))).get(1L, 47L);

        assertEquals(1, trace.getSessions().size());
        assertNull(trace.getSessions().get(0).getParentSessionId());
        assertEquals("RUNNING", trace.getSessions().get(0).getStatus());
        assertEquals("RESUMED", trace.getSessions().get(0).getBoundaries().get(0).getKind());
    }

    @Test
    void mergesConsecutiveMessagesFromOneStreamAndExcludesToolInputs() {
        DispatchDao dispatchDao = mock(DispatchDao.class);
        DispatchRuntimeEventDao eventDao = mock(DispatchRuntimeEventDao.class);
        when(dispatchDao.findById(49L)).thenReturn(dispatch(49L, 1L));
        DispatchRuntimeEventDO firstMessage = event(1, "agent.message", "2026-07-30T10:00:00Z",
                "{\"sessionId\":\"s1\",\"turnId\":\"t1\",\"spanId\":\"llm\",\"content\":\"hello \"}");
        firstMessage.setGmtCreate(Date.from(Instant.parse("2026-07-30T10:10:00Z")));
        DispatchRuntimeEventDO secondMessage = event(2, "agent.message", "2026-07-30T10:00:01Z",
                "{\"sessionId\":\"s1\",\"turnId\":\"t1\",\"spanId\":\"llm\"}");
        secondMessage.setMessage("world");
        DispatchRuntimeEventDO toolCall = event(3, "bash.call", "2026-07-30T10:00:02Z",
                "{\"sessionId\":\"s1\",\"turnId\":\"t1\",\"spanId\":\"tool\",\"input\":{\"command\":\"cat /secrets\",\"token\":\"Bearer raw\"}}");
        DispatchRuntimeEventDO messageAfterTool = event(4, "agent.message", "2026-07-30T10:00:03Z",
                "{\"sessionId\":\"s1\",\"turnId\":\"t1\",\"spanId\":\"llm\",\"content\":\"after tool\"}");
        messageAfterTool.setEventTime(null);
        messageAfterTool.setGmtCreate(Date.from(Instant.parse("2026-07-30T10:00:04Z")));
        when(eventDao.listTracePage(1L, 49L, null, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES)).thenReturn(
                List.of(firstMessage, secondMessage, toolCall, messageAfterTool));

        RuntimeActivityTimelineVO timeline = new RuntimeTraceService(dispatchDao, eventDao, fallback(), new ManagedCompatibilityGate(true, () -> true, java.util.Set.of("v1"))).getActivities(1L, 49L);

        assertEquals(2, timeline.getActivities().size());
        RuntimeActivityTimelineVO.Activity merged = timeline.getActivities().get(0);
        assertEquals(1L, merged.getSeq());
        assertEquals("2026-07-30T10:00:00Z", merged.getEventTime());
        assertEquals("agent.message", merged.getEventType());
        assertEquals("INFO", merged.getLevel());
        assertEquals("hello world", merged.getContent());
        RuntimeActivityTimelineVO.Activity afterTool = timeline.getActivities().get(1);
        assertEquals("2026-07-30T10:00:04Z", afterTool.getEventTime());
        assertEquals("after tool", afterTool.getContent());
        assertTrue(timeline.getActivities().stream().noneMatch(activity -> activity.getContent().contains("Bearer raw")));
        assertTrue(Arrays.stream(RuntimeActivityTimelineVO.class.getDeclaredFields())
                .map(field -> field.getName())
                .noneMatch(name -> "changed".equals(name) || "lastSeq".equals(name)));
        assertTrue(Arrays.stream(RuntimeActivityTimelineVO.Activity.class.getDeclaredFields())
                .map(field -> field.getName())
                .noneMatch(name -> "detailJson".equals(name) || "input".equals(name)));
    }

    @Test
    void prefersStoredErrorOverFailureDetailReason() {
        DispatchDao dispatchDao = mock(DispatchDao.class);
        DispatchRuntimeEventDao eventDao = mock(DispatchRuntimeEventDao.class);
        when(dispatchDao.findById(50L)).thenReturn(dispatch(50L, 1L));
        DispatchRuntimeEventDO failed = event(1, "step.failed", "2026-07-30T10:00:00Z",
                "{\"reason\":\"detail failure reason\",\"error\":\"detail error\",\"message\":\"detail message\"}");
        failed.setError("stored error");
        failed.setMessage("stored message");
        when(eventDao.listTracePage(1L, 50L, null, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES)).thenReturn(List.of(failed));

        RuntimeActivityTimelineVO timeline = new RuntimeTraceService(dispatchDao, eventDao, fallback(), new ManagedCompatibilityGate(true, () -> true, java.util.Set.of("v1"))).getActivities(1L, 50L);

        assertEquals(1, timeline.getActivities().size());
        RuntimeActivityTimelineVO.Activity activity = timeline.getActivities().get(0);
        assertEquals("ERROR", activity.getLevel());
        assertEquals("step.failed", activity.getEventType());
        assertEquals("stored error", activity.getContent());
    }

    @Test
    void includesFailureFallbacksButSkipsTextlessAndNonFailureReasons() {
        DispatchDao dispatchDao = mock(DispatchDao.class);
        DispatchRuntimeEventDao eventDao = mock(DispatchRuntimeEventDao.class);
        when(dispatchDao.findById(51L)).thenReturn(dispatch(51L, 1L));
        DispatchRuntimeEventDO reasonFallback = event(1, "step.failed", "2026-07-30T10:00:00Z", "{\"reason\":\"reason fallback\"}");
        DispatchRuntimeEventDO errorFallback = event(2, "session.failed", "2026-07-30T10:00:01Z", "{\"error\":\"error fallback\"}");
        DispatchRuntimeEventDO messageFallback = event(3, "dispatch.failed", "2026-07-30T10:00:02Z", "{}");
        messageFallback.setMessage("stored message fallback");
        DispatchRuntimeEventDO textlessFailure = event(4, "session.failed", "2026-07-30T10:00:03Z", "{}");
        DispatchRuntimeEventDO paused = event(5, "session.interrupted", "2026-07-30T10:00:04Z", "{\"reason\":\"paused\"}");
        when(eventDao.listTracePage(1L, 51L, null, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES)).thenReturn(List.of(
                reasonFallback, errorFallback, messageFallback, textlessFailure, paused));

        RuntimeActivityTimelineVO timeline = new RuntimeTraceService(dispatchDao, eventDao, fallback(), new ManagedCompatibilityGate(true, () -> true, java.util.Set.of("v1"))).getActivities(1L, 51L);

        assertEquals(3, timeline.getActivities().size());
        assertEquals("reason fallback", timeline.getActivities().get(0).getContent());
        assertEquals("error fallback", timeline.getActivities().get(1).getContent());
        assertEquals("stored message fallback", timeline.getActivities().get(2).getContent());
        assertTrue(timeline.getActivities().stream().allMatch(activity -> "ERROR".equals(activity.getLevel())));
    }

    @Test
    void returnsArrivalOrderedCompleteSnapshotsAroundNullSequenceFailover() {
        DispatchDao dispatchDao = mock(DispatchDao.class);
        DispatchRuntimeEventDao eventDao = mock(DispatchRuntimeEventDao.class);
        when(dispatchDao.findById(52L)).thenReturn(dispatch(52L, 1L));
        DispatchRuntimeEventDO firstMessage = event(10, "agent.message", "2026-07-30T10:00:00Z",
                "{\"sessionId\":\"s1\",\"turnId\":\"t1\",\"spanId\":\"llm\",\"content\":\"first message\"}");
        DispatchRuntimeEventDO failover = event(0, "dispatch.executor_failover", "2026-07-30T10:00:01Z", "{}");
        failover.setSeq(null);
        failover.setError("Runtime switching failed");
        DispatchRuntimeEventDO secondMessage = event(11, "agent.message", "2026-07-30T10:00:02Z",
                "{\"sessionId\":\"s1\",\"turnId\":\"t1\",\"spanId\":\"llm\",\"content\":\"second message\"}");
        when(eventDao.listTracePage(1L, 52L, null, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES)).thenReturn(
                List.of(firstMessage), List.of(firstMessage, failover, secondMessage));

        RuntimeTraceService service = new RuntimeTraceService(dispatchDao, eventDao, fallback(), new ManagedCompatibilityGate(true, () -> true, java.util.Set.of("v1")));
        RuntimeActivityTimelineVO firstSnapshot = service.getActivities(1L, 52L);
        RuntimeActivityTimelineVO secondSnapshot = service.getActivities(1L, 52L);

        assertEquals(1, firstSnapshot.getActivities().size());
        assertEquals("first message", firstSnapshot.getActivities().get(0).getContent());
        assertEquals(3, secondSnapshot.getActivities().size());
        assertEquals("first message", secondSnapshot.getActivities().get(0).getContent());
        assertEquals("ERROR", secondSnapshot.getActivities().get(1).getLevel());
        assertEquals("Runtime switching failed", secondSnapshot.getActivities().get(1).getContent());
        assertEquals("second message", secondSnapshot.getActivities().get(2).getContent());
        org.mockito.Mockito.verify(eventDao, org.mockito.Mockito.times(2))
                .listTracePage(1L, 52L, null, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES);
    }

    @Test
    void skipsStructuredDetailValuesToAvoidRawPayloadLeaks() {
        DispatchDao dispatchDao = mock(DispatchDao.class);
        DispatchRuntimeEventDao eventDao = mock(DispatchRuntimeEventDao.class);
        when(dispatchDao.findById(53L)).thenReturn(dispatch(53L, 1L));
        when(eventDao.listTracePage(1L, 53L, null, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES)).thenReturn(List.of(
                event(1, "agent.message", "2026-07-30T10:00:00Z",
                        "{\"content\":{\"input\":{\"token\":\"Bearer raw\"}}}"),
                event(2, "step.failed", "2026-07-30T10:00:01Z",
                        "{\"reason\":{\"prompt\":\"full secret prompt\"}}}")));

        RuntimeActivityTimelineVO timeline = new RuntimeTraceService(dispatchDao, eventDao, fallback(), new ManagedCompatibilityGate(true, () -> true, java.util.Set.of("v1"))).getActivities(1L, 53L);

        assertTrue(timeline.getActivities().isEmpty());
    }

    @Test
    void rejectsJsonStringsFromActivityCandidatesButKeepsPlainText() {
        DispatchDao dispatchDao = mock(DispatchDao.class);
        DispatchRuntimeEventDao eventDao = mock(DispatchRuntimeEventDao.class);
        when(dispatchDao.findById(63L)).thenReturn(dispatch(63L, 1L));
        DispatchRuntimeEventDO storedJsonMessage = event(1, "agent.message", "2026-07-30T10:00:00Z", "{}");
        storedJsonMessage.setMessage("{\"token\":\"stored message leak\"}");
        DispatchRuntimeEventDO detailJsonContent = event(2, "agent.message", "2026-07-30T10:00:01Z",
                "{\"content\":\"[\\\"detail message leak\\\"]\"}");
        DispatchRuntimeEventDO structuredFailure = event(3, "step.failed", "2026-07-30T10:00:02Z",
                "{\"reason\":\"{\\\"reason\\\":\\\"detail reason leak\\\"}\",\"error\":\"[\\\"detail error leak\\\"]\",\"message\":\"{\\\"message\\\":\\\"detail message leak\\\"}\"}");
        structuredFailure.setError("{\"error\":\"stored error leak\"}");
        structuredFailure.setMessage("[\"stored message leak\"]");
        DispatchRuntimeEventDO plainMessage = event(4, "agent.message", "2026-07-30T10:00:03Z", "{}");
        plainMessage.setMessage("plain stored message");
        DispatchRuntimeEventDO plainDetailMessage = event(5, "agent.message", "2026-07-30T10:00:04Z",
                "{\"content\":\"plain detail message\"}");
        DispatchRuntimeEventDO plainFailure = event(6, "step.failed", "2026-07-30T10:00:05Z", "{}");
        plainFailure.setError("plain stored error");
        when(eventDao.listTracePage(1L, 63L, null, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES)).thenReturn(List.of(
                storedJsonMessage, detailJsonContent, structuredFailure,
                plainMessage, plainDetailMessage, plainFailure));

        RuntimeActivityTimelineVO timeline = new RuntimeTraceService(dispatchDao, eventDao, fallback(), new ManagedCompatibilityGate(true, () -> true, java.util.Set.of("v1"))).getActivities(1L, 63L);

        assertEquals(List.of("plain stored message", "plain detail message", "plain stored error"),
                timeline.getActivities().stream().map(RuntimeActivityTimelineVO.Activity::getContent).toList());
        assertTrue(timeline.getActivities().stream().noneMatch(activity -> activity.getContent().contains("leak")));
    }

    @Test
    void reloadsCompleteActivitiesWhenAnUpsertUpdatesTheSamePersistedEvent() {
        DispatchDao dispatchDao = mock(DispatchDao.class);
        DispatchRuntimeEventDao eventDao = mock(DispatchRuntimeEventDao.class);
        when(dispatchDao.findById(64L)).thenReturn(dispatch(64L, 1L));
        DispatchRuntimeEventDO beforeUpdate = event(1, "agent.message", "2026-07-30T10:00:00Z",
                "{\"content\":\"first detail\"}");
        beforeUpdate.setId(99L);
        beforeUpdate.setEventId("64:1");
        beforeUpdate.setMessage("first message");
        DispatchRuntimeEventDO afterUpdate = event(1, "agent.message", "2026-07-30T10:00:00Z",
                "{\"content\":\"updated detail\"}");
        afterUpdate.setId(99L);
        afterUpdate.setEventId("64:1");
        afterUpdate.setMessage("updated message");
        afterUpdate.setError("updated error");
        when(eventDao.listTracePage(1L, 64L, null, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES)).thenReturn(
                List.of(beforeUpdate), List.of(afterUpdate));

        RuntimeTraceService service = new RuntimeTraceService(dispatchDao, eventDao, fallback(), new ManagedCompatibilityGate(true, () -> true, java.util.Set.of("v1")));
        RuntimeActivityTimelineVO firstSnapshot = service.getActivities(1L, 64L);
        RuntimeActivityTimelineVO secondSnapshot = service.getActivities(1L, 64L);

        assertEquals("first detail", firstSnapshot.getActivities().get(0).getContent());
        assertEquals("updated error", secondSnapshot.getActivities().get(0).getContent());
        assertEquals("ERROR", secondSnapshot.getActivities().get(0).getLevel());
        org.mockito.Mockito.verify(eventDao, org.mockito.Mockito.times(2))
                .listTracePage(1L, 64L, null, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES);
    }

    @Test
    void doesNotMergeMessagesAcrossTextlessDifferentStream() {
        DispatchDao dispatchDao = mock(DispatchDao.class);
        DispatchRuntimeEventDao eventDao = mock(DispatchRuntimeEventDao.class);
        when(dispatchDao.findById(54L)).thenReturn(dispatch(54L, 1L));
        when(eventDao.listTracePage(1L, 54L, null, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES)).thenReturn(List.of(
                event(1, "agent.message", "2026-07-30T10:00:00Z",
                        "{\"sessionId\":\"s1\",\"turnId\":\"t1\",\"spanId\":\"llm\",\"content\":\"first\"}"),
                event(2, "agent.message", "2026-07-30T10:00:01Z",
                        "{\"sessionId\":\"s2\",\"turnId\":\"t2\",\"spanId\":\"llm\"}"),
                event(3, "agent.message", "2026-07-30T10:00:02Z",
                        "{\"sessionId\":\"s1\",\"turnId\":\"t1\",\"spanId\":\"llm\",\"content\":\"second\"}")));

        RuntimeActivityTimelineVO timeline = new RuntimeTraceService(dispatchDao, eventDao, fallback(), new ManagedCompatibilityGate(true, () -> true, java.util.Set.of("v1"))).getActivities(1L, 54L);

        assertEquals(2, timeline.getActivities().size());
        assertEquals("first", timeline.getActivities().get(0).getContent());
        assertEquals("second", timeline.getActivities().get(1).getContent());
    }

    @Test
    void usesStoredMessageWhenMalformedDetailJsonCannotProvideContent() {
        DispatchDao dispatchDao = mock(DispatchDao.class);
        DispatchRuntimeEventDao eventDao = mock(DispatchRuntimeEventDao.class);
        when(dispatchDao.findById(55L)).thenReturn(dispatch(55L, 1L));
        DispatchRuntimeEventDO message = event(1, "agent.message", "2026-07-30T10:00:00Z", "{not valid json");
        message.setMessage("stored readable message");
        when(eventDao.listTracePage(1L, 55L, null, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES)).thenReturn(List.of(message));

        RuntimeActivityTimelineVO timeline = new RuntimeTraceService(dispatchDao, eventDao, fallback(), new ManagedCompatibilityGate(true, () -> true, java.util.Set.of("v1"))).getActivities(1L, 55L);

        assertEquals("stored readable message", timeline.getActivities().get(0).getContent());
    }

    @Test
    void retainsExistingTraceEventTimeWhenOnlyCreationTimeExists() {
        DispatchDao dispatchDao = mock(DispatchDao.class);
        DispatchRuntimeEventDao eventDao = mock(DispatchRuntimeEventDao.class);
        when(dispatchDao.findById(56L)).thenReturn(dispatch(56L, 1L));
        DispatchRuntimeEventDO source = event(1, "session.started", "2026-07-30T10:00:00Z", "{\"sessionId\":\"s1\"}");
        source.setEventTime(null);
        source.setGmtCreate(Date.from(Instant.parse("2026-07-30T10:00:00Z")));
        when(eventDao.listTracePage(1L, 56L, null, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES)).thenReturn(List.of(source));

        RuntimeTraceVO trace = new RuntimeTraceService(dispatchDao, eventDao, fallback(), new ManagedCompatibilityGate(true, () -> true, java.util.Set.of("v1"))).get(1L, 56L);

        assertNull(trace.getEvents().get(0).getEventTime());
    }

    @Test
    void rejectsTimelineRequestsForAnotherTenant() {
        DispatchDao dispatchDao = mock(DispatchDao.class);
        DispatchRuntimeEventDao eventDao = mock(DispatchRuntimeEventDao.class);
        when(dispatchDao.findById(57L)).thenReturn(dispatch(57L, 2L));

        assertThrows(RuntimeException.class,
                () -> new RuntimeTraceService(dispatchDao, eventDao, fallback(), new ManagedCompatibilityGate(true, () -> true, java.util.Set.of("v1"))).getActivities(1L, 57L));
    }

    @Test
    void projectsStoredErrorsFromAgentMessageEvents() {
        DispatchDao dispatchDao = mock(DispatchDao.class);
        DispatchRuntimeEventDao eventDao = mock(DispatchRuntimeEventDao.class);
        when(dispatchDao.findById(58L)).thenReturn(dispatch(58L, 1L));
        DispatchRuntimeEventDO source = event(1, "agent.message", "2026-07-30T10:00:00Z",
                "{\"sessionId\":\"s1\",\"turnId\":\"t1\",\"spanId\":\"llm\"}");
        source.setError("stored provider error");
        when(eventDao.listTracePage(1L, 58L, null, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES)).thenReturn(List.of(source));

        RuntimeActivityTimelineVO timeline = new RuntimeTraceService(dispatchDao, eventDao, fallback(), new ManagedCompatibilityGate(true, () -> true, java.util.Set.of("v1"))).getActivities(1L, 58L);

        assertEquals(1, timeline.getActivities().size());
        assertEquals("ERROR", timeline.getActivities().get(0).getLevel());
        assertEquals("stored provider error", timeline.getActivities().get(0).getContent());
    }

    @Test
    void keepsMessagesWithAnyMissingStreamIdentifierSeparate() {
        DispatchDao dispatchDao = mock(DispatchDao.class);
        DispatchRuntimeEventDao eventDao = mock(DispatchRuntimeEventDao.class);
        when(dispatchDao.findById(59L)).thenReturn(dispatch(59L, 1L));
        when(eventDao.listTracePage(1L, 59L, null, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES)).thenReturn(List.of(
                event(1, "agent.message", "2026-07-30T10:00:00Z",
                        "{\"turnId\":\"t1\",\"spanId\":\"llm\",\"content\":\"missing-session-first\"}"),
                event(2, "agent.message", "2026-07-30T10:00:01Z",
                        "{\"turnId\":\"t1\",\"spanId\":\"llm\",\"content\":\"missing-session-second\"}"),
                event(3, "agent.message", "2026-07-30T10:00:02Z",
                        "{\"sessionId\":\"s2\",\"spanId\":\"llm\",\"content\":\"missing-turn-first\"}"),
                event(4, "agent.message", "2026-07-30T10:00:03Z",
                        "{\"sessionId\":\"s2\",\"spanId\":\"llm\",\"content\":\"missing-turn-second\"}"),
                event(5, "agent.message", "2026-07-30T10:00:04Z",
                        "{\"sessionId\":\"s3\",\"turnId\":\"t3\",\"content\":\"missing-span-first\"}"),
                event(6, "agent.message", "2026-07-30T10:00:05Z",
                        "{\"sessionId\":\"s3\",\"turnId\":\"t3\",\"content\":\"missing-span-second\"}")));

        RuntimeActivityTimelineVO timeline = new RuntimeTraceService(dispatchDao, eventDao, fallback(), new ManagedCompatibilityGate(true, () -> true, java.util.Set.of("v1"))).getActivities(1L, 59L);

        assertEquals(6, timeline.getActivities().size());
        assertEquals("missing-session-first", timeline.getActivities().get(0).getContent());
        assertEquals("missing-session-second", timeline.getActivities().get(1).getContent());
        assertEquals("missing-turn-first", timeline.getActivities().get(2).getContent());
        assertEquals("missing-turn-second", timeline.getActivities().get(3).getContent());
        assertEquals("missing-span-first", timeline.getActivities().get(4).getContent());
        assertEquals("missing-span-second", timeline.getActivities().get(5).getContent());
    }

    @Test
    void keepsCompletePendingMessageWhenAnEmptyMessageSharesItsStream() {
        DispatchDao dispatchDao = mock(DispatchDao.class);
        DispatchRuntimeEventDao eventDao = mock(DispatchRuntimeEventDao.class);
        when(dispatchDao.findById(60L)).thenReturn(dispatch(60L, 1L));
        when(eventDao.listTracePage(1L, 60L, null, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES)).thenReturn(List.of(
                event(1, "agent.message", "2026-07-30T10:00:00Z",
                        "{\"sessionId\":\"s1\",\"turnId\":\"t1\",\"spanId\":\"llm\",\"content\":\"first\"}"),
                event(2, "agent.message", "2026-07-30T10:00:01Z",
                        "{\"sessionId\":\"s1\",\"turnId\":\"t1\",\"spanId\":\"llm\"}"),
                event(3, "agent.message", "2026-07-30T10:00:02Z",
                        "{\"sessionId\":\"s1\",\"turnId\":\"t1\",\"spanId\":\"llm\",\"content\":\"second\"}")));

        RuntimeActivityTimelineVO timeline = new RuntimeTraceService(dispatchDao, eventDao, fallback(), new ManagedCompatibilityGate(true, () -> true, java.util.Set.of("v1"))).getActivities(1L, 60L);

        assertEquals(1, timeline.getActivities().size());
        assertEquals("firstsecond", timeline.getActivities().get(0).getContent());
    }

    @Test
    void clearsPendingMessageWhenAnEmptyMessageHasAnIncompleteStream() {
        DispatchDao dispatchDao = mock(DispatchDao.class);
        DispatchRuntimeEventDao eventDao = mock(DispatchRuntimeEventDao.class);
        when(dispatchDao.findById(61L)).thenReturn(dispatch(61L, 1L));
        when(eventDao.listTracePage(1L, 61L, null, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES)).thenReturn(List.of(
                event(1, "agent.message", "2026-07-30T10:00:00Z",
                        "{\"sessionId\":\"s1\",\"turnId\":\"t1\",\"spanId\":\"llm\",\"content\":\"first\"}"),
                event(2, "agent.message", "2026-07-30T10:00:01Z",
                        "{\"sessionId\":\"s1\",\"turnId\":\"t1\"}"),
                event(3, "agent.message", "2026-07-30T10:00:02Z",
                        "{\"sessionId\":\"s1\",\"turnId\":\"t1\",\"spanId\":\"llm\",\"content\":\"second\"}")));

        RuntimeActivityTimelineVO timeline = new RuntimeTraceService(dispatchDao, eventDao, fallback(), new ManagedCompatibilityGate(true, () -> true, java.util.Set.of("v1"))).getActivities(1L, 61L);

        assertEquals(2, timeline.getActivities().size());
        assertEquals("first", timeline.getActivities().get(0).getContent());
        assertEquals("second", timeline.getActivities().get(1).getContent());
    }

    @Test
    void resolvesFailureContentInStrictPriorityOrderAndSkipsTextlessFailures() {
        DispatchDao dispatchDao = mock(DispatchDao.class);
        DispatchRuntimeEventDao eventDao = mock(DispatchRuntimeEventDao.class);
        when(dispatchDao.findById(62L)).thenReturn(dispatch(62L, 1L));
        DispatchRuntimeEventDO storedError = event(1, "step.failed", "2026-07-30T10:00:00Z",
                "{\"reason\":\"detail reason\",\"error\":\"detail error\",\"message\":\"detail message\"}");
        storedError.setError("stored error");
        storedError.setMessage("stored message");
        DispatchRuntimeEventDO detailReason = event(2, "step.failed", "2026-07-30T10:00:01Z",
                "{\"reason\":\"detail reason\",\"error\":\"detail error\",\"message\":\"detail message\"}");
        detailReason.setMessage("stored message");
        DispatchRuntimeEventDO detailError = event(3, "step.failed", "2026-07-30T10:00:02Z",
                "{\"error\":\"detail error\",\"message\":\"detail message\"}");
        detailError.setMessage("stored message");
        DispatchRuntimeEventDO storedMessage = event(4, "step.failed", "2026-07-30T10:00:03Z",
                "{\"message\":\"detail message\"}");
        storedMessage.setMessage("stored message");
        DispatchRuntimeEventDO detailMessage = event(5, "step.failed", "2026-07-30T10:00:04Z",
                "{\"message\":\"detail message\"}");
        DispatchRuntimeEventDO textlessFailure = event(6, "step.failed", "2026-07-30T10:00:05Z", "{}");
        when(eventDao.listTracePage(1L, 62L, null, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES)).thenReturn(List.of(
                storedError, detailReason, detailError, storedMessage, detailMessage, textlessFailure));

        RuntimeActivityTimelineVO timeline = new RuntimeTraceService(dispatchDao, eventDao, fallback(), new ManagedCompatibilityGate(true, () -> true, java.util.Set.of("v1"))).getActivities(1L, 62L);

        assertEquals(5, timeline.getActivities().size());
        assertEquals("stored error", timeline.getActivities().get(0).getContent());
        assertEquals("detail reason", timeline.getActivities().get(1).getContent());
        assertEquals("detail error", timeline.getActivities().get(2).getContent());
        assertEquals("stored message", timeline.getActivities().get(3).getContent());
        assertEquals("detail message", timeline.getActivities().get(4).getContent());
        assertTrue(timeline.getActivities().stream().noneMatch(activity -> "45:6".equals(activity.getEventId())));
    }

    @Test
    void emitsRuntimeWarningEventsAsWarnActivities() {
        DispatchDao dispatchDao = mock(DispatchDao.class);
        DispatchRuntimeEventDao eventDao = mock(DispatchRuntimeEventDao.class);
        when(dispatchDao.findById(63L)).thenReturn(dispatch(63L, 1L));
        DispatchRuntimeEventDO warning = event(1, "runtime.warning", "2026-12-10T06:00:00Z",
                "{\"code\":\"UNSUPPORTED_TOOL_HOOKS\",\"level\":\"WARN\",\"provider\":\"qca\",\"message\":\"Provider qca does not support packaged tool hooks (jarvis-before-tool-safety (beforeTool)); skipped for this execution.\"}");
        when(eventDao.listTracePage(1L, 63L, null, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES))
                .thenReturn(List.of(warning));

        RuntimeActivityTimelineVO timeline = new RuntimeTraceService(dispatchDao, eventDao, fallback(),
                new ManagedCompatibilityGate(true, () -> true, java.util.Set.of("v1"))).getActivities(1L, 63L);

        assertEquals(1, timeline.getActivities().size());
        assertEquals("WARN", timeline.getActivities().get(0).getLevel());
        assertEquals("runtime.warning", timeline.getActivities().get(0).getEventType());
        assertEquals("Provider qca does not support packaged tool hooks (jarvis-before-tool-safety (beforeTool)); skipped for this execution.",
                timeline.getActivities().get(0).getContent());
    }

    private static final String FENCE = "a".repeat(64);
    private static final String NATIVE_START = "2026-11-16T10:00:02.123456789Z";
    private static final String NATIVE_END = "2026-11-16T10:00:03.423456789Z";

    @Test
    void qcaPairsNativeRequestsByScopeEvenWhenTheEndArrivesFirst() {
        RuntimeTraceVO trace = traceOf(
                qcaEnvelope(1, "turn.started", "t1", ""),
                qcaEnvelope(2, "llm.started", "t1", ",\"model\":\"selector-not-model\""),
                // The provider clock can be offset from the host's turn clock.
                nativeModel(3, "t1", "end-1", "r1", "thread", FENCE, "2026-11-16T09:58:03.423456789Z", false, "", fullUsage("0.75")),
                nativeModel(4, "t1", "r2", "r2", "thread", FENCE, NATIVE_START, null, "", null),
                nativeModel(5, "t1", "r1", "r1", "thread", FENCE, "2026-11-16T09:58:02.123456789Z", null, "", null),
                nativeModel(6, "t1", "end-2", "r2", "thread", FENCE, NATIVE_END, true, "reported-model", "{\"credits\":0}"),
                qcaEnvelope(7, "llm.completed", "t1", ",\"model\":\"selector-not-model\",\"durationMs\":7000"),
                qcaEnvelope(8, "turn.completed", "t1", ",\"durationMs\":7000"));
        RuntimeTraceVO.Turn turn = trace.getSessions().getFirst().getTurns().getFirst();
        assertEquals(List.of("PROVIDER"), turn.getSpans().stream().map(RuntimeTraceVO.Span::getKind).toList());
        RuntimeTraceVO.Observation root = turn.getObservations().getFirst();
        assertEquals("PROVIDER", root.getType());
        assertNull(root.getModel());
        assertEquals(2, root.getChildren().size());
        RuntimeTraceVO.Observation first = root.getChildren().stream().filter(r -> r.getUsage().getCredits() == 0.75).findFirst().orElseThrow();
        assertEquals("MODEL_REQUEST", first.getType());
        assertEquals(root.getObservationId(), first.getParentObservationId());
        assertEquals("2026-11-16T09:58:02.123456789Z", first.getStartedAt());
        assertEquals("2026-11-16T09:58:03.423456789Z", first.getEndedAt());
        assertEquals(1300L, first.getDurationMs());
        assertEquals("COMPLETED", first.getStatus());
        assertFalse(first.isOrphan());
        assertFalse(qcaOf(first).getBooleanValue("partial"));
        assertTrue(first.getModel() == null || first.getModel().isEmpty());
        assertEquals(5L, first.getUsage().getTotalTokens());
        assertEquals(1L, first.getUsage().getCacheReadTokens());
        RuntimeTraceVO.Observation second = root.getChildren().stream().filter(r -> r != first).findFirst().orElseThrow();
        assertEquals("FAILED", second.getStatus());
        assertEquals("reported-model", second.getModel());
        assertTrue(second.getUsage().isAvailable());
        assertEquals(0.0, second.getUsage().getCredits());
        assertEquals(0L, second.getUsage().getTotalTokens());
        assertEquals(0.75, turn.getUsage().getCredits());
        assertEquals(0.75, trace.getTokenUsage().getCredits());
    }

    @Test
    void qcaTurnTotalsReplaceInterimUsageAndSessionSnapshotStaysSeparate() {
        RuntimeTraceVO trace = traceOf(
                qcaEnvelope(1, "turn.started", "t1", ""),
                qcaTotal(2, "t1", "2.25"),
                nativeModel(3, "t1", "end-a", "same-ref", "thread", FENCE, NATIVE_END, false, "", fullUsage("0.75")),
                nativeModel(4, "t1", "same-ref", "same-ref", "thread", FENCE, NATIVE_START, null, "", null),
                qcaSnapshot(5, "t1", "snapshot-new", NATIVE_END, "20.5"),
                qcaEnvelope(6, "turn.started", "t2", ""),
                qcaSnapshot(7, "t2", "snapshot-old", NATIVE_START, "10"),
                nativeModel(8, "t2", "same-ref", "same-ref", "thread", FENCE, NATIVE_START, null, "", null),
                nativeModel(9, "t2", "end-b", "same-ref", "thread", FENCE, NATIVE_END, false, "", fullUsage("0.5")));
        RuntimeTraceVO.Session session = trace.getSessions().getFirst();
        RuntimeTraceVO.Turn first = session.getTurns().getFirst();
        RuntimeTraceVO.Turn second = session.getTurns().get(1);
        RuntimeTraceVO.Observation firstRoot = first.getObservations().getFirst();
        assertEquals(0.75, firstRoot.getChildren().getFirst().getUsage().getCredits());
        assertEquals(2.25, firstRoot.getUsage().getCredits());
        assertEquals(2.25, first.getTokenUsage().getCredits());
        assertEquals(0.5, second.getUsage().getCredits());
        assertFalse(firstRoot.getChildren().getFirst().getObservationId().equals(
                second.getObservations().getFirst().getChildren().getFirst().getObservationId()));
        assertEquals(2.75, session.getTokenUsage().getCredits());
        assertEquals(2.75, trace.getTokenUsage().getCredits());
        assertEquals(10L, trace.getTokenUsage().getTotalTokens());
        var snapshot = qcaOf(session).getJSONObject("cumulativeSessionSnapshot");
        assertEquals("snapshot-new", snapshot.getString("eventId"));
        assertEquals(20.5, snapshot.getDouble("totalCredits"));
        assertEquals(1.0, snapshot.getDouble("sandboxRuntimeCredits"));
    }

    @Test
    void qcaLeavesUnmatchedAndConflictingRequestsPartialWithoutUsingEnvelopeTime() {
        RuntimeTraceVO trace = traceOf(
                qcaEnvelope(1, "turn.started", "t1", ""),
                nativeModel(2, "t1", "r1", "r1", "left", FENCE, NATIVE_START, null, "", null),
                nativeModel(3, "t1", "end-thread", "r1", "right", FENCE, NATIVE_END, false, "", fullUsage("1")),
                nativeModel(4, "t1", "end-fence", "r1", "left", "b".repeat(64), NATIVE_END, false, "", fullUsage("1")),
                nativeModel(5, "t1", "end-ref", "", "left", FENCE, null, null, "", fullUsage("0")),
                nativeModel(6, "t1", "r2", "r2", "left", FENCE, NATIVE_START, null, "", null),
                nativeModel(7, "t1", "end-2", "r2", "left", FENCE, NATIVE_END, false, "", fullUsage("2")),
                nativeModel(8, "t1", "end-2", "r2", "left", FENCE, NATIVE_END, false, "", fullUsage("2")),
                nativeModel(9, "t1", "end-retry", "r2", "left", FENCE, NATIVE_START, true, "", fullUsage("9")),
                nativeModel(10, "t1", "r3", "r3", "left", FENCE, NATIVE_END, null, "", null),
                nativeModel(11, "t1", "end-negative", "r3", "left", FENCE, NATIVE_START, false, "", fullUsage("0")),
                nativeModel(12, "t1", "r4", "r4", "left", FENCE, null, null, "", null),
                nativeModel(13, "t1", "end-missing-time", "r4", "left", FENCE, NATIVE_END, false, "", fullUsage("0")));
        RuntimeTraceVO.Turn turn = trace.getSessions().getFirst().getTurns().getFirst();
        List<RuntimeTraceVO.Observation> requests = turn.getObservations().getFirst().getChildren();
        assertEquals(7, requests.size());
        assertTrue(requests.stream().allMatch(r -> qcaOf(r).getBooleanValue("partial")));
        assertEquals(3, requests.stream().filter(RuntimeTraceVO.Observation::isOrphan).count());
        assertEquals(2, requests.stream().filter(r -> qcaOf(r).getBooleanValue("conflictingThread")).count());
        RuntimeTraceVO.Observation noRef = requestEnding(requests, "end-ref");
        assertNull(noRef.getStartedAt());
        assertNull(noRef.getEndedAt());
        assertNull(noRef.getDurationMs());
        assertEquals("UNKNOWN", noRef.getStatus());
        RuntimeTraceVO.Observation conflict = requestEnding(requests, "end-2");
        assertTrue(qcaOf(conflict).getBooleanValue("conflictingEnd"));
        assertTrue(qcaOf(conflict).getBooleanValue("conflictingTime"));
        assertTrue(qcaOf(requestEnding(requests, "end-negative")).getBooleanValue("negativeNativeDuration"));
        assertNull(requestEnding(requests, "end-negative").getDurationMs());
        assertFalse(requestEnding(requests, "end-missing-time").isOrphan());
        assertNull(requestEnding(requests, "end-missing-time").getStartedAt());
        assertEquals(4.0, turn.getUsage().getCredits());
    }

    @Test
    void qcaCountsIndependentlyPairedRequestsWhenNativeIdsRepeatAcrossThreadsAndFences() {
        String otherFence = "b".repeat(64);
        RuntimeTraceVO trace = traceOf(
                qcaEnvelope(1, "turn.started", "t1", ""),
                nativeModel(2, "t1", "ref", "ref", "left", FENCE, NATIVE_START, null, "", null),
                nativeModel(3, "t1", "end", "ref", "left", FENCE, NATIVE_END, false, "", fullUsage("1")),
                nativeModel(4, "t1", "ref", "ref", "right", FENCE, NATIVE_START, null, "", null),
                nativeModel(5, "t1", "end", "ref", "right", FENCE, NATIVE_END, false, "", fullUsage("1")),
                nativeModel(6, "t1", "ref", "ref", "left", otherFence, NATIVE_START, null, "", null),
                nativeModel(7, "t1", "end", "ref", "left", otherFence, NATIVE_END, false, "", fullUsage("1")));
        RuntimeTraceVO.Turn turn = trace.getSessions().getFirst().getTurns().getFirst();
        var requests = turn.getObservations().getFirst().getChildren();
        assertEquals(3, requests.stream().map(RuntimeTraceVO.Observation::getObservationId).distinct().count());
        assertFalse(requests.stream().anyMatch(r -> r.isOrphan() || qcaOf(r).getBooleanValue("partial")));
        assertEquals(3.0, turn.getUsage().getCredits());
    }

    @Test
    void qcaRejectsInvalidMetadataAndLeavesCanonicalToolFallbackIntact() {
        RuntimeTraceVO trace = traceOf(
                qcaEnvelope(1, "turn.started", "t1", ""),
                withDetail(nativeModel(2, "t1", "end-wrong-turn", "r1", "thread", FENCE, NATIVE_END, false, "", fullUsage("1")),
                        "\"awTurnId\":\"t1\"", "\"awTurnId\":\"t2\""),
                withDetail(nativeModel(3, "t1", "end-wrong-session", "r1", "thread", FENCE, NATIVE_END, false, "", fullUsage("1")),
                        "\"originalSessionId\":\"s-qca\"", "\"originalSessionId\":\"other\""),
                nativeModel(4, "t1", "end-invalid-fence", "r1", "thread", "z".repeat(64), NATIVE_END, false, "", fullUsage("1")),
                nativeModel(5, "t1", "end-negative-credit", "r1", "thread", FENCE, NATIVE_END, false, "", fullUsage("-1")),
                nativeModel(6, "t1", "end-infinite", "r1", "thread", FENCE, NATIVE_END, false, "", fullUsage("1e400")),
                nativeModel(7, "t1", "end-nan", "r1", "thread", FENCE, NATIVE_END, false, "", fullUsage("\"NaN\"")),
                nativeModel(8, "t1", "end-extra", "r1", "thread", FENCE, NATIVE_END, false, "", "{\"credits\":1,\"secret\":\"private-value\"}"),
                withDetail(nativeModel(9, "t1", "end-wrong-version", "r1", "thread", FENCE, NATIVE_END, false, "", fullUsage("1")),
                        "qca-observation/v1", "qca-observation/v2"),
                qcaEnvelope(10, "llm.completed", "t1", ""),
                qcaEvent(11, "mcp.call", "t1", "call-1", "t1", ",\"tool\":\"mcp__code_search\",\"input\":{\"query\":\"safe\"}"),
                qcaEvent(12, "mcp.result", "t1", "call-1", "t1", ",\"tool\":\"mcp__code_search\",\"output\":\"safe result\",\"status\":\"succeeded\""),
                withDetail(nativeModel(13, "t1", "wrong-parent", "r1", "thread", FENCE, NATIVE_END, false, "", fullUsage("1")),
                        "\"parentSpanId\":\"t1\"", "\"parentSpanId\":\"t2\""),
                nativeModel(14, "t1", "invalid-time", "r1", "thread", FENCE, "not-a-native-time", false, "", fullUsage("1")));
        RuntimeTraceVO.Turn turn = trace.getSessions().getFirst().getTurns().getFirst();
        assertTrue(turn.getObservations().stream().allMatch(root -> root.getChildren().isEmpty()));
        assertFalse(turn.getTokenUsage().isAvailable());
        assertFalse(com.aliyun.autowonder.json.JSON.toJSONString(trace).contains("private-value"));
        RuntimeTraceVO.Span mcp = turn.getSpans().stream().filter(s -> "MCP".equals(s.getKind())).findFirst().orElseThrow();
        assertEquals(java.util.Map.of("query", "safe"), mcp.getInput());
        assertEquals("safe result", mcp.getOutput());
    }

    @Test
    void qcaCustomToolPairsReceiptBackedResultByCanonicalCallId() {
        DispatchRuntimeEventDO end = customTool(2, false, "call-success", "receipt-success", FENCE, false, "");
        RuntimeTraceVO trace = traceOf(qcaEnvelope(1, "turn.started", "t1", ""),
                withDetail(end, ",\"callId\":\"call-success\"", ""),
                customTool(3, true, "call-success", "call-success", FENCE, null, "autowonder_step_event"),
                customTool(4, false, "call-success", "receipt-success", FENCE, false, ""),
                customTool(5, false, "call-success", "receipt-success", FENCE, false, ""),
                qcaTotal(6, "t1", "2.25"), qcaEnvelope(7, "turn.completed", "t1", ""));
        RuntimeTraceVO.Turn turn = trace.getSessions().getFirst().getTurns().getFirst();
        var tools = customTools(turn);
        assertEquals(1, tools.size());
        RuntimeTraceVO.Observation tool = tools.getFirst();
        assertEquals("t1:qca:d91d0d13c52ad00bd449c8bf2c989d36342dc14e688c71f88a68ddd04482a9b7", tool.getObservationId());
        assertEquals("t1:provider", tool.getParentObservationId());
        assertEquals("autowonder_step_event", tool.getName());
        assertEquals("COMPLETED", tool.getStatus());
        assertFalse(qcaOf(tool).containsKey("outcomeSource"));
        assertFalse(tool.isOrphan());
        assertFalse(tool.getQca().isPartial());
        assertEquals("call-success", tool.getQca().getCallId());
        assertEquals("call-success", tool.getQca().getStartProviderEventId());
        assertEquals("receipt-success", tool.getQca().getEndProviderEventId());
        assertNull(tool.getQca().getSessionThreadId());
        assertNull(tool.getQca().getModelRequestStartId());
        assertEquals(NATIVE_START, tool.getStartedAt());
        assertEquals(NATIVE_END, tool.getEndedAt());
        assertEquals(1300L, tool.getDurationMs());
        assertEquals("2026-11-16T10:00:08Z", tool.getQca().getEndObservedAt());
        assertFalse(tool.getUsage().isAvailable());
        assertEquals(5, trace.getTokenUsage().getTotalTokens());
        assertEquals(2.25, trace.getTokenUsage().getCredits());
        assertTrue(turn.getSpans().isEmpty());
    }

    @Test
    void qcaCustomToolProjectsReceiptConfirmedOutcomeWithoutANativeFlag() {
        var end = withOutcomeSource(customTool(1, false, "call", "ack", FENCE, null, ""), "\"receipt_confirmed\"");
        var trace = traceOf(end, customTool(2, true, "call", "call", FENCE, null, "autowonder_step_event"),
                withOutcomeSource(customTool(3, false, "call", "ack", FENCE, null, ""), "\"receipt_confirmed\""));

        var turn = trace.getSessions().getFirst().getTurns().getFirst();
        var tools = customTools(turn);
        assertEquals(1, tools.size());
        var tool = tools.getFirst();
        assertEquals("COMPLETED", tool.getStatus());
        assertFalse(tool.getQca().isPartial());
        assertEquals("call", tool.getQca().getCallId());
        assertEquals("ack", tool.getQca().getEndProviderEventId());
        assertEquals(1300L, tool.getDurationMs());
        assertEquals("receipt_confirmed", qcaOf(tool).getString("outcomeSource"));
        assertFalse(qcaOf(tool).containsKey("isError"));
        assertFalse(tool.getUsage().isAvailable());
        assertTrue(turn.getSpans().isEmpty());

        DispatchDao dispatchDao = mock(DispatchDao.class);
        DispatchRuntimeEventDao eventDao = mock(DispatchRuntimeEventDao.class);
        when(dispatchDao.findById(44L)).thenReturn(dispatch(44L, 1L));
        when(eventDao.listTracePage(1L, 44L, null, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES)).thenReturn(List.of(end));
        var window = new RuntimeTraceService(dispatchDao, eventDao, fallback(), new ManagedCompatibilityGate(true, () -> true, java.util.Set.of("v1"))).getLogWindow(1L, 44L, null, null);
        for (var events : List.of(trace.getEvents(), window.getEvents())) {
            assertTrue(events.stream().noneMatch(event -> event.getDetail().containsKey("qca")
                    || event.getDetail().containsKey("outcomeSource") || event.getDetail().containsKey("isError")));
        }
    }

    @Test
    void qcaRejectsOutcomeSourceOnStartsAndOtherPackets() {
        String marker = "\"receipt_confirmed\"";
        var trace = traceOf(qcaEnvelope(1, "turn.started", "t1", ""),
                withOutcomeSource(customTool(2, true, "call", "call", FENCE, null, ""), marker),
                withOutcomeSource(nativeModel(3, "t1", "request", "request", "thread", FENCE, NATIVE_START,
                        null, "", null), marker),
                withOutcomeSource(nativeModel(4, "t1", "model-end", "request", "thread", FENCE, NATIVE_END,
                        null, "", fullUsage("1")), marker),
                withOutcomeSource(qcaTotal(5, "t1", "2"), marker),
                withOutcomeSource(qcaSnapshot(6, "t1", "snapshot", NATIVE_END, "10"), marker),
                qcaEvent(7, "mcp.result", "t1", "ordinary-tool", "t1",
                        ",\"status\":\"succeeded\",\"qca\":{\"outcomeSource\":" + marker + "}"));

        var session = trace.getSessions().getFirst();
        var turn = session.getTurns().getFirst();
        assertTrue(turn.getObservations().getFirst().getChildren().isEmpty());
        assertTrue(turn.getSpans().isEmpty());
        assertFalse(turn.getUsage().isAvailable());
        assertNull(session.getQca());
    }

    @Test
    void qcaRejectsInvalidOutcomeSourcesAndAnyNonNullNativeFlag() {
        String marker = "\"receipt_confirmed\"";
        var trace = traceOf(customTool(1, true, "call", "call", FENCE, null, ""),
                withOutcomeSource(customTool(2, false, "call", "false-ack", FENCE, false, ""), marker),
                withOutcomeSource(customTool(3, false, "call", "true-ack", FENCE, true, ""), marker),
                withOutcomeSource(customTool(4, false, "call", "wrong-case", FENCE, null, ""), "\"RECEIPT_CONFIRMED\""),
                withOutcomeSource(customTool(5, false, "call", "null-source", FENCE, null, ""), "null"),
                withOutcomeSource(customTool(6, false, "call", "wrong-type", FENCE, null, ""), "true"));
        var tool = customTools(trace.getSessions().getFirst().getTurns().getFirst()).getFirst();
        assertEquals("UNKNOWN", tool.getStatus());
        assertNull(tool.getQca().getEndProviderEventId());
        assertFalse(qcaOf(tool).containsKey("outcomeSource"));
    }

    @Test
    void qcaTreatsDifferentOutcomeEvidenceForTheSameAckAsAConflict() {
        var start = customTool(1, true, "call", "call", FENCE, null, "");
        var explicit = customTool(2, false, "call", "ack", FENCE, false, "");
        var marked = withOutcomeSource(customTool(3, false, "call", "ack", FENCE, null, ""), "\"receipt_confirmed\"");
        for (var order : List.of(List.of(explicit, marked), List.of(marked, explicit))) {
            var trace = traceOf(start, order.getFirst(), order.getLast());
            assertConflictingCustomResult(customTools(trace.getSessions().getFirst().getTurns().getFirst()).getFirst());
        }
    }

    @Test
    void qcaDoesNotProjectReceiptConfirmedOutcomeForIncompleteOrConflictingPairs() {
        String marker = "\"receipt_confirmed\"";
        var trace = traceOf(customTool(1, true, "call", "call", FENCE, null, ""),
                withOutcomeSource(customTool(2, false, "call", "wrong-fence", "b".repeat(64), null, ""), marker),
                withOutcomeSource(withDetail(customTool(3, false, "call", "no-clock", FENCE, null, ""),
                        ",\"nativeProcessedAt\":\"" + NATIVE_END + "\"", ""), marker),
                customTool(4, true, "first", "first", FENCE, null, ""),
                withOutcomeSource(customTool(5, false, "first", "shared-ack", FENCE, null, ""), marker),
                customTool(6, true, "second", "second", FENCE, null, ""),
                withOutcomeSource(customTool(7, false, "second", "shared-ack", FENCE, null, ""), marker));
        var tools = customTools(trace.getSessions().getFirst().getTurns().getFirst());
        assertEquals(4, tools.size());
        var orphan = requestEnding(tools, "wrong-fence");
        assertTrue(orphan.isOrphan());
        assertEquals("UNKNOWN", orphan.getStatus());
        assertFalse(qcaOf(orphan).containsKey("outcomeSource"));
        var noClock = requestEnding(tools, "no-clock");
        assertEquals("UNKNOWN", noClock.getStatus());
        assertEquals(Boolean.TRUE, noClock.getQca().getMissingNativeTime());
        assertFalse(qcaOf(noClock).containsKey("outcomeSource"));
        tools.stream().filter(tool -> "shared-ack".equals(tool.getQca().getEndProviderEventId()))
                .forEach(RuntimeTraceServiceTest::assertConflictingCustomResult);
        assertEquals(2, tools.stream().filter(tool -> "shared-ack".equals(tool.getQca().getEndProviderEventId())).count());
    }

    @Test
    void qcaCustomToolExplicitErrorFailsOnlyTheToolObservation() {
        RuntimeTraceVO trace = traceOf(qcaEnvelope(1, "turn.started", "t1", ""),
                customTool(2, true, "call-rejected", "call-rejected", FENCE, null, "autowonder_handoff"),
                customTool(3, false, "call-rejected", "receipt-rejected", FENCE, true, ""),
                qcaEnvelope(4, "turn.completed", "t1", ""));
        RuntimeTraceVO.Turn turn = trace.getSessions().getFirst().getTurns().getFirst();
        var tools = customTools(turn);
        assertEquals(1, tools.size());
        RuntimeTraceVO.Observation tool = tools.getFirst();
        assertEquals("FAILED", tool.getStatus());
        assertFalse(qcaOf(tool).containsKey("outcomeSource"));
        assertFalse(tool.getQca().isPartial());
        assertEquals("COMPLETED", turn.getStatus());
        assertEquals("COMPLETED", turn.getObservations().getFirst().getStatus());
    }

    @Test
    void qcaCustomToolMissingResultFlagOrStartRemainsUnknown() {
        RuntimeTraceVO trace = traceOf(qcaEnvelope(1, "turn.started", "t1", ""),
                withDetail(customTool(2, true, "no-flag", "no-flag", FENCE, null, ""),
                        ",\"providerType\":\"tool_use\",\"tool\":\"\"", ""),
                customTool(3, false, "no-flag", "receipt-without-flag", FENCE, null, ""),
                customTool(4, true, "no-result", "no-result", FENCE, null, ""),
                customTool(5, false, "no-start", "orphan-receipt", FENCE, true, ""));
        var tools = customTools(trace.getSessions().getFirst().getTurns().getFirst());
        assertEquals(3, tools.size());
        for (var tool : tools) {
            assertEquals("UNKNOWN", tool.getStatus());
            assertFalse(qcaOf(tool).containsKey("outcomeSource"));
            assertTrue(tool.getQca().isPartial());
            assertEquals("TOOL", tool.getName());
        }
        assertTrue(requestEnding(tools, "orphan-receipt").isOrphan());
        assertNull(requestEnding(tools, "orphan-receipt").getDurationMs());
        assertFalse(requestEnding(tools, "receipt-without-flag").isOrphan());
        assertEquals(1300L, requestEnding(tools, "receipt-without-flag").getDurationMs());
    }

    @Test
    void qcaCustomToolRejectsWrongScopeOrRoleAndDoesNotResolveConflictingResults() {
        String otherFence = "b".repeat(64);
        RuntimeTraceVO trace = traceOf(qcaEnvelope(1, "turn.started", "t1", ""),
                customTool(2, true, "call", "call", FENCE, null, "autowonder_step_event"),
                customTool(3, false, "call", "wrong-fence", otherFence, false, ""),
                withDetail(customTool(4, false, "call", "call", FENCE, false, ""),
                        "user.custom_tool_result", "agent.custom_tool_use"),
                withDetail(customTool(5, false, "call", "wrong-call-id", FENCE, false, ""),
                        "\"callId\":\"call\"", "\"callId\":\"different\""),
                withDetail(customTool(6, false, "call", "wrong-thread", FENCE, false, ""),
                        "\"sessionThreadId\":\"\"", "\"sessionThreadId\":\"internal-primary\""),
                withDetail(customTool(7, false, "call", "wrong-parent", FENCE, false, ""),
                        "\"parentSpanId\":\"t1\"", "\"parentSpanId\":\"other-turn\""),
                customTool(8, true, "wrong-start-id", "not-the-call-id", FENCE, null, ""),
                customTool(9, true, "conflict", "conflict", FENCE, null, ""),
                customTool(10, false, "conflict", "first-receipt", FENCE, false, ""),
                customTool(11, false, "conflict", "conflicting-receipt", FENCE, true, ""),
                withDetail(customTool(12, false, "call", "wrong-wire-type", FENCE, false, ""),
                        "\"providerType\":\"qca_custom_tool_result\"", "\"providerType\":\"tool_result\""),
                customTool(13, false, "call", "call", FENCE, false, ""));
        var tools = customTools(trace.getSessions().getFirst().getTurns().getFirst());
        assertEquals(3, tools.size());
        assertTrue(tools.stream().allMatch(t -> "UNKNOWN".equals(t.getStatus()) && t.getQca().isPartial()));
        var orphan = requestEnding(tools, "wrong-fence");
        assertTrue(orphan.isOrphan());
        assertEquals(otherFence, orphan.getQca().getFenceSHA256());
        var original = tools.stream().filter(t -> "call".equals(t.getQca().getStartProviderEventId())).findFirst().orElseThrow();
        assertNull(original.getQca().getEndProviderEventId());
        assertEquals(Boolean.TRUE, requestEnding(tools, "first-receipt").getQca().getConflictingEnd());
    }

    @Test
    void qcaCustomToolResultIdCannotCompleteTwoCallsInTheSameScope() {
        var trace = traceOf(customTool(1, true, "first-call", "first-call", FENCE, null, ""),
                customTool(2, false, "first-call", "shared-receipt", FENCE, false, ""),
                customTool(3, true, "second-call", "second-call", FENCE, null, ""),
                customTool(4, false, "second-call", "shared-receipt", FENCE, true, ""));

        var tools = customTools(trace.getSessions().getFirst().getTurns().getFirst());
        assertEquals(List.of("first-call", "second-call"),
                tools.stream().map(tool -> tool.getQca().getStartProviderEventId()).toList());
        assertEquals(List.of("UNKNOWN", "UNKNOWN"), tools.stream().map(RuntimeTraceVO.Observation::getStatus).toList());
        tools.forEach(RuntimeTraceServiceTest::assertConflictingCustomResult);
    }

    @Test
    void qcaCustomToolResultIdConflictsAcrossTurnsAndFencesRegardlessOfArrivalOrder() {
        String otherFence = "b".repeat(64);
        // The same canonical call ID can identify different requests across turns or fences.
        for (String firstTurn : List.of("t1", "t2")) {
            String lastTurn = "t1".equals(firstTurn) ? "t2" : "t1";
            var firstStart = customTool(1, firstTurn, true, "call", "call", FENCE, null, "");
            var firstEnd = customTool(2, firstTurn, false, "call", "shared-receipt", FENCE, false, "");
            var firstTurnCompleted = qcaEnvelope(3, "turn.completed", firstTurn, "");
            var prefix = traceOf(firstStart, firstEnd, firstTurnCompleted);
            assertEquals("COMPLETED", customTools(prefix.getSessions().getFirst().getTurns().getFirst()).getFirst().getStatus());

            var full = traceOf(firstStart, firstEnd, firstTurnCompleted,
                    customTool(4, true, "call", "call", otherFence, null, ""),
                    customTool(5, false, "call", "shared-receipt", otherFence, false, ""),
                    customTool(6, lastTurn, false, "call", "shared-receipt", FENCE, false, ""),
                    customTool(7, lastTurn, true, "call", "call", FENCE, null, ""),
                    withDetail(customTool(8, true, "other-session-call", "other-session-call", FENCE, null, ""), "s-qca", "s-other"),
                    withDetail(customTool(9, false, "other-session-call", "shared-receipt", FENCE, false, ""), "s-qca", "s-other"));
            var turns = full.getSessions().getFirst().getTurns();
            assertEquals(2, turns.size());
            var tools = turns.stream().flatMap(turn -> customTools(turn).stream()).toList();
            assertEquals(3, tools.size());
            assertEquals(3, tools.stream().map(RuntimeTraceVO.Observation::getObservationId).distinct().count());
            tools.forEach(RuntimeTraceServiceTest::assertConflictingCustomResult);

            var independent = customTools(full.getSessions().getLast().getTurns().getFirst()).getFirst();
            assertEquals("COMPLETED", independent.getStatus());
            assertFalse(independent.getQca().isPartial());
        }
    }

    private static void assertConflictingCustomResult(RuntimeTraceVO.Observation tool) {
        assertFalse(tool.isOrphan());
        assertEquals("UNKNOWN", tool.getStatus());
        assertTrue(tool.getQca().isPartial());
        assertEquals(Boolean.TRUE, tool.getQca().getConflictingEnd());
        assertFalse(qcaOf(tool).containsKey("outcomeSource"));
    }

    @Test
    void qcaMalformedCustomToolMetadataCannotFallBackToGenericSpans() {
        var wrongEnvelope = withDetail(customTool(4, false, "wrong-envelope", "receipt", FENCE, false, ""),
                "\"eventType\":\"agent.tool_result\"", "\"eventType\":\"mcp.result\"");
        wrongEnvelope.setEventType("mcp.result");
        var trace = traceOf(qcaEnvelope(1, "turn.started", "t1", ""),
                withDetail(customTool(2, true, "call", "call", FENCE, null, "autowonder_step_event"),
                        "qca-observation/v1", "qca-observation/v2"),
                qcaEvent(3, "agent.tool_result", "t1", "call", "t1",
                        ",\"providerType\":\"qca_custom_tool_result\",\"qca\":false,\"status\":\"succeeded\""),
                withDetail(wrongEnvelope, ",\"qca\":", ",\"output\":\"private-receipt\",\"qca\":"));
        var turn = trace.getSessions().getFirst().getTurns().getFirst();
        assertTrue(customTools(turn).isEmpty());
        assertEquals(List.of(), turn.getSpans().stream().map(RuntimeTraceVO.Span::getSpanId).toList());
        assertFalse(trace.getEvents().getLast().getDetail().containsKey("output"));
    }

    @Test
    void qcaCustomToolRedactsRawPayloadAndAllowsOnlyKnownNames() {
        String sensitive = ",\"input\":{\"content\":\"secret-input\"},\"output\":\"secret-output\","
                + "\"inputSummary\":\"secret-input-summary\",\"outputSummary\":\"secret-output-summary\",\"error\":\"secret-error\"";
        RuntimeTraceVO trace = traceOf(qcaEnvelope(1, "turn.started", "t1", ""),
                withDetail(customTool(2, true, "redact", "redact", FENCE, null, "autowonder_secret_name"),
                        ",\"qca\":", sensitive + ",\"qca\":"),
                withDetail(customTool(3, false, "redact", "redacted-receipt", FENCE, false, ""),
                        ",\"qca\":", sensitive + ",\"qca\":"),
                withDetail(customTool(4, false, "redact", "invalid-receipt", FENCE, false, ""),
                        "\"qca\":{", "\"qca\":{\"extra\":\"secret-native-field\","));
        var turn = trace.getSessions().getFirst().getTurns().getFirst();
        assertTrue(trace.getEvents().stream().noneMatch(event -> event.getDetail().containsKey("qca")));
        String json = com.aliyun.autowonder.json.JSON.toJSONString(trace);
        assertFalse(json.contains("secret-"));
        assertFalse(json.contains("autowonder_secret_name"));
        assertTrue(turn.getSpans().isEmpty());
        var tool = customTools(turn).getFirst();
        assertEquals("TOOL", tool.getName());
        assertEquals("COMPLETED", tool.getStatus());
        assertNull(tool.getInput());
        assertNull(tool.getOutput());
        assertNull(tool.getError());
    }

    private static List<RuntimeTraceVO.Observation> customTools(RuntimeTraceVO.Turn turn) {
        return turn.getObservations().getFirst().getChildren().stream()
                .filter(observation -> "TOOL".equals(observation.getType())).toList();
    }

    private static DispatchRuntimeEventDO customTool(int seq, boolean start, String callId, String id,
                                                       String fence, Boolean error, String tool) {
        return customTool(seq, "t1", start, callId, id, fence, error, tool);
    }

    private static DispatchRuntimeEventDO customTool(int seq, String turn, boolean start, String callId, String id,
                                                       String fence, Boolean error, String tool) {
        String type = start ? "tool_use" : "qca_custom_tool_result";
        return qcaEvent(seq, start ? "agent.tool_use" : "agent.tool_result", turn, callId, turn, """
                ,"providerEvent":true,"type":"%s","providerType":"%s","tool":"%s","callId":"%s","status":"%s",
                "qca":{"schemaVersion":"qca-observation/v1","nativeType":"%s","spanKind":"CUSTOM_TOOL",
                  "originalProviderEventId":"%s","originalSessionId":"s-qca","awTurnId":"%s","fenceSHA256":"%s",
                  "actualModel":"","nativeProcessedAt":"%s"%s%s}
                """.formatted(type, type, tool, callId, start ? "running" : "succeeded",
                start ? "agent.custom_tool_use" : "user.custom_tool_result", id, turn, fence, start ? NATIVE_START : NATIVE_END,
                start ? "" : ",\"sessionThreadId\":\"\"", error == null ? "" : ",\"isError\":" + error));
    }

    @Test
    void qcaProviderFailureKeepsLegacyStatusWithoutTreatingTheSelectorAsTheModel() {
        RuntimeTraceVO trace = traceOf(
                qcaEnvelope(1, "turn.started", "t1", ""),
                qcaEnvelope(2, "llm.started", "t1", ",\"model\":\"selector\""),
                qcaEnvelope(3, "llm.failed", "t1", ",\"model\":\"selector\",\"errorCategory\":\"interrupted\",\"durationMs\":1000"),
                qcaEnvelope(4, "turn.interrupted", "t1", ",\"durationMs\":1000"));
        RuntimeTraceVO.Turn turn = trace.getSessions().getFirst().getTurns().getFirst();
        RuntimeTraceVO.Span provider = turn.getSpans().getFirst();
        assertEquals("FAILED", provider.getStatus());
        assertEquals("interrupted", provider.getErrorCategory());
        assertNull(provider.getModel());
        assertEquals("INTERRUPTED", turn.getObservations().getFirst().getStatus());
    }

    @Test
    void nonQcaKeepsItsLegacyTraceBytesAndDoesNotUseQcaMetadata() {
        DispatchRuntimeEventDO row = withDetail(nativeModel(1, "t1", "r1", "r1", "thread", FENCE,
                NATIVE_START, null, "", null), "\"provider\":\"qca\"", "\"provider\":\"codex\"");
        RuntimeTraceVO trace = traceOf(row);
        RuntimeTraceVO.Turn turn = trace.getSessions().getFirst().getTurns().getFirst();
        assertTrue(turn.getObservations().isEmpty());
        assertEquals("PROVIDER", turn.getSpans().getFirst().getKind());
        assertEquals(com.aliyun.autowonder.json.JSON.toJSONString(com.aliyun.autowonder.json.JSON.parseObject(row.getDetailJson())),
                com.aliyun.autowonder.json.JSON.toJSONString(trace.getEvents().getFirst().getDetail()));
        assertFalse(com.aliyun.autowonder.json.JSON.toJSONString(trace.getSessions()).contains("\"qca\""));
    }

    @Test
    void qcaUnavailableCreditsNeverUseAttributedProxyRows() {
        List<List<DispatchRuntimeEventDO>> cases = List.of(
                List.of(qcaEnvelope(1, "turn.started", "t1", "")),
                List.of(nativeModel(1, "t1", "request", "request", "thread", FENCE, NATIVE_START, null, "", null)),
                List.of(withDetail(nativeModel(1, "t1", "end", "request", "thread", FENCE, NATIVE_END,
                        false, "", fullUsage("1")), "qca-observation/v1", "qca-observation/v2")),
                List.of(customTool(1, true, "call", "call", FENCE, null, "autowonder_step_event"),
                        customTool(2, false, "call", "receipt", FENCE, false, "")),
                List.of(qcaSnapshot(1, "t1", "snapshot", NATIVE_END, "20.5")),
                List.of(event(1, "session.started", NATIVE_START, "{\"provider\":\"qca\",\"sessionId\":\"s-qca\"}")),
                List.of(event(1, "dispatch.started", NATIVE_START, "{\"provider\":\"qca\"}")));
        for (var rows : cases) {
            var usageDao = mock(com.aliyun.autowonder.aiusage.DispatchAiUsageDao.class);
            when(usageDao.listByDispatchIds(1L, List.of(44L))).thenReturn(List.of(usage("implementation", 100, 20, "99")));

            var trace = traceOf(new RuntimeTraceUsageFallback(usageDao), rows.toArray(DispatchRuntimeEventDO[]::new));

            assertFalse(trace.getTokenUsage().isAvailable());
            assertNull(trace.getTokenUsage().getCredits());
            assertNull(trace.getTokenUsage().getSource());
            for (var session : trace.getSessions()) {
                assertFalse(session.getTokenUsage().isAvailable());
                assertNull(session.getTokenUsage().getCredits());
                for (var turn : session.getTurns()) {
                    assertFalse(turn.getTokenUsage().isAvailable());
                    assertNull(turn.getTokenUsage().getCredits());
                    assertFalse("TOKEN_PROXY".equals(turn.getTokenUsage().getSource()));
                }
            }
            org.mockito.Mockito.verifyNoInteractions(usageDao);
        }
    }

    @Test
    void mixedProviderTraceCannotAttachNativeProxyRowsToQcaRegardlessOfArrivalOrder() {
        var nativeSession = event(1, "session.started", NATIVE_START,
                "{\"provider\":\"qoder\",\"sessionId\":\"s-native\"}");
        var qcaTurn = qcaEnvelope(2, "turn.started", "t1", "");
        for (var rows : List.of(List.of(nativeSession, qcaTurn), List.of(qcaTurn, nativeSession))) {
            var usageDao = mock(com.aliyun.autowonder.aiusage.DispatchAiUsageDao.class);
            when(usageDao.listByDispatchIds(1L, List.of(44L))).thenReturn(List.of(usage("implementation", 100, 20, "99")));

            var trace = traceOf(new RuntimeTraceUsageFallback(usageDao), rows.toArray(DispatchRuntimeEventDO[]::new));

            assertFalse(trace.getTokenUsage().isAvailable());
            assertNull(trace.getTokenUsage().getCredits());
            var qcaSession = trace.getSessions().stream().filter(s -> "s-qca".equals(s.getSessionId())).findFirst().orElseThrow();
            assertFalse(qcaSession.getTurns().getFirst().getTokenUsage().isAvailable());
            org.mockito.Mockito.verifyNoInteractions(usageDao);
        }
    }

    @Test
    void qcaExactCreditsStayDeduplicatedAndSeparateFromProxyRowsAndSessionSnapshot() {
        var usageDao = mock(com.aliyun.autowonder.aiusage.DispatchAiUsageDao.class);
        when(usageDao.listByDispatchIds(1L, List.of(44L))).thenReturn(List.of(usage("implementation", 100, 20, "99")));

        var trace = traceOf(new RuntimeTraceUsageFallback(usageDao),
                qcaEnvelope(1, "turn.started", "t1", ""),
                nativeModel(2, "t1", "request", "request", "thread", FENCE, NATIVE_START, null, "", null),
                nativeModel(3, "t1", "end", "request", "thread", FENCE, NATIVE_END, false, "", fullUsage("0.75")),
                nativeModel(4, "t1", "end", "request", "thread", FENCE, NATIVE_END, false, "", fullUsage("0.75")),
                customTool(5, true, "call", "call", FENCE, null, "autowonder_step_event"),
                customTool(6, false, "call", "receipt", FENCE, false, ""),
                qcaTotal(7, "t1", "2.25"), qcaSnapshot(8, "t1", "snapshot", NATIVE_END, "20.5"));

        var session = trace.getSessions().getFirst();
        var turn = session.getTurns().getFirst();
        var root = turn.getObservations().getFirst();
        assertEquals(2, root.getChildren().size());
        assertEquals(0.75, root.getChildren().stream().filter(o -> "MODEL_REQUEST".equals(o.getType()))
                .findFirst().orElseThrow().getUsage().getCredits());
        assertFalse(customTools(turn).getFirst().getUsage().isAvailable());
        assertEquals(2.25, root.getUsage().getCredits());
        assertEquals(2.25, turn.getTokenUsage().getCredits());
        assertEquals(2.25, session.getTokenUsage().getCredits());
        assertEquals(2.25, trace.getTokenUsage().getCredits());
        assertEquals(5L, trace.getTokenUsage().getTotalTokens());
        assertEquals(20.5, qcaOf(session).getJSONObject("cumulativeSessionSnapshot").getDouble("totalCredits"));
        org.mockito.Mockito.verifyNoInteractions(usageDao);
    }

    private static RuntimeTraceVO traceOf(DispatchRuntimeEventDO... rows) {
        return traceOf(fallback(), rows);
    }

    private static RuntimeTraceVO traceOf(RuntimeTraceUsageFallback fallback, DispatchRuntimeEventDO... rows) {
        DispatchDao dispatchDao = mock(DispatchDao.class);
        DispatchRuntimeEventDao eventDao = mock(DispatchRuntimeEventDao.class);
        when(dispatchDao.findById(44L)).thenReturn(dispatch(44L, 1L));
        when(eventDao.listTracePage(1L, 44L, null, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES))
                .thenReturn(List.of(rows));
        return new RuntimeTraceService(dispatchDao, eventDao, fallback, new ManagedCompatibilityGate(true, () -> true, java.util.Set.of("v1"))).get(1L, 44L);
    }

    private static com.aliyun.autowonder.json.JSONObject qcaOf(Object projected) {
        return com.aliyun.autowonder.json.JSON.parseObject(com.aliyun.autowonder.json.JSON.toJSONString(projected)).getJSONObject("qca");
    }

    private static RuntimeTraceVO.Observation requestEnding(List<RuntimeTraceVO.Observation> requests, String id) {
        return requests.stream().filter(r -> id.equals(qcaOf(r).getString("endProviderEventId"))).findFirst().orElseThrow();
    }

    private static DispatchRuntimeEventDO qcaEnvelope(int seq, String type, String turn, String payload) {
        return qcaEvent(seq, type, turn, turn + ":llm", null, payload);
    }

    private static DispatchRuntimeEventDO qcaEvent(int seq, String type, String turn, String span, String parent, String payload) {
        String time = seq == 1 ? "2026-11-16T10:00:01Z" : "2026-11-16T10:00:08Z";
        return event(seq, type, time, """
                {"eventId":"45:%d","seq":%d,"eventType":"%s","eventTime":%d,"runtimeId":"rt_qca",
                 "provider":"qca","sessionId":"s-qca","turnId":"%s","spanId":"%s"%s%s}
                """.formatted(seq, seq, type, Instant.parse(time).toEpochMilli(), turn, span,
                parent == null ? "" : ",\"parentSpanId\":\"" + parent + "\"", payload));
    }

    private static DispatchRuntimeEventDO nativeModel(int seq, String turn, String id, String ref, String thread,
                                                      String fence, String time, Boolean error, String actual, String usage) {
        boolean start = usage == null;
        String type = start ? "llm.started" : Boolean.TRUE.equals(error) ? "llm.failed" : "llm.completed";
        String providerType = start ? "llm_started" : Boolean.TRUE.equals(error) ? "llm_failed" : "llm_completed";
        String status = start ? "running" : error == null ? "unknown" : error ? "failed" : "succeeded";
        return qcaEvent(seq, type, turn, ref.isEmpty() ? id : ref, turn, """
                ,"providerEvent":true,"type":"%s","providerType":"%s","status":"%s","model":"%s","durationMs":0,
                "qca":{"schemaVersion":"qca-observation/v1","nativeType":"span.model_request_%s",
                  "originalProviderEventId":"%s","originalSessionId":"s-qca","awTurnId":"%s","fenceSHA256":"%s",
                  "sessionThreadId":"%s","actualModel":"%s","spanKind":"MODEL_REQUEST"%s%s%s%s}
                """.formatted(providerType, providerType, status, actual, start ? "start" : "end", id, turn, fence, thread, actual,
                ref.isEmpty() ? "" : ",\"modelRequestStartId\":\"" + ref + "\"",
                time == null ? "" : ",\"nativeProcessedAt\":\"" + time + "\"",
                error == null ? "" : ",\"isError\":" + error,
                start ? "" : ",\"usageKind\":\"MODEL_REQUEST\",\"modelUsage\":" + usage));
    }

    private static String fullUsage(String credits) {
        return "{\"inputTokens\":3,\"outputTokens\":2,\"cacheReadTokens\":1,\"cacheWriteTokens\":0,\"reasoningTokens\":0,\"credits\":" + credits + "}";
    }

    private static DispatchRuntimeEventDO qcaTotal(int seq, String turn, String credits) {
        return qcaEnvelope(seq, "llm.usage", turn, """
                ,"model":"","inputTokens":3,"outputTokens":2,"cacheReadTokens":1,"cacheWriteTokens":0,"reasoningTokens":0,"credits":%s,
                "qca":{"schemaVersion":"qca-observation/v1","usageKind":"TURN_TOTAL","modelUsage":%s}
                """.formatted(credits, fullUsage(credits)));
    }

    private static DispatchRuntimeEventDO qcaSnapshot(int seq, String turn, String id, String time, String credits) {
        return qcaEvent(seq, "llm.usage", turn, turn, turn, """
                ,"providerEvent":true,"type":"usage","providerType":"usage","model":"",
                "qca":{"schemaVersion":"qca-observation/v1","nativeType":"session.usage","usageKind":"SESSION_SNAPSHOT",
                  "originalProviderEventId":"%s","originalSessionId":"s-qca","awTurnId":"%s","fenceSHA256":"%s",
                  "sessionThreadId":"thread","actualModel":"","nativeProcessedAt":"%s",
                  "sessionCreditsSnapshot":{"eventId":"%s","nativeProcessedAt":"%s","modelCredits":3.0,"sandboxRuntimeCredits":1.0,"totalCredits":%s}}
                """.formatted(id, turn, FENCE, time, id, time, credits));
    }

    private static DispatchRuntimeEventDO withOutcomeSource(DispatchRuntimeEventDO event, String jsonValue) {
        return withDetail(event, "\"qca\":{", "\"qca\":{\"outcomeSource\":" + jsonValue + ",");
    }

    private static DispatchRuntimeEventDO withDetail(DispatchRuntimeEventDO event, String oldText, String newText) {
        event.setDetailJson(event.getDetailJson().replace(oldText, newText));
        return event;
    }

    @Test
    void providerSilentTraceUsesAttributedProxyUsage() {
        DispatchDao dispatchDao = mock(DispatchDao.class);
        DispatchRuntimeEventDao eventDao = mock(DispatchRuntimeEventDao.class);
        com.aliyun.autowonder.aiusage.DispatchAiUsageDao usageDao =
                mock(com.aliyun.autowonder.aiusage.DispatchAiUsageDao.class);
        when(dispatchDao.findById(66L)).thenReturn(dispatch(66L, 1L));
        when(eventDao.listTracePage(1L, 66L, null, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES)).thenReturn(List.of(
                event(1, "step.started", "2026-07-30T10:00:00Z",
                        "{\"stepId\":\"implementation\",\"stepName\":\"Implementation\"}"),
                event(2, "session.started", "2026-07-30T10:00:01Z",
                        "{\"sessionId\":\"s1\",\"provider\":\"qoder\"}"),
                event(3, "turn.started", "2026-07-30T10:00:02Z", "{\"sessionId\":\"s1\",\"turnId\":\"t1\"}"),
                event(4, "turn.completed", "2026-07-30T10:00:03Z", "{\"sessionId\":\"s1\",\"turnId\":\"t1\"}")));
        when(usageDao.listByDispatchIds(1L, List.of(66L))).thenReturn(List.of(
                usage("implementation", 1000, 100, "1.5"),
                usage("other-step", 500, 50, "0.25")));

        RuntimeTraceVO trace = new RuntimeTraceService(dispatchDao, eventDao,
                new RuntimeTraceUsageFallback(usageDao), new ManagedCompatibilityGate(true, () -> true, java.util.Set.of("v1"))).get(1L, 66L);

        assertTrue(trace.getTokenUsage().isAvailable());
        assertEquals("AVAILABLE", trace.getTokenUsage().getAvailability());
        assertEquals("TOKEN_PROXY", trace.getTokenUsage().getSource());
        assertEquals(1.75D, trace.getTokenUsage().getCredits(), 1e-9);
        assertEquals(1650L, trace.getTokenUsage().getTotalTokens());
        RuntimeTraceVO.Turn turn = trace.getSessions().get(0).getTurns().get(0);
        assertEquals("implementation", turn.getStepId());
        assertEquals(1.5D, turn.getTokenUsage().getCredits(), 1e-9);
        assertEquals(1100L, trace.getSessions().get(0).getTokenUsage().getTotalTokens());
    }

    @Test
    void managedSealedProxyEventAndPersistedRowsAreCountedOnce() {
        DispatchDao dispatchDao = mock(DispatchDao.class);
        DispatchRuntimeEventDao eventDao = mock(DispatchRuntimeEventDao.class);
        com.aliyun.autowonder.aiusage.DispatchAiUsageDao usageDao =
                mock(com.aliyun.autowonder.aiusage.DispatchAiUsageDao.class);
        when(dispatchDao.findById(66L)).thenReturn(dispatch(66L, 1L));
        when(eventDao.listTracePage(1L, 66L, null, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES))
                .thenReturn(List.of(event(1, "llm.usage", "2026-07-30T10:00:02Z",
                        """
                        {"sessionId":"s1","turnId":"t1","spanId":"t1:llm","source":"TOKEN_PROXY",
                         "inputTokens":800,"outputTokens":200,"credits":1.0}
                        """)));
        when(usageDao.listByDispatchIds(1L, List.of(66L))).thenReturn(List.of(usage("owned", 800, 200, "1.0")));
        RuntimeTraceVO trace = new RuntimeTraceService(dispatchDao, eventDao,
                new RuntimeTraceUsageFallback(usageDao), new ManagedCompatibilityGate(true, () -> true, java.util.Set.of("v1"))).get(1L, 66L);
        assertEquals("TOKEN_PROXY", trace.getTokenUsage().getSource());
        assertEquals(1.0D, trace.getTokenUsage().getCredits(), 1e-9);
        assertEquals(1000L, trace.getTokenUsage().getTotalTokens());
    }

    @Test
    void providerUsageWinsAndProxyRowsAreNeverQueried() {
        DispatchDao dispatchDao = mock(DispatchDao.class);
        DispatchRuntimeEventDao eventDao = mock(DispatchRuntimeEventDao.class);
        com.aliyun.autowonder.aiusage.DispatchAiUsageDao usageDao =
                mock(com.aliyun.autowonder.aiusage.DispatchAiUsageDao.class);
        when(dispatchDao.findById(67L)).thenReturn(dispatch(67L, 1L));
        when(eventDao.listTracePage(1L, 67L, null, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES)).thenReturn(List.of(
                event(1, "session.started", "2026-07-30T10:00:00Z", "{\"sessionId\":\"s1\",\"provider\":\"qoder\"}"),
                event(2, "turn.started", "2026-07-30T10:00:01Z", "{\"sessionId\":\"s1\",\"turnId\":\"t1\"}"),
                event(3, "llm.usage", "2026-07-30T10:00:02Z",
                        "{\"sessionId\":\"s1\",\"turnId\":\"t1\",\"spanId\":\"t1:llm\",\"inputTokens\":100,\"outputTokens\":20}")));

        RuntimeTraceVO trace = new RuntimeTraceService(dispatchDao, eventDao,
                new RuntimeTraceUsageFallback(usageDao), new ManagedCompatibilityGate(true, () -> true, java.util.Set.of("v1"))).get(1L, 67L);

        assertTrue(trace.getTokenUsage().isAvailable());
        assertNull(trace.getTokenUsage().getSource());
        assertNull(trace.getTokenUsage().getCredits());
        org.mockito.Mockito.verifyNoInteractions(usageDao);
    }

    private static com.aliyun.autowonder.aiusage.DispatchAiUsageDO usage(String stepId, long input, long output,
                                                                        String credits) {
        com.aliyun.autowonder.aiusage.DispatchAiUsageDO usage = new com.aliyun.autowonder.aiusage.DispatchAiUsageDO();
        usage.setStepId(stepId);
        usage.setInputTokens(input);
        usage.setOutputTokens(output);
        usage.setCredits(new java.math.BigDecimal(credits));
        return usage;
    }

    private static RuntimeTraceUsageFallback fallback() {
        return new RuntimeTraceUsageFallback(mock(com.aliyun.autowonder.aiusage.DispatchAiUsageDao.class));
    }

    private static DispatchDO dispatch(long id, long tenantId) {
        DispatchDO dispatch = new DispatchDO();
        dispatch.setId(id);
        dispatch.setTenantId(tenantId);
        return dispatch;
    }

    private static DispatchRuntimeEventDO event(long seq, String type, String time, String detailJson) {
        DispatchRuntimeEventDO event = new DispatchRuntimeEventDO();
        event.setId(seq);
        event.setEventId("45:" + seq);
        event.setSeq(seq);
        event.setEventType(type);
        event.setEventTime(Date.from(Instant.parse(time)));
        event.setDetailJson(detailJson);
        return event;
    }

    @Test
    void failoverRerunAdvancesChangedCursorAndKeepsArrivalOrder() {
        // Two executor runs share one dispatch: run 1 numbers seq 500, the failover re-run
        // restarts seq at 1. The changed cursor and event order must follow the arrival id.
        DispatchDao dispatchDao = mock(DispatchDao.class);
        DispatchRuntimeEventDao eventDao = mock(DispatchRuntimeEventDao.class);
        when(dispatchDao.findById(65L)).thenReturn(dispatch(65L, 1L));
        DispatchRuntimeEventDO run1 = eventWithId(11L, 500L, "session.started", "2026-07-30T10:00:00Z",
                "{\"sessionId\":\"s1\"}");
        DispatchRuntimeEventDO run2First = eventWithId(12L, 1L, "session.resumed", "2026-07-30T10:20:00Z",
                "{\"sessionId\":\"s2\"}");
        DispatchRuntimeEventDO run2Second = eventWithId(13L, 2L, "turn.started", "2026-07-30T10:20:01Z",
                "{\"sessionId\":\"s2\",\"turnId\":\"t1\"}");
        when(eventDao.listTracePage(1L, 65L, null, RuntimeTraceService.PAGE_ROWS, RuntimeTraceService.PAGE_BYTES))
                .thenReturn(List.of(run1), List.of(run1, run2First, run2Second));

        RuntimeTraceService service = new RuntimeTraceService(dispatchDao, eventDao, fallback(), new ManagedCompatibilityGate(true, () -> true, java.util.Set.of("v1")));
        RuntimeTraceVO first = service.get(1L, 65L);
        assertEquals(11L, first.getLastSeq());

        when(eventDao.latestArrivalId(1L, 65L)).thenReturn(13L);
        RuntimeTraceVO rerun = service.get(1L, 65L, first.getLastSeq());
        assertTrue(rerun.isChanged());
        assertEquals(13L, rerun.getLastSeq());
        assertEquals(List.of(11L, 12L, 13L),
                rerun.getEvents().stream().map(RuntimeTraceVO.Event::getSeq).toList());
    }

    private static DispatchRuntimeEventDO eventWithId(long id, long seq, String type, String time, String detailJson) {
        DispatchRuntimeEventDO event = event(seq, type, time, detailJson);
        event.setId(id);
        return event;
    }
}
