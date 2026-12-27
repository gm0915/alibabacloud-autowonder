package com.aliyun.autowonder.auth.federation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.json.JSON;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.Signature;
import java.time.Instant;
import java.util.*;
import java.util.zip.*;

class SamlRedirectBindingTest {
    @Test
    void
            standardExternallySignedQueryValidatesOriginalEncodedBytesAndRejectsTamperingReplayAndDuplicateParameters()
                    throws Exception {
        var fixture = fixture();
        String query = externalRequest("_external", "https://aw.test/slo", "relay +/中");
        var message =
                fixture.protocol.verifyRedirect(fixture.connection, query, "https://aw.test/slo");
        assertEquals("member-7", message.nameId());
        assertEquals(List.of("idp-session"), message.sessionIndices());
        assertEquals("relay +/中", SamlRedirectBinding.relayState(query));
        assertThrows(
                BizException.class,
                () ->
                        fixture.protocol.verifyRedirect(
                                fixture.connection, query, "https://aw.test/slo"));
        assertThrows(
                BizException.class,
                () ->
                        fixture.protocol.verifyRedirect(
                                fixture.connection,
                                query + "&RelayState=other",
                                "https://aw.test/slo"));
        assertThrows(
                BizException.class,
                () ->
                        fixture.protocol.verifyRedirect(
                                fixture.connection,
                                query.replace("RelayState=relay", "RelayState=evil"),
                                "https://aw.test/slo"));
        assertThrows(
                BizException.class,
                () ->
                        fixture.protocol.verifyRedirect(
                                fixture.connection,
                                externalRequest("_wrong-target", "https://other.test/slo", "state"),
                                "https://aw.test/slo"));
        fixture.connection.setIssuer("https://foreign.test/idp");
        assertThrows(
                BizException.class,
                () ->
                        fixture.protocol.verifyRedirect(
                                fixture.connection,
                                externalRequest("_wrong-issuer", "https://aw.test/slo", "state"),
                                "https://aw.test/slo"));
    }

    @Test
    void spRequestAndResponseUseRawDeflateAndIndependentlyVerifiableQuerySignatures()
            throws Exception {
        var fixture = fixture();
        String request =
                fixture.protocol.redirectRequest(
                        fixture.connection,
                        Map.of("upstreamSubject", "member-7", "sessionIndex", "idp-session"),
                        "_sp-request",
                        "https://idp.test/slo",
                        "state");
        assertWireSignature(request);
        String raw = URI.create(request).getRawQuery();
        String xml =
                new String(
                        SamlRedirectBinding.inflate(parameter(raw, "SAMLRequest")),
                        StandardCharsets.UTF_8);
        assertTrue(xml.contains("LogoutRequest"));
        assertTrue(xml.contains("autowonder"));
        assertFalse(xml.contains("<Signature"));
        String response =
                fixture.protocol.redirectResponse(
                        fixture.connection,
                        "_idp-request",
                        "_sp-response",
                        "https://idp.test/slo-response",
                        "state");
        assertWireSignature(response);
        assertTrue(
                new String(
                                SamlRedirectBinding.inflate(
                                        parameter(
                                                URI.create(response).getRawQuery(),
                                                "SAMLResponse")),
                                StandardCharsets.UTF_8)
                        .contains("InResponseTo=\"_idp-request\""));
    }

    @Test
    void unsignedLegacyAlgorithmMalformedCompressionAndOversizedInflationAreRejected()
            throws Exception {
        var fixture = fixture();
        String signed = externalRequest("_alg", "https://aw.test/slo", "state");
        assertThrows(
                BizException.class,
                () ->
                        fixture.protocol.verifyRedirect(
                                fixture.connection,
                                signed.replace("rsa-sha256", "rsa-sha1"),
                                "https://aw.test/slo"));
        assertThrows(
                BizException.class,
                () ->
                        fixture.protocol.verifyRedirect(
                                fixture.connection,
                                signed.substring(0, signed.indexOf("&Signature=")),
                                "https://aw.test/slo"));
        assertThrows(
                BizException.class,
                () ->
                        SamlRedirectBinding.inflate(
                                Base64.getEncoder()
                                        .encodeToString(
                                                "not-deflate".getBytes(StandardCharsets.UTF_8))));
        assertThrows(
                BizException.class,
                () -> SamlRedirectBinding.inflate(compress("x".repeat(2 * 1024 * 1024 + 1))));
        assertThrows(
                BizException.class,
                () ->
                        fixture.protocol.redirectRequest(
                                fixture.connection,
                                Map.of("upstreamSubject", "member"),
                                "_large-relay",
                                "https://idp.test/slo",
                                "x".repeat(81)));
    }

    static String externalRequest(String id, String destination, String relay) throws Exception {
        String xml =
                "<samlp:LogoutRequest xmlns:samlp='urn:oasis:names:tc:SAML:2.0:protocol'"
                        + " xmlns:saml='urn:oasis:names:tc:SAML:2.0:assertion' ID='"
                        + id
                        + "' Version='2.0' IssueInstant='"
                        + Instant.now()
                        + "' Destination='"
                        + destination
                        + "'><saml:Issuer>https://idp.test/entity</saml:Issuer><saml:NameID>member-7</saml:NameID><samlp:SessionIndex>idp-session</samlp:SessionIndex></samlp:LogoutRequest>";
        String payload = encode(compress(xml));
        String state = encode(relay);
        String algorithm = encode("http://www.w3.org/2001/04/xmldsig-more#rsa-sha256");
        String input = "SAMLRequest=" + payload + "&RelayState=" + state + "&SigAlg=" + algorithm;
        Signature signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(FederationTestKeys.keyPair().getPrivate());
        signer.update(input.getBytes(StandardCharsets.US_ASCII));
        // Deliberately reorder the HTTP query; signature input still follows SAML's mandated
        // ordering.
        return "SigAlg="
                + algorithm
                + "&SAMLRequest="
                + payload
                + "&RelayState="
                + state
                + "&Signature="
                + encode(Base64.getEncoder().encodeToString(signer.sign()));
    }

    static String externalResponse(String id, String requestId, String destination, String relay)
            throws Exception {
        String xml =
                "<samlp:LogoutResponse xmlns:samlp='urn:oasis:names:tc:SAML:2.0:protocol'"
                    + " xmlns:saml='urn:oasis:names:tc:SAML:2.0:assertion' ID='"
                        + id
                        + "' Version='2.0' IssueInstant='"
                        + Instant.now()
                        + "' Destination='"
                        + destination
                        + "' InResponseTo='"
                        + requestId
                        + "'><saml:Issuer>https://idp.test/entity</saml:Issuer><samlp:Status><samlp:StatusCode"
                        + " Value='urn:oasis:names:tc:SAML:2.0:status:Success'/></samlp:Status></samlp:LogoutResponse>";
        String input =
                "SAMLResponse="
                        + encode(compress(xml))
                        + "&RelayState="
                        + encode(relay)
                        + "&SigAlg="
                        + encode("http://www.w3.org/2001/04/xmldsig-more#rsa-sha256");
        Signature signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(FederationTestKeys.keyPair().getPrivate());
        signer.update(input.getBytes(StandardCharsets.US_ASCII));
        return input + "&Signature=" + encode(Base64.getEncoder().encodeToString(signer.sign()));
    }

    private static String compress(String text) throws Exception {
        Deflater deflater = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
        try (ByteArrayOutputStream out = new ByteArrayOutputStream();
                DeflaterOutputStream zip = new DeflaterOutputStream(out, deflater)) {
            zip.write(text.getBytes(StandardCharsets.UTF_8));
            zip.finish();
            return Base64.getEncoder().encodeToString(out.toByteArray());
        } finally {
            deflater.end();
        }
    }

    private static void assertWireSignature(String url) throws Exception {
        String query = URI.create(url).getRawQuery();
        String input = query.substring(0, query.indexOf("&Signature="));
        assertTrue(input.indexOf("RelayState=") < input.indexOf("SigAlg="));
        Signature verifier = Signature.getInstance("SHA256withRSA");
        verifier.initVerify(FederationTestKeys.keyPair().getPublic());
        verifier.update(input.getBytes(StandardCharsets.US_ASCII));
        assertTrue(verifier.verify(Base64.getDecoder().decode(parameter(query, "Signature"))));
    }

    static String parameter(String query, String key) {
        for (String part : query.split("&"))
            if (part.startsWith(key + "="))
                return URLDecoder.decode(part.substring(key.length() + 1), StandardCharsets.UTF_8);
        throw new AssertionError("parameter missing: " + key);
    }

    private static String encode(String text) {
        return URLEncoder.encode(text, StandardCharsets.UTF_8);
    }

    record Fixture(SamlLogoutProtocol protocol, FederationConnectionDO connection) {}

    static Fixture fixture() throws Exception {
        var states = mock(FederationStateStore.class);
        Set<String> consumed = new HashSet<>();
        when(states.claimAssertion(anyLong(), anyString(), anyInt()))
                .thenAnswer(call -> consumed.add(call.getArgument(1)));
        var properties = new FederationProperties();
        var protocol =
                new SamlLogoutProtocol(
                        new Saml2FederationAdapter(states, properties), properties, states);
        var connection = new FederationConnectionDO();
        connection.setId(7L);
        connection.setProtocol("SAML2");
        connection.setEnabled(1);
        connection.setIssuer("https://idp.test/entity");
        connection.setSamlCert(FederationTestKeys.certificatePem());
        connection.setClientSecret(
                Base64.getEncoder()
                        .encodeToString(FederationTestKeys.keyPair().getPrivate().getEncoded()));
        connection.setProtocolConfig(
                JSON.toJSONString(
                        Map.of(
                                "samlSloBinding",
                                "HTTP-Redirect",
                                "samlSloUrl",
                                "https://idp.test/slo",
                                "samlSloResponseUrl",
                                "https://idp.test/slo-response",
                                "spSigningCertificate",
                                FederationTestKeys.certificatePem())));
        return new Fixture(protocol, connection);
    }
}
