package com.aliyun.autowonder.dispatch.autopilot;

import com.aliyun.autowonder.dispatch.autopilot.AutopilotContract.Evaluation;
import com.aliyun.autowonder.dispatch.autopilot.AutopilotContract.WorkitemFacts;
import com.aliyun.autowonder.dispatch.autopilot.AutopilotModels.Config;
import com.aliyun.autowonder.dispatch.autopilot.AutopilotModels.Guard;
import com.aliyun.autowonder.dispatch.autopilot.AutopilotModels.ScopeConfig;
import com.aliyun.autowonder.workitem.decision.DecisionSuggestions;
import com.aliyun.autowonder.workitem.decision.QuickDecisionService;
import org.junit.jupiter.api.Test;

import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AutopilotContractTest {

    private static WorkitemFacts facts(long id, String statusCategory, boolean active, boolean anyDispatch) {
        return new WorkitemFacts(
                id, "Test item #" + id, "REQ", 1, statusCategory,
                "AGENT", 10064L, "Ajin", 3,
                active, anyDispatch, false, !active && anyDispatch, !active && anyDispatch,
                List.of("pricing", "p0")
        );
    }

    private static QuickDecisionService.Card readyCard(
            long cardId, String kind, String nextOwner, boolean autoExecutable,
            Integer recIdx, String optionActor, Long targetAgentId
    ) {
        var opt = new DecisionSuggestions.Option("Proceed now", "Run checks", "Fast", null, targetAgentId, "QA", optionActor);
        return new QuickDecisionService.Card(
                cardId, 1, "READY", kind, "Progress\nBlocker\nDecision",
                List.of(opt), true, new QuickDecisionService.Worker(10064L, "Ajin"),
                null, null, nextOwner, autoExecutable, recIdx, autoExecutable ? null : "Waiting for human"
        );
    }

    @Test
    void autoReadyDispatchesStrictlyWhenContractAllows() {
        Config cfg = Config.defaultFor(10015L);
        WorkitemFacts item = facts(101L, "IN_PROGRESS", false, true);
        var card = readyCard(501L, "PROGRESS", "AUTO_AGENT", true, 0, "AGENT", 10132L);

        Evaluation eval = AutopilotContract.evaluate(item, card, Guard.empty(10015L, 101L), cfg, System.currentTimeMillis());
        assertEquals(AutopilotModels.CLS_AUTO_READY, eval.classification());
        assertTrue(eval.canAutoDispatch());
        assertEquals(10132L, eval.targetAgentId());
        assertEquals("QA", eval.targetAgentName());
        assertEquals(0, eval.recommendedOptionIndex());
    }

    @Test
    void approvalAndHumanOwnerNeverAutoDispatch() {
        Config cfg = Config.defaultFor(10015L);
        WorkitemFacts item = facts(102L, "IN_PROGRESS", false, true);

        var approvalCard = readyCard(502L, "APPROVAL", "AUTO_AGENT", true, 0, "AGENT", null);
        Evaluation approvalEval = AutopilotContract.evaluate(item, approvalCard, Guard.empty(10015L, 102L), cfg, System.currentTimeMillis());
        assertEquals(AutopilotModels.CLS_HUMAN_DECISION, approvalEval.classification());
        assertFalse(approvalEval.canAutoDispatch());

        var humanActionCard = readyCard(503L, "HANDOFF", "HUMAN_ACTION", false, 0, "HUMAN", null);
        Evaluation actionEval = AutopilotContract.evaluate(item, humanActionCard, Guard.empty(10015L, 102L), cfg, System.currentTimeMillis());
        assertEquals(AutopilotModels.CLS_HUMAN_ACTION, actionEval.classification());
        assertFalse(actionEval.canAutoDispatch());

        var agentMisclassifiedOption = readyCard(504L, "PROGRESS", "AUTO_AGENT", true, 0, "HUMAN", null);
        Evaluation optEval = AutopilotContract.evaluate(item, agentMisclassifiedOption, Guard.empty(10015L, 102L), cfg, System.currentTimeMillis());
        assertEquals(AutopilotModels.CLS_HUMAN_ACTION, optEval.classification());
        assertFalse(optEval.canAutoDispatch());
    }

    @Test
    void cardWithoutReceiverFallsBackSafelyForNonAgentAssignee() {
        Config cfg = Config.defaultFor(10015L);
        WorkitemFacts humanItem = new WorkitemFacts(
                401L, "Human owned item", "REQ", 2, "IN_PROGRESS",
                "HUMAN", 9001L, "Owner", 3,
                false, true, false, true, true, List.of()
        );
        var idleCard = new QuickDecisionService.Card(
                601L, 1, "IDLE", "PROGRESS", "Continue?",
                List.of(), false, null, null, null, null, false, null, null
        );

        Evaluation eval = AutopilotContract.evaluate(humanItem, idleCard, Guard.empty(10015L, 401L), cfg, System.currentTimeMillis());
        assertEquals(AutopilotModels.CLS_IDLE_NEEDS_GEN, eval.classification());
        assertNull(eval.targetAgentId());
        assertNull(eval.targetAgentName());
    }

    @Test
    void cardWithoutReceiverUsesAgentAssigneeAndReceiverTakesPrecedence() {
        Config cfg = Config.defaultFor(10015L);
        WorkitemFacts agentItem = new WorkitemFacts(
                402L, "Agent assigned item", "REQ", 2, "IN_PROGRESS",
                "AGENT", 7001L, "WorkerAgent", 3,
                false, true, false, true, true, List.of()
        );
        var idleCard = new QuickDecisionService.Card(
                602L, 1, "IDLE", "PROGRESS", "Continue?",
                List.of(), true, null, null, null, null, false, null, null
        );

        Evaluation agentEval = AutopilotContract.evaluate(agentItem, idleCard, Guard.empty(10015L, 402L), cfg, System.currentTimeMillis());
        assertEquals(AutopilotModels.CLS_IDLE_NEEDS_GEN, agentEval.classification());
        assertEquals(7001L, agentEval.targetAgentId());
        assertEquals("WorkerAgent", agentEval.targetAgentName());

        var option = new DecisionSuggestions.Option("Proceed", "Run checks", "Fast", null, null, null, "AUTO_AGENT");
        var receiverCard = new QuickDecisionService.Card(
                603L, 1, "READY", "PROGRESS", "Next?",
                List.of(option), true, new QuickDecisionService.Worker(8001L, "ReceiverAgent"),
                null, null, "AUTO_AGENT", true, 0, null
        );
        Evaluation receiverEval = AutopilotContract.evaluate(agentItem, receiverCard, Guard.empty(10015L, 402L), cfg, System.currentTimeMillis());
        assertEquals(AutopilotModels.CLS_AUTO_READY, receiverEval.classification());
        assertTrue(receiverEval.canAutoDispatch());
        assertEquals(8001L, receiverEval.targetAgentId());
        assertEquals("ReceiverAgent", receiverEval.targetAgentName());
    }

    @Test
    void mutedItemMovesOutOfHumanQueueAndPreservesOriginalClassification() {
        Config cfg = Config.defaultFor(10015L);
        WorkitemFacts item = facts(103L, "IN_PROGRESS", false, true);
        var card = readyCard(505L, "HANDOFF", "HUMAN_ACTION", false, 0, "HUMAN", null);
        Guard mutedGuard = new Guard(10015L, 103L, true, "Waiting upstream", 10L, null, null, null, 0, false, 0);

        Evaluation eval = AutopilotContract.evaluate(item, card, mutedGuard, cfg, System.currentTimeMillis());
        assertEquals(AutopilotModels.CLS_MUTED, eval.classification());
        assertEquals(AutopilotModels.CLS_HUMAN_ACTION, eval.mutedFrom());
        assertFalse(eval.canAutoDispatch());
        assertEquals("Waiting upstream", eval.blockReason());
    }

    @Test
    void newUnstartedExcludesAlreadyAssignedOrStartedItems() {
        Config cfg = Config.defaultFor(10015L);
        WorkitemFacts cleanNew = new WorkitemFacts(
                201L, "Clean NEW", "REQ", 1, "NEW",
                null, null, null, 1,
                false, false, false, false, false, List.of()
        );
        Evaluation e1 = AutopilotContract.evaluate(cleanNew, null, Guard.empty(10015L, 201L), cfg, System.currentTimeMillis());
        assertEquals(AutopilotModels.CLS_NEW_UNSTARTED, e1.classification());
        assertTrue(e1.canAutoDispatch());

        // External Aone-synced NEW item with DB node category INIT and open external status is eligible
        WorkitemFacts initExternalNew = new WorkitemFacts(
                203L, "Aone synced BUG", "BUG", 2, "INIT",
                "EXTERNAL", 0L, null, 1,
                false, false, false, false, false, List.of(),
                "ACTIVE", "New", "MAPPING_MISSING"
        );
        Evaluation e3 = AutopilotContract.evaluate(initExternalNew, null, Guard.empty(10015L, 203L), cfg, System.currentTimeMillis());
        assertEquals(AutopilotModels.CLS_NEW_UNSTARTED, e3.classification());
        assertTrue(e3.canAutoDispatch());

        // External terminal status (Closed / 已完成 / 已取消) must NEVER be started even if local status is still INIT/NEW
        WorkitemFacts closedExternal = new WorkitemFacts(
                204L, "Closed Aone bug", "BUG", 2, "INIT",
                "EXTERNAL", 0L, null, 1,
                false, false, false, false, false, List.of(),
                "ACTIVE", "Closed", "MAPPING_MISSING"
        );
        Evaluation e4 = AutopilotContract.evaluate(closedExternal, null, Guard.empty(10015L, 204L), cfg, System.currentTimeMillis());
        assertEquals(AutopilotModels.CLS_UNAVAILABLE, e4.classification());
        assertEquals("EXTERNAL_TERMINAL", e4.blockReasonCode());
        assertFalse(e4.canAutoDispatch());

        // External unmapped non-initial status (e.g. 开发中 / 待上游排期) must NOT be started as NEW_UNSTARTED
        WorkitemFacts unmappedExternal = new WorkitemFacts(
                205L, "Unmapped Aone req", "REQ", 2, "INIT",
                "EXTERNAL", 0L, null, 1,
                false, false, false, false, false, List.of(),
                "ACTIVE", "待上游排期", "MAPPING_MISSING"
        );
        Evaluation e5 = AutopilotContract.evaluate(unmappedExternal, null, Guard.empty(10015L, 205L), cfg, System.currentTimeMillis());
        assertEquals(AutopilotModels.CLS_UNAVAILABLE, e5.classification());
        assertEquals("EXTERNAL_STATUS_UNMAPPED", e5.blockReasonCode());
        assertFalse(e5.canAutoDispatch());

        // Assigned to another agent (e.g., offline smoke test worker) must NOT be classified as NEW_UNSTARTED
        WorkitemFacts assignedNew = new WorkitemFacts(
                202L, "Assigned smoke", "TASK", 2, "NEW",
                "AGENT", 10083L, "OtherWorker", 3,
                false, false, false, false, false, List.of()
        );
        Evaluation e2 = AutopilotContract.evaluate(assignedNew, null, Guard.empty(10015L, 202L), cfg, System.currentTimeMillis());
        assertNotEquals(AutopilotModels.CLS_NEW_UNSTARTED, e2.classification());
        assertFalse(e2.canAutoDispatch());
    }

    @Test
    void circuitBreakerAndCooldownPreventRunawayLoops() {
        Config cfg = Config.defaultFor(10015L); // cooldown=180s, breaker=3
        WorkitemFacts item = facts(104L, "IN_PROGRESS", false, true);
        var card = readyCard(506L, "PROGRESS", "AUTO_AGENT", true, 0, "AGENT", 10064L);
        long now = System.currentTimeMillis();

        Guard broken = new Guard(10015L, 104L, false, null, null, new Date(now - 600_000L), 3, 500L, 3, false, 0);
        Evaluation brokenEval = AutopilotContract.evaluate(item, card, broken, cfg, now);
        assertEquals(AutopilotModels.CLS_CIRCUIT_BROKEN, brokenEval.classification());
        assertFalse(brokenEval.canAutoDispatch());

        Guard cooling = new Guard(10015L, 104L, false, null, null, new Date(now - 30_000L), 3, 500L, 1, false, 0);
        Evaluation coolEval = AutopilotContract.evaluate(item, card, cooling, cfg, now);
        assertEquals(AutopilotModels.CLS_AUTO_READY, coolEval.classification());
        assertFalse(coolEval.canAutoDispatch());
        assertEquals("COOLDOWN", coolEval.blockReasonCode());
    }

    @Test
    void scopeMatchingAndMultiExecutorIdleMath() {
        WorkitemFacts item = facts(301L, "IN_PROGRESS", false, true);
        ScopeConfig strictIds = new ScopeConfig("STRICT", List.of(301L, 302L), List.of(), List.of(), null, List.of()).normalized();
        assertTrue(AutopilotContract.matchesScope(item, strictIds));
        assertFalse(AutopilotContract.matchesScope(facts(999L, "IN_PROGRESS", false, true), strictIds));

        ScopeConfig strictCombo = new ScopeConfig("STRICT", List.of(), List.of("pricing"), List.of("REQ"), 1, List.of("Test")).normalized();
        assertTrue(AutopilotContract.matchesScope(item, strictCombo));

        // 2 executors (cap 5 each => total 10), only 1 monitored (cap 5), total active = 7 => idle = min(5, 10-7) = 3
        assertEquals(3, AutopilotContract.computeAgentMonitoredIdleSlots(10, 5, 7));
        assertEquals(5, AutopilotContract.computeAgentMonitoredIdleSlots(10, 5, 2));
        assertEquals(0, AutopilotContract.computeAgentMonitoredIdleSlots(5, 5, 6));
    }

    @Test
    void evaluatesCardStatesPoliciesGuardsAndRunningFacts() {
        Config cfg = Config.defaultFor(10015L);
        WorkitemFacts item = facts(310L, "IN_PROGRESS", false, true);
        Guard clean = Guard.empty(10015L, 310L);
        long now = System.currentTimeMillis();

        assertEquals(AutopilotModels.CLS_GENERATING,
                AutopilotContract.evaluate(item, cardState(601L, "QUEUED", "PROGRESS", List.of(), false, null, null),
                        clean, cfg, now).classification());
        assertEquals(AutopilotModels.CLS_GENERATING,
                AutopilotContract.evaluate(item, cardState(602L, "GENERATING", "PROGRESS", List.of(), false, null, null),
                        clean, cfg, now).classification());
        Evaluation unavailable = AutopilotContract.evaluate(item,
                cardState(603L, "BROKEN", "PROGRESS", List.of(), false, null, null), clean, cfg, now);
        assertEquals(AutopilotModels.CLS_UNAVAILABLE, unavailable.classification());
        assertEquals("CARD_BROKEN", unavailable.blockReasonCode());
        assertEquals(AutopilotModels.CLS_UNAVAILABLE,
                AutopilotContract.evaluate(item, cardState(604L, "UNAVAILABLE", "PROGRESS", List.of(), false, null, null),
                        clean, cfg, now).classification());

        var option = new DecisionSuggestions.Option("Go", "Run", "Fast", null, null, null, "AGENT");
        var humanOption = new DecisionSuggestions.Option("Human", "Do", "Slow", null, null, null, "HUMAN");
        List<DecisionSuggestions.Option> one = List.of(option);
        Evaluation approval = AutopilotContract.evaluate(item, cardState(605L, "READY", "APPROVAL", one, true, "AUTO_AGENT", 0),
                clean, cfg, now);
        assertEquals(AutopilotModels.CLS_HUMAN_DECISION, approval.classification());
        assertEquals("APPROVAL_REQUIRED", approval.blockReasonCode());
        assertEquals(AutopilotModels.CLS_HUMAN_ACTION,
                AutopilotContract.evaluate(item, cardState(606L, "READY", "HANDOFF", one, true, "HUMAN_ACTION", 0),
                        clean, cfg, now).classification());
        assertEquals(AutopilotModels.CLS_HUMAN_DECISION,
                AutopilotContract.evaluate(item, cardState(607L, "READY", "HANDOFF", one, false, "AUTO_AGENT", 0),
                        clean, cfg, now).classification());
        assertEquals("RECOMMENDED_OPTION_HUMAN",
                AutopilotContract.evaluate(item, cardState(608L, "READY", "PROGRESS", List.of(), true, "AUTO_AGENT", null),
                        clean, cfg, now).blockReasonCode());
        assertEquals(AutopilotModels.CLS_HUMAN_ACTION,
                AutopilotContract.evaluate(item, cardState(609L, "READY", "PROGRESS", List.of(humanOption), true, "AUTO_AGENT", 0),
                        clean, cfg, now).classification());
        assertEquals(AutopilotModels.CLS_CIRCUIT_BROKEN,
                AutopilotContract.evaluate(item, cardState(610L, "READY", "PROGRESS", one, true, "AUTO_AGENT", 0),
                        new Guard(10015L, 310L, false, null, null, null, null, null, 0, true, 0), cfg, now).classification());
        assertEquals(AutopilotModels.CLS_CIRCUIT_BROKEN,
                AutopilotContract.evaluate(item, cardState(611L, "READY", "PROGRESS", one, true, "AUTO_AGENT", 0),
                        new Guard(10015L, 310L, false, null, null, null, null, null, 3, false, 0), cfg, now).classification());
        assertEquals("DUPLICATE_DECISION",
                AutopilotContract.evaluate(item, cardState(612L, "READY", "PROGRESS", one, true, "AUTO_AGENT", 0),
                        new Guard(10015L, 310L, false, null, null, null, null, 612L, 0, false, 0), cfg, now).blockReasonCode());
        Evaluation cooling = AutopilotContract.evaluate(item, cardState(613L, "READY", "PROGRESS", one, true, "AUTO_AGENT", 0),
                new Guard(10015L, 310L, false, null, null, new Date(now - 30_000L), null, null, 0, false, 0), cfg, now);
        assertEquals(AutopilotModels.CLS_AUTO_READY, cooling.classification());
        assertEquals("COOLDOWN", cooling.blockReasonCode());
        Evaluation ready = AutopilotContract.evaluate(item, cardState(614L, "READY", "PROGRESS", one, true, "AUTO_AGENT", 0),
                new Guard(10015L, 310L, false, null, null, new Date(now - 600_000L), null, null, 0, false, 0), cfg, now);
        assertEquals(AutopilotModels.CLS_AUTO_READY, ready.classification());
        assertTrue(ready.canAutoDispatch());
        assertEquals(0, ready.recommendedOptionIndex());

        // Circuit breaker disabled through config limit 0
        Config breakerOff = new Config(10015L, true, "LIVE", 20, 3, 180, 0, true, 3,
                List.of(), List.of(), cfg.scope(), null, null, null, null);
        assertEquals(AutopilotModels.CLS_AUTO_READY,
                AutopilotContract.evaluate(item, cardState(615L, "READY", "PROGRESS", one, true, "AUTO_AGENT", 0),
                        new Guard(10015L, 310L, false, null, null, null, null, null, 5, false, 0), breakerOff, now).classification());
        // Default recommendation index falls back to 0 when null with options present
        Evaluation defaultRec = AutopilotContract.evaluate(item, cardState(616L, "READY", "PROGRESS", one, true, "AUTO_AGENT", null),
                clean, cfg, now);
        assertEquals(0, defaultRec.recommendedOptionIndex());

        // Running item with HUMAN assignee yields null running agent; with AGENT yields agent id
        WorkitemFacts runningHuman = new WorkitemFacts(311L, "Running human", "REQ", 1, "IN_PROGRESS",
                "HUMAN", 9001L, "Owner", 1, true, true, false, false, false, List.of());
        Evaluation runHuman = AutopilotContract.evaluate(runningHuman, null, Guard.empty(10015L, 311L), cfg, now);
        assertEquals(AutopilotModels.CLS_RUNNING, runHuman.classification());
        assertNull(runHuman.targetAgentId());
        WorkitemFacts runningAgent = new WorkitemFacts(312L, "Running agent", "REQ", 1, "IN_PROGRESS",
                "AGENT", 10064L, "Ajin", 1, true, true, false, false, false, List.of());
        Evaluation runAgent = AutopilotContract.evaluate(runningAgent, null, Guard.empty(10015L, 312L), cfg, now);
        assertEquals(10064L, runAgent.targetAgentId());

        WorkitemFacts handheldHuman = new WorkitemFacts(313L, "Handoff human", "REQ", 1, "IN_PROGRESS",
                "HUMAN", 9001L, "Owner", 1, false, true, false, false, false, List.of());
        Evaluation noSubjectHuman = AutopilotContract.evaluate(handheldHuman, null, Guard.empty(10015L, 313L), cfg, now);
        assertEquals(AutopilotModels.CLS_UNAVAILABLE, noSubjectHuman.classification());
        assertEquals("NO_SUBJECT", noSubjectHuman.blockReasonCode());

        // Scope matching branches: tags, workTypes, maxPriority, title keywords
        WorkitemFacts tagged = new WorkitemFacts(314L, "VPC pricing item", "BUG", 1, "IN_PROGRESS",
                "AGENT", 10064L, "Ajin", 1, false, true, false, false, false, List.of("pricing"));
        assertFalse(AutopilotContract.matchesScope(tagged,
                new ScopeConfig("STRICT", List.of(), List.of("other"), List.of(), null, List.of()).normalized()));
        assertFalse(AutopilotContract.matchesScope(tagged,
                new ScopeConfig("STRICT", List.of(), List.of(), List.of("REQ"), null, List.of()).normalized()));
        assertFalse(AutopilotContract.matchesScope(tagged,
                new ScopeConfig("STRICT", List.of(), List.of(), List.of(), 0, List.of()).normalized()));
        assertFalse(AutopilotContract.matchesScope(tagged,
                new ScopeConfig("STRICT", List.of(), List.of(), List.of(), null, List.of("nomatch")).normalized()));
        assertTrue(AutopilotContract.matchesScope(tagged,
                new ScopeConfig("STRICT", List.of(), List.of(), List.of(), null, List.of("vpc")).normalized()));
        assertTrue(AutopilotContract.matchesScope(tagged,
                new ScopeConfig("ALL", List.of(), List.of(), List.of(), null, List.of()).normalized()));
        assertTrue(AutopilotContract.isPlatformAgentKind(" platform "));
        assertFalse(AutopilotContract.isPlatformAgentKind(null));
        assertTrue(AutopilotContract.activeDispatchStatuses().contains("RUNNING"));
    }

    private static QuickDecisionService.Card cardState(
            long id, String state, String kind, List<DecisionSuggestions.Option> options,
            boolean autoExecutable, String nextOwner, Integer recIdx) {
        return new QuickDecisionService.Card(id, 1, state, kind, "Question",
                options, true, null, null, null, nextOwner, autoExecutable, recIdx, "blocked");
    }

    @Test
    void externalStatusHelpersAndEvaluationEdgeBranches() {
        assertFalse(AutopilotContract.isExternalTerminal(null, null));
        assertFalse(AutopilotContract.isExternalTerminal(" ", " "));
        assertTrue(AutopilotContract.isExternalTerminal("ARCHIVED", "New"));
        assertTrue(AutopilotContract.isExternalTerminal("ACTIVE", "Closed"));
        assertFalse(AutopilotContract.isExternalTerminal("ACTIVE", "New"));
        assertTrue(AutopilotContract.isExternalInitialStatus(null));
        assertTrue(AutopilotContract.isExternalInitialStatus(" "));
        assertTrue(AutopilotContract.isExternalInitialStatus("New"));
        assertFalse(AutopilotContract.isExternalInitialStatus("Closed"));
        assertFalse(AutopilotContract.isExternalNewBlocked(null));

        Config cfg = Config.defaultFor(10015L);
        Guard clean = Guard.empty(10015L, 401L);
        WorkitemFacts newExternal = new WorkitemFacts(401L, "Ext", "REQ", 1, "NEW",
                null, null, null, 1, false, false, false, false, false, List.of(),
                "ACTIVE", "New", "HEALTHY");
        assertEquals(AutopilotModels.CLS_NEW_UNSTARTED,
                AutopilotContract.evaluate(newExternal, null, clean, cfg, System.currentTimeMillis()).classification());
        WorkitemFacts driftInitial = new WorkitemFacts(402L, "Ext", "REQ", 1, "NEW",
                null, null, null, 1, false, false, false, false, false, List.of(),
                "ACTIVE", "New", "DRIFT");
        assertEquals(AutopilotModels.CLS_NEW_UNSTARTED,
                AutopilotContract.evaluate(driftInitial, null, Guard.empty(10015L, 402L), cfg, System.currentTimeMillis()).classification());
        WorkitemFacts driftNonInitial = new WorkitemFacts(403L, "Ext", "REQ", 1, "NEW",
                null, null, null, 1, false, false, false, false, false, List.of(),
                "ACTIVE", "Doing", "DRIFT");
        Evaluation blocked = AutopilotContract.evaluate(driftNonInitial, null, Guard.empty(10015L, 403L), cfg, System.currentTimeMillis());
        assertEquals(AutopilotModels.CLS_UNAVAILABLE, blocked.classification());
        assertEquals("EXTERNAL_STATUS_UNMAPPED", blocked.blockReasonCode());
        WorkitemFacts healthyNonInitial = new WorkitemFacts(404L, "Ext", "REQ", 1, "NEW",
                null, null, null, 1, false, false, false, false, false, List.of(),
                "ACTIVE", "Doing", "HEALTHY");
        assertEquals(AutopilotModels.CLS_NEW_UNSTARTED,
                AutopilotContract.evaluate(healthyNonInitial, null, Guard.empty(10015L, 404L), cfg, System.currentTimeMillis()).classification());
        WorkitemFacts archived = new WorkitemFacts(405L, "Ext", "REQ", 1, "NEW",
                null, null, null, 1, false, false, false, false, false, List.of(),
                "ARCHIVED", "New", null);
        Evaluation extTerminal = AutopilotContract.evaluate(archived, null, Guard.empty(10015L, 405L), cfg, System.currentTimeMillis());
        assertEquals("EXTERNAL_TERMINAL", extTerminal.blockReasonCode());

        WorkitemFacts scopeItem = new WorkitemFacts(406L, null, null, null, "IN_PROGRESS",
                "AGENT", 10064L, "Ajin", 1, false, true, false, false, false,
                java.util.Arrays.asList(null, "pricing"));
        assertTrue(AutopilotContract.matchesScope(scopeItem, null));
        ScopeConfig strictMissingId = new ScopeConfig("STRICT", List.of(999L), List.of("pricing"), List.of("BUG"), null, List.of("x")).normalized();
        assertFalse(AutopilotContract.matchesScope(scopeItem, strictMissingId));
        ScopeConfig priorityOnly = new ScopeConfig("STRICT", List.of(), List.of(), List.of(), 1, List.of()).normalized();
        assertFalse(AutopilotContract.matchesScope(scopeItem, priorityOnly));
        ScopeConfig tagOnly = new ScopeConfig("STRICT", List.of(), List.of("PRICING"), List.of(), null, List.of()).normalized();
        assertTrue(AutopilotContract.matchesScope(scopeItem, tagOnly));
        ScopeConfig keywordOnly = new ScopeConfig("STRICT", List.of(), List.of(), List.of(), null, List.of("x")).normalized();
        assertFalse(AutopilotContract.matchesScope(scopeItem, keywordOnly));

        WorkitemFacts inFlight = facts(407L, "IN_PROGRESS", false, true);
        Evaluation nullStateCard = AutopilotContract.evaluate(inFlight,
                cardState(701L, "READY", "PROGRESS", List.of(new DecisionSuggestions.Option("Go", "run", "fast", null, 10064L, "Ajin", "AGENT")), true, "AUTO_AGENT", 0),
                null, cfg, System.currentTimeMillis());
        assertEquals(AutopilotModels.CLS_AUTO_READY, nullStateCard.classification());
        var untitledOption = new DecisionSuggestions.Option("Go", "run", "fast", null, 123L, null, "AGENT");
        var receiverCard = new QuickDecisionService.Card(702L, 1, "READY", "PROGRESS", "Q",
                List.of(untitledOption), true, new QuickDecisionService.Worker(55L, "Recv"), null, null, "AUTO_AGENT", true, 0, null);
        Evaluation receiverEval = AutopilotContract.evaluate(inFlight, receiverCard, clean, cfg, System.currentTimeMillis());
        assertEquals(123L, receiverEval.targetAgentId());
        assertEquals("Recv", receiverEval.targetAgentName());
        var nullOptionCard = new QuickDecisionService.Card(703L, 1, "READY", "PROGRESS", "Q",
                List.of(), true, null, null, null, "AUTO_AGENT", true, null, null);
        assertEquals("RECOMMENDED_OPTION_HUMAN",
                AutopilotContract.evaluate(inFlight, nullOptionCard, clean, cfg, System.currentTimeMillis()).blockReasonCode());
        var nullState = new QuickDecisionService.Card(704L, 1, null, "PROGRESS", "Q",
                List.of(), false, null, null, null, null, false, null, null);
        assertEquals("CARD_UNAVAILABLE",
                AutopilotContract.evaluate(inFlight, nullState, clean, cfg, System.currentTimeMillis()).blockReasonCode());
        var nextOwnerNullCard = new QuickDecisionService.Card(705L, 1, "READY", "PROGRESS", "Q",
                List.of(new DecisionSuggestions.Option("Go", "run", "fast", null, 10064L, "Ajin", "AGENT")),
                true, null, null, null, null, true, 0, null);
        assertEquals(AutopilotModels.CLS_HUMAN_DECISION,
                AutopilotContract.evaluate(inFlight, nextOwnerNullCard, clean, cfg, System.currentTimeMillis()).classification());
    }

    @Test
    void newItemGuardsAndNullGuardBranches() {
        Config cfg = Config.defaultFor(10015L);
        long now = System.currentTimeMillis();
        WorkitemFacts scheduled = new WorkitemFacts(501L, "Scheduled", "REQ", 1, "NEW",
                null, null, null, 1, false, false, true, false, false, List.of());
        assertEquals("NO_SUBJECT", AutopilotContract.evaluate(scheduled, null, Guard.empty(10015L, 501L), cfg, now).blockReasonCode());
        WorkitemFacts pending = new WorkitemFacts(502L, "Pending", "REQ", 1, "NEW",
                null, null, null, 1, false, false, false, true, false, List.of());
        assertEquals("NO_SUBJECT", AutopilotContract.evaluate(pending, null, Guard.empty(10015L, 502L), cfg, now).blockReasonCode());
        WorkitemFacts progress = new WorkitemFacts(503L, "Progress", "REQ", 1, "NEW",
                null, null, null, 1, false, false, false, false, true, List.of());
        assertEquals("NO_SUBJECT", AutopilotContract.evaluate(progress, null, Guard.empty(10015L, 503L), cfg, now).blockReasonCode());
        WorkitemFacts assignedAgent = new WorkitemFacts(504L, "Assigned", "REQ", 1, "NEW",
                "AGENT", 10064L, "Ajin", 1, false, false, false, false, false, List.of());
        assertEquals("NO_SUBJECT", AutopilotContract.evaluate(assignedAgent, null, Guard.empty(10015L, 504L), cfg, now).blockReasonCode());
        WorkitemFacts started = new WorkitemFacts(505L, "Started", "REQ", 1, "NEW",
                null, null, null, 1, false, true, false, false, false, List.of());
        assertEquals("NO_SUBJECT", AutopilotContract.evaluate(started, null, Guard.empty(10015L, 505L), cfg, now).blockReasonCode());

        WorkitemFacts inFlight = facts(506L, "IN_PROGRESS", false, true);
        var option = new DecisionSuggestions.Option("Go", "run", "fast", null, 10064L, "Ajin", "AGENT");
        var card = new QuickDecisionService.Card(801L, 1, "READY", "PROGRESS", "Q", List.of(option), true,
                new QuickDecisionService.Worker(10064L, "Ajin"), null, null, "AUTO_AGENT", true, 0, null);
        Guard recent = new Guard(10015L, 506L, false, null, null, new Date(now), null, null, 0, false, 0);
        Config zeroCooldown = new Config(10015L, true, "LIVE", 20, 3, 0, 3, true, 3,
                List.of(), List.of(), cfg.scope(), null, null, null, null);
        assertEquals(AutopilotModels.CLS_AUTO_READY,
                AutopilotContract.evaluate(inFlight, card, recent, zeroCooldown, now).classification());
        assertEquals(AutopilotModels.CLS_AUTO_READY,
                AutopilotContract.evaluate(inFlight, card, recent, null, now).classification());
        var noExecutable = new QuickDecisionService.Card(802L, 1, "READY", "PROGRESS", "Q", List.of(option), true,
                new QuickDecisionService.Worker(10064L, "Ajin"), null, null, "AUTO_AGENT", false, 0, null);
        assertEquals(AutopilotModels.CLS_HUMAN_DECISION,
                AutopilotContract.evaluate(inFlight, noExecutable, null, cfg, now).classification());
        assertTrue(AutopilotContract.isExternalNewBlocked(new WorkitemFacts(507L, "Ext", "REQ", 1, "NEW",
                null, null, null, 1, false, false, false, false, false, List.of(), " ", "Doing", "DRIFT")));
        assertFalse(AutopilotContract.isExternalNewBlocked(new WorkitemFacts(508L, "Ext", "REQ", 1, "NEW",
                null, null, null, 1, false, false, false, false, false, List.of(), "ACTIVE", " ", "HEALTHY")));

        ScopeConfig idWithPriority = new ScopeConfig("STRICT", List.of(999L), List.of(), List.of(), 1, List.of()).normalized();
        assertTrue(AutopilotContract.matchesScope(inFlight, idWithPriority));
        ScopeConfig idWithKeyword = new ScopeConfig("STRICT", List.of(999L), List.of(), List.of(), null, List.of("test")).normalized();
        assertTrue(AutopilotContract.matchesScope(inFlight, idWithKeyword));
        ScopeConfig badWorkType = new ScopeConfig("STRICT", List.of(), List.of(), List.of("BUG"), null, List.of()).normalized();
        assertFalse(AutopilotContract.matchesScope(inFlight, badWorkType));
        ScopeConfig badMaxPriority = new ScopeConfig("STRICT", List.of(), List.of(), List.of(), 0, List.of()).normalized();
        assertFalse(AutopilotContract.matchesScope(inFlight, badMaxPriority));
        ScopeConfig tagRuleNoTags = new ScopeConfig("STRICT", List.of(), List.of("missing"), List.of(), null, List.of()).normalized();
        assertFalse(AutopilotContract.matchesScope(inFlight, tagRuleNoTags));
    }

    @Test
    void scopeShortCircuitAndNullFieldBranches() {
        WorkitemFacts item = facts(301L, "IN_PROGRESS", false, true);
        assertTrue(AutopilotContract.matchesScope(item,
                new ScopeConfig("STRICT", List.of(999L), List.of("pricing"), List.of(), null, List.of()).normalized()));
        assertTrue(AutopilotContract.matchesScope(item,
                new ScopeConfig("STRICT", List.of(999L), List.of(), List.of("REQ"), null, List.of()).normalized()));
        assertTrue(AutopilotContract.matchesScope(item,
                new ScopeConfig("STRICT", List.of(999L), List.of(), List.of(), 1, List.of()).normalized()));
        assertTrue(AutopilotContract.matchesScope(item,
                new ScopeConfig("STRICT", List.of(999L), List.of(), List.of(), null, List.of("test")).normalized()));
        WorkitemFacts nullTags = new WorkitemFacts(602L, "No tags", "REQ", 1, "IN_PROGRESS",
                "AGENT", 10064L, "Ajin", 1, false, true, false, false, false, null);
        assertFalse(AutopilotContract.matchesScope(nullTags,
                new ScopeConfig("STRICT", List.of(), List.of("pricing"), List.of(), null, List.of()).normalized()));
        WorkitemFacts nullTitle = new WorkitemFacts(603L, null, "REQ", null, "IN_PROGRESS",
                "AGENT", 10064L, "Ajin", 1, false, true, false, false, false, java.util.Arrays.asList(null, "Pricing"));
        assertTrue(AutopilotContract.matchesScope(nullTitle,
                new ScopeConfig("STRICT", List.of(), List.of("pricing"), List.of(), null, List.of()).normalized()));
        assertFalse(AutopilotContract.matchesScope(nullTitle,
                new ScopeConfig("STRICT", List.of(), List.of(), List.of(), null, List.of("x")).normalized()));
        assertTrue(AutopilotContract.matchesScope(new WorkitemFacts(604L, "Test Item", "REQ", 1, "IN_PROGRESS",
                        "AGENT", 10064L, "Ajin", 1, false, true, false, false, false, List.of()),
                new ScopeConfig("STRICT", List.of(), List.of(), List.of(), null,
                        java.util.Arrays.asList(null, " ", "test"))));
        var unknownOwnerCard = new QuickDecisionService.Card(901L, 1, "READY", "PROGRESS", "Q",
                List.of(new DecisionSuggestions.Option("Go", "run", "fast", null, 10064L, "Ajin", "AGENT")),
                true, new QuickDecisionService.Worker(10064L, "Ajin"), null, null, "OTHER", true, 0, null);
        assertEquals(AutopilotModels.CLS_HUMAN_DECISION,
                AutopilotContract.evaluate(facts(605L, "IN_PROGRESS", false, true), unknownOwnerCard,
                        Guard.empty(10015L, 605L), Config.defaultFor(10015L), System.currentTimeMillis()).classification());
    }

    @Test
    void scopeConfigNormalizationCoversEdgeBranches() {
        ScopeConfig nil = new ScopeConfig(null, null, null, null, null, null).normalized();
        assertEquals("ALL", nil.mode());
        assertTrue(nil.workitemIds().isEmpty());
        assertTrue(nil.tags().isEmpty());
        assertTrue(nil.workTypes().isEmpty());
        assertTrue(nil.titleKeywords().isEmpty());
        assertNull(nil.maxPriority());
        assertFalse(nil.hasRules());
        assertFalse(nil.isActive());

        ScopeConfig cleaned = new ScopeConfig(" unknown ",
                java.util.Arrays.asList(null, 0L, -1L, 5L, 5L),
                java.util.Arrays.asList(null, " ", " t ", "t"),
                java.util.Arrays.asList(null, " req ", "REQ", " "),
                -1,
                java.util.Arrays.asList(null, " k ", "k")).normalized();
        assertEquals("ALL", cleaned.mode());
        assertEquals(java.util.List.of(5L), cleaned.workitemIds());
        assertEquals(java.util.List.of("t"), cleaned.tags());
        assertEquals(java.util.List.of("REQ"), cleaned.workTypes());
        assertEquals(java.util.List.of("k"), cleaned.titleKeywords());
        assertNull(cleaned.maxPriority());

        assertEquals(4, new ScopeConfig("STRICT", java.util.List.of(), java.util.List.of(),
                java.util.List.of(), 4, java.util.List.of("kw")).normalized().maxPriority());
        assertEquals("STRICT", new ScopeConfig(" strict ", java.util.List.of(), java.util.List.of(),
                java.util.List.of(), 5, java.util.List.of()).normalized().mode());
    }
}
