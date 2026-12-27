package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.runtimeinstance.ManagedProtocol.*;
import com.aliyun.autowonder.runtimeinstance.ManagedCompatibilityGate;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.utility.DockerImageName;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real independent InnoDB connections: entry verification does not authorize a later stale commit. */
class ExecutionFenceCommitTest {
    @Test void staleRequestRejectedAtCommitAfterOwnerTransferAndManagerRestartKeepsWorkerGrant() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                org.testcontainers.DockerClientFactory.instance().isDockerAvailable(),
                "Docker is required for real MySQL 8.4.4 integration semantics");
        try (var mysql = new MySQLContainer<>(DockerImageName.parse(System.getProperty("managed.mysql.image", "mysql:8.4.4"))
                .asCompatibleSubstituteFor("mysql")).withDatabaseName("p3_fence")
                .withUsername("test").withPassword("test")) {
            mysql.start();
            var db = new DriverManagerDataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
            try (var connection = db.getConnection()) {
                ScriptUtils.executeSqlScript(connection, new FileSystemResource("docs/autowonder-schema.sql"));
            }
            try(var connection=db.getConnection()) {
                connection.createStatement().execute("ALTER TABLE delivery_external_operation DROP COLUMN managed_owner");
                connection.createStatement().execute("INSERT INTO delivery_external_operation(tenant_id,workitem_id,operation_key,operation_kind,request_sha256,status,owner_dispatch_id,delivery_round_id,claim_token) VALUES(99,99,'legacy','PR_CREATE',REPEAT('a',64),'UNKNOWN',99,99,'legacy-claim')");
                ScriptUtils.executeSqlScript(connection,new FileSystemResource("docs/migration/V141__managed_external_operation_owner.sql"));
                ScriptUtils.executeSqlScript(connection,new FileSystemResource("docs/migration/V141__managed_external_operation_owner.sql"));
                ScriptUtils.executeSqlScript(connection,new FileSystemResource("docs/migration/V140__execution_authority.sql"));
                ScriptUtils.executeSqlScript(connection,new FileSystemResource("docs/migration/V140__execution_authority.sql"));
            }
            var jdbc = new JdbcTemplate(db); var tx = new TransactionTemplate(new DataSourceTransactionManager(db));
            assertNull(jdbc.queryForObject("SELECT managed_owner FROM delivery_external_operation WHERE tenant_id=99 AND workitem_id=99 AND operation_key='legacy'", String.class));

            jdbc.update("INSERT INTO runtime_instance(id,workspace_id,installation_id,manager_epoch,workspace_authorization) VALUES(10,7,'installation-A',1,'[7]')");
            jdbc.update("INSERT INTO executor(id,tenant_id,agent_id,name,token_ref,management_mode,runtime_instance_id,worker_generation,observed_config_version) VALUES(20,7,9,'worker','encrypted-worker','managed',10,3,1)");
            jdbc.update("INSERT INTO agent(id,tenant_id,name,status) VALUES(9,7,'agent','OFFLINE')");
            jdbc.update("INSERT INTO sdlc(id,tenant_id,name,status) VALUES(8,7,'flow','DISABLED')");
            jdbc.update("INSERT INTO sdlc_step(id,tenant_id,sdlc_id,step_order,name) VALUES(6,7,8,1,'step')");
            var expiry = Instant.now().plusSeconds(80);
            jdbc.update("INSERT INTO dispatch(id,tenant_id,source_type,workitem_id,agent_id,executor_id,status,attempt,idempotency_key,execution_epoch,owner_worker_generation,lease_expires_at) VALUES(30,7,'SCHEDULED_TASK_RUN',11,9,20,'RUNNING',1,'p3-fence',5,3,?)", java.sql.Timestamp.from(expiry));
            byte[] key = new byte[32]; Arrays.fill(key, (byte) 19);
            var signer = new ManagedExecutionGrant(key, Clock.systemUTC());
            var instance = new InstanceRef("installation-A", Decimal.of(10), Decimal.of(7), Decimal.of(7));
            var fence = new ExecutionFence(Decimal.of(20), Decimal.of(3), Decimal.of(5), Decimal.of(30), null, Decimal.of(1));
            var grant = signer.issue(instance, fence, "reservation-A", expiry);
            var worker = new ExecutionWorkerAuthFilter.WorkerPrincipal(7,20,10,3,"encrypted-worker");
            var verifier = new ExecutionFenceVerifier(jdbc, signer, new ManagedCompatibilityGate(true, () -> true, Set.of("v1")));
            assertThrows(IllegalStateException.class, () -> verifier.verifyForCommit(worker, grant));
            tx.executeWithoutResult(s -> verifier.verifyForCommit(worker, grant));
            verifier.configureTransactions(new DataSourceTransactionManager(db));
            verifier.execute(worker,grant,()->jdbc.update("UPDATE dispatch SET result_summary='guarded' WHERE id=30"));
            jdbc.update("UPDATE dispatch SET result_summary=NULL WHERE id=30");
            jdbc.update("UPDATE runtime_instance SET manager_epoch=2 WHERE id=10");
            var ownership = new ExecutionOwnershipService(jdbc, new DataSourceTransactionManager(db), verifier, signer, Clock.systemUTC(), 90);
            var renewed = ownership.renew(worker, grant);
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='dispatch' AND COLUMN_NAME='execution_authority'", Integer.class));
            assertEquals(fence, renewed.grant().fence());
            assertTrue(Instant.parse(renewed.grant().expiresAt()).isAfter(expiry));
            assertEquals("reservation-A", renewed.reservationId());
            assertThrows(IllegalStateException.class, () -> ownership.claim(worker, "invented-preparation", fence));
            jdbc.update("UPDATE runtime_instance SET admission_state='OPEN', lifecycle_state='READY',desired_revision=1,observed_revision=1,commit_revision=1 WHERE id=10");
            jdbc.update("UPDATE executor SET desired_state='READY' WHERE id=20");
            jdbc.update("INSERT INTO dispatch(id,tenant_id,source_type,workitem_id,agent_id,executor_id,status,attempt,idempotency_key) VALUES(31,7,'SCHEDULED_TASK_RUN',12,9,20,'PACKAGING',1,'p3-admit')");
            jdbc.update("INSERT INTO workitem(id,tenant_id,work_type,title) VALUES(12,7,'TASK','operation owner')");
            jdbc.update("UPDATE dispatch SET source_type='WORKITEM' WHERE id=31");
            var prep = ownership.prepare(worker, 31L, null, 1);
            assertEquals("REQUESTED", prep.state());
            assertThrows(IllegalStateException.class, () -> tx.executeWithoutResult(s -> ownership.consumePrepared(worker, prep.requestId(), prep.fence())));
            var instances = org.mockito.Mockito.mock(com.aliyun.autowonder.runtimeinstance.RuntimeInstanceService.class);
            var runtime = new com.aliyun.autowonder.runtimeinstance.RuntimeInstanceDO();
            runtime.setId(10L); runtime.setTenantId(7L); runtime.setInstallationId("installation-A"); runtime.setManagerEpoch(2L); runtime.setDesiredRevision(1L); runtime.setCommitRevision(1L);
            org.mockito.Mockito.when(instances.require(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq(true))).thenAnswer(a -> {
                jdbc.queryForList("SELECT id FROM runtime_instance WHERE id=10 FOR UPDATE"); return runtime;
            });
            ownership.setRuntimeInstances(instances);
            var manager = new com.aliyun.autowonder.runtimeinstance.RuntimeCredentialService.InstanceAuth(7,10,7,com.aliyun.autowonder.runtimeinstance.RuntimeCredentialService.Scope.MANAGER);
            var unit = new ExecutionOwnershipService.WorkerUnit("worker.service","invocation-A","boot-A","birth-A","/instance/worker",List.of("cli-birth-A"));
            var budget = new ExecutionBudget("reservation-B", instance, Decimal.of(20),Decimal.of(3),prep.fence().executionEpoch(),new BudgetLimits(Decimal.of(1),Decimal.of(0),Decimal.of(1),Decimal.of(100),Decimal.of(100),Map.of()),List.of("/private/task31"),List.of());
            var ready = new ExecutionOwnershipService.PreparedAttestation(prep.requestId(), prep.fence(), prep.controlFence(), unit, budget, new ExecutionOwnershipService.ExecutionScope("reservation-B","/private/task31","operation31"));
            ownership.attestPrepared(manager, ready);
            ownership.attestPrepared(manager, ready);
            tx.executeWithoutResult(s -> {
                ownership.consumePrepared(worker, prep.requestId(), prep.fence());
                assertEquals(1, jdbc.update("UPDATE dispatch SET status='DISPATCHED' WHERE id=31 AND status='PACKAGING'"));
            });
            var claimed = ownership.claim(worker, prep.requestId(), prep.fence());
            assertEquals("reservation-B", claimed.reservationId());
            assertNotNull(jdbc.queryForObject("SELECT provider_config_snapshot FROM dispatch WHERE id=31",String.class));
            assertThrows(IllegalStateException.class, () -> tx.executeWithoutResult(s -> ownership.consumePrepared(worker, prep.requestId(), prep.fence())));
            ownership.verify(worker,claimed.grant()); // G1 passed entry before the legal service transfer.
            var json = new com.fasterxml.jackson.databind.ObjectMapper().setSerializationInclusion(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL);
            String operationOwner = json.writeValueAsString(Map.of("instanceRef", instance, "fence", prep.fence(), "scope", ready.scope()));
            jdbc.update("INSERT INTO delivery_external_operation(tenant_id,workitem_id,operation_key,operation_kind,request_sha256,status,owner_dispatch_id,delivery_round_id,claim_token,managed_owner) VALUES(7,12,'pr:durable-stop','PR_CREATE',?,'UNKNOWN',31,42,'original-claim',?)", "a".repeat(64), operationOwner);
            var stopped = new ExecutionOwnershipService.StopReceipt("receipt-A", prep.fence(), unit, "CONFIRMED_STOPPED", false, false, unit.childBirthIds(), Instant.now().toString(), ready.scope(), true, true, true, "a".repeat(64));
            var operationPlan = jdbc.queryForMap("EXPLAIN SELECT managed_owner FROM delivery_external_operation WHERE tenant_id=7 AND workitem_id=12 AND owner_dispatch_id=31");
            assertEquals("PRIMARY", operationPlan.get("key"));
            assertNotEquals("ALL", operationPlan.get("type"));
            // Mirror the existing failover CAS and its committed Managed decision.
            String consumed = jdbc.queryForObject("SELECT execution_authority FROM dispatch WHERE id=31", String.class);
            var origin = signer.verifyResultOrigin(json.readTree(consumed).get("resultOriginCapsule").asText());
            jdbc.update("UPDATE dispatch SET status='PENDING',executor_id=NULL WHERE id=31");
            var stopRequest = new ExecutionOwnershipService.StopAttestation(prep.controlFence(), stopped);
            assertThrows(SecurityException.class, () -> ownership.attestStopped(manager, stopRequest));
            jdbc.update("INSERT INTO dispatch_result_decision(tenant_id,dispatch_id,result_id,executor_id,payload_sha256,failure_category,disposition,ack_json,managed_origin) VALUES(7,31,?,20,REPEAT('a',64),'agent_error.provider_quota_limit','ACCEPTED','{}',?)",
                    UUID.randomUUID().toString(), json.writeValueAsString(origin));
            for (String decisionMismatch : List.of(
                    "failure_category='runtime_recovery_other'", "disposition='REJECTED'",
                    "managed_origin=JSON_SET(managed_origin,'$.fence.executionEpoch','99')",
                    "managed_origin=JSON_SET(managed_origin,'$.instanceRef.runtimeInstanceId','999')")) {
                jdbc.update("UPDATE dispatch_result_decision SET " + decisionMismatch + " WHERE tenant_id=7 AND dispatch_id=31");
                assertThrows(SecurityException.class, () -> ownership.attestStopped(manager, stopRequest), decisionMismatch);
                jdbc.update("UPDATE dispatch_result_decision SET failure_category='agent_error.provider_quota_limit',disposition='ACCEPTED',managed_origin=? WHERE tenant_id=7 AND dispatch_id=31", json.writeValueAsString(origin));
            }
            var duplicateId = UUID.randomUUID().toString();
            jdbc.update("INSERT INTO dispatch_result_decision(tenant_id,dispatch_id,result_id,executor_id,payload_sha256,failure_category,disposition,ack_json,managed_origin) SELECT tenant_id,dispatch_id,?,executor_id,payload_sha256,failure_category,disposition,ack_json,managed_origin FROM dispatch_result_decision WHERE tenant_id=7 AND dispatch_id=31",
                    duplicateId);
            assertThrows(SecurityException.class, () -> ownership.attestStopped(manager, stopRequest));
            jdbc.update("DELETE FROM dispatch_result_decision WHERE tenant_id=7 AND dispatch_id=31 AND result_id=?", duplicateId);
            for (String ownerMismatch : List.of(
                    "status='ACKED'", "executor_id=22", "execution_epoch=99", "owner_worker_generation=99",
                    "execution_authority=JSON_SET(execution_authority,'$.preparation.fence.attempt','99')",
                    "execution_authority=JSON_SET(execution_authority,'$.preparation.state','PREPARED')",
                    "execution_authority=JSON_SET(execution_authority,'$.ownerUnit.processBirthId','foreign')",
                    "execution_authority=JSON_SET(execution_authority,'$.ownerScope.operationRef','foreign')")) {
                jdbc.update("UPDATE dispatch SET " + ownerMismatch + " WHERE id=31");
                assertThrows(SecurityException.class, () -> ownership.attestStopped(manager, stopRequest), ownerMismatch);
                jdbc.update("UPDATE dispatch SET status='PENDING',executor_id=NULL,execution_epoch=?,owner_worker_generation=3,execution_authority=? WHERE id=31", prep.fence().executionEpoch().value(), consumed);
            }
            var incomplete = new ExecutionOwnershipService.StopReceipt("incomplete", prep.fence(), unit, "CONFIRMED_STOPPED", false, false,
                    unit.childBirthIds(), Instant.now().toString(), ready.scope(), false, true, true, "a".repeat(64));
            assertThrows(IllegalArgumentException.class, () -> ownership.attestStopped(manager,
                    new ExecutionOwnershipService.StopAttestation(prep.controlFence(), incomplete)));
            assertThrows(IllegalStateException.class, () -> ownership.prepare(worker,31L,null,1));
            ownership.attestStopped(manager, stopRequest);
            ownership.attestStopped(manager, stopRequest);
            jdbc.update("UPDATE dispatch_result_decision SET failure_category='runtime_recovery' WHERE tenant_id=7 AND dispatch_id=31");
            ownership.attestStopped(manager, stopRequest);
            assertEquals("PENDING", jdbc.queryForObject("SELECT status FROM dispatch WHERE id=31", String.class));
            assertNull(jdbc.queryForObject("SELECT executor_id FROM dispatch WHERE id=31", Long.class));
            assertEquals(prep.fence().executionEpoch().value(), jdbc.queryForObject("SELECT execution_epoch FROM dispatch WHERE id=31", Long.class).longValue());
            jdbc.update("UPDATE dispatch SET status='DISPATCHED',executor_id=20 WHERE id=31");
            ownership.attestStopped(manager, new ExecutionOwnershipService.StopAttestation(prep.controlFence(), stopped));
            ownership.attestStopped(manager, new ExecutionOwnershipService.StopAttestation(prep.controlFence(), stopped));
            assertEquals("receipt-A", jdbc.queryForObject("SELECT JSON_UNQUOTE(JSON_EXTRACT(managed_owner,'$.acceptedStop.receiptId')) FROM delivery_external_operation WHERE tenant_id=7 AND workitem_id=12 AND operation_key='pr:durable-stop'", String.class));
            tx.executeWithoutResult(s -> assertFalse(ownership.lockStoppedPredecessor(7,20,31,3)));
            jdbc.update("UPDATE executor SET worker_generation=4 WHERE id=20");
            tx.executeWithoutResult(s -> {
                assertTrue(ownership.lockStoppedPredecessor(7,20,31,4));
                assertFalse(ownership.lockStoppedPredecessor(7,20,31,5));
            });
            var replacement = new ExecutionWorkerAuthFilter.WorkerPrincipal(7,20,10,4,"encrypted-worker");
            var next = ownership.prepare(replacement,31L,null,1);
            tx.executeWithoutResult(s -> assertFalse(ownership.lockStoppedPredecessor(7,20,31,4)));
            var nextUnit = new ExecutionOwnershipService.WorkerUnit("worker.service","invocation-B","boot-A","birth-B","/instance/worker",List.of("cli-birth-B"));
            var nextBudget = new ExecutionBudget("reservation-C",instance,Decimal.of(20),Decimal.of(4),next.fence().executionEpoch(),budget.limits(),budget.privateRoots(),budget.pinnedSharedRefs());
            ownership.attestPrepared(manager,new ExecutionOwnershipService.PreparedAttestation(next.requestId(),next.fence(),next.controlFence(),nextUnit,nextBudget,new ExecutionOwnershipService.ExecutionScope("reservation-C","/private/task31","operation31")));
            assertThrows(SecurityException.class, () -> ownership.transfer(replacement,next.requestId(),next.fence(),"invented-receipt"));
            var transferred = ownership.transfer(replacement,next.requestId(),next.fence(),"receipt-A");
            assertEquals(2,transferred.grant().fence().executionEpoch().value());
            assertEquals(1,transferred.grant().fence().attempt().value());
            assertThrows(SecurityException.class, () -> ownership.attestStopped(manager, new ExecutionOwnershipService.StopAttestation(next.controlFence(), stopped)));
            assertEquals("receipt-A", jdbc.queryForObject("SELECT JSON_UNQUOTE(JSON_EXTRACT(managed_owner,'$.acceptedStop.receiptId')) FROM delivery_external_operation WHERE tenant_id=7 AND workitem_id=12 AND operation_key='pr:durable-stop'", String.class));

            assertThrows(SecurityException.class, () -> ownership.verify(worker,claimed.grant()));
            assertThrows(SecurityException.class,()->verifier.execute(worker,claimed.grant(),()->jdbc.update("UPDATE dispatch SET result_summary='stale transferred owner' WHERE id=31")));
            assertNull(jdbc.queryForObject("SELECT result_summary FROM dispatch WHERE id=31",String.class));
            jdbc.update("UPDATE executor SET worker_generation=3 WHERE id=20");

            jdbc.update("INSERT INTO agent_conversation(id,tenant_id,agent_id,executor_id,channel,channel_conversation_id) VALUES(40,7,9,20,'DINGTALK','thread40')");
            jdbc.update("INSERT INTO agent_conversation_turn(id,tenant_id,conversation_id,direction,status,dispatch_attempt) VALUES(41,7,40,'IN','PROCESSING',1)");
            var turnPrep=ownership.prepare(worker,null,41L,1);
            var turnBudget=new ExecutionBudget("reservation-turn",instance,Decimal.of(20),Decimal.of(3),turnPrep.fence().executionEpoch(),budget.limits(),List.of("/private/turn41"),List.of());
            ownership.attestPrepared(manager,new ExecutionOwnershipService.PreparedAttestation(turnPrep.requestId(),turnPrep.fence(),turnPrep.controlFence(),unit,turnBudget,new ExecutionOwnershipService.ExecutionScope("reservation-turn","/private/turn41","operation41")));
            var readyTurn=new com.aliyun.autowonder.websocket.ManagedAdmissionCoordinator.Prepared(worker,turnPrep,"session-A");
            assertFalse(ownership.admitConversation(readyTurn,()->false));
            assertNull(jdbc.queryForObject("SELECT execution_epoch FROM agent_conversation_turn WHERE id=41",Long.class));
            assertTrue(ownership.admitConversation(readyTurn,()->true));
            var turnGrant=ownership.currentGrant(7,20,null,41L);
            verifier.execute(worker,turnGrant.grant(),()->jdbc.update("UPDATE agent_conversation_turn SET content='fenced' WHERE id=41"));
            assertEquals("fenced",jdbc.queryForObject("SELECT content FROM agent_conversation_turn WHERE id=41",String.class));

            tx.executeWithoutResult(s -> verifier.verifyForCommit(worker, grant));
            // Entry passed, but a later independently committed owner CAS fences this request.
            // This storage race does not stand in for the service's separate stop-proof validation.
            tx.executeWithoutResult(s -> jdbc.update("UPDATE dispatch SET execution_epoch=6 WHERE id=30 AND execution_epoch=5"));
            assertThrows(SecurityException.class, () -> tx.executeWithoutResult(s -> {
                verifier.verifyForCommit(worker, grant);
                jdbc.update("UPDATE dispatch SET result_summary='stale' WHERE id=30");
            }));
            assertNull(jdbc.queryForObject("SELECT result_summary FROM dispatch WHERE id=30", String.class));
            jdbc.update("UPDATE dispatch SET execution_epoch=5 WHERE id=30");
            var locked = new CountDownLatch(1); var release = new CountDownLatch(1); var mutationStarted = new CountDownLatch(1);
            jdbc.update("INSERT INTO dispatch(id,tenant_id,source_type,workitem_id,agent_id,executor_id,status,attempt,idempotency_key,execution_epoch,owner_worker_generation,lease_expires_at) VALUES(32,7,'SCHEDULED_TASK_RUN',13,9,20,'RUNNING',1,'p3-unrelated',5,3,?)",java.sql.Timestamp.from(expiry));
            jdbc.update("UPDATE dispatch SET sdlc_step_id=6 WHERE id IN (30,32)");
            var otherFence=new ExecutionFence(Decimal.of(20),Decimal.of(3),Decimal.of(5),Decimal.of(32),null,Decimal.of(1));
            var otherGrant=signer.issue(instance,otherFence,"reservation-other",expiry);
            var pool = Executors.newFixedThreadPool(3);
            try {
                var commit = pool.submit(() -> verifier.execute(worker, grant, () -> {
                    locked.countDown();
                    try { assertTrue(release.await(10, TimeUnit.SECONDS)); } catch (InterruptedException e) { throw new RuntimeException(e); }
                    jdbc.update("UPDATE dispatch SET result_summary='current' WHERE id=30");
                }));
                assertTrue(locked.await(10, TimeUnit.SECONDS));
                var unrelated=pool.submit(()->verifier.execute(worker,otherGrant,()->jdbc.update("UPDATE dispatch SET result_summary='other' WHERE id=32")));
                unrelated.get(2,TimeUnit.SECONDS);
                var transfer = pool.submit(() -> tx.executeWithoutResult(s -> {
                    mutationStarted.countDown(); jdbc.update("UPDATE dispatch SET execution_epoch=6 WHERE id=30 AND execution_epoch=5");
                }));
                assertTrue(mutationStarted.await(10, TimeUnit.SECONDS));
                assertThrows(TimeoutException.class, () -> transfer.get(200, TimeUnit.MILLISECONDS), "owner CAS waits for business commit row lock");
                release.countDown(); commit.get(10, TimeUnit.SECONDS); transfer.get(10, TimeUnit.SECONDS);
                assertEquals("current", jdbc.queryForObject("SELECT result_summary FROM dispatch WHERE id=30", String.class));
                assertEquals(1, jdbc.queryForObject("SELECT attempt FROM dispatch WHERE id=30", Integer.class));
            } finally { release.countDown(); pool.shutdownNow(); }
            var instant=new java.util.concurrent.atomic.AtomicReference<>(Instant.parse("2026-11-11T10:00:00.123456789Z"));
            Clock mutable=new Clock() { public ZoneId getZone(){return ZoneOffset.UTC;} public Clock withZone(ZoneId zone){return this;} public Instant instant(){return instant.get();} };
            var timedSigner=new ManagedExecutionGrant(key,mutable);
            var timedVerifier=new ExecutionFenceVerifier(jdbc,timedSigner,new ManagedCompatibilityGate(true,()->true,Set.of("v1")));
            timedVerifier.configureTransactions(new DataSourceTransactionManager(db));
            var timedOwnership=new ExecutionOwnershipService(jdbc,new DataSourceTransactionManager(db),timedVerifier,timedSigner,mutable,90);
            var timedGrant=timedSigner.issue(instance,otherFence,"reservation-other",instant.get().plusSeconds(90));
            jdbc.update("UPDATE dispatch SET lease_expires_at=?,result_summary=NULL WHERE id=32",java.sql.Timestamp.from(Instant.parse(timedGrant.expiresAt())));
            assertThrows(SecurityException.class,()->timedVerifier.execute(worker,timedGrant,()->{
                jdbc.update("UPDATE dispatch SET result_summary='must rollback' WHERE id=32"); instant.set(instant.get().plusSeconds(91));
            }));
            assertNull(jdbc.queryForObject("SELECT result_summary FROM dispatch WHERE id=32",String.class));
            assertThrows(SecurityException.class,()->timedOwnership.verify(worker,timedGrant));
            assertThrows(IllegalStateException.class,()->timedOwnership.prepare(worker,32L,null,1),"expiry cannot replace a live/unknown execution");
            var reacquired=timedOwnership.renew(worker,timedGrant);
            assertEquals(otherFence,reacquired.grant().fence());
            assertEquals(Instant.parse(reacquired.grant().expiresAt()),jdbc.queryForObject("SELECT lease_expires_at FROM dispatch WHERE id=32",java.sql.Timestamp.class).toInstant());
            timedVerifier.execute(worker,reacquired.grant(),()->jdbc.update("UPDATE dispatch SET result_summary='resumed same owner' WHERE id=32"));
            jdbc.update("ALTER TABLE agent_conversation_turn DROP COLUMN execution_authority");
            var missingSchema=new ExecutionFenceVerifier(jdbc,signer,new ManagedCompatibilityGate(true,()->true,Set.of("v1")));
            assertThrows(ManagedCompatibilityGate.Unavailable.class,missingSchema::requireManaged);


        }
    }
}
