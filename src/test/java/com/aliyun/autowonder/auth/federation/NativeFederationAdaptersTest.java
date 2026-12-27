package com.aliyun.autowonder.auth.federation;

import static org.junit.jupiter.api.Assertions.*;

import com.aliyun.autowonder.common.error.BizException;

import org.junit.jupiter.api.Test;

import java.util.Map;

class NativeFederationAdaptersTest {
    @Test
    void dingTalkBrowserMapsUnionIdToInternalMemberAndChecksEnterprise() {
        var http =
                new EnterpriseAdaptersTest.ScriptedTransport(
                        "{\"accessToken\":\"app\"}",
                        "{\"accessToken\":\"user\",\"corpId\":\"corp\"}",
                        "{\"unionId\":\"union\"}",
                        "{\"errcode\":0,\"result\":{\"userid\":\"member-7\"}}",
                        "{\"errcode\":0,\"result\":{\"userid\":\"member-7\",\"active\":true,\"name\":\"Ada\"}}");
        var adapter = new NativeFederationAdapters.NativeAdapter(FederationProtocol.DINGTALK, http);
        var c = connection("DINGTALK");
        assertTrue(
                adapter.buildAuthorizationRedirect(c, "https://aw.test/callback", "state")
                        .url()
                        .contains("scope=openid+corpid"));
        var identity =
                adapter.verifyCallback(
                        c,
                        new FederationCallbackContext(
                                "https://aw.test/callback", Map.of("authCode", "temporary")),
                        Map.of());
        assertEquals("member-7", identity.subject());
        assertEquals("corp", identity.issuer());
        assertEquals("Ada", identity.displayName());
        var foreign =
                new EnterpriseAdaptersTest.ScriptedTransport(
                        "{\"accessToken\":\"app\"}",
                        "{\"accessToken\":\"user\",\"corpId\":\"foreign\"}");
        assertThrows(
                BizException.class,
                () ->
                        new NativeFederationAdapters.NativeAdapter(
                                        FederationProtocol.DINGTALK, foreign)
                                .verifyCallback(
                                        c,
                                        new FederationCallbackContext(
                                                "https://aw.test/callback", Map.of("code", "c")),
                                        Map.of()));
    }

    @Test
    void dingTalkWorkbenchUsesInternalMemberIdInsteadOfTrustingBrowserClaims() {
        var http =
                new EnterpriseAdaptersTest.ScriptedTransport(
                        "{\"accessToken\":\"app\"}",
                        "{\"errcode\":0,\"result\":{\"userid\":\"member-7\"}}",
                        "{\"errcode\":0,\"result\":{\"userid\":\"member-7\",\"active\":true}}");
        var identity =
                new NativeFederationAdapters.NativeAdapter(FederationProtocol.DINGTALK, http)
                        .verifyCallback(
                                connection("DINGTALK"),
                                new FederationCallbackContext(
                                        "https://aw.test/callback",
                                        Map.of("code", "code", "userid", "attacker")),
                                Map.of("entry", "workbench"));
        assertEquals("member-7", identity.subject());
    }

    @Test
    void feishuChecksTenantAndDefaultsToTenantUserId() {
        var http =
                new EnterpriseAdaptersTest.ScriptedTransport(
                        "{\"code\":0,\"access_token\":\"user\"}",
                        "{\"code\":0,\"data\":{\"tenant_key\":\"corp\",\"user_id\":\"member-7\",\"open_id\":\"open-7\"}}");
        var adapter = new NativeFederationAdapters.NativeAdapter(FederationProtocol.FEISHU, http);
        var identity =
                adapter.verifyCallback(
                        connection("FEISHU"),
                        new FederationCallbackContext(
                                "https://aw.test/callback", Map.of("code", "code")),
                        Map.of());
        assertEquals("member-7", identity.subject());
        var missing =
                new EnterpriseAdaptersTest.ScriptedTransport(
                        "{\"code\":0,\"access_token\":\"user\"}",
                        "{\"code\":0,\"data\":{\"tenant_key\":\"corp\",\"open_id\":\"open-7\"}}");
        assertThrows(
                BizException.class,
                () ->
                        new NativeFederationAdapters.NativeAdapter(
                                        FederationProtocol.FEISHU, missing)
                                .verifyCallback(
                                        connection("FEISHU"),
                                        new FederationCallbackContext(
                                                "https://aw.test/callback", Map.of("code", "code")),
                                        Map.of()));
    }

    @Test
    void wecomRejectsExternalContactAndDisabledMember() {
        var external =
                new EnterpriseAdaptersTest.ScriptedTransport(
                        "{\"errcode\":0,\"access_token\":\"app\"}",
                        "{\"errcode\":0,\"openid\":\"external\"}");
        assertThrows(
                BizException.class,
                () ->
                        new NativeFederationAdapters.NativeAdapter(
                                        FederationProtocol.WECOM, external)
                                .verifyCallback(
                                        connection("WECOM"),
                                        new FederationCallbackContext(
                                                "https://aw.test/callback", Map.of("code", "code")),
                                        Map.of()));
        var disabled =
                new EnterpriseAdaptersTest.ScriptedTransport(
                        "{\"errcode\":0,\"access_token\":\"app\"}",
                        "{\"errcode\":0,\"userid\":\"member\"}",
                        "{\"errcode\":0,\"userid\":\"member\",\"status\":2}");
        assertThrows(
                BizException.class,
                () ->
                        new NativeFederationAdapters.NativeAdapter(
                                        FederationProtocol.WECOM, disabled)
                                .verifyCallback(
                                        connection("WECOM"),
                                        new FederationCallbackContext(
                                                "https://aw.test/callback", Map.of("code", "code")),
                                        Map.of()));
    }

    private static FederationConnectionDO connection(String protocol) {
        var c = new FederationConnectionDO();
        c.setId(7L);
        c.setIssuer("corp");
        c.setClientId("client");
        c.setClientSecret("secret");
        c.setProtocol(protocol);
        c.setProtocolConfig("{\"agentId\":\"agent\"}");
        return c;
    }
}
