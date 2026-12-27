package com.aliyun.autowonder.insights.dto;

public class InsightsWorkHoursVO {
    private String workStart;
    private String workEnd;
    private String timezone;
    private String calendarScope;

    public InsightsWorkHoursVO() {}

    public InsightsWorkHoursVO(String workStart, String workEnd, String timezone, String calendarScope) {
        this.workStart = workStart;
        this.workEnd = workEnd;
        this.timezone = timezone;
        this.calendarScope = calendarScope;
    }

    public String getWorkStart() { return workStart; }
    public void setWorkStart(String workStart) { this.workStart = workStart; }
    public String getWorkEnd() { return workEnd; }
    public void setWorkEnd(String workEnd) { this.workEnd = workEnd; }
    public String getTimezone() { return timezone; }
    public void setTimezone(String timezone) { this.timezone = timezone; }
    public String getCalendarScope() { return calendarScope; }
    public void setCalendarScope(String calendarScope) { this.calendarScope = calendarScope; }
}
