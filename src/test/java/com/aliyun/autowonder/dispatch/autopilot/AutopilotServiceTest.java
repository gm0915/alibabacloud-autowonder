package com.aliyun.autowonder.dispatch.autopilot;

import com.aliyun.autowonder.access.WorkspaceAccessLevel;
import com.aliyun.autowonder.access.WorkspaceDomain;
import com.aliyun.autowonder.agent.AgentDO;
import com.aliyun.autowonder.agent.AgentDao;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.dispatch.DispatchDO;
import com.aliyun.autowonder.dispatch.DispatchDao;
import com.aliyun.autowonder.dispatch.autopilot.AutopilotModels.*;
import com.aliyun.autowonder.executor.ExecutorDO;
import com.aliyun.autowonder.executor.ExecutorDao;
import com.aliyun.autowonder.executor.ExecutorService;
import com.aliyun.autowonder.executor.dto.ExecutorVO;
import com.aliyun.autowonder.guidance.GuidanceService;
import com.aliyun.autowonder.integration.common.ExternalWorkitemLinkDao;
import com.aliyun.autowonder.integration.common.ExternalWorkitemLinkDO;
import com.aliyun.autowonder.mcp.WorkitemStartService;
import com.aliyun.autowonder.user.UserDO;
import com.aliyun.autowonder.statemachine.StatusNodeDO;
import com.aliyun.autowonder.statemachine.StatusNodeDao;
import com.aliyun.autowonder.user.UserDao;
import com.aliyun.autowonder.websocket.PresenceManager;
import com.aliyun.autowonder.workitem.WorkitemDO;
import com.aliyun.autowonder.workitem.WorkitemDao;
import com.aliyun.autowonder.workitem.decision.DecisionSuggestions;
import com.aliyun.autowonder.workitem.decision.QuickDecisionService;
import com.aliyun.autowonder.workspace.WorkspaceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AutopilotServiceTest {

    private AutopilotStore store;
    @Mock private ExecutorService executorService;
    @Mock private ExecutorDao executorDao;
    @Mock private PresenceManager presenceManager;
    @Mock private AgentDao agentDao;
    @Mock private UserDao userDao;
    @Mock private WorkitemDao workitemDao;
    @Mock private StatusNodeDao statusNodeDao;
    @Mock private DispatchDao dispatchDao;
    @Mock private QuickDecisionService quickDecisionService;
    @Mock private WorkitemStartService workitemStartService;
    @Mock private GuidanceService guidanceService;
    @Mock private WorkspaceService workspaceService;
    @Mock private ExternalWorkitemLinkDao externalWorkitemLinkDao;

    private AutopilotService service;

    @BeforeEach
    void setUp() {
        String dbName = "autopilot_svc_" + UUID.randomUUID().toString().replace("-", "");
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:" + dbName + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa",
                ""
        );
        store = new AutopilotStore(new JdbcTemplate(ds));
        store.ensureSchema();
        service = new AutopilotService(
                store, executorService, executorDao, presenceManager, agentDao, userDao,
                workitemDao, statusNodeDao, dispatchDao, quickDecisionService,
                workitemStartService, guidanceService, workspaceService, externalWorkitemLinkDao
        );
    }

    @Test
    void liveTickDispatchesAutoReadyFirstThenStartsNewWorkitem() {
        long tenant = 10015L;
        long user = 9001L;

        // Configure monitored + autoStartNew executor
        AgentDO agent = new AgentDO();
        agent.setId(10064L);
        agent.setTenantId(tenant);
        agent.setName("Ajin");
        agent.setStatus("ONLINE");
        agent.setKind("WORKER");
        agent.setIsDeleted(0);

        ExecutorVO execVo = new ExecutorVO();
        execVo.setId(10032L);
        execVo.setName("mac-mini-ajin");
        execVo.setAgentId(10064L);
        execVo.setAgentName("Ajin");
        execVo.setStatus("ONLINE");
        execVo.setSquadIds(List.of(2001L));
        execVo.setSquadNames(List.of("Pricing Squad"));

        ExecutorDO execDo = new ExecutorDO();
        execDo.setId(10032L);
        execDo.setLaunchConfig("{\"maxConcurrentDispatches\":2}");

        StatusNodeDO inProgressNode = new StatusNodeDO();
        inProgressNode.setId(10L);
        inProgressNode.setName("Developing");
        inProgressNode.setCategory("IN_PROGRESS");

        StatusNodeDO newNode = new StatusNodeDO();
        newNode.setId(11L);
        newNode.setName("Todo");
        newNode.setCategory("INIT");

        WorkitemDO autoItem = new WorkitemDO();
        autoItem.setId(40001L);
        autoItem.setTenantId(tenant);
        autoItem.setTitle("Auto ready item");
        autoItem.setWorkType("REQ");
        autoItem.setPriority(1);
        autoItem.setStatusNodeId(10L);
        autoItem.setAssigneeType("AGENT");
        autoItem.setAssigneeRef(10064L);
        autoItem.setVersion(2);
        autoItem.setGmtModified(new Date());

        WorkitemDO newItem = new WorkitemDO();
        newItem.setId(40002L);
        newItem.setTenantId(tenant);
        newItem.setTitle("Fresh NEW item");
        newItem.setWorkType("BUG");
        newItem.setPriority(2);
        newItem.setStatusNodeId(11L);
        newItem.setAssigneeType("EXTERNAL");
        newItem.setAssigneeRef(0L);
        newItem.setVersion(1);
        newItem.setGmtModified(new Date());

        DispatchDO prevDispatch = new DispatchDO();
        prevDispatch.setId(8001L);
        prevDispatch.setWorkitemId(40001L);
        prevDispatch.setAgentId(10064L);
        prevDispatch.setStatus("SUCCEEDED");

        var opt = new DecisionSuggestions.Option("Continue", "Run next step", "Safe", null, 10064L, "Ajin", "AGENT");
        var readyCard = new QuickDecisionService.Card(
                7001L, 1, "READY", "PROGRESS", "Ready",
                List.of(opt), true, new QuickDecisionService.Worker(10064L, "Ajin"),
                null, null, "AUTO_AGENT", true, 0, null
        );

        when(workspaceService.activeAccessLevel(tenant, user)).thenReturn(WorkspaceAccessLevel.READ_WRITE);
        when(workspaceService.activeReadOnlyDomains(tenant, user)).thenReturn(Set.of());
        when(agentDao.listByTenant(tenant)).thenReturn(List.of(agent));
        when(executorService.listAll(tenant, null)).thenReturn(List.of(execVo));
        when(executorDao.listAll(tenant, null)).thenReturn(List.of(execDo));
        when(presenceManager.capacity(10032L)).thenReturn(2);
        when(dispatchDao.listInFlightByTenant(eq(tenant), anyCollection(), anyInt())).thenReturn(List.of());
        when(workitemDao.listExtended(eq(tenant), isNull(), isNull(), isNull(),
                eq(List.of("IN_PROGRESS", "PENDING_DECISION")),
                isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(),
                isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), eq(false), eq("UPDATED"), eq(0), anyInt()))
                .thenReturn(List.of(autoItem));
        when(workitemDao.listExtended(eq(tenant), isNull(), isNull(), isNull(),
                eq(List.of("NEW")),
                isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(),
                isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), eq(false), eq("UPDATED"), eq(0), anyInt()))
                .thenReturn(List.of(newItem));
        when(statusNodeDao.listByIds(anyCollection())).thenReturn(List.of(inProgressNode, newNode));
        when(dispatchDao.listByWorkitemIds(eq(tenant), anyCollection())).thenReturn(List.of(prevDispatch));
        when(workitemDao.listPendingHumanRequestWorkitemIds(eq(tenant), anyCollection())).thenReturn(List.of());
        when(quickDecisionService.peekCards(eq(tenant), eq(user), anyList(), anyMap(), anyMap(), anyMap()))
                .thenReturn(java.util.Map.of(40001L, readyCard));
        when(workitemStartService.start(tenant, 40002L, 2001L, 10064L, user))
                .thenReturn(new WorkitemStartService.StartResult(true, "START_REQUESTED", null));

        service.updateConfig(tenant, user, new UpdateConfigRequest(
                true, AutopilotModels.MODE_LIVE, 20, 5, 180, 3, false, 0,
                List.of(10032L), List.of(10032L), ScopeConfig.defaultScope()
        ));

        TickSummary summary = service.runTick(tenant, null, "scheduled", true);
        assertEquals(1, summary.dispatched());
        assertEquals(1, summary.startedNew());
        verify(quickDecisionService).act(eq(tenant), eq(40001L), eq(user), argThat(cmd ->
                cmd.id() == 7001L && "option".equals(cmd.action()) && Integer.valueOf(0).equals(cmd.option())));
        verify(workitemStartService).start(tenant, 40002L, 2001L, 10064L, user);
    }

    @Test
    void revokedAuthorityBlocksScheduledDispatch() {
        long tenant = 10015L;
        long user = 9001L;
        store.saveConfig(new Config(
                tenant, true, AutopilotModels.MODE_LIVE, 20, 3, 180, 3, true, 3,
                List.of(10032L), List.of(), ScopeConfig.defaultScope(), user, user, null, null
        ));
        when(workspaceService.activeAccessLevel(tenant, user)).thenReturn(WorkspaceAccessLevel.READ_WRITE);
        when(workspaceService.activeReadOnlyDomains(tenant, user)).thenReturn(Set.of(WorkspaceDomain.DISPATCH));

        TickSummary summary = service.runTick(tenant, null, "scheduled", true);
        assertEquals("OPERATOR_UNAUTHORIZED", summary.note());
        assertEquals(0, summary.dispatched());
        verifyNoInteractions(quickDecisionService, workitemStartService);
    }

    @Test
    void manualStartRejectsReadOnlyWorkitemOrDispatchDomain() {
        long tenant = 10015L;
        long user = 9001L;
        when(workspaceService.activeAccessLevel(tenant, user)).thenReturn(WorkspaceAccessLevel.READ_WRITE);
        when(workspaceService.activeReadOnlyDomains(tenant, user))
                .thenReturn(Set.of(WorkspaceDomain.WORKITEM), Set.of(WorkspaceDomain.DISPATCH));

        BizException workitemDenied = assertThrows(BizException.class,
                () -> service.manualStart(tenant, 40002L, user, new StartWorkitemRequest(10064L, 2001L)));
        assertEquals(ErrorCode.NO_PERMISSION.getCode(), workitemDenied.getCode());

        BizException dispatchDenied = assertThrows(BizException.class,
                () -> service.manualStart(tenant, 40002L, user, new StartWorkitemRequest(10064L, 2001L)));
        assertEquals(ErrorCode.NO_PERMISSION.getCode(), dispatchDenied.getCode());
        verifyNoInteractions(workitemStartService);
    }

    @Test
    void manualStartAllowsWritableRoleAndAdminToReachExecutorSelection() {
        long tenant = 10015L;
        long user = 9001L;
        when(workspaceService.activeAccessLevel(tenant, user))
                .thenReturn(WorkspaceAccessLevel.READ_WRITE, WorkspaceAccessLevel.ADMIN);
        when(workspaceService.activeReadOnlyDomains(tenant, user))
                .thenReturn(Set.of(), Set.of());
        when(agentDao.listByTenant(tenant)).thenReturn(List.of());
        when(executorService.listAll(tenant, null)).thenReturn(List.of());
        when(executorDao.listAll(tenant, null)).thenReturn(List.of());
        when(dispatchDao.listInFlightByTenant(eq(tenant), anyCollection(), anyInt())).thenReturn(List.of());

        BizException writer = assertThrows(BizException.class,
                () -> service.manualStart(tenant, 40002L, user, new StartWorkitemRequest(null, null)));
        assertEquals(ErrorCode.CONFLICT.getCode(), writer.getCode());

        BizException admin = assertThrows(BizException.class,
                () -> service.manualStart(tenant, 40002L, user, new StartWorkitemRequest(null, null)));
        assertEquals(ErrorCode.CONFLICT.getCode(), admin.getCode());
        verifyNoInteractions(workitemStartService);
    }

    @Test
    void manualCustomInstructRejectsReadOnlyWorkitemDomainWithoutSideEffects() {
        long tenant = 10015L;
        long user = 9001L;
        when(workspaceService.activeAccessLevel(tenant, user)).thenReturn(WorkspaceAccessLevel.READ_WRITE);
        when(workspaceService.activeReadOnlyDomains(tenant, user)).thenReturn(Set.of(WorkspaceDomain.WORKITEM));

        BizException ex = assertThrows(BizException.class,
                () -> service.manualCustomInstruct(tenant, 40001L, user, new CustomInstructRequest(
                        10064L, "Authorize minimal order", 7001L, 1, "PROGRESS", false)));
        assertEquals(ErrorCode.NO_PERMISSION.getCode(), ex.getCode());
        verifyNoInteractions(agentDao, quickDecisionService, guidanceService);
    }

    @Test
    void customInstructPropagatesPermissionDeniedWithoutCommentFallback() {
        long tenant = 10015L;
        long user = 9001L;
        AgentDO agent = new AgentDO();
        agent.setId(10064L);
        agent.setTenantId(tenant);
        agent.setName("Ajin");
        agent.setIsDeleted(0);

        when(workspaceService.activeAccessLevel(tenant, user)).thenReturn(WorkspaceAccessLevel.READ_WRITE);
        when(workspaceService.activeReadOnlyDomains(tenant, user)).thenReturn(Set.of());
        when(agentDao.findById(10064L)).thenReturn(agent);
        doThrow(new BizException(ErrorCode.NO_PERMISSION)).when(quickDecisionService)
                .act(eq(tenant), eq(40001L), eq(user), any());

        BizException ex = assertThrows(BizException.class,
                () -> service.manualCustomInstruct(tenant, 40001L, user, new CustomInstructRequest(
                        10064L, "Authorize minimal order", 7001L, 1, "PROGRESS", false)));
        assertEquals(ErrorCode.NO_PERMISSION.getCode(), ex.getCode());
        verifyNoInteractions(guidanceService);
    }

    @Test
    void customInstructFallsBackToCommentMentionWhenDecisionStale() {
        long tenant = 10015L;
        long user = 9001L;
        AgentDO agent = new AgentDO();
        agent.setId(10064L);
        agent.setTenantId(tenant);
        agent.setName("Ajin");
        agent.setIsDeleted(0);

        when(workspaceService.activeAccessLevel(tenant, user)).thenReturn(WorkspaceAccessLevel.READ_WRITE);
        when(workspaceService.activeReadOnlyDomains(tenant, user)).thenReturn(Set.of());
        when(agentDao.findById(10064L)).thenReturn(agent);
        doThrow(new BizException(ErrorCode.CONFLICT)).when(quickDecisionService)
                .act(eq(tenant), eq(40001L), eq(user), any());
        when(agentDao.listByTenant(tenant)).thenReturn(List.of(agent));
        when(executorService.listAll(tenant, null)).thenReturn(List.of());
        when(executorDao.listAll(tenant, null)).thenReturn(List.of());
        when(dispatchDao.listInFlightByTenant(eq(tenant), anyCollection(), anyInt())).thenReturn(List.of());
        when(workitemDao.listExtended(eq(tenant), isNull(), isNull(), isNull(), anyList(),
                isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(),
                isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), eq(false), eq("UPDATED"), eq(0), anyInt()))
                .thenReturn(List.of());

        service.manualCustomInstruct(tenant, 40001L, user, new CustomInstructRequest(
                10064L, "Authorize minimal order", 7001L, 1, "PROGRESS", false
        ));

        verify(guidanceService).addCommentWithInteraction(
                eq(tenant), eq(40001L), eq("@Ajin Authorize minimal order"),
                eq(List.of()), eq(List.of(10064L)), eq(user)
        );
    }

    @Test
    void customInstructFallsBackToCommentMentionWhenActRejectsParam() {
        long tenant = 10015L;
        long user = 9001L;
        AgentDO agent = new AgentDO();
        agent.setId(10064L);
        agent.setTenantId(tenant);
        agent.setName("Ajin");
        agent.setIsDeleted(0);

        when(workspaceService.activeAccessLevel(tenant, user)).thenReturn(WorkspaceAccessLevel.READ_WRITE);
        when(workspaceService.activeReadOnlyDomains(tenant, user)).thenReturn(Set.of());
        when(agentDao.findById(10064L)).thenReturn(agent);
        doThrow(new BizException(ErrorCode.PARAM_INVALID)).when(quickDecisionService)
                .act(eq(tenant), eq(40001L), eq(user), any());
        when(agentDao.listByTenant(tenant)).thenReturn(List.of(agent));
        when(executorService.listAll(tenant, null)).thenReturn(List.of());
        when(executorDao.listAll(tenant, null)).thenReturn(List.of());
        when(dispatchDao.listInFlightByTenant(eq(tenant), anyCollection(), anyInt())).thenReturn(List.of());
        when(workitemDao.listExtended(eq(tenant), isNull(), isNull(), isNull(), anyList(),
                isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(),
                isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), eq(false), eq("UPDATED"), eq(0), anyInt()))
                .thenReturn(List.of());

        service.manualCustomInstruct(tenant, 40001L, user, new CustomInstructRequest(
                10064L, "Authorize minimal order", 7001L, 1, "PROGRESS", false
        ));

        verify(guidanceService).addCommentWithInteraction(
                eq(tenant), eq(40001L), eq("@Ajin Authorize minimal order"),
                eq(List.of()), eq(List.of(10064L)), eq(user)
        );
    }

    private void stubEmptySnapshot(long tenant) {
        when(agentDao.listByTenant(tenant)).thenReturn(List.of());
        when(executorService.listAll(tenant, null)).thenReturn(List.of());
        when(executorDao.listAll(tenant, null)).thenReturn(List.of());
        when(dispatchDao.listInFlightByTenant(eq(tenant), anyCollection(), anyInt())).thenReturn(List.of());
        when(workitemDao.listExtended(eq(tenant), isNull(), isNull(), isNull(), anyList(),
                isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(),
                isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), eq(false), eq("UPDATED"), eq(0), anyInt()))
                .thenReturn(List.of());
    }

    private WorkitemDO workitem(long tenant, long id, long nodeId, String assigneeType, Long assigneeRef, String tags) {
        WorkitemDO item = new WorkitemDO();
        item.setId(id);
        item.setTenantId(tenant);
        item.setTitle("Item " + id);
        item.setWorkType("REQ");
        item.setPriority(2);
        item.setStatusNodeId(nodeId);
        item.setAssigneeType(assigneeType);
        item.setAssigneeRef(assigneeRef);
        item.setVersion(3);
        item.setTags(tags);
        item.setGmtModified(new Date());
        return item;
    }

    @Test
    void updateConfigClampsSanitizesAndPreservesOperator() {
        long tenant = 10015L;
        long user = 9001L;
        long other = 9002L;
        stubEmptySnapshot(tenant);

        var req = new UpdateConfigRequest(
                true, "DRY_RUN", 5, 99, 99999, 0, false, -2,
                List.of(10032L, -1L, 10032L, 10033L), List.of(10033L, 0L),
                new ScopeConfig("priority_first", List.of(40520L, -3L, 40520L),
                        java.util.Arrays.asList(" tf ", "", null), List.of("bug", " BUG "), 9, List.of(" kw "))
        );
        service.updateConfig(tenant, user, req);

        Config saved = store.loadConfig(tenant);
        assertTrue(saved.enabled());
        assertEquals(10, saved.pollIntervalSeconds());
        assertEquals(20, saved.maxDispatchesPerTick());
        assertEquals(3600, saved.cooldownSeconds());
        assertEquals(1, saved.circuitBreakerLimit());
        assertFalse(saved.autoPrepareIdleCards());
        assertEquals(0, saved.maxPreparesPerTick());
        assertEquals(List.of(10032L, 10033L), saved.monitoredExecutorIds());
        assertEquals(List.of(10033L), saved.autoStartNewExecutorIds());
        assertEquals("PRIORITY_FIRST", saved.scope().mode());
        assertEquals(List.of(40520L), saved.scope().workitemIds());
        assertEquals(List.of("tf"), saved.scope().tags());
        assertEquals(List.of("BUG"), saved.scope().workTypes());
        assertNull(saved.scope().maxPriority());
        assertEquals(List.of("kw"), saved.scope().titleKeywords());
        assertEquals(user, saved.operatorUserId());
        assertEquals(user, saved.updatedBy());

        var allNull = new UpdateConfigRequest(null, null, null, null, null, null, null, null, null, null, null);
        service.updateConfig(tenant, user, allNull);
        Config unchanged = store.loadConfig(tenant);
        assertTrue(unchanged.enabled());
        assertEquals(20, unchanged.maxDispatchesPerTick());

        var disable = new UpdateConfigRequest(false, null, null, null, null, null, null, null, null, null, null);
        service.updateConfig(tenant, other, disable);
        Config disabled = store.loadConfig(tenant);
        assertFalse(disabled.enabled());
        assertEquals(user, disabled.operatorUserId());
        assertEquals(other, disabled.updatedBy());
    }

    @Test
    void snapshotHandlesFinishedMissingNodeInvalidTagsExternalLinksAndAssigneeNames() {
        long tenant = 10015L;
        long user = 9001L;
        StatusNodeDO inProgress = new StatusNodeDO();
        inProgress.setId(10L);
        inProgress.setName("Developing");
        inProgress.setCategory("IN_PROGRESS");
        StatusNodeDO done = new StatusNodeDO();
        done.setId(11L);
        done.setName("Done");
        done.setCategory("DONE");

        WorkitemDO missingNode = workitem(tenant, 40501L, 999L, "HUMAN", 77L, "{not-json");
        WorkitemDO noNode = workitem(tenant, 40502L, 10L, "HUMAN", null, "[]");
        WorkitemDO finished = workitem(tenant, 40503L, 11L, "AGENT", 10064L, "[\"pricing\"]");
        WorkitemDO human = workitem(tenant, 40504L, 10L, "HUMAN", 77L, "[\"pricing\", null, \" \", 12]");
        WorkitemDO humanBlankNick = workitem(tenant, 40505L, 10L, "HUMAN", 78L, null);
        WorkitemDO agent = workitem(tenant, 40506L, 10L, "AGENT", 10064L, "");
        WorkitemDO agentMissing = workitem(tenant, 40507L, 10L, "AGENT", 10065L, "[\"a\"]");
        WorkitemDO running = workitem(tenant, 40508L, 10L, "EXTERNAL", 0L, "[\"b\"]");
        WorkitemDO externalClosed = workitem(tenant, 40509L, 10L, "EXTERNAL", 0L, "[\"c\"]");

        AgentDO worker = new AgentDO();
        worker.setId(10064L);
        worker.setTenantId(tenant);
        worker.setName("Ajin");
        worker.setKind("WORKER");
        worker.setStatus("ONLINE");
        worker.setIsDeleted(0);
        AgentDO deletedAgent = new AgentDO();
        deletedAgent.setId(10066L);
        deletedAgent.setTenantId(tenant);
        deletedAgent.setName("Gone");
        deletedAgent.setKind("WORKER");
        deletedAgent.setStatus("ONLINE");
        deletedAgent.setIsDeleted(1);

        UserDO humanUser = new UserDO();
        humanUser.setId(77L);
        humanUser.setNickname("Owner");
        humanUser.setUsername("owner");
        UserDO blankNickUser = new UserDO();
        blankNickUser.setId(78L);
        blankNickUser.setNickname(" ");
        blankNickUser.setUsername("fallback-name");

        DispatchDO humanDispatch = new DispatchDO();
        humanDispatch.setId(1L);
        humanDispatch.setWorkitemId(40504L);
        humanDispatch.setStatus("RUNNING");
        DispatchDO runningDispatch = new DispatchDO();
        runningDispatch.setId(2L);
        runningDispatch.setWorkitemId(40508L);
        runningDispatch.setStatus("RUNNING");
        DispatchDO orphanDispatch = new DispatchDO();
        orphanDispatch.setId(3L);
        orphanDispatch.setWorkitemId(null);
        orphanDispatch.setStatus("SUCCEEDED");

        ExternalWorkitemLinkDO activeLink = new ExternalWorkitemLinkDO();
        activeLink.setWorkitemId(40504L);
        activeLink.setSourceLifecycle("ACTIVE");
        activeLink.setSourceStatusName("New");
        activeLink.setSyncStatus("OK");
        ExternalWorkitemLinkDO terminalLink = new ExternalWorkitemLinkDO();
        terminalLink.setWorkitemId(40504L);
        terminalLink.setSourceLifecycle("ACTIVE");
        terminalLink.setSourceStatusName("Closed");
        terminalLink.setSyncStatus("OUTDATED");
        ExternalWorkitemLinkDO closedLink = new ExternalWorkitemLinkDO();
        closedLink.setWorkitemId(40509L);
        closedLink.setSourceLifecycle("ACTIVE");
        closedLink.setSourceStatusName("Closed");
        closedLink.setSyncStatus("OUTDATED");
        ExternalWorkitemLinkDO orphanLink = new ExternalWorkitemLinkDO();

        when(agentDao.listByTenant(tenant)).thenReturn(List.of(worker, deletedAgent));
        when(executorService.listAll(tenant, null)).thenReturn(List.of());
        when(executorDao.listAll(tenant, null)).thenReturn(List.of());
        when(dispatchDao.listInFlightByTenant(eq(tenant), anyCollection(), anyInt())).thenReturn(List.of());
        when(workitemDao.listExtended(eq(tenant), isNull(), isNull(), isNull(), anyList(),
                isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(),
                isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), eq(false), eq("UPDATED"), eq(0), anyInt()))
                .thenReturn(List.of(missingNode, noNode, finished, human, humanBlankNick, agent, agentMissing, running, externalClosed));
        when(workitemDao.listPendingHumanRequestWorkitemIds(eq(tenant), anyCollection())).thenReturn(List.of(40504L));
        when(statusNodeDao.listByIds(anyCollection())).thenReturn(List.of(inProgress, done));
        when(userDao.listByIds(anyCollection())).thenReturn(List.of(humanUser, blankNickUser));
        when(dispatchDao.listByWorkitemIds(eq(tenant), anyCollection()))
                .thenReturn(List.of(humanDispatch, runningDispatch, orphanDispatch));
        when(externalWorkitemLinkDao.listByWorkitemIds(eq(tenant), anyCollection()))
                .thenReturn(java.util.Arrays.asList(activeLink, terminalLink, closedLink, orphanLink, null));
        when(quickDecisionService.peekCards(eq(tenant), eq(user), anyList(), anyMap(), anyMap(), anyMap()))
                .thenReturn(java.util.Map.of());

        SnapshotVO snapshot = service.getSnapshot(tenant, user);
        var ids = snapshot.workitems().stream().map(WorkitemEntryVO::id).toList();
        assertFalse(ids.contains(40503L));
        assertFalse(ids.contains(40509L));
        assertTrue(ids.containsAll(List.of(40501L, 40502L, 40504L, 40505L, 40506L, 40507L, 40508L)));
        assertEquals("Owner", snapshot.workitems().stream().filter(w -> w.id() == 40504L).findFirst().orElseThrow().assigneeName());
        assertEquals("fallback-name", snapshot.workitems().stream().filter(w -> w.id() == 40505L).findFirst().orElseThrow().assigneeName());
        assertEquals("Ajin", snapshot.workitems().stream().filter(w -> w.id() == 40506L).findFirst().orElseThrow().assigneeName());
        assertEquals("RUNNING", snapshot.workitems().stream().filter(w -> w.id() == 40508L).findFirst().orElseThrow().executionStatus());
        assertTrue(snapshot.stats().totalWorkitems() >= 7);
    }

    @Test
    void snapshotBuildsExecutorSlotsForOnlineOfflinePlatformAndCapacities() {
        long tenant = 10015L;
        long user = 9001L;
        store.saveConfig(new Config(tenant, true, AutopilotModels.MODE_LIVE, 20, 3, 180, 3,
                true, 3, List.of(10032L), List.of(10032L), ScopeConfig.defaultScope(), user, user, null, null));

        AgentDO worker = new AgentDO();
        worker.setId(10064L);
        worker.setTenantId(tenant);
        worker.setName("Ajin");
        worker.setKind("WORKER");
        worker.setStatus("ONLINE");
        worker.setIsDeleted(0);
        AgentDO platform = new AgentDO();
        platform.setId(10065L);
        platform.setTenantId(tenant);
        platform.setName("Chief");
        platform.setKind("PLATFORM");
        platform.setStatus("ONLINE");
        platform.setIsDeleted(0);

        ExecutorVO e1 = new ExecutorVO();
        e1.setId(10032L);
        e1.setName("exec-1");
        e1.setAgentId(10064L);
        e1.setAgentName("Ajin");
        e1.setStatus("ONLINE");
        ExecutorVO e2 = new ExecutorVO();
        e2.setId(10065L);
        e2.setName("exec-platform");
        e2.setAgentId(10065L);
        e2.setAgentName("Chief");
        e2.setStatus("ONLINE");
        ExecutorVO e3 = new ExecutorVO();
        e3.setId(10066L);
        e3.setName("exec-offline");
        e3.setAgentId(10064L);
        e3.setAgentName("Ajin");
        e3.setStatus("OFFLINE");
        ExecutorVO e4 = new ExecutorVO();
        e4.setId(10067L);
        e4.setName("exec-agentless");
        e4.setStatus("ONLINE");
        ExecutorVO e5 = new ExecutorVO();
        e5.setId(10068L);
        e5.setName("exec-platform-2");
        e5.setAgentId(10065L);
        e5.setStatus("ONLINE");

        ExecutorDO rawOffline = new ExecutorDO();
        rawOffline.setId(10066L);
        rawOffline.setLaunchConfig("{\"maxConcurrentDispatches\":4}");

        DispatchDO d1 = new DispatchDO();
        d1.setId(1L);
        d1.setExecutorId(10032L);
        d1.setAgentId(10064L);
        d1.setWorkitemId(40520L);
        d1.setStatus("RUNNING");
        DispatchDO d2 = new DispatchDO();
        d2.setId(2L);
        d2.setAgentId(10064L);
        d2.setWorkitemId(40521L);
        d2.setStatus("PENDING");
        DispatchDO d3 = new DispatchDO();
        d3.setId(3L);
        d3.setWorkitemId(40522L);
        d3.setStatus("PENDING");

        when(agentDao.listByTenant(tenant)).thenReturn(List.of(worker, platform));
        when(executorService.listAll(tenant, null)).thenReturn(List.of(e1, e2, e3, e4, e5));
        when(executorDao.listAll(tenant, null)).thenReturn(List.of(rawOffline));
        when(dispatchDao.listInFlightByTenant(eq(tenant), anyCollection(), anyInt())).thenReturn(List.of(d1, d2, d3));
        when(presenceManager.capacity(10032L)).thenReturn(2);
        when(presenceManager.capacity(10065L)).thenReturn(0);
        when(presenceManager.capacity(10068L)).thenReturn(0);
        when(presenceManager.capacity(10067L)).thenReturn(-1);
        when(presenceManager.activeConversationTurnIds(10065L)).thenReturn(null);
        when(presenceManager.activeConversationTurnIds(10068L)).thenReturn(Set.of(1L, 2L));
        when(workitemDao.listExtended(eq(tenant), isNull(), isNull(), isNull(), anyList(),
                isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(),
                isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), eq(false), eq("UPDATED"), eq(0), anyInt()))
                .thenReturn(List.of());

        SnapshotVO snapshot = service.getSnapshot(tenant, user);
        assertEquals(5, snapshot.executors().size());
        ExecutorSlotVO exec1 = snapshot.executors().stream().filter(e -> e.id() == 10032L).findFirst().orElseThrow();
        assertEquals(2, exec1.maxConcurrentDispatches());
        assertEquals(2, exec1.activeDispatches());
        assertEquals(0, exec1.idleSlots());
        assertTrue(exec1.monitored());
        assertTrue(exec1.autoStartNew());
        assertTrue(exec1.runningWorkitemIds().containsAll(List.of(40520L, 40521L)));

        ExecutorSlotVO platformSlot = snapshot.executors().stream().filter(e -> e.id() == 10065L).findFirst().orElseThrow();
        assertTrue(platformSlot.platformDecisionOnly());
        assertEquals(0, platformSlot.activeDispatches());

        ExecutorSlotVO offline = snapshot.executors().stream().filter(e -> e.id() == 10066L).findFirst().orElseThrow();
        assertEquals(4, offline.maxConcurrentDispatches());
        assertEquals(0, offline.idleSlots());

        ExecutorSlotVO agentless = snapshot.executors().stream().filter(e -> e.id() == 10067L).findFirst().orElseThrow();
        assertFalse(agentless.monitored());
        assertTrue(agentless.idleSlots() > 0);
        assertEquals(1, snapshot.stats().monitoredExecutors());
        assertTrue(snapshot.agents().stream().anyMatch(a -> a.id() == 10064L && a.online()));

        ExecutorSlotVO platformWithTurns = snapshot.executors().stream().filter(e -> e.id() == 10068L).findFirst().orElseThrow();
        assertEquals(2, platformWithTurns.activeDispatches());
    }

    @Test
    void snapshotUsesStrictWhitelistFastPathAndSqlPushdown() {
        long tenant = 10015L;
        long user = 9001L;
        WorkitemDO active = workitem(tenant, 40520L, 10L, "AGENT", 10064L, null);
        WorkitemDO deleted = workitem(tenant, 40521L, 10L, "AGENT", 10064L, null);
        deleted.setIsDeleted(1);
        StatusNodeDO inProgress = new StatusNodeDO();
        inProgress.setId(10L);
        inProgress.setName("Developing");
        inProgress.setCategory("IN_PROGRESS");
        AgentDO worker = new AgentDO();
        worker.setId(10064L);
        worker.setTenantId(tenant);
        worker.setName("Ajin");
        worker.setKind("WORKER");
        worker.setStatus("ONLINE");
        worker.setIsDeleted(0);

        store.saveConfig(new Config(tenant, true, AutopilotModels.MODE_LIVE, 20, 3, 180, 3,
                true, 3, List.of(), List.of(),
                new ScopeConfig("STRICT", List.of(40520L, 40521L), List.of(), List.of(), null, List.of()),
                user, user, null, null));
        when(workitemDao.listByIds(tenant, List.of(40520L, 40521L))).thenReturn(List.of(active, deleted));
        when(agentDao.listByTenant(tenant)).thenReturn(List.of(worker));
        when(executorService.listAll(tenant, null)).thenReturn(List.of());
        when(executorDao.listAll(tenant, null)).thenReturn(List.of());
        when(dispatchDao.listInFlightByTenant(eq(tenant), anyCollection(), anyInt())).thenReturn(List.of());
        when(statusNodeDao.listByIds(anyCollection())).thenReturn(List.of(inProgress));
        when(dispatchDao.listByWorkitemIds(eq(tenant), anyCollection())).thenReturn(List.of());
        when(workitemDao.listPendingHumanRequestWorkitemIds(eq(tenant), anyCollection())).thenReturn(List.of());
        when(externalWorkitemLinkDao.listByWorkitemIds(eq(tenant), anyCollection())).thenReturn(List.of());
        when(workitemDao.listExtended(eq(tenant), eq("BUG"), isNull(), isNull(), anyList(),
                isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), eq("vpc"), isNull(), eq("pricing"),
                isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), eq(false), eq("UPDATED"), eq(0), anyInt()))
                .thenReturn(List.of());

        SnapshotVO whitelist = service.getSnapshot(tenant, user);
        assertEquals(1, whitelist.workitems().size());
        assertEquals(40520L, whitelist.workitems().get(0).id());
        assertTrue(whitelist.scopeStats().active());
        assertEquals(2L, whitelist.scopeStats().pinnedCount());

        // Strict rules without ids push single-value filters into SQL.
        store.saveConfig(new Config(tenant, true, AutopilotModels.MODE_LIVE, 20, 3, 180, 3,
                true, 3, List.of(), List.of(),
                new ScopeConfig("STRICT", List.of(), List.of("pricing"), List.of("BUG"), 1, List.of("vpc")),
                user, user, null, null));
        service.getSnapshot(tenant, user);
        verify(workitemDao, atLeastOnce()).listExtended(eq(tenant), eq("BUG"), isNull(), isNull(), anyList(),
                isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), eq("vpc"), isNull(), eq("pricing"),
                isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), eq(false), eq("UPDATED"), eq(0), anyInt());
    }

    @Test
    void manualEndpointsMutateGuardsAuditsAndValidateInputs() {
        long tenant = 10015L;
        long user = 9001L;
        stubEmptySnapshot(tenant);
        when(workspaceService.activeAccessLevel(tenant, user)).thenReturn(WorkspaceAccessLevel.READ_WRITE);
        when(workspaceService.activeReadOnlyDomains(tenant, user)).thenReturn(Set.of());
        when(workitemDao.findById(40520L)).thenReturn(null);

        service.setMute(tenant, 40520L, user, new MuteRequest(true, "hold"));
        Guard muted = store.loadGuard(tenant, 40520L);
        assertTrue(muted.muted());
        assertEquals("hold", muted.muteReason());
        assertEquals(user, muted.mutedBy());

        service.setMute(tenant, 40520L, user, new MuteRequest(true, " "));
        assertTrue(store.loadGuard(tenant, 40520L).muted());
        service.setMute(tenant, 40520L, user, null);
        assertFalse(store.loadGuard(tenant, 40520L).muted());

        store.saveGuard(new Guard(tenant, 40520L, false, null, null, new Date(), 3, 9L, 4, true, 2));
        service.resetGuard(tenant, 40520L, user);
        Guard reset = store.loadGuard(tenant, 40520L);
        assertEquals(0, reset.consecutiveAutoCount());
        assertFalse(reset.circuitBroken());
        assertNull(reset.lastDecisionId());

        SnapshotVO pinned = service.togglePin(tenant, 40520L, user, true);
        assertEquals("PRIORITY_FIRST", store.loadConfig(tenant).scope().mode());
        assertEquals(List.of(40520L), store.loadConfig(tenant).scope().workitemIds());
        assertNotNull(pinned.workitems());
        service.togglePin(tenant, 40520L, user, false);
        assertTrue(store.loadConfig(tenant).scope().workitemIds().isEmpty());
        store.saveConfig(new Config(tenant, false, AutopilotModels.MODE_LIVE, 20, 3, 180, 3,
                true, 3, List.of(), List.of(),
                new ScopeConfig("STRICT", List.of(), List.of("tf"), List.of(), null, List.of()),
                user, user, null, null));
        service.togglePin(tenant, 40520L, user, true);
        assertEquals("STRICT", store.loadConfig(tenant).scope().mode());
        assertEquals(List.of(40520L), store.loadConfig(tenant).scope().workitemIds());

        BizException invalidDecision = assertThrows(BizException.class,
                () -> service.manualApply(tenant, 40520L, user, new ApplyOptionRequest(0L, 1, "option", 0, null, null)));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), invalidDecision.getCode());

        service.manualApply(tenant, 40520L, user, new ApplyOptionRequest(9L, 2, null, 1, null, 10064L));
        verify(quickDecisionService).act(eq(tenant), eq(40520L), eq(user), argThat(cmd ->
                cmd.id() == 9L && cmd.revision() == 2 && "option".equals(cmd.action()) && cmd.option() == 1));

        when(quickDecisionService.card(tenant, 40520L, user, null, true))
                .thenReturn(new QuickDecisionService.Card(9L, 2, "READY", "PROGRESS", "q",
                        List.of(), true, null, null, null, "AUTO_AGENT", false, null, null));
        service.manualPrepareCard(tenant, 40520L, user, true);
        verify(quickDecisionService).act(eq(tenant), eq(40520L), eq(user), argThat(cmd -> "clarify".equals(cmd.action())));
        when(quickDecisionService.card(tenant, 40520L, user, null, true))
                .thenReturn(new QuickDecisionService.Card(9L, 2, "QUEUED", "PROGRESS", "q",
                        List.of(), true, null, null, null, "AUTO_AGENT", false, null, null));
        service.manualPrepareCard(tenant, 40520L, user, true);
        service.manualPrepareCard(tenant, 40520L, user, false);
        verify(quickDecisionService, times(2)).card(tenant, 40520L, user, null, false);

        AgentDO agent = new AgentDO();
        agent.setId(10064L);
        agent.setTenantId(tenant);
        agent.setName("Ajin");
        agent.setIsDeleted(0);
        when(agentDao.findById(10064L)).thenReturn(agent);
        BizException invalidInstruct = assertThrows(BizException.class,
                () -> service.manualCustomInstruct(tenant, 40520L, user, new CustomInstructRequest(0L, "x", null, null, null, false)));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), invalidInstruct.getCode());
        assertThrows(BizException.class,
                () -> service.manualCustomInstruct(tenant, 40520L, user, null));
        when(agentDao.findById(10065L)).thenReturn(null);
        BizException missingAgent = assertThrows(BizException.class,
                () -> service.manualCustomInstruct(tenant, 40520L, user,
                        new CustomInstructRequest(10065L, "x", null, null, null, false)));
        assertEquals(ErrorCode.AGENT_NOT_FOUND.getCode(), missingAgent.getCode());
        AgentDO foreign = new AgentDO();
        foreign.setId(10066L);
        foreign.setTenantId(99L);
        foreign.setName("Foreign");
        foreign.setIsDeleted(0);
        when(agentDao.findById(10066L)).thenReturn(foreign);
        assertThrows(BizException.class,
                () -> service.manualCustomInstruct(tenant, 40520L, user,
                        new CustomInstructRequest(10066L, "x", null, null, null, false)));

        service.manualCustomInstruct(tenant, 40520L, user,
                new CustomInstructRequest(10064L, "@Ajin already mentions", null, null, null, true));
        verify(guidanceService).addCommentWithInteraction(tenant, 40520L, "@Ajin already mentions",
                List.of(), List.of(10064L), user);

        service.manualCustomInstruct(tenant, 40520L, user,
                new CustomInstructRequest(10064L, "Use quick decision", 9L, 2, "PROGRESS", false));
        verify(quickDecisionService).act(eq(tenant), eq(40520L), eq(user),
                argThat(cmd -> "custom".equals(cmd.action()) && "@Ajin Use quick decision".equals(cmd.text())));
    }

    @Test
    void manualStartCoversStarterSelectionAndSkippedResult() {
        long tenant = 10015L;
        long user = 9001L;
        AgentDO agent = new AgentDO();
        agent.setId(10064L);
        agent.setTenantId(tenant);
        agent.setName("Ajin");
        agent.setKind("WORKER");
        agent.setStatus("ONLINE");
        agent.setIsDeleted(0);
        ExecutorVO execVo = new ExecutorVO();
        execVo.setId(10032L);
        execVo.setName("mac-mini-ajin");
        execVo.setAgentId(10064L);
        execVo.setAgentName("Ajin");
        execVo.setStatus("ONLINE");
        execVo.setSquadIds(List.of(2001L));
        execVo.setSquadNames(List.of("Pricing Squad"));
        WorkitemDO item = workitem(tenant, 40520L, 10L, "EXTERNAL", 0L, null);

        when(workspaceService.activeAccessLevel(tenant, user)).thenReturn(WorkspaceAccessLevel.READ_WRITE);
        when(workspaceService.activeReadOnlyDomains(tenant, user)).thenReturn(Set.of());
        when(agentDao.listByTenant(tenant)).thenReturn(List.of(agent));
        when(executorService.listAll(tenant, null)).thenReturn(List.of(execVo));
        when(executorDao.listAll(tenant, null)).thenReturn(List.of());
        when(dispatchDao.listInFlightByTenant(eq(tenant), anyCollection(), anyInt())).thenReturn(List.of());
        when(presenceManager.capacity(10032L)).thenReturn(2);
        when(workitemDao.listExtended(eq(tenant), isNull(), isNull(), isNull(), anyList(),
                isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(),
                isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), eq(false), eq("UPDATED"), eq(0), anyInt()))
                .thenReturn(List.of(item));
        when(statusNodeDao.listByIds(anyCollection())).thenReturn(List.of());
        when(dispatchDao.listByWorkitemIds(eq(tenant), anyCollection())).thenReturn(List.of());
        when(workitemDao.listPendingHumanRequestWorkitemIds(eq(tenant), anyCollection())).thenReturn(List.of());
        when(externalWorkitemLinkDao.listByWorkitemIds(eq(tenant), anyCollection())).thenReturn(List.of());
        when(workitemDao.findById(40520L)).thenReturn(item);
        when(workitemStartService.start(tenant, 40520L, 2001L, 10064L, user))
                .thenReturn(new WorkitemStartService.StartResult(true, "START_REQUESTED", null))
                .thenReturn(new WorkitemStartService.StartResult(false, "ALREADY_STARTED", null))
                .thenReturn(new WorkitemStartService.StartResult(true, "START_REQUESTED", null))
                .thenReturn(new WorkitemStartService.StartResult(true, "START_REQUESTED", null));
        when(workitemStartService.start(tenant, 40520L, 2001L, 999L, user))
                .thenReturn(new WorkitemStartService.StartResult(true, "START_REQUESTED", null));

        service.manualStart(tenant, 40520L, user, null);
        service.manualStart(tenant, 40520L, user, new StartWorkitemRequest(10064L, 2001L));
        service.manualStart(tenant, 40520L, user, new StartWorkitemRequest(null, 2001L));
        service.manualStart(tenant, 40520L, user, new StartWorkitemRequest(10064L, null));
        service.manualStart(tenant, 40520L, user, new StartWorkitemRequest(999L, null));
        verify(workitemStartService, times(4)).start(tenant, 40520L, 2001L, 10064L, user);
        verify(workitemStartService, times(1)).start(tenant, 40520L, 2001L, 999L, user);
    }

    @Test
    void runTickCoversNoOperatorSyncOnlyAndDispatchFailureBranches() {
        long tenant = 10015L;
        long user = 9001L;

        TickSummary noOperator = service.runTick(tenant, null, "scheduled", true);
        assertEquals("NO_OPERATOR", noOperator.note());

        store.saveConfig(new Config(tenant, true, AutopilotModels.MODE_LIVE, 20, 3, 180, 3,
                true, 3, List.of(), List.of(), ScopeConfig.defaultScope(), user, user, null, null));
        stubEmptySnapshot(tenant);
        TickSummary syncOnly = service.runTick(tenant, null, "sync", false);
        assertEquals("SYNC_ONLY", syncOnly.note());
        assertEquals(0, syncOnly.dispatched());
    }

    @Test
    void recheckHumanDecisionsTriggersClarifyForHumanDecisionCards() {
        long tenant = 10015L;
        long user = 9001L;
        AgentDO agent = new AgentDO();
        agent.setId(10064L);
        agent.setTenantId(tenant);
        agent.setName("Ajin");
        agent.setKind("WORKER");
        agent.setStatus("ONLINE");
        agent.setIsDeleted(0);
        ExecutorVO execVo = new ExecutorVO();
        execVo.setId(10032L);
        execVo.setName("mac-mini-ajin");
        execVo.setAgentId(10064L);
        execVo.setAgentName("Ajin");
        execVo.setStatus("ONLINE");
        execVo.setSquadIds(List.of(2001L));
        StatusNodeDO inProgressNode = new StatusNodeDO();
        inProgressNode.setId(10L);
        inProgressNode.setName("Developing");
        inProgressNode.setCategory("IN_PROGRESS");
        WorkitemDO item = workitem(tenant, 40520L, 10L, "AGENT", 10064L, null);
        DispatchDO prev = new DispatchDO();
        prev.setId(8001L);
        prev.setWorkitemId(40520L);
        prev.setAgentId(10064L);
        prev.setStatus("SUCCEEDED");
        var option = new DecisionSuggestions.Option("Review", "Review manually", "Safe", null, 10064L, "Ajin", "AGENT");
        var humanCard = new QuickDecisionService.Card(7001L, 1, "READY", "PROGRESS", "Needs human",
                List.of(option), true, new QuickDecisionService.Worker(10064L, "Ajin"),
                null, null, "HUMAN_DECISION", false, 0, "Needs approval");

        store.saveConfig(new Config(tenant, true, AutopilotModels.MODE_LIVE, 20, 3, 180, 3,
                true, 3, List.of(10032L), List.of(10032L), ScopeConfig.defaultScope(), user, user, null, null));
        when(agentDao.listByTenant(tenant)).thenReturn(List.of(agent));
        when(executorService.listAll(tenant, null)).thenReturn(List.of(execVo));
        when(executorDao.listAll(tenant, null)).thenReturn(List.of());
        when(dispatchDao.listInFlightByTenant(eq(tenant), anyCollection(), anyInt())).thenReturn(List.of());
        when(presenceManager.capacity(10032L)).thenReturn(2);
        when(workitemDao.listExtended(eq(tenant), isNull(), isNull(), isNull(), anyList(),
                isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(),
                isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), eq(false), eq("UPDATED"), eq(0), anyInt()))
                .thenReturn(List.of(item));
        when(statusNodeDao.listByIds(anyCollection())).thenReturn(List.of(inProgressNode));
        when(dispatchDao.listByWorkitemIds(eq(tenant), anyCollection())).thenReturn(List.of(prev));
        when(workitemDao.listPendingHumanRequestWorkitemIds(eq(tenant), anyCollection())).thenReturn(List.of());
        when(externalWorkitemLinkDao.listByWorkitemIds(eq(tenant), anyCollection())).thenReturn(List.of());
        when(quickDecisionService.peekCards(eq(tenant), eq(user), anyList(), anyMap(), anyMap(), anyMap()))
                .thenReturn(java.util.Map.of(40520L, humanCard));

        service.recheckHumanDecisions(tenant, user, 100);
        verify(quickDecisionService).act(eq(tenant), eq(40520L), eq(user),
                argThat(cmd -> cmd.id() == 7001L && "clarify".equals(cmd.action())));
    }

    @Test
    void runTickCoversDispatchStartPrepareAndReviveBranches() {
        long tenant = 10015L;
        long user = 9001L;
        AgentDO worker = new AgentDO();
        worker.setId(10064L); worker.setTenantId(tenant); worker.setName("Ajin"); worker.setKind("WORKER");
        worker.setStatus("ONLINE"); worker.setIsDeleted(0);
        AgentDO platformAgent = new AgentDO();
        platformAgent.setId(10065L); platformAgent.setTenantId(tenant); platformAgent.setName("Chief"); platformAgent.setKind("PLATFORM");
        platformAgent.setStatus("ONLINE"); platformAgent.setIsDeleted(0);

        ExecutorVO workerExec = new ExecutorVO();
        workerExec.setId(10032L); workerExec.setName("worker-exec"); workerExec.setAgentId(10064L); workerExec.setAgentName("Ajin");
        workerExec.setStatus("ONLINE"); workerExec.setSquadIds(List.of(2001L)); workerExec.setSquadNames(List.of("Pricing"));
        ExecutorVO platformExec = new ExecutorVO();
        platformExec.setId(10065L); platformExec.setName("platform-exec"); platformExec.setAgentId(10065L); platformExec.setAgentName("Chief");
        platformExec.setStatus("ONLINE"); platformExec.setSquadIds(List.of()); platformExec.setSquadNames(List.of());
        ExecutorVO offlineExec = new ExecutorVO();
        offlineExec.setId(10066L); offlineExec.setName("offline"); offlineExec.setAgentId(10064L); offlineExec.setStatus("OFFLINE");
        ExecutorVO agentlessExec = new ExecutorVO();
        agentlessExec.setId(10067L); agentlessExec.setName("agentless"); agentlessExec.setStatus("ONLINE");

        StatusNodeDO inProgress = new StatusNodeDO();
        inProgress.setId(10L); inProgress.setName("Developing"); inProgress.setCategory("IN_PROGRESS");
        StatusNodeDO initNode = new StatusNodeDO();
        initNode.setId(11L); initNode.setName("Todo"); initNode.setCategory("INIT");

        WorkitemDO autoOk = workitem(tenant, 41001L, 10L, "AGENT", 10064L, null);
        WorkitemDO autoFail = workitem(tenant, 41002L, 10L, "AGENT", 10064L, null);
        WorkitemDO autoNoTarget = workitem(tenant, 41003L, 10L, "EXTERNAL", 0L, null);
        WorkitemDO idleOk = workitem(tenant, 41004L, 10L, "AGENT", 10064L, null);
        WorkitemDO idleFail = workitem(tenant, 41005L, 10L, "AGENT", 10064L, null);
        WorkitemDO revive = workitem(tenant, 41006L, 10L, "AGENT", 10064L, null);
        WorkitemDO newOk = workitem(tenant, 41007L, 11L, "EXTERNAL", 0L, null);
        WorkitemDO newThrow = workitem(tenant, 41008L, 11L, "EXTERNAL", 0L, null);
        WorkitemDO newSkip = workitem(tenant, 41009L, 11L, "EXTERNAL", 0L, null);
        List<WorkitemDO> allItems = List.of(autoOk, autoFail, autoNoTarget, idleOk, idleFail, revive, newOk, newThrow, newSkip);

        var autoOption = new DecisionSuggestions.Option("Run", "Continue", "Fast", null, 10064L, "Ajin", "AGENT");
        var autoCard = new QuickDecisionService.Card(7001L, 1, "READY", "PROGRESS", "Ready",
                List.of(autoOption), true, new QuickDecisionService.Worker(10064L, "Ajin"),
                null, null, "AUTO_AGENT", true, 0, null);
        var autoNoTargetOption = new DecisionSuggestions.Option("Run", "Continue", "Fast", null, null, null, "AGENT");
        var autoNoTargetCard = new QuickDecisionService.Card(7002L, 1, "READY", "PROGRESS", "Ready",
                List.of(autoNoTargetOption), true, null, null, null, "AUTO_AGENT", true, 0, null);
        var idleCard = new QuickDecisionService.Card(0L, 0, "IDLE", "PROGRESS", null,
                List.of(), true, new QuickDecisionService.Worker(10064L, "Ajin"), null, null, null, false, null, null);
        var unavailableCard = new QuickDecisionService.Card(7006L, 1, "UNAVAILABLE", "PROGRESS", "Stale",
                List.of(autoOption), true, new QuickDecisionService.Worker(10064L, "Ajin"),
                null, null, null, false, null, "blocked");

        store.saveConfig(new Config(tenant, true, AutopilotModels.MODE_LIVE, 20, 10, 0, 2,
                true, 5, List.of(10032L), List.of(10032L), ScopeConfig.defaultScope(), user, user, null, null));
        when(workspaceService.activeAccessLevel(tenant, user)).thenReturn(WorkspaceAccessLevel.READ_WRITE);
        when(workspaceService.activeReadOnlyDomains(tenant, user)).thenReturn(Set.of());
        when(agentDao.listByTenant(tenant)).thenReturn(List.of(worker, platformAgent));
        when(executorService.listAll(tenant, null)).thenReturn(List.of(workerExec, platformExec, offlineExec, agentlessExec));
        when(executorDao.listAll(tenant, null)).thenReturn(List.of());
        when(dispatchDao.listInFlightByTenant(eq(tenant), anyCollection(), anyInt())).thenReturn(List.of());
        when(presenceManager.capacity(10032L)).thenReturn(10);
        when(presenceManager.capacity(10065L)).thenReturn(2);
        when(workitemDao.listExtended(eq(tenant), isNull(), isNull(), isNull(), anyList(),
                isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(),
                isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), eq(false), eq("UPDATED"), eq(0), anyInt()))
                .thenReturn(allItems);
        when(statusNodeDao.listByIds(anyCollection())).thenReturn(List.of(inProgress, initNode));
        when(dispatchDao.listByWorkitemIds(eq(tenant), anyCollection())).thenReturn(List.of());
        when(workitemDao.listPendingHumanRequestWorkitemIds(eq(tenant), anyCollection())).thenReturn(List.of());
        when(externalWorkitemLinkDao.listByWorkitemIds(eq(tenant), anyCollection())).thenReturn(List.of());
        when(quickDecisionService.peekCards(eq(tenant), eq(user), anyList(), anyMap(), anyMap(), anyMap()))
                .thenReturn(java.util.Map.of(
                        41001L, autoCard, 41002L, autoCard, 41003L, autoNoTargetCard,
                        41004L, idleCard, 41005L, idleCard, 41006L, unavailableCard));
        lenient().doThrow(new RuntimeException("dispatch boom")).when(quickDecisionService)
                .act(eq(tenant), eq(41002L), eq(user), any());
        lenient().doThrow(new RuntimeException("prepare boom")).when(quickDecisionService)
                .card(eq(tenant), eq(41005L), eq(user), isNull(), eq(false));
        when(workitemStartService.start(tenant, 41007L, 2001L, 10064L, user))
                .thenReturn(new WorkitemStartService.StartResult(true, "STARTED", null));
        when(workitemStartService.start(tenant, 41008L, 2001L, 10064L, user))
                .thenThrow(new RuntimeException("start boom"));
        when(workitemStartService.start(tenant, 41009L, 2001L, 10064L, user))
                .thenReturn(new WorkitemStartService.StartResult(false, "ALREADY", null));

        store.saveGuard(new Guard(tenant, 41001L, false, null, null, null, null, null, 1, false, 0));

        TickSummary first = service.runTick(tenant, null, "scheduled", true);
        assertEquals("OK", first.note());
        assertEquals(1, first.dispatched());
        assertEquals(1, first.startedNew());
        assertTrue(first.preparedCards() >= 2);
        assertTrue(first.skipped() >= 3);
        assertTrue(store.loadGuard(tenant, 41001L).circuitBroken());
        verify(quickDecisionService, times(1)).act(eq(tenant), eq(41006L), eq(user), any());

        TickSummary second = service.runTick(tenant, null, "scheduled", true);
        assertEquals("OK", second.note());
        assertEquals(0, second.dispatched());
        // Unavailable revive respects the cooldown window across ticks.
        verify(quickDecisionService, times(1)).act(eq(tenant), eq(41006L), eq(user), any());
        verify(quickDecisionService, times(2)).card(tenant, 41004L, user, null, false);
        verify(quickDecisionService, times(2)).card(tenant, 41005L, user, null, false);
    }

    @Test
    void manualEdgeBranchesCoverValidationTitleAndDirectCommentPaths() {
        long tenant = 10016L;
        long user = 9001L;
        stubEmptySnapshot(tenant);
        when(workspaceService.activeAccessLevel(tenant, user)).thenReturn(WorkspaceAccessLevel.READ_WRITE);
        when(workspaceService.activeReadOnlyDomains(tenant, user)).thenReturn(Set.of());

        service.updateConfig(tenant, user, new UpdateConfigRequest(null, null, null, null, null, null, null, null, null, null, null));
        assertEquals(user, store.loadConfig(tenant).operatorUserId());
        service.updateConfig(tenant, user, new UpdateConfigRequest(null, null, null, null, null, null, null, null, null, null, null));
        assertEquals(user, store.loadConfig(tenant).operatorUserId());

        assertThrows(BizException.class, () -> service.manualApply(tenant, 40520L, user, null));
        WorkitemDO item = workitem(tenant, 40520L, 10L, "AGENT", 10064L, null);
        when(workitemDao.findById(40520L)).thenReturn(item);
        service.manualApply(tenant, 40520L, user, new ApplyOptionRequest(9L, 2, " ", null, null, null));
        verify(quickDecisionService).act(eq(tenant), eq(40520L), eq(user),
                argThat(cmd -> "option".equals(cmd.action())));

        service.setMute(tenant, 40520L, user, new MuteRequest(true, "hold"));

        AgentDO agent = new AgentDO();
        agent.setId(10064L); agent.setTenantId(tenant); agent.setName("Ajin"); agent.setIsDeleted(0);
        when(agentDao.findById(10064L)).thenReturn(agent);
        service.manualCustomInstruct(tenant, 40520L, user,
                new CustomInstructRequest(10064L, "@Ajin via comment", 9L, 2, "APPROVAL", false));
        verify(guidanceService).addCommentWithInteraction(tenant, 40520L, "@Ajin via comment",
                List.of(), List.of(10064L), user);

        when(quickDecisionService.card(tenant, 40520L, user, null, true))
                .thenReturn(new QuickDecisionService.Card(0L, 0, "IDLE", "PROGRESS", null,
                        List.of(), false, null, null, null, null, false, null, null));
        service.manualPrepareCard(tenant, 40520L, user, true);
        when(quickDecisionService.card(tenant, 40520L, user, null, true))
                .thenReturn(new QuickDecisionService.Card(9L, 2, "GENERATING", "PROGRESS", "q",
                        List.of(), true, null, null, null, "AUTO_AGENT", false, null, null));
        service.manualPrepareCard(tenant, 40520L, user, true);
        when(quickDecisionService.card(tenant, 40520L, user, null, true)).thenReturn(null);
        service.manualPrepareCard(tenant, 40520L, user, true);
        verify(quickDecisionService, times(3)).card(tenant, 40520L, user, null, false);

        service.recheckHumanDecisions(tenant, user, 0);
        TickSummary noUser = service.runTick(tenant, null, "sync", false);
        assertEquals("SYNC_ONLY", noUser.note());
        TickSummary explicit = service.runTick(tenant, user, "manual-sync", false);
        assertEquals("SYNC_ONLY", explicit.note());
    }

    @Test
    void snapshotCoversEveryClassificationAndStatsBucket() {
        long tenant = 10015L;
        long user = 9001L;
        AgentDO worker = new AgentDO();
        worker.setId(10064L); worker.setTenantId(tenant); worker.setName("Ajin"); worker.setKind("WORKER");
        worker.setStatus("ONLINE"); worker.setIsDeleted(0);
        AgentDO platformAgent = new AgentDO();
        platformAgent.setId(10065L); platformAgent.setTenantId(tenant); platformAgent.setName("Chief"); platformAgent.setKind("PLATFORM");
        platformAgent.setStatus("ONLINE"); platformAgent.setIsDeleted(0);
        ExecutorVO workerExec = new ExecutorVO();
        workerExec.setId(10032L); workerExec.setName("worker-exec"); workerExec.setAgentId(10064L); workerExec.setAgentName("Ajin");
        workerExec.setStatus("ONLINE"); workerExec.setSquadIds(List.of(2001L)); workerExec.setSquadNames(List.of("Pricing"));
        ExecutorVO platformExec = new ExecutorVO();
        platformExec.setId(10065L); platformExec.setName("platform-exec"); platformExec.setAgentId(10065L); platformExec.setAgentName("Chief");
        platformExec.setStatus("ONLINE"); platformExec.setSquadIds(List.of()); platformExec.setSquadNames(List.of());
        ExecutorVO offlineExec = new ExecutorVO();
        offlineExec.setId(10066L); offlineExec.setName("offline"); offlineExec.setAgentId(10064L); offlineExec.setStatus("OFFLINE");
        ExecutorVO agentlessExec = new ExecutorVO();
        agentlessExec.setId(10067L); agentlessExec.setName("agentless"); agentlessExec.setStatus("ONLINE");

        StatusNodeDO inProgress = new StatusNodeDO();
        inProgress.setId(10L); inProgress.setName("Developing"); inProgress.setCategory("IN_PROGRESS");
        StatusNodeDO initNode = new StatusNodeDO();
        initNode.setId(11L); initNode.setName("Todo"); initNode.setCategory("INIT");

        List<WorkitemDO> items = new ArrayList<>();
        for (long id = 42001L; id <= 42010L; id++) {
            items.add(workitem(tenant, id, id == 42004L ? 11L : 10L,
                    id == 42004L ? "EXTERNAL" : "AGENT", id == 42004L ? 0L : 10064L, null));
        }
        var agentOption = new DecisionSuggestions.Option("Go", "run", "fast", null, 10064L, "Ajin", "AGENT");
        var humanOption = new DecisionSuggestions.Option("Human", "do", "slow", null, null, null, "HUMAN");
        var receiver = new QuickDecisionService.Worker(10064L, "Ajin");
        var autoCard = new QuickDecisionService.Card(7001L, 1, "READY", "PROGRESS", "Q", List.of(agentOption), true, receiver, null, null, "AUTO_AGENT", true, 0, null);
        var humanDecisionCard = new QuickDecisionService.Card(7002L, 1, "READY", "PROGRESS", "Q", List.of(agentOption), true, receiver, null, null, "HUMAN_DECISION", false, 0, null);
        var humanActionCard = new QuickDecisionService.Card(7003L, 1, "READY", "PROGRESS", "Q", List.of(humanOption), true, receiver, null, null, "AUTO_AGENT", true, 0, null);
        var idleCard = new QuickDecisionService.Card(7005L, 1, "IDLE", "PROGRESS", null, List.of(), true, receiver, null, null, null, false, null, null);
        var queuedCard = new QuickDecisionService.Card(7006L, 1, "QUEUED", "PROGRESS", "Q", List.of(), true, receiver, null, null, null, false, null, null);
        var unavailableCard = new QuickDecisionService.Card(7007L, 1, "UNAVAILABLE", "PROGRESS", "Q", List.of(), true, receiver, null, null, null, false, null, null);
        var mutedCard = new QuickDecisionService.Card(7009L, 1, "READY", "PROGRESS", "Q", List.of(agentOption), true, receiver, null, null, "HUMAN_DECISION", false, 0, null);
        var circuitCard = new QuickDecisionService.Card(7010L, 1, "READY", "PROGRESS", "Q", List.of(agentOption), true, receiver, null, null, "AUTO_AGENT", true, 0, null);

        DispatchDO running = new DispatchDO();
        running.setId(900L); running.setTenantId(tenant); running.setWorkitemId(42008L); running.setAgentId(10064L); running.setStatus("RUNNING");
        DispatchDO mutedRunning = new DispatchDO();
        mutedRunning.setId(901L); mutedRunning.setTenantId(tenant); mutedRunning.setWorkitemId(42009L); mutedRunning.setAgentId(10064L); mutedRunning.setExecutorId(10032L); mutedRunning.setStatus("RUNNING");
        DispatchDO outOfScopeRunning = new DispatchDO();
        outOfScopeRunning.setId(902L); outOfScopeRunning.setTenantId(tenant); outOfScopeRunning.setWorkitemId(49999L); outOfScopeRunning.setAgentId(10064L); outOfScopeRunning.setExecutorId(10032L); outOfScopeRunning.setStatus("ACKED");
        DispatchDO outOfScopeSecond = new DispatchDO();
        outOfScopeSecond.setId(903L); outOfScopeSecond.setTenantId(tenant); outOfScopeSecond.setWorkitemId(49999L); outOfScopeSecond.setAgentId(10064L); outOfScopeSecond.setStatus("PENDING");
        DispatchDO interaction = new DispatchDO();
        interaction.setId(904L); interaction.setTenantId(tenant); interaction.setWorkitemId(49998L); interaction.setAgentId(10064L); interaction.setExecutorId(10032L); interaction.setStatus("RUNNING"); interaction.setResumeMode("COMMENT_INTERACTION");

        store.saveConfig(new Config(tenant, true, AutopilotModels.MODE_LIVE, 20, 3, 180, 3, true, 3,
                List.of(10032L), List.of(10032L), ScopeConfig.defaultScope(), user, user, null, null));
        store.saveGuard(new Guard(tenant, 42009L, true, "hold", user, null, null, null, 0, false, 0));
        store.saveGuard(new Guard(tenant, 42010L, false, null, null, null, null, null, 3, false, 0));

        when(agentDao.listByTenant(tenant)).thenReturn(List.of(worker, platformAgent));
        when(executorService.listAll(tenant, null)).thenReturn(List.of(workerExec, platformExec));
        when(executorDao.listAll(tenant, null)).thenReturn(List.of());
        when(dispatchDao.listInFlightByTenant(eq(tenant), anyCollection(), anyInt()))
                .thenReturn(List.of(running, mutedRunning, outOfScopeRunning, outOfScopeSecond, interaction));
        when(presenceManager.capacity(10032L)).thenReturn(5);
        when(presenceManager.capacity(10065L)).thenReturn(2);
        when(workitemDao.listExtended(eq(tenant), isNull(), isNull(), isNull(), anyList(),
                isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(),
                isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), eq(false), eq("UPDATED"), eq(0), anyInt()))
                .thenReturn(items);
        when(statusNodeDao.listByIds(anyCollection())).thenReturn(List.of(inProgress, initNode));
        when(dispatchDao.listByWorkitemIds(eq(tenant), anyCollection())).thenReturn(List.of(running, mutedRunning));
        when(workitemDao.listPendingHumanRequestWorkitemIds(eq(tenant), anyCollection())).thenReturn(List.of());
        when(externalWorkitemLinkDao.listByWorkitemIds(eq(tenant), anyCollection())).thenReturn(List.of());
        when(quickDecisionService.peekCards(eq(tenant), eq(user), anyList(), anyMap(), anyMap(), anyMap()))
                .thenReturn(java.util.Map.of(
                        42001L, autoCard, 42002L, humanDecisionCard, 42003L, humanActionCard,
                        42005L, idleCard, 42006L, queuedCard, 42007L, unavailableCard,
                        42009L, mutedCard, 42010L, circuitCard));

        SnapshotVO snapshot = service.getSnapshot(tenant, user);
        java.util.Map<Long, WorkitemEntryVO> byId = snapshot.workitems().stream()
                .collect(Collectors.toMap(WorkitemEntryVO::id, w -> w));
        assertEquals(AutopilotModels.CLS_AUTO_READY, byId.get(42001L).classification());
        assertEquals(AutopilotModels.CLS_HUMAN_DECISION, byId.get(42002L).classification());
        assertEquals(AutopilotModels.CLS_HUMAN_ACTION, byId.get(42003L).classification());
        assertEquals(AutopilotModels.CLS_NEW_UNSTARTED, byId.get(42004L).classification());
        assertEquals(AutopilotModels.CLS_IDLE_NEEDS_GEN, byId.get(42005L).classification());
        assertEquals(AutopilotModels.CLS_GENERATING, byId.get(42006L).classification());
        assertEquals(AutopilotModels.CLS_UNAVAILABLE, byId.get(42007L).classification());
        assertEquals(AutopilotModels.CLS_RUNNING, byId.get(42008L).classification());
        assertEquals(AutopilotModels.CLS_MUTED, byId.get(42009L).classification());
        assertEquals(AutopilotModels.CLS_CIRCUIT_BROKEN, byId.get(42010L).classification());
        StatsVO stats = snapshot.stats();
        assertEquals(1, stats.autoReady());
        assertEquals(1, stats.newUnstarted());
        assertEquals(1, stats.humanDecision());
        assertEquals(1, stats.humanAction());
        assertEquals(1, stats.idleNeedsGen());
        assertEquals(1, stats.generating());
        assertEquals(1, stats.unavailable());
        assertEquals(1, stats.running());
        assertEquals(1, stats.muted());
        assertEquals(1, stats.circuitBroken());
        assertEquals(AutopilotModels.CLS_RUNNING, byId.get(42009L).mutedFrom());
        // Workspace-wide executing workitems split into in-scope running, out-of-scope and long-term follow-up;
        // duplicate dispatches collapse per workitem and interaction dispatches are excluded.
        assertEquals(1, stats.runningInScope());
        assertEquals(1, stats.runningMuted());
        assertEquals(1, stats.runningOutOfScope());
        assertEquals(3, stats.workspaceRunning());
    }

    @Test
    void manualStartCoversExplicitRequestFieldsAndMissingSquadExecutor() {
        long tenant = 10017L;
        long user = 9001L;
        when(workspaceService.activeAccessLevel(tenant, user)).thenReturn(WorkspaceAccessLevel.READ_WRITE);
        when(workspaceService.activeReadOnlyDomains(tenant, user)).thenReturn(Set.of());
        AgentDO agent = new AgentDO();
        agent.setId(10064L); agent.setTenantId(tenant); agent.setName("Ajin"); agent.setKind("WORKER");
        agent.setStatus("ONLINE"); agent.setIsDeleted(0);
        ExecutorVO noSquadExec = new ExecutorVO();
        noSquadExec.setId(10033L); noSquadExec.setName("no-squad"); noSquadExec.setAgentId(10064L);
        noSquadExec.setAgentName("Ajin"); noSquadExec.setStatus("ONLINE");
        noSquadExec.setSquadIds(List.of()); noSquadExec.setSquadNames(List.of());
        when(agentDao.listByTenant(tenant)).thenReturn(List.of(agent));
        when(executorService.listAll(tenant, null)).thenReturn(List.of(noSquadExec));
        when(executorDao.listAll(tenant, null)).thenReturn(List.of());
        when(dispatchDao.listInFlightByTenant(eq(tenant), anyCollection(), anyInt())).thenReturn(List.of());
        when(presenceManager.capacity(10033L)).thenReturn(0);
        BizException noStarter = assertThrows(BizException.class,
                () -> service.manualStart(tenant, 40520L, user, new StartWorkitemRequest(null, 2001L)));
        assertEquals(ErrorCode.CONFLICT.getCode(), noStarter.getCode());
        verifyNoInteractions(workitemStartService);
    }

    @Test
    void snapshotStrictScopeCountsOutOfScopeItems() {
        long tenant = 10018L;
        long user = 9001L;
        AgentDO agent = new AgentDO();
        agent.setId(10064L); agent.setTenantId(tenant); agent.setName("Ajin"); agent.setKind("WORKER");
        agent.setStatus("ONLINE"); agent.setIsDeleted(0);
        StatusNodeDO node = new StatusNodeDO();
        node.setId(10L); node.setName("Developing"); node.setCategory("IN_PROGRESS");
        WorkitemDO inScope = workitem(tenant, 40520L, 10L, "AGENT", 10064L, null);
        inScope.setTitle("VPC pricing work");
        inScope.setTags("[\"pricing\"]");
        inScope.setPriority(1);
        WorkitemDO outScope = workitem(tenant, 40521L, 10L, "AGENT", 10064L, null);
        outScope.setTitle("Other work");
        outScope.setTags("[\"unrelated\"]");
        outScope.setPriority(3);
        store.saveConfig(new Config(tenant, true, AutopilotModels.MODE_LIVE, 20, 3, 180, 3, true, 3,
                List.of(), List.of(),
                new ScopeConfig("STRICT", List.of(), List.of("pricing", "other"), List.of(), null, List.of()),
                user, user, null, null));
        when(agentDao.listByTenant(tenant)).thenReturn(List.of(agent));
        when(executorService.listAll(tenant, null)).thenReturn(List.of());
        when(executorDao.listAll(tenant, null)).thenReturn(List.of());
        when(dispatchDao.listInFlightByTenant(eq(tenant), anyCollection(), anyInt())).thenReturn(List.of());
        when(workitemDao.listExtended(eq(tenant), isNull(), isNull(), isNull(), anyList(),
                isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(),
                isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), eq(false), eq("UPDATED"), eq(0), anyInt()))
                .thenReturn(List.of(inScope, outScope));
        when(statusNodeDao.listByIds(anyCollection())).thenReturn(List.of(node));
        when(dispatchDao.listByWorkitemIds(eq(tenant), anyCollection())).thenReturn(List.of());
        when(workitemDao.listPendingHumanRequestWorkitemIds(eq(tenant), anyCollection())).thenReturn(List.of());
        when(externalWorkitemLinkDao.listByWorkitemIds(eq(tenant), anyCollection())).thenReturn(List.of());

        SnapshotVO snapshot = service.getSnapshot(tenant, user);
        assertEquals(1, snapshot.workitems().size());
        assertEquals(40520L, snapshot.workitems().get(0).id());
        assertTrue(snapshot.scopeStats().active());
        assertEquals(1, snapshot.scopeStats().inScopeCount());
        assertEquals(1, snapshot.scopeStats().outOfScopeCount());
        assertEquals(2, snapshot.scopeStats().totalScanned());
    }

    @Test
    void runTickSkipsIdleCardPreparationWithoutPlatformDecisionCapacity() {
        long tenant = 10019L;
        long user = 9001L;
        AgentDO worker = new AgentDO();
        worker.setId(10064L); worker.setTenantId(tenant); worker.setName("Ajin"); worker.setKind("WORKER");
        worker.setStatus("ONLINE"); worker.setIsDeleted(0);
        ExecutorVO workerExec = new ExecutorVO();
        workerExec.setId(10032L); workerExec.setName("worker-exec"); workerExec.setAgentId(10064L); workerExec.setAgentName("Ajin");
        workerExec.setStatus("ONLINE"); workerExec.setSquadIds(List.of(2001L)); workerExec.setSquadNames(List.of("Pricing"));
        StatusNodeDO inProgress = new StatusNodeDO();
        inProgress.setId(10L); inProgress.setName("Developing"); inProgress.setCategory("IN_PROGRESS");
        WorkitemDO idle = workitem(tenant, 43001L, 10L, "AGENT", 10064L, null);
        var idleCard = new QuickDecisionService.Card(0L, 0, "IDLE", "PROGRESS", null, List.of(), true,
                new QuickDecisionService.Worker(10064L, "Ajin"), null, null, null, false, null, null);

        store.saveConfig(new Config(tenant, true, AutopilotModels.MODE_LIVE, 20, 10, 0, 2,
                true, 5, List.of(10032L), List.of(10032L), ScopeConfig.defaultScope(), user, user, null, null));
        when(workspaceService.activeAccessLevel(tenant, user)).thenReturn(WorkspaceAccessLevel.READ_WRITE);
        when(workspaceService.activeReadOnlyDomains(tenant, user)).thenReturn(Set.of());
        when(agentDao.listByTenant(tenant)).thenReturn(List.of(worker));
        when(executorService.listAll(tenant, null)).thenReturn(List.of(workerExec));
        when(executorDao.listAll(tenant, null)).thenReturn(List.of());
        when(dispatchDao.listInFlightByTenant(eq(tenant), anyCollection(), anyInt())).thenReturn(List.of());
        when(presenceManager.capacity(10032L)).thenReturn(5);
        when(workitemDao.listExtended(eq(tenant), isNull(), isNull(), isNull(), anyList(),
                isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(),
                isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), eq(false), eq("UPDATED"), eq(0), anyInt()))
                .thenReturn(List.of(idle));
        when(statusNodeDao.listByIds(anyCollection())).thenReturn(List.of(inProgress));
        when(dispatchDao.listByWorkitemIds(eq(tenant), anyCollection())).thenReturn(List.of());
        when(workitemDao.listPendingHumanRequestWorkitemIds(eq(tenant), anyCollection())).thenReturn(List.of());
        when(externalWorkitemLinkDao.listByWorkitemIds(eq(tenant), anyCollection())).thenReturn(List.of());
        when(quickDecisionService.peekCards(eq(tenant), eq(user), anyList(), anyMap(), anyMap(), anyMap()))
                .thenReturn(java.util.Map.of(43001L, idleCard));

        TickSummary summary = service.runTick(tenant, null, "scheduled", true);
        assertEquals("OK", summary.note());
        assertEquals(0, summary.preparedCards());
        verify(quickDecisionService, never()).card(anyLong(), anyLong(), anyLong(), any(), anyBoolean());
    }

    @Test
    void markHumanResolvedChecksAuthorityResetsGuardRecordsAuditAndReturnsAutoReadySnapshot() {
        long tenant = 10020L;
        long user = 9001L;

        // Read-only WORKITEM domain is rejected
        when(workspaceService.activeAccessLevel(tenant, user)).thenReturn(WorkspaceAccessLevel.READ_WRITE);
        when(workspaceService.activeReadOnlyDomains(tenant, user)).thenReturn(Set.of(WorkspaceDomain.WORKITEM));
        BizException denied = assertThrows(BizException.class,
                () -> service.markHumanResolved(tenant, 40520L, user, new HumanResolvedRequest(9L, 2, 0)));
        assertEquals(ErrorCode.NO_PERMISSION.getCode(), denied.getCode());

        // Invalid request rejected
        when(workspaceService.activeReadOnlyDomains(tenant, user)).thenReturn(Set.of());
        BizException invalid = assertThrows(BizException.class,
                () -> service.markHumanResolved(tenant, 40520L, user, new HumanResolvedRequest(0L, 1, 0)));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), invalid.getCode());

        // Seed a muted, circuit-broken, cooling guard with duplicate lastDecisionId=9L
        store.saveGuard(new Guard(tenant, 40520L, true, "Waiting upstream", user, new Date(), 4, 9L, 3, true, 2));

        WorkitemDO item = workitem(tenant, 40520L, 10L, "HUMAN", user, null);
        item.setTitle("HBR release");
        StatusNodeDO inProgress = new StatusNodeDO();
        inProgress.setId(10L); inProgress.setName("Verifying"); inProgress.setCategory("IN_PROGRESS");
        DispatchDO prev = new DispatchDO();
        prev.setId(88L); prev.setWorkitemId(40520L); prev.setAgentId(10064L); prev.setStatus("SUCCEEDED");
        AgentDO worker = new AgentDO();
        worker.setId(10064L); worker.setTenantId(tenant); worker.setName("Terraform QA");
        worker.setKind("WORKER"); worker.setStatus("ONLINE"); worker.setIsDeleted(0);

        var promotedOpt = new DecisionSuggestions.Option(
                "人类已解决，交由 Terraform QA 继续处理", "请核验并继续", "取舍",
                null, 10064L, "Terraform QA", "AGENT");
        var promotedCard = new QuickDecisionService.Card(
                9L, 3, "READY", "HANDOFF", "Q", List.of(promotedOpt), true,
                new QuickDecisionService.Worker(10064L, "Terraform QA"),
                null, null, "AUTO_AGENT", true, 0, null);

        when(quickDecisionService.markHumanResolved(tenant, 40520L, user, 9L, 2, 0))
                .thenReturn(new QuickDecisionService.ResolvedResult(9L, 3, 10064L, "Terraform QA", "立即合并 CR"));
        when(workitemDao.findById(40520L)).thenReturn(item);
        when(agentDao.listByTenant(tenant)).thenReturn(List.of(worker));
        when(executorService.listAll(tenant, null)).thenReturn(List.of());
        when(executorDao.listAll(tenant, null)).thenReturn(List.of());
        when(dispatchDao.listInFlightByTenant(eq(tenant), anyCollection(), anyInt())).thenReturn(List.of());
        when(workitemDao.listExtended(eq(tenant), isNull(), isNull(), isNull(),
                eq(List.of("IN_PROGRESS", "PENDING_DECISION")),
                isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(),
                isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), eq(false), eq("UPDATED"), eq(0), anyInt()))
                .thenReturn(List.of(item));
        when(workitemDao.listExtended(eq(tenant), isNull(), isNull(), isNull(),
                eq(List.of("NEW")),
                isNull(), isNull(), eq(false), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(),
                isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), eq(false), eq("UPDATED"), eq(0), anyInt()))
                .thenReturn(List.of());
        when(statusNodeDao.listByIds(anyCollection())).thenReturn(List.of(inProgress));
        when(dispatchDao.listByWorkitemIds(eq(tenant), anyCollection())).thenReturn(List.of(prev));
        when(workitemDao.listPendingHumanRequestWorkitemIds(eq(tenant), anyCollection())).thenReturn(List.of());
        when(externalWorkitemLinkDao.listByWorkitemIds(eq(tenant), anyCollection())).thenReturn(List.of());
        when(quickDecisionService.peekCards(eq(tenant), eq(user), anyList(), anyMap(), anyMap(), anyMap()))
                .thenReturn(java.util.Map.of(40520L, promotedCard));

        SnapshotVO snap = service.markHumanResolved(tenant, 40520L, user, new HumanResolvedRequest(9L, 2, 0));

        // Guard fully cleared so item is immediately AUTO_READY and canAutoDispatch
        Guard after = store.loadGuard(tenant, 40520L);
        assertFalse(after.muted());
        assertNull(after.lastAutoDispatchAt());
        assertNull(after.lastDecisionId());
        assertEquals(0, after.consecutiveAutoCount());
        assertFalse(after.circuitBroken());

        assertEquals(1, snap.workitems().size());
        WorkitemEntryVO entry = snap.workitems().get(0);
        assertEquals(AutopilotModels.CLS_AUTO_READY, entry.classification());
        assertTrue(entry.canAutoDispatch());
        assertEquals(10064L, entry.targetAgentId());
        assertEquals("Terraform QA", entry.targetAgentName());

        assertTrue(snap.auditLogs().stream().anyMatch(ev ->
                "HUMAN_RESOLVED".equals(ev.eventType())
                        && Long.valueOf(40520L).equals(ev.workitemId())
                        && Long.valueOf(10064L).equals(ev.agentId())));
    }
}
