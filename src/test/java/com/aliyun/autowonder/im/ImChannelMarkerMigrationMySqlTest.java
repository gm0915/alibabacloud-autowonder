package com.aliyun.autowonder.im;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 用真实 MySQL 验证 V101：从尚未加列的旧结构连续执行两次都成功，三个标记列各只存在一份，
 * 且已有渠道设置与绑定行不被迁移改写（仅补默认值 0）。
 */
@Testcontainers(disabledWithoutDocker = true)
class ImChannelMarkerMigrationMySqlTest {

    private static final Path MIGRATION =
            Path.of("docs/migration/V152__im_channel_explicit_saved_and_rebind.sql");

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4.4")
            .withDatabaseName("im_channel_markers").withUsername("test").withPassword("test");

    static DataSource dataSource;
    static JdbcTemplate jdbc;

    @BeforeAll
    static void setup() throws Exception {
        dataSource = new DriverManagerDataSource(
                MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        jdbc = new JdbcTemplate(dataSource);
        createTable("platform_im_channel_settings");
        createTable("feishu_robot_binding");
        createTable("dingtalk_robot_binding");
        // 模拟 V101 之前的旧库：三个标记列尚不存在。
        jdbc.execute("ALTER TABLE `platform_im_channel_settings` DROP COLUMN `explicit_saved`");
        jdbc.execute("ALTER TABLE `feishu_robot_binding` DROP COLUMN `needs_rebind`");
        jdbc.execute("ALTER TABLE `dingtalk_robot_binding` DROP COLUMN `needs_rebind`");

        jdbc.update("INSERT INTO platform_im_channel_settings "
                + "(provider, robot_mode, subscription_mode, version) "
                + "VALUES ('FEISHU', 'SPLIT', 'LONG_CONNECTION', 7)");
        jdbc.update("INSERT INTO feishu_robot_binding "
                + "(tenant_id, binding_mode, app_id, credential_ref, agent_id) "
                + "VALUES (100, 'LEGACY', 'cli_legacy', 'cipher-feishu', 4)");
        jdbc.update("INSERT INTO dingtalk_robot_binding "
                + "(tenant_id, binding_mode, app_key, credential_ref, robot_code, agent_id) "
                + "VALUES (100, 'LEGACY', 'ak-legacy', 'cipher-dingtalk', 'robot-legacy', 3)");
    }

    @Test
    void migrationAddsBothMarkersAndRerunsWithoutDuplicateColumns() throws Exception {
        applyMigration();
        applyMigration();

        assertEquals(1, columnCount("platform_im_channel_settings", "explicit_saved"));
        assertEquals(1, columnCount("feishu_robot_binding", "needs_rebind"));
        assertEquals(1, columnCount("dingtalk_robot_binding", "needs_rebind"));
        for (String[] column : new String[][]{
                {"platform_im_channel_settings", "explicit_saved"},
                {"feishu_robot_binding", "needs_rebind"},
                {"dingtalk_robot_binding", "needs_rebind"}}) {
            Map<String, Object> definition = jdbc.queryForMap(
                    "SELECT DATA_TYPE, IS_NULLABLE, COLUMN_DEFAULT FROM information_schema.COLUMNS "
                            + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND COLUMN_NAME = ?",
                    column[0], column[1]);
            assertEquals("tinyint", definition.get("DATA_TYPE"));
            assertEquals("NO", definition.get("IS_NULLABLE"));
            assertEquals("0", definition.get("COLUMN_DEFAULT"));
        }

        Map<String, Object> settings = jdbc.queryForMap(
                "SELECT robot_mode, subscription_mode, version, explicit_saved "
                        + "FROM platform_im_channel_settings WHERE provider = 'FEISHU'");
        assertEquals("SPLIT", settings.get("robot_mode"));
        assertEquals("LONG_CONNECTION", settings.get("subscription_mode"));
        assertEquals(7, ((Number) settings.get("version")).intValue());
        assertEquals(0, ((Number) settings.get("explicit_saved")).intValue());

        Map<String, Object> feishu = jdbc.queryForMap(
                "SELECT credential_ref, needs_rebind FROM feishu_robot_binding WHERE app_id = 'cli_legacy'");
        assertEquals("cipher-feishu", feishu.get("credential_ref"));
        assertEquals(0, ((Number) feishu.get("needs_rebind")).intValue());

        Map<String, Object> dingtalk = jdbc.queryForMap(
                "SELECT robot_code, credential_ref, needs_rebind FROM dingtalk_robot_binding "
                        + "WHERE robot_code = 'robot-legacy'");
        assertEquals("cipher-dingtalk", dingtalk.get("credential_ref"));
        assertEquals(0, ((Number) dingtalk.get("needs_rebind")).intValue());
    }

    private static void applyMigration() throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            ScriptUtils.executeSqlScript(connection, new FileSystemResource(MIGRATION.toString()));
        }
    }

    private static int columnCount(String table, String column) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.COLUMNS "
                        + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND COLUMN_NAME = ?",
                Integer.class, table, column);
        return count == null ? 0 : count;
    }

    static void createTable(String name) throws Exception {
        String schema = Files.readString(Path.of("docs/autowonder-schema.sql"));
        String marker = "CREATE TABLE IF NOT EXISTS `" + name + "` (";
        int start = schema.indexOf(marker);
        assertTrue(start >= 0, "missing table " + name);
        int end = schema.indexOf(';', start) + 1;
        jdbc.execute(schema.substring(start, end));
    }
}
