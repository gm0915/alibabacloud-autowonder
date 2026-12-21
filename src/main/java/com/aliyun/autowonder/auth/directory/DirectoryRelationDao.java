package com.aliyun.autowonder.auth.directory;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface DirectoryRelationDao {
    /** 某一来源下的全部成员关系边，按 id 升序。 */
    List<DirectoryRelationDO> listBySource(@Param("sourceId") Long sourceId);
}
