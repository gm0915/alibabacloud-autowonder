package com.aliyun.autowonder.auth.directory;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface DirectoryObjectDao {
    /** 某一来源下的全部对象（人员/组织/组），按类型与稳定标识升序。 */
    List<DirectoryObjectDO> listBySource(@Param("sourceId") Long sourceId);
}
