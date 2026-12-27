package com.aliyun.autowonder.runtimeinstance;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.ObjectCodec;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qoder.cloudagents.ManagedClient;
import com.qoder.cloudagents.auth.AuthMode;
import com.qoder.cloudagents.core.JsonValue;
import com.qoder.cloudagents.core.RequestOptions;
import com.qoder.cloudagents.managed.AgentCreateParams;
import com.qoder.cloudagents.managed.Tool;
import com.sun.net.httpserver.HttpServer;
import okhttp3.OkHttpClient;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.ServiceLoader;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

class QcaSdkIsolationTest {
    private static final String PRIVATE = "com.aliyun.autowonder.qca.shaded.";

    @Test
    void hostJacksonRemainsAtBootBaseline() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        assertEquals("2.13.5", mapper.version().toString());
        assertTrue(mapper.readTree("{\"legacy\":true}").get("legacy").asBoolean());
        assertEquals(ObjectMapper.class, ServiceLoader.load(ObjectCodec.class).iterator().next().getClass());
        assertEquals(JsonFactory.class, ServiceLoader.load(JsonFactory.class).iterator().next().getClass());
    }

    @Test
    void hostOkHttpAndKotlinRemainOriginalWithoutDuplicateSdkTypes() throws Exception {
        assertTrue(OkHttpClient.class.getProtectionDomain().getCodeSource().getLocation().toString()
                .endsWith("/okhttp-4.9.0.jar"));
        assertTrue(kotlin.Unit.class.getProtectionDomain().getCodeSource().getLocation().toString()
                .endsWith("/kotlin-stdlib-1.6.21.jar"));
        ClassLoader loader = ManagedClient.class.getClassLoader();
        assertEquals(1, Collections.list(loader.getResources("okhttp3/OkHttpClient.class")).size());
        assertNull(loader.getResource("okhttp3/ConnectionListener.class"), "OkHttp 5 must not leak onto the host classpath");
        for (String artifact : List.of("okhttp-jvm-5.5.0.jar", "okio-jvm-3.18.1.jar",
                "jackson-databind-2.21.4.jar", "kotlin-stdlib-2.1.21.jar")) {
            assertFalse(System.getProperty("java.class.path").contains(artifact), artifact);
        }
        assertEquals("example.com", okhttp3.HttpUrl.get("https://sub.example.com").topPrivateDomain());
        OkHttpClient client = new OkHttpClient.Builder().build();
        client.dispatcher().executorService().shutdown();
        client.connectionPool().evictAll();
    }

    @Test
    void officialJsonValueUsesPrivateJacksonInTheSameClassLoader() throws Exception {
        JsonValue value = JsonValue.parse("{\"nested\":{\"answer\":42},\"ok\":true}");
        assertEquals(42L, value.asObject().get("nested").asObject().get("answer").asLong());
        assertTrue(value.asObject().get("ok").asBoolean());
        var node = JsonValue.class.getDeclaredField("node");
        assertEquals(PRIVATE + "jackson.databind.JsonNode", node.getType().getName());
        node.setAccessible(true);
        assertTrue(node.get(value).getClass().getName().startsWith(PRIVATE + "jackson."));
        Class<?> mapperType = Class.forName(PRIVATE + "jackson.databind.ObjectMapper");
        assertEquals("2.21.4", mapperType.getMethod("version").invoke(mapperType.getConstructor().newInstance()).toString());
        assertEquals("2.1.21", Class.forName(PRIVATE + "kotlin.KotlinVersion").getField("CURRENT").get(null).toString());
        assertEquals(ObjectMapper.class.getClassLoader(), ManagedClient.class.getClassLoader());
        assertFalse(ManagedClient.class.getProtectionDomain().getCodeSource().getLocation().toString().endsWith(".jar"),
                "Maven must load the rewritten SDK from generated target/classes, not the provided raw JAR");
    }

    @Test
    void typedFactoryAndCustomToolWorkThroughDefaultSdkHttpStack() throws Exception {
        ObjectMapper hostJson = new ObjectMapper();
        AtomicReference<JsonNode> posted = new AtomicReference<>();
        AtomicReference<String> authorization = new AtomicReference<>();
        AtomicReference<String> idempotency = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/agents", exchange -> {
            try {
                posted.set(hostJson.readTree(exchange.getRequestBody()));
                authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
                idempotency.set(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
                byte[] response = "{\"id\":\"isolated-agent\",\"metadata\":{\"source\":\"autowonder\"}}"
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            Function<String, ManagedClient> factory = pat -> ManagedClient.builder().authMode(AuthMode.PAT).pat(pat)
                    .baseUrl("http://127.0.0.1:" + server.getAddress().getPort()).build();
            JsonValue schema = JsonValue.of(Map.of("type", "object", "properties",
                    Map.of("nextRole", Map.of("type", "string"), "reason", Map.of("type", "string")),
                    "required", List.of("nextRole", "reason"), "additionalProperties", false));
            Tool tool = Tool.builder().type("custom").name("autowonder_handoff")
                    .description("Isolation test").inputSchema(schema).build();
            assertEquals("object", tool.inputSchema().asObject().get("type").asString());
            try (ManagedClient client = factory.apply("synthetic-isolation-only")) {
                var agent = client.agents().create(AgentCreateParams.builder().name("isolation").model("auto")
                                .tools(List.of(tool)).metadata(Map.of("source", "autowonder")).build(),
                        RequestOptions.builder().maxRetries(0).timeout(Duration.ofSeconds(5))
                                .idempotencyKey("isolation-request").build());
                assertEquals("isolated-agent", agent.id());
                assertEquals("autowonder", agent.metadata().get("source"));
            }
            assertEquals("Bearer synthetic-isolation-only", authorization.get());
            assertEquals("isolation-request", idempotency.get());
            JsonNode wireTool = posted.get().get("tools").get(0);
            assertEquals("custom", wireTool.get("type").asText());
            assertEquals("autowonder_handoff", wireTool.get("name").asText());
            assertEquals(hostJson.readTree(schema.toJson()), wireTool.get("input_schema"));
            assertEquals("2.13.5", hostJson.version().toString());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void provenanceContainsMetadataNotDuplicateRuntimeClasses() throws Exception {
        var provenance = java.nio.file.Path.of("target/classes/META-INF/qca/provenance");
        assertTrue(java.nio.file.Files.isDirectory(provenance));
        try (var files = java.nio.file.Files.walk(provenance)) {
            assertFalse(files.anyMatch(path -> path.toString().endsWith(".class")),
                    "Versioned dependency classes must not be copied into provenance or coverage scanning");
        }
    }

    @Test
    void privateSpiSdkVersionLicensesAndKotlinResourcesArePresent() throws Exception {
        ClassLoader loader = ManagedClient.class.getClassLoader();
        for (String spi : List.of("jackson.core.ObjectCodec", "jackson.core.JsonFactory")) {
            Class<?> service = Class.forName(PRIVATE + spi);
            assertTrue(ServiceLoader.load(service, loader).iterator().next().getClass().getName().startsWith(PRIVATE));
            assertEquals(1, Collections.list(loader.getResources("META-INF/services/" + PRIVATE + spi)).size());
        }
        for (String resource : List.of("com/qoder/cloudagents/version.properties",
                "META-INF/okhttp.kotlin_module", "META-INF/okio.kotlin_module", "META-INF/kotlin-stdlib.kotlin_module",
                "com/aliyun/autowonder/qca/shaded/kotlin/kotlin.kotlin_builtins",
                "META-INF/qca/provenance/LICENSE",
                "META-INF/qca/provenance/maven/com.qoder.sdk/qoder-cloud-agents-sdk/pom.xml")) {
            assertNotNull(loader.getResource(resource), resource);
        }
        try (InputStream version = loader.getResourceAsStream("com/qoder/cloudagents/version.properties")) {
            assertNotNull(version);
            Properties properties = new Properties();
            properties.load(version);
            assertEquals("0.3.0", properties.getProperty("version"));
        }
        try (InputStream license = loader.getResourceAsStream("META-INF/qca/provenance/LICENSE")) {
            assertNotNull(license);
            assertTrue(new String(license.readAllBytes(), StandardCharsets.UTF_8).contains("MIT License"));
        }
    }
}
