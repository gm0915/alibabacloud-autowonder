package com.aliyun.autowonder.auth.directory;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface DirectorySourceDao {
    /** 全部来源（含已暂停），按 id 升序；平台管理页面用于选择与名称解析。 */
    List<DirectorySourceDO> listAll();

    DirectorySourceDO findById(@Param("id") Long id);

    /** 按混合用途关联的登录连接反查来源；用于一连接一来源的写入校验。 */
    DirectorySourceDO findByConnectionId(@Param("connectionId") Long connectionId);

    /** 写回名称、启停与关联连接；其余列（凭据、租户作用域、同步时间）保持原值。 */
    int update(DirectorySourceDO source);
}
