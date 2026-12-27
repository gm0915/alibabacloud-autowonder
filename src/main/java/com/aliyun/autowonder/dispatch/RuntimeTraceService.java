package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.json.JSONArray;
import com.aliyun.autowonder.json.JSONObject;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.common.i18n.SystemMessages;
import com.aliyun.autowonder.dispatch.dto.RuntimeActivityTimelineVO;
import com.aliyun.autowonder.dispatch.dto.RuntimeTraceVO;
import com.aliyun.autowonder.runtimeinstance.ManagedCompatibilityGate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.DoubleSummaryStatistics;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

@Service
@Transactional(readOnly = true)
public class RuntimeTraceService {

    static final int PAGE_ROWS = 200;
    static final long PAGE_BYTES = 1024L * 1024;
    private final DispatchDao dispatchDao;
    private final DispatchRuntimeEventDao eventDao;
    private final RuntimeTraceUsageFallback usageFallback;
    private final ManagedCompatibilityGate compatibilityGate;

    public RuntimeTraceService(DispatchDao dispatchDao, DispatchRuntimeEventDao eventDao,
                               RuntimeTraceUsageFallback usageFallback, ManagedCompatibilityGate compatibilityGate) {
        this.dispatchDao = dispatchDao;
        this.eventDao = eventDao;
        this.usageFallback = usageFallback;
        this.compatibilityGate = compatibilityGate;
    }

    public RuntimeTraceVO get(long tenantId, long dispatchId) {
        return get(tenantId, dispatchId, null);
    }

    /** A bounded log window in arrival order; executor seq may restart after failover. */
    public RuntimeTraceVO getLogWindow(long tenantId, long dispatchId, Long afterSeq, Long beforeId) {
        return readTrace(tenantId, dispatchId, afterSeq, beforeId, false);
    }

    public RuntimeTraceVO get(long tenantId, long dispatchId, Long afterSeq) {
        return get(tenantId, dispatchId, afterSeq, null);
    }

    public RuntimeTraceVO get(long tenantId, long dispatchId, Long afterSeq, Long beforeId) {
        return readTrace(tenantId, dispatchId, afterSeq, beforeId, true);
    }

    private void requireDispatch(long tenantId, long dispatchId) {
        DispatchDO dispatch = dispatchDao.findById(dispatchId);
        if (dispatch == null || dispatch.getTenantId() == null || dispatch.getTenantId() != tenantId) {
            throw new BizException(ErrorCode.DISPATCH_NOT_FOUND);
        }
    }

    private boolean admittedQcaDispatch(long tenantId, long dispatchId) {
        try {
            compatibilityGate.requireSchemaAndProtocol();
        } catch (ManagedCompatibilityGate.Unavailable unavailable) {
            return false;
        }
        return Boolean.TRUE.equals(eventDao.isQcaDispatch(tenantId, dispatchId));
    }

    private Long nextBeforeId(List<DispatchRuntimeEventDO> sources) {
        return sources.isEmpty() || sources.get(0).getOlderId() == null ? null : sources.get(0).getId();
    }

    private RuntimeTraceVO readTrace(long tenantId, long dispatchId, Long afterSeq, Long beforeId, boolean projectSessions) {
        requireDispatch(tenantId, dispatchId);
        RuntimeTraceVO trace = new RuntimeTraceVO();
        trace.setDispatchId(dispatchId);
        if (afterSeq != null && beforeId == null) {
            Long latest = eventDao.latestArrivalId(tenantId, dispatchId);
            if (latest == null || latest <= afterSeq) {
                trace.setLastSeq(latest == null ? 0L : latest);
                trace.setChanged(false);
                return trace;
            }
        }
        List<DispatchRuntimeEventDO> sources = eventDao.listTracePage(tenantId, dispatchId, beforeId, PAGE_ROWS, PAGE_BYTES);
        if (beforeId == null) {
            trace.setLastSeq(sources.isEmpty() ? 0L : sources.get(sources.size() - 1).getId());
        } else {
            Long head = eventDao.latestArrivalId(tenantId, dispatchId);
            trace.setLastSeq(head == null ? 0L : head);
        }
        trace.setNextBeforeId(nextBeforeId(sources));
        if (!projectSessions) {
            for (DispatchRuntimeEventDO source : sources) trace.getEvents().add(toEvent(tenantId, dispatchId, source));
            return trace;
        }

        Map<String, RuntimeTraceVO.Session> sessions = new LinkedHashMap<>();
        Map<String, RuntimeTraceVO.Turn> turns = new LinkedHashMap<>();
        Map<String, RuntimeTraceVO.Span> spans = new LinkedHashMap<>();
        Map<String, Instant> sessionFirstEvent = new LinkedHashMap<>();
        Map<String, Instant> sessionLastEvent = new LinkedHashMap<>();
        QcaProjection qca = new QcaProjection();
        boolean hasQcaEvents = admittedQcaDispatch(tenantId, dispatchId);
        String currentStepId = null;
        String currentStepName = null;
        for (DispatchRuntimeEventDO source : sources) {
            Map<String, Object> detail = traceDetail(tenantId, dispatchId, source);
            hasQcaEvents |= "qca".equals(detail.get("provider"));
            RuntimeTraceVO.Event event = toEvent(source, detail);
            trace.getEvents().add(event);
            String eventType = source.getEventType() == null ? "" : source.getEventType();
            if ("step.started".equals(eventType)) {
                currentStepId = first(text(event.getDetail(), "stepId"), source.getStepKey());
                currentStepName = first(text(event.getDetail(), "stepName"), source.getStepName());
            }
            if (trace.getRuntimeId() == null) {
                trace.setRuntimeId(text(event.getDetail(), "runtimeId"));
            }
            if (trace.getProvider() == null) {
                trace.setProvider(text(event.getDetail(), "provider"));
            }
            String sessionId = text(event.getDetail(), "sessionId");
            if (sessionId == null) {
                continue;
            }
            if (source.getEventTime() != null) {
                Instant eventTime = source.getEventTime().toInstant();
                sessionFirstEvent.merge(sessionId, eventTime, (left, right) -> left.isBefore(right) ? left : right);
                sessionLastEvent.merge(sessionId, eventTime, (left, right) -> left.isAfter(right) ? left : right);
            }
            RuntimeTraceVO.Session session = sessions.computeIfAbsent(sessionId, key -> {
                RuntimeTraceVO.Session created = new RuntimeTraceVO.Session();
                created.setSessionId(key);
                String parentSessionId = text(event.getDetail(), "parentSessionId");
                created.setParentSessionId(key.equals(parentSessionId) ? null : parentSessionId);
                created.setStatus("RUNNING");
                trace.getSessions().add(created);
                return created;
            });
            session.getEventIds().add(source.getEventId());
            applySessionLifecycle(session, eventType, event);

            String turnId = text(event.getDetail(), "turnId");
            if (turnId == null) {
                continue;
            }
            String stepId = currentStepId;
            String stepName = currentStepName;
            RuntimeTraceVO.Turn turn = turns.computeIfAbsent(sessionId + "\u0000" + turnId, key -> {
                RuntimeTraceVO.Turn created = new RuntimeTraceVO.Turn();
                created.setTurnId(turnId);
                created.setStepId(stepId);
                created.setStepName(stepName);
                created.setStatus("RUNNING");
                session.getTurns().add(created);
                return created;
            });
            turn.getEventIds().add(source.getEventId());
            applyTurnLifecycle(turn, eventType, event);
            if (source.getOmittedPayloadBytes() != null && "qca".equals(detail.get("provider"))) {
                continue;
            }
            if (qca.accept(session, turn, event, detail)) {
                continue;
            }

            String kind = spanKind(eventType, event.getDetail());
            String spanId = text(event.getDetail(), "spanId");
            if (kind == null || spanId == null) {
                continue;
            }
            RuntimeTraceVO.Span span = spans.computeIfAbsent(
                    sessionId + "\u0000" + turnId + "\u0000" + kind + "\u0000" + spanId, key -> {
                        RuntimeTraceVO.Span created = new RuntimeTraceVO.Span();
                        created.setSpanId(spanId);
                        created.setParentSpanId(text(event.getDetail(), "parentSpanId"));
                        created.setKind(kind);
                        created.setStatus("RUNNING");
                        turn.getSpans().add(created);
                        return created;
                    });
            span.getEventIds().add(source.getEventId());
            applySpan(span, eventType, event);
            // The existing dispatch fallback accounts for proxy rows once, including late reports.
            if ("llm.usage".equals(eventType) && source.getOmittedPayloadBytes() == null
                    && !RuntimeTraceUsageFallback.TOKEN_PROXY_SOURCE.equals(event.getDetail().get("source"))) {
                addUsage(span.getTokenUsage(), event.getDetail());
                addUsage(turn.getTokenUsage(), event.getDetail());
            }
        }
        qca.finish();
        for (RuntimeTraceVO.Session session : trace.getSessions()) {
            for (RuntimeTraceVO.Turn turn : session.getTurns()) {
                addUsage(session.getTokenUsage(), turn.getTokenUsage());
            }
            Instant firstEvent = sessionFirstEvent.get(session.getSessionId());
            Instant lastEvent = sessionLastEvent.get(session.getSessionId());
            if (firstEvent != null && lastEvent != null) {
                session.setDurationMs(Math.max(0L, Duration.between(firstEvent, lastEvent).toMillis()));
            }
            addUsage(trace.getTokenUsage(), session.getTokenUsage());
        }
        qca.rollUpCredits(trace);
        // Native proxy usage cannot prove credits for an unavailable QCA trace.
        if (!hasQcaEvents) {
            // Dispatch accounting cannot be attributed to an individual page or truncated turn.
            if (beforeId == null && trace.getNextBeforeId() == null
                    && sources.stream().noneMatch(source -> source.getOmittedPayloadBytes() != null)) {
                usageFallback.apply(tenantId, dispatchId, trace);
            } else {
                trace.setDispatchTokenUsage(usageFallback.dispatchTotal(tenantId, dispatchId));
            }
        }
        return trace;
    }

    public RuntimeActivityTimelineVO getActivities(long tenantId, long dispatchId) {
        return getActivities(tenantId, dispatchId, null);
    }

    public RuntimeActivityTimelineVO getActivities(long tenantId, long dispatchId, Long beforeId) {
        requireDispatch(tenantId, dispatchId);
        List<DispatchRuntimeEventDO> sources = eventDao.listTracePage(tenantId, dispatchId, beforeId, PAGE_ROWS, PAGE_BYTES);
        RuntimeActivityTimelineVO timeline = new RuntimeActivityTimelineVO();
        timeline.setDispatchId(dispatchId);
        timeline.setNextBeforeId(nextBeforeId(sources));

        RuntimeActivityTimelineVO.Activity pendingMessage = null;
        String pendingSessionId = null;
        String pendingTurnId = null;
        String pendingSpanId = null;
        for (DispatchRuntimeEventDO source : sources) {
            String eventType = source.getEventType() == null ? "" : source.getEventType();
            if (source.getOmittedPayloadBytes() != null) {
                timeline.getOmittedPayloadEventIds().add(source.getId());
                if (hasError(source, eventType)) {
                    String error = activityText(source.getError());
                    if (error == null) error = SystemMessages.render("dispatch.activity.omitted_failure",
                            new Object[]{source.getOmittedPayloadBytes()}, "失败事件的正文超过大小上限，已省略。");
                    timeline.getActivities().add(activityOf(source, "ERROR", error));
                }
                pendingMessage = null;
                continue;
            }
            Map<String, Object> detail = detailOf(source);
            if (hasError(source, eventType)) {
                pendingMessage = null;
                String content = errorContentOf(source, detail);
                if (content != null) {
                    timeline.getActivities().add(activityOf(source, "ERROR", content));
                }
                continue;
            }
            if ("runtime.warning".equals(eventType)) {
                pendingMessage = null;
                String content = warningContentOf(source, detail);
                if (content != null) {
                    timeline.getActivities().add(activityOf(source, "WARN", content));
                }
                continue;
            }
            if ("agent.message".equals(eventType)) {
                String sessionId = textual(detail, "sessionId");
                String turnId = textual(detail, "turnId");
                String spanId = textual(detail, "spanId");
                boolean completeStream = sessionId != null && turnId != null && spanId != null;
                boolean matchesPendingStream = pendingMessage != null
                        && java.util.Objects.equals(pendingSessionId, sessionId)
                        && java.util.Objects.equals(pendingTurnId, turnId)
                        && java.util.Objects.equals(pendingSpanId, spanId);
                String content = first(activityText(detail.get("content")), activityText(source.getMessage()));
                if (content == null) {
                    if (!completeStream || !matchesPendingStream) {
                        pendingMessage = null;
                    }
                    continue;
                }
                if (completeStream && matchesPendingStream) {
                    pendingMessage.setContent(pendingMessage.getContent() + content);
                    continue;
                }
                pendingMessage = activityOf(source, "INFO", content);
                timeline.getActivities().add(pendingMessage);
                pendingSessionId = sessionId;
                pendingTurnId = turnId;
                pendingSpanId = spanId;
                continue;
            }

            pendingMessage = null;
        }
        return timeline;
    }

    private static RuntimeActivityTimelineVO.Activity activityOf(DispatchRuntimeEventDO source, String level,
                                                                  String content) {
        RuntimeActivityTimelineVO.Activity activity = new RuntimeActivityTimelineVO.Activity();
        activity.setEventId(source.getEventId());
        activity.setSeq(source.getId());
        activity.setEventTime(eventTimeOf(source));
        activity.setEventType(source.getEventType());
        activity.setLevel(level);
        activity.setContent(content);
        return activity;
    }

    private static boolean hasError(DispatchRuntimeEventDO source, String eventType) {
        return eventType.endsWith(".failed") || activityText(source.getError()) != null;
    }

    private static String errorContentOf(DispatchRuntimeEventDO source, Map<String, Object> detail) {
        return first(activityText(source.getError()), activityText(detail.get("reason")),
                activityText(detail.get("error")), activityText(source.getMessage()),
                activityText(detail.get("message")));
    }

    private static String warningContentOf(DispatchRuntimeEventDO source, Map<String, Object> detail) {
        return first(activityText(detail.get("message")), activityText(detail.get("content")),
                activityText(source.getMessage()), activityText(detail.get("reason")));
    }

    private RuntimeTraceVO.Event toEvent(long tenantId, long dispatchId, DispatchRuntimeEventDO source) {
        return toEvent(source, traceDetail(tenantId, dispatchId, source));
    }

    private static RuntimeTraceVO.Event toEvent(DispatchRuntimeEventDO source, Map<String, Object> detail) {
        RuntimeTraceVO.Event event = new RuntimeTraceVO.Event();
        event.setEventId(source.getEventId());
        event.setSeq(source.getId());
        event.setEventType(source.getEventType());
        event.setEventTime(source.getEventTime() == null ? null : source.getEventTime().toInstant().toString());
        event.setDetail(QcaProjection.eventDetail(source.getEventType(), detail));
        return event;
    }

    private Map<String, Object> traceDetail(long tenantId, long dispatchId, DispatchRuntimeEventDO source) {
        if (source.getOmittedPayloadBytes() == null) {
            return detailOf(source);
        }
        // At most one oversized row fits a page. Read only its bounded routing fields in the same snapshot.
        String routing = eventDao.selectOmittedTraceRouting(tenantId, dispatchId, source.getId());
        Map<String, Object> detail = new LinkedHashMap<>();
        if (routing != null) JSON.parseObject(routing).forEach((key, value) -> {
            if (value != null) detail.put(key, value);
        });
        String error = activityText(source.getError());
        if (error != null && text(detail, "reason") == null) detail.put("reason", error);
        detail.put("truncated", true);
        detail.put("originalPayloadBytes", source.getOmittedPayloadBytes());
        return detail;
    }

    private static String eventTimeOf(DispatchRuntimeEventDO source) {
        if (source.getEventTime() != null) {
            return source.getEventTime().toInstant().toString();
        }
        return source.getGmtCreate() == null ? null : source.getGmtCreate().toInstant().toString();
    }

    private static Map<String, Object> detailOf(DispatchRuntimeEventDO source) {
        JSONObject parsed = null;
        try {
            parsed = source.getDetailJson() == null ? null : JSON.parseObject(source.getDetailJson());
        } catch (RuntimeException ignored) {
            // A malformed optional detail must not hide the rest of a dispatch trace or activity timeline.
        }
        return parsed == null ? new LinkedHashMap<>() : new LinkedHashMap<>(parsed);
    }

    private static void applySessionLifecycle(RuntimeTraceVO.Session session, String type,
                                              RuntimeTraceVO.Event event) {
        String kind = switch (type) {
            case "session.started" -> "STARTED";
            case "session.resumed" -> "RESUMED";
            case "session.forked" -> "FORKED";
            case "session.interrupted" -> "INTERRUPTED";
            case "session.completed" -> "COMPLETED";
            case "session.failed" -> "FAILED";
            case "session.cancelled" -> "CANCELLED";
            default -> null;
        };
        if (kind == null) {
            return;
        }
        RuntimeTraceVO.Boundary boundary = new RuntimeTraceVO.Boundary();
        boundary.setEventId(event.getEventId());
        boundary.setKind(kind);
        boundary.setEventTime(event.getEventTime());
        boundary.setLabel(boundaryLabel(kind, event.getDetail()));
        session.getBoundaries().add(boundary);
        if (session.getStartedAt() == null && ("STARTED".equals(kind) || "RESUMED".equals(kind) || "FORKED".equals(kind))) {
            session.setStartedAt(event.getEventTime());
        }
        session.setStatus(switch (kind) {
            case "INTERRUPTED", "COMPLETED", "FAILED", "CANCELLED" -> kind;
            default -> "RUNNING";
        });
        if ("INTERRUPTED".equals(kind) || "COMPLETED".equals(kind)
                || "FAILED".equals(kind) || "CANCELLED".equals(kind)) {
            session.setEndedAt(event.getEventTime());
        }
    }

    private static String boundaryLabel(String kind, Map<String, Object> detail) {
        String reason = text(detail, "reason");
        String checkpoint = text(detail, "checkpointSeq");
        if (reason != null && checkpoint != null) {
            return kind + " · " + reason + " · checkpoint #" + checkpoint;
        }
        return reason == null ? kind : kind + " · " + reason;
    }

    private static void applyTurnLifecycle(RuntimeTraceVO.Turn turn, String type,
                                           RuntimeTraceVO.Event event) {
        if ("turn.started".equals(type)) {
            turn.setStartedAt(event.getEventTime());
            turn.setStatus("RUNNING");
            turn.setPrompt(first(text(event.getDetail(), "prompt"), turn.getPrompt()));
            turn.setSystemPrompt(first(text(event.getDetail(), "systemPrompt"), turn.getSystemPrompt()));
            return;
        }
        String status = switch (type) {
            case "turn.completed" -> "COMPLETED";
            case "turn.failed" -> "FAILED";
            case "turn.interrupted" -> "INTERRUPTED";
            default -> null;
        };
        if (status == null) {
            return;
        }
        turn.setStatus(status);
        turn.setEndedAt(event.getEventTime());
        turn.setDurationMs(duration(event.getDetail(), turn.getStartedAt(), event.getEventTime()));
    }

    private static void applySpan(RuntimeTraceVO.Span span, String type, RuntimeTraceVO.Event event) {
        Map<String, Object> detail = event.getDetail();
        String nextName = first(skillName(detail), text(detail, "tool"), text(detail, "model"), text(detail, "name"));
        if ("SKILL".equals(span.getKind()) && "skill".equalsIgnoreCase(nextName) && span.getName() != null) {
            nextName = span.getName();
        }
        span.setName(first(nextName, span.getName(), span.getKind()));
        span.setModel(first(text(detail, "model"), span.getModel()));
        span.setInputSummary(first(text(detail, "inputSummary"), span.getInputSummary()));
        span.setOutputSummary(first(text(detail, "outputSummary"), text(detail, "contentSummary"), span.getOutputSummary()));
        if (detail.containsKey("input")) {
            span.setInput(detail.get("input"));
        }
        span.setOutput(first(text(detail, "output"), span.getOutput()));
        String content = text(detail, "content");
        if (content != null && "agent.message".equals(type)) {
            span.setContent((span.getContent() == null ? "" : span.getContent()) + content);
        } else {
            span.setContent(first(content, span.getContent()));
        }
        span.setErrorCategory(first(text(detail, "errorCategory"), span.getErrorCategory()));
        if (isSpanStart(type)) {
            if (span.getStartedAt() == null) {
                span.setStartedAt(event.getEventTime());
            }
            span.setStatus(isInstantSpan(type) ? "COMPLETED" : "RUNNING");
        }
        if (isSpanEnd(type)) {
            span.setEndedAt(event.getEventTime());
            span.setDurationMs(duration(detail, span.getStartedAt(), event.getEventTime()));
            span.setStatus(!type.endsWith(".failed") && isSuccessful(detail) ? "COMPLETED" : "FAILED");
        }
    }

    private static String spanKind(String type, Map<String, Object> detail) {
        if (type.startsWith("llm.thinking_")) return "THINKING";
        // Qoder ACP exposes a provider-turn envelope, not exact internal model
        // request boundaries. Calling this an LLM call would overstate coverage.
        if (type.startsWith("llm.")) return "PROVIDER";
        if (type.startsWith("bash.")) return "BASH";
        if (type.startsWith("cli.")) return "CLI";
        if (type.startsWith("mcp.")) return "MCP";
        if (type.startsWith("agent.tool_") && "skill".equalsIgnoreCase(text(detail, "tool"))) return "SKILL";
        if (type.startsWith("agent.tool_")) return "TOOL";
        if (type.equals("agent.message") && Boolean.TRUE.equals(detail.get("providerEvent"))) return "PROVIDER";
        if (type.startsWith("skill.")) return "SKILL";
        if (type.startsWith("guidance.")) return "GUIDANCE";
        if (type.startsWith("artifact.")) return "ARTIFACT";
        return null;
    }

    private static String skillName(Map<String, Object> detail) {
        Object input = detail.get("input");
        if (!(input instanceof Map<?, ?> values)) {
            return null;
        }
        Object value = values.get("skill");
        return value == null ? null : String.valueOf(value);
    }

    private static boolean isSpanStart(String type) {
        return type.endsWith(".started") || type.endsWith(".call") || type.endsWith(".tool_use")
                || type.endsWith(".loaded") || type.endsWith(".invoked") || type.endsWith(".received");
    }

    private static boolean isInstantSpan(String type) {
        return type.endsWith(".loaded") || type.endsWith(".invoked") || type.endsWith(".received")
                || type.startsWith("artifact.");
    }

    private static boolean isSpanEnd(String type) {
        return type.endsWith(".completed") || type.endsWith(".failed") || type.endsWith(".result")
                || type.endsWith(".tool_result") || type.endsWith(".applied");
    }

    private static boolean isSuccessful(Map<String, Object> detail) {
        String value = text(detail, "status");
        if (value == null) {
            return text(detail, "errorCategory") == null;
        }
        String normalized = value.toLowerCase(Locale.ROOT);
        return normalized.equals("ok") || normalized.equals("success") || normalized.equals("succeeded")
                || normalized.equals("completed") || normalized.equals("0");
    }

    private static Long duration(Map<String, Object> detail, String startedAt, String endedAt) {
        Long explicit = longValue(detail.get("durationMs"));
        if (explicit != null) {
            return explicit;
        }
        if (startedAt == null || endedAt == null) {
            return null;
        }
        try {
            return Math.max(0L, Duration.between(Instant.parse(startedAt), Instant.parse(endedAt)).toMillis());
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static void addUsage(RuntimeTraceVO.TokenUsage target, Map<String, Object> detail) {
        target.setAvailable(true);
        target.setAvailability("AVAILABLE");
        if (addCredits(target, detail.get("credits"))
                && RuntimeTraceUsageFallback.QODER_NATIVE_SOURCE.equals(detail.get("source"))) {
            target.setSource(RuntimeTraceUsageFallback.QODER_NATIVE_SOURCE);
        }
        target.setInputTokens(target.getInputTokens() + value(detail, "inputTokens"));
        target.setOutputTokens(target.getOutputTokens() + value(detail, "outputTokens"));
        target.setReasoningTokens(target.getReasoningTokens() + value(detail, "reasoningTokens"));
        target.setCacheReadTokens(target.getCacheReadTokens() + value(detail, "cacheReadTokens"));
        target.setCacheWriteTokens(target.getCacheWriteTokens() + value(detail, "cacheWriteTokens"));
        target.setTotalTokens(target.getInputTokens() + target.getOutputTokens());
    }

    private static void addUsage(RuntimeTraceVO.TokenUsage target, RuntimeTraceVO.TokenUsage source) {
        if (!source.isAvailable()) {
            return;
        }
        target.setAvailable(true);
        target.setAvailability("AVAILABLE");
        addCredits(target, source.getCredits());
        if (RuntimeTraceUsageFallback.QODER_NATIVE_SOURCE.equals(source.getSource())) {
            target.setSource(RuntimeTraceUsageFallback.QODER_NATIVE_SOURCE);
        }
        target.setInputTokens(target.getInputTokens() + source.getInputTokens());
        target.setOutputTokens(target.getOutputTokens() + source.getOutputTokens());
        target.setReasoningTokens(target.getReasoningTokens() + source.getReasoningTokens());
        target.setCacheReadTokens(target.getCacheReadTokens() + source.getCacheReadTokens());
        target.setCacheWriteTokens(target.getCacheWriteTokens() + source.getCacheWriteTokens());
        target.setTotalTokens(target.getInputTokens() + target.getOutputTokens());
    }

    private static boolean addCredits(RuntimeTraceVO.TokenUsage target, Object raw) {
        if (!(raw instanceof Number number)) return false;
        double credits = number.doubleValue();
        if (!Double.isFinite(credits) || credits < 0) return false;
        double total = (target.getCredits() == null ? 0 : target.getCredits()) + credits;
        if (!Double.isFinite(total)) return false;
        target.setCredits(total);
        return true;
    }

    private static long value(Map<String, Object> detail, String key) {
        Long value = longValue(detail.get(key));
        return value == null ? 0L : value;
    }

    private static Long longValue(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value == null) {
            return null;
        }
        try {
            return Long.parseLong(value.toString());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static String textual(Map<String, Object> detail, String key) {
        Object value = detail.get(key);
        return value instanceof String && !((String) value).isBlank() ? (String) value : null;
    }

    private static String activityText(Object value) {
        if (!(value instanceof String text) || text.isBlank()) {
            return null;
        }
        try {
            Object parsed = JSON.parse(text);
            if (parsed instanceof JSONObject || parsed instanceof JSONArray) {
                return null;
            }
        } catch (RuntimeException ignored) {
            // Plain text is not necessarily JSON and remains safe to show in an activity.
        }
        return text;
    }

    private static String text(Map<String, Object> detail, String key) {
        Object value = detail.get(key);
        return value == null || value.toString().isBlank() ? null : value.toString();
    }

    private static String first(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    /** The QCA v1 projection is separate from the legacy live span fold. */
    private static final class QcaProjection {
        private static final String SCHEMA = "qca-observation/v1";
        private static final String MODEL_REQUEST = "MODEL_REQUEST";
        private static final String CUSTOM_TOOL = "CUSTOM_TOOL";
        private static final String CUSTOM_START = "agent.custom_tool_use";
        private static final String CUSTOM_END = "user.custom_tool_result";
        private static final String CUSTOM_RESULT_TYPE = "qca_custom_tool_result";
        private static final String RECEIPT_CONFIRMED = "receipt_confirmed";
        // Keep in sync with the adapter's provisioned clientToolScopes; a prefix alone is not safe.
        private static final Set<String> CUSTOM_TOOL_NAMES = Set.of("autowonder_step_event", "autowonder_handoff",
                "autowonder_request_input", "autowonder_comment_read", "autowonder_comment_write",
                "autowonder_workitem_read", "autowonder_workitem_identity", "autowonder_external_operation",
                "autowonder_workitem_status", "autowonder_task_data_read", "autowonder_task_data_write",
                "autowonder_memory_write", "autowonder_memory_read", "autowonder_repo_version");
        private static final Set<String> MODEL_EVENTS = Set.of("llm.started", "llm.completed", "llm.failed");
        private static final Set<String> NATIVE_MODEL_EVENTS = Set.of("llm_started", "llm_completed", "llm_failed");
        private static final Set<String> TURN_EVENTS = Set.of("turn.started", "turn.completed", "turn.failed", "turn.interrupted");
        private static final Set<String> EVENT_FIELDS = Set.of("eventId", "seq", "eventType", "eventTime", "runtimeId",
                "provider", "sessionId", "parentSessionId", "turnId", "spanId", "parentSpanId", "durationMs", "truncated", "originalPayloadBytes");
        private static final Set<String> OBSERVATION_FIELDS = Set.of("schemaVersion", "nativeType", "originalProviderEventId",
                "originalSessionId", "awTurnId", "fenceSHA256", "sessionThreadId", "modelRequestStartId", "nativeProcessedAt",
                "isError", "outcomeSource", "actualModel", "modelUsage", "sessionCreditsSnapshot", "spanKind", "usageKind");
        private static final Set<String> USAGE_FIELDS = Set.of("inputTokens", "outputTokens", "cacheReadTokens",
                "cacheWriteTokens", "reasoningTokens", "credits");
        private static final Set<String> SNAPSHOT_FIELDS = Set.of("modelCredits", "sandboxRuntimeCredits",
                "totalCredits", "eventId", "nativeProcessedAt");
        private static final Set<String> TOTAL_FIELDS = Set.of("schemaVersion", "usageKind", "modelUsage");
        private static final Pattern FENCE = Pattern.compile("[0-9a-fA-F]{64}");
        private static final Pattern NATIVE_TIME = Pattern.compile("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(?:\\.\\d{1,9})?(?:Z|[+-]\\d{2}:\\d{2})");
        private static final Instant ZERO_TIME = Instant.parse("0001-01-01T00:00:00Z");
        private final Map<RuntimeTraceVO.Turn, ProviderTurn> turns = new LinkedHashMap<>();
        private final Set<RuntimeTraceVO.Turn> otherProviderTurns = new HashSet<>();
        private final Map<CustomResultKey, Request> customResultOwners = new HashMap<>();

        private static Map<String, Object> eventDetail(String type, Map<String, Object> detail) {
            if (!"qca".equals(detail.get("provider"))) return detail;
            boolean nativeOrUsage = isCustomTool(type, detail) || isUsageOrRequest(type, detail);
            if (nativeOrUsage || isModelEvent(type)) {
                // Never relay the raw provider packet (including a rejected metadata object).
                Map<String, Object> safe = new LinkedHashMap<>();
                detail.forEach((key, value) -> {
                    if (EVENT_FIELDS.contains(key) && (value instanceof String || value instanceof Number || value instanceof Boolean)
                            || !nativeOrUsage && ("status".equals(key) || "errorCategory".equals(key)) && value instanceof String) {
                        safe.put(key, value);
                    }
                });
                return safe;
            }
            // Keep the canonical tool input/output and summaries intact.
            if (!detail.containsKey("qca")) return detail;
            Map<String, Object> safe = new LinkedHashMap<>(detail);
            safe.remove("qca");
            return safe;
        }

        private static boolean isCustomTool(String type, Map<String, Object> detail) {
            // Recognize misplaced custom packets before they can fall through to generic tool spans.
            if (type == null || !(type.startsWith("agent.tool_") || type.startsWith("mcp.")
                    || type.startsWith("bash.") || type.startsWith("cli.") || type.startsWith("skill."))) return false;
            if (CUSTOM_RESULT_TYPE.equals(detail.get("type")) || CUSTOM_RESULT_TYPE.equals(detail.get("providerType"))) return true;
            return detail.get("qca") instanceof Map<?, ?> meta && (CUSTOM_TOOL.equals(meta.get("spanKind"))
                    || CUSTOM_START.equals(meta.get("nativeType")) || CUSTOM_END.equals(meta.get("nativeType")));
        }

        private static boolean isModelEvent(String type) {
            return type != null && MODEL_EVENTS.contains(type);
        }

        private static boolean isUsageOrRequest(String type, Map<String, Object> detail) {
            if ("llm.usage".equals(type)) return true;
            Object providerType = detail.get("providerType");
            boolean nativeModel = providerType instanceof String name && NATIVE_MODEL_EVENTS.contains(name);
            if ("agent.message".equals(type)) return nativeModel;
            return isModelEvent(type) && (nativeModel || Boolean.TRUE.equals(detail.get("providerEvent"))
                    || detail.containsKey("qca") || !Objects.equals(detail.get("spanId"), detail.get("turnId") + ":llm"));
        }

        private boolean accept(RuntimeTraceVO.Session session, RuntimeTraceVO.Turn turn, RuntimeTraceVO.Event event,
                               Map<String, Object> detail) {
            if (!"qca".equals(detail.get("provider"))) {
                if (textual(detail, "provider") != null) otherProviderTurns.add(turn);
                return false;
            }
            String type = event.getEventType();
            boolean custom = isCustomTool(type, detail);
            Map<?, ?> meta = detail.get("qca") instanceof Map<?, ?> fields ? fields : Map.of();
            boolean hasOutcomeSource = meta.containsKey("outcomeSource");
            // Reject a misplaced marker before a packet can fall through to the legacy fold.
            if (hasOutcomeSource && (!custom || !"agent.tool_result".equals(type)
                    || !CUSTOM_END.equals(meta.get("nativeType")) || !RECEIPT_CONFIRMED.equals(meta.get("outcomeSource"))
                    || meta.get("isError") != null)) return true;
            if (!custom && !isUsageOrRequest(type, detail)) {
                if (type != null && (isModelEvent(type) || TURN_EVENTS.contains(type))) {
                    providerTurn(session, turn);
                }
                return false;
            }

            // A compacted/legacy event or malformed native packet is not provider evidence.
            if (!SCHEMA.equals(meta.get("schemaVersion"))) return true;
            try {
                String sessionId = requiredId(detail, "sessionId");
                String turnId = requiredId(detail, "turnId");
                if ("TURN_TOTAL".equals(meta.get("usageKind"))) {
                    if ("llm.usage".equals(type) && TOTAL_FIELDS.containsAll(meta.keySet())
                            && agrees(detail, "spanId", turnId + ":llm") && detail.get("parentSpanId") == null) {
                        var total = decodeUsage(meta.get("modelUsage")).project();
                        providerTurn(session, turn).total = total;
                    }
                    return true;
                }
                if (!OBSERVATION_FIELDS.containsAll(meta.keySet()) || JSON.toJSONString(meta).getBytes(StandardCharsets.UTF_8).length > 4096) {
                    return true;
                }
                String originalSession = requiredId(meta, "originalSessionId");
                String originalTurn = requiredId(meta, "awTurnId");
                String fence = requiredId(meta, "fenceSHA256");
                if (!originalSession.equals(sessionId) || !originalTurn.equals(turnId)
                        || !FENCE.matcher(fence).matches() || !agrees(detail, "parentSpanId", originalTurn)) return true;
                String id = requiredId(meta, "originalProviderEventId");
                String thread = fixedString(meta, "sessionThreadId");
                String ref = fixedString(meta, "modelRequestStartId");
                String model = fixedString(meta, "actualModel");
                NativeTime nativeTime = nativeTime(meta);
                Object isError = meta.get("isError");
                if (isError != null && !(isError instanceof Boolean)) return true;

                if (custom) {
                    boolean start = "agent.tool_use".equals(type);
                    if (!start && !"agent.tool_result".equals(type)) return true;
                    String callId = requiredId(detail, "spanId");
                    String wireType = start ? "tool_use" : CUSTOM_RESULT_TYPE;
                    if (!CUSTOM_TOOL.equals(meta.get("spanKind"))
                            || !(start ? CUSTOM_START : CUSTOM_END).equals(meta.get("nativeType"))
                            || !(wireType.equals(detail.get("type")) || wireType.equals(detail.get("providerType")))
                            || !agrees(detail, "type", wireType) || !agrees(detail, "providerType", wireType)
                            || !originalTurn.equals(detail.get("parentSpanId")) || !agrees(detail, "callId", callId)
                            || !thread.isEmpty() || !ref.isEmpty() || !model.isEmpty()
                            || meta.get("usageKind") != null || meta.get("modelUsage") != null
                            || meta.get("sessionCreditsSnapshot") != null
                            || (start ? !id.equals(callId) || isError != null : id.equals(callId))) return true;
                    // The adapter already verified the receipt and normalized the logical primary thread.
                    var key = new RequestKey(originalSession, originalTurn, fence, CUSTOM_TOOL, callId, "", "");
                    var nativeEvent = new NativeEvent(id, nativeTime, (Boolean) isError, "", null, hasOutcomeSource);
                    var request = turns.computeIfAbsent(turn, ignored -> new ProviderTurn(session)).requests
                            .computeIfAbsent(key, ignored -> new Request());
                    if (!start) {
                        // A native receipt belongs to one scoped call, even across turns or fences.
                        var owner = customResultOwners.putIfAbsent(new CustomResultKey(originalSession, id), request);
                        if (owner != null && owner != request) {
                            owner.conflictingEnd = true;
                            request.conflictingEnd = true;
                        }
                    }
                    request.accept(start, nativeEvent, event.getEventTime());
                    if (detail.get("tool") instanceof String name && CUSTOM_TOOL_NAMES.contains(name)) request.acceptToolName(name);
                    return true;
                }
                if ("session.usage".equals(meta.get("nativeType"))) {
                    if (!"llm.usage".equals(type) || !"SESSION_SNAPSHOT".equals(meta.get("usageKind")) || meta.get("spanKind") != null
                            || meta.get("modelUsage") != null || !ref.isEmpty() || !agrees(detail, "spanId", originalTurn)) return true;
                    Map<?, ?> snapshot = fixedObject(meta.get("sessionCreditsSnapshot"), SNAPSHOT_FIELDS);
                    NativeTime snapshotTime = nativeTime(snapshot);
                    if (!id.equals(requiredId(snapshot, "eventId")) || !Objects.equals(instant(nativeTime), instant(snapshotTime))) return true;
                    var credits = new RuntimeTraceVO.QcaCreditsSnapshot(snapshotCredit(snapshot, "modelCredits"),
                            snapshotCredit(snapshot, "sandboxRuntimeCredits"), snapshotCredit(snapshot, "totalCredits"), id, stamp(snapshotTime));
                    providerTurn(session, turn).snapshot(new RuntimeTraceVO.QcaSession(credits, event.getEventTime()));
                    return true;
                }
                if (!MODEL_REQUEST.equals(meta.get("spanKind")) || meta.get("sessionCreditsSnapshot") != null) return true;
                boolean start = "span.model_request_start".equals(meta.get("nativeType"));
                if (start) {
                    if (!"llm.started".equals(type) || !id.equals(ref) || meta.get("usageKind") != null || meta.get("modelUsage") != null) return true;
                } else if (!"span.model_request_end".equals(meta.get("nativeType")) || !MODEL_REQUEST.equals(meta.get("usageKind"))
                        || !(Boolean.TRUE.equals(isError) ? "llm.failed" : "llm.completed").equals(type)) return true;
                if (!agrees(detail, "spanId", ref.isEmpty() ? id : ref)) return true;
                Usage modelUsage = start ? null : decodeUsage(meta.get("modelUsage"));
                var key = new RequestKey(originalSession, originalTurn, fence, MODEL_REQUEST, ref, thread, ref.isEmpty() ? id : "");
                var nativeEvent = new NativeEvent(id, nativeTime, (Boolean) isError, model, modelUsage, false);
                providerTurn(session, turn).requests
                        .computeIfAbsent(key, ignored -> new Request()).accept(start, nativeEvent, event.getEventTime());
            } catch (IllegalArgumentException | java.time.DateTimeException | com.aliyun.autowonder.json.JSONException ignored) {
                // Optional telemetry with invalid fixed fields is not provider evidence.
            }
            return true;
        }

        private ProviderTurn providerTurn(RuntimeTraceVO.Session session, RuntimeTraceVO.Turn turn) {
            var providerTurn = turns.computeIfAbsent(turn, ignored -> new ProviderTurn(session));
            providerTurn.projectUsage = true;
            return providerTurn;
        }

        private void finish() {
            turns.forEach((turn, providerTurn) -> {
                if (otherProviderTurns.contains(turn)) return;
                RuntimeTraceVO.Session session = providerTurn.session;
                session.setProvider("qca");
                if (providerTurn.snapshot != null && newer(providerTurn.snapshot, session.getQca())) {
                    session.setQca(providerTurn.snapshot);
                }
                turn.setTraceId(turn.getTurnId());
                turn.setProviderCoverage("PARTIAL");
                var root = new RuntimeTraceVO.Observation();
                root.setObservationId(turn.getTurnId() + ":provider");
                root.setType("PROVIDER");
                root.setName("qca Provider Turn");
                root.setStatus(turn.getStatus());
                root.setStartedAt(turn.getStartedAt());
                root.setEndedAt(turn.getEndedAt());
                root.setDurationMs(turn.getDurationMs());
                turn.getObservations().add(root);

                // Index opposite endpoints by reference only to flag thread conflicts, never to pair them.
                Map<String, Set<String>> startThreads = new HashMap<>();
                Map<String, Set<String>> endThreads = new HashMap<>();
                providerTurn.requests.forEach((key, request) -> {
                    if (request.start != null) addThread(startThreads, key);
                    if (request.end != null) addThread(endThreads, key);
                });
                RuntimeTraceVO.TokenUsage interim = unavailableUsage();
                providerTurn.requests.forEach((key, request) -> {
                    Set<String> opposite = (request.start == null ? startThreads : endThreads).get(key.group());
                    boolean conflictingThread = (request.start == null || request.end == null) && opposite != null
                            && (opposite.size() > 1 || !opposite.contains(key.thread()));
                    RuntimeTraceVO.Observation observation = request.project(key, root.getObservationId(), conflictingThread);
                    root.getChildren().add(observation);
                    if (!key.isCustomTool()) addUsage(interim, observation.getUsage());
                });
                // Custom-only evidence must not change the existing turn or session usage projection.
                if (!providerTurn.projectUsage) {
                    root.setUsage(interim);
                    return;
                }
                interim.setCredits(sumCredits(root.getChildren().stream().map(RuntimeTraceVO.Observation::getUsage)));
                if (interim.isAvailable()) interim.setAvailability("AVAILABLE");
                RuntimeTraceVO.TokenUsage total = providerTurn.total == null ? interim : providerTurn.total;
                turn.setUsage(total);
                turn.setTokenUsage(total);
                root.setUsage(total);
            });
        }

        private static void addThread(Map<String, Set<String>> threads, RequestKey key) {
            threads.computeIfAbsent(key.group(), ignored -> new HashSet<>()).add(key.thread());
        }

        private void rollUpCredits(RuntimeTraceVO trace) {
            if (turns.values().stream().noneMatch(turn -> turn.projectUsage)) return;
            for (RuntimeTraceVO.Session session : trace.getSessions()) {
                session.getTokenUsage().setCredits(sumCredits(session.getTurns().stream().map(RuntimeTraceVO.Turn::getTokenUsage)));
            }
            trace.getTokenUsage().setCredits(sumCredits(trace.getSessions().stream().flatMap(s -> s.getTurns().stream())
                    .map(RuntimeTraceVO.Turn::getTokenUsage)));
        }

        private static Double sumCredits(Stream<RuntimeTraceVO.TokenUsage> usage) {
            DoubleSummaryStatistics stats = usage.map(RuntimeTraceVO.TokenUsage::getCredits).filter(Objects::nonNull)
                    .mapToDouble(Double::doubleValue).summaryStatistics();
            return stats.getCount() > 0 && Double.isFinite(stats.getSum()) ? stats.getSum() : null;
        }

        private static boolean newer(RuntimeTraceVO.QcaSession next, RuntimeTraceVO.QcaSession prior) {
            if (prior == null) return true;
            String priorTime = prior.cumulativeSessionSnapshot().nativeProcessedAt();
            String nextTime = next.cumulativeSessionSnapshot().nativeProcessedAt();
            if (nextTime != null) return priorTime == null || !parseInstant(nextTime).isBefore(parseInstant(priorTime));
            return priorTime == null && (prior.observedAt() == null || next.observedAt() != null
                    && !Instant.parse(next.observedAt()).isBefore(Instant.parse(prior.observedAt())));
        }

        private static final class ProviderTurn {
            private final RuntimeTraceVO.Session session;
            private final Map<RequestKey, Request> requests = new LinkedHashMap<>();
            private boolean projectUsage;
            private RuntimeTraceVO.TokenUsage total;
            private RuntimeTraceVO.QcaSession snapshot;

            private ProviderTurn(RuntimeTraceVO.Session session) {
                this.session = session;
            }

            private void snapshot(RuntimeTraceVO.QcaSession next) {
                if (newer(next, snapshot)) snapshot = next;
            }
        }

        private record CustomResultKey(String session, String endId) {
        }

        private record RequestKey(String session, String turn, String fence, String kind, String ref, String thread, String orphanId) {
            private boolean isCustomTool() {
                return CUSTOM_TOOL.equals(kind);
            }

            private String group() {
                return String.join("\u0000", session, turn, fence, kind, ref);
            }

            private String observationId() {
                String key = group() + "\u0000" + thread;
                if (!orphanId.isEmpty()) key += "\u0000orphan\u0000" + orphanId;
                try {
                    return turn + ":qca:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                            .digest(key.getBytes(StandardCharsets.UTF_8)));
                } catch (NoSuchAlgorithmException impossible) {
                    throw new IllegalStateException(impossible);
                }
            }
        }

        private static final class Request {
            private NativeEvent start;
            private NativeEvent end;
            private String startObservedAt;
            private String endObservedAt;
            private boolean conflictingStart;
            private boolean conflictingEnd;
            private boolean conflictingTime;
            private String toolName;
            private boolean conflictingToolName;

            private void acceptToolName(String name) {
                if (toolName == null) toolName = name;
                else if (!toolName.equals(name)) conflictingToolName = true;
            }

            private void accept(boolean isStart, NativeEvent event, String observedAt) {
                NativeEvent prior = isStart ? start : end;
                if (prior != null) {
                    if (!prior.equals(event)) {
                        if (isStart) conflictingStart = true;
                        else conflictingEnd = true;
                        conflictingTime |= !Objects.equals(instant(prior.time()), instant(event.time()));
                    }
                } else if (isStart) {
                    start = event;
                    startObservedAt = observedAt;
                } else {
                    end = event;
                    endObservedAt = observedAt;
                }
            }

            private RuntimeTraceVO.Observation project(RequestKey key, String rootId, boolean conflictingThread) {
                var observation = new RuntimeTraceVO.Observation();
                var qca = new RuntimeTraceVO.QcaObservation();
                qca.setOriginalSessionId(key.session());
                qca.setAwTurnId(key.turn());
                qca.setFenceSHA256(key.fence());
                qca.setSessionThreadId(first(key.thread()));
                boolean custom = key.isCustomTool();
                if (custom) qca.setCallId(key.ref());
                else qca.setModelRequestStartId(first(key.ref()));
                observation.setQca(qca);
                observation.setObservationId(key.observationId());
                observation.setParentObservationId(rootId);
                observation.setType(custom ? "TOOL" : MODEL_REQUEST);
                observation.setName(custom ? first(conflictingToolName ? null : toolName, "TOOL") : "Model Request");
                observation.setOrphan(start == null);
                boolean ambiguousTool = custom && (start == null || conflictingStart || conflictingEnd || conflictingToolName);
                observation.setUsage(custom || end == null ? unavailableUsage() : end.usage().project());
                if (start != null) {
                    qca.setStartProviderEventId(start.id());
                    qca.setStartObservedAt(startObservedAt);
                    observation.setStartedAt(stamp(start.time()));
                }
                if (end != null) {
                    qca.setEndProviderEventId(end.id());
                    qca.setEndObservedAt(endObservedAt);
                    observation.setEndedAt(stamp(end.time()));
                }
                String startModel = start == null ? null : first(start.model());
                String endModel = end == null ? null : first(end.model());
                boolean conflictingModel = startModel != null && endModel != null && !startModel.equals(endModel);
                if (!conflictingModel) observation.setModel(first(startModel, endModel));
                Instant first = start == null ? null : instant(start.time());
                Instant last = end == null ? null : instant(end.time());
                boolean missingTime = first == null || last == null;
                boolean negativeDuration = !missingTime && last.isBefore(first);
                // Provider processedAt and host eventTime are independent clocks.
                boolean timeGap = missingTime || negativeDuration;
                if (!missingTime && !negativeDuration && !conflictingTime) {
                    observation.setDurationMs(Duration.between(first, last).toMillis());
                }
                boolean incomplete = timeGap || conflictingStart || conflictingThread || conflictingTime || conflictingEnd
                        || conflictingModel || ambiguousTool || end == null;
                // Receipt provenance is not a native error flag and cannot resolve a partial pair.
                boolean receiptConfirmed = !incomplete && end.receiptConfirmed();
                Boolean explicitError = end == null ? null : end.error();
                boolean outcomeKnown = receiptConfirmed || explicitError != null;
                observation.setStatus(ambiguousTool || !outcomeKnown ? "UNKNOWN"
                        : Boolean.TRUE.equals(explicitError) ? "FAILED" : "COMPLETED");
                qca.setPartial(incomplete || !outcomeKnown);
                if (receiptConfirmed) qca.setOutcomeSource(RECEIPT_CONFIRMED);
                if (conflictingThread) qca.setConflictingThread(true);
                if (conflictingTime) qca.setConflictingTime(true);
                if (conflictingEnd) qca.setConflictingEnd(true);
                if (missingTime) qca.setMissingNativeTime(true);
                if (negativeDuration) qca.setNegativeNativeDuration(true);
                if (timeGap) qca.setTimeGap(true);
                return observation;
            }
        }

        private record NativeEvent(String id, NativeTime time, Boolean error, String model, Usage usage, boolean receiptConfirmed) {
        }

        private record NativeTime(String stamp, Instant instant) {
        }

        private static Instant instant(NativeTime time) {
            return time == null ? null : time.instant();
        }

        private static String stamp(NativeTime time) {
            return time == null ? null : time.stamp();
        }

        private static NativeTime nativeTime(Map<?, ?> meta) {
            if (meta.get("nativeProcessedAt") == null) return null;
            String stamp = fixedString(meta, "nativeProcessedAt");
            if (!NATIVE_TIME.matcher(stamp).matches()) throw new IllegalArgumentException();
            Instant instant = parseInstant(stamp);
            if (ZERO_TIME.equals(instant)) throw new IllegalArgumentException();
            return new NativeTime(stamp, instant);
        }

        private static Instant parseInstant(String stamp) {
            return OffsetDateTime.parse(stamp).toInstant();
        }

        private static boolean agrees(Map<?, ?> detail, String key, String expected) {
            return detail.get(key) == null || expected.equals(detail.get(key));
        }

        private static String requiredId(Map<?, ?> map, String key) {
            String id = fixedString(map, key);
            if (id.isBlank()) throw new IllegalArgumentException();
            return id;
        }

        private static String fixedString(Map<?, ?> map, String key) {
            Object value = map.get(key);
            if (value == null) return "";
            if (value instanceof String str && str.getBytes(StandardCharsets.UTF_8).length <= 256
                    && str.indexOf('\u0000') < 0 && str.indexOf('\r') < 0 && str.indexOf('\n') < 0) return str;
            throw new IllegalArgumentException();
        }

        private static Map<?, ?> fixedObject(Object value, Set<String> keys) {
            if (value instanceof Map<?, ?> map && keys.containsAll(map.keySet())) return map;
            throw new IllegalArgumentException();
        }

        private static Usage decodeUsage(Object value) {
            Map<?, ?> usage = fixedObject(value, USAGE_FIELDS);
            return new Usage(token(usage, "inputTokens"), token(usage, "outputTokens"), token(usage, "cacheReadTokens"),
                    token(usage, "cacheWriteTokens"), token(usage, "reasoningTokens"), credit(usage, "credits"));
        }

        private record Usage(long input, long output, long cacheRead, long cacheWrite, long reasoning, Double credits) {
            private RuntimeTraceVO.TokenUsage project() {
                RuntimeTraceVO.TokenUsage usage = unavailableUsage();
                usage.setAvailable(true);
                usage.setAvailability("AVAILABLE");
                usage.setInputTokens(input);
                usage.setOutputTokens(output);
                usage.setCacheReadTokens(cacheRead);
                usage.setCacheWriteTokens(cacheWrite);
                usage.setReasoningTokens(reasoning);
                usage.setTotalTokens(input + output);
                usage.setCredits(credits);
                return usage;
            }
        }

        private static RuntimeTraceVO.TokenUsage unavailableUsage() {
            var usage = new RuntimeTraceVO.TokenUsage();
            usage.setAvailability("UNAVAILABLE");
            usage.setSource("PROVIDER_REPORTED");
            return usage;
        }

        private static long token(Map<?, ?> usage, String key) {
            Object value = usage.get(key);
            if (value == null) return 0L;
            if ((value instanceof Integer || value instanceof Long) && ((Number) value).longValue() >= 0) {
                return ((Number) value).longValue();
            }
            throw new IllegalArgumentException();
        }

        private static Double credit(Map<?, ?> usage, String key) {
            Object value = usage.get(key);
            if (value == null) return null;
            if (value instanceof Number number && Double.isFinite(number.doubleValue()) && number.doubleValue() >= 0) {
                return number.doubleValue();
            }
            throw new IllegalArgumentException();
        }

        private static double snapshotCredit(Map<?, ?> snapshot, String key) {
            Double value = credit(snapshot, key);
            return value == null ? 0 : value;
        }
    }
}
