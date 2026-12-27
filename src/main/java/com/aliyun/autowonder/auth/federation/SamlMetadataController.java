package com.aliyun.autowonder.auth.federation;

import com.aliyun.autowonder.access.SystemAdminService;
import com.aliyun.autowonder.common.result.Result;
import com.aliyun.autowonder.context.AutoWonderContext;

import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * Real deployment SP metadata for a reserved provider ID. No guessed entity IDs or callback URLs.
 */
@RestController
@RequestMapping("/api/platform/federation")
public class SamlMetadataController {
    private final FederationRegistryService registry;
    private final FederationLoginService login;
    private final FederationProperties properties;
    private final SystemAdminService admin;

    public SamlMetadataController(
            FederationRegistryService registry,
            FederationLoginService login,
            FederationProperties properties,
            SystemAdminService admin) {
        this.registry = registry;
        this.login = login;
        this.properties = properties;
        this.admin = admin;
    }

    @GetMapping("/sp-metadata")
    public Result<Map<String, String>> metadata(@RequestParam Long providerId) {
        admin.requireSystemAdmin(
                AutoWonderContext.get().getUserId(),
                "查看 SSO 登录方式",
                "access.admin.federation_denied");
        FederationConnectionDO connection = registry.requireConnection(providerId);
        if (FederationProtocol.parse(connection.getProtocol()) != FederationProtocol.SAML2)
            throw FederationProtocolSettings.invalid("SP metadata requires a SAML connection");
        String acs = login.callbackUrl(connection);
        String entity = properties.getSpEntityId();
        String signing = FederationProtocolSettings.get(connection, "spSigningCertificate", null);
        String key =
                signing == null
                        ? ""
                        : "<md:KeyDescriptor use=\"signing\"><ds:KeyInfo"
                              + " xmlns:ds=\"http://www.w3.org/2000/09/xmldsig#\"><ds:X509Data><ds:X509Certificate>"
                                + escape(
                                        signing.replace("-----BEGIN CERTIFICATE-----", "")
                                                .replace("-----END CERTIFICATE-----", "")
                                                .replaceAll("\\s", ""))
                                + "</ds:X509Certificate></ds:X509Data></ds:KeyInfo></md:KeyDescriptor>";
        String slo =
                "<md:SingleLogoutService Binding=\"urn:oasis:names:tc:SAML:2.0:bindings:HTTP-POST\""
                        + " Location=\""
                        + escape(acs.substring(0, acs.length() - 4) + "/logout/saml")
                        + "\"/><md:SingleLogoutService"
                        + " Binding=\"urn:oasis:names:tc:SAML:2.0:bindings:HTTP-Redirect\""
                        + " Location=\""
                        + escape(acs.substring(0, acs.length() - 4) + "/logout/saml")
                        + "\"/>";
        String xml =
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?><md:EntityDescriptor"
                        + " xmlns:md=\"urn:oasis:names:tc:SAML:2.0:metadata\" entityID=\""
                        + escape(entity)
                        + "\"><md:SPSSODescriptor"
                        + " protocolSupportEnumeration=\"urn:oasis:names:tc:SAML:2.0:protocol\""
                        + " AuthnRequestsSigned=\"false\""
                        + " WantAssertionsSigned=\"true\">"
                        + key
                        + slo
                        + "<md:AssertionConsumerService"
                        + " Binding=\"urn:oasis:names:tc:SAML:2.0:bindings:HTTP-POST\" Location=\""
                        + escape(acs)
                        + "\" index=\"0\" isDefault=\"true\"/>"
                        + "</md:SPSSODescriptor></md:EntityDescriptor>";
        return Result.ok(Map.of("entityId", entity, "acsUrl", acs, "metadataXml", xml));
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;")
                .replace("\"", "&quot;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("'", "&apos;");
    }
}
