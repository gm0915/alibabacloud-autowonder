package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.runtimeinstance.*;
import com.aliyun.autowonder.runtimeinstance.ManagedProtocol.*;
import com.aliyun.autowonder.executor.*;
import com.aliyun.autowonder.websocket.*;
import com.aliyun.autowonder.security.crypto.SecretCrypto;
import com.aliyun.autowonder.workspace.*;
import com.aliyun.autowonder.auth.filter.AuthFilterConfig;
import com.aliyun.autowonder.auth.jwt.JwtService;
import com.aliyun.autowonder.auth.session.SessionService;
import com.aliyun.autowonder.user.UserDao;
import com.aliyun.autowonder.agent.*;
import com.aliyun.autowonder.sdlc.SdlcDao;
import com.aliyun.autowonder.redis.RedisManager;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.*;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.*;
import org.springframework.core.io.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.transaction.*;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.utility.DockerImageName;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Actual Tomcat HTTP/WS, production scoped auth/signatures/DAO/commit guards and InnoDB.
 * OS stop and local reservation facts are explicitly simulated Manager-producer fixtures. */
class ExecutionHttpMySqlIntegrationTest {
    static DriverManagerDataSource db;
    static SqlSessionTemplate sql;
    static final ObjectMapper JSON=new ObjectMapper().setSerializationInclusion(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL);
    static final SecretCrypto KEYS=com.aliyun.autowonder.security.crypto.TestSecretCrypto.create();
    @Configuration @EnableTransactionManagement
    @ImportAutoConfiguration({org.springframework.boot.autoconfigure.web.servlet.ServletWebServerFactoryAutoConfiguration.class,
            org.springframework.boot.autoconfigure.web.servlet.DispatcherServletAutoConfiguration.class,
            org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration.class,
            org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration.class,
            org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration.class,
            org.springframework.boot.autoconfigure.websocket.servlet.WebSocketServletAutoConfiguration.class,
            org.springframework.boot.autoconfigure.context.PropertyPlaceholderAutoConfiguration.class})
    @Import({AuthFilterConfig.class,ExecutionHttpController.class,RuntimeControlExceptionHandler.class,WsSpringContext.class})
    static class App {
        @Bean javax.sql.DataSource source() { return db; }
        @Bean JdbcTemplate jdbc() { return new JdbcTemplate(db); }
        @Bean PlatformTransactionManager transactions() { return new DataSourceTransactionManager(db); }
        @Bean ExecutorDao executors() { return sql.getMapper(ExecutorDao.class); }
        @Bean RuntimeInstanceDao instancesDao() { return sql.getMapper(RuntimeInstanceDao.class); }
        @Bean RuntimeInstanceOperationDao operationsDao() { return sql.getMapper(RuntimeInstanceOperationDao.class); }
        @Bean TokenService tokens() { return new LocalHashTokenService(); }
        @Bean RuntimeCredentialService credentials() { return new RuntimeCredentialService(); }
        @Bean ManagedCompatibilityGate gate() { return new ManagedCompatibilityGate(true,()->new ManagedSchemaCapability().detect(db),Set.of("v1")); }
        @Bean ManagedExecutionGrant proofs() { byte[] key=new byte[32]; Arrays.fill(key,(byte)23); return new ManagedExecutionGrant(key,Clock.systemUTC()); }
        @Bean ExecutionFenceVerifier verifier(JdbcTemplate jdbc,ManagedExecutionGrant proof,ManagedCompatibilityGate gate) { return new ExecutionFenceVerifier(jdbc,proof,gate); }
        @Bean ManagedWriteGuard writes(ExecutionFenceVerifier verifier) { return new ManagedWriteGuard(verifier); }
        @Bean com.aliyun.autowonder.memory.store.ManagedMemoryContinuationService memoryContinuations(JdbcTemplate jdbc,ManagedWriteGuard writes) { return new com.aliyun.autowonder.memory.store.ManagedMemoryContinuationService(jdbc,writes); }
        @Bean ProviderBindingPolicy providerBindings(ExecutorDao executors,RuntimeInstanceDao instances,ManagedCompatibilityGate gate,JdbcTemplate jdbc,TokenService tokens) { return new ProviderBindingPolicy(executors,instances,gate,jdbc,tokens); }
        @Bean ExecutionOwnershipService ownership(JdbcTemplate jdbc,PlatformTransactionManager tm,ExecutionFenceVerifier verifier,ManagedExecutionGrant proof) { return new ExecutionOwnershipService(jdbc,tm,verifier,proof,90); }
        @Bean DispatchDao dispatchDao() { return sql.getMapper(DispatchDao.class); }
        @Bean com.aliyun.autowonder.workitem.WorkitemDao workitemDao() { return sql.getMapper(com.aliyun.autowonder.workitem.WorkitemDao.class); }
        @Bean DispatchControlTransport controlTransport() { return mock(DispatchControlTransport.class); }
        @Bean com.aliyun.autowonder.audit.AuditLogService audit() { return mock(com.aliyun.autowonder.audit.AuditLogService.class); }
        @Bean DispatchRuntimeEventDao runtimeEvents() { return mock(DispatchRuntimeEventDao.class); }
        @Bean DispatchCheckpointDao checkpoints() { return mock(DispatchCheckpointDao.class); }
        @Bean com.aliyun.autowonder.workitem.WorkitemControlEventWriter controlEvents() { return mock(com.aliyun.autowonder.workitem.WorkitemControlEventWriter.class); }
        @Bean DispatchRecoveryService recovery(JdbcTemplate jdbc,PlatformTransactionManager tm,DispatchDao dispatches,
                com.aliyun.autowonder.workitem.WorkitemDao workitems,DispatchControlTransport transport) {
            return spy(new DispatchRecoveryService(jdbc,tm,dispatches,workitems,transport));
        }
        @Bean RuntimeInstanceService instances(RuntimeInstanceDao dao,ExecutorDao bindings,RuntimeCredentialService credentials,TokenService tokens,ManagedCompatibilityGate gate,PresenceManager presence) {
            return new RuntimeInstanceService(dao,bindings,credentials,KEYS,tokens,gate,presence,mock(RuntimeReleaseController.class));
        }
        @Bean WorkspaceDao workspaces() { var value=mock(WorkspaceDao.class); when(value.countUsable(7L)).thenReturn(1L); return value; }
        @Bean WorkspaceMemberDao members() { return mock(WorkspaceMemberDao.class); }
        @Bean UserDao users() { return mock(UserDao.class); }
        @Bean JwtService jwt() { return mock(JwtService.class); }
        @Bean SessionService sessions() { return mock(SessionService.class); }
        @Bean org.springframework.boot.web.servlet.FilterRegistrationBean<RuntimeMachineAuthFilter> managerFilter(RuntimeInstanceService instances,WorkspaceDao spaces) {
            return new RuntimeInstanceConfiguration().runtimeMachineAuthRegistration(instances,spaces);
        }
        @Bean org.springframework.boot.web.servlet.FilterRegistrationBean<ExecutionWorkerAuthFilter> workerFilter(ExecutorDao bindings,TokenService tokens,WorkspaceDao spaces,ManagedCompatibilityGate gate) {
            return new RuntimeInstanceConfiguration().executionWorkerAuthRegistration(bindings,tokens,spaces,gate);
        }
        @Bean ExecutorWsAuthenticator wsAuth(ExecutorDao dao,TokenService tokens) { return new ExecutorWsAuthenticator(dao,tokens); }
        @Bean SessionRegistry registry() { return new SessionRegistry(); }
        @Bean org.springframework.web.socket.server.standard.ServerEndpointExporter ws() {
            var value=new org.springframework.web.socket.server.standard.ServerEndpointExporter(); value.setAnnotatedEndpointClasses(ExecutorWsEndpoint.class); return value;
        }
    }
    private static void verifyTerminalProgress(JdbcTemplate jdbc, ExecutorSession session, InboundFrameRouter router,
            ExecutionGrant grant) throws Exception {
        var frame = com.aliyun.autowonder.json.JSON.parseObject(JSON.writeValueAsString(Map.of(
                "type", "TASK_PROGRESS", "dispatchId", "30", "executionGrant", grant,
                "runtimeEvent", Map.of("eventId","terminal:1","eventType","dispatch.failed","seq",25))));
        Runnable deliver = () -> org.springframework.test.util.ReflectionTestUtils.invokeMethod(router, "routeManagedFrame", session, frame);
        int version = jdbc.queryForObject("SELECT version FROM dispatch WHERE id=30",Integer.class);
        var guidance = (com.aliyun.autowonder.guidance.GuidanceService)org.springframework.test.util.ReflectionTestUtils.getField(router,"guidanceService");
        clearInvocations(guidance); // The initial TASK_ACK legitimately delivered queued guidance.
        jdbc.update("UPDATE dispatch SET status='FAILED' WHERE id=30");
        deliver.run();
        deliver.run(); // Idempotent duplicate does not add another diagnostic.
        frame.getJSONObject("runtimeEvent").put("eventType","guidance.failed");
        frame.getJSONObject("runtimeEvent").put("eventId","terminal:2");
        deliver.run();
        assertEquals(List.of("dispatch.failed"),jdbc.queryForList("SELECT event_type FROM dispatch_runtime_event WHERE dispatch_id=30",String.class));
        assertEquals("FAILED",jdbc.queryForObject("SELECT status FROM dispatch WHERE id=30",String.class));
        assertEquals(version,jdbc.queryForObject("SELECT version FROM dispatch WHERE id=30",Integer.class));
        verify(guidance,never()).deliverQueuedForDispatch(7L,30L);
        frame.put("type","TASK_ACK");
        assertThrows(SecurityException.class,deliver::run);
        frame.put("type","TASK_PROGRESS");
        for (String mismatch : List.of("executor_id=21","owner_worker_generation=4","execution_epoch=2","attempt=2",
                "is_deleted=1","status='PENDING'","status='CANCELED'","lease_expires_at=NOW()-INTERVAL 1 MINUTE",
                "execution_authority=NULL","execution_authority=JSON_SET(execution_authority,'$.preparation.state','PREPARED')",
                "execution_authority=JSON_SET(execution_authority,'$.preparation.fence.executionEpoch','2')",
                "execution_authority=JSON_SET(execution_authority,'$.reservationId','other')",
                "execution_authority=JSON_SET(execution_authority,'$.stopReceipt',JSON_OBJECT())")) {
            var tx = new org.springframework.transaction.support.TransactionTemplate(new DataSourceTransactionManager(db));
            tx.executeWithoutResult(status -> {
                jdbc.update("UPDATE dispatch SET " + mismatch + " WHERE id=30");
                assertThrows(SecurityException.class,deliver::run,mismatch);
                status.setRollbackOnly();
            });
        }
        byte[] signingKey = new byte[32];
        Arrays.fill(signingKey,(byte)23); // Same issuer as this application, two minutes earlier.
        var previousTime = Instant.now().minusSeconds(120);
        var oldSigner = new ManagedExecutionGrant(signingKey,Clock.fixed(previousTime,java.time.ZoneOffset.UTC));
        var verified = new ManagedExecutionGrant(signingKey,Clock.systemUTC()).verify(grant);
        var expired = oldSigner.issue(verified.instanceRef(), grant.fence(), verified.reservationId(),previousTime.plusSeconds(60));
        frame.put("executionGrant",com.aliyun.autowonder.json.JSON.parseObject(JSON.writeValueAsString(expired)));
        assertThrows(SecurityException.class,deliver::run);
        frame.put("executionGrant",com.aliyun.autowonder.json.JSON.parseObject(JSON.writeValueAsString(grant)));
        String token = jdbc.queryForObject("SELECT token_ref FROM executor WHERE id=20",String.class);
        jdbc.update("UPDATE executor SET token_ref='revoked' WHERE id=20");
        assertThrows(SecurityException.class,deliver::run);
        jdbc.update("UPDATE executor SET token_ref=? WHERE id=20",token);
        jdbc.update("UPDATE dispatch SET status='ACKED' WHERE id=30");
    }

    private static void verifyStoppedPauseReplay(JdbcTemplate jdbc, DispatchCheckpointService checkpoints,
            ExecutionFenceVerifier verifier, ExecutionWorkerAuthFilter.WorkerPrincipal worker,
            com.aliyun.autowonder.storage.ObjectStorage storage) throws Exception {
        var dispatch = sql.getMapper(DispatchDao.class).findById(30L);
        String original = jdbc.queryForObject("SELECT JSON_UNQUOTE(execution_authority->'$.resultOriginCapsule') FROM dispatch WHERE id=30",String.class);
        org.springframework.test.util.ReflectionTestUtils.setField(checkpoints,"executionFences",verifier);
        when(storage.put(eq("bucket"),anyString(),any(byte[].class))).thenAnswer(call ->
                new com.aliyun.autowonder.storage.StoredObject("bucket/"+call.getArgument(1),"test",((byte[])call.getArgument(2)).length));
        byte[] metadata = JSON.writeValueAsBytes(Map.of("schemaVersion","autowonder.runtimeCheckpoint.v2",
                "dispatchId","30","checkpointSeq",723L,"stateSha256","sha256:"+"f".repeat(64)));
        var bytes = new java.io.ByteArrayOutputStream();
        try (var tar = new org.apache.commons.compress.archivers.tar.TarArchiveOutputStream(new java.util.zip.GZIPOutputStream(bytes))) {
            var e = new org.apache.commons.compress.archivers.tar.TarArchiveEntry("checkpoint.json");
            e.setSize(metadata.length);tar.putArchiveEntry(e);tar.write(metadata);tar.closeArchiveEntry();
        }
        byte[] archive=bytes.toByteArray();
        Runnable upload=()->checkpoints.storePausedReplay(worker,original,dispatch,723L,archive);
        try {
            assertThrows(SecurityException.class, upload::run); // stopped but not pausing
            jdbc.update("UPDATE dispatch SET status='PAUSE_FAILED' WHERE id=30");
            assertThrows(SecurityException.class,()->checkpoints.storePausedReplay(worker,original,dispatch,724L,archive));
            assertThrows(SecurityException.class,()->checkpoints.storePausedReplay(worker,original,dispatch,723L,new byte[]{1,2}));
            var other=new ExecutionWorkerAuthFilter.WorkerPrincipal(7,20,10,4,worker.tokenRef());
            assertThrows(SecurityException.class,()->checkpoints.storePausedReplay(other,original,dispatch,723L,archive));
            upload.run(); // no waiter is required
            jdbc.update("UPDATE dispatch SET status='PAUSING' WHERE id=30");
            upload.run();
            var saved=checkpoints.storePausedReplay(worker,original,dispatch,723L,archive);
            assertTrue(checkpoints.confirmPauseReceipt(7,20,30,723,"sha256:"+saved.getSha256()));
            jdbc.update("UPDATE dispatch SET status='PAUSED' WHERE id=30");
            upload.run(); // lost ACK readback returns only this confirmed immutable boundary
            assertThrows(SecurityException.class,()->checkpoints.storePausedReplay(worker,original,dispatch,724L,archive));
            assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM dispatch_recovery_checkpoint WHERE tenant_id=7 AND dispatch_id=30 AND checkpoint_seq=723",Integer.class));
        } finally {
            jdbc.update("UPDATE dispatch SET status=? WHERE id=30",dispatch.getStatus());
            jdbc.update("DELETE FROM dispatch_recovery_checkpoint WHERE tenant_id=7 AND dispatch_id=30 AND checkpoint_seq=723");
        }
    }

    private static void verifyHistoricalPauseArchive(HttpClient client, String base, JdbcTemplate jdbc,
            String manager, String worker, ControlFence control, ExecutionFence fence,
            DispatchCheckpointService checkpoints) throws Exception {
        String endpoint = base + "/api/runtime-control/v1/executions/paused-checkpoint-url";
        String hash = "sha256:" + "a".repeat(64);
        var body = new ExecutionOwnershipService.PausedCheckpointRequest(control,fence,Decimal.of(42),hash);
        jdbc.update("INSERT INTO dispatch_recovery_checkpoint(tenant_id,workitem_id,dispatch_id,agent_id,executor_id,checkpoint_seq,oss_ref,sha256,size_bytes) VALUES(7,11,30,9,20,42,'original',?,100)",hash.substring(7));
        String prior = jdbc.queryForObject("SELECT status FROM dispatch WHERE id=30",String.class);
        jdbc.update("UPDATE dispatch SET status='PAUSED' WHERE id=30");
        try {
            assertEquals(403,post(client,endpoint,manager,body,null).statusCode(),"a saved archive alone is insufficient");
            assertTrue(checkpoints.confirmPauseReceipt(7,20,30,42,hash));
            var allowed=post(client,endpoint,manager,body,null);
            assertEquals(200,allowed.statusCode(),allowed.body());
            assertEquals("https://storage.invalid/original",JSON.readTree(allowed.body()).path("downloadUrl").asText());
            assertEquals(401,post(client,endpoint,worker,body,"20").statusCode());
            var wrongSeq=new ExecutionOwnershipService.PausedCheckpointRequest(control,fence,Decimal.of(41),hash);
            assertEquals(403,post(client,endpoint,manager,wrongSeq,null).statusCode());
            var wrongGen=new ExecutionFence(fence.executorId(),Decimal.of(4),fence.executionEpoch(),fence.dispatchId(),null,fence.attempt());
            assertEquals(403,post(client,endpoint,manager,new ExecutionOwnershipService.PausedCheckpointRequest(control,wrongGen,Decimal.of(42),hash),null).statusCode());
            jdbc.update("UPDATE dispatch SET status='CANCELED',error='MANUAL_CONTINUE' WHERE id=30");
            assertEquals(200,post(client,endpoint,manager,body,null).statusCode());
            jdbc.update("UPDATE dispatch SET error='OTHER' WHERE id=30");
            assertEquals(403,post(client,endpoint,manager,body,null).statusCode());
            jdbc.update("UPDATE dispatch SET status='PAUSED' WHERE id=30");
            jdbc.update("UPDATE executor SET runtime_instance_id=11 WHERE id=20");
            assertEquals(403,post(client,endpoint,manager,body,null).statusCode());
            jdbc.update("UPDATE executor SET runtime_instance_id=10 WHERE id=20");
            jdbc.update("UPDATE dispatch_recovery_checkpoint SET gc_pending=1 WHERE dispatch_id=30");
            assertEquals(403,post(client,endpoint,manager,body,null).statusCode());
        } finally {
            jdbc.update("UPDATE dispatch SET status=?,error=NULL WHERE id=30",prior);
        }
    }

    @Test void authenticatedPreparedClaimRenewStopAndActualWebSocketWritesShareDatabaseAuthority() throws Exception {
        // Keep static message resources owned by the test application loader, not the
        // short-lived Tomcat WebappClassLoader that this test intentionally closes.
        com.aliyun.autowonder.common.i18n.SystemMessages.render("error.param_invalid",null,"invalid",Locale.US);
        org.junit.jupiter.api.Assumptions.assumeTrue(
                org.testcontainers.DockerClientFactory.instance().isDockerAvailable(),
                "Docker is required for real MySQL 8.4.4 integration semantics");
        try(var mysql=new MySQLContainer<>(DockerImageName.parse(System.getProperty("managed.mysql.image","mysql:8.4.4")).asCompatibleSubstituteFor("mysql")).withDatabaseName("p3_http").withUsername("test").withPassword("test")) {
            mysql.start(); db=new DriverManagerDataSource(mysql.getJdbcUrl(),mysql.getUsername(),mysql.getPassword());
            try(var connection=db.getConnection()) { ScriptUtils.executeSqlScript(connection,new FileSystemResource("docs/autowonder-schema.sql")); }
            var config=new org.apache.ibatis.session.Configuration(); config.setMapUnderscoreToCamelCase(true); config.setDatabaseId("autowonder-source-aware");
            var factory=new SqlSessionFactoryBean(); factory.setDataSource(db); factory.setConfiguration(config);
            factory.setMapperLocations(new ClassPathResource("mapping/RuntimeInstanceDao.xml"),new ClassPathResource("mapping/RuntimeInstanceOperationDao.xml"),new ClassPathResource("mapping/ExecutorDao.xml"),new ClassPathResource("mapping/DispatchDao.xml"),new ClassPathResource("mapping/DispatchRuntimeEventDao.xml"),new ClassPathResource("mapping/DispatchCheckpointDao.xml"),new ClassPathResource("mapping/WorkitemDao.xml"),new ClassPathResource("mapping/AgentDao.xml"),new ClassPathResource("mapping/SdlcDao.xml"));
            sql=new SqlSessionTemplate(factory.getObject());
            var jdbc=new JdbcTemplate(db); var credentials=new RuntimeCredentialService(); var state=credentials.exchanged(credentials.create());
            String manager=credentials.issue(state,7,10,7,RuntimeCredentialService.Scope.MANAGER);
            String encrypted=KEYS.encrypt(JSON.writeValueAsString(new RuntimeInstanceService.Credentials(state,"fixture-exchange")));
            jdbc.update("INSERT INTO runtime_instance(id,workspace_id,installation_id,credential_ref,workspace_authorization,manager_epoch,desired_revision,observed_revision,commit_revision,admission_state,lifecycle_state) VALUES(10,7,'installation-A',?,'7',1,1,1,1,'OPEN','READY')",encrypted);
            var issued=new LocalHashTokenService().issue(20);
            jdbc.update("INSERT INTO executor(id,tenant_id,agent_id,name,token_ref,management_mode,runtime_instance_id,worker_generation,desired_state,observed_config_version) VALUES(20,7,9,'worker',?,'managed',10,3,'READY',1)",issued.getTokenRef());
            jdbc.update("INSERT INTO agent(id,tenant_id,name,status) VALUES(9,7,'agent','ONLINE')");
            jdbc.update("INSERT INTO dispatch(id,tenant_id,source_type,workitem_id,agent_id,executor_id,status,attempt,idempotency_key) VALUES(30,7,'SCHEDULED_TASK_RUN',11,9,20,'PACKAGING',1,'http-admit')");
            var presence=mock(PresenceManager.class); var sessionIds=new ConcurrentHashMap<Long,String>();
            when(presence.announceSession(anyLong(),anyString())).thenAnswer(a->{ sessionIds.put(a.getArgument(0),a.getArgument(1)); return true; });
            when(presence.currentSessionId(anyLong())).thenAnswer(a->sessionIds.get(a.getArgument(0)));
            when(presence.isCurrentSession(anyLong(),anyString())).thenAnswer(a->Objects.equals(sessionIds.get(a.getArgument(0)),a.getArgument(1)));
            var dispatches=new DispatchService(sql.getMapper(DispatchDao.class),sql.getMapper(DispatchRuntimeEventDao.class),mock(com.aliyun.autowonder.workitem.WorkitemDao.class),mock(AgentDao.class),mock(AgentVersionDao.class),mock(ExecutorSelector.class),mock(PackageContextAssembler.class),mock(com.aliyun.autowonder.taskpackage.TaskPackager.class),mock(DispatchTransport.class),mock(SdlcDriver.class),mock(RedisManager.class),mock(DispatchCheckpointService.class),null,mock(ExecutorRegistry.class));
            var router=new InboundFrameRouter(dispatches,mock(com.aliyun.autowonder.artifact.ArtifactService.class),presence,mock(HandoffService.class),mock(DispatchDrainScheduler.class),mock(DispatchPauseService.class),mock(com.aliyun.autowonder.guidance.GuidanceService.class),null,null,null,null,mock(com.aliyun.autowonder.executor.ExecutorService.class),mock(com.aliyun.autowonder.scheduledtask.compat.ScheduledTaskCapabilityGuard.class));
            try(var context=new org.springframework.boot.web.servlet.context.AnnotationConfigServletWebServerApplicationContext()) {
                context.getEnvironment().getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource("test",Map.of("server.port","0")));
                context.getBeanFactory().registerSingleton("presence",presence);
                context.getBeanFactory().registerSingleton("router",router);
                context.getBeanFactory().registerSingleton("guidance",mock(com.aliyun.autowonder.guidance.GuidanceService.class));
                context.getBeanFactory().registerSingleton("executorService",mock(com.aliyun.autowonder.executor.ExecutorService.class));
                var storage = mock(com.aliyun.autowonder.storage.ObjectStorage.class);
                when(storage.presignGet(eq("original"),anyInt())).thenReturn("https://storage.invalid/original");
                var ossProperties = new com.aliyun.autowonder.storage.OssProperties();
                ossProperties.setArtifactBucket("bucket");
                var checkpoints = new DispatchCheckpointService(sql.getMapper(DispatchCheckpointDao.class),
                        mock(DispatchRuntimeEventDao.class),sql.getMapper(DispatchDao.class),storage,
                        ossProperties);
                org.springframework.test.util.ReflectionTestUtils.setField(checkpoints,"resultStore",
                        new DispatchResultStore(jdbc,new DataSourceTransactionManager(db)));
                context.getBeanFactory().registerSingleton("dispatchCheckpointService",checkpoints);
                context.register(App.class); context.refresh();
                var ownership=context.getBean(ExecutionOwnershipService.class); var verifier=context.getBean(ExecutionFenceVerifier.class);
                router.setManagedExecution(ownership,verifier);
                dispatches.setExecutionOwnership(ownership);
                var scheduler=new InboundFrameScheduler(context.getBean(SessionRegistry.class)); router.setFrameScheduler(scheduler);
                int port=context.getWebServer().getPort(); String base="http://localhost:"+port;
                var admissionFrames=new LinkedBlockingQueue<String>();
                var client=HttpClient.newHttpClient(); var listener=new WebSocket.Listener() { @Override public void onOpen(WebSocket socket) { socket.request(1); } @Override public CompletionStage<?> onText(WebSocket socket,CharSequence data,boolean last) { admissionFrames.offer(data.toString()); socket.request(1); return null; } };
                var socket=client.newWebSocketBuilder().buildAsync(URI.create("ws://localhost:"+port+"/ws/executor?executorId=20&workerGeneration=3&token="+URLEncoder.encode(issued.getPlaintext(),StandardCharsets.UTF_8)),listener).get(10,TimeUnit.SECONDS);
                try {
                    await(()->sessionIds.containsKey(20L));
                    var worker=new ExecutionWorkerAuthFilter.WorkerPrincipal(7,20,10,3,issued.getTokenRef());
                    var readiness=new ConcurrentHashMap<String,String>(); var redis=mock(RedisManager.class);
                    when(redis.getString(anyString())).thenAnswer(a->readiness.get(a.getArgument(0)));
                    doAnswer(a->{readiness.put(a.getArgument(0),a.getArgument(1));return null;}).when(redis).setWithExpire(anyString(),anyString(),anyLong());
                    var coordinator=new ManagedAdmissionCoordinator(sql.getMapper(ExecutorDao.class),ownership,context.getBean(SessionRegistry.class),presence,redis);
                    router.setManagedAdmissionCoordinator(coordinator);
                    var preparing=CompletableFuture.supplyAsync(()->coordinator.prepare(7,20,30L,null,1));
                    String prepFrame=admissionFrames.poll(5,TimeUnit.SECONDS); assertNotNull(prepFrame);
                    var prep=JSON.treeToValue(JSON.readTree(prepFrame).get("preparation"),ExecutionOwnershipService.Preparation.class);
                    var unit=new ExecutionOwnershipService.WorkerUnit("worker.service","invocation-A","boot-A","birth-A","/instance/worker",List.of("cli-A"));
                    var scope=new ExecutionOwnershipService.ExecutionScope("reservation-A","/private/task30","operation30");
                    var budget=new ExecutionBudget(scope.reservationId(),prep.instanceRef(),Decimal.of(20),Decimal.of(3),Decimal.of(1),new BudgetLimits(Decimal.of(1),Decimal.of(0),Decimal.of(1),Decimal.of(100),Decimal.of(100),Map.of()),List.of(scope.executionRoot()),List.of());
                    var ready=new ExecutionOwnershipService.PreparedAttestation(prep.requestId(),prep.fence(),prep.controlFence(),unit,budget,scope);
                    assertEquals(401,post(client,base+"/api/runtime-control/v1/admissions/prepared",issued.getPlaintext(),ready,null).statusCode());
                    assertEquals(204,post(client,base+"/api/runtime-control/v1/admissions/prepared",manager,ready,null).statusCode());
                    assertEquals(204,post(client,base+"/api/runtime-control/v1/admissions/prepared",manager,ready,null).statusCode());
                    socket.sendText(JSON.writeValueAsString(Map.of("type","TASK_ADMISSION_READY","dispatchId","30","requestId",prep.requestId())),true).get(5,TimeUnit.SECONDS);
                    var prepared=preparing.get(5,TimeUnit.SECONDS); assertEquals(prep.requestId(),prepared.preparation().requestId());
                    var admission=new DispatchAdmissionService(sql.getMapper(DispatchDao.class),sql.getMapper(AgentDao.class),sql.getMapper(SdlcDao.class),context.getBean(PlatformTransactionManager.class)); admission.setExecutionOwnership(ownership);
                    var expected=sql.getMapper(DispatchDao.class).findById(30L); expected.setManagedAdmission(prepared);
                    var competing=sql.getMapper(DispatchDao.class).findById(30L); competing.setManagedAdmission(prepared);
                    var races=Executors.newFixedThreadPool(2);
                    try {
                        var first=races.submit(()->admission.admit(expected,null,20,"oss://fixture").outcome());
                        var second=races.submit(()->admission.admit(competing,null,20,"oss://fixture").outcome());
                        assertEquals(Set.of(DispatchAdmissionService.Outcome.ADMITTED,DispatchAdmissionService.Outcome.LOST),Set.of(first.get(5,TimeUnit.SECONDS),second.get(5,TimeUnit.SECONDS)));
                    } finally { races.shutdownNow(); }
                    var claim=post(client,base+"/api/runtime-execution/v1/claim",issued.getPlaintext(),new ExecutionHttpController.ClaimRequest(prep.requestId(),prep.fence()),"20"); assertEquals(200,claim.statusCode());
                    var proof=JSON.readTree(claim.body()); var grant=JSON.treeToValue(proof.get("grant"),ExecutionGrant.class);
                    assertNotNull(proof.get("serverTime"));
                    assertEquals(413,post(client,base+"/api/runtime-execution/v1/verify",issued.getPlaintext(),Map.of("padding","x".repeat(17000)),"20").statusCode());
                    assertEquals(413,post(client,base+"/api/runtime-control/v1/admissions/prepared",manager,Map.of("padding","x".repeat(17000)),null).statusCode());
                    assertEquals(401,post(client,base+"/api/runtime-execution/v1/verify",manager,new ExecutionHttpController.GrantRequest(grant),"20").statusCode());
                    assertEquals(200,post(client,base+"/api/runtime-execution/v1/verify",issued.getPlaintext(),new ExecutionHttpController.GrantRequest(grant),"20").statusCode());
                    socket.sendText(JSON.writeValueAsString(Map.of("type","TASK_ACK","dispatchId","30","executionGrant",grant)),true).get(5,TimeUnit.SECONDS);
                    await(()->"ACKED".equals(jdbc.queryForObject("SELECT status FROM dispatch WHERE id=30",String.class)));
                    verifyTerminalProgress(jdbc, context.getBean(SessionRegistry.class).findByExecutorId(20L), router, grant);
                    // Current management state and managed ticket consumption share the original
                    // admission transaction: both Agent and SDLC races leave the ticket unconsumed.
                    jdbc.update("INSERT INTO sdlc(id,tenant_id,name,status) VALUES(8,7,'flow','ENABLED')");
                    jdbc.update("INSERT INTO dispatch(id,tenant_id,source_type,workitem_id,agent_id,executor_id,status,attempt,idempotency_key) VALUES(31,7,'SCHEDULED_TASK_RUN',12,9,20,'PACKAGING',1,'http-management')");
                    var candidate=ownership.prepare(worker,31L,null,1);
                    var candidateBudget=new ExecutionBudget("reservation-management",candidate.instanceRef(),Decimal.of(20),Decimal.of(3),Decimal.of(1),budget.limits(),List.of("/private/task31"),List.of());
                    assertEquals(204,post(client,base+"/api/runtime-control/v1/admissions/prepared",manager,new ExecutionOwnershipService.PreparedAttestation(candidate.requestId(),candidate.fence(),candidate.controlFence(),unit,candidateBudget,new ExecutionOwnershipService.ExecutionScope("reservation-management","/private/task31","operation31")),null).statusCode());
                    var waiting=sql.getMapper(DispatchDao.class).findById(31L); waiting.setManagedAdmission(new ManagedAdmissionCoordinator.Prepared(worker,candidate,sessionIds.get(20L)));
                    var waitingPool=Executors.newSingleThreadExecutor();
                    try {
                        for(String table:List.of("agent","sdlc")) {
                            var admitted=new java.util.concurrent.atomic.AtomicReference<Future<DispatchAdmissionService.Result>>();
                            new org.springframework.transaction.support.TransactionTemplate(context.getBean(PlatformTransactionManager.class)).executeWithoutResult(status->{
                                jdbc.queryForList("SELECT id FROM "+table+" WHERE tenant_id=7 AND id=? FOR UPDATE",table.equals("agent")?9:8);
                                var started=new CountDownLatch(1);
                                admitted.set(waitingPool.submit(()->{started.countDown();return admission.admit(waiting,8L,20,"oss://fixture");}));
                                try { assertTrue(started.await(5,TimeUnit.SECONDS)); assertThrows(TimeoutException.class,()->admitted.get().get(150,TimeUnit.MILLISECONDS)); }
                                catch(InterruptedException interrupted) { throw new RuntimeException(interrupted); }
                                jdbc.update("UPDATE "+table+" SET status=? WHERE id=?",table.equals("agent")?"OFFLINE":"DISABLED",table.equals("agent")?9:8);
                            });
                            assertEquals(DispatchAdmissionService.Outcome.REJECTED,admitted.get().get(5,TimeUnit.SECONDS).outcome());
                            assertNull(jdbc.queryForObject("SELECT execution_epoch FROM dispatch WHERE id=31",Long.class));
                            assertEquals("PREPARED",jdbc.queryForObject("SELECT JSON_UNQUOTE(JSON_EXTRACT(execution_authority,'$.preparation.state')) FROM dispatch WHERE id=31",String.class));
                            jdbc.update("UPDATE "+table+" SET status=? WHERE id=?",table.equals("agent")?"ONLINE":"ENABLED",table.equals("agent")?9:8);
                        }
                    } finally { waitingPool.shutdownNow(); }
                    jdbc.update("UPDATE runtime_instance SET manager_epoch=2,admission_state='CLOSED' WHERE id=10");
                    assertEquals(200,post(client,base+"/api/runtime-execution/v1/renew",issued.getPlaintext(),new ExecutionHttpController.GrantRequest(grant),"20").statusCode());
                    var stopped=new ExecutionOwnershipService.StopReceipt("receipt-A",prep.fence(),unit,"CONFIRMED_STOPPED",false,false,List.of("cli-A"),Instant.now().toString(),scope,true,true,true,"a".repeat(64));
                    assertEquals(409,post(client,base+"/api/runtime-control/v1/executions/stop-receipts",manager,new ExecutionOwnershipService.StopAttestation(prep.controlFence(),stopped),null).statusCode());
                    var currentControl=new ControlFence(Decimal.of(2),Decimal.of(1),Decimal.of(1));
                    assertEquals(204,post(client,base+"/api/runtime-control/v1/executions/stop-receipts",manager,new ExecutionOwnershipService.StopAttestation(currentControl,stopped),null).statusCode());
                    assertTrue(ownership.hasAcceptedStop(7,prep.fence()));
                    verifyStoppedPauseReplay(jdbc, checkpoints, verifier, worker, storage);
                    verifyHistoricalPauseArchive(client, base, jdbc, manager, issued.getPlaintext(), currentControl, prep.fence(), checkpoints);
                    canceledStopReceiptClearsOnlyItsOwnQuarantine(client,base,jdbc,context);
                    assertEquals(403,post(client,base+"/api/runtime-execution/v1/renew",issued.getPlaintext(),new ExecutionHttpController.GrantRequest(grant),"20").statusCode(),"a stopped scope cannot reacquire start authority");
                    jdbc.update("UPDATE dispatch SET is_deleted=1 WHERE id=30");
                    assertTrue(sql.getMapper(DispatchDao.class).listManagedActive(7L,20L,"ACKED",new Date(System.currentTimeMillis()+120000),null,0,10).stream().anyMatch(row->row.getId()==30L));
                    assertNull(sql.getMapper(DispatchDao.class).findManagedById(7L,30L));
                    jdbc.update("UPDATE dispatch SET is_deleted=0 WHERE id=30");
                    // Stop does not suppress an ordinary terminal business receipt, but its
                    // introspection/renew endpoints cannot mint a new action permit.
                    ownership.verifyTerminalReceipt(worker,grant);
                    jdbc.update("UPDATE runtime_instance SET admission_state='OPEN' WHERE id=10");
                    var next=ownership.prepare(worker,30L,null,1);
                    var nextBudget=new ExecutionBudget("reservation-next",next.instanceRef(),Decimal.of(20),Decimal.of(3),Decimal.of(2),budget.limits(),List.of(scope.executionRoot()),List.of());
                    var nextUnit=new ExecutionOwnershipService.WorkerUnit(unit.unitId(),unit.invocationId(),unit.bootId(),unit.processBirthId(),unit.cgroup(),List.of("cli-B"));
                    assertEquals(204,post(client,base+"/api/runtime-control/v1/admissions/prepared",manager,new ExecutionOwnershipService.PreparedAttestation(next.requestId(),next.fence(),next.controlFence(),nextUnit,nextBudget,new ExecutionOwnershipService.ExecutionScope("reservation-next",scope.executionRoot(),scope.operationRef())),null).statusCode());
                    assertEquals(403,post(client,base+"/api/runtime-execution/v1/transfer",issued.getPlaintext(),new ExecutionHttpController.TransferRequest(next.requestId(),next.fence(),"invented"),"20").statusCode());
                    var transferred=post(client,base+"/api/runtime-execution/v1/transfer",issued.getPlaintext(),new ExecutionHttpController.TransferRequest(next.requestId(),next.fence(),"receipt-A"),"20");
                    assertEquals(200,transferred.statusCode());
                    var newGrant=JSON.treeToValue(JSON.readTree(transferred.body()).get("grant"),ExecutionGrant.class);
                    assertEquals(2,newGrant.fence().executionEpoch().value()); assertEquals(1,newGrant.fence().attempt().value());
                    assertEquals(403,post(client,base+"/api/runtime-execution/v1/verify",issued.getPlaintext(),new ExecutionHttpController.GrantRequest(grant),"20").statusCode());
                    assertEquals(200,post(client,base+"/api/runtime-execution/v1/verify",issued.getPlaintext(),new ExecutionHttpController.GrantRequest(newGrant),"20").statusCode());

                    recoveryReasonContract(client,base,issued.getPlaintext(),jdbc,context.getBean(WorkspaceDao.class));

                    // Model an assigned, not-yet-ACKed execution rejected by local capacity.
                    jdbc.update("UPDATE dispatch SET status='DISPATCHED' WHERE id=30");
                    int busyVersion = jdbc.queryForObject("SELECT version FROM dispatch WHERE id=30", Integer.class);
                    var activeSession = context.getBean(SessionRegistry.class).findByExecutorId(20L);
                    String busyFrame = JSON.writeValueAsString(Map.of("type", "TASK_BUSY", "dispatchId", "30", "executionGrant", newGrant));
                    routeAndDrain(router, scheduler, activeSession, busyFrame);
                    assertEquals("DISPATCHED", jdbc.queryForObject("SELECT status FROM dispatch WHERE id=30", String.class));
                    assertEquals(busyVersion, jdbc.queryForObject("SELECT version FROM dispatch WHERE id=30", Integer.class));

                    var busyStop = new ExecutionOwnershipService.StopReceipt("receipt-busy", next.fence(), nextUnit,
                            "CONFIRMED_STOPPED", false, false, List.of("cli-B"), Instant.now().toString(),
                            new ExecutionOwnershipService.ExecutionScope("reservation-next", scope.executionRoot(), scope.operationRef()),
                            true, true, true, "b".repeat(64));
                    assertEquals(204, post(client, base+"/api/runtime-control/v1/executions/stop-receipts", manager,
                            new ExecutionOwnershipService.StopAttestation(currentControl, busyStop), null).statusCode());
                    assertEquals(403, post(client, base+"/api/runtime-execution/v1/verify", issued.getPlaintext(),
                            new ExecutionHttpController.GrantRequest(newGrant), "20").statusCode());
                    routeAndDrain(router, scheduler, activeSession, busyFrame);
                    assertEquals("PENDING", jdbc.queryForObject("SELECT status FROM dispatch WHERE id=30", String.class));
                    assertEquals(1, jdbc.queryForObject("SELECT attempt FROM dispatch WHERE id=30", Integer.class));
                    assertEquals(busyVersion + 1, jdbc.queryForObject("SELECT version FROM dispatch WHERE id=30", Integer.class));
                    routeAndDrain(router, scheduler, activeSession, busyFrame);
                    assertEquals("PENDING", jdbc.queryForObject("SELECT status FROM dispatch WHERE id=30", String.class));
                    assertEquals(busyVersion + 1, jdbc.queryForObject("SELECT version FROM dispatch WHERE id=30", Integer.class));
                    assertEquals(403, post(client, base+"/api/runtime-execution/v1/renew", issued.getPlaintext(),
                            new ExecutionHttpController.GrantRequest(newGrant), "20").statusCode());


                } finally { socket.sendClose(WebSocket.NORMAL_CLOSURE,"done").get(5,TimeUnit.SECONDS); scheduler.shutdown(); }
            }
        }
    }
    private static void canceledStopReceiptClearsOnlyItsOwnQuarantine(HttpClient client,String base,JdbcTemplate jdbc,
            org.springframework.context.ApplicationContext context) throws Exception {
        var credentials=new RuntimeCredentialService(); var state=credentials.exchanged(credentials.create());
        String manager=credentials.issue(state,7,40,7,RuntimeCredentialService.Scope.MANAGER);
        String encrypted=KEYS.encrypt(JSON.writeValueAsString(new RuntimeInstanceService.Credentials(state,"cancel-fixture-exchange")));
        jdbc.update("INSERT INTO runtime_instance(id,workspace_id,installation_id,credential_ref,workspace_authorization,manager_epoch,desired_revision,observed_revision,commit_revision,admission_state,lifecycle_state) VALUES(40,7,'installation-cancel',?,'7',1,1,1,1,'OPEN','READY')",encrypted);
        var issued=new LocalHashTokenService().issue(50);
        jdbc.update("INSERT INTO executor(id,tenant_id,agent_id,name,token_ref,management_mode,runtime_instance_id,worker_generation,desired_state,observed_config_version) VALUES(50,7,9,'cancel-worker',?,'managed',40,3,'READY',1)",issued.getTokenRef());
        jdbc.update("INSERT INTO workitem(id,tenant_id,work_type,title) VALUES(61,7,'TASK','isolated cancel fixture')");
        jdbc.update("INSERT INTO dispatch(id,tenant_id,source_type,workitem_id,agent_id,executor_id,status,attempt,idempotency_key) VALUES(60,7,'WORKITEM',61,9,50,'PACKAGING',1,'http-cancel-fixture')");
        var ownership=context.getBean(ExecutionOwnershipService.class);
        var recovery=context.getBean(DispatchRecoveryService.class);
        var events=context.getBean(com.aliyun.autowonder.workitem.WorkitemControlEventWriter.class);
        var worker=new ExecutionWorkerAuthFilter.WorkerPrincipal(7,50,40,3,issued.getTokenRef());
        var prep=ownership.prepare(worker,60L,null,1);
        var unit=new ExecutionOwnershipService.WorkerUnit("cancel-worker.service","cancel-invocation","cancel-boot","cancel-birth","/instance/cancel-worker",List.of("cancel-cli"));
        var scope=new ExecutionOwnershipService.ExecutionScope("cancel-reservation","/private/cancel-task60","cancel-operation60");
        var budget=new ExecutionBudget(scope.reservationId(),prep.instanceRef(),Decimal.of(50),Decimal.of(3),Decimal.of(1),
                new BudgetLimits(Decimal.of(1),Decimal.of(0),Decimal.of(1),Decimal.of(100),Decimal.of(100),Map.of()),List.of(scope.executionRoot()),List.of());
        assertEquals(204,post(client,base+"/api/runtime-control/v1/admissions/prepared",manager,
                new ExecutionOwnershipService.PreparedAttestation(prep.requestId(),prep.fence(),prep.controlFence(),unit,budget,scope),null).statusCode());
        new org.springframework.transaction.support.TransactionTemplate(context.getBean(PlatformTransactionManager.class)).executeWithoutResult(status->{
            ownership.consumePrepared(worker,prep.requestId(),prep.fence());
            jdbc.update("UPDATE dispatch SET status='DISPATCHED' WHERE id=60");
        });
        assertEquals(200,post(client,base+"/api/runtime-execution/v1/claim",issued.getPlaintext(),
                new ExecutionHttpController.ClaimRequest(prep.requestId(),prep.fence()),"50").statusCode());
        jdbc.update("UPDATE dispatch SET status='CANCELED',error='USER_CANCELED' WHERE id=60");
        jdbc.update("INSERT INTO dispatch_recovery(tenant_id,dispatch_id,cancel_requested,stop_pending,reason) VALUES(7,60,1,1,'USER_CANCELED')");
        jdbc.update("UPDATE runtime_instance SET manager_epoch=2,admission_state='CLOSED' WHERE id=40");
        var receipt=new ExecutionOwnershipService.StopReceipt("receipt-cancel",prep.fence(),unit,"CONFIRMED_STOPPED",false,false,
                List.of("cancel-cli"),Instant.now().toString(),scope,true,true,true,"c".repeat(64));
        var control=new ControlFence(Decimal.of(2),Decimal.of(1),Decimal.of(1));
        String endpoint=base+"/api/runtime-control/v1/executions/stop-receipts";
        assertEquals(401,post(client,endpoint,issued.getPlaintext(),new ExecutionOwnershipService.StopAttestation(control,receipt),null).statusCode());
        assertEquals(409,post(client,endpoint,manager,new ExecutionOwnershipService.StopAttestation(prep.controlFence(),receipt),null).statusCode());
        assertQuarantined(jdbc,ownership);
        var stale=new ExecutionFence(Decimal.of(50),Decimal.of(3),Decimal.of(2),Decimal.of(60),null,Decimal.of(1));
        var unknown=new ExecutionFence(Decimal.of(50),Decimal.of(3),Decimal.of(1),Decimal.of(999999),null,Decimal.of(1));
        for(var fence:List.of(stale,unknown)) {
            var invalid=new ExecutionOwnershipService.StopReceipt("receipt-cancel",fence,unit,"CONFIRMED_STOPPED",false,false,
                    List.of("cancel-cli"),receipt.observedAt(),scope,true,true,true,"c".repeat(64));
            assertEquals(fence==stale?403:409,post(client,endpoint,manager,new ExecutionOwnershipService.StopAttestation(control,invalid),null).statusCode());
            assertQuarantined(jdbc,ownership);
        }
        var incomplete=new ExecutionOwnershipService.StopReceipt("receipt-cancel",prep.fence(),unit,"CONFIRMED_STOPPED",false,false,
                List.of("cancel-cli"),receipt.observedAt(),scope,true,true,false,"c".repeat(64));
        assertEquals(400,post(client,endpoint,manager,new ExecutionOwnershipService.StopAttestation(control,incomplete),null).statusCode());
        assertQuarantined(jdbc,ownership);
        verify(recovery,never()).onStopped(7,50,60);
        doThrow(new IllegalStateException("isolated recovery failure")).doCallRealMethod()
                .when(recovery).onStopped(7L,50L,60L);
        assertEquals(409,post(client,endpoint,manager,new ExecutionOwnershipService.StopAttestation(control,receipt),null).statusCode(),
                "a committed receipt does not guarantee HTTP 204 when synchronous recovery fails");
        assertTrue(ownership.hasAcceptedStop(7,prep.fence()),"recovery failure must not roll back the accepted receipt");
        var afterFailure=new JdbcTemplate(db);
        String committedAfterFailure=afterFailure.queryForObject("SELECT execution_authority FROM dispatch WHERE id=60",String.class);
        assertEquals(receipt,JSON.treeToValue(JSON.readTree(committedAfterFailure).get("stopReceipt"),ExecutionOwnershipService.StopReceipt.class));
        assertEquals(1,afterFailure.queryForObject("SELECT stop_pending FROM dispatch_recovery WHERE dispatch_id=60",Integer.class));
        assertEquals("CANCELED",afterFailure.queryForObject("SELECT status FROM dispatch WHERE id=60",String.class));
        assertEquals(1,afterFailure.queryForObject("SELECT cancel_requested FROM dispatch_recovery WHERE dispatch_id=60",Integer.class));
        verify(recovery,times(1)).onStopped(7,50,60);
        verify(events,never()).recordExecution(eq(7L),eq(61L),any());
        assertEquals(204,post(client,endpoint,manager,new ExecutionOwnershipService.StopAttestation(control,receipt),null).statusCode());
        assertEquals(committedAfterFailure,jdbc.queryForObject("SELECT execution_authority FROM dispatch WHERE id=60",String.class));
        verify(recovery,times(2)).onStopped(7,50,60);
        assertTrue(ownership.hasAcceptedStop(7,prep.fence()),"legal receipt must remain committed after real recovery retry");
        var authority=jdbc.queryForObject("SELECT execution_authority FROM dispatch WHERE id=60",String.class);
        assertEquals(receipt,JSON.treeToValue(JSON.readTree(authority).get("stopReceipt"),ExecutionOwnershipService.StopReceipt.class));
        assertEquals(0,jdbc.queryForObject("SELECT stop_pending FROM dispatch_recovery WHERE dispatch_id=60",Integer.class),
                "accepted legal HTTP receipt must immediately clear cancel quarantine");
        assertEquals("CANCELED",jdbc.queryForObject("SELECT status FROM dispatch WHERE id=60",String.class));
        assertEquals(1,jdbc.queryForObject("SELECT cancel_requested FROM dispatch_recovery WHERE dispatch_id=60",Integer.class));
        verify(events,times(1)).recordExecution(eq(7L),eq(61L),any());
        int version=jdbc.queryForObject("SELECT version FROM dispatch WHERE id=60",Integer.class);
        doAnswer(invocation->{
            assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive(),
                    "HTTP callback must not inherit an ambient ownership transaction");
            // A fresh connection must see the exact receipt before recovery acquires its subject locks.
            var committed=JSON.readTree(new JdbcTemplate(db).queryForObject("SELECT execution_authority FROM dispatch WHERE id=60",String.class));
            assertEquals(receipt,JSON.treeToValue(committed.get("stopReceipt"),ExecutionOwnershipService.StopReceipt.class));
            return invocation.callRealMethod();
        }).when(recovery).onStopped(7,50,60);
        assertEquals(204,post(client,endpoint,manager,new ExecutionOwnershipService.StopAttestation(control,receipt),null).statusCode());
        assertEquals(authority,jdbc.queryForObject("SELECT execution_authority FROM dispatch WHERE id=60",String.class));
        assertEquals(version,jdbc.queryForObject("SELECT version FROM dispatch WHERE id=60",Integer.class));
        assertEquals(0,jdbc.queryForObject("SELECT stop_pending FROM dispatch_recovery WHERE dispatch_id=60",Integer.class));
        verify(events,times(1)).recordExecution(eq(7L),eq(61L),any());
        verify(recovery,times(3)).onStopped(7,50,60);
        jdbc.update("UPDATE dispatch SET execution_epoch=2,execution_authority=JSON_REMOVE(execution_authority,'$.stopReceipt') WHERE id=60");
        jdbc.update("UPDATE dispatch_recovery SET stop_pending=1 WHERE dispatch_id=60");
        assertEquals(403,post(client,endpoint,manager,new ExecutionOwnershipService.StopAttestation(control,receipt),null).statusCode());
        assertQuarantined(jdbc,ownership);
        verify(recovery,times(3)).onStopped(7,50,60);
        verify(events,times(1)).recordExecution(eq(7L),eq(61L),any());
        verifyNoInteractions(context.getBean(DispatchControlTransport.class));
    }
    private static void assertQuarantined(JdbcTemplate jdbc,ExecutionOwnershipService ownership) {
        assertEquals(1,jdbc.queryForObject("SELECT stop_pending FROM dispatch_recovery WHERE dispatch_id=60",Integer.class));
        assertEquals("CANCELED",jdbc.queryForObject("SELECT status FROM dispatch WHERE id=60",String.class));
        assertFalse(ownership.hasAcceptedStop(7,60L,null));
    }

    private static void routeAndDrain(InboundFrameRouter router, InboundFrameScheduler scheduler,
            ExecutorSession session, String frame) throws Exception {
        var drained = new CountDownLatch(1);
        router.route(session, frame);
        scheduler.dispatch(session, 30L, "TASK_ACK", drained::countDown);
        assertTrue(drained.await(5, TimeUnit.SECONDS), "production owner queue must drain");
    }

    private static void recoveryReasonContract(HttpClient client,String base,String token,JdbcTemplate jdbc,WorkspaceDao workspaces) throws Exception {
        String endpoint=base+"/api/runtime-execution/v1/recovery/prepare";
        var body=new ExecutionHttpController.RecoveryRequest(Decimal.of(30),Decimal.of(1));
        String status=jdbc.queryForObject("SELECT status FROM dispatch WHERE id=30",String.class),authority=jdbc.queryForObject("SELECT execution_authority FROM dispatch WHERE id=30",String.class);
        assertEquals(200,post(client,endpoint,token,body,"20").statusCode());
        jdbc.update("UPDATE runtime_instance SET admission_state='CLOSED' WHERE id=10");
        var closed=post(client,endpoint,token,body,"20");assertEquals(409,closed.statusCode());assertFalse(closed.body().contains("RECOVERY_CLAIM_REJECTED"));
        jdbc.update("UPDATE runtime_instance SET admission_state='OPEN' WHERE id=10");assertEquals(200,post(client,endpoint,token,body,"20").statusCode());
        jdbc.update("UPDATE executor SET config_version=2 WHERE id=20");var staleConfig=post(client,endpoint,token,body,"20");assertEquals(409,staleConfig.statusCode());assertFalse(staleConfig.body().contains("RECOVERY_CLAIM_REJECTED"));jdbc.update("UPDATE executor SET config_version=1 WHERE id=20");
        jdbc.update("UPDATE dispatch SET execution_authority=JSON_REMOVE(execution_authority,'$.preparation') WHERE id=30");
        var missingStop=post(client,endpoint,token,body,"20");assertEquals(403,missingStop.statusCode());assertFalse(missingStop.body().contains("RECOVERY_CLAIM_REJECTED"));jdbc.update("UPDATE dispatch SET execution_authority=? WHERE id=30",authority);
        for(String terminal:List.of("SUCCEEDED","FAILED","TIMEOUT","CANCELED")) {
            jdbc.update("UPDATE dispatch SET status=? WHERE id=30",terminal);assertRecoveryRejected(post(client,endpoint,token,body,"20"));
        }
        when(workspaces.countUsable(7L)).thenReturn(0L);var authDenied=post(client,endpoint,token,body,"20");assertEquals(403,authDenied.statusCode());assertFalse(authDenied.body().contains("RECOVERY_CLAIM_REJECTED"));when(workspaces.countUsable(7L)).thenReturn(1L);
        jdbc.update("UPDATE dispatch SET status=?,is_deleted=1 WHERE id=30",status);assertRecoveryRejected(post(client,endpoint,token,body,"20"));jdbc.update("UPDATE dispatch SET is_deleted=0 WHERE id=30");
        jdbc.update("UPDATE dispatch SET executor_id=21 WHERE id=30");assertRecoveryRejected(post(client,endpoint,token,body,"20"));jdbc.update("UPDATE dispatch SET executor_id=20,attempt=2 WHERE id=30");assertRecoveryRejected(post(client,endpoint,token,body,"20"));jdbc.update("UPDATE dispatch SET attempt=1 WHERE id=30");
        jdbc.update("INSERT INTO dispatch_recovery(tenant_id,dispatch_id,cancel_requested) VALUES(7,30,1)");assertRecoveryRejected(post(client,endpoint,token,body,"20"));jdbc.update("DELETE FROM dispatch_recovery WHERE tenant_id=7 AND dispatch_id=30");
        jdbc.update("INSERT INTO dispatch_workflow_snapshot(dispatch_id,tenant_id,workitem_id,delivery_round_id,snapshot_json,snapshot_sha256,fenced_by_restart_key) VALUES(30,7,11,1,'{}',?,'original-claim-fenced')","a".repeat(64));assertRecoveryRejected(post(client,endpoint,token,body,"20"));jdbc.update("DELETE FROM dispatch_workflow_snapshot WHERE dispatch_id=30");
        assertEquals(200,post(client,endpoint,token,body,"20").statusCode());assertEquals(authority,jdbc.queryForObject("SELECT execution_authority FROM dispatch WHERE id=30",String.class));assertEquals(1,jdbc.queryForObject("SELECT attempt FROM dispatch WHERE id=30",Integer.class));
        var unknown=post(client,endpoint,token,new ExecutionHttpController.RecoveryRequest(Decimal.of(999999),Decimal.of(1)),"20");assertFalse(unknown.body().contains("RECOVERY_CLAIM_REJECTED"));
    }
    private static void assertRecoveryRejected(HttpResponse<String> response) throws Exception {
        assertEquals(409,response.statusCode());assertEquals("RECOVERY_CLAIM_REJECTED",JSON.readTree(response.body()).path("reasonCode").asText());assertTrue(response.headers().firstValue("Cache-Control").orElse("").contains("no-store"));
    }
    private static HttpResponse<String> post(HttpClient client,String url,String token,Object body,String executor) throws Exception {
        var request=HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10)).header("Authorization","Bearer "+token).header("Content-Type","application/json");
        if(executor!=null) request.header("X-Executor-Id",executor);
        return client.send(request.POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body))).build(),HttpResponse.BodyHandlers.ofString());
    }
    private static void await(java.util.function.BooleanSupplier condition) throws Exception {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5); while(!condition.getAsBoolean() && System.nanoTime()<deadline) Thread.sleep(20); assertTrue(condition.getAsBoolean());
    }
}
