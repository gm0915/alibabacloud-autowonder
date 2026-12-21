package com.aliyun.autowonder.auth.directory;

import org.apache.ibatis.annotations.*;

import java.util.List;
import java.util.Map;

@Mapper
public interface DirectoryAuditDao {
    @Insert(
            "INSERT INTO"
                + " directory_audit(source_id,user_id,run_id,config_version,event_type,target,old_value,new_value,category,operator_id)"
                + " VALUES(#{sourceId},#{userId},#{runId},#{version},#{event},#{target},#{oldValue},#{newValue},#{category},#{operator})")
    int insert(
            @Param("sourceId") Long source,
            @Param("userId") Long user,
            @Param("runId") Long run,
            @Param("version") Long version,
            @Param("event") String event,
            @Param("target") String target,
            @Param("oldValue") String oldValue,
            @Param("newValue") String newValue,
            @Param("category") String category,
            @Param("operator") Long operator);

    @Select(
            "SELECT"
                + " id,source_id,user_id,run_id,config_version,event_type,target,old_value,new_value,category,operator_id,created_at"
                + " FROM directory_audit WHERE source_id=#{sourceId} ORDER BY id DESC LIMIT 500")
    List<Map<String, Object>> list(@Param("sourceId") Long source);
}
