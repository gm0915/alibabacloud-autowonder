package com.aliyun.autowonder.runtimeinstance;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.auth.filter.AuthFilterConfig;
import com.aliyun.autowonder.auth.jwt.JwtService;
import com.aliyun.autowonder.auth.session.SessionService;
import com.aliyun.autowonder.executor.*;
import com.aliyun.autowonder.security.crypto.SecretCrypto;
import com.aliyun.autowonder.user.UserDao;
import com.aliyun.autowonder.websocket.PresenceManager;
import com.aliyun.autowonder.workspace.*;
import com.fasterxml.jackson.databind.*;

import org.junit.jupiter.api.*;
import org.mybatis.spring.*;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.web.servlet.context.AnnotationConfigServletWebServerApplicationContext;
import org.springframework.context.annotation.*;
import org.springframework.core.io.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Real registered production auth chain, Tomcat, encrypted SecretCrypto payload and InnoDB CAS. Local
 * runtime file/fsync and OS death proof are intentionally outside this platform fixture.
 */
class RuntimeCredentialRecoveryMySqlTest {
    static DriverManagerDataSource db;
    static SqlSessionTemplate sql;
    static SecretCrypto keys;
    static final ObjectMapper JSON = new ObjectMapper();
    static final AtomicLong seconds = new AtomicLong();
    static final Clock CLOCK =
            new Clock() {
                public ZoneId getZone() {
                    return ZoneOffset.UTC;
                }

                public Clock withZone(ZoneId zone) {
                    return this;
                }

                public Instant instant() {
                    return Instant.parse("2026-11-11T00:00:00Z").plusSeconds(seconds.get());
                }
            };
    static MySQLContainer<?> mysql;
    AnnotationConfigServletWebServerApplicationContext context;
    RuntimeInstanceService service;
    String base;
    final HttpClient client = HttpClient.newHttpClient();

    @Configuration
    @EnableTransactionManagement
    @ImportAutoConfiguration({
        org.springframework.boot.autoconfigure.web.servlet.ServletWebServerFactoryAutoConfiguration
                .class,
        org.springframework.boot.autoconfigure.web.servlet.DispatcherServletAutoConfiguration.class,
        org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration.class,
        org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration.class,
        org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration.class,
        org.springframework.boot.autoconfigure.context.PropertyPlaceholderAutoConfiguration.class
    })
    @Import({
        AuthFilterConfig.class,
        RuntimeControlController.class,
        RuntimeControlExceptionHandler.class
    })
    static class App {
        @Bean
        PlatformTransactionManager transactions() {
            return new DataSourceTransactionManager(db);
        }

        @Bean
        RuntimeInstanceDao instancesDao() {
            return sql.getMapper(RuntimeInstanceDao.class);
        }

        @Bean
        ExecutorDao bindings() {
            return sql.getMapper(ExecutorDao.class);
        }

        @Bean
        RuntimeCredentialService credentials() {
            return new RuntimeCredentialService(CLOCK);
        }

        @Bean
        RuntimeInstanceService instances(
                RuntimeInstanceDao dao,
                ExecutorDao bindings,
                RuntimeCredentialService credentials) {
            var releases = mock(RuntimeReleaseController.class);
            when(releases.recommended("darwin", "arm64"))
                    .thenReturn(
                            new RuntimeReleaseController.SignedManifest(
                                    1,
                                    "r2",
                                    "darwin",
                                    "arm64",
                                    "http://127.0.0.1:1/artifact",
                                    "a".repeat(64),
                                    "runtime",
                                    1,
                                    "fixture",
                                    List.of(
                                            new RuntimeReleaseController.ComponentDigest(
                                                    "runtime", "b".repeat(64))),
                                    "fixture-signature"));
            return new RuntimeInstanceService(
                    dao,
                    bindings,
                    credentials,
                    keys,
                    mock(TokenService.class),
                    new ManagedCompatibilityGate(
                            true, () -> new ManagedSchemaCapability().detect(db), Set.of("v1")),
                    mock(PresenceManager.class),
                    releases);
        }

        @Bean
        RuntimeInstanceOperationDao operationDao() {
            return mock(RuntimeInstanceOperationDao.class);
        }

        @Bean RuntimeClientMaintenanceService maintenance() { return mock(RuntimeClientMaintenanceService.class); }

        @Bean
        RuntimeBootstrapService bootstrap() {
            return mock(RuntimeBootstrapService.class);
        }

        @Bean
        RuntimeInstanceOperationService operations() {
            return mock(RuntimeInstanceOperationService.class);
        }

        @Bean
        WorkspaceDao workspaces() {
            var dao = mock(WorkspaceDao.class);
            when(dao.countUsable(7L)).thenReturn(1L);
            return dao;
        }

        @Bean
        WorkspaceMemberDao members() {
            return mock(WorkspaceMemberDao.class);
        }

        @Bean
        UserDao users() {
            return mock(UserDao.class);
        }

        @Bean
        JwtService jwt() {
            return mock(JwtService.class);
        }

        @Bean
        SessionService sessions() {
            return mock(SessionService.class);
        }

        @Bean
        org.springframework.boot.web.servlet.FilterRegistrationBean<RuntimeMachineAuthFilter>
                machine(RuntimeInstanceService instances, WorkspaceDao spaces) {
            return new RuntimeInstanceConfiguration()
                    .runtimeMachineAuthRegistration(instances, spaces);
        }
    }

    @BeforeAll
    static void database() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                org.testcontainers.DockerClientFactory.instance().isDockerAvailable(),
                "Docker is required for real MySQL 8.4.4 integration semantics");
        com.aliyun.autowonder.common.i18n.SystemMessages.render(
                "error.param_invalid", null, "invalid", Locale.US);
        mysql =
                new MySQLContainer<>(
                                DockerImageName.parse(
                                                System.getProperty(
                                                        "managed.mysql.image", "mysql:8.4.4"))
                                        .asCompatibleSubstituteFor("mysql"))
                        .withDatabaseName("r4_recovery")
                        .withUsername("test")
                        .withPassword("test");
        mysql.start();
        db =
                new DriverManagerDataSource(
                        mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
        try (var c = db.getConnection()) {
            ScriptUtils.executeSqlScript(c, new FileSystemResource("docs/autowonder-schema.sql"));
        }
        var config = new org.apache.ibatis.session.Configuration();
        config.setMapUnderscoreToCamelCase(true);
        config.setDatabaseId("autowonder-source-aware");
        var factory = new SqlSessionFactoryBean();
        factory.setDataSource(db);
        factory.setConfiguration(config);
        factory.setMapperLocations(
                new ClassPathResource("mapping/RuntimeInstanceDao.xml"),
                new ClassPathResource("mapping/ExecutorDao.xml"));
        sql = new SqlSessionTemplate(factory.getObject());
        keys = com.aliyun.autowonder.security.crypto.TestSecretCrypto.create();
    }

    @AfterAll
    static void closeDatabase() {
        if (mysql != null) mysql.close();
    }

    @BeforeEach
    void start() {
        seconds.set(0);
        context = new AnnotationConfigServletWebServerApplicationContext();
        context.getEnvironment()
                .getPropertySources()
                .addFirst(
                        new org.springframework.core.env.MapPropertySource(
                                "test", Map.of("server.port", "0")));
        context.register(App.class);
        context.refresh();
        service = context.getBean(RuntimeInstanceService.class);
        base = "http://localhost:" + context.getWebServer().getPort() + "/api/runtime-control/v1";
    }

    @AfterEach
    void close() {
        context.close();
        seconds.set(0);
    }

    RuntimeInstanceService.InitialAuthorization enroll() {
        var registration =
                service.register(
                        new RuntimeInstanceService.RegistrationRequest(
                                "r4-" + UUID.randomUUID(), "fixture"),
                        new RuntimeInstanceService.AuthenticatedPrincipal(7, 7));
        return service.exchange(
                service.authenticate(registration.registrationCredential()),
                "exchange",
                "darwin",
                "arm64");
    }

    HttpResponse<String> call(String method, String path, String token, String body)
            throws Exception {
        var builder =
                HttpRequest.newBuilder(URI.create(base + path))
                        .header("Content-Type", "application/json");
        if (token != null) builder.header("Authorization", "Bearer " + token);
        return client.send(
                builder.method(
                                method,
                                body == null
                                        ? HttpRequest.BodyPublishers.noBody()
                                        : HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    String request(String id, long revision) {
        return "{\"requestId\":\"" + id + "\",\"expectedCredentialRevision\":\"" + revision + "\"}";
    }

    JsonNode success(HttpResponse<String> response) throws Exception {
        assertEquals(200, response.statusCode());
        return JSON.readTree(response.body());
    }

    String prepare(String token, String id, long revision) throws Exception {
        var response = success(call("POST", "/credentials/prepare", token, request(id, revision)));
        assertEquals(
                Set.of("requestId", "managerCredential", "credentialRevision", "state"),
                fields(response));
        assertEquals(id, response.get("requestId").asText());
        assertEquals("PREPARED", response.get("state").asText());
        assertTrue(response.get("credentialRevision").isTextual());
        assertEquals(Long.toString(revision + 1), response.get("credentialRevision").asText());
        return response.get("managerCredential").asText();
    }

    Set<String> fields(JsonNode node) {
        var result = new HashSet<String>();
        node.fieldNames().forEachRemaining(result::add);
        return result;
    }

    @Test
    void prepareLossRetryAndActivationLossPastGraceSurviveFreshService() throws Exception {
        var initial = enroll();
        String old = initial.managerCredential();
        String next = prepare(old, "rotate-A", 0);
        assertTrue(next.equals(prepare(old, "rotate-A", 0)), "exact retry retains future key");
        assertEquals(200, call("GET", "/status", old, null).statusCode());
        assertEquals(401, call("GET", "/status", next, null).statusCode());
        assertEquals(401, call("GET", "/desired?revision=0", next, null).statusCode());
        assertEquals(401, call("POST", "/adopt", next, "{\"expectedEpoch\":\"0\"}").statusCode());
        assertEquals(
                401,
                call("POST", "/credentials/prepare", next, request("rotate-A", 0)).statusCode());
        assertEquals(
                409,
                call("POST", "/credentials/prepare", old, request("conflict", 0)).statusCode());
        assertEquals(
                409,
                call("POST", "/credentials/activate", next, request("conflict", 0)).statusCode());
        assertEquals(
                409,
                call("POST", "/credentials/activate", next, request("rotate-A", 1)).statusCode());
        var active = success(call("POST", "/credentials/activate", next, request("rotate-A", 0)));
        assertEquals(Set.of("requestId", "credentialRevision", "state"), fields(active));
        assertEquals("ACTIVE", active.get("state").asText());
        assertEquals("rotate-A", active.get("requestId").asText());
        assertEquals("1", active.get("credentialRevision").asText());
        // Simulated lost response: retain durable next, discard service process, advance beyond
        // grace.
        context.close();
        start();
        seconds.set(301);
        assertEquals(
                active,
                success(call("POST", "/credentials/activate", next, request("rotate-A", 0))));
        assertEquals(200, call("GET", "/status", next, null).statusCode());
        assertEquals(200, call("POST", "/adopt", next, "{\"expectedEpoch\":\"0\"}").statusCode());
        assertEquals(401, call("GET", "/status", old, null).statusCode());
        assertEquals(
                401,
                call("POST", "/credentials/prepare", old, request("rotate-A", 0)).statusCode());
        assertEquals(
                401,
                call("POST", "/credentials/activate", old, request("rotate-A", 0)).statusCode());
        assertEquals(
                409, call("POST", "/credentials/activate", next, request("other", 0)).statusCode());
        assertEquals(
                200, call("GET", "/bootstrap", initial.bootstrapCredential(), null).statusCode());
    }

    @Test
    void oldEncryptedStateAndPreactivationCrashKeepCurrentBeyondGrace() throws Exception {
        var initial = enroll();
        var jdbc = new JdbcTemplate(db);
        String stored =
                jdbc.queryForObject(
                        "SELECT credential_ref FROM runtime_instance WHERE id=?",
                        String.class,
                        initial.runtimeInstanceId().value());
        var legacy =
                (com.fasterxml.jackson.databind.node.ObjectNode)
                        JSON.readTree(keys.decrypt(stored));
        legacy.remove(List.of("pending", "lastActivation"));
        jdbc.update(
                "UPDATE runtime_instance SET credential_ref=? WHERE id=?",
                keys.encrypt(JSON.writeValueAsString(legacy)),
                initial.runtimeInstanceId().value());
        String old = initial.managerCredential();
        String next = prepare(old, "before-crash", 0);
        context.close();
        start();
        seconds.set(601);
        assertEquals(200, call("GET", "/status", old, null).statusCode());
        assertTrue(
                next.equals(prepare(old, "before-crash", 0)),
                "exact preparation retry must retain the same future key");
        assertEquals(401, call("GET", "/status", next, null).statusCode());
        success(call("POST", "/credentials/activate", old, request("before-crash", 0)));
        seconds.set(900);
        assertEquals(200, call("GET", "/status", old, null).statusCode());
        seconds.set(901);
        assertEquals(401, call("GET", "/status", old, null).statusCode());
        assertEquals(200, call("GET", "/status", next, null).statusCode());
    }

    @Test
    void pendingPrincipalCheckedAgainUnderTransactionCannotSurviveRevocation() throws Exception {
        String old = enroll().managerCredential();
        String next = prepare(old, "race", 0);
        var pendingPrincipal = service.authenticateActivation(next);
        assertThrows(SecurityException.class, () -> service.status(pendingPrincipal));
        service.rotateManager(service.authenticate(old), "revoke-after-filter", 0, true);
        assertThrows(
                SecurityException.class,
                () -> service.activateManager(pendingPrincipal, "race", 0));
        assertEquals(
                401, call("POST", "/credentials/activate", next, request("race", 0)).statusCode());
        String fresh = prepare(old, "after-revoke", 1);
        assertFalse(next.equals(fresh));
        success(call("POST", "/credentials/activate", fresh, request("after-revoke", 1)));
        for (int revision = 2; revision < 5; revision++) {
            String successor = prepare(fresh, "round-" + revision, revision);
            success(
                    call(
                            "POST",
                            "/credentials/activate",
                            successor,
                            request("round-" + revision, revision)));
            fresh = successor;
        }
        var row = service.require(service.authenticate(fresh), false);
        var state = JSON.readTree(keys.decrypt(row.getCredentialRef()));
        assertTrue(state.get("pending").isNull());
        assertTrue(state.get("lastActivation").isObject());
        assertEquals("round-4", state.at("/lastActivation/requestId").asText());
        assertTrue(row.getCredentialRef().getBytes(StandardCharsets.UTF_8).length < 4096);
    }

    @Test
    void statusEpochZeroIsObservationAndLostAdoptAckRequiresCurrentCas() throws Exception {
        var initial = enroll();
        String token = initial.managerCredential();
        var status = success(call("GET", "/status", token, null));
        assertEquals(
                Set.of("instanceRef", "controlFence", "admissionState", "lifecycleState"),
                fields(status));
        assertEquals("0", status.at("/controlFence/managerEpoch").asText());
        assertEquals("7", status.at("/instanceRef/tenantId").asText());
        assertEquals("7", status.at("/instanceRef/workspaceId").asText());
        assertEquals(
                Long.toString(initial.runtimeInstanceId().value()),
                status.at("/instanceRef/runtimeInstanceId").asText());
        assertEquals("CLOSED", status.get("admissionState").asText());
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        ManagedProtocol.managed(
                                "controlFence/v1",
                                JSON.treeToValue(
                                        status.get("controlFence"),
                                        ManagedProtocol.ControlFence.class)));
        assertEquals(
                "1",
                success(call("POST", "/adopt", token, "{\"expectedEpoch\":\"0\"}"))
                        .get("managerEpoch")
                        .asText());
        assertEquals(
                "1",
                success(call("GET", "/status", token, null))
                        .at("/controlFence/managerEpoch")
                        .asText());
        assertEquals(409, call("POST", "/adopt", token, "{\"expectedEpoch\":\"0\"}").statusCode());
        assertEquals(
                "2",
                success(call("POST", "/adopt", token, "{\"expectedEpoch\":\"1\"}"))
                        .get("managerEpoch")
                        .asText());
        for (String denied : List.of(initial.bootstrapCredential(), "worker-token", "user-jwt")) {
            assertTrue(
                    Set.of(401, 403).contains(call("GET", "/status", denied, null).statusCode()));
        }
        assertEquals(404, call("POST", "/status", token, "{}").statusCode());
        assertEquals(404, call("GET", "/status/unknown", token, null).statusCode());
    }

    @Test
    void revokeLegacyRotationExpiryAndCrossInstanceCannotResurrectPending() throws Exception {
        for (boolean revoke : List.of(false, true)) {
            String old = enroll().managerCredential();
            String next = prepare(old, "pending", 0);
            var rotated =
                    success(
                            call(
                                    "POST",
                                    "/credentials/rotate",
                                    old,
                                    "{\"requestId\":\"legacy\",\"expectedCredentialRevision\":\"0\",\"revokePrevious\":"
                                            + revoke
                                            + "}"));
            assertEquals(
                    401,
                    call("POST", "/credentials/activate", next, request("pending", 0))
                            .statusCode());
            assertEquals(
                    409,
                    call(
                                    "POST",
                                    "/credentials/activate",
                                    rotated.get("managerCredential").asText(),
                                    request("pending", 0))
                            .statusCode());
        }
        String old = enroll().managerCredential();
        String next = prepare(old, "expire", 0);
        String other = enroll().managerCredential();
        assertEquals(
                409,
                call("POST", "/credentials/activate", other, request("expire", 0)).statusCode());
        // Change addressing only: signature must bind instance identity.
        String[] pieces = next.split("\\.");
        String payload =
                new String(Base64.getUrlDecoder().decode(pieces[1]), StandardCharsets.UTF_8);
        var otherAuth = service.authenticate(other);
        String[] address = payload.split(":");
        address[1] = Long.toString(otherAuth.instanceId());
        String forged =
                pieces[0]
                        + "."
                        + Base64.getUrlEncoder()
                                .withoutPadding()
                                .encodeToString(
                                        String.join(":", address).getBytes(StandardCharsets.UTF_8))
                        + "."
                        + pieces[2];
        assertEquals(
                401,
                call("POST", "/credentials/activate", forged, request("expire", 0)).statusCode());
        seconds.set(2592001);
        assertEquals(
                401,
                call("POST", "/credentials/activate", next, request("expire", 0)).statusCode());
        assertEquals(
                401, call("POST", "/credentials/prepare", old, request("expire", 0)).statusCode());
    }

    @Test
    void concurrentPrepareAndActivateUseOneDurableCasAndCurrentCanActivate() throws Exception {
        String old = enroll().managerCredential();
        var pool = Executors.newFixedThreadPool(2);
        try {
            var latch = new CountDownLatch(1);
            var left =
                    pool.submit(
                            () -> {
                                latch.await();
                                return call("POST", "/credentials/prepare", old, request("one", 0));
                            });
            var right =
                    pool.submit(
                            () -> {
                                latch.await();
                                return call("POST", "/credentials/prepare", old, request("two", 0));
                            });
            latch.countDown();
            var a = left.get(15, TimeUnit.SECONDS);
            var b = right.get(15, TimeUnit.SECONDS);
            assertEquals(
                    new TreeSet<>(List.of(200, 409)),
                    new TreeSet<>(List.of(a.statusCode(), b.statusCode())));
            var prepared = JSON.readTree((a.statusCode() == 200 ? a : b).body());
            String request = request(prepared.get("requestId").asText(), 0);
            String next = prepared.get("managerCredential").asText();
            var currentActivation =
                    pool.submit(() -> call("POST", "/credentials/activate", old, request));
            var pendingActivation =
                    pool.submit(() -> call("POST", "/credentials/activate", next, request));
            assertEquals(200, pendingActivation.get(15, TimeUnit.SECONDS).statusCode());
            assertTrue(
                    Set.of(200, 403)
                            .contains(currentActivation.get(15, TimeUnit.SECONDS).statusCode()));
            assertEquals(
                    "1",
                    success(call("POST", "/credentials/activate", next, request))
                            .get("credentialRevision")
                            .asText());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void newRoutesDenyRegistrationAndMalformedDtoAndPreventCaching() throws Exception {
        var registration =
                service.register(
                        new RuntimeInstanceService.RegistrationRequest(
                                "scopes-" + UUID.randomUUID(), "fixture"),
                        new RuntimeInstanceService.AuthenticatedPrincipal(7, 7));
        String registrationToken = registration.registrationCredential();
        assertEquals(403, call("GET", "/status", registrationToken, null).statusCode());
        for (String route : List.of("/credentials/prepare", "/credentials/activate")) {
            assertEquals(
                    403,
                    call("POST", route, registrationToken, request("request", 0)).statusCode());
        }
        String old = enroll().managerCredential();
        for (String body :
                List.of(
                        "{\"requestId\":123,\"expectedCredentialRevision\":\"0\"}",
                        "{\"requestId\":\"x\",\"expectedCredentialRevision\":\"0\",\"extra\":true}")) {
            assertEquals(400, call("POST", "/credentials/prepare", old, body).statusCode());
        }
        var prepared = call("POST", "/credentials/prepare", old, request("cache", 0));
        assertEquals("no-store", prepared.headers().firstValue("Cache-Control").orElse(null));
        String next = success(prepared).get("managerCredential").asText();
        // No content length: enforce the same bound for streamed/chunked activation bodies.
        var streamed =
                HttpRequest.newBuilder(URI.create(base + "/credentials/activate"))
                        .header("Authorization", "Bearer " + next)
                        .header("Content-Type", "application/json")
                        .POST(
                                HttpRequest.BodyPublishers.ofInputStream(
                                        () ->
                                                new java.io.ByteArrayInputStream(
                                                        " "
                                                                .repeat(16385)
                                                                .getBytes(StandardCharsets.UTF_8))))
                        .build();
        assertEquals(413, client.send(streamed, HttpResponse.BodyHandlers.ofString()).statusCode());
        var active = call("POST", "/credentials/activate", next, request("cache", 0));
        assertEquals(200, active.statusCode());
        assertEquals("no-store", active.headers().firstValue("Cache-Control").orElse(null));
        assertEquals(
                "no-store",
                call("GET", "/status", next, null)
                        .headers()
                        .firstValue("Cache-Control")
                        .orElse(null));
        seconds.set(2592001);
        assertEquals(401, call("GET", "/status", next, null).statusCode());
        assertEquals(
                401, call("POST", "/credentials/activate", next, request("cache", 0)).statusCode());
    }

    @Test
    void malformedRequestsAreBoundedAndCurrentOnlyPrepareRejectsPredecessor() throws Exception {
        var initial = enroll();
        String old = initial.managerCredential();
        for (String body :
                List.of(
                        "{\"requestId\":\"x\",\"expectedCredentialRevision\":0}",
                        "{\"requestId\":\"x\",\"expectedCredentialRevision\":\"00\"}",
                        "{\"requestId\":\"x\",\"expectedCredentialRevision\":null}",
                        request("x".repeat(129), 0))) {
            assertEquals(400, call("POST", "/credentials/prepare", old, body).statusCode());
        }
        assertEquals(
                413, call("POST", "/credentials/prepare", old, " ".repeat(16385)).statusCode());
        String next = prepare(old, "first", 0);
        success(call("POST", "/credentials/activate", old, request("first", 0)));
        assertEquals(
                403, call("POST", "/credentials/prepare", old, request("next", 1)).statusCode());
        assertEquals(
                403, call("POST", "/credentials/prepare", old, request("first", 0)).statusCode());
        assertEquals(
                403,
                call("POST", "/credentials/prepare", initial.bootstrapCredential(), request("x", 1))
                        .statusCode());
        assertEquals(
                404,
                call("POST", "/credentials/activate/unknown", next, request("first", 0))
                        .statusCode());
        assertEquals(404, call("GET", "/credentials/activate", next, null).statusCode());
        var stored =
                new JdbcTemplate(db)
                        .queryForObject(
                                "SELECT credential_ref FROM runtime_instance WHERE id=?",
                                String.class,
                                initial.runtimeInstanceId().value());
        assertFalse(stored.contains(next));
        assertTrue(stored.getBytes(StandardCharsets.UTF_8).length <= 16384);
        assertTrue(keys.decrypt(stored).getBytes(StandardCharsets.UTF_8).length <= 8192);
    }
}
