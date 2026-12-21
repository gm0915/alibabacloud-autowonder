package com.aliyun.autowonder.auth.federation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.json.JSON;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

import javax.xml.parsers.DocumentBuilderFactory;

class SamlLogoutProtocolBranchTest {
    private FederationProperties properties;
    private FederationStateStore states;
    private SamlLogoutProtocol protocol;
    private FederationConnectionDO connection;

    @BeforeEach
    void setUp() throws Exception {
        properties = new FederationProperties();
        properties.setSpEntityId("https://idp.test/entity");
        states = mock(FederationStateStore.class);
        when(states.claimAssertion(anyLong(), anyString(), anyInt())).thenReturn(true);
        protocol =
                new SamlLogoutProtocol(
                        new Saml2FederationAdapter(states, properties), properties, states);
        connection = connection(true);
    }

    @Test
    void verifyRejectsMissingOversizedAndInvalidBase64Messages() {
        assertThrows(BizException.class, () -> protocol.verify(connection, null, "https://aw.test/slo"));
        assertThrows(
                BizException.class,
                () -> protocol.verify(connection, "a".repeat(2 * 1024 * 1024 + 1), "https://aw.test/slo"));
        assertThrows(
                BizException.class, () -> protocol.verify(connection, "!!!", "https://aw.test/slo"));
        assertThrows(
                BizException.class,
                () ->
                        protocol.verify(
                                connection,
                                Base64.getEncoder().encodeToString("not xml".getBytes()),
                                "https://aw.test/slo"));
    }

    @Test
    void verifyDocumentRejectsMalformedEnvelopeAndMismatchedFields() throws Exception {
        Document wrongNs = doc();
        Element root = wrongNs.createElementNS("urn:other", "x:LogoutRequest");
        root.setAttribute("Version", "2.0");
        wrongNs.appendChild(root);
        assertRejected(wrongNs);

        Document noIssuer = baseDocument("LogoutRequest", "https://aw.test/slo");
        assertRejected(noIssuer);

        Document wrongDestination =
                document(
                        "LogoutRequest",
                        "2.0",
                        "https://other.test/slo",
                        "https://idp.test/entity",
                        null);
        assertRejected(wrongDestination);

        Document wrongIssuer =
                document(
                        "LogoutRequest",
                        "2.0",
                        "https://aw.test/slo",
                        "https://other.test/entity",
                        null);
        assertRejected(wrongIssuer);

        Document oldVersion =
                document(
                        "LogoutRequest",
                        "1.1",
                        "https://aw.test/slo",
                        "https://idp.test/entity",
                        null);
        assertRejected(oldVersion);
    }

    @Test
    void verifyDocumentValidatesIssueInstantAndNotOnOrAfterWindow() throws Exception {
        Document missingInstant =
                document(
                        "LogoutRequest",
                        "2.0",
                        "https://aw.test/slo",
                        "https://idp.test/entity",
                        null);
        missingInstant.getDocumentElement().setAttribute("IssueInstant", "not-a-time");
        assertRejected(missingInstant);

        Document tooOld =
                document(
                        "LogoutRequest",
                        "2.0",
                        "https://aw.test/slo",
                        "https://idp.test/entity",
                        null);
        tooOld.getDocumentElement()
                .setAttribute("IssueInstant", Instant.now().minusSeconds(400).toString());
        assertRejected(tooOld);

        Document future =
                document(
                        "LogoutRequest",
                        "2.0",
                        "https://aw.test/slo",
                        "https://idp.test/entity",
                        null);
        future.getDocumentElement()
                .setAttribute("IssueInstant", Instant.now().plusSeconds(600).toString());
        assertRejected(future);

        Document invalidExpiry =
                document(
                        "LogoutRequest",
                        "2.0",
                        "https://aw.test/slo",
                        "https://idp.test/entity",
                        null);
        invalidExpiry.getDocumentElement().setAttribute("NotOnOrAfter", "not-a-time");
        assertRejected(invalidExpiry);

        Document expired =
                document(
                        "LogoutRequest",
                        "2.0",
                        "https://aw.test/slo",
                        "https://idp.test/entity",
                        null);
        expired.getDocumentElement()
                .setAttribute("NotOnOrAfter", Instant.now().minusSeconds(600).toString());
        assertRejected(expired);

        Document fresh =
                document(
                        "LogoutRequest",
                        "2.0",
                        "https://aw.test/slo",
                        "https://idp.test/entity",
                        null);
        fresh.getDocumentElement()
                .setAttribute("NotOnOrAfter", Instant.now().plusSeconds(600).toString());
        SamlLogoutProtocol.Message message =
                protocol.verifyDocument(connection, fresh, "https://aw.test/slo", false);
        assertFalse(message.response());
        assertEquals("id-1", message.id());
    }

    @Test
    void verifyDocumentRequiresUnclaimedAssertionAndUniqueFields() throws Exception {
        when(states.claimAssertion(anyLong(), anyString(), anyInt())).thenReturn(false);
        Document replayed =
                document(
                        "LogoutRequest",
                        "2.0",
                        "https://aw.test/slo",
                        "https://idp.test/entity",
                        "alice");
        assertRejected(replayed);

        reset(states);
        when(states.claimAssertion(anyLong(), anyString(), anyInt())).thenReturn(true);
        Document duplicateIssuer =
                document(
                        "LogoutRequest",
                        "2.0",
                        "https://aw.test/slo",
                        "https://idp.test/entity",
                        "alice");
        Element issuer = duplicateIssuer.createElementNS(SamlLogoutProtocol.A, "saml:Issuer");
        issuer.setTextContent("https://idp.test/entity");
        duplicateIssuer.getDocumentElement().appendChild(issuer);
        assertRejected(duplicateIssuer);

        Document duplicateNameId =
                document(
                        "LogoutRequest",
                        "2.0",
                        "https://aw.test/slo",
                        "https://idp.test/entity",
                        "alice");
        Element nameId = duplicateNameId.createElementNS(SamlLogoutProtocol.A, "saml:NameID");
        nameId.setTextContent("alice");
        duplicateNameId.getDocumentElement().appendChild(nameId);
        assertRejected(duplicateNameId);
    }

    @Test
    void logoutResponseRequiresExactlyOneSuccessStatusCode() throws Exception {
        Document noStatus =
                document(
                        "LogoutResponse",
                        "2.0",
                        "https://aw.test/slo",
                        "https://idp.test/entity",
                        null);
        assertRejected(noStatus);

        Document failure = responseDocument("urn:oasis:names:tc:SAML:2.0:status:Responder");
        assertRejected(failure);

        Document multiple = responseDocument(SamlLogoutProtocol.SUCCESS);
        Element status =
                (Element) multiple.getElementsByTagNameNS(SamlLogoutProtocol.P, "Status").item(0);
        Element extra = multiple.createElementNS(SamlLogoutProtocol.P, "samlp:StatusCode");
        extra.setAttribute("Value", SamlLogoutProtocol.SUCCESS);
        status.appendChild(extra);
        assertRejected(multiple);

        Document success = responseDocument(SamlLogoutProtocol.SUCCESS);
        SamlLogoutProtocol.Message message =
                protocol.verifyDocument(connection, success, "https://aw.test/slo", false);
        assertTrue(message.response());
        assertEquals("req-1", message.inResponseTo());
    }

    @Test
    void verifyDocumentCollectsSessionIndices() throws Exception {
        Document doc =
                document(
                        "LogoutRequest",
                        "2.0",
                        "https://aw.test/slo",
                        "https://idp.test/entity",
                        "alice");
        Element index1 = doc.createElementNS(SamlLogoutProtocol.P, "samlp:SessionIndex");
        index1.setTextContent("idx-1");
        doc.getDocumentElement().appendChild(index1);
        Element index2 = doc.createElementNS(SamlLogoutProtocol.P, "samlp:SessionIndex");
        index2.setTextContent("idx-2");
        doc.getDocumentElement().appendChild(index2);

        SamlLogoutProtocol.Message message =
                protocol.verifyDocument(connection, doc, "https://aw.test/slo", false);

        assertEquals(java.util.List.of("idx-1", "idx-2"), message.sessionIndices());
        assertEquals("alice", message.nameId());
    }

    @Test
    void signedRequestAndResponseRoundTripAndIncludeOptionalAttributes() {
        Map<String, String> session = new LinkedHashMap<>();
        session.put("upstreamSubject", "member-7");
        session.put("sessionIndex", "idx-1");
        session.put("nameIdFormat", "fmt");
        session.put("nameIdNameQualifier", "nq");
        session.put("nameIdSPNameQualifier", "spq");

        Document requestDoc =
                protocol.requestDocument(connection, session, "_req-1", "https://idp.test/slo");
        Element nameId =
                (Element)
                        requestDoc
                                .getElementsByTagNameNS(SamlLogoutProtocol.A, "NameID")
                                .item(0);
        assertEquals("member-7", nameId.getTextContent());
        assertEquals("fmt", nameId.getAttribute("Format"));
        assertEquals("nq", nameId.getAttribute("NameQualifier"));
        assertEquals("spq", nameId.getAttribute("SPNameQualifier"));

        Document responseDoc =
                protocol.responseDocument("_req-1", "_res-1", "https://idp.test/slo");
        assertEquals("_req-1", responseDoc.getDocumentElement().getAttribute("InResponseTo"));

        String signedRequest =
                protocol.request(connection, session, "_req-2", "https://idp.test/slo");
        String signedResponse =
                protocol.response(connection, "_req-2", "_res-2", "https://idp.test/slo");
        assertNotNull(signedRequest);
        assertNotNull(signedResponse);
    }

    @Test
    void requestDocumentRejectsMissingSubjectAndSigningMaterial() throws Exception {
        assertThrows(
                BizException.class,
                () ->
                        protocol.requestDocument(
                                connection, Map.of(), "_req-1", "https://idp.test/slo"));

        FederationConnectionDO unsigned = connection(false);
        assertThrows(
                BizException.class,
                () ->
                        protocol.request(
                                unsigned,
                                Map.of("upstreamSubject", "member-7"),
                                "_req-1",
                                "https://idp.test/slo"));
        FederationConnectionDO noSecret = connection(true);
        noSecret.setClientSecret(null);
        assertThrows(
                BizException.class,
                () ->
                        protocol.request(
                                noSecret,
                                Map.of("upstreamSubject", "member-7"),
                                "_req-1",
                                "https://idp.test/slo"));
    }

    @Test
    void directRejectsDuplicateFieldAndReturnsNullWhenAbsent() throws Exception {
        Document doc = doc();
        Element root = doc.createElementNS(SamlLogoutProtocol.P, "samlp:LogoutRequest");
        doc.appendChild(root);
        assertNull(SamlLogoutProtocol.direct(root, SamlLogoutProtocol.A, "NameID"));

        Element first = doc.createElementNS(SamlLogoutProtocol.A, "saml:NameID");
        first.setTextContent("a");
        root.appendChild(first);
        assertEquals("a", SamlLogoutProtocol.direct(root, SamlLogoutProtocol.A, "NameID"));
        Element second = doc.createElementNS(SamlLogoutProtocol.A, "saml:NameID");
        second.setTextContent("b");
        root.appendChild(second);
        assertThrows(
                BizException.class,
                () -> SamlLogoutProtocol.direct(root, SamlLogoutProtocol.A, "NameID"));
    }

    private void assertRejected(Document document) {
        assertThrows(
                BizException.class,
                () -> protocol.verifyDocument(connection, document, "https://aw.test/slo", false));
    }

    private Document document(
            String kind, String version, String destination, String issuer, String nameId)
            throws Exception {
        Document document = baseDocument(kind, destination);
        Element root = document.getDocumentElement();
        root.setAttribute("Version", version);
        root.setAttribute("ID", "id-1");
        root.setAttribute("IssueInstant", Instant.now().toString());
        if (issuer != null) {
            Element issuerElement =
                    document.createElementNS(SamlLogoutProtocol.A, "saml:Issuer");
            issuerElement.setTextContent(issuer);
            root.appendChild(issuerElement);
        }
        if (nameId != null) {
            Element nameIdElement =
                    document.createElementNS(SamlLogoutProtocol.A, "saml:NameID");
            nameIdElement.setTextContent(nameId);
            root.appendChild(nameIdElement);
        }
        return document;
    }

    private Document baseDocument(String kind, String destination) throws Exception {
        Document document = doc();
        Element root = document.createElementNS(SamlLogoutProtocol.P, "samlp:" + kind);
        root.setAttribute("Destination", destination);
        document.appendChild(root);
        return document;
    }

    private Document responseDocument(String statusValue) throws Exception {
        Document document =
                document(
                        "LogoutResponse",
                        "2.0",
                        "https://aw.test/slo",
                        "https://idp.test/entity",
                        null);
        Element root = document.getDocumentElement();
        root.setAttribute("InResponseTo", "req-1");
        Element status = document.createElementNS(SamlLogoutProtocol.P, "samlp:Status");
        Element code = document.createElementNS(SamlLogoutProtocol.P, "samlp:StatusCode");
        code.setAttribute("Value", statusValue);
        status.appendChild(code);
        root.appendChild(status);
        return document;
    }

    private static Document doc() throws Exception {
        return DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument();
    }

    private static FederationConnectionDO connection(boolean signable) throws Exception {
        FederationConnectionDO c = new FederationConnectionDO();
        c.setId(7L);
        c.setProtocol("SAML2");
        c.setIssuer("https://idp.test/entity");
        c.setSamlCert(FederationTestKeys.certificatePem());
        c.setClientSecret(
                Base64.getEncoder()
                        .encodeToString(FederationTestKeys.keyPair().getPrivate().getEncoded()));
        if (signable) {
            c.setProtocolConfig(
                    JSON.toJSONString(
                            Map.of("spSigningCertificate", FederationTestKeys.certificatePem())));
        } else {
            c.setProtocolConfig("{}");
        }
        return c;
    }
}
