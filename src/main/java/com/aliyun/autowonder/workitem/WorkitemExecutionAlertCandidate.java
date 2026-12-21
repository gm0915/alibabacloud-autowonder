package com.aliyun.autowonder.workitem;

import lombok.Getter;
import lombok.Setter;

/**
 * 不可变扫描候选：只携带定位信息，判定与收件人解析在消费时重新加载，避免使用过期投影。
 */
@Getter
@Setter
public class WorkitemExecutionAlertCandidate {
    private Long tenantId;
    private Long workitemId;
    private Long dispatchId;
}