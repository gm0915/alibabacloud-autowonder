package com.aliyun.autowonder.environment;

import com.aliyun.autowonder.agent.AgentEnvironmentVariableRefDO;
import com.aliyun.autowonder.agent.AgentEnvironmentVariableRefDao;
import com.aliyun.autowonder.agent.AgentEnvironmentVariableRefVO;
import com.aliyun.autowonder.agent.AgentDao;

import org.apache.ibatis.io.Resources;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class EnvironmentVariableDaoTest {
    private static final long TENANT = 41L;
    private static final long OTHER_TENANT = 42L;
    private static final String JDBC_URL =
            "jdbc:h2:mem:environment_variable_test;MODE=MySQL;DB_CLOSE_DELAY=-1";

    private static EnvironmentVariableDao dao;
    private static AgentEnvironmentVariableRefDao refDao;
    private static AgentDao agentDao;

    @BeforeAll
    static void init() throws Exception {
        try (InputStream input = Resources.getResourceAsStream(
                "mybatis-environment-variable-test-config.xml")) {
            SqlSessionTemplate template = new SqlSessionTemplate(new SqlSessionFactoryBuilder().build(input));
            dao = template.getMapper(EnvironmentVariableDao.class);
            refDao = template.getMapper(AgentEnvironmentVariableRefDao.class);
            agentDao = template.getMapper(AgentDao.class);
        }
        executeScript("environment-variable-schema-h2.sql");
    }

    @BeforeEach
    void clean() throws Exception {
        execute("DELETE FROM agent_environment_variable_ref",
                "DELETE FROM agent_version", "DELETE FROM agent", "DELETE FROM environment_variable");
    }

    @Test
    void listProjectionNeverLoadsCredentialReference() throws Exception {
        execute("INSERT INTO environment_variable"
                + " (id, tenant_id, name, credential_ref, is_deleted, version)"
                + " VALUES (9, 41, 'TOKEN', 'kc:v1:opaque', 0, 0)");

        List<EnvironmentVariableDO> rows = dao.listActive(TENANT);

        assertEquals(1, rows.size());
        assertEquals("TOKEN", rows.get(0).getName());
        assertNull(rows.get(0).getCredentialRef());
    }

    @Test
    void lockedLookupIsTenantScopedAndReturnsCredentialForMutationValidation() throws Exception {
        execute("INSERT INTO environment_variable"
                + " (id, tenant_id, name, credential_ref, is_deleted, version)"
                + " VALUES (9, 41, 'TOKEN', 'kc:v1:opaque', 0, 3)");

        EnvironmentVariableDO row = dao.findActiveByIdForUpdate(TENANT, 9L);

        assertNotNull(row);
        assertEquals("kc:v1:opaque", row.getCredentialRef());
        assertEquals(3, row.getVersion());
        assertNull(dao.findActiveByIdForUpdate(OTHER_TENANT, 9L));
    }

    @Test
    void activeReferenceQueryIncludesOnlyCurrentOnlineAndEditingVersions() throws Exception {
        execute("INSERT INTO environment_variable"
                        + " (id, tenant_id, name, credential_ref, is_deleted, version)"
                        + " VALUES (9, 41, 'TOKEN', 'kc:v1:opaque', 0, 0)",
                "INSERT INTO agent (id, tenant_id, name, online_version_id, editing_version_id, is_deleted)"
                        + " VALUES (10, 41, 'Builder', 100, 101, 0)",
                "INSERT INTO agent_version (id, tenant_id, agent_id, version_no, is_deleted)"
                        + " VALUES (100, 41, 10, 1, 0), (101, 41, 10, 2, 0), (102, 41, 10, 0, 0)",
                "INSERT INTO agent_environment_variable_ref"
                        + " (tenant_id, agent_version_id, environment_variable_id)"
                        + " VALUES (41, 100, 9), (41, 101, 9), (41, 102, 9)",
                "INSERT INTO agent (id, tenant_id, name, online_version_id, is_deleted)"
                        + " VALUES (20, 42, 'Other', 200, 0)",
                "INSERT INTO agent_version (id, tenant_id, agent_id, version_no, is_deleted)"
                        + " VALUES (200, 42, 20, 1, 0)",
                "INSERT INTO agent_environment_variable_ref"
                        + " (tenant_id, agent_version_id, environment_variable_id) VALUES (42, 200, 9)");

        List<EnvironmentVariableReference> refs = dao.listActiveReferences(TENANT, 9L);

        assertEquals(List.of("ONLINE", "EDITING"),
                refs.stream().map(EnvironmentVariableReference::getRefType).toList());
        assertEquals(List.of(100L, 101L),
                refs.stream().map(EnvironmentVariableReference::getAgentVersionId).toList());
    }

    @Test
    void versionedReferenceMapperIsTenantScopedAndReturnsNoCredential() throws Exception {
        execute("INSERT INTO environment_variable"
                        + " (id, tenant_id, name, credential_ref, description, description_label_key, is_deleted, version)"
                        + " VALUES (9, 41, 'TOKEN', 'kc:v1:opaque', 'deploy', 'envPreset.qoder', 0, 0),"
                        + " (10, 41, 'DELETED', 'kc:v1:hidden', 'gone', NULL, 10, 0)",
                "INSERT INTO agent_environment_variable_ref"
                        + " (tenant_id, agent_version_id, environment_variable_id)"
                        + " VALUES (41, 100, 9), (41, 100, 10), (42, 100, 9)");

        List<AgentEnvironmentVariableRefVO> metadata = refDao.listMetadataByVersion(TENANT, 100L);

        assertEquals(1, metadata.size());
        assertEquals("TOKEN", metadata.get(0).getName());
        assertEquals("envPreset.qoder", metadata.get(0).getDescriptionLabelKey());
        assertEquals("**", metadata.get(0).getValue());
        assertEquals(1, refDao.countInvalidByVersion(TENANT, 100L));
        assertEquals(2, refDao.listByVersion(TENANT, 100L).size());
        assertEquals(1, refDao.listByVersion(OTHER_TENANT, 100L).size());
    }

    @Test
    void referenceInsertExistsAndDeleteUseCompleteTenantKey() {
        AgentEnvironmentVariableRefDO ref = new AgentEnvironmentVariableRefDO();
        ref.setTenantId(TENANT);
        ref.setAgentVersionId(100L);
        ref.setEnvironmentVariableId(9L);

        assertEquals(1, refDao.insert(ref));
        assertTrue(refDao.exists(TENANT, 100L, 9L));
        assertFalse(refDao.exists(OTHER_TENANT, 100L, 9L));
        assertEquals(0, refDao.delete(OTHER_TENANT, 100L, 9L));
        assertEquals(1, refDao.delete(TENANT, 100L, 9L));
    }

    @Test
    void referenceValidationOrderIsDeterministicByEnvironmentVariableId() throws Exception {
        execute("INSERT INTO agent_environment_variable_ref"
                + " (tenant_id, agent_version_id, environment_variable_id)"
                + " VALUES (41, 100, 30), (41, 100, 10), (41, 100, 20)");

        List<AgentEnvironmentVariableRefDO> refs = refDao.listByVersion(TENANT, 100L);

        assertEquals(List.of(10L, 20L, 30L),
                refs.stream().map(AgentEnvironmentVariableRefDO::getEnvironmentVariableId).toList());
    }

    @Test
    void resolutionSnapshotUsesOneTenantVersionJoinAndRetainsInvalidReferences() throws Exception {
        execute("INSERT INTO environment_variable"
                        + " (id, tenant_id, name, credential_ref, is_deleted, version) VALUES"
                        + " (9, 41, 'ZETA', 'ref-z', 0, 0),"
                        + " (10, 41, 'DELETED', 'ref-deleted', 10, 0),"
                        + " (11, 42, 'OTHER', 'ref-other', 0, 0)",
                "INSERT INTO agent_environment_variable_ref"
                        + " (id, tenant_id, agent_version_id, environment_variable_id) VALUES"
                        + " (1, 41, 100, 9), (2, 41, 100, 10),"
                        + " (3, 41, 100, 11), (4, 41, 100, 999),"
                        + " (5, 42, 100, 9)");

        List<AgentEnvironmentVariableSnapshotRow> rows =
                refDao.listResolutionSnapshot(TENANT, 100L);

        assertEquals(4, rows.size());
        assertEquals(List.of(10L, 11L, 999L, 9L),
                rows.stream().map(AgentEnvironmentVariableSnapshotRow::getEnvironmentVariableId)
                        .toList());
        assertNull(rows.get(0).getVariableId());
        assertNull(rows.get(1).getVariableId());
        assertNull(rows.get(2).getVariableId());
        AgentEnvironmentVariableSnapshotRow active = rows.get(3);
        assertEquals("ZETA", active.getName());
        assertEquals("ref-z", active.getCredentialRef());
        assertEquals(TENANT, active.getVariableTenantId());
    }

    @Test
    void lifecycleLockMapperIsTenantScoped() throws Exception {
        execute("INSERT INTO agent (id, tenant_id, name, is_deleted)"
                + " VALUES (10, 41, 'Builder', 0)");

        assertEquals(Long.valueOf(10L), agentDao.lockByIdForUpdate(TENANT, 10L));
        assertNull(agentDao.lockByIdForUpdate(OTHER_TENANT, 10L));
    }

    @Test
    void listActiveCountsOneAgentOnceAcrossOnlineAndDraftVersions() throws Exception {
        seedMountMatrix();

        Map<String, EnvironmentVariableDO> rows = dao.listActive(TENANT).stream()
                .collect(Collectors.toMap(EnvironmentVariableDO::getName, row -> row));

        assertEquals(7, rows.size());
        assertCounts(rows.get("ONLINE_ONLY"), 1, 0);
        assertCounts(rows.get("DRAFT_ONLY"), 0, 1);
        assertCounts(rows.get("BOTH"), 1, 1);
    }

    @Test
    void listActiveIgnoresOldVersionsOtherTenantsDeletedAgentsAndUnmountedVariables() throws Exception {
        seedMountMatrix();

        Map<String, EnvironmentVariableDO> rows = dao.listActive(TENANT).stream()
                .collect(Collectors.toMap(EnvironmentVariableDO::getName, row -> row));

        assertCounts(rows.get("OLD_VERSION_ONLY"), 0, 0);
        assertCounts(rows.get("OTHER_TENANT_ONLY"), 0, 0);
        assertCounts(rows.get("DELETED_AGENT_ONLY"), 0, 0);
        assertCounts(rows.get("NEVER_MOUNTED"), 0, 0);
    }

    @Test
    void countMountsUsesTheSameBoundaryForASingleVariable() throws Exception {
        seedMountMatrix();

        assertCounts(dao.countMounts(TENANT, 11L).get(0), 1, 1);
        assertCounts(dao.countMounts(TENANT, 10L).get(0), 0, 1);
        assertCounts(dao.countMounts(TENANT, 15L).get(0), 0, 0);
        assertCounts(dao.countMounts(TENANT, 13L).get(0), 0, 0);
        assertTrue(dao.countMounts(TENANT, 99L).isEmpty());
        assertTrue(dao.countMounts(OTHER_TENANT, 13L).isEmpty());
    }

    @Test
    void insertPersistsStorageTypeWithOnlyOneValueRepresentation() {
        EnvironmentVariableDO plain = new EnvironmentVariableDO();
        plain.setTenantId(TENANT);
        plain.setName("THEME");
        plain.setValueType("PLAIN");
        plain.setCredentialRef("");
        plain.setPlainValue("dark");
        plain.setVersion(0);
        dao.insert(plain);
        EnvironmentVariableDO secret = new EnvironmentVariableDO();
        secret.setTenantId(TENANT);
        secret.setName("TOKEN");
        secret.setValueType("SECRET");
        secret.setCredentialRef("kc:v1:opaque");
        secret.setVersion(0);
        dao.insert(secret);

        EnvironmentVariableDO storedPlain = dao.findActiveById(TENANT, plain.getId());
        assertEquals("PLAIN", storedPlain.getValueType());
        assertEquals("dark", storedPlain.getPlainValue());
        assertEquals("", storedPlain.getCredentialRef());
        EnvironmentVariableDO storedSecret = dao.findActiveById(TENANT, secret.getId());
        assertEquals("SECRET", storedSecret.getValueType());
        assertNull(storedSecret.getPlainValue());
    }

    @Test
    void listProjectionExposesPlainValueOnlyForPlainRows() throws Exception {
        execute("INSERT INTO environment_variable"
                + " (id, tenant_id, name, value_type, credential_ref, plain_value, is_deleted, version) VALUES"
                + " (30, 41, 'THEME', 'PLAIN', '', 'dark', 0, 0),"
                + " (31, 41, 'TOKEN', 'SECRET', 'kc:v1:opaque', 'must-not-leak', 0, 0),"
                + " (32, 41, 'LEGACY', 'SECRET', 'kc:v1:legacy', NULL, 0, 0)");

        Map<String, EnvironmentVariableDO> rows = dao.listActive(TENANT).stream()
                .collect(Collectors.toMap(EnvironmentVariableDO::getName, row -> row));

        assertEquals("PLAIN", rows.get("THEME").getValueType());
        assertEquals("dark", rows.get("THEME").getPlainValue());
        assertEquals("SECRET", rows.get("TOKEN").getValueType());
        assertNull(rows.get("TOKEN").getPlainValue());
        assertEquals("SECRET", rows.get("LEGACY").getValueType());
        assertNull(rows.get("LEGACY").getCredentialRef());
    }

    @Test
    void updateValueSwitchesRepresentationAndUsesOptimisticVersion() throws Exception {
        execute("INSERT INTO environment_variable"
                + " (id, tenant_id, name, value_type, credential_ref, plain_value, is_deleted, version)"
                + " VALUES (30, 41, 'THEME', 'PLAIN', '', 'dark', 0, 0)");

        assertEquals(1, dao.updateValue(TENANT, 30L, "THEME", null, "SECRET",
                "kc:v1:opaque", null, 7L, 0));

        EnvironmentVariableDO stored = dao.findActiveById(TENANT, 30L);
        assertEquals("SECRET", stored.getValueType());
        assertEquals("kc:v1:opaque", stored.getCredentialRef());
        assertNull(stored.getPlainValue());
        assertEquals(1, stored.getVersion());
        assertEquals(0, dao.updateValue(TENANT, 30L, "THEME", null, "PLAIN", "", "dark", 7L, 0));
    }

    @Test
    void resolutionSnapshotCarriesStorageTypeAndPlainValue() throws Exception {
        execute("INSERT INTO environment_variable"
                        + " (id, tenant_id, name, value_type, credential_ref, plain_value, is_deleted, version)"
                        + " VALUES (9, 41, 'THEME', 'PLAIN', '', 'dark', 0, 0),"
                        + " (10, 41, 'TOKEN', 'SECRET', 'kc:v1:opaque', NULL, 0, 0)",
                "INSERT INTO agent_environment_variable_ref"
                        + " (tenant_id, agent_version_id, environment_variable_id) VALUES"
                        + " (41, 100, 9), (41, 100, 10)");

        List<AgentEnvironmentVariableSnapshotRow> rows = refDao.listResolutionSnapshot(TENANT, 100L);

        assertEquals(2, rows.size());
        assertEquals("PLAIN", rows.get(0).getValueType());
        assertEquals("dark", rows.get(0).getPlainValue());
        assertTrue(rows.get(0).isPlainValue());
        assertEquals("SECRET", rows.get(1).getValueType());
        assertNull(rows.get(1).getPlainValue());
        assertFalse(rows.get(1).isPlainValue());
    }

    @Test
    void legacyRowsWithoutStorageTypeReadBackAsSecret() throws Exception {
        execute("INSERT INTO environment_variable"
                + " (id, tenant_id, name, credential_ref, is_deleted, version)"
                + " VALUES (40, 41, 'LEGACY', 'kc:v1:old', 0, 0)");

        EnvironmentVariableDO row = dao.findActiveById(TENANT, 40L);

        assertEquals("SECRET", row.getValueType());
        assertNull(row.getPlainValue());
        assertEquals("kc:v1:old", row.getCredentialRef());
    }

    @Test
    void squadCopyInsertPersistsBothStorageTypesWithSingleValueRepresentation() {
        EnvironmentVariableDO plainCopy = new EnvironmentVariableDO();
        plainCopy.setTenantId(TENANT);
        plainCopy.setName("PUBLIC_URL_COPY");
        plainCopy.setValueType("PLAIN");
        plainCopy.setCredentialRef("");
        plainCopy.setPlainValue("https://example.test");
        plainCopy.setVersion(0);
        EnvironmentVariableDO secretCopy = new EnvironmentVariableDO();
        secretCopy.setTenantId(TENANT);
        secretCopy.setName("API_TOKEN_COPY");
        secretCopy.setValueType("SECRET");
        secretCopy.setCredentialRef("kc:v1:reencrypted");
        secretCopy.setVersion(0);

        assertEquals(1, dao.insert(plainCopy));
        assertEquals(1, dao.insert(secretCopy));

        EnvironmentVariableDO storedPlain = dao.findActiveById(TENANT, plainCopy.getId());
        assertEquals("PLAIN", storedPlain.getValueType());
        assertEquals("https://example.test", storedPlain.getPlainValue());
        assertEquals("", storedPlain.getCredentialRef());
        EnvironmentVariableDO storedSecret = dao.findActiveById(TENANT, secretCopy.getId());
        assertEquals("SECRET", storedSecret.getValueType());
        assertNull(storedSecret.getPlainValue());
        assertEquals("kc:v1:reencrypted", storedSecret.getCredentialRef());
        assertEquals("https://example.test", dao.listActive(TENANT).stream()
                .filter(row -> "PUBLIC_URL_COPY".equals(row.getName()))
                .findFirst().orElseThrow().getPlainValue());
    }

    @Test
    void listProjectionTreatsLowercasePlainTypeAsPlain() throws Exception {
        execute("INSERT INTO environment_variable"
                + " (id, tenant_id, name, value_type, credential_ref, plain_value, is_deleted, version)"
                + " VALUES (33, 41, 'LOWER', 'plain', '', 'visible', 0, 0)");

        List<EnvironmentVariableDO> rows = dao.listActive(TENANT);

        assertEquals(1, rows.size());
        assertEquals("LOWER", rows.get(0).getName());
        assertEquals("visible", rows.get(0).getPlainValue());
    }

    private static void assertCounts(EnvironmentVariableDO row, int online, int draft) {
        assertNotNull(row);
        assertEquals(online, row.getOnlineMountCount().intValue());
        assertEquals(draft, row.getDraftMountCount().intValue());
    }

    private static void seedMountMatrix() throws Exception {
        execute("INSERT INTO environment_variable"
                        + " (id, tenant_id, name, credential_ref, is_deleted, version) VALUES"
                        + " (9, 41, 'ONLINE_ONLY', 'r9', 0, 0),"
                        + " (10, 41, 'DRAFT_ONLY', 'r10', 0, 0),"
                        + " (11, 41, 'BOTH', 'r11', 0, 0),"
                        + " (12, 41, 'OLD_VERSION_ONLY', 'r12', 0, 0),"
                        + " (13, 41, 'OTHER_TENANT_ONLY', 'r13', 0, 0),"
                        + " (14, 41, 'DELETED_AGENT_ONLY', 'r14', 0, 0),"
                        + " (15, 41, 'NEVER_MOUNTED', 'r15', 0, 0)",
                "INSERT INTO agent"
                        + " (id, tenant_id, name, online_version_id, editing_version_id, is_deleted) VALUES"
                        + " (10, 41, 'OnlineOnly', 100, 101, 0),"
                        + " (20, 41, 'DraftOnly', NULL, 111, 0),"
                        + " (30, 41, 'Both', 120, 121, 0),"
                        + " (40, 42, 'OtherTenant', 200, NULL, 0),"
                        + " (50, 41, 'DeletedAgent', 150, NULL, 1)",
                "INSERT INTO agent_version (id, tenant_id, agent_id, version_no, is_deleted) VALUES"
                        + " (100, 41, 10, 1, 0), (101, 41, 10, 2, 0), (102, 41, 10, 0, 0),"
                        + " (111, 41, 20, 1, 0),"
                        + " (120, 41, 30, 1, 0), (121, 41, 30, 2, 0),"
                        + " (200, 42, 40, 1, 0),"
                        + " (150, 41, 50, 1, 0)",
                "INSERT INTO agent_environment_variable_ref"
                        + " (tenant_id, agent_version_id, environment_variable_id) VALUES"
                        + " (41, 100, 9), (41, 111, 10), (41, 120, 11), (41, 121, 11),"
                        + " (41, 102, 12), (42, 200, 13), (41, 150, 14)");
    }

    private static void executeScript(String resource) throws Exception {
        String sql;
        try (InputStream input = Resources.getResourceAsStream(resource)) {
            sql = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        execute(sql.split(";"));
    }

    private static void execute(String... sql) throws Exception {
        try (Connection connection = DriverManager.getConnection(JDBC_URL, "sa", "");
             Statement statement = connection.createStatement()) {
            for (String item : sql) {
                if (!item.isBlank()) {
                    statement.execute(item);
                }
            }
        }
    }
}
