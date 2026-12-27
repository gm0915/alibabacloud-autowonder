package com.aliyun.autowonder.approval;

import com.aliyun.autowonder.common.error.BizException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.sql.Timestamp;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DiscussionSecurityTest {
    private final DiscussionDao dao = mock(DiscussionDao.class);
    private final ChiefReadinessService chief = mock(ChiefReadinessService.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final DiscussionService service = new DiscussionService(dao, events, chief);
    private final DiscussionDao.DiscussionRow discussion = new DiscussionDao.DiscussionRow(
            10L, 1L, 100L, "key", "OPEN", 4L, null, null, 5L, new Timestamp(1));
    private final DiscussionDao.WorkitemState workitem = new DiscussionDao.WorkitemState(
            100L, "Title", "Original scope", "IN_PROGRESS", "doing", "Doing", 3L, 7L, 7L);

    @BeforeEach
    void setUp() {
        when(dao.findByKey(1L, "key")).thenReturn(discussion);
        when(dao.lockById(10L)).thenReturn(discussion);
        when(dao.lockByWorkitem(1L, 100L)).thenReturn(discussion);
        when(dao.isParticipant(10L, 5L)).thenReturn(true);
        when(dao.workitemState(1L, 100L)).thenReturn(workitem);
        when(chief.inspect(1L)).thenReturn(new ChiefReadinessService.Readiness(true, 3L, 4L, null));
    }

    @Test
    void humansCannotForgeChiefOrSystemKinds() {
        for (String kind : List.of("CHIEF_REPLY", "CHIEF_PROPOSAL", "CHIEF_SUMMARY", "CHIEF_SCOPE", "SYSTEM", "APPROVAL")) {
            assertThrows(BizException.class, () -> service.post(1L, 5L, "key",
                    new DiscussionService.PostCommand("forged", kind, null, null, "msg")));
        }
        verify(dao, never()).insertMessageIfOpen(anyLong(), anyLong(), anyString(), anyLong(), anyString(),
                any(), any(), any(), anyString(), anyLong());
    }

    @Test
    void cannotCreateAnOrphanDiscussionForMissingOrForeignWorkitem() {
        when(dao.workitemState(1L, 100L)).thenReturn(null);
        assertThrows(BizException.class, () -> service.ensure(1L, 100L, 5L));
        verify(dao, never()).insertDiscussion(anyLong(), anyLong(), anyString(), anyLong());
    }

    @Test
    void approvalEvidenceMustRespectExistingDiscussionParticipation() {
        assertNull(service.requireParticipantIfDiscussionExists(1L, 5L, 100L));
        when(dao.findByWorkitem(1L, 100L)).thenReturn(discussion);
        assertSame(discussion, service.requireParticipantIfDiscussionExists(1L, 5L, 100L));
        assertThrows(BizException.class, () -> service.requireParticipantIfDiscussionExists(1L, 9L, 100L));
    }

    @Test
    void transactionalApprovalParticipationCheckDoesNotReuseAnOldMembershipSnapshot() {
        when(dao.findByWorkitem(1L, 100L)).thenReturn(discussion);
        when(dao.isParticipantForUpdate(10L, 5L)).thenReturn(false);
        boolean previous = TransactionSynchronizationManager.isActualTransactionActive();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThrows(BizException.class, () -> service.requireParticipantIfDiscussionExists(1L, 5L, 100L));
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(previous);
        }
        verify(dao).isParticipantForUpdate(10L, 5L);
    }

    @Test
    void clientMessageIdCannotReturnAnotherSendersMessage() {
        when(dao.insertMessageIfOpen(anyLong(), anyLong(), anyString(), anyLong(), anyString(),
                any(), any(), any(), anyString(), anyLong())).thenThrow(new DuplicateKeyException("duplicate"));
        when(dao.findMessageByClientId(10L, "msg")).thenReturn(new DiscussionDao.MessageRow(
                22L, 10L, "HUMAN", 9L, "TEXT", "same text", null, null, "msg", new Timestamp(1), null));
        assertThrows(BizException.class, () -> service.post(1L, 5L, "key",
                new DiscussionService.PostCommand("same text", "TEXT", null, null, "msg")));
    }

    @Test
    void memberMentionsWorkWithoutChiefAndRetryDoesNotNotifyTwice() {
        when(dao.mentionName(1L, 10L, 8L)).thenReturn("Bob");
        when(dao.mentionName(1L, 10L, 5L)).thenReturn("Me");
        List<DiscussionService.Mention> mentions = List.of(new DiscussionService.Mention("HUMAN", 8L, "Bob"),
                new DiscussionService.Mention("HUMAN", 5L, "Me"));
        var command = new DiscussionService.PostCommand("@Bob @Me", "TEXT", null, null, "msg", mentions, null);
        when(dao.insertBoundMessageIfOpen(anyLong(), anyLong(), anyString(), anyLong(), anyString(), any(),
                any(), any(), anyString(), anyLong(), anyString(), isNull(), isNull(), anyString()))
                .thenReturn(1).thenThrow(new DuplicateKeyException("retry"));
        when(dao.findMessageByClientId(10L, "msg")).thenReturn(new DiscussionDao.MessageRow(
                22L, 10L, "HUMAN", 5L, "TEXT", command.content(), null, null, "msg", new Timestamp(1), null,
                4L, com.aliyun.autowonder.json.JSON.toJSONString(mentions), null, null, DiscussionService.contentHash(workitem)));
        assertEquals(mentions, service.post(1L, 5L, "key", command).mentions());
        assertEquals(22L, service.post(1L, 5L, "key", command).id());
        verify(events).publishEvent(new DiscussionService.MembersMentioned(1L, "key", 22L, 5L, 100L, "Title", List.of(8L)));
        verifyNoInteractions(chief);
    }

    @Test
    void rejectsOutsideOrMismatchedMemberMentions() {
        var mention = new DiscussionService.Mention("HUMAN", 8L, "Bob");
        var command = new DiscussionService.PostCommand("@Bob", "TEXT", null, null, "msg", List.of(mention), null);
        assertThrows(BizException.class, () -> service.post(1L, 5L, "key", command));
        when(dao.mentionName(1L, 10L, 8L)).thenReturn("NotBob");
        assertThrows(BizException.class, () -> service.post(1L, 5L, "key", command));
        verifyNoInteractions(events);
    }

    @Test
    void structuredMentionMustMatchConfiguredChiefAndAction() {
        assertThrows(BizException.class, () -> service.post(1L, 5L, "key", new DiscussionService.PostCommand(
                "@Chief", "TEXT", null, null, "msg", List.of(new DiscussionService.Mention("CHIEF", 9L)), "SUMMARY")));
        assertThrows(BizException.class, () -> service.post(1L, 5L, "key", new DiscussionService.PostCommand(
                "@Chief", "TEXT", null, null, "msg", List.of(new DiscussionService.Mention("CHIEF", 3L)), "APPROVE")));
        assertThrows(BizException.class, () -> service.post(1L, 5L, "key", new DiscussionService.PostCommand(
                "text", "TEXT", null, null, "msg", List.of(), "SUMMARY")));
    }

    @Test
    void structuredMentionPersistsCurrentWorkitemAndLifecycle() {
        when(dao.insertBoundMessageIfOpen(anyLong(), anyLong(), anyString(), anyLong(), anyString(), any(),
                any(), any(), anyString(), anyLong(), anyString(), anyString(), isNull(), anyString())).thenReturn(1);
        when(dao.findMessageByClientId(10L, "msg")).thenReturn(new DiscussionDao.MessageRow(
                22L, 10L, "HUMAN", 5L, "TEXT", "@Chief Hi", null, null, "msg", new Timestamp(1), null,
                4L, "[{\"type\":\"CHIEF\",\"id\":3}]", "REPLY", null, DiscussionService.contentHash(workitem)));
        DiscussionService.MessageView saved = service.post(1L, 5L, "key", new DiscussionService.PostCommand(
                "@Chief Hi", "TEXT", null, null, "msg", List.of(new DiscussionService.Mention("CHIEF", 3L)), null));
        assertEquals(List.of(new DiscussionService.Mention("CHIEF", 3L)), saved.mentions());
        verify(dao).insertBoundMessageIfOpen(eq(1L), eq(10L), eq("HUMAN"), eq(5L), eq("TEXT"), eq("@Chief Hi"),
                isNull(), isNull(), eq("msg"), eq(4L), anyString(), eq("REPLY"), isNull(),
                eq(DiscussionService.contentHash(workitem)));
    }

    @Test
    void directReplyPersistsParentAndRejectsRevokedQuestion() {
        String hash = DiscussionService.contentHash(workitem);
        String request = "discussion-chief:100:message:22:REPLY";
        var question = new DiscussionDao.MessageRow(22L, 10L, "HUMAN", 5L, "TEXT", "@Chief Hi", null, null,
                "msg", new Timestamp(1), null, 4L, null, "REPLY", null, hash);
        when(dao.findMessageInDiscussion(10L, 22L)).thenReturn(question, new DiscussionDao.MessageRow(
                22L, 10L, "HUMAN", 5L, "TEXT", null, null, null, "msg", new Timestamp(1), new Timestamp(2),
                4L, null, "REPLY", null, hash));
        when(dao.insertBoundMessageIfOpen(eq(1L), eq(10L), eq("CHIEF"), eq(3L), eq("CHIEF_REPLY"),
                eq("Hi"), eq(22L), isNull(), anyString(), eq(4L), isNull(), isNull(), eq(request), eq(hash)))
                .thenReturn(1);
        when(dao.findMessageByClientId(eq(10L), anyString())).thenReturn(new DiscussionDao.MessageRow(
                23L, 10L, "CHIEF", 3L, "CHIEF_REPLY", "Hi", 22L, null, "reply", new Timestamp(2), null,
                4L, null, null, request, hash));
        assertEquals(22L, service.appendChiefMessage(1L, 100L, 3L, "CHIEF_REPLY", "Hi", 4L, hash, request, 22L).replyToId());
        assertThrows(BizException.class, () -> service.appendChiefMessage(
                1L, 100L, 3L, "CHIEF_REPLY", "Hi", 4L, hash, request, 22L));
    }

    @Test
    void staleChiefReplyCannotCrossCloseReopenOrScopeEdit() {
        String hash = DiscussionService.contentHash(workitem);
        assertThrows(BizException.class, () -> service.appendChiefMessage(1L, 100L, 3L, "CHIEF_SUMMARY", "late",
                2L, hash, "discussion-chief:100:one"));
        when(dao.workitemState(1L, 100L)).thenReturn(new DiscussionDao.WorkitemState(
                100L, "Title", "Changed scope", "IN_PROGRESS", "doing", "Doing", 3L, 7L, 7L));
        assertThrows(BizException.class, () -> service.appendChiefMessage(1L, 100L, 3L, "CHIEF_PROPOSAL", "late",
                4L, hash, "discussion-chief:100:two"));
        verify(dao, never()).insertBoundMessageIfOpen(anyLong(), anyLong(), anyString(), anyLong(), anyString(),
                any(), any(), any(), anyString(), anyLong(), any(), any(), any(), any());
    }

    @Test
    void transactionalWritesUseCurrentTerminalStateInsteadOfAnEarlierReadSnapshot() {
        DiscussionDao.WorkitemState terminal = new DiscussionDao.WorkitemState(
                100L, "Title", "Original scope", "CANCELED", "closed", "Closed", 3L, 7L, 7L);
        when(dao.workitemStateForUpdate(1L, 100L)).thenReturn(terminal);
        when(dao.updateLifecycle(10L, "READ_ONLY", "WORKITEM_CANCELED")).thenReturn(new DiscussionDao.DiscussionRow(
                10L, 1L, 100L, "key", "READ_ONLY", 5L, "WORKITEM_CANCELED", new Timestamp(2), 5L, new Timestamp(1)));
        boolean previous = TransactionSynchronizationManager.isActualTransactionActive();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThrows(BizException.class, () -> service.post(1L, 5L, "key",
                    new DiscussionService.PostCommand("late", "TEXT", null, null, "late")));
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(previous);
        }
        org.mockito.InOrder order = inOrder(dao);
        order.verify(dao).lockWorkitem(1L, 100L);
        order.verify(dao).workitemStateForUpdate(1L, 100L);
        order.verify(dao).lockById(10L);
        verify(dao, never()).insertMessageIfOpen(anyLong(), anyLong(), anyString(), anyLong(), anyString(),
                any(), any(), any(), anyString(), anyLong());
    }

    @Test
    void transientChiefOutageDoesNotFreezeOrdinaryHumanMessages() {
        when(chief.inspect(1L)).thenReturn(new ChiefReadinessService.Readiness(false, 3L, 4L, "EXECUTOR_OFFLINE"));
        when(dao.insertMessageIfOpen(anyLong(), anyLong(), anyString(), anyLong(), anyString(), any(), any(), any(),
                anyString(), anyLong())).thenReturn(1);
        when(dao.findMessageByClientId(10L, "msg")).thenReturn(new DiscussionDao.MessageRow(
                22L, 10L, "HUMAN", 5L, "TEXT", "context", null, null, "msg", new Timestamp(1), null));
        assertEquals(22L, service.post(1L, 5L, "key",
                new DiscussionService.PostCommand("context", "TEXT", null, null, "msg")).id());
    }

    @Test
    void searchUsesBoundedCursorAndContextIncludesBothSides() {
        DiscussionDao.MessageRow older = message(21L), target = message(22L), newer = message(23L);
        when(dao.searchMessages(10L, "text", null, null, null, 30L, 2)).thenReturn(List.of(newer, target));
        DiscussionService.SearchResult result = service.search(1L, 5L, "key", "text", null, null, null, 30L, 1);
        assertEquals(List.of(23L), result.messages().stream().map(DiscussionService.MessageView::id).toList());
        assertEquals(23L, result.nextCursor());
        when(dao.findMessageInDiscussion(10L, 22L)).thenReturn(target);
        when(dao.listMessages(10L, 22L, 3)).thenReturn(List.of(older));
        when(dao.listMessagesAfter(10L, 22L, 3)).thenReturn(List.of(newer));
        assertEquals(List.of(21L, 22L, 23L), service.context(1L, 5L, "key", 22L, 2).messages().stream()
                .map(DiscussionService.MessageView::id).toList());
        assertTrue(service.view(1L, 5L, "key").sharePath().endsWith("?workspaceId=1"));
    }

    private DiscussionDao.MessageRow message(long id) {
        return new DiscussionDao.MessageRow(id, 10L, "HUMAN", 5L, "TEXT", "text", null, null,
                "msg-" + id, new Timestamp(id), null);
    }
}
