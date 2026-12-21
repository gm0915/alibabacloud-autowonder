package com.aliyun.autowonder.runtimeinstance;

import static com.aliyun.autowonder.runtimeinstance.ManagedProtocol.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.aliyun.autowonder.executor.*;
import com.aliyun.autowonder.websocket.PresenceManager;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;

class FreshReadinessTest {
    final ObjectMapper json=new ObjectMapper();
    final RuntimeCredentialService.InstanceAuth auth=new RuntimeCredentialService.InstanceAuth(7,10,7,RuntimeCredentialService.Scope.MANAGER);
    RuntimeInstanceDO row; ExecutorDO binding;
    RuntimeInstanceDao instances; ExecutorDao bindings; RuntimeInstanceOperationDao operations;
    PresenceManager presence; ExecutorRegistry registry; ProviderBindingPolicy providers; JdbcTemplate jdbc;
    RuntimeInstanceService service; RuntimeReadinessVerifier verifier;
    RuntimeReadinessVerifier.Readiness proof; RuntimeInstanceOperationDO committed;
    @BeforeEach void setup() throws Exception {
        instances=mock(RuntimeInstanceDao.class);bindings=mock(ExecutorDao.class);operations=mock(RuntimeInstanceOperationDao.class);
        presence=mock(PresenceManager.class);registry=mock(ExecutorRegistry.class);providers=mock(ProviderBindingPolicy.class);jdbc=mock(JdbcTemplate.class);
        when(presence.runtimeManagerOnline(7L,10L)).thenReturn(true);
        row=new RuntimeInstanceDO();row.setId(10L);row.setTenantId(7L);row.setWorkspaceAuthorization("7");row.setInstallationId("install");
        row.setManagerEpoch(1L);row.setDesiredRevision(4L);row.setObservedRevision(0L);row.setCommitRevision(2L);row.setDesiredRelease("r1");row.setLifecycleState("DEGRADED");row.setAdmissionState("CLOSED");
        when(instances.findById(7L,10L)).thenReturn(row);when(instances.lockById(7L,10L)).thenReturn(row);when(instances.updateState(any(),anyLong(),anyLong())).thenReturn(1);
        binding=new ExecutorDO();binding.setId(20L);binding.setAgentId(30L);binding.setTenantId(7L);binding.setRuntimeInstanceId(10L);binding.setManagementMode("managed");binding.setDesiredState("READY");binding.setWorkerGeneration(1L);binding.setConfigVersion(1);binding.setIsDeleted(0);binding.setProviderId("qoder");binding.setLaunchConfig("{\"memoryMode\":\"platform\",\"maxConcurrentDispatches\":5}");
        binding.setProviderIdentity(json.writeValueAsString(new ProviderBindingPolicy.ProviderConfig("qoder","installation:install",new EnvironmentRef("local","install",List.of("task","conversation")),"v1")));
        when(bindings.findManagedById(7L,20L)).thenReturn(binding);when(bindings.listManagedByInstance(7L,10L,0,257)).thenAnswer(a->List.of(binding));when(bindings.listManagedSnapshotByInstance(7L,10L,0,101)).thenAnswer(a->List.of(binding));
        when(providers.verified(any())).thenReturn(true);
        when(jdbc.queryForList(anyString(),anyLong(),any(),any(),any(),any(),any())).thenReturn(List.of(Map.of("id",20L)));
        when(jdbc.update(anyString(),anyInt(),any(),any(),any(),any(),any(),any())).thenAnswer(a->{binding.setObservedConfigVersion(1L);return 1;});
        when(presence.isExecutorOnline(20L)).thenReturn(true);when(presence.isCurrentSession(20L,"ws")).thenReturn(true);
        online(Set.of(),Set.of(),1L);
        committed=new RuntimeInstanceOperationDO();committed.setId(100L);committed.setRequestId("install-commit");committed.setPhase("COMMITTED");committed.setTargetRelease("r1");committed.setTargetDigest("a".repeat(64));
        var boot=new BootRecord(Decimal.of(2),"a".repeat(64),null,new BootPending("install-commit","a".repeat(64),"COMMITTED",List.of()),"CLOSED");
        committed.setReceipt(json.writeValueAsString(Map.of("receipt",Map.of("actualBootRecord",boot))));when(operations.findLatestCommittedUpgrade(7L,10L)).thenReturn(committed);
        var ref=new InstanceRef("install",Decimal.of(10),Decimal.of(7),Decimal.of(7));var fence=new ControlFence(Decimal.of(1),Decimal.of(4),Decimal.of(2));
        var amounts=Map.of("localProcessSlots",10,"remoteSessions",10,"toolSlots",10,"eventBufferBytes",10000,"diskBytes",10000);
        var resources=json.valueToTree(Map.of("instanceRef",ref,"controlFence",fence,"capacity",amounts,"occupied",amounts,"reservationCount",0,"fixedCount",0));
        var proxy=json.valueToTree(Map.of("protocol",1,"installationId","install","endpoint","http://127.0.0.1:1234","caPath","/owned/ca.pem","caGeneration","ca1","caFingerprint","b".repeat(64),"processGeneration","proxy1","owner",Map.of("pid",123,"bootId","boot","birthId","birth","invocationId","invocation","cgroup","/owned/cgroup")));
        var snapshot=new WorkerSnapshot(Decimal.of(20),Decimal.of(1),"unit","birth","/owned/worker20",Decimal.of(1),"IDLE",List.of(),List.of(),"install");
        var config=ManagedBindingConfiguration.of(binding);
        proof=new RuntimeReadinessVerifier.Readiness(ref,fence,boot,List.of(new RuntimeReadinessVerifier.AppliedWorker(snapshot,config.configVersion(),config.configRef(),config.configSha256())),resources,proxy);
        verifier=new RuntimeReadinessVerifier(operations,bindings,registry,presence,providers,jdbc);
        verifier.setConcurrencyPolicy(new com.aliyun.autowonder.executor.ExecutorConcurrencyPolicy());
        service=new RuntimeInstanceService(instances,bindings,new RuntimeCredentialService(),com.aliyun.autowonder.security.crypto.TestSecretCrypto.create(),mock(TokenService.class),new ManagedCompatibilityGate(true,()->true,Set.of("v1")),presence,mock(RuntimeReleaseController.class));service.setReadinessVerifier(verifier);
    }
    void online(Set<Long> dispatches,Set<Long> turns,Long generation) {
        when(registry.currentDispatchSnapshot(20)).thenReturn(Optional.of(new ExecutorDispatchSnapshot("ws",5,true,true,dispatches,dispatches,turns,Set.of(),null,System.currentTimeMillis(),null,generation)));
    }
    RuntimeInstanceService.InventoryAck report(RuntimeReadinessVerifier.Readiness value) {
        return service.reportInventory(auth,new RuntimeInstanceService.InventoryReport(1,4,"r1","DEGRADED","{}",value));
    }
    @Test void activeDisconnectClosesAdmissionRetiresEpochAndPushesWithoutStoppingWorkers() {
        assertEquals("OPEN",report(proof).admissionState());
        var publisher=mock(RuntimeStatusRealtimePublisher.class);service.setRuntimeStatusPublisher(publisher);
        when(instances.compareAndSetManagerEpoch(7L,10L,1L)).thenReturn(1);
        clearInvocations(bindings,jdbc,registry,presence);
        service.disconnectManager(auth,1);
        assertEquals("CLOSED",row.getAdmissionState());assertEquals("OFFLINE",row.getLifecycleState());
        assertEquals(2L,row.getManagerEpoch());
        verify(presence).unregisterRuntimeManagerPresence(7,10,1);
        verify(publisher).changed(row);
        verifyNoInteractions(bindings,jdbc,registry);
        // Delayed pre-shutdown inventory and a duplicate callback cannot resurrect this epoch.
        assertThrows(IllegalStateException.class,()->report(proof));
        assertThrows(IllegalStateException.class,()->service.disconnectManager(auth,1));
        verify(presence,never()).recordRuntimeManagerPresence(anyLong(),anyLong(),anyLong());
    }
    @Test void staleOrForeignDisconnectCannotChangeCurrentManagerOrWorkers() {
        var publisher=mock(RuntimeStatusRealtimePublisher.class);service.setRuntimeStatusPublisher(publisher);
        assertThrows(IllegalStateException.class,()->service.disconnectManager(auth,0));
        assertThrows(IllegalStateException.class,()->service.disconnectManager(auth,2));
        assertThrows(SecurityException.class,()->service.disconnectManager(new RuntimeCredentialService.InstanceAuth(7,10,8,RuntimeCredentialService.Scope.MANAGER),1));
        assertThrows(SecurityException.class,()->service.disconnectManager(new RuntimeCredentialService.InstanceAuth(7,10,7,RuntimeCredentialService.Scope.BOOTSTRAP),1));
        verifyNoInteractions(presence,publisher);
        verify(instances,never()).updateState(any(),anyLong(),anyLong());
    }
    @Test void disconnectPreservesStoppedIntentAndAdoptionImmediatelyPushesOnline() {
        row.setLifecycleState("STOPPED");
        when(instances.compareAndSetManagerEpoch(7L,10L,1L)).thenReturn(1);
        when(instances.compareAndSetManagerEpoch(7L,10L,2L)).thenReturn(1);
        var publisher=mock(RuntimeStatusRealtimePublisher.class);service.setRuntimeStatusPublisher(publisher);
        service.disconnectManager(auth,1);assertEquals("STOPPED",row.getLifecycleState());
        clearInvocations(presence,publisher);
        assertEquals(3L,service.adoptManager(auth,2).managerEpoch().value());
        verify(presence).recordRuntimeManagerPresence(7,10,3);verify(publisher).changed(row);
        assertEquals("CLOSED",row.getAdmissionState());
    }
    @Test void recoveredPresencePushesEvenWhenInventoryHasNoPersistentChanges() {
        report(null);
        when(presence.runtimeManagerOnline(7L,10L)).thenReturn(false);
        var publisher=mock(RuntimeStatusRealtimePublisher.class);service.setRuntimeStatusPublisher(publisher);
        clearInvocations(instances);
        assertFalse(report(null).persisted());
        verify(instances,never()).updateState(any(),anyLong(),anyLong());
        verify(publisher).changed(row);
    }
    @Test void onlyAnUnobservedNewSiblingCanBeAbsent() {
        binding.setObservedConfigVersion(1L);
        var pending = new ExecutorDO();
        pending.setId(21L);
        pending.setDesiredState("READY");
        pending.setWorkerGeneration(1L);
        pending.setConfigVersion(1);
        when(bindings.listManagedByInstance(7L,10L,0,257)).thenReturn(List.of(binding, pending));

        assertEquals("CLOSED", report(proof).admissionState(), "old Manager still requires complete inventory");
        String capabilities = "{\"independentWorkerStartup\":true}";
        row.setResourceSummary(capabilities);
        assertEquals("OPEN", report(proof).admissionState());
        verify(jdbc,never()).update(startsWith("UPDATE executor SET observed_config_version"),any(),any(),any(),eq(21L),any(),any(),any());
        row.setResourceSummary(capabilities);
        pending.setWorkerGeneration(2L);
        assertEquals("CLOSED", report(proof).admissionState());
        row.setResourceSummary(capabilities);
        pending.setWorkerGeneration(1L);
        pending.setObservedConfigVersion(1L);
        assertEquals("CLOSED", report(proof).admissionState(), "cannot drop a previously admitted owner");
    }

    @Test void joiningWorkerWaitsForWebsocketBeforeItsVersionCanBeObserved() throws Exception {
        binding.setObservedConfigVersion(1L);
        var joining = json.readValue(json.writeValueAsBytes(binding), ExecutorDO.class);
        joining.setId(21L);
        joining.setObservedConfigVersion(null);
        when(bindings.listManagedByInstance(7L,10L,0,257)).thenReturn(List.of(binding, joining));
        row.setResourceSummary("{\"independentWorkerStartup\":true}");
        var config = ManagedBindingConfiguration.of(joining);
        var snapshot = new WorkerSnapshot(Decimal.of(21), Decimal.of(1), "new-unit", "new-birth",
                "/owned/new", Decimal.of(1), "IDLE", List.of(), List.of(), "install");
        var worker = new RuntimeReadinessVerifier.AppliedWorker(snapshot, config.configVersion(),
                config.configRef(), config.configSha256());
        var both = new RuntimeReadinessVerifier.Readiness(proof.instanceRef(), proof.controlFence(),
                proof.bootRecord(), List.of(proof.workers().getFirst(), worker), proof.resources(), proof.proxy());

        var waiting = report(both);
        assertEquals("OPEN", waiting.admissionState());
        assertEquals("21",json.valueToTree(waiting).path("pendingWorkerIds").path(0).asText());
        row.setResourceSummary("{\"independentWorkerStartup\":true}");
        verify(jdbc,never()).update(startsWith("UPDATE executor SET observed_config_version"),any(),any(),any(),eq(21L),any(),any(),any());
        when(presence.isExecutorOnline(21L)).thenReturn(true);
        when(presence.isCurrentSession(21L,"new")).thenReturn(true);
        when(registry.currentDispatchSnapshot(21L)).thenReturn(Optional.of(new ExecutorDispatchSnapshot(
                "new",5,true,true,Set.of(),Set.of(),Set.of(),Set.of(),null,System.currentTimeMillis(),null,1L)));
        var online = report(both);
        assertEquals("OPEN", online.admissionState());
        assertFalse(json.valueToTree(online).has("pendingWorkerIds"));
        verify(jdbc).update(startsWith("UPDATE executor SET observed_config_version"),any(),any(),any(),eq(21L),any(),any(),any());
    }

    @Test void deletedWorkerStillReportedDoesNotBlockItsLiveSibling() {
        var original=proof.workers().getFirst();
        var deleted=new WorkerSnapshot(Decimal.of(21),Decimal.of(1),"old-unit","old-birth","/owned/deleted",Decimal.of(1),"BUSY",List.of(),List.of("old-allocation"),"install");
        when(jdbc.queryForList(contains("is_deleted=1"),eq(7L),eq(10L),eq(21L),eq(1L))).thenReturn(List.of(Map.of("id",21L)));
        var current=new RuntimeReadinessVerifier.Readiness(proof.instanceRef(),proof.controlFence(),proof.bootRecord(),List.of(original,new RuntimeReadinessVerifier.AppliedWorker(deleted,Decimal.of(1),"old-ref","a".repeat(64))),proof.resources(),proof.proxy());
        assertEquals("OPEN",report(current).admissionState());
        assertEquals(proof.resources(),current.resources());
        verify(jdbc,never()).update(startsWith("UPDATE executor SET observed_config_version"),any(),any(),any(),eq(21L),any(),any(),any());
    }
    @Test void genuineCurrentProofOpensAndPublishesObservedConfigWhileDbReadyProjectsRunning() {
        assertEquals("RUNNING",service.desiredSnapshot(auth,0,null).bindings().get(0).desiredState());assertEquals("READY",binding.getDesiredState());
        var ack=report(proof);assertEquals("OPEN",ack.admissionState());assertEquals("READY",ack.lifecycleState());assertEquals(proof.controlFence(),ack.controlFence());assertEquals(1L,binding.getObservedConfigVersion());
        verify(jdbc).update(startsWith("UPDATE executor SET observed_config_version"),any(),any(),any(),any(),any(),any(),any());
    }

    @Test void committedWindowsReleaseAcceptsNativeProxyAndWorkerPaths() throws Exception {
        committed.setFrozenInventory(json.writeValueAsString(Map.of("manifest", Map.of("os", "windows"))));
        String workerRoot = "C:\\ProgramData\\AutoWonder\\workspaces";
        var windowsProof=withNativePaths("C:\\ProgramData\\AutoWonder\\ca.pem", workerRoot);
        assertEquals("OPEN", report(windowsProof).admissionState());
        row.setLifecycleState("STOPPED");
        binding.setDesiredState("STOPPED");
        assertTrue(ManagedWorkerObservation.started(row,binding));
        assertEquals(workerRoot,ManagedWorkerObservation.root(row,binding));
        var stop=new RuntimeInstanceOperationDO();
        stop.setRuntimeInstanceId(10L);stop.setTenantId(7L);stop.setOperationType("STOP");
        stop.setPhase("COMMITTED");stop.setRequestId("stop-native");stop.setTargetDigest(committed.getTargetDigest());
        var closed=new RuntimeInstanceOperationService.ClosedWorker(windowsProof.workers().getFirst().snapshot(),true,true,true);
        stop.setReceipt(json.writeValueAsString(new RuntimeInstanceOperationService.StopProof("stop-native",Decimal.of(1),
                stop.getTargetDigest(),windowsProof.bootRecord(),List.of(closed))));
        stop.setFrozenInventory(json.writeValueAsString(Map.of("deployments",List.of(Map.of("executorId","20","workerGeneration","1")),
                "bindings",List.of(Map.of("executorId","20","desiredState","NO_NEW_ASSIGNMENTS")))));
        assertEquals("NO_NEW_ASSIGNMENTS",ManagedStopDisposition.resolve(row,20,1,stop).desiredState());
        assertThrows(IllegalStateException.class,()->ManagedStopDisposition.resolve(row,20,2,stop));
    }

    @Test void WindowsPathCannotReplaceAUnixReleasePath() throws Exception {
        committed.setFrozenInventory(json.writeValueAsString(Map.of("manifest", Map.of("os", "linux"))));
        assertEquals("CLOSED", report(withNativePaths("C:\\owned\\ca.pem", "C:\\owned\\worker20")).admissionState());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "C:relative\\ca.pem", "C:\\owned\\..\\ca.pem", "\\\\?\\C:\\owned\\ca.pem",
            "\\\\server\\share\\ca.pem", "/owned/ca.pem", "C:\\owned\\ca.pem:stream"
    })
    void committedWindowsReleaseStillRejectsUnsafePaths(String path) throws Exception {
        committed.setFrozenInventory(json.writeValueAsString(Map.of("manifest", Map.of("os", "windows"))));
        assertEquals("CLOSED", report(withNativePaths(path, "C:\\owned\\worker20")).admissionState());
        assertEquals("CLOSED", report(withNativePaths("C:\\owned\\ca.pem", path)).admissionState());
    }

    private RuntimeReadinessVerifier.Readiness withNativePaths(String caPath, String workerRoot) {
        var proxy = (com.fasterxml.jackson.databind.node.ObjectNode) proof.proxy().deepCopy();
        proxy.put("caPath", caPath);
        var applied = proof.workers().getFirst();
        var worker = applied.snapshot();
        var nativeWorker = new WorkerSnapshot(worker.executorId(), worker.generation(), worker.unitId(),
                worker.processBirthId(), workerRoot, worker.storageRevision(), worker.state(), worker.executions(),
                worker.pins(), worker.proxyScope());
        return new RuntimeReadinessVerifier.Readiness(proof.instanceRef(), proof.controlFence(), proof.bootRecord(),
                List.of(new RuntimeReadinessVerifier.AppliedWorker(nativeWorker, applied.configVersion(),
                        applied.configRef(), applied.configSha256())), proof.resources(), proxy);
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"RUNNING","NO_NEW_ASSIGNMENTS"})
    void explicitStoppedResumeProofSurvivesLaterNormalRepairsButNeverSupersedesANewerStop(String target) throws Exception {
        binding.setDesiredState("RUNNING".equals(target)?"READY":target);
        var stop=new RuntimeInstanceOperationDO();stop.setId(101L);when(operations.findLatestCommittedStop(7L,10L)).thenReturn(stop);
        assertEquals("CLOSED",report(proof).admissionState());
        var resume=new RuntimeInstanceOperationDO();resume.setId(102L);resume.setRequestId("resume-stopped");resume.setOperationType("RESTART");resume.setPhase("COMMITTED");
        resume.setFrozenInventory(json.writeValueAsString(Map.of("workerTransition",Map.of("sourceDesiredState","STOPPED","targetDesiredState",target))));
        resume.setReceipt(json.writeValueAsString(Map.of("completion",Map.of("actualBootRecord",proof.bootRecord()))));
        when(operations.findByRequest(7L,10L,"resume-stopped")).thenReturn(resume);
        ManagedWorkerObservation.resumedStop(row,"resume-stopped");
        assertEquals("OPEN",report(proof).admissionState());
        // Later ordinary maintenance retains this accepted intent reference, independently of generation/outbox refs.
        assertEquals("resume-stopped",ManagedWorkerObservation.resumedStop(row));assertEquals("OPEN",report(proof).admissionState());
        stop.setId(103L);assertEquals("CLOSED",report(proof).admissionState());
    }
    @Test void verifiedFullCapacityReasonTracksCountersWithoutChangingAdmission() throws Exception {
        String source="{\"admissionState\":\"CLOSED\",\"keep\":\"owned\"}";
        var ack=service.reportInventory(auth,new RuntimeInstanceService.InventoryReport(1,4,"r1","DEGRADED",source,proof));
        assertEquals("OPEN",ack.admissionState());assertEquals("READY",ack.lifecycleState());
        var summary=json.readTree(row.getResourceSummary());
        assertEquals("CAPACITY_EXHAUSTED",summary.path("reasonCode").asText());
        assertEquals("OPEN",summary.path("admissionState").asText());assertEquals("owned",summary.path("keep").asText());
        var occupied=(com.fasterxml.jackson.databind.node.ObjectNode)proof.resources().path("occupied");
        for(String key:List.of("localProcessSlots","remoteSessions","toolSlots","eventBufferBytes","diskBytes"))occupied.put(key,0);
        // Unused zero-capacity dimensions do not imply exhaustion, and a stale
        // client capacity tag cannot survive current verified free counters.
        ((com.fasterxml.jackson.databind.node.ObjectNode)proof.resources().path("capacity")).put("remoteSessions",0);
        ack=service.reportInventory(auth,new RuntimeInstanceService.InventoryReport(1,4,"r1","READY",summary.toString(),proof));
        assertTrue(ack.persisted(),"capacity release must publish without waiting for heartbeat persistence interval");
        assertEquals("OPEN",ack.admissionState());assertEquals("READY",ack.lifecycleState());
        summary=json.readTree(row.getResourceSummary());assertFalse(summary.has("reasonCode"));
        assertEquals("owned",summary.path("keep").asText());
    }
    @Test void invalidReadinessNeverSynthesizesCapacityEvidenceOrOpensAdmission() throws Exception {
        ((com.fasterxml.jackson.databind.node.ObjectNode)proof.resources().path("occupied")).put("localProcessSlots",11);
        var ack=service.reportInventory(auth,new RuntimeInstanceService.InventoryReport(1,4,"r1","READY",
                "{\"reasonCode\":\"CAPACITY_EXHAUSTED\",\"blocked\":{\"code\":\"CAPACITY_EXHAUSTED\",\"keep\":true}}",proof));
        assertEquals("CLOSED",ack.admissionState());var summary=json.readTree(row.getResourceSummary());
        assertFalse(summary.has("reasonCode"));assertFalse(summary.path("blocked").has("code"));assertTrue(summary.path("blocked").path("keep").asBoolean());
    }

    @Test void capacityProjectionPreservesSpecificBlockingReasonsAndSummaryLimit() throws Exception {
        String source="{\"reasonCode\":\"REPAIR_REQUIRED\",\"blocked\":{\"code\":\"UNKNOWN_OWNER\"},\"keep\":true}";
        var ack=service.reportInventory(auth,new RuntimeInstanceService.InventoryReport(1,4,"r1","READY",source,proof));
        assertEquals("OPEN",ack.admissionState());var summary=json.readTree(row.getResourceSummary());
        assertEquals("REPAIR_REQUIRED",summary.path("reasonCode").asText());assertEquals("UNKNOWN_OWNER",summary.path("blocked").path("code").asText());
        String bounded=json.writeValueAsString(Map.of("keep","x".repeat(16350)));
        row.setLastSeen(new Date(0));
        ack=service.reportInventory(auth,new RuntimeInstanceService.InventoryReport(1,4,"r1","READY",bounded,proof));
        assertEquals("OPEN",ack.admissionState());assertEquals(bounded,row.getResourceSummary());
        assertTrue(row.getResourceSummary().getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=16384);
        // Near the envelope limit, an old capacity tag must still disappear on release.
        String stale=json.writeValueAsString(Map.of("reasonCode","CAPACITY_EXHAUSTED","keep","x".repeat(16300)));
        var occupied=(com.fasterxml.jackson.databind.node.ObjectNode)proof.resources().path("occupied");
        for(String key:List.of("localProcessSlots","remoteSessions","toolSlots","eventBufferBytes","diskBytes"))occupied.put(key,0);
        row.setLastSeen(new Date(0));
        service.reportInventory(auth,new RuntimeInstanceService.InventoryReport(1,4,"r1","READY",stale,proof));
        summary=json.readTree(row.getResourceSummary());assertFalse(summary.has("reasonCode"));
        assertEquals("x".repeat(16300),summary.path("keep").asText());
        assertTrue(row.getResourceSummary().getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=16384);
    }
    @Test void numericNormalizationCannotExpandThePersistedEnvelope() {
        String source="{\"values\":["+String.join(",",Collections.nCopies(4000,"1e1"))+"]}";
        assertTrue(source.getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=16384);
        service.reportInventory(auth,new RuntimeInstanceService.InventoryReport(1,4,"r1","READY",source,proof));
        assertEquals(source,row.getResourceSummary());
        assertTrue(row.getResourceSummary().getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=16384);
    }
    @Test void legacyInventoryWithoutPrivateReadinessKeepsOpaqueSummaryUnchanged() {
        String source="legacy diagnostic text";
        service.reportInventory(auth,new RuntimeInstanceService.InventoryReport(1,4,"r1","DEGRADED",source));
        assertEquals(source,row.getResourceSummary());
    }

    @Test void installationDirectoryIsPersistedImmediatelyWithoutOpeningAdmission() throws Exception {
        row.setObservedRevision(4L);row.setObservedRelease("r1");row.setLastSeen(new Date());
        row.setResourceSummary("{}");
        var publisher=mock(RuntimeStatusRealtimePublisher.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service,"runtimeStatusPublisher",publisher);
        String source="{\"runtimeMode\":\"foreground\",\"installation\":{\"directory\":\"/original/root\",\"installationId\":\"install\",\"runtimeInstanceId\":\"10\"}}";
        var ack=service.reportInventory(auth,new RuntimeInstanceService.InventoryReport(1,4,"r1","DEGRADED",source));
        assertTrue(ack.persisted());assertEquals(source,row.getResourceSummary());assertEquals("CLOSED",row.getAdmissionState());
        verify(publisher).changed(row);
        clearInvocations(instances,publisher);
        var repeated=service.reportInventory(auth,new RuntimeInstanceService.InventoryReport(1,4,"r1","DEGRADED",source));
        assertFalse(repeated.persisted());verify(publisher,never()).changed(any());
    }
    @Test void absentPrivateProofCannotOpenFromHeartbeatReadyTextAndLegacyAckShapeStaysExact() throws Exception {
        var ack=service.reportInventory(auth,new RuntimeInstanceService.InventoryReport(1,4,"r1","READY","{}"));
        assertEquals("CLOSED",row.getAdmissionState());assertEquals(Set.of("desiredRevision","persisted"),json.convertValue(ack,Map.class).keySet());
        verifyNoInteractions(jdbc);
    }
    @Test void missingWebsocketAndStaleAuthenticatedGenerationRemainClosed() {
        when(registry.currentDispatchSnapshot(20)).thenReturn(Optional.empty());assertEquals("CLOSED",report(proof).admissionState());
        online(Set.of(),Set.of(),2L);assertEquals("CLOSED",report(proof).admissionState());verify(jdbc,never()).update(anyString(),anyInt(),any(),any(),any(),any(),any(),any());
    }
    @Test void changedConfigMissingAppliedAckWrongEpochReleaseAndStoppedCannotOpen() {
        binding.setConfigVersion(2);assertEquals("CLOSED",report(proof).admissionState());binding.setConfigVersion(1);
        var fact=proof.workers().get(0);var noAck=new RuntimeReadinessVerifier.AppliedWorker(fact.snapshot(),null,null,null);
        assertEquals("CLOSED",report(new RuntimeReadinessVerifier.Readiness(proof.instanceRef(),proof.controlFence(),proof.bootRecord(),List.of(noAck),proof.resources(),proof.proxy())).admissionState());
        row.setManagerEpoch(2L);assertThrows(IllegalStateException.class,()->report(proof));row.setManagerEpoch(1L);
        committed.setTargetDigest("c".repeat(64));assertEquals("CLOSED",report(proof).admissionState());committed.setTargetDigest("a".repeat(64));
        row.setLifecycleState("STOPPED");assertEquals("CLOSED",report(proof).admissionState());assertEquals("STOPPED",row.getLifecycleState());
        verify(jdbc,never()).update(anyString(),anyInt(),any(),any(),any(),any(),any(),any());
    }
    @Test void partialDuplicateWorkersAndProxyResourceScopeMismatchRemainClosed() {
        for(var workers:List.of(List.<RuntimeReadinessVerifier.AppliedWorker>of(),List.of(proof.workers().get(0),proof.workers().get(0))))
            assertEquals("CLOSED",report(new RuntimeReadinessVerifier.Readiness(proof.instanceRef(),proof.controlFence(),proof.bootRecord(),workers,proof.resources(),proof.proxy())).admissionState());
        ((com.fasterxml.jackson.databind.node.ObjectNode)proof.proxy()).put("installationId","foreign");assertEquals("CLOSED",report(proof).admissionState());
        ((com.fasterxml.jackson.databind.node.ObjectNode)proof.proxy()).put("installationId","install");
        ((com.fasterxml.jackson.databind.node.ObjectNode)proof.resources().path("occupied")).put("diskBytes",10001);assertEquals("CLOSED",report(proof).admissionState());
        verify(jdbc,never()).update(anyString(),anyInt(),any(),any(),any(),any(),any(),any());
    }
    @Test void liveOriginalExecutionIsCheckedAndNeverCancelledOrRetagged() {
        var old=proof.workers().get(0);var w=old.snapshot();var fence=new ExecutionFence(Decimal.of(20),Decimal.of(1),Decimal.of(8),Decimal.of(90),null,Decimal.of(1));
        var live=new WorkerSnapshot(w.executorId(),w.generation(),w.unitId(),w.processBirthId(),w.canonicalDataRoot(),w.storageRevision(),"RUNNING",List.of(fence),w.pins(),w.proxyScope());
        var updated=new RuntimeReadinessVerifier.Readiness(proof.instanceRef(),proof.controlFence(),proof.bootRecord(),List.of(new RuntimeReadinessVerifier.AppliedWorker(live,old.configVersion(),old.configRef(),old.configSha256())),proof.resources(),proof.proxy());
        when(jdbc.query(startsWith("SELECT executor_id AS owner_id"),org.mockito.ArgumentMatchers.<org.springframework.jdbc.core.RowMapper<Map<String,Object>>>any(),eq(7L),eq(90L))).thenReturn(List.of(Map.of("owner_id",20L,"owner_worker_generation",1L,"execution_epoch",8L,"attempt",1,"status","RUNNING","lease_expires_at",new java.util.Date(System.currentTimeMillis()+90000))));
        online(Set.of(90L),Set.of(),1L);assertEquals("OPEN",report(updated).admissionState());
        verify(jdbc).query(startsWith("SELECT executor_id AS owner_id"),org.mockito.ArgumentMatchers.<org.springframework.jdbc.core.RowMapper<Map<String,Object>>>any(),eq(7L),eq(90L));
        verify(jdbc,never()).update(contains("dispatch"),any(Object[].class));assertEquals(8,fence.executionEpoch().value());
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"future","expired","missing"})
    void mysqlDatetimeLeaseUsesTypedJdbcTimestampWithoutRelaxingExpiry(String state) throws Exception {
        var old=proof.workers().get(0);var w=old.snapshot();
        var fence=new ExecutionFence(Decimal.of(20),Decimal.of(1),Decimal.of(8),Decimal.of(90),null,Decimal.of(1));
        var live=new WorkerSnapshot(w.executorId(),w.generation(),w.unitId(),w.processBirthId(),w.canonicalDataRoot(),w.storageRevision(),"RUNNING",List.of(fence),w.pins(),w.proxyScope());
        var updated=new RuntimeReadinessVerifier.Readiness(proof.instanceRef(),proof.controlFence(),proof.bootRecord(),List.of(new RuntimeReadinessVerifier.AppliedWorker(live,old.configVersion(),old.configRef(),old.configSha256())),proof.resources(),proof.proxy());
        java.sql.Timestamp timestamp="missing".equals(state)?null:new java.sql.Timestamp(System.currentTimeMillis()+("future".equals(state)?90000:-90000));
        Map<String,Object> owner=new LinkedHashMap<>(Map.of("owner_id",20L,"owner_worker_generation",1L,"execution_epoch",8L,"attempt",1,"status","RUNNING"));
        // Real MySQL Connector/J 8.2 getObject(DATETIME(3)) returns LocalDateTime.
        owner.put("lease_expires_at",timestamp==null?null:timestamp.toLocalDateTime());
        when(jdbc.queryForList(startsWith("SELECT executor_id AS owner_id"),eq(7L),eq(90L))).thenReturn(List.of(owner));
        when(jdbc.query(startsWith("SELECT executor_id AS owner_id"),org.mockito.ArgumentMatchers.<org.springframework.jdbc.core.RowMapper<Map<String,Object>>>any(),eq(7L),eq(90L))).thenAnswer(call->{
            java.sql.ResultSet rs=mock(java.sql.ResultSet.class);java.sql.ResultSetMetaData meta=mock(java.sql.ResultSetMetaData.class);
            when(rs.getMetaData()).thenReturn(meta);when(meta.getColumnCount()).thenReturn(owner.size());
            int column=0;
            for(var entry:owner.entrySet()) {
                int index=++column;when(meta.getColumnLabel(index)).thenReturn(entry.getKey());when(rs.getObject(index)).thenReturn(entry.getValue());
                if(entry.getKey().equals("lease_expires_at"))when(rs.getTimestamp(index)).thenReturn(timestamp);
            }
            org.springframework.jdbc.core.RowMapper<Map<String,Object>> mapper=call.getArgument(1);
            return List.of(mapper.mapRow(rs,0));
        });
        online(Set.of(90L),Set.of(),1L);
        assertEquals("future".equals(state)?"OPEN":"CLOSED",report(updated).admissionState());
        verify(jdbc,never()).update(contains("dispatch"),any(Object[].class));
    }

    @Test void missingServerActiveOwnerCannotOpenButKnownTerminalWarmOccupancyCan() {
        when(jdbc.queryForList(startsWith("SELECT id FROM dispatch"),eq(7L),eq(20L),eq(1L))).thenReturn(List.of(Map.of("id",90L)));
        assertEquals("CLOSED",report(proof).admissionState());
        when(jdbc.queryForList(startsWith("SELECT id FROM dispatch"),eq(7L),eq(20L),eq(1L))).thenReturn(List.of());
        var old=proof.workers().get(0);var w=old.snapshot();
        var fence=new ExecutionFence(Decimal.of(20),Decimal.of(1),Decimal.of(8),Decimal.of(90),null,Decimal.of(1));
        var warm=new WorkerSnapshot(w.executorId(),w.generation(),w.unitId(),w.processBirthId(),w.canonicalDataRoot(),w.storageRevision(),"BUSY",List.of(fence),w.pins(),w.proxyScope());
        var updated=new RuntimeReadinessVerifier.Readiness(proof.instanceRef(),proof.controlFence(),proof.bootRecord(),List.of(new RuntimeReadinessVerifier.AppliedWorker(warm,old.configVersion(),old.configRef(),old.configSha256())),proof.resources(),proof.proxy());
        when(jdbc.query(startsWith("SELECT executor_id AS owner_id"),org.mockito.ArgumentMatchers.<org.springframework.jdbc.core.RowMapper<Map<String,Object>>>any(),eq(7L),eq(90L))).thenReturn(List.of(Map.of("owner_id",20L,"owner_worker_generation",1L,"execution_epoch",8L,"attempt",1,"status","SUCCEEDED","lease_expires_at",new java.util.Date(0))));
        assertEquals("OPEN",report(updated).admissionState());
        when(jdbc.query(startsWith("SELECT executor_id AS owner_id"),org.mockito.ArgumentMatchers.<org.springframework.jdbc.core.RowMapper<Map<String,Object>>>any(),eq(7L),eq(90L))).thenReturn(List.of(Map.of("owner_id",21L,"owner_worker_generation",1L,"execution_epoch",8L,"attempt",1,"status","SUCCEEDED")));
        assertEquals("CLOSED",report(updated).admissionState());
    }

    @Test void confirmedStoppedPauseCanRemainInLogicalInventoryAfterPhysicalRetirement() {
        when(registry.currentDispatchSnapshot(20)).thenReturn(Optional.of(new ExecutorDispatchSnapshot(
                "ws",5,true,true,Set.of(),Set.of(90L),Set.of(),Set.of(),null,System.currentTimeMillis(),null,1L)));
        when(jdbc.queryForList(startsWith("SELECT id FROM dispatch"),eq(7L),eq(20L),eq(1L)))
                .thenReturn(List.of(Map.of("id",90L)));
        assertEquals("CLOSED",report(proof).admissionState());
        when(jdbc.queryForList(startsWith("SELECT d.id FROM dispatch d"),eq(Long.class),eq(7L),eq(20L),eq(1L),eq(90L)))
                .thenReturn(List.of(90L));
        assertEquals("CLOSED",report(proof).admissionState());
        when(jdbc.queryForList(startsWith("SELECT id FROM dispatch"),eq(7L),eq(20L),eq(1L)))
                .thenReturn(List.of());
        assertEquals("OPEN",report(proof).admissionState());
        online(Set.of(90L),Set.of(),1L);
        assertEquals("CLOSED",report(proof).admissionState());
    }

    @Test void retainPendingMustMatchExactExistingServerPreparationWithProductionNullOmission() throws Exception {
        var old=proof.workers().get(0);var w=old.snapshot();
        var fence=new ExecutionFence(Decimal.of(20),Decimal.of(1),Decimal.of(8),Decimal.of(90),null,Decimal.of(1));
        var pending=new WorkerSnapshot(w.executorId(),w.generation(),w.unitId(),w.processBirthId(),w.canonicalDataRoot(),w.storageRevision(),"BUSY",List.of(fence),w.pins(),w.proxyScope());
        var updated=new RuntimeReadinessVerifier.Readiness(proof.instanceRef(),proof.controlFence(),proof.bootRecord(),List.of(new RuntimeReadinessVerifier.AppliedWorker(pending,old.configVersion(),old.configRef(),old.configSha256())),proof.resources(),proof.proxy());
        var cp=new ObjectMapper().setSerializationInclusion(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL);
        String authority=cp.writeValueAsString(Map.of("preparation",Map.of("fence",fence,"instanceRef",proof.instanceRef(),"state","PREPARED")));
        when(jdbc.query(startsWith("SELECT executor_id AS owner_id"),org.mockito.ArgumentMatchers.<org.springframework.jdbc.core.RowMapper<Map<String,Object>>>any(),eq(7L),eq(90L))).thenReturn(List.of(Map.of("execution_authority",authority)));
        assertEquals("OPEN",report(updated).admissionState());
        when(jdbc.query(startsWith("SELECT executor_id AS owner_id"),org.mockito.ArgumentMatchers.<org.springframework.jdbc.core.RowMapper<Map<String,Object>>>any(),eq(7L),eq(90L))).thenReturn(List.of(Map.of("execution_authority",authority.replace("install","foreign"))));
        assertEquals("CLOSED",report(updated).admissionState());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
            "PAUSED,expired,OPEN", "PAUSED,missing,OPEN",
            "PAUSING,expired,CLOSED", "RUNNING,expired,CLOSED", "ACKED,expired,CLOSED"
    })
    void confirmedPauseRetainsCustodyWithoutRenewingActionAuthority(String status,String lease,String expected) {
        var old=proof.workers().getFirst();var w=old.snapshot();
        var fence=new ExecutionFence(Decimal.of(20),Decimal.of(1),Decimal.of(8),Decimal.of(90),null,Decimal.of(1));
        var paused=new WorkerSnapshot(w.executorId(),w.generation(),w.unitId(),w.processBirthId(),w.canonicalDataRoot(),w.storageRevision(),"BUSY",List.of(fence),w.pins(),w.proxyScope());
        var updated=new RuntimeReadinessVerifier.Readiness(proof.instanceRef(),proof.controlFence(),proof.bootRecord(),List.of(new RuntimeReadinessVerifier.AppliedWorker(paused,old.configVersion(),old.configRef(),old.configSha256())),proof.resources(),proof.proxy());
        Map<String,Object> owner=new HashMap<>(Map.of("owner_id",20L,"owner_worker_generation",1L,"execution_epoch",8L,"attempt",1,"status",status));
        if(!"missing".equals(lease)) owner.put("lease_expires_at",new java.util.Date(0));
        when(jdbc.query(startsWith("SELECT executor_id AS owner_id"),org.mockito.ArgumentMatchers.<org.springframework.jdbc.core.RowMapper<Map<String,Object>>>any(),eq(7L),eq(90L))).thenReturn(List.of(owner));
        when(jdbc.queryForList(startsWith("SELECT id FROM dispatch"),eq(7L),eq(20L),eq(1L))).thenReturn(List.of(Map.of("id",90L)));
        online(Set.of(),Set.of(),1L);
        assertEquals(expected,report(updated).admissionState());
        // Missing physical custody, a replacement owner, and a different original
        // attempt/epoch still cannot be authorized by a PAUSED status.
        if("PAUSED".equals(status)) {
            assertEquals("CLOSED",report(proof).admissionState());
            for(String key:List.of("owner_id","owner_worker_generation","execution_epoch","attempt")) {
                Object original=owner.put(key,99L);
                assertEquals("CLOSED",report(updated).admissionState(),key);
                owner.put(key,original);
            }
        }
        verify(jdbc,never()).update(contains("dispatch"),any(Object[].class));
        verify(jdbc,never()).update(contains("lease_expires_at"),any(Object[].class));
    }

    @Test void publicManagedCreateThenVerifiedInventoryFeedsOriginalBusinessPreparationInActualMysql(@org.junit.jupiter.api.io.TempDir java.nio.file.Path keyDirectory) throws Exception {
        String suffix=java.util.UUID.randomUUID().toString().replace("-", "").substring(0,12);
        String containerName="aw-fresh-readiness-"+suffix;
        org.junit.jupiter.api.Assumptions.assumeTrue(
                org.testcontainers.DockerClientFactory.instance().isDockerAvailable(),
                "Docker is required for real MySQL 8.4.4 integration semantics");
        try(var mysql=new org.testcontainers.containers.MySQLContainer<>(org.testcontainers.utility.DockerImageName.parse(System.getProperty("managed.mysql.image","mysql:8.4.4")).asCompatibleSubstituteFor("mysql"))
                .withDatabaseName("fresh_"+suffix).withUsername("test").withPassword("test")
                .withCreateContainerCmdModifier(cmd->{cmd.withName(containerName);cmd.getHostConfig().withMemory(768L*1024*1024).withNanoCPUs(1000000000L);})) {
            mysql.start();
            var db=new org.springframework.jdbc.datasource.DriverManagerDataSource(mysql.getJdbcUrl(),mysql.getUsername(),mysql.getPassword());
            try(var connection=db.getConnection()) {
                org.springframework.jdbc.datasource.init.ScriptUtils.executeSqlScript(connection,new org.springframework.core.io.FileSystemResource("docs/autowonder-schema.sql"));
                org.springframework.jdbc.datasource.init.ScriptUtils.executeSqlScript(connection,new org.springframework.core.io.FileSystemResource("docs/migration/V158__provider_binding_identity.sql"));
            }
            var actualJdbc=new JdbcTemplate(db);var configuration=new org.apache.ibatis.session.Configuration();configuration.setMapUnderscoreToCamelCase(true);
            var factory=new org.mybatis.spring.SqlSessionFactoryBean();factory.setDataSource(db);factory.setConfiguration(configuration);
            factory.setMapperLocations(new org.springframework.core.io.ClassPathResource("mapping/ExecutorDao.xml"),new org.springframework.core.io.ClassPathResource("mapping/RuntimeInstanceDao.xml"));
            var sql=new org.mybatis.spring.SqlSessionTemplate(factory.getObject());var actualBindings=sql.getMapper(ExecutorDao.class);var actualInstances=sql.getMapper(RuntimeInstanceDao.class);
            var tx=new org.springframework.transaction.support.TransactionTemplate(new org.springframework.jdbc.datasource.DataSourceTransactionManager(db));
            actualJdbc.update("INSERT INTO runtime_instance(id,workspace_id,installation_id,workspace_authorization,manager_epoch,desired_revision,observed_revision,commit_revision,desired_release,admission_state,lifecycle_state) VALUES(10,7,'install','7',1,3,0,2,'r1','CLOSED','DEGRADED')");
            var creator=mock(com.aliyun.autowonder.executor.ExecutorService.class);var agents=mock(com.aliyun.autowonder.agent.AgentDao.class);
            var agent=new com.aliyun.autowonder.agent.AgentDO();agent.setId(30L);agent.setTenantId(7L);when(agents.findById(30L)).thenReturn(agent);
            when(creator.create(anyLong(),any(),anyLong(),anyLong())).thenAnswer(a->{
                // Original executor creator is isolated; actual managed conversion/default desired-state SQL is production code.
                actualJdbc.update("INSERT INTO executor(id,tenant_id,agent_id,name,token_ref,client_kind,launch_config,config_version) VALUES(20,7,30,'fresh','credential','QODER_CLI',?,1)",binding.getLaunchConfig());
                var issued=new com.aliyun.autowonder.executor.dto.IssuedExecutorVO();issued.setId(20L);issued.setToken("PRIVATE");return issued;
            });
            var management=new RuntimeManagementService(service,actualInstances,operations,actualBindings,presence,agents,creator,providers,actualJdbc);
            var request=new com.aliyun.autowonder.executor.dto.CreateExecutorRequest();request.setName("fresh");request.setClientKind("QODER_CLI");
            tx.executeWithoutResult(status->management.createBinding(new RuntimeInstanceService.AuthenticatedPrincipal(7,7),10,7,new RuntimeManagementService.CreateBinding("fresh-request",30,request,null,null,null,null)));
            assertEquals("READY",actualBindings.findManagedById(7L,20L).getDesiredState());assertNull(actualBindings.findManagedById(7L,20L).getObservedConfigVersion());
            assertTrue(actualBindings.findManagedById(7L,20L).getLaunchConfig().contains("\"managedConcurrencyCeiling\":"),
                    "binding creation must freeze the concurrency ceiling into its config version");
            var actualControl=new RuntimeInstanceService(actualInstances,actualBindings,new RuntimeCredentialService(),com.aliyun.autowonder.security.crypto.TestSecretCrypto.create(),mock(TokenService.class),new ManagedCompatibilityGate(true,()->true,Set.of("v1")),presence,mock(RuntimeReleaseController.class));
            var actualVerifier=new RuntimeReadinessVerifier(operations,actualBindings,registry,presence,providers,actualJdbc);
            actualVerifier.setConcurrencyPolicy(new com.aliyun.autowonder.executor.ExecutorConcurrencyPolicy());
            actualControl.setReadinessVerifier(actualVerifier);
            assertEquals("RUNNING",actualControl.desiredSnapshot(auth,0,null).bindings().get(0).desiredState());
            var ack=tx.execute(status->actualControl.reportInventory(auth,new RuntimeInstanceService.InventoryReport(1,4,"r1","DEGRADED","{}",proof)));
            assertEquals("OPEN",ack.admissionState());assertEquals(1L,actualBindings.findManagedById(7L,20L).getObservedConfigVersion());
            tx.executeWithoutResult(status->{
                actualJdbc.update("""
                        INSERT INTO dispatch(id,tenant_id,source_type,workitem_id,agent_id,executor_id,status,attempt,
                            idempotency_key,owner_worker_generation,execution_epoch,execution_authority)
                        WITH RECURSIVE seq(id) AS (SELECT 1000 UNION ALL SELECT id+1 FROM seq WHERE id<1100)
                        SELECT id,7,'WORKITEM',99,30,20,'PAUSED',1,CONCAT('paused-',id),1,1,
                            JSON_OBJECT('stopReceipt',JSON_OBJECT('state','CONFIRMED_STOPPED','fence',
                            JSON_OBJECT('dispatchId',CAST(id AS CHAR),'executorId','20','workerGeneration','1','executionEpoch','1','attempt','1')))
                        FROM seq
                        """);
                actualJdbc.update("INSERT INTO dispatch_recovery(tenant_id,dispatch_id,stop_pending) SELECT 7,id,0 FROM dispatch WHERE id BETWEEN 1000 AND 1100");
                actualJdbc.update("""
                        INSERT INTO workitem_event(tenant_id,workitem_id,from_val,event_type,actor_type,detail_json)
                        SELECT 7,99,CAST(id AS CHAR),'EXECUTION_CONTROL','SYSTEM',JSON_OBJECT('action','PAUSE','phase','CONFIRMED')
                        FROM dispatch WHERE id BETWEEN 1000 AND 1100
                        """);
                var report=new RuntimeInstanceService.InventoryReport(1,4,"r1","READY","{}",proof);
                assertEquals("OPEN",actualControl.reportInventory(auth,report).admissionState());
                actualJdbc.update("UPDATE dispatch_recovery SET stop_pending=1 WHERE tenant_id=7 AND dispatch_id BETWEEN 1000 AND 1100");
                assertEquals("CLOSED",actualControl.reportInventory(auth,report).admissionState());
                status.setRollbackOnly();
            });
            actualJdbc.update("INSERT INTO dispatch(id,tenant_id,source_type,workitem_id,agent_id,status,attempt,idempotency_key) VALUES(90,7,'SCHEDULED_TASK_RUN',99,30,'PACKAGING',1,'fresh-readiness')");
            byte[] key=new byte[32];java.util.Arrays.fill(key,(byte)19);
            java.nio.file.Path signingKey=keyDirectory.resolve("test-key");java.nio.file.Files.write(signingKey,key);
            var signer=new com.aliyun.autowonder.dispatch.ManagedExecutionGrant(signingKey.toString(), "");
            var gate=new ManagedCompatibilityGate(true,()->true,Set.of("v1"));
            var ownership=new com.aliyun.autowonder.dispatch.ExecutionOwnershipService(actualJdbc,new org.springframework.jdbc.datasource.DataSourceTransactionManager(db),new com.aliyun.autowonder.dispatch.ExecutionFenceVerifier(actualJdbc,signer,gate),signer,90);
            var worker=new com.aliyun.autowonder.dispatch.ExecutionWorkerAuthFilter.WorkerPrincipal(7,20,10,1,"credential");
            ownership.setRuntimeInstances(actualControl);
            org.springframework.test.util.ReflectionTestUtils.setField(ownership,"providerBindings",providers);
            var prepared=ownership.prepare(worker,90L,null,1);assertEquals(1,prepared.fence().workerGeneration().value());
            var unit=new com.aliyun.autowonder.dispatch.ExecutionOwnershipService.WorkerUnit("unit","invocation","boot","birth","/owned/cgroup",List.of("child"));
            var budget=new ExecutionBudget("reservation",prepared.instanceRef(),Decimal.of(20),Decimal.of(1),prepared.fence().executionEpoch(),new BudgetLimits(Decimal.of(1),Decimal.of(0),Decimal.of(1),Decimal.of(100),Decimal.of(100),Map.of()),List.of("/owned/execution"),List.of());
            var scope=new com.aliyun.autowonder.dispatch.ExecutionOwnershipService.ExecutionScope("reservation","/owned/execution","operation");
            ownership.attestPrepared(auth,new com.aliyun.autowonder.dispatch.ExecutionOwnershipService.PreparedAttestation(prepared.requestId(),prepared.fence(),prepared.controlFence(),unit,budget,scope));
            tx.executeWithoutResult(status->{ownership.consumePrepared(worker,prepared.requestId(),prepared.fence());actualJdbc.update("UPDATE dispatch SET status='DISPATCHED' WHERE id=90");});
            var original=ownership.claim(worker,prepared.requestId(),prepared.fence());
            assertEquals(prepared.fence(),original.grant().fence());
            var configService=new ExecutorLaunchConfigService(actualBindings,new ExecutorLaunchOptionsService(mock(ProviderModelCatalogService.class)));
            configService.configureManagedUpdates(actualInstances,actualJdbc,gate);
            var update=new com.aliyun.autowonder.executor.dto.UpdateExecutorLaunchConfigRequest();update.setVersion(1);update.setMemoryMode("none");update.setMaxConcurrentDispatches(3);update.setModel("auto");update.setReasoningEffort("medium");update.setContextWindow("260000");
            tx.executeWithoutResult(status->configService.updateConfig(20,7,update,7));
            assertEquals(5L,actualInstances.findById(7L,10L).getDesiredRevision());
            assertEquals("CLOSED",actualInstances.findById(7L,10L).getAdmissionState());
            assertThrows(RuntimeException.class,()->tx.executeWithoutResult(status->configService.updateConfig(20,7,update,7)));
            assertEquals(5L,actualInstances.findById(7L,10L).getDesiredRevision());
            assertThrows(IllegalStateException.class,()->ownership.prepare(worker,90L,null,1));
            assertEquals("CLOSED",tx.execute(status->actualControl.reportInventory(auth,new RuntimeInstanceService.InventoryReport(1,4,"r1","DEGRADED","{}",proof))).admissionState());
            assertEquals(1L,actualBindings.findManagedById(7L,20L).getObservedConfigVersion());
            var policyRequest=new com.aliyun.autowonder.executor.dto.UpdateExecutorLaunchConfigRequest();policyRequest.setVersion(2);policyRequest.setModelUpgradePolicy(new ModelUpgradePolicy());
            tx.executeWithoutResult(status->configService.updateModelUpgradePolicy(20,7,policyRequest,7));
            assertEquals(6L,actualInstances.findById(7L,10L).getDesiredRevision());assertEquals("CLOSED",actualInstances.findById(7L,10L).getAdmissionState());
            var continuing=ownership.renew(worker,original.grant());
            assertEquals(original.grant().fence(),continuing.grant().fence());
            assertEquals(1L,actualJdbc.queryForObject("SELECT execution_epoch FROM dispatch WHERE id=90",Long.class));
        }
    }

}
