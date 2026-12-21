package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.agent.AgentDao;
import com.aliyun.autowonder.agent.AgentVersionDao;
import com.aliyun.autowonder.redis.RedisManager;
import com.aliyun.autowonder.taskpackage.TaskPackager;
import com.aliyun.autowonder.workitem.WorkitemDao;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DispatchServiceDiagnosticOwnershipTest {

    private DispatchDao dispatchDao;
    private DispatchService service;

    @BeforeEach
    void setUp() {
        dispatchDao = mock(DispatchDao.class);
        service = new DispatchService(dispatchDao, mock(DispatchRuntimeEventDao.class),
                mock(WorkitemDao.class), mock(AgentDao.class), mock(AgentVersionDao.class),
                mock(ExecutorSelector.class), mock(PackageContextAssembler.class),
                mock(TaskPackager.class), mock(DispatchTransport.class), mock(SdlcDriver.class),
                mock(RedisManager.class), mock(DispatchCheckpointService.class));
    }

    private DispatchDO dispatch(long tenantId, long executorId, String status) {
        DispatchDO d = new DispatchDO();
        d.setId(55L);
        d.setTenantId(tenantId);
        d.setExecutorId(executorId);
        d.setStatus(status);
        return d;
    }

    @Test
    void acceptsRecoverableDispatchOwnedByTheSameExecutor() {
        when(dispatchDao.findById(55L)).thenReturn(dispatch(100L, 1L, DispatchStatus.RUNNING));
        assertTrue(service.ownsActiveDispatchForDiagnostic(100L, 1L, 55L));
    }

    @Test
    void acceptsAckedDispatchOwnedByTheSameExecutor() {
        when(dispatchDao.findById(55L)).thenReturn(dispatch(100L, 1L, DispatchStatus.ACKED));
        assertTrue(service.ownsActiveDispatchForDiagnostic(100L, 1L, 55L));
    }

    @Test
    void acceptsDispatchedDispatchOwnedByTheSameExecutor() {
        when(dispatchDao.findById(55L)).thenReturn(dispatch(100L, 1L, DispatchStatus.DISPATCHED));
        assertTrue(service.ownsActiveDispatchForDiagnostic(100L, 1L, 55L));
    }

    @Test
    void acceptsWhenRecoveryServiceReportsNoFence() {
        DispatchDO d = dispatch(100L, 1L, DispatchStatus.RUNNING);
        when(dispatchDao.findById(55L)).thenReturn(d);
        DispatchRecoveryService recovery = mock(DispatchRecoveryService.class);
        when(recovery.fenced(d)).thenReturn(false);
        service.setRecoveryService(recovery);
        assertTrue(service.ownsActiveDispatchForDiagnostic(100L, 1L, 55L));
    }

    @Test
    void rejectsDispatchOwnedByAnotherExecutor() {
        when(dispatchDao.findById(55L)).thenReturn(dispatch(100L, 2L, DispatchStatus.RUNNING));
        assertFalse(service.ownsActiveDispatchForDiagnostic(100L, 1L, 55L));
    }

    @Test
    void rejectsTerminalDispatch() {
        when(dispatchDao.findById(55L)).thenReturn(dispatch(100L, 1L, DispatchStatus.SUCCEEDED));
        assertFalse(service.ownsActiveDispatchForDiagnostic(100L, 1L, 55L));
    }

    @Test
    void rejectsDispatchFromAnotherTenant() {
        when(dispatchDao.findById(55L)).thenReturn(dispatch(200L, 1L, DispatchStatus.RUNNING));
        assertFalse(service.ownsActiveDispatchForDiagnostic(100L, 1L, 55L));
    }

    @Test
    void rejectsCancelRequestedDispatch() {
        DispatchDO d = dispatch(100L, 1L, DispatchStatus.RUNNING);
        when(dispatchDao.findById(55L)).thenReturn(d);
        DispatchRecoveryService recovery = mock(DispatchRecoveryService.class);
        when(recovery.fenced(d)).thenReturn(true);
        service.setRecoveryService(recovery);
        assertFalse(service.ownsActiveDispatchForDiagnostic(100L, 1L, 55L));
    }
}
