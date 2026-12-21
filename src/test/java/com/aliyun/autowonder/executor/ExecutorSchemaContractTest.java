package com.aliyun.autowonder.executor;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExecutorSchemaContractTest {

    private static final Path CANONICAL_SCHEMA = Path.of("docs/autowonder-schema.sql");
    private static final Path HOSTNAME_MIGRATION =
            Path.of("docs/migration/V083__executor_last_connect_hostname.sql");
    private static final Path LAUNCH_CONFIG_MIGRATION =
            Path.of("docs/migration/V056__executor_launch_config.sql");

    @Test
    void canonicalSchemaStoresTheLaunchConfigWithAnOptimisticLockVersion() throws Exception {
        String schema = Files.readString(CANONICAL_SCHEMA);

        // The database is the only source of the launch config, so both columns must stay in the canonical schema.
        assertTrue(schema.contains("`launch_config`  JSON            NULL"),
                "executor table must contain launch_config JSON NULL");
        assertTrue(schema.contains("`config_version` INT             NOT NULL DEFAULT 1"),
                "executor table must contain config_version INT NOT NULL DEFAULT 1");
    }

    @Test
    void qcaEncryptedCredentialColumnIsNullableAdditiveAndNotAMappedUserField() throws Exception {
        String schema=Files.readString(CANONICAL_SCHEMA);
        String migration=Files.readString(Path.of("docs/migration/V134__qca_binding_credentials.sql"));
        assertTrue(schema.contains("`provider_credential_ref` TEXT NULL"));
        assertTrue(schema.contains("CREATE TABLE IF NOT EXISTS `qca_binding_provision`"));
        assertTrue(migration.contains("ADD COLUMN provider_credential_ref TEXT NULL"));
        assertTrue(migration.contains("information_schema.COLUMNS"));
        assertTrue(migration.contains("PRIMARY KEY (tenant_id, runtime_instance_id, request_id)"));
        String guard=Files.readString(Path.of("src/main/java/com/aliyun/autowonder/runtimeinstance/QcaSchemaCapability.java"));
        assertTrue(guard.contains("provider_credential_ref"));
        String sharedGuard=Files.readString(Path.of("src/main/java/com/aliyun/autowonder/runtimeinstance/ManagedSchemaCapability.java"));
        assertFalse(sharedGuard.contains("provider_credential_ref"), "Local managed runtimes must not require QCA migration");
        org.junit.jupiter.api.Assertions.assertFalse(java.util.Arrays.stream(ExecutorDO.class.getDeclaredFields()).anyMatch(f->f.getName().equals("providerCredentialRef")));
        org.junit.jupiter.api.Assertions.assertFalse(java.util.Arrays.stream(com.aliyun.autowonder.executor.dto.ExecutorVO.class.getDeclaredFields()).anyMatch(f->f.getName().equals("providerCredentials")));
    }

    @Test
    void launchConfigMigrationDefaultsTheVersionToOne() throws Exception {
        assertTrue(Files.exists(LAUNCH_CONFIG_MIGRATION), "V056 migration must exist");
        String sql = Files.readString(LAUNCH_CONFIG_MIGRATION);

        assertTrue(sql.contains("ADD COLUMN `launch_config` JSON NULL"),
                "migration must add launch_config as a nullable JSON column");
        // The insert statement omits config_version, so the first update can carry version=1 only if this holds.
        assertTrue(sql.contains("ADD COLUMN `config_version` INT NOT NULL DEFAULT 1"),
                "migration must add config_version with DEFAULT 1");
    }

    @Test
    void canonicalSchemaContainsLastConnectIpColumn() throws Exception {
        String schema = Files.readString(CANONICAL_SCHEMA);
        assertTrue(schema.contains("`last_connect_ip` VARCHAR(64)"),
                "executor table must contain last_connect_ip VARCHAR(64)");
    }


    @Test
    void canonicalSchemaContainsLastConnectHostnameColumn() throws Exception {
        String schema = Files.readString(CANONICAL_SCHEMA);
        assertTrue(schema.contains("`last_connect_hostname` VARCHAR(128)"),
                "executor table must contain last_connect_hostname VARCHAR(128)");
    }

    @Test
    void migrationAddsLastConnectHostnameAfterLastConnectIp() throws Exception {
        assertTrue(Files.exists(HOSTNAME_MIGRATION), "V064 migration must exist");
        String sql = Files.readString(HOSTNAME_MIGRATION);
        assertTrue(sql.contains("VARCHAR(128)"), "migration must use VARCHAR(128)");
        assertTrue(sql.contains("AFTER `last_connect_ip`"),
                "migration must place column AFTER last_connect_ip");
    }
}
