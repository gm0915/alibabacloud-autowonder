package com.aliyun.autowonder.insights.workhours;

import com.aliyun.autowonder.audit.AuditLogRecord;
import com.aliyun.autowonder.audit.AuditLogService;
import com.aliyun.autowonder.context.AutoWonderContext;
import com.aliyun.autowonder.insights.InsightsController;
import com.aliyun.autowonder.insights.InsightsService;
import com.aliyun.autowonder.insights.delivery.MainlandWorkCalendar;
import com.aliyun.autowonder.insights.dto.InsightsWorkHoursVO;
import com.aliyun.autowonder.insights.participation.HumanAgentParticipationProperties;
import com.aliyun.autowonder.insights.participation.HumanAgentParticipationRefreshService;
import com.aliyun.autowonder.common.web.GlobalExceptionHandler;
import com.aliyun.autowonder.setting.SystemSettingController;
import com.aliyun.autowonder.setting.SystemSettingService;
import com.aliyun.autowonder.setting.dto.UpdateSettingsRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class InsightsWorkHoursControllerTest {

    @AfterEach
    void cleanup() {
        AutoWonderContext.destroy();
    }

    @Test
    void insightsReadOnlyEndpointReturnsEffectiveWorkHoursForCurrentWorkspace() throws Exception {
        InsightsService insightsService = mock(InsightsService.class);
        InsightsWorkHoursService workHoursService = mock(InsightsWorkHoursService.class);
        when(workHoursService.getSummary(9L)).thenReturn(
                new InsightsWorkHoursVO("09:00", "18:00", "Asia/Shanghai", "CALENDAR_2026"));
        MockMvc http = MockMvcBuilders.standaloneSetup(new InsightsController(insightsService, workHoursService))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        AutoWonderContext.get().setCurrentWorkspaceId(9L);
        AutoWonderContext.get().setUserId(3L);

        http.perform(get("/api/insights/work-hours"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.workStart").value("09:00"))
                .andExpect(jsonPath("$.data.workEnd").value("18:00"))
                .andExpect(jsonPath("$.data.timezone").value("Asia/Shanghai"))
                .andExpect(jsonPath("$.data.calendarScope").value("CALENDAR_2026"));
    }

    @Test
    void settingsPutRoutesWorkHoursToValidatedService() throws Exception {
        SystemSettingService settingService = mock(SystemSettingService.class);
        InsightsWorkHoursService workHoursService = mock(InsightsWorkHoursService.class);
        MockMvc http = MockMvcBuilders.standaloneSetup(new SystemSettingController(settingService, workHoursService))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        AutoWonderContext.get().setCurrentWorkspaceId(9L);
        AutoWonderContext.get().setUserId(3L);
        String body = "{\"items\":[{\"key\":\"work_start\",\"valueJson\":\"08:30\",\"secret\":false},"
                + "{\"key\":\"work_end\",\"valueJson\":\"17:30\",\"secret\":false}]}";

        http.perform(put("/api/settings/INSIGHTS_WORK_HOURS").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        verify(workHoursService).updateWorkHours(9L, "08:30", "17:30", 3L, "REST", null);
        verify(settingService, never()).updateGroup(anyString(), any(), anyLong(), anyLong());
    }

    @Test
    void settingsPutRejectsUnknownWorkHoursKeys() throws Exception {
        SystemSettingService settingService = mock(SystemSettingService.class);
        InsightsWorkHoursService workHoursService = mock(InsightsWorkHoursService.class);
        MockMvc http = MockMvcBuilders.standaloneSetup(new SystemSettingController(settingService, workHoursService))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        AutoWonderContext.get().setCurrentWorkspaceId(9L);
        AutoWonderContext.get().setUserId(3L);
        String body = "{\"items\":[{\"key\":\"other\",\"valueJson\":\"x\",\"secret\":false}]}";

        http.perform(put("/api/settings/INSIGHTS_WORK_HOURS").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value("10001"));
        verifyNoInteractions(workHoursService);
    }

    @Test
    void settingsPutKeepsDelegatingOtherGroupsToSettingService() throws Exception {
        SystemSettingService settingService = mock(SystemSettingService.class);
        InsightsWorkHoursService workHoursService = mock(InsightsWorkHoursService.class);
        MockMvc http = MockMvcBuilders.standaloneSetup(new SystemSettingController(settingService, workHoursService))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        AutoWonderContext.get().setCurrentWorkspaceId(9L);
        AutoWonderContext.get().setUserId(3L);
        String body = "{\"items\":[{\"key\":\"default_model\",\"valueJson\":\"m\",\"secret\":false}]}";

        http.perform(put("/api/settings/SYSTEM").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
        verify(settingService).updateGroup(eq("SYSTEM"), any(UpdateSettingsRequest.class), eq(9L), eq(3L));
        verifyNoInteractions(workHoursService);
    }


    @Test
    void insightsWorkHoursEndpointFailsClosedWhenServiceMissing() throws Exception {
        MockMvc http = MockMvcBuilders.standaloneSetup(new InsightsController(mock(InsightsService.class)))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        AutoWonderContext.get().setCurrentWorkspaceId(9L);
        http.perform(get("/api/insights/work-hours"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value("10000"));
    }

    @Test
    void settingsPutAcceptsEmptyWorkHoursBodyAndDelegatesValidation() throws Exception {
        SystemSettingService settingService = mock(SystemSettingService.class);
        InsightsWorkHoursService workHoursService = mock(InsightsWorkHoursService.class);
        MockMvc http = MockMvcBuilders.standaloneSetup(new SystemSettingController(settingService, workHoursService))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        AutoWonderContext.get().setCurrentWorkspaceId(9L);
        AutoWonderContext.get().setUserId(3L);
        http.perform(put("/api/settings/INSIGHTS_WORK_HOURS").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":null}"))
                .andExpect(status().isOk());
        verify(workHoursService).updateWorkHours(eq(9L), isNull(), isNull(), eq(3L), eq("REST"), isNull());
    }

    @Test
    void settingsPutRejectsNullWorkHoursItemAsParameterError() throws Exception {
        SystemSettingService settingService = mock(SystemSettingService.class);
        InsightsWorkHoursService workHoursService = mock(InsightsWorkHoursService.class);
        MockMvc http = MockMvcBuilders.standaloneSetup(new SystemSettingController(settingService, workHoursService))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        AutoWonderContext.get().setCurrentWorkspaceId(9L);
        AutoWonderContext.get().setUserId(3L);
        http.perform(put("/api/settings/INSIGHTS_WORK_HOURS").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":[null]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value("10001"));
        verifyNoInteractions(workHoursService);
    }

    @Test
    @SuppressWarnings("unchecked")
    void settingsPutAcceptsE2eRawHhMmPayloadAndPreservesAuditAndInvalidationContract() throws Exception {
        SystemSettingService settingService = mock(SystemSettingService.class);
        AuditLogService auditLogService = mock(AuditLogService.class);
        HumanAgentParticipationRefreshService refreshService = mock(HumanAgentParticipationRefreshService.class);
        ObjectProvider<HumanAgentParticipationRefreshService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(refreshService);
        when(settingService.getDecryptedValue(InsightsWorkHoursService.GROUP,
                InsightsWorkHoursService.KEY_START, 9L)).thenReturn("09:00", "10:00");
        when(settingService.getDecryptedValue(InsightsWorkHoursService.GROUP,
                InsightsWorkHoursService.KEY_END, 9L)).thenReturn("18:00", "16:00");
        InsightsWorkHoursService workHoursService = new InsightsWorkHoursService(settingService, auditLogService,
                new HumanAgentParticipationProperties(), new MainlandWorkCalendar(), provider);
        MockMvc http = MockMvcBuilders.standaloneSetup(new SystemSettingController(settingService, workHoursService))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        AutoWonderContext.get().setCurrentWorkspaceId(9L);
        AutoWonderContext.get().setUserId(3L);
        String body = "{\"items\":[{\"key\":\"work_start\",\"valueJson\":\"10:00\",\"secret\":false},"
                + "{\"key\":\"work_end\",\"valueJson\":\"16:00\",\"secret\":false}]}";

        http.perform(put("/api/settings/INSIGHTS_WORK_HOURS").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        ArgumentCaptor<UpdateSettingsRequest> request = ArgumentCaptor.forClass(UpdateSettingsRequest.class);
        verify(settingService).updateGroup(eq(InsightsWorkHoursService.GROUP), request.capture(), eq(9L), eq(3L));
        assertEquals("work_start", request.getValue().getItems().get(0).getKey());
        assertEquals("10:00", request.getValue().getItems().get(0).getValueJson());
        assertEquals("work_end", request.getValue().getItems().get(1).getKey());
        assertEquals("16:00", request.getValue().getItems().get(1).getValueJson());
        ArgumentCaptor<AuditLogRecord> audit = ArgumentCaptor.forClass(AuditLogRecord.class);
        verify(auditLogService).record(audit.capture());
        assertEquals("09:00", audit.getValue().getDetail().get("oldWorkStart"));
        assertEquals("18:00", audit.getValue().getDetail().get("oldWorkEnd"));
        assertEquals("10:00", audit.getValue().getDetail().get("newWorkStart"));
        assertEquals("16:00", audit.getValue().getDetail().get("newWorkEnd"));
        verify(refreshService).invalidateTenant(9L);
    }

    @Test
    void settingsPutAcceptsTimezoneKeyAndDelegatesTrimmedServiceContract() throws Exception {
        SystemSettingService settingService = mock(SystemSettingService.class);
        InsightsWorkHoursService workHoursService = mock(InsightsWorkHoursService.class);
        MockMvc http = MockMvcBuilders.standaloneSetup(new SystemSettingController(settingService, workHoursService))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        AutoWonderContext.get().setCurrentWorkspaceId(9L);
        AutoWonderContext.get().setUserId(3L);
        String body = "{\"items\":[{\"key\":\"work_start\",\"valueJson\":\"08:30\",\"secret\":false},"
                + "{\"key\":\"work_end\",\"valueJson\":\"17:30\",\"secret\":false},"
                + "{\"key\":\"work_timezone\",\"valueJson\":\"Asia/Tokyo\",\"secret\":false}]}";

        http.perform(put("/api/settings/INSIGHTS_WORK_HOURS").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        verify(workHoursService).updateWorkHours(9L, "08:30", "17:30", 3L, "REST", "Asia/Tokyo");
        verifyNoInteractions(settingService);
    }
}
