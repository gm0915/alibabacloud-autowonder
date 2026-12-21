package com.aliyun.autowonder.runtimeinstance;

import static com.aliyun.autowonder.runtimeinstance.ManagedProtocol.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.aliyun.autowonder.executor.*;
import com.aliyun.autowonder.dispatch.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;

/** Actual operation/instance/executor SQL transactions, with authenticated local facts supplied at the private boundary. */
class RuntimeWorkerLifecycleMysqlTest {
    @org.junit.jupiter.api.Test void observedRestartTargetRequiresOpenInstanceAndTheExactAppliedGeneration() {
        var target = new RuntimeWorkerLifecycleService.Scope(Decimal.of(20),Decimal.of(4),Decimal.of(3),"RUNNING","RUNNING","WHEN_IDLE");
        var instance = new RuntimeInstanceDO(); instance.setId(10L);instance.setTenantId(7L);instance.setLifecycleState("READY");instance.setAdmissionState("OPEN");
        var binding = new com.aliyun.autowonder.executor.ExecutorDO();binding.setId(20L);binding.setTenantId(7L);binding.setRuntimeInstanceId(10L);
        binding.setManagementMode("managed");binding.setWorkerGeneration(5L);binding.setConfigVersion(3);
        assertFalse(RuntimeWorkerLifecycleService.observedRestartTarget(target,instance,binding));
        binding.setObservedConfigVersion(2L);assertFalse(RuntimeWorkerLifecycleService.observedRestartTarget(target,instance,binding));
        binding.setObservedConfigVersion(3L);binding.setWorkerGeneration(4L);assertFalse(RuntimeWorkerLifecycleService.observedRestartTarget(target,instance,binding));
        binding.setWorkerGeneration(5L);instance.setAdmissionState("CLOSED");assertFalse(RuntimeWorkerLifecycleService.observedRestartTarget(target,instance,binding));
        instance.setAdmissionState("OPEN");assertTrue(RuntimeWorkerLifecycleService.observedRestartTarget(target,instance,binding));
        binding.setWorkerGeneration(6L);binding.setConfigVersion(4);
        assertFalse(RuntimeWorkerLifecycleService.observedRestartTarget(target,instance,binding));
        binding.setObservedConfigVersion(4L);
        assertTrue(RuntimeWorkerLifecycleService.observedRestartTarget(target,instance,binding));
        binding.setRuntimeInstanceId(11L);
        assertFalse(RuntimeWorkerLifecycleService.observedRestartTarget(target,instance,binding));
    }

    final ObjectMapper json=new ObjectMapper().setSerializationInclusion(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL);
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"valid","malformed","inapplicable","partialMalformed","partialRollbackOnly"})
    void exactClosedTargetChangesGenerationOnceKeepsSiblingAndBootAndAcceptsOnlyCurrentPrivateConfiguration(String evolutionCase,@org.junit.jupiter.api.io.TempDir java.nio.file.Path keys) throws Exception {
        String suffix=UUID.randomUUID().toString().replace("-","").substring(0,12);
        org.junit.jupiter.api.Assumptions.assumeTrue(
                org.testcontainers.DockerClientFactory.instance().isDockerAvailable(),
                "Docker is required for real MySQL 8.4.4 integration semantics");
        try(var mysql=new org.testcontainers.containers.MySQLContainer<>(org.testcontainers.utility.DockerImageName.parse(System.getProperty("managed.mysql.image","mysql:8.4.4")).asCompatibleSubstituteFor("mysql"))
                .withDatabaseName("worker_"+suffix).withUsername("test").withPassword("test")
                .withCreateContainerCmdModifier(cmd->{cmd.withName("aw-worker-lifecycle-"+suffix);cmd.getHostConfig().withMemory(768L*1024*1024).withNanoCPUs(1000000000L);})) {
            mysql.start();var db=new org.springframework.jdbc.datasource.DriverManagerDataSource(mysql.getJdbcUrl(),mysql.getUsername(),mysql.getPassword());
            try(var connection=db.getConnection()) {
                org.springframework.jdbc.datasource.init.ScriptUtils.executeSqlScript(connection,new org.springframework.core.io.FileSystemResource("docs/autowonder-schema.sql"));
                org.springframework.jdbc.datasource.init.ScriptUtils.executeSqlScript(connection,new org.springframework.core.io.FileSystemResource("docs/migration/V158__provider_binding_identity.sql"));
            }
            var jdbc=new JdbcTemplate(db);var configuration=new org.apache.ibatis.session.Configuration();configuration.setMapUnderscoreToCamelCase(true);configuration.setDatabaseId("autowonder-source-aware");
            var factory=new org.mybatis.spring.SqlSessionFactoryBean();factory.setDataSource(db);factory.setConfiguration(configuration);
            factory.setMapperLocations(new org.springframework.core.io.ClassPathResource("mapping/ExecutorDao.xml"),new org.springframework.core.io.ClassPathResource("mapping/RuntimeInstanceDao.xml"),new org.springframework.core.io.ClassPathResource("mapping/RuntimeInstanceOperationDao.xml"),new org.springframework.core.io.ClassPathResource("mapping/DispatchCheckpointDao.xml"),new org.springframework.core.io.ClassPathResource("mapping/DispatchDao.xml"),new org.springframework.core.io.ClassPathResource("mapping/ArtifactDao.xml"),new org.springframework.core.io.ClassPathResource("mapping/BayesianEvidenceDao.xml"),new org.springframework.core.io.ClassPathResource("mapping/DispatchAiUsageDao.xml"),new org.springframework.core.io.ClassPathResource("mapping/AgentConversationUsageDao.xml"));
            var sql=new org.mybatis.spring.SqlSessionTemplate(factory.getObject());var bindings=sql.getMapper(ExecutorDao.class);var instances=sql.getMapper(RuntimeInstanceDao.class);var ops=sql.getMapper(RuntimeInstanceOperationDao.class);var actualDispatches=sql.getMapper(DispatchDao.class);var checkpointDao=sql.getMapper(DispatchCheckpointDao.class);
            var tx=new org.springframework.transaction.support.TransactionTemplate(new org.springframework.jdbc.datasource.DataSourceTransactionManager(db));
            var f=new FreshReadinessTest();f.setup();f.binding.setLaunchConfig("{\"memoryMode\":\"platform\",\"maxConcurrentDispatches\":5,\"workspaceRoot\":\"/owned/root\"}");var auth=f.auth;var boot=f.proof.bootRecord();
            var initialSnapshot=new WorkerSnapshot(Decimal.of(20),Decimal.of(1),"autowonder-install-worker-20-1.service","birth-old","/owned/root",Decimal.of(1),"IDLE",List.of(),List.of(),"install");
            var initialConfig=ManagedBindingConfiguration.of(f.binding);
            f.proof=new RuntimeReadinessVerifier.Readiness(f.proof.instanceRef(),f.proof.controlFence(),boot,List.of(new RuntimeReadinessVerifier.AppliedWorker(initialSnapshot,initialConfig.configVersion(),initialConfig.configRef(),initialConfig.configSha256())),f.proof.resources(),f.proof.proxy());
            jdbc.update("INSERT INTO runtime_instance(id,workspace_id,installation_id,workspace_authorization,manager_epoch,desired_revision,observed_revision,commit_revision,desired_release,admission_state,lifecycle_state) VALUES(10,7,'install','7',1,4,0,2,'r1','CLOSED','DEGRADED')");
            for(long id:List.of(20L,21L))jdbc.update("INSERT INTO executor(id,tenant_id,agent_id,name,token_ref,client_kind,launch_config,config_version,management_mode,runtime_instance_id,provider_id,provider_identity,desired_state,worker_generation) VALUES(?,7,30,'target','credential','QODER_CLI',?,1,'managed',10,'qoder',?,'READY',1)",id,f.binding.getLaunchConfig(),f.binding.getProviderIdentity());
            var manifest=new RuntimeReleaseController.SignedManifest(1,"r1","linux","arm64","https://invalid.example/artifact","a".repeat(64),"runtime",1,"fixture",List.of(),"signed-fixture");
            jdbc.update("UPDATE runtime_instance SET bootstrap_manifest=? WHERE id=10",json.writeValueAsString(manifest));
            f.committed.setReceipt(json.writeValueAsString(Map.of("receipt",Map.of("txId",f.committed.getRequestId(),
                    "targetDigest",manifest.digest(),"commitRevision",boot.revision(),"actualBootRecord",boot))));
            f.committed.setTenantId(7L);f.committed.setRuntimeInstanceId(10L);f.committed.setOperationType("UPGRADE");f.committed.setOpVersion(0L);f.committed.setFrozenInventory(json.writeValueAsString(Map.of("manifest",manifest)));ops.insert(f.committed);
            var releases=mock(RuntimeReleaseController.class);when(releases.validateRepairManifest(any(),anyString(),anyString(),anyString(),anyString())).thenAnswer(invocation->invocation.getArgument(0));
            var control=new RuntimeInstanceService(instances,bindings,new RuntimeCredentialService(),com.aliyun.autowonder.security.crypto.TestSecretCrypto.create(),mock(TokenService.class),new ManagedCompatibilityGate(true,()->true,Set.of("v1")),f.presence,releases);
            var lifecycle=new RuntimeWorkerLifecycleService(instances,bindings,ops,control,releases,jdbc,f.registry,f.presence);
            // Never-started source is rejected without acquiring an operation or closing an otherwise healthy instance.
            jdbc.update("UPDATE runtime_instance SET admission_state='OPEN' WHERE id=10");
            assertThrows(IllegalStateException.class,()->tx.execute(status->lifecycle.restart(bindings.findManagedById(7L,20L),1,"","never-started")));
            assertNull(instances.findById(7L,10L).getActiveOperationId());assertEquals("OPEN",instances.findById(7L,10L).getAdmissionState());
            // The source cache is produced only from a successful real readiness verifier, not an onboarding or heartbeat boolean.
            control.setReadinessVerifier(new RuntimeReadinessVerifier(ops,bindings,f.registry,f.presence,f.providers,jdbc));
            // Sibling is STOPPED and intentionally remains stopped through target maintenance.
            jdbc.update("UPDATE executor SET desired_state='STOPPED' WHERE id=21");
            assertEquals("OPEN",tx.execute(status->control.reportInventory(auth,new RuntimeInstanceService.InventoryReport(1,4,"r1","DEGRADED","{}",f.proof))).admissionState());
            var configService=new ExecutorLaunchConfigService(bindings,new ExecutorLaunchOptionsService(mock(ProviderModelCatalogService.class)));
            configService.configureManagedUpdates(instances,jdbc,new ManagedCompatibilityGate(true,()->true,Set.of("v1")));
            configService.configureManagedControl(control,ops);
            var incompatible=new com.aliyun.autowonder.executor.dto.UpdateExecutorLaunchConfigRequest();incompatible.setVersion(1);incompatible.setMemoryMode("none");incompatible.setWorkspaceRoot("relative/root");
            assertThrows(com.aliyun.autowonder.common.error.BizException.class,()->tx.executeWithoutResult(status->configService.updateConfig(20,7,incompatible,9)));
            assertEquals(1,bindings.findManagedById(7L,20L).getConfigVersion());assertEquals(4L,instances.findById(7L,10L).getDesiredRevision());assertEquals("OPEN",instances.findById(7L,10L).getAdmissionState());
            byte[] key=new byte[32];Arrays.fill(key,(byte)19);var keyFile=keys.resolve("signing-key");java.nio.file.Files.write(keyFile,key);
            var signer=new ManagedExecutionGrant(keyFile.toString(),"");lifecycle.setResultProofs(signer);
            var fenceVerifier=new ExecutionFenceVerifier(jdbc,signer,new ManagedCompatibilityGate(true,()->true,Set.of("v1")));
            fenceVerifier.configureTransactions(new org.springframework.jdbc.datasource.DataSourceTransactionManager(db));
            var ownership=new ExecutionOwnershipService(jdbc,new org.springframework.jdbc.datasource.DataSourceTransactionManager(db),fenceVerifier,signer,90);
            ownership.setRuntimeInstances(control);org.springframework.test.util.ReflectionTestUtils.setField(ownership,"providerBindings",f.providers);
            jdbc.update("INSERT INTO dispatch(id,tenant_id,source_type,workitem_id,agent_id,status,attempt,idempotency_key) VALUES(90,7,'SCHEDULED_TASK_RUN',99,30,'PACKAGING',1,'original-pending')");
            var oldWorker=new ExecutionWorkerAuthFilter.WorkerPrincipal(7,20,10,1,"credential");
            var execution=ownership.prepare(oldWorker,90L,null,1);
            String sourceUnit="autowonder-install-worker-20-1.service";
            var unit=new ExecutionOwnershipService.WorkerUnit(sourceUnit,"invocation","boot","birth-old","/owned/"+sourceUnit,List.of("child"));
            var budget=new ExecutionBudget("reservation",execution.instanceRef(),Decimal.of(20),Decimal.of(1),execution.fence().executionEpoch(),new BudgetLimits(Decimal.of(1),Decimal.of(0),Decimal.of(1),Decimal.of(100),Decimal.of(100),Map.of()),List.of("/owned/execution"),List.of());
            var executionScope=new ExecutionOwnershipService.ExecutionScope("reservation","/owned/execution","operation");
            ownership.attestPrepared(auth,new ExecutionOwnershipService.PreparedAttestation(execution.requestId(),execution.fence(),execution.controlFence(),unit,budget,executionScope));
            tx.executeWithoutResult(status->{ownership.consumePrepared(oldWorker,execution.requestId(),execution.fence());jdbc.update("UPDATE dispatch SET status='DISPATCHED' WHERE id=90");});
            var original=ownership.claim(oldWorker,execution.requestId(),execution.fence());
            var nativeTransport=new NativeTransportService(fenceVerifier,signer,bindings,f.providers,jdbc);
            var epochOneNative=nativeRef(execution.instanceRef(),oldWorker,unit,ProviderBindingPolicy.identity(bindings.findManagedById(7L,20L)),"epoch-one");
            jdbc.update("UPDATE executor SET desired_state='NO_NEW_ASSIGNMENTS' WHERE id=20");
            var epochOnePermit=tx.execute(status->nativeTransport.admit(oldWorker,new NativeTransportProtocol.AdmitRequest(original.grant(),original.reservationId(),epochOneNative)));
            assertEquals(epochOneNative,epochOnePermit.nativeLifetimeRef());assertEquals(1L,jdbc.queryForObject("SELECT execution_epoch FROM dispatch WHERE id=90",Long.class));
            jdbc.update("INSERT INTO dispatch(id,tenant_id,source_type,workitem_id,agent_id,status,attempt,idempotency_key) VALUES(95,7,'SCHEDULED_TASK_RUN',105,30,'PACKAGING',1,'never-admitted-native')");
            assertThrows(IllegalStateException.class,()->ownership.prepare(oldWorker,95L,null,1));
            var unownedFence=new ExecutionFence(Decimal.of(20),Decimal.of(1),Decimal.of(1),Decimal.of(95),null,Decimal.of(1));
            var notAdmitted=signer.issue(execution.instanceRef(),unownedFence,"not-consumed",java.time.Instant.now().plusSeconds(30));
            assertThrows(SecurityException.class,()->tx.execute(status->nativeTransport.admit(oldWorker,new NativeTransportProtocol.AdmitRequest(notAdmitted,"not-consumed",epochOneNative))));
            jdbc.update("INSERT INTO agent_conversation(id,tenant_id,agent_id,channel,channel_conversation_id,executor_id) VALUES(501,7,30,'PLATFORM_ASSISTANT','fresh-native-denied',20)");jdbc.update("INSERT INTO agent_conversation_turn(id,tenant_id,conversation_id,direction,status,dispatch_attempt) VALUES(502,7,501,'IN','PROCESSING',1)");
            assertThrows(IllegalStateException.class,()->ownership.prepare(oldWorker,null,502L,1));
            jdbc.update("UPDATE executor SET desired_state='STOPPED' WHERE id=20");assertThrows(SecurityException.class,()->tx.execute(status->nativeTransport.admit(oldWorker,new NativeTransportProtocol.AdmitRequest(original.grant(),original.reservationId(),epochOneNative))));jdbc.update("UPDATE executor SET desired_state='READY' WHERE id=20");
            var memoryWrites=new ManagedWriteGuard(fenceVerifier);var memory=new com.aliyun.autowonder.memory.store.ManagedMemoryContinuationService(jdbc,memoryWrites);
            org.springframework.test.util.ReflectionTestUtils.setField(ownership,"memoryContinuations",memory);
            var identity=new com.aliyun.autowonder.mcp.McpAccessTokenService.ManagedExecution(execution.instanceRef(),execution.fence());
            var principal=new com.aliyun.autowonder.mcp.DispatchMcpTokenService.DispatchPrincipal(7,9,90,30L,com.aliyun.autowonder.access.WorkspaceAccessLevel.READ_WRITE,identity);
            var memoryOwner=new com.aliyun.autowonder.memory.store.ManagedMemoryContinuationService.Owner(identity,executionScope,30,"lease","lease",false,null);
            jdbc.update("INSERT INTO memory_store(id,tenant_id,scope,owner_ref,name,maintenance_lease_owner,maintenance_managed_owner) VALUES(50,7,'AGENT',30,'memory','lease',?)",json.writeValueAsString(memoryOwner));
            String capsuleSha=ManagedGenerationReceiptVerifier.sha(original.resultOriginCapsule());
            var unsettled=ownership.continuations(oldWorker,null,"0",execution.fence(),capsuleSha);
            assertEquals(1,unsettled.claims().size());assertFalse(unsettled.claims().getFirst().settled());assertFalse(unsettled.claims().getFirst().acceptedStop());
            assertThrows(SecurityException.class,()->ownership.continuations(oldWorker,null,"0",execution.fence(),"a".repeat(64)));
            assertThrows(SecurityException.class,()->tx.executeWithoutResult(status->memory.maintenanceReleased(principal,50,"foreign-lease")));
            assertFalse(tx.execute(status->memory.readback(signer.verifyResultOrigin(original.resultOriginCapsule()),0)).claims().getFirst().settled());
            jdbc.update("INSERT INTO dispatch(id,tenant_id,source_type,workitem_id,agent_id,status,attempt,idempotency_key) VALUES(91,7,'SCHEDULED_TASK_RUN',100,30,'PACKAGING',1,'original-recovery')");
            var recoverable=ownership.prepare(oldWorker,91L,null,1);
            var recoveryBudget=new ExecutionBudget("recovery-reservation",recoverable.instanceRef(),Decimal.of(20),Decimal.of(1),recoverable.fence().executionEpoch(),budget.limits(),List.of("/owned/recovery"),List.of());
            var recoveryScope=new ExecutionOwnershipService.ExecutionScope("recovery-reservation","/owned/recovery","recovery-operation");
            ownership.attestPrepared(auth,new ExecutionOwnershipService.PreparedAttestation(recoverable.requestId(),recoverable.fence(),recoverable.controlFence(),unit,recoveryBudget,recoveryScope));
            tx.executeWithoutResult(status->{ownership.consumePrepared(oldWorker,recoverable.requestId(),recoverable.fence());jdbc.update("UPDATE dispatch SET status='DISPATCHED' WHERE id=91");});
            var originalRecovery=ownership.claim(oldWorker,recoverable.requestId(),recoverable.fence());
            ownership.attestStopped(auth,new ExecutionOwnershipService.StopAttestation(recoverable.controlFence(),new ExecutionOwnershipService.StopReceipt("recovery-original-stop",recoverable.fence(),unit,"CONFIRMED_STOPPED",true,true,List.of("child"),java.time.Instant.now().toString(),recoveryScope,true,true,true,"c".repeat(64))));
            var extraExecutions=new java.util.ArrayList<ExecutionFence>();var extraProofs=new java.util.HashMap<Long,ManagedExecutionGrant.Verified>();
            for(long id:List.of(92L,93L,94L)) {
                jdbc.update("INSERT INTO dispatch(id,tenant_id,source_type,workitem_id,agent_id,status,attempt,idempotency_key) VALUES(?,7,'SCHEDULED_TASK_RUN',?,30,'PACKAGING',1,?)",id,id+9,"receipt-"+id);
                var prep=ownership.prepare(oldWorker,id,null,1);var receiptScope=new ExecutionOwnershipService.ExecutionScope("receipt-"+id,"/owned/receipt"+id,"operation-"+id);
                var receiptBudget=new ExecutionBudget("receipt-"+id,prep.instanceRef(),Decimal.of(20),Decimal.of(1),prep.fence().executionEpoch(),budget.limits(),List.of(receiptScope.executionRoot()),List.of());
                ownership.attestPrepared(auth,new ExecutionOwnershipService.PreparedAttestation(prep.requestId(),prep.fence(),prep.controlFence(),unit,receiptBudget,receiptScope));
                tx.executeWithoutResult(status->{ownership.consumePrepared(oldWorker,prep.requestId(),prep.fence());jdbc.update("UPDATE dispatch SET status='DISPATCHED' WHERE id=?",id);});
                extraProofs.put(id,ownership.claim(oldWorker,prep.requestId(),prep.fence()));extraExecutions.add(prep.fence());
                ownership.attestStopped(auth,new ExecutionOwnershipService.StopAttestation(prep.controlFence(),new ExecutionOwnershipService.StopReceipt("receipt-stop-"+id,prep.fence(),unit,"CONFIRMED_STOPPED",true,true,List.of("child"),java.time.Instant.now().toString(),receiptScope,true,true,true,"e".repeat(64))));
            }
            // The real mapper intentionally preserves its legacy field set; managed owner fields are absent.
            assertNull(actualDispatches.findById(94L).getExecutionEpoch());assertNull(actualDispatches.findById(94L).getOwnerWorkerGeneration());
            var currentAuthorization=new ManagedResultAuthorizationService(signer,fenceVerifier);var currentStore=new DispatchResultStore(jdbc,new org.springframework.jdbc.datasource.DataSourceTransactionManager(db));var currentBusiness=mock(DispatchService.class);
            when(currentBusiness.onResult(7L,20L,94,false,null,"current original",false,false,null)).thenAnswer(call->{jdbc.update("UPDATE dispatch SET status='FAILED' WHERE id=94");return true;});
            var currentCoordinator=new DispatchResultCoordinator(currentStore,actualDispatches,currentBusiness,mock(DispatchCheckpointService.class),mock(DispatchPauseService.class),mock(DispatchRecoveryService.class),mock(HandoffService.class),mock(com.aliyun.autowonder.guidance.GuidanceService.class),mock(com.aliyun.autowonder.guidance.InteractionWorkflowService.class),mock(com.aliyun.autowonder.scheduledtask.compat.ScheduledTaskCapabilityGuard.class));
            org.springframework.test.util.ReflectionTestUtils.setField(currentCoordinator,"resultAuthorizations",currentAuthorization);
            var currentFrame=com.aliyun.autowonder.json.JSON.parseObject("{\"type\":\"TASK_RESULT\",\"dispatchId\":94,\"resultProtocolVersion\":2,\"success\":false,\"error\":\"current original\"}");currentFrame.put("resultId",UUID.randomUUID().toString());
            var currentSource=extraProofs.get(94L);
            var currentAck=currentAuthorization.withBinding(oldWorker,currentSource.resultOriginCapsule(),null,()->currentCoordinator.handle(7,20,currentFrame));assertEquals("ACCEPTED",currentAck.ack().getString("disposition"),currentAck.ack().toJSONString());
            assertEquals(com.aliyun.autowonder.json.JSON.parseObject(currentAck.ack().toJSONString()),currentAuthorization.withBinding(oldWorker,currentSource.resultOriginCapsule(),null,()->currentCoordinator.handle(7,20,currentFrame)).ack());
            var originalCurrent=signer.verifyResultOrigin(currentSource.resultOriginCapsule());var oldFence=originalCurrent.fence();
            var unowned=new ManagedResultOrigin(originalCurrent.instanceRef(),new ExecutionFence(oldFence.executorId(),oldFence.workerGeneration(),Decimal.of(2),oldFence.dispatchId(),null,oldFence.attempt()),originalCurrent.executionScope(),originalCurrent.deliveryRoundId(),originalCurrent.snapshotSha256(),originalCurrent.providerConfigSha256());
            var unseen=new com.aliyun.autowonder.json.JSONObject(currentFrame);unseen.put("resultId",UUID.randomUUID().toString());
            assertEquals("STALE_EXECUTION_OWNER",currentAuthorization.withBinding(oldWorker,signer.issueResultOrigin(unowned),null,()->currentCoordinator.handle(7,20,unseen)).ack().getString("reasonCode"));
            verify(currentBusiness,times(1)).onResult(7L,20L,94,false,null,"current original",false,false,null);
            jdbc.update("UPDATE dispatch SET status='PAUSING' WHERE id=93");
            var completionSource=extraProofs.get(92L);var pauseSource=extraProofs.get(93L);
            String completionSha=ManagedGenerationReceiptVerifier.sha(completionSource.resultOriginCapsule()),pauseSha=ManagedGenerationReceiptVerifier.sha(pauseSource.resultOriginCapsule());
            byte[] completionArchive=checkpointArchive();String archiveSha=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(completionArchive));
            var futureResult=com.aliyun.autowonder.json.JSON.parseObject("{\"type\":\"TASK_RESULT\",\"dispatchId\":92,\"resultProtocolVersion\":2,\"success\":true,\"resultSummary\":\"candidate original\",\"checkpointSeq\":789}");
            futureResult.put("resultId",UUID.randomUUID().toString());futureResult.put("checkpointSha256","sha256:"+archiveSha);
            // This original candidate projection precedes first upload/outbox publication; no local outbox is fabricated.
            var pendingCheckpoints=List.of(new RuntimeWorkerLifecycleService.PendingCompletionCheckpoint(completionSha,futureResult.getString("resultId"),Decimal.of(789),archiveSha,Decimal.of(completionArchive.length),"qoder","original-session","original-runtime","original-step"));
            byte[] memoryBytes="{\"entries\":[{\"type\":\"memory\",\"title\":\"original learning\",\"content\":\"original contents\"}]}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            byte[] usageBytes="{\"usage\":[{\"provider\":\"qoder\",\"model\":\"original\",\"input_tokens\":17,\"output_tokens\":3}]}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            byte[] evolutionBytes="{\"candidates\":[{\"assetType\":\"SKILL\",\"assetId\":9,\"taskPatternKey\":\"repo:original\",\"rawOutcome\":\"FAIL\",\"suggestedPatch\":{\"mode\":\"UPDATE\"}}]}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            if(evolutionCase.startsWith("partial")) {
                var originalDelta=com.aliyun.autowonder.json.JSON.parseObject(new String(evolutionBytes,java.nio.charset.StandardCharsets.UTF_8));
                var originalCandidate=originalDelta.getJSONArray("candidates").getJSONObject(0);
                var second=new com.aliyun.autowonder.json.JSONObject(originalCandidate);second.put("assetId",10);
                originalDelta.getJSONArray("candidates").add(evolutionCase.equals("partialMalformed")?Map.of():second);
                evolutionBytes=com.aliyun.autowonder.json.JSON.toJSONString(originalDelta).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            }
            if(evolutionCase.equals("malformed"))evolutionBytes="{invalid original JSON".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            if(evolutionCase.equals("inapplicable"))evolutionBytes="{\"candidates\":[{}]}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            var publicationBytes=List.of(memoryBytes,usageBytes,evolutionBytes);
            var publicationPaths=List.of("artifacts/output/learning_delta/memory_delta.json","observability/usage.json","artifacts/output/learning_delta/evolution_delta.json");
            var pendingPublications=new ArrayList<RuntimeWorkerLifecycleService.PendingCompletionPublication>();
            for(int index=0;index<publicationBytes.size();index++) {
                byte[] bytes=publicationBytes.get(index);String digest=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
                var meta=Map.<String,Object>of("path",publicationPaths.get(index),"sha256","sha256:"+digest,"sizeBytes",bytes.length);
                pendingPublications.add(new RuntimeWorkerLifecycleService.PendingCompletionPublication(completionSha,futureResult.getString("resultId"),publicationPaths.get(index),digest,Decimal.of(bytes.length),"7:101:92:1",WorkerPendingPayloadDigest.publicationMetadataDigest(meta)));
            }
            var pauseFailed=com.aliyun.autowonder.json.JSON.parseObject("{\"type\":\"TASK_PAUSE_FAILED\",\"dispatchId\":93,\"error\":\"original pause failure\"}");
            var paused=com.aliyun.autowonder.json.JSON.parseObject("{\"type\":\"TASK_PAUSED\",\"dispatchId\":93,\"checkpointSeq\":890,\"checkpointSha256\":\"sha256:"+archiveSha+"\"}");
            var taskReceipts=List.of(new RuntimeWorkerLifecycleService.PendingTaskReceipt(pauseSha,WorkerPendingPayloadDigest.taskReceiptDigest(pauseFailed)),new RuntimeWorkerLifecycleService.PendingTaskReceipt(pauseSha,WorkerPendingPayloadDigest.taskReceiptDigest(paused)));
            jdbc.update("INSERT INTO agent_conversation(id,tenant_id,agent_id,channel,channel_conversation_id,executor_id) VALUES(180,7,30,'PLATFORM_ASSISTANT','original',20)");
            jdbc.update("INSERT INTO agent_conversation_turn(id,tenant_id,conversation_id,direction,status,dispatch_attempt) VALUES(190,7,180,'IN','PROCESSING',1)");
            var conversation=ownership.prepare(oldWorker,null,190L,1);
            var conversationBudget=new ExecutionBudget("conversation-reservation",conversation.instanceRef(),Decimal.of(20),Decimal.of(1),conversation.fence().executionEpoch(),budget.limits(),List.of("/owned/conversation"),List.of());
            var conversationScope=new ExecutionOwnershipService.ExecutionScope("conversation-reservation","/owned/conversation","conversation-operation");
            ownership.attestPrepared(auth,new ExecutionOwnershipService.PreparedAttestation(conversation.requestId(),conversation.fence(),conversation.controlFence(),unit,conversationBudget,conversationScope));
            tx.executeWithoutResult(status->ownership.consumePrepared(oldWorker,conversation.requestId(),conversation.fence()));
            var originalConversation=ownership.claim(oldWorker,conversation.requestId(),conversation.fence());
            ownership.attestStopped(auth,new ExecutionOwnershipService.StopAttestation(conversation.controlFence(),new ExecutionOwnershipService.StopReceipt("conversation-original-stop",conversation.fence(),unit,"CONFIRMED_STOPPED",true,true,List.of("child"),java.time.Instant.now().toString(),conversationScope,true,true,true,"d".repeat(64))));
            String conversationSha=ManagedGenerationReceiptVerifier.sha(originalConversation.resultOriginCapsule());
            var conversationFrame=com.aliyun.autowonder.json.JSON.parseObject("{\"type\":\"CONVERSATION_TURN_ACK\",\"conversationId\":180,\"turnId\":190,\"dispatchAttempt\":1,\"status\":\"SUCCESS\"}");
            conversationFrame.put("resultOriginCapsule",originalConversation.resultOriginCapsule());
            var conversationReceipts=List.of(new RuntimeWorkerLifecycleService.PendingConversationReceipt(conversationSha,WorkerPendingPayloadDigest.conversationDigest(conversationFrame)));
            var stopped=new ExecutionOwnershipService.StopReceipt("original-stop",execution.fence(),unit,"CONFIRMED_STOPPED",true,true,List.of("child"),java.time.Instant.now().toString(),executionScope,true,true,true,"b".repeat(64));
            ownership.attestStopped(auth,new ExecutionOwnershipService.StopAttestation(execution.controlFence(),stopped));
            var sealed=ownership.continuations(oldWorker,null,"0",execution.fence(),capsuleSha);
            assertEquals(1,sealed.claims().size());assertTrue(sealed.claims().getFirst().acceptedStop());assertFalse(sealed.claims().getFirst().settled());

            var origin=signer.verifyResultOrigin(original.resultOriginCapsule());
            String originSha=ManagedGenerationReceiptVerifier.sha(original.resultOriginCapsule());
            var frame=com.aliyun.autowonder.json.JSON.parseObject("{\"type\":\"TASK_RESULT\",\"dispatchId\":90,\"resultProtocolVersion\":2,\"success\":false,\"error\":\"failure\"}");
            frame.put("resultId",UUID.randomUUID().toString());
            var pendingOrigins=List.of(new RuntimeWorkerLifecycleService.PendingOrigin(execution.fence(),originSha),new RuntimeWorkerLifecycleService.PendingOrigin(conversation.fence(),conversationSha),new RuntimeWorkerLifecycleService.PendingOrigin(completionSource.grant().fence(),completionSha),new RuntimeWorkerLifecycleService.PendingOrigin(pauseSource.grant().fence(),pauseSha));
            var pendingResults=List.of(new RuntimeWorkerLifecycleService.PendingResult(execution.fence(),originSha,frame.getString("resultId"),WorkerPendingPayloadDigest.digest(frame)),new RuntimeWorkerLifecycleService.PendingResult(completionSource.grant().fence(),completionSha,futureResult.getString("resultId"),WorkerPendingPayloadDigest.digest(futureResult)));
            var dispatchNativeScopes=List.of(
                    new RuntimeWorkerLifecycleService.PendingNativeUsage(originSha,"1".repeat(64),"original-call-1","original-session","2".repeat(64)),
                    new RuntimeWorkerLifecycleService.PendingNativeUsage(originSha,"1".repeat(64),"original-call-2","original-session","3".repeat(64)));
            var conversationNativeScopes=List.of(
                    new RuntimeWorkerLifecycleService.PendingNativeUsage(conversationSha,"4".repeat(64),"conversation-call-1","conversation-session","5".repeat(64)),
                    new RuntimeWorkerLifecycleService.PendingNativeUsage(conversationSha,"4".repeat(64),"conversation-call-2","conversation-session","6".repeat(64)));
            var nativeScopes=new ArrayList<RuntimeWorkerLifecycleService.PendingNativeUsage>();
            nativeScopes.addAll(dispatchNativeScopes);nativeScopes.addAll(conversationNativeScopes);
            String cached=instances.findById(7L,10L).getCapabilities();assertTrue(cached.contains("processBirthId"));
            var op=tx.execute(status->lifecycle.restart(bindings.findManagedById(7L,20L),1,"WHEN_IDLE","target-restart"));
            var blockedConfig=new com.aliyun.autowonder.executor.dto.UpdateExecutorLaunchConfigRequest();blockedConfig.setVersion(1);blockedConfig.setMemoryMode("none");
            assertThrows(com.aliyun.autowonder.common.error.BizException.class,()->tx.executeWithoutResult(status->configService.updateConfig(20,7,blockedConfig,9)));
            assertEquals(1,bindings.findManagedById(7L,20L).getConfigVersion());
            assertEquals("RESTART",op.getOperationType());assertEquals("CLOSED",instances.findById(7L,10L).getAdmissionState());
            jdbc.update("UPDATE runtime_instance_operation SET phase='DRAINING' WHERE id=?",op.getId());
            var source=new WorkerSnapshot(Decimal.of(20),Decimal.of(1),sourceUnit,"birth-old","/owned/root",Decimal.of(1),"STOPPED",List.of(execution.fence(),recoverable.fence(),conversation.fence(),extraExecutions.get(0),extraExecutions.get(1),extraExecutions.get(2)),List.of(),"install");
            var closed=new RuntimeInstanceOperationService.ClosedWorker(source,true,true,true);
            assertThrows(SecurityException.class,()->tx.execute(status->lifecycle.prepare(auth,op.getRequestId(),1,List.of(new RuntimeInstanceOperationService.ClosedWorker(source,false,true,true)),boot,unit,null,pendingOrigins,pendingResults,conversationReceipts,pendingCheckpoints,taskReceipts,pendingPublications,nativeScopes)));
            assertEquals(1L,bindings.findManagedById(7L,20L).getWorkerGeneration());
            var foreignRoot=new WorkerSnapshot(source.executorId(),source.generation(),source.unitId(),source.processBirthId(),"/foreign/root",source.storageRevision(),source.state(),source.executions(),source.pins(),source.proxyScope());
            assertThrows(SecurityException.class,()->tx.execute(status->lifecycle.prepare(auth,op.getRequestId(),1,List.of(new RuntimeInstanceOperationService.ClosedWorker(foreignRoot,true,true,true)),boot,unit,null,pendingOrigins,pendingResults,conversationReceipts,pendingCheckpoints,taskReceipts,pendingPublications,nativeScopes)));
            var prepared=tx.execute(status->lifecycle.prepare(auth,op.getRequestId(),1,List.of(closed),boot,unit,null,pendingOrigins,pendingResults,conversationReceipts,pendingCheckpoints,taskReceipts,pendingPublications,nativeScopes));
            assertEquals(2,prepared.workerGeneration().value());assertEquals(5,prepared.controlFence().desiredRevision().value());
            var duplicate=tx.execute(status->lifecycle.prepare(auth,op.getRequestId(),1,List.of(closed),boot,unit,null,pendingOrigins,pendingResults,conversationReceipts,pendingCheckpoints,taskReceipts,pendingPublications,nativeScopes));
            assertEquals(prepared,duplicate);assertEquals(2L,bindings.findManagedById(7L,20L).getWorkerGeneration());assertEquals(1L,bindings.findManagedById(7L,21L).getWorkerGeneration());assertEquals("STOPPED",bindings.findManagedById(7L,21L).getDesiredState());
            assertThrows(IllegalStateException.class,()->tx.execute(status->lifecycle.prepare(auth,op.getRequestId(),2,List.of(closed),boot,unit,null,pendingOrigins,pendingResults,conversationReceipts,pendingCheckpoints,taskReceipts,pendingPublications,nativeScopes)));
            jdbc.update("UPDATE runtime_instance_operation SET phase='VERIFYING' WHERE id=?",op.getId());
            var candidate=new WorkerSnapshot(Decimal.of(20),Decimal.of(2),"autowonder-install-worker-20-2.service","birth-new","/owned/root",Decimal.of(1),"IDLE",List.of(),List.of(),"install");
            var cfg=ManagedBindingConfiguration.of(bindings.findManagedById(7L,20L));
            var receipt=new RuntimeInstanceOperationService.CandidateReceipt(op.getRequestId(),manifest.digest(),Decimal.of(2),boot,List.of(),List.of(closed),List.of(candidate),boot,List.of(),List.of(),List.of(new RuntimeReadinessVerifier.AppliedWorker(candidate,cfg.configVersion(),cfg.configRef(),cfg.configSha256())));
            var proof=new RuntimeInstanceOperationService.CommitProof(op.getRequestId(),Decimal.of(1),receipt);
            assertThrows(IllegalStateException.class,()->tx.execute(status->lifecycle.complete(auth,proof))); // stale generation WS is not proof
            f.online(Set.of(),Set.of(),2L);
            var ack=tx.execute(status->lifecycle.complete(auth,proof));assertEquals("COMMITTED",ack.phase());assertEquals(2,ack.controlFence().commitRevision().value());
            assertNull(instances.findById(7L,10L).getActiveOperationId());assertEquals("CLOSED",instances.findById(7L,10L).getAdmissionState());
            assertEquals(ack,tx.execute(status->lifecycle.complete(auth,proof)));assertEquals(2L,bindings.findManagedById(7L,20L).getWorkerGeneration());
            assertNotNull(ManagedGenerationReceiptVerifier.transition(ops.findByRequest(7L,10L,op.getRequestId()),20));
            String previous=op.getRequestId();WorkerSnapshot current=candidate;
            for(int i=0;i<17;i++) {
                long generation=current.generation().value();String request="recover-"+i;
                var nextOp=tx.execute(status->lifecycle.request(auth,new RuntimeInstanceOperationService.OperationRequest(request,"RECOVER",manifest.releaseKey(),manifest.digest(),1L,Decimal.of(20),Decimal.of(generation),Decimal.of(1),""),false));
                jdbc.update("UPDATE runtime_instance_operation SET phase='DRAINING' WHERE id=?",nextOp.getId());
                var nextSource=current;var nextClosed=new RuntimeInstanceOperationService.ClosedWorker(nextSource,true,true,true);
                var nextUnit=new ExecutionOwnershipService.WorkerUnit(nextSource.unitId(),"invocation-"+generation,"boot",nextSource.processBirthId(),"/owned/"+nextSource.unitId(),List.of());
                String predecessor=previous;
                if(i==0) {
                    assertThrows(SecurityException.class,()->tx.execute(status->lifecycle.prepare(auth,request,1,List.of(nextClosed),boot,nextUnit,predecessor,pendingOrigins,pendingResults,conversationReceipts,pendingCheckpoints,taskReceipts,pendingPublications,List.of(dispatchNativeScopes.getFirst()))));
                    assertEquals(generation,bindings.findManagedById(7L,20L).getWorkerGeneration());
                }
                tx.execute(status->lifecycle.prepare(auth,request,1,List.of(nextClosed),boot,nextUnit,predecessor,pendingOrigins,pendingResults,conversationReceipts,pendingCheckpoints,taskReceipts,pendingPublications,nativeScopes));
                jdbc.update("UPDATE runtime_instance_operation SET phase='VERIFYING' WHERE id=?",nextOp.getId());
                current=new WorkerSnapshot(Decimal.of(20),Decimal.of(generation+1),"autowonder-install-worker-20-"+(generation+1)+".service","birth-"+(generation+1),"/owned/root",Decimal.of(1),"IDLE",List.of(),List.of(),"install");
                var next=current;f.online(Set.of(),Set.of(),generation+1);
                var nextReceipt=new RuntimeInstanceOperationService.CandidateReceipt(request,manifest.digest(),Decimal.of(2),boot,List.of(),List.of(nextClosed),List.of(next),boot,List.of(),List.of(),List.of(new RuntimeReadinessVerifier.AppliedWorker(next,cfg.configVersion(),cfg.configRef(),cfg.configSha256())));
                tx.execute(status->lifecycle.complete(auth,new RuntimeInstanceOperationService.CommitProof(request,Decimal.of(1),nextReceipt)));
                previous=request;
            }
            assertEquals(19L,bindings.findManagedById(7L,20L).getWorkerGeneration());
            var generations=new ManagedGenerationReceiptVerifier(ops);var successor=new ExecutionWorkerAuthFilter.WorkerPrincipal(7,20,10,19,"credential");
            String reference="worker:"+previous;
            assertTrue(generations.verify(successor,origin,reference,original.resultOriginCapsule()));
            assertFalse(generations.verify(successor,origin,"worker:"+op.getRequestId(),original.resultOriginCapsule()));
            fenceVerifier.setGenerationReceipts(generations);
            var usageDao=mock(com.aliyun.autowonder.aiusage.DispatchAiUsageDao.class);var usageDispatches=mock(DispatchDao.class);
            var usageDispatch=new DispatchDO();usageDispatch.setId(90L);usageDispatch.setTenantId(7L);usageDispatch.setAgentId(30L);usageDispatch.setWorkitemId(99L);usageDispatch.setExecutorId(20L);
            when(usageDispatches.findByIdForUpdate(7L,90L)).thenReturn(usageDispatch);
            var usageService=new com.aliyun.autowonder.aiusage.DispatchAiUsageService(usageDao,usageDispatches,mock(com.aliyun.autowonder.artifact.ArtifactDao.class),mock(com.aliyun.autowonder.storage.ObjectStorage.class));
            org.springframework.test.util.ReflectionTestUtils.setField(usageService,"executionFences",fenceVerifier);
            var changedUsage=new com.aliyun.autowonder.aiusage.dto.TaskUsageReportRequest.TaskUsageEntry();changedUsage.setProvider("qoder");changedUsage.setModel("original");changedUsage.setInputTokens(123456L);changedUsage.setCredits(42.0);
            var receiptRequest=new org.springframework.mock.web.MockHttpServletRequest();receiptRequest.addHeader(ManagedGenerationReceiptVerifier.HEADER,reference);
            org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(new org.springframework.web.context.request.ServletRequestAttributes(receiptRequest));
            try {
                assertThrows(SecurityException.class,()->usageService.recordManagedTaskUsage(successor,90,original.resultOriginCapsule(),List.of(changedUsage)));
                verifyNoInteractions(usageDao);
                var actualUsageService=new com.aliyun.autowonder.aiusage.DispatchAiUsageService(
                        sql.getMapper(com.aliyun.autowonder.aiusage.DispatchAiUsageDao.class),actualDispatches,
                        mock(com.aliyun.autowonder.artifact.ArtifactDao.class),mock(com.aliyun.autowonder.storage.ObjectStorage.class));
                org.springframework.test.util.ReflectionTestUtils.setField(actualUsageService,"executionFences",fenceVerifier);
                var beforeFees=jdbc.queryForMap("SELECT status,attempt,owner_worker_generation,execution_epoch,error,result_summary FROM dispatch WHERE id=90");
                var nativeEntry=new com.aliyun.autowonder.aiusage.dto.TaskUsageReportRequest.TaskUsageEntry();
                nativeEntry.setProvider("qoder");nativeEntry.setModel("actual-model");nativeEntry.setStepId("original-step");
                for(double cumulative:new double[]{0.4,1.0,1.0,0.6}) {
                    nativeEntry.setCredits(cumulative);
                    assertEquals(1,actualUsageService.recordManagedNativeTaskUsage(successor,90,original.resultOriginCapsule(),dispatchNativeScopes,List.of(nativeEntry)));
                }
                var storedFees=jdbc.queryForMap("SELECT credits,total_tokens,raw_json FROM dispatch_ai_usage WHERE tenant_id=7 AND dispatch_id=90 AND step_id='original-step'");
                assertEquals(0,java.math.BigDecimal.ONE.compareTo((java.math.BigDecimal)storedFees.get("credits")));
                assertEquals(0L,((Number)storedFees.get("total_tokens")).longValue());
                assertEquals(beforeFees,jdbc.queryForMap("SELECT status,attempt,owner_worker_generation,execution_epoch,error,result_summary FROM dispatch WHERE id=90"));
                assertThrows(SecurityException.class,()->actualUsageService.recordManagedNativeTaskUsage(successor,90,original.resultOriginCapsule(),List.of(dispatchNativeScopes.getFirst()),List.of(nativeEntry)));
            } finally {org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();}
            // Exact publication receipts carry no ambient action permission. Their effects remain file-kind scoped.
            var memoryDao=mock(com.aliyun.autowonder.memory.MemoryDao.class);
            var memories=new com.aliyun.autowonder.memory.MemoryService(memoryDao,mock(com.aliyun.autowonder.memory.MemoryReviewDao.class),mock(com.aliyun.autowonder.agent.AgentMemoryRefDao.class),null,null);
            var memoryIngest=new com.aliyun.autowonder.memory.MemorySedimentationService(memories);
            var guard=new ManagedWriteGuard(fenceVerifier);guard.configureTransactions(new org.springframework.jdbc.datasource.DataSourceTransactionManager(db));
            org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(new org.springframework.web.context.request.ServletRequestAttributes(receiptRequest));guard.captureDaemon(92,successor);
            org.springframework.test.util.ReflectionTestUtils.setField(memories,"managedWrites",guard);
            var actualEvidenceDao=sql.getMapper(com.aliyun.autowonder.evolution.BayesianEvidenceDao.class);
            var evidenceDao=mock(com.aliyun.autowonder.evolution.BayesianEvidenceDao.class,org.mockito.AdditionalAnswers.delegatesTo(actualEvidenceDao));
            var evidence=new com.aliyun.autowonder.evolution.BayesianEvidenceLiteService(evidenceDao,mock(com.aliyun.autowonder.evolution.BayesianTriggerPolicyLite.class),new com.aliyun.autowonder.evolution.BayesianCreditModelLite());
            org.springframework.test.util.ReflectionTestUtils.setField(evidence,"managedWrites",guard);
            var proxyFactory=new org.springframework.aop.framework.ProxyFactory(evidence);proxyFactory.setProxyTargetClass(true);
            proxyFactory.addAdvice(new org.springframework.transaction.interceptor.TransactionInterceptor(new org.springframework.jdbc.datasource.DataSourceTransactionManager(db),new org.springframework.transaction.interceptor.MatchAlwaysTransactionAttributeSource()));
            var advisedEvidence=(com.aliyun.autowonder.evolution.BayesianEvidenceLiteService)proxyFactory.getProxy();
            if(evolutionCase.equals("partialRollbackOnly"))doAnswer(invocation->{
                com.aliyun.autowonder.evolution.BayesianEvidenceDO row=invocation.getArgument(0);actualEvidenceDao.insert(row);
                if(row.getIdempotencyKey().endsWith(":1"))org.springframework.transaction.interceptor.TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
                return null;
            }).when(evidenceDao).insert(any());
            var ledger=new com.aliyun.autowonder.evolution.EvidenceLedgerLiteService(evidenceDao,advisedEvidence,new com.aliyun.autowonder.evolution.EvolutionDependencyResolverLite());
            var policy=mock(com.aliyun.autowonder.evolution.BayesianPolicyLiteService.class);var explore=new com.aliyun.autowonder.evolution.BayesianPolicyDecision();explore.setAction("EXPLORE");explore.setShouldEvolve(false);when(policy.decide(eq(7L),any())).thenReturn(explore);
            var evolution=new com.aliyun.autowonder.evolution.EvolutionDeltaIngestionLiteService(new com.aliyun.autowonder.evolution.EvolutionOrchestratorLiteService(ledger,policy,mock(com.aliyun.autowonder.evolution.EvolutionCandidateDraftLiteService.class),mock(com.aliyun.autowonder.evolution.EvolutionAssetRouterLiteService.class),mock(com.aliyun.autowonder.evolution.EvolutionHypothesisTrialLiteService.class)));
            var artifactDao=sql.getMapper(com.aliyun.autowonder.artifact.ArtifactDao.class);
            var artifacts=new com.aliyun.autowonder.artifact.ArtifactService(artifactDao,mock(com.aliyun.autowonder.storage.ObjectStorage.class));
            when(usageDispatches.findById(92L)).thenReturn(actualDispatches.findById(92L));
            var uploadAuth=mock(com.aliyun.autowonder.artifact.DaemonUploadAuthenticator.class);
            var authenticated=com.aliyun.autowonder.artifact.DaemonUploadAuthenticator.AuthResult.success(7,101,30,null,ExecutionSourceType.SCHEDULED_TASK_RUN);
            org.springframework.test.util.ReflectionTestUtils.setField(authenticated,"managedPrincipal",successor);when(uploadAuth.authenticate(92,"current-token")).thenReturn(authenticated);
            var publicationStorage=spy(new com.aliyun.autowonder.storage.InMemoryObjectStorage());
            var modes=mock(com.aliyun.autowonder.evolution.EvolutionModeResolverLiteService.class);when(modes.resolve(7,30)).thenReturn(com.aliyun.autowonder.evolution.EvolutionMode.ASSISTED);
            var controller=new com.aliyun.autowonder.artifact.DaemonArtifactController(uploadAuth,publicationStorage,artifacts,memoryIngest,evolution,modes,mock(com.aliyun.autowonder.audit.AuditLogService.class),usageService,new com.aliyun.autowonder.storage.OssProperties(),mock(com.aliyun.autowonder.scheduledtask.compat.ScheduledTaskCapabilityGuard.class));
            org.springframework.test.util.ReflectionTestUtils.setField(controller,"executionFences",fenceVerifier);
            receiptRequest.setParameter("purpose","COMPLETION");receiptRequest.setParameter("resultId",futureResult.getString("resultId"));receiptRequest.setParameter("resultOriginCapsule",completionSource.resultOriginCapsule());
            byte[] changedPublicationBytes="changed".getBytes(java.nio.charset.StandardCharsets.UTF_8);String tamperedSha=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(changedPublicationBytes));
            String batchMetadata=com.aliyun.autowonder.json.JSON.toJSONString(List.of(Map.of("path",publicationPaths.get(0),"sha256","sha256:"+pendingPublications.get(0).sha256(),"sizeBytes",memoryBytes.length),Map.of("path",publicationPaths.get(1),"sha256",tamperedSha,"sizeBytes",changedPublicationBytes.length)));
            assertEquals(403,controller.upload(92,"current-token","7:101:92:1",batchMetadata,new org.springframework.web.multipart.MultipartFile[]{new org.springframework.mock.web.MockMultipartFile("files","memory_delta.json",null,memoryBytes),new org.springframework.mock.web.MockMultipartFile("files","usage.json",null,changedPublicationBytes)}).getStatusCodeValue());
            verify(publicationStorage,never()).put(anyString(),anyString(),any());
            verifyNoInteractions(memoryDao,evidenceDao,usageDao);assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM artifact WHERE dispatch_id=92",Integer.class));
            var expired=new java.util.concurrent.atomic.AtomicReference<ExecutionFenceVerifier.PublicationPermit>();
            for(int index=0;index<pendingPublications.size();index++) {
                var file=pendingPublications.get(index);byte[] bytes=publicationBytes.get(index);final int item=index;
                fenceVerifier.preflightPublicationReceipt(successor,completionSource.resultOriginCapsule(),92,reference,file);
                var changedFile=new RuntimeWorkerLifecycleService.PendingCompletionPublication(file.resultOriginSha256(),file.resultId(),file.path(),file.sha256(),file.sizeBytes(),"other-key",file.metadataDigest());
                assertThrows(SecurityException.class,()->fenceVerifier.preflightPublicationReceipt(successor,completionSource.resultOriginCapsule(),92,reference,changedFile));
                fenceVerifier.executePublicationReceipt(successor,completionSource.resultOriginCapsule(),92,reference,file,"oss://original/"+index,"DOCUMENT",permit->{
                    expired.set(permit);
                    var report=new com.aliyun.autowonder.artifact.dto.ReportArtifactRequest();report.setWorkitemId(101L);report.setDispatchId(92L);report.setName(file.path());report.setType("DOCUMENT");report.setOssRef("oss://original/"+item);report.setSize((long)bytes.length);
                    permit.requireRecord(7,92,ExecutionSourceType.SCHEDULED_TASK_RUN.name(),101,file.path(),"DOCUMENT","oss://original/"+item,bytes.length);
                    assertThrows(SecurityException.class,()->permit.requireFile(ExecutionFenceVerifier.PublicationEffect.ARTIFACT,7,92,31,file.path(),bytes));
                    if(item==0) {
                        permit.requireFile(ExecutionFenceVerifier.PublicationEffect.MEMORY_DELTA,7,92,30,file.path(),bytes);
                        assertThrows(SecurityException.class,()->permit.requireEffect(ExecutionFenceVerifier.PublicationEffect.USAGE,7,92));
                        assertThrows(SecurityException.class,()->memoryIngest.ingestCompletionReceipt(7,30,92,file.path(),usageBytes,permit));
                    } else if(item==1) {
                        permit.requireFile(ExecutionFenceVerifier.PublicationEffect.USAGE,7,92,30,file.path(),bytes);
                        assertThrows(SecurityException.class,()->permit.requireEffect(ExecutionFenceVerifier.PublicationEffect.MEMORY_DELTA,7,92));
                    } else permit.requireFile(ExecutionFenceVerifier.PublicationEffect.EVOLUTION_DELTA,7,92,30,file.path(),bytes);
                });
                assertThrows(SecurityException.class,()->expired.get().requireEffect(ExecutionFenceVerifier.PublicationEffect.ARTIFACT,7,92));
            }
            var actualMetadata=new ArrayList<Map<String,Object>>();var actualFiles=new org.springframework.web.multipart.MultipartFile[3];
            for(int index=0;index<3;index++) {
                var file=pendingPublications.get(index);actualMetadata.add(Map.of("path",file.path(),"sha256","sha256:"+file.sha256(),"sizeBytes",publicationBytes.get(index).length));actualFiles[index]=new org.springframework.mock.web.MockMultipartFile("files",file.path(),null,publicationBytes.get(index));
            }
            var published=controller.upload(92,"current-token","7:101:92:1",com.aliyun.autowonder.json.JSON.toJSONString(actualMetadata),actualFiles);
            assertEquals(200,published.getStatusCodeValue());assertEquals(3,((List<?>)((Map<?,?>)published.getBody()).get("files")).size());
            verify(memoryDao).insert(argThat(row->"dispatch:92:entry:0".equals(row.getSourceDedupeKey()) && "original contents".equals(row.getContentMd())));
            if(evolutionCase.equals("valid") || evolutionCase.startsWith("partial"))verify(evidenceDao).insert(argThat(row->"dispatch:92:evolution:0".equals(row.getIdempotencyKey())));
            else verify(evidenceDao,never()).insert(any());
            assertNull(jdbc.queryForObject("SELECT error FROM dispatch WHERE id=92",String.class));
            int committedEvidence=evolutionCase.equals("valid") || evolutionCase.startsWith("partial")?1:0;
            assertEquals(committedEvidence,jdbc.queryForObject("SELECT COUNT(*) FROM evolution_evidence WHERE tenant_id=7 AND idempotency_key LIKE 'dispatch:92:%'",Integer.class));
            assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM evolution_evidence WHERE idempotency_key='dispatch:92:evolution:1'",Integer.class));
            // Compare the unchanged original ingest API and its original leaf transaction boundary.
            var liveEvidenceDao=mock(com.aliyun.autowonder.evolution.BayesianEvidenceDao.class,org.mockito.AdditionalAnswers.delegatesTo(actualEvidenceDao));
            if(evolutionCase.equals("partialRollbackOnly"))doAnswer(invocation->{
                com.aliyun.autowonder.evolution.BayesianEvidenceDO row=invocation.getArgument(0);actualEvidenceDao.insert(row);
                if(row.getIdempotencyKey().endsWith(":1"))org.springframework.transaction.interceptor.TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();return null;
            }).when(liveEvidenceDao).insert(any());
            var originalEvidence=new com.aliyun.autowonder.evolution.BayesianEvidenceLiteService(liveEvidenceDao,mock(com.aliyun.autowonder.evolution.BayesianTriggerPolicyLite.class),new com.aliyun.autowonder.evolution.BayesianCreditModelLite());
            var originalProxy=new org.springframework.aop.framework.ProxyFactory(originalEvidence);originalProxy.setProxyTargetClass(true);
            originalProxy.addAdvice(new org.springframework.transaction.interceptor.TransactionInterceptor(new org.springframework.jdbc.datasource.DataSourceTransactionManager(db),new org.springframework.transaction.interceptor.MatchAlwaysTransactionAttributeSource()));
            var originalLedger=new com.aliyun.autowonder.evolution.EvidenceLedgerLiteService(liveEvidenceDao,(com.aliyun.autowonder.evolution.BayesianEvidenceLiteService)originalProxy.getProxy(),new com.aliyun.autowonder.evolution.EvolutionDependencyResolverLite());
            var originalIngest=new com.aliyun.autowonder.evolution.EvolutionDeltaIngestionLiteService(new com.aliyun.autowonder.evolution.EvolutionOrchestratorLiteService(originalLedger,policy,mock(com.aliyun.autowonder.evolution.EvolutionCandidateDraftLiteService.class),mock(com.aliyun.autowonder.evolution.EvolutionAssetRouterLiteService.class),mock(com.aliyun.autowonder.evolution.EvolutionHypothesisTrialLiteService.class)));
            try {originalIngest.ingest(7,30,95,evolutionBytes,com.aliyun.autowonder.evolution.EvolutionMode.ASSISTED);}
            catch(com.aliyun.autowonder.common.error.BizException expectedInvalidCandidate) {assertTrue(Set.of("malformed","inapplicable","partialMalformed").contains(evolutionCase));}
            assertEquals(committedEvidence,jdbc.queryForObject("SELECT COUNT(*) FROM evolution_evidence WHERE idempotency_key LIKE 'dispatch:95:%'",Integer.class));
            assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM evolution_evidence WHERE idempotency_key='dispatch:95:evolution:1'",Integer.class));

            verify(usageDao).upsert(argThat(row->row.getInputTokens()==17L && row.getOutputTokens()==3L));assertEquals(3,jdbc.queryForObject("SELECT COUNT(*) FROM artifact WHERE dispatch_id=92",Integer.class));
            assertThrows(SecurityException.class,()->tx.executeWithoutResult(status->memories.createFromLearningDelta(new com.aliyun.autowonder.memory.dto.CreateMemoryRequest(),7,92,0)));
            org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();

            var checkpointStorage=spy(new com.aliyun.autowonder.storage.InMemoryObjectStorage());
            var checkpointService=new DispatchCheckpointService(checkpointDao,mock(DispatchRuntimeEventDao.class),actualDispatches,checkpointStorage,new com.aliyun.autowonder.storage.OssProperties());
            org.springframework.test.util.ReflectionTestUtils.setField(checkpointService,"resultStore",new DispatchResultStore(jdbc,new org.springframework.jdbc.datasource.DataSourceTransactionManager(db)));
            org.springframework.test.util.ReflectionTestUtils.setField(checkpointService,"executionFences",fenceVerifier);
            org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(new org.springframework.web.context.request.ServletRequestAttributes(receiptRequest));
            try {
                assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM dispatch_recovery_checkpoint WHERE dispatch_id=92",Integer.class));
                var completionDispatch=actualDispatches.findById(92L);var originalDispatch=actualDispatches.findById(90L);
                assertThrows(SecurityException.class,()->checkpointService.storeCompletionReceipt(successor,original.resultOriginCapsule(),originalDispatch,789,"qoder","original-session","original-runtime","original-step",completionArchive,frame.getString("resultId")));
                byte[] changed=completionArchive.clone();changed[changed.length-1]^=1;
                assertThrows(SecurityException.class,()->checkpointService.storeCompletionReceipt(successor,completionSource.resultOriginCapsule(),completionDispatch,789,"qoder","original-session","original-runtime","original-step",changed,futureResult.getString("resultId")));
                for(int mutation=0;mutation<5;mutation++) {
                    int m=mutation;
                    assertThrows(SecurityException.class,()->checkpointService.storeCompletionReceipt(successor,completionSource.resultOriginCapsule(),completionDispatch,m==0?790:789,m==1?"other":"qoder",m==2?"other":"original-session",m==3?"other":"original-runtime",m==4?"other":"original-step",completionArchive,futureResult.getString("resultId")));
                }
                assertThrows(SecurityException.class,()->checkpointService.storeCompletionReceipt(successor,completionSource.resultOriginCapsule(),completionDispatch,789,"qoder","original-session","original-runtime","original-step",completionArchive,UUID.randomUUID().toString()));
                verify(checkpointStorage,never()).put(anyString(),anyString(),any());
                var storedCheckpoint=checkpointService.storeCompletionReceipt(successor,completionSource.resultOriginCapsule(),completionDispatch,789,"qoder","original-session","original-runtime","original-step",completionArchive,futureResult.getString("resultId"));
                assertEquals(archiveSha,storedCheckpoint.getSha256());assertEquals(futureResult.getString("resultId"),storedCheckpoint.getCompletionResultId());
                assertEquals(storedCheckpoint.getId(),checkpointService.storeCompletionReceipt(successor,completionSource.resultOriginCapsule(),completionDispatch,789,"qoder","original-session","original-runtime","original-step",completionArchive,futureResult.getString("resultId")).getId());
                // The exact retained checkpoint reports the locked attempt's current state,
                // even though the original controller lookup predates cancellation.
                var activeReceipt=checkpointService.storeManagedCompletionReceipt(successor,completionSource.resultOriginCapsule(),completionDispatch,789,"qoder","original-session","original-runtime","original-step",completionArchive,futureResult.getString("resultId"));
                assertFalse(activeReceipt.dispatchCanceled());
                tx.executeWithoutResult(status->{
                    jdbc.update("UPDATE dispatch SET status='CANCELED' WHERE tenant_id=7 AND id=92");
                    var canceledReceipt=checkpointService.storeManagedCompletionReceipt(successor,completionSource.resultOriginCapsule(),completionDispatch,789,"qoder","original-session","original-runtime","original-step",completionArchive,futureResult.getString("resultId"));
                    assertTrue(canceledReceipt.dispatchCanceled());
                    assertEquals(storedCheckpoint.getId(),canceledReceipt.checkpoint().getId());
                    status.setRollbackOnly();
                });
                var pauseService=new DispatchPauseService(actualDispatches,checkpointService,mock(DispatchControlTransport.class));pauseService.setTransactionManager(new org.springframework.jdbc.datasource.DataSourceTransactionManager(db));var pauseRecovery=mock(DispatchRecoveryService.class);pauseService.setRecovery(pauseRecovery);
                var pauseChanged=new com.aliyun.autowonder.json.JSONObject(pauseFailed);pauseChanged.put("error","invented after replacement");
                assertThrows(SecurityException.class,()->fenceVerifier.executeTaskReceipt(successor,pauseSource.resultOriginCapsule(),93,reference,pauseChanged,()->fail("changed pause must not write")));
                assertEquals("PAUSING",actualDispatches.findById(93L).getStatus());
                fenceVerifier.executeTaskReceipt(successor,pauseSource.resultOriginCapsule(),93,reference,pauseFailed,()->assertTrue(pauseService.onPauseFailed(7,20,93,pauseFailed.getString("error"))));
                assertEquals("original pause failure",actualDispatches.findById(93L).getError());
                // A witnessed pause still needs the original durable CP checkpoint, pause intent and cancel decision.
                assertFalse(pauseService.onPaused(7,20,93,890,"sha256:"+archiveSha));
                var pauseCheckpoint=new DispatchCheckpointDO();pauseCheckpoint.setTenantId(7L);pauseCheckpoint.setWorkitemId(102L);pauseCheckpoint.setDispatchId(93L);pauseCheckpoint.setAgentId(30L);pauseCheckpoint.setExecutorId(20L);pauseCheckpoint.setCheckpointSeq(890L);pauseCheckpoint.setSha256(archiveSha);pauseCheckpoint.setOssRef(storedCheckpoint.getOssRef());pauseCheckpoint.setSizeBytes((long)completionArchive.length);checkpointDao.insert(pauseCheckpoint);
                when(pauseRecovery.cancelRequested(7,93)).thenReturn(true);
                fenceVerifier.executeTaskReceipt(successor,pauseSource.resultOriginCapsule(),93,reference,paused,()->assertFalse(pauseService.onPaused(7,20,93,890,"sha256:"+archiveSha)));
                when(pauseRecovery.cancelRequested(7,93)).thenReturn(false);
                fenceVerifier.executeTaskReceipt(successor,pauseSource.resultOriginCapsule(),93,reference,paused,()->assertTrue(pauseService.onPaused(7,20,93,890,"sha256:"+archiveSha)));
                fenceVerifier.executeTaskReceipt(successor,pauseSource.resultOriginCapsule(),93,reference,paused,()->assertTrue(pauseService.onPaused(7,20,93,890,"sha256:"+archiveSha)));
                var otherCheckpoint=new com.aliyun.autowonder.json.JSONObject(paused);otherCheckpoint.put("checkpointSeq",789);
                assertThrows(SecurityException.class,()->fenceVerifier.executeTaskReceipt(successor,pauseSource.resultOriginCapsule(),93,reference,otherCheckpoint,()->fail("changed pause boundary must not write")));
            } finally {org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();}
            var resultAuth=new ManagedResultAuthorizationService(signer,fenceVerifier);resultAuth.setGenerationReceipts(generations);
            var transport=new ManagedResultAuthorizationService.StorageHandoffReceipt(reference);
            var decisionStore=new DispatchResultStore(jdbc,new org.springframework.jdbc.datasource.DataSourceTransactionManager(db));var dispatchDao=mock(DispatchDao.class);
            when(dispatchDao.findById(90L)).thenAnswer(call->{var business=jdbc.queryForMap("SELECT * FROM dispatch WHERE id=90");var value=new DispatchDO();value.setId(90L);value.setTenantId(7L);value.setWorkitemId(99L);value.setAgentId(30L);value.setExecutorId(20L);value.setStatus((String)business.get("status"));value.setAttempt(1);value.setExecutionEpoch(1L);value.setOwnerWorkerGeneration(1L);return value;});
            var dispatchService=mock(DispatchService.class);when(dispatchService.onResult(7L,20L,90,false,null,"failure",false,false,null)).thenAnswer(call->{jdbc.update("UPDATE dispatch SET status='FAILED' WHERE id=90");return true;});
            var coordinator=new DispatchResultCoordinator(decisionStore,dispatchDao,dispatchService,checkpointService,mock(DispatchPauseService.class),mock(DispatchRecoveryService.class),mock(HandoffService.class),mock(com.aliyun.autowonder.guidance.GuidanceService.class),mock(com.aliyun.autowonder.guidance.InteractionWorkflowService.class),mock(com.aliyun.autowonder.scheduledtask.compat.ScheduledTaskCapabilityGuard.class));
            org.springframework.test.util.ReflectionTestUtils.setField(coordinator,"resultAuthorizations",resultAuth);
            var accepted=resultAuth.withBinding(successor,original.resultOriginCapsule(),transport,()->coordinator.handle(7,20,frame));
            assertEquals("ACCEPTED",accepted.ack().getString("disposition"));assertEquals("FAILED",jdbc.queryForObject("SELECT status FROM dispatch WHERE id=90",String.class));
            assertEquals(com.aliyun.autowonder.json.JSON.parseObject(accepted.ack().toJSONString()),resultAuth.withBinding(successor,original.resultOriginCapsule(),transport,()->coordinator.handle(7,20,frame)).ack());
            var tampered=new com.aliyun.autowonder.json.JSONObject(frame);tampered.put("error","tampered");
            assertEquals("RESULT_AUTHORIZATION_REJECTED",resultAuth.withBinding(successor,original.resultOriginCapsule(),transport,()->coordinator.handle(7,20,tampered)).ack().getString("reasonCode"));
            verify(dispatchService,times(1)).onResult(7L,20L,90,false,null,"failure",false,false,null);
            when(dispatchDao.findById(92L)).thenAnswer(call->actualDispatches.findById(92L));when(dispatchService.onResult(7L,20L,92,true,"candidate original",null,false,false,null)).thenAnswer(call->{jdbc.update("UPDATE dispatch SET status='SUCCEEDED' WHERE id=92");return true;});
            var completionAck=resultAuth.withBinding(successor,completionSource.resultOriginCapsule(),transport,()->coordinator.handle(7,20,futureResult));assertEquals("ACCEPTED",completionAck.ack().getString("disposition"),completionAck.ack().toJSONString());assertEquals("SUCCEEDED",actualDispatches.findById(92L).getStatus());

            var conversationConsumer=new ManagedConversationReceiptService(jdbc,signer,fenceVerifier,new org.springframework.jdbc.datasource.DataSourceTransactionManager(db));conversationConsumer.setGenerationReceipts(generations);
            conversationFrame.put("storageHandoffReceipt",reference);var appliedCount=new java.util.concurrent.atomic.AtomicInteger();var replayCount=new java.util.concurrent.atomic.AtomicInteger();
            Runnable apply=()->{appliedCount.incrementAndGet();jdbc.update("UPDATE agent_conversation_turn SET status='SUCCESS' WHERE id=190");};
            assertTrue(conversationConsumer.receive(successor,conversationFrame,apply,replayCount::incrementAndGet,()->fail("not a resolved event")));
            assertTrue(conversationConsumer.receive(successor,conversationFrame,apply,replayCount::incrementAndGet,()->fail("not a resolved event")));
            assertEquals(1,appliedCount.get());assertEquals(1,replayCount.get());
            var forgedConversation=new com.aliyun.autowonder.json.JSONObject(conversationFrame);forgedConversation.put("status","FAILED");
            assertThrows(SecurityException.class,()->conversationConsumer.receive(successor,forgedConversation,apply,()->{},()->{}));
            assertEquals("SUCCESS",jdbc.queryForObject("SELECT status FROM agent_conversation_turn WHERE id=190",String.class));
            assertEquals(1L,jdbc.queryForObject("SELECT dispatch_attempt FROM agent_conversation_turn WHERE id=190",Long.class));
            var nativeConversationFrame=new com.aliyun.autowonder.json.JSONObject(conversationFrame);
            nativeConversationFrame.put("type","CONVERSATION_TURN_USAGE");nativeConversationFrame.remove("status");
            nativeConversationFrame.put("nativeUsageScopes",conversationNativeScopes);
            nativeConversationFrame.put("conversationDeliveryProtocolVersion",1);nativeConversationFrame.put("eventSeq",1L);nativeConversationFrame.put("chunkIndex",0);
            var nativeConversationUsage=new com.aliyun.autowonder.aiusage.AgentConversationUsageService(sql.getMapper(com.aliyun.autowonder.aiusage.AgentConversationUsageDao.class));
            var originalConv=new com.aliyun.autowonder.conversation.AgentConversationDO();originalConv.setId(180L);originalConv.setTenantId(7L);originalConv.setAgentId(30L);originalConv.setExecutorId(20L);originalConv.setChannel("PLATFORM_ASSISTANT");
            var beforeConversationFees=jdbc.queryForMap("SELECT status,dispatch_attempt,owner_worker_generation,execution_epoch,managed_receipt FROM agent_conversation_turn WHERE id=190");
            for(double cumulative:new double[]{0.4,1.0,1.0,0.6}) {
                nativeConversationFrame.put("usage",new com.aliyun.autowonder.json.JSONObject(Map.of("provider","qoder","model","actual-model","credits",cumulative)));
                assertTrue(conversationConsumer.receive(successor,nativeConversationFrame,()->nativeConversationUsage.recordTurnUsageReliable(7L,originalConv,190L,
                        com.aliyun.autowonder.aiusage.dto.ConversationTurnUsage.fromJson(nativeConversationFrame.getJSONObject("usage"))),()->fail("usage must not replay an ACK"),()->fail("usage is not an event")));
            }
            assertEquals(0,java.math.BigDecimal.ONE.compareTo(jdbc.queryForObject("SELECT credits FROM agent_conversation_usage WHERE tenant_id=7 AND conversation_id=180 AND turn_id=190",java.math.BigDecimal.class)));
            assertEquals(beforeConversationFees,jdbc.queryForMap("SELECT status,dispatch_attempt,owner_worker_generation,execution_epoch,managed_receipt FROM agent_conversation_turn WHERE id=190"));
            var row=instances.findById(7L,10L);var currentFence=new ControlFence(Decimal.of(1),Decimal.of(row.getDesiredRevision()),Decimal.of(2));
            var resources=f.proof.resources().deepCopy();((com.fasterxml.jackson.databind.node.ObjectNode)resources).set("controlFence",json.valueToTree(currentFence));
            var currentApplied=new RuntimeReadinessVerifier.AppliedWorker(current,cfg.configVersion(),cfg.configRef(),cfg.configSha256());
            var actualReady=new RuntimeReadinessVerifier.Readiness(f.proof.instanceRef(),currentFence,boot,List.of(currentApplied),resources,f.proof.proxy());
            assertEquals("OPEN",tx.execute(status->control.reportInventory(auth,new RuntimeInstanceService.InventoryReport(1,row.getDesiredRevision(),"r1","DEGRADED","{}",actualReady))).admissionState());
            jdbc.update("UPDATE executor SET desired_state='NO_NEW_ASSIGNMENTS' WHERE id=20");
            var recovery=ownership.prepareRecovery(successor,91,1);assertEquals(2,recovery.preparation().fence().executionEpoch().value());
            var replacementUnit=new ExecutionOwnershipService.WorkerUnit(current.unitId(),"new-invocation","boot",current.processBirthId(),"/owned/"+current.unitId(),List.of());
            var replacementBudget=new ExecutionBudget("new-reservation",recovery.preparation().instanceRef(),Decimal.of(20),Decimal.of(19),recovery.preparation().fence().executionEpoch(),budget.limits(),List.of("/owned/recovery"),List.of());
            var replacementScope=new ExecutionOwnershipService.ExecutionScope("new-reservation","/owned/recovery","new-operation");
            ownership.attestPrepared(auth,new ExecutionOwnershipService.PreparedAttestation(recovery.preparation().requestId(),recovery.preparation().fence(),recovery.preparation().controlFence(),replacementUnit,replacementBudget,replacementScope));
            var transferred=ownership.transfer(successor,recovery.preparation().requestId(),recovery.preparation().fence(),recovery.stopReceiptId());
            var recoveredNative=nativeRef(transferred.instanceRef(),successor,replacementUnit,ProviderBindingPolicy.identity(bindings.findManagedById(7L,20L)),"recovered");
            assertEquals(recoveredNative,tx.execute(status->nativeTransport.admit(successor,new NativeTransportProtocol.AdmitRequest(transferred.grant(),transferred.reservationId(),recoveredNative))).nativeLifetimeRef());
            assertThrows(SecurityException.class,()->tx.execute(status->nativeTransport.admit(successor,new NativeTransportProtocol.AdmitRequest(originalRecovery.grant(),originalRecovery.reservationId(),recoveredNative))));
            assertThrows(SecurityException.class,()->tx.execute(status->nativeTransport.renew(successor,new NativeTransportProtocol.RenewRequest(epochOneNative,epochOnePermit.identitySeal()))));
            jdbc.update("UPDATE executor SET desired_state='STOPPED' WHERE id=20");assertThrows(SecurityException.class,()->tx.execute(status->nativeTransport.admit(successor,new NativeTransportProtocol.AdmitRequest(transferred.grant(),transferred.reservationId(),recoveredNative))));jdbc.update("UPDATE executor SET desired_state='READY' WHERE id=20");

            assertEquals(19,transferred.grant().fence().workerGeneration().value());assertEquals(1,transferred.grant().fence().attempt().value());
            var replay=ownership.prepareRecovery(successor,91,1);assertEquals(recovery.preparation().requestId(),replay.preparation().requestId());
            assertEquals(transferred.grant().fence(),ownership.transfer(successor,replay.preparation().requestId(),replay.preparation().fence(),replay.stopReceiptId()).grant().fence());
            assertEquals(2L,jdbc.queryForObject("SELECT execution_epoch FROM dispatch WHERE id=91",Long.class));assertEquals(1L,jdbc.queryForObject("SELECT attempt FROM dispatch WHERE id=91",Long.class));
            assertThrows(SecurityException.class,()->ownership.renew(successor,originalRecovery.grant()));
            var idleRestart=tx.execute(status->lifecycle.restart(bindings.findManagedById(7L,20L),1,"","idle-race"));
            var idleFailure=new RuntimeInstanceOperationService.FailureReceipt(idleRestart.getRequestId(),1L,"FAILED",manifest.digest(),boot,List.of());
            assertEquals("FAILED",tx.execute(status->lifecycle.failure(auth,idleFailure)).phase());assertNull(instances.findById(7L,10L).getActiveOperationId());
            assertEquals(transferred.grant().fence(),ownership.renew(successor,transferred.grant()).grant().fence());

            assertThrows(IllegalStateException.class,()->tx.execute(status->lifecycle.request(auth,new RuntimeInstanceOperationService.OperationRequest("no-auto-stopped","RECOVER",manifest.releaseKey(),manifest.digest(),1L,Decimal.of(21),Decimal.of(1),Decimal.of(1),""),false)));
            jdbc.update("UPDATE executor SET desired_state='NO_NEW_ASSIGNMENTS' WHERE id=20");
            var continuationOnly=tx.execute(status->lifecycle.request(auth,new RuntimeInstanceOperationService.OperationRequest("continuation-only","RECOVER",manifest.releaseKey(),manifest.digest(),1L,Decimal.of(20),Decimal.of(19),Decimal.of(1),""),false));
            var wanted=json.readTree(continuationOnly.getFrozenInventory()).path("workerTransition");assertEquals("NO_NEW_ASSIGNMENTS",wanted.path("targetDesiredState").asText());
            tx.execute(status->lifecycle.failure(auth,new RuntimeInstanceOperationService.FailureReceipt(continuationOnly.getRequestId(),1L,"FAILED",manifest.digest(),boot,List.of())));
            assertEquals("NO_NEW_ASSIGNMENTS",bindings.findManagedById(7L,20L).getDesiredState());
            assertEquals(transferred.grant().fence(),ownership.renew(successor,transferred.grant()).grant().fence());
            // A genuinely previously observed stopped target may be explicitly restarted; an automatic recovery cannot invent that intent.
            ownership.attestStopped(auth,new ExecutionOwnershipService.StopAttestation(currentFence,new ExecutionOwnershipService.StopReceipt("current-stop",transferred.grant().fence(),replacementUnit,"CONFIRMED_STOPPED",true,true,List.of(),java.time.Instant.now().toString(),replacementScope,true,true,true,"e".repeat(64))));
            var originalOperations=new RuntimeInstanceOperationService(instances,ops,control,releases);org.springframework.test.util.ReflectionTestUtils.setField(originalOperations,"jdbc",jdbc);
            when(releases.exact(manifest.releaseKey(),manifest.digest(),manifest.os(),manifest.arch())).thenReturn(manifest);
            String resumedDisposition=evolutionCase.equals("valid")?"NO_NEW_ASSIGNMENTS":"READY";
            jdbc.update("UPDATE executor SET desired_state=? WHERE id=20",resumedDisposition);
            jdbc.update("INSERT INTO executor(id,tenant_id,agent_id,name,token_ref,client_kind,launch_config,config_version,management_mode,runtime_instance_id,provider_id,provider_identity,desired_state,worker_generation) VALUES(22,7,30,'ready-sibling','credential','QODER_CLI',?,1,'managed',10,'qoder',?,'READY',1)",f.binding.getLaunchConfig(),f.binding.getProviderIdentity());
            var stopping=tx.execute(status->originalOperations.requestOperation(auth,new RuntimeInstanceOperationService.OperationRequest("stop-before-new-manager","STOP",manifest.releaseKey(),manifest.digest(),1L),manifest.os(),manifest.arch()));
            jdbc.update("UPDATE runtime_instance_operation SET phase='DRAINING' WHERE id=?",stopping.getId());
            var oldTarget=new WorkerSnapshot(current.executorId(),current.generation(),current.unitId(),current.processBirthId(),current.canonicalDataRoot(),current.storageRevision(),"STOPPED",List.of(transferred.grant().fence()),List.of(),current.proxyScope());
            var oldSibling=new WorkerSnapshot(Decimal.of(21),Decimal.of(1),"autowonder-install-worker-21-1.service","sibling-birth","/owned/root21",Decimal.of(1),"STOPPED",List.of(),List.of(),"install");
            var readySibling=new WorkerSnapshot(Decimal.of(22),Decimal.of(1),"autowonder-install-worker-22-1.service","ready-sibling-birth","/owned/root22",Decimal.of(1),"STOPPED",List.of(),List.of(),"install");
            tx.execute(status->originalOperations.confirmStop(auth,new RuntimeInstanceOperationService.StopProof(stopping.getRequestId(),Decimal.of(1),manifest.digest(),boot,List.of(new RuntimeInstanceOperationService.ClosedWorker(oldTarget,true,true,true),new RuntimeInstanceOperationService.ClosedWorker(oldSibling,true,true,true),new RuntimeInstanceOperationService.ClosedWorker(readySibling,true,true,true)))));
            assertEquals("STOPPED",instances.findById(7L,10L).getLifecycleState());
            assertEquals(stopping.getId(),tx.execute(status->originalOperations.requestOperation(auth,new RuntimeInstanceOperationService.OperationRequest("stop-before-new-manager","STOP",manifest.releaseKey(),manifest.digest(),1L),manifest.os(),manifest.arch())).getId());
            var stoppedAgain=tx.execute(status->originalOperations.requestOperation(auth,new RuntimeInstanceOperationService.OperationRequest("stop-again-distinct","STOP",manifest.releaseKey(),manifest.digest(),1L),manifest.os(),manifest.arch()));
            assertEquals(resumedDisposition.equals("READY")?"RUNNING":resumedDisposition,json.readTree(stoppedAgain.getFrozenInventory()).path("retainedStoppedDispositions").path("20").path("desiredState").asText());
            assertFalse(json.readTree(stoppedAgain.getFrozenInventory()).path("retainedStoppedDispositions").has("21"));
            assertEquals(stoppedAgain.getId(),tx.execute(status->originalOperations.requestOperation(auth,new RuntimeInstanceOperationService.OperationRequest("stop-again-distinct","STOP",manifest.releaseKey(),manifest.digest(),1L),manifest.os(),manifest.arch())).getId());
            jdbc.update("UPDATE runtime_instance_operation SET phase='DRAINING' WHERE id=?",stoppedAgain.getId());
            var repeatedStopProof=new RuntimeInstanceOperationService.StopProof(stoppedAgain.getRequestId(),Decimal.of(1),manifest.digest(),boot,List.of(new RuntimeInstanceOperationService.ClosedWorker(oldTarget,true,true,true),new RuntimeInstanceOperationService.ClosedWorker(oldSibling,true,true,true),new RuntimeInstanceOperationService.ClosedWorker(readySibling,true,true,true)));
            tx.execute(status->originalOperations.confirmStop(auth,repeatedStopProof));tx.execute(status->originalOperations.confirmStop(auth,repeatedStopProof));
            var latestStop=ops.findLatestCommittedStop(7L,10L);var stoppedRow=instances.findById(7L,10L);
            assertEquals(stoppedAgain.getId(),latestStop.getId());assertEquals(resumedDisposition.equals("READY")?"RUNNING":resumedDisposition,ManagedStopDisposition.resolve(stoppedRow,20,19,latestStop).desiredState());
            assertThrows(IllegalStateException.class,()->ManagedStopDisposition.resolve(stoppedRow,20,18,latestStop));
            var wrongCommit=new RuntimeInstanceDO();org.springframework.beans.BeanUtils.copyProperties(stoppedRow,wrongCommit);wrongCommit.setCommitRevision(3L);
            assertThrows(IllegalStateException.class,()->ManagedStopDisposition.resolve(wrongCommit,20,19,latestStop));
            var stoppedBindings=control.desiredSnapshot(auth,0,null).bindings();var stoppedDeployments=control.deploymentInventory(auth);
            assertFalse(ManagedStopDisposition.carry(wrongCommit,stoppedBindings,stoppedDeployments,latestStop).containsKey("20"));
            var wrongDeployments=new ArrayList<Map<String,Object>>();for(var item:stoppedDeployments){var copy=new LinkedHashMap<String,Object>(item);if("20".equals(copy.get("executorId")))copy.put("workerGeneration","18");wrongDeployments.add(copy);}
            assertFalse(ManagedStopDisposition.carry(stoppedRow,stoppedBindings,wrongDeployments,latestStop).containsKey("20"));
            BootRecord acceptedRestartBoot=boot;
            if(evolutionCase.equals("valid")) {
                var frozenSources=List.of(oldTarget,oldSibling,readySibling);var upgradeClosed=List.of(new RuntimeInstanceOperationService.ClosedWorker(oldTarget,true,true,true),new RuntimeInstanceOperationService.ClosedWorker(oldSibling,true,true,true),new RuntimeInstanceOperationService.ClosedWorker(readySibling,true,true,true));
                for(int release=2;release<=3;release++) {
                    var nextManifest=new RuntimeReleaseController.SignedManifest(1,"r"+release,"linux","arm64","https://invalid.example/r"+release,(release==2?"b":"c").repeat(64),"runtime",1,"fixture",List.of(),"signed-fixture");
                    when(releases.exact(nextManifest.releaseKey(),nextManifest.digest(),nextManifest.os(),nextManifest.arch())).thenReturn(nextManifest);
                    var upgrade=tx.execute(status->originalOperations.requestOperation(auth,new RuntimeInstanceOperationService.OperationRequest("upgrade-while-stopped-"+nextManifest.releaseKey(),"UPGRADE",nextManifest.releaseKey(),nextManifest.digest(),1L),nextManifest.os(),nextManifest.arch()));
                    long priorCommit=acceptedRestartBoot.revision().value();String priorDigest=acceptedRestartBoot.active();
                    assertEquals(Long.toString(priorCommit),json.readTree(upgrade.getFrozenInventory()).path("retainedStoppedDispositions").path("20").path("commitRevision").asText());
                    jdbc.update("UPDATE runtime_instance_operation SET phase='DRAINING' WHERE id=?",upgrade.getId());tx.execute(status->originalOperations.prepareWorkers(auth,upgrade.getRequestId(),1,upgradeClosed));
                    assertEquals(19L,bindings.findManagedById(7L,20L).getWorkerGeneration());assertEquals("STOPPED",bindings.findManagedById(7L,20L).getDesiredState());
                    var sourceBoot=new BootRecord(Decimal.of(priorCommit+1),priorDigest,null,new BootPending(upgrade.getRequestId(),nextManifest.digest(),"VERIFYING",frozenSources),"CLOSED");
                    var upgradedBoot=new BootRecord(Decimal.of(priorCommit+2),nextManifest.digest(),priorDigest,new BootPending(upgrade.getRequestId(),nextManifest.digest(),"COMMITTED",frozenSources),"CLOSED");
                    var stoppedUpgradeReceipt=new RuntimeInstanceOperationService.CandidateReceipt(upgrade.getRequestId(),nextManifest.digest(),upgradedBoot.revision(),upgradedBoot,frozenSources,upgradeClosed,List.of(),sourceBoot);
                    jdbc.update("UPDATE runtime_instance_operation SET phase='VERIFYING' WHERE id=?",upgrade.getId());var upgradeProof=new RuntimeInstanceOperationService.CommitProof(upgrade.getRequestId(),Decimal.of(1),stoppedUpgradeReceipt);
                    assertEquals("COMMITTED",tx.execute(status->originalOperations.confirmProof(auth,upgradeProof)).phase());assertEquals("COMMITTED",tx.execute(status->originalOperations.confirmProof(auth,upgradeProof)).phase());
                    var acceptedRow=instances.findById(7L,10L);assertEquals(upgradedBoot.revision().value(),acceptedRow.getCommitRevision());assertEquals("STOPPED",bindings.findManagedById(7L,20L).getDesiredState());
                    assertFalse(lifecycle.available(bindings.findManagedById(7L,21L)));assertFalse(lifecycle.available(bindings.findManagedById(7L,22L)));
                    assertEquals("NO_NEW_ASSIGNMENTS",ManagedStopDisposition.current(acceptedRow,20,19,null,ops.findLatestCommittedUpgrade(7L,10L)).desiredState());acceptedRestartBoot=upgradedBoot;
                }
            }
            final BootRecord restartBoot=acceptedRestartBoot;
            String stoppedObservation=instances.findById(7L,10L).getCapabilities();
            assertEquals(2,tx.execute(status->control.adoptManager(auth,1)).managerEpoch().value());
            var afterAdoption=instances.findById(7L,10L);assertEquals(stoppedObservation,afterAdoption.getCapabilities());
            assertTrue(lifecycle.available(bindings.findManagedById(7L,20L)));
            assertDoesNotThrow(()->control.requireCanonicalWorkspaceRoot(afterAdoption,bindings.findManagedById(7L,20L),"/different/root"));
            assertThrows(com.aliyun.autowonder.common.error.BizException.class,()->control.requireCanonicalWorkspaceRoot(afterAdoption,bindings.findManagedById(7L,20L),"relative/root"));
            assertNull(afterAdoption.getActiveOperationId());
            var stoppedRestart=tx.execute(status->lifecycle.restart(bindings.findManagedById(7L,20L),1,"WHEN_IDLE","restart-stopped"));
            assertEquals("STOPPED",bindings.findManagedById(7L,20L).getDesiredState());
            var frozenStopped=json.readTree(stoppedRestart.getFrozenInventory());assertEquals("STOPPED",frozenStopped.path("workerTransition").path("sourceDesiredState").asText());assertEquals("READY".equals(resumedDisposition)?"RUNNING":resumedDisposition,frozenStopped.path("bindings").get(0).path("desiredState").asText());
            if(evolutionCase.equals("valid")) {
                org.springframework.test.util.ReflectionTestUtils.setField(control,"workerOperations",ops);control.setNativeProviderBindings(f.providers);
                var tokenService=(TokenService)org.springframework.test.util.ReflectionTestUtils.getField(control,"workerTokens");when(tokenService.resolve("credential")).thenReturn("worker-fixture");
                var nativeMvc=org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(new RuntimeControlController(control,originalOperations)).setControllerAdvice(new RuntimeControlExceptionHandler()).build();
                String route="/api/runtime-control/v1/bindings/20/authorization";
                nativeMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(route).param("nativeTransportProtocol","v1").param("configRef",cfg.configRef()).requestAttr(RuntimeMachineAuthFilter.PRINCIPAL,auth)).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
                nativeMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(route).param("nativeTransportProtocol","v1").requestAttr(RuntimeMachineAuthFilter.PRINCIPAL,auth)).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isForbidden());
                nativeMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(route).param("nativeTransportProtocol","v1").param("configRef","binding:20:0").requestAttr(RuntimeMachineAuthFilter.PRINCIPAL,auth)).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isForbidden());
                assertEquals("STOPPED",bindings.findManagedById(7L,20L).getDesiredState());assertFalse(ProviderBindingPolicy.acceptsContinuation(bindings.findManagedById(7L,20L)));assertFalse(ProviderBindingPolicy.acceptsNew(bindings.findManagedById(7L,20L)));
                for(String kind:List.of("RECOVER","UPGRADE")) {
                    jdbc.update("UPDATE runtime_instance_operation SET operation_type=? WHERE id=?",kind,stoppedRestart.getId());
                    nativeMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(route).param("nativeTransportProtocol","v1").param("configRef",cfg.configRef()).requestAttr(RuntimeMachineAuthFilter.PRINCIPAL,auth)).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isForbidden());
                }jdbc.update("UPDATE runtime_instance_operation SET operation_type='RESTART' WHERE id=?",stoppedRestart.getId());
                for(var wrongScope:List.of(new RuntimeWorkerLifecycleService.Scope(Decimal.of(21),Decimal.of(19),Decimal.of(1),"STOPPED","RUNNING","WHEN_IDLE"),new RuntimeWorkerLifecycleService.Scope(Decimal.of(20),Decimal.of(18),Decimal.of(1),"STOPPED","RUNNING","WHEN_IDLE"),new RuntimeWorkerLifecycleService.Scope(Decimal.of(20),Decimal.of(19),Decimal.of(2),"STOPPED","RUNNING","WHEN_IDLE"))) {
                    var wrongFrozen=frozenStopped.deepCopy();((com.fasterxml.jackson.databind.node.ObjectNode)wrongFrozen).set("workerTransition",json.valueToTree(wrongScope));jdbc.update("UPDATE runtime_instance_operation SET frozen_inventory=? WHERE id=?",wrongFrozen.toString(),stoppedRestart.getId());
                    nativeMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(route).param("nativeTransportProtocol","v1").param("configRef",cfg.configRef()).requestAttr(RuntimeMachineAuthFilter.PRINCIPAL,auth)).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isForbidden());
                }jdbc.update("UPDATE runtime_instance_operation SET frozen_inventory=? WHERE id=?",stoppedRestart.getFrozenInventory(),stoppedRestart.getId());
                jdbc.update("UPDATE executor SET config_version=2 WHERE id=20");
                nativeMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(route).param("nativeTransportProtocol","v1").param("configRef","binding:20:2").requestAttr(RuntimeMachineAuthFilter.PRINCIPAL,auth)).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isForbidden());
                jdbc.update("UPDATE executor SET config_version=1 WHERE id=20");
                jdbc.update("UPDATE runtime_instance SET active_operation_id=NULL WHERE id=10");
                nativeMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(route).param("nativeTransportProtocol","v1").param("configRef",cfg.configRef()).requestAttr(RuntimeMachineAuthFilter.PRINCIPAL,auth)).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isForbidden());
                jdbc.update("UPDATE runtime_instance SET active_operation_id=? WHERE id=10",stoppedRestart.getId());
                jdbc.update("UPDATE runtime_instance_operation SET phase='FAILED' WHERE id=?",stoppedRestart.getId());
                nativeMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(route).param("nativeTransportProtocol","v1").param("configRef",cfg.configRef()).requestAttr(RuntimeMachineAuthFilter.PRINCIPAL,auth)).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isForbidden());
                jdbc.update("UPDATE runtime_instance_operation SET phase='REQUESTED' WHERE id=?",stoppedRestart.getId());
            }
            jdbc.update("UPDATE runtime_instance_operation SET phase='DRAINING' WHERE id=?",stoppedRestart.getId());
            var stoppedSnapshot=new WorkerSnapshot(current.executorId(),current.generation(),current.unitId(),current.processBirthId(),current.canonicalDataRoot(),current.storageRevision(),"STOPPED",List.of(transferred.grant().fence()),List.of(),current.proxyScope());
            var stoppedClosed=new RuntimeInstanceOperationService.ClosedWorker(stoppedSnapshot,true,true,true);
            tx.execute(status->lifecycle.prepare(auth,stoppedRestart.getRequestId(),2,List.of(stoppedClosed),restartBoot,replacementUnit,null,List.of(),List.of()));
            assertEquals(resumedDisposition,bindings.findManagedById(7L,20L).getDesiredState());assertEquals(!"NO_NEW_ASSIGNMENTS".equals(resumedDisposition),ProviderBindingPolicy.acceptsNew(bindings.findManagedById(7L,20L)));assertTrue(ProviderBindingPolicy.acceptsContinuation(bindings.findManagedById(7L,20L)));assertEquals("STOPPED",bindings.findManagedById(7L,22L).getDesiredState());assertEquals(20L,bindings.findManagedById(7L,20L).getWorkerGeneration());assertEquals("STOPPED",bindings.findManagedById(7L,21L).getDesiredState());
            jdbc.update("UPDATE runtime_instance_operation SET phase='VERIFYING' WHERE id=?",stoppedRestart.getId());
            var restarted=new WorkerSnapshot(Decimal.of(20),Decimal.of(20),"autowonder-install-worker-20-20.service","birth-20","/owned/root",Decimal.of(1),"IDLE",List.of(),List.of(),"install");f.online(Set.of(),Set.of(),20L);
            var restartedReceipt=new RuntimeInstanceOperationService.CandidateReceipt(stoppedRestart.getRequestId(),stoppedRestart.getTargetDigest(),restartBoot.revision(),restartBoot,List.of(),List.of(stoppedClosed),List.of(restarted),restartBoot,List.of(),List.of(),List.of(new RuntimeReadinessVerifier.AppliedWorker(restarted,cfg.configVersion(),cfg.configRef(),cfg.configSha256())));
            assertEquals("COMMITTED",tx.execute(status->lifecycle.complete(auth,new RuntimeInstanceOperationService.CommitProof(stoppedRestart.getRequestId(),Decimal.of(2),restartedReceipt))).phase());
            assertEquals(stoppedRestart.getRequestId(),ManagedWorkerObservation.resumedStop(instances.findById(7L,10L)));

            assertEquals(1L,jdbc.queryForObject("SELECT attempt FROM dispatch WHERE id=90",Long.class));assertEquals(1L,jdbc.queryForObject("SELECT execution_epoch FROM dispatch WHERE id=90",Long.class));

        }
    }    private static NativeTransportProtocol.NativeLifetimeRef nativeRef(InstanceRef instance,ExecutionWorkerAuthFilter.WorkerPrincipal worker,ExecutionOwnershipService.WorkerUnit unit,ProviderBindingPolicy.ProviderConfig provider,String name) {
        return new NativeTransportProtocol.NativeLifetimeRef(instance,Decimal.of(worker.executorId()),Decimal.of(worker.generation()),unit.invocationId(),unit.bootId(),unit.processBirthId(),name,provider,"sha256:"+"a".repeat(64),"sha256:"+"b".repeat(64),"sha256:"+"c".repeat(64),"sha256:"+"d".repeat(64),"native-birth-"+name,"scope:"+unit.cgroup(),"physical-"+name,"usage-"+name);
    }
    private static byte[] checkpointArchive() throws Exception {
        byte[] content="{\"schemaVersion\":\"autowonder.runtimeCheckpoint.v1\",\"repos\":[{\"name\":\"repo\",\"baseCommit\":\"1111111111111111111111111111111111111111\",\"headCommit\":\"2222222222222222222222222222222222222222\",\"branch\":\"original\"}]}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var tar=new java.io.ByteArrayOutputStream();byte[] header=new byte[512];byte[] name="checkpoint.json".getBytes(java.nio.charset.StandardCharsets.UTF_8);System.arraycopy(name,0,header,0,name.length);byte[] size=String.format("%011o",content.length).getBytes(java.nio.charset.StandardCharsets.US_ASCII);System.arraycopy(size,0,header,124,size.length);header[156]='0';tar.write(header);tar.write(content);tar.write(new byte[(512-content.length%512)%512+1024]);
        var bytes=new java.io.ByteArrayOutputStream();try(var gzip=new java.util.zip.GZIPOutputStream(bytes)){gzip.write(tar.toByteArray());}return bytes.toByteArray();
    }

}
