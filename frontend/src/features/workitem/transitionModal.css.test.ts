import { readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';

// vitest 会桩掉 CSS 导入且 jsdom 不做布局，备注框与计数的几何只能在磁盘文本上校验。
const here = dirname(fileURLToPath(import.meta.url));
const css = readFileSync(resolve(here, 'transitionModal.css'), 'utf8');
const reasonBlock = css.match(/\.aw-transition-reason\s*\{([^}]*)\}/)?.[1] ?? '';
const focusBlock = css.match(/\.aw-transition-reason:focus-within\s*\{([^}]*)\}/)?.[1] ?? '';
const detailSource = readFileSync(resolve(here, 'WorkitemDetailPage.tsx'), 'utf8');
const followingSource = readFileSync(resolve(here, '../workbench/useFollowingStatusTransition.tsx'), 'utf8');
const recBlock = css.match(/\.aw-state-opt\.is-rec:not\(\.is-on\)\s*\{([^}]*)\}/)?.[1] ?? '';
const selectedBlock = css.match(/\.aw-state-opt\.is-on\s*\{([^}]*)\}/)?.[1] ?? '';
const badgeBlock = css.match(/\.aw-state-rec-badge\s*\{([^}]*)\}/)?.[1] ?? '';

describe('transitionModal.css 推荐与选中态分离', () => {
  it('推荐未选中只用主色描边', () => {
    expect(recBlock).toContain('border-color: var(--aw-primary)');
    expect(recBlock).not.toContain('background');
  });

  it('选中用主色浅底并叠加外环，与仅推荐可区分', () => {
    expect(selectedBlock).toContain('background: var(--aw-primary-weak)');
    expect(selectedBlock).toContain('border-color: var(--aw-primary)');
    expect(selectedBlock).toContain('box-shadow: inset 0 0 0 1px var(--aw-primary)');
  });

  it('推荐角标使用主色弱底强调', () => {
    expect(badgeBlock).toContain('background: var(--aw-primary-weak)');
    expect(badgeBlock).toContain('color: var(--aw-accent-text)');
  });

  it('详情页与工作台弹窗都渲染推荐角标与推荐态类名', () => {
    for (const source of [detailSource, followingSource]) {
      expect(source).toContain('aw-state-rec-badge');
      expect(source).toContain("' is-rec'");
      expect(source).toContain('recommendedBadge');
    }
  });

  it('两处弹窗都默认选中首个推荐项', () => {
    expect(detailSource).toContain('setTransitionTarget(firstRecommendedId)');
    expect(followingSource).toContain('Number(recommended[0].node.id)');
  });
});

describe('transitionModal.css 流转备注框计数落位', () => {
  it('下内边距容纳 antd showCount 的 21px 计数行，不再压住外框底边', () => {
    expect(reasonBlock).toContain('padding: 10px 12px 27px');
    expect(reasonBlock).not.toMatch(/padding:\s*10px 12px;/);
  });

  it('外框边框、圆角与背景保持不变', () => {
    expect(reasonBlock).toContain('border: 1px solid var(--aw-border)');
    expect(reasonBlock).toContain('border-radius: 6px');
    expect(reasonBlock).toContain('background: var(--aw-panel)');
  });

  it('聚焦环仍落在承载边框的外框上', () => {
    expect(focusBlock).toContain('border-color: var(--aw-primary)');
    expect(focusBlock).toContain('box-shadow: 0 0 0 2px rgba(0, 100, 200, 0.12)');
  });

  it('内部 textarea 保持无边框，计数与输入区同宽右对齐', () => {
    expect(css).toContain('html .aw-transition-reason .ant-input { padding: 0; font-size: var(--aw-fs-body); resize: none; background: transparent; }');
    expect(css).toContain('html .aw-transition-reason .ant-input:focus { box-shadow: none; background: transparent; }');
  });

  it('详情与工作台两处弹窗共用该外框并保留各自行数', () => {
    expect(detailSource).toContain('className="aw-transition-reason"');
    expect(detailSource).toContain('rows={3}');
    expect(followingSource).toContain('className="aw-transition-reason"');
    expect(followingSource).toContain('rows={2}');
    expect(detailSource).toContain('maxLength={TRANSITION_REASON_MAX_LENGTH}');
    expect(followingSource).toContain('maxLength={TRANSITION_REASON_MAX_LENGTH}');
    expect(detailSource).toContain('showCount');
    expect(followingSource).toContain('showCount');
  });
});