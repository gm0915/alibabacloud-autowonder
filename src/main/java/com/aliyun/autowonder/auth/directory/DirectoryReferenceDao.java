package com.aliyun.autowonder.auth.directory;

import org.apache.ibatis.annotations.*;

import java.util.List;
import java.util.Map;

@Mapper
public interface DirectoryReferenceDao {
    @Update("UPDATE directory_reference_conflict SET status='RESOLVED' WHERE source_id=#{id}")
    int reset(@Param("id") Long id);

    @Insert(
            "INSERT INTO"
                + " directory_reference_conflict(source_id,owner_external_id,target_external_id,relation_type,config_version,status)"
                + " VALUES(#{id},#{owner},#{target},#{type},#{version},'OPEN') ON DUPLICATE KEY"
                + " UPDATE config_version=VALUES(config_version),status='OPEN'")
    int unresolved(
            @Param("id") Long source,
            @Param("owner") String owner,
            @Param("target") String target,
            @Param("type") String type,
            @Param("version") Long version);

    @Select(
            "SELECT source_id,owner_external_id AS source_member_id,target_external_id AS"
                + " reference_id,relation_type AS target,'UNRESOLVED_REFERENCE' AS category,status"
                + " FROM directory_reference_conflict WHERE source_id=#{id} ORDER BY"
                + " owner_external_id LIMIT 500")
    List<Map<String, Object>> list(@Param("id") Long source);
}
