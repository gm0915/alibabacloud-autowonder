package com.aliyun.autowonder.squad;

import com.aliyun.autowonder.access.WorkspaceDomain;
import com.aliyun.autowonder.access.WorkspaceDomainGuard;
import com.aliyun.autowonder.agent.AgentService;
import com.aliyun.autowonder.agent.AgentVersionDao;
import com.aliyun.autowonder.agent.dto.CreateAgentRequest;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.dispatch.ManagedWriteGuard;
import com.aliyun.autowonder.sdlc.SdlcService;
import com.aliyun.autowonder.sdlc.dto.CreateSdlcRequest;
import com.aliyun.autowonder.sdlc.dto.CreateStepRequest;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class InitialPlanService {
    static final String OPEN = "OPEN";
    static final String HANDOFF_STEP_KIND = "HANDOFF";
    private final SquadDao squads;
    private final SquadMemberDao members;
    private final AgentService agents;
    private final SdlcService flows;
    private final WorkspaceDomainGuard guard;
    private final ObjectMapper mapper;
    private final ManagedWriteGuard managedWrites;
    private final AgentVersionDao versions;

    public record Role(String name, String duty, List<String> steps) {}
    // Endpoints are positions in this request, never persisted agent identifiers.
    public record Edge(Integer from, Integer to, String note) {}
    public record Request(boolean skip, List<Role> roles, List<Edge> edges) {}
    public record Created(Long agentId, Long sdlcId, String roleCode, String handoffStepName, String handoffText) {}
    public record Receipt(String status, Request plan, List<Created> created) {}

    public Receipt read(long id, long workspace, long user) {
        Receipt receipt = decode(squads.readInitialPlan(id, workspace, user));
        if (OPEN.equals(receipt.status()) && members.countBySquad(id) != 0) throw closed();
        return receipt;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Receipt complete(long id, long workspace, long user, Request request) {
        managedWrites.verifyForCommit(workspace);
        validate(request);
        Receipt current = decode(squads.lockInitialPlan(id, workspace, user));
        if (!OPEN.equals(current.status())) {
            if (request.equals(current.plan())) return current;
            throw closed();
        }
        if (members.countBySquad(id) != 0) throw closed();
        SquadDO squad = squads.findById(id);
        if (squad == null || squad.getTenantId() == null || squad.getTenantId() != workspace) throw closed();

        boolean hasSteps = request.roles().stream().anyMatch(role -> !role.steps().isEmpty());
        if (!request.skip()) {
            guard.requireWritableDomains(workspace, user, "生成小队数字员工草稿", "access.action.plan_squad",
                    hasSteps || !request.edges().isEmpty()
                            ? new WorkspaceDomain[]{WorkspaceDomain.SQUAD, WorkspaceDomain.AGENT, WorkspaceDomain.SDLC}
                            : new WorkspaceDomain[]{WorkspaceDomain.SQUAD, WorkspaceDomain.AGENT});
        }
        List<String> roleNames = request.roles().stream().map(role -> role.name().strip()).toList();
        Set<String> existingCodes = new HashSet<>(versions.listRoleCodesByTenant(workspace));
        List<String> roleCodes = SquadRoleCodes.assignCodes(squad.getName(), roleNames, existingCodes);
        List<Created> created = new ArrayList<>();
        for (int index = 0; index < request.roles().size(); index++) {
            Role role = request.roles().get(index);
            String handoffText = SquadRoleCodes.handoffText(request.edges(), index, roleNames, roleCodes);
            String handoffStepName = null;
            Long flowId;
            if (!role.steps().isEmpty()) {
                flowId = createFlow(role, handoffText, workspace, user);
                if (handoffText != null) {
                    handoffStepName = role.steps().get(role.steps().size() - 1).strip();
                }
            } else if (handoffText != null) {
                flowId = createHandoffFlow(role, handoffText, workspace, user);
                handoffStepName = SquadRoleCodes.HANDOFF_STEP_NAME;
            } else {
                flowId = null;
            }
            CreateAgentRequest agent = new CreateAgentRequest();
            agent.setName(role.name().strip());
            agent.setRoleName(role.name().strip());
            agent.setRoleCode(roleCodes.get(index));
            agent.setResponsibilities(role.duty().strip());
            agent.setSdlcId(flowId);
            Long agentId = agents.create(agent, workspace, user).getId();
            SquadMemberDO member = new SquadMemberDO();
            member.setTenantId(workspace);
            member.setSquadId(id);
            member.setAgentId(agentId);
            members.insert(member);
            created.add(new Created(agentId, flowId, roleCodes.get(index), handoffStepName, handoffText));
        }
        Receipt receipt = new Receipt(request.skip() ? "SKIPPED" : "FINISHED", request, created);
        try {
            if (squads.saveInitialPlan(id, workspace, mapper.writeValueAsString(receipt)) != 1) throw closed();
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot store initial squad plan", e);
        }
        return receipt;
    }

    private Long createFlow(Role role, String handoffText, long workspace, long user) {
        CreateSdlcRequest flow = new CreateSdlcRequest();
        flow.setName(role.name().strip() + " · SDLC");
        Long id = flows.create(flow, workspace, user).getId();
        int order = 1;
        List<String> steps = role.steps();
        for (int i = 0; i < steps.size(); i++) {
            CreateStepRequest step = new CreateStepRequest();
            step.setStepOrder(order++);
            step.setName(steps.get(i).strip());
            step.setInstructionMd(i == steps.size() - 1 && handoffText != null ? handoffText : "");
            flows.addStep(id, step, workspace, user);
        }
        return id;
    }

    private Long createHandoffFlow(Role role, String handoffText, long workspace, long user) {
        CreateSdlcRequest flow = new CreateSdlcRequest();
        flow.setName(role.name().strip() + " · SDLC");
        Long id = flows.create(flow, workspace, user).getId();
        CreateStepRequest step = new CreateStepRequest();
        step.setStepOrder(1);
        step.setName(SquadRoleCodes.HANDOFF_STEP_NAME);
        step.setKind(HANDOFF_STEP_KIND);
        step.setInstructionMd(handoffText);
        flows.addStep(id, step, workspace, user);
        return id;
    }

    private Receipt decode(String stored) {
        if (stored == null) throw closed();
        if (OPEN.equals(stored)) return new Receipt(OPEN, null, List.of());
        try {
            return mapper.readValue(stored, Receipt.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Invalid initial squad receipt", e);
        }
    }

    private static void validate(Request request) {
        if (request == null || request.roles() == null || request.edges() == null
                || request.skip() != request.roles().isEmpty() || request.roles().size() > 50
                || request.edges().size() > 200) throw invalid();
        int steps = 0;
        for (Role role : request.roles()) {
            if (role == null || !valid(role.name(), 40) || !valid(role.duty(), 300)
                    || role.steps() == null) throw invalid();
            steps += role.steps().size();
            if (steps > 100 || role.steps().stream().anyMatch(title -> !valid(title, 80))) throw invalid();
        }
        Set<List<Integer>> pairs = new HashSet<>();
        for (Edge edge : request.edges()) {
            if (edge == null || edge.from() == null || edge.to() == null || edge.from().equals(edge.to())
                    || edge.from() < 0 || edge.to() < 0 || edge.from() >= request.roles().size()
                    || edge.to() >= request.roles().size() || edge.note() == null || edge.note().length() > 120
                    || !pairs.add(List.of(edge.from(), edge.to()))) throw invalid();
        }
    }

    private static boolean valid(String value, int limit) {
        return value != null && !value.isBlank() && value.length() <= limit;
    }

    private static BizException closed() {
        return BizException.keyed(ErrorCode.CONFLICT, "squad.plan.closed", null, "Squad onboarding unavailable");
    }

    private static BizException invalid() {
        return BizException.keyed(ErrorCode.PARAM_INVALID, "squad.plan.invalid", null, "Invalid initial squad plan");
    }
}
