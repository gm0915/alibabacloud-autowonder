import { readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';

// jsdom 不做布局，移动 Dock 的弹性宽度分配只能在磁盘 CSS 文本上校验。
const css = readFileSync(
  resolve(dirname(fileURLToPath(import.meta.url)), 'AgentDetailPage.css'),
  'utf8',
);

function blocksOf(selector: string): string[] {
  const escaped = selector.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  const pattern = new RegExp(`${escaped}\\s*\\{([^}]*)\\}`, 'g');
  return [...css.matchAll(pattern)].map((match) => match[1].replace(/\s+/g, ' ').trim());
}

describe('AgentDetailPage.css 移动端底部操作栏宽度分配', () => {
  const dock = '.aw-detail-dock';

  it('主操作容器获得 2 倍弹性宽度，同级任务列表按钮以 0 基准等分', () => {
    const workitems = blocksOf(`html[data-ui-layout='mobile'] ${dock} > .ant-btn.aw-agent-workitems`);
    expect(workitems).toHaveLength(1);
    expect(workitems[0]).toContain('flex: 1 1 0');
    const actions = blocksOf(`html[data-ui-layout='mobile'] ${dock} > .aw-agent-head-actions`);
    expect(actions).toHaveLength(1);
    expect(actions[0]).toContain('flex: 2 1 0');
  });

  it('只在带主操作容器的 Dock 生效，不改共享底部操作栏规则', () => {
    const dockLines = css.split('\n').filter((line) => line.includes('.aw-detail-dock'));
    expect(dockLines.length).toBeGreaterThan(0);
    expect(dockLines.every((line) => line.includes('.aw-agent-') && !line.includes(':has('))).toBe(true);
  });

  it('主按钮保留整宽、44px 触控高度与按词换行', () => {
    const button = blocksOf("html[data-ui-layout='mobile'] .aw-agent-head-actions .ant-btn");
    expect(button).toHaveLength(1);
    expect(button[0]).toContain('width: 100%');
    expect(button[0]).toContain('min-height: 44px');
    expect(button[0]).toContain('white-space: normal');
    expect(button[0]).toContain('word-break: normal');
  });
});
