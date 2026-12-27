package com.aliyun.autowonder.insights;

import org.junit.jupiter.api.Test;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.*;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class SquadDeliveryDaoTest {
    private static final List<String> MAPPERS = List.of("DashboardDao", "WorkitemDao", "SquadDeliveryDao");

    private static Configuration configuration(DriverManagerDataSource ds) throws Exception {
        var config = new Configuration(new Environment("test", new JdbcTransactionFactory(), ds));
        config.setDatabaseId("autowonder-source-aware");
        for (String name : MAPPERS) {
            try (var stream = Files.newInputStream(Path.of("src/main/resources/mapping/" + name + ".xml"))) {
                new XMLMapperBuilder(stream, config, name, config.getSqlFragments()).parse();
            }
        }
        return config;
    }

    @Test void countsSquadsByCurrentActiveMembershipAndKeepsUnassignedRow() throws Exception {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE workitem(id BIGINT,tenant_id BIGINT,creator_id BIGINT,assignee_type VARCHAR,assignee_ref BIGINT,assign_operator_id BIGINT,work_type VARCHAR,status_node_id BIGINT,gmt_create TIMESTAMP,gmt_modified TIMESTAMP,is_deleted INT)");
        jdbc.execute("CREATE TABLE status_node(id BIGINT,tenant_id BIGINT,category VARCHAR)");
        jdbc.execute("CREATE TABLE dispatch(id BIGINT,tenant_id BIGINT,workitem_id BIGINT,agent_id BIGINT,source_type VARCHAR,status VARCHAR,gmt_create TIMESTAMP,gmt_modified TIMESTAMP,is_deleted INT)");
        jdbc.execute("CREATE TABLE workitem_event(tenant_id BIGINT,workitem_id BIGINT,gmt_create TIMESTAMP)");
        jdbc.execute("CREATE TABLE dispatch_request(dispatch_id BIGINT,tenant_id BIGINT,kind VARCHAR,status VARCHAR,expires_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE squad(id BIGINT,tenant_id BIGINT,name VARCHAR,is_deleted INT,status INT)");
        jdbc.execute("CREATE TABLE squad_member(tenant_id BIGINT,squad_id BIGINT,agent_id BIGINT)");
        jdbc.execute("CREATE TABLE agent(id BIGINT,tenant_id BIGINT,is_deleted INT)");
        jdbc.execute("CREATE TABLE agent_conversation(id BIGINT,tenant_id BIGINT,agent_id BIGINT,channel VARCHAR,biz_ref_type VARCHAR,biz_ref_id BIGINT,deleted_at TIMESTAMP)");

        jdbc.execute("INSERT INTO squad VALUES(1,9,'前端缺陷交付小队',0,0),(2,9,'数据洞察小队',0,0),(3,9,'停用小队',0,1),(4,9,'已删小队',1,0),(5,9,'零值小队',0,0),(6,99,'其他租户小队',0,0)");
        jdbc.execute("INSERT INTO agent VALUES(101,9,0),(102,9,0),(103,9,1),(104,9,0),(105,9,0)");
        jdbc.execute("INSERT INTO squad_member VALUES(9,1,101),(9,2,102),(9,3,102),(9,4,102),(9,1,103),(9,3,105),(9,4,105)");
        jdbc.execute("INSERT INTO status_node VALUES(1,9,'DONE'),(2,9,'IN_PROGRESS'),(3,9,'INIT'),(4,9,'CANCELED')");
        // w10 小队1+小队2 双计且同队派发/澄清会话只计一次；w11 澄清会话归小队2；w12 仅已删数字人/无小队/停用与已删小队派发→未归属；
        // w13 CANCELED 剔除；w14/w16/w17/w18 仅小队2来源或未归属来源；w15 周期内新建无归属；w19 非活跃派发仍计入归属；w20 待决策归小队2。
        jdbc.execute("INSERT INTO workitem VALUES"
            + "(10,9,999,'AGENT',NULL,101,'REQ',1,'2025-12-30','2026-01-06',0),"
            + "(11,9,999,'HUMAN',7,NULL,'TASK',2,'2025-12-30','2026-01-06',0),"
            + "(12,9,999,'AGENT',NULL,104,'TASK',2,'2025-12-30','2026-01-06',0),"
            + "(13,9,999,'AGENT',NULL,101,'TASK',4,'2025-12-30','2026-01-06',0),"
            + "(14,9,999,'AGENT',NULL,102,'TASK',3,'2025-12-30','2026-01-06',0),"
            + "(15,9,999,'HUMAN',7,NULL,'TASK',3,'2026-01-06','2026-01-06',0),"
            + "(16,9,999,'AGENT',NULL,102,'TASK',3,'2025-12-30','2026-01-06',0),"
            + "(17,9,999,'AGENT',NULL,102,'TASK',3,'2025-12-30','2026-01-06',0),"
            + "(18,9,999,'AGENT',NULL,102,'TASK',3,'2025-12-30','2026-01-06',0),"
            + "(19,9,999,'AGENT',NULL,102,'TASK',2,'2025-12-30','2026-01-06',0),"
            + "(20,9,999,'HUMAN',7,NULL,'TASK',2,'2025-12-30','2026-01-06',0)");
        jdbc.execute("INSERT INTO dispatch VALUES"
            + "(1,9,10,101,'WORKITEM','SUCCEEDED','2026-01-01','2026-01-06',0),"
            + "(2,9,10,102,'WORKITEM','SUCCEEDED','2026-01-01','2026-01-06',0),"
            + "(3,9,10,101,'SCHEDULED_TASK_RUN','SUCCEEDED','2026-01-05','2026-01-06',0),"
            + "(4,9,12,104,'WORKITEM','SUCCEEDED','2026-01-05','2026-01-06',0),"
            + "(5,9,12,103,'WORKITEM','SUCCEEDED','2026-01-05','2026-01-06',0),"
            + "(6,9,12,105,'WORKITEM','SUCCEEDED','2026-01-05','2026-01-06',0),"
            + "(7,9,13,101,'WORKITEM','SUCCEEDED','2026-01-05','2026-01-06',0),"
            + "(8,9,14,102,'WORKITEM','SUCCEEDED','2026-01-05','2026-01-06',0),"
            + "(9,9,18,102,'SCHEDULED_TASK_RUN','SUCCEEDED','2026-01-05','2026-01-06',0),"
            + "(10,9,19,102,'WORKITEM','PENDING','2026-01-05','2026-01-06',0),"
            + "(11,9,20,102,'WORKITEM','SUCCEEDED','2025-12-29','2025-12-29',0)");
        jdbc.execute("INSERT INTO agent_conversation VALUES"
            + "(1,9,101,'WORKITEM_CLARIFICATION','WORKITEM',10,NULL),"
            + "(2,9,102,'WORKITEM_CLARIFICATION','WORKITEM',11,NULL),"
            + "(3,9,102,'WORKITEM_PRD','WORKITEM',16,NULL),"
            + "(4,9,102,'WORKITEM_CLARIFICATION','WORKITEM',17,'2026-01-02 00:00:00'),"
            + "(5,9,102,'WORKITEM_CLARIFICATION','TASK',18,NULL)");
        jdbc.execute("INSERT INTO workitem_event VALUES(9,11,'2026-01-05'),(9,16,'2026-01-05'),(9,17,'2026-01-05'),(9,18,'2026-01-05'),(9,20,'2026-01-05')");

        try (var session = new SqlSessionFactoryBuilder().build(configuration(ds)).openSession()) {
            var dao = session.getMapper(SquadDeliveryDao.class);
            var rows = dao.counts(9, java.sql.Timestamp.valueOf("2026-01-01 00:00:00"), java.sql.Timestamp.valueOf("2026-01-07 00:00:00"));
            Map<Long, SquadDeliveryService.SquadCount> bySquad = new HashMap<>();
            SquadDeliveryService.SquadCount unassigned = null;
            for (var row : rows) {
                if (row.getSquadId() == null) unassigned = row; else bySquad.put(row.getSquadId(), row);
            }
            assertEquals(2, bySquad.size());
            var first = bySquad.get(1L);
            assertNotNull(first);
            assertEquals(1, first.getTotal());          // 仅 w10，同队派发+澄清会话去重
            assertEquals(1, first.getCompleted());      // w10 周期内 DONE 交付成功；w13 CANCELED 不混入
            assertEquals(1, first.getRequirements());   // w10 为 REQ 且成功
            assertEquals(0, first.getCreated());        // 周期前创建，不计 created
            assertEquals(0, first.getInProgress());
            assertEquals(0, first.getNotStarted());
            assertEquals(0, first.getPendingDecision());
            var second = bySquad.get(2L);
            assertNotNull(second);
            assertEquals(6, second.getTotal());         // w10 双计 + w11 澄清 + w14/w19 派发 + w16 PRD + w20 待决策
            assertEquals(1, second.getCompleted());
            assertEquals(1, second.getRequirements());
            assertEquals(2, second.getInProgress());    // w11、w19
            assertEquals(2, second.getNotStarted());    // w14、w16
            assertEquals(1, second.getPendingDecision());// w20
            assertEquals(0, second.getCreated());
            assertNotNull(unassigned);
            assertEquals(4, unassigned.getTotal());     // w12(已删/无小队/停用与已删小队) + w15 + w17(会话软删) + w18(非 WORKITEM 来源)
            assertEquals(1, unassigned.getCreated());   // w15 周期内新建
            assertEquals(1, unassigned.getInProgress());// w12
            assertEquals(3, unassigned.getNotStarted());// w15、w17、w18
            assertEquals(0, unassigned.getCompleted());
            assertFalse(bySquad.containsKey(3L));       // 停用小队不成行
            assertFalse(bySquad.containsKey(4L));       // 已删小队不成行
        }
    }

    @Test void squadsReturnsActiveSquadsOfTenantOnly() throws Exception {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE squad(id BIGINT,tenant_id BIGINT,name VARCHAR,is_deleted INT,status INT)");
        jdbc.execute("INSERT INTO squad VALUES(1,9,'启用一',0,0),(2,9,'启用二',0,0),(3,9,'停用',0,1),(4,9,'已删',1,0),(6,99,'其他租户',0,0)");
        try (var session = new SqlSessionFactoryBuilder().build(configuration(ds)).openSession()) {
            var rows = session.getMapper(SquadDeliveryDao.class).squads(9);
            assertEquals(List.of(1L, 2L), rows.stream().map(SquadDeliveryService.Squad::getSquadId).toList());
            assertEquals(List.of("启用一", "启用二"), rows.stream().map(SquadDeliveryService.Squad::getSquadName).toList());
        }
    }
}
