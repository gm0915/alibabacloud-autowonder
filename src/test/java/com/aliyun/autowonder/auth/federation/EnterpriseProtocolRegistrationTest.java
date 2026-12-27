package com.aliyun.autowonder.auth.federation;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class EnterpriseProtocolRegistrationTest {
    @Test
    void registersNativeAndEnterpriseProtocolsWithoutReinterpretingLegacyValues() {
        for (String name :
                new String[] {"DINGTALK", "FEISHU", "WECOM", "OAUTH2", "CAS", "LDAP", "AD"}) {
            assertNotNull(FederationProtocol.parse(name), name);
        }
        assertEquals(FederationProtocol.OIDC, FederationProtocol.parse(" oidc "));
        assertEquals(FederationProtocol.SAML2, FederationProtocol.parse("saml2"));
        assertNull(FederationProtocol.parse("DIRECTORY_ONLY"));
    }
}
