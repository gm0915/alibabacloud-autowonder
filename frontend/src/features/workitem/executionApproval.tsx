import { createElement } from 'react';
import { Button, message, notification } from 'antd';
import { approvalApi, discussionApi, type ApprovalOverview } from '@/features/discussion/api';
import { discussionPath } from '@/features/discussion/discussionLinks';
import { useAuthStore } from '@/shared/auth/store';
import { i18n } from '@/shared/i18n';

export class ExecutionApprovalRequired extends Error {
  constructor(readonly workitemId: number | string, readonly overview: ApprovalOverview) {
    super(i18n.t('workitem:executionApproval.required'));
  }
}

export class ExecutionApprovalUnavailable extends Error {
  constructor() { super(i18n.t('workitem:executionApproval.unavailable')); }
}

const REASON_KEYS = {
  CHIEF_NOT_READY: 'workitem:executionApproval.reasons.chiefNotReady',
  POLICY_CHANGED: 'workitem:executionApproval.reasons.policyChanged',
  SPEC_CHANGED: 'workitem:executionApproval.reasons.inputChanged',
  PACKAGED_SPEC_CHANGED: 'workitem:executionApproval.reasons.inputChanged',
  GUIDANCE_REAPPROVAL_REQUIRED: 'workitem:executionApproval.reasons.inputChanged',
  EXECUTION_CONFIG_CHANGED: 'workitem:executionApproval.reasons.configurationChanged',
  APPROVER_ELIGIBILITY_CHANGED: 'workitem:executionApproval.reasons.reviewersChanged',
  DISCUSSION_READ_ONLY: 'workitem:executionApproval.reasons.discussionUnavailable',
  WORKITEM_TERMINAL: 'workitem:executionApproval.reasons.workitemUnavailable',
  WORKITEM_NOT_FOUND: 'workitem:executionApproval.reasons.workitemUnavailable',
  INPUT_AUTHOR_MISSING: 'workitem:executionApproval.reasons.inputAuthorMissing',
  APPROVAL_STALE: 'workitem:executionApproval.reasons.approvalStale',
  APPROVAL_MISSING: 'workitem:executionApproval.reasons.approvalMissing',
} as const;

export function executionApprovalReason(reason?: string | null): string {
  const key = reason && Object.prototype.hasOwnProperty.call(REASON_KEYS, reason)
    ? REASON_KEYS[reason as keyof typeof REASON_KEYS] : 'workitem:executionApproval.reasons.approvalMissing';
  return i18n.t(key);
}

/** Only an explicit null policy means this workspace has approval disabled. */
export async function readWorkspaceApprovalPolicy() {
  const policy = await approvalApi.policy();
  if (policy !== null && (typeof policy !== 'object' || !Number.isSafeInteger(policy?.version) || policy.version <= 0)) {
    throw new ExecutionApprovalUnavailable();
  }
  return policy;
}

export async function readExecutionApproval(workitemId: number | string): Promise<ApprovalOverview> {
  const overview = await approvalApi.overview(Number(workitemId));
  if (typeof overview.executionPreflight?.enabled !== 'boolean'
      || typeof overview.executionPreflight.allowed !== 'boolean') {
    throw new ExecutionApprovalUnavailable();
  }
  return overview;
}

export async function withExecutionApproval<T>(workitemId: number | string, execute: () => Promise<T>): Promise<T> {
  const overview = await readExecutionApproval(workitemId);
  return executeWithApproval(workitemId, overview, execute);
}

export async function executeWithApproval<T>(workitemId: number | string, overview: ApprovalOverview, execute: () => Promise<T>): Promise<T> {
  if (!overview.executionPreflight!.allowed) throw new ExecutionApprovalRequired(workitemId, overview);
  try {
    return await execute();
  } catch (error) {
    // A grant can expire or be revoked after the preflight. Read the authoritative
    // decision again instead of interpreting a generic conflict or translated text.
    const latest = await readExecutionApproval(workitemId).catch(() => null);
    if (latest && !latest.executionPreflight!.allowed) throw new ExecutionApprovalRequired(workitemId, latest);
    throw error;
  }
}

export async function executionApprovalPath(workitemId: number | string, key?: string | null): Promise<string> {
  const workspaceId = useAuthStore.getState().currentWorkspace?.id;
  if (!workspaceId) throw new Error(i18n.t('workitem:executionApproval.openFailed'));
  if (key) return discussionPath(key, workspaceId);
  const discussion = await discussionApi.ensure(Number(workitemId));
  return discussionPath(discussion.discussionKey, discussion.tenantId);
}

export function showExecutionApprovalRequired(error: unknown): boolean {
  if (!(error instanceof ExecutionApprovalRequired)) return false;
  notification.warning({
    key: `execution-approval-${error.workitemId}`,
    message: i18n.t('workitem:executionApproval.required'),
    description: i18n.t('workitem:executionApproval.blockedHint', { reason: executionApprovalReason(error.overview.executionPreflight?.reason) }),
    actions: createElement(Button, { onClick: () => {
      void executionApprovalPath(error.workitemId, error.overview.executionPreflight?.discussionKey)
        .then((path) => window.location.assign(path))
        .catch((failure: Error) => message.error(failure.message || i18n.t('workitem:executionApproval.openFailed')));
    } }, i18n.t('workitem:executionApproval.review')),
  });
  return true;
}
