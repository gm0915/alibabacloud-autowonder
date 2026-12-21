package com.aliyun.autowonder.insights.workhours;

import com.aliyun.autowonder.audit.AuditLogRecord;
import com.aliyun.autowonder.audit.AuditLogService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.insights.delivery.DeliveryAnalyticsService;
import com.aliyun.autowonder.insights.delivery.MainlandWorkCalendar;
import com.aliyun.autowonder.insights.dto.InsightsWorkHoursVO;
import com.aliyun.autowonder.insights.participation.HumanAgentParticipationProperties;
import com.aliyun.autowonder.insights.participation.HumanAgentParticipationRefreshService;
import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.setting.SystemSettingService;
import com.aliyun.autowonder.setting.dto.UpdateSettingsRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class InsightsWorkHoursService {

    public static final String GROUP = "INSIGHTS_WORK_HOURS";
    public static final String KEY_START = "work_start";
    public static final String KEY_END = "work_end";
    public static final String KEY_TIMEZONE = "work_timezone";
    public static final String DEFAULT_TIMEZONE = "Asia/Shanghai";
    public static final Set<String> ALLOWED_TIMEZONES = Set.of(
            "Asia/Shanghai", "Asia/Tokyo", "Asia/Singapore", "UTC",
            "Europe/London", "America/New_York", "America/Los_Angeles");
    private static final Pattern HH_MM = Pattern.compile("^([01]\\d|2[0-3]):([0-5]\\d)$");

    private final SystemSettingService settingService;
    private final AuditLogService auditLogService;
    private final HumanAgentParticipationProperties properties;
    private final MainlandWorkCalendar calendar;
    private final ObjectProvider<HumanAgentParticipationRefreshService> refreshServiceProvider;
    private final ObjectProvider<DeliveryAnalyticsService> deliveryAnalyticsProvider;

    public InsightsWorkHoursService(SystemSettingService settingService,
                                    AuditLogService auditLogService,
                                    HumanAgentParticipationProperties properties,
                                    MainlandWorkCalendar calendar,
                                    ObjectProvider<HumanAgentParticipationRefreshService> refreshServiceProvider) {
        this(settingService, auditLogService, properties, calendar, refreshServiceProvider, null);
    }

    @Autowired
    public InsightsWorkHoursService(SystemSettingService settingService,
                                    AuditLogService auditLogService,
                                    HumanAgentParticipationProperties properties,
                                    MainlandWorkCalendar calendar,
                                    ObjectProvider<HumanAgentParticipationRefreshService> refreshServiceProvider,
                                    ObjectProvider<DeliveryAnalyticsService> deliveryAnalyticsProvider) {
        this.settingService = settingService;
        this.auditLogService = auditLogService;
        this.properties = properties;
        this.calendar = calendar;
        this.refreshServiceProvider = refreshServiceProvider;
        this.deliveryAnalyticsProvider = deliveryAnalyticsProvider;
    }

    public WorkHoursWindow windowFor(long tenantId) {
        WorkHoursSetting setting = readSetting(tenantId);
        return new WorkHoursWindow(setting.start(), setting.end(), effectiveZone(tenantId), calendar);
    }

    public InsightsWorkHoursVO getSummary(long tenantId) {
        WorkHoursSetting setting = readSetting(tenantId);
        ZoneId zone = effectiveZone(tenantId);
        return new InsightsWorkHoursVO(
                WorkHoursWindow.format(setting.start()),
                WorkHoursWindow.format(setting.end()),
                zone.getId(),
                calendar.calendarScope(LocalDate.now(zone)));
    }

    public InsightsWorkHoursVO updateWorkHours(long tenantId, String workStart, String workEnd,
                                               long userId, String triggerSource) {
        return updateWorkHours(tenantId, workStart, workEnd, userId, triggerSource, null);
    }

    public InsightsWorkHoursVO updateWorkHours(long tenantId, String workStart, String workEnd,
                                               long userId, String triggerSource, String timezone) {
        LocalTime start = parseRequired(workStart, KEY_START);
        LocalTime end = parseRequired(workEnd, KEY_END);
        if (!start.isBefore(end)) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "insights.work_hours_range_invalid",
                    new Object[0], "Work start time must be earlier than work end time");
        }
        String normalizedTimezone = null;
        if (timezone != null) {
            normalizedTimezone = timezone.trim();
            if (!ALLOWED_TIMEZONES.contains(normalizedTimezone)) {
                throw BizException.keyed(ErrorCode.PARAM_INVALID, "insights.work_hours_timezone_invalid",
                        new Object[]{timezone}, "Unsupported work hours timezone: " + timezone);
            }
        }
        WorkHoursSetting old = readSetting(tenantId);
        String oldTimezone = effectiveZone(tenantId).getId();
        String newStart = WorkHoursWindow.format(start);
        String newEnd = WorkHoursWindow.format(end);
        String newTimezone = normalizedTimezone == null ? oldTimezone : normalizedTimezone;
        UpdateSettingsRequest request = new UpdateSettingsRequest();
        UpdateSettingsRequest.SettingItem startItem = new UpdateSettingsRequest.SettingItem();
        startItem.setKey(KEY_START);
        startItem.setValueJson(newStart);
        startItem.setSecret(false);
        UpdateSettingsRequest.SettingItem endItem = new UpdateSettingsRequest.SettingItem();
        endItem.setKey(KEY_END);
        endItem.setValueJson(newEnd);
        endItem.setSecret(false);
        List<UpdateSettingsRequest.SettingItem> items = new ArrayList<>(List.of(startItem, endItem));
        if (normalizedTimezone != null) {
            UpdateSettingsRequest.SettingItem timezoneItem = new UpdateSettingsRequest.SettingItem();
            timezoneItem.setKey(KEY_TIMEZONE);
            timezoneItem.setValueJson(normalizedTimezone);
            timezoneItem.setSecret(false);
            items.add(timezoneItem);
        }
        request.setItems(items);
        settingService.updateGroup(GROUP, request, tenantId, userId);

        AuditLogRecord audit = new AuditLogRecord();
        audit.setTenantId(tenantId);
        audit.setActorId(userId);
        audit.setActorType("HUMAN");
        audit.setModule("INSIGHTS");
        audit.setAction("UPDATE_WORK_HOURS");
        audit.setTargetType("insights_work_hours");
        audit.setTargetId(tenantId);
        audit.setTriggerType("ACTIVE");
        audit.setTriggerSource(triggerSource);
        audit.setEventType("insights.work_hours.update");
        audit.detail("oldWorkStart", WorkHoursWindow.format(old.start()))
                .detail("oldWorkEnd", WorkHoursWindow.format(old.end()))
                .detail("oldWorkTimezone", oldTimezone)
                .detail("newWorkStart", newStart)
                .detail("newWorkEnd", newEnd)
                .detail("newWorkTimezone", newTimezone)
                .detail("timezone", newTimezone);
        auditLogService.record(audit);

        HumanAgentParticipationRefreshService refresh = refreshServiceProvider.getIfAvailable();
        if (refresh != null) {
            refresh.invalidateTenant(tenantId);
        }
        DeliveryAnalyticsService deliveryAnalytics = deliveryAnalyticsProvider == null
                ? null : deliveryAnalyticsProvider.getIfAvailable();
        if (deliveryAnalytics != null) {
            deliveryAnalytics.invalidate(tenantId);
        }
        return getSummary(tenantId);
    }

    private LocalTime parseRequired(String value, String field) {
        if (value == null || !HH_MM.matcher(value.trim()).matches()) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "insights.work_hours_invalid",
                    new Object[]{field}, "Invalid work hour format for " + field + ": " + value);
        }
        Matcher matcher = HH_MM.matcher(value.trim());
        matcher.matches();
        return LocalTime.of(Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)));
    }

    WorkHoursSetting readSetting(long tenantId) {
        LocalTime start = parseStored(settingService.getDecryptedValue(GROUP, KEY_START, tenantId),
                WorkHoursWindow.DEFAULT_START);
        LocalTime end = parseStored(settingService.getDecryptedValue(GROUP, KEY_END, tenantId),
                WorkHoursWindow.DEFAULT_END);
        if (!start.isBefore(end)) {
            return new WorkHoursSetting(WorkHoursWindow.DEFAULT_START, WorkHoursWindow.DEFAULT_END);
        }
        return new WorkHoursSetting(start, end);
    }

    private LocalTime parseStored(String raw, LocalTime fallback) {
        String text = unquote(raw);
        if (text == null || !HH_MM.matcher(text).matches()) {
            return fallback;
        }
        Matcher matcher = HH_MM.matcher(text);
        matcher.matches();
        return LocalTime.of(Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)));
    }

    private String unquote(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            try {
                return ((String) JSON.parse(trimmed)).trim();
            } catch (RuntimeException ignored) {
                return trimmed;
            }
        }
        return trimmed;
    }

    public ZoneId effectiveZone(long tenantId) {
        String stored = unquote(settingService.getDecryptedValue(GROUP, KEY_TIMEZONE, tenantId));
        if (stored != null && ALLOWED_TIMEZONES.contains(stored)) {
            return ZoneId.of(stored);
        }
        return serverZone();
    }

    private ZoneId serverZone() {
        String timezone = properties.getTimezone();
        if (timezone == null || timezone.isBlank()) {
            return ZoneId.of(DEFAULT_TIMEZONE);
        }
        try {
            return ZoneId.of(timezone.trim());
        } catch (DateTimeException ignored) {
            return ZoneId.of(DEFAULT_TIMEZONE);
        }
    }

    record WorkHoursSetting(LocalTime start, LocalTime end) {}
}
