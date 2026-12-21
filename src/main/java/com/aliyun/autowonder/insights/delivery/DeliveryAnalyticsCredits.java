package com.aliyun.autowonder.insights.delivery;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;

/** Weekly credits aggregates; weeks without usage records are absent from {@code weeks}. */
public record DeliveryAnalyticsCredits(List<CreditWeek> weeks, BigDecimal windowCredits, long windowWorkitems) {
    public record CreditWeek(LocalDate weekStart, BigDecimal credits, long workitems) {}

    public static DeliveryAnalyticsCredits empty() {
        return new DeliveryAnalyticsCredits(List.of(), BigDecimal.ZERO, 0);
    }

    static BigDecimal perTask(BigDecimal credits, Long workitems) {
        if (credits == null || workitems == null || workitems <= 0) return null;
        return credits.divide(BigDecimal.valueOf(workitems), 2, RoundingMode.HALF_UP);
    }
}
