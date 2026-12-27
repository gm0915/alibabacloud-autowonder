package com.aliyun.autowonder.conversation;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ManagedPendingAdmissionMySqlTest {
    @Test void boundedIndexPageAndSameAttemptCasOnlyRetryUnownedManagedTurns() throws Exception {
        assumeTrue(DockerClientFactory.instance().isDockerAvailable(), "requires real MySQL");
        var image = DockerImageName.parse(System.getProperty("managed.mysql.image","mysql:8.4.4")).asCompatibleSubstituteFor("mysql");
        try (var mysql = new MySQLContainer<>(image)) {
            mysql.start();
            var ds = new DriverManagerDataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
            var jdbc = new JdbcTemplate(ds);
            String schema = java.nio.file.Files.readString(java.nio.file.Path.of("docs/autowonder-schema.sql"));
            for (String table : List.of("executor","agent_conversation","agent_conversation_turn")) {
                var ddl = java.util.regex.Pattern.compile("(?ms)^CREATE TABLE IF NOT EXISTS `" + table
                        + "` \\(.*?^\\) ENGINE=[^\\n]*?;$").matcher(schema);
                assertTrue(ddl.find(), "Missing canonical DDL for " + table);
                jdbc.execute(ddl.group());
            }
            jdbc.update("INSERT INTO executor(id,tenant_id,agent_id,name,management_mode) VALUES (1,7,1,'managed-test','managed'),(2,7,2,'legacy-test','legacy')");
            jdbc.update("INSERT INTO agent_conversation(id,tenant_id,agent_id,channel,channel_conversation_id,executor_id) VALUES (1,7,1,'PLATFORM_ASSISTANT','conv1',1),(2,7,2,'PLATFORM_ASSISTANT','conv2',2),(3,8,1,'PLATFORM_ASSISTANT','conv3',1)");
            for (long id=1;id<=8;id++) {
                jdbc.update("INSERT INTO agent_conversation_turn(id,tenant_id,conversation_id,direction,status,gmt_create,dispatch_attempt) VALUES (?,7,1,'IN','PROCESSING',NOW()-INTERVAL 1 HOUR,1)",id);
            }
            jdbc.update("UPDATE agent_conversation_turn SET conversation_id=2 WHERE id=2");
            jdbc.update("UPDATE agent_conversation_turn SET owner_worker_generation=1 WHERE id=3");
            jdbc.update("UPDATE agent_conversation_turn SET tenant_id=8,conversation_id=3 WHERE id=4");
            jdbc.update("UPDATE agent_conversation_turn SET status='CANCELED' WHERE id=6");
            jdbc.update("UPDATE agent_conversation_turn SET last_dispatch_at=NOW() WHERE id=7");
            jdbc.update("UPDATE agent_conversation_turn SET direction='OUT' WHERE id=8");
            var factory=new SqlSessionFactoryBean(); factory.setDataSource(ds);
            factory.setMapperLocations(new ClassPathResource("mapping/AgentConversationTurnDao.xml"));
            var dao=new SqlSessionTemplate(factory.getObject()).getMapper(AgentConversationTurnDao.class);
            int retrySeconds=10;
            var first=dao.managedRecoveryPageIds(0,3);
            assertEquals(List.of(1L,2L,3L),first);
            assertEquals(List.of(1L),dao.listPendingManagedAdmissions(first,retrySeconds).stream().map(AgentConversationTurnDO::getId).toList());
            var second=dao.managedRecoveryPageIds(3,3);
            assertEquals(List.of(4L,5L,7L),second);
            assertEquals(List.of(5L),dao.listPendingManagedAdmissions(second,retrySeconds).stream().map(AgentConversationTurnDO::getId).toList());
            assertTrue(dao.managedRecoveryPageIds(7,3).isEmpty());
            assertEquals(0,dao.touchPendingManagedAdmission(7,1,1,2,retrySeconds));
            assertEquals(1,dao.touchPendingManagedAdmission(7,1,1,1,retrySeconds));
            assertEquals(0,dao.touchPendingManagedAdmission(7,1,1,1,retrySeconds));
            // Each individual ownership field must prevent a retry that raced the initial read.
            for (String owner : List.of("owner_executor_id","execution_epoch","owner_worker_generation")) {
                jdbc.update("UPDATE agent_conversation_turn SET " + owner + "=1 WHERE id=5");
                assertEquals(0,dao.touchPendingManagedAdmission(7,1,5,1,retrySeconds),owner);
                assertTrue(dao.listPendingManagedAdmissions(List.of(5L),retrySeconds).isEmpty(),owner);
                jdbc.update("UPDATE agent_conversation_turn SET " + owner + "=NULL WHERE id=5");
            }
            assertEquals(1,jdbc.queryForObject("SELECT dispatch_attempt FROM agent_conversation_turn WHERE id=1",Integer.class));
            // A small all-processing fixture can legitimately favor a full covering-index scan.
            // Keep completed history in the plan sample so the active-key range must remain selective.
            jdbc.update("INSERT INTO agent_conversation_turn(id,tenant_id,conversation_id,direction,status) VALUES(1000,7,1,'IN','SUCCESS')");
            for (int offset=1;offset<2048;offset*=2) {
                jdbc.update("INSERT INTO agent_conversation_turn(id,tenant_id,conversation_id,direction,status) SELECT id+?,tenant_id,conversation_id,direction,status FROM agent_conversation_turn WHERE id>=1000",offset);
            }
            jdbc.update("INSERT INTO executor(id,tenant_id,agent_id,name,management_mode) SELECT id+10000,7,1,'history','legacy' FROM agent_conversation_turn WHERE id>=1000");
            jdbc.update("INSERT INTO agent_conversation(id,tenant_id,agent_id,channel,channel_conversation_id,executor_id) SELECT id,tenant_id,1,'PLATFORM_ASSISTANT',CONCAT('history-',id),id FROM executor WHERE id>=10000");
            jdbc.execute("ANALYZE TABLE agent_conversation_turn,agent_conversation,executor");
            var cfg=factory.getObject().getConfiguration();
            String namespace=AgentConversationTurnDao.class.getName()+".";
            String pageSql=cfg.getMappedStatement(namespace+"managedRecoveryPageIds")
                    .getBoundSql(java.util.Map.of("afterId",3L,"limit",3)).getSql();
            var plan=jdbc.queryForMap("EXPLAIN "+pageSql,3L,3);
            assertEquals("idx_turn_recovery_cursor",plan.get("key"));
            assertEquals("range",plan.get("type"));
            String candidateSql=cfg.getMappedStatement(namespace+"listPendingManagedAdmissions")
                    .getBoundSql(java.util.Map.of("ids",List.of(1L,5L,7L),"retrySeconds",retrySeconds)).getSql();
            var candidates=jdbc.queryForList("EXPLAIN "+candidateSql,1L,5L,7L,retrySeconds,retrySeconds);
            assertEquals(3,candidates.size());
            for (var row:candidates) {
                assertEquals("PRIMARY",row.get("key"),row.toString());
                assertEquals("t".equals(row.get("table"))?"range":"eq_ref",row.get("type"),row.toString());
            }
        }
    }
}
