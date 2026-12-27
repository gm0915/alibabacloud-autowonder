package com.aliyun.autowonder.auth.federation;

import static org.junit.jupiter.api.Assertions.*;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.json.JSON;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

class OAuth2FederationAdapterBranchTest {

    @Test
    void redirectCanDisablePkceAndRejectsInvalidConfigurationAndEndpoints() {
        var http = new EnterpriseAdaptersTest.ScriptedTransport();
        var adapter = new OAuth2FederationAdapter(http, EnterpriseAdaptersTest.policy());
        FederationConnectionDO c = EnterpriseAdaptersTest.oauth();
        c.setProtocolConfig(
                JSON.toJSONString(
                        Map.of(
                                "userInfoUrl",
                                "https://idp.test/user",
                                "tenantClaim",
                                "profile.tenant",
                                "pkceEnabled",
                                "false")));

        AuthorizationRedirect redirect =
                adapter.buildAuthorizationRedirect(c, "https://aw.test/callback", "state-1");

        assertFalse(redirect.url().contains("code_challenge"));
        assertFalse(redirect.stateAttributes().containsKey("codeVerifier"));
        assertTrue(redirect.url().contains("state=state-1"));

        FederationConnectionDO badUserInfo = EnterpriseAdaptersTest.oauth();
        badUserInfo.setProtocolConfig(
                JSON.toJSONString(
                        Map.of(
                                "userInfoUrl",
                                "http://idp.test/user",
                                "tenantClaim",
                                "profile.tenant")));
        assertThrows(
                BizException.class,
                () ->
                        adapter.buildAuthorizationRedirect(
                                badUserInfo, "https://aw.test/callback", "state"));

        FederationConnectionDO invalid = EnterpriseAdaptersTest.oauth();
        invalid.setSubjectClaim(null);
        assertThrows(
                BizException.class,
                () ->
                        adapter.buildAuthorizationRedirect(
                                invalid, "https://aw.test/callback", "state"));

        FederationConnectionDO missingAuthorize = EnterpriseAdaptersTest.oauth();
        missingAuthorize.setOidcAuthorizeUrl(" ");
        assertThrows(
                BizException.class,
                () ->
                        adapter.buildAuthorizationRedirect(
                                missingAuthorize, "https://aw.test/callback", "state"));
    }

    @Test
    void callbackRejectsAuthorizationErrorsMissingCodeAndTokenFailures() {
        var adapter =
                new OAuth2FederationAdapter(
                        new EnterpriseAdaptersTest.ScriptedTransport(),
                        EnterpriseAdaptersTest.policy());
        FederationConnectionDO c = EnterpriseAdaptersTest.oauth();
        assertRejected(
                adapter,
                c,
                new FederationCallbackContext(
                        "https://aw.test/cb", Map.of("error", "access_denied")),
                Map.of());
        assertRejected(
                adapter,
                c,
                new FederationCallbackContext("https://aw.test/cb", Map.of("code", "  ")),
                Map.of());

        var tokenError =
                new OAuth2FederationAdapter(
                        new EnterpriseAdaptersTest.ScriptedTransport(
                                "{\"error\":\"invalid_grant\",\"access_token\":\"t\"}"),
                        EnterpriseAdaptersTest.policy());
        assertRejected(tokenError, c, context(), state());

        var badType =
                new OAuth2FederationAdapter(
                        new EnterpriseAdaptersTest.ScriptedTransport(
                                "{\"access_token\":\"t\",\"token_type\":\"MAC\"}"),
                        EnterpriseAdaptersTest.policy());
        assertRejected(badType, c, context(), state());

        var missingAccess =
                new OAuth2FederationAdapter(
                        new EnterpriseAdaptersTest.ScriptedTransport("{\"token_type\":\"Bearer\"}"),
                        EnterpriseAdaptersTest.policy());
        assertRejected(missingAccess, c, context(), state());

        var malformedToken =
                new OAuth2FederationAdapter(
                        new EnterpriseAdaptersTest.ScriptedTransport("not-json"),
                        EnterpriseAdaptersTest.policy());
        assertRejected(malformedToken, c, context(), state());

        var nullToken =
                new OAuth2FederationAdapter(
                        new EnterpriseAdaptersTest.ScriptedTransport("null"),
                        EnterpriseAdaptersTest.policy());
        assertRejected(nullToken, c, context(), state());

        var failing =
                new OAuth2FederationAdapter(
                        new FederationHttpTransport() {
                            public String get(String url, Map<String, String> h)
                                    throws IOException {
                                throw new IOException("offline");
                            }

                            public String postForm(
                                    String url, Map<String, String> form, Map<String, String> h)
                                    throws IOException {
                                throw new IOException("offline");
                            }

                            public String postJson(
                                    String url, Map<String, ?> body, Map<String, String> h)
                                    throws IOException {
                                throw new IOException("offline");
                            }
                        },
                        EnterpriseAdaptersTest.policy());
        assertRejected(failing, c, context(), state());
    }

    @Test
    void callbackRejectsUserInfoFailuresAndInvalidClaims() {
        FederationConnectionDO c = EnterpriseAdaptersTest.oauth();
        var userInfoFailing =
                new OAuth2FederationAdapter(
                        new EnterpriseAdaptersTest.ScriptedTransport(
                                "{\"access_token\":\"t\",\"token_type\":\"bearer\"}",
                                "not-json"),
                        EnterpriseAdaptersTest.policy());
        assertRejected(
                userInfoFailing,
                c,
                context(),
                state());

        var userInfoIo =
                new OAuth2FederationAdapter(
                        new FederationHttpTransport() {
                            public String get(String url, Map<String, String> h)
                                    throws IOException {
                                throw new IOException("offline");
                            }

                            public String postForm(
                                    String url, Map<String, String> form, Map<String, String> h)
                                    throws IOException {
                                return "{\"access_token\":\"t\",\"token_type\":\"Bearer\"}";
                            }

                            public String postJson(
                                    String url, Map<String, ?> body, Map<String, String> h)
                                    throws IOException {
                                throw new IOException("offline");
                            }
                        },
                        EnterpriseAdaptersTest.policy());
        assertRejected(userInfoIo, c, context(), state());

        var nonMapClaims =
                new OAuth2FederationAdapter(
                        new EnterpriseAdaptersTest.ScriptedTransport(
                                "{\"access_token\":\"t\",\"token_type\":\"Bearer\"}",
                                "{\"profile\":\"not-a-map\"}"),
                        EnterpriseAdaptersTest.policy());
        assertRejected(nonMapClaims, c, context(), state());

        var blankClaim =
                new OAuth2FederationAdapter(
                        new EnterpriseAdaptersTest.ScriptedTransport(
                                "{\"access_token\":\"t\",\"token_type\":\"Bearer\"}",
                                "{\"profile\":{\"id\":\"   \",\"tenant\":\"corp-1\"}}"),
                        EnterpriseAdaptersTest.policy());
        assertRejected(blankClaim, c, context(), state());
    }

    @Test
    void callbackAcceptsLowercaseBearerAndOptionalClientSecret() {
        var http =
                new EnterpriseAdaptersTest.ScriptedTransport(
                        "{\"access_token\":\"t\",\"token_type\":\"bearer\"}",
                        "{\"profile\":{\"id\":\"id-1\",\"tenant\":\"corp-1\",\"name\":\"Ada\"},"
                                + "\"email\":\"ada@example.com\"}");
        var adapter = new OAuth2FederationAdapter(http, EnterpriseAdaptersTest.policy());
        FederationConnectionDO c = EnterpriseAdaptersTest.oauth();
        c.setProtocolConfig(
                JSON.toJSONString(
                        Map.of(
                                "userInfoUrl",
                                "https://idp.test/user",
                                "tenantClaim",
                                "profile.tenant")));
        c.setClientSecret(null);
        c.setEmailClaim("email");

        ExternalIdentity identity = adapter.verifyCallback(c, context(), state());

        assertEquals("id-1", identity.subject());
        assertEquals("Ada", identity.displayName());
        assertEquals("ada@example.com", identity.email());
        assertFalse(http.forms.get(0).containsKey("client_secret"));
        assertEquals("client", http.forms.get(0).get("client_id"));
    }

    @Test
    void clientAuthenticationSupportsPostWithAndWithoutSecretAndBasic() {
        FederationConnectionDO basic = EnterpriseAdaptersTest.oauth();
        Map<String, String> basicForm = new LinkedHashMap<>();
        Map<String, String> basicHeaders = new HashMap<>();
        OAuth2FederationAdapter.addClientAuthentication(basic, basicForm, basicHeaders);
        assertEquals("Basic Y2xpZW50OnNlY3JldA==", basicHeaders.get("Authorization"));
        assertTrue(basicForm.isEmpty());

        FederationConnectionDO post = EnterpriseAdaptersTest.oauth();
        post.setProtocolConfig(JSON.toJSONString(Map.of("clientAuthentication", "client_secret_post")));
        Map<String, String> postForm = new LinkedHashMap<>();
        Map<String, String> postHeaders = new HashMap<>();
        OAuth2FederationAdapter.addClientAuthentication(post, postForm, postHeaders);
        assertEquals("client", postForm.get("client_id"));
        assertEquals("secret", postForm.get("client_secret"));
        assertFalse(postHeaders.containsKey("Authorization"));

        post.setClientSecret("  ");
        Map<String, String> blankForm = new LinkedHashMap<>();
        OAuth2FederationAdapter.addClientAuthentication(post, blankForm, new HashMap<>());
        assertEquals("client", blankForm.get("client_id"));
        assertFalse(blankForm.containsKey("client_secret"));

        post.setClientSecret(null);
        Map<String, String> nullForm = new LinkedHashMap<>();
        OAuth2FederationAdapter.addClientAuthentication(post, nullForm, new HashMap<>());
        assertFalse(nullForm.containsKey("client_secret"));
    }

    @Test
    void textReadsNestedStringClaimsOnly() {
        Map<String, Object> claims =
                Map.of(
                        "profile",
                        Map.of(
                                "id", "id-1",
                                "nested", Map.of("blank", "   "),
                                "number", 5),
                        "empty", " ");

        assertEquals("id-1", OAuth2FederationAdapter.text(claims, "profile.id"));
        assertNull(OAuth2FederationAdapter.text(claims, null));
        assertNull(OAuth2FederationAdapter.text(claims, " "));
        assertNull(OAuth2FederationAdapter.text(claims, "profile.nested.blank"));
        assertNull(OAuth2FederationAdapter.text(claims, "profile.number"));
        assertNull(OAuth2FederationAdapter.text(claims, "missing.path"));
        assertNull(OAuth2FederationAdapter.text(claims, "empty"));
        assertThrows(BizException.class, () -> OAuth2FederationAdapter.text(claims, "bad path!"));
    }

    @Test
    void documentNonemptyEncodeAndAppendHelpersBehaveConsistently() {
        assertEquals("a+b", OAuth2FederationAdapter.encode("a b"));
        assertEquals(
                "https://idp.test/x?already=1&next=v",
                OAuth2FederationAdapter.append("https://idp.test/x?already=1", "next", "v"));
        assertEquals(
                "https://idp.test/x?next=v",
                OAuth2FederationAdapter.append("https://idp.test/x", "next", "v"));
        assertEquals(
                "https://idp.test/x",
                OAuth2FederationAdapter.append("https://idp.test/x", "skipped", null));
        assertEquals("v", OAuth2FederationAdapter.nonempty("v"));
        assertThrows(BizException.class, () -> OAuth2FederationAdapter.nonempty(" "));
        assertThrows(BizException.class, () -> OAuth2FederationAdapter.nonempty(null));
        assertThrows(
                BizException.class, () -> OAuth2FederationAdapter.document("not-json"));
        assertThrows(BizException.class, () -> OAuth2FederationAdapter.document(null));
        assertNotNull(OAuth2FederationAdapter.document("{\"a\":1}"));
    }

    private static Map<String, String> state() {
        Map<String, String> state = new HashMap<>();
        state.put("redirectUri", "https://aw.test/cb");
        state.put("codeVerifier", "verifier");
        return state;
    }

    private static FederationCallbackContext context() {
        return new FederationCallbackContext("https://aw.test/cb", Map.of("code", "code"));
    }

    private static void assertRejected(
            OAuth2FederationAdapter adapter,
            FederationConnectionDO connection,
            FederationCallbackContext context,
            Map<String, String> state) {
        assertThrows(BizException.class, () -> adapter.verifyCallback(connection, context, state));
    }
}
