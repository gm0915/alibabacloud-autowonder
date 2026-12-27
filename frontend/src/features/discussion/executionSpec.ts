import type { ApprovalOverview, ExecutionSpec } from './api';

export type FrozenRecord = Record<string, unknown>;
export type FrozenPayload = FrozenRecord & { title: string; contentMd: string | null };
export type RoundSpecInspection =
  | { status: 'missing' | 'invalid' }
  | { status: 'available'; spec: ExecutionSpec; payload: FrozenPayload };

export function frozenRecord(value: unknown): FrozenRecord | null {
  return value !== null && typeof value === 'object' && !Array.isArray(value) ? value as FrozenRecord : null;
}

export function decodeFrozenJson(value: unknown): unknown {
  if (typeof value !== 'string') return value;
  try { return JSON.parse(value); } catch { return undefined; }
}

/** Never substitute the current candidate or live workitem for another round's snapshot. */
export function inspectRoundExecutionSpec(overview: ApprovalOverview | null, workitemId?: number): RoundSpecInspection {
  const round = overview?.round;
  if (!round) return { status: 'missing' };
  const embedded = round.executionSpec;
  if (embedded != null && embedded.id !== round.specId) return { status: 'invalid' };
  const spec = embedded ?? (overview?.spec?.id === round.specId ? overview.spec : null);
  if (!spec?.payloadJson) return { status: 'missing' };
  if (typeof spec.payloadJson !== 'string') return { status: 'invalid' };
  const payload = frozenRecord(decodeFrozenJson(spec.payloadJson));
  if (!payload || !Number.isInteger(spec.id) || spec.id <= 0 || !Number.isInteger(spec.specNo) || spec.specNo <= 0
    || typeof spec.contentDigest !== 'string' || !spec.contentDigest
    || typeof payload.title !== 'string' || !Object.prototype.hasOwnProperty.call(payload, 'contentMd')
    || (payload.contentMd !== null && typeof payload.contentMd !== 'string')
    || (payload.policyVersion != null && payload.policyVersion !== round.policyVersion)
    || (workitemId != null && payload.workitemId != null && payload.workitemId !== workitemId)) return { status: 'invalid' };
  return { status: 'available', spec, payload: payload as FrozenPayload };
}

export function frozenText(value: unknown): string | null {
  return typeof value === 'string' || typeof value === 'number' ? String(value) : null;
}

export function redactDecisionConfiguration(value: unknown): unknown {
  if (Array.isArray(value)) return value.map(redactDecisionConfiguration);
  const object = frozenRecord(value);
  if (object) return Object.fromEntries(Object.entries(object).filter(([key]) =>
    !/(token|password|secret|credential|authorization|cookie|private.?key|access.?key|environment|^env$|oss.?ref)/i.test(key))
    .map(([key, item]) => [key, redactDecisionConfiguration(item)]));
  return value;
}

/** Deliberate allowlist: audit views must not expose environment values, credentials or storage access URLs. */
export function safeFrozenConfiguration(value: unknown): FrozenRecord | null {
  const config = frozenRecord(decodeFrozenJson(value));
  if (!config) return null;
  const pick = (record: FrozenRecord, fields: string[]) => Object.fromEntries(fields
    .filter((field) => record[field] === null || ['string', 'number', 'boolean'].includes(typeof record[field]))
    .map((field) => [field, record[field]]));
  const result = pick(config, ['assigneeType', 'assigneeRef', 'agentId', 'agentName', 'agentVersionId', 'squadId', 'squadName',
    'sdlcId', 'sdlcVersion', 'model', 'reasoningEffort', 'timeoutSeconds', 'maxTurns']);
  const stepFields = ['stepId', 'id', 'name', 'stepName', 'description', 'roleCode', 'prompt', 'goal', 'instructionMd',
    'required', 'order', 'kind', 'code', 'handlerType', 'handlerRoleRef', 'statusOnEnterCode',
    'acceptanceCriteria', 'orderNo', 'sequence', 'retryBudget', 'timeoutSeconds', 'inputTemplate', 'outputTemplate'];
  const safeStep = (step: FrozenRecord) => ({ ...pick(step, stepFields),
    ...Object.fromEntries(['checklistJson', 'gatePolicyJson', 'onSuccess', 'onFail'].filter((field) => step[field] !== undefined)
      .map((field) => { const decoded = decodeFrozenJson(step[field]); return [field,
        redactDecisionConfiguration(decoded === undefined && !field.endsWith('Json') ? step[field] : decoded)]; })),
  });
  const safeRepos = (value: unknown) => Array.isArray(value) ? value.map(frozenRecord)
    .filter((row): row is FrozenRecord => row !== null).map((row) => {
      const repo = pick(row, ['id', 'repoId', 'name', 'default_branch', 'design_base_branch', 'description', 'version', 'permLevel']);
      if (typeof row.url === 'string') {
        try { const url = new URL(row.url); if (['https:', 'http:', 'ssh:', 'git:'].includes(url.protocol)) {
          url.username = ''; url.password = ''; url.search = ''; url.hash = ''; repo.url = url.toString();
        } } catch { /* Invalid locations are not suitable to display as frozen repository identity. */ }
      }
      const patterns = decodeFrozenJson(row.allowedBranchPatterns);
      if (Array.isArray(patterns) && patterns.every((item) => typeof item === 'string')) repo.allowedBranchPatterns = patterns;
      else if (typeof row.allowedBranchPatterns === 'string') repo.allowedBranchPatterns = row.allowedBranchPatterns;
      return repo;
    }) : [];
  for (const field of ['steps', 'stepBudgets']) {
    const rows = decodeFrozenJson(config[field]);
    if (Array.isArray(rows)) result[field] = rows.map(frozenRecord).filter((row): row is FrozenRecord => row !== null)
      .map(safeStep);
  }
  const workflow = frozenRecord(config.workflow);
  if (workflow) {
    result.workflow = pick(workflow, ['id', 'sdlcId', 'name', 'description', 'version', 'workType', 'entryStepId']);
    const steps = decodeFrozenJson(workflow.steps);
    if (Array.isArray(steps)) (result.workflow as FrozenRecord).steps = steps.map(frozenRecord)
      .filter((row): row is FrozenRecord => row !== null).map(safeStep);
  }
  if (Array.isArray(config.executorFingerprints)) result.executorFingerprints = config.executorFingerprints
    .filter((item) => typeof item === 'string' && (/^[A-Za-z_]+\|[\w-]*\|[\w.-]+\|(?:\d+|null)$/.test(item)
      || /^\d+\|[A-Za-z_]+\|[\w-]*\|[\w.-]+\|(?:\d+|null)\|[a-fA-F0-9]{64}$/.test(item)));
  if (Array.isArray(config.repos)) result.repos = safeRepos(config.repos);
  if (Array.isArray(config.agents)) result.agents = config.agents.map(frozenRecord)
    .filter((row): row is FrozenRecord => row !== null).map((row) => ({
      ...pick(row, ['agentId', 'agentVersionId']),
      profile: pick(frozenRecord(row.profile) ?? {}, ['role_name', 'role_code', 'business_background', 'responsibilities',
        'name', 'roleCode', 'businessBackground', 'identityDigest']),
      repos: safeRepos(row.repos),
      skills: Array.isArray(row.skills) ? row.skills.map(frozenRecord).filter((skill): skill is FrozenRecord => skill !== null)
        .map((skill) => pick(skill, ['id', 'type', 'name', 'description', 'version', 'package_md5'])) : [],
      ...(frozenRecord(row.memory) ? { memory: Object.fromEntries(Object.entries(frozenRecord(row.memory)!)
        .filter(([key, item]) => /^mem_id_\d+$/.test(key) && typeof item === 'string')) } : {}),
    }));
  if (Array.isArray(config.squadAgents)) result.squadAgents = config.squadAgents.map(frozenRecord)
    .filter((row): row is FrozenRecord => row !== null).map((row) => ({
      ...pick(row, ['agentId', 'agentVersionId']),
      repos: Array.isArray(row.repos) ? row.repos.map(frozenRecord).filter((repo): repo is FrozenRecord => repo !== null)
        .map((repo) => pick(repo, ['repoId', 'permLevel'])) : [],
    }));
  return result;
}
