package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.artifact.*;
import com.aliyun.autowonder.storage.*;
import com.aliyun.autowonder.runtimeinstance.*;
import com.aliyun.autowonder.runtimeinstance.ManagedProtocol.*;
import com.aliyun.autowonder.mcp.McpAccessTokenService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.core.io.*;
import org.springframework.test.util.ReflectionTestUtils;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.utility.DockerImageName;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ManagedStoragePublicationTest {
    private static DispatchDO currentDispatch(){var row=new DispatchDO();row.setId(30L);row.setTenantId(7L);row.setExecutorId(20L);return row;}
    @Test void requirementPreparationCannotPublishAfterTransferAndCollectorCannotDeleteAttachedBytes() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                org.testcontainers.DockerClientFactory.instance().isDockerAvailable(),
                "Docker is required for real MySQL 8.4.4 integration semantics");
        try(var mysql=new MySQLContainer<>(DockerImageName.parse(System.getProperty("managed.mysql.image","mysql:8.4.4")).asCompatibleSubstituteFor("mysql")).withDatabaseName("p4_storage").withUsername("test").withPassword("test")) {
            mysql.start();var db=new DriverManagerDataSource(mysql.getJdbcUrl(),mysql.getUsername(),mysql.getPassword());
            try(var c=db.getConnection()) {ScriptUtils.executeSqlScript(c,new FileSystemResource("docs/autowonder-schema.sql"));}
            var jdbc=new JdbcTemplate(db);var manager=new DataSourceTransactionManager(db);
            jdbc.update("INSERT INTO runtime_instance(id,workspace_id,installation_id,manager_epoch,workspace_authorization) VALUES(10,7,'installation-A',1,'[7]')");
            jdbc.update("INSERT INTO executor(id,tenant_id,agent_id,name,token_ref,management_mode,runtime_instance_id,worker_generation) VALUES(20,7,9,'worker','encrypted-worker','managed',10,3)");
            jdbc.update("INSERT INTO agent(id,tenant_id,name,status) VALUES(9,7,'agent','OFFLINE')");
            jdbc.update("INSERT INTO workitem(id,tenant_id,work_type,title) VALUES(11,7,'TASK','source'),(12,7,'TASK','target')");
            jdbc.update("INSERT INTO dispatch(id,tenant_id,source_type,workitem_id,agent_id,executor_id,status,attempt,idempotency_key,execution_epoch,owner_worker_generation,lease_expires_at) VALUES(30,7,'WORKITEM',11,9,20,'RUNNING',1,'p4-storage',5,3,?)",java.sql.Timestamp.from(Instant.now().plusSeconds(3600)));
            byte[] key=new byte[32];Arrays.fill(key,(byte)19);
            var proofs=new ManagedExecutionGrant(key,Clock.systemUTC());
            var verifier=new ExecutionFenceVerifier(jdbc,proofs,new ManagedCompatibilityGate(true,()->true,Set.of("v1")));
            verifier.configureTransactions(manager);var guard=new ManagedWriteGuard(verifier);guard.configureTransactions(manager);
            var identity=new McpAccessTokenService.ManagedExecution(new InstanceRef("installation-A",Decimal.of(10),Decimal.of(7),Decimal.of(7)),new ExecutionFence(Decimal.of(20),Decimal.of(3),Decimal.of(5),Decimal.of(30),null,Decimal.of(1)));
            var principal=new McpAccessTokenService.Principal(7L,1L,9L,com.aliyun.autowonder.access.WorkspaceAccessLevel.READ_WRITE,McpAccessTokenService.CredentialType.DISPATCH,null,identity);
            var transfer=new AtomicBoolean(true);
            var storage=new InMemoryObjectStorage() {
                @Override public StoredObject put(String bucket,String path,byte[] bytes) {
                    assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive(),"network preparation cannot own the DB transaction");
                    var stored=super.put(bucket,path,bytes);
                    if(transfer.getAndSet(false)) jdbc.update("UPDATE dispatch SET execution_epoch=6 WHERE id=30");
                    return stored;
                }
            };
            var properties=new OssProperties();properties.setArtifactBucket("artifacts");
            var staging=new ManagedRequirementStaging(jdbc,storage,properties,manager,true);
            var factory=new org.mybatis.spring.SqlSessionFactoryBean();factory.setDataSource(db);
            var config=new org.apache.ibatis.session.Configuration();config.setDatabaseId("autowonder-source-aware");factory.setConfiguration(config);
            factory.setMapperLocations(new ClassPathResource("mapping/ArtifactDao.xml"));
            var dao=new org.mybatis.spring.SqlSessionTemplate(factory.getObject()).getMapper(ArtifactDao.class);
            var workitems=mock(com.aliyun.autowonder.workitem.WorkitemDao.class);var target=new com.aliyun.autowonder.workitem.WorkitemDO();target.setId(12L);target.setTenantId(7L);when(workitems.findById(12L)).thenReturn(target);
            var service=new RequirementDocumentService(dao,workitems,mock(com.aliyun.autowonder.scheduledtask.ScheduledTaskDao.class),storage,mock(com.aliyun.autowonder.audit.AuditLogService.class),properties);
            ReflectionTestUtils.setField(service,"managedWrites",guard);ReflectionTestUtils.setField(service,"managedStaging",staging);
            assertThrows(SecurityException.class,()->guard.withMcp(principal,()->service.uploadMcp(12,"spec.md","first".getBytes(),7,1,null)));
            assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM artifact",Integer.class));
            jdbc.update("UPDATE dispatch SET execution_epoch=5 WHERE id=30");
            var published=guard.withMcp(principal,()->service.uploadMcp(12,"spec.md","first".getBytes(),7,1,null));
            assertEquals("requirements/spec.md",published.getName());
            String ref=jdbc.queryForObject("SELECT oss_ref FROM artifact",String.class);assertTrue(ManagedRequirementStaging.reserved(ref));
            assertThrows(com.aliyun.autowonder.common.error.BizException.class,()->guard.withMcp(principal,()->service.uploadMcp(12,"spec.md","changed".getBytes(),7,1,null)));
            assertArrayEquals("first".getBytes(),storage.get(ref));
            var generic=new ArtifactService(dao,storage);var request=new com.aliyun.autowonder.artifact.dto.ReportArtifactRequest();request.setWorkitemId(11L);request.setOssRef(ref);
            assertThrows(SecurityException.class,()->generic.record(request,7));
            assertThrows(SecurityException.class,()->dao.markExternalExposed(7L,12L,published.getId(),ref));
            String expired=ManagedRequirementStaging.PREFIX+"7/WORKITEM/12/1/"+UUID.randomUUID()+"/"+"a".repeat(64);
            storage.put("artifacts",expired,"orphan".getBytes());staging.collect();assertFalse(storage.exists("artifacts/"+expired));assertTrue(storage.exists(ref));
            guard.withMcp(principal,()->{service.delete(12,published.getId(),7,1);return null;});
            assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM artifact",Integer.class));assertFalse(storage.exists(ref));
            var explain=jdbc.queryForList("EXPLAIN SELECT id FROM artifact FORCE INDEX(idx_artifact_tenant_oss_ref) WHERE tenant_id=7 AND oss_ref=? LIMIT 1",ref);
            assertEquals("idx_artifact_tenant_oss_ref",explain.getFirst().get("key"));
            // A direct PUT never owns the bytes referenced by the published debug row.
            var origin=new ManagedResultOrigin(identity.instanceRef(),identity.fence(),new ExecutionOwnershipService.ExecutionScope("reservation","/private/task30","op30"),null,null,"b".repeat(64));
            String capsule=proofs.issueResultOrigin(origin);
            var owners=mock(ExecutionOwnershipService.class);
            when(owners.currentGrant(7,20,30L,null)).thenReturn(new ManagedExecutionGrant.Verified(identity.instanceRef(),null,"reservation",capsule));
            var debug=new com.aliyun.autowonder.debuglog.ManagedDebugLogStorage(jdbc,storage,properties,guard,owners,verifier);
            String direct=guard.withMcp(principal,()->debug.issue(currentDispatch(),null,4L,()->jdbc.update("INSERT INTO debug_log(tenant_id,source_type,source_id,dispatch_id,agent_id,run_no,dispatch_status,object_key,status) VALUES(7,'WORKITEM',11,30,9,1,'RUNNING','debug/canonical.log.gz','PENDING')")));
            assertNotNull(direct);
            var metadata=com.aliyun.autowonder.json.JSON.parseObject(jdbc.queryForObject("SELECT managed_storage FROM debug_log",String.class));
            String stage=metadata.getString("stageRef");storage.put("artifacts",stage.substring("artifacts/".length()),"good".getBytes());
            jdbc.update("UPDATE dispatch SET status='SUCCEEDED',lease_expires_at=? WHERE id=30",java.sql.Timestamp.from(Instant.now().minusSeconds(60)));
            assertTrue(debug.finish(7,30,null,true,()->jdbc.update("UPDATE debug_log SET status='UPLOADED' WHERE dispatch_id=30")));
            String physical=debug.downloadRef(30,"artifacts/debug/canonical.log.gz");assertNotEquals(stage,physical);
            storage.put("artifacts",stage.substring("artifacts/".length()),"evil".getBytes());
            assertArrayEquals("good".getBytes(),storage.get(physical));
            jdbc.update("UPDATE dispatch SET execution_epoch=6 WHERE id=30");
            assertThrows(SecurityException.class,()->debug.finish(7,30,null,true,()->fail("stale receipt must not reach DB mutation")));
            // Durable conversation event replay keeps origin, attempt and exact chunk content.
            jdbc.update("INSERT INTO agent_conversation_turn(id,tenant_id,conversation_id,direction,status,dispatch_attempt,owner_executor_id,owner_worker_generation,execution_epoch,lease_expires_at) VALUES(40,7,50,'IN','PROCESSING',1,20,3,5,?)",java.sql.Timestamp.from(Instant.now().plusSeconds(3600)));
            var turnFence=new ExecutionFence(Decimal.of(20),Decimal.of(3),Decimal.of(5),null,Decimal.of(40),Decimal.of(1));
            String turnCapsule=proofs.issueResultOrigin(new ManagedResultOrigin(identity.instanceRef(),turnFence,new ExecutionOwnershipService.ExecutionScope("turn-reservation","/private/turn40","op40"),null,null,"b".repeat(64)));
            var worker=new ExecutionWorkerAuthFilter.WorkerPrincipal(7,20,10,3,"encrypted-worker");
            var receipts=new ManagedConversationReceiptService(jdbc,proofs,verifier,manager);
            var event=new com.aliyun.autowonder.json.JSONObject();event.put("type","CONVERSATION_TURN_EVENT");event.put("conversationId",50L);event.put("turnId",40L);event.put("dispatchAttempt",1);event.put("eventSeq",1L);event.put("chunkIndex",0);event.put("chunkCount",1);event.put("eventType","status");event.put("payloadFragment","{}");event.put("resultOriginCapsule",turnCapsule);
            var grant=proofs.issue(identity.instanceRef(),turnFence,"turn-reservation",Instant.now().plusSeconds(60));
            event.put("executionGrant",com.aliyun.autowonder.json.JSON.parseObject(ManagedProtocol.encode(ManagedProtocol.managed("executionGrant/v1",grant))).getJSONObject("payload"));
            assertTrue(receipts.receive(worker,event,()->jdbc.update("INSERT INTO agent_conversation_turn_event(tenant_id,conversation_id,turn_id,dispatch_attempt,event_seq,chunk_index,chunk_count,event_type,payload_fragment) VALUES(7,50,40,1,1,0,1,'status','{}')"),()->{},()->fail("not resolved")));
            event.remove("executionGrant");jdbc.update("UPDATE agent_conversation_turn SET lease_expires_at=? WHERE id=40",java.sql.Timestamp.from(Instant.now().minusSeconds(60)));
            assertTrue(receipts.receive(worker,event,()->fail("replay is not an action"),()->{},()->fail("not resolved")));
            event.put("eventSeq",2L);assertThrows(SecurityException.class,()->receipts.receive(worker,event,()->fail("unknown event must remain pending"),()->fail("no ACK"),()->{}));event.put("eventSeq",1L);
            event.put("payloadFragment","changed");assertThrows(SecurityException.class,()->receipts.receive(worker,event,()->{},()->fail("conflict cannot ACK"),()->{}));
            var ack=new com.aliyun.autowonder.json.JSONObject();ack.put("type","CONVERSATION_TURN_ACK");ack.put("conversationId",50L);ack.put("turnId",40L);ack.put("dispatchAttempt",1);ack.put("status","SUCCESS");ack.put("replyMarkdown","original");ack.put("resultOriginCapsule",turnCapsule);
            assertTrue(receipts.receive(worker,ack,()->jdbc.update("UPDATE agent_conversation_turn SET status='SUCCESS' WHERE id=40"),()->{},()->{}));
            assertTrue(receipts.receive(worker,ack,()->fail("terminal replay cannot apply again"),()->{},()->{}));
            ack.put("replyMarkdown","changed");assertThrows(SecurityException.class,()->receipts.receive(worker,ack,()->{},()->fail("conflict cannot ACK"),()->{}));
            ack.put("replyMarkdown","original");jdbc.update("UPDATE agent_conversation_turn SET execution_epoch=6 WHERE id=40");
            // A durable identical receipt is ACK-only even after action epoch
            // advancement; it must never repeat the accepted business mutation.
            String committedReceipt=jdbc.queryForObject("SELECT managed_receipt FROM agent_conversation_turn WHERE id=40",String.class);
            var replayed=new java.util.concurrent.atomic.AtomicInteger();
            assertTrue(receipts.receive(worker,ack,()->fail("accepted terminal receipt must not apply again"),replayed::incrementAndGet,()->fail("terminal ACK is not a resolution")));
            assertEquals(1,replayed.get());
            assertEquals(committedReceipt,jdbc.queryForObject("SELECT managed_receipt FROM agent_conversation_turn WHERE id=40",String.class));
            assertEquals("SUCCESS",jdbc.queryForObject("SELECT status FROM agent_conversation_turn WHERE id=40",String.class));
            ack.put("replyMarkdown","changed after epoch");
            assertThrows(SecurityException.class,()->receipts.receive(worker,ack,()->fail("changed receipt cannot apply"),()->fail("changed receipt cannot ACK"),()->{}));
            ack.put("replyMarkdown","original");event.put("eventSeq",2L);
            assertThrows(SecurityException.class,()->receipts.receive(worker,event,()->fail("unknown event cannot apply"),()->fail("unknown event cannot ACK"),()->{}));
            // A different Worker generation still needs its exact persisted
            // handoff receipt; an action epoch alone is not that transition.
            jdbc.update("UPDATE executor SET worker_generation=4 WHERE id=20");
            var successor=new ExecutionWorkerAuthFilter.WorkerPrincipal(7,20,10,4,"encrypted-worker");
            assertThrows(SecurityException.class,()->receipts.receive(successor,ack,()->fail("transfer requires legitimate handoff"),()->fail("transfer requires legitimate handoff"),()->{}));
            for(String migration:List.of("V141__managed_external_operation_owner.sql","V143__managed_memory_continuations.sql","V146__managed_result_origin.sql","V150__managed_requirement_reference_index.sql","V153__managed_debug_storage.sql","V155__managed_conversation_receipt.sql")) {
                for(int repeat=0;repeat<2;repeat++)try(var connection=db.getConnection()){ScriptUtils.executeSqlScript(connection,new FileSystemResource("docs/migration/"+migration));}
            }

        }
    }
}
