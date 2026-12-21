package com.aliyun.autowonder.mcp;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.dispatch.DispatchDO;
import com.aliyun.autowonder.dispatch.DispatchDao;
import com.aliyun.autowonder.workitem.DeliveryRestartStore;
import com.aliyun.autowonder.workitem.WorkitemDO;
import com.aliyun.autowonder.workitem.WorkitemDao;
import com.aliyun.autowonder.workitem.WorkitemService;
import com.aliyun.autowonder.workitem.dto.WorkitemVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.util.Date;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WorkitemStartServiceTest {
    final WorkitemDao items = mock(WorkitemDao.class);
    final DispatchDao dispatches = mock(DispatchDao.class);
    final WorkitemService workitems = mock(WorkitemService.class);
    final DeliveryRestartStore delivery = mock(DeliveryRestartStore.class);
    final WorkitemStartService service = new WorkitemStartService(items, dispatches, workitems, delivery);
    WorkitemDO item;
    WorkitemVO detail;

    @BeforeEach void fixture() {
        item = new WorkitemDO(); item.setId(2L); item.setTenantId(1L); item.setAssigneeType("HUMAN");
        detail = new WorkitemVO(); detail.setId(2L); detail.setStatusCategory("NEW");
        when(items.findByIdForUpdate(2L, 1L)).thenReturn(item);
        when(workitems.get(2L)).thenReturn(detail);
    }

    @Test void serializesFirstStartAndRepeatedCallsDoNotBecomeRestarts() {
        when(workitems.assign(2L, "AGENT", 4L, null, 3L, 1L, 7L)).thenAnswer(invocation -> {
            item.setSdlcId(5L); item.setCurrentStepId(6L); return detail;
        });
        assertTrue(service.start(1, 2, 3, 4, 7).started());
        var repeat = service.start(1, 2, 3, 4, 7);
        assertFalse(repeat.started()); assertEquals("ALREADY_STARTED", repeat.reason());
        var order = inOrder(items, workitems);
        order.verify(items).findByIdForUpdate(2L, 1L);
        order.verify(workitems).get(2L);
        order.verify(workitems).assign(2L, "AGENT", 4L, null, 3L, 1L, 7L);
        verify(workitems, times(1)).assign(2L, "AGENT", 4L, null, 3L, 1L, 7L);
    }

    @Test void doesNotReassignExistingScheduledOrPreviouslyExecutedWorkitems() {
        item.setScheduledStartAt(new Date());
        assertEquals("ALREADY_SCHEDULED", service.start(1, 2, 3, 4, 7).reason());
        item.setScheduledStartAt(null);
        when(dispatches.listByWorkitem(1L, 2L)).thenReturn(List.of(new DispatchDO()));
        assertEquals("ALREADY_STARTED", service.start(1, 2, 3, 4, 7).reason());
        when(dispatches.listByWorkitem(1L, 2L)).thenReturn(List.of());
        item.setAssigneeType("AGENT"); item.setAssigneeRef(8L);
        assertEquals("ALREADY_ASSIGNED", service.start(1, 2, 3, 4, 7).reason());
        verify(workitems, never()).assign(anyLong(), anyString(), any(), any(), any(), anyLong(), anyLong());
    }

    @Test void startsPreparedApprovedConfigurationUsingItsFrozenWorkflow() {
        item.setAssigneeType("AGENT"); item.setAssigneeRef(4L); item.setSdlcId(5L);
        when(dispatches.listByWorkitem(1L, 2L)).thenReturn(List.of());
        when(workitems.assign(2L, "AGENT", 4L, 5L, 3L, 1L, 7L)).thenReturn(detail);

        assertTrue(service.start(1, 2, 3, 4, 7).started());
        verify(workitems).assign(2L, "AGENT", 4L, 5L, 3L, 1L, 7L);
    }

    @Test void preparedConfigurationCannotBeUsedToChangeTheSelectedWorker() {
        item.setAssigneeType("AGENT"); item.setAssigneeRef(8L); item.setSdlcId(5L);
        when(dispatches.listByWorkitem(1L, 2L)).thenReturn(List.of());

        assertEquals("ALREADY_ASSIGNED", service.start(1, 2, 3, 4, 7).reason());
        verify(workitems, never()).assign(anyLong(), anyString(), any(), any(), any(), anyLong(), anyLong());
    }

    @Test void approvalRejectionForPreparedConfigurationIsReturnedWithoutClaimingAStart() {
        item.setAssigneeType("AGENT"); item.setAssigneeRef(4L); item.setSdlcId(5L);
        var denied = BizException.keyed(com.aliyun.autowonder.common.error.ErrorCode.CONFLICT,
                "approval.error.execution_blocked", new Object[]{"APPROVAL_MISSING"}, "approval missing");
        when(workitems.assign(2L, "AGENT", 4L, 5L, 3L, 1L, 7L)).thenThrow(denied);

        assertSame(denied, assertThrows(BizException.class, () -> service.start(1, 2, 3, 4, 7)));
    }

    @Test void rejectsTerminalClosedOrForeignWorkitemsWithoutMutation() {
        for (String category : List.of("DONE", "CANCELED")) {
            detail.setStatusCategory(category);
            assertThrows(BizException.class, () -> service.start(1, 2, 3, 4, 7));
        }
        detail.setStatusCategory("NEW");
        when(delivery.closed(1, 2)).thenReturn(true);
        assertThrows(BizException.class, () -> service.start(1, 2, 3, 4, 7));
        item.setTenantId(9L);
        assertThrows(BizException.class, () -> service.start(1, 2, 3, 4, 7));
        assertThrows(BizException.class, () -> service.start(1, 2, 3, 0, 7));
        verify(workitems, never()).assign(anyLong(), anyString(), any(), any(), any(), anyLong(), anyLong());
    }

    @Test void preservesPageAssignmentValidationFailure() {
        var denied = new BizException(com.aliyun.autowonder.common.error.ErrorCode.SQUAD_NOT_FOUND);
        when(workitems.assign(2L, "AGENT", 4L, null, 3L, 1L, 7L)).thenThrow(denied);
        assertSame(denied, assertThrows(BizException.class, () -> service.start(1, 2, 3, 4, 7)));
    }
}
