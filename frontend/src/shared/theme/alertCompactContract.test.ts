import { readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';

const sourceRoot = resolve(dirname(fileURLToPath(import.meta.url)), '../..');
const read = (relative: string) => readFileSync(resolve(sourceRoot, relative), 'utf8');

const ruleBody = (css: string, selector: string) => {
  const escaped = selector.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  return css.match(new RegExp(`${escaped}\\s*\\{([^}]*)\\}`))?.[1] ?? '';
};

describe('native Alert compact geometry contract', () => {
  it('replaces the zero-specificity :where() fallback with explicit html .ant-alert rules', () => {
    const css = read('shared/theme/crystal.css');
    expect(css).not.toContain('html :where(.ant-alert');
    expect(css).not.toMatch(/(^|\n)\.ant-alert-with-description\s+\.ant-alert-message\s*\{/);

    const fallbackAt = css.indexOf('html .ant-alert{');
    const noticeTipAt = css.indexOf('html .aw-notice-tip{');
    expect(fallbackAt).toBeGreaterThanOrEqual(0);
    expect(noticeTipAt).toBeGreaterThan(fallbackAt);
  });

  it('locks the shared compact geometry for native single and double line alerts', () => {
    const css = read('shared/theme/crystal.css');
    const container = ruleBody(css, 'html .ant-alert');
    expect(container).toContain('align-items:flex-start');
    expect(container).toContain('padding:8px 12px');
    expect(container).toContain('border-radius:6px');

    const icon = ruleBody(css, 'html .ant-alert .ant-alert-icon');
    expect(icon).toContain('margin:0 6px 0 0');
    expect(icon).toContain('font-size:14px');
    expect(icon).not.toContain('calc(');
    expect(icon).toContain('line-height:20px');
    expect(icon).toContain('height:20px');
    expect(icon).toContain('display:inline-flex');
    expect(icon).toContain('align-items:center');

    const message = ruleBody(css, 'html .ant-alert .ant-alert-message');
    expect(message).toContain('font-size:var(--aw-fs-body)');
    expect(message).toContain('line-height:var(--aw-lh-body)');
    expect(message).toContain('font-weight:500');

    const description = ruleBody(css, 'html .ant-alert .ant-alert-description');
    expect(description).toContain('font-size:var(--aw-fs-table)');
    expect(description).toContain('line-height:var(--aw-lh-table)');

    expect(ruleBody(css, 'html .ant-alert.ant-alert-with-description .ant-alert-message')).toContain('margin-bottom:2px');
    expect(ruleBody(css, 'html .ant-alert.ant-alert-with-description .ant-alert-description')).toContain('margin-top:2px');
  });

  it('keeps the NoticeTip contract after the fallback so its margin and gap still win', () => {
    const css = read('shared/theme/crystal.css');
    const tip = ruleBody(css, 'html .aw-notice-tip');
    expect(tip).toContain('display:flex');
    expect(tip).toContain('gap:6px');
    expect(tip).toContain('padding:8px 12px');
    expect(tip).toContain('border-radius:6px');

    const tipIcon = ruleBody(css, 'html .aw-notice-tip .ant-alert-icon');
    expect(tipIcon).toContain('margin:0');
    expect(tipIcon).toContain('font-size:14px');

    const tipMessage = ruleBody(css, 'html .aw-notice-tip .ant-alert-message');
    expect(tipMessage).toContain('margin-bottom:2px');
    expect(tipMessage).toContain('color:var(--aw-text)');

    const tipDescription = ruleBody(css, 'html .aw-notice-tip .ant-alert-description');
    expect(tipDescription).toContain('margin-top:2px');
    expect(tipDescription).toContain('color:var(--aw-text-2)');
  });

  it('defines the diagnostic code hint rule with mono micro typography', () => {
    const css = read('shared/theme/crystal.css');
    const code = ruleBody(css, 'html .aw-notice-tip-code');
    expect(code).toContain('display:block');
    expect(code).toContain('margin-top:2px');
    expect(code).toContain('font-family:var(--aw-font-mono)');
    expect(code).toContain('font-size:var(--aw-fs-micro)');
    expect(code).toContain('line-height:var(--aw-lh-micro)');
    expect(code).toContain('color:var(--aw-text-3)');
    expect(code).toContain('overflow-wrap:anywhere');
  });

  it('lifts page-level alert overrides to at least (0,3,1) with explicit ant-alert classes', () => {
    const css = read('shared/theme/crystal.css');
    expect(css).not.toMatch(/\.aw-workitem-intervention\s+\.ant-alert-icon/);
    expect(css).not.toMatch(/\.aw-workitem-intervention\s+\.ant-alert-message/);
    expect(css).not.toMatch(/\.aw-workitem-intervention\s+\.ant-alert-description/);
    expect(css).not.toMatch(/\.aw-lock-note\s+\.ant-alert-icon/);
    expect(css).not.toMatch(/\.aw-lock-note\s+\.ant-alert-message/);

    expect(ruleBody(css, 'html .aw-workitem-intervention.ant-alert')).toContain('padding: 10px 12px');
    expect(ruleBody(css, 'html .aw-workitem-intervention.ant-alert .ant-alert-icon')).toContain('font-size: 16px');
    expect(ruleBody(css, 'html .aw-workitem-intervention.ant-alert .ant-alert-content')).toContain('display: flex');
    const interventionMessage = ruleBody(css, 'html .aw-workitem-intervention.ant-alert .ant-alert-message');
    expect(interventionMessage).toContain('margin: 0');
    expect(interventionMessage).toContain('font-weight: 600');
    const interventionDescription = ruleBody(css, 'html .aw-workitem-intervention.ant-alert .ant-alert-description');
    expect(interventionDescription).toContain('margin-top: 0');
    expect(interventionDescription).toContain('color: var(--aw-muted)');

    expect(ruleBody(css, 'html .aw-lock-note.ant-alert')).toContain('padding: 8px 12px');
    expect(ruleBody(css, 'html .aw-lock-note.ant-alert .ant-alert-icon')).toContain('font-size: 14px');
    expect(ruleBody(css, 'html .aw-lock-note.ant-alert .ant-alert-message')).toContain('color: var(--aw-warning-deep)');
  });

  it('keeps memory page alert typography and padding above the global fallback', () => {
    const css = read('features/memory/MemoryListPage.css');
    expect(css).not.toMatch(/(^|\n)\.memory-page\s+\.ant-alert-message\s*\{/);
    expect(css).not.toMatch(/(^|\n)\.memory-page\s+\.ant-alert-description\s*\{/);
    expect(css).not.toMatch(/(^|\n)\.mem-dialog-alert\s+\.ant-alert-message\s*\{/);

    expect(ruleBody(css, '.memory-page .ant-alert')).toContain('padding: 10px 14px');
    expect(ruleBody(css, 'html .memory-page .ant-alert .ant-alert-message')).toContain('font-size: var(--aw-fs-table)');
    const description = ruleBody(css, 'html .memory-page .ant-alert .ant-alert-description');
    expect(description).toContain('font-size: var(--aw-fs-table)');
    expect(description).toContain('line-height: var(--aw-lh-body)');
    expect(ruleBody(css, '.mem-dialog-alert.ant-alert')).toContain('padding: 10px 14px');
    expect(ruleBody(css, 'html .mem-dialog-alert.ant-alert .ant-alert-message')).toContain('font-size: var(--aw-fs-table)');
  });

  it('leaves already-scoped page-level alert styles untouched', () => {
    const agentCss = read('features/agent/AgentForm.css');
    expect(ruleBody(agentCss, 'html .aw-agent-warn.ant-alert .ant-alert-icon')).toContain('font-size: 13px');
    expect(ruleBody(agentCss, 'html .aw-agent-rel-alert.ant-alert .ant-alert-icon')).toContain('font-size: 13px');

    const scheduledCss = read('features/scheduledTask/ScheduledTaskForm.css');
    expect(ruleBody(scheduledCss, 'html .aw-sched-doc-note.ant-alert .ant-alert-icon')).toContain('font-size: 13px');

    const executorCss = read('features/executor/ExecutorListPage.css');
    expect(executorCss).toContain('html .executor-modal .ant-alert .ant-alert-message');
    expect(executorCss).toContain('html .executor-detail .ant-alert .ant-alert-description');
  });
});
