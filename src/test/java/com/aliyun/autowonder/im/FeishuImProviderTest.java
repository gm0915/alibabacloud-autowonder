package com.aliyun.autowonder.im;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import okhttp3.OkHttpClient;
import org.junit.jupiter.api.Test;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FeishuImProviderTest {
    @Test
    void missingNotificationCredentialsFailWithoutCallingTheApi() {
        var configs = mock(PlatformImChannelConfigService.class);
        var config = new PlatformImChannelConfigDO();
        config.setAppKey("cli_test");
        when(configs.findEnabled("FEISHU")).thenReturn(config);
        when(configs.decryptNotifyCredentials(config)).thenReturn(null);
        var provider = new FeishuImProvider(configs, new ObjectMapper());

        var error = assertThrows(ImDeliveryException.class,
                () -> provider.send(new ImSendCommand("FEISHU", "user-123", "t", "m")));

        assertEquals("channelNotReady", error.getProviderCode());
    }

    @Test
    void authenticatesAndSendsRichTextToUserId() throws Exception {
        var configs = mock(PlatformImChannelConfigService.class);
        var config = new PlatformImChannelConfigDO();
        config.setAppKey("cli_test");
        when(configs.findEnabled("FEISHU")).thenReturn(config);
        when(configs.decryptNotifyCredentials(config)).thenReturn(new ImGroupChatCredentials("test-secret", null, null));
        var json = new ObjectMapper();
        var authBody = new AtomicReference<String>();
        var messageBody = new AtomicReference<String>();
        var authorization = new AtomicReference<String>();
        var query = new AtomicReference<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/auth/v3/tenant_access_token/internal", e -> {
            authBody.set(new String(e.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(e, 200, "{\"code\":0,\"tenant_access_token\":\"test-token\"}");
        });
        server.createContext("/im/v1/messages", e -> {
            authorization.set(e.getRequestHeaders().getFirst("Authorization"));
            query.set(e.getRequestURI().getQuery());
            messageBody.set(new String(e.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(e, 200, "{\"code\":0}");
        });
        server.start();
        try {
            var provider = new FeishuImProvider(configs, json, new OkHttpClient(), "http://127.0.0.1:" + server.getAddress().getPort());
            provider.send(new ImSendCommand("FEISHU", "user-123", "指派提醒", "**新工单**"));
            assertEquals("cli_test", json.readTree(authBody.get()).path("app_id").asText());
            assertEquals("test-secret", json.readTree(authBody.get()).path("app_secret").asText());
            assertEquals("Bearer test-token", authorization.get());
            assertEquals("receive_id_type=user_id", query.get());
            var body = json.readTree(messageBody.get());
            assertEquals("user-123", body.path("receive_id").asText());
            assertEquals("post", body.path("msg_type").asText());
            assertTrue(body.path("content").asText().contains("新工单"));
        } finally { server.stop(0); }
    }

    @Test
    void providerFailuresAreSanitizedAndRateLimitsAreRetryable() throws Exception {
        var configs = mock(PlatformImChannelConfigService.class);
        var config = new PlatformImChannelConfigDO(); config.setAppKey("cli_test");
        when(configs.findEnabled("FEISHU")).thenReturn(config);
        when(configs.decryptNotifyCredentials(config)).thenReturn(new ImGroupChatCredentials("secret", null, null));
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var code = new java.util.concurrent.atomic.AtomicInteger(429);
        server.createContext("/auth/v3/tenant_access_token/internal", e -> respond(e, code.get(), "{\"code\":10003,\"msg\":\"private secret\"}"));
        server.start();
        try {
            var provider = new FeishuImProvider(configs, new ObjectMapper(), new OkHttpClient(), "http://127.0.0.1:" + server.getAddress().getPort());
            var command = new ImSendCommand("FEISHU", "user", "title", "body");
            assertTrue(assertThrows(ImDeliveryException.class, () -> provider.send(command)).isRetryable());
            code.set(200);
            var error = assertThrows(ImDeliveryException.class, () -> provider.send(command));
            assertFalse(error.isRetryable()); assertEquals("10003", error.getProviderCode());
            assertFalse(error.toString().contains("private"));
        } finally { server.stop(0); }
    }

    @Test
    void messageHttp400RetainsNumericBusinessCodeWithoutPrivateResponseData() throws Exception {
        var error = messageFailure(400,
                "{\"code\":230034,\"msg\":\"private-recipient\",\"error\":{\"details\":\"private-token\"}}");

        assertEquals("230034", error.getProviderCode());
        assertFalse(error.isRetryable());
        assertNull(error.getCause());
        assertNull(error.getProviderRequestId());
        assertFalse(error.toString().contains("private-recipient"));
        assertFalse(error.toString().contains("private-token"));
    }

    @Test
    void invalidErrorResponsesFallBackToHttpStatusWithoutRetainingParseFailures() throws Exception {
        for (String body : new String[]{
                "private non-json response", "{}", "{\"code\":230034,\"msg\":\"private-truncated",
                "{\"code\":0}", "{\"code\":\"230034\"}", "{\"code\":230034.5}",
                "{\"code\":2147483648}", "{\"code\":null}", "{\"code\":true}",
                "null", "[]", "{\"code\":230034} private-trailing"
        }) {
            var error = messageFailure(400, body);

            assertEquals("http400", error.getProviderCode());
            assertFalse(error.isRetryable());
            assertNull(error.getCause());
            assertFalse(error.toString().contains("private"));
        }
    }

    @Test
    void oversizedErrorResponseFallsBackInsteadOfExtractingCodeFromPrefix() throws Exception {
        var error = messageFailure(400,
                "{\"code\":230034,\"msg\":\"" + "private".repeat(10_000) + "\"}");

        assertEquals("http400", error.getProviderCode());
        assertNull(error.getCause());
        assertFalse(error.toString().contains("private"));
    }

    @Test
    void messageRateLimitAndServerFailureRemainRetryableWithBusinessCodes() throws Exception {
        for (int status : new int[]{429, 500}) {
            var error = messageFailure(status, "{\"code\":230034,\"msg\":\"private\"}");

            assertEquals("230034", error.getProviderCode());
            assertTrue(error.isRetryable());
            assertNull(error.getCause());
            assertFalse(error.toString().contains("private"));
        }
    }

    private static ImDeliveryException messageFailure(int status, String body) throws Exception {
        var configs = mock(PlatformImChannelConfigService.class);
        var config = new PlatformImChannelConfigDO();
        config.setAppKey("cli_test");
        when(configs.findEnabled("FEISHU")).thenReturn(config);
        when(configs.decryptNotifyCredentials(config))
                .thenReturn(new ImGroupChatCredentials("test-secret", null, null));
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/auth/v3/tenant_access_token/internal", e ->
                respond(e, 200, "{\"code\":0,\"tenant_access_token\":\"test-token\"}"));
        server.createContext("/im/v1/messages", e -> respond(e, status, body));
        server.start();
        try {
            var provider = new FeishuImProvider(configs, new ObjectMapper(), new OkHttpClient(),
                    "http://127.0.0.1:" + server.getAddress().getPort());
            return assertThrows(ImDeliveryException.class,
                    () -> provider.send(new ImSendCommand("FEISHU", "user-123", "title", "body")));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void configuredBaseUrlOverridesTheDefaultAddressAndKeepsGatewayPathPrefix() throws Exception {
        var authCalls = new java.util.concurrent.atomic.AtomicInteger();
        var messageCalls = new java.util.concurrent.atomic.AtomicInteger();
        var authorization = new AtomicReference<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/open-apis/auth/v3/tenant_access_token/internal", e -> {
            authCalls.incrementAndGet();
            respond(e, 200, "{\"code\":0,\"tenant_access_token\":\"custom-token\"}");
        });
        server.createContext("/open-apis/im/v1/messages", e -> {
            messageCalls.incrementAndGet();
            authorization.set(e.getRequestHeaders().getFirst("Authorization"));
            respond(e, 200, "{\"code\":0}");
        });
        server.start();
        try {
            var configs = mock(PlatformImChannelConfigService.class);
            var config = new PlatformImChannelConfigDO();
            config.setAppKey("cli_custom");
            config.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/open-apis/");
            when(configs.findEnabled("FEISHU")).thenReturn(config);
            when(configs.decryptNotifyCredentials(config)).thenReturn(new ImGroupChatCredentials("custom-secret", null, null));
            // The constructor value stays the fallback; the configured address must win.
            var provider = new FeishuImProvider(configs, new ObjectMapper(), new OkHttpClient(), "http://127.0.0.1:1");

            provider.send(new ImSendCommand("FEISHU", "user-123", "指派提醒", "**新工单**"));

            assertEquals(1, authCalls.get());
            assertEquals(1, messageCalls.get());
            assertEquals("Bearer custom-token", authorization.get());
        } finally { server.stop(0); }
    }

    @Test
    void blankBaseUrlFallsBackToDefaultAndValueWithoutSlashIsUsedAsIs() throws Exception {
        var defaultCalls = new java.util.concurrent.atomic.AtomicInteger();
        var defaultServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        defaultServer.createContext("/auth/v3/tenant_access_token/internal", e -> {
            defaultCalls.incrementAndGet();
            respond(e, 200, "{\"code\":0,\"tenant_access_token\":\"default-token\"}");
        });
        defaultServer.createContext("/im/v1/messages", e -> respond(e, 200, "{\"code\":0}"));
        var customCalls = new java.util.concurrent.atomic.AtomicInteger();
        var customServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        customServer.createContext("/auth/v3/tenant_access_token/internal", e -> {
            customCalls.incrementAndGet();
            respond(e, 200, "{\"code\":0,\"tenant_access_token\":\"custom-token\"}");
        });
        customServer.createContext("/im/v1/messages", e -> respond(e, 200, "{\"code\":0}"));
        defaultServer.start();
        customServer.start();
        try {
            var configs = mock(PlatformImChannelConfigService.class);
            var config = new PlatformImChannelConfigDO();
            config.setAppKey("cli_custom");
            when(configs.findEnabled("FEISHU")).thenReturn(config);
            when(configs.decryptNotifyCredentials(config)).thenReturn(new ImGroupChatCredentials("secret", null, null));
            var provider = new FeishuImProvider(configs, new ObjectMapper(), new OkHttpClient(),
                    "http://127.0.0.1:" + defaultServer.getAddress().getPort());
            var command = new ImSendCommand("FEISHU", "user-1", "title", "body");

            config.setBaseUrl("http://127.0.0.1:" + customServer.getAddress().getPort());
            provider.send(command);
            assertEquals(1, customCalls.get());
            assertEquals(0, defaultCalls.get());

            config.setBaseUrl("   ");
            provider.send(command);
            assertEquals(1, defaultCalls.get());
            assertEquals(1, customCalls.get());
        } finally {
            defaultServer.stop(0);
            customServer.stop(0);
        }
    }

    private static void respond(com.sun.net.httpserver.HttpExchange e, int status, String text) throws java.io.IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        e.sendResponseHeaders(status, bytes.length); e.getResponseBody().write(bytes); e.close();
    }
}
