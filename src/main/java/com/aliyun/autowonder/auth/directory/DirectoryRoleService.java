package com.aliyun.autowonder.auth.directory;

import com.aliyun.autowonder.workspace.WorkspaceDao;
import com.aliyun.autowonder.workspace.WorkspaceMemberDO;
import com.aliyun.autowonder.workspace.WorkspaceMemberDao;
import com.aliyun.autowonder.workspace.WorkspaceRoleDO;
import com.aliyun.autowonder.workspace.WorkspaceRoleDao;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 显式普通角色映射：现有成员均视为人工授权，只有拥有投影凭据的行可自动撤回。 */
@Service
public class DirectoryRoleService {
    @org.springframework.beans.factory.annotation.Autowired
    private com.aliyun.autowonder.user.UserDao users;

    @org.springframework.beans.factory.annotation.Autowired
    private DirectoryLifecycleService lifecycle;

    private final DirectoryRoleDao dao;
    private final DirectoryWriteDao writes;
    private final DirectoryObjectDao objects;
    private final DirectoryRelationDao relations;
    private final DirectoryUserLinkDao links;
    private final WorkspaceDao workspaces;
    private final WorkspaceRoleDao roles;
    private final WorkspaceMemberDao members;

    public DirectoryRoleService(
            DirectoryRoleDao dao,
            DirectoryWriteDao writes,
            DirectoryObjectDao objects,
            DirectoryRelationDao relations,
            DirectoryUserLinkDao links,
            WorkspaceDao workspaces,
            WorkspaceRoleDao roles,
            WorkspaceMemberDao members) {
        this.dao = dao;
        this.writes = writes;
        this.objects = objects;
        this.relations = relations;
        this.links = links;
        this.workspaces = workspaces;
        this.roles = roles;
        this.members = members;
    }

    public List<Map<String, Object>> targets(Long operatorId) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (var workspace : workspaces.listActive()) {
            var member = members.findByWorkspaceAndUser(workspace.getId(), operatorId);
            if (!Objects.equals(workspace.getOwnerId(), operatorId)
                    && (member == null
                            || !"ADMIN".equals(member.getRoleCode())
                            || !Integer.valueOf(0).equals(member.getStatus()))) continue;
            List<Map<String, Object>> targets = new ArrayList<>();
            for (var role : roles.listByTenant(workspace.getId()))
                if (ordinary(role))
                    targets.add(
                            Map.of(
                                    "id",
                                    role.getId(),
                                    "name",
                                    role.getName(),
                                    "code",
                                    role.getCode()));
            result.add(
                    Map.of(
                            "workspaceId",
                            workspace.getId(),
                            "workspaceName",
                            workspace.getName(),
                            "roles",
                            targets));
        }
        return result;
    }

    public List<DirectoryRoleRuleDO> list(Long sourceId) {
        return dao.rules(sourceId);
    }

    @Transactional
    public List<DirectoryRoleRuleDO> save(
            Long sourceId, List<DirectoryRoleRuleDO> rules, Long operator) {
        if (writes.lockSource(sourceId) == null || rules == null || rules.size() > 1000)
            throw DirectoryMappingService.invalid();
        Set<Long> previous = new HashSet<>(dao.workspaces(sourceId));
        for (var rule : rules) {
            rule.setSourceId(sourceId);
            rule.setOperatorId(operator);
            validate(rule, true);
        }
        dao.clearRules(sourceId);
        for (var rule : rules) dao.insert(rule);
        recompute(sourceId, previous);
        return list(sourceId);
    }

    @Transactional
    public void recompute(Long sourceId) {
        recompute(sourceId, new HashSet<>(dao.workspaces(sourceId)));
    }

    private void recompute(Long sourceId, Set<Long> affected) {
        dao.clearContributions(sourceId);
        var nodes = objects.listBySource(sourceId);
        var edges = relations.listBySource(sourceId);
        var sourceLinks = links.listActiveBySource(sourceId);
        Map<String, Long> users = new HashMap<>();
        for (var link : sourceLinks) users.put(link.getExternalId(), link.getUserId());
        for (var rule : dao.rules(sourceId)) {
            affected.add(rule.getWorkspaceId());
            try {
                validate(rule, true);
            } catch (RuntimeException invalid) {
                continue;
            }
            Set<String> selected = new HashSet<>();
            selected.add(rule.getNodeExternalId());
            if (Boolean.TRUE.equals(rule.getIncludeDescendants())) {
                boolean added;
                do {
                    added = false;
                    for (var node : nodes)
                        if ("ORG".equals(node.getObjectType())
                                && selected.contains(node.getParentExternalId())
                                && selected.add(node.getExternalId())) added = true;
                } while (added);
            }
            for (var edge : edges) {
                if (!"USER".equals(edge.getOwnerType())
                        || !"MEMBER_OF".equals(edge.getRelationType())
                        || !selected.contains(edge.getTargetExternalId())) continue;
                Long userId = users.get(edge.getOwnerExternalId());
                if (userId == null) continue;
                dao.contribute(
                        sourceId,
                        userId,
                        rule.getWorkspaceId(),
                        rule.getRoleId(),
                        rule.getPriority() == null ? 0 : rule.getPriority());
            }
        }
        for (Long workspaceId : affected) {
            if (workspaces.findByIdForUpdate(workspaceId) == null) continue;
            for (Long userId : dao.users(workspaceId)) project(sourceId, workspaceId, userId);
        }
    }

    @Transactional
    public void recomputeForUser(Long sourceId, Long userId) {
        var spaces = new java.util.ArrayList<>(dao.userWorkspaces(userId));
        java.util.Collections.sort(spaces);
        for (Long space : spaces)
            if (workspaces.findByIdForUpdate(space) != null) project(sourceId, space, userId);
    }

    private void project(Long sourceId, Long workspaceId, Long userId) {
        var member = members.findByWorkspaceAndUserForUpdate(workspaceId, userId);
        var projection = dao.projection(workspaceId, userId);
        var historical = dao.membershipAnyState(workspaceId, userId);
        if (member == null
                && historical != null
                && !Long.valueOf(0).equals(historical.getModifierId())) {
            dao.removeProjection(workspaceId, userId);
            return;
        }
        // 人工新增、调角或改写成员行以后，目录不再拥有这条授予。
        if (member != null
                && (projection == null
                        || !Long.valueOf(0).equals(member.getModifierId())
                        || dao.owns(workspaceId, userId) == 0)) {
            dao.removeProjection(workspaceId, userId);
            return;
        }
        if (users != null) {
            var user = users.findById(userId);
            var workspace = workspaces.findById(workspaceId);
            if (user == null
                    || Integer.valueOf(1).equals(user.getIsAdmin())
                    || !com.aliyun.autowonder.user.UserAccountStates.isActive(user)
                    || workspace == null
                    || Objects.equals(workspace.getOwnerId(), userId)
                    || lifecycle != null && lifecycle.isSuspended(userId)) {
                if (member != null && projection != null)
                    members.softDelete(workspaceId, userId, 0L);
                dao.removeProjection(workspaceId, userId);
                return;
            }
        }
        List<Map<String, Object>> contributions = dao.contributions(workspaceId, userId);
        Long roleId = null;
        Long winningSource = sourceId;
        Integer priority = null;
        for (var contribution : contributions) {
            Long candidate = number(contribution, "role_id", "roleId");
            Integer rank = number(contribution, "priority", "priority").intValue();
            var role = roles.findById(workspaceId, candidate);
            if (!ordinary(role)) continue;
            if (priority == null) {
                priority = rank;
                roleId = candidate;
                winningSource = number(contribution, "source_id", "sourceId");
            } else if (priority.equals(rank) && !Objects.equals(roleId, candidate)) {
                roleId = null;
                break;
            } else if (!priority.equals(rank)) break;
        }
        if (roleId == null) {
            if (member != null && projection != null) members.softDelete(workspaceId, userId, 0L);
            dao.removeProjection(workspaceId, userId);
            return;
        }
        var role = roles.findById(workspaceId, roleId);
        if (member == null) {
            member = new WorkspaceMemberDO();
            member.setTenantId(workspaceId);
            member.setUserId(userId);
            member.setStatus(0);
            member.setAccessLevel(role.getAccessLevel());
            member.setRoleId(roleId);
            member.setCreatorId(0L);
            member.setModifierId(0L);
            members.insertOrActivate(member);
        } else members.updateRole(workspaceId, userId, roleId, 0L);
        dao.projected(winningSource, workspaceId, userId);
    }

    private void validate(DirectoryRoleRuleDO rule, boolean checkOperator) {
        if (rule.getWorkspaceId() == null
                || rule.getRoleId() == null
                || rule.getNodeExternalId() == null
                || !Set.of("ORG", "GROUP").contains(rule.getNodeType())
                || writes.object(rule.getSourceId(), rule.getNodeType(), rule.getNodeExternalId())
                        == null) throw DirectoryMappingService.invalid();
        var node = writes.object(rule.getSourceId(), rule.getNodeType(), rule.getNodeExternalId());
        if (node == null || Integer.valueOf(0).equals(node.getActive()))
            throw DirectoryMappingService.invalid();
        var workspace = workspaces.findById(rule.getWorkspaceId());
        if (workspace == null
                || !Integer.valueOf(0).equals(workspace.getStatus())
                || !ordinary(roles.findById(rule.getWorkspaceId(), rule.getRoleId())))
            throw DirectoryMappingService.invalid();
        var operator = members.findByWorkspaceAndUser(rule.getWorkspaceId(), rule.getOperatorId());
        if (checkOperator
                && !Objects.equals(workspace.getOwnerId(), rule.getOperatorId())
                && (operator == null
                        || !"ADMIN".equals(operator.getRoleCode())
                        || !Integer.valueOf(0).equals(operator.getStatus())))
            throw DirectoryMappingService.invalid();
    }

    static boolean ordinary(WorkspaceRoleDO role) {
        return role != null
                && !"ADMIN".equals(role.getCode())
                && !"ADMIN".equals(role.getAccessLevel())
                && !Integer.valueOf(1).equals(role.getIsDeleted());
    }

    private Long number(Map<String, Object> map, String snake, String camel) {
        Object value = map.containsKey(snake) ? map.get(snake) : map.get(camel);
        return ((Number) value).longValue();
    }
}
