package com.aliyun.autowonder.auth.directory;

import org.apache.ibatis.annotations.*;

import java.util.List;

@Mapper
public interface DirectoryWriteDao {
    @Select(
            "SELECT * FROM directory_user_suspension WHERE user_id=#{userId} ORDER BY source_id FOR"
                    + " UPDATE")
    java.util.List<DirectorySuspensionDO> lockSuspensions(@Param("userId") Long userId);

    @Update("UPDATE directory_source SET enabled=0 WHERE id=#{id}")
    int pauseSource(@Param("id") Long id);

    @Delete(
            "DELETE FROM directory_relation WHERE source_id=#{id} AND owner_type='USER' AND"
                    + " owner_external_id=#{externalId} AND relation_type='MANAGED_BY'")
    int clearManagerRelation(@Param("id") Long id, @Param("externalId") String externalId);

    @Select(
            "SELECT DISTINCT e.* FROM user_creation_evidence e JOIN directory_user_link l ON"
                    + " l.user_id=e.user_id WHERE l.source_id=#{id}")
    java.util.List<com.aliyun.autowonder.user.origin.UserCreationEvidenceDO> creationOrigins(
            @Param("id") Long id);

    @Select("SELECT COUNT(*) FROM directory_object WHERE source_id=#{id}")
    long objectCount(@Param("id") Long id);

    @Insert(
            "INSERT IGNORE INTO directory_sync_lease(source_id,expires_at)"
                    + " VALUES(#{id},CURRENT_TIMESTAMP(3))")
    int ensureLease(@Param("id") Long id);

    @Update(
            "UPDATE directory_sync_lease SET"
                    + " owner=#{owner},expires_at=DATE_ADD(CURRENT_TIMESTAMP(3),INTERVAL 30 MINUTE)"
                    + " WHERE source_id=#{id} AND expires_at<=CURRENT_TIMESTAMP(3)")
    int claimLease(@Param("id") Long id, @Param("owner") String owner);

    @Select(
            "SELECT owner FROM directory_sync_lease WHERE source_id=#{id} AND"
                    + " expires_at>CURRENT_TIMESTAMP(3) FOR UPDATE")
    String leaseOwner(@Param("id") Long id);

    @Update(
            "UPDATE directory_sync_lease SET expires_at=CURRENT_TIMESTAMP(3) WHERE source_id=#{id}"
                    + " AND owner=#{owner}")
    int releaseLease(@Param("id") Long id, @Param("owner") String owner);

    @Select("SELECT * FROM directory_source WHERE id=#{id} FOR UPDATE")
    DirectorySourceDO lockSource(@Param("id") Long id);

    @Select("SELECT * FROM directory_configuration WHERE source_id=#{id}")
    DirectoryConfigurationDO configuration(@Param("id") Long id);

    @Insert(
            "INSERT INTO"
                + " directory_configuration(source_id,version,checked_version,config_json,mappings_json,credential_ref)"
                + " VALUES(#{sourceId},#{version},#{checkedVersion},#{configJson},#{mappingsJson},#{credentialRef})"
                + " ON DUPLICATE KEY UPDATE"
                + " version=VALUES(version),checked_version=VALUES(checked_version),config_json=VALUES(config_json),mappings_json=VALUES(mappings_json),credential_ref=VALUES(credential_ref)")
    int saveConfiguration(DirectoryConfigurationDO configuration);

    @Insert(
            "INSERT INTO"
                + " directory_configuration_history(source_id,version,config_json,mappings_json)"
                + " VALUES(#{sourceId},#{version},#{configJson},#{mappingsJson})")
    int saveConfigurationHistory(DirectoryConfigurationDO configuration);

    @Select(
            "SELECT * FROM directory_configuration_history WHERE source_id=#{id} AND"
                    + " version=#{version}")
    DirectoryConfigurationDO historicalConfiguration(
            @Param("id") Long id, @Param("version") Long version);

    @Insert(
            "INSERT INTO directory_source(name,source_type,connection_id,tenant_scope,enabled)"
                    + " VALUES(#{name},#{sourceType},#{connectionId},#{tenantScope},#{enabled})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insertSource(DirectorySourceDO source);

    @Update(
            "UPDATE directory_source SET credential_hash=#{hash},credential_hint=#{hint} WHERE"
                    + " id=#{id}")
    int credential(@Param("id") Long id, @Param("hash") String hash, @Param("hint") String hint);

    @Update(
            "UPDATE directory_source SET last_successful_sync_at=CURRENT_TIMESTAMP(3) WHERE"
                    + " id=#{id}")
    int synced(@Param("id") Long id);

    @Select(
            "SELECT * FROM directory_object WHERE source_id=#{sourceId} AND object_type=#{type} AND"
                    + " external_id=#{externalId}")
    DirectoryObjectDO object(
            @Param("sourceId") Long sourceId,
            @Param("type") String type,
            @Param("externalId") String externalId);

    @Insert(
            "INSERT INTO"
                + " directory_object(source_id,object_type,external_id,display_name,parent_external_id,attributes_json,active)"
                + " VALUES(#{sourceId},#{objectType},#{externalId},#{displayName},#{parentExternalId},#{attributesJson},#{active})"
                + " ON DUPLICATE KEY UPDATE"
                + " display_name=VALUES(display_name),parent_external_id=VALUES(parent_external_id),attributes_json=VALUES(attributes_json),active=VALUES(active)")
    int upsertObject(DirectoryObjectDO object);

    @Delete("DELETE FROM directory_relation WHERE source_id=#{id}")
    int clearRelations(@Param("id") Long id);

    @Delete(
            "DELETE FROM directory_relation WHERE source_id=#{id} AND owner_type=#{type} AND"
                    + " owner_external_id=#{externalId}")
    int clearOwnerRelations(
            @Param("id") Long id,
            @Param("type") String type,
            @Param("externalId") String externalId);

    @Delete(
            "DELETE FROM directory_relation WHERE source_id=#{id} AND"
                    + " target_external_id=#{groupId}")
    int clearGroupRelations(@Param("id") Long id, @Param("groupId") String groupId);

    @Insert(
            "INSERT INTO"
                + " directory_relation(source_id,owner_type,owner_external_id,relation_type,target_external_id,is_primary)"
                + " VALUES(#{sourceId},#{ownerType},#{ownerExternalId},#{relationType},#{targetExternalId},#{isPrimary})"
                + " ON DUPLICATE KEY UPDATE is_primary=VALUES(is_primary)")
    int relation(DirectoryRelationDO relation);

    @Select(
            "SELECT * FROM directory_user_link WHERE source_id=#{sourceId} AND"
                    + " external_id=#{externalId}")
    DirectoryUserLinkDO link(
            @Param("sourceId") Long sourceId, @Param("externalId") String externalId);

    @Insert(
            "INSERT INTO directory_user_link(source_id,external_id,user_id,status)"
                    + " VALUES(#{sourceId},#{externalId},#{userId},'ACTIVE')")
    int insertLink(DirectoryUserLinkDO link);

    @Update(
            "UPDATE directory_user_link SET"
                + " status=#{status},released_at=IF(#{status}='RELEASED',CURRENT_TIMESTAMP(3),NULL)"
                + " WHERE source_id=#{sourceId} AND external_id=#{externalId}")
    int linkStatus(
            @Param("sourceId") Long sourceId,
            @Param("externalId") String externalId,
            @Param("status") String status);

    @Insert(
            "INSERT INTO directory_run(source_id,mode,status,started_at,created_by)"
                    + " VALUES(#{sourceId},#{mode},#{status},#{startedAt},#{createdBy})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insertRun(DirectoryRunDO run);

    @Update(
            "UPDATE directory_run SET"
                    + " status=#{status},finished_at=#{finishedAt},stats_json=#{statsJson} WHERE"
                    + " id=#{id}")
    int finishRun(DirectoryRunDO run);

    @Select("SELECT * FROM directory_run WHERE source_id=#{id} ORDER BY id DESC LIMIT 100")
    List<DirectoryRunDO> runs(@Param("id") Long id);

    @Select("SELECT source_id FROM directory_lifecycle_authority WHERE id=1 FOR UPDATE")
    Long lockAuthority();

    @Update("UPDATE directory_lifecycle_authority SET source_id=#{sourceId} WHERE id=1")
    int authority(@Param("sourceId") Long sourceId);

    @Insert(
            "INSERT INTO directory_user_suspension(source_id,user_id,active,revoked_at)"
                + " VALUES(#{sourceId},#{userId},#{active},CURRENT_TIMESTAMP(3)) ON DUPLICATE KEY"
                + " UPDATE"
                + " active=VALUES(active),revoked_at=IF(VALUES(active)=1,CURRENT_TIMESTAMP(3),revoked_at)")
    int suspension(
            @Param("sourceId") Long sourceId,
            @Param("userId") Long userId,
            @Param("active") int active);

    @Update(
            "UPDATE mcp_access_token SET"
                + " revoked_at=CURRENT_TIMESTAMP(3),modifier_id=0,version=version+1 WHERE"
                + " user_id=#{userId} AND is_deleted=0 AND revoked_at IS NULL")
    int revokePersonalTokens(@Param("userId") Long userId);

    @Update(
            "UPDATE directory_user_suspension SET active=0 WHERE source_id=#{sourceId} AND"
                    + " user_id=#{userId}")
    int resume(@Param("sourceId") Long sourceId, @Param("userId") Long userId);

    @Select("SELECT COUNT(*) FROM directory_user_suspension WHERE user_id=#{userId} AND active=1")
    int suspensionCount(@Param("userId") Long userId);

    @Select("SELECT MAX(revoked_at) FROM directory_user_suspension WHERE user_id=#{userId}")
    java.util.Date revokedAt(@Param("userId") Long userId);

    @Update("UPDATE user SET phone=#{phone} WHERE id=#{id} AND is_deleted=0")
    int phone(@Param("id") Long id, @Param("phone") String phone);

    @Insert(
            "INSERT INTO directory_missing_object(source_id,object_type,external_id,misses)"
                    + " VALUES(#{sourceId},#{type},#{externalId},1) ON DUPLICATE KEY UPDATE"
                    + " misses=misses+1")
    int missing(
            @Param("sourceId") Long sourceId,
            @Param("type") String type,
            @Param("externalId") String externalId);

    @Select(
            "SELECT misses FROM directory_missing_object WHERE source_id=#{sourceId} AND"
                    + " object_type=#{type} AND external_id=#{externalId}")
    int misses(
            @Param("sourceId") Long sourceId,
            @Param("type") String type,
            @Param("externalId") String externalId);

    @Delete(
            "DELETE FROM directory_missing_object WHERE source_id=#{sourceId} AND"
                    + " object_type=#{type} AND external_id=#{externalId}")
    int seen(
            @Param("sourceId") Long sourceId,
            @Param("type") String type,
            @Param("externalId") String externalId);
}
