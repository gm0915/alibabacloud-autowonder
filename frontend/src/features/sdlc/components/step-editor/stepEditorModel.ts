export type StepEditorSection = 'basic' | 'checklist' | 'rules' | 'advanced';

export type ValidationCode =
  | 'nameRequired' | 'instructionRequired'
  | 'itemTextRequired' | 'itemIdRequired' | 'itemIdDuplicate' | 'itemConditionRequired'
  | 'artifactsRequired' | 'commandsRequired' | 'commandRequired' | 'commandTimeoutInvalid'
  | 'commandWhenMissing' | 'gitRepositoriesRequired'
  | 'timeoutInvalid' | 'retryInvalid';

export type RawJsonErrorCode =
  | 'invalidJson' | 'checklistMustBeArray' | 'checklistItemEmpty' | 'checklistItemInvalid'
  | 'allowNotApplicableType' | 'notApplicableWhenType' | 'conditionRequired' | 'duplicateId'
  | 'policyMustBeObject' | 'booleanField' | 'requiredArtifactsType' | 'commandsType'
  | 'commandArgvRequired' | 'commandCwdType' | 'commandTimeoutType' | 'commandWhenType'
  | 'gitMustBeObject' | 'gitRepositoriesType' | 'gitScopeExclusive' | 'gitNeedsTarget'
  | 'gitBranchType' | 'gitBranchPatternType' | 'gitRemoteType'
  | 'approversMustBeObject' | 'approversCreatorType' | 'approversUserIdsType' | 'approversTagsType'
  | 'applyBeforeSave';

export type WarningCode =
  | 'legacyChecklist' | 'invalidChecklistJson' | 'invalidPolicyJson'
  | 'checklistRequiredEmpty' | 'checklistNotRequired';

export interface IssueWarning {
  code: WarningCode;
  params?: Record<string, string | number>;
}

export interface ChecklistDraftItem {
  id: string;
  text: string;
  allowNotApplicable: boolean;
  notApplicableWhen: string;
  extra: Record<string, unknown>;
}

export interface CommandDraft {
  command: string;
  argv: string[];
  cwd: string;
  timeout: string;
  when: string;
  extra: Record<string, unknown>;
}

export type GitScope = 'repositories' | 'CHANGED';
export type GitBranch = 'CURRENT' | 'SOURCE_DELIVERY' | 'SOURCE_DELIVERY_OR_CURRENT';

export interface GitDeliveryDraft {
  scope: GitScope;
  repositories: string[];
  branch: GitBranch;
  branchPattern: string;
  requireRemoteHead: boolean;
  extra: Record<string, unknown>;
}

export interface ApproversDraft {
  includeCreator: boolean;
  userIds: number[];
  identityTags: string[];
  extra: Record<string, unknown>;
}

export interface GatePolicyDraft {
  checklistRequired: boolean;
  artifactsEnabled: boolean;
  requiredArtifacts: string[];
  commandsEnabled: boolean;
  verificationCommands: CommandDraft[];
  gitDeliveryEnabled: boolean;
  git: GitDeliveryDraft;
  humanApprovalRequired: boolean;
  humanApprovers: ApproversDraft;
  askWhenUnclear: boolean;
  extra: Record<string, unknown>;
}

export interface StepEditorState {
  name: string;
  kind: string;
  required: boolean;
  instructionMd: string;
  timeout: string;
  retry: string;
  checklist: ChecklistDraftItem[];
  policy: GatePolicyDraft;
}

export interface ValidationIssue {
  section: StepEditorSection;
  target: string;
  code: ValidationCode;
  params?: Record<string, string | number>;
  editKey?: string;
}

export interface RawJsonIssue {
  block: 'checklist' | 'policy';
  code: RawJsonErrorCode;
  params?: Record<string, string | number>;
}

export interface StepEditorInitial {
  state: StepEditorState;
  warnings: IssueWarning[];
  rawFixRequired: boolean;
  rawOverride: { checklist: string; policy: string };
}

export interface StepEditorPayload {
  name: string;
  kind?: string;
  instructionMd: string;
  required: boolean;
  checklistJson: string;
  gatePolicyJson: string;
  timeoutSeconds?: number | null;
  retryBudget?: number | null;
}

export interface ChecklistEditState {
  index: number;
  field: 'text' | 'id' | 'cond';
  expanded: boolean;
  original: string;
}

export type RawJsonApplyResult =
  | { ok: true; checklist: ChecklistDraftItem[]; policy: GatePolicyDraft; warnings: IssueWarning[] }
  | { ok: false; issue: RawJsonIssue };

export interface InitialStepInput {
  name?: string | null;
  kind?: string | null;
  required?: boolean | null;
  instructionMd?: string | null;
  timeoutSeconds?: number | null;
  retryBudget?: number | null;
  checklistJson?: string | null;
  gatePolicyJson?: string | null;
}

const CHECKLIST_KNOWN_KEYS = ['id', 'text', 'allowNotApplicable', 'notApplicableWhen'];
const COMMAND_KNOWN_KEYS = ['argv', 'cwd', 'timeoutSeconds', 'whenChecklistItem'];
const GIT_KNOWN_KEYS = ['repositories', 'scope', 'branch', 'branchPattern', 'requireRemoteHead'];
const APPROVERS_KNOWN_KEYS = ['includeCreator', 'userIds', 'identityTags'];
const POLICY_KNOWN_KEYS = [
  'checklistRequired',
  'requiredArtifacts',
  'verificationCommands',
  'gitDelivery',
  'humanApprovalRequired',
  'humanApprovers',
  'askWhenUnclear',
  'askWhenUnclearGuidance',
];
const GIT_BRANCHES: GitBranch[] = ['CURRENT', 'SOURCE_DELIVERY', 'SOURCE_DELIVERY_OR_CURRENT'];

export const KIND_VALUES = ['analysis', 'implementation', 'test', 'review', 'artifact', 'handoff', 'cleanup'] as const;

function isPlainObject(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function cloneJson<T>(value: T): T {
  return JSON.parse(JSON.stringify(value)) as T;
}

function pickExtra(source: Record<string, unknown>, known: string[]): Record<string, unknown> {
  const extra: Record<string, unknown> = {};
  for (const [key, value] of Object.entries(source)) {
    if (!known.includes(key)) extra[key] = cloneJson(value);
  }
  return extra;
}

export function createDefaultPolicy(): GatePolicyDraft {
  return {
    checklistRequired: false,
    artifactsEnabled: false,
    requiredArtifacts: [],
    commandsEnabled: false,
    verificationCommands: [],
    gitDeliveryEnabled: false,
    git: {
      scope: 'repositories',
      repositories: [],
      branch: 'CURRENT',
      branchPattern: '',
      requireRemoteHead: false,
      extra: {},
    },
    humanApprovalRequired: false,
    humanApprovers: { includeCreator: false, userIds: [], identityTags: [], extra: {} },
    askWhenUnclear: false,
    extra: {},
  };
}

function warningStorageKey(code: WarningCode, params?: Record<string, string | number>): string {
  return params ? `${code}|${JSON.stringify(params)}` : code;
}

function pushUniqueWarning(list: IssueWarning[], warning: IssueWarning): void {
  const key = warningStorageKey(warning.code, warning.params);
  if (!list.some(item => warningStorageKey(item.code, item.params) === key)) list.push(warning);
}

export function parseChecklistJsonForEditor(raw: string | null | undefined): {
  items: ChecklistDraftItem[];
  warnings: IssueWarning[];
  invalid: boolean;
} {
  const text = raw ?? '';
  if (!text.trim()) return { items: [], warnings: [], invalid: false };
  let parsed: unknown;
  try {
    parsed = JSON.parse(text);
  } catch {
    return { items: [], warnings: [{ code: 'invalidChecklistJson' }], invalid: true };
  }
  if (!Array.isArray(parsed)) {
    return { items: [], warnings: [{ code: 'invalidChecklistJson' }], invalid: true };
  }
  const items: ChecklistDraftItem[] = [];
  const warnings: IssueWarning[] = [];
  let invalid = false;
  let legacy = false;
  const seen = new Set<string>();
  parsed.forEach((entry, index) => {
    if (typeof entry === 'string') {
      if (!entry.trim()) {
        invalid = true;
        return;
      }
      const id = `cl_${index}`;
      if (seen.has(id)) {
        invalid = true;
        return;
      }
      seen.add(id);
      items.push({ id, text: entry, allowNotApplicable: false, notApplicableWhen: '', extra: {} });
      legacy = true;
      return;
    }
    if (!isPlainObject(entry) || typeof entry.id !== 'string' || !entry.id.trim()
      || typeof entry.text !== 'string' || !entry.text.trim()) {
      invalid = true;
      return;
    }
    if (entry.allowNotApplicable !== undefined && typeof entry.allowNotApplicable !== 'boolean') {
      invalid = true;
      return;
    }
    if (entry.notApplicableWhen !== undefined && typeof entry.notApplicableWhen !== 'string') {
      invalid = true;
      return;
    }
    const allowNotApplicable = entry.allowNotApplicable === true;
    const notApplicableWhen = typeof entry.notApplicableWhen === 'string' ? entry.notApplicableWhen : '';
    if (allowNotApplicable && !notApplicableWhen.trim()) {
      invalid = true;
      return;
    }
    const id = entry.id.trim();
    if (seen.has(id)) {
      invalid = true;
      return;
    }
    seen.add(id);
    items.push({
      id,
      text: entry.text,
      allowNotApplicable,
      notApplicableWhen,
      extra: pickExtra(entry, CHECKLIST_KNOWN_KEYS),
    });
  });
  if (legacy) pushUniqueWarning(warnings, { code: 'legacyChecklist' });
  if (invalid) pushUniqueWarning(warnings, { code: 'invalidChecklistJson' });
  return { items, warnings, invalid };
}

function parsePolicyObjectStrict(raw: Record<string, unknown>): { ok: true; policy: GatePolicyDraft } | { ok: false; issue: RawJsonIssue } {
  const fail = (code: RawJsonErrorCode, params?: Record<string, string | number>): { ok: false; issue: RawJsonIssue } => ({
    ok: false,
    issue: { block: 'policy', code, params },
  });
  for (const key of ['checklistRequired', 'humanApprovalRequired', 'askWhenUnclear'] as const) {
    if (key in raw && typeof raw[key] !== 'boolean') return fail('booleanField', { field: key });
  }
  let requiredArtifacts: string[] = [];
  const artifactsEnabled = 'requiredArtifacts' in raw;
  if (artifactsEnabled) {
    const value = raw.requiredArtifacts;
    if (!Array.isArray(value) || value.some(item => typeof item !== 'string' || !item.trim())) {
      return fail('requiredArtifactsType');
    }
    requiredArtifacts = (value as string[]).map(item => item.trim());
  }
  const commandsEnabled = 'verificationCommands' in raw;
  const verificationCommands: CommandDraft[] = [];
  if (commandsEnabled) {
    const commands = raw.verificationCommands;
    if (!Array.isArray(commands)) return fail('commandsType');
    for (let index = 0; index < commands.length; index += 1) {
      const entry = commands[index];
      const position = index + 1;
      if (!isPlainObject(entry) || !Array.isArray(entry.argv) || entry.argv.length === 0
        || entry.argv.some(item => typeof item !== 'string' || !item)) {
        return fail('commandArgvRequired', { index: position });
      }
      if (entry.cwd !== undefined && typeof entry.cwd !== 'string') return fail('commandCwdType', { index: position });
      if (entry.timeoutSeconds !== undefined
        && (typeof entry.timeoutSeconds !== 'number' || !Number.isSafeInteger(entry.timeoutSeconds) || entry.timeoutSeconds < 1)) {
        return fail('commandTimeoutType', { index: position });
      }
      if (entry.whenChecklistItem !== undefined
        && (typeof entry.whenChecklistItem !== 'string' || !entry.whenChecklistItem.trim())) {
        return fail('commandWhenType', { index: position });
      }
      const argv = entry.argv as string[];
      verificationCommands.push({
        command: argv.join(' '),
        argv: [...argv],
        cwd: typeof entry.cwd === 'string' ? entry.cwd : '',
        timeout: entry.timeoutSeconds === undefined ? '' : String(entry.timeoutSeconds),
        when: typeof entry.whenChecklistItem === 'string' ? entry.whenChecklistItem : '',
        extra: pickExtra(entry, COMMAND_KNOWN_KEYS),
      });
    }
  }
  const gitDeliveryEnabled = 'gitDelivery' in raw;
  let git: GitDeliveryDraft = {
    scope: 'repositories',
    repositories: [],
    branch: 'CURRENT',
    branchPattern: '',
    requireRemoteHead: false,
    extra: {},
  };
  if (gitDeliveryEnabled) {
    const value = raw.gitDelivery;
    if (!isPlainObject(value)) return fail('gitMustBeObject');
    if (value.repositories !== undefined) {
      if (!Array.isArray(value.repositories)
        || value.repositories.some(item => typeof item !== 'string' || !item.trim())) {
        return fail('gitRepositoriesType');
      }
    }
    const hasRepos = Array.isArray(value.repositories) && value.repositories.length > 0;
    if (hasRepos && value.scope !== undefined) return fail('gitScopeExclusive');
    if (!hasRepos && value.scope !== 'CHANGED') return fail('gitNeedsTarget');
    if (value.branch !== undefined && !GIT_BRANCHES.includes(value.branch as GitBranch)) {
      return fail('gitBranchType');
    }
    if (value.branchPattern !== undefined && typeof value.branchPattern !== 'string') {
      return fail('gitBranchPatternType');
    }
    if (value.requireRemoteHead !== undefined && typeof value.requireRemoteHead !== 'boolean') {
      return fail('gitRemoteType');
    }
    git = {
      scope: hasRepos ? 'repositories' : 'CHANGED',
      repositories: Array.isArray(value.repositories) ? [...(value.repositories as string[])] : [],
      branch: (value.branch as GitBranch | undefined) ?? 'CURRENT',
      branchPattern: typeof value.branchPattern === 'string' ? value.branchPattern : '',
      requireRemoteHead: value.requireRemoteHead === true,
      extra: pickExtra(value, GIT_KNOWN_KEYS),
    };
  }
  let humanApprovers: ApproversDraft = { includeCreator: false, userIds: [], identityTags: [], extra: {} };
  if ('humanApprovers' in raw) {
    const value = raw.humanApprovers;
    if (!isPlainObject(value)) return fail('approversMustBeObject');
    if (value.includeCreator !== undefined && typeof value.includeCreator !== 'boolean') {
      return fail('approversCreatorType');
    }
    if (value.userIds !== undefined
      && (!Array.isArray(value.userIds)
        || value.userIds.some(item => typeof item !== 'number' || !Number.isSafeInteger(item) || item <= 0))) {
      return fail('approversUserIdsType');
    }
    if (value.identityTags !== undefined
      && (!Array.isArray(value.identityTags)
        || value.identityTags.some(item => typeof item !== 'string' || !item.trim()))) {
      return fail('approversTagsType');
    }
    humanApprovers = {
      includeCreator: value.includeCreator === true,
      userIds: Array.isArray(value.userIds) ? [...(value.userIds as number[])] : [],
      identityTags: Array.isArray(value.identityTags) ? [...(value.identityTags as string[])] : [],
      extra: pickExtra(value, APPROVERS_KNOWN_KEYS),
    };
  }
  const policy: GatePolicyDraft = {
    checklistRequired: raw.checklistRequired === true,
    artifactsEnabled,
    requiredArtifacts,
    commandsEnabled,
    verificationCommands,
    gitDeliveryEnabled,
    git,
    humanApprovalRequired: raw.humanApprovalRequired === true,
    humanApprovers,
    askWhenUnclear: raw.askWhenUnclear === true,
    extra: pickExtra(raw, POLICY_KNOWN_KEYS),
  };
  return { ok: true, policy };
}

export function parsePolicyJsonForEditor(raw: string | null | undefined): {
  policy: GatePolicyDraft;
  warnings: IssueWarning[];
  invalid: boolean;
} {
  const text = raw ?? '';
  if (!text.trim()) return { policy: createDefaultPolicy(), warnings: [], invalid: false };
  let parsed: unknown;
  try {
    parsed = JSON.parse(text);
  } catch {
    return { policy: createDefaultPolicy(), warnings: [{ code: 'invalidPolicyJson' }], invalid: true };
  }
  if (!isPlainObject(parsed)) {
    return { policy: createDefaultPolicy(), warnings: [{ code: 'invalidPolicyJson' }], invalid: true };
  }
  const result = parsePolicyObjectStrict(parsed);
  if (!result.ok) {
    return { policy: createDefaultPolicy(), warnings: [{ code: 'invalidPolicyJson' }], invalid: true };
  }
  return { policy: result.policy, warnings: [], invalid: false };
}

export function buildInitialState(step: InitialStepInput | null): StepEditorInitial {
  if (!step) {
    return {
      state: {
        name: '',
        kind: 'analysis',
        required: true,
        instructionMd: '',
        timeout: '',
        retry: '',
        checklist: [],
        policy: createDefaultPolicy(),
      },
      warnings: [],
      rawFixRequired: false,
      rawOverride: { checklist: '', policy: '' },
    };
  }
  const checklistParsed = parseChecklistJsonForEditor(step.checklistJson);
  const policyParsed = parsePolicyJsonForEditor(step.gatePolicyJson);
  const warnings: IssueWarning[] = [];
  checklistParsed.warnings.forEach(warning => pushUniqueWarning(warnings, warning));
  policyParsed.warnings.forEach(warning => pushUniqueWarning(warnings, warning));
  const rawFixRequired = checklistParsed.invalid || policyParsed.invalid;
  return {
    state: {
      name: step.name ?? '',
      kind: step.kind ?? '',
      required: step.required ?? true,
      instructionMd: step.instructionMd ?? '',
      timeout: step.timeoutSeconds == null ? '' : String(step.timeoutSeconds),
      retry: step.retryBudget == null ? '' : String(step.retryBudget),
      checklist: checklistParsed.items,
      policy: policyParsed.policy,
    },
    warnings,
    rawFixRequired,
    rawOverride: {
      checklist: step.checklistJson ?? '',
      policy: step.gatePolicyJson ?? '',
    },
  };
}

export function serializeChecklist(items: ChecklistDraftItem[]): Record<string, unknown>[] {
  return items.map(item => {
    const output: Record<string, unknown> = {
      ...cloneJson(item.extra),
      id: item.id.trim(),
      text: item.text,
    };
    if (item.allowNotApplicable) {
      output.allowNotApplicable = true;
      output.notApplicableWhen = item.notApplicableWhen;
    }
    return output;
  });
}

function serializeCommand(row: CommandDraft): Record<string, unknown> {
  const argv = row.argv.length > 0 && row.argv.join(' ') === row.command
    ? [...row.argv]
    : row.command.trim().split(/\s+/).filter(Boolean);
  const output: Record<string, unknown> = { ...cloneJson(row.extra), argv };
  const cwd = row.cwd.trim();
  if (cwd) output.cwd = cwd;
  if (row.timeout !== '') output.timeoutSeconds = Number(row.timeout);
  if (row.when) output.whenChecklistItem = row.when;
  return output;
}

export function serializeGatePolicy(policy: GatePolicyDraft): Record<string, unknown> {
  const output: Record<string, unknown> = cloneJson(policy.extra);
  delete output.askWhenUnclearGuidance;
  if (policy.checklistRequired) output.checklistRequired = true;
  if (policy.artifactsEnabled) {
    output.requiredArtifacts = policy.requiredArtifacts.map(path => path.trim()).filter(Boolean);
  }
  if (policy.commandsEnabled && policy.verificationCommands.length > 0) {
    output.verificationCommands = policy.verificationCommands.map(serializeCommand);
  }
  if (policy.gitDeliveryEnabled) {
    const git: Record<string, unknown> = cloneJson(policy.git.extra);
    if (policy.git.scope === 'CHANGED') git.scope = 'CHANGED';
    else git.repositories = [...policy.git.repositories];
    git.branch = policy.git.branch;
    const pattern = policy.git.branchPattern.trim();
    if (pattern) git.branchPattern = pattern;
    if (policy.git.requireRemoteHead) git.requireRemoteHead = true;
    output.gitDelivery = git;
  }
  const approvers = policy.humanApprovers;
  if (policy.humanApprovalRequired
    && (approvers.includeCreator || approvers.userIds.length > 0 || approvers.identityTags.length > 0)) {
    output.humanApprovers = cloneJson({
      ...approvers.extra,
      includeCreator: approvers.includeCreator,
      userIds: approvers.userIds,
      identityTags: approvers.identityTags,
    });
  }
  if (policy.humanApprovalRequired) output.humanApprovalRequired = true;
  if (policy.askWhenUnclear) output.askWhenUnclear = true;
  return output;
}

export function serializeStateSnapshot(state: StepEditorState): string {
  return JSON.stringify({
    name: state.name,
    kind: state.kind,
    required: state.required,
    instructionMd: state.instructionMd,
    timeout: state.timeout,
    retry: state.retry,
    checklist: serializeChecklist(state.checklist),
    policy: serializeGatePolicy(state.policy),
  });
}

export function validateStepEditor(state: StepEditorState): ValidationIssue[] {
  const issues: ValidationIssue[] = [];
  if (!state.name.trim()) {
    issues.push({ section: 'basic', target: 'name', code: 'nameRequired' });
  }
  if (!state.instructionMd.trim()) {
    issues.push({ section: 'basic', target: 'instruction', code: 'instructionRequired' });
  }
  const counts = new Map<string, number>();
  state.checklist.forEach(item => {
    const id = item.id.trim();
    counts.set(id, (counts.get(id) ?? 0) + 1);
  });
  state.checklist.forEach((item, index) => {
    const position = index + 1;
    if (!item.text.trim()) {
      issues.push({
        section: 'checklist',
        target: `text-${index}`,
        code: 'itemTextRequired',
        params: { index: position },
        editKey: `text-${index}`,
      });
    }
    if (!item.id.trim()) {
      issues.push({
        section: 'checklist',
        target: `id-${index}`,
        code: 'itemIdRequired',
        params: { index: position },
        editKey: `id-${index}`,
      });
    } else if ((counts.get(item.id.trim()) ?? 0) > 1) {
      issues.push({
        section: 'checklist',
        target: `id-${index}`,
        code: 'itemIdDuplicate',
        params: { index: position },
        editKey: `id-${index}`,
      });
    }
    if (item.allowNotApplicable && !item.notApplicableWhen.trim()) {
      issues.push({
        section: 'checklist',
        target: `cond-${index}`,
        code: 'itemConditionRequired',
        params: { index: position },
        editKey: `cond-${index}`,
      });
    }
  });
  const policy = state.policy;
  const ids = new Set(state.checklist.map(item => item.id.trim()).filter(Boolean));
  if (policy.artifactsEnabled && policy.requiredArtifacts.length === 0) {
    issues.push({ section: 'rules', target: 'artifactInput', code: 'artifactsRequired' });
  }
  if (policy.commandsEnabled && policy.verificationCommands.length === 0) {
    issues.push({ section: 'rules', target: 'commandFields', code: 'commandsRequired' });
  }
  if (policy.commandsEnabled) {
    policy.verificationCommands.forEach((row, index) => {
      const position = index + 1;
      if (!row.command.trim()) {
        issues.push({
          section: 'rules',
          target: `cmd-text-${index}`,
          code: 'commandRequired',
          params: { index: position },
        });
      }
      if (row.timeout !== '' && (!Number.isInteger(Number(row.timeout)) || Number(row.timeout) < 1)) {
        issues.push({
          section: 'rules',
          target: `cmd-timeout-${index}`,
          code: 'commandTimeoutInvalid',
          params: { index: position },
        });
      }
      if (row.when && !ids.has(row.when)) {
        issues.push({
          section: 'rules',
          target: `cmd-when-${index}`,
          code: 'commandWhenMissing',
          params: { index: position },
        });
      }
    });
  }
  if (policy.gitDeliveryEnabled && policy.git.scope === 'repositories' && policy.git.repositories.length === 0) {
    issues.push({ section: 'rules', target: 'gitRepoTags', code: 'gitRepositoriesRequired' });
  }
  if (state.timeout !== '' && (!Number.isInteger(Number(state.timeout)) || Number(state.timeout) < 1)) {
    issues.push({ section: 'advanced', target: 'timeout', code: 'timeoutInvalid' });
  }
  if (state.retry !== '' && (!Number.isInteger(Number(state.retry)) || Number(state.retry) < 0)) {
    issues.push({ section: 'advanced', target: 'retry', code: 'retryInvalid' });
  }
  return issues;
}

export function checklistGateWarnings(state: StepEditorState): IssueWarning[] {
  const warnings: IssueWarning[] = [];
  if (state.policy.checklistRequired && state.checklist.length === 0) {
    warnings.push({ code: 'checklistRequiredEmpty' });
  }
  if (!state.policy.checklistRequired && state.checklist.length > 0) {
    warnings.push({ code: 'checklistNotRequired' });
  }
  return warnings;
}

export function parseBatchLines(text: string): string[] {
  return text
    .split(/\r?\n/)
    .map(line => line.trim().replace(/^(?:[-*•]\s+|\d+[.)、]\s*)/, '').trim())
    .filter(Boolean);
}

export function nextChecklistId(items: ChecklistDraftItem[]): string {
  let next = 1;
  while (items.some(item => item.id.trim() === `cl_${next}`)) next += 1;
  return `cl_${next}`;
}

export function parseChecklistStrict(text: string): { ok: true; items: ChecklistDraftItem[]; warnings: IssueWarning[] } | { ok: false; issue: RawJsonIssue } {
  const fail = (code: RawJsonErrorCode, params?: Record<string, string | number>): { ok: false; issue: RawJsonIssue } => ({
    ok: false,
    issue: { block: 'checklist', code, params },
  });
  let parsed: unknown;
  try {
    parsed = JSON.parse(text);
  } catch {
    return { ok: false, issue: { block: 'checklist', code: 'invalidJson', params: { block: 'checklistJson' } } };
  }
  if (!Array.isArray(parsed)) return fail('checklistMustBeArray');
  const items: ChecklistDraftItem[] = [];
  const seen = new Set<string>();
  let legacy = false;
  for (let index = 0; index < parsed.length; index += 1) {
    const entry = parsed[index];
    const position = index + 1;
    if (typeof entry === 'string') {
      if (!entry.trim()) return fail('checklistItemEmpty', { index: position });
      const id = `cl_${index}`;
      if (seen.has(id)) return fail('duplicateId', { index: position, id });
      seen.add(id);
      items.push({ id, text: entry, allowNotApplicable: false, notApplicableWhen: '', extra: {} });
      legacy = true;
      continue;
    }
    if (!isPlainObject(entry) || typeof entry.id !== 'string' || !entry.id.trim()
      || typeof entry.text !== 'string' || !entry.text.trim()) {
      return fail('checklistItemInvalid', { index: position });
    }
    if (entry.allowNotApplicable !== undefined && typeof entry.allowNotApplicable !== 'boolean') {
      return fail('allowNotApplicableType');
    }
    if (entry.notApplicableWhen !== undefined && typeof entry.notApplicableWhen !== 'string') {
      return fail('notApplicableWhenType');
    }
    const allowNotApplicable = entry.allowNotApplicable === true;
    const notApplicableWhen = typeof entry.notApplicableWhen === 'string' ? entry.notApplicableWhen : '';
    if (allowNotApplicable && !notApplicableWhen.trim()) return fail('conditionRequired', { index: position });
    const id = entry.id.trim();
    if (seen.has(id)) return fail('duplicateId', { index: position, id });
    seen.add(id);
    items.push({
      id,
      text: entry.text,
      allowNotApplicable,
      notApplicableWhen,
      extra: pickExtra(entry, CHECKLIST_KNOWN_KEYS),
    });
  }
  return { ok: true, items, warnings: legacy ? [{ code: 'legacyChecklist' }] : [] };
}

export function parsePolicyStrict(text: string): { ok: true; policy: GatePolicyDraft } | { ok: false; issue: RawJsonIssue } {
  let parsed: unknown;
  try {
    parsed = JSON.parse(text);
  } catch {
    return { ok: false, issue: { block: 'policy', code: 'invalidJson', params: { block: 'gatePolicyJson' } } };
  }
  if (!isPlainObject(parsed)) {
    return { ok: false, issue: { block: 'policy', code: 'policyMustBeObject' } };
  }
  return parsePolicyObjectStrict(parsed);
}

export function applyRawJson(checklistText: string, policyText: string): RawJsonApplyResult {
  const checklistResult = parseChecklistStrict(checklistText);
  if (!checklistResult.ok) return { ok: false, issue: checklistResult.issue };
  const policyResult = parsePolicyStrict(policyText);
  if (!policyResult.ok) return { ok: false, issue: policyResult.issue };
  return {
    ok: true,
    checklist: checklistResult.items,
    policy: policyResult.policy,
    warnings: checklistResult.warnings,
  };
}

export function rawJsonTexts(state: StepEditorState): { checklist: string; policy: string } {
  return {
    checklist: JSON.stringify(serializeChecklist(state.checklist), null, 2),
    policy: JSON.stringify(serializeGatePolicy(state.policy), null, 2),
  };
}

export function buildStepPayload(state: StepEditorState, mode: 'create' | 'edit'): StepEditorPayload {
  const payload: StepEditorPayload = {
    name: state.name.trim(),
    instructionMd: state.instructionMd,
    required: state.required,
    checklistJson: JSON.stringify(serializeChecklist(state.checklist)),
    gatePolicyJson: JSON.stringify(serializeGatePolicy(state.policy)),
  };
  const kind = state.kind.trim();
  if (kind) payload.kind = kind;
  if (mode === 'edit') {
    payload.timeoutSeconds = state.timeout === '' ? null : Number(state.timeout);
    payload.retryBudget = state.retry === '' ? null : Number(state.retry);
  } else {
    if (state.timeout !== '') payload.timeoutSeconds = Number(state.timeout);
    if (state.retry !== '') payload.retryBudget = Number(state.retry);
  }
  return payload;
}

export function approverTokensFromDraft(approvers: ApproversDraft): string[] {
  return [
    ...(approvers.includeCreator ? ['creator'] : []),
    ...approvers.userIds.map(id => `user:${id}`),
    ...approvers.identityTags.map(tag => `tag:${tag}`),
  ];
}

export function approverDraftFromTokens(tokens: string[], extra: Record<string, unknown> = {}): ApproversDraft {
  return {
    includeCreator: tokens.includes('creator'),
    userIds: tokens
      .filter(token => token.startsWith('user:'))
      .map(token => Number(token.slice(5)))
      .filter(id => Number.isFinite(id)),
    identityTags: tokens.filter(token => token.startsWith('tag:')).map(token => token.slice(4)),
    extra,
  };
}

export function isChecklistConfigured(raw: string | null | undefined): boolean {
  if (!raw || !raw.trim()) return false;
  try {
    const parsed = JSON.parse(raw);
    if (Array.isArray(parsed)) return parsed.length > 0;
    if (isPlainObject(parsed)) return Object.keys(parsed).length > 0;
    return true;
  } catch {
    return true;
  }
}

export function isPolicyConfigured(raw: string | null | undefined): boolean {
  if (!raw || !raw.trim()) return false;
  try {
    const parsed = JSON.parse(raw);
    if (isPlainObject(parsed)) return Object.keys(parsed).length > 0;
    if (Array.isArray(parsed)) return parsed.length > 0;
    return true;
  } catch {
    return true;
  }
}
