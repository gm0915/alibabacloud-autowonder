package com.aliyun.autowonder.approval;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.dispatch.DispatchDO;
import com.aliyun.autowonder.taskpackage.PackageContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.sql.Timestamp;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ApprovalServiceEdgePathsTest {

    private final ApprovalDao dao = mock(ApprovalDao.class);
    private final DiscussionService discussions = mock(DiscussionService.class);
    private final ChiefReadinessService chief = mock(ChiefReadinessService.class);
    private final ApprovalService service = new ApprovalService(dao, discussions, chief, new ObjectMapper());

    private static final Timestamp NOW = new Timestamp(1_700_000_000_000L);

    private static ApprovalDao.PolicyRow policy() {
        return new ApprovalDao.PolicyRow(1L, 1L, 1, "PUBLISHED", "r", 99L, NOW);
    }

    private static ChiefReadinessService.Readiness ready() {
        return new ChiefReadinessService.Readiness(true, 3L, 4L, null, 30L);
    }

    private static DiscussionDao.WorkitemState state(String category) {
        return new DiscussionDao.WorkitemState(100L, "t", "c", category, "doing", "进行中", 3L, 7L, 7L);
    }

    private static DispatchDO dispatch(Long id) {
        var dispatch = new DispatchDO();
        dispatch.setTenantId(1L);
        dispatch.setWorkitemId(100L);
        dispatch.setId(id);
        return dispatch;
    }

    @Test
    void currentPolicyReadsModulesGroupsAndChiefReadiness() {
        when(dao.findPublished(1L)).thenReturn(policy());
        when(dao.listModules(1L)).thenReturn(List.of(
                new ApprovalDao.ModuleRow(2L, "auth", "账号", "范围", "in", "out")));
        when(dao.listGroups(1L)).thenReturn(List.of(
                new ApprovalDao.GroupRow(3L, "MODULE:auth", "ANY", 1, 7L, false, true)));
        when(dao.memberIds(3L)).thenReturn(List.of(7L));
        when(chief.inspect(1L)).thenReturn(ready());

        var view = service.currentPolicy(1L).orElseThrow();

        assertEquals(1, view.version());
        assertEquals("auth", view.modules().get(0).moduleKey());
        assertEquals(7L, view.groups().get(0).requiredUserId());
        assertTrue(view.groups().get(0).protectedGroup());
        assertEquals(ready(), view.chief());

        when(dao.findPublished(1L)).thenReturn(null);
        assertTrue(service.currentPolicy(1L).isEmpty());
    }

    @Test
    void requirePolicyRejectsUnpublishedWorkspace() {
        when(dao.findPublished(1L)).thenReturn(null);
        assertEquals("approval.error.policy_invalid",
                assertThrows(BizException.class, () -> service.requirePolicy(1L)).getMessageKey());

        when(dao.findPublished(1L)).thenReturn(policy());
        assertEquals(1, service.requirePolicy(1L).versionNo());
    }

    @Test
    void publishDefaultsBlankReasonAndInvalidatesPreviousApprovals() {
        when(dao.lockPublished(1L)).thenReturn(null);
        when(chief.requireReady(1L)).thenReturn(ready());
        when(dao.eligibleReviewerIds(anyLong(), anyCollection())).thenReturn(java.util.Set.of(7L, 8L));
        when(dao.maxVersion(1L)).thenReturn(null);
        when(dao.insertPolicy(eq(1L), eq(1), eq("PUBLISHED"), eq("policy-published"), eq(5L))).thenReturn(11L);
        when(dao.insertModule(eq(11L), anyString(), anyString(), anyString(), any(), any())).thenReturn(2L);
        when(dao.insertGroup(eq(11L), anyString(), anyString(), anyInt(), any(), anyBoolean(), anyBoolean())).thenReturn(3L);
        when(dao.findPolicy(11L)).thenReturn(new ApprovalDao.PolicyRow(11L, 1L, 1, "PUBLISHED", "r", 5L, NOW));
        when(dao.listModules(11L)).thenReturn(List.of());
        when(dao.listGroups(11L)).thenReturn(List.of());
        when(chief.inspect(1L)).thenReturn(ready());

        service.publish(1L, 5L, new ApprovalService.PublishPolicyRequest("   ",
                List.of(new ApprovalService.ModuleSpec("auth", "账号", "范围", null, null)),
                List.of(new ApprovalService.GroupSpec("MODULE:auth", "any", 1, null, false, false, List.of(7L)),
                        new ApprovalService.GroupSpec("FALLBACK", "ANY", 1, null, true, false, List.of(8L)))));

        verify(dao).insertPolicy(1L, 1, "PUBLISHED", "policy-published", 5L);
        verify(dao).invalidateAllActiveGrants(1L, "POLICY_CHANGED");
        verify(dao).cancelAllPendingRounds(1L);
        verify(dao, times(2)).insertGroup(eq(11L), anyString(), anyString(), anyInt(), any(), anyBoolean(), anyBoolean());
    }

    @Test
    void configurationChangeAndAdmissionLockDelegate() {
        service.executionConfigurationChanged(1L, 100L);
        service.lockWorkitemForAdmission(1L, 100L);

        verify(dao).invalidateGrants(1L, 100L, "EXECUTION_CONFIG_CHANGED");
        verify(dao).cancelPendingRounds(1L, 100L, "CANCELED");
        verify(dao, times(2)).lockWorkitem(1L, 100L);
    }

    @Test
    void guidanceIsRejectedOnlyWhenAPublishedPolicyGovernsTheWorkitem() {
        assertTrue(service.authorizeGuidance(1L, null).allowed());
        assertTrue(service.authorizeGuidance(1L, 0L).allowed());

        when(dao.lockPublished(1L)).thenReturn(null);
        assertTrue(service.authorizeGuidance(1L, 100L).allowed());

        when(dao.lockPublished(1L)).thenReturn(policy());
        assertEquals("GUIDANCE_REAPPROVAL_REQUIRED", service.authorizeGuidance(1L, 100L).reason());
    }

    @Test
    void deliveryAuthorizationSurfacesEachLiveDenial() {
        when(dao.lockPublished(1L)).thenReturn(policy());
        when(chief.inspect(1L)).thenReturn(new ChiefReadinessService.Readiness(false, null, null, "CONFIGURATION_REQUIRED"));
        assertEquals("CHIEF_NOT_READY", service.authorizeDelivery(1L, 100L).reason());

        when(chief.inspect(1L)).thenReturn(ready());
        when(discussions.workitemStateForUpdate(1L, 100L)).thenReturn(null);
        assertEquals("WORKITEM_NOT_FOUND", service.authorizeDelivery(1L, 100L).reason());

        when(discussions.workitemStateForUpdate(1L, 100L)).thenReturn(state("CANCELED"));
        assertEquals("WORKITEM_TERMINAL", service.authorizeDelivery(1L, 100L).reason());

        when(discussions.workitemStateForUpdate(1L, 100L)).thenReturn(state("IN_PROGRESS"));
        when(discussions.findByWorkitemOrNull(1L, 100L)).thenReturn(null);
        assertEquals("DISCUSSION_READ_ONLY", service.authorizeDelivery(1L, 100L).reason());

        when(discussions.findByWorkitemOrNull(1L, 100L)).thenReturn(
                new DiscussionDao.DiscussionRow(10L, 1L, 100L, "key", "OPEN", 1L, null, null, 5L, NOW));
        when(discussions.refreshLifecycle(any())).thenAnswer(call -> call.getArgument(0));
        when(dao.findActiveGrant(1L, 100L)).thenReturn(null);
        assertEquals("APPROVAL_MISSING", service.authorizeDelivery(1L, 100L).reason());

        when(dao.findActiveGrant(1L, 100L)).thenReturn(new ApprovalDao.GrantRow(50L, 1L, 100L, 10L, 5L, 2,
                "d", new Timestamp(System.currentTimeMillis() + 60_000), "ACTIVE", null));
        assertEquals("POLICY_CHANGED", service.authorizeDelivery(1L, 100L).reason());
    }

    @Test
    void executionPreflightReportsDiscussionKeyAndPolicyFlag() {
        when(dao.lockPublished(1L)).thenReturn(null);
        when(discussions.findByWorkitemOrNull(1L, 100L)).thenReturn(
                new DiscussionDao.DiscussionRow(10L, 1L, 100L, "key", "OPEN", 1L, null, null, 5L, NOW));

        var result = service.executionPreflight(1L, 100L);

        assertFalse(result.enabled());
        assertTrue(result.allowed());
        assertEquals("key", result.discussionKey());

        when(discussions.findByWorkitemOrNull(1L, 100L)).thenReturn(null);
        assertNull(service.executionPreflight(1L, 100L).discussionKey());
    }

    @Test
    void latestFrozenSnapshotHandlesMissingAndMalformedSpecs() {
        when(dao.findPublished(1L)).thenReturn(null);
        assertTrue(service.latestFrozenSnapshot(1L, 100L).isEmpty());

        when(dao.findPublished(1L)).thenReturn(policy());
        when(dao.findLatestSpec(1L, 100L)).thenReturn(null);
        assertTrue(service.latestFrozenSnapshot(1L, 100L).isEmpty());

        when(dao.findLatestSpec(1L, 100L)).thenReturn(
                new ApprovalDao.SpecRow(5L, 1L, 100L, 1, "d", "{bad", "FROZEN", 99L, NOW));
        assertTrue(service.latestFrozenSnapshot(1L, 100L).isEmpty());
    }

    @Test
    void approvedFrozenSnapshotRequiresPublishedPolicyAndAdmission() {
        when(dao.lockPublished(1L)).thenReturn(null);
        assertTrue(service.approvedFrozenSnapshot(1L, 100L).isEmpty());

        when(dao.lockPublished(1L)).thenReturn(policy());
        when(chief.inspect(1L)).thenReturn(new ChiefReadinessService.Readiness(false, null, null, "CONFIGURATION_REQUIRED"));
        ApprovalPackagingDeniedException denied = assertThrows(ApprovalPackagingDeniedException.class,
                () -> service.approvedFrozenSnapshot(1L, 100L));
        assertEquals("CHIEF_NOT_READY", denied.getReason());
    }

    @Test
    void approvedInputReadRejectsIncompleteDispatches() {
        assertEquals("approval.error.execution_input_read_blocked", assertThrows(BizException.class,
                () -> service.withApprovedExecutionInputRead(new DispatchDO(), List.of(100L), false, () -> "x"))
                .getMessageKey());
    }

    @Test
    void approvedInputReadAllowsLegacyUnboundReadsWithoutPolicy() {
        when(dao.lockPublished(1L)).thenReturn(null);
        when(dao.findDispatchBinding(1L, 900L)).thenReturn(null);

        assertEquals("ok", service.withApprovedExecutionInputRead(dispatch(900L), List.of(100L), false, () -> "ok"));
        verify(dao, never()).firstPolicyPublishedAt(anyLong());
    }

    @Test
    void approvedInputReadRejectsGovernedButUnboundDispatches() {
        when(dao.lockPublished(1L)).thenReturn(policy());
        when(dao.findDispatchBinding(1L, 900L)).thenReturn(null);
        when(dao.firstPolicyPublishedAt(1L)).thenReturn(null);

        assertEquals("approval.error.execution_input_read_blocked", assertThrows(BizException.class,
                () -> service.withApprovedExecutionInputRead(dispatch(900L), List.of(100L), false, () -> "x"))
                .getMessageKey());
    }

    @Test
    void approvedInputReadEnforcesScopeFrozenInputAndBinding() {
        when(dao.findDispatchBinding(1L, 900L)).thenReturn(new ApprovalDao.DispatchBinding(50L, "d"));
        when(dao.lockPublished(1L)).thenReturn(null);
        assertEquals("approval.error.execution_input_read_blocked", assertThrows(BizException.class,
                () -> service.withApprovedExecutionInputRead(dispatch(900L), null, false, () -> "x"))
                .getMessageKey());

        when(dao.lockPublished(1L)).thenReturn(policy());
        assertEquals("approval.error.frozen_input_required", assertThrows(BizException.class,
                () -> service.withApprovedExecutionInputRead(dispatch(900L), List.of(100L), true, () -> "x"))
                .getMessageKey());

        when(dao.lockGrant(50L)).thenReturn(null);
        assertEquals("approval.error.execution_input_read_blocked", assertThrows(BizException.class,
                () -> service.withApprovedExecutionInputRead(dispatch(900L), List.of(100L), false, () -> "x"))
                .getMessageKey());
    }

    @Test
    void packageProjectionIsSkippedWithoutAnApprovalSpecDigest() {
        assertDoesNotThrow(() -> service.requireApprovedPackageProjection(new PackageContext()));
        verifyNoInteractions(dao);
    }

    @Test
    void packageProjectionRejectsMissingOrChangedSpec() {
        var context = new PackageContext();
        context.setTenantId(1L);
        context.setWorkitemId(100L);
        context.setApprovalSpecDigest("d");
        when(dao.findActiveGrant(1L, 100L)).thenReturn(null);

        ApprovalPackagingDeniedException denied = assertThrows(ApprovalPackagingDeniedException.class,
                () -> service.requireApprovedPackageProjection(context));

        assertEquals("PACKAGED_SPEC_CHANGED", denied.getReason());
    }

    @Test
    void roundViewOmitsForeignSpecsAndLegacyGroupSnapshots() {
        var round = new ApprovalDao.RoundRow(20L, 1L, 100L, 5L, 1, 1, "PENDING", 5L);
        when(dao.findSpec(5L)).thenReturn(new ApprovalDao.SpecRow(5L, 2L, 100L, 1, "d", "{}", "FROZEN", 99L, NOW));
        when(dao.listVotes(20L)).thenReturn(List.of());
        when(dao.findActiveGrant(1L, 100L)).thenReturn(null);

        var view = service.roundView(null, round);

        assertNull(view.get("executionSpec"));
        assertEquals(List.of(), view.get("selectedGroupKeys"));
        assertEquals(List.of(), view.get("groups"));
        assertNull(view.get("grant"));

        when(dao.findSpec(5L)).thenReturn(new ApprovalDao.SpecRow(5L, 1L, 100L, 1, "d", "{}", "FROZEN", 99L, NOW));
        var withPolicy = service.roundView(policy(), round);
        assertEquals(List.of(), withPolicy.get("selectedGroupKeys"));
        assertEquals(List.of(), withPolicy.get("groups"));
    }

    @Test
    void approvedReadPermitIsAbsentOutsideADispatchScopedRead() {
        assertFalse(service.canReadApprovedDiscussionArtifact(1L, 100L, 5L));
        assertTrue(service.approvedCommentIdsForRead(1L, 100L).isEmpty());
    }
}
