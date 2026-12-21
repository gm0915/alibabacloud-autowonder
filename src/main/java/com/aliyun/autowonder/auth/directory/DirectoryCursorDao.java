package com.aliyun.autowonder.auth.directory;

import org.apache.ibatis.annotations.*;

import java.util.Map;

@Mapper
public interface DirectoryCursorDao {
    @Select("SELECT * FROM directory_sync_cursor WHERE source_id=#{id}")
    Map<String, Object> find(@Param("id") Long id);

    @Insert(
            "INSERT INTO directory_sync_cursor(source_id,config_version,cursor_json,last_full_at)"
                + " VALUES(#{id},#{version},#{cursor},IF(#{full},CURRENT_TIMESTAMP(3),NULL)) ON"
                + " DUPLICATE KEY UPDATE"
                + " config_version=VALUES(config_version),cursor_json=VALUES(cursor_json),last_full_at=IF(#{full},CURRENT_TIMESTAMP(3),last_full_at)")
    int save(
            @Param("id") Long id,
            @Param("version") Long version,
            @Param("cursor") String cursor,
            @Param("full") boolean full);
}
