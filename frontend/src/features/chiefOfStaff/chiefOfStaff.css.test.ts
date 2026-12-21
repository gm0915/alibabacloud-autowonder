import { readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';

// vitest stubs CSS imports, so the pointer-events layering that removes the tucked launcher's
// transparent dead zone can only be observed on disk. A component test would still pass if these
// declarations were removed, which is exactly the regression this file guards.
const css = readFileSync(
  resolve(dirname(fileURLToPath(import.meta.url)), 'chiefOfStaff.css'),
  'utf8',
);

function rule(selector: string): string {
  const marker = `${selector} {`;
  const boundary = css.indexOf(`\n${marker}`);
  const start = css.startsWith(marker) ? 0 : boundary === -1 ? -1 : boundary + 1;
  expect(start, `no rule for ${selector}`).toBeGreaterThanOrEqual(0);
  const end = css.indexOf('}', start);
  expect(end, `unterminated rule for ${selector}`).toBeGreaterThan(start);
  return css.slice(start + selector.length + 2, end).replace(/\s+/g, ' ').trim();
}

describe('chiefOfStaff.css launcher hit area', () => {
  it('keeps the fixed positioning root out of hit testing so the tucked launcher leaves no dead zone', () => {
    expect(rule('.aw-chief')).toContain('pointer-events: none');
  });

  it('restores hit testing on the launcher row and the panel', () => {
    expect(rule('.aw-chief-launch, .aw-chief-panel')).toContain('pointer-events: auto');
  });
});