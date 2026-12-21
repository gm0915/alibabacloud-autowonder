package com.aliyun.autowonder.approval;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.sql.Timestamp;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ApprovalServiceTest {

    private final ApprovalDao dao = mock(ApprovalDao.class);
    private final DiscussionService discussions = mock(DiscussionService.class);
    private final ChiefReadinessService chief = mock(ChiefReadinessService.class);
    private final ApprovalService service = new ApprovalService(dao, discussions, chief, new ObjectMapper());

    private static final Timestamp NOW = new Timestamp(1_700_000_000_000L);

    private static ApprovalDao.PolicyRow policy(int version) {
        return new ApprovalDao.PolicyRow(1L, 1L, version, "PUBLISHED", null, 99L, NOW);
    }

    private static ApprovalService.ModuleSpec module(String key) {
        return new ApprovalService.ModuleSpec(key, key, "范围", null, null);
    }

    private static ApprovalService.GroupSpec group(String key, String rule, int threshold, Long required,
            boolean fallback, List<Long> members) {
        return new ApprovalService.GroupSpec(key, rule, threshold, required, fallback, false, members);
    }

    private static ApprovalService.PublishPolicyRequest validRequest() {
        return new ApprovalService.PublishPolicyRequest("init",
                List.of(module("auth")),
                List.of(group("MODULE:auth", "ANY", 1, null, false, List.of(7L)),
                        group("FALLBACK", "ANY", 1, null, true, List.of(8L))));
    }

    private static ChiefReadinessService.Readiness ready() {
        return new ChiefReadinessService.Readiness(true, 3L, 4L, null, 30L);
    }

    @Test
    void policyValidationRejectsIncompleteConfiguration() {
        assertThrows(BizException.class, () -> service.validatePolicy(null));
        assertThrows(BizException.class, () -> service.validatePolicy(
                new ApprovalService.PublishPolicyRequest("x", List.of(), List.of())));
        assertThrows(BizException.class, () -> service.validatePolicy(
                new ApprovalService.PublishPolicyRequest("x", List.of(module("auth")), List.of())));
        assertThrows(BizException.class, () -> service.validatePolicy(
                new ApprovalService.PublishPolicyRequest("x", List.of(module("auth"), module("auth")),
                        List.of(group("FALLBACK", "ANY", 1, null, true, List.of(7L))))));
        assertThrows(BizException.class, () -> service.validatePolicy(
                new ApprovalService.PublishPolicyRequest("x", List.of(module("auth")),
                        List.of(group("FALLBACK", "ANY", 1, null, true, List.of())))));
        assertThrows(BizException.class, () -> service.validatePolicy(
                new ApprovalService.PublishPolicyRequest("x", List.of(module("auth")),
                        List.of(group("FALLBACK", "N_OF_M", 3, null, true, List.of(7L))))));
        assertThrows(BizException.class, () -> service.validatePolicy(
                new ApprovalService.PublishPolicyRequest("x", List.of(module("auth")),
                        List.of(group("FALLBACK", "ANY", 1, 9L, true, List.of(7L))))));
        assertThrows(BizException.class, () -> service.validatePolicy(
                new ApprovalService.PublishPolicyRequest("x", List.of(module("auth")),
                        List.of(group("MODULE:auth", "ANY", 1, null, false, List.of(7L))))));
        assertDoesNotThrow(() -> service.validatePolicy(validRequest()));
    }

    @Test
    void ungovernedPreflightAllowsOldEntryAndChangedConfigurationInvalidatesOnlyItsApprovals() {
        var preflight = service.executionPreflight(1L, 2L);
        assertFalse(preflight.enabled());
        assertTrue(preflight.allowed());
        assertNull(preflight.reason());
        verify(chief, never()).inspect(anyLong());

        service.executionConfigurationChanged(1L, 2L);

        verify(dao).invalidateGrants(1L, 2L, "EXECUTION_CONFIG_CHANGED");
        verify(dao).cancelPendingRounds(1L, 2L, "CANCELED");
    }

    @Test
    void approvedCurrentInputCannotBeUsedToStartADifferentTarget() {
        var partial = spy(service);
        doReturn(new ApprovalService.ExecutionPreflight(true, true, null, "discussion"))
                .when(partial).executionPreflight(1L, 2L);
        when(dao.workitemAssignment(1L, 2L)).thenReturn(new ApprovalDao.WorkitemAssignment(2L, "AGENT", 3L, 99L, 4L, null));
        assertTrue(partial.executionPreflight(1L, 2L, 3L, 4L).allowed());
        assertEquals("EXECUTION_CONFIG_CHANGED", partial.executionPreflight(1L, 2L, 9L, 4L).reason());
        assertEquals("EXECUTION_CONFIG_CHANGED", partial.executionPreflight(1L, 2L, 3L, 8L).reason());
        verify(dao, never()).insertGrant(anyLong(), anyLong(), anyLong(), anyLong(), anyInt(), anyString(), any());
    }

    @Test
    void recoveryMustMatchTheApprovedAgentVersionAndFrozenWorkflowSemantics() throws Exception {
        var partial = spy(service);
        doReturn(new ApprovalService.ExecutionPreflight(true, true, null, "discussion"))
                .when(partial).executionPreflight(1L, 100L, 3L, 3L);
        String approvedConfig = service.buildExecutionConfig(1L, 100L).configJson();
        when(dao.findLatestSpec(1L, 100L)).thenReturn(new ApprovalDao.SpecRow(5L, 1L, 100L, 1, "spec",
                new ObjectMapper().writeValueAsString(Map.of("executionConfig", approvedConfig)), "FROZEN", 99L, NOW));
        var equivalentWorkflow = Map.<String, Object>of("steps", List.of());
        assertTrue(partial.recoveryExecutionPreflight(1, 100, 3L, 3L, 30L, equivalentWorkflow).allowed());
        assertEquals("EXECUTION_CONFIG_CHANGED",
                partial.recoveryExecutionPreflight(1, 100, 3L, 3L, 29L, equivalentWorkflow).reason());
        var olderWorkflow = Map.<String, Object>of("steps", List.of(Map.of("id", "old-step", "instruction", "old scope")));
        assertEquals("EXECUTION_CONFIG_CHANGED",
                partial.recoveryExecutionPreflight(1, 100, 3L, 3L, 30L, olderWorkflow).reason());
        verify(dao, never()).bindDispatch(anyLong(), anyLong(), anyLong(), anyString());
        verify(dao, never()).invalidateGrants(anyLong(), anyLong(), anyString());
    }

    @Test
    void publishRequiresReadyChief() {
        when(chief.requireReady(1L)).thenThrow(new BizException(ErrorCode.CONFLICT));
        assertThrows(BizException.class, () -> service.publish(1L, 5L, validRequest()));
        verify(dao, never()).insertPolicy(anyLong(), anyInt(), anyString(), anyString(), anyLong());
    }

    @Test
    void publishCreatesVersionAndInvalidatesUnshippedApprovals() {
        when(chief.requireReady(1L)).thenReturn(ready());
        when(dao.maxVersion(1L)).thenReturn(0);
        when(dao.insertPolicy(eq(1L), eq(1), eq("PUBLISHED"), eq("init"), eq(5L))).thenReturn(1L);
        when(dao.insertModule(eq(1L), eq("auth"), anyString(), anyString(), any(), any())).thenReturn(2L);
        when(dao.insertGroup(eq(1L), anyString(), anyString(), anyInt(), any(), anyBoolean(), anyBoolean()))
                .thenReturn(3L);
        when(dao.findPolicy(1L)).thenReturn(policy(1));
        when(dao.listModules(1L)).thenReturn(List.of());
        when(dao.listGroups(1L)).thenReturn(List.of());
        when(chief.inspect(1L)).thenReturn(ready());

        ApprovalService.PolicyView view = service.publish(1L, 5L, validRequest());

        assertEquals(1, view.version());
        verify(dao).invalidateAllActiveGrants(1L, "POLICY_CHANGED");
        verify(dao).cancelAllPendingRounds(1L);
        verify(dao, times(2)).insertGroupMember(anyLong(), anyLong());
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
        lenient().when(dao.lockPublished(anyLong())).thenAnswer(call -> dao.findPublished(call.getArgument(0)));
        lenient().when(dao.lockRound(anyLong())).thenAnswer(call -> dao.findRound(call.getArgument(0)));
        lenient().when(dao.findBoundGrantId(anyLong())).thenReturn(null);
        lenient().when(chief.requireReady(1L)).thenReturn(ready());
        lenient().when(chief.inspect(1L)).thenReturn(ready());
        lenient().when(dao.findRound(10L)).thenReturn(new ApprovalDao.RoundRow(10L, 1L, 100L, 5L, 1, 1,
                "APPROVED", 99L, "[\"MODULE:auth\"]"));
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
        lenient().when(dao.stepBudget(1L, 300L)).thenReturn(new ApprovalDao.StepBudget(300L, 3L, 2));
        lenient().when(dao.dispatchExecutionConfig(1L, 900L)).thenReturn(
                new ApprovalDao.DispatchExecutionConfig(900L, 3L, 30L, 300L, 4L));
        lenient().when(dao.executorRef(1L, 4L)).thenReturn(
                new ApprovalDao.ExecutorRef(4L, "managed", 9L, "qoder", 1));
    }

    private ApprovalDao.SpecRow boundSpec(String digest) {
        ApprovalService.ExecutionConfig config = service.buildExecutionConfig(1L, 100L);
        Map<String, Object> payload = Map.of("inputDigest", digest, "executionConfigDigest", config.digest(),
                "executionAssigneeType", "AGENT", "executionAssigneeRef", 3, "sdlcId", 3,
                "classificationId", 9, "classificationDigest", digest, "chiefAgentId", 3,
                "chiefAgentVersionId", 30, "classificationCapabilityVersion", ChiefClassificationService.CAPABILITY_VERSION);
        var classification = new ApprovalDao.ClassificationRow(9L, 1L, 100L, 1, digest, 3L, ChiefClassificationService.CAPABILITY_VERSION, "SUCCESS",
                "{\"modules\":[\"auth\"],\"unknown\":false}", "{}", NOW, 30L);
        when(dao.findClassification(9L)).thenReturn(classification);
        when(dao.findReusableClassification(1, 100, 1, digest, ChiefClassificationService.CAPABILITY_VERSION, 3, 30)).thenReturn(classification);
        when(dao.listGroups(1L)).thenReturn(List.of(
                new ApprovalDao.GroupRow(3L, "MODULE:auth", "ANY", 1, null, false, false)));
        when(dao.memberIds(3L)).thenReturn(List.of(7L));
        when(dao.listVotes(10L)).thenReturn(List.of(
                new ApprovalDao.VoteRow(1L, 10L, "MODULE:auth", 7L, "APPROVE", null, NOW)));
        try {
            return new ApprovalDao.SpecRow(5L, 1L, 100L, 1, "d1",
                    new ObjectMapper().writeValueAsString(payload), "FROZEN", 99L, NOW);
        } catch (Exception invalid) { throw new AssertionError(invalid); }
    }

    @Test
    void dispatchWithoutPublishedPolicyIsAllowed() {
        when(dao.findPublished(1L)).thenReturn(null);
        assertTrue(service.authorizeDispatch(1L, 100L, 900L).allowed());
        verify(dao, never()).bindDispatch(anyLong(), anyLong(), anyLong(), anyString());
    }

    @Test
    void dispatchWithoutWorkitemIsAllowed() {
        assertTrue(service.authorizeDispatch(1L, null, 900L).allowed());
    }

    @Test
    void dispatchBlockedWithoutActiveGrant() {
        when(dao.findPublished(1L)).thenReturn(policy(1));
        when(chief.inspect(1L)).thenReturn(ready());
        when(dao.findActiveGrant(1L, 100L)).thenReturn(null);

        ApprovalService.DispatchDecision decision = service.authorizeDispatch(1L, 100L, 900L);

        assertFalse(decision.allowed());
        assertEquals("APPROVAL_MISSING", decision.reason());
    }

    @Test
    void dispatchBlockedWhenChiefIsNotReady() {
        when(dao.findPublished(1L)).thenReturn(policy(1));
        when(chief.inspect(1L)).thenReturn(new ChiefReadinessService.Readiness(false, null, null, "CONFIGURATION_REQUIRED"));

        assertEquals("CHIEF_NOT_READY", service.authorizeDispatch(1L, 100L, 900L).reason());
    }

    @Test
    void dispatchBlockedWhenPolicyAdvancedOrSpecChanged() {
        when(dao.findPublished(1L)).thenReturn(policy(2));
        when(chief.inspect(1L)).thenReturn(ready());
        when(dao.findActiveGrant(1L, 100L)).thenReturn(new ApprovalDao.GrantRow(50L, 1L, 100L, 10L, 5L, 1,
                "d1", new Timestamp(System.currentTimeMillis() + 60_000), "ACTIVE", null));
        assertEquals("POLICY_CHANGED", service.authorizeDispatch(1L, 100L, 900L).reason());

        when(dao.findPublished(1L)).thenReturn(policy(1));
        when(dao.findLatestSpec(1L, 100L)).thenReturn(new ApprovalDao.SpecRow(5L, 1L, 100L, 1, "d2", "{}",
                "FROZEN", 99L, NOW));
        assertEquals("SPEC_CHANGED", service.authorizeDispatch(1L, 100L, 900L).reason());
    }

    @Test
    void dispatchBindsGrantWhenAllChecksPass() {
        when(dao.findPublished(1L)).thenReturn(policy(1));
        when(chief.inspect(1L)).thenReturn(ready());
        when(dao.findActiveGrant(1L, 100L)).thenReturn(new ApprovalDao.GrantRow(50L, 1L, 100L, 10L, 5L, 1,
                "d1", new Timestamp(System.currentTimeMillis() + 60_000), "ACTIVE", null));
        String inputDigest = service.buildExecutionInput(1L, 100L, 1).inputDigest();
        ApprovalDao.SpecRow spec = boundSpec(inputDigest);
        when(dao.findLatestSpec(1L, 100L)).thenReturn(spec);

        ApprovalService.DispatchDecision decision = service.authorizeDispatch(1L, 100L, 900L);
        assertTrue(decision.allowed(), decision.reason());
        verify(dao).bindDispatch(1L, 900L, 50L, "d1");
    }

    private ApprovalDao.SpecRow approvalWithComments() throws Exception {
        when(dao.listWorkitemComments(1, 100)).thenReturn(List.of(
                new ApprovalDao.CommentRow(10, "HUMAN", 77L, "approved scope")));
        var input = service.buildExecutionInput(1, 100, 1);
        var original = boundSpec(input.inputDigest());
        var payload = (com.fasterxml.jackson.databind.node.ObjectNode) new ObjectMapper().readTree(original.payloadJson());
        payload.put("commentsJson", input.commentsJson());
        payload.put("commentsMd", input.commentsMd());
        payload.put("executionConfig", service.buildExecutionConfig(1, 100).configJson());
        var spec = new ApprovalDao.SpecRow(original.id(), 1, 100, 1, original.contentDigest(),
                payload.toString(), "FROZEN", 99L, NOW);
        when(dao.findPublished(1)).thenReturn(policy(1));
        when(dao.findActiveGrant(1, 100)).thenReturn(new ApprovalDao.GrantRow(50, 1, 100, 10, 5, 1,
                "d1", new Timestamp(System.currentTimeMillis() + 60_000), "ACTIVE", null));
        when(dao.findSpec(5)).thenReturn(spec);
        when(dao.findLatestSpec(1, 100)).thenReturn(spec);
        when(dao.findLatestRound(1, 100)).thenReturn(new ApprovalDao.RoundRow(10, 1, 100, 5, 1, 1,
                "APPROVED", 99L, "[\"MODULE:auth\"]"));
        return spec;
    }

    private void appendAgentDeliveryComments() {
        when(dao.listWorkitemComments(1, 100)).thenReturn(List.of(
                new ApprovalDao.CommentRow(10, "HUMAN", 77L, "approved scope"),
                new ApprovalDao.CommentRow(11, "AGENT", 3L, "step completed; retry after the executor failure"),
                new ApprovalDao.CommentRow(12, "SYSTEM", 0L, "delivery status event")));
    }

    private void appendHumanFollowUpComment() {
        when(dao.listWorkitemComments(1, 100)).thenReturn(List.of(
                new ApprovalDao.CommentRow(10, "HUMAN", 77L, "approved scope"),
                new ApprovalDao.CommentRow(11, "AGENT", 3L, "step completed; retry after the executor failure"),
                new ApprovalDao.CommentRow(12, "HUMAN", 77L,
                        "New unapproved execution goal; inspect the account permissions.")));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"legacy", "managed"})
    void admittedDeliveryReusesItsGrantForRecoveryAndPackagingAfterProgressComments(String mode) throws Exception {
        var executor = new ApprovalDao.ExecutorRef(4L, mode, 9L, "qoder", 1);
        when(dao.agentExecutors(1, 3)).thenReturn(List.of(executor));
        when(dao.executorRef(1, 4)).thenReturn(executor);
        var spec = approvalWithComments();
        assertTrue(service.authorizeDispatch(1, 100L, 900).allowed());
        when(dao.findLatestAdmittedSpec(1, 100)).thenReturn(spec);
        appendAgentDeliveryComments();
        when(dao.dispatchExecutionConfig(1, 901)).thenReturn(
                new ApprovalDao.DispatchExecutionConfig(901, 3L, 30L, 300L, 4L));

        assertTrue(service.executionPreflight(1, 100).allowed());
        assertTrue(service.recoveryExecutionPreflight(1, 100, 3L, 3L, 30L,
                Map.of("steps", List.of())).allowed());
        assertTrue(service.authorizePackagedDispatch(1, 100L, 901, "d1").allowed());
        var dispatch = new com.aliyun.autowonder.dispatch.DispatchDO();
        dispatch.setTenantId(1L); dispatch.setWorkitemId(100L);
        var frozen = service.withApprovedPackagingInputs(dispatch,
                () -> service.approvedFrozenSnapshot(1, 100).orElseThrow());
        assertTrue(frozen.commentsJson().contains("approved scope"));
        assertFalse(frozen.commentsJson().contains("retry after"));
        assertFalse(frozen.commentsJson().contains("delivery status event"));
        assertEquals(false, service.overview(1, 100).get("canSubmit"));
        verify(dao).bindDispatch(1, 900, 50, "d1");
        verify(dao).bindDispatch(1, 901, 50, "d1");
        verify(dao, never()).insertGrant(anyLong(), anyLong(), anyLong(), anyLong(), anyInt(), anyString(), any());
    }

    @Test
    void postAdmissionHumanCommentBlocksNewExecutionRecoveryAndPackagingUntilReapproved() throws Exception {
        var spec = approvalWithComments();
        assertTrue(service.authorizeDispatch(1, 100L, 900).allowed());
        when(dao.findLatestAdmittedSpec(1, 100)).thenReturn(spec);
        appendHumanFollowUpComment();
        when(dao.dispatchExecutionConfig(1, 901)).thenReturn(
                new ApprovalDao.DispatchExecutionConfig(901, 3L, 30L, 300L, 4L));

        ApprovalService.ExecutionPreflight preflight = service.executionPreflight(1, 100);
        assertFalse(preflight.allowed());
        assertEquals("SPEC_CHANGED", preflight.reason());
        ApprovalService.ExecutionPreflight recovery = service.recoveryExecutionPreflight(1, 100, 3L, 3L, 30L,
                Map.of("steps", List.of()));
        assertFalse(recovery.allowed());
        assertEquals("SPEC_CHANGED", recovery.reason());
        assertEquals("SPEC_CHANGED", service.authorizePackagedDispatch(1, 100L, 901, "d1").reason());
        assertFalse(service.authorizeDelivery(1, 100L).allowed());
        var dispatch = new com.aliyun.autowonder.dispatch.DispatchDO();
        dispatch.setTenantId(1L); dispatch.setWorkitemId(100L);
        assertThrows(ApprovalPackagingDeniedException.class,
                () -> service.withApprovedPackagingInputs(dispatch, () -> "unreachable"));
        verify(dao).bindDispatch(1, 900, 50, "d1");
        verify(dao, never()).bindDispatch(1, 901, 50, "d1");
    }

    @Test
    void postAdmissionHumanCommentChangesTheInputDigest() throws Exception {
        var spec = approvalWithComments();
        String approvedDigest = service.buildExecutionInput(1, 100, 1).inputDigest();
        when(dao.findLatestAdmittedSpec(1, 100)).thenReturn(spec);
        appendHumanFollowUpComment();
        assertNotEquals(approvedDigest, service.buildExecutionInput(1, 100, 1).inputDigest());
        assertEquals("SPEC_CHANGED", service.executionPreflight(1, 100).reason());
    }

    @Test
    void unusedApprovalStillDetectsNewCommentsBeforeFirstAdmission() throws Exception {
        approvalWithComments();
        appendHumanFollowUpComment();
        assertEquals("SPEC_CHANGED", service.executionPreflight(1, 100).reason());
        verify(dao, never()).bindDispatch(anyLong(), anyLong(), anyLong(), anyString());
    }

    @Test
    void conversationCutoffSurvivesSupersedingTheOriginalGrantButDoesNotAuthorizeWithoutOne() throws Exception {
        var spec = approvalWithComments();
        String approvedDigest = service.buildExecutionInput(1, 100, 1).inputDigest();
        when(dao.findLatestAdmittedSpec(1, 100)).thenReturn(spec);
        appendAgentDeliveryComments();
        when(dao.findActiveGrant(1, 100)).thenReturn(null);
        assertEquals(approvedDigest, service.buildExecutionInput(1, 100, 1).inputDigest());
        assertEquals("APPROVAL_MISSING", service.executionPreflight(1, 100).reason());
    }

    @Test
    void admittedGrantStillRejectsApprovedInputEditsAndPolicyChanges() throws Exception {
        var spec = approvalWithComments();
        when(dao.findLatestAdmittedSpec(1, 100)).thenReturn(spec);
        when(dao.listWorkitemComments(1, 100)).thenReturn(List.of(
                new ApprovalDao.CommentRow(10, "HUMAN", 77L, "changed approved instruction")));
        assertEquals("SPEC_CHANGED", service.executionPreflight(1, 100).reason());
        when(dao.listWorkitemComments(1, 100)).thenReturn(List.of());
        assertEquals("SPEC_CHANGED", service.executionPreflight(1, 100).reason());
        appendAgentDeliveryComments();
        when(discussions.workitemState(1, 100)).thenReturn(
                new DiscussionDao.WorkitemState(100, "t", "new scope", "IN_PROGRESS", "doing", "进行中", 3L, 77L, 77L));
        assertEquals("SPEC_CHANGED", service.executionPreflight(1, 100).reason());
        when(discussions.workitemState(1, 100)).thenReturn(
                new DiscussionDao.WorkitemState(100, "t", "c", "IN_PROGRESS", "doing", "进行中", 3L, 77L, 77L));
        when(dao.findPublished(1)).thenReturn(policy(2));
        assertEquals("POLICY_CHANGED", service.executionPreflight(1, 100).reason());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"{}", "null", "[{\"id\":0}]", "[{\"id\":10},{\"id\":10}]", "[{\"id\":\"10\"}]"})
    void unverifiableAdmittedCommentBoundaryCannotHideNewInputs(String commentsJson) throws Exception {
        var spec = approvalWithComments();
        var payload = (com.fasterxml.jackson.databind.node.ObjectNode) new ObjectMapper().readTree(spec.payloadJson());
        payload.put("commentsJson", commentsJson);
        when(dao.findLatestAdmittedSpec(1, 100)).thenReturn(new ApprovalDao.SpecRow(5, 1, 100, 1,
                "d1", payload.toString(), "FROZEN", 99L, NOW));
        appendHumanFollowUpComment();
        assertEquals("SPEC_CHANGED", service.executionPreflight(1, 100).reason());
    }

    @Test
    void bindingAnEntryStepAfterPreparedApprovalDoesNotChangeTheApprovedInputOrConfiguration() {
        when(dao.findPublished(1L)).thenReturn(policy(1));
        when(dao.workitemAssignment(1L, 100L)).thenReturn(
                new ApprovalDao.WorkitemAssignment(100L, "AGENT", 3L, 77L, 3L, null));
        String inputDigest = service.buildExecutionInput(1L, 100L, 1).inputDigest();
        String configurationDigest = service.buildExecutionConfig(1L, 100L).digest();
        ApprovalDao.SpecRow spec = boundSpec(inputDigest);
        when(dao.findLatestSpec(1L, 100L)).thenReturn(spec);
        when(dao.findActiveGrant(1L, 100L)).thenReturn(new ApprovalDao.GrantRow(50L, 1L, 100L, 10L, 5L, 1,
                "d1", new Timestamp(System.currentTimeMillis() + 60_000), "ACTIVE", null));
        assertTrue(service.executionPreflight(1, 100).allowed());

        when(dao.workitemAssignment(1L, 100L)).thenReturn(
                new ApprovalDao.WorkitemAssignment(100L, "AGENT", 3L, 77L, 3L, 300L));

        assertEquals(inputDigest, service.buildExecutionInput(1L, 100L, 1).inputDigest());
        assertEquals(configurationDigest, service.buildExecutionConfig(1L, 100L).digest());
        assertTrue(service.executionPreflight(1, 100).allowed());
        assertTrue(service.authorizeDispatch(1L, 100L, 900L).allowed());
        verify(dao).bindDispatch(1L, 900L, 50L, "d1");
    }

    @Test
    void dispatchBlockedWhenExecutionConfigChangedAfterApproval() {
        String inputDigest = service.buildExecutionInput(1L, 100L, 1).inputDigest();
        when(dao.findPublished(1L)).thenReturn(policy(1));
        when(chief.inspect(1L)).thenReturn(ready());
        when(dao.findActiveGrant(1L, 100L)).thenReturn(new ApprovalDao.GrantRow(50L, 1L, 100L, 10L, 5L, 1,
                "d1", new Timestamp(System.currentTimeMillis() + 60_000), "ACTIVE", null));
        ApprovalDao.SpecRow spec = boundSpec(inputDigest);
        when(dao.findLatestSpec(1L, 100L)).thenReturn(spec);

        when(dao.dispatchExecutionConfig(1L, 900L)).thenReturn(
                new ApprovalDao.DispatchExecutionConfig(900L, 3L, 31L, 300L, 4L));
        assertEquals("SPEC_CHANGED", service.authorizeDispatch(1L, 100L, 900L).reason());

        when(dao.dispatchExecutionConfig(1L, 900L)).thenReturn(
                new ApprovalDao.DispatchExecutionConfig(900L, 3L, 30L, 300L, 4L));
        when(dao.sdlcRef(1L, 3L)).thenReturn(new ApprovalDao.SdlcRef(3L, 6));
        assertEquals("APPROVAL_STALE", service.authorizeDispatch(1L, 100L, 900L).reason());

        when(dao.sdlcRef(1L, 3L)).thenReturn(new ApprovalDao.SdlcRef(3L, 5));
        when(dao.executorRef(1L, 4L)).thenReturn(new ApprovalDao.ExecutorRef(5L, "legacy", 8L, "qoder", 1));
        assertEquals("SPEC_CHANGED", service.authorizeDispatch(1L, 100L, 900L).reason());

        when(dao.executorRef(1L, 4L)).thenReturn(new ApprovalDao.ExecutorRef(4L, "managed", 9L, "qoder", 1));
        when(dao.dispatchExecutionConfig(1L, 900L)).thenReturn(null);
        assertEquals("SPEC_CHANGED", service.authorizeDispatch(1L, 100L, 900L).reason());
        verify(dao, never()).bindDispatch(anyLong(), anyLong(), anyLong(), anyString());
    }

    @Test
    void dispatchBlockedWhenFrozenInputNoLongerMatches() {
        when(dao.findPublished(1L)).thenReturn(policy(1));
        when(chief.inspect(1L)).thenReturn(ready());
        when(dao.findActiveGrant(1L, 100L)).thenReturn(new ApprovalDao.GrantRow(50L, 1L, 100L, 10L, 5L, 1,
                "d1", new Timestamp(System.currentTimeMillis() + 60_000), "ACTIVE", null));
        when(dao.findLatestSpec(1L, 100L)).thenReturn(new ApprovalDao.SpecRow(5L, 1L, 100L, 1, "d1",
                "{\"inputDigest\":\"stale\"}", "FROZEN", 99L, NOW));

        assertEquals("SPEC_CHANGED", service.authorizeDispatch(1L, 100L, 900L).reason());
        verify(dao, never()).bindDispatch(anyLong(), anyLong(), anyLong(), anyString());
    }

    @Test
    void dispatchBlockedWhenExecutionConfigMetadataIsMissingOrMalformed() {
        String inputDigest = service.buildExecutionInput(1L, 100L, 1).inputDigest();
        when(dao.findPublished(1L)).thenReturn(policy(1));
        when(chief.inspect(1L)).thenReturn(ready());
        when(dao.findActiveGrant(1L, 100L)).thenReturn(new ApprovalDao.GrantRow(50L, 1L, 100L, 10L, 5L, 1,
                "d1", new Timestamp(System.currentTimeMillis() + 60_000), "ACTIVE", null));

        when(dao.findLatestSpec(1L, 100L)).thenReturn(new ApprovalDao.SpecRow(5L, 1L, 100L, 1, "d1",
                "{\"inputDigest\":\"" + inputDigest + "\"}", "FROZEN", 99L, NOW));
        assertEquals("APPROVAL_STALE", service.authorizeDispatch(1L, 100L, 900L).reason());

        ApprovalDao.SpecRow validSpec = boundSpec(inputDigest);
        when(dao.findLatestSpec(1L, 100L)).thenReturn(validSpec);
        when(dao.dispatchExecutionConfig(1L, 900L)).thenReturn(
                new ApprovalDao.DispatchExecutionConfig(900L, 3L, 30L, null, 4L));
        assertEquals("SPEC_CHANGED", service.authorizeDispatch(1L, 100L, 900L).reason());

        when(dao.dispatchExecutionConfig(1L, 900L)).thenReturn(
                new ApprovalDao.DispatchExecutionConfig(900L, 3L, 30L, 300L, 4L));
        String malformed = "{\"inputDigest\":\"" + inputDigest + "\",\"executionConfigDigest\":\"x\","
                + "\"executionAssigneeType\":\"AGENT\",\"executionAssigneeRef\":\"bad\",\"sdlcId\":\"3\"}";
        when(dao.findLatestSpec(1L, 100L)).thenReturn(new ApprovalDao.SpecRow(5L, 1L, 100L, 1, "d1",
                malformed, "FROZEN", 99L, NOW));
        assertEquals("APPROVAL_STALE", service.authorizeDispatch(1L, 100L, 900L).reason());

        when(dao.findLatestSpec(1L, 100L)).thenReturn(validSpec);
        when(dao.dispatchExecutionConfig(1L, 900L)).thenReturn(
                new ApprovalDao.DispatchExecutionConfig(900L, 3L, 30L, 300L, null));
        assertEquals("SPEC_CHANGED", service.authorizeDispatch(1L, 100L, 900L).reason());
    }

    private void stubVoteRound(String decision) {
        when(dao.findPublished(1L)).thenReturn(policy(1));
        when(dao.updateRoundStatusIfPending(10L, "APPROVED")).thenReturn(1);
        when(dao.updateRoundStatusIfPending(10L, "REJECTED")).thenReturn(1);
        when(dao.updateRoundStatusIfPending(10L, "CHANGES_REQUESTED")).thenReturn(1);
        when(dao.findRound(10L)).thenReturn(new ApprovalDao.RoundRow(10L, 1L, 100L, 5L, 1, 1, "PENDING", 99L, "[\"MODULE:auth\"]"));
        when(dao.findPolicyByVersion(1L, 1)).thenReturn(policy(1));
        when(dao.listGroups(1L)).thenReturn(List.of(
                new ApprovalDao.GroupRow(3L, "MODULE:auth", "ANY", 1, null, false, false)));
        when(dao.memberIds(3L)).thenReturn(List.of(7L));
        ApprovalDao.SpecRow currentSpec = boundSpec(service.buildExecutionInput(1L, 100L, 1).inputDigest());
        when(dao.findSpec(5L)).thenReturn(currentSpec);
        when(dao.findLatestSpec(1L, 100L)).thenReturn(currentSpec);
        when(dao.listVotes(10L)).thenReturn(List.of(
                new ApprovalDao.VoteRow(1L, 10L, "MODULE:auth", 7L, decision, null, NOW)));
        when(dao.findActiveGrant(1L, 100L)).thenReturn(null);
    }

    @Test
    void approvingVoteCreatesGrantWhenAllGroupsPass() {
        stubVoteRound("APPROVE");

        service.vote(1L, 10L, 7L, new ApprovalService.VoteCommand("MODULE:auth", "APPROVE", null));

        verify(dao).updateRoundStatusIfPending(10L, "APPROVED");
        verify(dao).insertGrant(eq(1L), eq(100L), eq(10L), eq(5L), eq(1), eq("d1"), any(Timestamp.class));
        verify(discussions).appendSystemEvent(1L, 100L, 7L, "approval.round.approved");
    }

    @Test
    void voteIsBlockedWhenChiefIsUnavailable() {
        when(chief.requireReady(1L)).thenThrow(new BizException(ErrorCode.CONFLICT));

        assertThrows(BizException.class, () -> service.vote(1L, 10L, 7L,
                new ApprovalService.VoteCommand("MODULE:auth", "APPROVE", null)));
        verify(dao, never()).insertVote(anyLong(), anyString(), anyLong(), anyString(), any(), anyLong());
    }

    @Test
    void rejectingVoteStopsRoundWithoutGrant() {
        stubVoteRound("REJECT");

        service.vote(1L, 10L, 7L, new ApprovalService.VoteCommand("MODULE:auth", "REJECT", "no"));

        verify(dao).updateRoundStatusIfPending(10L, "REJECTED");
        verify(dao, never()).insertGrant(anyLong(), anyLong(), anyLong(), anyLong(), anyInt(), anyString(), any());
    }

    @Test
    void changesRequestedRoundUsesDedicatedStatus() {
        stubVoteRound("CHANGES_REQUESTED");

        service.vote(1L, 10L, 7L, new ApprovalService.VoteCommand("MODULE:auth", "CHANGES_REQUESTED", "fix"));

        verify(dao).updateRoundStatusIfPending(10L, "CHANGES_REQUESTED");
    }

    @Test
    void configuredApplicantCanApproveOwnRoundAndCreateGrant() {
        stubVoteRound("APPROVE");
        when(dao.memberIds(3L)).thenReturn(List.of(99L));
        when(dao.listVotes(10L)).thenReturn(List.of(
                new ApprovalDao.VoteRow(1L, 10L, "MODULE:auth", 99L, "APPROVE", null, NOW)));

        service.vote(1L, 10L, 99L, new ApprovalService.VoteCommand("MODULE:auth", "APPROVE", null));

        verify(dao).insertVote(eq(10L), eq("MODULE:auth"), eq(99L), eq("APPROVE"), isNull(), anyLong());
        verify(dao).insertGrant(eq(1L), eq(100L), eq(10L), eq(5L), eq(1), eq("d1"), any(Timestamp.class));
    }

    @Test
    void applicantAndOtherNonMembersCannotVoteOutsideTheirConfiguredGroup() {
        stubVoteRound("APPROVE");

        for (long userId : List.of(55L, 99L)) {
            BizException failure = assertThrows(BizException.class, () ->
                    service.vote(1L, 10L, userId, new ApprovalService.VoteCommand("MODULE:auth", "APPROVE", null)));
            assertEquals("approval.error.vote_not_member", failure.getMessageKey());
        }
        verify(dao, never()).insertVote(anyLong(), anyString(), anyLong(), anyString(), any(), anyLong());
    }

    @Test
    void terminalHookInvalidatesGrantsAndCancelsRounds() {
        service.onTerminal(1L, 100L, "DONE");
        verify(dao).invalidateGrants(1L, 100L, "WORKITEM_DONE");
        verify(dao).cancelPendingRounds(1L, 100L, "CANCELED");
    }

    @Test
    void reopenedHookInvalidatesHistoricalApprovals() {
        service.onReopened(1L, 100L);
        verify(dao).invalidateGrants(1L, 100L, "WORKITEM_REOPENED");
    }

    @Test
    void closedDiscussionInvalidatesGrantsAndRounds() {
        service.onDiscussionClosed(new DiscussionClosedEvent(1L, 100L, "WORKITEM_DELIVERED", 2L));
        verify(dao).invalidateGrants(1L, 100L, "WORKITEM_TERMINAL");
        verify(dao).cancelPendingRounds(1L, 100L, "CANCELED");
    }

    @Test
    void classificationParsesModuleKeysAndRejectsInvalidJson() {
        assertEquals(List.of("auth", "billing"), service.parseModules("{\"modules\":[\"auth\",\"billing\"],\"unknown\":false}"));
        assertEquals(List.of("auth"), service.parseModules("{\"modules\":[{\"moduleKey\":\"auth\"}],\"unknown\":false}"));
        assertThrows(BizException.class, () -> service.parseModules(null));
        assertEquals(List.of(), service.parseModules("{\"modules\":[],\"unknown\":false}"));
        assertThrows(BizException.class, () -> service.parseModules("not-json"));
    }

    @Test
    void classificationRejectsUnpublishedModule() {
        when(dao.findPublished(1L)).thenReturn(policy(1));
        when(chief.requireReady(1L)).thenReturn(ready());
        when(dao.listModules(1L)).thenReturn(List.of(
                new ApprovalDao.ModuleRow(2L, "auth", "账号", "范围", null, null)));

        assertThrows(BizException.class, () -> service.recordClassification(1L, 100L, 5L,
                new ApprovalService.ClassificationCommand("SUCCESS", "{\"modules\":[\"billing\"]}", null, "digest", ChiefClassificationService.CAPABILITY_VERSION, 1, 3L, 30L)));
    }

    @Test
    void reusableClassificationIsLookedUpByDigestAndCapability() {
        ApprovalDao.ClassificationRow row = new ApprovalDao.ClassificationRow(9L, 1L, 100L, 1, "digest", 3L, ChiefClassificationService.CAPABILITY_VERSION, "SUCCESS", "{}", "{}", NOW, 30L);
        when(dao.findReusableClassification(1L, 100L, 1, "digest", ChiefClassificationService.CAPABILITY_VERSION, 3L, 30L)).thenReturn(row);

        ApprovalService.ClassificationView view =
                service.findReusableClassification(1L, 100L, 1, "digest", ChiefClassificationService.CAPABILITY_VERSION);
        assertEquals(9L, view.id());
        assertEquals("digest", view.inputDigest());

        when(dao.findReusableClassification(1L, 100L, 1, "other", ChiefClassificationService.CAPABILITY_VERSION, 3L, 30L)).thenReturn(null);
        assertNull(service.findReusableClassification(1L, 100L, 1, "other", ChiefClassificationService.CAPABILITY_VERSION));
    }

    @Test
    void classificationRecordsFailureWithoutChief() {
        when(dao.findPublished(1L)).thenReturn(policy(1));
        when(dao.insertClassification(eq(1L), eq(100L), eq(1), anyString(), eq(0L), eq("v1"), eq("FAILED"),
                eq("{}"), eq("evidence"), eq(5L), isNull())).thenReturn(9L);

        ApprovalService.ClassificationView view = service.recordClassification(1L, 100L, 5L,
                new ApprovalService.ClassificationCommand("FAILED", "{}", "evidence", null, "v1"));

        assertEquals(9L, view.id());
        verify(chief, never()).requireReady(anyLong());
    }

    @Test
    void freezeSpecUsesClassificationAndWorkitemContent() {
        ApprovalDao.PolicyRow policy = policy(1);
        when(dao.findPublished(1L)).thenReturn(policy);
        when(discussions.workitemState(1L, 100L)).thenReturn(new DiscussionDao.WorkitemState(100L, "标题", "正文",
                "IN_PROGRESS", "doing", "进行中", 3L, 7L, 7L));
        String inputDigest = service.buildExecutionInput(1L, 100L, 1).inputDigest();
        when(dao.findSuccessfulClassification(1L, 100L, 1)).thenReturn(new ApprovalDao.ClassificationRow(
                9L, 1L, 100L, 1, inputDigest, 3L, ChiefClassificationService.CAPABILITY_VERSION, "SUCCESS",
                "{\"modules\":[\"auth\"]}", "{}", NOW, 30L));
        when(discussions.workitemState(1L, 100L)).thenReturn(new DiscussionDao.WorkitemState(100L, "标题", "正文",
                "IN_PROGRESS", "doing", "进行中", 3L, 7L, 7L));
        when(dao.findLatestSpec(1L, 100L)).thenReturn(null);
        when(dao.nextSpecNo(1L, 100L)).thenReturn(1);
        when(dao.insertSpec(eq(1L), eq(100L), eq(1), anyString(), contains("\"标题\""), eq(5L))).thenReturn(5L);
        when(dao.findSpec(5L)).thenReturn(new ApprovalDao.SpecRow(5L, 1L, 100L, 1, "digest",
                "{\"title\":\"标题\"}", "FROZEN", 5L, NOW));

        ApprovalService.SpecView spec = service.freezeExecutionSpec(1L, 100L, 5L);

        assertEquals(5L, spec.id());
        assertEquals("digest", spec.contentDigest());
        verify(dao).insertSpec(eq(1L), eq(100L), eq(1), anyString(), contains("正文"), eq(5L));
    }

    @Test
    void freezeRejectsStaleClassificationAndMissingWorkitemInput() {
        when(dao.findPublished(1L)).thenReturn(policy(1));
        when(dao.findSuccessfulClassification(1L, 100L, 1)).thenReturn(new ApprovalDao.ClassificationRow(
                9L, 1L, 100L, 1, "stale", 3L, ChiefClassificationService.CAPABILITY_VERSION, "SUCCESS", "{\"modules\":[\"auth\"]}", "{}", NOW, 30L));
        assertThrows(BizException.class, () -> service.freezeExecutionSpec(1L, 100L, 5L));

        when(discussions.workitemState(1L, 100L)).thenReturn(null);
        assertThrows(BizException.class, () -> service.buildExecutionInput(1L, 100L, 1));
    }

    @Test
    void buildExecutionInputHandlesMissingCommentBody() {
        when(dao.listWorkitemComments(1L, 100L)).thenReturn(List.of(
                new ApprovalDao.CommentRow(1L, "HUMAN", 7L, null)));

        ApprovalService.ExecutionInput input = service.buildExecutionInput(1L, 100L, 1);

        assertTrue(input.commentsJson().contains("\"contentMd\":null"));
        assertFalse(input.commentsMd().contains("null"));
    }

    @Test
    void dispatchBlockedWhenSpecHasNoFrozenInputDigest() {
        when(dao.findPublished(1L)).thenReturn(policy(1));
        when(chief.inspect(1L)).thenReturn(ready());
        when(dao.findActiveGrant(1L, 100L)).thenReturn(new ApprovalDao.GrantRow(50L, 1L, 100L, 10L, 5L, 1,
                "d1", new Timestamp(System.currentTimeMillis() + 60_000), "ACTIVE", null));
        when(dao.findLatestSpec(1L, 100L)).thenReturn(new ApprovalDao.SpecRow(5L, 1L, 100L, 1, "d1",
                "{}", "FROZEN", 99L, NOW));

        assertEquals("SPEC_CHANGED", service.authorizeDispatch(1L, 100L, 900L).reason());
    }

    @Test
    void frozenSnapshotIsUsedOnlyWhenPolicyIsPublished() {
        when(dao.findPublished(1L)).thenReturn(policy(1));
        when(dao.findLatestSpec(1L, 100L)).thenReturn(new ApprovalDao.SpecRow(5L, 1L, 100L, 1, "d",
                "{\"title\":\"T\",\"contentMd\":\"C\"}", "FROZEN", 99L, NOW));

        ApprovalService.FrozenSnapshot snapshot = service.latestFrozenSnapshot(1L, 100L).orElseThrow();
        assertEquals("T", snapshot.title());
        assertEquals("C", snapshot.contentMd());

        when(dao.findPublished(1L)).thenReturn(null);
        assertTrue(service.latestFrozenSnapshot(1L, 100L).isEmpty());
    }

    @Test
    void digestIsStableSha256() {
        String first = ApprovalService.digestOf("abc");
        assertEquals(64, first.length());
        assertEquals(first, ApprovalService.digestOf("abc"));
        assertNotEquals(first, ApprovalService.digestOf("abd"));
    }

    @Test
    void overviewIncludesPolicyRoundAndChiefReadiness() {
        when(dao.findPublished(1L)).thenReturn(policy(1));
        when(dao.listModules(1L)).thenReturn(List.of());
        when(dao.listGroups(1L)).thenReturn(List.of());
        when(chief.inspect(1L)).thenReturn(ready());
        when(dao.findLatestRound(1L, 100L)).thenReturn(null);
        when(dao.findSuccessfulClassification(1L, 100L, 1)).thenReturn(null);
        when(dao.findLatestSpec(1L, 100L)).thenReturn(null);
        when(dao.findActiveGrant(1L, 100L)).thenReturn(null);
        when(discussions.findByWorkitemOrNull(1L, 100L)).thenReturn(null);

        Map<String, Object> overview = service.overview(1L, 100L);

        assertNotNull(overview.get("policy"));
        assertNull(overview.get("round"));
        assertNull(overview.get("discussionKey"));
        assertEquals(ready(), overview.get("chief"));
    }
}
