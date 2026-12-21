package com.aliyun.autowonder.approval;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.RowMapper;

import java.math.BigInteger;
import java.sql.ResultSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Connector/J UNSIGNED BIGINT values must map without an H2-specific Long cast. */
class DiscussionDaoNumberMappingTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final ResultSet result = mock(ResultSet.class);
    private final DiscussionDao dao = new DiscussionDao(jdbc);
    private static final long ID = 1_796_996_781_661_566L;

    @Test
    @SuppressWarnings("unchecked")
    void workitemCurrentReadAcceptsUnsignedBigIntegerAndNull() throws Exception {
        when(result.getObject("sdlc_id")).thenReturn(BigInteger.valueOf(ID));
        when(result.getObject("assignee_ref")).thenReturn(BigInteger.valueOf(ID + 1));
        when(result.getObject("assign_operator_id")).thenReturn(null);
        doAnswer(call -> List.of(((RowMapper<?>) call.getArgument(1)).mapRow(result, 0)))
                .when(jdbc).query(anyString(), any(RowMapper.class), anyLong(), anyLong());
        DiscussionDao.WorkitemState row = dao.workitemStateForUpdate(1L, 2L);
        assertEquals(ID, row.sdlcId());
        assertEquals(ID + 1, row.assigneeRef());
        assertNull(row.assignOperatorId());
    }

    @Test
    @SuppressWarnings("unchecked")
    void replyMessageReferenceAcceptsUnsignedBigInteger() throws Exception {
        when(result.getObject("reply_to_id")).thenReturn(BigInteger.valueOf(ID));
        doAnswer(call -> List.of(((RowMapper<?>) call.getArgument(1)).mapRow(result, 0)))
                .when(jdbc).query(anyString(), any(RowMapper.class), anyLong());
        assertEquals(ID, dao.findMessage(2L).replyToId());
    }

    @Test
    @SuppressWarnings("unchecked")
    void summarySenderAcceptsUnsignedBigInteger() throws Exception {
        when(result.getObject("last_sender_id")).thenReturn(BigInteger.valueOf(ID));
        when(result.getString("last_sender_type")).thenReturn("SYSTEM");
        doAnswer(call -> List.of(((RowMapper<?>) call.getArgument(1)).mapRow(result, 0)))
                .when(jdbc).query(anyString(), any(RowMapper.class), anyLong(), anyLong(), anyLong(), anyInt());
        DiscussionDao.DiscussionSummary summary = dao.listMine(1L, 2L, 10).getFirst();
        assertEquals(ID, summary.lastSenderId());
        assertEquals("SYSTEM", summary.lastSenderType());
    }

    @Test
    void lastReadMarkerAcceptsUnsignedBigInteger() throws Exception {
        when(result.next()).thenReturn(true);
        when(result.getObject(1)).thenReturn(BigInteger.valueOf(ID));
        doAnswer(call -> ((ResultSetExtractor<?>) call.getArgument(1)).extractData(result))
                .when(jdbc).query(anyString(), org.mockito.ArgumentMatchers.<ResultSetExtractor<Long>>any(), anyLong(), anyLong());
        assertEquals(ID, dao.lastReadMessageId(1L, 2L));
    }
}
