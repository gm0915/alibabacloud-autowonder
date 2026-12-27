package com.aliyun.autowonder.agent;

import com.aliyun.autowonder.common.error.BizException;

import com.aliyun.autowonder.agent.dto.AgentVO;
import com.aliyun.autowonder.agent.dto.AgentVersionVO;
import com.aliyun.autowonder.agent.dto.CreateAgentRequest;
import com.aliyun.autowonder.agent.dto.RepoPermRequest;
import com.aliyun.autowonder.agent.dto.UpdateAgentRequest;
import com.aliyun.autowonder.agent.dto.UpdateConfigRequest;
import com.aliyun.autowonder.environment.EnvironmentVariableDO;
import com.aliyun.autowonder.environment.EnvironmentVariableDao;
import com.aliyun.autowonder.executor.ExecutorDO;
import com.aliyun.autowonder.executor.ExecutorDao;
import com.aliyun.autowonder.executor.ExecutorRegistry;
import com.aliyun.autowonder.executor.ManagedExecutorAvailability;
import com.aliyun.autowonder.memory.MemoryDO;
import com.aliyun.autowonder.memory.MemoryDao;
import com.aliyun.autowonder.repo.RepoDO;
import com.aliyun.autowonder.repo.RepoDao;
import com.aliyun.autowonder.sdlc.SdlcDO;
import com.aliyun.autowonder.sdlc.SdlcDao;
import com.aliyun.autowonder.skill.SkillDO;
import com.aliyun.autowonder.skill.SkillDao;
import com.aliyun.autowonder.squad.SquadAttributionService;
import com.aliyun.autowonder.squad.SquadMemberDao;
import com.aliyun.autowonder.user.UserDO;
import com.aliyun.autowonder.user.UserDao;
import com.aliyun.autowonder.workspace.WorkspaceDao;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentServiceTest {

    AgentDao agentDao;
    AgentVersionDao versionDao;
    AgentRepoPermDao repoPermDao;
    AgentSkillDao skillDao;
    AgentMemoryRefDao memoryRefDao;
    WorkspaceDao workspaceDao;
    ExecutorDao executorDao;
    ExecutorRegistry executorRegistry;
    SkillDao capabilityDao;
    RepoDao repoDao;
    EnvironmentVariableDao environmentVariableDao;
    AgentEnvironmentVariableRefDao environmentVariableRefDao;
    SquadMemberDao squadMemberDao;
    SdlcDao sdlcDao;
    AgentService service;

    @BeforeEach
    void setUp() {
        agentDao = mock(AgentDao.class);
        versionDao = mock(AgentVersionDao.class);
        repoPermDao = mock(AgentRepoPermDao.class);
        skillDao = mock(AgentSkillDao.class);
        memoryRefDao = mock(AgentMemoryRefDao.class);
        workspaceDao = mock(WorkspaceDao.class);
        executorDao = mock(ExecutorDao.class);
        executorRegistry = mock(ExecutorRegistry.class);
        capabilityDao = mock(SkillDao.class);
        repoDao = mock(RepoDao.class);
        environmentVariableDao = mock(EnvironmentVariableDao.class);
        environmentVariableRefDao = mock(AgentEnvironmentVariableRefDao.class);
        squadMemberDao = mock(SquadMemberDao.class);
        sdlcDao = mock(SdlcDao.class);
        service = new AgentService(agentDao, versionDao, repoPermDao, skillDao, memoryRefDao, workspaceDao,
                executorDao, executorRegistry);
    }

    /** Production wiring for the initial binding slice: repositories, capabilities and environment variables. */
    private AgentService serviceWithInitialBindings() {
        AgentService withBindings = new AgentService(agentDao, versionDao, repoPermDao, skillDao,
                memoryRefDao, workspaceDao, executorDao, executorRegistry, capabilityDao,
                environmentVariableRefDao, environmentVariableDao, sdlcDao);
        withBindings.setRepoDao(repoDao);
        return withBindings;
    }

    /** Creation-time SDLC binding needs the reference resolver; production wires it through the same constructor. */
    private AgentService serviceWithSdlc() {
        return new AgentService(agentDao, versionDao, repoPermDao, skillDao, memoryRefDao, workspaceDao,
                executorDao, executorRegistry, capabilityDao, sdlcDao);
    }

    private SdlcDO sdlc(long id, long tenantId, String status) {
        SdlcDO row = new SdlcDO();
        row.setId(id);
        row.setTenantId(tenantId);
        row.setName("流程-" + id);
        row.setStatus(status);
        return row;
    }

    private void stubInserts() {
        doAnswer(inv -> { ((AgentDO) inv.getArgument(0)).setId(1L); return null; })
                .when(agentDao).insert(any());
        doAnswer(inv -> { ((AgentVersionDO) inv.getArgument(0)).setId(2L); return null; })
                .when(versionDao).insert(any());
    }

    /** 生产装配含能力目录依赖；默认 service 走旧构造器，用于验证依赖缺失时的兜底。 */
    private AgentService serviceWithCapabilities() {
        return new AgentService(agentDao, versionDao, repoPermDao, skillDao, memoryRefDao, workspaceDao,
                executorDao, executorRegistry, capabilityDao);
    }

    /** 生产装配含仓库目录依赖；默认 service 不注入该依赖，用于验证依赖缺失时的兜底。 */
    private AgentService serviceWithRepositories() {
        AgentService withRepos = new AgentService(agentDao, versionDao, repoPermDao, skillDao,
                memoryRefDao, workspaceDao, executorDao, executorRegistry);
        withRepos.setRepoDao(repoDao);
        return withRepos;
    }

    /** 生产装配含小队成员依赖；默认 service 不注入该依赖，用于验证依赖缺失时的兜底。 */
    private AgentService serviceWithSquadMembers() {
        AgentService withMembers = new AgentService(agentDao, versionDao, repoPermDao, skillDao,
                memoryRefDao, workspaceDao, executorDao, executorRegistry);
        withMembers.setSquadMemberDao(squadMemberDao);
        return withMembers;
    }

    @Test
    void chiefSetupResumesOnlyAdditiveBuiltinDraftsAndPreservesCustomChanges() {
        var agent = new AgentDO(); agent.setId(1L); agent.setTenantId(100L); agent.setKind("PLATFORM");
        agent.setOnlineVersionId(2L); agent.setEditingVersionId(3L);
        var online = new AgentVersionDO(); online.setId(2L); online.setTenantId(100L); online.setAgentId(1L);
        var draft = new AgentVersionDO(); draft.setId(3L); draft.setTenantId(100L); draft.setAgentId(1L); draft.setStatus("DRAFT");
        when(agentDao.findById(1L)).thenReturn(agent);
        when(versionDao.findById(2L)).thenReturn(online); when(versionDao.findById(3L)).thenReturn(draft);
        var binding = new AgentSkillDO(); binding.setSkillId(9L);
        when(skillDao.listByVersion(3L)).thenReturn(List.of(binding));
        assertEquals("DRAFT", service.validateChiefSetupDraft(1L, 100L, java.util.Set.of(9L)));
        draft.setStatus("PENDING_REVIEW");
        assertEquals("PENDING_REVIEW", service.validateChiefSetupDraft(1L, 100L, java.util.Set.of(9L)));
        assertThrows(BizException.class, () -> service.validateChiefSetupDraft(1L, 100L, java.util.Set.of()));
        draft.setResponsibilities("User customization");
        assertThrows(BizException.class, () -> service.validateChiefSetupDraft(1L, 100L, java.util.Set.of(9L)));
        verify(versionDao, never()).updateStatus(anyLong(), anyLong(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void create_builds_agent_and_draft_version() {
        doAnswer(inv -> { ((AgentDO) inv.getArgument(0)).setId(1L); return null; })
                .when(agentDao).insert(any());
        doAnswer(inv -> { ((AgentVersionDO) inv.getArgument(0)).setId(2L); return null; })
                .when(versionDao).insert(any());

        CreateAgentRequest req = new CreateAgentRequest();
        req.setName("架构师");
        req.setRoleName("architect");

        AgentVO vo = service.create(req, 100L, 7L);

        assertNotNull(vo.getId());
        assertEquals("架构师", vo.getName());
        assertEquals("DRAFT", vo.getStatus());
        assertEquals(Integer.valueOf(1), vo.getLatestVersionNo());
        verify(agentDao).insert(argThat((AgentDO a) ->
                a.getTenantId() == 100L && "DRAFT".equals(a.getStatus())
                        && a.getLatestVersionNo() == 1));
        verify(versionDao).insert(argThat((AgentVersionDO v) ->
                v.getVersionNo() == 1 && "DRAFT".equals(v.getStatus())
                        && "architect".equals(v.getRoleName())));
    }

    @Test
    void create_blank_name_throws() {
        CreateAgentRequest req = new CreateAgentRequest();
        req.setName("  ");
        BizException ex = assertThrows(BizException.class, () -> service.create(req, 100L, 7L));
        assertEquals("14008", ex.getCode());
    }

    /** 创建时绑定：校验通过后写入初始 v1 草稿，草稿内保留同一 SDLC ID 且不自动提交。 */
    @Test
    void create_binds_sdlc_to_initial_draft_version() {
        stubInserts();
        when(sdlcDao.findByIdForUpdate(7L, 100L)).thenReturn(sdlc(7L, 100L, "ENABLED"));

        CreateAgentRequest req = new CreateAgentRequest();
        req.setName("绑定流程的员工");
        req.setSdlcId(7L);

        AgentVO vo = serviceWithSdlc().create(req, 100L, 7L);

        assertEquals("DRAFT", vo.getStatus());
        verify(sdlcDao).findByIdForUpdate(7L, 100L);
        verify(versionDao).insert(argThat((AgentVersionDO v) ->
                Long.valueOf(7L).equals(v.getSdlcId())
                        && v.getVersionNo() == 1
                        && "DRAFT".equals(v.getStatus())));
    }

    /** 草稿、启用、停用的流程都允许绑定；绑定不会改动流程本身的状态。 */
    @Test
    void create_accepts_draft_enabled_and_disabled_sdlc_statuses() {
        for (String status : List.of("DRAFT", "ENABLED", "DISABLED")) {
            reset(agentDao, versionDao, sdlcDao);
            stubInserts();
            when(sdlcDao.findByIdForUpdate(7L, 100L)).thenReturn(sdlc(7L, 100L, status));

            CreateAgentRequest req = new CreateAgentRequest();
            req.setName("员工-" + status);
            req.setSdlcId(7L);

            serviceWithSdlc().create(req, 100L, 7L);

            verify(versionDao).insert(argThat((AgentVersionDO v) -> Long.valueOf(7L).equals(v.getSdlcId())));
            verify(sdlcDao, never()).updateStatus(anyLong(), anyLong(), any(), any(), any(), any());
        }
    }

    /** 省略新字段时保持旧客户端行为：不查流程、初始版本不带绑定。 */
    @Test
    void create_without_sdlc_keeps_unbound_and_skips_lookup() {
        stubInserts();

        CreateAgentRequest req = new CreateAgentRequest();
        req.setName("未绑定流程的员工");

        serviceWithSdlc().create(req, 100L, 7L);

        verifyNoInteractions(sdlcDao);
        verify(versionDao).insert(argThat((AgentVersionDO v) -> v.getSdlcId() == null));
    }

    /** 显式 null 与省略等价。 */
    @Test
    void create_with_null_sdlc_keeps_unbound_and_skips_lookup() {
        stubInserts();

        CreateAgentRequest req = new CreateAgentRequest();
        req.setName("显式清空流程");
        req.setSdlcId(null);

        serviceWithSdlc().create(req, 100L, 7L);

        verifyNoInteractions(sdlcDao);
        verify(versionDao).insert(argThat((AgentVersionDO v) -> v.getSdlcId() == null));
    }

    /** 不存在、跨空间或已删除的流程被拒绝，且校验先于首次写入，不残留 Agent / AgentVersion。 */
    @Test
    void create_rejects_unresolvable_sdlc_reference_without_residue() {
        when(sdlcDao.findByIdForUpdate(7L, 100L)).thenReturn(null);

        CreateAgentRequest req = new CreateAgentRequest();
        req.setName("非法流程引用");
        req.setSdlcId(7L);

        BizException ex = assertThrows(BizException.class, () -> serviceWithSdlc().create(req, 100L, 7L));

        assertEquals("16001", ex.getCode());
        verify(sdlcDao).findByIdForUpdate(7L, 100L);
        verifyNoInteractions(agentDao, versionDao);
    }

    /** 未装配流程校验依赖时直接拒绝绑定，而不是写入未经校验的引用。 */
    @Test
    void create_rejects_sdlc_binding_when_resolver_is_missing() {
        CreateAgentRequest req = new CreateAgentRequest();
        req.setName("缺少校验依赖");
        req.setSdlcId(7L);

        BizException ex = assertThrows(BizException.class, () -> service.create(req, 100L, 7L));

        assertEquals("16001", ex.getCode());
        verifyNoInteractions(agentDao, versionDao);
    }

    private RepoDO repo(long id, long tenantId) {
        RepoDO row = new RepoDO();
        row.setId(id);
        row.setTenantId(tenantId);
        row.setName("仓库-" + id);
        return row;
    }

    private SkillDO capability(long id, long tenantId) {
        SkillDO row = new SkillDO();
        row.setId(id);
        row.setTenantId(tenantId);
        row.setName("能力-" + id);
        row.setType("SKILL");
        return row;
    }

    private EnvironmentVariableDO activeVariable(long id) {
        EnvironmentVariableDO row = new EnvironmentVariableDO();
        row.setId(id);
        row.setName("VAR_" + id);
        return row;
    }

    private RepoPermRequest repoPerm(Long repoId, String permLevel, List<String> patterns) {
        RepoPermRequest request = new RepoPermRequest();
        request.setRepoId(repoId);
        request.setPermLevel(permLevel);
        request.setAllowedBranchPatterns(patterns);
        return request;
    }

    /** 四项配置一次性写入初始 v1：identityJson、仓库权限、能力与环境变量都挂在同一版本。 */
    @Test
    void create_writes_evolution_mode_and_initial_bindings_to_draft_version() {
        stubInserts();
        when(repoDao.findById(11L)).thenReturn(repo(11L, 100L));
        when(capabilityDao.findById(3L)).thenReturn(capability(3L, 100L));
        when(environmentVariableDao.findActiveByIdForUpdate(100L, 9L)).thenReturn(activeVariable(9L));

        CreateAgentRequest req = new CreateAgentRequest();
        req.setName("一次配齐");
        req.setEvolutionMode("assisted");
        req.setRepoPerms(List.of(repoPerm(11L, "WRITE", List.of("master", "release/*"))));
        req.setSkillIds(List.of(3L));
        req.setEnvironmentVariableIds(List.of(9L));

        serviceWithInitialBindings().create(req, 100L, 7L);

        verify(versionDao).insert(argThat((AgentVersionDO v) ->
                "ASSISTED".equals(com.aliyun.autowonder.json.JSON.parseObject(v.getIdentityJson())
                        .getString("evolutionMode"))));
        verify(repoPermDao).insert(argThat((AgentRepoPermDO p) ->
                Long.valueOf(2L).equals(p.getAgentVersionId())
                        && Long.valueOf(100L).equals(p.getTenantId())
                        && Long.valueOf(11L).equals(p.getRepoId())
                        && "WRITE".equals(p.getPermLevel())
                        && List.of("master", "release/*").equals(
                                BranchPatternPolicy.decode(p.getAllowedBranchPatterns()))));
        verify(skillDao).insert(argThat((AgentSkillDO s) ->
                Long.valueOf(2L).equals(s.getAgentVersionId()) && Long.valueOf(3L).equals(s.getSkillId())));
        verify(environmentVariableRefDao).insert(argThat((AgentEnvironmentVariableRefDO r) ->
                Long.valueOf(2L).equals(r.getAgentVersionId())
                        && Long.valueOf(9L).equals(r.getEnvironmentVariableId())));
    }

    /** 旧客户端不传新字段时保持原行为：不写 identityJson，不查也不写任何绑定。 */
    @Test
    void create_without_new_fields_keeps_legacy_draft_and_skips_binding_lookups() {
        stubInserts();

        CreateAgentRequest req = new CreateAgentRequest();
        req.setName("旧客户端");
        req.setEvolutionMode("   ");

        serviceWithInitialBindings().create(req, 100L, 7L);

        verify(versionDao).insert(argThat((AgentVersionDO v) -> v.getIdentityJson() == null));
        verifyNoInteractions(repoDao, capabilityDao, environmentVariableDao,
                environmentVariableRefDao, repoPermDao, skillDao);
    }

    @Test
    void create_rejects_invalid_evolution_mode_without_residue() {
        CreateAgentRequest req = new CreateAgentRequest();
        req.setName("非法模式");
        req.setEvolutionMode("ROGUE");

        BizException ex = assertThrows(BizException.class,
                () -> serviceWithInitialBindings().create(req, 100L, 7L));

        assertEquals("10001", ex.getCode());
        verifyNoInteractions(agentDao, versionDao);
    }

    @Test
    void create_rejects_unknown_repository_without_residue() {
        when(repoDao.findById(11L)).thenReturn(null);
        CreateAgentRequest req = new CreateAgentRequest();
        req.setName("未知仓库");
        req.setRepoPerms(List.of(repoPerm(11L, "READ", null)));

        BizException ex = assertThrows(BizException.class,
                () -> serviceWithInitialBindings().create(req, 100L, 7L));

        assertEquals("20001", ex.getCode());
        verifyNoInteractions(agentDao, versionDao, repoPermDao);
    }

    @Test
    void create_rejects_cross_tenant_repository_without_residue() {
        when(repoDao.findById(11L)).thenReturn(repo(11L, 200L));
        CreateAgentRequest req = new CreateAgentRequest();
        req.setName("跨空间仓库");
        req.setRepoPerms(List.of(repoPerm(11L, "READ", null)));

        BizException ex = assertThrows(BizException.class,
                () -> serviceWithInitialBindings().create(req, 100L, 7L));

        assertEquals("20001", ex.getCode());
        verifyNoInteractions(agentDao, versionDao, repoPermDao);
    }

    @Test
    void create_rejects_missing_repository_id_with_keyed_error() {
        CreateAgentRequest req = new CreateAgentRequest();
        req.setName("缺仓库 id");
        req.setRepoPerms(java.util.Arrays.asList((RepoPermRequest) null));

        BizException ex = assertThrows(BizException.class,
                () -> serviceWithInitialBindings().create(req, 100L, 7L));

        assertEquals("10001", ex.getCode());
        assertEquals("agent.repo_perm.repo_id_required", ex.getMessageKey());
        verifyNoInteractions(agentDao, versionDao);
    }

    @Test
    void create_rejects_invalid_permission_level_without_residue() {
        when(repoDao.findById(11L)).thenReturn(repo(11L, 100L));
        CreateAgentRequest req = new CreateAgentRequest();
        req.setName("非法权限级别");
        req.setRepoPerms(List.of(repoPerm(11L, "OWNER", null)));

        BizException ex = assertThrows(BizException.class,
                () -> serviceWithInitialBindings().create(req, 100L, 7L));

        assertEquals("10001", ex.getCode());
        assertEquals("agent.repo_perm.perm_level_invalid", ex.getMessageKey());
        verifyNoInteractions(agentDao, versionDao, repoPermDao);
    }

    @Test
    void create_defaults_blank_permission_level_to_read() {
        stubInserts();
        when(repoDao.findById(11L)).thenReturn(repo(11L, 100L));
        CreateAgentRequest req = new CreateAgentRequest();
        req.setName("默认只读");
        req.setRepoPerms(List.of(repoPerm(11L, " ", List.of())));

        serviceWithInitialBindings().create(req, 100L, 7L);

        verify(repoPermDao).insert(argThat((AgentRepoPermDO p) ->
                "READ".equals(p.getPermLevel()) && p.getAllowedBranchPatterns() == null));
    }

    @Test
    void create_rejects_invalid_branch_pattern_without_residue() {
        when(repoDao.findById(11L)).thenReturn(repo(11L, 100L));
        CreateAgentRequest req = new CreateAgentRequest();
        req.setName("非法分支规则");
        req.setRepoPerms(List.of(repoPerm(11L, "READ", List.of("release/**"))));

        BizException ex = assertThrows(BizException.class,
                () -> serviceWithInitialBindings().create(req, 100L, 7L));

        assertEquals("10001", ex.getCode());
        assertEquals("agent.branch_pattern.wildcard", ex.getMessageKey());
        verifyNoInteractions(agentDao, versionDao, repoPermDao);
    }

    @Test
    void create_rejects_unknown_capability_without_residue() {
        when(capabilityDao.findById(3L)).thenReturn(null);
        CreateAgentRequest req = new CreateAgentRequest();
        req.setName("未知能力");
        req.setSkillIds(List.of(3L));

        BizException ex = assertThrows(BizException.class,
                () -> serviceWithInitialBindings().create(req, 100L, 7L));

        assertEquals("22001", ex.getCode());
        verifyNoInteractions(agentDao, versionDao, skillDao);
    }

    @Test
    void create_rejects_missing_capability_id_with_keyed_error() {
        CreateAgentRequest req = new CreateAgentRequest();
        req.setName("缺能力 id");
        req.setSkillIds(java.util.Arrays.asList((Long) null));

        BizException ex = assertThrows(BizException.class,
                () -> serviceWithInitialBindings().create(req, 100L, 7L));

        assertEquals("10001", ex.getCode());
        assertEquals("agent.skill.id_required", ex.getMessageKey());
        verifyNoInteractions(agentDao, versionDao);
    }

    @Test
    void create_rejects_disabled_environment_variable_without_residue() {
        when(environmentVariableDao.findActiveByIdForUpdate(100L, 9L)).thenReturn(null);
        CreateAgentRequest req = new CreateAgentRequest();
        req.setName("停用变量");
        req.setEnvironmentVariableIds(List.of(9L));

        BizException ex = assertThrows(BizException.class,
                () -> serviceWithInitialBindings().create(req, 100L, 7L));

        assertEquals("33001", ex.getCode());
        verifyNoInteractions(agentDao, versionDao, environmentVariableRefDao);
    }

    @Test
    void create_rejects_missing_environment_variable_id_with_keyed_error() {
        CreateAgentRequest req = new CreateAgentRequest();
        req.setName("缺变量 id");
        req.setEnvironmentVariableIds(java.util.Arrays.asList((Long) null));

        BizException ex = assertThrows(BizException.class,
                () -> serviceWithInitialBindings().create(req, 100L, 7L));

        assertEquals("10001", ex.getCode());
        assertEquals("agent.environment_variable.id_required", ex.getMessageKey());
        verifyNoInteractions(agentDao, versionDao);
    }

    @Test
    void create_dedupes_bindings_and_keeps_last_repository_entry() {
        stubInserts();
        when(repoDao.findById(11L)).thenReturn(repo(11L, 100L));
        when(capabilityDao.findById(3L)).thenReturn(capability(3L, 100L));
        when(environmentVariableDao.findActiveByIdForUpdate(100L, 9L)).thenReturn(activeVariable(9L));
        CreateAgentRequest req = new CreateAgentRequest();
        req.setName("去重");
        req.setRepoPerms(List.of(
                repoPerm(11L, "READ", List.of()),
                repoPerm(11L, "ADMIN", List.of("main"))));
        req.setSkillIds(List.of(3L, 3L));
        req.setEnvironmentVariableIds(List.of(9L, 9L));

        serviceWithInitialBindings().create(req, 100L, 7L);

        verify(repoPermDao, times(1)).insert(argThat((AgentRepoPermDO p) ->
                "ADMIN".equals(p.getPermLevel())
                        && List.of("main").equals(
                                BranchPatternPolicy.decode(p.getAllowedBranchPatterns()))));
        verify(skillDao, times(1)).insert(any());
        verify(environmentVariableRefDao, times(1)).insert(any());
        verify(environmentVariableDao, times(1)).findActiveByIdForUpdate(100L, 9L);
    }

    /** 环境变量按 id 升序加锁，避免并发创建时反序持锁导致死锁。 */
    @Test
    void create_locks_environment_variables_in_ascending_id_order() {
        stubInserts();
        when(environmentVariableDao.findActiveByIdForUpdate(100L, 5L)).thenReturn(activeVariable(5L));
        when(environmentVariableDao.findActiveByIdForUpdate(100L, 9L)).thenReturn(activeVariable(9L));
        CreateAgentRequest req = new CreateAgentRequest();
        req.setName("升序加锁");
        req.setEnvironmentVariableIds(List.of(9L, 5L));

        serviceWithInitialBindings().create(req, 100L, 7L);

        InOrder inOrder = inOrder(environmentVariableDao);
        inOrder.verify(environmentVariableDao).findActiveByIdForUpdate(100L, 5L);
        inOrder.verify(environmentVariableDao).findActiveByIdForUpdate(100L, 9L);
    }

    /** 未装配校验依赖时拒绝绑定，而不是写入未经校验的引用。 */
    @Test
    void create_rejects_initial_bindings_when_reference_dependencies_are_missing() {
        CreateAgentRequest repoRequest = new CreateAgentRequest();
        repoRequest.setName("缺仓库目录");
        repoRequest.setRepoPerms(List.of(repoPerm(11L, "READ", null)));
        CreateAgentRequest skillRequest = new CreateAgentRequest();
        skillRequest.setName("缺能力目录");
        skillRequest.setSkillIds(List.of(3L));
        CreateAgentRequest envRequest = new CreateAgentRequest();
        envRequest.setName("缺变量目录");
        envRequest.setEnvironmentVariableIds(List.of(9L));

        assertThrows(IllegalStateException.class, () -> service.create(repoRequest, 100L, 7L));
        assertThrows(IllegalStateException.class, () -> service.create(skillRequest, 100L, 7L));
        assertThrows(IllegalStateException.class, () -> service.create(envRequest, 100L, 7L));
        verifyNoInteractions(agentDao, versionDao);
    }

    @Test
    void get_not_found_throws() {
        when(agentDao.findById(9L)).thenReturn(null);
        BizException ex = assertThrows(BizException.class, () -> service.get(9L, 100L));
        assertEquals("14001", ex.getCode());
    }

    @Test
    void get_includes_online_version_identity_fields() {
        AgentDO agent = new AgentDO();
        agent.setId(1L);
        agent.setTenantId(100L);
        agent.setName("项目管理员");
        agent.setStatus("ONLINE");
        agent.setOnlineVersionId(10L);
        agent.setLatestVersionNo(3);
        when(agentDao.findById(1L)).thenReturn(agent);

        AgentVersionDO version = new AgentVersionDO();
        version.setId(10L);
        version.setRoleName("项目负责人");
        version.setRoleCode("PROJECT_MANAGER");
        version.setBusinessBackground("作为钉钉群里的项目接口人参与沟通。");
        version.setResponsibilities("推动工单流转、任务指派和进度汇报。");
        when(versionDao.findById(10L)).thenReturn(version);

        AgentVO vo = service.get(1L, 100L);

        assertEquals("项目负责人", vo.getRoleName());
        assertEquals("PROJECT_MANAGER", vo.getRoleCode());
        assertEquals("作为钉钉群里的项目接口人参与沟通。", vo.getBusinessBackground());
        assertEquals("推动工单流转、任务指派和进度汇报。", vo.getResponsibilities());
    }

    @Test
    void list_returns_vos() {
        AgentDO a = new AgentDO();
        a.setId(1L);
        a.setName("test");
        a.setStatus("DRAFT");
        a.setLatestVersionNo(1);
        when(agentDao.list(eq(100L), eq("DRAFT"), isNull(), isNull(), eq(0), eq(20))).thenReturn(List.of(a));
        List<AgentVO> vos = service.list(100L, "DRAFT", null, null, 1, 20);
        assertEquals(1, vos.size());
        assertEquals("test", vos.get(0).getName());
    }

    @Test
    void listWithDetails_attachesEffectiveVersionAndHistoryWithoutChangingTheSummaryShape() {
        AgentDO agent = agentRow(1L, "ONLINE", 30L, null);
        when(agentDao.list(eq(100L), isNull(), isNull(), isNull(), eq(0), eq(20))).thenReturn(List.of(agent));
        AgentVersionDO published = versionRow(30L, 2, "APPROVED");
        AgentVersionDO older = versionRow(29L, 1, "APPROVED");
        when(versionDao.findById(30L)).thenReturn(published);
        when(versionDao.listByAgent(1L)).thenReturn(List.of(published, older));

        List<AgentVO> detailed = service.listWithDetails(100L, null, null, null, 1, 20);

        assertEquals(1, detailed.size());
        AgentVO vo = detailed.get(0);
        assertEquals(30L, vo.getEffectiveVersion().getId());
        assertEquals(2, vo.getEffectiveVersion().getVersionNo());
        assertEquals("bg", vo.getEffectiveVersion().getBusinessBackground());
        assertEquals(List.of(2, 1), vo.getVersions().stream().map(v -> v.getVersionNo()).toList());
        assertEquals("APPROVED", vo.getVersions().get(0).getStatus());

        clearInvocations(versionDao);
        List<AgentVO> summary = service.list(100L, null, null, null, 1, 20);
        assertNull(summary.get(0).getEffectiveVersion());
        assertNull(summary.get(0).getVersions());
        verify(versionDao, never()).listByAgent(anyLong());
    }

    @Test
    void listWithDetails_leavesEffectiveVersionNullWhenNoVersionIsResolvable() {
        AgentDO agent = agentRow(2L, "OFFLINE", null, null);
        when(agentDao.list(eq(100L), isNull(), isNull(), isNull(), eq(0), eq(20))).thenReturn(List.of(agent));
        when(versionDao.listApprovedByAgent(2L)).thenReturn(List.of());
        when(versionDao.listByAgent(2L)).thenReturn(List.of());

        List<AgentVO> detailed = service.listWithDetails(100L, null, null, null, 1, 20);

        assertEquals(1, detailed.size());
        assertNull(detailed.get(0).getEffectiveVersion());
        assertTrue(detailed.get(0).getVersions().isEmpty());
    }

    @Test
    void create_sets_standard_kind() {
        doAnswer(inv -> { ((AgentDO) inv.getArgument(0)).setId(1L); return null; })
                .when(agentDao).insert(any());
        doAnswer(inv -> { ((AgentVersionDO) inv.getArgument(0)).setId(2L); return null; })
                .when(versionDao).insert(any());

        CreateAgentRequest req = new CreateAgentRequest();
        req.setName("普通员工");

        service.create(req, 100L, 7L);

        verify(agentDao).insert(argThat((AgentDO a) -> "STANDARD".equals(a.getKind())));
    }

    @Test
    void list_passes_kind_filter_to_dao() {
        AgentDO a = new AgentDO();
        a.setId(9L);
        a.setTenantId(100L);
        a.setKind("PLATFORM");
        when(agentDao.list(eq(100L), isNull(), eq("PLATFORM"), isNull(), eq(0), eq(20))).thenReturn(List.of(a));

        List<AgentVO> vos = service.list(100L, null, "PLATFORM", null, 1, 20);

        assertEquals(1, vos.size());
        assertEquals("PLATFORM", vos.get(0).getKind());
        verify(agentDao).list(eq(100L), isNull(), eq("PLATFORM"), isNull(), eq(0), eq(20));
    }

    @Test
    void list_pushes_squad_filter_to_dao_and_fills_attribution() {
        AgentDO a = new AgentDO();
        a.setId(1L);
        a.setName("test");
        a.setStatus("ONLINE");
        a.setLatestVersionNo(1);
        when(agentDao.list(eq(100L), isNull(), isNull(), eq(List.of(7L)), eq(0), eq(20))).thenReturn(List.of(a));
        SquadAttributionService attribution = mock(SquadAttributionService.class);
        service.setSquadAttributionService(attribution);

        List<AgentVO> vos = service.list(100L, null, null, List.of(7L), 1, 20);

        assertEquals(1, vos.size());
        verify(agentDao).list(eq(100L), isNull(), isNull(), eq(List.of(7L)), eq(0), eq(20));
        verify(attribution).fillAgentSquads(100L, vos);
    }

    @Test
    void list_leaves_squad_fields_null_without_attribution_service() {
        AgentDO a = new AgentDO();
        a.setId(1L);
        a.setName("test");
        a.setStatus("ONLINE");
        a.setLatestVersionNo(1);
        when(agentDao.list(eq(100L), isNull(), isNull(), isNull(), eq(0), eq(20))).thenReturn(List.of(a));

        List<AgentVO> vos = service.list(100L, null, null, null, 1, 20);

        assertNull(vos.get(0).getSquadIds());
        assertNull(vos.get(0).getSquadNames());
    }

    @Test
    void list_returns_card_summary_fields() {
        AgentDO agent = new AgentDO();
        agent.setId(1L);
        agent.setTenantId(100L);
        agent.setName("前端Alpha");
        agent.setStatus("ONLINE");
        agent.setOnlineVersionId(10L);
        agent.setLatestVersionNo(3);
        when(agentDao.list(eq(100L), isNull(), isNull(), isNull(), eq(0), eq(20))).thenReturn(List.of(agent));

        AgentVersionDO version = new AgentVersionDO();
        version.setId(10L);
        version.setRoleName("前端开发工程师");
        version.setRoleCode("FRONTEND_DEV");
        when(versionDao.findById(10L)).thenReturn(version);

        AgentRepoPermDO repoPerm = new AgentRepoPermDO();
        repoPerm.setRepoId(1000L);
        when(repoPermDao.listByVersion(10L)).thenReturn(List.of(repoPerm));
        AgentSkillDO skill = new AgentSkillDO();
        skill.setSkillId(2000L);
        when(skillDao.listByVersion(10L)).thenReturn(List.of(skill));
        AgentMemoryRefDO memoryRef = new AgentMemoryRefDO();
        memoryRef.setMemoryId(3000L);
        when(memoryRefDao.listByVersion(10L)).thenReturn(List.of(memoryRef));

        ExecutorDO onlineExecutor = new ExecutorDO();
        onlineExecutor.setId(91L);
        onlineExecutor.setAgentId(1L);
        ExecutorDO offlineExecutor = new ExecutorDO();
        offlineExecutor.setId(92L);
        offlineExecutor.setAgentId(1L);
        when(executorDao.listByAgentIds(100L, List.of(1L))).thenReturn(List.of(onlineExecutor, offlineExecutor));
        when(executorRegistry.isOnline(91L)).thenReturn(true);
        when(executorRegistry.isOnline(92L)).thenReturn(false);

        List<AgentVO> vos = service.list(100L, null, null, null, 1, 20);

        assertEquals(1, vos.size());
        AgentVO vo = vos.get(0);
        assertEquals("前端开发工程师", vo.getRoleName());
        assertEquals("FRONTEND_DEV", vo.getRoleCode());
        assertEquals(1, vo.getRepoPermCount());
        assertEquals(1, vo.getSkillCount());
        assertEquals(1, vo.getMemoryCount());
        assertEquals(2, vo.getExecutorTotalCount());
        assertEquals(1, vo.getExecutorOnlineCount());
    }

    @Test
    void list_excludesManagedOnlineExecutorWhenRuntimeCannotDispatch() {
        AgentDO agent = new AgentDO();
        agent.setId(1L);
        agent.setTenantId(100L);
        agent.setName("Alpha");
        agent.setStatus("ONLINE");
        agent.setLatestVersionNo(1);
        when(agentDao.list(eq(100L), isNull(), isNull(), isNull(), eq(0), eq(20))).thenReturn(List.of(agent));

        ExecutorDO pausedManaged = new ExecutorDO();
        pausedManaged.setId(91L);
        pausedManaged.setAgentId(1L);
        pausedManaged.setManagementMode("managed");
        pausedManaged.setRuntimeInstanceId(11L);
        ExecutorDO unlistedManaged = new ExecutorDO();
        unlistedManaged.setId(93L);
        unlistedManaged.setAgentId(1L);
        unlistedManaged.setManagementMode("managed");
        unlistedManaged.setRuntimeInstanceId(12L);
        ExecutorDO legacy = new ExecutorDO();
        legacy.setId(92L);
        legacy.setAgentId(1L);
        ExecutorDO noId = new ExecutorDO();
        noId.setAgentId(1L);
        when(executorDao.listByAgentIds(100L, List.of(1L)))
                .thenReturn(Arrays.asList(pausedManaged, unlistedManaged, legacy, noId));
        when(executorRegistry.isOnline(91L)).thenReturn(true);
        when(executorRegistry.isOnline(92L)).thenReturn(true);
        when(executorRegistry.isOnline(93L)).thenReturn(true);

        ManagedExecutorAvailability availability = mock(ManagedExecutorAvailability.class);
        service.setManagedAvailability(availability);
        when(availability.evaluate(eq(100L), anyCollection())).thenReturn(Map.of(
                91L, new ManagedExecutorAvailability.Availability(false,
                        ManagedExecutorAvailability.REASON_RUNTIME_MANAGER_OFFLINE, false, "DEGRADED", "CLOSED")));

        AgentVO paused = service.list(100L, null, null, null, 1, 20).get(0);
        assertEquals(4, paused.getExecutorTotalCount());
        assertEquals(1, paused.getExecutorOnlineCount());

        when(availability.evaluate(eq(100L), anyCollection())).thenReturn(Map.of(
                91L, new ManagedExecutorAvailability.Availability(true, null, true, "READY", "OPEN")));
        AgentVO recovered = service.list(100L, null, null, null, 1, 20).get(0);
        assertEquals(2, recovered.getExecutorOnlineCount());
    }

    @Test
    void get_excludesManagedOnlineExecutorWhenRuntimeCannotDispatchAndRecovers() {
        when(agentDao.findById(1L)).thenReturn(agentRow(1L, "ONLINE", null, null));
        ExecutorDO managed = new ExecutorDO();
        managed.setId(91L);
        managed.setAgentId(1L);
        managed.setManagementMode("managed");
        managed.setRuntimeInstanceId(11L);
        ExecutorDO legacy = new ExecutorDO();
        legacy.setId(92L);
        legacy.setAgentId(1L);
        when(executorDao.listByAgent(100L, 1L)).thenReturn(List.of(managed, legacy));
        when(executorRegistry.isOnline(91L)).thenReturn(true);
        when(executorRegistry.isOnline(92L)).thenReturn(true);

        ManagedExecutorAvailability availability = mock(ManagedExecutorAvailability.class);
        service.setManagedAvailability(availability);
        when(availability.evaluate(eq(100L), anyCollection())).thenReturn(Map.of(
                91L, new ManagedExecutorAvailability.Availability(false,
                        ManagedExecutorAvailability.REASON_RUNTIME_MANAGER_OFFLINE, false, "DEGRADED", "CLOSED")));

        AgentVO paused = service.get(1L, 100L);
        assertEquals(2, paused.getExecutorTotalCount());
        assertEquals(1, paused.getExecutorOnlineCount());

        when(availability.evaluate(eq(100L), anyCollection())).thenReturn(Map.of(
                91L, new ManagedExecutorAvailability.Availability(true, null, true, "READY", "OPEN")));
        AgentVO recovered = service.get(1L, 100L);
        assertEquals(2, recovered.getExecutorOnlineCount());
    }

    @Test
    void get_withNullExecutorListYieldsZeroOnlineCount() {
        when(agentDao.findById(1L)).thenReturn(agentRow(1L, "ONLINE", null, null));
        when(executorDao.listByAgent(100L, 1L)).thenReturn(null);

        AgentVO vo = service.get(1L, 100L);

        assertEquals(0, vo.getExecutorTotalCount());
        assertEquals(0, vo.getExecutorOnlineCount());
    }

    @Test
    void list_skipsInvalidExecutorRowsWhenCounting() {
        AgentDO agent = agentRow(1L, "ONLINE", null, null);
        when(agentDao.list(eq(100L), isNull(), isNull(), isNull(), eq(0), eq(20))).thenReturn(List.of(agent));
        ExecutorDO orphan = new ExecutorDO();
        orphan.setId(93L);
        ExecutorDO legacy = new ExecutorDO();
        legacy.setId(92L);
        legacy.setAgentId(1L);
        when(executorDao.listByAgentIds(100L, List.of(1L))).thenReturn(Arrays.asList(null, orphan, legacy));
        when(executorRegistry.isOnline(92L)).thenReturn(true);
        when(executorRegistry.isOnline(93L)).thenReturn(true);

        AgentVO vo = service.list(100L, null, null, null, 1, 20).get(0);

        assertEquals(1, vo.getExecutorTotalCount());
        assertEquals(1, vo.getExecutorOnlineCount());
    }

    @Test
    void getVersion_includes_config_relations() {
        when(agentDao.findById(1L)).thenReturn(agentRow(1L, "DRAFT", null, 10L));
        AgentVersionDO version = new AgentVersionDO();
        version.setId(10L);
        version.setTenantId(100L);
        version.setAgentId(1L);
        version.setVersionNo(1);
        version.setStatus("DRAFT");
        when(versionDao.findByAgentAndNo(1L, 1)).thenReturn(version);

        AgentRepoPermDO repoPerm = new AgentRepoPermDO();
        repoPerm.setRepoId(11L);
        repoPerm.setPermLevel("WRITE");
        repoPerm.setAllowedBranchPatterns("[\"develop\",\"release/*\"]");
        when(repoPermDao.listByVersion(10L)).thenReturn(List.of(repoPerm));

        AgentSkillDO skill = new AgentSkillDO();
        skill.setSkillId(22L);
        when(skillDao.listByVersion(10L)).thenReturn(List.of(skill));

        AgentMemoryRefDO memoryRef = new AgentMemoryRefDO();
        memoryRef.setMemoryId(33L);
        memoryRef.setSource("ORG");
        when(memoryRefDao.listByVersion(10L)).thenReturn(List.of(memoryRef));

        AgentVersionVO vo = service.getVersion(1L, 1, 100L);

        assertEquals(11L, vo.getRepoPerms().get(0).getRepoId());
        assertEquals("WRITE", vo.getRepoPerms().get(0).getPermLevel());
        assertEquals(List.of("develop", "release/*"), vo.getRepoPerms().get(0).getAllowedBranchPatterns());
        // 展示名依赖缺失时保持 null，前端回退为 id
        assertNull(vo.getRepoPerms().get(0).getRepoName());
        assertEquals(22L, vo.getSkills().get(0).getSkillId());
        assertEquals(33L, vo.getMemoryRefs().get(0).getMemoryId());
        assertEquals("ORG", vo.getMemoryRefs().get(0).getSource());
    }

    @Test
    void getVersion_resolves_capability_names_for_bound_skills() {
        when(agentDao.findById(1L)).thenReturn(agentRow(1L, "DRAFT", null, 10L));
        when(versionDao.findByAgentAndNo(1L, 1)).thenReturn(versionRow(10L, 1, "DRAFT"));

        AgentSkillDO bound = new AgentSkillDO();
        bound.setSkillId(22L);
        when(skillDao.listByVersion(10L)).thenReturn(List.of(bound));

        SkillDO capability = new SkillDO();
        capability.setId(22L);
        capability.setTenantId(100L);
        capability.setName("代码评审");
        when(capabilityDao.findById(22L)).thenReturn(capability);

        AgentVersionVO vo = serviceWithCapabilities().getVersion(1L, 1, 100L);

        assertEquals(22L, vo.getSkills().get(0).getSkillId());
        assertEquals("代码评审", vo.getSkills().get(0).getSkillName());
    }

    @Test
    void getVersion_falls_back_to_id_when_capability_name_is_unresolvable() {
        when(agentDao.findById(1L)).thenReturn(agentRow(1L, "DRAFT", null, 10L));
        when(versionDao.findByAgentAndNo(1L, 1)).thenReturn(versionRow(10L, 1, "DRAFT"));

        AgentSkillDO deleted = new AgentSkillDO();
        deleted.setSkillId(22L);
        AgentSkillDO blankTenant = new AgentSkillDO();
        blankTenant.setSkillId(23L);
        AgentSkillDO foreignTenant = new AgentSkillDO();
        foreignTenant.setSkillId(24L);
        when(skillDao.listByVersion(10L)).thenReturn(List.of(deleted, blankTenant, foreignTenant));

        SkillDO withoutTenant = new SkillDO();
        withoutTenant.setId(23L);
        withoutTenant.setName("无租户能力");
        when(capabilityDao.findById(23L)).thenReturn(withoutTenant);
        SkillDO otherTenant = new SkillDO();
        otherTenant.setId(24L);
        otherTenant.setTenantId(200L);
        otherTenant.setName("其他租户能力");
        when(capabilityDao.findById(24L)).thenReturn(otherTenant);

        AgentVersionVO vo = serviceWithCapabilities().getVersion(1L, 1, 100L);

        // 能力行已删除(findById 返回 null)、无租户、跨租户时都只保留 id，由前端回退展示
        assertEquals(22L, vo.getSkills().get(0).getSkillId());
        assertNull(vo.getSkills().get(0).getSkillName());
        assertNull(vo.getSkills().get(1).getSkillName());
        assertNull(vo.getSkills().get(2).getSkillName());
    }

    @Test
    void getVersion_keeps_capability_names_null_without_the_capability_dependency() {
        when(agentDao.findById(1L)).thenReturn(agentRow(1L, "DRAFT", null, 10L));
        when(versionDao.findByAgentAndNo(1L, 1)).thenReturn(versionRow(10L, 1, "DRAFT"));

        AgentSkillDO bound = new AgentSkillDO();
        bound.setSkillId(22L);
        when(skillDao.listByVersion(10L)).thenReturn(List.of(bound));

        AgentVersionVO vo = service.getVersion(1L, 1, 100L);

        assertEquals(22L, vo.getSkills().get(0).getSkillId());
        assertNull(vo.getSkills().get(0).getSkillName());
        verify(capabilityDao, never()).findById(anyLong());
    }

    @Test
    void getVersion_resolves_repository_names_for_bound_repo_perms() {
        when(agentDao.findById(1L)).thenReturn(agentRow(1L, "DRAFT", null, 10L));
        when(versionDao.findByAgentAndNo(1L, 1)).thenReturn(versionRow(10L, 1, "DRAFT"));

        AgentRepoPermDO bound = new AgentRepoPermDO();
        bound.setRepoId(30L);
        bound.setPermLevel("WRITE");
        when(repoPermDao.listByVersion(10L)).thenReturn(List.of(bound));

        RepoDO repo = new RepoDO();
        repo.setId(30L);
        repo.setTenantId(100L);
        repo.setName("frontend-app");
        when(repoDao.findById(30L)).thenReturn(repo);

        AgentVersionVO vo = serviceWithRepositories().getVersion(1L, 1, 100L);

        assertEquals(30L, vo.getRepoPerms().get(0).getRepoId());
        assertEquals("frontend-app", vo.getRepoPerms().get(0).getRepoName());
    }

    @Test
    void getVersion_falls_back_to_id_when_repo_name_is_unresolvable() {
        when(agentDao.findById(1L)).thenReturn(agentRow(1L, "DRAFT", null, 10L));
        when(versionDao.findByAgentAndNo(1L, 1)).thenReturn(versionRow(10L, 1, "DRAFT"));

        AgentRepoPermDO deleted = new AgentRepoPermDO();
        deleted.setRepoId(30L);
        AgentRepoPermDO blankTenant = new AgentRepoPermDO();
        blankTenant.setRepoId(31L);
        AgentRepoPermDO foreignTenant = new AgentRepoPermDO();
        foreignTenant.setRepoId(32L);
        when(repoPermDao.listByVersion(10L)).thenReturn(List.of(deleted, blankTenant, foreignTenant));

        RepoDO withoutTenant = new RepoDO();
        withoutTenant.setId(31L);
        withoutTenant.setName("无租户仓库");
        when(repoDao.findById(31L)).thenReturn(withoutTenant);
        RepoDO otherTenant = new RepoDO();
        otherTenant.setId(32L);
        otherTenant.setTenantId(200L);
        otherTenant.setName("其他租户仓库");
        when(repoDao.findById(32L)).thenReturn(otherTenant);

        AgentVersionVO vo = serviceWithRepositories().getVersion(1L, 1, 100L);

        // 仓库行已删除(findById 返回 null)、无租户、跨租户时都只保留 id，由前端回退展示
        assertEquals(30L, vo.getRepoPerms().get(0).getRepoId());
        assertNull(vo.getRepoPerms().get(0).getRepoName());
        assertNull(vo.getRepoPerms().get(1).getRepoName());
        assertNull(vo.getRepoPerms().get(2).getRepoName());
    }

    @Test
    void getVersion_keeps_repository_names_null_without_the_repo_dependency() {
        when(agentDao.findById(1L)).thenReturn(agentRow(1L, "DRAFT", null, 10L));
        when(versionDao.findByAgentAndNo(1L, 1)).thenReturn(versionRow(10L, 1, "DRAFT"));

        AgentRepoPermDO bound = new AgentRepoPermDO();
        bound.setRepoId(30L);
        when(repoPermDao.listByVersion(10L)).thenReturn(List.of(bound));

        AgentVersionVO vo = service.getVersion(1L, 1, 100L);

        assertEquals(30L, vo.getRepoPerms().get(0).getRepoId());
        assertNull(vo.getRepoPerms().get(0).getRepoName());
        verify(repoDao, never()).findById(anyLong());
    }

    @Test
    void getVersion_rejects_agent_from_another_tenant() {
        AgentDO agent = new AgentDO();
        agent.setId(1L);
        agent.setTenantId(200L);
        when(agentDao.findById(1L)).thenReturn(agent);

        BizException ex = assertThrows(BizException.class,
                () -> service.getVersion(1L, 1, 100L));

        assertEquals("14001", ex.getCode());
        verify(versionDao, never()).findByAgentAndNo(anyLong(), anyInt());
    }

    @Test
    void editConfig_rejects_agent_from_another_tenant() {
        AgentDO agent = new AgentDO();
        agent.setId(1L);
        agent.setTenantId(200L);
        when(agentDao.findById(1L)).thenReturn(agent);

        BizException ex = assertThrows(BizException.class,
                () -> service.editConfig(1L, new UpdateConfigRequest(), 100L, 7L));

        assertEquals("14001", ex.getCode());
        verify(versionDao, never()).updateConfig(anyLong(), anyLong(), any(), any(), any(), any(), any(), any(),
                anyInt(), anyLong());
    }

    @Test
    void listMemoryRefs_uses_online_version_when_present() {
        AgentDO agent = new AgentDO();
        agent.setId(1L);
        agent.setOnlineVersionId(50L);
        agent.setEditingVersionId(60L);
        when(agentDao.findById(1L)).thenReturn(agent);
        AgentMemoryRefDO r = new AgentMemoryRefDO();
        r.setMemoryId(900L);
        r.setSource("DIRECT");
        when(memoryRefDao.listByVersion(50L)).thenReturn(java.util.List.of(r));

        var refs = service.listMemoryRefs(1L);

        assertEquals(1, refs.size());
        assertEquals(900L, refs.get(0).getMemoryId());
        assertEquals("DIRECT", refs.get(0).getSource());
        verify(memoryRefDao).listByVersion(50L);
    }

    @Test
    void listMemoryRefs_falls_back_to_editing_version() {
        AgentDO agent = new AgentDO();
        agent.setId(2L);
        agent.setOnlineVersionId(null);
        agent.setEditingVersionId(60L);
        when(agentDao.findById(2L)).thenReturn(agent);
        when(memoryRefDao.listByVersion(60L)).thenReturn(java.util.List.of());

        var refs = service.listMemoryRefs(2L);

        assertTrue(refs.isEmpty());
        verify(memoryRefDao).listByVersion(60L);
    }

    @Test
    void listMemoryRefs_empty_when_no_version() {
        AgentDO agent = new AgentDO();
        agent.setId(3L);
        when(agentDao.findById(3L)).thenReturn(agent);

        assertTrue(service.listMemoryRefs(3L).isEmpty());
        verify(memoryRefDao, never()).listByVersion(any());
    }

    @Test
    void listMemoryRefs_agent_not_found_throws() {
        when(agentDao.findById(9L)).thenReturn(null);
        BizException ex = assertThrows(BizException.class, () -> service.listMemoryRefs(9L));
        assertEquals("14001", ex.getCode());
    }

    @Test
    void delete_cascades_versions_and_soft_deletes_agent() {
        AgentDO agent = new AgentDO();
        agent.setId(1L);
        agent.setTenantId(100L);
        agent.setStatus("DRAFT");
        agent.setVersion(2);
        when(agentDao.findById(1L)).thenReturn(agent);

        AgentVersionDO v1 = new AgentVersionDO();
        v1.setId(10L);
        AgentVersionDO v2 = new AgentVersionDO();
        v2.setId(11L);
        when(versionDao.listByAgent(1L)).thenReturn(List.of(v1, v2));
        when(agentDao.softDelete(1L, 100L, 2, 7L)).thenReturn(1);

        service.delete(1L, 100L, 7L);

        verify(skillDao).deleteByVersion(10L);
        verify(skillDao).deleteByVersion(11L);
        verify(repoPermDao).deleteByVersion(10L);
        verify(repoPermDao).deleteByVersion(11L);
        verify(memoryRefDao).deleteByVersion(10L);
        verify(memoryRefDao).deleteByVersion(11L);
        verify(versionDao).softDeleteByAgent(1L, 100L, 7L);
        verify(agentDao).softDelete(1L, 100L, 2, 7L);
    }

    @Test
    void delete_online_agent_throws_and_does_not_mutate() {
        AgentDO agent = new AgentDO();
        agent.setId(1L);
        agent.setTenantId(100L);
        agent.setStatus("ONLINE");
        agent.setVersion(2);
        when(agentDao.findById(1L)).thenReturn(agent);

        BizException ex = assertThrows(BizException.class, () -> service.delete(1L, 100L, 7L));
        assertEquals("14009", ex.getCode());

        verify(versionDao, never()).softDeleteByAgent(anyLong(), anyLong(), anyLong());
        verify(agentDao, never()).softDelete(anyLong(), anyLong(), any(), anyLong());
        verify(skillDao, never()).deleteByVersion(anyLong());
    }

    @Test
    void delete_not_found_throws() {
        when(agentDao.findById(9L)).thenReturn(null);
        BizException ex = assertThrows(BizException.class, () -> service.delete(9L, 100L, 7L));
        assertEquals("14001", ex.getCode());
    }

    @Test
    void delete_tenant_mismatch_throws() {
        AgentDO agent = new AgentDO();
        agent.setId(1L);
        agent.setTenantId(999L);
        agent.setStatus("DRAFT");
        agent.setVersion(2);
        when(agentDao.findById(1L)).thenReturn(agent);

        BizException ex = assertThrows(BizException.class, () -> service.delete(1L, 100L, 7L));
        assertEquals("14001", ex.getCode());
        verify(agentDao, never()).softDelete(anyLong(), anyLong(), any(), anyLong());
    }

    @Test
    void delete_version_conflict_throws() {
        AgentDO agent = new AgentDO();
        agent.setId(1L);
        agent.setTenantId(100L);
        agent.setStatus("PENDING_REVIEW");
        agent.setVersion(2);
        when(agentDao.findById(1L)).thenReturn(agent);
        when(versionDao.listByAgent(1L)).thenReturn(List.of());
        when(agentDao.softDelete(1L, 100L, 2, 7L)).thenReturn(0);

        BizException ex = assertThrows(BizException.class, () -> service.delete(1L, 100L, 7L));
        assertEquals("14003", ex.getCode());
    }

    @Test
    void delete_clears_squad_memberships_after_soft_deleting_the_agent() {
        AgentDO agent = new AgentDO();
        agent.setId(1L);
        agent.setTenantId(100L);
        agent.setStatus("DRAFT");
        agent.setVersion(2);
        when(agentDao.findById(1L)).thenReturn(agent);
        when(versionDao.listByAgent(1L)).thenReturn(List.of());
        when(agentDao.softDelete(1L, 100L, 2, 7L)).thenReturn(1);

        serviceWithSquadMembers().delete(1L, 100L, 7L);

        InOrder order = inOrder(agentDao, squadMemberDao);
        order.verify(agentDao).softDelete(1L, 100L, 2, 7L);
        // 清理范围限定在调用方租户内，其他工作空间的同名关联不受影响。
        order.verify(squadMemberDao).deleteByAgent(1L, 100L);
    }

    @Test
    void delete_version_conflict_leaves_squad_memberships_untouched() {
        AgentDO agent = new AgentDO();
        agent.setId(1L);
        agent.setTenantId(100L);
        agent.setStatus("PENDING_REVIEW");
        agent.setVersion(2);
        when(agentDao.findById(1L)).thenReturn(agent);
        when(versionDao.listByAgent(1L)).thenReturn(List.of());
        when(agentDao.softDelete(1L, 100L, 2, 7L)).thenReturn(0);

        AgentService withMembers = serviceWithSquadMembers();
        BizException ex = assertThrows(BizException.class, () -> withMembers.delete(1L, 100L, 7L));

        assertEquals("14003", ex.getCode());
        verify(squadMemberDao, never()).deleteByAgent(anyLong(), anyLong());
    }

    @Test
    void countPendingReviews_delegates_to_dao() {
        when(agentDao.countByStatus(100L, "PENDING_REVIEW")).thenReturn(3);
        assertEquals(3, service.countPendingReviews(100L));
        verify(agentDao).countByStatus(100L, "PENDING_REVIEW");
    }

    @Test
    void updateAgent_updates_name_only() {
        AgentDO agent = new AgentDO();
        agent.setId(1L);
        agent.setTenantId(100L);
        agent.setName("旧名称");
        agent.setStatus("DRAFT");
        agent.setEditingVersionId(10L);
        agent.setVersion(2);
        when(agentDao.findById(1L)).thenReturn(agent);

        AgentDO updated = new AgentDO();
        updated.setId(1L);
        updated.setTenantId(100L);
        updated.setName("新名称");
        updated.setStatus("DRAFT");
        updated.setEditingVersionId(10L);
        updated.setVersion(3);
        when(agentDao.findById(1L)).thenReturn(agent).thenReturn(updated).thenReturn(updated);
        when(agentDao.updateName(1L, 100L, "新名称", 2, 7L)).thenReturn(1);

        UpdateAgentRequest req = new UpdateAgentRequest();
        req.setId(1L);
        req.setName("新名称");

        AgentVO vo = service.updateAgent(req, 100L, 7L);

        assertEquals("新名称", vo.getName());
        verify(agentDao).updateName(1L, 100L, "新名称", 2, 7L);
        verify(versionDao, never()).updateConfig(anyLong(), anyLong(), any(), any(), any(), any(), any(), any(), any(), anyLong());
    }

    @Test
    void updateAgent_updates_version_fields_only() {
        AgentDO agent = new AgentDO();
        agent.setId(1L);
        agent.setTenantId(100L);
        agent.setName("worker");
        agent.setStatus("DRAFT");
        agent.setEditingVersionId(10L);
        agent.setVersion(2);
        when(agentDao.findById(1L)).thenReturn(agent);

        AgentVersionDO draft = new AgentVersionDO();
        draft.setId(10L);
        draft.setTenantId(100L);
        draft.setAgentId(1L);
        draft.setStatus("DRAFT");
        draft.setRoleName("old-role");
        draft.setRoleCode("OLD");
        draft.setBusinessBackground("old-bg");
        draft.setResponsibilities("old-resp");
        draft.setVersion(0);
        when(versionDao.findById(10L)).thenReturn(draft);
        when(versionDao.updateConfig(eq(10L), eq(100L), any(), eq("NEW_ROLE"), eq("old-bg"), eq("old-resp"),
                any(), any(), eq(0), eq(7L))).thenReturn(1);

        UpdateAgentRequest req = new UpdateAgentRequest();
        req.setId(1L);
        req.setRoleCode("NEW_ROLE");

        AgentVO vo = service.updateAgent(req, 100L, 7L);

        verify(versionDao).updateConfig(eq(10L), eq(100L), eq("old-role"), eq("NEW_ROLE"),
                eq("old-bg"), eq("old-resp"), any(), any(), eq(0), eq(7L));
        verify(agentDao, never()).updateName(anyLong(), anyLong(), any(), any(), anyLong());
    }

    @Test
    void updateAgent_no_op_returns_current_data() {
        AgentDO agent = new AgentDO();
        agent.setId(1L);
        agent.setTenantId(100L);
        agent.setName("worker");
        agent.setStatus("DRAFT");
        agent.setEditingVersionId(10L);
        agent.setVersion(2);
        when(agentDao.findById(1L)).thenReturn(agent);

        UpdateAgentRequest req = new UpdateAgentRequest();
        req.setId(1L);

        AgentVO vo = service.updateAgent(req, 100L, 7L);

        assertEquals("worker", vo.getName());
        verify(agentDao, never()).updateName(anyLong(), anyLong(), any(), any(), anyLong());
        verify(versionDao, never()).updateConfig(anyLong(), anyLong(), any(), any(), any(), any(), any(), any(), any(), anyLong());
    }

    @Test
    void updateAgent_not_found_throws() {
        when(agentDao.findById(99L)).thenReturn(null);
        UpdateAgentRequest req = new UpdateAgentRequest();
        req.setId(99L);
        req.setName("new");
        BizException ex = assertThrows(BizException.class, () -> service.updateAgent(req, 100L, 7L));
        assertEquals("14001", ex.getCode());
    }

    @Test
    void updateAgent_tenant_mismatch_throws() {
        AgentDO agent = new AgentDO();
        agent.setId(1L);
        agent.setTenantId(999L);
        agent.setVersion(2);
        when(agentDao.findById(1L)).thenReturn(agent);

        UpdateAgentRequest req = new UpdateAgentRequest();
        req.setId(1L);
        req.setName("new");
        BizException ex = assertThrows(BizException.class, () -> service.updateAgent(req, 100L, 7L));
        assertEquals("14001", ex.getCode());
        verify(agentDao, never()).updateName(anyLong(), anyLong(), any(), any(), anyLong());
    }

    @Test
    void updateAgent_blank_name_throws() {
        AgentDO agent = new AgentDO();
        agent.setId(1L);
        agent.setTenantId(100L);
        agent.setName("worker");
        agent.setVersion(2);
        when(agentDao.findById(1L)).thenReturn(agent);

        UpdateAgentRequest req = new UpdateAgentRequest();
        req.setId(1L);
        req.setName("  ");
        BizException ex = assertThrows(BizException.class, () -> service.updateAgent(req, 100L, 7L));
        assertEquals("14008", ex.getCode());
        verify(agentDao, never()).updateName(anyLong(), anyLong(), any(), any(), anyLong());
    }

    @Test
    void updateAgent_name_conflict_throws() {
        AgentDO agent = new AgentDO();
        agent.setId(1L);
        agent.setTenantId(100L);
        agent.setName("worker");
        agent.setVersion(2);
        when(agentDao.findById(1L)).thenReturn(agent);
        when(agentDao.updateName(1L, 100L, "new", 2, 7L)).thenReturn(0);

        UpdateAgentRequest req = new UpdateAgentRequest();
        req.setId(1L);
        req.setName("new");
        BizException ex = assertThrows(BizException.class, () -> service.updateAgent(req, 100L, 7L));
        assertEquals("14003", ex.getCode());
    }

    @Test
    void updateAgent_presence_mode_keeps_omitted_fields_and_clears_explicit_null() {
        AgentDO agent = new AgentDO();
        agent.setId(1L);
        agent.setTenantId(100L);
        agent.setName("worker");
        agent.setStatus("DRAFT");
        agent.setEditingVersionId(10L);
        agent.setVersion(2);
        when(agentDao.findById(1L)).thenReturn(agent);

        AgentVersionDO draft = new AgentVersionDO();
        draft.setId(10L);
        draft.setTenantId(100L);
        draft.setAgentId(1L);
        draft.setStatus("DRAFT");
        draft.setRoleName("old-role");
        draft.setRoleCode("OLD");
        draft.setBusinessBackground("old-bg");
        draft.setResponsibilities("old-resp");
        draft.setSdlcId(5L);
        draft.setVersion(0);
        when(versionDao.findById(10L)).thenReturn(draft);
        when(versionDao.updateConfig(anyLong(), anyLong(), any(), any(), any(), any(), any(), any(), any(), anyLong()))
                .thenReturn(1);

        UpdateAgentRequest req = new UpdateAgentRequest();
        req.setId(1L);
        req.setRoleCode("NEW_ROLE");
        req.setBusinessBackground(null);
        req.setProvidedFields(java.util.Set.of("roleCode", "businessBackground"));

        service.updateAgent(req, 100L, 7L);

        verify(versionDao).updateConfig(eq(10L), eq(100L), eq("old-role"), eq("NEW_ROLE"),
                isNull(), eq("old-resp"), eq(5L), any(), eq(0), eq(7L));
    }

    @Test
    void editConfig_presence_mode_keeps_omitted_fields_and_clears_explicit_null() {
        AgentDO agent = new AgentDO();
        agent.setId(1L);
        agent.setTenantId(100L);
        agent.setName("worker");
        agent.setStatus("DRAFT");
        agent.setEditingVersionId(10L);
        when(agentDao.findById(1L)).thenReturn(agent);

        AgentVersionDO draft = new AgentVersionDO();
        draft.setId(10L);
        draft.setTenantId(100L);
        draft.setAgentId(1L);
        draft.setStatus("DRAFT");
        draft.setRoleName("old-role");
        draft.setRoleCode("OLD");
        draft.setBusinessBackground("old-bg");
        draft.setResponsibilities("old-resp");
        draft.setSdlcId(5L);
        draft.setIdentityJson("{\"evolutionMode\":\"MANUAL\"}");
        draft.setVersion(0);
        when(versionDao.findById(10L)).thenReturn(draft);
        when(versionDao.updateConfig(anyLong(), anyLong(), any(), any(), any(), any(), any(), any(), any(), anyLong()))
                .thenReturn(1);

        UpdateConfigRequest req = new UpdateConfigRequest();
        req.setResponsibilities("new-resp");
        req.setSdlcId(null);
        req.setProvidedFields(java.util.Set.of("responsibilities", "sdlcId"));

        service.editConfig(1L, req, 100L, 7L);

        verify(versionDao).updateConfig(eq(10L), eq(100L), eq("old-role"), eq("OLD"),
                eq("old-bg"), eq("new-resp"), isNull(),
                eq("{\"evolutionMode\":\"MANUAL\"}"), eq(0), eq(7L));
    }

    @Test
    void editConfig_legacy_mode_without_provided_fields_still_replaces_with_null() {
        AgentDO agent = new AgentDO();
        agent.setId(1L);
        agent.setTenantId(100L);
        agent.setName("worker");
        agent.setStatus("DRAFT");
        agent.setEditingVersionId(10L);
        when(agentDao.findById(1L)).thenReturn(agent);

        AgentVersionDO draft = new AgentVersionDO();
        draft.setId(10L);
        draft.setTenantId(100L);
        draft.setAgentId(1L);
        draft.setStatus("DRAFT");
        draft.setRoleName("old-role");
        draft.setRoleCode("OLD");
        draft.setSdlcId(5L);
        draft.setVersion(0);
        when(versionDao.findById(10L)).thenReturn(draft);
        when(versionDao.updateConfig(anyLong(), anyLong(), any(), any(), any(), any(), any(), any(), any(), anyLong()))
                .thenReturn(1);

        UpdateConfigRequest req = new UpdateConfigRequest();
        req.setRoleName("new-role");

        service.editConfig(1L, req, 100L, 7L);

        verify(versionDao).updateConfig(eq(10L), eq(100L), eq("new-role"), isNull(),
                isNull(), isNull(), isNull(), isNull(), eq(0), eq(7L));
    }

    @Test
    void get_exposes_sdlc_and_evolution_mode_of_the_published_version() {
        when(agentDao.findById(1L)).thenReturn(agentRow(1L, "ONLINE", 50L, null));
        AgentVersionDO online = versionRow(50L, 1, "APPROVED");
        online.setSdlcId(9L);
        online.setIdentityJson("{\"evolutionMode\":\"AUTO_PROPOSAL\"}");
        when(versionDao.findById(50L)).thenReturn(online);

        AgentVO vo = service.get(1L, 100L);

        assertEquals("coder", vo.getRoleName());
        assertEquals("DEV", vo.getRoleCode());
        assertEquals(Long.valueOf(9L), vo.getSdlcId());
        assertEquals("AUTO_PROPOSAL", vo.getEvolutionMode());
        assertFalse(vo.isHasDraft());
        assertNull(vo.getDraftVersionNo());
    }

    @Test
    void get_defaults_evolution_mode_to_assisted_when_identity_json_is_absent() {
        when(agentDao.findById(1L)).thenReturn(agentRow(1L, "ONLINE", 50L, null));
        when(versionDao.findById(50L)).thenReturn(versionRow(50L, 1, "APPROVED"));

        assertEquals("ASSISTED", service.get(1L, 100L).getEvolutionMode());
    }

    @Test
    void get_marks_unpublished_draft_without_mixing_it_into_published_values() {
        when(agentDao.findById(1L)).thenReturn(agentRow(1L, "ONLINE", 50L, 60L));
        AgentVersionDO online = versionRow(50L, 1, "APPROVED");
        online.setRoleName("published-role");
        AgentVersionDO draft = versionRow(60L, 2, "DRAFT");
        draft.setRoleName("draft-role");
        when(versionDao.findById(50L)).thenReturn(online);
        when(versionDao.findById(60L)).thenReturn(draft);

        AgentVO vo = service.get(1L, 100L);

        assertEquals("published-role", vo.getRoleName());
        assertTrue(vo.isHasDraft());
        assertEquals(Integer.valueOf(2), vo.getDraftVersionNo());
    }

    @Test
    void offline_keeps_displaying_the_version_that_online_will_restore() {
        when(agentDao.findById(1L)).thenReturn(agentRow(1L, "ONLINE", 50L, null),
                agentRow(1L, "OFFLINE", null, null));
        AgentVersionDO approved = versionRow(50L, 1, "APPROVED");
        approved.setSdlcId(9L);
        when(versionDao.findById(50L)).thenReturn(approved);
        when(versionDao.listApprovedByAgent(1L)).thenReturn(List.of(approved));
        when(agentDao.updateStatus(eq(1L), eq(100L), eq("OFFLINE"),
                isNull(), isNull(), eq(1), eq(0), eq(7L))).thenReturn(1);

        AgentVO vo = service.offline(1L, 100L, 7L);

        assertEquals("OFFLINE", vo.getStatus());
        assertEquals("coder", vo.getRoleName());
        assertEquals(Long.valueOf(9L), vo.getSdlcId());
    }

    @Test
    void online_restores_the_same_displayed_values_after_offline() {
        when(agentDao.findById(1L)).thenReturn(agentRow(1L, "OFFLINE", null, null),
                agentRow(1L, "ONLINE", 50L, null));
        AgentVersionDO approved = versionRow(50L, 1, "APPROVED");
        approved.setSdlcId(9L);
        approved.setIdentityJson("{\"evolutionMode\":\"MANUAL\"}");
        when(versionDao.findById(50L)).thenReturn(approved);
        when(versionDao.listApprovedByAgent(1L)).thenReturn(List.of(approved));
        when(agentDao.updateStatus(eq(1L), eq(100L), eq("ONLINE"),
                eq(50L), isNull(), eq(1), eq(0), eq(7L))).thenReturn(1);

        AgentVO vo = service.online(1L, 100L, 7L);

        assertEquals("ONLINE", vo.getStatus());
        assertEquals("coder", vo.getRoleName());
        assertEquals(Long.valueOf(9L), vo.getSdlcId());
        assertEquals("MANUAL", vo.getEvolutionMode());
    }

    @Test
    void submit_returns_the_version_fields_now_under_review() {
        when(agentDao.findById(1L)).thenReturn(agentRow(1L, "DRAFT", null, 10L),
                agentRow(1L, "PENDING_REVIEW", null, 10L));
        AgentVersionDO draft = versionRow(10L, 1, "DRAFT");
        draft.setSdlcId(9L);
        draft.setIdentityJson("{\"evolutionMode\":\"MANUAL\"}");
        when(versionDao.findById(10L)).thenReturn(draft);
        when(versionDao.updateStatus(eq(10L), eq(100L), eq("PENDING_REVIEW"),
                isNull(), isNull(), isNull(), eq(0), eq(7L))).thenReturn(1);
        when(agentDao.updateStatus(eq(1L), eq(100L), eq("PENDING_REVIEW"),
                isNull(), eq(10L), eq(1), eq(0), eq(7L))).thenReturn(1);

        AgentVO vo = service.submit(1L, 100L, 7L);

        assertEquals("PENDING_REVIEW", vo.getStatus());
        assertEquals("coder", vo.getRoleName());
        assertEquals(Long.valueOf(9L), vo.getSdlcId());
        assertEquals("MANUAL", vo.getEvolutionMode());
    }

    @Test
    void submit_persists_the_trimmed_note_with_the_next_lock_version() {
        when(agentDao.findById(1L)).thenReturn(agentRow(1L, "DRAFT", null, 10L),
                agentRow(1L, "PENDING_REVIEW", null, 10L));
        AgentVersionDO draft = versionRow(10L, 1, "DRAFT");
        when(versionDao.findById(10L)).thenReturn(draft);
        when(versionDao.updateStatus(eq(10L), eq(100L), eq("PENDING_REVIEW"),
                isNull(), isNull(), isNull(), eq(0), eq(7L))).thenReturn(1);
        when(versionDao.updateSubmitNote(eq(10L), eq(100L), eq("补充性能预算"), eq(1), eq(7L)))
                .thenReturn(1);
        when(agentDao.updateStatus(eq(1L), eq(100L), eq("PENDING_REVIEW"),
                isNull(), eq(10L), eq(1), eq(0), eq(7L))).thenReturn(1);

        service.submit(1L, 100L, 7L, "  补充性能预算  ");

        verify(versionDao).updateSubmitNote(10L, 100L, "补充性能预算", 1, 7L);
    }

    @Test
    void submit_treats_a_blank_note_as_absent() {
        when(agentDao.findById(1L)).thenReturn(agentRow(1L, "DRAFT", null, 10L),
                agentRow(1L, "PENDING_REVIEW", null, 10L));
        AgentVersionDO draft = versionRow(10L, 1, "DRAFT");
        when(versionDao.findById(10L)).thenReturn(draft);
        when(versionDao.updateStatus(eq(10L), eq(100L), eq("PENDING_REVIEW"),
                isNull(), isNull(), isNull(), eq(0), eq(7L))).thenReturn(1);
        when(agentDao.updateStatus(eq(1L), eq(100L), eq("PENDING_REVIEW"),
                isNull(), eq(10L), eq(1), eq(0), eq(7L))).thenReturn(1);

        service.submit(1L, 100L, 7L, "   \t  ");

        verify(versionDao, never()).updateSubmitNote(anyLong(), anyLong(), any(), anyInt(), anyLong());
    }

    @Test
    void submit_rejects_a_note_longer_than_the_limit_before_touching_state() {
        String tooLong = "x".repeat(AgentService.SUBMIT_NOTE_MAX_LENGTH + 1);

        BizException ex = assertThrows(BizException.class,
                () -> service.submit(1L, 100L, 7L, tooLong));

        assertEquals("10001", ex.getCode());
        verify(versionDao, never()).updateStatus(anyLong(), anyLong(), any(), any(), any(), any(),
                any(), anyLong());
        verify(versionDao, never()).updateSubmitNote(anyLong(), anyLong(), any(), anyInt(), anyLong());
        verify(agentDao, never()).updateStatus(anyLong(), anyLong(), any(), any(), any(), any(),
                any(), anyLong());
    }

    @Test
    void submitted_note_conflict_rolls_back_the_transition() {
        when(agentDao.findById(1L)).thenReturn(agentRow(1L, "DRAFT", null, 10L));
        AgentVersionDO draft = versionRow(10L, 1, "DRAFT");
        when(versionDao.findById(10L)).thenReturn(draft);
        when(versionDao.updateStatus(eq(10L), eq(100L), eq("PENDING_REVIEW"),
                isNull(), isNull(), isNull(), eq(0), eq(7L))).thenReturn(1);
        when(versionDao.updateSubmitNote(eq(10L), eq(100L), eq("说明"), eq(1), eq(7L))).thenReturn(0);

        BizException ex = assertThrows(BizException.class,
                () -> service.submit(1L, 100L, 7L, "说明"));

        assertEquals("14003", ex.getCode());
    }

    @Test
    void getVersion_resolves_memory_titles_and_the_submitter_name() {
        when(agentDao.findById(1L)).thenReturn(agentRow(1L, "ONLINE", 50L, null));
        AgentVersionDO v = versionRow(50L, 2, "APPROVED");
        v.setCreatorId(7L);
        when(versionDao.findByAgentAndNo(1L, 2)).thenReturn(v);
        AgentMemoryRefDO ref = new AgentMemoryRefDO();
        ref.setMemoryId(3L);
        ref.setSource("DIRECT");
        when(memoryRefDao.listByVersion(50L)).thenReturn(List.of(ref));
        MemoryDao memoryDao = mock(MemoryDao.class);
        MemoryDO memory = new MemoryDO();
        memory.setId(3L);
        memory.setTenantId(100L);
        memory.setTitle("发布规范");
        when(memoryDao.findById(3L)).thenReturn(memory);
        UserDao userDao = mock(UserDao.class);
        UserDO user = new UserDO();
        user.setId(7L);
        user.setNickname("蔡何");
        user.setUsername("caihe");
        when(userDao.findById(7L)).thenReturn(user);
        service.setMemoryDao(memoryDao);
        service.setUserDao(userDao);

        AgentVersionVO vo = service.getVersion(1L, 2, 100L);

        assertEquals("发布规范", vo.getMemoryRefs().get(0).getTitle());
        assertEquals(Long.valueOf(7L), vo.getCreatorId());
        assertEquals("蔡何", vo.getCreatorName());
    }

    @Test
    void getVersion_hides_cross_tenant_memory_titles_and_falls_back_to_the_username() {
        when(agentDao.findById(1L)).thenReturn(agentRow(1L, "ONLINE", 50L, null));
        AgentVersionDO v = versionRow(50L, 2, "APPROVED");
        v.setCreatorId(7L);
        when(versionDao.findByAgentAndNo(1L, 2)).thenReturn(v);
        AgentMemoryRefDO ref = new AgentMemoryRefDO();
        ref.setMemoryId(3L);
        ref.setSource("DIRECT");
        when(memoryRefDao.listByVersion(50L)).thenReturn(List.of(ref));
        MemoryDao memoryDao = mock(MemoryDao.class);
        MemoryDO memory = new MemoryDO();
        memory.setId(3L);
        memory.setTenantId(999L);
        memory.setTitle("别的空间");
        when(memoryDao.findById(3L)).thenReturn(memory);
        UserDao userDao = mock(UserDao.class);
        UserDO user = new UserDO();
        user.setId(7L);
        user.setNickname("  ");
        user.setUsername("caihe");
        when(userDao.findById(7L)).thenReturn(user);
        service.setMemoryDao(memoryDao);
        service.setUserDao(userDao);

        AgentVersionVO vo = service.getVersion(1L, 2, 100L);

        assertNull(vo.getMemoryRefs().get(0).getTitle());
        assertEquals("caihe", vo.getCreatorName());
    }

    @Test
    void getVersion_leaves_names_null_when_the_optional_directories_are_missing() {
        when(agentDao.findById(1L)).thenReturn(agentRow(1L, "ONLINE", 50L, null));
        AgentVersionDO v = versionRow(50L, 2, "APPROVED");
        v.setCreatorId(7L);
        when(versionDao.findByAgentAndNo(1L, 2)).thenReturn(v);
        AgentMemoryRefDO ref = new AgentMemoryRefDO();
        ref.setMemoryId(3L);
        ref.setSource("DIRECT");
        when(memoryRefDao.listByVersion(50L)).thenReturn(List.of(ref));

        AgentVersionVO vo = service.getVersion(1L, 2, 100L);

        assertNull(vo.getMemoryRefs().get(0).getTitle());
        assertNull(vo.getCreatorName());
    }

    @Test
    void submit_treats_a_missing_draft_version_as_zero() {
        when(agentDao.findById(1L)).thenReturn(agentRow(1L, "DRAFT", null, 10L),
                agentRow(1L, "PENDING_REVIEW", null, 10L));
        AgentVersionDO draft = versionRow(10L, 1, "DRAFT");
        draft.setVersion(null);
        when(versionDao.findById(10L)).thenReturn(draft);
        when(versionDao.updateStatus(eq(10L), eq(100L), eq("PENDING_REVIEW"),
                isNull(), isNull(), isNull(), eq(0), eq(7L))).thenReturn(1);
        when(agentDao.updateStatus(eq(1L), eq(100L), eq("PENDING_REVIEW"),
                isNull(), eq(10L), eq(1), eq(0), eq(7L))).thenReturn(1);

        service.submit(1L, 100L, 7L);

        verify(versionDao).updateStatus(eq(10L), eq(100L), eq("PENDING_REVIEW"),
                isNull(), isNull(), isNull(), eq(0), eq(7L));
    }

    @Test
    void getVersion_skips_titles_for_memory_refs_without_an_id() {
        when(agentDao.findById(1L)).thenReturn(agentRow(1L, "ONLINE", 50L, null));
        when(versionDao.findByAgentAndNo(1L, 2)).thenReturn(versionRow(50L, 2, "APPROVED"));
        AgentMemoryRefDO ref = new AgentMemoryRefDO();
        ref.setMemoryId(null);
        ref.setSource("DIRECT");
        when(memoryRefDao.listByVersion(50L)).thenReturn(List.of(ref));
        service.setMemoryDao(mock(MemoryDao.class));

        AgentVersionVO vo = service.getVersion(1L, 2, 100L);

        assertNull(vo.getMemoryRefs().get(0).getTitle());
    }

    @Test
    void getVersion_skips_titles_when_the_version_has_no_tenant() {
        when(agentDao.findById(1L)).thenReturn(agentRow(1L, "ONLINE", 50L, null));
        AgentVersionDO v = versionRow(50L, 2, "APPROVED");
        v.setTenantId(null);
        when(versionDao.findByAgentAndNo(1L, 2)).thenReturn(v);
        AgentMemoryRefDO ref = new AgentMemoryRefDO();
        ref.setMemoryId(3L);
        ref.setSource("DIRECT");
        when(memoryRefDao.listByVersion(50L)).thenReturn(List.of(ref));
        service.setMemoryDao(mock(MemoryDao.class));

        AgentVersionVO vo = service.getVersion(1L, 2, 100L);

        assertNull(vo.getMemoryRefs().get(0).getTitle());
    }

    @Test
    void getVersion_skips_titles_when_the_memory_no_longer_exists() {
        when(agentDao.findById(1L)).thenReturn(agentRow(1L, "ONLINE", 50L, null));
        when(versionDao.findByAgentAndNo(1L, 2)).thenReturn(versionRow(50L, 2, "APPROVED"));
        AgentMemoryRefDO ref = new AgentMemoryRefDO();
        ref.setMemoryId(3L);
        ref.setSource("DIRECT");
        when(memoryRefDao.listByVersion(50L)).thenReturn(List.of(ref));
        MemoryDao memoryDao = mock(MemoryDao.class);
        when(memoryDao.findById(3L)).thenReturn(null);
        service.setMemoryDao(memoryDao);

        AgentVersionVO vo = service.getVersion(1L, 2, 100L);

        assertNull(vo.getMemoryRefs().get(0).getTitle());
    }

    @Test
    void getVersion_skips_titles_when_the_memory_has_no_tenant() {
        when(agentDao.findById(1L)).thenReturn(agentRow(1L, "ONLINE", 50L, null));
        when(versionDao.findByAgentAndNo(1L, 2)).thenReturn(versionRow(50L, 2, "APPROVED"));
        AgentMemoryRefDO ref = new AgentMemoryRefDO();
        ref.setMemoryId(3L);
        ref.setSource("DIRECT");
        when(memoryRefDao.listByVersion(50L)).thenReturn(List.of(ref));
        MemoryDao memoryDao = mock(MemoryDao.class);
        MemoryDO memory = new MemoryDO();
        memory.setId(3L);
        memory.setTenantId(null);
        memory.setTitle("无空间记忆");
        when(memoryDao.findById(3L)).thenReturn(memory);
        service.setMemoryDao(memoryDao);

        AgentVersionVO vo = service.getVersion(1L, 2, 100L);

        assertNull(vo.getMemoryRefs().get(0).getTitle());
    }

    @Test
    void getVersion_has_no_creator_name_without_a_creator_id() {
        when(agentDao.findById(1L)).thenReturn(agentRow(1L, "ONLINE", 50L, null));
        AgentVersionDO v = versionRow(50L, 2, "APPROVED");
        v.setCreatorId(null);
        when(versionDao.findByAgentAndNo(1L, 2)).thenReturn(v);
        service.setUserDao(mock(UserDao.class));

        AgentVersionVO vo = service.getVersion(1L, 2, 100L);

        assertNull(vo.getCreatorId());
        assertNull(vo.getCreatorName());
    }

    @Test
    void getVersion_has_no_creator_name_when_the_user_is_missing() {
        when(agentDao.findById(1L)).thenReturn(agentRow(1L, "ONLINE", 50L, null));
        AgentVersionDO v = versionRow(50L, 2, "APPROVED");
        v.setCreatorId(7L);
        when(versionDao.findByAgentAndNo(1L, 2)).thenReturn(v);
        UserDao userDao = mock(UserDao.class);
        when(userDao.findById(7L)).thenReturn(null);
        service.setUserDao(userDao);

        AgentVersionVO vo = service.getVersion(1L, 2, 100L);

        assertEquals(Long.valueOf(7L), vo.getCreatorId());
        assertNull(vo.getCreatorName());
    }

    @Test
    void getVersion_falls_back_to_the_username_when_the_nickname_is_null() {
        when(agentDao.findById(1L)).thenReturn(agentRow(1L, "ONLINE", 50L, null));
        AgentVersionDO v = versionRow(50L, 2, "APPROVED");
        v.setCreatorId(7L);
        when(versionDao.findByAgentAndNo(1L, 2)).thenReturn(v);
        UserDao userDao = mock(UserDao.class);
        UserDO user = new UserDO();
        user.setId(7L);
        user.setNickname(null);
        user.setUsername("caihe");
        when(userDao.findById(7L)).thenReturn(user);
        service.setUserDao(userDao);

        AgentVersionVO vo = service.getVersion(1L, 2, 100L);

        assertEquals("caihe", vo.getCreatorName());
    }

    @Test
    void updateAgent_persists_trimmed_avatar_url_without_touching_the_draft() {
        when(agentDao.findById(1L)).thenReturn(agentRow(1L, "DRAFT", null, 10L));
        when(agentDao.updateAvatarUrl(1L, 100L, "https://cdn/a.png", 0, 7L)).thenReturn(1);

        UpdateAgentRequest req = new UpdateAgentRequest();
        req.setId(1L);
        req.setAvatarUrl("  https://cdn/a.png  ");

        service.updateAgent(req, 100L, 7L);

        verify(agentDao).updateAvatarUrl(1L, 100L, "https://cdn/a.png", 0, 7L);
        verify(versionDao, never()).updateConfig(anyLong(), anyLong(), any(), any(), any(), any(),
                any(), any(), any(), anyLong());
    }

    @Test
    void updateAgent_clears_avatar_url_when_blank() {
        AgentDO agent = agentRow(1L, "DRAFT", null, 10L);
        agent.setAvatarUrl("https://cdn/old.png");
        when(agentDao.findById(1L)).thenReturn(agent);
        when(agentDao.updateAvatarUrl(1L, 100L, null, 0, 7L)).thenReturn(1);

        UpdateAgentRequest req = new UpdateAgentRequest();
        req.setId(1L);
        req.setAvatarUrl("   ");

        service.updateAgent(req, 100L, 7L);

        verify(agentDao).updateAvatarUrl(1L, 100L, null, 0, 7L);
    }

    @Test
    void updateAgent_avatar_conflict_throws() {
        when(agentDao.findById(1L)).thenReturn(agentRow(1L, "DRAFT", null, 10L));
        when(agentDao.updateAvatarUrl(1L, 100L, "https://cdn/a.png", 0, 7L)).thenReturn(0);

        UpdateAgentRequest req = new UpdateAgentRequest();
        req.setId(1L);
        req.setAvatarUrl("https://cdn/a.png");

        BizException ex = assertThrows(BizException.class, () -> service.updateAgent(req, 100L, 7L));
        assertEquals("14003", ex.getCode());
    }

    @Test
    void updateAgent_presence_mode_leaves_omitted_avatar_untouched() {
        when(agentDao.findById(1L)).thenReturn(agentRow(1L, "DRAFT", null, 10L));
        when(agentDao.updateName(1L, 100L, "新名称", 0, 7L)).thenReturn(1);

        UpdateAgentRequest req = new UpdateAgentRequest();
        req.setId(1L);
        req.setName("新名称");
        req.setProvidedFields(java.util.Set.of("name"));

        service.updateAgent(req, 100L, 7L);

        verify(agentDao).updateName(1L, 100L, "新名称", 0, 7L);
        verify(agentDao, never()).updateAvatarUrl(anyLong(), anyLong(), any(), any(), anyLong());
    }

    private AgentDO agentRow(long id, String status, Long onlineVersionId, Long editingVersionId) {
        AgentDO a = new AgentDO();
        a.setId(id);
        a.setTenantId(100L);
        a.setName("worker");
        a.setStatus(status);
        a.setOnlineVersionId(onlineVersionId);
        a.setEditingVersionId(editingVersionId);
        a.setLatestVersionNo(1);
        a.setVersion(0);
        return a;
    }

    private AgentVersionDO versionRow(long id, int versionNo, String status) {
        AgentVersionDO v = new AgentVersionDO();
        v.setId(id);
        v.setTenantId(100L);
        v.setAgentId(1L);
        v.setVersionNo(versionNo);
        v.setStatus(status);
        v.setRoleName("coder");
        v.setRoleCode("DEV");
        v.setBusinessBackground("bg");
        v.setResponsibilities("resp");
        v.setVersion(0);
        return v;
    }

    private AgentDO platformAgent(long id, long tenantId, String status) {
        AgentDO a = new AgentDO();
        a.setId(id);
        a.setTenantId(tenantId);
        a.setKind("PLATFORM");
        a.setStatus(status);
        a.setLatestVersionNo(1);
        a.setVersion(0);
        return a;
    }

    @Test
    void delete_platform_agent_throws() {
        when(agentDao.findById(9L)).thenReturn(platformAgent(9L, 100L, "ONLINE"));
        BizException ex = assertThrows(BizException.class, () -> service.delete(9L, 100L, 7L));
        assertEquals("14012", ex.getCode());
        verify(agentDao, never()).softDelete(anyLong(), anyLong(), any(), anyLong());
    }

    @Test
    void offline_platform_agent_throws() {
        when(agentDao.findById(9L)).thenReturn(platformAgent(9L, 100L, "ONLINE"));
        BizException ex = assertThrows(BizException.class, () -> service.offline(9L, 100L, 7L));
        assertEquals("14013", ex.getCode());
        verify(agentDao, never()).updateStatus(anyLong(), anyLong(), any(), any(), any(), any(), any(), anyLong());
    }

    @Test
    void updateAgent_rename_platform_agent_throws() {
        when(agentDao.findById(9L)).thenReturn(platformAgent(9L, 100L, "ONLINE"));
        UpdateAgentRequest req = new UpdateAgentRequest();
        req.setId(9L);
        req.setName("改名");
        BizException ex = assertThrows(BizException.class, () -> service.updateAgent(req, 100L, 7L));
        assertEquals("14014", ex.getCode());
        verify(agentDao, never()).updateName(anyLong(), anyLong(), any(), any(), anyLong());
    }

    @Test
    void updateAgent_change_avatar_platform_agent_throws() {
        when(agentDao.findById(9L)).thenReturn(platformAgent(9L, 100L, "ONLINE"));
        UpdateAgentRequest req = new UpdateAgentRequest();
        req.setId(9L);
        req.setAvatarUrl("https://cdn/new.png");
        BizException ex = assertThrows(BizException.class, () -> service.updateAgent(req, 100L, 7L));
        assertEquals("14014", ex.getCode());
        verify(agentDao, never()).updateAvatarUrl(anyLong(), anyLong(), any(), any(), anyLong());
    }

    @Test
    void editConfig_set_sdlc_on_platform_agent_throws() {
        AgentDO agent = platformAgent(9L, 100L, "ONLINE");
        agent.setEditingVersionId(10L);
        when(agentDao.findById(9L)).thenReturn(agent);
        UpdateConfigRequest req = new UpdateConfigRequest();
        req.setSdlcId(77L);
        BizException ex = assertThrows(BizException.class, () -> service.editConfig(9L, req, 100L, 7L));
        assertEquals("14014", ex.getCode());
        verify(versionDao, never()).updateConfig(anyLong(), anyLong(), any(), any(), any(), any(), any(), any(), any(), anyLong());
    }

    @Test
    void editConfig_official_identity_on_platform_agent_is_read_only() {
        AgentDO agent = platformAgent(9L, 100L, "ONLINE");
        agent.setEditingVersionId(10L);
        when(agentDao.findById(9L)).thenReturn(agent);
        AgentVersionDO draft = new AgentVersionDO();
        draft.setId(10L);
        draft.setTenantId(100L);
        draft.setAgentId(9L);
        draft.setStatus("DRAFT");
        draft.setVersion(0);
        when(versionDao.findById(10L)).thenReturn(draft);
        when(versionDao.updateConfig(anyLong(), anyLong(), any(), any(), any(), any(), any(), any(), any(), anyLong()))
                .thenReturn(1);

        UpdateConfigRequest req = new UpdateConfigRequest();
        req.setResponsibilities("# 新 AGENT.md");
        req.setSdlcId(null);

        BizException error = assertThrows(BizException.class, () -> service.editConfig(9L, req, 100L, 7L));
        assertEquals("14014", error.getCode());
        verify(versionDao, never()).updateConfig(anyLong(), anyLong(), any(), any(), any(), any(), any(), any(), any(), anyLong());
    }
    @Test
    void chiefOfficialRoundTripPreservesStoredIdentityAndAllowsSpaceSettings() {
        var resolver = new ChiefEffectiveConfigResolver(new com.aliyun.autowonder.mcp.PlatformSkillCatalog());
        service.setChiefConfig(resolver);
        AgentDO agent = platformAgent(9L, 100L, "ONLINE");
        agent.setEditingVersionId(10L);
        when(agentDao.findById(9L)).thenReturn(agent);
        AgentVersionDO draft = new AgentVersionDO();
        draft.setId(10L); draft.setTenantId(100L); draft.setAgentId(9L);
        draft.setStatus("DRAFT"); draft.setVersion(0);
        draft.setBusinessBackground("legacy soul"); draft.setResponsibilities("legacy agent");
        when(versionDao.findById(10L)).thenReturn(draft);
        when(versionDao.updateConfig(anyLong(), anyLong(), any(), any(), any(), any(), any(), any(), any(), anyLong())).thenReturn(1);
        for (boolean legacy : new boolean[]{true, false}) {
            UpdateConfigRequest req = new UpdateConfigRequest();
            req.setBusinessBackground(legacy ? "legacy soul" : resolver.officialSoulMd());
            req.setResponsibilities(legacy ? "legacy agent" : resolver.officialAgentMd());
            req.setEvolutionMode("ASSISTED");
            req.setProvidedFields(java.util.Set.of("businessBackground", "responsibilities", "evolutionMode"));
            service.editConfig(9L, req, 100L, 7L);
        }
        verify(versionDao, times(2)).updateConfig(eq(10L), eq(100L), isNull(), isNull(),
                eq("legacy soul"), eq("legacy agent"), isNull(), contains("ASSISTED"), eq(0), eq(7L));
        UpdateAgentRequest patch = new UpdateAgentRequest();
        patch.setId(9L);
        patch.setProvidedFields(java.util.Set.of("responsibilities"));
        patch.setResponsibilities("attempted override");
        assertThrows(BizException.class, () -> service.updateAgent(patch, 100L, 7L));
        patch.setResponsibilities(resolver.officialAgentMd());
        service.updateAgent(patch, 100L, 7L);
        verify(versionDao).updateConfig(eq(10L), eq(100L), isNull(), isNull(),
                eq("legacy soul"), eq("legacy agent"), isNull(), isNull(), eq(0), eq(7L));
        UpdateConfigRequest clear = new UpdateConfigRequest();
        clear.setProvidedFields(java.util.Set.of("responsibilities"));
        assertThrows(BizException.class, () -> service.editConfig(9L, clear, 100L, 7L));
    }

    @Test
    void chiefDetailShowsOfficialReleaseSeparatelyFromStoredWorkspaceConfig() {
        var resolver = new ChiefEffectiveConfigResolver(new com.aliyun.autowonder.mcp.PlatformSkillCatalog());
        service.setChiefConfig(resolver);
        AgentDO agent = platformAgent(9L, 100L, "ONLINE");
        when(agentDao.findById(9L)).thenReturn(agent);
        AgentVO view = service.get(9L, 100L);
        assertEquals(resolver.officialView(), view.getOfficialConfiguration());
        agent.setKind("STANDARD");
        assertNull(service.get(9L, 100L).getOfficialConfiguration());
        verify(versionDao, never()).updateConfig(anyLong(), anyLong(), any(), any(), any(), any(), any(), any(), any(), anyLong());
    }

}
