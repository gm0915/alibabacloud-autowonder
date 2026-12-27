import type { ScopeConfig } from './types';

export interface ScopeCandidate {
  id: number;
  title?: string | null;
  workType?: string | null;
  priority?: number | null;
  statusName?: string | null;
  statusCategory?: string | null;
  tags?: string[] | null;
}

export type ScopeMatchReason = 'all' | 'no_rules' | 'whitelist' | 'rules' | 'out_of_scope';

export interface ScopeMatchResult {
  inScope: boolean;
  inWhitelist: boolean;
  reason: ScopeMatchReason;
}

export function parseWorkitemIds(raw: string): number[] {
  const seen = new Set<number>();
  for (const token of raw.split(/[\s,，;；]+/)) {
    const cleaned = token.trim().replace(/^#/, '');
    if (!cleaned) continue;
    const num = Number(cleaned);
    if (Number.isInteger(num) && num > 0) {
      seen.add(num);
    }
  }
  return Array.from(seen);
}

/**
 * Extracts positive numeric workitem IDs only when EVERY non-empty token in {@code raw}
 * looks like a workitem ID (e.g. "44064", "#44064", "44064, 44065").
 */
export function parsePureWorkitemIds(raw: string): number[] {
  const trimmed = raw.trim();
  if (!trimmed) return [];
  const tokens = trimmed.split(/[\s,，;；]+/).filter(Boolean);
  if (tokens.length === 0) return [];
  const ids: number[] = [];
  const seen = new Set<number>();
  for (const token of tokens) {
    const cleaned = token.replace(/^#/, '');
    if (!/^\d+$/.test(cleaned)) return [];
    const num = Number(cleaned);
    if (!Number.isSafeInteger(num) || num <= 0) return [];
    if (!seen.has(num)) {
      seen.add(num);
      ids.push(num);
    }
  }
  return ids;
}

export function parseScopeStrings(raw: string): string[] {
  const seen = new Set<string>();
  for (const token of raw.split(/[,，\n]+/)) {
    const trimmed = token.trim();
    if (trimmed) {
      seen.add(trimmed);
    }
  }
  return Array.from(seen);
}

export function hasNonIdScopeRules(scope: ScopeConfig): boolean {
  return scope.tags.length > 0
    || scope.workTypes.length > 0
    || scope.maxPriority !== null
    || scope.titleKeywords.length > 0;
}

/**
 * Mirrors backend {@code AutopilotContract.matchesScope} so the ScopeConfigModal can show
 * accurate live in-scope / out-of-scope feedback against unsaved draft rules.
 */
export function evaluateScopeMatch(candidate: ScopeCandidate, scope: ScopeConfig): ScopeMatchResult {
  const inWhitelist = scope.workitemIds.includes(candidate.id);
  if (scope.mode === 'ALL') {
    return { inScope: true, inWhitelist, reason: 'all' };
  }
  const hasOtherRules = hasNonIdScopeRules(scope);
  const hasAnyRules = scope.workitemIds.length > 0 || hasOtherRules;
  if (!hasAnyRules) {
    return { inScope: true, inWhitelist: false, reason: 'no_rules' };
  }
  if (inWhitelist) {
    return { inScope: true, inWhitelist: true, reason: 'whitelist' };
  }
  if (!hasOtherRules) {
    return { inScope: false, inWhitelist: false, reason: 'out_of_scope' };
  }
  if (scope.workTypes.length > 0) {
    const wt = (candidate.workType ?? '').trim().toUpperCase();
    const allowed = scope.workTypes.map((item) => item.trim().toUpperCase());
    if (!allowed.includes(wt)) {
      return { inScope: false, inWhitelist: false, reason: 'out_of_scope' };
    }
  }
  if (scope.maxPriority !== null) {
    if (candidate.priority == null || candidate.priority > scope.maxPriority) {
      return { inScope: false, inWhitelist: false, reason: 'out_of_scope' };
    }
  }
  if (scope.tags.length > 0) {
    const itemTags = (candidate.tags ?? []).map((tag) => tag.toLowerCase());
    const anyTag = scope.tags.some((required) => itemTags.includes(required.toLowerCase()));
    if (!anyTag) {
      return { inScope: false, inWhitelist: false, reason: 'out_of_scope' };
    }
  }
  if (scope.titleKeywords.length > 0) {
    const lowerTitle = (candidate.title ?? '').toLowerCase();
    const anyKw = scope.titleKeywords.some((kw) => kw.trim().length > 0 && lowerTitle.includes(kw.toLowerCase()));
    if (!anyKw) {
      return { inScope: false, inWhitelist: false, reason: 'out_of_scope' };
    }
  }
  return { inScope: true, inWhitelist: false, reason: 'rules' };
}
