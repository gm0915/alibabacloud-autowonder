package com.aliyun.autowonder.branding;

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
import java.sql.Connection;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 用真实 MySQL 旧库验证 V108：只收敛从未保存过的橙色种子行，已保存配色与软删除行不变，
 * 列默认值切换到产品默认蓝，重复执行无二次修改。
 */
@Testcontainers(disabledWithoutDocker = true)
class PlatformBrandingDefaultThemeMigrationMySqlTest {

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4.4")
            .withDatabaseName("branding_migration").withUsername("test").withPassword("test");

    static DataSource dataSource;
    static JdbcTemplate jdbc;

    @BeforeAll
    static void setup() {
        dataSource = new DriverManagerDataSource(
                MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        jdbc = new JdbcTemplate(dataSource);
        // 模拟 V108 之前的旧库：列默认值与种子行仍是 V027 的橙色。
        jdbc.execute("CREATE TABLE platform_branding_config ("
                + "id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,"
                + "platform_name VARCHAR(128) NOT NULL DEFAULT 'AutoWonder',"
                + "logo_oss_ref VARCHAR(512) DEFAULT NULL,"
                + "logo_content_type VARCHAR(128) DEFAULT NULL,"
                + "theme_key VARCHAR(64) NOT NULL DEFAULT 'aliyun-orange',"
                + "primary_color VARCHAR(16) NOT NULL DEFAULT '#f97316',"
                + "domain VARCHAR(512) DEFAULT NULL,"
                + "creator_id BIGINT UNSIGNED DEFAULT NULL,"
                + "modifier_id BIGINT UNSIGNED DEFAULT NULL,"
                + "gmt_create DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),"
                + "gmt_modified DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),"
                + "is_deleted TINYINT NOT NULL DEFAULT 0,"
                + "version INT NOT NULL DEFAULT 0,"
                + "PRIMARY KEY (id)"
                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
        jdbc.update("INSERT INTO platform_branding_config "
                + "(id, platform_name, theme_key, primary_color, domain, is_deleted, version) VALUES "
                + "(1, 'AutoWonder', 'aliyun-orange', '#f97316', NULL, 0, 0),"
                + "(2, 'Saved Deployment', 'aliyun-orange', '#f97316', NULL, 0, 3),"
                + "(3, 'Default Deployment', 'alicloud-blue', '#0064C8', NULL, 0, 0),"
                + "(4, 'Deleted Deployment', 'aliyun-orange', '#f97316', NULL, 1, 0)");
    }

    @Test
    void convergesNeverSavedOrangeSeedAndStaysIdempotentOnRerun() throws Exception {
        runMigration();

        Map<String, Object> neverSaved = row(1);
        assertEquals("alicloud-blue", neverSaved.get("theme_key"));
        assertEquals("#0064C8", neverSaved.get("primary_color"));
        assertEquals(0, ((Number) neverSaved.get("version")).intValue(),
                "converging the seed must keep the never-saved version signal");

        Map<String, Object> savedOrange = row(2);
        assertEquals("aliyun-orange", savedOrange.get("theme_key"));
        assertEquals("#f97316", savedOrange.get("primary_color"));
        assertEquals(3, ((Number) savedOrange.get("version")).intValue());

        Map<String, Object> alreadyDefault = row(3);
        assertEquals("alicloud-blue", alreadyDefault.get("theme_key"));
        assertEquals("#0064C8", alreadyDefault.get("primary_color"));

        Map<String, Object> softDeleted = row(4);
        assertEquals("aliyun-orange", softDeleted.get("theme_key"));
        assertEquals("#f97316", softDeleted.get("primary_color"));

        assertEquals("alicloud-blue", columnDefault("theme_key"));
        assertEquals("#0064C8", columnDefault("primary_color"));

        List<Map<String, Object>> afterFirstRun = snapshot();
        runMigration();

        assertEquals(afterFirstRun, snapshot(), "second execution must not modify any row");
        assertEquals("alicloud-blue", columnDefault("theme_key"));
        assertEquals("#0064C8", columnDefault("primary_color"));
    }

    private static void runMigration() throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            ScriptUtils.executeSqlScript(connection,
                    new FileSystemResource(
                            "docs/migration/V164__platform_branding_default_theme.sql"));
        }
    }

    private static Map<String, Object> row(long id) {
        return jdbc.queryForMap("SELECT id, theme_key, primary_color, version "
                + "FROM platform_branding_config WHERE id = ?", id);
    }

    private static List<Map<String, Object>> snapshot() {
        return jdbc.queryForList("SELECT id, platform_name, theme_key, primary_color, domain, "
                + "is_deleted, version FROM platform_branding_config ORDER BY id");
    }

    private static String columnDefault(String column) {
        return jdbc.queryForObject("SELECT COLUMN_DEFAULT FROM information_schema.columns "
                + "WHERE table_schema = DATABASE() AND table_name = 'platform_branding_config' "
                + "AND column_name = ?", String.class, column);
    }
}
