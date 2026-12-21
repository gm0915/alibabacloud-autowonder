package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.common.i18n.SystemMessages;
import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.json.JSONObject;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.dispatch.dto.DispatchLiveActivityVO;
import com.aliyun.autowonder.executor.ExecutorRegistry;
import com.aliyun.autowonder.executor.ExecutorDispatchSnapshot;
import com.aliyun.autowonder.util.MojibakeDetector;
import com.aliyun.autowonder.util.RuntimeActionSanitizer;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Projects persisted {@code dispatch_runtime_event} rows into the bounded, sanitized action feed
 * rendered by the delivery progress live activity panel.
 *
 * <p>Two rules keep this safe: only allowlisted event types become actions, and only allowlisted
 * detail keys may contribute to a summary. Model output, thinking, prompts and guidance content are
 * never displayable, so a runtime that reports them cannot leak them through this feed.
 */
@Service
public class DispatchLiveActivityService {

    public static final int DEFAULT_LIMIT = 50;
    public static final int MAX_LIMIT = 200;
    /**
     * A first page reads a bounded window of recent rows instead of the dispatch history. Scanning
     * a few rows per requested action absorbs denied event types, while both caps keep the database
     * read and the response small for dispatches with tens of thousands of events.
     */
    static final int SCAN_ROWS_PER_ACTION = 4;
    static final int MAX_SCAN_ROWS = 600;
    static final long WINDOW_MAX_BYTES = 512L * 1024;
    private static final int MAX_SUMMARY_CHARS = RuntimeActionSanitizer.DEFAULT_MAX_CHARS;

    private static final List<String> ALLOWED_PREFIXES = List.of(
            "package.", "bootstrap.", "workspace.", "repo.",
            "step.", "sdlc.", "dispatch.", "artifact.", "upload.",
            "agent.", "bash.", "cli.", "mcp.", "skill.", "plugin.",
            "session.", "turn.", "task.", "subagent.", "handoff.");
    private static final Set<String> ALLOWED_EXACT_TYPES = Set.of("completion_requested");
    /** Raw assistant content, model internals and human guidance text are never browser visible. */
    private static final Set<String> DENIED_EXACT_TYPES = Set.of("agent.message");
    private static final List<String> DENIED_PREFIXES = List.of("llm.", "guidance.", "comment.");
    /**
     * Chain-of-thought markers denied anywhere in the event type, so a runtime that reports private
     * reasoning under a broad {@code agent.}/{@code turn.} prefix cannot surface it even when the
     * payload also carries an allowlisted summary key.
     */
    private static final List<String> DENIED_SUBSTRINGS =
            List.of("thinking", "reasoning", "chain_of_thought", "chainofthought");

    /** Detail keys that may contribute to a summary. Anything else stays server side. */
    private static final List<String> SUMMARY_KEYS = List.of(
            "message", "summary", "text", "resultSummary", "inputSummary", "outputSummary", "reason");
    /** Short, already bounded identifiers that may name the action target. */
    private static final List<String> TARGET_KEYS = List.of("tool", "name", "stepName");

    private final DispatchDao dispatchDao;
    private final DispatchRuntimeEventDao eventDao;
    private final DispatchLiveActivityMetrics metrics;
    private final ExecutorRegistry executorRegistry;

    public DispatchLiveActivityService(DispatchDao dispatchDao, DispatchRuntimeEventDao eventDao,
            DispatchLiveActivityMetrics metrics, ExecutorRegistry executorRegistry) {
        this.dispatchDao = dispatchDao;
        this.eventDao = eventDao;
        this.metrics = metrics;
        this.executorRegistry = executorRegistry;
    }

    public DispatchLiveActivityVO get(long tenantId, long dispatchId) {
        return get(tenantId, dispatchId, null, null);
    }

    public DispatchLiveActivityVO get(long tenantId, long dispatchId, Long afterSeq, Integer limit) {
        DispatchDO dispatch = dispatchDao.findById(dispatchId);
        if (dispatch == null || dispatch.getTenantId() == null || dispatch.getTenantId() != tenantId) {
            throw new BizException(ErrorCode.DISPATCH_NOT_FOUND);
        }
        int window = normalizeLimit(limit);
        // Push the client cursor into SQL: a poll/reconnect only reprojects rows newer than afterSeq
        // instead of the whole dispatch history.
        List<DispatchRuntimeEventDO> sources;
        long lastSeq;
        boolean hasOlderEvents = false;
        if (afterSeq != null) {
            metrics.backfill();
            sources = safeList(eventDao.listByDispatchAfterId(tenantId, dispatchId, afterSeq));
            // An empty delta means no row is newer than the cursor, so lastSeq falls back to afterSeq
            // and the changed=false early return below still fires exactly as the full scan did.
            lastSeq = sources.stream().map(DispatchRuntimeEventDO::getId)
                    .filter(Objects::nonNull).mapToLong(Long::longValue).max().orElse(afterSeq);
        } else {
            // seq is numbered by each executor runtime: after a failover re-run the second runtime
            // restarts the count, so ordering and the polling cursor must use the arrival id.
            // A first page only needs the newest actions, so read a bounded byte-capped window; the
            // lookahead's older id tells whether more history exists without counting it.
            sources = safeList(eventDao.listLiveActivityWindow(tenantId, dispatchId,
                    Math.min(MAX_SCAN_ROWS, window * SCAN_ROWS_PER_ACTION), WINDOW_MAX_BYTES));
            lastSeq = sources.stream().map(DispatchRuntimeEventDO::getId)
                    .filter(Objects::nonNull).mapToLong(Long::longValue).max().orElse(0L);
            // Sorted ascending, so the first row is the oldest projected one; its lookahead id
            // points past the bounded window when the dispatch has more history.
            hasOlderEvents = !sources.isEmpty() && sources.get(0).getOlderId() != null;
        }

        DispatchLiveActivityVO vo = new DispatchLiveActivityVO();
        vo.setDispatchId(dispatchId);
        vo.setAgentId(dispatch.getAgentId());
        vo.setWorkitemId(dispatch.getWorkitemId());
        vo.setSourceType(dispatch.executionSourceType().name());
        vo.setAttempt(dispatch.getAttempt());
        vo.setDispatchStatus(dispatch.getStatus());
        vo.setRuntimeState(runtimeState(dispatch));
        vo.setLastSeq(lastSeq);
        // Dispatch-level diagnosis, so a delta read that carries no new action still tells the
        // panel the real failure stage and keeps the full catalog suffix available.
        vo.setFailure(modelFailureOf(dispatch));
        if (afterSeq != null && lastSeq <= afterSeq) {
            vo.setChanged(false);
            return vo;
        }

        List<DispatchLiveActivityVO.Action> displayable = new ArrayList<>();
        int deliveryIndex = -1;
        DispatchRuntimeEventDO deliverySource = null;
        for (DispatchRuntimeEventDO source : sources) {
            if (afterSeq != null && source.getId() != null && source.getId() <= afterSeq) {
                continue;
            }
            DispatchLiveActivityVO.Action action = toAction(dispatch, source);
            if (action == null) {
                metrics.filteredRead(source.getEventType());
                continue;
            }
            displayable.add(action);
            if (isDeliveryFailure(action.getEventType()) && matchesDispatchAttempt(dispatch, source)) {
                deliveryIndex = displayable.size() - 1;
                deliverySource = source;
            } else if (deliverySource != null && "upload.completed".equalsIgnoreCase(action.getEventType())) {
                // A later successful upload supersedes an earlier terminal diagnostic.
                deliveryIndex = -1;
                deliverySource = null;
            }
        }
        // A bounded first page only sees the newest rows, so an older stopped-delivery event can
        // fall outside the window. Look it up by event type so the diagnostic stays visible.
        if (deliverySource == null && afterSeq == null) {
            deliverySource = latestDeliveryFailureOutsideWindow(tenantId, dispatchId, dispatch);
        }
        // A bounded first page reports only the displayable actions it projected, never a full count.
        DispatchLiveActivityVO.Delivery delivery = deliveryOf(dispatch, deliverySource);
        vo.setDelivery(delivery);
        vo.setTotalActions(displayable.size());
        // A delta response carries no full picture, and a bounded first page without older rows is
        // the only read that can prove the runtime has not reported a displayable action yet.
        vo.setAwaitingRuntime(afterSeq == null && displayable.isEmpty() && !hasOlderEvents);

        int from = Math.max(0, displayable.size() - window);
        metrics.truncated(from);
        // Older rows outside the bounded window also mean the panel is not showing the full history;
        // count that bounded read even when no displayable action was dropped from the projected set.
        if (hasOlderEvents) {
            metrics.windowBounded();
        }
        vo.setTruncated(from > 0 || hasOlderEvents);
        List<DispatchLiveActivityVO.Action> newest = new ArrayList<>(displayable.subList(from, displayable.size()));
        // Newest first: the panel highlights the current action and reads the timeline downwards.
        Collections.reverse(newest);
        vo.setActions(newest);
        if (!displayable.isEmpty()) {
            // Only the newest action can be current. A runtime that never closes a repo.* action
            // leaves it RUNNING forever; selecting the newest RUNNING row regardless of later
            // events is what made a set_model failure look like "preparing repositories".
            DispatchLiveActivityVO.Action candidate = displayable.get(displayable.size() - 1);
            vo.setLastUpdatedAt(candidate.getEventTime());
            boolean fencedArtifact = delivery != null && deliveryIndex >= 0
                    && displayable.size() - 1 <= deliveryIndex && "ARTIFACT".equals(candidate.getActionType());
            if ("RUNNING".equals(candidate.getStatus())
                    && !DispatchStatus.isTerminal(dispatch.getStatus())
                    && vo.getFailure() == null
                    && !fencedArtifact) {
                vo.setCurrentAction(candidate);
            }
        }
        return vo;
    }

    static boolean isDeliveryFailure(String eventType) {
        return eventType != null && "upload.delivery_failed".equalsIgnoreCase(eventType);
    }

    private static boolean matchesDispatchAttempt(DispatchDO dispatch, DispatchRuntimeEventDO event) {
        JSONObject detail = parseDetail(event.getDetailJson());
        Object reported = detail.get("attempt");
        if (!(reported instanceof Number number) || dispatch.getAttempt() == null) {
            return true;
        }
        return number.intValue() == dispatch.getAttempt();
    }

    /**
     * A bounded first page only scans the newest rows, so a stopped-delivery event older than the
     * window would otherwise disappear. Look up the latest delivery events by type (covered by the
     * dispatch/event-type index) and apply the same supersede/attempt rules as a full read so the
     * diagnostic stays visible even when the failure row sits outside the window.
     */
    private DispatchRuntimeEventDO latestDeliveryFailureOutsideWindow(long tenantId, long dispatchId, DispatchDO dispatch) {
        if (DispatchStatus.isTerminal(dispatch.getStatus())) {
            return null;
        }
        DispatchRuntimeEventDO failure = eventDao.findLatestByDispatchAndType(tenantId, dispatchId, "upload.delivery_failed");
        if (failure == null || !matchesDispatchAttempt(dispatch, failure)) {
            return null;
        }
        DispatchRuntimeEventDO completed = eventDao.findLatestByDispatchAndType(tenantId, dispatchId, "upload.completed");
        if (completed != null && completed.getId() != null && failure.getId() != null
                && completed.getId() > failure.getId()) {
            return null;
        }
        return failure;
    }

    /**
     * Projects a model/credential diagnosis. A terminal dispatch uses its persisted error; a
     * dispatch waiting in the executor-failover window uses the latest model/credential failover
     * event, so the panel shows the real stage before the retry finally terminates. The runtime
     * appends the frozen catalog snapshot to the error, so the unredacted-but-untruncated message
     * keeps the suffix a support engineer needs; secrets are still redacted.
     */
    private DispatchLiveActivityVO.Failure modelFailureOf(DispatchDO dispatch) {
        if (DispatchStatus.FAILED.equals(dispatch.getStatus())) {
            Date occurredAt = dispatch.getGmtModified() != null ? dispatch.getGmtModified() : dispatch.getGmtCreate();
            return modelFailure(dispatch.getError(), occurredAt);
        }
        if (!DispatchStatus.PENDING.equals(dispatch.getStatus())) {
            return null;
        }
        DispatchRuntimeEventDO failover = latestModelCredentialFailover(dispatch);
        if (failover == null) {
            return null;
        }
        JSONObject detail = parseDetail(failover.getDetailJson());
        String error = text(detail, "error");
        if (error == null || error.isBlank()) {
            error = failover.getError();
        }
        return modelFailure(error, failover.getEventTime());
    }

    /**
     * A bounded first page only carries the newest rows, so the failover that put the dispatch in
     * the wait state can sit outside the window. Look up the latest failover by type (covered by the
     * dispatch/event-type index) instead of scanning dispatch history; a newer unrelated failover
     * supersedes an older model/credential diagnosis.
     */
    private DispatchRuntimeEventDO latestModelCredentialFailover(DispatchDO dispatch) {
        DispatchRuntimeEventDO latest = eventDao.findLatestByDispatchAndType(
                dispatch.getTenantId(), dispatch.getId(), "dispatch.executor_failover");
        if (latest == null || !DispatchFailureClassifier.isModelCredentialCategory(
                text(parseDetail(latest.getDetailJson()), "failureCategory"))) {
            return null;
        }
        return latest;
    }

    private DispatchLiveActivityVO.Failure modelFailure(String error, Date occurredAt) {
        DispatchFailureClassifier.Diagnosis diagnosis = DispatchFailureClassifier.diagnose(error);
        if (diagnosis == null) {
            return null;
        }
        String message = RuntimeActionSanitizer.sanitizeFull(error);
        if (message == null || message.isBlank() || MojibakeDetector.looksLikeMojibake(message)) {
            return null;
        }
        DispatchLiveActivityVO.Failure failure = new DispatchLiveActivityVO.Failure();
        failure.setState("FAILED");
        failure.setCategory(diagnosis.category());
        failure.setStage(diagnosis.stage());
        failure.setCatalogEmpty(diagnosis.catalogEmpty());
        failure.setRetryable(false);
        failure.setManualActionRequired(true);
        failure.setMessage(message);
        failure.setOccurredAt(instantOf(occurredAt));
        return failure;
    }

    private DispatchLiveActivityVO.Delivery deliveryOf(DispatchDO dispatch, DispatchRuntimeEventDO event) {
        if (event == null || DispatchStatus.isTerminal(dispatch.getStatus())) {
            // A succeeded, failed or canceled dispatch keeps its own authoritative status.
            return null;
        }
        JSONObject detail = parseDetail(event.getDetailJson());
        int attempts = intOf(detail, "attempts");
        int maxAttempts = intOf(detail, "maxAttempts");
        String reason = text(detail, "reason");
        DispatchLiveActivityVO.Delivery delivery = new DispatchLiveActivityVO.Delivery();
        delivery.setState("FAILED");
        String code = text(detail, "code");
        delivery.setCode(code == null ? "ARTIFACT_RECEIPT_RETRY_EXHAUSTED" : code);
        delivery.setMessage(SystemMessages.render("dispatch.delivery.failed_message",
                new Object[]{attempts, maxAttempts, reason == null ? "UNKNOWN" : reason},
                "artifact delivery failed"));
        delivery.setAttempts(attempts);
        delivery.setMaxAttempts(maxAttempts);
        delivery.setLastFailureAt(event.getEventTime() == null ? null : event.getEventTime().toInstant().toString());
        delivery.setAutoRetryStopped(true);
        return delivery;
    }

    private static int intOf(JSONObject detail, String key) {
        Object value = detail.get(key);
        return value instanceof Number number ? number.intValue() : 0;
    }

    private String runtimeState(DispatchDO dispatch) {
        if (!Set.of("DISPATCHED", "ACKED", "RUNNING").contains(Objects.toString(dispatch.getStatus(), ""))) {
            return null;
        }
        if (dispatch.getExecutorId() == null) {
            return "UNKNOWN";
        }
        ExecutorDispatchSnapshot snapshot = executorRegistry.currentDispatchSnapshot(dispatch.getExecutorId()).orElse(null);
        // Missing snapshots also cover Redis failures and legacy executors. Do not
        // misreport an unavailable health signal as proof that execution stopped.
        if (snapshot == null || snapshot.inventoryError() != null) {
            return "UNKNOWN";
        }
        if (snapshot.runningDispatchIds().contains(dispatch.getId())) {
            return "RUNNING";
        }
        if (snapshot.ownedDispatchIds().contains(dispatch.getId())) {
            return "RECOVERING";
        }
        return "UNKNOWN";
    }

    /** Maps one persisted event to a browser visible action, or null when it must not be displayed. */
    public DispatchLiveActivityVO.Action toAction(DispatchDO dispatch, DispatchRuntimeEventDO event) {
        if (dispatch == null || event == null) {
            return null;
        }
        String eventType = event.getEventType();
        JSONObject detail = parseDetail(event.getDetailJson());
        String actionType = actionType(eventType, detail);
        if (actionType == null) {
            return null;
        }
        DispatchLiveActivityVO.Action action = new DispatchLiveActivityVO.Action();
        action.setEventId(event.getEventId());
        action.setSeq(event.getId());
        action.setEventTime(instantOf(event.getEventTime()));
        action.setEventType(eventType);
        action.setActionType(actionType);
        action.setStatus(actionStatus(eventType, detail, event.getError()));
        action.setStepId(event.getStepId());
        action.setStepKey(event.getStepKey());
        action.setStepName(sanitize(event.getStepName()));
        action.setAgentId(event.getAgentId() != null ? event.getAgentId() : dispatch.getAgentId());
        action.setDispatchId(dispatch.getId());
        action.setAttempt(dispatch.getAttempt());
        action.setSummary(summary(event, detail, actionType, eventType, action));
        return action;
    }

    private String summary(DispatchRuntimeEventDO event, JSONObject detail, String actionType, String eventType, DispatchLiveActivityVO.Action action) {
        if (isDeliveryFailure(eventType)) {
            // Delivery wording plus the bounded reason enum; never the raw response body.
            String deliveryLabel = label(actionType, eventType);
            String reason = text(detail, "reason");
            return reason == null ? deliveryLabel : deliveryLabel + " · " + reason;
        }
        String reported = firstText(detail, SUMMARY_KEYS);
        if (reported == null && event.getMessage() != null && !event.getMessage().isBlank()
                && !MojibakeDetector.looksLikeMojibake(event.getMessage())) {
            reported = event.getMessage();
        }
        if (event.getError() != null && !event.getError().isBlank()
                && !MojibakeDetector.looksLikeMojibake(event.getError())) {
            reported = reported == null ? event.getError() : reported + " · " + event.getError();
        }
        String sanitized = sanitize(reported);
        if (sanitized != null && !RuntimeActionSanitizer.looksSensitive(sanitized)) {
            return sanitized;
        }
        // A summary that still carries a secret shape falls back to the generic label.
        String target = sanitize(firstText(detail, TARGET_KEYS), 48);
        action.setSummaryOrigin("SYSTEM_FALLBACK");
        action.setSummaryTarget(target);
        String label = label(actionType, eventType);
        return target == null ? label : label + " · " + target;
    }

    static String actionType(String eventType, JSONObject detail) {
        if (!isDisplayable(eventType)) {
            return null;
        }
        String type = eventType.toLowerCase(Locale.ROOT);
        if (type.startsWith("package.") || type.startsWith("bootstrap.") || type.startsWith("workspace.")) {
            return "CONTEXT_PREPARE";
        }
        if (type.startsWith("repo.")) {
            return "REPO_PREPARE";
        }
        if (type.startsWith("step.") || type.startsWith("sdlc.") || "completion_requested".equals(type)) {
            return "SDLC_STEP";
        }
        if (type.startsWith("dispatch.")) {
            return "DISPATCH";
        }
        if (type.startsWith("handoff.")) {
            return "HANDOFF";
        }
        if (type.startsWith("artifact.") || type.startsWith("upload.")) {
            return "ARTIFACT";
        }
        if (type.startsWith("bash.") || type.startsWith("cli.")) {
            return "COMMAND";
        }
        // Capability installation is not an invocation by the agent.
        if ("skill.loaded".equals(type)) return "SKILL_LOAD";
        if ("plugin.loaded".equals(type)) return "PLUGIN_LOAD";
        if ("mcp.loaded".equals(type)) return "MCP_LOAD";
        if (type.startsWith("mcp.")) {
            return "MCP_CALL";
        }
        if (type.startsWith("skill.") || type.startsWith("plugin.")) {
            return "SKILL";
        }
        if (type.startsWith("session.")) {
            return "SESSION";
        }
        if (type.startsWith("turn.")) {
            return "MODEL_TURN";
        }
        if (type.startsWith("task.") || type.startsWith("subagent.")) {
            return "SUBAGENT";
        }
        if (type.startsWith("agent.tool_use") || type.startsWith("agent.tool_result")) {
            return toolActionType(text(detail, "tool"));
        }
        return "AGENT";
    }

    static String toolActionType(String tool) {
        if (tool == null || tool.isBlank()) {
            return "TOOL";
        }
        String normalized = tool.trim().toLowerCase(Locale.ROOT);
        if (normalized.startsWith("mcp__") || normalized.startsWith("mcp.")) {
            return "MCP_CALL";
        }
        if (Set.of("read", "grep", "glob", "ls", "search", "webfetch", "websearch", "view").contains(normalized)) {
            return "SEARCH_READ";
        }
        if (Set.of("edit", "write", "multiedit", "notebookedit", "apply_patch", "create_file").contains(normalized)) {
            return "FILE_EDIT";
        }
        if (Set.of("bash", "shell", "run", "execute", "runcommand").contains(normalized)) {
            return "COMMAND";
        }
        if (Set.of("skill", "plugin").contains(normalized)) {
            return "SKILL";
        }
        if (Set.of("agent", "task", "subagent", "dispatch_agent").contains(normalized)) {
            return "SUBAGENT";
        }
        return "TOOL";
    }

    static boolean isDisplayable(String eventType) {
        if (eventType == null || eventType.isBlank()) {
            return false;
        }
        String type = eventType.toLowerCase(Locale.ROOT);
        if (DENIED_EXACT_TYPES.contains(type)) {
            return false;
        }
        for (String denied : DENIED_PREFIXES) {
            if (type.startsWith(denied)) {
                return false;
            }
        }
        for (String denied : DENIED_SUBSTRINGS) {
            if (type.contains(denied)) {
                return false;
            }
        }
        if (ALLOWED_EXACT_TYPES.contains(type)) {
            return true;
        }
        return ALLOWED_PREFIXES.stream().anyMatch(type::startsWith);
    }

    static String actionStatus(String eventType, JSONObject detail, String error) {
        if (error != null && !error.isBlank()) {
            return "FAILED";
        }
        String type = eventType == null ? "" : eventType.toLowerCase(Locale.ROOT);
        if ("upload.delivery_failed".equals(type)) {
            return "FAILED";
        }
        String reported = text(detail, "status");
        if (reported != null) {
            String normalized = reported.toLowerCase(Locale.ROOT);
            if (Set.of("failed", "error", "failure", "timeout").contains(normalized)) {
                return "FAILED";
            }
            if (Set.of("cancelled", "canceled", "aborted").contains(normalized)) {
                return "CANCELLED";
            }
            if (Set.of("paused", "pausing", "interrupted").contains(normalized)) {
                return "PAUSED";
            }
        }
        if (type.endsWith(".failed") || type.endsWith(".error") || type.endsWith(".timeout")) {
            return "FAILED";
        }
        if (type.endsWith(".cancelled") || type.endsWith(".canceled")) {
            return "CANCELLED";
        }
        if ("session.interrupted".equals(type) || type.endsWith(".paused") || type.endsWith(".pausing")) {
            return "PAUSED";
        }
        if ("session.resumed".equals(type) || type.endsWith(".resumed") || type.endsWith(".resume")) {
            return "RESUMED";
        }
        if (type.endsWith(".started") || type.endsWith(".call") || type.endsWith(".tool_use")
                || type.endsWith(".invoked") || type.endsWith(".received")
                || type.endsWith(".progress") || type.endsWith(".gate_started") || type.endsWith(".requested")) {
            return "RUNNING";
        }
        if (type.endsWith(".completed") || type.endsWith(".result") || type.endsWith(".tool_result")
                || type.endsWith(".applied") || type.endsWith(".finished") || type.endsWith(".uploaded")
                || type.endsWith(".gate_finished") || type.endsWith(".loaded") || "completion_requested".equals(type)) {
            return "COMPLETED";
        }
        return "INFO";
    }

    static String label(String actionType, String eventType) {
        String type = eventType == null ? "" : eventType.toLowerCase(Locale.ROOT);
        return switch (actionType) {
            case "CONTEXT_PREPARE" -> SystemMessages.render("dispatch.activity.context", new Object[0], "准备任务包与上下文");
            case "REPO_PREPARE" -> SystemMessages.render("dispatch.activity.repo", new Object[0], "准备工作仓库");
            case "SDLC_STEP" -> switch (type) {
                case "step.gate_started" -> SystemMessages.render("dispatch.activity.gate_start", new Object[0], "开始校验");
                case "step.gate_finished" -> SystemMessages.render("dispatch.activity.gate_end", new Object[0], "校验完成");
                case "step.fix_required" -> SystemMessages.render("dispatch.activity.fix", new Object[0], "需要修复");
                case "step.failed" -> SystemMessages.render("dispatch.activity.step_failed", new Object[0], "步骤执行失败");
                case "completion_requested" -> SystemMessages.render("dispatch.activity.completion", new Object[0], "请求完成校验");
                default -> type.endsWith(".started") ? SystemMessages.render("dispatch.activity.step_start", new Object[0], "开始 SDLC 步骤") : SystemMessages.render("dispatch.activity.step_update", new Object[0], "SDLC 步骤更新");
            };
            case "DISPATCH" -> switch (type) {
                case "dispatch.started" -> SystemMessages.render("dispatch.activity.dispatch_start", new Object[0], "开始执行");
                case "dispatch.completed" -> SystemMessages.render("dispatch.activity.dispatch_end", new Object[0], "执行完成");
                case "dispatch.failed" -> SystemMessages.render("dispatch.activity.dispatch_failed", new Object[0], "执行失败");
                case "dispatch.paused" -> SystemMessages.render("dispatch.activity.dispatch_paused", new Object[0], "执行已暂停");
                case "dispatch.resumed" -> SystemMessages.render("dispatch.activity.dispatch_resumed", new Object[0], "执行已恢复");
                default -> SystemMessages.render("dispatch.activity.dispatch_update", new Object[0], "调度状态更新");
            };
            case "HANDOFF" -> switch (type) {
                case "handoff.submitted" -> SystemMessages.render("dispatch.activity.handoff_submitted", new Object[0], "已提交交接");
                case "handoff.accepted" -> SystemMessages.render("dispatch.activity.handoff_accepted", new Object[0], "交接已接收");
                default -> SystemMessages.render("dispatch.activity.handoff", new Object[0], "交接处理");
            };
            case "ARTIFACT" -> switch (type) {
                case "upload.delivery_failed" -> SystemMessages.render("dispatch.activity.delivery_failed", new Object[0], "产物交付失败，自动重试已停止");
                default -> SystemMessages.render("dispatch.activity.artifact", new Object[0], "生成并上传产物");
            };
            case "COMMAND" -> SystemMessages.render("dispatch.activity.command", new Object[0], "执行命令");
            case "SKILL_LOAD" -> SystemMessages.render("dispatch.activity.skill_load", new Object[0], "已加载 Skill");
            case "PLUGIN_LOAD" -> SystemMessages.render("dispatch.activity.plugin_load", new Object[0], "已加载 Plugin");
            case "MCP_LOAD" -> SystemMessages.render("dispatch.activity.mcp_load", new Object[0], "已加载 MCP 服务");
            case "MCP_CALL" -> SystemMessages.render("dispatch.activity.mcp_call", new Object[0], "调用 MCP 工具");
            case "SKILL" -> SystemMessages.render("dispatch.activity.skill", new Object[0], "调用 Skill");
            case "SESSION" -> switch (type) {
                case "session.started" -> SystemMessages.render("dispatch.activity.session_start", new Object[0], "会话开始");
                case "session.resumed" -> SystemMessages.render("dispatch.activity.session_resumed", new Object[0], "会话恢复");
                case "session.forked" -> SystemMessages.render("dispatch.activity.session_forked", new Object[0], "会话分叉");
                case "session.interrupted" -> SystemMessages.render("dispatch.activity.session_interrupted", new Object[0], "会话中断");
                case "session.completed" -> SystemMessages.render("dispatch.activity.session_end", new Object[0], "会话结束");
                case "session.failed" -> SystemMessages.render("dispatch.activity.session_failed", new Object[0], "会话失败");
                case "session.cancelled" -> SystemMessages.render("dispatch.activity.session_canceled", new Object[0], "会话取消");
                default -> SystemMessages.render("dispatch.activity.session_update", new Object[0], "会话状态更新");
            };
            case "MODEL_TURN" -> switch (type) {
                case "turn.started" -> SystemMessages.render("dispatch.activity.turn_start", new Object[0], "开始新一轮推理");
                case "turn.completed" -> SystemMessages.render("dispatch.activity.turn_end", new Object[0], "本轮推理完成");
                case "turn.failed" -> SystemMessages.render("dispatch.activity.turn_failed", new Object[0], "本轮推理失败");
                case "turn.interrupted" -> SystemMessages.render("dispatch.activity.turn_interrupted", new Object[0], "本轮推理中断");
                default -> SystemMessages.render("dispatch.activity.turn_update", new Object[0], "推理轮次更新");
            };
            case "SUBAGENT" -> SystemMessages.render("dispatch.activity.subagent", new Object[0], "调度子代理");
            case "SEARCH_READ" -> SystemMessages.render("dispatch.activity.search", new Object[0], "检索或读取代码");
            case "FILE_EDIT" -> SystemMessages.render("dispatch.activity.edit", new Object[0], "修改文件");
            case "TOOL" -> SystemMessages.render("dispatch.activity.tool", new Object[0], "调用工具");
            default -> SystemMessages.render("dispatch.activity.agent", new Object[0], "Agent 进度更新");
        };
    }

    private static int normalizeLimit(Integer limit) {
        if (limit == null || limit <= 0) {
            return DEFAULT_LIMIT;
        }
        return Math.min(limit, MAX_LIMIT);
    }

    private static JSONObject parseDetail(String detailJson) {
        if (detailJson == null || detailJson.isBlank()) {
            return new JSONObject();
        }
        try {
            JSONObject parsed = JSON.parseObject(detailJson);
            return parsed == null ? new JSONObject() : parsed;
        } catch (RuntimeException ignored) {
            // A malformed optional detail must not hide the rest of the live activity feed.
            return new JSONObject();
        }
    }

    private static String firstText(JSONObject detail, List<String> keys) {
        for (String key : keys) {
            String value = text(detail, key);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private static String text(JSONObject detail, String key) {
        Object value = detail.get(key);
        if (value == null) {
            return null;
        }
        String text = value.toString();
        return text.isBlank() ? null : text;
    }

    private static String sanitize(String value) {
        return sanitize(value, MAX_SUMMARY_CHARS);
    }

    private static String sanitize(String value, int maxChars) {
        if (value == null || value.isBlank()) {
            return null;
        }
        if (MojibakeDetector.looksLikeMojibake(value)) {
            return null;
        }
        return RuntimeActionSanitizer.sanitize(value, maxChars);
    }

    private static String instantOf(Date date) {
        return date == null ? null : date.toInstant().toString();
    }

    private static <T> List<T> safeList(List<T> source) {
        return source == null ? List.of() : source;
    }
}
