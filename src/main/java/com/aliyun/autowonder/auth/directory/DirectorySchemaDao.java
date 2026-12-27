package com.aliyun.autowonder.auth.directory;

import org.apache.ibatis.annotations.*;

import java.util.Map;

@Mapper
public interface DirectorySchemaDao {
    @Insert(
            "INSERT INTO directory_schema(source_id,config_version,schema_json,checked_at)"
                + " VALUES(#{sourceId},#{version},#{schema},CURRENT_TIMESTAMP(3)) ON DUPLICATE KEY"
                + " UPDATE"
                + " config_version=VALUES(config_version),schema_json=VALUES(schema_json),checked_at=VALUES(checked_at)")
    int save(
            @Param("sourceId") Long source,
            @Param("version") Long version,
            @Param("schema") String schema);

    @Select(
            "SELECT config_version,schema_json,checked_at FROM directory_schema WHERE"
                    + " source_id=#{sourceId}")
    Map<String, Object> find(@Param("sourceId") Long source);
}
