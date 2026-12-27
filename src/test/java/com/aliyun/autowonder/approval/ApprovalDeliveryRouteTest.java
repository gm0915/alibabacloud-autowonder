package com.aliyun.autowonder.approval;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ApprovalDeliveryRouteTest {

    private static final long TENANT = 1L;
    private static final long WORKITEM = 100L;
    private static final long GRANT = 50L;
    private static final String DIGEST = "digest";
    private static final String PLAIN_WORKFLOW = "{\"steps\":[{\"id\":\"s1\",\"kind\":\"work\"}]}";
    private static final String HANDOFF_WORKFLOW =
            "{\"steps\":[{\"id\":\"s1\",\"kind\":\"work\"},{\"id\":\"h\",\"kind\":\"handoff\"}]}";

    private final ApprovalDao dao = mock(ApprovalDao.class);
    private final ObjectMapper mapper = new ObjectMapper();

    private static ApprovalDao.ExecutionRoute route(long dispatchId, Long agentId, Long agentVersionId, Long sdlcId,
            String status, String idempotencyKey, Long resumeFrom, String resumeMode, String workflow,
            String snapshotDigest, String fencedBy) {
        return new ApprovalDao.ExecutionRoute(dispatchId, TENANT, WORKITEM, agentId, agentVersionId, sdlcId, status,
                idempotencyKey, resumeFrom, resumeMode, workflow, snapshotDigest, fencedBy);
    }

    private static ApprovalDao.ExecutionRoute leaf(long dispatchId, String idempotencyKey) {
        return route(dispatchId, 3L, 30L, 3L, "RUNNING", idempotencyKey, null, null, PLAIN_WORKFLOW, "snap", null);
    }

    private static ApprovalDao.ExecutionRoute source(long dispatchId, String status, String workflow) {
        return route(dispatchId, 3L, 30L, 3L, status, null, null, null, workflow, "snap", null);
    }

    private Optional<ApprovalDeliveryRoute.Chain> resolve(ApprovalDao.ExecutionRoute leaf, Predicate<ApprovalDao.ExecutionRoute> approvedRoot) {
        return ApprovalDeliveryRoute.resolve(dao, mapper, TENANT, WORKITEM, leaf, GRANT, DIGEST,
                approvedRoot, (a, b) -> true);
    }

    private Optional<ApprovalDeliveryRoute.Chain> resolve(ApprovalDao.ExecutionRoute leaf) {
        return resolve(leaf, row -> true);
    }

    @Test
    void resolvesAFormalHandoffChainBackToTheApprovedRoot() {
        when(dao.findDispatchBinding(TENANT, 200L)).thenReturn(null);
        when(dao.findExecutionRoute(TENANT, WORKITEM, 150L)).thenReturn(source(150L, "SUCCEEDED", HANDOFF_WORKFLOW));
        when(dao.findDispatchBinding(TENANT, 150L)).thenReturn(new ApprovalDao.DispatchBinding(GRANT, DIGEST));

        var chain = resolve(leaf(200L, "handoff:150")).orElseThrow();

        assertEquals(150L, chain.root().dispatchId());
        assertEquals(1, chain.handoffs().size());
        assertEquals(200L, chain.handoffs().get(0).target().dispatchId());
        assertEquals(150L, chain.handoffs().get(0).source().dispatchId());
    }

    @Test
    void aDirectlyApprovedLeafWithoutHandoffsIsNotAChain() {
        when(dao.findDispatchBinding(TENANT, 200L)).thenReturn(new ApprovalDao.DispatchBinding(GRANT, DIGEST));

        assertTrue(resolve(leaf(200L, null)).isEmpty());
    }

    @Test
    void rootMustSatisfyTheApprovedRootPredicate() {
        when(dao.findDispatchBinding(TENANT, 200L)).thenReturn(null);
        when(dao.findExecutionRoute(TENANT, WORKITEM, 150L)).thenReturn(source(150L, "SUCCEEDED", HANDOFF_WORKFLOW));
        when(dao.findDispatchBinding(TENANT, 150L)).thenReturn(new ApprovalDao.DispatchBinding(GRANT, DIGEST));

        assertTrue(resolve(leaf(200L, "handoff:150"), row -> false).isEmpty());
    }

    @Test
    void bindingMustMatchTheGrantAndSpecDigest() {
        when(dao.findDispatchBinding(TENANT, 200L)).thenReturn(new ApprovalDao.DispatchBinding(GRANT + 1, DIGEST));
        assertTrue(resolve(leaf(200L, "handoff:150")).isEmpty());

        when(dao.findDispatchBinding(TENANT, 200L)).thenReturn(new ApprovalDao.DispatchBinding(GRANT, "other"));
        assertTrue(resolve(leaf(200L, "handoff:150")).isEmpty());
    }

    @Test
    void invalidLeavesAreRejected() {
        when(dao.findDispatchBinding(TENANT, 200L)).thenReturn(null);

        assertTrue(resolve(route(200L, 3L, 30L, 3L, "RUNNING", null, null, null, PLAIN_WORKFLOW, "snap", "fence")).isEmpty());
        assertTrue(resolve(route(200L, 3L, 30L, 3L, "RUNNING", null, null, "COMMENT_INTERACTION", PLAIN_WORKFLOW, "snap", null)).isEmpty());
        assertTrue(resolve(route(200L, null, 30L, 3L, "RUNNING", null, null, null, PLAIN_WORKFLOW, "snap", null)).isEmpty());
        assertTrue(resolve(route(200L, 3L, 30L, 3L, "RUNNING", null, null, null, null, "snap", null)).isEmpty());
        assertTrue(resolve(route(200L, 3L, 30L, 3L, "RUNNING", null, null, null, PLAIN_WORKFLOW, null, null)).isEmpty());
    }

    @Test
    void malformedOrNonPositiveHandoffKeysYieldNoSource() {
        when(dao.findDispatchBinding(TENANT, 200L)).thenReturn(null);
        for (String key : new String[]{null, "other:5", "handoff:0", "handoff:x", "handoff:"}) {
            assertTrue(resolve(leaf(200L, key)).isEmpty(), key);
        }
    }

    @Test
    void handoffSourceMustBeOlderThanTheCurrentDispatch() {
        when(dao.findDispatchBinding(TENANT, 200L)).thenReturn(null);
        assertTrue(resolve(leaf(200L, "handoff:300")).isEmpty());
    }

    @Test
    void handoffSourceMustHaveSucceededWithAHandoffStep() {
        when(dao.findDispatchBinding(TENANT, 200L)).thenReturn(null);
        when(dao.findExecutionRoute(TENANT, WORKITEM, 150L)).thenReturn(source(150L, "FAILED", HANDOFF_WORKFLOW));
        assertTrue(resolve(leaf(200L, "handoff:150")).isEmpty());

        when(dao.findExecutionRoute(TENANT, WORKITEM, 150L)).thenReturn(source(150L, "SUCCEEDED", PLAIN_WORKFLOW));
        assertTrue(resolve(leaf(200L, "handoff:150")).isEmpty());
    }

    @Test
    void recoveryRequiresAnIdenticalTargetAndWorkflow() {
        when(dao.findDispatchBinding(TENANT, 200L)).thenReturn(null);
        ApprovalDao.ExecutionRoute recovery = route(200L, 3L, 30L, 3L, "RUNNING", null, 150L, "RECOVERY",
                PLAIN_WORKFLOW, "snap", null);
        when(dao.findExecutionRoute(TENANT, WORKITEM, 150L)).thenReturn(
                route(150L, 3L, 31L, 3L, "SUCCEEDED", null, null, null, PLAIN_WORKFLOW, "snap", null));
        assertTrue(resolve(recovery).isEmpty());

        when(dao.findExecutionRoute(TENANT, WORKITEM, 150L)).thenReturn(
                route(150L, 3L, 30L, 3L, "SUCCEEDED", null, null, null, PLAIN_WORKFLOW, "snap", null));
        assertTrue(ApprovalDeliveryRoute.resolve(dao, mapper, TENANT, WORKITEM, recovery, GRANT, DIGEST,
                row -> true, (a, b) -> false).isEmpty());
    }

    @Test
    void recoveryFollowsTheResumeParent() {
        when(dao.findDispatchBinding(TENANT, 200L)).thenReturn(null);
        when(dao.findExecutionRoute(TENANT, WORKITEM, 150L)).thenReturn(
                route(150L, 3L, 30L, 3L, "SUCCEEDED", null, null, null, PLAIN_WORKFLOW, "snap", null));
        ApprovalDao.ExecutionRoute recovery = route(200L, 3L, 30L, 3L, "RUNNING", null, 150L, "RECOVERY",
                PLAIN_WORKFLOW, "snap", null);

        assertTrue(resolve(recovery).isEmpty());
    }

    @Test
    void invalidRoutesAreRejectedOnEveryTargetField() {
        when(dao.findDispatchBinding(anyLong(), anyLong())).thenReturn(null);
        assertTrue(resolve(new ApprovalDao.ExecutionRoute(200L, 2L, WORKITEM, 3L, 30L, 3L, "RUNNING",
                null, null, null, PLAIN_WORKFLOW, "snap", null)).isEmpty());
        assertTrue(resolve(new ApprovalDao.ExecutionRoute(200L, TENANT, 999L, 3L, 30L, 3L, "RUNNING",
                null, null, null, PLAIN_WORKFLOW, "snap", null)).isEmpty());
        assertTrue(resolve(new ApprovalDao.ExecutionRoute(0L, TENANT, WORKITEM, 3L, 30L, 3L, "RUNNING",
                null, null, null, PLAIN_WORKFLOW, "snap", null)).isEmpty());
        assertTrue(resolve(route(200L, 3L, null, 3L, "RUNNING", null, null, null, PLAIN_WORKFLOW, "snap", null)).isEmpty());
        assertTrue(resolve(route(200L, 3L, 30L, null, "RUNNING", null, null, null, PLAIN_WORKFLOW, "snap", null)).isEmpty());
        assertTrue(resolve(route(200L, 3L, 30L, 3L, "RUNNING", null, null, "SIDE_INTERACTION",
                PLAIN_WORKFLOW, "snap", null)).isEmpty());
    }

    @Test
    void resolvesMultiHopHandoffChains() {
        when(dao.findDispatchBinding(TENANT, 300L)).thenReturn(null);
        when(dao.findExecutionRoute(TENANT, WORKITEM, 200L)).thenReturn(
                route(200L, 3L, 30L, 3L, "SUCCEEDED", "handoff:150", null, null, HANDOFF_WORKFLOW, "snap", null));
        when(dao.findDispatchBinding(TENANT, 200L)).thenReturn(null);
        when(dao.findExecutionRoute(TENANT, WORKITEM, 150L)).thenReturn(
                route(150L, 3L, 30L, 3L, "SUCCEEDED", null, null, null, HANDOFF_WORKFLOW, "snap", null));
        when(dao.findDispatchBinding(TENANT, 150L)).thenReturn(new ApprovalDao.DispatchBinding(GRANT, DIGEST));

        var chain = resolve(leaf(300L, "handoff:200")).orElseThrow();

        assertEquals(150L, chain.root().dispatchId());
        assertEquals(2, chain.handoffs().size());
        assertEquals(300L, chain.handoffs().get(0).target().dispatchId());
        assertEquals(200L, chain.handoffs().get(1).target().dispatchId());
    }
}
