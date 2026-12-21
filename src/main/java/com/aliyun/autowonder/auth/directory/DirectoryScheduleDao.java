package com.aliyun.autowonder.auth.directory;

import org.apache.ibatis.annotations.*;

import java.util.Date;
import java.util.Map;

@Mapper
public interface DirectoryScheduleDao {
    @Select("SELECT * FROM directory_schedule_state WHERE source_id=#{id}")
    Map<String, Object> state(@Param("id") Long id);

    @Insert(
            "INSERT INTO"
                + " directory_schedule_state(source_id,last_attempt_at,next_attempt_at,consecutive_failures,last_status)"
                + " VALUES(#{id},CURRENT_TIMESTAMP(3),#{next},#{failures},#{status}) ON DUPLICATE"
                + " KEY UPDATE"
                + " last_attempt_at=VALUES(last_attempt_at),next_attempt_at=VALUES(next_attempt_at),consecutive_failures=VALUES(consecutive_failures),last_status=VALUES(last_status)")
    int save(
            @Param("id") Long id,
            @Param("next") Date next,
            @Param("failures") int failures,
            @Param("status") String status);
}
