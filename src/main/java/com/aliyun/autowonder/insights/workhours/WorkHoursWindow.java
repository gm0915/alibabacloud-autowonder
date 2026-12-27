package com.aliyun.autowonder.insights.workhours;

import com.aliyun.autowonder.insights.delivery.MainlandWorkCalendar;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;

/** Time-zone aware working-window intersection: a single continuous segment [workStart, workEnd) per working day. */
public final class WorkHoursWindow {
    public static final LocalTime DEFAULT_START = LocalTime.of(9, 0);
    public static final LocalTime DEFAULT_END = LocalTime.of(18, 0);

    private final LocalTime workStart;
    private final LocalTime workEnd;
    private final ZoneId zone;
    private final MainlandWorkCalendar calendar;

    public WorkHoursWindow(LocalTime workStart, LocalTime workEnd, ZoneId zone, MainlandWorkCalendar calendar) {
        this.workStart = workStart == null ? DEFAULT_START : workStart;
        this.workEnd = workEnd == null ? DEFAULT_END : workEnd;
        this.zone = zone == null ? ZoneId.of("Asia/Shanghai") : zone;
        this.calendar = calendar == null ? new MainlandWorkCalendar() : calendar;
    }

    public LocalTime workStart() { return workStart; }
    public LocalTime workEnd() { return workEnd; }
    public ZoneId zone() { return zone; }
    public MainlandWorkCalendar calendar() { return calendar; }

    public boolean isValid() {
        return workStart.isBefore(workEnd);
    }

    /** Seconds of [start, end) falling inside [workStart, workEnd) on working days; sub-second remainder is truncated. */
    public long workingSeconds(Instant start, Instant end) {
        if (start == null || end == null || !end.isAfter(start) || !isValid()) {
            return 0L;
        }
        long total = 0L;
        Instant cursor = start;
        while (cursor.isBefore(end)) {
            LocalDate day = cursor.atZone(zone).toLocalDate();
            Instant nextDayStart = day.plusDays(1).atStartOfDay(zone).toInstant();
            if (!calendar.isNonWorking(day)) {
                Instant windowStart = day.atTime(workStart).atZone(zone).toInstant();
                Instant windowEnd = day.atTime(workEnd).atZone(zone).toInstant();
                Instant from = cursor.isAfter(windowStart) ? cursor : windowStart;
                Instant to = end.isBefore(windowEnd) ? end : windowEnd;
                if (to.isAfter(from)) {
                    total += Duration.between(from, to).getSeconds();
                }
            }
            Instant next = nextDayStart.isBefore(end) ? nextDayStart : end;
            cursor = next;
        }
        return total;
    }

    public static String format(LocalTime time) {
        return String.format("%02d:%02d", time.getHour(), time.getMinute());
    }
}
