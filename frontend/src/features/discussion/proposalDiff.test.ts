import { describe, expect, it } from 'vitest';
import { diffProposalLines } from './proposalDiff';

describe('diffProposalLines', () => {
  it('marks unchanged lines as same', () => {
    expect(diffProposalLines('a\nb', 'a\nb')).toEqual([
      { type: 'same', text: 'a' },
      { type: 'same', text: 'b' },
    ]);
  });

  it('marks removed and added lines around unchanged context', () => {
    expect(diffProposalLines('intro\nold\nend', 'intro\nnew\nend')).toEqual([
      { type: 'same', text: 'intro' },
      { type: 'removed', text: 'old' },
      { type: 'added', text: 'new' },
      { type: 'same', text: 'end' },
    ]);
  });

  it('flushes trailing removals and additions', () => {
    expect(diffProposalLines('a\nb', 'a')).toEqual([
      { type: 'same', text: 'a' },
      { type: 'removed', text: 'b' },
    ]);
    expect(diffProposalLines('a', 'a\nb')).toEqual([
      { type: 'same', text: 'a' },
      { type: 'added', text: 'b' },
    ]);
  });

  it('treats a missing side as empty', () => {
    expect(diffProposalLines(null, 'new')).toEqual([{ type: 'added', text: 'new' }]);
    expect(diffProposalLines('old', null)).toEqual([{ type: 'removed', text: 'old' }]);
    expect(diffProposalLines('', '')).toEqual([]);
  });

  it('falls back to a full replacement for oversized inputs', () => {
    const current = Array.from({ length: 2001 }, (_, index) => `c${index}`).join('\n');
    const proposed = Array.from({ length: 2001 }, (_, index) => `p${index}`).join('\n');

    const lines = diffProposalLines(current, proposed);

    expect(lines).toHaveLength(4002);
    expect(lines[0]).toEqual({ type: 'removed', text: 'c0' });
    expect(lines[2001]).toEqual({ type: 'added', text: 'p0' });
  });
});
