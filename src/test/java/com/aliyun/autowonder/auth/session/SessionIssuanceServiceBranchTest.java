package com.aliyun.autowonder.auth.session;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.auth.directory.DirectoryLifecycleService;
import com.aliyun.autowonder.auth.jwt.JwtProperties;
import com.aliyun.autowonder.auth.jwt.JwtService;
import com.aliyun.autowonder.auth.jwt.TokenPayload;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.email.EmailVerificationPolicyService;
import com.aliyun.autowonder.email.EmailVerificationTokenService;
import com.aliyun.autowonder.user.UserDO;
import com.aliyun.autowonder.user.dto.LoginResponse;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Date;

class SessionIssuanceServiceBranchTest {
    private JwtService jwtService;
    private SessionService sessionService;
    private JwtProperties jwtProperties;
    private DirectoryLifecycleService lifecycle;
    private SessionIssuanceService service;

    @BeforeEach
    void setUp() {
        jwtService = mock(JwtService.class);
        sessionService = mock(SessionService.class);
        jwtProperties = mock(JwtProperties.class);
        lifecycle = mock(DirectoryLifecycleService.class);
        when(jwtProperties.getRefreshTtlSeconds()).thenReturn(100L);
        when(jwtProperties.getAccessTtlSeconds()).thenReturn(50L);
        when(jwtService.signAccess(any())).thenReturn("access-1");
        service = new SessionIssuanceService(jwtService, sessionService, jwtProperties);
        ReflectionTestUtils.setField(service, "directoryLifecycleService", lifecycle);
    }

    @Test
    void enterpriseSsoSessionLinksFederationAndSkipsEmailGate() {
        EmailVerificationPolicyService policy = mock(EmailVerificationPolicyService.class);
        when(policy.requiresVerification(any())).thenReturn(true);
        ReflectionTestUtils.setField(service, "emailVerificationPolicyService", policy);
        ReflectionTestUtils.setField(
                service, "emailVerificationTokenService", mock(EmailVerificationTokenService.class));
        when(lifecycle.isSuspended(10000L)).thenReturn(false);
        when(lifecycle.revoked(eq(10000L), any())).thenReturn(false);
        Date authDate = new Date(5000L);

        LoginResponse response = service.issue(user(), AuthMethod.SSO, authDate);

        assertEquals("access-1", response.getAccessToken());
        ArgumentCaptor<TokenPayload> payload = ArgumentCaptor.forClass(TokenPayload.class);
        verify(jwtService).signAccess(payload.capture());
        assertEquals(AuthMethod.SSO, payload.getValue().getAuthMethod());
        assertNotNull(payload.getValue().getSessionId());
        assertEquals(authDate, payload.getValue().getSessionIssuedAt());
        verify(sessionService)
                .storeRefresh(
                        anyString(), eq(10000L), eq(AuthMethod.SSO), eq(100), eq(authDate));
        verify(sessionService)
                .linkFederatedSession(anyString(), eq(10000L), anyString(), eq(150));
    }

    @Test
    void directorySessionIsEnterpriseAndSkipsEmailGate() {
        EmailVerificationPolicyService policy = mock(EmailVerificationPolicyService.class);
        when(policy.requiresVerification(any())).thenReturn(true);
        ReflectionTestUtils.setField(service, "emailVerificationPolicyService", policy);
        ReflectionTestUtils.setField(
                service, "emailVerificationTokenService", mock(EmailVerificationTokenService.class));
        when(lifecycle.isSuspended(10000L)).thenReturn(false);
        when(lifecycle.revoked(eq(10000L), any())).thenReturn(false);

        LoginResponse response = service.issue(user(), AuthMethod.DIRECTORY);

        assertNull(response.getSessionPurpose());
        verify(sessionService)
                .linkFederatedSession(anyString(), eq(10000L), anyString(), eq(150));
    }

    @Test
    void suspendedOrRevokedDirectoryAccountsNeverReceiveASession() {
        when(lifecycle.isSuspended(10000L)).thenReturn(true);
        BizException suspended =
                assertThrows(BizException.class, () -> service.issue(user(), AuthMethod.PASSWORD));
        assertEquals("29007", suspended.getCode());
        verifyNoInteractions(jwtService, sessionService);

        reset(lifecycle);
        when(lifecycle.isSuspended(10000L)).thenReturn(false);
        when(lifecycle.revoked(eq(10000L), any())).thenReturn(true);
        BizException revoked =
                assertThrows(BizException.class, () -> service.issue(user(), AuthMethod.SSO));
        assertEquals("29007", revoked.getCode());
        verifyNoInteractions(jwtService, sessionService);
    }

    @Test
    void emailGateFallsThroughWhenTokenServiceIsMissing() {
        EmailVerificationPolicyService policy = mock(EmailVerificationPolicyService.class);
        when(policy.requiresVerification(any())).thenReturn(true);
        ReflectionTestUtils.setField(service, "emailVerificationPolicyService", policy);
        when(lifecycle.isSuspended(10000L)).thenReturn(false);
        when(lifecycle.revoked(eq(10000L), any())).thenReturn(false);

        LoginResponse response = service.issue(user(), AuthMethod.PASSWORD);

        assertEquals("access-1", response.getAccessToken());
        verify(jwtService).signAccess(any());
        verify(sessionService).storeRefresh(anyString(), eq(10000L), eq(AuthMethod.PASSWORD), eq(100), any(Date.class));
    }

    @Test
    void emailGateFallsThroughWhenVerificationNotRequired() {
        EmailVerificationPolicyService policy = mock(EmailVerificationPolicyService.class);
        EmailVerificationTokenService tokenService = mock(EmailVerificationTokenService.class);
        when(policy.requiresVerification(any())).thenReturn(false);
        ReflectionTestUtils.setField(service, "emailVerificationPolicyService", policy);
        ReflectionTestUtils.setField(service, "emailVerificationTokenService", tokenService);
        when(lifecycle.isSuspended(10000L)).thenReturn(false);
        when(lifecycle.revoked(eq(10000L), any())).thenReturn(false);

        LoginResponse response = service.issue(user(), AuthMethod.PASSWORD);

        assertNull(response.getSessionPurpose());
        verify(jwtService).signAccess(any());
        verifyNoInteractions(tokenService);
    }

    private static UserDO user() {
        UserDO user = new UserDO();
        user.setId(10000L);
        user.setUsername("alice");
        user.setNickname("Alice");
        user.setEmail("alice@corp.example.com");
        user.setIsAdmin(1);
        return user;
    }
}
