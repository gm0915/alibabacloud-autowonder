package com.aliyun.autowonder.approval;

import com.aliyun.autowonder.dispatch.DispatchDO;
import com.aliyun.autowonder.taskpackage.PackageContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.sql.Timestamp;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Exercise the approved engineer -> failed reviewer -> recovery route through the real guard. */
class ApprovalHandoffTest {
    private final ObjectMapper json = new ObjectMapper();
    private final ApprovalDao dao = mock(ApprovalDao.class);
    private final DiscussionService discussions = mock(DiscussionService.class);
    private final ChiefReadinessService chief = mock(ChiefReadinessService.class);
    private final ApprovalService service = new ApprovalService(dao, discussions, chief, json);
    private final Timestamp now = new Timestamp(System.currentTimeMillis());
    private final Map<Long, ApprovalDao.ExecutionRoute> routes = new HashMap<>();
    private final List<String> contexts = new ArrayList<>();
    private ApprovalDao.SpecRow spec;
    private String inputDigest;

    @BeforeEach
    void setup() throws Exception {
        var policy = new ApprovalDao.PolicyRow(1, 1, 1, "PUBLISHED", null, 7L, now);
        when(dao.findPublished(1)).thenReturn(policy);
        when(dao.lockPublished(1)).thenReturn(policy);
        when(dao.findPolicyByVersion(1, 1)).thenReturn(policy);
        var ready = new ChiefReadinessService.Readiness(true, 9L, 90L, null, 90L);
        when(chief.inspect(1)).thenReturn(ready);
        when(chief.requireReady(1)).thenReturn(ready);
        when(discussions.workitemState(1, 100)).thenReturn(state("approved scope"));
        when(discussions.workitemStateForUpdate(1, 100)).thenAnswer(c -> discussions.workitemState(1, 100));
        var discussion = new DiscussionDao.DiscussionRow(1, 1, 100, "discussion", "OPEN", 1, null, null, 7L, now);
        when(discussions.findByWorkitemOrNull(1, 100)).thenReturn(discussion);
        when(discussions.refreshLifecycle(any())).thenAnswer(c -> c.getArgument(0));
        when(discussions.lockOpenForWrite(1, 100)).thenReturn(discussion);
        when(dao.listGroups(1)).thenReturn(List.of(new ApprovalDao.GroupRow(1, "FALLBACK", "ANY", 1, null, true, false)));
        when(dao.memberIds(1)).thenReturn(List.of(7L));
        when(dao.eligibleReviewerIds(anyLong(), anyCollection())).thenReturn(Set.of(7L));
        when(dao.listVotes(20)).thenReturn(List.of(new ApprovalDao.VoteRow(1, 20, "FALLBACK", 7, "APPROVE", null, now)));
        var round = new ApprovalDao.RoundRow(20, 1, 100, 6, 1, 1, "APPROVED", 7L, "[\"FALLBACK\"]");
        when(dao.findRound(20)).thenReturn(round);
        when(dao.lockRound(20)).thenReturn(round);
        when(dao.findLatestRound(1, 100)).thenReturn(round);
        var grant = new ApprovalDao.GrantRow(30, 1, 100, 20, 6, 1, "approved", new Timestamp(now.getTime() + 100_000), "ACTIVE", null);
        when(dao.findActiveGrant(1, 100)).thenReturn(grant);
        when(dao.lockGrant(30)).thenReturn(grant);
        when(dao.findBoundGrantId(902)).thenReturn(null);
        for (long id : List.of(3L, 4L, 5L)) {
            when(dao.agentRef(1, id)).thenReturn(new ApprovalDao.AgentRef(id, id * 10));
            when(dao.agentSemantics(1, id * 10)).thenReturn(Map.of("role_name", "worker", "role_code", "worker",
                    "business_background", "background", "responsibilities", "responsibilities"));
            when(dao.agentRepoPermissions(1, id * 10)).thenReturn(List.of(new ApprovalDao.RepoPermission(10L, id == 3 ? "WRITE" : "READ")));
            when(dao.agentExecutors(1, id)).thenReturn(List.of(new ApprovalDao.ExecutorRef(id, "legacy", id, "qoder", 1)));
            when(dao.sdlcRef(1, id)).thenReturn(new ApprovalDao.SdlcRef(id, 1));
            when(dao.workflowStepSemantics(1, id)).thenReturn(List.of(Map.of("id", id * 100, "name", "delivery", "kind", "handoff", "instruction_md", "deliver approved scope")));
        }
        when(dao.repoSemantics(1, 10)).thenReturn(Map.of("url", "ssh://example.test/repo.git", "name", "repo"));
        assignment(3);
        inputDigest = service.buildExecutionInput(1, 100, 1).inputDigest();
        var config = service.buildExecutionConfig(1, 100);
        var payload = new LinkedHashMap<String, Object>();
        payload.put("title", "title"); payload.put("contentMd", "approved scope");
        payload.put("inputDigest", inputDigest); payload.put("classificationDigest", inputDigest);
        payload.put("classificationId", 8); payload.put("chiefAgentId", 9); payload.put("chiefAgentVersionId", 90);
        payload.put("classificationCapabilityVersion", ChiefClassificationService.CAPABILITY_VERSION);
        payload.put("executionConfig", config.configJson()); payload.put("executionConfigDigest", config.digest());
        payload.put("executionAssigneeType", "AGENT"); payload.put("executionAssigneeRef", 3); payload.put("sdlcId", 3);
        payload.put("commentsJson", "[]");
        spec = new ApprovalDao.SpecRow(6, 1, 100, 1, "approved", json.writeValueAsString(payload), "FROZEN", 7L, now);
        when(dao.findSpec(6)).thenReturn(spec);
        when(dao.findLatestSpec(1, 100)).thenReturn(spec);
        when(dao.findLatestAdmittedSpec(1, 100)).thenReturn(spec);
        var classification = new ApprovalDao.ClassificationRow(8, 1, 100, 1, inputDigest, 9L,
                ChiefClassificationService.CAPABILITY_VERSION, "SUCCESS", "{\"unknown\":true,\"modules\":[]}", "{}", now, 90L);
        when(dao.findClassification(8)).thenReturn(classification);
        when(dao.findReusableClassification(eq(1L), eq(100L), eq(1), anyString(), anyString(), eq(9L), eq(90L)))
                .thenAnswer(c -> inputDigest.equals(c.getArgument(3)) ? classification : null);
        when(dao.handoffApprovalContexts(1, 100)).thenAnswer(c -> List.copyOf(contexts));
        doAnswer(c -> { contexts.add(c.getArgument(2)); return null; }).when(dao).insertHandoffApprovalContext(eq(1L), eq(100L), anyString());
        when(dao.findExecutionRoute(eq(1L), eq(100L), anyLong())).thenAnswer(c -> routes.get(c.<Long>getArgument(2)));
        when(dao.findLatestExecutionRoute(1, 100)).thenAnswer(c -> routes.get(Collections.max(routes.keySet())));
        routes.put(900L, route(900, 3, "SUCCEEDED", "root", null, null, null));
        when(dao.findDispatchBinding(1, 900)).thenReturn(new ApprovalDao.DispatchBinding(30, "approved"));
        routes.put(901L, route(901, 4, "FAILED", "handoff:900", null, null, null));
        assignment(4);
    }

    private DiscussionDao.WorkitemState state(String content) {
        return new DiscussionDao.WorkitemState(100, "title", content, "IN_PROGRESS", "doing", "doing", 7L, 7L, 7L);
    }

    private void assignment(long agent) {
        when(dao.workitemAssignment(1, 100)).thenReturn(new ApprovalDao.WorkitemAssignment(100, "AGENT", agent, 7L, agent, agent * 100));
    }

    private Map<String, Object> workflow(long agent) {
        return Map.of("sdlcId", agent, "currentStepId", agent * 100, "steps", List.of(Map.of("id", agent * 100, "name", "delivery", "kind", "handoff",
                "instruction", "deliver approved scope", "checklist", List.of(), "gatePolicy", Map.of())));
    }

    private ApprovalDao.ExecutionRoute route(long id, long agent, String status, String key, Long resume, String mode, String fence) throws Exception {
        return new ApprovalDao.ExecutionRoute(id, 1, 100, agent, agent * 10, agent, status, key, resume, mode,
                json.writeValueAsString(workflow(agent)), "snapshot", fence);
    }

    private DispatchDO recovery() throws Exception {
        routes.put(902L, route(902, 4, "PACKAGING", "retry:901", 901L, "RECOVERY", null));
        var dispatch = new DispatchDO();
        dispatch.setId(902L); dispatch.setTenantId(1L); dispatch.setWorkitemId(100L);
        dispatch.setAgentId(4L); dispatch.setAgentVersionId(40L); dispatch.setSdlcStepId(400L); dispatch.setExecutorId(4L);
        when(dao.stepBudget(1, 400)).thenReturn(new ApprovalDao.StepBudget(400, 4L, 1));
        when(dao.dispatchExecutionConfig(1, 902)).thenReturn(new ApprovalDao.DispatchExecutionConfig(902, 4L, 40L, 400L, 4L));
        return dispatch;
    }

    @ParameterizedTest
    @ValueSource(strings = {"legacy", "managed"})
    void failedFormalHandoffCanRetryAndPackageUnderOriginalGrant(String profile) throws Exception {
        var executor = new ApprovalDao.ExecutorRef(4L, profile, 4L, "qoder", 1);
        when(dao.agentExecutors(1, 4)).thenReturn(List.of(executor));
        when(dao.executorRef(1, 4)).thenReturn(executor);
        when(dao.listWorkitemComments(1, 100)).thenReturn(List.of(new ApprovalDao.CommentRow(10, "AGENT", 3L, "progress")));
        assertTrue(service.executionPreflight(1, 100).allowed());
        assertTrue(service.recoveryExecutionPreflight(1, 100, 4L, 4L, 40L, workflow(4)).allowed());
        assertTrue(contexts.isEmpty(), "read-only preflight must not create approval history");
        var dispatch = recovery();
        assertEquals("assembled", service.withApprovedPackagingInputs(dispatch, () -> "assembled"));
        assertEquals(1, contexts.size());
        var context = new PackageContext();
        context.setTenantId(1L); context.setWorkitemId(100L); context.setDispatchId(902L);
        context.setAgentId(4L); context.setAgentVersionId(40L); context.setSdlcId(4L); context.setApprovalSpecDigest("approved");
        context.setSdlcStepId(400L);
        context.setIdentity(Map.of("name", "worker", "roleCode", "worker", "businessBackground", "background", "responsibilities", "responsibilities"));
        context.setMemory(Map.of()); context.setSdlc(workflow(4));
        context.setRepos(List.of(Map.of("repoId", 10L, "name", "repo", "url", "ssh://example.test/repo.git",
                "allowCommit", false, "allowPush", false, "allowedBranchPatterns", List.of())));
        assertDoesNotThrow(() -> service.requireApprovedPackageProjection(context));
        var result = service.authorizePackagedDispatch(1, 100L, 902, "approved");
        assertTrue(result.allowed(), result.reason());
        verify(dao).bindDispatch(1, 902, 30, "approved");
        assertEquals(1, contexts.size(), "a recovery must reuse the same frozen handoff context");
        assertEquals(901, json.readTree(contexts.get(0)).path("handoffDispatchId").asLong());
        verify(dao, never()).insertGrant(anyLong(), anyLong(), anyLong(), anyLong(), anyInt(), anyString(), any());
    }

    @Test
    void contentPolicyRevocationAndCapturedTargetChangesStillBlock() throws Exception {
        service.withApprovedPackagingInputs(recovery(), () -> "ok");
        when(dao.agentSemantics(1, 40)).thenReturn(Map.of("role_name", "changed instructions"));
        assertFalse(service.executionPreflight(1, 100).allowed());
        var originalProfile = dao.agentSemantics(1, 30);
        when(dao.agentSemantics(1, 40)).thenReturn(originalProfile);
        assertTrue(service.executionPreflight(1, 100).allowed());
        when(discussions.workitemState(1, 100)).thenReturn(state("different scope"));
        assertFalse(service.executionPreflight(1, 100).allowed());
        when(discussions.workitemState(1, 100)).thenReturn(state("approved scope"));
        when(dao.findActiveGrant(1, 100)).thenReturn(null);
        assertFalse(service.executionPreflight(1, 100).allowed());
    }

    @Test
    void manualAssignmentOrFailedSourceCannotBorrowTheGrant() throws Exception {
        routes.put(901L, route(901, 4, "FAILED", "manual", null, null, null));
        assertFalse(service.executionPreflight(1, 100).allowed());
        routes.put(901L, route(901, 4, "FAILED", "handoff:900", null, null, null));
        routes.put(900L, route(900, 3, "FAILED", "root", null, null, null));
        assertFalse(service.executionPreflight(1, 100).allowed());
    }

    @Test
    void extraRepositoriesSkillsMemoryAndBroaderWriteAccessRequireApproval() {
        when(dao.agentRepoPermissions(1, 40)).thenReturn(List.of(new ApprovalDao.RepoPermission(11L, "READ")));
        assertFalse(service.executionPreflight(1, 100).allowed());
        when(dao.agentRepoPermissions(1, 40)).thenReturn(List.of(new ApprovalDao.RepoPermission(10L, "READ")));
        when(dao.agentSkillSemantics(1, 40)).thenReturn(List.of(Map.of("skillId", 1L)));
        assertFalse(service.executionPreflight(1, 100).allowed());
        when(dao.agentSkillSemantics(1, 40)).thenReturn(List.of());
        when(dao.agentMemorySnapshot(1, 40)).thenReturn(Map.of("private", "unapproved instructions"));
        assertFalse(service.executionPreflight(1, 100).allowed());
        when(dao.agentMemorySnapshot(1, 40)).thenReturn(Map.of());
        when(dao.agentRepoPermissions(1, 40)).thenReturn(List.of(new ApprovalDao.RepoPermission(10L, "WRITE", "[\"other/*\"]")));
        assertFalse(service.executionPreflight(1, 100).allowed());
    }

    @Test
    void wrongGrantInteractionCycleAndMissingFormalHandoffCannotInherit() throws Exception {
        when(dao.findDispatchBinding(1, 900)).thenReturn(new ApprovalDao.DispatchBinding(31, "approved"));
        assertFalse(service.executionPreflight(1, 100).allowed());
        when(dao.findDispatchBinding(1, 900)).thenReturn(new ApprovalDao.DispatchBinding(30, "approved"));
        routes.put(901L, route(901, 4, "FAILED", "handoff:900", null, "SIDE_INTERACTION", null));
        assertFalse(service.executionPreflight(1, 100).allowed());
        routes.put(901L, route(901, 4, "FAILED", "retry", 901L, "RECOVERY", null));
        assertFalse(service.executionPreflight(1, 100).allowed());
        routes.put(901L, route(901, 4, "FAILED", "handoff:900", null, null, null));
        var root = routes.get(900L);
        routes.put(900L, new ApprovalDao.ExecutionRoute(900, 1, 100, 3L, 30L, 3L, "SUCCEEDED", "root", null, null,
                root.workflowJson().replace("handoff", "implementation"), root.snapshotDigest(), null));
        assertFalse(service.executionPreflight(1, 100).allowed());
        routes.put(900L, root);
        assertFalse(service.recoveryExecutionPreflight(1, 100, 4L, 4L, 41L, workflow(4)).allowed());
    }

    @Test
    void publishedPolicyChangeRemainsAuthoritative() {
        when(dao.lockPublished(1)).thenReturn(new ApprovalDao.PolicyRow(2, 1, 2, "PUBLISHED", null, 7L, now));
        assertFalse(service.executionPreflight(1, 100).allowed());
    }

    @Test
    void subsequentFormalHandoffAlsoInheritsButFencedOrCrossWorkitemRoutesDoNot() throws Exception {
        routes.put(901L, route(901, 4, "SUCCEEDED", "handoff:900", null, null, null));
        routes.put(902L, route(902, 5, "PENDING", "handoff:901", null, null, null));
        assignment(5);
        assertTrue(service.executionPreflight(1, 100).allowed());
        routes.put(900L, route(900, 3, "SUCCEEDED", "root", null, null, "restart:100:2"));
        assertFalse(service.executionPreflight(1, 100).allowed());
        var other = route(900, 3, "SUCCEEDED", "root", null, null, null);
        routes.put(900L, new ApprovalDao.ExecutionRoute(900, 1, 101, 3L, 30L, 3L, other.status(), other.idempotencyKey(),
                null, null, other.workflowJson(), other.snapshotDigest(), null));
        assertFalse(service.executionPreflight(1, 100).allowed());
    }
}
