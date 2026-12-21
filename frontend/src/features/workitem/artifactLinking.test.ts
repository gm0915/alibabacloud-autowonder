import { describe, expect, it } from 'vitest';
import type { Artifact } from '@/shared/types/workitem';
import { findArtifactForPath, splitArtifactPathSegments } from '@/shared/lib/artifactLinking';

const artifact = (id: number, name: string): Artifact => ({
  id,
  workitemId: 1,
  dispatchId: 10,
  name,
  type: 'DELIVERABLE',
  size: 100,
  gmtCreate: '2026-07-28T10:00:00Z',
});

describe('artifactLinking', () => {
  it('matches full runtime paths and stripped artifacts output paths', () => {
    const artifacts = [
      artifact(1, 'deliverables/step-400176-completion-report.md'),
    ];

    expect(findArtifactForPath('artifacts/output/deliverables/step-400176-completion-report.md', artifacts)?.id).toBe(1);
    expect(findArtifactForPath('deliverables/step-400176-completion-report.md', artifacts)?.id).toBe(1);
  });

  it('matches a unique basename but rejects ambiguous basenames', () => {
    expect(findArtifactForPath('step-400176-completion-report.md', [
      artifact(1, 'deliverables/step-400176-completion-report.md'),
    ])?.id).toBe(1);

    expect(findArtifactForPath('report.md', [
      artifact(1, 'deliverables/report.md'),
      artifact(2, 'evidence/report.md'),
    ])).toBeNull();
  });

  it('matches task package paths back to uploaded artifacts output paths', () => {
    expect(findArtifactForPath(
      'artifacts/input/teammates/测试工程师/artifacts/output/deliverables/step-400174-test-report.md',
      [
        artifact(26007, 'artifacts/output/deliverables/step-400174-test-report.md'),
        artifact(51432, 'artifacts/output/deliverables/step-400174-test-report.md'),
      ],
    )?.id).toBe(51432);
  });

  it('matches task package paths back to non-output artifact root paths', () => {
    expect(findArtifactForPath(
      'artifacts/input/teammates/测试工程师/observability/events.jsonl',
      [
        artifact(1, 'result/events.jsonl'),
        artifact(2, 'observability/events.jsonl'),
      ],
    )?.id).toBe(2);

    expect(findArtifactForPath(
      'artifacts/input/teammates/测试工程师/result/runtime-result.json',
      [
        artifact(3, 'observability/runtime-result.json'),
        artifact(4, 'result/runtime-result.json'),
      ],
    )?.id).toBe(4);
  });

  it('uses the newest exact artifact path match when the same artifact was recorded more than once', () => {
    expect(findArtifactForPath(
      'artifacts/output/deliverables/step-400174-test-report.md',
      [
        artifact(26007, 'artifacts/output/deliverables/step-400174-test-report.md'),
        artifact(51432, 'artifacts/output/deliverables/step-400174-test-report.md'),
      ],
    )?.id).toBe(51432);
  });

  it('bridges unique subdirectory references to registered artifact output paths', () => {
    const artifacts = [
      artifact(1, 'artifacts/output/deliverables/需求方案.md'),
      artifact(2, 'artifacts/output/deliverables/release-approval-request.md'),
    ];

    expect(findArtifactForPath('deliverables/需求方案.md', artifacts)?.id).toBe(1);
    expect(findArtifactForPath('./deliverables/需求方案.md', artifacts)?.id).toBe(1);
    expect(findArtifactForPath('deliverables\\需求方案.md', artifacts)?.id).toBe(1);
    expect(findArtifactForPath('deliverables/release-approval-request.md', artifacts)?.id).toBe(2);
    expect(findArtifactForPath('artifacts/output/deliverables/需求方案.md', artifacts)?.id).toBe(1);
  });

  it('prefers exact artifact matches before subdirectory suffix bridging', () => {
    const exactNames = [artifact(1, 'b/report.md'), artifact(2, 'a/b/report.md')];
    expect(findArtifactForPath('b/report.md', exactNames)?.id).toBe(1);

    const outputNames = [
      artifact(3, 'artifacts/output/b/report.md'),
      artifact(4, 'artifacts/output/a/b/report.md'),
    ];
    expect(findArtifactForPath('output/b/report.md', outputNames)?.id).toBe(3);
  });

  it('keeps ambiguity protection and full path segments when bridging subdirectory references', () => {
    const ambiguous = [
      artifact(1, 'artifacts/output/a/sub/report.md'),
      artifact(2, 'artifacts/output/b/sub/report.md'),
    ];
    expect(findArtifactForPath('sub/report.md', ambiguous)).toBeNull();

    const wrongSuffix = [artifact(3, 'artifacts/output/deliverables/需求方案.md')];
    expect(findArtifactForPath('other/需求方案.md', wrongSuffix)).toBeNull();
    expect(findArtifactForPath('deliverables/需求方案.md', wrongSuffix)?.id).toBe(3);
  });

  it('uses the newest duplicate artifact when bridging subdirectory references', () => {
    expect(findArtifactForPath('deliverables/report.md', [
      artifact(1, 'artifacts/output/deliverables/report.md'),
      artifact(2, 'artifacts/output/deliverables/report.md'),
    ])?.id).toBe(2);
  });

  it('splits comment text into plain text and artifact path candidates', () => {
    const segments = splitArtifactPathSegments('证据：artifacts/output/evidence/report.md 和 observability/events.jsonl 和 insights-cost-card.png。');

    expect(segments).toEqual([
      { type: 'text', value: '证据：' },
      { type: 'candidate', value: 'artifacts/output/evidence/report.md' },
      { type: 'text', value: ' 和 ' },
      { type: 'candidate', value: 'observability/events.jsonl' },
      { type: 'text', value: ' 和 ' },
      { type: 'candidate', value: 'insights-cost-card.png' },
      { type: 'text', value: '。' },
    ]);
  });

  it('splits video artifact paths into candidates', () => {
    const segments = splitArtifactPathSegments('视频证据：artifacts/output/evidence/demo.mp4 和 observability/replay.webm。');

    expect(segments).toEqual([
      { type: 'text', value: '视频证据：' },
      { type: 'candidate', value: 'artifacts/output/evidence/demo.mp4' },
      { type: 'text', value: ' 和 ' },
      { type: 'candidate', value: 'observability/replay.webm' },
      { type: 'text', value: '。' },
    ]);
  });

  it('does not split protected markdown links, html anchors, urls, or code spans', () => {
    const content = [
      '[report](artifacts/output/report.md)',
      '<a href="artifacts/output/report.md">report.md</a>',
      'https://example.com/artifacts/output/report.md',
      '`artifacts/output/report.md`',
      'plain artifacts/output/report.md',
    ].join('\n');

    expect(splitArtifactPathSegments(content)).toEqual([
      {
        type: 'text',
        value: [
          '[report](artifacts/output/report.md)',
          '<a href="artifacts/output/report.md">report.md</a>',
          'https://example.com/artifacts/output/report.md',
          '`artifacts/output/report.md`',
          'plain ',
        ].join('\n'),
      },
      { type: 'candidate', value: 'artifacts/output/report.md' },
    ]);
  });
});
