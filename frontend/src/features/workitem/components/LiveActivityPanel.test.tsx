import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, act, within, fireEvent, waitFor } from '@testing-library/react';

vi.mock('../useLiveActivity', () => ({
  useLiveActivity: vi.fn(),
}));

import { useLiveActivity } from '../useLiveActivity';
import { LiveActivityPanel } from './LiveActivityPanel';
import { i18n } from '@/shared/i18n';
import type { LiveActivityAction } from '@/shared/types/workitem';

const mockUseLiveActivity = vi.mocked(useLiveActivity);

function buildAction(overrides: Partial<LiveActivityAction> = {}): LiveActivityAction {
  return {
    eventId: 'e1',
    seq: 1,
    eventTime: '2026-09-02T10:00:00Z',
    eventType: 'step.started',
    actionType: 'SDLC_STEP',
    summary: '开始编码实现',
    status: 'RUNNING',
    stepId: 100,
    stepKey: 'coding',
    stepName: '编码实现',
    agentId: 5,
    dispatchId: 10,
    attempt: 1,
    ...overrides,
  };
}

describe('LiveActivityPanel', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('renders nothing when dispatchId is null', () => {
    mockUseLiveActivity.mockReturnValue({
      actions: [], currentAction: null, lastUpdatedAt: null, lastSeq: null,
      truncated: false, awaitingRuntime: false, loading: false, error: null,
    });
    const { container } = render(<LiveActivityPanel dispatchId={null} />);
    expect(container.innerHTML).toBe('');
  });

  it('shows awaiting message when no events yet', () => {
    mockUseLiveActivity.mockReturnValue({
      actions: [], currentAction: null, lastUpdatedAt: null, lastSeq: null,
      truncated: false, awaitingRuntime: true, loading: false, error: null,
    });
    render(<LiveActivityPanel dispatchId={10} />);
    expect(screen.getByTestId('live-activity-awaiting')).toBeTruthy();
    expect(screen.getByText(/正在等待 Agent 上报实时动作/)).toBeTruthy();
  });

  it('shows loading spinner initially', () => {
    mockUseLiveActivity.mockReturnValue({
      actions: [], currentAction: null, lastUpdatedAt: null, lastSeq: null,
      truncated: false, awaitingRuntime: false, loading: true, error: null,
    });
    render(<LiveActivityPanel dispatchId={10} />);
    expect(screen.getByText(/加载实时动态/)).toBeTruthy();
  });

  it('renders current action prominently', () => {
    const action = buildAction({ summary: '正在执行测试' });
    mockUseLiveActivity.mockReturnValue({
      actions: [action], currentAction: action, lastUpdatedAt: '2026-09-02T10:00:00Z',
      lastSeq: 1, truncated: false, awaitingRuntime: false, loading: false, error: null,
    });
    render(<LiveActivityPanel dispatchId={10} />);
    expect(screen.getByTestId('live-activity-panel')).toBeTruthy();
    expect(screen.getByTestId('live-activity-current').textContent).toContain('正在执行测试');
  });

  it.each([
    ['RECOVERING', '执行器正在恢复任务'],
    ['UNKNOWN', '执行器连接状态暂不可确认，等待恢复'],
  ] as const)('shows %s health instead of a stale running action', (runtimeState, message) => {
    const action = buildAction();
    mockUseLiveActivity.mockReturnValue({
      actions: [action], currentAction: action, lastUpdatedAt: null, lastSeq: 1,
      truncated: false, awaitingRuntime: false, loading: false, error: null,
      runtimeState,
    });
    render(<LiveActivityPanel dispatchId={10} />);
    expect(screen.getByText(message)).toBeTruthy();
    expect(screen.queryByTestId('live-activity-current')).toBeNull();
    expect(screen.getByTestId('live-activity-timeline')).toBeTruthy();
  });

  it('shows the model/credential failure instead of a stale running repo action', () => {
    const stale = buildAction({ actionType: 'REPO_PREPARE', summary: '准备工作仓库', status: 'RUNNING' });
    const failure = {
      state: 'FAILED', category: 'agent_error.provider_auth_or_access', stage: 'MODEL_CATALOG_EMPTY',
      catalogEmpty: true, retryable: false, manualActionRequired: true,
      message: 'qoder could not switch to model "dfmodel": session/set_model: Invalid or unavailable model; this session exposed no models',
      occurredAt: '2026-09-02T10:00:00Z',
    };
    mockUseLiveActivity.mockReturnValue({
      actions: [stale], currentAction: stale, lastUpdatedAt: '2026-09-02T10:00:00Z',
      lastSeq: 1, truncated: false, awaitingRuntime: false, loading: false, error: null, failure,
    });
    const { container } = render(<LiveActivityPanel dispatchId={10} />);
    const banner = screen.getByTestId('live-activity-failure');
    expect(banner.textContent).toContain('模型或凭证不可用：模型目录为空');
    expect(banner.textContent).toContain('this session exposed no models');
    expect(screen.queryByTestId('live-activity-current')).toBeNull();
    expect(within(banner).queryByText('准备工作仓库')).toBeNull();
    expect(container.querySelector('.ant-typography-copy')).toBeTruthy();
  });

  it('shows the model failure in summary and feed modes', () => {
    const stale = buildAction({ actionType: 'REPO_PREPARE', summary: '准备工作仓库', status: 'RUNNING' });
    const failure = {
      state: 'FAILED', category: 'agent_error.model_not_found_or_unavailable', stage: 'MODEL_UNAVAILABLE',
      catalogEmpty: false, retryable: false, manualActionRequired: true,
      message: 'qoder could not switch to model "dfmodel": session/set_model: Invalid or unavailable model',
      occurredAt: null,
    };
    mockUseLiveActivity.mockReturnValue({
      actions: [stale], currentAction: stale, lastUpdatedAt: null, lastSeq: 1,
      truncated: false, awaitingRuntime: false, loading: false, error: null, failure,
    });
    const summary = render(<LiveActivityPanel dispatchId={10} summaryOnly />);
    expect(screen.getByTestId('live-activity-failure').textContent).toContain('所选模型不可用');
    expect(screen.queryByTestId('live-activity-current')).toBeNull();
    summary.unmount();

    render(<LiveActivityPanel dispatchId={10} feed />);
    expect(screen.getByTestId('live-activity-failure').textContent).toContain('所选模型不可用');
    expect(screen.queryByTestId('live-activity-strip')).toBeNull();
  });

  it('shows English health without inventing a current action when history is empty', async () => {
    await act(async () => { await i18n.changeLanguage('en-US'); });
    try {
      mockUseLiveActivity.mockReturnValue({
        actions: [], currentAction: null, lastUpdatedAt: null, lastSeq: null,
        truncated: false, awaitingRuntime: true, loading: false, error: null,
        runtimeState: 'UNKNOWN',
      });
      render(<LiveActivityPanel dispatchId={10} />);
      expect(screen.getByText('Executor connection status is unavailable; waiting for recovery')).toBeTruthy();
      expect(screen.queryByText('Waiting for the agent to report live activity')).toBeNull();
    } finally {
      await act(async () => { await i18n.changeLanguage('zh-CN'); });
    }
  });

  it('renders last updated time', () => {
    const action = buildAction();
    mockUseLiveActivity.mockReturnValue({
      actions: [action], currentAction: action, lastUpdatedAt: '2026-09-02T10:00:00Z',
      lastSeq: 1, truncated: false, awaitingRuntime: false, loading: false, error: null,
    });
    render(<LiveActivityPanel dispatchId={10} />);
    expect(screen.getByTestId('live-activity-updated').textContent).toContain('最近更新于');
  });

  it('renders action timeline in collapse', () => {
    const actions = [
      buildAction({ eventId: 'e1', seq: 1, summary: '准备上下文' }),
      buildAction({ eventId: 'e2', seq: 2, summary: '开始编码', actionType: 'SDLC_STEP' }),
    ];
    mockUseLiveActivity.mockReturnValue({
      actions, currentAction: actions[1], lastUpdatedAt: '2026-09-02T10:00:00Z',
      lastSeq: 2, truncated: false, awaitingRuntime: false, loading: false, error: null,
    });
    render(<LiveActivityPanel dispatchId={10} />);
    expect(screen.getByText(/近期动作（2）/)).toBeTruthy();
  });

  it('shows only the newest five actions while collapsed', () => {
    const actions = Array.from({ length: 7 }, (_, i) =>
      buildAction({ eventId: `e${i + 1}`, seq: i + 1, summary: `action ${i + 1}` }));
    mockUseLiveActivity.mockReturnValue({
      actions, currentAction: null, lastUpdatedAt: '2026-09-02T10:00:00Z',
      lastSeq: 7, truncated: false, awaitingRuntime: false, loading: false, error: null,
    });
    render(<LiveActivityPanel dispatchId={10} />);
    // Collapsed preview keeps the most recent five (action 3..7), never the oldest (CR-2).
    expect(screen.getByText('action 7')).toBeTruthy();
    expect(screen.getByText('action 3')).toBeTruthy();
    expect(screen.queryByText('action 2')).toBeNull();
    expect(screen.queryByText('action 1')).toBeNull();
  });

  it('distinguishes capability loading from actual invocation', () => {
    const actions = ['SKILL_LOAD', 'PLUGIN_LOAD', 'MCP_LOAD', 'SKILL', 'MCP_CALL'].map((actionType, i) =>
      buildAction({ eventId: `e${i}`, seq: i, actionType, summary: null, status: 'COMPLETED' }));
    mockUseLiveActivity.mockReturnValue({
      actions, currentAction: null, lastUpdatedAt: null, lastSeq: 4,
      truncated: false, awaitingRuntime: false, loading: false, error: null,
    });
    render(<LiveActivityPanel dispatchId={10} />);
    for (const label of ['Skill 加载', 'Plugin 加载', 'MCP 加载', 'Skill 调用', 'MCP 调用']) {
      expect(screen.getAllByText(label).length).toBeGreaterThan(0);
    }
  });

  it('shows truncated indicator', () => {
    const actions = Array.from({ length: 5 }, (_, i) => buildAction({ eventId: `e${i}`, seq: i }));
    mockUseLiveActivity.mockReturnValue({
      actions, currentAction: null, lastUpdatedAt: '2026-09-02T10:00:00Z',
      lastSeq: 5, truncated: true, awaitingRuntime: false, loading: false, error: null,
    });
    render(<LiveActivityPanel dispatchId={10} />);
    expect(screen.getByText(/仅显示最近动作/)).toBeTruthy();
  });

  it('does not keep waiting after terminal failure even if the server awaiting flag is stale', () => {
    mockUseLiveActivity.mockReturnValue({
      actions: [], currentAction: null, lastUpdatedAt: null,
      lastSeq: 0, truncated: false, awaitingRuntime: true, loading: false, error: null,
    });
    render(<LiveActivityPanel dispatchId={10} enabled={false} />);
    expect(screen.queryByTestId('live-activity-awaiting')).toBeNull();
    expect(screen.getByTestId('live-activity-empty')).toBeTruthy();
  });

  it('does not show awaiting for completed dispatch with history', () => {
    const actions = [buildAction({ status: 'COMPLETED', summary: '执行完成' })];
    mockUseLiveActivity.mockReturnValue({
      actions, currentAction: null, lastUpdatedAt: '2026-09-02T10:00:00Z',
      lastSeq: 1, truncated: false, awaitingRuntime: false, loading: false, error: null,
    });
    render(<LiveActivityPanel dispatchId={10} enabled={false} />);
    expect(screen.queryByTestId('live-activity-awaiting')).toBeNull();
    expect(screen.getByTestId('live-activity-panel')).toBeTruthy();
  });
  it('uses structured tool metadata in the compact headline and retains raw details and failures', () => {
    const action = buildAction({ actionType: 'MCP_CALL', summaryTarget: 'autowonder.get_dispatch_turn',
      summary: '[OUTPUT TRUNCATED] {"command":"raw diagnostic"}', status: 'FAILED' });
    mockUseLiveActivity.mockReturnValue({ actions: [action], currentAction: action,
      lastUpdatedAt: null, lastSeq: 1, truncated: false, awaitingRuntime: false, loading: false, error: null });
    const view = render(<LiveActivityPanel dispatchId={10} summaryOnly />);
    expect(screen.getByTestId('live-activity-current')).toHaveTextContent('MCP 调用 · autowonder.get_dispatch_turn');
    expect(screen.getByTestId('live-activity-current')).not.toHaveTextContent('OUTPUT TRUNCATED');
    expect(screen.getByText('失败')).toBeInTheDocument();
    view.rerender(<LiveActivityPanel dispatchId={10} />);
    expect(screen.getByTestId('live-activity-current')).toHaveTextContent(action.summary!);
  });

  it('keeps the compact health notice, latest action and updated stamp together', () => {
    const action = buildAction({ actionType: 'MCP_CALL', summaryTarget: 'autowonder.get_dispatch_turn', summary: '调用轨迹' });
    mockUseLiveActivity.mockReturnValue({
      actions: [action], currentAction: action, lastUpdatedAt: '2026-09-02T10:00:00Z',
      lastSeq: 1, truncated: false, awaitingRuntime: false, loading: false, error: null,
      runtimeState: 'RECOVERING',
    });
    render(<LiveActivityPanel dispatchId={10} summaryOnly />);
    expect(screen.getByTestId('live-activity-health')).toHaveTextContent('执行器正在恢复任务');
    expect(screen.getByTestId('live-activity-current')).toHaveTextContent('MCP 调用 · autowonder.get_dispatch_turn');
    expect(screen.getByTestId('live-activity-updated')).toHaveTextContent('最近更新于');
  });

  it('shows stopped artifact delivery instead of a stale uploading action', () => {
    const uploading = buildAction({
      eventId: 'u1', seq: 1, eventType: 'upload.started', actionType: 'ARTIFACT',
      status: 'RUNNING', summary: null,
    });
    mockUseLiveActivity.mockReturnValue({
      actions: [uploading], currentAction: null, lastUpdatedAt: '2026-09-02T10:00:00Z',
      lastSeq: 1, truncated: false, awaitingRuntime: false, loading: false, error: null,
      delivery: {
        state: 'FAILED', code: 'ARTIFACT_RECEIPT_RETRY_EXHAUSTED',
        message: '产物交付失败，自动重试已停止（已尝试 6/6 次，原因 NON_JSON）',
        attempts: 6, maxAttempts: 6, lastFailureAt: '2026-09-02T10:00:00Z', autoRetryStopped: true,
      },
    });
    render(<LiveActivityPanel dispatchId={10} />);
    const banner = screen.getByTestId('live-activity-delivery');
    expect(banner).toHaveTextContent('产物交付失败，自动重试已停止');
    expect(banner).toHaveTextContent('NON_JSON');
    expect(banner.querySelector('.anticon-loading')).toBeNull();
    expect(screen.queryByTestId('live-activity-current')).toBeNull();
  });

  it('uses the delivery diagnostic in summary and feed views without spinning', () => {
    const uploading = buildAction({
      eventId: 'u2', seq: 1, eventType: 'upload.started', actionType: 'ARTIFACT',
      status: 'RUNNING', summary: null,
    });
    mockUseLiveActivity.mockReturnValue({
      actions: [uploading], currentAction: null, lastUpdatedAt: null,
      lastSeq: 1, truncated: false, awaitingRuntime: false, loading: false, error: null,
      delivery: {
        state: 'FAILED', code: 'ARTIFACT_RECEIPT_RETRY_EXHAUSTED',
        message: '产物交付失败，自动重试已停止（已尝试 6/6 次，原因 MISSING_REMOTE_REF）',
        attempts: 6, maxAttempts: 6, lastFailureAt: null, autoRetryStopped: true,
      },
    });
    const view = render(<LiveActivityPanel dispatchId={10} summaryOnly />);
    expect(screen.getByTestId('live-activity-delivery')).toHaveTextContent('MISSING_REMOTE_REF');
    expect(screen.queryByText('生成并上传产物')).toBeNull();

    view.rerender(<LiveActivityPanel dispatchId={10} feed />);
    const strip = screen.getByTestId('live-activity-delivery');
    expect(strip.className).toContain('is-warn');
    expect(strip.querySelector('.anticon-loading')).toBeNull();
    expect(within(strip).getByTestId('live-activity-current')).toHaveTextContent('自动重试已停止');
  });

});

describe('LiveActivityPanel feed strip', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('renders a resident idle strip for the latest completed action', () => {
    const action = buildAction({ status: 'COMPLETED', summary: '已执行测试' });
    mockUseLiveActivity.mockReturnValue({
      actions: [action], currentAction: null, lastUpdatedAt: '2026-09-02T10:00:00Z',
      lastSeq: 1, truncated: false, awaitingRuntime: false, loading: false, error: null,
    });
    render(<LiveActivityPanel dispatchId={10} feed />);
    const strip = screen.getByTestId('live-activity-strip');
    expect(strip.className).toContain('is-idle');
    const text = within(strip).getByTestId('live-activity-current');
    expect(text).toHaveTextContent('已执行测试');
    expect(strip.querySelector('.anticon-loading')).toBeNull();
    expect(strip.querySelector('.live-activity-feed-dot')).not.toBeNull();
  });

  it('keeps the strip mounted across RUNNING → COMPLETED → RUNNING', () => {
    const running = buildAction({ eventId: 'e1', seq: 1, status: 'RUNNING', summary: '正在执行测试' });
    const completed = buildAction({ eventId: 'e2', seq: 2, status: 'COMPLETED', summary: '测试完成' });
    mockUseLiveActivity.mockReturnValue({
      actions: [running], currentAction: running, lastUpdatedAt: null,
      lastSeq: 1, truncated: false, awaitingRuntime: false, loading: false, error: null,
    });
    const view = render(<LiveActivityPanel dispatchId={10} feed />);
    let strip = screen.getByTestId('live-activity-strip');
    expect(strip.className).not.toContain('is-idle');
    expect(strip.querySelector('.anticon-loading')).not.toBeNull();

    mockUseLiveActivity.mockReturnValue({
      actions: [running, completed], currentAction: null, lastUpdatedAt: null,
      lastSeq: 2, truncated: false, awaitingRuntime: false, loading: false, error: null,
    });
    view.rerender(<LiveActivityPanel dispatchId={10} feed />);
    strip = screen.getByTestId('live-activity-strip');
    expect(strip.className).toContain('is-idle');
    expect(strip.querySelector('.anticon-loading')).toBeNull();
    expect(screen.getByTestId('live-activity-current')).toHaveTextContent('测试完成');

    const next = buildAction({ eventId: 'e3', seq: 3, status: 'RUNNING', summary: '再次执行' });
    mockUseLiveActivity.mockReturnValue({
      actions: [running, completed, next], currentAction: next, lastUpdatedAt: null,
      lastSeq: 3, truncated: false, awaitingRuntime: false, loading: false, error: null,
    });
    view.rerender(<LiveActivityPanel dispatchId={10} feed />);
    strip = screen.getByTestId('live-activity-strip');
    expect(strip.className).not.toContain('is-idle');
    expect(strip.querySelector('.anticon-loading')).not.toBeNull();
    expect(screen.getByTestId('live-activity-current')).toHaveTextContent('再次执行');
  });

  it('moves the health message into the same strip without spinning', () => {
    const action = buildAction({ status: 'RUNNING', summary: '正在执行测试' });
    mockUseLiveActivity.mockReturnValue({
      actions: [action], currentAction: action, lastUpdatedAt: null,
      lastSeq: 1, truncated: false, awaitingRuntime: false, loading: false, error: null,
      runtimeState: 'RECOVERING',
    });
    render(<LiveActivityPanel dispatchId={10} feed />);
    const strip = screen.getByTestId('live-activity-strip');
    expect(strip.className).toContain('is-warn');
    const health = within(strip).getByTestId('live-activity-health');
    expect(health).toHaveTextContent('执行器正在恢复任务');
    expect(health).toHaveAttribute('role', 'status');
    expect(screen.queryByTestId('live-activity-current')).toBeNull();
    expect(strip.querySelector('.anticon-loading')).toBeNull();
  });

  it('renders the idle strip for a latest FAILED action', () => {
    const action = buildAction({ status: 'FAILED', summary: '执行失败' });
    mockUseLiveActivity.mockReturnValue({
      actions: [action], currentAction: null, lastUpdatedAt: null,
      lastSeq: 1, truncated: false, awaitingRuntime: false, loading: false, error: null,
    });
    render(<LiveActivityPanel dispatchId={10} feed />);
    const strip = screen.getByTestId('live-activity-strip');
    expect(strip.className).toContain('is-idle');
    expect(strip.querySelector('.anticon-loading')).toBeNull();
    expect(strip.querySelector('.live-activity-feed-dot')).not.toBeNull();
    expect(screen.getByTestId('live-activity-current')).toHaveTextContent('执行失败');
  });

  it('keeps the same strip node when a compensation refresh returns unchanged data', () => {
    const action = buildAction({ status: 'RUNNING', summary: '正在执行测试' });
    mockUseLiveActivity.mockReturnValue({
      actions: [action], currentAction: action, lastUpdatedAt: '2026-09-02T10:00:00Z',
      lastSeq: 1, truncated: false, awaitingRuntime: false, loading: false, error: null,
    });
    const view = render(<LiveActivityPanel dispatchId={10} feed />);
    const before = screen.getByTestId('live-activity-strip');
    view.rerender(<LiveActivityPanel dispatchId={10} feed />);
    const after = screen.getByTestId('live-activity-strip');
    expect(after).toBe(before);
    expect(after.className).not.toContain('is-idle');
  });

  it('renders an idle history strip that never spins', () => {
    const action = buildAction({ status: 'RUNNING', summary: '历史中的运行动作' });
    mockUseLiveActivity.mockReturnValue({
      actions: [action], currentAction: action, lastUpdatedAt: null,
      lastSeq: 1, truncated: false, awaitingRuntime: false, loading: false, error: null,
    });
    render(<LiveActivityPanel dispatchId={10} feed enabled={false} />);
    const strip = screen.getByTestId('live-activity-strip');
    expect(strip.className).toContain('is-idle');
    expect(strip.querySelector('.anticon-loading')).toBeNull();
    expect(screen.getByTestId('live-activity-current')).toHaveTextContent('历史中的运行动作');
  });

  it('falls back to the action type label when the summary is missing', () => {
    const known = buildAction({ status: 'COMPLETED', summary: null, actionType: 'MCP_CALL' });
    mockUseLiveActivity.mockReturnValue({
      actions: [known], currentAction: null, lastUpdatedAt: null,
      lastSeq: 1, truncated: false, awaitingRuntime: false, loading: false, error: null,
    });
    const knownView = render(<LiveActivityPanel dispatchId={10} feed />);
    expect(screen.getByTestId('live-activity-current')).toHaveTextContent('MCP 调用');
    knownView.unmount();

    const unknown = buildAction({ status: 'COMPLETED', summary: null, actionType: 'CUSTOM_UNKNOWN' });
    mockUseLiveActivity.mockReturnValue({
      actions: [unknown], currentAction: null, lastUpdatedAt: null,
      lastSeq: 1, truncated: false, awaitingRuntime: false, loading: false, error: null,
    });
    render(<LiveActivityPanel dispatchId={10} feed />);
    expect(screen.getByTestId('live-activity-current')).toHaveTextContent('CUSTOM_UNKNOWN');
  });

  it('exposes the full summary through a tooltip instead of a native title', async () => {
    const longSummary = `命令执行 · npm run aw-diag -- --payload=req_${'0123456789abcdef'.repeat(9)}`;
    const action = buildAction({ status: 'COMPLETED', summary: longSummary });
    mockUseLiveActivity.mockReturnValue({
      actions: [action], currentAction: null, lastUpdatedAt: null,
      lastSeq: 1, truncated: false, awaitingRuntime: false, loading: false, error: null,
    });
    render(<LiveActivityPanel dispatchId={10} feed />);
    const text = screen.getByTestId('live-activity-current');
    expect(text.getAttribute('title')).toBeNull();
    fireEvent.mouseEnter(screen.getByTestId('live-activity-strip'));
    await waitFor(() => {
      expect(document.querySelector('.ant-tooltip-inner')?.textContent).toBe(longSummary);
    }, { timeout: 3000 });
  });

  it('expands the strip on click and collapses it again', () => {
    const action = buildAction({ status: 'COMPLETED', summary: '已执行测试' });
    mockUseLiveActivity.mockReturnValue({
      actions: [action], currentAction: null, lastUpdatedAt: null,
      lastSeq: 1, truncated: false, awaitingRuntime: false, loading: false, error: null,
    });
    render(<LiveActivityPanel dispatchId={10} feed />);
    const strip = screen.getByTestId('live-activity-strip');
    expect(strip.getAttribute('aria-expanded')).toBe('false');
    expect(strip.className).not.toContain('is-expanded');

    fireEvent.click(strip);
    expect(strip.className).toContain('is-expanded');
    expect(strip.getAttribute('aria-expanded')).toBe('true');

    fireEvent.click(strip);
    expect(strip.className).not.toContain('is-expanded');
    expect(strip.getAttribute('aria-expanded')).toBe('false');
  });

  it('toggles the strip with Enter and Space but ignores other keys', () => {
    const action = buildAction({ status: 'RUNNING', summary: '正在执行测试' });
    mockUseLiveActivity.mockReturnValue({
      actions: [action], currentAction: action, lastUpdatedAt: null,
      lastSeq: 1, truncated: false, awaitingRuntime: false, loading: false, error: null,
    });
    render(<LiveActivityPanel dispatchId={10} feed />);
    const strip = screen.getByTestId('live-activity-strip');

    fireEvent.keyDown(strip, { key: 'Enter' });
    expect(strip.getAttribute('aria-expanded')).toBe('true');
    fireEvent.keyDown(strip, { key: 'Tab' });
    expect(strip.getAttribute('aria-expanded')).toBe('true');
    fireEvent.keyDown(strip, { key: ' ' });
    expect(strip.getAttribute('aria-expanded')).toBe('false');
  });

  it('collapses an expanded strip when the spotlight changes', () => {
    const first = buildAction({ eventId: 'e1', seq: 1, status: 'RUNNING', summary: '正在执行测试' });
    mockUseLiveActivity.mockReturnValue({
      actions: [first], currentAction: first, lastUpdatedAt: null,
      lastSeq: 1, truncated: false, awaitingRuntime: false, loading: false, error: null,
    });
    const view = render(<LiveActivityPanel dispatchId={10} feed />);
    const strip = screen.getByTestId('live-activity-strip');
    fireEvent.click(strip);
    expect(strip.className).toContain('is-expanded');

    const next = buildAction({ eventId: 'e2', seq: 2, status: 'RUNNING', summary: '再次执行' });
    mockUseLiveActivity.mockReturnValue({
      actions: [first, next], currentAction: next, lastUpdatedAt: null,
      lastSeq: 2, truncated: false, awaitingRuntime: false, loading: false, error: null,
    });
    view.rerender(<LiveActivityPanel dispatchId={10} feed />);
    const nextStrip = screen.getByTestId('live-activity-strip');
    expect(nextStrip.className).not.toContain('is-expanded');
    expect(nextStrip.getAttribute('aria-expanded')).toBe('false');
    expect(screen.getByTestId('live-activity-current')).toHaveTextContent('再次执行');
  });

  it('expands a single feed row on click without affecting its siblings', () => {
    const actions = [
      buildAction({ eventId: 'e1', seq: 1, status: 'COMPLETED', summary: '第一条动作' }),
      buildAction({ eventId: 'e2', seq: 2, status: 'COMPLETED', summary: '第二条动作' }),
    ];
    mockUseLiveActivity.mockReturnValue({
      actions, currentAction: null, lastUpdatedAt: null,
      lastSeq: 2, truncated: false, awaitingRuntime: false, loading: false, error: null,
    });
    const { container } = render(<LiveActivityPanel dispatchId={10} feed />);
    const rows = container.querySelectorAll('.live-activity-feed-row');
    expect(rows).toHaveLength(2);
    const [firstRow, secondRow] = rows;
    expect(firstRow.getAttribute('aria-expanded')).toBe('false');

    fireEvent.click(firstRow);
    expect(firstRow.className).toContain('is-expanded');
    expect(firstRow.getAttribute('aria-expanded')).toBe('true');
    expect(secondRow.className).not.toContain('is-expanded');

    fireEvent.keyDown(firstRow, { key: 'Enter' });
    expect(firstRow.className).not.toContain('is-expanded');
    expect(firstRow.getAttribute('aria-expanded')).toBe('false');
  });

  it('exposes the full row summary through a tooltip', async () => {
    const longSummary = `检索/读取 · rg -n "live-activity" ${'frontend/src/'.repeat(12)}`;
    const action = buildAction({ status: 'COMPLETED', summary: longSummary });
    mockUseLiveActivity.mockReturnValue({
      actions: [action], currentAction: null, lastUpdatedAt: null,
      lastSeq: 1, truncated: false, awaitingRuntime: false, loading: false, error: null,
    });
    const { container } = render(<LiveActivityPanel dispatchId={10} feed />);
    const text = container.querySelector('.live-activity-feed-text') as HTMLElement;
    const row = container.querySelector('.live-activity-feed-row') as HTMLElement;
    expect(text.getAttribute('title')).toBeNull();
    fireEvent.mouseEnter(row);
    await waitFor(() => {
      expect(document.querySelector('.ant-tooltip-inner')?.textContent).toBe(longSummary);
    }, { timeout: 3000 });
  });

  it('renders no strip for loading, awaiting or empty branches', () => {
    mockUseLiveActivity.mockReturnValue({
      actions: [], currentAction: null, lastUpdatedAt: null, lastSeq: null,
      truncated: false, awaitingRuntime: false, loading: true, error: null,
    });
    const loading = render(<LiveActivityPanel dispatchId={10} feed />);
    expect(screen.queryByTestId('live-activity-strip')).toBeNull();
    expect(screen.getByText(/加载实时动态/)).toBeTruthy();
    loading.unmount();

    mockUseLiveActivity.mockReturnValue({
      actions: [], currentAction: null, lastUpdatedAt: null, lastSeq: null,
      truncated: false, awaitingRuntime: true, loading: false, error: null,
    });
    const awaiting = render(<LiveActivityPanel dispatchId={10} feed />);
    expect(screen.queryByTestId('live-activity-strip')).toBeNull();
    expect(screen.getByTestId('live-activity-awaiting')).toBeTruthy();
    awaiting.unmount();

    mockUseLiveActivity.mockReturnValue({
      actions: [], currentAction: null, lastUpdatedAt: null, lastSeq: null,
      truncated: false, awaitingRuntime: false, loading: false, error: null,
    });
    render(<LiveActivityPanel dispatchId={10} feed enabled={false} />);
    expect(screen.queryByTestId('live-activity-strip')).toBeNull();
    expect(screen.getByTestId('live-activity-empty')).toBeTruthy();
  });

  it('opens the strip tooltip when the strip receives keyboard focus', async () => {
    const longSummary = `命令执行 · npm run aw-diag -- --payload=req_${'0123456789abcdef'.repeat(9)}`;
    const action = buildAction({ status: 'COMPLETED', summary: longSummary });
    mockUseLiveActivity.mockReturnValue({
      actions: [action], currentAction: null, lastUpdatedAt: null,
      lastSeq: 1, truncated: false, awaitingRuntime: false, loading: false, error: null,
    });
    render(<LiveActivityPanel dispatchId={10} feed />);
    fireEvent.focus(screen.getByTestId('live-activity-strip'));
    await waitFor(() => {
      expect(document.querySelector('.ant-tooltip-inner')?.textContent).toBe(longSummary);
    }, { timeout: 3000 });
  });

  it('opens the row tooltip when the row receives keyboard focus', async () => {
    const longSummary = `检索/读取 · rg -n "live-activity" ${'frontend/src/'.repeat(12)}`;
    const action = buildAction({ status: 'COMPLETED', summary: longSummary });
    mockUseLiveActivity.mockReturnValue({
      actions: [action], currentAction: null, lastUpdatedAt: null,
      lastSeq: 1, truncated: false, awaitingRuntime: false, loading: false, error: null,
    });
    const { container } = render(<LiveActivityPanel dispatchId={10} feed />);
    const row = container.querySelector('.live-activity-feed-row') as HTMLElement;
    fireEvent.focus(row);
    await waitFor(() => {
      expect(document.querySelector('.ant-tooltip-inner')?.textContent).toBe(longSummary);
    }, { timeout: 3000 });
  });

  it('toggles a feed row with Space but ignores other keys', () => {
    const action = buildAction({ status: 'COMPLETED', summary: '已执行测试' });
    mockUseLiveActivity.mockReturnValue({
      actions: [action], currentAction: null, lastUpdatedAt: null,
      lastSeq: 1, truncated: false, awaitingRuntime: false, loading: false, error: null,
    });
    const { container } = render(<LiveActivityPanel dispatchId={10} feed />);
    const row = container.querySelector('.live-activity-feed-row') as HTMLElement;

    fireEvent.keyDown(row, { key: ' ' });
    expect(row.getAttribute('aria-expanded')).toBe('true');
    fireEvent.keyDown(row, { key: 'Tab' });
    expect(row.getAttribute('aria-expanded')).toBe('true');
    fireEvent.keyDown(row, { key: ' ' });
    expect(row.getAttribute('aria-expanded')).toBe('false');
  });

  it('derives the strip spotlight key from the sequence number when the event id is missing', () => {
    const noEventId = buildAction({ eventId: null, seq: 7, status: 'RUNNING', summary: '无事件 ID 的动作' });
    mockUseLiveActivity.mockReturnValue({
      actions: [noEventId], currentAction: noEventId, lastUpdatedAt: null,
      lastSeq: 7, truncated: false, awaitingRuntime: false, loading: false, error: null,
    });
    const view = render(<LiveActivityPanel dispatchId={10} feed />);
    fireEvent.click(screen.getByTestId('live-activity-strip'));
    expect(screen.getByTestId('live-activity-strip').className).toContain('is-expanded');

    view.rerender(<LiveActivityPanel dispatchId={10} feed />);
    expect(screen.getByTestId('live-activity-strip').className).toContain('is-expanded');
    fireEvent.click(screen.getByTestId('live-activity-strip'));
    expect(screen.getByTestId('live-activity-strip').className).not.toContain('is-expanded');
  });

  it('keeps the strip expandable when the action has neither an event id nor a sequence number', () => {
    const bare = buildAction({ eventId: null, seq: null, status: 'COMPLETED', summary: '无标识动作' });
    mockUseLiveActivity.mockReturnValue({
      actions: [bare], currentAction: null, lastUpdatedAt: null,
      lastSeq: null, truncated: false, awaitingRuntime: false, loading: false, error: null,
    });
    render(<LiveActivityPanel dispatchId={10} feed />);
    const strip = screen.getByTestId('live-activity-strip');
    fireEvent.click(strip);
    expect(strip.getAttribute('aria-expanded')).toBe('true');
    fireEvent.click(strip);
    expect(strip.getAttribute('aria-expanded')).toBe('false');
  });

  it('collapses an expanded strip when the health state appears', () => {
    const action = buildAction({ status: 'COMPLETED', summary: '已执行测试' });
    mockUseLiveActivity.mockReturnValue({
      actions: [action], currentAction: null, lastUpdatedAt: null,
      lastSeq: 1, truncated: false, awaitingRuntime: false, loading: false, error: null,
    });
    const view = render(<LiveActivityPanel dispatchId={10} feed />);
    fireEvent.click(screen.getByTestId('live-activity-strip'));
    expect(screen.getByTestId('live-activity-strip').className).toContain('is-expanded');

    mockUseLiveActivity.mockReturnValue({
      actions: [action], currentAction: null, lastUpdatedAt: null,
      lastSeq: 1, truncated: false, awaitingRuntime: false, loading: false, error: null,
      runtimeState: 'RECOVERING',
    });
    view.rerender(<LiveActivityPanel dispatchId={10} feed />);
    const strip = screen.getByTestId('live-activity-strip');
    expect(strip.className).toContain('is-warn');
    expect(strip.className).not.toContain('is-expanded');
    expect(strip.getAttribute('aria-expanded')).toBe('false');
  });
});
