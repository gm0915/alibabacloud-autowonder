package com.aliyun.autowonder.workitem;

import com.aliyun.autowonder.common.i18n.SystemMessages;
import com.aliyun.autowonder.notification.NotifyEvent;
import com.aliyun.autowonder.notification.NotifyService;
import com.aliyun.autowonder.user.UserAccountStates;
import com.aliyun.autowonder.user.UserDO;
import com.aliyun.autowonder.user.UserDao;
import com.aliyun.autowonder.workspace.WorkspaceMemberDO;
import com.aliyun.autowonder.workspace.WorkspaceMemberDao;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 工单执行异常通知的收件人解析与模板渲染。
 *
 * <p>收件人 = 当前真人指派操作人 + 当前真人负责人 + 有效关注者，按用户去重；两者均不可用时用仍有读取权限的创建人兜底。
 * 只读关注者也可以收到；失去工作空间读取权限或账号无效的用户被丢弃。渲染按收件人 {@code ui.locale} 双语输出，
 * 标题/正文在持久化前截断到存储上限。
 */
@Component
public class WorkitemExecutionAlertNotification {

    public static final String TYPE = "WORKITEM_EXECUTION_ABNORMAL";
    public static final String REF_TYPE_WORKITEM = "WORKITEM";

    private static final String TITLE_KEY = "notification.workitem_execution_abnormal.title";
    private static final String TITLE_FALLBACK_KEY = "notification.workitem_execution_abnormal.title_fallback";
    private static final String CONTENT_KEY = "notification.workitem_execution_abnormal.content";
    private static final String STEP_MISSING_KEY = "notification.workitem_execution_abnormal.step_missing";
    private static final String REASON_PREFIX = "notification.workitem_execution_abnormal.reason.";
    private static final String REASON_FAILED = REASON_PREFIX + "failed";
    private static final String REASON_FAILED_DETAIL = REASON_PREFIX + "failed_detail";
    private static final String REASON_TIMEOUT = REASON_PREFIX + "timeout";
    private static final String REASON_TIMEOUT_DETAIL = REASON_PREFIX + "timeout_detail";
    private static final String REASON_CANCELED = REASON_PREFIX + "canceled";
    private static final String REASON_STALLED = REASON_PREFIX + "stalled";
    private static final String REASON_STALLED_PAUSED = REASON_PREFIX + "stalled_paused";

    /** 标题上限 256，留出前缀、编号与安全余量后允许的工单标题长度。 */
    static final int TITLE_ARG_MAX_CODE_POINTS = 180;
    /** 错误摘要上限 240 个 Unicode 码点。 */
    static final int ERROR_MAX_CODE_POINTS = 240;

    private final WorkitemWatcherService watcherService;
    private final WorkspaceMemberDao memberDao;
    private final UserDao userDao;
    private final NotifyService notifyService;

    public WorkitemExecutionAlertNotification(WorkitemWatcherService watcherService, WorkspaceMemberDao memberDao,
                                              UserDao userDao, NotifyService notifyService) {
        this.watcherService = watcherService;
        this.memberDao = memberDao;
        this.userDao = userDao;
        this.notifyService = notifyService;
    }

    /** 异常观测的最小不可变快照；不携带原始诊断明细。 */
    public record Observation(String conditionStatus, String stepName, String safeError,
                              Long stalledMinutes, String dispatchStatus) {
    }

    /** @return 实际生成站内记录的收件人数；0 表示没有可通知对象。 */
    public int notify(WorkitemDO workitem, Observation observation) {
        List<Long> recipients = resolveRecipients(workitem);
        if (recipients.isEmpty()) {
            return 0;
        }
        notifyService.notify(buildEvent(workitem, observation, recipients));
        return recipients.size();
    }

    /**
     * 合并真人指派操作人、真人负责人和有效关注者；仅在两类责任人都不可用时才用有读取权限的创建人兜底。
     */
    public List<Long> resolveRecipients(WorkitemDO workitem) {
        long tenantId = workitem.getTenantId();
        Set<Long> responsibility = new LinkedHashSet<>();
        addIfPresent(responsibility, workitem.getAssignOperatorId());
        if ("HUMAN".equals(workitem.getAssigneeType())) {
            addIfPresent(responsibility, workitem.getAssigneeRef());
        }
        Set<Long> recipients = new LinkedHashSet<>();
        boolean hasResponsible = false;
        for (Long userId : responsibility) {
            if (isEligible(tenantId, userId)) {
                recipients.add(userId);
                hasResponsible = true;
            }
        }
        for (Long userId : watcherService.watcherUserIds(tenantId, workitem.getId())) {
            if (userId != null && isEligible(tenantId, userId)) {
                recipients.add(userId);
            }
        }
        if (!hasResponsible) {
            Long creatorId = workitem.getCreatorId();
            if (creatorId != null && isEligible(tenantId, creatorId)) {
                recipients.add(creatorId);
            }
        }
        return new ArrayList<>(recipients);
    }

    NotifyEvent buildEvent(WorkitemDO workitem, Observation observation, List<Long> recipients) {
        long workitemId = workitem.getId();
        long tenantId = workitem.getTenantId();
        String rawTitle = workitem.getTitle();
        NotifyEvent event = new NotifyEvent();
        event.setTenantId(tenantId);
        event.setType(TYPE);
        event.setRefType(REF_TYPE_WORKITEM);
        event.setRefId(workitemId);
        event.setLink("/workitems/" + workitemId + "?workspaceId=" + tenantId);
        event.setTitleKey(TITLE_KEY);
        event.setTitleArgs(new Object[]{titleFor(rawTitle, workitemId, Locale.CHINA), String.valueOf(workitemId)});
        event.setTitleArgsResolver(locale ->
                new Object[]{titleFor(rawTitle, workitemId, locale), String.valueOf(workitemId)});
        event.setContentKey(CONTENT_KEY);
        event.setContentArgs(new Object[]{
                stepFor(observation.stepName(), Locale.CHINA), reasonFor(observation, Locale.CHINA)});
        event.setContentArgsResolver(locale -> new Object[]{
                stepFor(observation.stepName(), locale), reasonFor(observation, locale)});
        event.setRecipientIds(List.copyOf(recipients));
        return event;
    }

    private static void addIfPresent(Set<Long> target, Long userId) {
        if (userId != null && userId > 0) {
            target.add(userId);
        }
    }

    /** 工作空间成员有效且拥有至少只读权限，账号本身仍可用。 */
    public boolean isEligible(long tenantId, long userId) {
        WorkspaceMemberDO member = memberDao.findByWorkspaceAndUser(tenantId, userId);
        if (member == null || member.getStatus() == null || member.getStatus() != 0
                || Integer.valueOf(1).equals(member.getIsDeleted())) {
            return false;
        }
        String accessLevel = member.getAccessLevel();
        if (accessLevel == null || accessLevel.isBlank()) {
            return false;
        }
        UserDO user = userDao.findById(userId);
        return UserAccountStates.isActive(user);
    }

    static String titleFor(String rawTitle, long workitemId, Locale locale) {
        String title = rawTitle == null ? "" : rawTitle.trim();
        if (title.isEmpty()) {
            return SystemMessages.render(TITLE_FALLBACK_KEY, new Object[]{String.valueOf(workitemId)},
                    "工单 #" + workitemId, locale);
        }
        return truncateCodePoints(title, TITLE_ARG_MAX_CODE_POINTS);
    }

    static String stepFor(String rawStep, Locale locale) {
        String step = rawStep == null ? "" : rawStep.trim();
        if (step.isEmpty()) {
            return SystemMessages.render(STEP_MISSING_KEY, null, "步骤未记录", locale);
        }
        return truncateCodePoints(step, 128);
    }

    static String reasonFor(Observation observation, Locale locale) {
        String status = observation.conditionStatus();
        if (WorkitemExecutionAlertService.REASON_STALLED.equals(status)) {
            Long minutes = observation.stalledMinutes();
            String key = "PAUSED".equals(observation.dispatchStatus())
                    ? REASON_STALLED_PAUSED : REASON_STALLED;
            Object[] args = minutes == null ? new Object[0] : new Object[]{String.valueOf(minutes)};
            return SystemMessages.render(key, args, defaultStalledReason(minutes), locale);
        }
        String safeError = observation.safeError();
        if ("TIMEOUT".equals(status)) {
            return safeError == null || safeError.isBlank()
                    ? SystemMessages.render(REASON_TIMEOUT, null, "执行超时，详细信息请查看工单", locale)
                    : SystemMessages.render(REASON_TIMEOUT_DETAIL, new Object[]{safeError},
                            "执行超时：" + safeError, locale);
        }
        if ("CANCELED".equals(status)) {
            return SystemMessages.render(REASON_CANCELED, null,
                    "最近的执行已被取消，流程无自动恢复，请人工介入", locale);
        }
        return safeError == null || safeError.isBlank()
                ? SystemMessages.render(REASON_FAILED, null, "执行失败，详细信息请查看工单", locale)
                : SystemMessages.render(REASON_FAILED_DETAIL, new Object[]{safeError},
                        "执行失败：" + safeError, locale);
    }

    private static String defaultStalledReason(Long minutes) {
        return minutes == null ? "执行长期无进展，请人工介入" : "执行已超过 " + minutes + " 分钟无进展，请人工介入";
    }

    /**
     * 错误摘要只保留单行安全片段：去掉凭证/签名参数与带签名查询串的链接，再截断到 240 个码点。
     */
    static String safeError(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String text = raw.replace('\r', ' ').replace('\n', ' ').replaceAll("\\s+", " ").trim();
        text = text.replaceAll("(?i)(authorization\\s*[=:]\\s*)(?:bearer|basic)?\\s*[^\\s&,;]+", "$1***");
        text = text.replaceAll("(?i)((?:token|secret|password|passwd|signature|access[_-]?key"
                + "|sig|x-oss-[a-z0-9-]+)\\s*[=:]\\s*)[^\\s&,;]+", "$1***");
        text = text.replaceAll("(?i)https?://\\S*[?&]\\S+", "[链接已移除]");
        text = text.replaceAll("(?i)https?://\\S*(?:signature|token|expires|ossaccesskeyid)\\S*", "[链接已移除]");
        return truncateCodePoints(text, ERROR_MAX_CODE_POINTS);
    }

    static String truncateCodePoints(String value, int maxCodePoints) {
        if (value == null) {
            return null;
        }
        if (value.codePointCount(0, value.length()) <= maxCodePoints) {
            return value;
        }
        int end = value.offsetByCodePoints(0, maxCodePoints);
        return value.substring(0, end);
    }
}