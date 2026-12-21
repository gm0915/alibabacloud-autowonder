import { describe, expect, it } from 'vitest';
import type { AgentEnvironmentVariableRef } from './api';
import {
  diffEnvironmentBindings, hasPublishedEnvironmentBindings, publishedEnvironmentBindingIds,
  uniqueEnvironmentBindings,
} from './environmentBindings';

function binding(id: number, name = `VAR_${id}`): AgentEnvironmentVariableRef {
  return { id, name, description: null, value: '**' };
}

describe('diffEnvironmentBindings', () => {
  it('reports no changes when both versions are empty or missing', () => {
    const empty = diffEnvironmentBindings(undefined, null);
    expect(empty).toEqual({ added: [], removed: [], retained: [], hasChanges: false });
  });

  it('reports no changes when the draft matches the published bindings', () => {
    const diff = diffEnvironmentBindings([binding(1), binding(2)], [binding(1), binding(2)]);
    expect(diff.added).toEqual([]);
    expect(diff.removed).toEqual([]);
    expect(diff.retained.map(variable => variable.id)).toEqual([1, 2]);
    expect(diff.hasChanges).toBe(false);
  });

  it('detects draft additions and published removals', () => {
    const diff = diffEnvironmentBindings(
      [binding(1), binding(2)],
      [binding(2), binding(3)],
    );
    expect(diff.added.map(variable => variable.id)).toEqual([3]);
    expect(diff.removed.map(variable => variable.id)).toEqual([1]);
    expect(diff.retained.map(variable => variable.id)).toEqual([2]);
    expect(diff.hasChanges).toBe(true);
  });

  it('treats every draft binding as added when nothing is published yet', () => {
    const diff = diffEnvironmentBindings([], [binding(7)]);
    expect(diff.added.map(variable => variable.id)).toEqual([7]);
    expect(diff.removed).toEqual([]);
    expect(diff.hasChanges).toBe(true);
  });

  it('treats every published binding as removed when the draft is empty', () => {
    const diff = diffEnvironmentBindings([binding(9)], undefined);
    expect(diff.removed.map(variable => variable.id)).toEqual([9]);
    expect(diff.hasChanges).toBe(true);
  });

  it('deduplicates repeated bindings by id on both sides', () => {
    const diff = diffEnvironmentBindings([binding(1), binding(1)], [binding(1), binding(1), binding(2)]);
    expect(diff.retained.map(variable => variable.id)).toEqual([1]);
    expect(diff.added.map(variable => variable.id)).toEqual([2]);
  });
});

describe('publishedEnvironmentBindingIds', () => {
  it('returns the deduplicated published ids', () => {
    expect([...publishedEnvironmentBindingIds([binding(1), binding(1), binding(2)])]).toEqual([1, 2]);
    expect([...publishedEnvironmentBindingIds(undefined)]).toEqual([]);
  });
});

describe('hasPublishedEnvironmentBindings', () => {
  it('requires an online version unless the agent is offline with its approved version', () => {
    expect(hasPublishedEnvironmentBindings(undefined)).toBe(false);
    expect(hasPublishedEnvironmentBindings({ onlineVersionId: null, status: 'DRAFT' })).toBe(false);
    expect(hasPublishedEnvironmentBindings({ onlineVersionId: null, status: 'PENDING_REVIEW' })).toBe(false);
    expect(hasPublishedEnvironmentBindings({ onlineVersionId: 5, status: 'ONLINE' })).toBe(true);
    expect(hasPublishedEnvironmentBindings({ onlineVersionId: 5, status: 'PENDING_REVIEW' })).toBe(true);
    expect(hasPublishedEnvironmentBindings({ onlineVersionId: null, status: 'OFFLINE' })).toBe(true);
  });
});

describe('uniqueEnvironmentBindings', () => {
  it('deduplicates bindings by id', () => {
    expect(uniqueEnvironmentBindings([binding(1), binding(1), binding(2)]).map(variable => variable.id)).toEqual([1, 2]);
    expect(uniqueEnvironmentBindings(undefined)).toEqual([]);
  });
});
