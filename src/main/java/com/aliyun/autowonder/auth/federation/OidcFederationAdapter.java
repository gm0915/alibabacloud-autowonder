package com.aliyun.autowonder.auth.federation;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.json.JSONObject;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * OIDC 适配器（授权码 + PKCE）。校验：state 一次性消费、授权码换取 id_token、
 * 签名（JWKS 按 kid 取公钥，仅接受 RS* 算法）、Issuer（支持 {tid} 模板）、Audience、
 * nonce、有效期与允许租户清单；subject 由连接配置的 claim（如 Entra 的 tid:oid）拼出。
 */
@Component
public class OidcFederationAdapter implements FederationProtocolAdapter {
    private static final Logger log = LoggerFactory.getLogger(OidcFederationAdapter.class);
    private static final Set<String> ALLOWED_ALGORITHMS = Set.of("RS256", "RS384", "RS512");
    private static final String DEFAULT_SCOPES = "openid profile email";
    private static final int RANDOM_BYTES = 32;

    private final FederationHttpTransport transport;
    private final OidcJwksKeyResolver keyResolver;
    private final FederationProperties properties;
    private FederationEndpointPolicy endpointPolicy;

    @org.springframework.beans.factory.annotation.Autowired
    public void setEndpointPolicy(FederationEndpointPolicy endpointPolicy) {
        this.endpointPolicy = endpointPolicy;
    }

    private final SecureRandom random = new SecureRandom();

    public OidcFederationAdapter(FederationHttpTransport transport, OidcJwksKeyResolver keyResolver,
                                 FederationProperties properties) {
        this.transport = transport;
        this.keyResolver = keyResolver;
        this.properties = properties;
    }

    @Override
    public FederationProtocol protocol() {
        return FederationProtocol.OIDC;
    }

    @Override
    public AuthorizationRedirect buildAuthorizationRedirect(FederationConnectionDO connection,
                                                             String callbackUrl, String state) {
        requireConfigured(connection, connection.getOidcAuthorizeUrl(), "oidcAuthorizeUrl");
        requireConfigured(connection, connection.getOidcTokenUrl(), "oidcTokenUrl");
        requireConfigured(connection, connection.getClientId(), "clientId");
        requireConfigured(connection, connection.getIssuer(), "issuer");
        if (endpointPolicy != null && "true".equals(FederationProtocolSettings.get(connection, "strictIssuer", "false"))) {
            endpointPolicy.requireHttps(connection.getOidcAuthorizeUrl());
            endpointPolicy.requireHttps(connection.getOidcTokenUrl());
            endpointPolicy.requireHttps(connection.getOidcJwksUrl());
        }
        String nonce = randomToken();
        String codeVerifier = randomToken();
        String scopes = connection.getScopes() == null || connection.getScopes().isBlank()
                ? DEFAULT_SCOPES
                : connection.getScopes().trim();
        String separator = connection.getOidcAuthorizeUrl().contains("?") ? "&" : "?";
        String url = connection.getOidcAuthorizeUrl() + separator
                + "response_type=code"
                + "&client_id=" + urlEncode(connection.getClientId())
                + "&redirect_uri=" + urlEncode(callbackUrl)
                + "&scope=" + urlEncode(scopes)
                + "&state=" + urlEncode(state)
                + "&nonce=" + urlEncode(nonce)
                + "&code_challenge=" + pkceChallenge(codeVerifier)
                + "&code_challenge_method=S256";
        return new AuthorizationRedirect(url, Map.of(
                "nonce", nonce,
                "codeVerifier", codeVerifier,
                "redirectUri", callbackUrl));
    }

    @Override
    public ExternalIdentity verifyCallback(FederationConnectionDO connection,
                                           FederationCallbackContext context,
                                           Map<String, String> stateAttributes) {
        String providerError = context.parameter("error");
        if (providerError != null && !providerError.isBlank()) {
            throw invalid(connection, "IdP returned error " + providerError, null);
        }
        String code = context.parameter("code");
        if (code == null || code.isBlank()) {
            throw invalid(connection, "missing authorization code", null);
        }
        String idToken = exchangeCode(connection, code, stateAttributes);
        Claims claims = verifyIdToken(connection, idToken);
        String issuer = verifyIssuer(connection, claims);
        verifyAudience(connection, claims);
        verifyNonce(connection, claims, stateAttributes);
        verifyAllowedTenant(connection, claims);
        if (claims.getSubject() == null || claims.getSubject().isBlank()) {
            throw invalid(connection, "id_token carries no sub", null);
        }
        String subject = resolveSubject(connection, claims);
        return new ExternalIdentity(connection.getId(),
                issuer,
                subject,
                stringClaim(claims, connection.getNameClaim(), "name"),
                stringClaim(claims, connection.getEmailClaim(), "email", "preferred_username"),
                optionalStringClaim(connection, claims, connection.getFeishuUserIdClaim()),
                optionalStringClaim(connection, claims, connection.getUsernameClaim()),
                sessionAttributes(claims, idToken));
    }

    private Map<String, String> sessionAttributes(Claims claims, String idToken) {
        Map<String, String> result = new LinkedHashMap<>();
        result.put("upstreamSubject", claims.getSubject());
        result.put("authIssuedAt", Long.toString(claims.getIssuedAt().getTime()));
        result.put("idToken", idToken);
        String sid = claims.get("sid", String.class);
        if (sid != null && !sid.isBlank()) result.put("sessionIndex", sid);
        return result;
    }

    public Claims verifyLogoutToken(FederationConnectionDO connection, String token) {
        try {
            if (token == null || token.length() > 65536) throw new IllegalArgumentException();
            return verifyLogoutClaims(connection, token);
        } catch (BizException e) {
            throw e;
        } catch (RuntimeException e) {
            throw invalid(connection, "invalid OIDC logout token", null);
        }
    }

    private Claims verifyLogoutClaims(FederationConnectionDO connection, String token) {
        Claims claims = verifyIdToken(connection, token, false);
        verifyIssuer(connection, claims);
        Object rawAudience = claims.get("aud");
        boolean addressed = connection.getClientId().equals(rawAudience)
                || rawAudience instanceof java.util.Collection<?> values && values.contains(connection.getClientId());
        if (!addressed) throw invalid(connection, "logout token audience mismatch", null);
        Object events = claims.get("events");
        if (!(events instanceof Map<?, ?> map)
                || !map.containsKey("http://schemas.openid.net/event/backchannel-logout")
                || !(map.get("http://schemas.openid.net/event/backchannel-logout") instanceof Map<?, ?>)
                || claims.containsKey("nonce") || claims.getId() == null
                || (claims.get("sid") == null && claims.getSubject() == null)) {
            throw invalid(connection, "invalid OIDC logout token claims", null);
        }
        if (claims.getIssuedAt().toInstant().isBefore(Instant.now().minusSeconds(300))) {
            throw invalid(connection, "OIDC logout token is too old", null);
        }
        return claims;
    }

    private String exchangeCode(FederationConnectionDO connection, String code,
                                Map<String, String> stateAttributes) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "authorization_code");
        form.put("code", code);
        form.put("redirect_uri", stateAttribute(stateAttributes, "redirectUri"));
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/json");
        OAuth2FederationAdapter.addClientAuthentication(connection, form, headers);
        form.put("code_verifier", stateAttribute(stateAttributes, "codeVerifier"));
        String body;
        try {
            if (endpointPolicy != null && "true".equals(FederationProtocolSettings.get(connection, "strictIssuer", "false"))) endpointPolicy.requireHttps(connection.getOidcTokenUrl());
            body = transport.postForm(connection.getOidcTokenUrl(), form, headers);
        } catch (IOException e) {
            throw invalid(connection, "token endpoint call failed", e);
        }
        JSONObject document;
        try {
            document = JSON.parseObject(body);
        } catch (RuntimeException e) {
            throw invalid(connection, "token response cannot be parsed", e);
        }
        String idToken = document == null ? null : document.getString("id_token");
        if (idToken == null || idToken.isBlank()) {
            throw invalid(connection, "token response carries no id_token", null);
        }
        return idToken;
    }

    private Claims verifyIdToken(FederationConnectionDO connection, String idToken) {
        return verifyIdToken(connection, idToken, true);
    }

    private Claims verifyIdToken(FederationConnectionDO connection, String idToken, boolean requireExpiration) {
        JSONObject header = jwtHeader(connection, idToken);
        String algorithm = header.getString("alg");
        if (algorithm == null || !ALLOWED_ALGORITHMS.contains(algorithm)) {
            throw invalid(connection, "unsupported id_token algorithm " + algorithm, null);
        }
        PublicKey key;
        try {
            key = keyResolver.resolve(connection, header.getString("kid"));
        } catch (IOException | RuntimeException e) {
            throw invalid(connection, "signing key cannot be resolved", e);
        }
        if (key == null) {
            throw invalid(connection, "no signing key matches the id_token kid", null);
        }
        Claims claims;
        try {
            claims = Jwts.parserBuilder()
                    .setSigningKey(key)
                    .setAllowedClockSkewSeconds(properties.getClockSkewSeconds())
                    .build()
                    .parseClaimsJws(idToken)
                    .getBody();
        } catch (JwtException | IllegalArgumentException e) {
            throw invalid(connection, "id_token verification failed", e);
        }
        requireFreshness(connection, claims, requireExpiration);
        return claims;
    }

    /**
     * JJWT 只在 exp 存在时校验，缺失 exp 的令牌会被当作永不过期；必须显式拒绝。
     * iat 不在未来是 OIDC 的推荐约束，同样显式校验（含时钟偏移容忍）。
     */
    private void requireFreshness(FederationConnectionDO connection, Claims claims, boolean requireExpiration) {
        Date expiration;
        Date issuedAt;
        try {
            expiration = claims.getExpiration();
            issuedAt = claims.getIssuedAt();
        } catch (RuntimeException e) {
            throw invalid(connection, "id_token time claims are not valid timestamps", e);
        }
        if (issuedAt == null) {
            throw invalid(connection, "id_token carries no iat", null);
        }
        if (expiration == null && requireExpiration) {
            throw invalid(connection, "id_token carries no exp", null);
        }
        Instant now = Instant.now();
        long skew = properties.getClockSkewSeconds();
        if (expiration != null && !expiration.toInstant().isAfter(now.minusSeconds(skew))) {
            throw invalid(connection, "id_token has expired", null);
        }
        if (issuedAt != null && issuedAt.toInstant().isAfter(now.plusSeconds(skew))) {
            throw invalid(connection, "id_token was issued in the future", null);
        }
    }

    private JSONObject jwtHeader(FederationConnectionDO connection, String idToken) {
        int dot = idToken.indexOf('.');
        if (dot <= 0) {
            throw invalid(connection, "id_token is not a JWT", null);
        }
        String decoded;
        try {
            decoded = new String(Base64.getUrlDecoder().decode(idToken.substring(0, dot)), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw invalid(connection, "id_token header cannot be parsed", e);
        }
        JSONObject header;
        try {
            header = JSON.parseObject(decoded);
        } catch (RuntimeException e) {
            throw invalid(connection, "id_token header cannot be parsed", e);
        }
        if (header == null) {
            throw invalid(connection, "id_token header is empty", null);
        }
        return header;
    }

    private String verifyIssuer(FederationConnectionDO connection, Claims claims) {
        String expected = connection.getIssuer();
        String actual = claims.getIssuer();
        if (actual == null) {
            throw invalid(connection, "id_token carries no issuer", null);
        }
        if (expected.contains("{tid}")) {
            String tenant = claims.get("tid", String.class);
            if (tenant == null || tenant.isBlank()) {
                throw invalid(connection, "id_token carries no tid for the configured issuer template", null);
            }
            expected = expected.replace("{tid}", tenant);
        }
        if (!FederationProtocolSettings.identifierEquals(connection, expected, actual)) {
            throw invalid(connection, "issuer mismatch", null);
        }
        return expected;
    }

    private void verifyAudience(FederationConnectionDO connection, Claims claims) {
        Object rawAudience = claims.get("aud");
        java.util.List<String> audiences = new ArrayList<>();
        if (rawAudience instanceof String value) {
            audiences.add(value);
        } else if (rawAudience instanceof java.util.Collection<?> values) {
            for (Object value : values) {
                if (!(value instanceof String text) || text.isBlank()) {
                    throw invalid(connection, "id_token audience is invalid", null);
                }
                audiences.add(text);
            }
        }
        if (!audiences.contains(connection.getClientId())) {
            throw invalid(connection, "audience does not include the configured client id", null);
        }
        String azp = claims.get("azp", String.class);
        if (audiences.size() > 1) {
            java.util.Set<String> trusted = new java.util.HashSet<>();
            trusted.add(connection.getClientId());
            String configured = FederationProtocolSettings.get(connection, "additionalAudiences", "");
            for (String value : configured.split(",")) {
                if (!value.isBlank()) trusted.add(value.trim());
            }
            if (!trusted.containsAll(audiences) || !connection.getClientId().equals(azp)) {
                throw invalid(connection, "additional audiences or authorized party are not trusted", null);
            }
        } else if (azp != null && !connection.getClientId().equals(azp)) {
            throw invalid(connection, "authorized party does not match the client id", null);
        }
    }

    private void verifyNonce(FederationConnectionDO connection, Claims claims,
                             Map<String, String> stateAttributes) {
        String expected = stateAttribute(stateAttributes, "nonce");
        String actual = claims.get("nonce", String.class);
        if (expected == null || expected.isBlank() || !expected.equals(actual)) {
            throw invalid(connection, "nonce mismatch", null);
        }
    }

    private void verifyAllowedTenant(FederationConnectionDO connection, Claims claims) {
        String allowed = connection.getAllowedTenants();
        if (allowed == null || allowed.isBlank()) {
            return;
        }
        String tenant = claims.get("tid", String.class);
        if (tenant == null || tenant.isBlank()) {
            throw invalid(connection, "id_token carries no tid while tenants are restricted", null);
        }
        for (String candidate : allowed.split(",")) {
            if (candidate.trim().equals(tenant)) {
                return;
            }
        }
        throw invalid(connection, "tenant is not in the allowed list", null);
    }

    private String resolveSubject(FederationConnectionDO connection, Claims claims) {
        String spec = connection.getSubjectClaim();
        if (spec == null || spec.isBlank()) {
            spec = "sub";
        }
        StringBuilder subject = new StringBuilder();
        for (String part : spec.trim().split(":")) {
            String claim = part.trim();
            if (claim.isEmpty()) {
                continue;
            }
            String value = claims.get(claim, String.class);
            if (value == null || value.isBlank()) {
                throw invalid(connection, "subject claim " + claim + " is missing from the id_token", null);
            }
            if (subject.length() > 0) {
                subject.append(':');
            }
            subject.append(value);
        }
        if (subject.length() == 0) {
            throw invalid(connection, "subject claim mapping produced no value", null);
        }
        return subject.toString();
    }

    private String stringClaim(Claims claims, String configured, String... fallbacks) {
        List<String> names = new ArrayList<>();
        if (configured != null && !configured.isBlank()) {
            names.add(configured.trim());
        }
        names.addAll(List.of(fallbacks));
        for (String name : names) {
            String value = claims.get(name, String.class);
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    /**
     * 可选属性声明（如飞书工号）：IdP 可能返回数组等非字符串类型。只有合法非空字符串参与后续同步，
     * 其余情况跳过并记录不含属性原值的诊断，不能因此中断一次其余校验都已通过的登录。
     */
    private String optionalStringClaim(FederationConnectionDO connection, Claims claims, String configured) {
        if (configured == null || configured.isBlank()) {
            return null;
        }
        String name = configured.trim();
        Object raw = claims.get(name);
        if (raw == null) {
            return null;
        }
        if (raw instanceof String value) {
            String trimmed = value.trim();
            return trimmed.isEmpty() ? null : trimmed;
        }
        log.warn("sso oidc optional claim ignored provider={} claim={} type={}",
                connection.getId(), name, raw.getClass().getSimpleName());
        return null;
    }

    private static String stateAttribute(Map<String, String> stateAttributes, String name) {
        return stateAttributes == null ? null : stateAttributes.get(name);
    }

    private String randomToken() {
        byte[] bytes = new byte[RANDOM_BYTES];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private String pkceChallenge(String verifier) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 is required for PKCE", e);
        }
    }

    private static String normalize(String value) {
        if (value == null) {
            return "";
        }
        String trimmed = value.trim();
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }

    private static String urlEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private void requireConfigured(FederationConnectionDO connection, String value, String field) {
        if (value == null || value.isBlank()) {
            throw configInvalid(connection, field + " is not configured");
        }
    }

    private BizException invalid(FederationConnectionDO connection, String diagnostic, Throwable cause) {
        return BizException.keyed(ErrorCode.FEDERATION_ASSERTION_INVALID,
                ErrorCode.FEDERATION_ASSERTION_INVALID.getMessageKey(), null,
                "provider " + (connection == null ? "?" : connection.getId()) + ": " + diagnostic, cause);
    }

    private BizException configInvalid(FederationConnectionDO connection, String diagnostic) {
        return BizException.keyed(ErrorCode.FEDERATION_CONFIG_INVALID,
                ErrorCode.FEDERATION_CONFIG_INVALID.getMessageKey(), null,
                "provider " + (connection == null ? "?" : connection.getId()) + ": " + diagnostic);
    }
}
