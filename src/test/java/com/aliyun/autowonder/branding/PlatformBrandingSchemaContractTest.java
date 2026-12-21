package com.aliyun.autowonder.branding;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlatformBrandingSchemaContractTest {

    @Test
    void mcpEndpointIsDeploymentManagedRatherThanPersistedBrandingData() throws Exception {
        String schema = Files.readString(Path.of("docs/autowonder-schema.sql"));
        String brandingTable = tableDefinition(schema, "platform_branding_config");
        String mapper = Files.readString(
                Path.of("src/main/resources/mapping/PlatformBrandingDao.xml"));

        assertFalse(brandingTable.contains("mcp_base_url"));
        assertFalse(mapper.contains("mcp_base_url"));
    }

    @Test
    void seededBrandingDomainIsUnconfiguredSoLinksUseDeploymentBaseUrl() throws Exception {
        String schema = Files.readString(Path.of("docs/autowonder-schema.sql"));

        int insertStart = schema.indexOf("INSERT INTO `platform_branding_config`");
        assertTrue(insertStart >= 0, "missing platform_branding_config seed insert");
        int insertEnd = schema.indexOf(";", insertStart);
        String seedInsert = schema.substring(insertStart, insertEnd);
        assertTrue(seedInsert.contains("NULL"),
                "seed domain must be NULL so unconfigured deployments fall back to public-base-url");
        assertFalse(seedInsert.contains("auto-wonder.alibaba.net"),
                "seed must not preset the internal default domain");
    }

    @Test
    void seededBrandingThemeIsTheProductDefault() throws Exception {
        String schema = Files.readString(Path.of("docs/autowonder-schema.sql"));
        String brandingTable = tableDefinition(schema, "platform_branding_config");

        assertTrue(brandingTable.contains("DEFAULT 'alicloud-blue'"),
                "theme_key column default must be the product default blue");
        assertTrue(brandingTable.contains("DEFAULT '#0064C8'"),
                "primary_color column default must be the product default blue");
        assertFalse(brandingTable.contains("aliyun-orange"));
        assertFalse(brandingTable.contains("#f97316"));

        int insertStart = schema.indexOf("INSERT INTO `platform_branding_config`");
        assertTrue(insertStart >= 0, "missing platform_branding_config seed insert");
        int insertEnd = schema.indexOf(";", insertStart);
        String seedInsert = schema.substring(insertStart, insertEnd);
        assertTrue(seedInsert.contains("'alicloud-blue'"));
        assertTrue(seedInsert.contains("'#0064C8'"));
        assertFalse(seedInsert.contains("'aliyun-orange'"));
        assertFalse(seedInsert.contains("'#f97316'"));
    }

    @Test
    void defaultThemeMigrationExistsAndOnlyResetsNeverSavedRows() throws Exception {
        Path migration = Path.of(
                "docs/migration/V164__platform_branding_default_theme.sql");

        assertTrue(Files.exists(migration));
        String migrationSql = Files.readString(migration);
        assertTrue(migrationSql.contains("DEFAULT 'alicloud-blue'"));
        assertTrue(migrationSql.contains("DEFAULT '#0064C8'"));
        assertTrue(migrationSql.contains("id = 1"));
        assertTrue(migrationSql.contains("is_deleted = 0"));
        assertTrue(migrationSql.contains("version = 0"));
        assertTrue(migrationSql.contains("theme_key = 'aliyun-orange'"));
        assertTrue(migrationSql.contains("primary_color = '#f97316'"));
        assertTrue(migrationSql.contains("SET theme_key = 'alicloud-blue'"));
    }

    private static String tableDefinition(String schema, String table) {
        var matcher = Pattern.compile(
                "(?is)CREATE TABLE IF NOT EXISTS `" + table + "`\\s*\\((.*?)\\)\\s*ENGINE=")
                .matcher(schema);
        assertTrue(matcher.find(), "missing canonical table " + table);
        return matcher.group(1);
    }
}
