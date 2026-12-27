package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.workspace.*;

import org.junit.jupiter.api.Test;

import java.util.*;

class DirectoryRoleServiceTest {
    @Test
    void managerEdgeNeverContributesDepartmentRoleWhileMemberEdgeDoes() {
        var dao = mock(DirectoryRoleDao.class);
        var writes = mock(DirectoryWriteDao.class);
        var nodes = mock(DirectoryObjectDao.class);
        var edges = mock(DirectoryRelationDao.class);
        var links = mock(DirectoryUserLinkDao.class);
        var spaces = mock(WorkspaceDao.class);
        var roles = mock(WorkspaceRoleDao.class);
        var rule = new DirectoryRoleRuleDO();
        rule.setSourceId(1L);
        rule.setNodeType("ORG");
        rule.setNodeExternalId("manager-id");
        rule.setWorkspaceId(10L);
        rule.setRoleId(22L);
        rule.setOperatorId(99L);
        var org = new DirectoryObjectDO();
        org.setActive(1);
        var workspace = new WorkspaceDO();
        workspace.setOwnerId(99L);
        workspace.setStatus(0);
        var role = new WorkspaceRoleDO();
        role.setCode("READ_ONLY");
        role.setAccessLevel("READ_ONLY");
        var link = new DirectoryUserLinkDO();
        link.setExternalId("employee");
        link.setUserId(5L);
        var edge = new DirectoryRelationDO();
        edge.setOwnerType("USER");
        edge.setOwnerExternalId("employee");
        edge.setRelationType("MANAGED_BY");
        edge.setTargetExternalId("manager-id");
        when(dao.rules(1L)).thenReturn(List.of(rule));
        when(writes.object(1L, "ORG", "manager-id")).thenReturn(org);
        when(spaces.findById(10L)).thenReturn(workspace);
        when(roles.findById(10L, 22L)).thenReturn(role);
        when(links.listActiveBySource(1L)).thenReturn(List.of(link));
        when(edges.listBySource(1L)).thenReturn(List.of(edge));
        var service =
                new DirectoryRoleService(
                        dao,
                        writes,
                        nodes,
                        edges,
                        links,
                        spaces,
                        roles,
                        mock(WorkspaceMemberDao.class));
        service.recompute(1L);
        verify(dao, never()).contribute(anyLong(), anyLong(), anyLong(), anyLong(), anyInt());
        edge.setRelationType("MEMBER_OF");
        service.recompute(1L);
        verify(dao).contribute(1L, 5L, 10L, 22L, 0);
    }

    @Test
    void manualMemberIsNeverOverwrittenByAutomaticContribution() {
        var dao = mock(DirectoryRoleDao.class);
        var workspaces = mock(WorkspaceDao.class);
        var members = mock(WorkspaceMemberDao.class);
        var roleDao = mock(WorkspaceRoleDao.class);
        when(dao.workspaces(1L)).thenReturn(List.of(10L));
        when(dao.rules(1L)).thenReturn(List.of());
        when(dao.users(10L)).thenReturn(List.of(5L));
        when(workspaces.findByIdForUpdate(10L)).thenReturn(new WorkspaceDO());
        var manual = new WorkspaceMemberDO();
        manual.setRoleId(22L);
        when(members.findByWorkspaceAndUserForUpdate(10L, 5L)).thenReturn(manual);
        var service =
                new DirectoryRoleService(
                        dao,
                        mock(DirectoryWriteDao.class),
                        mock(DirectoryObjectDao.class),
                        mock(DirectoryRelationDao.class),
                        mock(DirectoryUserLinkDao.class),
                        workspaces,
                        roleDao,
                        members);
        service.recompute(1L);
        verify(members, never()).updateRole(anyLong(), anyLong(), anyLong(), anyLong());
        verify(members, never()).softDelete(anyLong(), anyLong(), anyLong());
    }

    @Test
    void manualGrantOfSameRoleAtSameTimestampStillProtectsTheMembership() {
        var dao = mock(DirectoryRoleDao.class);
        var workspaces = mock(WorkspaceDao.class);
        var members = mock(WorkspaceMemberDao.class);
        when(dao.workspaces(1L)).thenReturn(List.of(10L));
        when(dao.rules(1L)).thenReturn(List.of());
        when(dao.users(10L)).thenReturn(List.of(5L));
        when(workspaces.findByIdForUpdate(10L)).thenReturn(new WorkspaceDO());
        var member = new WorkspaceMemberDO();
        member.setRoleId(22L);
        member.setModifierId(99L);
        member.setGmtModified(new Date(1000));
        when(members.findByWorkspaceAndUserForUpdate(10L, 5L)).thenReturn(member);
        when(dao.projection(10L, 5L))
                .thenReturn(Map.of("role_id", 22L, "member_modified_at", new Date(1000)));
        when(dao.owns(10L, 5L)).thenReturn(1);
        var service =
                new DirectoryRoleService(
                        dao,
                        mock(DirectoryWriteDao.class),
                        mock(DirectoryObjectDao.class),
                        mock(DirectoryRelationDao.class),
                        mock(DirectoryUserLinkDao.class),
                        workspaces,
                        mock(WorkspaceRoleDao.class),
                        members);
        service.recompute(1L);
        verify(members, never()).softDelete(anyLong(), anyLong(), anyLong());
        verify(members, never()).updateRole(anyLong(), anyLong(), anyLong(), anyLong());
    }

    @Test
    void manuallyRemovedMembershipIsNotReactivatedByAnotherSourceContribution() {
        var dao = mock(DirectoryRoleDao.class);
        var spaces = mock(WorkspaceDao.class);
        var members = mock(WorkspaceMemberDao.class);
        var roles = mock(WorkspaceRoleDao.class);
        when(dao.workspaces(1L)).thenReturn(List.of(10L));
        when(dao.rules(1L)).thenReturn(List.of());
        when(dao.users(10L)).thenReturn(List.of(5L));
        when(spaces.findByIdForUpdate(10L)).thenReturn(new WorkspaceDO());
        var removed = new WorkspaceMemberDO();
        removed.setIsDeleted(1);
        removed.setModifierId(99L);
        removed.setRoleId(22L);
        when(dao.membershipAnyState(10L, 5L)).thenReturn(removed);
        when(dao.projection(10L, 5L)).thenReturn(Map.of("source_id", 1L));
        when(dao.contributions(10L, 5L))
                .thenReturn(List.of(Map.of("source_id", 2L, "role_id", 22L, "priority", 10)));
        var role = new WorkspaceRoleDO();
        role.setCode("READ_ONLY");
        role.setAccessLevel("READ_ONLY");
        when(roles.findById(10L, 22L)).thenReturn(role);
        var service =
                new DirectoryRoleService(
                        dao,
                        mock(DirectoryWriteDao.class),
                        mock(DirectoryObjectDao.class),
                        mock(DirectoryRelationDao.class),
                        mock(DirectoryUserLinkDao.class),
                        spaces,
                        roles,
                        members);
        service.recompute(1L);
        verify(members, never()).insertOrActivate(any());
        verify(members, never()).updateRole(anyLong(), anyLong(), anyLong(), anyLong());
    }

    @Test
    void administratorRolesAreAlwaysRejectedAsProjectionTargets() {
        var role = new WorkspaceRoleDO();
        role.setCode("ADMIN");
        role.setAccessLevel("ADMIN");
        assertFalse(DirectoryRoleService.ordinary(role));
        role.setCode("CUSTOM");
        assertFalse(DirectoryRoleService.ordinary(role));
        role.setAccessLevel("READ_WRITE");
        assertTrue(DirectoryRoleService.ordinary(role));
        role.setIsDeleted(1);
        assertFalse(DirectoryRoleService.ordinary(role));
    }
}
