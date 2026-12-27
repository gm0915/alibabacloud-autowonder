package com.aliyun.autowonder.insights.delivery;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static com.aliyun.autowonder.insights.delivery.DeliveryAnalyticsData.*;
import static org.junit.jupiter.api.Assertions.*;

class DeliveryThroughputTest {
    private final LocalDateTime monday = LocalDateTime.parse("2026-11-02T00:00:00");
    private final List<Event> events = new ArrayList<>();
    private final List<Dispatch> dispatches = new ArrayList<>();

    private void event(long item, int hour, String type, String to, String source) {
        events.add(new Event(events.size()+1, item, type, "COMMENT".equals(type) ? "HUMAN" : "SYSTEM",
            "IN_PROGRESS", to, source, monday.plusHours(hour)));
    }

    private void dispatch(long item, int hour, String status) {
        dispatches.add(new Dispatch(dispatches.size()+1, item, monday.plusHours(hour), status));
    }

    private void close(long item, int hour, String source) {
        event(item, hour, "STATUS_CHANGE", "DONE", source);
    }

    private DeliveryAnalyticsReport report() {
        var data = new DeliveryAnalyticsData(events, dispatches, List.of(), List.of(),
            List.of(new Entry(1, monday.minusHours(1))), List.of());
        return new DeliveryAnalyticsCalculator(new MainlandWorkCalendar()).calculate(data, monday.plusDays(10), 30);
    }

    @Test void participationUsesThroughputWhileDurationStillSeesEveryRoundWithAStart() {
        event(1, -1000, "AONE_IMPORT", null, null); // imported before the display period
        event(2, -1000, "EXTERNAL_IMPORT", null, null);
        event(3, -1000, "CREATE", null, null);
        for (int item = 1; item <= 3; item++) {
            close(item, 1, "EXTERNAL_STATUS");
            event(item, 2, "STATUS_CHANGE", "IN_PROGRESS", null);
            close(item, 3, "HUMAN");
        }
        var summary = report().summary();
        assertEquals(4, summary.delivered());
        assertEquals(4, summary.humanStartedDeliveries());
        assertEquals(3, summary.durationSamples());
        assertEquals(0, summary.autonomous());
        assertEquals(1, summary.resolutionSolved());
    }

    @Test void importedItemsKeepCommentBasedAutonomyEvenWithTwoHandoffs() {
        for (int item = 1; item <= 2; item++) {
            event(item, -1000, item == 1 ? "EXTERNAL_IMPORT" : "AONE_IMPORT", null, null);
            dispatch(item, 1, "SUCCEEDED");
            event(item, 2, "COMMENT", null, null);
            close(item, 3, "HUMAN");
            event(item, 168, "STATUS_CHANGE", "IN_PROGRESS", null);
            dispatch(item, 169, "SUCCEEDED");
            for (int hour : List.of(170, 172)) {
                events.add(new Event(events.size()+1, item, "ASSIGN", "AGENT", "AGENT", "HUMAN",
                    null, monday.plusHours(hour)));
            }
            close(item, 173, "HUMAN");
        }
        var result = report();
        var weeks = result.weeks().stream().map(w -> w.metrics()).filter(m -> m.delivered()>0).toList();
        assertEquals(2, weeks.getFirst().humanTotal());
        assertEquals(0, weeks.getFirst().autonomous());
        assertEquals(2, weeks.getLast().autonomous());
        assertEquals(2, result.summary().autonomousRequirements());
    }

    @Test void deduplicatesOnlyEligibleRoundsPerShanghaiWeekAndResetsAfterEachClose() {
        event(1, -900, "AONE_IMPORT", null, null);
        dispatch(1, -2, "SUCCEEDED");
        close(1, -1, "MIGRATION");
        close(1, 0, "HUMAN");
        event(1, 1, "STATUS_CHANGE", "IN_PROGRESS", null);
        dispatch(1, 2, "SUCCEEDED");
        close(1, 3, "HUMAN");
        event(1, 4, "STATUS_CHANGE", "IN_PROGRESS", null);
        close(1, 168, "HUMAN"); // cannot reuse the prior week's successful execution
        assertEquals(1, report().summary().delivered());
        dispatch(1, 169, "FAILED");
        close(1, 170, "HUMAN");
        assertEquals(1, report().summary().delivered());
        dispatch(1, 171, "SUCCEEDED");
        close(1, 172, "EXTERNAL_STATUS");
        var report = report();
        assertEquals(2, report.summary().delivered());
        assertEquals(List.of(1L, 1L), report.weeks().stream().map(w -> w.metrics().delivered())
            .filter(n -> n > 0).toList());
        assertEquals(2, report.summary().autonomous());
        assertEquals(1, report.summary().autonomousRequirements());
        assertEquals(2, report.summary().humanStartedDeliveries());
    }

    @Test void sumsOnlyEligibleParticipationAcrossSameWeekReopensAndResetsNextWeek() {
        event(1, -900, "AONE_IMPORT", null, null);
        event(1, -2, "COMMENT", null, null);
        close(1, 0, "HUMAN"); // no formal dispatch
        dispatch(1, 1, "SUCCEEDED");
        event(1, 2, "COMMENT", null, null);
        close(1, 3, "HUMAN");
        dispatch(1, 4, "SUCCEEDED");
        close(1, 5, "HUMAN");
        dispatch(1, 169, "SUCCEEDED");
        close(1, 170, "HUMAN");
        var report = report();
        assertEquals(2, report.summary().delivered());
        assertEquals(1, report.summary().humanTotal());
        assertEquals(.5, report.summary().human());
        assertEquals(1, report.summary().autonomous());
        var weeks = report.weeks().stream().map(w -> w.metrics()).filter(m -> m.delivered()>0).toList();
        assertEquals(1, weeks.getFirst().human());
        assertEquals(0, weeks.getFirst().autonomous());
        assertEquals(1, weeks.getLast().autonomous());
        assertEquals(0, weeks.getLast().human());
        assertTrue(report.weeks().stream().allMatch(w -> w.metrics().delivered()==w.metrics().humanStartedDeliveries()));
    }

    @Test void excludesBackfillsCancellationsAndRestorationsButAllowsActualNewWork() {
        for (long item = 1; item <= 6; item++) event(item, -900, "AONE_IMPORT", null, null);
        event(1, -2, "EXTERNAL_STATUS_MAPPING_MISSING", "DONE", null);
        dispatch(1, -3, "SUCCEEDED"); // completed last week, only synced this week
        close(1, 1, "EXTERNAL_STATUS");
        event(2, 1, "EXTERNAL_STATUS_APPLY_DEFERRED", "DONE", null);
        dispatch(2, 2, "SUCCEEDED"); // first dispatch after source completion
        close(2, 3, "EXTERNAL_STATUS");
        dispatch(3, 1, "SUCCEEDED");
        event(3, 2, "EXTERNAL_STATUS_MAPPING_MISSING", "CANCELED", null);
        close(3, 3, "HUMAN");
        event(3, 4, "EXTERNAL_STATUS_MAPPING_MISSING", "DONE", null); // no retroactive rewrite
        event(4, -1, "EXTERNAL_STATUS_MAPPING_MISSING", "DONE", null);
        dispatch(4, 1, "SUCCEEDED");
        event(4, 2, "EXTERNAL_STATUS_MAPPING_MISSING", "IN_PROGRESS", null);
        close(4, 3, "EXTERNAL_STATUS");
        assertEquals(0, report().summary().delivered());

        event(5, -1, "EXTERNAL_STATUS_MAPPING_MISSING", "DONE", null);
        event(5, 1, "STATUS_CHANGE", "IN_PROGRESS", "EXTERNAL_STATUS");
        dispatch(5, 2, "SUCCEEDED");
        close(5, 3, "EXTERNAL_STATUS");
        dispatch(6, -5, "SUCCEEDED");
        event(6, 1, "EXTERNAL_STATUS_MAPPING_MISSING", "DONE", null);
        close(6, 2, "HUMAN");
        assertEquals(2, report().summary().delivered());
    }
}
