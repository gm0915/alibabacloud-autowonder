import { beforeEach, describe, it, expect, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { message } from 'antd';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { AgentRuntimePanel } from '@/features/runtime/AgentRuntimePanel';
import { AgentCreatePage } from './AgentCreatePage';
import { AgentCreateBindings } from './AgentCreateBindings';
import { useAuthStore } from '@/shared/auth/store';

function ok(data: unknown) {
  return HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data });
}

function sdlcOption(id: number, name: string, status = 'ENABLED') {
  return { id, name, description: '', workType: null, status, isDefault: 0, entryStepId: null, version: 1, gmtCreate: '2026-07-01', steps: [] };
}

function createdAgent(id: number) {
  return ok({ id, name: 'Beta', avatarUrl: null, status: 'DRAFT', onlineVersionId: null, editingVersionId: 20, latestVersionNo: 1, version: 0, gmtCreate: '2026-07-01' });
}

function repoOption(id: number, name: string) {
  return { id, name, url: `git@example.com:${name}.git`, defaultBranch: 'master', description: null, scanStatus: null, version: 1, gmtCreate: '2026-07-01' };
}

function skillOption(id: number, name: string, type = 'SKILL', version = 1) {
  return { id, name, type, installSpec: '', description: '', version, gmtCreate: '2026-07-01' };
}

function environmentVariableOption(id: number, name: string, description: string | null = null) {
  return { id, name, value: '**', description, gmtCreate: '2026-07-01', gmtModified: '2026-07-01', version: 1 };
}

function skillPage(items: unknown[]) {
  return { list: items, total: items.length, pageNum: 1, pageSize: 100 };
}

function dialog() {
  return screen.getByRole('dialog');
}

function clickDialogOk() {
  const footer = dialog().querySelector('.ant-modal-footer');
  fireEvent.click(footer!.querySelector('.ant-btn-primary') as Element);
}

function visibleOption(label: string): HTMLElement | null {
  const options = Array.from(document.querySelectorAll<HTMLElement>(
    '.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option',
  ));
  const matches = options.filter(node => node.getAttribute('title') === label);
  return matches.length > 0 ? matches[matches.length - 1] : null;
}

async function clickOption(label: string) {
  await waitFor(() => expect(visibleOption(label)).not.toBeNull());
  fireEvent.click(visibleOption(label) as HTMLElement);
}

async function addTag(scope: HTMLElement, label: string, value: string) {
  const input = within(scope).getByRole('combobox', { name: label });
  fireEvent.change(input, { target: { value } });
  fireEvent.keyDown(input, { key: 'Enter', keyCode: 13, which: 13 });
}

function renderPage(withRuntimeRetry = false) {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return { queryClient, ...render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter initialEntries={['/agents/new']}>
        <Routes>
          <Route path="/agents/new" element={<AgentCreatePage />} />
          <Route path="/agents/:id" element={<><div>Agent Detail</div>{withRuntimeRetry && <AgentRuntimePanel agentId={2} />}</>} />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  ) };
}

describe('AgentCreatePage', () => {
  beforeEach(() => {
    useAuthStore.getState().clear();
    useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'O', description: '' }, 'READ_WRITE');
    vi.restoreAllMocks();
    // 默认无可选项；用例需要数据时再覆盖同一个处理器。
    server.use(
      http.get('/api/sdlcs', () => ok([])),
      http.get('/api/repos', () => ok([])),
      http.get('/api/skills', () => ok(skillPage([]))),
      http.get('/api/environment-variables', () => ok([])),
    );
  });

  it('creates a digital agent without implicitly creating runtime bindings', async () => {
    useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'O', description: '' }, 'ADMIN');
    let bindingCalls = 0;
    server.use(http.post('/api/agents', () => createdAgent(2)),
      http.post('/api/runtime-instances/:id/bindings', () => { bindingCalls++; return ok({ executorId: '50' }); }));
    const user = userEvent.setup(); renderPage();
    expect(screen.queryByRole('combobox', { name: '运行时实例' })).not.toBeInTheDocument();
    await user.type(screen.getByLabelText('名称'), 'Beta');
    await user.type(screen.getByLabelText('角色名称'), '测试工程师');
    await user.clear(screen.getByLabelText('角色码')); await user.type(screen.getByLabelText('角色码'), 'QA');
    await user.click(screen.getByRole('button', { name: /创\s*建/ }));
    expect(await screen.findByText('Agent Detail')).toBeInTheDocument();
    expect(bindingCalls).toBe(0);
  });

  it('creates an agent and navigates to detail page', async () => {
    const user = userEvent.setup();

    server.use(
      http.post('/api/agents', async ({ request }) => {
        const body = await request.json() as Record<string, unknown>;
        expect(body.name).toBe('Beta');
        expect(body.roleName).toBe('测试工程师');
        expect(body.roleCode).toBe('QA');
        return HttpResponse.json({
          success: true,
          code: '0',
          message: '',
          traceId: null,
          data: {
            id: 2,
            name: 'Beta',
            avatarUrl: null,
            status: 'DRAFT',
            onlineVersionId: null,
            editingVersionId: 20,
            latestVersionNo: 1,
            version: 0,
            gmtCreate: '2026-07-01',
          },
        });
      }),
    );

    renderPage();
    await user.type(screen.getByLabelText('名称'), 'Beta');
    await user.type(screen.getByLabelText('角色名称'), '测试工程师');
    await user.clear(screen.getByLabelText('角色码'));
    await user.type(screen.getByLabelText('角色码'), 'QA');
    await user.click(screen.getByRole('button', { name: /创\s*建/ }));

    expect(await screen.findByText('Agent Detail')).toBeInTheDocument();
  });

  it('labels identity fields as SOUL.md and AGENT.md', () => {
    renderPage();

    expect(screen.getByText('SOUL.md')).toBeInTheDocument();
    expect(screen.getByText('AGENT.md')).toBeInTheDocument();
    expect(screen.queryByText('业务背景')).not.toBeInTheDocument();
    expect(screen.queryByText('工作职责')).not.toBeInTheDocument();
  });

  it('does not create from the direct route for a read-only member', async () => {
    const user = userEvent.setup();
    let createCalls = 0;
    const error = vi.spyOn(message, 'error').mockImplementation(
      () => undefined as unknown as ReturnType<typeof message.error>,
    );
    useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'O', description: '' }, 'READ_ONLY');
    server.use(
      http.post('/api/agents', () => {
        createCalls += 1;
        return HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: {} });
      }),
    );

    renderPage();
    await user.type(screen.getByLabelText('名称'), 'Beta');
    await user.type(screen.getByLabelText('角色名称'), '测试工程师');
    await user.type(screen.getByLabelText('角色码'), 'QA');
    await user.click(screen.getByRole('button', { name: /创\s*建/ }));

    expect(error).toHaveBeenCalledWith('当前为只读权限，创建数字员工需要读写权限');
    expect(createCalls).toBe(0);
    expect(screen.getByText('新建数字员工')).toBeInTheDocument();
  });

  async function fillRequiredFields(user: ReturnType<typeof userEvent.setup>) {
    await user.type(screen.getByLabelText('名称'), 'Beta');
    await user.type(screen.getByLabelText('角色名称'), '测试工程师');
    await user.clear(screen.getByLabelText('角色码'));
    await user.type(screen.getByLabelText('角色码'), 'QA');
  }

  it('binds the selected sdlc workflow to the create request', async () => {
    const user = userEvent.setup();
    let payload: Record<string, unknown> | undefined;
    server.use(
      http.get('/api/sdlcs', () => ok([sdlcOption(7, '标准需求开发流程')])),
      http.post('/api/agents', async ({ request }) => {
        payload = await request.json() as Record<string, unknown>;
        return createdAgent(2);
      }),
    );

    renderPage();
    await fillRequiredFields(user);
    await user.click(screen.getAllByLabelText('SDLC流程')[0]);
    await user.click(await screen.findByText('标准需求开发流程 (启用)'));
    await user.click(screen.getByRole('button', { name: /创\s*建/ }));

    expect(await screen.findByText('Agent Detail')).toBeInTheDocument();
    expect(payload?.sdlcId).toBe(7);
  });

  it('creates without a binding when no workflow is selected', async () => {
    const user = userEvent.setup();
    let payload: Record<string, unknown> | undefined;
    server.use(
      http.get('/api/sdlcs', () => ok([sdlcOption(7, '标准需求开发流程')])),
      http.post('/api/agents', async ({ request }) => {
        payload = await request.json() as Record<string, unknown>;
        return createdAgent(2);
      }),
    );

    renderPage();
    await fillRequiredFields(user);
    await user.click(screen.getByRole('button', { name: /创\s*建/ }));

    expect(await screen.findByText('Agent Detail')).toBeInTheDocument();
    expect(payload?.sdlcId).toBeNull();
  });

  it('sends an explicit null after clearing the selected workflow', async () => {
    const user = userEvent.setup();
    let payload: Record<string, unknown> | undefined;
    server.use(
      http.get('/api/sdlcs', () => ok([sdlcOption(7, '标准需求开发流程')])),
      http.post('/api/agents', async ({ request }) => {
        payload = await request.json() as Record<string, unknown>;
        return createdAgent(2);
      }),
    );

    renderPage();
    await fillRequiredFields(user);
    const sdlcItem = screen.getAllByLabelText('SDLC流程')[0].closest('.ant-form-item') as HTMLElement;
    await user.click(screen.getAllByLabelText('SDLC流程')[0]);
    await user.click(await screen.findByText('标准需求开发流程 (启用)'));

    const clear = sdlcItem.querySelector('.ant-select-clear');
    expect(clear).not.toBeNull();
    fireEvent.mouseDown(clear as Element);
    fireEvent.click(clear as Element);
    await waitFor(() => expect(sdlcItem.querySelector('.ant-select-selection-item')).toBeNull());
    await user.click(screen.getByRole('button', { name: /创\s*建/ }));

    expect(await screen.findByText('Agent Detail')).toBeInTheDocument();
    expect(payload?.sdlcId).toBeNull();
  });

  it('keeps creating possible when the workflow list fails and retries the load', async () => {
    const user = userEvent.setup();
    let calls = 0;
    let payload: Record<string, unknown> | undefined;
    server.use(
      http.get('/api/sdlcs', () => {
        calls += 1;
        return calls === 1
          ? HttpResponse.json({ success: false, code: '500', message: 'boom' }, { status: 500 })
          : ok([sdlcOption(9, '重试后流程')]);
      }),
      http.post('/api/agents', async ({ request }) => {
        payload = await request.json() as Record<string, unknown>;
        return createdAgent(2);
      }),
    );

    renderPage();
    expect(await screen.findByText('SDLC流程列表加载失败，可重试或暂不绑定流程直接创建。')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: /重\s*试/ }));
    await user.click(screen.getAllByLabelText('SDLC流程')[0]);
    expect(await screen.findByText('重试后流程 (启用)')).toBeInTheDocument();

    await user.keyboard('{Escape}');
    await fillRequiredFields(user);
    await user.click(screen.getByRole('button', { name: /创\s*建/ }));

    expect(await screen.findByText('Agent Detail')).toBeInTheDocument();
    expect(payload?.sdlcId).toBeNull();
  });

  it('submits once while the create request is pending', async () => {
    const user = userEvent.setup();
    let calls = 0;
    let release!: () => void;
    const pending = new Promise<void>(resolve => { release = resolve; });
    server.use(
      http.post('/api/agents', async () => {
        calls += 1;
        await pending;
        return createdAgent(2);
      }),
    );

    renderPage();
    await fillRequiredFields(user);
    const createButton = screen.getByRole('button', { name: /创\s*建/ });
    await user.click(createButton);
    await waitFor(() => expect(calls).toBe(1));
    await user.click(createButton);
    expect(calls).toBe(1);

    release();
    expect(await screen.findByText('Agent Detail')).toBeInTheDocument();
  });

  it('offers workflows past the first page of the list endpoint', async () => {
    const user = userEvent.setup();
    const firstPage = Array.from({ length: 100 }, (_, index) => sdlcOption(index + 1, `流程 ${index + 1}`));
    server.use(
      http.get('/api/sdlcs', ({ request }) => {
        const page = Number(new URL(request.url).searchParams.get('page') ?? '1');
        return ok(page === 1 ? firstPage : [sdlcOption(101, '第二页流程')]);
      }),
    );

    renderPage();
    await user.click(screen.getAllByLabelText('SDLC流程')[0]);
    await user.type(screen.getAllByLabelText('SDLC流程')[0], '第二页流程');
    expect(await screen.findByText('第二页流程 (启用)')).toBeInTheDocument();
  });

  it('reloads workflow options when the workspace changes', async () => {
    let workspaceRequests = 0;
    server.use(
      http.get('/api/sdlcs', () => {
        workspaceRequests += 1;
        return ok([sdlcOption(workspaceRequests, `流程-${workspaceRequests}`)]);
      }),
    );

    renderPage();
    await userEvent.click(screen.getAllByLabelText('SDLC流程')[0]);
    expect(await screen.findByText('流程-1 (启用)')).toBeInTheDocument();

    await act(async () => {
      useAuthStore.getState().setCurrentWorkspace({ id: 2, name: 'W2', description: '' }, 'READ_WRITE');
    });

    expect(await screen.findByText('流程-2 (启用)')).toBeInTheDocument();
    expect(screen.queryByText('流程-1 (启用)')).not.toBeInTheDocument();
  });

  it('defaults the evolution mode to ASSISTED and always submits it', async () => {
    const user = userEvent.setup();
    let payload: Record<string, unknown> | undefined;
    server.use(
      http.post('/api/agents', async ({ request }) => {
        payload = await request.json() as Record<string, unknown>;
        return createdAgent(2);
      }),
    );

    renderPage();
    expect(screen.getByText('纯手动')).toBeInTheDocument();
    expect(screen.getByText('自动记忆（推荐）')).toBeInTheDocument();
    expect(screen.getByText('自动生成候选')).toBeInTheDocument();
    expect(screen.getByRole('radio', { name: /自动记忆/ })).toBeChecked();

    await fillRequiredFields(user);
    await user.click(screen.getByRole('button', { name: /创\s*建/ }));

    expect(await screen.findByText('Agent Detail')).toBeInTheDocument();
    expect(payload?.evolutionMode).toBe('ASSISTED');
    expect(payload?.repoPerms).toEqual([]);
    expect(payload?.skillIds).toEqual([]);
    expect(payload?.environmentVariableIds).toEqual([]);
  });

  it('adds and edits repository permissions in the create payload', async () => {
    const user = userEvent.setup();
    let payload: Record<string, unknown> | undefined;
    server.use(
      http.get('/api/repos', () => ok([
        repoOption(1, 'auto-wonder'),
        repoOption(2, 'auto-wonder-client-runtime'),
      ])),
      http.post('/api/agents', async ({ request }) => {
        payload = await request.json() as Record<string, unknown>;
        return createdAgent(2);
      }),
    );

    renderPage();
    await user.click(screen.getByRole('button', { name: '添加仓库' }));
    fireEvent.mouseDown(within(dialog()).getByRole('combobox', { name: '仓库' }));
    await clickOption('auto-wonder');
    fireEvent.mouseDown(within(dialog()).getByRole('combobox', { name: '权限' }));
    await clickOption('读写');
    await addTag(dialog(), '允许提交的分支', 'main');
    await waitFor(() => expect(within(dialog()).getByText('main', {
      selector: '.ant-select-selection-item-content',
    })).toBeInTheDocument());
    clickDialogOk();
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());

    await user.click(screen.getByRole('button', { name: '添加仓库' }));
    fireEvent.mouseDown(within(dialog()).getByRole('combobox', { name: '仓库' }));
    await clickOption('auto-wonder-client-runtime');
    fireEvent.mouseDown(within(dialog()).getByRole('combobox', { name: '权限' }));
    await clickOption('只读');
    clickDialogOk();
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());

    await user.click(screen.getByRole('button', { name: '编辑 auto-wonder 分支规则' }));
    fireEvent.mouseDown(within(dialog()).getByRole('combobox', { name: '权限' }));
    await clickOption('管理');
    await addTag(dialog(), '允许提交的分支', 'develop');
    await waitFor(() => expect(within(dialog()).getByText('develop', {
      selector: '.ant-select-selection-item-content',
    })).toBeInTheDocument());
    clickDialogOk();
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());

    await fillRequiredFields(user);
    await user.click(screen.getByRole('button', { name: /创\s*建/ }));

    expect(await screen.findByText('Agent Detail')).toBeInTheDocument();
    expect(payload?.repoPerms).toEqual([
      { repoId: 1, permLevel: 'ADMIN', allowedBranchPatterns: ['main', 'develop'] },
      { repoId: 2, permLevel: 'READ', allowedBranchPatterns: [] },
    ]);
  });

  it('removes a repository permission before creation', async () => {
    const user = userEvent.setup();
    let payload: Record<string, unknown> | undefined;
    server.use(
      http.get('/api/repos', () => ok([repoOption(1, 'auto-wonder')])),
      http.post('/api/agents', async ({ request }) => {
        payload = await request.json() as Record<string, unknown>;
        return createdAgent(2);
      }),
    );

    renderPage();
    await user.click(screen.getByRole('button', { name: '添加仓库' }));
    fireEvent.mouseDown(within(dialog()).getByRole('combobox', { name: '仓库' }));
    await clickOption('auto-wonder');
    clickDialogOk();
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());

    await user.click(screen.getByRole('button', { name: '移除 auto-wonder 仓库' }));
    const confirm = document.querySelector('.ant-popconfirm-buttons .ant-btn-primary');
    expect(confirm).not.toBeNull();
    fireEvent.click(confirm as Element);
    await waitFor(() => expect(screen.queryByRole('cell', { name: 'auto-wonder' })).not.toBeInTheDocument());

    await fillRequiredFields(user);
    await user.click(screen.getByRole('button', { name: /创\s*建/ }));

    expect(await screen.findByText('Agent Detail')).toBeInTheDocument();
    expect(payload?.repoPerms).toEqual([]);
  });

  it('adds capabilities and excludes the selected ones', async () => {
    const user = userEvent.setup();
    let payload: Record<string, unknown> | undefined;
    server.use(
      http.get('/api/skills', () => ok(skillPage([
        skillOption(3, '代码评审', 'SKILL', 2),
        skillOption(4, 'AutoWonder 平台', 'MCP', 1),
      ]))),
      http.post('/api/agents', async ({ request }) => {
        payload = await request.json() as Record<string, unknown>;
        return createdAgent(2);
      }),
    );

    renderPage();
    await user.click(screen.getByRole('button', { name: '添加能力' }));
    fireEvent.mouseDown(within(dialog()).getByRole('combobox', { name: '能力' }));
    await clickOption('代码评审 (技能)');
    clickDialogOk();
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());

    expect(screen.getByRole('cell', { name: '代码评审' })).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: '添加能力' }));
    fireEvent.mouseDown(within(dialog()).getByRole('combobox', { name: '能力' }));
    await waitFor(() => expect(visibleOption('AutoWonder 平台 (MCP)')).not.toBeNull());
    expect(visibleOption('代码评审 (技能)')).toBeNull();
    fireEvent.click(within(dialog()).getByRole('button', { name: /Cancel|取\s*消/ }));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());

    await fillRequiredFields(user);
    await user.click(screen.getByRole('button', { name: /创\s*建/ }));

    expect(await screen.findByText('Agent Detail')).toBeInTheDocument();
    expect(payload?.skillIds).toEqual([3]);
  });

  it('mounts environment variables without exposing their values', async () => {
    const user = userEvent.setup();
    let payload: Record<string, unknown> | undefined;
    server.use(
      http.get('/api/environment-variables', () => ok([
        environmentVariableOption(9, 'GITLAB_TOKEN', '访问令牌'),
        environmentVariableOption(10, 'NPM_TOKEN', null),
      ])),
      http.post('/api/agents', async ({ request }) => {
        payload = await request.json() as Record<string, unknown>;
        return createdAgent(2);
      }),
    );

    renderPage();
    await user.click(screen.getByRole('button', { name: '挂载环境变量' }));
    fireEvent.mouseDown(within(dialog()).getByRole('combobox', { name: '选择环境变量' }));
    await clickOption('GITLAB_TOKEN — 访问令牌');
    await clickOption('NPM_TOKEN');
    clickDialogOk();
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());

    expect(screen.getByRole('cell', { name: 'GITLAB_TOKEN' })).toBeInTheDocument();
    expect(screen.getByRole('cell', { name: 'NPM_TOKEN' })).toBeInTheDocument();
    expect(screen.getByText('暂无说明')).toBeInTheDocument();
    expect(screen.queryByText('**')).not.toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: '挂载环境变量' }));
    expect(await screen.findByText('所有变量均已挂载')).toBeInTheDocument();
    fireEvent.click(within(dialog()).getByRole('button', { name: /Cancel|取\s*消/ }));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());

    await fillRequiredFields(user);
    await user.click(screen.getByRole('button', { name: /创\s*建/ }));

    expect(await screen.findByText('Agent Detail')).toBeInTheDocument();
    expect(payload?.environmentVariableIds).toEqual([9, 10]);
  });

  it('shows the library load failure in the mount dialog', async () => {
    const user = userEvent.setup();
    server.use(
      http.get('/api/environment-variables', () => HttpResponse.json(
        { success: false, code: '500', message: 'boom', traceId: null },
        { status: 500 },
      )),
    );

    renderPage();
    await user.click(screen.getByRole('button', { name: '挂载环境变量' }));

    expect(await screen.findByText('环境变量库加载失败')).toBeInTheDocument();
  });

  it('renders nothing when bindings cannot be managed', () => {
    const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    const { container } = render(
      <QueryClientProvider client={queryClient}>
        <AgentCreateBindings
          canManage={false}
          repoPerms={[]}
          onRepoPermsChange={vi.fn()}
          skills={[]}
          onSkillsChange={vi.fn()}
          environmentVariables={[]}
          onEnvironmentVariablesChange={vi.fn()}
        />
      </QueryClientProvider>,
    );

    expect(container.firstChild).toBeNull();
  });

  it('shows the empty library state in the mount dialog', async () => {
    const user = userEvent.setup();

    renderPage();
    await user.click(screen.getByRole('button', { name: '挂载环境变量' }));

    expect(await screen.findByText('变量库暂无可用变量')).toBeInTheDocument();
  });

  it('hides binding sections from read-only members without requesting options', async () => {
    let repoCalls = 0;
    let skillCalls = 0;
    let environmentCalls = 0;
    useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'O', description: '' }, 'READ_ONLY');
    server.use(
      http.get('/api/repos', () => {
        repoCalls += 1;
        return ok([]);
      }),
      http.get('/api/skills', () => {
        skillCalls += 1;
        return ok(skillPage([]));
      }),
      http.get('/api/environment-variables', () => {
        environmentCalls += 1;
        return ok([]);
      }),
    );

    renderPage();

    expect(screen.queryByText('仓库权限')).not.toBeInTheDocument();
    expect(screen.queryByText('能力配置')).not.toBeInTheDocument();
    expect(screen.queryByText('环境变量')).not.toBeInTheDocument();
    expect(screen.getByText('自进化模式')).toBeInTheDocument();
    expect(repoCalls).toBe(0);
    expect(skillCalls).toBe(0);
    expect(environmentCalls).toBe(0);
  });

  it('stays on the create page when the server rejects an invalid binding', async () => {
    const user = userEvent.setup();
    server.use(
      http.post('/api/agents', () => HttpResponse.json(
        { success: false, code: '20001', message: '仓库不存在', traceId: null },
        { status: 400 },
      )),
    );

    renderPage();
    await fillRequiredFields(user);
    await user.click(screen.getByRole('button', { name: /创\s*建/ }));

    await waitFor(() => expect(screen.queryByText('Agent Detail')).not.toBeInTheDocument());
    expect(screen.getByText('新建数字员工')).toBeInTheDocument();
  });
});
