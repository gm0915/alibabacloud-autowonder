package com.aliyun.autowonder.auth.federation;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.Socket;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import javax.net.SocketFactory;
import javax.net.ssl.SSLException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 回环 HTTPS 桩覆盖默认传输实现：请求构造、表单编码、失败语义与中断恢复。 */
class JdkFederationHttpTransportTest {
    private static FederationTestHttps tls;
    private HttpServer server;
    private String baseUrl;
    private JdkFederationHttpTransport transport;

    @BeforeAll
    static void createCertificate(@TempDir Path directory) throws Exception {
        tls = new FederationTestHttps(directory);
    }

    @BeforeEach
    void setUp() throws Exception {
        server = tls.server();
        baseUrl = "https://127.0.0.1:" + server.getAddress().getPort();
        transport = tls.transport();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void rejectsCleartextOnEveryMethodEvenForTrustedHosts() throws Exception {
        var settings = new FederationProperties();
        settings.setAllowedEndpointHosts(List.of("127.0.0.1"));
        var client = new JdkFederationHttpTransport(settings);
        var plain = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var handler = new RecordingHandler(200, "unexpected");
        plain.createContext("/probe", handler);
        plain.start();
        try {
            String url = "http://127.0.0.1:" + plain.getAddress().getPort() + "/probe";
            assertThrows(IOException.class, () -> client.get(url, null));
            assertThrows(IOException.class, () -> client.postForm(url, null, null));
            assertThrows(IOException.class, () -> client.postJson(url, Map.of(), null));
            assertNull(handler.method);
        } finally {
            plain.stop(0);
        }
    }

    @Test
    void privateIpLiteralsAreRejectedBeforeAnyResolverOrSocket() {
        var handler = new RecordingHandler(200, "unexpected");
        server.createContext("/keys", handler);
        var client = new JdkFederationHttpTransport(new FederationProperties(), tls.client()
                .dns(host -> { throw new UnknownHostException("unexpected DNS lookup"); }).build());
        for (String ip : List.of("127.0.0.1", "[::1]", "[0:0:0:0:0:0:0:1]", "[::ffff:127.0.0.1]")) {
            String url = baseUrl.replace("127.0.0.1", ip) + "/keys";
            var failure = assertThrows(UnknownHostException.class, () -> client.get(url, null));
            assertEquals("private identity endpoint is not allowlisted", failure.getMessage());
        }
        assertNull(handler.method);
    }

    @Test
    void consecutiveBackchannelRequestsDoNotDependOnHttpKeepAlive() throws Exception {
        // HTTP/1.0 providers may close immediately after a length-delimited token response.
        // A stale socket must not fail the following userinfo lookup or require a replay.
        var token = new RecordingHandler(200, "token");
        var profile = new RecordingHandler(200, "profile");
        server.createContext("/token", token);
        server.createContext("/userinfo", profile);
        assertEquals("token", transport.postForm(baseUrl + "/token", Map.of(), null));
        assertEquals("profile", transport.get(baseUrl + "/userinfo", null));
        assertEquals("close", token.headers.getFirst("Connection"));
        assertEquals("close", profile.headers.getFirst("Connection"));
    }

    @Test
    void serviceUnavailableNeverReplaysCredentialsEvenWithImmediateRetryAfter() {
        var calls = new AtomicInteger();
        var unavailable = new RecordingHandler(503, "busy", Map.of("Retry-After", "0"));
        server.createContext("/busy", exchange -> {
            calls.incrementAndGet();
            unavailable.handle(exchange);
        });
        String url = baseUrl + "/busy";
        var form = assertThrows(IOException.class, () -> transport.postForm(url, Map.of("code", "once"), null));
        assertEquals("federation endpoint returned status 503", form.getMessage());
        assertEquals(1, calls.get());
        assertThrows(IOException.class, () -> transport.postJson(url, Map.of("code", "once"), null));
        assertEquals(2, calls.get());
        assertThrows(IOException.class, () -> transport.get(url, null));
        assertEquals(3, calls.get());
    }

    @Test
    void configuredTimeoutBoundsResponseBodyRead() {
        var settings = new FederationProperties();
        settings.setAllowedEndpointHosts(List.of("127.0.0.1"));
        settings.setHttpTimeoutSeconds(1);
        var client = new JdkFederationHttpTransport(settings, tls.client().build());
        var release = new CountDownLatch(1);
        server.createContext("/slow", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, 1);
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        });
        try {
            assertThrows(InterruptedIOException.class, () -> client.get(baseUrl + "/slow", null));
        } finally {
            release.countDown();
        }
    }

    @Test
    void connectionRejectsPrivateOrMixedAnswersUnlessExactHostIsTrusted() throws Exception {
        var handler = new RecordingHandler(200, "ok");
        server.createContext("/keys", handler);
        var settings = new FederationProperties();
        settings.setAllowedEndpointHosts(List.of("test", "other.idp.test"));
        var loopback = InetAddress.getByName("127.0.0.1");
        var mixed = List.of(loopback, InetAddress.getByName("203.0.113.7"));
        var client = new JdkFederationHttpTransport(settings, tls.client().dns(host -> mixed).build());
        String url = baseUrl.replace("127.0.0.1", "idp.test") + "/keys";
        assertThrows(UnknownHostException.class, () -> client.get(url, null));
        assertThrows(UnknownHostException.class, () -> client.postForm(url, null, null));
        assertThrows(UnknownHostException.class, () -> client.postJson(url, Map.of(), null));
        assertNull(handler.method);

        settings.setAllowedEndpointHosts(List.of("IDP.TEST"));
        assertEquals("ok", client.get(url, null));
        assertEquals("idp.test:" + server.getAddress().getPort(), handler.headers.getFirst("Host"));
    }

    @Test
    void allowlistCannotBypassHostnameVerificationOrUrlSyntax() {
        var settings = new FederationProperties();
        settings.setAllowedEndpointHosts(List.of("wrong.test"));
        var client = new JdkFederationHttpTransport(settings,
                tls.client().dns(host -> List.of(InetAddress.getByName("127.0.0.1"))).build());
        String url = baseUrl.replace("127.0.0.1", "wrong.test");
        assertThrows(SSLException.class, () -> client.get(url, null));
        assertThrows(IOException.class, () -> transport.get(baseUrl + "/keys#fragment", null));
        assertThrows(IOException.class,
                () -> transport.get(baseUrl.replace("://", "://user@"), null));
    }

    @Test
    void proxyCannotResolveAnUntrustedDestinationOrSilentlyFallBackToDirect() {
        var proxy = ProxySelector.of(new InetSocketAddress("127.0.0.1", server.getAddress().getPort()));
        var client = new JdkFederationHttpTransport(new FederationProperties(),
                tls.client().proxySelector(proxy).build());
        IOException error = assertThrows(IOException.class, () -> client.get("https://idp.test", null));
        assertTrue(error.getMessage().contains("proxy"));
    }

    @Test
    void directConnectionsUseCheckedAddressAndAllowlistedHostsKeepConfiguredProxy() throws Exception {
        var sockets = mock(SocketFactory.class);
        var socket = mock(Socket.class);
        when(sockets.createSocket()).thenReturn(socket);
        doThrow(new IOException("socket stub")).when(socket).connect(any(), anyInt());
        var address = InetAddress.getByName("203.0.113.7");
        var proxy = new InetSocketAddress("127.0.0.1", 8123);
        var settings = new FederationProperties();
        settings.setHttpTimeoutSeconds(3);
        var builder = tls.client().socketFactory(sockets)
                .dns(host -> List.of(host.equals("idp.test") ? address : InetAddress.getByName("127.0.0.1")));
        var direct = new JdkFederationHttpTransport(settings, builder.build());
        assertThrows(IOException.class, () -> direct.get("https://idp.test/keys", null));
        verify(socket).connect(eq(new InetSocketAddress(address, 443)), eq(3000));

        settings.setAllowedEndpointHosts(List.of("idp.test"));
        var trusted = new JdkFederationHttpTransport(settings,
                builder.proxySelector(ProxySelector.of(proxy)).build());
        assertThrows(IOException.class, () -> trusted.get("https://idp.test/keys", null));
        verify(socket).connect(eq(proxy), eq(3000));
    }

    @Test
    void getSendsConfiguredHeadersAndReturnsBody() throws Exception {
        RecordingHandler handler = new RecordingHandler(200, "jwks-document");
        server.createContext("/keys", handler);

        String body = transport.get(baseUrl + "/keys",
                Map.of("Accept", "application/json", "X-Federation-Probe", "on"));

        assertEquals("jwks-document", body);
        assertEquals("GET", handler.method);
        assertEquals("application/json", handler.headers.getFirst("Accept"));
        assertEquals("on", handler.headers.getFirst("X-Federation-Probe"));
        assertEquals("", handler.requestBody);
    }

    @Test
    void getWithoutHeadersStillReturnsBody() throws Exception {
        server.createContext("/keys", new RecordingHandler(200, "ok"));

        assertEquals("ok", transport.get(baseUrl + "/keys", null));
    }

    @Test
    void postFormUrlEncodesBodyAndDeclaresFormContentType() throws Exception {
        RecordingHandler handler = new RecordingHandler(200, "{\"access_token\":\"t\"}");
        server.createContext("/token", handler);
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "authorization_code");
        form.put("code", "a+b/c d");
        form.put("client_id", "cid");

        String body = transport.postForm(baseUrl + "/token", form, Map.of("X-Federation-Probe", "on"));

        assertEquals("grant_type=authorization_code&code=a%2Bb%2Fc+d&client_id=cid", handler.requestBody);
        assertEquals("POST", handler.method);
        assertEquals("application/x-www-form-urlencoded", handler.headers.getFirst("Content-Type"));
        assertEquals("application/json", handler.headers.getFirst("Accept"));
        assertEquals("on", handler.headers.getFirst("X-Federation-Probe"));
        assertEquals("{\"access_token\":\"t\"}", body);
    }

    @Test
    void postFormWithoutFormSendsEmptyBody() throws Exception {
        RecordingHandler handler = new RecordingHandler(200, "{}");
        server.createContext("/token", handler);

        assertEquals("{}", transport.postForm(baseUrl + "/token", null, null));

        assertEquals("POST", handler.method);
        assertEquals("", handler.requestBody);
    }

    @Test
    void postFormDropsNullValuedFields() throws Exception {
        RecordingHandler handler = new RecordingHandler(200, "{}");
        server.createContext("/token", handler);
        Map<String, String> form = new LinkedHashMap<>();
        form.put("client_id", "cid");
        form.put("client_secret", null);
        form.put("code", "xyz");

        transport.postForm(baseUrl + "/token", form, null);

        assertEquals("client_id=cid&code=xyz", handler.requestBody);
    }

    @Test
    void nonSuccessStatusFailsWithoutLeakingResponseBody() throws Exception {
        server.createContext("/keys", new RecordingHandler(500, "idp-internal-detail"));

        IOException failure = assertThrows(IOException.class,
                () -> transport.get(baseUrl + "/keys", null));

        assertEquals("federation endpoint returned status 500", failure.getMessage());
        assertFalse(failure.getMessage().contains("idp-internal-detail"));
    }

    @Test
    void redirectIsNotFollowedAndTreatedAsFailure() throws Exception {
        server.createContext("/keys", new RecordingHandler(302, "",
                Map.of("Location", "http://127.0.0.1:1/elsewhere")));

        IOException failure = assertThrows(IOException.class,
                () -> transport.get(baseUrl + "/keys", null));

        assertEquals("federation endpoint returned status 302", failure.getMessage());
    }

    @Test
    void interruptedSendFailsAndRestoresInterruptFlag() throws Exception {
        CountDownLatch arrived = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        server.createContext("/slow", exchange -> {
            arrived.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            try {
                exchange.sendResponseHeaders(200, 0);
            } catch (IOException ignored) {
                // 客户端中断后连接已关闭；桩服务器无需再响应。
            } finally {
                exchange.close();
            }
        });

        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicBoolean interruptFlagRestored = new AtomicBoolean();
        Thread worker = new Thread(() -> {
            try {
                transport.get(baseUrl + "/slow", null);
                failure.set(new IllegalStateException("expected IOException but call returned"));
            } catch (IOException e) {
                failure.set(e);
                interruptFlagRestored.set(Thread.currentThread().isInterrupted());
            }
        });
        try {
            worker.start();
            assertTrue(arrived.await(5, TimeUnit.SECONDS), "桩服务器未收到请求");
            worker.interrupt();
            worker.join(5000);
        } finally {
            release.countDown();
        }

        assertFalse(worker.isAlive(), "中断后传输调用未返回");
        Throwable thrown = failure.get();
        assertTrue(thrown instanceof IOException, "预期 IOException，实际: " + thrown);
        assertTrue(thrown.getMessage().contains("interrupted"), "异常信息不含中断语义: " + thrown);
        assertTrue(interruptFlagRestored.get(), "中断标记未恢复");
    }

    private static final class RecordingHandler implements HttpHandler {
        private final int status;
        private final String body;
        private final Map<String, String> responseHeaders;
        private volatile String method;
        private volatile Headers headers;
        private volatile String requestBody;

        RecordingHandler(int status, String body) {
            this(status, body, Map.of());
        }

        RecordingHandler(int status, String body, Map<String, String> responseHeaders) {
            this.status = status;
            this.body = body;
            this.responseHeaders = responseHeaders;
        }

        @Override
        public void handle(HttpExchange exchange) throws IOException {
            method = exchange.getRequestMethod();
            headers = exchange.getRequestHeaders();
            requestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            responseHeaders.forEach((name, value) -> exchange.getResponseHeaders().add(name, value));
            byte[] payload = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, payload.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(payload);
            }
        }
    }
}
