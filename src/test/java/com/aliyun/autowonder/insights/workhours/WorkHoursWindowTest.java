package com.aliyun.autowonder.insights.workhours;

import com.aliyun.autowonder.insights.delivery.MainlandWorkCalendar;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.*;

class WorkHoursWindowTest {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private WorkHoursWindow window(LocalTime start, LocalTime end) {
        return new WorkHoursWindow(start, end, ZONE, new MainlandWorkCalendar());
    }

    private Instant at(int year, int month, int day, int hour, int minute, int second) {
        return ZonedDateTime.of(year, month, day, hour, minute, second, 0, ZONE).toInstant();
    }

    @Test
    void countsFullDayInsideWorkingHours() {
        WorkHoursWindow window = window(LocalTime.of(9, 0), LocalTime.of(18, 0));
        assertEquals(9 * 3600, window.workingSeconds(at(2026, 8, 5, 9, 0, 0), at(2026, 8, 5, 18, 0, 0)));
        assertEquals(2 * 3600, window.workingSeconds(at(2026, 8, 5, 10, 0, 0), at(2026, 8, 5, 12, 0, 0)));
    }

    @Test
    void splitsSecondLevelAtWorkingBoundaries() {
        WorkHoursWindow window = window(LocalTime.of(9, 0), LocalTime.of(18, 0));
        assertEquals(1, window.workingSeconds(at(2026, 8, 5, 17, 59, 59), at(2026, 8, 5, 18, 0, 1)));
        assertEquals(0, window.workingSeconds(at(2026, 8, 5, 18, 0, 0), at(2026, 8, 5, 18, 0, 1)));
        assertEquals(1, window.workingSeconds(at(2026, 8, 5, 8, 59, 59), at(2026, 8, 5, 9, 0, 1)));
    }

    @Test
    void fridayEveningToMondayMorningKeepsOneHour() {
        WorkHoursWindow window = window(LocalTime.of(9, 0), LocalTime.of(18, 0));
        // 2026-08-07 Friday 17:30 -> 2026-08-10 Monday 09:30
        assertEquals(3600, window.workingSeconds(at(2026, 8, 7, 17, 30, 0), at(2026, 8, 10, 9, 30, 0)));
    }

    @Test
    void skips2026HolidaysAndCountsMakeupWorkdaysAndWeekends() {
        WorkHoursWindow window = window(LocalTime.of(9, 0), LocalTime.of(18, 0));
        // 2026-10-01 National Day
        assertEquals(0, window.workingSeconds(at(2026, 10, 1, 9, 0, 0), at(2026, 10, 1, 18, 0, 0)));
        // 2026-09-20 Sunday is a make-up workday
        assertEquals(2 * 3600, window.workingSeconds(at(2026, 9, 20, 10, 0, 0), at(2026, 9, 20, 12, 0, 0)));
        // 2026-08-08 Saturday is non-working
        assertEquals(0, window.workingSeconds(at(2026, 8, 8, 10, 0, 0), at(2026, 8, 8, 12, 0, 0)));
    }

    @Test
    void degradesToWeekendOnlyOutside2026() {
        WorkHoursWindow window = window(LocalTime.of(9, 0), LocalTime.of(18, 0));
        assertEquals(2 * 3600, window.workingSeconds(at(2027, 1, 4, 10, 0, 0), at(2027, 1, 4, 12, 0, 0)));
        assertEquals(0, window.workingSeconds(at(2027, 1, 2, 10, 0, 0), at(2027, 1, 2, 12, 0, 0)));
        MainlandWorkCalendar calendar = new MainlandWorkCalendar();
        assertEquals(MainlandWorkCalendar.SCOPE_WEEKEND_ONLY, calendar.calendarScope(LocalDate.of(2027, 1, 4)));
        assertEquals(MainlandWorkCalendar.SCOPE_CALENDAR_2026, calendar.calendarScope(LocalDate.of(2026, 1, 4)));
    }

    @Test
    void supportsCustomWindowAndHandlesEmptyOrInvalidIntervals() {
        WorkHoursWindow custom = window(LocalTime.of(8, 30), LocalTime.of(17, 30));
        assertEquals(9 * 3600, custom.workingSeconds(at(2026, 8, 5, 0, 0, 0), at(2026, 8, 6, 0, 0, 0)));
        assertEquals(0, custom.workingSeconds(at(2026, 8, 5, 12, 0, 0), at(2026, 8, 5, 12, 0, 0)));
        assertEquals(0, custom.workingSeconds(at(2026, 8, 5, 13, 0, 0), at(2026, 8, 5, 12, 0, 0)));
        assertEquals(0, custom.workingSeconds(null, at(2026, 8, 5, 12, 0, 0)));
        WorkHoursWindow invalid = window(LocalTime.of(18, 0), LocalTime.of(9, 0));
        assertFalse(invalid.isValid());
        assertEquals(0, invalid.workingSeconds(at(2026, 8, 5, 9, 0, 0), at(2026, 8, 5, 18, 0, 0)));
        assertEquals("09:05", WorkHoursWindow.format(LocalTime.of(9, 5)));
    }

    @Test
    void nullArgumentsFallBackToDefaultsAndExposeAccessors() {
        WorkHoursWindow defaults = new WorkHoursWindow(null, null, null, null);
        assertEquals(LocalTime.of(9, 0), defaults.workStart());
        assertEquals(LocalTime.of(18, 0), defaults.workEnd());
        assertEquals(ZONE, defaults.zone());
        assertNotNull(defaults.calendar());
        assertTrue(defaults.isValid());
        assertEquals(0, defaults.workingSeconds(at(2026, 8, 5, 10, 0, 0), null));
        assertEquals(0, defaults.workingSeconds(at(2026, 8, 5, 5, 0, 0), at(2026, 8, 5, 6, 0, 0)));
    }

    @Test
    void calendarBoundariesHandleNullDatesAndYearSupport() {
        MainlandWorkCalendar calendar = new MainlandWorkCalendar();
        assertTrue(calendar.supports(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31)));
        assertFalse(calendar.supports(LocalDate.of(2027, 1, 1), LocalDate.of(2026, 12, 31)));
        assertFalse(calendar.supports(LocalDate.of(2026, 1, 1), LocalDate.of(2027, 12, 31)));
        assertFalse(calendar.isNonWorking(null));
        assertTrue(calendar.isNonWorking(LocalDate.of(2027, 1, 2)));
        assertTrue(calendar.isNonWorking(LocalDate.of(2027, 1, 3)));
        assertFalse(calendar.isNonWorking(LocalDate.of(2027, 1, 4)));
        assertFalse(calendar.isNonWorking(LocalDate.of(2026, 8, 5)));
        assertEquals(MainlandWorkCalendar.SCOPE_WEEKEND_ONLY, calendar.calendarScope(null));
    }

    @Test
    void appliesWorkingBoundariesInConfiguredTenantZone() {
        ZoneId newYork = ZoneId.of("America/New_York");
        WorkHoursWindow nyWindow = new WorkHoursWindow(LocalTime.of(9, 0), LocalTime.of(18, 0),
                newYork, new MainlandWorkCalendar());
        // 2026-08-05 10:00 New York (EDT, UTC-4) is 22:00 Shanghai; Shanghai window would report 0.
        Instant start = ZonedDateTime.of(2026, 8, 5, 10, 0, 0, 0, newYork).toInstant();
        Instant end = ZonedDateTime.of(2026, 8, 5, 12, 0, 0, 0, newYork).toInstant();
        assertEquals(2 * 3600, nyWindow.workingSeconds(start, end));
        assertEquals(newYork, nyWindow.zone());
        // Equivalent instant range in Shanghai terms starts at 22:00 Shanghai, outside the Shanghai window.
        WorkHoursWindow shanghaiWindow = window(LocalTime.of(9, 0), LocalTime.of(18, 0));
        assertEquals(0, shanghaiWindow.workingSeconds(start, end));
    }
}
