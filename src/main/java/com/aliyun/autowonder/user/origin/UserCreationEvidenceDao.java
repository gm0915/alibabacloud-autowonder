package com.aliyun.autowonder.user.origin;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface UserCreationEvidenceDao {
    /** 每账号唯一：返回 null 表示存量账号尚未补录证据。 */
    UserCreationEvidenceDO findByUserId(@Param("userId") Long userId);

    int insert(UserCreationEvidenceDO evidence);
}