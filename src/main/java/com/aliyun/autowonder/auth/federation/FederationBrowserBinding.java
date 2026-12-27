package com.aliyun.autowonder.auth.federation;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;

import org.springframework.http.ResponseCookie;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * Browser-bound login transactions, including cross-site SAML POST (SameSite=None in HTTPS
 * deployments).
 */
final class FederationBrowserBinding {
    private static final String COOKIE = "aw_sso_browser";

    private FederationBrowserBinding() {}

    static String capture() {
        return capture(false);
    }

    static String capture(boolean externalSecure) {
        if (!(RequestContextHolder.getRequestAttributes()
                instanceof ServletRequestAttributes context)) return null;
        String token = cookie(context);
        if (token == null) {
            byte[] bytes = new byte[32];
            new SecureRandom().nextBytes(bytes);
            token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
            if (context.getResponse() == null)
                throw new BizException(ErrorCode.FEDERATION_STATE_INVALID);
            boolean secure = externalSecure || context.getRequest().isSecure();
            context.getResponse()
                    .addHeader(
                            "Set-Cookie",
                            ResponseCookie.from(COOKIE, token)
                                    .path("/")
                                    .httpOnly(true)
                                    .secure(secure)
                                    .sameSite(secure ? "None" : "Lax")
                                    .maxAge(3600)
                                    .build()
                                    .toString());
        }
        return hash(token);
    }

    static void require(String expected) {
        if (!(RequestContextHolder.getRequestAttributes()
                instanceof ServletRequestAttributes context)) return;
        String token = cookie(context);
        if (expected == null
                || token == null
                || !MessageDigest.isEqual(
                        expected.getBytes(StandardCharsets.US_ASCII),
                        hash(token).getBytes(StandardCharsets.US_ASCII))) {
            throw new BizException(ErrorCode.FEDERATION_STATE_INVALID);
        }
    }

    private static String cookie(ServletRequestAttributes context) {
        var cookies = context.getRequest().getCookies();
        if (cookies != null) {
            for (var cookie : cookies) {
                if (COOKIE.equals(cookie.getName())
                        && cookie.getValue().matches("[A-Za-z0-9_-]{43}")) return cookie.getValue();
            }
        }
        return null;
    }

    private static String hash(String value) {
        try {
            return Base64.getUrlEncoder()
                    .withoutPadding()
                    .encodeToString(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
