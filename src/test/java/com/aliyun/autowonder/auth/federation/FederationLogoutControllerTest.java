package com.aliyun.autowonder.auth.federation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.branding.PlatformBrandingService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.redis.RedisManager;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

class FederationLogoutControllerTest {
    @Test
    void deletedProviderStillRevokesItsLocalSessionAndReturnsALocalExit() {
        var registry = mock(FederationRegistryService.class);
        when(registry.requireConnection(7L))
                .thenThrow(new BizException(ErrorCode.FEDERATION_CONNECTION_NOT_FOUND));
        var links = mock(FederationSessionLinkService.class);
        var session = Map.of("providerId", "7", "userId", "9", "localSessionId", "local-9");
        when(links.requireSession("signed-session")).thenReturn(session);
        var response = controller(registry, links).logout("Bearer signed-session").getData();
        assertEquals("/login", response.get("redirectUrl"));
        assertEquals("unavailable", response.get("remoteLogoutStatus"));
        verify(links).revokeLocal(session);
    }

    @Test
    void missingSamlSigningKeyNeverPreventsPreciseLocalLogout() {
        var registry = mock(FederationRegistryService.class);
        var connection = new FederationConnectionDO();
        connection.setId(7L);
        connection.setProtocol("SAML2");
        connection.setEnabled(1);
        connection.setProtocolConfig("{\"samlSloUrl\":\"https://idp.test/slo\"}");
        when(registry.requireConnection(7L)).thenReturn(connection);
        var links = mock(FederationSessionLinkService.class);
        var session =
                Map.of(
                        "providerId",
                        "7",
                        "userId",
                        "9",
                        "localSessionId",
                        "local-9",
                        "upstreamSubject",
                        "member");
        when(links.requireSession("signed-session")).thenReturn(session);
        var response = controller(registry, links).logout("Bearer signed-session").getData();
        assertEquals("/login", response.get("redirectUrl"));
        assertEquals("unavailable", response.get("remoteLogoutStatus"));
        assertNotNull(response.get("remoteLogoutMessage"));
        verify(links).revokeLocal(session);
    }

    @Test
    void disabledOrInvalidRemoteEndpointCannotRetainTheLocalSessionOrLeakARedirect() {
        for (boolean disabled : List.of(true, false)) {
            var registry = mock(FederationRegistryService.class);
            var connection = new FederationConnectionDO();
            connection.setId(7L);
            connection.setProtocol("OIDC");
            connection.setEnabled(disabled ? 0 : 1);
            connection.setProtocolConfig("{\"oidcEndSessionUrl\":\"http://untrusted.test/exit\"}");
            when(registry.requireConnection(7L)).thenReturn(connection);
            var links = mock(FederationSessionLinkService.class);
            var session = Map.of("providerId", "7", "userId", "9", "localSessionId", "local-9");
            when(links.requireSession("signed-session")).thenReturn(session);
            var response = controller(registry, links).logout("Bearer signed-session").getData();
            assertEquals("/login", response.get("redirectUrl"));
            assertEquals("unavailable", response.get("remoteLogoutStatus"));
            verify(links).revokeLocal(session);
        }
    }

    @Test
    void
            idpInitiatedRedirectRevokesTheMatchingSessionAndReturnsASignedResponseOnlyToConfiguredResponseLocation()
                    throws Exception {
        var fixture = SamlRedirectBindingTest.fixture();
        var registry = mock(FederationRegistryService.class);
        when(registry.requireConnection(7L)).thenReturn(fixture.connection());
        var links = mock(FederationSessionLinkService.class);
        var states = mock(FederationStateStore.class);
        var properties = new FederationProperties();
        var branding = mock(PlatformBrandingService.class);
        when(branding.effectivePublicBaseUrl()).thenReturn("https://aw.test");
        properties.setAllowedEndpointHosts(List.of("idp.test"));
        var controller =
                new FederationLogoutController(
                        registry,
                        links,
                        states,
                        mock(OidcFederationAdapter.class),
                        fixture.protocol(),
                        mock(RedisManager.class),
                        branding,
                        new FederationEndpointPolicy(properties));
        var request = new org.springframework.mock.web.MockHttpServletRequest();
        request.setQueryString(
                SamlRedirectBindingTest.externalRequest(
                        "_idp-init",
                        "https://aw.test/api/auth/sso/7/logout/saml",
                        "https://evil.test"));
        var response = controller.samlRedirectLogout(7L, request);
        assertEquals(303, response.getStatusCodeValue());
        assertEquals("idp.test", response.getHeaders().getLocation().getHost());
        assertEquals("/slo-response", response.getHeaders().getLocation().getPath());
        String raw = response.getHeaders().getLocation().getRawQuery();
        assertTrue(raw.contains("SAMLResponse="));
        assertTrue(raw.contains("Signature="));
        assertEquals("https://evil.test", SamlRedirectBinding.relayState(raw));
        verify(links).revoke(7L, "sid", "idp-session");
    }

    @Test
    void spInitiatedRedirectCorrelatesTheSignedResponseAndReturnsToAnExplicitlyLoggedOutLogin()
            throws Exception {
        var fixture = SamlRedirectBindingTest.fixture();
        var registry = mock(FederationRegistryService.class);
        when(registry.requireConnection(7L)).thenReturn(fixture.connection());
        var links = mock(FederationSessionLinkService.class);
        var session =
                Map.of(
                        "providerId",
                        "7",
                        "userId",
                        "9",
                        "localSessionId",
                        "local-9",
                        "upstreamSubject",
                        "member-7",
                        "sessionIndex",
                        "idp-session");
        when(links.requireSession("signed-session")).thenReturn(session);
        var states = mock(FederationStateStore.class);
        var properties = new FederationProperties();
        properties.setAllowedEndpointHosts(List.of("idp.test"));
        var branding = mock(PlatformBrandingService.class);
        when(branding.effectivePublicBaseUrl()).thenReturn("https://aw.test");
        var controller =
                new FederationLogoutController(
                        registry,
                        links,
                        states,
                        mock(OidcFederationAdapter.class),
                        fixture.protocol(),
                        mock(RedisManager.class),
                        branding,
                        new FederationEndpointPolicy(properties));
        var started = controller.logout("Bearer signed-session").getData();
        assertEquals("requested", started.get("remoteLogoutStatus"));
        var token = org.mockito.ArgumentCaptor.forClass(String.class);
        var saved = org.mockito.ArgumentCaptor.forClass(FederationLoginState.class);
        verify(states)
                .saveLoginState(
                        token.capture(), saved.capture(), org.mockito.ArgumentMatchers.eq(600));
        when(states.consumeLoginState(token.getValue()))
                .thenReturn(saved.getValue(), (FederationLoginState) null);
        var request = new org.springframework.mock.web.MockHttpServletRequest();
        request.setQueryString(
                SamlRedirectBindingTest.externalResponse(
                        "_response-1",
                        saved.getValue().getRequestId(),
                        "https://aw.test/api/auth/sso/7/logout/saml",
                        token.getValue()));
        var completed = controller.samlRedirectLogout(7L, request);
        assertEquals("/login?local=1", completed.getHeaders().getLocation().toString());
        assertThrows(BizException.class, () -> controller.samlRedirectLogout(7L, request));
        verify(links).revokeLocal(session);
    }

    private static FederationLogoutController controller(
            FederationRegistryService registry, FederationSessionLinkService links) {
        var properties = new FederationProperties();
        properties.setAllowedEndpointHosts(List.of("idp.test"));
        var states = mock(FederationStateStore.class);
        var branding = mock(PlatformBrandingService.class);
        when(branding.effectivePublicBaseUrl()).thenReturn("https://aw.test");
        var saml =
                new SamlLogoutProtocol(
                        new Saml2FederationAdapter(states, properties), properties, states);
        return new FederationLogoutController(
                registry,
                links,
                states,
                mock(OidcFederationAdapter.class),
                saml,
                mock(RedisManager.class),
                branding,
                new FederationEndpointPolicy(properties));
    }
}
