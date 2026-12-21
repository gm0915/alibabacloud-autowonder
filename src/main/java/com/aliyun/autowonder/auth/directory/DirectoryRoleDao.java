package com.aliyun.autowonder.auth.directory;

import org.apache.ibatis.annotations.*;

import java.util.List;
import java.util.Map;

@Mapper
public interface DirectoryRoleDao {
    @Select(
            "SELECT * FROM org_member WHERE tenant_id=#{workspaceId} AND user_id=#{userId} FOR"
                + " UPDATE")
    com.aliyun.autowonder.workspace.WorkspaceMemberDO membershipAnyState(
            @Param("workspaceId") Long workspaceId, @Param("userId") Long userId);

    @Select(
            "SELECT DISTINCT workspace_id FROM directory_role_contribution WHERE user_id=#{userId}"
                    + " UNION SELECT workspace_id FROM directory_role_projection WHERE"
                    + " user_id=#{userId}")
    List<Long> userWorkspaces(@Param("userId") Long userId);

    @Select("SELECT * FROM directory_role_rule WHERE source_id=#{id} ORDER BY id")
    List<DirectoryRoleRuleDO> rules(@Param("id") Long id);

    @Delete("DELETE FROM directory_role_rule WHERE source_id=#{id}")
    int clearRules(@Param("id") Long id);

    @Insert(
            "INSERT INTO"
                + " directory_role_rule(source_id,node_type,node_external_id,include_descendants,workspace_id,role_id,priority,operator_id)"
                + " VALUES(#{sourceId},#{nodeType},#{nodeExternalId},#{includeDescendants},#{workspaceId},#{roleId},#{priority},#{operatorId})")
    int insert(DirectoryRoleRuleDO rule);

    @Delete("DELETE FROM directory_role_contribution WHERE source_id=#{id}")
    int clearContributions(@Param("id") Long id);

    @Insert(
            "INSERT IGNORE INTO"
                + " directory_role_contribution(source_id,user_id,workspace_id,role_id,priority)"
                + " VALUES(#{sourceId},#{userId},#{workspaceId},#{roleId},#{priority})")
    int contribute(
            @Param("sourceId") Long sourceId,
            @Param("userId") Long userId,
            @Param("workspaceId") Long workspaceId,
            @Param("roleId") Long roleId,
            @Param("priority") int priority);

    @Select(
            "SELECT DISTINCT workspace_id FROM directory_role_contribution WHERE source_id=#{id}"
                + " UNION SELECT workspace_id FROM directory_role_projection WHERE source_id=#{id}")
    List<Long> workspaces(@Param("id") Long id);

    @Select(
            "SELECT DISTINCT user_id FROM directory_role_contribution WHERE workspace_id=#{id}"
                + " UNION SELECT user_id FROM directory_role_projection WHERE workspace_id=#{id}")
    List<Long> users(@Param("id") Long workspace);

    @Select(
            "SELECT * FROM directory_role_contribution WHERE workspace_id=#{workspaceId} AND"
                    + " user_id=#{userId} ORDER BY priority DESC,role_id,source_id")
    List<Map<String, Object>> contributions(
            @Param("workspaceId") Long workspace, @Param("userId") Long user);

    @Select(
            "SELECT * FROM directory_role_projection WHERE workspace_id=#{workspaceId} AND"
                    + " user_id=#{userId} FOR UPDATE")
    Map<String, Object> projection(
            @Param("workspaceId") Long workspace, @Param("userId") Long user);

    @Insert(
            "INSERT INTO"
                + " directory_role_projection(source_id,workspace_id,user_id,role_id,member_modified_at)"
                + " SELECT #{sourceId},tenant_id,user_id,role_id,gmt_modified FROM org_member WHERE"
                + " tenant_id=#{workspaceId} AND user_id=#{userId} ON DUPLICATE KEY UPDATE"
                + " source_id=VALUES(source_id),role_id=VALUES(role_id),member_modified_at=VALUES(member_modified_at)")
    int projected(
            @Param("sourceId") Long sourceId,
            @Param("workspaceId") Long workspace,
            @Param("userId") Long user);

    @Delete(
            "DELETE FROM directory_role_projection WHERE workspace_id=#{workspaceId} AND"
                    + " user_id=#{userId}")
    int removeProjection(@Param("workspaceId") Long workspace, @Param("userId") Long user);

    @Select(
            "SELECT COUNT(*) FROM org_member m JOIN directory_role_projection p ON"
                + " p.workspace_id=m.tenant_id AND p.user_id=m.user_id AND p.role_id=m.role_id AND"
                + " p.member_modified_at=m.gmt_modified WHERE m.tenant_id=#{workspaceId} AND"
                + " m.user_id=#{userId} AND m.is_deleted=0 AND m.status=0 AND m.modifier_id=0")
    int owns(@Param("workspaceId") Long workspace, @Param("userId") Long user);
}
