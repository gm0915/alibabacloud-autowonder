package com.aliyun.autowonder.approval;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

import java.sql.Timestamp;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DiscussionServiceSummaryEdgeTest {

    private static final long T = 1L;
    private static final long W = 100L;
    private static final long U = 7L;
    private static final String KEY = "key";
    private static final Timestamp TS = new Timestamp(1);

    private final DiscussionDao dao = mock(DiscussionDao.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final ChiefReadinessService chief = mock(ChiefReadinessService.class);
    private final DiscussionService service = new DiscussionService(dao, events, chief);

    private DiscussionDao.DiscussionRow row;

    private static DiscussionDao.MessageRow msg(long id, String senderType, String kind, String content,
            Long replyTo, long createdAt, String chiefAction) {
        return new DiscussionDao.MessageRow(id, 10L, senderType, U, kind, content, replyTo, null, "c" + id,
                new Timestamp(createdAt), null, 1L, null, chiefAction, null, null);
    }

    @BeforeEach
    void setUp() {
        row = new DiscussionDao.DiscussionRow(10L, T, W, KEY, "OPEN", 1L, null, null, U, null);
        when(dao.findByKey(T, KEY)).thenReturn(row);
        when(dao.isWorkspaceMember(T, U)).thenReturn(true);
        when(dao.isParticipant(10L, U)).thenReturn(true);
    }

    @Test
    void joinAddsOnlyActiveMembersOnce() {
        when(dao.isWorkspaceMember(T, U)).thenReturn(false);
        assertEquals(ErrorCode.NO_PERMISSION.getCode(),
                assertThrows(BizException.class, () -> service.join(T, U, KEY)).getCode());

        when(dao.isWorkspaceMember(T, U)).thenReturn(true);
        service.join(T, U, KEY);
        verify(dao, never()).addParticipant(anyLong(), anyLong(), anyString());

        when(dao.isParticipant(10L, U)).thenReturn(false);
        when(dao.lockById(10L)).thenReturn(null);
        assertEquals(ErrorCode.NOT_FOUND.getCode(),
                assertThrows(BizException.class, () -> service.join(T, U, KEY)).getCode());

        when(dao.lockById(10L)).thenReturn(row);
        service.join(T, U, KEY);
        verify(dao).addParticipant(10L, U, "MEMBER");
    }

    @Test
    void requireWritableFallsBackToTheReadRowWhenTheLockIsLost() {
        when(dao.workitemState(T, W)).thenReturn(new DiscussionDao.WorkitemState(W, "t", "c", "IN_PROGRESS",
                "code", "name", 3L, 7L, 7L));
        when(dao.lockById(10L)).thenReturn(null);

        assertSame(row, service.requireWritable(T, U, KEY));
    }

    @Test
    void crossDiscussionSearchValidatesKeywordAndCursor() {
        for (String keyword : new String[]{null, "  ", "k".repeat(201)}) {
            assertEquals(ErrorCode.CONFLICT.getCode(), assertThrows(BizException.class,
                    () -> service.searchMine(T, U, keyword, null, null, null, (Long) null, 20)).getCode());
        }
        var from = Timestamp.valueOf("2026-12-10 00:00:00");
        var to = Timestamp.valueOf("2026-12-09 00:00:00");
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), assertThrows(BizException.class,
                () -> service.searchMine(T, U, "k", null, from, to, (Long) null, 20)).getCode());
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), assertThrows(BizException.class,
                () -> service.searchMine(T, U, "k", null, null, null, 0L, 20)).getCode());

        when(dao.searchAcrossDiscussions(eq(T), eq(U), eq("k"), isNull(), isNull(), isNull(), isNull(), eq(21)))
                .thenReturn(List.of());
        var result = service.searchMine(T, U, "k", null, null, null, (Long) null, 20);
        assertTrue(result.messages().isEmpty());
        assertNull(result.nextCursor());
    }

    @Test
    void summaryRoundRefusesOutsiders() {
        when(dao.isWorkspaceMember(T, U)).thenReturn(false);
        assertEquals(ErrorCode.NO_PERMISSION.getCode(),
                assertThrows(BizException.class, () -> service.summaryRound(row, U, null, false)).getCode());

        when(dao.isWorkspaceMember(T, U)).thenReturn(true);
        when(dao.isParticipant(10L, U)).thenReturn(false);
        assertEquals(ErrorCode.NO_PERMISSION.getCode(),
                assertThrows(BizException.class, () -> service.summaryRound(row, U, null, false)).getCode());
    }

    @Test
    void summaryRoundHandlesPublishedSummariesAndTopicBreaks() {
        when(dao.summaryPage(eq(row), eq(Long.MAX_VALUE), eq(true), eq(64))).thenReturn(List.of(
                msg(5L, "CHIEF", "CHIEF_SUMMARY", "s", null, 1L, null)));
        var synced = service.summaryRound(row, U, null, true);
        assertTrue(synced.messages().isEmpty());
        assertEquals(5L, synced.alreadySynced().id());

        when(dao.summaryPage(eq(row), eq(Long.MAX_VALUE), eq(false), eq(64))).thenReturn(List.of(
                msg(5L, "CHIEF", "CHIEF_SUMMARY", "s", null, 1L, null)));
        var skipped = service.summaryRound(row, U, null, false);
        assertTrue(skipped.messages().isEmpty());
        assertNull(skipped.alreadySynced());

        when(dao.summaryPage(eq(row), eq(Long.MAX_VALUE), eq(false), eq(64))).thenReturn(List.of(
                msg(6L, "HUMAN", "TEXT", "new", null, 9_000_000_000L, null),
                msg(5L, "HUMAN", "TEXT", "old", null, 0L, null)));
        assertEquals(1, service.summaryRound(row, U, null, false).messages().size());
    }

    @Test
    void summaryRoundFetchesMissingReplyParents() {
        when(dao.summaryPage(eq(row), eq(Long.MAX_VALUE), eq(false), eq(64))).thenReturn(List.of(
                msg(6L, "HUMAN", "TEXT", "q", 5L, 9_000_000_000L, null)));
        when(dao.findMessageInDiscussion(10L, 5L)).thenReturn(
                msg(5L, "HUMAN", "TEXT", "parent", null, 1L, null));
        assertEquals(1, service.summaryRound(row, U, null, false).references().size());

        when(dao.findMessageInDiscussion(10L, 5L)).thenReturn(
                msg(5L, "AGENT", "AGENT_REPLY", "answer", null, 1L, null));
        assertTrue(service.summaryRound(row, U, null, true).references().isEmpty());

        when(dao.findMessageInDiscussion(10L, 5L)).thenReturn(null);
        assertTrue(service.summaryRound(row, U, null, false).references().isEmpty());
    }

    @Test
    void revokedMessagesHideBodiesInViews() {
        var revoked = new DiscussionDao.MessageRow(9L, 10L, "HUMAN", U, "TEXT", "secret", null, "[1]", "c9", TS,
                new Timestamp(2), 1L, null, "REPLY", null, null);
        when(dao.findMessageInDiscussion(10L, 9L)).thenReturn(revoked);

        var view = service.message(T, U, KEY, 9L);

        assertTrue(view.revoked());
        assertNull(view.content());
        assertNull(view.attachmentRefs());
        assertNull(view.chiefAction());
    }
}
