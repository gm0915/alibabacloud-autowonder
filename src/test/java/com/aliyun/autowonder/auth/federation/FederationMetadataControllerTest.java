package com.aliyun.autowonder.auth.federation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.access.SystemAdminService;
import com.aliyun.autowonder.common.error.BizException;

import org.junit.jupiter.api.Test;

import java.util.List;

class FederationMetadataControllerTest {
    @Test
    void discoveryRequiresExactIssuerAndProjectsOnlyReviewedProtocolFields() {
        var http =
                new EnterpriseAdaptersTest.ScriptedTransport(
                        "{\"issuer\":\"https://idp.test\",\"authorization_endpoint\":\"https://idp.test/auth\",\"token_endpoint\":\"https://idp.test/token\",\"jwks_uri\":\"https://idp.test/jwks\",\"end_session_endpoint\":\"https://idp.test/logout\",\"untrusted\":\"ignored\"}");
        var controller =
                new FederationMetadataController(
                        http, EnterpriseAdaptersTest.policy(), mock(SystemAdminService.class));
        var result =
                controller
                        .discover(
                                new FederationMetadataController.DiscoveryRequest(
                                        "https://idp.test"))
                        .getData();
        assertEquals("https://idp.test/auth", result.get("oidcAuthorizeUrl"));
        assertFalse(result.containsKey("untrusted"));
        assertEquals(List.of("client_secret_basic"), result.get("clientAuthenticationMethods"));
        var mismatch =
                new FederationMetadataController(
                        new EnterpriseAdaptersTest.ScriptedTransport(
                                "{\"issuer\":\"https://idp.test/\"}"),
                        EnterpriseAdaptersTest.policy(),
                        mock(SystemAdminService.class));
        assertThrows(
                BizException.class,
                () ->
                        mismatch.discover(
                                new FederationMetadataController.DiscoveryRequest(
                                        "https://idp.test")));
    }

    @Test
    void metadataImportSelectsSigningCertAndRejectsExternalEntitiesAndAmbiguousEntities()
            throws Exception {
        String cert =
                FederationTestKeys.certificatePem()
                        .replace("-----BEGIN CERTIFICATE-----", "")
                        .replace("-----END CERTIFICATE-----", "")
                        .replaceAll("\\s", "");
        String xml =
                "<md:EntityDescriptor xmlns:md='urn:oasis:names:tc:SAML:2.0:metadata'"
                    + " xmlns:ds='http://www.w3.org/2000/09/xmldsig#'"
                    + " entityID='https://idp.test/entity'><md:IDPSSODescriptor><md:KeyDescriptor"
                    + " use='signing'><ds:KeyInfo><ds:X509Data><ds:X509Certificate>"
                        + cert
                        + "</ds:X509Certificate></ds:X509Data></ds:KeyInfo></md:KeyDescriptor><md:SingleSignOnService"
                        + " Binding='urn:oasis:names:tc:SAML:2.0:bindings:HTTP-Redirect'"
                        + " Location='https://idp.test/sso'/></md:IDPSSODescriptor></md:EntityDescriptor>";
        var controller =
                new FederationMetadataController(
                        new EnterpriseAdaptersTest.ScriptedTransport(),
                        EnterpriseAdaptersTest.policy(),
                        mock(SystemAdminService.class));
        var result =
                controller
                        .importMetadata(
                                new FederationMetadataController.MetadataRequest(xml, null, null))
                        .getData();
        assertEquals("https://idp.test/entity", result.get("issuer"));
        assertEquals("https://idp.test/sso", result.get("samlSsoUrl"));
        assertEquals(cert, result.get("samlCert"));
        var summaries = (java.util.List<?>) result.get("signingCertificates");
        assertEquals(1, summaries.size());
        var summary = (java.util.Map<?, ?>) summaries.get(0);
        assertEquals("primary", summary.get("role"));
        String expectedDigest =
                java.util.HexFormat.ofDelimiter(":")
                        .withUpperCase()
                        .formatHex(
                                java.security.MessageDigest.getInstance("SHA-256")
                                        .digest(java.util.Base64.getDecoder().decode(cert)));
        assertEquals(expectedDigest, summary.get("sha256Fingerprint"));
        var parsed =
                (java.security.cert.X509Certificate)
                        java.security.cert.CertificateFactory.getInstance("X.509")
                                .generateCertificate(
                                        new java.io.ByteArrayInputStream(
                                                java.util.Base64.getDecoder().decode(cert)));
        assertEquals(parsed.getNotBefore().toInstant().toString(), summary.get("notBefore"));
        assertEquals(parsed.getNotAfter().toInstant().toString(), summary.get("notAfter"));
        String secondary =
                FederationTestKeys.unrelatedCertificatePem()
                        .replace("-----BEGIN CERTIFICATE-----", "")
                        .replace("-----END CERTIFICATE-----", "")
                        .replaceAll("\\s", "");
        String rotating =
                xml.replace(
                        "</md:IDPSSODescriptor>",
                        "<md:KeyDescriptor"
                            + " use='signing'><ds:KeyInfo><ds:X509Data><ds:X509Certificate>"
                                + secondary
                                + "</ds:X509Certificate></ds:X509Data></ds:KeyInfo></md:KeyDescriptor></md:IDPSSODescriptor>");
        var rotatingResult =
                controller
                        .importMetadata(
                                new FederationMetadataController.MetadataRequest(
                                        rotating, null, null))
                        .getData();
        var rotatingSummaries = (java.util.List<?>) rotatingResult.get("signingCertificates");
        assertEquals(2, rotatingSummaries.size());
        assertEquals("secondary", ((java.util.Map<?, ?>) rotatingSummaries.get(1)).get("role"));
        assertEquals(
                secondary,
                ((java.util.Map<?, ?>) rotatingResult.get("protocolConfig"))
                        .get("samlSecondaryCert"));

        String redirectMetadata =
                xml.replace(
                        "</md:IDPSSODescriptor>",
                        "<md:SingleLogoutService"
                            + " Binding='urn:oasis:names:tc:SAML:2.0:bindings:HTTP-Redirect'"
                            + " Location='https://idp.test/slo'"
                            + " ResponseLocation='https://idp.test/slo-response'/></md:IDPSSODescriptor>");
        var withLogout =
                controller
                        .importMetadata(
                                new FederationMetadataController.MetadataRequest(
                                        redirectMetadata, null, null))
                        .getData();
        assertEquals(
                "HTTP-Redirect",
                ((java.util.Map<?, ?>) withLogout.get("protocolConfig")).get("samlSloBinding"));
        assertEquals(
                "https://idp.test/slo-response",
                ((java.util.Map<?, ?>) withLogout.get("protocolConfig")).get("samlSloResponseUrl"));

        assertThrows(
                BizException.class,
                () ->
                        controller.importMetadata(
                                new FederationMetadataController.MetadataRequest(
                                        "<!DOCTYPE x [<!ENTITY p SYSTEM 'file:///etc/passwd'>]>"
                                                + xml,
                                        null,
                                        null)));
        String ambiguous =
                "<md:EntitiesDescriptor xmlns:md='urn:oasis:names:tc:SAML:2.0:metadata'>"
                        + xml
                        + xml
                        + "</md:EntitiesDescriptor>";
        assertThrows(
                BizException.class,
                () ->
                        controller.importMetadata(
                                new FederationMetadataController.MetadataRequest(
                                        ambiguous, null, null)));
    }
}
