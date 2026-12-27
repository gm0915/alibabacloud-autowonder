import { describe, expect, it } from 'vitest';
import { i18n } from '@/shared/i18n';
import {
  buildChecklistPreview,
  buildPolicyPreview,
  formatApproverNames,
  type PreviewApproval,
} from './stepPreviewModel';

const zh = i18n.getFixedT('zh-CN', 'sdlc');
const en = i18n.getFixedT('en-US', 'sdlc');

function approval(overrides: Partial<PreviewApproval> = {}): PreviewApproval {
  return {
    includeCreator: false,
    userIds: [],
    identityTags: [],
    isEmpty: true,
    ...overrides,
  };
}

describe('buildChecklistPreview', () => {
  it('marks bad JSON and invalid item structures as invalid with configured badge', () => {
    const badJson = buildChecklistPreview('{bad', '{"checklistRequired":true}');
    expect(badJson).toEqual({
      invalid: true, legacy: false, items: [], count: 0, gateOn: true, badge: { kind: 'configured' },
    });

    const invalidItem = buildChecklistPreview(JSON.stringify([{ id: 'a', text: 't', allowNotApplicable: true }]), null);
    expect(invalidItem.invalid).toBe(true);
    expect(invalidItem.badge).toEqual({ kind: 'configured' });
    expect(invalidItem.gateOn).toBe(false);
  });

  it('keeps gate off when gatePolicyJson is empty or invalid', () => {
    const raw = JSON.stringify([{ id: 'a', text: 't' }]);
    expect(buildChecklistPreview(raw, undefined).gateOn).toBe(false);
    expect(buildChecklistPreview(raw, 'not-json').gateOn).toBe(false);
    expect(buildChecklistPreview(raw, '{"checklistRequired":false}').gateOn).toBe(false);
  });

  it('counts checklist items only and excludes exceptions from the count', () => {
    const vm = buildChecklistPreview(JSON.stringify([
      { id: 'a', text: 'first', allowNotApplicable: true, notApplicableWhen: 'condition' },
      { id: 'b', text: 'second' },
    ]), '{"checklistRequired":true}');
    expect(vm.invalid).toBe(false);
    expect(vm.legacy).toBe(false);
    expect(vm.count).toBe(2);
    expect(vm.badge).toEqual({ kind: 'count', count: 2 });
    expect(vm.gateOn).toBe(true);
    expect(vm.items[0].notApplicableWhen).toBe('condition');
    expect(vm.items[1].allowNotApplicable).toBe(false);
  });

  it('assigns legacy ids to plain-text arrays and marks legacy hint', () => {
    const vm = buildChecklistPreview('["first","second"]', '{"checklistRequired":true}');
    expect(vm.invalid).toBe(false);
    expect(vm.legacy).toBe(true);
    expect(vm.count).toBe(2);
    expect(vm.items.map(item => item.id)).toEqual(['cl_0', 'cl_1']);
    expect(vm.badge).toEqual({ kind: 'count', count: 2 });
    expect(vm.gateOn).toBe(true);
  });

  it('falls back to configured badge for an empty checklist array', () => {
    const vm = buildChecklistPreview('[]', null);
    expect(vm.invalid).toBe(false);
    expect(vm.legacy).toBe(false);
    expect(vm.count).toBe(0);
    expect(vm.badge).toEqual({ kind: 'configured' });
  });
});

describe('buildPolicyPreview', () => {
  it('flags invalid JSON, non-objects, and strict schema violations as invalid', () => {
    for (const raw of ['{bad', '[]', '{"gitDelivery":{}}', '{"requiredArtifacts":"evidence/"}']) {
      const vm = buildPolicyPreview(raw);
      expect(vm.invalid).toBe(true);
      expect(vm.rules).toEqual([]);
      expect(vm.extra).toEqual([]);
      expect(vm.count).toBe(0);
      expect(vm.badge).toEqual({ kind: 'configured' });
    }
  });

  it('returns a configured empty model for empty objects and disabled or checklist-only keys', () => {
    for (const raw of ['{}', '{"checklistRequired":true}', '{"humanApprovalRequired":false,"askWhenUnclear":false}']) {
      const vm = buildPolicyPreview(raw);
      expect(vm.invalid).toBe(false);
      expect(vm.rules).toEqual([]);
      expect(vm.extra).toEqual([]);
      expect(vm.count).toBe(0);
      expect(vm.badge).toEqual({ kind: 'configured' });
    }
  });

  it('builds all enabled rules in fixed order with normalized command, git, and approval values', () => {
    const vm = buildPolicyPreview(JSON.stringify({
      checklistRequired: true,
      requiredArtifacts: ['evidence/'],
      verificationCommands: [
        { argv: ['npm', 'run', 'test'], timeoutSeconds: 600, whenChecklistItem: 'all-increments', cwd: '/repo' },
        { argv: ['echo', 'ok'] },
      ],
      gitDelivery: {
        repositories: ['auto-wonder', 'other'],
        branch: 'SOURCE_DELIVERY',
        branchPattern: 'release/*',
        requireRemoteHead: true,
      },
      humanApprovalRequired: true,
      humanApprovers: { includeCreator: true, userIds: [10231], identityTags: ['后端'] },
      askWhenUnclear: true,
      passCriteria: '全部通过',
      reviewRequired: false,
      extraObject: { nested: [1, 2] },
      askWhenUnclearGuidance: 'legacy guidance',
    }));

    expect(vm.invalid).toBe(false);
    expect(vm.rules.map(rule => rule.key)).toEqual(['artifacts', 'commands', 'git', 'approval', 'ask']);
    expect(vm.rules[0]).toEqual({ key: 'artifacts', artifacts: ['evidence/'] });
    expect(vm.rules[1]).toEqual({
      key: 'commands',
      commands: [
        { command: 'npm run test', timeoutSeconds: 600, whenChecklistItem: 'all-increments' },
        { command: 'echo ok' },
      ],
    });
    expect(vm.rules[2]).toEqual({
      key: 'git',
      git: {
        scope: 'repositories',
        repoCount: 2,
        branch: 'SOURCE_DELIVERY',
        branchPattern: 'release/*',
        requireRemoteHead: true,
      },
    });
    expect(vm.rules[3]).toEqual({
      key: 'approval',
      approval: { includeCreator: true, userIds: [10231], identityTags: ['后端'], isEmpty: false },
    });
    expect(vm.rules[4]).toEqual({ key: 'ask' });
    expect(vm.extra).toEqual([
      { key: 'passCriteria', value: '全部通过' },
      { key: 'reviewRequired', value: 'false' },
      { key: 'extraObject', value: '{"nested":[1,2]}' },
    ]);
    expect(vm.count).toBe(8);
    expect(vm.badge).toEqual({ kind: 'count', count: 8 });
  });

  it('maps gitDelivery CHANGED scope with defaults', () => {
    const vm = buildPolicyPreview(JSON.stringify({
      gitDelivery: { scope: 'CHANGED', branch: 'CURRENT' },
    }));
    expect(vm.rules).toEqual([{
      key: 'git',
      git: {
        scope: 'CHANGED',
        repoCount: 0,
        branch: 'CURRENT',
        branchPattern: '',
        requireRemoteHead: false,
      },
    }]);
    expect(vm.count).toBe(1);
    expect(vm.badge).toEqual({ kind: 'count', count: 1 });
  });

  it('computes approval emptiness from creator, userIds, and identityTags', () => {
    const cases = [
      [{ humanApprovalRequired: true }, true],
      [{ humanApprovalRequired: true, humanApprovers: { includeCreator: true } }, false],
      [{ humanApprovalRequired: true, humanApprovers: { userIds: [1] } }, false],
      [{ humanApprovalRequired: true, humanApprovers: { identityTags: ['tag'] } }, false],
    ] as const;
    for (const [policy, isEmpty] of cases) {
      const vm = buildPolicyPreview(JSON.stringify(policy));
      expect(vm.rules).toHaveLength(1);
      expect(vm.rules[0].key).toBe('approval');
      if (vm.rules[0].key === 'approval') expect(vm.rules[0].approval.isEmpty).toBe(isEmpty);
    }
  });

  it('keeps only extra keys when no rule is enabled', () => {
    const vm = buildPolicyPreview('{"passCriteria":"only extra"}');
    expect(vm.invalid).toBe(false);
    expect(vm.rules).toEqual([]);
    expect(vm.extra).toEqual([{ key: 'passCriteria', value: 'only extra' }]);
    expect(vm.count).toBe(1);
    expect(vm.badge).toEqual({ kind: 'count', count: 1 });
  });
});

describe('formatApproverNames', () => {
  const members = new Map<number, string>([[10231, '张三']]);

  it('falls back to the work item creator when approvers are empty', () => {
    expect(formatApproverNames(approval(), members, zh)).toBe('工单创建人');
    expect(formatApproverNames(approval(), members, en)).toBe('Work item creator');
  });

  it('orders tags, member display names with user id fallback, then creator', () => {
    const names = formatApproverNames(approval({
      includeCreator: true,
      userIds: [10231, 10402],
      identityTags: ['后端', '全栈'],
      isEmpty: false,
    }), members, zh);
    expect(names).toBe('标签:后端 · 标签:全栈 · 张三 · 用户 10402 · 创建人');
  });

  it('omits creator and tags when absent in English', () => {
    expect(formatApproverNames(approval({ userIds: [10231], isEmpty: false }), members, en)).toBe('张三');
    expect(formatApproverNames(approval({ userIds: [10402], isEmpty: false }), members, en)).toBe('User 10402');
  });

  it('keeps member name map entries with nickname values intact', () => {
    const local = new Map<number, string>([[1, '李四'], [2, '王五']]);
    expect(formatApproverNames(approval({ userIds: [1, 2], isEmpty: false }), local, zh)).toBe('李四 · 王五');
  });
});
