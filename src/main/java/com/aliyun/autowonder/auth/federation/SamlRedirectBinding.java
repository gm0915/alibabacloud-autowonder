package com.aliyun.autowonder.auth.federation;

import org.w3c.dom.Document;

import java.io.*;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.*;
import java.util.zip.*;

import javax.xml.crypto.dsig.SignatureMethod;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

/** SAML Bindings 3.4: sign the original encoded query bytes, then bound raw-DEFLATE decoding. */
final class SamlRedirectBinding {
    private static final int MAX_MESSAGE_BYTES = 2 * 1024 * 1024;
    private final Saml2FederationAdapter adapter;
    private final SamlLogoutProtocol protocol;

    SamlRedirectBinding(Saml2FederationAdapter adapter, SamlLogoutProtocol protocol) {
        this.adapter = adapter;
        this.protocol = protocol;
    }

    SamlLogoutProtocol.Message verify(FederationConnectionDO c, String query, String recipient) {
        Map<String, String> raw = parameters(query);
        String field = raw.containsKey("SAMLRequest") ? "SAMLRequest" : "SAMLResponse";
        String algorithm =
                switch (decode(raw.get("SigAlg"))) {
                    case "http://www.w3.org/2001/04/xmldsig-more#rsa-sha256" -> "SHA256withRSA";
                    case "http://www.w3.org/2001/04/xmldsig-more#rsa-sha384" -> "SHA384withRSA";
                    case "http://www.w3.org/2001/04/xmldsig-more#rsa-sha512" -> "SHA512withRSA";
                    default ->
                            throw FederationProtocolSettings.rejected(
                                    "unsupported SAML redirect signature algorithm");
                };
        String input =
                field
                        + "="
                        + raw.get(field)
                        + (raw.containsKey("RelayState")
                                ? "&RelayState=" + raw.get("RelayState")
                                : "")
                        + "&SigAlg="
                        + raw.get("SigAlg");
        byte[] signature;
        try {
            signature = Base64.getDecoder().decode(decode(raw.get("Signature")));
        } catch (IllegalArgumentException e) {
            throw FederationProtocolSettings.rejected("invalid SAML redirect signature encoding");
        }
        adapter.verifyRedirectSignature(c, input, signature, algorithm);
        relayState(query);
        return protocol.verifyDocument(
                c, SamlLogoutProtocol.parse(inflate(decode(raw.get(field)))), recipient, false);
    }

    String sign(
            FederationConnectionDO c,
            Document document,
            String field,
            String destination,
            String relay) {
        checkRelay(relay);
        try {
            String payload;
            Deflater deflater = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
            try (ByteArrayOutputStream output = new ByteArrayOutputStream();
                    DeflaterOutputStream compressed = new DeflaterOutputStream(output, deflater)) {
                compressed.write(xml(document));
                compressed.finish();
                payload = Base64.getEncoder().encodeToString(output.toByteArray());
            } finally {
                deflater.end();
            }
            String input =
                    field
                            + "="
                            + OAuth2FederationAdapter.encode(payload)
                            + (relay == null
                                    ? ""
                                    : "&RelayState=" + OAuth2FederationAdapter.encode(relay))
                            + "&SigAlg="
                            + OAuth2FederationAdapter.encode(SignatureMethod.RSA_SHA256);
            String pem =
                    FederationProtocolSettings.required(c.getClientSecret())
                            .replace("-----BEGIN PRIVATE KEY-----", "")
                            .replace("-----END PRIVATE KEY-----", "")
                            .replaceAll("\\s", "");
            var key =
                    KeyFactory.getInstance("RSA")
                            .generatePrivate(
                                    new PKCS8EncodedKeySpec(Base64.getDecoder().decode(pem)));
            Signature signer = Signature.getInstance("SHA256withRSA");
            signer.initSign(key);
            signer.update(input.getBytes(StandardCharsets.US_ASCII));
            return destination
                    + (destination.contains("?") ? "&" : "?")
                    + input
                    + "&Signature="
                    + OAuth2FederationAdapter.encode(
                            Base64.getEncoder().encodeToString(signer.sign()));
        } catch (com.aliyun.autowonder.common.error.BizException e) {
            throw e;
        } catch (Exception e) {
            throw FederationProtocolSettings.invalid("SAML redirect logout cannot be signed");
        }
    }

    static String relayState(String query) {
        String raw = parameters(query).get("RelayState");
        String relay = raw == null ? null : decode(raw);
        checkRelay(relay);
        return relay;
    }

    private static void checkRelay(String value) {
        if (value != null && value.getBytes(StandardCharsets.UTF_8).length > 80)
            throw FederationProtocolSettings.rejected("SAML RelayState exceeds 80 bytes");
    }

    private static Map<String, String> parameters(String query) {
        if (query == null
                || query.length() > MAX_MESSAGE_BYTES
                || query.chars().anyMatch(value -> value > 127 || value < 32))
            throw FederationProtocolSettings.rejected("invalid SAML redirect query");
        Map<String, String> result = new LinkedHashMap<>();
        for (String pair : query.split("&", -1)) {
            int separator = pair.indexOf('=');
            if (separator < 1)
                throw FederationProtocolSettings.rejected("invalid SAML redirect parameter");
            String name = pair.substring(0, separator);
            if (!Set.of("SAMLRequest", "SAMLResponse", "RelayState", "SigAlg", "Signature")
                            .contains(name)
                    || result.putIfAbsent(name, pair.substring(separator + 1)) != null)
                throw FederationProtocolSettings.rejected(
                        "duplicate or unsupported SAML redirect parameter");
        }
        if (result.containsKey("SAMLRequest") == result.containsKey("SAMLResponse")
                || !result.containsKey("SigAlg")
                || !result.containsKey("Signature"))
            throw FederationProtocolSettings.rejected(
                    "signed SAML redirect parameters are required");
        return result;
    }

    private static String decode(String raw) {
        try {
            return URLDecoder.decode(raw, StandardCharsets.UTF_8);
        } catch (RuntimeException e) {
            throw FederationProtocolSettings.rejected("invalid SAML redirect URL encoding");
        }
    }

    static byte[] inflate(String encoded) {
        Inflater inflater = new Inflater(true);
        try (InflaterInputStream input =
                new InflaterInputStream(
                        new ByteArrayInputStream(Base64.getDecoder().decode(encoded)), inflater)) {
            byte[] result = input.readNBytes(MAX_MESSAGE_BYTES + 1);
            if (result.length > MAX_MESSAGE_BYTES
                    || !inflater.finished()
                    || inflater.getRemaining() != 0)
                throw FederationProtocolSettings.rejected(
                        "invalid or oversized SAML redirect payload");
            return result;
        } catch (IOException | IllegalArgumentException e) {
            throw FederationProtocolSettings.rejected("invalid SAML redirect DEFLATE payload");
        } finally {
            inflater.end();
        }
    }

    private static byte[] xml(Document document) throws Exception {
        TransformerFactory factory = TransformerFactory.newInstance();
        factory.setAttribute(javax.xml.XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(javax.xml.XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "");
        StringWriter output = new StringWriter();
        factory.newTransformer().transform(new DOMSource(document), new StreamResult(output));
        return output.toString().getBytes(StandardCharsets.UTF_8);
    }
}
