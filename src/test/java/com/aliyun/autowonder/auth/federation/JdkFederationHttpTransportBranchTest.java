package com.aliyun.autowonder.auth.federation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.common.error.BizException;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

class JdkFederationHttpTransportBranchTest {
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
    void postJsonSerializesBodyAndForwardsHeaders() throws Exception {
        Handler handler = new Handler(200, "{\"ok\":true}");
        server.createContext("/json", handler);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("clientId", "cid");
        body.put("count", 2);

        String response =
                transport.postJson(
                        baseUrl + "/json", body, Map.of("Accept", "application/json"));

        assertEquals("{\"ok\":true}", response);
        assertEquals("POST", handler.method);
        assertEquals("application/json", handler.headers.get("content-type"));
        assertEquals("application/json", handler.headers.get("accept"));
        assertTrue(handler.requestBody.contains("\"clientId\""));
        assertTrue(handler.requestBody.contains("\"count\":2"));
    }

    @Test
    void postJsonWithoutHeadersStillSendsRequest() throws Exception {
        Handler handler = new Handler(200, "{}");
        server.createContext("/json", handler);

        assertEquals("{}", transport.postJson(baseUrl + "/json", Map.of("a", "b"), null));
        assertNull(handler.headers.get("accept"));
    }

    @Test
    void postJsonNonSuccessStatusFailsWithoutLeakingBody() {
        server.createContext("/json", new Handler(400, "secret-idp-detail"));

        IOException failure =
                assertThrows(
                        IOException.class,
                        () -> transport.postJson(baseUrl + "/json", Map.of("a", "b"), null));

        assertEquals("federation endpoint returned status 400", failure.getMessage());
    }

    @Test
    void oversizedResponseIsRejected() {
        server.createContext(
                "/huge",
                exchange -> {
                    byte[] payload = new byte[2 * 1024 * 1024 + 10];
                    exchange.sendResponseHeaders(200, payload.length);
                    try (OutputStream out = exchange.getResponseBody()) {
                        out.write(payload);
                    }
                });

        IOException failure =
                assertThrows(IOException.class, () -> transport.get(baseUrl + "/huge", null));

        assertEquals("federation endpoint response exceeds size limit", failure.getMessage());
    }

    private static final class Handler implements HttpHandler {
        private final int status;
        private final String body;
        private volatile String method;
        private volatile Map<String, String> headers;
        private volatile String requestBody;

        Handler(int status, String body) {
            this.status = status;
            this.body = body;
        }

        @Override
        public void handle(HttpExchange exchange) throws IOException {
            method = exchange.getRequestMethod();
            Map<String, String> received = new LinkedHashMap<>();
            exchange.getRequestHeaders()
                    .forEach(
                            (name, values) ->
                                    received.put(
                                            name.toLowerCase(java.util.Locale.ROOT),
                                            values.get(0)));
            headers = received;
            requestBody =
                    new String(
                            exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            byte[] payload = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, payload.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(payload);
            }
        }
    }
}
