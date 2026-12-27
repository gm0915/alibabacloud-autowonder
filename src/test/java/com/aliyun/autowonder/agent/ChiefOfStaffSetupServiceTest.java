package com.aliyun.autowonder.agent;
import com.aliyun.autowonder.conversation.*;
import com.aliyun.autowonder.executor.*;
import com.aliyun.autowonder.executor.dto.*;
import com.aliyun.autowonder.mcp.PlatformSkillCatalog;
import com.aliyun.autowonder.skill.*;
import com.aliyun.autowonder.workspace.WorkspaceDao;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;
class ChiefOfStaffSetupServiceTest {
    @Test void frozenMasterAgentManagerKeepsLegacyChiefReadyWithoutManagedRuntimeSetup() {
        var agents = mock(AgentDao.class); var bindings = mock(AgentSkillDao.class); var skills = mock(SkillDao.class);
        var executors = mock(ExecutorDao.class); var presence = mock(ConversationRuntimePresence.class);
        var configs = mock(ExecutorLaunchConfigService.class);
        var agent = new AgentDO(); agent.setId(10L); agent.setOnlineVersionId(11L);
        when(agents.findPlatformAgent(1L)).thenReturn(agent);
        var row = new SkillDO(); row.setId(78L); row.setTenantId(1L); row.setType("SKILL");
        row.setName("AutoWonder Digital Worker Manager");
        row.setInstallSpec(com.aliyun.autowonder.json.JSON.toJSONString(ChiefEffectiveConfigResolverTest.frozenMasterAgentManagerConfig()));
        String originalSpec = row.getInstallSpec();
        var bound = new AgentSkillDO(); bound.setTenantId(1L); bound.setSkillId(78L);
        when(bindings.listByVersion(11L)).thenReturn(List.of(bound)); when(skills.findById(78L)).thenReturn(row);
        var executor = new ExecutorDO(); executor.setId(20L); executor.setTenantId(1L); executor.setClientKind("QODER_CLI");
        when(executors.listByAgent(1L, 10L)).thenReturn(List.of(executor));
        var config = new ExecutorLaunchConfigVO(); config.setMemoryMode("platform"); config.setModel("auto");
        config.setReasoningEffort("medium"); config.setContextWindow("260000");
        when(configs.readStoredConfig(20L, 1L)).thenReturn(config);
        when(presence.isExecutorOnline(20L)).thenReturn(true);
        when(presence.supportsProtocolFeature(20L, ConversationProtocolFeatures.TURN_EVENT)).thenReturn(true);
        var setup = new ChiefOfStaffSetupService(agents, bindings, skills, new PlatformSkillCatalog(), mock(PlatformAgentSeeder.class),
                executors, mock(ExecutorService.class), presence, mock(WorkspaceDao.class), configs,
                mock(ExecutorLaunchOptionsService.class), mock(AgentEnvironmentVariableRefDao.class));
        var first = setup.inspect(1L);
        assertTrue(first.ready()); assertTrue(first.skillsConfigured()); assertTrue(first.missingSkills().isEmpty());
        assertEquals(first, setup.inspect(1L));
        assertEquals(78L, bound.getSkillId()); assertEquals(originalSpec, row.getInstallSpec());
        assertFalse(row.getInstallSpec().contains("autowonder.list_runtimes"));
        assertFalse(row.getInstallSpec().contains("autowonder.create_managed_executor"));
        assertNull(executor.getManagementMode()); assertNull(executor.getRuntimeInstanceId());
    }

    @Test void historicalInstalledOfficialChiefRemainsReadyWithOptionalRuntimeToolsUnavailable() throws Exception {
        var agents=mock(AgentDao.class); var bindings=mock(AgentSkillDao.class); var skills=mock(SkillDao.class);
        var executors=mock(ExecutorDao.class); var presence=mock(ConversationRuntimePresence.class);
        var configs=mock(ExecutorLaunchConfigService.class);
        var agent=new AgentDO(); agent.setId(10L); agent.setOnlineVersionId(11L);
        when(agents.findPlatformAgent(1L)).thenReturn(agent);
        List<?> history;
        try(var in=getClass().getResourceAsStream("/agents/chief_official_skill_history.json")) {
            history=(List<?>)com.aliyun.autowonder.json.JSON.parse(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
        }
        var historic=history.stream().map(v->(Map<?,?>)v).filter(v->"bf58271dff5980cc9fd34e57070be30839eb5c91".equals(v.get("sourceCommit"))).findFirst().orElseThrow();
        var row=new SkillDO(); row.setId(77L); row.setTenantId(1L); row.setType("SKILL"); row.setName("autowonder-workitem-operator");
        row.setInstallSpec(com.aliyun.autowonder.json.JSON.toJSONString(historic.get("config")));
        var bound=new AgentSkillDO(); bound.setTenantId(1L); bound.setSkillId(77L);
        when(bindings.listByVersion(11L)).thenReturn(List.of(bound)); when(skills.findById(77L)).thenReturn(row);
        var executor=new ExecutorDO(); executor.setId(20L); executor.setTenantId(1L); executor.setClientKind("QODER_CLI");
        when(executors.listByAgent(1L,10L)).thenReturn(List.of(executor));
        var config=new ExecutorLaunchConfigVO(); config.setMemoryMode("platform"); config.setModel("auto"); config.setReasoningEffort("medium"); config.setContextWindow("260000");
        when(configs.readStoredConfig(20L,1L)).thenReturn(config);
        when(presence.isExecutorOnline(20L)).thenReturn(true); when(presence.supportsProtocolFeature(20L,ConversationProtocolFeatures.TURN_EVENT)).thenReturn(true);
        var setup=new ChiefOfStaffSetupService(agents,bindings,skills,new PlatformSkillCatalog(),mock(PlatformAgentSeeder.class),executors,mock(ExecutorService.class),presence,mock(WorkspaceDao.class),configs,mock(ExecutorLaunchOptionsService.class),mock(AgentEnvironmentVariableRefDao.class));
        assertTrue(setup.inspect(1L).ready()); assertTrue(setup.inspect(1L).skillsConfigured());
        assertEquals(77L,bound.getSkillId()); assertFalse(row.getInstallSpec().contains("update_workitem_tags"));
    }

    @Test void officialSkillsDoNotRequireCopiesOrPublishingWorkspaceDrafts() {
        var agents=mock(AgentDao.class); var bindings=mock(AgentSkillDao.class); var skills=mock(SkillDao.class);
        var executors=mock(ExecutorDao.class); var executorService=mock(ExecutorService.class);
        var workspaces=mock(WorkspaceDao.class); var launch=mock(ExecutorLaunchConfigService.class);
        var agent=new AgentDO(); agent.setId(10L); agent.setOnlineVersionId(11L); agent.setEditingVersionId(99L);
        when(agents.findPlatformAgent(1L)).thenReturn(agent);
        when(workspaces.findByIdForUpdate(1L)).thenReturn(new com.aliyun.autowonder.workspace.WorkspaceDO());
        var executor=new ExecutorDO(); executor.setId(20L); executor.setTenantId(1L); executor.setClientKind("QODER_CLI");
        when(executors.listByAgent(1L,10L)).thenReturn(List.of(executor));
        var config=new ExecutorLaunchConfigVO(); config.setMemoryMode("platform"); config.setModel("space-model");
        config.setReasoningEffort("medium"); config.setContextWindow("260000");
        when(launch.readStoredConfig(20L,1L)).thenReturn(config);
        var service=new ChiefOfStaffSetupService(agents,bindings,skills,new PlatformSkillCatalog(),
                mock(PlatformAgentSeeder.class),executors,executorService,mock(ConversationRuntimePresence.class),
                workspaces,launch,mock(ExecutorLaunchOptionsService.class),mock(AgentEnvironmentVariableRefDao.class));
        var status=service.inspect(1L);
        assertTrue(status.skillsConfigured());
        assertTrue(status.missingSkills().isEmpty());
        assertFalse(status.ready(), "An offline executor must not be reported ready");
        assertTrue(service.complete(1L,3L,new CreateExecutorRequest()).skillsConfigured());
        assertEquals(99L, agent.getEditingVersionId());
        verifyNoInteractions(executorService);
        verify(launch,never()).updateConfig(anyLong(),anyLong(),any(),anyLong());
        var missing = new AgentSkillDO(); missing.setSkillId(55L); missing.setTenantId(1L);
        when(bindings.listByVersion(11L)).thenReturn(List.of(missing));
        assertFalse(service.inspect(1L).skillsConfigured(), "Missing required extension must not look configured");
        assertTrue(service.inspect(1L).missingSkills().contains("skill:55"));
        var conflicting = new SkillDO(); conflicting.setId(55L); conflicting.setTenantId(1L);
        conflicting.setType("MCP"); conflicting.setName("autowonder");
        conflicting.setInstallSpec("{\"url\":\"https://custom.invalid\"}");
        when(skills.findById(55L)).thenReturn(conflicting);
        assertFalse(service.inspect(1L).skillsConfigured(), "Reserved MCP namespace conflict must remain visible");
        assertFalse(service.inspect(1L).ready());
    }

    @Test void fillsDefaultsFromTheTargetWorkspaceCatalogOnly() {
        var agents=mock(AgentDao.class);var bindings=mock(AgentSkillDao.class);var skills=mock(SkillDao.class);
        var executors=mock(ExecutorDao.class);var executorService=mock(ExecutorService.class);
        var workspaces=mock(WorkspaceDao.class);var configs=mock(ExecutorLaunchConfigService.class);
        var options=mock(ExecutorLaunchOptionsService.class);var agent=new AgentDO();agent.setId(10L);agent.setOnlineVersionId(11L);
        when(agents.findPlatformAgent(1L)).thenReturn(agent);
        when(workspaces.findByIdForUpdate(1L)).thenReturn(new com.aliyun.autowonder.workspace.WorkspaceDO());
        when(bindings.listByVersion(11L)).thenReturn(List.of());
        var executor=new ExecutorDO();executor.setId(20L);executor.setTenantId(1L);executor.setClientKind("QODER_CLI");
        when(executors.listByAgent(1L,10L)).thenReturn(List.of(executor));
        var incomplete=new ExecutorLaunchConfigVO();incomplete.setVersion(4);
        when(configs.readStoredConfig(20L,1L)).thenReturn(incomplete);
        var defaults=new ExecutorLaunchOptionsVO();
        defaults.setDefaultMemoryMode("platform");defaults.setDefaultCreateModel("auto");
        defaults.setDefaultReasoningEffort("medium");defaults.setDefaultContextWindow("260000");
        when(options.launchOptions(1L,"QODER_CLI")).thenReturn(defaults);
        var service=new ChiefOfStaffSetupService(agents,bindings,skills,new PlatformSkillCatalog(),
                mock(PlatformAgentSeeder.class),executors,executorService,mock(ConversationRuntimePresence.class),
                workspaces,configs,options,mock(AgentEnvironmentVariableRefDao.class));

        service.complete(1L,3L,new CreateExecutorRequest());

        // Defaults come from the workspace being set up, never from another workspace's catalog.
        verify(options).launchOptions(1L,"QODER_CLI");
        var request=org.mockito.ArgumentCaptor.forClass(UpdateExecutorLaunchConfigRequest.class);
        verify(configs).updateConfig(eq(20L),eq(1L),request.capture(),eq(3L));
        assertEquals("auto",request.getValue().getModel());
        assertEquals("platform",request.getValue().getMemoryMode());
        assertEquals("medium",request.getValue().getReasoningEffort());
        assertEquals("260000",request.getValue().getContextWindow());
    }

    @Test void completeConfigurationIsIdempotentAndNeverUsesAIOrChangesCustomSettings() {
        var agents=mock(AgentDao.class);var bindings=mock(AgentSkillDao.class);var skills=mock(SkillDao.class);
        var seeder=mock(PlatformAgentSeeder.class);
        var executors=mock(ExecutorDao.class);var executorService=mock(ExecutorService.class);var presence=mock(ConversationRuntimePresence.class);
        var workspaces=mock(WorkspaceDao.class);var configs=mock(ExecutorLaunchConfigService.class);var options=mock(ExecutorLaunchOptionsService.class);
        var catalog=new PlatformSkillCatalog();var agent=new AgentDO();agent.setId(10L);agent.setOnlineVersionId(11L);
        when(agents.findPlatformAgent(1L)).thenReturn(agent);
        when(workspaces.findByIdForUpdate(1L)).thenReturn(new com.aliyun.autowonder.workspace.WorkspaceDO());
        List<AgentSkillDO> bound=new ArrayList<>();long id=0;
        for(var template:catalog.list()) {
            var skill=new SkillDO();skill.setId(++id);skill.setInstallSpec(template.getInstallSpec());
            skill.setTenantId(1L); skill.setType("SKILL"); skill.setName(template.getName());
            when(skills.findById(id)).thenReturn(skill);
            when(skills.findByTypeAndName(1L,"SKILL",template.getName())).thenReturn(skill);
            var binding=new AgentSkillDO();binding.setSkillId(id);binding.setTenantId(1L);bound.add(binding);
        }
        when(bindings.listByVersion(11L)).thenReturn(bound);
        var executor=new ExecutorDO();executor.setId(20L);executor.setTenantId(1L);executor.setClientKind("QODER_CLI");
        when(executors.listByAgent(1L,10L)).thenReturn(List.of(executor));
        var config=new ExecutorLaunchConfigVO();config.setModel("existing-model");config.setMemoryMode("platform");config.setReasoningEffort("medium");config.setContextWindow("260000");
        when(configs.readStoredConfig(20L,1L)).thenReturn(config);
        when(presence.isExecutorOnline(20L)).thenReturn(true);
        when(presence.supportsProtocolFeature(20L,ConversationProtocolFeatures.TURN_EVENT)).thenReturn(true);
        var service=new ChiefOfStaffSetupService(agents,bindings,skills,catalog,seeder,executors,executorService,presence,workspaces,configs,options,mock(AgentEnvironmentVariableRefDao.class));
        assertTrue(service.inspect(1L).ready());
        assertTrue(service.complete(1L,3L,new CreateExecutorRequest()).ready());
        verifyNoInteractions(executorService,options);
        verify(configs,never()).updateConfig(anyLong(),anyLong(),any(),anyLong());
        when(presence.supportsProtocolFeature(20L,ConversationProtocolFeatures.TURN_EVENT)).thenReturn(false);
        assertFalse(service.inspect(1L).ready());
        config.setModel(null);assertFalse(service.inspect(1L).launchConfigured());
    }
}
