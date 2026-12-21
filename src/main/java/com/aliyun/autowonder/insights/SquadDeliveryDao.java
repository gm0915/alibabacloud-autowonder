package com.aliyun.autowonder.insights;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import java.util.Date;
import java.util.List;

@Mapper
public interface SquadDeliveryDao {
    List<SquadDeliveryService.Squad> squads(@Param("tenantId") long tenantId);
    /** 按小队归属分组的周期计数；squadId 为 null 的行是未归属工单。 */
    List<SquadDeliveryService.SquadCount> counts(@Param("tenantId") long tenantId,
            @Param("start") Date start, @Param("end") Date end);
}
