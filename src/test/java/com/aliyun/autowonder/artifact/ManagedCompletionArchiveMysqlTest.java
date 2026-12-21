package com.aliyun.autowonder.artifact;

import com.aliyun.autowonder.aiusage.DispatchAiUsageDao;
import com.aliyun.autowonder.aiusage.DispatchAiUsageService;
import com.aliyun.autowonder.artifact.dto.ReportArtifactRequest;
import com.aliyun.autowonder.audit.AuditLogService;
import com.aliyun.autowonder.dispatch.*;
import com.aliyun.autowonder.evolution.*;
import com.aliyun.autowonder.executor.ExecutorDao;
import com.aliyun.autowonder.executor.TokenService;
import com.aliyun.autowonder.memory.MemorySedimentationService;
import com.aliyun.autowonder.runtimeinstance.*;
import com.aliyun.autowonder.runtimeinstance.ManagedProtocol.*;
import com.aliyun.autowonder.storage.InMemoryObjectStorage;
import com.aliyun.autowonder.storage.OssProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.multipart.MultipartFile;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Small real-DB receipt regressions: no substitute/mocked publication permit. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ManagedCompletionArchiveMysqlTest {
    private static final long TENANT = 7, DISPATCH = 30;
    private static final String RESULT = "55ef3e35-27aa-4b7e-86a8-947315f0603b";
    private static final String KEY = "completion-wire-batch";
    private static final String REFERENCE = "worker:archive-restart";
    private static final String BUCKET = "artifacts";
    private final ObjectMapper json = new ObjectMapper().setSerializationInclusion(
            com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL);
    private MySQLContainer<?> mysql;
    private JdbcTemplate jdbc;
    private SqlSessionTemplate sql;
    private DataSourceTransactionManager transactions;
    private ExecutionFenceVerifier fences;
    private ManagedExecutionGrant signer;
    private ManagedResultOrigin origin;
    private String capsule;
    private InMemoryObjectStorage storage;
    private ArtifactService artifacts;
    private DaemonArtifactController controller;
    private DaemonUploadAuthenticator authenticator;
    private final ExecutionWorkerAuthFilter.WorkerPrincipal worker =
            new ExecutionWorkerAuthFilter.WorkerPrincipal(TENANT, 20, 10, 4, "encrypted-worker");

    @BeforeAll void database(@org.junit.jupiter.api.io.TempDir java.nio.file.Path privateFiles) throws Exception {
        Assumptions.assumeTrue(org.testcontainers.DockerClientFactory.instance().isDockerAvailable(),
                "Docker is required for real MySQL receipt/fence semantics");
        mysql = new MySQLContainer<>(DockerImageName.parse(System.getProperty("managed.mysql.image", "mysql:8.4.4"))
                .asCompatibleSubstituteFor("mysql")).withDatabaseName("completion_archive").withUsername("test").withPassword("test");
        mysql.start();
        var db = new DriverManagerDataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
        try (var connection = db.getConnection()) {
            ScriptUtils.executeSqlScript(connection, new FileSystemResource("docs/autowonder-schema.sql"));
        }
        jdbc = new JdbcTemplate(db);
        transactions = new DataSourceTransactionManager(db);
        var factory = new SqlSessionFactoryBean();
        factory.setDataSource(db);
        var configuration = new org.apache.ibatis.session.Configuration();
        configuration.setDatabaseId("autowonder-source-aware");
        configuration.setMapUnderscoreToCamelCase(true);
        factory.setConfiguration(configuration);
        factory.setMapperLocations(Arrays.stream(new String[]{"ArtifactDao", "DispatchDao", "ExecutorDao",
                "DispatchRuntimeEventDao", "RuntimeInstanceOperationDao", "DispatchAiUsageDao"})
                .map(name -> new ClassPathResource("mapping/" + name + ".xml")).toArray(Resource[]::new));
        sql = new SqlSessionTemplate(factory.getObject());
        jdbc.update("INSERT INTO runtime_instance(id,workspace_id,installation_id,manager_epoch,workspace_authorization) VALUES(10,7,'installation-A',1,'[7]')");
        jdbc.update("INSERT INTO executor(id,tenant_id,agent_id,name,token_ref,management_mode,runtime_instance_id,worker_generation) VALUES(20,7,9,'worker','encrypted-worker','managed',10,4)");
        jdbc.update("INSERT INTO agent(id,tenant_id,name,status) VALUES(9,7,'agent','OFFLINE')");
        jdbc.update("INSERT INTO workitem(id,tenant_id,work_type,title) VALUES(11,7,'TASK','source')");
        jdbc.update("INSERT INTO dispatch(id,tenant_id,source_type,workitem_id,agent_id,executor_id,status,attempt,idempotency_key,execution_epoch,owner_worker_generation,lease_expires_at) VALUES(30,7,'WORKITEM',11,9,20,'RUNNING',1,'completion-archive',5,3,?)",
                java.sql.Timestamp.from(Instant.now().plusSeconds(3600)));
        byte[] key = new byte[32];
        Arrays.fill(key, (byte) 19);
        var keyFile = privateFiles.resolve("execution-signing.key");
        java.nio.file.Files.write(keyFile, key);
        signer = new ManagedExecutionGrant(keyFile.toString(), "");
        origin = new ManagedResultOrigin(new InstanceRef("installation-A", Decimal.of(10), Decimal.of(7), Decimal.of(7)),
                new ExecutionFence(Decimal.of(20), Decimal.of(3), Decimal.of(5), Decimal.of(30), null, Decimal.of(1)),
                new ExecutionOwnershipService.ExecutionScope("reservation", "/owned/task30", "op30"), null, null, "b".repeat(64));
        capsule = signer.issueResultOrigin(origin);
        fences = new ExecutionFenceVerifier(jdbc, signer, new ManagedCompatibilityGate(true, () -> true, Set.of("v1")));
        fences.configureTransactions(transactions);
        fences.setGenerationReceipts(new ManagedGenerationReceiptVerifier(sql.getMapper(RuntimeInstanceOperationDao.class)));
    }

    @AfterAll void closeDatabase() { if (mysql != null) mysql.close(); }

    @BeforeEach void services() {
        jdbc.update("DELETE FROM artifact");
        jdbc.update("DELETE FROM dispatch_ai_usage");
        jdbc.update("DELETE FROM runtime_instance_operation");
        jdbc.update("UPDATE dispatch SET execution_epoch=5,status='RUNNING' WHERE id=30");
        storage = spy(new InMemoryObjectStorage());
        artifacts = new ArtifactService(sql.getMapper(ArtifactDao.class), storage);
        var guard = new ManagedWriteGuard(fences);
        guard.configureTransactions(transactions);
        ReflectionTestUtils.setField(artifacts, "managedWrites", guard);
        var tokens = mock(TokenService.class);
        when(tokens.validate("encrypted-worker", "current-token")).thenReturn(true);
        var dispatches = sql.getMapper(DispatchDao.class);
        authenticator = new DaemonUploadAuthenticator(dispatches, sql.getMapper(ExecutorDao.class), tokens,
                sql.getMapper(DispatchRuntimeEventDao.class));
        ReflectionTestUtils.setField(authenticator, "managedWrites", guard);
        var usage = new DispatchAiUsageService(sql.getMapper(DispatchAiUsageDao.class), dispatches,
                sql.getMapper(ArtifactDao.class), storage);
        ReflectionTestUtils.setField(usage, "executionFences", fences);
        ReflectionTestUtils.setField(usage, "managedWrites", guard);
        var modes = mock(EvolutionModeResolverLiteService.class);
        when(modes.resolve(7, 9)).thenReturn(EvolutionMode.MANUAL);
        var properties = new OssProperties();
        properties.setArtifactBucket(BUCKET);
        controller = new DaemonArtifactController(authenticator, storage, artifacts, mock(MemorySedimentationService.class),
                mock(EvolutionDeltaIngestionLiteService.class), modes, mock(AuditLogService.class), usage, properties,
                mock(com.aliyun.autowonder.scheduledtask.compat.ScheduledTaskCapabilityGuard.class));
        ReflectionTestUtils.setField(controller, "executionFences", fences);
        ReflectionTestUtils.setField(controller, "resultStore", new DispatchResultStore(jdbc, transactions));
        var request = new MockHttpServletRequest();
        request.setParameter("purpose", "COMPLETION");
        request.setParameter("resultId", RESULT);
        request.setParameter("resultOriginCapsule", capsule);
        request.addHeader(ManagedGenerationReceiptVerifier.HEADER, REFERENCE);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    @AfterEach void clearRequest() { RequestContextHolder.resetRequestAttributes(); }

    @Test void currentWorkerUpdatesOrdinaryOutputsOfItsEarlierSuccessfulGeneration() throws Exception {
        jdbc.update("UPDATE dispatch SET status='SUCCEEDED' WHERE id=30");
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller).build();
        String report = "deliverables/report.md";
        ordinaryUpload(mvc, report, "first", 200);
        var before = jdbc.queryForMap("SELECT id,oss_ref FROM artifact WHERE dispatch_id=30 AND name=?", report);
        ordinaryUpload(mvc, report, "second", 200);
        var after = jdbc.queryForMap("SELECT id,oss_ref FROM artifact WHERE dispatch_id=30 AND name=?", report);
        assertEquals(before.get("id"), after.get("id"));
        assertNotEquals(before.get("oss_ref"), after.get("oss_ref"));
        assertArrayEquals("first".getBytes(StandardCharsets.UTF_8), storage.get((String) before.get("oss_ref")));
        assertArrayEquals("second".getBytes(StandardCharsets.UTF_8), storage.get((String) after.get("oss_ref")));
        ordinaryUpload(mvc, "retry.txt", "added", 200);
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM artifact WHERE dispatch_id=30", Integer.class));
        assertOriginalFence();
    }

    @Test void completedOutputRechecksBindingAndDispatchOwnerAtCommit() throws Exception {
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller).build();
        jdbc.update("UPDATE dispatch SET status='SUCCEEDED' WHERE id=30");
        List<String> changes = List.of(
                "UPDATE executor SET is_deleted=1 WHERE id=20",
                "UPDATE executor SET token_ref='rotated' WHERE id=20",
                "UPDATE dispatch SET executor_id=21 WHERE id=30",
                "UPDATE dispatch SET status='CANCELED' WHERE id=30",
                "UPDATE workitem_execution_control SET closed=1 WHERE tenant_id=7 AND workitem_id=11");
        for (String update : changes) {
            doAnswer(invocation -> {
                Object stored = invocation.callRealMethod();
                assertEquals(1, jdbc.update(update));
                return stored;
            }).when(storage).put(eq(BUCKET), anyString(), any(byte[].class));
            try {
                ordinaryUpload(mvc, "evidence/check.txt", "blocked", 403);
                assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM artifact", Integer.class), update);
            } finally {
                jdbc.update("UPDATE executor SET is_deleted=0,token_ref='encrypted-worker' WHERE id=20");
                jdbc.update("UPDATE dispatch SET executor_id=20,status='SUCCEEDED' WHERE id=30");
                jdbc.update("UPDATE workitem_execution_control SET closed=0 WHERE tenant_id=7 AND workitem_id=11");
            }
        }
    }

    @Test void completedOwnerPublishesOrdinaryArchiveAndUsageWithOriginalReceipts() throws Exception {
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller).build();
        // No active action rights are introduced on the dispatch.
        ordinaryUpload(mvc, "deliverables/report.md", "live without grant", 403);
        jdbc.update("UPDATE dispatch SET status='SUCCEEDED',owner_worker_generation=NULL,execution_epoch=NULL WHERE id=30");
        try {
            String usage = "{\"usage\":[{\"provider\":\"qoder\",\"model\":\"ordinary-owned\",\"input_tokens\":7}]}";
            ordinaryUpload(mvc, "observability/usage.json", usage, 200);
            assertEquals(7, jdbc.queryForObject("SELECT input_tokens FROM dispatch_ai_usage WHERE dispatch_id=30", Integer.class));
            byte[] bytes = "ordinary archival bytes".repeat(64).getBytes(StandardCharsets.UTF_8);
            var wire = archive("observability/events.jsonl", bytes, bytes);
            var manifest = wire.get(wire.size()-1);
            var request = org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                    .multipart("/api/daemon/dispatches/{id}/artifacts", DISPATCH)
                    .file((MockMultipartFile) manifest.multipart())
                    .param("purpose", "LOG_ARCHIVE").param("token","current-token")
                    .param("filesMetadata", json.writeValueAsString(List.of(manifest.metadata())));
            var result = mvc.perform(request).andReturn().getResponse();
            assertEquals(200, result.getStatus());
            var rejected = json.readTree(result.getContentAsByteArray()).path("files").get(0);
            assertEquals("REJECTED", rejected.path("status").asText());
            assertEquals("LOG_ARCHIVE_PART_MISSING", rejected.path("code").asText());
            request.param("resultId", RESULT);
            assertEquals(403, mvc.perform(request).andReturn().getResponse().getStatus());
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM artifact", Integer.class));
        } finally {
            jdbc.update("UPDATE dispatch SET owner_worker_generation=3,execution_epoch=5 WHERE id=30");
        }
    }

    @Test void acknowledgedResultReplayKeepsLaterPrivateVersionPublicSnapshotAndUsage() throws Exception {
        String name = "deliverables/report.txt";
        var report = new WireFile(name, "A".getBytes(StandardCharsets.UTF_8), false);
        var usage = new WireFile("observability/usage.json",
                "{\"usage\":[{\"provider\":\"qoder\",\"model\":\"once\",\"input_tokens\":7}]}".getBytes(StandardCharsets.UTF_8), false);
        var frame = new com.aliyun.autowonder.json.JSONObject();
        frame.put("type", "TASK_RESULT"); frame.put("dispatchId", DISPATCH); frame.put("resultProtocolVersion", 2);
        frame.put("resultId", RESULT); frame.put("success", true); frame.put("checkpointSeq", 1L);
        frame.put("checkpointSha256", "a".repeat(64));
        retain(List.of(report, usage), WorkerPendingPayloadDigest.digest(frame));
        assertAccepted(upload(List.of(report, usage)), 2);
        var snapshot = storage.put(BUCKET, "isolated/public/immutable-report", report.bytes()).getOssRef();
        jdbc.update("UPDATE artifact SET external_share_ref=?,external_exposed=1 WHERE dispatch_id=30 AND name=?", snapshot, name);
        long id = jdbc.queryForObject("SELECT id FROM artifact WHERE dispatch_id=30 AND name=?", Long.class, name);
        var resultAuth = new ManagedResultAuthorizationService(signer, fences);
        resultAuth.setGenerationReceipts(new ManagedGenerationReceiptVerifier(sql.getMapper(RuntimeInstanceOperationDao.class)));
        var dispatches = mock(DispatchService.class);
        when(dispatches.onResult(7L,20L,DISPATCH,true,null,null,false,false,null)).thenAnswer(call ->
                jdbc.update("UPDATE dispatch SET status='SUCCEEDED' WHERE id=30 AND status='RUNNING'") == 1);
        var checkpoints = mock(DispatchCheckpointService.class);
        when(checkpoints.matchesCompletionReceipt(TENANT, DISPATCH, RESULT, 1, "a".repeat(64))).thenReturn(true);
        var coordinator = new DispatchResultCoordinator(new DispatchResultStore(jdbc, transactions), sql.getMapper(DispatchDao.class),
                dispatches, checkpoints, mock(DispatchPauseService.class), mock(DispatchRecoveryService.class),
                mock(HandoffService.class), mock(com.aliyun.autowonder.guidance.GuidanceService.class),
                mock(com.aliyun.autowonder.guidance.InteractionWorkflowService.class),
                mock(com.aliyun.autowonder.scheduledtask.compat.ScheduledTaskCapabilityGuard.class));
        ReflectionTestUtils.setField(coordinator, "resultAuthorizations", resultAuth);
        java.util.function.Supplier<DispatchResultCoordinator.Outcome> send = () -> resultAuth.withBinding(worker, capsule,
                new ManagedResultAuthorizationService.StorageHandoffReceipt(REFERENCE), () -> coordinator.handle(TENANT, 20, frame));
        var first = send.get().ack();
        assertEquals("ACCEPTED", first.getString("disposition"), first::toString);
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller).build();
        ordinaryUpload(mvc, name, "B", 200);
        assertEquals(json.readTree(first.toJSONString()), json.readTree(send.get().ack().toJSONString()));
        // Replaying the old file envelope also cannot republish the original bytes after the decision.
        var completionRequest = new MockHttpServletRequest();
        completionRequest.setParameter("purpose", "COMPLETION"); completionRequest.setParameter("resultId", RESULT);
        completionRequest.setParameter("resultOriginCapsule", capsule);
        completionRequest.addHeader(ManagedGenerationReceiptVerifier.HEADER, REFERENCE);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(completionRequest));
        assertEquals(403, upload(List.of(report, usage)).getStatusCode().value());
        var row = jdbc.queryForMap("SELECT oss_ref,external_share_ref FROM artifact WHERE tenant_id=7 AND id=?", id);
        assertArrayEquals("B".getBytes(StandardCharsets.UTF_8), storage.get((String)row.get("oss_ref")));
        assertArrayEquals(report.bytes(), storage.get((String)row.get("external_share_ref")));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM dispatch_result_decision WHERE dispatch_id=30", Integer.class));
        assertEquals(7, jdbc.queryForObject("SELECT SUM(input_tokens) FROM dispatch_ai_usage WHERE dispatch_id=30", Integer.class));
        verify(dispatches, times(1)).onResult(7L,20L,DISPATCH,true,null,null,false,false,null);
    }

    @Test void completedTraceHoldsWorkitemPrefixBeforeIdentityRecheck() throws Exception {
        jdbc.update("UPDATE dispatch SET status='SUCCEEDED' WHERE id=30");
        var observed = new java.util.concurrent.atomic.AtomicBoolean();
        var mvc = traceWithWorkitemLockProbe(observed);
        ordinaryUpload(mvc, "observability/trace.json", "{}", 200);
        assertTrue(observed.get(), "trace must already hold the workitem lock when it rechecks the locked dispatch");
    }

    @Test void activeTraceHoldsWorkitemPrefixBeforeIdentityRecheck() throws Exception {
        jdbc.update("UPDATE dispatch SET owner_worker_generation=4 WHERE id=30");
        try {
            var observed = new java.util.concurrent.atomic.AtomicBoolean();
            var mvc = traceWithWorkitemLockProbe(observed);
            var grant = signer.issue(new InstanceRef("installation-A", Decimal.of(10), Decimal.of(7), Decimal.of(7)),
                    new ExecutionFence(Decimal.of(20), Decimal.of(4), Decimal.of(5), Decimal.of(30), null, Decimal.of(1)),
                    "reservation", Instant.now().plusSeconds(60));
            var request = org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                    .multipart("/api/daemon/dispatches/{id}/artifacts", DISPATCH)
                    .file(new MockMultipartFile("files", "trace.json", "application/json", "{}".getBytes(StandardCharsets.UTF_8)))
                    .param("token", "current-token")
                    .param("filesMetadata", json.writeValueAsString(List.of(Map.of("path", "observability/trace.json"))))
                    .header(ManagedWriteGuard.GRANT_HEADER, json.writeValueAsString(grant));
            var response = mvc.perform(request).andReturn().getResponse();
            assertEquals(200, response.getStatus());
            assertEquals("ACCEPTED", json.readTree(response.getContentAsByteArray()).at("/files/0/status").asText());
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM artifact WHERE dispatch_id=30", Integer.class));
            assertTrue(observed.get(), "trace must already hold the workitem lock when it rechecks the locked dispatch");
            verify((DaemonUploadAuthenticator) ReflectionTestUtils.getField(controller, "authenticator"), never())
                    .completedArtifactScope(anyLong(), any());
        } finally {
            jdbc.update("UPDATE dispatch SET owner_worker_generation=3 WHERE id=30");
        }
    }

    private org.springframework.test.web.servlet.MockMvc traceWithWorkitemLockProbe(java.util.concurrent.atomic.AtomicBoolean observed) {
        var checked = spy(authenticator);
        doAnswer(call -> {
            if (org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) {
                boolean canAcquireWorkitem = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                    try {
                        new org.springframework.transaction.support.TransactionTemplate(transactions).executeWithoutResult(
                                tx -> jdbc.queryForObject("SELECT id FROM workitem WHERE tenant_id=7 AND id=11 FOR UPDATE NOWAIT", Long.class));
                        return true;
                    } catch (org.springframework.dao.DataAccessException locked) {
                        if (locked.getMostSpecificCause() instanceof java.sql.SQLException db && db.getErrorCode() == 3572) return false;
                        throw locked;
                    }
                }).get(10, java.util.concurrent.TimeUnit.SECONDS);
                observed.set(!canAcquireWorkitem);
            }
            return call.callRealMethod();
        }).when(checked).authenticate(DISPATCH,"current-token");
        ReflectionTestUtils.setField(controller,"authenticator",checked);
        return org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller).build();
    }

    @Test void traceReceiptAndDiagnosticRoutesKeepTheirOwnAdmissionRules() throws Exception {
        var checked = spy(authenticator);
        ReflectionTestUtils.setField(controller, "authenticator", checked);
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller).build();
        var trace = new WireFile("observability/trace.json", "{}".getBytes(StandardCharsets.UTF_8), false);
        retain(List.of(trace));
        var frozen = org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .multipart("/api/daemon/dispatches/{id}/artifacts", DISPATCH).file((MockMultipartFile)trace.multipart())
                .param("token","current-token").param("purpose","COMPLETION").param("resultId",RESULT)
                .param("resultOriginCapsule",capsule).param("idempotencyKey",KEY)
                .header(ManagedGenerationReceiptVerifier.HEADER,REFERENCE)
                .param("filesMetadata",json.writeValueAsString(List.of(trace.metadata())));
        var accepted = mvc.perform(frozen).andReturn().getResponse();
        assertEquals(200, accepted.getStatus());
        assertEquals("ACCEPTED", json.readTree(accepted.getContentAsByteArray()).at("/files/0/status").asText());
        jdbc.update("UPDATE dispatch SET status='SUCCEEDED' WHERE id=30");
        assertEquals(403, mvc.perform(frozen).andReturn().getResponse().getStatus());
        var diagnostic = org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .multipart("/api/daemon/dispatches/{id}/diagnostics", DISPATCH).file((MockMultipartFile)trace.multipart())
                .param("token","current-token").param("filesMetadata",json.writeValueAsString(List.of(trace.metadata())));
        var rejected = mvc.perform(diagnostic).andReturn().getResponse();
        assertEquals(200, rejected.getStatus());
        assertEquals("INVALID_DIAGNOSTIC", json.readTree(rejected.getContentAsByteArray()).at("/files/0/code").asText());
        verify(checked, never()).lockManagedArtifactOwner(any());
        verify(checked, never()).completedArtifactScope(anyLong(), any());
    }

    @Test void nonCancelledTerminalDispatchRetainsItsOriginalArtifactUploadRights() throws Exception {
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller).build();
        for (String status : List.of(DispatchStatus.FAILED, DispatchStatus.TIMEOUT)) {
            jdbc.update("UPDATE dispatch SET status=? WHERE id=30", status);
            ordinaryUpload(mvc, "evidence/" + status + ".txt", status, 200);
            jdbc.update("INSERT INTO dispatch_recovery(tenant_id,dispatch_id,cancel_requested) VALUES(7,30,1)");
            try {
                ordinaryUpload(mvc, "retry.txt", "blocked", 403);
            } finally {
                jdbc.update("DELETE FROM dispatch_recovery WHERE tenant_id=7 AND dispatch_id=30");
            }
        }
        jdbc.update("UPDATE dispatch SET status='CANCELED' WHERE id=30");
        ordinaryUpload(mvc, "canceled.txt", "blocked", 401);
        jdbc.update("UPDATE dispatch SET status='PAUSED' WHERE id=30");
        ordinaryUpload(mvc, "paused.txt", "no action grant", 403);
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM artifact", Integer.class));
    }

    private void ordinaryUpload(org.springframework.test.web.servlet.MockMvc mvc, String path, String text, int expected)
            throws Exception {
        var request = org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .multipart("/api/daemon/dispatches/{id}/artifacts", DISPATCH)
                .file(new MockMultipartFile("files", path, "text/plain", text.getBytes(StandardCharsets.UTF_8)))
                .param("token", "current-token")
                .param("filesMetadata", json.writeValueAsString(List.of(Map.of("path", path))));
        var http = mvc.perform(request).andReturn().getResponse();
        assertEquals(expected, http.getStatus(), path);
        if (expected == 200) assertEquals("ACCEPTED", json.readTree(http.getContentAsByteArray()).path("files").get(0).path("status").asText());
    }

    @Test void retainedTraceCompletionKeepsServerOwnedArchiveIdentity() throws Exception {
        var trace = new WireFile("observability/trace.json", "{\"sessions\":[]}".getBytes(StandardCharsets.UTF_8), false);
        retain(List.of(trace));
        fences.executePublicationReceipt(worker, capsule, DISPATCH, REFERENCE, proof(trace), "artifacts/preflight", "TELEMETRY", permit -> {
            var forged = DaemonUploadAuthenticator.AuthResult.success(TENANT, 11, 9, null, ExecutionSourceType.WORKITEM, "20:forged");
            assertThrows(SecurityException.class, () -> permit.authenticatedTraceMetadata(forged));
        });
        assertTrue(authenticator.authenticate(DISPATCH, "current-token").isSuccess());
        assertNotNull(authenticator.authenticate(DISPATCH, "current-token").getManagedPrincipal());
        var response = upload(List.of(trace));
        assertEquals(200, response.getStatusCode().value(), "a retained trace is a permitted completion publication");
        assertAccepted(response, 1);
        var row = jdbc.queryForMap("SELECT name,size,oss_ref,meta_json FROM artifact WHERE dispatch_id=30");
        assertEquals(trace.path(), row.get("name"));
        assertArrayEquals(trace.bytes(), storage.get((String) row.get("oss_ref")));
        assertEquals("20:none", json.readTree((String) row.get("meta_json")).path("runtimeArchiveIdentity").asText());
        assertOriginalFence();
    }

    @Test void retainedArchiveRecordsDecodedIdentityAndIngestsDecodedUsage() throws Exception {
        byte[] original = ("{\"usage\":[{\"provider\":\"qoder\",\"model\":\"original-decoded\",\"input_tokens\":17,\"output_tokens\":3}],\"padding\":\""
                + "padding".repeat(300) + "\"}").getBytes(StandardCharsets.UTF_8);
        List<WireFile> wire = archive("observability/usage.json", original, original);
        retain(wire);
        var response = upload(wire);
        assertEquals(200, response.getStatusCode().value(), "exact wire receipt must retain archive decoding support");
        assertAccepted(response, wire.size());
        var row = jdbc.queryForMap("SELECT size,oss_ref FROM artifact WHERE dispatch_id=30 AND name='observability/usage.json'");
        assertEquals((long) original.length, ((Number) row.get("size")).longValue());
        assertTrue(((String) row.get("oss_ref")).contains("/objects/sha256/" + sha(original) + "/"));
        assertArrayEquals(original, storage.get((String) row.get("oss_ref")));
        var usage = jdbc.queryForMap("SELECT model,input_tokens,output_tokens,tenant_id,dispatch_id FROM dispatch_ai_usage");
        assertEquals("original-decoded", usage.get("model"));
        assertEquals(17L, ((Number) usage.get("input_tokens")).longValue());
        assertEquals(3L, ((Number) usage.get("output_tokens")).longValue());
        assertEquals(TENANT, ((Number) usage.get("tenant_id")).longValue());
        assertEquals(DISPATCH, ((Number) usage.get("dispatch_id")).longValue());
        assertOriginalFence();

        var manifest = wire.getLast();
        var owner = new ArtifactOwnerRef(ExecutionSourceType.WORKITEM, 11);
        var verified = LogArchiveUpload.storeCompletion(storage, BUCKET, TENANT, DISPATCH, owner, manifest.path(), manifest.bytes());
        byte[] differentWire = (" " + new String(manifest.bytes(), StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8);
        var differentManifest = LogArchiveUpload.storeCompletion(storage, BUCKET, TENANT, DISPATCH, owner, manifest.path(), differentWire);
        for (var part : wire.subList(0, wire.size() - 1))
            storage.put(BUCKET, "t/8/workitem/11/dispatch/30/objects/sha256/" + sha(part.bytes()) + "/" + part.path(), part.bytes());
        var foreign = LogArchiveUpload.storeCompletion(storage, BUCKET, 8, DISPATCH, owner, manifest.path(), manifest.bytes());
        var escaped = new java.util.concurrent.atomic.AtomicReference<ExecutionFenceVerifier.PublicationPermit>();
        fences.executePublicationReceipt(worker, capsule, DISPATCH, REFERENCE, proof(manifest), verified.object().getOssRef(), "TELEMETRY", raw -> {
            assertThrows(SecurityException.class, () -> raw.decodedArchive(differentManifest));
            assertThrows(SecurityException.class, () -> raw.decodedArchive(foreign));
            var decoded = raw.decodedArchive(verified);
            escaped.set(decoded);
            decoded.requireRecord(TENANT, DISPATCH, "WORKITEM", 11, manifest.path(), "TELEMETRY", verified.object().getOssRef(), original.length);
            decoded.requireFile(ExecutionFenceVerifier.PublicationEffect.USAGE, TENANT, DISPATCH, 9, manifest.path(), original);
            assertThrows(SecurityException.class, () -> decoded.requireFile(ExecutionFenceVerifier.PublicationEffect.USAGE,
                    TENANT, DISPATCH, 9, manifest.path(), manifest.bytes()));
            assertThrows(SecurityException.class, () -> raw.requireRecord(TENANT, DISPATCH, "WORKITEM", 11,
                    manifest.path(), "TELEMETRY", verified.object().getOssRef(), original.length));
            var isolated = new org.springframework.transaction.support.TransactionTemplate(transactions);
            isolated.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            isolated.executeWithoutResult(status -> assertThrows(SecurityException.class, () -> decoded.requireEffect(
                    ExecutionFenceVerifier.PublicationEffect.USAGE, TENANT, DISPATCH)));
            java.util.concurrent.CompletableFuture.runAsync(() -> assertThrows(SecurityException.class, () -> decoded.requireEffect(
                    ExecutionFenceVerifier.PublicationEffect.USAGE, TENANT, DISPATCH))).join();
        });
        assertThrows(SecurityException.class, () -> escaped.get().requireEffect(ExecutionFenceVerifier.PublicationEffect.USAGE, TENANT, DISPATCH));
    }

    @Test void changedSourceCrossTenantAndUnknownMetadataNeverAcquireReceiptPermission() throws Exception {
        var original = new WireFile("observability/summary.json", "original".getBytes(StandardCharsets.UTF_8), false);
        retain(List.of(original));
        var changed = new WireFile(original.path(), "tampered".getBytes(StandardCharsets.UTF_8), false);
        assertEquals(403, upload(List.of(changed)).getStatusCode().value());
        verify(storage, never()).put(anyString(), anyString(), any());
        var foreign = new ExecutionWorkerAuthFilter.WorkerPrincipal(8, 20, 10, 4, "encrypted-worker");
        assertThrows(SecurityException.class, () -> fences.preflightPublicationReceipt(foreign, capsule, DISPATCH, REFERENCE, proof(original)));
        var metadata = new HashMap<>(original.metadata());
        metadata.put("runtimeArchiveIdentity", "attacker-controlled");
        var response = controller.upload(DISPATCH, "current-token", KEY, json.writeValueAsString(List.of(metadata)),
                new MultipartFile[]{original.multipart()});
        assertEquals(403, response.getStatusCode().value());
        fences.executePublicationReceipt(worker, capsule, DISPATCH, REFERENCE, proof(original), "artifacts/original", "TELEMETRY", permit -> {
            var report = new ReportArtifactRequest();
            report.setWorkitemId(11L); report.setDispatchId(DISPATCH); report.setName(original.path());
            report.setType("TELEMETRY"); report.setOssRef("artifacts/original"); report.setSize((long) original.bytes().length);
            report.setMetaJson("{\"runtimeArchiveIdentity\":\"forged\"}");
            assertThrows(SecurityException.class, () -> artifacts.recordCompletionReceipt(report, TENANT,
                    new ArtifactOwnerRef(ExecutionSourceType.WORKITEM, 11), permit));
            // Public success factories cannot mint the authenticator's private managed identity.
            var forgedAuth = DaemonUploadAuthenticator.AuthResult.success(TENANT, 11, 9, null, ExecutionSourceType.WORKITEM, "20:forged");
            assertThrows(SecurityException.class, () -> permit.authenticatedTraceMetadata(forgedAuth));
        });
        jdbc.update("UPDATE dispatch SET execution_epoch=6 WHERE id=30");
        assertEquals(403, upload(List.of(original)).getStatusCode().value(), "exact old bytes cannot bypass the dispatch fence");
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM artifact", Integer.class));
        verify(storage, never()).put(anyString(), anyString(), any());
    }

    @Test void validWireReceiptCannotAuthorizeWrongDecodedArchiveBytes() throws Exception {
        byte[] expected = "expected decoded source".getBytes(StandardCharsets.UTF_8);
        byte[] changed = "tampered decoded source".getBytes(StandardCharsets.UTF_8);
        List<WireFile> wire = archive("observability/events.jsonl", expected, changed);
        retain(wire); // Every actual wire byte has a real accepted receipt; only decoded identity is wrong.
        var response = upload(wire);
        assertEquals(200, response.getStatusCode().value());
        var files = (List<?>) ((Map<?, ?>) response.getBody()).get("files");
        var rejected = (Map<?, ?>) files.getLast();
        assertEquals("REJECTED", rejected.get("status"));
        assertEquals("LOG_ARCHIVE_INVALID", rejected.get("code"));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM artifact WHERE name='observability/events.jsonl'", Integer.class));
    }

    private void assertOriginalFence() {
        var fence = jdbc.queryForMap("SELECT tenant_id,executor_id,execution_epoch,owner_worker_generation,attempt FROM dispatch WHERE id=30");
        assertEquals(7L, ((Number) fence.get("tenant_id")).longValue());
        assertEquals(20L, ((Number) fence.get("executor_id")).longValue());
        assertEquals(5L, ((Number) fence.get("execution_epoch")).longValue());
        assertEquals(3L, ((Number) fence.get("owner_worker_generation")).longValue());
        assertEquals(1L, ((Number) fence.get("attempt")).longValue());
    }

    private void assertAccepted(org.springframework.http.ResponseEntity<?> response, int count) {
        var files = (List<?>) ((Map<?, ?>) response.getBody()).get("files");
        assertEquals(count, files.size());
        for (var file : files) assertEquals("ACCEPTED", ((Map<?, ?>) file).get("status"));
    }

    private org.springframework.http.ResponseEntity<?> upload(List<WireFile> files) throws Exception {
        return controller.upload(DISPATCH, "current-token", KEY,
                json.writeValueAsString(files.stream().map(WireFile::metadata).toList()),
                files.stream().map(WireFile::multipart).toArray(MultipartFile[]::new));
    }

    private RuntimeWorkerLifecycleService.PendingCompletionPublication proof(WireFile file) {
        return new RuntimeWorkerLifecycleService.PendingCompletionPublication(ManagedGenerationReceiptVerifier.sha(capsule), RESULT,
                file.path(), sha(file.bytes()), Decimal.of(file.bytes().length), KEY,
                WorkerPendingPayloadDigest.publicationMetadataDigest(file.metadata()));
    }

    /** Persist an accepted 3 -> 4 transition in the same shape checked by the real verifier. */
    private void retain(List<WireFile> files) throws Exception {
        retain(files, "e".repeat(64));
    }

    private void retain(List<WireFile> files, String resultPayloadDigest) throws Exception {
        var source = new WorkerSnapshot(Decimal.of(20), Decimal.of(3), "worker-20-3.service", "birth-old", "/owned/root",
                Decimal.of(1), "STOPPED", List.of(origin.fence()), List.of(), "installation-A");
        var candidate = new WorkerSnapshot(Decimal.of(20), Decimal.of(4), "worker-20-4.service", "birth-new", "/owned/root",
                Decimal.of(1), "IDLE", List.of(), List.of(), "installation-A");
        var boot = new BootRecord(Decimal.of(1), "sha256:" + "d".repeat(64), "sha256:" + "d".repeat(64), null, "CLOSED");
        var retainedOrigin = Map.of("fence", origin.fence(), "resultOriginSha256", ManagedGenerationReceiptVerifier.sha(capsule),
                "scopeSha256", ManagedGenerationReceiptVerifier.hash(origin.executionScope()),
                "stopReceiptSha256", "c".repeat(64), "stopReceiptId", "closed-worker-3");
        var receipt = Map.of("workerPreparation", List.of(Map.of("source", source, "unitInactive", true,
                        "nativeProducersClosed", true, "usageTransferred", true)),
                "completion", Map.of("workers", List.of(candidate), "actualBootRecord", boot), "sourceBootRecord", boot,
                "ack", Map.of("workerGeneration", "4"), "retainedOrigins", List.of(retainedOrigin),
                "retainedResults", List.of(new RuntimeWorkerLifecycleService.PendingResult(origin.fence(),
                        ManagedGenerationReceiptVerifier.sha(capsule), RESULT, resultPayloadDigest)),
                "retainedCompletionPublications", files.stream().map(this::proof).toList());
        jdbc.update("INSERT INTO runtime_instance_operation(workspace_id,runtime_instance_id,request_id,operation_type,target_digest,phase,frozen_inventory,receipt) VALUES(7,10,'archive-restart','RESTART','digest','COMMITTED',?,?)",
                json.writeValueAsString(Map.of("workerTransition", Map.of("targetExecutorId", "20", "expectedGeneration", "3"))),
                json.writeValueAsString(receipt));
        var operation = sql.getMapper(RuntimeInstanceOperationDao.class).findByRequest(7L, 10L, "archive-restart");
        assertNotNull(ManagedGenerationReceiptVerifier.transition(operation, 20), "fixture must be a valid retained transition");
        for (var file : files) fences.preflightPublicationReceipt(worker, capsule, DISPATCH, REFERENCE, proof(file));
    }

    private List<WireFile> archive(String path, byte[] expected, byte[] encodedSource) throws Exception {
        var compressed = new ByteArrayOutputStream();
        try (var gzip = new GZIPOutputStream(compressed)) { gzip.write(encodedSource); }
        String decodedSha = "sha256:" + sha(expected);
        String partPrefix = "observability/.log-archives/" + sha((path + "\0" + decodedSha).getBytes(StandardCharsets.UTF_8)) + "/";
        var wire = new ArrayList<WireFile>();
        var parts = new ArrayList<Map<String, Object>>();
        byte[] bytes = compressed.toByteArray();
        for (int offset = 0, ordinal = 1; offset < bytes.length; offset += 32, ordinal++) {
            var file = new WireFile(partPrefix + String.format(Locale.ROOT, "part-%06d", ordinal),
                    Arrays.copyOfRange(bytes, offset, Math.min(offset + 32, bytes.length)), false);
            wire.add(file);
            parts.add(file.metadata());
        }
        byte[] manifest = json.writeValueAsBytes(Map.of("schemaVersion", "autowonder.logArchive.v1", "path", path,
                "sha256", decodedSha, "sizeBytes", expected.length, "encoding", "gzip", "parts", parts));
        wire.add(new WireFile(path, manifest, true));
        assertNotEquals(expected.length, manifest.length, "fixture must expose wire/decoded size mismatch");
        return wire;
    }

    private record WireFile(String path, byte[] bytes, boolean archive) {
        Map<String, Object> metadata() {
            var value = new LinkedHashMap<String, Object>();
            value.put("path", path); value.put("sha256", "sha256:" + sha(bytes)); value.put("sizeBytes", bytes.length);
            if (archive) value.put("logArchive", true);
            return value;
        }
        MockMultipartFile multipart() { return new MockMultipartFile("files", path, null, bytes); }
    }

    private static String sha(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
}
