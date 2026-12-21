package com.aliyun.autowonder.approval;

import com.aliyun.autowonder.agent.ChiefOfStaffSetupService;
import com.aliyun.autowonder.agent.AgentDao;
import com.aliyun.autowonder.agent.AgentDO;
import com.aliyun.autowonder.common.error.BizException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ChiefReadinessServiceTest {

    private final ChiefOfStaffSetupService setup = mock(ChiefOfStaffSetupService.class);
    private final AgentDao agents = mock(AgentDao.class);
    private final ChiefReadinessService readiness = new ChiefReadinessService(setup, agents);

    @Test
    void reportsReadyChief() {
        AgentDO agent = new AgentDO();
        agent.setOnlineVersionId(30L);
        when(agents.findByIdForUpdate(1L, 3L)).thenReturn(agent);
        when(setup.inspect(1L)).thenReturn(new ChiefOfStaffSetupService.Status(3L, 4L, true, true, true, true, true,
                List.of(), "MANAGED", "runtime-1", null));

        ChiefReadinessService.Readiness result = readiness.inspect(1L);

        assertTrue(result.ready());
        assertEquals(3L, result.agentId());
        assertEquals(4L, result.executorId());
        assertEquals(30L, result.chiefAgentVersionId());
    }

    @Test
    void requireReadyRejectsMissingConfiguration() {
        when(setup.inspect(1L)).thenReturn(new ChiefOfStaffSetupService.Status(null, null, false, false, false, false,
                false, List.of("skill:1"), null, null, "CONFIGURATION_REQUIRED"));

        assertFalse(readiness.inspect(1L).ready());
        assertThrows(BizException.class, () -> readiness.requireReady(1L));
    }

    @Test
    void guardMapsDispatchDecisions() {
        ApprovalService approvals = mock(ApprovalService.class);
        ApprovalAdmissionGuard guard = new ApprovalAdmissionGuard(approvals);
        when(approvals.authorizeDispatch(1L, 100L, 900L))
                .thenReturn(new ApprovalService.DispatchDecision(false, "APPROVAL_MISSING"));
        when(approvals.authorizeDelivery(1L, 100L))
                .thenReturn(new ApprovalService.DispatchDecision(true, null));

        ApprovalAdmissionGuard.Decision dispatch = guard.authorizeDispatch(1L, 100L, 900L);
        assertFalse(dispatch.allowed());
        assertEquals("APPROVAL_MISSING", dispatch.reason());
        assertTrue(guard.authorizeDelivery(1L, 100L).allowed());
    }
}
