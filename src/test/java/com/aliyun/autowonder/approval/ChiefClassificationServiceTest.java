package com.aliyun.autowonder.approval;

import com.aliyun.autowonder.agent.AgentDO;
import com.aliyun.autowonder.agent.AgentDao;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.conversation.AgentConversationDO;
import com.aliyun.autowonder.conversation.AgentConversationDao;
import com.aliyun.autowonder.conversation.AgentConversationService;
import com.aliyun.autowonder.conversation.AgentConversationTurnDO;
import com.aliyun.autowonder.conversation.AgentConversationTurnDao;
import com.aliyun.autowonder.conversation.ConversationExecutorRouter;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ChiefClassificationServiceTest {

    private final ApprovalService approvals = mock(ApprovalService.class);
    private final ChiefReadinessService readiness = mock(ChiefReadinessService.class);
    private final AgentDao agentDao = mock(AgentDao.class);
    private final AgentConversationDao conversations = mock(AgentConversationDao.class);
    private final AgentConversationTurnDao turns = mock(AgentConversationTurnDao.class);
    private final AgentConversationService conversationService = mock(AgentConversationService.class);
    private final ConversationExecutorRouter executorRouter = mock(ConversationExecutorRouter.class);
    private final ChiefClassificationService service = new ChiefClassificationService(approvals, readiness, agentDao,
            conversations, turns, conversationService, executorRouter);

    private void stubRoundTrip(String reply) {
        when(readiness.requireReady(1L)).thenReturn(new ChiefReadinessService.Readiness(true, 3L, 4L, null, 30L));
        when(approvals.currentPolicy(1L)).thenReturn(Optional.of(new ApprovalService.PolicyView(1, "init",
                new Timestamp(1L), List.of(new ApprovalService.ModuleSpec("auth", "账号", "范围", null, null)),
                List.of(), new ChiefReadinessService.Readiness(true, 3L, 4L, null, 30L))));
        AgentDO agent = new AgentDO();
        agent.setId(3L);
        agent.setOnlineVersionId(30L);
        when(agentDao.findById(3L)).thenReturn(agent);
        when(conversations.findLatestByBizRef(1L, ChiefClassificationService.CHANNEL,
                ChiefClassificationService.BIZ_REF_TYPE, 100L, 3L)).thenReturn(null, conversation());
        when(executorRouter.selectPlatform(1L, 3L, 30L, null)).thenReturn(4L);
        when(approvals.buildExecutionInput(1L, 100L, 1)).thenReturn(new ApprovalService.ExecutionInput(
                "t", "c", null, "[]", null, "[]", "[]", "input", "digest"));
        AgentConversationTurnDO inbound = new AgentConversationTurnDO();
        inbound.setId(7L);
        inbound.setStatus("PROCESSING");
        when(turns.findByExternalMsgId(eq(1L), anyString())).thenReturn(inbound);
        AgentConversationTurnDO outbound = new AgentConversationTurnDO();
        outbound.setDirection("OUT");
        outbound.setStatus("SUCCESS");
        outbound.setSourceInboundTurnId(7L);
        outbound.setContent(reply);
        when(turns.listTurnsByConversation(1L, 100L)).thenReturn(List.of(outbound));
        when(approvals.recordClassification(eq(1L), eq(100L), anyLong(), any()))
                .thenAnswer(invocation -> {
                    ApprovalService.ClassificationCommand command = invocation.getArgument(3);
                    return new ApprovalService.ClassificationView(9L, 1, command.status(), command.resultJson(),
                            "digest", ChiefClassificationService.CAPABILITY_VERSION, 3L, 1L, 30L);
                });
    }

    private static AgentConversationDO conversation() {
        AgentConversationDO row = new AgentConversationDO();
        row.setId(100L);
        row.setAgentVersionId(30L);
        row.setExecutorId(4L);
        row.setChannelConversationId("cc-1");
        return row;
    }

    @Test
    void classificationRunsAsServerIdentityAndPersistsValidatedResult() {
        stubRoundTrip("{\"inputComplete\":true,\"modules\":[\"auth\"],\"unknown\":false}");

        assertEquals(9L, service.classify(1L, 100L, 5L).id());

        ArgumentCaptor<ApprovalService.ClassificationCommand> captor =
                ArgumentCaptor.forClass(ApprovalService.ClassificationCommand.class);
        verify(approvals).recordClassification(eq(1L), eq(100L), eq(ChiefClassificationService.SERVER_IDENTITY),
                captor.capture());
        assertEquals("SUCCESS", captor.getValue().status());
        assertEquals("digest", captor.getValue().inputDigest());
        assertEquals(1, captor.getValue().sourcePolicyVersion());
        assertEquals(3L, captor.getValue().chiefAgentId());
        assertEquals(30L, captor.getValue().chiefAgentVersionId());
        assertTrue(captor.getValue().resultJson().contains("auth"));
        verify(conversationService).submitTurn(eq(1L), eq(3L), eq(ChiefClassificationService.CHANNEL),
                eq("cc-1"), anyString(), anyString(), isNull(), eq(5L));
    }

    @Test
    void reusesRecordedClassificationForSameInputAndCapability() {
        when(readiness.requireReady(1L)).thenReturn(new ChiefReadinessService.Readiness(true, 3L, 4L, null, 30L));
        when(approvals.currentPolicy(1L)).thenReturn(Optional.of(policyView()));
        when(approvals.buildExecutionInput(1L, 100L, 1)).thenReturn(new ApprovalService.ExecutionInput(
                "t", "c", null, "[]", null, "[]", "[]", "input", "digest"));
        ApprovalService.ClassificationView reusable = new ApprovalService.ClassificationView(
                9L, 1, "SUCCESS", "{\"inputComplete\":true,\"modules\":[\"auth\"]}", "digest", "v", 3L, 1L);
        AgentDO agent = new AgentDO();
        agent.setOnlineVersionId(30L);
        when(agentDao.findById(3L)).thenReturn(agent);
        when(approvals.findReusableClassification(1L, 100L, 1, "digest",
                ChiefClassificationService.CAPABILITY_VERSION)).thenReturn(reusable);

        assertSame(reusable, service.classify(1L, 100L, 5L));

        verify(conversationService, never()).submitTurn(anyLong(), anyLong(), anyString(), anyString(),
                anyString(), anyString(), any(), anyLong());
        verify(approvals, never()).recordClassification(anyLong(), anyLong(), anyLong(), any());
    }

    @Test
    void successfulEmptyModulesIsUnknownScopeForFallbackRouting() {
        stubRoundTrip("```json\n{\"inputComplete\":true,\"modules\":[],\"unknown\":true}\n```");

        service.classify(1L, 100L, 5L);

        ArgumentCaptor<ApprovalService.ClassificationCommand> captor =
                ArgumentCaptor.forClass(ApprovalService.ClassificationCommand.class);
        verify(approvals).recordClassification(anyLong(), anyLong(), anyLong(), captor.capture());
        assertEquals("UNKNOWN", captor.getValue().status());
    }

    @Test
    void failedChiefTurnBlocksClassification() {
        stubRoundTrip("{\"inputComplete\":true,\"modules\":[],\"unknown\":true}");
        AgentConversationTurnDO failed = new AgentConversationTurnDO();
        failed.setId(7L);
        failed.setStatus("FAILED");
        when(turns.findByExternalMsgId(eq(1L), anyString())).thenReturn(failed);

        assertThrows(BizException.class, () -> service.classify(1L, 100L, 5L));
        verify(approvals, never()).recordClassification(anyLong(), anyLong(), anyLong(), any());
    }

    @Test
    void invalidReplyIsRejected() {
        assertThrows(BizException.class, () -> service.parse("not-json"));
        assertThrows(BizException.class, () -> service.parse(""));
        assertThrows(BizException.class, () -> service.parse(null));
        assertThrows(BizException.class, () -> service.parse("null"));
        assertThrows(BizException.class, () -> service.parse("```"));
    }

    @Test
    void classifyBlocksWhenPolicyOrAgentIsMissing() {
        ChiefReadinessService.Readiness ready = new ChiefReadinessService.Readiness(true, 3L, 4L, null, 30L);
        when(readiness.requireReady(1L)).thenReturn(ready);
        when(approvals.currentPolicy(1L)).thenReturn(Optional.empty());
        assertThrows(BizException.class, () -> service.classify(1L, 100L, 5L));

        when(approvals.currentPolicy(1L)).thenReturn(Optional.of(policyView()));
        when(approvals.buildExecutionInput(1L, 100L, 1)).thenReturn(new ApprovalService.ExecutionInput(
                "t", "c", null, "[]", null, "[]", "[]", "input", "digest"));
        when(readiness.requireReady(1L)).thenReturn(new ChiefReadinessService.Readiness(true, null, null, null));
        assertThrows(BizException.class, () -> service.classify(1L, 100L, 5L));

        when(readiness.requireReady(1L)).thenReturn(ready);
        when(agentDao.findById(3L)).thenReturn(null);
        assertThrows(BizException.class, () -> service.classify(1L, 100L, 5L));

        AgentDO offline = new AgentDO();
        offline.setId(3L);
        when(agentDao.findById(3L)).thenReturn(offline);
        assertThrows(BizException.class, () -> service.classify(1L, 100L, 5L));
    }

    @Test
    void classifyReusesAnExistingClassificationConversation() {
        stubRoundTrip("{\"inputComplete\":true,\"modules\":[\"auth\"],\"unknown\":false}");
        when(conversations.findLatestByBizRef(1L, ChiefClassificationService.CHANNEL,
                ChiefClassificationService.BIZ_REF_TYPE, 100L, 3L)).thenReturn(conversation());

        service.classify(1L, 100L, 5L);

        verify(conversations, never()).insert(any());
    }

    @Test
    void newConversationCanQueueOnTheVerifiedBusyChiefOwner() {
        stubRoundTrip("{\"inputComplete\":true,\"modules\":[\"auth\"],\"unknown\":false}");
        when(executorRouter.selectPlatform(1L, 3L, 30L, null)).thenReturn(null);
        when(executorRouter.canQueueNewPlatformOnOwner(1L, 3L, 30L, 4L)).thenReturn(true);

        assertEquals(9L, service.classify(1L, 100L, 5L).id());

        ArgumentCaptor<AgentConversationDO> row = ArgumentCaptor.forClass(AgentConversationDO.class);
        verify(conversations).insert(row.capture());
        assertEquals(4L, row.getValue().getExecutorId());
    }

    @Test
    void incompatibleChiefOwnerIsBlockedWithoutCreatingAnEmptyConversation() {
        stubRoundTrip("{\"inputComplete\":true,\"modules\":[\"auth\"],\"unknown\":false}");
        var incompatible = new com.aliyun.autowonder.dispatch.ExecutorProtocolCompatibilityException("TURN_EVENT");
        when(executorRouter.selectPlatform(1L, 3L, 30L, null)).thenThrow(incompatible);

        BizException failure = assertThrows(BizException.class, () -> service.classify(1L, 100L, 5L));
        assertSame(incompatible, failure.getCause());
        verify(conversations, never()).insert(any());
    }

    @Test
    void newConversationDoesNotBindAnIneligibleOwner() {
        stubRoundTrip("{\"inputComplete\":true,\"modules\":[\"auth\"],\"unknown\":false}");
        when(executorRouter.selectPlatform(1L, 3L, 30L, null)).thenReturn(null);
        when(executorRouter.canQueueNewPlatformOnOwner(1L, 3L, 30L, 4L)).thenReturn(false);

        assertThrows(BizException.class, () -> service.classify(1L, 100L, 5L));
        verify(conversations, never()).insert(any());
        verify(conversationService, never()).submitTurn(anyLong(), anyLong(), anyString(), anyString(),
                anyString(), anyString(), any(), anyLong());
    }

    @Test
    void oldConversationWithoutAnOwnerIsPreservedAndReplaced() {
        stubRoundTrip("{\"inputComplete\":true,\"modules\":[\"auth\"],\"unknown\":false}");
        AgentConversationDO historical = conversation();
        historical.setExecutorId(null);
        when(conversations.findLatestByBizRef(1L, ChiefClassificationService.CHANNEL,
                ChiefClassificationService.BIZ_REF_TYPE, 100L, 3L)).thenReturn(historical, conversation());

        assertEquals(9L, service.classify(1L, 100L, 5L).id());
        verify(conversations).insert(any());
        assertNull(historical.getExecutorId());
    }

    @Test
    void createdConversationMissingAfterInsertBlocksClassification() {
        stubRoundTrip("{\"inputComplete\":true,\"modules\":[\"auth\"],\"unknown\":false}");
        when(conversations.findLatestByBizRef(1L, ChiefClassificationService.CHANNEL,
                ChiefClassificationService.BIZ_REF_TYPE, 100L, 3L)).thenReturn(null, (AgentConversationDO) null);

        assertThrows(BizException.class, () -> service.classify(1L, 100L, 5L));
        verify(conversations).insert(any());
        verify(approvals, never()).recordClassification(anyLong(), anyLong(), anyLong(), any());
    }

    @Test
    void parseHandlesModuleShapesAndUnknownFlags() {
        assertEquals("SUCCESS", service.parse("{\"inputComplete\":true,\"modules\":[{\"moduleKey\":\"auth\"},\"billing\"],\"unknown\":false}").status());
        assertEquals("SUCCESS", service.parse("{\"inputComplete\":true,\"modules\":[],\"unknown\":false}").status());
        assertEquals("UNKNOWN", service.parse("{\"inputComplete\":true,\"modules\":[\"auth\"],\"unknown\":true}").status());
        assertEquals("UNKNOWN", service.parse("```json\n{\"inputComplete\":true,\"modules\":[],\"unknown\":true}").status());
        for (String malformed : List.of("{}", "{\"inputComplete\":true,\"modules\":[]}", "{\"inputComplete\":true,\"modules\":\"auth\",\"unknown\":false}",
                "{\"inputComplete\":true,\"modules\":[null],\"unknown\":false}", "{\"inputComplete\":true,\"modules\":[\"auth\",\"auth\"],\"unknown\":false}")) {
            assertThrows(BizException.class, () -> service.parse(malformed));
        }
    }

    @Test
    void awaitReplySkipsNonMatchingTurns() {
        stubRoundTrip("{\"inputComplete\":true,\"modules\":[],\"unknown\":true}");
        AgentConversationTurnDO inbound = new AgentConversationTurnDO();
        inbound.setId(7L);
        inbound.setStatus("PROCESSING");
        when(turns.findByExternalMsgId(eq(1L), anyString())).thenReturn(inbound);
        AgentConversationTurnDO wrongDirection = new AgentConversationTurnDO();
        wrongDirection.setDirection("IN");
        AgentConversationTurnDO emptyContent = new AgentConversationTurnDO();
        emptyContent.setDirection("OUT");
        emptyContent.setStatus("SUCCESS");
        emptyContent.setSourceInboundTurnId(7L);
        AgentConversationTurnDO match = new AgentConversationTurnDO();
        match.setDirection("OUT");
        match.setStatus("SUCCESS");
        match.setSourceInboundTurnId(7L);
        match.setContent("{\"inputComplete\":true,\"modules\":[\"auth\"],\"unknown\":false}");
        when(turns.listTurnsByConversation(1L, 100L))
                .thenReturn(List.of(wrongDirection, emptyContent, match));

        service.classify(1L, 100L, 5L);

        verify(approvals).recordClassification(eq(1L), eq(100L), anyLong(), any());
    }

    @Test
    void canceledChiefTurnBlocksClassification() {
        stubRoundTrip("{\"inputComplete\":true,\"modules\":[],\"unknown\":true}");
        AgentConversationTurnDO canceled = new AgentConversationTurnDO();
        canceled.setId(7L);
        canceled.setStatus("CANCELED");
        when(turns.findByExternalMsgId(eq(1L), anyString())).thenReturn(canceled);

        assertThrows(BizException.class, () -> service.classify(1L, 100L, 5L));
    }

    @Test
    void firstPollMissRetriesUntilReplyArrives() {
        stubRoundTrip("{\"inputComplete\":true,\"modules\":[],\"unknown\":true}");
        AgentConversationTurnDO inbound = new AgentConversationTurnDO();
        inbound.setId(7L);
        inbound.setStatus("PROCESSING");
        when(turns.findByExternalMsgId(eq(1L), anyString())).thenReturn(null, inbound);

        assertDoesNotThrow(() -> service.classify(1L, 100L, 5L));
    }

    @Test
    void incompleteInputIsRecordedAsFailureAndCannotUseFallback() {
        stubRoundTrip("{\"inputComplete\":false,\"modules\":[],\"unknown\":true}");
        assertThrows(BizException.class, () -> service.classify(1L, 100L, 5L));
        ArgumentCaptor<ApprovalService.ClassificationCommand> captor =
                ArgumentCaptor.forClass(ApprovalService.ClassificationCommand.class);
        verify(approvals).recordClassification(eq(1L), eq(100L),
                eq(ChiefClassificationService.SERVER_IDENTITY), captor.capture());
        assertEquals("FAILED", captor.getValue().status());
        assertTrue(captor.getValue().evidenceJson().contains("INPUT_INCOMPLETE"));
        assertTrue(captor.getValue().evidenceJson().contains("\"inputComplete\":false"));
        assertEquals(ChiefClassificationService.CAPABILITY_VERSION, captor.getValue().capabilityVersion());
    }

    @Test
    void concurrentIncompleteReplyCannotReplaceFirstSuccessfulJudgement() {
        stubRoundTrip("{\"inputComplete\":false,\"modules\":[],\"unknown\":true}");
        when(approvals.recordClassification(eq(1L), eq(100L), anyLong(), any()))
                .thenReturn(new ApprovalService.ClassificationView(9L, 1, "SUCCESS", "{}", "digest",
                        ChiefClassificationService.CAPABILITY_VERSION, 3L, 1L, 30L));

        assertEquals("SUCCESS", service.classify(1L, 100L, 5L).status());
    }

    @Test
    void concurrentSuccessfulReplyCannotReplaceFirstIncompleteJudgement() {
        stubRoundTrip("{\"inputComplete\":true,\"modules\":[\"auth\"],\"unknown\":false}");
        when(approvals.recordClassification(eq(1L), eq(100L), anyLong(), any()))
                .thenReturn(new ApprovalService.ClassificationView(9L, 1, "FAILED", "{\"inputComplete\":false}",
                        "digest", ChiefClassificationService.CAPABILITY_VERSION, 3L, 1L, 30L));

        assertThrows(BizException.class, () -> service.classify(1L, 100L, 5L));
    }

    @Test
    void sameIncompleteInputCannotRerollChiefJudgement() {
        stubRoundTrip("{\"inputComplete\":true,\"modules\":[\"auth\"],\"unknown\":false}");
        when(approvals.findReusableClassification(1L, 100L, 1, "digest",
                ChiefClassificationService.CAPABILITY_VERSION)).thenReturn(
                new ApprovalService.ClassificationView(9L, 1, "FAILED", "{\"inputComplete\":false}",
                        "digest", ChiefClassificationService.CAPABILITY_VERSION, 3L, 1L, 30L));

        assertThrows(BizException.class, () -> service.classify(1L, 100L, 5L));

        verify(conversationService, never()).submitTurn(anyLong(), anyLong(), anyString(), anyString(),
                anyString(), anyString(), any(), anyLong());
        verify(approvals, never()).recordClassification(anyLong(), anyLong(), anyLong(), any());
    }

    @Test
    void completenessMustBeAnExplicitBoolean() {
        assertThrows(BizException.class,
                () -> service.parse("{\"modules\":[],\"unknown\":true}"));
        assertThrows(BizException.class,
                () -> service.parse("{\"inputComplete\":\"true\",\"modules\":[],\"unknown\":true}"));
        assertEquals("FAILED",
                service.parse("{\"inputComplete\":false,\"modules\":[\"auth\"],\"unknown\":false}").status());
    }

    private static ApprovalService.PolicyView policyView() {
        return new ApprovalService.PolicyView(1, "init", new Timestamp(1L),
                List.of(new ApprovalService.ModuleSpec("auth", "账号", "范围", null, null)),
                List.of(), new ChiefReadinessService.Readiness(true, 3L, 4L, null, 30L));
    }
}
