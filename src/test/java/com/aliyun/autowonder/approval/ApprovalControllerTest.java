package com.aliyun.autowonder.approval;

import com.aliyun.autowonder.context.AutoWonderContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.web.context.request.async.WebAsyncTask;

import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ApprovalControllerTest {

    private final DiscussionService discussions = mock(DiscussionService.class);
    private final DiscussionAttachmentService attachments = mock(DiscussionAttachmentService.class);
    private final DiscussionChiefService discussionChief = mock(DiscussionChiefService.class);
    private final ApprovalService approvals = mock(ApprovalService.class);
    private final ChiefClassificationService classification = mock(ChiefClassificationService.class);
    private final ChiefHttpRequests chiefHttp = new ChiefHttpRequests(mock(AsyncTaskExecutor.class));
    private final DiscussionController discussionController =
            new DiscussionController(discussions, attachments, discussionChief, chiefHttp, mock(DiscussionFiles.class));
    private final ApprovalController approvalController = new ApprovalController(approvals, classification, chiefHttp);

    @SuppressWarnings("unchecked")
    private static <T> T await(WebAsyncTask<T> task) throws Exception {
        var executor = Executors.newSingleThreadExecutor();
        try { return (T) executor.submit(task.getCallable()).get(5, TimeUnit.SECONDS); }
        finally { executor.shutdownNow(); }
    }

    @BeforeEach
    void setUp() {
        AutoWonderContext.get().setUserId(5L);
        AutoWonderContext.get().setCurrentWorkspaceId(1L);
    }

    @AfterEach
    void tearDown() {
        AutoWonderContext.destroy();
    }

    private static DiscussionDao.DiscussionRow row() {
        return new DiscussionDao.DiscussionRow(10L, 1L, 100L, "key-a", "OPEN", 1L, null, null, 5L,
                new Timestamp(1L));
    }

    @Test
    void discussionEndpointsDelegateWithRequestIdentity() {
        when(discussions.listMine(1L, 5L, 50)).thenReturn(List.of());
        when(discussions.ensure(1L, 100L, 5L)).thenReturn(row());
        when(discussions.view(1L, 5L, "key-a")).thenReturn(null);
        when(discussions.messages(1L, 5L, "key-a", null, 30)).thenReturn(List.of());
        when(discussions.post(eq(1L), eq(5L), eq("key-a"), any())).thenReturn(null);
        when(discussions.search(eq(1L), eq(5L), eq("key-a"), eq("hi"), eq(7L), any(Timestamp.class),
                any(Timestamp.class), isNull(), eq(20))).thenReturn(null);
        when(discussions.reopen(1L, 5L, "key-a")).thenReturn(row());

        assertTrue(discussionController.list(50).isSuccess());
        assertEquals("key-a", discussionController.ensure(100L).getData().discussionKey());
        assertNull(discussionController.get("key-a").getData());
        assertTrue(discussionController.join("key-a").getData());
        verify(discussions).join(1L, 5L, "key-a");
        assertEquals(0, discussionController.messages("key-a", null, 30).getData().size());
        assertNull(discussionController.post("key-a",
                new DiscussionController.PostMessageRequest("hi", "TEXT", null, null, "c1", List.of(), null)).getData());
        assertTrue(discussionController.revoke("key-a", 31L).getData());
        assertNull(discussionController.search("key-a", "hi", 7L, 10L, 20L, null, 20).getData());
        assertEquals("OPEN", discussionController.reopen("key-a").getData().lifecycle());

        verify(discussions).revoke(1L, 5L, "key-a", 31L);
        verify(discussions).post(1L, 5L, "key-a",
                new DiscussionService.PostCommand("hi", "TEXT", null, null, "c1"));
    }

    @Test
    void attachmentEndpointsDelegateWithRequestIdentity() throws Exception {
        org.springframework.web.multipart.MultipartFile[] files = {
                new org.springframework.mock.web.MockMultipartFile("files", "a.txt", "text/plain", "hi".getBytes())};
        when(attachments.upload(1L, 5L, "key-a", files)).thenReturn(List.of(
                new DiscussionAttachmentService.AttachmentView(77L, "a.txt", 2L)));
        when(attachments.downloadUrl(1L, 5L, "key-a", 77L)).thenReturn("https://artifact/a");

        assertEquals(77L, discussionController.uploadAttachments("key-a", files).getData().get(0).id());
        assertEquals("https://artifact/a", discussionController.attachmentLink("key-a", 77L).getData());
        verify(attachments).upload(1L, 5L, "key-a", files);
        verify(attachments).downloadUrl(1L, 5L, "key-a", 77L);
    }

    @Test
    void discussionCollaborationEndpointsDelegate() throws Exception {
        when(discussions.inviteParticipant(1L, 5L, "key-a", 8L)).thenReturn(
                List.of(new DiscussionDao.ParticipantRow(8L, "MEMBER")));
        when(discussions.removeParticipant(1L, 5L, "key-a", 8L)).thenReturn(List.of());
        when(discussions.message(1L, 5L, "key-a", 31L)).thenReturn(null);
        when(discussions.searchMine(eq(1L), eq(5L), eq("hi"), isNull(), isNull(), isNull(), isNull(), eq(20)))
                .thenReturn(new DiscussionService.CrossSearchResult(List.of(), "hi", null));
        when(discussionChief.ask(1L, 5L, "key-a", "SUMMARY", null, false)).thenReturn(Map.of());
        when(discussionChief.summaries(1L, 5L, "key-a")).thenReturn(List.of());
        when(discussionChief.proposals(1L, 5L, "key-a")).thenReturn(List.of());
        when(discussionChief.adopt(1L, 5L, "key-a", 41L)).thenReturn(Map.of());

        assertEquals(1, discussionController.inviteParticipant("key-a",
                new DiscussionController.InviteParticipantRequest(8L)).getData().size());
        assertEquals(0, discussionController.removeParticipant("key-a", 8L).getData().size());
        assertNull(discussionController.message("key-a", 31L).getData());
        assertEquals(0, discussionController.searchMine("hi", null, null, null, null, 20).getData().messages().size());
        assertTrue(await(discussionController.chief("key-a", new DiscussionController.ChiefRequest("SUMMARY", null, false)))
                .getData().isEmpty());
        assertEquals(0, discussionController.summaries("key-a").getData().size());
        assertEquals(0, discussionController.proposals("key-a").getData().size());
        assertTrue(discussionController.adoptProposal("key-a", 41L).getData().isEmpty());
    }

    @Test
    void approvalEndpointsDelegateWithRequestIdentity() throws Exception {
        ApprovalService.PolicyView policy = new ApprovalService.PolicyView(1, "init", null, List.of(), List.of(),
                new ChiefReadinessService.Readiness(true, 3L, 4L, null));
        when(approvals.currentPolicy(1L)).thenReturn(Optional.of(policy));
        when(approvals.publish(eq(1L), eq(5L), any())).thenReturn(policy);
        when(approvals.overview(1L, 100L, 5L)).thenReturn(Map.of());
        when(approvals.freezeExecutionSpec(1L, 100L, 5L)).thenReturn(null);
        when(approvals.openRound(1L, 100L, 5L)).thenReturn(Map.of());
        when(approvals.vote(eq(1L), eq(20L), eq(5L), any())).thenReturn(Map.of());
        when(approvals.revokeGrant(1L, 50L, 5L, "manual")).thenReturn(Map.of());
        when(approvals.validatePolicyDraft(eq(1L), any())).thenReturn(
                new ApprovalService.PolicyValidation(true, List.of(), List.of(), List.of(), List.of()));
        ApprovalService.ClassificationView classificationView = new ApprovalService.ClassificationView(
                9L, 1, "SUCCESS", "{}", "d", "v1", 3L, 1L);
        when(classification.classify(1L, 100L, 5L)).thenReturn(classificationView);

        assertEquals(1, approvalController.policy().getData().version());
        assertTrue(approvalController.validatePolicy(
                new ApprovalService.PublishPolicyRequest("x", List.of(), List.of())).getData().valid());
        assertEquals(9L, await(approvalController.classify(100L)).getData().id());
        verify(classification).classify(1L, 100L, 5L);
        assertEquals(1, approvalController.publish(
                new ApprovalService.PublishPolicyRequest("x", List.of(), List.of())).getData().version());
        assertTrue(approvalController.overview(100L).getData().isEmpty());
        verify(approvals).overview(1L, 100L, 5L);
        assertNull(approvalController.freeze(100L).getData());
        assertTrue(approvalController.openRound(100L).getData().isEmpty());
        assertTrue(approvalController.vote(20L,
                new ApprovalService.VoteCommand("MODULE:auth", "APPROVE", null)).getData().isEmpty());
        assertTrue(approvalController.revoke(50L, null).getData().isEmpty());
        approvalController.revoke(50L, new ApprovalController.RevokeRequest("stop"));
        verify(approvals).revokeGrant(1L, 50L, 5L, "stop");
    }

    @Test
    void missingPolicyReturnsEmptyData() {
        when(approvals.currentPolicy(1L)).thenReturn(Optional.empty());
        assertNull(approvalController.policy().getData());
    }
}
