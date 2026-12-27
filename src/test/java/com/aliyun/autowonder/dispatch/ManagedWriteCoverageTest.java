package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.mcp.McpAccessTokenService.ManagedExecution;
import com.aliyun.autowonder.runtimeinstance.ManagedCompatibilityGate;
import com.aliyun.autowonder.runtimeinstance.ManagedProtocol.*;
import org.junit.jupiter.api.*;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.utility.DockerImageName;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class ManagedWriteCoverageTest {
    @Test void httpGrantParserRejectsDuplicatesOversizeAndNumericIdentity() {
        var request = new org.springframework.mock.web.MockHttpServletRequest();
        assertNull(ManagedWriteGuard.parseGrant(request));
        request.addHeader(ManagedWriteGuard.GRANT_HEADER, "{}");
        request.addHeader(ManagedWriteGuard.GRANT_HEADER, "{}");
        assertThrows(SecurityException.class, () -> ManagedWriteGuard.parseGrant(request));
        request.removeHeader(ManagedWriteGuard.GRANT_HEADER);
        request.addHeader(ManagedWriteGuard.GRANT_HEADER, "x".repeat(4097));
        assertThrows(SecurityException.class, () -> ManagedWriteGuard.parseGrant(request));
        request.removeHeader(ManagedWriteGuard.GRANT_HEADER);
        request.addHeader(ManagedWriteGuard.GRANT_HEADER, "{\"fence\":{\"executorId\":20},\"expiresAt\":\"2026-01-01T00:00:00Z\",\"credentialRef\":\"x\"}");
        assertThrows(SecurityException.class, () -> ManagedWriteGuard.parseGrant(request));
    }

    @Test void nativeImmutableIdentityUsesRenewedDbLeaseAndRejectsStaleFinalCommit() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                org.testcontainers.DockerClientFactory.instance().isDockerAvailable(),
                "Docker is required for real MySQL 8.4.4 integration semantics");
        try (var mysql = new MySQLContainer<>(DockerImageName.parse(System.getProperty("managed.mysql.image", "mysql:8.4.4"))
                .asCompatibleSubstituteFor("mysql")).withDatabaseName("p4_writes").withUsername("test").withPassword("test")) {
            mysql.start();
            var db = new DriverManagerDataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
            try (var connection = db.getConnection()) { ScriptUtils.executeSqlScript(connection, new FileSystemResource("docs/autowonder-schema.sql")); }
            var jdbc = new JdbcTemplate(db);
            var now = new AtomicReference<>(Instant.parse("2026-11-12T00:00:00Z"));
            Clock clock = new Clock() {
                public ZoneId getZone() { return ZoneOffset.UTC; }
                public Clock withZone(ZoneId zone) { return this; }
                public Instant instant() { return now.get(); }
            };
            jdbc.update("INSERT INTO runtime_instance(id,workspace_id,installation_id,manager_epoch,workspace_authorization) VALUES(10,7,'installation-A',1,'[7]')");
            jdbc.update("INSERT INTO executor(id,tenant_id,agent_id,name,token_ref,management_mode,runtime_instance_id,worker_generation) VALUES(20,7,9,'worker','encrypted-worker','managed',10,3)");
            jdbc.update("INSERT INTO agent(id,tenant_id,name,status) VALUES(9,7,'agent','OFFLINE')");
            jdbc.update("INSERT INTO dispatch(id,tenant_id,source_type,workitem_id,agent_id,executor_id,status,attempt,idempotency_key,execution_epoch,owner_worker_generation,lease_expires_at) VALUES(30,7,'SCHEDULED_TASK_RUN',11,9,20,'RUNNING',1,'p4-native',5,3,?)", java.sql.Timestamp.from(now.get().plusSeconds(90)));
            byte[] key = new byte[32]; Arrays.fill(key, (byte) 19);
            var verifier = new ExecutionFenceVerifier(jdbc, new ManagedExecutionGrant(key, clock), new ManagedCompatibilityGate(true, () -> true, Set.of("v1")));
            verifier.configureTransactions(new DataSourceTransactionManager(db));
            var identity = new ManagedExecution(new InstanceRef("installation-A", Decimal.of(10), Decimal.of(7), Decimal.of(7)),
                    new ExecutionFence(Decimal.of(20), Decimal.of(3), Decimal.of(5), Decimal.of(30), null, Decimal.of(1)));
            verifier.executeSigned(identity, () -> jdbc.update("UPDATE dispatch SET result_summary='first' WHERE id=30"));
            // Existing warm config is unchanged after the first 90s. Only the DB execution lease renews.
            now.set(now.get().plusSeconds(100));
            assertThrows(SecurityException.class, () -> verifier.executeSigned(identity, () -> fail("expired lease cannot execute")));
            jdbc.update("UPDATE dispatch SET status='SUCCEEDED' WHERE id=30");
            var continuationTx = new org.springframework.transaction.support.TransactionTemplate(new DataSourceTransactionManager(db));
            continuationTx.executeWithoutResult(status -> {
                verifier.lockSubjectPrefix(7, identity.fence());
                verifier.verifySignedContinuationForCommit(identity);
                jdbc.update("UPDATE dispatch SET result_summary='original maintenance continuation' WHERE id=30");
            });
            assertThrows(SecurityException.class, () -> verifier.executeSigned(identity, () -> fail("continuation is not action authority")));
            jdbc.update("UPDATE dispatch SET execution_epoch=6 WHERE id=30");
            assertThrows(SecurityException.class, () -> continuationTx.executeWithoutResult(status -> {
                verifier.lockSubjectPrefix(7, identity.fence());
                verifier.verifySignedContinuationForCommit(identity);
            }));
            jdbc.update("UPDATE dispatch SET execution_epoch=5,status='RUNNING' WHERE id=30");

            jdbc.update("UPDATE dispatch SET lease_expires_at=? WHERE id=30", java.sql.Timestamp.from(now.get().plusSeconds(90)));
            verifier.executeSigned(identity, () -> jdbc.update("UPDATE dispatch SET result_summary='renewed' WHERE id=30"));
            assertEquals("renewed", jdbc.queryForObject("SELECT result_summary FROM dispatch WHERE id=30", String.class));
            assertThrows(SecurityException.class, () -> verifier.executeSigned(identity, () -> {
                jdbc.update("UPDATE dispatch SET result_summary='must rollback' WHERE id=30");
                now.set(now.get().plusSeconds(91));
            }));
            assertEquals("renewed", jdbc.queryForObject("SELECT result_summary FROM dispatch WHERE id=30", String.class));
            jdbc.update("UPDATE dispatch SET execution_epoch=6,lease_expires_at=? WHERE id=30", java.sql.Timestamp.from(now.get().plusSeconds(90)));
            assertThrows(SecurityException.class, () -> verifier.executeSigned(identity, () -> fail("old token cannot commit after transfer")));
            jdbc.update("UPDATE dispatch SET execution_epoch=5,source_type='WORKITEM' WHERE id=30");
            jdbc.update("INSERT INTO workitem(id,tenant_id,work_type,title) VALUES(11,7,'TASK','guarded')");
            var factory = new org.mybatis.spring.SqlSessionFactoryBean();
            factory.setDataSource(db);
            var configuration = new org.apache.ibatis.session.Configuration();
            configuration.setMapUnderscoreToCamelCase(true);
            factory.setConfiguration(configuration);
            factory.setMapperLocations(new org.springframework.core.io.ClassPathResource("mapping/TaskDataRecordDao.xml"),
                    new org.springframework.core.io.ClassPathResource("mapping/MemoryStoreDao.xml"),
                    new org.springframework.core.io.ClassPathResource("mapping/MemoryDocumentDao.xml"),
                    new org.springframework.core.io.ClassPathResource("mapping/MemoryChangeDao.xml"));
            var mapper = new org.mybatis.spring.SqlSessionTemplate(factory.getObject())
                    .getMapper(com.aliyun.autowonder.taskdata.TaskDataRecordDao.class);
            var writes = new ManagedWriteGuard(verifier);
            var target = new com.aliyun.autowonder.taskdata.TaskDataService(mapper);
            org.springframework.test.util.ReflectionTestUtils.setField(target, "managedWrites", writes);
            var proxy = new org.springframework.aop.framework.ProxyFactory(target);
            proxy.addAdvice(new org.springframework.transaction.interceptor.TransactionInterceptor(
                    new DataSourceTransactionManager(db), new org.springframework.transaction.annotation.AnnotationTransactionAttributeSource()));
            var taskData = (com.aliyun.autowonder.taskdata.TaskDataService) proxy.getProxy();
            var principal = new com.aliyun.autowonder.mcp.McpAccessTokenService.Principal(7L, 50, -30,
                    com.aliyun.autowonder.access.WorkspaceAccessLevel.READ_WRITE,
                    com.aliyun.autowonder.mcp.McpAccessTokenService.CredentialType.DISPATCH, null, identity);
            writes.withMcp(principal, () -> taskData.put(7, "test", "current", 11, Map.of("ok", true), 0, 9));
            assertThrows(SecurityException.class, () -> writes.withMcp(principal,
                    () -> taskData.put(8, "test", "cross", 11, Map.of("ok", true), 0, 9)));
            jdbc.update("UPDATE dispatch SET execution_epoch=6 WHERE id=30");
            assertThrows(SecurityException.class, () -> writes.withMcp(principal,
                    () -> taskData.put(7, "test", "stale", 11, Map.of("ok", true), 0, 9)));
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM task_data_record WHERE record_key='stale'", Integer.class));
            var request = new org.springframework.mock.web.MockHttpServletRequest();
            org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(
                    new org.springframework.web.context.request.ServletRequestAttributes(request));
            try {
                writes.captureDaemon(30, new ExecutionWorkerAuthFilter.WorkerPrincipal(7, 20, 10, 3, "encrypted-worker"));
                assertThrows(SecurityException.class, () -> taskData.put(7, "test", "missing", 11, Map.of("ok", true), 0, 9));
            } finally { org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes(); }
            taskData.put(7, "test", "user", 11, Map.of("ok", true), 0, 50);
            assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM task_data_record", Integer.class));
            var dispatchDao = org.mockito.Mockito.mock(DispatchDao.class);
            var executorDao = org.mockito.Mockito.mock(com.aliyun.autowonder.executor.ExecutorDao.class);
            var tokenService = org.mockito.Mockito.mock(com.aliyun.autowonder.executor.TokenService.class);
            var dispatch = new DispatchDO();
            dispatch.setId(30L); dispatch.setTenantId(7L); dispatch.setExecutorId(20L);
            dispatch.setWorkitemId(11L); dispatch.setAgentId(9L); dispatch.setStatus("RUNNING");
            dispatch.setExecutionEpoch(5L); dispatch.setOwnerWorkerGeneration(3L);
            org.mockito.Mockito.when(dispatchDao.findById(30L)).thenReturn(dispatch);
            var executor = new com.aliyun.autowonder.executor.ExecutorDO();
            executor.setId(20L); executor.setTenantId(7L); executor.setManagementMode("managed");
            executor.setRuntimeInstanceId(10L); executor.setWorkerGeneration(3L); executor.setTokenRef("encrypted-worker");
            org.mockito.Mockito.when(executorDao.findById(20L)).thenReturn(executor);
            org.mockito.Mockito.when(tokenService.validate("encrypted-worker", "worker-token")).thenReturn(true);
            var runtimeEvents = org.mockito.Mockito.mock(DispatchRuntimeEventDao.class);
            // This fixture has no executor failover; preserve the master archive identity's "none" branch.
            org.mockito.Mockito.when(runtimeEvents.findLatestByDispatchAndType(7L, 30L, "dispatch.executor_failover")).thenReturn(null);
            var auth = new com.aliyun.autowonder.artifact.DaemonUploadAuthenticator(dispatchDao, executorDao, tokenService, runtimeEvents);
            org.springframework.test.util.ReflectionTestUtils.setField(auth, "managedWrites", writes);
            var controller = new com.aliyun.autowonder.taskdata.DaemonTaskDataController(auth, taskData);
            var grant = new ManagedExecutionGrant(key, clock).issue(identity.instanceRef(), identity.fence(), "reservation", now.get().plusSeconds(90));
            request = new org.springframework.mock.web.MockHttpServletRequest();
            request.addHeader(ManagedWriteGuard.GRANT_HEADER, new com.fasterxml.jackson.databind.ObjectMapper()
                    .setSerializationInclusion(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL).writeValueAsString(grant));
            org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(
                    new org.springframework.web.context.request.ServletRequestAttributes(request));
            try {
                // Entry authenticator still sees the old captured DispatchDO; final owner read is authoritative.
                var body = new java.util.HashMap<String, Object>();
                body.put("namespace", "test"); body.put("key", "http-stale"); body.put("value", Map.of("ok", true)); body.put("expectedVersion", 0);
                assertEquals(403, controller.put(30, "worker-token", body).getStatusCodeValue());
                jdbc.update("UPDATE dispatch SET execution_epoch=5 WHERE id=30");
                body.put("key", "http-current");
                assertEquals(200, controller.put(30, "worker-token", body).getStatusCodeValue());
                request.removeHeader(ManagedWriteGuard.GRANT_HEADER);
                body.put("key", "http-missing");
                assertEquals(403, controller.put(30, "worker-token", body).getStatusCodeValue());
            } finally { org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes(); }
            assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM task_data_record", Integer.class));
            var recovery = org.mockito.Mockito.mock(DispatchRecoveryService.class);
            var snapshots = org.mockito.Mockito.mock(DispatchWorkflowSnapshotStore.class);
            org.mockito.Mockito.when(snapshots.require(dispatch)).thenReturn(
                    new DispatchWorkflowSnapshotStore.Snapshot(42, null, null, null, null, "{}", "a".repeat(64), null));
            var operationsTarget = new DeliveryExternalOperationService(jdbc, dispatchDao, recovery, snapshots,
                    org.mockito.Mockito.mock(com.aliyun.autowonder.audit.AuditLogService.class));
            org.springframework.test.util.ReflectionTestUtils.setField(operationsTarget, "managedWrites", writes);
            var operationsProxy = new org.springframework.aop.framework.ProxyFactory(operationsTarget);
            operationsProxy.addAdvice(new org.springframework.transaction.interceptor.TransactionInterceptor(
                    new DataSourceTransactionManager(db), new org.springframework.transaction.annotation.AnnotationTransactionAttributeSource()));
            var operations = (DeliveryExternalOperationService) operationsProxy.getProxy();
            String authority = new com.fasterxml.jackson.databind.ObjectMapper().setSerializationInclusion(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                    .writeValueAsString(Map.of("preparation", Map.of("instanceRef", identity.instanceRef(), "fence", identity.fence()),
                            "ownerScope", new ExecutionOwnershipService.ExecutionScope("reservation", "/private/task30", "operation30")));
            jdbc.update("UPDATE dispatch SET execution_authority=? WHERE id=30", authority);
            var claimed = writes.withMcp(principal, () -> operations.claim(dispatch, "pr:current", "PR_CREATE", "a".repeat(64)));
            assertEquals("5", jdbc.queryForObject("SELECT JSON_UNQUOTE(JSON_EXTRACT(managed_owner,'$.fence.executionEpoch')) FROM delivery_external_operation WHERE operation_key='pr:current'", String.class));

            assertEquals(true, claimed.get("mayExecute"));
            assertThrows(SecurityException.class, () -> writes.withMcp(principal, () -> {
                operations.reconcile(dispatch, "pr:current", 0, "NOT_FOUND", "query:absence-without-stop"); return null;
            }));

            jdbc.update("UPDATE dispatch SET execution_epoch=6 WHERE id=30");
            assertThrows(SecurityException.class, () -> writes.withMcp(principal,
                    () -> operations.claim(dispatch, "pr:stale", "PR_CREATE", "a".repeat(64))));
            assertThrows(SecurityException.class, () -> writes.withMcp(principal, () -> {
                operations.complete(dispatch, "pr:current", (String) claimed.get("claimToken"), "UNKNOWN", null); return null;
            }));
            assertThrows(SecurityException.class, () -> writes.withMcp(principal, () -> {
                operations.reconcile(dispatch, "pr:current", 0, "NOT_FOUND", "query:absence"); return null;
            }));
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM delivery_external_operation", Integer.class));
            assertEquals("IN_FLIGHT", jdbc.queryForObject("SELECT status FROM delivery_external_operation", String.class));
            jdbc.update("UPDATE dispatch SET execution_epoch=5 WHERE id=30");
            jdbc.update("INSERT INTO memory_store(id,tenant_id,scope,owner_ref,name) VALUES(80,7,'AGENT',9,'memory')");
            var session = new org.mybatis.spring.SqlSessionTemplate(factory.getObject());
            var memoryStores = session.getMapper(com.aliyun.autowonder.memory.store.MemoryStoreDao.class);
            var memoryDocuments = session.getMapper(com.aliyun.autowonder.memory.store.MemoryDocumentDao.class);
            var memoryChanges = session.getMapper(com.aliyun.autowonder.memory.store.MemoryChangeDao.class);
            var memoryDocumentService = new com.aliyun.autowonder.memory.store.MemoryDocumentService(memoryStores,memoryDocuments,memoryChanges);
            var access = org.mockito.Mockito.mock(com.aliyun.autowonder.memory.store.MemoryStoreAccessService.class);
            org.mockito.Mockito.when(access.resolve(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any()))
                    .thenReturn(com.aliyun.autowonder.memory.store.MemoryPermission.ADMIN);
            var memoryTarget = new com.aliyun.autowonder.memory.store.MemoryStoreApplicationService(memoryStores,memoryDocuments,memoryChanges,
                    org.mockito.Mockito.mock(com.aliyun.autowonder.memory.store.MemoryStoreAclDao.class),
                    org.mockito.Mockito.mock(com.aliyun.autowonder.squad.SquadMemberDao.class),access,memoryDocumentService,null,null);
            var continuation = new com.aliyun.autowonder.memory.store.ManagedMemoryContinuationService(jdbc,writes);
            org.springframework.test.util.ReflectionTestUtils.setField(memoryTarget,"managedContinuations",continuation);
            var memoryProxy = new org.springframework.aop.framework.ProxyFactory(memoryTarget);
            memoryProxy.addAdvice(new org.springframework.transaction.interceptor.TransactionInterceptor(
                    new DataSourceTransactionManager(db),new org.springframework.transaction.annotation.AnnotationTransactionAttributeSource()));
            var memory = (com.aliyun.autowonder.memory.store.MemoryStoreApplicationService)memoryProxy.getProxy();
            var memoryPrincipal = new com.aliyun.autowonder.mcp.DispatchMcpTokenService.DispatchPrincipal(7,50,30,9L,
                    com.aliyun.autowonder.access.WorkspaceAccessLevel.READ_WRITE,identity);
            var maintenance = memory.claimMaintenance(memoryPrincipal,80);
            assertTrue(maintenance.acquired());
            jdbc.update("UPDATE dispatch SET status='SUCCEEDED',lease_expires_at=? WHERE id=30",java.sql.Timestamp.from(now.get().minusSeconds(1)));
            assertTrue(memory.renewMaintenance(memoryPrincipal,80,maintenance.leaseId()));
            var document = memory.mutateForAgent(memoryPrincipal,80,new com.aliyun.autowonder.memory.store.dto.MemoryMutationRequest(
                    com.aliyun.autowonder.memory.store.dto.MemoryMutationRequest.Operation.CREATE,"notes.md","notes.md","---\nname: notes\ndescription: test topic\nmetadata:\n  type: feedback\n---\ncontinued",null,"continuation-write",maintenance.leaseId()));
            assertTrue(document.getContentMd().contains("continued"));
            assertThrows(SecurityException.class,()->memory.claimMaintenance(memoryPrincipal,80));
            assertThrows(SecurityException.class,()->memory.mutateForAgent(memoryPrincipal,80,
                    com.aliyun.autowonder.memory.store.dto.MemoryMutationRequest.create("action.md","denied","action-after-success")));
            memory.releaseMaintenance(memoryPrincipal,80,maintenance.leaseId());
            var reclaimed = memory.reclaimMaintenance(memoryPrincipal,80);
            assertTrue(reclaimed.acquired());
            assertNotEquals(maintenance.leaseId(),reclaimed.leaseId());
            jdbc.update("UPDATE dispatch SET execution_epoch=6 WHERE id=30");
            assertThrows(SecurityException.class,()->memory.renewMaintenance(memoryPrincipal,80,reclaimed.leaseId()));
            assertEquals(reclaimed.leaseId(),jdbc.queryForObject("SELECT maintenance_lease_owner FROM memory_store WHERE id=80",String.class));




            var continuationOrigin=new ManagedResultOrigin(identity.instanceRef(),identity.fence(),new ExecutionOwnershipService.ExecutionScope("reservation","/private/task30","operation30"),null,null,"b".repeat(64));
            // Readback is bounded and backed by the actual generated-column lookup, never a tenant JSON scan.
            var pageTx=new org.springframework.transaction.support.TransactionTemplate(new DataSourceTransactionManager(db));
            pageTx.executeWithoutResult(status->{
                var continuationService=new com.aliyun.autowonder.memory.store.ManagedMemoryContinuationService(jdbc,writes);
                var page=continuationService.readback(continuationOrigin,0);
                assertEquals(1,page.claims().size());assertEquals(reclaimed.leaseId(),page.claims().getFirst().leaseId());assertFalse(page.hasMore());
                var plan=jdbc.queryForList("EXPLAIN SELECT id FROM memory_import_snapshot FORCE INDEX(idx_memory_import_managed_claim) WHERE tenant_id=7 AND managed_claim_dispatch_id=30 AND id>0 ORDER BY id LIMIT 16");
                assertEquals("idx_memory_import_managed_claim",plan.getFirst().get("key"));
            });
        }
    }
}
