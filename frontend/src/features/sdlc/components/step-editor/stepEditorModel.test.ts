import { describe, expect, it } from 'vitest';
import {
  applyRawJson, approverDraftFromTokens, approverTokensFromDraft, buildInitialState, buildStepPayload,
  checklistGateWarnings, createDefaultPolicy, isChecklistConfigured, isPolicyConfigured, nextChecklistId,
  parseBatchLines, parseChecklistStrict, parsePolicyJsonForEditor, parsePolicyStrict,
  rawJsonTexts, serializeChecklist, serializeGatePolicy, serializeStateSnapshot, validateStepEditor,
  type ChecklistDraftItem, type GatePolicyDraft, type StepEditorState,
} from './stepEditorModel';

function baseState(overrides: Partial<StepEditorState> = {}): StepEditorState {
  return {
    name: 'Step',
    kind: 'analysis',
    required: true,
    instructionMd: 'Do it',
    timeout: '',
    retry: '',
    checklist: [],
    policy: createDefaultPolicy(),
    ...overrides,
  };
}

function policy(overrides: Partial<GatePolicyDraft> = {}): GatePolicyDraft {
  return { ...createDefaultPolicy(), ...overrides };
}

describe('buildInitialState', () => {
  it('builds create defaults with analysis kind and no rules', () => {
    const initial = buildInitialState(null);
    expect(initial.state).toEqual({
      name: '', kind: 'analysis', required: true, instructionMd: '', timeout: '', retry: '',
      checklist: [], policy: createDefaultPolicy(),
    });
    expect(initial.warnings).toEqual([]);
    expect(initial.rawFixRequired).toBe(false);
  });

  it('maps existing step fields and null JSON to empty structures', () => {
    const initial = buildInitialState({
      name: 'Review', kind: null, required: false, instructionMd: 'Check', timeoutSeconds: 600,
      retryBudget: 0, checklistJson: null, gatePolicyJson: null,
    });
    expect(initial.state.name).toBe('Review');
    expect(initial.state.kind).toBe('');
    expect(initial.state.required).toBe(false);
    expect(initial.state.timeout).toBe('600');
    expect(initial.state.retry).toBe('0');
    expect(initial.state.checklist).toEqual([]);
    expect(initial.state.policy).toEqual(createDefaultPolicy());
    expect(initial.rawFixRequired).toBe(false);
  });

  it('converts legacy string checklist items with index ids and emits a warning', () => {
    const initial = buildInitialState({ checklistJson: '["first","second"]' });
    expect(initial.state.checklist.map(item => ({ id: item.id, text: item.text }))).toEqual([
      { id: 'cl_0', text: 'first' },
      { id: 'cl_1', text: 'second' },
    ]);
    expect(initial.warnings).toEqual([{ code: 'legacyChecklist' }]);
    expect(initial.rawFixRequired).toBe(false);
  });

  it('keeps recognizable checklist items and marks invalid JSON for raw fixes', () => {
    const invalidJson = buildInitialState({ checklistJson: '{bad' });
    expect(invalidJson.rawFixRequired).toBe(true);
    expect(invalidJson.warnings).toEqual([{ code: 'invalidChecklistJson' }]);
    expect(invalidJson.rawOverride.checklist).toBe('{bad');
    expect(invalidJson.state.checklist).toEqual([]);

    const nonArray = buildInitialState({ checklistJson: '{"id":"a"}' });
    expect(nonArray.rawFixRequired).toBe(true);

    const mixed = buildInitialState({ checklistJson: JSON.stringify([
      'legacy',
      { id: 'ok', text: 'valid', foo: 'bar' },
      { id: 'bad', text: '' },
      { id: 'badType', text: 'x', allowNotApplicable: 'yes' },
      { id: 'badCond', text: 'x', allowNotApplicable: true, notApplicableWhen: '  ' },
      { id: 'ok', text: 'duplicate' },
      '   ',
      'after',
    ]) });
    expect(mixed.rawFixRequired).toBe(true);
    expect(mixed.warnings).toContainEqual({ code: 'legacyChecklist' });
    expect(mixed.warnings).toContainEqual({ code: 'invalidChecklistJson' });
    expect(mixed.state.checklist.map(item => item.id)).toEqual(['cl_0', 'ok', 'cl_7']);
    expect(mixed.state.checklist[1].extra).toEqual({ foo: 'bar' });
  });

  it('treats empty legacy strings, duplicate derived ids and wrong exception types as invalid', () => {
    const emptyLegacy = buildInitialState({ checklistJson: JSON.stringify(['ok', '   ']) });
    expect(emptyLegacy.rawFixRequired).toBe(true);
    expect(emptyLegacy.state.checklist.map(item => item.text)).toEqual(['ok']);

    const duplicateDerived = buildInitialState({
      checklistJson: JSON.stringify([{ id: 'cl_1', text: 'object' }, 'legacy']),
    });
    expect(duplicateDerived.rawFixRequired).toBe(true);
    expect(duplicateDerived.state.checklist.map(item => item.id)).toEqual(['cl_1']);

    const wrongCondition = buildInitialState({
      checklistJson: JSON.stringify([{ id: 'a', text: 't', notApplicableWhen: 1 }]),
    });
    expect(wrongCondition.rawFixRequired).toBe(true);
    expect(wrongCondition.state.checklist).toEqual([]);
  });

  it('parses a full gate policy and preserves unknown keys', () => {
    const raw = JSON.stringify({
      checklistRequired: true,
      requiredArtifacts: ['evidence/'],
      verificationCommands: [
        { argv: ['npm', 'run', 'test'], cwd: 'frontend', timeoutSeconds: 900, whenChecklistItem: 'tests', extraCmd: 1 },
      ],
      gitDelivery: { repositories: ['auto-wonder'], branch: 'SOURCE_DELIVERY', branchPattern: 'release/*', requireRemoteHead: true },
      humanApprovalRequired: true,
      humanApprovers: { includeCreator: true, userIds: [2], identityTags: ['验收'] },
      askWhenUnclear: true,
      askWhenUnclearGuidance: 'old',
      passCriteria: 'all green',
      reviewRequired: true,
      requiredEvidence: ['x'],
      handoffWhenChecklistItem: 'tests',
      evidenceRequired: true,
    });
    const initial = buildInitialState({ gatePolicyJson: raw });
    const draft = initial.state.policy;
    expect(initial.rawFixRequired).toBe(false);
    expect(draft.checklistRequired).toBe(true);
    expect(draft.artifactsEnabled).toBe(true);
    expect(draft.requiredArtifacts).toEqual(['evidence/']);
    expect(draft.commandsEnabled).toBe(true);
    expect(draft.verificationCommands).toEqual([{
      command: 'npm run test', argv: ['npm', 'run', 'test'], cwd: 'frontend', timeout: '900', when: 'tests', extra: { extraCmd: 1 },
    }]);
    expect(draft.gitDeliveryEnabled).toBe(true);
    expect(draft.git).toEqual({
      scope: 'repositories', repositories: ['auto-wonder'], branch: 'SOURCE_DELIVERY',
      branchPattern: 'release/*', requireRemoteHead: true, extra: {},
    });
    expect(draft.humanApprovalRequired).toBe(true);
    expect(draft.humanApprovers).toEqual({ includeCreator: true, userIds: [2], identityTags: ['验收'], extra: {} });
    expect(draft.askWhenUnclear).toBe(true);
    expect(draft.extra).toEqual({
      passCriteria: 'all green', reviewRequired: true, requiredEvidence: ['x'],
      handoffWhenChecklistItem: 'tests', evidenceRequired: true,
    });
  });

  it('maps CHANGED git scope and absent approver key to empty approvers', () => {
    const initial = buildInitialState({
      gatePolicyJson: JSON.stringify({
        gitDelivery: { scope: 'CHANGED' },
        humanApprovalRequired: true,
      }),
    });
    expect(initial.state.policy.gitDeliveryEnabled).toBe(true);
    expect(initial.state.policy.git).toEqual({
      scope: 'CHANGED', repositories: [], branch: 'CURRENT', branchPattern: '', requireRemoteHead: false, extra: {},
    });
    expect(initial.state.policy.humanApprovers).toEqual({ includeCreator: false, userIds: [], identityTags: [], extra: {} });
  });

  it.each([
    ['syntax error', '{bad'],
    ['array root', '[]'],
    ['boolean type', JSON.stringify({ checklistRequired: 'yes' })],
    ['artifacts type', JSON.stringify({ requiredArtifacts: [''] })],
    ['commands type', JSON.stringify({ verificationCommands: {} })],
    ['command argv empty', JSON.stringify({ verificationCommands: [{ argv: [] }] })],
    ['command cwd type', JSON.stringify({ verificationCommands: [{ argv: ['a'], cwd: 1 }] })],
    ['command timeout type', JSON.stringify({ verificationCommands: [{ argv: ['a'], timeoutSeconds: 0 }] })],
    ['command when type', JSON.stringify({ verificationCommands: [{ argv: ['a'], whenChecklistItem: ' ' }] })],
    ['git type', JSON.stringify({ gitDelivery: [] })],
    ['git repos type', JSON.stringify({ gitDelivery: { repositories: [1] } })],
    ['git both targets', JSON.stringify({ gitDelivery: { repositories: ['a'], scope: 'CHANGED' } })],
    ['git missing target', JSON.stringify({ gitDelivery: { branch: 'CURRENT' } })],
    ['git branch enum', JSON.stringify({ gitDelivery: { scope: 'CHANGED', branch: 'MAIN' } })],
    ['git pattern type', JSON.stringify({ gitDelivery: { scope: 'CHANGED', branchPattern: 1 } })],
    ['git remote type', JSON.stringify({ gitDelivery: { scope: 'CHANGED', requireRemoteHead: 1 } })],
    ['approvers type', JSON.stringify({ humanApprovers: [] })],
    ['approvers creator type', JSON.stringify({ humanApprovers: { includeCreator: 'yes' } })],
    ['approvers userIds type', JSON.stringify({ humanApprovers: { userIds: [0] } })],
    ['approvers tags type', JSON.stringify({ humanApprovers: { identityTags: [''] } })],
  ])('marks invalid policy (%s) for raw fixes', (_label, raw) => {
    const parsed = parsePolicyJsonForEditor(raw);
    expect(parsed.invalid).toBe(true);
    expect(parsed.warnings).toEqual([{ code: 'invalidPolicyJson' }]);
    expect(parsed.policy).toEqual(createDefaultPolicy());
  });
});

describe('serializeChecklist', () => {
  it('writes id/text, preserves extra keys, and only emits exception keys when enabled', () => {
    const items: ChecklistDraftItem[] = [
      { id: ' a ', text: 'text', allowNotApplicable: false, notApplicableWhen: 'ignored', extra: { custom: 1 } },
      { id: 'b', text: 'text2', allowNotApplicable: true, notApplicableWhen: 'when only', extra: {} },
    ];
    expect(serializeChecklist(items)).toEqual([
      { custom: 1, id: 'a', text: 'text' },
      { id: 'b', text: 'text2', allowNotApplicable: true, notApplicableWhen: 'when only' },
    ]);
  });
});

describe('serializeGatePolicy', () => {
  it('returns only extra keys when no rules are enabled and drops askWhenUnclearGuidance', () => {
    const draft = policy({ extra: { passCriteria: 'ok', askWhenUnclearGuidance: 'drop me' } });
    expect(serializeGatePolicy(draft)).toEqual({ passCriteria: 'ok' });
  });

  it('serializes checklist required, artifacts, commands and git delivery', () => {
    const draft = policy({
      checklistRequired: true,
      artifactsEnabled: true,
      requiredArtifacts: [' evidence/ ', 'docs/design.md'],
      commandsEnabled: true,
      verificationCommands: [
        { command: 'npm run test', argv: ['npm', 'run', 'test'], cwd: ' frontend ', timeout: '900', when: 'tests', extra: { label: 't' } },
        { command: 'npm    run   test', argv: ['npm', 'run', 'test'], cwd: '', timeout: '', when: '', extra: {} },
        { command: String.raw`node -e "console.log(1)"`, argv: ['old'], cwd: '', timeout: '30', when: '', extra: {} },
      ],
      gitDeliveryEnabled: true,
      git: { scope: 'repositories', repositories: ['auto-wonder'], branch: 'SOURCE_DELIVERY', branchPattern: ' release/* ', requireRemoteHead: true, extra: {} },
    });
    expect(serializeGatePolicy(draft)).toEqual({
      checklistRequired: true,
      requiredArtifacts: ['evidence/', 'docs/design.md'],
      verificationCommands: [
        { argv: ['npm', 'run', 'test'], label: 't', cwd: 'frontend', timeoutSeconds: 900, whenChecklistItem: 'tests' },
        { argv: ['npm', 'run', 'test'] },
        { argv: ['node', '-e', '"console.log(1)"'], timeoutSeconds: 30 },
      ],
      gitDelivery: {
        repositories: ['auto-wonder'], branch: 'SOURCE_DELIVERY', branchPattern: 'release/*', requireRemoteHead: true,
      },
    });
  });

  it('serializes CHANGED git scope, omits empty commands, and wraps approvers per C5', () => {
    const draft = policy({
      commandsEnabled: true,
      verificationCommands: [],
      gitDeliveryEnabled: true,
      git: { scope: 'CHANGED', repositories: ['ignored'], branch: 'SOURCE_DELIVERY_OR_CURRENT', branchPattern: '', requireRemoteHead: false, extra: {} },
      humanApprovalRequired: true,
      humanApprovers: { includeCreator: true, userIds: [], identityTags: [], extra: {} },
      askWhenUnclear: true,
    });
    expect(serializeGatePolicy(draft)).toEqual({
      gitDelivery: { scope: 'CHANGED', branch: 'SOURCE_DELIVERY_OR_CURRENT' },
      humanApprovers: { includeCreator: true, userIds: [], identityTags: [] },
      humanApprovalRequired: true,
      askWhenUnclear: true,
    });

    const emptyApprovers = policy({ humanApprovalRequired: true });
    expect(serializeGatePolicy(emptyApprovers)).toEqual({ humanApprovalRequired: true });
  });
});

describe('validateStepEditor', () => {
  it('reports basic and checklist issues with edit keys', () => {
    const state = baseState({
      name: '  ',
      instructionMd: '',
      checklist: [
        { id: '', text: '', allowNotApplicable: false, notApplicableWhen: '', extra: {} },
        { id: 'dup', text: 'ok', allowNotApplicable: false, notApplicableWhen: '', extra: {} },
        { id: 'dup', text: 'ok2', allowNotApplicable: true, notApplicableWhen: ' ', extra: {} },
      ],
    });
    const issues = validateStepEditor(state);
    expect(issues).toEqual(expect.arrayContaining([
      { section: 'basic', target: 'name', code: 'nameRequired' },
      { section: 'basic', target: 'instruction', code: 'instructionRequired' },
      { section: 'checklist', target: 'text-0', code: 'itemTextRequired', params: { index: 1 }, editKey: 'text-0' },
      { section: 'checklist', target: 'id-0', code: 'itemIdRequired', params: { index: 1 }, editKey: 'id-0' },
      { section: 'checklist', target: 'id-1', code: 'itemIdDuplicate', params: { index: 2 }, editKey: 'id-1' },
      { section: 'checklist', target: 'id-2', code: 'itemIdDuplicate', params: { index: 3 }, editKey: 'id-2' },
      { section: 'checklist', target: 'cond-2', code: 'itemConditionRequired', params: { index: 3 }, editKey: 'cond-2' },
    ]));
  });

  it('reports rules and advanced issues', () => {
    const state = baseState({
      timeout: '0',
      retry: '-1',
      checklist: [{ id: 'item', text: 'ok', allowNotApplicable: false, notApplicableWhen: '', extra: {} }],
      policy: policy({
        artifactsEnabled: true,
        commandsEnabled: true,
        verificationCommands: [
          { command: ' ', argv: [], cwd: '', timeout: '1.5', when: 'missing', extra: {} },
        ],
        gitDeliveryEnabled: true,
      }),
    });
    const issues = validateStepEditor(state);
    expect(issues).toEqual(expect.arrayContaining([
      { section: 'rules', target: 'artifactInput', code: 'artifactsRequired' },
      { section: 'rules', target: 'cmd-text-0', code: 'commandRequired', params: { index: 1 } },
      { section: 'rules', target: 'cmd-timeout-0', code: 'commandTimeoutInvalid', params: { index: 1 } },
      { section: 'rules', target: 'cmd-when-0', code: 'commandWhenMissing', params: { index: 1 } },
      { section: 'rules', target: 'gitRepoTags', code: 'gitRepositoriesRequired' },
      { section: 'advanced', target: 'timeout', code: 'timeoutInvalid' },
      { section: 'advanced', target: 'retry', code: 'retryInvalid' },
    ]));

    const noCommands = baseState({ policy: policy({ commandsEnabled: true, verificationCommands: [] }) });
    expect(validateStepEditor(noCommands)).toContainEqual({ section: 'rules', target: 'commandFields', code: 'commandsRequired' });
  });

  it('emits non-blocking checklist gate warnings', () => {
    expect(checklistGateWarnings(baseState({ policy: policy({ checklistRequired: true }) })))
      .toEqual([{ code: 'checklistRequiredEmpty' }]);
    expect(checklistGateWarnings(baseState({
      checklist: [{ id: 'a', text: 't', allowNotApplicable: false, notApplicableWhen: '', extra: {} }],
    }))).toEqual([{ code: 'checklistNotRequired' }]);
    expect(checklistGateWarnings(baseState({
      policy: policy({ checklistRequired: true }),
      checklist: [{ id: 'a', text: 't', allowNotApplicable: false, notApplicableWhen: '', extra: {} }],
    }))).toEqual([]);
  });
});

describe('batch paste and ids', () => {
  it('strips blank lines and list prefixes', () => {
    expect(parseBatchLines('- one\n\n  2. two\n3) three\n4、four\n* five\n• six\nseven')).toEqual([
      'one', 'two', 'three', 'four', 'five', 'six', 'seven',
    ]);
  });

  it('chooses the smallest unused cl_n id', () => {
    const items = (ids: string[]): ChecklistDraftItem[] => ids.map(id => ({
      id, text: 't', allowNotApplicable: false, notApplicableWhen: '', extra: {},
    }));
    expect(nextChecklistId([])).toBe('cl_1');
    expect(nextChecklistId(items(['cl_1', 'cl_3']))).toBe('cl_2');
    expect(nextChecklistId(items(['cl_1', 'cl_2']))).toBe('cl_3');
  });
});

describe('strict raw JSON parsing', () => {
  it('accepts legacy string items and objects with extras', () => {
    const result = parseChecklistStrict(JSON.stringify(['legacy', { id: ' i ', text: 't', keep: true }]));
    expect(result.ok).toBe(true);
    if (!result.ok) return;
    expect(result.items.map(item => ({ id: item.id, text: item.text, extra: item.extra }))).toEqual([
      { id: 'cl_0', text: 'legacy', extra: {} },
      { id: 'i', text: 't', extra: { keep: true } },
    ]);
    expect(result.warnings).toEqual([{ code: 'legacyChecklist' }]);
  });

  it.each([
    ['{bad', 'invalidJson', { block: 'checklistJson' }],
    ['{}', 'checklistMustBeArray', undefined],
    ['[""]', 'checklistItemEmpty', { index: 1 }],
    ['[{"id":"","text":"t"}]', 'checklistItemInvalid', { index: 1 }],
    ['[{"id":"a","text":"t","allowNotApplicable":1}]', 'allowNotApplicableType', undefined],
    ['[{"id":"a","text":"t","notApplicableWhen":1}]', 'notApplicableWhenType', undefined],
    ['[{"id":"a","text":"t","allowNotApplicable":true}]', 'conditionRequired', { index: 1 }],
    ['[{"id":"a","text":"t"},{"id":"a","text":"t2"}]', 'duplicateId', { index: 2, id: 'a' }],
  ])('rejects invalid checklist %s', (raw, code, params) => {
    const result = parseChecklistStrict(raw);
    expect(result.ok).toBe(false);
    if (result.ok) return;
    expect(result.issue.code).toBe(code);
    if (params) expect(result.issue.params).toEqual(params);
  });

  it.each([
    ['{bad', 'invalidJson'],
    ['[]', 'policyMustBeObject'],
    ['{"askWhenUnclear":"x"}', 'booleanField'],
    ['{"requiredArtifacts":[1]}', 'requiredArtifactsType'],
    ['{"verificationCommands":{}}', 'commandsType'],
    ['{"verificationCommands":[{"argv":[]}]}', 'commandArgvRequired'],
    ['{"verificationCommands":[{"argv":["a"],"cwd":1}]}', 'commandCwdType'],
    ['{"verificationCommands":[{"argv":["a"],"timeoutSeconds":1.5}]}', 'commandTimeoutType'],
    ['{"verificationCommands":[{"argv":["a"],"whenChecklistItem":""}]}', 'commandWhenType'],
    ['{"gitDelivery":[]}', 'gitMustBeObject'],
    ['{"gitDelivery":{"repositories":[1]}}', 'gitRepositoriesType'],
    ['{"gitDelivery":{"repositories":["a"],"scope":"CHANGED"}}', 'gitScopeExclusive'],
    ['{"gitDelivery":{"branch":"CURRENT"}}', 'gitNeedsTarget'],
    ['{"gitDelivery":{"scope":"CHANGED","branch":"X"}}', 'gitBranchType'],
    ['{"gitDelivery":{"scope":"CHANGED","branchPattern":1}}', 'gitBranchPatternType'],
    ['{"gitDelivery":{"scope":"CHANGED","requireRemoteHead":"x"}}', 'gitRemoteType'],
    ['{"humanApprovers":[]}', 'approversMustBeObject'],
    ['{"humanApprovers":{"includeCreator":1}}', 'approversCreatorType'],
    ['{"humanApprovers":{"userIds":[0]}}', 'approversUserIdsType'],
    ['{"humanApprovers":{"identityTags":[""]}}', 'approversTagsType'],
  ])('rejects invalid policy %s', (raw, code) => {
    const result = parsePolicyStrict(raw);
    expect(result.ok).toBe(false);
    if (!result.ok) expect(result.issue.code).toBe(code);
  });

  it('applies raw JSON atomically only when both documents are valid', () => {
    const failedChecklist = applyRawJson('{bad', '{}');
    expect(failedChecklist.ok).toBe(false);
    if (!failedChecklist.ok) expect(failedChecklist.issue.block).toBe('checklist');

    const failedPolicy = applyRawJson('["ok"]', '{bad');
    expect(failedPolicy.ok).toBe(false);
    if (!failedPolicy.ok) expect(failedPolicy.issue.block).toBe('policy');

    const applied = applyRawJson('["legacy"]', '{"checklistRequired":true}');
    expect(applied.ok).toBe(true);
    if (!applied.ok) return;
    expect(applied.policy.checklistRequired).toBe(true);
    expect(applied.checklist).toHaveLength(1);
    expect(applied.warnings).toEqual([{ code: 'legacyChecklist' }]);
  });
});

describe('raw JSON snapshot, payload and approvers', () => {
  it('renders formatted preview JSON and detects dirty state', () => {
    const state = baseState({
      checklist: [{ id: 'a', text: 't', allowNotApplicable: false, notApplicableWhen: '', extra: {} }],
      policy: policy({ extra: { passCriteria: 'ok' } }),
    });
    expect(rawJsonTexts(state)).toEqual({
      checklist: JSON.stringify([{ id: 'a', text: 't' }], null, 2),
      policy: JSON.stringify({ passCriteria: 'ok' }, null, 2),
    });
    expect(serializeStateSnapshot(state)).not.toBe(serializeStateSnapshot({ ...state, name: 'Other' }));
  });

  it('builds create and edit payloads with the empty timeout contract', () => {
    const state = baseState({
      name: '  named  ',
      kind: '',
      timeout: '',
      retry: '',
      checklist: [{ id: 'a', text: 't', allowNotApplicable: false, notApplicableWhen: '', extra: {} }],
    });
    expect(buildStepPayload(state, 'create')).toEqual({
      name: 'named',
      instructionMd: 'Do it',
      required: true,
      checklistJson: JSON.stringify([{ id: 'a', text: 't' }]),
      gatePolicyJson: '{}',
    });
    expect(buildStepPayload(state, 'edit')).toEqual({
      name: 'named',
      instructionMd: 'Do it',
      required: true,
      checklistJson: JSON.stringify([{ id: 'a', text: 't' }]),
      gatePolicyJson: '{}',
      timeoutSeconds: null,
      retryBudget: null,
    });
    const filled = baseState({ kind: 'test', timeout: '30', retry: '2' });
    expect(buildStepPayload(filled, 'create')).toMatchObject({ kind: 'test', timeoutSeconds: 30, retryBudget: 2 });
    expect(buildStepPayload(filled, 'edit')).toMatchObject({ kind: 'test', timeoutSeconds: 30, retryBudget: 2 });
  });

  it('round-trips approver tokens and preserves nested unknown keys', () => {
    const draft = { includeCreator: true, userIds: [2, 5], identityTags: ['验收'], extra: {} };
    const tokens = approverTokensFromDraft(draft);
    expect(tokens).toEqual(['creator', 'user:2', 'user:5', 'tag:验收']);
    expect(approverDraftFromTokens(tokens)).toEqual(draft);
    expect(approverDraftFromTokens(tokens, { nested: { keep: true } })).toEqual({ ...draft, extra: { nested: { keep: true } } });
  });

  it('round-trips unknown keys nested under gitDelivery and humanApprovers', () => {
    const raw = JSON.stringify({
      gitDelivery: {
        repositories: ['auto-wonder'], branch: 'SOURCE_DELIVERY', requireRemoteHead: true,
        fallbackBranch: 'master', nestedGit: { level: 2 },
      },
      humanApprovalRequired: true,
      humanApprovers: {
        includeCreator: true, userIds: [2], identityTags: ['验收'],
        fallbackApprover: 'owner', nestedApprover: [1, 2],
      },
      passCriteria: 'keep',
    });
    const initial = buildInitialState({ gatePolicyJson: raw });
    expect(initial.rawFixRequired).toBe(false);
    expect(initial.state.policy.git.extra).toEqual({ fallbackBranch: 'master', nestedGit: { level: 2 } });
    expect(initial.state.policy.humanApprovers.extra).toEqual({ fallbackApprover: 'owner', nestedApprover: [1, 2] });
    expect(serializeGatePolicy(initial.state.policy)).toEqual({
      gitDelivery: {
        repositories: ['auto-wonder'], branch: 'SOURCE_DELIVERY', requireRemoteHead: true,
        fallbackBranch: 'master', nestedGit: { level: 2 },
      },
      humanApprovers: {
        includeCreator: true, userIds: [2], identityTags: ['验收'],
        fallbackApprover: 'owner', nestedApprover: [1, 2],
      },
      humanApprovalRequired: true,
      passCriteria: 'keep',
    });

    const changed = buildInitialState({
      gatePolicyJson: JSON.stringify({ gitDelivery: { scope: 'CHANGED', nestedGit: 1 } }),
    });
    expect(serializeGatePolicy(changed.state.policy)).toEqual({
      gitDelivery: { scope: 'CHANGED', branch: 'CURRENT', nestedGit: 1 },
    });
  });
});

describe('configured checks', () => {
  it('treats empty JSON containers as unconfigured and invalid raw text as configured', () => {
    expect(isChecklistConfigured(null)).toBe(false);
    expect(isChecklistConfigured('  ')).toBe(false);
    expect(isChecklistConfigured('[]')).toBe(false);
    expect(isChecklistConfigured('{}')).toBe(false);
    expect(isChecklistConfigured('[{"id":"a","text":"t"}]')).toBe(true);
    expect(isChecklistConfigured('{bad')).toBe(true);
    expect(isChecklistConfigured('"text"')).toBe(true);
    expect(isPolicyConfigured('')).toBe(false);
    expect(isPolicyConfigured('{}')).toBe(false);
    expect(isPolicyConfigured('[]')).toBe(false);
    expect(isPolicyConfigured('{"checklistRequired":true}')).toBe(true);
    expect(isPolicyConfigured('{bad')).toBe(true);
    expect(isPolicyConfigured('true')).toBe(true);
  });
});
