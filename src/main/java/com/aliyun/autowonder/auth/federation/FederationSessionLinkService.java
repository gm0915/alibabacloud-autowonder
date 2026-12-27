package com.aliyun.autowonder.auth.federation;

import com.aliyun.autowonder.auth.jwt.JwtProperties;
import com.aliyun.autowonder.auth.jwt.JwtService;
import com.aliyun.autowonder.auth.session.SessionService;
import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.redis.RedisManager;
import com.aliyun.autowonder.security.crypto.SecretCrypto;
import com.aliyun.autowonder.user.dto.LoginResponse;

import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Shared Redis projection from a verified upstream session to precise AW sessions across nodes. */
@Service
public class FederationSessionLinkService {
    private final RedisManager redis;
    private final SessionService sessions;
    private final JwtService jwt;
    private final JwtProperties properties;
    private final SecretCrypto keys;

    public FederationSessionLinkService(
            RedisManager redis,
            SessionService sessions,
            JwtService jwt,
            JwtProperties properties,
            SecretCrypto keys) {
        this.redis = redis;
        this.sessions = sessions;
        this.jwt = jwt;
        this.properties = properties;
        this.keys = keys;
    }

    Map<String, String> protect(Map<String, String> source) {
        Map<String, String> result = new LinkedHashMap<>(source);
        if (result.containsKey("idToken"))
            result.put("idToken", keys.encrypt(result.get("idToken")));
        return result;
    }

    void link(FederationTicket ticket, LoginResponse response) {
        var payload = jwt.parse(response.getAccessToken());
        String sid = payload.getSessionId();
        if (sid == null) return;
        Map<String, String> data = new LinkedHashMap<>();
        if (ticket.getSessionAttributes() != null) data.putAll(ticket.getSessionAttributes());
        data.put("providerId", ticket.getProviderId().toString());
        data.put("userId", response.getUserId().toString());
        data.put("issuer", ticket.getIssuer());
        int ttl =
                (int)
                        Math.min(
                                Integer.MAX_VALUE,
                                properties.getRefreshTtlSeconds()
                                        + properties.getAccessTtlSeconds());
        redis.set("federation:session:" + sid, JSON.toJSONString(data), ttl);
        index(
                ticket.getProviderId(),
                "sid",
                data.get("sessionIndex"),
                sid,
                response.getUserId(),
                ttl);
        index(
                ticket.getProviderId(),
                "sub",
                data.get("upstreamSubject"),
                sid,
                response.getUserId(),
                ttl);
        // Publish indices before the final check: either an overlapping logout sees the new index,
        // or this check sees its tombstone. A pre-session login ticket cannot outlive upstream
        // logout.
        String upstream = data.get("sessionIndex");
        String subject = data.get("upstreamSubject");
        Number closed =
                subject == null
                        ? null
                        : redis.get(indexKey(ticket.getProviderId(), "sub", subject) + ":closed");
        long issued = Long.parseLong(data.getOrDefault("authIssuedAt", "0"));
        boolean closedSid =
                upstream != null
                        && redis.exists(
                                indexKey(ticket.getProviderId(), "sid", upstream) + ":closed");
        if (closedSid || (closed != null && issued <= closed.longValue())) {
            sessions.revokeFederatedSession(sid, response.getUserId());
            throw FederationProtocolSettings.rejected(
                    "upstream session was logged out before this login completed");
        }
    }

    private void index(Long provider, String kind, String value, String sid, Long user, int ttl) {
        if (value == null || value.isBlank()) return;
        String key = indexKey(provider, kind, value);
        redis.hset(key, sid, user.toString());
        redis.setExpire(key, ttl);
    }

    public void renewSession(String sid) {
        if (sid == null || sessions.isFederatedSessionRevoked(sid)) return;
        String key = "federation:session:" + sid;
        String json = redis.get(key);
        if (json == null) return;
        var data = JSON.parseObject(json);
        int ttl =
                (int)
                        Math.min(
                                Integer.MAX_VALUE,
                                properties.getRefreshTtlSeconds()
                                        + properties.getAccessTtlSeconds());
        redis.setExpire(key, ttl);
        Long provider = Long.valueOf(data.getString("providerId"));
        for (String[] item : new String[][] {{"sid", "sessionIndex"}, {"sub", "upstreamSubject"}}) {
            String upstream = data.getString(item[1]);
            if (upstream != null) {
                String index = indexKey(provider, item[0], upstream);
                if (redis.exists(index)) redis.setExpire(index, ttl);
            }
        }
    }

    public Map<String, String> requireSession(String token) {
        var payload = jwt.parse(token);
        if (payload.getSessionId() == null) {
            return Map.of("userId", payload.getUserId().toString());
        }
        if (sessions.isFederatedSessionRevoked(payload.getSessionId()))
            throw FederationProtocolSettings.rejected("no active federation session");
        String json = redis.get("federation:session:" + payload.getSessionId());
        if (json == null) {
            return Map.of(
                    "userId",
                    payload.getUserId().toString(),
                    "localSessionId",
                    payload.getSessionId());
        }
        Map<String, String> result = new LinkedHashMap<>();
        JSON.parseObject(json).forEach((key, value) -> result.put(key, String.valueOf(value)));
        if (!payload.getUserId().toString().equals(result.get("userId")))
            throw FederationProtocolSettings.rejected("session linkage mismatch");
        result.put("localSessionId", payload.getSessionId());
        return result;
    }

    public String idTokenHint(Map<String, String> data) {
        String value = data.get("idToken");
        return value == null ? null : keys.decrypt(value);
    }

    public void revokeLocal(Map<String, String> data) {
        sessions.revokeFederatedSession(
                data.get("localSessionId"), Long.parseLong(data.get("userId")));
    }

    public void revoke(Long provider, String kind, String upstream) {
        revoke(provider, kind, upstream, System.currentTimeMillis());
    }

    public void revoke(Long provider, String kind, String upstream, long issuedAt) {
        if (upstream == null || upstream.isBlank()) return;
        String key = indexKey(provider, kind, upstream);
        int ttl =
                (int)
                        Math.min(
                                Integer.MAX_VALUE,
                                properties.getRefreshTtlSeconds()
                                        + properties.getAccessTtlSeconds());
        redis.set(key + ":closed", issuedAt, ttl);
        Map<String, String> linked = redis.hgetAll(key);
        if (linked != null) {
            for (var entry : linked.entrySet()) {
                if ("sub".equals(kind)) {
                    String json = redis.get("federation:session:" + entry.getKey());
                    if (json != null) {
                        String authTime = JSON.parseObject(json).getString("authIssuedAt");
                        if (authTime != null && Long.parseLong(authTime) > issuedAt) continue;
                    }
                }
                sessions.revokeFederatedSession(entry.getKey(), Long.parseLong(entry.getValue()));
                redis.hdel(key, entry.getKey());
            }
        }
    }

    private static String indexKey(Long provider, String kind, String upstream) {
        try {
            return "federation:index:"
                    + provider
                    + ":"
                    + kind
                    + ":"
                    + HexFormat.of()
                            .formatHex(
                                    MessageDigest.getInstance("SHA-256")
                                            .digest(upstream.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
