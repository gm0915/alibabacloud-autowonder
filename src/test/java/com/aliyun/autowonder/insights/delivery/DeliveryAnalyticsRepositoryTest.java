package com.aliyun.autowonder.insights.delivery;

import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.sql.*;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DeliveryAnalyticsRepositoryTest {
    @Test void canceledAndExpiredRequestsStopDeductingWaitingTime() throws Exception {
        var row=mock(ResultSet.class);var start=LocalDateTime.parse("2026-11-01T10:00:00");
        when(row.getTimestamp("gmt_create")).thenReturn(Timestamp.from(start.atZone(java.time.ZoneId.of("Asia/Shanghai")).toInstant()));
        when(row.getTimestamp("gmt_modified")).thenReturn(Timestamp.from(start.plusMinutes(10).atZone(java.time.ZoneId.of("Asia/Shanghai")).toInstant()));
        when(row.getTimestamp("expires_at")).thenReturn(Timestamp.from(start.plusMinutes(5).atZone(java.time.ZoneId.of("Asia/Shanghai")).toInstant()));
        when(row.getLong("dispatch_id")).thenReturn(1L);
        var mapper=DeliveryAnalyticsRepository.waitMapper(start.plusHours(1));
        for(String status:new String[]{"RESOLVED","CANCELED"}){
            when(row.getString("status")).thenReturn(status);
            assertEquals(start.plusMinutes(10),mapper.mapRow(row,0).end());
        }
        when(row.getString("status")).thenReturn("EXPIRED");
        assertEquals(start.plusMinutes(5),mapper.mapRow(row,0).end());
        when(row.getString("status")).thenReturn("PENDING");
        assertEquals(start.plusHours(1),mapper.mapRow(row,0).end());
    }
    @Test void timestampProjectionAlwaysUsesShanghaiRatherThanJvmDefault() throws Exception {
        var row=mock(ResultSet.class);
        when(row.getTimestamp("at")).thenReturn(Timestamp.from(java.time.Instant.parse("2026-11-01T14:00:00Z")));
        assertEquals(LocalDateTime.parse("2026-11-01T22:00:00"),DeliveryAnalyticsRepository.date(row,"at"));
    }

    @Test void timestampProjectionAndBinderUseProvidedWorkspaceZone() throws Exception {
        var row=mock(ResultSet.class);
        when(row.getTimestamp("at")).thenReturn(Timestamp.from(java.time.Instant.parse("2026-07-01T14:00:00Z")));
        var newYork=java.time.ZoneId.of("America/New_York");
        assertEquals(LocalDateTime.parse("2026-07-01T10:00:00"),DeliveryAnalyticsRepository.date(row,"at",newYork));
        assertNull(DeliveryAnalyticsRepository.date(row,"missing",newYork));
        var start=LocalDateTime.parse("2026-07-01T10:00:00");
        when(row.getTimestamp("gmt_create")).thenReturn(Timestamp.from(start.atZone(newYork).toInstant()));
        when(row.getTimestamp("gmt_modified")).thenReturn(Timestamp.from(start.plusMinutes(10).atZone(newYork).toInstant()));
        when(row.getTimestamp("expires_at")).thenReturn(Timestamp.from(start.plusMinutes(5).atZone(newYork).toInstant()));
        when(row.getLong("dispatch_id")).thenReturn(1L);
        var waitMapper=DeliveryAnalyticsRepository.waitMapper(start.plusHours(1),newYork);
        when(row.getString("status")).thenReturn("RESOLVED");
        assertEquals(start.plusMinutes(10),waitMapper.mapRow(row,0).end());
    }

    @Test void deliveryMappersProjectTimestampsInWorkspaceZone() throws Exception {
        var row=mock(ResultSet.class);
        when(row.getTimestamp("gmt_create")).thenReturn(Timestamp.from(java.time.Instant.parse("2026-07-01T14:00:00Z")));
        when(row.getTimestamp("at_time")).thenReturn(Timestamp.from(java.time.Instant.parse("2026-07-01T15:00:00Z")));
        when(row.getLong("id")).thenReturn(1L);
        when(row.getLong("workitem_id")).thenReturn(2L);
        when(row.getLong("dispatch_id")).thenReturn(3L);
        when(row.getString("event_type")).thenReturn("STATUS_CHANGE");
        var newYork=java.time.ZoneId.of("America/New_York");
        var event=DeliveryAnalyticsRepository.eventMapper(newYork).mapRow(row,0);
        assertEquals(LocalDateTime.parse("2026-07-01T10:00:00"),event.at());
        var comment=DeliveryAnalyticsRepository.aoneCommentMapper(newYork).mapRow(row,0);
        assertEquals(event.at(),comment.at());
        assertEquals("AONE_COMMENT",comment.type());
        assertEquals("HUMAN",comment.actor());
        when(row.getString("status")).thenReturn("SUCCEEDED");
        var dispatch=DeliveryAnalyticsRepository.dispatchMapper(newYork).mapRow(row,0);
        assertEquals(event.at(),dispatch.at());
        assertEquals("SUCCEEDED",dispatch.status());
        var edge=DeliveryAnalyticsRepository.edgeMapper(newYork).mapRow(row,0);
        assertEquals(LocalDateTime.parse("2026-07-01T11:00:00"),edge.at());
    }

    @Test void compactTurnGroupingRequiresAStableOffsetOverTheWindow() {
        var start=LocalDateTime.parse("2026-10-01T00:00:00");
        var end=start.plusDays(90);
        assertTrue(DeliveryAnalyticsRepository.canGroupTurnsByDay(start,end,ZoneId.of("Asia/Shanghai")));
        var newYork=ZoneId.of("America/New_York");
        assertTrue(DeliveryAnalyticsRepository.canGroupTurnsByDay(start,start.plusDays(10),newYork));
        assertFalse(DeliveryAnalyticsRepository.canGroupTurnsByDay(start,end,newYork));
    }

    @Test void compactTurnGroupingFallsBackWhenLocalMidnightIsSkippedOrStartNotMidnight() {
        var santiago=ZoneId.of("America/Santiago");
        // Chile springs forward at 00:00 on 2026-09-06, so local midnight does not exist.
        assertFalse(DeliveryAnalyticsRepository.canGroupTurnsByDay(
                LocalDateTime.parse("2026-09-06T00:00:00"),LocalDateTime.parse("2026-09-16T00:00:00"),santiago));
        assertTrue(DeliveryAnalyticsRepository.canGroupTurnsByDay(
                LocalDateTime.parse("2026-09-05T00:00:00"),LocalDateTime.parse("2026-09-05T12:00:00"),santiago));
        assertFalse(DeliveryAnalyticsRepository.canGroupTurnsByDay(
                LocalDateTime.parse("2026-10-01T01:00:00"),LocalDateTime.parse("2026-10-02T00:00:00"),ZoneId.of("Asia/Shanghai")));
    }

    @Test void aggregatesCreditsByTenantLocalMondayAcrossDstBoundaries() {
        var newYork=ZoneId.of("America/New_York");
        var rows=List.of(
                new DeliveryAnalyticsRepository.CreditRow(Instant.parse("2026-10-27T02:00:00Z"),new BigDecimal("10"),1L),
                // 2026-11-02T04:30Z is Sunday 23:30 in New York after DST ended (EST, UTC-5): week of 2026-10-26.
                new DeliveryAnalyticsRepository.CreditRow(Instant.parse("2026-11-02T04:30:00Z"),new BigDecimal("20"),2L),
                // 2026-11-02T05:30Z is Monday 00:30 in New York: week of 2026-11-02.
                new DeliveryAnalyticsRepository.CreditRow(Instant.parse("2026-11-02T05:30:00Z"),new BigDecimal("30"),2L),
                new DeliveryAnalyticsRepository.CreditRow(Instant.parse("2026-11-03T12:00:00Z"),null,null),
                new DeliveryAnalyticsRepository.CreditRow(Instant.parse("2026-11-03T13:00:00Z"),new BigDecimal("5"),3L));
        var credits=DeliveryAnalyticsRepository.aggregateCredits(rows,newYork);

        assertEquals(List.of(LocalDate.of(2026,10,26),LocalDate.of(2026,11,2)),
                credits.weeks().stream().map(DeliveryAnalyticsCredits.CreditWeek::weekStart).toList());
        var first=credits.weeks().get(0);
        assertEquals(0,new BigDecimal("30").compareTo(first.credits()));
        assertEquals(2L,first.workitems());
        var second=credits.weeks().get(1);
        assertEquals(0,new BigDecimal("35").compareTo(second.credits()));
        assertEquals(2L,second.workitems(),"null workitem is ignored in distinct counts");
        assertEquals(0,new BigDecimal("65").compareTo(credits.windowCredits()));
        assertEquals(3L,credits.windowWorkitems());
        var weekSum=credits.weeks().stream().map(DeliveryAnalyticsCredits.CreditWeek::credits)
                .reduce(BigDecimal.ZERO,BigDecimal::add);
        assertEquals(0,weekSum.compareTo(credits.windowCredits()),"weekly credits must sum to window credits");

        // 2026-03-09T04:30Z is Monday 00:30 in New York after spring DST (EDT, UTC-4): week of 2026-03-09.
        var spring=DeliveryAnalyticsRepository.aggregateCredits(List.of(
                new DeliveryAnalyticsRepository.CreditRow(Instant.parse("2026-03-09T04:30:00Z"),BigDecimal.ONE,7L)),newYork);
        assertEquals(LocalDate.of(2026,3,9),spring.weeks().getFirst().weekStart());
    }

    @Test void nullableLongHonorsResultSetWasNull() throws Exception {
        var row=mock(ResultSet.class);
        when(row.getLong("workitem_id")).thenReturn(0L);
        when(row.wasNull()).thenReturn(true);
        assertNull(DeliveryAnalyticsRepository.nullableLong(row,"workitem_id"));
        when(row.getLong("workitem_id")).thenReturn(12L);
        when(row.wasNull()).thenReturn(false);
        assertEquals(12L,DeliveryAnalyticsRepository.nullableLong(row,"workitem_id"));
    }
}
