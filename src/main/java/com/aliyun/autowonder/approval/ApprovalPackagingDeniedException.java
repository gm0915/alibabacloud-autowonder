package com.aliyun.autowonder.approval;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;

/** A business admission denial, never a transient storage or packaging failure. */
public final class ApprovalPackagingDeniedException extends BizException {
    private final String reason;

    public ApprovalPackagingDeniedException(String reason) {
        super(ErrorCode.CONFLICT.getCode(), "approval.error.grant_invalid", new Object[0],
                "Execution approval prevents task packaging: " + reason);
        this.reason = reason;
    }

    public String getReason() {
        return reason;
    }
}
