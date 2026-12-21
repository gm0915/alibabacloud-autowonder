package com.aliyun.autowonder.auth.federation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.common.error.BizException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Map;

class OidcJwksKeyResolverBranchTest {
    private static final String JWKS_URL = "https://idp.test/jwks";

    private FederationHttpTransport transport;
    private FederationProperties properties;
    private OidcJwksKeyResolver resolver;
    private FederationConnectionDO connection;

    @BeforeEach
    void setUp() {
        transport = mock(FederationHttpTransport.class);
        properties = new FederationProperties();
        resolver = new OidcJwksKeyResolver(transport, properties);
        connection = new FederationConnectionDO();
        connection.setId(9L);
        connection.setOidcJwksUrl(JWKS_URL);
        connection.setProtocolConfig("{}");
    }

    @Test
    void strictIssuerEnforcesEndpointPolicyBeforeFetching() throws Exception {
        FederationEndpointPolicy policy = mock(FederationEndpointPolicy.class);
        resolver.setEndpointPolicy(policy);
        connection.setProtocolConfig("{\"strictIssuer\":\"true\"}");
        doThrow(new BizException(com.aliyun.autowonder.common.error.ErrorCode.FEDERATION_CONFIG_INVALID))
                .when(policy)
                .requireHttps(JWKS_URL);

        assertThrows(BizException.class, () -> resolver.resolve(connection, "kid-1"));
        verify(transport, never()).get(anyString(), any());

        connection.setProtocolConfig("{\"strictIssuer\":\"false\"}");
        clearInvocations(policy);
        doNothing().when(policy).requireHttps(JWKS_URL);
        when(transport.get(eq(JWKS_URL), eq(Map.of("Accept", "application/json"))))
                .thenReturn(
                        "{\"keys\":[{\"kty\":\"RSA\",\"kid\":\"kid-1\",\"n\":\""
                                + modulus()
                                + "\",\"e\":\"AQAB\"}]}");

        assertNotNull(resolver.resolve(connection, "kid-1"));
        verify(policy, never()).requireHttps(JWKS_URL);
    }

    @Test
    void skipsKeysWithWrongUseAlgorithmOrInvalidCertificate() throws Exception {
        when(transport.get(eq(JWKS_URL), eq(Map.of("Accept", "application/json"))))
                .thenReturn(
                        "{\"keys\":["
                                + "{\"kty\":\"RSA\",\"kid\":\"enc\",\"use\":\"enc\",\"n\":\""
                                + modulus()
                                + "\",\"e\":\"AQAB\"},"
                                + "{\"kty\":\"RSA\",\"kid\":\"hs\",\"alg\":\"HS256\",\"n\":\""
                                + modulus()
                                + "\",\"e\":\"AQAB\"},"
                                + "{\"kty\":\"RSA\",\"kid\":\"bad-cert\",\"x5c\":[\"!!!\"]},"
                                + "{\"kty\":\"RSA\",\"kid\":\"sig\",\"use\":\"sig\",\"alg\":\"RS256\",\"n\":\""
                                + modulus()
                                + "\",\"e\":\"AQAB\"}]}");

        assertNull(resolver.resolve(connection, "enc"));
        assertNull(resolver.resolve(connection, "hs"));
        assertNull(resolver.resolve(connection, "bad-cert"));
        assertNotNull(resolver.resolve(connection, "sig"));
    }

    @Test
    void emptyOrUnusableDocumentFailsClosed() throws Exception {
        when(transport.get(eq(JWKS_URL), eq(Map.of("Accept", "application/json"))))
                .thenReturn("{\"keys\":[{\"kty\":\"RSA\",\"kid\":\"enc\",\"use\":\"enc\"}]}");

        assertThrows(IOException.class, () -> resolver.resolve(connection, "enc"));
    }

    @Test
    void numericOrNullEntriesDoNotProduceUsableKeys() throws Exception {
        when(transport.get(eq(JWKS_URL), eq(Map.of("Accept", "application/json"))))
                .thenReturn("{\"keys\":[1]}");

        assertThrows(RuntimeException.class, () -> resolver.resolve(connection, "kid"));
    }

    private static String modulus() {
        var bytes = new byte[128];
        bytes[0] = 0x7f;
        bytes[bytes.length - 1] = 1;
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
