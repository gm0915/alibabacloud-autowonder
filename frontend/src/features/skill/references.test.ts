import { describe, expect, it } from 'vitest';
import {
  buildAgentEditLink,
  deriveAgentReferenceState,
  hasOnlineReference,
  isConsistentSkillReferencesResult,
  isValidSkillReferencesResult,
  normalizeSkillReferences,
  parseDecimalId,
} from './references';
import type { SkillReferencesResult } from './api';

describe('skill reference helpers', () => {
  it('parses only canonical positive decimal ids', () => {
    expect(parseDecimalId('1024')).toBe(1024);
    expect(parseDecimalId(42)).toBe(42);
    expect(parseDecimalId('')).toBeNull();
    expect(parseDecimalId('0')).toBeNull();
    expect(parseDecimalId('-1')).toBeNull();
    expect(parseDecimalId('01')).toBeNull();
    expect(parseDecimalId('1.5')).toBeNull();
    expect(parseDecimalId('9007199254740993')).toBeNull();
    expect(parseDecimalId(null)).toBeNull();
  });

  it('builds the agent edit deep link only for safe decimal ids', () => {
    expect(buildAgentEditLink('1024', 10002, 7))
      .toBe('/agents/1024/edit?workspaceId=10002&skillId=7#capability');
    expect(buildAgentEditLink('01024', 10002, 7)).toBeNull();
    expect(buildAgentEditLink('abc', 10002, 7)).toBeNull();
    expect(buildAgentEditLink('9007199254740993', 10002, 7)).toBeNull();
    expect(buildAgentEditLink('1024', 0, 7)).toBeNull();
    expect(buildAgentEditLink('1024', 10002, 0)).toBeNull();
    expect(buildAgentEditLink('1024', undefined, 7)).toBeNull();
  });

  it('validates the references response envelope and agent count consistency', () => {
    expect(isValidSkillReferencesResult({ skillId: '1', agentCount: 0, agents: [] })).toBe(true);
    expect(isValidSkillReferencesResult(null)).toBe(false);
    expect(isValidSkillReferencesResult({ skillId: '1', agentCount: 1, agents: null })).toBe(false);
    expect(isValidSkillReferencesResult({ skillId: '1', agentCount: '1', agents: [] })).toBe(false);
    expect(isValidSkillReferencesResult({ skillId: '1', agentCount: -1, agents: [] })).toBe(false);
    expect(isValidSkillReferencesResult({ skillId: '1', agentCount: 1.5, agents: [] })).toBe(false);

    const singleAgent = {
      agentId: '1024',
      agentName: '需求分析师',
      editingStatus: null,
      references: [{ source: 'ONLINE', versionNo: 3 }],
    };
    expect(isConsistentSkillReferencesResult({ skillId: '7', agentCount: 1, agents: [singleAgent] })).toBe(true);
    expect(isConsistentSkillReferencesResult({ skillId: '7', agentCount: 2, agents: [] })).toBe(false);
    expect(isConsistentSkillReferencesResult({ skillId: '7', agentCount: 0, agents: [singleAgent] })).toBe(false);
    expect(isConsistentSkillReferencesResult({ skillId: '7', agentCount: 1, agents: [{ agentId: '1024', references: [] }] })).toBe(false);
  });

  it('normalizes groups by agent, dedupes versions, orders online first and sorts by agent id', () => {
    const result: SkillReferencesResult = {
      skillId: '7',
      agentCount: 99,
      agents: [
        {
          agentId: '2048',
          agentName: '同名员工',
          editingStatus: null,
          references: [{ source: 'DRAFT', versionNo: 4 }, { source: 'ONLINE', versionNo: 3 }],
        },
        {
          agentId: '1024',
          agentName: '  ',
          editingStatus: 'DRAFT',
          references: [
            { source: 'ONLINE', versionNo: 1 },
            { source: 'ONLINE', versionNo: 1 },
            { source: 'PENDING_REVIEW', versionNo: null },
            { source: 'UNKNOWN' as never, versionNo: 9 },
          ],
        },
        {
          agentId: '2048',
          agentName: '',
          editingStatus: 'DRAFT',
          references: [{ source: 'ONLINE', versionNo: 3 }, { source: 'DRAFT', versionNo: 4 }],
        },
        { agentId: '3072', agentName: '空引用', editingStatus: null, references: [] },
      ],
    };

    const normalized = normalizeSkillReferences(result);

    expect(normalized.map((agent) => agent.agentId)).toEqual(['1024', '2048']);
    expect(normalized[0].agentName).toBeNull();
    expect(normalized[0].editingStatus).toBe('DRAFT');
    expect(normalized[0].references).toEqual([
      { source: 'ONLINE', versionNo: 1 },
      { source: 'PENDING_REVIEW', versionNo: null },
    ]);
    expect(normalized[1].agentName).toBe('同名员工');
    expect(normalized[1].editingStatus).toBe('DRAFT');
    expect(normalized[1].references).toEqual([
      { source: 'ONLINE', versionNo: 3 },
      { source: 'DRAFT', versionNo: 4 },
    ]);
  });

  it('derives action and lock states for every reference matrix branch', () => {
    const stateOf = (editingStatus: string | null, references: SkillReferencesResult['agents'][number]['references']) => {
      const [agent] = normalizeSkillReferences({
        skillId: '7',
        agentCount: 1,
        agents: [{ agentId: '1', agentName: 'A', editingStatus, references }],
      });
      return deriveAgentReferenceState(agent);
    };

    expect(stateOf('DRAFT', [{ source: 'DRAFT', versionNo: 2 }])).toMatchObject({
      action: 'configure', lockedPending: false, unknownState: false, unbound: false,
    });
    expect(stateOf(null, [{ source: 'ONLINE', versionNo: 1 }])).toMatchObject({
      action: 'configure', lockedPending: false, unbound: false,
    });
    expect(stateOf('DRAFT', [{ source: 'ONLINE', versionNo: 1 }, { source: 'DRAFT', versionNo: 2 }])).toMatchObject({
      action: 'configure', unbound: false,
    });
    expect(stateOf('DRAFT', [{ source: 'ONLINE', versionNo: 1 }])).toMatchObject({
      action: 'reviewDraft', unbound: true,
    });
    expect(stateOf('PENDING_REVIEW', [{ source: 'ONLINE', versionNo: 1 }, { source: 'PENDING_REVIEW', versionNo: 2 }])).toMatchObject({
      action: null, lockedPending: true, unbound: false,
    });
    expect(stateOf('PENDING_REVIEW', [{ source: 'ONLINE', versionNo: 1 }])).toMatchObject({
      action: null, lockedPending: true, unbound: true,
    });
    expect(stateOf('APPROVED', [{ source: 'ONLINE', versionNo: 1 }])).toMatchObject({
      action: null, lockedPending: false, unknownState: true, unbound: false,
    });
    expect(hasOnlineReference({ agentId: '1', references: [{ source: 'ONLINE', versionNo: 1 }] })).toBe(true);
    expect(hasOnlineReference({ agentId: '1', references: [{ source: 'DRAFT', versionNo: 1 }] })).toBe(false);
    expect(hasOnlineReference(undefined)).toBe(false);
  });
});
