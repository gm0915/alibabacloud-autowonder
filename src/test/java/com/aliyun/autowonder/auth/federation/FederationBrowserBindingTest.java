package com.aliyun.autowonder.auth.federation;

import static org.junit.jupiter.api.Assertions.*;

import com.aliyun.autowonder.common.error.BizException;

import org.junit.jupiter.api.*;
import org.springframework.mock.web.*;
import org.springframework.web.context.request.*;

import javax.servlet.http.Cookie;

class FederationBrowserBindingTest {
    @AfterEach
    void clear() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void callbackAndTicketRequireTheSameHttpOnlyBrowserCookie() {
        MockHttpServletRequest start = new MockHttpServletRequest();
        start.setSecure(true);
        MockHttpServletResponse response = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(start, response));
        String binding = FederationBrowserBinding.capture();
        String setCookie = response.getHeader("Set-Cookie");
        assertTrue(setCookie.contains("HttpOnly"));
        assertTrue(setCookie.contains("Secure"));
        assertTrue(setCookie.contains("SameSite=None"));
        String token = setCookie.split(";", 2)[0].split("=", 2)[1];
        MockHttpServletRequest callback = new MockHttpServletRequest();
        callback.setCookies(new Cookie("aw_sso_browser", token));
        RequestContextHolder.setRequestAttributes(
                new ServletRequestAttributes(callback, new MockHttpServletResponse()));
        assertDoesNotThrow(() -> FederationBrowserBinding.require(binding));
        callback.setCookies(new Cookie("aw_sso_browser", "a".repeat(43)));
        assertThrows(BizException.class, () -> FederationBrowserBinding.require(binding));
        callback.setCookies();
        assertThrows(BizException.class, () -> FederationBrowserBinding.require(binding));
    }
}
