import { i18n } from '@/shared/i18n';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { ConfigProvider, message } from 'antd';
import zhCN from 'antd/locale/zh_CN';
import { MemoryRouter } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { useAuthStore } from '@/shared/auth/store';
import { SquadPlanning } from './SquadPlanning';

function renderPlanning(scope: string, onExit = vi.fn()) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const result = render(
    <QueryClientProvider client={client}>
      <ConfigProvider locale={zhCN}>
        <MemoryRouter>
          <SquadPlanning id={17} scope={scope} onExit={onExit} />
        </MemoryRouter>
      </ConfigProvider>
    </QueryClientProvider>,
  );
  return { ...result, onExit };
}

const squadResponse = (name: string) => HttpResponse.json({
  success: true, code: '0', message: '', traceId: null,
  data: { id: 17, name },
});

function preloadDraft(scope: string, draft: unknown) {
  sessionStorage.setItem('squad-plan:' + scope, JSON.stringify(draft));
}

describe('SquadPlanning', () => {
  beforeEach(async () => {
    if (!Element.prototype.setPointerCapture) {
      Element.prototype.setPointerCapture = () => undefined;
    }
    message.destroy();
    await i18n.changeLanguage('zh-CN');
    useAuthStore.getState().clear();
    useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'O', description: '' }, 'READ_WRITE');
    sessionStorage.clear();
    vi.restoreAllMocks();
  });

  it('previews role codes and handoff text then renders and exports the receipt', async () => {
    const user = userEvent.setup();
    let submitted: unknown;
    const created = [
      { agentId: 101, sdlcId: 51, roleCode: 'AW_CPJL', handoffStepName: '确认验收标准', handoffText: '需求确认，交接给AW_KFGCS(开发工程师)' },
      { agentId: 102, sdlcId: 52, roleCode: 'AW_KFGCS', handoffStepName: '执行自测', handoffText: '提交评审，交接给AW_PSGCS(评审工程师)' },
      { agentId: 103, sdlcId: 53, roleCode: 'AW_PSGCS', handoffStepName: '反馈评审结论', handoffText: '退回修改，交接给AW_KFGCS(开发工程师)' },
    ];
    server.use(
      http.get('/api/squads/17', () => squadResponse('AutoWonder')),
      http.get('/api/squads/17/initial-plan', () => HttpResponse.json({ success: true, data: { status: 'OPEN' } })),
      http.post('/api/squads/17/initial-plan', async ({ request }) => {
        submitted = await request.json();
        return HttpResponse.json({
          success: true,
          data: { status: 'FINISHED', plan: submitted, created },
        });
      }),
    );
    renderPlanning('test-preview');
    await user.click(await screen.findByText('试用研发分工示例'));

    expect(screen.getByText('AW_CPJL')).toBeInTheDocument();
    expect(screen.getAllByText('AW_KFGCS').length).toBeGreaterThan(0);
    expect(screen.getByText('AW_PSGCS')).toBeInTheDocument();

    await user.click(screen.getByText('预览并生成'));
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByText(/有出边的角色会把交接说明写入 SDLC 最后一步/)).toBeInTheDocument();
    expect(within(dialog).queryByText(/步骤正文留空/)).not.toBeInTheDocument();
    expect(within(dialog).getAllByText('预览（最终以服务端回执为准）')).toHaveLength(3);
    expect(within(dialog).getAllByText('AW_CPJL').length).toBeGreaterThan(0);
    expect(within(dialog).getByText('需求确认，交接给AW_KFGCS(开发工程师)')).toBeInTheDocument();
    expect(within(dialog).getByText('提交评审，交接给AW_PSGCS(评审工程师)')).toBeInTheDocument();
    expect(within(dialog).getByText('退回修改，交接给AW_KFGCS(开发工程师)')).toBeInTheDocument();
    expect(within(dialog).getByText('最后一步「确认验收标准」')).toBeInTheDocument();

    await user.click(within(dialog).getByRole('button', { name: '确认生成' }));
    expect(await screen.findByText('已生成数字员工草稿')).toBeInTheDocument();
    expect(submitted).toMatchObject({ skip: false });
    expect(screen.getAllByText('已写入')).toHaveLength(3);
    expect(screen.getByText('需求确认，交接给AW_KFGCS(开发工程师)')).toBeInTheDocument();
    expect(screen.getAllByText('AW_KFGCS').length).toBeGreaterThan(0);
    expect(screen.getAllByText('完善数字员工')[0]).toHaveAttribute('href', '/agents/101/edit');
    expect(screen.getAllByText('补充步骤')[0]).toHaveAttribute('href', '/sdlcs/51');

    let exportedText: Promise<string> | undefined;
    const createObjectURL = (blob: Blob) => {
      expect(blob.type).toBe('application/json');
      exportedText = blob.text();
      return 'blob:mock';
    };
    Object.assign(URL, { createObjectURL, revokeObjectURL: () => undefined });
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);
    await user.click(screen.getByRole('button', { name: /导出规划 JSON/ }));
    const exported = JSON.parse(await exportedText!) as { created: typeof created };
    expect(exported.created[0]).toMatchObject({
      roleCode: 'AW_CPJL',
      handoffStepName: '确认验收标准',
      handoffText: '需求确认，交接给AW_KFGCS(开发工程师)',
    });
  });

  it('shows the automatic handoff step for roles without steps and keeps no-SDLC copy for roles without outgoing edges', async () => {
    const user = userEvent.setup();
    preloadDraft('test-handoff', {
      roles: [
        { name: 'QA', duty: '测试', steps: [], x: 40, y: 60 },
        { name: 'Dev', duty: '开发', steps: [], x: 300, y: 60 },
        { name: 'Advisor', duty: '咨询', steps: ['咨询'], x: 560, y: 60 },
      ],
      edges: [{ from: 0, to: 1, note: '测试不通过。' }],
    });
    server.use(
      http.get('/api/squads/17', () => squadResponse('AutoWonder')),
      http.get('/api/squads/17/initial-plan', () => HttpResponse.json({ success: true, data: { status: 'OPEN' } })),
      http.post('/api/squads/17/initial-plan', async ({ request }) => {
        const submitted = await request.json() as { roles: { name: string }[] };
        return HttpResponse.json({
          success: true,
          data: {
            status: 'FINISHED',
            plan: submitted,
            created: [
              { agentId: 201, sdlcId: 61, roleCode: 'AW_QA', handoffStepName: '交接', handoffText: '测试不通过，交接给AW_DEV(Dev)' },
              { agentId: 202, sdlcId: null, roleCode: 'AW_DEV', handoffStepName: null, handoffText: null },
              { agentId: 203, sdlcId: 62, roleCode: 'AW_ADVISOR', handoffStepName: null, handoffText: null },
            ],
          },
        });
      }),
    );
    renderPlanning('test-handoff');

    await user.click(await screen.findByRole('button', { name: /QA/ }));
    expect(screen.getByText('角色码（预览）')).toBeInTheDocument();
    expect(screen.getAllByText('AW_QA').length).toBeGreaterThan(0);
    expect(screen.getByText('测试不通过，交接给AW_DEV(Dev)')).toBeInTheDocument();
    expect(screen.getAllByText('自动创建“交接”步骤（HANDOFF）').length).toBeGreaterThan(0);

    await user.click(screen.getByText('预览并生成'));
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByText('测试不通过，交接给AW_DEV(Dev)')).toBeInTheDocument();
    expect(within(dialog).getAllByText('无交接写入')).toHaveLength(2);
    expect(within(dialog).getAllByText('暂不创建 SDLC')).toHaveLength(1);

    await user.click(within(dialog).getByRole('button', { name: '确认生成' }));
    expect(await screen.findByText('已生成数字员工草稿')).toBeInTheDocument();
    expect(screen.getByText('已写入')).toBeInTheDocument();
    expect(screen.getByText('测试不通过，交接给AW_DEV(Dev)')).toBeInTheDocument();
  });

  it('shows edge handoff guidance and updates the preview while editing a note', async () => {
    const user = userEvent.setup();
    preloadDraft('test-edge-preview', {
      roles: [
        { name: 'CR', duty: '评审', steps: ['评审'], x: 40, y: 60 },
        { name: 'QA', duty: '验收', steps: [], x: 300, y: 60 },
      ],
      edges: [{ from: 0, to: 1, note: 'CR通过后交接' }],
    });
    server.use(
      http.get('/api/squads/17', () => squadResponse('AutoWonder')),
      http.get('/api/squads/17/initial-plan', () => HttpResponse.json({ success: true, data: { status: 'OPEN' } })),
    );
    renderPlanning('test-edge-preview');
    await user.click(await screen.findByRole('button', { name: 'CR通过后交接' }));
    expect(screen.getByText('选择“交给谁”，再点接收角色。保存后交接说明会写入来源角色 SDLC 最后一步。')).toBeInTheDocument();
    expect(screen.getByText('CR通过后交接，交接给AW_QA(QA)')).toBeInTheDocument();

    const note = screen.getByLabelText('交接说明');
    await user.clear(note);
    await user.type(note, '通过后交接。');
    expect(await screen.findByText('通过后交接，交接给AW_QA(QA)')).toBeInTheDocument();

    await user.clear(screen.getByLabelText('交接说明'));
    expect(await screen.findByText('交接给AW_QA(QA)')).toBeInTheDocument();
  });

  it('requires SDLC permission when edges exist even without steps', async () => {
    const error = vi.spyOn(message, 'error').mockImplementation(
      () => undefined as unknown as ReturnType<typeof message.error>,
    );
    useAuthStore.getState().setReadOnlyDomains(['SDLC']);
    preloadDraft('test-perm', {
      roles: [
        { name: 'QA', duty: '测试', steps: [], x: 40, y: 60 },
        { name: 'Dev', duty: '开发', steps: [], x: 300, y: 60 },
      ],
      edges: [{ from: 0, to: 1, note: '交接' }],
    });
    server.use(
      http.get('/api/squads/17', () => squadResponse('AutoWonder')),
      http.get('/api/squads/17/initial-plan', () => HttpResponse.json({ success: true, data: { status: 'OPEN' } })),
    );
    renderPlanning('test-perm');
    await userEvent.click(await screen.findByText('预览并生成'));
    await waitFor(() => expect(error).toHaveBeenCalledWith('「SDLC 流程」对当前角色为只读，无法生成数字员工。'));
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  });

  it('opens the confirmation without SDLC permission when there are no steps or edges', async () => {
    const error = vi.spyOn(message, 'error').mockImplementation(
      () => undefined as unknown as ReturnType<typeof message.error>,
    );
    useAuthStore.getState().setReadOnlyDomains(['SDLC']);
    preloadDraft('test-perm-none', {
      roles: [{ name: 'Advisor', duty: '咨询', steps: [], x: 40, y: 60 }],
      edges: [],
    });
    server.use(
      http.get('/api/squads/17', () => squadResponse('AutoWonder')),
      http.get('/api/squads/17/initial-plan', () => HttpResponse.json({ success: true, data: { status: 'OPEN' } })),
    );
    renderPlanning('test-perm-none');
    await userEvent.click(await screen.findByText('预览并生成'));
    expect(await screen.findByRole('dialog')).toBeInTheDocument();
    expect(error).not.toHaveBeenCalled();
  });

  it('renders old receipts without the new fields gracefully', async () => {
    const plan = {
      skip: false,
      roles: [
        { name: 'CR', duty: '评审', steps: ['分析', '评审'] },
        { name: 'QA', duty: '验收', steps: [] },
      ],
      edges: [{ from: 0, to: 1, note: 'CR通过后交接' }],
    };
    server.use(
      http.get('/api/squads/17', () => squadResponse('AutoWonder')),
      http.get('/api/squads/17/initial-plan', () => HttpResponse.json({
        success: true,
        data: { status: 'FINISHED', plan, created: [{ agentId: 301, sdlcId: 71 }, { agentId: 302, sdlcId: null }] },
      })),
    );
    renderPlanning('test-old');
    expect(await screen.findByText('已生成数字员工草稿')).toBeInTheDocument();
    expect(screen.getAllByText('无交接写入')).toHaveLength(2);
    expect(screen.getAllByText('完善数字员工')[0]).toHaveAttribute('href', '/agents/301/edit');
    expect(screen.getByText('补充步骤')).toHaveAttribute('href', '/sdlcs/71');
  });

  it('switches guidance copy between chinese and english', async () => {
    preloadDraft('test-lang', {
      roles: [{ name: 'Advisor', duty: '咨询', steps: [], x: 40, y: 60 }],
      edges: [],
    });
    server.use(
      http.get('/api/squads/17', () => squadResponse('AutoWonder')),
      http.get('/api/squads/17/initial-plan', () => HttpResponse.json({ success: true, data: { status: 'OPEN' } })),
    );
    renderPlanning('test-lang');
    expect(await screen.findByText(/保存后，每条连线的交接说明会写入来源角色 SDLC 的最后一步/)).toBeInTheDocument();
    await act(async () => { await i18n.changeLanguage('en-US'); });
    expect(screen.getByText(/After saving, each connection's handoff note is written to the last step/)).toBeInTheDocument();
    await act(async () => { await i18n.changeLanguage('zh-CN'); });
  });
});
