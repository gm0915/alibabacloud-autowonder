package com.aliyun.autowonder.auth.federation;

import static org.junit.jupiter.api.Assertions.*;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.json.JSON;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.*;

class EnterpriseAdaptersTest {
    @Test
    void oauthUsesPkceBasicAuthenticationAndVerifiedTenantSubject() {
        ScriptedTransport http =
                new ScriptedTransport(
                        "{\"access_token\":\"token\",\"token_type\":\"Bearer\"}",
                        "{\"profile\":{\"id\":\"stable-7\",\"tenant\":\"corp-1\",\"name\":\"Ada\"}}");
        OAuth2FederationAdapter adapter = new OAuth2FederationAdapter(http, policy());
        FederationConnectionDO c = oauth();
        AuthorizationRedirect start =
                adapter.buildAuthorizationRedirect(c, "https://aw.test/callback", "state");
        assertTrue(start.url().contains("code_challenge_method=S256"));
        assertFalse(start.url().contains("secret"));
        ExternalIdentity identity =
                adapter.verifyCallback(
                        c,
                        new FederationCallbackContext(
                                "https://aw.test/callback", Map.of("code", "code")),
                        start.stateAttributes());
        assertEquals("stable-7", identity.subject());
        assertEquals("corp-1", identity.issuer());
        assertEquals("Ada", identity.displayName());
        assertEquals("Basic Y2xpZW50OnNlY3JldA==", http.headers.get(0).get("Authorization"));
        assertFalse(http.forms.get(0).containsKey("client_secret"));
        assertNotNull(http.forms.get(0).get("code_verifier"));
        assertEquals("Bearer token", http.headers.get(1).get("Authorization"));
    }

    @Test
    void oauthRejectsForeignTenantMissingSubjectAndAuthorizationFailure() {
        for (String body :
                List.of(
                        "{\"profile\":{\"id\":\"x\",\"tenant\":\"foreign\"}}",
                        "{\"profile\":{\"tenant\":\"corp-1\"}}")) {
            ScriptedTransport http = new ScriptedTransport("{\"access_token\":\"token\"}", body);
            OAuth2FederationAdapter adapter = new OAuth2FederationAdapter(http, policy());
            FederationConnectionDO c = oauth();
            var start = adapter.buildAuthorizationRedirect(c, "https://aw.test/callback", "s");
            assertThrows(
                    BizException.class,
                    () ->
                            adapter.verifyCallback(
                                    c,
                                    new FederationCallbackContext(
                                            "https://aw.test/callback", Map.of("code", "c")),
                                    start.stateAttributes()));
        }
        assertThrows(
                BizException.class,
                () ->
                        new OAuth2FederationAdapter(new ScriptedTransport(), policy())
                                .verifyCallback(
                                        oauth(),
                                        new FederationCallbackContext(
                                                "https://aw.test/callback",
                                                Map.of("error", "denied")),
                                        Map.of()));
    }

    @Test
    void casBindsValidationToExactServiceAndRejectsXmlExternalEntities() {
        String xml =
                "<cas:serviceResponse"
                    + " xmlns:cas=\"http://www.yale.edu/tp/cas\"><cas:authenticationSuccess><cas:user>immutable-id</cas:user></cas:authenticationSuccess></cas:serviceResponse>";
        ScriptedTransport http = new ScriptedTransport(xml);
        FederationConnectionDO c = new FederationConnectionDO();
        c.setId(8L);
        c.setIssuer("cas-org");
        c.setOidcAuthorizeUrl("https://idp.test/login");
        c.setOidcTokenUrl("https://idp.test/p3/serviceValidate");
        FederationStateStore state = org.mockito.Mockito.mock(FederationStateStore.class);
        org.mockito.Mockito.when(
                        state.claimAssertion(
                                org.mockito.ArgumentMatchers.any(),
                                org.mockito.ArgumentMatchers.any(),
                                org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(true, false);
        CasFederationAdapter adapter = new CasFederationAdapter(http, policy(), state);
        AuthorizationRedirect start =
                adapter.buildAuthorizationRedirect(c, "https://aw.test/callback", "state-1");
        assertTrue(start.url().contains("state%3Dstate-1"));
        var context =
                new FederationCallbackContext("https://aw.test/callback", Map.of("ticket", "ST-1"));
        ExternalIdentity identity =
                adapter.verifyCallback(c, context, Map.of("requestId", "state-1"));
        assertEquals("immutable-id", identity.subject());
        assertTrue(
                http.urls
                        .get(0)
                        .contains("service=https%3A%2F%2Faw.test%2Fcallback%3Fstate%3Dstate-1"));
        assertThrows(
                BizException.class,
                () -> adapter.verifyCallback(c, context, Map.of("requestId", "state-1")));
        String hostile =
                "<!DOCTYPE x [<!ENTITY e SYSTEM 'file:///etc/passwd'>]><cas:serviceResponse"
                    + " xmlns:cas='http://www.yale.edu/tp/cas'><cas:authenticationSuccess><cas:user>&e;</cas:user></cas:authenticationSuccess></cas:serviceResponse>";
        FederationStateStore fresh = org.mockito.Mockito.mock(FederationStateStore.class);
        org.mockito.Mockito.when(
                        fresh.claimAssertion(
                                org.mockito.ArgumentMatchers.any(),
                                org.mockito.ArgumentMatchers.any(),
                                org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(true);
        assertThrows(
                BizException.class,
                () ->
                        new CasFederationAdapter(new ScriptedTransport(hostile), policy(), fresh)
                                .verifyCallback(c, context, Map.of("requestId", "state-1")));
    }

    static FederationEndpointPolicy policy() {
        FederationProperties p = new FederationProperties();
        p.setAllowedEndpointHosts(List.of("idp.test"));
        return new FederationEndpointPolicy(p);
    }

    static FederationConnectionDO oauth() {
        FederationConnectionDO c = new FederationConnectionDO();
        c.setId(7L);
        c.setProtocol("OAUTH2");
        c.setIssuer("corp-1");
        c.setClientId("client");
        c.setClientSecret("secret");
        c.setOidcAuthorizeUrl("https://idp.test/authorize");
        c.setOidcTokenUrl("https://idp.test/token");
        c.setSubjectClaim("profile.id");
        c.setNameClaim("profile.name");
        c.setProtocolConfig(
                JSON.toJSONString(
                        Map.of(
                                "userInfoUrl",
                                "https://idp.test/user",
                                "tenantClaim",
                                "profile.tenant",
                                "clientAuthentication",
                                "client_secret_basic")));
        return c;
    }

    static class ScriptedTransport implements FederationHttpTransport {
        final Deque<String> responses = new ArrayDeque<>();
        final List<String> urls = new ArrayList<>();
        final List<Map<String, String>> headers = new ArrayList<>();
        final List<Map<String, String>> forms = new ArrayList<>();

        ScriptedTransport(String... values) {
            responses.addAll(List.of(values));
        }

        public String get(String url, Map<String, String> h) throws IOException {
            urls.add(url);
            headers.add(h);
            return responses.removeFirst();
        }

        public String postForm(String url, Map<String, String> form, Map<String, String> h)
                throws IOException {
            forms.add(form);
            return get(url, h);
        }

        public String postJson(String url, Map<String, ?> body, Map<String, String> h)
                throws IOException {
            return get(url, h);
        }
    }
}
