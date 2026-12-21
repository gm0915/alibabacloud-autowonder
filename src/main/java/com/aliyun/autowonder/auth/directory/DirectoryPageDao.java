package com.aliyun.autowonder.auth.directory;

import org.apache.ibatis.annotations.*;

import java.util.Map;

@Mapper
public interface DirectoryPageDao {
    @Select("SELECT * FROM directory_stage_session WHERE source_id=#{id} FOR UPDATE")
    Map<String, Object> session(@Param("id") Long source);

    @Insert(
            "INSERT INTO"
                + " directory_stage_session(source_id,config_version,generation,status,bytes_staged,expires_at)"
                + " VALUES(#{id},#{version},#{generation},'READING',0,DATE_ADD(CURRENT_TIMESTAMP(3),INTERVAL"
                + " 1 HOUR)) ON DUPLICATE KEY UPDATE"
                + " config_version=VALUES(config_version),generation=VALUES(generation),status='READING',bytes_staged=0,expires_at=VALUES(expires_at)")
    int start(
            @Param("id") Long source,
            @Param("version") Long version,
            @Param("generation") String generation);

    @Select(
            "SELECT response_json FROM directory_stage_page WHERE generation=#{generation} AND"
                    + " request_key=#{key}")
    String page(@Param("generation") String generation, @Param("key") String key);

    @Insert(
            "INSERT IGNORE INTO directory_stage_page(generation,request_key,response_json)"
                    + " VALUES(#{generation},#{key},#{json})")
    int save(
            @Param("generation") String generation,
            @Param("key") String key,
            @Param("json") String json);

    @Update(
            "UPDATE directory_stage_session SET bytes_staged=bytes_staged+#{bytes} WHERE"
                    + " generation=#{generation} AND bytes_staged+#{bytes}<=268435456 AND"
                    + " status='READING'")
    int increment(@Param("generation") String generation, @Param("bytes") int bytes);

    @Update(
            "UPDATE directory_stage_session SET status='COMPLETE' WHERE source_id=#{id} AND"
                    + " generation=#{generation}")
    int complete(@Param("id") Long source, @Param("generation") String generation);

    @Delete("DELETE FROM directory_stage_page WHERE generation=#{generation}")
    int clear(@Param("generation") String generation);
}
