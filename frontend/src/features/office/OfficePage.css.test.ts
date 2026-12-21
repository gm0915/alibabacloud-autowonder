import { readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';

// vitest stubs CSS imports, so the frame-fill layout rules that keep the office page flush with
// .aw-content-frame and preserve fullscreen/expanded overrides are only observable on disk.
const css = readFileSync(
  resolve(dirname(fileURLToPath(import.meta.url)), 'OfficePage.css'),
  'utf8',
);

function ruleBodies(selector: string): string[] {
  const marker = `${selector} {`;
  const bodies: string[] = [];
  let from = 0;
  for (;;) {
    const idx = css.indexOf(marker, from);
    if (idx === -1) break;
    const start = idx + marker.length;
    const end = css.indexOf('}', start);
    expect(end, `unterminated rule for ${selector}`).toBeGreaterThan(start);
    bodies.push(css.slice(start, end).replace(/\s+/g, ' ').trim());
    from = end + 1;
  }
  return bodies;
}

function rule(selector: string): string {
  const bodies = ruleBodies(selector);
  expect(bodies.length, `no rule for ${selector}`).toBeGreaterThanOrEqual(1);
  return bodies[0];
}

function mediaBlocks(query: string): string[] {
  const marker = `@media ${query} {`;
  const blocks: string[] = [];
  let from = 0;
  for (;;) {
    const start = css.indexOf(marker, from);
    if (start === -1) break;
    let depth = 0;
    let end = -1;
    for (let i = start + marker.length - 1; i < css.length; i += 1) {
      if (css[i] === '{') depth += 1;
      else if (css[i] === '}') {
        depth -= 1;
        if (depth === 0) {
          end = i;
          break;
        }
      }
    }
    expect(end, `unterminated media block for ${query}`).toBeGreaterThan(start);
    blocks.push(css.slice(start + marker.length, end));
    from = end + 1;
  }
  return blocks;
}

const frameSelector = 'html .aw-content-frame:has(> .awo)';
const fillSelector =
  'html .aw-content-frame > .awo:not(:fullscreen):not(.awo--expanded)';
const stageSelector = `${fillSelector} .awo-stage`;
const gridSelector = `${fillSelector} .awo-grid`;
const sidebarSelector = `${fillSelector} .awo-sidebar`;

describe('OfficePage.css frame fill', () => {
  it('removes the content frame padding only when it directly wraps .awo', () => {
    const body = rule(frameSelector);
    expect(body).toContain('padding: 0');
    expect(frameSelector).toContain(':has(> .awo)');
  });

  it('makes .awo fill the content frame with inherited radius and no own border', () => {
    const body = rule(fillSelector);
    expect(body).toContain('min-height: 100%');
    expect(body).toContain('border: 0');
    expect(body).toContain('border-radius: inherit');
    expect(fillSelector).toContain(':not(:fullscreen)');
    expect(fillSelector).toContain(':not(.awo--expanded)');
  });

  it('sizes the stage to the viewport only at >=881px inside the content frame', () => {
    const block = mediaBlocks('(min-width: 881px)').find((b) =>
      b.includes(`${stageSelector} {`),
    );
    expect(block, 'stage rule missing from 881px media blocks').toBeDefined();
    const idx = block!.indexOf(`${stageSelector} {`);
    expect(idx, 'stage rule missing from 881px media block').toBeGreaterThanOrEqual(0);
    const start = idx + stageSelector.length + 1;
    const body = block!.slice(start, block!.indexOf('}', start)).replace(/\s+/g, ' ').trim();
    expect(body).toContain(
      'height: clamp(570px, calc(100svh - 74px - 2 * clamp(12px, 1.5vw, 24px)), 850px)',
    );
    expect(stageSelector).toContain(':not(:fullscreen)');
    expect(stageSelector).toContain(':not(.awo--expanded)');
  });

  it('caps the grid row and scrolls the sidebar within the same viewport budget', () => {
    const ruleBody = (selector: string): string => {
      const block = mediaBlocks('(min-width: 881px)').find((b) =>
        b.includes(`${selector} {`),
      );
      expect(block, `no 881px rule for ${selector}`).toBeDefined();
      const idx = block!.indexOf(`${selector} {`);
      const start = idx + selector.length + 1;
      return block!.slice(start, block!.indexOf('}', start)).replace(/\s+/g, ' ').trim();
    };

    const grid = ruleBody(gridSelector);
    expect(grid).toContain(
      'height: clamp(570px, calc(100svh - 74px - 2 * clamp(12px, 1.5vw, 24px)), 850px)',
    );
    expect(grid).toContain('grid-template-rows: minmax(0, 1fr)');
    expect(grid).toContain('align-items: stretch');
    expect(gridSelector).toContain(':not(:fullscreen)');
    expect(gridSelector).toContain(':not(.awo--expanded)');

    const sidebar = ruleBody(sidebarSelector);
    expect(sidebar).toContain('min-height: 0');
    expect(sidebar).toContain('overflow-y: auto');
    expect(sidebarSelector).toContain(':not(:fullscreen)');
    expect(sidebarSelector).toContain(':not(.awo--expanded)');
  });

  it('keeps fullscreen and expanded overrides intact', () => {
    const root = rule('.awo:is(:fullscreen, .awo--expanded)');
    expect(root).toContain('border-radius: 0');
    expect(root).toContain('border: 0');
    const stage = rule('.awo:is(:fullscreen, .awo--expanded) .awo-stage');
    expect(stage).toContain('height: auto');
    const sidebar = rule('.awo:is(:fullscreen, .awo--expanded) .awo-sidebar > :last-child');
    expect(sidebar).toContain('flex-grow: 1');
  });

  it('leaves the standalone preview shell and base .awo card untouched', () => {
    expect(rule('.awo-preview')).toContain('min-height: 100svh');
    const base = rule('.awo');
    expect(base).toContain('border-radius: 18px');
    expect(base).toContain('border: 1px solid #282f40');
    expect(frameSelector).toContain('.aw-content-frame');
    expect(fillSelector).toContain('.aw-content-frame > .awo');
    expect(stageSelector).toContain('.aw-content-frame > .awo');
  });
});
