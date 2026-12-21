import type { Agent, AgentEnvironmentVariableRef } from './api';

/** Binding source relative to the published (online) version. */
export type EnvironmentBindingState = 'published' | 'pending';

export interface EnvironmentBindingDiff {
  /** Bindings present only in the draft. */
  added: AgentEnvironmentVariableRef[];
  /** Published bindings the draft unbinds. */
  removed: AgentEnvironmentVariableRef[];
  /** Bindings present in both versions. */
  retained: AgentEnvironmentVariableRef[];
  hasChanges: boolean;
}

function uniqueById(list: readonly AgentEnvironmentVariableRef[] | null | undefined) {
  return [...new Map((list ?? []).map(variable => [variable.id, variable])).values()];
}

export function publishedEnvironmentBindingIds(
  published: readonly AgentEnvironmentVariableRef[] | null | undefined,
): Set<number> {
  return new Set(uniqueById(published).map(variable => variable.id));
}

export function uniqueEnvironmentBindings(
  list: readonly AgentEnvironmentVariableRef[] | null | undefined,
): AgentEnvironmentVariableRef[] {
  return uniqueById(list);
}

/**
 * Whether the agent has a published version whose bindings are effective. A never-published
 * agent under review (PENDING_REVIEW with no online version) only has a pending version, even
 * though the API serves that version's bindings as the display snapshot. OFFLINE clears
 * onlineVersionId but keeps the approved version as the published configuration.
 */
export function hasPublishedEnvironmentBindings(
  agent: Pick<Agent, 'onlineVersionId' | 'status'> | null | undefined,
): boolean {
  if (!agent) {
    return false;
  }
  return agent.onlineVersionId != null || agent.status === 'OFFLINE';
}

export function diffEnvironmentBindings(
  published: readonly AgentEnvironmentVariableRef[] | null | undefined,
  draft: readonly AgentEnvironmentVariableRef[] | null | undefined,
): EnvironmentBindingDiff {
  const publishedList = uniqueById(published);
  const draftList = uniqueById(draft);
  const publishedIds = new Set(publishedList.map(variable => variable.id));
  const draftIds = new Set(draftList.map(variable => variable.id));
  const added = draftList.filter(variable => !publishedIds.has(variable.id));
  const removed = publishedList.filter(variable => !draftIds.has(variable.id));
  return {
    added,
    removed,
    retained: draftList.filter(variable => publishedIds.has(variable.id)),
    hasChanges: added.length > 0 || removed.length > 0,
  };
}
