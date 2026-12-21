package com.aliyun.autowonder.auth.federation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.common.result.Result;
import com.aliyun.autowonder.redis.RedisManager;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import javax.servlet.http.HttpServletRequest;

class DirectoryCredentialControllerEndpointTest {
    private final FederationLoginService login = mock(FederationLoginService.class);
    private final DirectoryCredentialAuthenticator authenticator =
            mock(DirectoryCredentialAuthenticator.class);
    private final RedisManager redis = mock(RedisManager.class);
    private final DirectoryCredentialController controller =
            new DirectoryCredentialController(login, authenticator, redis);
    private final HttpServletRequest servlet = mock(HttpServletRequest.class);

    @BeforeEach
    void setUp() {
        when(servlet.getHeader("Origin")).thenReturn(null);
        when(servlet.getServerName()).thenReturn("aw.test");
        when(servlet.getRemoteAddr()).thenReturn("10.0.0.1");
    }

    @Test
    void credentialsAllowsBoundaryRateAndDelegatesToLogin() {
        when(redis.exIncrBy(startsWith("aw:sso:directory:ip:"), eq(1L), eq(300L)))
                .thenReturn(30L);
        when(redis.exIncrBy(startsWith("aw:sso:directory:account:"), eq(1L), eq(300L)))
                .thenReturn(10L);
        when(login.authenticateDirectory(
                        eq(7L), eq("alice"), eq("secret"), eq("/next"), same(authenticator)))
                .thenReturn("https://aw.test/complete");

        Result<Map<String, String>> result =
                controller.credentials(
                        7L,
                        new DirectoryCredentialController.Credentials(
                                "alice", "secret", "/next"),
                        servlet);

        assertEquals(
                Map.of("redirectUrl", "https://aw.test/complete"), result.getData());
        verify(redis).exIncrBy(startsWith("aw:sso:directory:ip:"), eq(1L), eq(300L));
        verify(redis).exIncrBy(startsWith("aw:sso:directory:account:"), eq(1L), eq(300L));
        verify(login)
                .authenticateDirectory(
                        7L, "alice", "secret", "/next", authenticator);
    }

    @Test
    void credentialsHandlesNullUsernameAndNext() {
        when(redis.exIncrBy(anyString(), anyLong(), anyLong())).thenReturn(1L);
        when(login.authenticateDirectory(eq(7L), isNull(), eq("secret"), isNull(), same(authenticator)))
                .thenReturn("https://aw.test/complete");

        Result<Map<String, String>> result =
                controller.credentials(
                        7L,
                        new DirectoryCredentialController.Credentials(null, "secret", null),
                        servlet);

        assertEquals(
                Map.of("redirectUrl", "https://aw.test/complete"), result.getData());
        verify(login).authenticateDirectory(7L, null, "secret", null, authenticator);
    }

    @Test
    void credentialsAcceptsSameHostOriginWithDifferentCase() {
        when(servlet.getHeader("Origin")).thenReturn("https://AW.TEST");
        when(redis.exIncrBy(anyString(), anyLong(), anyLong())).thenReturn(1L);
        when(login.authenticateDirectory(eq(7L), eq("alice"), eq("secret"), eq("/next"), same(authenticator)))
                .thenReturn("https://aw.test/complete");

        Result<Map<String, String>> result =
                controller.credentials(
                        7L,
                        new DirectoryCredentialController.Credentials(
                                "alice", "secret", "/next"),
                        servlet);

        assertEquals(
                Map.of("redirectUrl", "https://aw.test/complete"), result.getData());
    }

    @Test
    void credentialsRejectsCrossHostOriginBeforeRateLimit() {
        when(servlet.getHeader("Origin")).thenReturn("https://evil.test");

        BizException error =
                assertThrows(
                        BizException.class,
                        () ->
                                controller.credentials(
                                        7L,
                                        new DirectoryCredentialController.Credentials(
                                                "alice", "secret", "/next"),
                                        servlet));

        assertEquals(ErrorCode.FEDERATION_STATE_INVALID.getCode(), error.getCode());
        verifyNoInteractions(redis, login);
    }

    @Test
    void credentialsRejectsMalformedOrHostlessOrigin() {
        when(servlet.getHeader("Origin")).thenReturn("http://[::1");
        BizException malformed =
                assertThrows(
                        BizException.class,
                        () ->
                                controller.credentials(
                                        7L,
                                        new DirectoryCredentialController.Credentials(
                                                "alice", "secret", "/next"),
                                        servlet));
        assertEquals(ErrorCode.FEDERATION_STATE_INVALID.getCode(), malformed.getCode());

        when(servlet.getHeader("Origin")).thenReturn("mailto:user@example.com");
        BizException hostless =
                assertThrows(
                        BizException.class,
                        () ->
                                controller.credentials(
                                        7L,
                                        new DirectoryCredentialController.Credentials(
                                                "alice", "secret", "/next"),
                                        servlet));
        assertEquals(ErrorCode.FEDERATION_STATE_INVALID.getCode(), hostless.getCode());
        verifyNoInteractions(redis, login);
    }

    @Test
    void credentialsRejectsIpRateLimitWithoutCheckingAccount() {
        when(redis.exIncrBy(startsWith("aw:sso:directory:ip:"), eq(1L), eq(300L)))
                .thenReturn(31L);

        BizException error =
                assertThrows(
                        BizException.class,
                        () ->
                                controller.credentials(
                                        7L,
                                        new DirectoryCredentialController.Credentials(
                                                "alice", "secret", "/next"),
                                        servlet));

        assertEquals(ErrorCode.RATE_LIMITED.getCode(), error.getCode());
        verify(redis, never())
                .exIncrBy(startsWith("aw:sso:directory:account:"), anyLong(), anyLong());
        verifyNoInteractions(login);
    }

    @Test
    void credentialsRejectsAccountRateLimit() {
        when(redis.exIncrBy(startsWith("aw:sso:directory:ip:"), eq(1L), eq(300L)))
                .thenReturn(1L);
        when(redis.exIncrBy(startsWith("aw:sso:directory:account:"), eq(1L), eq(300L)))
                .thenReturn(11L);

        BizException error =
                assertThrows(
                        BizException.class,
                        () ->
                                controller.credentials(
                                        7L,
                                        new DirectoryCredentialController.Credentials(
                                                "alice", "secret", "/next"),
                                        servlet));

        assertEquals(ErrorCode.RATE_LIMITED.getCode(), error.getCode());
        verifyNoInteractions(login);
    }
}
