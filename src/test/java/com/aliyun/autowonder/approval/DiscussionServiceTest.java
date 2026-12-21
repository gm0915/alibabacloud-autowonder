package com.aliyun.autowonder.approval;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.i18n.SystemMessages;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;

import java.sql.Timestamp;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DiscussionServiceTest {

    private final DiscussionDao dao = mock(DiscussionDao.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final ChiefReadinessService chief = mock(ChiefReadinessService.class);
    private final DiscussionService service = new DiscussionService(dao, events, chief);

    @org.junit.jupiter.api.BeforeEach
    void chiefReady() {
        when(chief.inspect(anyLong())).thenReturn(new ChiefReadinessService.Readiness(true, 3L, 4L, null));
    }

    @Test
    void onlyAgentMentionsExposeAnOnlineVersion() {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var human = mapper.valueToTree(new DiscussionService.Mention("HUMAN", 7L, "Alice"));
        assertEquals(3, human.size());
        assertFalse(human.has("versionId"));
        assertFalse(mapper.valueToTree(new DiscussionService.Mention("CHIEF", 3L, null)).has("versionId"));
        assertEquals(52L, mapper.valueToTree(new DiscussionService.Mention("AGENT", 8L, "QA", 52L))
                .path("versionId").asLong());
    }

    private static DiscussionDao.DiscussionRow row(long id, String lifecycle) {
        return new DiscussionDao.DiscussionRow(id, 1L, 100L, "key-" + id, lifecycle, 1L, null, null, 5L,
                new Timestamp(1_000L));
    }

    private static DiscussionDao.WorkitemState state(String category) {
        return new DiscussionDao.WorkitemState(100L, "标题", "正文", category, "doing", "进行中", 3L, 7L, 7L);
    }

    private static DiscussionDao.MessageRow message(long id, long sender, String content, Timestamp revokedAt) {
        return new DiscussionDao.MessageRow(id, 10L, "HUMAN", sender, "TEXT", content, null, null, "c" + id,
                new Timestamp(2_000L), revokedAt);
    }

    @Test
    void missingDiscussionOnlyReportsTheCurrentWorkspaceAndDoesNotJoin() {
        BizException failure = assertThrows(BizException.class, () -> service.join(1L, 5L, "unknown-key"));
        assertEquals("10404", failure.getCode());
        assertEquals("discussion not found: unknown-key", failure.getMessage());
        assertEquals("当前空间未找到该讨论，请确认空间和链接是否正确。",
                SystemMessages.render(failure.getMessageKey(), failure.getMessageArgs(), failure.getMessage(), Locale.CHINA));
        assertEquals("Discussion not found in the current workspace. Check the workspace and the link.",
                SystemMessages.render(failure.getMessageKey(), failure.getMessageArgs(), failure.getMessage(), Locale.US));
        verify(dao).findByKey(1L, "unknown-key");
        verifyNoMoreInteractions(dao);
    }

    @Test
    void chatAgentsAreScopedToTheOnlineVersionAndCannotBeSubstituted() {
        var agent = new DiscussionDao.ChatAgent(8L, "Reviewer", 52L);
        when(dao.chatAgent(1L, 8L, false)).thenReturn(agent);
        var mentions = List.of(new DiscussionService.Mention("AGENT", 8L, "Reviewer", 52L));
        assertSame(agent, service.requireChatAgent(1L, 8L, mentions, false));
        assertThrows(BizException.class, () -> service.requireChatAgent(2L, 8L, mentions, false));
        assertThrows(BizException.class, () -> service.requireChatAgent(1L, 8L,
                List.of(new DiscussionService.Mention("HUMAN", 8L, "Reviewer")), false));
        when(dao.chatAgent(1L, 8L, true)).thenReturn(new DiscussionDao.ChatAgent(8L, "Reviewer", 53L));
        var stale = assertThrows(BizException.class, () -> service.requireChatAgent(1L, 8L, mentions, true));
        assertTrue(SystemMessages.render(stale.getMessageKey(), stale.getMessageArgs(), stale.getMessage(), Locale.CHINA)
                .contains("当前空间的在线数字人"));
        assertTrue(SystemMessages.render(stale.getMessageKey(), stale.getMessageArgs(), stale.getMessage(), Locale.US)
                .contains("online worker in this workspace"));
    }

    @Test
    void agentMentionRequiresAnEligibleMatchingTokenAndCannotRequestChiefActions() {
        when(dao.findByKey(1L, "key-10")).thenReturn(row(10L, "OPEN"));
        when(dao.isParticipant(10L, 5L)).thenReturn(true);
        when(dao.workitemState(1L, 100L)).thenReturn(state("IN_PROGRESS"));
        when(dao.chatAgent(1L, 8L, true)).thenReturn(new DiscussionDao.ChatAgent(8L, "Reviewer", 52L));
        var mention = new DiscussionService.Mention("AGENT", 8L, "Reviewer", 52L);
        for (var command : List.of(
                new DiscussionService.PostCommand("@ReviewerX", "TEXT", null, null, "m", List.of(mention), null),
                new DiscussionService.PostCommand("@Reviewer", "TEXT", null, null, "m", List.of(mention), "PROPOSE"),
                new DiscussionService.PostCommand("@Reviewer", "TEXT", null, null, "m", List.of(mention, mention), null),
                new DiscussionService.PostCommand("@Reviewer", "TEXT", null, null, "m",
                        List.of(new DiscussionService.Mention("AGENT", 8L, "Reviewer", 51L)), null))) {
            assertThrows(BizException.class, () -> service.post(1L, 5L, "key-10", command));
        }
        verify(dao, atLeastOnce()).chatAgent(1L, 8L, true);
        verifyNoInteractions(events);
    }

    @Test
    void ensureReturnsExistingDiscussion() {
        DiscussionDao.DiscussionRow existing = row(10L, "OPEN");
        when(dao.findByWorkitem(1L, 100L)).thenReturn(existing);
        assertSame(existing, service.ensure(1L, 100L, 5L));
        verify(dao, never()).insertDiscussion(anyLong(), anyLong(), anyString(), anyLong());
    }

    @Test
    void ensureCreatesDiscussionWithCreatorAndSystemMessage() {
        when(dao.findByWorkitem(1L, 100L)).thenReturn(null);
        when(dao.workitemState(1L, 100L)).thenReturn(state("IN_PROGRESS"));
        when(dao.insertDiscussion(eq(1L), eq(100L), anyString(), eq(5L))).thenReturn(10L);
        when(dao.findById(10L)).thenReturn(row(10L, "OPEN"));

        DiscussionDao.DiscussionRow created = service.ensure(1L, 100L, 5L);

        assertEquals(10L, created.id());
        verify(dao).addParticipant(10L, 5L, "CREATOR");
        verify(dao).insertMessage(eq(1L), eq(10L), eq("SYSTEM"), eq(0L), eq("SYSTEM"), eq("discussion.created"),
                isNull(), isNull(), eq("system-created"), eq(1L));
    }

    @Test
    void ensureFallsBackToWinnerOnConcurrentInsert() {
        DiscussionDao.DiscussionRow existing = row(10L, "OPEN");
        when(dao.findByWorkitem(1L, 100L)).thenReturn(null);
        when(dao.lockByWorkitem(1L, 100L)).thenReturn(existing);
        when(dao.workitemState(1L, 100L)).thenReturn(state("IN_PROGRESS"));
        when(dao.insertDiscussion(eq(1L), eq(100L), anyString(), eq(5L)))
                .thenThrow(new DuplicateKeyException("duplicate"));

        assertSame(existing, service.ensure(1L, 100L, 5L));
    }

    @Test
    void nonParticipantCannotViewDiscussion() {
        when(dao.findByKey(1L, "abc")).thenReturn(row(10L, "OPEN"));
        when(dao.workitemState(1L, 100L)).thenReturn(state("IN_PROGRESS"));
        when(dao.isParticipant(10L, 5L)).thenReturn(false);

        assertThrows(BizException.class, () -> service.view(1L, 5L, "abc"));
    }

    @Test
    void activeWorkspaceMemberJoinsAsOrdinaryParticipantWithConsistentLockOrder() {
        when(dao.findByKey(1L, "abc")).thenReturn(row(10L, "OPEN"));
        when(dao.lockById(10L)).thenReturn(row(10L, "OPEN"));
        when(dao.isWorkspaceMember(1L, 8L)).thenReturn(true);

        service.join(1L, 8L, "abc");

        org.mockito.InOrder order = inOrder(dao);
        order.verify(dao).lockWorkitem(1L, 100L);
        order.verify(dao).lockById(10L);
        order.verify(dao).addParticipant(10L, 8L, "MEMBER");
        verifyNoInteractions(events);
    }

    @Test
    void repeatedJoinPreservesAnExistingCreatorOrApproverRole() {
        when(dao.findByKey(1L, "abc")).thenReturn(row(10L, "OPEN"));
        when(dao.isWorkspaceMember(1L, 5L)).thenReturn(true);
        when(dao.isParticipant(10L, 5L)).thenReturn(true);

        service.join(1L, 5L, "abc");
        service.join(1L, 5L, "abc");

        verify(dao, never()).addParticipant(anyLong(), anyLong(), anyString());
        verify(dao, never()).lockWorkitem(anyLong(), anyLong());
        verifyNoInteractions(events);
    }

    @Test
    void nonWorkspaceMemberCannotJoinEvenWithAnExistingDiscussionMembership() {
        when(dao.findByKey(1L, "abc")).thenReturn(row(10L, "OPEN"));
        when(dao.isParticipant(10L, 8L)).thenReturn(true);

        assertThrows(BizException.class, () -> service.join(1L, 8L, "abc"));

        verify(dao, never()).addParticipant(anyLong(), anyLong(), anyString());
    }

    @Test
    void shareKeyCannotJoinADiscussionFromAnotherWorkspace() {
        when(dao.findByKey(1L, "abc")).thenReturn(row(10L, "OPEN"));

        assertThrows(BizException.class, () -> service.join(2L, 8L, "abc"));

        verify(dao, never()).isWorkspaceMember(anyLong(), anyLong());
        verify(dao, never()).addParticipant(anyLong(), anyLong(), anyString());
    }

    @Test
    void joiningAClosedDiscussionDoesNotReopenIt() {
        when(dao.findByKey(1L, "abc")).thenReturn(row(10L, "READ_ONLY"));
        when(dao.lockById(10L)).thenReturn(row(10L, "READ_ONLY"));
        when(dao.isWorkspaceMember(1L, 8L)).thenReturn(true);

        service.join(1L, 8L, "abc");

        verify(dao).addParticipant(10L, 8L, "MEMBER");
        verify(dao, never()).updateLifecycle(anyLong(), anyString(), any());
    }

    @Test
    void participantSeesDiscussionAndSharePath() {
        when(dao.findByKey(1L, "abc")).thenReturn(row(10L, "OPEN"));
        when(dao.workitemState(1L, 100L)).thenReturn(state("IN_PROGRESS"));
        when(dao.isParticipant(10L, 5L)).thenReturn(true);
        when(dao.listParticipants(10L)).thenReturn(List.of());

        DiscussionService.DiscussionView view = service.view(1L, 5L, "abc");

        assertTrue(view.canWrite());
        assertEquals("/discussions/key-10?workspaceId=1", view.sharePath());
        assertEquals("标题", view.workitem().title());
    }

    @Test
    void readOnlyDiscussionRejectsWrites() {
        when(dao.findByKey(1L, "abc")).thenReturn(row(10L, "READ_ONLY"));
        when(dao.isParticipant(10L, 5L)).thenReturn(true);
        when(dao.workitemState(1L, 100L)).thenReturn(state("IN_PROGRESS"));

        assertThrows(BizException.class, () -> service.post(1L, 5L, "abc",
                new DiscussionService.PostCommand("hi", "TEXT", null, null, "c1")));
        verify(dao, never()).insertMessage(anyLong(), anyLong(), anyString(), anyLong(), anyString(), anyString(),
                any(), any(), anyString(), anyLong());
    }

    @Test
    void duplicateClientMessageReturnsOriginal() {
        when(dao.findByKey(1L, "abc")).thenReturn(row(10L, "OPEN"));
        when(dao.workitemState(1L, 100L)).thenReturn(state("IN_PROGRESS"));
        when(dao.isParticipant(10L, 5L)).thenReturn(true);
        when(dao.insertMessageIfOpen(anyLong(), anyLong(), anyString(), anyLong(), anyString(), anyString(), any(), any(),
                anyString(), anyLong())).thenThrow(new DuplicateKeyException("duplicate"));
        when(dao.findMessageByClientId(10L, "c1")).thenReturn(message(31L, 5L, "hi", null));

        DiscussionService.MessageView view = service.post(1L, 5L, "abc",
                new DiscussionService.PostCommand("hi", "TEXT", null, null, "c1"));

        assertEquals(31L, view.id());
        assertFalse(view.revoked());
    }

    @Test
    void messageValidationRejectsEmptyOrInvalidClientId() {
        when(dao.findByKey(1L, "abc")).thenReturn(row(10L, "OPEN"));
        when(dao.workitemState(1L, 100L)).thenReturn(state("IN_PROGRESS"));
        when(dao.isParticipant(10L, 5L)).thenReturn(true);

        assertThrows(BizException.class, () -> service.post(1L, 5L, "abc",
                new DiscussionService.PostCommand("", "TEXT", null, null, "c1")));
        assertThrows(BizException.class, () -> service.post(1L, 5L, "abc",
                new DiscussionService.PostCommand("hi", "TEXT", null, null, "bad id!")));
    }

    @Test
    void revokeRequiresOriginalSender() {
        when(dao.findByKey(1L, "abc")).thenReturn(row(10L, "OPEN"));
        when(dao.workitemState(1L, 100L)).thenReturn(state("IN_PROGRESS"));
        when(dao.isParticipant(10L, 5L)).thenReturn(true);
        when(dao.revokeMessage(10L, 31L, 5L)).thenReturn(0);

        assertThrows(BizException.class, () -> service.revoke(1L, 5L, "abc", 31L));
    }

    @Test
    void terminalWorkitemClosesDiscussionAndEmitsEvent() {
        DiscussionDao.DiscussionRow open = row(10L, "OPEN");
        DiscussionDao.DiscussionRow closed = row(10L, "READ_ONLY");
        when(dao.findByKey(1L, "abc")).thenReturn(open);
        when(dao.workitemState(1L, 100L)).thenReturn(state("DONE"));
        when(dao.updateLifecycle(10L, "READ_ONLY", "WORKITEM_DELIVERED")).thenReturn(closed);
        when(dao.isParticipant(10L, 5L)).thenReturn(true);
        when(dao.listParticipants(10L)).thenReturn(List.of());

        DiscussionService.DiscussionView view = service.view(1L, 5L, "abc");

        assertFalse(view.canWrite());
        assertEquals("READ_ONLY", view.discussion().lifecycle());
        verify(events).publishEvent(any(DiscussionClosedEvent.class));
    }

    @Test
    void canceledWorkitemUsesCancelReason() {
        when(dao.findByKey(1L, "abc")).thenReturn(row(10L, "OPEN"));
        when(dao.workitemState(1L, 100L)).thenReturn(state("CANCELED"));
        when(dao.updateLifecycle(10L, "READ_ONLY", "WORKITEM_CANCELED")).thenReturn(row(10L, "READ_ONLY"));
        when(dao.isParticipant(10L, 5L)).thenReturn(true);
        when(dao.listParticipants(10L)).thenReturn(List.of());

        service.view(1L, 5L, "abc");

        verify(dao).updateLifecycle(10L, "READ_ONLY", "WORKITEM_CANCELED");
    }

    @Test
    void searchRejectsBlankKeyword() {
        when(dao.findByKey(1L, "abc")).thenReturn(row(10L, "OPEN"));
        when(dao.workitemState(1L, 100L)).thenReturn(state("IN_PROGRESS"));
        when(dao.isParticipant(10L, 5L)).thenReturn(true);

        assertThrows(BizException.class, () -> service.search(1L, 5L, "abc", " ", null, null, null, 10));
    }

    @Test
    void searchHidesRevokedMessageContent() {
        when(dao.findByKey(1L, "abc")).thenReturn(row(10L, "OPEN"));
        when(dao.workitemState(1L, 100L)).thenReturn(state("IN_PROGRESS"));
        when(dao.isParticipant(10L, 5L)).thenReturn(true);
        when(dao.searchMessages(eq(10L), eq("hi"), isNull(), isNull(), isNull(), eq(11)))
                .thenReturn(List.of(message(31L, 5L, "hi", new Timestamp(9_000L))));

        DiscussionService.SearchResult result = service.search(1L, 5L, "abc", "hi", null, null, null, 10);

        assertEquals(1, result.messages().size());
        assertTrue(result.messages().get(0).revoked());
        assertNull(result.messages().get(0).content());
    }

    @Test
    void messagesMarkLatestAsRead() {
        when(dao.findByKey(1L, "abc")).thenReturn(row(10L, "OPEN"));
        when(dao.workitemState(1L, 100L)).thenReturn(state("IN_PROGRESS"));
        when(dao.isParticipant(10L, 5L)).thenReturn(true);
        when(dao.listMessages(10L, null, 30)).thenReturn(List.of(message(31L, 8L, "hi", null)));

        List<DiscussionService.MessageView> views = service.messages(1L, 5L, "abc", null, 30);

        assertEquals(1, views.size());
        verify(dao).touchRead(10L, 5L, 31L);
    }

    @Test
    void reopenIsRejectedForTerminalWorkitem() {
        when(dao.findByKey(1L, "abc")).thenReturn(row(10L, "READ_ONLY"));
        when(dao.workitemState(1L, 100L)).thenReturn(state("DONE"));
        when(dao.isParticipant(10L, 5L)).thenReturn(true);

        assertThrows(BizException.class, () -> service.reopen(1L, 5L, "abc"));
    }

    @Test
    void reopenRestoresOpenLifecycleForWorkingWorkitem() {
        DiscussionDao.DiscussionRow readonly = row(10L, "READ_ONLY");
        DiscussionDao.DiscussionRow reopened = row(10L, "OPEN");
        when(dao.findByKey(1L, "abc")).thenReturn(readonly);
        when(dao.workitemState(1L, 100L)).thenReturn(state("IN_PROGRESS"));
        when(dao.isParticipant(10L, 5L)).thenReturn(true);
        when(dao.updateLifecycle(10L, "OPEN", null)).thenReturn(reopened);

        assertEquals("OPEN", service.reopen(1L, 5L, "abc").lifecycle());
    }

    @Test
    void addApproverEnsuresDiscussionAndParticipant() {
        when(dao.findByWorkitem(1L, 100L)).thenReturn(row(10L, "OPEN"));

        service.addApprover(1L, 100L, 8L);

        verify(dao).addParticipant(10L, 8L, "APPROVER");
    }
}
