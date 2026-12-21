package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.artifact.ArtifactDO;
import com.aliyun.autowonder.artifact.ArtifactDao;
import com.aliyun.autowonder.dispatch.dto.RuntimeTraceVO;
import com.aliyun.autowonder.storage.ObjectStorage;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RuntimeTraceArtifactServiceTest {

    @Test
    void activeFailoverUsesLiveEventsAndTerminalDispatchStillReadsItsArchive() {
        ArtifactDao artifacts = mock(ArtifactDao.class);
        ObjectStorage storage = mock(ObjectStorage.class);
        DispatchDao dispatches = mock(DispatchDao.class);
        DispatchDO dispatch = new DispatchDO();
        dispatch.setId(44L);
        dispatch.setTenantId(1L);
        when(dispatches.findById(44L)).thenReturn(dispatch);
        var events = mock(DispatchRuntimeEventDao.class);
        var service = new RuntimeTraceArtifactService(artifacts, storage, dispatches, events, usageFallback());
        for (String status : List.of(DispatchStatus.PENDING, DispatchStatus.PACKAGING,
                DispatchStatus.DISPATCHED, DispatchStatus.ACKED, DispatchStatus.RUNNING)) {
            dispatch.setStatus(status);
            assertNull(service.loadOutlineIfPresent(1L, 44L), status);
        }
        org.mockito.Mockito.verifyNoInteractions(artifacts, storage);
        dispatch.setStatus(DispatchStatus.SUCCEEDED);
        when(artifacts.listByDispatch(1L, 44L)).thenReturn(List.of(
                artifact(1L, 44L, "observability/trace.json", "trace")));
        when(storage.get("trace")).thenReturn("{\"dispatchId\":44}".getBytes(StandardCharsets.UTF_8));
        assertEquals("OSS", service.loadOutlineIfPresent(1L, 44L).getSource());
        dispatch.setStatus(DispatchStatus.PAUSED);
        assertEquals("OSS", service.loadOutlineIfPresent(1L, 44L).getSource());
        when(events.findLatestByDispatchAndType(1L, 44L, "dispatch.executor_failover"))
                .thenReturn(new DispatchRuntimeEventDO());
        assertNull(service.loadOutlineIfPresent(1L, 44L));
        assertThrows(com.aliyun.autowonder.common.error.BizException.class,
                () -> service.loadOutlineIfPresent(2L, 44L));
    }

    @Test
    void pausedAndTerminalFailoverUseCurrentArchiveAndRejectOldOrUnknownSources() {
        var artifacts = mock(ArtifactDao.class);
        var storage = mock(ObjectStorage.class);
        var dispatches = mock(DispatchDao.class);
        var events = mock(DispatchRuntimeEventDao.class);
        var dispatch = new DispatchDO();
        dispatch.setId(44L);
        dispatch.setTenantId(1L);
        dispatch.setExecutorId(52L);
        var failover = new DispatchRuntimeEventDO();
        failover.setEventId("dispatch:44:executor-failover:3");
        when(dispatches.findById(44L)).thenReturn(dispatch);
        when(events.findLatestByDispatchAndType(1L, 44L, "dispatch.executor_failover")).thenReturn(failover);
        var artifact = artifact(1L, 44L, "observability/trace.json", "current-trace");
        artifact.setId(10L);
        var staleAlias = artifact(1L, 44L, "foo/observability/trace.json", "stale-trace");
        staleAlias.setId(20L);
        staleAlias.setMetaJson("{\"runtimeArchiveIdentity\":\"51:none\"}");
        when(artifacts.listByDispatch(1L, 44L)).thenReturn(List.of(staleAlias, artifact));
        var service = new RuntimeTraceArtifactService(artifacts, storage, dispatches, events, usageFallback());
        var statuses = List.of(DispatchStatus.PAUSED, DispatchStatus.SUCCEEDED, DispatchStatus.FAILED, DispatchStatus.CANCELED);
        for (String status : statuses) {
            dispatch.setStatus(status);
            for (String metadata : new String[]{null, "invalid", "{}",
                    "{\"runtimeArchiveIdentity\":\"51:dispatch:44:executor-failover:3\"}",
                    "{\"runtimeArchiveIdentity\":\"52:dispatch:44:executor-failover:1\"}"}) {
                artifact.setMetaJson(metadata);
                assertNull(service.loadOutlineIfPresent(1L, 44L), status);
            }
        }
        org.mockito.Mockito.verifyNoInteractions(storage);
        artifact.setMetaJson("{\"runtimeArchiveIdentity\":\"52:dispatch:44:executor-failover:3\"}");
        when(storage.get("current-trace")).thenReturn("{\"dispatchId\":44}".getBytes(StandardCharsets.UTF_8));
        for (String status : statuses) {
            dispatch.setStatus(status);
            assertEquals("OSS", service.loadOutlineIfPresent(1L, 44L).getSource(), status);
        }
        org.mockito.Mockito.verify(storage, org.mockito.Mockito.never()).get("stale-trace");
    }

    @Test
    void readsCanonicalTurnObservationAndContextFromTenantOssArtifacts() {
        ArtifactDao artifactDao = mock(ArtifactDao.class);
        ObjectStorage storage = mock(ObjectStorage.class);
        ArtifactDO traceArtifact = artifact(1L, 44L, "observability/trace.json", "bucket/trace");
        ArtifactDO contextArtifact = artifact(1L, 44L, "observability/context/files/abc", "bucket/context");
        when(artifactDao.listByDispatch(1L, 44L)).thenReturn(List.of(traceArtifact, contextArtifact));
        when(storage.get("bucket/trace")).thenReturn(("""
                {"schemaVersion":"autowonder.runtime-trace.v2","dispatchId":"44","sessions":[{
                  "sessionId":"qoder-session","provider":"qoder","turns":[{
                    "traceId":"turn-1","systemPrompt":"full system prompt","prompt":"full user prompt",
                    "contextFiles":[{"role":"CONTEXT","name":"issue_context.md","contentRef":"context/files/abc","previewable":true}],
                    "observations":[{"observationId":"turn-1:agent","type":"AGENT","name":"qoder turn","children":[{
                      "observationId":"call-1","parentObservationId":"turn-1:agent","type":"MCP","name":"code.search",
                      "input":{"query":"posterior"},"output":"result payload","durationMs":283
                    }]}]
                  }]
                }]}
                """).getBytes(StandardCharsets.UTF_8));
        when(storage.get("bucket/context")).thenReturn("# Issue\n".getBytes(StandardCharsets.UTF_8));

        RuntimeTraceArtifactService service = new RuntimeTraceArtifactService(artifactDao, storage,
                mock(DispatchDao.class), mock(DispatchRuntimeEventDao.class), usageFallback());

        RuntimeTraceVO.Turn turn = service.loadTurn(1L, 44L, "turn-1");
        RuntimeTraceVO.Observation observation = service.loadObservation(1L, 44L, "call-1");
        RuntimeTraceArtifactService.ContextContent content = service.loadContext(1L, 44L, "context/files/abc");

        assertEquals("full system prompt", turn.getSystemPrompt());
        assertEquals("posterior", ((java.util.Map<?, ?>) observation.getInput()).get("query"));
        assertEquals("result payload", observation.getOutput());
        assertEquals("# Issue\n", new String(content.bytes(), StandardCharsets.UTF_8));

        RuntimeTraceVO outline = service.loadOutline(1L, 44L);
        RuntimeTraceVO.Turn outlinedTurn = outline.getSessions().get(0).getTurns().get(0);
        assertNull(outlinedTurn.getPrompt());
        assertNull(outlinedTurn.getSystemPrompt());
        assertNull(outlinedTurn.getObservations().get(0).getChildren().get(0).getInput());
        assertNull(outlinedTurn.getObservations().get(0).getChildren().get(0).getOutput());
        assertEquals("turn-1", outlinedTurn.getTraceId());
    }

    @Test
    void loadsQcaNativeChildrenCreditsAndSnapshotFromTheCanonicalArtifact() {
        ArtifactDao artifactDao = mock(ArtifactDao.class);
        ObjectStorage storage = mock(ObjectStorage.class);
        when(artifactDao.listByDispatch(1L, 44L)).thenReturn(List.of(artifact(1L, 44L, "observability/trace.json", "bucket/trace")));
        when(storage.get("bucket/trace")).thenReturn("""
                {"schemaVersion":"autowonder.runtime-trace.v2","dispatchId":"44","provider":"qca","sessions":[{
                  "sessionId":"s-qca","provider":"qca","tokenUsage":{"available":true,"availability":"AVAILABLE","source":"PROVIDER_REPORTED","credits":2.25},
                  "qca":{"cumulativeSessionSnapshot":{"eventId":"snapshot-1","nativeProcessedAt":"2026-11-16T10:00:03Z",
                    "modelCredits":4.5,"sandboxRuntimeCredits":1,"totalCredits":5.5},"observedAt":"2026-11-16T10:00:04Z"},
                  "turns":[{"traceId":"t1","turnId":"t1","providerCoverage":"PARTIAL","usage":{"available":true,"credits":2.25},
                    "observations":[{"observationId":"t1:provider","type":"PROVIDER","usage":{"available":true,"credits":2.25},"children":[
                      {"observationId":"t1:qca:example","parentObservationId":"t1:provider","type":"MODEL_REQUEST","status":"COMPLETED",
                       "endedAt":"2026-11-16T10:00:02.123456789Z","orphan":true,"usage":{"available":true,"credits":0.75},
                       "qca":{"originalSessionId":"s-qca","awTurnId":"t1","fenceSHA256":"%s","modelRequestStartId":"r1",
                         "endProviderEventId":"end-1","endObservedAt":"2026-11-16T10:00:04Z","partial":true,"missingNativeTime":true,"timeGap":true}},
                      {"observationId":"call-1","parentObservationId":"t1:provider","type":"MCP","input":{"query":"safe"},"output":"result"}
                    ]}]}]
                }]}
                """.formatted("a".repeat(64)).getBytes(StandardCharsets.UTF_8));
        RuntimeTraceArtifactService service = new RuntimeTraceArtifactService(artifactDao, storage,
                mock(DispatchDao.class), mock(DispatchRuntimeEventDao.class), usageFallback());

        RuntimeTraceVO.Session session = service.loadOutline(1L, 44L).getSessions().getFirst();
        RuntimeTraceVO.Observation root = session.getTurns().getFirst().getObservations().getFirst();
        RuntimeTraceVO.Observation request = service.loadObservation(1L, 44L, "t1:qca:example");
        assertEquals("t1:provider", request.getParentObservationId());
        assertEquals("2026-11-16T10:00:02.123456789Z", request.getEndedAt());
        assertEquals(0.75, request.getUsage().getCredits());
        assertTrue(request.isOrphan());
        assertEquals(2.25, root.getUsage().getCredits());
        var qca = com.aliyun.autowonder.json.JSON.parseObject(com.aliyun.autowonder.json.JSON.toJSONString(session)).getJSONObject("qca");
        assertEquals(5.5, qca.getJSONObject("cumulativeSessionSnapshot").getDouble("totalCredits"));
        var requestQca = com.aliyun.autowonder.json.JSON.parseObject(com.aliyun.autowonder.json.JSON.toJSONString(request)).getJSONObject("qca");
        assertTrue(requestQca.getBooleanValue("partial"));
        assertNull(root.getChildren().get(1).getInput());
        assertNull(root.getChildren().get(1).getOutput());
        assertEquals("result", service.loadObservation(1L, 44L, "call-1").getOutput());
    }

    @Test
    void rejectsContextTraversal() {
        RuntimeTraceArtifactService service = new RuntimeTraceArtifactService(mock(ArtifactDao.class), mock(ObjectStorage.class),
                mock(DispatchDao.class), mock(DispatchRuntimeEventDao.class), usageFallback());
        assertThrows(IllegalArgumentException.class, () -> service.loadContext(1L, 44L, "../trace.json"));
    }

    @Test
    void archivedTraceWithoutProviderUsageUsesAttributedProxyUsage() {
        ArtifactDao artifactDao = mock(ArtifactDao.class);
        ObjectStorage storage = mock(ObjectStorage.class);
        ArtifactDO traceArtifact = artifact(1L, 44L, "observability/trace.json", "bucket/trace");
        when(artifactDao.listByDispatch(1L, 44L)).thenReturn(List.of(traceArtifact));
        when(storage.get("bucket/trace")).thenReturn(("""
                {"schemaVersion":"autowonder.runtime-trace.v2","dispatchId":"44","sessions":[{
                  "sessionId":"qoder-session","turns":[{
                    "traceId":"turn-1","turnId":"turn-1","stepId":"400554",
                    "usage":{"available":false,"availability":"UNAVAILABLE"},
                    "observations":[{"observationId":"turn-1:provider","type":"PROVIDER"}]
                  }]
                }]}
                """).getBytes(StandardCharsets.UTF_8));
        var usageDao = mock(com.aliyun.autowonder.aiusage.DispatchAiUsageDao.class);
        when(usageDao.listByDispatchIds(1L, List.of(44L))).thenReturn(List.of(
                usage("400554", 1000, 100, "1.5"),
                usage("400555", 2000, 200, "1.5")));

        RuntimeTraceVO outline = new RuntimeTraceArtifactService(artifactDao, storage,
                mock(DispatchDao.class), mock(DispatchRuntimeEventDao.class),
                new RuntimeTraceUsageFallback(usageDao)).loadOutline(1L, 44L);

        assertTrue(outline.getTokenUsage().isAvailable());
        assertEquals("TOKEN_PROXY", outline.getTokenUsage().getSource());
        assertEquals(3.0D, outline.getTokenUsage().getCredits(), 1e-9);
        RuntimeTraceVO.Turn turn = outline.getSessions().get(0).getTurns().get(0);
        assertEquals(1.5D, turn.getUsage().getCredits(), 1e-9);
        assertEquals(1.5D, turn.getObservations().get(0).getUsage().getCredits(), 1e-9);
        assertEquals(1.5D, outline.getSessions().get(0).getTokenUsage().getCredits(), 1e-9);
    }

    @Test
    void archivedQcaTraceWithoutCreditsDoesNotBorrowNativeProxyUsage() {
        for (String traceJson : List.of(
                "{\"dispatchId\":\"44\",\"provider\":\"qca\",\"sessions\":[]}",
                "{\"dispatchId\":\"44\",\"sessions\":[{\"sessionId\":\"cloud\",\"provider\":\"qca\",\"turns\":[]}]}")) {
            ArtifactDao artifactDao = mock(ArtifactDao.class);
            ObjectStorage storage = mock(ObjectStorage.class);
            when(artifactDao.listByDispatch(1L, 44L)).thenReturn(List.of(
                    artifact(1L, 44L, "observability/trace.json", "bucket/trace")));
            when(storage.get("bucket/trace")).thenReturn(traceJson.getBytes(StandardCharsets.UTF_8));
            var usageDao = mock(com.aliyun.autowonder.aiusage.DispatchAiUsageDao.class);
            when(usageDao.listByDispatchIds(1L, List.of(44L))).thenReturn(List.of(
                    usage("400554", 1000, 100, "1.5")));

            RuntimeTraceVO outline = new RuntimeTraceArtifactService(artifactDao, storage,
                    mock(DispatchDao.class), mock(DispatchRuntimeEventDao.class),
                    new RuntimeTraceUsageFallback(usageDao)).loadOutline(1L, 44L);

            assertFalse(outline.getTokenUsage().isAvailable());
            assertNull(outline.getTokenUsage().getCredits());
            org.mockito.Mockito.verifyNoInteractions(usageDao);
        }
    }

    @Test
    void archivedTraceWithProviderUsageKeepsItAndSkipsAttributedRows() {
        ArtifactDao artifactDao = mock(ArtifactDao.class);
        ObjectStorage storage = mock(ObjectStorage.class);
        ArtifactDO traceArtifact = artifact(1L, 44L, "observability/trace.json", "bucket/trace");
        when(artifactDao.listByDispatch(1L, 44L)).thenReturn(List.of(traceArtifact));
        when(storage.get("bucket/trace")).thenReturn(("""
                {"schemaVersion":"autowonder.runtime-trace.v2","dispatchId":"44",
                 "tokenUsage":{"available":true,"availability":"AVAILABLE","source":"PROVIDER_REPORTED","credits":0.25},
                 "sessions":[]}
                """).getBytes(StandardCharsets.UTF_8));
        var usageDao = mock(com.aliyun.autowonder.aiusage.DispatchAiUsageDao.class);

        RuntimeTraceVO outline = new RuntimeTraceArtifactService(artifactDao, storage,
                mock(DispatchDao.class), mock(DispatchRuntimeEventDao.class),
                new RuntimeTraceUsageFallback(usageDao)).loadOutline(1L, 44L);

        assertEquals(0.25D, outline.getTokenUsage().getCredits(), 1e-9);
        org.mockito.Mockito.verifyNoInteractions(usageDao);
    }

    @Test
    void repeatedDetailReadsReuseOneParsedArtifactWithoutPollutingTheOutline() {
        ArtifactDao artifactDao = mock(ArtifactDao.class);
        ObjectStorage storage = mock(ObjectStorage.class);
        when(artifactDao.listByDispatch(1L, 44L)).thenReturn(List.of(
                artifact(1L, 44L, "observability/trace.json", "bucket/trace")));
        when(storage.get("bucket/trace")).thenReturn(("""
                {"schemaVersion":"autowonder.runtime-trace.v2","dispatchId":"44","sessions":[{
                  "sessionId":"s","turns":[{"traceId":"turn-1","turnId":"turn-1","prompt":"full prompt",
                    "systemPrompt":"full system prompt",
                    "observations":[{"observationId":"root","type":"AGENT","children":[
                      {"observationId":"call-1","type":"MCP","input":{"q":"x"},"output":"payload"}]}]}]}]}
                """).getBytes(StandardCharsets.UTF_8));
        RuntimeTraceArtifactService service = new RuntimeTraceArtifactService(artifactDao, storage,
                mock(DispatchDao.class), mock(DispatchRuntimeEventDao.class), usageFallback());

        RuntimeTraceVO.Turn turn = service.loadTurn(1L, 44L, "turn-1");
        RuntimeTraceVO.Observation observation = service.loadObservation(1L, 44L, "call-1");
        RuntimeTraceVO outline = service.loadOutline(1L, 44L);
        RuntimeTraceVO.Turn cachedTurn = service.loadTurn(1L, 44L, "turn-1");

        assertEquals("full prompt", turn.getPrompt());
        assertEquals("full prompt", cachedTurn.getPrompt());
        assertEquals("full system prompt", cachedTurn.getSystemPrompt());
        assertEquals("payload", observation.getOutput());
        RuntimeTraceVO.Turn outlined = outline.getSessions().get(0).getTurns().get(0);
        assertEquals("turn-1", outlined.getTraceId());
        assertNull(outlined.getPrompt());
        assertNull(outlined.getSystemPrompt());
        assertNull(outlined.getObservations().get(0).getChildren().get(0).getInput());
        assertNull(outlined.getObservations().get(0).getChildren().get(0).getOutput());
        org.mockito.Mockito.verify(storage, org.mockito.Mockito.times(1)).get("bucket/trace");
    }

    @Test
    void newArtifactVersionReparsesWhileUnknownIdsStillFail() {
        ArtifactDao artifactDao = mock(ArtifactDao.class);
        ObjectStorage storage = mock(ObjectStorage.class);
        when(artifactDao.listByDispatch(1L, 44L)).thenReturn(List.of(
                artifact(1L, 44L, "observability/trace.json", "bucket/v1")));
        when(storage.get("bucket/v1")).thenReturn(traceJson("turn-1", "version one"));
        when(storage.get("bucket/v2")).thenReturn(traceJson("turn-1", "version two"));
        RuntimeTraceArtifactService service = new RuntimeTraceArtifactService(artifactDao, storage,
                mock(DispatchDao.class), mock(DispatchRuntimeEventDao.class), usageFallback());

        assertEquals("version one", service.loadTurn(1L, 44L, "turn-1").getPrompt());
        assertThrows(com.aliyun.autowonder.common.error.BizException.class,
                () -> service.loadTurn(1L, 44L, "missing-turn"));
        assertThrows(com.aliyun.autowonder.common.error.BizException.class,
                () -> service.loadObservation(1L, 44L, "missing-observation"));

        when(artifactDao.listByDispatch(1L, 44L)).thenReturn(List.of(
                artifact(1L, 44L, "observability/trace.json", "bucket/v2")));
        assertEquals("version two", service.loadTurn(1L, 44L, "turn-1").getPrompt());

        org.mockito.Mockito.verify(storage, org.mockito.Mockito.times(1)).get("bucket/v1");
        org.mockito.Mockito.verify(storage, org.mockito.Mockito.times(1)).get("bucket/v2");
    }

    @Test
    void artifactRecordsWithoutOssRefAreNotFound() {
        ArtifactDao artifactDao = mock(ArtifactDao.class);
        when(artifactDao.listByDispatch(1L, 44L)).thenReturn(List.of(
                artifact(1L, 44L, "observability/trace.json", null)));
        when(artifactDao.listByDispatch(1L, 45L)).thenReturn(List.of(
                artifact(1L, 45L, "observability/trace.json", " ")));
        ObjectStorage storage = mock(ObjectStorage.class);
        RuntimeTraceArtifactService service = new RuntimeTraceArtifactService(artifactDao, storage,
                mock(DispatchDao.class), mock(DispatchRuntimeEventDao.class), usageFallback());

        assertThrows(com.aliyun.autowonder.common.error.BizException.class, () -> service.loadOutline(1L, 44L));
        assertThrows(com.aliyun.autowonder.common.error.BizException.class, () -> service.loadTurn(1L, 45L, "t"));
        org.mockito.Mockito.verifyNoInteractions(storage);
    }

    @Test
    void missingTracePayloadIsNotFoundAndRetriedOnTheNextRequest() {
        ArtifactDao artifactDao = mock(ArtifactDao.class);
        ObjectStorage storage = mock(ObjectStorage.class);
        when(artifactDao.listByDispatch(1L, 44L)).thenReturn(List.of(
                artifact(1L, 44L, "observability/trace.json", "bucket/missing")));
        RuntimeTraceArtifactService service = new RuntimeTraceArtifactService(artifactDao, storage,
                mock(DispatchDao.class), mock(DispatchRuntimeEventDao.class), usageFallback());

        assertThrows(com.aliyun.autowonder.common.error.BizException.class, () -> service.loadOutline(1L, 44L));
        assertThrows(com.aliyun.autowonder.common.error.BizException.class, () -> service.loadTurn(1L, 44L, "t"));

        org.mockito.Mockito.verify(storage, org.mockito.Mockito.times(2)).get("bucket/missing");
    }

    @Test
    void nullTraceDocumentIsNotFound() {
        ArtifactDao artifactDao = mock(ArtifactDao.class);
        ObjectStorage storage = mock(ObjectStorage.class);
        when(artifactDao.listByDispatch(1L, 44L)).thenReturn(List.of(
                artifact(1L, 44L, "observability/trace.json", "bucket/null")));
        when(storage.get("bucket/null")).thenReturn("null".getBytes(StandardCharsets.UTF_8));
        RuntimeTraceArtifactService service = new RuntimeTraceArtifactService(artifactDao, storage,
                mock(DispatchDao.class), mock(DispatchRuntimeEventDao.class), usageFallback());

        assertThrows(com.aliyun.autowonder.common.error.BizException.class, () -> service.loadOutline(1L, 44L));
    }

    @Test
    void sparseTurnDocumentsKeepCachedIndexesConsistent() {
        ArtifactDao artifactDao = mock(ArtifactDao.class);
        ObjectStorage storage = mock(ObjectStorage.class);
        when(artifactDao.listByDispatch(1L, 44L)).thenReturn(List.of(
                artifact(1L, 44L, "observability/trace.json", "bucket/trace")));
        when(storage.get("bucket/trace")).thenReturn(("""
                {"sessions":[
                  {"sessionId":"a","turns":[{"traceId":"turn-1","observations":null}]},
                  {"sessionId":"b","turns":[{"turnId":"turn-2","observations":[{"type":"AGENT","children":[]}]}]}
                ]}
                """).getBytes(StandardCharsets.UTF_8));
        RuntimeTraceArtifactService service = new RuntimeTraceArtifactService(artifactDao, storage,
                mock(DispatchDao.class), mock(DispatchRuntimeEventDao.class), usageFallback());

        RuntimeTraceVO outline = service.loadOutline(1L, 44L);
        assertEquals(44L, outline.getDispatchId().longValue());
        assertEquals("turn-1", service.loadTurn(1L, 44L, "turn-1").getTraceId());
        assertEquals("turn-2", service.loadTurn(1L, 44L, "turn-2").getTurnId());
    }

    @Test
    void lateProxyUsageRefreshesCachedOutlineWithoutReparsing() {
        ArtifactDao artifactDao = mock(ArtifactDao.class);
        ObjectStorage storage = mock(ObjectStorage.class);
        when(artifactDao.listByDispatch(1L, 44L)).thenReturn(List.of(
                artifact(1L, 44L, "observability/trace.json", "bucket/trace")));
        when(storage.get("bucket/trace")).thenReturn(("""
                {"dispatchId":"44","sessions":[{"sessionId":"s","turns":[
                  {"traceId":"turn-1","turnId":"turn-1",
                   "observations":[{"observationId":"obs-1","type":"AGENT"},
                                   {"observationId":"obs-1b","type":"TOOL"}]},
                  {"traceId":"turn-2","turnId":"turn-2","stepId":" ","observations":null},
                  {"traceId":"turn-3","turnId":"turn-3","stepId":"400559","observations":null}
                ]}]}
                """).getBytes(StandardCharsets.UTF_8));
        var usageDao = mock(com.aliyun.autowonder.aiusage.DispatchAiUsageDao.class);
        when(usageDao.listByDispatchIds(1L, List.of(44L))).thenReturn(List.of());
        RuntimeTraceArtifactService service = new RuntimeTraceArtifactService(artifactDao, storage,
                mock(DispatchDao.class), mock(DispatchRuntimeEventDao.class),
                new com.aliyun.autowonder.dispatch.RuntimeTraceUsageFallback(usageDao));

        RuntimeTraceVO before = service.loadOutline(1L, 44L);
        assertFalse(before.getTokenUsage().isAvailable());

        when(usageDao.listByDispatchIds(1L, List.of(44L))).thenReturn(List.of(
                usage("400554", 1200, 300, "1.25"),
                usage("400555", 600, 150, "0.75"),
                usage("400559", 80, 20, "0.4")));
        RuntimeTraceVO after = service.loadOutline(1L, 44L);

        assertTrue(after.getTokenUsage().isAvailable());
        assertEquals("TOKEN_PROXY", after.getTokenUsage().getSource());
        assertEquals(2.4D, after.getTokenUsage().getCredits(), 1e-9);
        assertEquals(1880L, after.getTokenUsage().getInputTokens());
        assertEquals(470L, after.getTokenUsage().getOutputTokens());
        RuntimeTraceVO.Turn archivedTurn = after.getSessions().get(0).getTurns().get(0);
        assertFalse(archivedTurn.getTokenUsage().isAvailable());
        assertFalse(archivedTurn.getUsage().isAvailable());
        assertEquals(0.4D, after.getSessions().get(0).getTokenUsage().getCredits(), 1e-9);
        RuntimeTraceVO.Turn nullObservations = service.loadTurn(1L, 44L, "turn-3");
        assertTrue(nullObservations.getTokenUsage().isAvailable());
        assertEquals(0.4D, nullObservations.getTokenUsage().getCredits(), 1e-9);
        assertTrue(nullObservations.getObservations().isEmpty());
        assertFalse(service.loadTurn(1L, 44L, "turn-2").getTokenUsage().isAvailable());
        assertFalse(before.getTokenUsage().isAvailable());
        org.mockito.Mockito.verify(storage, org.mockito.Mockito.times(1)).get("bucket/trace");
    }

    @Test
    void lateProxyUsageRefreshesDetailOnlyForUniqueStepMappings() {
        ArtifactDao artifactDao = mock(ArtifactDao.class);
        ObjectStorage storage = mock(ObjectStorage.class);
        when(artifactDao.listByDispatch(1L, 44L)).thenReturn(List.of(
                artifact(1L, 44L, "observability/trace.json", "bucket/trace")));
        when(storage.get("bucket/trace")).thenReturn(("""
                {"dispatchId":"44","sessions":[{"sessionId":"s","turns":[
                  {"traceId":"turn-1","turnId":"turn-1","stepId":"400554","observations":[
                    {"observationId":"obs-1","type":"AGENT","children":[
                      {"observationId":"obs-1-child","type":"MCP"}]}]},
                  {"traceId":"turn-2","turnId":"turn-2","stepId":"400555","observations":[
                    {"observationId":"obs-2","type":"AGENT"}]},
                  {"traceId":"turn-3","turnId":"turn-3","stepId":"400555","observations":[
                    {"observationId":"obs-3","type":"AGENT"}]},
                  {"traceId":"turn-4","turnId":"turn-4","stepId":"400556","observations":[]},
                  {"traceId":"turn-5","turnId":"turn-5","stepId":"400557","observations":[
                    {"observationId":"obs-5","type":"AGENT"}]},
                  {"traceId":"turn-6","turnId":"turn-6","stepId":"400558",
                   "usage":{"available":true,"availability":"AVAILABLE","source":"PROVIDER_REPORTED","credits":0.9},
                   "observations":[{"observationId":"obs-6","type":"AGENT"}]}
                ]}]}
                """).getBytes(StandardCharsets.UTF_8));
        var usageDao = mock(com.aliyun.autowonder.aiusage.DispatchAiUsageDao.class);
        when(usageDao.listByDispatchIds(1L, List.of(44L))).thenReturn(List.of());
        RuntimeTraceArtifactService service = new RuntimeTraceArtifactService(artifactDao, storage,
                mock(DispatchDao.class), mock(DispatchRuntimeEventDao.class),
                new com.aliyun.autowonder.dispatch.RuntimeTraceUsageFallback(usageDao));

        RuntimeTraceVO.Turn rawTurn = service.loadTurn(1L, 44L, "turn-1");
        assertFalse(rawTurn.getTokenUsage().isAvailable());

        when(usageDao.listByDispatchIds(1L, List.of(44L))).thenReturn(List.of(
                usage("400554", 1200, 300, "1.25"),
                usage("400555", 600, 150, "0.75"),
                usage("400556", 100, 10, "0.5")));
        RuntimeTraceVO.Turn attributed = service.loadTurn(1L, 44L, "turn-1");
        assertTrue(attributed.getTokenUsage().isAvailable());
        assertEquals("TOKEN_PROXY", attributed.getTokenUsage().getSource());
        assertEquals(1.25D, attributed.getTokenUsage().getCredits(), 1e-9);
        assertEquals(1.25D, attributed.getUsage().getCredits(), 1e-9);
        assertEquals(1.25D, attributed.getObservations().get(0).getUsage().getCredits(), 1e-9);
        assertFalse(attributed.getObservations().get(0).getChildren().get(0).getUsage().isAvailable());

        RuntimeTraceVO.Observation root = service.loadObservation(1L, 44L, "obs-1");
        assertEquals("TOKEN_PROXY", root.getUsage().getSource());
        assertEquals(1.25D, root.getUsage().getCredits(), 1e-9);
        RuntimeTraceVO.Observation child = service.loadObservation(1L, 44L, "obs-1-child");
        assertFalse(child.getUsage().isAvailable());
        assertFalse(service.loadObservation(1L, 44L, "obs-3").getUsage().isAvailable());

        assertFalse(service.loadTurn(1L, 44L, "turn-2").getTokenUsage().isAvailable());
        RuntimeTraceVO.Turn emptyObservations = service.loadTurn(1L, 44L, "turn-4");
        assertTrue(emptyObservations.getTokenUsage().isAvailable());
        assertEquals(0.5D, emptyObservations.getTokenUsage().getCredits(), 1e-9);
        assertTrue(emptyObservations.getObservations().isEmpty());
        assertFalse(service.loadTurn(1L, 44L, "turn-5").getTokenUsage().isAvailable());
        RuntimeTraceVO.Turn providerTurn = service.loadTurn(1L, 44L, "turn-6");
        assertEquals(0.9D, providerTurn.getUsage().getCredits(), 1e-9);
        assertEquals("PROVIDER_REPORTED", providerTurn.getUsage().getSource());
        assertFalse(rawTurn.getTokenUsage().isAvailable());
        org.mockito.Mockito.verify(storage, org.mockito.Mockito.times(1)).get("bucket/trace");
    }

    @Test
    void providerReportedUsageSkipsProxyRowsAndCachedCopies() {
        ArtifactDao artifactDao = mock(ArtifactDao.class);
        ObjectStorage storage = mock(ObjectStorage.class);
        when(artifactDao.listByDispatch(1L, 44L)).thenReturn(List.of(
                artifact(1L, 44L, "observability/trace.json", "bucket/trace")));
        when(storage.get("bucket/trace")).thenReturn(("""
                {"dispatchId":"44",
                 "tokenUsage":{"available":true,"availability":"AVAILABLE","source":"PROVIDER_REPORTED","credits":1.0},
                 "sessions":[{"sessionId":"s","turns":[{
                   "traceId":"turn-1","stepId":"400554",
                   "observations":[{"observationId":"obs-1","type":"AGENT"}]}]}]}
                """).getBytes(StandardCharsets.UTF_8));
        var usageDao = mock(com.aliyun.autowonder.aiusage.DispatchAiUsageDao.class);
        when(usageDao.listByDispatchIds(1L, List.of(44L))).thenReturn(List.of(usage("400554", 1800, 450, "2.0")));
        RuntimeTraceArtifactService service = new RuntimeTraceArtifactService(artifactDao, storage,
                mock(DispatchDao.class), mock(DispatchRuntimeEventDao.class),
                new com.aliyun.autowonder.dispatch.RuntimeTraceUsageFallback(usageDao));

        RuntimeTraceVO outline = service.loadOutline(1L, 44L);
        assertEquals(1.0D, outline.getTokenUsage().getCredits(), 1e-9);
        assertEquals("PROVIDER_REPORTED", outline.getTokenUsage().getSource());
        assertFalse(service.loadTurn(1L, 44L, "turn-1").getTokenUsage().isAvailable());
        assertFalse(service.loadObservation(1L, 44L, "obs-1").getUsage().isAvailable());

        org.mockito.Mockito.verifyNoInteractions(usageDao);
        org.mockito.Mockito.verify(storage, org.mockito.Mockito.times(1)).get("bucket/trace");
    }

    @Test
    void missingUsageContainerKeepsTheCachedOutline() {
        ArtifactDao artifactDao = mock(ArtifactDao.class);
        ObjectStorage storage = mock(ObjectStorage.class);
        when(artifactDao.listByDispatch(1L, 44L)).thenReturn(List.of(
                artifact(1L, 44L, "observability/trace.json", "bucket/trace")));
        when(storage.get("bucket/trace")).thenReturn(("""
                {"dispatchId":"44","tokenUsage":null,"sessions":[{"sessionId":"s","turns":[{
                  "traceId":"turn-1","turnId":"turn-1",
                  "observations":[{"observationId":"obs-1","type":"AGENT"}]}]}]}
                """).getBytes(StandardCharsets.UTF_8));
        var usageDao = mock(com.aliyun.autowonder.aiusage.DispatchAiUsageDao.class);
        RuntimeTraceArtifactService service = new RuntimeTraceArtifactService(artifactDao, storage,
                mock(DispatchDao.class), mock(DispatchRuntimeEventDao.class),
                new com.aliyun.autowonder.dispatch.RuntimeTraceUsageFallback(usageDao));

        assertFalse(service.loadOutline(1L, 44L).getTokenUsage().isAvailable());
        assertFalse(service.loadTurn(1L, 44L, "turn-1").getTokenUsage().isAvailable());
        org.mockito.Mockito.verifyNoInteractions(usageDao);
    }

    @Test
    void nativeRecoveryReconcilesArchivedOutlineCreditsWithoutMutatingCachedOutline() {
        ArtifactDao artifactDao = mock(ArtifactDao.class);
        ObjectStorage storage = mock(ObjectStorage.class);
        when(artifactDao.listByDispatch(1L, 44L)).thenReturn(List.of(
                artifact(1L, 44L, "observability/trace.json", "bucket/trace")));
        when(storage.get("bucket/trace")).thenReturn(("""
                {"schemaVersion":"autowonder.runtime-trace.v2","dispatchId":"44",
                 "tokenUsage":{"available":true,"availability":"AVAILABLE","source":"QODER_NATIVE","credits":0.5,"inputTokens":7},
                 "sessions":[{"sessionId":"s","turns":[{"traceId":"turn-1","turnId":"turn-1","stepId":"400554",
                   "observations":[{"observationId":"obs-1","type":"AGENT"}]}]}]}
                """).getBytes(StandardCharsets.UTF_8));
        var usageDao = mock(com.aliyun.autowonder.aiusage.DispatchAiUsageDao.class);
        when(usageDao.sumForDispatch(1L, 44L)).thenReturn(usage("400554", 0, 0, "2.0"));
        RuntimeTraceArtifactService service = new RuntimeTraceArtifactService(artifactDao, storage,
                mock(DispatchDao.class), mock(DispatchRuntimeEventDao.class),
                new com.aliyun.autowonder.dispatch.RuntimeTraceUsageFallback(usageDao));

        RuntimeTraceVO outline = service.loadOutline(1L, 44L);
        assertTrue(outline.getTokenUsage().isAvailable());
        assertEquals("QODER_NATIVE", outline.getTokenUsage().getSource());
        assertEquals("AVAILABLE", outline.getTokenUsage().getAvailability());
        assertEquals(2.0D, outline.getTokenUsage().getCredits(), 1e-9);
        assertEquals(7L, outline.getTokenUsage().getInputTokens());

        RuntimeTraceVO.Turn turn = service.loadTurn(1L, 44L, "turn-1");
        assertFalse(turn.getTokenUsage().isAvailable());
        assertFalse(turn.getUsage().isAvailable());
        assertFalse(service.loadObservation(1L, 44L, "obs-1").getUsage().isAvailable());

        when(usageDao.sumForDispatch(1L, 44L)).thenReturn(null);
        RuntimeTraceVO cached = service.loadOutline(1L, 44L);
        assertEquals(0.5D, cached.getTokenUsage().getCredits(), 1e-9);
        assertEquals(2.0D, outline.getTokenUsage().getCredits(), 1e-9);
        org.mockito.Mockito.verify(storage, org.mockito.Mockito.times(1)).get("bucket/trace");
    }

    @Test
    void nativeRecoveryReconcilesOnlyWhenAccountingRaisesObservedCredits() {
        ArtifactDao artifactDao = mock(ArtifactDao.class);
        ObjectStorage storage = mock(ObjectStorage.class);
        when(artifactDao.listByDispatch(1L, 44L)).thenReturn(List.of(
                artifact(1L, 44L, "observability/trace.json", "bucket/trace")));
        when(storage.get("bucket/trace")).thenReturn(("""
                {"dispatchId":"44",
                 "tokenUsage":{"available":true,"availability":"AVAILABLE","source":"QODER_NATIVE","credits":2.0},
                 "sessions":[{"sessionId":"s","turns":[{"traceId":"turn-1","observations":[
                   {"observationId":"obs-1","type":"AGENT"}]}]}]}
                """).getBytes(StandardCharsets.UTF_8));
        var usageDao = mock(com.aliyun.autowonder.aiusage.DispatchAiUsageDao.class);
        when(usageDao.sumForDispatch(1L, 44L)).thenReturn(usage("400554", 0, 0, "1.5"));
        RuntimeTraceArtifactService service = new RuntimeTraceArtifactService(artifactDao, storage,
                mock(DispatchDao.class), mock(DispatchRuntimeEventDao.class),
                new com.aliyun.autowonder.dispatch.RuntimeTraceUsageFallback(usageDao));

        RuntimeTraceVO outline = service.loadOutline(1L, 44L);
        assertEquals(2.0D, outline.getTokenUsage().getCredits(), 1e-9);
        assertEquals("QODER_NATIVE", outline.getTokenUsage().getSource());
        org.mockito.Mockito.verify(storage, org.mockito.Mockito.times(1)).get("bucket/trace");
    }

    @Test
    void nativeRecoveryFillsMissingObservedCreditsFromAccounting() {
        ArtifactDao artifactDao = mock(ArtifactDao.class);
        ObjectStorage storage = mock(ObjectStorage.class);
        when(artifactDao.listByDispatch(1L, 45L)).thenReturn(List.of(
                artifact(1L, 45L, "observability/trace.json", "bucket/native-trace")));
        when(storage.get("bucket/native-trace")).thenReturn(("""
                {"dispatchId":"45",
                 "tokenUsage":{"available":true,"availability":"AVAILABLE","source":"QODER_NATIVE"},
                 "sessions":[{"sessionId":"s","turns":[{"traceId":"turn-1","observations":[
                   {"observationId":"obs-1","type":"AGENT"}]}]}]}
                """).getBytes(StandardCharsets.UTF_8));
        var usageDao = mock(com.aliyun.autowonder.aiusage.DispatchAiUsageDao.class);
        when(usageDao.sumForDispatch(1L, 45L)).thenReturn(usage("400555", 0, 0, "1.75"));
        RuntimeTraceArtifactService service = new RuntimeTraceArtifactService(artifactDao, storage,
                mock(DispatchDao.class), mock(DispatchRuntimeEventDao.class),
                new com.aliyun.autowonder.dispatch.RuntimeTraceUsageFallback(usageDao));

        RuntimeTraceVO outline = service.loadOutline(1L, 45L);
        assertEquals(1.75D, outline.getTokenUsage().getCredits(), 1e-9);
        assertEquals("QODER_NATIVE", outline.getTokenUsage().getSource());
    }

    @Test
    void archivedQcaTraceSkipsNativeCreditsReconciliation() {
        ArtifactDao artifactDao = mock(ArtifactDao.class);
        ObjectStorage storage = mock(ObjectStorage.class);
        when(artifactDao.listByDispatch(1L, 46L)).thenReturn(List.of(
                artifact(1L, 46L, "observability/trace.json", "bucket/qca-trace")));
        when(storage.get("bucket/qca-trace")).thenReturn(("""
                {"dispatchId":"46","provider":"qca",
                 "tokenUsage":{"available":true,"availability":"AVAILABLE","source":"QODER_NATIVE","credits":0.5},
                 "sessions":[{"sessionId":"s","turns":[{"traceId":"turn-1","observations":[]}]}]}
                """).getBytes(StandardCharsets.UTF_8));
        var usageDao = mock(com.aliyun.autowonder.aiusage.DispatchAiUsageDao.class);
        RuntimeTraceArtifactService service = new RuntimeTraceArtifactService(artifactDao, storage,
                mock(DispatchDao.class), mock(DispatchRuntimeEventDao.class),
                new com.aliyun.autowonder.dispatch.RuntimeTraceUsageFallback(usageDao));

        assertEquals(0.5D, service.loadOutline(1L, 46L).getTokenUsage().getCredits(), 1e-9);
        org.mockito.Mockito.verifyNoInteractions(usageDao);
    }

    private static byte[] traceJson(String turnId, String prompt) {
        return ("""
                {"schemaVersion":"autowonder.runtime-trace.v2","dispatchId":"44","sessions":[{
                  "sessionId":"s","turns":[{"traceId":"%s","turnId":"%s","prompt":"%s",
                    "observations":[{"observationId":"obs-1","type":"AGENT"}]}]}]}
                """.formatted(turnId, turnId, prompt)).getBytes(StandardCharsets.UTF_8);
    }

    private static com.aliyun.autowonder.aiusage.DispatchAiUsageDO usage(String stepId, long input, long output,
                                                                        String credits) {
        var usage = new com.aliyun.autowonder.aiusage.DispatchAiUsageDO();
        usage.setStepId(stepId);
        usage.setInputTokens(input);
        usage.setOutputTokens(output);
        usage.setCredits(new java.math.BigDecimal(credits));
        return usage;
    }

    private static RuntimeTraceUsageFallback usageFallback() {
        return new RuntimeTraceUsageFallback(mock(com.aliyun.autowonder.aiusage.DispatchAiUsageDao.class));
    }

    private static ArtifactDO artifact(long tenantId, long dispatchId, String name, String ossRef) {
        ArtifactDO artifact = new ArtifactDO();
        artifact.setTenantId(tenantId);
        artifact.setDispatchId(dispatchId);
        artifact.setName(name);
        artifact.setOssRef(ossRef);
        return artifact;
    }
    @Test
    void archivedOutlineKeepsTerminalFailureHistoryWhileStrippingTurnPayloads() {
        ArtifactDao artifactDao = mock(ArtifactDao.class);
        ObjectStorage storage = mock(ObjectStorage.class);
        ArtifactDO traceArtifact = artifact(1L, 55L, "observability/trace.json", "bucket/trace");
        when(artifactDao.listByDispatch(1L, 55L)).thenReturn(List.of(traceArtifact));
        when(storage.get("bucket/trace")).thenReturn(("""
                {"schemaVersion":"autowonder.runtime-trace.v2","dispatchId":"55","sessions":[{
                  "sessionId":"qoder-session","turns":[{
                    "traceId":"turn-1","systemPrompt":"full system prompt","prompt":"full user prompt","output":"final answer"
                  }]
                }],"events":[{
                  "eventId":"55:9","eventType":"dispatch.failed","eventTime":"2026-10-15T03:41:07.331Z",
                  "detail":{"state":"FAILED","error":"workflow routing preflight failed: qoder semantic inactivity timeout after 10m0s",
                    "failureHistory":{"truncated":false,"rounds":[{
                      "phase":"routing_preflight","attemptIndex":1,"sessionId":"689186f5-a6bd-4816-9fa1-6bff68e7b896",
                      "status":"failed","error":"qoder turn failed: RESOURCE_LIMIT 10605 model_queued Queuing failed",
                      "diagnostics":[{"source":"provider_log","category":"business","code":"10605",
                        "subCode":"model_queued","message":"Queuing failed",
                        "requestId":"f203f510-c793-4e82-b64d-18c879abb08c",
                        "serverRequestId":"e0a61fb9-725f-4b21-b9ac-ce708c58c054",
                        "retryable":true,"willRetry":true,"occurrences":2}]},
                      {"phase":"routing_preflight","attemptIndex":2,"sessionId":"aa2db1e7-4256-49eb-ae7b-6faea387b7e0",
                      "status":"failed","error":"qoder first payload timeout after 10m0s",
                      "diagnostics":[{"source":"provider_rpc","category":"timeout","code":"timeout",
                        "message":"no first payload within 10m0s",
                        "requestId":"a3203242-026f-43ab-b92b-1ccc700155c4",
                        "serverRequestId":"345785b7-b5b3-4c9f-b250-a0bd39f770b3"}]}]}}}]}
                """).getBytes(StandardCharsets.UTF_8));

        RuntimeTraceVO outline = new RuntimeTraceArtifactService(artifactDao, storage,
                mock(DispatchDao.class), mock(DispatchRuntimeEventDao.class), usageFallback()).loadOutline(1L, 55L);

        assertEquals("OSS", outline.getSource());
        RuntimeTraceVO.Event terminal = outline.getEvents().get(0);
        assertEquals("dispatch.failed", terminal.getEventType());
        assertEquals("workflow routing preflight failed: qoder semantic inactivity timeout after 10m0s",
                terminal.getDetail().get("error"));
        Object history = terminal.getDetail().get("failureHistory");
        assertInstanceOf(java.util.Map.class, history);
        java.util.List<?> rounds = (java.util.List<?>) ((java.util.Map<?, ?>) history).get("rounds");
        assertEquals(2, rounds.size());
        java.util.Map<?, ?> firstRound = (java.util.Map<?, ?>) rounds.get(0);
        assertEquals("routing_preflight", firstRound.get("phase"));
        assertEquals("qoder turn failed: RESOURCE_LIMIT 10605 model_queued Queuing failed", firstRound.get("error"));
        java.util.List<?> diagnostics = (java.util.List<?>) firstRound.get("diagnostics");
        java.util.Map<?, ?> firstDiagnostic = (java.util.Map<?, ?>) diagnostics.get(0);
        assertEquals("10605", String.valueOf(firstDiagnostic.get("code")));
        assertEquals("model_queued", firstDiagnostic.get("subCode"));
        assertEquals("f203f510-c793-4e82-b64d-18c879abb08c", firstDiagnostic.get("requestId"));
        assertEquals("e0a61fb9-725f-4b21-b9ac-ce708c58c054", firstDiagnostic.get("serverRequestId"));
        assertEquals(2, firstDiagnostic.get("occurrences"));
        java.util.Map<?, ?> secondRound = (java.util.Map<?, ?>) rounds.get(1);
        assertTrue(String.valueOf(secondRound.get("error")).contains("timeout"));

        RuntimeTraceVO.Turn turn = outline.getSessions().get(0).getTurns().get(0);
        assertNull(turn.getPrompt());
        assertNull(turn.getSystemPrompt());
        assertNull(turn.getOutput());
    }

    @Test
    void invalidContextRefKeepsIllegalArgumentTypeAndRawDiagnosticAtBilingualBoundary() {
        RuntimeTraceArtifactService service = new RuntimeTraceArtifactService(mock(ArtifactDao.class), mock(ObjectStorage.class),
                mock(DispatchDao.class), mock(DispatchRuntimeEventDao.class), usageFallback());
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.loadContext(1L,44L,"../trace.json"));
        assertEquals("invalid context content ref", ex.getMessage());
        var previous = org.springframework.context.i18n.LocaleContextHolder.getLocaleContext();
        try {
            org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.US);
            var response = new com.aliyun.autowonder.common.web.GlobalExceptionHandler().handleIllegalArg(ex);
            assertEquals("The context content reference is invalid.", response.getMessage());
        } finally { org.springframework.context.i18n.LocaleContextHolder.setLocaleContext(previous); }
    }
}
