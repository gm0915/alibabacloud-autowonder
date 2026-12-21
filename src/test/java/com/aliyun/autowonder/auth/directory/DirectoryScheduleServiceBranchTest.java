package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Date;
import java.util.Map;

/** Branch coverage for schedule readiness, retry windows and exponential backoff edges. */
class DirectoryScheduleServiceBranchTest {

    @Test
    void readyFallsBackToLastSuccessWhenStateHasNoDate() {
        var dao = mock(DirectoryScheduleDao.class);
        var service = new DirectoryScheduleService(dao, mock(DirectoryWriteDao.class));
        when(dao.state(1L)).thenReturn(null);

        assertTrue(service.ready(1L, 60, null));
        assertTrue(service.ready(1L, 60, new Date(System.currentTimeMillis() - 3600000)));
        assertFalse(service.ready(1L, 60, new Date()));
        assertTrue(service.ready(1L, 0, new Date()));

        when(dao.state(1L)).thenReturn(Map.of("next_attempt_at", "not-a-date"));
        assertTrue(service.ready(1L, 60, null));
        assertTrue(service.ready(1L, 60, new Date(System.currentTimeMillis() - 3600000)));
        assertFalse(service.ready(1L, 60, new Date()));
    }

    @Test
    void readyUsesScheduledNextAttemptDateBranches() {
        var dao = mock(DirectoryScheduleDao.class);
        var service = new DirectoryScheduleService(dao, mock(DirectoryWriteDao.class));

        when(dao.state(1L)).thenReturn(Map.of("next_attempt_at", new Date(0)));
        assertTrue(service.ready(1L, 60, new Date()));

        when(dao.state(1L))
                .thenReturn(
                        Map.of(
                                "next_attempt_at",
                                new Date(System.currentTimeMillis() + 600000)));
        assertFalse(service.ready(1L, 60, new Date(0)));
    }

    @Test
    void nextRetryRequiresFailedStatusAndFutureDate() {
        var dao = mock(DirectoryScheduleDao.class);
        var service = new DirectoryScheduleService(dao, mock(DirectoryWriteDao.class));
        when(dao.state(1L)).thenReturn(null);
        assertNull(service.nextRetry(1L));

        var future = new Date(System.currentTimeMillis() + 600000);
        when(dao.state(1L))
                .thenReturn(Map.of("last_status", "SUCCEEDED", "next_attempt_at", future));
        assertNull(service.nextRetry(1L));

        when(dao.state(1L))
                .thenReturn(Map.of("last_status", "FAILED", "next_attempt_at", "not-a-date"));
        assertNull(service.nextRetry(1L));

        when(dao.state(1L))
                .thenReturn(
                        Map.of(
                                "last_status", "FAILED",
                                "next_attempt_at", new Date(0)));
        assertNull(service.nextRetry(1L));

        when(dao.state(1L)).thenReturn(Map.of("last_status", "FAILED"));
        assertNull(service.nextRetry(1L));

        when(dao.state(1L))
                .thenReturn(Map.of("last_status", "FAILED", "next_attempt_at", future));
        assertEquals(future, service.nextRetry(1L));
    }

    @Test
    void completedFailureCountsConsecutiveFailuresAndUsesRetryAfter() {
        var dao = mock(DirectoryScheduleDao.class);
        var writes = mock(DirectoryWriteDao.class);
        var service = new DirectoryScheduleService(dao, writes);
        when(dao.state(1L)).thenReturn(null);

        long start = System.currentTimeMillis();
        service.completed(1L, "FAILED", 60, 0);
        long end = System.currentTimeMillis();
        ArgumentCaptor<Date> next = ArgumentCaptor.forClass(Date.class);
        verify(writes).lockSource(1L);
        verify(dao).save(eq(1L), next.capture(), eq(1), eq("FAILED"));
        assertTrue(next.getValue().getTime() >= start + 60000);
        assertTrue(next.getValue().getTime() <= end + 60000);

        when(dao.state(1L)).thenReturn(Map.of("consecutive_failures", 2));
        start = System.currentTimeMillis();
        service.completed(1L, "FAILED", 60, 0);
        end = System.currentTimeMillis();
        next = ArgumentCaptor.forClass(Date.class);
        verify(dao).save(eq(1L), next.capture(), eq(3), eq("FAILED"));
        assertTrue(next.getValue().getTime() >= start + 240000);
        assertTrue(next.getValue().getTime() <= end + 240000);

        when(dao.state(1L)).thenReturn(Map.of("consecutive_failures", "not-a-number"));
        service.completed(1L, "FAILED", 60, 0);
        verify(dao, times(2)).save(eq(1L), any(Date.class), eq(1), eq("FAILED"));

        when(dao.state(1L)).thenReturn(Map.of("consecutive_failures", 1));
        start = System.currentTimeMillis();
        service.completed(1L, "FAILED", 60, 7200);
        end = System.currentTimeMillis();
        next = ArgumentCaptor.forClass(Date.class);
        verify(dao).save(eq(1L), next.capture(), eq(2), eq("FAILED"));
        assertTrue(next.getValue().getTime() >= start + 7200000);
        assertTrue(next.getValue().getTime() <= end + 7200000);

        when(dao.state(1L)).thenReturn(null);
        start = System.currentTimeMillis();
        service.completed(1L, "FAILED", 60, -5);
        end = System.currentTimeMillis();
        next = ArgumentCaptor.forClass(Date.class);
        verify(dao, atLeastOnce()).save(eq(1L), next.capture(), eq(1), eq("FAILED"));
        Date last = next.getAllValues().get(next.getAllValues().size() - 1);
        assertTrue(last.getTime() >= start + 60000);
        assertTrue(last.getTime() <= end + 60000);
    }

    @Test
    void completedSuccessPendingReviewAndZeroIntervalBranches() {
        var dao = mock(DirectoryScheduleDao.class);
        var writes = mock(DirectoryWriteDao.class);
        var service = new DirectoryScheduleService(dao, writes);
        when(dao.state(1L)).thenReturn(null);

        long start = System.currentTimeMillis();
        service.completed(1L, "SUCCEEDED", 5, 9999);
        long end = System.currentTimeMillis();
        ArgumentCaptor<Date> next = ArgumentCaptor.forClass(Date.class);
        verify(dao).save(eq(1L), next.capture(), eq(0), eq("SUCCEEDED"));
        assertTrue(next.getValue().getTime() >= start + 300000);
        assertTrue(next.getValue().getTime() <= end + 300000);

        service.completed(1L, "PENDING_REVIEW", 5, 30);
        verify(dao).save(eq(1L), isNull(), eq(0), eq("PENDING_REVIEW"));

        start = System.currentTimeMillis();
        service.completed(1L, "OTHER", 0, 30);
        end = System.currentTimeMillis();
        next = ArgumentCaptor.forClass(Date.class);
        verify(dao).save(eq(1L), next.capture(), eq(0), eq("OTHER"));
        assertTrue(next.getValue().getTime() >= start);
        assertTrue(next.getValue().getTime() <= end + 100);
        verify(writes, times(3)).lockSource(1L);
    }

    @Test
    void retryDelayCoversAllExponentialAndRetryAfterBounds() {
        assertEquals(60, DirectoryScheduleService.retryDelaySeconds(1, 0));
        assertEquals(60, DirectoryScheduleService.retryDelaySeconds(0, 0));
        assertEquals(60, DirectoryScheduleService.retryDelaySeconds(-5, 0));
        assertEquals(120, DirectoryScheduleService.retryDelaySeconds(2, 0));
        assertEquals(240, DirectoryScheduleService.retryDelaySeconds(3, 0));
        assertEquals(480, DirectoryScheduleService.retryDelaySeconds(4, 0));
        assertEquals(960, DirectoryScheduleService.retryDelaySeconds(5, 0));
        assertEquals(1920, DirectoryScheduleService.retryDelaySeconds(6, 0));
        assertEquals(3600, DirectoryScheduleService.retryDelaySeconds(7, 0));
        assertEquals(3600, DirectoryScheduleService.retryDelaySeconds(20, 0));
        assertEquals(60, DirectoryScheduleService.retryDelaySeconds(1, -10));
        assertEquals(120, DirectoryScheduleService.retryDelaySeconds(2, 120));
        assertEquals(120, DirectoryScheduleService.retryDelaySeconds(2, 100));
        assertEquals(500, DirectoryScheduleService.retryDelaySeconds(1, 500));
        assertEquals(5000, DirectoryScheduleService.retryDelaySeconds(7, 5000));
        assertEquals(7200, DirectoryScheduleService.retryDelaySeconds(1, 7200));
    }
}
