package com.aliyun.autowonder.approval;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;

import java.sql.Timestamp;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DiscussionServiceEdgePathsTest {

    private static final long T = 1L;
    private static final long W = 100L;
    private static final long U = 7L;
    private static final String KEY = "key";

    private final DiscussionDao dao = mock(DiscussionDao.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final ChiefReadinessService chief = mock(ChiefReadinessService.class);
    private final DiscussionService service = new DiscussionService(dao, events, chief);

    private static DiscussionDao.DiscussionRow row(String lifecycle, long version) {
        return new DiscussionDao.DiscussionRow(10L, T, W, KEY, lifecycle, version, null, null, U, null);
    }

    private static DiscussionDao.WorkitemState state(String category) {
        return new DiscussionDao.WorkitemState(W, "t", "c", category, "code", "name", 3L, 7L, 7L);
    }

    private void openReadable() {
        when(dao.findByKey(T, KEY)).thenReturn(row("OPEN", 1L));
        when(dao.isParticipant(10L, U)).thenReturn(true);
        when(dao.workitemState(T, W)).thenReturn(state("IN_PROGRESS"));
    }

    @Test
    void ensureReusesExistingDiscussionWithoutInserting() {
        var existing = row("OPEN", 1L);
        when(dao.findByWorkitem(T, W)).thenReturn(existing);

        assertSame(existing, service.ensure(T, W, U));
        verify(dao, never()).insertDiscussion(anyLong(), anyLong(), anyString(), anyLong());
    }

    @Test
    void ensureCreatesDiscussionWhenMissing() {
        when(dao.findByWorkitem(T, W)).thenReturn(null);
        when(dao.workitemState(T, W)).thenReturn(state("IN_PROGRESS"));
        when(dao.insertDiscussion(eq(T), eq(W), anyString(), eq(U))).thenReturn(5L);
        var created = row("OPEN", 1L);
        when(dao.findById(5L)).thenReturn(created);

        assertSame(created, service.ensure(T, W, U));
        verify(dao).addParticipant(5L, U, "CREATOR");
        verify(dao).insertMessage(eq(T), eq(5L), eq("SYSTEM"), eq(0L), eq("SYSTEM"), eq("discussion.created"),
                isNull(), isNull(), eq("system-created"), eq(1L));
    }

    @Test
    void ensureRejectsMissingWorkitem() {
        when(dao.findByWorkitem(T, W)).thenReturn(null);
        when(dao.workitemState(T, W)).thenReturn(null);

        assertEquals(ErrorCode.NOT_FOUND.getCode(),
                assertThrows(BizException.class, () -> service.ensure(T, W, U)).getCode());
    }

    @Test
    void ensureRecoversFromConcurrentCreate() {
        when(dao.findByWorkitem(T, W)).thenReturn(null);
        when(dao.workitemState(T, W)).thenReturn(state("IN_PROGRESS"));
        when(dao.insertDiscussion(eq(T), eq(W), anyString(), eq(U))).thenThrow(new DuplicateKeyException("dup"));
        var winner = row("OPEN", 2L);
        when(dao.lockByWorkitem(T, W)).thenReturn(winner);

        assertSame(winner, service.ensure(T, W, U));
    }

    @Test
    void requireByKeyRejectsUnknownKeys() {
        when(dao.findByKey(T, KEY)).thenReturn(null);
        assertEquals(ErrorCode.NOT_FOUND.getCode(),
                assertThrows(BizException.class, () -> service.requireByKey(T, KEY)).getCode());
    }

    @Test
    void searchRequiresKeywordAndOrderedRange() {
        openReadable();
        for (String keyword : new String[]{null, "  ", "k".repeat(201)}) {
            assertEquals(ErrorCode.CONFLICT.getCode(), assertThrows(BizException.class,
                    () -> service.search(T, U, KEY, keyword, null, null, null, 20)).getCode());
        }
        var from = Timestamp.valueOf("2026-12-10 00:00:00");
        var to = Timestamp.valueOf("2026-12-09 00:00:00");
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), assertThrows(BizException.class,
                () -> service.search(T, U, KEY, "k", null, from, to, 20)).getCode());
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), assertThrows(BizException.class,
                () -> service.search(T, U, KEY, "k", null, null, null, 0L, 20)).getCode());
    }

    @Test
    void inviteRequiresManagerRoleAndActiveInvitee() {
        var row = row("OPEN", 1L);
        when(dao.findByKey(T, KEY)).thenReturn(row);
        when(dao.isParticipant(10L, U)).thenReturn(true);
        when(dao.workitemState(T, W)).thenReturn(state("IN_PROGRESS"));
        when(dao.lockById(10L)).thenReturn(row);
        when(dao.findByWorkitem(T, W)).thenReturn(row);

        when(dao.participantRole(10L, U)).thenReturn("MEMBER");
        assertEquals(ErrorCode.NO_PERMISSION.getCode(), assertThrows(BizException.class,
                () -> service.inviteParticipant(T, U, KEY, 8L)).getCode());

        when(dao.participantRole(10L, U)).thenReturn("CREATOR");
        when(dao.isWorkspaceMember(T, 8L)).thenReturn(false);
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), assertThrows(BizException.class,
                () -> service.inviteParticipant(T, U, KEY, 8L)).getCode());

        when(dao.isWorkspaceMember(T, 8L)).thenReturn(true);
        when(dao.listParticipants(10L)).thenReturn(List.of(new DiscussionDao.ParticipantRow(U, "CREATOR")));
        assertEquals(1, service.inviteParticipant(T, U, KEY, 8L).size());
        verify(dao).addParticipant(10L, 8L, "MEMBER");
    }

    @Test
    void removeProtectsCreatorAndRequiredApprovers() {
        var row = row("OPEN", 1L);
        when(dao.findByKey(T, KEY)).thenReturn(row);
        when(dao.isParticipant(10L, U)).thenReturn(true);
        when(dao.workitemState(T, W)).thenReturn(state("IN_PROGRESS"));
        when(dao.lockById(10L)).thenReturn(row);
        when(dao.findByWorkitem(T, W)).thenReturn(row);

        when(dao.participantRole(10L, U)).thenReturn("APPROVER");
        assertEquals(ErrorCode.NO_PERMISSION.getCode(), assertThrows(BizException.class,
                () -> service.removeParticipant(T, U, KEY, 9L)).getCode());

        when(dao.participantRole(10L, U)).thenReturn("CREATOR");
        when(dao.participantRole(10L, 9L)).thenReturn("CREATOR");
        assertEquals(ErrorCode.CONFLICT.getCode(), assertThrows(BizException.class,
                () -> service.removeParticipant(T, U, KEY, 9L)).getCode());

        when(dao.participantRole(10L, 9L)).thenReturn("APPROVER");
        assertEquals(ErrorCode.CONFLICT.getCode(), assertThrows(BizException.class,
                () -> service.removeParticipant(T, U, KEY, 9L)).getCode());

        when(dao.participantRole(10L, 9L)).thenReturn("MEMBER");
        when(dao.removeParticipant(10L, 9L)).thenReturn(0);
        assertEquals(ErrorCode.NOT_FOUND.getCode(), assertThrows(BizException.class,
                () -> service.removeParticipant(T, U, KEY, 9L)).getCode());

        when(dao.removeParticipant(10L, 9L)).thenReturn(1);
        when(dao.listParticipants(10L)).thenReturn(List.of());
        assertEquals(0, service.removeParticipant(T, U, KEY, 9L).size());
    }

    @Test
    void reopenRejectsTerminalWorkitemsAndReopensReadOnlyDiscussions() {
        var open = row("OPEN", 1L);
        when(dao.findByKey(T, KEY)).thenReturn(open);
        when(dao.isParticipant(10L, U)).thenReturn(true);
        when(dao.workitemState(T, W)).thenReturn(state("DONE"));
        when(dao.lockById(10L)).thenReturn(open);
        assertEquals(ErrorCode.CONFLICT.getCode(),
                assertThrows(BizException.class, () -> service.reopen(T, U, KEY)).getCode());

        when(dao.workitemState(T, W)).thenReturn(state("IN_PROGRESS"));
        when(dao.lockById(10L)).thenReturn(row("READ_ONLY", 2L));
        var reopened = row("OPEN", 3L);
        when(dao.updateLifecycle(10L, "OPEN", null)).thenReturn(reopened);
        assertSame(reopened, service.reopen(T, U, KEY));

        when(dao.lockById(10L)).thenReturn(open);
        assertSame(open, service.reopen(T, U, KEY));
        verify(dao, times(1)).updateLifecycle(10L, "OPEN", null);
    }

    @Test
    void lockOpenForWriteRejectsClosedOrMissingDiscussions() {
        when(dao.lockByWorkitem(T, W)).thenReturn(null);
        assertNull(service.lockOpenForWrite(T, W));

        when(dao.lockByWorkitem(T, W)).thenReturn(row("READ_ONLY", 1L));
        when(dao.workitemState(T, W)).thenReturn(state("IN_PROGRESS"));
        assertEquals(ErrorCode.CONFLICT.getCode(),
                assertThrows(BizException.class, () -> service.lockOpenForWrite(T, W)).getCode());
    }

    @Test
    void firstMessagePageMarksReadButOlderPagesDoNot() {
        openReadable();
        var message = new DiscussionDao.MessageRow(9L, 10L, "HUMAN", U, "TEXT", "hi", null, null, "c1",
                new Timestamp(1), null);
        when(dao.listMessages(10L, null, 20)).thenReturn(List.of(message));
        when(dao.listMessages(10L, 8L, 20)).thenReturn(List.of(message));

        assertEquals(1, service.messages(T, U, KEY, null, 20).size());
        assertEquals(1, service.messages(T, U, KEY, 8L, 20).size());

        verify(dao, times(1)).touchRead(10L, U, 9L);
    }

    @Test
    void contentHashIsNullForMissingStateAndStableOtherwise() {
        assertNull(DiscussionService.contentHash(null));
        String hash = DiscussionService.contentHash(state("IN_PROGRESS"));
        assertEquals(64, hash.length());
        assertEquals(hash, DiscussionService.contentHash(state("IN_PROGRESS")));
    }

    @Test
    void refreshLifecycleClosesAnOpenDiscussionWhenTheWorkitemEnds() {
        var open = row("OPEN", 1L);
        var closed = row("READ_ONLY", 2L);
        when(dao.updateLifecycle(10L, "READ_ONLY", "WORKITEM_DELIVERED")).thenReturn(closed);
        when(dao.updateLifecycle(10L, "READ_ONLY", "WORKITEM_CANCELED")).thenReturn(closed);

        when(dao.workitemState(T, W)).thenReturn(state("DONE"));
        assertSame(closed, service.refreshLifecycle(open));

        when(dao.workitemState(T, W)).thenReturn(state("CANCELED"));
        assertSame(closed, service.refreshLifecycle(open));

        var alreadyClosed = row("READ_ONLY", 5L);
        assertSame(alreadyClosed, service.refreshLifecycle(alreadyClosed));
        assertNull(service.refreshLifecycle(null));
        verify(events, times(2)).publishEvent(any(DiscussionClosedEvent.class));
    }

    @Test
    void searchMineRequiresKeywordAndBoundsTheLimit() {
        assertEquals(ErrorCode.CONFLICT.getCode(), assertThrows(BizException.class,
                () -> service.searchMine(T, U, " ", null, null, null, 20)).getCode());
        when(dao.searchAcrossDiscussions(eq(T), eq(U), eq("k"), isNull(), isNull(), isNull(), eq(20)))
                .thenReturn(List.of());
        assertTrue(service.searchMine(T, U, "k", null, null, null, 20).isEmpty());
    }
}
