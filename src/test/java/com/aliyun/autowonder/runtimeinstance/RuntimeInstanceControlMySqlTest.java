package com.aliyun.autowonder.runtimeinstance;

import static com.aliyun.autowonder.runtimeinstance.RuntimeCredentialService.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.executor.*;
import com.aliyun.autowonder.setting.*;
import com.aliyun.autowonder.security.crypto.SecretCrypto;

import org.apache.ibatis.session.*;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.*;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.io.*;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.transaction.*;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.GZIPInputStream;

/**
 * Real MySQL + MyBatis + Spring transaction proxies; durable restart and concurrent request gate.
 */
class RuntimeInstanceControlMySqlTest {
    @org.springframework.context.annotation.Configuration
    @EnableTransactionManagement
    static class Tx {}

    private DriverManagerDataSource db;

    @Test
    void registrationExchangePaginationOperationRaceAndLostCommitAckSurviveFreshServices()
            throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                org.testcontainers.DockerClientFactory.instance().isDockerAvailable(),
                "Docker is required for real MySQL 8.4.4 integration semantics");
        try (var mysql =
                new MySQLContainer<>(
                                org.testcontainers.utility.DockerImageName.parse(
                                                System.getProperty(
                                                        "managed.mysql.image", "mysql:8.4.4"))
                                        .asCompatibleSubstituteFor("mysql"))
                        .withDatabaseName("p2_control")
                        .withCommand("--log-bin-trust-function-creators=1")
                        .withUsername("test")
                        .withPassword("test")
                        .withCreateContainerCmdModifier(
                                c ->
                                        c.getHostConfig()
                                                .withMemory(768L * 1024 * 1024)
                                                .withNanoCPUs(1000000000L))) {
            mysql.start();
            db =
                    new DriverManagerDataSource(
                            mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
            try (var in =
                    new GZIPInputStream(
                            getClass()
                                    .getResourceAsStream("/runtime-managed/v081-schema.sql.gz"))) {
                script(in.readAllBytes());
            }
            assertFalse(new ManagedSchemaCapability().detect(db));
            script(
                    Files.readAllBytes(
                            Path.of("docs/migration/V135__runtime_instance_foundation.sql")));
            assertFalse(
                    new ManagedSchemaCapability().detect(db),
                    "P2 control requires its complete local schema");
            byte[] upgrade =
                    Files.readAllBytes(
                            Path.of("docs/migration/V138__runtime_instance_control.sql"));
            script(upgrade);
            script(upgrade);
            for (String migration : List.of("V140__execution_authority.sql",
                    "V141__managed_external_operation_owner.sql",
                    "V143__managed_memory_continuations.sql",
                    "V146__managed_result_origin.sql",
                    "V150__managed_requirement_reference_index.sql",
                    "V153__managed_debug_storage.sql",
                    "V155__managed_conversation_receipt.sql",
                    "V158__provider_binding_identity.sql",
                    "V160__runtime_repair_release_lookup.sql")) {
                script(Files.readAllBytes(Path.of("docs/migration", migration)));
            }
            byte[] requestIdentity=Files.readAllBytes(Path.of("docs/migration/V161__runtime_binding_request_identity.sql"));
            script(requestIdentity); script(requestIdentity);
            var requestDb=new org.springframework.jdbc.core.JdbcTemplate(db);
            requestDb.update("INSERT INTO executor (tenant_id,agent_id,name,status,runtime_instance_id,runtime_binding_request_id,runtime_binding_request_sha256) VALUES (999,999,'managed-test','OFFLINE',999,'same-request',?)","a".repeat(64));
            assertThrows(org.springframework.dao.DuplicateKeyException.class,()->requestDb.update("INSERT INTO executor (tenant_id,agent_id,name,status,runtime_instance_id,runtime_binding_request_id) VALUES (999,999,'duplicate','OFFLINE',999,'same-request')"));
            requestDb.update("INSERT INTO executor (tenant_id,agent_id,name,status) VALUES (999,999,'legacy-one','OFFLINE'),(999,999,'legacy-two','OFFLINE')");
            requestDb.update("INSERT INTO executor (tenant_id,agent_id,name,status,runtime_instance_id,runtime_binding_request_id) VALUES (999,999,'case-distinct','OFFLINE',999,'Same-request')");
            assertEquals(4,requestDb.queryForObject("SELECT COUNT(*) FROM executor WHERE tenant_id=999",Integer.class));
            requestDb.update("DELETE FROM executor WHERE tenant_id=999");
            script(Files.readAllBytes(Path.of("docs/migration/V134__qca_binding_credentials.sql")));
            assertTrue(new ManagedSchemaCapability().detect(db));
            SecretCrypto keys = encryptedTestKeys();
            try (var context = context(keys)) {
                var service = context.getBean(RuntimeInstanceService.class);
                var ops = context.getBean(RuntimeInstanceOperationService.class);
                var principal = new RuntimeInstanceService.AuthenticatedPrincipal(7, 7);
                var releaseCatalog = context.getBean(RuntimeReleaseController.class);
                var normalManifest = releaseCatalog.recommended("darwin", "arm64");
                var unicodeComponents = new ArrayList<RuntimeReleaseController.ComponentDigest>();
                unicodeComponents.add(
                        new RuntimeReleaseController.ComponentDigest("runtime", "b".repeat(64)));
                for (int i = 0; i < 500; i++)
                    unicodeComponents.add(
                            new RuntimeReleaseController.ComponentDigest(
                                    "中".repeat(300) + i, "b".repeat(64)));
                var oversizedManifest =
                        new RuntimeReleaseController.SignedManifest(
                                1,
                                "r2",
                                "darwin",
                                "arm64",
                                "http://127.0.0.1:1/artifact",
                                "a".repeat(64),
                                "runtime",
                                1,
                                "test",
                                unicodeComponents,
                                "signature");
                when(releaseCatalog.recommended("darwin", "arm64")).thenReturn(oversizedManifest);
                var oversizedRegistration =
                        service.register(
                                new RuntimeInstanceService.RegistrationRequest(
                                        "unicode-manifest", "test"),
                                principal);
                assertThrows(
                        IllegalArgumentException.class,
                        () ->
                                service.exchange(
                                        service.authenticate(
                                                oversizedRegistration.registrationCredential()),
                                        "unicode-manifest-exchange",
                                        "darwin",
                                        "arm64"));
                // The same manifest exceeds the file catalog bound but fits npm's verified metadata.
                when(releaseCatalog.usesNpmRegistry()).thenReturn(true);
                var enrollment = service.authenticate(oversizedRegistration.registrationCredential());
                service.freezeEnrollmentManifest(enrollment, oversizedManifest);
                var frozenNpmRegistration = context.getBean(RuntimeInstanceDao.class)
                        .findById(7L, oversizedRegistration.runtimeInstanceId().value());
                assertEquals(oversizedManifest, service.manifest(frozenNpmRegistration));
                when(releaseCatalog.usesNpmRegistry()).thenReturn(false);
                when(releaseCatalog.recommended("darwin", "arm64")).thenReturn(normalManifest);
                var stateRegistration =
                        service.register(
                                new RuntimeInstanceService.RegistrationRequest(
                                        "unicode-state", "test"),
                                principal);
                var stateRow =
                        context.getBean(RuntimeInstanceDao.class)
                                .findById(7L, stateRegistration.runtimeInstanceId().value());
                var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
                var credentialState =
                        mapper.readValue(
                                keys.decrypt(stateRow.getCredentialRef()),
                                RuntimeInstanceService.Credentials.class);
                var largeUnicodeState =
                        new RuntimeInstanceService.Credentials(
                                credentialState.state(),
                                null,
                                "中".repeat(3000),
                                0,
                                null,
                                null,
                                null,
                                null);
                String encryptedUnicodeState =
                        keys.encrypt(mapper.writeValueAsString(largeUnicodeState));
                assertTrue(encryptedUnicodeState.length() < 16384);
                try (var connection = db.getConnection();
                        var statement =
                                connection.prepareStatement(
                                        "UPDATE runtime_instance SET credential_ref=? WHERE"
                                                + " id=?")) {
                    statement.setString(1, encryptedUnicodeState);
                    statement.setLong(2, stateRow.getId());
                    statement.executeUpdate();
                }
                assertThrows(
                        SecurityException.class,
                        () -> service.authenticate(stateRegistration.registrationCredential()));

                verifyLastBindingDeletionWithOlderSnapshot(context, principal);
                verifyR7StoppedBindings(context,principal);
                verifyR7BindingRetry(context,principal,normalManifest);
                verifyR7Failures(context,principal);
                verifyScan(context, principal);
                verifyR8HistoricalHandoff(context,principal);
                var a =
                        service.register(
                                new RuntimeInstanceService.RegistrationRequest("team-A", "same-IP"),
                                principal);
                var b =
                        service.register(
                                new RuntimeInstanceService.RegistrationRequest("team-B", "same-IP"),
                                principal);
                assertNotEquals(a.runtimeInstanceId(), b.runtimeInstanceId());
                var auth = service.authenticate(a.registrationCredential());
                var initial = service.exchange(auth, "registration-1", "darwin", "arm64");
                assertEquals(initial, service.exchange(auth, "registration-1", "darwin", "arm64"));
                assertThrows(
                        SecurityException.class,
                        () -> service.exchange(auth, "different", "darwin", "arm64"));
                var manager = service.authenticate(initial.managerCredential());
                assertThrows(
                        SecurityException.class,
                        () ->
                                service.require(
                                        new InstanceAuth(8, manager.instanceId(), 8, Scope.MANAGER),
                                        false));
                assertThrows(
                        SecurityException.class,
                        () ->
                                service.require(
                                        new InstanceAuth(7, manager.instanceId(), 8, Scope.MANAGER),
                                        false));
                assertThrows(
                        SecurityException.class,
                        () ->
                                service.desiredSnapshot(
                                        service.authenticate(initial.bootstrapCredential()),
                                        0,
                                        null));
                var fence = service.adoptManager(manager, 0);
                assertEquals(1, fence.managerEpoch().value());
                assertThrows(IllegalStateException.class, () -> service.adoptManager(manager, 0));
                assertEquals(0, service.desiredSnapshot(manager, 0, null).bindings().size());
                var executorDao = context.getBean(ExecutorDao.class);
                for (int i = 0; i < 101; i++) {
                    var binding = new ExecutorDO();
                    binding.setTenantId(7L);
                    binding.setAgentId(9L);
                    binding.setName("binding-" + i);
                    binding.setTokenRef("not-a-secret-ref");
                    binding.setStatus("OFFLINE");
                    binding.setConfigVersion(1);
                    executorDao.insert(binding);
                    binding.setRuntimeInstanceId(manager.instanceId());
                    binding.setManagementMode("managed");
                    binding.setProviderId("qoder");
                    binding.setDesiredState("RUNNING");
                    binding.setWorkerGeneration(1L);
                    assertEquals(1, executorDao.updateManagedFields(binding, null));
                }
                var page = service.desiredSnapshot(manager, 0, null);
                assertEquals(100, page.bindings().size());
                assertNotNull(page.nextPageToken());
                assertEquals(
                        1,
                        service.desiredSnapshot(manager, 0, page.nextPageToken())
                                .bindings()
                                .size());
                try (var connection = db.getConnection();
                        var statement =
                                connection.prepareStatement(
                                        "UPDATE runtime_instance SET desired_revision=1 WHERE"
                                                + " id=?")) {
                    statement.setLong(1, manager.instanceId());
                    statement.executeUpdate();
                }
                assertThrows(
                        IllegalStateException.class,
                        () -> service.desiredSnapshot(manager, 0, page.nextPageToken()));
                assertEquals(100, service.desiredSnapshot(manager, 1, null).bindings().size());
                try (var connection = db.getConnection();
                        var statement =
                                connection.prepareStatement(
                                        "UPDATE executor SET is_deleted=1 WHERE id=?")) {
                    statement.setLong(1, page.bindings().get(0).executorId().value());
                    statement.executeUpdate();
                }
                try (var connection = db.getConnection();
                        var statement =
                                connection.prepareStatement(
                                        "UPDATE runtime_instance SET desired_revision=3 WHERE"
                                                + " id=?")) {
                    statement.setLong(1, manager.instanceId());
                    statement.executeUpdate();
                }
                var latest = service.desiredSnapshot(manager, 0, null);
                assertEquals(3, latest.revision().value());
                assertEquals(1, latest.tombstones().size());

                assertThrows(
                        IllegalStateException.class,
                        () -> service.desiredSnapshot(manager, 2, null));
                assertThrows(
                        IllegalArgumentException.class,
                        () -> service.desiredSnapshot(manager, 0, "1:0"));
                var request =
                        new RuntimeInstanceOperationService.OperationRequest(
                                "upgrade-1", "UPGRADE", "r2", "a".repeat(64));
                var pool = Executors.newFixedThreadPool(2);
                var start = new CountDownLatch(1);
                List<Future<RuntimeInstanceOperationDO>> futures = new ArrayList<>();
                for (int i = 0; i < 2; i++)
                    futures.add(
                            pool.submit(
                                    () -> {
                                        start.await();
                                        return ops.requestOperation(
                                                manager, request, "darwin", "arm64");
                                    }));
                start.countDown();
                var first = futures.get(0).get(20, TimeUnit.SECONDS);
                var second = futures.get(1).get(20, TimeUnit.SECONDS);
                pool.shutdownNow();
                assertEquals(first.getId(), second.getId());
                assertThrows(
                        IllegalStateException.class,
                        () ->
                                ops.requestOperation(
                                        manager,
                                        new RuntimeInstanceOperationService.OperationRequest(
                                                "other", "UPGRADE", "r2", "a".repeat(64)),
                                        "darwin",
                                        "arm64"));
                assertThrows(
                        IllegalStateException.class,
                        () -> ops.advance(manager, "upgrade-1", "FAILED", 0, 1));
                assertThrows(
                        IllegalStateException.class,
                        () -> ops.advance(manager, "upgrade-1", "ROLLED_BACK", 0, 1));
                assertEquals(first.getId(), service.require(manager, false).getActiveOperationId());
                service.adoptManager(manager, 1);
                assertThrows(
                        IllegalStateException.class,
                        () -> ops.advance(manager, "upgrade-1", "STAGING", 0, 1));
                long version = 0;
                for (String phase :
                        List.of(
                                "STAGING",
                                "WAITING_FOR_IDLE",
                                "DRAINING",
                                "SWITCHING",
                                "VERIFYING"))
                    ops.advance(manager, "upgrade-1", phase, version++, 2);
                assertThrows(IllegalArgumentException.class,()->ops.confirmCommit(manager,new RuntimeInstanceOperationService.CommitReceipt("upgrade-1",2,"a".repeat(64),"proofless")));
                var receipt=fixtureProof(ops,manager,"upgrade-1","a".repeat(64));
                var ack=ops.confirmProof(manager,receipt);
                assertEquals("COMMITTED",ack.phase());
                assertEquals(ack,ops.confirmProof(manager,receipt));
                String rotated =
                        service.rotateManager(manager, "rotate-1", 0, false).managerCredential();
                assertEquals(
                        rotated,
                        service.rotateManager(
                                        service.authenticate(initial.managerCredential()),
                                        "rotate-1",
                                        0,
                                        false)
                                .managerCredential());
                assertThrows(
                        SecurityException.class,
                        () ->
                                service.rotateManager(
                                        service.authenticate(initial.managerCredential()),
                                        "fresh-rotation",
                                        1,
                                        false));
                assertNotEquals(initial.managerCredential(), rotated);
                service.authenticate(initial.managerCredential());
                service.authenticate(initial.bootstrapCredential());
                service.rotateManager(service.authenticate(rotated), "revoke-1", 1, true);
                assertEquals(
                        initial.managerCredential(),
                        service.exchange(auth, "registration-1", "darwin", "arm64")
                                .managerCredential());
                assertThrows(
                        IllegalStateException.class,
                        () ->
                                service.rotateManager(
                                        service.authenticate(rotated), "rotate-1", 0, false));
                assertThrows(
                        SecurityException.class,
                        () -> service.authenticate(initial.managerCredential()));
                assertEquals(
                        Scope.BOOTSTRAP,
                        service.authenticate(initial.bootstrapCredential()).scope());
                var liveManager = service.authenticate(rotated);
                assertThrows(SecurityException.class, () -> service.adoptManager(manager, 2));
                var inventory =
                        new RuntimeInstanceService.InventoryReport(2, 0, "r2", "READY", "{}");
                assertTrue(service.reportInventory(liveManager, inventory).persisted());
                assertFalse(service.reportInventory(liveManager, inventory).persisted());
                assertEquals(
                        "CLOSED",
                        service.require(liveManager, false).getAdmissionState(),
                        "inventory alone grants no execution admission");
                var catalog = context.getBean(RuntimeReleaseController.class);
                var opaque =
                        new RuntimeReleaseController.SignedManifest(
                                1,
                                "opaque-next-release",
                                "darwin",
                                "arm64",
                                "http://127.0.0.1:1/next",
                                "c".repeat(64),
                                "runtime",
                                1,
                                "test",
                                List.of(
                                        new RuntimeReleaseController.ComponentDigest(
                                                "runtime", "d".repeat(64))),
                                "signed-fixture");
                when(catalog.recommended("darwin", "arm64")).thenReturn(opaque);
                doReturn(opaque).when(catalog).byRelease("opaque-next-release", "darwin", "arm64");
                doReturn(opaque)
                        .when(catalog)
                        .exact("opaque-next-release", "c".repeat(64), "darwin", "arm64");
                var binding =
                        executorDao.listManagedByInstance(7L, manager.instanceId(), 0, 1).get(0);

                try (var connection = db.getConnection();
                        var statement =
                                connection.prepareStatement(
                                        "UPDATE executor SET launch_config=? WHERE tenant_id=7 AND"
                                                + " runtime_instance_id=?")) {
                    statement.setString(1, "{\"workspaceRoot\":\"" + "中".repeat(15000) + "\"}");
                    statement.setLong(2, manager.instanceId());
                    statement.executeUpdate();
                }
                assertThrows(
                        IllegalStateException.class,
                        () -> ops.requestUpgradeForBinding(binding, null));
                assertNull(service.require(liveManager, false).getActiveOperationId());
                try (var connection = db.getConnection();
                        var statement =
                                connection.prepareStatement(
                                        "UPDATE executor SET launch_config='{}' WHERE tenant_id=7"
                                                + " AND runtime_instance_id=?")) {
                    statement.setLong(1, manager.instanceId());
                    statement.executeUpdate();
                }
                var automatic = ops.requestUpgradeForBinding(binding, null);
                assertEquals("opaque-next-release", automatic.getTargetVersion());
                var otherBinding =
                        executorDao
                                .listManagedByInstance(7L, manager.instanceId(), binding.getId(), 1)
                                .get(0);
                assertNotEquals(binding.getId(), otherBinding.getId());
                assertEquals(
                        automatic.getTaskId(),
                        ops.requestUpgradeForBinding(otherBinding, null).getTaskId());

                assertEquals(
                        automatic.getTaskId(),
                        ops.requestUpgradeForBinding(binding, "opaque-next-release").getTaskId());
                assertThrows(
                        IllegalStateException.class,
                        () -> ops.requestUpgradeForBinding(binding, "unknown-release"));
                assertThrows(
                        IllegalStateException.class,
                        () -> ops.requestUpgradeForBinding(binding, "r2"));
                assertEquals(
                        automatic.getTaskId(),
                        service.require(liveManager, false).getActiveOperationId());
                // Complete A, explicitly commit B, then concurrently request A again.
                String originalAutomaticInventory =
                        context.getBean(RuntimeInstanceOperationDao.class)
                                .findByRequest(7L, manager.instanceId(), automatic.getRequestId())
                                .getFrozenInventory();
                complete(ops, liveManager, automatic.getRequestId(), "c".repeat(64), "opaque-A");
                var bRequest =
                        new RuntimeInstanceOperationService.OperationRequest(
                                "explicit-return-B", "UPGRADE", "r2", "a".repeat(64));
                ops.requestOperation(liveManager, bRequest, "darwin", "arm64");
                complete(
                        ops,
                        liveManager,
                        bRequest.requestId(),
                        bRequest.targetDigest(),
                        "explicit-B");
                try (var connection = db.getConnection();
                        var statement = connection.createStatement()) {
                    statement.executeUpdate(
                            "UPDATE executor SET config_version=2 WHERE id=" + binding.getId());
                }
                var repeatPool = Executors.newFixedThreadPool(2);
                try {
                    var barrier = new CountDownLatch(1);
                    var left =
                            repeatPool.submit(
                                    () -> {
                                        barrier.await();
                                        return ops.requestUpgradeForBinding(binding, null);
                                    });
                    var right =
                            repeatPool.submit(
                                    () -> {
                                        barrier.await();
                                        return ops.requestUpgradeForBinding(otherBinding, null);
                                    });
                    barrier.countDown();
                    var repeated = left.get(20, TimeUnit.SECONDS);
                    assertNotEquals(
                            automatic.getTaskId(),
                            repeated.getTaskId(),
                            "return to A must create a new operation");
                    assertEquals(repeated.getTaskId(), right.get(20, TimeUnit.SECONDS).getTaskId());
                    var persisted =
                            context.getBean(RuntimeInstanceOperationDao.class)
                                    .findByRequest(
                                            7L, manager.instanceId(), repeated.getRequestId());
                    var frozen =
                            new com.fasterxml.jackson.databind.ObjectMapper()
                                    .readTree(persisted.getFrozenInventory());
                    assertEquals("r2", frozen.get("previousRelease").asText());
                    assertEquals(
                            service.require(liveManager, false).getDesiredRevision().toString(),
                            frozen.get("snapshotRevision").asText());
                    boolean currentConfigFound = false;
                    for (var spec : frozen.get("bindings"))
                        if (spec.get("executorId").asText().equals(binding.getId().toString())) {
                            assertEquals("2", spec.get("configVersion").asText());
                            currentConfigFound = true;
                        }
                    assertTrue(currentConfigFound);
                    var original =
                            ops.requestOperation(
                                    liveManager,
                                    new RuntimeInstanceOperationService.OperationRequest(
                                            automatic.getRequestId(),
                                            "UPGRADE",
                                            "opaque-next-release",
                                            "c".repeat(64)),
                                    "darwin",
                                    "arm64");
                    assertEquals(automatic.getTaskId(), original.getId());
                    assertEquals("COMMITTED", original.getPhase());
                    assertEquals(
                            new com.fasterxml.jackson.databind.ObjectMapper()
                                    .readTree(originalAutomaticInventory),
                            new com.fasterxml.jackson.databind.ObjectMapper()
                                    .readTree(original.getFrozenInventory()));
                    assertEquals(
                            "COMMITTED",
                            ops.requestOperation(liveManager, bRequest, "darwin", "arm64")
                                    .getPhase());
                } finally {
                    repeatPool.shutdownNow();
                }

                try (var restarted = context(keys)) {
                    var fresh = restarted.getBean(RuntimeInstanceService.class);
                    var freshOps = restarted.getBean(RuntimeInstanceOperationService.class);
                    var live = fresh.authenticate(rotated);
                    assertEquals(
                            initial.managerCredential(),
                            fresh.exchange(
                                            fresh.authenticate(a.registrationCredential()),
                                            "registration-1",
                                            "darwin",
                                            "arm64")
                                    .managerCredential());
                    assertEquals(ack, freshOps.confirmProof(live, receipt));
                    assertEquals(
                            new com.fasterxml.jackson.databind.ObjectMapper()
                                    .readTree(first.getFrozenInventory()),
                            new com.fasterxml.jackson.databind.ObjectMapper()
                                    .readTree(
                                            freshOps.requestOperation(
                                                            live, request, "darwin", "arm64")
                                                    .getFrozenInventory()));
                    assertEquals(
                            initial.manifest(),
                            fresh.bootstrap(fresh.authenticate(initial.bootstrapCredential())));
                }
            }
        }
    }

    private void verifyLastBindingDeletionWithOlderSnapshot(
            AnnotationConfigApplicationContext context,
            RuntimeInstanceService.AuthenticatedPrincipal principal) {
        var registration = context.getBean(RuntimeInstanceService.class).register(
                new RuntimeInstanceService.RegistrationRequest("removal-race", "removal"), principal);
        long instanceId = registration.runtimeInstanceId().value();
        var jdbc = context.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
        jdbc.update("UPDATE runtime_instance SET lifecycle_state='READY', admission_state='OPEN', "
                + "desired_revision=2, observed_revision=2, resource_summary=? WHERE id=?",
                "{\"independentWorkerRemoval\":true}", instanceId);
        jdbc.update("INSERT INTO executor (tenant_id,agent_id,name,status,runtime_instance_id,management_mode) "
                + "VALUES (7,9,'first','OFFLINE',?,'managed'),(7,9,'last','OFFLINE',?,'managed')",
                instanceId, instanceId);
        var dao = context.getBean(ExecutorDao.class);
        var instances = context.getBean(RuntimeInstanceDao.class);
        var executors = new com.aliyun.autowonder.executor.ExecutorService(dao, null, null, null, null, null);
        org.springframework.test.util.ReflectionTestUtils.setField(executors, "runtimeInstances", instances);
        var tx = context.getBean(PlatformTransactionManager.class);
        var outer = new TransactionTemplate(tx);
        outer.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        var sibling = new TransactionTemplate(tx);
        sibling.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        outer.executeWithoutResult(status -> {
            // Establish the same snapshot as delete's initial findById before the other delete commits.
            var bindings = dao.listManagedByInstance(7L, instanceId, 0, 2);
            assertEquals(2, bindings.size());
            sibling.executeWithoutResult(inner -> {
                executors.delete(bindings.get(0).getId(), 7L, 7L);
                assertEquals("OPEN", instances.findById(7L, instanceId).getAdmissionState());
            });
            executors.delete(bindings.get(1).getId(), 7L, 7L);
        });
        assertTrue(dao.listManagedByInstance(7L, instanceId, 0, 1).isEmpty());
        var instance = instances.findById(7L, instanceId);
        assertEquals("CLOSED", instance.getAdmissionState());
        assertEquals(3L, instance.getDesiredRevision());
    }

    private void verifyScan(
            AnnotationConfigApplicationContext context,
            RuntimeInstanceService.AuthenticatedPrincipal principal)
            throws Exception {
        var service = context.getBean(RuntimeInstanceService.class);
        var ops = context.getBean(RuntimeInstanceOperationService.class);
        var dao = context.getBean(ExecutorDao.class);
        var tasks = context.getBean(ExecutorUpdateTaskDao.class);
        var registration =
                service.register(
                        new RuntimeInstanceService.RegistrationRequest("scan-instance", "scan"),
                        principal);
        var exchanged =
                service.exchange(
                        service.authenticate(registration.registrationCredential()),
                        "scan-exchange",
                        "darwin",
                        "arm64");
        var auth = service.authenticate(exchanged.managerCredential());
        List<ExecutorDO> bindings = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            var row = new ExecutorDO();
            row.setTenantId(7L);
            row.setAgentId(9L);
            row.setName("scan-" + i);
            row.setTokenRef("fixture-ref");
            row.setClientKind("QODER_CLI");
            row.setStatus("OFFLINE");
            row.setConfigVersion(1);
            row.setLaunchConfig(
                    (i == 0 || i == 2)
                            ? "{\"runtimeVersion\":\"0.1.63\",\"runtimeVersionPinned\":true}"
                            : "{}");
            dao.insert(row);
            if (i < 2) {
                row.setRuntimeInstanceId(auth.instanceId());
                row.setManagementMode("managed");
                row.setProviderId("qoder");
                row.setDesiredState("RUNNING");
                row.setWorkerGeneration(1L);
                assertEquals(1, dao.updateManagedFields(row, null));
            }
            bindings.add(row);
        }
        assertEquals(1, dao.softDelete(bindings.get(5).getId(), 7L, null));
        var pinnedRegistration =
                service.register(
                        new RuntimeInstanceService.RegistrationRequest("pinned-only", "scan"),
                        principal);
        var pinnedExchange =
                service.exchange(
                        service.authenticate(pinnedRegistration.registrationCredential()),
                        "pinned-exchange",
                        "darwin",
                        "arm64");
        var pinnedAuth = service.authenticate(pinnedExchange.managerCredential());
        var pinnedOnly = new ExecutorDO();
        pinnedOnly.setTenantId(7L);
        pinnedOnly.setAgentId(9L);
        pinnedOnly.setName("pinned-only");
        pinnedOnly.setTokenRef("fixture-ref");
        pinnedOnly.setClientKind("QODER_CLI");
        pinnedOnly.setStatus("OFFLINE");
        pinnedOnly.setConfigVersion(1);
        pinnedOnly.setLaunchConfig("{\"runtimeVersion\":\"0.1.63\",\"runtimeVersionPinned\":true}");
        dao.insert(pinnedOnly);
        pinnedOnly.setRuntimeInstanceId(pinnedAuth.instanceId());
        pinnedOnly.setManagementMode("managed");
        pinnedOnly.setProviderId("qoder");
        pinnedOnly.setDesiredState("RUNNING");
        pinnedOnly.setWorkerGeneration(1L);
        assertEquals(1, dao.updateManagedFields(pinnedOnly, null));
        var registry = mock(ExecutorRegistry.class);
        var presence = mock(com.aliyun.autowonder.websocket.PresenceManager.class);
        when(registry.isOnline(anyLong())).thenReturn(true);
        when(registry.isOnline(bindings.get(4).getId())).thenReturn(false);
        when(presence.supportsProtocolFeature(anyLong(), anyString())).thenReturn(true);
        when(presence.currentVersion(anyLong())).thenReturn("0.1.63");
        var redis = mock(com.aliyun.autowonder.redis.RedisManager.class);
        var branding = mock(com.aliyun.autowonder.branding.PlatformBrandingService.class);
        when(branding.recommendedRuntimeVersion()).thenReturn("0.2.200");
        var sweep =
                new ExecutorUpdateService(
                        dao,
                        tasks,
                        registry,
                        presence,
                        redis,
                        mock(com.aliyun.autowonder.websocket.SessionRegistry.class),
                        branding,
                        true);
        org.springframework.test.util.ReflectionTestUtils.setField(sweep, "runtimeOperations", ops);
        // A managed automatic upgrade requires an observed older version and an exact recommendation.
        var catalog = context.getBean(RuntimeReleaseController.class);
        var initial = catalog.recommended("darwin", "arm64");
        var target = new RuntimeReleaseController.SignedManifest(initial.schema(), "0.4.1",
                initial.os(), initial.arch(), initial.artifactURL(), "e".repeat(64), initial.entrypoint(),
                initial.bootstrapABI(), initial.keyId(), initial.components(), initial.signature());
        when(catalog.recommendedVersion()).thenReturn(target.releaseKey());
        doReturn(target).when(catalog).byRelease(target.releaseKey(), "darwin", "arm64");
        doReturn(target).when(catalog).exact(target.releaseKey(), target.digest(), "darwin", "arm64");
        new org.springframework.jdbc.core.JdbcTemplate(db).update(
                "UPDATE runtime_instance SET observed_release=? WHERE id IN (?,?)",
                "0.4.0", auth.instanceId(), pinnedAuth.instanceId());
        assertNull(
                dao.listForVersionScan().stream()
                        .filter(x -> x.getId().equals(bindings.get(1).getId()))
                        .findFirst()
                        .orElseThrow()
                        .getManagementMode());
        sweep.scanAndDeliver();
        assertNotNull(
                service.require(auth, false).getActiveOperationId(),
                "actual mapper scan must create managed operation");
        assertNotNull(
                service.require(pinnedAuth, false).getActiveOperationId(),
                "a pinned-only managed instance must follow the catalog too");
        assertNull(tasks.findActiveByExecutor(7L, pinnedOnly.getId()));
        assertNull(tasks.findActiveByExecutor(7L, bindings.get(0).getId()));
        assertNull(tasks.findActiveByExecutor(7L, bindings.get(1).getId()));
        assertNull(tasks.findActiveByExecutor(7L, bindings.get(2).getId()));
        assertNotNull(tasks.findActiveByExecutor(7L, bindings.get(3).getId()));
        assertNull(
                tasks.findActiveByExecutor(7L, bindings.get(4).getId()),
                "offline legacy remains excluded");
        assertNull(
                tasks.findActiveByExecutor(7L, bindings.get(5).getId()),
                "deleted legacy remains excluded");
        assertEquals(
                ops.requestUpgradeForBinding(bindings.get(0), null).getTaskId(),
                ops.requestUpgradeForBinding(bindings.get(1), null).getTaskId());
        verify(redis, times(1))
                .publish(
                        eq(com.aliyun.autowonder.websocket.WsDispatchTransport.BROADCAST_CHANNEL),
                        anyString());
        try (var c = db.getConnection();
                var q = c.createStatement();
                var result =
                        q.executeQuery(
                                "SELECT COUNT(*) FROM runtime_instance_operation WHERE"
                                        + " runtime_instance_id="
                                        + auth.instanceId())) {
            assertTrue(result.next());
            assertEquals(1, result.getInt(1));
        }
    }

    @Test
    void historicalNullProviderIdentityIsProducedOnlyByAuthenticatedHandoff() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                org.testcontainers.DockerClientFactory.instance().isDockerAvailable(),
                "Docker is required for real MySQL 8.4.4 integration semantics");
        try(var mysql=new MySQLContainer<>(org.testcontainers.utility.DockerImageName.parse(System.getProperty("managed.mysql.image","mysql:8.4.4")).asCompatibleSubstituteFor("mysql"))
                .withDatabaseName("migration_enrollment_20261114").withUsername("test").withPassword("test")
                .withLabel("autowonder.validation","platform-migration-enrollment-20261114")
                .withCommand("--log-bin-trust-function-creators=1")
                .withCreateContainerCmdModifier(c->c.getHostConfig().withMemory(768L*1024*1024).withNanoCPUs(1000000000L))) {
            mysql.start();db=new DriverManagerDataSource(mysql.getJdbcUrl(),mysql.getUsername(),mysql.getPassword());
            try(var in=new GZIPInputStream(getClass().getResourceAsStream("/runtime-managed/v081-schema.sql.gz"))){script(in.readAllBytes());}
            for(String migration:List.of("V135__runtime_instance_foundation.sql",
                    "V138__runtime_instance_control.sql",
                    "V140__execution_authority.sql",
                    "V141__managed_external_operation_owner.sql",
                    "V143__managed_memory_continuations.sql",
                    "V146__managed_result_origin.sql",
                    "V150__managed_requirement_reference_index.sql",
                    "V153__managed_debug_storage.sql",
                    "V155__managed_conversation_receipt.sql",
                    "V158__provider_binding_identity.sql",
                    "V160__runtime_repair_release_lookup.sql",
                    "V161__runtime_binding_request_identity.sql"))script(Files.readAllBytes(Path.of("docs/migration",migration)));
            try(var context=context(encryptedTestKeys())){verifyR8HistoricalHandoff(context,new RuntimeInstanceService.AuthenticatedPrincipal(7,7));}
        }
    }

    // Real MySQL/CAS/transaction and authentic machine credentials. OS/disk
    // facts here are explicit Manager fixtures; runtime owns actual OS evidence.
    private void verifyR8HistoricalHandoff(AnnotationConfigApplicationContext context,RuntimeInstanceService.AuthenticatedPrincipal principal) throws Exception {
        var service=context.getBean(RuntimeInstanceService.class);var ops=context.getBean(RuntimeInstanceOperationService.class);var jdbc=new org.springframework.jdbc.core.JdbcTemplate(db);var dao=context.getBean(ExecutorDao.class);
        var registration=service.register(new RuntimeInstanceService.RegistrationRequest("r8-legacy-history","R8"),principal);
        var enrollment=service.exchange(service.authenticate(registration.registrationCredential()),"r8-register","darwin","arm64");var auth=service.authenticate(enrollment.managerCredential());service.adoptManager(auth,0);
        var legacy=new ExecutorDO();legacy.setTenantId(7L);legacy.setAgentId(9L);legacy.setName("historical-root");legacy.setTokenRef("old-ref");legacy.setClientKind("QODER_CLI");legacy.setStatus("OFFLINE");legacy.setLaunchConfig("{\"model\":\"original-model\"}");dao.insert(legacy);
        jdbc.update("INSERT INTO dispatch(tenant_id,workitem_id,agent_id,executor_id,status,idempotency_key,owner_worker_generation,execution_epoch) VALUES(?,?,?,?,?,?,?,?)",7L,1L,9L,legacy.getId(),"SUCCEEDED","r8-real-history",0L,0L);
        when(context.getBean(TokenService.class).validate("old-ref","old-worker-fixture")).thenReturn(true);
        var id=ManagedProtocol.Decimal.of(legacy.getId());var proof=new RuntimeInstanceService.StorageHandoffProof("r8-move",id,ManagedProtocol.Decimal.of(1),"legacy",null,"1","/owned/original-root","c".repeat(64),"d".repeat(64),"e".repeat(64),"autowonder-daemon-old.service","actual-unit-fixture",List.of("old-pid:old-birth"),List.of(Long.toString(id.value())),true,true,true,true,null);
        assertNull(dao.findById(legacy.getId()).getProviderIdentity());
        assertThrows(SecurityException.class,()->service.handoffBinding(auth,proof,"wrong-original-credential"));
        assertNull(dao.findById(legacy.getId()).getProviderIdentity());
        assertEquals("managed",service.handoffBinding(auth,proof,"old-worker-fixture").ownerMode());
        String identity=dao.findById(legacy.getId()).getProviderIdentity();
        var expectedIdentity=new ProviderBindingPolicy.ProviderConfig("qoder","installation:r8-legacy-history",new ManagedProtocol.EnvironmentRef("local","r8-legacy-history",List.of("task","conversation")),"v1");
        assertEquals(expectedIdentity,ProviderBindingPolicy.identity(dao.findById(legacy.getId())));
        var json=new com.fasterxml.jackson.databind.ObjectMapper();
        for(var invalid:List.of(new ProviderBindingPolicy.ProviderConfig("qodercn",expectedIdentity.accountScopeRef(),expectedIdentity.environmentRef(),"v1"),new ProviderBindingPolicy.ProviderConfig("qoder",expectedIdentity.accountScopeRef(),new ManagedProtocol.EnvironmentRef("remote","elsewhere",List.of("task","conversation")),"v1"),new ProviderBindingPolicy.ProviderConfig("qoder",expectedIdentity.accountScopeRef(),expectedIdentity.environmentRef(),"v2"))) {
            jdbc.update("UPDATE executor SET provider_identity=? WHERE id=?",json.writeValueAsString(invalid),legacy.getId());
            assertThrows(SecurityException.class,()->service.handoffBinding(auth,proof,"old-worker-fixture"));
            assertEquals("old-ref",dao.findById(legacy.getId()).getTokenRef());
        }
        jdbc.update("UPDATE executor SET provider_identity=? WHERE id=?",json.writeValueAsString(new ProviderBindingPolicy.ProviderConfig("qoder","changed-account",expectedIdentity.environmentRef(),"v1")),legacy.getId());
        assertThrows(IllegalStateException.class,()->service.handoffBinding(auth,proof,"old-worker-fixture"),"same-ID retry cannot accept a different valid local identity");
        jdbc.update("UPDATE executor SET provider_identity=?,desired_state='READY' WHERE id=?",identity,legacy.getId());
        when(context.getBean(TokenService.class).resolve("old-ref")).thenReturn("old-worker-fixture");
        var nativeAuthorization=service.nativeBindingAuthorization(auth,legacy.getId());
        assertEquals(expectedIdentity,nativeAuthorization.providerIdentity());assertEquals("old-worker-fixture",nativeAuthorization.credential());
        assertFalse(nativeAuthorization.toString().contains("old-worker-fixture"));
        jdbc.update("UPDATE executor SET desired_state='STOPPED' WHERE id=?",legacy.getId());
        assertEquals("managed",service.handoffBinding(auth,proof,"old-worker-fixture").ownerMode(),"lost platform ACK reuses accepted transaction");
        assertEquals("original-model",new com.fasterxml.jackson.databind.ObjectMapper().readTree(jdbc.queryForObject("SELECT launch_config FROM executor WHERE id=?",String.class,legacy.getId())).path("model").asText());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM dispatch WHERE idempotency_key='r8-real-history'",Integer.class),"historical owner must remain");
        String request="r8-upgrade-before-first-launch";ops.requestOperation(auth,new RuntimeInstanceOperationService.OperationRequest(request,"UPGRADE","r2","a".repeat(64)),"darwin","arm64");long version=0;for(String phase:List.of("STAGING","WAITING_FOR_IDLE","DRAINING","SWITCHING","VERIFYING"))ops.advance(auth,request,phase,version++,1);
        var stopped=new RuntimeInstanceOperationService.StoppedHandoff(id,ManagedProtocol.Decimal.of(1),ManagedProtocol.Decimal.of(1),"r8-move","c".repeat(64));
        assertThrows(IllegalStateException.class,()->ops.prepareWorkers(auth,request,1,List.of(),List.of(new RuntimeInstanceOperationService.UnstartedStopped(id,ManagedProtocol.Decimal.of(1),ManagedProtocol.Decimal.of(1)))));
        ops.prepareWorkers(auth,request,1,List.of(),List.of(),List.of(stopped));ops.prepareWorkers(auth,request,1,List.of(),List.of(),List.of(stopped));
        var pre=new ManagedProtocol.BootRecord(ManagedProtocol.Decimal.of(1),null,null,new ManagedProtocol.BootPending(request,"a".repeat(64),"VERIFYING",List.of()),"CLOSED");var boot=new ManagedProtocol.BootRecord(ManagedProtocol.Decimal.of(2),"a".repeat(64),null,new ManagedProtocol.BootPending(request,"a".repeat(64),"COMMITTED",List.of()),"CLOSED");
        var commit=new RuntimeInstanceOperationService.CommitProof(request,ManagedProtocol.Decimal.of(1),new RuntimeInstanceOperationService.CandidateReceipt(request,"a".repeat(64),boot.revision(),boot,List.of(),List.of(),List.of(),pre,List.of(),List.of(stopped)));
        assertEquals("COMMITTED",ops.confirmProof(auth,commit).phase());assertEquals("COMMITTED",ops.confirmProof(auth,commit).phase());
        assertEquals("STOPPED",jdbc.queryForObject("SELECT desired_state FROM executor WHERE id=?",String.class,legacy.getId()));assertEquals(1,jdbc.queryForObject("SELECT worker_generation FROM executor WHERE id=?",Integer.class,legacy.getId()));
        var tokens=context.getBean(TokenService.class);when(tokens.issue(legacy.getId())).thenReturn(new TokenService.IssuedToken("fresh-legacy-fixture","fresh-ref"));when(tokens.resolve("fresh-ref")).thenReturn("fresh-legacy-fixture");
        var rollback=new RuntimeInstanceService.StorageHandoffProof("r8-rollback",id,ManagedProtocol.Decimal.of(1),"managed",ManagedProtocol.Decimal.of(1),"1","/owned/original-root","c".repeat(64),"d".repeat(64),"e".repeat(64),"autowonder-daemon-old.service","actual-unit-fixture",List.of("old-pid:old-birth"),List.of(Long.toString(id.value())),true,true,true,true,null);
        assertEquals("fresh-legacy-fixture",service.handoffBinding(auth,rollback,"old-worker-fixture").legacyCredential());assertEquals("fresh-legacy-fixture",service.handoffBinding(auth,rollback,"old-worker-fixture").legacyCredential());
        assertEquals(identity,dao.findById(legacy.getId()).getProviderIdentity(),"rollback preserves immutable authenticated identity");
        assertEquals("legacy",jdbc.queryForObject("SELECT management_mode FROM executor WHERE id=?",String.class,legacy.getId()));assertEquals("fresh-ref",jdbc.queryForObject("SELECT token_ref FROM executor WHERE id=?",String.class,legacy.getId()));assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM dispatch WHERE idempotency_key='r8-real-history'",Integer.class));
        when(tokens.validate("fresh-ref","fresh-legacy-fixture")).thenReturn(true);
        var remigrate=new RuntimeInstanceService.StorageHandoffProof("r8-remigrate",id,ManagedProtocol.Decimal.of(1),"legacy",ManagedProtocol.Decimal.of(1),"1","/owned/original-root","c".repeat(64),"d".repeat(64),"e".repeat(64),"autowonder-daemon-old.service","actual-unit-fixture",List.of("old-pid:old-birth"),List.of(Long.toString(id.value())),true,true,true,true,null);
        assertThrows(SecurityException.class,()->service.handoffBinding(auth,remigrate,"old-worker-fixture"));
        assertEquals("managed",service.handoffBinding(auth,remigrate,"fresh-legacy-fixture").ownerMode());
        assertEquals(identity,dao.findById(legacy.getId()).getProviderIdentity());assertEquals("fresh-ref",dao.findById(legacy.getId()).getTokenRef());
        // A retained transaction written before this additive producer had no P5 column/pin.
        // Its authenticated ACK/rollback remains available, while private native auth denies it.
        jdbc.update("UPDATE executor SET provider_identity=NULL,launch_config=JSON_REMOVE(launch_config,'$.runtimeStorageHandoff.providerIdentitySha256'),desired_state='READY' WHERE id=?",legacy.getId());
        assertThrows(SecurityException.class,()->service.nativeBindingAuthorization(auth,legacy.getId()));
        jdbc.update("UPDATE executor SET desired_state='STOPPED' WHERE id=?",legacy.getId());
        assertEquals("managed",service.handoffBinding(auth,remigrate,"fresh-legacy-fixture").ownerMode());
        var oldRollback=new RuntimeInstanceService.StorageHandoffProof("r8-old-null-rollback",id,ManagedProtocol.Decimal.of(1),"managed",ManagedProtocol.Decimal.of(1),"1","/owned/original-root","c".repeat(64),"d".repeat(64),"e".repeat(64),"autowonder-daemon-old.service","actual-unit-fixture",List.of("old-pid:old-birth"),List.of(Long.toString(id.value())),true,true,true,true,null);
        assertEquals("legacy",service.handoffBinding(auth,oldRollback,"fresh-legacy-fixture").ownerMode());
        assertNull(dao.findById(legacy.getId()).getProviderIdentity());
    }
    private void verifyR7StoppedBindings(AnnotationConfigApplicationContext context,RuntimeInstanceService.AuthenticatedPrincipal principal) throws Exception {
        var service=context.getBean(RuntimeInstanceService.class);var ops=context.getBean(RuntimeInstanceOperationService.class);var jdbc=new org.springframework.jdbc.core.JdbcTemplate(db);var dao=context.getBean(ExecutorDao.class);
        for(String scenario:List.of("mixed","all-stopped","never-started")) {
            var registration=service.register(new RuntimeInstanceService.RegistrationRequest("r7-stopped-"+scenario,scenario),principal);
            var enrollment=service.exchange(service.authenticate(registration.registrationCredential()),"stopped-register-"+scenario,"darwin","arm64");var auth=service.authenticate(enrollment.managerCredential());service.adoptManager(auth,0);
            String initial="stopped-initial-"+scenario;ops.requestOperation(auth,new RuntimeInstanceOperationService.OperationRequest(initial,"UPGRADE","r2","a".repeat(64)),"darwin","arm64");long version=0;for(String phase:List.of("STAGING","WAITING_FOR_IDLE","DRAINING","SWITCHING","VERIFYING"))ops.advance(auth,initial,phase,version++,1);ops.confirmProof(auth,fixtureProof(ops,auth,initial,"a".repeat(64)));
            var stopped=new ExecutorDO();stopped.setTenantId(7L);stopped.setAgentId(9L);stopped.setName("stopped-"+scenario);stopped.setTokenRef("fixture-ref");stopped.setClientKind("QODER_CLI");stopped.setStatus("OFFLINE");dao.insert(stopped);stopped.setRuntimeInstanceId(auth.instanceId());stopped.setManagementMode("managed");stopped.setProviderId("qoder");stopped.setDesiredState("STOPPED");stopped.setWorkerGeneration(1L);assertEquals(1,dao.updateManagedFields(stopped,null));
            if(scenario.equals("mixed")) {var running=new ExecutorDO();running.setTenantId(7L);running.setAgentId(9L);running.setName("running");running.setTokenRef("fixture-ref");running.setClientKind("QODER_CLI");running.setStatus("OFFLINE");dao.insert(running);running.setRuntimeInstanceId(auth.instanceId());running.setManagementMode("managed");running.setProviderId("qoder");running.setDesiredState("RUNNING");running.setWorkerGeneration(1L);assertEquals(1,dao.updateManagedFields(running,null));}
            String request="stopped-upgrade-"+scenario;ops.requestOperation(auth,new RuntimeInstanceOperationService.OperationRequest(request,"UPGRADE","r2","a".repeat(64)),"darwin","arm64");version=0;for(String phase:List.of("STAGING","WAITING_FOR_IDLE","DRAINING","SWITCHING","VERIFYING"))ops.advance(auth,request,phase,version++,1);
            var proof=fixtureStoppedProof(ops,auth,request,scenario.equals("never-started"));
            assertEquals("COMMITTED",ops.confirmProof(auth,proof).phase());assertEquals(1,jdbc.queryForObject("SELECT worker_generation FROM executor WHERE id=?",Integer.class,stopped.getId()));assertEquals("STOPPED",jdbc.queryForObject("SELECT desired_state FROM executor WHERE id=?",String.class,stopped.getId()));assertEquals("COMMITTED",ops.confirmProof(auth,proof).phase());
        }
    }
    private RuntimeInstanceOperationService.CommitProof fixtureStoppedProof(RuntimeInstanceOperationService ops,InstanceAuth auth,String request,boolean neverStarted) throws Exception {
        var jdbc=new org.springframework.jdbc.core.JdbcTemplate(db);var json=new com.fasterxml.jackson.databind.ObjectMapper();var sources=new ArrayList<ManagedProtocol.WorkerSnapshot>();var targets=new ArrayList<ManagedProtocol.WorkerSnapshot>();var closed=new ArrayList<RuntimeInstanceOperationService.ClosedWorker>();var absent=new ArrayList<RuntimeInstanceOperationService.UnstartedStopped>();
        for(var value:json.readTree(ops.activeOperation(auth).getFrozenInventory()).path("bindings")) {
            var b=json.treeToValue(value,ManagedProtocol.BindingSpec.class);long id=b.executorId().value();boolean stopped="STOPPED".equals(b.desiredState());
            if(stopped&&neverStarted) {absent.add(new RuntimeInstanceOperationService.UnstartedStopped(b.executorId(),ManagedProtocol.Decimal.of(1),b.configVersion()));continue;}
            var source=new ManagedProtocol.WorkerSnapshot(b.executorId(),ManagedProtocol.Decimal.of(1),"source-"+id,"birth-"+id,"/fixture/"+id,ManagedProtocol.Decimal.of(1),"IDLE",List.of(),List.of(),"fixture");sources.add(source);closed.add(new RuntimeInstanceOperationService.ClosedWorker(source,true,true,true));
            if(!stopped)targets.add(new ManagedProtocol.WorkerSnapshot(b.executorId(),ManagedProtocol.Decimal.of(2),"target-"+id,"next-"+id,"/fixture/"+id,ManagedProtocol.Decimal.of(1),"IDLE",List.of(),List.of(),"fixture"));
        }
        if(!absent.isEmpty()) {var f=absent.get(0);jdbc.update("INSERT INTO dispatch(tenant_id,workitem_id,agent_id,executor_id,status,idempotency_key,owner_worker_generation,execution_epoch) VALUES(?,?,?,?,?,?,?,?)",auth.tenantId(),1L,9L,f.executorId().value(),"SUCCEEDED","stopped-history-"+request,1L,0L);assertThrows(IllegalStateException.class,()->ops.prepareWorkers(auth,request,1,closed,absent));jdbc.update("DELETE FROM dispatch WHERE tenant_id=? AND idempotency_key=?",auth.tenantId(),"stopped-history-"+request);jdbc.update("UPDATE executor SET observed_config_version=1 WHERE id=?",f.executorId().value());assertThrows(IllegalStateException.class,()->ops.prepareWorkers(auth,request,1,closed,absent));jdbc.update("UPDATE executor SET observed_config_version=NULL WHERE id=?",f.executorId().value());var forged=List.of(new RuntimeInstanceOperationService.UnstartedStopped(f.executorId(),ManagedProtocol.Decimal.of(2),f.configVersion()));assertThrows(IllegalStateException.class,()->ops.prepareWorkers(auth,request,1,closed,forged));}
        ops.prepareWorkers(auth,request,1,closed,absent);ops.prepareWorkers(auth,request,1,closed,absent);
        var sourceBoot=new ManagedProtocol.BootRecord(ManagedProtocol.Decimal.of(3),"a".repeat(64),null,new ManagedProtocol.BootPending(request,"a".repeat(64),"VERIFYING",sources),"CLOSED");var boot=new ManagedProtocol.BootRecord(ManagedProtocol.Decimal.of(4),"a".repeat(64),"a".repeat(64),new ManagedProtocol.BootPending(request,"a".repeat(64),"COMMITTED",sources),"CLOSED");
        return new RuntimeInstanceOperationService.CommitProof(request,ManagedProtocol.Decimal.of(1),new RuntimeInstanceOperationService.CandidateReceipt(request,"a".repeat(64),boot.revision(),boot,sources,closed,targets,sourceBoot,absent));
    }

    private void verifyR7BindingRetry(AnnotationConfigApplicationContext context,RuntimeInstanceService.AuthenticatedPrincipal principal,RuntimeReleaseController.SignedManifest original) throws Exception {
        var service=context.getBean(RuntimeInstanceService.class);var ops=context.getBean(RuntimeInstanceOperationService.class);var catalog=context.getBean(RuntimeReleaseController.class);var jdbc=new org.springframework.jdbc.core.JdbcTemplate(db);var dao=context.getBean(ExecutorDao.class);
        var registration=service.register(new RuntimeInstanceService.RegistrationRequest("r7-binding-retry","retry"),principal);var enrollment=service.exchange(service.authenticate(registration.registrationCredential()),"r7-retry-register","darwin","arm64");var manager=service.authenticate(enrollment.managerCredential());service.adoptManager(manager,0);
        var binding=new ExecutorDO();binding.setTenantId(7L);binding.setAgentId(9L);binding.setName("retry-worker");binding.setTokenRef("fixture-ref");binding.setClientKind("QODER_CLI");binding.setStatus("OFFLINE");dao.insert(binding);binding.setRuntimeInstanceId(manager.instanceId());binding.setManagementMode("managed");binding.setProviderId("qoder");binding.setDesiredState("RUNNING");binding.setWorkerGeneration(1L);assertEquals(1,dao.updateManagedFields(binding,null));jdbc.update("UPDATE runtime_instance SET desired_revision=1 WHERE id=?",manager.instanceId());
        service.reportInventory(manager,new RuntimeInstanceService.InventoryReport(1,1,"r2","DEGRADED","{}"));
        var requested=ops.requestUpgradeForBinding(binding,"r2");assertNotEquals("SUCCESS",requested.getStatus(),"heartbeat cannot fabricate a Shell commit");
        long version=0;for(String phase:List.of("STAGING","WAITING_FOR_IDLE","DRAINING","SWITCHING","VERIFYING"))ops.advance(manager,requested.getRequestId(),phase,version++,1);
        var initial=fixtureProof(ops,manager,requested.getRequestId(),"a".repeat(64));ops.confirmProof(manager,initial);
        service.reportInventory(manager,new RuntimeInstanceService.InventoryReport(1,1,"diagnostic-heartbeat-only","DEGRADED","{}"));
        assertEquals("SUCCESS",ops.requestUpgradeForBinding(binding,"r2").getStatus(),"accepted Shell receipt survives changed heartbeat diagnostics");
        var target=new RuntimeReleaseController.SignedManifest(1,"r7-retry-target","darwin","arm64",original.artifactURL(),"c".repeat(64),original.entrypoint(),1,original.keyId(),original.components(),original.signature());
        var changed=new RuntimeReleaseController.SignedManifest(1,"r7-policy-changed","darwin","arm64",original.artifactURL(),"d".repeat(64),original.entrypoint(),1,original.keyId(),original.components(),original.signature());
        doReturn(target).when(catalog).exact(target.releaseKey(),target.digest(),"darwin","arm64");doReturn(target).when(catalog).byRelease(target.releaseKey(),"darwin","arm64");
        try {
            when(catalog.recommended("darwin","arm64")).thenReturn(target);var first=ops.requestUpgradeForBinding(binding,null);var immutable=context.getBean(RuntimeInstanceOperationDao.class).findByRequest(7L,manager.instanceId(),first.getRequestId()).getFrozenInventory();
            when(catalog.recommended("darwin","arm64")).thenReturn(changed);
            assertEquals(first.getTaskId(),ops.requestUpgradeForBinding(binding,null).getTaskId(),"pending operation must retain its frozen recommendation");assertEquals(target.releaseKey(),ops.requestUpgradeForBinding(binding,target.releaseKey()).getTargetVersion());assertThrows(IllegalStateException.class,()->ops.requestUpgradeForBinding(binding,changed.releaseKey()));
            when(catalog.recommended("darwin","arm64")).thenReturn(target);
            var failed=new RuntimeInstanceOperationService.FailureReceipt(first.getRequestId(),1,"FAILED","a".repeat(64),initial.receipt().actualBootRecord(),List.of());assertEquals("FAILED",ops.confirmFailure(manager,failed).phase());
            var retry=ops.requestUpgradeForBinding(binding,null);assertNotEquals(first.getTaskId(),retry.getTaskId());assertNotEquals(first.getRequestId(),retry.getRequestId());assertTrue(retry.getRequestId().length()<=128);assertEquals(retry.getTaskId(),ops.requestUpgradeForBinding(binding,null).getTaskId());assertEquals(retry.getTaskId(),service.require(manager,false).getActiveOperationId());
            var plan=jdbc.queryForMap("EXPLAIN SELECT id FROM runtime_instance_operation FORCE INDEX(idx_runtime_operation) WHERE workspace_id=? AND runtime_instance_id=? ORDER BY id DESC LIMIT 1",7,manager.instanceId());assertEquals("idx_runtime_operation",plan.get("key"));assertFalse(Objects.toString(plan.get("Extra"),"").toLowerCase().contains("filesort"));
            assertEquals("FAILED",ops.requestOperation(manager,new RuntimeInstanceOperationService.OperationRequest(first.getRequestId(),"UPGRADE",target.releaseKey(),target.digest()),"darwin","arm64").getPhase());assertEquals(immutable,context.getBean(RuntimeInstanceOperationDao.class).findByRequest(7L,manager.instanceId(),first.getRequestId()).getFrozenInventory());
        } finally {when(catalog.recommended("darwin","arm64")).thenReturn(original);}
    }

    private void verifyR7Failures(AnnotationConfigApplicationContext context,RuntimeInstanceService.AuthenticatedPrincipal principal) throws Exception {
        var service=context.getBean(RuntimeInstanceService.class);var ops=context.getBean(RuntimeInstanceOperationService.class);var jdbc=new org.springframework.jdbc.core.JdbcTemplate(db);
        var registration=service.registerOnboarding(new RuntimeInstanceService.RegistrationRequest("r7-failure","R7"),principal,"r7-onboard");
        assertEquals(registration,service.registerOnboarding(new RuntimeInstanceService.RegistrationRequest("r7-failure","R7"),principal,"r7-onboard"));
        var initial=service.exchange(service.authenticate(registration.registrationCredential()),"r7-onboard","darwin","arm64");
        assertThrows(IllegalStateException.class,()->service.registerOnboarding(new RuntimeInstanceService.RegistrationRequest("r7-failure","R7"),principal,"r7-onboard"));
        var manager=service.authenticate(initial.managerCredential());service.adoptManager(manager,0);
        var request=new RuntimeInstanceOperationService.OperationRequest("r7-before","UPGRADE","r2","a".repeat(64));ops.requestOperation(manager,request,"darwin","arm64");
        var boot=new ManagedProtocol.BootRecord(ManagedProtocol.Decimal.of(0),"a".repeat(64),null,null,"CLOSED");
        var blocked=new RuntimeInstanceOperationService.FailureReceipt("r7-before",1,"BLOCKED","a".repeat(64),boot,List.of());
        assertEquals("BLOCKED",ops.confirmFailure(manager,blocked).phase());assertNotNull(service.require(manager,false).getActiveOperationId());
        var failed=new RuntimeInstanceOperationService.FailureReceipt("r7-before",1,"FAILED","a".repeat(64),boot,List.of());
        assertEquals("FAILED",ops.confirmFailure(manager,failed).phase());assertNull(service.require(manager,false).getActiveOperationId());assertEquals("FAILED",ops.confirmFailure(manager,failed).phase());assertThrows(IllegalStateException.class,()->ops.confirmFailure(manager,blocked));
        ops.requestOperation(manager,new RuntimeInstanceOperationService.OperationRequest("r7-half","UPGRADE","r2","a".repeat(64)),"darwin","arm64");long version=0;for(String phase:List.of("STAGING","WAITING_FOR_IDLE","DRAINING","SWITCHING","VERIFYING"))ops.advance(manager,"r7-half",phase,version++,1);
        var committed=new ManagedProtocol.BootRecord(ManagedProtocol.Decimal.of(2),"a".repeat(64),null,new ManagedProtocol.BootPending("r7-half","a".repeat(64),"COMMITTED",List.of()),"CLOSED");
        assertEquals("BLOCKED",ops.confirmFailure(manager,new RuntimeInstanceOperationService.FailureReceipt("r7-half",1,"FAILED","a".repeat(64),committed,List.of())).phase());
        assertThrows(IllegalStateException.class,()->ops.requestOperation(manager,new RuntimeInstanceOperationService.OperationRequest("r7-conflict","UPGRADE","r2","a".repeat(64)),"darwin","arm64"));
        var proof=new RuntimeInstanceOperationService.CommitProof("r7-half",ManagedProtocol.Decimal.of(1),new RuntimeInstanceOperationService.CandidateReceipt("r7-half","a".repeat(64),committed.revision(),committed,List.of(),List.of(),List.of(),new ManagedProtocol.BootRecord(ManagedProtocol.Decimal.of(1),null,null,new ManagedProtocol.BootPending("r7-half","a".repeat(64),"VERIFYING",List.of()),"CLOSED")));
        jdbc.execute("CREATE TRIGGER r7_half_commit BEFORE UPDATE ON runtime_instance FOR EACH ROW BEGIN IF OLD.active_operation_id IS NOT NULL AND NEW.active_operation_id IS NULL THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='R7 scoped injected release failure'; END IF; END");
        try {assertThrows(RuntimeException.class,()->ops.confirmProof(manager,proof));assertEquals("VERIFYING",ops.activeOperation(manager).getPhase());assertEquals(0L,service.require(manager,false).getCommitRevision());assertNotNull(service.require(manager,false).getActiveOperationId());}finally{jdbc.execute("DROP TRIGGER r7_half_commit");}
        var ack=ops.confirmProof(manager,proof);assertEquals(2,ack.controlFence().commitRevision().value());assertEquals(ack,ops.confirmProof(manager,proof));assertNull(service.require(manager,false).getActiveOperationId());
        // Real accepted closed empty-instance retirement is a current positive path;
        // OS/native facts here are simulated, not qualification of native closure.
        ops.requestOperation(manager,new RuntimeInstanceOperationService.OperationRequest("r7-stop","STOP","r2","a".repeat(64)),"darwin","arm64");version=0;for(String phase:List.of("STAGING","WAITING_FOR_IDLE","DRAINING"))ops.advance(manager,"r7-stop",phase,version++,1);
        var stop=new RuntimeInstanceOperationService.StopProof("r7-stop",ManagedProtocol.Decimal.of(1),"a".repeat(64),committed,List.of());assertEquals("COMMITTED",ops.confirmStop(manager,stop).phase());assertEquals("STOPPED",service.require(manager,false).getLifecycleState());assertEquals("COMMITTED",ops.confirmStop(manager,stop).phase());
        service.adoptManager(manager,1);
        assertThrows(IllegalStateException.class,()->ops.confirmStop(manager,stop));
        var newEpochStop=new RuntimeInstanceOperationService.StopProof(stop.requestId(),ManagedProtocol.Decimal.of(2),stop.sourceDigest(),stop.actualBootRecord(),stop.closedWorkers());
        assertEquals("COMMITTED",ops.confirmStop(manager,newEpochStop).phase());
        var newEpochFailure=new RuntimeInstanceOperationService.FailureReceipt(failed.requestId(),2,failed.outcome(),failed.sourceDigest(),failed.actualBootRecord(),failed.closedWorkers());
        assertEquals("FAILED",ops.confirmFailure(manager,newEpochFailure).phase());
        assertThrows(IllegalStateException.class,()->ops.confirmFailure(manager,failed));
    }

    private void complete(
            RuntimeInstanceOperationService ops,
            InstanceAuth auth,
            String request,
            String digest,
            String receipt) {
        long version = 0;
        for (String phase :
                List.of("STAGING", "WAITING_FOR_IDLE", "DRAINING", "SWITCHING", "VERIFYING"))
            ops.advance(auth, request, phase, version++, 2);
        var proof=fixtureProof(ops,auth,request,digest);
        if(!proof.receipt().closedWorkers().isEmpty()) {
            var actualReceipt=proof.receipt();var changed=new ArrayList<>(actualReceipt.closedWorkers());var first=changed.get(0);var w=first.source();
            var foreign=new ManagedProtocol.WorkerSnapshot(w.executorId(),w.generation(),w.unitId(),"foreign-source-birth",w.canonicalDataRoot(),w.storageRevision(),w.state(),w.executions(),w.pins(),w.proxyScope());changed.set(0,new RuntimeInstanceOperationService.ClosedWorker(foreign,true,true,true));
            var invalid=new RuntimeInstanceOperationService.CandidateReceipt(actualReceipt.txId(),actualReceipt.targetDigest(),actualReceipt.commitRevision(),actualReceipt.actualBootRecord(),actualReceipt.frozenInventory(),changed,actualReceipt.workers(),actualReceipt.sourceBootRecord());
            assertThrows(IllegalStateException.class,()->ops.confirmProof(auth,new RuntimeInstanceOperationService.CommitProof(request,proof.managerEpoch(),invalid)));
        }
        ops.confirmProof(auth,proof);
    }
    // Platform DB/receipt test: OS/native facts are explicit simulated Manager
    // evidence. Actual signed Shell/Worker qualification is a separate runtime run.
    private RuntimeInstanceOperationService.CommitProof fixtureProof(RuntimeInstanceOperationService ops,InstanceAuth auth,String request,String digest) {
        var jdbc=new org.springframework.jdbc.core.JdbcTemplate(db);
        var current=jdbc.queryForMap("SELECT commit_revision,manager_epoch FROM runtime_instance WHERE id=?",auth.instanceId());
        boolean initial=((Number)current.get("commit_revision")).longValue()==0;
        long revision=((Number)current.get("commit_revision")).longValue()+2,epoch=((Number)current.get("manager_epoch")).longValue();
        var op=ops.activeOperation(auth);var json=new com.fasterxml.jackson.databind.ObjectMapper();
        var sources=new ArrayList<ManagedProtocol.WorkerSnapshot>();var targets=new ArrayList<ManagedProtocol.WorkerSnapshot>();var closed=new ArrayList<RuntimeInstanceOperationService.ClosedWorker>();
        try {for(var binding:json.readTree(op.getFrozenInventory()).path("bindings")) {
            long id=Long.parseLong(binding.path("executorId").asText());long generation=jdbc.queryForObject("SELECT worker_generation FROM executor WHERE id=?",Long.class,id);
            var source=new ManagedProtocol.WorkerSnapshot(ManagedProtocol.Decimal.of(id),ManagedProtocol.Decimal.of(generation),"source-unit-"+id,"source-birth-"+generation,"/fixture/"+id,ManagedProtocol.Decimal.of(1),"ACTIVE",List.of(),List.of(),"fixture");
            if(!initial){sources.add(source);closed.add(new RuntimeInstanceOperationService.ClosedWorker(source,true,true,true));}
            targets.add(new ManagedProtocol.WorkerSnapshot(ManagedProtocol.Decimal.of(id),ManagedProtocol.Decimal.of(initial?generation:generation+1),"target-unit-"+id,"target-birth-"+(initial?generation:generation+1),"/fixture/"+id,ManagedProtocol.Decimal.of(1),"ACTIVE",List.of(),List.of(),"fixture"));
        }} catch(java.io.IOException e){throw new IllegalStateException(e);}
        if(!initial) {
            String previousReceipt=jdbc.queryForObject("SELECT receipt FROM runtime_instance_operation WHERE workspace_id=? AND runtime_instance_id=? AND operation_type='UPGRADE' AND phase='COMMITTED' ORDER BY id DESC LIMIT 1",String.class,auth.tenantId(),auth.instanceId());
            try {
                var accepted=json.treeToValue(json.readTree(previousReceipt).path("receipt").path("actualBootRecord"),ManagedProtocol.BootRecord.class);
                var diagnostic=new RuntimeInstanceOperationService.FailureReceipt(request,epoch,"BLOCKED",accepted.active(),accepted,List.of());
                assertEquals("BLOCKED",ops.confirmFailure(auth,diagnostic).phase());
                ops.prepareWorkers(auth,request,epoch,closed);
                assertEquals("BLOCKED",ops.confirmFailure(auth,diagnostic).phase());
                ops.prepareWorkers(auth,request,epoch,closed); // exact accepted preparation replay, no second generation increment
            } catch(java.io.IOException invalid){throw new IllegalStateException(invalid);}
        }
        String sourceDigest=initial?null:jdbc.queryForObject("SELECT target_digest FROM runtime_instance_operation WHERE workspace_id=? AND runtime_instance_id=? AND operation_type='UPGRADE' AND phase='COMMITTED' ORDER BY id DESC LIMIT 1",String.class,auth.tenantId(),auth.instanceId());
        var sourceBoot=new ManagedProtocol.BootRecord(ManagedProtocol.Decimal.of(revision-1),sourceDigest,null,new ManagedProtocol.BootPending(request,digest,"VERIFYING",sources),"CLOSED");
        var boot=new ManagedProtocol.BootRecord(ManagedProtocol.Decimal.of(revision),digest,sourceDigest,new ManagedProtocol.BootPending(request,digest,"COMMITTED",sources),"CLOSED");
        return new RuntimeInstanceOperationService.CommitProof(request,ManagedProtocol.Decimal.of(epoch),new RuntimeInstanceOperationService.CandidateReceipt(request,digest,boot.revision(),boot,sources,closed,targets,sourceBoot));
    }

    private AnnotationConfigApplicationContext context(SecretCrypto keys) throws Exception {
        var config = new org.apache.ibatis.session.Configuration();
        config.setMapUnderscoreToCamelCase(true);
        config.setDatabaseId("autowonder-source-aware");
        var factory = new SqlSessionFactoryBean();
        factory.setDataSource(db);
        factory.setConfiguration(config);
        factory.setMapperLocations(
                new ClassPathResource("mapping/RuntimeInstanceDao.xml"),
                new ClassPathResource("mapping/RuntimeInstanceOperationDao.xml"),
                new ClassPathResource("mapping/ExecutorDao.xml"),
                new ClassPathResource("mapping/ExecutorUpdateTaskDao.xml"));
        var template = new SqlSessionTemplate(factory.getObject());
        var context = new AnnotationConfigApplicationContext();
        context.register(Tx.class);
        context.registerBean(org.springframework.jdbc.core.JdbcTemplate.class,()->new org.springframework.jdbc.core.JdbcTemplate(db));
        context.registerBean(
                PlatformTransactionManager.class, () -> new DataSourceTransactionManager(db));
        context.registerBean(
                RuntimeInstanceDao.class, () -> template.getMapper(RuntimeInstanceDao.class));
        context.registerBean(
                RuntimeInstanceOperationDao.class,
                () -> template.getMapper(RuntimeInstanceOperationDao.class));
        context.registerBean(ExecutorDao.class, () -> template.getMapper(ExecutorDao.class));
        context.registerBean(
                ExecutorUpdateTaskDao.class, () -> template.getMapper(ExecutorUpdateTaskDao.class));
        context.registerBean(SecretCrypto.class, () -> keys);
        context.registerBean(TokenService.class, () -> mock(TokenService.class));
        context.registerBean(
                ManagedCompatibilityGate.class,
                () -> new ManagedCompatibilityGate(true, () -> true, Set.of("v1")));
        context.registerBean(RuntimeCredentialService.class, () -> new RuntimeCredentialService());
        context.registerBean(
                com.aliyun.autowonder.websocket.PresenceManager.class,
                () -> mock(com.aliyun.autowonder.websocket.PresenceManager.class));
        var release = mock(RuntimeReleaseController.class);
        var manifest =
                new RuntimeReleaseController.SignedManifest(
                        1,
                        "r2",
                        "darwin",
                        "arm64",
                        "http://127.0.0.1:1/artifact",
                        "a".repeat(64),
                        "runtime",
                        1,
                        "test",
                        List.of(
                                new RuntimeReleaseController.ComponentDigest(
                                        "runtime", "b".repeat(64))),
                        "test-signature");
        when(release.byRelease(anyString(), anyString(), anyString()))
                .thenThrow(new IllegalArgumentException("unknown release"));
        when(release.exact(anyString(), anyString(), anyString(), anyString()))
                .thenThrow(new IllegalArgumentException("unknown release"));
        when(release.recommended("darwin", "arm64")).thenReturn(manifest);
        doReturn(manifest).when(release).byRelease("r2", "darwin", "arm64");
        doReturn(manifest).when(release).exact("r2", "a".repeat(64), "darwin", "arm64");
        context.registerBean(RuntimeReleaseController.class, () -> release);
        context.registerBean(ProviderBindingPolicy.class);
        context.registerBean(RuntimeInstanceService.class);
        context.registerBean(RuntimeInstanceOperationService.class);
        context.refresh();
        return context;
    }

    private void script(byte[] bytes) throws Exception {
        try (var c = db.getConnection()) {
            ScriptUtils.executeSqlScript(
                    c, new EncodedResource(new ByteArrayResource(bytes), "UTF-8"));
        }
    }

    private SecretCrypto encryptedTestKeys() {
        return com.aliyun.autowonder.security.crypto.TestSecretCrypto.create();
    }
}
