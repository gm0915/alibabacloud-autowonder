package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.runtimeinstance.ManagedCompatibilityGate;
import com.aliyun.autowonder.runtimeinstance.ManagedProtocol.*;
import com.aliyun.autowonder.security.crypto.SecretCrypto;
import com.aliyun.autowonder.setting.SystemSettingDao;
import com.aliyun.autowonder.tenant.TenantInterceptor;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class ManagedExecutionGrantKeySourceTest {
    private static final InstanceRef INSTANCE = new InstanceRef("installation", Decimal.of(10), Decimal.of(7), Decimal.of(7));
    private static final ExecutionFence FENCE = new ExecutionFence(Decimal.of(20), Decimal.of(3), Decimal.of(5), Decimal.of(30), null, Decimal.of(1));

    @Test void productionEnvelopeSurvivesReloadAndRejectsAnotherMasterKey() throws Exception {
        var db = new Database();
        var crypto = com.aliyun.autowonder.security.crypto.TestSecretCrypto.create();
        var gate = new ManagedCompatibilityGate(true, () -> true, Set.of("v1"));
        var first = new ManagedExecutionSigningKey(db.dao, crypto, gate, db.manager).load();
        var stored = db.dao.findByUk(0L, "RUNTIME_CONTROL", "execution-signing-v1").getCredentialRef();
        assertTrue(stored.startsWith("enc:v1:"));
        assertArrayEquals(first, new ManagedExecutionSigningKey(db.dao, crypto, gate, db.manager).load());
        var wrongKey = com.aliyun.autowonder.security.crypto.TestSecretCrypto.create();
        assertThrows(ManagedCompatibilityGate.Unavailable.class,
                () -> new ManagedExecutionSigningKey(db.dao, wrongKey, gate, db.manager).load());
        assertEquals(stored, db.dao.findByUk(0L, "RUNTIME_CONTROL", "execution-signing-v1").getCredentialRef());
    }

    @Test void springProductionConstructorIssuesWithoutAConfiguredFileAndSharesAcrossRestart() throws Exception {
        var db = new Database();
        try (var first = context(db); var second = context(db)) {
            verifyNoInteractions(db.kc);
            assertEquals(0, db.jdbc.queryForObject("SELECT COUNT(*) FROM system_setting", Integer.class));
            var signer = first.getBean(ManagedExecutionGrant.class);
            var proof = assertDoesNotThrow(() -> signer.issue(INSTANCE, FENCE, "reservation", Instant.now().plusSeconds(60)));
            assertEquals(INSTANCE, second.getBean(ManagedExecutionGrant.class).verify(proof).instanceRef());
            try (var restarted = context(db)) {
                assertEquals(FENCE, restarted.getBean(ManagedExecutionGrant.class).verify(proof).grant().fence());
            }
            assertEquals(1, db.jdbc.queryForObject("SELECT COUNT(*) FROM system_setting", Integer.class));
        }
    }

    @Test void encryptedGlobalRowIsImmutableAndColdResultVerificationLoadsCurrentKid() throws Exception {
        var db = new Database();
        var origin = new ManagedResultOrigin(INSTANCE, FENCE,
                new ExecutionOwnershipService.ExecutionScope("reservation", "/task30", "operation30"),
                Decimal.of(42), "a".repeat(64), "b".repeat(64));
        try (var first = context(db); var cold = context(db)) {
            String capsule = first.getBean(ManagedExecutionGrant.class).issueResultOrigin(origin);
            assertEquals(origin, cold.getBean(ManagedExecutionGrant.class).verifyResultOrigin(capsule));
            var row = db.dao.findByUk(0L, "RUNTIME_CONTROL", "execution-signing-v1");
            assertEquals(1, row.getIsSecret());
            assertNull(row.getValueJson());
            assertEquals(0L, row.getCreatorId());
            assertEquals(0L, row.getModifierId());
            assertTrue(row.getCredentialRef().startsWith("enc:v1:"));
            var plain = org.mockito.ArgumentCaptor.forClass(String.class);
            verify(db.kc).encrypt(plain.capture());
            assertEquals(32, java.util.Base64.getDecoder().decode(plain.getValue()).length);
            String ref = row.getCredentialRef();
            source(db).load();
            assertEquals(ref, db.dao.findByUk(0L, "RUNTIME_CONTROL", "execution-signing-v1").getCredentialRef());
            verify(db.kc, times(1)).encrypt(anyString());
            assertThrows(SecurityException.class, () -> cold.getBean(ManagedExecutionGrant.class).verify(
                    new ExecutionGrant(FENCE, Instant.now().plusSeconds(60).toString(), capsule)));
        }
    }

    @Test void maintenanceMetadataDoesNotBlockThePersistedSigningKey() throws Exception {
        var db = new Database();
        byte[] original = source(db).load();
        db.jdbc.update("UPDATE system_setting SET creator_id=101,modifier_id=102 WHERE tenant_id=0 AND setting_group='RUNTIME_CONTROL' AND setting_key='execution-signing-v1'");
        assertArrayEquals(original, source(db).load());
        verify(db.kc, times(1)).encrypt(anyString());
    }

    @Test void resultVerificationRechecksTheMapWhenAnotherCallPublishesTheKeyDuringLookup() throws Exception {
        var db = new Database();
        var origin = new ManagedResultOrigin(INSTANCE, FENCE,
                new ExecutionOwnershipService.ExecutionScope("reservation", "/task30", "operation30"), null, null, "b".repeat(64));
        try (var first = context(db); var cold = context(db)) {
            String capsule = first.getBean(ManagedExecutionGrant.class).issueResultOrigin(origin);
            var verifier = cold.getBean(ManagedExecutionGrant.class);
            var publishOnce = new java.util.concurrent.atomic.AtomicBoolean();
            // Deterministically interleave publication after the first map lookup and
            // before the verifier reads the volatile current key.
            var map = new java.util.concurrent.ConcurrentHashMap<String, byte[]>() {
                @Override public byte[] get(Object kid) {
                    byte[] beforePublication = super.get(kid);
                    if (publishOnce.compareAndSet(false, true)) verifier.issueResultOrigin(origin);
                    return beforePublication;
                }
            };
            org.springframework.test.util.ReflectionTestUtils.setField(verifier, "resultVerificationKeys", map);
            assertEquals(origin, assertDoesNotThrow(() -> verifier.verifyResultOrigin(capsule)));
        }
    }

    @Test void concurrentIndependentInitializersReadTheSameDatabaseWinner() throws Exception {
        var db = new Database();
        var barrier = new java.util.concurrent.CyclicBarrier(2);
        when(db.kc.encrypt(anyString())).thenAnswer(call -> {
            String ref = db.encrypt(call.getArgument(0));
            barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
            return ref;
        });
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> source(db).load());
            var second = pool.submit(() -> source(db).load());
            byte[] winner = first.get(15, java.util.concurrent.TimeUnit.SECONDS);
            assertTrue(java.util.Arrays.equals(winner, second.get(15, java.util.concurrent.TimeUnit.SECONDS)), "replicas must use the persisted winner");
            assertTrue(java.util.Arrays.equals(winner, source(db).load()), "restart must use the persisted winner");
            assertEquals(1, db.jdbc.queryForObject("SELECT COUNT(*) FROM system_setting", Integer.class));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test void sharedSourcePreservesNativeIdentityAndPurposeSeparation() throws Exception {
        var db = new Database();
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var fixture = json.readTree(getClass().getResourceAsStream("/native-transport/v1.json"));
        var ref = json.treeToValue(fixture.path("claims").path("nativeLifetimeRef"), NativeTransportProtocol.NativeLifetimeRef.class);
        try (var first = context(db); var cold = context(db)) {
            var signer = first.getBean(ManagedExecutionGrant.class);
            var verifier = cold.getBean(ManagedExecutionGrant.class);
            var permit = signer.issueNativeTransport(ref);
            assertEquals(ref, verifier.verifyNativeTransportIdentity(ref, permit.identitySeal()));
            assertThrows(SecurityException.class, () -> verifier.verifyResultOrigin(permit.identitySeal()));
            assertThrows(SecurityException.class, () -> verifier.verify(new ExecutionGrant(FENCE, permit.expiresAt(), permit.identitySeal())));
            assertThrows(SecurityException.class, () -> verifier.verifyNativeTransportIdentity(ref,
                    permit.identitySeal().replace("awnt1.", "awex1.")));
            verify(db.kc, times(1)).encrypt(anyString());
        }
    }

    @Test void concurrentCallsOnOneSpringSignerInitializeOnlyOnce() throws Exception {
        var db = new Database();
        try (var context = context(db)) {
            var signer = context.getBean(ManagedExecutionGrant.class);
            var pool = java.util.concurrent.Executors.newFixedThreadPool(4);
            try {
                var work = new java.util.ArrayList<java.util.concurrent.Callable<ExecutionGrant>>();
                for (int i = 0; i < 8; i++) work.add(() -> signer.issue(INSTANCE, FENCE, "reservation", Instant.now().plusSeconds(60)));
                for (var result : pool.invokeAll(work)) assertEquals(INSTANCE, signer.verify(result.get()).instanceRef());
                verify(db.kc, times(1)).encrypt(anyString());
            } finally {
                pool.shutdownNow();
            }
        }
    }

    @Test void secretCryptoWorkRunsOutsideSettingsTransactions() throws Exception {
        var db = new Database();
        when(db.kc.encrypt(anyString())).thenAnswer(call -> {
            assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            return db.encrypt(call.getArgument(0));
        });
        when(db.kc.decrypt(anyString())).thenAnswer(call -> {
            assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            return db.encrypted.get(call.getArgument(0));
        });
        assertEquals(32, source(db).load().length);
    }

    @Test void keyCreationSurvivesAmbientBusinessRollbackAndRestoresTenantContext() throws Exception {
        var db = new Database();
        var context = com.aliyun.autowonder.context.AutoWonderContext.get();
        context.setCurrentWorkspaceId(7L);
        try {
            var tx = new org.springframework.transaction.support.TransactionTemplate(db.manager);
            assertThrows(IllegalStateException.class, () -> tx.execute(status -> {
                source(db).load();
                assertEquals(7L, context.getCurrentWorkspaceId());
                throw new IllegalStateException("business failure");
            }));
            assertEquals(1, db.jdbc.queryForObject("SELECT COUNT(*) FROM system_setting", Integer.class));
            source(db).load();
            verify(db.kc, times(1)).encrypt(anyString());
            assertEquals(7L, context.getCurrentWorkspaceId());
        } finally {
            com.aliyun.autowonder.context.AutoWonderContext.destroy();
        }
    }

    @Test void explicitFileTakesPrecedenceAndInvalidConfiguredFilesNeverConsultDatabase() throws Exception {
        var db = new Database();
        var path = java.nio.file.Files.createTempFile("execution-test-", ".key");
        try {
            byte[] fileKey = new byte[32];
            new java.security.SecureRandom().nextBytes(fileKey);
            java.nio.file.Files.write(path, fileKey);
            var signer = new ManagedExecutionGrant(path.toString(), "", source(db));
            var proof = signer.issue(INSTANCE, FENCE, "reservation", Instant.now().plusSeconds(60));
            assertEquals(INSTANCE, new ManagedExecutionGrant(path.toString(), "").verify(proof).instanceRef());
            java.nio.file.Files.write(path, new byte[0]);
            assertThrows(IllegalArgumentException.class, () -> new ManagedExecutionGrant(path.toString(), "", source(db)));
            assertThrows(ManagedCompatibilityGate.Unavailable.class,
                    () -> new ManagedExecutionGrant(path + ".missing", "", source(db)));
            verifyNoInteractions(db.kc);
            assertEquals(0, db.jdbc.queryForObject("SELECT COUNT(*) FROM system_setting", Integer.class));
        } finally {
            java.nio.file.Files.deleteIfExists(path);
        }
    }

    @Test void disabledManagedModeDoesNotTouchStorageAtBootOrOnAttempt() throws Exception {
        var db = new Database();
        var disabled = new ManagedExecutionSigningKey(db.dao, db.kc,
                new ManagedCompatibilityGate(false, () -> true, Set.of("v1")), db.manager);
        var signer = new ManagedExecutionGrant("", "", disabled);
        assertThrows(ManagedCompatibilityGate.Unavailable.class,
                () -> signer.issue(INSTANCE, FENCE, "reservation", Instant.now().plusSeconds(60)));
        verifyNoInteractions(db.kc);
        assertEquals(0, db.jdbc.queryForObject("SELECT COUNT(*) FROM system_setting", Integer.class));
    }

    @Test void retainedOldResultKeyWorksWithoutLoadingUnavailableCurrentSource() throws Exception {
        var db = new Database();
        var origin = new ManagedResultOrigin(INSTANCE, FENCE,
                new ExecutionOwnershipService.ExecutionScope("reservation", "/task30", "operation30"), null, null, "b".repeat(64));
        var path = java.nio.file.Files.createTempFile("retained-test-", ".key");
        try {
            byte[] old = new byte[32];
            new java.security.SecureRandom().nextBytes(old);
            java.nio.file.Files.write(path, old);
            String capsule = new ManagedExecutionGrant(path.toString(), "").issueResultOrigin(origin);
            var disabled = new ManagedExecutionSigningKey(db.dao, db.kc,
                    new ManagedCompatibilityGate(false, () -> true, Set.of("v1")), db.manager);
            assertEquals(origin, new ManagedExecutionGrant("", path.toString(), disabled).verifyResultOrigin(capsule));
            assertEquals(origin, new ManagedExecutionGrant("", path.toString()).verifyResultOrigin(capsule));
            verifyNoInteractions(db.kc);
        } finally {
            java.nio.file.Files.deleteIfExists(path);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"plaintext", "empty", "nonsecret", "json", "deleted", "malformed", "short", "long", "noncanonical", "null", "kc-failure"})
    void invalidExistingRowFailsClosedWithoutReplacement(String defect) throws Exception {
        var db = new Database();
        String ref = "enc:v1:test-ciphertext";
        int secret = 1, deleted = 0;
        String json = null;
        String plain = java.util.Base64.getEncoder().encodeToString(new byte[32]);
        switch (defect) {
            case "plaintext" -> ref = plain;
            case "empty" -> ref = "enc:v1:";
            case "nonsecret" -> secret = 0;
            case "json" -> json = "{}";
            case "deleted" -> deleted = 1;
            case "malformed" -> plain = "not-base64!";
            case "short" -> plain = java.util.Base64.getEncoder().encodeToString(new byte[31]);
            case "long" -> plain = java.util.Base64.getEncoder().encodeToString(new byte[33]);
            case "noncanonical" -> plain = plain.substring(0, plain.length() - 1);
            case "null" -> plain = null;
        }
        db.jdbc.update("INSERT INTO system_setting(tenant_id,setting_group,setting_key,is_secret,value_json,credential_ref,creator_id,modifier_id,is_deleted) VALUES(0,'RUNTIME_CONTROL','execution-signing-v1',?,?,?,?,0,?)", secret, json, ref, 0L, deleted);
        when(db.kc.decrypt(ref)).thenReturn(plain);
        if (defect.equals("kc-failure")) when(db.kc.decrypt(ref)).thenThrow(new IllegalStateException("unreadable"));
        assertThrows(ManagedCompatibilityGate.Unavailable.class, () -> source(db).load());
        assertEquals(ref, db.jdbc.queryForObject("SELECT credential_ref FROM system_setting", String.class));
        assertEquals(deleted, db.jdbc.queryForObject("SELECT is_deleted FROM system_setting", Integer.class));
        if (!defect.equals("deleted")) verify(db.kc, never()).encrypt(anyString());
        assertEquals(1, db.jdbc.queryForObject("SELECT COUNT(*) FROM system_setting", Integer.class));
    }

    @Test void databaseAndSecretCryptoFailuresAreSanitizedAndNeverFallback() throws Exception {
        var db = new Database();
        var broken = mock(SystemSettingDao.class);
        when(broken.findByUk(0L, "RUNTIME_CONTROL", "execution-signing-v1")).thenThrow(new IllegalStateException("sensitive upstream diagnostic"));
        var source = new ManagedExecutionSigningKey(broken, db.kc,
                new ManagedCompatibilityGate(true, () -> true, Set.of("v1")), db.manager);
        var failure = assertThrows(ManagedCompatibilityGate.Unavailable.class, source::load);
        assertEquals("execution signing key unavailable", failure.getMessage());
        assertNull(failure.getCause());
        verify(broken, never()).insertIfAbsent(any());
        verifyNoInteractions(db.kc);
        when(db.kc.encrypt(anyString())).thenReturn("plaintext");
        assertThrows(ManagedCompatibilityGate.Unavailable.class, () -> source(db).load());
        assertEquals(0, db.jdbc.queryForObject("SELECT COUNT(*) FROM system_setting", Integer.class));
        when(db.kc.encrypt(anyString())).thenThrow(new IllegalStateException("unavailable"));
        assertThrows(ManagedCompatibilityGate.Unavailable.class, () -> source(db).load());
        assertEquals(0, db.jdbc.queryForObject("SELECT COUNT(*) FROM system_setting", Integer.class));
    }

    @Test void failedInsertOrMissingReadbackCannotBecomeAnEphemeralSigningKey() throws Exception {
        var db = new Database();
        var dao = mock(SystemSettingDao.class);
        var source = new ManagedExecutionSigningKey(dao, db.kc,
                new ManagedCompatibilityGate(true, () -> true, Set.of("v1")), db.manager);
        when(dao.insertIfAbsent(any())).thenThrow(new IllegalStateException("database unavailable"));
        assertThrows(ManagedCompatibilityGate.Unavailable.class, source::load);
        doReturn(0).when(dao).insertIfAbsent(any());
        assertThrows(ManagedCompatibilityGate.Unavailable.class, source::load);
        verify(dao, never()).insert(any());
        assertEquals(0, db.jdbc.queryForObject("SELECT COUNT(*) FROM system_setting", Integer.class));
    }

    @Test void userSettingApiCannotReadOrEditTheProtectedNamespace() throws Exception {
        var db = new Database();
        var api = new com.aliyun.autowonder.setting.SystemSettingService(db.dao, db.kc,
                mock(com.aliyun.autowonder.im.PlatformImChannelConfigService.class));
        assertThrows(com.aliyun.autowonder.common.error.BizException.class, () -> api.listByGroup("RUNTIME_CONTROL", 0));
        assertThrows(com.aliyun.autowonder.common.error.BizException.class, () -> api.getDecryptedValue("RUNTIME_CONTROL", "execution-signing-v1", 0));
        assertThrows(com.aliyun.autowonder.common.error.BizException.class, () -> api.updateGroup("RUNTIME_CONTROL",
                new com.aliyun.autowonder.setting.dto.UpdateSettingsRequest(), 0, 7));
        verifyNoInteractions(db.kc);
    }

    private static ManagedExecutionSigningKey source(Database db) {
        return new ManagedExecutionSigningKey(db.dao, db.kc,
                new ManagedCompatibilityGate(true, () -> true, Set.of("v1")), db.manager);
    }

    private static AnnotationConfigApplicationContext context(Database db) {
        var context = new AnnotationConfigApplicationContext();
        context.registerBean(SystemSettingDao.class, () -> db.dao);
        context.registerBean(SecretCrypto.class, () -> db.kc);
        context.registerBean(PlatformTransactionManager.class, () -> db.manager);
        context.registerBean(ManagedCompatibilityGate.class, () -> new ManagedCompatibilityGate(true, () -> true, Set.of("v1")));
        context.register(ManagedExecutionSigningKey.class, ManagedExecutionGrant.class);
        context.refresh();
        return context;
    }

    private static final class Database {
        final DriverManagerDataSource ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        final JdbcTemplate jdbc = new JdbcTemplate(ds);
        final DataSourceTransactionManager manager = new DataSourceTransactionManager(ds);
        final SecretCrypto kc = mock(SecretCrypto.class);
        final SystemSettingDao dao;
        final ConcurrentHashMap<String, String> encrypted = new ConcurrentHashMap<>();

        String encrypt(String plain) {
            String ref = "enc:v1:" + UUID.randomUUID();
            encrypted.put(ref, plain);
            return ref;
        }

        Database() throws Exception {
            jdbc.execute("CREATE TABLE system_setting (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT NOT NULL, setting_group VARCHAR(64) NOT NULL, setting_key VARCHAR(128) NOT NULL, value_json CLOB, is_secret INT, credential_ref VARCHAR(2048), creator_id BIGINT, modifier_id BIGINT, is_deleted INT DEFAULT 0, gmt_create TIMESTAMP DEFAULT CURRENT_TIMESTAMP, gmt_modified TIMESTAMP DEFAULT CURRENT_TIMESTAMP, UNIQUE(tenant_id,setting_group,setting_key))");
            var factory = new SqlSessionFactoryBean();
            factory.setDataSource(ds);
            factory.setMapperLocations(new ClassPathResource("mapping/SystemSettingDao.xml"));
            factory.setPlugins(new TenantInterceptor());
            dao = new SqlSessionTemplate(factory.getObject()).getMapper(SystemSettingDao.class);
            when(kc.encrypt(anyString())).thenAnswer(call -> encrypt(call.getArgument(0)));
            when(kc.decrypt(anyString())).thenAnswer(call -> encrypted.get(call.getArgument(0)));
        }
    }
}
