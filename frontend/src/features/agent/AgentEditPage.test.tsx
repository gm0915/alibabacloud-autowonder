import { afterEach, beforeEach, describe, it, expect, vi } from 'vitest';
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { message } from 'antd';
import { server } from '@/test/mocks/server';
import { AgentEditPage } from './AgentEditPage';
import { useAuthStore } from '@/shared/auth/store';
import { DisplayModeProvider } from '@/shared/layout/DisplayModeProvider';

function renderPage(id = '1', hash = '') {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter initialEntries={[`/agents/${id}/edit${hash}`]}>
        <Routes>
          <Route path="/agents/:id/edit" element={<AgentEditPage />} />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

const agentData = {
  id: 1, name: 'Alpha', avatarUrl: null, status: 'DRAFT',
  onlineVersionId: null, editingVersionId: 10, latestVersionNo: 1,
  version: 1, gmtCreate: '2026-07-01',
};

const versionData = {
  id: 10, agentId: 1, versionNo: 1, status: 'DRAFT',
  roleName: '前端开发', roleCode: 'FE_DEV',
  businessBackground: '负责前端业务', responsibilities: '编写React代码',
  sdlcId: null, identityJson: null, reviewerId: null,
  reviewComment: null, reviewedAt: null, version: 1, gmtCreate: '2026-07-01',
};

const ok = (data: unknown) =>
  HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data });

const okPage = (list: unknown[]) =>
  HttpResponse.json({
    success: true, code: '0', message: '', traceId: null,
    data: { list, total: list.length, pageNum: 1, pageSize: 100 },
  });

function mockMemoryApis() {
  server.use(
    http.get('/api/agents/1', () => ok(agentData)),
    http.get('/api/agents/1/versions/1', () => ok(versionData)),
    http.get('/api/repos', () => okPage([])),
    http.get('/api/skills', () => okPage([])),
    http.get('/api/sdlcs', () => okPage([])),
  );
}

describe('AgentEditPage', () => {
  beforeEach(() => {
    useAuthStore.getState().clear();
    useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'O', description: '' }, 'READ_WRITE');
    mockMemoryApis();
    server.use(
      http.get('/api/environment-variables', () => ok([])),
    );
  });

  it('renders config form with version data', async () => {
    server.use(
      http.get('/api/agents/1', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: agentData })),
      http.get('/api/agents/1/versions/1', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: versionData })),
      http.get('/api/repos', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: { list: [], total: 0, pageNum: 1, pageSize: 100 } })),
      http.get('/api/skills', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: { list: [], total: 0, pageNum: 1, pageSize: 100 } })),
      http.get('/api/memories', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: { list: [], total: 0, pageNum: 1, pageSize: 100 } })),
      http.get('/api/sdlcs', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: { list: [], total: 0, pageNum: 1, pageSize: 100 } })),
    );

    renderPage();
    expect(await screen.findByText(/编辑配置/)).toBeInTheDocument();
    expect(await screen.findByDisplayValue('前端开发')).toBeInTheDocument();
    expect(screen.getByDisplayValue('FE_DEV')).toBeInTheDocument();
  });

  it('renders save and submit buttons', async () => {
    server.use(
      http.get('/api/agents/1', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: agentData })),
      http.get('/api/agents/1/versions/1', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: versionData })),
      http.get('/api/repos', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: { list: [], total: 0, pageNum: 1, pageSize: 100 } })),
      http.get('/api/skills', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: { list: [], total: 0, pageNum: 1, pageSize: 100 } })),
      http.get('/api/memories', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: { list: [], total: 0, pageNum: 1, pageSize: 100 } })),
      http.get('/api/sdlcs', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: { list: [], total: 0, pageNum: 1, pageSize: 100 } })),
    );

    renderPage();
    expect(await screen.findByRole('button', { name: /保存草稿/ })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /提交审核/ })).toBeInTheDocument();
  });

  it('renders relation sections', async () => {
    server.use(
      http.get('/api/agents/1', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: agentData })),
      http.get('/api/agents/1/versions/1', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: versionData })),
      http.get('/api/repos', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: { list: [], total: 0, pageNum: 1, pageSize: 100 } })),
      http.get('/api/skills', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: { list: [], total: 0, pageNum: 1, pageSize: 100 } })),
      http.get('/api/memories', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: { list: [], total: 0, pageNum: 1, pageSize: 100 } })),
      http.get('/api/sdlcs', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: { list: [], total: 0, pageNum: 1, pageSize: 100 } })),
    );

    renderPage();
    expect(await screen.findByText('仓库权限')).toBeInTheDocument();
    expect(screen.getByText('能力配置')).toBeInTheDocument();
    expect(screen.getByText('平台 MCP 已内置')).toBeInTheDocument();
    expect(screen.queryByText('记忆导入')).not.toBeInTheDocument();
  });

  it('prefills repo and skill relations without version-bound memory relations', async () => {
    server.use(
      http.get('/api/agents/1', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: agentData })),
      http.get('/api/agents/1/versions/1', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null,
        data: {
          ...versionData,
          repoPerms: [{ repoId: 11, permLevel: 'WRITE' }, { repoId: 11, permLevel: 'WRITE' }],
          skills: [{ skillId: 22 }, { skillId: 22 }],
          memoryRefs: [{ memoryId: 33, source: 'ORG' }, { memoryId: 33, source: 'ORG' }],
        },
      })),
      http.get('/api/repos', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: { list: [{ id: 11, name: 'web-repo' }], total: 1, pageNum: 1, pageSize: 100 } })),
      http.get('/api/skills', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: { list: [{ id: 22, name: 'Code Review', code: 'CR' }], total: 1, pageNum: 1, pageSize: 100 } })),
      http.get('/api/memories', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: { list: [{ id: 33, contentMd: 'React rules' }], total: 1, pageNum: 1, pageSize: 100 } })),
      http.get('/api/sdlcs', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: { list: [], total: 0, pageNum: 1, pageSize: 100 } })),
    );

    renderPage();
    expect(await screen.findByText('web-repo')).toBeInTheDocument();
    expect(screen.getAllByText('web-repo')).toHaveLength(1);
    expect(screen.getByText('读写')).toBeInTheDocument();
    expect(screen.getByText('Code Review')).toBeInTheDocument();
    expect(screen.getAllByText('Code Review')).toHaveLength(1);
    expect(screen.queryByText('React rules')).not.toBeInTheDocument();
  });

  it('prefers the server-resolved capability name over the locally listed skills', async () => {
    server.use(
      http.get('/api/agents/1', () => ok(agentData)),
      http.get('/api/agents/1/versions/1', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null,
        data: { ...versionData, skills: [{ skillId: 77, skillName: '服务端能力名称' }] },
      })),
      http.get('/api/repos', () => okPage([])),
      // 本地能力列表只取第一页，超出范围的已绑定能力不会出现在这里
      http.get('/api/skills', () => okPage([])),
      http.get('/api/memories', () => okPage([])),
      http.get('/api/sdlcs', () => okPage([])),
    );

    renderPage();

    expect(await screen.findByText('服务端能力名称')).toBeInTheDocument();
    expect(screen.queryByText('#77')).not.toBeInTheDocument();
  });

  it('falls back to the capability id when neither the server nor the local list has a name', async () => {
    server.use(
      http.get('/api/agents/1', () => ok(agentData)),
      http.get('/api/agents/1/versions/1', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null,
        data: { ...versionData, skills: [{ skillId: 77 }] },
      })),
      http.get('/api/repos', () => okPage([])),
      http.get('/api/skills', () => okPage([])),
      http.get('/api/memories', () => okPage([])),
      http.get('/api/sdlcs', () => okPage([])),
    );

    renderPage();

    expect(await screen.findByText('#77')).toBeInTheDocument();
  });

  it('uses multi-select controls for repositories and capabilities only', async () => {
    server.use(
      http.get('/api/agents/1', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: agentData })),
      http.get('/api/agents/1/versions/1', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: versionData })),
      http.get('/api/repos', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: { list: [{ id: '11', name: 'web-repo' }], total: 1 } })),
      http.get('/api/skills', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: { list: [{ id: 22, name: 'Code Review', type: 'SKILL' }], total: 1 } })),
      http.get('/api/memories', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: { list: [{ id: 33, contentMd: 'React rules' }], total: 1 } })),
      http.get('/api/sdlcs', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: { list: [], total: 0 } })),
    );

    renderPage();
    await screen.findByText(/编辑配置/);
    await userEvent.click(screen.getByRole('button', { name: /添加仓库/ }));
    const repoPlaceholder = await screen.findByText('选择仓库（可多选）');
    expect(repoPlaceholder.closest('.ant-select')).toHaveClass('ant-select-multiple');
    await userEvent.click(within(repoPlaceholder.closest('.ant-modal') as HTMLElement).getByRole('button', { name: /Cancel/ }));

    await userEvent.click(screen.getByRole('button', { name: /添加能力/ }));
    const skillPlaceholder = await screen.findByText('选择 Skill、MCP 或 Plugin（可多选）');
    expect(skillPlaceholder.closest('.ant-select')).toHaveClass('ant-select-multiple');
    await userEvent.click(within(skillPlaceholder.closest('.ant-modal') as HTMLElement).getByRole('button', { name: /Cancel/ }));

    expect(screen.queryByRole('button', { name: /导入记忆/ })).not.toBeInTheDocument();
  });

  it('shows persistent draft feedback after saving config', async () => {
    server.use(
      http.get('/api/agents/1', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: agentData })),
      http.get('/api/agents/1/versions/1', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: versionData })),
      http.get('/api/repos', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: { list: [], total: 0, pageNum: 1, pageSize: 100 } })),
      http.get('/api/skills', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: { list: [], total: 0, pageNum: 1, pageSize: 100 } })),
      http.get('/api/memories', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: { list: [], total: 0, pageNum: 1, pageSize: 100 } })),
      http.get('/api/sdlcs', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: { list: [], total: 0, pageNum: 1, pageSize: 100 } })),
      http.put('/api/agents/1/config', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: versionData })),
    );

    renderPage();
    await screen.findByText(/编辑配置/);

    await userEvent.click(screen.getByRole('button', { name: /保存草稿/ }));

    expect(await screen.findByText(/草稿已保存/)).toBeInTheDocument();
    expect(screen.getByText(/可继续编辑或提交审核/)).toBeInTheDocument();
  });

  it('lets users choose manual evolution mode when saving config', async () => {
    let savedBody: unknown = null;
    server.use(
      http.get('/api/agents/1', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: agentData })),
      http.get('/api/agents/1/versions/1', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null,
        data: { ...versionData, identityJson: '{"evolutionMode":"ASSISTED"}' },
      })),
      http.get('/api/repos', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: { list: [], total: 0, pageNum: 1, pageSize: 100 } })),
      http.get('/api/skills', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: { list: [], total: 0, pageNum: 1, pageSize: 100 } })),
      http.get('/api/memories', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: { list: [], total: 0, pageNum: 1, pageSize: 100 } })),
      http.get('/api/sdlcs', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: { list: [], total: 0, pageNum: 1, pageSize: 100 } })),
      http.put('/api/agents/1/config', async ({ request }) => {
        savedBody = await request.json();
        return HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: versionData });
      }),
    );

    renderPage();
    expect(await screen.findByText(/自进化模式/)).toBeInTheDocument();

    await userEvent.click(screen.getAllByLabelText('自进化模式')[0]);
    await userEvent.click(await screen.findByText('纯手动'));
    await userEvent.click(screen.getByRole('button', { name: /保存草稿/ }));

    expect(savedBody).toMatchObject({ evolutionMode: 'MANUAL' });
  });

  it('lists sdlc workflows past the first page and saves the selected binding', async () => {
    const firstPage = Array.from({ length: 100 }, (_, index) => ({ id: index + 1, name: `流程 ${index + 1}`, status: 'ENABLED' }));
    let savedBody: unknown = null;
    server.use(
      http.get('/api/agents/1', () => ok(agentData)),
      http.get('/api/agents/1/versions/1', () => ok(versionData)),
      http.get('/api/sdlcs', ({ request }) => {
        const page = Number(new URL(request.url).searchParams.get('page') ?? '1');
        return ok(page === 1 ? firstPage : [{ id: 101, name: '第二页流程', status: 'DRAFT' }]);
      }),
      http.put('/api/agents/1/config', async ({ request }) => {
        savedBody = await request.json();
        return ok(versionData);
      }),
    );

    renderPage();
    await screen.findByDisplayValue('前端开发');

    await userEvent.click(screen.getAllByLabelText('SDLC流程')[0]);
    await userEvent.type(screen.getAllByLabelText('SDLC流程')[0], '第二页流程');
    await userEvent.click(await screen.findByText('第二页流程 (草稿)'));
    await userEvent.click(screen.getByRole('button', { name: /保存草稿/ }));

    expect(savedBody).toMatchObject({ sdlcId: 101 });
  });

  it('warns when the workflow list cannot load', async () => {
    server.use(
      http.get('/api/agents/1', () => ok(agentData)),
      http.get('/api/agents/1/versions/1', () => ok(versionData)),
      http.get('/api/sdlcs', () =>
        HttpResponse.json({ success: false, code: '500', message: 'boom' }, { status: 500 })),
    );

    renderPage();

    expect(await screen.findByText('SDLC流程列表加载失败，可重试；已绑定流程不会因此被清除。')).toBeInTheDocument();
  });

  it('shows backend error when adding repo permission fails', async () => {
    const onlineAgent = {
      ...agentData,
      status: 'ONLINE',
      onlineVersionId: 10,
      editingVersionId: null,
    };
    server.use(
      http.get('/api/agents/1', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: onlineAgent })),
      http.get('/api/agents/1/versions/1', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: versionData })),
      http.get('/api/repos', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: { list: [{ id: '11', name: 'web-repo' }], total: 1, pageNum: 1, pageSize: 100 } })),
      http.get('/api/skills', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: { list: [], total: 0, pageNum: 1, pageSize: 100 } })),
      http.get('/api/memories', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: { list: [], total: 0, pageNum: 1, pageSize: 100 } })),
      http.get('/api/sdlcs', () => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: { list: [], total: 0, pageNum: 1, pageSize: 100 } })),
      http.post('/api/agents/1/repos', () => HttpResponse.json({
        success: false,
        code: '14004',
        message: '当前版本不是草稿,无法编辑',
        data: null,
        traceId: 'trace-agent-repo',
      })),
    );

    renderPage();
    await screen.findByText(/编辑配置/);
    await userEvent.click(screen.getByRole('button', { name: /添加仓库/ }));
    const dialog = await screen.findByRole('dialog', { name: /添加仓库权限/ });
    await userEvent.click(within(dialog).getAllByRole('combobox')[0]);
    await userEvent.click(await screen.findByText('web-repo'));
    await userEvent.click(within(dialog).getByRole('button', { name: /OK/ }));

    expect(await screen.findByText('当前版本不是草稿,无法编辑')).toBeInTheDocument();
  });

  it('prefills the agent name and avatar inputs from the agent row', async () => {
    renderPage();
    expect(await screen.findByText(/编辑配置/)).toBeInTheDocument();

    expect(screen.getByDisplayValue('Alpha')).toBeInTheDocument();
    const avatarInput = screen.getAllByLabelText('头像 URL')[0] as HTMLInputElement;
    expect(avatarInput.value).toBe('');
  });

  it('patches only the agent row when the display name changes', async () => {
    let patched: unknown = null;
    let configBody: Record<string, unknown> | null = null;
    server.use(
      http.patch('/api/agents/1', async ({ request }) => {
        patched = await request.json();
        return ok({ ...agentData, name: 'Beta' });
      }),
      http.put('/api/agents/1/config', async ({ request }) => {
        configBody = await request.json() as Record<string, unknown>;
        return ok(versionData);
      }),
    );

    renderPage();
    await screen.findByText(/编辑配置/);
    const nameInput = screen.getAllByLabelText('员工名称')[0];
    await userEvent.clear(nameInput);
    await userEvent.type(nameInput, 'Beta');
    await userEvent.click(screen.getByRole('button', { name: /保存草稿/ }));

    await waitFor(() => expect(patched).toEqual({ name: 'Beta' }));
    // name/avatarUrl are agent-row fields and must never leak into the versioned config payload.
    expect(configBody).not.toHaveProperty('name');
    expect(configBody).not.toHaveProperty('avatarUrl');
    expect(configBody).toMatchObject({ roleName: '前端开发', roleCode: 'FE_DEV' });
    expect(await screen.findByText(/名称与头像已立即生效/)).toBeInTheDocument();
  });

  it('does not patch the agent row when name and avatar are unchanged', async () => {
    const patched: unknown[] = [];
    server.use(
      http.patch('/api/agents/1', async ({ request }) => {
        patched.push(await request.json());
        return ok(agentData);
      }),
      http.put('/api/agents/1/config', () => ok(versionData)),
    );

    renderPage();
    await screen.findByText(/编辑配置/);
    await userEvent.click(screen.getByRole('button', { name: /保存草稿/ }));

    expect(await screen.findByText(/当前修改已写入草稿/)).toBeInTheDocument();
    expect(patched).toHaveLength(0);
  });

  it('sends null when the avatar url is cleared', async () => {
    const withAvatar = { ...agentData, avatarUrl: 'https://cdn/a.png' };
    let patched: unknown = null;
    server.use(
      http.get('/api/agents/1', () => ok(withAvatar)),
      http.get('/api/agents/1/versions/1', () => ok(versionData)),
      http.get('/api/repos', () => okPage([])),
      http.get('/api/skills', () => okPage([])),
      http.get('/api/memories', () => okPage([])),
      http.get('/api/sdlcs', () => okPage([])),
      http.patch('/api/agents/1', async ({ request }) => {
        patched = await request.json();
        return ok({ ...withAvatar, avatarUrl: null });
      }),
      http.put('/api/agents/1/config', () => ok(versionData)),
    );

    renderPage();
    await screen.findByText(/编辑配置/);
    const avatarInput = screen.getByDisplayValue('https://cdn/a.png');
    await userEvent.clear(avatarInput);
    await userEvent.click(screen.getByRole('button', { name: /保存草稿/ }));

    await waitFor(() => expect(patched).toEqual({ avatarUrl: null }));
  });

  it('persists a rename before submitting for review', async () => {
    const patched: unknown[] = [];
    let submitted = false;
    server.use(
      http.patch('/api/agents/1', async ({ request }) => {
        patched.push(await request.json());
        return ok({ ...agentData, name: 'Beta' });
      }),
      http.put('/api/agents/1/config', () => ok(versionData)),
      http.post('/api/agents/1/submit', () => {
        submitted = true;
        return ok({ ...agentData, name: 'Beta', status: 'PENDING_REVIEW' });
      }),
    );

    renderPage();
    await screen.findByText(/编辑配置/);
    const nameInput = screen.getAllByLabelText('员工名称')[0];
    await userEvent.clear(nameInput);
    await userEvent.type(nameInput, 'Beta');
    await userEvent.click(screen.getByRole('button', { name: /提交审核/ }));
    await userEvent.click(await screen.findByRole('button', { name: '确认提交' }));

    await waitFor(() => expect(submitted).toBe(true));
    expect(patched).toEqual([{ name: 'Beta' }]);
  });

  it('sends the submit note with the review request', async () => {
    const bodies: unknown[] = [];
    server.use(
      http.put('/api/agents/1/config', () => ok(versionData)),
      http.post('/api/agents/1/submit', async ({ request }) => {
        bodies.push(await request.json().catch(() => null));
        return ok({ ...agentData, status: 'PENDING_REVIEW' });
      }),
    );

    renderPage();
    await screen.findByText(/编辑配置/);
    await userEvent.click(screen.getByRole('button', { name: /提交审核/ }));
    const noteInput = await screen.findByLabelText('提交说明');
    await userEvent.type(noteInput, '重构 SOUL 并收窄仓库权限');
    await userEvent.click(screen.getByRole('button', { name: '确认提交' }));

    await waitFor(() => expect(bodies).toEqual([{ note: '重构 SOUL 并收窄仓库权限' }]));
  });

  it('omits the request body when the submit note is left empty', async () => {
    const bodies: unknown[] = [];
    server.use(
      http.put('/api/agents/1/config', () => ok(versionData)),
      http.post('/api/agents/1/submit', async ({ request }) => {
        const text = await request.text();
        bodies.push(text ? JSON.parse(text) : null);
        return ok({ ...agentData, status: 'PENDING_REVIEW' });
      }),
    );

    renderPage();
    await screen.findByText(/编辑配置/);
    await userEvent.click(screen.getByRole('button', { name: /提交审核/ }));
    await userEvent.type(await screen.findByLabelText('提交说明'), '   ');
    await userEvent.click(screen.getByRole('button', { name: '确认提交' }));

    await waitFor(() => expect(bodies).toEqual([null]));
  });

  it('does not submit when the note dialog is cancelled', async () => {
    let submitted = 0;
    server.use(
      http.put('/api/agents/1/config', () => ok(versionData)),
      http.post('/api/agents/1/submit', () => {
        submitted += 1;
        return ok({ ...agentData, status: 'PENDING_REVIEW' });
      }),
    );

    renderPage();
    await screen.findByText(/编辑配置/);
    await userEvent.click(screen.getByRole('button', { name: /提交审核/ }));
    await userEvent.click(await screen.findByRole('button', { name: /取\s*消/ }));

    await waitFor(() => expect(screen.queryByLabelText('提交说明')).not.toBeInTheDocument());
    expect(submitted).toBe(0);
  });

  it('keeps the note dialog open and surfaces the backend error when submission fails', async () => {
    const settled = Promise.resolve(true);
    const handle = Object.assign(() => {}, { then: settled.then.bind(settled) });
    const errorSpy = vi.spyOn(message, 'error').mockReturnValue(handle);
    server.use(
      http.put('/api/agents/1/config', () => ok(versionData)),
      http.post('/api/agents/1/submit', () => HttpResponse.json(
        { success: false, code: '14003', message: '当前版本已被修改，请刷新后重试', traceId: 'trace-1', data: null },
        { status: 500 },
      )),
    );

    renderPage();
    await screen.findByText(/编辑配置/);
    await userEvent.click(screen.getByRole('button', { name: /提交审核/ }));
    await userEvent.type(await screen.findByLabelText('提交说明'), '补充说明');
    await userEvent.click(screen.getByRole('button', { name: '确认提交' }));

    await waitFor(() => expect(errorSpy).toHaveBeenCalled());
    const errors = errorSpy.mock.calls.map(([content]) => String(content));
    expect(errors.some((text) => text.includes('当前版本已被修改'))).toBe(true);
    expect(screen.getByLabelText('提交说明')).toBeInTheDocument();
    errorSpy.mockRestore();
  });

  it('shows current official identity read-only instead of the legacy draft', async () => {
    server.use(http.get('/api/agents/1', () => ok({ ...agentData, kind: 'PLATFORM',
      officialConfiguration: { responsibilities: 'official agent', businessBackground: 'official soul', fingerprint: 'release', capabilities: [] } })),
      http.get('/api/agents/1/versions/1', () => ok(versionData)));
    renderPage();
    expect(await screen.findByDisplayValue('official agent')).toHaveAttribute('readonly');
    expect(screen.getByDisplayValue('official soul')).toHaveAttribute('readonly');
  });

  it('hides the sdlc template picker for platform agents', async () => {
    server.use(
      http.get('/api/agents/1', () => ok({ ...agentData, kind: 'PLATFORM' })),
      http.get('/api/agents/1/versions/1', () => ok(versionData)),
      http.get('/api/repos', () => okPage([])),
      http.get('/api/skills', () => okPage([])),
      http.get('/api/memories', () => okPage([])),
      http.get('/api/sdlcs', () => okPage([])),
    );

    renderPage();
    expect(await screen.findByText(/编辑配置/)).toBeInTheDocument();
    expect(screen.queryByText('SDLC流程')).not.toBeInTheDocument();
    expect(screen.getByText('SOUL.md')).toBeInTheDocument();
    expect(screen.getByText('AGENT.md')).toBeInTheDocument();
  });

  it('keeps the sdlc template picker for standard agents', async () => {
    server.use(
      http.get('/api/agents/1', () => ok({ ...agentData, kind: 'STANDARD' })),
      http.get('/api/agents/1/versions/1', () => ok(versionData)),
      http.get('/api/repos', () => okPage([])),
      http.get('/api/skills', () => okPage([])),
      http.get('/api/memories', () => okPage([])),
      http.get('/api/sdlcs', () => okPage([])),
    );

    renderPage();
    expect(await screen.findByText(/编辑配置/)).toBeInTheDocument();
    expect(screen.getByText('SDLC流程')).toBeInTheDocument();
  });

  it('locks the name and avatar inputs for platform agents', async () => {
    server.use(
      http.get('/api/agents/1', () => ok({ ...agentData, kind: 'PLATFORM', name: 'Chief of Staff' })),
      http.get('/api/agents/1/versions/1', () => ok(versionData)),
      http.get('/api/repos', () => okPage([])),
      http.get('/api/skills', () => okPage([])),
      http.get('/api/memories', () => okPage([])),
      http.get('/api/sdlcs', () => okPage([])),
    );

    renderPage();
    expect(await screen.findByText(/编辑配置/)).toBeInTheDocument();
    expect(screen.getByDisplayValue('Chief of Staff')).toBeDisabled();
    expect(screen.getAllByLabelText('头像 URL')[0]).toBeDisabled();
  });

  it('locks repo configuration for platform agents and explains the built-in read access', async () => {
    server.use(
      http.get('/api/agents/1', () => ok({ ...agentData, kind: 'PLATFORM', name: 'Chief of Staff' })),
      http.get('/api/agents/1/versions/1', () => ok({
        ...versionData,
        repoPerms: [{ repoId: 5, permLevel: 'READ' }],
      })),
      http.get('/api/repos', () => okPage([
        { id: 5, name: 'auto-wonder', url: 'git@example/auto-wonder.git' },
      ])),
      http.get('/api/skills', () => okPage([])),
      http.get('/api/memories', () => okPage([])),
      http.get('/api/sdlcs', () => okPage([])),
    );

    renderPage();
    expect(await screen.findByText(/编辑配置/)).toBeInTheDocument();
    const repoCard = screen.getAllByText('仓库权限')[0].closest('.aw-agent-sec') as HTMLElement;
    expect(within(repoCard).getByText('无需配置平台智能体的仓库配置')).toBeInTheDocument();
    expect(within(repoCard).getByText('其默认拥有平台所有的仓库的读取权限，进行平台智能的管理。')).toBeInTheDocument();
    expect(within(repoCard).queryByRole('button', { name: /添加仓库/ })).not.toBeInTheDocument();
    expect(within(repoCard).queryByText('操作')).not.toBeInTheDocument();
    expect(await within(repoCard).findByText('auto-wonder')).toBeInTheDocument();
  });

  it('keeps repo configuration actions for standard agents', async () => {
    server.use(
      http.get('/api/agents/1', () => ok({ ...agentData, kind: 'STANDARD' })),
      http.get('/api/agents/1/versions/1', () => ok({
        ...versionData,
        repoPerms: [{ repoId: 5, permLevel: 'WRITE' }],
      })),
      http.get('/api/repos', () => okPage([
        { id: 5, name: 'auto-wonder', url: 'git@example/auto-wonder.git' },
      ])),
      http.get('/api/skills', () => okPage([])),
      http.get('/api/memories', () => okPage([])),
      http.get('/api/sdlcs', () => okPage([])),
    );

    renderPage();
    expect(await screen.findByText(/编辑配置/)).toBeInTheDocument();
    const repoCard = screen.getAllByText('仓库权限')[0].closest('.aw-agent-sec') as HTMLElement;
    expect(within(repoCard).getByRole('button', { name: /添加仓库/ })).toBeInTheDocument();
    expect(within(repoCard).getByText('操作')).toBeInTheDocument();
    expect(within(repoCard).queryByText('无需配置平台智能体的仓库配置')).not.toBeInTheDocument();
  });

  it('shows mounted environment metadata from the editing version and never loads plaintext values', async () => {
    let valueRequests = 0;
    server.use(
      http.get('/api/agents/1', () => ok({
        ...agentData,
        environmentVariables: [{ id: 91, name: 'ONLINE_ONLY', description: 'must not be mixed in', value: '**' }],
      })),
      http.get('/api/agents/1/versions/1', () => ok({
        ...versionData,
        environmentVariables: [
          { id: 81, name: 'API_TOKEN', description: '服务调用凭证', value: '**' },
          { id: 82, name: 'NO_DESC', description: null, value: '**' },
        ],
      })),
      http.get('/api/repos', () => okPage([])),
      http.get('/api/skills', () => okPage([])),
      http.get('/api/memories', () => okPage([])),
      http.get('/api/sdlcs', () => okPage([])),
      http.get('/api/environment-variables', () => ok([
        { id: 81, name: 'API_TOKEN', description: '服务调用凭证', value: '**' },
      ])),
      http.get('/api/environment-variables/:id/value', () => {
        valueRequests += 1;
        return ok({ value: 'plaintext-must-not-load' });
      }),
    );

    renderPage('1', '#environment');
    const card = (await screen.findByText('环境变量')).closest('.aw-agent-sec') as HTMLElement;

    await waitFor(() => expect(card).toHaveFocus());
    expect(within(card).getByText('API_TOKEN')).toBeInTheDocument();
    expect(within(card).getByText('服务调用凭证')).toBeInTheDocument();
    expect(within(card).getByText('暂无说明')).toBeInTheDocument();
    expect(within(card).queryByText('ONLINE_ONLY')).not.toBeInTheDocument();
    expect(screen.getByText(/挂载或解绑会进入数字员工草稿，并遵循审核和发布流程/)).toBeInTheDocument();
    expect(screen.getByText(/变量库中的值更新无需数字员工审核，将在下一次任务派发或对话轮次生效/)).toBeInTheDocument();
    expect(screen.queryByText('plaintext-must-not-load')).not.toBeInTheDocument();
    expect(valueRequests).toBe(0);
  });

  it('searches unmounted library variables by name or description', async () => {
    server.use(
      http.get('/api/agents/1', () => ok(agentData)),
      http.get('/api/agents/1/versions/1', () => ok({
        ...versionData,
        environmentVariables: [{ id: 81, name: 'API_TOKEN', description: '服务调用凭证', value: '**' }],
      })),
      http.get('/api/repos', () => okPage([])),
      http.get('/api/skills', () => okPage([])),
      http.get('/api/memories', () => okPage([])),
      http.get('/api/sdlcs', () => okPage([])),
      http.get('/api/environment-variables', () => ok([
        { id: 81, name: 'API_TOKEN', description: '服务调用凭证', value: '**' },
        { id: 82, name: 'CACHE_HOST', description: 'Redis 集群地址', value: '**' },
        { id: 83, name: 'DATABASE_URL', description: '主数据库连接', value: '**' },
        { id: 84, name: 'NO_DESC', description: null, value: '**' },
      ])),
    );

    renderPage();
    await screen.findByText('环境变量');
    await userEvent.click(screen.getByRole('button', { name: /挂载环境变量/ }));
    const dialog = await screen.findByRole('dialog', { name: '挂载环境变量' });
    const selector = within(dialog).getByRole('combobox', { name: '选择环境变量' });
    await userEvent.click(selector);
    await userEvent.type(selector, 'Redis');

    expect(await screen.findByText(/CACHE_HOST/)).toBeInTheDocument();
    expect(screen.queryByText(/DATABASE_URL/)).not.toBeInTheDocument();
    expect(screen.queryByText(/API_TOKEN.*服务调用凭证/)).not.toBeInTheDocument();
  });

  it('mounts an environment variable once and refetches the editing version', async () => {
    let mounted = false;
    let mountRequests = 0;
    let libraryRequests = 0;
    server.use(
      http.get('/api/agents/1', () => ok(agentData)),
      http.get('/api/agents/1/versions/1', () => ok({
        ...versionData,
        environmentVariables: mounted
          ? [{ id: 82, name: 'CACHE_HOST', description: 'Redis 集群地址', value: '**' }]
          : [],
      })),
      http.get('/api/repos', () => okPage([])),
      http.get('/api/skills', () => okPage([])),
      http.get('/api/memories', () => okPage([])),
      http.get('/api/sdlcs', () => okPage([])),
      http.get('/api/environment-variables', () => {
        libraryRequests += 1;
        return ok([
          { id: 82, name: 'CACHE_HOST', description: 'Redis 集群地址', value: '**' },
        ]);
      }),
      http.post('/api/agents/1/environment-variables/82', () => {
        mountRequests += 1;
        mounted = true;
        return ok(null);
      }),
    );

    renderPage();
    await screen.findByText('环境变量');
    await userEvent.click(screen.getByRole('button', { name: /挂载环境变量/ }));
    const dialog = await screen.findByRole('dialog', { name: '挂载环境变量' });
    await userEvent.click(within(dialog).getByRole('combobox', { name: '选择环境变量' }));
    await userEvent.click(await screen.findByText(/CACHE_HOST.*Redis 集群地址/));
    const mountButton = within(dialog).getByRole('button', { name: /挂.*载/ });
    await userEvent.dblClick(mountButton);

    expect(await screen.findByText('CACHE_HOST')).toBeInTheDocument();
    expect(mountRequests).toBe(1);
    expect(libraryRequests).toBe(2);
  });

  it('unmounts a variable and refetches the editing version', async () => {
    let mounted = true;
    let unmountRequests = 0;
    let libraryRequests = 0;
    server.use(
      http.get('/api/agents/1', () => ok(agentData)),
      http.get('/api/agents/1/versions/1', () => ok({
        ...versionData,
        environmentVariables: mounted
          ? [{ id: 82, name: 'CACHE_HOST', description: 'Redis 集群地址', value: '**' }]
          : [],
      })),
      http.get('/api/repos', () => okPage([])),
      http.get('/api/skills', () => okPage([])),
      http.get('/api/memories', () => okPage([])),
      http.get('/api/sdlcs', () => okPage([])),
      http.get('/api/environment-variables', () => {
        libraryRequests += 1;
        return ok([{ id: 82, name: 'CACHE_HOST', description: 'Redis 集群地址', value: '**' }]);
      }),
      http.delete('/api/agents/1/environment-variables/82', () => {
        unmountRequests += 1;
        mounted = false;
        return ok(null);
      }),
    );

    renderPage();
    const variableName = await screen.findByText('CACHE_HOST');
    const row = variableName.closest('tr') as HTMLElement;
    await userEvent.click(within(row).getByRole('button', { name: '解绑 CACHE_HOST' }));
    await userEvent.click(await screen.findByRole('button', { name: '确认解绑' }));

    await waitFor(() => expect(screen.queryByText('CACHE_HOST')).not.toBeInTheDocument());
    expect(unmountRequests).toBe(1);
    expect(libraryRequests).toBe(2);
    expect(screen.getByText('暂无已挂载的环境变量')).toBeInTheDocument();
  });

  it('renders environment bindings without selector or remove controls for read-only access', async () => {
    let libraryRequests = 0;
    useAuthStore.getState().setAccessLevel('READ_ONLY');
    server.use(
      http.get('/api/agents/1', () => ok(agentData)),
      http.get('/api/agents/1/versions/1', () => ok({
        ...versionData,
        environmentVariables: [{ id: 81, name: 'API_TOKEN', description: '服务调用凭证', value: '**' }],
      })),
      http.get('/api/repos', () => okPage([])),
      http.get('/api/skills', () => okPage([])),
      http.get('/api/memories', () => okPage([])),
      http.get('/api/sdlcs', () => okPage([])),
      http.get('/api/environment-variables', () => {
        libraryRequests += 1;
        return ok([]);
      }),
    );

    renderPage();
    const card = (await screen.findByText('环境变量')).closest('.aw-agent-sec') as HTMLElement;

    expect(within(card).getByText('API_TOKEN')).toBeInTheDocument();
    expect(within(card).queryByRole('button', { name: '挂载环境变量' })).not.toBeInTheDocument();
    expect(within(card).queryByRole('button', { name: '解绑 API_TOKEN' })).not.toBeInTheDocument();
    expect(within(card).queryByText('操作')).not.toBeInTheDocument();
    expect(libraryRequests).toBe(0);
  });

  it('shows the backend error when mounting fails', async () => {
    let mountRequests = 0;
    let finishRetry!: () => void;
    server.use(
      http.get('/api/agents/1', () => ok(agentData)),
      http.get('/api/agents/1/versions/1', () => ok({ ...versionData, environmentVariables: [] })),
      http.get('/api/repos', () => okPage([])),
      http.get('/api/skills', () => okPage([])),
      http.get('/api/memories', () => okPage([])),
      http.get('/api/sdlcs', () => okPage([])),
      http.get('/api/environment-variables', () => ok([
        { id: 82, name: 'CACHE_HOST', description: 'Redis 集群地址', value: '**' },
      ])),
      http.post('/api/agents/1/environment-variables/82', async () => {
        mountRequests += 1;
        if (mountRequests === 1) {
          return HttpResponse.json({
            success: false,
            code: '14004',
            message: '当前版本不是草稿,无法编辑',
            data: null,
            traceId: 'trace-env-mount',
          });
        }
        await new Promise<void>(resolve => { finishRetry = resolve; });
        return ok(null);
      }),
    );

    renderPage();
    await screen.findByText('环境变量');
    await userEvent.click(screen.getByRole('button', { name: /挂载环境变量/ }));
    const dialog = await screen.findByRole('dialog', { name: '挂载环境变量' });
    await userEvent.click(within(dialog).getByRole('combobox', { name: '选择环境变量' }));
    await userEvent.click(await screen.findByText(/CACHE_HOST.*Redis 集群地址/));
    await userEvent.click(within(dialog).getByRole('button', { name: /挂.*载/ }));

    expect(await within(dialog).findByText('当前版本不是草稿,无法编辑')).toBeInTheDocument();
    const card = screen.getByText('环境变量').closest('.aw-agent-sec') as HTMLElement;
    expect(within(card).queryByText('当前版本不是草稿,无法编辑')).not.toBeInTheDocument();

    await userEvent.click(within(dialog).getByRole('button', { name: /取.*消/ }));
    await userEvent.click(screen.getByRole('button', { name: /挂载环境变量/ }));
    const retryDialog = await screen.findByRole('dialog', { name: '挂载环境变量' });
    expect(within(retryDialog).queryByText('当前版本不是草稿,无法编辑')).not.toBeInTheDocument();
    await userEvent.click(within(retryDialog).getByRole('combobox', { name: '选择环境变量' }));
    await userEvent.click(await screen.findByText(/CACHE_HOST.*Redis 集群地址/));
    await userEvent.click(within(retryDialog).getByRole('button', { name: /挂.*载/ }));
    await waitFor(() => expect(mountRequests).toBe(2));
    expect(within(retryDialog).queryByText('当前版本不是草稿,无法编辑')).not.toBeInTheDocument();
    act(() => finishRetry());
    await waitFor(() => expect(screen.queryByRole('dialog', { name: '挂载环境变量' })).not.toBeInTheDocument());
  });

  it('lets admins mount and unmount environment variables', async () => {
    let mounted = false;
    let mountRequests = 0;
    let unmountRequests = 0;
    useAuthStore.getState().setAccessLevel('ADMIN');
    server.use(
      http.get('/api/agents/1', () => ok(agentData)),
      http.get('/api/agents/1/versions/1', () => ok({
        ...versionData,
        environmentVariables: mounted
          ? [{ id: 82, name: 'CACHE_HOST', description: 'Redis 集群地址', value: '**' }]
          : [],
      })),
      http.get('/api/repos', () => okPage([])),
      http.get('/api/skills', () => okPage([])),
      http.get('/api/memories', () => okPage([])),
      http.get('/api/sdlcs', () => okPage([])),
      http.get('/api/environment-variables', () => ok([
        { id: 82, name: 'CACHE_HOST', description: 'Redis 集群地址', value: '**' },
      ])),
      http.post('/api/agents/1/environment-variables/82', () => {
        mountRequests += 1;
        mounted = true;
        return ok(null);
      }),
      http.delete('/api/agents/1/environment-variables/82', () => {
        unmountRequests += 1;
        mounted = false;
        return ok(null);
      }),
    );

    renderPage();
    await screen.findByText('环境变量');
    await userEvent.click(screen.getByRole('button', { name: /挂载环境变量/ }));
    const dialog = await screen.findByRole('dialog', { name: '挂载环境变量' });
    await userEvent.click(within(dialog).getByRole('combobox', { name: '选择环境变量' }));
    await userEvent.click(await screen.findByText(/CACHE_HOST.*Redis 集群地址/));
    await userEvent.click(within(dialog).getByRole('button', { name: /挂.*载/ }));
    const row = (await screen.findByText('CACHE_HOST')).closest('tr') as HTMLElement;
    await userEvent.click(within(row).getByRole('button', { name: '解绑 CACHE_HOST' }));
    await userEvent.click(await screen.findByRole('button', { name: '确认解绑' }));

    await waitFor(() => expect(screen.queryByText('CACHE_HOST')).not.toBeInTheDocument());
    expect(mountRequests).toBe(1);
    expect(unmountRequests).toBe(1);
  });

  it('does not let a late mount success from an old workspace disable or refetch the new context', async () => {
    let resolveMount!: () => void;
    let mountRequests = 0;
    let agentRequests = 0;
    let versionRequests = 0;
    let libraryRequests = 0;
    server.use(
      http.get('/api/agents/1', () => {
        agentRequests += 1;
        return ok(agentData);
      }),
      http.get('/api/agents/1/versions/1', () => {
        versionRequests += 1;
        return ok({ ...versionData, environmentVariables: [] });
      }),
      http.get('/api/repos', () => okPage([])),
      http.get('/api/skills', () => okPage([])),
      http.get('/api/memories', () => okPage([])),
      http.get('/api/sdlcs', () => okPage([])),
      http.get('/api/environment-variables', () => {
        libraryRequests += 1;
        return ok([{ id: 82, name: 'CACHE_HOST', description: 'Redis 集群地址', value: '**' }]);
      }),
      http.post('/api/agents/1/environment-variables/82', async () => {
        mountRequests += 1;
        await new Promise<void>(resolve => { resolveMount = resolve; });
        return ok(null);
      }),
    );

    renderPage();
    await screen.findByText('环境变量');
    await userEvent.click(screen.getByRole('button', { name: /挂载环境变量/ }));
    const firstDialog = await screen.findByRole('dialog', { name: '挂载环境变量' });
    await userEvent.click(within(firstDialog).getByRole('combobox', { name: '选择环境变量' }));
    await userEvent.click(await screen.findByText(/CACHE_HOST.*Redis 集群地址/));
    await userEvent.click(within(firstDialog).getByRole('button', { name: /挂.*载/ }));
    await waitFor(() => expect(mountRequests).toBe(1));

    act(() => {
      useAuthStore.getState().setCurrentWorkspace({ id: 2, name: 'Other', description: '' }, 'ADMIN');
    });
    await screen.findByText('环境变量');
    const newContextButton = screen.getByRole('button', { name: /挂载环境变量/ });
    await waitFor(() => expect(newContextButton).toBeEnabled());
    await userEvent.click(newContextButton);
    expect(await screen.findByRole('dialog', { name: '挂载环境变量' })).toBeInTheDocument();
    const countsBeforeLateSuccess = { agentRequests, versionRequests, libraryRequests };

    act(() => resolveMount());
    await waitFor(() => expect(mountRequests).toBe(1));
    await new Promise(resolve => setTimeout(resolve, 50));

    expect(screen.getByRole('dialog', { name: '挂载环境变量' })).toBeInTheDocument();
    expect({ agentRequests, versionRequests, libraryRequests }).toEqual(countsBeforeLateSuccess);
  });

  it('does not surface a late mount failure from an old access context in the new modal', async () => {
    let rejectMount!: () => void;
    let mountRequests = 0;
    server.use(
      http.get('/api/agents/1', () => ok(agentData)),
      http.get('/api/agents/1/versions/1', () => ok({ ...versionData, environmentVariables: [] })),
      http.get('/api/repos', () => okPage([])),
      http.get('/api/skills', () => okPage([])),
      http.get('/api/memories', () => okPage([])),
      http.get('/api/sdlcs', () => okPage([])),
      http.get('/api/environment-variables', () => ok([
        { id: 82, name: 'CACHE_HOST', description: 'Redis 集群地址', value: '**' },
      ])),
      http.post('/api/agents/1/environment-variables/82', async () => {
        mountRequests += 1;
        await new Promise<void>(resolve => { rejectMount = resolve; });
        return HttpResponse.json({
          success: false,
          code: '14004',
          message: '旧上下文挂载失败',
          data: null,
          traceId: 'trace-old-context',
        });
      }),
    );

    renderPage();
    await screen.findByText('环境变量');
    await userEvent.click(screen.getByRole('button', { name: /挂载环境变量/ }));
    const firstDialog = await screen.findByRole('dialog', { name: '挂载环境变量' });
    await userEvent.click(within(firstDialog).getByRole('combobox', { name: '选择环境变量' }));
    await userEvent.click(await screen.findByText(/CACHE_HOST.*Redis 集群地址/));
    await userEvent.click(within(firstDialog).getByRole('button', { name: /挂.*载/ }));
    await waitFor(() => expect(mountRequests).toBe(1));

    act(() => useAuthStore.getState().setAccessLevel('ADMIN'));
    const newContextButton = screen.getByRole('button', { name: /挂载环境变量/ });
    expect(newContextButton).toBeEnabled();
    await userEvent.click(newContextButton);
    const newDialog = await screen.findByRole('dialog', { name: '挂载环境变量' });
    expect(screen.getByRole('button', { name: /保存草稿/ })).toBeDisabled();

    act(() => rejectMount());
    await waitFor(() => expect(screen.getByRole('button', { name: /保存草稿/ })).toBeEnabled());

    expect(newDialog).toBeInTheDocument();
    expect(within(newDialog).queryByText('旧上下文挂载失败')).not.toBeInTheDocument();
  });

  it('does not let a late unmount failure from an old workspace affect new-context controls', async () => {
    let finishUnmount!: () => void;
    let unmountRequests = 0;
    server.use(
      http.get('/api/agents/1', () => ok(agentData)),
      http.get('/api/agents/1/versions/1', () => ok({
        ...versionData,
        environmentVariables: useAuthStore.getState().currentWorkspace?.id === 1
          ? [{ id: 82, name: 'CACHE_HOST', description: 'Redis 集群地址', value: '**' }]
          : [],
      })),
      http.get('/api/repos', () => okPage([])),
      http.get('/api/skills', () => okPage([])),
      http.get('/api/memories', () => okPage([])),
      http.get('/api/sdlcs', () => okPage([])),
      http.get('/api/environment-variables', () => ok([
        { id: 82, name: 'CACHE_HOST', description: 'Redis 集群地址', value: '**' },
      ])),
      http.delete('/api/agents/1/environment-variables/82', async () => {
        unmountRequests += 1;
        await new Promise<void>(resolve => { finishUnmount = resolve; });
        return HttpResponse.json({
          success: false,
          code: '14004',
          message: '旧上下文解绑失败',
          data: null,
          traceId: 'trace-old-unmount',
        });
      }),
    );

    renderPage();
    const row = (await screen.findByText('CACHE_HOST')).closest('tr') as HTMLElement;
    await userEvent.click(within(row).getByRole('button', { name: '解绑 CACHE_HOST' }));
    await userEvent.click(await screen.findByRole('button', { name: '确认解绑' }));
    await waitFor(() => expect(unmountRequests).toBe(1));

    act(() => {
      useAuthStore.getState().setCurrentWorkspace({ id: 2, name: 'Other', description: '' }, 'ADMIN');
    });
    await screen.findByText('暂无已挂载的环境变量');
    expect(screen.getByRole('button', { name: /挂载环境变量/ })).toBeEnabled();

    act(() => finishUnmount());
    await new Promise(resolve => setTimeout(resolve, 50));

    const card = screen.getByText('环境变量').closest('.aw-agent-sec') as HTMLElement;
    expect(within(card).queryByText('旧上下文解绑失败')).not.toBeInTheDocument();
  });

  it('ignores an old mount success after an ABA transition while a new A mount remains pending', async () => {
    const mountResolvers: Array<() => void> = [];
    let mountRequests = 0;
    let agentRequests = 0;
    let versionRequests = 0;
    let libraryRequests = 0;
    server.use(
      http.get('/api/agents/1', () => {
        agentRequests += 1;
        return ok(agentData);
      }),
      http.get('/api/agents/1/versions/1', () => {
        versionRequests += 1;
        return ok({ ...versionData, environmentVariables: [] });
      }),
      http.get('/api/repos', () => okPage([])),
      http.get('/api/skills', () => okPage([])),
      http.get('/api/memories', () => okPage([])),
      http.get('/api/sdlcs', () => okPage([])),
      http.get('/api/environment-variables', () => {
        libraryRequests += 1;
        return ok([{ id: 82, name: 'CACHE_HOST', description: 'Redis 集群地址', value: '**' }]);
      }),
      http.post('/api/agents/1/environment-variables/82', async () => {
        mountRequests += 1;
        await new Promise<void>(resolve => { mountResolvers.push(resolve); });
        return ok(null);
      }),
    );

    renderPage();
    await screen.findByText('环境变量');
    await userEvent.click(screen.getByRole('button', { name: /挂载环境变量/ }));
    const oldDialog = await screen.findByRole('dialog', { name: '挂载环境变量' });
    await userEvent.click(within(oldDialog).getByRole('combobox', { name: '选择环境变量' }));
    await userEvent.click(await screen.findByText(/CACHE_HOST.*Redis 集群地址/));
    await userEvent.click(within(oldDialog).getByRole('button', { name: /挂.*载/ }));
    await waitFor(() => expect(mountRequests).toBe(1));

    act(() => {
      useAuthStore.getState().setCurrentWorkspace({ id: 2, name: 'Other', description: '' }, 'ADMIN');
      useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'O', description: '' }, 'READ_WRITE');
    });
    await waitFor(() => expect(screen.queryByRole('dialog', { name: '挂载环境变量' })).not.toBeInTheDocument());
    const newContextButton = screen.getByRole('button', { name: /挂载环境变量/ });
    expect(newContextButton).toBeEnabled();
    await userEvent.click(newContextButton);
    const newDialog = await screen.findByRole('dialog', { name: '挂载环境变量' });
    await userEvent.click(within(newDialog).getByRole('combobox', { name: '选择环境变量' }));
    await userEvent.click(await screen.findByText(/CACHE_HOST.*Redis 集群地址/));
    await userEvent.click(within(newDialog).getByRole('button', { name: /挂.*载/ }));
    await waitFor(() => expect(mountRequests).toBe(2));
    const countsBeforeOldSuccess = { agentRequests, versionRequests, libraryRequests };

    act(() => mountResolvers[0]());
    await waitFor(() => expect({ agentRequests, versionRequests, libraryRequests }).toEqual({
      agentRequests: countsBeforeOldSuccess.agentRequests + 1,
      versionRequests: countsBeforeOldSuccess.versionRequests + 1,
      libraryRequests: countsBeforeOldSuccess.libraryRequests + 1,
    }));

    expect(screen.getByRole('dialog', { name: '挂载环境变量' })).toBeInTheDocument();
    expect(within(newDialog).getByRole('button', { name: /挂.*载/ })).toBeDisabled();

    act(() => mountResolvers[1]());
    await waitFor(() => expect(screen.queryByRole('dialog', { name: '挂载环境变量' })).not.toBeInTheDocument());
  }, 15_000);

  it('ignores an old mount failure after an ABA transition', async () => {
    let finishOldMount!: () => void;
    let mountRequests = 0;
    server.use(
      http.get('/api/agents/1', () => ok(agentData)),
      http.get('/api/agents/1/versions/1', () => ok({ ...versionData, environmentVariables: [] })),
      http.get('/api/repos', () => okPage([])),
      http.get('/api/skills', () => okPage([])),
      http.get('/api/memories', () => okPage([])),
      http.get('/api/sdlcs', () => okPage([])),
      http.get('/api/environment-variables', () => ok([
        { id: 82, name: 'CACHE_HOST', description: 'Redis 集群地址', value: '**' },
      ])),
      http.post('/api/agents/1/environment-variables/82', async () => {
        mountRequests += 1;
        await new Promise<void>(resolve => { finishOldMount = resolve; });
        return HttpResponse.json({
          success: false,
          code: '14004',
          message: 'ABA 旧挂载失败',
          data: null,
          traceId: 'trace-aba-mount',
        });
      }),
    );

    renderPage();
    await screen.findByText('环境变量');
    await userEvent.click(screen.getByRole('button', { name: /挂载环境变量/ }));
    const oldDialog = await screen.findByRole('dialog', { name: '挂载环境变量' });
    await userEvent.click(within(oldDialog).getByRole('combobox', { name: '选择环境变量' }));
    await userEvent.click(await screen.findByText(/CACHE_HOST.*Redis 集群地址/));
    await userEvent.click(within(oldDialog).getByRole('button', { name: /挂.*载/ }));
    await waitFor(() => expect(mountRequests).toBe(1));

    act(() => {
      useAuthStore.getState().setCurrentWorkspace({ id: 2, name: 'Other', description: '' }, 'ADMIN');
      useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'O', description: '' }, 'READ_WRITE');
    });
    await waitFor(() => expect(screen.queryByRole('dialog', { name: '挂载环境变量' })).not.toBeInTheDocument());
    await userEvent.click(screen.getByRole('button', { name: /挂载环境变量/ }));
    const newDialog = await screen.findByRole('dialog', { name: '挂载环境变量' });
    expect(screen.getByRole('button', { name: /保存草稿/ })).toBeDisabled();
    expect(screen.getByRole('button', { name: /提交审核/ })).toBeDisabled();

    act(() => finishOldMount());
    await waitFor(() => expect(screen.getByRole('button', { name: /保存草稿/ })).toBeEnabled());

    expect(newDialog).toBeInTheDocument();
    expect(within(newDialog).queryByText('ABA 旧挂载失败')).not.toBeInTheDocument();
    expect(within(newDialog).getByRole('button', { name: /挂.*载/ })).toBeDisabled();
  }, 15_000);

  it('ignores an old unmount success after an ABA transition while a new A unmount remains pending', async () => {
    const unmountResolvers: Array<() => void> = [];
    let unmountRequests = 0;
    let agentRequests = 0;
    let versionRequests = 0;
    let libraryRequests = 0;
    server.use(
      http.get('/api/agents/1', () => {
        agentRequests += 1;
        return ok(agentData);
      }),
      http.get('/api/agents/1/versions/1', () => {
        versionRequests += 1;
        return ok({
          ...versionData,
          environmentVariables: [{ id: 82, name: 'CACHE_HOST', description: 'Redis 集群地址', value: '**' }],
        });
      }),
      http.get('/api/repos', () => okPage([])),
      http.get('/api/skills', () => okPage([])),
      http.get('/api/memories', () => okPage([])),
      http.get('/api/sdlcs', () => okPage([])),
      http.get('/api/environment-variables', () => {
        libraryRequests += 1;
        return ok([{ id: 82, name: 'CACHE_HOST', description: 'Redis 集群地址', value: '**' }]);
      }),
      http.delete('/api/agents/1/environment-variables/82', async () => {
        unmountRequests += 1;
        await new Promise<void>(resolve => { unmountResolvers.push(resolve); });
        return ok(null);
      }),
    );

    renderPage();
    let row = (await screen.findByText('CACHE_HOST')).closest('tr') as HTMLElement;
    await userEvent.click(within(row).getByRole('button', { name: '解绑 CACHE_HOST' }));
    await userEvent.click(await screen.findByRole('button', { name: '确认解绑' }));
    await waitFor(() => expect(unmountRequests).toBe(1));

    act(() => {
      useAuthStore.getState().setCurrentWorkspace({ id: 2, name: 'Other', description: '' }, 'ADMIN');
      useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'O', description: '' }, 'READ_WRITE');
    });
    row = (await screen.findByText('CACHE_HOST')).closest('tr') as HTMLElement;
    const newRemoveButton = within(row).getByRole('button', { name: '解绑 CACHE_HOST' });
    await waitFor(() => expect(newRemoveButton).toBeEnabled());
    await userEvent.click(newRemoveButton);
    await userEvent.click(await screen.findByRole('button', { name: '确认解绑' }));
    await waitFor(() => expect(unmountRequests).toBe(2));
    const countsBeforeOldSuccess = { agentRequests, versionRequests, libraryRequests };

    act(() => unmountResolvers[0]());
    await waitFor(() => expect({ agentRequests, versionRequests, libraryRequests }).toEqual({
      agentRequests: countsBeforeOldSuccess.agentRequests + 1,
      versionRequests: countsBeforeOldSuccess.versionRequests + 1,
      libraryRequests: countsBeforeOldSuccess.libraryRequests + 1,
    }));

    expect(within(row).getByRole('button', { name: '解绑 CACHE_HOST' })).toBeDisabled();

    act(() => unmountResolvers[1]());
    await waitFor(() => expect(within(row).getByRole('button', { name: '解绑 CACHE_HOST' })).toBeEnabled());
  }, 15_000);

  it('ignores an old unmount failure after an ABA transition', async () => {
    let finishOldUnmount!: () => void;
    let unmountRequests = 0;
    server.use(
      http.get('/api/agents/1', () => ok(agentData)),
      http.get('/api/agents/1/versions/1', () => ok({
        ...versionData,
        environmentVariables: [{ id: 82, name: 'CACHE_HOST', description: 'Redis 集群地址', value: '**' }],
      })),
      http.get('/api/repos', () => okPage([])),
      http.get('/api/skills', () => okPage([])),
      http.get('/api/memories', () => okPage([])),
      http.get('/api/sdlcs', () => okPage([])),
      http.get('/api/environment-variables', () => ok([
        { id: 82, name: 'CACHE_HOST', description: 'Redis 集群地址', value: '**' },
      ])),
      http.delete('/api/agents/1/environment-variables/82', async () => {
        unmountRequests += 1;
        await new Promise<void>(resolve => { finishOldUnmount = resolve; });
        return HttpResponse.json({
          success: false,
          code: '14004',
          message: 'ABA 旧解绑失败',
          data: null,
          traceId: 'trace-aba-unmount',
        });
      }),
    );

    renderPage();
    const row = (await screen.findByText('CACHE_HOST')).closest('tr') as HTMLElement;
    await userEvent.click(within(row).getByRole('button', { name: '解绑 CACHE_HOST' }));
    await userEvent.click(await screen.findByRole('button', { name: '确认解绑' }));
    await waitFor(() => expect(unmountRequests).toBe(1));

    act(() => {
      useAuthStore.getState().setCurrentWorkspace({ id: 2, name: 'Other', description: '' }, 'ADMIN');
      useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'O', description: '' }, 'READ_WRITE');
    });
    await waitFor(() => expect(within(row).getByRole('button', { name: '解绑 CACHE_HOST' })).toBeEnabled());
    expect(screen.getByRole('button', { name: /保存草稿/ })).toBeDisabled();
    expect(screen.getByRole('button', { name: /提交审核/ })).toBeDisabled();

    act(() => finishOldUnmount());
    await waitFor(() => expect(screen.getByRole('button', { name: /保存草稿/ })).toBeEnabled());

    const card = screen.getByText('环境变量').closest('.aw-agent-sec') as HTMLElement;
    expect(within(card).queryByText('ABA 旧解绑失败')).not.toBeInTheDocument();
    expect(within(row).getByRole('button', { name: '解绑 CACHE_HOST' })).toBeEnabled();
  });

  it('reconciles a successful mount after READ_WRITE changes to ADMIN without stale modal effects', async () => {
    let finishMount!: () => void;
    let mounted = false;
    let libraryRequests = 0;
    server.use(
      http.get('/api/agents/1', () => ok(agentData)),
      http.get('/api/agents/1/versions/1', () => ok({
        ...versionData,
        environmentVariables: mounted
          ? [{ id: 82, name: 'CACHE_HOST', description: 'Redis 集群地址', value: '**' }]
          : [],
      })),
      http.get('/api/repos', () => okPage([])),
      http.get('/api/skills', () => okPage([])),
      http.get('/api/memories', () => okPage([])),
      http.get('/api/sdlcs', () => okPage([])),
      http.get('/api/environment-variables', () => {
        libraryRequests += 1;
        return ok([{ id: 82, name: 'CACHE_HOST', description: 'Redis 集群地址', value: '**' }]);
      }),
      http.post('/api/agents/1/environment-variables/82', async () => {
        await new Promise<void>(resolve => { finishMount = resolve; });
        mounted = true;
        return ok(null);
      }),
    );

    renderPage();
    await screen.findByText('环境变量');
    await userEvent.click(screen.getByRole('button', { name: /挂载环境变量/ }));
    const dialog = await screen.findByRole('dialog', { name: '挂载环境变量' });
    await userEvent.click(within(dialog).getByRole('combobox', { name: '选择环境变量' }));
    await userEvent.click(await screen.findByText(/CACHE_HOST.*Redis 集群地址/));
    await userEvent.click(within(dialog).getByRole('button', { name: /挂.*载/ }));

    act(() => useAuthStore.getState().setAccessLevel('ADMIN'));
    await waitFor(() => expect(screen.queryByRole('dialog', { name: '挂载环境变量' })).not.toBeInTheDocument());
    act(() => finishMount());

    expect(await screen.findByText('CACHE_HOST')).toBeInTheDocument();
    expect(libraryRequests).toBe(2);
    expect(screen.queryByRole('dialog', { name: '挂载环境变量' })).not.toBeInTheDocument();
  });

  it('reconciles a successful unmount after ADMIN is downgraded to READ_ONLY', async () => {
    let finishUnmount!: () => void;
    let mounted = true;
    useAuthStore.getState().setAccessLevel('ADMIN');
    server.use(
      http.get('/api/agents/1', () => ok(agentData)),
      http.get('/api/agents/1/versions/1', () => ok({
        ...versionData,
        environmentVariables: mounted
          ? [{ id: 82, name: 'CACHE_HOST', description: 'Redis 集群地址', value: '**' }]
          : [],
      })),
      http.get('/api/repos', () => okPage([])),
      http.get('/api/skills', () => okPage([])),
      http.get('/api/memories', () => okPage([])),
      http.get('/api/sdlcs', () => okPage([])),
      http.get('/api/environment-variables', () => ok([
        { id: 82, name: 'CACHE_HOST', description: 'Redis 集群地址', value: '**' },
      ])),
      http.delete('/api/agents/1/environment-variables/82', async () => {
        await new Promise<void>(resolve => { finishUnmount = resolve; });
        mounted = false;
        return ok(null);
      }),
    );

    renderPage();
    const row = (await screen.findByText('CACHE_HOST')).closest('tr') as HTMLElement;
    await userEvent.click(within(row).getByRole('button', { name: '解绑 CACHE_HOST' }));
    await userEvent.click(await screen.findByRole('button', { name: '确认解绑' }));

    act(() => useAuthStore.getState().setAccessLevel('READ_ONLY'));
    act(() => finishUnmount());

    await waitFor(() => expect(screen.queryByText('CACHE_HOST')).not.toBeInTheDocument());
    expect(screen.getByText('暂无已挂载的环境变量')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /挂载环境变量/ })).not.toBeInTheDocument();
  });

  it('blocks save and submit for pending mount scope across A to B to A, but not in workspace B', async () => {
    let finishMount!: () => void;
    let configRequests = 0;
    let submitRequests = 0;
    server.use(
      http.get('/api/agents/1', () => ok(agentData)),
      http.get('/api/agents/1/versions/1', () => ok({ ...versionData, environmentVariables: [] })),
      http.get('/api/repos', () => okPage([])),
      http.get('/api/skills', () => okPage([])),
      http.get('/api/memories', () => okPage([])),
      http.get('/api/sdlcs', () => okPage([])),
      http.get('/api/environment-variables', () => ok([
        { id: 82, name: 'CACHE_HOST', description: 'Redis 集群地址', value: '**' },
      ])),
      http.post('/api/agents/1/environment-variables/82', async () => {
        await new Promise<void>(resolve => { finishMount = resolve; });
        return ok(null);
      }),
      http.put('/api/agents/1/config', () => {
        configRequests += 1;
        return ok(versionData);
      }),
      http.post('/api/agents/1/submit', () => {
        submitRequests += 1;
        return ok(agentData);
      }),
    );

    renderPage();
    await screen.findByText('环境变量');
    fireEvent.click(screen.getByRole('button', { name: /挂载环境变量/ }));
    const dialog = await screen.findByRole('dialog', { name: '挂载环境变量' });
    fireEvent.mouseDown(within(dialog).getByRole('combobox', { name: '选择环境变量' }));
    fireEvent.click(await screen.findByText(/CACHE_HOST.*Redis 集群地址/));
    fireEvent.click(within(dialog).getByRole('button', { name: /挂.*载/ }));

    const save = screen.getByRole('button', { name: /保存草稿/ });
    const submit = screen.getByRole('button', { name: /提交审核/ });
    await waitFor(() => expect(save).toBeDisabled());
    expect(submit).toBeDisabled();
    save.removeAttribute('disabled');
    submit.removeAttribute('disabled');
    fireEvent.click(save);
    fireEvent.click(submit);
    expect(configRequests).toBe(0);
    expect(submitRequests).toBe(0);

    act(() => {
      useAuthStore.getState().setCurrentWorkspace({ id: 2, name: 'Other', description: '' }, 'READ_WRITE');
    });
    await waitFor(() => expect(screen.getByRole('button', { name: /保存草稿/ })).toBeEnabled());
    expect(screen.getByRole('button', { name: /提交审核/ })).toBeEnabled();

    act(() => {
      useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'O', description: '' }, 'READ_WRITE');
    });
    await waitFor(() => expect(screen.getByRole('button', { name: /保存草稿/ })).toBeDisabled());
    expect(screen.getByRole('button', { name: /提交审核/ })).toBeDisabled();

    await act(async () => finishMount());
    await waitFor(() => expect(screen.getByRole('button', { name: /保存草稿/ })).toBeEnabled());
    expect(screen.getByRole('button', { name: /提交审核/ })).toBeEnabled();
  }, 15_000);

  it('blocks save and submit while an unmount request is pending', async () => {
    let finishUnmount!: () => void;
    let configRequests = 0;
    let submitRequests = 0;
    server.use(
      http.get('/api/agents/1', () => ok(agentData)),
      http.get('/api/agents/1/versions/1', () => ok({
        ...versionData,
        environmentVariables: [{ id: 82, name: 'CACHE_HOST', description: 'Redis 集群地址', value: '**' }],
      })),
      http.get('/api/repos', () => okPage([])),
      http.get('/api/skills', () => okPage([])),
      http.get('/api/memories', () => okPage([])),
      http.get('/api/sdlcs', () => okPage([])),
      http.delete('/api/agents/1/environment-variables/82', async () => {
        await new Promise<void>(resolve => { finishUnmount = resolve; });
        return ok(null);
      }),
      http.put('/api/agents/1/config', () => {
        configRequests += 1;
        return ok(versionData);
      }),
      http.post('/api/agents/1/submit', () => {
        submitRequests += 1;
        return ok(agentData);
      }),
    );

    renderPage();
    const row = (await screen.findByText('CACHE_HOST')).closest('tr') as HTMLElement;
    await userEvent.click(within(row).getByRole('button', { name: '解绑 CACHE_HOST' }));
    await userEvent.click(await screen.findByRole('button', { name: '确认解绑' }));

    const save = screen.getByRole('button', { name: /保存草稿/ });
    const submit = screen.getByRole('button', { name: /提交审核/ });
    await waitFor(() => expect(save).toBeDisabled());
    expect(submit).toBeDisabled();
    save.removeAttribute('disabled');
    submit.removeAttribute('disabled');
    await userEvent.click(save);
    await userEvent.click(submit);
    expect(configRequests).toBe(0);
    expect(submitRequests).toBe(0);

    act(() => finishUnmount());
    await waitFor(() => expect(screen.getByRole('button', { name: /保存草稿/ })).toBeEnabled());
    expect(screen.getByRole('button', { name: /提交审核/ })).toBeEnabled();
  });

  it('shows environment binding loading state until the editing version is known', async () => {
    let finishVersion!: () => void;
    let mountRequests = 0;
    server.use(
      http.get('/api/agents/1', () => ok(agentData)),
      http.get('/api/agents/1/versions/1', async () => {
        await new Promise<void>(resolve => { finishVersion = resolve; });
        return ok({ ...versionData, environmentVariables: [] });
      }),
      http.get('/api/repos', () => okPage([])),
      http.get('/api/skills', () => okPage([])),
      http.get('/api/memories', () => okPage([])),
      http.get('/api/sdlcs', () => okPage([])),
      http.get('/api/environment-variables', () => ok([
        { id: 82, name: 'CACHE_HOST', description: 'Redis 集群地址', value: '**' },
      ])),
      http.post('/api/agents/1/environment-variables/82', () => {
        mountRequests += 1;
        return ok(null);
      }),
    );

    renderPage();
    const card = (await screen.findByText('环境变量')).closest('.aw-agent-sec') as HTMLElement;
    expect(within(card).getByText('正在加载环境变量挂载...')).toBeInTheDocument();
    expect(within(card).queryByText('暂无已挂载的环境变量')).not.toBeInTheDocument();
    expect(within(card).getByRole('button', { name: /挂载环境变量/ })).toBeDisabled();
    expect(mountRequests).toBe(0);

    act(() => finishVersion());
    expect(await within(card).findByText('暂无已挂载的环境变量')).toBeInTheDocument();
    expect(within(card).getByRole('button', { name: /挂载环境变量/ })).toBeEnabled();
  });

  it('shows version loading failure with retry and never exposes a false empty selector', async () => {
    let versionRequests = 0;
    let mountRequests = 0;
    server.use(
      http.get('/api/agents/1', () => ok(agentData)),
      http.get('/api/agents/1/versions/1', () => {
        versionRequests += 1;
        if (versionRequests === 1) {
          return HttpResponse.json({
            success: false,
            code: '15000',
            message: '版本详情暂时不可用',
            data: null,
            traceId: 'trace-version-load',
          });
        }
        return ok({ ...versionData, environmentVariables: [] });
      }),
      http.get('/api/repos', () => okPage([])),
      http.get('/api/skills', () => okPage([])),
      http.get('/api/memories', () => okPage([])),
      http.get('/api/sdlcs', () => okPage([])),
      http.get('/api/environment-variables', () => ok([
        { id: 82, name: 'CACHE_HOST', description: 'Redis 集群地址', value: '**' },
      ])),
      http.post('/api/agents/1/environment-variables/82', () => {
        mountRequests += 1;
        return ok(null);
      }),
    );

    renderPage();
    const card = (await screen.findByText('环境变量')).closest('.aw-agent-sec') as HTMLElement;
    expect(await within(card).findByText('环境变量挂载加载失败')).toBeInTheDocument();
    expect(within(card).getByText('版本详情暂时不可用')).toBeInTheDocument();
    expect(within(card).queryByText('暂无已挂载的环境变量')).not.toBeInTheDocument();
    expect(within(card).getByRole('button', { name: /挂载环境变量/ })).toBeDisabled();
    expect(mountRequests).toBe(0);

    await userEvent.click(within(card).getByRole('button', { name: /重.*试/ }));
    expect(await within(card).findByText('暂无已挂载的环境变量')).toBeInTheDocument();
    expect(within(card).queryByText('环境变量挂载加载失败')).not.toBeInTheDocument();
    expect(within(card).getByRole('button', { name: /挂载环境变量/ })).toBeEnabled();
  });

  it('clears the environment selector when workspace or access changes', async () => {
    server.use(
      http.get('/api/agents/1', () => ok(agentData)),
      http.get('/api/agents/1/versions/1', () => ok({ ...versionData, environmentVariables: [] })),
      http.get('/api/repos', () => okPage([])),
      http.get('/api/skills', () => okPage([])),
      http.get('/api/memories', () => okPage([])),
      http.get('/api/sdlcs', () => okPage([])),
      http.get('/api/environment-variables', () => ok([
        { id: 82, name: 'CACHE_HOST', description: 'Redis 集群地址', value: '**' },
      ])),
    );

    renderPage();
    await screen.findByText('环境变量');
    await userEvent.click(screen.getByRole('button', { name: /挂载环境变量/ }));
    expect(await screen.findByRole('dialog', { name: '挂载环境变量' })).toBeInTheDocument();

    act(() => {
      useAuthStore.getState().setCurrentWorkspace({ id: 2, name: 'Other', description: '' }, 'READ_ONLY');
    });

    await waitFor(() => expect(screen.queryByRole('dialog', { name: '挂载环境变量' })).not.toBeInTheDocument());
    expect(screen.queryByRole('button', { name: '挂载环境变量' })).not.toBeInTheDocument();
  });

  it('marks published bindings separately from draft-pending bindings and offers a publish entry', async () => {
    server.use(
      http.get('/api/agents/1', () => ok({
        ...agentData,
        status: 'ONLINE',
        onlineVersionId: 5,
        editingVersionId: 6,
        latestVersionNo: 2,
        hasDraft: true,
        draftVersionNo: 2,
        environmentVariables: [{ id: 81, name: 'API_TOKEN', description: '服务调用凭证', value: '**' }],
      })),
      http.get('/api/agents/1/versions/2', () => ok({
        ...versionData,
        versionNo: 2,
        status: 'DRAFT',
        environmentVariables: [
          { id: 81, name: 'API_TOKEN', description: '服务调用凭证', value: '**' },
          { id: 82, name: 'CACHE_HOST', description: 'Redis 集群地址', value: '**' },
        ],
      })),
      http.get('/api/repos', () => okPage([])),
      http.get('/api/skills', () => okPage([])),
      http.get('/api/memories', () => okPage([])),
      http.get('/api/sdlcs', () => okPage([])),
      http.get('/api/environment-variables', () => ok([
        { id: 81, name: 'API_TOKEN', description: '服务调用凭证', value: '**' },
        { id: 82, name: 'CACHE_HOST', description: 'Redis 集群地址', value: '**' },
      ])),
    );

    renderPage();
    const card = (await screen.findByText('环境变量')).closest('.aw-agent-sec') as HTMLElement;

    expect(await within(card).findByText('CACHE_HOST')).toBeInTheDocument();
    const publishedRow = within(card).getByText('API_TOKEN').closest('tr') as HTMLElement;
    const pendingRow = within(card).getByText('CACHE_HOST').closest('tr') as HTMLElement;
    expect(within(publishedRow).getByText('已发布')).toBeInTheDocument();
    expect(within(pendingRow).getByText('待发布')).toBeInTheDocument();
    expect(within(card).getByText('存在未发布的环境变量绑定变更')).toBeInTheDocument();
    expect(within(card).getByText(/当前版本 v2 尚未发布/)).toBeInTheDocument();
    expect(within(card).getByRole('button', { name: '提交发布' })).toBeInTheDocument();
  });

  it('confirms draft persistence after mounting and unmounting environment bindings', async () => {
    let mounted = false;
    server.use(
      http.get('/api/agents/1', () => ok(agentData)),
      http.get('/api/agents/1/versions/1', () => ok({
        ...versionData,
        environmentVariables: mounted
          ? [{ id: 82, name: 'CACHE_HOST', description: 'Redis 集群地址', value: '**' }]
          : [],
      })),
      http.get('/api/repos', () => okPage([])),
      http.get('/api/skills', () => okPage([])),
      http.get('/api/memories', () => okPage([])),
      http.get('/api/sdlcs', () => okPage([])),
      http.get('/api/environment-variables', () => ok([
        { id: 82, name: 'CACHE_HOST', description: 'Redis 集群地址', value: '**' },
      ])),
      http.post('/api/agents/1/environment-variables/82', () => {
        mounted = true;
        return ok(null);
      }),
      http.delete('/api/agents/1/environment-variables/82', () => {
        mounted = false;
        return ok(null);
      }),
    );

    renderPage();
    await screen.findByText('环境变量');
    await userEvent.click(screen.getByRole('button', { name: /挂载环境变量/ }));
    const dialog = await screen.findByRole('dialog', { name: '挂载环境变量' });
    await userEvent.click(within(dialog).getByRole('combobox', { name: '选择环境变量' }));
    await userEvent.click(await screen.findByText(/CACHE_HOST.*Redis 集群地址/));
    await userEvent.click(within(dialog).getByRole('button', { name: /挂.*载/ }));

    expect(await screen.findByText('已保存到草稿，发布后生效')).toBeInTheDocument();

    const row = (await screen.findByText('CACHE_HOST')).closest('tr') as HTMLElement;
    await userEvent.click(within(row).getByRole('button', { name: '解绑 CACHE_HOST' }));
    await userEvent.click(await screen.findByRole('button', { name: '确认解绑' }));

    expect(await screen.findByText('已从草稿解绑，发布后生效')).toBeInTheDocument();
  });

  it('marks pending-review bindings as unpublished without offering a duplicate submit', async () => {
    server.use(
      http.get('/api/agents/1', () => ok({
        ...agentData,
        status: 'PENDING_REVIEW',
        onlineVersionId: null,
        editingVersionId: null,
        latestVersionNo: 1,
        environmentVariables: [{ id: 81, name: 'API_TOKEN', description: '服务调用凭证', value: '**' }],
      })),
      http.get('/api/agents/1/versions/1', () => ok({
        ...versionData,
        status: 'PENDING_REVIEW',
        environmentVariables: [{ id: 81, name: 'API_TOKEN', description: '服务调用凭证', value: '**' }],
      })),
      http.get('/api/repos', () => okPage([])),
      http.get('/api/skills', () => okPage([])),
      http.get('/api/memories', () => okPage([])),
      http.get('/api/sdlcs', () => okPage([])),
      http.get('/api/environment-variables', () => ok([
        { id: 81, name: 'API_TOKEN', description: '服务调用凭证', value: '**' },
      ])),
    );

    renderPage();
    const card = (await screen.findByText('环境变量')).closest('.aw-agent-sec') as HTMLElement;

    expect(await within(card).findByText('API_TOKEN')).toBeInTheDocument();
    expect(within(card).getByText('待发布')).toBeInTheDocument();
    expect(within(card).queryByText('已发布')).not.toBeInTheDocument();
    expect(within(card).getByText('存在未发布的环境变量绑定变更')).toBeInTheDocument();
    expect(within(card).getByText(/正在审核/)).toBeInTheDocument();
    expect(within(card).queryByRole('button', { name: '提交发布' })).not.toBeInTheDocument();
  });

  it('triggers the review submission flow from the unpublished-binding warning', async () => {
    let configUpdates = 0;
    let submitted = 0;
    server.use(
      http.get('/api/agents/1', () => ok({
        ...agentData,
        status: 'ONLINE',
        onlineVersionId: 5,
        editingVersionId: 6,
        latestVersionNo: 2,
        hasDraft: true,
        draftVersionNo: 2,
        environmentVariables: [{ id: 81, name: 'API_TOKEN', description: '服务调用凭证', value: '**' }],
      })),
      http.get('/api/agents/1/versions/2', () => ok({
        ...versionData,
        versionNo: 2,
        status: 'DRAFT',
        environmentVariables: [
          { id: 81, name: 'API_TOKEN', description: '服务调用凭证', value: '**' },
          { id: 82, name: 'CACHE_HOST', description: 'Redis 集群地址', value: '**' },
        ],
      })),
      http.put('/api/agents/1/config', () => {
        configUpdates += 1;
        return ok(versionData);
      }),
      http.post('/api/agents/1/submit', () => {
        submitted += 1;
        return ok({ ...agentData, status: 'PENDING_REVIEW' });
      }),
      http.get('/api/repos', () => okPage([])),
      http.get('/api/skills', () => okPage([])),
      http.get('/api/memories', () => okPage([])),
      http.get('/api/sdlcs', () => okPage([])),
      http.get('/api/environment-variables', () => ok([
        { id: 81, name: 'API_TOKEN', description: '服务调用凭证', value: '**' },
        { id: 82, name: 'CACHE_HOST', description: 'Redis 集群地址', value: '**' },
      ])),
    );

    renderPage();
    const card = (await screen.findByText('环境变量')).closest('.aw-agent-sec') as HTMLElement;
    await userEvent.click(await within(card).findByRole('button', { name: '提交发布' }));

    expect(await screen.findByLabelText('提交说明')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: '确认提交' }));

    await waitFor(() => expect(submitted).toBe(1));
    expect(configUpdates).toBe(1);
  });
});


describe('AgentEditPage capability deep link', () => {
  const originalScrollIntoView = Element.prototype.scrollIntoView;

  beforeEach(() => {
    useAuthStore.getState().clear();
    useAuthStore.getState().setCurrentWorkspace({ id: 10002, name: '主空间', description: '' }, 'READ_WRITE');
    Element.prototype.scrollIntoView = vi.fn();
    server.use(
      http.get('/api/repos', () => okPage([])),
      http.get('/api/skills', () => okPage([{ id: 42, name: '同名能力', type: 'SKILL', version: 1 }])),
      http.get('/api/sdlcs', () => okPage([])),
      http.get('/api/environment-variables', () => ok([])),
      http.get('/api/memories', () => okPage([])),
    );
  });

  afterEach(() => {
    cleanup();
    vi.restoreAllMocks();
    Element.prototype.scrollIntoView = originalScrollIntoView;
    useAuthStore.getState().clear();
  });

  function renderDeepLink(search = '?workspaceId=10002&skillId=9999#capability') {
    const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    return render(
      <QueryClientProvider client={queryClient}>
        <MemoryRouter initialEntries={[`/agents/1/edit${search}`]}>
          <Routes>
            <Route path="/agents/:id/edit" element={<DisplayModeProvider><AgentEditPage /></DisplayModeProvider>} />
          </Routes>
        </MemoryRouter>
      </QueryClientProvider>,
    );
  }

  function versionDetail(overrides: Record<string, unknown> = {}) {
    return {
      id: 24,
      agentId: 1,
      versionNo: 4,
      status: 'DRAFT',
      roleName: '前端开发',
      roleCode: 'FE_DEV',
      businessBackground: '业务背景',
      responsibilities: '负责前端',
      sdlcId: null,
      identityJson: null,
      reviewerId: null,
      reviewComment: null,
      reviewedAt: null,
      version: 1,
      gmtCreate: '2026-07-01',
      repoPerms: [],
      environmentVariables: [],
      skills: [],
      ...overrides,
    };
  }

  const baseAgent = {
    id: 1, name: 'Alpha', avatarUrl: null, status: 'DRAFT',
    onlineVersionId: 23, editingVersionId: 24, latestVersionNo: 5,
    version: 2, gmtCreate: '2026-07-01',
  };

  const versionSummaries = [
    { id: 23, versionNo: 3, status: 'APPROVED', roleName: '前端开发', gmtCreate: '2026-07-01' },
    { id: 24, versionNo: 4, status: 'DRAFT', roleName: '前端开发', gmtCreate: '2026-07-02' },
    { id: 25, versionNo: 5, status: 'DRAFT', roleName: '前端开发', gmtCreate: '2026-07-03' },
  ];

  async function confirmRemovePopconfirm() {
    const title = await screen.findByText('确认移除?');
    const popup = title.closest('.ant-popconfirm') as HTMLElement;
    await userEvent.click(popup.querySelector('.ant-popconfirm-buttons .ant-btn-primary') as HTMLElement);
  }

  async function cancelRemovePopconfirm() {
    const title = await screen.findByText('确认移除?');
    const popup = title.closest('.ant-popconfirm') as HTMLElement;
    const primary = popup.querySelector('.ant-popconfirm-buttons .ant-btn-primary');
    const cancel = Array.from(popup.querySelectorAll('.ant-popconfirm-buttons button'))
      .find((button) => button !== primary) as HTMLElement;
    await userEvent.click(cancel);
  }

  it('targets the editing version, highlights by skill id, and removes only the target draft binding', async () => {
    let bound = true;
    const requestedVersions: string[] = [];
    const writes: string[] = [];
    const removedSkills: string[] = [];
    let refCalls = 0;
    server.use(
      http.get('/api/agents/1', () => ok(baseAgent)),
      http.get('/api/agents/1/versions', () => okPage(versionSummaries)),
      http.get('/api/agents/1/versions/:versionNo', ({ params }) => {
        requestedVersions.push(String(params.versionNo));
        if (String(params.versionNo) === '4') {
          return ok(versionDetail({
            skills: bound
              ? [
                { skillId: 9999, skillName: '服务端目标能力' },
                { skillId: 77, skillName: '服务端目标能力' },
              ]
              : [{ skillId: 77, skillName: '服务端目标能力' }],
          }));
        }
        return ok(versionDetail({ id: 25, versionNo: 5, skills: [{ skillId: 888, skillName: '最新草稿能力' }] }));
      }),
      http.get('/api/skills/9999/references', () => {
        refCalls += 1;
        return ok({
          skillId: '9999',
          agentCount: 1,
          agents: [{
            agentId: '1',
            agentName: 'Alpha',
            editingStatus: 'DRAFT',
            references: bound
              ? [{ source: 'ONLINE', versionNo: 3 }, { source: 'DRAFT', versionNo: 4 }]
              : [{ source: 'ONLINE', versionNo: 3 }],
          }],
        });
      }),
      http.delete('/api/agents/1/skills/:skillId', ({ params }) => {
        removedSkills.push(String(params.skillId));
        writes.push(`DELETE /api/agents/1/skills/${params.skillId}`);
        bound = false;
        return ok(null);
      }),
      http.put('/api/agents/1/config', () => {
        writes.push('PUT config');
        return ok(versionDetail());
      }),
      http.post('/api/agents/1/skills', () => {
        writes.push('POST skills');
        return ok(null);
      }),
      http.post('/api/agents/1/submit', () => {
        writes.push('POST submit');
        return ok(baseAgent);
      }),
    );

    renderDeepLink();
    await screen.findByText(/编辑配置/);

    await waitFor(() => expect(requestedVersions).toContain('4'));
    expect(requestedVersions).not.toContain('5');
    const capability = document.querySelector('[data-sec="capability"]') as HTMLElement;
    await waitFor(() => expect(capability.querySelector('.focused-skill')).not.toBeNull());
    const focusedRows = capability.querySelectorAll('.focused-skill');
    expect(focusedRows).toHaveLength(1);
    expect(focusedRows[0]).toHaveTextContent('服务端目标能力');
    expect(within(focusedRows[0] as HTMLElement).getByRole('button', { name: '移除 服务端目标能力 能力' })).toBeInTheDocument();
    await waitFor(() => expect(document.activeElement).toBe(capability));
    expect(Element.prototype.scrollIntoView).toHaveBeenCalled();
    await screen.findByText('移除只会更新草稿。提交审核并通过后，在线版本才会解除引用。');
    expect(writes).toEqual([]);
    expect(refCalls).toBe(1);

    const targetRow = capability.querySelector('.focused-skill') as HTMLElement;
    await userEvent.click(within(targetRow).getByRole('button', { name: '移除 服务端目标能力 能力' }));
    await confirmRemovePopconfirm();

    await waitFor(() => expect(removedSkills).toEqual(['9999']));
    expect(writes).toEqual(['DELETE /api/agents/1/skills/9999']);
    await screen.findByText('草稿已解绑。请提交审核，审核通过后回原标签页刷新引用。');
    await waitFor(() => expect(capability.querySelector('.focused-skill')).toBeNull());
    expect(within(capability).getByText('服务端目标能力')).toBeInTheDocument();
    expect(removedSkills).toEqual(['9999']);
  });

  it('finds the online version beyond the first page and stops once matched without creating a draft', async () => {
    const pages: number[] = [];
    const requestedVersions: string[] = [];
    const writes: string[] = [];
    server.use(
      http.get('/api/agents/1', () => ok({
        ...baseAgent, onlineVersionId: 23, editingVersionId: null, latestVersionNo: 5,
      })),
      http.get('/api/agents/1/versions', ({ request }) => {
        const params = new URL(request.url).searchParams;
        const page = Number(params.get('page'));
        pages.push(page);
        // The server can cap the requested page size. Stop before the unrelated third page.
        const list = page === 1 ? [versionSummaries[2]] : [versionSummaries[0]];
        return ok({ list, total: 3, pageNum: page, pageSize: 1 });
      }),
      http.get('/api/agents/1/versions/:versionNo', ({ params }) => {
        requestedVersions.push(String(params.versionNo));
        if (String(params.versionNo) === '3') {
          return ok(versionDetail({
            id: 23, versionNo: 3, status: 'APPROVED',
            skills: [{ skillId: 9999, skillName: '在线目标能力' }],
          }));
        }
        return ok(versionDetail({ id: 25, versionNo: 5, skills: [] }));
      }),
      http.get('/api/skills/9999/references', () => ok({
        skillId: '9999',
        agentCount: 1,
        agents: [{
          agentId: '1', agentName: 'Alpha', editingStatus: null,
          references: [{ source: 'ONLINE', versionNo: 3 }],
        }],
      })),
      http.put('/api/agents/1/config', () => {
        writes.push('PUT config');
        return ok(versionDetail());
      }),
      http.post('/api/agents/1/skills', () => {
        writes.push('POST skills');
        return ok(null);
      }),
    );

    renderDeepLink();
    await screen.findByText(/编辑配置/);
    await screen.findByText('请确认移除高亮的能力，完成后回原标签页刷新引用。');
    await waitFor(() => expect(requestedVersions).toContain('3'));
    expect(pages).toEqual([1, 2]);
    expect(requestedVersions).not.toContain('5');
    expect(writes).toEqual([]);
    const capability = document.querySelector('[data-sec="capability"]') as HTMLElement;
    const focused = capability.querySelector('.focused-skill') as HTMLElement;
    expect(focused).toHaveTextContent('在线目标能力');
  });

  it.each(['desktop', 'mobile'])('blocks writes and hides removal while the editing version is pending review on %s', async (mode) => {
    if (mode === 'mobile') vi.spyOn(navigator, 'userAgent', 'get').mockReturnValue('Mozilla/5.0 (iPhone) Mobile');
    const writes: string[] = [];
    server.use(
      http.get('/api/agents/1', () => ok(baseAgent)),
      http.get('/api/agents/1/versions', () => okPage(versionSummaries)),
      http.get('/api/agents/1/versions/4', () => ok(versionDetail({
        status: 'PENDING_REVIEW',
        skills: [{ skillId: 9999, skillName: '待审目标能力' }],
      }))),
      http.get('/api/skills/9999/references', () => ok({
        skillId: '9999',
        agentCount: 1,
        agents: [{
          agentId: '1', agentName: 'Alpha', editingStatus: 'PENDING_REVIEW',
          references: [{ source: 'ONLINE', versionNo: 3 }, { source: 'PENDING_REVIEW', versionNo: 4 }],
        }],
      })),
      http.put('/api/agents/1/config', () => {
        writes.push('PUT config');
        return ok(versionDetail());
      }),
      http.post('/api/agents/1/submit', () => {
        writes.push('POST submit');
        return ok(baseAgent);
      }),
    );

    renderDeepLink();
    if (mode === 'mobile') await screen.findByText(/名称和头像保存后立即生效/);
    else await screen.findByText(/编辑配置/);
    await screen.findByText('当前版本正在审核中，请等待审核结果，暂不可修改。');
    expect(screen.queryByRole('button', { name: /移除 .* 能力/ })).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: /保存草稿/ })).toBeDisabled();
    expect(screen.getByRole('button', { name: /提交审核/ })).toBeDisabled();
    expect(screen.getByRole('button', { name: /添加能力/ })).toBeDisabled();
    expect(writes).toEqual([]);
    expect(document.querySelector('[data-sec="capability"]')).toHaveTextContent('请等待审核结果');
  });

  it('stops writable guidance when the agent domain is read-only and names who to contact', async () => {
    const writes: string[] = [];
    useAuthStore.getState().setReadOnlyDomains(['AGENT']);
    server.use(
      http.get('/api/agents/1', () => ok(baseAgent)),
      http.get('/api/agents/1/versions', () => okPage(versionSummaries)),
      http.get('/api/agents/1/versions/4', () => ok(versionDetail({
        skills: [{ skillId: 9999, skillName: '目标能力' }],
      }))),
      http.get('/api/skills/9999/references', () => ok({
        skillId: '9999',
        agentCount: 1,
        agents: [{
          agentId: '1', agentName: 'Alpha', editingStatus: 'DRAFT',
          references: [{ source: 'DRAFT', versionNo: 4 }],
        }],
      })),
      http.delete('/api/agents/1/skills/9999', () => {
        writes.push('DELETE skill');
        return ok(null);
      }),
    );

    renderDeepLink();
    await screen.findByText(/编辑配置/);
    await screen.findByText('当前角色对数字员工仅只读，无法解绑能力。请联系有权限的成员处理。');
    expect(screen.queryByRole('button', { name: /移除 .* 能力/ })).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: /保存草稿/ })).toBeDisabled();
    expect(screen.getByRole('button', { name: /提交审核/ })).toBeDisabled();
    expect(writes).toEqual([]);
  });

  it('stops writable guidance when the account lost read-write permission', async () => {
    const writes: string[] = [];
    useAuthStore.getState().setAccessLevel('READ_ONLY');
    server.use(
      http.get('/api/agents/1', () => ok(baseAgent)),
      http.get('/api/agents/1/versions', () => okPage(versionSummaries)),
      http.get('/api/agents/1/versions/4', () => ok(versionDetail({
        skills: [{ skillId: 9999, skillName: '目标能力' }],
      }))),
      http.get('/api/skills/9999/references', () => ok({
        skillId: '9999',
        agentCount: 1,
        agents: [{
          agentId: '1', agentName: 'Alpha', editingStatus: 'DRAFT',
          references: [{ source: 'DRAFT', versionNo: 4 }],
        }],
      })),
      http.delete('/api/agents/1/skills/9999', () => {
        writes.push('DELETE skill');
        return ok(null);
      }),
    );

    renderDeepLink();
    await screen.findByText(/编辑配置/);
    await screen.findByText('当前账号为只读权限，无法解绑能力。请返回原页刷新或联系有权限的成员。');
    expect(screen.queryByRole('button', { name: /移除 .* 能力/ })).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: /保存草稿/ })).toBeDisabled();
    expect(writes).toEqual([]);
  });

  it('confirms an unbound draft through latest references instead of showing a false highlight', async () => {
    const writes: string[] = [];
    let refsCalls = 0;
    server.use(
      http.get('/api/agents/1', () => ok(baseAgent)),
      http.get('/api/agents/1/versions', () => okPage(versionSummaries)),
      http.get('/api/agents/1/versions/4', () => ok(versionDetail({
        skills: [{ skillId: 77, skillName: '其他能力' }],
      }))),
      http.get('/api/skills/9999/references', () => {
        refsCalls += 1;
        return ok({
          skillId: '9999',
          agentCount: 1,
          agents: [{
            agentId: '1', agentName: 'Alpha', editingStatus: 'DRAFT',
            references: [{ source: 'ONLINE', versionNo: 3 }],
          }],
        });
      }),
      http.put('/api/agents/1/config', () => {
        writes.push('PUT config');
        return ok(versionDetail());
      }),
    );

    renderDeepLink();
    await screen.findByText(/编辑配置/);
    await screen.findByText('草稿已解绑。请提交审核，审核通过后回原标签页刷新引用。');
    expect(refsCalls).toBe(1);
    expect(document.querySelector('.focused-skill')).toBeNull();
    expect(screen.getByRole('button', { name: /提交审核/ })).toBeEnabled();
    expect(writes).toEqual([]);
  });

  it('does not treat a references query failure as removed and recovers on retry', async () => {
    let failReferences = true;
    let refsCalls = 0;
    server.use(
      http.get('/api/agents/1', () => ok(baseAgent)),
      http.get('/api/agents/1/versions', () => okPage(versionSummaries)),
      http.get('/api/agents/1/versions/4', () => ok(versionDetail({
        skills: [{ skillId: 77, skillName: '其他能力' }],
      }))),
      http.get('/api/skills/9999/references', () => {
        refsCalls += 1;
        if (failReferences) {
          return HttpResponse.json({
            success: false, code: '10000', message: '引用查询暂不可用', traceId: null, data: null,
          });
        }
        return ok({ skillId: '9999', agentCount: 0, agents: [] });
      }),
    );

    renderDeepLink();
    await screen.findByText(/编辑配置/);
    await screen.findByText('无法确认最新引用状态，请刷新重试。');
    expect(screen.queryByText('目标能力已从当前配置中移除，请回原标签页刷新引用。')).not.toBeInTheDocument();
    expect(document.querySelector('.focused-skill')).toBeNull();
    expect(refsCalls).toBe(1);

    failReferences = false;
    await userEvent.click(within(document.querySelector('[data-sec="capability"]') as HTMLElement).getByRole('button', { name: /重\s*试/ }));
    await screen.findByText('目标能力已从当前配置中移除，请回原标签页刷新引用。');
    expect(refsCalls).toBe(2);
  });

  it('stops guidance on version failure and recovers when retried', async () => {
    const requestedVersions: string[] = [];
    const writes: string[] = [];
    let failVersion = true;
    server.use(
      http.get('/api/agents/1', () => ok(baseAgent)),
      http.get('/api/agents/1/versions', () => okPage(versionSummaries)),
      http.get('/api/agents/1/versions/:versionNo', ({ params }) => {
        requestedVersions.push(String(params.versionNo));
        if (failVersion) {
          return HttpResponse.json({
            success: false, code: '10000', message: '版本加载失败', traceId: null, data: null,
          });
        }
        return ok(versionDetail({ skills: [{ skillId: 9999, skillName: '恢复后的目标能力' }] }));
      }),
      http.get('/api/skills/9999/references', () => ok({
        skillId: '9999',
        agentCount: 1,
        agents: [{
          agentId: '1', agentName: 'Alpha', editingStatus: 'DRAFT',
          references: [{ source: 'DRAFT', versionNo: 4 }],
        }],
      })),
      http.put('/api/agents/1/config', () => {
        writes.push('PUT config');
        return ok(versionDetail());
      }),
    );

    renderDeepLink();
    await screen.findByText(/编辑配置/);
    await screen.findByText('版本信息加载失败，无法定位目标能力。请返回原页刷新后重试。');
    expect(requestedVersions).toContain('4');
    expect(requestedVersions).not.toContain('5');
    expect(screen.queryByRole('button', { name: /移除 .* 能力/ })).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: /保存草稿/ })).toBeDisabled();
    expect(writes).toEqual([]);
    expect(document.querySelector('.focused-skill')).toBeNull();

    failVersion = false;
    await userEvent.click(within(document.querySelector('[data-sec="capability"]') as HTMLElement).getByRole('button', { name: /重\s*试/ }));
    await screen.findByText('请确认移除高亮的能力，完成后回原标签页刷新引用。');
    expect(document.querySelector('.focused-skill')).toHaveTextContent('恢复后的目标能力');
  });

  it('retries after a later version page fails without selecting the online version', async () => {
    let failList = true;
    const pages: number[] = [];
    server.use(
      http.get('/api/agents/1', () => ok(baseAgent)),
      http.get('/api/agents/1/versions', ({ request }) => {
        const page = Number(new URL(request.url).searchParams.get('page'));
        pages.push(page);
        if (page === 1) return ok({ list: [versionSummaries[0]], pageNum: 1, pageSize: 1, total: 2 });
        if (failList) {
          return HttpResponse.json({
            success: false, code: '10000', message: '版本列表加载失败', traceId: null, data: null,
          });
        }
        return ok({ list: [versionSummaries[1]], pageNum: 2, pageSize: 1, total: 2 });
      }),
      http.get('/api/agents/1/versions/4', () => ok(versionDetail({
        skills: [{ skillId: 9999, skillName: '列表恢复后的能力' }],
      }))),
      http.get('/api/skills/9999/references', () => ok({
        skillId: '9999',
        agentCount: 1,
        agents: [{
          agentId: '1', agentName: 'Alpha', editingStatus: 'DRAFT',
          references: [{ source: 'DRAFT', versionNo: 4 }],
        }],
      })),
    );

    renderDeepLink();
    await screen.findByText(/编辑配置/);
    await screen.findByText('版本信息加载失败，无法定位目标能力。请返回原页刷新后重试。');

    expect(pages).toEqual([1, 2]);
    failList = false;
    await userEvent.click(within(document.querySelector('[data-sec="capability"]') as HTMLElement).getByRole('button', { name: /重\s*试/ }));
    await screen.findByText('请确认移除高亮的能力，完成后回原标签页刷新引用。');
    expect(pages).toEqual([1, 2, 1, 2]);
    expect(document.querySelector('.focused-skill')).toHaveTextContent('列表恢复后的能力');
  });

  it('refreshes the target state when references show another editing binding', async () => {
    let changed = true;
    server.use(
      http.get('/api/agents/1', () => ok(baseAgent)),
      http.get('/api/agents/1/versions', () => okPage(versionSummaries)),
      http.get('/api/agents/1/versions/4', () => ok(versionDetail({
        skills: [{ skillId: 77, skillName: '其他能力' }],
      }))),
      http.get('/api/skills/9999/references', () => {
        if (changed) {
          return ok({
            skillId: '9999',
            agentCount: 1,
            agents: [{
              agentId: '1', agentName: 'Alpha', editingStatus: 'DRAFT',
              references: [{ source: 'DRAFT', versionNo: 4 }],
            }],
          });
        }
        return ok({ skillId: '9999', agentCount: 0, agents: [] });
      }),
    );

    renderDeepLink();
    await screen.findByText(/编辑配置/);
    await screen.findByText('配置状态已变化，请刷新页面后重试。');
    expect(document.querySelector('.focused-skill')).toBeNull();

    changed = false;
    await userEvent.click(within(document.querySelector('[data-sec="capability"]') as HTMLElement).getByRole('button', { name: /重\s*试/ }));
    await screen.findByText('目标能力已从当前配置中移除，请回原标签页刷新引用。');
  });

  it('shows the normal edit load error screen and back action outside deep links', async () => {
    server.use(
      http.get('/api/agents/1', () => HttpResponse.json({
        success: false, code: '14001', message: '数字员工不存在', traceId: null, data: null,
      })),
    );

    renderDeepLink('');
    await screen.findByText('加载失败');
    await userEvent.click(screen.getByRole('button', { name: /返\s*回/ }));
  });

  it('rejects a mismatched version response instead of showing stale guidance', async () => {
    server.use(
      http.get('/api/agents/1', () => ok(baseAgent)),
      http.get('/api/agents/1/versions', () => okPage(versionSummaries)),
      http.get('/api/agents/1/versions/4', () => ok(versionDetail({
        agentId: 2,
        skills: [{ skillId: 9999, skillName: '目标能力' }],
      }))),
    );

    renderDeepLink();
    await screen.findByText(/编辑配置/);
    await screen.findByText('版本信息与当前数字员工不一致，已停止定位。请返回原页刷新后重试。');
    expect(document.querySelector('.focused-skill')).toBeNull();
  });

  it('rejects invalid deep-link ids and workspace mismatches without querying versions', async () => {
    const requestedVersions: string[] = [];
    server.use(
      http.get('/api/agents/1', () => ok(baseAgent)),
      http.get('/api/agents/1/versions', () => {
        requestedVersions.push('list');
        return okPage(versionSummaries);
      }),
    );

    renderDeepLink('?workspaceId=10002&skillId=9007199254740993#capability');
    await screen.findByText('能力定位链接无效，无法定位目标能力。请返回原页刷新后重试。');
    await userEvent.click(screen.getByRole('button', { name: /返\s*回/ }));
    expect(requestedVersions).toEqual([]);
    cleanup();

    renderDeepLink('?workspaceId=999&skillId=9999#capability');
    await screen.findByText('当前工作空间与链接不一致，请切换回原工作空间并刷新。');
    await userEvent.click(screen.getByRole('button', { name: /返\s*回/ }));
    expect(requestedVersions).toEqual([]);
  });

  it('shows a clear reason when the linked agent was deleted', async () => {
    server.use(
      http.get('/api/agents/1', () => HttpResponse.json({
        success: false, code: '14001', message: '数字员工不存在', traceId: null, data: null,
      })),
    );

    renderDeepLink();
    await screen.findByText('该数字员工已被删除，无法继续配置。请返回原页刷新引用。');
    expect(document.querySelector('.focused-skill')).toBeNull();
    await userEvent.click(screen.getByRole('button', { name: /返\s*回/ }));
  });

  it('does not fall back to online or latest when the editing id is absent from all pages', async () => {
    const pages: number[] = [];
    const requestedVersions: string[] = [];
    server.use(
      http.get('/api/agents/1', () => ok(baseAgent)),
      http.get('/api/agents/1/versions', ({ request }) => {
        const page = Number(new URL(request.url).searchParams.get('page'));
        pages.push(page);
        const list = page === 1 ? [versionSummaries[2]] : [versionSummaries[0]];
        return ok({ list, total: 2, pageNum: page, pageSize: 1 });
      }),
      http.get('/api/agents/1/versions/:versionNo', ({ params }) => {
        requestedVersions.push(String(params.versionNo));
        return ok(versionDetail());
      }),
    );

    renderDeepLink();
    await screen.findByText('未找到可用的配置版本，无法定位目标能力。请返回原页刷新后重试。');
    expect(pages).toEqual([1, 2]);
    expect(requestedVersions).toEqual([]);
  });

  it('reports no valid version when the agent has neither online nor editing version', async () => {
    const requestedVersions: string[] = [];
    server.use(
      http.get('/api/agents/1', () => ok({
        ...baseAgent, onlineVersionId: null, editingVersionId: null, latestVersionNo: 5,
      })),
      http.get('/api/agents/1/versions', () => okPage(versionSummaries)),
      http.get('/api/agents/1/versions/:versionNo', ({ params }) => {
        requestedVersions.push(String(params.versionNo));
        return ok(versionDetail());
      }),
    );

    renderDeepLink();
    await screen.findByText(/编辑配置/);
    await screen.findByText('未找到可用的配置版本，无法定位目标能力。请返回原页刷新后重试。');
    expect(requestedVersions).toEqual([]);
  });

  it('keeps the draft binding when removal confirmation is cancelled and allows confirming later', async () => {
    let bound = true;
    const deleteAttempts: string[] = [];
    const writes: string[] = [];
    const requestedVersions: string[] = [];
    let refCalls = 0;
    server.use(
      http.get('/api/agents/1', () => ok(baseAgent)),
      http.get('/api/agents/1/versions', () => okPage(versionSummaries)),
      http.get('/api/agents/1/versions/:versionNo', ({ params }) => {
        requestedVersions.push(String(params.versionNo));
        if (String(params.versionNo) === '4') {
          return ok(versionDetail({
            skills: bound
              ? [
                { skillId: 9999, skillName: '服务端目标能力' },
                { skillId: 77, skillName: '服务端目标能力' },
              ]
              : [{ skillId: 77, skillName: '服务端目标能力' }],
          }));
        }
        return ok(versionDetail({ id: 25, versionNo: 5, skills: [] }));
      }),
      http.get('/api/skills/9999/references', () => {
        refCalls += 1;
        return ok({
          skillId: '9999',
          agentCount: 1,
          agents: [{
            agentId: '1', agentName: 'Alpha', editingStatus: 'DRAFT',
            references: bound
              ? [{ source: 'ONLINE', versionNo: 3 }, { source: 'DRAFT', versionNo: 4 }]
              : [{ source: 'ONLINE', versionNo: 3 }],
          }],
        });
      }),
      http.delete('/api/agents/1/skills/:skillId', ({ params }) => {
        deleteAttempts.push(String(params.skillId));
        writes.push(`DELETE /api/agents/1/skills/${params.skillId}`);
        bound = false;
        return ok(null);
      }),
      http.put('/api/agents/1/config', () => {
        writes.push('PUT config');
        return ok(versionDetail());
      }),
      http.post('/api/agents/1/skills', () => {
        writes.push('POST skills');
        return ok(null);
      }),
    );

    renderDeepLink();
    await screen.findByText(/编辑配置/);
    await screen.findByText('移除只会更新草稿。提交审核并通过后，在线版本才会解除引用。');
    const capability = document.querySelector('[data-sec="capability"]') as HTMLElement;
    await waitFor(() => expect(capability.querySelector('.focused-skill')).not.toBeNull());
    const targetRow = capability.querySelector('.focused-skill') as HTMLElement;

    await userEvent.click(within(targetRow).getByRole('button', { name: '移除 服务端目标能力 能力' }));
    await cancelRemovePopconfirm();

    expect(deleteAttempts).toEqual([]);
    expect(writes).toEqual([]);
    expect(screen.queryByText('草稿已解绑。请提交审核，审核通过后回原标签页刷新引用。')).not.toBeInTheDocument();
    expect(capability.querySelector('.focused-skill')).toHaveTextContent('服务端目标能力');
    expect(within(capability.querySelector('.focused-skill') as HTMLElement)
      .getByRole('button', { name: '移除 服务端目标能力 能力' })).toBeEnabled();
    expect(requestedVersions).toContain('4');

    await userEvent.click(within(capability.querySelector('.focused-skill') as HTMLElement)
      .getByRole('button', { name: '移除 服务端目标能力 能力' }));
    await confirmRemovePopconfirm();

    await waitFor(() => expect(deleteAttempts).toEqual(['9999']));
    expect(writes).toEqual(['DELETE /api/agents/1/skills/9999']);
    await screen.findByText('草稿已解绑。请提交审核，审核通过后回原标签页刷新引用。');
    await waitFor(() => expect(capability.querySelector('.focused-skill')).toBeNull());
    expect(refCalls).toBe(2);
  });

  it('keeps the binding and shows the error when removal fails, then recovers on retry', async () => {
    let bound = true;
    let failDelete = true;
    const deleteAttempts: string[] = [];
    const successfulDeletes: string[] = [];
    const writes: string[] = [];
    let refCalls = 0;
    const errorSpy = vi.spyOn(message, 'error').mockImplementation(() => undefined as never);
    server.use(
      http.get('/api/agents/1', () => ok(baseAgent)),
      http.get('/api/agents/1/versions', () => okPage(versionSummaries)),
      http.get('/api/agents/1/versions/4', () => ok(versionDetail({
        skills: bound
          ? [{ skillId: 9999, skillName: '失败恢复目标' }]
          : [{ skillId: 77, skillName: '其他能力' }],
      }))),
      http.get('/api/skills/9999/references', () => {
        refCalls += 1;
        if (!bound) {
          return ok({ skillId: '9999', agentCount: 0, agents: [] });
        }
        return ok({
          skillId: '9999',
          agentCount: 1,
          agents: [{
            agentId: '1', agentName: 'Alpha', editingStatus: 'DRAFT',
            references: [{ source: 'DRAFT', versionNo: 4 }],
          }],
        });
      }),
      http.delete('/api/agents/1/skills/:skillId', ({ params }) => {
        const skillId = String(params.skillId);
        deleteAttempts.push(skillId);
        writes.push(`DELETE /api/agents/1/skills/${skillId}`);
        if (failDelete) {
          return HttpResponse.json({
            success: false, code: '10000', message: '移除失败，请稍后重试', traceId: null, data: null,
          });
        }
        successfulDeletes.push(skillId);
        bound = false;
        return ok(null);
      }),
      http.put('/api/agents/1/config', () => {
        writes.push('PUT config');
        return ok(versionDetail());
      }),
      http.post('/api/agents/1/submit', () => {
        writes.push('POST submit');
        return ok(baseAgent);
      }),
    );

    renderDeepLink();
    await screen.findByText(/编辑配置/);
    await screen.findByText('请确认移除高亮的能力，完成后回原标签页刷新引用。');
    const capability = document.querySelector('[data-sec="capability"]') as HTMLElement;
    await waitFor(() => expect(capability.querySelector('.focused-skill')).not.toBeNull());

    await userEvent.click(within(capability.querySelector('.focused-skill') as HTMLElement)
      .getByRole('button', { name: '移除 失败恢复目标 能力' }));
    await confirmRemovePopconfirm();

    await waitFor(() => expect(errorSpy).toHaveBeenCalledWith('移除失败，请稍后重试'));
    expect(deleteAttempts).toEqual(['9999']);
    expect(successfulDeletes).toEqual([]);
    expect(writes).toEqual(['DELETE /api/agents/1/skills/9999']);
    expect(screen.queryByText('草稿已解绑。请提交审核，审核通过后回原标签页刷新引用。')).not.toBeInTheDocument();
    expect(capability.querySelector('.focused-skill')).toHaveTextContent('失败恢复目标');
    expect(within(capability.querySelector('.focused-skill') as HTMLElement)
      .getByRole('button', { name: '移除 失败恢复目标 能力' })).toBeEnabled();
    expect(screen.getByRole('button', { name: /保存草稿/ })).toBeEnabled();
    expect(screen.getByRole('button', { name: /提交审核/ })).toBeEnabled();
    expect(refCalls).toBe(1);

    failDelete = false;
    await userEvent.click(within(capability.querySelector('.focused-skill') as HTMLElement)
      .getByRole('button', { name: '移除 失败恢复目标 能力' }));
    await confirmRemovePopconfirm();

    await waitFor(() => expect(successfulDeletes).toEqual(['9999']));
    await screen.findByText('目标能力已从当前配置中移除，请回原标签页刷新引用。');
    await waitFor(() => expect(capability.querySelector('.focused-skill')).toBeNull());
    expect(refCalls).toBe(2);
    expect(deleteAttempts).toEqual(['9999', '9999']);
    expect(writes).toEqual(['DELETE /api/agents/1/skills/9999', 'DELETE /api/agents/1/skills/9999']);
  });

  it('does not describe a draft as online-backed when reference data is unavailable', async () => {
    server.use(
      http.get('/api/agents/1', () => ok(baseAgent)),
      http.get('/api/agents/1/versions', () => okPage(versionSummaries)),
      http.get('/api/agents/1/versions/4', () => ok(versionDetail({
        skills: [{ skillId: 9999, skillName: '仅草稿目标' }],
      }))),
      http.get('/api/skills/9999/references', () => HttpResponse.json({
        success: false, code: '10000', message: '引用查询暂不可用', traceId: null, data: null,
      })),
    );

    renderDeepLink();
    await screen.findByText(/编辑配置/);
    await screen.findByText('请确认移除高亮的能力，完成后回原标签页刷新引用。');
    expect(screen.queryByText('移除只会更新草稿。提交审核并通过后，在线版本才会解除引用。')).not.toBeInTheDocument();
    expect(document.querySelector('.focused-skill')).toHaveTextContent('仅草稿目标');
  });

  it('explains pending unbound references without offering writable guidance', async () => {
    const writes: string[] = [];
    server.use(
      http.get('/api/agents/1', () => ok(baseAgent)),
      http.get('/api/agents/1/versions', () => okPage(versionSummaries)),
      http.get('/api/agents/1/versions/4', () => ok(versionDetail({
        status: 'PENDING_REVIEW',
        skills: [{ skillId: 77, skillName: '其他能力' }],
      }))),
      http.get('/api/skills/9999/references', () => ok({
        skillId: '9999',
        agentCount: 1,
        agents: [{
          agentId: '1', agentName: 'Alpha', editingStatus: 'PENDING_REVIEW',
          references: [{ source: 'ONLINE', versionNo: 3 }],
        }],
      })),
      http.put('/api/agents/1/config', () => {
        writes.push('PUT config');
        return ok(versionDetail());
      }),
    );

    renderDeepLink();
    await screen.findByText(/编辑配置/);
    await screen.findByText('解绑待审核，请等待审核结果。审核通过后回原标签页刷新引用。');
    expect(document.querySelector('.focused-skill')).toBeNull();
    expect(screen.queryByRole('button', { name: /移除 .* 能力/ })).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: /保存草稿/ })).toBeDisabled();
    expect(screen.getByRole('button', { name: /提交审核/ })).toBeDisabled();
    expect(writes).toEqual([]);
  });
});
