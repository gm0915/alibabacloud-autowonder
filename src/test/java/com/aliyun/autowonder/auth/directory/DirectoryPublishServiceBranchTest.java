package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.auth.federation.FederatedIdentityDO;
import com.aliyun.autowonder.auth.federation.FederatedIdentityDao;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.user.UserDO;
import com.aliyun.autowonder.user.UserDao;
import com.aliyun.autowonder.user.origin.UserCreationEvidenceDao;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.*;

/** Branch coverage for proposal, approval/rejection, snapshot apply and tree validation. */
class DirectoryPublishServiceBranchTest {

    private static final class Fixture {
        final DirectoryWriteDao dao = mock(DirectoryWriteDao.class);
        final DirectoryObjectDao objects = mock(DirectoryObjectDao.class);
        final DirectoryConfigurationService configs = mock(DirectoryConfigurationService.class);
        final UserDao users = mock(UserDao.class);
        final UserCreationEvidenceDao evidence = mock(UserCreationEvidenceDao.class);
        final DirectoryAttributeService attributes = mock(DirectoryAttributeService.class);
        final DirectoryRoleService roleService = mock(DirectoryRoleService.class);
        final DirectoryProposalDao proposals = mock(DirectoryProposalDao.class);
        final DirectoryPageStore pages = mock(DirectoryPageStore.class);
        final DirectoryCursorDao cursors = mock(DirectoryCursorDao.class);
        final DirectoryReferenceDao references = mock(DirectoryReferenceDao.class);
        final DirectoryRelationDao relationDao = mock(DirectoryRelationDao.class);
        final DirectoryLoginSubjectService loginSubjects =
                mock(DirectoryLoginSubjectService.class);
        final FederatedIdentityDao identities = mock(FederatedIdentityDao.class);
        final DirectoryPublishService service;

        Fixture() {
            service =
                    new DirectoryPublishService(
                            dao,
                            objects,
                            configs,
                            new DirectoryMappingService(),
                            users,
                            evidence);
            ReflectionTestUtils.setField(service, "attributes", attributes);
            ReflectionTestUtils.setField(service, "roleService", roleService);
            ReflectionTestUtils.setField(service, "proposals", proposals);
            ReflectionTestUtils.setField(service, "pages", pages);
            ReflectionTestUtils.setField(service, "cursors", cursors);
            ReflectionTestUtils.setField(service, "references", references);
            ReflectionTestUtils.setField(service, "relationDao", relationDao);
            ReflectionTestUtils.setField(service, "loginSubjects", loginSubjects);
            ReflectionTestUtils.setField(service, "identities", identities);
            when(relationDao.listBySource(anyLong())).thenReturn(List.of());
            when(objects.listBySource(anyLong())).thenReturn(List.of());
        }
    }

    @Test
    void publishLeasedRejectsForeignOwnerThenDelegatesPreviewWithDefaultThresholds() {
        var f = new Fixture();
        when(f.dao.lockSource(1L)).thenReturn(source("SCIM", 1));
        when(f.dao.leaseOwner(1L)).thenReturn("other", "owner");
        var config = config(1L, 1L);
        when(f.configs.required(1L)).thenReturn(config);
        when(f.configs.config(config)).thenReturn(Map.of("authoritative", true));
        when(f.configs.rules(config)).thenReturn(List.of(rule("externalId", "id")));
        var result =
                new DirectoryPullResult(
                        List.of(object("USER", "employee", 1)),
                        List.of(),
                        Map.of("employee", Map.of("id", "employee")));

        assertThrows(
                BizException.class,
                () -> f.service.publishLeased(1L, 1L, result, true, "owner"));

        var preview = f.service.publishLeased(1L, 1L, result, true, "owner");
        assertEquals("PREVIEW", preview.get("status"));
        assertEquals(1L, ((Number) preview.get("users")).longValue());
        assertEquals(1L, ((Number) preview.get("objects")).longValue());
        assertEquals(0L, ((Number) preview.get("inactive")).longValue());
        assertEquals(1L, ((Number) preview.get("version")).longValue());
        verify(f.dao, never()).upsertObject(any());
        verify(f.roleService, never()).recompute(anyLong());
    }

    @Test
    void publishRejectsMissingSourceVersionMismatchTreeAndStableIdMismatch() {
        var f = new Fixture();
        var result =
                new DirectoryPullResult(
                        List.of(object("USER", "employee", 1)),
                        List.of(),
                        Map.of("employee", Map.of("id", "employee")));

        when(f.dao.lockSource(1L)).thenReturn(null);
        assertThrows(BizException.class, () -> f.service.publish(1L, 1L, result, false));

        when(f.dao.lockSource(1L)).thenReturn(source("SCIM", 1));
        var config = config(2L, 2L);
        when(f.configs.required(1L)).thenReturn(config);
        when(f.configs.rules(config)).thenReturn(List.of(rule("externalId", "id")));
        assertThrows(BizException.class, () -> f.service.publish(1L, 1L, result, false));

        var badId =
                new DirectoryPullResult(
                        List.of(object("USER", "employee", 1)),
                        List.of(),
                        Map.of("employee", Map.of("id", "different")));
        assertThrows(BizException.class, () -> f.service.publish(1L, 2L, badId, false));

        var duplicate =
                new DirectoryPullResult(
                        List.of(
                                object("USER", "employee", 1),
                                object("USER", "employee", 1)),
                        List.of(),
                        Map.of("employee", Map.of("id", "employee")));
        assertThrows(BizException.class, () -> f.service.publish(1L, 2L, duplicate, false));
    }

    @Test
    void publishAppliesFullSnapshotWithRelationsReferencesAndCursor() {
        var f = new Fixture();
        when(f.dao.lockSource(1L)).thenReturn(source("LDAP", 1));
        var config = config(2L, 2L);
        when(f.configs.required(1L)).thenReturn(config);
        when(f.configs.config(config))
                .thenReturn(
                        Map.<String, Object>of(
                                "authoritative", true,
                                "batchDisableLimit", 100,
                                "batchDisableRatio", 0.9));
        when(f.configs.rules(config))
                .thenReturn(
                        List.of(
                                rule("externalId", "id"),
                                rule("departmentIds", "dept"),
                                rule("primaryDepartmentId", "primary"),
                                rule("managerId", "manager")));

        var employee = object("USER", "employee", 1);
        var boss = object("USER", "boss", 1);
        var emp2 = object("USER", "emp2", 1);
        var dept = object("ORG", "d1", 1);
        var group = object("GROUP", "g1", 1);
        String longDn = "cn=" + "x".repeat(300);
        String longManager = "y".repeat(300);
        group.setAttributesJson(
                "{\"_unresolvedMembers\":[\"cn=short\",\""
                        + longDn
                        + "\"],\"_unresolvedManagerDn\":\""
                        + longManager
                        + "\"}");

        var previousEmployee = object("USER", "employee", 1);
        when(f.objects.listBySource(1L)).thenReturn(List.of(previousEmployee));
        when(f.dao.object(1L, "ORG", "d1")).thenReturn(dept);

        var previousEmployeeDept = relation("USER", "employee", "d1", "MEMBER_OF");
        var previousBossDept = relation("USER", "boss", "d1", "MEMBER_OF");
        var previousBossManager = relation("USER", "boss", "emp-x", "MANAGED_BY");
        var ghostRelation = relation("USER", "ghost", "d1", "MEMBER_OF");
        when(f.relationDao.listBySource(1L))
                .thenReturn(
                        List.of(
                                previousEmployeeDept,
                                previousBossDept,
                                previousBossManager,
                                ghostRelation));
        when(f.dao.misses(1L, "USER", "ghost")).thenReturn(1);

        var link = link(7L);
        when(f.dao.link(eq(1L), anyString())).thenReturn(link);
        var user = user(7L, 0, 0);
        when(f.users.lockById(7L)).thenReturn(user);

        var resultRelation = relation("USER", "employee", "g1", "MEMBER_OF");
        var userMap = new LinkedHashMap<String, Map<String, Object>>();
        userMap.put(
                "employee",
                Map.<String, Object>of(
                        "id", "employee",
                        "dept", List.of("d1"),
                        "primary", "d1",
                        "manager", "boss"));
        userMap.put("boss", Map.of("id", "boss"));
        userMap.put("emp2", Map.of("id", "emp2", "manager", "ghost"));
        var result =
                new DirectoryPullResult(
                        List.of(employee, boss, emp2, dept, group),
                        List.of(resultRelation),
                        userMap,
                        "cursor-1",
                        "FULL",
                        Set.of());

        var outcome = f.service.publish(1L, 2L, result, false);

        assertEquals("SUCCEEDED", outcome.get("status"));
        assertEquals(3L, ((Number) outcome.get("users")).longValue());
        assertEquals(5L, ((Number) outcome.get("objects")).longValue());
        assertEquals(0L, ((Number) outcome.get("inactive")).longValue());
        assertEquals(2L, ((Number) outcome.get("version")).longValue());

        verify(f.dao).clearRelations(1L);
        verify(f.dao).relation(previousBossDept);
        verify(f.dao).relation(previousBossManager);
        verify(f.dao).relation(ghostRelation);
        verify(f.dao, never()).relation(previousEmployeeDept);
        verify(f.dao).relation(resultRelation);
        assertEquals(1L, resultRelation.getSourceId());

        verify(f.references).reset(1L);
        verify(f.references)
                .unresolved(1L, "g1", "cn=short", "GROUP_MEMBER", 2L);
        verify(f.references)
                .unresolved(
                        1L,
                        "g1",
                        DirectoryConfigurationService.digest(longDn),
                        "GROUP_MEMBER",
                        2L);
        verify(f.references)
                .unresolved(
                        1L,
                        "g1",
                        DirectoryConfigurationService.digest(longManager),
                        "MANAGED_BY",
                        2L);
        verify(f.references).unresolved(1L, "emp2", "ghost", "MANAGED_BY", 2L);

        var relations = ArgumentCaptor.forClass(DirectoryRelationDO.class);
        verify(f.dao, atLeast(4)).relation(relations.capture());
        assertTrue(
                relations.getAllValues().stream()
                        .anyMatch(
                                r ->
                                        "employee".equals(r.getOwnerExternalId())
                                                && "d1".equals(r.getTargetExternalId())
                                                && Integer.valueOf(1).equals(r.getIsPrimary())
                                                && Long.valueOf(1L).equals(r.getSourceId())));
        assertTrue(
                relations.getAllValues().stream()
                        .anyMatch(
                                r ->
                                        "employee".equals(r.getOwnerExternalId())
                                                && "boss".equals(r.getTargetExternalId())
                                                && "MANAGED_BY".equals(r.getRelationType())));

        verify(f.dao).linkStatus(1L, "employee", "ACTIVE");
        verify(f.dao).linkStatus(1L, "boss", "ACTIVE");
        verify(f.dao).linkStatus(1L, "emp2", "ACTIVE");
        verify(f.dao, times(3)).resume(1L, 7L);
        verify(f.roleService, atLeast(3)).recomputeForUser(1L, 7L);
        verify(f.attributes, atLeast(3)).apply(eq(1L), eq(7L), any());
        verify(f.roleService).recompute(1L);
        verify(f.dao).synced(1L);
        verify(f.cursors).save(1L, 2L, "cursor-1", true);
        verify(f.pages).completeCurrent();
    }

    @Test
    void publishRejectsOutOfRangeBatchThresholdsBeforePreview() {
        var f = new Fixture();
        when(f.dao.lockSource(1L)).thenReturn(source("SCIM", 1));
        var config = config(2L, 2L);
        when(f.configs.required(1L)).thenReturn(config);
        when(f.configs.rules(config)).thenReturn(List.of(rule("externalId", "id")));
        var result =
                new DirectoryPullResult(
                        List.of(object("USER", "employee", 1)),
                        List.of(),
                        Map.of("employee", Map.of("id", "employee")));

        when(f.configs.config(config)).thenReturn(Map.of("batchDisableLimit", 0));
        assertThrows(BizException.class, () -> f.service.publish(1L, 2L, result, true));

        when(f.configs.config(config)).thenReturn(Map.of("batchDisableRatio", 0));
        assertThrows(BizException.class, () -> f.service.publish(1L, 2L, result, true));

        when(f.configs.config(config)).thenReturn(Map.of("batchDisableRatio", 1.5));
        assertThrows(BizException.class, () -> f.service.publish(1L, 2L, result, true));
    }

    @Test
    void removedOrgNodeTriggersPendingReviewProposalWithPayloadAndStats() {
        var f = new Fixture();
        when(f.dao.lockSource(1L)).thenReturn(source("SCIM", 1));
        var config = config(2L, 2L);
        when(f.configs.required(1L)).thenReturn(config);
        when(f.configs.config(config)).thenReturn(Map.of("authoritative", false));
        when(f.configs.rules(config)).thenReturn(List.of(rule("externalId", "id")));
        when(f.objects.listBySource(1L)).thenReturn(List.of(object("ORG", "old-dept", 1)));
        when(f.proposals.pending(eq(1L), eq(2L), anyString())).thenReturn(null);
        var result =
                new DirectoryPullResult(
                        List.of(object("USER", "employee", 1)),
                        List.of(),
                        Map.of("employee", Map.of("id", "employee")));

        var outcome = f.service.publish(1L, 2L, result, false);

        assertEquals("PENDING_REVIEW", outcome.get("status"));
        assertEquals(1L, ((Number) outcome.get("users")).longValue());
        assertEquals(0L, ((Number) outcome.get("inactive")).longValue());
        assertEquals(2L, ((Number) outcome.get("version")).longValue());
        assertNotNull(outcome.get("proposalId"));
        var inserted = ArgumentCaptor.forClass(DirectoryProposalDO.class);
        verify(f.proposals).insert(inserted.capture());
        var proposal = inserted.getValue();
        assertEquals("PENDING_REVIEW", proposal.getStatus());
        assertEquals(1L, proposal.getSourceId());
        assertEquals(2L, proposal.getVersion());
        assertNotNull(proposal.getPayloadJson());
        assertNotNull(proposal.getFingerprint());
        assertTrue(proposal.getStatsJson().contains("\"missing\":0"));
        verify(f.dao, never()).upsertObject(any());
        verify(f.roleService, never()).recompute(anyLong());
    }

    @Test
    void pendingProposalWithSameFingerprintIsReusedWithoutDuplicateInsert() {
        var f = new Fixture();
        when(f.dao.lockSource(1L)).thenReturn(source("SCIM", 1));
        var config = config(2L, 2L);
        when(f.configs.required(1L)).thenReturn(config);
        when(f.configs.config(config)).thenReturn(Map.of());
        when(f.configs.rules(config)).thenReturn(List.of(rule("externalId", "id")));
        when(f.objects.listBySource(1L)).thenReturn(List.of(object("ORG", "old-dept", 1)));
        var existing = new DirectoryProposalDO();
        existing.setId("existing-proposal");
        existing.setStatus("PENDING_REVIEW");
        when(f.proposals.pending(eq(1L), eq(2L), anyString())).thenReturn(existing);
        var result =
                new DirectoryPullResult(
                        List.of(object("USER", "employee", 1)),
                        List.of(),
                        Map.of("employee", Map.of("id", "employee")));

        var outcome = f.service.publish(1L, 2L, result, false);

        assertEquals("PENDING_REVIEW", outcome.get("status"));
        assertEquals("existing-proposal", outcome.get("proposalId"));
        verify(f.proposals, never()).insert(any());
    }

    @Test
    void singleExplicitDisableSkipsProposalAndPublishesIncrementalCursor() {
        var f = new Fixture();
        ReflectionTestUtils.setField(f.service, "references", null);
        ReflectionTestUtils.setField(f.service, "pages", null);
        when(f.dao.lockSource(1L)).thenReturn(source("SCIM", 1));
        var config = config(2L, 2L);
        when(f.configs.required(1L)).thenReturn(config);
        when(f.configs.config(config)).thenReturn(Map.of("authoritative", true));
        when(f.configs.rules(config)).thenReturn(List.of(rule("externalId", "id")));
        var previous = object("USER", "employee", 1);
        when(f.objects.listBySource(1L)).thenReturn(List.of(previous));
        when(f.dao.link(1L, "employee")).thenReturn(link(5L));
        when(f.users.lockById(5L)).thenReturn(user(5L, 0, 0));
        var result =
                new DirectoryPullResult(
                        List.of(object("USER", "employee", 0)),
                        List.of(),
                        Map.of("employee", Map.of("id", "employee")),
                        "cursor-2",
                        "INCREMENTAL",
                        Set.of("employee"));

        var outcome = f.service.publish(1L, 2L, result, false);

        assertEquals("SUCCEEDED", outcome.get("status"));
        assertEquals(1L, ((Number) outcome.get("inactive")).longValue());
        verify(f.dao).linkStatus(1L, "employee", "RELEASED");
        verify(f.attributes).release(1L, 5L);
        verify(f.dao).suspension(1L, 5L, 1);
        verify(f.dao).revokePersonalTokens(5L);
        verify(f.roleService).recomputeForUser(1L, 5L);
        verify(f.dao, never()).resume(anyLong(), anyLong());
        verify(f.cursors).save(1L, 2L, "cursor-2", false);
        verify(f.pages, never()).completeCurrent();
    }

    @Test
    void publishRejectsDisabledSourceAndUncheckedConfiguration() {
        var f = new Fixture();
        var result =
                new DirectoryPullResult(
                        List.of(object("USER", "employee", 1)),
                        List.of(),
                        Map.of("employee", Map.of("id", "employee")));

        var config = config(2L, 2L);
        when(f.configs.required(1L)).thenReturn(config);
        when(f.configs.config(config)).thenReturn(Map.of());
        when(f.configs.rules(config)).thenReturn(List.of(rule("externalId", "id")));

        when(f.dao.lockSource(1L)).thenReturn(source("SCIM", 0));
        when(f.dao.link(1L, "employee")).thenReturn(link(5L));
        when(f.users.lockById(5L)).thenReturn(user(5L, 0, 0));
        assertThrows(BizException.class, () -> f.service.publish(1L, 2L, result, false));

        when(f.dao.lockSource(1L)).thenReturn(source("SCIM", 1));
        config.setCheckedVersion(1L);
        assertThrows(BizException.class, () -> f.service.publish(1L, 2L, result, false));
    }

    @Test
    void approveRejectsInvalidProposalAndIncompleteFinishUpdate() {
        var f = new Fixture();
        ReflectionTestUtils.setField(f.service, "references", null);
        ReflectionTestUtils.setField(f.service, "pages", null);
        ReflectionTestUtils.setField(f.service, "cursors", null);
        when(f.dao.lockSource(1L)).thenReturn(source("SCIM", 1));
        var config = config(2L, 2L);
        when(f.configs.required(1L)).thenReturn(config);
        when(f.configs.config(config)).thenReturn(Map.of());
        when(f.configs.rules(config)).thenReturn(List.of(rule("externalId", "id")));
        when(f.dao.link(1L, "employee")).thenReturn(link(5L));
        when(f.users.lockById(5L)).thenReturn(user(5L, 0, 0));
        var fresh =
                new DirectoryPullResult(
                        List.of(object("USER", "employee", 1)),
                        List.of(),
                        Map.of("employee", Map.of("id", "employee")));

        when(f.proposals.lock(1L, "p1")).thenReturn(null);
        assertThrows(BizException.class, () -> f.service.approve(1L, "p1", fresh, 42L));

        var proposal = new DirectoryProposalDO();
        proposal.setId("p1");
        proposal.setSourceId(1L);
        proposal.setVersion(2L);
        proposal.setStatus("APPROVED");
        when(f.proposals.lock(1L, "p1")).thenReturn(proposal);
        assertThrows(BizException.class, () -> f.service.approve(1L, "p1", fresh, 42L));

        proposal.setStatus("PENDING_REVIEW");
        proposal.setVersion(99L);
        assertThrows(BizException.class, () -> f.service.approve(1L, "p1", fresh, 42L));

        proposal.setVersion(2L);
        proposal.setFingerprint("wrong");
        assertThrows(BizException.class, () -> f.service.approve(1L, "p1", fresh, 42L));

        proposal.setFingerprint(DirectoryPublishService.fingerprint(fresh));
        when(f.proposals.finish(proposal)).thenReturn(0);
        assertThrows(BizException.class, () -> f.service.approve(1L, "p1", fresh, 42L));
        verify(f.proposals).finish(proposal);
    }

    @Test
    void approvePublishesFreshSnapshotAndHandlesMissingPriorObjects() {
        var f = new Fixture();
        ReflectionTestUtils.setField(f.service, "references", null);
        ReflectionTestUtils.setField(f.service, "pages", null);
        ReflectionTestUtils.setField(f.service, "cursors", null);
        when(f.dao.lockSource(1L)).thenReturn(source("SCIM", 1));
        var config = config(2L, 2L);
        when(f.configs.required(1L)).thenReturn(config);
        when(f.configs.config(config)).thenReturn(Map.of("authoritative", false));
        when(f.configs.rules(config)).thenReturn(List.of(rule("externalId", "id")));
        when(f.configs.config(any())).thenReturn(Map.of("authoritative", false));
        when(f.configs.rules(any())).thenReturn(List.of(rule("externalId", "id")));

        var gone = object("USER", "gone", 1);
        var gone2 = object("USER", "gone2", 1);
        var oldOrg = object("ORG", "old-org", 1);
        when(f.objects.listBySource(1L)).thenReturn(List.of(gone, gone2, oldOrg));
        when(f.dao.link(1L, "employee")).thenReturn(link(5L));
        when(f.dao.link(1L, "gone")).thenReturn(link(99L));
        when(f.dao.link(1L, "gone2")).thenReturn(null);
        when(f.users.lockById(5L)).thenReturn(user(5L, 0, 0));
        when(f.dao.misses(1L, "USER", "gone")).thenReturn(2);
        when(f.dao.misses(1L, "USER", "gone2")).thenReturn(2);
        when(f.dao.misses(1L, "ORG", "old-org")).thenReturn(1);

        var fresh =
                new DirectoryPullResult(
                        List.of(object("USER", "employee", 1)),
                        List.of(),
                        Map.of("employee", Map.of("id", "employee")));
        var proposal = new DirectoryProposalDO();
        proposal.setId("p1");
        proposal.setSourceId(1L);
        proposal.setVersion(2L);
        proposal.setStatus("PENDING_REVIEW");
        proposal.setFingerprint(DirectoryPublishService.fingerprint(fresh));
        when(f.proposals.lock(1L, "p1")).thenReturn(proposal);
        when(f.proposals.finish(proposal)).thenReturn(1);

        var outcome = f.service.approve(1L, "p1", fresh, 42L);

        assertEquals("SUCCEEDED", outcome.get("status"));
        assertEquals("APPROVED", proposal.getStatus());
        assertEquals(42L, proposal.getReviewedBy());
        verify(f.dao).missing(1L, "USER", "gone");
        verify(f.dao).missing(1L, "USER", "gone2");
        verify(f.dao).missing(1L, "ORG", "old-org");
        verify(f.dao).linkStatus(1L, "gone", "RELEASED");
        verify(f.dao).linkStatus(1L, "gone2", "RELEASED");
        verify(f.attributes).release(1L, 99L);
        verify(f.attributes, never()).release(1L, 5L);
        verify(f.roleService).recompute(1L);
        verify(f.dao).synced(1L);
        verify(f.dao, never()).resume(anyLong(), anyLong());

        var upserted = ArgumentCaptor.forClass(DirectoryObjectDO.class);
        verify(f.dao, atLeast(2)).upsertObject(upserted.capture());
        assertTrue(
                upserted.getAllValues().stream()
                        .anyMatch(
                                o ->
                                        "gone".equals(o.getExternalId())
                                                && Integer.valueOf(0).equals(o.getActive())));
        assertTrue(
                upserted.getAllValues().stream()
                        .anyMatch(
                                o ->
                                        "gone2".equals(o.getExternalId())
                                                && Integer.valueOf(0).equals(o.getActive())));
        assertFalse(
                upserted.getAllValues().stream()
                        .anyMatch(o -> "old-org".equals(o.getExternalId())));
    }

    @Test
    void rejectValidatesStatusThenMarksRejectedAndPausesSource() {
        var f = new Fixture();
        when(f.dao.lockSource(1L)).thenReturn(source("SCIM", 1));
        when(f.proposals.lock(1L, "p1")).thenReturn(null);
        assertThrows(BizException.class, () -> f.service.reject(1L, "p1", 42L));

        var proposal = new DirectoryProposalDO();
        proposal.setId("p1");
        proposal.setStatus("APPROVED");
        when(f.proposals.lock(1L, "p1")).thenReturn(proposal);
        assertThrows(BizException.class, () -> f.service.reject(1L, "p1", 42L));

        proposal.setStatus("PENDING_REVIEW");
        f.service.reject(1L, "p1", 42L);
        assertEquals("REJECTED", proposal.getStatus());
        assertEquals(42L, proposal.getReviewedBy());
        verify(f.proposals).finish(proposal);
        verify(f.dao).pauseSource(1L);
    }

    @Test
    void disableFromTrustedEventValidatesSourceAndMissingObjectThenSuspendsUser() {
        var f = new Fixture();
        when(f.dao.lockSource(1L)).thenReturn(null);
        assertThrows(BizException.class, () -> f.service.disableFromTrustedEvent(1L, "employee"));

        when(f.dao.lockSource(1L)).thenReturn(source("SCIM", 0));
        assertThrows(BizException.class, () -> f.service.disableFromTrustedEvent(1L, "employee"));

        when(f.dao.lockSource(1L)).thenReturn(source("SCIM", 1));
        var config = config(2L, 2L);
        when(f.configs.required(1L)).thenReturn(config);
        when(f.configs.config(config)).thenReturn(Map.of("authoritative", true));
        when(f.dao.object(1L, "USER", "employee")).thenReturn(null);
        f.service.disableFromTrustedEvent(1L, "employee");
        verify(f.dao, never()).upsertObject(any());

        var object = object("USER", "employee", 1);
        when(f.dao.object(1L, "USER", "employee")).thenReturn(object);
        when(f.dao.link(1L, "employee")).thenReturn(link(5L));
        when(f.users.lockById(5L)).thenReturn(user(5L, 0, 0));

        f.service.disableFromTrustedEvent(1L, "employee");

        assertEquals(0, object.getActive());
        verify(f.dao).upsertObject(object);
        verify(f.dao).linkStatus(1L, "employee", "RELEASED");
        verify(f.attributes).release(1L, 5L);
        verify(f.dao).suspension(1L, 5L, 1);
        verify(f.dao).revokePersonalTokens(5L);
        verify(f.roleService).recomputeForUser(1L, 5L);
        verify(f.roleService).recompute(1L);
    }

    @Test
    void disableFromTrustedEventSkipsSuspensionWhenSourceNotAuthoritative() {
        var f = new Fixture();
        when(f.dao.lockSource(1L)).thenReturn(source("SCIM", 1));
        var config = config(2L, 2L);
        when(f.configs.required(1L)).thenReturn(config);
        when(f.configs.config(config)).thenReturn(Map.of());
        var object = object("USER", "employee", 1);
        when(f.dao.object(1L, "USER", "employee")).thenReturn(object);
        when(f.dao.link(1L, "employee")).thenReturn(link(5L));
        when(f.users.lockById(5L)).thenReturn(user(5L, 0, 0));

        f.service.disableFromTrustedEvent(1L, "employee");

        verify(f.dao).linkStatus(1L, "employee", "RELEASED");
        verify(f.attributes).release(1L, 5L);
        verify(f.dao, never()).suspension(anyLong(), anyLong(), anyInt());
        verify(f.dao, never()).revokePersonalTokens(anyLong());
        verify(f.roleService).recompute(1L);
    }

    @Test
    void linkValidatesObjectsUsersAndExistingLinksThenPreparesLoginSubject() {
        var f = new Fixture();
        when(f.dao.lockSource(1L)).thenReturn(source("SCIM", 1));
        when(f.dao.object(1L, "USER", "employee")).thenReturn(object("USER", "employee", 1));
        when(f.users.lockById(5L)).thenReturn(null);
        assertThrows(BizException.class, () -> f.service.link(1L, "employee", 5L));

        var admin = user(5L, 0, 1);
        when(f.users.lockById(5L)).thenReturn(admin);
        assertThrows(BizException.class, () -> f.service.link(1L, "employee", 5L));

        when(f.users.lockById(5L)).thenReturn(user(5L, 0, 0));
        when(f.dao.link(1L, "employee")).thenReturn(link(5L));
        assertThrows(BizException.class, () -> f.service.link(1L, "employee", 5L));

        when(f.dao.link(1L, "employee")).thenReturn(null);
        var object = object("USER", "employee", 1);
        when(f.dao.object(1L, "USER", "employee")).thenReturn(object);
        f.service.link(1L, "employee", 5L);

        var inserted = ArgumentCaptor.forClass(DirectoryUserLinkDO.class);
        verify(f.dao).insertLink(inserted.capture());
        assertEquals(1L, inserted.getValue().getSourceId());
        assertEquals("employee", inserted.getValue().getExternalId());
        assertEquals(5L, inserted.getValue().getUserId());
        verify(f.loginSubjects).prepare(any(DirectorySourceDO.class), eq(object));
    }

    @Test
    void linkSkipsLoginSubjectPreparationWhenServiceAbsent() {
        var f = new Fixture();
        ReflectionTestUtils.setField(f.service, "loginSubjects", null);
        when(f.dao.lockSource(1L)).thenReturn(source("SCIM", 1));
        when(f.dao.object(1L, "USER", "employee")).thenReturn(object("USER", "employee", 1));
        when(f.users.lockById(5L)).thenReturn(user(5L, 0, 0));
        when(f.dao.link(1L, "employee")).thenReturn(null);

        f.service.link(1L, "employee", 5L);

        verify(f.dao).insertLink(any());
        verify(f.loginSubjects, never()).prepare(any(), any());
    }

    @Test
    void writeUserRejectsDeletedMissingUsersAndSkipsSuspensionForAdmin() {
        var f = new Fixture();
        when(f.dao.link(1L, "employee")).thenReturn(link(5L));
        when(f.users.lockById(5L)).thenReturn(null);
        assertThrows(
                BizException.class,
                () ->
                        f.service.writeUser(
                                source("SCIM", 1),
                                object("USER", "employee", 1),
                                Map.of("externalId", "employee"),
                                true));

        var deleted = user(5L, 0, 0);
        deleted.setIsDeleted(1);
        when(f.users.lockById(5L)).thenReturn(deleted);
        assertThrows(
                BizException.class,
                () ->
                        f.service.writeUser(
                                source("SCIM", 1),
                                object("USER", "employee", 1),
                                Map.of("externalId", "employee"),
                                true));

        var admin = user(5L, 0, 1);
        when(f.users.lockById(5L)).thenReturn(admin);
        f.service.writeUser(
                source("SCIM", 1),
                object("USER", "employee", 0),
                Map.of("externalId", "employee"),
                true);
        verify(f.dao).linkStatus(1L, "employee", "RELEASED");
        verify(f.attributes).release(1L, 5L);
        verify(f.dao, never()).suspension(anyLong(), anyLong(), anyInt());
        verify(f.dao, never()).revokePersonalTokens(anyLong());
        verify(f.roleService, never()).recomputeForUser(1L, 5L);
    }

    @Test
    void writeUserSkipsInactiveAccountWithoutExistingLink() {
        var f = new Fixture();
        when(f.dao.link(1L, "employee")).thenReturn(null);

        f.service.writeUser(
                source("SCIM", 1),
                object("USER", "employee", 0),
                Map.of("externalId", "employee"),
                true);

        verify(f.dao, never()).insertLink(any());
        verify(f.users, never()).insert(any());
        verify(f.dao, never()).upsertObject(any());
    }

    @Test
    void writeUserReusesFederatedBindingInsteadOfCreatingAnotherAccount() {
        var f = new Fixture();
        var proof = new DirectoryLoginSubjectDO();
        proof.setConnectionId(7L);
        proof.setIssuer("https://idp.example.test");
        proof.setSubject("employee-42");
        when(f.loginSubjects.prepare(any(), any())).thenReturn(proof);
        var binding = new FederatedIdentityDO();
        binding.setUserId(9L);
        when(f.identities.findBinding(7L, "https://idp.example.test", "employee-42"))
                .thenReturn(binding);
        when(f.dao.link(1L, "employee")).thenReturn(null);
        when(f.users.lockById(9L)).thenReturn(user(9L, 0, 0));
        when(f.dao.link(1L, "employee")).thenReturn(null);

        f.service.writeUser(
                source("SCIM", 1),
                object("USER", "employee", 1),
                Map.of("externalId", "employee", "nickname", "Employee"),
                false);

        var inserted = ArgumentCaptor.forClass(DirectoryUserLinkDO.class);
        verify(f.dao).insertLink(inserted.capture());
        assertEquals(9L, inserted.getValue().getUserId());
        verify(f.users, never()).insert(any());
        verify(f.evidence, never()).insert(any());
        verify(f.dao).linkStatus(1L, "employee", "ACTIVE");
    }

    @Test
    void validateTreeRejectsBlankDuplicateMissingParentCycleAndSelfParent() {
        assertDoesNotThrow(() -> DirectoryPublishService.validateTree(List.of()));
        var blank = object("USER", " ", 1);
        assertThrows(
                BizException.class, () -> DirectoryPublishService.validateTree(List.of(blank)));
        var noId = object("USER", "x", 1);
        noId.setExternalId(null);
        assertThrows(BizException.class, () -> DirectoryPublishService.validateTree(List.of(noId)));

        assertThrows(
                BizException.class,
                () ->
                        DirectoryPublishService.validateTree(
                                List.of(object("USER", "u1", 1), object("USER", "u1", 1))));

        var orphan = object("ORG", "child", 1);
        orphan.setParentExternalId("missing");
        assertThrows(
                BizException.class, () -> DirectoryPublishService.validateTree(List.of(orphan)));

        var cycleA = object("ORG", "a", 1);
        cycleA.setParentExternalId("b");
        var cycleB = object("ORG", "b", 1);
        cycleB.setParentExternalId("a");
        assertThrows(
                BizException.class,
                () -> DirectoryPublishService.validateTree(List.of(cycleA, cycleB)));

        var self = object("ORG", "self", 1);
        self.setParentExternalId("self");
        assertThrows(BizException.class, () -> DirectoryPublishService.validateTree(List.of(self)));

        var root = object("ORG", "root", 1);
        var child = object("ORG", "child2", 1);
        child.setParentExternalId("root");
        DirectoryPublishService.validateTree(List.of(root, child));
    }

    @Test
    void fingerprintIsStableAcrossObjectAndRelationOrdering() {
        var a = object("USER", "a", 1);
        var b = object("ORG", "b", 1);
        var r1 = relation("USER", "a", "b", "MEMBER_OF");
        var r2 = relation("GROUP", "g", "b", "MEMBER_OF");
        Map<String, Map<String, Object>> usersFirst = new LinkedHashMap<>();
        usersFirst.put("b", Map.of("id", "b"));
        usersFirst.put("a", Map.of("id", "a"));
        Map<String, Map<String, Object>> usersSecond = new LinkedHashMap<>();
        usersSecond.put("a", Map.of("id", "a"));
        usersSecond.put("b", Map.of("id", "b"));

        var first =
                new DirectoryPullResult(
                        List.of(a, b), List.of(r1, r2), usersFirst, null, "FULL", Set.of());
        var second =
                new DirectoryPullResult(
                        List.of(b, a), List.of(r2, r1), usersSecond, null, "FULL", Set.of());
        var different =
                new DirectoryPullResult(
                        List.of(a, b),
                        List.of(r1, r2),
                        Map.of("a", Map.of("id", "changed")),
                        null,
                        "FULL",
                        Set.of());

        String fingerprint = DirectoryPublishService.fingerprint(first);
        assertEquals(fingerprint, DirectoryPublishService.fingerprint(second));
        assertNotEquals(fingerprint, DirectoryPublishService.fingerprint(different));
        assertEquals(64, fingerprint.length());
    }

    private static DirectorySourceDO source(String type, int enabled) {
        var source = new DirectorySourceDO();
        source.setId(1L);
        source.setSourceType(type);
        source.setEnabled(enabled);
        return source;
    }

    private static DirectoryConfigurationDO config(Long version, Long checked) {
        var config = new DirectoryConfigurationDO();
        config.setSourceId(1L);
        config.setVersion(version);
        config.setCheckedVersion(checked);
        config.setConfigJson("{}");
        config.setMappingsJson("[]");
        return config;
    }

    private static DirectoryObjectDO object(String type, String externalId, Integer active) {
        var object = new DirectoryObjectDO();
        object.setObjectType(type);
        object.setExternalId(externalId);
        object.setActive(active);
        object.setAttributesJson("{}");
        return object;
    }

    private static DirectoryRelationDO relation(
            String ownerType, String owner, String target, String relationType) {
        var relation = new DirectoryRelationDO();
        relation.setOwnerType(ownerType);
        relation.setOwnerExternalId(owner);
        relation.setRelationType(relationType);
        relation.setTargetExternalId(target);
        return relation;
    }

    private static Map<String, Object> rule(String target, String path) {
        var rule = new LinkedHashMap<String, Object>();
        rule.put("target", target);
        rule.put("sourcePath", path);
        rule.put("transform", "NONE");
        rule.put("emptyPolicy", "externalId".equals(target) ? "REJECT" : "KEEP");
        return rule;
    }

    private static DirectoryUserLinkDO link(Long userId) {
        var link = new DirectoryUserLinkDO();
        link.setSourceId(1L);
        link.setExternalId("employee");
        link.setUserId(userId);
        link.setStatus("ACTIVE");
        return link;
    }

    private static UserDO user(Long id, int status, int admin) {
        var user = new UserDO();
        user.setId(id);
        user.setStatus(status);
        user.setIsAdmin(admin);
        user.setIsDeleted(0);
        return user;
    }
}
