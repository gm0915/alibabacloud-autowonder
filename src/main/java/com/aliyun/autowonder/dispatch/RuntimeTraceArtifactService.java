package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.aiusage.DispatchAiUsageDO;
import com.aliyun.autowonder.artifact.ArtifactDO;
import com.aliyun.autowonder.artifact.ArtifactDao;
import com.aliyun.autowonder.common.error.KeyedIllegalArgumentException;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.dispatch.dto.RuntimeTraceVO;
import com.aliyun.autowonder.storage.ObjectStorage;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Service
public class RuntimeTraceArtifactService {

    private static final String TRACE_NAME = "observability/trace.json";
    private static final String CONTEXT_PREFIX = "context/files/";
    private static final int TRACE_CACHE_MAX_ENTRIES = 16;
    private static final long TRACE_CACHE_MAX_BYTES = 64L * 1024 * 1024;
    private static final long TRACE_CACHE_ENTRY_OVERHEAD = 8192L;

    private final ArtifactDao artifactDao;
    private final ObjectStorage storage;
    private final DispatchDao dispatchDao;
    private final DispatchRuntimeEventDao runtimeEventDao;
    private final RuntimeTraceUsageFallback usageFallback;
    private final RuntimeTraceParseCache<TraceSnapshot> traceCache = new RuntimeTraceParseCache<>(
            TRACE_CACHE_MAX_ENTRIES, TRACE_CACHE_MAX_BYTES, snapshot -> snapshot.weightBytes());

    public RuntimeTraceArtifactService(ArtifactDao artifactDao, ObjectStorage storage, DispatchDao dispatchDao,
                                       DispatchRuntimeEventDao runtimeEventDao,
                                       RuntimeTraceUsageFallback usageFallback) {
        this.artifactDao = artifactDao;
        this.storage = storage;
        this.dispatchDao = dispatchDao;
        this.runtimeEventDao = runtimeEventDao;
        this.usageFallback = usageFallback;
    }

    public RuntimeTraceVO loadOutline(long tenantId, long dispatchId) {
        return outlineView(tenantId, dispatchId,
                snapshot(tenantId, dispatchId, findArtifact(tenantId, dispatchId, TRACE_NAME)));
    }

    private RuntimeTraceVO outline(RuntimeTraceVO trace) {
        trace.setSource("OSS");
        for (RuntimeTraceVO.Session session : trace.getSessions()) {
            for (RuntimeTraceVO.Turn turn : session.getTurns()) {
                turn.setPrompt(null);
                turn.setSystemPrompt(null);
                turn.setOutput(null);
                stripObservationPayloads(turn.getObservations());
            }
        }
        return trace;
    }

    public RuntimeTraceVO loadOutlineIfPresent(long tenantId, long dispatchId) {
        DispatchDO dispatch = dispatchDao.findById(dispatchId);
        if (dispatch == null || !Long.valueOf(tenantId).equals(dispatch.getTenantId())) {
            throw new BizException(ErrorCode.DISPATCH_NOT_FOUND);
        }
        // A failed executor can upload its archive before this dispatch resumes elsewhere.
        if (!DispatchStatus.isTerminal(dispatch.getStatus()) && !DispatchStatus.PAUSED.equals(dispatch.getStatus())) {
            return null;
        }
        var failover = runtimeEventDao.findLatestByDispatchAndType(tenantId, dispatchId, "dispatch.executor_failover");
        String expected = failover == null ? null : dispatch.getExecutorId() + ":" + failover.getEventId();
        ArtifactDO artifact = findArtifactOrNull(tenantId, dispatchId, TRACE_NAME, expected);
        return artifact == null ? null : outlineView(tenantId, dispatchId, snapshot(tenantId, dispatchId, artifact));
    }

    public RuntimeTraceVO.Turn loadTurn(long tenantId, long dispatchId, String traceId) {
        TraceSnapshot snapshot = snapshot(tenantId, dispatchId, findArtifact(tenantId, dispatchId, TRACE_NAME));
        RuntimeTraceVO.Turn turn = snapshot.turns().get(traceId);
        if (turn == null) {
            throw new BizException(ErrorCode.ARTIFACT_NOT_FOUND);
        }
        RuntimeTraceVO.TokenUsage usage = attributedUsage(tenantId, dispatchId, snapshot, turn);
        return usage == null ? turn : copyForUsage(turn, usage);
    }

    public RuntimeTraceVO.Observation loadObservation(long tenantId, long dispatchId, String observationId) {
        TraceSnapshot snapshot = snapshot(tenantId, dispatchId, findArtifact(tenantId, dispatchId, TRACE_NAME));
        RuntimeTraceVO.Observation observation = snapshot.observations().get(observationId);
        if (observation == null) {
            throw new BizException(ErrorCode.ARTIFACT_NOT_FOUND);
        }
        RuntimeTraceVO.Turn owner = snapshot.observationTurns().get(observationId);
        RuntimeTraceVO.TokenUsage usage = attributedUsage(tenantId, dispatchId, snapshot, owner);
        if (usage == null || owner.getObservations().get(0) != observation) {
            return observation;
        }
        return copyForUsage(observation, usage);
    }

    public ContextContent loadContext(long tenantId, long dispatchId, String contentRef) {
        validateContentRef(contentRef);
        ArtifactDO artifact = findArtifact(tenantId, dispatchId, "observability/" + contentRef);
        byte[] bytes = storage.get(artifact.getOssRef());
        if (bytes == null) {
            throw new BizException(ErrorCode.ARTIFACT_NOT_FOUND);
        }
        return new ContextContent(contentRef, bytes);
    }

    private TraceSnapshot snapshot(long tenantId, long dispatchId, ArtifactDO artifact) {
        if (artifact.getOssRef() == null || artifact.getOssRef().isBlank()) {
            throw new BizException(ErrorCode.ARTIFACT_NOT_FOUND);
        }
        return traceCache.get(new RuntimeTraceParseCache.Key(tenantId, dispatchId, artifact.getOssRef()),
                () -> parseSnapshot(dispatchId, artifact));
    }

    private TraceSnapshot parseSnapshot(long dispatchId, ArtifactDO artifact) {
        byte[] bytes = storage.get(artifact.getOssRef());
        if (bytes == null) {
            throw new BizException(ErrorCode.ARTIFACT_NOT_FOUND);
        }
        RuntimeTraceVO trace = parseTrace(dispatchId, bytes);
        boolean qca = "qca".equals(trace.getProvider())
                || trace.getSessions().stream().anyMatch(session -> "qca".equals(session.getProvider()));
        RuntimeTraceVO.TokenUsage topUsage = trace.getTokenUsage();
        boolean usageFallbackRequired = !qca
                && topUsage != null && !topUsage.isAvailable();
        boolean nativeCreditsReconciliation = !qca
                && topUsage != null && topUsage.isAvailable()
                && RuntimeTraceUsageFallback.QODER_NATIVE_SOURCE.equals(topUsage.getSource());
        RuntimeTraceVO outline = outline(JSON.parseObject(JSON.toJSONString(trace), RuntimeTraceVO.class));
        Map<String, RuntimeTraceVO.Turn> turns = new LinkedHashMap<>();
        Map<String, RuntimeTraceVO.Observation> observations = new LinkedHashMap<>();
        Map<String, RuntimeTraceVO.Turn> observationTurns = new LinkedHashMap<>();
        Map<String, Integer> stepTurnCounts = new LinkedHashMap<>();
        for (RuntimeTraceVO.Session session : trace.getSessions()) {
            for (RuntimeTraceVO.Turn turn : session.getTurns()) {
                if (turn.getTraceId() != null) {
                    turns.putIfAbsent(turn.getTraceId(), turn);
                }
                if (turn.getTurnId() != null) {
                    turns.putIfAbsent(turn.getTurnId(), turn);
                }
                String stepId = turn.getStepId();
                if (stepId != null && !stepId.isBlank()) {
                    stepTurnCounts.merge(stepId, 1, Integer::sum);
                }
                indexObservations(observations, observationTurns, turn.getObservations(), turn);
            }
        }
        return new TraceSnapshot(outline, turns, observations, observationTurns, stepTurnCounts,
                usageFallbackRequired, nativeCreditsReconciliation,
                (long) bytes.length * 2 + TRACE_CACHE_ENTRY_OVERHEAD);
    }

    /**
     * Proxy usage stays a read-time overlay: the parsed artifact is cached as-is so a late
     * token-proxy report is visible on the next request instead of being frozen per artifact version.
     */
    private RuntimeTraceVO outlineView(long tenantId, long dispatchId, TraceSnapshot snapshot) {
        if (snapshot.nativeCreditsReconciliation()) {
            return nativeCreditsView(tenantId, dispatchId, snapshot.outline());
        }
        if (!snapshot.usageFallbackRequired()) {
            return snapshot.outline();
        }
        List<DispatchAiUsageDO> rows = usageFallback.rows(tenantId, dispatchId);
        if (rows.stream().noneMatch(Objects::nonNull)) {
            return snapshot.outline();
        }
        RuntimeTraceVO view = copyForUsage(snapshot.outline());
        usageFallback.apply(view, rows);
        return view;
    }

    private RuntimeTraceVO nativeCreditsView(long tenantId, long dispatchId, RuntimeTraceVO outline) {
        Double reconciled = RuntimeTraceUsageFallback.reconciledNativeCredits(outline.getTokenUsage(),
                usageFallback.dispatchTotal(tenantId, dispatchId));
        if (reconciled == null) {
            return outline;
        }
        return copyOutlineWithCredits(outline, reconciled);
    }

    private RuntimeTraceVO.TokenUsage attributedUsage(long tenantId, long dispatchId, TraceSnapshot snapshot,
                                                      RuntimeTraceVO.Turn turn) {
        if (!snapshot.usageFallbackRequired()) {
            return null;
        }
        // Same rule as RuntimeTraceUsageFallback: only a unique step mapping may own turn usage.
        String stepId = turn.getStepId();
        if (stepId == null || stepId.isBlank() || snapshot.stepTurnCounts().getOrDefault(stepId, 0) != 1) {
            return null;
        }
        if (RuntimeTraceUsageFallback.reportedUsage(turn) != null) {
            return null;
        }
        List<DispatchAiUsageDO> rows = usageFallback.rows(tenantId, dispatchId);
        return rows.isEmpty() ? null : usageFallback.usageByStep(rows).get(stepId);
    }

    private RuntimeTraceVO parseTrace(long dispatchId, byte[] bytes) {
        RuntimeTraceVO trace = JSON.parseObject(new String(bytes, StandardCharsets.UTF_8), RuntimeTraceVO.class);
        if (trace == null) {
            throw new BizException(ErrorCode.ARTIFACT_NOT_FOUND);
        }
        try {
            trace.setDispatchId(Long.valueOf(String.valueOf(trace.getDispatchId())));
        } catch (RuntimeException ignored) {
            trace.setDispatchId(dispatchId);
        }
        return trace;
    }

    private void indexObservations(Map<String, RuntimeTraceVO.Observation> index,
                                   Map<String, RuntimeTraceVO.Turn> owners,
                                   List<RuntimeTraceVO.Observation> observations,
                                   RuntimeTraceVO.Turn turn) {
        if (observations == null) {
            return;
        }
        for (RuntimeTraceVO.Observation observation : observations) {
            if (observation.getObservationId() != null) {
                index.putIfAbsent(observation.getObservationId(), observation);
                owners.putIfAbsent(observation.getObservationId(), turn);
            }
            indexObservations(index, owners, observation.getChildren(), turn);
        }
    }

    private ArtifactDO findArtifact(long tenantId, long dispatchId, String logicalName) {
        ArtifactDO artifact = findArtifactOrNull(tenantId, dispatchId, logicalName);
        if (artifact != null) {
            return artifact;
        }
        throw new BizException(ErrorCode.ARTIFACT_NOT_FOUND);
    }

    private ArtifactDO findArtifactOrNull(long tenantId, long dispatchId, String logicalName) {
        return findArtifactOrNull(tenantId, dispatchId, logicalName, null);
    }

    private ArtifactDO findArtifactOrNull(long tenantId, long dispatchId, String logicalName, String archiveIdentity) {
        List<ArtifactDO> artifacts = artifactDao.listByDispatch(tenantId, dispatchId);
        for (ArtifactDO artifact : artifacts) {
            String name = artifact.getName();
            if (logicalName.equals(name) || (name != null && name.endsWith("/" + logicalName))) {
                if (archiveIdentity != null) {
                    try {
                        var metadata = JSON.parseObject(artifact.getMetaJson());
                        if (metadata == null || !archiveIdentity.equals(metadata.getString("runtimeArchiveIdentity"))) continue;
                    } catch (RuntimeException invalidMetadata) {
                        continue;
                    }
                }
                return artifact;
            }
        }
        return null;
    }

    private void stripObservationPayloads(List<RuntimeTraceVO.Observation> observations) {
        if (observations == null) {
            return;
        }
        for (RuntimeTraceVO.Observation observation : observations) {
            observation.setInput(null);
            observation.setOutput(null);
            observation.setError(null);
            stripObservationPayloads(observation.getChildren());
        }
    }

    private void validateContentRef(String contentRef) {
        if (contentRef == null || !contentRef.startsWith(CONTEXT_PREFIX)
                || contentRef.startsWith("/") || contentRef.contains("\\") || contentRef.contains("..")) {
            throw new KeyedIllegalArgumentException("dispatch.context_ref.invalid", new Object[0], "invalid context content ref");
        }
    }

    private static RuntimeTraceVO copyForUsage(RuntimeTraceVO source) {
        RuntimeTraceVO copy = copyTraceShell(source);
        List<RuntimeTraceVO.Session> sessions = new ArrayList<>();
        for (RuntimeTraceVO.Session session : source.getSessions()) {
            sessions.add(copyForUsage(session));
        }
        copy.setSessions(sessions);
        return copy;
    }

    private static RuntimeTraceVO copyTraceShell(RuntimeTraceVO source) {
        RuntimeTraceVO copy = new RuntimeTraceVO();
        copy.setSchemaVersion(source.getSchemaVersion());
        copy.setSource(source.getSource());
        copy.setDispatchId(source.getDispatchId());
        copy.setRuntimeId(source.getRuntimeId());
        copy.setProvider(source.getProvider());
        copy.setChanged(source.isChanged());
        copy.setLastSeq(source.getLastSeq());
        copy.setNextBeforeId(source.getNextBeforeId());
        copy.setTokenUsage(copyUsage(source.getTokenUsage()));
        copy.setDispatchTokenUsage(copyUsage(source.getDispatchTokenUsage()));
        copy.setEvents(source.getEvents());
        return copy;
    }

    private static RuntimeTraceVO copyOutlineWithCredits(RuntimeTraceVO source, double credits) {
        RuntimeTraceVO copy = copyTraceShell(source);
        copy.setSessions(source.getSessions());
        copy.getTokenUsage().setCredits(credits);
        return copy;
    }

    private static RuntimeTraceVO.Session copyForUsage(RuntimeTraceVO.Session source) {
        RuntimeTraceVO.Session copy = new RuntimeTraceVO.Session();
        copy.setSessionId(source.getSessionId());
        copy.setParentSessionId(source.getParentSessionId());
        copy.setProvider(source.getProvider());
        copy.setStatus(source.getStatus());
        copy.setStartedAt(source.getStartedAt());
        copy.setEndedAt(source.getEndedAt());
        copy.setDurationMs(source.getDurationMs());
        copy.setTokenUsage(copyUsage(source.getTokenUsage()));
        copy.setEventIds(source.getEventIds());
        copy.setBoundaries(source.getBoundaries());
        copy.setQca(source.getQca());
        List<RuntimeTraceVO.Turn> turns = new ArrayList<>();
        for (RuntimeTraceVO.Turn turn : source.getTurns()) {
            turns.add(copyForUsage(turn));
        }
        copy.setTurns(turns);
        return copy;
    }

    private static RuntimeTraceVO.Turn copyForUsage(RuntimeTraceVO.Turn source) {
        RuntimeTraceVO.Turn copy = new RuntimeTraceVO.Turn();
        copy.setTraceId(source.getTraceId());
        copy.setTurnId(source.getTurnId());
        copy.setStepId(source.getStepId());
        copy.setStepName(source.getStepName());
        copy.setStatus(source.getStatus());
        copy.setStartedAt(source.getStartedAt());
        copy.setEndedAt(source.getEndedAt());
        copy.setDurationMs(source.getDurationMs());
        copy.setPrompt(source.getPrompt());
        copy.setSystemPrompt(source.getSystemPrompt());
        copy.setOutput(source.getOutput());
        copy.setProviderCoverage(source.getProviderCoverage());
        copy.setTokenUsage(copyUsage(source.getTokenUsage()));
        copy.setUsage(copyUsage(source.getUsage()));
        copy.setContextFiles(source.getContextFiles());
        copy.setEventIds(source.getEventIds());
        copy.setSpans(source.getSpans());
        List<RuntimeTraceVO.Observation> observations = new ArrayList<>();
        if (source.getObservations() != null) {
            for (int i = 0; i < source.getObservations().size(); i++) {
                RuntimeTraceVO.Observation observation = source.getObservations().get(i);
                observations.add(i == 0 ? copyForUsage(observation) : observation);
            }
        }
        copy.setObservations(observations);
        return copy;
    }

    private static RuntimeTraceVO.Turn copyForUsage(RuntimeTraceVO.Turn source, RuntimeTraceVO.TokenUsage usage) {
        RuntimeTraceVO.Turn copy = copyForUsage(source);
        copy.setTokenUsage(usage);
        copy.setUsage(usage);
        if (!copy.getObservations().isEmpty()) {
            copy.getObservations().get(0).setUsage(usage);
        }
        return copy;
    }

    private static RuntimeTraceVO.Observation copyForUsage(RuntimeTraceVO.Observation source) {
        RuntimeTraceVO.Observation copy = new RuntimeTraceVO.Observation();
        copy.setObservationId(source.getObservationId());
        copy.setParentObservationId(source.getParentObservationId());
        copy.setType(source.getType());
        copy.setName(source.getName());
        copy.setStatus(source.getStatus());
        copy.setStartedAt(source.getStartedAt());
        copy.setEndedAt(source.getEndedAt());
        copy.setDurationMs(source.getDurationMs());
        copy.setModel(source.getModel());
        copy.setInput(source.getInput());
        copy.setOutput(source.getOutput());
        copy.setError(source.getError());
        copy.setOrphan(source.isOrphan());
        copy.setUsage(copyUsage(source.getUsage()));
        copy.setChildren(source.getChildren());
        copy.setQca(source.getQca());
        return copy;
    }

    private static RuntimeTraceVO.Observation copyForUsage(RuntimeTraceVO.Observation source,
                                                           RuntimeTraceVO.TokenUsage usage) {
        RuntimeTraceVO.Observation copy = copyForUsage(source);
        copy.setUsage(usage);
        return copy;
    }

    private static RuntimeTraceVO.TokenUsage copyUsage(RuntimeTraceVO.TokenUsage source) {
        if (source == null) {
            return null;
        }
        RuntimeTraceVO.TokenUsage copy = new RuntimeTraceVO.TokenUsage();
        copy.setAvailable(source.isAvailable());
        copy.setAvailability(source.getAvailability());
        copy.setSource(source.getSource());
        copy.setCredits(source.getCredits());
        copy.setInputTokens(source.getInputTokens());
        copy.setOutputTokens(source.getOutputTokens());
        copy.setReasoningTokens(source.getReasoningTokens());
        copy.setCacheReadTokens(source.getCacheReadTokens());
        copy.setCacheWriteTokens(source.getCacheWriteTokens());
        copy.setTotalTokens(source.getTotalTokens());
        return copy;
    }

    private record TraceSnapshot(RuntimeTraceVO outline, Map<String, RuntimeTraceVO.Turn> turns,
                                 Map<String, RuntimeTraceVO.Observation> observations,
                                 Map<String, RuntimeTraceVO.Turn> observationTurns,
                                 Map<String, Integer> stepTurnCounts, boolean usageFallbackRequired,
                                 boolean nativeCreditsReconciliation, long weightBytes) {
    }

    public record ContextContent(String contentRef, byte[] bytes) {
    }
}
