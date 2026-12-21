package com.aliyun.autowonder.agent;

import org.apache.ibatis.io.Resources;
import org.apache.ibatis.session.SqlSessionFactory;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 基于 H2 的能力有效引用查询回归测试：只统计当前在线/编辑指针命中的版本，
 * 并带出当前编辑版本状态，用于区分草稿已解绑与解绑待审核。
 */
class AgentSkillDaoTest {

    static final long TENANT = 10002L;
    static final long OTHER_TENANT = 20003L;
    static final long SKILL = 700L;
    static final long OTHER_SKILL = 701L;
    static final String JDBC_URL = "jdbc:h2:mem:agent_skill_ref_test;MODE=MySQL;DB_CLOSE_DELAY=-1";

    static AgentSkillDao dao;

    @BeforeAll
    static void initDb() throws Exception {
        try (InputStream in = Resources.getResourceAsStream("mybatis-agent-skill-ref-test-config.xml")) {
            SqlSessionFactory factory = new SqlSessionFactoryBuilder().build(in);
            dao = new SqlSessionTemplate(factory).getMapper(AgentSkillDao.class);
        }
        execScript("agent-skill-ref-schema-h2.sql");
    }

    @BeforeEach
    void cleanTables() throws Exception {
        execute("DELETE FROM agent_skill", "DELETE FROM agent_version", "DELETE FROM agent");
    }

    private static void execScript(String resource) throws Exception {
        String sql;
        try (InputStream in = Resources.getResourceAsStream(resource)) {
            sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        try (Connection c = DriverManager.getConnection(JDBC_URL, "sa", "");
             Statement st = c.createStatement()) {
            for (String stmt : sql.split(";")) {
                if (!stmt.isBlank()) {
                    st.execute(stmt);
                }
            }
        }
    }

    private static void execute(String... statements) throws Exception {
        try (Connection c = DriverManager.getConnection(JDBC_URL, "sa", "");
             Statement st = c.createStatement()) {
            for (String statement : statements) {
                st.execute(statement);
            }
        }
    }

    private void insertAgent(long id, long tenantId, String name, Long onlineVersionId,
                             Long editingVersionId, int isDeleted) throws Exception {
        execute("INSERT INTO agent (id, tenant_id, name, status, online_version_id, editing_version_id,"
                + " latest_version_no, is_deleted, version) VALUES (" + id + ", " + tenantId + ", '" + name
                + "', 'ONLINE', " + literal(onlineVersionId) + ", " + literal(editingVersionId)
                + ", 0, " + isDeleted + ", 0)");
    }

    private void insertVersion(long id, long tenantId, long agentId, int versionNo, String status, int isDeleted)
            throws Exception {
        execute("INSERT INTO agent_version (id, tenant_id, agent_id, version_no, status, is_deleted, version)"
                + " VALUES (" + id + ", " + tenantId + ", " + agentId + ", " + versionNo
                + ", '" + status + "', " + isDeleted + ", 0)");
    }

    private void insertSkill(long tenantId, long agentVersionId, long skillId) throws Exception {
        execute("INSERT INTO agent_skill (tenant_id, agent_version_id, skill_id) VALUES ("
                + tenantId + ", " + agentVersionId + ", " + skillId + ")");
    }

    private static String literal(Long value) {
        return value == null ? "NULL" : String.valueOf(value);
    }

    @Test
    void onlineVersionReferenceIsReported() throws Exception {
        insertVersion(900L, TENANT, 400L, 3, "APPROVED", 0);
        insertAgent(400L, TENANT, "需求分析师", 900L, null, 0);
        insertSkill(TENANT, 900L, SKILL);

        List<AgentSkillRefDO> refs = dao.listActiveRefsBySkillId(SKILL, TENANT);

        assertEquals(1, refs.size());
        AgentSkillRefDO ref = refs.get(0);
        assertEquals(400L, ref.getAgentId().longValue());
        assertEquals("需求分析师", ref.getAgentName());
        assertEquals(900L, ref.getAgentVersionId().longValue());
        assertEquals(3, ref.getVersionNo().intValue());
        assertEquals(AgentSkillRefDO.SOURCE_ONLINE, ref.getRefSource());
        assertEquals(null, ref.getEditingStatus());
    }

    @Test
    void editingDraftReferenceIsReportedWithDraftStatus() throws Exception {
        insertVersion(901L, TENANT, 400L, 4, "DRAFT", 0);
        insertAgent(400L, TENANT, "需求分析师", null, 901L, 0);
        insertSkill(TENANT, 901L, SKILL);

        List<AgentSkillRefDO> refs = dao.listActiveRefsBySkillId(SKILL, TENANT);

        assertEquals(1, refs.size());
        assertEquals(AgentSkillRefDO.SOURCE_DRAFT, refs.get(0).getRefSource());
        assertEquals("DRAFT", refs.get(0).getEditingStatus());
        assertEquals(4, refs.get(0).getVersionNo().intValue());
    }

    @Test
    void onlineAndDraftReferencesAreBothReportedOnlineFirst() throws Exception {
        insertVersion(900L, TENANT, 400L, 3, "APPROVED", 0);
        insertVersion(901L, TENANT, 400L, 4, "DRAFT", 0);
        insertAgent(400L, TENANT, "需求分析师", 900L, 901L, 0);
        insertSkill(TENANT, 900L, SKILL);
        insertSkill(TENANT, 901L, SKILL);

        List<AgentSkillRefDO> refs = dao.listActiveRefsBySkillId(SKILL, TENANT);

        assertEquals(2, refs.size());
        assertEquals(AgentSkillRefDO.SOURCE_ONLINE, refs.get(0).getRefSource());
        assertEquals(3, refs.get(0).getVersionNo().intValue());
        assertEquals(AgentSkillRefDO.SOURCE_DRAFT, refs.get(1).getRefSource());
        assertEquals(4, refs.get(1).getVersionNo().intValue());
        assertEquals("DRAFT", refs.get(1).getEditingStatus());
    }

    @Test
    void pendingEditingReferenceIsReportedAsPendingReview() throws Exception {
        insertVersion(900L, TENANT, 400L, 3, "APPROVED", 0);
        insertVersion(902L, TENANT, 400L, 5, "PENDING_REVIEW", 0);
        insertAgent(400L, TENANT, "需求分析师", 900L, 902L, 0);
        insertSkill(TENANT, 900L, SKILL);
        insertSkill(TENANT, 902L, SKILL);

        List<AgentSkillRefDO> refs = dao.listActiveRefsBySkillId(SKILL, TENANT);

        assertEquals(2, refs.size());
        assertEquals(AgentSkillRefDO.SOURCE_ONLINE, refs.get(0).getRefSource());
        assertEquals(AgentSkillRefDO.SOURCE_PENDING_REVIEW, refs.get(1).getRefSource());
        assertEquals("PENDING_REVIEW", refs.get(0).getEditingStatus());
        assertEquals(5, refs.get(1).getVersionNo().intValue());
    }

    @Test
    void onlineOnlyWithUnboundDraftStillExposesDraftEditingStatus() throws Exception {
        insertVersion(900L, TENANT, 400L, 3, "APPROVED", 0);
        insertVersion(901L, TENANT, 400L, 4, "DRAFT", 0);
        insertAgent(400L, TENANT, "需求分析师", 900L, 901L, 0);
        insertSkill(TENANT, 900L, SKILL);

        List<AgentSkillRefDO> refs = dao.listActiveRefsBySkillId(SKILL, TENANT);

        assertEquals(1, refs.size());
        assertEquals(AgentSkillRefDO.SOURCE_ONLINE, refs.get(0).getRefSource());
        assertEquals("DRAFT", refs.get(0).getEditingStatus());
    }

    @Test
    void onlineOnlyWithPendingUnboundStillExposesPendingEditingStatus() throws Exception {
        insertVersion(900L, TENANT, 400L, 3, "APPROVED", 0);
        insertVersion(902L, TENANT, 400L, 5, "PENDING_REVIEW", 0);
        insertAgent(400L, TENANT, "需求分析师", 900L, 902L, 0);
        insertSkill(TENANT, 900L, SKILL);

        List<AgentSkillRefDO> refs = dao.listActiveRefsBySkillId(SKILL, TENANT);

        assertEquals(1, refs.size());
        assertEquals(AgentSkillRefDO.SOURCE_ONLINE, refs.get(0).getRefSource());
        assertEquals("PENDING_REVIEW", refs.get(0).getEditingStatus());
    }

    @Test
    void agentsAreOrderedByIdAndSameNamesRemainDistinct() throws Exception {
        insertVersion(901L, TENANT, 402L, 1, "DRAFT", 0);
        insertVersion(900L, TENANT, 401L, 1, "DRAFT", 0);
        insertAgent(402L, TENANT, "同名员工", null, 901L, 0);
        insertAgent(401L, TENANT, "同名员工", null, 900L, 0);
        insertSkill(TENANT, 901L, SKILL);
        insertSkill(TENANT, 900L, SKILL);

        List<AgentSkillRefDO> refs = dao.listActiveRefsBySkillId(SKILL, TENANT);

        assertEquals(2, refs.size());
        assertEquals(401L, refs.get(0).getAgentId().longValue());
        assertEquals(402L, refs.get(1).getAgentId().longValue());
        assertEquals("同名员工", refs.get(0).getAgentName());
    }

    @Test
    void historicalRejectedAndDeletedVersionsDoNotBlockOrList() throws Exception {
        insertVersion(900L, TENANT, 400L, 1, "APPROVED", 0);
        insertVersion(901L, TENANT, 400L, 2, "REJECTED", 1);
        insertVersion(902L, TENANT, 400L, 3, "APPROVED", 0);
        insertAgent(400L, TENANT, "需求分析师", 902L, null, 0);
        insertSkill(TENANT, 900L, SKILL);
        insertSkill(TENANT, 901L, SKILL);
        insertSkill(TENANT, 902L, OTHER_SKILL);

        assertTrue(dao.listActiveRefsBySkillId(SKILL, TENANT).isEmpty());
    }

    @Test
    void deletedAgentAndDeletedVersionAreIgnored() throws Exception {
        insertVersion(900L, TENANT, 400L, 1, "APPROVED", 0);
        insertAgent(400L, TENANT, "已删除员工", 900L, null, 1);
        insertSkill(TENANT, 900L, SKILL);

        insertVersion(903L, TENANT, 401L, 1, "APPROVED", 1);
        insertAgent(401L, TENANT, "已删除版本", 903L, null, 0);
        insertSkill(TENANT, 903L, SKILL);

        assertTrue(dao.listActiveRefsBySkillId(SKILL, TENANT).isEmpty());
    }

    @Test
    void otherWorkspaceReferencesAreIgnored() throws Exception {
        insertVersion(910L, OTHER_TENANT, 410L, 1, "APPROVED", 0);
        insertAgent(410L, OTHER_TENANT, "他空间员工", 910L, null, 0);
        insertSkill(OTHER_TENANT, 910L, SKILL);

        insertVersion(900L, TENANT, 400L, 1, "APPROVED", 0);
        insertAgent(400L, TENANT, "本空间员工", 900L, null, 0);
        insertSkill(TENANT, 900L, OTHER_SKILL);

        assertTrue(dao.listActiveRefsBySkillId(SKILL, TENANT).isEmpty());
        assertTrue(dao.listActiveRefsBySkillId(OTHER_SKILL, TENANT).size() == 1);
    }
}
