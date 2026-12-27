package com.aliyun.autowonder.workitem;

import com.aliyun.autowonder.dispatch.DispatchRuntimeEventDao;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BrowserReadWindowDaoTest {
    @Test
    void qcaAdmissionSourceXmlSelectsOnlyAScopedBoolean() throws Exception {
        // H2 does not support these MySQL JSON functions; this checks source XML, not MySQL execution.
        for (String databaseId : java.util.List.of("autowonder-legacy", "autowonder-source-aware")) {
            var configuration = new org.apache.ibatis.session.Configuration();
            configuration.setDatabaseId(databaseId);
            String resource = "mapping/DispatchRuntimeEventDao.xml";
            try (var input = getClass().getResourceAsStream("/" + resource)) {
                new org.apache.ibatis.builder.xml.XMLMapperBuilder(input, configuration, resource,
                        configuration.getSqlFragments()).parse();
            }
            String statementId = DispatchRuntimeEventDao.class.getName() + ".isQcaDispatch";
            assertTrue(configuration.hasStatement(statementId));
            var statement = configuration.getMappedStatement(statementId);
            assertEquals(Boolean.class, statement.getResultMaps().get(0).getType());
            var bound = statement.getBoundSql(java.util.Map.of("tenantId", 1L, "dispatchId", 44L));
            String sql = bound.getSql().replaceAll("\\s+", " ").trim();
            assertTrue(sql.startsWith("SELECT COALESCE(JSON_UNQUOTE(JSON_EXTRACT(provider_config_snapshot, '$.provider_id')) = 'qca', FALSE)"));
            assertTrue(sql.contains("FROM dispatch WHERE tenant_id = ? AND id = ? AND is_deleted = 0"));
            assertFalse(sql.matches("(?is).*SELECT\\s+\\*.*"));
            assertEquals(java.util.List.of("tenantId", "dispatchId"),
                    bound.getParameterMappings().stream().map(org.apache.ibatis.mapping.ParameterMapping::getProperty).toList());
        }
    }

    @Test
    void windowsAreBoundedScopedAndOrderedForBothSchemas() throws Exception {
        for (String databaseId : java.util.List.of("autowonder-legacy", "autowonder-source-aware")) {
            var ds = new org.springframework.jdbc.datasource.DriverManagerDataSource(
                    "jdbc:h2:mem:browser-window-" + databaseId + ";MODE=MySQL", "sa", "");
            try (var connection = ds.getConnection(); var sql = connection.createStatement()) {
                sql.execute("CREATE TABLE workitem_comment (id BIGINT, tenant_id BIGINT, workitem_id BIGINT, source_type VARCHAR(32), gmt_create TIMESTAMP)");
                sql.execute("CREATE TABLE workitem_event (id BIGINT, tenant_id BIGINT, workitem_id BIGINT, gmt_create TIMESTAMP)");
                for (int id = 1; id <= 130; id++) {
                    sql.execute("INSERT INTO workitem_comment VALUES (" + id + ",7,1,'WORKITEM','2026-11-03 10:00:00')");
                }
                sql.execute("INSERT INTO workitem_event VALUES (999,8,1,'2026-11-03 11:00:00'), (1000,7,2,'2026-11-03 11:00:00'), (130,7,1,'2026-11-03 10:00:00')");
                if (databaseId.endsWith("source-aware")) sql.execute("INSERT INTO workitem_comment VALUES (1001,7,1,'SCHEDULED_TASK_RUN','2026-11-03 11:00:00')");
                sql.execute("CREATE TABLE dispatch_runtime_event (id BIGINT, tenant_id BIGINT, dispatch_id BIGINT, workitem_id BIGINT, agent_id BIGINT, event_id VARCHAR(32), seq BIGINT, event_type VARCHAR(32), step_id VARCHAR(32), step_key VARCHAR(32), step_order INT, step_name VARCHAR(32), message VARCHAR(32), error VARCHAR(32), detail_json VARCHAR(200), event_time TIMESTAMP, gmt_create TIMESTAMP)");
                for (int id = 1; id <= 250; id++) sql.execute("INSERT INTO dispatch_runtime_event (id,tenant_id,dispatch_id,seq) VALUES (" + id + ",7,3,1)");
                sql.execute("INSERT INTO dispatch_runtime_event (id,tenant_id,dispatch_id) VALUES (999,8,3),(1000,7,4)");
                var configuration = new org.apache.ibatis.session.Configuration();
                configuration.setMapUnderscoreToCamelCase(true);
                configuration.setDatabaseId(databaseId);
                configuration.setEnvironment(new org.apache.ibatis.mapping.Environment("test",
                        new org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory(), ds));
                for (String mapper : java.util.List.of("WorkitemEventDao", "DispatchRuntimeEventDao")) {
                    String resource = "mapping/" + mapper + ".xml";
                    try (var input = getClass().getResourceAsStream("/" + resource)) {
                        new org.apache.ibatis.builder.xml.XMLMapperBuilder(input, configuration, resource, configuration.getSqlFragments()).parse();
                    }
                }
                try (var session = new org.apache.ibatis.session.SqlSessionFactoryBuilder().build(configuration).openSession()) {
                    var timeline = session.getMapper(WorkitemEventDao.class);
                    var first = timeline.listWindowKeys(7L, 1L, 0);
                    assertEquals(51, first.size());
                    assertEquals("system", first.get(0).getType());
                    assertEquals(130L, first.get(0).getId());
                    assertEquals(81L, timeline.listWindowKeys(7L, 1L, 50).get(0).getId());
                    var logs = session.getMapper(DispatchRuntimeEventDao.class);
                    var tail = logs.listTracePage(7, 3, null, 200, 1024L);
                    assertEquals(200, tail.size());
                    assertEquals(250L, tail.get(199).getId());
                    assertEquals(51L, tail.get(0).getId());
                    assertEquals(50L, tail.get(0).getOlderId());
                    assertEquals(250L, logs.latestArrivalId(7, 3));
                    var history = logs.listTracePage(7, 3, 51L, 200, 1024L);
                    assertEquals(50, history.size());
                    assertEquals(50L, history.get(49).getId());
                    assertNull(history.get(0).getOlderId());
                    // Small budgets exercise the same SQL boundary with multibyte UTF-8 data.
                    sql.execute("INSERT INTO dispatch_runtime_event (id,tenant_id,dispatch_id,message) VALUES "
                            + "(801,7,8,'abc'),(802,7,8,'中文'),(803,7,8,'abcdefghijkl'),(804,7,8,'xyz')");
                    connection.commit();
                    var newest = logs.listTracePage(7, 8, null, 200, 9);
                    assertEquals(1, newest.size());
                    assertEquals("xyz", newest.get(0).getMessage());
                    assertEquals(803L, newest.get(0).getOlderId());
                    var oversized = logs.listTracePage(7, 8, 804L, 200, 9);
                    assertEquals(1, oversized.size());
                    assertEquals(803L, oversized.get(0).getId());
                    assertNull(oversized.get(0).getMessage());
                    assertEquals(12L, oversized.get(0).getOmittedPayloadBytes());
                    var oldest = logs.listTracePage(7, 8, 803L, 200, 9);
                    assertEquals(java.util.List.of("abc", "中文"),
                            oldest.stream().map(row -> row.getMessage()).toList());
                    assertNull(oldest.get(0).getOlderId());
                }
            }
        }
    }
}
