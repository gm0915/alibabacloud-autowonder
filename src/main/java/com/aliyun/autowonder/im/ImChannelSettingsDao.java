package com.aliyun.autowonder.im;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface ImChannelSettingsDao {
    ImChannelSettingsDO find(@Param("provider") String provider);

    /** Row-locking read used by the atomic channel save. */
    ImChannelSettingsDO findForUpdate(@Param("provider") String provider);

    int insertIfAbsent(@Param("provider") String provider,
            @Param("robotMode") String robotMode,
            @Param("subscriptionMode") String subscriptionMode);

    int update(@Param("provider") String provider,
            @Param("robotMode") String robotMode,
            @Param("subscriptionMode") String subscriptionMode);

    int incrementVersion(@Param("provider") String provider);
}