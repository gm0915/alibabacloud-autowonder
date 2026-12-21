package com.aliyun.autowonder.auth.federation;

import static org.junit.jupiter.api.Assertions.*;

import com.aliyun.autowonder.common.error.BizException;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import javax.servlet.http.Cookie;

class FederationBrowserBindingBranchTest {
    @AfterEach
    void clear() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void captureWithoutRequestReturnsNull() {
        RequestContextHolder.resetRequestAttributes();
        assertNull(FederationBrowserBinding.capture());
        assertNull(FederationBrowserBinding.capture(true));
    }

    @Test
    void captureWithMissingResponseFailsClosed() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        assertThrows(BizException.class, () -> FederationBrowserBinding.capture());
    }

    @Test
    void captureReusesExistingValidCookieWithoutIssuingAnother() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setCookies(new Cookie("other", "x"), new Cookie("aw_sso_browser", "b".repeat(43)));
        MockHttpServletResponse response = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request, response));

        String binding = FederationBrowserBinding.capture();

        assertNotNull(binding);
        assertNull(response.getHeader("Set-Cookie"));
    }

    @Test
    void captureOnPlainHttpUsesLaxCookieAndNonceAttributesIgnored() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setSecure(false);
        request.setCookies(new Cookie("aw_sso_browser", "short"));
        MockHttpServletResponse response = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request, response));

        String binding = FederationBrowserBinding.capture(false);

        assertNotNull(binding);
        String setCookie = response.getHeader("Set-Cookie");
        assertNotNull(setCookie);
        assertTrue(setCookie.contains("SameSite=Lax"));
        assertFalse(setCookie.contains("Secure"));
        String token = setCookie.split(";", 2)[0].split("=", 2)[1];
        assertEquals(43, token.length());

        MockHttpServletRequest callback = new MockHttpServletRequest();
        callback.setCookies(new Cookie("aw_sso_browser", token));
        RequestContextHolder.setRequestAttributes(
                new ServletRequestAttributes(callback, new MockHttpServletResponse()));
        assertDoesNotThrow(() -> FederationBrowserBinding.require(binding));
    }

    @Test
    void requireSkipsWhenNoRequestContextExists() {
        RequestContextHolder.resetRequestAttributes();
        assertDoesNotThrow(() -> FederationBrowserBinding.require("expected"));
    }

    @Test
    void requireRejectsMissingExpectedValueAndInvalidCookieShapes() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setCookies(new Cookie("aw_sso_browser", "a".repeat(43)));
        RequestContextHolder.setRequestAttributes(
                new ServletRequestAttributes(request, new MockHttpServletResponse()));

        assertThrows(BizException.class, () -> FederationBrowserBinding.require(null));
        assertThrows(BizException.class, () -> FederationBrowserBinding.require("different"));
        assertThrows(
                BizException.class,
                () -> FederationBrowserBinding.require("a".repeat(43)));

        request.setCookies(new Cookie("aw_sso_browser", "bad!value"));
        assertThrows(
                BizException.class,
                () -> FederationBrowserBinding.require("a".repeat(43)));
    }
}
