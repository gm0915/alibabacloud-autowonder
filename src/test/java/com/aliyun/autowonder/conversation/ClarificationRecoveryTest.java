package com.aliyun.autowonder.conversation;

import org.junit.jupiter.api.Test;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ClarificationRecoveryTest {
    private final AgentConversationTurnDao turns = mock(AgentConversationTurnDao.class);
    private final AgentConversationElicitationDao questions = mock(AgentConversationElicitationDao.class);
    private final AgentConversationTurnEventDao events = mock(AgentConversationTurnEventDao.class);
    private final ClarificationAttachmentService attachments = mock(ClarificationAttachmentService.class);
    private final ClarificationRecovery recovery = new ClarificationRecovery(turns, questions, events, attachments);

    private AgentConversationTurnDO turn(long id, String text, String external) {
        var row = new AgentConversationTurnDO();
        row.setId(id);
        row.setTenantId(7L);
        row.setConversationId(4427L);
        row.setDirection("IN");
        row.setStatus("FAILED");
        row.setContent(text);
        row.setExternalMsgId(external);
        row.setDispatchAttempt(1);
        row.setSubmittedUserId(9L);
        when(turns.findByConversationTurn(7L, 4427L, id)).thenReturn(row);
        return row;
    }

    private AgentConversationTurnEventDO event(long seq, String type, String payload) {
        var e = new AgentConversationTurnEventDO();
        e.setId(seq); e.setTurnId(21L); e.setDispatchAttempt(1); e.setEventSeq(seq); e.setChunkIndex(0);
        e.setChunkCount(1); e.setPayloadFragment(payload); e.setEventType(type);
        return e;
    }

    @Test
    void multipleFailuresRebuildOriginalInputHumanChoicesAndOnlyAllowedCompleteDrafts() {
        turn(21L, "Original request", "web-clarification:4427:msg");
        turn(22L, "Continue", ClarificationRecovery.key(4427L, 21L));
        var latest = turn(23L, "Continue", ClarificationRecovery.key(4427L, 22L));
        var context = turn(20L, "prior conclusion", "web-clarification:4427:earlier");
        context.setStatus("SUCCESS");
        when(turns.listHistoryPage(7L,4427L,21L,10,false)).thenReturn(List.of(context));
        var q = new AgentConversationElicitationDO();
        q.setStatus("ANSWERED");
        q.setMessage("Scope?");
        q.setAnswerJson("{\"selection\":\"dual runtime\"}");
        q.setDeliveryStatus("UNKNOWN");
        var pending = new AgentConversationElicitationDO();
        pending.setMessage("Next question");
        pending.setStatus("CANCELED");
        when(questions.recoveryQuestions(7L,4427L,20L,23L)).thenReturn(List.of(q,pending));
        var partial = event(4,"tool_use","{\"tool\":\"Write\",\"input\":{\"file_path\":\"design.html\",\"content\":\"partial\"}}");
        partial.setChunkCount(2);
        when(events.recoveryEvents(7L,4427L,21L,23L)).thenReturn(List.of(
                event(1,"text","{\"content\":\"first conclusion\"}"),
                event(2,"tool_use","{\"tool\":\"Write\",\"input\":{\"file_path\":\"./requirement-spec.md\",\"content\":\"draft-one\"}}"),
                event(3,"tool_use","{\"tool\":\"Write\",\"input\":{\"file_path\":\"other.md\",\"content\":\"excluded\"}}"), partial));
        String prompt = recovery.prompt(latest, 72757L);
        assertTrue(prompt.contains("\"workitemId\":72757"));
        assertTrue(prompt.contains("Original request") && prompt.contains("dual runtime") && prompt.contains("UNKNOWN"));
        assertTrue(prompt.contains("Scope?") && prompt.contains("Next question") && prompt.contains("first conclusion"));
        assertTrue(prompt.contains("draft-one") && prompt.contains("prior conclusion"));
        assertTrue(prompt.contains("\"mayBeIncomplete\":true"));
        assertFalse(prompt.contains("excluded") || prompt.contains("partial"));
        verify(attachments).runtimeContext(eq(7L),eq(4427L),eq(21L),anyString());
    }

    @Test
    void ignoresUserTextThatLooksLikeARecoveryKey() {
        var ordinary = turn(21L,"continue","web-clarification:4427:"+ClarificationRecovery.key(4427L, 12L));
        assertFalse(ClarificationRecovery.continuation(ordinary));
    }
}
