import { describe, expect, it } from 'vitest';
import { i18n } from '@/shared/i18n';
import type { ApprovalOverview } from './api';
import { approvalRuleLabel, approvalStatusLabel, discussionMessageLabel, hasCurrentApprovalGrant } from './discussionLabels';

const zh = i18n.getFixedT('zh-CN', 'discussion');
const en = i18n.getFixedT('en-US', 'discussion');

function approvedOverview(): ApprovalOverview {
  const chief = { ready: true, agentId: 3, executorId: 4, reason: null };
  const grant = { id: 9, status: 'ACTIVE', policyVersion: 2, specDigest: 'approved-content', expiresAt: 2000 };
  return { chief, policy: { version: 2, reason: null, modules: [], groups: [], chief }, canSubmit: false,
    round: { id: 20, roundNo: 1, status: 'APPROVED', policyVersion: 2, specId: 5, groups: [], grant },
    spec: { id: 5, specNo: 1, contentDigest: 'approved-content' }, grant, classification: null, discussionKey: 'key-a' };
}

describe('discussion semantic labels', () => {
  it('uses the server preflight over an apparently active historical grant', () => {
    const value = approvedOverview();
    expect(hasCurrentApprovalGrant({ ...value, executionPreflight: {
      enabled: true, allowed: false, reason: 'SPEC_CHANGED', discussionKey: 'key-a',
    } }, true, 1000)).toBe(false);
  });
  it('renders typed creation and approval events in both supported languages', () => {
    expect(discussionMessageLabel({ senderType: 'SYSTEM', content: 'discussion.created' }, zh)).toBe('讨论已创建');
    expect(discussionMessageLabel({ senderType: 'SYSTEM', content: 'discussion.created' }, en)).toBe('Discussion created');
    expect(discussionMessageLabel({ senderType: 'SYSTEM', content: 'approval.round.opened' }, zh)).toBe('已发起新一轮执行审批');
    expect(discussionMessageLabel({ senderType: 'SYSTEM', content: 'approval.round.approved' }, en)).toBe('Execution approval passed');
  });

  it('preserves human, Chief and unknown system content even when it resembles an event key', () => {
    for (const t of [zh, en]) {
      expect(discussionMessageLabel({ senderType: 'HUMAN', content: 'discussion.created' }, t)).toBe('discussion.created');
      expect(discussionMessageLabel({ senderType: 'CHIEF', content: 'approval.round.approved' }, t)).toBe('approval.round.approved');
      expect(discussionMessageLabel({ senderType: 'SYSTEM', content: 'discussion.future_event' }, t)).toBe('discussion.future_event');
      expect(discussionMessageLabel({ senderType: 'SYSTEM', content: 'toString' }, t)).toBe('toString');
      expect(discussionMessageLabel({ senderType: 'SYSTEM', content: 'Original event detail' }, t)).toBe('Original event detail');
    }
  });

  it('uses finite semantic mappings for approval statuses and rules, preserving unknown protocol values', () => {
    expect(approvalStatusLabel('APPROVED', zh)).toBe('已通过');
    expect(approvalStatusLabel('ACTIVE', en)).toBe('Active');
    expect(approvalStatusLabel('PENDING', en)).toBe('Pending review');
    expect(approvalStatusLabel('CUSTOM_STATUS', zh)).toBe('CUSTOM_STATUS');
    expect(approvalRuleLabel('ANY', zh)).toBe('任意一人通过');
    expect(approvalRuleLabel('N_OF_M', en)).toBe('At least the required votes');
    expect(approvalRuleLabel('ALL', en)).toBe('All approvers');
    expect(approvalRuleLabel('CUSTOM_RULE', zh)).toBe('CUSTOM_RULE');
  });
});

describe('current approval display', () => {
  it('recognizes a current approved snapshot, but not an ACTIVE historical record requiring review', () => {
    const overview = approvedOverview();
    expect(hasCurrentApprovalGrant(overview, true, 1000)).toBe(true);
    expect(hasCurrentApprovalGrant({ ...overview, canSubmit: true }, true, 1000)).toBe(false);
  });

  it('does not infer valid approval from canSubmit=false for an initial pending round without a grant', () => {
    const overview = approvedOverview();
    expect(hasCurrentApprovalGrant({ ...overview, grant: null,
      round: { ...overview.round!, status: 'PENDING', grant: null } }, true, 1000)).toBe(false);
  });

  it('checks the current policy, Chief, lifecycle, expiry and frozen input before showing green', () => {
    const overview = approvedOverview();
    expect(hasCurrentApprovalGrant({ ...overview, policy: { ...overview.policy!, version: 3 } }, true, 1000)).toBe(false);
    expect(hasCurrentApprovalGrant({ ...overview, chief: { ...overview.chief, ready: false } }, true, 1000)).toBe(false);
    expect(hasCurrentApprovalGrant(overview, false, 1000)).toBe(false);
    expect(hasCurrentApprovalGrant(overview, true, 2000)).toBe(false);
    expect(hasCurrentApprovalGrant({ ...overview, spec: { ...overview.spec!, contentDigest: 'changed-input' } }, true, 1000)).toBe(false);
  });
});
