package com.aliyun.autowonder.squad;

import com.aliyun.autowonder.access.WorkspaceDomain;
import com.aliyun.autowonder.access.WorkspaceDomainGuard;
import com.aliyun.autowonder.agent.AgentService;
import com.aliyun.autowonder.agent.AgentVersionDao;
import com.aliyun.autowonder.agent.dto.AgentVO;
import com.aliyun.autowonder.agent.dto.CreateAgentRequest;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.sdlc.SdlcService;
import com.aliyun.autowonder.sdlc.dto.CreateSdlcRequest;
import com.aliyun.autowonder.sdlc.dto.CreateStepRequest;
import com.aliyun.autowonder.sdlc.dto.SdlcVO;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class InitialPlanServiceTest {
    private final SquadDao squads = mock(SquadDao.class);
    private final SquadMemberDao members = mock(SquadMemberDao.class);
    private final AgentService agents = mock(AgentService.class);
    private final SdlcService flows = mock(SdlcService.class);
    private final WorkspaceDomainGuard guard = mock(WorkspaceDomainGuard.class);
    private final AgentVersionDao versions = mock(AgentVersionDao.class);
    private final InitialPlanService service = new InitialPlanService(squads, members, agents, flows, guard,
            new ObjectMapper(), new com.aliyun.autowonder.dispatch.ManagedWriteGuard(null), versions);
    private final InitialPlanService.Request plan = new InitialPlanService.Request(false, List.of(
            new InitialPlanService.Role("Dev", "Build", List.of("Design", "Code")),
            new InitialPlanService.Role("QA", "Verify", List.of())),
            List.of(new InitialPlanService.Edge(0, 1, "Review")));

    private void openSquad(long id, String name) {
        SquadDO squad = new SquadDO();
        squad.setId(id);
        squad.setTenantId(1L);
        squad.setName(name);
        when(squads.findById(id)).thenReturn(squad);
    }

    private static AgentVO agent(long id) {
        AgentVO vo = new AgentVO();
        vo.setId(id);
        return vo;
    }

    private static SdlcVO flow(long id) {
        SdlcVO vo = new SdlcVO();
        vo.setId(id);
        return vo;
    }

    private ArgumentCaptor<CreateAgentRequest> openForAgents(AgentVO... returned) {
        when(squads.lockInitialPlan(9, 1, 7)).thenReturn(InitialPlanService.OPEN);
        when(squads.saveInitialPlan(eq(9L), eq(1L), anyString())).thenReturn(1);
        openSquad(9, "AutoWonder");
        when(agents.create(any(), eq(1L), eq(7L))).thenReturn(returned[0],
                java.util.Arrays.copyOfRange(returned, 1, returned.length));
        return ArgumentCaptor.forClass(CreateAgentRequest.class);
    }

    @Test
    void existingOrPopulatedSquadCannotGenerate() {
        assertThrows(BizException.class, () -> service.complete(9, 1, 7, plan));
        when(squads.lockInitialPlan(9, 1, 7)).thenReturn(InitialPlanService.OPEN);
        when(members.countBySquad(9L)).thenReturn(1);
        assertThrows(BizException.class, () -> service.complete(9, 1, 7, plan));
        verifyNoInteractions(agents, flows);
    }

    @Test
    void skippingIsFinalAndOnlyReplaysTheSameDecision() {
        var skip = new InitialPlanService.Request(true, List.of(), List.of());
        when(squads.lockInitialPlan(9, 1, 7)).thenReturn(InitialPlanService.OPEN);
        openSquad(9, "AutoWonder");
        when(squads.saveInitialPlan(eq(9L), eq(1L), anyString())).thenReturn(1);
        assertEquals("SKIPPED", service.complete(9, 1, 7, skip).status());
        var stored = ArgumentCaptor.forClass(String.class);
        verify(squads).saveInitialPlan(eq(9L), eq(1L), stored.capture());
        when(squads.lockInitialPlan(9, 1, 7)).thenReturn(stored.getValue());
        assertEquals("SKIPPED", service.complete(9, 1, 7, skip).status());
        assertThrows(BizException.class, () -> service.complete(9, 1, 7, plan));
        verifyNoInteractions(agents, flows);
    }

    @Test
    void connectionsCanOnlyUseDistinctRolesFromTheCurrentRequest() {
        for (int target : List.of(-1, 0, 2, 10001)) {
            var invalid = new InitialPlanService.Request(false, plan.roles(),
                    List.of(new InitialPlanService.Edge(0, target, "")));
            assertThrows(BizException.class, () -> service.complete(9, 1, 7, invalid));
        }
        verifyNoInteractions(squads, agents, members, flows);
    }

    @Test
    void missingOrForeignSquadIsClosed() {
        when(squads.lockInitialPlan(9, 1, 7)).thenReturn(InitialPlanService.OPEN);
        when(squads.findById(9L)).thenReturn(null);
        assertThrows(BizException.class, () -> service.complete(9, 1, 7, plan));

        SquadDO foreign = new SquadDO();
        foreign.setId(9L);
        foreign.setTenantId(2L);
        foreign.setName("Other");
        when(squads.findById(9L)).thenReturn(foreign);
        assertThrows(BizException.class, () -> service.complete(9, 1, 7, plan));

        SquadDO noTenant = new SquadDO();
        noTenant.setId(9L);
        noTenant.setName("AutoWonder");
        when(squads.findById(9L)).thenReturn(noTenant);
        assertThrows(BizException.class, () -> service.complete(9, 1, 7, plan));
        verifyNoInteractions(agents, flows);
    }

    @Test
    void createsOrderedBlankStepsAndWritesHandoffToTheLastStep() {
        var requests = openForAgents(agent(101), agent(102));
        when(flows.create(any(), eq(1L), eq(7L))).thenReturn(flow(80L));
        var result = service.complete(9, 1, 7, plan);
        var stored = ArgumentCaptor.forClass(String.class);
        verify(squads).saveInitialPlan(eq(9L), eq(1L), stored.capture());
        when(squads.lockInitialPlan(9, 1, 7)).thenReturn(stored.getValue());
        assertEquals(result, service.complete(9, 1, 7, plan));

        verify(agents, times(2)).create(requests.capture(), eq(1L), eq(7L));
        assertEquals(80L, requests.getAllValues().get(0).getSdlcId());
        assertEquals("AW_DEV", requests.getAllValues().get(0).getRoleCode());
        assertEquals("Build", requests.getAllValues().get(0).getResponsibilities());
        assertNull(requests.getAllValues().get(1).getSdlcId());
        assertEquals("AW_QA", requests.getAllValues().get(1).getRoleCode());

        var steps = ArgumentCaptor.forClass(CreateStepRequest.class);
        verify(flows, times(2)).addStep(eq(80L), steps.capture(), eq(1L), eq(7L));
        assertEquals(List.of("Design", "Code"), steps.getAllValues().stream().map(CreateStepRequest::getName).toList());
        assertEquals(1, steps.getAllValues().get(0).getStepOrder());
        assertEquals("", steps.getAllValues().get(0).getInstructionMd());
        assertEquals(2, steps.getAllValues().get(1).getStepOrder());
        assertEquals("Review，交接给AW_QA(QA)", steps.getAllValues().get(1).getInstructionMd());

        assertEquals(new InitialPlanService.Created(101L, 80L, "AW_DEV", "Code", "Review，交接给AW_QA(QA)"),
                result.created().get(0));
        assertEquals(new InitialPlanService.Created(102L, null, "AW_QA", null, null), result.created().get(1));

        verify(guard).requireWritableDomains(eq(1L), eq(7L), anyString(), anyString(),
                eq(WorkspaceDomain.SQUAD), eq(WorkspaceDomain.AGENT), eq(WorkspaceDomain.SDLC));
        verify(members).insert(argThat(m -> m.getAgentId() == 101L && m.getSquadId() == 9L));
        verify(members).insert(argThat(m -> m.getAgentId() == 102L && m.getSquadId() == 9L));
        assertThrows(BizException.class, () -> service.complete(9, 1, 7, new InitialPlanService.Request(true, List.of(), List.of())));
    }

    @Test
    void rolesWithStepsAndNoOutgoingEdgesKeepAllInstructionsBlank() {
        var requests = openForAgents(agent(151), agent(152));
        when(flows.create(any(), eq(1L), eq(7L))).thenReturn(flow(85L), flow(86L));
        var request = new InitialPlanService.Request(false, List.of(
                new InitialPlanService.Role("Dev", "Build", List.of("Design")),
                new InitialPlanService.Role("Docs", "Write", List.of("Write", "Publish"))),
                List.of(new InitialPlanService.Edge(0, 1, "Handoff")));
        var result = service.complete(9, 1, 7, request);

        verify(flows, times(2)).create(any(), eq(1L), eq(7L));
        var devSteps = ArgumentCaptor.forClass(CreateStepRequest.class);
        verify(flows, times(1)).addStep(eq(85L), devSteps.capture(), eq(1L), eq(7L));
        assertEquals("Handoff，交接给AW_DOCS(Docs)", devSteps.getValue().getInstructionMd());
        var docsSteps = ArgumentCaptor.forClass(CreateStepRequest.class);
        verify(flows, times(2)).addStep(eq(86L), docsSteps.capture(), eq(1L), eq(7L));
        assertEquals(List.of("Write", "Publish"),
                docsSteps.getAllValues().stream().map(CreateStepRequest::getName).toList());
        assertEquals(List.of("", ""),
                docsSteps.getAllValues().stream().map(CreateStepRequest::getInstructionMd).toList());

        verify(agents, times(2)).create(requests.capture(), eq(1L), eq(7L));
        assertEquals(85L, requests.getAllValues().get(0).getSdlcId());
        assertEquals(86L, requests.getAllValues().get(1).getSdlcId());
        assertEquals("AW_DOCS", requests.getAllValues().get(1).getRoleCode());
        assertEquals(new InitialPlanService.Created(151L, 85L, "AW_DEV", "Design",
                "Handoff，交接给AW_DOCS(Docs)"), result.created().get(0));
        assertEquals(new InitialPlanService.Created(152L, 86L, "AW_DOCS", null, null),
                result.created().get(1));
    }

    @Test
    void blankStepsWithOutgoingEdgeAutoCreatesHandoffStep() {
        var requests = openForAgents(agent(201), agent(202));
        when(flows.create(any(), eq(1L), eq(7L))).thenReturn(flow(90L));
        var request = new InitialPlanService.Request(false, List.of(
                new InitialPlanService.Role("Dev", "Build", List.of()),
                new InitialPlanService.Role("QA", "Verify", List.of())),
                List.of(new InitialPlanService.Edge(1, 0, "")));
        var result = service.complete(9, 1, 7, request);

        var flowsCreated = ArgumentCaptor.forClass(CreateSdlcRequest.class);
        verify(flows, times(1)).create(flowsCreated.capture(), eq(1L), eq(7L));
        assertEquals("QA · SDLC", flowsCreated.getValue().getName());
        var steps = ArgumentCaptor.forClass(CreateStepRequest.class);
        verify(flows, times(1)).addStep(eq(90L), steps.capture(), eq(1L), eq(7L));
        assertEquals("交接", steps.getValue().getName());
        assertEquals("HANDOFF", steps.getValue().getKind());
        assertEquals(1, steps.getValue().getStepOrder());
        assertEquals("交接给AW_DEV(Dev)", steps.getValue().getInstructionMd());

        verify(agents, times(2)).create(requests.capture(), eq(1L), eq(7L));
        assertNull(requests.getAllValues().get(0).getSdlcId());
        assertEquals("AW_DEV", requests.getAllValues().get(0).getRoleCode());
        assertEquals(90L, requests.getAllValues().get(1).getSdlcId());
        assertEquals("AW_QA", requests.getAllValues().get(1).getRoleCode());
        assertEquals(new InitialPlanService.Created(201L, null, "AW_DEV", null, null), result.created().get(0));
        assertEquals(new InitialPlanService.Created(202L, 90L, "AW_QA", "交接", "交接给AW_DEV(Dev)"),
                result.created().get(1));

        verify(guard).requireWritableDomains(eq(1L), eq(7L), anyString(), anyString(),
                eq(WorkspaceDomain.SQUAD), eq(WorkspaceDomain.AGENT), eq(WorkspaceDomain.SDLC));
    }

    @Test
    void multipleOutgoingEdgesKeepRequestOrderAndExistingCodeSuffixes() {
        when(versions.listRoleCodesByTenant(1L)).thenReturn(List.of("AW_CR"));
        var requests = openForAgents(agent(301), agent(302), agent(303));
        when(flows.create(any(), eq(1L), eq(7L))).thenReturn(flow(70L));
        var request = new InitialPlanService.Request(false, List.of(
                new InitialPlanService.Role(" CR ", "Review", List.of("Review")),
                new InitialPlanService.Role("QA", "Verify", List.of()),
                new InitialPlanService.Role("Dev", "Build", List.of())),
                List.of(new InitialPlanService.Edge(0, 1, "通过"),
                        new InitialPlanService.Edge(0, 2, "退回修改")));
        var result = service.complete(9, 1, 7, request);

        verify(agents, times(3)).create(requests.capture(), eq(1L), eq(7L));
        assertEquals(List.of("AW_CR2", "AW_QA", "AW_DEV"),
                requests.getAllValues().stream().map(CreateAgentRequest::getRoleCode).toList());
        var steps = ArgumentCaptor.forClass(CreateStepRequest.class);
        verify(flows, times(1)).addStep(eq(70L), steps.capture(), eq(1L), eq(7L));
        assertEquals("通过，交接给AW_QA(QA)\n退回修改，交接给AW_DEV(Dev)", steps.getValue().getInstructionMd());
        assertEquals(new InitialPlanService.Created(301L, 70L, "AW_CR2", "Review",
                "通过，交接给AW_QA(QA)\n退回修改，交接给AW_DEV(Dev)"), result.created().get(0));
        assertEquals(new InitialPlanService.Created(302L, null, "AW_QA", null, null), result.created().get(1));
    }

    @Test
    void rolesWithoutStepsOrEdgesOnlyNeedSquadAndAgentDomains() {
        var requests = openForAgents(agent(401));
        var request = new InitialPlanService.Request(false, List.of(
                new InitialPlanService.Role("CR", "Review", List.of())), List.of());
        var result = service.complete(9, 1, 7, request);

        verify(guard).requireWritableDomains(eq(1L), eq(7L), anyString(), anyString(),
                eq(WorkspaceDomain.SQUAD), eq(WorkspaceDomain.AGENT));
        verifyNoInteractions(flows);
        verify(agents).create(requests.capture(), eq(1L), eq(7L));
        assertNull(requests.getValue().getSdlcId());
        assertEquals("AW_CR", requests.getValue().getRoleCode());
        assertEquals(new InitialPlanService.Created(401L, null, "AW_CR", null, null), result.created().get(0));
    }

    @Test
    void oldReceiptWithoutNewFieldsStillReplaysItsPlan() {
        String oldPlan = "{\"skip\":false,\"roles\":[{\"name\":\"Dev\",\"duty\":\"Build\",\"steps\":[\"Design\"]},"
                + "{\"name\":\"QA\",\"duty\":\"Verify\",\"steps\":[]}],"
                + "\"edges\":[{\"from\":0,\"to\":1,\"note\":\"Review\"}]}";
        when(squads.lockInitialPlan(9, 1, 7)).thenReturn(
                "{\"status\":\"FINISHED\",\"plan\":" + oldPlan + ",\"created\":[{\"agentId\":101,\"sdlcId\":80},{\"agentId\":102,\"sdlcId\":null}]}");
        var request = new InitialPlanService.Request(false, List.of(
                new InitialPlanService.Role("Dev", "Build", List.of("Design")),
                new InitialPlanService.Role("QA", "Verify", List.of())),
                List.of(new InitialPlanService.Edge(0, 1, "Review")));
        var receipt = service.complete(9, 1, 7, request);
        assertEquals(2, receipt.created().size());
        assertEquals(new InitialPlanService.Created(101L, 80L, null, null, null), receipt.created().get(0));
        assertEquals(new InitialPlanService.Created(102L, null, null, null, null), receipt.created().get(1));
        verifyNoInteractions(agents, flows);
    }
}
