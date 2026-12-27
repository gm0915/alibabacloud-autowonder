package com.aliyun.autowonder.dispatch.autopilot;

import com.aliyun.autowonder.access.RequireWorkspaceAccess;
import com.aliyun.autowonder.access.WorkspaceAccessLevel;
import com.aliyun.autowonder.context.AutoWonderContext;
import com.aliyun.autowonder.dispatch.autopilot.AutopilotModels.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.annotation.AnnotatedElementUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

class AutopilotControllerTest {

    private final AutopilotService service = mock(AutopilotService.class);
    private final AutopilotController controller = new AutopilotController(service);

    @BeforeEach
    void setUp() {
        AutoWonderContext context = AutoWonderContext.get();
        context.setCurrentWorkspaceId(10015L);
        context.setUserId(9001L);
        AutoWonderContext.setContext(context);
    }

    @AfterEach
    void tearDown() {
        AutoWonderContext.destroy();
    }

    @Test
    void exposesExplicitAccessActionsMatchingLocaleResources() {
        RequireWorkspaceAccess type = AnnotatedElementUtils.findMergedAnnotation(AutopilotController.class, RequireWorkspaceAccess.class);
        assertNotNull(type);
        assertEquals("查看自动调度", type.action());
        assertEquals("access.action.view_autopilot", type.actionKey());
        assertEquals(WorkspaceAccessLevel.READ_ONLY, type.value());

        RequireWorkspaceAccess config = AnnotatedElementUtils.findMergedAnnotation(
                java.util.Arrays.stream(AutopilotController.class.getDeclaredMethods())
                        .filter(m -> m.getName().equals("updateConfig")).findFirst().orElseThrow(),
                RequireWorkspaceAccess.class);
        assertNotNull(config);
        assertEquals("管理自动调度与人工拍板", config.action());
        assertEquals("access.action.manage_autopilot", config.actionKey());
        assertEquals(WorkspaceAccessLevel.READ_WRITE, config.value());
    }

    @Test
    void delegatesEveryEndpointToServiceWithRequestContext() {
        var updateConfig = new UpdateConfigRequest(true, "LIVE", 20, 3, 180, 3, true, 3,
                List.of(10032L), List.of(10032L), ScopeConfig.defaultScope());
        assertNotNull(controller.snapshot());
        assertNotNull(controller.updateConfig(updateConfig));
        var apply = new ApplyOptionRequest(9L, 2, "option", 0, null, 10064L);
        assertNotNull(controller.applyOption(40520L, apply));
        var resolved = new HumanResolvedRequest(9L, 2, 1);
        assertNotNull(controller.humanResolved(40520L, resolved));
        var custom = new CustomInstructRequest(10064L, "do it", 9L, 2, "PROGRESS", false);
        assertNotNull(controller.customInstruct(40520L, custom));
        assertNotNull(controller.startWorkitem(40520L, new StartWorkitemRequest(10064L, 2001L)));
        assertNotNull(controller.startWorkitem(40520L, null));
        assertNotNull(controller.prepareCard(40520L, true));
        assertNotNull(controller.recheckDecisions(10));
        assertNotNull(controller.setMute(40520L, new MuteRequest(true, "hold")));
        assertNotNull(controller.resetGuard(40520L));
        assertNotNull(controller.pinWorkitem(40520L, new PinRequest(true)));

        verify(service).getSnapshot(10015L, 9001L);
        verify(service).updateConfig(10015L, 9001L, updateConfig);
        verify(service).manualApply(10015L, 40520L, 9001L, apply);
        verify(service).markHumanResolved(10015L, 40520L, 9001L, resolved);
        verify(service).manualCustomInstruct(10015L, 40520L, 9001L, custom);
        verify(service).manualStart(10015L, 40520L, 9001L, new StartWorkitemRequest(10064L, 2001L));
        verify(service).manualPrepareCard(10015L, 40520L, 9001L, true);
        verify(service).recheckHumanDecisions(10015L, 9001L, 10);
        verify(service).setMute(10015L, 40520L, 9001L, new MuteRequest(true, "hold"));
        verify(service).resetGuard(10015L, 40520L, 9001L);
        verify(service).togglePin(10015L, 40520L, 9001L, true);
    }
}
