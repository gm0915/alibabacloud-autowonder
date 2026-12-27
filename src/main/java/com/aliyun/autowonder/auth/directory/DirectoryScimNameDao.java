package com.aliyun.autowonder.auth.directory;

import org.apache.ibatis.annotations.*;

@Mapper
public interface DirectoryScimNameDao {
    @Delete("DELETE FROM directory_scim_username WHERE source_id=#{sourceId} AND resource_id=#{id}")
    int clear(@Param("sourceId") Long source, @Param("id") String id);

    @Insert(
            "INSERT INTO directory_scim_username(source_id,normalized_name,resource_id)"
                    + " VALUES(#{sourceId},#{name},#{id})")
    int reserve(@Param("sourceId") Long source, @Param("name") String name, @Param("id") String id);
}
