package com.aliyun.autowonder.auth.federation;

import static org.junit.jupiter.api.Assertions.*;

import com.aliyun.autowonder.common.error.BizException;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;

class NativeFederationAdaptersBranchTest {

    @Test
    void beanFactoryMethodsRegisterEachNativeProtocol() {
        var factory = new NativeFederationAdapters();
        var transport = new QueueTransport();
        assertEquals(FederationProtocol.DINGTALK, factory.dingTalkFederationAdapter(transport).protocol());
        assertEquals(FederationProtocol.FEISHU, factory.feishuFederationAdapter(transport).protocol());
        assertEquals(FederationProtocol.WECOM, factory.wecomFederationAdapter(transport).protocol());
    }

    @Test
    void authorizationRedirectValidatesConfigAndBuildsVendorSpecificUrls() {
        var adapter =
                new NativeFederationAdapters.NativeAdapter(
                        FederationProtocol.DINGTALK, new QueueTransport());
        var missing = connection("DINGTALK");
        missing.setClientId(" ");
        assertThrows(
                BizException.class,
                () -> adapter.buildAuthorizationRedirect(missing, "https://aw.test/cb", "s"));

        var wecom =
                new NativeFederationAdapters.NativeAdapter(
                        FederationProtocol.WECOM, new QueueTransport());
        var browser = connection("WECOM");
        browser.setProtocolConfig("{\"agentId\":\"agent-1\"}");
        AuthorizationRedirect browserRedirect =
                wecom.buildAuthorizationRedirect(browser, "https://aw.test/cb", "state");
        assertTrue(
                browserRedirect
                        .url()
                        .startsWith("https://open.work.weixin.qq.com/wwopen/sso/qrConnect?"));
        assertTrue(browserRedirect.url().contains("agentid=agent-1"));

        var workbench = connection("WECOM");
        workbench.setProtocolConfig("{\"agentId\":\"agent-1\",\"entry\":\"workbench\"}");
        AuthorizationRedirect workbenchRedirect =
                wecom.buildAuthorizationRedirect(workbench, "https://aw.test/cb", "state");
        assertTrue(
                workbenchRedirect
                        .url()
                        .startsWith("https://open.weixin.qq.com/connect/oauth2/authorize?"));
        assertTrue(workbenchRedirect.url().endsWith("#wechat_redirect"));
        assertEquals("https://aw.test/cb", workbenchRedirect.stateAttributes().get("redirectUri"));

        var feishu =
                new NativeFederationAdapters.NativeAdapter(
                        FederationProtocol.FEISHU, new QueueTransport());
        var feishuConnection = connection("FEISHU");
        feishuConnection.setScopes("contact:user.base:readonly");
        assertTrue(
                feishu.buildAuthorizationRedirect(feishuConnection, "https://aw.test/cb", "state")
                        .url()
                        .contains("scope=contact%3Auser.base%3Areadonly"));
    }

    @Test
    void verifyCallbackRejectsProviderErrorsMissingCodesAndTransportFailures() {
        var adapter =
                new NativeFederationAdapters.NativeAdapter(
                        FederationProtocol.DINGTALK, new QueueTransport());
        var c = connection("DINGTALK");
        assertThrows(
                BizException.class,
                () ->
                        adapter.verifyCallback(
                                c,
                                new FederationCallbackContext(
                                        "https://aw.test/cb", Map.of("error", "access_denied")),
                                Map.of()));
        assertThrows(
                BizException.class,
                () ->
                        adapter.verifyCallback(
                                c,
                                new FederationCallbackContext("https://aw.test/cb", Map.of()),
                                Map.of()));
        assertThrows(
                BizException.class,
                () ->
                        adapter.verifyCallback(
                                c,
                                new FederationCallbackContext(
                                        "https://aw.test/cb", Map.of("code", "   ")),
                                Map.of()));

        var failing =
                new NativeFederationAdapters.NativeAdapter(
                        FederationProtocol.DINGTALK,
                        new QueueTransport().failWith(new IOException("boom")));
        assertThrows(
                BizException.class,
                () ->
                        failing.verifyCallback(
                                c,
                                new FederationCallbackContext(
                                        "https://aw.test/cb", Map.of("code", "c")),
                                Map.of()));

        var illegal =
                new NativeFederationAdapters.NativeAdapter(
                        FederationProtocol.DINGTALK,
                        new QueueTransport().failWith(new IllegalArgumentException("bad")));
        assertThrows(
                BizException.class,
                () ->
                        illegal.verifyCallback(
                                c,
                                new FederationCallbackContext(
                                        "https://aw.test/cb", Map.of("code", "c")),
                                Map.of()));
    }

    @Test
    void dingTalkRejectsInactiveMismatchedAndMalformedMembers() {
        for (String member :
                new String[] {
                    "{\"errcode\":0,\"result\":{\"userid\":\"other\",\"active\":true}}",
                    "{\"errcode\":0,\"result\":{\"userid\":\"member-7\",\"active\":false}}"
                }) {
            var transport =
                    new QueueTransport()
                            .then("{\"accessToken\":\"app\"}")
                            .then("{\"accessToken\":\"user\",\"corpId\":\"corp\"}")
                            .then("{\"unionId\":\"union\"}")
                            .then("{\"errcode\":0,\"result\":{\"userid\":\"member-7\"}}")
                            .then(member);
            var adapter =
                    new NativeFederationAdapters.NativeAdapter(
                            FederationProtocol.DINGTALK, transport);
            assertThrows(
                    BizException.class,
                    () ->
                            adapter.verifyCallback(
                                    connection("DINGTALK"),
                                    new FederationCallbackContext(
                                            "https://aw.test/cb", Map.of("code", "code")),
                                    Map.of()));
        }

        var nonZero =
                new QueueTransport()
                        .then("{\"accessToken\":\"app\"}")
                        .then("{\"errcode\":1,\"result\":{\"userid\":\"member-7\"}}");
        assertThrows(
                BizException.class,
                () ->
                        new NativeFederationAdapters.NativeAdapter(
                                        FederationProtocol.DINGTALK, nonZero)
                                .verifyCallback(
                                        connection("DINGTALK"),
                                        new FederationCallbackContext(
                                                "https://aw.test/cb",
                                                Map.of("code", "code")),
                                        Map.of("entry", "workbench")));

        var missingObject =
                new QueueTransport()
                        .then("{\"accessToken\":\"app\"}")
                        .then("{\"errcode\":0,\"result\":\"not-an-object\"}");
        assertThrows(
                BizException.class,
                () ->
                        new NativeFederationAdapters.NativeAdapter(
                                        FederationProtocol.DINGTALK, missingObject)
                                .verifyCallback(
                                        connection("DINGTALK"),
                                        new FederationCallbackContext(
                                                "https://aw.test/cb",
                                                Map.of("code", "code")),
                                        Map.of("entry", "workbench")));
    }

    @Test
    void feishuUsesOpenIdAppIssuerAndRejectsTenantMismatchOrVendorErrors() {
        var openId = connection("FEISHU");
        openId.setSubjectClaim("open_id");
        var transport =
                new QueueTransport()
                        .then("{\"code\":0,\"access_token\":\"user\"}")
                        .then(
                                "{\"code\":0,\"data\":{\"tenant_key\":\"corp\",\"open_id\":\"open-7\",\"name\":\"Ada\"}}");
        ExternalIdentity identity =
                new NativeFederationAdapters.NativeAdapter(FederationProtocol.FEISHU, transport)
                        .verifyCallback(
                                openId,
                                new FederationCallbackContext(
                                        "https://aw.test/cb", Map.of("code", "code")),
                                Map.of());
        assertEquals("open-7", identity.subject());
        assertEquals("corp:app:client", identity.issuer());
        assertEquals("Ada", identity.displayName());

        var mismatch =
                new QueueTransport()
                        .then("{\"code\":0,\"access_token\":\"user\"}")
                        .then("{\"code\":0,\"data\":{\"tenant_key\":\"other\",\"user_id\":\"u\"}}");
        assertThrows(
                BizException.class,
                () ->
                        new NativeFederationAdapters.NativeAdapter(
                                        FederationProtocol.FEISHU, mismatch)
                                .verifyCallback(
                                        connection("FEISHU"),
                                        new FederationCallbackContext(
                                                "https://aw.test/cb", Map.of("code", "c")),
                                        Map.of()));

        var rejectedToken =
                new QueueTransport().then("{\"code\":1,\"msg\":\"bad\"}");
        assertThrows(
                BizException.class,
                () ->
                        new NativeFederationAdapters.NativeAdapter(
                                        FederationProtocol.FEISHU, rejectedToken)
                                .verifyCallback(
                                        connection("FEISHU"),
                                        new FederationCallbackContext(
                                                "https://aw.test/cb", Map.of("code", "c")),
                                        Map.of()));

        var missingData =
                new QueueTransport()
                        .then("{\"code\":0,\"access_token\":\"user\"}")
                        .then("{\"code\":0,\"data\":null}");
        assertThrows(
                BizException.class,
                () ->
                        new NativeFederationAdapters.NativeAdapter(
                                        FederationProtocol.FEISHU, missingData)
                                .verifyCallback(
                                        connection("FEISHU"),
                                        new FederationCallbackContext(
                                                "https://aw.test/cb", Map.of("code", "c")),
                                        Map.of()));
    }

    @Test
    void wecomValidatesTokenIdentityAndEnabledMember() {
        var transport =
                new QueueTransport()
                        .then("{\"errcode\":0,\"access_token\":\"app\"}")
                        .then("{\"errcode\":0,\"userid\":\"member-7\"}")
                        .then(
                                "{\"errcode\":0,\"userid\":\"member-7\",\"status\":1,\"name\":\"Ada\",\"email\":\"a@b.com\"}");
        ExternalIdentity identity =
                new NativeFederationAdapters.NativeAdapter(FederationProtocol.WECOM, transport)
                        .verifyCallback(
                                connection("WECOM"),
                                new FederationCallbackContext(
                                        "https://aw.test/cb", Map.of("code", "code")),
                                Map.of());
        assertEquals("member-7", identity.subject());
        assertEquals("Ada", identity.displayName());
        assertEquals("a@b.com", identity.email());

        var tokenRejected = new QueueTransport().then("{\"errcode\":40001}");
        assertThrows(
                BizException.class,
                () ->
                        new NativeFederationAdapters.NativeAdapter(
                                        FederationProtocol.WECOM, tokenRejected)
                                .verifyCallback(
                                        connection("WECOM"),
                                        new FederationCallbackContext(
                                                "https://aw.test/cb", Map.of("code", "c")),
                                        Map.of()));

        var missingUser =
                new QueueTransport()
                        .then("{\"errcode\":0,\"access_token\":\"app\"}")
                        .then("{\"errcode\":0,\"openid\":\"external\"}");
        assertThrows(
                BizException.class,
                () ->
                        new NativeFederationAdapters.NativeAdapter(
                                        FederationProtocol.WECOM, missingUser)
                                .verifyCallback(
                                        connection("WECOM"),
                                        new FederationCallbackContext(
                                                "https://aw.test/cb", Map.of("code", "c")),
                                        Map.of()));

        var mismatchedUser =
                new QueueTransport()
                        .then("{\"errcode\":0,\"access_token\":\"app\"}")
                        .then("{\"errcode\":0,\"userid\":\"member-7\"}")
                        .then("{\"errcode\":0,\"userid\":\"someone-else\",\"status\":1}");
        assertThrows(
                BizException.class,
                () ->
                        new NativeFederationAdapters.NativeAdapter(
                                        FederationProtocol.WECOM, mismatchedUser)
                                .verifyCallback(
                                        connection("WECOM"),
                                        new FederationCallbackContext(
                                                "https://aw.test/cb", Map.of("code", "c")),
                                        Map.of()));
    }

    private static FederationConnectionDO connection(String protocol) {
        var c = new FederationConnectionDO();
        c.setId(7L);
        c.setProtocol(protocol);
        c.setIssuer("corp");
        c.setClientId("client");
        c.setClientSecret("secret");
        c.setProtocolConfig("{\"agentId\":\"agent\"}");
        return c;
    }

    private static final class QueueTransport implements FederationHttpTransport {
        private final Deque<Object> responses = new ArrayDeque<>();
        private final List<String> urls = new ArrayList<>();
        private Exception failure;

        QueueTransport then(String response) {
            responses.addLast(response);
            return this;
        }

        QueueTransport failWith(Exception exception) {
            this.failure = exception;
            return this;
        }

        public String get(String url, Map<String, String> headers) throws IOException {
            return next(url);
        }

        public String postForm(String url, Map<String, String> form, Map<String, String> headers)
                throws IOException {
            return next(url);
        }

        public String postJson(String url, Map<String, ?> body, Map<String, String> headers)
                throws IOException {
            return next(url);
        }

        private String next(String url) throws IOException {
            urls.add(url);
            if (failure instanceof IOException io) throw io;
            if (failure instanceof RuntimeException runtime) throw runtime;
            if (failure != null) throw new IOException(failure);
            return (String) responses.removeFirst();
        }
    }
}
