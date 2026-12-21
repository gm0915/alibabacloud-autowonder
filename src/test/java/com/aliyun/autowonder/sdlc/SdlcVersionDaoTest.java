package com.aliyun.autowonder.sdlc;

import com.aliyun.autowonder.sdlc.dto.SdlcVersionNoRow;
import org.apache.ibatis.io.Resources;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.dao.DuplicateKeyException;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 基于 H2 的 sdlc_version 映射回归测试：分页/最新版本查询、快照读取、软删清理，
 * 以及回退写入 updateContentAndEntry 的乐观锁条件。
 */
class SdlcVersionDaoTest {

    static final long TENANT = 10002L;
    static final long SDLC = 9L;
    static final long USER = 7L;
    static final String JDBC_URL = "jdbc:h2:mem:sdlc_version_db_test;MODE=MySQL;DB_CLOSE_DELAY=-1";

    static SdlcVersionDao versionDao;
    static SdlcDao sdlcDao;

    @BeforeAll
    static void initDb() throws Exception {
        try (InputStream in = Resources.getResourceAsStream("mybatis-sdlc-version-test-config.xml")) {
            SqlSessionFactory factory = new SqlSessionFactoryBuilder().build(in);
            SqlSessionTemplate template = new SqlSessionTemplate(factory);
            versionDao = template.getMapper(SdlcVersionDao.class);
            sdlcDao = template.getMapper(SdlcDao.class);
        }
        execScript("sdlc-version-schema-h2.sql");
    }

    @BeforeEach
    void cleanTables() throws Exception {
        exec("DELETE FROM sdlc_version");
        exec("DELETE FROM sdlc");
        exec("ALTER TABLE sdlc_version ALTER COLUMN id RESTART WITH 10000");
    }

    private static void execScript(String resource) throws Exception {
        String sql;
        try (InputStream in = Resources.getResourceAsStream(resource)) {
            sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        for (String stmt : sql.split(";")) {
            if (!stmt.isBlank()) {
                exec(stmt);
            }
        }
    }

    private static void exec(String sql) throws Exception {
        try (Connection c = DriverManager.getConnection(JDBC_URL, "sa", "");
             Statement st = c.createStatement()) {
            st.execute(sql);
        }
    }

    private static void insertSdlc(long id, String name, int version, String status, boolean stageTiming)
            throws Exception {
        exec("INSERT INTO sdlc (id, tenant_id, name, work_type, stage_timing_enabled, status, version, is_deleted) "
                + "VALUES (" + id + ", " + TENANT + ", '" + name + "', 'REQ', " + (stageTiming ? 1 : 0)
                + ", '" + status + "', " + version + ", 0)");
    }

    private static SdlcVersionDO version(long sdlcId, int versionNo) {
        SdlcVersionDO row = new SdlcVersionDO();
        row.setTenantId(TENANT);
        row.setSdlcId(sdlcId);
        row.setVersionNo(versionNo);
        row.setStatusAtCapture("ENABLED");
        row.setChangeType("UPDATE_STEP");
        row.setChangeSource("MANUAL");
        row.setChangeSummary("修改步骤「编码」");
        row.setContentHash(String.valueOf(versionNo).repeat(64).substring(0, 64));
        row.setConfigurationJson("{\"name\":\"flow\",\"steps\":[{\"stepOrder\":1,\"name\":\"编码\"}]}");
        row.setCreatorId(USER);
        return row;
    }

    @Test
    void insertGeneratesIdAndReadsBackFullSnapshot() {
        SdlcVersionDO row = version(SDLC, 1);

        assertEquals(1, versionDao.insert(row));

        assertNotNull(row.getId());
        assertTrue(row.getId() >= 10000);
        SdlcVersionDO loaded = versionDao.findBySdlcAndNo(TENANT, SDLC, 1);
        assertEquals(Long.valueOf(row.getId()), loaded.getId());
        assertEquals("{\"name\":\"flow\",\"steps\":[{\"stepOrder\":1,\"name\":\"编码\"}]}",
                loaded.getConfigurationJson());
        assertEquals("修改步骤「编码」", loaded.getChangeSummary());
        assertEquals("MANUAL", loaded.getChangeSource());
        assertNull(loaded.getParentSdlcId());
        assertNull(loaded.getParentVersionNo());
        assertEquals(Long.valueOf(USER), loaded.getCreatorId());
        assertNotNull(loaded.getGmtCreate());
    }

    @Test
    void insertPersistsAiSourceAndParentVersion() {
        SdlcVersionDO row = version(SDLC, 1);
        row.setChangeSource("AI_GEN");
        row.setParentSdlcId(42L);
        row.setParentVersionNo(7);

        versionDao.insert(row);

        SdlcVersionDO loaded = versionDao.findBySdlcAndNo(TENANT, SDLC, 1);
        assertEquals("AI_GEN", loaded.getChangeSource());
        assertEquals(Long.valueOf(42L), loaded.getParentSdlcId());
        assertEquals(Integer.valueOf(7), loaded.getParentVersionNo());
    }

    @Test
    void listPageReturnsSummariesNewestFirstWithoutSnapshotBody() {
        versionDao.insert(version(SDLC, 1));
        versionDao.insert(version(SDLC, 2));
        versionDao.insert(version(SDLC, 3));

        List<SdlcVersionDO> firstPage = versionDao.listPage(TENANT, SDLC, 0, 2);
        assertEquals(List.of(3, 2), firstPage.stream().map(SdlcVersionDO::getVersionNo).toList());
        assertTrue(firstPage.stream().allMatch(row -> row.getConfigurationJson() == null),
                "列表查询不拉 MEDIUMTEXT 快照");

        List<SdlcVersionDO> secondPage = versionDao.listPage(TENANT, SDLC, 2, 2);
        assertEquals(List.of(1), secondPage.stream().map(SdlcVersionDO::getVersionNo).toList());

        assertEquals(3L, versionDao.count(TENANT, SDLC));
        assertEquals(3, versionDao.maxVersionNo(TENANT, SDLC));
        assertEquals(3, versionDao.findLatest(TENANT, SDLC).getVersionNo());
        assertNull(versionDao.findLatest(TENANT, 77L));
    }

    @Test
    void listLatestVersionNosAggregatesPerFlowAndToleratesEmptyInput() throws Exception {
        versionDao.insert(version(SDLC, 1));
        versionDao.insert(version(SDLC, 2));
        versionDao.insert(version(77L, 1));
        versionDao.insert(version(77L, 2));
        versionDao.insert(version(77L, 3));

        Map<Long, Integer> latest = versionDao.listLatestVersionNos(TENANT, List.of(SDLC, 77L)).stream()
                .collect(Collectors.toMap(SdlcVersionNoRow::getSdlcId, SdlcVersionNoRow::getVersionNo));
        assertEquals(Map.of(SDLC, 2, 77L, 3), latest);
        assertTrue(versionDao.listLatestVersionNos(TENANT, List.of()).isEmpty());
    }

    @Test
    void softDeleteHidesRowsFromAllReads() {
        versionDao.insert(version(SDLC, 1));
        versionDao.insert(version(SDLC, 2));

        assertEquals(2, versionDao.softDeleteBySdlc(TENANT, SDLC));

        assertEquals(0L, versionDao.count(TENANT, SDLC));
        assertNull(versionDao.maxVersionNo(TENANT, SDLC));
        assertNull(versionDao.findLatest(TENANT, SDLC));
        assertNull(versionDao.findBySdlcAndNo(TENANT, SDLC, 1));
        assertTrue(versionDao.listPage(TENANT, SDLC, 0, 10).isEmpty());
        assertEquals(0, versionDao.softDeleteBySdlc(TENANT, SDLC));
    }

    @Test
    void versionNumberIsUniquePerFlow() {
        versionDao.insert(version(SDLC, 1));

        assertThrows(DuplicateKeyException.class, () -> versionDao.insert(version(SDLC, 1)));
        // 其他流程可使用相同版本号
        assertEquals(1, versionDao.insert(version(77L, 1)));
    }

    @Test
    void updateContentAndEntryGuardsOnOptimisticLockVersion() throws Exception {
        insertSdlc(SDLC, "old", 3, "ENABLED", false);

        assertEquals(1, sdlcDao.updateContentAndEntry(SDLC, TENANT, "restored", "desc",
                "TASK", true, 900L, 3, USER));
        SdlcDO updated = sdlcDao.findById(SDLC);
        assertEquals("restored", updated.getName());
        assertEquals("desc", updated.getDescription());
        assertEquals("TASK", updated.getWorkType());
        assertTrue(updated.isStageTimingEnabled());
        assertEquals(Long.valueOf(900L), updated.getEntryStepId());
        assertEquals(4, updated.getVersion());
        assertEquals("ENABLED", updated.getStatus(), "回退不改变启停状态");
        assertEquals(Long.valueOf(USER), updated.getModifierId());

        // 版本号已前进，旧 version 的条件更新必须落空
        assertEquals(0, sdlcDao.updateContentAndEntry(SDLC, TENANT, "stale", null,
                "REQ", false, null, 3, USER));
        assertEquals(0, sdlcDao.updateContentAndEntry(999L, TENANT, "missing", null,
                null, false, null, 0, USER));
    }
}