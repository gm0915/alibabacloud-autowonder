package com.aliyun.autowonder.dispatch;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class DispatchLiveActivityWindowDaoTest {

    @Test
    void windowIsBoundedNewestFirstAndCarriesTheOlderLookaheadId() throws Exception {
        var ds = new org.springframework.jdbc.datasource.DriverManagerDataSource(
                "jdbc:h2:mem:live-activity-window;MODE=MySQL", "sa", "");
        try (var connection = ds.getConnection(); var sql = connection.createStatement()) {
            sql.execute("CREATE TABLE dispatch_runtime_event (id BIGINT, tenant_id BIGINT, dispatch_id BIGINT, "
                    + "workitem_id BIGINT, agent_id BIGINT, event_id VARCHAR(32), seq BIGINT, event_type VARCHAR(32), "
                    + "step_id BIGINT, step_key VARCHAR(32), step_order INT, step_name VARCHAR(32), "
                    + "message VARCHAR(200), error VARCHAR(200), detail_json VARCHAR(1000), "
                    + "event_time TIMESTAMP, gmt_create TIMESTAMP)");
            for (int id = 1; id <= 250; id++) {
                sql.execute("INSERT INTO dispatch_runtime_event (id,tenant_id,dispatch_id,agent_id,event_type) "
                        + "VALUES (" + id + ",7,3,5,'step.progress')");
            }
            // Another tenant and dispatch must never leak into the window.
            sql.execute("INSERT INTO dispatch_runtime_event (id,tenant_id,dispatch_id) VALUES (999,8,3),(1000,7,4)");
            try (var session = openSession(ds)) {
                var dao = session.getMapper(DispatchRuntimeEventDao.class);
                var window = dao.listLiveActivityWindow(7, 3, 50, 1024L);
                assertEquals(50, window.size());
                // Ascending arrival order for projection, newest row last.
                assertEquals(201L, window.get(0).getId());
                assertEquals(250L, window.get(window.size() - 1).getId());
                // The oldest projected row still sees the next older row outside the window.
                assertEquals(200L, window.get(0).getOlderId());
                assertEquals(201L, window.get(1).getOlderId());

                // A page that covers the whole history has no older lookahead id.
                var whole = dao.listLiveActivityWindow(7, 3, 250, 1024L);
                assertEquals(250, whole.size());
                assertEquals(1L, whole.get(0).getId());
                assertNull(whole.get(0).getOlderId());
            }
        }
    }

    @Test
    void payloadBudgetOmitsOversizedColumnsWithoutLosingNewestRows() throws Exception {
        var ds = new org.springframework.jdbc.datasource.DriverManagerDataSource(
                "jdbc:h2:mem:live-activity-budget;MODE=MySQL", "sa", "");
        try (var connection = ds.getConnection(); var sql = connection.createStatement()) {
            sql.execute("CREATE TABLE dispatch_runtime_event (id BIGINT, tenant_id BIGINT, dispatch_id BIGINT, "
                    + "workitem_id BIGINT, agent_id BIGINT, event_id VARCHAR(32), seq BIGINT, event_type VARCHAR(32), "
                    + "step_id BIGINT, step_key VARCHAR(32), step_order INT, step_name VARCHAR(32), "
                    + "message VARCHAR(200), error VARCHAR(200), detail_json VARCHAR(1000), "
                    + "event_time TIMESTAMP, gmt_create TIMESTAMP)");
            sql.execute("INSERT INTO dispatch_runtime_event (id,tenant_id,dispatch_id,message) VALUES "
                    + "(801,7,8,'abc'),(802,7,8,'中文'),(803,7,8,'abcdefghijkl'),(804,7,8,'xyz')");
            try (var session = openSession(ds)) {
                var dao = session.getMapper(DispatchRuntimeEventDao.class);
                var newest = dao.listLiveActivityWindow(7, 8, 200, 9L);
                // The cumulative budget keeps only the newest row; the rest is older history.
                assertEquals(1, newest.size());
                assertEquals("xyz", newest.get(0).getMessage());
                assertEquals(803L, newest.get(0).getOlderId());

                // A larger budget keeps the bulky row and its neighbour, and the next older row is flagged.
                var wide = dao.listLiveActivityWindow(7, 8, 3, 15L);
                assertEquals(List.of(803L, 804L),
                        wide.stream().map(DispatchRuntimeEventDO::getId).toList());
                assertEquals("abcdefghijkl", wide.get(0).getMessage());
                assertEquals(802L, wide.get(0).getOlderId());
                assertEquals("xyz", wide.get(1).getMessage());

                sql.execute("INSERT INTO dispatch_runtime_event (id,tenant_id,dispatch_id,message) "
                        + "VALUES (805,7,9,'12345678901234567890')");
                var oversized = dao.listLiveActivityWindow(7, 9, 3, 10L);
                // A single row over the per-row budget stays visible but its payload is omitted.
                assertEquals(1, oversized.size());
                assertNull(oversized.get(0).getMessage());
                assertEquals(20L, oversized.get(0).getOmittedPayloadBytes());
                assertNull(oversized.get(0).getOlderId());
            }
        }
    }

    private org.apache.ibatis.session.SqlSession openSession(
            org.springframework.jdbc.datasource.DriverManagerDataSource ds) throws Exception {
        var configuration = new org.apache.ibatis.session.Configuration();
        configuration.setMapUnderscoreToCamelCase(true);
        configuration.setEnvironment(new org.apache.ibatis.mapping.Environment("test",
                new org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory(), ds));
        String resource = "mapping/DispatchRuntimeEventDao.xml";
        try (var input = getClass().getResourceAsStream("/" + resource)) {
            new org.apache.ibatis.builder.xml.XMLMapperBuilder(input, configuration, resource,
                    configuration.getSqlFragments()).parse();
        }
        return new org.apache.ibatis.session.SqlSessionFactoryBuilder().build(configuration).openSession();
    }
}
