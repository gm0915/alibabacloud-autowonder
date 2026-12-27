package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.runtimeinstance.*;

import com.aliyun.autowonder.executor.*;
import com.aliyun.autowonder.conversation.*;
import com.aliyun.autowonder.dispatch.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.time.Clock;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.*;
import org.springframework.core.io.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.utility.DockerImageName;
import static org.junit.jupiter.api.Assertions.*;

/** Real DB replacement/identity/admission boundaries; native provider/OS producers are not simulated PASS. */
class ProviderBindingPolicyMySqlTest {
    @Test void replacementKeepsOriginalNativeSessionAndNoNewAssignmentsSeparatesFirstSendFromContinuation() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                org.testcontainers.DockerClientFactory.instance().isDockerAvailable(),
                "Docker is required for real MySQL 8.4.4 integration semantics");
        try(var mysql=new MySQLContainer<>(DockerImageName.parse(System.getProperty("managed.mysql.image","mysql:8.4.4")).asCompatibleSubstituteFor("mysql"))
                .withDatabaseName("p5_affinity").withUsername("test").withPassword("test")
                .withCreateContainerCmdModifier(cmd->cmd.getHostConfig().withMemory(768L*1024*1024).withNanoCPUs(1000000000L))) {
            mysql.start();
            var db=new DriverManagerDataSource(mysql.getJdbcUrl(),mysql.getUsername(),mysql.getPassword());
            try(var connection=db.getConnection()) {
                ScriptUtils.executeSqlScript(connection,new FileSystemResource("docs/autowonder-schema.sql"));
                ScriptUtils.executeSqlScript(connection,new FileSystemResource("docs/migration/V158__provider_binding_identity.sql"));
                ScriptUtils.executeSqlScript(connection,new FileSystemResource("docs/migration/V158__provider_binding_identity.sql"));
            }
            try(var connection=db.getConnection()) {
                ScriptUtils.executeSqlScript(connection,new FileSystemResource("docs/migration/V134__qca_binding_credentials.sql"));
            }
            assertTrue(new ManagedSchemaCapability().detect(db));
            var jdbc=new JdbcTemplate(db);
            var config=new org.apache.ibatis.session.Configuration(); config.setMapUnderscoreToCamelCase(true);
            var factory=new SqlSessionFactoryBean(); factory.setDataSource(db); factory.setConfiguration(config);
            factory.setMapperLocations(new ClassPathResource("mapping/ExecutorDao.xml"),new ClassPathResource("mapping/RuntimeInstanceDao.xml"));
            var sql=new SqlSessionTemplate(factory.getObject());
            var gate=new ManagedCompatibilityGate(true,()->true,Set.of("v1"));
            var tm=new DataSourceTransactionManager(db); var tx=new TransactionTemplate(tm);
            var tokens=new LocalHashTokenService();
            var policy=new ProviderBindingPolicy(sql.getMapper(ExecutorDao.class),sql.getMapper(RuntimeInstanceDao.class),gate,jdbc,tokens);
            var environment=new ManagedProtocol.EnvironmentRef("local","original-data-root",List.of());
            var original=new ProviderBindingPolicy.ProviderConfig("qoder","account-a",environment,"v1");
            var session=new ManagedProtocol.SessionRef("qoder","account-a","original-native-session",environment,"v1");
            var json=new ObjectMapper();
            jdbc.update("INSERT INTO runtime_instance(id,workspace_id,installation_id,workspace_authorization,manager_epoch,desired_revision,observed_revision,commit_revision,desired_release,admission_state,lifecycle_state) VALUES(10,7,'installation-a','7',1,1,1,1,'r','OPEN','READY')");
            jdbc.update("INSERT INTO executor(id,tenant_id,agent_id,name,token_ref,client_kind,launch_config,config_version,runtime_instance_id,management_mode,provider_id,provider_identity,desired_state,observed_config_version,worker_generation) VALUES(20,7,9,'original','old-credential','QODER_CLI','{\"model\":\"auto\"}',3,10,'managed','qoder',?,'READY',3,4)",json.writeValueAsString(original));
            jdbc.update("INSERT INTO agent_conversation(id,tenant_id,agent_id,agent_version_id,channel,channel_conversation_id,executor_id,cli_session_ref,session_ref) VALUES(30,7,9,50,'DINGTALK','original',20,'original-native-session',?)",ManagedProtocol.encode(ManagedProtocol.managed("sessionRef/v1",session)));
            jdbc.update("INSERT INTO agent_conversation_turn(id,tenant_id,conversation_id,direction,status,dispatch_attempt) VALUES(40,7,30,'IN','PROCESSING',1)");
            var replacement=new ProviderBindingPolicy.ProviderConfig("qodercn","account-b",environment,"v1");
            var next=tx.execute(status->policy.replaceProvider(new ProviderBindingPolicy.BindingId(7,20),replacement,3));
            assertNotEquals(20L,next.executorId());
            assertEquals("NO_NEW_ASSIGNMENTS",jdbc.queryForObject("SELECT desired_state FROM executor WHERE id=20",String.class));
            assertEquals(3,jdbc.queryForObject("SELECT config_version FROM executor WHERE id=20",Integer.class));
            assertEquals("old-credential",jdbc.queryForObject("SELECT token_ref FROM executor WHERE id=20",String.class));
            assertNotNull(jdbc.queryForObject("SELECT token_ref FROM executor WHERE id=?",String.class,next.executorId()));
            var conv=new AgentConversationDO(); conv.setId(30L); conv.setTenantId(7L); conv.setExecutorId(20L); conv.setCliSessionRef("original-native-session");
            assertEquals(20L,policy.continuationOwner(conv));
            assertEquals(session,policy.resolveSession(conv));
            assertEquals("CLOSED",jdbc.queryForObject("SELECT admission_state FROM runtime_instance WHERE id=10",String.class));
            assertFalse(policy.eligible(20,true,Set.of("conversation")));
            reobserveReplacement(sql.getMapper(ExecutorDao.class),sql.getMapper(RuntimeInstanceDao.class),jdbc,policy,tx);
            assertFalse(policy.eligible(20,false,Set.of("conversation")));
            assertTrue(policy.eligible(20,true,Set.of("conversation")));
            assertFalse(policy.eligible(20,true,Set.of("unsupported-remote-browser")));
            assertTrue(policy.currentWorker(20,4L)); assertFalse(policy.currentWorker(20,3L));
            // The mutable model is refreshed without replacing identity or native session.
            jdbc.update("UPDATE executor SET launch_config='{\"model\":\"performance\"}' WHERE id=20");
            assertEquals(session,policy.resolveSession(conv));
            byte[] key=new byte[32];Arrays.fill(key,(byte)23);
            var proofs=new ManagedExecutionGrant(key,Clock.systemUTC());
            var ownership=new ExecutionOwnershipService(jdbc,tm,new ExecutionFenceVerifier(jdbc,proofs,gate),proofs,90);
            org.springframework.test.util.ReflectionTestUtils.setField(ownership,"providerBindings",policy);
            var worker=new ExecutionWorkerAuthFilter.WorkerPrincipal(7,20,10,4,"old-credential");
            assertEquals(20L,ownership.prepare(worker,null,40L,1).fence().executorId().value());
            jdbc.update("INSERT INTO agent_conversation(id,tenant_id,agent_id,agent_version_id,channel,channel_conversation_id,executor_id) VALUES(31,7,9,50,'DINGTALK','new-firstsend',20)");
            jdbc.update("INSERT INTO agent_conversation_turn(id,tenant_id,conversation_id,direction,status,dispatch_attempt) VALUES(41,7,31,'IN','PROCESSING',1)");
            assertThrows(IllegalStateException.class,()->ownership.prepare(worker,null,41L,1));
            assertThrows(SecurityException.class,()->ownership.prepare(new ExecutionWorkerAuthFilter.WorkerPrincipal(7,20,10,3,"old-credential"),null,40L,1));
            assertThrows(IllegalStateException.class,()->tx.execute(status->policy.replaceProvider(new ProviderBindingPolicy.BindingId(7,20),replacement,2)));
            var snapshot=new LinkedHashMap<String,Object>();snapshot.put("provider_id","qoder");snapshot.put("config_version",3);
            snapshot.put("providerIdentity",original);snapshot.put("cliSessionRef","original-native-session");snapshot.put("agentVersionId",50);
            jdbc.update("UPDATE agent_conversation_turn SET owner_executor_id=20,owner_worker_generation=4,execution_epoch=1,provider_config_snapshot=? WHERE id=40",json.writeValueAsString(snapshot));
            assertTrue(Boolean.TRUE.equals(tx.execute(status->policy.recordSession(7,30,40,"native-next"))));
            assertEquals("original-native-session",policy.turnSnapshot(7,30,40,20).path("cliSessionRef").asText());
            conv.setSessionRef(null);conv.setCliSessionRef("native-next");
            assertEquals("native-next",policy.resolveSession(conv).sessionId());
            jdbc.update("UPDATE executor SET is_deleted=1 WHERE id=20");
            assertThrows(ProviderBindingPolicy.SessionIdentityMismatch.class,()->policy.continuationOwner(conv));
            jdbc.update("UPDATE executor SET is_deleted=0 WHERE id=20");
            // No guessed backfill for historical native sessions with an unknown identity.
            jdbc.update("UPDATE agent_conversation SET session_ref=NULL WHERE id=30");conv.setSessionRef(null);
            assertThrows(ProviderBindingPolicy.SessionIdentityMismatch.class,()->policy.continuationOwner(conv));
        }
    }
    /** Simulated private local facts, consumed through the real inventory writer; never native qualification. */
    private void reobserveReplacement(ExecutorDao executors,RuntimeInstanceDao instances,JdbcTemplate jdbc,
            ProviderBindingPolicy policy,TransactionTemplate tx) throws Exception {
        var json=new ObjectMapper();var row=instances.findById(7L,10L);
        var ref=new ManagedProtocol.InstanceRef(row.getInstallationId(),ManagedProtocol.Decimal.of(10),ManagedProtocol.Decimal.of(7),ManagedProtocol.Decimal.of(7));
        var fence=new ManagedProtocol.ControlFence(ManagedProtocol.Decimal.of(1),ManagedProtocol.Decimal.of(row.getDesiredRevision()),ManagedProtocol.Decimal.of(1));
        var boot=new ManagedProtocol.BootRecord(ManagedProtocol.Decimal.of(1),"a".repeat(64),null,null,"CLOSED");
        var committed=new RuntimeInstanceOperationDO();committed.setId(100L);committed.setRequestId("original-install");committed.setPhase("COMMITTED");committed.setTargetRelease("r");committed.setTargetDigest("a".repeat(64));committed.setReceipt(json.writeValueAsString(Map.of("receipt",Map.of("actualBootRecord",boot))));
        var operations=org.mockito.Mockito.mock(RuntimeInstanceOperationDao.class);org.mockito.Mockito.when(operations.findLatestCommittedUpgrade(7L,10L)).thenReturn(committed);
        var registry=org.mockito.Mockito.mock(ExecutorRegistry.class);var presence=org.mockito.Mockito.mock(com.aliyun.autowonder.websocket.PresenceManager.class);
        org.mockito.Mockito.when(presence.runtimeManagerOnline(7,10)).thenReturn(true);policy.setPresence(presence);
        var facts=new ArrayList<RuntimeReadinessVerifier.AppliedWorker>();
        for(var binding:executors.listManagedByInstance(7L,10L,0,100)) {
            String session="ws-"+binding.getId();
            org.mockito.Mockito.when(presence.isExecutorOnline(binding.getId())).thenReturn(true);org.mockito.Mockito.when(presence.isCurrentSession(binding.getId(),session)).thenReturn(true);
            org.mockito.Mockito.when(registry.currentDispatchSnapshot(binding.getId())).thenReturn(Optional.of(new ExecutorDispatchSnapshot(session,5,true,true,Set.of(),Set.of(),Set.of(),Set.of(),null,System.currentTimeMillis(),null,binding.getWorkerGeneration())));
            // A binding that never saved concurrency resolves the documented default 10 in its protected version.
            var payload=new LinkedHashMap<String,Object>();payload.put("memoryMode","platform");payload.put("maxConcurrentDispatches",10);payload.put("model","auto");payload.put("reasoningEffort",null);payload.put("contextWindow",null);payload.put("workspaceRoot",null);payload.put("daemonName",null);payload.put("debug",false);
            String hash=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(payload)));
            var snapshot=new ManagedProtocol.WorkerSnapshot(ManagedProtocol.Decimal.of(binding.getId()),ManagedProtocol.Decimal.of(binding.getWorkerGeneration()),"unit-"+binding.getId(),"birth-"+binding.getId(),"/owned/"+binding.getId(),ManagedProtocol.Decimal.of(1),"IDLE",List.of(),List.of(),row.getInstallationId());
            facts.add(new RuntimeReadinessVerifier.AppliedWorker(snapshot,ManagedProtocol.Decimal.of(binding.getConfigVersion()),"binding:"+binding.getId()+":"+binding.getConfigVersion(),hash));
        }
        var amounts=Map.of("localProcessSlots",10,"remoteSessions",10,"toolSlots",10,"eventBufferBytes",10000,"diskBytes",10000);
        var resources=json.valueToTree(Map.of("instanceRef",ref,"controlFence",fence,"capacity",amounts,"occupied",amounts,"reservationCount",0,"fixedCount",0));
        var proxy=json.valueToTree(Map.of("protocol",1,"installationId",row.getInstallationId(),"endpoint","https://127.0.0.1:1234","caPath","/owned/ca","caGeneration","ca","caFingerprint","b".repeat(64),"processGeneration","proxy","owner",Map.of("pid",1,"bootId","boot","birthId","birth","invocationId","invocation","cgroup","/owned")));
        var control=new RuntimeInstanceService(instances,executors,new RuntimeCredentialService(),com.aliyun.autowonder.security.crypto.TestSecretCrypto.create(),org.mockito.Mockito.mock(TokenService.class),new ManagedCompatibilityGate(true,()->true,Set.of("v1")),presence,org.mockito.Mockito.mock(RuntimeReleaseController.class));
        control.setReadinessVerifier(new RuntimeReadinessVerifier(operations,executors,registry,presence,policy,jdbc));
        var auth=new RuntimeCredentialService.InstanceAuth(7,10,7,RuntimeCredentialService.Scope.MANAGER);
        var proof=new RuntimeReadinessVerifier.Readiness(ref,fence,boot,facts,resources,proxy);
        assertEquals("OPEN",tx.execute(status->control.reportInventory(auth,new RuntimeInstanceService.InventoryReport(1,row.getDesiredRevision(),"r","DEGRADED","{}",proof))).admissionState());
    }

}
