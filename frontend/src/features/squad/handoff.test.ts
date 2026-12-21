import { describe, expect, it } from 'vitest';
import {
  assignRoleCodes,
  buildPlanPreview,
  cleanNote,
  handoffLine,
  handoffTextFor,
  MAX_ROLE_CODE_LENGTH,
  roleCodePrefix,
  roleCodeSuffix,
} from './handoff';
import type { InitialPlan, PlanRole } from './api';

describe('roleCodePrefix', () => {
  it('uses word initials for latin names', () => {
    expect(roleCodePrefix('AutoWonder')).toBe('AW');
    expect(roleCodePrefix('auto-wonder')).toBe('AW');
    expect(roleCodePrefix('Dev Team')).toBe('DT');
    expect(roleCodePrefix(' Team123Ops ')).toBe('TO');
  });

  it('uses pinyin initials for chinese and mixed names', () => {
    expect(roleCodePrefix('研发小队')).toBe('YFXD');
    expect(roleCodePrefix('研发Team')).toBe('YFT');
    expect(roleCodePrefix('研发2T')).toBe('YFT');
  });

  it('falls back to SQUAD when nothing usable remains', () => {
    expect(roleCodePrefix('')).toBe('SQUAD');
    expect(roleCodePrefix('   ')).toBe('SQUAD');
    expect(roleCodePrefix('🚀 & 123')).toBe('SQUAD');
    expect(roleCodePrefix(undefined as unknown as string)).toBe('SQUAD');
  });
});

describe('roleCodeSuffix', () => {
  it('keeps upper latin and digits and converts chinese to pinyin initials', () => {
    expect(roleCodeSuffix('CR')).toBe('CR');
    expect(roleCodeSuffix('QA')).toBe('QA');
    expect(roleCodeSuffix(' Dev ')).toBe('DEV');
    expect(roleCodeSuffix('Dev 2')).toBe('DEV2');
    expect(roleCodeSuffix('代码评审')).toBe('DMPS');
    expect(roleCodeSuffix('CR评审')).toBe('CRPS');
    expect(roleCodeSuffix(' QA 工程师 ')).toBe('QAGCS');
  });

  it('falls back to ROLE when nothing usable remains', () => {
    expect(roleCodeSuffix('🚀 & !')).toBe('ROLE');
    expect(roleCodeSuffix('')).toBe('ROLE');
    expect(roleCodeSuffix(undefined as unknown as string)).toBe('ROLE');
  });
});

describe('assignRoleCodes', () => {
  it('prefixes codes and deduplicates within the batch', () => {
    expect(assignRoleCodes('AutoWonder', ['CR', 'QA', 'Dev'])).toEqual(['AW_CR', 'AW_QA', 'AW_DEV']);
    expect(assignRoleCodes('AutoWonder', ['CR', 'CR', 'CR'])).toEqual(['AW_CR', 'AW_CR2', 'AW_CR3']);
  });

  it('truncates long codes to the column limit and reserves numeric suffixes', () => {
    const squad = 'a '.repeat(30);
    const role = 'X'.repeat(60);
    const codes = assignRoleCodes(squad, [role, role]);
    expect(codes[0]).toHaveLength(MAX_ROLE_CODE_LENGTH);
    expect(codes[1]).toHaveLength(MAX_ROLE_CODE_LENGTH);
    expect(codes[1].endsWith('2')).toBe(true);
    expect(codes[0]).not.toBe(codes[1]);

    const extreme = assignRoleCodes('a '.repeat(63), ['CR', 'CR']);
    expect(extreme[0]).toBe('A'.repeat(63) + '_');
    expect(extreme[1]).toHaveLength(MAX_ROLE_CODE_LENGTH);
    expect(extreme[1].endsWith('2')).toBe(true);

    const nearlyFull = assignRoleCodes('a '.repeat(62), ['CR', 'CR']);
    expect(nearlyFull[0]).toHaveLength(MAX_ROLE_CODE_LENGTH);
    expect(nearlyFull[1]).toHaveLength(MAX_ROLE_CODE_LENGTH);
    expect(nearlyFull[1].endsWith('2')).toBe(true);
  });
});

describe('cleanNote', () => {
  it('trims whitespace and trailing punctuation', () => {
    expect(cleanNote(null)).toBe('');
    expect(cleanNote('   ')).toBe('');
    expect(cleanNote(' 。，')).toBe('');
    expect(cleanNote('  CR通过后交接。 ')).toBe('CR通过后交接');
    expect(cleanNote('CR通过后交接，；：！？、 ')).toBe('CR通过后交接');
    expect(cleanNote('A，B')).toBe('A，B');
  });
});

describe('handoff text', () => {
  const roles: PlanRole[] = [
    { name: 'CR', duty: 'review', steps: [] },
    { name: 'QA', duty: 'verify', steps: [] },
    { name: 'Dev', duty: 'build', steps: [] },
  ];
  const codes = ['AW_CR', 'AW_QA', 'AW_DEV'];

  it('formats single edges with and without notes', () => {
    expect(handoffLine({ from: 0, to: 1, note: 'CR通过后交接' }, roles, codes))
      .toBe('CR通过后交接，交接给AW_QA(QA)');
    expect(handoffLine({ from: 0, to: 1, note: 'CR通过后交接。' }, roles, codes))
      .toBe('CR通过后交接，交接给AW_QA(QA)');
    expect(handoffLine({ from: 0, to: 1, note: '' }, roles, codes)).toBe('交接给AW_QA(QA)');
    expect(handoffLine({ from: 0, to: 1, note: 'CR通过后交接给QA' }, roles, codes))
      .toBe('CR通过后交接给QA，交接给AW_QA(QA)');
  });

  it('joins multiple outgoing edges in request order and ignores incoming edges', () => {
    const edges = [
      { from: 0, to: 1, note: '通过' },
      { from: 1, to: 2, note: '测试不通过' },
      { from: 0, to: 2, note: '退回修改' },
    ];
    expect(handoffTextFor(0, roles, edges, codes))
      .toBe('通过，交接给AW_QA(QA)\n退回修改，交接给AW_DEV(Dev)');
    expect(handoffTextFor(1, roles, edges, codes)).toBe('测试不通过，交接给AW_DEV(Dev)');
    expect(handoffTextFor(2, roles, edges, codes)).toBeNull();
  });

  it('trims target names from the roles list', () => {
    const trimmedRoles = [{ name: 'CR', duty: '', steps: [] }, { name: '  QA  ', duty: '', steps: [] }];
    expect(handoffTextFor(0, trimmedRoles, [{ from: 0, to: 1, note: '' }], ['AW_CR', 'AW_QA2']))
      .toBe('交接给AW_QA2(QA)');
  });
});

describe('buildPlanPreview', () => {
  it('builds role codes, last-step names and auto handoff steps', () => {
    const plan: Pick<InitialPlan, 'roles' | 'edges'> = {
      roles: [
        { name: 'CR', duty: 'review', steps: ['分析', '评审'] },
        { name: 'QA', duty: 'verify', steps: [] },
        { name: 'Dev', duty: 'build', steps: [] },
      ],
      edges: [
        { from: 0, to: 1, note: '通过。' },
        { from: 0, to: 2, note: '' },
        { from: 1, to: 2, note: '测试不通过' },
      ],
    };
    const preview = buildPlanPreview(plan, 'AutoWonder');
    expect(preview[0]).toEqual({
      index: 0,
      roleCode: 'AW_CR',
      handoffStepName: '评审',
      handoffText: '通过，交接给AW_QA(QA)\n交接给AW_DEV(Dev)',
      autoHandoffStep: false,
    });
    expect(preview[1]).toEqual({
      index: 1,
      roleCode: 'AW_QA',
      handoffStepName: '交接',
      handoffText: '测试不通过，交接给AW_DEV(Dev)',
      autoHandoffStep: true,
    });
    expect(preview[2]).toEqual({
      index: 2,
      roleCode: 'AW_DEV',
      handoffStepName: null,
      handoffText: null,
      autoHandoffStep: false,
    });
  });

  it('references deduplicated codes from handoff targets', () => {
    const plan: Pick<InitialPlan, 'roles' | 'edges'> = {
      roles: [
        { name: 'CR', duty: '', steps: [] },
        { name: 'CR', duty: '', steps: [] },
        { name: 'QA', duty: '', steps: [] },
      ],
      edges: [{ from: 0, to: 1, note: '' }],
    };
    const preview = buildPlanPreview(plan, 'AutoWonder');
    expect(preview.map(item => item.roleCode)).toEqual(['AW_CR', 'AW_CR2', 'AW_QA']);
    expect(preview[0].handoffText).toBe('交接给AW_CR2(CR)');
  });
});
