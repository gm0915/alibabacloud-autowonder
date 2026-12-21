package com.aliyun.autowonder.auth.federation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.common.error.BizException;

import io.jsonwebtoken.JwtBuilder;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.security.KeyPair;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;

class OidcFederationAdapterBranchTest {
    private static final String AUTHORIZE_URL = "https://idp.test/authorize";
    private static final String TOKEN_URL = "https://idp.test/token";
    private static final String JWKS_URL = "https://idp.test/jwks";
    private static final String CLIENT_ID = "client-1";
    private static final String CALLBACK = "https://aw.test/api/auth/sso/9/callback";
    private static final String ISSUER = "https://idp.test";
    private static final String LOGOUT_EVENT =
            "http://schemas.openid.net/event/backchannel-logout";

    private FederationHttpTransport transport;
    private OidcJwksKeyResolver keyResolver;
    private OidcFederationAdapter adapter;
    private FederationConnectionDO connection;
    private KeyPair keyPair;

    @BeforeEach
    void setUp() throws Exception {
        keyPair = FederationTestKeys.keyPair();
        transport = mock(FederationHttpTransport.class);
        keyResolver = mock(OidcJwksKeyResolver.class);
        when(keyResolver.resolve(any(), any())).thenReturn(keyPair.getPublic());
        adapter = new OidcFederationAdapter(transport, keyResolver, new FederationProperties());
        connection = new FederationConnectionDO();
        connection.setId(9L);
        connection.setProtocol("OIDC");
        connection.setIssuer(ISSUER);
        connection.setOidcAuthorizeUrl(AUTHORIZE_URL);
        connection.setOidcTokenUrl(TOKEN_URL);
        connection.setOidcJwksUrl(JWKS_URL);
        connection.setClientId(CLIENT_ID);
        connection.setClientSecret("secret-1");
        connection.setProtocolConfig("{}");
    }

    @Test
    void strictIssuerConfigurationAppliesEndpointPolicyToRedirectAndTokenExchange()
            throws Exception {
        FederationEndpointPolicy policy = mock(FederationEndpointPolicy.class);
        adapter.setEndpointPolicy(policy);
        connection.setProtocolConfig("{\"strictIssuer\":\"true\"}");

        adapter.buildAuthorizationRedirect(connection, CALLBACK, "state-1");
        verify(policy).requireHttps(AUTHORIZE_URL);
        verify(policy).requireHttps(TOKEN_URL);
        verify(policy).requireHttps(JWKS_URL);

        stubToken(validIdToken());
        ExternalIdentity identity =
                adapter.verifyCallback(
                        connection,
                        new FederationCallbackContext(CALLBACK, Map.of("code", "code-1")),
                        state());
        assertEquals("subject-1", identity.subject());
        verify(policy, times(2)).requireHttps(TOKEN_URL);

        clearInvocations(policy);
        doThrow(new BizException(com.aliyun.autowonder.common.error.ErrorCode.FEDERATION_CONFIG_INVALID))
                .when(policy)
                .requireHttps(TOKEN_URL);
        assertThrows(
                BizException.class,
                () ->
                        adapter.verifyCallback(
                                connection,
                                new FederationCallbackContext(
                                        CALLBACK, Map.of("code", "code-1")),
                                state()));
    }

    @Test
    void strictIssuerRedirectRejectsNonHttpsJwksEndpoint() {
        FederationEndpointPolicy policy = mock(FederationEndpointPolicy.class);
        doThrow(new BizException(com.aliyun.autowonder.common.error.ErrorCode.FEDERATION_CONFIG_INVALID))
                .when(policy)
                .requireHttps(JWKS_URL);
        adapter.setEndpointPolicy(policy);
        connection.setProtocolConfig("{\"strictIssuer\":\"true\"}");
        assertThrows(
                BizException.class,
                () -> adapter.buildAuthorizationRedirect(connection, CALLBACK, "state-1"));
    }

    @Test
    void blankProviderErrorDoesNotBlockAValidCallback() throws Exception {
        stubToken(validIdToken());
        ExternalIdentity identity =
                adapter.verifyCallback(
                        connection,
                        new FederationCallbackContext(
                                CALLBACK, Map.of("error", "   ", "code", "code-1")),
                        state());
        assertEquals("subject-1", identity.subject());

        assertThrows(
                BizException.class,
                () ->
                        adapter.verifyCallback(
                                connection,
                                new FederationCallbackContext(
                                        CALLBACK, Map.of("error", "access_denied", "code", "c")),
                                state()));
    }

    @Test
    void logoutTokenRejectsNullOversizedAndMalformedTokens() {
        assertRejected(() -> adapter.verifyLogoutToken(connection, null));
        assertRejected(
                () -> adapter.verifyLogoutToken(connection, "a".repeat(65537)));
        assertRejected(() -> adapter.verifyLogoutToken(connection, "not-a-jwt"));
        assertRejected(
                () -> adapter.verifyLogoutToken(connection, "!!!.payload.signature"));
    }

    @Test
    void logoutTokenValidatesAudienceEventsAndNonceShape() {
        String sidToken = logoutToken(builder().claim("sid", "upstream-session"));
        assertEquals("upstream-session", adapter.verifyLogoutToken(connection, sidToken).get("sid"));

        String subOnly = logoutToken(builder().setSubject("subject-1"));
        assertEquals("subject-1", adapter.verifyLogoutToken(connection, subOnly).getSubject());

        String collectionAudience =
                logoutToken(
                        builder().claim("aud", List.of("other-client", CLIENT_ID))
                                .claim("sid", "sid-1"));
        assertEquals("sid-1", adapter.verifyLogoutToken(connection, collectionAudience).get("sid"));

        assertRejected(
                () ->
                        adapter.verifyLogoutToken(
                                connection,
                                logoutToken(
                                        builder()
                                                .claim("aud", List.of("other-client"))
                                                .claim("sid", "sid-1"))));

        assertRejected(
                () ->
                        adapter.verifyLogoutToken(
                                connection,
                                logoutToken(builder().claim("sid", "sid-1").claim("events", "x"))));

        assertRejected(
                () ->
                        adapter.verifyLogoutToken(
                                connection,
                                logoutToken(
                                        builder()
                                                .claim("sid", "sid-1")
                                                .claim("events", Map.of(LOGOUT_EVENT, "x")))));

        assertRejected(
                () ->
                        adapter.verifyLogoutToken(
                                connection,
                                logoutToken(
                                        builder()
                                                .claim("sid", "sid-1")
                                                .claim("events", Map.of()))));

        assertRejected(
                () ->
                        adapter.verifyLogoutToken(
                                connection,
                                logoutToken(
                                        builder()
                                                .claim("sid", "sid-1")
                                                .claim("nonce", "unexpected"))));
    }

    @Test
    void logoutTokenRequiresIdentifierAndFreshIssuedAt() {
        JwtBuilder noId =
                Jwts.builder()
                        .setHeaderParam("kid", "kid-1")
                        .setIssuer(ISSUER)
                        .setSubject("subject-1")
                        .setAudience(CLIENT_ID)
                        .setIssuedAt(new Date())
                        .claim("events", Map.of(LOGOUT_EVENT, Map.of()))
                        .claim("sid", "sid-1");
        assertRejected(() -> adapter.verifyLogoutToken(connection, logoutToken(noId)));

        JwtBuilder noSubjectOrSid =
                Jwts.builder()
                        .setHeaderParam("kid", "kid-1")
                        .setIssuer(ISSUER)
                        .setAudience(CLIENT_ID)
                        .setIssuedAt(new Date())
                        .setId(UUID.randomUUID().toString())
                        .claim("events", Map.of(LOGOUT_EVENT, Map.of()));
        assertRejected(
                () -> adapter.verifyLogoutToken(connection, logoutToken(noSubjectOrSid)));

        JwtBuilder old =
                builder()
                        .setIssuedAt(new Date(System.currentTimeMillis() - 400_000L))
                        .claim("sid", "sid-1");
        assertRejected(() -> adapter.verifyLogoutToken(connection, logoutToken(old)));
    }

    @Test
    void logoutTokenRejectsIssuerMismatchAndMissingIssuer() {
        assertRejected(
                () ->
                        adapter.verifyLogoutToken(
                                connection,
                                logoutToken(
                                        builder()
                                                .setIssuer("https://foreign.test")
                                                .claim("sid", "sid-1"))));
        assertRejected(
                () ->
                        adapter.verifyLogoutToken(
                                connection,
                                logoutToken(builder().setIssuer(null).claim("sid", "sid-1"))));
    }

    private void stubToken(String idToken) throws Exception {
        when(transport.postForm(eq(TOKEN_URL), anyMap(), anyMap()))
                .thenReturn("{\"id_token\":\"" + idToken + "\"}");
    }

    private static Map<String, String> state() {
        return Map.of(
                "nonce", "nonce-1",
                "codeVerifier", "verifier-1",
                "redirectUri", CALLBACK);
    }

    private String validIdToken() {
        return idClaims().compact();
    }

    private JwtBuilder idClaims() {
        return Jwts.builder()
                .setHeaderParam("kid", "kid-1")
                .setIssuer(ISSUER)
                .setAudience(CLIENT_ID)
                .setIssuedAt(new Date(System.currentTimeMillis() - 1000L))
                .setExpiration(new Date(System.currentTimeMillis() + 600_000L))
                .setSubject("subject-1")
                .claim("nonce", "nonce-1")
                .signWith(keyPair.getPrivate(), SignatureAlgorithm.RS256);
    }

    private JwtBuilder builder() {
        return Jwts.builder()
                .setHeaderParam("kid", "kid-1")
                .setIssuer(ISSUER)
                .setSubject("subject-1")
                .setAudience(CLIENT_ID)
                .setIssuedAt(new Date())
                .setId(UUID.randomUUID().toString())
                .claim("events", Map.of(LOGOUT_EVENT, Map.of()));
    }

    private JwtBuilder logoutBuilder() {
        return builder();
    }

    private String logoutToken(JwtBuilder builder) {
        return builder.signWith(keyPair.getPrivate(), SignatureAlgorithm.RS256).compact();
    }

    private static void assertRejected(ThrowingSupplier action) {
        assertThrows(BizException.class, action::get);
    }

    @FunctionalInterface
    private interface ThrowingSupplier {
        Object get() throws Exception;
    }
}
