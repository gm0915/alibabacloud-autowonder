package com.aliyun.autowonder.insights.delivery;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DeliveryAnalyticsServiceTest {
    @Test void coalescesRequestsAndSeparatesTenants() throws Exception {
        var repo=mock(DeliveryAnalyticsRepository.class);
        when(repo.load(anyLong(),any(),any())).thenReturn(new DeliveryAnalyticsData(List.of(),List.of(),List.of(),List.of(),List.of(),List.of()));
        when(repo.loadCredits(anyLong(),any(),any(),any())).thenReturn(DeliveryAnalyticsCredits.empty());
        var service=new DeliveryAnalyticsService(repo,new DeliveryAnalyticsCalculator(new MainlandWorkCalendar()));
        try {
            assertThrows(IllegalArgumentException.class,()->service.get(1,7));
            for(int i=0;i<20;i++)service.get(1,90);
            for(int i=0;i<200&&!"READY".equals(service.get(1,30).status());i++)Thread.sleep(10);
            assertEquals("READY",service.get(1,60).status());
            verify(repo,times(1)).load(eq(1L),any(),any());
            service.get(2,90);
            for(int i=0;i<200&&!"READY".equals(service.get(2,90).status());i++)Thread.sleep(10);
            verify(repo,times(1)).load(eq(2L),any(),any());
        } finally {service.close();}
    }
    @Test void failuresAreNotZeroMetricsAndAreNotRetriedOnEveryPoll() throws Exception {
        var repo=mock(DeliveryAnalyticsRepository.class);
        when(repo.load(anyLong(),any(),any())).thenThrow(new IllegalStateException("ROW_LIMIT"));
        when(repo.loadCredits(anyLong(),any(),any(),any())).thenReturn(DeliveryAnalyticsCredits.empty());
        var service=new DeliveryAnalyticsService(repo,new DeliveryAnalyticsCalculator(new MainlandWorkCalendar()));
        try {
            service.get(1,90);
            for(int i=0;i<200&&!"ERROR".equals(service.get(1,90).status());i++)Thread.sleep(10);
            var r=service.get(1,90);assertEquals("ERROR",r.status());assertNull(r.report());
            for(int i=0;i<20;i++)service.get(1,30);
            verify(repo,times(1)).load(eq(1L),any(),any());
        } finally {service.close();}
    }

    @Test void retryDoesNotExposeThePreviousBuildFailure() throws Exception {
        var repo=mock(DeliveryAnalyticsRepository.class);
        var release=new CountDownLatch(1);
        when(repo.load(anyLong(),any(),any())).thenThrow(new IllegalStateException("ROW_LIMIT"))
            .thenAnswer(call->{
                if(!release.await(5,TimeUnit.SECONDS))throw new IllegalStateException("test build timed out");
                return DeliveryAnalyticsCalculatorTest.empty();
            });
        when(repo.loadCredits(anyLong(),any(),any(),any())).thenReturn(DeliveryAnalyticsCredits.empty());
        var service=new DeliveryAnalyticsService(repo,new DeliveryAnalyticsCalculator(new MainlandWorkCalendar()));
        try {
            service.get(1,90);
            for(int i=0;i<200&&!"ERROR".equals(service.get(1,90).status());i++)Thread.sleep(10);
            assertEquals("BUILD_FAILED",service.get(1,90).errorCode());
            synchronized(service){
                @SuppressWarnings("unchecked")
                var cache=(Map<Long,DeliveryAnalyticsService.State>)ReflectionTestUtils.getField(service,"cache");
                cache.get(1L).expires=0;
            }
            var retry=service.get(1,90);
            assertEquals("COMPUTING",retry.status());
            assertNull(retry.errorCode(),"A new build must not carry the previous attempt's error");
            release.countDown();
            for(int i=0;i<200&&!"READY".equals(service.get(1,90).status());i++)Thread.sleep(10);
            assertEquals("READY",service.get(1,90).status());
            assertNull(service.get(1,90).errorCode());
        } finally {release.countDown();service.close();}
    }

    @Test void loadsWeeklyCreditsPerPeriodAndPropagatesSummary() throws Exception {
        var repo=mock(DeliveryAnalyticsRepository.class);
        when(repo.load(anyLong(),any(),any())).thenReturn(DeliveryAnalyticsCalculatorTest.empty());
        when(repo.loadCredits(anyLong(),any(),any(),any())).thenReturn(new DeliveryAnalyticsCredits(
            List.of(new DeliveryAnalyticsCredits.CreditWeek(LocalDate.of(2026,1,5),new BigDecimal("12.00"),3)),
            new BigDecimal("12.00"),3));
        var service=new DeliveryAnalyticsService(repo,new DeliveryAnalyticsCalculator(new MainlandWorkCalendar()));
        try {
            service.get(1,30);
            for(int i=0;i<200&&!"READY".equals(service.get(1,30).status());i++)Thread.sleep(10);
            var response=service.get(1,30);
            assertEquals("READY",response.status());
            var summary=response.report().summary();
            assertEquals(0,new BigDecimal("12.00").compareTo(summary.credits()));
            assertEquals(3L,summary.creditsWorkitems().longValue());
            assertEquals(0,new BigDecimal("4.00").compareTo(summary.creditsPerTask()));
            verify(repo,times(3)).loadCredits(eq(1L),any(LocalDateTime.class),any(LocalDateTime.class),any(java.time.ZoneId.class));
        } finally {service.close();}
    }

    @Test void resolvesWorkspaceTimezoneForBuildsAndInvalidatesCachedReports() throws Exception {
        var repo=mock(DeliveryAnalyticsRepository.class);
        when(repo.load(anyLong(),any(),any())).thenReturn(DeliveryAnalyticsCalculatorTest.empty());
        when(repo.loadCredits(anyLong(),any(),any(),any())).thenReturn(DeliveryAnalyticsCredits.empty());
        var workHours=mock(com.aliyun.autowonder.insights.workhours.InsightsWorkHoursService.class);
        var newYork=java.time.ZoneId.of("America/New_York");
        when(workHours.effectiveZone(1L)).thenReturn(newYork);
        var service=new DeliveryAnalyticsService(repo,new DeliveryAnalyticsCalculator(new MainlandWorkCalendar()),
                new com.aliyun.autowonder.insights.participation.HumanAgentParticipationProperties(),workHours);
        try {
            service.get(1,30);
            for(int i=0;i<200&&!"READY".equals(service.get(1,30).status());i++)Thread.sleep(10);
            var nowCaptor=org.mockito.ArgumentCaptor.forClass(LocalDateTime.class);
            var zoneCaptor=org.mockito.ArgumentCaptor.forClass(java.time.ZoneId.class);
            verify(repo).load(eq(1L),nowCaptor.capture(),zoneCaptor.capture());
            assertEquals(newYork,zoneCaptor.getValue());
            assertTrue(java.time.Duration.between(nowCaptor.getValue(),LocalDateTime.now(newYork)).abs().getSeconds()<5);
            service.invalidate(1L);
            service.get(1,30);
            for(int i=0;i<200&&!"READY".equals(service.get(1,30).status());i++)Thread.sleep(10);
            verify(repo,times(2)).load(eq(1L),any(LocalDateTime.class),eq(newYork));
        } finally {service.close();}
    }

    @Test void blankServerTimezoneFallsBackToShanghaiWhenNoWorkspaceTimezoneService() throws Exception {
        var repo=mock(DeliveryAnalyticsRepository.class);
        when(repo.load(anyLong(),any(),any())).thenReturn(DeliveryAnalyticsCalculatorTest.empty());
        when(repo.loadCredits(anyLong(),any(),any(),any())).thenReturn(DeliveryAnalyticsCredits.empty());
        var props=new com.aliyun.autowonder.insights.participation.HumanAgentParticipationProperties();
        props.setTimezone(" ");
        var service=new DeliveryAnalyticsService(repo,new DeliveryAnalyticsCalculator(new MainlandWorkCalendar()),props,null);
        try {
            service.get(1,30);
            for(int i=0;i<200&&!"READY".equals(service.get(1,30).status());i++)Thread.sleep(10);
            verify(repo).load(eq(1L),any(LocalDateTime.class),eq(java.time.ZoneId.of("Asia/Shanghai")));
            service.invalidate(99L);
        } finally {service.close();}
        props.setTimezone(null);
        var nullService=new DeliveryAnalyticsService(repo,new DeliveryAnalyticsCalculator(new MainlandWorkCalendar()),props,null);
        try {
            nullService.get(2,30);
            for(int i=0;i<200&&!"READY".equals(nullService.get(2,30).status());i++)Thread.sleep(10);
            verify(repo).load(eq(2L),any(LocalDateTime.class),eq(java.time.ZoneId.of("Asia/Shanghai")));
        } finally {nullService.close();}
    }
}
