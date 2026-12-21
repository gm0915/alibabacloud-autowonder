package com.aliyun.autowonder.dispatch.autopilot;

import com.aliyun.autowonder.dispatch.autopilot.AutopilotModels.Config;
import com.aliyun.autowonder.dispatch.autopilot.AutopilotModels.Guard;
import com.aliyun.autowonder.dispatch.autopilot.AutopilotModels.ScopeConfig;
import com.aliyun.autowonder.json.JSONObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.Date;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AutopilotStoreTest {

    private AutopilotStore store;
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        String dbName = "autopilot_" + UUID.randomUUID().toString().replace("-", "");
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:" + dbName + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa",
                ""
        );
        jdbc = new JdbcTemplate(ds);
        store = new AutopilotStore(jdbc);
        store.ensureSchema();
        assertTrue(store.isReady());
    }

    @Test
    void configGuardAndAuditArePersistedAndTenantIsolated() {
        Config def = store.loadConfig(10015L);
        assertFalse(def.enabled());
        assertEquals(AutopilotModels.MODE_LIVE, def.mode());

        ScopeConfig scope = new ScopeConfig("STRICT", List.of(101L, 102L), List.of("tf"), List.of("REQ"), 1, List.of("vpc"));
        Config saved = store.saveConfig(new Config(
                10015L, true, AutopilotModels.MODE_LIVE, 15, 4, 120, 3, true, 2,
                List.of(10032L, 10126L), List.of(10032L), scope, 9001L, 9001L, new Date(),
                new JSONObject().fluentPut("dispatched", 2)
        ));
        assertTrue(saved.enabled());
        assertEquals(AutopilotModels.MODE_LIVE, saved.mode());
        assertEquals(List.of(10032L, 10126L), saved.monitoredExecutorIds());
        assertEquals(List.of(101L, 102L), saved.scope().workitemIds());

        // Another workspace remains independent and disabled.
        assertFalse(store.loadConfig(10001L).enabled());
        assertEquals(1, store.listEnabledConfigs().size());
        assertEquals(10015L, store.listEnabledConfigs().get(0).tenantId());

        // Guards
        store.saveGuard(new Guard(10015L, 28519L, true, "Waiting ECS", 9001L, null, null, null, 0, false, 0));
        Guard g = store.loadGuard(10015L, 28519L);
        assertTrue(g.muted());
        assertEquals("Waiting ECS", g.muteReason());
        assertFalse(store.loadGuard(10001L, 28519L).muted());

        // Audit logs
        store.addAudit(10015L, "AUTO_DISPATCHED", "Dispatched #101", 101L, "Item 101", 10032L, "exec-1", 10064L, "Ajin", 9001L,
                new JSONObject().fluentPut("optionIndex", 0));
        store.addAudit(10001L, "AUTO_DISPATCHED", "Other ws", 201L, "Item 201", null, null, null, null, 9002L, null);

        var audits10015 = store.listAudits(10015L, 20);
        assertEquals(1, audits10015.size());
        assertEquals(101L, audits10015.get(0).workitemId());
        assertEquals(0, audits10015.get(0).details().getInteger("optionIndex"));

        // Updating existing config and guard rows takes the update path.
        Config updated = store.saveConfig(new Config(
                10015L, false, AutopilotModels.MODE_DRY_RUN, 25, 5, 90, 2, false, 1,
                List.of(10032L), List.of(), ScopeConfig.defaultScope(), 9001L, 9002L, null, null
        ));
        assertFalse(updated.enabled());
        assertEquals(AutopilotModels.MODE_LIVE, updated.mode());
        assertTrue(store.listEnabledConfigs().isEmpty());

        store.saveGuard(new Guard(10015L, 28519L, false, null, null, null, null, null, 0, false, 0));
        assertFalse(store.loadGuard(10015L, 28519L).muted());
    }

    @Test
    void toleratesMalformedStoredJsonAndClampsLimits() {
        jdbc.update("INSERT INTO workspace_autopilot_config(tenant_id,enabled,mode,poll_interval_seconds,"
                        + "max_dispatches_per_tick,cooldown_seconds,circuit_breaker_limit,auto_prepare_idle_cards,"
                        + "max_prepares_per_tick,monitored_executor_ids_json,auto_start_new_executor_ids_json,"
                        + "scope_json,last_tick_summary_json) VALUES(30001,0,'LIVE',20,3,180,3,1,3,?,?,?,?)",
                "{bad-json", "[]", "{bad-json", "{bad-json");
        Config loaded = store.loadConfig(30001L);
        assertEquals(AutopilotModels.MODE_LIVE, loaded.mode());
        assertTrue(loaded.monitoredExecutorIds().isEmpty());
        assertTrue(loaded.autoStartNewExecutorIds().isEmpty());
        assertEquals("ALL", loaded.scope().mode());
        assertNull(loaded.lastTickSummary());

        jdbc.update("INSERT INTO workspace_autopilot_config(tenant_id,enabled,mode,poll_interval_seconds,"
                        + "max_dispatches_per_tick,cooldown_seconds,circuit_breaker_limit,auto_prepare_idle_cards,"
                        + "max_prepares_per_tick,monitored_executor_ids_json,auto_start_new_executor_ids_json,"
                        + "scope_json,last_tick_summary_json) VALUES(30002,0,'LIVE',20,3,180,3,1,3,?,?,?,?)",
                "[1,1,-5,2]", "\"text\"",
                "{\"mode\":\"STRICT\",\"workitemIds\":[1,1,-2],\"tags\":[\" \",\"t\"],\"workTypes\":[],\"maxPriority\":9,\"titleKeywords\":null}",
                "{\"ok\":true}");
        Config second = store.loadConfig(30002L);
        assertEquals(java.util.List.of(1L, 2L), second.monitoredExecutorIds());
        assertTrue(second.autoStartNewExecutorIds().isEmpty());
        assertEquals("STRICT", second.scope().mode());
        assertEquals(java.util.List.of(1L), second.scope().workitemIds());
        assertNull(second.scope().maxPriority());
        assertEquals(java.util.List.of("t"), second.scope().tags());

        store.saveConfig(new Config(30003L, true, AutopilotModels.MODE_LIVE, 20, 3, 180, 3, true, 3,
                null, null, null, null, null, null, null));
        Config saved = store.loadConfig(30003L);
        assertTrue(saved.monitoredExecutorIds().isEmpty());
        assertEquals("ALL", saved.scope().mode());

        store.updateLastTick(30003L, new Date(), null);
        store.updateLastTick(30004L, new Date(), new JSONObject().fluentPut("k", 1));
        assertNotNull(store.loadConfig(30004L).lastTickSummary());

        store.addAudit(30001L, "E".repeat(80), "S".repeat(1200), null, "T".repeat(600),
                null, "X".repeat(300), null, "A".repeat(300), null, null);
        assertEquals(1, store.listAudits(30001L, 0).size());
        assertEquals(1, store.listAudits(30001L, 500).size());
        assertNotNull(store.loadGuards(30001L));
    }

    @Test
    void degradesGracefullyWhenSchemaCannotBeProvisioned() {
        JdbcTemplate broken = mock(JdbcTemplate.class);
        when(broken.queryForList(anyString())).thenThrow(new org.springframework.jdbc.BadSqlGrammarException("x", "sql", null));
        org.mockito.Mockito.doThrow(new org.springframework.dao.DataAccessResourceFailureException("down")).when(broken).execute(anyString());
        AutopilotStore unavailable = new AutopilotStore(broken);
        unavailable.run(null);
        unavailable.checkSchema();
        assertFalse(unavailable.isReady());
        assertFalse(unavailable.loadConfig(1L).enabled());
        assertTrue(unavailable.listEnabledConfigs().isEmpty());
        unavailable.updateLastTick(1L, new Date(), new JSONObject());
        assertTrue(unavailable.loadGuards(1L).isEmpty());
        assertFalse(unavailable.loadGuard(1L, 2L).muted());
        unavailable.addAudit(1L, "T", "S", null, null, null, null, null, null, null, null);
        assertTrue(unavailable.listAudits(1L, 10).isEmpty());
    }
}
