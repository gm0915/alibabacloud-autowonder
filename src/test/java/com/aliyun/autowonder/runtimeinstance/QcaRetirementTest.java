package com.aliyun.autowonder.runtimeinstance;

import com.aliyun.autowonder.executor.*;
import com.aliyun.autowonder.executor.ExecutorService;
import com.aliyun.autowonder.executor.dto.CreateExecutorRequest;
import com.aliyun.autowonder.executor.dto.UpdateExecutorLaunchConfigRequest;
import com.aliyun.autowonder.security.crypto.SecretCrypto;
import com.aliyun.autowonder.websocket.*;
import com.aliyun.autowonder.common.error.BizException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qoder.cloudagents.ManagedClient;
import com.qoder.cloudagents.auth.AuthMode;
import com.qoder.cloudagents.core.http.*;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.*;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.aliyun.autowonder.runtimeinstance.ManagedProtocol.*;

/** Real service/proxy and SQL ordering, mock SDK transport only; no cloud authority or execution claims. */
class QcaRetirementTest {
    final ObjectMapper json = new ObjectMapper();
    JdbcTemplate jdbc;
    ExecutorDao bindings;
    RuntimeInstanceDao instances;
    RuntimeInstanceOperationDao operations;
    ProviderBindingPolicy policy;
    RuntimeWorkerLifecycleService lifecycle;
    ExecutorService executor;
    ManagedExecutorDeletion deletion;
    QcaBindingService qca;
    ExecutorLaunchConfigService launchConfigs;
    ExecutorLaunchOptionsService launchOptions;
    RuntimeInstanceDO runtime;
    final AtomicInteger sdkReads = new AtomicInteger(), sdkWrites = new AtomicInteger();
    CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
    boolean pause, failCleanup, borrowed, legacy;
    Runnable beforeWrite = () -> {};
    final List<String> touched = new CopyOnWriteArrayList<>();
    static final String AUTHORITY = "offline-fixture-authority", REF = "enc:v1:offline-fixture";

    static void await(CountDownLatch latch) {
        try { assertTrue(latch.await(10, TimeUnit.SECONDS), "latch timeout"); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new AssertionError(e); }
    }
    @SuppressWarnings("unchecked") <T> T transactional(T target) {
        var proxy = new ProxyFactory(target); proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(new DataSourceTransactionManager(jdbc.getDataSource()), new AnnotationTransactionAttributeSource()));
        return (T) proxy.getProxy();
    }
    @BeforeEach void setup() throws Exception {
        var ds = new JdbcDataSource(); ds.setURL("jdbc:h2:mem:retire" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=5000");
        jdbc = spy(new JdbcTemplate(ds));
        jdbc.execute("CREATE TABLE runtime_lock(id BIGINT PRIMARY KEY)"); jdbc.update("INSERT INTO runtime_lock VALUES(10)");
        jdbc.execute("CREATE TABLE executor(id BIGINT PRIMARY KEY,tenant_id BIGINT,agent_id BIGINT,runtime_instance_id BIGINT,management_mode VARCHAR(16),provider_id VARCHAR(128),provider_identity TEXT,desired_state VARCHAR(32),worker_generation BIGINT,config_version INT,is_deleted INT,launch_config TEXT,provider_credential_ref TEXT,runtime_binding_request_id VARCHAR(128),runtime_binding_request_sha256 VARCHAR(64))");
        jdbc.execute("CREATE TABLE qca_binding_provision(tenant_id BIGINT NOT NULL,runtime_instance_id BIGINT NOT NULL,request_id VARCHAR(128) NOT NULL,request_sha256 VARCHAR(64) NOT NULL,authority_ref VARCHAR(128) NOT NULL,credential_ref TEXT NOT NULL,stage VARCHAR(32) NOT NULL,claim_owner VARCHAR(36),claim_until BIGINT NOT NULL DEFAULT 0,PRIMARY KEY(tenant_id,runtime_instance_id,request_id))");
        var identity = new ProviderBindingPolicy.ProviderConfig("qca", AUTHORITY, new EnvironmentRef("remote", QcaBindingService.bindingRef(AUTHORITY), List.of("task")), "v1");
        jdbc.update("INSERT INTO executor VALUES(20,1,8,10,'managed','qca',?,'STOPPED',1,1,0,?,?, 'request',?)", json.writeValueAsString(identity), "{\"memoryMode\":\"platform\",\"workspaceRoot\":\"/owned/root\"}", REF, "a".repeat(64));
        jdbc.update("INSERT INTO qca_binding_provision(tenant_id,runtime_instance_id,request_id,request_sha256,authority_ref,credential_ref,stage) VALUES(1,10,'request',?,?,?,'COMPLETE')", "a".repeat(64), AUTHORITY, REF);
        bindings = mock(ExecutorDao.class); instances = mock(RuntimeInstanceDao.class); operations = mock(RuntimeInstanceOperationDao.class);
        when(bindings.findById(20L)).thenAnswer(i -> binding()); when(bindings.findManagedById(1L,20L)).thenAnswer(i -> binding());
        when(bindings.softDelete(anyLong(),anyLong(),anyLong())).thenAnswer(i -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            return jdbc.update("UPDATE executor SET is_deleted=1 WHERE id=20 AND is_deleted=0");
        });
        runtime = new RuntimeInstanceDO(); runtime.setId(10L); runtime.setTenantId(1L); runtime.setInstallationId("install");
        runtime.setWorkspaceAuthorization("1"); runtime.setManagerEpoch(1L); runtime.setDesiredRevision(3L); runtime.setCommitRevision(2L);
        runtime.setAdmissionState("CLOSED"); runtime.setLifecycleState("STOPPED"); runtime.setObservedRelease("r1");
        when(instances.findById(1L,10L)).thenReturn(runtime);
        when(instances.lockById(1L,10L)).thenAnswer(i -> {
            // Same instance->binding order as production, using a real row lock held by the Spring proxy.
            jdbc.queryForList("SELECT id FROM runtime_lock WHERE id=10 FOR UPDATE"); return runtime;
        });
        when(instances.updateState(any(),anyLong(),anyLong())).thenReturn(1);
        when(instances.compareAndSetActiveOperation(eq(1L),eq(10L),eq(1L),isNull(),anyLong())).thenAnswer(i -> { runtime.setActiveOperationId(i.getArgument(4)); return 1; });
        String digest = "a".repeat(64);
        var source = new WorkerSnapshot(Decimal.of(20), Decimal.of(1), "autowonder-install-worker-20-1.service", "source-birth", "/owned/root", Decimal.of(1), "STOPPED", List.of(), List.of(), "install");
        var boot = new BootRecord(Decimal.of(2),digest,null,null,"CLOSED");
        var config = ManagedBindingConfiguration.of(binding());
        ManagedWorkerObservation.roots(runtime,List.of(new RuntimeReadinessVerifier.AppliedWorker(source,config.configVersion(),config.configRef(),config.configSha256())));
        var stop = new RuntimeInstanceOperationDO(); stop.setId(2L); stop.setTenantId(1L); stop.setRuntimeInstanceId(10L); stop.setRequestId("accepted-stop"); stop.setTargetDigest(digest); stop.setOperationType("STOP"); stop.setPhase("COMMITTED"); stop.setReceipt(json.writeValueAsString(new RuntimeInstanceOperationService.StopProof("accepted-stop",Decimal.of(1),digest,boot,List.of(new RuntimeInstanceOperationService.ClosedWorker(source,true,true,true)))));
        stop.setFrozenInventory(json.writeValueAsString(Map.of("bindings",List.of(Map.of("executorId","20","desiredState","RUNNING")),"deployments",List.of(Map.of("executorId","20","workerGeneration","1")))));
        when(operations.findLatestCommittedStop(1L,10L)).thenReturn(stop);
        var releases = mock(RuntimeReleaseController.class);
        var manifest = new RuntimeReleaseController.SignedManifest(1,"r1","linux","arm64","https://invalid.example/r1",digest,"runtime",1,"fixture",List.of(),"signed-fixture");
        var upgrade = new RuntimeInstanceOperationDO(); upgrade.setId(1L); upgrade.setTargetDigest(digest); upgrade.setTargetRelease("r1");
        upgrade.setReceipt(json.writeValueAsString(Map.of("receipt",Map.of("actualBootRecord",boot)))); upgrade.setFrozenInventory(json.writeValueAsString(Map.of("manifest",manifest)));
        when(operations.findLatestCommittedUpgrade(1L,10L)).thenReturn(upgrade);
        when(releases.validateRepairManifest(any(),eq("r1"),eq(digest),eq("linux"),eq("arm64"))).thenReturn(manifest);
        doAnswer(i -> { ((RuntimeInstanceOperationDO)i.getArgument(0)).setId(3L); return null; }).when(operations).insert(any());
        var keys = mock(SecretCrypto.class);
        when(keys.encrypt(anyString())).thenReturn(REF);
        when(keys.decrypt(REF)).thenAnswer(i -> {
            var secret = json.createObjectNode().put("tenantId",1).put("runtimeInstanceId",10).put("authorityRef",AUTHORITY).put("pat","NON_CREDENTIAL_SENTINEL");
            if (borrowed) {
                secret.put("selectedEnvironmentId","borrowed-env");
                secret.putArray("selectedVaultIds").add("borrowed-vault");
            }
            if (legacy) secret.put("agentId","legacy-agent").put("environmentId","borrowed-env");
            return secret.toString();
        });
        var transport = mock(HttpTransport.class);
        when(transport.execute(any())).thenAnswer(i -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive(), "SDK must run outside SQL transaction");
            HttpRequest request = i.getArgument(0); String path = request.uri().getPath(); String response;
            if (path.endsWith("/search")) {
                sdkReads.incrementAndGet();
                if (path.endsWith("/sessions/search") && pause) { entered.countDown(); await(release); }
                String key = QcaBindingService.bindingKey(AUTHORITY);
                String data = path.endsWith("/sessions/search") ? "{\"id\":\"session\",\"metadata\":{\"source\":\"autowonder\",\"binding_key\":\"" + key + "\"}}" :
                    path.endsWith("/environments/search") && borrowed ? "{\"id\":\"borrowed-env\",\"metadata\":{\"source\":\"autowonder\",\"binding_key\":\"" + key + "\"}}" :
                    path.endsWith("/vaults/search") && borrowed ? "{\"id\":\"borrowed-vault\",\"metadata\":{\"source\":\"autowonder\",\"binding_key\":\"" + key + "\"}}" : "";
                response = "{\"data\":[" + data + "],\"has_more\":false}";
            } else if (request.method().equals("GET")) {
                String id=path.substring(path.lastIndexOf('/')+1);
                response = "{\"id\":\"" + id + "\",\"archived_at\":\"2026-11-16\",\"metadata\":{\"source\":\"autowonder\",\"request_key\":\"" + ManagedBindingConfiguration.sha256("1:10:request") + "\",\"payload_key\":\"" + "a".repeat(64) + "\"}}";
                touched.add(path);
            } else {
                beforeWrite.run(); sdkWrites.incrementAndGet();
                touched.add(path);
                if (failCleanup) throw new IllegalStateException("mock partial SDK failure");
                response = "{\"deleted\":true}";
            }
            return CompletableFuture.completedFuture(new HttpResponse(200,Map.of("Content-Type",List.of("application/json")),new java.io.ByteArrayInputStream(response.getBytes(StandardCharsets.UTF_8))));
        });
        qca = new QcaBindingService(jdbc,keys,(pat,url) -> ManagedClient.builder().authMode(AuthMode.PAT).pat(pat).baseUrl(url).transport(transport).build());
        var gate = new ManagedCompatibilityGate(true,()->true,Set.of("v1"));
        var rawPolicy = new ProviderBindingPolicy(bindings,instances,gate,jdbc,null);
        var field = ProviderBindingPolicy.class.getDeclaredField("retirementOperations"); field.setAccessible(true); field.set(rawPolicy,operations);
        policy = transactional(rawPolicy);
        var presence = mock(PresenceManager.class);
        var control = new RuntimeInstanceService(instances,bindings,null,keys,null,gate,presence,releases);
        lifecycle = transactional(new RuntimeWorkerLifecycleService(instances,bindings,operations,control,releases,jdbc,mock(ExecutorRegistry.class),presence));
        executor = transactional(new ExecutorService(bindings,null,null,null,null,null)); executor.setProviderBindings(policy);
        deletion = new ManagedExecutorDeletion(bindings,policy,executor); deletion.setQcaBindings(qca);
        launchOptions = mock(ExecutorLaunchOptionsService.class);
        var rawLaunchConfigs = new ExecutorLaunchConfigService(bindings,launchOptions);
        rawLaunchConfigs.configureManagedUpdates(instances,jdbc,gate);
        rawLaunchConfigs.configureManagedControl(control,operations);
        launchConfigs = transactional(rawLaunchConfigs);
        when(bindings.updateLaunchConfig(eq(20L),eq(1L),anyString(),anyInt(),eq(1L))).thenAnswer(i -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            return jdbc.update("UPDATE executor SET launch_config=?,config_version=config_version+1 WHERE id=20 AND config_version=?",i.getArgument(2,String.class),i.getArgument(3,Integer.class));
        });
    }
    ExecutorDO binding() {
        var row = jdbc.queryForMap("SELECT * FROM executor WHERE id=20");
        var b = new ExecutorDO(); b.setId(20L); b.setName("cloud"); b.setTenantId(1L); b.setAgentId(8L); b.setRuntimeInstanceId(10L);
        b.setManagementMode(row.get("management_mode").toString()); b.setProviderId(row.get("provider_id").toString()); b.setDesiredState(row.get("desired_state").toString());
        b.setClientKind("qca".equals(b.getProviderId()) ? "QODER_CLOUD_AGENT" : "QODER_CLI");
        b.setWorkerGeneration(((Number)row.get("worker_generation")).longValue()); b.setConfigVersion(((Number)row.get("config_version")).intValue()); b.setIsDeleted(((Number)row.get("is_deleted")).intValue());
        b.setProviderIdentity(row.get("provider_identity").toString()); b.setLaunchConfig(row.get("launch_config").toString()); return b;
    }
    String stage() { return jdbc.queryForObject("SELECT stage FROM qca_binding_provision",String.class); }

    @Test void modelAndConcurrencyUpdateKeepsAuthorityAndPublishesANewDesiredRevision() {
        var before = binding();
        var request = new UpdateExecutorLaunchConfigRequest(); request.setVersion(1);
        request.setModel("dfmodel"); request.setMaxConcurrentDispatches(7);
        var saved = launchConfigs.updateConfig(20,1,request,1);
        assertEquals("dfmodel", saved.getModel()); assertEquals(7,saved.getMaxConcurrentDispatches()); assertEquals(2,saved.getVersion());
        var after = binding();
        assertEquals(before.getProviderIdentity(),after.getProviderIdentity());
        assertEquals(before.getWorkerGeneration(),after.getWorkerGeneration());
        assertEquals(before.getDesiredState(),after.getDesiredState());
        assertEquals("/owned/root",ExecutorLaunchConfigService.parse(after.getLaunchConfig()).workspaceRoot);
        assertEquals("platform",saved.getMemoryMode());
        assertEquals(REF,jdbc.queryForObject("SELECT provider_credential_ref FROM executor",String.class));
        assertEquals("COMPLETE",stage()); assertEquals(4,runtime.getDesiredRevision()); assertEquals("CLOSED",runtime.getAdmissionState());
        assertNotNull(qca.credentialsForBinding(after,ProviderBindingPolicy.identity(after)));
        assertEquals(0,sdkReads.get()); assertEquals(0,sdkWrites.get());
        assertThrows(BizException.class,()->launchConfigs.updateConfig(20,1,request,1));
        assertEquals(2,binding().getConfigVersion()); assertEquals(4,runtime.getDesiredRevision());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"RETIRING", "FINALIZED", "NEW", "MISSING"})
    void modelAndConcurrencyUpdatesRejectInactiveQca(String targetStage) {
        if ("MISSING".equals(targetStage)) jdbc.update("DELETE FROM qca_binding_provision");
        else jdbc.update("UPDATE qca_binding_provision SET stage=?",targetStage);
        var before = jdbc.queryForMap("SELECT * FROM executor");
        var request = new UpdateExecutorLaunchConfigRequest(); request.setVersion(1); request.setModel("dfmodel"); request.setMaxConcurrentDispatches(7);
        assertEquals("runtime.qca.recovery_required", assertThrows(BizException.class,()->launchConfigs.updateConfig(20,1,request,1)).getMessageKey());
        assertEquals(before,jdbc.queryForMap("SELECT * FROM executor")); assertEquals(3,runtime.getDesiredRevision());
        assertEquals(0,sdkReads.get()); assertEquals(0,sdkWrites.get());
    }
    UpdateExecutorLaunchConfigRequest disabledPolicy() {
        var request = new UpdateExecutorLaunchConfigRequest(); request.setVersion(1);
        var value = new ModelUpgradePolicy(); value.setEnabled(false); value.setLevels(List.of());
        request.setModelUpgradePolicy(value); return request;
    }
    List<String> lockQueries() {
        return mockingDetails(jdbc).getInvocations().stream()
                .filter(i -> i.getMethod().getName().equals("queryForList"))
                .map(i -> i.getArgument(0).toString()).toList();
    }
    void assertCurrentReadAfterRootAndBindingLocks() {
        var queries = lockQueries();
        int root = -1, binding = -1, provision = -1;
        for (int n = 0; n < queries.size(); n++) {
            String sql = queries.get(n);
            if (sql.contains("runtime_lock") && sql.endsWith("FOR UPDATE")) root = n;
            if (sql.startsWith("SELECT id FROM executor") && sql.endsWith("FOR UPDATE")) binding = n;
            if (sql.startsWith("SELECT p.stage") && sql.endsWith("FOR UPDATE")) provision = n;
        }
        assertTrue(root >= 0 && binding > root && provision > binding,
                "current provision read must follow root->binding locks: " + queries);
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"RETIRING", "FINALIZED", "NEW", "MISSING"})
    void policyOnlyUpdateRejectsInactiveQcaWithoutChangingAuthority(String targetStage) {
        var token = policy.beginQcaRetirement(new ProviderBindingPolicy.BindingId(1,20));
        if ("MISSING".equals(targetStage)) jdbc.update("DELETE FROM qca_binding_provision");
        else jdbc.update("UPDATE qca_binding_provision SET stage=?,claim_until=0",targetStage);
        var originalBinding = jdbc.queryForMap("SELECT * FROM executor");
        var originalProvision = jdbc.queryForList("SELECT * FROM qca_binding_provision");
        long revision = runtime.getDesiredRevision(); String admission = runtime.getAdmissionState();
        clearInvocations(jdbc,instances,bindings);
        BizException rejected = null;
        try { launchConfigs.updateModelUpgradePolicy(20,1,disabledPolicy(),1); }
        catch (BizException error) { rejected = error; }
        BizException outcome = rejected;
        assertAll(
                () -> assertNotNull(outcome,"inactive QCA policy write must fail closed"),
                () -> { if (outcome != null) assertEquals("runtime.qca.recovery_required",outcome.getMessageKey()); },
                () -> assertEquals(originalBinding,jdbc.queryForMap("SELECT * FROM executor"),"launch/configVersion/identity/generation must not change"),
                () -> assertEquals(originalProvision,jdbc.queryForList("SELECT * FROM qca_binding_provision"),"stage and owner pin must not change"),
                () -> assertEquals(revision,runtime.getDesiredRevision(),"desired revision must not change"),
                () -> assertEquals(admission,runtime.getAdmissionState()),
                () -> verify(bindings,never()).updateLaunchConfig(anyLong(),anyLong(),anyString(),anyInt(),anyLong()),
                () -> verify(instances,never()).updateState(any(),anyLong(),anyLong()),
                () -> verifyNoInteractions(launchOptions),
                () -> assertEquals(0,sdkReads.get()), () -> assertEquals(0,sdkWrites.get()));
        if (!"MISSING".equals(targetStage)) assertEquals(token.owner(),jdbc.queryForObject("SELECT claim_owner FROM qca_binding_provision",String.class));
        assertCurrentReadAfterRootAndBindingLocks();
    }
    @Test void completeQcaPolicyOnlyUpdatePreservesIdentityAndUsesCurrentRead() throws Exception {
        var original = jdbc.queryForMap("SELECT * FROM executor");
        clearInvocations(jdbc);
        assertEquals(2,launchConfigs.updateModelUpgradePolicy(20,1,disabledPolicy(),1).getVersion());
        var saved = jdbc.queryForMap("SELECT * FROM executor");
        var before = json.readTree(original.get("launch_config").toString());
        var after = (com.fasterxml.jackson.databind.node.ObjectNode)json.readTree(saved.get("launch_config").toString());
        assertFalse(after.remove("modelUpgradePolicy").path("enabled").asBoolean()); assertEquals(before,after);
        saved.remove("launch_config"); original.remove("launch_config");
        assertEquals(2,((Number)saved.remove("config_version")).intValue()); original.remove("config_version");
        assertEquals(original,saved); assertEquals(4,runtime.getDesiredRevision()); assertEquals("COMPLETE",stage());
        assertCurrentReadAfterRootAndBindingLocks();
        assertEquals(0,sdkReads.get()); assertEquals(0,sdkWrites.get()); verifyNoInteractions(launchOptions);
    }
    @Test void restartUsesCurrentReadButPresentationDoesNotLock() {
        clearInvocations(jdbc);
        assertTrue(lifecycle.available(binding()));
        assertTrue(lockQueries().stream().anyMatch(sql -> sql.startsWith("SELECT p.stage") && !sql.endsWith("FOR UPDATE")));
        assertTrue(lockQueries().stream().noneMatch(sql -> sql.endsWith("FOR UPDATE")));
        clearInvocations(jdbc);
        lifecycle.restart(binding(),1,"WHEN_IDLE","current-read-restart");
        assertCurrentReadAfterRootAndBindingLocks();
        assertEquals(0,sdkReads.get()); assertEquals(0,sdkWrites.get());
    }
    @Test void nonQcaPolicyOnlyUpdateKeepsExistingWritePath() throws Exception {
        var identity = new ProviderBindingPolicy.ProviderConfig("qoder","local",new EnvironmentRef("local","local",List.of("task","conversation")),"v1");
        jdbc.update("UPDATE executor SET provider_id='qoder',provider_identity=?",json.writeValueAsString(identity));
        jdbc.update("DELETE FROM qca_binding_provision"); clearInvocations(jdbc);
        assertEquals(2,launchConfigs.updateModelUpgradePolicy(20,1,disabledPolicy(),1).getVersion());
        assertEquals(2,binding().getConfigVersion()); assertEquals(4,runtime.getDesiredRevision());
        assertTrue(lockQueries().stream().noneMatch(sql -> sql.startsWith("SELECT p.stage")));
        assertEquals(0,sdkReads.get()); assertEquals(0,sdkWrites.get()); verifyNoInteractions(launchOptions);
    }
    @Test void deletionFirstPinsRestartCredentialsProvisionAndConcurrentDelete() throws Exception {
        pause = true;
        try (var pool = Executors.newSingleThreadExecutor()) {
            var deleting = pool.submit(() -> retireExplicitly()); await(entered);
            try {
                assertThrows(RuntimeException.class, () -> lifecycle.restart(binding(),1,"WHEN_IDLE","racing-restart"));
                assertFalse(lifecycle.available(binding()));
                assertThrows(SecurityException.class, () -> qca.credentialsForBinding(binding(),ProviderBindingPolicy.identity(binding())));
                jdbc.update("UPDATE qca_binding_provision SET claim_until=0");
                var request = new CreateExecutorRequest(); request.setName("cloud"); request.setClientKind("QODER_CLOUD_AGENT");
                assertTrue(new QcaSchemaCapability().detect(jdbc.getDataSource()));
                assertEquals("runtime.qca.request_changed", assertThrows(BizException.class, () -> qca.provision(1,10,8,"request",request,"NON_CREDENTIAL_SENTINEL",null,null,null)).getMessageKey());
                assertThrows(BizException.class, () -> retireExplicitly());
                assertEquals("RETIRING",stage()); assertEquals(0,binding().getIsDeleted()); assertEquals(1,sdkReads.get());
            } finally { release.countDown(); }
            deleting.get(10,TimeUnit.SECONDS);
        }
        assertEquals("RETIRED",stage()); assertEquals(1,binding().getIsDeleted()); assertEquals(1,sdkWrites.get());
        verify(operations,never()).insert(any()); verify(bindings).softDelete(20L,1L,1L);
    }
    @Test void restartFirstRejectsRetirementBeforeSdk() {
        lifecycle.restart(binding(),1,"WHEN_IDLE","restart-first");
        assertThrows(BizException.class, () -> retireExplicitly());
        assertEquals("COMPLETE",stage()); assertEquals(0,sdkReads.get()); assertEquals(0,sdkWrites.get());
    }
    @Test void partialSdkFailureRetainsNonExpiringPin() {
        failCleanup = true;
        assertThrows(BizException.class, () -> retireExplicitly());
        assertEquals("RETIRING",stage()); assertNotNull(jdbc.queryForObject("SELECT claim_owner FROM qca_binding_provision",String.class));
        jdbc.update("UPDATE qca_binding_provision SET claim_until=0");
        assertThrows(RuntimeException.class, () -> lifecycle.restart(binding(),1,"WHEN_IDLE","after-failure"));
        assertThrows(SecurityException.class, () -> qca.credentialsForBinding(binding(),ProviderBindingPolicy.identity(binding())));
        assertThrows(BizException.class, () -> retireExplicitly());
        assertEquals(0,binding().getIsDeleted()); assertEquals(1,sdkWrites.get());
    }
    @Test void publicDeleteRevokesBindingWithoutCloudCleanup() {
        deletion.delete(20,1,1);
        assertEquals(1,binding().getIsDeleted()); assertEquals("COMPLETE",stage()); assertEquals(0,sdkReads.get());assertEquals(0,sdkWrites.get());
    }
    void retireExplicitly() {
        var retirement=policy.beginQcaRetirement(new ProviderBindingPolicy.BindingId(1,20));
        qca.retire(retirement);executor.deleteQca(20,1,1,retirement);
    }
    @Test void wrongOwnerCannotFinalizeOrDiscardCredentials() {
        beforeWrite = () -> jdbc.update("UPDATE qca_binding_provision SET claim_owner='other-owner'");
        assertThrows(BizException.class, () -> retireExplicitly());
        assertEquals(0,binding().getIsDeleted()); assertEquals(REF,jdbc.queryForObject("SELECT provider_credential_ref FROM executor",String.class));
        assertEquals("RETIRING",stage());
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"worker_generation", "config_version", "provider_identity", "runtime_binding_request_id", "runtime_binding_request_sha256", "claim_owner"})
    void finalizedDeletionRejectsChangedExactAuthority(String column) {
        var token=policy.beginQcaRetirement(new ProviderBindingPolicy.BindingId(1,20));
        qca.retire(token); assertEquals("FINALIZED",stage());
        switch(column) {
            case "worker_generation", "config_version" -> jdbc.update("UPDATE executor SET " + column + "=2");
            case "claim_owner" -> jdbc.update("UPDATE qca_binding_provision SET claim_owner='other-owner'");
            default -> jdbc.update("UPDATE executor SET " + column + "='changed'");
        }
        assertThrows(BizException.class, () -> executor.deleteQca(20,1,1,token));
        assertEquals(0,binding().getIsDeleted()); assertEquals("FINALIZED",stage());
        assertEquals(REF,jdbc.queryForObject("SELECT provider_credential_ref FROM executor",String.class));
    }
    @Test void credentialsAndRecoveryStayBlockedAfterFinalization() {
        var token=policy.beginQcaRetirement(new ProviderBindingPolicy.BindingId(1,20)); qca.retire(token);
        assertThrows(SecurityException.class, () -> qca.credentialsForBinding(binding(),ProviderBindingPolicy.identity(binding())));
        var auth=new RuntimeCredentialService.InstanceAuth(1,10,1,RuntimeCredentialService.Scope.MANAGER);
        var request=new RuntimeInstanceOperationService.OperationRequest("recover-finalized","RECOVER","r1","a".repeat(64),1L,Decimal.of(20),Decimal.of(1),Decimal.of(1),"");
        assertEquals("runtime.qca.recovery_required",assertThrows(BizException.class, () -> lifecycle.request(auth,request,false)).getMessageKey());
        assertFalse(lifecycle.available(binding())); assertEquals("FINALIZED",stage());
    }
    @Test void activeProvisionClaimBlocksRetirementEvenIfExpired() {
        jdbc.update("UPDATE qca_binding_provision SET claim_owner='provision-owner',claim_until=0");
        assertThrows(BizException.class, () -> retireExplicitly());
        assertEquals(0,sdkReads.get()); assertEquals("COMPLETE",stage());
    }
    @Test void acceptedStopDeletesOutsideSdkTransaction() {
        retireExplicitly();
        assertEquals(1,binding().getIsDeleted()); assertEquals("RETIRED",stage());
        assertNull(jdbc.queryForObject("SELECT provider_credential_ref FROM executor",String.class));
        assertEquals(6,sdkReads.get()); assertEquals(1,sdkWrites.get());
    }
    @Test void borrowedMetadataCollisionIsNeverDeletedOrArchived() {
        borrowed = true; retireExplicitly();
        assertEquals("RETIRED",stage()); assertEquals(1,sdkWrites.get());
        assertTrue(touched.stream().noneMatch(path -> path.contains("borrowed-env")));
        assertTrue(touched.stream().noneMatch(path -> path.contains("borrowed-vault")));
    }
    @Test void borrowedLegacyEnvironmentIsNeverDeletedOrArchived() throws Exception {
        borrowed = true; legacy = true;
        var identity = new ProviderBindingPolicy.ProviderConfig("qca",AUTHORITY,new EnvironmentRef("remote","borrowed-env",List.of("task")),"v1");
        jdbc.update("UPDATE executor SET provider_identity=?",json.writeValueAsString(identity));
        retireExplicitly(); assertEquals("RETIRED",stage()); assertEquals(1,sdkWrites.get());
        assertTrue(touched.stream().noneMatch(path -> path.contains("borrowed-env")));
    }
    @Test void legacyWithoutDurableAuthorityFailsBeforeSdk() {
        jdbc.update("DELETE FROM qca_binding_provision");
        assertThrows(BizException.class, () -> retireExplicitly());
        assertEquals(0,sdkReads.get()); assertEquals(0,binding().getIsDeleted());
    }
    @Test void nonQcaDeleteKeepsExistingPath() throws Exception {
        var identity = new ProviderBindingPolicy.ProviderConfig("qoder","local",new EnvironmentRef("local","local",List.of("task","conversation")),"v1");
        jdbc.update("UPDATE executor SET provider_id='qoder',provider_identity=?",json.writeValueAsString(identity));
        deletion.delete(20,1,1); assertEquals(1,binding().getIsDeleted()); assertEquals("COMPLETE",stage()); assertEquals(0,sdkReads.get());
    }
}
