package com.aliyun.autowonder.auth.federation;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.common.result.Result;
import com.aliyun.autowonder.redis.RedisManager;

import org.springframework.web.bind.annotation.*;

import java.util.Map;

import javax.servlet.http.HttpServletRequest;

@RestController
@RequestMapping("/api/auth/sso")
public class NativeWorkbenchController {
    private final FederationLoginService login;
    private final RedisManager redis;

    public NativeWorkbenchController(FederationLoginService login, RedisManager redis) {
        this.login = login;
        this.redis = redis;
    }

    public record Start(String next) {}

    public record Callback(String state, String code) {}

    @PostMapping("/{providerId}/native/start")
    public Result<Map<String, String>> start(
            @PathVariable Long providerId, @RequestBody Start request, HttpServletRequest servlet) {
        if (redis.exIncrBy("aw:sso:native:" + servlet.getRemoteAddr(), 1, 300) > 60)
            throw new BizException(ErrorCode.RATE_LIMITED);
        return Result.ok(login.beginNativeLogin(providerId, request.next()));
    }

    @PostMapping("/{providerId}/native/callback")
    public Result<Map<String, String>> callback(
            @PathVariable Long providerId, @RequestBody Callback request) {
        return Result.ok(
                Map.of(
                        "redirectUrl",
                        login.handleCallback(
                                providerId,
                                Map.of("state", request.state(), "code", request.code()))));
    }
}
