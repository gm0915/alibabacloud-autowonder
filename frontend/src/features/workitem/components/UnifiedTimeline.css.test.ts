import { readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';

// jsdom 不做布局，条目间距与竖线截断只能在磁盘 CSS 文本上校验。
const here = dirname(fileURLToPath(import.meta.url));
const css = readFileSync(resolve(here, 'UnifiedTimeline.css'), 'utf8');

function blocksOf(selector: string): string[] {
  const escaped = selector.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  // 仅匹配行首的独立选择器，避免命中 [data-mobile-timeline] 等前缀覆盖规则
  const pattern = new RegExp(`(?:^|\\n)\\s*${escaped}\\s*\\{([^}]*)\\}`, 'g');
  return [...css.matchAll(pattern)].map((match) => normalize(match[1]));
}

function normalize(block: string): string {
  return block.replace(/\s+/g, '');
}

function ruleBlock(pattern: RegExp): string {
  return normalize([...css.matchAll(pattern)][0][1]);
}

describe('UnifiedTimeline.css 时间线条目间距', () => {
  it('条目间距由 padding-bottom 收紧为 16px', () => {
    const blocks = blocksOf('.aw-tl-entry');
    expect(blocks).toHaveLength(1);
    expect(blocks[0]).toContain('padding-bottom:16px');
    expect(blocks[0]).not.toContain('padding-bottom:24px');
  });

  it('间距不改为 margin，避免 ::before 竖线在条目之间断开', () => {
    expect(blocksOf('.aw-tl-entry')[0]).not.toContain('margin-bottom');
    expect(blocksOf('.aw-tl-entry')[0]).not.toContain('margin:');
  });

  it('末条不额外留白，与输入框间距仍由 composer margin-top 提供', () => {
    expect(blocksOf('.aw-tl-entry:last-child')[0]).toContain('padding-bottom:0');
    expect(blocksOf('.aw-review-composer')[0]).toContain('margin-top:16px');
  });
});

describe('UnifiedTimeline.css 轴线与截断规则保持不变', () => {
  it('竖线铺满含 padding 的条目盒，保证跨条目连续', () => {
    const lineRule = blocksOf('.aw-tl-entry::before')[0];
    expect(lineRule).toContain('position:absolute');
    expect(lineRule).toContain('left:14px');
    expect(lineRule).toContain('top:0');
    expect(lineRule).toContain('bottom:0');
    expect(lineRule).toContain('width:1px');
  });

  it('首条自头像中心 14px 起，末条止于 14px，单条不画线', () => {
    expect(blocksOf('.aw-tl-entry:first-child::before')[0]).toContain('top:14px');
    const lastRule = blocksOf('.aw-tl-entry:last-child::before')[0];
    expect(lastRule).toContain('top:0');
    expect(lastRule).toContain('bottom:auto');
    expect(lastRule).toContain('height:14px');
    expect(blocksOf('.aw-tl-entry:first-child:last-child::before')[0]).toContain('display:none');
  });
});

describe('UnifiedTimeline.css 条目内部布局与列宽保持不变', () => {
  it('评论与事件行均为 28px 头像槽 + 12px 列间距', () => {
    const columnsRule = ruleBlock(/\.aw-tlc,\s*\.aw-tle\s*\{([^}]*)\}/g);
    expect(columnsRule).toContain('grid-template-columns:28pxminmax(0,1fr)');
    expect(columnsRule).toContain('gap:12px');
  });

  it('头部 28px、正文 8px 的行内间距未调整', () => {
    expect(blocksOf('.aw-tlc-head')[0]).toContain('min-height:28px');
    expect(blocksOf('.aw-tle-head')[0]).toContain('min-height:28px');
    expect(blocksOf('.aw-tlc-body')[0]).toContain('margin-top:8px');
  });
});