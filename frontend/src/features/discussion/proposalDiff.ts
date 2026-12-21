export type ProposalDiffLineType = 'same' | 'added' | 'removed';

export interface ProposalDiffLine {
  type: ProposalDiffLineType;
  text: string;
}

function splitLines(value: string | null): string[] {
  if (value === null || value === '') {
    return [];
  }
  return value.split('\n');
}

const DIFF_CELL_LIMIT = 4_000_000;

export function diffProposalLines(current: string | null, proposed: string | null): ProposalDiffLine[] {
  const currentLines = splitLines(current);
  const proposedLines = splitLines(proposed);
  if (currentLines.length * proposedLines.length > DIFF_CELL_LIMIT) {
    return [
      ...currentLines.map((text) => ({ type: 'removed' as const, text })),
      ...proposedLines.map((text) => ({ type: 'added' as const, text })),
    ];
  }
  const width = proposedLines.length + 1;
  const table = new Array<number>((currentLines.length + 1) * width).fill(0);
  for (let i = currentLines.length - 1; i >= 0; i -= 1) {
    for (let j = proposedLines.length - 1; j >= 0; j -= 1) {
      table[i * width + j] = currentLines[i] === proposedLines[j]
        ? table[(i + 1) * width + j + 1] + 1
        : Math.max(table[(i + 1) * width + j], table[i * width + j + 1]);
    }
  }
  const lines: ProposalDiffLine[] = [];
  let i = 0;
  let j = 0;
  while (i < currentLines.length && j < proposedLines.length) {
    if (currentLines[i] === proposedLines[j]) {
      lines.push({ type: 'same', text: currentLines[i] });
      i += 1;
      j += 1;
    } else if (table[(i + 1) * width + j] >= table[i * width + j + 1]) {
      lines.push({ type: 'removed', text: currentLines[i] });
      i += 1;
    } else {
      lines.push({ type: 'added', text: proposedLines[j] });
      j += 1;
    }
  }
  while (i < currentLines.length) {
    lines.push({ type: 'removed', text: currentLines[i] });
    i += 1;
  }
  while (j < proposedLines.length) {
    lines.push({ type: 'added', text: proposedLines[j] });
    j += 1;
  }
  return lines;
}
