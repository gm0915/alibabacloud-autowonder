package com.aliyun.autowonder.integration.wecom;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.Timestamp;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WecomOutboundQueueTest {

    private static WecomOutboundMessage message() {
        return new WecomOutboundMessage(3L, 9L, "reply-1", "wr-1", 2, "hello", 1L, "PENDING", 0,
                null, null);
    }

    @Test
    void enqueuesOncePerLogicalKey() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.update(anyString(), any(), any(), any(), any(), any(), any())).thenReturn(1);
        WecomOutboundQueue queue = new WecomOutboundQueue(jdbc);

        queue.enqueue(9L, "reply-1", "wr-1", 2, "hello", 1L);

        verify(jdbc).update(
                eq("INSERT INTO wecom_outbound_message (platform_config_id,logical_key,chat_id,chat_type,content,route_version) VALUES (?,?,?,?,?,?)"),
                eq(9L), eq("reply-1"), eq("wr-1"), eq(2), eq("hello"), eq(1L));
    }

    @Test
    void duplicateLogicalKeysAreAbsorbed() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.update(anyString(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new DuplicateKeyException("dup"));
        WecomOutboundQueue queue = new WecomOutboundQueue(jdbc);

        queue.enqueue(9L, "reply-1", "wr-1", 2, "hello", 1L);
    }

    @Test
    void readsByLogicalKeyAndDueRows() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(anyString(), any(RowMapper.class), any(), any()))
                .thenReturn(List.of(message()));
        when(jdbc.query(anyString(), any(RowMapper.class), any(), anyInt()))
                .thenReturn(List.of(message()));
        WecomOutboundQueue queue = new WecomOutboundQueue(jdbc);

        assertEquals(3L, queue.findByKey(9L, "reply-1").id());
        assertEquals(1, queue.due(9L, 5).size());
        verify(jdbc).query(
                eq("SELECT * FROM wecom_outbound_message WHERE platform_config_id=? AND logical_key=?"),
                any(RowMapper.class), eq(9L), eq("reply-1"));
    }

    @Test
    void claimAndFinishUseTheAttemptAsOptimisticVersion() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.update(anyString(), any(), any(), any())).thenReturn(1);
        when(jdbc.update(anyString(), any(), any(), any(), any())).thenReturn(1);
        when(jdbc.update(anyString(), any(), any(), any(), any(), any())).thenReturn(1);
        WecomOutboundQueue queue = new WecomOutboundQueue(jdbc);

        assertEquals(1, queue.claim(3L, 2, 1_000L));
        assertEquals(1, queue.finish(3L, 3, WecomOutboundQueue.STATUS_SENT, "req-1", null));
        assertEquals(1, queue.requeue(3L, 3, 2_000L, "RETRYABLE:transportFailure"));
        assertEquals(1, queue.invalidateRoute(9L, 4L, "PERMANENT:routeChanged"));
        assertEquals(1, queue.invalidateStale(9L, 1_000L, "PERMANENT:staleQueuedMessage"));
        assertEquals(1, queue.markUnknownIfAttempted(9L, "reply-1", "UNKNOWN:queueTimeout"));

        verify(jdbc).update(anyString(), any(Timestamp.class), eq(3L), eq(2));
        verify(jdbc).update(anyString(), eq(WecomOutboundQueue.STATUS_SENT), eq("req-1"),
                org.mockito.ArgumentMatchers.isNull(), eq(3L), eq(3));
        verify(jdbc).update(anyString(), eq("RETRYABLE:transportFailure"), any(Timestamp.class),
                eq(3L), eq(3));
        verify(jdbc).update(anyString(), eq("PERMANENT:routeChanged"), eq(9L), eq(4L));
    }

    @Test
    void onlyInFlightRowsCanBeWithdrawnAsUnknown() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.update(anyString(), any(), any(), any())).thenReturn(0);
        WecomOutboundQueue queue = new WecomOutboundQueue(jdbc);

        assertEquals(0, queue.markUnknownIfAttempted(9L, "reply-1", "UNKNOWN:queueTimeout"));

        // A requeued PENDING row is definitely unsent, so only an in-flight SENDING row is withdrawn.
        verify(jdbc).update(
                eq("UPDATE wecom_outbound_message SET status='UNKNOWN',error_code=? WHERE platform_config_id=? AND logical_key=? AND status='SENDING'"),
                eq("UNKNOWN:queueTimeout"), eq(9L), eq("reply-1"));
    }

    @Test
    void missingRowsReadBackAsNull() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(anyString(), any(RowMapper.class), any(), any())).thenReturn(List.of());
        WecomOutboundQueue queue = new WecomOutboundQueue(jdbc);

        assertNull(queue.findByKey(9L, "missing"));
        assertTrue(queue.due(9L, 5).isEmpty());
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void theRowMapperReadsEveryColumn() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(anyString(), any(RowMapper.class), any(), any())).thenReturn(List.of());
        ArgumentCaptor<RowMapper> captor = ArgumentCaptor.forClass(RowMapper.class);

        new WecomOutboundQueue(jdbc).findByKey(9L, "reply-1");

        verify(jdbc).query(anyString(), captor.capture(), eq(9L), eq("reply-1"));
        java.sql.ResultSet rs = mock(java.sql.ResultSet.class);
        when(rs.getLong("id")).thenReturn(3L);
        when(rs.getLong("platform_config_id")).thenReturn(9L);
        when(rs.getString("logical_key")).thenReturn("reply-1");
        when(rs.getString("chat_id")).thenReturn("wr-1");
        when(rs.getInt("chat_type")).thenReturn(2);
        when(rs.getString("content")).thenReturn("hello");
        when(rs.getLong("route_version")).thenReturn(1L);
        when(rs.getString("status")).thenReturn("PENDING");
        when(rs.getInt("attempts")).thenReturn(0);
        when(rs.getString("request_id")).thenReturn("req-1");
        when(rs.getString("error_code")).thenReturn("UNKNOWN:ackTimeout");

        WecomOutboundMessage mapped =
                ((RowMapper<WecomOutboundMessage>) captor.getValue()).mapRow(rs, 0);

        assertEquals(3L, mapped.id());
        assertEquals(9L, mapped.platformConfigId());
        assertEquals("reply-1", mapped.logicalKey());
        assertEquals("wr-1", mapped.chatId());
        assertEquals(2, mapped.chatType());
        assertEquals("hello", mapped.content());
        assertEquals(1L, mapped.routeVersion());
        assertEquals("PENDING", mapped.status());
        assertEquals(0, mapped.attempts());
        assertEquals("req-1", mapped.requestId());
        assertEquals("UNKNOWN:ackTimeout", mapped.errorCode());
    }
}