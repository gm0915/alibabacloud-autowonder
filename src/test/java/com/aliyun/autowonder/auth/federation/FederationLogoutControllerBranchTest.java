package com.aliyun.autowonder.auth.federation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.branding.PlatformBrandingService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.redis.RedisManager;

import io.jsonwebtoken.Claims;

import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

class FederationLogoutControllerBranchTest {

    @Test
    void logoutRequiresBearerTokenAndHandlesLocalOnlySessions() {
        Fixture f = new Fixture();
        assertThrows(
                BizException.class, () -> f.controller.logout("Basic abc"));

        Map<String, String> localOnly = Map.of("userId", "9", "localSessionId", "local-9");
        when(f.links.requireSession("s1")).thenReturn(localOnly);
        Map<String, String> response = f.controller.logout("Bearer s1").getData();
        assertEquals("/login", response.get("redirectUrl"));
        assertEquals("local_only", response.get("remoteLogoutStatus"));
        verify(f.links).revokeLocal(localOnly);

        Map<String, String> noLocal = Map.of("providerId", "7");
        when(f.links.requireSession("s2")).thenReturn(noLocal);
        when(f.registry.requireEnabledConnectionState(7L)).thenReturn(new FederationConnectionDO());
        when(f.registry.requireConnection(7L)).thenReturn(connection("OIDC", 1, "{}"));
        Map<String, String> second = f.controller.logout("Bearer s2").getData();
        assertEquals("local_only", second.get("remoteLogoutStatus"));
    }

    @Test
    void logoutFailedLookupOrDisabledConnectionIsUnavailableLocally() {
        Fixture f = new Fixture();
        when(f.links.requireSession("s1")).thenReturn(Map.of("providerId", "7", "userId", "9"));
        when(f.registry.requireEnabledConnectionState(7L))
                .thenThrow(new BizException(ErrorCode.FEDERATION_CONNECTION_NOT_FOUND));
        Map<String, String> unavailable = f.controller.logout("Bearer s1").getData();
        assertEquals("unavailable", unavailable.get("remoteLogoutStatus"));
        assertNotNull(unavailable.get("remoteLogoutMessage"));

        Fixture disabled = new Fixture();
        when(disabled.links.requireSession("s1")).thenReturn(Map.of("providerId", "7"));
        when(disabled.registry.requireEnabledConnectionState(7L)).thenReturn(new FederationConnectionDO());
        when(disabled.registry.requireConnection(7L)).thenReturn(connection("OIDC", 0, "{}"));
        assertEquals("unavailable", disabled.controller.logout("Bearer s1").getData().get("remoteLogoutStatus"));
    }

    @Test
    void oidcLogoutWithoutEndSessionUrlIsLocalOnlyAndInvalidEndpointIsUnavailable() {
        Fixture none = new Fixture();
        stubLogoutConnection(none, connection("OIDC", 1, "{}"));
        assertEquals("local_only", none.controller.logout("Bearer s1").getData().get("remoteLogoutStatus"));

        Fixture invalid = new Fixture();
        stubLogoutConnection(invalid, connection("OIDC", 1, "{\"oidcEndSessionUrl\":\"http://idp.test/exit\"}"));
        assertEquals("unavailable", invalid.controller.logout("Bearer s1").getData().get("remoteLogoutStatus"));
    }

    @Test
    void oidcLogoutBuildsEndSessionRedirectAndPersistsState() {
        Fixture f = new Fixture();
        FederationConnectionDO connection =
                connection(
                        "OIDC",
                        1,
                        "{\"oidcEndSessionUrl\":\"https://idp.test/end\"}");
        connection.setClientId("client-1");
        stubLogoutConnection(f, connection);
        when(f.links.idTokenHint(any())).thenReturn("hint-1");

        Map<String, String> response = f.controller.logout("Bearer s1").getData();

        assertEquals("requested", response.get("remoteLogoutStatus"));
        String url = response.get("redirectUrl");
        assertTrue(url.startsWith("https://idp.test/end?"));
        assertTrue(url.contains("id_token_hint=hint-1"));
        assertTrue(url.contains("client_id=client-1"));
        assertTrue(url.contains("post_logout_redirect_uri=https%3A%2F%2Faw.test%2Fapi%2Fauth%2Fsso%2F7%2Flogout%2Fcallback"));
        verify(f.states).saveLoginState(anyString(), any(FederationLoginState.class), eq(600));
    }

    @Test
    void samlLogoutSupportsPostAndRedirectAndFallsBackToLocalOnly() {
        Fixture post = new Fixture();
        FederationConnectionDO postConnection =
                connection("SAML2", 1, "{\"samlSloUrl\":\"https://idp.test/slo\"}");
        stubLogoutConnection(post, postConnection);
        when(post.saml.request(eq(postConnection), anyMap(), anyString(), eq("https://idp.test/slo")))
                .thenReturn("payload-1");
        Map<String, String> postResponse = post.controller.logout("Bearer s1").getData();
        assertEquals("requested", postResponse.get("remoteLogoutStatus"));
        assertTrue(postResponse.get("redirectUrl").startsWith("/api/auth/sso/logout/form?ticket="));
        verify(post.redis).set(anyString(), any(), eq(120));

        Fixture redirect = new Fixture();
        FederationConnectionDO redirectConnection =
                connection(
                        "SAML2",
                        1,
                        "{\"samlSloUrl\":\"https://idp.test/slo\",\"samlSloBinding\":\"HTTP-Redirect\"}");
        stubLogoutConnection(redirect, redirectConnection);
        when(redirect.saml.redirectRequest(
                        eq(redirectConnection), anyMap(), anyString(), eq("https://idp.test/slo"), anyString()))
                .thenReturn("https://idp.test/slo?SAMLRequest=x");
        Map<String, String> redirectResponse = redirect.controller.logout("Bearer s1").getData();
        assertEquals("https://idp.test/slo?SAMLRequest=x", redirectResponse.get("redirectUrl"));

        Fixture missing = new Fixture();
        stubLogoutConnection(missing, connection("SAML2", 1, "{}"));
        assertEquals("local_only", missing.controller.logout("Bearer s1").getData().get("remoteLogoutStatus"));

        Fixture other = new Fixture();
        stubLogoutConnection(other, connection("LDAP", 1, "{}"));
        assertEquals("local_only", other.controller.logout("Bearer s1").getData().get("remoteLogoutStatus"));
    }

    @Test
    void oidcCallbackRequiresAValidLogoutState() {
        Fixture f = new Fixture();
        assertThrows(BizException.class, () -> f.controller.oidcCallback(7L, "missing"));

        when(f.states.consumeLoginState("bad-purpose"))
                .thenReturn(state(FederationLoginState.Purpose.LOGIN, 7L));
        assertThrows(BizException.class, () -> f.controller.oidcCallback(7L, "bad-purpose"));

        when(f.states.consumeLoginState("wrong-provider"))
                .thenReturn(state(FederationLoginState.Purpose.LOGOUT, 8L));
        assertThrows(BizException.class, () -> f.controller.oidcCallback(7L, "wrong-provider"));

        when(f.states.consumeLoginState("good"))
                .thenReturn(state(FederationLoginState.Purpose.LOGOUT, 7L));
        ResponseEntity<Void> response = f.controller.oidcCallback(7L, "good");
        assertEquals(303, response.getStatusCodeValue());
        assertEquals("/login?local=1", response.getHeaders().getLocation().toString());
    }

    @Test
    void backChannelLogoutValidatesProtocolReplayAndRevokesBySidOrSubject() {
        Fixture f = new Fixture();
        when(f.registry.requireConnection(7L)).thenReturn(connection("SAML2", 1, "{}"));
        assertThrows(BizException.class, () -> f.controller.backChannel(7L, "token"));

        FederationConnectionDO connection = connection("OIDC", 1, "{}");
        when(f.registry.requireConnection(7L)).thenReturn(connection);
        Claims claims = mock(Claims.class);
        when(claims.getId()).thenReturn("logout-1");
        when(claims.get("sid", String.class)).thenReturn("sid-1");
        when(f.oidc.verifyLogoutToken(connection, "token")).thenReturn(claims);
        when(f.states.claimAssertion(7L, "logout:logout-1", 600)).thenReturn(false);

        ResponseEntity<Void> replayed = f.controller.backChannel(7L, "token");
        assertEquals(200, replayed.getStatusCodeValue());
        verify(f.links, never()).revoke(anyLong(), anyString(), anyString());

        when(f.states.claimAssertion(7L, "logout:logout-1", 600)).thenReturn(true);
        f.controller.backChannel(7L, "token");
        verify(f.links).revoke(7L, "sid", "sid-1");

        when(claims.get("sid", String.class)).thenReturn(null);
        when(claims.getSubject()).thenReturn("subject-1");
        when(claims.getIssuedAt()).thenReturn(new Date(1000L));
        f.controller.backChannel(7L, "token");
        verify(f.links).revoke(7L, "sub", "subject-1", 1000L);
    }

    @Test
    void samlPostLogoutRejectsProtocolAndMessageShapeMismatches() {
        Fixture f = new Fixture();
        when(f.registry.requireConnection(7L)).thenReturn(connection("OIDC", 1, "{}"));
        assertThrows(BizException.class, () -> f.controller.samlLogout(7L, Map.of()));

        when(f.registry.requireConnection(7L)).thenReturn(connection("SAML2", 1, "{}"));
        assertThrows(BizException.class, () -> f.controller.samlLogout(7L, Map.of()));
        assertThrows(
                BizException.class,
                () ->
                        f.controller.samlLogout(
                                7L, Map.of("SAMLRequest", "a", "SAMLResponse", "b")));
    }

    @Test
    void samlPostLogoutHandlesRequestsRevokingBySubOrSidAndPostForm() {
        Fixture f = new Fixture();
        FederationConnectionDO connection =
                connection("SAML2", 1, "{\"samlSloUrl\":\"https://idp.test/slo\"}");
        when(f.registry.requireConnection(7L)).thenReturn(connection);
        var message =
                new SamlLogoutProtocol.Message(
                        "msg-1", null, "alice", List.of(), false, 111L);
        when(f.saml.verify(eq(connection), eq("req-1"), anyString())).thenReturn(message);
        when(f.saml.response(eq(connection), eq("msg-1"), anyString(), eq("https://idp.test/slo")))
                .thenReturn("response-payload");

        ResponseEntity<String> response =
                f.controller.samlLogout(7L, Map.of("SAMLRequest", "req-1"));

        assertEquals(200, response.getStatusCodeValue());
        assertTrue(response.getBody().contains("response-payload"));
        verify(f.links).revoke(7L, "sub", "alice", 111L);

        Fixture f2 = new Fixture();
        when(f2.registry.requireConnection(7L)).thenReturn(connection);
        var withSid =
                new SamlLogoutProtocol.Message(
                        "msg-2", null, "alice", List.of("idx-1", "idx-2"), false, 222L);
        when(f2.saml.verify(eq(connection), eq("req-2"), anyString())).thenReturn(withSid);
        when(f2.saml.response(eq(connection), eq("msg-2"), anyString(), eq("https://idp.test/slo")))
                .thenReturn("payload-2");
        f2.controller.samlLogout(7L, Map.of("SAMLRequest", "req-2"));
        verify(f2.links).revoke(7L, "sid", "idx-1");
        verify(f2.links).revoke(7L, "sid", "idx-2");
    }

    @Test
    void samlPostLogoutRejectsMissingNameIdAndHandlesRedirectResponse() {
        Fixture f = new Fixture();
        FederationConnectionDO connection =
                connection("SAML2", 1, "{\"samlSloUrl\":\"https://idp.test/slo\"}");
        when(f.registry.requireConnection(7L)).thenReturn(connection);
        when(f.saml.verify(eq(connection), eq("req-1"), anyString()))
                .thenReturn(
                        new SamlLogoutProtocol.Message(
                                "msg-1", null, "  ", List.of(), false, 111L));
        assertThrows(
                BizException.class,
                () -> f.controller.samlLogout(7L, Map.of("SAMLRequest", "req-1")));

        Fixture f2 = new Fixture();
        FederationConnectionDO redirectConnection =
                connection(
                        "SAML2",
                        1,
                        "{\"samlSloResponseUrl\":\"https://idp.test/slo-response\","
                                + "\"samlSloBinding\":\"HTTP-Redirect\"}");
        when(f2.registry.requireConnection(7L)).thenReturn(redirectConnection);
        when(f2.saml.verify(eq(redirectConnection), eq("req-2"), anyString()))
                .thenReturn(
                        new SamlLogoutProtocol.Message(
                                "msg-2", null, "alice", List.of(), false, 111L));
        when(f2.saml.redirectResponse(
                        eq(redirectConnection), eq("msg-2"), anyString(),
                        eq("https://idp.test/slo-response"), any()))
                .thenReturn("https://idp.test/slo-response?SAMLResponse=x");
        ResponseEntity<String> response =
                f2.controller.samlLogout(7L, Map.of("SAMLRequest", "req-2", "RelayState", "relay-1"));
        assertEquals(303, response.getStatusCodeValue());
        assertEquals(
                "https://idp.test/slo-response?SAMLResponse=x",
                response.getHeaders().getLocation().toString());
    }

    @Test
    void samlPostLogoutResponseRequiresMatchingStateAndReturnsLocalExit() {
        Fixture f = new Fixture();
        FederationConnectionDO connection =
                connection("SAML2", 1, "{\"samlSloUrl\":\"https://idp.test/slo\"}");
        when(f.registry.requireConnection(7L)).thenReturn(connection);
        when(f.saml.verify(eq(connection), eq("resp-1"), anyString()))
                .thenReturn(
                        new SamlLogoutProtocol.Message(
                                "msg-1", "other-request", null, List.of(), true, 111L));

        when(f.states.consumeLoginState("relay-1"))
                .thenReturn(state(FederationLoginState.Purpose.LOGOUT, 7L));
        FederationLoginState matching = state(FederationLoginState.Purpose.LOGOUT, 7L);
        matching.setRequestId("req-match");
        when(f.saml.verify(eq(connection), eq("resp-2"), anyString()))
                .thenReturn(
                        new SamlLogoutProtocol.Message(
                                "msg-2", "req-match", null, List.of(), true, 111L));
        when(f.states.consumeLoginState("relay-2")).thenReturn(matching);

        assertThrows(
                BizException.class,
                () ->
                        f.controller.samlLogout(
                                7L, Map.of("SAMLResponse", "resp-1", "RelayState", "relay-1")));

        ResponseEntity<String> ok =
                f.controller.samlLogout(
                        7L, Map.of("SAMLResponse", "resp-2", "RelayState", "relay-2"));
        assertEquals(303, ok.getStatusCodeValue());
        assertEquals("/login?local=1", ok.getHeaders().getLocation().toString());
    }

    @Test
    void bothSamlBindingsKeepRelayStateInsideOneDoubleQuotedInput() {
        Fixture f = new Fixture();
        var connection = connection("SAML2", 1, "{\"samlSloUrl\":\"https://idp.test/slo\"}");
        when(f.registry.requireConnection(7L)).thenReturn(connection);
        var message = new SamlLogoutProtocol.Message("msg", null, "alice", List.of(), false, 111L);
        String relay = "a\"'&<tag> +中&quot;";
        String query = "SAMLRequest=abc&RelayState=" + URLEncoder.encode(relay, StandardCharsets.UTF_8)
                + "&SigAlg=sigalg&Signature=sig";
        var request = new MockHttpServletRequest();
        request.setQueryString(query);
        when(f.saml.verify(eq(connection), eq("abc"), anyString())).thenReturn(message);
        when(f.saml.verifyRedirect(eq(connection), eq(query), anyString())).thenReturn(message);
        when(f.saml.response(eq(connection), eq("msg"), anyString(), eq("https://idp.test/slo")))
                .thenReturn("payload");

        for (var response : List.of(
                f.controller.samlLogout(7L, Map.of("SAMLRequest", "abc", "RelayState", relay)),
                f.controller.samlRedirectLogout(7L, request))) {
            String page = response.getBody();
            assertTrue(page.contains("name=\"RelayState\" value=\"a&quot;'&amp;&lt;tag&gt; +中&amp;quot;\">"));
            assertFalse(page.contains(relay));
            assertEquals(page.indexOf("<script"), page.lastIndexOf("<script"));
            String csp = response.getHeaders().getFirst("Content-Security-Policy");
            String nonce = csp.split("script-src 'nonce-")[1].split("'")[0];
            assertTrue(page.contains("<script nonce=\"" + nonce + "\">document.forms[0].submit()</script>"));
            assertTrue(csp.contains("form-action https:; base-uri 'none'; frame-ancestors 'none'"));
            assertEquals("no-store", response.getHeaders().getCacheControl());
        }
    }

    @Test
    void samlRedirectLogoutValidatesProtocolAndHandlesRequest() {
        Fixture f = new Fixture();
        when(f.registry.requireConnection(7L)).thenReturn(connection("OIDC", 1, "{}"));
        MockHttpServletRequest request = new MockHttpServletRequest();
        String signedQuery =
                "SAMLRequest=abc&SigAlg=sigalg&Signature=sig";
        request.setQueryString(signedQuery);
        assertThrows(BizException.class, () -> f.controller.samlRedirectLogout(7L, request));

        Fixture f2 = new Fixture();
        FederationConnectionDO connection =
                connection("SAML2", 1, "{\"samlSloUrl\":\"https://idp.test/slo\"}");
        when(f2.registry.requireConnection(7L)).thenReturn(connection);
        when(f2.saml.verifyRedirect(eq(connection), eq(signedQuery), anyString()))
                .thenReturn(
                        new SamlLogoutProtocol.Message(
                                "msg-1", null, "alice", List.of(), false, 111L));
        when(f2.saml.response(eq(connection), eq("msg-1"), anyString(), eq("https://idp.test/slo")))
                .thenReturn("payload");
        ResponseEntity<String> response = f2.controller.samlRedirectLogout(7L, request);
        assertEquals(200, response.getStatusCodeValue());
        verify(f2.links).revoke(7L, "sub", "alice", 111L);
    }

    @Test
    void casLogoutValidatesProtocolSenderXmlAndSessionIndex() {
        Fixture f = new Fixture();
        when(f.registry.requireConnection(7L)).thenReturn(connection("OIDC", 1, "{}"));
        MockHttpServletRequest secure = new MockHttpServletRequest();
        secure.setSecure(true);
        secure.setRemoteAddr("10.0.0.1");
        assertThrows(BizException.class, () -> f.controller.casLogout(7L, xml("idx-1"), secure));

        FederationConnectionDO connection =
                connection("CAS", 1, "{\"casSloAllowedAddresses\":\"10.0.0.1, 10.0.0.2\"}");
        when(f.registry.requireConnection(7L)).thenReturn(connection);

        MockHttpServletRequest insecure = new MockHttpServletRequest();
        insecure.setSecure(false);
        insecure.setRemoteAddr("10.0.0.1");
        assertThrows(BizException.class, () -> f.controller.casLogout(7L, xml("idx-1"), insecure));

        MockHttpServletRequest untrusted = new MockHttpServletRequest();
        untrusted.setSecure(true);
        untrusted.setRemoteAddr("10.9.9.9");
        assertThrows(BizException.class, () -> f.controller.casLogout(7L, xml("idx-1"), untrusted));

        assertThrows(
                BizException.class,
                () ->
                        f.controller.casLogout(
                                7L,
                                "<cas:Other xmlns:cas='urn:oasis:names:tc:SAML:2.0:protocol'/>",
                                secure));
        assertThrows(
                BizException.class,
                () ->
                        f.controller.casLogout(
                                7L,
                                "<samlp:LogoutRequest xmlns:samlp='urn:oasis:names:tc:SAML:2.0:protocol' ID='id-0'/>",
                                secure));
        assertThrows(BizException.class, () -> f.controller.casLogout(7L, "not-xml", secure));

        when(f.states.claimAssertion(7L, "cas-logout:id-1", 600)).thenReturn(false);
        ResponseEntity<Void> skipped = f.controller.casLogout(7L, xml("idx-1"), secure);
        assertEquals(200, skipped.getStatusCodeValue());
        verify(f.links, never()).revoke(anyLong(), anyString(), anyString());

        when(f.states.claimAssertion(7L, "cas-logout:id-1", 600)).thenReturn(true);
        f.controller.casLogout(7L, xml("idx-1"), secure);
        verify(f.links).revoke(7L, "sid", "idx-1");
    }

    @Test
    void logoutFormRejectsExpiredTicketAndRendersEscapedForm() {
        Fixture f = new Fixture();
        when(f.redis.getAndDelete("federation:logout-form:gone")).thenReturn(null);
        assertThrows(BizException.class, () -> f.controller.logoutForm("gone"));

        Map<String, String> data = new HashMap<>();
        data.put("destination", "https://idp.test/slo?a=1&b=2");
        data.put("field", "SAMLResponse");
        data.put("payload", "<tag attr=\"v\">");
        data.put("relay", "relay<&>");
        data.put("browser", "browser-hash");
        when(f.redis.getAndDelete("federation:logout-form:ok")).thenReturn(data);

        ResponseEntity<String> response = f.controller.logoutForm("ok");
        assertEquals(200, response.getStatusCodeValue());
        assertTrue(response.getBody().contains("action=\"https://idp.test/slo?a=1&amp;b=2\""));
        assertTrue(response.getBody().contains("value=\"&lt;tag attr=&quot;v&quot;&gt;\""));
        assertTrue(response.getBody().contains("name=\"RelayState\" value=\"relay&lt;&amp;&gt;\""));
        assertTrue(response.getHeaders().getFirst("Content-Security-Policy").startsWith("default-src 'none'"));
    }

    private static String xml(String index) {
        return "<samlp:LogoutRequest xmlns:samlp='urn:oasis:names:tc:SAML:2.0:protocol' ID='id-1'>"
                + "<samlp:SessionIndex>"
                + index
                + "</samlp:SessionIndex></samlp:LogoutRequest>";
    }

    private static FederationLoginState state(
            FederationLoginState.Purpose purpose, Long providerId) {
        FederationLoginState state = new FederationLoginState();
        state.setPurpose(purpose);
        state.setProviderId(providerId);
        state.setRequestId("req-1");
        return state;
    }

    private static FederationConnectionDO connection(
            String protocol, int enabled, String protocolConfig) {
        FederationConnectionDO c = new FederationConnectionDO();
        c.setId(7L);
        c.setProtocol(protocol);
        c.setEnabled(enabled);
        c.setProtocolConfig(protocolConfig);
        c.setClientId("client-1");
        return c;
    }

    private static void stubLogoutConnection(Fixture f, FederationConnectionDO connection) {
        when(f.links.requireSession("s1"))
                .thenReturn(
                        Map.of(
                                "providerId",
                                "7",
                                "userId",
                                "9",
                                "localSessionId",
                                "local-9",
                                "upstreamSubject",
                                "alice",
                                "sessionIndex",
                                "sid-1"));
        when(f.registry.requireEnabledConnectionState(7L)).thenReturn(connection);
        when(f.registry.requireConnection(7L)).thenReturn(connection);
    }

    private static final class Fixture {
        final FederationRegistryService registry = mock(FederationRegistryService.class);
        final FederationSessionLinkService links = mock(FederationSessionLinkService.class);
        final FederationStateStore states = mock(FederationStateStore.class);
        final OidcFederationAdapter oidc = mock(OidcFederationAdapter.class);
        final SamlLogoutProtocol saml = mock(SamlLogoutProtocol.class);
        final RedisManager redis = mock(RedisManager.class);
        final PlatformBrandingService branding = mock(PlatformBrandingService.class);
        final FederationLogoutController controller;

        Fixture() {
            when(branding.effectivePublicBaseUrl()).thenReturn("https://aw.test");
            FederationProperties properties = new FederationProperties();
            properties.setAllowedEndpointHosts(List.of("idp.test"));
            controller =
                    new FederationLogoutController(
                            registry,
                            links,
                            states,
                            oidc,
                            saml,
                            redis,
                            branding,
                            new FederationEndpointPolicy(properties));
        }
    }
}
