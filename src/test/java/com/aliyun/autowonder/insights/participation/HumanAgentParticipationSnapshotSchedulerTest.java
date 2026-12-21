package com.aliyun.autowonder.insights.participation;

import com.aliyun.autowonder.workspace.WorkspaceDO;
import com.aliyun.autowonder.workspace.WorkspaceDao;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class HumanAgentParticipationSnapshotSchedulerTest {
    @Test
    void nightlyUsesOneIndependentBatchAndContinuesAfterTenantFailure() throws Exception {
        var dao = mock(WorkspaceDao.class);
        var workspaces = LongStream.rangeClosed(1, 44).mapToObj(id -> {
            var tenant = new WorkspaceDO();
            tenant.setId(id);
            return tenant;
        }).toList();
        when(dao.listActive()).thenReturn(workspaces);
        var service = mock(HumanAgentParticipationRefreshService.class);
        when(service.zoneFor(anyLong())).thenReturn(ZoneId.of("Asia/Shanghai"));
        var scheduler = new HumanAgentParticipationSnapshotScheduler(dao, service,
                new HumanAgentParticipationProperties());
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var completed = new CountDownLatch(workspaces.size());
        doAnswer(call -> {
            long id = call.getArgument(0);
            if (id == 1L) {
                started.countDown();
                release.await();
            }
            completed.countDown();
            if (id == 5L) throw new IllegalStateException("isolated failure");
            return null;
        }).when(service).refresh(anyLong(), any(LocalDate.class));
        try {
            scheduler.nightlyRebuild();
            assertTrue(started.await(5, TimeUnit.SECONDS));
            assertThrows(RejectedExecutionException.class, scheduler::nightlyRebuild);
            release.countDown();
            assertTrue(completed.await(5, TimeUnit.SECONDS));
            for (var workspace : workspaces) verify(service).refresh(eq(workspace.getId()), any(LocalDate.class));
            verify(service, never()).requestRefresh(anyLong());
        } finally {
            release.countDown();
            scheduler.destroy();
        }
    }

    @Test
    void nightlyComputesDataThroughPerTenantTimezone() throws Exception {
        var dao = mock(WorkspaceDao.class);
        var first = new WorkspaceDO();
        first.setId(1L);
        var second = new WorkspaceDO();
        second.setId(2L);
        when(dao.listActive()).thenReturn(List.of(first, second));
        var service = mock(HumanAgentParticipationRefreshService.class);
        var kiritimati = ZoneId.of("Pacific/Kiritimati");
        var pagoPago = ZoneId.of("Pacific/Pago_Pago");
        when(service.zoneFor(1L)).thenReturn(kiritimati);
        when(service.zoneFor(2L)).thenReturn(pagoPago);
        var completed = new CountDownLatch(2);
        doAnswer(call -> { completed.countDown(); return null; }).when(service).refresh(anyLong(), any(LocalDate.class));
        var scheduler = new HumanAgentParticipationSnapshotScheduler(dao, service,
                new HumanAgentParticipationProperties());
        try {
            scheduler.nightlyRebuild();
            assertTrue(completed.await(5, TimeUnit.SECONDS));
            verify(service).refresh(1L, LocalDate.now(kiritimati).minusDays(1));
            verify(service).refresh(2L, LocalDate.now(pagoPago).minusDays(1));
        } finally {
            scheduler.destroy();
        }
    }
}
