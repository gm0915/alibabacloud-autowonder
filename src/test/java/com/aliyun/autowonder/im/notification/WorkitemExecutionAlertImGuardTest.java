package com.aliyun.autowonder.im.notification;

import com.aliyun.autowonder.workitem.WorkitemDO;
import com.aliyun.autowonder.workitem.WorkitemDao;
import com.aliyun.autowonder.workitem.WorkitemExecutionAlertNotification;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WorkitemExecutionAlertImGuardTest {

    private final WorkitemDao workitemDao = mock(WorkitemDao.class);
    private final WorkitemExecutionAlertNotification notification = mock(WorkitemExecutionAlertNotification.class);
    private final WorkitemExecutionAlertImGuard guard =
            new WorkitemExecutionAlertImGuard(workitemDao, notification);

    @Test
    void otherNotificationTypesAreNotAffected() {
        ImNotificationTask task = ImNotificationTask.systemNotification("k", 1L, 7L, 42L, 9L,
                ImNotificationTask.TYPE_WORKSPACE_ACCESS_REQUEST, null, "t", "c", "/x", null);

        assertTrue(guard.allow(task));
        verify(workitemDao, never()).findById(42L);
    }

    @Test
    void nullTaskIsAllowed() {
        assertTrue(guard.allow(null));
    }


    @Test
    void invalidRecipientIdBlocksDelivery() {
        ImNotificationTask task = ImNotificationTask.systemNotification("k", 1L, 7L, 42L, 0L,
                ImNotificationTask.TYPE_WORKITEM_EXECUTION_ABNORMAL, null, "t", "c", "/x", null);

        assertFalse(guard.allow(task));
    }

    @Test
    void missingWorkitemBlocksDelivery() {
        when(workitemDao.findById(42L)).thenReturn(null);

        assertFalse(guard.allow(executionTask()));
    }

    @Test
    void tenantMismatchBlocksDelivery() {
        WorkitemDO workitem = workitem();
        workitem.setTenantId(8L);
        when(workitemDao.findById(42L)).thenReturn(workitem);

        assertFalse(guard.allow(executionTask()));
    }

    @Test
    void liveWorkitemAndReadableRecipientAreAllowed() {
        when(workitemDao.findById(42L)).thenReturn(workitem());
        when(notification.isEligible(7L, 9L)).thenReturn(true);

        assertTrue(guard.allow(executionTask()));
    }

    @Test
    void deletedWorkitemBlocksDelivery() {
        WorkitemDO workitem = workitem();
        workitem.setIsDeleted(1);
        when(workitemDao.findById(42L)).thenReturn(workitem);

        assertFalse(guard.allow(executionTask()));
    }

    @Test
    void revokedRecipientBlocksDelivery() {
        when(workitemDao.findById(42L)).thenReturn(workitem());
        when(notification.isEligible(7L, 9L)).thenReturn(false);

        assertFalse(guard.allow(executionTask()));
    }

    @Test
    void missingWorkitemReferenceBlocksDelivery() {
        ImNotificationTask task = ImNotificationTask.systemNotification("k", 1L, 7L, 0L, 9L,
                ImNotificationTask.TYPE_WORKITEM_EXECUTION_ABNORMAL, null, "t", "c", "/x", null);

        assertFalse(guard.allow(task));
    }

    private static ImNotificationTask executionTask() {
        return ImNotificationTask.systemNotification("k", 1L, 7L, 42L, 9L,
                ImNotificationTask.TYPE_WORKITEM_EXECUTION_ABNORMAL, null, "t", "c",
                "/workitems/42?workspaceId=7", null);
    }

    private static WorkitemDO workitem() {
        WorkitemDO workitem = new WorkitemDO();
        workitem.setId(42L);
        workitem.setTenantId(7L);
        workitem.setIsDeleted(0);
        return workitem;
    }
}