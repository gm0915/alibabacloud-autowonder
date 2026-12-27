package com.aliyun.autowonder.workitem;

import lombok.Getter;
import lombok.Setter;

import java.util.Date;

/** 已提交的不可变生命周期事实；与来源写入同事务，异步消费并在重启后重放。 */
@Getter
@Setter
public class WorkitemExecutionAlertFactDO {
    public static final String SOURCE_DISPATCH_TERMINAL = "DISPATCH_TERMINAL";
    public static final String SOURCE_STATUS_CATEGORY = "STATUS_CATEGORY";
    /** Work item moved between status nodes whose categories differ (covers IN_PROGRESS re-entry). */
    public static final String SOURCE_WORKITEM_CATEGORY = "WORKITEM_CATEGORY";

    private Long id;
    private Long tenantId;
    private Long workitemId;
    private Long dispatchId;
    private String source;
    private String sourceRevision;
    private String conditionStatus;
    private Date sourceTime;
    private boolean processed;
    private boolean notified;
}