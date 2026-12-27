package com.aliyun.autowonder.approval;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import org.springframework.stereotype.Service;

/** Thin admission seam so dispatch/guidance code does not depend on approval internals. */
@Service
public class ApprovalAdmissionGuard {

    public static final String EXECUTION_BLOCKED_KEY = "approval.error.execution_blocked";

    public record Decision(boolean allowed, String reason) {}

    private final ApprovalService approvals;

    public ApprovalAdmissionGuard(ApprovalService approvals) {
        this.approvals = approvals;
    }

    public Decision authorizeDispatch(long tenantId, Long workitemId, long dispatchId) {
        ApprovalService.DispatchDecision decision = approvals.authorizeDispatch(tenantId, workitemId, dispatchId);
        return new Decision(decision.allowed(), decision.reason());
    }

    public void lockWorkitemForAdmission(long tenantId, long workitemId) {
        approvals.lockWorkitemForAdmission(tenantId, workitemId);
    }

    public Decision authorizePackagedDispatch(long tenantId, Long workitemId, long dispatchId, String packagedSpecDigest) {
        ApprovalService.DispatchDecision decision = approvals.authorizePackagedDispatch(
                tenantId, workitemId, dispatchId, packagedSpecDigest);
        return new Decision(decision.allowed(), decision.reason());
    }

    public Decision authorizeDelivery(long tenantId, Long workitemId) {
        ApprovalService.DispatchDecision decision = approvals.authorizeDelivery(tenantId, workitemId);
        return new Decision(decision.allowed(), decision.reason());
    }

    public Decision authorizeGuidance(long tenantId, Long workitemId) {
        ApprovalService.DispatchDecision decision = approvals.authorizeGuidance(tenantId, workitemId);
        return new Decision(decision.allowed(), decision.reason());
    }

    public ApprovalService.ExecutionPreflight preflight(long tenantId, long workitemId) {
        return approvals.executionPreflight(tenantId, workitemId);
    }

    public ApprovalService.ExecutionPreflight preflight(long tenantId, long workitemId,
                                                       Long targetAgentId, Long targetSdlcId) {
        return approvals.executionPreflight(tenantId, workitemId, targetAgentId, targetSdlcId);
    }

    public void requireExecutionStart(long tenantId, long workitemId) {
        requireAllowed(preflight(tenantId, workitemId));
    }

    public void requireExecutionStart(long tenantId, long workitemId, Long targetAgentId, Long targetSdlcId) {
        requireAllowed(preflight(tenantId, workitemId, targetAgentId, targetSdlcId));
    }

    public void requireRecoveryStart(long tenantId, long workitemId, Long targetAgentId, Long targetSdlcId,
                                     Long targetAgentVersionId, java.util.Map<String, Object> historicalWorkflow) {
        requireAllowed(approvals.recoveryExecutionPreflight(tenantId, workitemId, targetAgentId,
                targetSdlcId, targetAgentVersionId, historicalWorkflow));
    }

    private void requireAllowed(ApprovalService.ExecutionPreflight result) {
        if (!result.allowed()) {
            throw BizException.keyed(ErrorCode.CONFLICT, executionBlockedKey(result.reason()),
                    new Object[0], "execution approval entry rejected: " + result.reason());
        }
    }

    private static String executionBlockedKey(String reason) {
        return switch (reason == null ? "" : reason) {
            case "CHIEF_NOT_READY" -> EXECUTION_BLOCKED_KEY + ".chief_not_ready";
            case "POLICY_CHANGED" -> EXECUTION_BLOCKED_KEY + ".policy_changed";
            case "SPEC_CHANGED", "PACKAGED_SPEC_CHANGED", "GUIDANCE_REAPPROVAL_REQUIRED" -> EXECUTION_BLOCKED_KEY + ".input_changed";
            case "EXECUTION_CONFIG_CHANGED" -> EXECUTION_BLOCKED_KEY + ".configuration_changed";
            case "APPROVER_ELIGIBILITY_CHANGED" -> EXECUTION_BLOCKED_KEY + ".reviewers_changed";
            case "DISCUSSION_READ_ONLY" -> EXECUTION_BLOCKED_KEY + ".discussion_unavailable";
            case "WORKITEM_TERMINAL", "WORKITEM_NOT_FOUND" -> EXECUTION_BLOCKED_KEY + ".workitem_unavailable";
            case "INPUT_AUTHOR_MISSING" -> EXECUTION_BLOCKED_KEY + ".input_author_missing";
            case "APPROVAL_STALE" -> EXECUTION_BLOCKED_KEY + ".approval_stale";
            default -> EXECUTION_BLOCKED_KEY;
        };
    }

    public static boolean isExecutionBlocked(BizException failure) {
        String key = failure == null ? null : failure.getMessageKey();
        return key != null && (EXECUTION_BLOCKED_KEY.equals(key) || key.startsWith(EXECUTION_BLOCKED_KEY + "."));
    }

    /** Only declared server reasons select owned text; the stable reason itself remains unchanged. */
    public static String reasonMessage(String reason) {
        String suffix = switch (reason == null ? "" : reason) {
            case "CHIEF_NOT_READY" -> "chief_not_ready";
            case "POLICY_CHANGED" -> "policy_changed";
            case "SPEC_CHANGED", "PACKAGED_SPEC_CHANGED", "GUIDANCE_REAPPROVAL_REQUIRED" -> "input_changed";
            case "EXECUTION_CONFIG_CHANGED" -> "configuration_changed";
            case "APPROVER_ELIGIBILITY_CHANGED" -> "reviewers_changed";
            case "DISCUSSION_READ_ONLY" -> "discussion_unavailable";
            case "WORKITEM_TERMINAL", "WORKITEM_NOT_FOUND" -> "workitem_unavailable";
            case "INPUT_AUTHOR_MISSING" -> "input_author_missing";
            case "APPROVAL_STALE" -> "approval_stale";
            default -> "approval_missing";
        };
        return com.aliyun.autowonder.common.i18n.SystemMessages.render(
                "approval.execution_reason." + suffix, new Object[0], "Execution approval is required.");
    }

    public void executionConfigurationChanged(long tenantId, long workitemId) {
        approvals.executionConfigurationChanged(tenantId, workitemId);
    }
}
