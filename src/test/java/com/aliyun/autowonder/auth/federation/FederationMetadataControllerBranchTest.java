package com.aliyun.autowonder.auth.federation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.access.SystemAdminService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.json.JSON;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;

class FederationMetadataControllerBranchTest {
    private String cert;
    private String secondCert;
    private String thirdCert;
    private FederationHttpTransport transport;
    private FederationMetadataController controller;

    @BeforeEach
    void setUp() throws Exception {
        cert = strip(FederationTestKeys.certificatePem());
        secondCert = strip(FederationTestKeys.unrelatedCertificatePem());
        thirdCert = strip(FederationTestKeys.unrelatedCertificatePem());
        transport = mock(FederationHttpTransport.class);
        controller =
                new FederationMetadataController(
                        transport,
                        EnterpriseAdaptersTest.policy(),
                        mock(SystemAdminService.class));
    }

    @Test
    void discoveryHandlesTrailingSlashOptionalLogoutAndAuthenticationMethods() throws Exception {
        when(transport.get(
                        eq("https://idp.test/.well-known/openid-configuration"),
                        eq(Map.of("Accept", "application/json"))))
                .thenReturn(
                        "{\"issuer\":\"https://idp.test/\",\"authorization_endpoint\":\"https://idp.test/auth\","
                                + "\"token_endpoint\":\"https://idp.test/token\",\"jwks_uri\":\"https://idp.test/jwks\","
                                + "\"end_session_endpoint\":\"https://idp.test/logout\","
                                + "\"token_endpoint_auth_methods_supported\":[\"client_secret_post\",\"client_secret_basic\",\"private_key_jwt\"]}");

        Map<String, Object> result =
                controller
                        .discover(
                                new FederationMetadataController.DiscoveryRequest(
                                        "https://idp.test/"))
                        .getData();

        assertEquals("https://idp.test/", result.get("issuer"));
        assertEquals("https://idp.test/jwks", result.get("oidcJwksUrl"));
        assertEquals(
                Map.of("oidcEndSessionUrl", "https://idp.test/logout"),
                result.get("protocolConfig"));
        assertEquals(
                List.of("client_secret_post", "client_secret_basic"),
                result.get("clientAuthenticationMethods"));
    }

    @Test
    void discoveryReportsEmptySupportedMethodsWhenNoneMatchAndRejectsBadEndpoints() throws Exception {
        when(transport.get(
                        eq("https://idp.test/.well-known/openid-configuration"),
                        eq(Map.of("Accept", "application/json"))))
                .thenReturn(
                        "{\"issuer\":\"https://idp.test\",\"authorization_endpoint\":\"https://idp.test/auth\","
                                + "\"token_endpoint\":\"https://idp.test/token\",\"jwks_uri\":\"https://idp.test/jwks\","
                                + "\"token_endpoint_auth_methods_supported\":[\"private_key_jwt\"]}");
        Map<String, Object> result =
                controller
                        .discover(
                                new FederationMetadataController.DiscoveryRequest(
                                        "https://idp.test"))
                        .getData();
        assertEquals(List.of(), result.get("clientAuthenticationMethods"));

        when(transport.get(
                        eq("https://idp.test/.well-known/openid-configuration"),
                        eq(Map.of("Accept", "application/json"))))
                .thenReturn(
                        "{\"issuer\":\"https://idp.test\",\"authorization_endpoint\":\"https://idp.test/auth\","
                                + "\"token_endpoint\":\"https://idp.test/token\"}");
        assertThrows(
                BizException.class,
                () ->
                        controller.discover(
                                new FederationMetadataController.DiscoveryRequest(
                                        "https://idp.test")));

        when(transport.get(
                        eq("https://idp.test/.well-known/openid-configuration"),
                        eq(Map.of("Accept", "application/json"))))
                .thenReturn(
                        "{\"issuer\":\"https://idp.test\",\"authorization_endpoint\":\"http://idp.test/auth\","
                                + "\"token_endpoint\":\"https://idp.test/token\",\"jwks_uri\":\"https://idp.test/jwks\"}");
        assertThrows(
                BizException.class,
                () ->
                        controller.discover(
                                new FederationMetadataController.DiscoveryRequest(
                                        "https://idp.test")));

        when(transport.get(
                        eq("https://idp.test/.well-known/openid-configuration"),
                        eq(Map.of("Accept", "application/json"))))
                .thenReturn(
                        "{\"issuer\":\"https://idp.test\",\"authorization_endpoint\":\"https://idp.test/auth\","
                                + "\"token_endpoint\":\"https://idp.test/token\",\"jwks_uri\":\"https://idp.test/jwks\","
                                + "\"end_session_endpoint\":\"http://idp.test/logout\"}");
        assertThrows(
                BizException.class,
                () ->
                        controller.discover(
                                new FederationMetadataController.DiscoveryRequest(
                                        "https://idp.test")));
    }

    @Test
    void discoveryTransportFailureBecomesConfigInvalid() throws Exception {
        when(transport.get(anyString(), any())).thenThrow(new IOException("offline"));
        BizException error =
                assertThrows(
                        BizException.class,
                        () ->
                                controller.discover(
                                        new FederationMetadataController.DiscoveryRequest(
                                                "https://idp.test")));
        assertNotNull(error.getCode());
    }

    @Test
    void importMetadataFetchesUrlAndRejectsRetrievalFailureAndOversizeXml() throws Exception {
        String xml = metadata("https://idp.test/entity", sso("HTTP-Redirect", "https://idp.test/sso"), signing(cert), "");
        when(transport.get(
                        eq("https://idp.test/metadata"),
                        eq(Map.of("Accept", "application/samlmetadata+xml, application/xml"))))
                .thenReturn(xml);
        Map<String, Object> result =
                controller
                        .importMetadata(
                                new FederationMetadataController.MetadataRequest(
                                        null, "https://idp.test/metadata", null))
                        .getData();
        assertEquals("https://idp.test/entity", result.get("issuer"));

        when(transport.get(anyString(), any())).thenThrow(new IOException("offline"));
        assertThrows(
                BizException.class,
                () ->
                        controller.importMetadata(
                                new FederationMetadataController.MetadataRequest(
                                        null, "https://idp.test/metadata", null)));

        assertThrows(
                BizException.class,
                () ->
                        controller.importMetadata(
                                new FederationMetadataController.MetadataRequest(
                                        "x".repeat(2 * 1024 * 1024 + 1), null, null)));
    }

    @Test
    void importMetadataSupportsEntitiesDescriptorAndEntityIdSelection() {
        String entity = metadata("https://idp.test/entity", sso("HTTP-Redirect", "https://idp.test/sso"), signing(cert), "");
        String wrapper =
                "<md:EntitiesDescriptor xmlns:md='urn:oasis:names:tc:SAML:2.0:metadata'>"
                        + entity
                        + "</md:EntitiesDescriptor>";
        Map<String, Object> result =
                controller
                        .importMetadata(
                                new FederationMetadataController.MetadataRequest(
                                        wrapper, null, "https://idp.test/entity"))
                        .getData();
        assertEquals("https://idp.test/entity", result.get("issuer"));

        assertThrows(
                BizException.class,
                () ->
                        controller.importMetadata(
                                new FederationMetadataController.MetadataRequest(
                                        wrapper, null, "https://other.test/entity")));

        String twoEntities = wrapper.replace("</md:EntitiesDescriptor>", entity + "</md:EntitiesDescriptor>");
        assertThrows(
                BizException.class,
                () ->
                        controller.importMetadata(
                                new FederationMetadataController.MetadataRequest(
                                        twoEntities, null, null)));

        String unknownRoot = "<md:Other xmlns:md='urn:oasis:names:tc:SAML:2.0:metadata'/>";
        assertThrows(
                BizException.class,
                () ->
                        controller.importMetadata(
                                new FederationMetadataController.MetadataRequest(
                                        unknownRoot, null, null)));
    }

    @Test
    void importMetadataRequiresExactlyOneIdpAndOneRedirectSso() {
        String noIdp =
                "<md:EntityDescriptor xmlns:md='urn:oasis:names:tc:SAML:2.0:metadata' entityID='https://idp.test/entity'/>";
        assertThrows(
                BizException.class,
                () ->
                        controller.importMetadata(
                                new FederationMetadataController.MetadataRequest(
                                        noIdp, null, null)));

        String twoIdps =
                metadata(
                        "https://idp.test/entity",
                        sso("HTTP-Redirect", "https://idp.test/sso"),
                        signing(cert),
                        "")
                        .replace(
                                "</md:IDPSSODescriptor>",
                                "</md:IDPSSODescriptor><md:IDPSSODescriptor/>");
        assertThrows(
                BizException.class,
                () ->
                        controller.importMetadata(
                                new FederationMetadataController.MetadataRequest(
                                        twoIdps, null, null)));

        String postOnly =
                metadata(
                        "https://idp.test/entity",
                        sso("HTTP-POST", "https://idp.test/sso"),
                        signing(cert),
                        "");
        assertThrows(
                BizException.class,
                () ->
                        controller.importMetadata(
                                new FederationMetadataController.MetadataRequest(
                                        postOnly, null, null)));

        String twoRedirects =
                metadata(
                        "https://idp.test/entity",
                        sso("HTTP-Redirect", "https://idp.test/sso")
                                + sso("HTTP-Redirect", "https://idp.test/sso2"),
                        signing(cert),
                        "");
        assertThrows(
                BizException.class,
                () ->
                        controller.importMetadata(
                                new FederationMetadataController.MetadataRequest(
                                        twoRedirects, null, null)));
    }

    @Test
    void importMetadataValidatesAndCountsSigningCertificates() {
        String invalidCert =
                metadata(
                        "https://idp.test/entity",
                        sso("HTTP-Redirect", "https://idp.test/sso"),
                        "<md:KeyDescriptor use='signing'><ds:KeyInfo><ds:X509Data>"
                                + "<ds:X509Certificate>!!!not-base64!!!</ds:X509Certificate>"
                                + "</ds:X509Data></ds:KeyInfo></md:KeyDescriptor>",
                        "");
        assertThrows(
                BizException.class,
                () ->
                        controller.importMetadata(
                                new FederationMetadataController.MetadataRequest(
                                        invalidCert, null, null)));

        String noCerts =
                metadata(
                        "https://idp.test/entity",
                        sso("HTTP-Redirect", "https://idp.test/sso"),
                        "<md:KeyDescriptor use='signing'/>",
                        "");
        assertThrows(
                BizException.class,
                () ->
                        controller.importMetadata(
                                new FederationMetadataController.MetadataRequest(
                                        noCerts, null, null)));

        String encryptedOnly =
                metadata(
                        "https://idp.test/entity",
                        sso("HTTP-Redirect", "https://idp.test/sso"),
                        "<md:KeyDescriptor use='encryption'><ds:KeyInfo><ds:X509Data>"
                                + "<ds:X509Certificate>"
                                + cert
                                + "</ds:X509Certificate></ds:X509Data></ds:KeyInfo></md:KeyDescriptor>",
                        "");
        assertThrows(
                BizException.class,
                () ->
                        controller.importMetadata(
                                new FederationMetadataController.MetadataRequest(
                                        encryptedOnly, null, null)));

        String duplicate =
                metadata(
                        "https://idp.test/entity",
                        sso("HTTP-Redirect", "https://idp.test/sso"),
                        signing(cert).replace("use='signing'", "use=''") + signing(cert),
                        "");
        Map<String, Object> deduped =
                controller
                        .importMetadata(
                                new FederationMetadataController.MetadataRequest(
                                        duplicate, null, null))
                        .getData();
        assertEquals(1, ((List<?>) deduped.get("signingCertificates")).size());

        String threeCerts =
                metadata(
                        "https://idp.test/entity",
                        sso("HTTP-Redirect", "https://idp.test/sso"),
                        signing(cert) + signing(secondCert) + signing(thirdCert),
                        "");
        assertThrows(
                BizException.class,
                () ->
                        controller.importMetadata(
                                new FederationMetadataController.MetadataRequest(
                                        threeCerts, null, null)));
    }

    @Test
    void importMetadataSelectsLogoutEndpointAndValidatesBindings() {
        String bothBindings =
                metadata(
                        "https://idp.test/entity",
                        sso("HTTP-Redirect", "https://idp.test/sso"),
                        signing(cert),
                        slo("HTTP-Redirect", "https://idp.test/slo", "https://idp.test/slo-response")
                                + slo("HTTP-POST", "https://idp.test/slo-post", ""));
        Map<String, Object> redirectDefault =
                controller
                        .importMetadata(
                                new FederationMetadataController.MetadataRequest(
                                        bothBindings, null, null))
                        .getData();
        Map<?, ?> redirectSettings = (Map<?, ?>) redirectDefault.get("protocolConfig");
        assertEquals("https://idp.test/slo", redirectSettings.get("samlSloUrl"));
        assertEquals("HTTP-Redirect", redirectSettings.get("samlSloBinding"));
        assertEquals("https://idp.test/slo-response", redirectSettings.get("samlSloResponseUrl"));

        Map<String, Object> selectedPost =
                controller
                        .importMetadata(
                                new FederationMetadataController.MetadataRequest(
                                        bothBindings,
                                        null,
                                        null,
                                        "HTTP-POST"))
                        .getData();
        Map<?, ?> postSettings = (Map<?, ?>) selectedPost.get("protocolConfig");
        assertEquals("https://idp.test/slo-post", postSettings.get("samlSloUrl"));
        assertEquals("HTTP-POST", postSettings.get("samlSloBinding"));
        assertFalse(postSettings.containsKey("samlSloResponseUrl"));

        assertThrows(
                BizException.class,
                () ->
                        controller.importMetadata(
                                new FederationMetadataController.MetadataRequest(
                                        bothBindings,
                                        null,
                                        null,
                                        "SOAP")));
        assertThrows(
                BizException.class,
                () ->
                        controller.importMetadata(
                                new FederationMetadataController.MetadataRequest(
                                        metadata(
                                                "https://idp.test/entity",
                                                sso("HTTP-Redirect", "https://idp.test/sso"),
                                                signing(cert),
                                                slo("HTTP-POST", "https://idp.test/slo", "")),
                                        null,
                                        null,
                                        "HTTP-Redirect")));

        String duplicateSlo =
                metadata(
                        "https://idp.test/entity",
                        sso("HTTP-Redirect", "https://idp.test/sso"),
                        signing(cert),
                        slo("HTTP-Redirect", "https://idp.test/slo", "")
                                + slo("HTTP-Redirect", "https://idp.test/slo2", ""));
        assertThrows(
                BizException.class,
                () ->
                        controller.importMetadata(
                                new FederationMetadataController.MetadataRequest(
                                        duplicateSlo, null, null)));

        String httpSlo =
                metadata(
                        "https://idp.test/entity",
                        sso("HTTP-Redirect", "https://idp.test/sso"),
                        signing(cert),
                        slo("HTTP-Redirect", "http://idp.test/slo", ""));
        assertThrows(
                BizException.class,
                () ->
                        controller.importMetadata(
                                new FederationMetadataController.MetadataRequest(
                                        httpSlo, null, null)));

        String httpResponse =
                metadata(
                        "https://idp.test/entity",
                        sso("HTTP-Redirect", "https://idp.test/sso"),
                        signing(cert),
                        slo("HTTP-Redirect", "https://idp.test/slo", "http://idp.test/slo-response"));
        assertThrows(
                BizException.class,
                () ->
                        controller.importMetadata(
                                new FederationMetadataController.MetadataRequest(
                                        httpResponse, null, null)));
    }

    @Test
    void storedProtocolConfigJsonIsSerializable() {
        Map<String, String> config = Map.of("samlSloBinding", "HTTP-POST");
        assertTrue(JSON.toJSONString(config).contains("samlSloBinding"));
    }

    private static String metadata(
            String entityId, String ssoEndpoints, String keyDescriptors, String sloEndpoints) {
        return "<md:EntityDescriptor xmlns:md='urn:oasis:names:tc:SAML:2.0:metadata'"
                + " xmlns:ds='http://www.w3.org/2000/09/xmldsig#' entityID='"
                + entityId
                + "'><md:IDPSSODescriptor>"
                + keyDescriptors
                + ssoEndpoints
                + sloEndpoints
                + "</md:IDPSSODescriptor></md:EntityDescriptor>";
    }

    private static String sso(String binding, String location) {
        return "<md:SingleSignOnService Binding='urn:oasis:names:tc:SAML:2.0:bindings:"
                + binding
                + "' Location='"
                + location
                + "'/>";
    }

    private static String slo(String binding, String location, String responseLocation) {
        return "<md:SingleLogoutService Binding='urn:oasis:names:tc:SAML:2.0:bindings:"
                + binding
                + "' Location='"
                + location
                + "'"
                + (responseLocation == null || responseLocation.isBlank()
                        ? ""
                        : " ResponseLocation='" + responseLocation + "'")
                + "/>";
    }

    private static String signing(String cert) {
        return "<md:KeyDescriptor use='signing'><ds:KeyInfo><ds:X509Data><ds:X509Certificate>"
                + cert
                + "</ds:X509Certificate></ds:X509Data></ds:KeyInfo></md:KeyDescriptor>";
    }

    private static String strip(String pem) {
        return pem.replace("-----BEGIN CERTIFICATE-----", "")
                .replace("-----END CERTIFICATE-----", "")
                .replaceAll("\\s", "");
    }
}
