package com.aliyun.autowonder.sdlc;

import com.aliyun.autowonder.sdlc.dto.SdlcVersionNoRow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.Collection;
import java.util.List;

@Mapper
public interface SdlcVersionDao {
    int insert(SdlcVersionDO version);

    /** Summary rows only; configuration_json is intentionally not selected. */
    List<SdlcVersionDO> listPage(@Param("tenantId") long tenantId, @Param("sdlcId") long sdlcId,
                                 @Param("offset") int offset, @Param("limit") int limit);

    long count(@Param("tenantId") long tenantId, @Param("sdlcId") long sdlcId);

    SdlcVersionDO findBySdlcAndNo(@Param("tenantId") long tenantId, @Param("sdlcId") long sdlcId,
                                  @Param("versionNo") int versionNo);

    SdlcVersionDO findLatest(@Param("tenantId") long tenantId, @Param("sdlcId") long sdlcId);

    Integer maxVersionNo(@Param("tenantId") long tenantId, @Param("sdlcId") long sdlcId);

    List<SdlcVersionNoRow> listLatestVersionNos(
            @Param("tenantId") long tenantId, @Param("sdlcIds") Collection<Long> sdlcIds);

    int softDeleteBySdlc(@Param("tenantId") long tenantId, @Param("sdlcId") long sdlcId);
}