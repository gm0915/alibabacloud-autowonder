package com.aliyun.autowonder.auth.jwt;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.JwtBuilder;
import io.jsonwebtoken.security.Keys;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.Map;

@Service
public class JwtService {
    private final JwtProperties properties;
    private final SecretKey key;

    public JwtService(JwtProperties properties) {
        this.properties = properties;
        this.key = Keys.hmacShaKeyFor(properties.getSecret().getBytes(StandardCharsets.UTF_8));
    }

    public String signAccess(TokenPayload payload) {
        long now = System.currentTimeMillis();
        JwtBuilder builder = Jwts.builder()
                .setId(payload.getJti())
                .setSubject(String.valueOf(payload.getUserId()))
                .claim("uid", payload.getUserId())
                .setIssuedAt(new Date(now))
                .claim("iat_ms", now)
                .setExpiration(new Date(now + properties.getAccessTtlSeconds() * 1000L))
                .signWith(key);
        if (payload.getCurrentWorkspaceId() != null) {
            builder.claim("workspace", payload.getCurrentWorkspaceId());
        }
        builder.claim("session_iat_ms", payload.getSessionIssuedAt() == null
                ? now : payload.getSessionIssuedAt().getTime());
        if (payload.getSessionId() != null) {
            builder.claim("sid", payload.getSessionId());
        }
        // 可信认证方式随令牌传递：刷新与鉴权按该值执行邮箱规则，不从账号属性推断。
        builder.claim("am", payload.getAuthMethod().name());
        return builder.compact();
    }

    public TokenPayload parse(String token) {
        Claims claims = Jwts.parserBuilder()
                .setSigningKey(key)
                .build()
                .parseClaimsJws(token)
                .getBody();
        TokenPayload p = new TokenPayload();
        p.setJti(claims.getId());
        p.setSessionId(claims.get("sid", String.class));
        Number issuedAtMillis = claims.get("iat_ms", Number.class);
        p.setIssuedAt(issuedAtMillis == null ? claims.getIssuedAt() : new Date(issuedAtMillis.longValue()));
        Number sessionIssuedAt = claims.get("session_iat_ms", Number.class);
        if (sessionIssuedAt != null) {
            p.setSessionIssuedAt(new Date(sessionIssuedAt.longValue()));
        }
        Number uid = claims.get("uid", Number.class);
        p.setUserId(uid == null ? null : uid.longValue());
        Number workspace = claims.get("workspace", Number.class);
        p.setCurrentWorkspaceId(workspace == null ? null : workspace.longValue());
        p.setAuthMethod(com.aliyun.autowonder.auth.session.AuthMethod.parse(
                claims.get("am", String.class)));
        return p;
    }

    public String signScoped(long userId, long tenantId, String purpose, long subjectId, long ttlSeconds) {
        return signScoped(userId, tenantId, purpose, subjectId, ttlSeconds, null);
    }

    public String signScoped(long userId, long tenantId, String purpose, long subjectId, long ttlSeconds,
            com.aliyun.autowonder.mcp.McpAccessTokenService.ManagedExecution managed) {
        long now = System.currentTimeMillis();
        JwtBuilder builder = Jwts.builder()
                .setSubject(String.valueOf(userId))
                .claim("uid", userId)
                .claim("workspace", tenantId)
                .claim("purpose", purpose)
                .claim("subjectId", subjectId)
                .setIssuedAt(new Date(now))
                .setExpiration(new Date(now + ttlSeconds * 1000L))
                .signWith(key);
        if (managed != null) {
            // Encode canonical R1 decimals as strings, independently of JWT numeric actor claims.
            builder.claim("managedExecution", new com.fasterxml.jackson.databind.ObjectMapper().setSerializationInclusion(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL).convertValue(managed, Map.class));
        }
        return builder.compact();
    }

    public Map<String, Object> parseScoped(String token) {
        Claims claims = Jwts.parserBuilder().setSigningKey(key).build().parseClaimsJws(token).getBody();
        Map<String, Object> result = new java.util.HashMap<>(Map.of(
                "uid", claims.get("uid", Number.class).longValue(),
                "workspace", claims.get("workspace", Number.class).longValue(),
                "purpose", claims.get("purpose", String.class),
                "subjectId", claims.get("subjectId", Number.class).longValue()));
        if (claims.containsKey("managedExecution")) result.put("managedExecution", claims.get("managedExecution"));
        return result;
    }

    /**
     * 会话令牌额外绑定 agent 与 agentVersion：会话切到新的在线版本后，
     * 上一版本签出的令牌必须立刻失效，而不是继续用旧身份跑满 TTL。
     */
    public String signConversation(long userId, long tenantId, String purpose, long conversationId,
            long agentId, long agentVersionId, long ttlSeconds) {
        long now = System.currentTimeMillis();
        return Jwts.builder()
                .setSubject(String.valueOf(userId))
                .claim("uid", userId)
                .claim("workspace", tenantId)
                .claim("purpose", purpose)
                .claim("subjectId", conversationId)
                .claim("agentId", agentId)
                .claim("agentVersionId", agentVersionId)
                .setIssuedAt(new Date(now))
                .setExpiration(new Date(now + ttlSeconds * 1000L))
                .signWith(key)
                .compact();
    }

    public ConversationClaims parseConversation(String token) {
        Claims claims = Jwts.parserBuilder().setSigningKey(key).build().parseClaimsJws(token).getBody();
        String purpose = claims.get("purpose", String.class);
        if (purpose == null) {
            throw new IllegalArgumentException("claim purpose is missing");
        }
        return new ConversationClaims(
                requireClaim(claims, "uid"),
                requireClaim(claims, "workspace"),
                purpose,
                requireClaim(claims, "subjectId"),
                requireClaim(claims, "agentId"),
                requireClaim(claims, "agentVersionId"));
    }

    public String signConversationTurn(long userId, long workspaceId, String purpose,
            com.aliyun.autowonder.mcp.McpAccessTokenService.ExecutionScope scope,
            Long workitemId, long ttlSeconds) {
        long now = System.currentTimeMillis();
        JwtBuilder builder = Jwts.builder().setSubject(String.valueOf(userId))
                .claim("uid", userId).claim("workspace", workspaceId).claim("purpose", purpose)
                .claim("subjectId", scope.conversationId()).claim("turnId", scope.turnId())
                .claim("dispatchAttempt", scope.dispatchAttempt()).claim("executorId", scope.executorId())
                .claim("agentId", scope.agentId()).claim("agentVersionId", scope.agentVersionId())
                .setIssuedAt(new Date(now)).setExpiration(new Date(now + ttlSeconds * 1000L)).signWith(key);
        if (workitemId != null) builder.claim("workitemId", workitemId);
        return builder.compact();
    }

    public ConversationTurnClaims parseConversationTurn(String token) {
        Claims claims = Jwts.parserBuilder().setSigningKey(key).build().parseClaimsJws(token).getBody();
        Number workitemId = claims.get("workitemId", Number.class);
        return new ConversationTurnClaims(requireClaim(claims, "uid"), requireClaim(claims, "workspace"),
                claims.get("purpose", String.class),
                new com.aliyun.autowonder.mcp.McpAccessTokenService.ExecutionScope(
                        requireClaim(claims, "subjectId"), requireClaim(claims, "turnId"),
                        Math.toIntExact(requireClaim(claims, "dispatchAttempt")), requireClaim(claims, "executorId"),
                        requireClaim(claims, "agentId"), requireClaim(claims, "agentVersionId")),
                workitemId == null ? null : workitemId.longValue());
    }

    public record ConversationTurnClaims(long userId, long workspaceId, String purpose,
            com.aliyun.autowonder.mcp.McpAccessTokenService.ExecutionScope scope, Long workitemId) {}

    private long requireClaim(Claims claims, String name) {
        Number value = claims.get(name, Number.class);
        if (value == null) {
            // 旧版会话令牌没有 agent 声明，身份归属不可信，必须整体拒绝而不是当成 0。
            throw new IllegalArgumentException("claim " + name + " is missing");
        }
        return value.longValue();
    }

    public record ConversationClaims(long userId, long tenantId, String purpose,
            long conversationId, long agentId, long agentVersionId) {}

    public String signUserPurpose(long userId, String purpose, long ttlSeconds) {
        long now = System.currentTimeMillis();
        return Jwts.builder()
                .setSubject(String.valueOf(userId))
                .claim("uid", userId)
                .claim("purpose", purpose)
                .setIssuedAt(new Date(now))
                .setExpiration(new Date(now + ttlSeconds * 1000L))
                .signWith(key)
                .compact();
    }

    public Map<String, Object> parseUserPurpose(String token) {
        Claims claims = Jwts.parserBuilder().setSigningKey(key).build().parseClaimsJws(token).getBody();
        Map<String,Object> result=new java.util.HashMap<>(Map.of(
                "uid", claims.get("uid", Number.class).longValue(),
                "purpose", claims.get("purpose", String.class),
                "exp", claims.getExpiration().getTime() / 1000L));
        if(claims.containsKey("managedExecution")) result.put("managedExecution",claims.get("managedExecution"));
        return result;
    }
}
