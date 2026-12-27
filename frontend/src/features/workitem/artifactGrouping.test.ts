import { describe, expect, it } from 'vitest';
import type { Artifact } from '@/shared/types/workitem';
import { artifactCategories, artifactCategory, artifactReadingCategory, artifactsForReadingCategory, imageArtifactsInNaturalOrder } from './artifactGrouping';

const artifact = (id: number, dispatchId: number): Artifact => ({ id, dispatchId, workitemId: 1, name: 'artifacts/output/deliverables/report.md', type: 'MARKDOWN', size: null, gmtCreate: '' });

describe('artifact grouping and categories', () => {
  it('prioritizes conclusions and reports while folding metadata and preserving snapshots', () => {
    const files = [
      { name: 'evidence/triage-report.md', type: 'EVIDENCE' },
      { name: 'handoff/summary.md', type: 'HANDOFF' },
      { name: 'deliverables/runtime-source-revision.json', type: 'DELIVERABLE' },
      { name: 'handoff/metadata.json', type: 'HANDOFF' },
      { name: 'attempts/1/handoff/summary.md', type: 'SNAPSHOT' },
      { name: 'evidence/check.log', type: 'EVIDENCE' },
      { name: 'new-report.md', type: 'FUTURE_TYPE' },
    ].map((file, index) => ({ ...artifact(index, 10), ...file }));
    expect(files.map(artifactReadingCategory)).toEqual(['evidence', 'handoff', 'runtime', 'runtime', 'runtime', 'evidence', 'other']);
    expect(artifactsForReadingCategory([...files].reverse(), 'evidence').map(file => file.name)).toEqual(['evidence/triage-report.md', 'evidence/check.log']);
    expect(artifactsForReadingCategory(files, 'handoff').map(file => file.name)).toEqual(['handoff/summary.md']);
    expect(artifactCategories.flatMap(category => artifactsForReadingCategory(files, category.key)).map(file => file.id).sort()).toEqual(files.map(file => file.id).sort());
  });

  it('uses server types regardless of filenames, retaining future and missing types', () => {
    const types = ['DELIVERABLE', 'PATCH', 'HANDOFF', 'EVIDENCE', 'LEARNING', 'SNAPSHOT', 'RUNTIME', 'NEW_KIND', 'FILE', ''];
    expect(types.map(type => artifactCategory({ type }))).toEqual(['deliverables', 'patch', 'handoff', 'evidence', 'learning', 'runtime', 'runtime', 'other', 'other', 'other']);
    expect(artifactCategory({ type: ' evidence ' })).toBe('evidence');
    expect(artifactCategories.map(category => types.filter(type => artifactCategory({ type }) === category.key).length).reduce((a, b) => a + b)).toBe(types.length);
  });

  it('keeps only images in numeric filename order so screenshots page in generation order', () => {
    const files = [
      { name: 'evidence/screenshots/cw7965-e10-after.png', type: 'EVIDENCE' },
      { name: 'evidence/report.pdf', type: 'EVIDENCE' },
      { name: 'evidence/screenshots/cw7965-e2-after.png', type: 'EVIDENCE' },
      { name: 'evidence/screenshots/cw7965-E1-AFTER.PNG', type: 'EVIDENCE' },
      { name: 'evidence/notes.md', type: 'EVIDENCE' },
    ].map((file, index) => ({ ...artifact(index + 1, 10), ...file }));
    expect(imageArtifactsInNaturalOrder(files).map(file => file.name)).toEqual([
      'evidence/screenshots/cw7965-E1-AFTER.PNG',
      'evidence/screenshots/cw7965-e2-after.png',
      'evidence/screenshots/cw7965-e10-after.png',
    ]);
    expect(imageArtifactsInNaturalOrder([])).toEqual([]);
  });

  it('breaks ties between identical screenshot names by artifact id', () => {
    const first = { ...artifact(9, 10), name: 'evidence/shot.png' };
    const second = { ...artifact(3, 10), name: 'artifacts/output/evidence/shot.png' };
    expect(imageArtifactsInNaturalOrder([first, second]).map(file => file.id)).toEqual([3, 9]);
  });
});
