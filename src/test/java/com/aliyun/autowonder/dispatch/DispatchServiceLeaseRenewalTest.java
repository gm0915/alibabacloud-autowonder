package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.agent.AgentDao;
import com.aliyun.autowonder.agent.AgentVersionDao;
import com.aliyun.autowonder.executor.ExecutorDispatchSnapshot;
import com.aliyun.autowonder.executor.ExecutorRegistry;
import com.aliyun.autowonder.redis.RedisManager;
import com.aliyun.autowonder.taskpackage.TaskPackager;
import com.aliyun.autowonder.workitem.WorkitemDao;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DispatchServiceLeaseRenewalTest {

    private DispatchDao dispatchDao;
    private ExecutorRegistry registry;
    private DispatchService service;

    @BeforeEach
    void setUp() {
        dispatchDao = mock(DispatchDao.class);
        registry = mock(ExecutorRegistry.class);
        service = new DispatchService(dispatchDao, mock(DispatchRuntimeEventDao.class),
                mock(WorkitemDao.class), mock(AgentDao.class), mock(AgentVersionDao.class),
                mock(ExecutorSelector.class), mock(PackageContextAssembler.class),
                mock(TaskPackager.class), mock(DispatchTransport.class), mock(SdlcDriver.class),
                mock(RedisManager.class), mock(DispatchCheckpointService.class), null, registry);
    }

    private static ExecutorDispatchSnapshot snapshot(int capacity) {
        return new ExecutorDispatchSnapshot("session", capacity, true, true,
                Set.of(), Set.of(), Set.of(), Set.of(), null, System.currentTimeMillis());
    }

    private static List<Long> ids(int count) {
        return IntStream.rangeClosed(1, count).mapToObj(Long::valueOf).collect(Collectors.toList());
    }

    @SuppressWarnings("unchecked")
    private List<List<Long>> capturedTouches() {
        ArgumentCaptor<List<Long>> captor = ArgumentCaptor.forClass(List.class);
        verify(dispatchDao, atLeastOnce()).touchOwnedActive(org.mockito.ArgumentMatchers.eq(7L),
                org.mockito.ArgumentMatchers.eq(9L), captor.capture());
        return captor.getAllValues();
    }

    @Test
    void renewsEveryReportedDispatchUpToTheReportedCapacity() {
        when(registry.currentDispatchSnapshot(9L)).thenReturn(Optional.of(snapshot(1200)));

        service.renewActiveLeases(7L, 9L, ids(120));

        List<Long> touched = capturedTouches().stream().flatMap(List::stream).collect(Collectors.toList());
        assertEquals(120, touched.size());
        // The 51st running dispatch must be renewed; the historical fixed 50 cap dropped it.
        assertTrue(touched.contains(51L));
    }

    @Test
    void keepsTheHistoricalFiftyFloorForSmallerCapacity() {
        when(registry.currentDispatchSnapshot(9L)).thenReturn(Optional.of(snapshot(10)));

        service.renewActiveLeases(7L, 9L, ids(120));

        List<Long> touched = capturedTouches().stream().flatMap(List::stream).collect(Collectors.toList());
        assertEquals(50, touched.size());
        assertTrue(touched.contains(50L));
        assertFalse(touched.contains(51L));
    }

    @Test
    void batchesLargeRenewalsWithinOneBoundStatement() {
        when(registry.currentDispatchSnapshot(9L)).thenReturn(Optional.of(snapshot(2000)));

        service.renewActiveLeases(7L, 9L, ids(1200));

        List<List<Long>> touches = capturedTouches();
        assertEquals(3, touches.size());
        assertEquals(List.of(500, 500, 200), touches.stream().map(List::size).collect(Collectors.toList()));
    }

    @Test
    void skipsManagedBindingsAndEmptyInventories() {
        var ownership = mock(ExecutionOwnershipService.class);
        when(ownership.isManagedBinding(7L, 9L)).thenReturn(true);
        when(registry.currentDispatchSnapshot(9L)).thenReturn(Optional.of(snapshot(1200)));
        service.setExecutionOwnership(ownership);

        service.renewActiveLeases(7L, 9L, ids(120));

        verifyNoInteractions(dispatchDao);
    }

    @Test
    void undefinedCapacityFallsBackToTheHistoricalFloor() {
        when(registry.currentDispatchSnapshot(9L)).thenReturn(Optional.empty());

        service.renewActiveLeases(7L, 9L, ids(120));

        List<Long> touched = capturedTouches().stream().flatMap(List::stream).collect(Collectors.toList());
        assertEquals(50, touched.size());
    }

    @Test
    void missingRegistryKeepsTheHistoricalFloor() {
        DispatchService withoutRegistry = new DispatchService(dispatchDao, mock(DispatchRuntimeEventDao.class),
                mock(WorkitemDao.class), mock(AgentDao.class), mock(AgentVersionDao.class),
                mock(ExecutorSelector.class), mock(PackageContextAssembler.class),
                mock(TaskPackager.class), mock(DispatchTransport.class), mock(SdlcDriver.class),
                mock(RedisManager.class), mock(DispatchCheckpointService.class), null, null);

        withoutRegistry.renewActiveLeases(7L, 9L, ids(120));

        List<Long> touched = capturedTouches().stream().flatMap(List::stream).collect(Collectors.toList());
        assertEquals(50, touched.size());
    }
}
