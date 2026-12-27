package com.aliyun.autowonder.squad;

import com.aliyun.autowonder.access.WorkspaceDomainGuard;
import com.aliyun.autowonder.agent.AgentDao;
import com.aliyun.autowonder.agent.AgentService;
import com.aliyun.autowonder.agent.AgentVersionDao;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.dispatch.ManagedWriteGuard;
import com.aliyun.autowonder.sdlc.SdlcDao;
import com.aliyun.autowonder.sdlc.SdlcService;
import com.aliyun.autowonder.sdlc.SdlcStepDao;
import com.aliyun.autowonder.sdlc.SdlcVersionDao;
import com.aliyun.autowonder.sdlc.SdlcVersionService;
import com.aliyun.autowonder.squad.dto.CreateSquadRequest;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

@Testcontainers(disabledWithoutDocker = true)
class InitialPlanMySqlTest {
    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4.4");

    @Test
    void migrateExistingSquadThenGenerateAndReplayAgainstRealMappers() throws Exception {
        var ds = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        var jdbc = new JdbcTemplate(ds);
        try (var connection = ds.getConnection()) {
            ScriptUtils.executeSqlScript(connection, new FileSystemResource("docs/autowonder-schema.sql"));
            jdbc.execute("ALTER TABLE squad DROP COLUMN initial_plan");
            jdbc.update("INSERT INTO squad(id,tenant_id,creator_id,name) VALUES(8,1,7,'Existing')");
            var migration = new FileSystemResource("docs/migration/V167__squad_initial_plan.sql");
            ScriptUtils.executeSqlScript(connection, migration);
            ScriptUtils.executeSqlScript(connection, migration);
        }
        var factory = new SqlSessionFactoryBean();
        factory.setDataSource(ds);
        var config = new Configuration();
        config.setMapUnderscoreToCamelCase(true);
        factory.setConfiguration(config);
        factory.setMapperLocations(Stream.of("Squad", "SquadMember", "Agent", "AgentVersion", "Sdlc",
                "SdlcStep", "SdlcVersion").map(name -> new ClassPathResource("mapping/" + name + "Dao.xml"))
                .toArray(ClassPathResource[]::new));
        var session = new SqlSessionTemplate(factory.getObject());
        var squads = session.getMapper(SquadDao.class);
        var members = session.getMapper(SquadMemberDao.class);
        var agents = session.getMapper(AgentDao.class);
        var versions = session.getMapper(AgentVersionDao.class);
        var flows = session.getMapper(SdlcDao.class);
        var steps = session.getMapper(SdlcStepDao.class);
        var history = new SdlcVersionService(session.getMapper(SdlcVersionDao.class), flows, null);
        var sdlcService = new SdlcService(flows, steps, null, null, versions, agents, history);
        var agentService = new AgentService(agents, versions, null, null, null, null, null, null,
                null, null, null, flows);
        var squadService = new SquadService(squads, members, agents, versions, flows, steps, null, null, null);
        var planning = new InitialPlanService(squads, members, agentService, sdlcService,
                mock(WorkspaceDomainGuard.class), new ObjectMapper(), new ManagedWriteGuard(null), versions);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        assertThrows(BizException.class, () -> planning.read(8, 1, 7));
        var request = new CreateSquadRequest();
        request.setInitialPlanning(true);
        request.setName("研发");
        long id = tx.execute(status -> squadService.create(request, 1, 7).getId());
        assertEquals("OPEN", planning.read(id, 1, 7).status());
        assertThrows(BizException.class, () -> planning.read(id, 1, 9));
        assertThrows(BizException.class, () -> planning.read(id, 2, 7));
        var plan = new InitialPlanService.Request(false, List.of(
                new InitialPlanService.Role("开发", "实现需求", List.of("分析", "实现")),
                new InitialPlanService.Role("评审", "检查质量", List.of()),
                new InitialPlanService.Role("文档", "整理文档", List.of("整理"))),
                List.of(new InitialPlanService.Edge(0, 1, "只留备注")));
        // Roll back the complete write set, including the receipt and version history.
        tx.executeWithoutResult(status -> {
            planning.complete(id, 1, 7, plan);
            status.setRollbackOnly();
        });
        assertEquals(0, members.countBySquad(id));
        assertEquals("OPEN", planning.read(id, 1, 7).status());
        var receipt = tx.execute(status -> planning.complete(id, 1, 7, plan));
        assertEquals(receipt, planning.read(id, 1, 7));
        assertEquals(receipt, tx.execute(status -> planning.complete(id, 1, 7, plan)));
        assertEquals(3, members.countBySquad(id));
        var dev = receipt.created().get(0);
        assertEquals("YF_KF", dev.roleCode());
        assertEquals("实现", dev.handoffStepName());
        assertEquals("只留备注，交接给YF_PS(评审)", dev.handoffText());
        assertEquals("DRAFT", agents.findById(dev.agentId()).getStatus());
        assertEquals("实现需求", versions.findByAgentAndNo(dev.agentId(), 1).getResponsibilities());
        assertEquals("YF_KF", versions.findByAgentAndNo(dev.agentId(), 1).getRoleCode());
        assertEquals(dev.sdlcId(), versions.findByAgentAndNo(dev.agentId(), 1).getSdlcId());
        assertNull(receipt.created().get(1).sdlcId());
        assertEquals("YF_PS", receipt.created().get(1).roleCode());
        assertNull(receipt.created().get(1).handoffStepName());
        assertNull(receipt.created().get(1).handoffText());
        assertEquals("DRAFT", flows.findById(dev.sdlcId()).getStatus());
        var generated = steps.listBySdlc(dev.sdlcId());
        assertEquals(List.of("分析", "实现"), generated.stream().map(s -> s.getName()).toList());
        assertEquals("", generated.get(0).getInstructionMd());
        assertEquals("只留备注，交接给YF_PS(评审)", generated.get(1).getInstructionMd());
        var docs = receipt.created().get(2);
        assertEquals("YF_WD", docs.roleCode());
        assertNotNull(docs.sdlcId());
        assertNull(docs.handoffStepName());
        assertNull(docs.handoffText());
        var docsGenerated = steps.listBySdlc(docs.sdlcId());
        assertEquals(List.of("整理"), docsGenerated.stream().map(s -> s.getName()).toList());
        assertTrue(docsGenerated.stream().allMatch(s -> "".equals(s.getInstructionMd())));
        assertEquals(docs.sdlcId(), versions.findByAgentAndNo(docs.agentId(), 1).getSdlcId());
        assertEquals("YF_WD", versions.findByAgentAndNo(docs.agentId(), 1).getRoleCode());
        assertEquals(3, jdbc.queryForObject("SELECT count(*) FROM agent WHERE tenant_id=1 AND name IN ('开发','评审','文档')", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM sdlc WHERE tenant_id=1 AND name='开发 · SDLC'", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM sdlc WHERE tenant_id=1 AND name='文档 · SDLC'", Integer.class));

        // A role without steps but with an outgoing edge gets an automatic HANDOFF step.
        var handoffRequest = new CreateSquadRequest();
        handoffRequest.setInitialPlanning(true);
        handoffRequest.setName("AutoWonder");
        long handoffSquad = tx.execute(status -> squadService.create(handoffRequest, 1, 7).getId());
        var handoffPlan = new InitialPlanService.Request(false, List.of(
                new InitialPlanService.Role("CR", "评审", List.of()),
                new InitialPlanService.Role("QA", "验收", List.of())),
                List.of(new InitialPlanService.Edge(0, 1, "CR通过后交接。")));
        var handoffReceipt = tx.execute(status -> planning.complete(handoffSquad, 1, 7, handoffPlan));
        var cr = handoffReceipt.created().get(0);
        assertEquals("AW_CR", cr.roleCode());
        assertEquals("交接", cr.handoffStepName());
        assertEquals("CR通过后交接，交接给AW_QA(QA)", cr.handoffText());
        assertNotNull(cr.sdlcId());
        assertNull(handoffReceipt.created().get(1).sdlcId());
        assertEquals("AW_QA", handoffReceipt.created().get(1).roleCode());
        var handoffSteps = steps.listBySdlc(cr.sdlcId());
        assertEquals(1, handoffSteps.size());
        assertEquals("交接", handoffSteps.get(0).getName());
        assertEquals("HANDOFF", handoffSteps.get(0).getKind());
        assertEquals("CR通过后交接，交接给AW_QA(QA)", handoffSteps.get(0).getInstructionMd());
        var crAgentVersion = versions.findByAgentAndNo(cr.agentId(), 1);
        assertEquals(cr.sdlcId(), crAgentVersion.getSdlcId());
        assertEquals("AW_CR", crAgentVersion.getRoleCode());

        // A second tab managing members invalidates onboarding, even if it empties the squad again.
        request.setName("改为手动管理");
        long manual = tx.execute(status -> squadService.create(request, 1, 7).getId());
        tx.executeWithoutResult(status -> squadService.addMembers(manual, List.of(dev.agentId()), 1));
        tx.executeWithoutResult(status -> squadService.removeMember(manual, dev.agentId(), 1));
        assertEquals(0, members.countBySquad(manual));
        assertThrows(BizException.class, () -> planning.read(manual, 1, 7));
        assertThrows(BizException.class, () -> tx.execute(status -> planning.complete(manual, 1, 7, plan)));
        assertEquals(0, members.countBySquad(manual));
    }
}
