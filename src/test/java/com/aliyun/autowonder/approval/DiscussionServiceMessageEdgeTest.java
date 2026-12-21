package com.aliyun.autowonder.approval;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.json.JSON;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;

import java.sql.Timestamp;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DiscussionServiceMessageEdgeTest {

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
    private DiscussionDao.WorkitemState state;

    private static ChiefReadinessService.Readiness ready() {
        return new ChiefReadinessService.Readiness(true, 3L, 4L, null, 30L);
    }

    private static DiscussionService.PostCommand post(String content, String kind, Long reply, String attachments,
            String clientId) {
        return new DiscussionService.PostCommand(content, kind, reply, attachments, clientId);
    }

    private static DiscussionDao.MessageRow message(long id, String sender, long senderId, String content) {
        return new DiscussionDao.MessageRow(id, 10L, sender, senderId, "TEXT", content, null, null, "c" + id, TS, null);
    }

    @BeforeEach
    void setUp() {
        row = new DiscussionDao.DiscussionRow(10L, T, W, KEY, "OPEN", 1L, null, null, U, null);
        state = new DiscussionDao.WorkitemState(W, "t", "c", "IN_PROGRESS", "code", "name", 3L, 7L, 7L);
        when(dao.findByKey(T, KEY)).thenReturn(row);
        when(dao.isParticipant(10L, U)).thenReturn(true);
        when(dao.workitemState(T, W)).thenReturn(state);
        when(dao.lockById(10L)).thenReturn(row);
        when(dao.lockByWorkitem(T, W)).thenReturn(row);
        when(chief.inspect(T)).thenReturn(ready());
    }

    @Test
    void postRejectsReservedKindEmptyLongAndMissingReplyTargets() {
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), assertThrows(BizException.class,
                () -> service.post(T, U, KEY, post("hi", "SYSTEM", null, null, "c1"))).getCode());
        assertEquals(ErrorCode.CONFLICT.getCode(), assertThrows(BizException.class,
                () -> service.post(T, U, KEY, post(null, null, null, null, "c1"))).getCode());
        assertEquals(ErrorCode.CONFLICT.getCode(), assertThrows(BizException.class,
                () -> service.post(T, U, KEY, post("x".repeat(16001), null, null, null, "c1"))).getCode());
        assertEquals(ErrorCode.CONFLICT.getCode(), assertThrows(BizException.class,
                () -> service.post(T, U, KEY, post("hi", null, null, null, "bad id!"))).getCode());
        assertEquals(ErrorCode.CONFLICT.getCode(), assertThrows(BizException.class,
                () -> service.post(T, U, KEY, post("hi", null, null, null, null))).getCode());

        when(dao.findMessage(77L)).thenReturn(null);
        assertEquals(ErrorCode.NOT_FOUND.getCode(), assertThrows(BizException.class,
                () -> service.post(T, U, KEY, post("hi", null, 77L, null, "c1"))).getCode());

        when(dao.findMessage(77L)).thenReturn(new DiscussionDao.MessageRow(77L, 99L, "HUMAN", U, "TEXT", "q",
                null, null, "c77", TS, null));
        assertEquals(ErrorCode.NOT_FOUND.getCode(), assertThrows(BizException.class,
                () -> service.post(T, U, KEY, post("hi", null, 77L, null, "c1"))).getCode());
    }

    @Test
    void postAcceptsAttachmentOnlyFiles() {
        when(dao.insertMessageIfOpen(eq(T), eq(10L), eq("HUMAN"), eq(U), eq("FILE"), isNull(), isNull(),
                eq("[1]"), eq("f1"), eq(1L))).thenReturn(1);
        when(dao.findMessageByClientId(10L, "f1")).thenReturn(
                new DiscussionDao.MessageRow(9L, 10L, "HUMAN", U, "FILE", null, null, "[1]", "f1", TS, null));

        assertEquals(9L, service.post(T, U, KEY, post(null, "FILE", null, "[1]", "f1")).id());
    }

    @Test
    void postValidatesAgentAndHumanMentions() {
        var agent = new DiscussionDao.ChatAgent(5L, "Bot", 9L);
        when(dao.chatAgent(T, 5L, true)).thenReturn(null);
        assertEquals(ErrorCode.CONFLICT.getCode(), assertThrows(BizException.class, () -> service.post(T, U, KEY,
                new DiscussionService.PostCommand("@Bot hi", null, null, null, "m1",
                        List.of(new DiscussionService.Mention("AGENT", 5L, "Bot", 9L)), null))).getCode());

        when(dao.chatAgent(T, 5L, true)).thenReturn(agent);
        assertEquals(ErrorCode.CONFLICT.getCode(), assertThrows(BizException.class, () -> service.post(T, U, KEY,
                new DiscussionService.PostCommand("@Bot hi", null, null, null, "m1",
                        List.of(new DiscussionService.Mention("AGENT", 5L, "Bot", 8L)), null))).getCode());

        assertEquals(ErrorCode.CONFLICT.getCode(), assertThrows(BizException.class, () -> service.post(T, U, KEY,
                new DiscussionService.PostCommand("hi", null, null, null, "m1",
                        List.of(new DiscussionService.Mention("AGENT", 5L, "Bot", 9L)), null))).getCode());

        assertEquals(ErrorCode.CONFLICT.getCode(), assertThrows(BizException.class, () -> service.post(T, U, KEY,
                new DiscussionService.PostCommand("@Bot @Bot", null, null, null, "m1",
                        List.of(new DiscussionService.Mention("AGENT", 5L, "Bot", 9L),
                                new DiscussionService.Mention("AGENT", 5L, "Bot", 9L)), null))).getCode());

        when(dao.mentionName(T, 10L, 9L)).thenReturn(null);
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), assertThrows(BizException.class, () -> service.post(T, U, KEY,
                new DiscussionService.PostCommand("@Ghost hi", null, null, null, "m1",
                        List.of(new DiscussionService.Mention("HUMAN", 9L, "Ghost")), null))).getCode());

        assertEquals(ErrorCode.PARAM_INVALID.getCode(), assertThrows(BizException.class, () -> service.post(T, U, KEY,
                new DiscussionService.PostCommand("hi", null, null, null, "m1",
                        List.of(new DiscussionService.Mention("ROBOT", 1L, "x")), null))).getCode());
    }

    @Test
    void postDeliversHumanMentionNotificationsAndDropsTheSender() {
        when(dao.mentionName(T, 10L, 9L)).thenReturn("Alice");
        when(dao.insertBoundMessageIfOpen(eq(T), eq(10L), eq("HUMAN"), eq(U), eq("TEXT"), eq("@Alice hi"),
                isNull(), isNull(), eq("m1"), eq(1L), anyString(), isNull(), isNull(), anyString())).thenReturn(1);
        when(dao.findMessageByClientId(10L, "m1")).thenReturn(message(9L, "HUMAN", U, "@Alice hi"));

        assertEquals(9L, service.post(T, U, KEY, new DiscussionService.PostCommand("@Alice hi", null, null, null, "m1",
                List.of(new DiscussionService.Mention("HUMAN", 9L, "Alice")), null)).id());

        verify(dao).touchRead(10L, U, 9L);
        verify(events).publishEvent(any(DiscussionService.MembersMentioned.class));
    }

    @Test
    void postRequiresAConsistentChiefMentionAndReadyChief() {
        when(chief.inspect(T)).thenReturn(new ChiefReadinessService.Readiness(false, null, null, "CONFIGURATION_REQUIRED"));
        assertEquals(ErrorCode.CONFLICT.getCode(), assertThrows(BizException.class, () -> service.post(T, U, KEY,
                new DiscussionService.PostCommand("hi", null, null, null, "m1",
                        List.of(new DiscussionService.Mention("CHIEF", 3L)), null))).getCode());

        when(chief.inspect(T)).thenReturn(ready());
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), assertThrows(BizException.class, () -> service.post(T, U, KEY,
                new DiscussionService.PostCommand("hi", null, null, null, "m1",
                        List.of(new DiscussionService.Mention("CHIEF", 5L)), null))).getCode());

        assertEquals(ErrorCode.PARAM_INVALID.getCode(), assertThrows(BizException.class, () -> service.post(T, U, KEY,
                new DiscussionService.PostCommand("hi", null, null, null, "m1",
                        List.of(new DiscussionService.Mention("CHIEF", 3L)), "BOGUS"))).getCode());

        assertEquals(ErrorCode.PARAM_INVALID.getCode(), assertThrows(BizException.class, () -> service.post(T, U, KEY,
                new DiscussionService.PostCommand("hi", null, null, null, "m1", List.of(), "SUMMARY"))).getCode());
    }

    @Test
    void postRejectsClosedInsertAndReplaysConflictingRetries() {
        when(dao.insertMessageIfOpen(anyLong(), anyLong(), anyString(), anyLong(), anyString(), anyString(),
                any(), any(), anyString(), anyLong())).thenReturn(0);
        assertEquals(ErrorCode.CONFLICT.getCode(), assertThrows(BizException.class,
                () -> service.post(T, U, KEY, post("hi", null, null, null, "c1"))).getCode());

        when(dao.insertMessageIfOpen(anyLong(), anyLong(), anyString(), anyLong(), anyString(), anyString(),
                any(), any(), anyString(), anyLong())).thenThrow(new DuplicateKeyException("dup"));
        when(dao.findMessageByClientId(10L, "c1")).thenReturn(message(9L, "HUMAN", U, "other"));
        assertEquals(ErrorCode.CONFLICT.getCode(), assertThrows(BizException.class,
                () -> service.post(T, U, KEY, post("hi", null, null, null, "c1"))).getCode());

        when(dao.findMessageByClientId(10L, "c1")).thenReturn(message(9L, "HUMAN", U, "hi"));
        assertEquals(9L, service.post(T, U, KEY, post("hi", null, null, null, "c1")).id());
    }

    private String hash() {
        return DiscussionService.contentHash(state);
    }

    @Test
    void appendChiefMessageValidatesItsSourceBeforeWriting() {
        String h = hash();
        assertEquals(ErrorCode.CONFLICT.getCode(), assertThrows(BizException.class, () -> service
                .appendChiefMessage(T, W, 3L, "CHIEF_SUMMARY", "txt", 1L, h, null)).getCode());
        assertEquals(ErrorCode.CONFLICT.getCode(), assertThrows(BizException.class, () -> service
                .appendChiefMessage(T, W, 3L, "CHIEF_SUMMARY", "txt", 1L, h, "bad")).getCode());
        assertEquals(ErrorCode.CONFLICT.getCode(), assertThrows(BizException.class, () -> service
                .appendChiefMessage(T, W, 3L, "TEXT", "txt", 1L, h, "discussion-chief:1:x")).getCode());
        assertEquals(ErrorCode.CONFLICT.getCode(), assertThrows(BizException.class, () -> service
                .appendChiefMessage(T, W, 3L, DiscussionChiefService.KIND_REPLY, "txt", 1L, h,
                        "discussion-chief:1:x")).getCode());
        assertEquals(ErrorCode.CONFLICT.getCode(), assertThrows(BizException.class, () -> service
                .appendChiefMessage(T, W, 3L, "CHIEF_SUMMARY", "txt", 2L, h, "discussion-chief:1:x")).getCode());
        assertEquals(ErrorCode.CONFLICT.getCode(), assertThrows(BizException.class, () -> service
                .appendChiefMessage(T, W, 3L, "CHIEF_SUMMARY", "txt", 1L, "other", "discussion-chief:1:x")).getCode());
        assertEquals(ErrorCode.CONFLICT.getCode(), assertThrows(BizException.class, () -> service
                .appendChiefMessage(T, W, 99L, "CHIEF_SUMMARY", "txt", 1L, h, "discussion-chief:1:x")).getCode());
    }

    @Test
    void appendChiefMessagePersistsAValidSummary() {
        String h = hash();
        when(dao.insertBoundMessageIfOpen(eq(T), eq(10L), eq("CHIEF"), eq(3L), eq("CHIEF_SUMMARY"), eq("txt"),
                isNull(), isNull(), anyString(), eq(1L), any(), any(), anyString(), eq(h))).thenReturn(1);
        when(dao.findMessageByClientId(eq(10L), anyString())).thenReturn(message(20L, "CHIEF", 3L, "txt"));

        assertEquals(20L, service.appendChiefMessage(T, W, 3L, "CHIEF_SUMMARY", "txt", 1L, h,
                "discussion-chief:1:x").id());
    }

    @Test
    void appendChiefReplyRejectsStaleQuestions() {
        String h = hash();
        when(dao.insertBoundMessageIfOpen(anyLong(), anyLong(), anyString(), anyLong(), anyString(), anyString(),
                any(), any(), anyString(), anyLong(), any(), any(), anyString(), anyString())).thenReturn(1);
        when(dao.findMessageByClientId(eq(10L), anyString())).thenReturn(message(20L, "CHIEF", 3L, "reply"));

        when(dao.findMessageInDiscussion(10L, 55L)).thenReturn(null);
        assertEquals(ErrorCode.CONFLICT.getCode(), assertThrows(BizException.class, () -> service
                .appendChiefMessage(T, W, 3L, DiscussionChiefService.KIND_REPLY, "reply", 1L, h,
                        "discussion-chief:1:x", 55L)).getCode());

        DiscussionDao.MessageRow question = new DiscussionDao.MessageRow(55L, 10L, "HUMAN", U, "TEXT", "q",
                null, null, "cq", TS, new Timestamp(2), 1L, "[]", DiscussionChiefService.REPLY, null, h);
        when(dao.findMessageInDiscussion(10L, 55L)).thenReturn(question);
        assertEquals(ErrorCode.CONFLICT.getCode(), assertThrows(BizException.class, () -> service
                .appendChiefMessage(T, W, 3L, DiscussionChiefService.KIND_REPLY, "reply", 1L, h,
                        "discussion-chief:1:x", 55L)).getCode());

        DiscussionDao.MessageRow current = new DiscussionDao.MessageRow(55L, 10L, "HUMAN", U, "TEXT", "q",
                null, null, "cq", TS, null, 1L, "[]", DiscussionChiefService.REPLY, null, h);
        when(dao.findMessageInDiscussion(10L, 55L)).thenReturn(current);
        when(dao.findChiefResult(10L, "discussion-chief:1:x")).thenReturn(null);
        when(dao.insertBoundMessageIfOpen(eq(T), eq(10L), eq("CHIEF"), eq(3L), eq(DiscussionChiefService.KIND_REPLY),
                eq("reply"), eq(55L), isNull(), anyString(), eq(1L), any(), any(), eq("discussion-chief:1:x"),
                eq(h))).thenReturn(1);
        assertEquals(20L, service.appendChiefMessage(T, W, 3L, DiscussionChiefService.KIND_REPLY, "reply", 1L, h,
                "discussion-chief:1:x", 55L).id());
    }

    @Test
    void appendAgentReplyRejectsStaleQuestionsAndUnmanagedAgents() {
        String h = hash();
        when(dao.lockByWorkitem(T, W)).thenReturn(null);
        assertEquals(ErrorCode.NO_PERMISSION.getCode(), assertThrows(BizException.class, () -> service
                .appendAgentReply(T, U, row, 5L, 55L, "reply", h, "req")).getCode());

        when(dao.lockByWorkitem(T, W)).thenReturn(row);
        when(dao.isWorkspaceMember(T, U)).thenReturn(false);
        assertEquals(ErrorCode.NO_PERMISSION.getCode(), assertThrows(BizException.class, () -> service
                .appendAgentReply(T, U, row, 5L, 55L, "reply", h, "req")).getCode());

        when(dao.isWorkspaceMember(T, U)).thenReturn(true);
        when(dao.findMessageInDiscussion(10L, 55L)).thenReturn(null);
        assertEquals(ErrorCode.CONFLICT.getCode(), assertThrows(BizException.class, () -> service
                .appendAgentReply(T, U, row, 5L, 55L, "reply", h, "req")).getCode());

        DiscussionDao.MessageRow question = new DiscussionDao.MessageRow(55L, 10L, "HUMAN", U, "TEXT", "q",
                null, null, "cq", TS, null, 1L, "[]", null, null, h);
        when(dao.findMessageInDiscussion(10L, 55L)).thenReturn(question);
        when(dao.chatAgent(T, 5L, true)).thenReturn(null);
        assertEquals(ErrorCode.CONFLICT.getCode(), assertThrows(BizException.class, () -> service
                .appendAgentReply(T, U, row, 5L, 55L, "reply", h, "req")).getCode());

        DiscussionDao.MessageRow revoked = new DiscussionDao.MessageRow(55L, 10L, "HUMAN", U, "TEXT", "q",
                null, null, "cq", TS, new Timestamp(2), 1L, "[]", null, null, h);
        when(dao.findMessageInDiscussion(10L, 55L)).thenReturn(revoked);
        assertEquals(ErrorCode.CONFLICT.getCode(), assertThrows(BizException.class, () -> service
                .appendAgentReply(T, U, row, 5L, 55L, "reply", h, "req")).getCode());
    }

    @Test
    void appendAgentReplyPersistsAValidAnswer() {
        String h = hash();
        when(dao.isWorkspaceMember(T, U)).thenReturn(true);
        DiscussionDao.MessageRow question = new DiscussionDao.MessageRow(55L, 10L, "HUMAN", U, "TEXT", "q",
                null, null, "cq", TS, null, 1L, "[{\"type\":\"AGENT\",\"id\":5,\"versionId\":9}]", null, null, h);
        when(dao.findMessageInDiscussion(10L, 55L)).thenReturn(question);
        when(dao.chatAgent(T, 5L, true)).thenReturn(new DiscussionDao.ChatAgent(5L, "Bot", 9L));
        when(dao.findChiefResult(10L, "req")).thenReturn(null);
        when(dao.insertBoundMessageIfOpen(eq(T), eq(10L), eq("AGENT"), eq(5L), eq("AGENT_REPLY"), eq("reply"),
                eq(55L), isNull(), anyString(), eq(1L), any(), any(), eq("req"), eq(h))).thenReturn(1);
        when(dao.findMessageByClientId(eq(10L), anyString())).thenReturn(message(21L, "AGENT", 5L, "reply"));

        assertEquals(21L, service.appendAgentReply(T, U, row, 5L, 55L, "reply", h, "req").id());
    }
}
