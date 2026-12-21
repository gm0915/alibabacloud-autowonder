import type {
  SkillReferenceAgent,
  SkillReferenceSource,
  SkillReferenceVersion,
  SkillReferencesResult,
} from './api';

const KNOWN_SOURCES: SkillReferenceSource[] = ['ONLINE', 'DRAFT', 'PENDING_REVIEW'];
const SOURCE_ORDER: Record<SkillReferenceSource, number> = {
  ONLINE: 0,
  PENDING_REVIEW: 1,
  DRAFT: 2,
};

export interface NormalizedReferenceAgent extends SkillReferenceAgent {
  agentId: string;
  agentName: string | null;
  editingStatus: string | null;
  references: SkillReferenceVersion[];
}

export interface AgentReferenceViewState {
  agentId: string;
  agentName: string | null;
  editingStatus: string | null;
  online: SkillReferenceVersion | null;
  draft: SkillReferenceVersion | null;
  pending: SkillReferenceVersion | null;
  references: SkillReferenceVersion[];
  lockedPending: boolean;
  unknownState: boolean;
  unbound: boolean;
  action: 'configure' | 'reviewDraft' | null;
}

export function parseDecimalId(value: string | number | null | undefined): number | null {
  if (value === null || value === undefined) return null;
  const text = typeof value === 'number' ? String(value) : value;
  if (!/^[1-9]\d*$/.test(text)) return null;
  const parsed = Number(text);
  if (!Number.isSafeInteger(parsed) || parsed <= 0 || String(parsed) !== text) return null;
  return parsed;
}

export function buildAgentEditLink(
  agentId: string | number | null | undefined,
  workspaceId: number | null | undefined,
  skillId: number | string | null | undefined,
): string | null {
  if (workspaceId === null || workspaceId === undefined) return null;
  if (!Number.isSafeInteger(workspaceId) || workspaceId <= 0) return null;
  const parsedAgentId = parseDecimalId(agentId);
  const parsedSkillId = parseDecimalId(skillId);
  if (parsedAgentId === null || parsedSkillId === null) return null;
  return `/agents/${parsedAgentId}/edit?workspaceId=${workspaceId}&skillId=${parsedSkillId}#capability`;
}

export function isValidSkillReferencesResult(value: unknown): value is SkillReferencesResult {
  if (!value || typeof value !== 'object') return false;
  const candidate = value as Partial<SkillReferencesResult>;
  return typeof candidate.agentCount === 'number'
    && Number.isInteger(candidate.agentCount)
    && candidate.agentCount >= 0
    && Array.isArray(candidate.agents);
}

/** 归一化后的有效员工数必须与服务端计数一致，异常载荷不得被当成“已无引用”。 */
export function isConsistentSkillReferencesResult(value: unknown): value is SkillReferencesResult {
  if (!isValidSkillReferencesResult(value)) return false;
  return normalizeSkillReferences(value).length === value.agentCount;
}

function compareAgentIds(left: string, right: string): number {
  try {
    const a = BigInt(left);
    const b = BigInt(right);
    return a < b ? -1 : a > b ? 1 : 0;
  } catch {
    return left.localeCompare(right);
  }
}

function normalizeVersionNo(value: unknown): number | null {
  return typeof value === 'number' && Number.isFinite(value) ? value : null;
}

/**
 * 后端已按员工合并并排序；前端再做一次防御性归并，确保同一员工的两个版本只算一人，
 * 在线引用在前，员工按 ID 稳定排序，缺失版本号保持为空而不猜测。
 */
export function normalizeSkillReferences(result: SkillReferencesResult): NormalizedReferenceAgent[] {
  const byAgent = new Map<string, NormalizedReferenceAgent>();
  for (const rawAgent of result.agents ?? []) {
    const agentId = typeof rawAgent?.agentId === 'string' ? rawAgent.agentId.trim() : String(rawAgent?.agentId ?? '');
    if (!agentId) continue;
    let agent = byAgent.get(agentId);
    if (!agent) {
      agent = {
        agentId,
        agentName: typeof rawAgent.agentName === 'string' && rawAgent.agentName.trim()
          ? rawAgent.agentName
          : null,
        editingStatus: typeof rawAgent.editingStatus === 'string' && rawAgent.editingStatus
          ? rawAgent.editingStatus
          : null,
        references: [],
      };
      byAgent.set(agentId, agent);
    } else if (!agent.agentName && typeof rawAgent.agentName === 'string' && rawAgent.agentName.trim()) {
      agent.agentName = rawAgent.agentName;
    } else if (!agent.editingStatus && typeof rawAgent.editingStatus === 'string' && rawAgent.editingStatus) {
      agent.editingStatus = rawAgent.editingStatus;
    }
    const existing = new Set(agent.references.map((ref) => `${ref.source}:${ref.versionNo ?? ''}`));
    for (const rawRef of rawAgent.references ?? []) {
      if (!rawRef || !KNOWN_SOURCES.includes(rawRef.source)) continue;
      const versionNo = normalizeVersionNo(rawRef.versionNo);
      const key = `${rawRef.source}:${versionNo ?? ''}`;
      if (existing.has(key)) continue;
      existing.add(key);
      agent.references.push({ source: rawRef.source, versionNo });
    }
  }
  return [...byAgent.values()]
    .filter((agent) => agent.references.length > 0)
    .map((agent) => ({
      ...agent,
      references: [...agent.references].sort((left, right) => {
        const rankDelta = SOURCE_ORDER[left.source] - SOURCE_ORDER[right.source];
        if (rankDelta !== 0) return rankDelta;
        const leftNo = left.versionNo ?? Number.MAX_SAFE_INTEGER;
        const rightNo = right.versionNo ?? Number.MAX_SAFE_INTEGER;
        return leftNo - rightNo;
      }),
    }))
    .sort((left, right) => compareAgentIds(left.agentId, right.agentId));
}

export function deriveAgentReferenceState(agent: NormalizedReferenceAgent): AgentReferenceViewState {
  const online = agent.references.find((ref) => ref.source === 'ONLINE') ?? null;
  const draft = agent.references.find((ref) => ref.source === 'DRAFT') ?? null;
  const pending = agent.references.find((ref) => ref.source === 'PENDING_REVIEW') ?? null;
  const editingStatus = agent.editingStatus;
  const lockedPending = editingStatus === 'PENDING_REVIEW' || pending !== null;
  const knownDraft = editingStatus === 'DRAFT';
  const unknownState = !lockedPending && editingStatus !== null && !knownDraft;
  const unbound = !unknownState && !pending && (
    (lockedPending && online !== null && editingStatus === 'PENDING_REVIEW' && draft === null)
    || (knownDraft && draft === null && online !== null)
  );
  let action: AgentReferenceViewState['action'] = null;
  if (!lockedPending && !unknownState) {
    if (knownDraft && draft === null && online !== null) {
      action = 'reviewDraft';
    } else if (online !== null || draft !== null) {
      action = 'configure';
    }
  }
  return {
    agentId: agent.agentId,
    agentName: agent.agentName,
    editingStatus,
    online,
    draft,
    pending,
    references: agent.references,
    lockedPending,
    unknownState,
    unbound,
    action,
  };
}

export function hasOnlineReference(agent: SkillReferenceAgent | undefined | null): boolean {
  return Boolean(agent?.references?.some((ref) => ref.source === 'ONLINE'));
}
