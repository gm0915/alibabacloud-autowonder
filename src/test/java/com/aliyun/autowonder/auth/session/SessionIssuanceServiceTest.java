package com.aliyun.autowonder.auth.session;

import com.aliyun.autowonder.auth.jwt.JwtProperties;
import com.aliyun.autowonder.auth.jwt.JwtService;
import com.aliyun.autowonder.auth.jwt.TokenPayload;
import com.aliyun.autowonder.user.UserDO;
import com.aliyun.autowonder.user.dto.LoginResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SessionIssuanceServiceTest {

    private JwtService jwtService;
    private SessionService sessionService;
    private JwtProperties jwtProperties;
    private SessionIssuanceService service;

    @BeforeEach
    void setUp() {
        jwtService = mock(JwtService.class);
        sessionService = mock(SessionService.class);
        jwtProperties = mock(JwtProperties.class);
        when(jwtProperties.getRefreshTtlSeconds()).thenReturn(31536000L);
        when(jwtService.signAccess(any())).thenReturn("access-1");
        service = new SessionIssuanceService(jwtService, sessionService, jwtProperties);
    }

    @Test
    void issueSignsAccessTokenWithFreshJtiAndNoWorkspaceBinding() {
        UserDO user = user();

        LoginResponse response = service.issue(user);

        assertEquals(10000L, response.getUserId());
        assertEquals("access-1", response.getAccessToken());
        assertNotNull(response.getRefreshToken());
        assertEquals("alice", response.getUser().getUsername());
        assertEquals("Alice", response.getUser().getNickname());
        assertEquals("alice@corp.example.com", response.getUser().getEmail());
        assertTrue(response.getUser().getIsAdmin());

        ArgumentCaptor<TokenPayload> payload = ArgumentCaptor.forClass(TokenPayload.class);
        verify(jwtService).signAccess(payload.capture());
        assertEquals(10000L, payload.getValue().getUserId());
        assertNull(payload.getValue().getCurrentWorkspaceId());
        assertNotNull(payload.getValue().getJti());

        verify(sessionService).storeRefresh(eq(response.getRefreshToken()), eq(10000L),
                eq(AuthMethod.PASSWORD), eq(31536000), any(java.util.Date.class));
        assertEquals(AuthMethod.PASSWORD, payload.getValue().getAuthMethod());
    }

    @Test
    void everyIssueUsesDistinctJtiAndRefreshToken() {
        LoginResponse first = service.issue(user());
        LoginResponse second = service.issue(user());

        assertNotEquals(first.getRefreshToken(), second.getRefreshToken());
        ArgumentCaptor<TokenPayload> payload = ArgumentCaptor.forClass(TokenPayload.class);
        verify(jwtService, org.mockito.Mockito.times(2)).signAccess(payload.capture());
        assertNotEquals(payload.getAllValues().get(0).getJti(), payload.getAllValues().get(1).getJti());
        verify(sessionService, org.mockito.Mockito.times(2)).storeRefresh(anyString(), anyLong(),
                org.mockito.ArgumentMatchers.eq(AuthMethod.PASSWORD), anyInt(), any(java.util.Date.class));
    }

    @Test
    void nullMethodDefaultsToPasswordAndStillIssuesASession() {
        LoginResponse response = service.issue(user(), null);

        ArgumentCaptor<TokenPayload> payload = ArgumentCaptor.forClass(TokenPayload.class);
        verify(jwtService).signAccess(payload.capture());
        assertEquals(AuthMethod.PASSWORD, payload.getValue().getAuthMethod());
        verify(sessionService).storeRefresh(eq(response.getRefreshToken()), eq(10000L),
                eq(AuthMethod.PASSWORD), eq(31536000), any(java.util.Date.class));
    }

    @Test
    void enterpriseSessionSkipsTheEmailRestrictionGateAndCarriesSsoMethod() throws Exception {
        com.aliyun.autowonder.email.EmailVerificationPolicyService policy =
                mock(com.aliyun.autowonder.email.EmailVerificationPolicyService.class);
        com.aliyun.autowonder.email.EmailVerificationTokenService tokenService =
                mock(com.aliyun.autowonder.email.EmailVerificationTokenService.class);
        java.lang.reflect.Field policyField = SessionIssuanceService.class
                .getDeclaredField("emailVerificationPolicyService");
        policyField.setAccessible(true);
        policyField.set(service, policy);
        java.lang.reflect.Field tokenField = SessionIssuanceService.class
                .getDeclaredField("emailVerificationTokenService");
        tokenField.setAccessible(true);
        tokenField.set(service, tokenService);
        UserDO user = user();
        when(policy.requiresVerification(user)).thenReturn(true);

        LoginResponse response = service.issue(user, AuthMethod.SSO);

        assertNull(response.getSessionPurpose());
        assertNotNull(response.getAccessToken());
        ArgumentCaptor<TokenPayload> payload = ArgumentCaptor.forClass(TokenPayload.class);
        verify(jwtService).signAccess(payload.capture());
        assertEquals(AuthMethod.SSO, payload.getValue().getAuthMethod());
        verify(sessionService).storeRefresh(eq(response.getRefreshToken()), eq(10000L),
                eq(AuthMethod.SSO), eq(31536000), any(java.util.Date.class));
        org.mockito.Mockito.verifyNoInteractions(tokenService);
    }

    @Test
    void passwordSessionStillGetsTheRestrictedCredentialWhenVerificationIsRequired() throws Exception {
        com.aliyun.autowonder.email.EmailVerificationPolicyService policy =
                mock(com.aliyun.autowonder.email.EmailVerificationPolicyService.class);
        com.aliyun.autowonder.email.EmailVerificationTokenService tokenService =
                mock(com.aliyun.autowonder.email.EmailVerificationTokenService.class);
        java.lang.reflect.Field policyField = SessionIssuanceService.class
                .getDeclaredField("emailVerificationPolicyService");
        policyField.setAccessible(true);
        policyField.set(service, policy);
        java.lang.reflect.Field tokenField = SessionIssuanceService.class
                .getDeclaredField("emailVerificationTokenService");
        tokenField.setAccessible(true);
        tokenField.set(service, tokenService);
        UserDO user = user();
        when(policy.requiresVerification(user)).thenReturn(true);
        when(tokenService.issueRestricted(eq(10000L), any(java.util.Date.class))).thenReturn("awev_restricted");

        LoginResponse response = service.issue(user, AuthMethod.PASSWORD);

        assertEquals(SessionIssuanceService.PURPOSE_EMAIL_VERIFICATION, response.getSessionPurpose());
        assertEquals("awev_restricted", response.getRestrictedToken());
        org.mockito.Mockito.verifyNoInteractions(jwtService);
    }

    @Test
    void nonAdminUserIsReportedAsNonAdmin() {
        UserDO user = user();
        user.setIsAdmin(0);

        LoginResponse response = service.issue(user);

        assertFalse(response.getUser().getIsAdmin());
    }

    @Test
    void pendingReviewAccountNeverReceivesASession() {
        UserDO user = user();
        user.setStatus(2);

        var error = org.junit.jupiter.api.Assertions.assertThrows(
                com.aliyun.autowonder.common.error.BizException.class, () -> service.issue(user));

        assertEquals("37012", error.getCode());
        org.mockito.Mockito.verifyNoInteractions(jwtService, sessionService);
    }

    @Test
    void logicallyDeletedAccountNeverReceivesASession() {
        UserDO user = user();
        user.setIsDeleted(1);

        var error = org.junit.jupiter.api.Assertions.assertThrows(
                com.aliyun.autowonder.common.error.BizException.class, () -> service.issue(user));

        assertEquals("29007", error.getCode());
        org.mockito.Mockito.verifyNoInteractions(jwtService, sessionService);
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
