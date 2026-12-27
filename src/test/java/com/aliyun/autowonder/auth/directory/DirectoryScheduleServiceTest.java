package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;

import java.util.*;

class DirectoryScheduleServiceTest {
    @Test
    void lastFailedAttemptAndRetryAfterPreventEveryMinutePolling() {
        var dao = mock(DirectoryScheduleDao.class);
        when(dao.state(1L))
                .thenReturn(
                        Map.of(
                                "last_status",
                                "FAILED",
                                "consecutive_failures",
                                2,
                                "next_attempt_at",
                                new Date(System.currentTimeMillis() + 7200000)));
        var service = new DirectoryScheduleService(dao, mock(DirectoryWriteDao.class));
        assertFalse(service.ready(1L, 60, new Date(0)));
        assertNotNull(service.nextRetry(1L));
        long started = System.currentTimeMillis();
        service.completed(1L, "FAILED", 60, 7200);
        var next = org.mockito.ArgumentCaptor.forClass(Date.class);
        verify(dao).save(eq(1L), next.capture(), eq(3), eq("FAILED"));
        assertTrue(next.getValue().getTime() >= started + 7200000);
        assertEquals(60, DirectoryScheduleService.retryDelaySeconds(1, 0));
        assertEquals(240, DirectoryScheduleService.retryDelaySeconds(3, 0));
        assertEquals(3600, DirectoryScheduleService.retryDelaySeconds(20, 0));
    }

    @Test
    void pendingReviewStopsSchedulingWithoutAdvancingSuccessfulTime() {
        var source = new DirectorySourceDO();
        source.setId(1L);
        source.setSourceType("DINGTALK");
        source.setEnabled(1);
        var sources = mock(DirectorySourceDao.class);
        when(sources.listAll()).thenReturn(List.of(source));
        var writes = mock(DirectoryWriteDao.class);
        var row = new DirectoryConfigurationDO();
        row.setVersion(1L);
        row.setCheckedVersion(1L);
        when(writes.configuration(1L)).thenReturn(row);
        var configs = mock(DirectoryConfigurationService.class);
        when(configs.config(row)).thenReturn(Map.of("syncIntervalMinutes", 5));
        var sync = mock(DirectorySyncService.class);
        var proposals = mock(DirectoryProposalDao.class);
        when(proposals.openCount(1L)).thenReturn(1L);
        var scheduler = new DirectorySyncScheduler(sources, writes, configs, sync);
        org.springframework.test.util.ReflectionTestUtils.setField(
                scheduler, "proposals", proposals);
        org.springframework.test.util.ReflectionTestUtils.setField(
                scheduler, "scheduling", mock(DirectoryScheduleService.class));
        scheduler.tick();
        verifyNoInteractions(sync);
    }

    @Test
    void httpRetryAfterSupportsBothSecondsAndHttpDate() {
        assertEquals(7200, DirectoryHttpClient.retryAfter("7200"));
        String next =
                java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC)
                        .plusHours(1)
                        .format(java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME);
        assertTrue(DirectoryHttpClient.retryAfter(next) >= 3598);
    }
}
