package com.aliyun.autowonder.runtimeinstance;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.auth.filter.AuthFilterConfig;
import com.aliyun.autowonder.auth.jwt.*;
import com.aliyun.autowonder.auth.session.SessionService;
import com.aliyun.autowonder.executor.*;
import com.aliyun.autowonder.setting.*;
import com.aliyun.autowonder.user.*;
import com.aliyun.autowonder.websocket.PresenceManager;
import com.aliyun.autowonder.workspace.*;

import org.junit.jupiter.api.*;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.web.servlet.context.AnnotationConfigServletWebServerApplicationContext;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.*;
import org.springframework.http.*;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Real embedded Tomcat, registered production filters, MVC and credential service; DAO persistence
 * separately uses MySQL.
 */
class RuntimeMachineAuthIntegrationTest {
    private static AnnotationConfigServletWebServerApplicationContext context;

    @BeforeAll
    static void startHttpFixture() {
        com.aliyun.autowonder.common.i18n.SystemMessages.render(
                "error.param_invalid", null, "invalid", Locale.US);
        // Match the other real-HTTP fixtures: register the production web stack
        // without bootstrapping unrelated, process-wide SpringApplication listeners.
        context = new AnnotationConfigServletWebServerApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(
                new org.springframework.core.env.MapPropertySource("test", Map.of("server.port", "0")));
        context.register(App.class);
        context.refresh();
    }

    @AfterAll
    static void closeHttpFixture() {
        if (context != null) {
            context.close();
            context = null;
        }
    }
    @Configuration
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
        RuntimeInstanceController.class,
        RuntimeControlExceptionHandler.class
    })
    static class App {
        static final java.util.concurrent.atomic.AtomicLong offsetSeconds =
                new java.util.concurrent.atomic.AtomicLong();
        static final java.time.Clock clock =
                new java.time.Clock() {
                    public java.time.ZoneId getZone() {
                        return java.time.ZoneOffset.UTC;
                    }

                    public java.time.Clock withZone(java.time.ZoneId zone) {
                        return this;
                    }

                    public java.time.Instant instant() {
                        return java.time.Instant.now().plusSeconds(offsetSeconds.get());
                    }
                };

        @Bean
        JwtService jwt() {
            return mock(JwtService.class);
        }

        @Bean
        SessionService sessions() {
            return mock(SessionService.class);
        }

        @Bean
        UserDao users() {
            return mock(UserDao.class);
        }

        @Bean
        WorkspaceMemberDao members() {
            return mock(WorkspaceMemberDao.class);
        }

        @Bean
        WorkspaceDao workspaces() {
            return mock(WorkspaceDao.class);
        }

        @Bean
        RuntimeInstanceService instances() {
            var dao = mock(RuntimeInstanceDao.class);
            var rows = new ConcurrentHashMap<Long, RuntimeInstanceDO>();
            var ids = new AtomicLong(100);
            doAnswer(
                            a -> {
                                var row = (RuntimeInstanceDO) a.getArgument(0);
                                row.setId(ids.incrementAndGet());
                                rows.put(row.getId(), row);
                                return null;
                            })
                    .when(dao)
                    .insert(any());
            when(dao.findById(anyLong(), anyLong()))
                    .thenAnswer(
                            a -> {
                                var row = rows.get(a.getArgument(1));
                                return row != null && row.getTenantId().equals(a.getArgument(0))
                                        ? row
                                        : null;
                            });
            when(dao.lockById(anyLong(), anyLong()))
                    .thenAnswer(a -> dao.findById(a.getArgument(0), a.getArgument(1)));
            when(dao.updateState(any(), anyLong(), anyLong())).thenReturn(1);
            when(dao.compareAndSetManagerEpoch(anyLong(),anyLong(),anyLong())).thenAnswer(a -> {
                var row=dao.findById(a.getArgument(0),a.getArgument(1));
                return row!=null && java.util.Objects.equals(row.getManagerEpoch(),a.getArgument(2))?1:0;
            });
            var bindings = mock(ExecutorDao.class);
            when(bindings.findManagedById(anyLong(), anyLong())).thenReturn(null);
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
                                    "test",
                                    List.of(
                                            new RuntimeReleaseController.ComponentDigest(
                                                    "runtime", "b".repeat(64))),
                                    "fixture-signature"));
            return new RuntimeInstanceService(
                    dao,
                    bindings,
                    new RuntimeCredentialService(clock),
                    com.aliyun.autowonder.security.crypto.TestSecretCrypto.create(),
                    mock(TokenService.class),
                    new ManagedCompatibilityGate(true, () -> true, Set.of("v1")),
                    mock(PresenceManager.class),
                    releases);
        }

        @Bean
        FilterRegistrationBean<RuntimeMachineAuthFilter> machine(
                RuntimeInstanceService service, WorkspaceDao workspace) {
            return new RuntimeInstanceConfiguration()
                    .runtimeMachineAuthRegistration(service, workspace);
        }

        @Bean RuntimeClientMaintenanceService maintenance() { return mock(RuntimeClientMaintenanceService.class); }
        @Bean RuntimeBootstrapService bootstrap() { return mock(RuntimeBootstrapService.class); }
        @Bean RuntimeManagementService management(RuntimeInstanceService service,RuntimeInstanceOperationDao operations) {
            return new RuntimeManagementService(service,mock(RuntimeInstanceDao.class),operations,mock(ExecutorDao.class),mock(PresenceManager.class),mock(com.aliyun.autowonder.agent.AgentDao.class),mock(ExecutorService.class),mock(ProviderBindingPolicy.class),mock(org.springframework.jdbc.core.JdbcTemplate.class));
        }
        @Bean
        RuntimeInstanceOperationDao operationDao() { return mock(RuntimeInstanceOperationDao.class); }

        @Bean
        RuntimeInstanceOperationService operations(RuntimeInstanceService service, RuntimeInstanceOperationDao operations) {
            return new RuntimeInstanceOperationService(mock(RuntimeInstanceDao.class), operations, service, new RuntimeReleaseController("", ""));
        }
    }

    @Test void bootstrapTicketRenewalRevokesOldTicketAndFreezeKeepsEnrollmentTarget() {
        var actor=new RuntimeInstanceService.AuthenticatedPrincipal(1,1);
        String request="bootstrap-"+java.util.UUID.randomUUID();
        var created=service.registerOnboarding(new RuntimeInstanceService.RegistrationRequest(request,"bootstrap"),actor,request);
        long id=created.runtimeInstanceId().value();
        var first=service.bootstrapRegistration(actor,id,"first","linux");
        assertEquals(first,service.bootstrapRegistration(actor,id,"first","linux"));
        var auth=service.authenticate(first.registrationCredential());
        assertEquals("first",service.bootstrapIdentity(auth,"linux").get("requestId"));
        assertThrows(SecurityException.class,()->service.bootstrapIdentity(auth,"windows"));
        assertThrows(IllegalStateException.class,()->service.bootstrapRegistration(actor,id,"first","windows"));
        var switched=service.bootstrapRegistration(actor,id,"windows-command","windows");
        assertEquals("windows-command",service.bootstrapIdentity(service.authenticate(switched.registrationCredential()),"windows").get("requestId"));
        assertThrows(SecurityException.class,()->service.authenticate(first.registrationCredential()));
        assertThrows(SecurityException.class,()->service.bootstrapRegistration(new RuntimeInstanceService.AuthenticatedPrincipal(2,2),id,"other","linux"));
        var renewed=service.bootstrapRegistration(actor,id,"second","linux");
        assertThrows(SecurityException.class,()->service.authenticate(switched.registrationCredential()));
        assertThrows(SecurityException.class,()->service.authenticate(first.registrationCredential()));
        var fresh=service.authenticate(renewed.registrationCredential());
        var manifest=new RuntimeReleaseController.SignedManifest(1,"frozen-release","linux","amd64","https://example.test/r","a".repeat(64),"runtime",1,"key",List.of(),"signature");
        service.freezeEnrollmentManifest(fresh,manifest);
        service.freezeEnrollmentManifest(fresh,manifest);
        assertEquals(manifest,service.exchange(fresh,"second","linux","amd64").manifest());
        assertThrows(IllegalStateException.class,()->service.bootstrapRegistration(actor,id,"third","linux"));
    }

    RuntimeInstanceOperationDao operationDao;
    TestRestTemplate http;
    RuntimeInstanceService service;
    WorkspaceDao workspaces;
    JwtService jwt;
    UserDao users;
    private RuntimeInstanceService.InstanceRegistration registration;

    @BeforeEach
    void setup() {
        operationDao = context.getBean(RuntimeInstanceOperationDao.class);
        service = context.getBean(RuntimeInstanceService.class);
        workspaces = context.getBean(WorkspaceDao.class);
        jwt = context.getBean(JwtService.class);
        users = context.getBean(UserDao.class);
        http = new TestRestTemplate(new RestTemplateBuilder()
                .rootUri("http://localhost:" + context.getWebServer().getPort()));
        reset(jwt, users, workspaces, operationDao);
        when(workspaces.countUsable(anyLong())).thenReturn(1L);
        when(jwt.parse(anyString())).thenThrow(new IllegalArgumentException());
        registration =
                service.register(
                        new RuntimeInstanceService.RegistrationRequest(
                                "install-" + UUID.randomUUID(), "fixture"),
                        new RuntimeInstanceService.AuthenticatedPrincipal(7, 7));
    }

    private ResponseEntity<String> call(String method, String path, String token, String body) {
        return call(method, path, token, body, null);
    }

    private ResponseEntity<String> call(String method, String path, String token, String body, String acceptLanguage) {
        var h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        if (token != null) h.setBearerAuth(token);
        if (acceptLanguage != null) h.set("Accept-Language", acceptLanguage);
        var response=http.exchange(path,HttpMethod.valueOf(method),new HttpEntity<>(body,h),String.class);
        if(response.getStatusCodeValue()==405)System.err.println("R7_HTTP_DIAGNOSTIC "+method+" "+http.getRootUri()+path+" "+response.getHeaders()+" "+response.getBody());
        return response;
    }

    private RuntimeInstanceService.InitialAuthorization authorize() {
        return service.exchange(
                service.authenticate(registration.registrationCredential()),
                "r1",
                "darwin",
                "arm64");
    }

    @AfterEach
    void resetClock() {
        App.offsetSeconds.set(0);
    }

    @Test void activeDisconnectUsesManagerScopeAndRejectsRetiredEpochOverRealHttp() {
        var initial=authorize();
        var auth=service.authenticate(initial.managerCredential());
        var fence=service.adoptManager(auth,0);
        String route="/api/runtime-control/v1/disconnect";
        String body="{\"managerEpoch\":\""+fence.managerEpoch().value()+"\"}";
        assertEquals(401,call("POST",route,null,body).getStatusCodeValue());
        assertEquals(403,call("POST",route,registration.registrationCredential(),body).getStatusCodeValue());
        assertEquals(403,call("POST",route,initial.bootstrapCredential(),body).getStatusCodeValue());
        assertEquals(204,call("POST",route,initial.managerCredential(),body).getStatusCodeValue());
        assertEquals("OFFLINE",service.status(auth).lifecycleState());
        assertEquals("CLOSED",service.status(auth).admissionState());
        assertEquals(409,call("POST",route,initial.managerCredential(),body).getStatusCodeValue());
    }

    @Test void clientMaintenanceRoutesRequireManagerCredentialsAndAnActiveWorkspace() {
        var initial=authorize();
        var maintenance=context.getBean(RuntimeClientMaintenanceService.class);
        var queued=new RuntimeInstanceOperationDO();queued.setId(1L);queued.setRuntimeInstanceId(registration.runtimeInstanceId().value());queued.setOperationType("UPGRADE");queued.setRequestId("r");queued.setPhase("REQUESTED");queued.setOpVersion(0L);queued.setTargetRelease("0.4.2");queued.setTargetDigest("a".repeat(64));queued.setFrozenInventory("{}");
        when(maintenance.upgrade(any(RuntimeCredentialService.InstanceAuth.class),any(RuntimeClientMaintenanceService.Upgrade.class))).thenReturn(queued);
        for(String route:List.of("/api/runtime-control/v1/client-maintenance","/api/runtime-control/v1/client-maintenance/upgrade")) {
            String method=route.endsWith("upgrade")?"POST":"GET";
            String body=method.equals("POST")?"{\"requestId\":\"r\",\"targetRelease\":\"0.4.2\",\"targetDigest\":\""+"a".repeat(64)+"\"}":null;
            assertEquals(403,call(method,route,initial.bootstrapCredential(),body).getStatusCodeValue());
            assertEquals(200,call(method,route,initial.managerCredential(),body).getStatusCodeValue());
            when(workspaces.countUsable(7L)).thenReturn(0L);
            assertEquals(403,call(method,route,initial.managerCredential(),body).getStatusCodeValue());
            when(workspaces.countUsable(7L)).thenReturn(1L);
        }
    }

    @Test void replacementTicketOnlyWorksOnInitialRoutesAndStillRequiresAnActiveWorkspace() {
        var initial=authorize();
        var ticket=service.prepareReinstallation(new RuntimeInstanceService.AuthenticatedPrincipal(7,7),registration.runtimeInstanceId().value(),"replace-http","darwin");
        assertDoesNotThrow(()->service.authenticate(initial.managerCredential()));
        assertEquals(200,call("POST","/api/runtime-control/v1/enrollment",ticket.registrationCredential(),"{\"os\":\"darwin\",\"arch\":\"arm64\"}").getStatusCodeValue());
        for(String route:List.of("/status","/desired","/bootstrap"))
            assertEquals(401,call("GET","/api/runtime-control/v1"+route,ticket.registrationCredential(),null).getStatusCodeValue());
        when(workspaces.countUsable(7L)).thenReturn(0L);
        assertEquals(403,call("POST","/api/runtime-control/v1/enrollment",ticket.registrationCredential(),"{\"os\":\"darwin\",\"arch\":\"arm64\"}").getStatusCodeValue());
        when(workspaces.countUsable(7L)).thenReturn(1L);App.offsetSeconds.set(601);
        assertEquals(401,call("POST","/api/runtime-control/v1/enrollment",ticket.registrationCredential(),"{\"os\":\"darwin\",\"arch\":\"arm64\"}").getStatusCodeValue());
    }

    @Test
    void httpFixtureDoesNotChangeProcessWideCommandPermissions() throws Exception {
        var command = java.nio.file.Path.of(System.getProperty("java.home"), "bin", "keytool");
        var process = assertDoesNotThrow(
                () -> new ProcessBuilder(command.toString(), "-help")
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                        .redirectError(ProcessBuilder.Redirect.DISCARD)
                        .start(),
                "HTTP authentication fixture must not restrict unrelated tests in the same JVM");
        try {
            assertTrue(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(0, process.exitValue());
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    @Test void enrollmentBodyIsBoundedBeforeBindingForFixedLengthAndChunkedRequests() throws Exception {
        String route="/api/runtime-control/v1/enrollment";
        String body="{\"os\":\"darwin\",\"arch\":\"arm64\"}"+" ".repeat(1024*1024);
        assertEquals(413,call("POST",route,registration.registrationCredential(),body).getStatusCodeValue());
        var factory=new org.springframework.http.client.SimpleClientHttpRequestFactory();factory.setBufferRequestBody(false);
        var request=factory.createRequest(java.net.URI.create(http.getRootUri()+route),HttpMethod.POST);
        request.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        request.getHeaders().setBearerAuth(registration.registrationCredential());
        request.getBody().write(body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        try(var response=request.execute()){assertEquals(413,response.getRawStatusCode());}
    }
    @Test void enrollmentIsOnlyAccessibleWithRegistrationScopeAtRealHttpBoundary() {
        String route="/api/runtime-control/v1/enrollment", body="{\"os\":\"darwin\",\"arch\":\"arm64\"}";
        assertEquals(401,call("POST",route,null,body).getStatusCodeValue());
        assertEquals(200,call("POST",route,registration.registrationCredential(),body).getStatusCodeValue());
        var initial=authorize();
        assertEquals(403,call("POST",route,initial.managerCredential(),body).getStatusCodeValue());
        assertEquals(403,call("POST",route,initial.bootstrapCredential(),body).getStatusCodeValue());
        assertEquals(404,call("GET",route,registration.registrationCredential(),null).getStatusCodeValue());
    }

    @Test void storageHandoffRouteRequiresManagerAndRealTransactionAuthority() throws Exception {
        var initial=authorize();String route="/api/runtime-control/v1/bindings/handoff";
        assertEquals(403,call("POST",route,initial.bootstrapCredential(),"{}").getStatusCodeValue());
        assertEquals(401,call("POST",route,"worker","{}").getStatusCodeValue());
        assertEquals(503,call("POST",route,initial.managerCredential(),"{}").getStatusCodeValue());
    }

    @Test
    void bootstrapRepairResolvesOnlyOwnCommittedOrFrozenPendingDigest() throws Exception {
        var initial = authorize();
        var bootstrapAuth = service.authenticate(initial.bootstrapCredential());
        var row = service.require(bootstrapAuth, false);
        String base = "/api/runtime-control/v1/releases/";
        assertEquals(200, call("GET", base + "a".repeat(64), initial.bootstrapCredential(), null).getStatusCodeValue());
        assertEquals(403, call("GET", base + "c".repeat(64), initial.bootstrapCredential(), null).getStatusCodeValue());
        assertEquals(200, call("GET", base + "a".repeat(64), initial.managerCredential(), null).getStatusCodeValue());
        assertEquals(403, call("GET", "/api/runtime-control/v1/bootstrap", initial.managerCredential(), null).getStatusCodeValue());
        assertEquals(401, call("GET", base + "a".repeat(64), "worker", null).getStatusCodeValue());
        var committed = repairOperation(bootstrapAuth, 11L, "c".repeat(64), "COMMITTED");
        committed.setReceipt("{\"requestId\":\"repair-11\",\"managerEpoch\":1,\"targetDigest\":\"" + "c".repeat(64) + "\",\"receiptId\":\"receipt-11\"}");
        when(operationDao.findLatestCommittedUpgrade(bootstrapAuth.tenantId(), bootstrapAuth.instanceId())).thenReturn(committed);
        // The original frozen /bootstrap remains initial; repair follows the actual committed target.
        assertEquals(200, call("GET", base + "c".repeat(64), initial.bootstrapCredential(), null).getStatusCodeValue());
        assertEquals(200, call("GET", base + "c".repeat(64), initial.managerCredential(), null).getStatusCodeValue());
        assertEquals(403, call("GET", base + "a".repeat(64), initial.bootstrapCredential(), null).getStatusCodeValue());
        var pending = repairOperation(bootstrapAuth, 12L, "d".repeat(64), "VERIFYING");
        row.setActiveOperationId(12L);
        when(operationDao.findById(bootstrapAuth.tenantId(), bootstrapAuth.instanceId(), 12L)).thenReturn(pending);
        assertEquals(200, call("GET", base + "d".repeat(64), initial.bootstrapCredential(), null).getStatusCodeValue());
        pending.setPhase("STAGING");
        assertEquals(200, call("GET", base + "d".repeat(64), initial.managerCredential(), null).getStatusCodeValue());
        pending.setPhase("REQUESTED");
        assertEquals(403, call("GET", base + "d".repeat(64), initial.bootstrapCredential(), null).getStatusCodeValue());
        assertEquals(403, call("GET", base + "d".repeat(64), initial.managerCredential(), null).getStatusCodeValue());
        pending.setPhase("VERIFYING");
        pending.setRuntimeInstanceId(bootstrapAuth.instanceId() + 1);
        assertEquals(403, call("GET", base + "d".repeat(64), initial.bootstrapCredential(), null).getStatusCodeValue());
        assertEquals(403, call("GET", base + "d".repeat(64), initial.managerCredential(), null).getStatusCodeValue());
        var other = service.register(new RuntimeInstanceService.RegistrationRequest("other-" + UUID.randomUUID(), "other"), new RuntimeInstanceService.AuthenticatedPrincipal(7,7));
        var otherInitial = service.exchange(service.authenticate(other.registrationCredential()), "other", "darwin", "arm64");
        assertEquals(403, call("GET", base + "c".repeat(64), otherInitial.bootstrapCredential(), null).getStatusCodeValue());
        assertEquals(403, call("GET", base + "c".repeat(64), otherInitial.managerCredential(), null).getStatusCodeValue());
        assertEquals(403, call("GET", base + "e".repeat(64), initial.bootstrapCredential(), null).getStatusCodeValue());
        assertEquals(403, call("GET", base + "e".repeat(64), initial.managerCredential(), null).getStatusCodeValue());
        when(workspaces.countUsable(7L)).thenReturn(0L);
        assertEquals(403, call("GET", base + "c".repeat(64), initial.managerCredential(), null).getStatusCodeValue());
    }

    @Test
    void exactStagingLookupAndQcaFrozenReleaseReadsKeepTheirSeparateBoundaries() throws Exception {
        var initial = authorize();
        var auth = service.authenticate(initial.managerCredential());
        var row = service.require(auth, false);
        String digest = "d".repeat(64);
        String path = "/api/runtime-control/v1/releases/" + digest;
        var op = repairOperation(auth, 12L, digest, "STAGING");
        when(operationDao.findById(auth.tenantId(), auth.instanceId(), 12L)).thenReturn(op);
        assertEquals(403, call("GET", path, initial.managerCredential(), null).getStatusCodeValue());
        row.setActiveOperationId(12L);
        assertNotNull(service.managerStagingTarget(auth, digest));
        assertEquals(200, call("GET", path, initial.managerCredential(), null).getStatusCodeValue());
        assertEquals(403, call("GET", path.replace(digest, "b".repeat(64)), initial.managerCredential(), null).getStatusCodeValue());
        op.setOperationType("STOP");
        assertEquals(403, call("GET", path, initial.managerCredential(), null).getStatusCodeValue());
        op.setOperationType("UPGRADE");
        op.setPhase("VERIFYING");
        assertNull(service.managerStagingTarget(auth, digest));
        // QCA revalidates the same frozen instance target beyond its staging-only lookup.
        assertEquals(200, call("GET", path, initial.managerCredential(), null).getStatusCodeValue());
        op.setPhase("REQUESTED");
        assertNull(service.managerStagingTarget(auth, digest));
        assertEquals(403, call("GET", path, initial.managerCredential(), null).getStatusCodeValue());
        op.setPhase("STAGING");
        op.setRuntimeInstanceId(auth.instanceId() + 1);
        assertEquals(403, call("GET", path, initial.managerCredential(), null).getStatusCodeValue());
    }

    private RuntimeInstanceOperationDO repairOperation(RuntimeCredentialService.InstanceAuth auth, long id, String digest, String phase) throws Exception {
        var manifest = new RuntimeReleaseController.SignedManifest(1, "release-" + id, "darwin", "arm64", "https://example.com/release", digest, "runtime", 1, "test", List.of(new RuntimeReleaseController.ComponentDigest("runtime", "b".repeat(64))), Base64.getEncoder().encodeToString(new byte[64]));
        var op = new RuntimeInstanceOperationDO();
        op.setId(id); op.setTenantId(auth.tenantId()); op.setRuntimeInstanceId(auth.instanceId());
        op.setRequestId("repair-" + id);op.setOperationType("UPGRADE");op.setTargetRelease(manifest.releaseKey());
        op.setTargetDigest(digest);op.setPhase(phase);
        op.setFrozenInventory(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(Map.of("manifest", manifest)));
        return op;
    }

    @Test void lifecycleProofRoutesRequireManagerAndProoflessCommitIsClosed() throws Exception {
        var initial=authorize();String active="/api/runtime-control/v1/operations/active";
        var absent=call("GET",active,initial.managerCredential(),null);
        assertEquals(204,absent.getStatusCodeValue());
        assertNull(absent.getBody());
        assertEquals(403,call("GET",active,initial.bootstrapCredential(),null).getStatusCodeValue());
        assertEquals(401,call("GET",active,"worker",null).getStatusCodeValue());
        assertEquals(400,call("POST","/api/runtime-control/v1/operations/commit",initial.managerCredential(),"{\"requestId\":\"proofless\",\"managerEpoch\":\"0\",\"targetDigest\":\""+"a".repeat(64)+"\",\"receiptId\":\"string-only\"}").getStatusCodeValue());
        assertEquals(403,call("POST","/api/runtime-control/v1/operations/commit-proof",initial.bootstrapCredential(),"{}").getStatusCodeValue());
        assertEquals(400,call("POST","/api/runtime-control/v1/operations/failure",initial.managerCredential(),"{\"requestId\":\"failure\",\"managerEpoch\":1,\"outcome\":\"FAILED\"}").getStatusCodeValue());
    }

    @Test
    void expiredRegistrationCredentialIsRejectedByTheRealChain() throws Exception {
        App.offsetSeconds.set(601);
        var response = call(
                "POST",
                "/api/runtime-control/v1/register",
                registration.registrationCredential(),
                "{\"requestId\":\"r1\",\"os\":\"darwin\",\"arch\":\"arm64\"}");
        assertEquals(401, response.getStatusCodeValue());
        var body = new com.fasterxml.jackson.databind.ObjectMapper().readTree(response.getBody());
        assertEquals("10402", body.get("code").asText());
        assertTrue(body.get("message").asText().contains("重新初始化"));
    }

    @Test
    void machineCredentialRejectionsUseDedicatedErrorCodeAndLocalizedGuidance() throws Exception {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var missing = call("GET", "/api/runtime-control/v1/desired", null, null);
        assertEquals(401, missing.getStatusCodeValue());
        var missingBody = mapper.readTree(missing.getBody());
        assertEquals("10402", missingBody.get("code").asText());
        assertTrue(missingBody.get("message").asText().contains("重新初始化"));
        assertFalse(missingBody.get("message").asText().equals("未登录或登录已失效"));

        var invalid = call("GET", "/api/runtime-control/v1/desired", "worker", null);
        assertEquals(401, invalid.getStatusCodeValue());
        assertEquals("10402", mapper.readTree(invalid.getBody()).get("code").asText());

        var english = call("GET", "/api/runtime-control/v1/desired", "worker", null, "en-US");
        assertEquals(401, english.getStatusCodeValue());
        var englishBody = mapper.readTree(english.getBody());
        assertEquals("10402", englishBody.get("code").asText());
        assertTrue(englishBody.get("message").asText().contains("Reinitialize"));

        var initial = authorize();
        var wrongScope = call("POST", "/api/runtime-control/v1/inventory", initial.bootstrapCredential(), "{}");
        assertEquals(403, wrongScope.getStatusCodeValue());
        var wrongScopeBody = mapper.readTree(wrongScope.getBody());
        assertEquals("10402", wrongScopeBody.get("code").asText());
        assertTrue(wrongScopeBody.get("message").asText().contains("重新初始化"));
    }

    @Test
    void realChainRegistersStartsAndSeparatesBootstrapManagerWorkerAndUser() throws Exception {
        var response =
                call(
                        "POST",
                        "/api/runtime-control/v1/register",
                        registration.registrationCredential(),
                        "{\"requestId\":\"r1\",\"os\":\"darwin\",\"arch\":\"arm64\"}");
        assertEquals(200, response.getStatusCodeValue());
        var initial = authorize();
        var body = new com.fasterxml.jackson.databind.ObjectMapper().readTree(response.getBody());
        assertTrue(body.get("runtimeInstanceId").isTextual());
        assertEquals(initial.bootstrapCredential(), body.get("bootstrapCredential").asText());
        assertEquals(
                200,
                call(
                                "GET",
                                "/api/runtime-control/v1/bootstrap",
                                initial.bootstrapCredential(),
                                null)
                        .getStatusCodeValue());
        assertEquals(
                403,
                call("GET", "/api/runtime-control/v1/bootstrap", initial.managerCredential(), null)
                        .getStatusCodeValue());
        assertEquals(
                403,
                call(
                                "GET",
                                "/api/runtime-control/v1/desired?revision=0",
                                initial.bootstrapCredential(),
                                null)
                        .getStatusCodeValue());
        assertEquals(
                401,
                call("GET", "/api/runtime-control/v1/bootstrap", "worker", null)
                        .getStatusCodeValue());
        assertEquals(
                401,
                call("GET", "/api/runtime-control/v1/bootstrap", "user-jwt", null)
                        .getStatusCodeValue());
        assertEquals(
                404,
                call("GET", "/api/runtime-control/v1/unknown", initial.managerCredential(), null)
                        .getStatusCodeValue());
        assertEquals(
                401,
                call("GET", "/api/runtime-instances", initial.managerCredential(), null)
                        .getStatusCodeValue());
        assertEquals(
                403,
                call(
                                "GET",
                                "/api/runtime-control/v1/bindings/999/authorization",
                                initial.managerCredential(),
                                null)
                        .getStatusCodeValue());
    }

    @Test
    void realChainRotationRevokesOnlyManagerAndInvalidWorkspaceDeniesControl() throws Exception {
        var initial = authorize();
        var rotatedResponse =
                call(
                        "POST",
                        "/api/runtime-control/v1/credentials/rotate",
                        initial.managerCredential(),
                        "{\"requestId\":\"rotate-1\",\"expectedCredentialRevision\":\"0\",\"revokePrevious\":false}");
        assertEquals(200, rotatedResponse.getStatusCodeValue());
        String rotated =
                new com.fasterxml.jackson.databind.ObjectMapper()
                        .readTree(rotatedResponse.getBody())
                        .get("managerCredential")
                        .asText();
        assertEquals(
                200,
                call(
                                "POST",
                                "/api/runtime-control/v1/credentials/rotate",
                                rotated,
                                "{\"requestId\":\"revoke-1\",\"expectedCredentialRevision\":\"1\",\"revokePrevious\":true}")
                        .getStatusCodeValue());
        assertEquals(
                401,
                call(
                                "GET",
                                "/api/runtime-control/v1/desired?revision=0",
                                initial.managerCredential(),
                                null)
                        .getStatusCodeValue());
        assertEquals(
                200,
                call(
                                "GET",
                                "/api/runtime-control/v1/bootstrap",
                                initial.bootstrapCredential(),
                                null)
                        .getStatusCodeValue());
        when(workspaces.countUsable(7L)).thenReturn(0L);
        assertEquals(
                403,
                call("GET", "/api/runtime-control/v1/desired?revision=0", rotated, null)
                        .getStatusCodeValue());
    }

    @Test
    void controlCountersMustBeDecimalStringsAtTheActualHttpBoundary() {
        var initial = authorize();
        assertEquals(
                400,
                call(
                                "POST",
                                "/api/runtime-control/v1/adopt",
                                initial.managerCredential(),
                                "{\"expectedEpoch\":0}")
                        .getStatusCodeValue());
        assertEquals(
                400,
                call(
                                "POST",
                                "/api/runtime-control/v1/adopt",
                                initial.managerCredential(),
                                "{\"expectedEpoch\":null}")
                        .getStatusCodeValue());
        assertEquals(
                400,
                call(
                                "POST",
                                "/api/runtime-control/v1/adopt",
                                initial.managerCredential(),
                                "{\"expectedEpoch\":\"9223372036854775808\"}")
                        .getStatusCodeValue());

        assertEquals(
                400,
                call(
                                "POST",
                                "/api/runtime-control/v1/credentials/rotate",
                                initial.managerCredential(),
                                "{\"requestId\":\"rotate\",\"expectedCredentialRevision\":0,\"revokePrevious\":false}")
                        .getStatusCodeValue());
    }

    @Test
    void livePendingAccountAndUnusableWorkspaceCannotManageRuntime() {
        doReturn(new TokenPayload(42L, 7L, "test-jti")).when(jwt).parse("jwt");
        var user = new UserDO();
        user.setId(42L);
        user.setStatus(2);
        when(users.findById(42L)).thenReturn(user);
        assertEquals(401, call("GET", "/api/runtime-instances", "jwt", null).getStatusCodeValue());
        user.setStatus(0);
        when(workspaces.countUsable(7L)).thenReturn(0L);
        assertEquals(403, call("GET", "/api/runtime-instances", "jwt", null).getStatusCodeValue());
    }
}
