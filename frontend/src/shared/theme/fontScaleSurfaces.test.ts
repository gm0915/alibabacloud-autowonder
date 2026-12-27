import { readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';

// antd cssVar is off app-wide and vitest stubs CSS imports, so token wiring is only observable on disk.
const sourceRoot = resolve(dirname(fileURLToPath(import.meta.url)), '../..');
const read = (relative: string) => readFileSync(resolve(sourceRoot, relative), 'utf8');

const ROLE_TOKENS = [
  '--aw-fs-chart', '--aw-fs-micro', '--aw-fs-table', '--aw-fs-body', '--aw-fs-card', '--aw-fs-page', '--aw-fs-stat',
  '--aw-lh-chart', '--aw-lh-micro', '--aw-lh-table', '--aw-lh-body', '--aw-lh-page', '--aw-lh-stat',
  '--aw-control-height', '--aw-control-height-sm', '--aw-control-height-lg', '--aw-login-control-height',
  '--aw-tag-height', '--aw-tag-line',
];

const SURFACES = [
  'features/workitem/components/DeliveryWorkbench.css',
  'features/workitem/clarification/clarification.css',
  'features/workbench/workbench.css',
  'features/insights/InsightsPage.css',
  'features/executor/ExecutorListPage.css',
  'features/settings/WorkspaceRolesPanel.css',
  'features/settings/MemberAccessModal.css',
  'features/chiefOfStaff/chiefOfStaff.css',
  'features/workspaceGuide/workspaceGuide.css',
  'features/agent/AgentListPage.css',
  'features/squad/SquadListPage.css',
  'features/platform/ssoConfig.css',
  'features/profile/ProfileSettingsPage.css',
  'features/memory/MemoryListPage.css',
  'features/scheduledTask/ScheduledTaskDetailPage.css',
  'features/skill/SkillListPage.css',
  'features/spaceDashboard/spaceDashboard.css',
  'features/execution/ExecutionListPage.css',
];

describe('font scale token contract', () => {
  it('defines every semantic role token in the shared stylesheet', () => {
    const css = read('shared/theme/crystal.css');
    for (const name of ROLE_TOKENS) {
      expect(css, name).toMatch(new RegExp(`${name}\\s*:`));
    }
    expect(css).not.toContain('.appearance-option');
  });

  it.each(SURFACES)('%s scales text through role variables', (file) => {
    expect(read(file)).toMatch(/var\(--aw-fs-(chart|micro|table|body|card|page|stat)\)/);
  });

  it('grows the workflow step index circle together with its text', () => {
    const css = read('features/sdlc/workflow/workflow.css');
    expect(css).toContain('width: calc(16px + var(--aw-height-boost))');
    expect(css).toContain('height: calc(16px + var(--aw-height-boost))');
    expect(css).toContain('font-size: var(--aw-fs-chart)');
  });
});

const ruleBody = (css: string, selector: string) => {
  const escaped = selector.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  return css.match(new RegExp(`${escaped}\\s*\\{([^}]*)\\}`))?.[1] ?? '';
};

describe('appearance popover width contract', () => {
  it('sizes the popover to content between 280px and the viewport', () => {
    const css = read('shared/theme/crystal.css');
    expect(css).toMatch(/--aw-appearance-menu-min-width:\s*280px/);
    const inner = ruleBody(css, 'html .appearance-popover .ant-popover-inner');
    expect(inner).toContain('width:max-content');
    expect(inner).toContain('min-width:var(--aw-appearance-menu-min-width)');
    expect(inner).toContain('max-width:calc(100vw - 24px)');
    expect(inner).toContain('box-sizing:border-box');
    expect(inner).toContain('padding:12px');
  });

  it('keeps the colour and font-size rows on one line without ellipsis', () => {
    const css = read('shared/theme/crystal.css');
    const item = ruleBody(css, 'html .appearance-popover .ant-segmented.ant-segmented-block .ant-segmented-item');
    expect(item).toContain('flex:1 1 auto');
    expect(item).toContain('min-width:max-content');
    const label = ruleBody(
      css,
      'html .appearance-popover .ant-segmented.ant-segmented-block .ant-segmented-item-label',
    );
    expect(label).toContain('white-space:nowrap');
    expect(label).toContain('text-overflow:clip');
    expect(label).toContain('overflow:visible');
  });

  it('scopes the segmented item rule above antd block-item specificity', () => {
    const css = read('shared/theme/crystal.css');
    // antd `:where(...).ant-segmented.ant-segmented-block .ant-segmented-item` 为 (0,3,0)，
    // 只写 `html .appearance-popover .ant-segmented-item`(0,2,1) 会被压制、min-width:max-content 不生效。
    expect(
      ruleBody(css, 'html .appearance-popover .ant-segmented.ant-segmented-block .ant-segmented-item'),
    ).toContain('min-width:max-content');
    expect(ruleBody(css, 'html .appearance-popover .ant-segmented-item')).toBe('');
  });

  it('lets the popover follow the segmented content instead of a fixed percentage width', () => {
    const css = read('shared/theme/crystal.css');
    // 百分比子宽会把 max-content 压成父容器的固定宽度，特大中文的「跟随系统」会溢出。
    expect(ruleBody(css, '.appearance-menu')).not.toContain('width:100%');
    expect(css).not.toMatch(/\.appearance-menu\s+\.ant-segmented\s*\{[^}]*width\s*:\s*100%/);
  });
});