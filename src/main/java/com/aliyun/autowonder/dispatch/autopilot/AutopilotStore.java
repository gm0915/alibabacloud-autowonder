package com.aliyun.autowonder.dispatch.autopilot;

import com.aliyun.autowonder.dispatch.autopilot.AutopilotModels.AuditEvent;
import com.aliyun.autowonder.dispatch.autopilot.AutopilotModels.Config;
import com.aliyun.autowonder.dispatch.autopilot.AutopilotModels.Guard;
import com.aliyun.autowonder.dispatch.autopilot.AutopilotModels.ScopeConfig;
import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.json.JSONArray;
import com.aliyun.autowonder.json.JSONObject;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Durable storage for workspace-level Slot Autopilot configuration, workitem guards, and audit logs.
 */
@Component
@RequiredArgsConstructor
public class AutopilotStore implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AutopilotStore.class);
    private static final int MAX_AUDIT_ROWS_PER_WORKSPACE = 500;

    private final JdbcTemplate jdbc;
    private volatile boolean ready;

    @Override
    public void run(ApplicationArguments args) {
        ensureSchema();
    }

    @Scheduled(fixedDelayString = "${autowonder.autopilot.schema-check-ms:60000}")
    public void checkSchema() {
        if (!ready) {
            ensureSchema();
        }
    }

    public boolean isReady() {
        return ready;
    }

    public synchronized void ensureSchema() {
        if (ready) {
            return;
        }
        try {
            try {
                jdbc.queryForList("SELECT tenant_id FROM workspace_autopilot_config LIMIT 0");
                jdbc.queryForList("SELECT workitem_id FROM workspace_autopilot_guard LIMIT 0");
                jdbc.queryForList("SELECT id FROM workspace_autopilot_audit LIMIT 0");
            } catch (org.springframework.jdbc.BadSqlGrammarException missing) {
                try (var stream = new ClassPathResource("db/workspace-autopilot.sql").getInputStream()) {
                    String ddl = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
                    for (String statement : ddl.split(";")) {
                        String trimmed = statement.trim();
                        if (!trimmed.isEmpty()) {
                            jdbc.execute(trimmed);
                        }
                    }
                }
            }
            ready = true;
        } catch (IOException | DataAccessException ex) {
            log.warn("Autopilot schema unavailable. Apply V156__workspace_autopilot.sql.", ex);
        }
    }

    public Config loadConfig(long tenantId) {
        ensureSchema();
        if (!ready) {
            return Config.defaultFor(tenantId);
        }
        List<Config> rows = jdbc.query(
                "SELECT * FROM workspace_autopilot_config WHERE tenant_id = ?",
                CONFIG_ROW_MAPPER,
                tenantId
        );
        return rows.isEmpty() ? Config.defaultFor(tenantId) : rows.get(0);
    }

    public List<Config> listEnabledConfigs() {
        ensureSchema();
        if (!ready) {
            return List.of();
        }
        return jdbc.query(
                "SELECT * FROM workspace_autopilot_config WHERE enabled = 1 ORDER BY tenant_id ASC",
                CONFIG_ROW_MAPPER
        );
    }

    public Config saveConfig(Config config) {
        ensureSchema();
        Timestamp now = new Timestamp(System.currentTimeMillis());
        Timestamp lastTick = config.lastTickAt() == null ? null : new Timestamp(config.lastTickAt().getTime());
        String monitoredJson = toLongArrayJson(config.monitoredExecutorIds());
        String autoStartJson = toLongArrayJson(config.autoStartNewExecutorIds());
        String scopeJson = toScopeJson(config.scope());
        String summaryJson = config.lastTickSummary() == null ? null : config.lastTickSummary().toJSONString();

        int updated = jdbc.update(
                "UPDATE workspace_autopilot_config SET enabled=?, mode=?, poll_interval_seconds=?, "
                        + "max_dispatches_per_tick=?, cooldown_seconds=?, circuit_breaker_limit=?, "
                        + "auto_prepare_idle_cards=?, max_prepares_per_tick=?, "
                        + "monitored_executor_ids_json=?, auto_start_new_executor_ids_json=?, scope_json=?, "
                        + "operator_user_id=?, updated_by=?, last_tick_at=?, last_tick_summary_json=?, gmt_modified=? "
                        + "WHERE tenant_id=?",
                config.enabled() ? 1 : 0,
                config.mode(),
                config.pollIntervalSeconds(),
                config.maxDispatchesPerTick(),
                config.cooldownSeconds(),
                config.circuitBreakerLimit(),
                config.autoPrepareIdleCards() ? 1 : 0,
                config.maxPreparesPerTick(),
                monitoredJson,
                autoStartJson,
                scopeJson,
                config.operatorUserId(),
                config.updatedBy(),
                lastTick,
                summaryJson,
                now,
                config.tenantId()
        );
        if (updated == 0) {
            jdbc.update(
                    "INSERT INTO workspace_autopilot_config("
                            + "tenant_id, enabled, mode, poll_interval_seconds, max_dispatches_per_tick, "
                            + "cooldown_seconds, circuit_breaker_limit, auto_prepare_idle_cards, max_prepares_per_tick, "
                            + "monitored_executor_ids_json, auto_start_new_executor_ids_json, scope_json, "
                            + "operator_user_id, updated_by, last_tick_at, last_tick_summary_json, gmt_create, gmt_modified"
                            + ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    config.tenantId(),
                    config.enabled() ? 1 : 0,
                    config.mode(),
                    config.pollIntervalSeconds(),
                    config.maxDispatchesPerTick(),
                    config.cooldownSeconds(),
                    config.circuitBreakerLimit(),
                    config.autoPrepareIdleCards() ? 1 : 0,
                    config.maxPreparesPerTick(),
                    monitoredJson,
                    autoStartJson,
                    scopeJson,
                    config.operatorUserId(),
                    config.updatedBy(),
                    lastTick,
                    summaryJson,
                    now,
                    now
            );
        }
        return loadConfig(config.tenantId());
    }

    public void updateLastTick(long tenantId, Date tickAt, JSONObject summary) {
        ensureSchema();
        if (!ready) {
            return;
        }
        Timestamp ts = new Timestamp(tickAt.getTime());
        String summaryJson = summary == null ? null : summary.toJSONString();
        int updated = jdbc.update(
                "UPDATE workspace_autopilot_config SET last_tick_at=?, last_tick_summary_json=?, gmt_modified=? "
                        + "WHERE tenant_id=?",
                ts,
                summaryJson,
                ts,
                tenantId
        );
        if (updated == 0) {
            Config base = Config.defaultFor(tenantId);
            saveConfig(new Config(
                    base.tenantId(), base.enabled(), base.mode(), base.pollIntervalSeconds(),
                    base.maxDispatchesPerTick(), base.cooldownSeconds(), base.circuitBreakerLimit(),
                    base.autoPrepareIdleCards(), base.maxPreparesPerTick(),
                    base.monitoredExecutorIds(), base.autoStartNewExecutorIds(), base.scope(),
                    base.operatorUserId(), base.updatedBy(), tickAt, summary
            ));
        }
    }

    public Map<Long, Guard> loadGuards(long tenantId) {
        ensureSchema();
        if (!ready) {
            return Map.of();
        }
        List<Guard> rows = jdbc.query(
                "SELECT * FROM workspace_autopilot_guard WHERE tenant_id = ?",
                GUARD_ROW_MAPPER,
                tenantId
        );
        Map<Long, Guard> map = new HashMap<>(rows.size());
        for (Guard g : rows) {
            map.put(g.workitemId(), g);
        }
        return map;
    }

    public Guard loadGuard(long tenantId, long workitemId) {
        ensureSchema();
        if (!ready) {
            return Guard.empty(tenantId, workitemId);
        }
        List<Guard> rows = jdbc.query(
                "SELECT * FROM workspace_autopilot_guard WHERE tenant_id = ? AND workitem_id = ?",
                GUARD_ROW_MAPPER,
                tenantId,
                workitemId
        );
        return rows.isEmpty() ? Guard.empty(tenantId, workitemId) : rows.get(0);
    }

    public Guard saveGuard(Guard guard) {
        ensureSchema();
        Timestamp now = new Timestamp(System.currentTimeMillis());
        Timestamp lastDispatch = guard.lastAutoDispatchAt() == null
                ? null : new Timestamp(guard.lastAutoDispatchAt().getTime());
        int updated = jdbc.update(
                "UPDATE workspace_autopilot_guard SET muted=?, mute_reason=?, muted_by=?, "
                        + "last_auto_dispatch_at=?, last_auto_version=?, last_decision_id=?, "
                        + "consecutive_auto_count=?, circuit_broken=?, failed_retry_count=?, gmt_modified=? "
                        + "WHERE tenant_id=? AND workitem_id=?",
                guard.muted() ? 1 : 0,
                truncate(guard.muteReason(), 512),
                guard.mutedBy(),
                lastDispatch,
                guard.lastAutoVersion(),
                guard.lastDecisionId(),
                guard.consecutiveAutoCount(),
                guard.circuitBroken() ? 1 : 0,
                guard.failedRetryCount(),
                now,
                guard.tenantId(),
                guard.workitemId()
        );
        if (updated == 0) {
            jdbc.update(
                    "INSERT INTO workspace_autopilot_guard("
                            + "tenant_id, workitem_id, muted, mute_reason, muted_by, "
                            + "last_auto_dispatch_at, last_auto_version, last_decision_id, "
                            + "consecutive_auto_count, circuit_broken, failed_retry_count, gmt_create, gmt_modified"
                            + ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    guard.tenantId(),
                    guard.workitemId(),
                    guard.muted() ? 1 : 0,
                    truncate(guard.muteReason(), 512),
                    guard.mutedBy(),
                    lastDispatch,
                    guard.lastAutoVersion(),
                    guard.lastDecisionId(),
                    guard.consecutiveAutoCount(),
                    guard.circuitBroken() ? 1 : 0,
                    guard.failedRetryCount(),
                    now,
                    now
            );
        }
        return loadGuard(guard.tenantId(), guard.workitemId());
    }

    public void addAudit(
            long tenantId,
            String eventType,
            String summary,
            Long workitemId,
            String workitemTitle,
            Long executorId,
            String executorName,
            Long agentId,
            String agentName,
            Long actorUserId,
            JSONObject details
    ) {
        ensureSchema();
        if (!ready) {
            return;
        }
        jdbc.update(
                "INSERT INTO workspace_autopilot_audit("
                        + "tenant_id, workitem_id, workitem_title, executor_id, executor_name, "
                        + "agent_id, agent_name, actor_user_id, event_type, summary, details_json, created_at"
                        + ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                tenantId,
                workitemId,
                truncate(workitemTitle, 512),
                executorId,
                truncate(executorName, 255),
                agentId,
                truncate(agentName, 255),
                actorUserId,
                truncate(eventType, 64),
                truncate(summary, 1000),
                details == null ? null : details.toJSONString(),
                new Timestamp(System.currentTimeMillis())
        );
        pruneOldAudits(tenantId);
    }

    public List<AuditEvent> listAudits(long tenantId, int limit) {
        ensureSchema();
        if (!ready) {
            return List.of();
        }
        int safeLimit = Math.max(1, Math.min(limit, 200));
        return jdbc.query(
                "SELECT * FROM workspace_autopilot_audit WHERE tenant_id = ? ORDER BY id DESC LIMIT ?",
                AUDIT_ROW_MAPPER,
                tenantId,
                safeLimit
        );
    }

    private void pruneOldAudits(long tenantId) {
        try {
            List<Long> ids = jdbc.queryForList(
                    "SELECT id FROM workspace_autopilot_audit WHERE tenant_id = ? ORDER BY id DESC LIMIT 1 OFFSET ?",
                    Long.class,
                    tenantId,
                    MAX_AUDIT_ROWS_PER_WORKSPACE
            );
            if (!ids.isEmpty()) {
                jdbc.update(
                        "DELETE FROM workspace_autopilot_audit WHERE tenant_id = ? AND id <= ?",
                        tenantId,
                        ids.get(0)
                );
            }
        } catch (DataAccessException ignored) {
            // Best-effort retention cleanup.
        }
    }

    private static final RowMapper<Config> CONFIG_ROW_MAPPER = (rs, rowNum) -> new Config(
            rs.getLong("tenant_id"),
            rs.getInt("enabled") == 1,
            normalizeMode(rs.getString("mode")),
            rs.getInt("poll_interval_seconds"),
            rs.getInt("max_dispatches_per_tick"),
            rs.getInt("cooldown_seconds"),
            rs.getInt("circuit_breaker_limit"),
            rs.getInt("auto_prepare_idle_cards") == 1,
            rs.getInt("max_prepares_per_tick"),
            parseLongArrayJson(rs.getString("monitored_executor_ids_json")),
            parseLongArrayJson(rs.getString("auto_start_new_executor_ids_json")),
            parseScopeJson(rs.getString("scope_json")),
            nullableLong(rs, "operator_user_id"),
            nullableLong(rs, "updated_by"),
            nullableDate(rs, "last_tick_at"),
            parseJsonObject(rs.getString("last_tick_summary_json"))
    );

    private static final RowMapper<Guard> GUARD_ROW_MAPPER = (rs, rowNum) -> new Guard(
            rs.getLong("tenant_id"),
            rs.getLong("workitem_id"),
            rs.getInt("muted") == 1,
            rs.getString("mute_reason"),
            nullableLong(rs, "muted_by"),
            nullableDate(rs, "last_auto_dispatch_at"),
            nullableInt(rs, "last_auto_version"),
            nullableLong(rs, "last_decision_id"),
            rs.getInt("consecutive_auto_count"),
            rs.getInt("circuit_broken") == 1,
            rs.getInt("failed_retry_count")
    );

    private static final RowMapper<AuditEvent> AUDIT_ROW_MAPPER = (rs, rowNum) -> new AuditEvent(
            rs.getLong("id"),
            rs.getLong("tenant_id"),
            nullableLong(rs, "workitem_id"),
            rs.getString("workitem_title"),
            nullableLong(rs, "executor_id"),
            rs.getString("executor_name"),
            nullableLong(rs, "agent_id"),
            rs.getString("agent_name"),
            nullableLong(rs, "actor_user_id"),
            rs.getString("event_type"),
            rs.getString("summary"),
            parseJsonObject(rs.getString("details_json")),
            nullableDate(rs, "created_at")
    );

    private static String normalizeMode(String raw) {
        return AutopilotModels.MODE_LIVE;
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        Object value = rs.getObject(column);
        return value == null ? null : ((Number) value).longValue();
    }

    private static Integer nullableInt(ResultSet rs, String column) throws SQLException {
        Object value = rs.getObject(column);
        return value == null ? null : ((Number) value).intValue();
    }

    private static Date nullableDate(ResultSet rs, String column) throws SQLException {
        Timestamp ts = rs.getTimestamp(column);
        return ts == null ? null : new Date(ts.getTime());
    }

    private static JSONObject parseJsonObject(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return JSON.parseObject(raw);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static List<Long> parseLongArrayJson(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        try {
            JSONArray arr = JSON.parseArray(raw);
            if (arr == null || arr.isEmpty()) {
                return List.of();
            }
            List<Long> out = new ArrayList<>(arr.size());
            for (int i = 0; i < arr.size(); i++) {
                Long val = arr.getLong(i);
                if (val != null && val > 0 && !out.contains(val)) {
                    out.add(val);
                }
            }
            return out;
        } catch (RuntimeException ignored) {
            return List.of();
        }
    }

    private static String toLongArrayJson(List<Long> values) {
        JSONArray arr = new JSONArray();
        if (values != null) {
            for (Long v : values) {
                if (v != null && v > 0) {
                    arr.add(v);
                }
            }
        }
        return arr.toJSONString();
    }

    private static ScopeConfig parseScopeJson(String raw) {
        JSONObject obj = parseJsonObject(raw);
        if (obj == null) {
            return ScopeConfig.defaultScope();
        }
        List<Long> ids = parseLongArrayJson(
                obj.getJSONArray("workitemIds") == null ? null : obj.getJSONArray("workitemIds").toJSONString());
        List<String> tags = toStringList(obj.getJSONArray("tags"));
        List<String> types = toStringList(obj.getJSONArray("workTypes"));
        List<String> keywords = toStringList(obj.getJSONArray("titleKeywords"));
        Integer maxPriority = obj.getInteger("maxPriority");
        return new ScopeConfig(obj.getString("mode"), ids, tags, types, maxPriority, keywords).normalized();
    }

    private static String toScopeJson(ScopeConfig raw) {
        ScopeConfig scope = (raw == null ? ScopeConfig.defaultScope() : raw).normalized();
        JSONObject obj = new JSONObject();
        obj.put("mode", scope.mode());
        obj.put("workitemIds", scope.workitemIds());
        obj.put("tags", scope.tags());
        obj.put("workTypes", scope.workTypes());
        obj.put("maxPriority", scope.maxPriority());
        obj.put("titleKeywords", scope.titleKeywords());
        return obj.toJSONString();
    }

    private static List<String> toStringList(JSONArray arr) {
        if (arr == null || arr.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>(arr.size());
        for (int i = 0; i < arr.size(); i++) {
            String s = arr.getString(i);
            if (s != null && !s.isBlank()) {
                out.add(s.trim());
            }
        }
        return out;
    }

    private static String truncate(String s, int max) {
        if (s == null || s.length() <= max) {
            return s;
        }
        return s.substring(0, max);
    }
}
