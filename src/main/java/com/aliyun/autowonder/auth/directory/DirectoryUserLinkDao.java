package com.aliyun.autowonder.auth.directory;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.Collection;
import java.util.List;

@Mapper
public interface DirectoryUserLinkDao {
    /** 单一来源下的有效人员映射；已脱管（RELEASED）的历史行不参与展示。 */
    List<DirectoryUserLinkDO> listActiveBySource(@Param("sourceId") Long sourceId);

    /** 批量取多个账号的有效来源映射，用于列表页一次性解析“所属来源”。 */
    List<DirectoryUserLinkDO> listActiveByUserIds(@Param("userIds") Collection<Long> userIds);
}
