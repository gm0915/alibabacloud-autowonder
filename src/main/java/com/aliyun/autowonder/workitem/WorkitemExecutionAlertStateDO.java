package com.aliyun.autowonder.workitem;

import lombok.Getter;
import lombok.Setter;

import java.util.Date;

/** 按工单持久化的执行异常观测账本；去重独立于站内通知的已读/删除状态。 */
@Getter
@Setter
public class WorkitemExecutionAlertStateDO {
    private Long id;
    private Long tenantId;
    private Long workitemId;
    private Long dispatchId;
    private String alertCondition;
    private boolean episodeOpen;
    private String episodeKey;
    private boolean notified;
    private Date episodeStartedAt;
    private Date idleAnchor;
    private Date lastObservedAt;
    private Integer version;
    private Date gmtModified;
}