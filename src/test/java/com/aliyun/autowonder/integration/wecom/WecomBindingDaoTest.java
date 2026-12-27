package com.aliyun.autowonder.integration.wecom;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WecomBindingDaoTest {

    @Test
    void readsBindingsWithScopeSafeSql() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(anyString(), any(RowMapper.class))).thenReturn(List.of());
        when(jdbc.query(anyString(), any(RowMapper.class), any(), any())).thenReturn(List.of());
        WecomBindingDao dao = new WecomBindingDao(jdbc);

        assertEquals(0, dao.list(1L).size());
        org.junit.jupiter.api.Assertions.assertNull(dao.find(1L, 2L));
        org.junit.jupiter.api.Assertions.assertNull(dao.findForUpdate(1L, 2L));
        org.junit.jupiter.api.Assertions.assertNull(dao.findSharedByConfigAndGroup(1L, "wr-1"));
        org.junit.jupiter.api.Assertions.assertNull(dao.findSharedByConfigAndGroup(null, "wr-1"));
        org.junit.jupiter.api.Assertions.assertNull(dao.findSharedByConfigAndGroup(1L, null));

        verify(jdbc).query(eq("SELECT * FROM wecom_robot_binding WHERE tenant_id=? ORDER BY id DESC"),
                any(RowMapper.class), eq(1L));
        verify(jdbc).query(eq("SELECT * FROM wecom_robot_binding WHERE platform_config_id=? AND group_id=? LIMIT 1"),
                any(RowMapper.class), eq(1L), eq("wr-1"));
    }

    @Test
    void writesUpdatesDeletesAndHealth() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        Connection connection = mock(Connection.class);
        PreparedStatement statement = mock(PreparedStatement.class);
        when(connection.prepareStatement(anyString(), any(String[].class))).thenReturn(statement);
        when(jdbc.update(any(org.springframework.jdbc.core.PreparedStatementCreator.class),
                any(KeyHolder.class))).thenAnswer(invocation -> {
                    org.springframework.jdbc.core.PreparedStatementCreator creator =
                            invocation.getArgument(0);
                    creator.createPreparedStatement(connection);
                    KeyHolder holder = invocation.getArgument(1);
                    ((GeneratedKeyHolder) holder).getKeyList().add(Map.of("id", 5L));
                    return 1;
                });
        when(jdbc.update(anyString(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(1);
        WecomBindingDao dao = new WecomBindingDao(jdbc);
        WecomBinding row = new WecomBinding();
        row.setTenantId(1L);
        row.setPlatformConfigId(9L);
        row.setGroupId("wr-1");
        row.setAgentId(7L);
        row.setRouteVersion(0L);
        row.setStatus("ENABLED");
        row.setCreatorId(100L);
        row.setModifierId(100L);

        dao.insert(row);
        assertEquals(5L, row.getId());
        assertEquals(0, row.getVersion());

        row.setVersion(0);
        assertEquals(1, dao.update(row));
        assertEquals(1, dao.update(row));
        dao.health(row, null);
        dao.health(row, "boom");
        dao.delete(1L, 2L);
        dao.deleteByPlatformConfig(9L);
        dao.deleteByPlatformConfig(null);

        verify(connection).prepareStatement(anyString(), any(String[].class));
        verify(jdbc).update(eq("DELETE FROM wecom_robot_binding WHERE tenant_id=? AND id=?"), eq(1L), eq(2L));
        verify(jdbc).update(eq("DELETE FROM wecom_robot_binding WHERE platform_config_id=?"), eq(9L));
    }
}