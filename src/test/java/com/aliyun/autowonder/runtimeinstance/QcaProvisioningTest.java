package com.aliyun.autowonder.runtimeinstance;

import com.aliyun.autowonder.executor.*;
import com.aliyun.autowonder.executor.dto.CreateExecutorRequest;
import com.aliyun.autowonder.agent.*;
import com.aliyun.autowonder.websocket.*;
import com.aliyun.autowonder.redis.RedisManager;
import static org.mockito.Mockito.*;
import com.aliyun.autowonder.security.crypto.SecretCrypto;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import com.qoder.cloudagents.ManagedClient;
import com.qoder.cloudagents.auth.AuthMode;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import static org.junit.jupiter.api.Assertions.*;

/** Config-only QCA bindings: creation validates PAT+endpoint with a read-only model list and never creates cloud
 * resources; retirement cleans up runtime-created per-dispatch resources by the shared binding_key metadata. */
class QcaProvisioningTest {
    final ObjectMapper json = new ObjectMapper();
    JdbcTemplate jdbc; HttpServer server; QcaBindingService service;
    final AtomicInteger environmentLists = new AtomicInteger();
    final AtomicInteger modelLists = new AtomicInteger(), cloudCreates = new AtomicInteger(), searches = new AtomicInteger();
    final AtomicInteger sessionDeletes = new AtomicInteger(), envDeletes = new AtomicInteger(), envArchives = new AtomicInteger(), fileDeletes = new AtomicInteger();
    final AtomicInteger agentArchives = new AtomicInteger(), legacyRetrieves = new AtomicInteger();
    final List<String> clientBaseUrls = new CopyOnWriteArrayList<>();
    final List<JsonNode> searchRequests = new CopyOnWriteArrayList<>();
    final List<String> writes = new CopyOnWriteArrayList<>();
    final List<JsonNode> cloudCreateRequests = new CopyOnWriteArrayList<>();
    int cloudCreateStatus = 500;
    boolean invalidPat, endlessSearch;
    /** Search results by resource type ("sessions","environments","agents"); a second page is served for "page-2". */
    final Map<String,List<ObjectNode>> found = new HashMap<>(), secondPage = new HashMap<>();
    final Map<String,Integer> deleteStatus = new HashMap<>();
    final Map<String,ObjectNode> legacy = new HashMap<>();
    final SecretCrypto encryption = com.aliyun.autowonder.security.crypto.TestSecretCrypto.create();
    @BeforeEach void setup() throws Exception {
        var ds=new JdbcDataSource();ds.setURL("jdbc:h2:mem:qca"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");jdbc=new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE executor(id BIGINT PRIMARY KEY,tenant_id BIGINT,agent_id BIGINT,name VARCHAR(128),client_kind VARCHAR(128),launch_config TEXT,token_ref TEXT,config_version INT DEFAULT 1,runtime_instance_id BIGINT,management_mode VARCHAR(16),provider_id VARCHAR(128),provider_identity TEXT,desired_state VARCHAR(32),worker_generation BIGINT,is_deleted INT DEFAULT 0,runtime_binding_request_id VARCHAR(128),runtime_binding_request_sha256 VARCHAR(64),UNIQUE(tenant_id,runtime_instance_id,runtime_binding_request_id))");
        Path migration=Path.of("docs/migration/V134__qca_binding_credentials.sql");
        assertTrue(Files.exists(migration), "QCA durable encrypted configuration migration required");
        jdbc.execute("ALTER TABLE executor ADD COLUMN provider_credential_ref TEXT NULL");
        // H2 cannot execute MySQL information_schema/PREPARE; run the durable table definition.
        String ddl=Files.readString(migration);ddl=ddl.substring(ddl.indexOf("CREATE TABLE"));
        jdbc.execute(ddl.replace(" CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin", "").replace(" ENGINE=InnoDB DEFAULT CHARSET=utf8mb4", ""));
        server=HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/", exchange -> {
            try {
                String path=exchange.getRequestURI().getPath(), method=exchange.getRequestMethod();
                String body=new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8);
                String query=Objects.toString(exchange.getRequestURI().getRawQuery(),"");
                assertTrue(exchange.getRequestHeaders().getFirst("Authorization").startsWith("Bearer "));
                int status=200; Object response;
                String[] parts=path.replaceAll("^/+","").split("/");
                String type=parts[0], id=parts.length>1?parts[1]:null;
                if(invalidPat) {status=401;response=Map.of("error","external-sensitive-response");}
                else if(path.equals("/models")) {
                    modelLists.incrementAndGet();
                    response=Map.of("data",List.of(Map.of("id","auto","is_enabled",false),Map.of("id","z-model","is_enabled",true),Map.of("id","a-model","is_enabled",true)));
                } else if(path.equals("/environments") && method.equals("GET")) {
                    environmentLists.incrementAndGet(); assertTrue(query.contains("include_archived=false")); assertTrue(query.contains("limit=100"));
                    boolean second = query.contains("page-2");
                    var data = second && !endlessSearch ? secondPage.getOrDefault("environment-list", List.of()) : found.getOrDefault("environment-list", List.of());
                    var page = new LinkedHashMap<String,Object>(); page.put("data", data);
                    boolean more = endlessSearch || !second && secondPage.containsKey("environment-list"); page.put("has_more", more);
                    if (more) page.put("next_page", endlessSearch ? "repeat-page" : "page-2"); response = page;
                } else if(parts.length==1 && method.equals("POST")) {
                    cloudCreates.incrementAndGet();cloudCreateRequests.add(json.readTree(body));status=cloudCreateStatus;
                    response=Map.of("error",cloudCreateStatus==500?"creation is forbidden at binding time":"provider model rejected");
                } else if("search".equals(id)) {
                    searches.incrementAndGet();
                    searchRequests.add(body.isBlank()?json.createObjectNode().put("query",query):json.readTree(body));
                    boolean second=body.contains("page-2") || query.contains("page-2");
                    var data=second&&!endlessSearch?secondPage.getOrDefault(type,List.of()):found.getOrDefault(type,List.of());
                    var page=new LinkedHashMap<String,Object>();page.put("data",data);
                    boolean more=endlessSearch || !second && secondPage.containsKey(type);
                    page.put("has_more",more);
                    if(more) page.put("next_page",endlessSearch?"page-"+UUID.randomUUID():"page-2");
                    response=page;
                } else if(method.equals("DELETE") && id!=null) {
                    writes.add("delete:"+type+":"+id);
                    if(type.equals("sessions")) sessionDeletes.incrementAndGet(); else if(type.equals("files")) fileDeletes.incrementAndGet(); else if(type.equals("environments")) envDeletes.incrementAndGet();
                    status=deleteStatus.getOrDefault(id,200);
                    response=status==200?Map.of("id",id,"deleted",true):Map.of("error","external-sensitive-response");
                } else if(method.equals("POST") && parts.length==3 && parts[2].equals("archive")) {
                    writes.add("archive:"+type+":"+id);
                    if(type.equals("agents")) agentArchives.incrementAndGet(); else envArchives.incrementAndGet();
                    response=json.createObjectNode().put("id",id).put("archived_at","2026-11-16T00:00:00Z");
                } else if(method.equals("GET") && id!=null && legacy.containsKey(id)) {
                    legacyRetrieves.incrementAndGet();response=legacy.get(id);
                } else {status=404;response=Map.of("error","not_found");}
                byte[] bytes=json.writeValueAsBytes(response);exchange.getResponseHeaders().add("Content-Type","application/json");exchange.sendResponseHeaders(status,bytes.length);exchange.getResponseBody().write(bytes);
            } finally {exchange.close();}
        });server.start();service=newService();
    }
    QcaBindingService newService() {
        BiFunction<String,String,ManagedClient> clients=(pat,apiBaseURL) -> {clientBaseUrls.add(apiBaseURL);
            return ManagedClient.builder().authMode(AuthMode.PAT).pat(pat).baseUrl("http://127.0.0.1:"+server.getAddress().getPort()).build();};
        return new QcaBindingService(jdbc,encryption,clients);
    }
    @AfterEach void stop() {if(server!=null)server.stop(0);}
    CreateExecutorRequest request() {var r=new CreateExecutorRequest();r.setName("cloud");r.setClientKind("QODER_CLOUD_AGENT");return r;}
    QcaBindingService.Provisioned provision(CreateExecutorRequest r,String pat) { return provision(r,pat,null,null); }
    QcaBindingService.Provisioned provision(CreateExecutorRequest r,String pat,String region,String endpoint) {
        return service.provision(1L,9L,8L,"stable",r,pat,region,endpoint,null);
    }
    ObjectNode storedSecret() {
        return (ObjectNode)assertDoesNotThrow(() -> json.readTree(encryption.decrypt(jdbc.queryForObject("SELECT credential_ref FROM qca_binding_provision",String.class))));
    }
    void assertNoCloudResources() {
        assertEquals(0,cloudCreates.get(),"binding creation must not create any Agent, Environment or Session");
        assertEquals(0,searches.get());assertEquals(0,writes.size());
    }

    List<QcaBindingService.EnvironmentChoice> environmentCatalog(String pat) {
        return service.availableEnvironments(pat, "international", null);
    }
    @Test void newBindingsDeclareTaskAndConversationWithoutCreatingCloudResources() {
        var created=provision(request(),"synthetic-pat");
        assertEquals(List.of("task","conversation"),created.providerIdentity().environmentRef().capabilities());
        assertEquals(created,provision(request(),"synthetic-pat"));
        assertNoCloudResources();
    }
    @Test void environmentCatalogAuthorizesBeforeSdkAndLeavesCredentialsWriteOnly() {
        var f = managed(); var request = new QcaBindingService.ModelCatalogRequest("synthetic-env-pat", "china", null);
        assertThrows(SecurityException.class, () -> f.management.qcaEnvironments(new RuntimeInstanceService.AuthenticatedPrincipal(2, 2), 9, request));
        f.runtime.setWorkspaceAuthorization("2");
        assertThrows(SecurityException.class, () -> f.management.qcaEnvironments(actor, 9, request));
        assertTrue(clientBaseUrls.isEmpty()); assertEquals(0, environmentLists.get());
        f.runtime.setWorkspaceAuthorization("1");
        assertTrue(f.management.qcaEnvironments(actor, 9, request).isEmpty());
        assertEquals(List.of(QcaBindingService.CHINA_API_BASE_URL), clientBaseUrls);
        assertFalse(json.valueToTree(request).toString().contains("synthetic-env-pat")); assertFalse(request.toString().contains("synthetic-env-pat"));
        assertNoCloudResources();
    }
    @Test void environmentCatalogFiltersInvalidIdsAndBoundsSafeNamesWithIdFallback() {
        found.put("environment-list", List.of(json.createObjectNode().put("id", "bad/id"), json.createObjectNode().put("id", "x".repeat(129)),
                json.createObjectNode().put("id", "null-name").putNull("archived_at"), json.createObjectNode().put("id", "long-name").put("name", "n".repeat(513)).putNull("archived_at"),
                json.createObjectNode().put("id", "control-name").put("name", "unsafe\nname").putNull("archived_at"), json.createObjectNode().put("id", "opaque_123-ABC").put("name", "n".repeat(512)).putNull("archived_at")));
        var choices = environmentCatalog("synthetic-env-pat");
        assertEquals(List.of("control-name", "long-name", "null-name", "opaque_123-ABC"), choices.stream().map(QcaBindingService.EnvironmentChoice::id).toList());
        for (var choice : choices.subList(0, 3)) assertEquals(choice.id(), choice.name());
        assertEquals(512, choices.get(3).name().length()); assertNoCloudResources();
    }
    @Test void emptyEnvironmentSelectionPreservesOldDefaultRetryHashAndPrivateWire() {
        var original = provision(request(), "synthetic-env-pat");
        var replay = service.provision(1, 9, 8, "stable", request(), "synthetic-env-pat", null, null, "");
        assertEquals(original, replay); assertFalse(storedSecret().has("selectedEnvironmentId"));
        assertEquals(0, legacyRetrieves.get()); assertEquals(0, environmentLists.get()); assertNoCloudResources();
    }
    @Test void environmentPreviewUsesReadOnlyActiveBoundedSortedPaginationWithoutCredentialPersistence() throws Exception {
        found.put("environment-list", List.of(json.createObjectNode().put("id", "z-env").put("name", "Z environment").putNull("archived_at"), json.createObjectNode().put("id", "archived-env").put("archived_at", "2026-11-16T00:00:00Z")));
        secondPage.put("environment-list", List.of(json.createObjectNode().put("id", "a-env").put("name", "").putNull("archived_at")));
        var choices = json.valueToTree(environmentCatalog("synthetic-env-pat"));
        assertEquals(json.readTree("[{\"id\":\"a-env\",\"name\":\"a-env\"},{\"id\":\"z-env\",\"name\":\"Z environment\"}]"), choices);
        assertEquals(2, environmentLists.get());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM qca_binding_provision", Integer.class)); assertNoCloudResources();
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={
            "{\"data\":[],\"has_more\":false,\"next_page\":\"unexpected\"}",
            "{\"data\":[],\"has_more\":true}",
            "{\"data\":null,\"has_more\":false}"})
    void environmentCatalogRejectsContradictoryOrIncompletePagination(String response) {
        var transport = mock(com.qoder.cloudagents.core.http.HttpTransport.class);
        when(transport.execute(any())).thenAnswer(call -> java.util.concurrent.CompletableFuture.completedFuture(
                new com.qoder.cloudagents.core.http.HttpResponse(200, Map.of("Content-Type", List.of("application/json")),
                        new java.io.ByteArrayInputStream(response.getBytes(StandardCharsets.UTF_8)))));
        service = new QcaBindingService(jdbc, encryption, (pat, url) -> ManagedClient.builder().authMode(AuthMode.PAT).pat(pat).baseUrl(url).transport(transport).build());
        var error = assertThrows(com.aliyun.autowonder.common.error.BizException.class, () -> environmentCatalog("synthetic-env-pat"));
        assertNull(error.getCause()); verify(transport).execute(any()); verifyNoMoreInteractions(transport); assertNoCloudResources();
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={
            "{\"id\":\"env-active\"}",
            "{\"id\":\"env-active\",\"archived_at\":\"\"}",
            "{\"id\":\"env-active\",\"archived_at\":\"   \"}",
            "{\"id\":\"env-active\",\"archived_at\":\"\\t\"}",
            "{\"id\":\"env-active\",\"archived_at\":\"\\n\"}",
            "{\"id\":\"env-active\",\"archived_at\":false}",
            "{\"id\":\"env-active\",\"archived_at\":true}",
            "{\"id\":\"env-active\",\"archived_at\":0}",
            "{\"id\":\"env-active\",\"archived_at\":{}}",
            "{\"id\":\"env-active\",\"archived_at\":[]}"})
    void environmentCatalogRejectsMissingOrMalformedArchivedAt(String response) throws Exception {
        found.put("environment-list", List.of((ObjectNode) json.readTree(response)));
        var error = assertThrows(com.aliyun.autowonder.common.error.BizException.class, () -> environmentCatalog("synthetic-env-pat"));
        assertEquals("runtime.qca.provision_failed", error.getMessageKey()); assertNull(error.getCause());
        assertEquals(1, environmentLists.get());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM qca_binding_provision", Integer.class)); assertNoCloudResources();
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={
            "{\"data\":[]}", "{\"data\":[],\"has_more\":null}",
            "{\"data\":[],\"has_more\":\"false\"}", "{\"data\":[],\"has_more\":0}",
            "{\"data\":[],\"has_more\":{}}", "{\"data\":[],\"has_more\":[]}"})
    void environmentCatalogRejectsMissingOrMalformedHasMoreOnEveryPage(String response) {
        for (boolean second : List.of(false, true)) {
            var reads = new AtomicInteger();
            var transport = mock(com.qoder.cloudagents.core.http.HttpTransport.class);
            when(transport.execute(any())).thenAnswer(call -> {
                String page = second && reads.incrementAndGet() == 1
                        ? "{\"data\":[{\"id\":\"first-env\",\"archived_at\":null}],\"has_more\":true,\"next_page\":\"page-2\"}" : response;
                return java.util.concurrent.CompletableFuture.completedFuture(new com.qoder.cloudagents.core.http.HttpResponse(200,
                        Map.of("Content-Type", List.of("application/json")), new java.io.ByteArrayInputStream(page.getBytes(StandardCharsets.UTF_8))));
            });
            service = new QcaBindingService(jdbc, encryption, (pat, url) -> ManagedClient.builder().authMode(AuthMode.PAT).pat(pat).baseUrl(url).transport(transport).build());
            var error = assertThrows(com.aliyun.autowonder.common.error.BizException.class, () -> environmentCatalog("synthetic-env-pat"));
            assertEquals("runtime.qca.provision_failed", error.getMessageKey()); assertNull(error.getCause());
            verify(transport, times(second ? 2 : 1)).execute(any()); verifyNoMoreInteractions(transport);
        }
        assertNoCloudResources();
    }
    @Test void environmentCatalogAcceptsExactlyTenPagesWithExplicitBooleanPaginationAndNullArchive() {
        var reads = new AtomicInteger();
        var transport = mock(com.qoder.cloudagents.core.http.HttpTransport.class);
        when(transport.execute(any())).thenAnswer(call -> {
            int index = reads.incrementAndGet();
            var page = json.createObjectNode().put("has_more", index < 10);
            page.putArray("data").add(json.createObjectNode().put("id", "env-" + index).putNull("archived_at"));
            if (index < 10) page.put("next_page", "page-" + index);
            return java.util.concurrent.CompletableFuture.completedFuture(new com.qoder.cloudagents.core.http.HttpResponse(200,
                    Map.of("Content-Type", List.of("application/json")), new java.io.ByteArrayInputStream(json.writeValueAsBytes(page))));
        });
        service = new QcaBindingService(jdbc, encryption, (pat, url) -> ManagedClient.builder().authMode(AuthMode.PAT).pat(pat).baseUrl(url).transport(transport).build());
        assertEquals(List.of("env-1", "env-10", "env-2", "env-3", "env-4", "env-5", "env-6", "env-7", "env-8", "env-9"),
                environmentCatalog("synthetic-env-pat").stream().map(QcaBindingService.EnvironmentChoice::id).toList());
        assertEquals(10, reads.get()); verify(transport, times(10)).execute(any()); verifyNoMoreInteractions(transport); assertNoCloudResources();
    }
    @Test void environmentCatalogStopsAfterTenUniquePagesAndRejectsOversizedPages() {
        var reads = new AtomicInteger();
        var transport = mock(com.qoder.cloudagents.core.http.HttpTransport.class);
        when(transport.execute(any())).thenAnswer(call -> {
            int page = reads.incrementAndGet();
            String response = "{\"data\":[{\"id\":\"env-" + page + "\",\"archived_at\":null}],\"has_more\":true,\"next_page\":\"page-" + page + "\"}";
            return java.util.concurrent.CompletableFuture.completedFuture(new com.qoder.cloudagents.core.http.HttpResponse(200,
                    Map.of("Content-Type", List.of("application/json")), new java.io.ByteArrayInputStream(response.getBytes(StandardCharsets.UTF_8))));
        });
        service = new QcaBindingService(jdbc, encryption, (pat, url) -> ManagedClient.builder().authMode(AuthMode.PAT).pat(pat).baseUrl(url).transport(transport).build());
        assertThrows(com.aliyun.autowonder.common.error.BizException.class, () -> environmentCatalog("synthetic-env-pat")); assertEquals(10, reads.get());
        var oversized = new ArrayList<ObjectNode>();
        for (int i = 0; i < 101; i++) oversized.add(json.createObjectNode().put("id", "env-" + i));
        found.put("environment-list", oversized); service = newService();
        assertThrows(com.aliyun.autowonder.common.error.BizException.class, () -> environmentCatalog("synthetic-env-pat")); assertEquals(1, environmentLists.get()); assertNoCloudResources();
    }
    @Test void environmentPreviewFailsSafelyForAuthReflectionDuplicatesAndBrokenPagination() {
        invalidPat = true;
        var error = assertThrows(com.aliyun.autowonder.common.error.BizException.class, () -> environmentCatalog("synthetic-env-pat"));
        assertNull(error.getCause()); assertFalse(error.toString().contains("external-sensitive-response")); invalidPat = false;
        for (var data : List.of(List.of(json.createObjectNode().put("id", "synthetic-env-pat")), List.of(json.createObjectNode().put("id", "one").put("name", "synthetic-env-pat")), List.of(json.createObjectNode().put("id", "same").putNull("archived_at"), json.createObjectNode().put("id", "same").putNull("archived_at")))) {
            found.put("environment-list", data);
            assertThrows(com.aliyun.autowonder.common.error.BizException.class, () -> environmentCatalog("synthetic-env-pat"));
        }
        found.put("environment-list", List.of()); endlessSearch = true;
        int before = environmentLists.get();
        assertThrows(com.aliyun.autowonder.common.error.BizException.class, () -> environmentCatalog("synthetic-env-pat"));
        assertTrue(environmentLists.get() - before <= 10); assertNoCloudResources();
    }
    @Test void selectedEnvironmentIsRetrievedBeforeCompleteEncryptedAndPrivateOnlyWithRetryConflict() throws Exception {
        legacy.put("env-selected", json.createObjectNode().put("id", "env-selected").put("name", "Selected environment").putNull("archived_at"));
        var f = managed(); var mapper = json.copy().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        var wire = json.createObjectNode().put("requestId", "stable").put("agentId", 8).put("providerPat", "synthetic-env-pat").put("providerEnvironmentId", "env-selected");
        wire.set("executor", json.createObjectNode().put("name", "cloud").put("clientKind", "QODER_CLOUD_AGENT"));
        var selected = mapper.treeToValue(wire, RuntimeManagementService.CreateBinding.class);
        f.management.createRuntimeBinding(actor, 9, 3, selected);
        assertEquals(1, legacyRetrieves.get()); assertEquals(0, modelLists.get()); assertEquals("env-selected", storedSecret().path("selectedEnvironmentId").asText());
        assertFalse(storedSecret().has("environmentId")); assertFalse(storedSecret().has("agentId"));
        var credentials = mapper.valueToTree(service.credentialsForBinding(binding(), ProviderBindingPolicy.identity(binding())));
        assertEquals("env-selected", credentials.path("selectedEnvironmentId").asText()); assertFalse(credentials.has("environmentId")); assertFalse(credentials.has("agentId"));
        var auth = new RuntimeCredentialService.InstanceAuth(1, 9, 1, RuntimeCredentialService.Scope.MANAGER);
        assertEquals("env-selected", mapper.valueToTree(f.control.nativeBindingAuthorization(auth, 20, "binding:20:1")).at("/providerCredentials/selectedEnvironmentId").asText());
        assertFalse(mapper.valueToTree(f.control.desiredSnapshot(auth, 0, null)).toString().contains("env-selected"));
        assertFalse(mapper.valueToTree(f.management.detail(actor, 9, 0, 0)).toString().contains("env-selected"));
        f.management.createRuntimeBinding(actor, 9, 3, selected); assertEquals(1, legacyRetrieves.get());
        wire.put("providerEnvironmentId", "env-other");
        var changed = mapper.treeToValue(wire, RuntimeManagementService.CreateBinding.class);
        assertThrows(com.aliyun.autowonder.common.error.BizException.class, () -> f.management.createRuntimeBinding(actor, 9, 3, changed));
        assertThrows(com.aliyun.autowonder.common.error.BizException.class, () -> f.management.createRuntimeBinding(actor, 9, 3, wire("synthetic-env-pat"))); assertNoCloudResources();
    }
    @Test void selectedEnvironmentMustBeExactReadableAndActiveBeforeBindingCompletes() throws Exception {
        for (String selected : List.of("missing-env", "archived-env", "wrong-env", "bad/id", "x".repeat(129))) {
            jdbc.update("DELETE FROM qca_binding_provision");
            legacy.put("archived-env", json.createObjectNode().put("id", "archived-env").put("archived_at", "2026-11-16T00:00:00Z"));
            legacy.put("wrong-env", json.createObjectNode().put("id", "different-env").putNull("archived_at"));
            var mapper = json.copy().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
            var data = json.createObjectNode().put("requestId", "stable").put("agentId", 8).put("providerPat", "synthetic-env-pat").put("providerEnvironmentId", selected);
            data.set("executor", json.createObjectNode().put("name", "cloud").put("clientKind", "QODER_CLOUD_AGENT"));
            var request = mapper.treeToValue(data, RuntimeManagementService.CreateBinding.class); var f = managed();
            var error = assertThrows(com.aliyun.autowonder.common.error.BizException.class, () -> f.management.createRuntimeBinding(actor, 9, 3, request));
            assertNull(error.getCause()); assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM executor", Integer.class));
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM qca_binding_provision WHERE stage='COMPLETE'", Integer.class));
        }
        assertNoCloudResources();
    }
    @Test void sessionResourcesStayEncryptedAndPrivateAndFreezeRetryIdentity() throws Exception {
        legacy.put("vault-bootstrap", json.createObjectNode().put("id", "vault-bootstrap"));
        var f = managed();
        var selected = new RuntimeManagementService.CreateBinding("stable",8,request(),"synthetic-session-pat", "china",null,null,"tnl-intranet",List.of("vault-bootstrap"));
        f.management.createRuntimeBinding(actor,9,3,selected);
        assertEquals("tnl-intranet",storedSecret().path("selectedTunnelId").asText());
        assertEquals("vault-bootstrap",storedSecret().path("selectedVaultIds").get(0).asText());
        assertEquals(1,legacyRetrieves.get());
        var auth = new RuntimeCredentialService.InstanceAuth(1,9,1,RuntimeCredentialService.Scope.MANAGER);
        var privateWire = json.valueToTree(f.control.nativeBindingAuthorization(auth,20,"binding:20:1"));
        assertEquals("tnl-intranet",privateWire.at("/providerCredentials/selectedTunnelId").asText());
        assertEquals("vault-bootstrap",privateWire.at("/providerCredentials/selectedVaultIds/0").asText());
        for (var publicValue : List.of(f.control.desiredSnapshot(auth,0,null),f.management.detail(actor,9,0,0))) {
            String raw=json.writeValueAsString(publicValue);
            assertFalse(raw.contains("vault-bootstrap")); assertFalse(raw.contains("tnl-intranet")); assertFalse(raw.contains("synthetic-session-pat"));
        }
        f.management.createRuntimeBinding(actor,9,3,selected);
        assertEquals(1,legacyRetrieves.get());
        for (var changed : List.of(
                new RuntimeManagementService.CreateBinding("stable",8,request(),"synthetic-session-pat","china",null,null,"tnl-other",List.of("vault-bootstrap")),
                new RuntimeManagementService.CreateBinding("stable",8,request(),"synthetic-session-pat","china",null,null,"tnl-intranet",List.of("vault-other")))) {
            var error=assertThrows(com.aliyun.autowonder.common.error.BizException.class,()->f.management.createRuntimeBinding(actor,9,3,changed));
            assertEquals("runtime.qca.request_changed",error.getMessageKey());
        }
        assertNoCloudResources();
    }
    @Test void selectedVaultsMustBeReadableAndExactAndSessionIdsAreValidated() {
        legacy.put("vault-wrong",json.createObjectNode().put("id","other-vault"));
        for (String vault : List.of("vault-missing","vault-wrong","vault/unsafe","")) {
            jdbc.update("DELETE FROM qca_binding_provision");
            assertThrows(com.aliyun.autowonder.common.error.BizException.class,()->service.provision(1,9,8,"stable",request(),"synthetic-session-pat",null,null,null,"tnl-intranet",List.of(vault)));
            assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM qca_binding_provision WHERE stage='COMPLETE'",Integer.class));
        }
        for (var vaults : List.of(List.of("vault-a","vault-a"),Collections.nCopies(21,"vault-a"))) {
            assertThrows(com.aliyun.autowonder.common.error.BizException.class,()->service.provision(1,9,8,"stable",request(),"synthetic-session-pat",null,null,null,null,vaults));
        }
        assertThrows(com.aliyun.autowonder.common.error.BizException.class,()->service.provision(1,9,8,"stable",request(),"synthetic-session-pat",null,null,null,"tnl/unsafe",null));
        assertNoCloudResources();
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={
            "{\"id\":\"env-selected\"}",
            "{\"id\":\"env-selected\",\"archived_at\":\"\"}",
            "{\"id\":\"env-selected\",\"archived_at\":false}",
            "{\"id\":\"env-selected\",\"archived_at\":true}",
            "{\"id\":\"env-selected\",\"archived_at\":0}",
            "{\"id\":\"env-selected\",\"archived_at\":{}}",
            "{\"id\":\"env-selected\",\"archived_at\":[]}",
            "{\"archived_at\":null}", "{\"id\":null,\"archived_at\":null}",
            "{\"id\":false,\"archived_at\":null}", "{\"id\":0,\"archived_at\":null}",
            "{\"id\":{},\"archived_at\":null}", "{\"id\":[],\"archived_at\":null}"})
    void selectedEnvironmentRejectsMissingOrMalformedArchivedAtAndNonStringId(String response) throws Exception {
        legacy.put("env-selected", (ObjectNode) json.readTree(response));
        var f = managed();
        var selected = new RuntimeManagementService.CreateBinding("stable", 8, request(), "synthetic-env-pat", null, null, "env-selected");
        var error = assertThrows(com.aliyun.autowonder.common.error.BizException.class, () -> f.management.createRuntimeBinding(actor, 9, 3, selected));
        assertEquals("runtime.qca.provision_failed", error.getMessageKey()); assertNull(error.getCause());
        assertEquals(1, legacyRetrieves.get()); assertEquals(0, modelLists.get()); assertEquals(0, environmentLists.get());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM executor", Integer.class));
        assertEquals("NEW", jdbc.queryForObject("SELECT stage FROM qca_binding_provision", String.class)); assertNoCloudResources();
    }
    @Test void existingBindingModelsUseStoredCredentialsWithoutProvisioningAndRejectRetiredBindings() {
        var f=managed(); f.management.createRuntimeBinding(actor,9,3,wire("synthetic-binding-secret"));
        var secret=jdbc.queryForObject("SELECT provider_credential_ref FROM executor",String.class);
        var models=service.availableModelsForBinding(binding());
        assertEquals(List.of("a-model","z-model"),models.stream().map(QcaBindingService.ModelChoice::id).toList());
        assertFalse(json.valueToTree(models).toString().contains("synthetic"));
        assertEquals(secret,jdbc.queryForObject("SELECT provider_credential_ref FROM executor",String.class));
        assertEquals(1,modelLists.get()); assertNoCloudResources();
        jdbc.update("UPDATE qca_binding_provision SET stage='RETIRING'");
        assertEquals("runtime.qca.recovery_required",assertThrows(com.aliyun.autowonder.common.error.BizException.class,
                ()->service.availableModelsForBinding(binding())).getMessageKey());
        assertEquals(1,modelLists.get());
    }
    @Test void modelPreviewReturnsOnlyEnabledModelsWithoutPersistingCredentials() {
        var models = service.availableModels("synthetic-preview-secret", "international", null);
        assertEquals(List.of("a-model", "z-model"), models.stream().map(QcaBindingService.ModelChoice::id).toList());
        assertEquals("a-model", models.get(0).name());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM qca_binding_provision", Integer.class));
        assertFalse(json.valueToTree(models).toString().contains("synthetic-preview-secret"));
        assertEquals(1, modelLists.get());
        assertNoCloudResources();
    }
    @Test void modelPreviewAuthorizesRuntimeBeforeCallingTheSdk() {
        var f = managed();
        var request = new QcaBindingService.ModelCatalogRequest("synthetic-preview-secret", "international", null);
        assertThrows(SecurityException.class, () -> f.management.qcaModels(new RuntimeInstanceService.AuthenticatedPrincipal(2, 2), 9, request));
        assertEquals(0, modelLists.get());
        assertEquals(List.of("a-model", "z-model"), f.management.qcaModels(actor, 9, request).stream().map(QcaBindingService.ModelChoice::id).toList());
        assertFalse(json.valueToTree(request).toString().contains("synthetic-preview-secret"));
        assertFalse(request.toString().contains("synthetic-preview-secret"));
        assertNoCloudResources();
    }
    @Test void modelPreviewSanitizesSdkFailuresAndValidatesEndpointBeforeNetwork() {
        assertThrows(com.aliyun.autowonder.common.error.BizException.class, () -> service.availableModels("synthetic-preview-secret", "custom", "https://127.0.0.1"));
        assertEquals(0, modelLists.get());
        invalidPat = true;
        var error = assertThrows(com.aliyun.autowonder.common.error.BizException.class, () -> service.availableModels("synthetic-preview-secret", "international", null));
        assertNull(error.getCause());
        assertFalse(error.getMessage().contains("synthetic-preview-secret"));
        assertFalse(error.getMessage().contains("external-sensitive-response"));
    }
    @Test void maximumAsciiPatSurvivesSdkValidationAndReplay() {
        String pat = "a".repeat(8192);
        var first = provision(request(), pat);
        assertEquals(pat, storedSecret().path("pat").asText());
        assertEquals(first.credentialRef(), provision(request(), pat).credentialRef());
        assertNoCloudResources();
    }

    @Test void sdkRejectsNonAsciiPatWithoutExposingItOrCompletingProvisioning() {
        String pat = "密".repeat(8192);
        var error = assertThrows(com.aliyun.autowonder.common.error.BizException.class,
                () -> provision(request(), pat));
        assertFalse(error.getMessage().contains(pat));
        assertNull(error.getCause());
        assertEquals("NEW", jdbc.queryForObject("SELECT stage FROM qca_binding_provision", String.class));
        assertEquals(pat, storedSecret().path("pat").asText());
        assertNoCloudResources();
    }

    @Test void maximumUtf8EnvelopeSurvivesProvisioningAndReplayWithLocalClientFactory() {
        String pat = "密".repeat(8192);
        // The SDK only accepts header-safe tokens. Isolate its validation for this
        // storage boundary, keeping the real service, SecretCrypto and SQL round trip.
        service = new QcaBindingService(jdbc, encryption, (value, endpoint) -> {
            assertEquals(pat, value);
            return ManagedClient.builder().authMode(AuthMode.PAT).pat("synthetic-storage-test")
                    .baseUrl("http://127.0.0.1:" + server.getAddress().getPort()).build();
        });
        var first = provision(request(), pat);
        assertTrue(first.credentialRef().startsWith("enc:v1:"));
        assertTrue(first.credentialRef().length() > 16384 && first.credentialRef().length() <= 65535);
        assertEquals(pat, storedSecret().path("pat").asText());
        assertEquals(first.credentialRef(), provision(request(), pat).credentialRef());
        assertNoCloudResources();
    }

    @Test void anExplicitAutoModelIsAcceptedWithoutCatalogAdmissionOrSubstitution() {
        var request = request();
        request.setModel("auto");
        assertEquals("auto", assertDoesNotThrow(() -> provision(request, "synthetic-binding-secret")).model());
        assertEquals("auto", storedSecret().path("model").asText());
        assertEquals(0, modelLists.get()); assertNoCloudResources();
    }
    @Test void provisionPersistsConfigurationOnlyAndCreatesZeroCloudResources() throws Exception {
        var result=provision(request(),"synthetic-binding-secret");var value=json.valueToTree(result);
        assertEquals("auto",result.model());
        String authority=result.providerIdentity().accountScopeRef();
        assertTrue(authority.startsWith("aw-qca:"));
        assertEquals("qca-binding-"+ManagedBindingConfiguration.sha256(authority).substring(0,32),result.providerIdentity().environmentRef().opaqueId());
        assertEquals("remote",result.providerIdentity().environmentRef().kind());
        assertEquals(List.of("task","conversation"),result.providerIdentity().environmentRef().capabilities());
        assertDoesNotThrow(() -> ManagedProtocol.managed("sessionRef/v1", new ManagedProtocol.SessionRef("qca",authority,"cloud-session",result.providerIdentity().environmentRef(),"v1")),
                "the derived binding ref must satisfy sessionRef/v1 validation");
        assertTrue(new QcaProviderDescriptorSource().descriptor(result.providerIdentity()).verified());
        assertEquals(new QcaBindingService.Endpoint("international",QcaBindingService.INTERNATIONAL_API_BASE_URL,null),result.endpoint());
        assertFalse(value.toString().contains("synthetic-binding-secret"));assertFalse(result.toString().contains("synthetic-binding-secret"));
        var rows=jdbc.queryForList("SELECT * FROM qca_binding_provision");assertEquals(1,rows.size());assertFalse(rows.toString().contains("synthetic-binding-secret"));
        assertEquals("COMPLETE",rows.get(0).get("stage"));assertTrue(rows.get(0).get("credential_ref").toString().startsWith("enc:v1:"));
        var secret=storedSecret();
        assertEquals(Set.of("pat","apiBaseURL","region","model","authorityRef","tenantId","runtimeInstanceId","nonce"),
                Set.copyOf(com.google.common.collect.Lists.newArrayList(secret.fieldNames())));
        assertEquals("auto",secret.path("model").asText());
        assertEquals("synthetic-binding-secret",secret.path("pat").asText());
        assertEquals(QcaBindingService.INTERNATIONAL_API_BASE_URL,secret.path("apiBaseURL").asText());
        assertEquals("international",secret.path("region").asText());assertEquals(authority,secret.path("authorityRef").asText());
        assertEquals(0,modelLists.get());assertNoCloudResources();
        assertEquals(List.of(QcaBindingService.INTERNATIONAL_API_BASE_URL),clientBaseUrls);
        // Idempotent replay: COMPLETE needs no SDK call; any changed input is a changed request.
        assertEquals(result,provision(request(),"synthetic-binding-secret"));assertEquals(0,modelLists.get());
        assertEquals("runtime.qca.request_changed",assertThrows(com.aliyun.autowonder.common.error.BizException.class,()->provision(request(),"changed-synthetic-secret")).getMessageKey());
        var changed=request();changed.setName("other");assertThrows(RuntimeException.class,()->provision(changed,"synthetic-binding-secret"));
        assertEquals("runtime.qca.request_changed",assertThrows(com.aliyun.autowonder.common.error.BizException.class,()->provision(request(),"synthetic-binding-secret","china",null)).getMessageKey());
        assertEquals("runtime.qca.request_changed",assertThrows(com.aliyun.autowonder.common.error.BizException.class,()->provision(request(),"synthetic-binding-secret","custom","https://qca.example.com")).getMessageKey());
        assertNoCloudResources();
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
            "international,,https://api.qoder.com/api/v1/cloud,",
            "china,,https://api.qoder.com.cn/api/v1/cloud,",
            "custom,https://qca.example.com,https://qca.example.com/api/v1/cloud,qca.example.com",
            "custom,https://QCA.Example.com/,https://qca.example.com/api/v1/cloud,qca.example.com",
            "custom,https://qca.example.com:8443/gateway,https://qca.example.com:8443/gateway/api/v1/cloud,qca.example.com:8443",
            "custom,https://qca.example.com/gateway/api/v1/cloud,https://qca.example.com/gateway/api/v1/cloud,qca.example.com",
            "custom,https://qca.example.com/api/v1/cloud/,https://qca.example.com/api/v1/cloud,qca.example.com",
            "custom,https://10.1.2.3,https://10.1.2.3/api/v1/cloud,10.1.2.3"})
    void regionsMapToExactSdkBaseUrls(String region,String endpoint,String apiBaseURL,String host) {
        assertEquals(new QcaBindingService.Endpoint(region,apiBaseURL,host),QcaBindingService.endpoint(region,endpoint));
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"https://qca.example.com:0", "https://qca.example.com:65536", "https://qca.example.com:"})
    void customEndpointRejectsInvalidPorts(String endpoint) {
        assertEquals("runtime.qca.endpoint_invalid",assertThrows(com.aliyun.autowonder.common.error.BizException.class,
                ()->QcaBindingService.endpoint("custom",endpoint)).getMessageKey());
    }
    @Test void explicitConfiguredModelPersistsWhenModelCatalogIsUnavailableWithoutSdkCalls() {
        var transport=mock(com.qoder.cloudagents.core.http.HttpTransport.class);
        when(transport.execute(any())).thenAnswer(call -> java.util.concurrent.CompletableFuture.completedFuture(
                new com.qoder.cloudagents.core.http.HttpResponse(503, Map.of("Content-Type",List.of("application/json")),
                        new java.io.ByteArrayInputStream("{\"error\":\"catalog unavailable\"}".getBytes(StandardCharsets.UTF_8)))));
        service=new QcaBindingService(jdbc,encryption,(pat,url)->ManagedClient.builder().authMode(AuthMode.PAT).pat(pat).baseUrl(url).transport(transport).build());
        var executor=request();executor.setModel("configured/model-v1");
        var f=managed();
        var wire=new RuntimeManagementService.CreateBinding("stable",8,executor,"synthetic-binding-secret","china",null,null);
        assertEquals(Map.of("executorId","20"),assertDoesNotThrow(() -> f.management.createRuntimeBinding(actor,9,3,wire)));
        assertEquals("configured/model-v1",ExecutorLaunchConfigService.parse(binding().getLaunchConfig()).model);
        assertEquals("configured/model-v1",storedSecret().path("model").asText());
        assertEquals("COMPLETE",jdbc.queryForObject("SELECT stage FROM qca_binding_provision",String.class));
        assertEquals("READY",jdbc.queryForObject("SELECT desired_state FROM executor",String.class));
        assertEquals(QcaBindingService.CHINA_API_BASE_URL,storedSecret().path("apiBaseURL").asText());
        assertEquals(Map.of("executorId","20"),assertDoesNotThrow(() -> f.management.createRuntimeBinding(actor,9,3,wire)));
        verifyNoInteractions(transport);assertEquals(0,modelLists.get());assertNoCloudResources();
    }
    @Test void omittedRegionKeepsTheOriginalInternationalDefault() {
        assertEquals(QcaBindingService.INTERNATIONAL_API_BASE_URL,QcaBindingService.endpoint(null,null).apiBaseURL());
    }
    @Test void chinaAndCustomRegionsValidateAndPersistTheirOwnBaseUrl() {
        var china=provision(request(),"synthetic-binding-secret","china",null);
        assertEquals(QcaBindingService.CHINA_API_BASE_URL,china.endpoint().apiBaseURL());
        assertEquals(List.of(QcaBindingService.CHINA_API_BASE_URL),clientBaseUrls);
        assertEquals(QcaBindingService.CHINA_API_BASE_URL,storedSecret().path("apiBaseURL").asText());
        assertEquals("china",storedSecret().path("region").asText());
        jdbc.update("DELETE FROM qca_binding_provision");clientBaseUrls.clear();
        var custom=provision(request(),"synthetic-binding-secret","custom","https://qca.example.com/prefix");
        assertEquals(new QcaBindingService.Endpoint("custom","https://qca.example.com/prefix/api/v1/cloud","qca.example.com"),custom.endpoint());
        assertEquals(List.of("https://qca.example.com/prefix/api/v1/cloud"),clientBaseUrls);
        assertEquals("https://qca.example.com/prefix/api/v1/cloud",storedSecret().path("apiBaseURL").asText());
        assertEquals(custom,provision(request(),"synthetic-binding-secret","custom","https://qca.example.com/prefix"));
        assertEquals(0,modelLists.get());assertNoCloudResources();
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"http://qca.example.com","ftp://qca.example.com","qca.example.com","//qca.example.com",
            "https://","https://user:pw@qca.example.com","https://user@qca.example.com","https://qca.example.com?x=1","https://qca.example.com/?",
            "https://qca.example.com#frag","https://qca.example.com/a/../b","https://qca.example.com/a%2F","https://qca.example.com/a b",
            " https://qca.example.com","https://qca.example.com\t","https://127.0.0.1","https://127.1.2.3:8443","https://[::1]","https://0.0.0.0",
            "https://169.254.169.254","https://169.254.1.1/latest","https://100.100.100.200","https://[fe80::1]","https://[::ffff:127.0.0.1]",
            "https://[::127.0.0.1]","https://[::]","https://[fd00:ec2::254]","https://localhost","https://api.localhost","https://metadata.google.internal",
            "https://2130706433","https://0x7f.0.0.1","https://017700000001","https://127.0.1","https://224.0.0.1","https://[fe80::1%25en0]"})
    void customEndpointRejectsUnsafeOrMalformedValuesBeforeAnyCall(String endpoint) {
        var error=assertThrows(com.aliyun.autowonder.common.error.BizException.class,()->provision(request(),"synthetic-binding-secret","custom",endpoint));
        assertEquals("runtime.qca.endpoint_invalid",error.getMessageKey());assertNull(error.getCause());
        assertTrue(clientBaseUrls.isEmpty());assertEquals(0,modelLists.get());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM qca_binding_provision",Integer.class));
    }
    @Test void regionAndEndpointMustAgree() {
        for(String[] pair:List.of(new String[]{"international","https://qca.example.com"},new String[]{"china","https://qca.example.com"},
                new String[]{"custom",null},new String[]{"custom",""},new String[]{"eu",null},new String[]{"",null},
                new String[]{"custom","https://"+"a".repeat(2040)+".com"})) {
            assertEquals("runtime.qca.endpoint_invalid",assertThrows(com.aliyun.autowonder.common.error.BizException.class,
                    ()->provision(request(),"synthetic-binding-secret",pair[0],pair[1])).getMessageKey());
        }
        assertTrue(clientBaseUrls.isEmpty());assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM qca_binding_provision",Integer.class));
    }
    @Test void durableFingerprintUsesCanonicalMapOrderingAndIncludesRegionAndEndpoint() throws Exception {
        var mapperField=QcaBindingService.class.getDeclaredField("JSON");mapperField.setAccessible(true);
        var mapper=(ObjectMapper)mapperField.get(null);
        assertTrue(mapper.isEnabled(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS), "Durable request fingerprint must not use randomized Map.of iteration order");
        var method=QcaBindingService.class.getDeclaredMethod("requestHash",long.class,CreateExecutorRequest.class,String.class,QcaBindingService.Endpoint.class,String.class,String.class,String.class,List.class);method.setAccessible(true);
        var canonical=new ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
        var mac=javax.crypto.Mac.getInstance("HmacSHA256");mac.init(new javax.crypto.spec.SecretKeySpec("fixed-nonce".getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
        String expected=HexFormat.of().formatHex(mac.doFinal(canonical.writeValueAsBytes(Map.of("agentId",8L,"executor",request(),"pat","synthetic-binding-secret",
                "region","china","apiBaseURL",QcaBindingService.CHINA_API_BASE_URL))));
        assertEquals(expected,method.invoke(null,8L,request(),"synthetic-binding-secret",QcaBindingService.endpoint("china",null),"fixed-nonce",null,null,null));
        assertNotEquals(expected,method.invoke(null,8L,request(),"synthetic-binding-secret",QcaBindingService.endpoint(null,null),"fixed-nonce",null,null,null));
    }
    @Test void invalidAuthForSelectedEnvironmentNeverCreatesCloudResourcesAndSafeBilingualErrorHasNoExternalBody() {
        legacy.put("env-selected",json.createObjectNode().put("id","env-selected").putNull("archived_at"));
        invalidPat=true;var error=assertThrows(com.aliyun.autowonder.common.error.BizException.class,
                ()->service.provision(1,9,8,"stable",request(),"synthetic-binding-secret",null,null,"env-selected"));
        assertEquals("runtime.qca.provision_failed",error.getMessageKey());assertNull(error.getCause());
        assertFalse(error.toString().contains("external-sensitive-response"));assertFalse(error.toString().contains("synthetic-binding-secret"));
        assertNoCloudResources();
        assertEquals("NEW",jdbc.queryForObject("SELECT stage FROM qca_binding_provision",String.class));
        invalidPat=false;assertNotNull(service.provision(1,9,8,"stable",request(),"synthetic-binding-secret",null,null,"env-selected"));
        assertEquals(1,legacyRetrieves.get());assertEquals(0,modelLists.get());assertNoCloudResources();
    }
    @Test void configuredModelRejectionIsDeferredUntilProviderSubmission() {
        var r=request();r.setModel("missing-model");var f=managed();
        var wire=new RuntimeManagementService.CreateBinding("stable",8,r,"synthetic-binding-secret",null,null,null);
        assertEquals(Map.of("executorId","20"),assertDoesNotThrow(() -> f.management.createRuntimeBinding(actor,9,3,wire)));
        var b=binding();var launch=ExecutorLaunchConfigService.parse(b.getLaunchConfig());
        assertEquals("missing-model",launch.model);assertEquals("missing-model",storedSecret().path("model").asText());
        assertEquals("COMPLETE",jdbc.queryForObject("SELECT stage FROM qca_binding_provision",String.class));
        assertEquals(0,modelLists.get());assertNoCloudResources();
        var credentials=service.credentialsForBinding(b,ProviderBindingPolicy.identity(b));cloudCreateStatus=422;
        try(var client=ManagedClient.builder().authMode(AuthMode.PAT).pat(credentials.pat())
                .baseUrl("http://127.0.0.1:"+server.getAddress().getPort()).build()) {
            var error=assertThrows(com.qoder.cloudagents.errors.ApiStatusException.class,
                    ()->client.agents().create(com.qoder.cloudagents.managed.AgentCreateParams.builder()
                            .name("dispatch-agent").model(launch.model).build(),QcaBindingService.options(null)));
            assertEquals(422,error.statusCode());
        }
        assertEquals(1,cloudCreates.get());assertEquals("missing-model",cloudCreateRequests.get(0).path("model").asText());
        assertEquals(0,modelLists.get());
        assertEquals("COMPLETE",jdbc.queryForObject("SELECT stage FROM qca_binding_provision",String.class));
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"AGENT_UNCERTAIN","AGENT_READY","ENV_UNCERTAIN"})
    void legacyEagerInFlightStagesFailClosedWithoutAnyCloudCall(String stage) throws Exception {
        provision(request(),"synthetic-binding-secret");
        jdbc.update("UPDATE qca_binding_provision SET stage=?",stage);int models=modelLists.get();clientBaseUrls.clear();
        assertEquals("runtime.qca.recovery_required",assertThrows(com.aliyun.autowonder.common.error.BizException.class,()->provision(request(),"synthetic-binding-secret")).getMessageKey());
        assertEquals(models,modelLists.get());assertTrue(clientBaseUrls.isEmpty());assertNoCloudResources();
    }
    record ManagedFixture(RuntimeManagementService management, RuntimeInstanceService control,
            RuntimeInstanceDO runtime, RuntimeInstanceDao instances, AgentDO agent, ExecutorDao dao, ExecutorService creator,
            ProviderBindingPolicy policy, TokenService tokens, AgentDao agents) {}
    ManagedFixture managed() {
        var instances=mock(RuntimeInstanceDao.class);var dao=mock(ExecutorDao.class);var tokens=mock(TokenService.class);var presence=mock(PresenceManager.class);
        when(presence.presenceState(20L)).thenReturn(PresenceManager.ExecutorPresence.ABSENT);
        var runtime=new RuntimeInstanceDO();runtime.setId(9L);runtime.setTenantId(1L);runtime.setWorkspaceAuthorization("1");runtime.setDesiredRevision(2L);runtime.setManagerEpoch(1L);runtime.setInstallationId("install");runtime.setAdmissionState("CLOSED");
        when(instances.findById(1L,9L)).thenReturn(runtime);when(instances.lockById(1L,9L)).thenReturn(runtime);when(instances.updateState(any(),anyLong(),anyLong())).thenReturn(1);
        var gate=new ManagedCompatibilityGate(true,()->true,Set.of("v1"));
        var policy=new ProviderBindingPolicy(dao,instances,gate,jdbc,tokens);policy.setDescriptorSources(List.of(new QcaProviderDescriptorSource()));
        var config=new ExecutorLaunchConfigService(dao,mock(ExecutorLaunchOptionsService.class));
        var creator=new ExecutorService(dao,tokens,mock(RedisManager.class),presence,mock(SessionRegistry.class),config);
        doAnswer(call -> {ExecutorDO e=call.getArgument(0);e.setId(20L);jdbc.update("INSERT INTO executor(id,tenant_id,agent_id,name,client_kind,launch_config) VALUES(20,?,?,?,?,?)",e.getTenantId(),e.getAgentId(),e.getName(),e.getClientKind(),e.getLaunchConfig());return null;}).when(dao).insert(any());
        when(tokens.issue(20L)).thenReturn(new TokenService.IssuedToken("synthetic-worker-token","worker-ref"));
        when(tokens.resolve("worker-ref")).thenReturn("synthetic-worker-token");
        when(dao.updateTokenRef(anyLong(),anyString())).thenAnswer(a -> jdbc.update("UPDATE executor SET token_ref=? WHERE id=?",new Object[]{a.getArgument(1),a.getArgument(0)}));
        when(dao.softDelete(anyLong(),anyLong(),anyLong())).thenAnswer(a -> jdbc.update("UPDATE executor SET is_deleted=1 WHERE id=? AND tenant_id=? AND is_deleted=0",new Object[]{a.getArgument(0),a.getArgument(1)}));
        when(dao.findManagedById(1L,20L)).thenAnswer(a -> binding());when(dao.findById(20L)).thenAnswer(a -> binding());
        when(dao.listManagedByInstance(1L,9L,0L,100)).thenAnswer(a -> List.of(binding()));
        when(dao.listManagedSnapshotByInstance(1L,9L,0L,101)).thenAnswer(a -> List.of(binding()));
        var control=new RuntimeInstanceService(instances,dao,new RuntimeCredentialService(),encryption,tokens,gate,presence,mock(RuntimeReleaseController.class));control.setNativeProviderBindings(policy);control.setQcaBindings(service);
        var agents=mock(AgentDao.class);var agent=new AgentDO();agent.setId(8L);agent.setTenantId(1L);when(agents.findById(8L)).thenReturn(agent);
        var management=new RuntimeManagementService(control,instances,mock(RuntimeInstanceOperationDao.class),dao,presence,agents,creator,policy,jdbc);
        management.configureQca(service,new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource()));
        return new ManagedFixture(management,control,runtime,instances,agent,dao,creator,policy,tokens,agents);
    }
    void prepareCopy(ManagedFixture f) {
        var target=new AgentDO();target.setId(10L);target.setTenantId(1L);when(f.agents.findById(10L)).thenReturn(target);
        when(f.dao.findById(20L)).thenAnswer(call->jdbc.queryForObject("SELECT * FROM executor WHERE id=20",
                new org.springframework.jdbc.core.BeanPropertyRowMapper<>(ExecutorDO.class)));
        doAnswer(call->{ExecutorDO e=call.getArgument(0);e.setId(21L);
            jdbc.update("INSERT INTO executor(id,tenant_id,agent_id,name,client_kind,launch_config) VALUES(21,?,?,?,?,?)",
                    e.getTenantId(),e.getAgentId(),e.getName(),e.getClientKind(),e.getLaunchConfig());return null;
        }).when(f.dao).insert(any());
        when(f.tokens.issue(21L)).thenReturn(new TokenService.IssuedToken("second-synthetic-worker-token","second-worker-ref"));
    }
    RuntimeManagementService.CreateBinding copyRequest() {
        var config=new CreateExecutorRequest();config.setName("independent-qa");config.setClientKind("QODER_CLOUD_AGENT");
        return new RuntimeManagementService.CreateBinding("qa-copy-1",10,config);
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"international","china","custom"})
    void copiesActiveQcaAuthorityIntoIndependentBindingWithEncryptedSecretsAndExactRetry(String region) throws Exception {
        var f=managed();var config=request();config.setModel("a-model");config.setMemoryMode("none");config.setMaxConcurrentDispatches(2);
        legacy.put("env-selected",json.createObjectNode().put("id","env-selected").putNull("archived_at"));
        legacy.put("vault-bootstrap",json.createObjectNode().put("id","vault-bootstrap"));
        f.management.createRuntimeBinding(actor,9,3,new RuntimeManagementService.CreateBinding("stable",8,config,
                "synthetic-binding-secret",region,"custom".equals(region)?"https://qca.example.com/gw":null,"env-selected","tnl-intranet",List.of("vault-bootstrap")));
        prepareCopy(f);
        var result=f.management.createQcaBindingFromExisting(actor,9,3,20,copyRequest());
        assertEquals(Map.of("executorId","21"),result);assertFalse(json.writeValueAsString(result).contains("secret"));
        assertEquals(result,f.management.createQcaBindingFromExisting(actor,9,3,20,copyRequest()));
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM executor",Integer.class));
        var copied=jdbc.queryForObject("SELECT * FROM executor WHERE id=21",new org.springframework.jdbc.core.BeanPropertyRowMapper<>(ExecutorDO.class));
        assertEquals(10L,copied.getAgentId());assertEquals(1L,copied.getWorkerGeneration());assertEquals("READY",copied.getDesiredState());
        var launch=ExecutorLaunchConfigService.parse(copied.getLaunchConfig());
        assertEquals("a-model",launch.model);assertEquals("none",launch.memoryMode);assertEquals(2,launch.maxConcurrentDispatches);
        assertEquals(region,launch.qcaRegion);
        var credentials=service.credentialsForBinding(copied,ProviderBindingPolicy.identity(copied));
        assertEquals("synthetic-binding-secret",credentials.pat());assertEquals("env-selected",credentials.selectedEnvironmentId());
        assertEquals("tnl-intranet",credentials.selectedTunnelId());assertEquals(List.of("vault-bootstrap"),credentials.selectedVaultIds());
        assertNotEquals(binding().getProviderIdentity(),copied.getProviderIdentity());
        String copiedCredential=jdbc.queryForObject("SELECT provider_credential_ref FROM executor WHERE id=21",String.class);
        assertNotEquals(jdbc.queryForObject("SELECT provider_credential_ref FROM executor WHERE id=20",String.class),copiedCredential);
        assertFalse(copiedCredential.contains(credentials.pat()));assertNoCloudResources();
    }
    @Test void qcaCopyRejectsRevokedSourceAtFinalCommitAfterProvisioning() {
        var f=managed();f.management.createRuntimeBinding(actor,9,3,wire("synthetic-binding-secret"));prepareCopy(f);
        var observed=spy(service);
        doAnswer(call->{var result=call.callRealMethod();jdbc.update("UPDATE executor SET desired_state='STOPPED' WHERE id=20");return result;})
                .when(observed).provision(anyLong(),anyLong(),anyLong(),anyString(),any(),anyString(),anyString(),nullable(String.class),nullable(String.class),nullable(String.class),nullable(List.class));
        f.management.configureQca(observed,new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource()));
        assertThrows(SecurityException.class,()->f.management.createQcaBindingFromExisting(actor,9,3,20,copyRequest()));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM executor",Integer.class));assertNoCloudResources();
    }
    @Test void qcaCopyRejectsForeignOrRetiredSourcesBeforeDecryptingCredentials() {
        var f=managed();f.management.createRuntimeBinding(actor,9,3,wire("synthetic-binding-secret"));prepareCopy(f);
        var observed=spy(service);f.management.configureQca(observed,new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource()));
        for(String update:List.of("tenant_id=2","runtime_instance_id=10","is_deleted=1","desired_state='STOPPED'","provider_id='qoder'","management_mode='legacy'")) {
            jdbc.update("UPDATE executor SET "+update+" WHERE id=20");
            assertThrows(SecurityException.class,()->f.management.createQcaBindingFromExisting(actor,9,3,20,copyRequest()));
            jdbc.update("UPDATE executor SET tenant_id=1,runtime_instance_id=9,is_deleted=0,desired_state='READY',provider_id='qca',management_mode='managed' WHERE id=20");
        }
        f.agent.setTenantId(2L);
        assertThrows(SecurityException.class,()->f.management.createQcaBindingFromExisting(actor,9,3,20,
                new RuntimeManagementService.CreateBinding("bad-target",8,copyRequest().executor())));
        verify(observed,never()).credentialsForBinding(any(),any());assertNoCloudResources();
    }
    ExecutorDO binding() {
        var values=jdbc.queryForMap("SELECT * FROM executor WHERE id=20");var e=new ExecutorDO();e.setId(20L);e.setTenantId(1L);e.setAgentId(8L);e.setName("cloud");e.setClientKind("QODER_CLOUD_AGENT");e.setConfigVersion(((Number)values.get("config_version")).intValue());
        e.setRuntimeInstanceId(((Number)values.get("runtime_instance_id")).longValue());e.setWorkerGeneration(((Number)values.get("worker_generation")).longValue());e.setManagementMode("managed");e.setIsDeleted(0);e.setDesiredState("READY");e.setProviderId("qca");e.setProviderIdentity(values.get("provider_identity").toString());e.setTokenRef(values.get("token_ref").toString());e.setLaunchConfig(values.get("launch_config").toString());return e;
    }
    RuntimeManagementService.CreateBinding wire(String pat) {return new RuntimeManagementService.CreateBinding("stable",8,request(),pat,null,null,null);}
    RuntimeManagementService.CreateBinding wire(String pat,String region,String endpoint) {return new RuntimeManagementService.CreateBinding("stable",8,request(),pat,region,endpoint,null);}
    final RuntimeInstanceService.AuthenticatedPrincipal actor=new RuntimeInstanceService.AuthenticatedPrincipal(1,1);
    @Test void managedCreationPersistsConfigOnlyIdentityAndPrivateCredentialsAreExactlyPatAndBaseUrl() throws Exception {
        var f=managed();var created=f.management.createRuntimeBinding(actor,9,3,wire("synthetic-binding-secret","custom","https://qca.example.com/gw"));assertEquals(Map.of("executorId","20"),created);
        assertEquals(created,f.management.createRuntimeBinding(actor,9,3,wire("synthetic-binding-secret","custom","https://qca.example.com/gw")));assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM executor",Integer.class));
        assertThrows(RuntimeException.class,()->f.management.createRuntimeBinding(actor,9,3,wire("changed-synthetic-secret","custom","https://qca.example.com/gw")));
        assertThrows(RuntimeException.class,()->f.management.createRuntimeBinding(actor,9,3,wire("synthetic-binding-secret")),"region is part of the request identity");
        var row=jdbc.queryForMap("SELECT * FROM executor");assertFalse(row.toString().contains("synthetic-binding-secret"));assertTrue(row.get("provider_credential_ref").toString().startsWith("enc:v1:"));assertEquals("READY",row.get("desired_state"));
        var b=binding();var launch=ExecutorLaunchConfigService.parse(b.getLaunchConfig());
        assertEquals("auto",launch.model);assertEquals("custom",launch.qcaRegion);assertEquals("qca.example.com",launch.qcaEndpointHost);
        assertFalse(b.getLaunchConfig().contains("/api/v1/cloud"),"the base URL lives only in the encrypted credential");
        var identity=ProviderBindingPolicy.identity(b);
        assertEquals(QcaBindingService.bindingRef(identity.accountScopeRef()),identity.environmentRef().opaqueId());
        assertFalse(ManagedBindingConfiguration.of(b).configJson().contains("qca"),"runtime config bytes are unchanged by display fields");
        var auth=new RuntimeCredentialService.InstanceAuth(1,9,1,RuntimeCredentialService.Scope.MANAGER);
        var privateWire=json.valueToTree(f.control.nativeBindingAuthorization(auth,20,"binding:20:1"));
        assertEquals(json.readTree("{\"pat\":\"synthetic-binding-secret\",\"apiBaseURL\":\"https://qca.example.com/gw/api/v1/cloud\"}"),privateWire.get("providerCredentials"));
        assertFalse(json.valueToTree(f.control.desiredSnapshot(auth,0,null)).toString().contains("synthetic"));assertFalse(json.valueToTree(f.control.deploymentInventory(auth)).toString().contains("synthetic"));assertFalse(json.valueToTree(f.management.summary(f.runtime)).toString().contains("synthetic"));
        var detail=json.valueToTree(f.creator.getDetail(20,1));assertFalse(detail.toString().contains("synthetic"));
        assertEquals("custom",detail.path("providerRegion").asText());assertEquals("qca.example.com",detail.path("providerEndpointHost").asText());
        var page=f.management.detail(actor,9,0,0);var shown=page.bindings().get(0);
        assertEquals("custom",shown.providerRegion());assertEquals("qca.example.com",shown.providerEndpointHost());
        assertFalse(json.valueToTree(page).toString().contains("synthetic"));
        assertFalse(f.control.nativeBindingAuthorization(auth,20).toString().contains("synthetic"));
        assertThrows(IllegalStateException.class,()->f.control.nativeBindingAuthorization(auth,20,"binding:20:2"));
        assertThrows(SecurityException.class,()->f.control.nativeBindingAuthorization(new RuntimeCredentialService.InstanceAuth(1,9,1,RuntimeCredentialService.Scope.BOOTSTRAP),20));
        assertThrows(SecurityException.class,()->f.control.nativeBindingAuthorization(new RuntimeCredentialService.InstanceAuth(2,9,2,RuntimeCredentialService.Scope.MANAGER),20));
        assertThrows(SecurityException.class,()->f.control.nativeBindingAuthorization(new RuntimeCredentialService.InstanceAuth(1,10,1,RuntimeCredentialService.Scope.MANAGER),20));
        var stale=binding();stale.setWorkerGeneration(2L);assertThrows(SecurityException.class,()->service.credentialsForBinding(stale,ProviderBindingPolicy.identity(stale)));
        var staleConfig=binding();staleConfig.setConfigVersion(2);assertThrows(SecurityException.class,()->service.credentialsForBinding(staleConfig,ProviderBindingPolicy.identity(staleConfig)));
        var other=new ProviderBindingPolicy.ProviderConfig("qca",identity.accountScopeRef(),new ManagedProtocol.EnvironmentRef("remote","qca-binding-"+"0".repeat(32),List.of("task")),"v1");
        assertThrows(SecurityException.class,()->service.credentialsForBinding(binding(),other),"the environment ref must be this binding's derived ref");
        assertEquals(0,modelLists.get());assertNoCloudResources();
    }
    @Test void defaultInternationalBindingShowsItsRegionWithoutAHost() throws Exception {
        var f=managed();f.management.createRuntimeBinding(actor,9,3,wire("synthetic-binding-secret"));
        var shown=f.management.detail(actor,9,0,0).bindings().get(0);
        assertEquals("international",shown.providerRegion());assertNull(shown.providerEndpointHost());
        var credentials=service.credentialsForBinding(binding(),ProviderBindingPolicy.identity(binding()));
        assertEquals(new QcaBindingService.ProviderCredentials("synthetic-binding-secret",QcaBindingService.INTERNATIONAL_API_BASE_URL),credentials);
        assertFalse(credentials.toString().contains("synthetic"));
    }
    /** Rewrites the binding as one created by the old eager flow: fixed agent/environment ids, no region/base URL. */
    String makeLegacy() throws Exception {
        var secret=(ObjectNode)json.readTree(encryption.decrypt(jdbc.queryForObject("SELECT provider_credential_ref FROM executor WHERE id=20",String.class)));
        secret.remove("apiBaseURL");secret.remove("region");secret.put("agentId","legacy-agent").put("environmentId","legacy-env");
        var identity=(ObjectNode)json.readTree(jdbc.queryForObject("SELECT provider_identity FROM executor WHERE id=20",String.class));
        ((ObjectNode)identity.get("environmentRef")).put("opaqueId","legacy-env");
        jdbc.update("UPDATE executor SET provider_credential_ref=?,provider_identity=? WHERE id=20",encryption.encrypt(secret.toString()),identity.toString());
        return secret.path("authorityRef").asText();
    }
    @Test void legacyEagerBindingsKeepWorkingAndAdditionallyCarryTheirFixedIds() throws Exception {
        var f=managed();f.management.createRuntimeBinding(actor,9,3,wire("synthetic-binding-secret"));makeLegacy();
        var credentials=service.credentialsForBinding(binding(),ProviderBindingPolicy.identity(binding()));
        assertEquals(new QcaBindingService.ProviderCredentials("synthetic-binding-secret",QcaBindingService.INTERNATIONAL_API_BASE_URL,"legacy-agent","legacy-env",null),credentials);
        assertEquals(json.readTree("{\"pat\":\"synthetic-binding-secret\",\"apiBaseURL\":\""+QcaBindingService.INTERNATIONAL_API_BASE_URL+"\",\"agentId\":\"legacy-agent\",\"environmentId\":\"legacy-env\"}"),json.valueToTree(credentials));
        var auth=new RuntimeCredentialService.InstanceAuth(1,9,1,RuntimeCredentialService.Scope.MANAGER);
        assertEquals("legacy-agent",json.valueToTree(f.control.nativeBindingAuthorization(auth,20,"binding:20:1")).at("/providerCredentials/agentId").asText());
        var wrong=ProviderBindingPolicy.identity(binding());
        var mismatched=new ProviderBindingPolicy.ProviderConfig("qca",wrong.accountScopeRef(),new ManagedProtocol.EnvironmentRef("remote","another-env",List.of("task")),"v1");
        assertThrows(SecurityException.class,()->service.credentialsForBinding(binding(),mismatched));
        var foreign=new ProviderBindingPolicy.ProviderConfig("qca","aw-qca:"+UUID.randomUUID(),wrong.environmentRef(),"v1");
        assertThrows(SecurityException.class,()->service.credentialsForBinding(binding(),foreign));
    }
    @Test void unauthorizedActorFailsBeforeAnyExternalCallAndInvalidSelectedEnvironmentAuthLeavesNoBinding() {
        var f=managed();f.agent.setTenantId(2L);assertThrows(SecurityException.class,()->f.management.createRuntimeBinding(actor,9,3,wire("synthetic-binding-secret")));f.agent.setTenantId(1L);
        f.runtime.setWorkspaceAuthorization("2");assertThrows(SecurityException.class,()->f.management.createRuntimeBinding(actor,9,3,wire("synthetic-binding-secret")));f.runtime.setWorkspaceAuthorization("1");
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM qca_binding_provision",Integer.class));assertTrue(clientBaseUrls.isEmpty());
        var selected=new RuntimeManagementService.CreateBinding("stable",8,request(),"synthetic-binding-secret",null,null,"env-selected");
        invalidPat=true;var exception=assertThrows(com.aliyun.autowonder.common.error.BizException.class,()->f.management.createRuntimeBinding(actor,9,3,selected));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM executor",Integer.class));assertEquals(2L,f.runtime.getDesiredRevision());assertNoCloudResources();
        for(var locale:List.of(Locale.US,Locale.SIMPLIFIED_CHINESE)) {var rendered=com.aliyun.autowonder.common.i18n.SystemMessages.render(exception.getMessageKey(),exception.getMessageArgs(),exception.getMessage(),locale);assertNotEquals(exception.getMessage(),rendered);assertFalse(rendered.contains("synthetic"));assertFalse(rendered.contains("external-sensitive-response"));}
        var endpoint=assertThrows(com.aliyun.autowonder.common.error.BizException.class,()->f.management.createRuntimeBinding(actor,9,3,
                new RuntimeManagementService.CreateBinding("other-request",8,request(),"synthetic-binding-secret","custom","http://qca.example.com",null)));
        for(var locale:List.of(Locale.US,Locale.SIMPLIFIED_CHINESE)) assertNotEquals(endpoint.getMessage(),com.aliyun.autowonder.common.i18n.SystemMessages.render(endpoint.getMessageKey(),endpoint.getMessageArgs(),endpoint.getMessage(),locale));
    }
    @Test void finalizeRollbackRetainsConfigurationForSameRequestRecovery() {
        var f=managed();when(f.instances.updateState(any(),anyLong(),anyLong())).thenReturn(0);
        assertThrows(RuntimeException.class,()->f.management.createRuntimeBinding(actor,9,3,wire("synthetic-binding-secret")));assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM executor",Integer.class));
        when(f.instances.updateState(any(),anyLong(),anyLong())).thenReturn(1);assertEquals(Map.of("executorId","20"),f.management.createRuntimeBinding(actor,9,3,wire("synthetic-binding-secret")));
        assertEquals(0,modelLists.get());assertNoCloudResources();
    }
    @Test void localCreationRejectsCloudBeforeInsertAndManagedValidatorRejectsUnknownNativeFields() throws Exception {
        var f=managed();assertThrows(RuntimeException.class,()->f.creator.create(8,request(),1,3));assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM executor",Integer.class));
        assertThrows(com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException.class,
                () -> json.readValue("{\"name\":\"cloud\",\"clientKind\":\"QODER_CLOUD_AGENT\",\"workspaceRoot\":\"/native\"}",CreateExecutorRequest.class));
        var concurrency=request();concurrency.setMaxConcurrentDispatches(10000);assertThrows(RuntimeException.class,()->provision(concurrency,"synthetic-binding-secret"));
    }
    @Test void concurrentSameRequestIsSerializedDurablyAndValidatesOnce() throws Exception {
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var tasks=List.<java.util.concurrent.Callable<Object>>of(()->{try{return provision(request(),"synthetic-binding-secret");}catch(RuntimeException pending){return pending.getClass();}},()->{try{return provision(request(),"synthetic-binding-secret");}catch(RuntimeException pending){return pending.getClass();}});
            for(var future:pool.invokeAll(tasks)) future.get();
        }
        assertNotNull(provision(request(),"synthetic-binding-secret"));assertEquals(0,modelLists.get());assertNoCloudResources();
    }
    @Test void credentialEncryptionFailureCannotExposeSourcePatOrCause() {
        var failingEncryption = mock(SecretCrypto.class);
        when(failingEncryption.encrypt(anyString())).thenThrow(new com.aliyun.autowonder.common.error.BizException(
                com.aliyun.autowonder.common.error.ErrorCode.PARAM_INVALID,"synthetic-binding-secret"));
        service = new QcaBindingService(jdbc,failingEncryption,(pat,url) -> { throw new AssertionError("Encryption must precede SDK construction"); });
        var error = assertThrows(com.aliyun.autowonder.common.error.BizException.class,
                () -> provision(request(),"synthetic-binding-secret"));
        assertFalse(error.toString().contains("synthetic-binding-secret")); assertNull(error.getCause());
        assertEquals("runtime.qca.provision_failed",error.getMessageKey());
    }
    @Test void sdkConstructionFailureCannotExposeSourcePatOrCause() {
        service = new QcaBindingService(jdbc,encryption,(pat,url) -> { throw new com.aliyun.autowonder.common.error.BizException(
                com.aliyun.autowonder.common.error.ErrorCode.PARAM_INVALID,pat); });
        var error = assertThrows(com.aliyun.autowonder.common.error.BizException.class,
                () -> provision(request(),"synthetic-binding-secret"));
        assertFalse(error.toString().contains("synthetic-binding-secret")); assertNull(error.getCause());
        assertEquals("runtime.qca.provision_failed",error.getMessageKey());
    }
    @Test void paddedPatIsRejectedWithoutPersistenceOrSdkCalls() {
        for (String pat : List.of(" synthetic-binding-secret", "synthetic-binding-secret ",
                "synthetic-binding-secret\t", "synthetic\u0085secret")) {
            var error = assertThrows(com.aliyun.autowonder.common.error.BizException.class, () -> provision(request(), pat));
            assertEquals("runtime.qca.pat_required", error.getMessageKey());
            assertNull(error.getCause());
            assertFalse(error.toString().contains(pat));
        }
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM qca_binding_provision", Integer.class));
        assertTrue(clientBaseUrls.isEmpty()); assertNoCloudResources();
    }
    void assertSchemaRefusedBeforeWrites() {
        var error = assertThrows(com.aliyun.autowonder.common.error.BizException.class,
                () -> provision(request(), "synthetic-binding-secret"));
        assertEquals("runtime.qca.provision_failed", error.getMessageKey());
        assertTrue(error.getMessage().contains("V134__qca_binding_credentials.sql"));
        assertNull(error.getCause());
        assertEquals(0, modelLists.get()); assertNoCloudResources();
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM qca_binding_provision", Integer.class));
    }
    @Test void preV094ExecutorSchemaRefusesQcaBeforeSdkCalls() {
        jdbc.execute("ALTER TABLE executor DROP COLUMN provider_credential_ref");
        assertSchemaRefusedBeforeWrites();
    }
    @Test void wrongCredentialColumnTypeRefusesQcaBeforeSdkCalls() {
        jdbc.execute("ALTER TABLE executor ALTER COLUMN provider_credential_ref VARCHAR(128)");
        assertSchemaRefusedBeforeWrites();
    }
    @Test void nonNullableCredentialColumnRefusesQcaBeforeSdkCalls() {
        jdbc.execute("ALTER TABLE executor ALTER COLUMN provider_credential_ref SET NOT NULL");
        assertSchemaRefusedBeforeWrites();
    }
    @Test void incompleteProvisionTableRefusesQcaBeforeSdkCalls() {
        jdbc.execute("ALTER TABLE qca_binding_provision DROP COLUMN claim_owner");
        assertSchemaRefusedBeforeWrites();
    }
    @Test void missingUniqueRetryKeyRefusesQcaBeforeSdkCalls() {
        jdbc.execute("ALTER TABLE qca_binding_provision DROP PRIMARY KEY");
        assertSchemaRefusedBeforeWrites();
    }
    @Test void completedRetryNeedsNoSdkClient() {
        var first = provision(request(), "synthetic-binding-secret");
        service = new QcaBindingService(jdbc, encryption, (pat,url) -> { throw new AssertionError("COMPLETE must not open an SDK client"); });
        assertEquals(first, provision(request(), "synthetic-binding-secret"));
    }
    @Test void completeWithoutPersistedModelOrAuthorityCannotBecomeReady() throws Exception {
        provision(request(), "synthetic-binding-secret");
        String ref = jdbc.queryForObject("SELECT credential_ref FROM qca_binding_provision", String.class);
        for (String field : List.of("model", "authorityRef")) {
            var secret = (ObjectNode) json.readTree(encryption.decrypt(ref));
            secret.remove(field);
            jdbc.update("UPDATE qca_binding_provision SET credential_ref=?", encryption.encrypt(secret.toString()));
            var f = managed();
            assertThrows(com.aliyun.autowonder.common.error.BizException.class,
                    () -> f.management.createRuntimeBinding(actor, 9, 3, wire("synthetic-binding-secret")));
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM executor", Integer.class));
        }
        assertNoCloudResources();
    }
    @Test void missingPatAndNativeFieldsRejectedBeforeSdkCalls() {
        assertThrows(RuntimeException.class,()->provision(request(),null));
        for(String memory:List.of("provider-local","invalid")) {var r=request();r.setMemoryMode(memory);assertThrows(RuntimeException.class,()->provision(r,"synthetic-binding-secret"));}
        var thinking=request();thinking.setReasoningEffort("high");assertThrows(RuntimeException.class,()->provision(thinking,"synthetic-binding-secret"));
        var context=request();context.setContextWindow("260000");assertThrows(RuntimeException.class,()->provision(context,"synthetic-binding-secret"));
        assertTrue(clientBaseUrls.isEmpty());assertNoCloudResources();
    }

    // ---- Retirement: per-dispatch leftovers (binding_key search) and legacy fixed pairs ----
    ManagedFixture created() { return created("custom","https://qca.example.com"); }
    ManagedFixture cleanupFixture;
    ProviderBindingPolicy.QcaRetirement cleanupToken;
    ManagedFixture created(String region,String endpoint) {
        var f=managed();assertEquals(Map.of("executorId","20"),f.management.createRuntimeBinding(actor,9,3,wire("synthetic-binding-secret",region,endpoint)));
        clientBaseUrls.clear(); cleanupFixture=f;
        return f;
    }
    @SuppressWarnings("unchecked") <T> T transactional(T target) {
        var proxy=new org.springframework.aop.framework.ProxyFactory(target);proxy.setProxyTargetClass(true);
        proxy.addAdvice(new org.springframework.transaction.interceptor.TransactionInterceptor(
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource()),
                new org.springframework.transaction.annotation.AnnotationTransactionAttributeSource()));
        return (T)proxy.getProxy();
    }
    void retire() {
        if(cleanupToken==null) {
            var policy=spy(cleanupFixture.policy());doNothing().when(policy).requireRetired(any());
            cleanupToken=transactional(policy).beginQcaRetirement(new ProviderBindingPolicy.BindingId(1,20));
        }
        service.retire(cleanupToken);
    }
    String bindingKey() {
        var secret=assertDoesNotThrow(() -> json.readTree(encryption.decrypt(jdbc.queryForObject("SELECT provider_credential_ref FROM executor WHERE id=20",String.class))));
        return ManagedBindingConfiguration.sha256(secret.path("authorityRef").asText());
    }
    ObjectNode resource(String id,String key,boolean archived) {
        var value=json.createObjectNode().put("id",id);
        value.set("metadata",json.createObjectNode().put("source","autowonder").put("binding_key",key).put("dispatch_id","d-"+id));
        if(archived) value.put("archived_at","2026-11-16T00:00:00Z");
        return value;
    }
    void leftovers() {
        String key=bindingKey();
        found.put("sessions",List.of(resource("s1",key,false),resource("s2",key,true)));
        found.put("environments",List.of(resource("e1",key,false),resource("e2",key,true)));
        found.put("agents",List.of(resource("a1",key,false),resource("a2",key,true)));
        found.put("files",List.of(resource("f1",key,false)));
        found.put("skills",List.of(resource("skill1",key,false)));
        found.put("vaults",List.of(resource("vault1",key,false)));
    }
    record Deletion(ManagedExecutorDeletion deletion, ProviderBindingPolicy policy) {}
    Deletion deletion(ManagedFixture f) {
        var policy=spy(f.policy());doNothing().when(policy).requireRetired(any());
        var proxiedPolicy=transactional(policy);
        f.creator().setProviderBindings(proxiedPolicy);
        var deletion=new ManagedExecutorDeletion(f.dao(),proxiedPolicy,transactional(f.creator()));deletion.setQcaBindings(service);
        return new Deletion(deletion,policy);
    }
    void assertSafeRetireFailure(Runnable operation) {
        var error=assertThrows(com.aliyun.autowonder.common.error.BizException.class,operation::run);
        assertEquals("runtime.qca.retire_failed",error.getMessageKey());assertNull(error.getCause());
        assertFalse(error.toString().contains("synthetic-binding-secret"));assertFalse(error.toString().contains("external-sensitive-response"));
        for(var locale:List.of(Locale.US,Locale.SIMPLIFIED_CHINESE)) {
            var rendered=com.aliyun.autowonder.common.i18n.SystemMessages.render(error.getMessageKey(),error.getMessageArgs(),error.getMessage(),locale);
            assertNotEquals(error.getMessage(),rendered);assertFalse(rendered.contains("external-sensitive-response"));
        }
    }
    @Test void retireCleansEveryRuntimeCreatedResourceFoundByBindingKey() {
        created();leftovers();retire();
        assertEquals(List.of("https://qca.example.com/api/v1/cloud"),clientBaseUrls,"cleanup uses the binding's own endpoint");
        assertEquals(6,searchRequests.size());
        for(var search:searchRequests) {
            assertEquals("autowonder",search.at("/metadata/source").asText(),search.toString());
            assertEquals(bindingKey(),search.at("/metadata/binding_key").asText());
        }
        assertEquals(List.of("delete:sessions:s1","delete:sessions:s2","delete:files:f1","delete:vaults:vault1","delete:environments:e1","archive:agents:a1","delete:skills:skill1"),writes,
                "sessions first, then their input files, then environments, then only unarchived agents");
        assertEquals(0,cloudCreates.get());
        // Each finished dispatch leaves an archived environment: it needs no action and must not count toward paging.
        assertEquals(1,searchRequests.stream().filter(search->search.at("/include_archived").asBoolean(false)).count(),
                "only the session search includes archived results");
    }
    @Test void retireToleratesAlreadyDeletedResourcesAndArchivesReferencedEnvironments() {
        created();leftovers();deleteStatus.put("s1",404);deleteStatus.put("f1",404);deleteStatus.put("e1",409);
        retire();
        assertEquals(1,fileDeletes.get());assertEquals(2,sessionDeletes.get());assertEquals(1,envDeletes.get());assertEquals(1,envArchives.get());assertEquals(1,agentArchives.get());
    }
    @Test void retireToleratesAlreadyDeletedEnvironmentWithoutArchiving() {
        created();leftovers();deleteStatus.put("e1",404);retire();
        assertFalse(writes.contains("archive:environments:e1"),"a missing environment needs no archive");
    }
    @Test void retireFollowsBoundedPagination() {
        created();leftovers();String key=bindingKey();secondPage.put("sessions",List.of(resource("s3",key,false)));
        retire();
        assertTrue(writes.contains("delete:sessions:s3"));assertEquals(3,sessionDeletes.get());
    }
    @Test void unboundedListingFailsClosedBeforeAnyWrite() {
        created();leftovers();endlessSearch=true;
        assertSafeRetireFailure(()->retire());
        assertEquals(QcaBindingService.MAX_SEARCH_PAGES,searches.get());assertTrue(writes.isEmpty());
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"sessions","files","environments","agents","skills","vaults"})
    void foreignSearchResultFailsSafelyBeforeAnyCloudWrite(String type) {
        created();leftovers();
        var list=new ArrayList<>(found.get(type));var foreign=resource("foreign",bindingKey(),false);
        ((ObjectNode)foreign.get("metadata")).put("binding_key","another-binding");list.add(foreign);found.put(type,list);
        assertSafeRetireFailure(()->retire());
        assertTrue(writes.isEmpty());
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints={401,500})
    void unexpectedCleanupErrorIsSafeAndNeverLeaksSdkBody(int status) {
        created();leftovers();deleteStatus.put("e1",status);
        assertSafeRetireFailure(()->retire());
        assertEquals(1,envDeletes.get());assertEquals(0,envArchives.get());assertEquals(0,agentArchives.get());
    }
    @Test void legacyBindingRetiresItsFixedPairAndPerDispatchLeftovers() throws Exception {
        created("international",null);makeLegacy();leftovers();
        var metadata=json.createObjectNode().put("source","autowonder").put("request_key",ManagedBindingConfiguration.sha256("1:9:stable"))
                .put("payload_key",jdbc.queryForObject("SELECT runtime_binding_request_sha256 FROM executor WHERE id=20",String.class));
        var agent=json.createObjectNode().put("id","legacy-agent");agent.set("metadata",metadata.deepCopy());legacy.put("legacy-agent",agent);
        var environment=json.createObjectNode().put("id","legacy-env");environment.set("metadata",metadata.deepCopy());legacy.put("legacy-env",environment);
        retire();
        assertEquals(List.of(QcaBindingService.INTERNATIONAL_API_BASE_URL),clientBaseUrls,"legacy secrets default to the international endpoint");
        assertEquals(2,legacyRetrieves.get());
        assertTrue(writes.containsAll(List.of("archive:agents:legacy-agent","delete:environments:legacy-env","delete:sessions:s1","archive:agents:a1")),writes.toString());
    }
    @Test void legacyOwnershipMismatchFailsBeforeAnyWrite() throws Exception {
        created("international",null);makeLegacy();leftovers();
        var agent=json.createObjectNode().put("id","legacy-agent");agent.set("metadata",json.createObjectNode().put("source","autowonder").put("request_key","another-request"));
        legacy.put("legacy-agent",agent);
        assertSafeRetireFailure(()->retire());
        assertTrue(writes.isEmpty());
    }
    @Test void legacyPairAlreadyGoneIsRetired() throws Exception {
        created("international",null);makeLegacy();
        retire();
        assertTrue(writes.isEmpty());
    }
    @Test void retireRejectsCredentialAuthorityFromAnotherBindingBeforeSearch() throws Exception {
        created();
        var secret=(ObjectNode)json.readTree(encryption.decrypt(jdbc.queryForObject("SELECT provider_credential_ref FROM executor WHERE id=20",String.class)));
        secret.put("authorityRef","aw-qca:"+UUID.randomUUID());
        jdbc.update("UPDATE executor SET provider_credential_ref=? WHERE id=20",encryption.encrypt(secret.toString()));
        assertSafeRetireFailure(()->retire());
        assertEquals(0,searches.get());assertTrue(writes.isEmpty());
    }
    @Test void retireRefusesToRunInsideATransaction() {
        created();leftovers();
        var tx=new org.springframework.transaction.support.TransactionTemplate(new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource()));
        assertSafeRetireFailure(()->tx.executeWithoutResult(status->retire()));
        assertTrue(writes.isEmpty());assertEquals(0,searches.get());
    }
    @Test void logicalDeleteDoesNotWaitForOrTouchCloudLeftovers() {
        var f=created();leftovers();var d=deletion(f);
        d.deletion().delete(20,1,3);
        assertEquals(1,((Number)jdbc.queryForMap("SELECT * FROM executor WHERE id=20").get("is_deleted")).intValue());
        assertEquals(0,searches.get());assertTrue(writes.isEmpty());assertEquals(0,cloudCreates.get());
    }
    @Test void retirementPreconditionIsNotALogicalDeletePrerequisite() {
        var f=created();leftovers();var d=deletion(f);
        doThrow(new com.aliyun.autowonder.common.error.BizException(com.aliyun.autowonder.common.error.ErrorCode.EXECUTOR_BINDING_PINNED)).when(d.policy()).requireRetired(any());
        assertDoesNotThrow(()->d.deletion().delete(20,1,3));
        assertEquals(0,searches.get());assertTrue(writes.isEmpty());
        verify(f.dao()).softDelete(20L,1L,3L);
    }
    @Test void cloudInventoryCannotBlockLogicalDeletion() {
        var f=created();leftovers();var d=deletion(f);
        var foreign=resource("foreign","another-binding",false);found.put("agents",List.of(foreign));
        assertDoesNotThrow(()->d.deletion().delete(20,1,3));
        assertEquals(1,((Number)jdbc.queryForMap("SELECT is_deleted FROM executor WHERE id=20").get("is_deleted")).intValue());
        assertEquals(0,searches.get());assertTrue(writes.isEmpty());
    }
    @Test void nonQcaDeletesNeverRetireCloudResources() {
        var executors=mock(ExecutorDao.class);var policy=mock(ProviderBindingPolicy.class);var executorService=mock(ExecutorService.class);var cloud=mock(QcaBindingService.class);
        var legacyExecutor=new ExecutorDO();legacyExecutor.setId(30L);legacyExecutor.setTenantId(1L);legacyExecutor.setClientKind("QODER_CLI");
        var local=new ExecutorDO();local.setId(31L);local.setTenantId(1L);local.setManagementMode("managed");local.setProviderId("qoder");
        var foreign=new ExecutorDO();foreign.setId(32L);foreign.setTenantId(2L);foreign.setManagementMode("managed");foreign.setProviderId("qca");
        when(executors.findById(30L)).thenReturn(legacyExecutor);when(executors.findById(31L)).thenReturn(local);when(executors.findById(32L)).thenReturn(foreign);
        var deletion=new ManagedExecutorDeletion(executors,policy,executorService);deletion.setQcaBindings(cloud);
        for(long id:List.of(30L,31L,32L,33L)) deletion.delete(id,1,3);
        verifyNoInteractions(cloud,policy);
        for(long id:List.of(30L,31L,32L,33L)) verify(executorService).delete(id,1,3);
    }
}
