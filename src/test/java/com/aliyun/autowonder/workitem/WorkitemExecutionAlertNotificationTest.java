package com.aliyun.autowonder.workitem;

import com.aliyun.autowonder.notification.NotifyEvent;
import com.aliyun.autowonder.notification.NotifyService;
import com.aliyun.autowonder.user.UserDO;
import com.aliyun.autowonder.user.UserDao;
import com.aliyun.autowonder.workspace.WorkspaceMemberDO;
import com.aliyun.autowonder.workspace.WorkspaceMemberDao;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WorkitemExecutionAlertNotificationTest {

    private static final long TENANT = 7L;
    private static final long WID = 42L;

    private final WorkitemWatcherService watchers = mock(WorkitemWatcherService.class);
    private final WorkspaceMemberDao memberDao = mock(WorkspaceMemberDao.class);
    private final UserDao userDao = mock(UserDao.class);
    private final NotifyService notifyService = mock(NotifyService.class);
    private final WorkitemExecutionAlertNotification notification =
            new WorkitemExecutionAlertNotification(watchers, memberDao, userDao, notifyService);

    @Test
    void mergesResponsibilityAndWatchersWithDeduplication() {
        when(watchers.watcherUserIds(TENANT, WID)).thenReturn(List.of(2L, 3L, 4L));
        eligible(1L, 2L, 3L);

        List<Long> recipients = notification.resolveRecipients(workitem("HUMAN", 2L, 1L, 9L));

        assertEquals(List.of(1L, 2L, 3L), recipients);
    }

    @Test
    void fallsBackToCreatorOnlyWhenNoHumanResponsibleRemains() {
        when(watchers.watcherUserIds(TENANT, WID)).thenReturn(List.of(8L));
        eligible(8L, 9L);

        List<Long> recipients = notification.resolveRecipients(workitem("AGENT", 100L, null, 9L));

        assertEquals(List.of(8L, 9L), recipients);
    }

    @Test
    void eligibleOperatorMeansCreatorIsNotAdded() {
        when(watchers.watcherUserIds(TENANT, WID)).thenReturn(List.of());
        eligible(1L);

        List<Long> recipients = notification.resolveRecipients(workitem("AGENT", 100L, 1L, 9L));

        assertEquals(List.of(1L), recipients);
    }

    @Test
    void inaccessibleResponsibleUsersFallBackToCreator() {
        when(watchers.watcherUserIds(TENANT, WID)).thenReturn(List.of());
        when(memberDao.findByWorkspaceAndUser(TENANT, 1L)).thenReturn(null);
        when(memberDao.findByWorkspaceAndUser(TENANT, 2L)).thenReturn(member("READ_ONLY", 1));
        eligible(9L);

        List<Long> recipients = notification.resolveRecipients(workitem("HUMAN", 2L, 1L, 9L));

        assertEquals(List.of(9L), recipients);
    }

    @Test
    void readOnlyWatcherQualifiesAndRevokedMemberDoesNot() {
        when(watchers.watcherUserIds(TENANT, WID)).thenReturn(List.of(5L, 6L));
        when(memberDao.findByWorkspaceAndUser(TENANT, 5L)).thenReturn(member("READ_ONLY", 0));
        when(memberDao.findByWorkspaceAndUser(TENANT, 6L)).thenReturn(member("ADMIN", 1));
        when(userDao.findById(5L)).thenReturn(activeUser());

        List<Long> recipients = notification.resolveRecipients(workitem("AGENT", 100L, null, null));

        assertEquals(List.of(5L), recipients);
    }

    @Test
    void inactiveAccountIsNotNotified() {
        when(watchers.watcherUserIds(TENANT, WID)).thenReturn(List.of(5L));
        when(memberDao.findByWorkspaceAndUser(TENANT, 5L)).thenReturn(member("READ_ONLY", 0));
        UserDO deactivated = activeUser();
        deactivated.setStatus(1);
        deactivated.setPasswordHash(null);
        when(userDao.findById(5L)).thenReturn(deactivated);

        assertTrue(notification.resolveRecipients(workitem("AGENT", 100L, null, null)).isEmpty());
    }

    @Test
    void buildsEventWithWorkitemLinkReferenceAndLocalizedFallbacks() {
        WorkitemDO workitem = workitem("HUMAN", 2L, 1L, 9L);
        workitem.setTitle(" ");
        WorkitemExecutionAlertNotification.Observation observation =
                new WorkitemExecutionAlertNotification.Observation("FAILED", null, null, null, "FAILED");

        NotifyEvent event = notification.buildEvent(workitem, observation, List.of(1L));

        assertEquals(WorkitemExecutionAlertNotification.TYPE, event.getType());
        assertEquals("WORKITEM", event.getRefType());
        assertEquals(Long.valueOf(WID), event.getRefId());
        assertEquals("/workitems/42?workspaceId=7", event.getLink());
        assertEquals("notification.workitem_execution_abnormal.title", event.getTitleKey());
        assertEquals("notification.workitem_execution_abnormal.content", event.getContentKey());
        assertEquals(List.of(1L), event.getRecipientIds());

        Object[] englishTitle = event.getTitleArgsResolver().apply(Locale.US);
        assertEquals("Work item #42", englishTitle[0]);
        Object[] englishContent = event.getContentArgsResolver().apply(Locale.US);
        assertEquals("Step not recorded", englishContent[0]);
        assertEquals("Execution failed. See the work item for details.", englishContent[1]);
    }

    @Test
    void rendersStalledReasonWithMeasuredDuration() {
        String paused = WorkitemExecutionAlertNotification.reasonFor(
                new WorkitemExecutionAlertNotification.Observation("STALLED", "步骤", null, 90L, "PAUSED"),
                Locale.CHINA);
        assertTrue(paused.contains("暂停后"));
        assertTrue(paused.contains("90"));

        String stalled = WorkitemExecutionAlertNotification.reasonFor(
                new WorkitemExecutionAlertNotification.Observation("STALLED", "步骤", null, 61L, "RUNNING"),
                Locale.US);
        assertTrue(stalled.contains("61"));
    }

    @Test
    void sanitizesCredentialsAndSignedLinksAndTruncatesToLimit() {
        String raw = "download failed Authorization: Bearer abc123 token=secret "
                + "https://oss.example.com/pkg.zip?Signature=xyz&Expires=1 "
                + "x".repeat(400);

        String safe = WorkitemExecutionAlertNotification.safeError(raw);

        assertFalse(safe.contains("abc123"));
        assertFalse(safe.contains("secret"));
        assertFalse(safe.contains("Signature=xyz"));
        assertTrue(safe.codePointCount(0, safe.length()) <= 240);
        assertNull(WorkitemExecutionAlertNotification.safeError("  "));
    }

    @Test
    void notifyWithoutRecipientsDoesNotCreateRows() {
        when(watchers.watcherUserIds(TENANT, WID)).thenReturn(List.of());

        int sent = notification.notify(workitem("AGENT", 100L, null, null),
                new WorkitemExecutionAlertNotification.Observation("FAILED", null, null, null, "FAILED"));

        assertEquals(0, sent);
        verify(notifyService, never()).notify(any());
    }



    @Test
    void missingCreatorAndZeroOperatorYieldNoRecipients() {
        when(watchers.watcherUserIds(TENANT, WID)).thenReturn(List.of());

        List<Long> recipients = notification.resolveRecipients(workitem("AGENT", 100L, 0L, null));

        assertTrue(recipients.isEmpty());
    }

    @Test
    void memberWithoutAccessLevelIsIneligible() {
        when(memberDao.findByWorkspaceAndUser(TENANT, 5L)).thenReturn(member(null, 0));

        assertFalse(notification.isEligible(TENANT, 5L));
    }

    @Test
    void nullTitleUsesTheLocalizedFallback() {
        assertEquals("工单 #42", WorkitemExecutionAlertNotification.titleFor(null, 42L, Locale.CHINA));
        assertEquals("Work item #42", WorkitemExecutionAlertNotification.titleFor(null, 42L, Locale.US));
    }

    @Test
    void blankErrorFallsBackToTheStatusCopy() {
        String reason = WorkitemExecutionAlertNotification.reasonFor(
                new WorkitemExecutionAlertNotification.Observation("FAILED", null, "  ", null, "FAILED"), Locale.CHINA);

        assertTrue(reason.contains("详细信息请查看工单"));
    }

    @Test
    void notifyCreatesRowsForResolvedRecipients() {
        when(watchers.watcherUserIds(TENANT, WID)).thenReturn(List.of());
        eligible(1L);

        int sent = notification.notify(workitem("AGENT", 100L, 1L, 9L),
                new WorkitemExecutionAlertNotification.Observation("FAILED", null, null, null, "FAILED"));

        assertEquals(1, sent);
        verify(notifyService).notify(any());
    }

    @Test
    void memberWithNullStatusIsIneligible() {
        WorkspaceMemberDO member = member("READ_ONLY", 0);
        member.setStatus(null);
        when(memberDao.findByWorkspaceAndUser(TENANT, 5L)).thenReturn(member);

        assertFalse(notification.isEligible(TENANT, 5L));
    }

    @Test
    void memberWithDeletedFlagIsIneligible() {
        WorkspaceMemberDO member = member("READ_ONLY", 0);
        member.setIsDeleted(1);
        when(memberDao.findByWorkspaceAndUser(TENANT, 5L)).thenReturn(member);

        assertFalse(notification.isEligible(TENANT, 5L));
    }

    @Test
    void memberWithBlankAccessLevelIsIneligible() {
        when(memberDao.findByWorkspaceAndUser(TENANT, 5L)).thenReturn(member("  ", 0));

        assertFalse(notification.isEligible(TENANT, 5L));
    }

    @Test
    void missingMemberIsIneligible() {
        when(memberDao.findByWorkspaceAndUser(TENANT, 5L)).thenReturn(null);

        assertFalse(notification.isEligible(TENANT, 5L));
    }

    @Test
    void titleAndStepAreCappedAtStorageLimits() {
        assertEquals("x".repeat(180), WorkitemExecutionAlertNotification.titleFor("x".repeat(300), 42L, Locale.CHINA));
        assertEquals("s".repeat(128), WorkitemExecutionAlertNotification.stepFor("s".repeat(300), Locale.CHINA));
    }

    @Test
    void titleUsesTheWorkitemNameWhenPresent() {
        WorkitemDO workitem = workitem("AGENT", 100L, null, null);
        NotifyEvent event = notification.buildEvent(workitem,
                new WorkitemExecutionAlertNotification.Observation("FAILED", "上传执行结果", null, null, "FAILED"),
                List.of(1L));

        assertEquals("更新执行器配置", event.getTitleArgsResolver().apply(Locale.US)[0]);
        assertEquals("上传执行结果", event.getContentArgsResolver().apply(Locale.US)[0]);
    }

    @Test
    void terminalReasonsCoverDetailsAndFallbacks() {
        String timeout = WorkitemExecutionAlertNotification.reasonFor(
                new WorkitemExecutionAlertNotification.Observation("TIMEOUT", null, null, null, "TIMEOUT"), Locale.CHINA);
        assertTrue(timeout.contains("执行超时"));
        String timeoutDetail = WorkitemExecutionAlertNotification.reasonFor(
                new WorkitemExecutionAlertNotification.Observation("TIMEOUT", null, "gateway bad", null, "TIMEOUT"),
                Locale.CHINA);
        assertTrue(timeoutDetail.contains("gateway bad"));
        String canceled = WorkitemExecutionAlertNotification.reasonFor(
                new WorkitemExecutionAlertNotification.Observation("CANCELED", null, null, null, "CANCELED"), Locale.CHINA);
        assertTrue(canceled.contains("取消"));
        String failedDetail = WorkitemExecutionAlertNotification.reasonFor(
                new WorkitemExecutionAlertNotification.Observation("FAILED", null, "boom", null, "FAILED"), Locale.CHINA);
        assertTrue(failedDetail.contains("boom"));
        String failedFallback = WorkitemExecutionAlertNotification.reasonFor(
                new WorkitemExecutionAlertNotification.Observation("FAILED", null, null, null, "FAILED"), Locale.CHINA);
        assertTrue(failedFallback.contains("详细信息请查看工单"));
        String stalledWithoutMinutes = WorkitemExecutionAlertNotification.reasonFor(
                new WorkitemExecutionAlertNotification.Observation("STALLED", null, null, null, "RUNNING"), Locale.CHINA);
        assertTrue(stalledWithoutMinutes.contains("无进展"));
    }

    @Test
    void safeErrorKeepsShortSafeTextAndTruncationHandlesNull() {
        assertEquals("plain error", WorkitemExecutionAlertNotification.safeError("plain error"));
        assertNull(WorkitemExecutionAlertNotification.truncateCodePoints(null, 5));
        assertEquals("abc", WorkitemExecutionAlertNotification.truncateCodePoints("abc", 5));
    }

    private void eligible(Long... userIds) {
        for (Long userId : userIds) {
            when(memberDao.findByWorkspaceAndUser(TENANT, userId)).thenReturn(member("READ_ONLY", 0));
            when(userDao.findById(userId)).thenReturn(activeUser());
        }
    }

    private static WorkitemDO workitem(String assigneeType, Long assigneeRef, Long operatorId, Long creatorId) {
        WorkitemDO workitem = new WorkitemDO();
        workitem.setId(WID);
        workitem.setTenantId(TENANT);
        workitem.setTitle("更新执行器配置");
        workitem.setAssigneeType(assigneeType);
        workitem.setAssigneeRef(assigneeRef);
        workitem.setAssignOperatorId(operatorId);
        workitem.setCreatorId(creatorId);
        workitem.setIsDeleted(0);
        return workitem;
    }

    private static WorkspaceMemberDO member(String accessLevel, int status) {
        WorkspaceMemberDO member = new WorkspaceMemberDO();
        member.setTenantId(TENANT);
        member.setAccessLevel(accessLevel);
        member.setStatus(status);
        member.setIsDeleted(0);
        return member;
    }

    private static UserDO activeUser() {
        UserDO user = new UserDO();
        user.setStatus(0);
        user.setIsDeleted(0);
        user.setPasswordHash("hash");
        return user;
    }
}