package com.aliyun.autowonder.workitem.decision;

/**
 * Internal domain signal notifying {@link QuickDecisionService} that a workitem's decision or
 * progress context may have changed (such as dispatch settlement, pause, self-assignment, repeat
 * human handoff, or tag updates) so its suggestion card can be pre-generated asynchronously.
 */
public record WorkitemDecisionRefreshEvent(long tenantId, long workitemId, String reason) {}
