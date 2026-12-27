package com.aliyun.autowonder.dispatch.autopilot;

import com.aliyun.autowonder.json.JSONObject;
import com.aliyun.autowonder.workitem.decision.QuickDecisionService;

import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Strongly-typed models and DTOs for workspace-level Slot Autopilot.
 */
public final class AutopilotModels {

    private AutopilotModels() {}

    public static final String MODE_DRY_RUN = "DRY_RUN";
    public static final String MODE_LIVE = "LIVE";

    public static final String SCOPE_ALL = "ALL";
    public static final String SCOPE_STRICT = "STRICT";
    public static final String SCOPE_PRIORITY_FIRST = "PRIORITY_FIRST";

    public static final String CLS_AUTO_READY = "AUTO_READY";
    public static final String CLS_NEW_UNSTARTED = "NEW_UNSTARTED";
    public static final String CLS_HUMAN_DECISION = "HUMAN_DECISION";
    public static final String CLS_HUMAN_ACTION = "HUMAN_ACTION";
    public static final String CLS_IDLE_NEEDS_GEN = "IDLE_NEEDS_GEN";
    public static final String CLS_GENERATING = "GENERATING";
    public static final String CLS_UNAVAILABLE = "UNAVAILABLE";
    public static final String CLS_RUNNING = "RUNNING";
    public static final String CLS_MUTED = "MUTED";
    public static final String CLS_CIRCUIT_BROKEN = "CIRCUIT_BROKEN";

    public record ScopeConfig(
            String mode,
            List<Long> workitemIds,
            List<String> tags,
            List<String> workTypes,
            Integer maxPriority,
            List<String> titleKeywords
    ) {
        public static ScopeConfig defaultScope() {
            return new ScopeConfig(SCOPE_ALL, List.of(), List.of(), List.of(), null, List.of());
        }

        public ScopeConfig normalized() {
            String m = mode == null ? SCOPE_ALL : mode.trim().toUpperCase(Locale.ROOT);
            if (!SCOPE_ALL.equals(m) && !SCOPE_STRICT.equals(m) && !SCOPE_PRIORITY_FIRST.equals(m)) {
                m = SCOPE_ALL;
            }
            List<Long> ids = workitemIds == null ? List.of()
                    : workitemIds.stream().filter(Objects::nonNull).filter(v -> v > 0).distinct().toList();
            List<String> cleanTags = cleanStrings(tags, false);
            List<String> cleanTypes = cleanStrings(workTypes, true);
            List<String> cleanKeywords = cleanStrings(titleKeywords, false);
            Integer maxP = maxPriority;
            if (maxP != null && (maxP < 0 || maxP > 4)) {
                maxP = null;
            }
            return new ScopeConfig(m, ids, cleanTags, cleanTypes, maxP, cleanKeywords);
        }

        public boolean hasRules() {
            return !workitemIds.isEmpty() || !tags.isEmpty() || !workTypes.isEmpty()
                    || maxPriority != null || !titleKeywords.isEmpty();
        }

        public boolean isActive() {
            return !SCOPE_ALL.equals(mode) && hasRules();
        }

        private static List<String> cleanStrings(List<String> raw, boolean upper) {
            if (raw == null || raw.isEmpty()) {
                return List.of();
            }
            LinkedHashSet<String> out = new LinkedHashSet<>();
            for (String item : raw) {
                if (item == null) {
                    continue;
                }
                String trimmed = item.trim();
                if (!trimmed.isEmpty()) {
                    out.add(upper ? trimmed.toUpperCase(Locale.ROOT) : trimmed);
                }
            }
            return new ArrayList<>(out);
        }
    }

    public record Config(
            long tenantId,
            boolean enabled,
            String mode,
            int pollIntervalSeconds,
            int maxDispatchesPerTick,
            int cooldownSeconds,
            int circuitBreakerLimit,
            boolean autoPrepareIdleCards,
            int maxPreparesPerTick,
            List<Long> monitoredExecutorIds,
            List<Long> autoStartNewExecutorIds,
            ScopeConfig scope,
            Long operatorUserId,
            Long updatedBy,
            Date lastTickAt,
            JSONObject lastTickSummary
    ) {
        public static Config defaultFor(long tenantId) {
            return new Config(
                    tenantId,
                    false,
                    MODE_LIVE,
                    20,
                    3,
                    180,
                    3,
                    true,
                    3,
                    List.of(),
                    List.of(),
                    ScopeConfig.defaultScope(),
                    null,
                    null,
                    null,
                    null
            );
        }

        public boolean isLive() {
            return true;
        }
    }

    public record Guard(
            long tenantId,
            long workitemId,
            boolean muted,
            String muteReason,
            Long mutedBy,
            Date lastAutoDispatchAt,
            Integer lastAutoVersion,
            Long lastDecisionId,
            int consecutiveAutoCount,
            boolean circuitBroken,
            int failedRetryCount
    ) {
        public static Guard empty(long tenantId, long workitemId) {
            return new Guard(tenantId, workitemId, false, null, null, null, null, null, 0, false, 0);
        }
    }

    public record AuditEvent(
            long id,
            long tenantId,
            Long workitemId,
            String workitemTitle,
            Long executorId,
            String executorName,
            Long agentId,
            String agentName,
            Long actorUserId,
            String eventType,
            String summary,
            JSONObject details,
            Date createdAt
    ) {}

    public record ExecutorSlotVO(
            long id,
            String name,
            Long agentId,
            String agentName,
            String agentKind,
            String status,
            String clientKind,
            String model,
            String modelName,
            String hostname,
            List<Long> squadIds,
            List<String> squadNames,
            int maxConcurrentDispatches,
            int activeDispatches,
            int idleSlots,
            List<Long> runningWorkitemIds,
            boolean monitored,
            boolean autoStartNew,
            boolean platformDecisionOnly
    ) {}

    public record AgentOptionVO(
            long id,
            String name,
            String kind,
            boolean online
    ) {}

    public record WorkitemEntryVO(
            long id,
            String title,
            String workType,
            Integer priority,
            String statusName,
            String statusCategory,
            String assigneeType,
            Long assigneeRef,
            String assigneeName,
            String executionStatus,
            Boolean pendingDecision,
            Boolean progressAvailable,
            Integer version,
            List<String> tags,
            Date gmtModified,
            String classification,
            String mutedFrom,
            boolean inScope,
            boolean pinned,
            boolean canAutoDispatch,
            String blockReason,
            String blockReasonCode,
            Long targetAgentId,
            String targetAgentName,
            Integer recommendedOptionIndex,
            String recommendedOptionLabel,
            QuickDecisionService.Card card,
            Guard guard
    ) {}

    public record ScopeStatsVO(
            String mode,
            boolean active,
            int totalScanned,
            int inScopeCount,
            int outOfScopeCount,
            int pinnedCount
    ) {}

    public record StatsVO(
            int totalExecutors,
            int onlineExecutors,
            int monitoredExecutors,
            int totalSlots,
            int usedSlots,
            int idleSlots,
            int totalWorkitems,
            int autoReady,
            int newUnstarted,
            int humanDecision,
            int humanAction,
            int idleNeedsGen,
            int generating,
            int unavailable,
            int running,
            int muted,
            int circuitBroken,
            /** RUNNING workitems inside the autopilot scope. */
            int runningInScope,
            /** Distinct workitems executing anywhere in the workspace (= inScope + outOfScope + muted). */
            int workspaceRunning,
            /** Executing workitems outside the autopilot scope or queue. */
            int runningOutOfScope,
            /** Executing workitems marked for long-term follow-up. */
            int runningMuted
    ) {}

    public record SnapshotVO(
            long workspaceId,
            Date syncedAt,
            Config config,
            StatsVO stats,
            ScopeStatsVO scopeStats,
            List<ExecutorSlotVO> executors,
            List<AgentOptionVO> agents,
            List<WorkitemEntryVO> workitems,
            List<AuditEvent> auditLogs
    ) {}

    public record UpdateConfigRequest(
            Boolean enabled,
            String mode,
            Integer pollIntervalSeconds,
            Integer maxDispatchesPerTick,
            Integer cooldownSeconds,
            Integer circuitBreakerLimit,
            Boolean autoPrepareIdleCards,
            Integer maxPreparesPerTick,
            List<Long> monitoredExecutorIds,
            List<Long> autoStartNewExecutorIds,
            ScopeConfig scope
    ) {}

    public record ApplyOptionRequest(
            long decisionId,
            int revision,
            String action,
            Integer optionIndex,
            String text,
            Long agentId
    ) {}

    public record HumanResolvedRequest(
            long decisionId,
            int revision,
            Integer optionIndex
    ) {}

    public record CustomInstructRequest(
            long agentId,
            String text,
            Long decisionId,
            Integer revision,
            String cardKind,
            boolean viaCommentOnly
    ) {}

    public record StartWorkitemRequest(
            Long agentId,
            Long squadId
    ) {}

    public record MuteRequest(
            boolean muted,
            String reason
    ) {}

    public record PinRequest(
            boolean pinned
    ) {}

    public record TickSummary(
            String trigger,
            String mode,
            boolean executeDispatch,
            int idleSlots,
            int dispatched,
            int startedNew,
            int dryRunMatches,
            int preparedCards,
            int skipped,
            String note,
            Map<String, Object> extra
    ) {}
}
