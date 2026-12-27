import { readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';

// vitest 会桩掉 CSS 导入且 jsdom 不做布局，移动端触控与窄屏防溢出只能在磁盘文本上校验。
const here = dirname(fileURLToPath(import.meta.url));
const css = readFileSync(resolve(here, 'QuickDecisionCard.css'), 'utf8');
const detailSource = readFileSync(resolve(here, '../WorkitemDetailPage.tsx'), 'utf8');

function blocksOf(selector: string): string[] {
  const escaped = selector.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  const pattern = new RegExp(`${escaped}\\s*\\{([^}]*)\\}`, 'g');
  return [...css.matchAll(pattern)].map((match) => match[1]);
}

function singleBlock(selector: string): string {
  const blocks = blocksOf(selector);
  expect(blocks).toHaveLength(1);
  return blocks[0];
}

describe('QuickDecisionCard.css 移动端触控与窄屏防溢出', () => {
  const touchSelectors = [
    "html[data-ui-layout='mobile'] .aw-decision-trigger.ant-btn",
    "html[data-ui-layout='mobile'] .aw-decision-option-head .ant-btn",
    "html[data-ui-layout='mobile'] .aw-decision-actions .ant-btn",
    "html[data-ui-layout='mobile'] .aw-decision-content > .ant-btn",
    "html[data-ui-layout='mobile'] .aw-decision-input > .ant-btn",
  ];

  it('移动端主要按钮统一满足 44px 触控高度并允许换行', () => {
    for (const selector of touchSelectors) {
      expect(css).toContain(selector);
    }
    const group = css.match(/html\[data-ui-layout='mobile'\] \.aw-decision-trigger\.ant-btn,[\s\S]*?\{([^}]*)\}/)?.[1] ?? '';
    expect(group).toContain('min-height: 44px');
    expect(group).toContain('height: auto');
    expect(group).toContain('white-space: normal');
    expect(group).toContain('overflow-wrap: anywhere');
    const trigger = singleBlock("html[data-ui-layout='mobile'] .aw-decision-trigger.ant-btn");
    expect(trigger).toContain('padding-inline: 14px');
  });

  it('移动端选项按钮整行铺开、详情折叠项提供 44px 触控高度', () => {
    const option = singleBlock("html[data-ui-layout='mobile'] .aw-decision-option-head .ant-btn");
    expect(option).toContain('flex: 1 1 100%');
    expect(option).toContain('justify-content: flex-start');
    expect(option).toContain('text-align: start');
    const actions = singleBlock("html[data-ui-layout='mobile'] .aw-decision-actions .ant-btn");
    expect(actions).toContain('flex: 1 1 auto');
    const summary = singleBlock("html[data-ui-layout='mobile'] .aw-decision-content summary");
    expect(summary).toContain('min-height: 44px');
  });

  it('卡片与弹框在窄屏收敛宽度，长文本可断行不撑宽', () => {
    const card = singleBlock('.aw-quick-decision');
    expect(card).toContain('min-width: 0');
    expect(card).toContain('max-width: 100%');
    const modal = singleBlock('.aw-decision-modal');
    expect(modal).toContain('max-width: calc(100vw - 24px)');
    expect(blocksOf('.aw-decision-modal .ant-modal-body').some(rule => rule.includes('overflow-x: hidden'))).toBe(true);
    const overflowGroup = css.match(/\.aw-decision-question,\n\.aw-decision-summary,\n\.aw-decision-option,\n\.aw-decision-tradeoff,\n\.aw-decision-tradeoff-list,\n\.aw-decision-detail-body,\n\.aw-decision-instruction \{([^}]*)\}/)?.[1] ?? '';
    expect(overflowGroup).toContain('min-width: 0');
    expect(overflowGroup).toContain('max-width: 100%');
    expect(overflowGroup).toContain('overflow-wrap: anywhere');
    expect(blocksOf('.aw-decision-option-head .ant-btn').some(rule => rule.includes('min-width: 0') && rule.includes('max-width: 100%'))).toBe(true);
    expect(blocksOf('.aw-decision-trigger.ant-btn').some(rule => rule.includes('height: auto') && rule.includes('white-space: normal'))).toBe(true);
  });

  it('360px 窄屏下摘要单列、选项与操作按钮占满整行', () => {
    const narrow = css.slice(css.indexOf('@media (max-width: 360px)'));
    expect(narrow).toContain('grid-template-columns: minmax(0, 1fr)');
    expect(narrow).toContain('flex-basis: 100%');
    expect(narrow).toContain('flex: 1 1 100%');
    const mobileSummary = singleBlock("html[data-ui-layout='mobile'] .aw-decision-summary-row");
    expect(mobileSummary).toContain('minmax(0, auto) minmax(0, 1fr)');
  });

  it('移动端摘要键允许折行，避免长标签挤压正文', () => {
    const key = singleBlock("html[data-ui-layout='mobile'] .aw-decision-summary-key");
    expect(key).toContain('white-space: normal');
    expect(key).toContain('overflow-wrap: anywhere');
  });
});

describe('WorkitemDetailPage aw-wi-flow 可见性与 QuickDecisionCard 落点', () => {
  it('沿用主干 overview 门控，并在 HumanInterventionAlert 与 DispatchRequests 之间渲染 QuickDecisionCard', () => {
    expect(detailSource).toContain("const overview = !isMobile || (!fullPage && section === 'overview');");
    const flowStart = detailSource.indexOf('<div className="aw-wi-flow" hidden={!overview}>');
    expect(flowStart).toBeGreaterThan(-1);
    const flowEnd = detailSource.indexOf('</div>', flowStart);
    const flow = detailSource.slice(flowStart, flowEnd);
    const alertIndex = flow.indexOf('<HumanInterventionAlert');
    const quickIndex = flow.indexOf('showQuickDecision && <QuickDecisionCard');
    const dispatchIndex = flow.indexOf('<DispatchRequests');
    expect(alertIndex).toBeGreaterThan(-1);
    expect(quickIndex).toBeGreaterThan(alertIndex);
    expect(dispatchIndex).toBeGreaterThan(quickIndex);
  });

  it('不扩大自动决策入口条件：仅待决策或可推进的开发中工单显示', () => {
    expect(detailSource).toContain("const pendingDecision = isPendingDecision(workitem);");
    expect(detailSource).toContain("&& workitem.statusCategory === 'IN_PROGRESS'");
    expect(detailSource).toContain('&& workitem.progressAvailable === true;');
    expect(detailSource).toContain('const showQuickDecision = pendingDecision || progressActionable;');
  });
});
