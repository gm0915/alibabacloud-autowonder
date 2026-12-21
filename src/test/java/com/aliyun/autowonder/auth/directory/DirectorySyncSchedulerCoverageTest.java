package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Date;
import java.util.List;
import java.util.Map;

class DirectorySyncSchedulerCoverageTest {

    private final DirectorySourceDao sources = mock(DirectorySourceDao.class);
    private final DirectoryWriteDao writes = mock(DirectoryWriteDao.class);
    private final DirectoryConfigurationService configurations =
            mock(DirectoryConfigurationService.class);
    private final DirectorySyncService sync = mock(DirectorySyncService.class);
    private final DirectoryScheduleService scheduling = mock(DirectoryScheduleService.class);
    private final DirectoryProposalDao proposals = mock(DirectoryProposalDao.class);
    private final DirectorySyncScheduler scheduler =
            new DirectorySyncScheduler(sources, writes, configurations, sync);

    DirectorySyncSchedulerCoverageTest() {
        ReflectionTestUtils.setField(scheduler, "scheduling", scheduling);
        ReflectionTestUtils.setField(scheduler, "proposals", proposals);
    }

    @Test
    void skipsDisabledScimAndMissingEnabledFlagsBeforeReadingConfiguration() {
        when(sources.listAll())
                .thenReturn(
                        List.of(
                                source(1L, "DINGTALK", 0),
                                source(2L, "SCIM", 1),
                                source(3L, "LDAP", null)));
        scheduler.tick();
        verify(writes, never()).configuration(anyLong());
        verifyNoInteractions(configurations, sync, scheduling, proposals);
    }

    @Test
    void skipsSourceWhenConfigurationMissingOrUncheckedVersionDiffers() {
        var unchecked = configuration(2L, 1L);
        var missing = source(1L, "DINGTALK", 1);
        var stale = source(2L, "DINGTALK", 1);
        when(sources.listAll()).thenReturn(List.of(missing, stale));
        when(writes.configuration(1L)).thenReturn(null);
        when(writes.configuration(2L)).thenReturn(unchecked);
        scheduler.tick();
        verifyNoInteractions(configurations, sync, scheduling, proposals);
    }

    @Test
    void skipsNonNumericAndSubFiveMinuteIntervalsAndOpenProposals() {
        when(sources.listAll())
                .thenReturn(
                        List.of(
                                source(1L, "DINGTALK", 1),
                                source(2L, "DINGTALK", 1),
                                source(3L, "DINGTALK", 1),
                                source(4L, "DINGTALK", 1)));
        var config = configuration(1L, 1L);
        for (long id = 1; id <= 4; id++) when(writes.configuration(id)).thenReturn(config);
        when(configurations.config(config))
                .thenReturn(
                        Map.<String, Object>of("syncIntervalMinutes", "sixty"),
                        Map.<String, Object>of("syncIntervalMinutes", 4),
                        Map.<String, Object>of("syncIntervalMinutes", 5),
                        Map.<String, Object>of("syncIntervalMinutes", 5));
        when(proposals.openCount(3L)).thenReturn(0L);
        when(proposals.openCount(4L)).thenReturn(1L);
        when(scheduling.ready(eq(3L), eq(5), nullable(Date.class))).thenReturn(false);
        scheduler.tick();
        verifyNoInteractions(sync);
        verify(proposals, never()).openCount(1L);
        verify(proposals, never()).openCount(2L);
        verify(proposals).openCount(3L);
        verify(proposals).openCount(4L);
        verify(scheduling).ready(eq(3L), eq(5), isNull());
        verify(scheduling, never()).ready(eq(4L), anyInt(), any());
    }

    @Test
    void runsSourceWhenIntervalDefaultElapsedAndLeaseReady() {
        var source = source(1L, "DINGTALK", 1);
        source.setLastSuccessfulSyncAt(new Date(0));
        when(sources.listAll()).thenReturn(List.of(source));
        var config = configuration(1L, 1L);
        when(writes.configuration(1L)).thenReturn(config);
        when(configurations.config(config)).thenReturn(Map.of());
        when(proposals.openCount(1L)).thenReturn(0L);
        when(scheduling.ready(eq(1L), eq(60), any(Date.class))).thenReturn(true);
        scheduler.tick();
        verify(sync).run(1L, false, null);
    }

    @Test
    void doesNotRunWhenScheduleIsNotReady() {
        var source = source(1L, "DINGTALK", 1);
        when(sources.listAll()).thenReturn(List.of(source));
        var config = configuration(1L, 1L);
        when(writes.configuration(1L)).thenReturn(config);
        when(configurations.config(config)).thenReturn(Map.of("syncIntervalMinutes", 30));
        when(proposals.openCount(1L)).thenReturn(0L);
        when(scheduling.ready(eq(1L), eq(30), isNull())).thenReturn(false);
        scheduler.tick();
        verifyNoInteractions(sync);
    }

    @Test
    void swallowsLeaseAndRuntimeFailuresButContinuesWithNextSource() {
        when(sources.listAll())
                .thenReturn(
                        List.of(
                                source(1L, "DINGTALK", 1),
                                source(2L, "DINGTALK", 1),
                                source(3L, "DINGTALK", 1)));
        var config = configuration(1L, 1L);
        for (long id = 1; id <= 3; id++) when(writes.configuration(id)).thenReturn(config);
        when(configurations.config(config)).thenReturn(Map.of("syncIntervalMinutes", 10));
        when(proposals.openCount(anyLong())).thenReturn(0L);
        when(scheduling.ready(eq(1L), eq(10), nullable(Date.class)))
                .thenThrow(new DirectoryLeaseUnavailableException());
        when(scheduling.ready(eq(2L), eq(10), nullable(Date.class)))
                .thenThrow(new IllegalStateException("boom"));
        when(scheduling.ready(eq(3L), eq(10), nullable(Date.class))).thenReturn(true);
        assertDoesNotThrow(scheduler::tick);
        verify(sync).run(3L, false, null);
        verify(sync, never()).run(eq(1L), anyBoolean(), any());
        verify(sync, never()).run(eq(2L), anyBoolean(), any());
    }

    private static DirectorySourceDO source(long id, String type, Integer enabled) {
        var source = new DirectorySourceDO();
        source.setId(id);
        source.setSourceType(type);
        source.setEnabled(enabled);
        return source;
    }

    private static DirectoryConfigurationDO configuration(long version, long checked) {
        var config = new DirectoryConfigurationDO();
        config.setVersion(version);
        config.setCheckedVersion(checked);
        return config;
    }
}
