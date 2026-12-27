package com.aliyun.autowonder.workitem.decision;

import com.aliyun.autowonder.agent.PlatformIntelligenceService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.json.JSON;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DecisionSuggestionsTest {
    private final JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa",""));
    private final PlatformIntelligenceService ai = mock(PlatformIntelligenceService.class);
    private final DecisionSuggestions drafts = new DecisionSuggestions(jdbc,ai);
    private static final String INPUT = "{\"kind\":\"INPUT\",\"schema\":{\"type\":\"object\",\"properties\":{\"choice\":{\"type\":\"string\"}},\"required\":[\"choice\"]}}";
    private static final String RESULT = "{\"question\":\"How should we verify this?\",\"options\":[{\"label\":\"Trial\",\"instruction\":\"Test on staging\",\"tradeoff\":\"Needs an instance\",\"answer\":{\"choice\":\"trial\"}}]}";

    @Test void createsOneDraftPerWaitAndOnlyAppliesTheCurrentGeneration() throws Exception {
        drafts.run(null);
        var first = drafts.prepare(1,20,"request-3",8L,"propose\n"+INPUT);
        assertEquals(first.id(), drafts.prepare(1,20,"request-3",8L,"duplicate").id());
        assertNull(drafts.find(2,20,"request-3",false));
        when(ai.invoke(1L, first.generation(), first.prompt())).thenReturn(
                new PlatformIntelligenceService.InvocationResult(first.generation(),1L,2L,"SUCCESS",RESULT,null));
        drafts.poll();
        var ready = drafts.find(1,20,"request-3",false);
        assertEquals("READY",ready.state());
        assertEquals("trial", ready.options().get(0).answer().getString("choice"));
        drafts.revise(ready,"explain\n"+INPUT);
        var revised = drafts.find(1,20,"request-3",false);
        assertEquals(2,revised.revision());
        assertTrue(revised.options().isEmpty());
        assertNotEquals(first.generation(),revised.generation());
        drafts.applied(revised,95,"custom",null,"原文");
        drafts.poll();
        assertEquals("APPLIED",drafts.find(1,20,"request-3",false).state());
        assertEquals("原文",jdbc.queryForObject("SELECT instruction FROM workitem_quick_decision",String.class));
        verify(ai,never()).invoke(eq(1L),eq(revised.generation()),anyString());
        verify(ai,never()).invokeForWorker(anyLong(),any(),anyString(),any());
    }

    @Test void retriesARejectedResponseOnceAndAcceptsAWrappedValidAnswer() {
        drafts.run(null);
        var first = drafts.prepare(1, 20, "request-3", 8L, "propose\n" + INPUT);
        when(ai.getResult(1L, first.generation())).thenReturn(new PlatformIntelligenceService.InvocationResult(
                first.generation(), 1L, 2L, "SUCCESS", "No decision", null));
        drafts.poll();
        var retry = drafts.find(1, 20, "request-3", false);
        assertEquals("QUEUED", retry.state());
        assertNotEquals(first.generation(), retry.generation());
        assertEquals(first.revision(), retry.revision());
        when(ai.getResult(1L, retry.generation())).thenReturn(new PlatformIntelligenceService.InvocationResult(
                retry.generation(), 2L, 3L, "SUCCESS", "Decision:\n" + RESULT + "\nEnd.", null));
        drafts.poll();
        assertEquals("READY", drafts.find(1, 20, "request-3", false).state());
    }

    @Test void unavailableCapacityDefersExecutionWithoutAnsweringTheWaitingWorkitem() {
        drafts.run(null);
        var d = drafts.prepare(1, 20, "request-3", 8L, "propose\n" + INPUT);
        when(ai.invoke(eq(1L), eq(d.generation()), anyString()))
                .thenThrow(new PlatformIntelligenceService.UnavailableException(
                        new PlatformIntelligenceService.CapabilityStatus(99L, PlatformIntelligenceService.Availability.RUNTIME_UNAVAILABLE)));
        for (int attempt = 0; attempt < 4; attempt++) {
            jdbc.update("UPDATE workitem_quick_decision SET next_poll=NOW(3)");
            drafts.poll();
            assertEquals(attempt == 3 ? "NO_CAPACITY" : "WAIT_CAPACITY",
                    drafts.find(1, 20, "request-3", false).state());
        }
        assertNull(jdbc.queryForObject("SELECT actor_id FROM workitem_quick_decision", Long.class));
    }

    @Test void refusesIncorrectOrUnboundedGeneratedAnswers() {
        assertThrows(BizException.class, () -> DecisionSuggestions.parse(RESULT, new com.aliyun.autowonder.json.JSONObject().fluentPut("kind", "PROGRESS")));
        var input = JSON.parseObject(INPUT);
        assertThrows(BizException.class, () -> DecisionSuggestions.parse(RESULT.replace("\"choice\":\"trial\"","\"wrong\":12"),input));
        assertThrows(BizException.class, () -> DecisionSuggestions.parse("{\"question\":\"why\",\"options\":[]}",input));
        assertThrows(BizException.class, () -> DecisionSuggestions.parse("x".repeat(20001),input));
        assertEquals(0,DecisionSuggestions.parse("{\"question\":\"Approve revision 2?\",\"options\":[]}",
                JSON.parseObject("{\"kind\":\"APPROVAL\"}")).options().size());
    }

    @Test void extractsFencedJsonWithStrayBracesAndValidatesTargetAgentIdsAndHumanActor() {
        String wrapped = "分析笔记：{note: not-json}\n```json\n"
                + "{\"question\":\"进展：CR 已通过 CI。\\n卡点：待确定验收路径。\\n决策：是否直接交 QA？\","
                + "\"options\":["
                + "{\"label\":\"交 Terraform QA 独立验收\",\"actor\":\"AGENT\",\"instruction\":\"请 QA 复核 MR #123 的 ACC 与 CI 证据。\",\"tradeoff\":\"依据：RD 已通过远程 CI。\\n取舍：直接推进至验收阶段。\",\"targetAgentId\":103},"
                + "{\"label\":\"先由人工协调平台恢复\",\"actor\":\"HUMAN\",\"instruction\":\"由负责人先联系平台侧处理外部故障，恢复后再唤醒 RD。\",\"tradeoff\":\"依据：平台侧持续报错。\\n取舍：不让数字员工空跑。\",\"targetAgentId\":103}"
                + "]}\n```";
        var ctx = JSON.parseObject("{\"kind\":\"PROGRESS\",\"allowedTargetAgentIds\":[102,103]}");
        var proposal = DecisionSuggestions.parse(wrapped, ctx);
        assertEquals(2, proposal.options().size());
        assertEquals("AGENT", proposal.options().get(0).actor());
        assertEquals(103L, proposal.options().get(0).targetAgentId());
        assertTrue(proposal.options().get(1).isHumanAction());
        assertNull(proposal.options().get(1).targetAgentId(), "human option must never carry a targetAgentId");

        // Excessively long button label (> 56 chars) is rejected to preserve human readability
        String tooLongLabel = "{\"question\":\"进展：完成。\\n卡点：待选。\\n决策：选哪条？\",\"options\":["
                + "{\"label\":\"" + "超长按钮标题".repeat(12) + "\",\"actor\":\"AGENT\",\"instruction\":\"执行\",\"tradeoff\":\"依据：a\\n取舍：b\"},"
                + "{\"label\":\"正常短标题\",\"actor\":\"HUMAN\",\"instruction\":\"记录\",\"tradeoff\":\"依据：a\\n取舍：b\"}]}";
        assertThrows(BizException.class, () -> DecisionSuggestions.parse(tooLongLabel, ctx));
    }

    @Test void enforcesConservativeAutoDispatchGuardsAndSupportsLegacyStoredRows() {
        var progressCtx = JSON.parseObject("{\"kind\":\"PROGRESS\",\"allowedTargetAgentIds\":[103]}");
        var handoffCtx = JSON.parseObject("{\"kind\":\"HANDOFF\",\"allowedTargetAgentIds\":[103]}");
        var approvalCtx = JSON.parseObject("{\"kind\":\"APPROVAL\"}");

        // 1. Valid AUTO_AGENT with AGENT option 0 -> autoExecutable=true, autoBlockReason=null
        String autoJson = """
                {
                  "question":"进展：CR 已通过 CI。\\n卡点：待交 QA 验收。\\n决策：是否直接交 QA？",
                  "nextOwner":"AUTO_AGENT",
                  "autoExecutable":true,
                  "recommendedOptionIndex":0,
                  "autoBlockReason":"should be cleared",
                  "options":[
                    {"label":"交 QA 独立验收","actor":"AGENT","instruction":"请 QA 验收","tradeoff":"依据：CI 通过\\n取舍：直达验收","targetAgentId":103},
                    {"label":"人工复核","actor":"HUMAN","instruction":"先人工看一眼","tradeoff":"依据：保守\\n取舍：慢一拍"}
                  ]
                }
                """;
        var autoProposal = DecisionSuggestions.parse(autoJson, progressCtx);
        assertEquals("AUTO_AGENT", autoProposal.nextOwner());
        assertEquals(Boolean.TRUE, autoProposal.autoExecutable());
        assertEquals(0, autoProposal.recommendedOptionIndex());
        assertNull(autoProposal.autoBlockReason());

        // 2. HUMAN_DECISION with AGENT option 0 (e.g. #42375 confirming prod launch) -> never autoExecutable
        String humanGateJson = """
                {
                  "question":"进展：修复已合入。\\n卡点：缺少正式上线回执。\\n决策：是否已上线并交 QA 复验？",
                  "nextOwner":"HUMAN_DECISION",
                  "autoExecutable":true,
                  "recommendedOptionIndex":0,
                  "autoBlockReason":"缺少人工正式上线回执，需真人确认后方可授权 QA 复验",
                  "options":[
                    {"label":"确认已上线并授权 QA 只读复验","actor":"AGENT","instruction":"请 QA 只读复验","tradeoff":"依据：上线后可闭环\\n取舍：需真人确认回执"}
                  ]
                }
                """;
        var humanGate = DecisionSuggestions.parse(humanGateJson, handoffCtx);
        assertEquals("HUMAN_DECISION", humanGate.nextOwner());
        assertEquals(Boolean.FALSE, humanGate.autoExecutable());
        assertEquals(0, humanGate.recommendedOptionIndex());
        assertEquals("缺少人工正式上线回执，需真人确认后方可授权 QA 复验", humanGate.autoBlockReason());

        // 3. APPROVAL always forces HUMAN_DECISION + autoExecutable=false
        String approvalLie = """
                {"question":"是否批准本次变更？","nextOwner":"AUTO_AGENT","autoExecutable":true,"recommendedOptionIndex":0,"options":[]}
                """;
        var approval = DecisionSuggestions.parse(approvalLie, approvalCtx);
        assertEquals("HUMAN_DECISION", approval.nextOwner());
        assertEquals(Boolean.FALSE, approval.autoExecutable());
        assertNull(approval.recommendedOptionIndex());
        assertNotNull(approval.autoBlockReason());

        // 4. Out-of-bounds recommendedOptionIndex downgrades AUTO_AGENT -> HUMAN_DECISION + autoExecutable=false
        String outOfBounds = autoJson.replace("\"recommendedOptionIndex\":0", "\"recommendedOptionIndex\":5");
        var downgradedIdx = DecisionSuggestions.parse(outOfBounds, progressCtx);
        assertEquals("HUMAN_DECISION", downgradedIdx.nextOwner());
        assertEquals(Boolean.FALSE, downgradedIdx.autoExecutable());
        assertNull(downgradedIdx.recommendedOptionIndex());
        assertNotNull(downgradedIdx.autoBlockReason());

        // 5. Recommended option pointing to HUMAN actor downgrades AUTO_AGENT -> HUMAN_ACTION + autoExecutable=false
        String humanActorIdx = autoJson.replace("\"recommendedOptionIndex\":0", "\"recommendedOptionIndex\":1");
        var downgradedActor = DecisionSuggestions.parse(humanActorIdx, progressCtx);
        assertEquals("HUMAN_ACTION", downgradedActor.nextOwner());
        assertEquals(Boolean.FALSE, downgradedActor.autoExecutable());
        assertEquals(1, downgradedActor.recommendedOptionIndex());
        assertNotNull(downgradedActor.autoBlockReason());

        // 6. Overlong autoBlockReason is capped to <= 160 chars
        String longReason = humanGateJson.replace("缺少人工正式上线回执，需真人确认后方可授权 QA 复验", "阻断说明".repeat(50));
        var capped = DecisionSuggestions.parse(longReason, handoffCtx);
        assertTrue(capped.autoBlockReason().length() <= DecisionSuggestions.MAX_AUTO_BLOCK_REASON_LENGTH);

        // 7. DB persistence round-trip + legacy JSON array backward compatibility
        drafts.run(null);
        var d = drafts.prepare(1, 30, "v3-p-1", 8L, "propose\n" + progressCtx.toJSONString());
        when(ai.invoke(1L, d.generation(), d.prompt())).thenReturn(
                new PlatformIntelligenceService.InvocationResult(d.generation(), 1L, 2L, "SUCCESS", autoJson, null));
        drafts.poll();
        var loaded = drafts.find(1, 30, "v3-p-1", false);
        assertEquals("READY", loaded.state());
        assertEquals("AUTO_AGENT", loaded.nextOwner());
        assertTrue(loaded.autoExecutable());
        assertEquals(0, loaded.recommendedOptionIndex());
        assertNull(loaded.autoBlockReason());

        // Legacy row with bare JSON array in options_json defaults safely to autoExecutable=false, nextOwner=null
        jdbc.update("INSERT INTO workitem_quick_decision(tenant_id,workitem_id,subject_key,revision,generation_id,agent_id,prompt,question,options_json,state,next_poll)"
                + " VALUES(1,31,'v2-legacy',1,?,8,'p','q',?,'READY',NOW(3))",
                UUID.randomUUID().toString(),
                "[{\"label\":\"旧方案\",\"actor\":\"AGENT\",\"instruction\":\"执行\",\"tradeoff\":\"依据：a\"}]");
        var legacy = drafts.find(1, 31, "v2-legacy", false);
        assertEquals("READY", legacy.state());
        assertEquals(1, legacy.options().size());
        assertNull(legacy.nextOwner());
        assertFalse(legacy.autoExecutable());
        assertNull(legacy.recommendedOptionIndex());
        assertNull(legacy.autoBlockReason());
    }

    @Test void normalizeAutoDispatchHandlesDegenerateInputsAndParseFallbacks() {
        var agentOpt = new DecisionSuggestions.Option("Go", "run", "fast", null, 103L, null, "AGENT");
        var humanOpt = new DecisionSuggestions.Option("Human", "do", "slow", null, null, null, "HUMAN");
        var humanPolicy = DecisionSuggestions.normalizeAutoDispatch("PROGRESS", java.util.List.of(agentOpt, humanOpt),
                "AUTO_AGENT", true, 1, null);
        assertEquals("HUMAN_ACTION", humanPolicy.nextOwner());
        assertFalse(humanPolicy.autoExecutable());
        var nullOptPolicy = DecisionSuggestions.normalizeAutoDispatch("PROGRESS", null,
                "AUTO_AGENT", true, 0, null);
        assertEquals("HUMAN_DECISION", nullOptPolicy.nextOwner());
        assertFalse(nullOptPolicy.autoExecutable());
        var emptyOptsAdvPolicy = DecisionSuggestions.normalizeAutoDispatch("HANDOFF", java.util.List.of(humanOpt),
                "AUTO_AGENT", true, 0, "old reason");
        assertEquals("HUMAN_ACTION", emptyOptsAdvPolicy.nextOwner());
        assertFalse(emptyOptsAdvPolicy.autoExecutable());
        var humanOwnerPolicy = DecisionSuggestions.normalizeAutoDispatch("HANDOFF", java.util.List.of(agentOpt),
                "HUMAN_DECISION", true, 0, null);
        assertEquals("HUMAN_DECISION", humanOwnerPolicy.nextOwner());
        assertFalse(humanOwnerPolicy.autoExecutable());
        var recOutOfRange = DecisionSuggestions.normalizeAutoDispatch("PROGRESS", java.util.List.of(agentOpt),
                "AUTO_AGENT", true, 3, null);
        assertEquals("HUMAN_DECISION", recOutOfRange.nextOwner());
        assertFalse(recOutOfRange.autoExecutable());
        var blankOwner = DecisionSuggestions.normalizeAutoDispatch("PROGRESS", java.util.List.of(agentOpt),
                "  ", true, 0, null);
        assertNotNull(blankOwner);

        assertEquals(false, DecisionSuggestions.text(null, 10));
        assertEquals(false, DecisionSuggestions.text(" ", 10));
        assertEquals(false, DecisionSuggestions.text("123456", 5));
        assertEquals(true, DecisionSuggestions.text("ok", 5));
        assertThrows(BizException.class, () -> DecisionSuggestions.parse(null, new com.aliyun.autowonder.json.JSONObject()));
        assertThrows(BizException.class, () -> DecisionSuggestions.parse("{\"options\":[]}", new com.aliyun.autowonder.json.JSONObject()));
        assertThrows(BizException.class, () -> DecisionSuggestions.parse("{\"question\":\"q\",\"options\":[]}",
                JSON.parseObject("{\"kind\":\"PROGRESS\",\"allowedTargetAgentIds\":[103]}")));
        var parsed = DecisionSuggestions.parse("{\"question\":\"q\",\"options\":[{\"label\":\"a\",\"instruction\":\"i\",\"tradeoff\":\"t\"},{\"label\":\"b\",\"instruction\":\"j\",\"tradeoff\":\"k\"}]}",
                JSON.parseObject("{\"kind\":\"PROGRESS\",\"allowedTargetAgentIds\":[103]}"));
        assertEquals("HUMAN_DECISION", parsed.nextOwner());
        assertFalse(parsed.autoExecutable());
        assertNotNull(parsed.autoBlockReason());
    }

    @Test void pollCoversFailureStatesAndInvalidReplyRetry() {
        drafts.run(null);
        var d1 = drafts.prepare(1, 40, "s1", 8L, "propose\n" + INPUT);
        when(ai.getResult(1L, d1.generation())).thenReturn(new PlatformIntelligenceService.InvocationResult(
                d1.generation(), 1L, 2L, "PROCESSING", null, null));
        var d2 = drafts.prepare(1, 41, "s2", 8L, "propose\n" + INPUT);
        when(ai.getResult(1L, d2.generation())).thenReturn(new PlatformIntelligenceService.InvocationResult(
                d2.generation(), 1L, 2L, "FAILED", null, "bad"));
        var d3 = drafts.prepare(1, 42, "s3", 8L, "propose\n" + INPUT);
        when(ai.getResult(1L, d3.generation())).thenThrow(new com.aliyun.autowonder.dispatch.ExecutorProtocolCompatibilityException("feat"));
        var d4 = drafts.prepare(1, 43, "s4", 8L, "propose\n" + INPUT);
        when(ai.getResult(1L, d4.generation())).thenThrow(new org.springframework.dao.DataAccessResourceFailureException("db"));
        var d5 = drafts.prepare(1, 44, "s5", 8L, "propose\n" + INPUT);
        when(ai.getResult(1L, d5.generation())).thenThrow(new RuntimeException("boom"));
        var d6 = drafts.prepare(1, 45, "s6", 8L, "propose\n" + INPUT);
        when(ai.getResult(1L, d6.generation())).thenThrow(new PlatformIntelligenceService.UnavailableException(
                new PlatformIntelligenceService.CapabilityStatus(1L, PlatformIntelligenceService.Availability.AGENT_OFFLINE)));
        var d7 = drafts.prepare(1, 46, "s7", 8L, "propose\n" + INPUT);
        when(ai.getResult(1L, d7.generation())).thenReturn(new PlatformIntelligenceService.InvocationResult(
                d7.generation(), 1L, 2L, "SUCCESS", "No decision", null));
        var d8 = drafts.prepare(1, 47, "s8", 8L, "propose\n" + INPUT);
        when(ai.getResult(1L, d8.generation())).thenReturn(null);
        when(ai.invoke(1L, d8.generation(), d8.prompt())).thenReturn(
                new PlatformIntelligenceService.InvocationResult(d8.generation(), 1L, 2L, "SUCCESS", RESULT, null));

        drafts.poll();

        assertEquals("GENERATING", drafts.find(1, 40, "s1", false).state());
        assertEquals("AGENT_FAILED", drafts.find(1, 41, "s2", false).state());
        assertEquals("PROTOCOL", drafts.find(1, 42, "s3", false).state());
        assertEquals("STORAGE_FAILED", drafts.find(1, 43, "s4", false).state());
        assertEquals("START_FAILED", drafts.find(1, 44, "s5", false).state());
        assertEquals("WAIT_CAPACITY", drafts.find(1, 45, "s6", false).state());
        drafts.poll();
        assertEquals("QUEUED", drafts.find(1, 46, "s7", false).state());
        assertEquals("READY", drafts.find(1, 47, "s8", false).state());

        jdbc.update("UPDATE workitem_quick_decision SET next_poll=NOW(3) WHERE workitem_id=46");
        var retried = drafts.find(1, 46, "s7", false);
        when(ai.getResult(1L, retried.generation())).thenReturn(new PlatformIntelligenceService.InvocationResult(
                retried.generation(), 1L, 2L, "SUCCESS", "No decision", null));
        drafts.poll();
        assertEquals("INVALID_REPLY", drafts.find(1, 46, "s7", false).state());
    }

    @Test void parseCoversDegenerateCandidatesDuplicatesAndInputValidation() {
        var progressCtx = JSON.parseObject("{\"kind\":\"PROGRESS\",\"allowedTargetAgentIds\":[103]}");
        assertThrows(BizException.class, () -> DecisionSuggestions.parse("   ", progressCtx));
        assertThrows(BizException.class, () -> DecisionSuggestions.parse("just prose", progressCtx));
        assertThrows(BizException.class, () -> DecisionSuggestions.parse("{unbalanced", progressCtx));
        assertThrows(BizException.class, () -> DecisionSuggestions.parse(
                "{\"question\":\"q\",\"options\":[null,{\"label\":\"a\",\"instruction\":\"i\",\"tradeoff\":\"t\"}]}", progressCtx));
        assertThrows(BizException.class, () -> DecisionSuggestions.parse(
                "{\"question\":\"q\",\"options\":[{\"label\":\"a\",\"instruction\":\"i\",\"tradeoff\":\"t\"},{\"label\":\"a\",\"instruction\":\"j\",\"tradeoff\":\"u\"}]}", progressCtx));
        assertThrows(BizException.class, () -> DecisionSuggestions.parse(
                "{\"question\":\"q\",\"options\":[{\"label\":\"\",\"instruction\":\"i\",\"tradeoff\":\"t\"},{\"label\":\"b\",\"instruction\":\"j\",\"tradeoff\":\"u\"}]}", progressCtx));
        assertThrows(BizException.class, () -> DecisionSuggestions.parse(
                "{\"question\":\"q\",\"options\":[{\"label\":\"a\",\"instruction\":\"\",\"tradeoff\":\"t\"},{\"label\":\"b\",\"instruction\":\"j\",\"tradeoff\":\"u\"}]}", progressCtx));

        String valid = "{\"question\":\"q\",\"options\":[{\"label\":\"a\",\"instruction\":\"i\",\"tradeoff\":\"t\"},{\"label\":\"b\",\"instruction\":\"j\",\"tradeoff\":\"u\"}]}";
        String proseWithBraces = "note {not json \"escaped\\\"quote\"} then " + valid;
        var parsed = DecisionSuggestions.parse(proseWithBraces, progressCtx);
        assertNotNull(parsed);
        assertEquals(2, parsed.options().size());
        assertEquals("HUMAN_DECISION", parsed.nextOwner());

        String fencedBadThenGood = "```json\n{\"question\":\"q\",\"options\":[]}\n```\n```json\n" + valid + "\n```";
        assertNotNull(DecisionSuggestions.parse(fencedBadThenGood, progressCtx));

        var inputCtx = JSON.parseObject(INPUT);
        assertThrows(BizException.class, () -> DecisionSuggestions.parse(
                "{\"question\":\"q\",\"options\":[{\"label\":\"a\",\"instruction\":\"i\",\"tradeoff\":\"t\"}]}", inputCtx));
        var inputParsed = DecisionSuggestions.parse(
                "{\"question\":\"q\",\"options\":[{\"label\":\"a\",\"instruction\":\"i\",\"tradeoff\":\"t\",\"answer\":{\"choice\":\"x\"}}]}", inputCtx);
        assertEquals(1, inputParsed.options().size());

        var handoffCtx = JSON.parseObject("{\"kind\":\"HANDOFF\",\"allowedTargetAgentIds\":[]}");
        var handoffParsed = DecisionSuggestions.parse(
                "{\"question\":\"q\",\"options\":[{\"label\":\"a\",\"instruction\":\"i\",\"tradeoff\":\"t\",\"actor\":\"HUMAN\",\"targetAgentId\":103},{\"label\":\"b\",\"instruction\":\"j\",\"tradeoff\":\"u\",\"actor\":\"AGENT\",\"targetAgentId\":103}]}", handoffCtx);
        assertEquals("HUMAN", handoffParsed.options().get(0).actor());
        assertNull(handoffParsed.options().get(0).targetAgentId());
        assertEquals(103L, handoffParsed.options().get(1).targetAgentId());
        var agentOpt = new DecisionSuggestions.Option("Go", "run", "fast", null, 103L, null, "AGENT");
        assertNotNull(DecisionSuggestions.normalizeAutoDispatch("PROGRESS", java.util.List.of(agentOpt),
                "BOGUS_OWNER", true, -1, "  "));
    }

    @Test void promoteToAutoAdvanceUpdatesReadyDraftInPlaceAndRejectsStaleRevision() {
        drafts.run(null);
        var prepared = drafts.prepare(1, 25, "v3-handoff-9-6", 8L, "prompt\n{\"kind\":\"HANDOFF\"}");
        when(ai.invoke(1L, prepared.generation(), prepared.prompt())).thenReturn(
                new PlatformIntelligenceService.InvocationResult(
                        prepared.generation(), 1L, 2L, "SUCCESS",
                        "{\"question\":\"进展：完成验证\\n卡点：待人处理\\n决策：是否已解决\","
                                + "\"nextOwner\":\"HUMAN_ACTION\",\"autoExecutable\":false,"
                                + "\"recommendedOptionIndex\":0,\"autoBlockReason\":\"需人工先合并 CR\","
                                + "\"options\":[{\"label\":\"人工合并 CR\",\"instruction\":\"请真人合并 CR\","
                                + "\"tradeoff\":\"依据：QA 已通过\\n取舍：人工操作\",\"actor\":\"HUMAN\"}]}",
                        null));
        drafts.poll();
        var ready = drafts.find(1, 25, "v3-handoff-9-6", false);
        assertEquals("READY", ready.state());
        assertEquals("HUMAN_ACTION", ready.nextOwner());
        assertFalse(ready.autoExecutable());

        var promotedOpt = new DecisionSuggestions.Option("人类已解决，交由 RD 继续处理", "人类已完成前置处理",
                "依据：人类确认\\n取舍：转入自动推进", null, 103L, null, "AGENT");
        var promoted = new DecisionSuggestions.Proposal(ready.question(), java.util.List.of(promotedOpt),
                DecisionSuggestions.OWNER_AUTO_AGENT, Boolean.TRUE, 0, null);
        int nextRev = drafts.promoteToAutoAdvance(ready, promoted);
        assertEquals(ready.revision() + 1, nextRev);

        var reloaded = drafts.find(1, 25, "v3-handoff-9-6", false);
        assertEquals("READY", reloaded.state());
        assertEquals(nextRev, reloaded.revision());
        assertEquals("AUTO_AGENT", reloaded.nextOwner());
        assertTrue(reloaded.autoExecutable());
        assertEquals(0, reloaded.recommendedOptionIndex());
        assertNull(reloaded.autoBlockReason());
        assertEquals(1, reloaded.options().size());
        assertEquals("AGENT", reloaded.options().get(0).actor());
        assertEquals(103L, reloaded.options().get(0).targetAgentId());

        // Stale revision must conflict
        assertThrows(BizException.class, () -> drafts.promoteToAutoAdvance(ready, promoted));
    }

    @Test void latestCommentIdsOrdersByGmtCreateDescThenIdDescLikeSingleWorkitemQuery() {
        jdbc.execute("CREATE TABLE workitem_comment ("
                + "id BIGINT PRIMARY KEY, "
                + "tenant_id BIGINT NOT NULL, "
                + "source_type VARCHAR(32) NOT NULL, "
                + "workitem_id BIGINT NOT NULL, "
                + "gmt_create TIMESTAMP(3) NOT NULL)");
        // Workitem 38587: external mirrored comment has larger id (96496) but earlier gmt_create than local comment (96495).
        jdbc.update("INSERT INTO workitem_comment(id, tenant_id, source_type, workitem_id, gmt_create) VALUES "
                + "(96472, 10001, 'WORKITEM', 38587, TIMESTAMP '2026-12-08 11:28:42.323'), "
                + "(96495, 10001, 'WORKITEM', 38587, TIMESTAMP '2026-12-08 11:40:57.032'), "
                + "(96496, 10001, 'WORKITEM', 38587, TIMESTAMP '2026-12-08 11:40:44.000'), "
                // Non-WORKITEM source_type and other tenant must be ignored.
                + "(99999, 10001, 'SCHEDULED_TASK_RUN', 38587, TIMESTAMP '2026-12-08 12:00:00.000'), "
                + "(99998, 20002, 'WORKITEM', 38587, TIMESTAMP '2026-12-08 12:00:00.000'), "
                // Workitem 38588: identical gmt_create breaks tie by larger id.
                + "(101, 10001, 'WORKITEM', 38588, TIMESTAMP '2026-12-08 11:50:00.000'), "
                + "(105, 10001, 'WORKITEM', 38588, TIMESTAMP '2026-12-08 11:50:00.000')");

        var latest = drafts.latestCommentIds(10001L, java.util.List.of(38587L, 38588L, 38589L));
        assertEquals(96495L, latest.get(38587L));
        assertEquals(105L, latest.get(38588L));
        assertFalse(latest.containsKey(38589L));

        // Legacy schema without source_type column must also preserve gmt_create DESC, id DESC ordering.
        JdbcTemplate legacyJdbc = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", ""));
        legacyJdbc.execute("CREATE TABLE workitem_comment ("
                + "id BIGINT PRIMARY KEY, "
                + "tenant_id BIGINT NOT NULL, "
                + "workitem_id BIGINT NOT NULL, "
                + "gmt_create TIMESTAMP(3) NOT NULL)");
        legacyJdbc.update("INSERT INTO workitem_comment(id, tenant_id, workitem_id, gmt_create) VALUES "
                + "(96495, 10001, 38587, TIMESTAMP '2026-12-08 11:40:57.032'), "
                + "(96496, 10001, 38587, TIMESTAMP '2026-12-08 11:40:44.000')");
        DecisionSuggestions legacyDrafts = new DecisionSuggestions(legacyJdbc, ai);
        assertEquals(96495L, legacyDrafts.latestCommentIds(10001L, java.util.List.of(38587L)).get(38587L));
    }

    @Test void reviveRecoverableRequeuesRecentTransientFailuresAndClearsCapacityRetries() {
        drafts.run(null);
        var noCap = drafts.prepare(1, 50, "v3-handoff-1-1", 8L,
                "propose\n{\"kind\":\"HANDOFF\",\"capacityRetries\":3}");
        var tooFresh = drafts.prepare(1, 51, "v3-handoff-1-2", 8L,
                "propose\n{\"kind\":\"HANDOFF\",\"capacityRetries\":3}");
        var tooOld = drafts.prepare(1, 52, "v3-handoff-1-3", 8L,
                "propose\n{\"kind\":\"HANDOFF\",\"capacityRetries\":3}");
        jdbc.update("UPDATE workitem_quick_decision SET state='NO_CAPACITY', "
                + "next_poll=TIMESTAMPADD(MINUTE,-10,NOW(3)), created_at=TIMESTAMPADD(HOUR,-1,NOW(3)) WHERE id=?", noCap.id());
        jdbc.update("UPDATE workitem_quick_decision SET state='NO_CAPACITY', "
                + "next_poll=TIMESTAMPADD(MINUTE,-1,NOW(3)), created_at=TIMESTAMPADD(MINUTE,-2,NOW(3)) WHERE id=?", tooFresh.id());
        jdbc.update("UPDATE workitem_quick_decision SET state='NO_CAPACITY', "
                + "next_poll=TIMESTAMPADD(HOUR,-7,NOW(3)), created_at=TIMESTAMPADD(HOUR,-8,NOW(3)) WHERE id=?", tooOld.id());

        drafts.reviveRecoverable();

        var revived = drafts.find(1, 50, "v3-handoff-1-1", false);
        assertEquals("QUEUED", revived.state());
        assertNotEquals(noCap.generation(), revived.generation());
        assertFalse(revived.prompt().contains("capacityRetries"));
        assertEquals("NO_CAPACITY", drafts.find(1, 51, "v3-handoff-1-2", false).state());
        assertEquals("NO_CAPACITY", drafts.find(1, 52, "v3-handoff-1-3", false).state());
    }
}
