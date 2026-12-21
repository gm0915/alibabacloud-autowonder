package com.aliyun.autowonder.artifact;

import com.aliyun.autowonder.dispatch.DispatchDO;
import com.aliyun.autowonder.dispatch.DispatchDao;
import com.aliyun.autowonder.dispatch.DispatchRuntimeEventDao;
import com.aliyun.autowonder.dispatch.DispatchRuntimeEventDO;
import com.aliyun.autowonder.executor.ExecutorDO;
import com.aliyun.autowonder.executor.ExecutorDao;
import com.aliyun.autowonder.executor.TokenService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DaemonUploadAuthenticatorTest {

    private DispatchDao dispatchDao;
    private ExecutorDao executorDao;
    private TokenService tokenService;
    private DaemonUploadAuthenticator authenticator;
    private DispatchRuntimeEventDao runtimeEventDao;

    @BeforeEach
    void setUp() {
        dispatchDao = mock(DispatchDao.class);
        executorDao = mock(ExecutorDao.class);
        tokenService = mock(TokenService.class);
        runtimeEventDao = mock(DispatchRuntimeEventDao.class);
        authenticator = new DaemonUploadAuthenticator(dispatchDao, executorDao, tokenService, runtimeEventDao);
    }

    @Test
    void incompleteManagedBindingCannotDowngradeToLegacyAfterTokenAuthentication() {
        var d = new DispatchDO();
        d.setId(1L); d.setTenantId(100L); d.setExecutorId(900L); d.setWorkitemId(200L); d.setAgentId(300L);
        when(dispatchDao.findById(1L)).thenReturn(d);
        var e = new ExecutorDO();
        e.setId(900L); e.setTenantId(100L); e.setTokenRef("ref"); e.setManagementMode("managed");
        when(executorDao.findById(900L)).thenReturn(e);
        when(tokenService.validate("ref", "token")).thenReturn(true);
        assertFalse(authenticator.authenticate(1L, "token").isSuccess());
    }

    @Test
    void modeFlipCannotResurrectAnAlreadyManagedExecutionWithLegacyTokenRules() {
        var d = new DispatchDO();
        d.setId(1L); d.setTenantId(100L); d.setExecutorId(900L); d.setWorkitemId(200L); d.setAgentId(300L);
        d.setExecutionEpoch(1L); d.setOwnerWorkerGeneration(1L);
        when(dispatchDao.findById(1L)).thenReturn(d);
        var e = new ExecutorDO();
        e.setId(900L); e.setTenantId(100L); e.setTokenRef("ref"); e.setManagementMode("legacy");
        when(executorDao.findById(900L)).thenReturn(e);
        when(tokenService.validate("ref", "token")).thenReturn(true);
        assertFalse(authenticator.authenticate(1L, "token").isSuccess());
    }

    @Test
    void canceledExecutorMayNotWriteBusinessArtifacts() {
        var d = new DispatchDO(); d.setId(10L); d.setStatus("CANCELED");
        when(dispatchDao.findById(10L)).thenReturn(d);
        assertTrue(authenticator.isMutationFenced(10L));
    }

    @Test
    void successWhenTokenValid() {
        DispatchDO d = new DispatchDO();
        d.setId(1L);
        d.setExecutorId(900L);
        d.setTenantId(100L);
        d.setWorkitemId(200L);
        d.setAgentId(300L);
        d.setResumeMode("SIDE_INTERACTION");
        when(dispatchDao.findById(1L)).thenReturn(d);

        ExecutorDO e = new ExecutorDO();
        e.setId(900L);
        e.setTokenRef("ref_abc");
        when(executorDao.findById(900L)).thenReturn(e);
        when(tokenService.validate("ref_abc", "tok123")).thenReturn(true);

        DaemonUploadAuthenticator.AuthResult r = authenticator.authenticate(1L, "tok123");
        assertTrue(r.isSuccess());
        assertEquals(100L, r.getTenantId());
        assertEquals(200L, r.getWorkitemId());
        assertEquals(300L, r.getAgentId());
        assertEquals("SIDE_INTERACTION", r.getResumeMode());
        assertTrue(r.isInteractionDispatch());
        assertEquals("900:none", r.getRuntimeArchiveIdentity());
        var failover = new DispatchRuntimeEventDO();
        failover.setEventId("dispatch:1:executor-failover:3");
        when(runtimeEventDao.findLatestByDispatchAndType(100L, 1L, "dispatch.executor_failover")).thenReturn(failover);
        var afterFailover = authenticator.authenticate(1L, "tok123");
        d.setExecutorId(901L);
        assertEquals("900:dispatch:1:executor-failover:3", afterFailover.getRuntimeArchiveIdentity());
    }

    @Test
    void failWhenDispatchNotFound() {
        when(dispatchDao.findById(999L)).thenReturn(null);
        DaemonUploadAuthenticator.AuthResult r = authenticator.authenticate(999L, "tok");
        assertFalse(r.isSuccess());
    }

    @Test
    void failWhenTokenInvalid() {
        DispatchDO d = new DispatchDO();
        d.setId(1L);
        d.setExecutorId(900L);
        when(dispatchDao.findById(1L)).thenReturn(d);

        ExecutorDO e = new ExecutorDO();
        e.setId(900L);
        e.setTokenRef("ref_abc");
        when(executorDao.findById(900L)).thenReturn(e);
        when(tokenService.validate("ref_abc", "wrong")).thenReturn(false);

        DaemonUploadAuthenticator.AuthResult r = authenticator.authenticate(1L, "wrong");
        assertFalse(r.isSuccess());
    }

    @Test
    void failWhenExecutorNotFound() {
        DispatchDO d = new DispatchDO();
        d.setId(1L);
        d.setExecutorId(900L);
        when(dispatchDao.findById(1L)).thenReturn(d);
        when(executorDao.findById(900L)).thenReturn(null);

        DaemonUploadAuthenticator.AuthResult r = authenticator.authenticate(1L, "tok");
        assertFalse(r.isSuccess());
    }

    @Test
    void detailedAuthSeparatesMissingDispatchFromBadToken() {
        when(dispatchDao.findById(999L)).thenReturn(null);
        assertEquals(DaemonUploadAuthenticator.DetailedAuthStatus.DISPATCH_NOT_FOUND,
                authenticator.authenticateDetailed(999L, "tok").status());
        assertNull(authenticator.authenticateDetailed(999L, "tok").dispatch());

        DispatchDO d = new DispatchDO();
        d.setId(1L);
        d.setExecutorId(900L);
        d.setTenantId(100L);
        when(dispatchDao.findById(1L)).thenReturn(d);
        ExecutorDO e = new ExecutorDO();
        e.setId(900L);
        e.setTokenRef("ref_abc");
        when(executorDao.findById(900L)).thenReturn(e);
        when(tokenService.validate("ref_abc", "wrong")).thenReturn(false);
        assertEquals(DaemonUploadAuthenticator.DetailedAuthStatus.TOKEN_INVALID,
                authenticator.authenticateDetailed(1L, "wrong").status());

        when(tokenService.validate("ref_abc", "tok123")).thenReturn(true);
        DaemonUploadAuthenticator.DetailedAuthResult ok =
                authenticator.authenticateDetailed(1L, "tok123");
        assertEquals(DaemonUploadAuthenticator.DetailedAuthStatus.OK, ok.status());
        assertSame(d, ok.dispatch());
    }

    @Test
    void detailedAuthTreatsUnassignedExecutorAsTokenInvalid() {
        DispatchDO d = new DispatchDO();
        d.setId(2L);
        d.setExecutorId(null);
        when(dispatchDao.findById(2L)).thenReturn(d);

        assertEquals(DaemonUploadAuthenticator.DetailedAuthStatus.TOKEN_INVALID,
                authenticator.authenticateDetailed(2L, "tok").status());
        verifyNoInteractions(tokenService);
    }
}
