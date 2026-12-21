import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { MemoryRouter } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { useAuthStore } from '@/shared/auth/store';
import { i18n } from '@/shared/i18n';
import { DisplayModeProvider } from '@/shared/layout/DisplayModeProvider';
import { OfficePage } from './OfficePage';
import { loadOffice } from './api';
import type { OfficeSnapshot } from './model';
import { LiveOfficeAnimator, type VisualState } from './scene/visual';

let animator: VisualState;
let tick: (() => void) | undefined;
let reconnect: (() => void) | undefined;
vi.mock('./OfficeScene', () => ({ OfficeScene: (props: { visual: VisualState; onTick?: () => void }) => {
  animator = props.visual; tick = props.onTick; return null;
} }));
vi.mock('./api', () => ({ loadOffice: vi.fn(), COMPLETION_DAYS: 30 }));
vi.mock('@/shared/realtime/useRealtime', () => ({ useRealtime: (_: string, options: { onReconnect?: () => void }) => {
  reconnect = options.onReconnect;
} }));
vi.mock('./insights', () => ({ useOfficeInsights: () => ({ metrics: {}, activities: [
  { id: 'real-event', title: 'Real activity', status: 'running', occurredAt: 0, employee: 'Real employee' },
], refresh: vi.fn() }) }));

afterEach(() => { useAuthStore.getState().clear(); vi.clearAllMocks(); });

it('counts only verified work and refreshes decisions on reconnect', async () => {
  await i18n.changeLanguage('zh-CN');
  useAuthStore.setState({ currentWorkspace: { id: 1, name: 'Workspace', description: '' } });
  const source: OfficeSnapshot = {
    counts: { pending: 0, active: 27, done: 0 }, tasks: { pending: [], active: [], done: [] },
    updatedAt: '', partialFailure: false, events: [],
    decisionItems: [
      { workitemId: 85, title: 'Awaiting confirmation', agentId: 18 },
      { workitemId: 86, title: 'Assignment could not be confirmed', agentId: null },
    ],
    members: [11, 13, 18].map(id => ({ id, name: `Person ${id}`, group: 'engineering', role: '', chief: false,
      state: id === 11 ? 'paused' : id === 18 ? 'waiting' : 'unknown', runningTasks: 0,
      runtimeUnconfirmed: id === 13, heartbeat: null, squads: [], workitemIds: [] })),
  };
  vi.mocked(loadOffice).mockResolvedValue(source);
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const { unmount } = render(<QueryClientProvider client={client}><MemoryRouter><OfficePage /></MemoryRouter></QueryClientProvider>);
  expect(await screen.findByText('0 位工作中 · 场景显示 3 位')).toBeInTheDocument();
  expect(screen.getByText('执行器忙碌，任务待确认')).toBeInTheDocument();
  const dialogPrototype = HTMLDialogElement.prototype;
  const showModal = dialogPrototype.showModal;
  const close = dialogPrototype.close;
  dialogPrototype.showModal = function () { this.open = true; };
  dialogPrototype.close = function () { this.open = false; };
  try {
    fireEvent.click(screen.getByRole('button', { name: '待人工决策的工单 · 2' }));
    expect(screen.getByRole('link', { name: 'Awaiting confirmation' })).toHaveAttribute('href', '/workitems/85');
    expect(screen.getByRole('link', { name: 'Assignment could not be confirmed' })).toHaveAttribute('href', '/workitems/86');
    fireEvent.click(screen.getByRole('button', { name: '关闭' }));
  } finally {
    dialogPrototype.showModal = showModal;
    dialogPrototype.close = close;
  }
  expect(animator.agents.find(agent => agent.memberId === 18)?.state).toBe('decision');
  vi.mocked(loadOffice).mockResolvedValue({ ...source, decisionItems: [],
    members: source.members!.map(member => member.id === 18 ? { ...member, state: 'idle' } : member),
  });
  act(() => reconnect?.());
  await waitFor(() => expect(screen.queryByRole('button', { name: '待人工决策的工单 · 2' })).not.toBeInTheDocument());
  expect(animator.agents.find(agent => agent.memberId === 18)?.state).toBe('idle');
  unmount(); client.clear();
});

it('updates the board from simulated claims and deliveries, then restores the refreshed real totals and feed', async () => {
  await i18n.changeLanguage('zh-CN');
  useAuthStore.setState({ currentWorkspace: { id: 1, name: 'Workspace', description: '' } });
  const source: OfficeSnapshot = {
    counts: { pending: 91, active: 82, done: 73 }, tasks: { pending: [], active: [], done: [] },
    updatedAt: '', partialFailure: false, events: [], decisionItems: [],
    members: [1, 2, 3].map(id => ({ id, name: `Person ${id}`, group: 'engineering', role: '', chief: false,
      state: 'idle', runningTasks: 0, heartbeat: null, squads: [], workitemIds: [] })),
  };
  vi.mocked(loadOffice).mockResolvedValue(source);
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const { container, unmount } = render(<QueryClientProvider client={client}><MemoryRouter><OfficePage /></MemoryRouter></QueryClientProvider>);
  const values = () => [...container.querySelectorAll('.awo-metric .awo-number')].map(node => node.getAttribute('aria-label'));
  await waitFor(() => expect(values()).toEqual(['91', '82', '73']));
  fireEvent.click(screen.getByRole('button', { name: '模拟工作' }));
  await waitFor(() => expect(values()).toEqual(['3', '2', '0']));
  expect(screen.queryByText('Real activity')).not.toBeInTheDocument();
  act(() => { for (let i = 0; i < 1200; i++) animator.advance(.1); tick?.(); });
  expect(Number(values()[2])).toBeGreaterThan(0);
  expect(container.querySelectorAll('[data-event-id]').length).toBeGreaterThan(0);
  expect(container.querySelector('[data-event-id] a')).toBeNull();
  act(() => client.setQueryData(['office', 1], { ...source, counts: { pending: 90, active: 83, done: 74 } }));
  await waitFor(() => expect(values()).not.toEqual(['90', '83', '74']));
  fireEvent.click(screen.getByRole('button', { name: '结束模拟' }));
  await waitFor(() => expect(values()).toEqual(['90', '83', '74']));
  expect(screen.getByText('Real activity')).toBeInTheDocument();
  expect(source.counts).toEqual({ pending: 91, active: 82, done: 73 });
  unmount(); client.clear();
});

it('counts confirmed design and clarification conversations without changing the member labels', async () => {
  await i18n.changeLanguage('zh-CN');
  useAuthStore.setState({ currentWorkspace: { id: 1, name: 'Workspace', description: '' } });
  const source: OfficeSnapshot = {
    counts: { pending: 0, active: 0, done: 0 }, tasks: { pending: [], active: [], done: [] },
    updatedAt: '', partialFailure: false, events: [], decisionItems: [],
    members: [1, 2, 3].map(id => ({ id, name: `Person ${id}`, group: 'product', role: '', chief: false,
      state: id === 2 ? 'working' : 'idle', runningTasks: id === 2 ? 1 : 0,
      conversationRunning: true, workitemConversationRunning: id !== 3,
      heartbeat: null, squads: [], workitemIds: id === 2 ? ['25'] : [] })),
  };
  vi.mocked(loadOffice).mockResolvedValue(source);
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const { unmount } = render(<QueryClientProvider client={client}><MemoryRouter><OfficePage /></MemoryRouter></QueryClientProvider>);
  expect(await screen.findByText('2 位工作中 · 场景显示 3 位')).toBeInTheDocument();
  expect(screen.getByRole('button', { name: /Person 1.*会话处理中/ })).toBeInTheDocument();
  expect(screen.getByRole('button', { name: /Person 3.*会话处理中/ })).toBeInTheDocument();
  act(() => client.setQueryData(['office', 1], {
    ...source,
    members: source.members?.map(member => member.id === 1
      ? { ...member, conversationRunning: false, workitemConversationRunning: false } : member),
  }));
  expect(await screen.findByText('1 位工作中 · 场景显示 3 位')).toBeInTheDocument();
  expect(screen.getByRole('button', { name: /Person 1.*休息中/ })).toBeInTheDocument();
  unmount(); client.clear();
});

function squadSnapshot(): OfficeSnapshot {
  return {
    counts: { pending: 0, active: 0, done: 0 }, tasks: { pending: [], active: [], done: [] },
    updatedAt: '', partialFailure: false, events: [], decisionItems: [],
    members: [
      { id: 1, name: 'Alice', group: 'engineering', role: '', chief: false, state: 'idle', runningTasks: 0,
        heartbeat: null, squads: [{ id: 10, name: 'Alpha' }], workitemIds: [] },
      { id: 2, name: 'Bob', group: 'engineering', role: '', chief: false, state: 'idle', runningTasks: 0,
        heartbeat: null, squads: [{ id: 20, name: 'Beta' }], workitemIds: [] },
    ],
  };
}

it('filters the mobile roster and sheet selection from the squad select', async () => {
  await i18n.changeLanguage('zh-CN');
  useAuthStore.setState({ currentWorkspace: { id: 1, name: 'Workspace', description: '' } });
  vi.mocked(loadOffice).mockResolvedValue(squadSnapshot());
  const userAgent = vi.spyOn(navigator, 'userAgent', 'get').mockReturnValue('Mozilla/5.0 (iPhone) Mobile');
  localStorage.clear();
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const { container, unmount } = render(
    <DisplayModeProvider>
      <QueryClientProvider client={client}><MemoryRouter><OfficePage /></MemoryRouter></QueryClientProvider>
    </DisplayModeProvider>,
  );
  try {
    expect(await screen.findByRole('button', { name: /Alice/ })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Bob/ })).toBeInTheDocument();

    fireEvent.mouseDown(screen.getByRole('combobox', { name: '小队' }));
    fireEvent.click(await screen.findByText('Beta', { selector: '.ant-select-item-option-content' }));

    await waitFor(() => expect(screen.queryByRole('button', { name: /Alice/ })).not.toBeInTheDocument());
    expect(screen.getByRole('button', { name: /Bob/ })).toBeInTheDocument();
    expect(container.querySelector('.awo-team-filter .ant-select-selection-item')?.textContent).toBe('Beta');
  } finally {
    unmount(); client.clear();
    userAgent.mockRestore();
    delete document.documentElement.dataset.uiLayout;
    localStorage.clear();
  }
});

it('filters the desktop scene from the native squad select', async () => {
  await i18n.changeLanguage('zh-CN');
  useAuthStore.setState({ currentWorkspace: { id: 1, name: 'Workspace', description: '' } });
  const source = squadSnapshot();
  vi.mocked(loadOffice).mockResolvedValue(source);
  const syncSpy = vi.spyOn(LiveOfficeAnimator.prototype, 'sync');
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const { unmount } = render(<QueryClientProvider client={client}><MemoryRouter><OfficePage /></MemoryRouter></QueryClientProvider>);
  try {
    const select = await screen.findByLabelText('小队') as HTMLSelectElement;
    await waitFor(() => expect(syncSpy).toHaveBeenCalledWith(source, expect.arrayContaining([
      expect.objectContaining({ id: 1 }), expect.objectContaining({ id: 2 }),
    ])));
    syncSpy.mockClear();

    fireEvent.change(select, { target: { value: '20' } });

    expect(select.value).toBe('20');
    await waitFor(() => {
      const scoped = syncSpy.mock.calls.at(-1)?.[1];
      expect(scoped?.map(member => member.id)).toEqual([2]);
    });
  } finally {
    syncSpy.mockRestore();
    unmount(); client.clear();
  }
});
