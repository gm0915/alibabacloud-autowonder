package com.aliyun.autowonder.workitem;

import com.aliyun.autowonder.dispatch.DispatchDO;
import com.aliyun.autowonder.dispatch.DispatchDao;
import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.json.JSONObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AssignDispatchLinkServiceTest {

    private WorkitemEventDao eventDao;
    private DispatchDao dispatchDao;
    private AssignDispatchLinkService service;

    @BeforeEach
    void setUp() {
        eventDao = mock(WorkitemEventDao.class);
        dispatchDao = mock(DispatchDao.class);
        service = new AssignDispatchLinkService(eventDao, dispatchDao);
    }

    @Test
    void recordsTheFormalDispatchOnTheAssignmentEvent() {
        when(eventDao.findById(7L, 11L)).thenReturn(assignmentEvent(7L, 100L,
                "{\"fromType\":\"HUMAN\",\"toType\":\"AGENT\"}"));
        when(dispatchDao.findById(9001L)).thenReturn(dispatch(9001L, 7L, 100L, null));

        service.link(7L, 100L, 11L, 9001L);

        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(eventDao).updateAssignDetailJson(org.mockito.ArgumentMatchers.eq(7L),
                org.mockito.ArgumentMatchers.eq(11L), detail.capture());
        JSONObject parsed = JSON.parseObject(detail.getValue());
        assertEquals(9001L, parsed.getLong("toDispatchId"));
        assertEquals("HUMAN", parsed.getString("fromType"));
        assertEquals("AGENT", parsed.getString("toType"));
    }

    @Test
    void rejectsDispatchesOutsideTheWorkitemTenantOrSource() {
        when(eventDao.findById(7L, 11L)).thenReturn(assignmentEvent(7L, 100L,
                "{\"fromType\":\"HUMAN\",\"toType\":\"AGENT\"}"));
        when(dispatchDao.findById(9001L)).thenReturn(dispatch(9001L, 7L, 101L, null));
        when(dispatchDao.findById(9002L)).thenReturn(dispatch(9002L, 8L, 100L, null));
        when(dispatchDao.findById(9003L)).thenReturn(dispatch(9003L, 7L, 100L, "SIDE_INTERACTION"));

        service.link(7L, 100L, 11L, 9001L);
        service.link(7L, 100L, 11L, 9002L);
        service.link(7L, 100L, 11L, 9003L);

        verify(eventDao, never()).updateAssignDetailJson(anyLong(), anyLong(), anyString());
    }

    @Test
    void leavesAnAlreadyLinkedOrUnknownEventUntouched() {
        when(eventDao.findById(7L, 12L)).thenReturn(assignmentEvent(7L, 100L,
                "{\"fromType\":\"HUMAN\",\"toType\":\"AGENT\",\"toDispatchId\":9001}"));
        when(dispatchDao.findById(9001L)).thenReturn(dispatch(9001L, 7L, 100L, null));

        service.link(7L, 100L, 12L, 9001L);
        service.link(7L, 100L, 13L, 9001L);

        verify(eventDao, never()).updateAssignDetailJson(anyLong(), anyLong(), anyString());
    }

    @Test
    void linksOnlyTheLatestAgentAssignmentWrittenBeforeTheDispatch() {
        DispatchDO dispatch = dispatch(9001L, 7L, 100L, null);
        dispatch.setGmtCreate(new java.util.Date(5_000L));
        when(dispatchDao.findById(9001L)).thenReturn(dispatch);
        when(eventDao.listAssignEventsByWorkitemIds(7L, java.util.List.of(100L))).thenReturn(java.util.List.of(
                agentAssignment(11L, "42", 1_000L, null),
                agentAssignment(12L, "42", 3_000L, null),
                agentAssignment(13L, "42", 6_000L, null),
                agentAssignment(14L, "43", 2_000L, null),
                agentAssignment(15L, "42", 2_000L,
                        "{\"fromType\":\"HUMAN\",\"toType\":\"AGENT\",\"toDispatchId\":777}")));

        service.linkLatest(7L, 100L, 42L, 9001L);
        service.linkLatest(7L, 100L, null, 9001L);
        service.linkLatest(7L, 100L, 42L, null);

        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(eventDao).updateAssignDetailJson(org.mockito.ArgumentMatchers.eq(7L),
                org.mockito.ArgumentMatchers.eq(12L), detail.capture());
        assertEquals(9001L, JSON.parseObject(detail.getValue()).getLong("toDispatchId"));
    }

    @Test
    void ignoresNullArgumentsMissingEventsAndUnreadableDetail() {
        when(eventDao.listAssignEventsByWorkitemIds(7L, java.util.List.of(100L))).thenReturn(null);
        service.linkLatest(7L, 100L, 42L, 9001L);

        DispatchDO dispatch = dispatch(9001L, 7L, 100L, null);
        dispatch.setGmtCreate(new java.util.Date(5_000L));
        when(dispatchDao.findById(9001L)).thenReturn(dispatch);
        WorkitemEventDO malformedDetail = agentAssignment(21L, "42", 1_000L, null);
        malformedDetail.setDetailJson("{oops");
        WorkitemEventDO nullTime = agentAssignment(22L, "42", 1_000L, null);
        nullTime.setGmtCreate(null);
        WorkitemEventDO wrongType = agentAssignment(23L, "42", 1_000L, null);
        wrongType.setEventType("STATUS_CHANGE");
        when(eventDao.listAssignEventsByWorkitemIds(7L, java.util.List.of(100L))).thenReturn(
                java.util.List.of(malformedDetail, nullTime, wrongType));

        service.linkLatest(7L, 100L, 42L, 9001L);
        service.link(0L, 0L, null, null);

        verify(eventDao, never()).updateAssignDetailJson(anyLong(), anyLong(), anyString());
    }

    @Test
    void swallowsLookupFailuresInsteadOfBreakingTheDispatch() {
        when(eventDao.findById(7L, 11L)).thenThrow(new IllegalStateException("db down"));

        service.link(7L, 100L, 11L, 9001L);

        verify(eventDao, never()).updateAssignDetailJson(anyLong(), anyLong(), anyString());
    }

    @Test
    void ignoresEventsOutsideTheWorkitemTenantOrType() {
        when(dispatchDao.findById(9001L)).thenReturn(dispatch(9001L, 7L, 100L, null));
        WorkitemEventDO otherTenant = assignmentEvent(8L, 100L, "{\"toType\":\"AGENT\"}");
        WorkitemEventDO otherWorkitem = assignmentEvent(7L, 101L, "{\"toType\":\"AGENT\"}");
        WorkitemEventDO otherType = assignmentEvent(7L, 100L, "{\"toType\":\"AGENT\"}");
        otherType.setEventType("STATUS_CHANGE");
        when(eventDao.findById(7L, 11L)).thenReturn(otherTenant);
        when(eventDao.findById(7L, 12L)).thenReturn(otherWorkitem);
        when(eventDao.findById(7L, 13L)).thenReturn(otherType);

        service.link(7L, 100L, 11L, 9001L);
        service.link(7L, 100L, 12L, 9001L);
        service.link(7L, 100L, 13L, 9001L);

        verify(eventDao, never()).updateAssignDetailJson(anyLong(), anyLong(), anyString());
    }

    @Test
    void skipsNullJsonDocumentsWhileScanningLatestAssignments() {
        DispatchDO dispatch = dispatch(9001L, 7L, 100L, null);
        dispatch.setGmtCreate(new java.util.Date(5_000L));
        when(dispatchDao.findById(9001L)).thenReturn(dispatch);
        WorkitemEventDO nullDocument = agentAssignment(31L, "42", 1_000L, "null");
        WorkitemEventDO blankDocument = agentAssignment(32L, "42", 2_000L, "   ");
        WorkitemEventDO valid = agentAssignment(33L, "42", 3_000L, null);
        when(eventDao.listAssignEventsByWorkitemIds(7L, java.util.List.of(100L))).thenReturn(
                java.util.List.of(nullDocument, blankDocument, valid));

        service.linkLatest(7L, 100L, 42L, 9001L);

        verify(eventDao).updateAssignDetailJson(org.mockito.ArgumentMatchers.eq(7L),
                org.mockito.ArgumentMatchers.eq(33L), anyString());
    }

    @Test
    void losesTheConditionalUpdateWithoutOverwritingTheWinner() {
        when(eventDao.findById(7L, 11L)).thenReturn(assignmentEvent(7L, 100L,
                "{\"fromType\":\"HUMAN\",\"toType\":\"AGENT\"}"));
        when(dispatchDao.findById(9002L)).thenReturn(dispatch(9002L, 7L, 100L, null));
        when(eventDao.updateAssignDetailJson(org.mockito.ArgumentMatchers.eq(7L),
                org.mockito.ArgumentMatchers.eq(11L), anyString())).thenReturn(0);

        service.link(7L, 100L, 11L, 9002L);

        verify(eventDao).updateAssignDetailJson(org.mockito.ArgumentMatchers.eq(7L),
                org.mockito.ArgumentMatchers.eq(11L), anyString());
    }

    @Test
    void twoDispatchesCompetingForOneAssignmentKeepOnlyTheFirstLink() {
        WorkitemEventDO unlinked = assignmentEvent(7L, 100L, "{\"fromType\":\"HUMAN\",\"toType\":\"AGENT\"}");
        WorkitemEventDO linked = assignmentEvent(7L, 100L,
                "{\"fromType\":\"HUMAN\",\"toType\":\"AGENT\",\"toDispatchId\":9001}");
        when(eventDao.findById(7L, 11L)).thenReturn(unlinked, linked);
        when(dispatchDao.findById(9001L)).thenReturn(dispatch(9001L, 7L, 100L, null));
        when(dispatchDao.findById(9002L)).thenReturn(dispatch(9002L, 7L, 100L, null));
        when(eventDao.updateAssignDetailJson(org.mockito.ArgumentMatchers.eq(7L),
                org.mockito.ArgumentMatchers.eq(11L), anyString())).thenReturn(1);

        service.link(7L, 100L, 11L, 9001L);
        service.link(7L, 100L, 11L, 9002L);

        org.mockito.ArgumentCaptor<String> detail = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(eventDao).updateAssignDetailJson(org.mockito.ArgumentMatchers.eq(7L),
                org.mockito.ArgumentMatchers.eq(11L), detail.capture());
        assertEquals(9001L, JSON.parseObject(detail.getValue()).getLong("toDispatchId"));
    }

    private WorkitemEventDO agentAssignment(long id, String agentId, long createMs, String detailJson) {
        WorkitemEventDO event = new WorkitemEventDO();
        event.setId(id);
        event.setTenantId(7L);
        event.setWorkitemId(100L);
        event.setEventType("ASSIGN");
        event.setToVal(agentId);
        event.setDetailJson(detailJson == null ? "{\"fromType\":\"HUMAN\",\"toType\":\"AGENT\"}" : detailJson);
        event.setGmtCreate(new java.util.Date(createMs));
        return event;
    }

    private WorkitemEventDO assignmentEvent(long tenantId, long workitemId, String detailJson) {
        WorkitemEventDO event = new WorkitemEventDO();
        event.setId(11L);
        event.setTenantId(tenantId);
        event.setWorkitemId(workitemId);
        event.setEventType("ASSIGN");
        event.setDetailJson(detailJson);
        return event;
    }

    private DispatchDO dispatch(long id, long tenantId, long workitemId, String resumeMode) {
        DispatchDO dispatch = new DispatchDO();
        dispatch.setId(id);
        dispatch.setTenantId(tenantId);
        dispatch.setWorkitemId(workitemId);
        dispatch.setResumeMode(resumeMode);
        return dispatch;
    }
}
