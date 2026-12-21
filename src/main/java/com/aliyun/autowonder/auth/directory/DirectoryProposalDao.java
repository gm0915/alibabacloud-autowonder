package com.aliyun.autowonder.auth.directory;

import org.apache.ibatis.annotations.*;

import java.util.List;

@Mapper
public interface DirectoryProposalDao {
    @Select(
            "SELECT * FROM directory_publish_proposal WHERE source_id=#{id} AND version=#{version}"
                + " AND fingerprint=#{fingerprint} AND status='PENDING_REVIEW' LIMIT 1 FOR UPDATE")
    DirectoryProposalDO pending(
            @Param("id") Long source,
            @Param("version") Long version,
            @Param("fingerprint") String fingerprint);

    @Select(
            "SELECT COUNT(*) FROM directory_publish_proposal WHERE source_id=#{id} AND"
                    + " status='PENDING_REVIEW'")
    long openCount(@Param("id") Long source);

    @Insert(
            "INSERT INTO"
                + " directory_publish_proposal(id,source_id,version,status,payload_json,fingerprint,stats_json)"
                + " VALUES(#{id},#{sourceId},#{version},#{status},#{payloadJson},#{fingerprint},#{statsJson})")
    int insert(DirectoryProposalDO row);

    @Select("SELECT * FROM directory_publish_proposal WHERE source_id=#{sourceId} AND id=#{id}")
    DirectoryProposalDO find(@Param("sourceId") Long sourceId, @Param("id") String id);

    @Select(
            "SELECT * FROM directory_publish_proposal WHERE source_id=#{sourceId} AND id=#{id} FOR"
                    + " UPDATE")
    DirectoryProposalDO lock(@Param("sourceId") Long sourceId, @Param("id") String id);

    @Select(
            "SELECT id,source_id,version,status,created_at,reviewed_by,stats_json FROM"
                + " directory_publish_proposal WHERE source_id=#{sourceId} ORDER BY created_at DESC"
                + " LIMIT 100")
    List<DirectoryProposalDO> list(@Param("sourceId") Long sourceId);

    @Update(
            "UPDATE directory_publish_proposal SET"
                    + " status=#{status},reviewed_by=#{reviewedBy},reviewed_at=CURRENT_TIMESTAMP(3)"
                    + " WHERE source_id=#{sourceId} AND id=#{id} AND status='PENDING_REVIEW'")
    int finish(DirectoryProposalDO row);
}
