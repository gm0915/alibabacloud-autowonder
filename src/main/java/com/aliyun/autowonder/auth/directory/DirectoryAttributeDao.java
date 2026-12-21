package com.aliyun.autowonder.auth.directory;

import org.apache.ibatis.annotations.*;

import java.util.List;
import java.util.Map;

@Mapper
public interface DirectoryAttributeDao {
    @Insert(
            "INSERT INTO directory_attribute_value(source_id,user_id,target,value,priority)"
                + " VALUES(#{sourceId},#{userId},#{target},#{value},#{priority}) ON DUPLICATE KEY"
                + " UPDATE value=VALUES(value),priority=VALUES(priority)")
    int contribute(DirectoryAttributeValueDO value);

    @Delete(
            "DELETE FROM directory_attribute_value WHERE source_id=#{sourceId} AND"
                    + " user_id=#{userId} AND target=#{target}")
    int remove(
            @Param("sourceId") Long sourceId,
            @Param("userId") Long userId,
            @Param("target") String target);

    @Select(
            "SELECT * FROM directory_attribute_value WHERE user_id=#{userId} AND target=#{target}"
                    + " ORDER BY priority DESC,source_id")
    List<DirectoryAttributeValueDO> values(
            @Param("userId") Long userId, @Param("target") String target);

    @Select(
            "SELECT * FROM directory_attribute_projection WHERE user_id=#{userId} AND"
                    + " target=#{target} FOR UPDATE")
    DirectoryAttributeValueDO projection(
            @Param("userId") Long userId, @Param("target") String target);

    @Insert(
            "INSERT INTO directory_attribute_projection(source_id,user_id,target,value,priority)"
                + " VALUES(#{sourceId},#{userId},#{target},#{value},#{priority}) ON DUPLICATE KEY"
                + " UPDATE"
                + " source_id=VALUES(source_id),value=VALUES(value),priority=VALUES(priority)")
    int project(DirectoryAttributeValueDO value);

    @Delete(
            "DELETE FROM directory_attribute_projection WHERE user_id=#{userId} AND"
                    + " target=#{target}")
    int clearProjection(@Param("userId") Long userId, @Param("target") String target);

    @Insert(
            "INSERT INTO directory_conflict(source_id,user_id,target,category,status)"
                    + " VALUES(#{sourceId},#{userId},#{target},#{category},'OPEN') ON DUPLICATE KEY"
                    + " UPDATE"
                    + " category=VALUES(category),status='OPEN',gmt_modified=CURRENT_TIMESTAMP(3)")
    int conflict(
            @Param("sourceId") Long sourceId,
            @Param("userId") Long userId,
            @Param("target") String target,
            @Param("category") String category);

    @Update(
            "UPDATE directory_conflict SET status='RESOLVED',gmt_modified=CURRENT_TIMESTAMP(3)"
                    + " WHERE source_id=#{sourceId} AND user_id=#{userId} AND target=#{target}")
    int resolve(
            @Param("sourceId") Long sourceId,
            @Param("userId") Long userId,
            @Param("target") String target);

    @Select(
            "SELECT source_id,user_id,target,category,status,gmt_modified FROM directory_conflict"
                    + " WHERE source_id=#{sourceId} ORDER BY gmt_modified DESC LIMIT 500")
    List<Map<String, Object>> conflicts(@Param("sourceId") Long sourceId);
}
