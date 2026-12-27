package com.aliyun.autowonder.runtimeinstance;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.branding.PlatformBrandingService;
import com.aliyun.autowonder.executor.*;
import com.aliyun.autowonder.redis.RedisManager;
import com.aliyun.autowonder.websocket.*;

import org.junit.jupiter.api.Test;
import org.mockito.AdditionalAnswers;
import org.mybatis.spring.*;
import org.springframework.core.io.*;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.testcontainers.containers.MySQLContainer;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.GZIPInputStream;

/** Real legacy SQL before migration and bounded mixed-fleet sweep fairness after migration. */
class RuntimeUpgradeSweepMySqlTest {
    @Test
    void moreThanTwoPagesOfManagedRowsCannotStarveLegacyOrConsumeRetries() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                org.testcontainers.DockerClientFactory.instance().isDockerAvailable(),
                "Docker is required for real MySQL 8.4.4 integration semantics");
        try (var mysql =
                new MySQLContainer<>(
                                org.testcontainers.utility.DockerImageName.parse(
                                                System.getProperty(
                                                        "managed.mysql.image", "mysql:8.4.4"))
                                        .asCompatibleSubstituteFor("mysql"))
                        .withDatabaseName("p2_sweep")
                        .withUsername("test")
                        .withPassword("test")
                        .withCreateContainerCmdModifier(
                                c ->
                                        c.getHostConfig()
                                                .withMemory(768L * 1024 * 1024)
                                                .withNanoCPUs(1000000000L))) {
            mysql.start();
            var db =
                    new DriverManagerDataSource(
                            mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
            try (var in =
                            new GZIPInputStream(
                                    getClass()
                                            .getResourceAsStream(
                                                    "/runtime-managed/v081-schema.sql.gz"));
                    var connection = db.getConnection()) {
                ScriptUtils.executeSqlScript(
                        connection,
                        new EncodedResource(new ByteArrayResource(in.readAllBytes()), "UTF-8"));
            }
            var config = new org.apache.ibatis.session.Configuration();
            config.setMapUnderscoreToCamelCase(true);
            config.setDatabaseId("autowonder-source-aware");
            var bean = new SqlSessionFactoryBean();
            bean.setDataSource(db);
            bean.setConfiguration(config);
            bean.setMapperLocations(
                    new ClassPathResource("mapping/ExecutorDao.xml"),
                    new ClassPathResource("mapping/ExecutorUpdateTaskDao.xml"));
            var session = new SqlSessionTemplate(bean.getObject());
            var executors = session.getMapper(ExecutorDao.class);
            var realTasks = session.getMapper(ExecutorUpdateTaskDao.class);
            List<Long> ids = new ArrayList<>();
            String lastRequest = "fleet-450";
            for (int i = 0; i <= 450; i++) {
                var row = new ExecutorDO();
                row.setTenantId(7L);
                row.setAgentId(9L);
                row.setName("fleet-" + i);
                row.setTokenRef("legacy-fixture-ref");
                row.setClientKind("QODER_CLI");
                row.setStatus("OFFLINE");
                row.setLaunchConfig("{}");
                row.setConfigVersion(1);
                executors.insert(row);
                ids.add(row.getId());
                var task = new ExecutorUpdateTaskDO();
                task.setTenantId(7L);
                task.setExecutorId(row.getId());
                task.setRequestId("fleet-" + i);
                task.setCurrentVersion("0.1.63");
                task.setTargetVersion("0.2.200");
                task.setStatus("PENDING");
                task.setAttemptCount(2);
                task.setMaxAttempts(3);
                task.setSource("MANUAL");
                realTasks.insert(task);
            }
            long legacyId = ids.get(450);
            var now = new AtomicLong(System.currentTimeMillis());
            var tasks = mock(ExecutorUpdateTaskDao.class, AdditionalAnswers.delegatesTo(realTasks));
            doAnswer(a -> realTasks.listDeliverable(new Date(now.get()), a.getArgument(1)))
                    .when(tasks)
                    .listDeliverable(any(), anyInt());
            var registry = mock(ExecutorRegistry.class);
            when(registry.isOnline(legacyId)).thenReturn(true);
            var presence = mock(PresenceManager.class);
            when(presence.supportsProtocolFeature(eq(legacyId), anyString())).thenReturn(true);
            when(presence.currentVersion(legacyId)).thenReturn("0.1.63");
            var redis = mock(RedisManager.class);
            var branding = mock(PlatformBrandingService.class);
            when(branding.recommendedRuntimeVersion()).thenReturn("0.2.200");
            var service =
                    new ExecutorUpdateService(
                            executors,
                            tasks,
                            registry,
                            presence,
                            redis,
                            mock(SessionRegistry.class),
                            branding,
                            true);
            var releases = mock(RuntimeReleaseController.class);
            var disabled =
                    new RuntimeInstanceService(
                            mock(RuntimeInstanceDao.class),
                            executors,
                            new RuntimeCredentialService(),
                            com.aliyun.autowonder.security.crypto.TestSecretCrypto.create(),
                            mock(TokenService.class),
                            new ManagedCompatibilityGate(false, () -> false, Set.of()),
                            presence,
                            releases);
            ReflectionTestUtils.setField(
                    service,
                    "runtimeOperations",
                    new RuntimeInstanceOperationService(
                            mock(RuntimeInstanceDao.class),
                            mock(RuntimeInstanceOperationDao.class),
                            disabled,
                            releases));
            // Same untouched SQL executes on V081: no management columns/table are available.
            assertFalse(new ManagedSchemaCapability().detect(db));
            for (int round = 0; round < 3; round++) {
                now.set(System.currentTimeMillis() + round * 600000L);
                service.scanAndDeliver();
                if (round < 2) assertNull(realTasks.findByRequestId(lastRequest).getDeliveredAt());
            }
            assertNotNull(realTasks.findByRequestId(lastRequest).getDeliveredAt());
            clearInvocations(redis);
            for (String migration :
                    List.of(
                            "V135__runtime_instance_foundation.sql",
                            "V138__runtime_instance_control.sql"))
                try (var c = db.getConnection()) {
                    ScriptUtils.executeSqlScript(
                            c,
                            new EncodedResource(
                                    new ByteArrayResource(
                                            Files.readAllBytes(
                                                    Path.of("docs/migration/" + migration))),
                                    "UTF-8"));
                }
            try (var c = db.getConnection();
                    var statement = c.createStatement()) {
                statement.executeUpdate(
                        "UPDATE executor_update_task SET next_attempt_at=NULL,delivered_at=NULL,attempt_count=2,status='PENDING'");
                statement.executeUpdate(
                        "UPDATE executor SET management_mode='managed',runtime_instance_id=1 WHERE id<"
                                + legacyId);
            }
            // Each simulated round advances 10 minutes: even already-postponed managed rows are due
            // again, but the original legacy deadline sorts before those rewritten deadlines.
            for (int round = 0; round < 3; round++) {
                now.set(System.currentTimeMillis() + round * 600000L);
                service.scanAndDeliver();
                if (round < 2) assertNull(realTasks.findByRequestId(lastRequest).getDeliveredAt());
            }
            assertNotNull(realTasks.findByRequestId(lastRequest).getDeliveredAt());
            try (var c = db.getConnection();
                    var q = c.createStatement();
                    var rows =
                            q.executeQuery(
                                    "SELECT COUNT(*) FROM executor_update_task WHERE attempt_count<>2 OR status<>'PENDING'")) {
                assertTrue(rows.next());
                assertEquals(0, rows.getInt(1));
            }
            var frame = org.mockito.ArgumentCaptor.forClass(String.class);
            verify(redis, times(1))
                    .publish(eq(WsDispatchTransport.BROADCAST_CHANNEL), frame.capture());
            var json = com.aliyun.autowonder.json.JSONObject.parseObject(frame.getValue());
            assertEquals(legacyId, json.getLongValue("executorId"));
            assertEquals("EXECUTOR_UPGRADE", json.getString("type"));
            assertEquals(Boolean.TRUE, json.get("resultReceiptAck"));
            assertNull(realTasks.findByRequestId("fleet-0").getDeliveredAt());
        }
    }
}
