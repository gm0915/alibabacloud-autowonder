package com.aliyun.autowonder.approval;

import com.aliyun.autowonder.common.error.BizException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

import java.sql.Timestamp;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ApprovalServicePathsTest {

    private final ApprovalDao dao = mock(ApprovalDao.class);
    private final DiscussionService discussions = mock(DiscussionService.class);
    private final ChiefReadinessService chief = mock(ChiefReadinessService.class);
    private final ApprovalService service = new ApprovalService(dao, discussions, chief, new ObjectMapper());

    private static final Timestamp NOW = new Timestamp(1_700_000_000_000L);
    private String fixtureInputDigest;
    private String fixtureConfigDigest;

    private static ApprovalDao.PolicyRow policy() {
        return new ApprovalDao.PolicyRow(1L, 1L, 1, "PUBLISHED", null, 99L, NOW);
    }

    private static ChiefReadinessService.Readiness ready() {
        return new ChiefReadinessService.Readiness(true, 3L, 4L, null, 30L);
    }

    private ApprovalDao.ClassificationRow classification(String status, String json) {
        return new ApprovalDao.ClassificationRow(9L, 1L, 100L, 1,
                fixtureInputDigest, 3L, ChiefClassificationService.CAPABILITY_VERSION,
                status, json, "{}", NOW, 30L);
    }

    private ApprovalDao.SpecRow spec() {
        String input = fixtureInputDigest;
        String config = fixtureConfigDigest;
        Map<String, Object> payload = Map.of("title", "t", "classificationId", 9,
                "classificationDigest", input, "inputDigest", input, "chiefAgentId", 3,
                "chiefAgentVersionId", 30, "classificationCapabilityVersion", ChiefClassificationService.CAPABILITY_VERSION,
                "executionConfigDigest", config);
        try {
            return new ApprovalDao.SpecRow(5L, 1L, 100L, 1, "digest",
                    new ObjectMapper().writeValueAsString(payload), "FROZEN", 99L, NOW);
        } catch (Exception invalid) { throw new AssertionError(invalid); }
    }

    @org.junit.jupiter.api.BeforeEach
    void defaultWorkitemState() {
        lenient().when(dao.findReusableClassification(anyLong(), anyLong(), anyInt(), anyString(), anyString(), anyLong(), anyLong()))
                .thenAnswer(call -> {
                    var row = dao.findSuccessfulClassification(call.getArgument(0), call.getArgument(1), call.getArgument(2));
                    return row != null && java.util.Objects.equals(row.inputDigest(), call.getArgument(3))
                            && java.util.Objects.equals(row.capabilityVersion(), call.getArgument(4))
                            && java.util.Objects.equals(row.chiefAgentId(), call.getArgument(5))
                            && java.util.Objects.equals(row.chiefAgentVersionId(), call.getArgument(6)) ? row : null;
                });
        lenient().when(dao.hasClarificationAuthor(anyLong(), anyLong(), anyString())).thenReturn(true);
        lenient().when(discussions.workitemStateForUpdate(anyLong(), anyLong())).thenAnswer(call ->
                discussions.workitemState(call.getArgument(0), call.getArgument(1)));
        lenient().when(dao.findPublished(1L)).thenReturn(policy());
        lenient().when(dao.lockPublished(anyLong())).thenAnswer(call -> dao.findPublished(call.getArgument(0)));
        lenient().when(dao.lockRound(anyLong())).thenAnswer(call -> dao.findRound(call.getArgument(0)));
        lenient().when(chief.requireReady(1L)).thenReturn(ready());
        lenient().when(chief.inspect(1L)).thenReturn(ready());
        lenient().when(dao.findClassification(9L)).thenAnswer(call -> dao.findSuccessfulClassification(1L, 100L, 1));
        lenient().when(dao.eligibleReviewerIds(anyLong(), anyCollection())).thenAnswer(call ->
                new java.util.HashSet<>((java.util.Collection<Long>) call.getArgument(1)));
        lenient().when(discussions.refreshLifecycle(any())).thenAnswer(call -> call.getArgument(0));

        lenient().when(discussions.workitemState(anyLong(), anyLong())).thenReturn(
                new DiscussionDao.WorkitemState(100L, "t", "c", "IN_PROGRESS", "doing", "进行中", 3L, 77L, 77L));
        lenient().when(discussions.findByWorkitemOrNull(anyLong(), anyLong())).thenReturn(
                new DiscussionDao.DiscussionRow(1L, 1L, 100L, "discussion", "OPEN", 1L, null, null, 99L, NOW));
        lenient().when(dao.workitemAssignment(1L, 100L)).thenReturn(
                new ApprovalDao.WorkitemAssignment(100L, "AGENT", 3L, 77L, 3L, 300L));
        lenient().when(dao.agentRef(1L, 3L)).thenReturn(new ApprovalDao.AgentRef(3L, 30L));
        lenient().when(dao.agentRepoPermissions(1L, 30L)).thenReturn(List.of(
                new ApprovalDao.RepoPermission(10L, "WRITE")));
        lenient().when(dao.agentExecutors(1L, 3L)).thenReturn(List.of(
                new ApprovalDao.ExecutorRef(4L, "managed", 9L, "qoder", 1)));
        lenient().when(dao.sdlcRef(1L, 3L)).thenReturn(new ApprovalDao.SdlcRef(3L, 5));
        lenient().when(dao.sdlcStepBudgets(1L, 3L)).thenReturn(List.of(
                new ApprovalDao.StepBudget(300L, 3L, 2)));
        fixtureInputDigest = service.buildExecutionInput(1L, 100L, 1).inputDigest();
        fixtureConfigDigest = service.buildExecutionConfig(1L, 100L).digest();
        lenient().when(dao.findSuccessfulClassification(1L, 100L, 1)).thenReturn(
                classification("SUCCESS", "{\"modules\":[\"auth\"],\"unknown\":false}"));
        lenient().when(dao.findLatestSpec(1L, 100L)).thenReturn(spec());
        lenient().when(dao.findSpec(5L)).thenReturn(spec());
    }

    @Test
    void policyValidationRejectsBlankAndInvalidShapes() {
        List<ApprovalService.ModuleSpec> modules = List.of(
                new ApprovalService.ModuleSpec("auth", "账号", "范围", null, null));
        assertThrows(BizException.class, () -> service.validatePolicy(new ApprovalService.PublishPolicyRequest("x",
                List.of(new ApprovalService.ModuleSpec(" ", "账号", "范围", null, null)),
                List.of(new ApprovalService.GroupSpec("FALLBACK", "ANY", 1, null, true, false, List.of(7L))))));
        assertThrows(BizException.class, () -> service.validatePolicy(new ApprovalService.PublishPolicyRequest("x",
                List.of(new ApprovalService.ModuleSpec("auth", " ", "范围", null, null)),
                List.of(new ApprovalService.GroupSpec("FALLBACK", "ANY", 1, null, true, false, List.of(7L))))));
        assertThrows(BizException.class, () -> service.validatePolicy(new ApprovalService.PublishPolicyRequest("x",
                modules, List.of(new ApprovalService.GroupSpec(" ", "ANY", 1, null, true, false, List.of(7L))))));
        assertThrows(BizException.class, () -> service.validatePolicy(new ApprovalService.PublishPolicyRequest("x",
                modules, List.of(new ApprovalService.GroupSpec("FALLBACK", "MAJORITY", 1, null, true, false,
                        List.of(7L))))));
        assertThrows(BizException.class, () -> service.validatePolicy(new ApprovalService.PublishPolicyRequest("x",
                modules, List.of(
                        new ApprovalService.GroupSpec("FALLBACK", "ANY", 1, null, true, false, List.of(7L)),
                        new ApprovalService.GroupSpec("FALLBACK", "ALL", 1, null, true, false, List.of(8L))))));
        assertThrows(BizException.class, () -> service.validatePolicy(new ApprovalService.PublishPolicyRequest("x",
                modules, List.of(new ApprovalService.GroupSpec("FALLBACK", "ANY", 0, null, true, false, null)))));
        assertDoesNotThrow(() -> service.validatePolicy(new ApprovalService.PublishPolicyRequest("x", modules,
                List.of(new ApprovalService.GroupSpec("MODULE:auth", "ALL", 5, null, false, true, List.of(7L)),
                        new ApprovalService.GroupSpec("FALLBACK", "ANY", 1, null, true, false, List.of(8L))))));
    }

    @Test
    void executionConfigRequiresAssignedAgentOrSquad() {
        when(dao.workitemAssignment(1L, 100L)).thenReturn(null);
        assertThrows(BizException.class, () -> service.buildExecutionConfig(1L, 100L));

        when(dao.workitemAssignment(1L, 100L)).thenReturn(
                new ApprovalDao.WorkitemAssignment(100L, "HUMAN", 7L, 7L, 3L, 300L));
        assertThrows(BizException.class, () -> service.buildExecutionConfig(1L, 100L));

        when(dao.workitemAssignment(1L, 100L)).thenReturn(
                new ApprovalDao.WorkitemAssignment(100L, "AGENT", 3L, 7L, null, 300L));
        assertThrows(BizException.class, () -> service.buildExecutionConfig(1L, 100L));

        when(dao.workitemAssignment(1L, 100L)).thenReturn(
                new ApprovalDao.WorkitemAssignment(100L, "AGENT", 3L, 77L, 3L, 300L));
        when(dao.agentRef(1L, 3L)).thenReturn(null);
        assertThrows(BizException.class, () -> service.buildExecutionConfig(1L, 100L));

        when(dao.agentRef(1L, 3L)).thenReturn(new ApprovalDao.AgentRef(3L, 30L));
        when(dao.sdlcRef(1L, 3L)).thenReturn(null);
        assertThrows(BizException.class, () -> service.buildExecutionConfig(1L, 100L));
    }

    @Test
    void squadExecutionConfigCollectsMemberAgents() {
        when(dao.workitemAssignment(1L, 100L)).thenReturn(
                new ApprovalDao.WorkitemAssignment(100L, "SQUAD", 40L, 7L, 3L, 300L));
        when(dao.squadMemberAgentIds(1L, 40L)).thenReturn(List.of(3L, 5L));
        when(dao.agentRef(1L, 3L)).thenReturn(new ApprovalDao.AgentRef(3L, 30L));
        when(dao.agentRef(1L, 5L)).thenReturn(new ApprovalDao.AgentRef(5L, 50L));
        when(dao.agentRepoPermissions(1L, 30L)).thenReturn(List.of(new ApprovalDao.RepoPermission(10L, "WRITE")));
        when(dao.agentRepoPermissions(1L, 50L)).thenReturn(List.of(new ApprovalDao.RepoPermission(11L, "READ")));
        when(dao.agentExecutors(1L, 3L)).thenReturn(List.of(
                new ApprovalDao.ExecutorRef(4L, "managed", 9L, "qoder", 1)));
        when(dao.agentExecutors(1L, 5L)).thenReturn(List.of(
                new ApprovalDao.ExecutorRef(6L, "legacy", 8L, "claude", 2)));

        ApprovalService.ExecutionConfig config = service.buildExecutionConfig(1L, 100L);

        assertEquals("SQUAD", config.assigneeType());
        assertEquals(40L, config.squadId());
        assertTrue(config.configJson().contains("\"agentId\":5"));
        assertEquals(64, config.digest().length());
    }

    @Test
    void policyDraftReportsUncoveredOrphanAndInvalidMembers() {
        ApprovalService.PublishPolicyRequest request = new ApprovalService.PublishPolicyRequest("x",
                List.of(new ApprovalService.ModuleSpec("auth", "账号", "范围", null, null)),
                List.of(new ApprovalService.GroupSpec("MODULE:billing", "ANY", 1, null, false, false, List.of(7L)),
                        new ApprovalService.GroupSpec("FALLBACK", "ANY", 1, null, true, false, List.of(8L))));
        when(dao.eligibleReviewerIds(eq(1L), anyCollection())).thenReturn(java.util.Set.of(8L));

        ApprovalService.PolicyValidation validation = service.validatePolicyDraft(1L, request);

        assertFalse(validation.valid());
        assertEquals(List.of("auth"), validation.uncoveredModules());
        assertEquals(List.of("billing"), validation.orphanGroups());
        assertEquals(List.of(7L), validation.invalidMemberIds());
    }

    @Test
    void policyDraftToleratesMissingShapesAndEmptyMembers() {
        assertFalse(service.validatePolicyDraft(1L, null).valid());
        assertFalse(service.validatePolicyDraft(1L,
                new ApprovalService.PublishPolicyRequest("x", null, null)).valid());

        ApprovalService.PublishPolicyRequest odd = new ApprovalService.PublishPolicyRequest("x",
                List.of(new ApprovalService.ModuleSpec(null, "n", "s", null, null)),
                List.of(new ApprovalService.GroupSpec(null, "ANY", 1, null, false, false, null),
                        new ApprovalService.GroupSpec("MODULE:auth", "ANY", 1, null, false, false,
                                java.util.Arrays.asList((Long) null))));
        assertFalse(service.validatePolicyDraft(1L, odd).valid());

        ApprovalService.PublishPolicyRequest noMembers = new ApprovalService.PublishPolicyRequest("x",
                List.of(new ApprovalService.ModuleSpec("auth", "账号", "范围", null, null)),
                List.of(new ApprovalService.GroupSpec("MODULE:auth", "ANY", 1, null, false, false, List.of()),
                        new ApprovalService.GroupSpec("FALLBACK", "ANY", 1, null, true, false, List.of())));
        assertFalse(service.validatePolicyDraft(1L, noMembers).valid());
    }

    @Test
    void executionConfigHandlesSquadWithoutMembersAndAgentWithoutVersion() {
        when(dao.workitemAssignment(1L, 100L)).thenReturn(
                new ApprovalDao.WorkitemAssignment(100L, "SQUAD", null, 7L, 3L, 300L));
        assertThrows(BizException.class, () -> service.buildExecutionConfig(1L, 100L));

        when(dao.workitemAssignment(1L, 100L)).thenReturn(
                new ApprovalDao.WorkitemAssignment(100L, "SQUAD", 40L, 7L, 3L, 300L));
        when(dao.squadMemberAgentIds(1L, 40L)).thenReturn(List.of(3L));
        when(dao.agentRef(1L, 3L)).thenReturn(null);
        assertThrows(BizException.class, () -> service.buildExecutionConfig(1L, 100L));

        when(dao.workitemAssignment(1L, 100L)).thenReturn(
                new ApprovalDao.WorkitemAssignment(100L, "AGENT", 3L, 77L, 3L, 300L));
        when(dao.agentRef(1L, 3L)).thenReturn(new ApprovalDao.AgentRef(3L, null));
        assertThrows(BizException.class, () -> service.buildExecutionConfig(1L, 100L));
    }

    @Test
    void policyDraftPassesAValidRequest() {
        ApprovalService.PublishPolicyRequest request = new ApprovalService.PublishPolicyRequest("x",
                List.of(new ApprovalService.ModuleSpec("auth", "账号", "范围", null, null)),
                List.of(new ApprovalService.GroupSpec("MODULE:auth", "ANY", 1, null, false, false, List.of(7L)),
                        new ApprovalService.GroupSpec("FALLBACK", "ANY", 1, null, true, false, List.of(8L))));
        when(dao.eligibleReviewerIds(1L, List.of(7L, 8L))).thenReturn(java.util.Set.of(7L, 8L));

        assertTrue(service.validatePolicyDraft(1L, request).valid());
    }

    @Test
    void classificationSuccessAndUnknownArePersisted() {
        doReturn(null).when(dao).findReusableClassification(anyLong(), anyLong(), anyInt(), anyString(), anyString(), anyLong(), anyLong());
        when(dao.findPublished(1L)).thenReturn(policy());
        when(chief.requireReady(1L)).thenReturn(ready());
        when(dao.listModules(1L)).thenReturn(List.of(new ApprovalDao.ModuleRow(2L, "auth", "账号", "范围", null, null)));
        when(dao.insertClassification(eq(1L), eq(100L), eq(1), anyString(), eq(3L), eq(ChiefClassificationService.CAPABILITY_VERSION), eq("SUCCESS"),
                anyString(), eq("evidence"), eq(5L), eq(30L))).thenReturn(9L);

        ApprovalService.ClassificationView view = service.recordClassification(1L, 100L, 5L,
                new ApprovalService.ClassificationCommand("SUCCESS", "{\"modules\":[\"auth\"],\"unknown\":false}", "evidence",
                        null, ChiefClassificationService.CAPABILITY_VERSION, 1, 3L, 30L));

        assertEquals(9L, view.id());
        assertEquals(1, view.policyVersion());
    }

    @Test
    void classificationRejectsUnknownStatusAndComputesMissingDigest() {
        doReturn(null).when(dao).findReusableClassification(anyLong(), anyLong(), anyInt(), anyString(), anyString(), anyLong(), anyLong());
        when(dao.findPublished(1L)).thenReturn(policy());
        assertThrows(BizException.class, () -> service.recordClassification(1L, 100L, 5L,
                new ApprovalService.ClassificationCommand("DONE", "{}", null, "d", ChiefClassificationService.CAPABILITY_VERSION, 1, 3L, 30L)));

        when(chief.requireReady(1L)).thenReturn(ready());
        when(dao.listModules(1L)).thenReturn(List.of());
        when(discussions.workitemState(1L, 100L)).thenReturn(new DiscussionDao.WorkitemState(100L, "t", "c",
                "IN_PROGRESS", "doing", "进行中", 3L, 7L, 7L));
        when(dao.insertClassification(eq(1L), eq(100L), eq(1), anyString(), eq(3L), eq(ChiefClassificationService.CAPABILITY_VERSION), eq("UNKNOWN"),
                eq("{\"modules\":[],\"unknown\":true}"), isNull(), eq(5L), eq(30L))).thenReturn(10L);

        ApprovalService.ClassificationView view = service.recordClassification(1L, 100L, 5L,
                new ApprovalService.ClassificationCommand("UNKNOWN", "{\"modules\":[],\"unknown\":true}", null, null, ChiefClassificationService.CAPABILITY_VERSION, 1, 3L, 30L));

        assertEquals(10L, view.id());
        assertEquals(64, view.inputDigest().length());
    }

    @Test
    void latestClassificationReturnsPresentOrNull() {
        when(dao.findPublished(1L)).thenReturn(policy());
        when(dao.findSuccessfulClassification(1L, 100L, 1)).thenReturn(null);
        assertNull(service.latestClassification(1L, 100L));

        when(dao.findSuccessfulClassification(1L, 100L, 1)).thenReturn(classification("SUCCESS", "{}"));
        assertEquals(9L, service.latestClassification(1L, 100L).id());
    }

    @Test
    void openRoundCreatesRoundAndAddsApprovers() {
        when(dao.findPublished(1L)).thenReturn(policy());
        when(chief.requireReady(1L)).thenReturn(ready());
        when(dao.findSuccessfulClassification(1L, 100L, 1)).thenReturn(classification("SUCCESS",
                "{\"modules\":[\"auth\"],\"unknown\":false}"));
        when(dao.findLatestSpec(1L, 100L)).thenReturn(spec());
        when(dao.findLatestRound(1L, 100L)).thenReturn(null);
        when(dao.listGroups(1L)).thenReturn(List.of(
                new ApprovalDao.GroupRow(3L, "MODULE:auth", "ANY", 1, null, false, false),
                new ApprovalDao.GroupRow(4L, "FALLBACK", "ANY", 1, null, true, false)));
        when(dao.memberIds(3L)).thenReturn(List.of(7L));
        when(dao.nextRoundNo(1L, 100L)).thenReturn(1);
        when(dao.insertRound(1L, 100L, 5L, 1, 1, "PENDING", 5L, "[\"MODULE:auth\"]")).thenReturn(20L);
        when(dao.findRound(20L)).thenReturn(new ApprovalDao.RoundRow(20L, 1L, 100L, 5L, 1, 1, "PENDING", 5L, "[\"MODULE:auth\"]"));
        when(dao.listVotes(20L)).thenReturn(List.of());
        when(dao.findActiveGrant(1L, 100L)).thenReturn(null);

        Map<String, Object> view = service.openRound(1L, 100L, 5L);

        assertEquals(20L, view.get("id"));
        verify(discussions).ensure(1L, 100L, 5L);
        verify(discussions).addApprover(1L, 100L, 7L);
        verify(discussions).appendSystemEvent(1L, 100L, 5L, "approval.round.opened");
    }

    @Test
    void openRoundReusesExistingPendingRound() {
        when(dao.findPublished(1L)).thenReturn(policy());
        when(chief.requireReady(1L)).thenReturn(ready());
        when(dao.findSuccessfulClassification(1L, 100L, 1)).thenReturn(classification("SUCCESS",
                "{\"modules\":[\"auth\"],\"unknown\":false}"));
        when(dao.findLatestSpec(1L, 100L)).thenReturn(spec());
        when(dao.findLatestRound(1L, 100L)).thenReturn(
                new ApprovalDao.RoundRow(20L, 1L, 100L, 5L, 1, 1, "PENDING", 5L, "[\"MODULE:auth\"]"));
        when(dao.listGroups(1L)).thenReturn(List.of(
                new ApprovalDao.GroupRow(3L, "MODULE:auth", "ANY", 1, null, false, false)));
        when(dao.listVotes(20L)).thenReturn(List.of());
        when(dao.findActiveGrant(1L, 100L)).thenReturn(null);

        assertEquals(20L, service.openRound(1L, 100L, 5L).get("id"));
        verify(dao, never()).insertRound(anyLong(), anyLong(), anyLong(), anyInt(), anyInt(), anyString(), anyLong());
    }

    @Test
    void openRoundForUnknownScopeAddsFallbackGroup() {
        when(dao.findPublished(1L)).thenReturn(policy());
        when(chief.requireReady(1L)).thenReturn(ready());
        when(dao.findSuccessfulClassification(1L, 100L, 1)).thenReturn(classification("UNKNOWN",
                "{\"modules\":[],\"unknown\":true}"));
        when(dao.findLatestSpec(1L, 100L)).thenReturn(spec());
        when(dao.findLatestRound(1L, 100L)).thenReturn(null);
        when(dao.listGroups(1L)).thenReturn(List.of(
                new ApprovalDao.GroupRow(3L, "MODULE:auth", "ANY", 1, null, false, false),
                new ApprovalDao.GroupRow(4L, "FALLBACK", "ANY", 1, null, true, false)));
        when(dao.memberIds(4L)).thenReturn(List.of(8L));
        when(dao.nextRoundNo(1L, 100L)).thenReturn(1);
        when(dao.insertRound(1L, 100L, 5L, 1, 1, "PENDING", 5L, "[\"FALLBACK\"]")).thenReturn(21L);
        when(dao.findRound(21L)).thenReturn(new ApprovalDao.RoundRow(21L, 1L, 100L, 5L, 1, 1, "PENDING", 5L, "[\"FALLBACK\"]"));
        when(dao.listVotes(21L)).thenReturn(List.of());
        when(dao.findActiveGrant(1L, 100L)).thenReturn(null);

        service.openRound(1L, 100L, 5L);

        verify(discussions).addApprover(1L, 100L, 8L);
        verify(discussions, never()).addApprover(1L, 100L, 7L);
    }

    @Test
    void openRoundRejectsMissingSpecOrClassification() {
        when(dao.findPublished(1L)).thenReturn(policy());
        when(chief.requireReady(1L)).thenReturn(ready());
        when(dao.findSuccessfulClassification(1L, 100L, 1)).thenReturn(null);
        assertThrows(BizException.class, () -> service.openRound(1L, 100L, 5L));

        when(dao.findSuccessfulClassification(1L, 100L, 1)).thenReturn(classification("SUCCESS",
                "{\"modules\":[\"auth\"],\"unknown\":false}"));
        when(dao.findLatestSpec(1L, 100L)).thenReturn(null);
        assertThrows(BizException.class, () -> service.openRound(1L, 100L, 5L));
    }

    @Test
    void voteRejectsClosedRoundUnknownGroupAndInvalidDecision() {
        when(dao.findRound(10L)).thenReturn(new ApprovalDao.RoundRow(10L, 1L, 100L, 5L, 1, 1, "APPROVED", 99L, "[\"MODULE:auth\"]"));
        assertThrows(BizException.class, () -> service.vote(1L, 10L, 7L,
                new ApprovalService.VoteCommand("MODULE:auth", "APPROVE", null)));

        when(dao.findRound(10L)).thenReturn(null);
        assertThrows(BizException.class, () -> service.vote(1L, 10L, 7L,
                new ApprovalService.VoteCommand("MODULE:auth", "APPROVE", null)));

        when(dao.findRound(10L)).thenReturn(new ApprovalDao.RoundRow(10L, 1L, 100L, 5L, 1, 1, "PENDING", 99L, "[\"MODULE:auth\"]"));
        when(dao.findPolicyByVersion(1L, 1)).thenReturn(policy());
        when(dao.listGroups(1L)).thenReturn(List.of(
                new ApprovalDao.GroupRow(3L, "MODULE:auth", "ANY", 1, null, false, false)));
        when(dao.memberIds(3L)).thenReturn(List.of(7L));
        when(dao.findSpec(5L)).thenReturn(spec());

        assertThrows(BizException.class, () -> service.vote(1L, 10L, 7L,
                new ApprovalService.VoteCommand("MODULE:other", "APPROVE", null)));
        assertThrows(BizException.class, () -> service.vote(1L, 10L, 7L,
                new ApprovalService.VoteCommand("MODULE:auth", "MAYBE", null)));
    }

    @Test
    void duplicateVoteIsRejected() {
        when(dao.findRound(10L)).thenReturn(new ApprovalDao.RoundRow(10L, 1L, 100L, 5L, 1, 1, "PENDING", 99L, "[\"MODULE:auth\"]"));
        when(dao.findPolicyByVersion(1L, 1)).thenReturn(policy());
        when(dao.listGroups(1L)).thenReturn(List.of(
                new ApprovalDao.GroupRow(3L, "MODULE:auth", "ANY", 1, null, false, false)));
        when(dao.memberIds(3L)).thenReturn(List.of(7L));
        when(dao.findSpec(5L)).thenReturn(spec());
        doThrow(new DuplicateKeyException("dup")).when(dao).insertVote(anyLong(), anyString(), anyLong(), anyString(), any(), anyLong());

        assertThrows(BizException.class, () -> service.vote(1L, 10L, 7L,
                new ApprovalService.VoteCommand("MODULE:auth", "APPROVE", null)));
    }

    @Test
    void revokeGrantValidatesAndRefreshesOverview() {
        when(dao.findGrant(50L)).thenReturn(null);
        assertThrows(BizException.class, () -> service.revokeGrant(1L, 50L, 5L, "stop"));

        when(dao.findGrant(50L)).thenReturn(new ApprovalDao.GrantRow(50L, 1L, 100L, 10L, 5L, 1, "d",
                new Timestamp(System.currentTimeMillis() + 60_000), "ACTIVE", null));
        when(dao.revokeGrant(1L, 50L, "stop")).thenReturn(1);
        when(dao.findPublished(1L)).thenReturn(policy());
        when(dao.listModules(1L)).thenReturn(List.of());
        when(dao.listGroups(1L)).thenReturn(List.of());
        when(chief.inspect(1L)).thenReturn(ready());
        when(dao.findLatestRound(1L, 100L)).thenReturn(null);
        when(dao.findSuccessfulClassification(1L, 100L, 1)).thenReturn(null);
        when(dao.findLatestSpec(1L, 100L)).thenReturn(null);
        when(dao.findActiveGrant(1L, 100L)).thenReturn(null);
        when(discussions.findByWorkitemOrNull(1L, 100L)).thenReturn(null);

        assertNotNull(service.revokeGrant(1L, 50L, 5L, "stop").get("policy"));
        verify(discussions).appendSystemEvent(1L, 100L, 5L, "approval.grant.revoked");
    }

    @Test
    void overviewIncludesRoundGrantSpecAndDiscussion() {
        when(dao.findPublished(1L)).thenReturn(policy());
        when(dao.listModules(1L)).thenReturn(List.of());
        when(dao.listGroups(1L)).thenReturn(List.of(
                new ApprovalDao.GroupRow(3L, "MODULE:auth", "ANY", 1, null, false, false)));
        when(dao.memberIds(3L)).thenReturn(List.of(7L));
        when(chief.inspect(1L)).thenReturn(ready());
        when(dao.findLatestRound(1L, 100L)).thenReturn(
                new ApprovalDao.RoundRow(20L, 1L, 100L, 5L, 1, 1, "PENDING", 5L, "[\"MODULE:auth\"]"));
        when(dao.listVotes(20L)).thenReturn(List.of(
                new ApprovalDao.VoteRow(1L, 20L, "MODULE:auth", 7L, "APPROVE", null, NOW)));
        when(dao.findLatestClassification(1L, 100L, 1)).thenReturn(classification("SUCCESS",
                "{\"modules\":[\"auth\"],\"unknown\":false}"));
        when(dao.findLatestSpec(1L, 100L)).thenReturn(spec());
        when(dao.findActiveGrant(1L, 100L)).thenReturn(new ApprovalDao.GrantRow(50L, 1L, 100L, 20L, 5L, 1, "digest",
                new Timestamp(System.currentTimeMillis() + 60_000), "ACTIVE", null));
        when(discussions.findByWorkitemOrNull(1L, 100L)).thenReturn(
                new DiscussionDao.DiscussionRow(10L, 1L, 100L, "key-a", "OPEN", 1L, null, null, 5L, NOW));

        Map<String, Object> overview = service.overview(1L, 100L);

        assertEquals("key-a", overview.get("discussionKey"));
        assertNotNull(overview.get("round"));
        assertNotNull(overview.get("grant"));
        assertNotNull(overview.get("spec"));
        assertNotNull(overview.get("classification"));
    }

    @Test
    void deliveryAuthorizationUsesLiveGrant() {
        when(dao.findPublished(1L)).thenReturn(policy());
        when(chief.inspect(1L)).thenReturn(ready());
        when(dao.findActiveGrant(1L, 100L)).thenReturn(null);
        assertEquals("APPROVAL_MISSING", service.authorizeDelivery(1L, 100L).reason());
        assertTrue(service.authorizeDelivery(1L, null).allowed());
    }

    @Test
    void parseModulesHandlesMissingKeysAndNonArrays() {
        assertThrows(BizException.class, () -> service.parseModules("{\"modules\":[{\"name\":\"x\"},{\"moduleKey\":\" \"}],\"unknown\":false}"));
        assertThrows(BizException.class, () -> service.parseModules("{\"modules\":\"auth\",\"unknown\":false}"));
        assertThrows(BizException.class, () -> service.parseModules("{}"));
    }

    @Test
    void policyRequiredForClassificationAndSpec() {
        when(dao.findPublished(1L)).thenReturn(null);
        assertThrows(BizException.class, () -> service.recordClassification(1L, 100L, 5L,
                new ApprovalService.ClassificationCommand("FAILED", "{}", null, "d", "v1")));
        assertThrows(BizException.class, () -> service.freezeExecutionSpec(1L, 100L, 5L));
        assertThrows(BizException.class, () -> service.openRound(1L, 100L, 5L));
    }

    @Test
    void authorizeDeniesTerminalMissingAndReadOnlyDiscussion() {
        when(dao.findPublished(1L)).thenReturn(policy());
        when(chief.inspect(1L)).thenReturn(ready());
        when(discussions.workitemState(1L, 100L)).thenReturn(new DiscussionDao.WorkitemState(100L, "t", "c",
                "DONE", "done", "已完成", 3L, 7L, 7L));
        assertEquals("WORKITEM_TERMINAL", service.authorizeDelivery(1L, 100L).reason());

        when(discussions.workitemState(1L, 100L)).thenReturn(null);
        assertEquals("WORKITEM_NOT_FOUND", service.authorizeDelivery(1L, 100L).reason());

        when(discussions.workitemState(1L, 100L)).thenReturn(new DiscussionDao.WorkitemState(100L, "t", "c",
                "IN_PROGRESS", "doing", "进行中", 3L, 7L, 7L));
        DiscussionDao.DiscussionRow readOnly = new DiscussionDao.DiscussionRow(10L, 1L, 100L, "key", "READ_ONLY",
                2L, "WORKITEM_DELIVERED", NOW, 5L, NOW);
        when(discussions.findByWorkitemOrNull(1L, 100L)).thenReturn(readOnly);
        when(discussions.refreshLifecycle(readOnly)).thenReturn(readOnly);
        assertEquals("DISCUSSION_READ_ONLY", service.authorizeDelivery(1L, 100L).reason());
    }

    @Test
    void classificationAllowsSuccessfulEmptyModulesAndRejectsMismatchedDigest() {
        doReturn(null).when(dao).findReusableClassification(anyLong(), anyLong(), anyInt(), anyString(), anyString(), anyLong(), anyLong());
        when(dao.findPublished(1L)).thenReturn(policy());
        when(chief.requireReady(1L)).thenReturn(ready());
        when(dao.listModules(1L)).thenReturn(List.of(new ApprovalDao.ModuleRow(2L, "auth", "账号", "范围", null, null)));
        when(dao.insertClassification(anyLong(), eq(100L), eq(1), anyString(), eq(3L), eq(ChiefClassificationService.CAPABILITY_VERSION), eq("SUCCESS"),
                anyString(), any(), anyLong(), eq(30L))).thenReturn(11L);

        // §4.2: a successful classification that names no module still routes to the fallback group.
        ApprovalService.ClassificationView view = service.recordClassification(1L, 100L, 5L,
                new ApprovalService.ClassificationCommand("SUCCESS", "{\"modules\":[],\"unknown\":false}", null, null, ChiefClassificationService.CAPABILITY_VERSION, 1, 3L, 30L));
        assertEquals(11L, view.id());
        assertEquals("SUCCESS", view.status());
        assertThrows(BizException.class, () -> service.recordClassification(1L, 100L, 5L,
                new ApprovalService.ClassificationCommand("SUCCESS", "{\"modules\":[\"auth\"],\"unknown\":false}", null,
                        "wrong-digest", ChiefClassificationService.CAPABILITY_VERSION, 1, 3L, 30L)));
    }

    @Test
    void freezeSnapshotsCommentsDocumentsAndClarification() {
        when(dao.findPublished(1L)).thenReturn(policy());
        when(discussions.workitemState(1L, 100L)).thenReturn(new DiscussionDao.WorkitemState(100L, "t", "c",
                "IN_PROGRESS", "doing", "进行中", 3L, 7L, 7L));
        when(dao.findClarificationMd(1L, 100L)).thenReturn("澄清");
        when(dao.listWorkitemComments(1L, 100L)).thenReturn(List.of(
                new ApprovalDao.CommentRow(1L, "HUMAN", 7L, "评论")));
        when(dao.listRequirementDocuments(1L, 100L)).thenReturn(List.of(
                new ApprovalDao.DocumentRow(2L, "prd.md", "oss://prd", 12L)));
        when(dao.listDiscussionAttachments(1L, 100L)).thenReturn(List.of(
                new ApprovalDao.AttachmentRow(1L, "[3]")));
        String inputDigest = service.buildExecutionInput(1L, 100L, 1).inputDigest();
        when(dao.findSuccessfulClassification(1L, 100L, 1)).thenReturn(new ApprovalDao.ClassificationRow(
                9L, 1L, 100L, 1, inputDigest, 3L, ChiefClassificationService.CAPABILITY_VERSION, "SUCCESS", "{\"modules\":[\"auth\"],\"unknown\":false}", "{}", NOW, 30L));
        when(dao.findLatestSpec(1L, 100L)).thenReturn(null);
        when(dao.nextSpecNo(1L, 100L)).thenReturn(1);
        when(dao.insertSpec(eq(1L), eq(100L), eq(1), anyString(), contains("\"clarificationMd\":\"澄清\""), eq(5L)))
                .thenReturn(5L);
        when(dao.findSpec(5L)).thenReturn(new ApprovalDao.SpecRow(5L, 1L, 100L, 1, "digest", "{}", "FROZEN", 5L, NOW));

        assertEquals(5L, service.freezeExecutionSpec(1L, 100L, 5L).id());
        verify(dao).insertSpec(eq(1L), eq(100L), eq(1), anyString(), contains("requirementDocumentsJson"), eq(5L));
    }

    @Test
    void openRoundRejectsSpecWithoutClassificationBinding() {
        when(dao.findPublished(1L)).thenReturn(policy());
        when(chief.requireReady(1L)).thenReturn(ready());
        when(dao.findSuccessfulClassification(1L, 100L, 1)).thenReturn(classification("SUCCESS",
                "{\"modules\":[\"auth\"],\"unknown\":false}"));
        when(dao.findLatestSpec(1L, 100L)).thenReturn(new ApprovalDao.SpecRow(5L, 1L, 100L, 1, "digest",
                "{\"title\":\"t\"}", "FROZEN", 99L, NOW));

        assertThrows(BizException.class, () -> service.openRound(1L, 100L, 5L));
    }

    @Test
    void configuredAssignmentOperatorCanApproveTheCurrentFrozenRound() {
        when(dao.workitemAssignment(1L, 100L)).thenReturn(
                new ApprovalDao.WorkitemAssignment(100L, "AGENT", 3L, 7L, 3L, 300L));
        when(dao.findRound(10L)).thenReturn(new ApprovalDao.RoundRow(10L, 1L, 100L, 5L, 1, 1, "PENDING", 99L, "[\"MODULE:auth\"]"));
        when(dao.findPolicyByVersion(1L, 1)).thenReturn(policy());
        when(dao.listGroups(1L)).thenReturn(List.of(
                new ApprovalDao.GroupRow(3L, "MODULE:auth", "ANY", 1, null, false, false)));
        when(dao.memberIds(3L)).thenReturn(List.of(7L));
        when(discussions.workitemState(1L, 100L)).thenReturn(new DiscussionDao.WorkitemState(100L, "t", "c",
                "IN_PROGRESS", "doing", "进行中", 3L, 3L, 7L));
        fixtureInputDigest = service.buildExecutionInput(1L, 100L, 1).inputDigest();
        fixtureConfigDigest = service.buildExecutionConfig(1L, 100L).digest();
        when(dao.findSuccessfulClassification(1L, 100L, 1)).thenReturn(
                classification("SUCCESS", "{\"modules\":[\"auth\"],\"unknown\":false}"));
        when(dao.findSpec(5L)).thenReturn(spec());
        when(dao.findLatestSpec(1L, 100L)).thenReturn(spec());
        when(dao.listVotes(10L)).thenReturn(List.of(
                new ApprovalDao.VoteRow(1L, 10L, "MODULE:auth", 7L, "APPROVE", null, NOW)));
        when(dao.updateRoundStatusIfPending(10L, "APPROVED")).thenReturn(1);

        service.vote(1L, 10L, 7L, new ApprovalService.VoteCommand("MODULE:auth", "APPROVE", null));

        verify(dao).insertGrant(eq(1L), eq(100L), eq(10L), eq(5L), eq(1), eq("digest"), any(Timestamp.class));
    }

    @Test
    void lostConditionalCloseDoesNotGrantOrEmit() {
        when(dao.findRound(10L)).thenReturn(new ApprovalDao.RoundRow(10L, 1L, 100L, 5L, 1, 1, "PENDING", 99L, "[\"MODULE:auth\"]"));
        when(dao.findPolicyByVersion(1L, 1)).thenReturn(policy());
        when(dao.listGroups(1L)).thenReturn(List.of(
                new ApprovalDao.GroupRow(3L, "MODULE:auth", "ANY", 1, null, false, false)));
        when(dao.memberIds(3L)).thenReturn(List.of(7L));
        when(dao.findSpec(5L)).thenReturn(spec());
        when(dao.listVotes(10L)).thenReturn(List.of(
                new ApprovalDao.VoteRow(1L, 10L, "MODULE:auth", 7L, "APPROVE", null, NOW)));
        when(dao.updateRoundStatusIfPending(10L, "APPROVED")).thenReturn(0);
        when(dao.findActiveGrant(1L, 100L)).thenReturn(null);

        service.vote(1L, 10L, 7L, new ApprovalService.VoteCommand("MODULE:auth", "APPROVE", null));

        verify(dao, never()).insertGrant(anyLong(), anyLong(), anyLong(), anyLong(), anyInt(), anyString(), any());
    }

    @Test
    void concurrentGrantInsertIsIgnored() {
        when(dao.findRound(10L)).thenReturn(new ApprovalDao.RoundRow(10L, 1L, 100L, 5L, 1, 1, "PENDING", 99L, "[\"MODULE:auth\"]"));
        when(dao.findPolicyByVersion(1L, 1)).thenReturn(policy());
        when(dao.listGroups(1L)).thenReturn(List.of(
                new ApprovalDao.GroupRow(3L, "MODULE:auth", "ANY", 1, null, false, false)));
        when(dao.memberIds(3L)).thenReturn(List.of(7L));
        when(dao.findSpec(5L)).thenReturn(spec());
        when(dao.listVotes(10L)).thenReturn(List.of(
                new ApprovalDao.VoteRow(1L, 10L, "MODULE:auth", 7L, "APPROVE", null, NOW)));
        when(dao.updateRoundStatusIfPending(10L, "APPROVED")).thenReturn(1);
        doThrow(new DuplicateKeyException("grant exists")).when(dao)
                .insertGrant(anyLong(), anyLong(), anyLong(), anyLong(), anyInt(), anyString(), any());
        when(dao.findActiveGrant(1L, 100L)).thenReturn(null);

        assertDoesNotThrow(() -> service.vote(1L, 10L, 7L,
                new ApprovalService.VoteCommand("MODULE:auth", "APPROVE", null)));
    }

    @Test
    void revokeRejectsInactiveGrant() {
        when(dao.findGrant(50L)).thenReturn(new ApprovalDao.GrantRow(50L, 1L, 100L, 10L, 5L, 1, "d",
                new Timestamp(System.currentTimeMillis() + 60_000), "REVOKED", "manual"));
        assertThrows(BizException.class, () -> service.revokeGrant(1L, 50L, 5L, "again"));
    }

    @Test
    void overviewWithoutPublishedPolicyStillShowsRoundHistory() {
        when(dao.findPublished(1L)).thenReturn(null);
        when(dao.findLatestRound(1L, 100L)).thenReturn(
                new ApprovalDao.RoundRow(20L, 1L, 100L, 5L, 9, 1, "APPROVED", 5L, "[\"MODULE:auth\"]"));
        when(dao.findPolicyByVersion(1L, 9)).thenReturn(null);
        when(dao.listVotes(20L)).thenReturn(List.of());
        when(dao.findActiveGrant(1L, 100L)).thenReturn(null);
        when(chief.inspect(1L)).thenReturn(ready());
        when(discussions.findByWorkitemOrNull(1L, 100L)).thenReturn(null);

        Map<String, Object> overview = service.overview(1L, 100L);

        assertNull(overview.get("policy"));
        assertNotNull(overview.get("round"));
    }
}
