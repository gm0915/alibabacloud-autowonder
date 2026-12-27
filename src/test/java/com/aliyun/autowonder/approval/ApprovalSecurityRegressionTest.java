package com.aliyun.autowonder.approval;

import com.aliyun.autowonder.common.error.BizException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.sql.Timestamp;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ApprovalSecurityRegressionTest {
    private final ApprovalDao dao = mock(ApprovalDao.class);
    private final DiscussionService discussions = mock(DiscussionService.class);
    private final ChiefReadinessService chief = mock(ChiefReadinessService.class);
    private final ApprovalService service = spy(new ApprovalService(dao, discussions, chief, new ObjectMapper()));
    private final Timestamp now = new Timestamp(System.currentTimeMillis());
    private final ApprovalDao.PolicyRow policy = new ApprovalDao.PolicyRow(1, 1, 1, "PUBLISHED", "initial", 99L, now);
    private final ChiefReadinessService.Readiness ready = new ChiefReadinessService.Readiness(true, 3L, 4L, null, 30L);
    private ApprovalDao.SpecRow spec;
    private ApprovalDao.ClassificationRow classification;

    @BeforeEach
    void setup() throws Exception {
        lenient().when(discussions.workitemStateForUpdate(anyLong(), anyLong())).thenAnswer(call ->
                discussions.workitemState(call.getArgument(0), call.getArgument(1)));
        when(dao.findPublished(1)).thenReturn(policy);
        when(dao.lockPublished(1)).thenReturn(policy);
        when(dao.findPolicyByVersion(1, 1)).thenReturn(policy);
        when(chief.inspect(1)).thenReturn(ready);
        when(chief.requireReady(1)).thenReturn(ready);
        when(discussions.workitemState(1, 100)).thenReturn(new DiscussionDao.WorkitemState(
                100, "approved title", "approved content", "IN_PROGRESS", "doing", "doing", 3L, 3L, 77L));
        var discussion = new DiscussionDao.DiscussionRow(1, 1, 100, "discussion", "OPEN", 1,
                null, null, 99L, now);
        when(discussions.findByWorkitemOrNull(1, 100)).thenReturn(discussion);
        when(discussions.refreshLifecycle(any())).thenAnswer(call -> call.getArgument(0));
        when(discussions.lockOpenForWrite(1, 100)).thenReturn(discussion);
        doReturn(new ApprovalService.ExecutionConfig("AGENT", 3L, 3L, 30L, null, "{}", "configuration"))
                .when(service).buildExecutionConfig(1, 100);
        when(dao.workitemAssignment(1, 100)).thenReturn(new ApprovalDao.WorkitemAssignment(
                100, "AGENT", 3L, 77L, 3L, 300L));
        when(dao.listGroups(1)).thenReturn(List.of(
                new ApprovalDao.GroupRow(11, "MODULE:auth", "ANY", 1, null, false, false),
                new ApprovalDao.GroupRow(12, "MODULE:billing", "ALL", 1, null, false, false),
                new ApprovalDao.GroupRow(13, "FALLBACK", "ANY", 1, null, true, false)));
        when(dao.memberIds(11)).thenReturn(List.of(7L));
        when(dao.memberIds(12)).thenReturn(List.of(8L, 9L));
        when(dao.memberIds(13)).thenReturn(List.of(10L));
        when(dao.eligibleReviewerIds(anyLong(), anyCollection())).thenAnswer(call ->
                new HashSet<>((Collection<Long>) call.getArgument(1)));
        String inputDigest = service.buildExecutionInput(1, 100, 1).inputDigest();
        classification = new ApprovalDao.ClassificationRow(5, 1, 100, 1, inputDigest, 3L,
                ChiefClassificationService.CAPABILITY_VERSION, "SUCCESS",
                "{\"modules\":[\"auth\"],\"unknown\":false}", "{}", now, 30L);
        when(dao.findClassification(5)).thenReturn(classification);
        when(dao.findSuccessfulClassification(1, 100, 1)).thenReturn(classification);
        lenient().when(dao.findReusableClassification(anyLong(), anyLong(), anyInt(), anyString(), anyString(), anyLong(), anyLong()))
                .thenAnswer(call -> {
                    var row = dao.findSuccessfulClassification(call.getArgument(0), call.getArgument(1), call.getArgument(2));
                    return row != null && java.util.Objects.equals(row.inputDigest(), call.getArgument(3))
                            && java.util.Objects.equals(row.capabilityVersion(), call.getArgument(4))
                            && java.util.Objects.equals(row.chiefAgentId(), call.getArgument(5))
                            && java.util.Objects.equals(row.chiefAgentVersionId(), call.getArgument(6)) ? row : null;
                });
        spec = new ApprovalDao.SpecRow(6, 1, 100, 1, "spec", new ObjectMapper().writeValueAsString(Map.of(
                "classificationId", 5, "classificationDigest", inputDigest, "inputDigest", inputDigest,
                "chiefAgentId", 3, "chiefAgentVersionId", 30,
                "classificationCapabilityVersion", ChiefClassificationService.CAPABILITY_VERSION,
                "executionConfigDigest", "configuration")), "FROZEN", 99L, now);
        when(dao.findSpec(6)).thenReturn(spec);
        when(dao.findLatestSpec(1, 100)).thenReturn(spec);
    }

    private ApprovalDao.RoundRow round(String status, String selected) {
        return new ApprovalDao.RoundRow(20, 1, 100, 6, 1, 1, status, 99L, selected);
    }

    private void votes(String status, String selected, List<ApprovalDao.VoteRow> votes) {
        when(dao.findRound(20)).thenReturn(round(status, selected));
        when(dao.lockRound(20)).thenReturn(round(status, selected));
        when(dao.listVotes(20)).thenReturn(votes);
    }

    private com.aliyun.autowonder.dispatch.DispatchDO approvedReadSource() {
        votes("APPROVED", "[\"MODULE:auth\"]", List.of(
                new ApprovalDao.VoteRow(1, 20, "MODULE:auth", 7, "APPROVE", null, now)));
        var grant = new ApprovalDao.GrantRow(30, 1, 100, 20, 6, 1, "spec",
                new Timestamp(System.currentTimeMillis() + 100_000), "ACTIVE", null);
        when(dao.findActiveGrant(1, 100)).thenReturn(grant);
        when(dao.lockGrant(30)).thenReturn(grant);
        when(dao.findDispatchBinding(1, 900)).thenReturn(new ApprovalDao.DispatchBinding(30, "spec"));
        var source = new com.aliyun.autowonder.dispatch.DispatchDO();
        source.setId(900L);
        source.setTenantId(1L);
        source.setWorkitemId(100L);
        source.setGmtCreate(now);
        return source;
    }

    @Test
    void executionReadRejectsNewInputsAndAnOldDispatchCannotBorrowANewerGrant() {
        var source = approvedReadSource();
        assertEquals("approved", service.withApprovedExecutionInputRead(source, List.of(100L), false, () -> "approved"));
        when(discussions.workitemState(1, 100)).thenReturn(new DiscussionDao.WorkitemState(
                100, "different module", "changed after approval", "IN_PROGRESS", "doing", "doing", 3L, 3L, 77L));
        java.util.concurrent.atomic.AtomicBoolean invoked = new java.util.concurrent.atomic.AtomicBoolean();
        assertThrows(BizException.class, () -> service.withApprovedExecutionInputRead(source, List.of(100L), false,
                () -> { invoked.set(true); return "live"; }));
        assertFalse(invoked.get());
        when(discussions.workitemState(1, 100)).thenReturn(new DiscussionDao.WorkitemState(
                100, "approved title", "approved content", "IN_PROGRESS", "doing", "doing", 3L, 3L, 77L));
        when(dao.findActiveGrant(1, 100)).thenReturn(new ApprovalDao.GrantRow(31, 1, 100, 20, 6, 1, "spec",
                new Timestamp(System.currentTimeMillis() + 100_000), "ACTIVE", null));
        assertThrows(BizException.class, () -> service.withApprovedExecutionInputRead(source, List.of(100L), false,
                () -> { invoked.set(true); return "new approval"; }));
        assertFalse(invoked.get());
    }

    @Test
    void admittedConversationStaysOutsideDispatchInputAndReadScopeIsAlwaysCleared() throws Exception {
        var source = approvedReadSource();
        var payload = (com.fasterxml.jackson.databind.node.ObjectNode) new ObjectMapper().readTree(spec.payloadJson());
        payload.put("commentsJson", "[]");
        var admitted = new ApprovalDao.SpecRow(6, 1, 100, 1, "spec", payload.toString(), "FROZEN", 99L, now);
        when(dao.findSpec(6)).thenReturn(admitted);
        when(dao.findLatestSpec(1, 100)).thenReturn(admitted);
        when(dao.findLatestAdmittedSpec(1, 100)).thenReturn(admitted);
        when(dao.listWorkitemComments(1, 100)).thenReturn(List.of(
                new ApprovalDao.CommentRow(10, "AGENT", 3L, "execution progress"),
                new ApprovalDao.CommentRow(11, "SYSTEM", 0L, "delivery status")));

        assertTrue(service.executionPreflight(1, 100).allowed());
        assertTrue(service.approvedCommentIdsForRead(1, 100).isEmpty());
        assertThrows(IllegalStateException.class, () -> service.withApprovedExecutionInputRead(
                source, List.of(100L), false, () -> {
                    assertEquals(java.util.Set.of(), service.approvedCommentIdsForRead(1, 100).orElseThrow());
                    assertTrue(service.approvedCommentIdsForRead(2, 100).isEmpty());
                    assertTrue(service.approvedCommentIdsForRead(1, 101).isEmpty());
                    assertThrows(UnsupportedOperationException.class,
                            () -> service.approvedCommentIdsForRead(1, 100).orElseThrow().add(10L));
                    throw new IllegalStateException("getter failed");
                }));
        assertTrue(service.approvedCommentIdsForRead(1, 100).isEmpty());
        assertThrows(BizException.class, () -> service.withApprovedExecutionInputRead(
                source, List.of(100L), true, () -> fail("live timeline escaped the approved snapshot")));
    }

    @Test
    void postAdmissionHumanCommentRequiresApprovalBeforeAnyExecutionStarts() throws Exception {
        var source = approvedReadSource();
        var payload = (com.fasterxml.jackson.databind.node.ObjectNode) new ObjectMapper().readTree(spec.payloadJson());
        payload.put("commentsJson", "[]");
        var admitted = new ApprovalDao.SpecRow(6, 1, 100, 1, "spec", payload.toString(), "FROZEN", 99L, now);
        when(dao.findSpec(6)).thenReturn(admitted);
        when(dao.findLatestSpec(1, 100)).thenReturn(admitted);
        when(dao.findLatestAdmittedSpec(1, 100)).thenReturn(admitted);
        when(dao.listWorkitemComments(1, 100)).thenReturn(List.of(
                new ApprovalDao.CommentRow(10, "AGENT", 3L, "execution progress"),
                new ApprovalDao.CommentRow(11, "HUMAN", 77L, "New unapproved execution goal")));

        var preflight = service.executionPreflight(1, 100);
        assertFalse(preflight.allowed());
        assertEquals("SPEC_CHANGED", preflight.reason());
        assertFalse(service.approvedCommentIdsForRead(1, 100).isPresent());
        java.util.concurrent.atomic.AtomicBoolean invoked = new java.util.concurrent.atomic.AtomicBoolean();
        assertThrows(BizException.class, () -> service.withApprovedExecutionInputRead(
                source, List.of(100L), false, () -> { invoked.set(true); return "live"; }));
        assertFalse(invoked.get());
    }

    @Test
    void olderSnapshotWithoutCommentMetadataCannotExposeNewLiveComments() {
        var source = approvedReadSource();
        service.withApprovedExecutionInputRead(source, List.of(100L), false, () -> {
            assertEquals(java.util.Set.of(), service.approvedCommentIdsForRead(1, 100).orElseThrow());
            return null;
        });
        assertTrue(service.approvedCommentIdsForRead(1, 100).isEmpty());
    }

    @Test
    void governedDispatchCannotDelegateUserDownloadCredentialsOrReadOtherWorkitems() {
        var source = approvedReadSource();
        assertThrows(BizException.class, () -> service.withApprovedExecutionInputRead(source, List.of(100L), true,
                () -> fail("delegated credential escaped")));
        assertThrows(BizException.class, () -> service.withApprovedExecutionInputRead(source, List.of(101L), false,
                () -> fail("other input escaped")));
        assertThrows(BizException.class, () -> service.withApprovedExecutionInputRead(source, List.of(), false,
                () -> fail("unbounded listing escaped")));
    }

    @Test
    void onlyUncontrolledAndActuallyPrePolicyInflightDispatchesKeepLegacyReads() {
        var source = approvedReadSource();
        when(dao.findDispatchBinding(1, 900)).thenReturn(null);
        assertThrows(BizException.class, () -> service.withApprovedExecutionInputRead(source, List.of(100L), false,
                () -> "no binding"));
        when(dao.firstPolicyPublishedAt(1)).thenReturn(new Timestamp(now.getTime() + 1000));
        assertEquals("legacy", service.withApprovedExecutionInputRead(source, List.of(), true, () -> "legacy"));
        when(dao.lockPublished(1)).thenReturn(null);
        assertEquals("uncontrolled", service.withApprovedExecutionInputRead(source, List.of(), true, () -> "uncontrolled"));
    }

    @Test
    void artifactPermitContainsOnlyFrozenIdsAndIsClearedOnFailure() throws Exception {
        var source = approvedReadSource();
        var payload = new ObjectMapper().readTree(spec.payloadJson());
        ((com.fasterxml.jackson.databind.node.ObjectNode) payload).put("attachmentsJson", "[\"77:[123]\"]");
        when(dao.findSpec(6)).thenReturn(new ApprovalDao.SpecRow(6, 1, 100, 1, "spec", payload.toString(), "FROZEN", 99L, now));
        assertFalse(service.canReadApprovedDiscussionArtifact(1, 100, 123));
        assertThrows(IllegalStateException.class, () -> service.withApprovedExecutionInputRead(source, List.of(100L), false, () -> {
            assertTrue(service.canReadApprovedDiscussionArtifact(1, 100, 123));
            assertFalse(service.canReadApprovedDiscussionArtifact(1, 100, 124));
            assertFalse(service.canReadApprovedDiscussionArtifact(1, 101, 123));
            throw new IllegalStateException("read failed");
        }));
        assertFalse(service.canReadApprovedDiscussionArtifact(1, 100, 123));
    }

    @Test
    void validFrozenArtifactIdsSurviveInvalidReferencesWithoutExpandingReadPermission() throws Exception {
        var source = approvedReadSource();
        var mapper = new ObjectMapper();
        var payload = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(spec.payloadJson());
        payload.put("attachmentsJson", mapper.writeValueAsString(List.of(
                "77:[123,{\"id\":124},null,{}, {\"id\":null},\"125\",{\"id\":\"125\"},false,0,-1,"
                        + "18446744073709551741,{\"id\":18446744073709551744},{\"id\":126},127]")));
        when(dao.findSpec(6)).thenReturn(new ApprovalDao.SpecRow(
                6, 1, 100, 1, "spec", payload.toString(), "FROZEN", 99L, now));
        var otherService = new ApprovalService(dao, discussions, chief, mapper);

        assertEquals("read", service.withApprovedExecutionInputRead(source, List.of(100L), false, () -> {
            for (long id : List.of(123L, 124L, 126L, 127L)) {
                assertTrue(service.canReadApprovedDiscussionArtifact(1, 100, id));
                assertFalse(service.canReadApprovedDiscussionArtifact(2, 100, id));
                assertFalse(service.canReadApprovedDiscussionArtifact(1, 101, id));
                assertFalse(otherService.canReadApprovedDiscussionArtifact(1, 100, id));
            }
            for (long id : List.of(-1L, 0L, 125L, 128L)) {
                assertFalse(service.canReadApprovedDiscussionArtifact(1, 100, id));
            }
            return "read";
        }));
        assertFalse(service.canReadApprovedDiscussionArtifact(1, 100, 123));
    }

    @Test
    void privateApprovalEvidenceRejectsNonparticipantsBeforeReadingPayload() {
        doThrow(new BizException(com.aliyun.autowonder.common.error.ErrorCode.NO_PERMISSION))
                .when(discussions).requireParticipantIfDiscussionExists(1, 88, 100);
        clearInvocations(dao);
        assertThrows(BizException.class, () -> service.overview(1, 100, 88));
        assertThrows(BizException.class, () -> service.freezeExecutionSpec(1, 100, 88));
        assertThrows(BizException.class, () -> service.openRound(1, 100, 88));
        verify(dao, never()).findLatestSpec(anyLong(), anyLong());
        verify(dao, never()).findLatestRound(anyLong(), anyLong());
    }

    @Test
    void historicalRoundUsesItsOwnFrozenEvidenceAndNeverTheLatestCandidate() {
        when(dao.findLatestSpec(1, 100)).thenReturn(new ApprovalDao.SpecRow(7, 1, 100, 2, "new", "{}", "FROZEN", 99L, now));
        var view = service.roundView(policy, round("PENDING", "[\"MODULE:auth\"]"));
        assertEquals(6L, ((ApprovalService.SpecView) view.get("executionSpec")).id());
        when(dao.findSpec(6)).thenReturn(null);
        assertNull(service.roundView(policy, round("PENDING", "[\"MODULE:auth\"]")).get("executionSpec"));
    }

    @Test
    void overviewShowsTheLatestFailedClassificationInsteadOfAnOlderSuccess() {
        when(dao.findLatestClassification(1, 100, 1)).thenReturn(new ApprovalDao.ClassificationRow(8, 1, 100, 1,
                "new-input", 3L, ChiefClassificationService.CAPABILITY_VERSION, "FAILED", "{\"inputComplete\":false}", "{}", now, 30L));
        var view = (ApprovalService.ClassificationView) service.overview(1, 100, 99).get("classification");
        assertEquals(8, view.id());
        assertEquals("FAILED", view.status());
    }

    @Test
    void incompleteBusinessJudgementIsReusableButTechnicalFailuresAreRetriable() {
        String capability = ChiefClassificationService.CAPABILITY_VERSION;
        when(dao.findReusableClassification(1, 100, 1, "input", capability, 3, 30)).thenReturn(
                new ApprovalDao.ClassificationRow(8, 1, 100, 1, "input", 3L, capability, "FAILED",
                        "{\"inputComplete\":false}", "{}", now, 30L));
        assertEquals("FAILED", service.findReusableClassification(1, 100, 1, "input", capability).status());
        when(dao.findReusableClassification(1, 100, 1, "input", capability, 3, 30)).thenReturn(
                new ApprovalDao.ClassificationRow(9, 1, 100, 1, "input", 3L, capability, "FAILED", "{}", "{}", now, 30L));
        assertNull(service.findReusableClassification(1, 100, 1, "input", capability));
        when(dao.findReusableClassification(1, 100, 1, "input", capability, 3, 30)).thenReturn(
                new ApprovalDao.ClassificationRow(10, 1, 100, 1, "input", 3L, capability, "FAILED",
                        "{\"inputComplete\":\"false\"}", "{}", now, 30L));
        assertNull(service.findReusableClassification(1, 100, 1, "input", capability));
    }

    @Test
    void rejectedEvidenceCannotBeReopenedUntilExecutionMaterialsActuallyChange() throws Exception {
        when(dao.hasDeniedSpec(eq(1L), eq(100L), eq(1), eq("spec"), anyString())).thenReturn(true);
        when(dao.findLatestRound(1, 100)).thenReturn(round("REJECTED", "[\"MODULE:auth\"]"));
        assertThrows(BizException.class, () -> service.openRound(1, 100, 99));
        verify(dao, never()).insertRound(anyLong(), anyLong(), anyLong(), anyInt(), anyInt(), anyString(), anyLong(), anyString());
        assertEquals(false, service.overview(1, 100, 99).get("canSubmit"));
        assertEquals(true, service.overview(1, 100, 99).get("needsChanges"));

        when(discussions.workitemState(1, 100)).thenReturn(new DiscussionDao.WorkitemState(
                100, "revised goal", "substantive revised execution materials", "IN_PROGRESS", "doing", "doing", 3L, 3L, 77L));
        assertEquals(true, service.overview(1, 100, 99).get("canSubmit"));
        String digest = service.buildExecutionInput(1, 100, 1).inputDigest();
        var revisedClassification = new ApprovalDao.ClassificationRow(8, 1, 100, 1, digest, 3L,
                ChiefClassificationService.CAPABILITY_VERSION, "SUCCESS", "{\"modules\":[\"auth\"],\"unknown\":false}", "{}", now, 30L);
        when(dao.findClassification(8)).thenReturn(revisedClassification);
        when(dao.findSuccessfulClassification(1, 100, 1)).thenReturn(revisedClassification);
        var payload = (com.fasterxml.jackson.databind.node.ObjectNode) new ObjectMapper().readTree(spec.payloadJson());
        payload.put("classificationId", 8); payload.put("classificationDigest", digest); payload.put("inputDigest", digest);
        var revisedSpec = new ApprovalDao.SpecRow(7, 1, 100, 2, "revised-spec", payload.toString(), "FROZEN", 99L, now);
        when(dao.findLatestSpec(1, 100)).thenReturn(revisedSpec);
        when(dao.findSpec(7)).thenReturn(revisedSpec);
        when(dao.insertRound(eq(1L), eq(100L), eq(7L), eq(1), anyInt(), eq("PENDING"), eq(99L), anyString())).thenReturn(21L);
        when(dao.findRound(21)).thenReturn(new ApprovalDao.RoundRow(21, 1, 100, 7, 1, 2, "PENDING", 99L, "[\"MODULE:auth\"]"));
        assertEquals(21L, service.openRound(1, 100, 99).get("id"));
        verify(dao).insertRound(eq(1L), eq(100L), eq(7L), eq(1), anyInt(), eq("PENDING"), eq(99L), anyString());
    }

    @Test
    void statusOrOperatorMetadataCannotClearADenialOfUnchangedExecutionInput() throws Exception {
        String input = service.buildExecutionInput(1, 100, 1).inputDigest();
        when(discussions.workitemState(1, 100)).thenReturn(new DiscussionDao.WorkitemState(
                100, "approved title", "approved content", "IN_PROGRESS", "review", "review", 3L, 3L, 88L));
        when(dao.workitemAssignment(1, 100)).thenReturn(new ApprovalDao.WorkitemAssignment(
                100, "AGENT", 3L, 88L, 3L, 300L));
        assertEquals(input, service.buildExecutionInput(1, 100, 1).inputDigest());
        var payload = (com.fasterxml.jackson.databind.node.ObjectNode) new ObjectMapper().readTree(spec.payloadJson());
        payload.put("statusCode", "review"); payload.put("assignOperatorId", 88);
        var metadataSpec = new ApprovalDao.SpecRow(7, 1, 100, 2, "different-display-digest", payload.toString(), "FROZEN", 99L, now);
        when(dao.findLatestSpec(1, 100)).thenReturn(metadataSpec);
        when(dao.hasDeniedSpec(1, 100, 1, "different-display-digest", input)).thenReturn(true);
        assertThrows(BizException.class, () -> service.openRound(1, 100, 99));
        verify(dao, never()).insertRound(anyLong(), anyLong(), anyLong(), anyInt(), anyInt(), anyString(), anyLong(), anyString());
        assertEquals(true, service.overview(1, 100, 99).get("needsChanges"));
    }

    @Test
    void unassignedDiscussionCanStillBuildAnExplicitUnconfiguredClassificationContext() {
        when(dao.workitemAssignment(1, 100)).thenReturn(new ApprovalDao.WorkitemAssignment(100, null, null, 77L, null, null));
        assertTrue(service.buildExecutionInput(1, 100, 1).canonical().contains("UNCONFIGURED"));
    }

    @Test
    void onlySelectedModuleCountsAndAnUnselectedReviewerCannotVote() {
        votes("PENDING", "[\"MODULE:auth\"]", List.of(
                new ApprovalDao.VoteRow(1, 20, "MODULE:auth", 7, "APPROVE", null, now)));
        when(dao.updateRoundStatusIfPending(20, "APPROVED")).thenReturn(1);
        service.vote(1, 20, 7, new ApprovalService.VoteCommand("MODULE:auth", "APPROVE", null));
        verify(dao).insertGrant(eq(1L), eq(100L), eq(20L), eq(6L), eq(1), eq("spec"), any());
        assertThrows(BizException.class, () -> service.vote(1, 20, 8,
                new ApprovalService.VoteCommand("MODULE:billing", "APPROVE", null)));
        assertEquals(List.of("MODULE:auth"), service.roundView(policy, round("PENDING", "[\"MODULE:auth\"]"))
                .get("selectedGroupKeys"));
    }

    @Test
    void partialUnknownPersistsBothKnownAndFallbackGroups() {
        classification = new ApprovalDao.ClassificationRow(5, 1, 100, 1, classification.inputDigest(), 3L,
                ChiefClassificationService.CAPABILITY_VERSION, "UNKNOWN",
                "{\"modules\":[\"auth\"],\"unknown\":true}", "{}", now, 30L);
        when(dao.findClassification(5)).thenReturn(classification);
        when(dao.findSuccessfulClassification(1, 100, 1)).thenReturn(classification);
        when(dao.nextRoundNo(1, 100)).thenReturn(1);
        when(dao.insertRound(1, 100, 6, 1, 1, "PENDING", 99, "[\"MODULE:auth\",\"FALLBACK\"]")).thenReturn(20L);
        when(dao.findRound(20)).thenReturn(round("PENDING", "[\"MODULE:auth\",\"FALLBACK\"]"));
        service.openRound(1, 100, 99);
        verify(dao).insertRound(1, 100, 6, 1, 1, "PENDING", 99, "[\"MODULE:auth\",\"FALLBACK\"]");
        verify(discussions).addApprover(1, 100, 7);
        verify(discussions).addApprover(1, 100, 10);
    }

    @Test
    void removedReviewerAndLegacyMissingGroupSnapshotCannotAuthorizeExecution() {
        votes("APPROVED", "[\"MODULE:auth\"]", List.of(
                new ApprovalDao.VoteRow(1, 20, "MODULE:auth", 7, "APPROVE", null, now)));
        when(dao.findActiveGrant(1, 100)).thenReturn(new ApprovalDao.GrantRow(30, 1, 100, 20, 6, 1,
                "spec", new Timestamp(System.currentTimeMillis() + 100_000), "ACTIVE", null));
        when(dao.materialAuthorIds(1, 100)).thenReturn(java.util.Set.of(7L));
        ApprovalService.DispatchDecision delivery = service.authorizeDelivery(1, 100L);
        assertTrue(delivery.allowed(), delivery.reason());
        when(dao.eligibleReviewerIds(eq(1L), anyCollection())).thenReturn(java.util.Set.of());
        assertEquals("APPROVER_ELIGIBILITY_CHANGED", service.authorizeDispatch(1, 100L, 900).reason());
        votes("APPROVED", null, List.of());
        assertFalse(service.authorizeDispatch(1, 100L, 900).allowed());
    }

    @Test
    void chiefUpgradeInvalidatesCachedClassificationAndPendingApproval() {
        when(dao.findReusableClassification(1, 100, 1, classification.inputDigest(),
                ChiefClassificationService.CAPABILITY_VERSION, 3, 30)).thenReturn(classification);
        assertNotNull(service.findReusableClassification(1, 100, 1, classification.inputDigest(),
                ChiefClassificationService.CAPABILITY_VERSION));
        when(chief.inspect(1)).thenReturn(new ChiefReadinessService.Readiness(true, 3L, 4L, null, 31L));
        when(chief.requireReady(1)).thenReturn(new ChiefReadinessService.Readiness(true, 3L, 4L, null, 31L));
        assertNull(service.findReusableClassification(1, 100, 1, classification.inputDigest(),
                ChiefClassificationService.CAPABILITY_VERSION));
        assertThrows(BizException.class, () -> service.freezeExecutionSpec(1, 100, 99));
    }

    @Test
    void staleChiefOrPolicyCannotBeRelabelledAtPersistence() {
        assertThrows(BizException.class, () -> service.recordClassification(1, 100, 0,
                new ApprovalService.ClassificationCommand("SUCCESS", classification.resultJson(), "{}",
                        classification.inputDigest(), ChiefClassificationService.CAPABILITY_VERSION, 1, 3L, 29L)));
        assertThrows(BizException.class, () -> service.recordClassification(1, 100, 0,
                new ApprovalService.ClassificationCommand("SUCCESS", classification.resultJson(), "{}",
                        classification.inputDigest(), ChiefClassificationService.CAPABILITY_VERSION, 2, 3L, 30L)));
        assertThrows(BizException.class, () -> service.recordClassification(1, 100, 0,
                new ApprovalService.ClassificationCommand("FAILED", "{\"inputComplete\":false,\"modules\":[],\"unknown\":true}", "{}",
                        classification.inputDigest(), ChiefClassificationService.CAPABILITY_VERSION, 1, 3L, 29L)));
        verify(dao, never()).insertClassification(anyLong(), anyLong(), anyInt(), anyString(), anyLong(),
                anyString(), anyString(), any(), any(), anyLong(), any());
    }

    @Test
    void guidanceCannotReuseAnExistingGrantAndRejectRemainsPossibleDuringChiefOutage() {
        assertEquals("GUIDANCE_REAPPROVAL_REQUIRED", service.authorizeGuidance(1, 100L).reason());
        votes("PENDING", "[\"MODULE:auth\"]", List.of(
                new ApprovalDao.VoteRow(1, 20, "MODULE:auth", 7, "REJECT", null, now)));
        when(chief.requireReady(1)).thenThrow(new IllegalStateException("offline"));
        service.vote(1, 20, 7, new ApprovalService.VoteCommand("MODULE:auth", "REJECT", "stop"));
        verify(dao).insertVote(eq(20L), eq("MODULE:auth"), eq(7L), eq("REJECT"), eq("stop"), anyLong());
    }

    @Test
    void aPackageBuiltFromAnotherApprovedSpecCannotUseTheCurrentGrant() {
        votes("APPROVED", "[\"MODULE:auth\"]", List.of(
                new ApprovalDao.VoteRow(1, 20, "MODULE:auth", 7, "APPROVE", null, now)));
        when(dao.findActiveGrant(1, 100)).thenReturn(new ApprovalDao.GrantRow(30, 1, 100, 20, 6, 1,
                "spec", new Timestamp(System.currentTimeMillis() + 100_000), "ACTIVE", null));
        assertEquals("PACKAGED_SPEC_CHANGED", service.authorizePackagedDispatch(1, 100L, 900, "old-spec").reason());
        assertEquals("PACKAGED_SPEC_CHANGED", service.authorizePackagedDispatch(1, 100L, 900, null).reason());
        verify(dao, never()).bindDispatch(anyLong(), anyLong(), anyLong(), anyString());
        assertEquals("spec", service.approvedFrozenSnapshot(1, 100).orElseThrow().contentDigest());
    }

    @Test
    void resubmissionTracksPendingInputChangesAndGrantValidity() {
        votes("PENDING", "[\"MODULE:auth\"]", List.of());
        when(dao.findLatestRound(1, 100)).thenReturn(round("PENDING", "[\"MODULE:auth\"]"));
        assertEquals(false, service.overview(1, 100).get("canSubmit"));
        when(discussions.workitemState(1, 100)).thenReturn(new DiscussionDao.WorkitemState(
                100, "new title", "approved content", "IN_PROGRESS", "doing", "doing", 3L, 3L, 77L));
        assertEquals(true, service.overview(1, 100).get("canSubmit"));
        when(discussions.workitemState(1, 100)).thenReturn(new DiscussionDao.WorkitemState(
                100, "approved title", "approved content", "IN_PROGRESS", "doing", "doing", 3L, 3L, 77L));
        votes("APPROVED", "[\"MODULE:auth\"]", List.of(
                new ApprovalDao.VoteRow(1, 20, "MODULE:auth", 7, "APPROVE", null, now)));
        when(dao.findLatestRound(1, 100)).thenReturn(round("APPROVED", "[\"MODULE:auth\"]"));
        when(dao.findActiveGrant(1, 100)).thenReturn(new ApprovalDao.GrantRow(30, 1, 100, 20, 6, 1,
                "spec", new Timestamp(System.currentTimeMillis() + 100_000), "ACTIVE", null));
        assertEquals(false, service.overview(1, 100).get("canSubmit"));
        when(dao.findActiveGrant(1, 100)).thenReturn(null);
        assertEquals(true, service.overview(1, 100).get("canSubmit"));
    }

    @Test
    void movingANewlineAcrossTitleAndBodyCannotPreserveTheApprovedDigest() {
        when(discussions.workitemState(1, 100)).thenReturn(new DiscussionDao.WorkitemState(
                100, "A\nB", "C", "IN_PROGRESS", "doing", "doing", 3L, 3L, 77L));
        String before = service.buildExecutionInput(1, 100, 1).inputDigest();
        when(discussions.workitemState(1, 100)).thenReturn(new DiscussionDao.WorkitemState(
                100, "A", "B\nC", "IN_PROGRESS", "doing", "doing", 3L, 3L, 77L));
        assertNotEquals(before, service.buildExecutionInput(1, 100, 1).inputDigest());
        String bodyDigest = service.buildExecutionInput(1, 100, 1).inputDigest();
        when(discussions.workitemState(1, 100)).thenReturn(new DiscussionDao.WorkitemState(
                100, "A", "B", "IN_PROGRESS", "doing", "doing", 3L, 3L, 77L));
        when(dao.findClarificationMd(1, 100)).thenReturn("C");
        when(dao.hasClarificationAuthor(1, 100, ApprovalService.digestOf("C"))).thenReturn(true);
        assertNotEquals(bodyDigest, service.buildExecutionInput(1, 100, 1).inputDigest());
    }

    @Test
    void configuredEditorCanApproveAfterAnotherPersonSubmitsTheRound() {
        votes("PENDING", "[\"MODULE:auth\"]", List.of());
        when(dao.materialAuthorIds(1, 100)).thenReturn(java.util.Set.of(7L));

        service.vote(1, 20, 7, new ApprovalService.VoteCommand("MODULE:auth", "APPROVE", null));

        verify(dao).insertVote(eq(20L), eq("MODULE:auth"), eq(7L), eq("APPROVE"), isNull(), anyLong());
    }

    @Test
    void frozenAuthorshipDoesNotDisqualifyAConfiguredReviewer() throws Exception {
        var payload = new ObjectMapper().readTree(spec.payloadJson());
        ((com.fasterxml.jackson.databind.node.ObjectNode) payload).putArray("inputAuthorIds").add(7L);
        spec = new ApprovalDao.SpecRow(6, 1, 100, 1, "spec", payload.toString(), "FROZEN", 99L, now);
        when(dao.findSpec(6)).thenReturn(spec);
        votes("PENDING", "[\"MODULE:auth\"]", List.of());

        service.vote(1, 20, 7, new ApprovalService.VoteCommand("MODULE:auth", "APPROVE", null));

        verify(dao).insertVote(eq(20L), eq("MODULE:auth"), eq(7L), eq("APPROVE"), isNull(), anyLong());
    }

    @ParameterizedTest
    @ValueSource(strings = {"N_OF_M", "ALL"})
    void ownApprovalCountsOnceAndStillRequiresTheConfiguredThreshold(String ruleType) {
        when(dao.listGroups(1)).thenReturn(List.of(
                new ApprovalDao.GroupRow(11, "MODULE:auth", ruleType, 2, 7L, false, false)));
        when(dao.memberIds(11)).thenReturn(List.of(7L, 8L));
        when(dao.materialAuthorIds(1, 100)).thenReturn(java.util.Set.of(7L));
        when(dao.updateRoundStatusIfPending(20, "APPROVED")).thenReturn(1);
        votes("PENDING", "[\"MODULE:auth\"]", List.of(
                new ApprovalDao.VoteRow(1, 20, "MODULE:auth", 7, "APPROVE", null, now)));

        service.vote(1, 20, 7, new ApprovalService.VoteCommand("MODULE:auth", "APPROVE", null));

        verify(dao, never()).insertGrant(anyLong(), anyLong(), anyLong(), anyLong(), anyInt(), anyString(), any());
        when(dao.listVotes(20)).thenReturn(List.of(
                new ApprovalDao.VoteRow(1, 20, "MODULE:auth", 7, "APPROVE", null, now),
                new ApprovalDao.VoteRow(2, 20, "MODULE:auth", 8, "APPROVE", null, now)));

        service.vote(1, 20, 8, new ApprovalService.VoteCommand("MODULE:auth", "APPROVE", null));

        verify(dao).insertGrant(eq(1L), eq(100L), eq(20L), eq(6L), eq(1), eq("spec"), any(Timestamp.class));
    }

    @Test
    void editingTheWorkitemDoesNotGrantMembershipInAnApprovalGroup() {
        when(dao.materialAuthorIds(1, 100)).thenReturn(java.util.Set.of(55L));
        votes("PENDING", "[\"MODULE:auth\"]", List.of());

        BizException failure = assertThrows(BizException.class, () -> service.vote(1, 20, 55,
                new ApprovalService.VoteCommand("MODULE:auth", "APPROVE", null)));

        assertEquals("approval.error.vote_not_member", failure.getMessageKey());
        verify(dao, never()).insertVote(anyLong(), anyString(), anyLong(), anyString(), any(), anyLong());
    }

    @Test
    void unknownClarificationAuthorshipFailsClosedOnlyWhenGoverned() {
        when(dao.findClarificationMd(1, 100)).thenReturn("legacy material");
        BizException denied = assertThrows(BizException.class, () -> service.buildExecutionInput(1, 100, 1));
        assertEquals("approval.error.clarification_author_missing", denied.getMessageKey());
        when(dao.hasClarificationAuthor(1, 100, ApprovalService.digestOf("legacy material"))).thenReturn(true);
        assertNotNull(service.buildExecutionInput(1, 100, 1));
        when(dao.hasClarificationAuthor(1, 100, ApprovalService.digestOf("legacy material"))).thenReturn(false);
        when(dao.lockPublished(1)).thenReturn(null);
        assertNotNull(service.buildExecutionInput(1, 100, 1));
    }
}
