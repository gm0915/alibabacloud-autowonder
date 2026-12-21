package com.aliyun.autowonder.auth.federation;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.common.result.Result;
import com.aliyun.autowonder.redis.RedisManager;

import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;

import javax.servlet.http.HttpServletRequest;

@RestController
@RequestMapping("/api/auth/sso")
public class DirectoryCredentialController {
    private final FederationLoginService login;
    private final DirectoryCredentialAuthenticator authenticator;
    private final RedisManager redis;

    public DirectoryCredentialController(
            FederationLoginService login,
            DirectoryCredentialAuthenticator authenticator,
            RedisManager redis) {
        this.login = login;
        this.authenticator = authenticator;
        this.redis = redis;
    }

    public record Credentials(String username, String password, String next) {}

    @PostMapping("/{providerId}/credentials")
    public Result<Map<String, String>> credentials(
            @PathVariable Long providerId,
            @RequestBody Credentials request,
            HttpServletRequest servlet) {
        // Network address comes from the servlet's trusted proxy configuration, never a
        // caller-supplied
        // header.
        String origin = servlet.getHeader("Origin");
        if (origin != null) {
            try {
                java.net.URI uri = java.net.URI.create(origin);
                if (!uri.getHost().equalsIgnoreCase(servlet.getServerName()))
                    throw new BizException(ErrorCode.FEDERATION_STATE_INVALID);
            } catch (IllegalArgumentException | NullPointerException e) {
                throw new BizException(ErrorCode.FEDERATION_STATE_INVALID);
            }
        }
        String account = providerId + ":" + (request.username() == null ? "" : request.username());
        if (redis.exIncrBy("aw:sso:directory:ip:" + digest(servlet.getRemoteAddr()), 1, 300) > 30
                || redis.exIncrBy("aw:sso:directory:account:" + digest(account), 1, 300) > 10)
            throw new BizException(ErrorCode.RATE_LIMITED);
        return Result.ok(
                Map.of(
                        "redirectUrl",
                        login.authenticateDirectory(
                                providerId,
                                request.username(),
                                request.password(),
                                request.next(),
                                authenticator)));
    }

    private static String digest(String value) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
