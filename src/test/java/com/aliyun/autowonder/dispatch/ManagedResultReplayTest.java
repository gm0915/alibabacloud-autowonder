package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.runtimeinstance.ManagedProtocol.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ManagedResultReplayTest {
    @Test void durableOriginSurvivesActionExpiryAndPurposeSeparatedKeyRotation() {
        byte[] oldKey=new byte[32],currentKey=new byte[32]; Arrays.fill(oldKey,(byte)11); Arrays.fill(currentKey,(byte)22);
        var time=Instant.parse("2026-11-12T00:00:00Z");
        var before=new ManagedExecutionGrant(oldKey,Clock.fixed(time,ZoneOffset.UTC));
        var instance=new InstanceRef("installation",Decimal.of(10),Decimal.of(7),Decimal.of(7));
        var fence=new ExecutionFence(Decimal.of(20),Decimal.of(3),Decimal.of(5),Decimal.of(30),null,Decimal.of(1));
        var origin=new ManagedResultOrigin(instance,fence,new ExecutionOwnershipService.ExecutionScope("reservation","/private/task30","operation30"),Decimal.of(42),"a".repeat(64),"b".repeat(64));
        var capsule=before.issueResultOrigin(origin);
        var action=before.issue(instance,fence,"reservation",time.plusSeconds(90));
        var after=new ManagedExecutionGrant(currentKey,Clock.fixed(time.plusSeconds(864000),ZoneOffset.UTC),List.of(oldKey));
        assertEquals(origin,after.verifyResultOrigin(capsule));
        assertThrows(SecurityException.class,()->after.verifyForRenewal(action));
        assertThrows(SecurityException.class,()->after.verify(new ExecutionGrant(fence,time.plusSeconds(864090).toString(),capsule)));
        assertThrows(SecurityException.class,()->after.verifyResultOrigin(action.credentialRef()));
        assertThrows(SecurityException.class,()->new ManagedExecutionGrant(currentKey,Clock.systemUTC()).verifyResultOrigin(capsule));
        assertThrows(SecurityException.class,()->after.verifyResultOrigin(capsule.substring(0,capsule.length()-1)+"!"));
        assertThrows(SecurityException.class,()->after.verifyResultOrigin("x".repeat(16385)));
        assertThrows(IllegalArgumentException.class,()->new ManagedExecutionGrant(currentKey,Clock.systemUTC(),Collections.nCopies(17,oldKey)));
    }
    @Test void additiveProofResponseFitsItsExplicitBudget() throws Exception {
        var instance=new InstanceRef("i".repeat(255),Decimal.of(Long.MAX_VALUE),Decimal.of(Long.MAX_VALUE),Decimal.of(Long.MAX_VALUE));
        var fence=new ExecutionFence(Decimal.of(Long.MAX_VALUE),Decimal.of(Long.MAX_VALUE),Decimal.of(Long.MAX_VALUE),Decimal.of(Long.MAX_VALUE),null,Decimal.of(Integer.MAX_VALUE));
        var response=new ExecutionHttpController.ProofResponse(instance,new ExecutionGrant(fence,"2026-11-12T00:00:00Z","x".repeat(8192)),"r".repeat(128),"2026-11-12T00:00:00Z","x".repeat(16384));
        assertTrue(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsBytes(response).length<32768);
    }

    @Test void actualDecisionTransactionAcceptsExpiredOriginAndReplaysWithoutActionRights() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                org.testcontainers.DockerClientFactory.instance().isDockerAvailable(),
                "Docker is required for real MySQL 8.4.4 integration semantics");
        try(var mysql=new org.testcontainers.containers.MySQLContainer<>(org.testcontainers.utility.DockerImageName.parse(System.getProperty("managed.mysql.image","mysql:8.4.4")).asCompatibleSubstituteFor("mysql")).withDatabaseName("p4_results").withUsername("test").withPassword("test")) {
            mysql.start();
            var db=new org.springframework.jdbc.datasource.DriverManagerDataSource(mysql.getJdbcUrl(),mysql.getUsername(),mysql.getPassword());
            try(var connection=db.getConnection()) { org.springframework.jdbc.datasource.init.ScriptUtils.executeSqlScript(connection,new org.springframework.core.io.FileSystemResource("docs/autowonder-schema.sql")); }
            var jdbc=new org.springframework.jdbc.core.JdbcTemplate(db);
            jdbc.update("INSERT INTO runtime_instance(id,workspace_id,installation_id,manager_epoch,workspace_authorization) VALUES(10,7,'installation',1,'[7]')");
            jdbc.update("INSERT INTO executor(id,tenant_id,agent_id,name,token_ref,management_mode,runtime_instance_id,worker_generation) VALUES(20,7,9,'worker','token-ref','managed',10,3)");
            jdbc.update("INSERT INTO agent(id,tenant_id,name,status) VALUES(9,7,'agent','OFFLINE')");
            jdbc.update("INSERT INTO workitem(id,tenant_id,work_type,title) VALUES(11,7,'TASK','result')");
            jdbc.update("INSERT INTO dispatch(id,tenant_id,source_type,workitem_id,agent_id,executor_id,status,attempt,idempotency_key,execution_epoch,owner_worker_generation,lease_expires_at) VALUES(30,7,'WORKITEM',11,9,20,'RUNNING',1,'result',5,3,DATE_SUB(NOW(),INTERVAL 1 DAY))");
            byte[] key=new byte[32];Arrays.fill(key,(byte)11);
            var proofs=new ManagedExecutionGrant(key,Clock.systemUTC());
            var instance=new InstanceRef("installation",Decimal.of(10),Decimal.of(7),Decimal.of(7));
            var fence=new ExecutionFence(Decimal.of(20),Decimal.of(3),Decimal.of(5),Decimal.of(30),null,Decimal.of(1));
            var origin=new ManagedResultOrigin(instance,fence,new ExecutionOwnershipService.ExecutionScope("reservation","/private/task30","op30"),null,null,"b".repeat(64));
            String capsule=proofs.issueResultOrigin(origin);
            var verifier=new ExecutionFenceVerifier(jdbc,proofs,new com.aliyun.autowonder.runtimeinstance.ManagedCompatibilityGate(true,()->true,Set.of("v1")));
            var auth=new ManagedResultAuthorizationService(proofs,verifier);
            var worker=new ExecutionWorkerAuthFilter.WorkerPrincipal(7,20,10,3,"token-ref");
            var store=new DispatchResultStore(jdbc,new org.springframework.jdbc.datasource.DataSourceTransactionManager(db));
            var dao=org.mockito.Mockito.mock(DispatchDao.class);
            org.mockito.Mockito.when(dao.findById(30L)).thenAnswer(call->{
                var row=jdbc.queryForMap("SELECT * FROM dispatch WHERE id=30");
                var value=new DispatchDO();value.setId(30L);value.setTenantId(7L);value.setWorkitemId(11L);value.setAgentId(9L);value.setExecutorId(20L);
                value.setStatus((String)row.get("status"));value.setAttempt(((Number)row.get("attempt")).intValue());value.setExecutionEpoch(((Number)row.get("execution_epoch")).longValue());value.setOwnerWorkerGeneration(3L);return value;
            });
            var dispatches=org.mockito.Mockito.mock(DispatchService.class);
            org.mockito.Mockito.when(dispatches.onResult(7L,20L,30,false,null,"failure",false,false,null)).thenAnswer(call->{jdbc.update("UPDATE dispatch SET status='FAILED' WHERE id=30");return true;});
            var recovery=org.mockito.Mockito.mock(DispatchRecoveryService.class);
            var coordinator=new DispatchResultCoordinator(store,dao,dispatches,org.mockito.Mockito.mock(DispatchCheckpointService.class),org.mockito.Mockito.mock(DispatchPauseService.class),recovery,org.mockito.Mockito.mock(HandoffService.class),org.mockito.Mockito.mock(com.aliyun.autowonder.guidance.GuidanceService.class),org.mockito.Mockito.mock(com.aliyun.autowonder.guidance.InteractionWorkflowService.class),org.mockito.Mockito.mock(com.aliyun.autowonder.scheduledtask.compat.ScheduledTaskCapabilityGuard.class));
            org.springframework.test.util.ReflectionTestUtils.setField(coordinator,"resultAuthorizations",auth);
            var frame=new com.aliyun.autowonder.json.JSONObject();frame.put("type","TASK_RESULT");frame.put("dispatchId",30L);frame.put("resultProtocolVersion",2);frame.put("resultId",UUID.randomUUID().toString());frame.put("success",false);frame.put("error","failure");
            var accepted=auth.withBinding(worker,capsule,null,()->coordinator.handle(7,20,frame));
            assertEquals("ACCEPTED",accepted.ack().getString("disposition"));
            assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM dispatch_result_decision WHERE managed_origin IS NOT NULL",Integer.class));
            assertFalse(accepted.ack().containsKey("managed_origin"));
            jdbc.update("UPDATE dispatch SET execution_epoch=6,attempt=2 WHERE id=30");
            assertEquals(com.aliyun.autowonder.json.JSON.parseObject(accepted.ack().toJSONString()),auth.withBinding(worker,capsule,null,()->coordinator.handle(7,20,frame)).ack());
            var conflict=new com.aliyun.autowonder.json.JSONObject(frame);conflict.put("error","different");
            assertEquals("RESULT_ID_CONFLICT",auth.withBinding(worker,capsule,null,()->coordinator.handle(7,20,conflict)).ack().getString("reasonCode"));
            var unseen=new com.aliyun.autowonder.json.JSONObject(frame);unseen.put("resultId",UUID.randomUUID().toString());
            assertEquals("STALE_EXECUTION_OWNER",auth.withBinding(worker,capsule,null,()->coordinator.handle(7,20,unseen)).ack().getString("reasonCode"));
            jdbc.update("UPDATE executor SET worker_generation=4 WHERE id=20");
            var successor=new ExecutionWorkerAuthFilter.WorkerPrincipal(7,20,10,4,"token-ref");
            assertEquals("RESULT_AUTHORIZATION_REJECTED",auth.withBinding(successor,capsule,null,()->coordinator.handle(7,20,frame)).ack().getString("reasonCode"));
            org.mockito.Mockito.verify(dispatches,org.mockito.Mockito.times(1)).onResult(7L,20L,30,false,null,"failure",false,false,null);
            assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM dispatch_result_decision",Integer.class));
        }
    }
}
