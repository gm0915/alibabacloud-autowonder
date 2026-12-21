package com.aliyun.autowonder.workitem;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WorkitemControlEventWriterTest {

    private final WorkitemEventDao eventDao = mock(WorkitemEventDao.class);
    private final WorkitemControlEventWriter writer = new WorkitemControlEventWriter(eventDao);

    private static WorkitemEventDO row(long id, String detailJson) {
        WorkitemEventDO row = new WorkitemEventDO();
        row.setId(id);
        row.setEventType(WorkitemControlEventWriter.EXECUTION_CONTROL);
        row.setDetailJson(detailJson);
        return row;
    }

    private static String receipt(Long requestEventId, Long dispatchId) {
        return new WorkitemControlEventWriter.ExecutionControlEvent()
                .setAction("STOP").setPhase("STOPPED")
                .setDispatchId(dispatchId).setRequestEventId(requestEventId)
                .setStopPending(true)
                .toDetailJson().toJSONString();
    }

    @Test
    void emptyControlHistoryYieldsNoOutcome() {
        when(eventDao.listExecutionControls(1L, 10L)).thenReturn(List.of());

        assertTrue(writer.latestOutcomes(1L, 10L).isEmpty());
    }

    @Test
    void validReceiptIsKeyedByDispatchAndRequest() {
        when(eventDao.listExecutionControls(1L, 10L)).thenReturn(List.of(row(9L, receipt(5L, 100L))));

        var outcome = writer.latestOutcomes(1L, 10L)
                .get(new WorkitemControlEventWriter.ControlRequest(100L, 5L));

        assertNotNull(outcome);
        assertEquals(9L, outcome.eventId());
        assertEquals(5L, outcome.requestEventId());
        assertEquals(100L, outcome.dispatchId());
        assertEquals("STOP", outcome.action());
        assertEquals("STOPPED", outcome.phase());
        assertEquals(Boolean.TRUE, outcome.stopPending());
    }

    @Test
    void rowsWithoutDetailRequestOrDispatchAreNotOutcomes() {
        when(eventDao.listExecutionControls(1L, 10L)).thenReturn(List.of(
                row(1L, null),
                row(2L, receipt(null, 100L)),
                row(3L, receipt(5L, null)),
                row(4L, receipt(0L, 100L)),
                row(6L, receipt(5L, 0L))));

        assertTrue(writer.latestOutcomes(1L, 10L).isEmpty());
    }

    @Test
    void receiptAtOrBeforeTheRequestIsNotAnOutcome() {
        when(eventDao.listExecutionControls(1L, 10L)).thenReturn(List.of(row(5L, receipt(5L, 100L))));

        assertTrue(writer.latestOutcomes(1L, 10L).isEmpty());
    }

    @Test
    void laterReceiptOverwritesTheSameRequestAndOtherDispatchesStaySeparate() {
        when(eventDao.listExecutionControls(1L, 10L)).thenReturn(List.of(
                row(9L, receipt(5L, 100L)),
                row(12L, receipt(5L, 100L)),
                row(13L, receipt(6L, 200L))));

        var outcomes = writer.latestOutcomes(1L, 10L);

        assertEquals(2, outcomes.size());
        assertEquals(12L, outcomes.get(new WorkitemControlEventWriter.ControlRequest(100L, 5L)).eventId());
        assertEquals(13L, outcomes.get(new WorkitemControlEventWriter.ControlRequest(200L, 6L)).eventId());
        assertNull(outcomes.get(new WorkitemControlEventWriter.ControlRequest(100L, 6L)));
    }
}
