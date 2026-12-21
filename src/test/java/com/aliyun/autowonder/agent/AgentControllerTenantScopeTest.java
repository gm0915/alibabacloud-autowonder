package com.aliyun.autowonder.agent;

import com.aliyun.autowonder.common.result.PageResult;
import com.aliyun.autowonder.context.AutoWonderContext;
import com.aliyun.autowonder.squad.SquadService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.mockito.Mockito.*;

class AgentControllerTenantScopeTest {

    @AfterEach
    void tearDown() {
        AutoWonderContext.destroy();
    }

    @Test
    void listVersionsPassesCurrentWorkspaceToService() {
        AgentService agentService = mock(AgentService.class);
        AgentController controller = new AgentController(agentService, mock(SquadService.class));
        AutoWonderContext.get().setCurrentWorkspaceId(100L);
        when(agentService.listVersionsPage(10L, 100L, 1, 10))
                .thenReturn(new PageResult<>(List.of(), 0, 1, 10));

        controller.listVersions(10L, 1, 10);

        verify(agentService).listVersionsPage(10L, 100L, 1, 10);
        verifyNoMoreInteractions(agentService);
    }
}
