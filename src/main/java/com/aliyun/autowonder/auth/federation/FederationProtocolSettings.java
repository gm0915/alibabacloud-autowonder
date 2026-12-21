package com.aliyun.autowonder.auth.federation;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.json.JSON;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Explicit, public protocol configuration. Only declared keys are accepted; secrets use the
 * encrypted column.
 */
final class FederationProtocolSettings {
    private static final Set<String> KEYS =
            Set.of(
                    "userInfoUrl",
                    "clientAuthentication",
                    "pkceEnabled",
                    "tenantClaim",
                    "agentId",
                    "entry",
                    "url",
                    "baseDn",
                    "bindDn",
                    "userFilter",
                    "subjectAttribute",
                    "nameAttribute",
                    "mailAttribute",
                    "usernameAttribute",
                    "strictIssuer",
                    "additionalAudiences",
                    "samlSecondaryCert",
                    "samlIdpInitiatedEnabled",
                    "oidcEndSessionUrl",
                    "samlSloUrl", "samlSloBinding", "samlSloResponseUrl",
                    "casSloAllowedAddresses",
                    "spSigningCertificate");

    private FederationProtocolSettings() {}

    static Map<String, String> read(FederationConnectionDO c) {
        if (c.getProtocolConfig() == null || c.getProtocolConfig().isBlank()) return Map.of();
        try {
            Object parsed = JSON.parseObject(c.getProtocolConfig());
            if (!(parsed instanceof Map<?, ?> values))
                throw invalid("protocolConfig must be an object");
            Map<String, String> result = new LinkedHashMap<>();
            values.forEach(
                    (key, value) -> {
                        if (!(key instanceof String) || !(value instanceof String))
                            throw invalid("protocolConfig values must be strings");
                        result.put((String) key, (String) value);
                    });
            return Map.copyOf(result);
        } catch (BizException e) {
            throw e;
        } catch (RuntimeException e) {
            throw invalid("invalid protocolConfig JSON");
        }
    }

    static String serialize(Map<String, String> config) {
        if (config == null) return null;
        if (config.size() > 24) throw invalid("too many protocol settings");
        config.forEach(
                (k, v) -> {
                    if (!KEYS.contains(k) || v == null || v.length() > 16384)
                        throw invalid("unsupported or invalid protocol setting");
                });
        return JSON.toJSONString(config);
    }

    static String get(FederationConnectionDO c, String key, String fallback) {
        String value = read(c).get(key);
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    static void validate(FederationConnectionDO c, FederationProtocol p) {
        Map<String, String> settings = read(c);
        serialize(settings);
        String auth = get(c, "clientAuthentication", "client_secret_post");
        if (!Set.of("client_secret_post", "client_secret_basic").contains(auth))
            throw invalid("unsupported client authentication");
        if (settings.containsKey("pkceEnabled")
                && !Set.of("true", "false").contains(settings.get("pkceEnabled")))
            throw invalid("invalid PKCE flag");
        String sloBinding = get(c, "samlSloBinding", "HTTP-POST");
        if (!Set.of("HTTP-POST", "HTTP-Redirect").contains(sloBinding)) throw invalid("unsupported SAML logout binding");
        switch (p) {
            case OAUTH2 -> {
                https(c.getOidcAuthorizeUrl());
                https(c.getOidcTokenUrl());
                https(get(c, "userInfoUrl", null));
                required(c.getClientId());
                required(c.getClientSecret());
                required(c.getSubjectClaim());
                required(get(c, "tenantClaim", null));
                path(c.getSubjectClaim());
                path(get(c, "tenantClaim", null));
                if (c.getNameClaim() != null) path(c.getNameClaim());
                if (c.getEmailClaim() != null) path(c.getEmailClaim());
            }
            case CAS -> {
                https(c.getOidcAuthorizeUrl());
                https(c.getOidcTokenUrl());
            }
            case DINGTALK, FEISHU, WECOM -> {
                required(c.getClientId());
                required(c.getClientSecret());
                if (p == FederationProtocol.WECOM) required(get(c, "agentId", null));
                if (p == FederationProtocol.FEISHU
                        && c.getSubjectClaim() != null
                        && !Set.of("user_id", "open_id").contains(c.getSubjectClaim()))
                    throw invalid("Feishu identity type must be user_id or open_id");
            }
            case LDAP, AD -> {
                URI uri = URI.create(required(get(c, "url", null)));
                if (!"ldaps".equalsIgnoreCase(uri.getScheme())
                        || uri.getHost() == null
                        || uri.getRawUserInfo() != null
                        || uri.getRawQuery() != null
                        || uri.getRawFragment() != null
                        || !(uri.getPath() == null
                                || uri.getPath().isEmpty()
                                || "/".equals(uri.getPath())))
                    throw invalid("directory requires an LDAPS host URL");
                required(get(c, "baseDn", null));
                required(get(c, "bindDn", null));
                required(c.getClientSecret());
                String filter =
                        get(
                                c,
                                "userFilter",
                                p == FederationProtocol.AD ? "(sAMAccountName={0})" : "(uid={0})");
                if (filter.indexOf("{0}") < 0
                        || filter.indexOf("{0}") != filter.lastIndexOf("{0}")
                        || filter.replace("{0}", "").contains("{"))
                    throw invalid("directory filter requires one username placeholder");
                String subject =
                        get(
                                c,
                                "subjectAttribute",
                                p == FederationProtocol.AD ? "objectGUID" : "entryUUID");
                if (!subject.equals(p == FederationProtocol.AD ? "objectGUID" : "entryUUID"))
                    throw invalid("directory subject must use an immutable identifier");
            }
            default -> {}
        }
    }

    static URI https(String value) {
        try {
            URI uri = URI.create(required(value));
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || uri.getHost() == null
                    || uri.getRawUserInfo() != null
                    || uri.getRawFragment() != null)
                throw invalid("endpoint requires HTTPS without user info or fragment");
            return uri;
        } catch (IllegalArgumentException e) {
            throw invalid("invalid endpoint URL");
        }
    }

    static boolean identifierEquals(FederationConnectionDO c, String expected, String actual) {
        if (expected == null || actual == null) return false;
        if ("true".equals(get(c, "strictIssuer", "false"))) return expected.equals(actual);
        return stripSlash(expected).equals(stripSlash(actual));
    }

    private static String stripSlash(String value) {
        String result = value.trim();
        while (result.endsWith("/")) result = result.substring(0, result.length() - 1);
        return result;
    }

    static String required(String value) {
        if (value == null || value.isBlank()) throw invalid("required protocol setting is missing");
        return value;
    }

    static void path(String value) {
        if (!required(value).matches("[A-Za-z_][A-Za-z0-9_-]*(\\.[A-Za-z_][A-Za-z0-9_-]*){0,7}"))
            throw invalid("unsupported claim path");
    }

    static BizException invalid(String diagnostic) {
        return BizException.keyed(
                ErrorCode.FEDERATION_CONFIG_INVALID,
                ErrorCode.FEDERATION_CONFIG_INVALID.getMessageKey(),
                null,
                diagnostic);
    }

    static BizException rejected(String diagnostic) {
        return BizException.keyed(
                ErrorCode.FEDERATION_ASSERTION_INVALID,
                ErrorCode.FEDERATION_ASSERTION_INVALID.getMessageKey(),
                null,
                diagnostic);
    }
}
