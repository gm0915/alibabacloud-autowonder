package com.aliyun.autowonder.auth.federation;

import com.aliyun.autowonder.access.SystemAdminService;
import com.aliyun.autowonder.common.result.Result;
import com.aliyun.autowonder.context.AutoWonderContext;

import org.springframework.web.bind.annotation.*;
import org.w3c.dom.Element;

import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Administrator-controlled OIDC discovery and SAML metadata import; imports return a draft for
 * review.
 */
@RestController
@RequestMapping("/api/platform/federation")
public class FederationMetadataController {
    private static final String MD = "urn:oasis:names:tc:SAML:2.0:metadata";
    private final FederationHttpTransport http;
    private final FederationEndpointPolicy endpoints;
    private final SystemAdminService admin;

    public FederationMetadataController(
            FederationHttpTransport http,
            FederationEndpointPolicy endpoints,
            SystemAdminService admin) {
        this.http = http;
        this.endpoints = endpoints;
        this.admin = admin;
    }

    public record DiscoveryRequest(String issuer) {}

    public record MetadataRequest(
            String metadataXml, String metadataUrl, String entityId, String logoutBinding) {
        public MetadataRequest(String metadataXml, String metadataUrl, String entityId) {
            this(metadataXml, metadataUrl, entityId, null);
        }
    }

    @PostMapping("/oidc/discovery")
    public Result<Map<String, Object>> discover(@RequestBody DiscoveryRequest request) {
        requireAdmin();
        String issuer = request.issuer();
        endpoints.requireHttps(issuer);
        String url =
                issuer.endsWith("/")
                        ? issuer + ".well-known/openid-configuration"
                        : issuer + "/.well-known/openid-configuration";
        try {
            var document =
                    OAuth2FederationAdapter.document(
                            http.get(url, Map.of("Accept", "application/json")));
            if (!issuer.equals(document.getString("issuer")))
                throw FederationProtocolSettings.invalid(
                        "discovery issuer does not exactly match requested issuer");
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("issuer", issuer);
            for (String[] mapping :
                    new String[][] {
                        {"authorization_endpoint", "oidcAuthorizeUrl"},
                        {"token_endpoint", "oidcTokenUrl"},
                        {"jwks_uri", "oidcJwksUrl"}
                    }) {
                String endpoint = OAuth2FederationAdapter.nonempty(document.getString(mapping[0]));
                endpoints.requireHttps(endpoint);
                result.put(mapping[1], endpoint);
            }
            String logout = document.getString("end_session_endpoint");
            if (logout != null) {
                endpoints.requireHttps(logout);
                result.put("protocolConfig", Map.of("oidcEndSessionUrl", logout));
            }
            Object methods = document.get("token_endpoint_auth_methods_supported");
            List<String> supported = new ArrayList<>();
            if (methods instanceof Collection<?> collection)
                for (Object method : collection) {
                    if ("client_secret_basic".equals(method) || "client_secret_post".equals(method))
                        supported.add((String) method);
                }
            if (supported.isEmpty() && methods == null) supported.add("client_secret_basic");
            result.put("clientAuthenticationMethods", List.copyOf(supported));
            return Result.ok(result);
        } catch (java.io.IOException e) {
            throw FederationProtocolSettings.invalid("OIDC discovery could not be retrieved");
        }
    }

    @PostMapping("/saml/metadata/import")
    public Result<Map<String, Object>> importMetadata(@RequestBody MetadataRequest request) {
        requireAdmin();
        String xml = request.metadataXml();
        if (xml == null || xml.isBlank()) {
            endpoints.requireHttps(request.metadataUrl());
            try {
                xml =
                        http.get(
                                request.metadataUrl(),
                                Map.of("Accept", "application/samlmetadata+xml, application/xml"));
            } catch (java.io.IOException e) {
                throw FederationProtocolSettings.invalid("SAML metadata could not be retrieved");
            }
        }
        if (xml.length() > 2 * 1024 * 1024)
            throw FederationProtocolSettings.invalid("SAML metadata exceeds size limit");
        var document = SamlLogoutProtocol.parse(xml.getBytes(StandardCharsets.UTF_8));
        List<Element> entities = new ArrayList<>();
        Element root = document.getDocumentElement();
        if (MD.equals(root.getNamespaceURI()) && "EntityDescriptor".equals(root.getLocalName()))
            entities.add(root);
        else if (MD.equals(root.getNamespaceURI())
                && "EntitiesDescriptor".equals(root.getLocalName())) {
            var nodes = root.getElementsByTagNameNS(MD, "EntityDescriptor");
            for (int i = 0; i < nodes.getLength(); i++) entities.add((Element) nodes.item(i));
        }
        if (request.entityId() != null)
            entities.removeIf(
                    entity -> !request.entityId().equals(entity.getAttribute("entityID")));
        if (entities.size() != 1)
            throw FederationProtocolSettings.invalid("select exactly one SAML metadata entity");
        Element entity = entities.get(0);
        var idps = entity.getElementsByTagNameNS(MD, "IDPSSODescriptor");
        if (idps.getLength() != 1)
            throw FederationProtocolSettings.invalid(
                    "metadata requires one identity provider descriptor");
        Element idp = (Element) idps.item(0);
        String sso =
                endpoint(
                        idp,
                        "SingleSignOnService",
                        "urn:oasis:names:tc:SAML:2.0:bindings:HTTP-Redirect");
        if (sso == null)
            throw FederationProtocolSettings.invalid("metadata has no Redirect SSO endpoint");
        List<String> certs = new ArrayList<>();
        var keys = idp.getElementsByTagNameNS(MD, "KeyDescriptor");
        for (int i = 0; i < keys.getLength(); i++) {
            Element key = (Element) keys.item(i);
            if (!key.getAttribute("use").isBlank() && !"signing".equals(key.getAttribute("use")))
                continue;
            var nodes =
                    key.getElementsByTagNameNS(
                            "http://www.w3.org/2000/09/xmldsig#", "X509Certificate");
            for (int j = 0; j < nodes.getLength(); j++) {
                String cert = nodes.item(j).getTextContent().replaceAll("\\s", "");
                try {
                    java.security.cert.CertificateFactory.getInstance("X.509")
                            .generateCertificate(
                                    new java.io.ByteArrayInputStream(
                                            Base64.getDecoder().decode(cert)));
                } catch (Exception e) {
                    throw FederationProtocolSettings.invalid(
                            "metadata signing certificate is invalid");
                }
                if (!certs.contains(cert)) certs.add(cert);
            }
        }
        if (certs.isEmpty() || certs.size() > 2)
            throw FederationProtocolSettings.invalid(
                    "metadata requires one or two explicit signing certificates");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("issuer", entity.getAttribute("entityID"));
        result.put("samlSsoUrl", sso);
        result.put("samlCert", certs.get(0));
        List<Map<String, String>> summaries = new ArrayList<>();
        for (int index = 0; index < certs.size(); index++) {
            try {
                var certificate =
                        (java.security.cert.X509Certificate)
                                java.security.cert.CertificateFactory.getInstance("X.509")
                                        .generateCertificate(
                                                new java.io.ByteArrayInputStream(
                                                        Base64.getDecoder()
                                                                .decode(certs.get(index))));
                byte[] digest =
                        java.security.MessageDigest.getInstance("SHA-256")
                                .digest(certificate.getEncoded());
                summaries.add(
                        Map.of(
                                "role",
                                index == 0 ? "primary" : "secondary",
                                "sha256Fingerprint",
                                java.util.HexFormat.ofDelimiter(":")
                                        .withUpperCase()
                                        .formatHex(digest),
                                "notBefore",
                                certificate.getNotBefore().toInstant().toString(),
                                "notAfter",
                                certificate.getNotAfter().toInstant().toString()));
            } catch (java.security.GeneralSecurityException e) {
                throw FederationProtocolSettings.invalid(
                        "metadata signing certificate summary is invalid");
            }
        }
        result.put("signingCertificates", List.copyOf(summaries));
        Map<String, String> settings = new LinkedHashMap<>();
        if (certs.size() == 2) settings.put("samlSecondaryCert", certs.get(1));
        String selected = request.logoutBinding();
        if (selected != null
                && !java.util.Set.of("HTTP-POST", "HTTP-Redirect").contains(selected)) {
            throw FederationProtocolSettings.invalid("unsupported SAML logout binding selection");
        }
        Element logout = logoutEndpoint(idp, selected);
        if (logout != null) {
            String location = logout.getAttribute("Location");
            endpoints.requireHttps(location);
            settings.put("samlSloUrl", location);
            settings.put(
                    "samlSloBinding",
                    logout.getAttribute("Binding").endsWith("HTTP-Redirect")
                            ? "HTTP-Redirect"
                            : "HTTP-POST");
            if (!logout.getAttribute("ResponseLocation").isBlank()) {
                endpoints.requireHttps(logout.getAttribute("ResponseLocation"));
                settings.put("samlSloResponseUrl", logout.getAttribute("ResponseLocation"));
            }
        }
        result.put("protocolConfig", settings);
        return Result.ok(result);
    }

    private Element logoutEndpoint(Element idp, String selected) {
        var nodes = idp.getElementsByTagNameNS(MD, "SingleLogoutService");
        for (String binding :
                selected == null ? List.of("HTTP-Redirect", "HTTP-POST") : List.of(selected)) {
            Element found = null;
            for (int index = 0; index < nodes.getLength(); index++) {
                Element endpoint = (Element) nodes.item(index);
                if (("urn:oasis:names:tc:SAML:2.0:bindings:" + binding)
                        .equals(endpoint.getAttribute("Binding"))) {
                    if (found != null)
                        throw FederationProtocolSettings.invalid(
                                "multiple SAML logout endpoints require explicit metadata"
                                        + " selection");
                    found = endpoint;
                }
            }
            if (found != null) return found;
        }
        if (selected != null)
            throw FederationProtocolSettings.invalid(
                    "metadata does not provide the selected logout binding");
        return null;
    }

    private String endpoint(Element idp, String name, String binding) {
        var nodes = idp.getElementsByTagNameNS(MD, name);
        String result = null;
        for (int i = 0; i < nodes.getLength(); i++) {
            Element element = (Element) nodes.item(i);
            if (binding.equals(element.getAttribute("Binding"))) {
                if (result != null)
                    throw FederationProtocolSettings.invalid(
                            "multiple metadata endpoints require explicit selection");
                result = element.getAttribute("Location");
                endpoints.requireHttps(result);
            }
        }
        return result;
    }

    private void requireAdmin() {
        admin.requireSystemAdmin(
                AutoWonderContext.get().getUserId(),
                "更新 SSO 登录方式",
                "access.admin.federation_denied");
    }
}
