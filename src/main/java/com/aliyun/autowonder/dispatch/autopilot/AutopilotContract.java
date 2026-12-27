package com.aliyun.autowonder.dispatch.autopilot;

import com.aliyun.autowonder.dispatch.autopilot.AutopilotModels.Config;
import com.aliyun.autowonder.dispatch.autopilot.AutopilotModels.Guard;
import com.aliyun.autowonder.dispatch.autopilot.AutopilotModels.ScopeConfig;
import com.aliyun.autowonder.workitem.decision.DecisionSuggestions;
import com.aliyun.autowonder.workitem.decision.QuickDecisionService;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Pure, workspace-agnostic classification and scope-matching contract for Slot Autopilot.
 *
 * <p>Never embeds domain-specific rules: all auto-execution decisions come strictly from
 * {@link QuickDecisionService.Card#autoExecutable()} and {@link QuickDecisionService.Card#nextOwner()}.
 */
public final class AutopilotContract {

    private static final Set<String> EXTERNAL_TERMINAL_STATUS_NAMES = Set.of(
            "closed", "done", "completed", "complete", "finished", "fixed", "resolved",
            "verified", "released", "published", "bydesign", "by design", "by_design",
            "wontfix", "won't fix", "wont_fix", "duplicate", "duplicated",
            "canceled", "cancelled", "rejected", "declined", "invalid", "withdrawn",
            "obsolete", "archived", "deprecated", "ignored", "not a bug",
            "cannot reproduce", "works as designed",
            "已完成", "已关闭", "已取消", "已发布", "已上线", "验收通过", "已验收",
            "已解决", "已修复", "需求撤回", "已撤回", "已拒绝", "拒绝", "驳回",
            "不予修复", "无需修复", "重复", "重复缺陷", "非问题",
            "已废弃", "已作废", "作废", "已归档", "已终止", "已完结", "设计如此", "无法复现"
    );

    private static final Set<String> EXTERNAL_INITIAL_STATUS_NAMES = Set.of(
            "new", "open", "todo", "to do", "to_do", "pending", "backlog",
            "created", "submitted", "triage", "unassigned", "ready",
            "新建", "待处理", "待办", "待修复", "未开始", "已选择",
            "待评估", "待排期", "待开发", "待确认", "待认领", "待分析", "新缺陷", "新需求"
    );

    private AutopilotContract() {}

    public record Evaluation(
            String classification,
            String mutedFrom,
            boolean canAutoDispatch,
            String blockReason,
            String blockReasonCode,
            Long targetAgentId,
            String targetAgentName,
            Integer recommendedOptionIndex,
            String recommendedOptionLabel
    ) {}

    public record WorkitemFacts(
            long id,
            String title,
            String workType,
            Integer priority,
            String statusCategory,
            String assigneeType,
            Long assigneeRef,
            String assigneeName,
            Integer version,
            boolean hasActiveDispatch,
            boolean hasAnyDispatch,
            boolean hasScheduledStart,
            boolean pendingDecision,
            boolean progressAvailable,
            List<String> tags,
            String externalSourceLifecycle,
            String externalSourceStatusName,
            String externalSyncStatus
    ) {
        public WorkitemFacts(
                long id,
                String title,
                String workType,
                Integer priority,
                String statusCategory,
                String assigneeType,
                Long assigneeRef,
                String assigneeName,
                Integer version,
                boolean hasActiveDispatch,
                boolean hasAnyDispatch,
                boolean hasScheduledStart,
                boolean pendingDecision,
                boolean progressAvailable,
                List<String> tags
        ) {
            this(id, title, workType, priority, statusCategory, assigneeType, assigneeRef, assigneeName,
                    version, hasActiveDispatch, hasAnyDispatch, hasScheduledStart, pendingDecision,
                    progressAvailable, tags, null, null, null);
        }
    }

    public static boolean isExternalTerminal(String sourceLifecycle, String sourceStatusName) {
        if (sourceLifecycle != null && !sourceLifecycle.isBlank()
                && !"ACTIVE".equalsIgnoreCase(sourceLifecycle.trim())) {
            return true;
        }
        if (sourceStatusName == null || sourceStatusName.isBlank()) {
            return false;
        }
        String norm = sourceStatusName.trim().toLowerCase(Locale.ROOT);
        return EXTERNAL_TERMINAL_STATUS_NAMES.contains(norm);
    }

    public static boolean isExternalInitialStatus(String sourceStatusName) {
        if (sourceStatusName == null || sourceStatusName.isBlank()) {
            return true;
        }
        String norm = sourceStatusName.trim().toLowerCase(Locale.ROOT);
        return EXTERNAL_INITIAL_STATUS_NAMES.contains(norm);
    }

    public static boolean isExternalNewBlocked(WorkitemFacts item) {
        if (item == null) {
            return false;
        }
        if (isExternalTerminal(item.externalSourceLifecycle(), item.externalSourceStatusName())) {
            return true;
        }
        if (item.externalSyncStatus() != null && !item.externalSyncStatus().isBlank()
                && !"HEALTHY".equalsIgnoreCase(item.externalSyncStatus().trim())) {
            return !isExternalInitialStatus(item.externalSourceStatusName());
        }
        return false;
    }

    public static boolean matchesScope(WorkitemFacts item, ScopeConfig scope) {
        if (scope == null || !scope.isActive()) {
            return true;
        }
        if (scope.workitemIds() != null && !scope.workitemIds().isEmpty()) {
            if (scope.workitemIds().contains(item.id())) {
                return true;
            }
            // If ID whitelist is the only rule, non-listed items are out of scope.
            boolean hasOtherRules = (scope.tags() != null && !scope.tags().isEmpty())
                    || (scope.workTypes() != null && !scope.workTypes().isEmpty())
                    || scope.maxPriority() != null
                    || (scope.titleKeywords() != null && !scope.titleKeywords().isEmpty());
            if (!hasOtherRules) {
                return false;
            }
        }
        if (scope.workTypes() != null && !scope.workTypes().isEmpty()) {
            String wt = item.workType() == null ? "" : item.workType().trim().toUpperCase(Locale.ROOT);
            if (!scope.workTypes().contains(wt)) {
                return false;
            }
        }
        if (scope.maxPriority() != null) {
            if (item.priority() == null || item.priority() > scope.maxPriority()) {
                return false;
            }
        }
        if (scope.tags() != null && !scope.tags().isEmpty()) {
            List<String> itemTags = item.tags() == null ? List.of() : item.tags();
            boolean anyTag = false;
            for (String required : scope.tags()) {
                for (String existing : itemTags) {
                    if (existing != null && existing.equalsIgnoreCase(required)) {
                        anyTag = true;
                        break;
                    }
                }
                if (anyTag) {
                    break;
                }
            }
            if (!anyTag) {
                return false;
            }
        }
        if (scope.titleKeywords() != null && !scope.titleKeywords().isEmpty()) {
            String lowerTitle = item.title() == null ? "" : item.title().toLowerCase(Locale.ROOT);
            boolean anyKw = false;
            for (String kw : scope.titleKeywords()) {
                if (kw != null && !kw.isBlank() && lowerTitle.contains(kw.toLowerCase(Locale.ROOT))) {
                    anyKw = true;
                    break;
                }
            }
            if (!anyKw) {
                return false;
            }
        }
        return true;
    }

    public static Evaluation evaluate(
            WorkitemFacts item,
            QuickDecisionService.Card card,
            Guard guard,
            Config config,
            long nowMillis
    ) {
        Evaluation base = evaluateUnmuted(item, card, guard, config, nowMillis);
        if (guard != null && guard.muted()) {
            String reason = guard.muteReason() != null && !guard.muteReason().isBlank()
                    ? guard.muteReason()
                    : base.blockReason();
            return new Evaluation(
                    AutopilotModels.CLS_MUTED,
                    base.classification(),
                    false,
                    reason,
                    "MUTED",
                    base.targetAgentId(),
                    base.targetAgentName(),
                    base.recommendedOptionIndex(),
                    base.recommendedOptionLabel()
            );
        }
        return base;
    }

    private static Evaluation evaluateUnmuted(
            WorkitemFacts item,
            QuickDecisionService.Card card,
            Guard guard,
            Config config,
            long nowMillis
    ) {
        if (item.hasActiveDispatch()) {
            Long runningAgent = "AGENT".equalsIgnoreCase(item.assigneeType()) ? item.assigneeRef() : null;
            return new Evaluation(
                    AutopilotModels.CLS_RUNNING,
                    null,
                    false,
                    null,
                    "RUNNING",
                    runningAgent,
                    runningAgent != null ? item.assigneeName() : null,
                    null,
                    null
            );
        }

        if (isExternalTerminal(item.externalSourceLifecycle(), item.externalSourceStatusName())) {
            return new Evaluation(
                    AutopilotModels.CLS_UNAVAILABLE,
                    null,
                    false,
                    "External source status is already terminal: " + item.externalSourceStatusName(),
                    "EXTERNAL_TERMINAL",
                    null,
                    null,
                    null,
                    null
            );
        }

        // Unstarted NEW workitem eligible for first-time delivery start.
        if (("NEW".equalsIgnoreCase(item.statusCategory()) || "INIT".equalsIgnoreCase(item.statusCategory()))
                && !item.hasAnyDispatch()
                && !item.hasScheduledStart()
                && !item.pendingDecision()
                && !item.progressAvailable()
                && !("AGENT".equalsIgnoreCase(item.assigneeType()) && item.assigneeRef() != null)) {
            if (isExternalNewBlocked(item)) {
                return new Evaluation(
                        AutopilotModels.CLS_UNAVAILABLE,
                        null,
                        false,
                        "External source status is unmapped or non-initial: " + item.externalSourceStatusName(),
                        "EXTERNAL_STATUS_UNMAPPED",
                        null,
                        null,
                        null,
                        null
                );
            }
            return new Evaluation(
                    AutopilotModels.CLS_NEW_UNSTARTED,
                    null,
                    true,
                    null,
                    "NEW_UNSTARTED",
                    null,
                    null,
                    null,
                    null
            );
        }

        if (card == null) {
            // In-flight or assigned NEW item without an active quick-decision subject.
            Long agentId = "AGENT".equalsIgnoreCase(item.assigneeType()) ? item.assigneeRef() : null;
            return new Evaluation(
                    AutopilotModels.CLS_UNAVAILABLE,
                    null,
                    false,
                    null,
                    "NO_SUBJECT",
                    agentId,
                    agentId != null ? item.assigneeName() : null,
                    null,
                    null
            );
        }

        String state = card.state() == null ? "UNAVAILABLE" : card.state().toUpperCase(Locale.ROOT);
        Long defaultTargetId;
        String defaultTargetName;
        if (card.receiver() != null) {
            defaultTargetId = card.receiver().id();
            defaultTargetName = card.receiver().name();
        } else if ("AGENT".equalsIgnoreCase(item.assigneeType())) {
            defaultTargetId = item.assigneeRef();
            defaultTargetName = item.assigneeName();
        } else {
            defaultTargetId = null;
            defaultTargetName = null;
        }

        if ("IDLE".equals(state)) {
            return new Evaluation(
                    AutopilotModels.CLS_IDLE_NEEDS_GEN,
                    null,
                    false,
                    null,
                    "CARD_IDLE",
                    defaultTargetId,
                    defaultTargetName,
                    null,
                    null
            );
        }

        if ("QUEUED".equals(state) || "GENERATING".equals(state)) {
            return new Evaluation(
                    AutopilotModels.CLS_GENERATING,
                    null,
                    false,
                    null,
                    "CARD_GENERATING",
                    defaultTargetId,
                    defaultTargetName,
                    null,
                    null
            );
        }

        if (!"READY".equals(state)) {
            return new Evaluation(
                    AutopilotModels.CLS_UNAVAILABLE,
                    null,
                    false,
                    card.autoBlockReason(),
                    "CARD_" + state,
                    defaultTargetId,
                    defaultTargetName,
                    null,
                    null
            );
        }

        List<DecisionSuggestions.Option> options = card.options() == null ? List.of() : card.options();
        Integer recIdx = card.recommendedOptionIndex();
        if (recIdx == null && !options.isEmpty()) {
            recIdx = 0;
        }
        DecisionSuggestions.Option recOption = (recIdx != null && recIdx >= 0 && recIdx < options.size())
                ? options.get(recIdx)
                : null;
        String recLabel = recOption == null ? null : recOption.label();
        Long targetAgentId = (recOption != null && recOption.targetAgentId() != null)
                ? recOption.targetAgentId()
                : defaultTargetId;
        String targetAgentName = (recOption != null && recOption.targetAgentName() != null)
                ? recOption.targetAgentName()
                : defaultTargetName;

        // Hard safety gate: APPROVAL is always human decision.
        if ("APPROVAL".equalsIgnoreCase(card.kind())) {
            return new Evaluation(
                    AutopilotModels.CLS_HUMAN_DECISION,
                    null,
                    false,
                    card.autoBlockReason(),
                    "APPROVAL_REQUIRED",
                    targetAgentId,
                    targetAgentName,
                    null,
                    null
            );
        }

        String nextOwner = card.nextOwner() == null ? "" : card.nextOwner().toUpperCase(Locale.ROOT);
        if ("HUMAN_ACTION".equals(nextOwner)) {
            return new Evaluation(
                    AutopilotModels.CLS_HUMAN_ACTION,
                    null,
                    false,
                    card.autoBlockReason(),
                    "HUMAN_ACTION",
                    targetAgentId,
                    targetAgentName,
                    recIdx,
                    recLabel
            );
        }

        if ("HUMAN_DECISION".equals(nextOwner) || !card.autoExecutable() || !"AUTO_AGENT".equals(nextOwner)) {
            return new Evaluation(
                    AutopilotModels.CLS_HUMAN_DECISION,
                    null,
                    false,
                    card.autoBlockReason(),
                    "HUMAN_DECISION",
                    targetAgentId,
                    targetAgentName,
                    recIdx,
                    recLabel
            );
        }

        if (recOption == null || recOption.isHumanAction()) {
            return new Evaluation(
                    AutopilotModels.CLS_HUMAN_ACTION,
                    null,
                    false,
                    card.autoBlockReason(),
                    "RECOMMENDED_OPTION_HUMAN",
                    targetAgentId,
                    targetAgentName,
                    recIdx,
                    recLabel
            );
        }

        // Circuit breaker check
        if (guard != null && (guard.circuitBroken()
                || (config != null && config.circuitBreakerLimit() > 0
                && guard.consecutiveAutoCount() >= config.circuitBreakerLimit()))) {
            return new Evaluation(
                    AutopilotModels.CLS_CIRCUIT_BROKEN,
                    null,
                    false,
                    null,
                    "CIRCUIT_BROKEN",
                    targetAgentId,
                    targetAgentName,
                    recIdx,
                    recLabel
            );
        }

        // Duplicate decision or cooldown check
        if (guard != null && guard.lastDecisionId() != null && Objects.equals(guard.lastDecisionId(), card.id())) {
            return new Evaluation(
                    AutopilotModels.CLS_AUTO_READY,
                    null,
                    false,
                    null,
                    "DUPLICATE_DECISION",
                    targetAgentId,
                    targetAgentName,
                    recIdx,
                    recLabel
            );
        }

        if (guard != null && guard.lastAutoDispatchAt() != null && config != null && config.cooldownSeconds() > 0) {
            long elapsedSec = (nowMillis - guard.lastAutoDispatchAt().getTime()) / 1000L;
            if (elapsedSec < config.cooldownSeconds()) {
                return new Evaluation(
                        AutopilotModels.CLS_AUTO_READY,
                        null,
                        false,
                        null,
                        "COOLDOWN",
                        targetAgentId,
                        targetAgentName,
                        recIdx,
                        recLabel
                );
            }
        }

        return new Evaluation(
                AutopilotModels.CLS_AUTO_READY,
                null,
                true,
                null,
                null,
                targetAgentId,
                targetAgentName,
                recIdx,
                recLabel
        );
    }

    /**
     * Computes monitored idle slots across a multi-executor pool sharing an agent:
     * idle = max(0, min(monitoredCapacity, totalOnlineCapacity - totalActiveDispatches)).
     */
    public static int computeAgentMonitoredIdleSlots(int totalOnlineCapacity, int monitoredCapacity, int totalActiveDispatches) {
        int totalIdle = Math.max(0, totalOnlineCapacity - Math.max(0, totalActiveDispatches));
        return Math.max(0, Math.min(monitoredCapacity, totalIdle));
    }

    public static boolean isPlatformAgentKind(String agentKind) {
        return agentKind != null && "PLATFORM".equalsIgnoreCase(agentKind.trim());
    }

    public static Set<String> activeDispatchStatuses() {
        return Set.of("PENDING", "PACKAGING", "DISPATCHED", "ACKED", "RUNNING", "PAUSING", "WAITING_FOR_PAUSE");
    }
}
