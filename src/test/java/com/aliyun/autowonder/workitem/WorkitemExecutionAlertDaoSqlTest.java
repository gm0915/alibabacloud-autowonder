package com.aliyun.autowonder.workitem;

import org.junit.jupiter.api.Test;

import java.util.Date;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pins the candidate SQL that makes scans bounded and cursor-free (CR-04). */
class WorkitemExecutionAlertDaoSqlTest {

    private static org.apache.ibatis.session.Configuration configuration(String databaseId) throws Exception {
        var configuration = new org.apache.ibatis.session.Configuration();
        configuration.setDatabaseId(databaseId);
        try (var input = WorkitemExecutionAlertDaoSqlTest.class
                .getResourceAsStream("/mapping/WorkitemExecutionAlertDao.xml")) {
            new org.apache.ibatis.builder.xml.XMLMapperBuilder(input, configuration,
                    "mapping/WorkitemExecutionAlertDao.xml", configuration.getSqlFragments()).parse();
        }
        return configuration;
    }

    private static String sql(org.apache.ibatis.session.Configuration configuration, String statement,
                              Map<String, Object> params) {
        return configuration.getMappedStatement(WorkitemExecutionAlertDao.class.getName() + "." + statement)
                .getBoundSql(params).getSql().replaceAll("\\s+", " ").trim();
    }

    @Test
    void terminalCandidatesSkipHandledEpisodesAndTakeTheNewestFirst() throws Exception {
        for (String databaseId : new String[]{"autowonder-source-aware", "autowonder-legacy"}) {
            var configuration = configuration(databaseId);
            Map<String, Object> params = new HashMap<>();
            params.put("activationTime", new Date(1_700_000_000_000L));
            params.put("limit", 100);

            String sql = sql(configuration, "listTerminalCandidates", params);

            assertTrue(sql.contains("LEFT JOIN workitem_execution_alert_state s"));
            assertTrue(sql.contains("s.episode_open = 0 OR s.notified = 0"));
            assertTrue(sql.contains("ORDER BY d.gmt_modified DESC, d.id DESC"));
            assertFalse(sql.contains("d.id > ?"), "terminal scan must not depend on a wrapping id cursor");
            if ("autowonder-legacy".equals(databaseId)) {
                assertFalse(sql.contains("source_type = 'WORKITEM'"));
            } else {
                assertTrue(sql.contains("d.source_type = 'WORKITEM'"));
            }
        }
    }

    @Test
    void stalledCandidatesSkipTheSameAlreadyNotifiedIdleAnchor() throws Exception {
        for (String databaseId : new String[]{"autowonder-source-aware", "autowonder-legacy"}) {
            var configuration = configuration(databaseId);
            Map<String, Object> params = new HashMap<>();
            params.put("windowStart", new Date(1_699_000_000_000L));
            params.put("cutoff", new Date(1_700_000_000_000L));
            params.put("limit", 100);

            String sql = sql(configuration, "listStalledCandidates", params);

            assertTrue(sql.contains("s.idle_anchor IS NULL OR s.idle_anchor <> d.gmt_modified"));
            assertTrue(sql.contains("s.notified = 0"));
            assertTrue(sql.contains("ORDER BY d.gmt_modified DESC, d.id DESC"));
            assertFalse(sql.contains("d.id > ?"));
        }
    }

    @Test
    void openEpisodesAreRecheckedOnlyWhenTheirObservationIsStale() throws Exception {
        Map<String, Object> params = new HashMap<>();
        params.put("staleBefore", new Date(1_700_000_000_000L));
        params.put("limit", 100);

        String sql = sql(configuration("autowonder-legacy"), "listOpenEpisodeCandidates", params);

        assertTrue(sql.contains("s.episode_open = 1"));
        assertTrue(sql.contains("s.last_observed_at IS NULL OR s.last_observed_at <= ?"));
        assertTrue(sql.contains("ORDER BY s.last_observed_at ASC, s.workitem_id ASC"));
        assertFalse(sql.contains("s.workitem_id > ?"));
    }

    @Test
    void categoryFactsPageByWorkitemId() throws Exception {
        Map<String, Object> params = new HashMap<>();
        params.put("statusNodeId", 5L);
        params.put("afterId", 40L);
        params.put("limit", 1000);

        String sql = sql(configuration("autowonder-legacy"), "listLiveWorkitemIdsByStatusNodeAfter", params);

        assertTrue(sql.contains("status_node_id = ?"));
        assertTrue(sql.contains("id > ?"));
        assertTrue(sql.contains("ORDER BY id ASC"));
    }
}