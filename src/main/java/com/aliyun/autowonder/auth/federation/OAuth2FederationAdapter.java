package com.aliyun.autowonder.auth.federation;

import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.json.JSONObject;

import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * OAuth authorization code identity bridge. Identity is read from a protected userinfo endpoint,
 * never from browser claims.
 */
@Component
public class OAuth2FederationAdapter implements FederationProtocolAdapter {
    private final FederationHttpTransport transport;
    private final FederationEndpointPolicy policy;

    public OAuth2FederationAdapter(
            FederationHttpTransport transport, FederationEndpointPolicy policy) {
        this.transport = transport;
        this.policy = policy;
    }

    public FederationProtocol protocol() {
        return FederationProtocol.OAUTH2;
    }

    public AuthorizationRedirect buildAuthorizationRedirect(
            FederationConnectionDO c, String callback, String state) {
        FederationProtocolSettings.validate(c, protocol());
        policy.requireHttps(c.getOidcAuthorizeUrl());
        policy.requireHttps(c.getOidcTokenUrl());
        policy.requireHttps(FederationProtocolSettings.get(c, "userInfoUrl", null));
        Map<String, String> attributes = new LinkedHashMap<>();
        attributes.put("redirectUri", callback);
        String url =
                append(
                        c.getOidcAuthorizeUrl(),
                        "response_type",
                        "code",
                        "client_id",
                        c.getClientId(),
                        "redirect_uri",
                        callback,
                        "scope",
                        c.getScopes(),
                        "state",
                        state);
        if (!"false".equals(FederationProtocolSettings.get(c, "pkceEnabled", "true"))) {
            byte[] bytes = new byte[32];
            new SecureRandom().nextBytes(bytes);
            String verifier = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
            attributes.put("codeVerifier", verifier);
            try {
                String challenge =
                        Base64.getUrlEncoder()
                                .withoutPadding()
                                .encodeToString(
                                        MessageDigest.getInstance("SHA-256")
                                                .digest(
                                                        verifier.getBytes(
                                                                StandardCharsets.US_ASCII)));
                url = append(url, "code_challenge", challenge, "code_challenge_method", "S256");
            } catch (java.security.NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }
        return new AuthorizationRedirect(url, attributes);
    }

    public ExternalIdentity verifyCallback(
            FederationConnectionDO c,
            FederationCallbackContext context,
            Map<String, String> state) {
        if (context.parameter("error") != null)
            throw FederationProtocolSettings.rejected("OAuth authorization rejected");
        String code = nonempty(context.parameter("code"));
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "authorization_code");
        form.put("code", code);
        form.put("redirect_uri", nonempty(state.get("redirectUri")));
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/json");
        addClientAuthentication(c, form, headers);
        if (!"false".equals(FederationProtocolSettings.get(c, "pkceEnabled", "true")))
            form.put("code_verifier", nonempty(state.get("codeVerifier")));
        try {
            policy.requireHttps(c.getOidcTokenUrl());
            JSONObject token = document(transport.postForm(c.getOidcTokenUrl(), form, headers));
            String access = nonempty(token.getString("access_token"));
            if (token.containsKey("error")
                    || (token.getString("token_type") != null
                            && !"Bearer".equalsIgnoreCase(token.getString("token_type"))))
                throw FederationProtocolSettings.rejected("invalid OAuth token response");
            String userInfo = FederationProtocolSettings.get(c, "userInfoUrl", null);
            policy.requireHttps(userInfo);
            JSONObject claims =
                    document(
                            transport.get(
                                    userInfo,
                                    Map.of(
                                            "Authorization",
                                            "Bearer " + access,
                                            "Accept",
                                            "application/json")));
            String tenant = text(claims, FederationProtocolSettings.get(c, "tenantClaim", null));
            if (!nonempty(c.getIssuer()).equals(tenant))
                throw FederationProtocolSettings.rejected("OAuth tenant mismatch");
            return new ExternalIdentity(
                    c.getId(),
                    c.getIssuer(),
                    nonempty(text(claims, c.getSubjectClaim())),
                    text(claims, c.getNameClaim()),
                    text(claims, c.getEmailClaim()),
                    text(claims, c.getFeishuUserIdClaim()),
                    text(claims, c.getUsernameClaim()));
        } catch (IOException | IllegalArgumentException e) {
            throw FederationProtocolSettings.rejected("OAuth identity endpoint failed");
        }
    }

    static void addClientAuthentication(
            FederationConnectionDO c, Map<String, String> form, Map<String, String> headers) {
        if ("client_secret_basic"
                .equals(
                        FederationProtocolSettings.get(
                                c, "clientAuthentication", "client_secret_post"))) {
            String encoded = encode(c.getClientId()) + ":" + encode(c.getClientSecret());
            headers.put(
                    "Authorization",
                    "Basic "
                            + Base64.getEncoder()
                                    .encodeToString(encoded.getBytes(StandardCharsets.UTF_8)));
        } else {
            form.put("client_id", c.getClientId());
            if (c.getClientSecret() != null && !c.getClientSecret().isBlank()) {
                form.put("client_secret", c.getClientSecret());
            }
        }
    }

    static String text(Map<?, ?> claims, String path) {
        if (path == null || path.isBlank()) return null;
        FederationProtocolSettings.path(path);
        Object value = claims;
        for (String key : path.split("\\."))
            value = value instanceof Map<?, ?> map ? map.get(key) : null;
        return value instanceof String string && !string.isBlank() ? string : null;
    }

    static JSONObject document(String body) {
        try {
            JSONObject object = JSON.parseObject(body);
            if (object != null) return object;
        } catch (RuntimeException ignored) {
        }
        throw FederationProtocolSettings.rejected("invalid identity endpoint response");
    }

    static String nonempty(String value) {
        if (value == null || value.isBlank())
            throw FederationProtocolSettings.rejected("required identity field is missing");
        return value;
    }

    static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    static String append(String url, String... pairs) {
        StringBuilder result = new StringBuilder(url);
        for (int i = 0; i < pairs.length; i += 2)
            if (pairs[i + 1] != null)
                result.append(result.indexOf("?") >= 0 ? '&' : '?')
                        .append(encode(pairs[i]))
                        .append('=')
                        .append(encode(pairs[i + 1]));
        return result.toString();
    }
}
