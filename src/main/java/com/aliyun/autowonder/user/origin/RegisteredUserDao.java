package com.aliyun.autowonder.user.origin;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * 「按创建来源」用户列表：只查自助注册账号，已逻辑删除的不出现
 * （deleted 是另一种状态，由平台用户管理页承载）。
 */
@Mapper
public interface RegisteredUserDao {
    List<RegisteredUserRow> page(@Param("keyword") String keyword,
                                 @Param("status") Integer status,
                                 @Param("isAdmin") Integer isAdmin,
                                 @Param("offset") int offset,
                                 @Param("limit") int limit);

    long count(@Param("keyword") String keyword,
               @Param("status") Integer status,
               @Param("isAdmin") Integer isAdmin);

    List<RegisteredUserRow> pageFiltered(@Param("keyword") String keyword,
            @Param("status") Integer status, @Param("isAdmin") Integer isAdmin,
            @Param("canCreateWorkspace") Boolean canCreateWorkspace, @Param("defaultAllowed") boolean defaultAllowed,
            @Param("offset") int offset, @Param("limit") int limit);

    long countFiltered(@Param("keyword") String keyword,
            @Param("status") Integer status, @Param("isAdmin") Integer isAdmin,
            @Param("canCreateWorkspace") Boolean canCreateWorkspace, @Param("defaultAllowed") boolean defaultAllowed);
}