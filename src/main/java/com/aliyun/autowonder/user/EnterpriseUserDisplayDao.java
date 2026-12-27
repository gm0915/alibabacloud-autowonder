package com.aliyun.autowonder.user;

import lombok.Getter;
import lombok.Setter;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.Collection;
import java.util.List;

/** 企业资料仅用于管理展示，不参与账号匹配或密码恢复。 */
@Mapper
public interface EnterpriseUserDisplayDao {
    List<DirectoryProfile> directoryProfiles(@Param("userIds") Collection<Long> userIds);

    List<Long> candidateUserIds(@Param("keyword") String keyword);

    @Getter
    @Setter
    class DirectoryProfile {
        private Long userId;
        private Long sourceId;
        private String sourceType;
        private String attributesJson;
        private String configJson;
        private Long nicknameSourceId;
        private Long emailSourceId;
    }
}
