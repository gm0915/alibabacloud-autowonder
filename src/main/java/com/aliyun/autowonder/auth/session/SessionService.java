package com.aliyun.autowonder.auth.session;

import com.aliyun.autowonder.redis.RedisManager;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class SessionService {
    private static final String ISSUED_PREFIX = "auth:refresh:issued:";
    private static final String REFRESH_PREFIX = "auth:refresh:";
    private static final String AUTH_METHOD_PREFIX = "auth:refresh:method:";
    private static final String RENEW_PREFIX = "auth:refresh:renew:";
    private static final String BLACKLIST_PREFIX = "jwt:blacklist:";

    /** 同一刷新会话最多每 2 小时顺延一次。 */
    public static final int RENEW_INTERVAL_SECONDS = 2 * 60 * 60;

    // 会话存在 + 2h 顺延标记 NX 成功才续期：登出/撤销后 refresh 键已删除，脚本直接放弃，
    // 不会复活会话；并发的前台续期只有第一个能设上标记，其余保持原到期时间。
    // 认证方式键与会话同寿命续期，否则滑动续期超过方式键原 TTL 后企业会话会退化成 PASSWORD。
    private static final String EXTEND_SCRIPT =
            "if redis.call('exists', KEYS[1]) == 0 then return 0 end "
            + "if not redis.call('set', KEYS[2], '1', 'NX', 'EX', ARGV[1]) then return 2 end "
            + "redis.call('expire', KEYS[1], ARGV[2]) "
            + "if redis.call('exists', KEYS[3]) == 1 then redis.call('expire', KEYS[3], ARGV[2]) end "
            + "if redis.call('exists', KEYS[4]) == 1 then redis.call('expire', KEYS[4], ARGV[2]) end "
            + "if redis.call('exists', KEYS[5]) == 1 then redis.call('expire', KEYS[5], ARGV[2]) end "
            + "if redis.call('exists', KEYS[6]) == 1 then redis.call('expire', KEYS[6], ARGV[3]) end "
            + "return 1";

    private final RedisManager redisManager;

    public SessionService(RedisManager redisManager) {
        this.redisManager = redisManager;
    }

    public enum RenewalOutcome {
        /** 会话已不存在（过期或撤销），调用方必须按未登录处理。 */
        SESSION_MISSING,
        /** 本次续期把会话到期时间顺延到 ttlSeconds 之后。 */
        EXTENDED,
        /** 距离上次顺延不足 2 小时，本次只换发访问令牌。 */
        THROTTLED
    }

    public void storeRefresh(String refreshToken, long userId, int ttlSeconds) {
        storeRefresh(refreshToken, userId, AuthMethod.PASSWORD, ttlSeconds);
    }

    /** 刷新会话同时绑定可信认证方式，刷新/切换空间时按它继续执行邮箱规则。 */
    public void storeRefresh(String refreshToken, long userId, AuthMethod authMethod, int ttlSeconds) {
        storeRefresh(refreshToken, userId, authMethod, ttlSeconds, new java.util.Date());
    }

    public void storeRefresh(String refreshToken, long userId, AuthMethod authMethod, int ttlSeconds,
                             java.util.Date originalAuthenticationAt) {
        redisManager.set(REFRESH_PREFIX + refreshToken, userId, ttlSeconds);
        redisManager.set(ISSUED_PREFIX + refreshToken, originalAuthenticationAt == null
                ? System.currentTimeMillis() : originalAuthenticationAt.getTime(), ttlSeconds);
        redisManager.set(AUTH_METHOD_PREFIX + refreshToken,
                (authMethod == null ? AuthMethod.PASSWORD : authMethod).name(), ttlSeconds);
    }

    public java.util.Date issuedAt(String refreshToken) {
        Number value = redisManager.get(ISSUED_PREFIX + refreshToken);
        return value == null ? null : new java.util.Date(value.longValue());
    }

    public void linkFederatedSession(String sessionId, long userId, String refreshToken, int ttlSeconds) {
        redisManager.set("auth:federated:binding:" + sessionId,
                userId + "|" + refreshToken + "|" + ttlSeconds, ttlSeconds);
        redisManager.set("auth:refresh:sid:" + refreshToken, sessionId, ttlSeconds);
    }

    public String federatedSessionId(String refreshToken) {
        return redisManager.get("auth:refresh:sid:" + refreshToken);
    }

    public boolean isFederatedSessionRevoked(String sessionId) {
        return sessionId != null && redisManager.exists("auth:federated:revoked:" + sessionId);
    }

    /** Only removes the refresh session linked to this trusted federation session. */
    public void revokeFederatedSession(String sessionId, long userId) {
        String binding = redisManager.get("auth:federated:binding:" + sessionId);
        if (binding == null) {
            return;
        }
        String[] fields = binding.split(java.util.regex.Pattern.quote("|"), -1);
        if (fields.length != 3 || !Long.toString(userId).equals(fields[0])) {
            return;
        }
        int ttl = Integer.parseInt(fields[2]);
        redisManager.set("auth:federated:revoked:" + sessionId, "1", ttl);
        revokeRefresh(fields[1]);
    }

    public Long getUserIdByRefresh(String refreshToken) {
        return redisManager.get(REFRESH_PREFIX + refreshToken);
    }

    /** 缺失（存量会话）按密码登录处理，不授予企业邮箱豁免。 */
    public AuthMethod getAuthMethodByRefresh(String refreshToken) {
        String method = redisManager.get(AUTH_METHOD_PREFIX + refreshToken);
        return AuthMethod.parse(method);
    }

    /**
     * 前台实际使用触发的续期：仅当刷新会话仍存在、且距上次顺延已满 2 小时时，
     * 才把会话到期时间顺延到当前时间加 {@code ttlSeconds}。
     */
    private long federationBindingTtl(String sessionId, int fallback) {
        if (sessionId == null) {
            return fallback;
        }
        String value = redisManager.get("auth:federated:binding:" + sessionId);
        if (value == null) {
            return fallback;
        }
        String[] fields = value.split(java.util.regex.Pattern.quote("|"), -1);
        return fields.length == 3 ? Long.parseLong(fields[2]) : fallback;
    }

    public RenewalOutcome extendRefreshSession(String refreshToken, int ttlSeconds) {
        String federationId = federatedSessionId(refreshToken);
        Object result = redisManager.eval(EXTEND_SCRIPT,
                List.of(REFRESH_PREFIX + refreshToken, RENEW_PREFIX + refreshToken,
                        AUTH_METHOD_PREFIX + refreshToken, ISSUED_PREFIX + refreshToken,
                        "auth:refresh:sid:" + refreshToken,
                        "auth:federated:binding:" + (federationId == null ? "" : federationId)),
                List.of(String.valueOf(RENEW_INTERVAL_SECONDS), String.valueOf(ttlSeconds),
                        String.valueOf(federationBindingTtl(federationId, ttlSeconds))));
        long code = result instanceof Number ? ((Number) result).longValue() : 0L;
        if (code == 1L) {
            return RenewalOutcome.EXTENDED;
        }
        if (code == 2L) {
            return RenewalOutcome.THROTTLED;
        }
        return RenewalOutcome.SESSION_MISSING;
    }

    public void revokeRefresh(String refreshToken) {
        // 先删会话再删标记：任何并发前台续期要么看到会话已消失而放弃，要么先续期再被删除，
        // 两种情况都不会让已登出的会话复活。
        redisManager.del(REFRESH_PREFIX + refreshToken);
        redisManager.del(ISSUED_PREFIX + refreshToken);
        redisManager.del(AUTH_METHOD_PREFIX + refreshToken);
        redisManager.del(RENEW_PREFIX + refreshToken);
    }

    public void blacklistJti(String jti, int ttlSeconds) {
        redisManager.set(BLACKLIST_PREFIX + jti, "1", ttlSeconds);
    }

    public boolean isBlacklisted(String jti) {
        return redisManager.exists(BLACKLIST_PREFIX + jti);
    }
}
