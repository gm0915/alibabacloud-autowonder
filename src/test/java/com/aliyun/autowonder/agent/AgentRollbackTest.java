package com.aliyun.autowonder.agent;

import com.aliyun.autowonder.common.error.BizException;

import com.aliyun.autowonder.agent.dto.AgentVO;
import com.aliyun.autowonder.agent.dto.AgentVersionSummaryVO;
import com.aliyun.autowonder.executor.ExecutorDao;
import com.aliyun.autowonder.executor.ExecutorRegistry;
import com.aliyun.autowonder.workspace.WorkspaceDao;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentRollbackTest {

    AgentDao agentDao;
    AgentVersionDao versionDao;
    AgentRepoPermDao repoPermDao;
    AgentSkillDao skillDao;
    AgentMemoryRefDao memoryRefDao;
    WorkspaceDao workspaceDao;
    AgentService service;

    @BeforeEach
    void setUp() {
        agentDao = mock(AgentDao.class);
        versionDao = mock(AgentVersionDao.class);
        repoPermDao = mock(AgentRepoPermDao.class);
        skillDao = mock(AgentSkillDao.class);
        memoryRefDao = mock(AgentMemoryRefDao.class);
        workspaceDao = mock(WorkspaceDao.class);
        service = new AgentService(agentDao, versionDao, repoPermDao, skillDao, memoryRefDao, workspaceDao,
                mock(ExecutorDao.class), mock(ExecutorRegistry.class));
    }

    @Test
    void rollback_switches_online_pointer() {
        AgentDO agent = new AgentDO();
        agent.setId(10L);
        agent.setTenantId(100L);
        agent.setStatus("ONLINE");
        agent.setOnlineVersionId(30L);
        agent.setEditingVersionId(null);
        agent.setLatestVersionNo(3);
        agent.setVersion(2);
        AgentVersionDO target = new AgentVersionDO();
        target.setId(20L);
        target.setTenantId(100L);
        target.setAgentId(10L);
        target.setVersionNo(1);
        target.setStatus("APPROVED");
        when(versionDao.findByAgentAndNo(10L, 1)).thenReturn(target);
        when(agentDao.updateStatus(eq(10L), eq(100L), eq("ONLINE"),
                eq(20L), isNull(), eq(3), eq(2), eq(7L))).thenReturn(1);
        AgentDO rolledBack = new AgentDO();
        rolledBack.setId(10L);
        rolledBack.setStatus("ONLINE");
        rolledBack.setOnlineVersionId(20L);
        rolledBack.setLatestVersionNo(3);
        when(agentDao.findById(10L)).thenReturn(agent, rolledBack);

        AgentVO vo = service.rollback(10L, 1, 100L, 7L);
        assertEquals(Long.valueOf(20L), vo.getOnlineVersionId());
    }

    @Test
    void rollback_to_non_approved_throws() {
        AgentDO agent = new AgentDO();
        agent.setId(10L);
        agent.setTenantId(100L);
        agent.setStatus("ONLINE");
        agent.setVersion(0);
        AgentVersionDO rejected = new AgentVersionDO();
        rejected.setId(20L);
        rejected.setStatus("REJECTED");
        when(agentDao.findById(10L)).thenReturn(agent);
        when(versionDao.findByAgentAndNo(10L, 1)).thenReturn(rejected);
        BizException ex = assertThrows(BizException.class, () -> service.rollback(10L, 1, 100L, 7L));
        assertEquals("14007", ex.getCode());
    }

    @Test
    void offline_sets_status() {
        AgentDO agent = new AgentDO();
        agent.setId(10L);
        agent.setTenantId(100L);
        agent.setStatus("ONLINE");
        agent.setOnlineVersionId(20L);
        agent.setEditingVersionId(null);
        agent.setLatestVersionNo(1);
        agent.setVersion(0);
        when(agentDao.updateStatus(eq(10L), eq(100L), eq("OFFLINE"),
                isNull(), isNull(), eq(1), eq(0), eq(7L))).thenReturn(1);
        AgentDO offlined = new AgentDO();
        offlined.setId(10L);
        offlined.setStatus("OFFLINE");
        offlined.setLatestVersionNo(1);
        when(agentDao.findById(10L)).thenReturn(agent, offlined);

        AgentVO vo = service.offline(10L, 100L, 7L);
        assertEquals("OFFLINE", vo.getStatus());
    }

    @Test
    void offline_non_online_throws() {
        AgentDO agent = new AgentDO();
        agent.setId(10L);
        agent.setTenantId(100L);
        agent.setStatus("DRAFT");
        when(agentDao.findById(10L)).thenReturn(agent);
        BizException ex = assertThrows(BizException.class, () -> service.offline(10L, 100L, 7L));
        assertEquals("14006", ex.getCode());
    }

    @Test
    void online_reactivates_with_latest_approved_version() {
        AgentDO agent = new AgentDO();
        agent.setId(10L);
        agent.setTenantId(100L);
        agent.setStatus("OFFLINE");
        agent.setOnlineVersionId(null);
        agent.setEditingVersionId(null);
        agent.setLatestVersionNo(2);
        agent.setVersion(3);
        AgentVersionDO latestApproved = new AgentVersionDO();
        latestApproved.setId(20L);
        latestApproved.setTenantId(100L);
        latestApproved.setAgentId(10L);
        latestApproved.setVersionNo(2);
        latestApproved.setStatus("APPROVED");
        when(versionDao.listApprovedByAgent(10L)).thenReturn(List.of(latestApproved));
        when(agentDao.updateStatus(eq(10L), eq(100L), eq("ONLINE"),
                eq(20L), isNull(), eq(2), eq(3), eq(7L))).thenReturn(1);
        AgentDO reactivated = new AgentDO();
        reactivated.setId(10L);
        reactivated.setStatus("ONLINE");
        reactivated.setOnlineVersionId(20L);
        reactivated.setLatestVersionNo(2);
        when(agentDao.findById(10L)).thenReturn(agent, reactivated);

        AgentVO vo = service.online(10L, 100L, 7L);
        assertEquals("ONLINE", vo.getStatus());
        assertEquals(Long.valueOf(20L), vo.getOnlineVersionId());
    }

    @Test
    void online_non_offline_throws() {
        AgentDO agent = new AgentDO();
        agent.setId(10L);
        agent.setTenantId(100L);
        agent.setStatus("ONLINE");
        when(agentDao.findById(10L)).thenReturn(agent);
        BizException ex = assertThrows(BizException.class, () -> service.online(10L, 100L, 7L));
        assertEquals("14010", ex.getCode());
    }

    @Test
    void online_without_approved_version_throws() {
        AgentDO agent = new AgentDO();
        agent.setId(10L);
        agent.setTenantId(100L);
        agent.setStatus("OFFLINE");
        when(agentDao.findById(10L)).thenReturn(agent);
        when(versionDao.listApprovedByAgent(10L)).thenReturn(List.of());
        BizException ex = assertThrows(BizException.class, () -> service.online(10L, 100L, 7L));
        assertEquals("14011", ex.getCode());
    }

    @Test
    void listVersions_returns_summaries() {
        AgentDO agent = new AgentDO();
        agent.setId(10L);
        agent.setTenantId(100L);
        when(agentDao.findById(10L)).thenReturn(agent);
        AgentVersionDO v1 = new AgentVersionDO();
        v1.setId(20L);
        v1.setVersionNo(1);
        v1.setStatus("APPROVED");
        v1.setRoleName("coder");
        when(versionDao.listByAgent(10L)).thenReturn(List.of(v1));

        List<AgentVersionSummaryVO> result = service.listVersions(10L, 100L);
        assertEquals(1, result.size());
        assertEquals(Integer.valueOf(1), result.get(0).getVersionNo());
    }

    @Test
    void listVersions_rejects_agent_from_another_tenant() {
        AgentDO agent = new AgentDO();
        agent.setId(10L);
        agent.setTenantId(200L);
        when(agentDao.findById(10L)).thenReturn(agent);

        BizException error = assertThrows(BizException.class,
                () -> service.listVersions(10L, 100L));

        assertEquals("14001", error.getCode());
        verify(versionDao, never()).listByAgent(anyLong());
    }
    @Test void historicalSummariesSerializeEachVersionsOwnRoleCodeAndKeepNamesRaw() {
        AgentDO agent = new AgentDO(); agent.setId(10L); agent.setTenantId(100L); agent.setOnlineVersionId(99L);
        when(agentDao.findById(10L)).thenReturn(agent);
        var rows = new java.util.ArrayList<AgentVersionDO>();
        for (String code : java.util.Arrays.asList("BACKEND_DEV", "QA", "constructor", null)) {
            AgentVersionDO row = new AgentVersionDO(); row.setId((long) rows.size()); row.setVersionNo(rows.size()+1);
            row.setRoleCode(code); row.setRoleName("后端开发工程师"); rows.add(row);
        }
        when(versionDao.listByAgent(10L)).thenReturn(rows);
        var json = new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(service.listVersions(10L, 100L));
        assertEquals("BACKEND_DEV", json.get(0).path("roleCode").asText());
        assertEquals("QA", json.get(1).path("roleCode").asText());
        assertEquals("constructor", json.get(2).path("roleCode").asText());
        assertTrue(json.get(3).path("roleCode").isNull());
        for (var row : json) assertEquals("后端开发工程师", row.path("roleName").asText());
        verify(versionDao, never()).findById(99L);
    }

    @Test
    void listVersionsPage_returns_summaries_with_page_metadata() {
        AgentDO agent = new AgentDO();
        agent.setId(10L);
        agent.setTenantId(100L);
        when(agentDao.findById(10L)).thenReturn(agent);
        AgentVersionDO v25 = new AgentVersionDO();
        v25.setId(20L);
        v25.setVersionNo(25);
        v25.setStatus("ONLINE");
        v25.setRoleName("coder");
        v25.setRoleCode("BACKEND_DEV");
        v25.setSubmitNote("note");
        v25.setGmtCreate(new java.util.Date(0L));
        AgentVersionDO v24 = new AgentVersionDO();
        v24.setId(21L);
        v24.setVersionNo(24);
        v24.setStatus("APPROVED");
        when(versionDao.listPage(10L, 0L, 10)).thenReturn(List.of(v25, v24));
        when(versionDao.countByAgent(10L)).thenReturn(25L);

        var page = service.listVersionsPage(10L, 100L, 1, 10);

        assertEquals(2, page.getList().size());
        assertEquals(25L, page.getTotal());
        assertEquals(1, page.getPageNum());
        assertEquals(10, page.getPageSize());
        AgentVersionSummaryVO first = page.getList().get(0);
        assertEquals(Long.valueOf(20L), first.getId());
        assertEquals(Integer.valueOf(25), first.getVersionNo());
        assertEquals("ONLINE", first.getStatus());
        assertEquals("coder", first.getRoleName());
        assertEquals("BACKEND_DEV", first.getRoleCode());
        assertEquals("note", first.getSubmitNote());
        assertEquals(new java.util.Date(0L), first.getGmtCreate());
    }

    @Test
    void listVersionsPage_normalizes_page_and_size() {
        AgentDO agent = new AgentDO();
        agent.setId(10L);
        agent.setTenantId(100L);
        when(agentDao.findById(10L)).thenReturn(agent);
        when(versionDao.listPage(eq(10L), anyLong(), anyInt())).thenReturn(List.of());
        when(versionDao.countByAgent(10L)).thenReturn(0L);

        var defaults = service.listVersionsPage(10L, 100L, 0, 0);
        assertEquals(1, defaults.getPageNum());
        assertEquals(10, defaults.getPageSize());
        assertEquals(0, defaults.getTotal());
        verify(versionDao).listPage(10L, 0L, 10);

        var capped = service.listVersionsPage(10L, 100L, -3, 100);
        assertEquals(1, capped.getPageNum());
        assertEquals(50, capped.getPageSize());
        verify(versionDao).listPage(10L, 0L, 50);

        var offset = service.listVersionsPage(10L, 100L, 3, 20);
        assertEquals(3, offset.getPageNum());
        assertEquals(20, offset.getPageSize());
        verify(versionDao).listPage(10L, 40L, 20);
    }

    @Test
    void listVersionsPage_out_of_range_page_returns_empty_list_with_total() {
        AgentDO agent = new AgentDO();
        agent.setId(10L);
        agent.setTenantId(100L);
        when(agentDao.findById(10L)).thenReturn(agent);
        when(versionDao.listPage(10L, 30L, 10)).thenReturn(List.of());
        when(versionDao.countByAgent(10L)).thenReturn(25L);

        var page = service.listVersionsPage(10L, 100L, 4, 10);

        assertTrue(page.getList().isEmpty());
        assertEquals(25L, page.getTotal());
        assertEquals(4, page.getPageNum());
        assertEquals(10, page.getPageSize());
    }

    @Test
    void listVersionsPage_rejects_agent_from_another_tenant() {
        AgentDO agent = new AgentDO();
        agent.setId(10L);
        agent.setTenantId(200L);
        when(agentDao.findById(10L)).thenReturn(agent);

        BizException error = assertThrows(BizException.class,
                () -> service.listVersionsPage(10L, 100L, 1, 10));

        assertEquals("14001", error.getCode());
        verify(versionDao, never()).listPage(anyLong(), anyLong(), anyInt());
        verify(versionDao, never()).countByAgent(anyLong());
    }

    @Test
    void get_populates_online_version_no_from_resolved_online_version() {
        AgentDO agent = new AgentDO();
        agent.setId(10L);
        agent.setTenantId(100L);
        agent.setOnlineVersionId(30L);
        when(agentDao.findById(10L)).thenReturn(agent);
        AgentVersionDO online = new AgentVersionDO();
        online.setId(30L);
        online.setVersionNo(5);
        online.setStatus("ONLINE");
        online.setRoleName("coder");
        online.setRoleCode("BACKEND_DEV");
        when(versionDao.findById(30L)).thenReturn(online);

        com.aliyun.autowonder.agent.dto.AgentVO vo = service.get(10L, 100L);

        assertEquals(Long.valueOf(30L), vo.getOnlineVersionId());
        assertEquals(Integer.valueOf(5), vo.getOnlineVersionNo());
        verify(versionDao, times(1)).findById(30L);
        verify(versionDao, never()).listApprovedByAgent(anyLong());
        var json = new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(vo);
        assertEquals(5, json.path("onlineVersionNo").asInt());
        assertTrue(json.has("onlineVersionNo"));
    }

    @Test
    void list_populates_online_version_no_without_per_row_version_queries() {
        AgentDO agent = new AgentDO();
        agent.setId(10L);
        agent.setTenantId(100L);
        agent.setOnlineVersionId(30L);
        AgentVersionDO online = new AgentVersionDO();
        online.setId(30L);
        online.setVersionNo(5);
        online.setStatus("ONLINE");
        online.setRoleName("coder");
        online.setRoleCode("BACKEND_DEV");
        when(agentDao.list(100L, null, null, null, 0, 20)).thenReturn(List.of(agent));
        when(versionDao.findById(30L)).thenReturn(online);

        List<AgentVO> rows = service.list(100L, null, null, null, 1, 20);

        assertEquals(1, rows.size());
        assertEquals(Integer.valueOf(5), rows.get(0).getOnlineVersionNo());
        verify(versionDao, times(1)).findById(30L);
        verify(versionDao, never()).listByAgent(anyLong());
        verify(versionDao, never()).listApprovedByAgent(anyLong());
    }

    @Test
    void get_leaves_online_version_no_null_when_offline() {
        AgentDO agent = new AgentDO();
        agent.setId(10L);
        agent.setTenantId(100L);
        agent.setOnlineVersionId(null);
        when(agentDao.findById(10L)).thenReturn(agent);
        when(versionDao.listApprovedByAgent(10L)).thenReturn(List.of());

        com.aliyun.autowonder.agent.dto.AgentVO vo = service.get(10L, 100L);

        assertNull(vo.getOnlineVersionNo());
        verify(versionDao, never()).findById(anyLong());
        var json = new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(vo);
        assertTrue(json.has("onlineVersionNo"));
        assertTrue(json.get("onlineVersionNo").isNull());
    }

    @Test
    void get_leaves_online_version_no_null_for_stale_pointer_with_fallback_version() {
        AgentDO agent = new AgentDO();
        agent.setId(10L);
        agent.setTenantId(100L);
        agent.setOnlineVersionId(99L);
        when(agentDao.findById(10L)).thenReturn(agent);
        when(versionDao.findById(99L)).thenReturn(null);
        AgentVersionDO approved = new AgentVersionDO();
        approved.setId(30L);
        approved.setVersionNo(5);
        approved.setStatus("APPROVED");
        when(versionDao.listApprovedByAgent(10L)).thenReturn(List.of(approved));

        com.aliyun.autowonder.agent.dto.AgentVO vo = service.get(10L, 100L);

        assertNull(vo.getOnlineVersionNo());
        assertEquals("APPROVED", approved.getStatus());
    }

    @Test
    void get_leaves_online_version_no_null_for_stale_pointer_without_display_version() {
        AgentDO agent = new AgentDO();
        agent.setId(10L);
        agent.setTenantId(100L);
        agent.setOnlineVersionId(99L);
        when(agentDao.findById(10L)).thenReturn(agent);
        when(versionDao.findById(99L)).thenReturn(null);
        when(versionDao.listApprovedByAgent(10L)).thenReturn(List.of());

        com.aliyun.autowonder.agent.dto.AgentVO vo = service.get(10L, 100L);

        assertNull(vo.getOnlineVersionNo());
    }

}
