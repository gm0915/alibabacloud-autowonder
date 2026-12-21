package com.aliyun.autowonder.auth.federation;

import org.springframework.stereotype.Component;
import org.w3c.dom.*;

import java.io.*;
import java.security.KeyFactory;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Instant;
import java.util.*;

import javax.xml.crypto.dsig.*;
import javax.xml.crypto.dsig.dom.DOMSignContext;
import javax.xml.crypto.dsig.keyinfo.KeyInfoFactory;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.*;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

/**
 * Signed SAML HTTP-POST logout messages; only the exact configured entity and endpoint are
 * accepted.
 */
@Component
public class SamlLogoutProtocol {
    static final String P = "urn:oasis:names:tc:SAML:2.0:protocol";
    static final String A = "urn:oasis:names:tc:SAML:2.0:assertion";
    static final String SUCCESS = "urn:oasis:names:tc:SAML:2.0:status:Success";
    private final Saml2FederationAdapter adapter;
    private final FederationProperties properties;
    private final FederationStateStore states;

    public SamlLogoutProtocol(
            Saml2FederationAdapter adapter,
            FederationProperties properties,
            FederationStateStore states) {
        this.adapter = adapter;
        this.properties = properties;
        this.states = states;
    }

    record Message(
            String id,
            String inResponseTo,
            String nameId,
            List<String> sessionIndices,
            boolean response,
            long issuedAt) {}

    Message verify(FederationConnectionDO c, String encoded, String recipient) {
        byte[] bytes;
        try {
            if (encoded == null || encoded.length() > 2 * 1024 * 1024)
                throw new IllegalArgumentException();
            bytes = Base64.getDecoder().decode(encoded);
        } catch (IllegalArgumentException e) {
            throw FederationProtocolSettings.rejected("invalid SAML logout encoding");
        }
        return verifyDocument(c, parse(bytes), recipient, true);
    }

    Message verifyDocument(
            FederationConnectionDO c, Document document, String recipient, boolean xmlSignature) {
        Element root = document.getDocumentElement();
        String type = root.getLocalName();
        if (!P.equals(root.getNamespaceURI())
                || !("LogoutRequest".equals(type) || "LogoutResponse".equals(type))
                || !"2.0".equals(root.getAttribute("Version")))
            throw FederationProtocolSettings.rejected("invalid SAML logout message");
        if (xmlSignature) adapter.verifySignedProtocolMessage(root, c);
        if (!recipient.equals(root.getAttribute("Destination"))
                || !c.getIssuer().equals(direct(root, A, "Issuer")))
            throw FederationProtocolSettings.rejected("SAML logout destination or issuer mismatch");
        Instant issued;
        try {
            issued = Instant.parse(root.getAttribute("IssueInstant"));
        } catch (RuntimeException e) {
            throw FederationProtocolSettings.rejected("SAML logout issue time missing");
        }
        if (issued.isBefore(Instant.now().minusSeconds(300))
                || issued.isAfter(Instant.now().plusSeconds(properties.getClockSkewSeconds())))
            throw FederationProtocolSettings.rejected(
                    "SAML logout message is outside its validity window");
        String expiry = root.getAttribute("NotOnOrAfter");
        if (!expiry.isBlank()
                && !timestamp(expiry)
                        .isAfter(Instant.now().minusSeconds(properties.getClockSkewSeconds())))
            throw FederationProtocolSettings.rejected("SAML logout request expired");
        String id = root.getAttribute("ID");
        if (!states.claimAssertion(c.getId(), id, 600))
            throw FederationProtocolSettings.rejected("SAML logout message was already processed");
        boolean response = "LogoutResponse".equals(type);
        List<String> indices = new ArrayList<>();
        for (Node node = root.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element
                    && P.equals(element.getNamespaceURI())
                    && "SessionIndex".equals(element.getLocalName()))
                indices.add(element.getTextContent());
        }
        if (response) {
            var statuses = root.getElementsByTagNameNS(P, "StatusCode");
            if (statuses.getLength() != 1
                    || !SUCCESS.equals(((Element) statuses.item(0)).getAttribute("Value")))
                throw FederationProtocolSettings.rejected("SAML logout did not succeed");
        }
        return new Message(
                id,
                root.getAttribute("InResponseTo"),
                direct(root, A, "NameID"),
                List.copyOf(indices),
                response,
                issued.toEpochMilli());
    }

    String request(
            FederationConnectionDO c, Map<String, String> session, String id, String destination) {
        return sign(requestDocument(c, session, id, destination), c);
    }

    String response(FederationConnectionDO c, String inResponseTo, String id, String destination) {
        return sign(responseDocument(inResponseTo, id, destination), c);
    }

    Message verifyRedirect(FederationConnectionDO c, String rawQuery, String recipient) {
        return new SamlRedirectBinding(adapter, this).verify(c, rawQuery, recipient);
    }

    String redirectRequest(
            FederationConnectionDO c,
            Map<String, String> session,
            String id,
            String destination,
            String relay) {
        return new SamlRedirectBinding(adapter, this)
                .sign(
                        c,
                        requestDocument(c, session, id, destination),
                        "SAMLRequest",
                        destination,
                        relay);
    }

    String redirectResponse(
            FederationConnectionDO c,
            String inResponseTo,
            String id,
            String destination,
            String relay) {
        return new SamlRedirectBinding(adapter, this)
                .sign(
                        c,
                        responseDocument(inResponseTo, id, destination),
                        "SAMLResponse",
                        destination,
                        relay);
    }

    Document requestDocument(
            FederationConnectionDO c, Map<String, String> session, String id, String destination) {
        Document document = empty();
        Element root = base(document, "LogoutRequest", id, destination);
        Element name = document.createElementNS(A, "saml:NameID");
        name.setTextContent(OAuth2FederationAdapter.nonempty(session.get("upstreamSubject")));
        for (String attribute : List.of("Format", "NameQualifier", "SPNameQualifier")) {
            if (session.get("nameId" + attribute) != null)
                name.setAttribute(attribute, session.get("nameId" + attribute));
        }
        root.appendChild(name);
        if (session.get("sessionIndex") != null) {
            Element index = document.createElementNS(P, "samlp:SessionIndex");
            index.setTextContent(session.get("sessionIndex"));
            root.appendChild(index);
        }
        return document;
    }

    Document responseDocument(String inResponseTo, String id, String destination) {
        Document document = empty();
        Element root = base(document, "LogoutResponse", id, destination);
        root.setAttribute("InResponseTo", inResponseTo);
        Element status = document.createElementNS(P, "samlp:Status");
        Element code = document.createElementNS(P, "samlp:StatusCode");
        code.setAttribute("Value", SUCCESS);
        status.appendChild(code);
        root.appendChild(status);
        return document;
    }

    private Element base(Document document, String kind, String id, String destination) {
        Element root = document.createElementNS(P, "samlp:" + kind);
        root.setAttributeNS(javax.xml.XMLConstants.XMLNS_ATTRIBUTE_NS_URI, "xmlns:samlp", P);
        root.setAttributeNS(javax.xml.XMLConstants.XMLNS_ATTRIBUTE_NS_URI, "xmlns:saml", A);
        root.setAttribute("ID", id);
        root.setIdAttribute("ID", true);
        root.setAttribute("Version", "2.0");
        root.setAttribute("IssueInstant", Instant.now().toString());
        root.setAttribute("Destination", destination);
        Element issuer = document.createElementNS(A, "saml:Issuer");
        issuer.setTextContent(properties.getSpEntityId());
        root.appendChild(issuer);
        document.appendChild(root);
        return root;
    }

    private String sign(Document document, FederationConnectionDO c) {
        try {
            String pem =
                    FederationProtocolSettings.required(c.getClientSecret())
                            .replace("-----BEGIN PRIVATE KEY-----", "")
                            .replace("-----END PRIVATE KEY-----", "")
                            .replaceAll("\\s", "");
            var key =
                    KeyFactory.getInstance("RSA")
                            .generatePrivate(
                                    new PKCS8EncodedKeySpec(Base64.getDecoder().decode(pem)));
            String certPem =
                    FederationProtocolSettings.required(
                                    FederationProtocolSettings.get(c, "spSigningCertificate", null))
                            .replace("-----BEGIN CERTIFICATE-----", "")
                            .replace("-----END CERTIFICATE-----", "")
                            .replaceAll("\\s", "");
            X509Certificate cert =
                    (X509Certificate)
                            CertificateFactory.getInstance("X.509")
                                    .generateCertificate(
                                            new ByteArrayInputStream(
                                                    Base64.getDecoder().decode(certPem)));
            XMLSignatureFactory factory = XMLSignatureFactory.getInstance("DOM");
            Reference reference =
                    factory.newReference(
                            "#" + document.getDocumentElement().getAttribute("ID"),
                            factory.newDigestMethod(DigestMethod.SHA256, null),
                            List.of(
                                    factory.newTransform(
                                            Transform.ENVELOPED,
                                            (javax.xml.crypto.dsig.spec.TransformParameterSpec)
                                                    null),
                                    factory.newTransform(
                                            CanonicalizationMethod.EXCLUSIVE,
                                            (javax.xml.crypto.dsig.spec.TransformParameterSpec)
                                                    null)),
                            null,
                            null);
            SignedInfo info =
                    factory.newSignedInfo(
                            factory.newCanonicalizationMethod(
                                    CanonicalizationMethod.EXCLUSIVE,
                                    (javax.xml.crypto.dsig.spec.C14NMethodParameterSpec) null),
                            factory.newSignatureMethod(SignatureMethod.RSA_SHA256, null),
                            List.of(reference));
            KeyInfoFactory kif = factory.getKeyInfoFactory();
            var keyInfo = kif.newKeyInfo(List.of(kif.newX509Data(List.of(cert))));
            DOMSignContext context =
                    new DOMSignContext(
                            key,
                            document.getDocumentElement(),
                            document.getDocumentElement().getFirstChild().getNextSibling());
            factory.newXMLSignature(info, keyInfo).sign(context);
            TransformerFactory tf = TransformerFactory.newInstance();
            tf.setAttribute(javax.xml.XMLConstants.ACCESS_EXTERNAL_DTD, "");
            tf.setAttribute(javax.xml.XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "");
            Transformer transformer = tf.newTransformer();
            StringWriter writer = new StringWriter();
            transformer.transform(new DOMSource(document), new StreamResult(writer));
            return Base64.getEncoder()
                    .encodeToString(
                            writer.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw FederationProtocolSettings.invalid(
                    "SP logout signing key and certificate are missing or invalid");
        }
    }

    static Document parse(byte[] bytes) {
        try {
            return factory().newDocumentBuilder().parse(new ByteArrayInputStream(bytes));
        } catch (Exception e) {
            throw FederationProtocolSettings.rejected("invalid XML protocol message");
        }
    }

    private static Instant timestamp(String value) {
        try {
            return Instant.parse(value);
        } catch (RuntimeException e) {
            throw FederationProtocolSettings.rejected("invalid SAML logout timestamp");
        }
    }

    private static Document empty() {
        try {
            return factory().newDocumentBuilder().newDocument();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static DocumentBuilderFactory factory() throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        factory.setAttribute(javax.xml.XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(javax.xml.XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        return factory;
    }

    static String direct(Element parent, String ns, String name) {
        String found = null;
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element
                    && ns.equals(element.getNamespaceURI())
                    && name.equals(element.getLocalName())) {
                if (found != null)
                    throw FederationProtocolSettings.rejected("duplicate XML protocol field");
                found = element.getTextContent();
            }
        }
        return found;
    }
}
