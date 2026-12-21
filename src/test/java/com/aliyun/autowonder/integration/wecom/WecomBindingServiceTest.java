package com.aliyun.autowonder.integration.wecom;

import com.aliyun.autowonder.agent.AgentDO;
import com.aliyun.autowonder.agent.AgentDao;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.im.ImChannelIdentityGuard;
import com.aliyun.autowonder.im.PlatformImChannelConfigDO;
import com.aliyun.autowonder.im.PlatformImChannelConfigService;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WecomBindingServiceTest {

    private static PlatformImChannelConfigDO readyConfig() {
        PlatformImChannelConfigDO config = new PlatformImChannelConfigDO();
        config.setId(9L);
        config.setProvider("WECOM");
        config.setPurpose("NOTIFY");
        config.setEnabled(1);
        config.setAppKey("bot-1");
        config.setCredentialRef("kms://wecom");
        config.setRouteVersion(2L);
        return config;
    }

    private static AgentDO agent(long tenantId) {
        AgentDO agent = new AgentDO();
        agent.setId(7L);
        agent.setTenantId(tenantId);
        agent.setIsDeleted(0);
        return agent;
    }

    private static WecomBinding binding(long version) {
        WecomBinding row = new WecomBinding();
        row.setId(1L);
        row.setTenantId(1L);
        row.setPlatformConfigId(9L);
        row.setGroupId("wr-old");
        row.setAgentId(7L);
        row.setStatus("ENABLED");
        row.setRouteVersion(0L);
        row.setVersion((int) version);
        return row;
    }

    @Test
    void callbackCredentialsAllowGroupBindingWithoutAWebSocketBotId() {
        var config = readyConfig();
        config.setAppKey(null);
        config.setSubscriptionMode("HTTP");
        var configs = mock(PlatformImChannelConfigService.class);
        when(configs.findNotify("WECOM")).thenReturn(config);
        var service = new WecomBindingService(mock(WecomBindingDao.class), mock(AgentDao.class),
                configs, mock(ImChannelIdentityGuard.class));
        assertEquals(config, service.requireReadyConfig());
        config.setSubscriptionMode("LONG_CONNECTION");
        assertThrows(BizException.class, service::requireReadyConfig);
    }

    @Test
    void createsOnlyTheGroupAndAgentFields() {
        WecomBindingDao dao = mock(WecomBindingDao.class);
        AgentDao agents = mock(AgentDao.class);
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        ImChannelIdentityGuard guard = mock(ImChannelIdentityGuard.class);
        when(imConfigs.findNotify("WECOM")).thenReturn(readyConfig());
        when(agents.findById(7L)).thenReturn(agent(1L));
        WecomBindingService service = new WecomBindingService(dao, agents, imConfigs, guard);

        WecomBinding saved = service.save(1L, 100L, null,
                new WecomBindingService.Request(" wr-group ", 7L, null, null));

        assertEquals("wr-group", saved.getGroupId());
        assertEquals(9L, saved.getPlatformConfigId());
        assertEquals("ENABLED", saved.getStatus());
        verify(guard).assertGroupAvailable("WECOM", 9L, "wr-group", null);
        verify(dao).insert(saved);
    }

    @Test
    void duplicateGroupIsReportedAsAConflict() {
        WecomBindingDao dao = mock(WecomBindingDao.class);
        AgentDao agents = mock(AgentDao.class);
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        ImChannelIdentityGuard guard = mock(ImChannelIdentityGuard.class);
        when(imConfigs.findNotify("WECOM")).thenReturn(readyConfig());
        when(agents.findById(7L)).thenReturn(agent(1L));
        org.mockito.Mockito.doThrow(new DuplicateKeyException("dup")).when(dao).insert(any());
        WecomBindingService service = new WecomBindingService(dao, agents, imConfigs, guard);

        BizException error = assertThrows(BizException.class, () -> service.save(1L, 100L, null,
                new WecomBindingService.Request("wr-group", 7L, "ENABLED", null)));

        assertEquals("10409", error.getCode());
    }

    @Test
    void updateRequiresTheCurrentVersionAndBumpsRouteVersionOnRoutingChanges() {
        WecomBindingDao dao = mock(WecomBindingDao.class);
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        AgentDao agents = mock(AgentDao.class);
        ImChannelIdentityGuard guard = mock(ImChannelIdentityGuard.class);
        WecomBinding existing = binding(0);
        when(dao.find(1L, 1L)).thenReturn(existing);
        when(agents.findById(7L)).thenReturn(agent(1L));
        when(dao.update(existing)).thenReturn(1);
        WecomBindingService service = new WecomBindingService(dao, agents, imConfigs, guard);

        BizException conflict = assertThrows(BizException.class, () -> service.save(1L, 100L, 1L,
                new WecomBindingService.Request("wr-new", 7L, "ENABLED", 5)));
        assertEquals("10409", conflict.getCode());

        WecomBinding updated = service.save(1L, 100L, 1L,
                new WecomBindingService.Request("wr-new", 7L, "DISABLED", 0));
        assertEquals("wr-new", updated.getGroupId());
        assertEquals("DISABLED", updated.getStatus());
        assertEquals(1L, updated.getRouteVersion());
        verify(guard).assertGroupAvailable("WECOM", 9L, "wr-new", 1L);
    }

    @Test
    void unavailableAgentAndMissingBindingAreRejected() {
        WecomBindingDao dao = mock(WecomBindingDao.class);
        AgentDao agents = mock(AgentDao.class);
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        ImChannelIdentityGuard guard = mock(ImChannelIdentityGuard.class);
        when(imConfigs.findNotify("WECOM")).thenReturn(readyConfig());
        when(agents.findById(8L)).thenReturn(null);
        WecomBindingService service = new WecomBindingService(dao, agents, imConfigs, guard);

        BizException invalid = assertThrows(BizException.class, () -> service.save(1L, 100L, null,
                new WecomBindingService.Request("wr-group", 8L, "ENABLED", null)));
        assertEquals("10001", invalid.getCode());
        verify(dao, never()).insert(any());

        BizException missing = assertThrows(BizException.class, () -> service.get(1L, 99L));
        assertEquals("10404", missing.getCode());
    }

    @Test
    void platformConfigMustBeEnabledWithCredentials() {
        WecomBindingDao dao = mock(WecomBindingDao.class);
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomBindingService service = new WecomBindingService(dao, mock(AgentDao.class), imConfigs,
                mock(ImChannelIdentityGuard.class));
        when(imConfigs.findNotify("WECOM")).thenReturn(null);

        BizException error = assertThrows(BizException.class,
                () -> service.requireReadyConfig());
        assertEquals("10001", error.getCode());
    }

    @Test
    void statusValuesAreRestricted() {
        assertEquals("ENABLED", WecomBindingService.normalizeStatus(null, "ENABLED"));
        assertThrows(BizException.class,
                () -> WecomBindingService.normalizeStatus("PAUSED", "ENABLED"));
    }

    @Test
    void deleteAndFindSharedDelegateToTheScopedDao() {
        WecomBindingDao dao = mock(WecomBindingDao.class);
        when(dao.find(1L, 1L)).thenReturn(binding(0));
        when(dao.findSharedByConfigAndGroup(9L, "wr-1")).thenReturn(binding(0));
        WecomBindingService service = new WecomBindingService(dao, mock(AgentDao.class),
                mock(PlatformImChannelConfigService.class), mock(ImChannelIdentityGuard.class));

        service.delete(1L, 1L);
        assertEquals(1L, service.findShared(9L, "wr-1").getId());

        verify(dao).delete(1L, 1L);
        verify(dao).findSharedByConfigAndGroup(9L, "wr-1");
    }

    @Test
    void updateWithoutRoutingChangesKeepsTheRouteVersionAndAgent() {
        WecomBindingDao dao = mock(WecomBindingDao.class);
        AgentDao agents = mock(AgentDao.class);
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        ImChannelIdentityGuard guard = mock(ImChannelIdentityGuard.class);
        WecomBinding existing = binding(0);
        when(dao.find(1L, 1L)).thenReturn(existing);
        when(agents.findById(7L)).thenReturn(agent(1L));
        when(dao.update(existing)).thenReturn(1);
        WecomBindingService service = new WecomBindingService(dao, agents, imConfigs, guard);

        WecomBinding updated = service.save(1L, 100L, 1L,
                new WecomBindingService.Request(null, null, null, 0));

        assertEquals(0L, updated.getRouteVersion());
        assertEquals("wr-old", updated.getGroupId());
        assertEquals(7L, updated.getAgentId());
        assertEquals("ENABLED", WecomBindingService.normalizeStatus(null, "ENABLED"));
        verify(guard, never()).assertGroupAvailable(any(), any(), any(), any());
    }

    @Test
    void agentOutsideTheWorkspaceIsRejectedOnUpdate() {
        WecomBindingDao dao = mock(WecomBindingDao.class);
        AgentDao agents = mock(AgentDao.class);
        WecomBindingService service = new WecomBindingService(dao, agents,
                mock(PlatformImChannelConfigService.class), mock(ImChannelIdentityGuard.class));
        when(dao.find(1L, 1L)).thenReturn(binding(0));
        AgentDO foreign = agent(2L);
        when(agents.findById(7L)).thenReturn(foreign);

        assertEquals("10001", assertThrows(BizException.class, () -> service.save(1L, 100L, 1L,
                new WecomBindingService.Request("wr-old", null, "ENABLED", 0))).getCode());
    }

    @Test
    void agentAndStatusChangesBumpTheRouteVersion() {
        WecomBindingDao dao = mock(WecomBindingDao.class);
        AgentDao agents = mock(AgentDao.class);
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        ImChannelIdentityGuard guard = mock(ImChannelIdentityGuard.class);
        WecomBinding existing = binding(0);
        when(dao.find(1L, 1L)).thenReturn(existing);
        AgentDO nextAgent = agent(1L);
        nextAgent.setId(8L);
        when(agents.findById(8L)).thenReturn(nextAgent);
        when(dao.update(existing)).thenReturn(1);
        WecomBindingService service = new WecomBindingService(dao, agents, imConfigs, guard);

        WecomBinding updated = service.save(1L, 100L, 1L,
                new WecomBindingService.Request(null, 8L, "DISABLED", 0));

        assertEquals(8L, updated.getAgentId());
        assertEquals("DISABLED", updated.getStatus());
        assertEquals(1L, updated.getRouteVersion());
    }

    @Test
    void rebindingOntoAnOccupiedGroupIsReportedAsAConflict() {
        WecomBindingDao dao = mock(WecomBindingDao.class);
        AgentDao agents = mock(AgentDao.class);
        ImChannelIdentityGuard guard = mock(ImChannelIdentityGuard.class);
        WecomBinding existing = binding(0);
        when(dao.find(1L, 1L)).thenReturn(existing);
        when(agents.findById(7L)).thenReturn(agent(1L));
        org.mockito.Mockito.doThrow(new DuplicateKeyException("dup")).when(dao).update(existing);
        WecomBindingService service = new WecomBindingService(dao, agents,
                mock(PlatformImChannelConfigService.class), guard);

        BizException error = assertThrows(BizException.class, () -> service.save(1L, 100L, 1L,
                new WecomBindingService.Request("wr-taken", 7L, "ENABLED", 0)));

        assertEquals("10409", error.getCode());
    }
}
