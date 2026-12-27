package com.aliyun.autowonder.approval;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.common.i18n.SystemMessages;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ApprovalAdmissionGuardTest {
    @Test
    void refusalKeepsRawDiagnosticAndRendersInTheResponseLocale() {
        var approvals = mock(ApprovalService.class);
        var guard = new ApprovalAdmissionGuard(approvals);
        when(approvals.executionPreflight(1L, 2L)).thenReturn(
                new ApprovalService.ExecutionPreflight(true, false, "SPEC_CHANGED", "discussion"));
        var previous = LocaleContextHolder.getLocaleContext();
        try {
            LocaleContextHolder.setLocale(Locale.CHINA);
            BizException failure = assertThrows(BizException.class, () -> guard.requireExecutionStart(1, 2));
            assertEquals(ErrorCode.CONFLICT.getCode(), failure.getCode());
            assertEquals("approval.error.execution_blocked.input_changed", failure.getMessageKey());
            assertArrayEquals(new Object[0], failure.getMessageArgs());
            assertTrue(failure.getMessage().contains("SPEC_CHANGED"));
            String english = SystemMessages.render(failure.getMessageKey(), failure.getMessageArgs(), failure.getMessage(), Locale.US);
            String chinese = SystemMessages.render(failure.getMessageKey(), failure.getMessageArgs(), failure.getMessage(), Locale.CHINA);
            assertTrue(english.contains("workitem discussion"));
            assertFalse(english.contains("SPEC_CHANGED"));
            assertTrue(chinese.contains("执行材料已变更"));
            assertTrue(ApprovalAdmissionGuard.isExecutionBlocked(failure));
            assertFalse(ApprovalAdmissionGuard.isExecutionBlocked(new BizException(ErrorCode.CONFLICT)));
        } finally {
            LocaleContextHolder.setLocaleContext(previous);
        }
    }

    @Test
    void ungovernedAndApprovedInputsPassWithoutProducingAnApproval() {
        var approvals = mock(ApprovalService.class);
        var guard = new ApprovalAdmissionGuard(approvals);
        when(approvals.executionPreflight(1L, 2L)).thenReturn(
                new ApprovalService.ExecutionPreflight(false, true, null, null),
                new ApprovalService.ExecutionPreflight(true, true, null, "discussion"));
        assertDoesNotThrow(() -> guard.requireExecutionStart(1, 2));
        assertDoesNotThrow(() -> guard.requireExecutionStart(1, 2));
        verify(approvals, times(2)).executionPreflight(1, 2);
        verifyNoMoreInteractions(approvals);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', value = {
        "CHIEF_NOT_READY|chief_not_ready|当前空间的 Chief 尚未就绪。",
        "POLICY_CHANGED|policy_changed|执行审批规则已变更，需要重新审批。",
        "SPEC_CHANGED|input_changed|执行材料已变更，需要重新审批。",
        "PACKAGED_SPEC_CHANGED|input_changed|执行材料已变更，需要重新审批。",
        "GUIDANCE_REAPPROVAL_REQUIRED|input_changed|执行材料已变更，需要重新审批。",
        "EXECUTION_CONFIG_CHANGED|configuration_changed|执行目标或流程与已批准的配置不一致，请先保存配置并重新审批。",
        "APPROVER_ELIGIBILITY_CHANGED|reviewers_changed|审批成员资格已变化，现有批准不再有效。",
        "DISCUSSION_READ_ONLY|discussion_unavailable|工单讨论尚未建立或当前不可编辑。",
        "WORKITEM_TERMINAL|workitem_unavailable|工单已结束或当前不可执行。",
        "WORKITEM_NOT_FOUND|workitem_unavailable|工单已结束或当前不可执行。",
        "INPUT_AUTHOR_MISSING|input_author_missing|执行材料缺少可核验的编写人，请先补充或确认材料。",
        "APPROVAL_STALE|approval_stale|现有执行批准已过期或失效。"
    })
    void everyDeclaredReasonSelectsItsOwnKeyAndLocalizedText(String reason, String suffix, String chinese) {
        var approvals = mock(ApprovalService.class);
        var guard = new ApprovalAdmissionGuard(approvals);
        when(approvals.executionPreflight(1L, 2L)).thenReturn(
                new ApprovalService.ExecutionPreflight(true, false, reason, "discussion"));
        var previous = LocaleContextHolder.getLocaleContext();
        try {
            LocaleContextHolder.setLocale(Locale.CHINA);
            BizException failure = assertThrows(BizException.class, () -> guard.requireExecutionStart(1, 2));
            assertEquals("approval.error.execution_blocked." + suffix, failure.getMessageKey());
            assertTrue(ApprovalAdmissionGuard.isExecutionBlocked(failure));
            assertEquals(chinese, ApprovalAdmissionGuard.reasonMessage(reason));
        } finally {
            LocaleContextHolder.setLocaleContext(previous);
        }
    }

    @Test
    void unknownAndMissingReasonsFallBackToTheGenericApprovalMessage() {
        var previous = LocaleContextHolder.getLocaleContext();
        try {
            LocaleContextHolder.setLocale(Locale.CHINA);
            assertEquals("当前执行材料尚未获得有效批准。", ApprovalAdmissionGuard.reasonMessage(null));
            assertEquals("当前执行材料尚未获得有效批准。", ApprovalAdmissionGuard.reasonMessage("UNRECOGNIZED"));

            var approvals = mock(ApprovalService.class);
            var guard = new ApprovalAdmissionGuard(approvals);
            when(approvals.executionPreflight(1L, 2L)).thenReturn(
                    new ApprovalService.ExecutionPreflight(true, false, null, null));
            BizException failure = assertThrows(BizException.class, () -> guard.requireExecutionStart(1, 2));
            assertEquals(ApprovalAdmissionGuard.EXECUTION_BLOCKED_KEY, failure.getMessageKey());
            assertTrue(ApprovalAdmissionGuard.isExecutionBlocked(failure));
        } finally {
            LocaleContextHolder.setLocaleContext(previous);
        }
    }

    @Test
    void recoveryStartPropagatesTheApprovalStaleDecision() {
        var approvals = mock(ApprovalService.class);
        var guard = new ApprovalAdmissionGuard(approvals);
        when(approvals.recoveryExecutionPreflight(1L, 2L, 3L, 4L, 5L, java.util.Map.<String, Object>of()))
                .thenReturn(new ApprovalService.ExecutionPreflight(true, false, "APPROVAL_STALE", "discussion"));

        BizException failure = assertThrows(BizException.class,
                () -> guard.requireRecoveryStart(1, 2, 3L, 4L, 5L, java.util.Map.of()));

        assertEquals("approval.error.execution_blocked.approval_stale", failure.getMessageKey());
    }

    @Test
    void targetPreflightAndConfigurationChangeDelegateToApprovals() {
        var approvals = mock(ApprovalService.class);
        var guard = new ApprovalAdmissionGuard(approvals);
        var allowed = new ApprovalService.ExecutionPreflight(true, true, null, "discussion");
        when(approvals.executionPreflight(1L, 2L, 3L, 4L)).thenReturn(allowed);

        assertDoesNotThrow(() -> guard.requireExecutionStart(1, 2, 3L, 4L));
        assertEquals(allowed, guard.preflight(1, 2, 3L, 4L));
        guard.lockWorkitemForAdmission(1, 2);
        guard.executionConfigurationChanged(1, 2);

        verify(approvals, times(2)).executionPreflight(1, 2, 3L, 4L);
        verify(approvals).lockWorkitemForAdmission(1, 2);
        verify(approvals).executionConfigurationChanged(1, 2);
    }

    @Test
    void dispatchDeliveryAndGuidanceDecisionsAreWrapped() {
        var approvals = mock(ApprovalService.class);
        var guard = new ApprovalAdmissionGuard(approvals);
        when(approvals.authorizeDispatch(1L, 2L, 9L))
                .thenReturn(new ApprovalService.DispatchDecision(false, "POLICY_CHANGED"));
        when(approvals.authorizePackagedDispatch(1L, 2L, 9L, "digest"))
                .thenReturn(new ApprovalService.DispatchDecision(true, null));
        when(approvals.authorizeDelivery(1L, 2L))
                .thenReturn(new ApprovalService.DispatchDecision(false, "APPROVAL_MISSING"));
        when(approvals.authorizeGuidance(1L, 2L))
                .thenReturn(new ApprovalService.DispatchDecision(true, null));

        assertEquals("POLICY_CHANGED", guard.authorizeDispatch(1, 2L, 9L).reason());
        assertTrue(guard.authorizePackagedDispatch(1, 2L, 9L, "digest").allowed());
        assertEquals("APPROVAL_MISSING", guard.authorizeDelivery(1, 2L).reason());
        assertTrue(guard.authorizeGuidance(1, 2L).allowed());
    }
}
