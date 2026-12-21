package com.aliyun.autowonder.auth.federation;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EnterpriseIdentityMigrationContractTest {

    private static final Path CANONICAL_SCHEMA = Path.of("docs/autowonder-schema.sql");
    private static final Path OPERATIONS_DOC =
            Path.of("docs/enterprise-identity-operations.md");
    private static final List<String> ENTERPRISE_MIGRATIONS = List.of(
            "V154__enterprise_identity_protocol_and_reset_generation.sql",
            "V157__enterprise_directory_runtime.sql",
            "V159__enterprise_identity_display_username.sql");

    @Test
    void operationsDocListsEveryEnterpriseMigrationInUpgradeOrder() throws Exception {
        String doc = Files.readString(OPERATIONS_DOC);
        int previous = -1;
        for (String migration : ENTERPRISE_MIGRATIONS) {
            Path file = Path.of("docs/migration").resolve(migration);
            assertTrue(Files.exists(file), "missing migration " + migration);
            assertTrue(doc.contains(migration),
                    "operations doc must reference " + migration);
            assertEqualsOrder(doc, migration, previous);
            previous = indexOf(doc, migration);
        }
        assertFalse(doc.contains("两份迁移"),
                "operations doc still claims only two migrations");
    }

    @Test
    void displayUsernameMigrationMatchesCanonicalSchemaAndMappers() throws Exception {
        String v104 = Files.readString(
                Path.of("docs/migration").resolve(ENTERPRISE_MIGRATIONS.get(2)));
        assertTrue(v104.contains("`external_username`"));
        assertTrue(v104.contains("`federated_identity`"));
        assertTrue(v104.contains("ADD COLUMN"));

        String canonical = Files.readString(CANONICAL_SCHEMA);
        String federatedIdentity = table(canonical, "federated_identity");
        assertTrue(federatedIdentity.contains("external_username"),
                "canonical federated_identity must define external_username");

        for (String mapper : List.of(
                "src/main/resources/mapping/FederatedIdentityDao.xml",
                "src/main/resources/mapping/EnterpriseUserDisplayDao.xml")) {
            String xml = Files.readString(Path.of(mapper));
            assertTrue(xml.contains("external_username"),
                    mapper + " must stay aligned with the external_username column");
        }
    }

    @Test
    void canonicalSchemaQuotesEveryNewEnterpriseIdentityTableName() throws Exception {
        String schema = Files.readString(CANONICAL_SCHEMA);
        List<String> unquoted = new ArrayList<>();
        Matcher matcher = Pattern.compile(
                "(?i)CREATE TABLE IF NOT EXISTS\\s+([^\\s(]+)").matcher(schema);
        int enterpriseTableCount = 0;
        while (matcher.find()) {
            String token = matcher.group(1);
            if (!token.contains("directory_") && !token.contains("federation_connection_audit")) {
                continue;
            }
            enterpriseTableCount++;
            if (!token.startsWith("`") || !token.endsWith("`")) {
                unquoted.add(token);
            }
        }
        assertTrue(enterpriseTableCount > 0, "canonical schema must contain enterprise tables");
        assertTrue(unquoted.isEmpty(),
                "canonical enterprise tables must be backtick-quoted: " + unquoted);
    }

    @Test
    void enterpriseMigrationsQuoteTablesAndStartAutoIncrementAtTenThousand() throws Exception {
        List<String> expectedAutoIncrementTables = List.of(
                "directory_role_rule",
                "directory_audit",
                "directory_event",
                "federation_connection_audit");
        List<String> unquoted = new ArrayList<>();
        List<String> missingTableOption = new ArrayList<>();
        for (String migration : ENTERPRISE_MIGRATIONS) {
            String sql = Files.readString(Path.of("docs/migration").resolve(migration));
            Matcher tableMatcher = Pattern.compile(
                            "(?is)CREATE TABLE IF NOT EXISTS\\s+(\\S+)\\s*\\((.*?)\\)\\s*"
                                    + "ENGINE=InnoDB([^;]*);")
                    .matcher(sql);
            while (tableMatcher.find()) {
                String rawName = tableMatcher.group(1);
                if (!rawName.startsWith("`") || !rawName.endsWith("`")) {
                    unquoted.add(migration + ": " + rawName);
                }
                String name = rawName.replace("`", "");
                boolean autoIncrementColumn = tableMatcher.group(2)
                        .toUpperCase(Locale.ROOT).contains("AUTO_INCREMENT");
                assertTrue(!autoIncrementColumn || expectedAutoIncrementTables.contains(name)
                                || tableMatcher.group(3).toUpperCase(Locale.ROOT)
                                        .contains("AUTO_INCREMENT=10000"),
                        migration + " table " + name + " must start AUTO_INCREMENT at 10000");
                if (expectedAutoIncrementTables.contains(name)
                        && !tableMatcher.group(3).toUpperCase(Locale.ROOT)
                                .contains("AUTO_INCREMENT=10000")) {
                    missingTableOption.add(migration + ": " + name);
                }
            }
        }
        assertTrue(unquoted.isEmpty(), "migration tables must be backtick-quoted: " + unquoted);
        assertTrue(missingTableOption.isEmpty(),
                "enterprise tables must declare AUTO_INCREMENT=10000: " + missingTableOption);

        String canonical = Files.readString(CANONICAL_SCHEMA);
        for (String table : expectedAutoIncrementTables) {
            String definition = table(canonical, table);
            assertTrue(definition.contains("AUTO_INCREMENT"),
                    "expected auto increment column in " + table);
        }
        for (String table : expectedAutoIncrementTables) {
            Matcher matcher = Pattern.compile(
                    "(?is)CREATE TABLE IF NOT EXISTS\\s+`" + table + "`\\s*\\((.*?)\\)\\s*"
                            + "ENGINE=InnoDB([^;]*);").matcher(canonical);
            assertTrue(matcher.find(), "canonical must define table " + table);
            assertTrue(matcher.group(2).toUpperCase(Locale.ROOT).contains("AUTO_INCREMENT=10000"),
                    "canonical table " + table + " must start AUTO_INCREMENT at 10000");
        }
    }

    private static String table(String schema, String name) {
        Matcher matcher = Pattern.compile(
                        "(?is)CREATE TABLE IF NOT EXISTS\\s+`" + name + "`\\s*\\((.*?)\\)\\s*"
                                + "ENGINE=InnoDB")
                .matcher(schema);
        assertTrue(matcher.find(), "canonical schema must define table " + name);
        return matcher.group(1);
    }

    private static int indexOf(String value, String fragment) {
        return value.indexOf(fragment);
    }

    private static void assertEqualsOrder(String value, String fragment, int previousIndex) {
        assertTrue(value.indexOf(fragment) > previousIndex,
                fragment + " is out of order");
    }
}
