package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.runtimeinstance.*;
import com.aliyun.autowonder.runtimeinstance.ManagedProtocol.*;
import com.aliyun.autowonder.runtimeinstance.RuntimeCredentialService.*;
import com.aliyun.autowonder.executor.*;
import com.aliyun.autowonder.conversation.*;
import com.aliyun.autowonder.websocket.*;
import com.aliyun.autowonder.redis.RedisManager;
import com.aliyun.autowonder.security.crypto.SecretCrypto;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.*;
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
import org.mockito.ArgumentCaptor;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Real admission/accepted-stop/re-admission and persisted transport references.
 * Manager OS-stop facts are explicit fixtures, not native closure qualification. */
class ConversationTurnRecoverySnapshotMySqlTest {
    @Test void originalTurnSnapshotSurvivesRecoveryAndNextTurnCapturesNewNativeSession() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                org.testcontainers.DockerClientFactory.instance().isDockerAvailable(),
                "Docker is required for real MySQL 8.4.4 integration semantics");
        try(var mysql=new MySQLContainer<>(DockerImageName.parse(System.getProperty("managed.mysql.image","mysql:8.4.4")).asCompatibleSubstituteFor("mysql"))
                .withDatabaseName("p5_snapshot_recovery").withUsername("test").withPassword("test")
                .withCreateContainerCmdModifier(cmd->cmd.getHostConfig().withMemory(768L*1024*1024).withNanoCPUs(1000000000L))) {
            mysql.start();
            var db=new DriverManagerDataSource(mysql.getJdbcUrl(),mysql.getUsername(),mysql.getPassword());
            try(var connection=db.getConnection()) { ScriptUtils.executeSqlScript(connection,new FileSystemResource("docs/autowonder-schema.sql")); }
            var jdbc=new JdbcTemplate(db); var tm=new DataSourceTransactionManager(db);var tx=new TransactionTemplate(tm);
            var config=new org.apache.ibatis.session.Configuration();config.setMapUnderscoreToCamelCase(true);
            var factory=new SqlSessionFactoryBean();factory.setDataSource(db);factory.setConfiguration(config);
            factory.setMapperLocations(new ClassPathResource("mapping/ExecutorDao.xml"),new ClassPathResource("mapping/RuntimeInstanceDao.xml"));
            var sql=new SqlSessionTemplate(factory.getObject());
            var gate=new ManagedCompatibilityGate(true,()->true,Set.of("v1"));var tokens=new LocalHashTokenService();
            var bindings=sql.getMapper(ExecutorDao.class);var instances=sql.getMapper(RuntimeInstanceDao.class);
            var policy=new ProviderBindingPolicy(bindings,instances,gate,jdbc,tokens);
            var runtime=new RuntimeInstanceService(instances,bindings,new RuntimeCredentialService(),mock(SecretCrypto.class),tokens,gate,mock(PresenceManager.class),mock(RuntimeReleaseController.class));
            var identity=new ProviderBindingPolicy.ProviderConfig("qoder","account-a",new EnvironmentRef("local","original-root",List.of()),"v1");
            var json=new ObjectMapper();
            jdbc.update("INSERT INTO runtime_instance(id,workspace_id,installation_id,workspace_authorization,manager_epoch,desired_revision,observed_revision,commit_revision,admission_state,lifecycle_state) VALUES(10,7,'installation-a','7',1,1,1,1,'OPEN','READY')");
            jdbc.update("INSERT INTO executor(id,tenant_id,agent_id,name,token_ref,client_kind,launch_config,config_version,runtime_instance_id,management_mode,provider_id,provider_identity,desired_state,observed_config_version,worker_generation) VALUES(20,7,9,'original','old-credential','QODER_CLI','{\"model\":\"auto\"}',3,10,'managed','qoder',?,'READY',3,4)",json.writeValueAsString(identity));
            byte[] key=new byte[32];Arrays.fill(key,(byte)23);var proofs=new ManagedExecutionGrant(key,Clock.systemUTC());
            var ownership=new ExecutionOwnershipService(jdbc,tm,new ExecutionFenceVerifier(jdbc,proofs,gate),proofs,90);
            ownership.setRuntimeInstances(runtime);org.springframework.test.util.ReflectionTestUtils.setField(ownership,"providerBindings",policy);
            var worker=new ExecutionWorkerAuthFilter.WorkerPrincipal(7,20,10,4,"old-credential");
            var manager=new InstanceAuth(7,10,7,Scope.MANAGER);
            for(int scenario=0;scenario<2;scenario++) {
                long conversation=30+scenario;long turn=40+scenario*2;String original=scenario==0?"session-A":null;
                jdbc.update("INSERT INTO agent_conversation(id,tenant_id,agent_id,agent_version_id,channel,channel_conversation_id,executor_id,cli_session_ref) VALUES(?,7,9,50,'DINGTALK',?,20,?)",conversation,"conversation-"+scenario,original);
                jdbc.update("INSERT INTO agent_conversation_turn(id,tenant_id,conversation_id,direction,status,dispatch_attempt) VALUES(?,7,?,'IN','PROCESSING',1)",turn,conversation);
                var first=prepare(ownership,worker,manager,turn);
                assertTrue(ownership.admitConversation(new ManagedAdmissionCoordinator.Prepared(worker,first,"test-session"),()->true));
                var firstSnapshot=json.readTree(jdbc.queryForObject("SELECT provider_config_snapshot FROM agent_conversation_turn WHERE id=?",String.class,turn));
                var firstOrigin=proofs.verifyResultOrigin(ownership.currentGrant(7,20,null,turn).resultOriginCapsule());
                // Actual status-session consumer changes only the live/native session fact to B.
                assertTrue(Boolean.TRUE.equals(tx.execute(status->policy.recordSession(7,conversation,turn,"session-B"))));
                jdbc.update("UPDATE executor SET config_version=4,observed_config_version=4,launch_config='{\"model\":\"performance\"}' WHERE id=20");
                jdbc.update("UPDATE agent_conversation SET agent_version_id=51 WHERE id=?",conversation);
                var stopped=new ExecutionOwnershipService.StopReceipt("stop-"+turn,first.fence(),first.unit(),"CONFIRMED_STOPPED",false,false,first.unit().childBirthIds(),Instant.now().toString(),first.scope(),true,true,true,"a".repeat(64));
                ownership.attestStopped(manager,new ExecutionOwnershipService.StopAttestation(first.controlFence(),stopped));
                assertTrue(ownership.hasAcceptedStop(7,first.fence()));
                var recovery=prepare(ownership,worker,manager,turn);
                assertTrue(ownership.admitConversation(new ManagedAdmissionCoordinator.Prepared(worker,recovery,"test-session"),()->true));
                var recoveredSnapshot=json.readTree(jdbc.queryForObject("SELECT provider_config_snapshot FROM agent_conversation_turn WHERE id=?",String.class,turn));
                assertEquals(firstSnapshot,recoveredSnapshot,"same-turn recovery must retain original admission snapshot");
                var recoveredOrigin=proofs.verifyResultOrigin(ownership.currentGrant(7,20,null,turn).resultOriginCapsule());
                assertEquals(firstOrigin.providerConfigSha256(),recoveredOrigin.providerConfigSha256());
                assertEquals(firstOrigin.fence().executionEpoch().value()+1,recoveredOrigin.fence().executionEpoch().value());
                var conv=new AgentConversationDO();conv.setId(conversation);conv.setTenantId(7L);conv.setAgentId(9L);conv.setAgentVersionId(51L);conv.setExecutorId(20L);conv.setChannel("DINGTALK");conv.setCliSessionRef("session-B");
                var redis=mock(RedisManager.class);var capabilities=mock(ConversationCapabilityService.class);
                when(capabilities.prepare(any(),anyLong())).thenAnswer(call->{AgentConversationDO frozen=call.getArgument(0);return new ConversationCapabilitySnapshot(frozen.getAgentVersionId(),"https://bundle","sha","hash","legacy-actor-token",Map.of());});
                var transport=new WsConversationTransport(mock(SessionRegistry.class),redis,capabilities);transport.setProviderBindings(policy);transport.setExecutionOwnership(ownership);
                transport.send(conv,turn,"same turn","prompt",1);
                var payload=ArgumentCaptor.forClass(String.class);verify(redis).publish(eq(WsDispatchTransport.BROADCAST_CHANNEL),payload.capture());
                assertEquals(original==null?"":original,json.readTree(payload.getValue()).path("cliSessionRef").asText());
                assertEquals(50,json.readTree(payload.getValue()).path("agentVersionId").asLong());
                assertEquals("session-B",jdbc.queryForObject("SELECT cli_session_ref FROM agent_conversation WHERE id=?",String.class,conversation));
                // A distinct turn retains the existing mutable per-turn refresh boundary.
                jdbc.update("INSERT INTO agent_conversation_turn(id,tenant_id,conversation_id,direction,status,dispatch_attempt) VALUES(?,7,?,'IN','PROCESSING',1)",turn+1,conversation);
                var next=prepare(ownership,worker,manager,turn+1);
                assertTrue(ownership.admitConversation(new ManagedAdmissionCoordinator.Prepared(worker,next,"test-session"),()->true));
                var nextSnapshot=policy.turnSnapshot(7,conversation,turn+1,20);
                assertEquals("session-B",nextSnapshot.path("cliSessionRef").asText());assertEquals(51,nextSnapshot.path("agentVersionId").asLong());assertEquals(4,nextSnapshot.path("config_version").asInt());
                jdbc.update("UPDATE executor SET config_version=3,observed_config_version=3 WHERE id=20");
            }
        }
    }
    private ExecutionOwnershipService.Preparation prepare(ExecutionOwnershipService ownership,ExecutionWorkerAuthFilter.WorkerPrincipal worker,InstanceAuth manager,long turn) {
        var requested=ownership.prepare(worker,null,turn,1);var fence=requested.fence();
        var unit=new ExecutionOwnershipService.WorkerUnit("unit","invocation-"+turn+"-"+fence.executionEpoch().value(),"boot","birth","/worker",List.of("child-"+turn));
        var scope=new ExecutionOwnershipService.ExecutionScope("reservation-"+turn+"-"+fence.executionEpoch().value(),"/private/turn-"+turn,"operation-"+turn);
        var budget=new ExecutionBudget(scope.reservationId(),requested.instanceRef(),fence.executorId(),fence.workerGeneration(),fence.executionEpoch(),new BudgetLimits(Decimal.of(1),Decimal.of(0),Decimal.of(1),Decimal.of(100),Decimal.of(100),Map.of()),List.of(scope.executionRoot()),List.of());
        ownership.attestPrepared(manager,new ExecutionOwnershipService.PreparedAttestation(requested.requestId(),fence,requested.controlFence(),unit,budget,scope));
        return new ExecutionOwnershipService.Preparation(requested.requestId(),requested.instanceRef(),requested.controlFence(),fence,requested.expiresAt(),"PREPARED",unit,budget,scope);
    }
}
