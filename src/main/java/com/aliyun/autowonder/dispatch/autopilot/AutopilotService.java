package com.aliyun.autowonder.dispatch.autopilot;

import com.aliyun.autowonder.access.WorkspaceAccessLevel;
import com.aliyun.autowonder.access.WorkspaceDomain;
import com.aliyun.autowonder.agent.AgentDO;
import com.aliyun.autowonder.agent.AgentDao;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.common.i18n.SystemMessages;
import com.aliyun.autowonder.dispatch.DispatchDO;
import com.aliyun.autowonder.dispatch.DispatchDao;
import com.aliyun.autowonder.dispatch.DispatchService;
import com.aliyun.autowonder.dispatch.DispatchStatus;
import com.aliyun.autowonder.dispatch.autopilot.AutopilotContract.Evaluation;
import com.aliyun.autowonder.dispatch.autopilot.AutopilotContract.WorkitemFacts;
import com.aliyun.autowonder.dispatch.autopilot.AutopilotModels.*;
import com.aliyun.autowonder.executor.ExecutorDO;
import com.aliyun.autowonder.executor.ExecutorDao;
import com.aliyun.autowonder.executor.ExecutorLaunchConfigService;
import com.aliyun.autowonder.executor.ExecutorService;
import com.aliyun.autowonder.executor.dto.ExecutorVO;
import com.aliyun.autowonder.guidance.GuidanceService;
import com.aliyun.autowonder.integration.common.ExternalWorkitemLinkDO;
import com.aliyun.autowonder.integration.common.ExternalWorkitemLinkDao;
import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.json.JSONArray;
import com.aliyun.autowonder.json.JSONObject;
import com.aliyun.autowonder.mcp.WorkitemStartService;
import com.aliyun.autowonder.statemachine.StatusNodeDO;
import com.aliyun.autowonder.statemachine.StatusNodeDao;
import com.aliyun.autowonder.user.UserDO;
import com.aliyun.autowonder.user.UserDao;
import com.aliyun.autowonder.websocket.PresenceManager;
import com.aliyun.autowonder.workitem.WorkitemClassificationEvaluator;
import com.aliyun.autowonder.workitem.WorkitemDO;
import com.aliyun.autowonder.workitem.WorkitemDao;
import com.aliyun.autowonder.workitem.decision.QuickDecisionService;
import com.aliyun.autowonder.workspace.WorkspaceService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Core platform service for workspace-level Slot Autopilot.
 *
 * <p>Provides real-time slot visibility, contract-driven automatic slot filling, NEW workitem
 * auto-start, guarded quick-decision preparation, and collaborative human triage controls.
 */
@Service
@RequiredArgsConstructor
public class AutopilotService {

    private static final Logger log = LoggerFactory.getLogger(AutopilotService.class);
    private static final int MAX_SCANNED_IN_FLIGHT = 500;
    private static final int MAX_SCANNED_NEW = 200;
    private static final int DEFAULT_AUDIT_LIMIT = 80;
    private static final long UNAVAILABLE_REVIVE_COOLDOWN_MS = 300_000L;

    private final AutopilotStore store;
    private final ExecutorService executorService;
    private final ExecutorDao executorDao;
    private final PresenceManager presenceManager;
    private final AgentDao agentDao;
    private final UserDao userDao;
    private final WorkitemDao workitemDao;
    private final StatusNodeDao statusNodeDao;
    private final DispatchDao dispatchDao;
    private final QuickDecisionService quickDecisionService;
    private final WorkitemStartService workitemStartService;
    private final GuidanceService guidanceService;
    private final WorkspaceService workspaceService;
    private final ExternalWorkitemLinkDao externalWorkitemLinkDao;

    private final Map<String, Long> lastUnavailableReviveAt = new java.util.concurrent.ConcurrentHashMap<>();

    public SnapshotVO getSnapshot(long tenantId, long userId) {
        Config config = store.loadConfig(tenantId);
        return buildSnapshot(tenantId, userId, config);
    }

    public SnapshotVO updateConfig(long tenantId, long userId, UpdateConfigRequest req) {
        Config existing = store.loadConfig(tenantId);
        boolean nextEnabled = req.enabled() != null ? req.enabled() : existing.enabled();
        String nextMode = AutopilotModels.MODE_LIVE;
        int pollSec = clamp(req.pollIntervalSeconds(), existing.pollIntervalSeconds(), 10, 300);
        int maxDispatches = clamp(req.maxDispatchesPerTick(), existing.maxDispatchesPerTick(), 1, 20);
        int cooldown = clamp(req.cooldownSeconds(), existing.cooldownSeconds(), 30, 3600);
        int breaker = clamp(req.circuitBreakerLimit(), existing.circuitBreakerLimit(), 1, 20);
        boolean autoPrep = req.autoPrepareIdleCards() != null
                ? req.autoPrepareIdleCards() : existing.autoPrepareIdleCards();
        int maxPrep = clamp(req.maxPreparesPerTick(), existing.maxPreparesPerTick(), 0, 10);

        List<Long> monitored = req.monitoredExecutorIds() != null
                ? sanitizePositiveIds(req.monitoredExecutorIds())
                : existing.monitoredExecutorIds();
        List<Long> autoStartNew = req.autoStartNewExecutorIds() != null
                ? sanitizePositiveIds(req.autoStartNewExecutorIds())
                : existing.autoStartNewExecutorIds();
        ScopeConfig scope = req.scope() != null ? req.scope().normalized() : existing.scope();

        // Record the explicit human operator whenever enabling or switching mode.
        Long operatorUserId = existing.operatorUserId();
        if (nextEnabled || operatorUserId == null || !Objects.equals(existing.mode(), nextMode)) {
            operatorUserId = userId;
        }

        Config updated = new Config(
                tenantId,
                nextEnabled,
                nextMode,
                pollSec,
                maxDispatches,
                cooldown,
                breaker,
                autoPrep,
                maxPrep,
                monitored,
                autoStartNew,
                scope,
                operatorUserId,
                userId,
                existing.lastTickAt(),
                existing.lastTickSummary()
        );
        Config saved = store.saveConfig(updated);

        JSONObject details = new JSONObject();
        details.put("enabled", saved.enabled());
        details.put("mode", saved.mode());
        details.put("monitoredExecutorIds", saved.monitoredExecutorIds());
        details.put("autoStartNewExecutorIds", saved.autoStartNewExecutorIds());
        details.put("scopeMode", saved.scope().mode());
        store.addAudit(
                tenantId,
                "CONFIG_UPDATED",
                SystemMessages.render("autopilot.audit.config_updated",
                        new Object[]{saved.enabled() ? "ON" : "OFF", saved.monitoredExecutorIds().size()},
                        "Updated autopilot config"),
                null, null, null, null, null, null, userId, details
        );
        return buildSnapshot(tenantId, userId, saved);
    }

    public TickSummary runTick(long tenantId, Long explicitUserId, String trigger, boolean executeDispatch) {
        Config config = store.loadConfig(tenantId);
        Long actorUserId = explicitUserId != null ? explicitUserId : config.operatorUserId();
        if (actorUserId == null) {
            return recordTick(tenantId, new TickSummary(
                    trigger, config.mode(), executeDispatch, 0, 0, 0, 0, 0, 0,
                    "NO_OPERATOR", Map.of()
            ));
        }

        // Verify the authorizing operator still holds write permissions in DISPATCH and WORKITEM domains.
        if (executeDispatch && !hasDispatchAuthority(tenantId, actorUserId)) {
            store.addAudit(
                    tenantId,
                    "AUTHORITY_BLOCKED",
                    SystemMessages.render("autopilot.audit.authority_blocked", null,
                            "Autopilot operator lacks DISPATCH/WORKITEM write permission"),
                    null, null, null, null, null, null, actorUserId, null
            );
            return recordTick(tenantId, new TickSummary(
                    trigger, config.mode(), true, 0, 0, 0, 0, 0, 0,
                    "OPERATOR_UNAUTHORIZED", Map.of("operatorUserId", actorUserId)
            ));
        }

        SnapshotVO snapshot = buildSnapshot(tenantId, actorUserId, config);
        if (!executeDispatch) {
            return recordTick(tenantId, new TickSummary(
                    trigger, config.mode(), false, snapshot.stats().idleSlots(),
                    0, 0, 0, 0, 0, "SYNC_ONLY", Map.of()
            ));
        }

        int remainingDispatchBudget = config.maxDispatchesPerTick();
        int dispatched = 0;
        int startedNew = 0;
        int preparedCards = 0;
        int skipped = 0;

        // Track remaining monitored idle slots per agentId across online executors.
        Map<Long, List<ExecutorSlotVO>> monitoredOnlineByAgent = new LinkedHashMap<>();
        Map<Long, Integer> idleSlotsByAgent = new LinkedHashMap<>();
        Map<Long, List<ExecutorSlotVO>> allOnlineByAgent = new LinkedHashMap<>();

        for (ExecutorSlotVO exec : snapshot.executors()) {
            if (!"ONLINE".equalsIgnoreCase(exec.status()) || exec.agentId() == null || exec.platformDecisionOnly()) {
                continue;
            }
            allOnlineByAgent.computeIfAbsent(exec.agentId(), k -> new ArrayList<>()).add(exec);
            if (exec.monitored()) {
                monitoredOnlineByAgent.computeIfAbsent(exec.agentId(), k -> new ArrayList<>()).add(exec);
            }
        }

        for (Map.Entry<Long, List<ExecutorSlotVO>> entry : monitoredOnlineByAgent.entrySet()) {
            long agentId = entry.getKey();
            List<ExecutorSlotVO> agentOnline = allOnlineByAgent.getOrDefault(agentId, List.of());
            int totalOnlineCap = agentOnline.stream().mapToInt(ExecutorSlotVO::maxConcurrentDispatches).sum();
            int monitoredCap = entry.getValue().stream().mapToInt(ExecutorSlotVO::maxConcurrentDispatches).sum();
            int totalActive = agentOnline.stream().mapToInt(ExecutorSlotVO::activeDispatches).sum();
            int agentIdle = AutopilotContract.computeAgentMonitoredIdleSlots(totalOnlineCap, monitoredCap, totalActive);
            idleSlotsByAgent.put(agentId, agentIdle);
        }

        // Priority-sorted candidates: pinned & in-scope first, then priority asc, then recently updated desc.
        List<WorkitemEntryVO> ordered = new ArrayList<>(snapshot.workitems());
        ordered.sort(workitemDispatchComparator());

        // Phase 1: Fill idle slots with AUTO_READY workitems first.
        for (WorkitemEntryVO item : ordered) {
            if (remainingDispatchBudget <= 0) {
                break;
            }
            if (!AutopilotModels.CLS_AUTO_READY.equals(item.classification()) || !item.canAutoDispatch()) {
                continue;
            }
            if (AutopilotModels.SCOPE_STRICT.equals(config.scope().mode()) && config.scope().isActive() && !item.inScope()) {
                continue;
            }
            Long targetAgentId = item.targetAgentId();
            if (targetAgentId == null) {
                skipped++;
                continue;
            }
            int available = idleSlotsByAgent.getOrDefault(targetAgentId, 0);
            if (available <= 0) {
                continue;
            }

            ExecutorSlotVO chosenExec = pickBestExecutor(monitoredOnlineByAgent.get(targetAgentId));
            QuickDecisionService.Card card = item.card();
            if (card == null || item.recommendedOptionIndex() == null) {
                skipped++;
                continue;
            }

            try {
                QuickDecisionService.Command cmd = new QuickDecisionService.Command(
                        card.id(),
                        card.revision(),
                        "option",
                        item.recommendedOptionIndex(),
                        null,
                        null,
                        targetAgentId
                );
                quickDecisionService.act(tenantId, item.id(), actorUserId, cmd);
                dispatched++;
                remainingDispatchBudget--;
                idleSlotsByAgent.put(targetAgentId, available - 1);

                Guard prevGuard = store.loadGuard(tenantId, item.id());
                int nextConsecutive = prevGuard.consecutiveAutoCount() + 1;
                boolean tripBreaker = config.circuitBreakerLimit() > 0 && nextConsecutive >= config.circuitBreakerLimit();
                store.saveGuard(new Guard(
                        tenantId,
                        item.id(),
                        prevGuard.muted(),
                        prevGuard.muteReason(),
                        prevGuard.mutedBy(),
                        new Date(),
                        item.version(),
                        card.id(),
                        nextConsecutive,
                        tripBreaker,
                        0
                ));

                store.addAudit(
                        tenantId,
                        "AUTO_DISPATCHED",
                        SystemMessages.render("autopilot.audit.auto_dispatched",
                                new Object[]{item.id(), safeStr(item.recommendedOptionLabel())},
                                "Auto-dispatched #" + item.id()),
                        item.id(), item.title(),
                        chosenExec == null ? null : chosenExec.id(),
                        chosenExec == null ? null : chosenExec.name(),
                        targetAgentId, item.targetAgentName(), actorUserId,
                        new JSONObject()
                                .fluentPut("decisionId", card.id())
                                .fluentPut("revision", card.revision())
                                .fluentPut("optionIndex", item.recommendedOptionIndex())
                                .fluentPut("consecutiveAutoCount", nextConsecutive)
                );
            } catch (RuntimeException ex) {
                skipped++;
                log.warn("Autopilot dispatch failed tenant={} workitem={}", tenantId, item.id(), ex);
                store.addAudit(
                        tenantId,
                        "AUTO_DISPATCH_FAILED",
                        SystemMessages.render("autopilot.audit.auto_dispatch_failed",
                                new Object[]{item.id(), safeStr(ex.getMessage())},
                                "Auto-dispatch failed for #" + item.id()),
                        item.id(), item.title(),
                        chosenExec == null ? null : chosenExec.id(),
                        chosenExec == null ? null : chosenExec.name(),
                        targetAgentId, item.targetAgentName(), actorUserId,
                        new JSONObject().fluentPut("error", ex.getMessage())
                );
            }
        }

        // Phase 2: Fill remaining idle slots on autoStartNew executors with NEW_UNSTARTED workitems.
        List<ExecutorSlotVO> starterExecutors = snapshot.executors().stream()
                .filter(e -> "ONLINE".equalsIgnoreCase(e.status())
                        && e.monitored()
                        && e.autoStartNew()
                        && !e.platformDecisionOnly()
                        && e.agentId() != null
                        && e.squadIds() != null && !e.squadIds().isEmpty())
                .sorted(Comparator.comparingInt(ExecutorSlotVO::idleSlots).reversed())
                .toList();

        if (remainingDispatchBudget > 0 && !starterExecutors.isEmpty()) {
            for (WorkitemEntryVO item : ordered) {
                if (remainingDispatchBudget <= 0) {
                    break;
                }
                if (!AutopilotModels.CLS_NEW_UNSTARTED.equals(item.classification()) || !item.canAutoDispatch()) {
                    continue;
                }
                if (AutopilotModels.SCOPE_STRICT.equals(config.scope().mode()) && config.scope().isActive() && !item.inScope()) {
                    continue;
                }
                ExecutorSlotVO starter = null;
                for (ExecutorSlotVO candidate : starterExecutors) {
                    if (idleSlotsByAgent.getOrDefault(candidate.agentId(), 0) > 0) {
                        starter = candidate;
                        break;
                    }
                }
                if (starter == null) {
                    break;
                }

                long squadId = starter.squadIds().get(0);
                try {
                    WorkitemStartService.StartResult sr = workitemStartService.start(
                            tenantId, item.id(), squadId, starter.agentId(), actorUserId);
                    if (sr.started()) {
                        startedNew++;
                        remainingDispatchBudget--;
                        idleSlotsByAgent.put(starter.agentId(), idleSlotsByAgent.get(starter.agentId()) - 1);
                        store.addAudit(
                                tenantId,
                                "AUTO_STARTED_NEW",
                                SystemMessages.render("autopilot.audit.auto_started_new",
                                        new Object[]{item.id(), safeStr(starter.agentName())},
                                        "Auto-started NEW #" + item.id()),
                                item.id(), item.title(),
                                starter.id(), starter.name(),
                                starter.agentId(), starter.agentName(), actorUserId,
                                new JSONObject().fluentPut("squadId", squadId).fluentPut("reason", sr.reason())
                        );
                    } else {
                        skipped++;
                        store.addAudit(
                                tenantId,
                                "AUTO_START_SKIPPED",
                                SystemMessages.render("autopilot.audit.auto_start_skipped",
                                        new Object[]{item.id(), safeStr(sr.reason())},
                                        "Skipped starting #" + item.id() + ": " + sr.reason()),
                                item.id(), item.title(),
                                starter.id(), starter.name(),
                                starter.agentId(), starter.agentName(), actorUserId,
                                new JSONObject().fluentPut("reason", sr.reason())
                        );
                    }
                } catch (RuntimeException ex) {
                    skipped++;
                    log.warn("Autopilot start NEW failed tenant={} workitem={}", tenantId, item.id(), ex);
                    store.addAudit(
                            tenantId,
                            "AUTO_START_FAILED",
                            SystemMessages.render("autopilot.audit.auto_start_failed",
                                    new Object[]{item.id(), safeStr(ex.getMessage())},
                                    "Failed to start #" + item.id()),
                            item.id(), item.title(),
                            starter.id(), starter.name(),
                            starter.agentId(), starter.agentName(), actorUserId,
                            new JSONObject().fluentPut("error", ex.getMessage())
                    );
                }
            }
        }

        // Phase 3: Controlled preparation of IDLE cards & revival of stale UNAVAILABLE cards.
        // Quick-decision cards are generated exclusively by Chief of Staff (platformDecisionOnly executors).
        if (config.autoPrepareIdleCards() && config.maxPreparesPerTick() > 0) {
            boolean hasPlatformDecisionCapacity = snapshot.executors().stream()
                    .anyMatch(e -> "ONLINE".equalsIgnoreCase(e.status()) && e.platformDecisionOnly() && e.idleSlots() > 0);
            int remainingPrep = hasPlatformDecisionCapacity ? config.maxPreparesPerTick() : 0;
            long now = System.currentTimeMillis();

            for (WorkitemEntryVO item : ordered) {
                if (remainingPrep <= 0) {
                    break;
                }
                if (AutopilotModels.SCOPE_STRICT.equals(config.scope().mode()) && config.scope().isActive() && !item.inScope()) {
                    continue;
                }
                boolean isIdle = AutopilotModels.CLS_IDLE_NEEDS_GEN.equals(item.classification());
                boolean isRevivableUnavailable = AutopilotModels.CLS_UNAVAILABLE.equals(item.classification())
                        && item.card() != null && item.card().id() > 0 && item.card().canAct();
                if (!isIdle && !isRevivableUnavailable) {
                    continue;
                }

                if (isIdle && item.card() != null && item.card().canAct()) {
                    try {
                        quickDecisionService.card(tenantId, item.id(), actorUserId, null, false);
                        preparedCards++;
                        remainingPrep--;
                    } catch (RuntimeException ex) {
                        log.debug("Autopilot card prepare failed tenant={} workitem={}", tenantId, item.id(), ex);
                    }
                } else if (isRevivableUnavailable) {
                    String reviveKey = tenantId + ":" + item.id();
                    Long lastAt = lastUnavailableReviveAt.get(reviveKey);
                    if (lastAt != null && (now - lastAt) < UNAVAILABLE_REVIVE_COOLDOWN_MS) {
                        continue;
                    }
                    try {
                        quickDecisionService.act(tenantId, item.id(), actorUserId,
                                new QuickDecisionService.Command(item.card().id(), item.card().revision(),
                                        "clarify", null, null, null, null));
                        lastUnavailableReviveAt.put(reviveKey, now);
                        preparedCards++;
                        remainingPrep--;
                    } catch (RuntimeException ex) {
                        log.debug("Autopilot card revive failed tenant={} workitem={}", tenantId, item.id(), ex);
                    }
                }
            }
        }

        return recordTick(tenantId, new TickSummary(
                trigger,
                AutopilotModels.MODE_LIVE,
                true,
                snapshot.stats().idleSlots(),
                dispatched,
                startedNew,
                0,
                preparedCards,
                skipped,
                "OK",
                Map.of()
        ));
    }

    public SnapshotVO manualApply(long tenantId, long workitemId, long userId, ApplyOptionRequest req) {
        if (req == null || req.decisionId() <= 0) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "autopilot.error.invalid_decision", null,
                    "Invalid quick decision request");
        }
        String action = req.action() == null || req.action().isBlank() ? "option" : req.action().trim();
        QuickDecisionService.Command cmd = new QuickDecisionService.Command(
                req.decisionId(),
                req.revision(),
                action,
                req.optionIndex(),
                req.text(),
                null,
                req.agentId()
        );
        quickDecisionService.act(tenantId, workitemId, userId, cmd);
        resetConsecutiveAfterHumanAction(tenantId, workitemId);

        WorkitemDO item = workitemDao.findById(workitemId);
        store.addAudit(
                tenantId,
                "MANUAL_DECISION_APPLIED",
                SystemMessages.render("autopilot.audit.manual_applied",
                        new Object[]{workitemId, action},
                        "Manual decision applied on #" + workitemId),
                workitemId, item == null ? null : item.getTitle(),
                null, null, req.agentId(), null, userId,
                new JSONObject()
                        .fluentPut("decisionId", req.decisionId())
                        .fluentPut("action", action)
                        .fluentPut("optionIndex", req.optionIndex())
        );
        return getSnapshot(tenantId, userId);
    }

    public SnapshotVO markHumanResolved(long tenantId, long workitemId, long userId, HumanResolvedRequest req) {
        requireManualWriteAuthority(tenantId, userId);
        if (req == null || req.decisionId() <= 0) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "autopilot.error.invalid_decision", null,
                    "Invalid quick decision request");
        }
        QuickDecisionService.ResolvedResult resolved = quickDecisionService.markHumanResolved(
                tenantId, workitemId, userId, req.decisionId(), req.revision(), req.optionIndex());

        // Clear cooldown, duplicate-decision marker, circuit breaker, and mute so the item immediately enters AUTO_READY.
        store.saveGuard(new Guard(
                tenantId,
                workitemId,
                false,
                null,
                null,
                null,
                null,
                null,
                0,
                false,
                0
        ));

        WorkitemDO item = workitemDao.findById(workitemId);
        store.addAudit(
                tenantId,
                "HUMAN_RESOLVED",
                SystemMessages.render("autopilot.audit.human_resolved",
                        new Object[]{workitemId, safeStr(resolved.targetAgentName())},
                        "Marked #" + workitemId + " resolved by human for " + safeStr(resolved.targetAgentName())),
                workitemId, item == null ? null : item.getTitle(),
                null, null, resolved.targetAgentId(), resolved.targetAgentName(), userId,
                new JSONObject()
                        .fluentPut("decisionId", resolved.decisionId())
                        .fluentPut("revision", resolved.revision())
                        .fluentPut("optionIndex", req.optionIndex())
                        .fluentPut("optionLabel", resolved.optionLabel())
        );
        return getSnapshot(tenantId, userId);
    }

    public SnapshotVO manualCustomInstruct(long tenantId, long workitemId, long userId, CustomInstructRequest req) {
        requireManualWriteAuthority(tenantId, userId);
        if (req == null || req.agentId() <= 0 || req.text() == null || req.text().isBlank()) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "autopilot.error.invalid_instruction", null,
                    "Target agent and instruction text are required");
        }
        AgentDO agent = agentDao.findById(req.agentId());
        if (agent == null || !Objects.equals(tenantId, agent.getTenantId()) || Integer.valueOf(1).equals(agent.getIsDeleted())) {
            throw new BizException(ErrorCode.AGENT_NOT_FOUND);
        }

        String rawText = req.text().trim();
        String mentionPrefix = "@" + agent.getName() + " ";
        String formatted = rawText.startsWith("@" + agent.getName()) ? rawText : mentionPrefix + rawText;

        boolean canUseQuickDecision = !req.viaCommentOnly()
                && req.decisionId() != null && req.decisionId() > 0
                && req.revision() != null
                && !Set.of("APPROVAL", "INPUT").contains(safeStr(req.cardKind()).toUpperCase(Locale.ROOT));

        String channel = "comment_mention";
        if (canUseQuickDecision) {
            try {
                quickDecisionService.act(tenantId, workitemId, userId,
                        new QuickDecisionService.Command(
                                req.decisionId(),
                                req.revision(),
                                "custom",
                                null,
                                formatted,
                                null,
                                req.agentId()
                        ));
                channel = "quick_decision_custom";
            } catch (BizException ex) {
                if (!isDegradableCustomInstructError(ex)) {
                    throw ex;
                }
                guidanceService.addCommentWithInteraction(tenantId, workitemId, formatted,
                        List.of(), List.of(req.agentId()), userId);
                channel = "comment_mention_fallback";
            }
        } else {
            guidanceService.addCommentWithInteraction(tenantId, workitemId, formatted,
                    List.of(), List.of(req.agentId()), userId);
        }

        resetConsecutiveAfterHumanAction(tenantId, workitemId);
        WorkitemDO item = workitemDao.findById(workitemId);
        store.addAudit(
                tenantId,
                "MANUAL_CUSTOM_INSTRUCT",
                SystemMessages.render("autopilot.audit.manual_custom_instruct",
                        new Object[]{workitemId, agent.getName()},
                        "Sent custom instruction to @" + agent.getName() + " on #" + workitemId),
                workitemId, item == null ? null : item.getTitle(),
                null, null, agent.getId(), agent.getName(), userId,
                new JSONObject().fluentPut("channel", channel).fluentPut("preview", truncate(rawText, 240))
        );
        return getSnapshot(tenantId, userId);
    }

    public SnapshotVO manualStart(long tenantId, long workitemId, long userId, StartWorkitemRequest req) {
        requireManualWriteAuthority(tenantId, userId);
        Config config = store.loadConfig(tenantId);
        List<ExecutorSlotVO> executors = loadExecutorSlots(tenantId, config);
        Long agentId = req == null ? null : req.agentId();
        Long squadId = req == null ? null : req.squadId();

        ExecutorSlotVO chosen = null;
        if (agentId != null && agentId > 0) {
            for (ExecutorSlotVO exec : executors) {
                if (Objects.equals(exec.agentId(), agentId) && "ONLINE".equalsIgnoreCase(exec.status())) {
                    chosen = exec;
                    break;
                }
            }
        }
        if (chosen == null) {
            chosen = executors.stream()
                    .filter(e -> "ONLINE".equalsIgnoreCase(e.status()) && e.monitored() && e.autoStartNew()
                            && e.agentId() != null && e.squadIds() != null && !e.squadIds().isEmpty())
                    .findFirst()
                    .orElseGet(() -> executors.stream()
                            .filter(e -> "ONLINE".equalsIgnoreCase(e.status()) && !e.platformDecisionOnly()
                                    && e.agentId() != null && e.squadIds() != null && !e.squadIds().isEmpty())
                            .findFirst()
                            .orElse(null));
        }
        if (agentId == null && chosen != null) {
            agentId = chosen.agentId();
        }
        if (squadId == null && chosen != null && chosen.squadIds() != null && !chosen.squadIds().isEmpty()) {
            squadId = chosen.squadIds().get(0);
        }
        if (agentId == null || squadId == null) {
            throw BizException.keyed(ErrorCode.CONFLICT, "autopilot.error.no_starter_executor", null,
                    "No online executor with a squad is available to start this workitem");
        }

        WorkitemStartService.StartResult result = workitemStartService.start(tenantId, workitemId, squadId, agentId, userId);
        WorkitemDO item = workitemDao.findById(workitemId);
        store.addAudit(
                tenantId,
                result.started() ? "MANUAL_STARTED_NEW" : "MANUAL_START_SKIPPED",
                SystemMessages.render("autopilot.audit.manual_start",
                        new Object[]{workitemId, result.reason()},
                        "Manual start #" + workitemId + ": " + result.reason()),
                workitemId, item == null ? null : item.getTitle(),
                chosen == null ? null : chosen.id(),
                chosen == null ? null : chosen.name(),
                agentId, chosen == null ? null : chosen.agentName(), userId,
                new JSONObject().fluentPut("started", result.started()).fluentPut("reason", result.reason())
        );
        return getSnapshot(tenantId, userId);
    }

    public SnapshotVO manualPrepareCard(long tenantId, long workitemId, long userId, boolean refresh) {
        QuickDecisionService.Card current = quickDecisionService.card(tenantId, workitemId, userId, null, true);
        if (refresh && current != null && current.id() > 0 && current.canAct()
                && !"QUEUED".equalsIgnoreCase(current.state()) && !"GENERATING".equalsIgnoreCase(current.state())) {
            quickDecisionService.act(tenantId, workitemId, userId,
                    new QuickDecisionService.Command(current.id(), current.revision(), "clarify", null, null, null, null));
        } else {
            quickDecisionService.card(tenantId, workitemId, userId, null, false);
        }
        WorkitemDO item = workitemDao.findById(workitemId);
        store.addAudit(
                tenantId,
                "MANUAL_PREPARE_CARD",
                SystemMessages.render("autopilot.audit.manual_prepare",
                        new Object[]{workitemId},
                        "Triggered quick decision preparation for #" + workitemId),
                workitemId, item == null ? null : item.getTitle(),
                null, null, null, null, userId,
                new JSONObject().fluentPut("refresh", refresh)
        );
        return getSnapshot(tenantId, userId);
    }

    /**
     * Re-evaluates READY HUMAN_DECISION cards in the current workspace scope using the latest
     * auto-dispatch classification prompt without invalidating already-settled HUMAN_ACTION cards.
     */
    public SnapshotVO recheckHumanDecisions(long tenantId, long userId, int limit) {
        int maxCount = Math.max(1, Math.min(limit, 50));
        Config config = store.loadConfig(tenantId);
        SnapshotVO snapshot = buildSnapshot(tenantId, userId, config);
        int refreshed = 0;
        for (WorkitemEntryVO item : snapshot.workitems()) {
            if (refreshed >= maxCount) {
                break;
            }
            if (!AutopilotModels.CLS_HUMAN_DECISION.equals(item.classification())) {
                continue;
            }
            if (AutopilotModels.SCOPE_STRICT.equals(config.scope().mode()) && config.scope().isActive() && !item.inScope()) {
                continue;
            }
            QuickDecisionService.Card card = item.card();
            if (card == null || card.id() <= 0 || !card.canAct() || "APPROVAL".equalsIgnoreCase(card.kind())) {
                continue;
            }
            try {
                quickDecisionService.act(tenantId, item.id(), userId,
                        new QuickDecisionService.Command(card.id(), card.revision(), "clarify", null, null, null, null));
                refreshed++;
            } catch (RuntimeException ex) {
                log.debug("Autopilot bulk recheck skipped tenant={} workitem={}", tenantId, item.id(), ex);
            }
        }
        store.addAudit(
                tenantId,
                "BULK_RECHECK_DECISIONS",
                SystemMessages.render("autopilot.audit.bulk_recheck",
                        new Object[]{refreshed},
                        "Triggered re-evaluation for " + refreshed + " human-decision cards"),
                null, null, null, null, null, null, userId,
                new JSONObject().fluentPut("refreshed", refreshed)
        );
        return getSnapshot(tenantId, userId);
    }

    public SnapshotVO setMute(long tenantId, long workitemId, long userId, MuteRequest req) {
        boolean muted = req != null && req.muted();
        String reason = req == null ? null : req.reason();
        Guard current = store.loadGuard(tenantId, workitemId);
        store.saveGuard(new Guard(
                tenantId,
                workitemId,
                muted,
                muted ? reason : null,
                muted ? userId : null,
                current.lastAutoDispatchAt(),
                current.lastAutoVersion(),
                current.lastDecisionId(),
                current.consecutiveAutoCount(),
                current.circuitBroken(),
                current.failedRetryCount()
        ));
        WorkitemDO item = workitemDao.findById(workitemId);
        store.addAudit(
                tenantId,
                muted ? "WORKITEM_MUTED" : "WORKITEM_UNMUTED",
                SystemMessages.render(muted ? "autopilot.audit.muted" : "autopilot.audit.unmuted",
                        new Object[]{workitemId},
                        (muted ? "Muted #" : "Unmuted #") + workitemId),
                workitemId, item == null ? null : item.getTitle(),
                null, null, null, null, userId,
                reason == null || reason.isBlank() ? null : new JSONObject().fluentPut("reason", reason)
        );
        return getSnapshot(tenantId, userId);
    }

    public SnapshotVO resetGuard(long tenantId, long workitemId, long userId) {
        Guard current = store.loadGuard(tenantId, workitemId);
        store.saveGuard(new Guard(
                tenantId,
                workitemId,
                current.muted(),
                current.muteReason(),
                current.mutedBy(),
                null,
                null,
                null,
                0,
                false,
                0
        ));
        WorkitemDO item = workitemDao.findById(workitemId);
        store.addAudit(
                tenantId,
                "GUARD_RESET",
                SystemMessages.render("autopilot.audit.guard_reset",
                        new Object[]{workitemId},
                        "Reset autopilot circuit breaker for #" + workitemId),
                workitemId, item == null ? null : item.getTitle(),
                null, null, null, null, userId, null
        );
        return getSnapshot(tenantId, userId);
    }

    public SnapshotVO togglePin(long tenantId, long workitemId, long userId, boolean pinned) {
        Config existing = store.loadConfig(tenantId);
        ScopeConfig scope = existing.scope();
        LinkedHashSet<Long> ids = new LinkedHashSet<>(scope.workitemIds());
        if (pinned) {
            ids.add(workitemId);
        } else {
            ids.remove(workitemId);
        }
        String nextScopeMode = scope.mode();
        if (pinned && AutopilotModels.SCOPE_ALL.equals(nextScopeMode)) {
            nextScopeMode = AutopilotModels.SCOPE_PRIORITY_FIRST;
        }
        ScopeConfig nextScope = new ScopeConfig(
                nextScopeMode,
                new ArrayList<>(ids),
                scope.tags(),
                scope.workTypes(),
                scope.maxPriority(),
                scope.titleKeywords()
        ).normalized();
        Config saved = store.saveConfig(new Config(
                existing.tenantId(), existing.enabled(), existing.mode(),
                existing.pollIntervalSeconds(), existing.maxDispatchesPerTick(),
                existing.cooldownSeconds(), existing.circuitBreakerLimit(),
                existing.autoPrepareIdleCards(), existing.maxPreparesPerTick(),
                existing.monitoredExecutorIds(), existing.autoStartNewExecutorIds(),
                nextScope, existing.operatorUserId(), userId,
                existing.lastTickAt(), existing.lastTickSummary()
        ));
        WorkitemDO item = workitemDao.findById(workitemId);
        store.addAudit(
                tenantId,
                pinned ? "SCOPE_PINNED" : "SCOPE_UNPINNED",
                SystemMessages.render(pinned ? "autopilot.audit.pinned" : "autopilot.audit.unpinned",
                        new Object[]{workitemId},
                        (pinned ? "Pinned #" : "Unpinned #") + workitemId),
                workitemId, item == null ? null : item.getTitle(),
                null, null, null, null, userId, null
        );
        return buildSnapshot(tenantId, userId, saved);
    }

    private SnapshotVO buildSnapshot(long tenantId, long userId, Config config) {
        Date syncedAt = new Date();
        long nowMillis = syncedAt.getTime();

        List<AgentDO> tenantAgents = safeList(agentDao.listByTenant(tenantId)).stream()
                .filter(a -> !Integer.valueOf(1).equals(a.getIsDeleted()))
                .toList();
        Map<Long, AgentDO> agentById = tenantAgents.stream()
                .collect(Collectors.toMap(AgentDO::getId, a -> a, (a, b) -> a));

        Set<Long> workspaceActiveWorkitemIds = new HashSet<>();
        List<ExecutorSlotVO> executors = loadExecutorSlots(tenantId, config, agentById, workspaceActiveWorkitemIds);
        Set<Long> onlineAgentIds = executors.stream()
                .filter(e -> "ONLINE".equalsIgnoreCase(e.status()) && e.agentId() != null)
                .map(ExecutorSlotVO::agentId)
                .collect(Collectors.toSet());

        List<AgentOptionVO> agentOptions = tenantAgents.stream()
                .filter(a -> !AutopilotContract.isPlatformAgentKind(a.getKind())
                        && "ONLINE".equalsIgnoreCase(a.getStatus()))
                .map(a -> new AgentOptionVO(a.getId(), a.getName(), a.getKind(), onlineAgentIds.contains(a.getId())))
                .sorted(Comparator.comparing(AgentOptionVO::online).reversed().thenComparing(AgentOptionVO::name))
                .toList();

        List<WorkitemDO> rawWorkitems = loadCandidateWorkitems(tenantId, config.scope());
        Map<Long, StatusNodeDO> nodeById = loadStatusNodes(rawWorkitems);
        Map<Long, UserDO> userById = loadAssigneeUsers(rawWorkitems);

        List<Long> workitemIds = rawWorkitems.stream().map(WorkitemDO::getId).toList();
        Map<Long, List<DispatchDO>> dispatchesByWorkitem = new HashMap<>();
        Set<Long> pendingHumanRequestIds = new HashSet<>();
        Map<Long, ExternalWorkitemLinkDO> externalLinkByWorkitem = new HashMap<>();
        if (!workitemIds.isEmpty()) {
            for (DispatchDO d : safeList(dispatchDao.listByWorkitemIds(tenantId, workitemIds))) {
                if (d.getWorkitemId() != null) {
                    dispatchesByWorkitem.computeIfAbsent(d.getWorkitemId(), k -> new ArrayList<>()).add(d);
                }
            }
            pendingHumanRequestIds.addAll(safeList(workitemDao.listPendingHumanRequestWorkitemIds(tenantId, workitemIds)));
            for (ExternalWorkitemLinkDO link : safeList(externalWorkitemLinkDao.listByWorkitemIds(tenantId, workitemIds))) {
                if (link == null || link.getWorkitemId() == null) {
                    continue;
                }
                ExternalWorkitemLinkDO prev = externalLinkByWorkitem.get(link.getWorkitemId());
                if (prev == null || AutopilotContract.isExternalTerminal(link.getSourceLifecycle(), link.getSourceStatusName())) {
                    externalLinkByWorkitem.put(link.getWorkitemId(), link);
                }
            }
        }

        Map<Long, Guard> guards = store.loadGuards(tenantId);
        Set<Long> pinnedIds = new HashSet<>(config.scope().workitemIds());

        // First pass: collect candidate facts, scope status, and workitems needing quick-decision cards.
        record ScannedItem(WorkitemDO workitem, String statusName, String executionStatus, WorkitemFacts facts, boolean inScope) {}
        List<ScannedItem> scanned = new ArrayList<>(rawWorkitems.size());
        List<WorkitemDO> cardCandidates = new ArrayList<>();
        int inScopeCount = 0;
        int outOfScopeCount = 0;

        for (WorkitemDO w : rawWorkitems) {
            StatusNodeDO node = w.getStatusNodeId() == null ? null : nodeById.get(w.getStatusNodeId());
            String nodeCategory = node == null ? null : node.getCategory();
            if (WorkitemClassificationEvaluator.isFinishedCategory(nodeCategory)) {
                continue;
            }
            String statusName = node == null ? null : node.getName();
            List<DispatchDO> history = dispatchesByWorkitem.getOrDefault(w.getId(), List.of());
            boolean hasPendingReq = pendingHumanRequestIds.contains(w.getId());
            String awCategory = WorkitemClassificationEvaluator.classify(
                    nodeCategory, w.getAssigneeType(), w.getAssigneeRef(), history, hasPendingReq);
            boolean pendingDecision = "PENDING_DECISION".equals(awCategory);
            boolean progressAvailable = WorkitemClassificationEvaluator.canOfferProgress(awCategory, history);
            boolean hasActiveDispatch = history.stream()
                    .anyMatch(d -> !DispatchService.isInteractionDispatchValue(d)
                            && !DispatchStatus.isTerminal(d.getStatus())
                            && !DispatchStatus.PAUSED.equals(d.getStatus()));
            ExternalWorkitemLinkDO extLink = externalLinkByWorkitem.get(w.getId());
            if (!hasActiveDispatch && extLink != null
                    && AutopilotContract.isExternalTerminal(extLink.getSourceLifecycle(), extLink.getSourceStatusName())) {
                continue;
            }
            boolean hasAnyDispatch = !history.isEmpty() || w.getSdlcId() != null || w.getCurrentStepId() != null;

            String executionStatus = history.stream()
                    .filter(d -> !DispatchService.isInteractionDispatchValue(d))
                    .max(Comparator.comparingLong(DispatchDO::getId))
                    .map(DispatchDO::getStatus)
                    .orElse(null);

            String assigneeName = resolveAssigneeName(w, agentById, userById);
            List<String> tags = parseTags(w.getTags());
            WorkitemFacts facts = new WorkitemFacts(
                    w.getId(),
                    w.getTitle(),
                    w.getWorkType(),
                    w.getPriority(),
                    awCategory,
                    w.getAssigneeType(),
                    w.getAssigneeRef(),
                    assigneeName,
                    w.getVersion(),
                    hasActiveDispatch,
                    hasAnyDispatch,
                    w.getScheduledStartAt() != null,
                    pendingDecision,
                    progressAvailable,
                    tags,
                    extLink == null ? null : extLink.getSourceLifecycle(),
                    extLink == null ? null : extLink.getSourceStatusName(),
                    extLink == null ? null : extLink.getSyncStatus()
            );

            boolean inScope = AutopilotContract.matchesScope(facts, config.scope());
            if (inScope) {
                inScopeCount++;
            } else {
                outOfScopeCount++;
                if (AutopilotModels.SCOPE_STRICT.equals(config.scope().mode()) && config.scope().isActive()) {
                    continue;
                }
            }

            scanned.add(new ScannedItem(w, statusName, executionStatus, facts, inScope));
            if (!hasActiveDispatch && (pendingDecision || progressAvailable)) {
                cardCandidates.add(w);
            }
        }

        // Single batch peek across all candidate workitems (constant SQL count, zero row locks).
        Map<Long, QuickDecisionService.Card> cardsByWorkitem = cardCandidates.isEmpty()
                ? Map.of()
                : safeMap(quickDecisionService.peekCards(
                        tenantId, userId, cardCandidates, nodeById, dispatchesByWorkitem, agentById));

        List<WorkitemEntryVO> entries = new ArrayList<>(scanned.size());
        for (ScannedItem sc : scanned) {
            WorkitemDO w = sc.workitem();
            WorkitemFacts facts = sc.facts();
            QuickDecisionService.Card card = cardsByWorkitem.get(w.getId());

            Guard guard = guards.getOrDefault(w.getId(), Guard.empty(tenantId, w.getId()));
            Evaluation eval = AutopilotContract.evaluate(facts, card, guard, config, nowMillis);

            entries.add(new WorkitemEntryVO(
                    w.getId(),
                    w.getTitle(),
                    w.getWorkType(),
                    w.getPriority(),
                    sc.statusName(),
                    facts.statusCategory(),
                    w.getAssigneeType(),
                    w.getAssigneeRef(),
                    facts.assigneeName(),
                    sc.executionStatus(),
                    facts.pendingDecision(),
                    facts.progressAvailable(),
                    w.getVersion(),
                    facts.tags(),
                    w.getGmtModified(),
                    eval.classification(),
                    eval.mutedFrom(),
                    sc.inScope(),
                    pinnedIds.contains(w.getId()),
                    eval.canAutoDispatch(),
                    eval.blockReason(),
                    eval.blockReasonCode(),
                    eval.targetAgentId(),
                    eval.targetAgentName(),
                    eval.recommendedOptionIndex(),
                    eval.recommendedOptionLabel(),
                    card,
                    guard
            ));
        }

        entries.sort(workitemDisplayComparator());
        StatsVO stats = computeStats(executors, entries, workspaceActiveWorkitemIds);
        ScopeStatsVO scopeStats = new ScopeStatsVO(
                config.scope().mode(),
                config.scope().isActive(),
                inScopeCount + outOfScopeCount,
                inScopeCount,
                outOfScopeCount,
                config.scope().workitemIds().size()
        );
        List<AuditEvent> audits = store.listAudits(tenantId, DEFAULT_AUDIT_LIMIT);

        return new SnapshotVO(
                tenantId,
                syncedAt,
                config,
                stats,
                scopeStats,
                executors,
                agentOptions,
                entries,
                audits
        );
    }

    private List<ExecutorSlotVO> loadExecutorSlots(long tenantId, Config config) {
        Map<Long, AgentDO> agentById = safeList(agentDao.listByTenant(tenantId)).stream()
                .filter(a -> !Integer.valueOf(1).equals(a.getIsDeleted()))
                .collect(Collectors.toMap(AgentDO::getId, a -> a, (a, b) -> a));
        return loadExecutorSlots(tenantId, config, agentById, null);
    }

    /**
     * Loads executor slot occupancy from workspace-wide in-flight dispatches.
     * When {@code activeWorkitemSink} is provided, it receives every workitem id with an
     * in-flight non-interaction dispatch in the workspace, regardless of autopilot scope.
     */
    private List<ExecutorSlotVO> loadExecutorSlots(long tenantId, Config config, Map<Long, AgentDO> agentById,
                                                   Set<Long> activeWorkitemSink) {
        List<ExecutorVO> vos = safeList(executorService.listAll(tenantId, null));
        Map<Long, ExecutorDO> rawById = safeList(executorDao.listAll(tenantId, null)).stream()
                .collect(Collectors.toMap(ExecutorDO::getId, e -> e, (a, b) -> a));

        List<DispatchDO> inFlight = safeList(
                dispatchDao.listInFlightByTenant(tenantId, AutopilotContract.activeDispatchStatuses(), 500));
        Map<Long, List<DispatchDO>> byExecutor = new HashMap<>();
        Map<Long, List<DispatchDO>> unassignedByAgent = new HashMap<>();

        for (DispatchDO d : inFlight) {
            if (DispatchService.isInteractionDispatchValue(d)) {
                continue;
            }
            if (activeWorkitemSink != null && d.getWorkitemId() != null) {
                activeWorkitemSink.add(d.getWorkitemId());
            }
            if (d.getExecutorId() != null) {
                byExecutor.computeIfAbsent(d.getExecutorId(), k -> new ArrayList<>()).add(d);
            } else if (d.getAgentId() != null) {
                unassignedByAgent.computeIfAbsent(d.getAgentId(), k -> new ArrayList<>()).add(d);
            }
        }

        Set<Long> monitoredSet = new HashSet<>(config.monitoredExecutorIds());
        Set<Long> autoStartSet = new HashSet<>(config.autoStartNewExecutorIds());

        // Distribute pending dispatches without executorId onto the first online executor of that agent for display.
        Set<Long> onlineAgentClaimedPending = new HashSet<>();
        List<ExecutorSlotVO> result = new ArrayList<>(vos.size());
        for (ExecutorVO vo : vos) {
            boolean online = "ONLINE".equalsIgnoreCase(vo.getStatus());
            AgentDO agent = vo.getAgentId() == null ? null : agentById.get(vo.getAgentId());
            String agentKind = agent == null ? null : agent.getKind();
            boolean platformDecisionOnly = AutopilotContract.isPlatformAgentKind(agentKind);

            ExecutorDO raw = rawById.get(vo.getId());
            int cap = resolveExecutorCapacity(vo.getId(), raw, online);

            List<DispatchDO> execDispatches = new ArrayList<>(byExecutor.getOrDefault(vo.getId(), List.of()));
            if (online && vo.getAgentId() != null && !onlineAgentClaimedPending.contains(vo.getAgentId())) {
                List<DispatchDO> pending = unassignedByAgent.get(vo.getAgentId());
                if (pending != null && !pending.isEmpty()) {
                    execDispatches.addAll(pending);
                    onlineAgentClaimedPending.add(vo.getAgentId());
                }
            }

            int active;
            List<Long> runningIds;
            if (platformDecisionOnly && online) {
                Set<Long> turns = presenceManager.activeConversationTurnIds(vo.getId());
                active = turns == null ? 0 : turns.size();
                runningIds = List.of();
            } else {
                active = execDispatches.size();
                runningIds = execDispatches.stream()
                        .map(DispatchDO::getWorkitemId)
                        .filter(Objects::nonNull)
                        .distinct()
                        .toList();
            }

            int idle = online ? Math.max(0, cap - active) : 0;
            boolean monitored = !platformDecisionOnly && monitoredSet.contains(vo.getId());
            boolean autoStartNew = monitored && autoStartSet.contains(vo.getId());

            result.add(new ExecutorSlotVO(
                    vo.getId(),
                    vo.getName(),
                    vo.getAgentId(),
                    vo.getAgentName(),
                    agentKind,
                    vo.getStatus(),
                    vo.getClientKind(),
                    vo.getModel(),
                    vo.getModelName(),
                    vo.getLastConnectHostname(),
                    vo.getSquadIds() == null ? List.of() : vo.getSquadIds(),
                    vo.getSquadNames() == null ? List.of() : vo.getSquadNames(),
                    cap,
                    active,
                    idle,
                    runningIds,
                    monitored,
                    autoStartNew,
                    platformDecisionOnly
            ));
        }

        result.sort(Comparator
                .comparing((ExecutorSlotVO e) -> !"ONLINE".equalsIgnoreCase(e.status()))
                .thenComparing(e -> !e.monitored())
                .thenComparing(ExecutorSlotVO::platformDecisionOnly)
                .thenComparing(ExecutorSlotVO::id));
        return result;
    }

    private int resolveExecutorCapacity(long executorId, ExecutorDO raw, boolean online) {
        if (online) {
            int liveCap = presenceManager.capacity(executorId);
            if (liveCap > 0) {
                return liveCap;
            }
        }
        if (raw != null && raw.getLaunchConfig() != null && !raw.getLaunchConfig().isBlank()) {
            ExecutorLaunchConfigService.LaunchConfig parsed = ExecutorLaunchConfigService.parse(raw.getLaunchConfig());
            if (parsed != null && parsed.maxConcurrentDispatches != null) {
                return ExecutorLaunchConfigService.resolveMaxConcurrentDispatches(parsed.maxConcurrentDispatches);
            }
        }
        return ExecutorLaunchConfigService.DEFAULT_MAX_CONCURRENT_DISPATCHES;
    }

    private List<WorkitemDO> loadCandidateWorkitems(long tenantId, ScopeConfig scope) {
        // Fast path: ID-only STRICT scope fetches only the explicit whitelist.
        if (scope != null && AutopilotModels.SCOPE_STRICT.equals(scope.mode())
                && !scope.workitemIds().isEmpty()
                && scope.tags().isEmpty()
                && scope.workTypes().isEmpty()
                && scope.maxPriority() == null
                && scope.titleKeywords().isEmpty()) {
            return safeList(workitemDao.listByIds(tenantId, scope.workitemIds())).stream()
                    .filter(w -> !Integer.valueOf(1).equals(w.getIsDeleted()))
                    .toList();
        }

        // Push down single-value STRICT rules to SQL when no explicit ID union is active,
        // so large workspaces still find matching items beyond the global top-N window.
        boolean strictWithoutIds = scope != null
                && AutopilotModels.SCOPE_STRICT.equals(scope.mode())
                && scope.workitemIds().isEmpty();
        String sqlWorkType = strictWithoutIds && scope.workTypes().size() == 1
                ? scope.workTypes().get(0) : null;
        String sqlKeyword = strictWithoutIds && scope.titleKeywords().size() == 1
                ? scope.titleKeywords().get(0) : null;
        String sqlTag = strictWithoutIds && scope.tags().size() == 1
                ? scope.tags().get(0) : null;

        Map<Long, WorkitemDO> merged = new LinkedHashMap<>();

        // Always include explicitly pinned/whitelisted IDs even on large workspaces.
        if (scope != null && !scope.workitemIds().isEmpty()) {
            for (WorkitemDO w : safeList(workitemDao.listByIds(tenantId, scope.workitemIds()))) {
                if (w != null && w.getId() != null && !Integer.valueOf(1).equals(w.getIsDeleted())) {
                    merged.putIfAbsent(w.getId(), w);
                }
            }
        }

        // Split quotas so active IN_PROGRESS / PENDING_DECISION churn can never starve unstarted NEW items.
        List<WorkitemDO> inFlightItems = safeList(workitemDao.listExtended(
                tenantId,
                sqlWorkType,
                null,
                null,
                List.of("IN_PROGRESS", "PENDING_DECISION"),
                null,
                null,
                false,
                null,
                null,
                null,
                sqlKeyword,
                null,
                sqlTag,
                null,
                null,
                null,
                null,
                null,
                null,
                false,
                "UPDATED",
                0,
                MAX_SCANNED_IN_FLIGHT
        ));
        for (WorkitemDO w : inFlightItems) {
            if (w != null && w.getId() != null) {
                merged.putIfAbsent(w.getId(), w);
            }
        }

        List<WorkitemDO> newItems = safeList(workitemDao.listExtended(
                tenantId,
                sqlWorkType,
                null,
                null,
                List.of("NEW"),
                null,
                null,
                false,
                null,
                null,
                null,
                sqlKeyword,
                null,
                sqlTag,
                null,
                null,
                null,
                null,
                null,
                null,
                false,
                "UPDATED",
                0,
                MAX_SCANNED_NEW
        ));
        for (WorkitemDO w : newItems) {
            if (w != null && w.getId() != null) {
                merged.putIfAbsent(w.getId(), w);
            }
        }

        return new ArrayList<>(merged.values());
    }

    private Map<Long, StatusNodeDO> loadStatusNodes(List<WorkitemDO> workitems) {
        Set<Long> nodeIds = workitems.stream()
                .map(WorkitemDO::getStatusNodeId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (nodeIds.isEmpty()) {
            return Map.of();
        }
        return safeList(statusNodeDao.listByIds(nodeIds)).stream()
                .collect(Collectors.toMap(StatusNodeDO::getId, n -> n, (a, b) -> a));
    }

    private Map<Long, UserDO> loadAssigneeUsers(List<WorkitemDO> workitems) {
        Set<Long> userIds = workitems.stream()
                .filter(w -> "HUMAN".equalsIgnoreCase(w.getAssigneeType()) && w.getAssigneeRef() != null)
                .map(WorkitemDO::getAssigneeRef)
                .collect(Collectors.toSet());
        if (userIds.isEmpty()) {
            return Map.of();
        }
        return safeList(userDao.listByIds(userIds)).stream()
                .collect(Collectors.toMap(UserDO::getId, u -> u, (a, b) -> a));
    }

    private String resolveAssigneeName(WorkitemDO w, Map<Long, AgentDO> agents, Map<Long, UserDO> users) {
        if (w.getAssigneeRef() == null) {
            return null;
        }
        if ("AGENT".equalsIgnoreCase(w.getAssigneeType())) {
            AgentDO a = agents.get(w.getAssigneeRef());
            return a == null ? null : a.getName();
        }
        if ("HUMAN".equalsIgnoreCase(w.getAssigneeType())) {
            UserDO u = users.get(w.getAssigneeRef());
            if (u == null) {
                return null;
            }
            return u.getNickname() != null && !u.getNickname().isBlank() ? u.getNickname() : u.getUsername();
        }
        return null;
    }

    private boolean hasDispatchAuthority(long tenantId, long userId) {
        WorkspaceAccessLevel level = workspaceService.activeAccessLevel(tenantId, userId);
        if (level == null || !level.allows(WorkspaceAccessLevel.READ_WRITE)) {
            return false;
        }
        Set<WorkspaceDomain> restricted = workspaceService.activeReadOnlyDomains(tenantId, userId);
        return !restricted.contains(WorkspaceDomain.DISPATCH) && !restricted.contains(WorkspaceDomain.WORKITEM);
    }

    private void requireManualWriteAuthority(long tenantId, long userId) {
        if (!hasDispatchAuthority(tenantId, userId)) {
            throw new BizException(ErrorCode.NO_PERMISSION);
        }
    }

    private static boolean isDegradableCustomInstructError(BizException ex) {
        String code = ex.getCode();
        return ErrorCode.CONFLICT.getCode().equals(code) || ErrorCode.PARAM_INVALID.getCode().equals(code);
    }

    private void resetConsecutiveAfterHumanAction(long tenantId, long workitemId) {
        Guard g = store.loadGuard(tenantId, workitemId);
        if (g.consecutiveAutoCount() > 0 || g.circuitBroken()) {
            store.saveGuard(new Guard(
                    tenantId, workitemId, g.muted(), g.muteReason(), g.mutedBy(),
                    g.lastAutoDispatchAt(), g.lastAutoVersion(), g.lastDecisionId(),
                    0, false, 0
            ));
        }
    }

    private TickSummary recordTick(long tenantId, TickSummary summary) {
        JSONObject json = new JSONObject();
        json.put("trigger", summary.trigger());
        json.put("mode", summary.mode());
        json.put("executeDispatch", summary.executeDispatch());
        json.put("idleSlots", summary.idleSlots());
        json.put("dispatched", summary.dispatched());
        json.put("startedNew", summary.startedNew());
        json.put("dryRunMatches", summary.dryRunMatches());
        json.put("preparedCards", summary.preparedCards());
        json.put("skipped", summary.skipped());
        json.put("note", summary.note());
        store.updateLastTick(tenantId, new Date(), json);
        return summary;
    }

    private static StatsVO computeStats(List<ExecutorSlotVO> executors, List<WorkitemEntryVO> entries,
                                        Set<Long> workspaceActiveWorkitemIds) {
        int online = 0;
        int monitored = 0;
        int totalSlots = 0;
        int usedSlots = 0;

        // Deduplicate slot accounting across multi-executor pools per agent.
        Map<Long, List<ExecutorSlotVO>> monitoredOnlineByAgent = new HashMap<>();
        Map<Long, List<ExecutorSlotVO>> allOnlineByAgent = new HashMap<>();

        for (ExecutorSlotVO e : executors) {
            boolean isOnline = "ONLINE".equalsIgnoreCase(e.status());
            if (isOnline) {
                online++;
            }
            if (e.monitored()) {
                monitored++;
                if (isOnline) {
                    totalSlots += e.maxConcurrentDispatches();
                    usedSlots += Math.min(e.maxConcurrentDispatches(), e.activeDispatches());
                    if (e.agentId() != null) {
                        monitoredOnlineByAgent.computeIfAbsent(e.agentId(), k -> new ArrayList<>()).add(e);
                    }
                }
            }
            if (isOnline && e.agentId() != null && !e.platformDecisionOnly()) {
                allOnlineByAgent.computeIfAbsent(e.agentId(), k -> new ArrayList<>()).add(e);
            }
        }

        int idleSlots = 0;
        for (Map.Entry<Long, List<ExecutorSlotVO>> entry : monitoredOnlineByAgent.entrySet()) {
            List<ExecutorSlotVO> allOnline = allOnlineByAgent.getOrDefault(entry.getKey(), List.of());
            int totalCap = allOnline.stream().mapToInt(ExecutorSlotVO::maxConcurrentDispatches).sum();
            int monCap = entry.getValue().stream().mapToInt(ExecutorSlotVO::maxConcurrentDispatches).sum();
            int active = allOnline.stream().mapToInt(ExecutorSlotVO::activeDispatches).sum();
            idleSlots += AutopilotContract.computeAgentMonitoredIdleSlots(totalCap, monCap, active);
        }

        int autoReady = 0, newUnstarted = 0, humanDecision = 0, humanAction = 0;
        int idleNeedsGen = 0, generating = 0, unavailable = 0, running = 0, muted = 0, circuitBroken = 0;
        for (WorkitemEntryVO w : entries) {
            switch (w.classification()) {
                case AutopilotModels.CLS_AUTO_READY -> autoReady++;
                case AutopilotModels.CLS_NEW_UNSTARTED -> newUnstarted++;
                case AutopilotModels.CLS_HUMAN_DECISION -> humanDecision++;
                case AutopilotModels.CLS_HUMAN_ACTION -> humanAction++;
                case AutopilotModels.CLS_IDLE_NEEDS_GEN -> idleNeedsGen++;
                case AutopilotModels.CLS_GENERATING -> generating++;
                case AutopilotModels.CLS_UNAVAILABLE -> unavailable++;
                case AutopilotModels.CLS_RUNNING -> running++;
                case AutopilotModels.CLS_MUTED -> muted++;
                case AutopilotModels.CLS_CIRCUIT_BROKEN -> circuitBroken++;
                default -> { }
            }
        }

        // Workspace-wide executing workitems = in-scope running + long-term follow-up running + everything else.
        Set<Long> runningInScopeIds = new HashSet<>();
        Set<Long> runningMutedIds = new HashSet<>();
        Set<Long> runningOutOfScopeIds = new HashSet<>();
        for (WorkitemEntryVO w : entries) {
            if (AutopilotModels.CLS_RUNNING.equals(w.classification())) {
                (w.inScope() ? runningInScopeIds : runningOutOfScopeIds).add(w.id());
            } else if (AutopilotModels.CLS_MUTED.equals(w.classification())
                    && AutopilotModels.CLS_RUNNING.equals(w.mutedFrom())) {
                runningMutedIds.add(w.id());
            }
        }
        if (workspaceActiveWorkitemIds != null) {
            for (Long id : workspaceActiveWorkitemIds) {
                if (id != null && !runningInScopeIds.contains(id) && !runningMutedIds.contains(id)) {
                    runningOutOfScopeIds.add(id);
                }
            }
        }
        int runningInScope = runningInScopeIds.size();
        int runningMuted = runningMutedIds.size();
        int runningOutOfScope = runningOutOfScopeIds.size();
        int workspaceRunning = runningInScope + runningMuted + runningOutOfScope;

        return new StatsVO(
                executors.size(), online, monitored, totalSlots, usedSlots, idleSlots,
                entries.size(), autoReady, newUnstarted, humanDecision, humanAction,
                idleNeedsGen, generating, unavailable, running, muted, circuitBroken,
                runningInScope, workspaceRunning, runningOutOfScope, runningMuted
        );
    }

    private static ExecutorSlotVO pickBestExecutor(List<ExecutorSlotVO> executors) {
        if (executors == null || executors.isEmpty()) {
            return null;
        }
        return executors.stream()
                .max(Comparator.comparingInt(ExecutorSlotVO::idleSlots))
                .orElse(executors.get(0));
    }

    private static Comparator<WorkitemEntryVO> workitemDispatchComparator() {
        return Comparator
                .comparing((WorkitemEntryVO w) -> !w.pinned())
                .thenComparing(w -> !w.inScope())
                .thenComparingInt(w -> w.priority() == null ? 99 : w.priority())
                .thenComparing(w -> w.gmtModified() == null ? 0L : -w.gmtModified().getTime())
                .thenComparingLong(WorkitemEntryVO::id);
    }

    private static Comparator<WorkitemEntryVO> workitemDisplayComparator() {
        return Comparator
                .comparing((WorkitemEntryVO w) -> !w.pinned())
                .thenComparingInt(w -> w.priority() == null ? 99 : w.priority())
                .thenComparing(w -> w.gmtModified() == null ? 0L : -w.gmtModified().getTime())
                .thenComparingLong(WorkitemEntryVO::id);
    }

    private static List<String> parseTags(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        try {
            JSONArray arr = JSON.parseArray(raw);
            if (arr == null || arr.isEmpty()) {
                return List.of();
            }
            List<String> out = new ArrayList<>(arr.size());
            for (int i = 0; i < arr.size(); i++) {
                String tag = arr.getString(i);
                if (tag != null && !tag.isBlank()) {
                    out.add(tag.trim());
                }
            }
            return out;
        } catch (RuntimeException ignored) {
            return List.of();
        }
    }

    private static int clamp(Integer requested, int fallback, int min, int max) {
        int val = requested == null ? fallback : requested;
        return Math.max(min, Math.min(max, val));
    }

    private static List<Long> sanitizePositiveIds(List<Long> raw) {
        LinkedHashSet<Long> set = new LinkedHashSet<>();
        for (Long id : raw) {
            if (id != null && id > 0) {
                set.add(id);
            }
        }
        return new ArrayList<>(set);
    }

    private static <T> List<T> safeList(List<T> list) {
        return list == null ? List.of() : list;
    }

    private static <K, V> Map<K, V> safeMap(Map<K, V> map) {
        return map == null ? Map.of() : map;
    }

    private static String safeStr(String s) {
        return s == null ? "" : s;
    }

    private static String truncate(String s, int max) {
        if (s == null || s.length() <= max) {
            return s;
        }
        return s.substring(0, max);
    }
}
