package com.aliyun.autowonder.insights.delivery;

import com.aliyun.autowonder.insights.delivery.DeliveryAnalyticsData.Event;

/** Counts human comments in one delivery round, excluding replies after closure. */
final class DeliveryParticipation {
    private boolean closed;
    private long comments;

    void observe(Event e) {
        switch (e.type()) {
            case "START" -> closed = false;
            case "ASSIGN" -> {
                // Assignment can open a round, but never counts as a comment.
                if ("AGENT".equals(e.to())) closed = false;
            }
            case "STATUS_CHANGE" -> {
                if ("DONE".equals(e.from()) && e.to() != null && !"DONE".equals(e.to())) closed = false;
            }
            case "COMMENT", "AONE_COMMENT" -> {
                if (!closed && "HUMAN".equals(e.actor())) comments++;
            }
            default -> { }
        }
    }

    long complete() {
        long count = comments;
        closed = true;
        comments = 0;
        return count;
    }
}
