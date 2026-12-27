package com.aliyun.autowonder.auth.federation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.access.SystemAdminService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.common.result.Result;
import com.aliyun.autowonder.context.AutoWonderContext;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

class SamlMetadataControllerEndpointTest {
    private final FederationRegistryService registry = mock(FederationRegistryService.class);
    private final FederationLoginService login = mock(FederationLoginService.class);
    private final FederationProperties properties = new FederationProperties();
    private final SystemAdminService admin = mock(SystemAdminService.class);
    private final SamlMetadataController controller =
            new SamlMetadataController(registry, login, properties, admin);

    @BeforeEach
    void setUp() {
        AutoWonderContext.get().setUserId(42L);
    }

    @AfterEach
    void tearDown() {
        AutoWonderContext.destroy();
    }

    @Test
    void metadataWithoutSigningCertificateBuildsMinimalDescriptor() {
        FederationConnectionDO connection = connection("SAML2");
        when(registry.requireConnection(7L)).thenReturn(connection);
        when(login.callbackUrl(connection)).thenReturn("https://aw.test/api/auth/sso/7/acs");
        properties.setSpEntityId("sp-entity");

        Result<Map<String, String>> result = controller.metadata(7L);

        Map<String, String> data = result.getData();
        assertEquals("sp-entity", data.get("entityId"));
        assertEquals("https://aw.test/api/auth/sso/7/acs", data.get("acsUrl"));
        String xml = data.get("metadataXml");
        assertTrue(xml.contains("entityID=\"sp-entity\""));
        assertTrue(xml.contains("Location=\"https://aw.test/api/auth/sso/7/acs\""));
        assertTrue(
                xml.contains("Location=\"https://aw.test/api/auth/sso/7/logout/saml\""));
        assertFalse(xml.contains("KeyDescriptor"));
        verify(admin).requireSystemAdmin(42L, "查看 SSO 登录方式", "access.admin.federation_denied");
        verify(registry).requireConnection(7L);
        verify(login).callbackUrl(connection);
    }

    @Test
    void metadataEscapesEntityAndUrlsAndIncludesSigningCertificate() {
        FederationConnectionDO connection = connection("SAML2");
        connection.setProtocolConfig(
                "{\"spSigningCertificate\":\"-----BEGIN CERTIFICATE-----\\nAQID\\n-----END CERTIFICATE-----\"}");
        when(registry.requireConnection(7L)).thenReturn(connection);
        when(login.callbackUrl(connection)).thenReturn("https://aw.test/cb&x=acs");
        properties.setSpEntityId("sp&<>\"'");

        Map<String, String> data = controller.metadata(7L).getData();

        assertEquals("sp&<>\"'", data.get("entityId"));
        String xml = data.get("metadataXml");
        assertTrue(xml.contains("entityID=\"sp&amp;&lt;&gt;&quot;&apos;\""));
        assertTrue(
                xml.contains(
                        "<md:KeyDescriptor use=\"signing\"><ds:KeyInfo"
                                + " xmlns:ds=\"http://www.w3.org/2000/09/xmldsig#\"><ds:X509Data><ds:X509Certificate>AQID</ds:X509Certificate>"));
        assertTrue(xml.contains("Location=\"https://aw.test/cb&amp;x=acs\""));
        assertTrue(
                xml.contains("Location=\"https://aw.test/cb&amp;x/logout/saml\""));
    }

    @Test
    void metadataRejectsNonSamlConnection() {
        FederationConnectionDO connection = connection("OIDC");
        when(registry.requireConnection(7L)).thenReturn(connection);

        assertThrows(BizException.class, () -> controller.metadata(7L));
        verifyNoInteractions(login);

        connection.setProtocol("unknown");
        assertThrows(BizException.class, () -> controller.metadata(7L));
        verify(admin, times(2))
                .requireSystemAdmin(42L, "查看 SSO 登录方式", "access.admin.federation_denied");
    }

    @Test
    void metadataIsAdminGatedBeforeRegistryLookup() {
        doThrow(new BizException(ErrorCode.NO_PERMISSION))
                .when(admin)
                .requireSystemAdmin(42L, "查看 SSO 登录方式", "access.admin.federation_denied");

        assertThrows(BizException.class, () -> controller.metadata(7L));

        verifyNoInteractions(registry, login);
    }

    private static FederationConnectionDO connection(String protocol) {
        FederationConnectionDO connection = new FederationConnectionDO();
        connection.setId(7L);
        connection.setProtocol(protocol);
        return connection;
    }
}
