import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { SkillReferencesModal } from './SkillReferencesModal';
import { useAuthStore } from '@/shared/auth/store';
import { i18n } from '@/shared/i18n';
import type { SkillReferencesResult } from './api';

const ok = (data: unknown) =>
  HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data });

function referencesPayload(agents: SkillReferencesResult['agents']): SkillReferencesResult {
  return { skillId: '7', agentCount: agents.length, agents };
}

function renderModal(onClose = vi.fn(), skill = { id: 7, name: 'GitHub MCP' }) {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } });
  return {
    onClose,
    ...render(
      <QueryClientProvider client={queryClient}>
        <SkillReferencesModal open skill={skill} onClose={onClose} />
      </QueryClientProvider>,
    ),
  };
}

describe('SkillReferencesModal', () => {
  beforeEach(() => {
    useAuthStore.getState().clear();
    useAuthStore.getState().setCurrentWorkspace({ id: 10002, name: '主空间', description: '' }, 'READ_WRITE');
  });

  afterEach(async () => {
    cleanup();
    await i18n.changeLanguage('zh-CN');
    useAuthStore.getState().clear();
  });

  it('renders every reference state branch with distinct agents, versions, links and wait states', async () => {
    server.use(
      http.get('/api/skills/7/references', () => ok(referencesPayload([
        {
          agentId: '1024', agentName: '需求分析师', editingStatus: 'DRAFT',
          references: [{ source: 'DRAFT', versionNo: 4 }, { source: 'ONLINE', versionNo: 3 }],
        },
        {
          agentId: '1025', agentName: '需求分析师', editingStatus: null,
          references: [{ source: 'ONLINE', versionNo: 2 }],
        },
        {
          agentId: '1026', agentName: '草稿解除者', editingStatus: 'DRAFT',
          references: [{ source: 'ONLINE', versionNo: 1 }],
        },
        {
          agentId: '1027', agentName: '待审中', editingStatus: 'PENDING_REVIEW',
          references: [{ source: 'ONLINE', versionNo: 5 }, { source: 'PENDING_REVIEW', versionNo: 6 }],
        },
        {
          agentId: '1028', agentName: '解绑待审', editingStatus: 'PENDING_REVIEW',
          references: [{ source: 'ONLINE', versionNo: 5 }],
        },
        {
          agentId: '1029', agentName: '', editingStatus: 'DRAFT',
          references: [{ source: 'DRAFT', versionNo: 2 }],
        },
        {
          agentId: '1030', agentName: '缺版本号', editingStatus: null,
          references: [{ source: 'ONLINE', versionNo: null }],
        },
      ]))),
    );

    renderModal();

    const dialog = await screen.findByRole('dialog', { name: /能力正在使用/ });
    await within(dialog).findByRole('list', { name: '引用清单' });
    expect(within(dialog).getByText('能力正在使用，暂时无法删除')).toBeInTheDocument();
    expect(within(dialog).getByText('「GitHub MCP」仍被 7 名数字员工引用。请在能力配置中移除后，回到这里刷新引用。')).toBeInTheDocument();
    const list = within(dialog).getByRole('list', { name: '引用清单' });
    expect(list).toHaveAttribute('tabindex', '0');
    const rows = within(list).getAllByRole('listitem');
    expect(rows).toHaveLength(7);

    expect(rows[0]).toHaveTextContent('需求分析师');
    expect(rows[0]).toHaveTextContent('#1024');
    expect(rows[0]).toHaveTextContent('在线 v3');
    expect(rows[0]).toHaveTextContent('草稿 v4');
    const configureLink = within(rows[0]).getByRole('link', { name: '去能力配置 · 需求分析师（新标签页）' });
    expect(configureLink).toHaveAttribute('href', '/agents/1024/edit?workspaceId=10002&skillId=7#capability');
    expect(configureLink).toHaveAttribute('target', '_blank');
    expect(configureLink).toHaveAttribute('rel', 'noopener noreferrer');

    expect(rows[1]).toHaveTextContent('需求分析师');
    expect(rows[1]).toHaveTextContent('#1025');
    expect(within(rows[1]).getByRole('link')).toHaveAttribute(
      'href',
      '/agents/1025/edit?workspaceId=10002&skillId=7#capability',
    );

    expect(rows[2]).toHaveTextContent('草稿已解绑，待提交审核');
    expect(within(rows[2]).queryByText(/草稿 v/)).not.toBeInTheDocument();
    expect(within(rows[2]).getByRole('link', { name: /去提交审核/ })).toHaveAttribute(
      'href',
      '/agents/1026/edit?workspaceId=10002&skillId=7#capability',
    );

    expect(rows[3]).toHaveTextContent('在线 v5');
    expect(rows[3]).toHaveTextContent('待审核 v6');
    expect(rows[3]).toHaveTextContent('请等待审核结果');
    expect(within(rows[3]).queryByRole('link')).not.toBeInTheDocument();

    expect(rows[4]).toHaveTextContent('解绑待审核');
    expect(rows[4]).toHaveTextContent('请等待审核结果');
    expect(within(rows[4]).queryByRole('link')).not.toBeInTheDocument();

    expect(rows[5]).toHaveTextContent('数字员工 #1029');
    expect(rows[5]).toHaveTextContent('草稿 v2');
    expect(within(rows[5]).queryByText('#1029')).not.toBeInTheDocument();

    expect(rows[6]).toHaveTextContent('在线');
    expect(rows[6]).not.toHaveTextContent('在线 v');
    expect(within(rows[6]).getByRole('link')).toBeInTheDocument();
    expect(within(dialog).getByText('在线版本仍在引用时，请在草稿中解绑并提交审核。审核通过后，在线引用才会解除。')).toBeInTheDocument();
  });

  it('shows the empty state after references drop to zero and offers returning to the list', async () => {
    server.use(
      http.get('/api/skills/7/references', () => ok(referencesPayload([]))),
    );

    const { onClose } = renderModal();

    const dialog = await screen.findByRole('dialog', { name: /已无数字员工引用/ });
    await within(dialog).findByText('「GitHub MCP」已无引用。请返回列表重新确认删除。');
    expect(within(dialog).getByText('已无数字员工引用')).toBeInTheDocument();
    await userEvent.click(within(dialog).getByRole('button', { name: '返回能力列表' }));
    expect(onClose).toHaveBeenCalledTimes(1);
  });

  it('keeps the blocked title on old-backend 404 and retries with a read-only request', async () => {
    let calls = 0;
    server.use(
      http.get('/api/skills/7/references', () => {
        calls += 1;
        if (calls === 1) {
          return new HttpResponse('not found', { status: 404 });
        }
        return ok(referencesPayload([
          { agentId: '1024', agentName: '需求分析师', editingStatus: null, references: [{ source: 'ONLINE', versionNo: 3 }] },
        ]));
      }),
    );

    renderModal();

    const dialog = await screen.findByRole('dialog', { name: /能力正在使用/ });
    await within(dialog).findByText('当前服务暂不支持查询引用，请升级服务后重试。');
    expect(within(dialog).queryByRole('list', { name: '引用清单' })).not.toBeInTheDocument();
    expect(within(dialog).queryByRole('link')).not.toBeInTheDocument();

    await userEvent.click(within(dialog).getByRole('button', { name: /刷新引用/ }));

    const refreshedList = await within(dialog).findByRole('list', { name: '引用清单' });
    expect(refreshedList).toHaveTextContent('需求分析师');
    expect(calls).toBe(2);
  });

  it('does not query or expose references without read-write permission or when agent domain is read-only', async () => {
    let calls = 0;
    server.use(
      http.get('/api/skills/7/references', () => {
        calls += 1;
        return ok(referencesPayload([
          { agentId: '1024', agentName: '需求分析师', editingStatus: null, references: [{ source: 'ONLINE', versionNo: 3 }] },
        ]));
      }),
    );

    useAuthStore.getState().setAccessLevel('READ_ONLY');
    renderModal();
    const dialog = await screen.findByRole('dialog', { name: /能力正在使用/ });
    expect(within(dialog).getByText('当前账号无权查看引用清单。')).toBeInTheDocument();
    expect(calls).toBe(0);
    cleanup();

    useAuthStore.getState().clear();
    useAuthStore.getState().setCurrentWorkspace({ id: 10002, name: '主空间', description: '' }, 'READ_WRITE');
    useAuthStore.getState().setReadOnlyDomains(['AGENT']);
    renderModal();
    const readonlyDialog = await screen.findByRole('dialog', { name: /能力正在使用/ });
    const readonlyList = await within(readonlyDialog).findByRole('list', { name: '引用清单' });
    expect(readonlyList).toHaveTextContent('需求分析师');
    expect(within(readonlyDialog).getByText('当前角色对数字员工仅只读，无法在配置页解绑。请联系有权限的成员处理。')).toBeInTheDocument();
    expect(within(readonlyDialog).getByText('请联系有权限的成员')).toBeInTheDocument();
    expect(within(readonlyDialog).queryByRole('link')).not.toBeInTheDocument();
    expect(calls).toBe(1);
  });

  it('disables navigation and explains why when the agent id cannot be represented by the route', async () => {
    server.use(
      http.get('/api/skills/7/references', () => ok(referencesPayload([
        { agentId: '9007199254740993', agentName: '疑似越界', editingStatus: null, references: [{ source: 'ONLINE', versionNo: 1 }] },
      ]))),
    );

    renderModal();

    const dialog = await screen.findByRole('dialog', { name: /能力正在使用/ });
    await within(dialog).findByText('该数字员工标识无效，无法打开能力配置。');
    expect(within(dialog).queryByRole('link')).not.toBeInTheDocument();
  });

  it('uses English plurals and keeps texts for unknown editing states non-writable', async () => {
    await i18n.changeLanguage('en-US');
    server.use(
      http.get('/api/skills/7/references', () => ok(referencesPayload([
        { agentId: '1024', agentName: 'Planner', editingStatus: null, references: [{ source: 'ONLINE', versionNo: 1 }] },
        { agentId: '2048', agentName: 'Unknown', editingStatus: 'APPROVED', references: [{ source: 'ONLINE', versionNo: 2 }] },
      ]))),
    );

    renderModal();

    const dialog = await screen.findByRole('dialog', { name: /This capability is still in use/ });
    await within(dialog).findByText('Remove “GitHub MCP” from 2 agents, then refresh references here.');
    const rows = within(dialog).getAllByRole('listitem');
    expect(rows[0]).toHaveTextContent('Live v1');
    expect(rows[1]).toHaveTextContent('The current configuration state cannot be confirmed. Open the configuration page to check.');
    expect(within(rows[1]).queryByRole('link')).not.toBeInTheDocument();
    expect(within(dialog).getAllByRole('button', { name: 'Close' }).length).toBeGreaterThanOrEqual(1);
    expect(within(dialog).getByRole('button', { name: /Refresh references/ })).toBeInTheDocument();
  });

  it('deduplicates concurrent refresh clicks while a request is in flight', async () => {
    let calls = 0;
    let releaseSecond!: () => void;
    const secondGate = new Promise<void>((resolve) => { releaseSecond = resolve; });
    server.use(
      http.get('/api/skills/7/references', async () => {
        calls += 1;
        if (calls >= 2) await secondGate;
        return ok(referencesPayload([
          { agentId: '1024', agentName: '需求分析师', editingStatus: null, references: [{ source: 'ONLINE', versionNo: 3 }] },
        ]));
      }),
    );

    renderModal();
    const dialog = await screen.findByRole('dialog', { name: /能力正在使用/ });
    const list = await within(dialog).findByRole('list', { name: '引用清单' });
    expect(list).toHaveTextContent('需求分析师');
    const refresh = within(dialog).getByRole('button', { name: /刷新引用/ });

    await userEvent.click(refresh);
    await waitFor(() => expect(calls).toBe(2));
    expect(refresh).toBeDisabled();
    await userEvent.click(refresh);
    expect(calls).toBe(2);
    releaseSecond();
    await waitFor(() => expect(refresh).toBeEnabled());
    expect(calls).toBe(2);
  });

  it('rejects a payload whose agentCount disagrees with normalized agents instead of showing empty', async () => {
    server.use(
      http.get('/api/skills/7/references', () => ok({
        skillId: '7',
        agentCount: 2,
        agents: [],
      })),
    );

    renderModal();
    const dialog = await screen.findByRole('dialog', { name: /能力正在使用/ });
    await waitFor(() => {
      expect(within(dialog).getAllByText('无法加载引用清单，请刷新重试。').length).toBeGreaterThanOrEqual(1);
    });
    expect(within(dialog).queryByText('已无数字员工引用')).not.toBeInTheDocument();
    expect(within(dialog).queryByText(/已无引用/)).not.toBeInTheDocument();
    expect(within(dialog).getByRole('button', { name: /刷新引用/ })).toBeEnabled();
  });

  it('rejects an invalid skill id and a missing workspace without issuing requests', async () => {
    let calls = 0;
    server.use(
      http.get('/api/skills/0/references', () => {
        calls += 1;
        return ok(referencesPayload([]));
      }),
    );

    renderModal(vi.fn(), { id: 0, name: 'Broken' });
    const invalidDialog = await screen.findByRole('dialog', { name: /能力正在使用/ });
    expect(within(invalidDialog).getByText('该能力标识无效，无法打开能力配置。')).toBeInTheDocument();
    expect(calls).toBe(0);
    cleanup();

    useAuthStore.getState().clear();
    useAuthStore.getState().setAccessLevel('READ_WRITE');
    server.use(
      http.get('/api/skills/7/references', () => {
        calls += 1;
        return ok(referencesPayload([]));
      }),
    );
    renderModal();
    const noWorkspaceDialog = await screen.findByRole('dialog', { name: /能力正在使用/ });
    expect(within(noWorkspaceDialog).getByText('加载失败，请刷新重试。')).toBeInTheDocument();
    expect(calls).toBe(0);
  });

  it('classifies timeout, permission and raw server failures with retry available', async () => {
    let calls = 0;
    server.use(
      http.get('/api/skills/7/references', () => {
        calls += 1;
        if (calls === 1) return new HttpResponse('gateway timeout', { status: 504 });
        if (calls === 2) {
          return HttpResponse.json({ success: false, code: '10403', message: '无权限', traceId: null, data: null });
        }
        return HttpResponse.json({ success: false, code: '10000', message: '服务暂时不可用', traceId: null, data: null });
      }),
    );

    renderModal();
    const dialog = await screen.findByRole('dialog', { name: /能力正在使用/ });
    await within(dialog).findByText('查询引用超时，请稍后刷新重试。');
    expect(within(dialog).getByRole('button', { name: /刷新引用/ })).toBeEnabled();

    await userEvent.click(within(dialog).getByRole('button', { name: /刷新引用/ }));
    await within(dialog).findByText('当前账号无权查看引用清单。');

    await userEvent.click(within(dialog).getByRole('button', { name: /刷新引用/ }));
    await within(dialog).findByText('服务暂时不可用');
    expect(calls).toBe(3);
    expect(within(dialog).queryByRole('list', { name: '引用清单' })).not.toBeInTheDocument();
  });
});
