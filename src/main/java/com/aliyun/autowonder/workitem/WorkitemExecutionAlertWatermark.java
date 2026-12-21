package com.aliyun.autowonder.workitem;

import lombok.Getter;
import lombok.Setter;

import java.util.Date;

/** 共享 UTC 上线水位与三类扫描游标；重启后从游标继续，避免整表重扫。 */
@Getter
@Setter
public class WorkitemExecutionAlertWatermark {
    private Date activationTime;
}