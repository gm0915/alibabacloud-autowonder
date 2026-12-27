package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.user.UserDO;
import com.aliyun.autowonder.user.UserDao;
import com.aliyun.autowonder.workspace.*;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.*;

/** Branch coverage for rule validation, descendant traversal, contributions and projection guards. */
class DirectoryRoleServiceBranchTest {

    private static final class Fixture {
        final DirectoryRoleDao dao = mock(DirectoryRoleDao.class);
        final DirectoryWriteDao writes = mock(DirectoryWriteDao.class);
        final DirectoryObjectDao objects = mock(DirectoryObjectDao.class);
        final DirectoryRelationDao relations = mock(DirectoryRelationDao.class);
        final DirectoryUserLinkDao links = mock(DirectoryUserLinkDao.class);
        final WorkspaceDao workspaces = mock(WorkspaceDao.class);
        final WorkspaceRoleDao roles = mock(WorkspaceRoleDao.class);
        final WorkspaceMemberDao members = mock(WorkspaceMemberDao.class);
        final UserDao users = mock(UserDao.class);
        final DirectoryLifecycleService lifecycle = mock(DirectoryLifecycleService.class);
        final DirectoryRoleService service;

        Fixture() {
            service =
                    new DirectoryRoleService(
                            dao,
                            writes,
                            objects,
                            relations,
                            links,
                            workspaces,
                            roles,
                            members);
            ReflectionTestUtils.setField(service, "users", users);
            ReflectionTestUtils.setField(service, "lifecycle", lifecycle);
        }
    }

    @Test
    void targetsIncludesOwnedAndActiveAdminWorkspacesWithOnlyOrdinaryRoles() {
        var f = new Fixture();
        when(f.workspaces.listActive())
                .thenReturn(
                        List.of(
                                workspace(1L, "Owned", 99L),
                                workspace(2L, "NoMember", 7L),
                                workspace(3L, "MemberReader", 7L),
                                workspace(4L, "DisabledAdmin", 7L),
                                workspace(5L, "Admin", 7L)));
        when(f.members.findByWorkspaceAndUser(2L, 99L)).thenReturn(null);
        when(f.members.findByWorkspaceAndUser(3L, 99L)).thenReturn(member("READ_ONLY", 0));
        when(f.members.findByWorkspaceAndUser(4L, 99L)).thenReturn(member("ADMIN", 1));
        when(f.members.findByWorkspaceAndUser(5L, 99L)).thenReturn(member("ADMIN", 0));
        when(f.roles.listByTenant(1L))
                .thenReturn(
                        List.of(
                                role(11L, "Reader", "READ_ONLY", "READ_ONLY", 0),
                                role(12L, "Admin", "ADMIN", "ADMIN", 0),
                                role(13L, "Deleted", "CUSTOM", "READ_ONLY", 1)));
        when(f.roles.listByTenant(5L))
                .thenReturn(List.of(role(21L, "Custom", "CUSTOM", "READ_WRITE", 0)));

        var targets = f.service.targets(99L);

        assertEquals(2, targets.size());
        assertEquals(1L, targets.get(0).get("workspaceId"));
        assertEquals("Owned", targets.get(0).get("workspaceName"));
        @SuppressWarnings("unchecked")
        var ownedRoles = (List<Map<String, Object>>) targets.get(0).get("roles");
        assertEquals(1, ownedRoles.size());
        assertEquals(11L, ownedRoles.get(0).get("id"));
        assertEquals("Reader", ownedRoles.get(0).get("name"));
        assertEquals("READ_ONLY", ownedRoles.get(0).get("code"));
        @SuppressWarnings("unchecked")
        var adminRoles = (List<Map<String, Object>>) targets.get(1).get("roles");
        assertEquals(1, adminRoles.size());
        assertEquals(21L, adminRoles.get(0).get("id"));
    }

    @Test
    void listDelegatesToRuleDao() {
        var f = new Fixture();
        var rule = rule("ORG", "dept");
        when(f.dao.rules(1L)).thenReturn(List.of(rule));
        assertEquals(List.of(rule), f.service.list(1L));
    }

    @Test
    void saveRejectsMissingSourceNullRulesAndTooManyRules() {
        var f = new Fixture();
        when(f.writes.lockSource(1L)).thenReturn(null);
        assertThrows(BizException.class, () -> f.service.save(1L, List.of(), 99L));

        when(f.writes.lockSource(1L)).thenReturn(new DirectorySourceDO());
        assertThrows(BizException.class, () -> f.service.save(1L, null, 99L));
        var many = new ArrayList<DirectoryRoleRuleDO>();
        for (int i = 0; i < 1001; i++) many.add(new DirectoryRoleRuleDO());
        assertThrows(BizException.class, () -> f.service.save(1L, many, 99L));
    }

    @Test
    void saveRejectsEveryInvalidNodeWorkspaceRoleAndOperatorCombination() {
        assertInvalidRule(f -> {});
        assertInvalidRule(f -> when(f.writes.object(1L, "ORG", "node")).thenReturn(null));
        assertInvalidRule(
                f -> when(f.writes.object(1L, "ORG", "node")).thenReturn(object("ORG", "node", 0)));
        assertInvalidRule(
                f -> {
                    when(f.writes.object(1L, "ORG", "node")).thenReturn(object("ORG", "node", 1));
                    when(f.workspaces.findById(10L)).thenReturn(null);
                });
        assertInvalidRule(
                f -> {
                    when(f.writes.object(1L, "ORG", "node")).thenReturn(object("ORG", "node", 1));
                    var workspace = workspace(10L, "W", 7L);
                    workspace.setStatus(1);
                    when(f.workspaces.findById(10L)).thenReturn(workspace);
                });
        assertInvalidRule(
                f -> {
                    when(f.writes.object(1L, "ORG", "node")).thenReturn(object("ORG", "node", 1));
                    when(f.workspaces.findById(10L)).thenReturn(workspace(10L, "W", 7L));
                    when(f.roles.findById(10L, 22L))
                            .thenReturn(role(22L, "Admin", "ADMIN", "ADMIN", 0));
                });
        assertInvalidRule(
                f -> {
                    when(f.writes.object(1L, "ORG", "node")).thenReturn(object("ORG", "node", 1));
                    when(f.workspaces.findById(10L)).thenReturn(workspace(10L, "W", 7L));
                    when(f.roles.findById(10L, 22L))
                            .thenReturn(role(22L, "Reader", "READ_ONLY", "READ_ONLY", 0));
                    when(f.members.findByWorkspaceAndUser(10L, 99L)).thenReturn(null);
                });
        assertInvalidRule(
                f -> {
                    when(f.writes.object(1L, "ORG", "node")).thenReturn(object("ORG", "node", 1));
                    when(f.workspaces.findById(10L)).thenReturn(workspace(10L, "W", 7L));
                    when(f.roles.findById(10L, 22L))
                            .thenReturn(role(22L, "Reader", "READ_ONLY", "READ_ONLY", 0));
                    when(f.members.findByWorkspaceAndUser(10L, 99L))
                            .thenReturn(member("READ_ONLY", 0));
                });
        assertInvalidRule(
                f -> {
                    when(f.writes.object(1L, "ORG", "node")).thenReturn(object("ORG", "node", 1));
                    when(f.workspaces.findById(10L)).thenReturn(workspace(10L, "W", 7L));
                    when(f.roles.findById(10L, 22L))
                            .thenReturn(role(22L, "Reader", "READ_ONLY", "READ_ONLY", 0));
                    when(f.members.findByWorkspaceAndUser(10L, 99L)).thenReturn(member("ADMIN", 1));
                });
        assertInvalidRule(
                f -> {
                    when(f.writes.object(1L, "ORG", "node")).thenReturn(object("ORG", "node", 1));
                    when(f.workspaces.findById(10L)).thenReturn(workspace(10L, "W", 7L));
                    when(f.roles.findById(10L, 22L))
                            .thenReturn(role(22L, "Reader", "READ_ONLY", "READ_ONLY", 0));
                });
        assertInvalidRule(
                f -> {
                    when(f.writes.object(1L, "USER", "node")).thenReturn(object("USER", "node", 1));
                },
                rule("USER", "node"));
    }

    @Test
    void saveValidatesRewritesOwnershipAndRecomputesWithoutProjection() {
        var f = new Fixture();
        when(f.writes.lockSource(1L)).thenReturn(new DirectorySourceDO());
        when(f.dao.workspaces(1L)).thenReturn(List.of(10L));
        when(f.writes.object(1L, "ORG", "node")).thenReturn(object("ORG", "node", 1));
        when(f.workspaces.findById(10L)).thenReturn(workspace(10L, "W", 99L));
        when(f.roles.findById(10L, 22L))
                .thenReturn(role(22L, "Reader", "READ_ONLY", "READ_ONLY", 0));
        var rule = rule("ORG", "node");
        when(f.dao.rules(1L)).thenReturn(List.of(rule));

        var saved = f.service.save(1L, List.of(rule), 99L);

        assertEquals(List.of(rule), saved);
        assertEquals(1L, rule.getSourceId());
        assertEquals(99L, rule.getOperatorId());
        verify(f.dao).clearRules(1L);
        verify(f.dao).insert(rule);
        verify(f.dao).clearContributions(1L);
        verify(f.workspaces).findByIdForUpdate(10L);
        verify(f.members, atLeastOnce()).findByWorkspaceAndUser(10L, 99L);
    }

    @Test
    void recomputeTraversesDescendantsAcrossPassesAndContributesOnlyMemberEdges() {
        var f = new Fixture();
        when(f.dao.workspaces(1L)).thenReturn(List.of(10L));
        when(f.writes.object(1L, "ORG", "root")).thenReturn(object("ORG", "root", 1));
        when(f.workspaces.findById(10L)).thenReturn(workspace(10L, "W", 99L));
        when(f.roles.findById(10L, 22L))
                .thenReturn(role(22L, "Reader", "READ_ONLY", "READ_ONLY", 0));
        var rule = rule("ORG", "root");
        rule.setIncludeDescendants(true);
        rule.setPriority(5);
        when(f.dao.rules(1L)).thenReturn(List.of(rule));
        when(f.objects.listBySource(1L))
                .thenReturn(
                        List.of(
                                org("grand", "child"),
                                org("child", "root"),
                                org("root", null),
                                object("GROUP", "root", 1)));
        when(f.relations.listBySource(1L))
                .thenReturn(
                        List.of(
                                edge("USER", "u1", "root", "MEMBER_OF"),
                                edge("USER", "u2", "child", "MEMBER_OF"),
                                edge("USER", "u3", "grand", "MEMBER_OF"),
                                edge("USER", "u4", "other", "MEMBER_OF"),
                                edge("GROUP", "u1", "root", "MEMBER_OF"),
                                edge("USER", "u1", "root", "MANAGED_BY"),
                                edge("USER", "unknown", "root", "MEMBER_OF")));
        when(f.links.listActiveBySource(1L))
                .thenReturn(List.of(link("u1", 5L), link("u2", 6L), link("u3", 7L)));

        f.service.recompute(1L);

        verify(f.dao, times(3)).contribute(eq(1L), anyLong(), eq(10L), eq(22L), eq(5));
        verify(f.dao).contribute(1L, 5L, 10L, 22L, 5);
        verify(f.dao).contribute(1L, 6L, 10L, 22L, 5);
        verify(f.dao).contribute(1L, 7L, 10L, 22L, 5);
        verify(f.dao, never()).contribute(eq(1L), eq(5L), eq(10L), eq(22L), eq(0));
    }

    @Test
    void recomputeSkipsInvalidRulesAndDefaultsNullPriorityToZero() {
        var f = new Fixture();
        when(f.dao.workspaces(1L)).thenReturn(List.of(10L, 11L));
        when(f.writes.object(1L, "ORG", "missing")).thenReturn(null);
        when(f.workspaces.findById(11L)).thenReturn(workspace(11L, "W", 99L));
        when(f.roles.findById(11L, 22L))
                .thenReturn(role(22L, "Reader", "READ_ONLY", "READ_ONLY", 0));
        when(f.writes.object(1L, "ORG", "valid")).thenReturn(object("ORG", "valid", 1));
        var invalid = rule("ORG", "missing");
        invalid.setWorkspaceId(10L);
        var valid = rule("ORG", "valid");
        valid.setWorkspaceId(11L);
        valid.setPriority(null);
        when(f.dao.rules(1L)).thenReturn(List.of(invalid, valid));
        when(f.objects.listBySource(1L)).thenReturn(List.of(org("valid", null)));
        when(f.relations.listBySource(1L))
                .thenReturn(List.of(edge("USER", "u1", "valid", "MEMBER_OF")));
        when(f.links.listActiveBySource(1L)).thenReturn(List.of(link("u1", 5L)));

        f.service.recompute(1L);

        verify(f.dao, never())
                .contribute(eq(1L), anyLong(), eq(10L), anyLong(), anyInt());
        verify(f.dao).contribute(1L, 5L, 11L, 22L, 0);
        verify(f.workspaces).findByIdForUpdate(10L);
    }

    @Test
    void projectionDropsManualHistoricalAndOwnershipMismatchMemberships() {
        var f = new Fixture();
        when(f.dao.workspaces(1L)).thenReturn(List.of(10L));
        when(f.users.findById(anyLong())).thenReturn(activeUser(6L));
        var workspace = workspace(10L, "W", 7L);
        when(f.workspaces.findByIdForUpdate(10L)).thenReturn(workspace);
        when(f.workspaces.findById(10L)).thenReturn(workspace);
        when(f.dao.users(10L)).thenReturn(List.of(1L, 2L, 3L, 4L, 5L, 6L));

        var historical = new WorkspaceMemberDO();
        historical.setModifierId(99L);
        when(f.dao.membershipAnyState(10L, 1L)).thenReturn(historical);

        when(f.members.findByWorkspaceAndUserForUpdate(10L, 2L)).thenReturn(member(22L, 0L));
        when(f.members.findByWorkspaceAndUserForUpdate(10L, 3L)).thenReturn(member(22L, 99L));
        when(f.members.findByWorkspaceAndUserForUpdate(10L, 4L)).thenReturn(member(22L, 0L));
        when(f.members.findByWorkspaceAndUserForUpdate(10L, 5L)).thenReturn(member(22L, 0L));
        when(f.dao.projection(10L, 3L)).thenReturn(Map.of("role_id", 22L));
        when(f.dao.projection(10L, 4L)).thenReturn(Map.of("role_id", 22L));
        when(f.dao.projection(10L, 5L)).thenReturn(Map.of("role_id", 22L));
        when(f.dao.owns(10L, 4L)).thenReturn(0);
        when(f.dao.owns(10L, 5L)).thenReturn(1);
        when(f.users.findById(5L)).thenReturn(null);
        when(f.lifecycle.isSuspended(6L)).thenReturn(true);

        f.service.recompute(1L);

        verify(f.dao, times(6)).removeProjection(eq(10L), anyLong());
        verify(f.members).softDelete(10L, 5L, 0L);
        verify(f.members, never()).softDelete(10L, 6L, 0L);
        verify(f.dao, never()).contributions(eq(10L), anyLong());
    }

    @Test
    void projectionRejectsAdminInactiveOwnerMissingWorkspaceAndSuspendedUsers() {
        var f = new Fixture();
        when(f.dao.workspaces(1L)).thenReturn(List.of(10L, 11L, 12L, 13L, 14L));
        for (long workspaceId = 10L; workspaceId <= 14L; workspaceId++) {
            long userId = workspaceId - 5L;
            when(f.workspaces.findByIdForUpdate(workspaceId))
                    .thenReturn(workspace(workspaceId, "W", 7L));
            when(f.dao.users(workspaceId)).thenReturn(List.of(userId));
            when(f.members.findByWorkspaceAndUserForUpdate(workspaceId, userId))
                    .thenReturn(member(22L, 0L));
            when(f.dao.projection(workspaceId, userId)).thenReturn(Map.of("role_id", 22L));
            when(f.dao.owns(workspaceId, userId)).thenReturn(1);
            when(f.workspaces.findById(workspaceId)).thenReturn(workspace(workspaceId, "W", 7L));
        }
        var admin = activeUser(5L);
        admin.setIsAdmin(1);
        when(f.users.findById(5L)).thenReturn(admin);
        when(f.users.findById(6L)).thenReturn(inactiveUser(6L));
        when(f.users.findById(7L)).thenReturn(activeUser(7L));
        when(f.users.findById(8L)).thenReturn(activeUser(8L));
        when(f.users.findById(9L)).thenReturn(activeUser(9L));
        when(f.workspaces.findById(12L)).thenReturn(null);
        when(f.workspaces.findById(13L)).thenReturn(workspace(13L, "W", 8L));
        when(f.lifecycle.isSuspended(9L)).thenReturn(true);

        f.service.recompute(1L);

        verify(f.members).softDelete(10L, 5L, 0L);
        verify(f.members).softDelete(11L, 6L, 0L);
        verify(f.members).softDelete(12L, 7L, 0L);
        verify(f.members).softDelete(13L, 8L, 0L);
        verify(f.members).softDelete(14L, 9L, 0L);
        verify(f.dao, times(5)).removeProjection(anyLong(), anyLong());
    }

    @Test
    void projectionAppliesWinningContributionBySnakeAndCamelKeys() {
        var f = new Fixture();
        when(f.dao.workspaces(1L)).thenReturn(List.of(10L, 11L));
        when(f.dao.users(10L)).thenReturn(List.of(5L));
        when(f.dao.users(11L)).thenReturn(List.of(6L));
        var workspace = workspace(10L, "W", 7L);
        when(f.workspaces.findByIdForUpdate(10L)).thenReturn(workspace);
        when(f.workspaces.findByIdForUpdate(11L)).thenReturn(workspace(11L, "W", 7L));
        when(f.workspaces.findById(10L)).thenReturn(workspace);
        when(f.workspaces.findById(11L)).thenReturn(workspace(11L, "W", 7L));
        when(f.users.findById(5L)).thenReturn(activeUser(5L));
        when(f.users.findById(6L)).thenReturn(activeUser(6L));
        when(f.lifecycle.isSuspended(anyLong())).thenReturn(false);

        when(f.dao.contributions(10L, 5L))
                .thenReturn(
                        List.of(
                                Map.<String, Object>of(
                                        "role_id", 22L, "priority", 10, "source_id", 3L)));
        when(f.dao.contributions(11L, 6L))
                .thenReturn(
                        List.<Map<String, Object>>of(
                                Map.<String, Object>of(
                                        "roleId", 33L, "priority", 20, "sourceId", 4L)));
        var readOnly = role(22L, "Reader", "CUSTOM", "READ_ONLY", 0);
        var readWrite = role(33L, "Writer", "CUSTOM", "READ_WRITE", 0);
        when(f.roles.findById(10L, 22L)).thenReturn(readOnly);
        when(f.roles.findById(11L, 33L)).thenReturn(readWrite);

        when(f.members.findByWorkspaceAndUserForUpdate(11L, 6L)).thenReturn(member(33L, 0L));
        when(f.dao.projection(11L, 6L)).thenReturn(Map.of("role_id", 33L));
        when(f.dao.owns(11L, 6L)).thenReturn(1);

        f.service.recompute(1L);

        var inserted = ArgumentCaptor.forClass(WorkspaceMemberDO.class);
        verify(f.members).insertOrActivate(inserted.capture());
        var created = inserted.getValue();
        assertEquals(10L, created.getTenantId());
        assertEquals(5L, created.getUserId());
        assertEquals(0, created.getStatus());
        assertEquals("READ_ONLY", created.getAccessLevel());
        assertEquals(22L, created.getRoleId());
        assertEquals(0L, created.getCreatorId());
        assertEquals(0L, created.getModifierId());
        verify(f.dao).projected(3L, 10L, 5L);
        verify(f.members).updateRole(11L, 6L, 33L, 0L);
        verify(f.dao).projected(4L, 11L, 6L);
        verify(f.members, never()).softDelete(anyLong(), anyLong(), anyLong());
    }

    @Test
    void projectionTieNonOrdinaryAndLowerPriorityBreakBranches() {
        var f = new Fixture();
        when(f.dao.workspaces(1L)).thenReturn(List.of(10L, 11L, 12L));
        when(f.dao.users(10L)).thenReturn(List.of(5L));
        when(f.dao.users(11L)).thenReturn(List.of(6L));
        when(f.dao.users(12L)).thenReturn(List.of(7L));
        for (long workspaceId = 10L; workspaceId <= 12L; workspaceId++) {
            when(f.workspaces.findByIdForUpdate(workspaceId))
                    .thenReturn(workspace(workspaceId, "W", 99L));
            when(f.workspaces.findById(workspaceId)).thenReturn(workspace(workspaceId, "W", 99L));
        }
        when(f.users.findById(anyLong())).thenReturn(activeUser(5L));

        when(f.members.findByWorkspaceAndUserForUpdate(10L, 5L)).thenReturn(member(22L, 0L));
        when(f.dao.projection(10L, 5L)).thenReturn(Map.of("role_id", 22L));
        when(f.dao.owns(10L, 5L)).thenReturn(1);
        when(f.dao.contributions(10L, 5L))
                .thenReturn(
                        List.of(
                                Map.<String, Object>of(
                                        "role_id", 22L, "priority", 10, "source_id", 1L),
                                Map.<String, Object>of(
                                        "role_id", 23L, "priority", 10, "source_id", 1L)));
        when(f.roles.findById(10L, 22L)).thenReturn(role(22L, "R1", "CUSTOM", "READ_ONLY", 0));
        when(f.roles.findById(10L, 23L)).thenReturn(role(23L, "R2", "CUSTOM", "READ_ONLY", 0));

        when(f.dao.contributions(11L, 6L))
                .thenReturn(
                        List.of(
                                Map.<String, Object>of(
                                        "role_id", 99L, "priority", 5, "source_id", 1L)));
        when(f.roles.findById(11L, 99L)).thenReturn(role(99L, "Admin", "ADMIN", "ADMIN", 0));

        when(f.members.findByWorkspaceAndUserForUpdate(12L, 7L)).thenReturn(member(41L, 0L));
        when(f.dao.projection(12L, 7L)).thenReturn(Map.of("role_id", 41L));
        when(f.dao.owns(12L, 7L)).thenReturn(1);
        when(f.dao.contributions(12L, 7L))
                .thenReturn(
                        List.of(
                                Map.<String, Object>of(
                                        "role_id", 41L, "priority", 10, "source_id", 1L),
                                Map.<String, Object>of(
                                        "role_id", 42L, "priority", 5, "source_id", 2L)));
        when(f.roles.findById(12L, 41L)).thenReturn(role(41L, "R1", "CUSTOM", "READ_ONLY", 0));
        when(f.roles.findById(12L, 42L)).thenReturn(role(42L, "R2", "CUSTOM", "READ_WRITE", 0));

        f.service.recompute(1L);

        verify(f.members).softDelete(10L, 5L, 0L);
        verify(f.dao).removeProjection(10L, 5L);
        verify(f.members, never()).softDelete(11L, 6L, 0L);
        verify(f.dao).removeProjection(11L, 6L);
        verify(f.members).updateRole(12L, 7L, 41L, 0L);
        verify(f.dao).projected(1L, 12L, 7L);
        verify(f.dao, never()).removeProjection(12L, 7L);
    }

    @Test
    void projectionSkipsUserChecksWhenUserDirectoryAbsent() {
        var f = new Fixture();
        ReflectionTestUtils.setField(f.service, "users", null);
        when(f.dao.workspaces(1L)).thenReturn(List.of(10L));
        when(f.dao.users(10L)).thenReturn(List.of(5L));
        when(f.workspaces.findByIdForUpdate(10L)).thenReturn(workspace(10L, "W", 7L));

        f.service.recompute(1L);

        verify(f.dao).removeProjection(10L, 5L);
        verify(f.members, never()).softDelete(anyLong(), anyLong(), anyLong());
    }

    @Test
    void recomputeForUserSortsWorkspacesAndSkipsMissingRows() {
        var f = new Fixture();
        when(f.dao.userWorkspaces(5L)).thenReturn(List.of(12L, 10L, 11L));
        when(f.workspaces.findByIdForUpdate(10L)).thenReturn(null);
        when(f.workspaces.findByIdForUpdate(11L)).thenReturn(workspace(11L, "W", 7L));
        when(f.workspaces.findByIdForUpdate(12L)).thenReturn(workspace(12L, "W", 7L));
        when(f.users.findById(5L)).thenReturn(activeUser(5L), null);
        when(f.workspaces.findById(12L)).thenReturn(workspace(12L, "W", 7L));
        when(f.lifecycle.isSuspended(5L)).thenReturn(false);

        f.service.recomputeForUser(1L, 5L);

        verify(f.members, never()).findByWorkspaceAndUserForUpdate(eq(10L), anyLong());
        verify(f.dao).removeProjection(11L, 5L);
        verify(f.dao).removeProjection(12L, 5L);
    }

    @Test
    void ordinaryRejectsNullAdminAndDeletedRoles() {
        assertFalse(DirectoryRoleService.ordinary(null));
        assertFalse(
                DirectoryRoleService.ordinary(
                        role(1L, "Admin", "ADMIN", "READ_ONLY", 0)));
        assertFalse(
                DirectoryRoleService.ordinary(
                        role(1L, "Custom", "CUSTOM", "ADMIN", 0)));
        assertFalse(
                DirectoryRoleService.ordinary(
                        role(1L, "Deleted", "CUSTOM", "READ_ONLY", 1)));
        assertTrue(
                DirectoryRoleService.ordinary(
                        role(1L, "Custom", "CUSTOM", "READ_WRITE", 0)));
    }

    private static void assertInvalidRule(java.util.function.Consumer<Fixture> stubbing) {
        assertInvalidRule(stubbing, rule("ORG", "node"));
    }

    private static void assertInvalidRule(
            java.util.function.Consumer<Fixture> stubbing, DirectoryRoleRuleDO rule) {
        var f = new Fixture();
        when(f.writes.lockSource(1L)).thenReturn(new DirectorySourceDO());
        stubbing.accept(f);
        assertThrows(BizException.class, () -> f.service.save(1L, List.of(rule), 99L));
    }

    private static DirectoryRoleRuleDO rule(String type, String externalId) {
        var rule = new DirectoryRoleRuleDO();
        rule.setSourceId(1L);
        rule.setNodeType(type);
        rule.setNodeExternalId(externalId);
        rule.setWorkspaceId(10L);
        rule.setRoleId(22L);
        rule.setOperatorId(99L);
        return rule;
    }

    private static DirectoryObjectDO object(String type, String externalId, int active) {
        var object = new DirectoryObjectDO();
        object.setObjectType(type);
        object.setExternalId(externalId);
        object.setActive(active);
        return object;
    }

    private static DirectoryObjectDO org(String externalId, String parent) {
        var object = object("ORG", externalId, 1);
        object.setParentExternalId(parent);
        return object;
    }

    private static DirectoryRelationDO edge(
            String ownerType, String owner, String target, String relationType) {
        var relation = new DirectoryRelationDO();
        relation.setOwnerType(ownerType);
        relation.setOwnerExternalId(owner);
        relation.setTargetExternalId(target);
        relation.setRelationType(relationType);
        return relation;
    }

    private static DirectoryUserLinkDO link(String externalId, Long userId) {
        var link = new DirectoryUserLinkDO();
        link.setExternalId(externalId);
        link.setUserId(userId);
        return link;
    }

    private static WorkspaceDO workspace(Long id, String name, Long ownerId) {
        var workspace = new WorkspaceDO();
        workspace.setId(id);
        workspace.setName(name);
        workspace.setOwnerId(ownerId);
        workspace.setStatus(0);
        return workspace;
    }

    private static WorkspaceRoleDO role(
            Long id, String name, String code, String accessLevel, int deleted) {
        var role = new WorkspaceRoleDO();
        role.setId(id);
        role.setName(name);
        role.setCode(code);
        role.setAccessLevel(accessLevel);
        role.setIsDeleted(deleted);
        return role;
    }

    private static WorkspaceMemberDO member( String roleCode, int status) {
        var member = new WorkspaceMemberDO();
        member.setRoleCode(roleCode);
        member.setStatus(status);
        return member;
    }

    private static WorkspaceMemberDO member(Long roleId, Long modifierId) {
        var member = new WorkspaceMemberDO();
        member.setRoleId(roleId);
        member.setModifierId(modifierId);
        member.setStatus(0);
        return member;
    }

    private static UserDO activeUser(Long id) {
        var user = new UserDO();
        user.setId(id);
        user.setStatus(0);
        user.setIsAdmin(0);
        user.setIsDeleted(0);
        return user;
    }

    private static UserDO inactiveUser(Long id) {
        var user = new UserDO();
        user.setId(id);
        user.setStatus(1);
        user.setPasswordHash(null);
        user.setIsAdmin(0);
        user.setIsDeleted(0);
        return user;
    }
}
