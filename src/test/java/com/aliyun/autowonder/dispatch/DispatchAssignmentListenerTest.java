package com.aliyun.autowonder.dispatch;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import com.aliyun.autowonder.workitem.AssignmentActor;
import static org.junit.jupiter.api.Assertions.*;

import static org.mockito.Mockito.*;

class DispatchAssignmentListenerTest {

    private DispatchService dispatchService;
    private DispatchAssignmentListener listener;

    @BeforeEach
    void setUp() {
        dispatchService = mock(DispatchService.class);
        listener = new DispatchAssignmentListener(dispatchService);
    }

    @Test
    void enqueuesAndRunsWhenStepAndAgentPresent() {
        DispatchDO d = new DispatchDO();
        d.setId(9001L);
        var actor = AssignmentActor.agent(12L, "Terraform PD");
        when(dispatchService.enqueueAssignment(7L, 100L, 5L, 42L, 8, 3L, actor)).thenReturn(d);

        listener.onWorkitemAssigned(new WorkitemAssignedEvent(7L, 100L, 5L, 42L, 8, 3L, actor));

        verify(dispatchService).enqueueAssignment(7L, 100L, 5L, 42L, 8, 3L, actor);
        verify(dispatchService).runPending(9001L);
    }

    @Test
    void skipsWhenStepIdNull() {
        listener.onWorkitemAssigned(new WorkitemAssignedEvent(7L, 100L, null, 42L, 8, 3L));
        verifyNoInteractions(dispatchService);
    }

    @Test
    void skipsWhenAgentIdNull() {
        listener.onWorkitemAssigned(new WorkitemAssignedEvent(7L, 100L, 5L, null, 8, 3L));
        verifyNoInteractions(dispatchService);
    }

    @Test
    void asynchronousApprovalRaceIsExpectedButOtherConflictsStillPropagate() {
        var linkService = mock(com.aliyun.autowonder.workitem.AssignDispatchLinkService.class);
        listener = new DispatchAssignmentListener(dispatchService, linkService);
        var event = new WorkitemAssignedEvent(7L, 100L, 5L, 42L, 8, 3L);
        var owned = com.aliyun.autowonder.common.error.BizException.keyed(
                com.aliyun.autowonder.common.error.ErrorCode.CONFLICT,
                "approval.error.execution_blocked.input_changed", new Object[0], "SPEC_CHANGED");
        when(dispatchService.enqueueAssignment(7L, 100L, 5L, 42L, 8, 3L, event.getActor())).thenThrow(owned);
        assertDoesNotThrow(() -> listener.onWorkitemAssigned(event));
        verify(dispatchService, never()).runPending(anyLong());
        verifyNoInteractions(linkService);
        var unrelated = new com.aliyun.autowonder.common.error.BizException(com.aliyun.autowonder.common.error.ErrorCode.CONFLICT);
        doThrow(unrelated).when(dispatchService).enqueueAssignment(7L, 100L, 5L, 42L, 8, 3L, event.getActor());
        assertSame(unrelated, assertThrows(com.aliyun.autowonder.common.error.BizException.class,
                () -> listener.onWorkitemAssigned(event)));
    }

    @Test
    void linksTheCreatedDispatchToTheAssignmentEvent() {
        com.aliyun.autowonder.workitem.AssignDispatchLinkService linkService =
                mock(com.aliyun.autowonder.workitem.AssignDispatchLinkService.class);
        listener = new DispatchAssignmentListener(dispatchService, linkService);
        DispatchDO d = new DispatchDO();
        d.setId(9001L);
        var actor = AssignmentActor.human(3L, null);
        when(dispatchService.enqueueAssignment(7L, 100L, 5L, 42L, 8, 3L, actor)).thenReturn(d);

        listener.onWorkitemAssigned(new WorkitemAssignedEvent(7L, 100L, 5L, 42L, 8, 3L, actor, 701L));

        var order = inOrder(dispatchService, linkService);
        order.verify(dispatchService).enqueueAssignment(7L, 100L, 5L, 42L, 8, 3L, actor);
        order.verify(linkService).link(7L, 100L, 701L, 9001L);
        order.verify(dispatchService).runPending(9001L);
    }

    @Test
    void fallsBackToTheLatestAssignmentWhenTheEventIdIsUnknown() {
        com.aliyun.autowonder.workitem.AssignDispatchLinkService linkService =
                mock(com.aliyun.autowonder.workitem.AssignDispatchLinkService.class);
        listener = new DispatchAssignmentListener(dispatchService, linkService);
        DispatchDO d = new DispatchDO();
        d.setId(9001L);
        var actor = AssignmentActor.human(3L, null);
        when(dispatchService.enqueueAssignment(7L, 100L, 5L, 42L, 8, 3L, actor)).thenReturn(d);

        listener.onWorkitemAssigned(new WorkitemAssignedEvent(7L, 100L, 5L, 42L, 8, 3L, actor));

        verify(linkService).linkLatest(7L, 100L, 42L, 9001L);
        verify(linkService, never()).link(anyLong(), anyLong(), any(), anyLong());
    }
}
