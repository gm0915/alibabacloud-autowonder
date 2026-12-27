package com.aliyun.autowonder.auth.federation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.common.error.BizException;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

class CasFederationAdapterBranchTest {

    @Test
    void buildAuthorizationRedirectRequiresValidHttpsConfigAndEncodesServiceState() {
        var connection = connection();
        var adapter = adapter(new EnterpriseAdaptersTest.ScriptedTransport(), mock(FederationStateStore.class));

        AuthorizationRedirect redirect =
                adapter.buildAuthorizationRedirect(connection, "https://aw.test/cb", "state-1");

        assertTrue(redirect.url().startsWith("https://cas.test/authorize?service="));
        assertTrue(redirect.url().contains("state%3Dstate-1"));
        assertEquals("state-1", redirect.stateAttributes().get("requestId"));

        var bad = connection();
        bad.setOidcAuthorizeUrl("http://cas.test/authorize");
        assertThrows(
                BizException.class,
                () -> adapter.buildAuthorizationRedirect(bad, "https://aw.test/cb", "s"));
        var invalid = connection();
        invalid.setProtocolConfig("{bad");
        assertThrows(
                BizException.class,
                () -> adapter.buildAuthorizationRedirect(invalid, "https://aw.test/cb", "s"));
    }

    @Test
    void verifyCallbackRejectsNonStOversizedUnclaimedAndInvalidXmlTickets() {
        var store = mock(FederationStateStore.class);
        var adapter = adapter(new EnterpriseAdaptersTest.ScriptedTransport(), store);

        assertRejected(adapter, connection(), Map.of("ticket", "INVALID"), "state-1");
        assertRejected(adapter, connection(), Map.of("ticket", "ST-" + "x".repeat(5000)), "state-1");
        assertRejected(adapter, connection(), Map.of(), "state-1");

        when(store.claimAssertion(anyLong(), anyString(), anyInt())).thenReturn(false);
        assertRejected(adapter, connection(), Map.of("ticket", "ST-1"), "state-1");

        when(store.claimAssertion(anyLong(), anyString(), anyInt())).thenReturn(true);
        assertRejected(adapter, connection(), Map.of("ticket", "ST-1"), "   ");
        assertRejected(adapter, connection(), Map.of("ticket", "ST-1"), null);
    }

    @Test
    void verifyCallbackRejectsCasFailuresWrongNamespaceAndMissingSuccess() {
        var store = mock(FederationStateStore.class);
        when(store.claimAssertion(anyLong(), anyString(), anyInt())).thenReturn(true);

        String failure =
                "<cas:serviceResponse xmlns:cas='http://www.yale.edu/tp/cas'>"
                        + "<cas:authenticationFailure code='INVALID_TICKET'>bad</cas:authenticationFailure>"
                        + "</cas:serviceResponse>";
        assertRejected(
                adapter(new EnterpriseAdaptersTest.ScriptedTransport(failure), store),
                connection(), Map.of("ticket", "ST-1"), "state-1");

        String wrongNs =
                "<serviceResponse xmlns='http://other.test'><authenticationSuccess><user>u</user>"
                        + "</authenticationSuccess></serviceResponse>";
        assertRejected(
                adapter(new EnterpriseAdaptersTest.ScriptedTransport(wrongNs), store),
                connection(), Map.of("ticket", "ST-1"), "state-1");

        String wrongRoot =
                "<cas:otherResponse xmlns:cas='http://www.yale.edu/tp/cas'/>";
        assertRejected(
                adapter(new EnterpriseAdaptersTest.ScriptedTransport(wrongRoot), store),
                connection(), Map.of("ticket", "ST-1"), "state-1");

        String notXml = "not-xml-at-all";
        assertRejected(
                adapter(new EnterpriseAdaptersTest.ScriptedTransport(notXml), store),
                connection(), Map.of("ticket", "ST-1"), "state-1");
    }

    @Test
    void verifyCallbackRejectsMissingSubjectAndMapsConfiguredFields() {
        var store = mock(FederationStateStore.class);
        when(store.claimAssertion(anyLong(), anyString(), anyInt())).thenReturn(true);

        String noUser =
                "<cas:serviceResponse xmlns:cas='http://www.yale.edu/tp/cas'>"
                        + "<cas:authenticationSuccess><cas:attributes/></cas:authenticationSuccess>"
                        + "</cas:serviceResponse>";
        assertRejected(
                adapter(new EnterpriseAdaptersTest.ScriptedTransport(noUser), store),
                connection(), Map.of("ticket", "ST-1"), "state-1");

        String twoUsers =
                "<cas:serviceResponse xmlns:cas='http://www.yale.edu/tp/cas'>"
                        + "<cas:authenticationSuccess><cas:user>a</cas:user><cas:user>b</cas:user>"
                        + "</cas:authenticationSuccess></cas:serviceResponse>";
        assertRejected(
                adapter(new EnterpriseAdaptersTest.ScriptedTransport(twoUsers), store),
                connection(), Map.of("ticket", "ST-2"), "state-1");

        String good =
                "<cas:serviceResponse xmlns:cas='http://www.yale.edu/tp/cas'>"
                        + "<cas:authenticationSuccess><cas:user>alice</cas:user>"
                        + "<cas:displayName>Alice</cas:displayName>"
                        + "<cas:mail>alice@example.com</cas:mail>"
                        + "<cas:login>alice-login</cas:login>"
                        + "</cas:authenticationSuccess></cas:serviceResponse>";
        var custom = connection();
        custom.setSubjectClaim("user");
        custom.setNameClaim("displayName");
        custom.setEmailClaim("mail");
        custom.setUsernameClaim("login");
        ExternalIdentity identity =
                adapter(new EnterpriseAdaptersTest.ScriptedTransport(good), store)
                        .verifyCallback(
                                custom,
                                new FederationCallbackContext(
                                        "https://aw.test/api/auth/sso/7/callback",
                                        Map.of("ticket", "ST-3")),
                                Map.of("requestId", "state-3"));

        assertEquals("alice", identity.subject());
        assertEquals("Alice", identity.displayName());
        assertEquals("alice@example.com", identity.email());
        assertEquals("alice-login", identity.username());
        assertEquals("ST-3", identity.sessionAttributes().get("sessionIndex"));
    }

    private static void assertRejected(
            CasFederationAdapter adapter,
            FederationConnectionDO connection,
            Map<String, String> parameters,
            String requestId) {
        assertThrows(
                BizException.class,
                () ->
                        adapter.verifyCallback(
                                connection,
                                new FederationCallbackContext(
                                        "https://aw.test/api/auth/sso/7/callback", parameters),
                                requestId == null ? Map.of() : Map.of("requestId", requestId)));
    }

    private static CasFederationAdapter adapter(
            FederationHttpTransport transport, FederationStateStore store) {
        return new CasFederationAdapter(
                transport, new FederationEndpointPolicy(properties()), store);
    }

    private static FederationProperties properties() {
        var properties = new FederationProperties();
        properties.setAllowedEndpointHosts(List.of("cas.test"));
        return properties;
    }

    private static FederationConnectionDO connection() {
        var c = new FederationConnectionDO();
        c.setId(7L);
        c.setProtocol("CAS");
        c.setIssuer("https://cas.test/issuer");
        c.setOidcAuthorizeUrl("https://cas.test/authorize");
        c.setOidcTokenUrl("https://cas.test/validate");
        c.setProtocolConfig("{}");
        return c;
    }
}
