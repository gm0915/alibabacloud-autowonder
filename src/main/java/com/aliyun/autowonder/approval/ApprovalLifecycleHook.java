package com.aliyun.autowonder.approval;

/** Workitem lifecycle hook: terminal transitions must revoke approvals in the same transaction. */
public interface ApprovalLifecycleHook {
    void onTerminal(long tenantId, long workitemId, String category);

    void onReopened(long tenantId, long workitemId);
}
