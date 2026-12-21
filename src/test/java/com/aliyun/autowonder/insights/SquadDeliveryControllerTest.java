package com.aliyun.autowonder.insights;

import com.aliyun.autowonder.common.web.GlobalExceptionHandler;
import com.aliyun.autowonder.context.AutoWonderContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SquadDeliveryControllerTest {
    private final SquadDeliveryService service = mock(SquadDeliveryService.class);
    private final MockMvc http = MockMvcBuilders
            .standaloneSetup(new SquadDeliveryController(service))
            .setControllerAdvice(new GlobalExceptionHandler()).build();

    @AfterEach
    void cleanup() {
        AutoWonderContext.destroy();
    }

    @Test
    void returnsSquadReportForCurrentWorkspaceAndIgnoresWorkType() throws Exception {
        AutoWonderContext.get().setCurrentWorkspaceId(7L);
        AutoWonderContext.get().setUserId(9L);
        var report = new SquadDeliveryService.Report("2026-01-01", "2026-01-07", "Asia/Shanghai",
                List.of(new SquadDeliveryService.Squad()));
        when(service.get(7L, "2026-01-01", "2026-01-07")).thenReturn(report);

        http.perform(get("/api/insights/squad-delivery")
                        .param("start_date", "2026-01-01").param("end_date", "2026-01-07").param("work_type", "BUG"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.timezone").value("Asia/Shanghai"));

        verify(service).get(7L, "2026-01-01", "2026-01-07");
    }

    @Test
    void reportsMissingWorkspaceMembershipAsForbiddenWithoutCallingService() throws Exception {
        http.perform(get("/api/insights/squad-delivery")
                        .param("start_date", "2026-01-01").param("end_date", "2026-01-07"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value("11001"));

        verifyNoInteractions(service);
    }
}
