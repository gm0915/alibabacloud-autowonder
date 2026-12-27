package com.aliyun.autowonder.auth.federation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.json.JSON;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.*;

class FederationLogoutProtocolTest {
    @Test
    void samlSignedLogoutEnforcesIssuerDestinationSignatureAndReplay() throws Exception {
        FederationProperties properties = new FederationProperties();
        properties.setSpEntityId("https://idp.test/entity");
        FederationStateStore states = mock(FederationStateStore.class);
        when(states.claimAssertion(anyLong(), anyString(), anyInt())).thenReturn(true, false);
        Saml2FederationAdapter adapter = new Saml2FederationAdapter(states, properties);
        SamlLogoutProtocol protocol = new SamlLogoutProtocol(adapter, properties, states);
        FederationConnectionDO c = new FederationConnectionDO();
        c.setId(7L);
        c.setIssuer("https://idp.test/entity");
        c.setSamlCert(FederationTestKeys.certificatePem());
        c.setClientSecret(
                Base64.getEncoder()
                        .encodeToString(FederationTestKeys.keyPair().getPrivate().getEncoded()));
        c.setProtocolConfig(
                JSON.toJSONString(
                        Map.of("spSigningCertificate", FederationTestKeys.certificatePem())));
        String signed =
                protocol.request(
                        c,
                        Map.of("upstreamSubject", "member-7", "sessionIndex", "idp-session"),
                        "_logout-1",
                        "https://aw.test/slo");
        var message = protocol.verify(c, signed, "https://aw.test/slo");
        assertEquals("member-7", message.nameId());
        assertEquals(List.of("idp-session"), message.sessionIndices());
        assertThrows(BizException.class, () -> protocol.verify(c, signed, "https://aw.test/slo"));
        assertThrows(
                BizException.class, () -> protocol.verify(c, signed, "https://other.test/slo"));
        String changed =
                new String(Base64.getDecoder().decode(signed), StandardCharsets.UTF_8)
                        .replace("member-7", "attacker");
        assertThrows(
                BizException.class,
                () ->
                        protocol.verify(
                                c,
                                Base64.getEncoder()
                                        .encodeToString(changed.getBytes(StandardCharsets.UTF_8)),
                                "https://aw.test/slo"));
        c.setIssuer("https://foreign.test/entity");
        assertThrows(BizException.class, () -> protocol.verify(c, signed, "https://aw.test/slo"));
    }

    @Test
    void oidcLogoutTokenAllowsStandardNoExpButRequiresEventsAudienceFreshnessAndNoNonce()
            throws Exception {
        var transport = mock(FederationHttpTransport.class);
        var resolver = mock(OidcJwksKeyResolver.class);
        when(resolver.resolve(any(), any())).thenReturn(FederationTestKeys.keyPair().getPublic());
        var adapter = new OidcFederationAdapter(transport, resolver, new FederationProperties());
        var c = new FederationConnectionDO();
        c.setId(7L);
        c.setIssuer("https://idp.test");
        c.setClientId("client");
        String good =
                logoutToken(
                        "client",
                        Map.of("http://schemas.openid.net/event/backchannel-logout", Map.of()),
                        false);
        assertEquals(
                "upstream-session", adapter.verifyLogoutToken(c, good).get("sid", String.class));
        assertThrows(
                BizException.class,
                () ->
                        adapter.verifyLogoutToken(
                                c,
                                logoutToken(
                                        "foreign",
                                        Map.of(
                                                "http://schemas.openid.net/event/backchannel-logout",
                                                Map.of()),
                                        false)));
        assertThrows(
                BizException.class,
                () -> adapter.verifyLogoutToken(c, logoutToken("client", Map.of(), false)));
        assertThrows(
                BizException.class,
                () ->
                        adapter.verifyLogoutToken(
                                c,
                                logoutToken(
                                        "client",
                                        Map.of(
                                                "http://schemas.openid.net/event/backchannel-logout",
                                                Map.of()),
                                        true)));
    }

    @Test
    void samlLogoutRejectsSignatureWrappingWithDuplicateIds() throws Exception {
        FederationProperties properties = new FederationProperties();
        properties.setSpEntityId("https://idp.test/entity");
        FederationStateStore states = mock(FederationStateStore.class);
        when(states.claimAssertion(anyLong(), anyString(), anyInt())).thenReturn(true);
        SamlLogoutProtocol protocol =
                new SamlLogoutProtocol(
                        new Saml2FederationAdapter(states, properties), properties, states);
        FederationConnectionDO c = new FederationConnectionDO();
        c.setId(7L);
        c.setIssuer("https://idp.test/entity");
        c.setSamlCert(FederationTestKeys.certificatePem());
        c.setClientSecret(
                Base64.getEncoder()
                        .encodeToString(FederationTestKeys.keyPair().getPrivate().getEncoded()));
        c.setProtocolConfig(
                JSON.toJSONString(
                        Map.of("spSigningCertificate", FederationTestKeys.certificatePem())));
        String signed =
                protocol.request(
                        c,
                        Map.of("upstreamSubject", "member-7", "sessionIndex", "old-session"),
                        "_wrapped",
                        "https://aw.test/slo");
        var document = SamlLogoutProtocol.parse(Base64.getDecoder().decode(signed));
        var root = document.getDocumentElement();
        var original = (org.w3c.dom.Element) root.cloneNode(true);
        var oldSignature =
                original.getElementsByTagNameNS("http://www.w3.org/2000/09/xmldsig#", "Signature")
                        .item(0);
        oldSignature.getParentNode().removeChild(oldSignature);
        root.appendChild(original);
        root.getElementsByTagNameNS(SamlLogoutProtocol.A, "NameID")
                .item(0)
                .setTextContent("attacker");
        java.io.StringWriter xml = new java.io.StringWriter();
        javax.xml.transform.TransformerFactory.newInstance()
                .newTransformer()
                .transform(
                        new javax.xml.transform.dom.DOMSource(document),
                        new javax.xml.transform.stream.StreamResult(xml));
        String wrapped =
                Base64.getEncoder().encodeToString(xml.toString().getBytes(StandardCharsets.UTF_8));
        assertThrows(BizException.class, () -> protocol.verify(c, wrapped, "https://aw.test/slo"));
    }

    private static String logoutToken(String audience, Map<String, Object> events, boolean nonce)
            throws Exception {
        var builder =
                Jwts.builder()
                        .setIssuer("https://idp.test")
                        .setAudience(audience)
                        .setId(UUID.randomUUID().toString())
                        .setIssuedAt(new Date())
                        .claim("sid", "upstream-session")
                        .claim("events", events);
        if (nonce) builder.claim("nonce", "unexpected");
        return builder.signWith(FederationTestKeys.keyPair().getPrivate(), SignatureAlgorithm.RS256)
                .compact();
    }
}
