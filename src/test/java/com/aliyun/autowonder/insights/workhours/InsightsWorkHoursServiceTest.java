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
import com.aliyun.autowonder.setting.SystemSettingService;
import com.aliyun.autowonder.setting.dto.UpdateSettingsRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

import java.time.LocalTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class InsightsWorkHoursServiceTest {

    private SystemSettingService settingService;
    private AuditLogService auditLogService;
    private HumanAgentParticipationProperties properties;
    private HumanAgentParticipationRefreshService refreshService;
    private InsightsWorkHoursService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        settingService = mock(SystemSettingService.class);
        auditLogService = mock(AuditLogService.class);
        properties = new HumanAgentParticipationProperties();
        refreshService = mock(HumanAgentParticipationRefreshService.class);
        ObjectProvider<HumanAgentParticipationRefreshService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(refreshService);
        service = new InsightsWorkHoursService(settingService, auditLogService, properties,
                new MainlandWorkCalendar(), provider);
    }

    @Test
    void defaultsTo09001800WhenSettingsAreMissing() {
        when(settingService.getDecryptedValue(InsightsWorkHoursService.GROUP,
                InsightsWorkHoursService.KEY_START, 7L)).thenReturn(null);
        when(settingService.getDecryptedValue(InsightsWorkHoursService.GROUP,
                InsightsWorkHoursService.KEY_END, 7L)).thenReturn(null);

        InsightsWorkHoursVO summary = service.getSummary(7L);

        assertEquals("09:00", summary.getWorkStart());
        assertEquals("18:00", summary.getWorkEnd());
        assertEquals("Asia/Shanghai", summary.getTimezone());
        assertEquals(MainlandWorkCalendar.SCOPE_CALENDAR_2026, summary.getCalendarScope());
        WorkHoursWindow window = service.windowFor(7L);
        assertEquals(LocalTime.of(9, 0), window.workStart());
        assertEquals(LocalTime.of(18, 0), window.workEnd());
    }

    @Test
    void parsesQuotedStoredValuesAndFallsBackOnInvalidOrReversedSettings() {
        when(settingService.getDecryptedValue(InsightsWorkHoursService.GROUP,
                InsightsWorkHoursService.KEY_START, 7L)).thenReturn("\"08:30\"");
        when(settingService.getDecryptedValue(InsightsWorkHoursService.GROUP,
                InsightsWorkHoursService.KEY_END, 7L)).thenReturn("\"17:30\"");
        assertEquals("08:30", service.getSummary(7L).getWorkStart());
        assertEquals("17:30", service.getSummary(7L).getWorkEnd());

        when(settingService.getDecryptedValue(InsightsWorkHoursService.GROUP,
                InsightsWorkHoursService.KEY_START, 8L)).thenReturn("19:00");
        when(settingService.getDecryptedValue(InsightsWorkHoursService.GROUP,
                InsightsWorkHoursService.KEY_END, 8L)).thenReturn("08:00");
        assertEquals("09:00", service.getSummary(8L).getWorkStart());
        assertEquals("18:00", service.getSummary(8L).getWorkEnd());

        when(settingService.getDecryptedValue(InsightsWorkHoursService.GROUP,
                InsightsWorkHoursService.KEY_START, 9L)).thenReturn("bad");
        when(settingService.getDecryptedValue(InsightsWorkHoursService.GROUP,
                InsightsWorkHoursService.KEY_END, 9L)).thenReturn(null);
        assertEquals("09:00", service.getSummary(9L).getWorkStart());
    }

    @Test
    void rejectsInvalidFormatAndReversedRangeWithoutWritingOrAuditing() {
        BizException format = assertThrows(BizException.class,
                () -> service.updateWorkHours(7L, "9:00", "18:00", 3L, "REST"));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), format.getCode());
        BizException range = assertThrows(BizException.class,
                () -> service.updateWorkHours(7L, "18:00", "18:00", 3L, "REST"));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), range.getCode());
        BizException missing = assertThrows(BizException.class,
                () -> service.updateWorkHours(7L, null, "18:00", 3L, "MCP"));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), missing.getCode());
        verifyNoInteractions(settingService, auditLogService, refreshService);
    }

    @Test
    void updatesSettingsAuditsOldNewAndInvalidatesTenantSnapshot() {
        when(settingService.getDecryptedValue(InsightsWorkHoursService.GROUP,
                InsightsWorkHoursService.KEY_START, 7L)).thenReturn("09:00", "08:30");
        when(settingService.getDecryptedValue(InsightsWorkHoursService.GROUP,
                InsightsWorkHoursService.KEY_END, 7L)).thenReturn("18:00", "17:30");

        InsightsWorkHoursVO result = service.updateWorkHours(7L, "08:30", "17:30", 3L, "REST");

        assertEquals("08:30", result.getWorkStart());
        assertEquals("17:30", result.getWorkEnd());
        ArgumentCaptor<UpdateSettingsRequest> request = ArgumentCaptor.forClass(UpdateSettingsRequest.class);
        verify(settingService).updateGroup(eq(InsightsWorkHoursService.GROUP), request.capture(), eq(7L), eq(3L));
        List<UpdateSettingsRequest.SettingItem> items = request.getValue().getItems();
        assertEquals(2, items.size());
        assertEquals("work_start", items.get(0).getKey());
        assertEquals("08:30", items.get(0).getValueJson());
        assertEquals("work_end", items.get(1).getKey());
        assertEquals("17:30", items.get(1).getValueJson());

        ArgumentCaptor<AuditLogRecord> audit = ArgumentCaptor.forClass(AuditLogRecord.class);
        verify(auditLogService).record(audit.capture());
        AuditLogRecord record = audit.getValue();
        assertEquals(7L, record.getTenantId());
        assertEquals("INSIGHTS", record.getModule());
        assertEquals("UPDATE_WORK_HOURS", record.getAction());
        assertEquals("REST", record.getTriggerSource());
        assertEquals("09:00", record.getDetail().get("oldWorkStart"));
        assertEquals("18:00", record.getDetail().get("oldWorkEnd"));
        assertEquals("08:30", record.getDetail().get("newWorkStart"));
        assertEquals("17:30", record.getDetail().get("newWorkEnd"));
        assertEquals("Asia/Shanghai", record.getDetail().get("timezone"));
        assertEquals("Asia/Shanghai", record.getDetail().get("oldWorkTimezone"));
        assertEquals("Asia/Shanghai", record.getDetail().get("newWorkTimezone"));
        verify(refreshService).invalidateTenant(7L);
    }

    @Test
    void updateWorksWhenRefreshServiceIsUnavailable() {
        @SuppressWarnings("unchecked")
        ObjectProvider<HumanAgentParticipationRefreshService> empty = mock(ObjectProvider.class);
        when(empty.getIfAvailable()).thenReturn(null);
        InsightsWorkHoursService noRefresh = new InsightsWorkHoursService(settingService, auditLogService,
                properties, new MainlandWorkCalendar(), empty);
        when(settingService.getDecryptedValue(InsightsWorkHoursService.GROUP,
                InsightsWorkHoursService.KEY_START, 7L)).thenReturn(null);
        when(settingService.getDecryptedValue(InsightsWorkHoursService.GROUP,
                InsightsWorkHoursService.KEY_END, 7L)).thenReturn(null);

        assertDoesNotThrow(() -> noRefresh.updateWorkHours(7L, "08:00", "16:00", 3L, "MCP"));
        verify(auditLogService).record(any(AuditLogRecord.class));
    }

    @Test
    void malformedQuotedSettingsFallBackToDefaults() {
        when(settingService.getDecryptedValue(InsightsWorkHoursService.GROUP,
                InsightsWorkHoursService.KEY_START, 7L)).thenReturn("\"\\x\"");
        when(settingService.getDecryptedValue(InsightsWorkHoursService.GROUP,
                InsightsWorkHoursService.KEY_END, 7L)).thenReturn("\"");
        assertEquals("09:00", service.getSummary(7L).getWorkStart());
        assertEquals("18:00", service.getSummary(7L).getWorkEnd());
        when(settingService.getDecryptedValue(InsightsWorkHoursService.GROUP,
                InsightsWorkHoursService.KEY_START, 8L)).thenReturn("\"09:00");
        when(settingService.getDecryptedValue(InsightsWorkHoursService.GROUP,
                InsightsWorkHoursService.KEY_END, 8L)).thenReturn("\"18:00\"");
        assertEquals("09:00", service.getSummary(8L).getWorkStart());
        assertEquals("18:00", service.getSummary(8L).getWorkEnd());
    }

    @Test
    void blankOrNullTimezoneFallsBackToShanghai() {
        when(settingService.getDecryptedValue(InsightsWorkHoursService.GROUP,
                InsightsWorkHoursService.KEY_START, 7L)).thenReturn(null);
        when(settingService.getDecryptedValue(InsightsWorkHoursService.GROUP,
                InsightsWorkHoursService.KEY_END, 7L)).thenReturn(null);
        properties.setTimezone("  ");
        assertEquals("Asia/Shanghai", service.getSummary(7L).getTimezone());
        properties.setTimezone(null);
        assertEquals("Asia/Shanghai", service.getSummary(7L).getTimezone());
    }

    @Test
    void effectiveZonePrefersStoredWhitelistThenServerConfigThenShanghai() {
        when(settingService.getDecryptedValue(InsightsWorkHoursService.GROUP,
                InsightsWorkHoursService.KEY_TIMEZONE, 7L)).thenReturn("\"Asia/Tokyo\"");
        assertEquals("Asia/Tokyo", service.effectiveZone(7L).getId());

        when(settingService.getDecryptedValue(InsightsWorkHoursService.GROUP,
                InsightsWorkHoursService.KEY_TIMEZONE, 8L)).thenReturn("Mars/Olympus");
        properties.setTimezone("Europe/London");
        assertEquals("Europe/London", service.effectiveZone(8L).getId());
        properties.setTimezone("Not/AZone");
        assertEquals("Asia/Shanghai", service.effectiveZone(8L).getId());
    }

    @Test
    void summaryAndWindowUseStoredWorkspaceTimezone() {
        when(settingService.getDecryptedValue(InsightsWorkHoursService.GROUP,
                InsightsWorkHoursService.KEY_START, 7L)).thenReturn(null);
        when(settingService.getDecryptedValue(InsightsWorkHoursService.GROUP,
                InsightsWorkHoursService.KEY_END, 7L)).thenReturn(null);
        when(settingService.getDecryptedValue(InsightsWorkHoursService.GROUP,
                InsightsWorkHoursService.KEY_TIMEZONE, 7L)).thenReturn("America/New_York");

        InsightsWorkHoursVO summary = service.getSummary(7L);
        assertEquals("America/New_York", summary.getTimezone());
        assertEquals("America/New_York", service.windowFor(7L).zone().getId());
    }

    @Test
    void updateWithTimezonePersistsWhitelistedValueAndAuditsOldNewTimezone() {
        when(settingService.getDecryptedValue(InsightsWorkHoursService.GROUP,
                InsightsWorkHoursService.KEY_START, 7L)).thenReturn("09:00", "08:30");
        when(settingService.getDecryptedValue(InsightsWorkHoursService.GROUP,
                InsightsWorkHoursService.KEY_END, 7L)).thenReturn("18:00", "17:30");
        when(settingService.getDecryptedValue(InsightsWorkHoursService.GROUP,
                InsightsWorkHoursService.KEY_TIMEZONE, 7L)).thenReturn(null, "Asia/Tokyo");

        InsightsWorkHoursVO result = service.updateWorkHours(7L, "08:30", "17:30", 3L, "REST", "Asia/Tokyo");

        assertEquals("Asia/Tokyo", result.getTimezone());
        ArgumentCaptor<UpdateSettingsRequest> request = ArgumentCaptor.forClass(UpdateSettingsRequest.class);
        verify(settingService).updateGroup(eq(InsightsWorkHoursService.GROUP), request.capture(), eq(7L), eq(3L));
        List<UpdateSettingsRequest.SettingItem> items = request.getValue().getItems();
        assertEquals(3, items.size());
        assertEquals("work_start", items.get(0).getKey());
        assertEquals("work_end", items.get(1).getKey());
        assertEquals("work_timezone", items.get(2).getKey());
        assertEquals("Asia/Tokyo", items.get(2).getValueJson());
        assertFalse(items.get(2).isSecret());

        ArgumentCaptor<AuditLogRecord> audit = ArgumentCaptor.forClass(AuditLogRecord.class);
        verify(auditLogService).record(audit.capture());
        AuditLogRecord record = audit.getValue();
        assertEquals("Asia/Shanghai", record.getDetail().get("oldWorkTimezone"));
        assertEquals("Asia/Tokyo", record.getDetail().get("newWorkTimezone"));
        assertEquals("Asia/Tokyo", record.getDetail().get("timezone"));
        verify(refreshService).invalidateTenant(7L);
    }

    @Test
    void updateKeepsExistingTimezoneWhenOmitted() {
        when(settingService.getDecryptedValue(InsightsWorkHoursService.GROUP,
                InsightsWorkHoursService.KEY_START, 7L)).thenReturn("09:00", "08:30");
        when(settingService.getDecryptedValue(InsightsWorkHoursService.GROUP,
                InsightsWorkHoursService.KEY_END, 7L)).thenReturn("18:00", "17:30");
        when(settingService.getDecryptedValue(InsightsWorkHoursService.GROUP,
                InsightsWorkHoursService.KEY_TIMEZONE, 7L)).thenReturn("UTC");

        InsightsWorkHoursVO result = service.updateWorkHours(7L, "08:30", "17:30", 3L, "MCP");

        assertEquals("UTC", result.getTimezone());
        ArgumentCaptor<UpdateSettingsRequest> request = ArgumentCaptor.forClass(UpdateSettingsRequest.class);
        verify(settingService).updateGroup(eq(InsightsWorkHoursService.GROUP), request.capture(), eq(7L), eq(3L));
        assertEquals(2, request.getValue().getItems().size());
        ArgumentCaptor<AuditLogRecord> audit = ArgumentCaptor.forClass(AuditLogRecord.class);
        verify(auditLogService).record(audit.capture());
        assertEquals("UTC", audit.getValue().getDetail().get("oldWorkTimezone"));
        assertEquals("UTC", audit.getValue().getDetail().get("newWorkTimezone"));
    }

    @Test
    void rejectsUnsupportedTimezoneWithoutWritingOrAuditing() {
        BizException unknown = assertThrows(BizException.class,
                () -> service.updateWorkHours(7L, "09:00", "18:00", 3L, "REST", "Mars/Olympus"));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), unknown.getCode());
        BizException blank = assertThrows(BizException.class,
                () -> service.updateWorkHours(7L, "09:00", "18:00", 3L, "MCP", "  "));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), blank.getCode());
        verifyNoInteractions(settingService, auditLogService, refreshService);
    }

    @Test
    @SuppressWarnings("unchecked")
    void invalidatesDeliveryAnalyticsCacheWhenWired() {
        DeliveryAnalyticsService delivery = mock(DeliveryAnalyticsService.class);
        ObjectProvider<DeliveryAnalyticsService> deliveryProvider = mock(ObjectProvider.class);
        when(deliveryProvider.getIfAvailable()).thenReturn(delivery);
        ObjectProvider<HumanAgentParticipationRefreshService> emptyRefresh = mock(ObjectProvider.class);
        when(emptyRefresh.getIfAvailable()).thenReturn(null);
        InsightsWorkHoursService wired = new InsightsWorkHoursService(settingService, auditLogService,
                properties, new MainlandWorkCalendar(), emptyRefresh, deliveryProvider);
        when(settingService.getDecryptedValue(InsightsWorkHoursService.GROUP,
                InsightsWorkHoursService.KEY_START, 7L)).thenReturn(null);
        when(settingService.getDecryptedValue(InsightsWorkHoursService.GROUP,
                InsightsWorkHoursService.KEY_END, 7L)).thenReturn(null);
        when(settingService.getDecryptedValue(InsightsWorkHoursService.GROUP,
                InsightsWorkHoursService.KEY_TIMEZONE, 7L)).thenReturn(null, "UTC");

        wired.updateWorkHours(7L, "08:00", "16:00", 3L, "REST", "UTC");

        verify(delivery).invalidate(7L);
        verify(auditLogService).record(any(AuditLogRecord.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void toleratesMissingDeliveryAnalyticsProvider() {
        ObjectProvider<DeliveryAnalyticsService> deliveryProvider = mock(ObjectProvider.class);
        when(deliveryProvider.getIfAvailable()).thenReturn(null);
        InsightsWorkHoursService wired = new InsightsWorkHoursService(settingService, auditLogService,
                properties, new MainlandWorkCalendar(), mock(ObjectProvider.class), deliveryProvider);
        when(settingService.getDecryptedValue(InsightsWorkHoursService.GROUP,
                InsightsWorkHoursService.KEY_START, 7L)).thenReturn(null);
        when(settingService.getDecryptedValue(InsightsWorkHoursService.GROUP,
                InsightsWorkHoursService.KEY_END, 7L)).thenReturn(null);
        when(settingService.getDecryptedValue(InsightsWorkHoursService.GROUP,
                InsightsWorkHoursService.KEY_TIMEZONE, 7L)).thenReturn(null);

        assertDoesNotThrow(() -> wired.updateWorkHours(7L, "08:00", "16:00", 3L, "REST", "UTC"));
        verify(auditLogService).record(any(AuditLogRecord.class));
    }
}
