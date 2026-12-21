package com.aliyun.autowonder.insights.delivery;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

import static com.aliyun.autowonder.insights.delivery.DeliveryAnalyticsData.Event;
import static com.aliyun.autowonder.insights.delivery.DeliveryAnalyticsCalculator.Round;

/** Shared completion cohort for throughput, human involvement and autonomous deliveries. */
final class DeliveryThroughput {
    enum Kind { NATIVE, EXTERNAL, AONE, EXCLUDED }
    private record ItemWeek(long id, LocalDate monday) {}

    private Kind origin = Kind.NATIVE;
    private LocalDateTime sourceDoneSince;
    private boolean sourceCanceled;
    private LocalDateTime firstDispatch;
    private LocalDateTime doneBeforeDispatch;
    private boolean succeeded;

    void observe(Event event) {
        switch (event.type()) {
            case "AONE_IMPORT" -> origin = Kind.AONE;
            case "EXTERNAL_IMPORT" -> {
                if (origin != Kind.AONE) origin = Kind.EXTERNAL;
            }
            case "START" -> {
                if (firstDispatch == null) {
                    firstDispatch = event.at();
                    doneBeforeDispatch = sourceDoneSince;
                }
                succeeded |= "SUCCEEDED".equals(event.to());
            }
            case "EXTERNAL_STATUS_MAPPING_MISSING", "EXTERNAL_STATUS_APPLY_DEFERRED" -> sourceStatus(event);
            case "STATUS_CHANGE" -> {
                if ("EXTERNAL_STATUS".equals(event.source())) sourceStatus(event);
            }
        }
    }

    private void sourceStatus(Event event) {
        if (event.to() == null) return;
        sourceCanceled = "CANCELED".equals(event.to());
        // Fixed -> Closed and repeated observations must not move the first completion forward.
        if (!"DONE".equals(event.to())) sourceDoneSince = null;
        else if (sourceDoneSince == null) sourceDoneSince = event.at();
    }

    Kind complete(LocalDateTime end) {
        if (origin != Kind.AONE) return origin;
        var result = eligible(end) ? Kind.AONE : Kind.EXCLUDED;
        // Even a discarded close ends the round. Source observations persist across local reopens.
        firstDispatch = null;
        doneBeforeDispatch = null;
        succeeded = false;
        return result;
    }

    private boolean eligible(LocalDateTime end) {
        if (!succeeded || sourceCanceled) return false;
        if (sourceDoneSince == null) return true; // Direct local close without a known source completion.
        var monday = end.toLocalDate().with(DayOfWeek.MONDAY).atStartOfDay();
        // An old source completion reopened after dispatch then restored is not a new delivery.
        return !sourceDoneSince.isBefore(monday) && !sourceDoneSince.isBefore(firstDispatch)
            && (doneBeforeDispatch == null || !doneBeforeDispatch.isBefore(monday));
    }

    record Totals(long delivered, long actions, long autonomous, long autonomousRequirements) {}

    static Totals totals(List<Round> completed) {
        long standardRounds = 0, actions = 0, autonomous = 0;
        var autonomousItems = new HashSet<Long>();
        var imports = new HashMap<ItemWeek, Long>();
        for (var round : completed) {
            switch (round.throughput()) {
                case NATIVE, EXTERNAL -> {
                    standardRounds++;
                    actions += round.human();
                    boolean autonomousRound = round.throughput() == Kind.NATIVE
                        ? round.handoffs() <= 1 : round.human() == 0;
                    if (round.formallyStarted() && autonomousRound) {
                        autonomous++;
                        autonomousItems.add(round.id());
                    }
                }
                case AONE -> imports.merge(new ItemWeek(round.id(), round.end().toLocalDate().with(DayOfWeek.MONDAY)),
                    round.human(), Long::sum);
                case EXCLUDED -> { }
            }
        }
        // Every eligible Aone round has a successful formal dispatch. One manual round
        // disqualifies the entire item-week, even if the last round was autonomous.
        for (var entry : imports.entrySet()) {
            actions += entry.getValue();
            if (entry.getValue() == 0) {
                autonomous++;
                autonomousItems.add(entry.getKey().id());
            }
        }
        return new Totals(standardRounds + imports.size(), actions, autonomous, autonomousItems.size());
    }
}
