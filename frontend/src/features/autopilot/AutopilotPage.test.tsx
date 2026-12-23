import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import { I18nextProvider } from 'react-i18next';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { i18n } from '@/shared/i18n';
import { useAuthStore } from '@/shared/auth/store';
import { AutopilotPage } from './AutopilotPage';
import type { AutopilotSnapshotVO, WorkitemEntryVO } from './types';

function makeSnapshot(overrides?: Partial<AutopilotSnapshotVO>): AutopilotSnapshotVO {
  return {
    workspaceId: 10015,
    syncedAt: '2026-12-08T03:00:00.000Z',
    config: {
      tenantId: 10015,
      enabled: true,
      mode: 'LIVE',
      pollIntervalSeconds: 20,
      maxDispatchesPerTick: 3,
      cooldownSeconds: 180,
      circuitBreakerLimit: 3,
      autoPrepareIdleCards: true,
      maxPreparesPerTick: 3,
      monitoredExecutorIds: [10032],
      autoStartNewExecutorIds: [10032],
      scope: {
        mode: 'ALL',
        workitemIds: [],
        tags: [],
        workTypes: [],
        maxPriority: null,
        titleKeywords: [],
      },
      operatorUserId: 9001,
      updatedBy: 9001,
      lastTickAt: '2026-12-08T03:00:00.000Z',
      lastTickSummary: null,
    },
    stats: {
      totalExecutors: 2,
      onlineExecutors: 2,
      monitoredExecutors: 1,
      totalSlots: 5,
      usedSlots: 1,
      idleSlots: 4,
      totalWorkitems: 2,
      autoReady: 0,
      newUnstarted: 0,
      humanDecision: 1,
      humanAction: 0,
      idleNeedsGen: 0,
      generating: 0,
      unavailable: 0,
      running: 0,
      muted: 1,
      circuitBroken: 0,
      runningInScope: 0,
      workspaceRunning: 3,
      runningOutOfScope: 2,
      runningMuted: 1,
    },
    scopeStats: {
      mode: 'ALL',
      active: false,
      totalScanned: 2,
      inScopeCount: 2,
      outOfScopeCount: 0,
      pinnedCount: 0,
    },
    executors: [
      {
        id: 10032,
        name: 'mac-mini-ajin',
        agentId: 10064,
        agentName: 'Ajin',
        agentKind: 'WORKER',
        status: 'ONLINE',
        clientKind: 'QODER_CLI',
        model: 'dfmodel',
        modelName: 'DeepSeek-Flash',
        hostname: 'mac-mini.local',
        squadIds: [2001],
        squadNames: ['Pricing Squad'],
        maxConcurrentDispatches: 5,
        activeDispatches: 1,
        idleSlots: 4,
        runningWorkitemIds: [42397],
        monitored: true,
        autoStartNew: true,
        platformDecisionOnly: false,
      },
      {
        id: 10129,
        name: 'mac-mini-chief',
        agentId: 10062,
        agentName: 'Chief of Staff',
        agentKind: 'PLATFORM',
        status: 'ONLINE',
        clientKind: 'QODER_CLI',
        model: 'dfmodel',
        modelName: 'DeepSeek-Flash',
        hostname: 'mac-mini.local',
        squadIds: [],
        squadNames: [],
        maxConcurrentDispatches: 3,
        activeDispatches: 0,
        idleSlots: 3,
        runningWorkitemIds: [],
        monitored: false,
        autoStartNew: false,
        platformDecisionOnly: true,
      },
    ],
    agents: [
      { id: 10064, name: 'Ajin', kind: 'WORKER', online: true },
    ],
    workitems: [
      {
        id: 40520,
        title: 'ACK Serverless pricing mapping',
        workType: 'REQ',
        priority: 1,
        statusName: 'Developing',
        statusCategory: 'IN_PROGRESS',
        assigneeType: 'AGENT',
        assigneeRef: 10064,
        assigneeName: 'Ajin',
        executionStatus: 'SUCCEEDED',
        pendingDecision: false,
        progressAvailable: true,
        version: 4,
        tags: ['pricing'],
        gmtModified: '2026-12-08T02:55:00.000Z',
        classification: 'HUMAN_DECISION',
        mutedFrom: null,
        inScope: true,
        pinned: false,
        canAutoDispatch: false,
        blockReason: 'Needs order authorization',
        blockReasonCode: 'HUMAN_DECISION',
        targetAgentId: 10064,
        targetAgentName: 'Ajin',
        recommendedOptionIndex: 0,
        recommendedOptionLabel: 'Authorize minimal resource order',
        card: {
          id: 9001,
          revision: 1,
          state: 'READY',
          kind: 'PROGRESS',
          question: 'Progress: done\nBlocker: no billing evidence\nDecision: approve minimal order?',
          options: [
            {
              label: 'Authorize minimal resource order',
              instruction: 'Create minimal cluster and verify billing.',
              tradeoff: 'Low cost.',
              answer: null,
              targetAgentId: 10064,
              targetAgentName: 'Ajin',
              actor: 'AGENT',
            },
          ],
          canAct: true,
          receiver: { id: 10064, name: 'Ajin' },
          schema: null,
          approvalContext: null,
          nextOwner: 'HUMAN_DECISION',
          autoExecutable: false,
          recommendedOptionIndex: 0,
          autoBlockReason: 'Needs order authorization',
        },
        guard: {
          tenantId: 10015,
          workitemId: 40520,
          muted: false,
          muteReason: null,
          mutedBy: null,
          lastAutoDispatchAt: null,
          lastAutoVersion: null,
          lastDecisionId: null,
          consecutiveAutoCount: 0,
          circuitBroken: false,
          failedRetryCount: 0,
        },
      },
      {
        id: 28519,
        title: 'Upstream ECS price catalog gap',
        workType: 'BUG',
        priority: 2,
        statusName: 'Developing',
        statusCategory: 'IN_PROGRESS',
        assigneeType: 'HUMAN',
        assigneeRef: 10030,
        assigneeName: 'gongyi',
        executionStatus: 'SUCCEEDED',
        pendingDecision: true,
        progressAvailable: false,
        version: 5,
        tags: [],
        gmtModified: '2026-12-08T02:00:00.000Z',
        classification: 'MUTED',
        mutedFrom: 'HUMAN_ACTION',
        inScope: true,
        pinned: false,
        canAutoDispatch: false,
        blockReason: 'Waiting upstream',
        blockReasonCode: 'MUTED',
        targetAgentId: 10064,
        targetAgentName: 'Ajin',
        recommendedOptionIndex: null,
        recommendedOptionLabel: null,
        card: null,
        guard: {
          tenantId: 10015,
          workitemId: 28519,
          muted: true,
          muteReason: 'Waiting upstream',
          mutedBy: 9001,
          lastAutoDispatchAt: null,
          lastAutoVersion: null,
          lastDecisionId: null,
          consecutiveAutoCount: 0,
          circuitBroken: false,
          failedRetryCount: 0,
        },
      },
    ],
    auditLogs: [
      {
        id: 1,
        tenantId: 10015,
        workitemId: 40520,
        workitemTitle: 'ACK Serverless pricing mapping',
        executorId: 10032,
        executorName: 'mac-mini-ajin',
        agentId: 10064,
        agentName: 'Ajin',
        actorUserId: 9001,
        eventType: 'CONFIG_UPDATED',
        summary: 'Updated autopilot config',
        details: null,
        createdAt: '2026-12-08T03:00:00.000Z',
      },
    ],
    ...overrides,
  };
}

function renderPage() {
  return render(
    <I18nextProvider i18n={i18n}>
      <MemoryRouter>
        <AutopilotPage />
      </MemoryRouter>
    </I18nextProvider>,
  );
}

beforeEach(() => {
  useAuthStore.getState().clear();
  useAuthStore.getState().setUser({ id: 9001, username: 'tester', nickname: 'Tester', email: 't@example.com' });
  useAuthStore.getState().setCurrentWorkspace({ id: 10015, name: 'Pricing', description: '' }, 'READ_WRITE');
});

afterEach(async () => {
  cleanup();
  await act(async () => {
    await i18n.changeLanguage('zh-CN');
  });
});

describe('AutopilotPage', () => {
  it('renders executors, keeps muted items out of human queue, and submits custom instruction', async () => {
    const customSpy = vi.fn();
    const initial = makeSnapshot();

    server.use(
      http.get('/api/autopilot/snapshot', () => HttpResponse.json({ success: true, code: '0', data: initial })),
      http.post('/api/autopilot/workitems/40520/custom-instruct', async ({ request }) => {
        customSpy(await request.json());
        return HttpResponse.json({ success: true, code: '0', data: initial });
      }),
    );

    renderPage();

    expect(await screen.findByText('mac-mini-ajin')).toBeInTheDocument();
    expect(screen.getByText('平台决策专用')).toBeInTheDocument();
    expect(screen.getByText('ACK Serverless pricing mapping')).toBeInTheDocument();
    expect(screen.getByText('范围内运行中 / 待生成 / 长期跟进')).toBeInTheDocument();
    expect(screen.getByText('全空间执行中 3（范围外 2 · 长期跟进 1）')).toBeInTheDocument();
    // Muted item must not appear in human queue tab
    expect(screen.queryByText('Upstream ECS price catalog gap')).not.toBeInTheDocument();

    // Open decision drawer and send custom instruction
    await userEvent.click(screen.getByText('ACK Serverless pricing mapping'));
    expect(await screen.findByTestId('autopilot-decision-drawer')).toBeInTheDocument();

    const textarea = screen.getByPlaceholderText('输入自由指令，提交后将自动 @ 所选数字员工处理...');
    await userEvent.type(textarea, 'Authorize minimal order');
    await userEvent.click(screen.getByRole('button', { name: '发送并 @Ajin' }));

    await waitFor(() => expect(customSpy).toHaveBeenCalledTimes(1));
    expect(customSpy).toHaveBeenCalledWith(expect.objectContaining({
      agentId: 10064,
      text: 'Authorize minimal order',
      decisionId: 9001,
      revision: 1,
      viaCommentOnly: false,
    }));
  });

  it('switches cleanly to English locale without Chinese leaks', async () => {
    server.use(
      http.get('/api/autopilot/snapshot', () => HttpResponse.json({ success: true, code: '0', data: makeSnapshot() })),
    );

    await act(async () => {
      await i18n.changeLanguage('en-US');
    });

    renderPage();

    expect(await screen.findByRole('heading', { name: 'Autopilot' })).toBeInTheDocument();
    expect(screen.getByText('Executor slot monitor')).toBeInTheDocument();
    expect(screen.getByText('Platform decisions only')).toBeInTheDocument();
    expect(screen.getByText('Executing workspace-wide 3 (out of scope 2 · long-term follow-up 1)')).toBeInTheDocument();
  });

  it('covers config, executor, queue, modal and drawer interactions', async () => {
    const requests: Array<{ method: string; url: string; body: unknown }> = [];
    const base = makeSnapshot();
    const offlineExec = {
      ...base.executors[0],
      id: 10099,
      name: 'offline-mini',
      agentId: 10070,
      agentName: 'Bob',
      status: 'OFFLINE',
      monitored: false,
      autoStartNew: false,
      hostname: null,
      modelName: null,
      model: null,
      squadIds: [],
      squadNames: [],
      activeDispatches: 0,
      idleSlots: 0,
      runningWorkitemIds: [],
    };
    const initial = makeSnapshot({ executors: [...base.executors, offlineExec] });
    const record = async (request: Request) => {
      const text = await request.text();
      requests.push({ method: request.method, url: request.url, body: text ? JSON.parse(text) : null });
      return HttpResponse.json({ success: true, code: '0', data: initial });
    };
    let snapshotFetches = 0;
    server.use(
      http.get('/api/autopilot/snapshot', () => {
        snapshotFetches += 1;
        return HttpResponse.json({ success: true, code: '0', data: initial });
      }),
      http.put('/api/autopilot/config', ({ request }) => record(request)),
      http.post('/api/autopilot/workitems/:id/apply', ({ request }) => record(request)),
      http.post('/api/autopilot/workitems/:id/prepare', ({ request }) => record(request)),
      http.post('/api/autopilot/workitems/:id/pin', ({ request }) => record(request)),
      http.put('/api/autopilot/workitems/:id/mute', ({ request }) => record(request)),
      http.post('/api/autopilot/recheck-decisions', ({ request }) => record(request)),
    );

    renderPage();
    expect(await screen.findByText('mac-mini-ajin')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: '自动补位运行中' }));
    await waitFor(() => expect(requests.some((r) => r.method === 'PUT' && r.url.endsWith('/api/autopilot/config'))).toBe(true));
    expect(requests[requests.length - 1].body).toEqual({ enabled: false });

    fireEvent.click(screen.getByRole('button', { name: '自动补位' }));
    await waitFor(() => expect(requests[requests.length - 1].body).toEqual({
      monitoredExecutorIds: [],
      autoStartNewExecutorIds: [],
    }));
    fireEvent.click(screen.getByRole('button', { name: '可接新单' }));
    await waitFor(() => expect(requests[requests.length - 1].body).toEqual({
      monitoredExecutorIds: [10032],
      autoStartNewExecutorIds: [],
    }));

    fireEvent.click(screen.getByRole('button', { name: '显示离线执行器 (1)' }));
    expect(await screen.findByText('offline-mini')).toBeInTheDocument();
    expect(screen.getByText('离线')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: '隐藏离线执行器' }));
    expect(screen.queryByText('offline-mini')).not.toBeInTheDocument();

    const fetchesBeforeSync = snapshotFetches;
    fireEvent.click(screen.getByRole('button', { name: '立即同步' }));
    await waitFor(() => expect(snapshotFetches).toBeGreaterThan(fetchesBeforeSync));

    fireEvent.click(screen.getByRole('button', { name: /重评待拍板 \(1\)/ }));
    await waitFor(() => expect(requests.some((r) => r.url.includes('/recheck-decisions?limit=30'))).toBe(true));

    const itemCard = screen.getByText('ACK Serverless pricing mapping').closest('[role="button"]') as HTMLElement;
    fireEvent.keyDown(itemCard, { key: 'Enter' });
    fireEvent.keyDown(itemCard, { key: ' ' });
    fireEvent.click(itemCard);
    const drawer = await screen.findByTestId('autopilot-decision-drawer');
    fireEvent.click(within(drawer).getByRole('button', { name: '执行此方案' }));
    await waitFor(() => expect(requests.some((r) => r.url.includes('/workitems/40520/apply'))).toBe(true));
    fireEvent.click(within(drawer).getByRole('button', { name: '触发 / 刷新决策卡' }));
    await waitFor(() => expect(requests.some((r) => r.url.includes('/workitems/40520/prepare?refresh=true'))).toBe(true));
    fireEvent.click(within(drawer).getByRole('button', { name: '标为长期跟进' }));
    await waitFor(() => expect(requests.some((r) => r.method === 'PUT' && r.url.includes('/workitems/40520/mute'))).toBe(true));

    const searchInput = screen.getByPlaceholderText('搜索工单 ID、标题、负责人或推荐方案...');
    fireEvent.change(searchInput, { target: { value: '40520' } });
    expect(screen.getAllByText('ACK Serverless pricing mapping').length).toBeGreaterThanOrEqual(1);
    fireEvent.change(searchInput, { target: { value: 'no-such-item' } });
    expect(screen.getByText('当前分组暂无工单')).toBeInTheDocument();
    fireEvent.change(searchInput, { target: { value: '' } });
    fireEvent.click(screen.getByRole('button', { name: '置顶' }));
    await waitFor(() => expect(requests.some((r) => r.url.includes('/workitems/40520/pin'))).toBe(true));
    fireEvent.click(screen.getAllByRole('button', { name: '标为长期跟进' })[0]);
    await waitFor(() => expect(requests.filter((r) => r.method === 'PUT' && r.url.includes('/mute')).length).toBeGreaterThanOrEqual(2));

    fireEvent.click(screen.getByRole('tab', { name: /全部 \(2\)/ }));
    expect(screen.getByText('Upstream ECS price catalog gap')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('tab', { name: /待人类处理 \(1\)/ }));

    fireEvent.click(screen.getByRole('button', { name: /调度范围/ }));
    expect(await screen.findByText('配置调度范围')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: '保存范围' }));
    await waitFor(() => expect(requests.some((r) => r.method === 'PUT' && r.body && typeof r.body === 'object' && 'scope' in (r.body as object))).toBe(true));

    fireEvent.click(screen.getByRole('button', { name: '高级参数' }));
    expect(await screen.findByText('自动调度高级参数')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: '保存参数' }));
    await waitFor(() => expect(requests.some((r) => r.method === 'PUT' && r.body && typeof r.body === 'object' && 'pollIntervalSeconds' in (r.body as object))).toBe(true));

    fireEvent.click(screen.getByRole('button', { name: /调度范围/ }));
    expect(await screen.findByText('配置调度范围')).toBeInTheDocument();
    fireEvent.click(screen.getAllByRole('button', { name: 'Close' }).at(-1)!);
    fireEvent.click(screen.getByRole('button', { name: '高级参数' }));
    expect(await screen.findByText('自动调度高级参数')).toBeInTheDocument();
    fireEvent.click(screen.getAllByRole('button', { name: 'Close' }).at(-1)!);
  });

  it('handles new unstarted drawer actions, read-only mode and failed loads or mutations', async () => {
    const base = makeSnapshot();
    const newItem: WorkitemEntryVO = {
      ...base.workitems[0],
      id: 40522,
      title: 'Fresh unstarted item',
      classification: 'NEW_UNSTARTED',
      card: null,
      blockReason: null,
      recommendedOptionLabel: null,
      guard: { ...base.workitems[0].guard, workitemId: 40522, circuitBroken: true, muted: false },
    };
    const requests: Array<{ url: string; body: unknown }> = [];
    server.use(
      http.get('/api/autopilot/snapshot', () => HttpResponse.json({
        success: true, code: '0',
        data: makeSnapshot({ workitems: [...base.workitems, newItem] }),
      })),
      http.post('/api/autopilot/workitems/:id/start', ({ request }) => {
        requests.push({ url: request.url, body: null });
        return HttpResponse.json({ success: true, code: '0', data: makeSnapshot({ workitems: [...base.workitems, newItem] }) });
      }),
      http.post('/api/autopilot/workitems/:id/reset-guard', ({ request }) => {
        requests.push({ url: request.url, body: null });
        return HttpResponse.json({ success: true, code: '0', data: makeSnapshot({ workitems: [...base.workitems, newItem] }) });
      }),
    );

    renderPage();
    expect(await screen.findByText('mac-mini-ajin')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('tab', { name: /未启动 NEW \(1\)/ }));
    fireEvent.click(screen.getByText('Fresh unstarted item'));
    const drawer = await screen.findByTestId('autopilot-decision-drawer');
    fireEvent.click(within(drawer).getByRole('button', { name: '解除熔断保护' }));
    await waitFor(() => expect(requests.some((r) => r.url.includes('/workitems/40522/reset-guard'))).toBe(true));
    fireEvent.click(within(drawer).getByRole('button', { name: '立即启动交付' }));
    await waitFor(() => expect(requests.some((r) => r.url.includes('/workitems/40522/start'))).toBe(true));
  });

  it('shows read-only mode, strict scope label and failure states', async () => {
    useAuthStore.getState().setCurrentWorkspace({ id: 10015, name: 'Pricing', description: '' }, 'READ_ONLY');
    const strictSnapshot = makeSnapshot({
      scopeStats: { mode: 'STRICT', active: true, totalScanned: 2, inScopeCount: 1, outOfScopeCount: 1, pinnedCount: 0 },
    });
    server.use(
      http.get('/api/autopilot/snapshot', () => HttpResponse.json({ success: true, code: '0', data: strictSnapshot })),
    );
    renderPage();
    expect(await screen.findByText('mac-mini-ajin')).toBeInTheDocument();
    expect(screen.getByText('当前账号在派发域仅具只读权限，可查看实时队列与审计，无法启停调度或执行干预。')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /严格范围 \(1\)/ })).toBeDisabled();
    cleanup();

    server.use(
      http.get('/api/autopilot/snapshot', () => HttpResponse.json({
        success: true, code: '0',
        data: makeSnapshot({
          scopeStats: { mode: 'PRIORITY_FIRST', active: true, totalScanned: 2, inScopeCount: 2, outOfScopeCount: 0, pinnedCount: 0 },
        }),
      })),
    );
    renderPage();
    expect(await screen.findByRole('button', { name: /优先范围 \(2\)/ })).toBeInTheDocument();
    cleanup();

    server.use(
      http.get('/api/autopilot/snapshot', () => HttpResponse.error()),
    );
    renderPage();
    expect(await screen.findByText('加载自动调度快照失败')).toBeInTheDocument();
    cleanup();

    useAuthStore.getState().setCurrentWorkspace({ id: 10015, name: 'Pricing', description: '' }, 'READ_WRITE');
    server.use(
      http.get('/api/autopilot/snapshot', () => HttpResponse.json({ success: true, code: '0', data: makeSnapshot() })),
      http.put('/api/autopilot/config', () => HttpResponse.error()),
    );
    renderPage();
    expect(await screen.findByText('mac-mini-ajin')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: '自动补位运行中' }));
    expect(await screen.findByText('操作失败，请稍后重试')).toBeInTheDocument();
  });

  it('surfaces backend error detail when an autopilot mutation fails', async () => {
    const initial = makeSnapshot();
    server.use(
      http.get('/api/autopilot/snapshot', () => HttpResponse.json({ success: true, code: '0', data: initial })),
      http.post('/api/autopilot/workitems/40520/apply', () => HttpResponse.json(
        { success: false, code: '40900', message: '工单或决策已变化，请刷新后重试。', data: null, traceId: null },
        { status: 409 },
      )),
    );

    renderPage();

    await userEvent.click(await screen.findByText('ACK Serverless pricing mapping'));
    await userEvent.click(await screen.findByRole('button', { name: '执行此方案' }));

    expect(await screen.findByText('工单或决策已变化，请刷新后重试。')).toBeInTheDocument();
  });

  it('marks human-gated workitems as resolved and moves them to auto-ready', async () => {
    const initial = makeSnapshot();
    const humanCardItem: WorkitemEntryVO = {
      ...initial.workitems[0],
      classification: 'HUMAN_ACTION',
      card: {
        ...initial.workitems[0].card!,
        kind: 'HANDOFF',
        nextOwner: 'HUMAN_ACTION',
        options: [
          {
            label: 'Merge two CRs and release',
            instruction: 'Human merges both CRs.',
            tradeoff: 'Manual merge required.',
            answer: null,
            targetAgentId: null,
            targetAgentName: null,
            actor: 'HUMAN',
          },
        ],
      },
    };
    const resolvedItem: WorkitemEntryVO = {
      ...humanCardItem,
      classification: 'AUTO_READY',
      canAutoDispatch: true,
      blockReason: null,
      card: {
        ...humanCardItem.card!,
        revision: 2,
        nextOwner: 'AUTO_AGENT',
        autoExecutable: true,
        options: [
          {
            label: '人类已解决，交由 Ajin 继续处理',
            instruction: '人类已解决前置阻塞事项，请继续处理。',
            tradeoff: '已转入可自动推进',
            answer: null,
            targetAgentId: 10064,
            targetAgentName: 'Ajin',
            actor: 'AGENT',
          },
        ],
      },
    };
    const resolvedPayloads: unknown[] = [];
    server.use(
      http.get('/api/autopilot/snapshot', () => HttpResponse.json({
        success: true, code: '0',
        data: makeSnapshot({ workitems: [humanCardItem, initial.workitems[1]] }),
      })),
      http.post('/api/autopilot/workitems/40520/human-resolved', async ({ request }) => {
        resolvedPayloads.push(await request.json());
        return HttpResponse.json({
          success: true, code: '0',
          data: makeSnapshot({ workitems: [resolvedItem, initial.workitems[1]] }),
        });
      }),
    );

    renderPage();

    await userEvent.click(await screen.findByText('ACK Serverless pricing mapping'));
    const drawer = await screen.findByTestId('autopilot-decision-drawer');
    expect(within(drawer).getByText('需人工处理')).toBeInTheDocument();
    await userEvent.click(within(drawer).getByRole('button', { name: '人类已解决' }));

    await waitFor(() => expect(resolvedPayloads).toEqual([
      { decisionId: 9001, revision: 1, optionIndex: 0 },
    ]));
    expect(await screen.findByText('已标记人类解决，工单已转入可自动推进')).toBeInTheDocument();
    expect(await screen.findByRole('tab', { name: /可自动推进 \(1\)/ })).toBeInTheDocument();
  });
});
