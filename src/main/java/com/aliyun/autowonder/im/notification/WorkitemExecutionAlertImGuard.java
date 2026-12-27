package com.aliyun.autowonder.im.notification;

import com.aliyun.autowonder.workitem.WorkitemDO;
import com.aliyun.autowonder.workitem.WorkitemDao;
import com.aliyun.autowonder.workitem.WorkitemExecutionAlertNotification;
import org.springframework.stereotype.Component;

/**
 * 执行异常 IM 发送前的实时复核：工单仍存在、工作空间未删除、收件人仍有只读权限。
 * 只拦截本类型；其他既有通知类型的行为保持不变。
 */
@Component
public class WorkitemExecutionAlertImGuard {

    private final WorkitemDao workitemDao;
    private final WorkitemExecutionAlertNotification notification;

    public WorkitemExecutionAlertImGuard(WorkitemDao workitemDao,
                                         WorkitemExecutionAlertNotification notification) {
        this.workitemDao = workitemDao;
        this.notification = notification;
    }

    public boolean allow(ImNotificationTask task) {
        if (task == null || !ImNotificationTask.TYPE_WORKITEM_EXECUTION_ABNORMAL.equals(task.notificationType())) {
            return true;
        }
        if (task.workitemId() <= 0 || task.recipientUserId() <= 0) {
            return false;
        }
        WorkitemDO workitem = workitemDao.findById(task.workitemId());
        if (workitem == null || workitem.getTenantId() == null || workitem.getTenantId() != task.tenantId()
                || Integer.valueOf(1).equals(workitem.getIsDeleted())) {
            return false;
        }
        return notification.isEligible(workitem.getTenantId(), task.recipientUserId());
    }
}