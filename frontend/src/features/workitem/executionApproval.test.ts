import { beforeEach, describe, expect, it, vi } from 'vitest';
import { notification } from 'antd';
import { approvalApi } from '@/features/discussion/api';
import type { ApprovalOverview } from '@/features/discussion/api';
import { ApiError } from '@/shared/types/common';
import { ExecutionApprovalRequired, ExecutionApprovalUnavailable, executionApprovalReason, readWorkspaceApprovalPolicy, showExecutionApprovalRequired, withExecutionApproval } from './executionApproval';

vi.mock('@/features/discussion/api', () => ({ approvalApi: { overview: vi.fn(), policy: vi.fn() }, discussionApi: { ensure: vi.fn() } }));

function overview(enabled: boolean, allowed: boolean): ApprovalOverview {
  return { policy: null, round: null, classification: null, spec: null,
    grant: { id: 1, status: 'ACTIVE', policyVersion: 1, specDigest: 'old', expiresAt: Date.now() + 3600000 },
    chief: { ready: true, agentId: 1, executorId: 2, reason: null }, discussionKey: 'approval-key',
    executionPreflight: { enabled, allowed, reason: allowed ? null : 'SPEC_CHANGED', discussionKey: 'approval-key' } };
}

describe('execution approval preflight', () => {
  beforeEach(() => { vi.mocked(approvalApi.overview).mockReset(); vi.mocked(approvalApi.policy).mockReset(); });

  it('preserves one execution request in an uncontrolled workspace with one fresh read', async () => {
    vi.mocked(approvalApi.overview).mockResolvedValue(overview(false, true));
    const execute = vi.fn(async () => 'accepted');
    await expect(withExecutionApproval('42', execute)).resolves.toBe('accepted');
    expect(approvalApi.overview).toHaveBeenCalledTimes(1);
    expect(execute).toHaveBeenCalledTimes(1);
  });

  it('does not authorize a stale stored grant when the server rejects the current scope', async () => {
    vi.mocked(approvalApi.overview).mockResolvedValue(overview(true, false));
    const execute = vi.fn();
    await expect(withExecutionApproval('42', execute)).rejects.toBeInstanceOf(ExecutionApprovalRequired);
    expect(execute).not.toHaveBeenCalled();
  });

  it('does not interpret a missing decision or failed read as disabled approval', async () => {
    const missing = overview(false, true);
    delete missing.executionPreflight;
    vi.mocked(approvalApi.overview).mockResolvedValueOnce(missing).mockRejectedValueOnce(new ApiError('10000', 'offline', null));
    const execute = vi.fn();
    await expect(withExecutionApproval('42', execute)).rejects.toBeInstanceOf(ExecutionApprovalUnavailable);
    await expect(withExecutionApproval('42', execute)).rejects.toBeInstanceOf(ApiError);
    expect(execute).not.toHaveBeenCalled();
  });

  it('reads the server decision after a race without matching an error code or translated message', async () => {
    vi.mocked(approvalApi.overview).mockResolvedValueOnce(overview(true, true)).mockResolvedValueOnce(overview(true, false));
    const execute = vi.fn(async () => { throw new ApiError('unrelated-code', 'unrelated diagnostic', null); });
    await expect(withExecutionApproval('42', execute)).rejects.toBeInstanceOf(ExecutionApprovalRequired);
    expect(approvalApi.overview).toHaveBeenCalledTimes(2);
    expect(execute).toHaveBeenCalledTimes(1);
  });

  it('preserves unrelated conflicts while current execution remains allowed', async () => {
    vi.mocked(approvalApi.overview).mockResolvedValue(overview(true, true));
    const conflict = new ApiError('10409', 'Other conflict', null);
    await expect(withExecutionApproval('42', async () => { throw conflict; })).rejects.toBe(conflict);
  });

  it.each([
    ['POLICY_CHANGED', '执行审批规则已变更，需要重新审批。'],
    ['UNKNOWN_PRIVATE_REASON', '当前执行材料尚未获得有效批准。'],
  ])('shows a declared reason or a safe generic fallback: %s', (reason, expected) => {
    const warning = vi.spyOn(notification, 'warning').mockImplementation(() => undefined);
    const value = overview(true, false);
    value.executionPreflight!.reason = reason;
    expect(executionApprovalReason(reason)).toBe(expected);
    showExecutionApprovalRequired(new ExecutionApprovalRequired('42', value));
    expect(warning).toHaveBeenCalledWith(expect.objectContaining({ description: expect.stringContaining(expected) }));
    expect(String(warning.mock.calls[0][0].description)).not.toContain(reason);
    warning.mockRestore();
  });

  it('requires an explicit null workspace policy before treating approval as disabled', async () => {
    vi.mocked(approvalApi.policy).mockResolvedValueOnce(null).mockResolvedValueOnce(undefined as never);
    await expect(readWorkspaceApprovalPolicy()).resolves.toBeNull();
    await expect(readWorkspaceApprovalPolicy()).rejects.toBeInstanceOf(ExecutionApprovalUnavailable);
  });

});
