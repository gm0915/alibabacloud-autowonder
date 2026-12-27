import { afterEach, beforeEach, describe, it, expect, vi } from 'vitest';
import { act, cleanup, render, screen, waitFor, within, fireEvent } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { createMemoryRouter, RouterProvider, MemoryRouter } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { SkillListPage } from './SkillListPage';
import { useAuthStore } from '@/shared/auth/store';
import { DisplayModeProvider } from '@/shared/layout/DisplayModeProvider';
import { displayModeStorageKey } from '@/shared/layout/displayMode';
import { AppearanceProvider, AppearanceSwitch } from '@/shared/theme/AppearanceProvider';
import { APPEARANCE_KEY } from '@/shared/theme/appearance';
import { LocaleProvider } from '@/shared/i18n/LocaleProvider';
import { message } from 'antd';
import { i18n } from '@/shared/i18n';
import type { ExecutorVO } from '@/features/executor/api';
import type { BatchSkillCategoryResult, Category, Skill, SkillPackageFileContent } from './api';

const clients: QueryClient[] = [];
const fixtureCleanups: Array<{ finish: () => Promise<void>; complete: () => Promise<void> }> = [];
let restoreAfterCompletion: (() => void | Promise<void>) | undefined;

function fixtureGate<T>(cleanupValue: T, complete: () => Promise<void>) {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((done) => { resolve = done; });
  const completions: Array<Promise<PromiseSettledResult<unknown>[]>> = [];
  const release = (value: T = cleanupValue) => { resolve(value); };
  const finish = async () => {
    release();
    const results = (await Promise.all(completions)).flat();
    const errors = results.flatMap((result) => result.status === 'rejected' ? [result.reason] : []);
    if (errors.length) throw new AggregateError(errors, 'Skill fixture completion failed');
  };
  fixtureCleanups.push({ finish, complete });
  return {
    promise, release, complete,
    track<R>(work: Promise<R>): Promise<R> {
      completions.push(Promise.allSettled([work]));
      return work;
    },
  };
}

async function cleanupSkillPage() {
  const fixtures = fixtureCleanups.splice(0);
  const ownedClients = clients.splice(0);
  const restore = restoreAfterCompletion;
  restoreAfterCompletion = undefined;
  const errors: unknown[] = [];
  try {
    try {
      await act(async () => {
        const results = await Promise.allSettled(fixtures.map(({ finish }) => finish()));
        errors.push(...results.flatMap((result) => result.status === 'rejected' ? [result.reason] : []));
      });
    } catch (error) {
      errors.push(error);
    }
    try {
      // MSW handler 返回不代表响应已消费，也不代表 mutation 的 onSuccess 已完成。
      await waitFor(() => {
        for (const client of ownedClients) expect(client.isMutating()).toBe(0);
      });
    } catch (error) {
      errors.push(error);
    }
    // 文件读取、inspection 和提交收尾还包含 mutation 之外的页面状态。
    const results = await Promise.allSettled(fixtures.map(({ complete }) => Promise.resolve().then(complete)));
    errors.push(...results.flatMap((result) => result.status === 'rejected' ? [result.reason] : []));
  } finally {
    // 即使等待失败也逐项清理；由文件钩子独立报告，不包装或替换测试体的原断言。
    for (const dispose of [cleanup, ...ownedClients.map((client) => () => client.clear()), restore]) {
      try {
        await dispose?.();
      } catch (error) {
        errors.push(error);
      }
    }
  }
  if (errors.length) throw new AggregateError(errors, 'Skill fixture cleanup failed');
}

async function pageDialog(container: HTMLElement, name: string) {
  return waitFor(() => {
    // Portal 发现只能在原页面仍挂载时进行；后续操作持有该 dialog，不重新查找下一页。
    expect(container).toBeInTheDocument();
    return screen.getByRole('dialog', { name });
  });
}

function renderPage(accessLevel: 'READ_ONLY' | 'READ_WRITE' = 'READ_WRITE') {
  useAuthStore.setState({ accessLevel });
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  clients.push(queryClient);
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter>
        <SkillListPage />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

const onlineExecutor: ExecutorVO = {
  id: 7,
  agentId: 11,
  agentName: '回归工程师',
  name: '本机 Runtime',
  status: 'ONLINE',
  clientKind: 'qoder-cli',
  lastConnectIp: null,
  lastConnectHostname: null,
  lastHeartbeat: null,
  gmtCreate: '2026-07-01T10:00:00Z',
};

// 自「MCP 在所选 Runtime 本机执行」起，测试连接要先弹窗选中在线 Runtime，确认后才发请求。
// Runtime 列表是异步查询，不依赖预选值，也不把虚拟 listbox 当作点击目标。
async function pickRuntimeAndConfirm(container: HTMLElement) {
  await userEvent.click(within(container).getByRole('button', { name: /测试连接/ }));
  const dialog = await pageDialog(container, '选择测试 Runtime');
  expect(dialog).toHaveTextContent('选择测试 Runtime');
  expect(onlineExecutor.status).toBe('ONLINE');
  const input = within(dialog).getByRole('combobox');
  const select = input.closest('.ant-select') as HTMLElement;
  expect(select).not.toBeNull();
  await userEvent.click(select.querySelector('.ant-select-selector') as HTMLElement);

  const label = `${onlineExecutor.name}（${onlineExecutor.agentName} · #${onlineExecutor.id}）`;
  const option = await waitFor(() => {
    expect(dialog).toBeInTheDocument();
    expect(dialog).toBeVisible();
    expect(select).toContainElement(input);
    expect(input).toHaveAttribute('aria-expanded', 'true');
    const controls = input.getAttribute('aria-controls');
    expect(controls).toBeTruthy();
    const associated = input.ownerDocument.getElementById(controls!);
    expect(associated).not.toBeNull();
    const dropdown = associated!.closest('.ant-select-dropdown') as HTMLElement;
    expect(dropdown).not.toBeNull();
    expect(dropdown).toBeVisible();
    const target = within(dropdown).getByText(label, { selector: '.ant-select-item-option-content' });
    expect(target).toBeVisible();
    expect(target.closest('.ant-select-item-option')).not.toHaveClass('ant-select-item-option-disabled');
    // 等待目标及祖先的实际 pointer 状态，不关闭 userEvent 的 pointer 检查。
    for (let node: HTMLElement | null = target; node; node = node.parentElement) {
      expect(getComputedStyle(node).pointerEvents).not.toBe('none');
    }
    return target;
  }, { timeout: 3000 });
  await userEvent.click(option);
  expect(select.querySelector('.ant-select-selection-item')).toHaveTextContent(label);

  const confirm = within(dialog).getByRole('button', { name: 'OK' });
  expect(confirm).toBeEnabled();
  await userEvent.click(confirm);
}

describe('SkillListPage', () => {
  afterEach(cleanupSkillPage);

  it('renders consistent Chinese copy for skill management', async () => {
    server.use(
      http.get('/api/skills', () => {
        return HttpResponse.json({
          success: true, code: '0', message: '', traceId: null,
          data: {
            list: [
              { id: 1, name: 'GitHub MCP', type: 'MCP', installSpec: 'npx @anthropic/mcp-server-github', description: 'GitHub integration', version: 1, gmtCreate: '2026-07-01' },
              { id: 2, name: 'Code Review', type: 'SKILL', installSpec: 'built-in', description: '自动代码审查', version: 1, gmtCreate: '2026-07-01' },
            ],
            total: 2, pageNum: 1, pageSize: 20,
          },
        });
      }),
    );
    renderPage();
    expect(await screen.findByText('GitHub MCP')).toBeInTheDocument();
    expect(screen.getByText('Code Review')).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: '能力' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /新增能力/ })).toBeInTheDocument();
    expect(screen.getByText('全部')).toBeInTheDocument();
    expect(screen.getAllByText('MCP 服务').length).toBeGreaterThanOrEqual(1);
    expect(screen.getAllByText('技能').length).toBeGreaterThanOrEqual(1);
    // 接入方式/更新时间/更新人/版本 列已从列表移除（列过多导致横向滚动），详情弹窗中仍展示
    expect(within(screen.getByRole('table')).queryByText('接入方式')).toBeNull();
    expect(within(screen.getByRole('table')).queryByText('更新时间')).toBeNull();
    expect(within(screen.getByRole('table')).queryByText('更新人')).toBeNull();
    expect(within(screen.getByRole('table')).queryByText('版本')).toBeNull();
    expect(screen.getAllByText('详情').length).toBeGreaterThanOrEqual(1);
    expect(screen.getAllByText('删除')[0].closest('.aw-skill-ops')).toBeInTheDocument();
    expect(screen.queryByText('npx @anthropic/mcp-server-github')).not.toBeInTheDocument();
    expect(screen.queryByText('built-in')).not.toBeInTheDocument();
  });

  it('drives table pagination from the backend total, not the current page length', async () => {
    const requestedPages: number[] = [];
    server.use(
      http.get('/api/skills', ({ request }) => {
        const page = Number(new URL(request.url).searchParams.get('page') ?? '1');
        requestedPages.push(page);
        // 后端返回真实总数 45，但当前页只带 2 条：分页必须按 45 计算，而不是当前页的 2 条
        return HttpResponse.json({
          success: true, code: '0', message: '', traceId: null,
          data: {
            list: [
              { id: 1, name: 'Skill One', type: 'SKILL', installSpec: 'built-in', description: '一', version: 1, gmtCreate: '2026-07-01' },
              { id: 2, name: 'Skill Two', type: 'SKILL', installSpec: 'built-in', description: '二', version: 1, gmtCreate: '2026-07-01' },
            ],
            total: 45, pageNum: page, pageSize: 20,
          },
        });
      }),
      http.get('/api/executors', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null, data: [],
      })),
    );

    renderPage();
    await screen.findByText('Skill One');

    // 总数取自后端 total（45）：showTotal 与页码数量都据此渲染，而不是当前页的 2 条
    expect(screen.getByText('共 45 条')).toBeInTheDocument();
    expect(document.querySelector('.ant-pagination-item-3')).not.toBeNull();

    // 翻到第 2 页会以 page=2 重新请求
    await userEvent.click(document.querySelector('.ant-pagination-item-2 a') as HTMLElement);
    await waitFor(() => expect(requestedPages).toContain(2));
  });

  it('opens a detail modal with description and install spec', async () => {
    server.use(
      http.get('/api/skills', () => {
        return HttpResponse.json({
          success: true, code: '0', message: '', traceId: null,
          data: {
            list: [
              {
                id: 1,
                name: 'GitHub MCP',
                type: 'MCP',
                installSpec: 'npx @anthropic/mcp-server-github',
                description: 'GitHub integration',
                sourceType: 'INSTALL_SPEC',
                version: 1,
                gmtCreate: '2026-07-01T10:00:00Z',
                gmtModified: '2026-07-12T12:30:00Z',
                modifierName: '蔡何',
              },
            ],
            total: 1, pageNum: 1, pageSize: 20,
          },
        });
      }),
    );

    renderPage();
    await screen.findByText('GitHub MCP');
    await userEvent.click(screen.getByRole('button', { name: /详情/ }));

    const dialog = await screen.findByRole('dialog');
    expect(dialog).toHaveTextContent('能力详情');
    expect(dialog).toHaveTextContent('GitHub integration');
    expect(dialog).toHaveTextContent('npx @anthropic/mcp-server-github');
    expect(dialog).toHaveTextContent('蔡何');
    expect(dialog).not.toHaveTextContent('包内容');
    expect(dialog).not.toHaveTextContent('下载技能包');
  });

  it('tests MCP connection and renders success feedback with latency', async () => {
    let tests = 0;
    server.use(
      http.get('/api/skills', () => {
        return HttpResponse.json({
          success: true, code: '0', message: '', traceId: null,
          data: {
            list: [
              { id: 1, name: 'GitHub MCP', type: 'MCP', installSpec: '{"transport":"http","url":"https://example.com/mcp"}', description: 'GitHub integration', version: 1, gmtCreate: '2026-07-01' },
              { id: 2, name: 'Code Review', type: 'SKILL', installSpec: 'built-in', description: '自动代码审查', version: 1, gmtCreate: '2026-07-01' },
            ],
            total: 2, pageNum: 1, pageSize: 20,
          },
        });
      }),
      http.get('/api/executors', () => {
        return HttpResponse.json({
          success: true, code: '0', message: '', traceId: null,
          data: [onlineExecutor],
        });
      }),
      http.post('/api/skills/1/connection-test', ({ request }) => {
        tests += 1;
        // MCP 连接测试必须带上所选 Runtime
        expect(new URL(request.url).searchParams.get('executorId')).toBe(String(onlineExecutor.id));
        return HttpResponse.json({
          success: true, code: '0', message: '', traceId: null,
          data: { success: true, message: '连接成功', durationMs: 42 },
        });
      }),
    );

    const { container } = renderPage();
    await within(container).findByText('GitHub MCP');
    expect(within(container).getAllByRole('button', { name: /测试连接/ })).toHaveLength(1);

    await pickRuntimeAndConfirm(container);

    // 连接结果在名称同行：行内只留弱化的工具数，完整结果进 title
    const suffix = await within(container).findByText('0 个工具', { selector: '.aw-skill-conn' });
    expect(suffix).toHaveAttribute('title', '连接成功（42ms） · 查看 0 个工具');
    expect(tests).toBe(1);
  });

  it('tests MCP connection and renders backend failure reason', async () => {
    let tests = 0;
    server.use(
      http.get('/api/skills', () => {
        return HttpResponse.json({
          success: true, code: '0', message: '', traceId: null,
          data: {
            list: [
              { id: 1, name: 'Broken MCP', type: 'MCP', installSpec: '{"transport":"http","url":"https://example.com/mcp"}', description: 'Broken integration', version: 1, gmtCreate: '2026-07-01' },
            ],
            total: 1, pageNum: 1, pageSize: 20,
          },
        });
      }),
      http.get('/api/executors', () => {
        return HttpResponse.json({
          success: true, code: '0', message: '', traceId: null,
          data: [onlineExecutor],
        });
      }),
      http.post('/api/skills/1/connection-test', ({ request }) => {
        tests += 1;
        expect(new URL(request.url).searchParams.get('executorId')).toBe(String(onlineExecutor.id));
        return HttpResponse.json({
          success: true, code: '0', message: '', traceId: null,
          data: { success: false, message: 'HTTP 401 Unauthorized', durationMs: 18 },
        });
      }),
    );

    const { container } = renderPage();
    await within(container).findByText('Broken MCP');

    await pickRuntimeAndConfirm(container);

    const suffix = await within(container).findByText('连接失败', { selector: '.aw-skill-conn' });
    expect(suffix).toHaveAttribute('title', '连接失败：HTTP 401 Unauthorized');
    expect(tests).toBe(1);
  });

  it('does not warn when the create modal form is closed', async () => {
    const errorSpy = vi.spyOn(console, 'error').mockImplementation(() => {});
    server.use(
      http.get('/api/skills', () => {
        return HttpResponse.json({
          success: true, code: '0', message: '', traceId: null,
          data: { list: [], total: 0, pageNum: 1, pageSize: 20 },
        });
      }),
    );

    renderPage();
    expect(await screen.findByRole('button', { name: /新增能力/ })).toBeInTheDocument();
    expect(errorSpy).not.toHaveBeenCalledWith(
      expect.stringContaining('Instance created by `useForm` is not connected to any Form element'),
    );
    errorSpy.mockRestore();
  });

  it('keeps create visible but denies opening it for read-only members', async () => {
    const errorSpy = vi.spyOn(message, 'error').mockImplementation(() => undefined as never);
    server.use(
      http.get('/api/skills', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null, data: { list: [], total: 0, pageNum: 1, pageSize: 20 },
      })),
    );

    renderPage('READ_ONLY');
    const createButton = await screen.findByRole('button', { name: /新增能力/ });
    await userEvent.click(createButton);

    expect(errorSpy).toHaveBeenCalledWith('当前为只读权限，新增能力需要读写权限');
    expect(screen.queryByRole('dialog', { name: /新增能力/ })).not.toBeInTheDocument();
    errorSpy.mockRestore();
  });

  it('filter tab does not show PLUGIN option', async () => {
    server.use(
      http.get('/api/skills', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null, data: { list: [], total: 0, pageNum: 1, pageSize: 20 },
      })),
      http.get('/api/executors', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null, data: [],
      })),
    );

    renderPage();
    await screen.findByText('全部');
    expect(screen.getByText('全部')).toBeInTheDocument();
    expect(screen.getAllByText('技能').length).toBeGreaterThanOrEqual(1);
    expect(screen.getAllByText('MCP 服务').length).toBeGreaterThanOrEqual(1);
    expect(screen.queryByText('插件')).not.toBeInTheDocument();
  });

  it('create modal type dropdown does not show PLUGIN option', async () => {
    server.use(
      http.get('/api/skills', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null, data: { list: [], total: 0, pageNum: 1, pageSize: 20 },
      })),
      http.get('/api/executors', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null, data: [],
      })),
    );

    renderPage();
    const createButton = await screen.findByRole('button', { name: /新增能力/ });
    await userEvent.click(createButton);

    const dialog = await screen.findByRole('dialog', { name: /新增能力/ });
    expect(dialog).toBeInTheDocument();

    const typeSelect = dialog.querySelector('.ant-select-selector') as HTMLElement;
    await userEvent.click(typeSelect);

    await vi.waitFor(() => {
      const options = document.querySelectorAll('.ant-select-item-option-content');
      expect(options.length).toBeGreaterThan(0);
    });

    const dropdownOptions = document.querySelectorAll('.ant-select-item-option-content');
    const optionTexts = Array.from(dropdownOptions).map((el) => el.textContent);
    expect(optionTexts).toContain('技能');
    expect(optionTexts).toContain('MCP 服务');
    expect(optionTexts).not.toContain('插件');
  });
});

const PACKAGE_SKILL: Skill = {
  id: 1,
  name: 'custom-skill',
  type: 'SKILL',
  installSpec: '{"source":"OSS_ZIP"}',
  description: '上传的技能包',
  sourceType: 'OSS_ZIP',
  packageOssRef: 'skills/10002/custom-skill.zip',
  packageFileName: 'custom-skill.zip',
  packageSize: 2048,
  version: 1,
  gmtCreate: '2026-07-01T10:00:00Z',
};

// scripts 目录故意不给显式 DIR 记录，用来验证前端能从扁平路径补出层级。
const PACKAGE_FILES = [
  { path: 'references', name: 'references', dir: true, size: 0, kind: 'DIR' },
  { path: 'assets', name: 'assets', dir: true, size: 0, kind: 'DIR' },
  { path: 'bin', name: 'bin', dir: true, size: 0, kind: 'DIR' },
  { path: 'SKILL.md', name: 'SKILL.md', dir: false, size: 2048, kind: 'TEXT' },
  { path: 'references/guide.md', name: 'guide.md', dir: false, size: 2048, kind: 'TEXT' },
  { path: 'scripts/run.sh', name: 'run.sh', dir: false, size: 1024, kind: 'TEXT' },
  { path: 'assets/logo.png', name: 'logo.png', dir: false, size: 2048, kind: 'IMAGE' },
  { path: 'bin/tool', name: 'tool', dir: false, size: 1024, kind: 'BINARY' },
];

const FILE_CONTENTS: Record<string, SkillPackageFileContent> = {
  'SKILL.md': {
    path: 'SKILL.md',
    fileName: 'SKILL.md',
    content: '# 技能说明\n\n这是包内的 Markdown 文件。',
    binary: false,
  },
  'references/guide.md': {
    path: 'references/guide.md',
    fileName: 'guide.md',
    content: '# 参考文档',
    binary: false,
  },
  'scripts/run.sh': {
    path: 'scripts/run.sh',
    fileName: 'run.sh',
    content: '#!/bin/sh\necho run',
    binary: false,
  },
};

interface PackageHandlerOptions {
  skill?: Record<string, unknown>;
  filesBody?: Record<string, unknown>;
  onFileRequest?: (path: string | null) => void;
}

function packageHandlers(options: PackageHandlerOptions = {}) {
  return [
    http.get('/api/skills', () => HttpResponse.json({
      success: true, code: '0', message: '', traceId: null,
      data: { list: [options.skill ?? PACKAGE_SKILL], total: 1, pageNum: 1, pageSize: 20 },
    })),
    http.get('/api/skills/1/package/files', () => HttpResponse.json(options.filesBody ?? {
      success: true, code: '0', message: '', traceId: null,
      data: { files: PACKAGE_FILES, format: 'zip' },
    })),
    http.get('/api/skills/1/package/file', ({ request }) => {
      const path = new URL(request.url).searchParams.get('path');
      options.onFileRequest?.(path);
      const content = FILE_CONTENTS[path ?? ''];
      return HttpResponse.json(content
        ? { success: true, code: '0', message: '', traceId: null, data: content }
        : { success: false, code: '10404', message: '包内不存在该文件', traceId: null });
    }),
  ];
}

function packageTreeTitles(scope: HTMLElement = document.body): string[] {
  const tree = within(scope).getByTestId('skill-package-tree');
  return Array.from(tree.querySelectorAll<HTMLElement>('.ant-tree-title'))
    .map((node) => node.textContent ?? '');
}

async function clickPackageNode(label: RegExp, scope: HTMLElement = document.body) {
  const tree = within(scope).getByTestId('skill-package-tree');
  const target = Array.from(tree.querySelectorAll<HTMLElement>('.ant-tree-title'))
    .find((node) => label.test(node.textContent ?? ''));
  if (!target) {
    throw new Error(`技能包树中找不到节点: ${label}`);
  }
  await userEvent.click(target);
}

function packagePreview(scope: HTMLElement = document.body): HTMLElement {
  return within(scope).getByTestId('skill-package-preview');
}

// click 被替换成空实现时链接仍挂在 body 上（remove 在 click 之后），从 DOM 取回即可断言。
// 不用 spy.mock.instances —— vitest 0.34 把它按返回值类型标注，click 返回 void 会编译不过。
function spyAnchorClick() {
  let captured: HTMLAnchorElement | null = null;
  const spy = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {
    captured = document.querySelector<HTMLAnchorElement>('a[download]');
  });
  return { spy, anchor: () => captured };
}

describe('SkillListPage package content', () => {
  afterEach(cleanupSkillPage);

  beforeEach(() => {
    restoreAfterCompletion = () => {
      useAuthStore.getState().clear();
      vi.unstubAllGlobals();
      vi.restoreAllMocks();
    };
    Object.defineProperty(URL, 'createObjectURL', {
      value: vi.fn(() => 'blob:skill-package'), configurable: true,
    });
    Object.defineProperty(URL, 'revokeObjectURL', { value: vi.fn(), configurable: true });
  });

  async function openPackageDetail() {
    const { container } = renderPage();
    await within(container).findByText('custom-skill');
    await userEvent.click(within(container).getByRole('button', { name: /详情/ }));
    const dialog = await pageDialog(container, '能力详情');
    expect(dialog).toHaveTextContent('能力详情');
    await within(dialog).findByTestId('skill-package-tree');
    await waitFor(() => expect(packageTreeTitles(dialog).length).toBeGreaterThan(0));
    return dialog;
  }

  async function openPackageDetailWithListingFailure(failureMessage: string) {
    renderPage();
    await screen.findByText('custom-skill');
    await userEvent.click(screen.getByRole('button', { name: /详情/ }));
    const dialog = await screen.findByRole('dialog');
    await waitFor(() => expect(dialog).toHaveTextContent(failureMessage));
    return dialog;
  }

  it('lists the package tree with implicit directories and a download button', async () => {
    server.use(...packageHandlers());

    const dialog = await openPackageDetail();

    expect(dialog).toHaveTextContent('包内容');
    expect(dialog).toHaveTextContent('下载技能包');
    // 目录优先且按名排序、其后是根文件；嵌套节点全部出现说明默认展开生效
    expect(packageTreeTitles()).toEqual([
      'assets',
      'logo.png  2.0 KB',
      'bin',
      'tool  1.0 KB',
      'references',
      'guide.md  2.0 KB',
      'scripts',
      'run.sh  1.0 KB',
      'SKILL.md  2.0 KB',
    ]);
    expect(packagePreview()).toHaveTextContent('选择左侧文件查看内容');
  });

  it('preserves the actual keyboard Tree and records its supported helper-label ceiling', async () => {
    server.use(...packageHandlers());
    const dialog = await openPackageDetail();
    const helper = within(screen.getByTestId('skill-package-tree')).getByRole('textbox', { name: 'for screen reader' });
    expect(helper).toBeEnabled();
    expect(helper).toHaveAttribute('tabindex', '0');
    await act(async () => { helper.focus(); });
    expect(helper).toHaveFocus();
    fireEvent.keyDown(helper, { key: 'ArrowDown', code: 'ArrowDown', keyCode: 40, which: 40 });
    fireEvent.keyDown(helper, { key: 'Enter', code: 'Enter', keyCode: 13, which: 13 });
    expect(packagePreview()).toHaveTextContent('assets');
    await act(async () => { await i18n.changeLanguage('en-US'); });
    try {
      expect(screen.getByRole('dialog')).toBe(dialog);
      expect(within(screen.getByTestId('skill-package-tree')).getByRole('textbox', { name: 'for screen reader' })).toBe(helper);
      expect(helper).toBeEnabled();
      expect(packageTreeTitles()).toContain('SKILL.md  2.0 KB');
      fireEvent.keyDown(helper, { key: 'ArrowDown', code: 'ArrowDown', keyCode: 40, which: 40 });
    fireEvent.keyDown(helper, { key: 'Enter', code: 'Enter', keyCode: 13, which: 13 });
      expect(packagePreview()).toHaveTextContent('logo.png');
    } finally { await act(async () => { await i18n.changeLanguage('zh-CN'); }); }
  });

  it('previews a markdown entry through the shared markdown renderer', async () => {
    server.use(...packageHandlers());
    await openPackageDetail();

    await clickPackageNode(/SKILL\.md/);

    await waitFor(() => expect(packagePreview().querySelector('h1')).not.toBeNull());
    expect(packagePreview().querySelector('h1') as HTMLElement).toHaveTextContent('技能说明');
    expect(packagePreview()).toHaveTextContent('这是包内的 Markdown 文件。');
    expect(packagePreview().querySelector('pre')).toBeNull();
  });

  it('previews a non-markdown text entry as wrapped plain text', async () => {
    server.use(...packageHandlers());
    await openPackageDetail();

    await clickPackageNode(/run\.sh/);

    await waitFor(() => expect(packagePreview().querySelector('pre')).not.toBeNull());
    const pre = packagePreview().querySelector('pre') as HTMLElement;
    expect(pre).toHaveTextContent('#!/bin/sh');
    expect(pre).toHaveTextContent('echo run');
    expect(pre.style.whiteSpace).toBe('pre-wrap');
    expect(packagePreview().querySelector('h1')).toBeNull();
  });

  it('shows metadata only for image and binary entries without fetching content', async () => {
    const onFileRequest = vi.fn();
    server.use(...packageHandlers({ onFileRequest }));
    await openPackageDetail();

    await clickPackageNode(/logo\.png/);
    await waitFor(() => expect(packagePreview()).toHaveTextContent('该文件不支持在线预览'));
    expect(packagePreview()).toHaveTextContent('图片');
    expect(packagePreview()).toHaveTextContent('2.0 KB');

    await clickPackageNode(/tool/);
    await waitFor(() => expect(packagePreview()).toHaveTextContent('二进制'));

    expect(onFileRequest).not.toHaveBeenCalled();
  });

  it('shows directory metadata without fetching content', async () => {
    const onFileRequest = vi.fn();
    server.use(...packageHandlers({ onFileRequest }));
    await openPackageDetail();

    await clickPackageNode(/^references$/);

    await waitFor(() => expect(packagePreview()).toHaveTextContent('目录 · 1 项'));
    expect(packagePreview()).toHaveTextContent('references');
    expect(onFileRequest).not.toHaveBeenCalled();
  });

  it('downloads the original package with the bearer token and stored file name', async () => {
    useAuthStore.getState().setTokens('access-token', 'refresh-token');
    vi.stubGlobal('fetch', vi.fn(async () => new Response(new Uint8Array([0x50, 0x4b, 0x03, 0x04]), {
      status: 200,
      headers: { 'Content-Type': 'application/zip' },
    })));
    const anchorClick = spyAnchorClick();
    server.use(...packageHandlers());
    await openPackageDetail();

    await userEvent.click(screen.getByRole('button', { name: /下载技能包/ }));

    await waitFor(() => expect(fetch).toHaveBeenCalled());
    const [input, init] = vi.mocked(fetch).mock.calls[0];
    expect(input).toBe('/api/skills/1/package/download');
    expect((init?.headers as Record<string, string>).Authorization).toBe('Bearer access-token');
    expect(URL.createObjectURL).toHaveBeenCalledTimes(1);

    await waitFor(() => expect(anchorClick.spy).toHaveBeenCalledTimes(1));
    const link = anchorClick.anchor();
    if (!link) {
      throw new Error('未捕获到下载链接');
    }
    expect(link.getAttribute('href')).toBe('blob:skill-package');
    expect(link.download).toBe('custom-skill.zip');
    // revoke 被推迟到下一个宏任务，等它落地再断言，也避免定时器泄漏到后续用例
    await waitFor(() => expect(URL.revokeObjectURL).toHaveBeenCalledWith('blob:skill-package'));
  });

  it('falls back to a generated file name when the package file name is missing', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => new Response(new Uint8Array([0x50, 0x4b]), { status: 200 })));
    const anchorClick = spyAnchorClick();
    server.use(...packageHandlers({ skill: { ...PACKAGE_SKILL, packageFileName: undefined } }));
    await openPackageDetail();

    await userEvent.click(screen.getByRole('button', { name: /下载技能包/ }));

    await waitFor(() => expect(anchorClick.spy).toHaveBeenCalledTimes(1));
    expect(anchorClick.anchor()?.download).toBe('skill-package-1');
    await waitFor(() => expect(URL.revokeObjectURL).toHaveBeenCalledTimes(1));
  });

  it('surfaces the backend message when the download fails', async () => {
    const errorSpy = vi.spyOn(message, 'error').mockImplementation(() => undefined as never);
    vi.stubGlobal('fetch', vi.fn(async () => new Response(
      JSON.stringify({ success: false, code: '10404', message: '该技能无上传包' }),
      { status: 404, headers: { 'Content-Type': 'application/json' } },
    )));
    const anchorClickSpy = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);
    server.use(...packageHandlers());
    await openPackageDetail();

    await userEvent.click(screen.getByRole('button', { name: /下载技能包/ }));

    await waitFor(() => expect(errorSpy).toHaveBeenCalledWith('该技能无上传包'));
    expect(anchorClickSpy).not.toHaveBeenCalled();
    expect(URL.revokeObjectURL).not.toHaveBeenCalled();
  });

  it('falls back to a status message when the download error body is not JSON', async () => {
    const errorSpy = vi.spyOn(message, 'error').mockImplementation(() => undefined as never);
    vi.stubGlobal('fetch', vi.fn(async () => new Response('gateway boom', { status: 502 })));
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);
    server.use(...packageHandlers());
    await openPackageDetail();

    await userEvent.click(screen.getByRole('button', { name: /下载技能包/ }));

    await waitFor(() => expect(errorSpy).toHaveBeenCalledWith('下载失败（HTTP 502）'));
  });

  it('surfaces a listing failure as an alert and keeps the download button usable', async () => {
    server.use(...packageHandlers({
      filesBody: { success: false, code: '10404', message: '技能不存在', traceId: null },
    }));

    const dialog = await openPackageDetailWithListingFailure('技能不存在');

    expect(dialog.querySelector('.ant-alert-error')).not.toBeNull();
    expect(screen.getByRole('button', { name: /下载技能包/ })).toBeEnabled();
    // 报错时不再叠加空态：否则会被误读成"包本身没内容"。先等清单请求的 spinner 停下再断言。
    await waitFor(() => expect(dialog.querySelectorAll('.ant-spin-spinning')).toHaveLength(0));
    expect(screen.getByTestId('skill-package-tree')).not.toHaveTextContent('技能包为空');
    expect(packagePreview()).toHaveTextContent('选择左侧文件查看内容');
  });

  it('shows an empty state only when the listing succeeds with no entries', async () => {
    server.use(...packageHandlers({
      filesBody: {
        success: true, code: '0', message: '', traceId: null,
        data: { files: [], format: 'zip' },
      },
    }));

    // 不用 openPackageDetail：它等的是"至少一个树节点"，空清单永远等不到
    renderPage();
    await screen.findByText('custom-skill');
    await userEvent.click(screen.getByRole('button', { name: /详情/ }));
    await screen.findByRole('dialog');

    await waitFor(() => expect(screen.getByTestId('skill-package-tree')).toHaveTextContent('技能包为空'));
    expect(packagePreview()).toHaveTextContent('选择左侧文件查看内容');
  });

  it('surfaces a single-file load failure without leaving the spinner running', async () => {
    const errorSpy = vi.spyOn(message, 'error').mockImplementation(() => undefined as never);
    const files = [...PACKAGE_FILES, {
      path: 'notes.txt', name: 'notes.txt', dir: false, size: 10, kind: 'TEXT',
    }];
    server.use(...packageHandlers({
      filesBody: {
        success: true, code: '0', message: '', traceId: null,
        data: { files, format: 'zip' },
      },
    }));
    await openPackageDetail();

    // notes.txt 不在 FILE_CONTENTS 里，后端返回 success=false
    await clickPackageNode(/notes\.txt/);

    await waitFor(() => expect(errorSpy).toHaveBeenCalledWith('包内不存在该文件'));
    await waitFor(() => expect(packagePreview()).toHaveTextContent('内容加载失败'));
    expect(packagePreview().querySelector('.ant-spin')).toBeNull();
  });

  it('clears the package panel state when the detail modal is closed', async () => {
    server.use(...packageHandlers());
    await openPackageDetail();
    await clickPackageNode(/SKILL\.md/);
    await waitFor(() => expect(packagePreview().querySelector('h1')).not.toBeNull());

    // antd 默认 autoInsertSpace 会在两个中文字符之间插空格，可访问名实际是 "关 闭"
    await userEvent.click(screen.getByRole('button', { name: '关闭' }));

    // destroyOnClose 默认 false：关闭后弹窗内容会原样留在 DOM 里，断言节点卸载必然失败。
    // 容器被置为 display:none 后 dialog 不再可访问，用它判定 open 已复位。
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());

    // 重新打开：预览必须回到占位文案，而不是残留上一次的文件正文
    await userEvent.click(screen.getByRole('button', { name: /详情/ }));
    await screen.findByRole('dialog');
    await waitFor(() => expect(packageTreeTitles().length).toBeGreaterThan(0));
    await waitFor(() => expect(packagePreview()).toHaveTextContent('选择左侧文件查看内容'));
    expect(packagePreview().querySelector('h1')).toBeNull();
  });

  it('clears the preview and skips the request when the selected entry is deselected', async () => {
    const requested: Array<string | null> = [];
    server.use(...packageHandlers({ onFileRequest: (path) => { requested.push(path); } }));
    await openPackageDetail();
    await clickPackageNode(/SKILL\.md/);
    await waitFor(() => expect(packagePreview().querySelector('h1')).not.toBeNull());
    expect(requested).toEqual(['SKILL.md']);

    // 单选 Tree 再次点击已选中节点即取消选中，onSelect 收到空 keys
    await clickPackageNode(/SKILL\.md/);

    await waitFor(() => expect(packagePreview()).toHaveTextContent('选择左侧文件查看内容'));
    expect(packagePreview().querySelector('h1')).toBeNull();
    // 取消选中不得再发单文件请求：否则会把刚清空的面板重新填回内容
    expect(requested).toEqual(['SKILL.md']);
  });

  it('keeps the newer selection when an older single-file response arrives late', async () => {
    let completed = 0;
    let dialog: HTMLElement | undefined;
    const staleGate = fixtureGate<void>(undefined, async () => {
      if (dialog?.isConnected) {
        const preview = packagePreview(dialog);
        await waitFor(() => expect(preview.querySelector('.ant-spin')).toBeNull());
      }
    });
    server.use(
      http.get('/api/skills', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null, data: { list: [PACKAGE_SKILL], total: 1, pageNum: 1, pageSize: 20 },
      })),
      http.get('/api/skills/1/package/files', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null,
        data: { files: PACKAGE_FILES, format: 'zip' },
      })),
      http.get('/api/skills/1/package/file', ({ request }) => staleGate.track((async () => {
        const path = new URL(request.url).searchParams.get('path');
        // SKILL.md 先发出但后返回：模拟慢响应在新选择之后才落地
        if (path === 'SKILL.md') {
          await staleGate.promise;
        }
        completed += 1;
        const content = FILE_CONTENTS[path ?? ''];
        return HttpResponse.json(content
          ? { success: true, code: '0', message: '', traceId: null, data: content }
          : { success: false, code: '10404', message: '包内不存在该文件', traceId: null });
      })())),
    );
    try {
      dialog = await openPackageDetail();
      const preview = packagePreview(dialog);
      await clickPackageNode(/SKILL\.md/, dialog);
      await clickPackageNode(/guide\.md/, dialog);
      await waitFor(() => expect(preview).toHaveTextContent('参考文档'));

      staleGate.release();
      await waitFor(() => expect(completed).toBe(2));
      // 给旧响应一次落地机会：序号守卫生效时预览不得被改写
      await new Promise((resolve) => { setTimeout(resolve, 0); });
      expect(preview).toHaveTextContent('参考文档');
      expect(preview).not.toHaveTextContent('这是包内的 Markdown 文件。');
    } finally {
      staleGate.release();
    }
    await staleGate.complete();
  });
});

// ---------------------------------------------------------------------------
// 包内容全屏：详情加宽、全屏开关、Esc 只关全屏、选中与滚动保持
// ---------------------------------------------------------------------------

const NON_PACKAGE_SKILL: Skill = {
  id: 1,
  name: 'weather-mcp',
  type: 'MCP',
  installSpec: 'npx -y weather-mcp@1.2.0',
  description: '查询城市天气的 MCP 服务',
  version: 1,
  gmtCreate: '2026-07-01T10:00:00Z',
};

describe('SkillListPage package fullscreen', () => {
  afterEach(cleanupSkillPage);

  beforeEach(() => {
    restoreAfterCompletion = () => {
      useAuthStore.getState().clear();
      vi.unstubAllGlobals();
      vi.restoreAllMocks();
    };
    Object.defineProperty(URL, 'createObjectURL', {
      value: vi.fn(() => 'blob:skill-package'), configurable: true,
    });
    Object.defineProperty(URL, 'revokeObjectURL', { value: vi.fn(), configurable: true });
  });

  async function openPackageDetail() {
    const { container } = renderPage();
    await within(container).findByText('custom-skill');
    await userEvent.click(within(container).getByRole('button', { name: /详情/ }));
    const dialog = await pageDialog(container, '能力详情');
    await within(dialog).findByTestId('skill-package-tree');
    await waitFor(() => expect(dialog.querySelectorAll('.ant-tree-title').length).toBeGreaterThan(0));
    return dialog;
  }

  async function openFullscreen(dialog: HTMLElement) {
    await userEvent.click(within(dialog).getByRole('button', { name: '全屏查看包内容' }));
    const fullscreen = await screen.findByRole('dialog', { name: '包内容 · custom-skill.zip' });
    await within(fullscreen).findByTestId('skill-package-fullscreen-tree');
    return fullscreen;
  }

  async function clickFullscreenNode(fullscreen: HTMLElement, label: RegExp) {
    const tree = within(fullscreen).getByTestId('skill-package-fullscreen-tree');
    const target = Array.from(tree.querySelectorAll<HTMLElement>('.ant-tree-title'))
      .find((node) => label.test(node.textContent ?? ''));
    if (!target) {
      throw new Error(`全屏树中找不到节点: ${label}`);
    }
    await userEvent.click(target);
  }

  function fullscreenPreview(fullscreen: HTMLElement): HTMLElement {
    return within(fullscreen).getByTestId('skill-package-fullscreen-preview');
  }

  it('widens the package detail modal and exposes the fullscreen entry', async () => {
    server.use(...packageHandlers());
    const dialog = await openPackageDetail();

    expect(dialog).toHaveClass('aw-skill-detail-modal');
    expect(dialog.style.width).toBe('1040px');
    const trigger = within(dialog).getByRole('button', { name: '全屏查看包内容' });
    expect(trigger).toHaveTextContent(/全\s*屏/);
    expect(trigger).toHaveAttribute('title', '全屏查看包内容');
    expect(within(dialog).getByTestId('skill-package-preview')).toBeInTheDocument();
  });

  it('keeps non-package skills at 720 without a fullscreen entry', async () => {
    server.use(...packageHandlers({ skill: { ...NON_PACKAGE_SKILL } }));
    const { container } = renderPage();
    await within(container).findByText('weather-mcp');
    await userEvent.click(within(container).getByRole('button', { name: /详情/ }));
    const dialog = await pageDialog(container, '能力详情');

    expect(dialog.style.width).toBe('720px');
    expect(within(dialog).queryByRole('button', { name: '全屏查看包内容' })).toBeNull();
    expect(within(dialog).queryByTestId('skill-package-tree')).toBeNull();
    expect(screen.queryByRole('dialog', { name: /^包内容 · / })).toBeNull();
  });

  it('opens a viewport-wide fullscreen dialog that reuses the loaded package', async () => {
    server.use(...packageHandlers());
    const dialog = await openPackageDetail();
    await clickPackageNode(/SKILL\.md/, dialog);
    await waitFor(() => expect(packagePreview(dialog).querySelector('h1')).not.toBeNull());

    const fullscreen = await openFullscreen(dialog);

    expect(fullscreen.style.width).toBe('100vw');
    expect(within(fullscreen).getByTestId('skill-package-fullscreen-tree')).toHaveClass('is-fullscreen');
    expect(within(fullscreen).getByText('SKILL.md', { selector: '.aw-skill-package-fullscreen-path' })).toBeInTheDocument();
    expect(fullscreenPreview(fullscreen)).toHaveTextContent('这是包内的 Markdown 文件。');
    // 全屏期间详情包内容卸载，避免双份 DOM 与重复 testid
    expect(within(dialog).queryByTestId('skill-package-tree')).toBeNull();
    expect(screen.getByRole('dialog', { name: '能力详情' })).toBe(dialog);
  });

  it('closes only the fullscreen layer on Escape and restores focus to the trigger', async () => {
    server.use(...packageHandlers());
    const dialog = await openPackageDetail();
    const fullscreen = await openFullscreen(dialog);
    const exit = within(fullscreen).getByRole('button', { name: '退出全屏' });
    await waitFor(() => expect(exit).toHaveFocus(), { timeout: 3000 });

    // rc-dialog 只认 keyCode=27；user-event 的 Escape 不带 keyCode，需显式派发
    fireEvent.keyDown(exit, { key: 'Escape', code: 'Escape', keyCode: 27, which: 27 });

    await waitFor(() => expect(screen.queryByRole('dialog', { name: /^包内容 · / })).toBeNull(), { timeout: 3000 });
    expect(screen.getByRole('dialog', { name: '能力详情' })).toBe(dialog);
    expect(within(dialog).getByTestId('skill-package-tree')).toBeInTheDocument();
    await waitFor(() => expect(within(dialog).getByRole('button', { name: '全屏查看包内容' })).toHaveFocus(), { timeout: 3000 });
  });

  it('exits via the button while keeping selection and scroll positions', async () => {
    server.use(...packageHandlers());
    const dialog = await openPackageDetail();
    await clickPackageNode(/guide\.md/, dialog);
    await waitFor(() => expect(packagePreview(dialog).querySelector('h1')).not.toBeNull());

    const tree = within(dialog).getByTestId('skill-package-tree');
    const preview = within(dialog).getByTestId('skill-package-preview');
    tree.scrollTop = 120;
    preview.scrollTop = 45;

    const fullscreen = await openFullscreen(dialog);
    expect(fullscreenPreview(fullscreen)).toHaveTextContent('参考文档');
    await userEvent.click(within(fullscreen).getByRole('button', { name: '退出全屏' }));

    await waitFor(() => expect(screen.queryByRole('dialog', { name: /^包内容 · / })).toBeNull(), { timeout: 3000 });
    const restoredTree = within(dialog).getByTestId('skill-package-tree');
    const restoredPreview = within(dialog).getByTestId('skill-package-preview');
    await waitFor(() => expect(restoredTree.scrollTop).toBe(120), { timeout: 3000 });
    expect(restoredPreview.scrollTop).toBe(45);
    expect(restoredPreview).toHaveTextContent('参考文档');
    await waitFor(() => expect(within(dialog).getByRole('button', { name: '全屏查看包内容' })).toHaveFocus(), { timeout: 3000 });
  });

  it('keeps the selected file in sync when choosing it inside fullscreen', async () => {
    server.use(...packageHandlers());
    const dialog = await openPackageDetail();
    const fullscreen = await openFullscreen(dialog);

    await clickFullscreenNode(fullscreen, /run\.sh/);
    await waitFor(() => expect(fullscreenPreview(fullscreen).querySelector('pre')).not.toBeNull());
    expect(fullscreenPreview(fullscreen)).toHaveTextContent('echo run');

    await userEvent.click(within(fullscreen).getByRole('button', { name: '退出全屏' }));
    await waitFor(() => expect(screen.queryByRole('dialog', { name: /^包内容 · / })).toBeNull(), { timeout: 3000 });
    await waitFor(() => expect(packagePreview(dialog).querySelector('pre')).not.toBeNull());
    expect(packagePreview(dialog)).toHaveTextContent('#!/bin/sh');

    const reopened = await openFullscreen(dialog);
    expect(within(reopened).getByTestId('skill-package-fullscreen-preview')).toHaveTextContent('#!/bin/sh');
  });

  it('renders markdown, plain text and unsupported entries without leaving fullscreen', async () => {
    server.use(...packageHandlers());
    const dialog = await openPackageDetail();
    const fullscreen = await openFullscreen(dialog);
    expect(fullscreenPreview(fullscreen)).toHaveTextContent('选择左侧文件查看内容');

    await clickFullscreenNode(fullscreen, /SKILL\.md/);
    await waitFor(() => expect(fullscreenPreview(fullscreen).querySelector('h1')).not.toBeNull());

    await clickFullscreenNode(fullscreen, /logo\.png/);
    await waitFor(() => expect(fullscreenPreview(fullscreen)).toHaveTextContent('该文件不支持在线预览'));
    expect(fullscreenPreview(fullscreen)).toHaveTextContent('图片');

    await clickFullscreenNode(fullscreen, /tool/);
    await waitFor(() => expect(fullscreenPreview(fullscreen)).toHaveTextContent('二进制'));

    expect(screen.getByRole('dialog', { name: '包内容 · custom-skill.zip' })).toBe(fullscreen);
  });

  it('shows the listing failure inside fullscreen without closing it', async () => {
    server.use(...packageHandlers({
      filesBody: { success: false, code: '10404', message: '技能不存在', traceId: null },
    }));
    const { container } = renderPage();
    await within(container).findByText('custom-skill');
    await userEvent.click(within(container).getByRole('button', { name: /详情/ }));
    const dialog = await pageDialog(container, '能力详情');
    await waitFor(() => expect(dialog).toHaveTextContent('技能不存在'));

    const fullscreen = await openFullscreen(dialog);

    expect(within(fullscreen).getByText('技能不存在')).toBeInTheDocument();
    expect(within(fullscreen).getByTestId('skill-package-fullscreen-tree')).not.toHaveTextContent('技能包为空');
  });

  it('shows a single-file failure inside fullscreen without closing it', async () => {
    const errorSpy = vi.spyOn(message, 'error').mockImplementation(() => undefined as never);
    const files = [...PACKAGE_FILES, { path: 'notes.txt', name: 'notes.txt', dir: false, size: 10, kind: 'TEXT' }];
    server.use(...packageHandlers({
      filesBody: { success: true, code: '0', message: '', traceId: null, data: { files, format: 'zip' } },
    }));
    const dialog = await openPackageDetail();
    const fullscreen = await openFullscreen(dialog);

    await clickFullscreenNode(fullscreen, /notes\.txt/);

    await waitFor(() => expect(errorSpy).toHaveBeenCalledWith('包内不存在该文件'));
    await waitFor(() => expect(fullscreenPreview(fullscreen)).toHaveTextContent('内容加载失败'));
    expect(screen.getByRole('dialog', { name: '包内容 · custom-skill.zip' })).toBe(fullscreen);
  });

  it('reuses the loaded package data without new requests when toggling fullscreen', async () => {
    let listings = 0;
    const fileRequests: Array<string | null> = [];
    server.use(
      http.get('/api/skills', () => ok({ list: [PACKAGE_SKILL], total: 1, pageNum: 1, pageSize: 20 })),
      http.get('/api/skills/1/package/files', () => {
        listings += 1;
        return ok({ files: PACKAGE_FILES, format: 'zip' });
      }),
      http.get('/api/skills/1/package/file', ({ request }) => {
        const path = new URL(request.url).searchParams.get('path');
        fileRequests.push(path);
        const content = FILE_CONTENTS[path ?? ''];
        return content ? ok(content) : fail('包内不存在该文件');
      }),
    );
    const dialog = await openPackageDetail();
    await clickPackageNode(/SKILL\.md/, dialog);
    await waitFor(() => expect(packagePreview(dialog).querySelector('h1')).not.toBeNull());
    expect(listings).toBe(1);
    expect(fileRequests).toEqual(['SKILL.md']);

    const fullscreen = await openFullscreen(dialog);
    await userEvent.click(within(fullscreen).getByRole('button', { name: '退出全屏' }));
    await waitFor(() => expect(screen.queryByRole('dialog', { name: /^包内容 · / })).toBeNull(), { timeout: 3000 });

    expect(listings).toBe(1);
    expect(fileRequests).toEqual(['SKILL.md']);
  });

  it('falls back to the package ref name when the stored file name is missing', async () => {
    server.use(...packageHandlers({ skill: { ...PACKAGE_SKILL, packageFileName: undefined } }));
    const dialog = await openPackageDetail();

    const fullscreen = await openFullscreen(dialog);

    expect(within(fullscreen).getByText('包内容 · custom-skill.zip', { selector: '.aw-skill-package-fullscreen-title' })).toBeInTheDocument();
  });

  it('offers the package download inside fullscreen', async () => {
    useAuthStore.getState().setTokens('access-token', 'refresh-token');
    vi.stubGlobal('fetch', vi.fn(async () => new Response(new Uint8Array([0x50, 0x4b]), { status: 200 })));
    const anchorClick = spyAnchorClick();
    server.use(...packageHandlers());
    const dialog = await openPackageDetail();
    const fullscreen = await openFullscreen(dialog);

    await userEvent.click(within(fullscreen).getByRole('button', { name: /下载技能包/ }));

    await waitFor(() => expect(anchorClick.spy).toHaveBeenCalledTimes(1));
    expect(fetch).toHaveBeenCalledWith('/api/skills/1/package/download', expect.anything());
    expect(screen.getByRole('dialog', { name: '包内容 · custom-skill.zip' })).toBe(fullscreen);
    await waitFor(() => expect(URL.revokeObjectURL).toHaveBeenCalled());
  });
});

// ---------------------------------------------------------------------------
// 项目级多级分类：分组展示、管理弹窗、打标与批量打标
// ---------------------------------------------------------------------------

function ok(data: unknown) {
  return HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data });
}

function fail(message: string) {
  return HttpResponse.json({ success: false, code: '10404', message, traceId: null });
}

const CATEGORIES: Category[] = [
  { id: 1, parentId: null, name: '编码', description: null, path: '编码', version: 0, gmtCreate: '2026-09-16T10:00:00Z' },
  { id: 2, parentId: 1, name: '前端', description: 'Web 开发', path: '编码 → 前端', version: 0, gmtCreate: '2026-09-16T10:00:00Z' },
  { id: 3, parentId: null, name: '办公', description: null, path: '办公', version: 0, gmtCreate: '2026-09-16T10:00:00Z' },
];

const CATEGORIZED_SKILL: Skill = {
  id: 101, name: 'Vue 指南', type: 'SKILL', installSpec: 'built-in', description: '前端组件技巧',
  categoryId: 2, categoryPath: '编码 → 前端', version: 1, gmtCreate: '2026-07-01',
};

const UNCATEGORIZED_SKILL: Skill = {
  id: 102, name: '数据抓取', type: 'MCP', installSpec: 'npx fetch-mcp', description: '',
  categoryId: null, categoryPath: null, version: 1, gmtCreate: '2026-07-01',
};

// 分类接口默认兜底是空列表；这里提供带数据的内存存储，写操作直接改存储，
// 增删改后的重新拉取就能在同一份 store 里读到最新树。
function categoryFixtureStore(options: { onSkillList?: (size: string | null, type: string | null) => void } = {}) {
  const categories = CATEGORIES.map((category) => ({ ...category }));
  const skills = [CATEGORIZED_SKILL, UNCATEGORIZED_SKILL].map((skill) => ({ ...skill }));
  const handlers = [
    http.get('/api/categories', () => ok(categories)),
    http.get('/api/skills', ({ request }) => {
      const params = new URL(request.url).searchParams;
      options.onSkillList?.(params.get('size'), params.get('type'));
      const type = params.get('type');
      const filtered = type ? skills.filter((skill) => skill.type === type) : skills;
      return ok({ list: filtered, total: filtered.length, pageNum: 1, pageSize: 20 });
    }),
  ];
  return { categories, skills, handlers };
}

function renderCategoryPage(accessLevel: 'READ_ONLY' | 'READ_WRITE' | 'ADMIN' = 'ADMIN') {
  useAuthStore.setState({
    accessLevel,
    user: { id: 7, username: 'alice', nickname: 'Alice', email: 'alice@example.com' },
    currentWorkspace: { id: 10002, name: '验证项目', description: '' },
  });
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  clients.push(queryClient);
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter>
        <SkillListPage />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

function clearDisplayModePreference() {
  for (let index = window.localStorage.length - 1; index >= 0; index -= 1) {
    const key = window.localStorage.key(index);
    if (key?.startsWith('autowonder.ui.layout.')) window.localStorage.removeItem(key);
  }
}

function renderMobileCategoryPage(options: { grouped?: boolean } = {}) {
  useAuthStore.setState({
    accessLevel: 'ADMIN',
    user: { id: 7, username: 'alice', nickname: 'Alice', email: 'alice@example.com' },
    currentWorkspace: { id: 10002, name: '验证项目', description: '' },
  });
  clearDisplayModePreference();
  if (options.grouped) {
    window.localStorage.setItem('autowonder.skills.groupByCategory.10002.7', 'on');
  } else {
    window.localStorage.removeItem('autowonder.skills.groupByCategory.10002.7');
  }
  const userAgent = vi.spyOn(navigator, 'userAgent', 'get')
    .mockReturnValue('Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) Mobile');
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  clients.push(queryClient);
  render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter initialEntries={['/skills']}>
        <DisplayModeProvider>
          <SkillListPage />
        </DisplayModeProvider>
      </MemoryRouter>
    </QueryClientProvider>,
  );
  return {
    restore: () => {
      userAgent.mockRestore();
      clearDisplayModePreference();
    },
  };
}

function rowCheckboxes(scope: ParentNode = document): HTMLElement[] {
  // scroll.x 表格会渲染隐藏的 .ant-table-measure-row（表头宽度测量克隆，含全选项且 pointer-events: none），
  // 真正可交互的只有数据行上的复选框
  return Array.from(scope.querySelectorAll<HTMLElement>(
    '.ant-table-tbody tr:not(.ant-table-measure-row) .ant-checkbox-input',
  ));
}

// antd Segmented 的原生 radio 被隐藏成 pointer-events: none，点击其可见标签才会触发切换。
async function clickViewOption(label: '分组' | '列表') {
  await userEvent.click(screen.getByText(label, { selector: '.ant-segmented-item-label' }));
}

async function clickManageTreeNode(label: string) {
  const dialog = screen.getByRole('dialog');
  const target = Array.from(dialog.querySelectorAll<HTMLElement>('.ant-tree-title'))
    .find((node) => node.textContent === label);
  if (!target) {
    throw new Error(`分类树中找不到节点: ${label}`);
  }
  await userEvent.click(target);
}

async function pickSelectOption(selector: HTMLElement, optionText: string) {
  await userEvent.click(selector);
  const option = await screen.findByText(optionText, { selector: '.ant-select-item-option-content' });
  await userEvent.click(option);
}

describe('SkillListPage categories', () => {
  afterEach(cleanupSkillPage);

  beforeEach(() => {
    restoreAfterCompletion = () => {
      useAuthStore.getState().clear();
      window.localStorage.clear();
      vi.restoreAllMocks();
    };
  });

  it('renders category text without a dropdown until clicked', async () => {
    server.use(...categoryFixtureStore().handlers);

    renderCategoryPage();
    await screen.findByText('Vue 指南');

    expect(screen.getByTitle('编码 → 前端')).toBeInTheDocument();
    expect(screen.getByText('Vue 指南').closest('tr')?.querySelector('button[aria-label]')).toHaveTextContent('编码 → 前端');
    // 未打标的能力显示空值占位
    expect(screen.getByText('数据抓取').closest('td')).not.toHaveTextContent('编码 → 前端');
    expect(screen.getByText('数据抓取').closest('tr')?.querySelector('button[aria-label]')).toHaveTextContent('—');
  });

  it('shows the category row in the detail modal', async () => {
    server.use(...categoryFixtureStore().handlers);

    renderCategoryPage();
    await screen.findByText('Vue 指南');
    await userEvent.click(within(screen.getByText('Vue 指南').closest('tr') as HTMLElement)
      .getByRole('button', { name: /详情/ }));

    const dialog = await screen.findByRole('dialog');
    expect(dialog).toHaveTextContent('编码 → 前端');

    // antd 默认 autoInsertSpace 会在两个中文字符之间插空格，可访问名实际是 "关 闭"
    await userEvent.click(within(dialog).getByRole('button', { name: '关闭' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());

    await userEvent.click(within(screen.getByText('数据抓取').closest('tr') as HTMLElement)
      .getByRole('button', { name: /详情/ }));
    const reopened = await screen.findByRole('dialog');
    expect(reopened).toHaveTextContent('未分类');
  });

  it('groups skills by category when the display switch is on', async () => {
    const requestedSizes: Array<string | null> = [];
    server.use(...categoryFixtureStore({ onSkillList: (size) => requestedSizes.push(size) }).handlers);

    renderCategoryPage();
    await screen.findByText('Vue 指南');
    expect(screen.getByText('共 2 条')).toBeInTheDocument();

    await clickViewOption('分组');

    await screen.findByText(/按分类展示，类型筛选仍生效/);
    // 两个 forceRender 弹窗的隐藏 DOM 会污染全局文本查询，这里按页面容器/折叠头断言。
    // 顶层分组顺序：编码（含后代分组）→ 未分类置底；没有能力的分类整支剪掉
    const card = screen.getByRole('button', { name: /新增能力/ }).closest('.aw-skill-page') as HTMLElement;
    const headers = Array.from(card.querySelectorAll<HTMLElement>('.aw-skill-group-header'));
    expect(headers).toHaveLength(3);
    expect(headers[0]).toHaveTextContent('编码');
    expect(headers[0]).toHaveTextContent('1 项');
    expect(headers[1]).toHaveTextContent('前端');
    expect(headers[1]).toHaveTextContent('1 项');
    expect(headers[2]).toHaveTextContent('未分类');
    expect(within(card).queryByText('办公')).not.toBeInTheDocument();
    expect(within(card).getByText('数据抓取')).toBeInTheDocument();
    expect(screen.getByText(/共 2 条能力/)).toBeInTheDocument();
    // 分组视图不再渲染平铺分页
    expect(within(card).queryByText('共 2 条')).not.toBeInTheDocument();
    // 分组视图按 size=100 翻页取全量，而不是只取当前页
    expect(requestedSizes).toContain('100');
  });

  it('keeps the type filter active in the grouped view', async () => {
    server.use(...categoryFixtureStore().handlers);

    renderCategoryPage();
    await screen.findByText('Vue 指南');
    await clickViewOption('分组');
    await screen.findByText(/按分类展示，类型筛选仍生效/);

    await userEvent.click(screen.getByText('技能', { selector: '.ant-segmented-item-label' }));

    await waitFor(() => expect(screen.queryByText('数据抓取')).not.toBeInTheDocument());
    expect(screen.getByText('Vue 指南')).toBeInTheDocument();
    expect(screen.getByText(/共 1 条能力/)).toBeInTheDocument();
  });

  it('restores the grouping preference per user and workspace', async () => {
    server.use(...categoryFixtureStore().handlers);
    window.localStorage.setItem('autowonder.skills.groupByCategory.10002.7', 'on');

    const { unmount } = renderCategoryPage();
    // 预置偏好为开：挂载即分组，而不是默认平铺
    await screen.findByText(/按分类展示，类型筛选仍生效/);

    // 切换账号后回落到该用户自己的偏好（默认关闭）
    useAuthStore.setState({ user: { id: 8, username: 'bob', nickname: 'Bob', email: 'bob@example.com' } });
    await screen.findByText('共 2 条');
    expect(screen.queryByText(/按分类展示，类型筛选仍生效/)).not.toBeInTheDocument();

    // 切回原账号又恢复分组
    useAuthStore.setState({ user: { id: 7, username: 'alice', nickname: 'Alice', email: 'alice@example.com' } });
    await screen.findByText(/按分类展示，类型筛选仍生效/);

    // 关闭后写回 off，重新挂载保持平铺
    await clickViewOption('列表');
    await waitFor(() => expect(window.localStorage.getItem('autowonder.skills.groupByCategory.10002.7')).toBe('off'));
    await screen.findByText('共 2 条');
    unmount();

    renderCategoryPage();
    await screen.findByText('共 2 条');
    expect(screen.queryByText(/按分类展示，类型筛选仍生效/)).not.toBeInTheDocument();
  });

  it('clears row selection when toggling the grouping switch', async () => {
    server.use(...categoryFixtureStore().handlers);

    renderCategoryPage();
    await screen.findByText('Vue 指南');
    await userEvent.click(rowCheckboxes()[0]);
    expect(await screen.findByText('已选 1 项')).toBeInTheDocument();

    await clickViewOption('分组');
    await screen.findByText(/按分类展示，类型筛选仍生效/);
    expect(screen.queryByText('已选 1 项')).not.toBeInTheDocument();

    await clickViewOption('列表');
    await screen.findByText('共 2 条');
    // 切回平铺后选择已被清空，而不是恢复
    expect(screen.queryByText('已选 1 项')).not.toBeInTheDocument();
    expect((rowCheckboxes()[0] as HTMLInputElement).checked).toBe(false);
  });

  it.each(['READ_ONLY', 'READ_WRITE'] as const)('denies opening category management for %s members', async (accessLevel) => {
    const errorSpy = vi.spyOn(message, 'error').mockImplementation(() => undefined as never);
    server.use(...categoryFixtureStore().handlers);

    renderCategoryPage(accessLevel);
    await screen.findByText('Vue 指南');

    await userEvent.click(screen.getByRole('button', { name: /管理分类/ }));
    expect(errorSpy).toHaveBeenCalledWith(`当前为${accessLevel === 'READ_ONLY' ? '只读权限' : '读写权限'}，管理分类需要管理员权限`);
    expect(screen.queryByRole('dialog')).toBeNull();
    errorSpy.mockRestore();
  });

  it('denies batch tagging for read-only members', async () => {
    const errorSpy = vi.spyOn(message, 'error').mockImplementation(() => undefined as never);
    server.use(...categoryFixtureStore().handlers);

    renderCategoryPage('READ_ONLY');
    await screen.findByText('Vue 指南');
    await userEvent.click(rowCheckboxes()[0]);

    await userEvent.click(screen.getByRole('button', { name: /批量设置分类/ }));
    expect(errorSpy).toHaveBeenCalledWith('当前为只读权限，批量设置能力分类需要读写权限');
    expect(screen.queryByRole('dialog')).toBeNull();
    errorSpy.mockRestore();
  });

  it('creates a category from the manage modal and refreshes the tree', async () => {
    const successSpy = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    const createBodies: Array<Record<string, unknown>> = [];
    const store = categoryFixtureStore();
    server.use(
      ...store.handlers,
      http.post('/api/categories', async ({ request }) => {
        const body = await request.json() as Record<string, unknown>;
        createBodies.push(body);
        const created: Category = {
          id: 9,
          parentId: (body.parentId as number | null) ?? null,
          name: body.name as string,
          description: (body.description as string | null) ?? null,
          path: `编码 → 前端 → ${body.name as string}`,
          version: 0,
          gmtCreate: '2026-09-16T10:00:00Z',
        };
        store.categories.push(created);
        return ok(created);
      }),
    );

    renderCategoryPage();
    await screen.findByText('Vue 指南');
    await userEvent.click(screen.getByRole('button', { name: /管理分类/ }));

    const dialog = await screen.findByRole('dialog');
    expect(dialog).toHaveTextContent('管理分类');
    expect(dialog).toHaveTextContent('分类目录');
    expect(dialog).toHaveTextContent('未分类为系统视图，不是分类节点。');

    // 没有选中节点时默认新增顶级分类。
    expect(dialog.querySelector('.ant-select-selection-item')?.textContent).toBe('无（顶级分类）');
    await clickManageTreeNode('前端');
    await userEvent.click(within(dialog).getByRole('button', { name: /新增分类/ }));
    // 新增时清空名称，使用选中节点作为上级，提交 POST 而不是修改原节点。
    expect(within(dialog).getByPlaceholderText('如: Vue')).toHaveValue('');
    expect(dialog.querySelector('.ant-select-selection-item')?.textContent).toBe('编码 → 前端');
    await userEvent.type(within(dialog).getByPlaceholderText('如: Vue'), 'React');
    await userEvent.click(within(dialog).getByRole('button', { name: /保存分类/ }));

    await waitFor(() => expect(createBodies).toEqual([{ name: 'React', parentId: 2, description: null }]));
    expect(successSpy).toHaveBeenCalledWith('分类已创建');
    // 保存后目录刷新并默认展开：新节点出现在树下
    await waitFor(() => expect(within(dialog).getAllByText('React').length).toBeGreaterThan(0));
    successSpy.mockRestore();
  });

  it('requires a name before saving a category', async () => {
    server.use(...categoryFixtureStore().handlers);

    renderCategoryPage();
    await screen.findByText('Vue 指南');
    await userEvent.click(screen.getByRole('button', { name: /管理分类/ }));

    const dialog = await screen.findByRole('dialog');
    await userEvent.click(within(dialog).getByRole('button', { name: /保存分类/ }));

    expect(await within(dialog).findByText('请输入分类名称')).toBeInTheDocument();
  });

  it('edits a category from the tree with a prefilled form', async () => {
    const successSpy = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    const updateBodies: Array<{ id: number; body: Record<string, unknown> }> = [];
    const store = categoryFixtureStore();
    server.use(
      ...store.handlers,
      http.put('/api/categories/:id', async ({ params, request }) => {
        const body = await request.json() as Record<string, unknown>;
        updateBodies.push({ id: Number(params.id), body });
        return ok({ ...store.categories.find((category) => category.id === 2)!, name: body.name as string });
      }),
    );

    renderCategoryPage();
    await screen.findByText('Vue 指南');
    await userEvent.click(screen.getByRole('button', { name: /管理分类/ }));
    const dialog = await screen.findByRole('dialog');

    await clickManageTreeNode('前端');
    const nameInput = within(dialog).getByPlaceholderText('如: Vue') as HTMLInputElement;
    await waitFor(() => expect(nameInput.value).toBe('前端'));
    // 表单按分类当前值预填：上级分类显示编码
    expect(dialog.querySelector('.ant-select-selection-item')?.textContent).toBe('编码');

    await userEvent.clear(nameInput);
    await userEvent.type(nameInput, '前端工程');
    await userEvent.click(within(dialog).getByRole('button', { name: /保存分类/ }));

    await waitFor(() => expect(updateBodies).toEqual([{
      id: 2,
      body: { name: '前端工程', parentId: 1, description: 'Web 开发' },
    }]));
    expect(successSpy).toHaveBeenCalledWith('分类已保存');
    successSpy.mockRestore();
  });

  it('excludes the editing category and its descendants from parent options', async () => {
    server.use(...categoryFixtureStore().handlers);

    renderCategoryPage();
    await screen.findByText('Vue 指南');
    await userEvent.click(screen.getByRole('button', { name: /管理分类/ }));
    const dialog = await screen.findByRole('dialog');

    await clickManageTreeNode('编码');
    await waitFor(() => expect((within(dialog).getByPlaceholderText('如: Vue') as HTMLInputElement).value).toBe('编码'));

    await userEvent.click(dialog.querySelector('.ant-select-selector') as HTMLElement);
    const optionTexts = await vi.waitFor(() => {
      const texts = Array.from(document.querySelectorAll<HTMLElement>('.ant-select-tree-title'))
        .map((element) => element.textContent ?? '');
      expect(texts.length).toBeGreaterThan(0);
      return texts;
    });
    expect(optionTexts).toContain('无（顶级分类）');
    expect(optionTexts).toContain('办公');
    // 自身与后代不可作为上级，防止移动到自己的子树下形成环
    expect(optionTexts).not.toContain('编码');
    expect(optionTexts).not.toContain('前端');
  });

  it('shows delete only on the selected tree row and confirms before deleting', async () => {
    const successSpy = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    const deletedIds: number[] = [];
    const store = categoryFixtureStore();
    server.use(
      ...store.handlers,
      http.delete('/api/categories/:id', ({ params }) => {
        const id = Number(params.id);
        deletedIds.push(id);
        const index = store.categories.findIndex((category) => category.id === id);
        if (index >= 0) store.categories.splice(index, 1);
        return ok(null);
      }),
    );

    renderCategoryPage();
    await screen.findByText('Vue 指南');
    await userEvent.click(screen.getByRole('button', { name: /管理分类/ }));
    const dialog = await screen.findByRole('dialog');

    expect(within(dialog).queryByRole('button', { name: /删除分类/ })).not.toBeInTheDocument();
    // 删除入口仅出现在选中行，并随选中节点切换
    await clickManageTreeNode('编码');
    expect(within(dialog).getByRole('button', { name: '删除分类「编码」' }).closest('.ant-tree-treenode')).toHaveTextContent('编码');
    await clickManageTreeNode('办公');
    expect(within(dialog).queryByRole('button', { name: '删除分类「编码」' })).not.toBeInTheDocument();
    const deleteButton = within(dialog).getByRole('button', { name: '删除分类「办公」' });
    expect(deleteButton.closest('.ant-tree-treenode')).toHaveTextContent('办公');
    await userEvent.click(deleteButton);
    // Popconfirm 浮层挂在 body 门户下，不在弹窗 DOM 里
    expect(screen.getByText('确定删除分类「办公」？')).toBeInTheDocument();
    await userEvent.click(within(screen.getByRole('tooltip')).getByRole('button', { name: /^删\s*除$/ }));

    await waitFor(() => expect(deletedIds).toEqual([3]));
    expect(successSpy).toHaveBeenCalledWith('分类已删除');
    await waitFor(() => expect(within(dialog).queryByText('办公')).not.toBeInTheDocument());
    successSpy.mockRestore();
  });

  it('changes and clears category directly in the list without editing the skill', async () => {
    const store = categoryFixtureStore();
    const calls: unknown[] = [];
    server.use(...store.handlers, http.put('/api/skills/:id/category', async ({ request }) => {
      const body = await request.json() as { categoryId: number | null };
      calls.push(body);
      store.skills[0].categoryId = body.categoryId;
      store.skills[0].categoryPath = body.categoryId == null ? null : '办公';
      return ok(null);
    }));
    renderCategoryPage('READ_WRITE');
    await screen.findByText('Vue 指南');
    const row = screen.getByText('Vue 指南').closest('tr')!;
    await userEvent.click(within(row).getByRole('button', { name: '修改Vue 指南的分类' }));
    const parentTitle = await screen.findByText('编码', { selector: '.ant-select-tree-title' });
    const parentNode = parentTitle.closest('.ant-select-tree-treenode')!;
    expect(parentNode).toHaveClass('ant-select-tree-treenode-switcher-open');
    expect(screen.getByText('前端', { selector: '.ant-select-tree-title' })).toBeInTheDocument();
    await userEvent.click(parentNode.querySelector('.ant-select-tree-switcher')!);
    await waitFor(() => expect(parentNode).toHaveClass('ant-select-tree-treenode-switcher-close'));
    expect(calls).toEqual([]);
    await userEvent.click(parentNode.querySelector('.ant-select-tree-switcher')!);
    await waitFor(() => expect(parentNode).toHaveClass('ant-select-tree-treenode-switcher-open'));
    await userEvent.click(await screen.findByText('办公', { selector: '.ant-select-tree-title' }));
    await waitFor(() => expect(calls).toEqual([{ categoryId: 3 }]));
    await waitFor(() => expect(within(row).getByRole('button', { name: '修改Vue 指南的分类' })).toHaveTextContent('办公'));
    await userEvent.click(within(row).getByRole('button', { name: '修改Vue 指南的分类' }));
    expect(screen.queryByText('未分类', { selector: '.ant-select-tree-title' })).not.toBeInTheDocument();
    await userEvent.click(row.querySelector('.ant-select-clear')!);
    await waitFor(() => expect(calls).toEqual([{ categoryId: 3 }, { categoryId: null }]));
    await waitFor(() => expect(within(row).getByRole('button', { name: '修改Vue 指南的分类' })).toHaveTextContent('—'));
    await userEvent.click(within(row).getByRole('button', { name: '修改Vue 指南的分类' }));
    expect(within(row).getByText('选择分类')).toBeInTheDocument();
    expect(screen.queryByText('未分类', { selector: '.ant-select-tree-title' })).not.toBeInTheDocument();
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  });

  it('preserves the original category when inline saving fails', async () => {
    const errorSpy = vi.spyOn(message, 'error').mockImplementation(() => undefined as never);
    server.use(...categoryFixtureStore().handlers, http.put('/api/skills/:id/category', () => fail('分类不存在')));
    renderCategoryPage();
    await screen.findByText('Vue 指南');
    const row = screen.getByText('Vue 指南').closest('tr')!;
    await userEvent.click(within(row).getByRole('button', { name: '修改Vue 指南的分类' }));
    await userEvent.click(await screen.findByText('办公', { selector: '.ant-select-tree-title' }));
    await waitFor(() => expect(errorSpy).toHaveBeenCalledWith('分类不存在'));
    expect(within(row).getByRole('button', { name: '修改Vue 指南的分类' })).toHaveTextContent('编码 → 前端');
    errorSpy.mockRestore();
  });

  it('tags a new skill through the dedicated endpoint after creation', async () => {
    const successSpy = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    const createBodies: Array<Record<string, unknown>> = [];
    const tagCalls: Array<{ id: number; body: Record<string, unknown> }> = [];
    server.use(
      ...categoryFixtureStore().handlers,
      http.post('/api/skills', async ({ request }) => {
        createBodies.push(await request.json() as Record<string, unknown>);
        return ok({ id: 201, name: '新技能', type: 'SKILL', installSpec: 'built-in', description: '', version: 1, gmtCreate: '2026-09-16T10:00:00Z' });
      }),
      http.put('/api/skills/:id/category', async ({ params, request }) => {
        tagCalls.push({ id: Number(params.id), body: await request.json() as Record<string, unknown> });
        return ok(null);
      }),
    );

    renderCategoryPage();
    await screen.findByText('Vue 指南');
    await userEvent.click(screen.getByRole('button', { name: /新增能力/ }));
    const dialog = await screen.findByRole('dialog');

    await userEvent.type(within(dialog).getByPlaceholderText('如: code-review-mcp'), '新技能');
    await userEvent.type(within(dialog).getByPlaceholderText('如: npx @anthropic/mcp-server-github'), 'npm i new-skill');
    // 分类标签选择已有分类（表单里第二个下拉，第一个是类型）
    const selectors = dialog.querySelectorAll('.ant-select-selector');
    await pickSelectOption(selectors[selectors.length - 1] as HTMLElement, '编码 → 前端');
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));

    await waitFor(() => expect(tagCalls).toEqual([{ id: 201, body: { categoryId: 2 } }]));
    expect(createBodies).toHaveLength(1);
    expect(successSpy).toHaveBeenCalledWith('创建成功');
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    successSpy.mockRestore();
  });

  it('skips the tagging call when a new skill stays uncategorized', async () => {
    const successSpy = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    const tagCalls: Array<{ id: number; body: Record<string, unknown> }> = [];
    server.use(
      ...categoryFixtureStore().handlers,
      http.post('/api/skills', () => ok({ id: 201, name: '新技能', type: 'SKILL', installSpec: 'built-in', description: '', version: 1, gmtCreate: '2026-09-16T10:00:00Z' })),
      http.put('/api/skills/:id/category', async ({ params, request }) => {
        tagCalls.push({ id: Number(params.id), body: await request.json() as Record<string, unknown> });
        return ok(null);
      }),
    );

    renderCategoryPage();
    await screen.findByText('Vue 指南');
    await userEvent.click(screen.getByRole('button', { name: /新增能力/ }));
    const dialog = await screen.findByRole('dialog');

    // 分类保持默认的「未分类」：新建无需再发取消打标请求
    await userEvent.type(within(dialog).getByPlaceholderText('如: code-review-mcp'), '新技能');
    await userEvent.type(within(dialog).getByPlaceholderText('如: npx @anthropic/mcp-server-github'), 'npm i new-skill');
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));

    await waitFor(() => expect(successSpy).toHaveBeenCalledWith('创建成功'));
    expect(tagCalls).toHaveLength(0);
    successSpy.mockRestore();
  });

  it('retags an existing skill from the edit form without touching the update payload', async () => {
    const successSpy = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    const updateBodies: Array<{ id: number; body: Record<string, unknown> }> = [];
    const tagCalls: Array<{ id: number; body: Record<string, unknown> }> = [];
    server.use(
      ...categoryFixtureStore().handlers,
      http.put('/api/skills/:id', async ({ params, request }) => {
        const body = await request.json() as Record<string, unknown>;
        updateBodies.push({ id: Number(params.id), body });
        return ok({ ...CATEGORIZED_SKILL, name: body.name as string });
      }),
      http.put('/api/skills/:id/category', async ({ params, request }) => {
        tagCalls.push({ id: Number(params.id), body: await request.json() as Record<string, unknown> });
        return ok(null);
      }),
    );

    renderCategoryPage();
    await screen.findByText('Vue 指南');
    await userEvent.click(within(screen.getByText('Vue 指南').closest('tr') as HTMLElement)
      .getByRole('button', { name: /编辑/ }));
    const dialog = await screen.findByRole('dialog');

    // 编辑表单按当前分类预填（技能表单里第二个下拉是分类标签）
    await waitFor(() => {
      const selections = dialog.querySelectorAll('.ant-select-selection-item');
      expect(selections[selections.length - 1]?.textContent).toBe('编码 → 前端');
    });

    const nameInput = within(dialog).getByPlaceholderText('如: code-review-mcp') as HTMLInputElement;
    await userEvent.clear(nameInput);
    await userEvent.type(nameInput, 'Vue 指南 v2');
    const selectors = dialog.querySelectorAll('.ant-select-selector');
    await pickSelectOption(selectors[selectors.length - 1] as HTMLElement, '办公');
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));

    // 能力内容走更新接口且不带分类字段；分类只走专用打标接口
    await waitFor(() => expect(updateBodies).toHaveLength(1));
    expect(updateBodies[0].id).toBe(101);
    expect(updateBodies[0].body).not.toHaveProperty('categoryId');
    await waitFor(() => expect(tagCalls).toEqual([{ id: 101, body: { categoryId: 3 } }]));
    expect(successSpy).toHaveBeenCalledWith('已保存');
    successSpy.mockRestore();
  });

  it('keeps the saved skill open and retries only the failed tagging call', async () => {
    const errorSpy = vi.spyOn(message, 'error').mockImplementation(() => undefined as never);
    const successSpy = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    let creates = 0;
    const tagCalls: Array<{ id: number; body: Record<string, unknown> }> = [];
    let failTag = true;
    server.use(
      ...categoryFixtureStore().handlers,
      http.post('/api/skills', () => {
        creates += 1;
        return ok({ id: 201, name: '新技能', type: 'SKILL', installSpec: 'built-in', description: '', version: 1, gmtCreate: '2026-09-16T10:00:00Z' });
      }),
      http.put('/api/skills/:id/category', async ({ params, request }) => {
        tagCalls.push({ id: Number(params.id), body: await request.json() as Record<string, unknown> });
        return failTag ? fail('分类不存在') : ok(null);
      }),
    );

    renderCategoryPage();
    await screen.findByText('Vue 指南');
    await userEvent.click(screen.getByRole('button', { name: /新增能力/ }));
    const dialog = await screen.findByRole('dialog');

    await userEvent.type(within(dialog).getByPlaceholderText('如: code-review-mcp'), '新技能');
    await userEvent.type(within(dialog).getByPlaceholderText('如: npx @anthropic/mcp-server-github'), 'npm i new-skill');
    const selectors = dialog.querySelectorAll('.ant-select-selector');
    await pickSelectOption(selectors[selectors.length - 1] as HTMLElement, '编码 → 前端');
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));

    await waitFor(() => expect(errorSpy).toHaveBeenCalledWith('能力已保存，分类保存失败。请重试分类。'));
    expect(successSpy).not.toHaveBeenCalled();
    expect(screen.getByRole('dialog')).toBeInTheDocument();
    expect(tagCalls).toEqual([{ id: 201, body: { categoryId: 2 } }]);

    failTag = false;
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));
    await waitFor(() => expect(tagCalls).toHaveLength(2));
    expect(tagCalls[1]).toEqual({ id: 201, body: { categoryId: 2 } });
    expect(creates).toBe(1);
    await waitFor(() => expect(successSpy).toHaveBeenCalledWith('创建成功'));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    errorSpy.mockRestore();
    successSpy.mockRestore();
  });

  it('applies batch tagging to the selected rows', async () => {
    const successSpy = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    const batchBodies: Array<Record<string, unknown>> = [];
    server.use(
      ...categoryFixtureStore().handlers,
      http.post('/api/skills/category/batch', async ({ request }) => {
        const body = await request.json() as Record<string, unknown>;
        batchBodies.push(body);
        return ok((body.skillIds as number[]).map((skillId) => ({ skillId, success: true })));
      }),
    );

    renderCategoryPage();
    await screen.findByText('Vue 指南');
    await userEvent.click(rowCheckboxes()[0]);
    await userEvent.click(rowCheckboxes()[1]);
    expect(await screen.findByText('已选 2 项')).toBeInTheDocument();

    await userEvent.click(screen.getByRole('button', { name: /批量设置分类/ }));
    const dialog = await screen.findByRole('dialog');
    expect(dialog).toHaveTextContent('将为已选的 2 项能力设置分类');
    await pickSelectOption(dialog.querySelector('.ant-select-selector') as HTMLElement, '编码 → 前端');
    await userEvent.click(within(dialog).getByRole('button', { name: /应\s*用/ }));

    await waitFor(() => expect(batchBodies).toEqual([{ skillIds: [101, 102], categoryId: 2 }]));
    expect(successSpy).toHaveBeenCalledWith('已为 2 项能力设置分类');
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    // 应用后清空选择
    expect(screen.queryByText('已选 2 项')).not.toBeInTheDocument();
    expect((rowCheckboxes()[0] as HTMLInputElement).checked).toBe(false);
    successSpy.mockRestore();
  });

  it('reports partial failures from batch tagging', async () => {
    const warningSpy = vi.spyOn(message, 'warning').mockImplementation(() => undefined as never);
    const batchBodies: Array<Record<string, unknown>> = [];
    const results: BatchSkillCategoryResult[] = [
      { skillId: 101, success: true },
      { skillId: 102, success: false, message: '能力不存在' },
    ];
    server.use(
      ...categoryFixtureStore().handlers,
      http.post('/api/skills/category/batch', async ({ request }) => {
        batchBodies.push(await request.json() as Record<string, unknown>);
        return ok(results);
      }),
    );

    renderCategoryPage();
    await screen.findByText('Vue 指南');
    await userEvent.click(rowCheckboxes()[0]);
    await userEvent.click(rowCheckboxes()[1]);
    await userEvent.click(screen.getByRole('button', { name: /批量设置分类/ }));
    const dialog = await screen.findByRole('dialog');

    // 目标分类保持「未分类」：批量取消打标要显式提交 null
    await userEvent.click(within(dialog).getByRole('button', { name: /应\s*用/ }));

    await waitFor(() => expect(batchBodies).toEqual([{ skillIds: [101, 102], categoryId: null }]));
    await waitFor(() => expect(warningSpy).toHaveBeenCalledWith('成功 1 项、失败 1 项：#102 能力不存在'));
    warningSpy.mockRestore();
  });

  it('toggles a category group from its desktop header', async () => {
    server.use(...categoryFixtureStore().handlers);

    renderCategoryPage();
    await screen.findByText('Vue 指南');
    await clickViewOption('分组');
    await screen.findByText(/按分类展示，类型筛选仍生效/);

    const card = screen.getByRole('button', { name: /新增能力/ }).closest('.aw-skill-page') as HTMLElement;
    const groupHeader = () => Array.from(card.querySelectorAll<HTMLElement>('.aw-skill-group-header'))
      .find((header) => header.textContent?.includes('前端'))!;
    expect(groupHeader().querySelector('button')).toHaveAttribute('aria-expanded', 'true');
    expect(within(card).getByText('Vue 指南')).toBeInTheDocument();

    fireEvent.click(groupHeader());
    await waitFor(() => expect(groupHeader().closest('section')).toHaveClass('is-collapsed'));
    expect(groupHeader().querySelector('button')).toHaveAttribute('aria-expanded', 'false');
    expect(within(card).queryByText('Vue 指南')).not.toBeInTheDocument();

    fireEvent.click(groupHeader());
    await waitFor(() => expect(groupHeader().closest('section')).not.toHaveClass('is-collapsed'));
    expect(groupHeader().querySelector('button')).toHaveAttribute('aria-expanded', 'true');
    expect(within(card).getByText('Vue 指南')).toBeInTheDocument();
  });

  it('opens a skill from a mobile category-grouped row', async () => {
    server.use(...categoryFixtureStore().handlers);
    const { restore } = renderMobileCategoryPage({ grouped: true });
    try {
      await screen.findByText(/按分类展示，类型筛选仍生效/);
      await userEvent.click(await screen.findByText('Vue 指南'));

      const dialog = await screen.findByRole('dialog', { name: '能力详情' });
      expect(dialog).toHaveTextContent('Vue 指南');
      expect(dialog).toHaveTextContent('编码 → 前端');
    } finally {
      restore();
    }
  });

  it('opens a skill from a mobile uncategorized row in the grouped view', async () => {
    server.use(...categoryFixtureStore().handlers);
    const { restore } = renderMobileCategoryPage({ grouped: true });
    try {
      await screen.findByText(/按分类展示，类型筛选仍生效/);
      await userEvent.click(await screen.findByText('数据抓取'));

      const dialog = await screen.findByRole('dialog', { name: '能力详情' });
      expect(dialog).toHaveTextContent('数据抓取');
      expect(dialog).toHaveTextContent('未分类');
    } finally {
      restore();
    }
  });

  it('opens a skill from a mobile row in the flat table view', async () => {
    server.use(...categoryFixtureStore().handlers);
    const { restore } = renderMobileCategoryPage();
    try {
      await userEvent.click(await screen.findByText('Vue 指南'));

      const dialog = await screen.findByRole('dialog', { name: '能力详情' });
      expect(dialog).toHaveTextContent('Vue 指南');
    } finally {
      restore();
    }
  });
});

describe('SkillListPage package upload', () => {
  afterEach(cleanupSkillPage);

  beforeEach(() => { restoreAfterCompletion = () => { vi.restoreAllMocks(); }; });

  it('shows Hook setup guidance and documentation links without replacing entered fields on a language switch', async () => {
    server.use(...packageHandlers());
    renderPage();
    await userEvent.click(screen.getByRole('button', { name: /新增能力/ }));
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).queryByText('Runtime Hook 怎么配置？')).not.toBeInTheDocument();
    await pickSelectOption(dialog.querySelector('.ant-select-selector') as HTMLElement, 'Runtime Hook');
    expect(within(dialog).getByText('Runtime Hook 怎么配置？')).toBeInTheDocument();
    expect(within(dialog).getByRole('link', { name: '查看两个完整模板和配置步骤' })).toHaveAttribute('href', '/help?chapter=runtime-hooks');
    const officialDocs = within(dialog).getByRole('link', { name: 'Qoder CLI Hooks 官方文档' });
    expect(officialDocs).toHaveAttribute('href', 'https://docs.qoder.com/cli/hooks');
    expect(officialDocs).toHaveAttribute('target', '_blank');
    expect(officialDocs).toHaveAttribute('rel', 'noopener noreferrer');
    await userEvent.type(within(dialog).getByLabelText('名称'), 'my-runtime-hook');
    try {
      await act(() => i18n.changeLanguage('en-US'));
      expect(within(dialog).getByText('How do I configure a Runtime Hook?')).toBeInTheDocument();
      expect(within(dialog).getByLabelText('Name')).toHaveValue('my-runtime-hook');
    } finally {
      await act(() => i18n.changeLanguage('zh-CN'));
    }
  });

  it.each([
    ['ZIP', false], ['文件夹', false], ['ZIP', true], ['文件夹', true],
  ] as const)('supports %s for package upload (editing=%s)', async (source, editing) => {
    const api = await import('./api');
    server.use(...packageHandlers());
    const inspect = vi.spyOn(api, 'inspectSkillPackage').mockResolvedValue({
      name: 'uploaded-skill', description: 'Uploaded description', fileName: 'uploaded-skill.zip', packageSize: 100,
    });
    const create = vi.spyOn(api, 'createSkillFromPackage').mockResolvedValue(PACKAGE_SKILL);
    const update = vi.spyOn(api, 'updateSkillPackage').mockResolvedValue(PACKAGE_SKILL);
    renderPage();
    await screen.findByText(PACKAGE_SKILL.name);
    await userEvent.click(screen.getByRole('button', { name: editing ? /编辑/ : /新增能力/ }));
    const dialog = await screen.findByRole('dialog');
    if (!editing) await userEvent.click(within(dialog).getByText('上传文件夹 / ZIP'));
    const file = new File([source === 'ZIP' ? 'archive bytes' : '---\nname: uploaded-skill\ndescription: Uploaded description\n---\n'],
      source === 'ZIP' ? 'uploaded-skill.zip' : 'SKILL.md', { type: source === 'ZIP' ? 'application/zip' : 'text/plain' });
    if (source === '文件夹') Object.defineProperty(file, 'webkitRelativePath', { value: 'uploaded-skill/SKILL.md' });
    await userEvent.upload(within(dialog).getByLabelText(`选择能力${source === 'ZIP' ? ' ZIP' : '文件夹'}`), file);
    await waitFor(() => expect(within(dialog).getByLabelText('展示名称')).toHaveValue('uploaded-skill'));
    expect(inspect).toHaveBeenCalledOnce();
    expect(inspect.mock.calls[0][0].name).toBe('uploaded-skill.zip');
    expect(inspect.mock.calls[0][0].size).toBeGreaterThan(0);
    await waitFor(() => expect(within(dialog).getByRole('button', { name: 'OK' })).toBeEnabled());
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));
    await waitFor(() => expect(editing ? update : create).toHaveBeenCalledOnce());
    if (editing) {
      expect(update).toHaveBeenCalledWith(PACKAGE_SKILL.id, inspect.mock.calls[0][0], {
        type: 'SKILL',
        displayName: 'uploaded-skill',
        displayDescription: 'Uploaded description',
        version: PACKAGE_SKILL.version,
        displayVersion: 0,
      });
    } else {
      expect(create).toHaveBeenCalledWith(inspect.mock.calls[0][0], {
        type: 'SKILL',
        displayName: 'uploaded-skill',
        displayDescription: 'Uploaded description',
      });
    }
  });

  it('keeps the original package and draft when replacement inspection fails', async () => {
    const api = await import('./api');
    server.use(...packageHandlers());
    vi.spyOn(api, 'inspectSkillPackage')
      .mockResolvedValueOnce({ name: 'valid', description: 'Valid', fileName: 'valid.zip', packageSize: 1 })
      .mockRejectedValueOnce(new Error('Invalid archive'));
    const update = vi.spyOn(api, 'updateSkillPackage').mockResolvedValue(PACKAGE_SKILL);
    const tag = vi.spyOn(api, 'setSkillCategory');
    const error = vi.spyOn(message, 'error').mockImplementation(() => (() => undefined) as ReturnType<typeof message.error>);
    renderPage();
    await screen.findByText(PACKAGE_SKILL.name);
    await userEvent.click(screen.getByRole('button', { name: /编辑/ }));
    const dialog = await screen.findByRole('dialog');
    const input = within(dialog).getByLabelText('选择能力 ZIP');
    await userEvent.upload(input, new File(['valid'], 'valid.zip', { type: 'application/zip' }));
    await waitFor(() => expect(within(dialog).getByLabelText('展示名称')).toHaveValue('valid'));
    await userEvent.upload(input, new File(['bad'], 'bad.zip', { type: 'application/zip' }));
    await within(dialog).findByText('Invalid archive');
    // 解析失败后不得降级用上一份 ZIP 或原包保存，必须显式恢复当前包
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));
    await waitFor(() => expect(error).toHaveBeenCalledWith('新包解析失败。请重新选择或继续使用当前包。'));
    expect(update).not.toHaveBeenCalled();
    await userEvent.click(within(dialog).getByRole('button', { name: '继续使用当前包' }));
    await waitFor(() => expect(within(dialog).getByLabelText('展示名称')).toHaveValue(PACKAGE_SKILL.name));
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(update).not.toHaveBeenCalled();
    expect(tag).not.toHaveBeenCalled();
  });
});


describe('SkillListPage live locale', () => {
  afterEach(cleanupSkillPage);

  beforeEach(async () => {
    restoreAfterCompletion = async () => {
      vi.restoreAllMocks();
      useAuthStore.getState().clear();
      window.localStorage.clear();
      await i18n.changeLanguage('zh-CN');
    };
    await i18n.changeLanguage('zh-CN');
  });

  function routed() {
    useAuthStore.setState({ accessLevel: 'ADMIN' });
    const client = new QueryClient({ defaultOptions: { queries: { retry: false, staleTime: Infinity } } });
    clients.push(client);
    const router = createMemoryRouter([{ path: '/skills', element: <SkillListPage /> }], { initialEntries: ['/skills'] });
    return render(<QueryClientProvider client={client}><RouterProvider router={router} /></QueryClientProvider>);
  }
  async function language(locale: 'en-US' | 'zh-CN') { await act(async () => { await i18n.changeLanguage(locale); }); }

  it.each(['create', 'edit'] as const)('shows localized QCA stdio guidance only for stdio in the %s form', async (mode) => {
    const chinese = 'Qoder Cloud Agents 无法挂载 stdio MCP。请选择远程 HTTP MCP，或使用本地执行器。';
    const english = 'Qoder Cloud Agents cannot attach stdio MCP. Choose a remote HTTP MCP or use a local executor.';
    const skill = { ...UNCATEGORIZED_SKILL, type: 'MCP', name: 'stdio-mcp', installSpec: JSON.stringify({ transport: 'stdio', command: 'npx' }) };
    server.use(http.get('/api/skills', () => ok({ list: [skill], total: 1 })));
    routed();
    await screen.findByText(skill.name);
    await userEvent.click(screen.getByRole('button', { name: mode === 'create' ? '新增能力' : '编辑' }));
    const dialog = screen.getByRole('dialog');
    if (mode === 'create') {
      expect(within(dialog).queryByText(chinese)).not.toBeInTheDocument();
      await pickSelectOption(within(dialog).getByLabelText('类型'), 'MCP 服务');
      expect(within(dialog).queryByText(chinese)).not.toBeInTheDocument();
      await pickSelectOption(within(dialog).getByLabelText('服务器类型'), '本地命令（STDIO）');
      await userEvent.type(within(dialog).getByLabelText('可执行文件'), 'npx');
    }
    await waitFor(() => expect(within(dialog).getByText(chinese)).toBeVisible());
    const command = within(dialog).getByLabelText('可执行文件');
    await language('en-US');
    expect(within(dialog).getByText(english)).toBeVisible();
    expect(within(dialog).getByLabelText('Executable')).toBe(command);
    expect(command).toHaveValue('npx');
    for (const transport of ['SSE', 'Streamable HTTP']) {
      await pickSelectOption(within(dialog).getByLabelText('Server type'), transport);
      expect(within(dialog).queryByText(english)).not.toBeInTheDocument();
      expect(within(dialog).getByLabelText('HTTPS URL')).toBeVisible();
    }
    await pickSelectOption(within(dialog).getByLabelText('Server type'), 'Local command (STDIO)');
    expect(within(dialog).getByText(english)).toBeVisible();
    expect(within(dialog).getByLabelText('Executable')).toHaveValue('npx');
  });

  it('updates routed labels and existing category errors without clearing authored drafts or selection', async () => {
    let listCalls = 0;
    server.use(...categoryFixtureStore({ onSkillList: () => { listCalls += 1; } }).handlers);
    routed();
    await screen.findByText('Vue 指南');
    await userEvent.click(screen.getByRole('checkbox', { name: '选择能力 Vue 指南' }));
    expect(screen.getByRole('checkbox', { name: '选择本页全部能力' })).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: '管理分类' }));
    const dialog = screen.getByRole('dialog');
    const name = within(dialog).getByLabelText('分类名称');
    const description = within(dialog).getByPlaceholderText('说明该分类的适用范围与排除项');
    await userEvent.type(description, '<b>未分类</b>');
    await userEvent.click(within(dialog).getByRole('button', { name: '保存分类' }));
    await within(dialog).findByText('请输入分类名称');
    await language('en-US');
    expect(await within(dialog).findByText('Enter a category name')).toBeInTheDocument();
    expect(within(dialog).getByLabelText('Category name')).toBe(name);
    expect(description).toHaveValue('<b>未分类</b>');
    expect(dialog).toHaveTextContent('None (top-level category)');
    expect(screen.getByText('1 selected')).toBeInTheDocument();
    expect(screen.getByRole('checkbox', { name: 'Select capability Vue 指南' })).toBeChecked();
    expect(screen.getByRole('checkbox', { name: 'Select all capabilities on this page' })).toBeInTheDocument();
    expect(listCalls).toBe(1);
    await language('zh-CN');
    expect(await within(dialog).findByText('请输入分类名称')).toBeInTheDocument();
    expect(description).toHaveValue('<b>未分类</b>');
  });

  it.each([['http', false], ['http', true], ['stdio', false], ['stdio', true]] as const)('keeps %s secret state and exact payload through a pending save (replacement=%s)', async (transport, replacement) => {
    const config = transport === 'http'
      ? { transport, url: 'https://example.com/mcp', headers: { Authorization: { kind: 'secretRef', ref: 'never-show' }, Public: '原文' }, timeoutSeconds: 60 }
      : { transport, command: 'npx', args: ['--server-url'], env: { TOKEN: { kind: 'secretRef', ref: 'never-show' }, PUBLIC: '原文' } };
    const skill = { ...UNCATEGORIZED_SKILL, name: '<b>未分类</b>', installSpec: JSON.stringify(config) };
    let body: Record<string, unknown> | undefined;
    let dialog: HTMLElement | undefined;
    let confirm: HTMLElement | undefined;
    const success = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    const gate = fixtureGate<void>(undefined, async () => {
      if (body && confirm?.isConnected) {
        await waitFor(() => {
          expect(success).toHaveBeenCalled();
          expect(confirm).not.toHaveClass('ant-btn-loading');
        });
      }
    });
    server.use(
      http.get('/api/skills', () => ok({ list: [skill], total: 1 })),
      http.put('/api/skills/:id', ({ request }) => gate.track((async () => {
        body = await request.json() as Record<string, unknown>;
        await gate.promise;
        return ok(skill);
      })())),
    );
    const { container } = routed();
    try {
      await within(container).findByText(skill.name);
      await userEvent.click(within(container).getByRole('button', { name: '编辑' }));
      dialog = await pageDialog(container, '编辑能力');
      const name = within(dialog).getByLabelText('名称');
      const mask = within(dialog).getByDisplayValue('********');
      expect(dialog).not.toHaveTextContent('never-show');
      await language('en-US');
      expect(within(dialog).getByLabelText('Name')).toBe(name);
      expect(name).toHaveValue(skill.name);
      expect(mask).toHaveValue('********');
      expect(within(dialog).getAllByRole('textbox', { name: transport === 'http' ? 'Header value' : 'Variable value' })).toContain(mask);
      expect(dialog).not.toHaveTextContent('never-show');
      expect(dialog).toHaveTextContent(transport === 'http' ? 'Streamable HTTP' : 'Local command (STDIO)');
      if (replacement) {
        await userEvent.click(mask);
        expect(mask).toHaveValue('');
        await userEvent.type(mask, 'new <秘密>');
        await language('zh-CN');
        expect(mask).toHaveValue('new <秘密>');
      }
      confirm = within(dialog).getByRole('button', { name: 'OK' });
      await userEvent.click(confirm);
      await waitFor(() => expect(body).toBeDefined());
      const submitted = JSON.parse(body!.installSpec as string);
      expect(submitted).toEqual(transport === 'http'
        ? { transport, url: 'https://example.com/mcp', headers: { Authorization: { secret: true, value: replacement ? 'new <秘密>' : '' }, Public: '原文' }, timeoutSeconds: 60 }
        : { transport, command: 'npx', args: ['--server-url'], env: { TOKEN: { secret: true, value: replacement ? 'new <秘密>' : '' }, PUBLIC: '原文' } });
      await language('zh-CN');
      expect(dialog).not.toHaveTextContent('never-show');
    } finally {
      gate.release();
    }
    await waitFor(() => expect(success).toHaveBeenCalledWith('已保存'));
    await gate.complete();
  });

  it.each([
    [{ success: false, message: '原始故障', ownedFailureCode: 'RUNTIME_WAIT_TIMEOUT', ownedFailureArgs: { seconds: 90 } }, 'Connection failed: Runtime did not respond within 90 seconds; confirm it is online and updated', '连接失败：Runtime 未在 90 秒内返回；请确认该 Runtime 在线且已更新'],
    [{ success: false, message: 'MCP 配置为空' }, 'Connection failed: MCP 配置为空', '连接失败：MCP 配置为空'],
    [{ success: false, message: 'MCP 配置为空', ownedFailureCode: 'constructor' }, 'Connection failed: MCP 配置为空', '连接失败：MCP 配置为空'],
    [{ success: true, message: 'SDK 原文', tools: [] }, 'Connected', '连接成功'],
  ])('rerenders held connection data without retesting and keeps raw unknown origins', async (result, english, chinese) => {
    let tests = 0;
    server.use(
      http.get('/api/skills', () => ok({ list: [UNCATEGORIZED_SKILL], total: 1 })),
      http.get('/api/executors', () => ok([onlineExecutor])),
      http.post('/api/skills/:id/connection-test', ({ request }) => {
        tests += 1;
        expect(new URL(request.url).searchParams.get('executorId')).toBe(String(onlineExecutor.id));
        return ok(result);
      }),
    );
    const { container } = routed();
    await within(container).findByText('数据抓取');
    await pickRuntimeAndConfirm(container);
    if (result.success) {
      const suffix = await within(container).findByText('0 个工具', { selector: '.aw-skill-conn' });
      expect(suffix).toHaveAttribute('title', '连接成功 · 查看 0 个工具');
      await language('en-US');
      const enSuffix = within(container).getByText('0 tools', { selector: '.aw-skill-conn' });
      expect(enSuffix).toHaveAttribute('title', 'Connected · View 0 tools');
      expect(tests).toBe(1);
      // 工具数本身就是工具清单入口
      await userEvent.click(enSuffix);
      const dialog = await pageDialog(container, 'MCP tools (0)');
      expect(dialog).toHaveTextContent('MCP tools (0)');
      expect(dialog).toHaveTextContent('This MCP returned no tools.');
    } else {
      // 行内只留「连接失败」，完整原因进 title，原始未知来源也不改写
      expect(await within(container).findByText('连接失败', { selector: '.aw-skill-conn' })).toHaveAttribute('title', chinese);
      await language('en-US');
      expect(within(container).getByText('Connection failed', { selector: '.aw-skill-conn' })).toHaveAttribute('title', english);
    }
    await language('zh-CN');
    expect(within(container).getByText(result.success ? '0 个工具' : '连接失败', { selector: '.aw-skill-conn' })).toBeInTheDocument();
    expect(tests).toBe(1);
  });

  it.each([['USER_ID_FALLBACK', 'User #7'], [undefined, '用户 #7'], ['constructor', '用户 #7']])('uses explicit modifier provenance and preserves same-looking authored names', async (kind, displayed) => {
    server.use(...packageHandlers({ skill: { ...PACKAGE_SKILL, modifierId: 7, modifierName: '用户 #7', modifierNameKind: kind } }));
    routed();
    await screen.findByText('custom-skill');
    await userEvent.click(screen.getByRole('button', { name: '详情' }));
    await language('en-US');
    expect(screen.getByRole('dialog')).toHaveTextContent(displayed!);
  });

  it('keeps raw package metadata and bytes through a pending inspection without inspecting again', async () => {
    const api = await import('./api');
    const zip = new File(['原始 ZIP bytes'], '用户文件.zip', { type: 'application/zip' });
    let dialog: HTMLElement | undefined;
    let name: HTMLElement | undefined;
    let confirm: HTMLElement | undefined;
    const gate = fixtureGate<Awaited<ReturnType<typeof api.inspectSkillPackage>>>({
      name: '<b>技能</b>', description: '用户 frontmatter 原文', fileName: zip.name, packageSize: zip.size,
    }, async () => {
      if (inspect.mock.calls.length && !create.mock.calls.length && name?.isConnected) {
        await waitFor(() => expect(name).toHaveValue('<b>技能</b>'));
      }
      if (confirm?.isConnected) {
        await waitFor(() => expect(confirm).not.toHaveClass('ant-btn-loading'));
      }
      if (create.mock.calls.length && dialog?.isConnected) {
        await waitFor(() => expect(dialog).not.toBeVisible());
      }
    });
    const inspect = vi.spyOn(api, 'inspectSkillPackage').mockImplementation(() => gate.track(gate.promise));
    const create = vi.spyOn(api, 'createSkillFromPackage').mockResolvedValue(PACKAGE_SKILL);
    server.use(...packageHandlers());
    const { container } = routed();
    try {
      await within(container).findByText('custom-skill');
      await userEvent.click(within(container).getByRole('button', { name: '新增能力' }));
      dialog = await pageDialog(container, '新增能力');
      await userEvent.click(within(dialog).getByText('上传文件夹 / ZIP'));
      const input = within(dialog).getByLabelText('选择能力 ZIP');
      name = within(dialog).getByLabelText('展示名称');
      confirm = within(dialog).getByRole('button', { name: 'OK' });
      await userEvent.upload(input, zip);
      await language('en-US');
      expect(within(dialog).getByLabelText('Select a capability ZIP')).toBe(input);
      await act(async () => { gate.release(); });
      await waitFor(() => expect(within(dialog!).getByLabelText('Display name')).toHaveValue('<b>技能</b>'));
      expect(within(dialog).getByLabelText('Description')).toHaveValue('用户 frontmatter 原文');
      expect(dialog).toHaveTextContent('Selected 用户文件.zip');
      expect(inspect).toHaveBeenCalledTimes(1);
      await userEvent.click(confirm);
      await waitFor(() => expect(create).toHaveBeenCalledWith(zip, { type: 'SKILL', displayName: '<b>技能</b>', displayDescription: '用户 frontmatter 原文' }));
    } finally {
      gate.release();
    }
    await gate.complete();
  });

  it('keeps newer file selection after locale switch and a late older response', async () => {
    const requested: string[] = [];
    let listings = 0;
    let completed = 0;
    let dialog: HTMLElement | undefined;
    const gate = fixtureGate<void>(undefined, async () => {
      if (dialog?.isConnected) {
        const preview = packagePreview(dialog);
        await waitFor(() => expect(preview.querySelector('.ant-spin')).toBeNull());
      }
    });
    server.use(
      http.get('/api/skills/1/package/files', () => { listings += 1; return ok({ files: PACKAGE_FILES, format: 'zip' }); }),
      http.get('/api/skills/1/package/file', ({ request }) => gate.track((async () => {
        const path = new URL(request.url).searchParams.get('path')!;
        requested.push(path);
        if (path === 'SKILL.md') await gate.promise;
        completed += 1;
        return ok(FILE_CONTENTS[path]);
      })())),
      ...packageHandlers(),
    );
    const { container } = routed();
    try {
      await within(container).findByText('custom-skill');
      await userEvent.click(within(container).getByRole('button', { name: '详情' }));
      dialog = await pageDialog(container, '能力详情');
      const tree = within(dialog).getByTestId('skill-package-tree');
      const preview = packagePreview(dialog);
      await waitFor(() => expect(tree.querySelectorAll('.ant-tree-title').length).toBeGreaterThan(0));
      await clickPackageNode(/SKILL\.md/, dialog);
      await waitFor(() => expect(requested).toEqual(['SKILL.md']));
      await language('en-US');
      await clickPackageNode(/guide\.md/, dialog);
      await waitFor(() => expect(preview).toHaveTextContent('参考文档'));
      await act(async () => { gate.release(); await gate.promise; });
      await waitFor(() => expect(completed).toBe(2));
      await act(async () => { await new Promise(resolve => setTimeout(resolve, 0)); });
      expect(preview.querySelector('.ant-spin')).toBeNull();
      expect(preview).toHaveTextContent('参考文档');
      expect(preview).not.toHaveTextContent('这是包内的 Markdown 文件。');
      expect(requested).toEqual(['SKILL.md', 'references/guide.md']);
      expect(listings).toBe(1);
      await language('zh-CN');
      expect(preview).toHaveTextContent('参考文档');
    } finally {
      gate.release();
    }
    await gate.complete();
  });

  it.each([undefined, new Error('操作失败')])('rerenders owned package fallback but preserves a same-looking external error', async (error) => {
    const api = await import('./api');
    const listing = vi.spyOn(api, 'getSkillPackageFiles').mockRejectedValue(error);
    server.use(...packageHandlers());
    routed();
    await screen.findByText('custom-skill');
    await userEvent.click(screen.getByRole('button', { name: '详情' }));
    await waitFor(() => expect(screen.getByRole('dialog').querySelector('.ant-alert-error')).toHaveTextContent('操作失败'));
    await language('en-US');
    expect(screen.getByRole('dialog').querySelector('.ant-alert-error')).toHaveTextContent(error ? '操作失败' : 'Operation failed');
    expect(listing).toHaveBeenCalledTimes(1);
  });

  it('updates shown capability errors and keeps pristine MCP controls and authored name', async () => {
    server.use(...packageHandlers());
    routed();
    await screen.findByText('custom-skill');
    await userEvent.click(screen.getByRole('button', { name: '新增能力' }));
    const dialog = screen.getByRole('dialog');
    const name = within(dialog).getByLabelText('名称');
    await userEvent.type(name, '<b>技能</b>');
    // A supplied name leaves only the installation field errored.
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));
    await within(dialog).findByText('请填写安装方式');
    await language('en-US');
    expect(await within(dialog).findByText('Enter installation instructions')).toBeInTheDocument();
    expect(within(dialog).getByLabelText('Name')).toBe(name);
    expect(name).toHaveValue('<b>技能</b>');
    expect(within(dialog).queryByText('Enter a capability name')).toBeNull();
    await language('zh-CN');
    expect(await within(dialog).findByText('请填写安装方式')).toBeInTheDocument();
  });

  it('uses completion locale for partial batch failure and preserves raw reasons and null category', async () => {
    let body: unknown;
    let dialog: HTMLElement | undefined;
    const warning = vi.spyOn(message, 'warning').mockImplementation(() => undefined as never);
    const gate = fixtureGate<void>(undefined, async () => {
      if (body && dialog?.isConnected) {
        await waitFor(() => {
          expect(warning).toHaveBeenCalled();
          expect(dialog).not.toBeVisible();
          expect(container).toBeInTheDocument();
          expect(within(container).queryByRole('button', { name: i18n.t('skill:category.batch') })).not.toBeInTheDocument();
          for (const checkbox of rowCheckboxes(container)) expect(checkbox).not.toBeChecked();
        });
      }
    });
    server.use(
      ...categoryFixtureStore().handlers,
      http.post('/api/skills/category/batch', ({ request }) => gate.track((async () => {
        body = await request.json();
        await gate.promise;
        return ok([{ skillId: 101, success: true }, { skillId: 102, success: false, message: '<b>能力不存在</b>' }]);
      })())),
    );
    const { container } = routed();
    try {
      await within(container).findByText('Vue 指南');
      const checkboxes = rowCheckboxes(container);
      await userEvent.click(checkboxes[0]);
      await userEvent.click(checkboxes[1]);
      await userEvent.click(within(container).getByRole('button', { name: '批量设置分类' }));
      dialog = await pageDialog(container, '批量设置分类');
      const apply = within(dialog).getByRole('button', { name: /^应\s*用$/ });
      await userEvent.click(apply);
      await waitFor(() => expect(body).toEqual({ skillIds: [101, 102], categoryId: null }));
      await language('en-US');
      await act(async () => { gate.release(); await gate.promise; });
    } finally {
      gate.release();
    }
    await waitFor(() => expect(warning).toHaveBeenCalledWith('Succeeded: 1; failed: 1. #102 <b>能力不存在</b>'));
    await gate.complete();
  });

  it('renders unknown prototype-like type values literally and preserves raw secret config in detail', async () => {
    server.use(http.get('/api/skills', () => ok({ list: [{ ...UNCATEGORIZED_SKILL, type: 'constructor' }, { ...CATEGORIZED_SKILL, type: 'MCP', installSpec: JSON.stringify({ transport: 'stdio', command: 'npx', env: { TOKEN: { kind: 'secretRef', ref: 'hidden-env' } }, headers: { Authorization: { secret: true, value: 'hidden-header' } } }) }], total: 2 })));
    routed();
    await screen.findByText('constructor', { selector: '.ant-tag' });
    await userEvent.click(within(screen.getByText('Vue 指南').closest('tr')!).getByRole('button', { name: '详情' }));
    await language('en-US');
    const dialog = screen.getByRole('dialog');
    expect(dialog).toHaveTextContent('********');
    expect(dialog).toHaveTextContent('"transport": "stdio"');
    expect(dialog).not.toHaveTextContent('hidden-env');
    expect(dialog).not.toHaveTextContent('hidden-header');
    expect(screen.getByText('constructor', { selector: '.ant-tag' })).toBeInTheDocument();
  });


  it('localizes the actual parent close button in the owned modal', async () => {
    server.use(...packageHandlers());
    routed();
    await screen.findByText('custom-skill');
    await userEvent.click(screen.getByRole('button', { name: '新增能力' }));
    const dialog = screen.getByRole('dialog');
    const close = within(dialog).getByRole('button', { name: '关闭' });
    expect(close).toHaveClass('ant-modal-close');
    await language('en-US');
    expect(within(dialog).getByRole('button', { name: 'Close' })).toBe(close);
    await userEvent.click(close);
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  });

});

// ---------------------------------------------------------------------------
// 保存后必须刷新能力列表：否则再次编辑读到旧行，新增能力不出现
// ---------------------------------------------------------------------------

// 与真实后端一致的可变列表存储：写接口直接改 store，刷新后的 GET 才能返回新值。
function skillListStore(initial: Skill[]) {
  const skills = initial.map((skill) => ({ ...skill }));
  let calls = 0;
  const handlers = [
    http.get('/api/skills', ({ request }) => {
      calls += 1;
      const params = new URL(request.url).searchParams;
      const page = Number(params.get('page') ?? '1');
      const size = Number(params.get('size') ?? '10');
      const type = params.get('type');
      const filtered = type ? skills.filter((skill) => skill.type === type) : skills;
      const start = (page - 1) * size;
      return ok({
        list: filtered.slice(start, start + size),
        total: filtered.length,
        pageNum: page,
        pageSize: size,
      });
    }),
  ];
  return { skills, handlers, listCalls: () => calls };
}

async function openEditModal(name: string, scope: HTMLElement = document.body) {
  const row = within(scope).getByText(name).closest('tr') as HTMLElement;
  await userEvent.click(within(row).getByRole('button', { name: /编辑/ }));
  return screen.findByRole('dialog');
}

describe('SkillListPage refresh after save', () => {
  afterEach(cleanupSkillPage);

  beforeEach(() => {
    restoreAfterCompletion = () => {
      useAuthStore.getState().clear();
      window.localStorage.clear();
      vi.restoreAllMocks();
    };
    useAuthStore.getState().clear();
    window.localStorage.clear();
  });

  it('re-displays a stdio MCP env after saving without reloading the page', async () => {
    const successSpy = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    const updateBodies: Array<Record<string, unknown>> = [];
    const store = skillListStore([{
      id: 7, name: 'stdio-mcp', type: 'MCP', description: '', categoryId: null, categoryPath: null,
      installSpec: JSON.stringify({ transport: 'stdio', command: 'npx', args: ['-y', 'demo'], env: {} }),
      version: 1, gmtCreate: '2026-07-01',
    }]);
    server.use(
      ...store.handlers,
      http.put('/api/skills/:id', async ({ params, request }) => {
        const body = await request.json() as Record<string, unknown>;
        updateBodies.push(body);
        const target = store.skills.find((skill) => skill.id === Number(params.id))!;
        target.installSpec = body.installSpec as string;
        return ok({ ...target });
      }),
    );

    renderPage();
    await screen.findByText('stdio-mcp');
    let dialog = await openEditModal('stdio-mcp');

    await userEvent.click(within(dialog).getByRole('button', { name: '添加 Env' }));
    await userEvent.type(within(dialog).getByLabelText('变量名'), 'E2E_TOKEN');
    await userEvent.type(within(dialog).getByLabelText('变量值'), 'abc');
    await userEvent.click(within(dialog).getByRole('checkbox', { name: '私密' }));
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));

    await waitFor(() => expect(successSpy).toHaveBeenCalledWith('已保存'));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(store.listCalls()).toBeGreaterThanOrEqual(2);
    const savedConfig = JSON.parse(updateBodies[0].installSpec as string) as { env: Record<string, unknown> };
    expect(savedConfig.env).toEqual({ E2E_TOKEN: { secret: true, value: 'abc' } });

    // 不刷新页面直接再次编辑：必须回显刚保存的 Env（私密项掩码 + 勾选私密）
    dialog = await openEditModal('stdio-mcp');
    expect(within(dialog).getByLabelText('变量名')).toHaveValue('E2E_TOKEN');
    expect(within(dialog).getByLabelText('变量值')).toHaveValue('********');
    expect(within(dialog).getByRole('checkbox', { name: '私密' })).toBeChecked();
    successSpy.mockRestore();
  });

  it('re-displays HTTP MCP headers and timeout after saving without reloading the page', async () => {
    const successSpy = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    const updateBodies: Array<Record<string, unknown>> = [];
    const store = skillListStore([{
      id: 8, name: 'http-mcp', type: 'MCP', description: '', categoryId: null, categoryPath: null,
      installSpec: JSON.stringify({ transport: 'http', url: 'https://example.com/mcp', headers: {}, timeoutSeconds: 60 }),
      version: 1, gmtCreate: '2026-07-01',
    }]);
    server.use(
      ...store.handlers,
      http.put('/api/skills/:id', async ({ params, request }) => {
        const body = await request.json() as Record<string, unknown>;
        updateBodies.push(body);
        const target = store.skills.find((skill) => skill.id === Number(params.id))!;
        target.installSpec = body.installSpec as string;
        return ok({ ...target });
      }),
    );

    renderPage();
    await screen.findByText('http-mcp');
    let dialog = await openEditModal('http-mcp');

    await userEvent.click(within(dialog).getByRole('button', { name: '添加 Header' }));
    await userEvent.type(within(dialog).getByLabelText('Header 名称'), 'X-Trace');
    await userEvent.type(within(dialog).getByLabelText('Header 值'), 'abc');
    const timeoutInput = dialog.querySelector('.ant-input-number-input') as HTMLElement;
    await userEvent.clear(timeoutInput);
    await userEvent.type(timeoutInput, '120');
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));

    await waitFor(() => expect(successSpy).toHaveBeenCalledWith('已保存'));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(store.listCalls()).toBeGreaterThanOrEqual(2);
    const savedConfig = JSON.parse(updateBodies[0].installSpec as string) as {
      headers: Record<string, unknown>;
      timeoutSeconds: number;
    };
    expect(savedConfig.headers).toEqual({ 'X-Trace': 'abc' });
    expect(savedConfig.timeoutSeconds).toBe(120);

    dialog = await openEditModal('http-mcp');
    expect(within(dialog).getByLabelText('Header 名称')).toHaveValue('X-Trace');
    expect(within(dialog).getByLabelText('Header 值')).toHaveValue('abc');
    expect(dialog.querySelector('.ant-input-number-input')).toHaveValue('120');
    successSpy.mockRestore();
  });

  it('shows a newly created skill in the list immediately', async () => {
    const successSpy = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    const store = skillListStore([]);
    server.use(
      ...store.handlers,
      http.post('/api/skills', async ({ request }) => {
        const body = await request.json() as Record<string, unknown>;
        const created: Skill = {
          id: 201, name: body.name as string, type: 'SKILL', installSpec: body.installSpec as string,
          description: '', categoryId: null, categoryPath: null, version: 1, gmtCreate: '2026-09-16T10:00:00Z',
        };
        store.skills.push(created);
        return ok(created);
      }),
    );

    renderPage();
    await screen.findByRole('button', { name: /新增能力/ });
    await userEvent.click(screen.getByRole('button', { name: /新增能力/ }));
    const dialog = await screen.findByRole('dialog');
    await userEvent.type(within(dialog).getByPlaceholderText('如: code-review-mcp'), '新技能');
    await userEvent.type(within(dialog).getByPlaceholderText('如: npx @anthropic/mcp-server-github'), 'npm i new-skill');
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));

    await waitFor(() => expect(successSpy).toHaveBeenCalledWith('创建成功'));
    // 不刷新页面：新增能力直接出现在表格中
    expect(await screen.findByText('新技能')).toBeInTheDocument();
    expect(store.listCalls()).toBeGreaterThanOrEqual(2);
    successSpy.mockRestore();
  });

  it('updates the edited name and description in the list immediately', async () => {
    const successSpy = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    const updateBodies: Array<Record<string, unknown>> = [];
    const store = skillListStore([{ ...CATEGORIZED_SKILL }]);
    server.use(
      ...store.handlers,
      http.put('/api/skills/:id', async ({ params, request }) => {
        const body = await request.json() as Record<string, unknown>;
        updateBodies.push(body);
        const target = store.skills.find((skill) => skill.id === Number(params.id))!;
        target.name = body.name as string;
        target.description = body.description as string;
        return ok({ ...target });
      }),
    );

    renderPage();
    await screen.findByText('Vue 指南');
    const dialog = await openEditModal('Vue 指南');
    const nameInput = within(dialog).getByPlaceholderText('如: code-review-mcp');
    await userEvent.clear(nameInput);
    await userEvent.type(nameInput, 'Vue 指南 v2');
    const descriptionInput = within(dialog).getByLabelText('描述');
    await userEvent.clear(descriptionInput);
    await userEvent.type(descriptionInput, '更新后的描述');
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));

    await waitFor(() => expect(successSpy).toHaveBeenCalledWith('已保存'));
    expect(updateBodies[0]).toMatchObject({ name: 'Vue 指南 v2', description: '更新后的描述' });
    expect(updateBodies[0]).not.toHaveProperty('categoryId');
    await waitFor(() => expect(screen.getByText('Vue 指南 v2')).toBeInTheDocument());
    expect(screen.queryByText('Vue 指南')).not.toBeInTheDocument();
    successSpy.mockRestore();
  });

  it('shows a package-created skill in the list immediately', async () => {
    const api = await import('./api');
    const successSpy = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    const store = skillListStore([]);
    server.use(...store.handlers);
    vi.spyOn(api, 'inspectSkillPackage').mockResolvedValue({
      name: 'uploaded-skill', description: 'Uploaded description', fileName: 'uploaded-skill.zip', packageSize: 100,
    });
    const created: Skill = {
      id: 301, name: 'uploaded-skill', type: 'SKILL', installSpec: '{"source":"OSS_ZIP"}', description: 'Uploaded description',
      sourceType: 'OSS_ZIP', packageFileName: 'uploaded-skill.zip', categoryId: null, categoryPath: null,
      version: 1, gmtCreate: '2026-07-01T10:00:00Z',
    };
    vi.spyOn(api, 'createSkillFromPackage').mockImplementation(async () => {
      store.skills.push(created);
      return created;
    });

    renderPage();
    await screen.findByRole('button', { name: /新增能力/ });
    await userEvent.click(screen.getByRole('button', { name: /新增能力/ }));
    const dialog = await screen.findByRole('dialog');
    await userEvent.click(within(dialog).getByText('上传文件夹 / ZIP'));
    await userEvent.upload(
      within(dialog).getByLabelText('选择能力 ZIP'),
      new File(['archive bytes'], 'uploaded-skill.zip', { type: 'application/zip' }),
    );
    await waitFor(() => expect(within(dialog).getByLabelText('展示名称')).toHaveValue('uploaded-skill'));
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));

    await waitFor(() => expect(successSpy).toHaveBeenCalledWith('上传成功'));
    expect(await screen.findByText('uploaded-skill')).toBeInTheDocument();
    expect(store.listCalls()).toBeGreaterThanOrEqual(2);
    successSpy.mockRestore();
  });

  it('shows a replaced package in the list immediately', async () => {
    const api = await import('./api');
    const successSpy = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    const store = skillListStore([{ ...PACKAGE_SKILL }]);
    server.use(...store.handlers);
    vi.spyOn(api, 'inspectSkillPackage').mockResolvedValue({
      name: 'custom-skill-v2', description: '覆盖后的描述', fileName: 'custom-skill-v2.zip', packageSize: 120,
    });
    const updated: Skill = { ...PACKAGE_SKILL, name: 'custom-skill-v2', description: '覆盖后的描述' };
    vi.spyOn(api, 'updateSkillPackage').mockImplementation(async () => {
      store.skills[0] = { ...updated };
      return updated;
    });

    renderPage();
    await screen.findByText('custom-skill');
    const dialog = await openEditModal('custom-skill');
    await userEvent.upload(
      within(dialog).getByLabelText('选择能力 ZIP'),
      new File(['replacement bytes'], 'custom-skill-v2.zip', { type: 'application/zip' }),
    );
    await waitFor(() => expect(within(dialog).getByLabelText('展示名称')).toHaveValue('custom-skill-v2'));
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));

    await waitFor(() => expect(successSpy).toHaveBeenCalledWith('已覆盖上传'));
    await waitFor(() => expect(screen.getByText('custom-skill-v2')).toBeInTheDocument());
    expect(screen.queryByText('custom-skill')).not.toBeInTheDocument();
    expect(store.listCalls()).toBeGreaterThanOrEqual(2);
    successSpy.mockRestore();
  });

  it('refreshes the grouped view after saving an edit', async () => {
    const successSpy = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    const store = skillListStore([{ ...CATEGORIZED_SKILL }, { ...UNCATEGORIZED_SKILL }]);
    server.use(
      http.get('/api/categories', () => ok(CATEGORIES)),
      ...store.handlers,
      http.put('/api/skills/:id', async ({ params, request }) => {
        const body = await request.json() as Record<string, unknown>;
        const target = store.skills.find((skill) => skill.id === Number(params.id))!;
        target.name = body.name as string;
        return ok({ ...target });
      }),
    );

    renderCategoryPage();
    await screen.findByText('Vue 指南');
    await clickViewOption('分组');
    await screen.findByText(/按分类展示，类型筛选仍生效/);
    const card = screen.getByRole('button', { name: /新增能力/ }).closest('.aw-skill-page') as HTMLElement;

    const dialog = await openEditModal('Vue 指南', card);
    const nameInput = within(dialog).getByPlaceholderText('如: code-review-mcp');
    await userEvent.clear(nameInput);
    await userEvent.type(nameInput, 'Vue 指南 v2');
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));

    await waitFor(() => expect(successSpy).toHaveBeenCalledWith('已保存'));
    await waitFor(() => expect(within(card).getByText('Vue 指南 v2')).toBeInTheDocument());
    expect(within(card).queryByText('Vue 指南')).not.toBeInTheDocument();
    successSpy.mockRestore();
  });

  it('keeps the form open and skips the refresh when saving fails', async () => {
    const errorSpy = vi.spyOn(message, 'error').mockImplementation(() => undefined as never);
    const store = skillListStore([{ ...CATEGORIZED_SKILL }]);
    server.use(
      ...store.handlers,
      http.put('/api/skills/:id', () => fail('保存失败')),
    );

    renderPage();
    await screen.findByText('Vue 指南');
    const listCallsBefore = store.listCalls();
    const dialog = await openEditModal('Vue 指南');
    const nameInput = within(dialog).getByPlaceholderText('如: code-review-mcp');
    await userEvent.clear(nameInput);
    await userEvent.type(nameInput, 'Vue 指南 v2');
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));

    await waitFor(() => expect(errorSpy).toHaveBeenCalledWith('保存失败'));
    expect(screen.getByRole('dialog')).toBeInTheDocument();
    // 保存失败不得刷新列表，表格仍保留保存前的数据
    expect(store.listCalls()).toBe(listCallsBefore);
    expect(screen.getByText('Vue 指南')).toBeInTheDocument();
    errorSpy.mockRestore();
  });
});


describe('SkillListPage delete in-use references', () => {
  afterEach(cleanupSkillPage);

  beforeEach(() => {
    restoreAfterCompletion = () => { vi.restoreAllMocks(); };
    useAuthStore.getState().clear();
    useAuthStore.getState().setCurrentWorkspace({ id: 10002, name: '主空间', description: '' }, 'READ_WRITE');
  });

  const skill = {
    id: 7,
    name: 'GitHub MCP',
    type: 'MCP',
    installSpec: 'npx @anthropic/mcp-server-github',
    description: 'GitHub integration',
    version: 1,
    gmtCreate: '2026-07-01',
  } as const;

  function mockListAndDelete(deleteHandler: (id: string) => Response) {
    server.use(
      http.get('/api/skills', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null,
        data: { list: [skill], total: 1, pageNum: 1, pageSize: 20 },
      })),
      http.get('/api/categories', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null, data: [],
      })),
      http.get('/api/executors', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null, data: [],
      })),
      http.delete('/api/skills/:id', ({ params }) => deleteHandler(String(params.id))),
    );
  }

  async function clickPopconfirm(title: string, action: 'confirm' | 'cancel' = 'confirm') {
    const titleNode = await screen.findByText(title);
    const popup = titleNode.closest('.ant-popconfirm') as HTMLElement;
    expect(popup).not.toBeNull();
    const primary = popup.querySelector('.ant-popconfirm-buttons .ant-btn-primary') as HTMLButtonElement;
    const cancel = Array.from(popup.querySelectorAll('.ant-popconfirm-buttons button'))
      .find((button) => button !== primary) as HTMLButtonElement;
    await userEvent.click(action === 'confirm' ? primary : cancel);
  }

  it('opens references on 22004 and keeps refresh, link, empty and close read-only', async () => {
    const deleteCalls: string[] = [];
    let refsCalls = 0;
    mockListAndDelete((id) => {
      deleteCalls.push(id);
      return HttpResponse.json({
        success: false, code: '22004', message: '技能被数字员工引用,无法删除', traceId: null, data: null,
      });
    });
    server.use(
      http.get('/api/skills/7/references', () => {
        refsCalls += 1;
        if (refsCalls === 1) {
          return HttpResponse.json({
            success: true, code: '0', message: '', traceId: null,
            data: {
              skillId: '7',
              agentCount: 2,
              agents: [
                {
                  agentId: '1024', agentName: '需求分析师', editingStatus: 'DRAFT',
                  references: [{ source: 'ONLINE', versionNo: 3 }, { source: 'DRAFT', versionNo: 4 }],
                },
                {
                  agentId: '2048', agentName: null, editingStatus: 'PENDING_REVIEW',
                  references: [{ source: 'ONLINE', versionNo: 5 }],
                },
              ],
            },
          });
        }
        return HttpResponse.json({
          success: true, code: '0', message: '', traceId: null,
          data: { skillId: '7', agentCount: 0, agents: [] },
        });
      }),
    );

    renderPage();
    await screen.findByText('GitHub MCP');

    await userEvent.click(screen.getByRole('button', { name: '删除' }));
    await clickPopconfirm('确认删除该技能吗？', 'cancel');
    expect(deleteCalls).toEqual([]);
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();

    await userEvent.click(screen.getByRole('button', { name: '删除' }));
    await clickPopconfirm('确认删除该技能吗？', 'confirm');
    await waitFor(() => expect(deleteCalls).toEqual(['7']));

    const dialog = await screen.findByRole('dialog', { name: /能力正在使用/ });
    const list = await within(dialog).findByRole('list', { name: '引用清单' });
    expect(list).toHaveTextContent('需求分析师');
    expect(screen.queryByText('确认删除该技能吗？')).not.toBeVisible();
    expect(refsCalls).toBe(1);
    const link = within(dialog).getByRole('link', { name: /去能力配置/ });
    expect(link).toHaveAttribute('href', '/agents/1024/edit?workspaceId=10002&skillId=7#capability');
    expect(link).toHaveAttribute('target', '_blank');
    expect(link).toHaveAttribute('rel', 'noopener noreferrer');

    await userEvent.click(within(dialog).getByRole('button', { name: /刷新引用/ }));
    await within(await screen.findByRole('dialog', { name: /已无数字员工引用/ })).findByText(
      '「GitHub MCP」已无引用。请返回列表重新确认删除。',
    );
    expect(refsCalls).toBe(2);
    expect(deleteCalls).toEqual(['7']);

    const emptyDialog = screen.getByRole('dialog', { name: /已无数字员工引用/ });
    await userEvent.click(within(emptyDialog).getByRole('button', { name: '返回能力列表' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    await waitFor(() => expect(document.activeElement).toBe(screen.getByRole('button', { name: '删除' })));
    expect(deleteCalls).toEqual(['7']);
  });

  it('closes the confirmation and shows the server message for non-22004 failures', async () => {
    const errorSpy = vi.spyOn(message, 'error').mockImplementation(() => undefined as never);
    mockListAndDelete(() => HttpResponse.json({
      success: false, code: '10000', message: '删除服务繁忙', traceId: null, data: null,
    }));

    renderPage();
    await screen.findByText('GitHub MCP');
    await userEvent.click(screen.getByRole('button', { name: '删除' }));
    await clickPopconfirm('确认删除该技能吗？', 'confirm');

    await waitFor(() => expect(errorSpy).toHaveBeenCalledWith('删除服务繁忙'));
    await waitFor(() => expect(screen.queryByText('确认删除该技能吗？')).not.toBeVisible());
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  });

  it('falls back to a localized delete error when the server message is empty', async () => {
    const errorSpy = vi.spyOn(message, 'error').mockImplementation(() => undefined as never);
    mockListAndDelete(() => HttpResponse.json({
      success: false, code: '10000', message: '', traceId: null, data: null,
    }));

    renderPage();
    await screen.findByText('GitHub MCP');
    await userEvent.click(screen.getByRole('button', { name: '删除' }));
    await clickPopconfirm('确认删除该技能吗？', 'confirm');

    await waitFor(() => expect(errorSpy).toHaveBeenCalledWith('删除能力失败，请稍后重试。'));
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  });

  it('refreshes the list and closes the confirmation after a successful delete', async () => {
    const successSpy = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    let listCalls = 0;
    const deleteCalls: string[] = [];
    server.use(
      http.get('/api/skills', () => {
        listCalls += 1;
        return HttpResponse.json({
          success: true, code: '0', message: '', traceId: null,
          data: { list: [skill], total: 1, pageNum: 1, pageSize: 20 },
        });
      }),
      http.get('/api/categories', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null, data: [],
      })),
      http.get('/api/executors', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null, data: [],
      })),
      http.delete('/api/skills/:id', ({ params }) => {
        deleteCalls.push(String(params.id));
        return HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: null });
      }),
    );

    renderPage();
    await screen.findByText('GitHub MCP');
    const initialListCalls = listCalls;
    await userEvent.click(screen.getByRole('button', { name: '删除' }));
    await clickPopconfirm('确认删除该技能吗？', 'confirm');

    await waitFor(() => expect(successSpy).toHaveBeenCalledWith('已删除'));
    await waitFor(() => expect(listCalls).toBeGreaterThan(initialListCalls));
    await waitFor(() => expect(screen.queryByText('确认删除该技能吗？')).not.toBeVisible());
    expect(deleteCalls).toEqual(['7']);
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  });

  it('closes the references modal and ignores late responses after switching workspace', async () => {
    let releaseReferences!: () => void;
    const referencesGate = new Promise<void>((resolve) => { releaseReferences = resolve; });
    mockListAndDelete(() => HttpResponse.json({
      success: false, code: '22004', message: '技能被数字员工引用,无法删除', traceId: null, data: null,
    }));
    server.use(
      http.get('/api/skills/7/references', async () => {
        await referencesGate;
        return HttpResponse.json({
          success: true, code: '0', message: '', traceId: null,
          data: {
            skillId: '7',
            agentCount: 1,
            agents: [{
              agentId: '1024', agentName: '旧空间员工', editingStatus: null,
              references: [{ source: 'ONLINE', versionNo: 3 }],
            }],
          },
        });
      }),
    );

    renderPage();
    await screen.findByText('GitHub MCP');
    await userEvent.click(screen.getByRole('button', { name: '删除' }));
    await clickPopconfirm('确认删除该技能吗？', 'confirm');
    const dialog = await screen.findByRole('dialog', { name: /能力正在使用/ });
    expect(within(dialog).getByText('正在加载引用清单…')).toBeInTheDocument();

    act(() => {
      useAuthStore.getState().setCurrentWorkspace({ id: 20003, name: '另一个空间', description: '' }, 'READ_WRITE');
    });
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    releaseReferences();
    await act(async () => { await Promise.resolve(); });
    expect(screen.queryByText('旧空间员工')).not.toBeInTheDocument();
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  });

  it('opens the same references modal from the grouped view', async () => {
    mockListAndDelete(() => HttpResponse.json({
      success: false, code: '22004', message: '技能被数字员工引用,无法删除', traceId: null, data: null,
    }));
    server.use(
      http.get('/api/skills/7/references', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null,
        data: {
          skillId: '7',
          agentCount: 1,
          agents: [{
            agentId: '1024', agentName: '需求分析师', editingStatus: 'DRAFT',
            references: [{ source: 'DRAFT', versionNo: 2 }],
          }],
        },
      })),
    );

    renderPage();
    await screen.findByText('GitHub MCP');
    await userEvent.click(screen.getByText('分组'));
    await screen.findByText(/按分类展示，类型筛选仍生效/);

    await userEvent.click(screen.getByRole('button', { name: '删除' }));
    await clickPopconfirm('确认删除该技能吗？', 'confirm');

    const dialog = await screen.findByRole('dialog', { name: /能力正在使用/ });
    const list = await within(dialog).findByRole('list', { name: '引用清单' });
    expect(list).toHaveTextContent('需求分析师');
    expect(within(dialog).getByRole('link', { name: /去能力配置/ })).toHaveAttribute(
      'href',
      '/agents/1024/edit?workspaceId=10002&skillId=7#capability',
    );
  });

  it('re-queries references when the modal is closed and reopened from another delete conflict', async () => {
    const deleteCalls: string[] = [];
    let refsCalls = 0;
    mockListAndDelete((id) => {
      deleteCalls.push(id);
      return HttpResponse.json({
        success: false, code: '22004', message: '技能被数字员工引用,无法删除', traceId: null, data: null,
      });
    });
    server.use(
      http.get('/api/skills/7/references', () => {
        refsCalls += 1;
        return HttpResponse.json({
          success: true, code: '0', message: '', traceId: null,
          data: refsCalls === 1
            ? {
              skillId: '7',
              agentCount: 1,
              agents: [{
                agentId: '1024', agentName: '首次查询员工', editingStatus: null,
                references: [{ source: 'ONLINE', versionNo: 3 }],
              }],
            }
            : {
              skillId: '7',
              agentCount: 1,
              agents: [{
                agentId: '2048', agentName: '重开查询员工', editingStatus: 'DRAFT',
                references: [{ source: 'DRAFT', versionNo: 4 }],
              }],
            },
        });
      }),
    );

    renderPage();
    await screen.findByText('GitHub MCP');
    await userEvent.click(screen.getByRole('button', { name: '删除' }));
    await clickPopconfirm('确认删除该技能吗？', 'confirm');
    const firstDialog = await screen.findByRole('dialog', { name: /能力正在使用/ });
    const firstList = await within(firstDialog).findByRole('list', { name: '引用清单' });
    expect(firstList).toHaveTextContent('首次查询员工');
    expect(refsCalls).toBe(1);

    const closeButton = firstDialog.querySelector('.ref-foot .ant-btn-primary') as HTMLElement;
    await userEvent.click(closeButton);
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());

    await userEvent.click(screen.getByRole('button', { name: '删除' }));
    await clickPopconfirm('确认删除该技能吗？', 'confirm');
    const secondDialog = await screen.findByRole('dialog', { name: /能力正在使用/ });
    const secondList = await within(secondDialog).findByRole('list', { name: '引用清单' });
    await waitFor(() => expect(refsCalls).toBe(2));
    expect(secondList).toHaveTextContent('重开查询员工');
    expect(secondList).not.toHaveTextContent('首次查询员工');
    expect(deleteCalls).toEqual(['7', '7']);
  });
});

// ---------------------------------------------------------------------------

describe('SkillListPage display editing and package boundaries', () => {
  afterEach(cleanupSkillPage);

  beforeEach(() => {
    restoreAfterCompletion = () => {
      vi.restoreAllMocks();
      useAuthStore.getState().clear();
      window.localStorage.clear();
    };
    useAuthStore.setState({
      accessLevel: 'ADMIN',
      user: { id: 7, username: 'alice', nickname: 'Alice', email: 'alice@example.com' },
      currentWorkspace: { id: 10002, name: '验证项目', description: '' },
    });
  });

  const DISPLAY_SKILL: Skill = {
    ...PACKAGE_SKILL,
    id: 11,
    name: 'real-skill',
    description: '包解析描述',
    displayName: '展示名称',
    displayDescription: '自定义描述',
    displayVersion: 2,
    version: 4,
    categoryId: 1,
    categoryPath: '编码',
  };

  const ALIAS_SKILL: Skill = {
    ...PACKAGE_SKILL,
    id: 12,
    name: 'real-skill',
    description: '包解析描述',
    displayName: '我的别名',
    displayVersion: 2,
    version: 4,
    categoryId: null,
    categoryPath: null,
  };

  function displayHandlers(skill: Skill = DISPLAY_SKILL) {
    return [
      http.get('/api/categories', () => ok(CATEGORIES)),
      http.get('/api/executors', () => ok([])),
      http.get('/api/skills', () => ok({ list: [skill], total: 1, pageNum: 1, pageSize: 20 })),
    ];
  }

  async function openEditDialog(skill: Skill = DISPLAY_SKILL) {
    renderPage();
    await screen.findByText(skillDisplayText(skill));
    const row = screen.getByText(skillDisplayText(skill)).closest('tr') as HTMLElement;
    await userEvent.click(within(row).getByRole('button', { name: /编辑/ }));
    const dialog = await pageDialog(document.body, '编辑能力');
    return dialog;
  }

  function skillDisplayText(skill: Skill) {
    return skill.displayName ?? skill.name;
  }

  async function selectCategory(dialog: HTMLElement, label: string) {
    const selectors = dialog.querySelectorAll('.ant-select-selector');
    await pickSelectOption(selectors[selectors.length - 1] as HTMLElement, label);
  }

  it('retags an uploaded-package skill without reselecting or touching package or display', async () => {
    const api = await import('./api');
    const tagCalls: Array<{ id: number; body: Record<string, unknown> }> = [];
    const inspect = vi.spyOn(api, 'inspectSkillPackage');
    const updatePackage = vi.spyOn(api, 'updateSkillPackage');
    const updateDisplay = vi.spyOn(api, 'updateSkillDisplay');
    const updateSkillSpy = vi.spyOn(api, 'updateSkill');
    const tag = vi.spyOn(api, 'setSkillCategory').mockImplementation(async (id, categoryId) => {
      tagCalls.push({ id, body: { categoryId } });
    });
    const success = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    server.use(...displayHandlers());

    const dialog = await openEditDialog();
    expect(within(dialog).getByText('能力包')).not.toHaveClass('ant-form-item-required');
    expect(within(dialog).getByText('技能标识：real-skill')).toBeInTheDocument();
    expect(within(dialog).getByText('当前包：custom-skill.zip')).toBeInTheDocument();
    await selectCategory(dialog, '办公');
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));

    await waitFor(() => expect(tagCalls).toEqual([{ id: 11, body: { categoryId: 3 } }]));
    expect(tag).toHaveBeenCalledTimes(1);
    expect(inspect).not.toHaveBeenCalled();
    expect(updatePackage).not.toHaveBeenCalled();
    expect(updateDisplay).not.toHaveBeenCalled();
    expect(updateSkillSpy).not.toHaveBeenCalled();
    expect(success).toHaveBeenCalledWith('分类已保存');
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  });

  it('closes without writes when nothing changed', async () => {
    const api = await import('./api');
    const inspect = vi.spyOn(api, 'inspectSkillPackage');
    const updatePackage = vi.spyOn(api, 'updateSkillPackage');
    const updateDisplay = vi.spyOn(api, 'updateSkillDisplay');
    const tag = vi.spyOn(api, 'setSkillCategory');
    const success = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    server.use(...displayHandlers());

    const dialog = await openEditDialog();
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));

    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(inspect).not.toHaveBeenCalled();
    expect(updatePackage).not.toHaveBeenCalled();
    expect(updateDisplay).not.toHaveBeenCalled();
    expect(tag).not.toHaveBeenCalled();
    expect(success).not.toHaveBeenCalled();
  });

  it('saves only display fields through the dedicated endpoint and clears description explicitly', async () => {
    const api = await import('./api');
    const updateDisplay = vi.spyOn(api, 'updateSkillDisplay').mockResolvedValue({
      ...DISPLAY_SKILL, displayName: '中文能力名称', displayDescription: '', displayVersion: 3,
    });
    const inspect = vi.spyOn(api, 'inspectSkillPackage');
    const updatePackage = vi.spyOn(api, 'updateSkillPackage');
    const tag = vi.spyOn(api, 'setSkillCategory');
    const success = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    server.use(...displayHandlers());

    const dialog = await openEditDialog();
    const nameInput = within(dialog).getByLabelText('展示名称');
    await userEvent.clear(nameInput);
    await userEvent.type(nameInput, '中文能力名称');
    const descriptionInput = within(dialog).getByLabelText('描述');
    await userEvent.clear(descriptionInput);
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));

    await waitFor(() => expect(updateDisplay).toHaveBeenCalledWith(11, {
      version: 4,
      displayVersion: 2,
      displayName: '中文能力名称',
      displayDescription: '',
    }));
    expect(inspect).not.toHaveBeenCalled();
    expect(updatePackage).not.toHaveBeenCalled();
    expect(tag).not.toHaveBeenCalled();
    expect(success).toHaveBeenCalledWith('已保存');
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  });

  it('saves display before tagging when both change', async () => {
    const api = await import('./api');
    const order: string[] = [];
    vi.spyOn(api, 'updateSkillDisplay').mockImplementation(async () => {
      order.push('display');
      return { ...DISPLAY_SKILL, displayName: '新展示', displayVersion: 3 };
    });
    vi.spyOn(api, 'setSkillCategory').mockImplementation(async () => {
      order.push('category');
    });
    vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    server.use(...displayHandlers());

    const dialog = await openEditDialog();
    const nameInput = within(dialog).getByLabelText('展示名称');
    await userEvent.clear(nameInput);
    await userEvent.type(nameInput, '新展示');
    await selectCategory(dialog, '办公');
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));

    await waitFor(() => expect(order).toEqual(['display', 'category']));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  });

  it('creates a package with custom display name and explicit empty description', async () => {
    const api = await import('./api');
    const inspect = vi.spyOn(api, 'inspectSkillPackage').mockResolvedValue({
      name: 'parsed-skill', description: 'Parsed desc', fileName: 'parsed-skill.zip', packageSize: 10,
    });
    const created: Skill = {
      id: 301, name: 'parsed-skill', type: 'SKILL', installSpec: '{"source":"OSS_ZIP"}', description: 'Parsed desc',
      sourceType: 'OSS_ZIP', packageFileName: 'parsed-skill.zip', displayName: '中文展示', displayDescription: '',
      displayVersion: 1, version: 1, categoryId: null, categoryPath: null, gmtCreate: '2026-07-01',
    };
    const create = vi.spyOn(api, 'createSkillFromPackage').mockResolvedValue(created);
    const tag = vi.spyOn(api, 'setSkillCategory');
    const success = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    server.use(...displayHandlers());

    renderPage();
    await screen.findByText('展示名称');
    await userEvent.click(screen.getByRole('button', { name: /新增能力/ }));
    const dialog = await pageDialog(document.body, '新增能力');
    await userEvent.click(within(dialog).getByText('上传文件夹 / ZIP'));
    const file = new File(['archive'], 'parsed-skill.zip', { type: 'application/zip' });
    await userEvent.upload(within(dialog).getByLabelText('选择能力 ZIP'), file);
    await waitFor(() => expect(within(dialog).getByLabelText('展示名称')).toHaveValue('parsed-skill'));
    expect(within(dialog).getByText('技能标识：parsed-skill')).toBeInTheDocument();
    const nameInput = within(dialog).getByLabelText('展示名称');
    await userEvent.clear(nameInput);
    await userEvent.type(nameInput, '中文展示');
    await userEvent.clear(within(dialog).getByLabelText('描述'));
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));

    await waitFor(() => expect(create).toHaveBeenCalledWith(file, {
      type: 'SKILL',
      displayName: '中文展示',
      displayDescription: '',
    }));
    expect(inspect).toHaveBeenCalledTimes(1);
    expect(tag).not.toHaveBeenCalled();
    expect(success).toHaveBeenCalledWith('上传成功');
  });

  it('keeps customized display while following-default fields adopt the new package values', async () => {
    const api = await import('./api');
    const inspect = vi.spyOn(api, 'inspectSkillPackage').mockResolvedValue({
      name: 'parsed-v2', description: '新包描述', fileName: 'v2.zip', packageSize: 20,
    });
    const updated = { ...ALIAS_SKILL, name: 'parsed-v2', description: '新包描述', displayDescription: '新包描述', version: 5, displayVersion: 3 };
    const update = vi.spyOn(api, 'updateSkillPackage').mockResolvedValue(updated);
    vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    server.use(...displayHandlers(ALIAS_SKILL));

    const dialog = await openEditDialog(ALIAS_SKILL);
    const zip = new File(['v2 bytes'], 'v2.zip', { type: 'application/zip' });
    await userEvent.upload(within(dialog).getByLabelText('选择能力 ZIP'), zip);

    await waitFor(() => expect(within(dialog).getByText('技能标识：parsed-v2')).toBeInTheDocument());
    expect(inspect).toHaveBeenCalledTimes(1);
    expect(within(dialog).getByLabelText('展示名称')).toHaveValue('我的别名');
    expect(within(dialog).getByLabelText('描述')).toHaveValue('新包描述');
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));

    await waitFor(() => expect(update).toHaveBeenCalledWith(12, zip, {
      type: 'SKILL',
      displayName: '我的别名',
      displayDescription: '新包描述',
      version: 4,
      displayVersion: 2,
    }));
  });

  it('blocks a failed replacement until keeping the current package restores the prior draft', async () => {
    const api = await import('./api');
    vi.spyOn(api, 'inspectSkillPackage')
      .mockResolvedValueOnce({ name: 'good-package', description: '好包描述', fileName: 'good.zip', packageSize: 10 })
      .mockRejectedValueOnce(new Error('Invalid archive'));
    const updatePackage = vi.spyOn(api, 'updateSkillPackage');
    const updateDisplay = vi.spyOn(api, 'updateSkillDisplay').mockResolvedValue({
      ...ALIAS_SKILL, displayName: '手写草稿', displayDescription: '包解析描述', displayVersion: 3,
    });
    const tagCalls: Array<{ id: number; body: Record<string, unknown> }> = [];
    vi.spyOn(api, 'setSkillCategory').mockImplementation(async (id, categoryId) => {
      tagCalls.push({ id, body: { categoryId } });
    });
    const error = vi.spyOn(message, 'error').mockImplementation(() => (() => undefined) as ReturnType<typeof message.error>);
    vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    server.use(...displayHandlers(ALIAS_SKILL));

    const dialog = await openEditDialog(ALIAS_SKILL);
    const nameInput = within(dialog).getByLabelText('展示名称');
    await userEvent.clear(nameInput);
    await userEvent.type(nameInput, '手写草稿');
    await selectCategory(dialog, '办公');
    const input = within(dialog).getByLabelText('选择能力 ZIP');
    await userEvent.upload(input, new File(['good'], 'good.zip', { type: 'application/zip' }));
    await waitFor(() => expect(within(dialog).getByLabelText('描述')).toHaveValue('好包描述'));
    await userEvent.upload(input, new File(['bad'], 'bad.zip', { type: 'application/zip' }));
    await within(dialog).findByText('Invalid archive');

    // 失败后明确阻止提交，不得降级保存到原包
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));
    await waitFor(() => expect(error).toHaveBeenCalledWith('新包解析失败。请重新选择或继续使用当前包。'));
    expect(updatePackage).not.toHaveBeenCalled();
    expect(updateDisplay).not.toHaveBeenCalled();

    // 恢复原包后回到选包前的草稿与分类，可继续保存
    await userEvent.click(within(dialog).getByRole('button', { name: '继续使用当前包' }));
    await waitFor(() => expect(within(dialog).getByLabelText('展示名称')).toHaveValue('手写草稿'));
    expect(within(dialog).getByLabelText('描述')).toHaveValue('包解析描述');
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));

    await waitFor(() => expect(updateDisplay).toHaveBeenCalledWith(12, {
      version: 4,
      displayVersion: 2,
      displayName: '手写草稿',
      displayDescription: '包解析描述',
    }));
    await waitFor(() => expect(tagCalls).toEqual([{ id: 12, body: { categoryId: 3 } }]));
    expect(updatePackage).not.toHaveBeenCalled();
  });

  it('ignores a late older inspection response and submits the newer file', async () => {
    const api = await import('./api');
    let releaseFirst!: (value: { name: string; description: string; fileName: string; packageSize: number }) => void;
    const firstInspection = new Promise<{ name: string; description: string; fileName: string; packageSize: number }>((resolve) => {
      releaseFirst = resolve;
    });
    const inspect = vi.spyOn(api, 'inspectSkillPackage')
      .mockImplementationOnce(() => firstInspection)
      .mockResolvedValueOnce({ name: 'second-skill', description: 'Second', fileName: 'second.zip', packageSize: 20 });
    const created: Skill = {
      id: 302, name: 'second-skill', type: 'SKILL', installSpec: '{"source":"OSS_ZIP"}', description: 'Second',
      sourceType: 'OSS_ZIP', packageFileName: 'second.zip', displayName: 'second-skill', displayDescription: 'Second',
      displayVersion: 1, version: 1, categoryId: null, categoryPath: null, gmtCreate: '2026-07-01',
    };
    const create = vi.spyOn(api, 'createSkillFromPackage').mockResolvedValue(created);
    vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    server.use(...displayHandlers());

    renderPage();
    await screen.findByText('展示名称');
    await userEvent.click(screen.getByRole('button', { name: /新增能力/ }));
    const dialog = await pageDialog(document.body, '新增能力');
    await userEvent.click(within(dialog).getByText('上传文件夹 / ZIP'));
    const input = within(dialog).getByLabelText('选择能力 ZIP');
    const first = new File(['first'], 'first.zip', { type: 'application/zip' });
    const second = new File(['second'], 'second.zip', { type: 'application/zip' });
    await userEvent.upload(input, first);
    await userEvent.upload(input, second);
    await waitFor(() => expect(within(dialog).getByLabelText('展示名称')).toHaveValue('second-skill'));

    await act(async () => { releaseFirst({ name: 'stale-skill', description: 'Stale', fileName: 'stale.zip', packageSize: 10 }); });
    expect(within(dialog).getByLabelText('展示名称')).toHaveValue('second-skill');
    expect(within(dialog).getByText('技能标识：second-skill')).toBeInTheDocument();
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));

    await waitFor(() => expect(create).toHaveBeenCalledTimes(1));
    expect((create.mock.calls[0][0] as File).name).toBe('second.zip');
    expect(create.mock.calls[0][1]).toEqual({
      type: 'SKILL',
      displayName: 'second-skill',
      displayDescription: 'Second',
    });
    expect(inspect).toHaveBeenCalledTimes(2);
  });

  it('retries only the category after a successful package creation', async () => {
    const api = await import('./api');
    vi.spyOn(api, 'inspectSkillPackage').mockResolvedValue({
      name: 'parsed-skill', description: 'Parsed desc', fileName: 'parsed-skill.zip', packageSize: 10,
    });
    const created: Skill = {
      id: 301, name: 'parsed-skill', type: 'SKILL', installSpec: '{"source":"OSS_ZIP"}', description: 'Parsed desc',
      sourceType: 'OSS_ZIP', packageFileName: 'parsed-skill.zip', displayName: '中文展示', displayDescription: '',
      displayVersion: 1, version: 1, categoryId: null, categoryPath: null, gmtCreate: '2026-07-01',
    };
    const create = vi.spyOn(api, 'createSkillFromPackage').mockResolvedValue(created);
    const tagCalls: Array<{ id: number; body: Record<string, unknown> }> = [];
    let failTag = true;
    vi.spyOn(api, 'setSkillCategory').mockImplementation(async (id, categoryId) => {
      tagCalls.push({ id, body: { categoryId } });
      if (failTag) throw new Error('分类失败');
    });
    const error = vi.spyOn(message, 'error').mockImplementation(() => (() => undefined) as ReturnType<typeof message.error>);
    const success = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    server.use(...displayHandlers());

    renderPage();
    await screen.findByText('展示名称');
    await userEvent.click(screen.getByRole('button', { name: /新增能力/ }));
    const dialog = await pageDialog(document.body, '新增能力');
    await userEvent.click(within(dialog).getByText('上传文件夹 / ZIP'));
    await userEvent.upload(within(dialog).getByLabelText('选择能力 ZIP'), new File(['a'], 'parsed-skill.zip', { type: 'application/zip' }));
    await waitFor(() => expect(within(dialog).getByLabelText('展示名称')).toHaveValue('parsed-skill'));
    const nameInput = within(dialog).getByLabelText('展示名称');
    await userEvent.clear(nameInput);
    await userEvent.type(nameInput, '中文展示');
    await userEvent.clear(within(dialog).getByLabelText('描述'));
    await selectCategory(dialog, '办公');
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));

    await waitFor(() => expect(error).toHaveBeenCalledWith('能力已保存，分类保存失败。请重试分类。'));
    expect(success).not.toHaveBeenCalled();
    expect(screen.getByRole('dialog')).toBeInTheDocument();
    expect(create).toHaveBeenCalledTimes(1);
    expect(tagCalls).toEqual([{ id: 301, body: { categoryId: 3 } }]);

    failTag = false;
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));
    await waitFor(() => expect(tagCalls).toHaveLength(2));
    expect(tagCalls[1]).toEqual({ id: 301, body: { categoryId: 3 } });
    expect(create).toHaveBeenCalledTimes(1);
    await waitFor(() => expect(success).toHaveBeenCalledWith('上传成功'));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  });

  it('retries only the category after a successful package replacement', async () => {
    const api = await import('./api');
    vi.spyOn(api, 'inspectSkillPackage').mockResolvedValue({
      name: 'parsed-v2', description: '新包描述', fileName: 'v2.zip', packageSize: 20,
    });
    const updated = { ...ALIAS_SKILL, name: 'parsed-v2', description: '新包描述', displayDescription: '新包描述', version: 5, displayVersion: 3 };
    const updatePackage = vi.spyOn(api, 'updateSkillPackage').mockResolvedValue(updated);
    const updateDisplay = vi.spyOn(api, 'updateSkillDisplay');
    const tagCalls: Array<{ id: number; body: Record<string, unknown> }> = [];
    let failTag = true;
    vi.spyOn(api, 'setSkillCategory').mockImplementation(async (id, categoryId) => {
      tagCalls.push({ id, body: { categoryId } });
      if (failTag) throw new Error('分类失败');
    });
    const error = vi.spyOn(message, 'error').mockImplementation(() => (() => undefined) as ReturnType<typeof message.error>);
    const success = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    server.use(...displayHandlers(ALIAS_SKILL));

    const dialog = await openEditDialog(ALIAS_SKILL);
    const zip = new File(['v2'], 'v2.zip', { type: 'application/zip' });
    await userEvent.upload(within(dialog).getByLabelText('选择能力 ZIP'), zip);
    await waitFor(() => expect(within(dialog).getByLabelText('描述')).toHaveValue('新包描述'));
    await selectCategory(dialog, '办公');
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));

    await waitFor(() => expect(error).toHaveBeenCalledWith('能力已保存，分类保存失败。请重试分类。'));
    expect(updatePackage).toHaveBeenCalledTimes(1);
    expect(tagCalls).toEqual([{ id: 12, body: { categoryId: 3 } }]);
    expect(screen.getByRole('dialog')).toBeInTheDocument();

    failTag = false;
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));
    await waitFor(() => expect(tagCalls).toHaveLength(2));
    expect(updatePackage).toHaveBeenCalledTimes(1);
    expect(updateDisplay).not.toHaveBeenCalled();
    await waitFor(() => expect(success).toHaveBeenCalledWith('已覆盖上传'));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  });

  it('keeps the dialog and retries only tagging when a category-only save fails', async () => {
    const api = await import('./api');
    const updateDisplay = vi.spyOn(api, 'updateSkillDisplay');
    const updatePackage = vi.spyOn(api, 'updateSkillPackage');
    const tagCalls: Array<{ id: number; body: Record<string, unknown> }> = [];
    let failTag = true;
    vi.spyOn(api, 'setSkillCategory').mockImplementation(async (id, categoryId) => {
      tagCalls.push({ id, body: { categoryId } });
      if (failTag) throw new Error('分类失败');
    });
    const error = vi.spyOn(message, 'error').mockImplementation(() => (() => undefined) as ReturnType<typeof message.error>);
    const success = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    server.use(...displayHandlers());

    const dialog = await openEditDialog();
    await selectCategory(dialog, '办公');
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));

    await waitFor(() => expect(error).toHaveBeenCalledWith('分类保存失败，请重试。'));
    expect(success).not.toHaveBeenCalled();
    expect(screen.getByRole('dialog')).toBeInTheDocument();
    expect(updateDisplay).not.toHaveBeenCalled();
    expect(updatePackage).not.toHaveBeenCalled();

    failTag = false;
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));
    await waitFor(() => expect(tagCalls).toHaveLength(2));
    expect(updateDisplay).not.toHaveBeenCalled();
    expect(updatePackage).not.toHaveBeenCalled();
    await waitFor(() => expect(success).toHaveBeenCalledWith('分类已保存'));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  });

  it('prevents duplicate submissions while the main save is pending', async () => {
    const api = await import('./api');
    let resolveDisplay!: (skill: Skill) => void;
    const pending = new Promise<Skill>((resolve) => { resolveDisplay = resolve; });
    const updateDisplay = vi.spyOn(api, 'updateSkillDisplay').mockReturnValueOnce(pending);
    vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    server.use(...displayHandlers());

    const dialog = await openEditDialog();
    const nameInput = within(dialog).getByLabelText('展示名称');
    await userEvent.clear(nameInput);
    await userEvent.type(nameInput, '新展示');
    const okButton = within(dialog).getByRole('button', { name: 'OK' });
    fireEvent.click(okButton);
    await waitFor(() => expect(updateDisplay).toHaveBeenCalledTimes(1));
    fireEvent.click(okButton);
    expect(updateDisplay).toHaveBeenCalledTimes(1);
    await act(async () => { resolveDisplay({ ...DISPLAY_SKILL, displayName: '新展示', displayVersion: 3 }); });
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(updateDisplay).toHaveBeenCalledTimes(1);
  });

  it('keeps the draft and skips tagging when the main save is rejected', async () => {
    const api = await import('./api');
    const updateDisplay = vi.spyOn(api, 'updateSkillDisplay').mockRejectedValue(new Error('无权限'));
    const tag = vi.spyOn(api, 'setSkillCategory');
    const success = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    const error = vi.spyOn(message, 'error').mockImplementation(() => undefined as never);
    server.use(...displayHandlers());

    const dialog = await openEditDialog();
    const nameInput = within(dialog).getByLabelText('展示名称');
    await userEvent.clear(nameInput);
    await userEvent.type(nameInput, '保留草稿');
    await selectCategory(dialog, '办公');
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));

    await waitFor(() => expect(error).toHaveBeenCalledWith('无权限'));
    expect(updateDisplay).toHaveBeenCalledTimes(1);
    expect(tag).not.toHaveBeenCalled();
    expect(success).not.toHaveBeenCalled();
    expect(screen.getByRole('dialog')).toBeInTheDocument();
    expect(within(dialog).getByLabelText('展示名称')).toHaveValue('保留草稿');
  });

  it('blocks creating a package when the latest inspection failed', async () => {
    const api = await import('./api');
    vi.spyOn(api, 'inspectSkillPackage').mockRejectedValue(new Error('Invalid archive'));
    const create = vi.spyOn(api, 'createSkillFromPackage');
    const error = vi.spyOn(message, 'error').mockImplementation(() => undefined as never);
    server.use(...displayHandlers());

    renderPage();
    await screen.findByText('展示名称');
    await userEvent.click(screen.getByRole('button', { name: /新增能力/ }));
    const dialog = await pageDialog(document.body, '新增能力');
    await userEvent.click(within(dialog).getByText('上传文件夹 / ZIP'));
    await userEvent.upload(within(dialog).getByLabelText('选择能力 ZIP'), new File(['bad'], 'bad.zip', { type: 'application/zip' }));
    await within(dialog).findByText('Invalid archive');
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));
    await waitFor(() => expect(error).toHaveBeenCalledWith('请先选择并完成解析文件夹或 ZIP'));
    expect(create).not.toHaveBeenCalled();
  });

  it('renders display values with the technical identifier and falls back for legacy rows', async () => {
    const cleared: Skill = { ...DISPLAY_SKILL, displayDescription: '' };
    const legacy: Skill = {
      id: 2, name: 'legacy-skill', type: 'SKILL', installSpec: 'built-in', description: '旧描述',
      version: 1, gmtCreate: '2026-07-01',
    };
    server.use(
      http.get('/api/categories', () => ok(CATEGORIES)),
      http.get('/api/executors', () => ok([])),
      http.get('/api/skills', () => ok({ list: [cleared, legacy], total: 2, pageNum: 1, pageSize: 20 })),
      http.get('/api/skills/11/package/files', () => ok({ files: PACKAGE_FILES, format: 'zip' })),
    );
    renderPage();

    const displayRow = (await screen.findByText('展示名称')).closest('tr') as HTMLElement;
    expect(within(displayRow).getByText('real-skill')).toBeInTheDocument();
    expect(within(displayRow).getByText('—')).toBeInTheDocument();
    const legacyRow = screen.getByText('legacy-skill').closest('tr') as HTMLElement;
    expect(within(legacyRow).getByText('旧描述')).toBeInTheDocument();

    await userEvent.click(within(displayRow).getByRole('button', { name: /详情/ }));
    const dialog = await pageDialog(document.body, '能力详情');
    expect(dialog).toHaveTextContent('展示名称');
    expect(dialog).toHaveTextContent('技能标识：real-skill');
    expect(dialog).toHaveTextContent('暂无描述');
    const closeButtons = within(dialog).getAllByRole('button', { name: /关\s*闭/ });
    await userEvent.click(closeButtons[closeButtons.length - 1]);
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());

    await userEvent.click(within(legacyRow).getByRole('button', { name: /详情/ }));
    const legacyDialog = await pageDialog(document.body, '能力详情');
    expect(legacyDialog).toHaveTextContent('legacy-skill');
    expect(legacyDialog).toHaveTextContent('旧描述');
    expect(legacyDialog).not.toHaveTextContent('技能标识：');
  });

  it('keeps labels and drafts across language switches in the package editor', async () => {
    const api = await import('./api');
    vi.spyOn(api, 'inspectSkillPackage').mockResolvedValue({
      name: 'parsed-v2', description: '新包描述', fileName: 'v2.zip', packageSize: 20,
    });
    server.use(...displayHandlers());
    const dialog = await openEditDialog();
    expect(within(dialog).getByLabelText('展示名称')).toBeInTheDocument();
    expect(within(dialog).getByText('技能标识：real-skill')).toBeInTheDocument();
    expect(within(dialog).getByText('当前包：custom-skill.zip')).toBeInTheDocument();
    const nameInput = within(dialog).getByLabelText('展示名称');
    await userEvent.clear(nameInput);
    await userEvent.type(nameInput, 'Draft 草稿');
    await userEvent.upload(within(dialog).getByLabelText('选择能力 ZIP'), new File(['v2'], 'v2.zip', { type: 'application/zip' }));
    await waitFor(() => expect(within(dialog).getByRole('button', { name: '继续使用当前包' })).toBeInTheDocument());

    await act(async () => { await i18n.changeLanguage('en-US'); });
    try {
      expect(within(dialog).getByLabelText('Display name')).toBe(nameInput);
      expect(nameInput).toHaveValue('Draft 草稿');
      expect(within(dialog).getByText('Skill identifier: parsed-v2')).toBeInTheDocument();
      expect(within(dialog).getByText('Current package: custom-skill.zip')).toBeInTheDocument();
      expect(within(dialog).getByRole('button', { name: 'Keep current package' })).toBeInTheDocument();
      expect(within(dialog).getByLabelText('Description')).toBeInTheDocument();
    } finally {
      await act(async () => { await i18n.changeLanguage('zh-CN'); });
    }
    expect(within(dialog).getByLabelText('展示名称')).toBe(nameInput);
    expect(nameInput).toHaveValue('Draft 草稿');
  });
});

describe('SkillListPage non-SKILL package modes stay unchanged', () => {
  afterEach(cleanupSkillPage);

  beforeEach(() => {
    restoreAfterCompletion = () => {
      vi.restoreAllMocks();
      useAuthStore.getState().clear();
      window.localStorage.clear();
    };
    useAuthStore.setState({
      accessLevel: 'ADMIN',
      user: { id: 7, username: 'alice', nickname: 'Alice', email: 'alice@example.com' },
      currentWorkspace: { id: 10002, name: '验证项目', description: '' },
    });
  });

  it('switching a manual skill to package upload still requires a valid package', async () => {
    const api = await import('./api');
    const updatePackage = vi.spyOn(api, 'updateSkillPackage');
    const error = vi.spyOn(message, 'error').mockImplementation(() => undefined as never);
    server.use(
      http.get('/api/categories', () => ok(CATEGORIES)),
      http.get('/api/executors', () => ok([])),
      http.get('/api/skills', () => ok({ list: [CATEGORIZED_SKILL], total: 1, pageNum: 1, pageSize: 20 })),
    );

    renderPage();
    await screen.findByText('Vue 指南');
    await userEvent.click(screen.getByRole('button', { name: /编辑/ }));
    const dialog = await pageDialog(document.body, '编辑能力');
    await userEvent.click(within(dialog).getByText('上传文件夹 / ZIP'));
    await waitFor(() => expect(within(dialog).getByLabelText('展示名称')).toHaveValue('Vue 指南'));
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));

    await waitFor(() => expect(error).toHaveBeenCalledWith('请先选择并完成解析文件夹或 ZIP'));
    expect(updatePackage).not.toHaveBeenCalled();
    expect(screen.getByRole('dialog')).toBeInTheDocument();
  });

  it('replaces an uploaded plugin package with its own metadata and no display fields', async () => {
    const api = await import('./api');
    const pluginSkill: Skill = {
      id: 21, name: 'team-tools', type: 'PLUGIN', installSpec: '{"source":"OSS_ZIP","providers":["claude"]}',
      description: '插件描述', sourceType: 'OSS_ZIP', packageOssRef: 'oss/plugin.zip', packageFileName: 'plugin.zip',
      packageSize: 10, version: 2, gmtCreate: '2026-07-01',
    };
    const updated = { ...pluginSkill, version: 3, packageFileName: 'plugin-v2.zip' };
    const updatePackage = vi.spyOn(api, 'updateSkillPackage').mockResolvedValue(updated);
    const inspect = vi.spyOn(api, 'inspectSkillPackage');
    vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    server.use(
      http.get('/api/categories', () => ok(CATEGORIES)),
      http.get('/api/executors', () => ok([])),
      http.get('/api/skills', () => ok({ list: [pluginSkill], total: 1, pageNum: 1, pageSize: 20 })),
    );

    renderPage();
    await screen.findByText('team-tools');
    await userEvent.click(screen.getByRole('button', { name: /编辑/ }));
    const dialog = await pageDialog(document.body, '编辑能力');
    expect(within(dialog).queryByLabelText('展示名称')).not.toBeInTheDocument();
    const zip = new File(['plugin-v2'], 'plugin-v2.zip', { type: 'application/zip' });
    await userEvent.upload(within(dialog).getByLabelText('选择能力 ZIP'), zip);
    await waitFor(() => expect(within(dialog).getByText('已选择 plugin-v2.zip')).toBeInTheDocument());
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));

    await waitFor(() => expect(updatePackage).toHaveBeenCalledWith(21, zip, {
      type: 'PLUGIN',
      name: 'team-tools',
      description: '插件描述',
      providers: ['claude'],
    }));
    expect(inspect).not.toHaveBeenCalled();
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  });

  it('creates a hook package without display fields', async () => {
    const api = await import('./api');
    const created: Skill = {
      id: 22, name: 'before-step', type: 'HOOK', installSpec: '{"source":"OSS_ZIP"}',
      description: 'Hook 说明', sourceType: 'OSS_ZIP', packageOssRef: 'oss/hook.zip', packageFileName: 'hook.zip',
      packageSize: 10, version: 1, gmtCreate: '2026-07-01',
    };
    const create = vi.spyOn(api, 'createSkillFromPackage').mockResolvedValue(created);
    const inspect = vi.spyOn(api, 'inspectSkillPackage');
    vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    server.use(
      http.get('/api/categories', () => ok(CATEGORIES)),
      http.get('/api/executors', () => ok([])),
      http.get('/api/skills', () => ok({ list: [], total: 0, pageNum: 1, pageSize: 20 })),
    );

    renderPage();
    await screen.findByRole('button', { name: /新增能力/ });
    await userEvent.click(screen.getByRole('button', { name: /新增能力/ }));
    const dialog = await pageDialog(document.body, '新增能力');
    const selectors = dialog.querySelectorAll('.ant-select-selector');
    await pickSelectOption(selectors[0] as HTMLElement, 'Runtime Hook');
    await userEvent.type(within(dialog).getByLabelText('名称'), 'before-step');
    const zip = new File(['hook'], 'hook.zip', { type: 'application/zip' });
    await userEvent.upload(within(dialog).getByLabelText('选择能力 ZIP'), zip);
    await waitFor(() => expect(within(dialog).getByText('已选择 hook.zip')).toBeInTheDocument());
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));

    await waitFor(() => expect(create).toHaveBeenCalledWith(zip, {
      type: 'HOOK',
      name: 'before-step',
      description: undefined,
      providers: undefined,
    }));
    expect(inspect).not.toHaveBeenCalled();
  });
});

describe('SkillListPage rework fixes (CR-1 and review suggestions)', () => {
  afterEach(cleanupSkillPage);

  beforeEach(() => {
    restoreAfterCompletion = () => {
      vi.restoreAllMocks();
      useAuthStore.getState().clear();
      window.localStorage.clear();
    };
    useAuthStore.setState({
      accessLevel: 'ADMIN',
      user: { id: 7, username: 'alice', nickname: 'Alice', email: 'alice@example.com' },
      currentWorkspace: { id: 10002, name: '验证项目', description: '' },
    });
  });

  const DISPLAY_SKILL: Skill = {
    ...PACKAGE_SKILL,
    id: 11,
    name: 'real-skill',
    description: '包解析描述',
    displayName: '展示名称',
    displayDescription: '自定义描述',
    displayVersion: 2,
    version: 4,
    categoryId: 1,
    categoryPath: '编码',
  };

  function handlers(skill: Skill) {
    return [
      http.get('/api/categories', () => ok(CATEGORIES)),
      http.get('/api/executors', () => ok([])),
      http.get('/api/skills', () => ok({ list: [skill], total: 1, pageNum: 1, pageSize: 20 })),
    ];
  }

  async function openEditOf(skill: Skill, label: string = skillDisplayLabel(skill)) {
    renderPage();
    await screen.findByText(label);
    const row = screen.getByText(label).closest('tr') as HTMLElement;
    await userEvent.click(within(row).getByRole('button', { name: /编辑/ }));
    return pageDialog(document.body, '编辑能力');
  }

  function skillDisplayLabel(skill: Skill) {
    return skill.displayName ?? skill.name;
  }

  async function pickCategory(dialog: HTMLElement, label: string) {
    const selectors = dialog.querySelectorAll('.ant-select-selector');
    await pickSelectOption(selectors[selectors.length - 1] as HTMLElement, label);
  }

  it('converts a manual SKILL to an uploaded package via versioned PUT instead of creating a new skill', async () => {
    const api = await import('./api');
    const manual = { ...CATEGORIZED_SKILL };
    const inspect = vi.spyOn(api, 'inspectSkillPackage').mockResolvedValue({
      name: 'converted-skill', description: '转换描述', fileName: 'converted.zip', packageSize: 12,
    });
    const converted: Skill = {
      id: 101, name: 'converted-skill', type: 'SKILL', installSpec: '{"source":"OSS_ZIP"}', description: '转换描述',
      displayName: '转换展示', displayDescription: '', displayVersion: 1, sourceType: 'OSS_ZIP',
      packageFileName: 'converted.zip', packageSize: 12, version: 2, categoryId: 2, categoryPath: '编码 → 前端',
      gmtCreate: '2026-07-01',
    };
    const updatePackage = vi.spyOn(api, 'updateSkillPackage').mockResolvedValue(converted);
    const createPackage = vi.spyOn(api, 'createSkillFromPackage');
    const tagCalls: Array<{ id: number; body: Record<string, unknown> }> = [];
    vi.spyOn(api, 'setSkillCategory').mockImplementation(async (id, categoryId) => {
      tagCalls.push({ id, body: { categoryId } });
    });
    const success = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    server.use(...handlers(manual));

    const dialog = await openEditOf(manual, 'Vue 指南');
    await userEvent.click(within(dialog).getByText('上传文件夹 / ZIP'));
    const zip = new File(['converted'], 'converted.zip', { type: 'application/zip' });
    await userEvent.upload(within(dialog).getByLabelText('选择能力 ZIP'), zip);
    await waitFor(() => expect(within(dialog).getByLabelText('展示名称')).toHaveValue('converted-skill'));
    await userEvent.clear(within(dialog).getByLabelText('展示名称'));
    await userEvent.type(within(dialog).getByLabelText('展示名称'), '转换展示');
    await userEvent.clear(within(dialog).getByLabelText('描述'));
    await pickCategory(dialog, '办公');
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));

    await waitFor(() => expect(updatePackage).toHaveBeenCalledWith(101, zip, {
      type: 'SKILL',
      displayName: '转换展示',
      displayDescription: '',
      version: 1,
      displayVersion: 0,
    }));
    expect(createPackage).not.toHaveBeenCalled();
    expect(inspect).toHaveBeenCalledTimes(1);
    await waitFor(() => expect(tagCalls).toEqual([{ id: 101, body: { categoryId: 3 } }]));
    expect(success).toHaveBeenCalledWith('已覆盖上传');
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  });

  it('keeps the category chosen after package selection when restoring the current package', async () => {
    const api = await import('./api');
    vi.spyOn(api, 'inspectSkillPackage').mockResolvedValue({
      name: 'new-package', description: '新包描述', fileName: 'new.zip', packageSize: 10,
    });
    const updatePackage = vi.spyOn(api, 'updateSkillPackage');
    const updateDisplay = vi.spyOn(api, 'updateSkillDisplay');
    const tagCalls: Array<{ id: number; body: Record<string, unknown> }> = [];
    vi.spyOn(api, 'setSkillCategory').mockImplementation(async (id, categoryId) => {
      tagCalls.push({ id, body: { categoryId } });
    });
    vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    server.use(...handlers(DISPLAY_SKILL));

    const dialog = await openEditOf(DISPLAY_SKILL);
    await userEvent.upload(within(dialog).getByLabelText('选择能力 ZIP'), new File(['n'], 'new.zip', { type: 'application/zip' }));
    await waitFor(() => expect(within(dialog).getByText('已选择 new.zip')).toBeInTheDocument());
    await pickCategory(dialog, '办公');
    await userEvent.click(within(dialog).getByRole('button', { name: '继续使用当前包' }));

    await waitFor(() => expect(within(dialog).getByLabelText('展示名称')).toHaveValue('展示名称'));
    const selections = dialog.querySelectorAll('.ant-select-selection-item');
    expect(selections[selections.length - 1]?.textContent).toBe('办公');
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));

    await waitFor(() => expect(tagCalls).toEqual([{ id: 11, body: { categoryId: 3 } }]));
    expect(updateDisplay).not.toHaveBeenCalled();
    expect(updatePackage).not.toHaveBeenCalled();
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  });

  it('allows category-only save even when the display draft is empty, and still rejects invalid display when saving display', async () => {
    const api = await import('./api');
    const updateDisplay = vi.spyOn(api, 'updateSkillDisplay');
    const updatePackage = vi.spyOn(api, 'updateSkillPackage');
    const tagCalls: Array<{ id: number; body: Record<string, unknown> }> = [];
    vi.spyOn(api, 'setSkillCategory').mockImplementation(async (id, categoryId) => {
      tagCalls.push({ id, body: { categoryId } });
    });
    const success = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    server.use(...handlers(DISPLAY_SKILL));

    const dialog = await openEditOf(DISPLAY_SKILL);
    const nameInput = within(dialog).getByLabelText('展示名称');
    await userEvent.clear(nameInput);
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));
    await within(dialog).findByText('请输入展示名称');
    expect(updateDisplay).not.toHaveBeenCalled();
    expect(tagCalls).toEqual([]);

    await pickCategory(dialog, '办公');
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));
    await waitFor(() => expect(tagCalls).toEqual([{ id: 11, body: { categoryId: 3 } }]));
    expect(updateDisplay).not.toHaveBeenCalled();
    expect(updatePackage).not.toHaveBeenCalled();
    expect(success).toHaveBeenCalledWith('分类已保存');
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  });

  it('validates display length by unicode code point to match the backend', async () => {
    const api = await import('./api');
    const name128 = '😀'.repeat(128);
    const desc2048 = '😀'.repeat(2048);
    const updateDisplay = vi.spyOn(api, 'updateSkillDisplay').mockResolvedValue({
      ...DISPLAY_SKILL, displayName: name128, displayDescription: desc2048, displayVersion: 3,
    });
    const tag = vi.spyOn(api, 'setSkillCategory');
    vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    server.use(...handlers(DISPLAY_SKILL));

    const dialog = await openEditOf(DISPLAY_SKILL);
    const nameInput = within(dialog).getByLabelText('展示名称');
    const descriptionInput = within(dialog).getByLabelText('描述');
    fireEvent.change(nameInput, { target: { value: '😀'.repeat(129) } });
    fireEvent.change(descriptionInput, { target: { value: '字'.repeat(2049) } });
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));
    await within(dialog).findByText('展示名称不能超过 128 个字符');
    expect(updateDisplay).not.toHaveBeenCalled();

    fireEvent.change(nameInput, { target: { value: name128 } });
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));
    await within(dialog).findByText('描述不能超过 2048 个字符');
    expect(updateDisplay).not.toHaveBeenCalled();

    fireEvent.change(descriptionInput, { target: { value: desc2048 } });
    await userEvent.click(within(dialog).getByRole('button', { name: 'OK' }));
    await waitFor(() => expect(updateDisplay).toHaveBeenCalledWith(11, {
      version: 4,
      displayVersion: 2,
      displayName: name128,
      displayDescription: desc2048,
    }));
    expect(tag).not.toHaveBeenCalled();
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  });
});

describe('SkillListPage QA-F1 theme, viewport and long text coverage', () => {
  afterEach(cleanupSkillPage);

  const DISPLAY_SKILL: Skill = {
    ...PACKAGE_SKILL,
    id: 11,
    name: 'real-skill',
    description: '包解析描述',
    displayName: '展示名称',
    displayDescription: '自定义描述',
    displayVersion: 2,
    version: 4,
    categoryId: 1,
    categoryPath: '编码',
  };

  function handlers(skill: Skill = DISPLAY_SKILL, withPackageFiles = false) {
    return [
      http.get('/api/categories', () => ok(CATEGORIES)),
      http.get('/api/executors', () => ok([])),
      http.get('/api/skills', () => ok({ list: [skill], total: 1, pageNum: 1, pageSize: 20 })),
      ...(withPackageFiles
        ? [http.get('/api/skills/11/package/files', () => ok({ files: PACKAGE_FILES, format: 'zip' }))]
        : []),
    ];
  }

  function renderWithProviders() {
    useAuthStore.setState({
      accessLevel: 'ADMIN',
      user: { id: 7, username: 'alice', nickname: 'Alice', email: 'alice@example.com' },
      currentWorkspace: { id: 10002, name: '验证项目', description: '' },
    });
    const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    clients.push(queryClient);
    return render(
      <LocaleProvider>
        <AppearanceProvider accent="#0064c8">
          <DisplayModeProvider>
            <QueryClientProvider client={queryClient}>
              <MemoryRouter initialEntries={['/skills']}>
                <AppearanceSwitch />
                <SkillListPage />
              </MemoryRouter>
            </QueryClientProvider>
          </DisplayModeProvider>
        </AppearanceProvider>
      </LocaleProvider>,
    );
  }

  async function pickCategory(dialog: HTMLElement, label: string) {
    const selectors = dialog.querySelectorAll('.ant-select-selector');
    await pickSelectOption(selectors[selectors.length - 1] as HTMLElement, label);
  }

  function selectedCategory(dialog: HTMLElement): string {
    const selections = dialog.querySelectorAll('.ant-select-selection-item');
    return selections[selections.length - 1]?.textContent ?? '';
  }

  async function openEditorFor(label: string) {
    await screen.findByText(label);
    const row = screen.getByText(label).closest('tr') as HTMLElement;
    await userEvent.click(within(row).getByRole('button', { name: /编辑/ }));
    return pageDialog(document.body, '编辑能力');
  }

  beforeEach(async () => {
    await act(async () => { await i18n.changeLanguage('zh-CN'); });
    window.localStorage.clear();
    window.localStorage.setItem('aw.locale', 'zh-CN');
    delete document.documentElement.dataset.appearance;
    delete document.documentElement.dataset.uiLayout;
    delete document.documentElement.dataset.uiKeyboard;
    delete document.documentElement.dataset.fontScale;
    restoreAfterCompletion = async () => {
      vi.restoreAllMocks();
      useAuthStore.getState().clear();
      window.localStorage.clear();
      delete document.documentElement.dataset.appearance;
      delete document.documentElement.dataset.uiLayout;
      delete document.documentElement.dataset.uiKeyboard;
      delete document.documentElement.dataset.fontScale;
      await i18n.changeLanguage('zh-CN');
    };
    useAuthStore.setState({
      accessLevel: 'ADMIN',
      user: { id: 7, username: 'alice', nickname: 'Alice', email: 'alice@example.com' },
      currentWorkspace: { id: 10002, name: '验证项目', description: '' },
    });
  });

  it('keeps display and category drafts across light/dark theme switches and submits the full values', async () => {
    const api = await import('./api');
    const updateDisplay = vi.spyOn(api, 'updateSkillDisplay').mockResolvedValue({
      ...DISPLAY_SKILL,
      displayName: '主题草稿名称',
      displayDescription: '主题草稿描述',
      displayVersion: 3,
    });
    const tagCalls: Array<{ id: number; body: Record<string, unknown> }> = [];
    vi.spyOn(api, 'setSkillCategory').mockImplementation(async (id, categoryId) => {
      tagCalls.push({ id, body: { categoryId } });
    });
    vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    vi.spyOn(message, 'info').mockImplementation(() => undefined as never);
    server.use(...handlers());

    renderWithProviders();
    const dialog = await openEditorFor('展示名称');
    const nameInput = within(dialog).getByLabelText('展示名称');
    const descriptionInput = within(dialog).getByLabelText('描述');
    fireEvent.change(nameInput, { target: { value: '主题草稿名称' } });
    fireEvent.change(descriptionInput, { target: { value: '主题草稿描述' } });
    await pickCategory(dialog, '办公');

    expect(document.documentElement.dataset.appearance).toBe('light');
    fireEvent.click(screen.getByRole('button', { name: '切换外观' }));
    fireEvent.click(await screen.findByText('深色'));
    await waitFor(() => expect(document.documentElement.dataset.appearance).toBe('dark'));
    expect(window.localStorage.getItem(APPEARANCE_KEY)).toBe('dark');
    const darkDialog = await pageDialog(document.body, '编辑能力');
    expect(within(darkDialog).getByLabelText('展示名称')).toBe(nameInput);
    expect(nameInput).toHaveValue('主题草稿名称');
    expect(descriptionInput).toHaveValue('主题草稿描述');
    expect(selectedCategory(darkDialog)).toBe('办公');

    fireEvent.click(screen.getByText('浅色'));
    await waitFor(() => expect(document.documentElement.dataset.appearance).toBe('light'));
    expect(window.localStorage.getItem(APPEARANCE_KEY)).toBe('light');
    const lightDialog = await pageDialog(document.body, '编辑能力');
    expect(nameInput).toHaveValue('主题草稿名称');
    expect(descriptionInput).toHaveValue('主题草稿描述');
    expect(selectedCategory(lightDialog)).toBe('办公');

    await userEvent.click(within(lightDialog).getByRole('button', { name: /确\s*定|^OK$/ }));
    await waitFor(() => expect(updateDisplay).toHaveBeenCalledWith(11, {
      version: 4,
      displayVersion: 2,
      displayName: '主题草稿名称',
      displayDescription: '主题草稿描述',
    }));
    await waitFor(() => expect(tagCalls).toEqual([{ id: 11, body: { categoryId: 3 } }]));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  }, 30_000);

  it('keeps display and category drafts across layout and 320/390 viewport switches and submits them', async () => {
    const api = await import('./api');
    const updateDisplay = vi.spyOn(api, 'updateSkillDisplay').mockResolvedValue({
      ...DISPLAY_SKILL,
      displayName: '布局草稿名称',
      displayDescription: '布局草稿描述',
      displayVersion: 3,
    });
    const tagCalls: Array<{ id: number; body: Record<string, unknown> }> = [];
    vi.spyOn(api, 'setSkillCategory').mockImplementation(async (id, categoryId) => {
      tagCalls.push({ id, body: { categoryId } });
    });
    vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    vi.spyOn(navigator, 'userAgent', 'get')
      .mockReturnValue('Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) Mobile');
    const layoutKey = displayModeStorageKey(7);
    window.localStorage.setItem(layoutKey, 'desktop');
    const originalWidth = Object.getOwnPropertyDescriptor(window, 'innerWidth');
    Object.defineProperty(window, 'innerWidth', { configurable: true, value: 1280 });
    try {
      server.use(...handlers());
      renderWithProviders();
      const dialog = await openEditorFor('展示名称');
      expect(document.documentElement.dataset.uiLayout).toBe('desktop');
      const nameInput = within(dialog).getByLabelText('展示名称');
      const descriptionInput = within(dialog).getByLabelText('描述');
      fireEvent.change(nameInput, { target: { value: '布局草稿名称' } });
      fireEvent.change(descriptionInput, { target: { value: '布局草稿描述' } });
      await pickCategory(dialog, '办公');

      act(() => {
        window.localStorage.setItem(layoutKey, 'mobile');
        window.dispatchEvent(new StorageEvent('storage', { key: layoutKey, newValue: 'mobile' }));
      });
      await waitFor(() => expect(document.documentElement.dataset.uiLayout).toBe('mobile'));
      const mobileDialog = await pageDialog(document.body, '编辑能力');
      expect(within(mobileDialog).getByLabelText('展示名称')).toHaveValue('布局草稿名称');
      expect(within(mobileDialog).getByLabelText('描述')).toHaveValue('布局草稿描述');
      expect(selectedCategory(mobileDialog)).toBe('办公');

      Object.defineProperty(window, 'innerWidth', { configurable: true, value: 390 });
      act(() => { window.dispatchEvent(new Event('resize')); });
      expect(within(mobileDialog).getByLabelText('展示名称')).toHaveValue('布局草稿名称');
      expect(within(mobileDialog).getByLabelText('描述')).toHaveValue('布局草稿描述');
      expect(selectedCategory(mobileDialog)).toBe('办公');

      Object.defineProperty(window, 'innerWidth', { configurable: true, value: 320 });
      act(() => { window.dispatchEvent(new Event('resize')); });
      expect(within(mobileDialog).getByLabelText('展示名称')).toHaveValue('布局草稿名称');
      expect(within(mobileDialog).getByLabelText('描述')).toHaveValue('布局草稿描述');
      expect(selectedCategory(mobileDialog)).toBe('办公');

      act(() => {
        window.localStorage.setItem(layoutKey, 'desktop');
        window.dispatchEvent(new StorageEvent('storage', { key: layoutKey, newValue: 'desktop' }));
      });
      await waitFor(() => expect(document.documentElement.dataset.uiLayout).toBe('desktop'));
      const desktopDialog = await pageDialog(document.body, '编辑能力');
      expect(within(desktopDialog).getByLabelText('展示名称')).toHaveValue('布局草稿名称');
      expect(within(desktopDialog).getByLabelText('描述')).toHaveValue('布局草稿描述');
      expect(selectedCategory(desktopDialog)).toBe('办公');

      await userEvent.click(within(desktopDialog).getByRole('button', { name: /确\s*定|^OK$/ }));
      await waitFor(() => expect(updateDisplay).toHaveBeenCalledWith(11, {
        version: 4,
        displayVersion: 2,
        displayName: '布局草稿名称',
        displayDescription: '布局草稿描述',
      }));
      await waitFor(() => expect(tagCalls).toEqual([{ id: 11, body: { categoryId: 3 } }]));
      await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    } finally {
      if (originalWidth) Object.defineProperty(window, 'innerWidth', originalWidth);
      else delete (window as unknown as { innerWidth?: number }).innerWidth;
    }
  }, 30_000);

  it('renders and submits long display name, description and technical identifier without truncation', async () => {
    const api = await import('./api');
    const longTech = 'technical-skill-identifier-' + 'segment-'.repeat(10) + 'end';
    const longName = '超长展示名称'.repeat(16) + '终';
    const longDescription = '这是一段很长的展示描述，用于验证列表、详情与编辑框完整保留且不被截断。'.repeat(35);
    const longSkill: Skill = {
      ...DISPLAY_SKILL,
      id: 11,
      name: longTech,
      displayName: longName,
      displayDescription: longDescription,
      packageFileName: `${longTech}.zip`,
    };
    const editedName = `${longName}·改`;
    const updateDisplay = vi.spyOn(api, 'updateSkillDisplay').mockResolvedValue({
      ...longSkill, displayName: editedName, displayVersion: 3,
    });
    vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    server.use(...handlers(longSkill, true));

    renderPage();
    const nameNode = await screen.findByText(longName);
    expect(nameNode.textContent).toBe(longName);
    expect(nameNode.closest('[data-aw-ellipsis]')).not.toBeNull();
    const row = nameNode.closest('tr') as HTMLElement;
    const techNode = within(row).getByText(longTech);
    expect(techNode).toHaveAttribute('title', longTech);
    expect(techNode.textContent).toBe(longTech);
    const descriptionNode = within(row).getByText(longDescription);
    expect(descriptionNode.textContent).toBe(longDescription);

    await userEvent.click(within(row).getByRole('button', { name: /详情/ }));
    const detail = await pageDialog(document.body, '能力详情');
    expect(detail).toHaveTextContent(longName);
    expect(detail).toHaveTextContent(`技能标识：${longTech}`);
    expect(detail).toHaveTextContent(longDescription);
    const closeButtons = within(detail).getAllByRole('button', { name: /关\s*闭/ });
    await userEvent.click(closeButtons[closeButtons.length - 1]);
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());

    await userEvent.click(within(row).getByRole('button', { name: /编辑/ }));
    const editor = await pageDialog(document.body, '编辑能力');
    expect(within(editor).getByLabelText('展示名称')).toHaveValue(longName);
    expect(within(editor).getByLabelText('描述')).toHaveValue(longDescription);
    expect(within(editor).getByText(`技能标识：${longTech}`)).toBeInTheDocument();
    fireEvent.change(within(editor).getByLabelText('展示名称'), { target: { value: editedName } });
    await userEvent.click(within(editor).getByRole('button', { name: /确\s*定|^OK$/ }));

    await waitFor(() => expect(updateDisplay).toHaveBeenCalledWith(11, {
      version: 4,
      displayVersion: 2,
      displayName: editedName,
      displayDescription: longDescription,
    }));
    const payload = vi.mocked(updateDisplay).mock.calls[0][1];
    expect(payload.displayName.length).toBe(editedName.length);
    expect(payload.displayDescription).toBe(longDescription);
    expect(payload.displayDescription.length).toBe(longDescription.length);
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  });
});
