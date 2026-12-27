package com.aliyun.autowonder.im;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Contract checks for the channel-settings table, its migration and the explicit upsert. */
class ImChannelSettingsMigrationTest {

    @Test
    void baseSchemaDeclaresPerProviderRobotSettings() throws Exception {
        String schema = Files.readString(Path.of("docs/autowonder-schema.sql"));

        assertTrue(schema.contains("CREATE TABLE IF NOT EXISTS `platform_im_channel_settings`"));
        assertTrue(schema.contains("`robot_mode`        VARCHAR(16) NOT NULL DEFAULT 'SPLIT'"));
        assertTrue(schema.contains("PRIMARY KEY (`provider`)"));
    }

    @Test
    void migrationIsIdempotentAndInheritsTheGroupLongConnectionMode() throws Exception {
        String migration = Files.readString(
                Path.of("docs/migration/V149__im_channel_robot_settings.sql"));

        assertTrue(migration.contains("CREATE TABLE IF NOT EXISTS"));
        assertTrue(migration.contains("INSERT IGNORE INTO `platform_im_channel_settings`"));
        assertTrue(migration.contains("c.`purpose` = 'GROUP_CHAT'"));
        assertTrue(migration.contains("'LONG_CONNECTION'"));
        assertFalse(migration.contains("DROP TABLE"));
        assertFalse(migration.contains("DELETE FROM"));
        assertFalse(migration.contains("ALTER TABLE `platform_im_channel_config`"));
    }

    @Test
    void atomicUpsertClearsStaleCredentialsWhileLegacyUpsertKeepsThem() throws Exception {
        String mapper = Files.readString(
                Path.of("src/main/resources/mapping/PlatformImChannelConfigDao.xml"));

        int explicitStart = mapper.indexOf("id=\"upsertExplicit\"");
        assertTrue(explicitStart > 0);
        String explicit = mapper.substring(explicitStart);
        assertTrue(explicit.contains("credential_ref = VALUES(credential_ref)"));
        assertTrue(mapper.contains("COALESCE(NULLIF(VALUES(credential_ref), ''), credential_ref)"));
    }

    @Test
    void upgradeAddsExplicitSaveAndSharedRebindMarkers() throws Exception {
        String migration = Files.readString(
                Path.of("docs/migration/V152__im_channel_explicit_saved_and_rebind.sql"));

        assertTrue(migration.contains("`explicit_saved`"));
        assertTrue(migration.contains("ALTER TABLE `feishu_robot_binding`"));
        assertTrue(migration.contains("ALTER TABLE `dingtalk_robot_binding`"));
        assertTrue(migration.contains("`needs_rebind`"));
        assertFalse(migration.contains("DROP TABLE"));
        assertFalse(migration.contains("DELETE FROM"));
        assertFalse(migration.contains("ALTER TABLE `platform_im_channel_config`"));
        // 二次执行必须安全：三条加列都以 information_schema 守卫包裹。
        assertTrue(migration.contains("FROM information_schema.COLUMNS"));
        assertEquals(3, countOf(migration, "PREPARE stmt FROM @ddl"));
        assertEquals(3, countOf(migration, "DEALLOCATE PREPARE stmt"));

        String schema = Files.readString(Path.of("docs/autowonder-schema.sql"));
        assertTrue(schema.contains("`explicit_saved`"));
        assertTrue(schema.contains("`needs_rebind`"));
    }

    private static int countOf(String text, String token) {
        int count = 0;
        for (int index = text.indexOf(token); index >= 0; index = text.indexOf(token, index + token.length())) {
            count++;
        }
        return count;
    }

    @Test
    void settingsMapperExposesLockingReadAndVersionBump() throws Exception {
        String mapper = Files.readString(
                Path.of("src/main/resources/mapping/ImChannelSettingsDao.xml"));

        assertTrue(mapper.contains("FOR UPDATE"));
        assertTrue(mapper.contains("version = version + 1"));
        assertTrue(mapper.contains("explicit_saved = 1"));
        assertTrue(mapper.contains("INSERT IGNORE"));
    }
}
