package com.aliyun.autowonder.auth.federation;

import static org.junit.jupiter.api.Assertions.*;

import com.aliyun.autowonder.common.error.BizException;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

class FederationProtocolSettingsBranchTest {

    @Test
    void readRejectsNonObjectNonStringAndMalformedJson() {
        var c = connection("OIDC");
        c.setProtocolConfig(null);
        assertTrue(FederationProtocolSettings.read(c).isEmpty());
        c.setProtocolConfig("   ");
        assertTrue(FederationProtocolSettings.read(c).isEmpty());

        c.setProtocolConfig("[1,2]");
        assertThrows(BizException.class, () -> FederationProtocolSettings.read(c));
        c.setProtocolConfig("\"text\"");
        assertThrows(BizException.class, () -> FederationProtocolSettings.read(c));
        c.setProtocolConfig("{\"agentId\":5}");
        assertThrows(BizException.class, () -> FederationProtocolSettings.read(c));
        c.setProtocolConfig("{not-json");
        assertThrows(BizException.class, () -> FederationProtocolSettings.read(c));
    }

    @Test
    void serializeEnforcesAllowListSizeNullValueAndLengthLimit() {
        assertNull(FederationProtocolSettings.serialize(null));
        Map<String, String> valid = new LinkedHashMap<>();
        valid.put("strictIssuer", "true");
        assertTrue(FederationProtocolSettings.serialize(valid).contains("strictIssuer"));

        Map<String, String> tooMany = new LinkedHashMap<>();
        for (int i = 0; i < 25; i++) {
            tooMany.put("key" + i, "v");
        }
        assertThrows(BizException.class, () -> FederationProtocolSettings.serialize(tooMany));

        assertThrows(
                BizException.class,
                () -> FederationProtocolSettings.serialize(Map.of("unknownKey", "v")));
        Map<String, String> nullValue = new LinkedHashMap<>();
        nullValue.put("agentId", null);
        assertThrows(BizException.class, () -> FederationProtocolSettings.serialize(nullValue));
        assertThrows(
                BizException.class,
                () -> FederationProtocolSettings.serialize(Map.of("agentId", "a".repeat(16385))));
    }

    @Test
    void getTrimsAndFallsBackForMissingOrBlankValues() {
        var c = connection("OIDC");
        c.setProtocolConfig("{\"agentId\":\"  agent-1  \",\"entry\":\"   \"}");
        assertEquals("agent-1", FederationProtocolSettings.get(c, "agentId", "fallback"));
        assertEquals("fallback", FederationProtocolSettings.get(c, "entry", "fallback"));
        assertEquals("fallback", FederationProtocolSettings.get(c, "missing", "fallback"));
    }

    @Test
    void globalSettingsRejectUnsupportedClientAuthPkceAndSamlBinding() {
        var auth = connection("OIDC");
        auth.setProtocolConfig("{\"clientAuthentication\":\"private_key_jwt\"}");
        assertThrows(
                BizException.class,
                () -> FederationProtocolSettings.validate(auth, FederationProtocol.OIDC));

        var pkce = connection("OIDC");
        pkce.setProtocolConfig("{\"pkceEnabled\":\"yes\"}");
        assertThrows(
                BizException.class,
                () -> FederationProtocolSettings.validate(pkce, FederationProtocol.OIDC));

        var slo = connection("SAML2");
        slo.setProtocolConfig("{\"samlSloBinding\":\"SOAP\"}");
        assertThrows(
                BizException.class,
                () -> FederationProtocolSettings.validate(slo, FederationProtocol.SAML2));
    }

    @Test
    void oauth2RequiresHttpsEndpointsClientCredentialsAndClaimPaths() {
        var valid = oauth();
        assertDoesNotThrow(
                () -> FederationProtocolSettings.validate(valid, FederationProtocol.OAUTH2));

        var httpAuthorize = oauth();
        httpAuthorize.setOidcAuthorizeUrl("http://idp.test/authorize");
        assertThrows(
                BizException.class,
                () -> FederationProtocolSettings.validate(httpAuthorize, FederationProtocol.OAUTH2));

        var badUserInfo = oauth();
        badUserInfo.setProtocolConfig("{\"userInfoUrl\":\"http://idp.test/userinfo\"}");
        assertThrows(
                BizException.class,
                () -> FederationProtocolSettings.validate(badUserInfo, FederationProtocol.OAUTH2));

        var missingClient = oauth();
        missingClient.setClientId(" ");
        assertThrows(
                BizException.class,
                () -> FederationProtocolSettings.validate(missingClient, FederationProtocol.OAUTH2));

        var missingSecret = oauth();
        missingSecret.setClientSecret(null);
        assertThrows(
                BizException.class,
                () -> FederationProtocolSettings.validate(missingSecret, FederationProtocol.OAUTH2));

        var missingTenant = oauth();
        missingTenant.setProtocolConfig("{}");
        assertThrows(
                BizException.class,
                () -> FederationProtocolSettings.validate(missingTenant, FederationProtocol.OAUTH2));

        var badClaimPath = oauth();
        badClaimPath.setSubjectClaim("sub;drop");
        assertThrows(
                BizException.class,
                () -> FederationProtocolSettings.validate(badClaimPath, FederationProtocol.OAUTH2));

        var badNameClaim = oauth();
        badNameClaim.setNameClaim("1bad");
        assertThrows(
                BizException.class,
                () -> FederationProtocolSettings.validate(badNameClaim, FederationProtocol.OAUTH2));

        var badEmailClaim = oauth();
        badEmailClaim.setEmailClaim("a..b");
        assertThrows(
                BizException.class,
                () -> FederationProtocolSettings.validate(badEmailClaim, FederationProtocol.OAUTH2));

        var noOptionalClaims = oauth();
        noOptionalClaims.setNameClaim(null);
        noOptionalClaims.setEmailClaim(null);
        assertDoesNotThrow(
                () -> FederationProtocolSettings.validate(noOptionalClaims, FederationProtocol.OAUTH2));
    }

    @Test
    void casRequiresHttpsAuthorizeAndTokenUrls() {
        var valid = connection("CAS");
        valid.setOidcAuthorizeUrl("https://cas.test/authorize");
        valid.setOidcTokenUrl("https://cas.test/validate");
        assertDoesNotThrow(
                () -> FederationProtocolSettings.validate(valid, FederationProtocol.CAS));

        var badToken = connection("CAS");
        badToken.setOidcAuthorizeUrl("https://cas.test/authorize");
        badToken.setOidcTokenUrl("http://cas.test/validate");
        assertThrows(
                BizException.class,
                () -> FederationProtocolSettings.validate(badToken, FederationProtocol.CAS));
    }

    @Test
    void nativeProtocolsRequireCredentialsAgentIdAndFeishuSubjectType() {
        for (FederationProtocol protocol :
                new FederationProtocol[] {
                    FederationProtocol.DINGTALK,
                    FederationProtocol.FEISHU,
                    FederationProtocol.WECOM
                }) {
            var missingClient = connection(protocol.name());
            missingClient.setClientId(null);
            missingClient.setProtocolConfig("{\"agentId\":\"agent\"}");
            assertThrows(
                    BizException.class,
                    () -> FederationProtocolSettings.validate(missingClient, protocol));

            var missingSecret = connection(protocol.name());
            missingSecret.setClientSecret(" ");
            missingSecret.setProtocolConfig("{\"agentId\":\"agent\"}");
            assertThrows(
                    BizException.class,
                    () -> FederationProtocolSettings.validate(missingSecret, protocol));
        }
        var wecomWithoutAgent = connection("WECOM");
        wecomWithoutAgent.setProtocolConfig("{}");
        assertThrows(
                BizException.class,
                () -> FederationProtocolSettings.validate(wecomWithoutAgent, FederationProtocol.WECOM));

        var feishuBad = connection("FEISHU");
        feishuBad.setSubjectClaim("union_id");
        assertThrows(
                BizException.class,
                () -> FederationProtocolSettings.validate(feishuBad, FederationProtocol.FEISHU));
        for (String subject : new String[] {"user_id", "open_id", null}) {
            var feishu = connection("FEISHU");
            feishu.setSubjectClaim(subject);
            assertDoesNotThrow(
                    () -> FederationProtocolSettings.validate(feishu, FederationProtocol.FEISHU));
        }
    }

    @Test
    void directorySettingsValidateLdapsUrlFilterAndImmutableSubject() {
        assertDoesNotThrow(
                () -> FederationProtocolSettings.validate(directory("LDAP"), FederationProtocol.LDAP));
        assertDoesNotThrow(
                () -> FederationProtocolSettings.validate(directory("AD"), FederationProtocol.AD));

        for (String url :
                new String[] {
                    "ldap://ldap.internal:389",
                    "ldaps://user:pw@ldap.internal:636",
                    "ldaps://ldap.internal:636?x=1",
                    "ldaps://ldap.internal:636#frag",
                    "ldaps://ldap.internal:636/base"
                }) {
            var c = directory("LDAP");
            c.setProtocolConfig(
                    "{\"url\":\""
                            + url.replace("\\", "\\\\").replace("\"", "\\\"")
                            + "\",\"baseDn\":\"dc=x\",\"bindDn\":\"cn=r,dc=x\"}");
            assertThrows(
                    BizException.class,
                    () -> FederationProtocolSettings.validate(c, FederationProtocol.LDAP),
                    url);
        }

        var missingBase = directory("LDAP");
        missingBase.setProtocolConfig("{\"url\":\"ldaps://ldap.internal:636\",\"bindDn\":\"cn=r\"}");
        assertThrows(
                BizException.class,
                () -> FederationProtocolSettings.validate(missingBase, FederationProtocol.LDAP));

        var missingBind = directory("LDAP");
        missingBind.setProtocolConfig("{\"url\":\"ldaps://ldap.internal:636\",\"baseDn\":\"dc=x\"}");
        assertThrows(
                BizException.class,
                () -> FederationProtocolSettings.validate(missingBind, FederationProtocol.LDAP));

        var missingSecret = directory("LDAP");
        missingSecret.setClientSecret(null);
        assertThrows(
                BizException.class,
                () -> FederationProtocolSettings.validate(missingSecret, FederationProtocol.LDAP));

        for (String filter : new String[] {"(uid=alice)", "(uid={0})(cn={0})", "(uid={0}{1})"}) {
            var c = directory("LDAP");
            c.setProtocolConfig(
                    "{\"url\":\"ldaps://ldap.internal:636\",\"baseDn\":\"dc=x\",\"bindDn\":\"cn=r\","
                            + "\"userFilter\":\"" + filter + "\"}");
            assertThrows(
                    BizException.class,
                    () -> FederationProtocolSettings.validate(c, FederationProtocol.LDAP));
        }

        var wrongSubject = directory("AD");
        wrongSubject.setProtocolConfig(
                "{\"url\":\"ldaps://ldap.internal:636\",\"baseDn\":\"dc=x\",\"bindDn\":\"cn=r\","
                        + "\"subjectAttribute\":\"entryUUID\"}");
        assertThrows(
                BizException.class,
                () -> FederationProtocolSettings.validate(wrongSubject, FederationProtocol.AD));
    }

    @Test
    void httpsRejectsMissingSchemeUserInfoFragmentAndMalformedUri() {
        assertThrows(BizException.class, () -> FederationProtocolSettings.https(null));
        assertThrows(BizException.class, () -> FederationProtocolSettings.https(" "));
        assertThrows(BizException.class, () -> FederationProtocolSettings.https("http://idp.test/x"));
        assertThrows(
                BizException.class,
                () -> FederationProtocolSettings.https("https://user:pw@idp.test/x"));
        assertThrows(
                BizException.class, () -> FederationProtocolSettings.https("https://idp.test/x#frag"));
        assertThrows(
                BizException.class, () -> FederationProtocolSettings.https("https://[::1"));
        assertEquals("idp.test", FederationProtocolSettings.https("https://idp.test/x").getHost());
    }

    @Test
    void identifierComparisonHonoursStrictIssuerAndTrailingSlashes() {
        var c = connection("OIDC");
        c.setProtocolConfig("{\"strictIssuer\":\"false\"}");
        assertTrue(
                FederationProtocolSettings.identifierEquals(c, "https://idp.test/", "https://idp.test"));
        assertTrue(
                FederationProtocolSettings.identifierEquals(c, "https://idp.test", "https://idp.test///"));
        c.setProtocolConfig("{\"strictIssuer\":\"true\"}");
        assertFalse(
                FederationProtocolSettings.identifierEquals(c, "https://idp.test/", "https://idp.test"));
        assertTrue(
                FederationProtocolSettings.identifierEquals(c, "https://idp.test", "https://idp.test"));
        assertFalse(FederationProtocolSettings.identifierEquals(c, null, "https://idp.test"));
        assertFalse(FederationProtocolSettings.identifierEquals(c, "https://idp.test", null));
    }

    @Test
    void requiredAndPathValidateClaimGrammar() {
        assertEquals("v", FederationProtocolSettings.required("v"));
        assertThrows(BizException.class, () -> FederationProtocolSettings.required(null));
        assertThrows(BizException.class, () -> FederationProtocolSettings.required("  "));
        assertDoesNotThrow(() -> FederationProtocolSettings.path("sub"));
        assertDoesNotThrow(() -> FederationProtocolSettings.path("a.b_c.d-1"));
        assertThrows(BizException.class, () -> FederationProtocolSettings.path(""));
        assertThrows(BizException.class, () -> FederationProtocolSettings.path("a..b"));
        assertThrows(
                BizException.class,
                () -> FederationProtocolSettings.path("a.b.c.d.e.f.g.h.i.j"));
    }

    private static FederationConnectionDO oauth() {
        var c = connection("OAUTH2");
        c.setOidcAuthorizeUrl("https://idp.test/authorize");
        c.setOidcTokenUrl("https://idp.test/token");
        c.setClientId("client");
        c.setClientSecret("secret");
        c.setSubjectClaim("sub");
        c.setNameClaim("name");
        c.setEmailClaim("email");
        c.setProtocolConfig("{\"tenantClaim\":\"tenant\",\"userInfoUrl\":\"https://idp.test/userinfo\"}");
        return c;
    }

    private static FederationConnectionDO directory(String protocol) {
        var c = connection(protocol);
        c.setProtocolConfig(
                "{\"url\":\"ldaps://ldap.internal:636\",\"baseDn\":\"dc=example\",\"bindDn\":\"cn=reader,dc=example\"}");
        return c;
    }

    private static FederationConnectionDO connection(String protocol) {
        var c = new FederationConnectionDO();
        c.setId(7L);
        c.setProtocol(protocol);
        c.setIssuer("https://idp.test");
        c.setClientId("client");
        c.setClientSecret("secret");
        c.setSubjectClaim("sub");
        c.setProtocolConfig("{}");
        return c;
    }
}
