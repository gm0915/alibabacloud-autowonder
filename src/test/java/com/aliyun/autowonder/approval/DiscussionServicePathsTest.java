package com.aliyun.autowonder.approval;

import com.aliyun.autowonder.common.error.BizException;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

import java.sql.Timestamp;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DiscussionServicePathsTest {

    private final DiscussionDao dao = mock(DiscussionDao.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final ChiefReadinessService chief = mock(ChiefReadinessService.class);
    private final DiscussionService service = new DiscussionService(dao, events, chief);

    @org.junit.jupiter.api.BeforeEach
    void chiefReady() {
        when(chief.inspect(anyLong())).thenReturn(new ChiefReadinessService.Readiness(true, 3L, 4L, null));
    }

    private static DiscussionDao.DiscussionRow row(String lifecycle) {
        return new DiscussionDao.DiscussionRow(10L, 1L, 100L, "key-a", lifecycle, 1L, null, null, 5L,
                new Timestamp(1L));
    }

    private static DiscussionDao.WorkitemState state(String category) {
        return new DiscussionDao.WorkitemState(100L, "t", "c", category, "doing", "进行中", 3L, 7L, 7L);
    }

    private DiscussionDao.MessageRow speech(long id, long time, Long replyTo) {
        return new DiscussionDao.MessageRow(id, 10L, "HUMAN", 5L, "TEXT", "message-" + id, replyTo,
                null, "m" + id, new Timestamp(time), null, 1L, null, null, null, null);
    }

    @Test
    void summaryPagesBackBeyondThirtyAndFollowsRepliesAcrossPauses() {
        var discussion = row("OPEN");
        when(dao.isParticipant(10L, 5L)).thenReturn(true);
        when(dao.isWorkspaceMember(1L, 5L)).thenReturn(true);
        long now = 50_000_000L;
        when(dao.summaryPage(discussion, 80L, false, 64)).thenReturn(java.util.stream.LongStream.range(0, 64)
                .mapToObj(n -> speech(80 - n, now - n, n == 0 ? 2L : null)).toList());
        when(dao.summaryPage(discussion, 16L, false, 64)).thenReturn(List.of(
                speech(16L, now - 64, null), speech(15L, 200L, null)));
        when(dao.findMessageInDiscussion(10L, 2L)).thenReturn(speech(2, 100L, null));
        var result = service.summaryRound(discussion, 5L, 80L, false);
        assertEquals(65, result.messages().size());
        assertEquals(16L, result.messages().getFirst().id());
        assertEquals(80L, result.messages().getLast().id());
        assertEquals(2L, result.references().getFirst().id());
        when(dao.findMessageInDiscussion(10L, 2L)).thenReturn(null);
        assertTrue(service.summaryRound(discussion, 5L, 80L, false).references().isEmpty());
    }

    @Test
    void sameGapDependsOnConversationCadenceAndOvernightRepliesStayConnected() {
        var discussion = row("OPEN");
        when(dao.isParticipant(10L, 5L)).thenReturn(true);
        when(dao.isWorkspaceMember(1L, 5L)).thenReturn(true);
        long minute = 60_000L;
        when(dao.summaryPage(discussion, Long.MAX_VALUE, false, 64))
                .thenReturn(List.of(speech(5, 63*minute, null), speech(4, 62*minute, null),
                        speech(3, 61*minute, null), speech(2, 60*minute, null), speech(1, 0, null)))
                .thenReturn(List.of(speech(5, 120*minute, null), speech(4, 100*minute, null),
                        speech(3, 80*minute, null), speech(2, 60*minute, null), speech(1, 0, null)))
                .thenReturn(List.of(speech(5, 720*minute, 4L), speech(4, 0, null)));
        assertEquals(4, service.summaryRound(discussion, 5L, null, false).messages().size());
        assertEquals(5, service.summaryRound(discussion, 5L, null, false).messages().size());
        assertEquals(2, service.summaryRound(discussion, 5L, null, false).messages().size());
    }

    @Test
    void syncStopsAtPreviousPublicationAndReturnsItOnRetryWithoutNewSpeech() {
        var discussion = row("OPEN");
        var published = new DiscussionDao.MessageRow(8L, 10L, "CHIEF", 3L, "CHIEF_SUMMARY", "previous",
                null, null, "chief-8", new Timestamp(8L), null, 1L, null, null, "discussion-chief:100:comment:key", null);
        assertThrows(BizException.class, () -> service.summaryRound(discussion, 5L, null, true));
        when(dao.isParticipant(10L, 5L)).thenReturn(true);
        when(dao.isWorkspaceMember(1L, 5L)).thenReturn(true);
        when(dao.summaryPage(discussion, Long.MAX_VALUE, true, 64))
                .thenReturn(List.of(published, speech(7L, 7L, null)))
                .thenReturn(List.of(speech(9L, 9L, null), published, speech(7L, 7L, null)));
        var repeat = service.summaryRound(discussion, 5L, null, true);
        assertEquals(8L, repeat.alreadySynced().id());
        assertTrue(repeat.messages().isEmpty());
        var next = service.summaryRound(discussion, 5L, null, true);
        assertEquals(List.of("message-9"), next.messages().stream().map(DiscussionService.MessageView::content).toList());
    }

    @Test
    void attachmentAccessHelpersEnforceParticipantAndLifecycle() {
        when(dao.findByKey(1L, "key-a")).thenReturn(row("OPEN"));
        when(dao.workitemState(1L, 100L)).thenReturn(state("IN_PROGRESS"));
        when(dao.isParticipant(10L, 5L)).thenReturn(false);
        assertThrows(BizException.class, () -> service.requireWritable(1L, 5L, "key-a"));
        assertThrows(BizException.class, () -> service.requireReadable(1L, 5L, "key-a"));

        when(dao.isParticipant(10L, 5L)).thenReturn(true);
        assertEquals("OPEN", service.requireWritable(1L, 5L, "key-a").lifecycle());
        assertEquals("OPEN", service.requireReadable(1L, 5L, "key-a").lifecycle());

        when(dao.findByKey(1L, "key-a")).thenReturn(row("READ_ONLY"));
        assertThrows(BizException.class, () -> service.requireWritable(1L, 5L, "key-a"));
        assertEquals("READ_ONLY", service.requireReadable(1L, 5L, "key-a").lifecycle());
    }

    @Test
    void participantInvitesRequireManagerAndWorkspaceMembership() {
        when(dao.findByKey(1L, "key-a")).thenReturn(row("OPEN"));
        when(dao.findByWorkitem(1L, 100L)).thenReturn(row("OPEN"));
        when(dao.workitemState(1L, 100L)).thenReturn(state("IN_PROGRESS"));
        when(dao.isParticipant(10L, 5L)).thenReturn(true);
        when(dao.participantRole(10L, 5L)).thenReturn("CREATOR");
        when(dao.isWorkspaceMember(1L, 8L)).thenReturn(true);
        when(dao.listParticipants(10L)).thenReturn(List.of());

        service.inviteParticipant(1L, 5L, "key-a", 8L);
        verify(dao).addParticipant(10L, 8L, "MEMBER");

        when(dao.participantRole(10L, 5L)).thenReturn("MEMBER");
        assertThrows(BizException.class, () -> service.inviteParticipant(1L, 5L, "key-a", 8L));

        when(dao.participantRole(10L, 5L)).thenReturn("CREATOR");
        when(dao.isWorkspaceMember(1L, 9L)).thenReturn(false);
        assertThrows(BizException.class, () -> service.inviteParticipant(1L, 5L, "key-a", 9L));
    }

    @Test
    void removingParticipantsProtectsCreatorAndApprovers() {
        when(dao.findByKey(1L, "key-a")).thenReturn(row("OPEN"));
        when(dao.findByWorkitem(1L, 100L)).thenReturn(row("OPEN"));
        when(dao.workitemState(1L, 100L)).thenReturn(state("IN_PROGRESS"));
        when(dao.isParticipant(10L, 5L)).thenReturn(true);
        when(dao.participantRole(10L, 5L)).thenReturn("CREATOR");

        when(dao.participantRole(10L, 8L)).thenReturn("APPROVER");
        assertThrows(BizException.class, () -> service.removeParticipant(1L, 5L, "key-a", 8L));

        when(dao.participantRole(10L, 9L)).thenReturn("MEMBER");
        when(dao.removeParticipant(10L, 9L)).thenReturn(1);
        when(dao.listParticipants(10L)).thenReturn(List.of());
        service.removeParticipant(1L, 5L, "key-a", 9L);
        verify(dao).removeParticipant(10L, 9L);
    }

    @Test
    void participantManagementStaysAvailableWhileTheDiscussionIsReadOnly() {
        when(dao.findByKey(1L, "key-a")).thenReturn(row("READ_ONLY"));
        when(dao.findByWorkitem(1L, 100L)).thenReturn(row("READ_ONLY"));
        when(dao.isParticipant(10L, 5L)).thenReturn(true);
        when(dao.participantRole(10L, 5L)).thenReturn("CREATOR");
        when(dao.isWorkspaceMember(1L, 8L)).thenReturn(true);
        when(dao.listParticipants(10L)).thenReturn(List.of());

        service.inviteParticipant(1L, 5L, "key-a", 8L);
        verify(dao).addParticipant(10L, 8L, "MEMBER");

        when(dao.participantRole(10L, 9L)).thenReturn("MEMBER");
        when(dao.removeParticipant(10L, 9L)).thenReturn(1);
        service.removeParticipant(1L, 5L, "key-a", 9L);
        verify(dao).removeParticipant(10L, 9L);

        when(dao.isParticipant(10L, 6L)).thenReturn(false);
        assertThrows(BizException.class, () -> service.inviteParticipant(1L, 6L, "key-a", 8L));
        assertThrows(BizException.class, () -> service.removeParticipant(1L, 6L, "key-a", 9L));
    }

    @Test
    void participantManagerUsesTheLockedRowWhenAvailable() {
        when(dao.findByKey(1L, "key-a")).thenReturn(row("READ_ONLY"));
        when(dao.lockById(10L)).thenReturn(row("READ_ONLY"));
        when(dao.isParticipant(10L, 5L)).thenReturn(true);

        assertEquals("READ_ONLY", service.requireParticipantManager(1L, 5L, "key-a").lifecycle());
    }

    @Test
    void participantRoleBranchesAndRemovalFailures() {
        when(dao.findByKey(1L, "key-a")).thenReturn(row("OPEN"));
        when(dao.findByWorkitem(1L, 100L)).thenReturn(row("OPEN"));
        when(dao.workitemState(1L, 100L)).thenReturn(state("IN_PROGRESS"));
        when(dao.isParticipant(10L, 5L)).thenReturn(true);

        when(dao.participantRole(10L, 5L)).thenReturn("APPROVER");
        when(dao.isWorkspaceMember(1L, 8L)).thenReturn(true);
        when(dao.listParticipants(10L)).thenReturn(List.of());
        service.inviteParticipant(1L, 5L, "key-a", 8L);

        when(dao.participantRole(10L, 5L)).thenReturn("MEMBER");
        assertThrows(BizException.class, () -> service.removeParticipant(1L, 5L, "key-a", 8L));

        when(dao.participantRole(10L, 5L)).thenReturn("CREATOR");
        when(dao.participantRole(10L, 9L)).thenReturn("CREATOR");
        assertThrows(BizException.class, () -> service.removeParticipant(1L, 5L, "key-a", 9L));

        when(dao.participantRole(10L, 9L)).thenReturn("MEMBER");
        when(dao.removeParticipant(10L, 9L)).thenReturn(0);
        assertThrows(BizException.class, () -> service.removeParticipant(1L, 5L, "key-a", 9L));
    }

    @Test
    void messageKindAndRawMessageAndChiefFailureBranches() {
        when(dao.findByKey(1L, "key-a")).thenReturn(row("OPEN"));
        when(dao.workitemState(1L, 100L)).thenReturn(state("IN_PROGRESS"));
        when(dao.isParticipant(10L, 5L)).thenReturn(true);
        when(dao.findMessageInDiscussion(10L, 31L)).thenReturn(new DiscussionDao.MessageRow(31L, 10L,
                "HUMAN", 5L, "TEXT", "hi", null, null, "c1", new Timestamp(1L), null));
        assertEquals(31L, service.rawMessage(1L, 5L, "key-a", 31L).id());
        when(dao.listMessagesByKind(10L, "CHIEF_SUMMARY", 10)).thenReturn(List.of(
                new DiscussionDao.MessageRow(32L, 10L, "CHIEF", 3L, "CHIEF_SUMMARY", "s", null, null,
                        "c2", new Timestamp(1L), null)));
        assertEquals(1, service.messagesByKind(1L, 5L, "key-a", "CHIEF_SUMMARY", 10).size());

        when(dao.lockByWorkitem(1L, 100L)).thenReturn(null);
        assertThrows(BizException.class, () -> appendChief("s"));

        when(dao.lockByWorkitem(1L, 100L)).thenReturn(row("OPEN"));
        when(dao.insertBoundMessageIfOpen(anyLong(), anyLong(), anyString(), anyLong(), anyString(), anyString(),
                any(), any(), anyString(), anyLong(), any(), any(), anyString(), anyString())).thenReturn(0);
        assertThrows(BizException.class, () -> appendChief("s"));

        when(dao.insertBoundMessageIfOpen(anyLong(), anyLong(), anyString(), anyLong(), anyString(), anyString(),
                any(), any(), anyString(), anyLong(), any(), any(), anyString(), anyString())).thenReturn(1);
        when(dao.findMessageByClientId(eq(10L), startsWith("chief-"))).thenReturn(null);
        assertThrows(IllegalStateException.class,
                () -> appendChief("s"));
    }

    @Test
    void crossDiscussionSearchRejectsLongKeywordAndBoundsLimit() {
        assertThrows(BizException.class, () -> service.searchMine(1L, 5L, "x".repeat(201), null, null, null, 500));
        when(dao.searchAcrossDiscussions(1L, 5L, "hi", null, null, null, 100)).thenReturn(List.of());
        assertEquals(0, service.searchMine(1L, 5L, "hi", null, null, null, 500).size());
    }

    @Test
    void crossDiscussionSearchRequiresKeywordAndReturnsHits() {
        assertThrows(BizException.class, () -> service.searchMine(1L, 5L, " ", null, null, null, 20));
        when(dao.searchAcrossDiscussions(1L, 5L, "hi", null, null, null, 20))
                .thenReturn(List.of(new DiscussionDao.CrossDiscussionHit("key-a", 100L, "t", 3L, 5L,
                        "HUMAN", "hi", null, new Timestamp(1L))));
        assertEquals(1, service.searchMine(1L, 5L, "hi", null, null, null, 20).size());
    }

    @Test
    void messageLookupIsScopedToTheDiscussion() {
        when(dao.findByKey(1L, "key-a")).thenReturn(row("OPEN"));
        when(dao.workitemState(1L, 100L)).thenReturn(state("IN_PROGRESS"));
        when(dao.isParticipant(10L, 5L)).thenReturn(true);
        when(dao.findMessageInDiscussion(10L, 31L)).thenReturn(new DiscussionDao.MessageRow(31L, 10L,
                "HUMAN", 5L, "TEXT", "hi", null, null, "c1", new Timestamp(1L), null));

        assertEquals(31L, service.message(1L, 5L, "key-a", 31L).id());

        when(dao.findMessageInDiscussion(10L, 32L)).thenReturn(null);
        assertThrows(BizException.class, () -> service.message(1L, 5L, "key-a", 32L));
    }

    @Test
    void chiefMessagesArePersistedWithChiefIdentity() {
        when(dao.lockByWorkitem(1L, 100L)).thenReturn(row("OPEN"));
        when(dao.workitemState(1L, 100L)).thenReturn(state("IN_PROGRESS"));
        when(dao.insertBoundMessageIfOpen(eq(1L), eq(10L), eq("CHIEF"), eq(3L), eq("CHIEF_SUMMARY"),
                eq("总结"), isNull(), isNull(), startsWith("chief-"), eq(1L), isNull(), isNull(),
                eq("discussion-chief:100:test"), anyString())).thenReturn(1);
        when(dao.findMessageByClientId(eq(10L), startsWith("chief-"))).thenReturn(new DiscussionDao.MessageRow(
                55L, 10L, "CHIEF", 3L, "CHIEF_SUMMARY", "总结", null, null, "chief-x", new Timestamp(1L), null));

        DiscussionService.MessageView view = appendChief("总结");

        assertEquals(55L, view.id());
        assertEquals("CHIEF", view.senderType());
    }

    private DiscussionService.MessageView appendChief(String content) {
        return service.appendChiefMessage(1L, 100L, 3L, "CHIEF_SUMMARY", content, 1L,
                DiscussionService.contentHash(state("IN_PROGRESS")), "discussion-chief:100:test");
    }

    @Test
    void postRejectsOverlongContentAndMissingReplyTarget() {
        when(dao.findByKey(1L, "key-a")).thenReturn(row("OPEN"));
        when(dao.workitemState(1L, 100L)).thenReturn(state("IN_PROGRESS"));
        when(dao.isParticipant(10L, 5L)).thenReturn(true);

        assertThrows(BizException.class, () -> service.post(1L, 5L, "key-a",
                new DiscussionService.PostCommand("x".repeat(16001), "TEXT", null, null, "c1")));

        when(dao.findMessage(77L)).thenReturn(null);
        assertThrows(BizException.class, () -> service.post(1L, 5L, "key-a",
                new DiscussionService.PostCommand("hi", "TEXT", 77L, null, "c1")));
    }

    @Test
    void attachmentOnlyMessageIsAccepted() {
        when(dao.findByKey(1L, "key-a")).thenReturn(row("OPEN"));
        when(dao.workitemState(1L, 100L)).thenReturn(state("IN_PROGRESS"));
        when(dao.isParticipant(10L, 5L)).thenReturn(true);
        when(dao.insertMessageIfOpen(eq(1L), eq(10L), eq("HUMAN"), eq(5L), eq("FILE"), eq(""), isNull(),
                eq("[1]"), eq("c9"), anyLong())).thenReturn(1);
        when(dao.findMessageByClientId(10L, "c9")).thenReturn(new DiscussionDao.MessageRow(99L, 10L, "HUMAN", 5L, "FILE",
                null, null, "[1]", "c9", new Timestamp(2L), null));

        assertEquals(99L, service.post(1L, 5L, "key-a",
                new DiscussionService.PostCommand("", "file", null, "[1]", "c9")).id());
    }

    @Test
    void postStopsWhenDiscussionClosesBetweenReadAndWrite() {
        when(dao.findByKey(1L, "key-a")).thenReturn(row("OPEN"));
        when(dao.workitemState(1L, 100L)).thenReturn(state("IN_PROGRESS"));
        when(dao.isParticipant(10L, 5L)).thenReturn(true);
        when(dao.insertMessageIfOpen(anyLong(), anyLong(), anyString(), anyLong(), anyString(), anyString(), any(), any(),
                anyString(), anyLong())).thenReturn(0);

        assertThrows(BizException.class, () -> service.post(1L, 5L, "key-a",
                new DiscussionService.PostCommand("hi", "TEXT", null, null, "c1")));
    }

    @Test
    void postFailsWhenConditionalInsertHasNoPersistedRow() {
        when(dao.findByKey(1L, "key-a")).thenReturn(row("OPEN"));
        when(dao.workitemState(1L, 100L)).thenReturn(state("IN_PROGRESS"));
        when(dao.isParticipant(10L, 5L)).thenReturn(true);
        when(dao.insertMessageIfOpen(anyLong(), anyLong(), anyString(), anyLong(), anyString(), anyString(), any(), any(),
                anyString(), anyLong())).thenReturn(1);
        when(dao.findMessageByClientId(10L, "c1")).thenReturn(null);

        assertThrows(IllegalStateException.class, () -> service.post(1L, 5L, "key-a",
                new DiscussionService.PostCommand("hi", "TEXT", null, null, "c1")));
    }

    @Test
    void searchPassesSenderAndTimeFilters() {
        when(dao.findByKey(1L, "key-a")).thenReturn(row("OPEN"));
        when(dao.workitemState(1L, 100L)).thenReturn(state("IN_PROGRESS"));
        when(dao.isParticipant(10L, 5L)).thenReturn(true);
        Timestamp from = new Timestamp(10L);
        Timestamp to = new Timestamp(20L);
        when(dao.searchMessages(10L, "hi", 8L, from, to, 11)).thenReturn(List.of());

        service.search(1L, 5L, "key-a", "hi", 8L, from, to, 10);

        verify(dao).searchMessages(10L, "hi", 8L, from, to, 11);
    }

    @Test
    void refreshKeepsOpenWhenWorkitemIsMissing() {
        when(dao.findByKey(1L, "key-a")).thenReturn(row("OPEN"));
        when(dao.workitemState(1L, 100L)).thenReturn(null);
        when(dao.isParticipant(10L, 5L)).thenReturn(true);
        when(dao.listParticipants(10L)).thenReturn(List.of());

        assertTrue(service.view(1L, 5L, "key-a").canWrite());
        verify(dao, never()).updateLifecycle(anyLong(), anyString(), any());
    }

    @Test
    void reopenReturnsExistingOpenDiscussion() {
        when(dao.findByKey(1L, "key-a")).thenReturn(row("OPEN"));
        when(dao.workitemState(1L, 100L)).thenReturn(state("IN_PROGRESS"));
        when(dao.isParticipant(10L, 5L)).thenReturn(true);

        assertEquals("OPEN", service.reopen(1L, 5L, "key-a").lifecycle());
        verify(dao, never()).updateLifecycle(anyLong(), anyString(), any());
    }

    @Test
    void revokeSucceedsForSenderOnOpenDiscussion() {
        when(dao.findByKey(1L, "key-a")).thenReturn(row("OPEN"));
        when(dao.workitemState(1L, 100L)).thenReturn(state("IN_PROGRESS"));
        when(dao.isParticipant(10L, 5L)).thenReturn(true);
        when(dao.revokeMessage(10L, 31L, 5L)).thenReturn(1);

        service.revoke(1L, 5L, "key-a", 31L);

        verify(dao).revokeMessage(10L, 31L, 5L);
    }

    @Test
    void listMineRefreshesTerminalDiscussions() {
        DiscussionDao.DiscussionSummary summary = new DiscussionDao.DiscussionSummary(row("OPEN"), "t",
                "IN_PROGRESS", "hi", 8L, new Timestamp(1L), 0L, "HUMAN");
        when(dao.listMine(1L, 5L, 10)).thenReturn(List.of(summary));
        when(dao.workitemState(1L, 100L)).thenReturn(state("DONE"));
        when(dao.updateLifecycle(10L, "READ_ONLY", "WORKITEM_DELIVERED"))
                .thenReturn(row("READ_ONLY"));

        List<DiscussionDao.DiscussionSummary> rows = service.listMine(1L, 5L, 10);

        assertEquals("READ_ONLY", rows.get(0).discussion().lifecycle());
        assertEquals("HUMAN", rows.get(0).lastSenderType());
        verify(events).publishEvent(any(DiscussionClosedEvent.class));
    }

    @Test
    void systemEventIsPersisted() {
        when(dao.findByWorkitem(1L, 100L)).thenReturn(row("OPEN"));

        service.appendSystemEvent(1L, 100L, 5L, "approval.round.opened");

        verify(dao).insertMessage(eq(1L), eq(10L), eq("SYSTEM"), eq(0L), eq("SYSTEM"),
                eq("approval.round.opened"), isNull(), isNull(), startsWith("sys-"), anyLong());
    }

    @Test
    void configurationMissingAllowsCreationAndHumanMessagesButNotChiefMentions() {
        when(chief.inspect(1L)).thenReturn(new ChiefReadinessService.Readiness(false, null, null,
                "CONFIGURATION_REQUIRED"));
        when(dao.workitemState(1L, 100L)).thenReturn(state("IN_PROGRESS"));
        when(dao.insertDiscussion(eq(1L), eq(100L), anyString(), eq(5L))).thenReturn(10L);
        when(dao.findById(10L)).thenReturn(row("OPEN"));
        assertEquals(10L, service.ensure(1L, 100L, 5L).id());
        when(dao.findByKey(1L, "key-a")).thenReturn(row("OPEN"));
        when(dao.isParticipant(10L, 5L)).thenReturn(true);
        when(dao.insertMessageIfOpen(anyLong(), anyLong(), anyString(), anyLong(), anyString(), anyString(),
                any(), any(), anyString(), anyLong())).thenReturn(1);
        when(dao.findMessageByClientId(10L, "c1")).thenReturn(new DiscussionDao.MessageRow(99L, 10L, "HUMAN", 5L,
                "TEXT", "hi", null, null, "c1", new Timestamp(1L), null));
        assertEquals(99L, service.post(1L, 5L, "key-a",
                new DiscussionService.PostCommand("hi", "TEXT", null, null, "c1")).id());
        verify(chief, never()).inspect(anyLong());
        assertThrows(BizException.class, () -> service.post(1L, 5L, "key-a",
                new DiscussionService.PostCommand("hi", "TEXT", null, null, "c2",
                        List.of(new DiscussionService.Mention("CHIEF", 3L)), "SUMMARY")));
    }

    @Test
    void transientChiefOutageStillAllowsHumanMessages() {
        when(dao.findByKey(1L, "key-a")).thenReturn(row("OPEN"));
        when(dao.workitemState(1L, 100L)).thenReturn(state("IN_PROGRESS"));
        when(dao.isParticipant(10L, 5L)).thenReturn(true);
        when(chief.inspect(1L)).thenReturn(new ChiefReadinessService.Readiness(false, 3L, null, "EXECUTOR_OFFLINE"));
        when(dao.insertMessageIfOpen(anyLong(), anyLong(), anyString(), anyLong(), anyString(), anyString(), any(), any(),
                anyString(), anyLong())).thenReturn(1);
        when(dao.findMessageByClientId(10L, "c1")).thenReturn(new DiscussionDao.MessageRow(99L, 10L, "HUMAN", 5L, "TEXT",
                "hi", null, null, "c1", new Timestamp(1L), null));

        assertEquals(99L, service.post(1L, 5L, "key-a",
                new DiscussionService.PostCommand("hi", "TEXT", null, null, "c1")).id());
    }

    @Test
    void lockedRowVersionIsUsedAndRevokeAcceptsSender() {
        when(dao.findByKey(1L, "key-a")).thenReturn(row("OPEN"));
        when(dao.workitemState(1L, 100L)).thenReturn(state("IN_PROGRESS"));
        when(dao.isParticipant(10L, 5L)).thenReturn(true);
        DiscussionDao.DiscussionRow locked = new DiscussionDao.DiscussionRow(10L, 1L, 100L, "key-a", "OPEN", 7L,
                null, null, 5L, new Timestamp(1L));
        when(dao.lockById(10L)).thenReturn(locked);
        when(dao.insertMessageIfOpen(anyLong(), anyLong(), anyString(), anyLong(), anyString(), anyString(), any(), any(),
                anyString(), eq(7L))).thenReturn(1);
        when(dao.findMessageByClientId(10L, "c2")).thenReturn(new DiscussionDao.MessageRow(100L, 10L, "HUMAN", 5L, "TEXT",
                "hi", null, null, "c2", new Timestamp(1L), null));

        assertEquals(100L, service.post(1L, 5L, "key-a",
                new DiscussionService.PostCommand("hi", "TEXT", null, null, "c2")).id());

        when(dao.revokeMessage(10L, 31L, 5L)).thenReturn(1);
        service.revoke(1L, 5L, "key-a", 31L);
        verify(dao).revokeMessage(10L, 31L, 5L);
    }
}
