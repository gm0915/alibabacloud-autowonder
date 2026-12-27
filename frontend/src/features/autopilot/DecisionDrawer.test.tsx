import { afterEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { I18nextProvider } from 'react-i18next';
import { i18n } from '@/shared/i18n';
import { DecisionDrawer } from './DecisionDrawer';
import type { AgentOptionVO, AutopilotGuard, QuickDecisionCardVO, WorkitemEntryVO } from './types';

const guard: AutopilotGuard = {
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
};

const agents: AgentOptionVO[] = [
  { id: 10064, name: 'Ajin', kind: 'WORKER', online: true },
  { id: 10070, name: 'Bob', kind: 'WORKER', online: true },
];

function makeCard(overrides?: Partial<QuickDecisionCardVO>): QuickDecisionCardVO {
  return {
    id: 9001,
    revision: 2,
    state: 'READY',
    kind: 'PROGRESS',
    question: 'Choose the next step',
    options: [
      { label: 'Option zero', instruction: 'Do zero', tradeoff: 'Cheap', answer: null, targetAgentId: 10064, targetAgentName: 'Ajin', actor: 'AGENT' },
      { label: 'Option one', instruction: 'Do one', tradeoff: null, answer: null, targetAgentId: null, targetAgentName: null, actor: 'HUMAN' },
      { label: 'Option two', instruction: '', tradeoff: 'Costly', answer: null, targetAgentId: 10070, targetAgentName: 'Bob', actor: 'AGENT' },
      { label: 'Option three', instruction: 'Do three', tradeoff: null, answer: null, targetAgentId: null, targetAgentName: null, actor: 'AGENT' },
    ],
    canAct: true,
    receiver: { id: 10064, name: 'Ajin' },
    schema: null,
    approvalContext: null,
    nextOwner: 'HUMAN_DECISION',
    autoExecutable: false,
    recommendedOptionIndex: 0,
    autoBlockReason: 'Needs review',
    ...overrides,
  };
}

function makeItem(overrides?: Partial<WorkitemEntryVO>): WorkitemEntryVO {
  return {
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
    recommendedOptionLabel: 'Option zero',
    card: makeCard(),
    guard,
    ...overrides,
  };
}

function renderDrawer(item: WorkitemEntryVO | null, callbacks = {}, agentList = agents, canManage = true) {
  const handlers = {
    onApplyOption: vi.fn(),
    onHumanResolved: vi.fn(),
    onCustomInstruct: vi.fn(),
    onStartNew: vi.fn(),
    onPrepareCard: vi.fn(),
    onMute: vi.fn(),
    onResetGuard: vi.fn(),
    ...callbacks,
  };
  render(
    <I18nextProvider i18n={i18n}>
      <MemoryRouter>
        <DecisionDrawer item={item} agents={agentList} canManage={canManage} busy={false} {...handlers} />
      </MemoryRouter>
    </I18nextProvider>,
  );
  return handlers;
}

afterEach(() => cleanup());

describe('DecisionDrawer', () => {
  it('shows the empty hint without a selection', () => {
    renderDrawer(null);
    expect(screen.getByText(/点击左侧任意工单/)).toBeInTheDocument();
  });

  it('applies options, prepares cards, sends custom instructions and mutes/unmutes', () => {
    const handlers = renderDrawer(makeItem());
    expect(screen.getByText('上策（推荐）')).toBeInTheDocument();
    expect(screen.getByText('中策')).toBeInTheDocument();
    expect(screen.getByText('下策')).toBeInTheDocument();
    expect(screen.getByText('方案 4')).toBeInTheDocument();
    expect(screen.getByText('需人工处理')).toBeInTheDocument();

    const executeButtons = screen.getAllByRole('button', { name: '执行此方案' });
    expect(executeButtons).toHaveLength(3);
    const resolvedButtons = screen.getAllByRole('button', { name: '人类已解决' });
    expect(resolvedButtons).toHaveLength(1);

    fireEvent.click(executeButtons[0]);
    expect(handlers.onApplyOption).toHaveBeenLastCalledWith(40520, {
      decisionId: 9001,
      revision: 2,
      action: 'option',
      optionIndex: 0,
      agentId: 10064,
    });
    fireEvent.click(resolvedButtons[0]);
    expect(handlers.onHumanResolved).toHaveBeenLastCalledWith(40520, {
      decisionId: 9001,
      revision: 2,
      optionIndex: 1,
    });
    fireEvent.click(executeButtons[1]);
    expect(handlers.onApplyOption).toHaveBeenLastCalledWith(40520, expect.objectContaining({
      optionIndex: 2,
      agentId: 10070,
    }));
    fireEvent.click(executeButtons[2]);
    expect(handlers.onApplyOption).toHaveBeenLastCalledWith(40520, expect.objectContaining({
      optionIndex: 3,
      agentId: null,
    }));

    fireEvent.click(screen.getByRole('button', { name: '触发 / 刷新决策卡' }));
    expect(handlers.onPrepareCard).toHaveBeenCalledWith(40520, true);

    fireEvent.click(screen.getByRole('button', { name: '标为长期跟进' }));
    expect(handlers.onMute).toHaveBeenCalledWith(40520, true);

    const textarea = screen.getByPlaceholderText('输入自由指令，提交后将自动 @ 所选数字员工处理...');
    fireEvent.change(textarea, { target: { value: '  Please verify staging  ' } });
    fireEvent.click(screen.getByRole('checkbox', { name: '仅评论 @ 提及（默认走快速决策自定义派发）' }));

    const combo = screen.getByRole('combobox');
    fireEvent.mouseDown(combo);
    const option = screen.queryByTitle('Bob') ?? screen.queryByText('Bob');
    if (option) {
      fireEvent.click(option);
    } else {
      fireEvent.mouseDown(combo);
      fireEvent.change(combo, { target: { value: 'Bob' } });
      fireEvent.keyDown(combo, { key: 'Enter' });
    }

    const sendButton = screen.getByRole('button', { name: /发送并 @/ });
    fireEvent.click(sendButton);
    expect(handlers.onCustomInstruct).toHaveBeenCalledWith(40520, expect.objectContaining({
      agentId: expect.any(Number),
      text: 'Please verify staging',
      decisionId: 9001,
      revision: 2,
      cardKind: 'PROGRESS',
      viaCommentOnly: true,
    }));
  });

  it('renders approval actions, new unstarted actions and circuit reset', () => {
    const approvalCard = makeCard({ kind: 'APPROVAL', options: [], recommendedOptionIndex: null });
    const approval = renderDrawer(makeItem({
      id: 40521,
      classification: 'HUMAN_DECISION',
      card: approvalCard,
      blockReason: null,
      recommendedOptionIndex: null,
    }));
    fireEvent.click(screen.getByRole('button', { name: '批准通过' }));
    expect(approval.onApplyOption).toHaveBeenLastCalledWith(40521, {
      decisionId: 9001,
      revision: 2,
      action: 'approve',
    });
    fireEvent.click(screen.getByRole('button', { name: '驳回请求' }));
    expect(approval.onApplyOption).toHaveBeenLastCalledWith(40521, {
      decisionId: 9001,
      revision: 2,
      action: 'reject',
    });
  });

  it('handles new unstarted items with circuit breaker and no card', () => {
    const handlers = renderDrawer(makeItem({
      id: 40522,
      classification: 'NEW_UNSTARTED',
      card: null,
      blockReason: null,
      guard: { ...guard, workitemId: 40522, muted: true, circuitBroken: true },
      recommendedOptionLabel: null,
    }));
    expect(screen.getByRole('button', { name: '立即启动交付' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '触发 / 刷新决策卡' })).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: '立即启动交付' }));
    expect(handlers.onStartNew).toHaveBeenCalledWith(40522);
    fireEvent.click(screen.getByRole('button', { name: '取消长期跟进' }));
    expect(handlers.onMute).toHaveBeenCalledWith(40522, false);
    fireEvent.click(screen.getByRole('button', { name: '解除熔断保护' }));
    expect(handlers.onResetGuard).toHaveBeenCalledWith(40522);
  });

  it('shows muted origin, missing card hint and falls back to the assignee agent', () => {
    const handlers = renderDrawer(makeItem({
      id: 40523,
      classification: 'MUTED',
      mutedFrom: 'HUMAN_ACTION',
      card: null,
      targetAgentId: null,
      assigneeType: 'AGENT',
      assigneeRef: 10070,
      assigneeName: 'Bob',
      recommendedOptionIndex: null,
    }));
    expect(screen.getByText(/长期跟进中（原分类：/)).toBeInTheDocument();
    expect(screen.getByText('当前工单暂无可用快速决策卡片，可点击下方按钮触发生成，或直接发送自定义指示。')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '发送并 @Bob' })).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: '触发 / 刷新决策卡' }));
    expect(handlers.onPrepareCard).toHaveBeenCalledWith(40523, false);
  });

  it('shows standalone human resolved action when HUMAN_ACTION card has no human-actor options', () => {
    const handlers = renderDrawer(makeItem({
      id: 40529,
      classification: 'HUMAN_ACTION',
      card: makeCard({
        kind: 'HANDOFF',
        nextOwner: 'HUMAN_ACTION',
        options: [
          { label: 'Option zero', instruction: 'Do zero', tradeoff: 'Fast', answer: null, targetAgentId: 10064, targetAgentName: 'Ajin', actor: 'AGENT' },
        ],
      }),
    }));
    fireEvent.click(screen.getByRole('button', { name: '人类已解决' }));
    expect(handlers.onHumanResolved).toHaveBeenCalledWith(40529, {
      decisionId: 9001,
      revision: 2,
    });
  });

  it('disables mutations for read-only users and renders each classification tag', () => {
    const onApplyOption = vi.fn();
    const onHumanResolved = vi.fn();
    const readOnly = render(
      <I18nextProvider i18n={i18n}>
        <MemoryRouter>
          <DecisionDrawer
            item={makeItem({ id: 40524 })}
            agents={agents}
            canManage={false}
            busy={false}
            onApplyOption={onApplyOption}
            onHumanResolved={onHumanResolved}
            onCustomInstruct={vi.fn()}
            onStartNew={vi.fn()}
            onPrepareCard={vi.fn()}
            onMute={vi.fn()}
            onResetGuard={vi.fn()}
          />
        </MemoryRouter>
      </I18nextProvider>,
    );
    expect(screen.getAllByRole('button', { name: '执行此方案' })[0]).toBeDisabled();
    expect(screen.getByRole('button', { name: '人类已解决' })).toBeDisabled();
    expect(screen.getByRole('button', { name: '标为长期跟进' })).toBeDisabled();
    expect(screen.getByRole('button', { name: '触发 / 刷新决策卡' })).toBeDisabled();
    expect(onApplyOption).not.toHaveBeenCalled();
    expect(onHumanResolved).not.toHaveBeenCalled();
    readOnly.unmount();

    for (const classification of ['AUTO_READY', 'NEW_UNSTARTED', 'HUMAN_DECISION', 'HUMAN_ACTION', 'RUNNING', 'CIRCUIT_BROKEN', 'MUTED', 'IDLE_NEEDS_GEN']) {
      const { unmount } = render(
        <I18nextProvider i18n={i18n}>
          <MemoryRouter>
            <DecisionDrawer
              item={makeItem({ id: 40530, classification: classification as WorkitemEntryVO['classification'] })}
              agents={agents}
              canManage
              busy={false}
              onApplyOption={vi.fn()}
              onHumanResolved={vi.fn()}
              onCustomInstruct={vi.fn()}
              onStartNew={vi.fn()}
              onPrepareCard={vi.fn()}
              onMute={vi.fn()}
              onResetGuard={vi.fn()}
            />
          </MemoryRouter>
        </I18nextProvider>,
      );
      expect(within(screen.getByTestId('autopilot-decision-drawer')).getByText(
        (i18n.t as unknown as (key: string) => string)(`autopilot:classification.${classification}`),
      )).toBeInTheDocument();
      unmount();
    }
  });
});
