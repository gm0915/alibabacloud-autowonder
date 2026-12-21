package com.aliyun.autowonder.email;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.auth.directory.DirectoryLifecycleService;
import com.aliyun.autowonder.auth.jwt.JwtService;
import com.aliyun.autowonder.auth.jwt.TokenPayload;
import com.aliyun.autowonder.auth.session.SessionService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.email.dto.SendEmailCodeRequest;
import com.aliyun.autowonder.user.UserDO;
import com.aliyun.autowonder.user.UserDao;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Date;

class EmailVerificationControllerBranchTest {
    private static final long USER_ID = 31L;
    private static final String JWT = "header.payload.signature";

    private EmailVerificationPolicyService policyService;
    private EmailVerificationService verificationService;
    private EmailVerificationTokenService tokenService;
    private JwtService jwtService;
    private SessionService sessionService;
    private UserDao userDao;
    private DirectoryLifecycleService lifecycle;
    private EmailVerificationController controller;

    @BeforeEach
    void setUp() {
        policyService = mock(EmailVerificationPolicyService.class);
        verificationService = mock(EmailVerificationService.class);
        tokenService = mock(EmailVerificationTokenService.class);
        jwtService = mock(JwtService.class);
        sessionService = mock(SessionService.class);
        userDao = mock(UserDao.class);
        lifecycle = mock(DirectoryLifecycleService.class);
        controller =
                new EmailVerificationController(
                        policyService,
                        verificationService,
                        tokenService,
                        jwtService,
                        sessionService,
                        userDao);
        ReflectionTestUtils.setField(controller, "directoryLifecycleService", lifecycle);
    }

    @Test
    void nullRequestsFailPurposeParsing() {
        MockHttpServletRequest http = new MockHttpServletRequest("POST", "/codes");
        assertEquals(
                "10001",
                assertThrows(BizException.class, () -> controller.sendCode(null, http)).getCode());
        assertEquals(
                "10001",
                assertThrows(BizException.class, () -> controller.verify(null, http)).getCode());
    }

    @Test
    void malformedOrEmptyBearerHeadersAreTreatedAsAnonymous() {
        assertEquals(
                "10401",
                assertThrows(
                                BizException.class,
                                () ->
                                        controller.sendCode(
                                                codeRequest("PROFILE_EMAIL", "a@b.com"),
                                                requestWithHeader("Basic abc")))
                        .getCode());
        assertEquals(
                "10401",
                assertThrows(
                                BizException.class,
                                () ->
                                        controller.sendCode(
                                                codeRequest("PROFILE_EMAIL", "a@b.com"),
                                                requestWithHeader("Bearer   ")))
                        .getCode());
        assertEquals(
                "10401",
                assertThrows(
                                BizException.class,
                                () ->
                                        controller.sendCode(
                                                codeRequest("PROFILE_EMAIL", "a@b.com"),
                                                requestWithHeader("Bearer")))
                        .getCode());

        controller.signOut(requestWithHeader("Bearer   "));
        controller.signOut(requestWithHeader("Basic abc"));
        verify(tokenService, never()).revokeRestricted(anyString());
    }

    @Test
    void tokenWithoutJtiSkipsBlacklistCheck() {
        when(jwtService.parse(JWT)).thenReturn(new TokenPayload(USER_ID, null, null));
        when(sessionService.isFederatedSessionRevoked(null)).thenReturn(false);
        when(userDao.findById(USER_ID)).thenReturn(user());
        when(verificationService.sendCode(
                        eq(EmailVerificationPurpose.PROFILE_EMAIL),
                        eq("new@example.com"),
                        eq(USER_ID),
                        any()))
                .thenReturn(new EmailCodeService.Challenge("c", new Date(), new Date()));

        assertEquals(
                "c",
                controller
                        .sendCode(
                                codeRequest("PROFILE_EMAIL", "new@example.com"),
                                request(JWT))
                        .getData()
                        .getChallengeId());
        verify(sessionService, never()).isBlacklisted(anyString());
    }

    @Test
    void revokedFederatedSessionIsUnauthorized() {
        TokenPayload payload = new TokenPayload(USER_ID, null, "jti");
        payload.setSessionId("sid-1");
        when(jwtService.parse(JWT)).thenReturn(payload);
        when(sessionService.isBlacklisted("jti")).thenReturn(false);
        when(sessionService.isFederatedSessionRevoked("sid-1")).thenReturn(true);

        assertEquals(
                "10401",
                assertThrows(
                                BizException.class,
                                () ->
                                        controller.sendCode(
                                                codeRequest("PROFILE_EMAIL", "a@b.com"),
                                                request(JWT)))
                        .getCode());
    }

    @Test
    void suspendedOrRevokedDirectoryUserIsUnauthorized() {
        when(jwtService.parse(JWT)).thenReturn(new TokenPayload(USER_ID, null, "jti"));
        when(sessionService.isBlacklisted("jti")).thenReturn(false);
        when(sessionService.isFederatedSessionRevoked(null)).thenReturn(false);

        when(lifecycle.isSuspended(USER_ID)).thenReturn(true);
        assertEquals(
                "10401",
                assertThrows(
                                BizException.class,
                                () ->
                                        controller.sendCode(
                                                codeRequest("PROFILE_EMAIL", "a@b.com"),
                                                request(JWT)))
                        .getCode());

        when(lifecycle.isSuspended(USER_ID)).thenReturn(false);
        when(lifecycle.revoked(eq(USER_ID), any())).thenReturn(true);
        assertEquals(
                "10401",
                assertThrows(
                                BizException.class,
                                () ->
                                        controller.sendCode(
                                                codeRequest("PROFILE_EMAIL", "a@b.com"),
                                                request(JWT)))
                        .getCode());

        when(lifecycle.revoked(eq(USER_ID), any())).thenReturn(false);
        when(userDao.findById(USER_ID)).thenReturn(user());
        when(verificationService.sendCode(
                        eq(EmailVerificationPurpose.PROFILE_EMAIL),
                        eq("a@b.com"),
                        eq(USER_ID),
                        any()))
                .thenReturn(new EmailCodeService.Challenge("c2", new Date(), new Date()));
        assertEquals(
                "c2",
                controller
                        .sendCode(codeRequest("PROFILE_EMAIL", "a@b.com"), request(JWT))
                        .getData()
                        .getChallengeId());
    }

    @Test
    void restrictedPurposeWithNormalSessionRequiresRestrictedCredential() {
        when(jwtService.parse(JWT)).thenReturn(new TokenPayload(USER_ID, null, "jti"));
        when(sessionService.isBlacklisted("jti")).thenReturn(false);
        when(sessionService.isFederatedSessionRevoked(null)).thenReturn(false);
        when(userDao.findById(USER_ID)).thenReturn(user());

        assertEquals(
                "51015",
                assertThrows(
                                BizException.class,
                                () ->
                                        controller.sendCode(
                                                codeRequest("RESTRICTED", "a@b.com"),
                                                request(JWT)))
                        .getCode());
        verifyNoInteractions(verificationService);
    }

    @Test
    void restrictedCredentialCannotRegister() {
        when(tokenService.resolveRestricted("awev_reg")).thenReturn(USER_ID);
        assertEquals(
                "51015",
                assertThrows(
                                BizException.class,
                                () ->
                                        controller.sendCode(
                                                codeRequest("REGISTER", "a@b.com"),
                                                request("awev_reg")))
                        .getCode());
    }

    private MockHttpServletRequest request(String bearerToken) {
        return requestWithHeader(bearerToken == null ? null : "Bearer " + bearerToken);
    }

    private static MockHttpServletRequest requestWithHeader(String header) {
        MockHttpServletRequest request =
                new MockHttpServletRequest("POST", "/api/auth/email-verification/codes");
        if (header != null) {
            request.addHeader("Authorization", header);
        }
        return request;
    }

    private static SendEmailCodeRequest codeRequest(String purpose, String email) {
        SendEmailCodeRequest request = new SendEmailCodeRequest();
        request.setPurpose(purpose);
        request.setEmail(email);
        return request;
    }

    private static UserDO user() {
        UserDO user = new UserDO();
        user.setId(USER_ID);
        user.setEmail("user@example.com");
        return user;
    }
}
