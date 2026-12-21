package com.aliyun.autowonder.integration.wecom;

import org.springframework.jdbc.core.BeanPropertyRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public class WecomBindingDao {
    private final JdbcTemplate jdbc;
    private final BeanPropertyRowMapper<WecomBinding> mapper =
            new BeanPropertyRowMapper<>(WecomBinding.class);

    public WecomBindingDao(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<WecomBinding> list(Long tenantId) {
        return jdbc.query("SELECT * FROM wecom_robot_binding WHERE tenant_id=? ORDER BY id DESC",
                mapper, tenantId);
    }

    public WecomBinding find(Long tenantId, Long id) {
        return jdbc.query("SELECT * FROM wecom_robot_binding WHERE tenant_id=? AND id=?",
                mapper, tenantId, id).stream().findFirst().orElse(null);
    }

    /** Row-locking read used by the delivery fence: blocks binding edits until the send ends. */
    public WecomBinding findForUpdate(Long tenantId, Long id) {
        return jdbc.query("SELECT * FROM wecom_robot_binding WHERE tenant_id=? AND id=? FOR UPDATE",
                mapper, tenantId, id).stream().findFirst().orElse(null);
    }

    public WecomBinding findSharedByConfigAndGroup(Long platformConfigId, String groupId) {
        if (platformConfigId == null || groupId == null || groupId.isBlank()) {
            return null;
        }
        return jdbc.query(
                "SELECT * FROM wecom_robot_binding WHERE platform_config_id=? AND group_id=? LIMIT 1",
                mapper, platformConfigId, groupId.trim()).stream().findFirst().orElse(null);
    }

    public void insert(WecomBinding row) {
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var ps = connection.prepareStatement(
                    "INSERT INTO wecom_robot_binding (tenant_id,platform_config_id,group_id,agent_id,route_version,status,creator_id,modifier_id) VALUES (?,?,?,?,?,?,?,?)",
                    new String[]{"id"});
            ps.setLong(1, row.getTenantId());
            ps.setLong(2, row.getPlatformConfigId());
            ps.setString(3, row.getGroupId());
            ps.setLong(4, row.getAgentId());
            ps.setLong(5, row.getRouteVersion() == null ? 0L : row.getRouteVersion());
            ps.setString(6, row.getStatus());
            ps.setLong(7, row.getCreatorId());
            ps.setLong(8, row.getModifierId());
            return ps;
        }, keys);
        row.setId(keys.getKey().longValue());
        row.setVersion(0);
        if (row.getRouteVersion() == null) {
            row.setRouteVersion(0L);
        }
    }

    public int update(WecomBinding row) {
        return jdbc.update(
                "UPDATE wecom_robot_binding SET group_id=?,agent_id=?,status=?,route_version=?,modifier_id=?,version=version+1 WHERE tenant_id=? AND id=? AND version=?",
                row.getGroupId(), row.getAgentId(), row.getStatus(), row.getRouteVersion(),
                row.getModifierId(), row.getTenantId(), row.getId(), row.getVersion());
    }

    public void delete(Long tenantId, Long id) {
        jdbc.update("DELETE FROM wecom_robot_binding WHERE tenant_id=? AND id=?", tenantId, id);
    }

    /** Invalidates every binding of a bot identity; the row is re-created after a binding change. */
    public void deleteByPlatformConfig(Long platformConfigId) {
        if (platformConfigId == null) {
            return;
        }
        jdbc.update("DELETE FROM wecom_robot_binding WHERE platform_config_id=?", platformConfigId);
    }

    public void health(WecomBinding row, String error) {
        if (error == null) {
            jdbc.update("UPDATE wecom_robot_binding SET last_success_at=CURRENT_TIMESTAMP,last_error=NULL WHERE tenant_id=? AND id=?",
                    row.getTenantId(), row.getId());
        } else {
            jdbc.update("UPDATE wecom_robot_binding SET last_error=? WHERE tenant_id=? AND id=?",
                    error, row.getTenantId(), row.getId());
        }
    }
}