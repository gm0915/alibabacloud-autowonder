package com.aliyun.autowonder.mcp;

import com.aliyun.autowonder.access.WorkspaceAccessLevel;
import com.aliyun.autowonder.auth.jwt.JwtProperties;
import com.aliyun.autowonder.auth.jwt.JwtService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.dispatch.DispatchDO;
import com.aliyun.autowonder.dispatch.DispatchDao;
import com.aliyun.autowonder.dispatch.DispatchStatus;
import com.aliyun.autowonder.workspace.WorkspaceMemberDO;
import com.aliyun.autowonder.workspace.WorkspaceMemberDao;
import com.aliyun.autowonder.workitem.WorkitemDao;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.Environment;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DispatchMcpTokenServiceTest {

    private static final String SECRET =
            "test-secret-test-secret-test-secret-test-secret";
    private static final long DISPATCH_ID = 99L;
    private static final long TENANT_ID = 100L;
    private static final long USER_ID = 7L;

    private DispatchDao dispatchDao;
    private WorkspaceMemberDao workspaceMemberDao;
    private DispatchMcpTokenService service;

    @BeforeEach
    void setUp() {
        Environment env = mock(Environment.class);
        when(env.getActiveProfiles()).thenReturn(new String[]{"daily"});
        JwtProperties properties = new JwtProperties(env);
        properties.setSecret(SECRET);
        dispatchDao = mock(DispatchDao.class);
        workspaceMemberDao = mock(WorkspaceMemberDao.class);
        service = new DispatchMcpTokenService(
                new JwtService(properties), dispatchDao, mock(WorkitemDao.class), workspaceMemberDao);
    }

    @Test
    void workflowRestartRevokesOldCapabilitiesBeforeTheAsyncStopArrives() {
        DispatchDO d = dispatch(DispatchStatus.RUNNING);
        String token = service.issue(d);
        when(dispatchDao.findById(DISPATCH_ID)).thenReturn(d);
        var snapshots = mock(com.aliyun.autowonder.dispatch.DispatchWorkflowSnapshotStore.class);
        when(snapshots.fenced(d)).thenReturn(true);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "workflowSnapshots", snapshots);
        assertThrows(BizException.class, () -> service.authenticate(token));
    }

    @Test
    void cancellationIntentRevokesPreviouslyIssuedTokenWhileStopping() {
        DispatchDO d = dispatch(DispatchStatus.RUNNING);
        String token = service.issue(d);
        when(dispatchDao.findById(DISPATCH_ID)).thenReturn(d);
        var recovery = mock(com.aliyun.autowonder.dispatch.DispatchRecoveryService.class);
        when(recovery.fenced(d)).thenReturn(true);
        service.setRecovery(recovery);
        assertThrows(com.aliyun.autowonder.common.error.BizException.class, () -> service.authenticate(token));
    }

    @Test
    void issuedTokenPreservesDispatchProtocolClaimsAndTwentyFourHourTtl() {
        DispatchDO dispatch = dispatch(DispatchStatus.RUNNING);

        long before = System.currentTimeMillis();
        String token = service.issue(dispatch);
        long after = System.currentTimeMillis();

        assertTrue(token.startsWith("awdispatch_"));
        Claims claims = Jwts.parserBuilder()
                .setSigningKey(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8)))
                .build()
                .parseClaimsJws(token.substring("awdispatch_".length()))
                .getBody();
        assertEquals("dispatch-mcp", claims.get("purpose", String.class));
        assertEquals(DISPATCH_ID, claims.get("subjectId", Number.class).longValue());
        assertEquals(TENANT_ID, claims.get("workspace", Number.class).longValue());
        assertEquals(USER_ID, claims.get("uid", Number.class).longValue());
        assertEquals(String.valueOf(USER_ID), claims.getSubject());

        long ttlMillis = Duration.ofHours(24).toMillis();
        assertEquals(ttlMillis,
                claims.getExpiration().getTime() - claims.getIssuedAt().getTime());
        assertTrue(claims.getIssuedAt().getTime() >= before - 1_000L);
        assertTrue(claims.getExpiration().getTime() <= after + ttlMillis);
    }

    @Test
    void authenticatesOnlyEstablishedActiveDispatchStatesAsFixedReadWrite() {
        for (String status : List.of(
                DispatchStatus.PACKAGING,
                DispatchStatus.PENDING,
                DispatchStatus.DISPATCHED,
                DispatchStatus.ACKED,
                DispatchStatus.RUNNING,
                DispatchStatus.PAUSING)) {
            DispatchDO dispatch = dispatch(status);
            when(dispatchDao.findById(DISPATCH_ID)).thenReturn(dispatch);

            McpAccessTokenService.Principal principal =
                    service.authenticate(service.issue(dispatch));

            assertEquals(TENANT_ID, principal.workspaceId(), status);
            assertEquals(USER_ID, principal.userId(), status);
            assertEquals(-DISPATCH_ID, principal.tokenId(), status);
            assertEquals(WorkspaceAccessLevel.READ_WRITE, principal.accessLevel(), status);
            assertEquals(McpAccessTokenService.CredentialType.DISPATCH,
                    principal.credentialType(), status);
        }
    }

    @Test
    void rejectsTerminalOrOutOfContractDispatchStates() {
        for (String status : List.of(
                DispatchStatus.SUCCEEDED,
                DispatchStatus.FAILED,
                DispatchStatus.TIMEOUT,
                DispatchStatus.CANCELED,
                DispatchStatus.PAUSED,
                DispatchStatus.PAUSE_FAILED,
                DispatchStatus.WAITING_FOR_PAUSE)) {
            DispatchDO dispatch = dispatch(status);
            when(dispatchDao.findById(DISPATCH_ID)).thenReturn(dispatch);
            String token = service.issue(dispatch);

            assertThrows(BizException.class, () -> service.authenticate(token), status);
        }
    }

    @Test
    void memoryCapabilityRemainsValidAfterCompletedDispatch() {
        DispatchDO dispatch = dispatch(DispatchStatus.SUCCEEDED);
        dispatch.setAgentId(42L);
        when(dispatchDao.findById(DISPATCH_ID)).thenReturn(dispatch);

        DispatchMcpTokenService.DispatchPrincipal principal =
                service.authenticateMemoryDispatch(service.issue(dispatch));

        assertEquals(DISPATCH_ID, principal.dispatchId());
        assertEquals(42L, principal.agentId());
        assertEquals(TENANT_ID, principal.workspaceId());
    }

    @Test
    void memoryCapabilityRejectsTerminalStatesThatCannotRunMaintenance() {
        for (String status : List.of(DispatchStatus.FAILED, DispatchStatus.TIMEOUT, DispatchStatus.CANCELED,
                DispatchStatus.PAUSED, DispatchStatus.PAUSE_FAILED, DispatchStatus.WAITING_FOR_PAUSE)) {
            DispatchDO dispatch = dispatch(status);
            when(dispatchDao.findById(DISPATCH_ID)).thenReturn(dispatch);

            assertThrows(BizException.class,
                    () -> service.authenticateMemoryDispatch(service.issue(dispatch)), status);
        }
    }

    @Test
    void authenticateReflectsActualAdminAccessLevel() {
        DispatchDO dispatch = dispatch(DispatchStatus.RUNNING);
        when(dispatchDao.findById(DISPATCH_ID)).thenReturn(dispatch);
        WorkspaceMemberDO member = new WorkspaceMemberDO();
        member.setAccessLevel("ADMIN");
        when(workspaceMemberDao.findByWorkspaceAndUser(TENANT_ID, USER_ID)).thenReturn(member);

        McpAccessTokenService.Principal principal = service.authenticate(service.issue(dispatch));

        assertEquals(WorkspaceAccessLevel.ADMIN, principal.accessLevel());
    }

    @Test
    void authenticateFallsBackToReadWriteWhenMemberNotFound() {
        DispatchDO dispatch = dispatch(DispatchStatus.RUNNING);
        when(dispatchDao.findById(DISPATCH_ID)).thenReturn(dispatch);
        when(workspaceMemberDao.findByWorkspaceAndUser(TENANT_ID, USER_ID)).thenReturn(null);

        McpAccessTokenService.Principal principal = service.authenticate(service.issue(dispatch));

        assertEquals(WorkspaceAccessLevel.READ_WRITE, principal.accessLevel());
    }

    @Test
    void authenticateFallsBackToReadWriteForInvalidAccessLevel() {
        DispatchDO dispatch = dispatch(DispatchStatus.RUNNING);
        when(dispatchDao.findById(DISPATCH_ID)).thenReturn(dispatch);
        WorkspaceMemberDO member = new WorkspaceMemberDO();
        member.setAccessLevel("INVALID_LEVEL");
        when(workspaceMemberDao.findByWorkspaceAndUser(TENANT_ID, USER_ID)).thenReturn(member);

        McpAccessTokenService.Principal principal = service.authenticate(service.issue(dispatch));

        assertEquals(WorkspaceAccessLevel.READ_WRITE, principal.accessLevel());
    }

    @Test
    void managedTokenBindsAdmittedFenceWithoutFreezingShortGrantOrChangingActorTtl() {
        DispatchDO dispatch = dispatch(DispatchStatus.RUNNING);
        dispatch.setExecutorId(20L);
        when(dispatchDao.findById(DISPATCH_ID)).thenReturn(dispatch);
        var ownership = mock(com.aliyun.autowonder.dispatch.ExecutionOwnershipService.class);
        service.setExecutionOwnership(ownership);
        when(ownership.isManagedBinding(TENANT_ID, 20L)).thenReturn(true);
        var instance = new com.aliyun.autowonder.runtimeinstance.ManagedProtocol.InstanceRef("install",
                com.aliyun.autowonder.runtimeinstance.ManagedProtocol.Decimal.of(10),
                com.aliyun.autowonder.runtimeinstance.ManagedProtocol.Decimal.of(TENANT_ID),
                com.aliyun.autowonder.runtimeinstance.ManagedProtocol.Decimal.of(TENANT_ID));
        var fence = new com.aliyun.autowonder.runtimeinstance.ManagedProtocol.ExecutionFence(
                com.aliyun.autowonder.runtimeinstance.ManagedProtocol.Decimal.of(20),
                com.aliyun.autowonder.runtimeinstance.ManagedProtocol.Decimal.of(3),
                com.aliyun.autowonder.runtimeinstance.ManagedProtocol.Decimal.of(5),
                com.aliyun.autowonder.runtimeinstance.ManagedProtocol.Decimal.of(DISPATCH_ID), null,
                com.aliyun.autowonder.runtimeinstance.ManagedProtocol.Decimal.of(1));
        when(ownership.currentGrant(TENANT_ID, 20L, DISPATCH_ID, null)).thenReturn(
                new com.aliyun.autowonder.dispatch.ManagedExecutionGrant.Verified(instance,
                        new com.aliyun.autowonder.runtimeinstance.ManagedProtocol.ExecutionGrant(fence,
                                "2026-01-01T00:00:00Z", "short-proof-must-not-be-embedded"), "reservation"));
        String token = service.issue(dispatch);
        Claims claims = Jwts.parserBuilder().setSigningKey(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8)))
                .build().parseClaimsJws(token.substring("awdispatch_".length())).getBody();
        assertEquals(Duration.ofHours(24).toMillis(), claims.getExpiration().getTime() - claims.getIssuedAt().getTime());
        assertEquals(USER_ID, claims.get("uid", Number.class).longValue());
        assertTrue(!claims.toString().contains("short-proof"));
        var decoded = new com.fasterxml.jackson.databind.ObjectMapper().convertValue(claims.get("managedExecution"), McpAccessTokenService.ManagedExecution.class);
        assertEquals(fence, decoded.fence());
        var principal = service.authenticate(token);
        assertEquals(instance, principal.managedExecution().instanceRef());
        assertEquals(fence, principal.managedExecution().fence());
        // Removal of managed mode cannot resurrect a previously signed managed capability.
        when(ownership.isManagedBinding(TENANT_ID, 20L)).thenReturn(false);
        assertThrows(BizException.class, () -> service.authenticate(token));
    }

    @Test
    void preManagedLegacyTokenCannotResurrectAfterModeFlip() {
        DispatchDO dispatch = dispatch(DispatchStatus.RUNNING);
        dispatch.setExecutorId(20L);
        when(dispatchDao.findById(DISPATCH_ID)).thenReturn(dispatch);
        var ownership = mock(com.aliyun.autowonder.dispatch.ExecutionOwnershipService.class);
        service.setExecutionOwnership(ownership);
        String oldToken = service.issue(dispatch);
        dispatch.setExecutionEpoch(5L);
        dispatch.setOwnerWorkerGeneration(3L);
        assertThrows(BizException.class, () -> service.authenticate(oldToken));
        assertThrows(IllegalStateException.class, () -> service.issue(dispatch));
    }

    private DispatchDO dispatch(String status) {
        DispatchDO dispatch = new DispatchDO();
        dispatch.setId(DISPATCH_ID);
        dispatch.setTenantId(TENANT_ID);
        dispatch.setCreatorId(USER_ID);
        dispatch.setStatus(status);
        return dispatch;
    }
}
