package com.aliyun.autowonder.workitem.decision;

import com.aliyun.autowonder.access.WorkspaceAccessLevel;
import com.aliyun.autowonder.access.WorkspaceDomain;
import com.aliyun.autowonder.agent.AgentDO;
import com.aliyun.autowonder.agent.AgentDao;
import com.aliyun.autowonder.approval.ApprovalAdmissionGuard;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.dispatch.*;
import com.aliyun.autowonder.json.JSONObject;
import com.aliyun.autowonder.sdlc.SdlcStepDO;
import com.aliyun.autowonder.sdlc.SdlcStepDao;
import com.aliyun.autowonder.statemachine.StatusNodeDO;
import com.aliyun.autowonder.statemachine.StatusNodeDao;
import com.aliyun.autowonder.workitem.*;
import com.aliyun.autowonder.workspace.WorkspaceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.aliyun.autowonder.guidance.GuidanceDO;
import com.aliyun.autowonder.workitem.dto.CommentVO;
import org.springframework.context.i18n.LocaleContextHolder;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class QuickDecisionServiceTest {
    private final DecisionSuggestions drafts=mock(DecisionSuggestions.class);
    private final WorkitemDao items=mock(WorkitemDao.class);
    private final WorkitemService workitems=mock(WorkitemService.class);
    private final WorkitemCommentDao comments=mock(WorkitemCommentDao.class);
    private final StatusNodeDao nodes=mock(StatusNodeDao.class);
    private final DispatchDao dispatches=mock(DispatchDao.class);
    private final DispatchService delivery=mock(DispatchService.class);
    private final DispatchRequestService requests=mock(DispatchRequestService.class);
    private final DispatchRecoveryService recovery=mock(DispatchRecoveryService.class);
    private final AgentDao agents=mock(AgentDao.class);
    private final SdlcStepDao steps=mock(SdlcStepDao.class);
    private final WorkspaceService access=mock(WorkspaceService.class);
    private final ApprovalAdmissionGuard executionApprovalGuard = mock(ApprovalAdmissionGuard.class);
    private final com.aliyun.autowonder.guidance.GuidanceService guidance = mock(com.aliyun.autowonder.guidance.GuidanceService.class);
    private final QuickDecisionService service=new QuickDecisionService(drafts,items,workitems,comments,
            mock(WorkitemEventDao.class),nodes,dispatches,delivery,requests,recovery,mock(ExecutionAvailabilityService.class),
            agents,steps,mock(AgentSdlcResolver.class),access,guidance,executionApprovalGuard);
    private final DispatchDO source = new DispatchDO();
    private final DecisionSuggestions.Draft d = new DecisionSuggestions.Draft(7,1,2,"v3-handoff-9-6",1,UUID.randomUUID(),
            4L,"prompt","What next?",List.of(new DecisionSuggestions.Option("Test","Use staging","Costs one run",null)),"READY");

    @BeforeEach void setup() {
        var w=new WorkitemDO(); w.setId(2L); w.setTenantId(1L); w.setVersion(9); w.setStatusNodeId(3L);
        w.setAssigneeType("HUMAN"); w.setAssigneeRef(5L);
        when(items.findByIdForUpdate(2L,1L)).thenReturn(w);
        var node=new StatusNodeDO(); node.setCategory("IN_PROGRESS"); when(nodes.findById(3L)).thenReturn(node);
        source.setId(6L); source.setTenantId(1L); source.setWorkitemId(2L); source.setAgentId(4L);
        source.setStatus("SUCCEEDED"); source.setSdlcStepId(14L);
        when(dispatches.listByWorkitem(1L,2L)).thenReturn(List.of(source));
        when(dispatches.listByWorkitemForUpdate(1L,2L)).thenReturn(List.of(source));
        when(access.activeAccessLevel(1,5)).thenReturn(WorkspaceAccessLevel.READ_WRITE);
        when(access.activeReadOnlyDomains(1,5)).thenReturn(Set.of());
        when(drafts.find(1,2,"v3-handoff-9-6",true)).thenReturn(d);
    }
    private QuickDecisionService.Command cmd(int revision,String action,Integer option,String text){
        return new QuickDecisionService.Command(7,revision,action,option,text,null,null);
    }
    @Test void followupKeepsWorkflowWaitingAndStaleOrForeignDecisionsDoNothing() {
        service.act(1,2,5,cmd(1,"clarify",null,"What about downtime?"));
        verify(drafts).revise(eq(d),contains("What about downtime?"));
        assertThrows(BizException.class,()->service.act(1,2,5,cmd(2,"custom",null,"stale")));
        when(access.activeAccessLevel(1,8)).thenReturn(WorkspaceAccessLevel.READ_WRITE);
        assertThrows(BizException.class,()->service.act(1,2,8,cmd(1,"custom",null,"someone else's work")));
        verifyNoInteractions(delivery,workitems);
    }
    @Test void rejectedExecutionApprovalLeavesAssignmentAndDecisionUntouched() {
        var agent = new AgentDO(); agent.setId(4L); agent.setTenantId(1L); agent.setOnlineVersionId(8L);
        when(agents.findById(4L)).thenReturn(agent);
        var step = new SdlcStepDO(); step.setId(14L); step.setTenantId(1L); step.setSdlcId(10L);
        when(steps.findById(14L)).thenReturn(step);
        var denied = BizException.keyed(ErrorCode.CONFLICT, ApprovalAdmissionGuard.EXECUTION_BLOCKED_KEY,
                new Object[0], "execution approval entry rejected: APPROVAL_MISSING");
        doThrow(denied).when(executionApprovalGuard).requireExecutionStart(1, 2, 4L, 10L);

        assertSame(denied, assertThrows(BizException.class, () -> service.act(1, 2, 5, cmd(1, "option", 0, null))));
        verify(items, never()).updateSdlcAndStep(anyLong(), anyLong(), anyLong(), anyLong(), anyInt(), anyLong());
        verify(items, never()).updateAssignee(anyLong(), anyLong(), anyString(), anyLong(), anyInt(), anyLong());
        verify(drafts, never()).applied(any(), anyLong(), anyString(), any(), any());
        verifyNoInteractions(delivery, workitems, guidance);
    }

    @Test void optionReturnsWorkToSameWorkerAndStepWithHumanInstruction() {
        var agent=new AgentDO(); agent.setId(4L); agent.setTenantId(1L); agent.setOnlineVersionId(8L);
        when(agents.findById(4L)).thenReturn(agent);
        var step=new SdlcStepDO(); step.setId(14L); step.setTenantId(1L); step.setSdlcId(10L);
        when(steps.findById(14L)).thenReturn(step);
        when(items.updateSdlcAndStep(2L,1L,10L,14L,9,5L)).thenReturn(1);
        when(items.updateAssignee(2L,1L,"AGENT",4L,9,5L)).thenReturn(1);
        var next=new DispatchDO(); next.setId(99L);
        when(delivery.enqueueWorkerContinuation(1,2,14,4,6,5,"decision:7")).thenReturn(next);
        service.act(1,2,5,cmd(1,"option",0,null));
        verify(workitems).addComment(2,"Use staging",1,5);
        verify(delivery).runPendingAfterCommit(99);
        verify(drafts).applied(d,5,"option",0,"Use staging");
    }
    @Test void runningWorkerAnywhereSuppressesProgressAndInvalidatesAnOpenChoice() {
        var item = items.findByIdForUpdate(2L, 1L);
        item.setAssigneeType("AGENT"); item.setAssigneeRef(4L);
        var older = new DispatchDO(); older.setId(3L); older.setStatus("RUNNING");
        when(dispatches.listByWorkitem(1L,2L)).thenReturn(List.of(older,source));
        when(dispatches.listByWorkitemForUpdate(1L,2L)).thenReturn(List.of(older,source));
        assertNull(service.card(1,2,5,true));
        assertThrows(BizException.class, () -> service.act(1,2,5,cmd(1,"standard",0,null)));
        verifyNoInteractions(drafts,delivery,guidance,workitems);
    }

    @Test void queuedWorkReceivesTheChosenInstructionWithoutASecondFormalDispatch() {
        var item = items.findByIdForUpdate(2L, 1L);
        item.setAssigneeType("AGENT"); item.setAssigneeRef(4L);
        source.setStatus("PENDING");
        when(drafts.find(1,2,"v3-p-9-6-PENDING-6-PENDING-q",true)).thenReturn(d);
        var comment = new CommentVO(); comment.setId(10L);
        var sent = new GuidanceDO(); sent.setDispatchId(11L);
        when(workitems.addComment(2,"Use staging",1,5)).thenReturn(comment);
        when(guidance.create(1,2,10,4,5)).thenReturn(sent);
        service.act(1,2,5,cmd(1,"option",0,null));
        verify(guidance).create(1,2,10,4,5);
        verifyNoInteractions(delivery);
    }

    @Test void itemWithoutAnyDispatchGetsThreeChoicesAndCanStartItsFirstStep() {
        var item = items.findByIdForUpdate(2L, 1L);
        item.setAssigneeType("AGENT"); item.setAssigneeRef(4L); item.setCurrentStepId(14L);
        when(dispatches.listByWorkitem(1L,2L)).thenReturn(List.of());
        when(dispatches.listByWorkitemForUpdate(1L,2L)).thenReturn(List.of());
        var queued = new DecisionSuggestions.Draft(7,1,2,"v3-p-9-new-none-i",1,UUID.randomUUID(),4L,"prompt",null,List.of(),"QUEUED");
        when(drafts.find(1,2,queued.subject(),true)).thenReturn(queued);
        var agent = new AgentDO(); agent.setId(4L); agent.setTenantId(1L); agent.setStatus("ONLINE"); agent.setOnlineVersionId(8L);
        when(agents.findById(4L)).thenReturn(agent);
        var card = service.card(1,2,5,true);
        assertEquals("PROGRESS",card.kind()); assertEquals(3,card.options().size()); assertTrue(card.canAct());
        var originalLocale = LocaleContextHolder.getLocaleContext();
        try {
            LocaleContextHolder.setLocale(Locale.US);
            assertEquals("Start the first delivery step", service.card(1,2,5,true).options().get(0).label());
            LocaleContextHolder.setLocale(Locale.CHINA);
            assertEquals("启动第一个交付步骤", service.card(1,2,5,true).options().get(0).label());
        } finally {
            LocaleContextHolder.setLocaleContext(originalLocale);
        }
        assertNull(service.card(1,2,5,false));
        var step = new SdlcStepDO(); step.setId(14L); step.setTenantId(1L); step.setSdlcId(10L);
        when(steps.findById(14L)).thenReturn(step);
        when(items.updateSdlcAndStep(2L,1L,10L,14L,9,5L)).thenReturn(1);
        when(items.updateAssignee(2L,1L,"AGENT",4L,9,5L)).thenReturn(1);
        var next = new DispatchDO(); next.setId(99L);
        when(delivery.enqueueAssignment(1,2,14,4,9,5)).thenReturn(next);
        service.act(1,2,5,cmd(1,"standard",1,null));
        verify(workitems).addComment(2,card.options().get(1).instruction(),1,5);
        verify(delivery).runPendingAfterCommit(99);
        when(access.activeAccessLevel(1,7)).thenReturn(WorkspaceAccessLevel.READ_ONLY);
        assertThrows(BizException.class,()->service.act(1,2,7,cmd(1,"standard",1,null)));
    }

    @Test void approvalRequiresExplicitApprovalAndItsOriginalReviewer() {
        source.setStatus("RUNNING");
        var req=new DispatchRequestService.Request(33,6,"APPROVAL","key",new JSONObject(),"PENDING",null,null,null,false,null,null);
        when(requests.list(1,2)).thenReturn(List.of(req));
        when(drafts.find(1,2,"v3-request-33",true)).thenReturn(d);
        assertThrows(BizException.class,()->service.act(1,2,5,cmd(1,"approve",null,null)));
        when(requests.canReply(1,req,5)).thenReturn(true);
        assertThrows(BizException.class,()->service.act(1,2,5,cmd(1,"custom",null,"looks good")));
        service.act(1,2,5,cmd(1,"approve",null,"checked"));
        verify(requests).reply(eq(1L),eq(2L),eq(33L),eq(5L),argThat(a->a.action().equals("approve") && a.content().getString("note").equals("checked")));
        verifyNoInteractions(delivery);
    }

    @Test void newCommentInvalidatesCacheAndTargetAgentOptionRoutesToRecommendedWorker() {
        var item = items.findByIdForUpdate(2L, 1L);
        item.setAssigneeType("AGENT"); item.setAssigneeRef(4L);
        when(comments.latestCommentId(1L, 2L)).thenReturn(88L);

        var qa = new AgentDO(); qa.setId(9L); qa.setTenantId(1L); qa.setName("Terraform QA 数字员工");
        qa.setStatus("ONLINE"); qa.setOnlineVersionId(19L);
        when(agents.findById(9L)).thenReturn(qa);
        var rd = new AgentDO(); rd.setId(4L); rd.setTenantId(1L); rd.setName("Terraform RD 数字员工");
        rd.setStatus("ONLINE"); rd.setOnlineVersionId(8L);
        when(agents.findById(4L)).thenReturn(rd);

        var readyDraft = new DecisionSuggestions.Draft(12, 1, 2, "v3-p-9-6-SUCCEEDED-6-SUCCEEDED-i-c88", 1, UUID.randomUUID(),
                4L, "prompt", "RD 已完成 MR 与 CI，下一步建议交 QA 独立验收。",
                List.of(
                        new DecisionSuggestions.Option("交 Terraform QA 独立验收", "请 QA 按最新评论验收 MR #99。", "依据：CI 已通过；取舍：直接进入验收。", null, 9L, null, "AGENT"),
                        new DecisionSuggestions.Option("RD 补测后验收", "补充边界用例后再交 QA。", "依据：存在边界场景；取舍：多一轮回归。", null, null, null, "AGENT")),
                "READY");
        when(drafts.find(1, 2, "v3-p-9-6-SUCCEEDED-6-SUCCEEDED-i-c88", true)).thenReturn(readyDraft);

        var card = service.card(1, 2, 5, true);
        assertEquals("READY", card.state());
        assertEquals("Terraform QA 数字员工", card.options().get(0).targetAgentName());

        var qaStep = new SdlcStepDO(); qaStep.setId(31L); qaStep.setTenantId(1L); qaStep.setSdlcId(30L);
        var flowsMock = mock(AgentSdlcResolver.class);
        when(flowsMock.resolveSdlcId(1L, 9L)).thenReturn(30L);
        when(flowsMock.firstStep(1L, 30L)).thenReturn(qaStep);
        var routedService = new QuickDecisionService(drafts, items, workitems, comments,
                mock(WorkitemEventDao.class), nodes, dispatches, delivery, requests, recovery,
                mock(ExecutionAvailabilityService.class), agents, steps, flowsMock, access, guidance, executionApprovalGuard);
        when(items.updateSdlcAndStep(2L, 1L, 30L, 31L, 9, 5L)).thenReturn(1);
        when(items.updateAssignee(2L, 1L, "AGENT", 9L, 9, 5L)).thenReturn(1);
        var next = new DispatchDO(); next.setId(120L);
        when(delivery.enqueueWorkerContinuation(1, 2, 31, 9, 6, 5, "decision:12")).thenReturn(next);

        routedService.act(1, 2, 5, new QuickDecisionService.Command(12, 1, "option", 0, null, null, null));
        verify(executionApprovalGuard).requireExecutionStart(1, 2, 9L, 30L);
        verify(items).updateAssignee(2L, 1L, "AGENT", 9L, 9, 5L);
        verify(workitems).addComment(2, "请 QA 按最新评论验收 MR #99。", 1, 5);
        verify(delivery).runPendingAfterCommit(120L);
    }

    @Test void fallbackSummaryHidesRawEnglishRuntimeNarration() {
        var item = items.findByIdForUpdate(2L, 1L);
        item.setAssigneeType("AGENT"); item.setAssigneeRef(4L);
        source.setResultSummary("I'll start by reading the runtime contract and input manifest to understand this step's requirements.");
        var node = nodes.findById(3L);
        node.setName("开发中");
        var queued = new DecisionSuggestions.Draft(7, 1, 2, "v3-p-9-6-SUCCEEDED-6-SUCCEEDED-i", 1, UUID.randomUUID(),
                4L, "prompt", null, List.of(), "QUEUED");
        when(drafts.find(1, 2, queued.subject(), true)).thenReturn(queued);
        var card = service.card(1, 2, 5, true);
        assertFalse(card.question().contains("I'll start by reading"));
        assertTrue(card.question().contains("当前状态：开发中"));
        assertTrue(card.question().contains("本轮步骤已全部完成"));
        assertNull(card.nextOwner());
        assertFalse(card.autoExecutable());
    }

    @Test void humanActionOptionRecordsCommentWithoutWakingDigitalWorker() {
        var humanDraft = new DecisionSuggestions.Draft(15, 1, 2, "v3-handoff-9-6", 1, UUID.randomUUID(),
                4L, "prompt", "进展：代码已推送。\n卡点：ACube 平台创建 ACC 持续失败。\n决策：是否先由人工协调平台？",
                List.of(
                        new DecisionSuggestions.Option("先由人工协调 ACube 恢复", "我先协调 ACube 预发 ACC 接口恢复，恢复后再触发 RD 复跑。", "依据：RD 已重试 6 次。\n取舍：避免数字员工空跑。", null, null, null, "HUMAN"),
                        new DecisionSuggestions.Option("由 RD 补离线证据", "补充离线记录。", "依据：可先留档。\n取舍：不解决主阻断。", null, null, null, "AGENT")),
                "READY");
        when(drafts.find(1, 2, "v3-handoff-9-6", true)).thenReturn(humanDraft);

        var card = service.card(1, 2, 5, false);
        assertEquals("HUMAN", card.options().get(0).actor());
        assertNull(card.options().get(0).targetAgentId());
        assertFalse(card.autoExecutable());

        service.act(1, 2, 5, new QuickDecisionService.Command(15, 1, "option", 0, null, null, null));
        verify(workitems).addComment(2, "我先协调 ACube 预发 ACC 接口恢复，恢复后再触发 RD 复跑。", 1, 5);
        verify(drafts).applied(humanDraft, 5, "option", 0, "我先协调 ACube 预发 ACC 接口恢复，恢复后再触发 RD 复跑。");
        verifyNoInteractions(delivery, guidance);
        verify(items, never()).updateAssignee(anyLong(), anyLong(), anyString(), anyLong(), anyInt(), anyLong());
    }

    @Test void peekReadsDraftStateWithoutTriggeringGeneration() {
        var item = items.findByIdForUpdate(2L, 1L);
        item.setAssigneeType("AGENT"); item.setAssigneeRef(4L);
        var idle = service.card(1, 2, 5, true, true);
        assertNotNull(idle);
        assertEquals("IDLE", idle.state());
        assertEquals("PROGRESS", idle.kind());
        assertEquals(0L, idle.id());
        assertNull(idle.nextOwner());
        assertFalse(idle.autoExecutable());
        verify(drafts, never()).prepare(anyLong(), anyLong(), anyString(), any(), anyString());

        var readyDraft = new DecisionSuggestions.Draft(21, 1, 2, "v3-p-9-6-SUCCEEDED-6-SUCCEEDED-i", 1, UUID.randomUUID(),
                4L, "prompt", "进展：代码已就绪。\n卡点：待验收。\n决策：是否交 QA？",
                List.of(new DecisionSuggestions.Option("交 QA 验收", "请验收", "依据：CI 通过。\n取舍：直达验收。", null, null, null, "AGENT")),
                "READY", "AUTO_AGENT", true, 0, null);
        when(drafts.find(1, 2, "v3-p-9-6-SUCCEEDED-6-SUCCEEDED-i", false)).thenReturn(readyDraft);
        var ready = service.card(1, 2, 5, true, true);
        assertEquals("READY", ready.state());
        assertEquals(21L, ready.id());
        assertEquals("AUTO_AGENT", ready.nextOwner());
        assertTrue(ready.autoExecutable());
        assertEquals(0, ready.recommendedOptionIndex());
        assertNull(ready.autoBlockReason());

        // Read-only caller gets autoExecutable=false even on AUTO_AGENT draft
        when(access.activeAccessLevel(1, 7)).thenReturn(WorkspaceAccessLevel.READ_ONLY);
        var readOnlyCard = service.card(1, 2, 7, true, true);
        assertFalse(readOnlyCard.canAct());
        assertFalse(readOnlyCard.autoExecutable());
        assertNotNull(readOnlyCard.autoBlockReason());

        var autoProgress = service.card(1, 2, 5, (Boolean) null, true);
        assertEquals("PROGRESS", autoProgress.kind());
        assertEquals("READY", autoProgress.state());
        verify(drafts, never()).prepare(anyLong(), anyLong(), anyString(), any(), anyString());

        item.setAssigneeType("HUMAN"); item.setAssigneeRef(5L);
        when(drafts.find(1, 2, "v3-handoff-9-6", false)).thenReturn(d);
        var autoDecision = service.card(1, 2, 5, (Boolean) null, true);
        assertEquals("HANDOFF", autoDecision.kind());
        assertEquals("READY", autoDecision.state());
        assertNull(autoDecision.nextOwner());
        assertFalse(autoDecision.autoExecutable());
    }

    @Test void cardMapsCapacityAndFailureStatesAndHandlesMissingDraftAndSubjects() {
        var item = items.findByIdForUpdate(2L, 1L);
        item.setAssigneeType("AGENT"); item.setAssigneeRef(4L);
        when(drafts.find(1, 2, "v3-p-9-6-SUCCEEDED-6-SUCCEEDED-i", true)).thenReturn(d);
        when(drafts.find(1, 2, "v3-p-9-6-SUCCEEDED-6-SUCCEEDED-i", false)).thenReturn(d);
        for (String state : List.of("WAIT_CAPACITY", "NO_CAPACITY", "PROTOCOL", "START_FAILED", "AGENT_FAILED", "STORAGE_FAILED", "INVALID_REPLY", "GENERATING")) {
            var stateDraft = new DecisionSuggestions.Draft(7, 1, 2, "v3-p-9-6-SUCCEEDED-6-SUCCEEDED-i", 1, UUID.randomUUID(),
                    4L, "prompt", state.equals("PROTOCOL") ? null : "Working", List.of(), state);
            when(drafts.find(1, 2, "v3-p-9-6-SUCCEEDED-6-SUCCEEDED-i", true)).thenReturn(stateDraft);
            var card = service.card(1, 2, 5, true);
            if (state.equals("WAIT_CAPACITY")) {
                assertEquals("QUEUED", card.state());
            } else if (state.equals("GENERATING")) {
                assertEquals("GENERATING", card.state());
            } else {
                assertEquals("UNAVAILABLE", card.state());
            }
            assertNotNull(card.question());
        }
        when(drafts.find(1, 2, "v3-p-9-6-SUCCEEDED-6-SUCCEEDED-i", true)).thenReturn(null);
        when(drafts.find(1, 2, "v3-p-9-6-SUCCEEDED-6-SUCCEEDED-i", false)).thenReturn(null);
        var unavailable = service.card(1, 2, 5, true);
        assertEquals("UNAVAILABLE", unavailable.state());
        assertEquals(0L, unavailable.id());

        var finishedNode = new StatusNodeDO();
        finishedNode.setCategory("DONE");
        when(nodes.findById(3L)).thenReturn(finishedNode);
        assertNull(service.card(1, 2, 5, true));
        assertNull(service.card(1, 2, 5, (Boolean) null, true));
        when(nodes.findById(3L)).thenReturn(null);
        assertNull(service.card(1, 2, 5, true));

        when(nodes.findById(3L)).thenReturn(new StatusNodeDO() {{ setCategory("IN_PROGRESS"); }});
        when(items.findByIdForUpdate(2L, 1L)).thenReturn(null);
        assertThrows(BizException.class, () -> service.card(1, 2, 5, true));
    }

    @Test void peekCardsReturnsEmptyForBlankInputsAndBuildsMixedBatchCards() {
        assertTrue(service.peekCards(1, 5, null, java.util.Map.of(), java.util.Map.of(), java.util.Map.of()).isEmpty());
        assertTrue(service.peekCards(1, 5, List.of(), java.util.Map.of(), java.util.Map.of(), java.util.Map.of()).isEmpty());
        var nullId = new WorkitemDO();
        assertTrue(service.peekCards(1, 5, List.of(nullId), java.util.Map.of(), java.util.Map.of(), java.util.Map.of()).isEmpty());

        var node = new StatusNodeDO();
        node.setId(3L);
        node.setCategory("IN_PROGRESS");
        var progressItem = new WorkitemDO();
        progressItem.setId(2L); progressItem.setTenantId(1L); progressItem.setVersion(9); progressItem.setStatusNodeId(3L);
        progressItem.setAssigneeType("AGENT"); progressItem.setAssigneeRef(4L);
        var handoffItem = new WorkitemDO();
        handoffItem.setId(4L); handoffItem.setTenantId(1L); handoffItem.setVersion(9); handoffItem.setStatusNodeId(3L);
        handoffItem.setAssigneeType("HUMAN"); handoffItem.setAssigneeRef(5L);
        var pendingItem = new WorkitemDO();
        pendingItem.setId(6L); pendingItem.setTenantId(1L); pendingItem.setVersion(9); pendingItem.setStatusNodeId(3L);
        pendingItem.setAssigneeType("AGENT"); pendingItem.setAssigneeRef(4L);
        var idleItem = new WorkitemDO();
        idleItem.setId(7L); idleItem.setTenantId(1L); idleItem.setVersion(1); idleItem.setStatusNodeId(3L);
        idleItem.setAssigneeType("AGENT"); idleItem.setAssigneeRef(4L);
        var deletedItem = new WorkitemDO();
        deletedItem.setId(9L); deletedItem.setIsDeleted(1);
        var missingNodeItem = new WorkitemDO();
        missingNodeItem.setId(10L); missingNodeItem.setTenantId(1L); missingNodeItem.setStatusNodeId(999L);

        var source = new DispatchDO();
        source.setId(6L); source.setTenantId(1L); source.setWorkitemId(2L); source.setAgentId(4L);
        source.setStatus("SUCCEEDED");
        var running = new DispatchDO();
        running.setId(66L); running.setTenantId(1L); running.setWorkitemId(6L); running.setAgentId(4L);
        running.setStatus("RUNNING");
        var reqBody = new JSONObject()
                .fluentPut("message", "Provide input")
                .fluentPut("schema", new JSONObject().fluentPut("type", "object"))
                .fluentPut("context", new JSONObject().fluentPut("ctx", true));
        var pendingReq = new DispatchRequestService.Request(33L, 66L, "INPUT", "key", reqBody, "PENDING",
                null, null, null, false, null, null);

        var onlineAgent = new AgentDO();
        onlineAgent.setId(9L); onlineAgent.setTenantId(1L); onlineAgent.setName("QA");
        onlineAgent.setStatus("ONLINE"); onlineAgent.setOnlineVersionId(1L);
        var offlineAgent = new AgentDO();
        offlineAgent.setId(10L); offlineAgent.setTenantId(1L); offlineAgent.setName("Offline");
        offlineAgent.setStatus("OFFLINE");

        var progressDraft = new DecisionSuggestions.Draft(12, 1, 2, "v3-p-9-6-SUCCEEDED-6-SUCCEEDED-i-c88", 1, UUID.randomUUID(),
                4L, "prompt", "Ready?", List.of(
                        new DecisionSuggestions.Option("QA", "verify", "fast", null, 9L, null, "AGENT"),
                        new DecisionSuggestions.Option("Offline", "skip", "slow", null, 10L, null, "AGENT")),
                "READY", "AUTO_AGENT", true, 0, null);
        var protocolDraft = new DecisionSuggestions.Draft(13, 1, 4, "v3-handoff-9-6", 1, UUID.randomUUID(),
                4L, "prompt", null, List.of(), "PROTOCOL");
        var approvalDraft = new DecisionSuggestions.Draft(14, 2, 6, "v3-request-33", 1, UUID.randomUUID(),
                4L, "prompt", "Approve?", List.of(), "READY", "AUTO_AGENT", true, 0, null);

        when(access.activeAccessLevel(1, 5)).thenReturn(WorkspaceAccessLevel.READ_WRITE);
        when(access.activeReadOnlyDomains(1, 5)).thenReturn(Set.of());
        when(drafts.closedWorkitemIds(eq(1L), anyList())).thenReturn(Set.of(8L));
        when(drafts.latestCommentIds(eq(1L), anyList())).thenReturn(java.util.Map.of(2L, 88L));
        when(drafts.pendingRequestsByWorkitem(eq(1L), anyList())).thenReturn(java.util.Map.of(6L, List.of(pendingReq)));
        when(drafts.findByWorkitemIds(eq(1L), anyList())).thenReturn(java.util.Map.of(
                "2:v3-p-9-6-SUCCEEDED-6-SUCCEEDED-i-c88", progressDraft,
                "4:v3-handoff-9-6", protocolDraft,
                "6:v3-request-33", approvalDraft));
        when(requests.canReply(eq(1L), eq(pendingReq), eq(5L))).thenReturn(true);

        var nodesById = java.util.Map.of(3L, node);
        var dispatchesByWorkitem = java.util.Map.of(2L, List.of(source), 4L, List.of(source), 6L, List.of(running));
        var agentsById = java.util.Map.of(4L, onlineAgent, 9L, onlineAgent, 10L, offlineAgent);
        var closedItem = new WorkitemDO();
        closedItem.setId(8L); closedItem.setTenantId(1L); closedItem.setStatusNodeId(3L); closedItem.setVersion(9);

        var cards = service.peekCards(1, 5, List.of(progressItem, handoffItem, pendingItem, idleItem, closedItem, deletedItem, missingNodeItem),
                nodesById, dispatchesByWorkitem, agentsById);

        assertEquals(4, cards.size());
        var progressCard = cards.get(2L);
        assertEquals("READY", progressCard.state());
        assertTrue(progressCard.canAct());
        assertEquals("QA", progressCard.options().get(0).targetAgentName());
        assertNull(progressCard.options().get(1).targetAgentId());
        assertTrue(progressCard.autoExecutable());

        var handoffCard = cards.get(4L);
        assertEquals("UNAVAILABLE", handoffCard.state());
        assertTrue(handoffCard.question().length() > 0);

        var inputCard = cards.get(6L);
        assertEquals("INPUT", inputCard.kind());
        assertNotNull(inputCard.schema());
        assertNotNull(inputCard.approvalContext());

        var idleCard = cards.get(7L);
        assertEquals("IDLE", idleCard.state());
        assertEquals("PROGRESS", idleCard.kind());
        assertNull(idleCard.nextOwner());
        assertFalse(idleCard.autoExecutable());
    }

    @Test void actValidatesActionsAndCoversHumanOnlyOptionBranches() {
        var item = items.findByIdForUpdate(2L, 1L);
        item.setAssigneeType("AGENT"); item.setAssigneeRef(4L); item.setCurrentStepId(14L);
        var humanOpt = new DecisionSuggestions.Option("Human plan", "Record human plan", "Slow", null, null, null, "HUMAN");
        var agentOptInDraft = new DecisionSuggestions.Option("Agent step", "Run agent step", "Fast", null, 4L, null, "AGENT");
        var progressDraft = new DecisionSuggestions.Draft(7, 1, 2, "v3-p-9-6-SUCCEEDED-6-SUCCEEDED-i", 1, UUID.randomUUID(),
                4L, "prompt", "q", List.of(humanOpt, agentOptInDraft), "READY");
        when(drafts.find(1, 2, "v3-p-9-6-SUCCEEDED-6-SUCCEEDED-i", true)).thenReturn(progressDraft);

        assertThrows(BizException.class, () -> service.act(1, 2, 5,
                new QuickDecisionService.Command(7, 1, "clarify", null, "x".repeat(2001), null, null)));
        assertThrows(BizException.class, () -> service.act(1, 2, 5,
                new QuickDecisionService.Command(7, 1, "standard", null, null, null, null)));
        assertThrows(BizException.class, () -> service.act(1, 2, 5,
                new QuickDecisionService.Command(7, 1, "standard", 3, null, null, null)));
        assertThrows(BizException.class, () -> service.act(1, 2, 5,
                new QuickDecisionService.Command(7, 1, "bogus", null, null, null, null)));
        assertThrows(BizException.class, () -> service.act(1, 2, 5,
                new QuickDecisionService.Command(7, 1, "option", null, null, null, null)));
        assertThrows(BizException.class, () -> service.act(1, 2, 5,
                new QuickDecisionService.Command(7, 1, "option", 5, null, null, null)));
        assertThrows(BizException.class, () -> service.act(1, 2, 5,
                new QuickDecisionService.Command(7, 1, "custom", null, " ", null, null)));
        var comment = new CommentVO(); comment.setId(10L);
        when(workitems.addComment(eq(2L), eq("Record human plan"), eq(1L), eq(5L))).thenReturn(comment);
        service.act(1, 2, 5, new QuickDecisionService.Command(7, 1, "option", 0, null, null, null));
        verify(drafts).applied(eq(progressDraft), eq(5L), eq("option"), eq(0), eq("Record human plan"));
        verifyNoInteractions(delivery, guidance);

        var appliedDraft = new DecisionSuggestions.Draft(7, 1, 2, "v3-p-9-6-SUCCEEDED-6-SUCCEEDED-i", 1, UUID.randomUUID(),
                4L, "prompt", "q", List.of(humanOpt), "APPLIED");
        when(drafts.find(1, 2, "v3-p-9-6-SUCCEEDED-6-SUCCEEDED-i", true)).thenReturn(appliedDraft);
        assertThrows(BizException.class, () -> service.act(1, 2, 5,
                new QuickDecisionService.Command(7, 1, "clarify", null, null, null, null)));
        var queuedDraft = new DecisionSuggestions.Draft(7, 1, 2, "v3-p-9-6-SUCCEEDED-6-SUCCEEDED-i", 1, UUID.randomUUID(),
                4L, "prompt", "q", List.of(agentOptInDraft), "QUEUED");
        when(drafts.find(1, 2, "v3-p-9-6-SUCCEEDED-6-SUCCEEDED-i", true)).thenReturn(queuedDraft);
        assertThrows(BizException.class, () -> service.act(1, 2, 5,
                new QuickDecisionService.Command(7, 1, "option", 0, null, null, null)));
    }

    @Test void actHandlesInputSchemaAnswersApprovalRejectAndGuidanceBranches() {
        var item = items.findByIdForUpdate(2L, 1L);
        item.setAssigneeType("HUMAN"); item.setAssigneeRef(5L);
        var inputDispatch = new DispatchDO();
        inputDispatch.setId(6L); inputDispatch.setTenantId(1L); inputDispatch.setWorkitemId(2L); inputDispatch.setAgentId(4L);
        inputDispatch.setStatus("RUNNING"); inputDispatch.setSdlcStepId(14L);
        when(dispatches.listByWorkitem(1L, 2L)).thenReturn(List.of(inputDispatch));
        when(dispatches.listByWorkitemForUpdate(1L, 2L)).thenReturn(List.of(inputDispatch));
        var schema = new JSONObject().fluentPut("properties", new JSONObject().fluentPut("choice", new JSONObject().fluentPut("type", "string")));
        var body = new JSONObject().fluentPut("message", "Pick").fluentPut("schema", schema).fluentPut("context", new JSONObject());
        var inputReq = new DispatchRequestService.Request(33, 6, "INPUT", "key", body, "PENDING", null, null, null, false, null, null);
        when(requests.list(1, 2)).thenReturn(List.of(inputReq));
        when(requests.canReply(1, inputReq, 5)).thenReturn(true);
        var inputDraft = new DecisionSuggestions.Draft(7, 1, 2, "v3-request-33", 1, UUID.randomUUID(), 4L, "prompt", "q", List.of(), "READY");
        when(drafts.find(1, 2, "v3-request-33", true)).thenReturn(inputDraft);
        var comment = new CommentVO(); comment.setId(12L);
        when(workitems.addComment(eq(2L), anyString(), eq(1L), eq(5L))).thenReturn(comment);

        service.act(1, 2, 5, new QuickDecisionService.Command(7, 1, "custom", null, "hello", null, null));
        verify(requests).reply(eq(1L), eq(2L), eq(33L), eq(5L),
                argThat(r -> "accept".equals(r.action()) && "hello".equals(r.content().getString("choice"))));
        verify(workitems).addComment(eq(2L), eq("hello"), eq(1L), eq(5L));
        verify(drafts).applied(eq(inputDraft), eq(5L), eq("custom"), isNull(), anyString());

        var answer = new JSONObject().fluentPut("choice", "explicit");
        service.act(1, 2, 5, new QuickDecisionService.Command(7, 1, "custom", null, null, answer, null));
        verify(requests, times(2)).reply(eq(1L), eq(2L), eq(33L), eq(5L), any());

        var multiSchema = new JSONObject().fluentPut("properties",
                new JSONObject().fluentPut("a", new JSONObject()).fluentPut("b", new JSONObject()));
        var multiBody = new JSONObject().fluentPut("message", "m").fluentPut("schema", multiSchema).fluentPut("context", new JSONObject());
        var multiReq = new DispatchRequestService.Request(34, 6, "INPUT", "key", multiBody, "PENDING", null, null, null, false, null, null);
        when(requests.list(1, 2)).thenReturn(List.of(multiReq));
        when(requests.canReply(1, multiReq, 5)).thenReturn(true);
        var multiDraft = new DecisionSuggestions.Draft(7, 1, 2, "v3-request-34", 1, UUID.randomUUID(), 4L, "prompt", "q", List.of(), "READY");
        when(drafts.find(1, 2, "v3-request-34", true)).thenReturn(multiDraft);
        assertThrows(BizException.class, () -> service.act(1, 2, 5,
                new QuickDecisionService.Command(7, 1, "custom", null, "hello", null, null)));
        assertThrows(BizException.class, () -> service.act(1, 2, 5,
                new QuickDecisionService.Command(7, 1, "custom", null, null, null, null)));

        var appReq = new DispatchRequestService.Request(35, 6, "APPROVAL", "key", new JSONObject(), "PENDING", null, null, null, false, null, null);
        when(requests.list(1, 2)).thenReturn(List.of(appReq));
        when(requests.canReply(1, appReq, 5)).thenReturn(true);
        var approvalDraft = new DecisionSuggestions.Draft(7, 1, 2, "v3-request-35", 1, UUID.randomUUID(), 4L, "prompt", "q", List.of(), "READY");
        when(drafts.find(1, 2, "v3-request-35", true)).thenReturn(approvalDraft);
        assertThrows(BizException.class, () -> service.act(1, 2, 5,
                new QuickDecisionService.Command(7, 1, "custom", null, null, null, null)));
        assertThrows(BizException.class, () -> service.act(1, 2, 5,
                new QuickDecisionService.Command(7, 1, "reject", null, "x".repeat(4001), null, null)));
        service.act(1, 2, 5, new QuickDecisionService.Command(7, 1, "reject", null, "needs work", null, null));
        verify(requests).reply(eq(1L), eq(2L), eq(35L), eq(5L),
                argThat(r -> "reject".equals(r.action()) && "needs work".equals(r.content().getString("note"))));
    }

    @Test void actRoutesGuidanceForQueuedAndPausedWorkerSwitches() {
        var item = items.findByIdForUpdate(2L, 1L);
        item.setAssigneeType("AGENT"); item.setAssigneeRef(4L); item.setCurrentStepId(14L);
        var pending = new DispatchDO();
        pending.setId(3L); pending.setTenantId(1L); pending.setWorkitemId(2L); pending.setAgentId(4L); pending.setStatus("PENDING");
        var source = new DispatchDO();
        source.setId(6L); source.setTenantId(1L); source.setWorkitemId(2L); source.setAgentId(4L);
        source.setStatus("SUCCEEDED"); source.setSdlcStepId(14L);
        when(dispatches.listByWorkitem(1L, 2L)).thenReturn(List.of(pending, source));
        when(dispatches.listByWorkitemForUpdate(1L, 2L)).thenReturn(List.of(pending, source));
        var opt = new DecisionSuggestions.Option("Continue", "Resume work", "Fast", null, 4L, null, "AGENT");
        var queuedDraft = new DecisionSuggestions.Draft(7, 1, 2, "v3-p-9-6-SUCCEEDED-6-SUCCEEDED-q", 1, UUID.randomUUID(),
                4L, "prompt", "q", List.of(opt), "READY");
        when(drafts.find(1, 2, "v3-p-9-6-SUCCEEDED-6-SUCCEEDED-q", true)).thenReturn(queuedDraft);
        var comment = new CommentVO(); comment.setId(20L);
        when(workitems.addComment(eq(2L), eq("Resume work"), eq(1L), eq(5L))).thenReturn(comment);
        var sent = new GuidanceDO(); sent.setDispatchId(11L);
        when(guidance.create(1L, 2L, 20L, 4L, 5L)).thenReturn(sent);
        service.act(1, 2, 5, new QuickDecisionService.Command(7, 1, "option", 0, null, null, null));
        verify(guidance).create(1L, 2L, 20L, 4L, 5L);
        verify(drafts).applied(eq(queuedDraft), eq(5L), eq("option"), eq(0), eq("Resume work"));

        var paused = new DispatchDO();
        paused.setId(6L); paused.setTenantId(1L); paused.setWorkitemId(2L); paused.setAgentId(4L);
        paused.setStatus("PAUSED"); paused.setSdlcStepId(14L);
        when(dispatches.listByWorkitem(1L, 2L)).thenReturn(List.of(paused));
        when(dispatches.listByWorkitemForUpdate(1L, 2L)).thenReturn(List.of(paused));
        var pausedDraft = new DecisionSuggestions.Draft(7, 1, 2, "v3-p-9-6-PAUSED-6-PAUSED-i", 1, UUID.randomUUID(),
                4L, "prompt", "q", List.of(opt), "READY");
        when(drafts.find(1, 2, "v3-p-9-6-PAUSED-6-PAUSED-i", true)).thenReturn(pausedDraft);
        when(guidance.create(1L, 2L, 20L, 9L, 5L)).thenReturn(sent);
        service.act(1, 2, 5, new QuickDecisionService.Command(7, 1, "option", 0, null, null, 9L));
        verify(guidance).create(1L, 2L, 20L, 9L, 5L);

        var noDispatch = new GuidanceDO();
        when(guidance.create(1L, 2L, 20L, 9L, 5L)).thenReturn(noDispatch);
        assertThrows(BizException.class, () -> service.act(1, 2, 5,
                new QuickDecisionService.Command(7, 1, "option", 0, null, null, 9L)));

        var bareSource = new DispatchDO();
        bareSource.setId(6L); bareSource.setTenantId(1L); bareSource.setWorkitemId(2L); bareSource.setStatus("SUCCEEDED"); bareSource.setSdlcStepId(14L);
        when(dispatches.listByWorkitem(1L, 2L)).thenReturn(List.of(bareSource));
        when(dispatches.listByWorkitemForUpdate(1L, 2L)).thenReturn(List.of(bareSource));
        item.setAssigneeType("HUMAN"); item.setAssigneeRef(5L);
        var handoffDraft = new DecisionSuggestions.Draft(7, 1, 2, "v3-handoff-9-6", 1, UUID.randomUUID(), 4L, "prompt", "q", List.of(opt), "READY");
        when(drafts.find(1, 2, "v3-handoff-9-6", true)).thenReturn(handoffDraft);
        assertThrows(BizException.class, () -> service.act(1, 2, 5,
                new QuickDecisionService.Command(7, 1, "option", 0, "do it", null, null)));
    }

    @Test void actResumeUsesFlowsAndPausedContinueBranches() {
        var item = items.findByIdForUpdate(2L, 1L);
        item.setAssigneeType("AGENT"); item.setAssigneeRef(4L); item.setCurrentStepId(null);
        var source = new DispatchDO();
        source.setId(6L); source.setTenantId(1L); source.setWorkitemId(2L); source.setAgentId(4L);
        source.setStatus("SUCCEEDED"); source.setSdlcStepId(null);
        when(dispatches.listByWorkitem(1L, 2L)).thenReturn(List.of(source));
        when(dispatches.listByWorkitemForUpdate(1L, 2L)).thenReturn(List.of(source));
        var opt = new DecisionSuggestions.Option("Run", "Run work", "Fast", null, null, null, "AGENT");
        var draft = new DecisionSuggestions.Draft(7, 1, 2, "v3-p-9-6-SUCCEEDED-6-SUCCEEDED-i", 1, UUID.randomUUID(),
                4L, "prompt", "q", List.of(opt), "READY");
        when(drafts.find(1, 2, "v3-p-9-6-SUCCEEDED-6-SUCCEEDED-i", true)).thenReturn(draft);
        var agent = new AgentDO(); agent.setId(4L); agent.setTenantId(1L); agent.setOnlineVersionId(8L);
        when(agents.findById(4L)).thenReturn(agent);
        var flowStep = new SdlcStepDO(); flowStep.setId(31L); flowStep.setTenantId(1L); flowStep.setSdlcId(30L);
        var flowsMock = mock(AgentSdlcResolver.class);
        when(flowsMock.resolveSdlcId(1L, 4L)).thenReturn(30L);
        when(flowsMock.firstStep(1L, 30L)).thenReturn(flowStep);
        var routed = new QuickDecisionService(drafts, items, workitems, comments, mock(WorkitemEventDao.class),
                nodes, dispatches, delivery, requests, recovery, mock(ExecutionAvailabilityService.class),
                agents, steps, flowsMock, access, guidance, executionApprovalGuard);
        when(items.updateSdlcAndStep(2L, 1L, 30L, 31L, 9, 5L)).thenReturn(1);
        when(items.updateAssignee(2L, 1L, "AGENT", 4L, 9, 5L)).thenReturn(1);
        var next = new DispatchDO(); next.setId(88L);
        when(delivery.enqueueWorkerContinuation(1, 2, 31, 4, 6, 5, "decision:7")).thenReturn(next);
        var comment = new CommentVO(); comment.setId(21L);
        when(workitems.addComment(eq(2L), eq("Run work"), eq(1L), eq(5L))).thenReturn(comment);

        routed.act(1, 2, 5, new QuickDecisionService.Command(7, 1, "option", 0, null, null, null));
        verify(delivery).runPendingAfterCommit(88L);

        when(recovery.fenced(source)).thenReturn(true);
        assertThrows(BizException.class, () -> routed.act(1, 2, 5, new QuickDecisionService.Command(7, 1, "option", 0, null, null, null)));
        when(recovery.fenced(source)).thenReturn(false);
        when(items.updateAssignee(2L, 1L, "AGENT", 4L, 9, 5L)).thenReturn(0);
        assertThrows(BizException.class, () -> routed.act(1, 2, 5, new QuickDecisionService.Command(7, 1, "option", 0, null, null, null)));
        when(items.updateAssignee(2L, 1L, "AGENT", 4L, 9, 5L)).thenReturn(1);
        var otherRunning = new DispatchDO();
        otherRunning.setId(77L); otherRunning.setTenantId(1L); otherRunning.setWorkitemId(2L); otherRunning.setStatus("RUNNING");
        when(dispatches.listByWorkitem(1L, 2L)).thenReturn(List.of(source, otherRunning));
        when(dispatches.listByWorkitemForUpdate(1L, 2L)).thenReturn(List.of(source, otherRunning));
        assertThrows(BizException.class, () -> routed.act(1, 2, 5, new QuickDecisionService.Command(7, 1, "option", 0, null, null, null)));
        when(dispatches.listByWorkitem(1L, 2L)).thenReturn(List.of(source));
        when(dispatches.listByWorkitemForUpdate(1L, 2L)).thenReturn(List.of(source));

        var pausedSource = new DispatchDO();
        pausedSource.setId(6L); pausedSource.setTenantId(1L); pausedSource.setWorkitemId(2L); pausedSource.setAgentId(4L);
        pausedSource.setStatus("PAUSED"); pausedSource.setSdlcStepId(14L);
        when(dispatches.listByWorkitem(1L, 2L)).thenReturn(List.of(pausedSource));
        when(dispatches.listByWorkitemForUpdate(1L, 2L)).thenReturn(List.of(pausedSource));
        var pausedDraft = new DecisionSuggestions.Draft(7, 1, 2, "v3-p-9-6-PAUSED-6-PAUSED-i", 1, UUID.randomUUID(),
                4L, "prompt", "q", List.of(opt), "READY");
        when(drafts.find(1, 2, "v3-p-9-6-PAUSED-6-PAUSED-i", true)).thenReturn(pausedDraft);
        var step14 = new SdlcStepDO(); step14.setId(14L); step14.setTenantId(1L); step14.setSdlcId(10L);
        when(steps.findById(14L)).thenReturn(step14);
        item.setCurrentStepId(14L);
        when(items.updateSdlcAndStep(2L, 1L, 10L, 14L, 9, 5L)).thenReturn(1);
        when(items.updateAssignee(2L, 1L, "AGENT", 4L, 9, 5L)).thenReturn(1);
        routed.act(1, 2, 5, new QuickDecisionService.Command(7, 1, "option", 0, null, null, null));
        verify(delivery).continueDispatch(1L, 2L, 6L, 5L);
    }

    @Test void cardFiltersPendingRequestsAndCoversRequestSchemaBranches() {
        var item = items.findByIdForUpdate(2L, 1L);
        item.setAssigneeType("HUMAN"); item.setAssigneeRef(5L);
        var running = new DispatchDO();
        running.setId(6L); running.setTenantId(1L); running.setWorkitemId(2L); running.setAgentId(4L);
        running.setStatus("RUNNING"); running.setSdlcStepId(14L);
        when(dispatches.listByWorkitem(1L, 2L)).thenReturn(List.of(running));
        when(dispatches.listByWorkitemForUpdate(1L, 2L)).thenReturn(List.of(running));
        var schema = new JSONObject().fluentPut("properties", new JSONObject().fluentPut("choice", new JSONObject().fluentPut("type", "string")));
        var body = new JSONObject().fluentPut("message", "Pick").fluentPut("schema", schema).fluentPut("context", new JSONObject().fluentPut("k", 1));
        var resolved = new DispatchRequestService.Request(31, 6, "INPUT", "k", body, "RESOLVED", null, null, null, false, null, null);
        var expired = new DispatchRequestService.Request(32, 6, "INPUT", "k", body, "PENDING", null, null,
                new java.sql.Timestamp(System.currentTimeMillis() - 60_000L), false, null, null);
        var wrongDispatch = new DispatchRequestService.Request(33, 99, "INPUT", "k", body, "PENDING", null, null, null, false, null, null);
        var valid = new DispatchRequestService.Request(34, 6, "INPUT", "k", body, "PENDING", null, null, null, false, null, null);
        when(requests.list(1, 2)).thenReturn(List.of(resolved, expired, wrongDispatch, valid));
        var draft = new DecisionSuggestions.Draft(7, 1, 2, "v3-request-34", 1, UUID.randomUUID(), 4L, "prompt", "q", List.of(), "READY");
        when(drafts.find(1, 2, "v3-request-34", true)).thenReturn(draft);
        when(drafts.find(1, 2, "v3-request-34", false)).thenReturn(draft);
        when(requests.canReply(1, valid, 5)).thenReturn(false);
        var deniedCard = service.card(1, 2, 5, (Boolean) null, true);
        assertEquals("INPUT", deniedCard.kind());
        assertFalse(deniedCard.canAct());
        assertNotNull(deniedCard.schema());
        assertNotNull(deniedCard.approvalContext());
        when(requests.canReply(1, valid, 5)).thenReturn(true);
        var allowedCard = service.card(1, 2, 5, (Boolean) null, true);
        assertTrue(allowedCard.canAct());

        var noBodyReq = new DispatchRequestService.Request(35, 6, "INPUT", "k", new JSONObject(), "PENDING", null, null, null, false, null, null);
        when(requests.list(1, 2)).thenReturn(List.of(noBodyReq));
        when(requests.canReply(1, noBodyReq, 5)).thenReturn(true);
        var noBodyDraft = new DecisionSuggestions.Draft(7, 1, 2, "v3-request-35", 1, UUID.randomUUID(), 4L, "prompt", "q", List.of(), "READY");
        when(drafts.find(1, 2, "v3-request-35", false)).thenReturn(noBodyDraft);
        var noBodyCard = service.card(1, 2, 5, (Boolean) null, true);
        assertNull(noBodyCard.schema());
        assertNull(noBodyCard.approvalContext());

        item.setIsDeleted(1);
        assertThrows(BizException.class, () -> service.card(1, 2, 5, true));
    }

    @Test void progressCardWithNonAgentAssigneeFallsBackToNullReceiver() {
        var item = items.findByIdForUpdate(2L, 1L);
        item.setAssigneeType("HUMAN"); item.setAssigneeRef(5L);
        when(dispatches.listByWorkitem(1L, 2L)).thenReturn(List.of());
        when(dispatches.listByWorkitemForUpdate(1L, 2L)).thenReturn(List.of());
        var readyDraft = new DecisionSuggestions.Draft(7, 1, 2, "v3-p-9-new-none-i", 1, UUID.randomUUID(),
                4L, "prompt", "q", List.of(new DecisionSuggestions.Option("Go", "run", "fast", null, null, null, "AGENT")),
                "READY", "AUTO_AGENT", true, 0, null);
        when(drafts.find(1, 2, "v3-p-9-new-none-i", false)).thenReturn(readyDraft);
        var card = service.card(1, 2, 5, true, true);
        assertEquals("PROGRESS", card.kind());
        assertNull(card.receiver());
        assertEquals(7L, card.id());
    }

    @Test void peekCardsCoversStatesReasonsAndAuthorizationRestrictions() {
        var node = new StatusNodeDO();
        node.setId(3L); node.setCategory("IN_PROGRESS");
        var progressItem = new WorkitemDO();
        progressItem.setId(2L); progressItem.setTenantId(1L); progressItem.setVersion(9); progressItem.setStatusNodeId(3L);
        progressItem.setAssigneeType("AGENT"); progressItem.setAssigneeRef(4L);
        var handoffItem = new WorkitemDO();
        handoffItem.setId(4L); handoffItem.setTenantId(1L); handoffItem.setVersion(9); handoffItem.setStatusNodeId(3L);
        handoffItem.setAssigneeType("HUMAN"); handoffItem.setAssigneeRef(5L);
        var externalItem = new WorkitemDO();
        externalItem.setId(7L); externalItem.setTenantId(1L); externalItem.setVersion(9); externalItem.setStatusNodeId(3L);
        externalItem.setAssigneeType("EXTERNAL"); externalItem.setAssigneeRef(0L); externalItem.setCreatorId(5L);
        var pendingItem = new WorkitemDO();
        pendingItem.setId(6L); pendingItem.setTenantId(1L); pendingItem.setVersion(9); pendingItem.setStatusNodeId(3L);
        pendingItem.setAssigneeType("AGENT"); pendingItem.setAssigneeRef(4L);
        var source = new DispatchDO();
        source.setId(6L); source.setTenantId(1L); source.setWorkitemId(2L); source.setAgentId(4L); source.setStatus("SUCCEEDED");
        var running = new DispatchDO();
        running.setId(66L); running.setTenantId(1L); running.setWorkitemId(6L); running.setAgentId(4L); running.setStatus("RUNNING");
        var reqBody = new JSONObject().fluentPut("message", "m")
                .fluentPut("schema", new JSONObject().fluentPut("type", "object"))
                .fluentPut("context", new JSONObject().fluentPut("ctx", 1));
        var req = new DispatchRequestService.Request(33, 66, "INPUT", "k", reqBody, "PENDING", null, null, null, false, null, null);

        var waitDraft = new DecisionSuggestions.Draft(12, 1, 2, "v3-p-9-6-SUCCEEDED-6-SUCCEEDED-i", 1, UUID.randomUUID(),
                4L, "prompt", null, List.of(), "WAIT_CAPACITY");
        var protocolDraft = new DecisionSuggestions.Draft(13, 1, 4, "v3-handoff-9-6", 1, UUID.randomUUID(),
                4L, "prompt", "Body", List.of(), "PROTOCOL");
        var externalDraft = new DecisionSuggestions.Draft(15, 2, 7, "v3-handoff-9-6", 1, UUID.randomUUID(),
                4L, "prompt", "Ext", List.of(
                        new DecisionSuggestions.Option("Go", "run", "fast", null, 9L, null, "AGENT"),
                        new DecisionSuggestions.Option("Human", "do", "slow", null, null, null, "HUMAN")),
                "READY", "AUTO_AGENT", true, 0, null);
        var inputDraft = new DecisionSuggestions.Draft(14, 2, 6, "v3-request-33", 1, UUID.randomUUID(),
                4L, "prompt", "Pick", List.of(new DecisionSuggestions.Option("Go", "run", "fast", null, 9L, null, "AGENT")),
                "READY", "AUTO_AGENT", true, 0, null);
        var agent9 = new AgentDO(); agent9.setId(9L); agent9.setTenantId(1L); agent9.setName("QA"); agent9.setStatus("ONLINE"); agent9.setOnlineVersionId(1L);

        when(access.activeAccessLevel(1, 5)).thenReturn(WorkspaceAccessLevel.READ_WRITE);
        when(access.activeReadOnlyDomains(1, 5)).thenReturn(Set.of());
        when(drafts.closedWorkitemIds(eq(1L), anyList())).thenReturn(Set.of());
        when(drafts.latestCommentIds(eq(1L), anyList())).thenReturn(java.util.Map.of());
        when(drafts.pendingRequestsByWorkitem(eq(1L), anyList())).thenReturn(java.util.Map.of(6L, List.of(req)));
        when(drafts.findByWorkitemIds(eq(1L), anyList())).thenReturn(java.util.Map.of(
                "2:v3-p-9-6-SUCCEEDED-6-SUCCEEDED-i", waitDraft,
                "4:v3-handoff-9-6", protocolDraft,
                "6:v3-request-33", inputDraft,
                "7:v3-handoff-9-6", externalDraft));
        when(requests.canReply(eq(1L), eq(req), eq(5L))).thenReturn(false);

        var nodesById = java.util.Map.of(3L, node);
        var dispatchesByWorkitem = java.util.Map.of(2L, List.of(source), 4L, List.of(source), 6L, List.of(running), 7L, List.of(source));
        var agentsById = java.util.Map.of(4L, agent9, 9L, agent9);
        var cards = service.peekCards(1, 5, List.of(progressItem, handoffItem, pendingItem, externalItem),
                nodesById, dispatchesByWorkitem, agentsById);

        assertEquals("QUEUED", cards.get(2L).state());
        assertNotNull(cards.get(2L).question());
        assertEquals("UNAVAILABLE", cards.get(4L).state());
        assertTrue(cards.get(4L).question().contains("Body"));
        assertFalse(cards.get(6L).canAct());
        assertFalse(cards.get(6L).autoExecutable());
        assertEquals("当前账号无权执行该工单决策。", cards.get(6L).autoBlockReason());
        assertTrue(cards.get(7L).canAct());
        assertTrue(cards.get(7L).autoExecutable());

        // Workitem-only read-only restriction blocks domain writes; HUMAN assignee mismatch blocks handoff.
        when(access.activeAccessLevel(1, 6)).thenReturn(WorkspaceAccessLevel.READ_WRITE);
        when(access.activeReadOnlyDomains(1, 6)).thenReturn(Set.of(WorkspaceDomain.WORKITEM));
        when(requests.canReply(eq(1L), eq(req), eq(6L))).thenReturn(false);
        var restrictedCards = service.peekCards(1, 6, List.of(progressItem, handoffItem, externalItem),
                nodesById, dispatchesByWorkitem, agentsById);
        assertFalse(restrictedCards.get(2L).canAct());
        assertFalse(restrictedCards.get(4L).canAct());
        assertFalse(restrictedCards.get(7L).canAct());

        when(access.activeAccessLevel(1, 7)).thenReturn(WorkspaceAccessLevel.READ_ONLY);
        when(access.activeReadOnlyDomains(1, 7)).thenReturn(Set.of());
        var readOnlyCards = service.peekCards(1, 7, List.of(progressItem, handoffItem),
                nodesById, dispatchesByWorkitem, agentsById);
        assertFalse(readOnlyCards.get(2L).canAct());
        assertFalse(readOnlyCards.get(4L).canAct());
    }

    @Test void actCoversResumeFailureAndConflictBranches() {
        var item = items.findByIdForUpdate(2L, 1L);
        item.setAssigneeType("AGENT"); item.setAssigneeRef(4L); item.setCurrentStepId(null);
        var source = new DispatchDO();
        source.setId(6L); source.setTenantId(1L); source.setWorkitemId(2L); source.setAgentId(4L); source.setStatus("SUCCEEDED");
        when(dispatches.listByWorkitem(1L, 2L)).thenReturn(List.of(source));
        when(dispatches.listByWorkitemForUpdate(1L, 2L)).thenReturn(List.of(source));
        var opt = new DecisionSuggestions.Option("Run", "Run work", "Fast", null, null, null, "AGENT");
        var draft = new DecisionSuggestions.Draft(7, 1, 2, "v3-p-9-6-SUCCEEDED-6-SUCCEEDED-i", 1, UUID.randomUUID(),
                4L, "prompt", "q", List.of(opt), "READY");
        when(drafts.find(1, 2, "v3-p-9-6-SUCCEEDED-6-SUCCEEDED-i", true)).thenReturn(draft);
        var comment = new CommentVO(); comment.setId(21L);
        when(workitems.addComment(eq(2L), eq("Run work"), eq(1L), eq(5L))).thenReturn(comment);

        // Missing/foreign/deleted agent in resume
        when(agents.findById(4L)).thenReturn(null);
        assertThrows(BizException.class, () -> service.act(1, 2, 5, new QuickDecisionService.Command(7, 1, "option", 0, null, null, null)));
        var foreign = new AgentDO(); foreign.setId(4L); foreign.setTenantId(2L); foreign.setOnlineVersionId(8L);
        when(agents.findById(4L)).thenReturn(foreign);
        assertThrows(BizException.class, () -> service.act(1, 2, 5, new QuickDecisionService.Command(7, 1, "option", 0, null, null, null)));
        var deleted = new AgentDO(); deleted.setId(4L); deleted.setTenantId(1L); deleted.setOnlineVersionId(8L); deleted.setIsDeleted(1);
        when(agents.findById(4L)).thenReturn(deleted);
        assertThrows(BizException.class, () -> service.act(1, 2, 5, new QuickDecisionService.Command(7, 1, "option", 0, null, null, null)));
        var noVersion = new AgentDO(); noVersion.setId(4L); noVersion.setTenantId(1L);
        when(agents.findById(4L)).thenReturn(noVersion);
        assertThrows(BizException.class, () -> service.act(1, 2, 5, new QuickDecisionService.Command(7, 1, "option", 0, null, null, null)));

        var agent = new AgentDO(); agent.setId(4L); agent.setTenantId(1L); agent.setOnlineVersionId(8L);
        when(agents.findById(4L)).thenReturn(agent);
        // Step resolution fails when no flow can be resolved.
        var flowsMock = mock(AgentSdlcResolver.class);
        when(flowsMock.resolveSdlcId(1L, 4L)).thenReturn(null);
        assertThrows(BizException.class, () -> service.act(1, 2, 5, new QuickDecisionService.Command(7, 1, "option", 0, null, null, null)));

        var flowStep = new SdlcStepDO(); flowStep.setId(31L); flowStep.setTenantId(1L); flowStep.setSdlcId(30L);
        when(flowsMock.resolveSdlcId(1L, 4L)).thenReturn(30L);
        when(flowsMock.firstStep(1L, 30L)).thenReturn(flowStep);
        var routed = new QuickDecisionService(drafts, items, workitems, comments, mock(WorkitemEventDao.class),
                nodes, dispatches, delivery, requests, recovery, mock(ExecutionAvailabilityService.class),
                agents, steps, flowsMock, access, guidance, executionApprovalGuard);
        routed.act(1, 2, 5, new QuickDecisionService.Command(7, 1, "clarify", null, "why?", null, null));
        verify(drafts).revise(eq(draft), contains("why?"));

        var flowsNoApply = mock(AgentSdlcResolver.class);
        when(flowsNoApply.resolveSdlcId(1L, 4L)).thenReturn(30L);
        when(flowsNoApply.firstStep(1L, 30L)).thenReturn(flowStep);
        var failing = new QuickDecisionService(drafts, items, workitems, comments, mock(WorkitemEventDao.class),
                nodes, dispatches, delivery, requests, recovery, mock(ExecutionAvailabilityService.class),
                agents, steps, flowsNoApply, access, guidance, executionApprovalGuard);
        when(items.updateSdlcAndStep(2L, 1L, 30L, 31L, 9, 5L)).thenReturn(0);
        assertThrows(BizException.class, () -> failing.act(1, 2, 5, new QuickDecisionService.Command(7, 1, "option", 0, null, null, null)));
    }

    @Test void cardCoversRepairProgressBlankReasonAndReadOnlyAutoExecutable() {
        var item = items.findByIdForUpdate(2L, 1L);
        item.setAssigneeType("AGENT"); item.setAssigneeRef(4L);
        var source = new DispatchDO();
        source.setId(6L); source.setTenantId(1L); source.setWorkitemId(2L); source.setAgentId(4L);
        source.setStatus("FAILED"); source.setSdlcStepId(14L);
        when(dispatches.listByWorkitem(1L, 2L)).thenReturn(List.of(source));
        when(dispatches.listByWorkitemForUpdate(1L, 2L)).thenReturn(List.of(source));
        var readyDraft = new DecisionSuggestions.Draft(7, 1, 2, "v3-p-9-6-FAILED-6-FAILED-i", 1, UUID.randomUUID(),
                4L, "prompt", "Q", List.of(), "QUEUED");
        when(drafts.find(1, 2, "v3-p-9-6-FAILED-6-FAILED-i", false)).thenReturn(readyDraft);
        var repairCard = service.card(1, 2, 5, true, true);
        assertEquals(3, repairCard.options().size());
        assertTrue(repairCard.options().get(0).label().contains("修复"));

        var blankDraft = new DecisionSuggestions.Draft(7, 1, 2, "v3-p-9-6-FAILED-6-FAILED-i", 1, UUID.randomUUID(),
                4L, "prompt", "   ", List.of(), "WAIT_CAPACITY");
        when(drafts.find(1, 2, "v3-p-9-6-FAILED-6-FAILED-i", false)).thenReturn(blankDraft);
        var capacityCard = service.card(1, 2, 5, true, true);
        assertEquals("QUEUED", capacityCard.state());
        assertNotNull(capacityCard.question());
        assertFalse(capacityCard.question().isBlank());

        when(access.activeAccessLevel(1, 9)).thenReturn(WorkspaceAccessLevel.READ_ONLY);
        var autoDraft = new DecisionSuggestions.Draft(7, 1, 2, "v3-p-9-6-FAILED-6-FAILED-i", 1, UUID.randomUUID(),
                4L, "prompt", "Q", List.of(new DecisionSuggestions.Option("Go", "run", "fast", null, 4L, null, "AGENT")),
                "READY", "AUTO_AGENT", true, 0, null);
        when(drafts.find(1, 2, "v3-p-9-6-FAILED-6-FAILED-i", false)).thenReturn(autoDraft);
        var readOnlyCard = service.card(1, 2, 9, true, true);
        assertFalse(readOnlyCard.canAct());
        assertFalse(readOnlyCard.autoExecutable());
        assertEquals("当前账号无权执行该工单决策。", readOnlyCard.autoBlockReason());
    }

    @Test void peekCardsCoversAdminExternalCreatorAndPendingReplyBranches() {
        var node = new StatusNodeDO();
        node.setId(3L); node.setCategory("IN_PROGRESS");
        var humanItem = new WorkitemDO();
        humanItem.setId(4L); humanItem.setTenantId(1L); humanItem.setVersion(9); humanItem.setStatusNodeId(3L);
        humanItem.setAssigneeType("HUMAN"); humanItem.setAssigneeRef(5L);
        var externalItem = new WorkitemDO();
        externalItem.setId(7L); externalItem.setTenantId(1L); externalItem.setVersion(9); externalItem.setStatusNodeId(3L);
        externalItem.setAssigneeType("EXTERNAL"); externalItem.setAssigneeRef(0L); externalItem.setCreatorId(8L); externalItem.setAssignOperatorId(9L);
        var pendingItem = new WorkitemDO();
        pendingItem.setId(6L); pendingItem.setTenantId(1L); pendingItem.setVersion(9); pendingItem.setStatusNodeId(3L);
        pendingItem.setAssigneeType("AGENT"); pendingItem.setAssigneeRef(4L);
        var source = new DispatchDO();
        source.setId(6L); source.setTenantId(1L); source.setWorkitemId(4L); source.setAgentId(4L); source.setStatus("SUCCEEDED");
        var running = new DispatchDO();
        running.setId(66L); running.setTenantId(1L); running.setWorkitemId(6L); running.setAgentId(4L); running.setStatus("RUNNING");
        var req = new DispatchRequestService.Request(33, 66, "INPUT", "k", new JSONObject().fluentPut("message", "m"), "PENDING", null, null, null, false, null, null);
        var handoffDraft = new DecisionSuggestions.Draft(13, 1, 4, "v3-handoff-9-6", 1, UUID.randomUUID(), 4L, "prompt", "Q",
                List.of(new DecisionSuggestions.Option("Go", "run", "fast", null, 10L, null, "AGENT")), "READY", "AUTO_AGENT", true, 0, null);
        var externalDraft = new DecisionSuggestions.Draft(15, 2, 7, "v3-handoff-9-6", 1, UUID.randomUUID(), 4L, "prompt", "Ext",
                List.of(new DecisionSuggestions.Option("Go", "run", "fast", null, 9L, null, "AGENT")), "READY", "AUTO_AGENT", true, 0, null);
        var inputDraft = new DecisionSuggestions.Draft(14, 2, 6, "v3-request-33", 1, UUID.randomUUID(), 4L, "prompt", "Pick",
                List.of(new DecisionSuggestions.Option("Go", "run", "fast", null, 9L, null, "AGENT")), "READY", "AUTO_AGENT", true, 0, null);
        when(drafts.closedWorkitemIds(eq(1L), anyList())).thenReturn(Set.of());
        when(drafts.latestCommentIds(eq(1L), anyList())).thenReturn(java.util.Map.of());
        when(drafts.pendingRequestsByWorkitem(eq(1L), anyList())).thenReturn(java.util.Map.of(6L, List.of(req)));
        when(drafts.findByWorkitemIds(eq(1L), anyList())).thenReturn(java.util.Map.of(
                "4:v3-handoff-9-6", handoffDraft,
                "6:v3-request-33", inputDraft,
                "7:v3-handoff-9-6", externalDraft));
        var nodesById = java.util.Map.of(3L, node);
        var dispatchesByWorkitem = java.util.Map.of(4L, List.of(source), 6L, List.of(running), 7L, List.of(source));
        var agentsById = java.util.Map.<Long, AgentDO>of();

        when(access.activeAccessLevel(1, 5)).thenReturn(WorkspaceAccessLevel.ADMIN);
        when(access.activeReadOnlyDomains(1, 5)).thenReturn(Set.of());
        when(requests.canReply(eq(1L), eq(req), eq(5L))).thenReturn(true);
        var adminCards = service.peekCards(1, 5, List.of(humanItem, pendingItem, externalItem), nodesById, dispatchesByWorkitem, agentsById);
        assertTrue(adminCards.get(4L).canAct());
        assertTrue(adminCards.get(6L).canAct());
        assertTrue(adminCards.get(7L).canAct());
        assertNull(adminCards.get(4L).options().get(0).targetAgentId());

        when(access.activeAccessLevel(1, 9)).thenReturn(WorkspaceAccessLevel.READ_WRITE);
        when(access.activeReadOnlyDomains(1, 9)).thenReturn(Set.of());
        when(requests.canReply(eq(1L), eq(req), eq(9L))).thenReturn(false);
        var operatorCards = service.peekCards(1, 9, List.of(humanItem, externalItem, pendingItem), nodesById, dispatchesByWorkitem, agentsById);
        assertFalse(operatorCards.get(4L).canAct());
        assertTrue(operatorCards.get(7L).canAct());
        assertFalse(operatorCards.get(6L).canAct());

        when(access.activeAccessLevel(1, 8)).thenReturn(WorkspaceAccessLevel.READ_WRITE);
        when(access.activeReadOnlyDomains(1, 8)).thenReturn(Set.of());
        var creatorCards = service.peekCards(1, 8, List.of(externalItem), nodesById, dispatchesByWorkitem, agentsById);
        assertTrue(creatorCards.get(7L).canAct());
    }

    @Test void backgroundPrepareRetriesTransientDeadlockUntilDraftPrepared() {
        when(drafts.find(1, 2, "v3-handoff-9-6", true)).thenReturn(null);
        var prepared = new DecisionSuggestions.Draft(31, 1, 2, "v3-handoff-9-6", 1, UUID.randomUUID(),
                null, "prompt", null, List.of(), "QUEUED");
        var deadlock = new org.springframework.dao.DeadlockLoserDataAccessException("deadlock", new java.sql.SQLException("deadlock"));
        when(drafts.prepare(eq(1L), eq(2L), eq("v3-handoff-9-6"), isNull(), anyString()))
                .thenThrow(deadlock).thenReturn(prepared);

        assertDoesNotThrow(() -> service.onComment(new com.aliyun.autowonder.integration.event.WorkitemCommentCreatedEvent(
                1L, 2L, 99L, "HUMAN", 5L, "hi")));

        verify(drafts, times(2)).prepare(eq(1L), eq(2L), eq("v3-handoff-9-6"), isNull(), anyString());
    }

    @Test void backgroundPrepareConvergesWhenTransientRetriesExhausted() {
        when(drafts.find(1, 2, "v3-handoff-9-6", true)).thenReturn(null);
        when(drafts.prepare(eq(1L), eq(2L), eq("v3-handoff-9-6"), isNull(), anyString()))
                .thenThrow(new org.springframework.dao.DeadlockLoserDataAccessException("deadlock", new java.sql.SQLException("deadlock")));

        assertDoesNotThrow(() -> service.onComment(new com.aliyun.autowonder.integration.event.WorkitemCommentCreatedEvent(
                1L, 2L, 99L, "HUMAN", 5L, "hi")));

        verify(drafts, times(3)).prepare(eq(1L), eq(2L), eq("v3-handoff-9-6"), isNull(), anyString());
    }

    @Test void backgroundPrepareConvergesOnNonTransientFailure() {
        when(drafts.find(1, 2, "v3-handoff-9-6", true)).thenReturn(null);
        when(drafts.prepare(eq(1L), eq(2L), eq("v3-handoff-9-6"), isNull(), anyString()))
                .thenThrow(new org.springframework.dao.DataIntegrityViolationException("bad"));

        assertDoesNotThrow(() -> service.onComment(new com.aliyun.autowonder.integration.event.WorkitemCommentCreatedEvent(
                1L, 2L, 99L, "HUMAN", 5L, "hi")));

        verify(drafts, times(1)).prepare(eq(1L), eq(2L), eq("v3-handoff-9-6"), isNull(), anyString());
    }

    @Test void backgroundPrepareConvergesWhenSubjectLookupFails() {
        when(items.findByIdForUpdate(2L, 1L))
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("db down"));

        assertDoesNotThrow(() -> service.onComment(new com.aliyun.autowonder.integration.event.WorkitemCommentCreatedEvent(
                1L, 2L, 99L, "HUMAN", 5L, "hi")));

        verify(drafts, never()).prepare(anyLong(), anyLong(), anyString(), any(), anyString());
    }

    @Test void backgroundPrepareSkipsWhenWorkitemLeavesInFlightStatus() {
        var done = new StatusNodeDO(); done.setCategory("DONE");
        when(nodes.findById(3L)).thenReturn(done);

        assertDoesNotThrow(() -> service.onComment(new com.aliyun.autowonder.integration.event.WorkitemCommentCreatedEvent(
                1L, 2L, 99L, "HUMAN", 5L, "hi")));

        verify(drafts, never()).prepare(anyLong(), anyLong(), anyString(), any(), anyString());
    }

    @Test void backgroundPrepareAutoPreparesIdleProgressAndSkipsQueuedProgressSubjects() {
        var w = items.findByIdForUpdate(2L, 1L);
        w.setAssigneeType("AGENT"); w.setAssigneeRef(4L);

        // Idle PROGRESS (source is SUCCEEDED, no queued/starting formal dispatch) must auto-prepare.
        String idleKey = "v3-p-9-6-SUCCEEDED-6-SUCCEEDED-i";
        var queuedDraft = new DecisionSuggestions.Draft(32, 1, 2, idleKey, 1, UUID.randomUUID(),
                null, "prompt", null, List.of(), "QUEUED");
        when(drafts.find(1, 2, idleKey, true)).thenReturn(null);
        when(drafts.prepare(eq(1L), eq(2L), eq(idleKey), isNull(), anyString())).thenReturn(queuedDraft);

        assertDoesNotThrow(() -> service.onDecisionRefresh(new WorkitemDecisionRefreshEvent(1L, 2L, "DISPATCH_SUCCEEDED")));
        verify(drafts, times(1)).prepare(eq(1L), eq(2L), eq(idleKey), isNull(), anyString());

        // Queued PROGRESS (formal dispatch is PENDING / about to start) must be skipped to avoid churn.
        clearInvocations(drafts);
        source.setStatus(DispatchStatus.PENDING);
        assertDoesNotThrow(() -> service.onComment(new com.aliyun.autowonder.integration.event.WorkitemCommentCreatedEvent(
                1L, 2L, 99L, "HUMAN", 5L, "hi")));
        verify(drafts, never()).prepare(anyLong(), anyLong(), anyString(), any(), anyString());
    }

    @Test void backgroundPrepareTriggersOnStatusContentAndRefreshEvents() {
        when(drafts.find(1, 2, "v3-handoff-9-6", true)).thenReturn(null);
        var prepared = new DecisionSuggestions.Draft(33, 1, 2, "v3-handoff-9-6", 1, UUID.randomUUID(),
                null, "prompt", null, List.of(), "QUEUED");
        when(drafts.prepare(eq(1L), eq(2L), eq("v3-handoff-9-6"), isNull(), anyString())).thenReturn(prepared);

        assertDoesNotThrow(() -> service.onStatusChanged(
                new com.aliyun.autowonder.integration.event.WorkitemStatusChangedEvent(1L, 2L, 3L, 5L)));
        assertDoesNotThrow(() -> service.onContentUpdated(
                new com.aliyun.autowonder.integration.event.WorkitemContentUpdatedEvent(1L, 2L, "t", "body", 5L, true)));
        assertDoesNotThrow(() -> service.onDecisionRefresh(
                new WorkitemDecisionRefreshEvent(1L, 2L, "SELF_HUMAN_ASSIGN")));

        verify(drafts, times(3)).prepare(eq(1L), eq(2L), eq("v3-handoff-9-6"), isNull(), anyString());
    }

    @Test void backgroundPrepareSkipsClosedRecoveryWorkitems() {
        when(recovery.closed(1L, 2L)).thenReturn(true);

        assertDoesNotThrow(() -> service.onComment(new com.aliyun.autowonder.integration.event.WorkitemCommentCreatedEvent(
                1L, 2L, 99L, "HUMAN", 5L, "hi")));

        verify(drafts, never()).prepare(anyLong(), anyLong(), anyString(), any(), anyString());
    }

    @Test void backgroundPrepareStopsRetryingWhenInterrupted() {
        when(drafts.find(1, 2, "v3-handoff-9-6", true)).thenReturn(null);
        when(drafts.prepare(eq(1L), eq(2L), eq("v3-handoff-9-6"), isNull(), anyString()))
                .thenThrow(new org.springframework.dao.DeadlockLoserDataAccessException("deadlock", new java.sql.SQLException("deadlock")));
        Thread.currentThread().interrupt();
        try {
            assertDoesNotThrow(() -> service.onComment(new com.aliyun.autowonder.integration.event.WorkitemCommentCreatedEvent(
                    1L, 2L, 99L, "HUMAN", 5L, "hi")));
            verify(drafts, times(1)).prepare(eq(1L), eq(2L), eq("v3-handoff-9-6"), isNull(), anyString());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    @Test void supersededHistoricalPausedDispatchDoesNotBlockResumeOrMarkProgressBusy() {
        var olderPaused = new DispatchDO();
        olderPaused.setId(5L);
        olderPaused.setTenantId(1L);
        olderPaused.setWorkitemId(2L);
        olderPaused.setAgentId(4L);
        olderPaused.setStatus(DispatchStatus.PAUSED);

        when(dispatches.listByWorkitem(1L, 2L)).thenReturn(List.of(olderPaused, source));
        when(dispatches.listByWorkitemForUpdate(1L, 2L)).thenReturn(List.of(olderPaused, source));

        var agent = new AgentDO();
        agent.setId(4L);
        agent.setTenantId(1L);
        agent.setOnlineVersionId(8L);
        when(agents.findById(4L)).thenReturn(agent);
        var step = new SdlcStepDO();
        step.setId(14L);
        step.setTenantId(1L);
        step.setSdlcId(10L);
        when(steps.findById(14L)).thenReturn(step);
        when(items.updateSdlcAndStep(2L, 1L, 10L, 14L, 9, 5L)).thenReturn(1);
        when(items.updateAssignee(2L, 1L, "AGENT", 4L, 9, 5L)).thenReturn(1);
        var next = new DispatchDO();
        next.setId(101L);
        when(delivery.enqueueWorkerContinuation(1, 2, 14, 4, 6, 5, "decision:7")).thenReturn(next);

        service.act(1, 2, 5, cmd(1, "option", 0, null));
        verify(delivery).runPendingAfterCommit(101L);

        // In PROGRESS mode, superseded PAUSED row must not flip the subject key to -q (existingExecution=true)
        var item = items.findByIdForUpdate(2L, 1L);
        item.setAssigneeType("AGENT");
        item.setAssigneeRef(4L);
        var progressDraft = new DecisionSuggestions.Draft(22, 1, 2, "v3-p-9-6-SUCCEEDED-6-SUCCEEDED-i", 1,
                UUID.randomUUID(), 99L, "prompt", "Ready", List.of(), "READY");
        when(drafts.find(1, 2, "v3-p-9-6-SUCCEEDED-6-SUCCEEDED-i", false)).thenReturn(progressDraft);
        var card = service.card(1, 2, 5, true, true);
        assertNotNull(card);
        assertEquals(22L, card.id());
        assertEquals("READY", card.state());
    }

    @Test void prepareStoresChiefOfStaffAsDecisionAdvisorInsteadOfPreviousWorker() {
        var chief = new AgentDO();
        chief.setId(99L);
        chief.setTenantId(1L);
        chief.setKind("PLATFORM");
        chief.setName("Chief of Staff");
        when(agents.findPlatformAgent(1L)).thenReturn(chief);
        when(drafts.find(1, 2, "v3-handoff-9-6", true)).thenReturn(null);
        var queued = new DecisionSuggestions.Draft(30, 1, 2, "v3-handoff-9-6", 1, UUID.randomUUID(),
                99L, "prompt", null, List.of(), "QUEUED");
        when(drafts.prepare(eq(1L), eq(2L), eq("v3-handoff-9-6"), eq(99L), contains("Chief of Staff")))
                .thenReturn(queued);

        var card = service.card(1, 2, 5, false);
        assertEquals("QUEUED", card.state());
        verify(drafts).prepare(eq(1L), eq(2L), eq("v3-handoff-9-6"), eq(99L), contains("Chief of Staff"));
    }

    @Test void prepareWithoutPlatformAgentDoesNotRouteDecisionDraftToCurrentWorker() {
        when(agents.findPlatformAgent(1L)).thenReturn(null);
        when(drafts.find(1, 2, "v3-handoff-9-6", true)).thenReturn(null);
        var queued = new DecisionSuggestions.Draft(31, 1, 2, "v3-handoff-9-6", 1, UUID.randomUUID(),
                null, "prompt", null, List.of(), "QUEUED");
        when(drafts.prepare(eq(1L), eq(2L), eq("v3-handoff-9-6"), isNull(), anyString())).thenReturn(queued);

        var card = service.card(1, 2, 5, false);
        assertEquals("QUEUED", card.state());
        verify(drafts).prepare(eq(1L), eq(2L), eq("v3-handoff-9-6"), isNull(), anyString());
        verify(drafts, never()).prepare(eq(1L), eq(2L), anyString(), eq(4L), anyString());
    }

    @Test void markHumanResolvedPromotesHandoffCardToAutoReadyForPreviousWorkerWithoutPostingComment() {
        var prevWorker = new AgentDO();
        prevWorker.setId(4L);
        prevWorker.setTenantId(1L);
        prevWorker.setName("Terraform RD");
        prevWorker.setStatus("ONLINE");
        prevWorker.setOnlineVersionId(8L);
        prevWorker.setIsDeleted(0);
        when(agents.findById(4L)).thenReturn(prevWorker);

        var humanOpt = new DecisionSuggestions.Option(
                "协调平台维护者解阻",
                "先联系 ACube 维护者恢复队列后再由 RD 续跑",
                "依据：平台阻塞\n取舍：避免空跑",
                null, null, null, "HUMAN");
        var draft = new DecisionSuggestions.Draft(
                7L, 1L, 2L, "v3-handoff-9-6", 2, UUID.randomUUID(), 99L, "prompt",
                "进展：代码就绪\n卡点：外部平台异常\n决策：确认是否已解阻",
                List.of(humanOpt), "READY", "HUMAN_ACTION", false, 0, "外部平台阻塞");
        when(drafts.find(1L, 2L, "v3-handoff-9-6", true)).thenReturn(draft);
        when(drafts.promoteToAutoAdvance(eq(draft), any())).thenReturn(3);

        var result = service.markHumanResolved(1L, 2L, 5L, 7L, 2, 0);
        assertEquals(7L, result.decisionId());
        assertEquals(3, result.revision());
        assertEquals(4L, result.targetAgentId());
        assertEquals("Terraform RD", result.targetAgentName());
        assertEquals("协调平台维护者解阻", result.optionLabel());

        var proposalCaptor = org.mockito.ArgumentCaptor.forClass(DecisionSuggestions.Proposal.class);
        verify(drafts).promoteToAutoAdvance(eq(draft), proposalCaptor.capture());
        var promoted = proposalCaptor.getValue();
        assertEquals("AUTO_AGENT", promoted.nextOwner());
        assertEquals(Boolean.TRUE, promoted.autoExecutable());
        assertEquals(0, promoted.recommendedOptionIndex());
        assertNull(promoted.autoBlockReason());
        assertEquals(1, promoted.options().size());
        assertEquals("AGENT", promoted.options().get(0).actor());
        assertEquals(4L, promoted.options().get(0).targetAgentId());
        assertTrue(promoted.options().get(0).instruction().contains("协调平台维护者解阻"));
        assertTrue(promoted.options().get(0).instruction().contains("先联系 ACube 维护者恢复队列后再由 RD 续跑"));
        // Must NOT post a comment or apply draft yet so no spurious decision card is regenerated
        verify(workitems, never()).addComment(anyLong(), anyString(), anyLong(), anyLong());
        verify(drafts, never()).applied(any(), anyLong(), anyString(), any(), any());
    }

    @Test void markHumanResolvedValidatesAuthorityStateKindOptionAndOnlineWorker() {
        var humanOpt = new DecisionSuggestions.Option("先人工处理", "处理说明", "取舍", null, null, null, "HUMAN");
        var draft = new DecisionSuggestions.Draft(
                7L, 1L, 2L, "v3-handoff-9-6", 2, UUID.randomUUID(), 99L, "prompt",
                "Q", List.of(humanOpt), "READY", "HUMAN_ACTION", false, 0, "Blocked");
        when(drafts.find(1L, 2L, "v3-handoff-9-6", true)).thenReturn(draft);

        // Previous worker offline/missing -> CONFLICT with no_previous_worker key
        when(agents.findById(4L)).thenReturn(null);
        BizException noWorker = assertThrows(BizException.class,
                () -> service.markHumanResolved(1L, 2L, 5L, 7L, 2, 0));
        assertEquals(ErrorCode.CONFLICT.getCode(), noWorker.getCode());
        assertEquals("autopilot.error.no_previous_worker", noWorker.getMessageKey());

        // Stale revision -> CONFLICT
        BizException staleRev = assertThrows(BizException.class,
                () -> service.markHumanResolved(1L, 2L, 5L, 7L, 1, 0));
        assertEquals(ErrorCode.CONFLICT.getCode(), staleRev.getCode());

        // Out-of-range optionIndex -> CONFLICT
        BizException badIdx = assertThrows(BizException.class,
                () -> service.markHumanResolved(1L, 2L, 5L, 7L, 2, 5));
        assertEquals(ErrorCode.CONFLICT.getCode(), badIdx.getCode());

        // Already AUTO_AGENT / autoExecutable with AGENT option -> PARAM_INVALID
        var agentOpt = new DecisionSuggestions.Option("继续", "执行", "快", null, 4L, "RD", "AGENT");
        var alreadyAuto = new DecisionSuggestions.Draft(
                7L, 1L, 2L, "v3-handoff-9-6", 2, UUID.randomUUID(), 99L, "prompt",
                "Q", List.of(agentOpt), "READY", "AUTO_AGENT", true, 0, null);
        when(drafts.find(1L, 2L, "v3-handoff-9-6", true)).thenReturn(alreadyAuto);
        BizException invalidAuto = assertThrows(BizException.class,
                () -> service.markHumanResolved(1L, 2L, 5L, 7L, 2, 0));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), invalidAuto.getCode());

        // Unauthorized user -> NO_PERMISSION
        when(access.activeAccessLevel(1L, 99L)).thenReturn(WorkspaceAccessLevel.READ_ONLY);
        when(access.activeReadOnlyDomains(1L, 99L)).thenReturn(Set.of());
        BizException denied = assertThrows(BizException.class,
                () -> service.markHumanResolved(1L, 2L, 99L, 7L, 2, 0));
        assertEquals(ErrorCode.NO_PERMISSION.getCode(), denied.getCode());
    }

    @Test void actAllowsContinuingAfterFencedTimeoutOrCanceledSourceWhenDeliveryOpen() {
        var item = items.findByIdForUpdate(2L, 1L);
        item.setAssigneeType("AGENT");
        item.setAssigneeRef(4L);
        item.setCurrentStepId(14L);

        var agent = new AgentDO();
        agent.setId(4L);
        agent.setTenantId(1L);
        agent.setOnlineVersionId(8L);
        when(agents.findById(4L)).thenReturn(agent);
        var step = new SdlcStepDO();
        step.setId(14L);
        step.setTenantId(1L);
        step.setSdlcId(10L);
        when(steps.findById(14L)).thenReturn(step);
        when(items.updateSdlcAndStep(2L, 1L, 10L, 14L, 9, 5L)).thenReturn(1);
        when(items.updateAssignee(2L, 1L, "AGENT", 4L, 9, 5L)).thenReturn(1);
        var opt = new DecisionSuggestions.Option("重派 RD 执行复评", "重新派发 RD 执行复评", "依据：上次接单超时", null, null, null, "AGENT");

        // 1. TIMEOUT source permanently carries cancel_requested=1 (recovery.fenced=true)
        var timedOut = new DispatchDO();
        timedOut.setId(40858L);
        timedOut.setTenantId(1L);
        timedOut.setWorkitemId(2L);
        timedOut.setAgentId(4L);
        timedOut.setStatus(DispatchStatus.TIMEOUT);
        timedOut.setSdlcStepId(14L);
        when(dispatches.listByWorkitem(1L, 2L)).thenReturn(List.of(timedOut));
        when(dispatches.listByWorkitemForUpdate(1L, 2L)).thenReturn(List.of(timedOut));
        when(recovery.fenced(timedOut)).thenReturn(true);
        when(recovery.closed(1L, 2L)).thenReturn(false);

        var timeoutDraft = new DecisionSuggestions.Draft(8171L, 1L, 2L, "v3-p-9-40858-TIMEOUT-40858-TIMEOUT-i", 2,
                UUID.randomUUID(), 99L, "prompt", "卡点：接单超时", List.of(opt), "READY", "AUTO_AGENT", true, 0, null);
        when(drafts.find(1L, 2L, "v3-p-9-40858-TIMEOUT-40858-TIMEOUT-i", true)).thenReturn(timeoutDraft);
        var nextFromTimeout = new DispatchDO();
        nextFromTimeout.setId(40900L);
        when(delivery.enqueueWorkerContinuation(1L, 2L, 14L, 4L, 40858L, 5L, "decision:8171")).thenReturn(nextFromTimeout);

        service.act(1L, 2L, 5L, new QuickDecisionService.Command(8171L, 2, "option", 0, null, null, null));
        verify(delivery).runPendingAfterCommit(40900L);
        verify(workitems).addComment(2L, "重新派发 RD 执行复评", 1L, 5L);
        verify(drafts).applied(timeoutDraft, 5L, "option", 0, "重新派发 RD 执行复评");

        // 2. CANCELED source with recovery.fenced=true also allows starting a fresh continuation
        var canceled = new DispatchDO();
        canceled.setId(40859L);
        canceled.setTenantId(1L);
        canceled.setWorkitemId(2L);
        canceled.setAgentId(4L);
        canceled.setStatus(DispatchStatus.CANCELED);
        canceled.setSdlcStepId(14L);
        when(dispatches.listByWorkitem(1L, 2L)).thenReturn(List.of(canceled));
        when(dispatches.listByWorkitemForUpdate(1L, 2L)).thenReturn(List.of(canceled));
        when(recovery.fenced(canceled)).thenReturn(true);
        var canceledDraft = new DecisionSuggestions.Draft(8172L, 1L, 2L, "v3-p-9-40859-CANCELED-40859-CANCELED-i", 1,
                UUID.randomUUID(), 99L, "prompt", "卡点：上次取消", List.of(opt), "READY", "AUTO_AGENT", true, 0, null);
        when(drafts.find(1L, 2L, "v3-p-9-40859-CANCELED-40859-CANCELED-i", true)).thenReturn(canceledDraft);
        var nextFromCanceled = new DispatchDO();
        nextFromCanceled.setId(40901L);
        when(delivery.enqueueWorkerContinuation(1L, 2L, 14L, 4L, 40859L, 5L, "decision:8172")).thenReturn(nextFromCanceled);

        service.act(1L, 2L, 5L, new QuickDecisionService.Command(8172L, 1, "option", 0, null, null, null));
        verify(delivery).runPendingAfterCommit(40901L);

        // 3. Fenced PAUSED source must remain blocked (never continueDispatch a canceled paused execution)
        var paused = new DispatchDO();
        paused.setId(40860L);
        paused.setTenantId(1L);
        paused.setWorkitemId(2L);
        paused.setAgentId(4L);
        paused.setStatus(DispatchStatus.PAUSED);
        paused.setSdlcStepId(14L);
        when(dispatches.listByWorkitem(1L, 2L)).thenReturn(List.of(paused));
        when(dispatches.listByWorkitemForUpdate(1L, 2L)).thenReturn(List.of(paused));
        when(recovery.fenced(paused)).thenReturn(true);
        var pausedDraft = new DecisionSuggestions.Draft(8173L, 1L, 2L, "v3-p-9-40860-PAUSED-40860-PAUSED-i", 1,
                UUID.randomUUID(), 99L, "prompt", "卡点：已暂停", List.of(opt), "READY");
        when(drafts.find(1L, 2L, "v3-p-9-40860-PAUSED-40860-PAUSED-i", true)).thenReturn(pausedDraft);
        BizException pausedBlocked = assertThrows(BizException.class,
                () -> service.act(1L, 2L, 5L, new QuickDecisionService.Command(8173L, 1, "option", 0, null, null, null)));
        assertEquals(ErrorCode.CONFLICT.getCode(), pausedBlocked.getCode());
        verify(delivery, never()).continueDispatch(anyLong(), anyLong(), anyLong(), anyLong());

        // 4. Closed workitem delivery still blocks even for TIMEOUT source
        when(dispatches.listByWorkitem(1L, 2L)).thenReturn(List.of(timedOut));
        when(dispatches.listByWorkitemForUpdate(1L, 2L)).thenReturn(List.of(timedOut));
        when(recovery.closed(1L, 2L)).thenReturn(true);
        BizException closedBlocked = assertThrows(BizException.class,
                () -> service.act(1L, 2L, 5L, new QuickDecisionService.Command(8171L, 2, "option", 0, null, null, null)));
        assertEquals(ErrorCode.CONFLICT.getCode(), closedBlocked.getCode());
    }
}
