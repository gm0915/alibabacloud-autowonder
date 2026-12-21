package com.aliyun.autowonder.approval;

/** Emitted when the authoritative workitem fact turns a discussion read-only. */
public record DiscussionClosedEvent(long tenantId, long workitemId, String reason, long lifecycleVersion) {}
