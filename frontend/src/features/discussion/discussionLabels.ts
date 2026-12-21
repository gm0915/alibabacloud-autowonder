import type { TFunction } from 'i18next';
import type { ApprovalOverview } from './api';

const SYSTEM_EVENT_LABELS = {
  'discussion.created': 'events.discussionCreated',
  'discussion.participant.invited': 'events.participantInvited',
  'discussion.participant.removed': 'events.participantRemoved',
  'discussion.proposal.adopted': 'events.proposalAdopted',
  'approval.round.opened': 'events.roundOpened',
  'approval.round.changes_requested': 'events.changesRequested',
  'approval.round.rejected': 'events.roundRejected',
  'approval.round.approved': 'events.roundApproved',
  'approval.grant.revoked': 'events.grantRevoked',
} as const;

const APPROVAL_STATUS_LABELS = {
  PENDING: 'approval.statuses.pending',
  APPROVED: 'approval.statuses.approved',
  REJECTED: 'approval.statuses.rejected',
  CHANGES_REQUESTED: 'approval.statuses.changesRequested',
  CANCELED: 'approval.statuses.canceled',
  ACTIVE: 'approval.statuses.active',
  STALE: 'approval.statuses.stale',
  EXPIRED: 'approval.statuses.expired',
  REVOKED: 'approval.statuses.revoked',
} as const;

const APPROVAL_RULE_LABELS = {
  ANY: 'rules.any',
  N_OF_M: 'rules.nOfM',
  ALL: 'rules.all',
} as const;

/** Persisted event keys carry translation intent only for explicitly typed system messages. */
export function discussionMessageLabel(
  message: { senderType: string; content: string | null }, t: TFunction<'discussion'>,
): string {
  if (message.senderType !== 'SYSTEM') return message.content ?? '';
  if (message.content === null) return t('systemEvent');
  if (!Object.prototype.hasOwnProperty.call(SYSTEM_EVENT_LABELS, message.content)) return message.content;
  return t(SYSTEM_EVENT_LABELS[message.content as keyof typeof SYSTEM_EVENT_LABELS]);
}

export function localAgentLabel(type: string, owner: string | number, t: TFunction<'discussion'>) {
  if (type !== 'LOCAL_CODEX' && type !== 'LOCAL_QODER') return undefined;
  return t('localAgent.sender', { client: t(type === 'LOCAL_CODEX' ? 'localAgent.codex' : 'localAgent.qoder'), owner });
}

export function approvalStatusLabel(status: string, t: TFunction<'discussion'>): string {
  return Object.prototype.hasOwnProperty.call(APPROVAL_STATUS_LABELS, status)
    ? t(APPROVAL_STATUS_LABELS[status as keyof typeof APPROVAL_STATUS_LABELS]) : status;
}

export function approvalRuleLabel(rule: string, t: TFunction<'discussion'>): string {
  return Object.prototype.hasOwnProperty.call(APPROVAL_RULE_LABELS, rule)
    ? t(APPROVAL_RULE_LABELS[rule as keyof typeof APPROVAL_RULE_LABELS]) : rule;
}

/** ACTIVE is historical storage state; the current overview determines whether it still authorizes execution. */
export function hasCurrentApprovalGrant(overview: ApprovalOverview | null, discussionOpen: boolean, now = Date.now()): boolean {
  if (overview?.executionPreflight) return discussionOpen && overview.executionPreflight.enabled && overview.executionPreflight.allowed;
  if (!overview?.grant || !overview.policy || !discussionOpen || !overview.chief.ready || overview.canSubmit === true) return false;
  const { grant, round, policy, spec } = overview;
  return grant.status === 'ACTIVE' && (grant.expiresAt == null || grant.expiresAt > now)
    && grant.policyVersion === policy.version && round?.status === 'APPROVED'
    && round.policyVersion === policy.version && spec != null && round.specId === spec.id
    && grant.specDigest === spec.contentDigest;
}
