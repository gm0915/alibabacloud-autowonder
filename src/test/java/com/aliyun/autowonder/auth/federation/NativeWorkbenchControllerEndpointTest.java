package com.aliyun.autowonder.auth.federation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.common.result.Result;
import com.aliyun.autowonder.redis.RedisManager;

import org.junit.jupiter.api.Test;

import java.util.Map;

import javax.servlet.http.HttpServletRequest;

class NativeWorkbenchControllerEndpointTest {
    private final FederationLoginService login = mock(FederationLoginService.class);
    private final RedisManager redis = mock(RedisManager.class);
    private final NativeWorkbenchController controller = new NativeWorkbenchController(login, redis);
    private final HttpServletRequest servlet = mock(HttpServletRequest.class);

    @Test
    void startAllowsUpToSixtyRequestsAndDelegates() {
        when(servlet.getRemoteAddr()).thenReturn("10.1.1.1");
        when(redis.exIncrBy("aw:sso:native:10.1.1.1", 1, 300)).thenReturn(60L);
        Map<String, String> expected = Map.of("state", "s1", "clientId", "c1");
        when(login.beginNativeLogin(7L, "/next")).thenReturn(expected);

        Result<Map<String, String>> result =
                controller.start(7L, new NativeWorkbenchController.Start("/next"), servlet);

        assertEquals(expected, result.getData());
        verify(redis).exIncrBy("aw:sso:native:10.1.1.1", 1, 300);
        verify(login).beginNativeLogin(7L, "/next");
    }

    @Test
    void startRejectsWhenRateLimitExceeded() {
        when(servlet.getRemoteAddr()).thenReturn("10.1.1.2");
        when(redis.exIncrBy("aw:sso:native:10.1.1.2", 1, 300)).thenReturn(61L);

        BizException error =
                assertThrows(
                        BizException.class,
                        () ->
                                controller.start(
                                        7L,
                                        new NativeWorkbenchController.Start(null),
                                        servlet));

        assertEquals(ErrorCode.RATE_LIMITED.getCode(), error.getCode());
        verifyNoInteractions(login);
    }

    @Test
    void callbackDelegatesStateAndCodeAndReturnsRedirect() {
        when(login.handleCallback(7L, Map.of("state", "st", "code", "cd")))
                .thenReturn("https://aw.test/complete");

        Result<Map<String, String>> result =
                controller.callback(7L, new NativeWorkbenchController.Callback("st", "cd"));

        assertEquals(Map.of("redirectUrl", "https://aw.test/complete"), result.getData());
        verify(login).handleCallback(7L, Map.of("state", "st", "code", "cd"));
    }

    @Test
    void callbackRejectsMissingStateOrCodeBeforeLogin() {
        assertThrows(
                NullPointerException.class,
                () ->
                        controller.callback(
                                7L, new NativeWorkbenchController.Callback(null, "cd")));
        assertThrows(
                NullPointerException.class,
                () ->
                        controller.callback(
                                7L, new NativeWorkbenchController.Callback("st", null)));
        verifyNoInteractions(login, redis);
    }
}
