import { useState } from 'react';
import { createRoot } from 'react-dom/client';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter } from 'react-router-dom';
import { LocaleProvider } from '../src/shared/i18n/LocaleProvider';
import { AppearanceProvider } from '../src/shared/theme/AppearanceProvider';
import { ExecutionActionBar } from '../src/features/workitem/components/ExecutionActionBar';
import { ExecutionControlTimeline } from '../src/features/workitem/components/ExecutionControlTimeline';
import { DeliveryProgress } from '../src/features/workitem/components/DeliveryProgress';
import { CommentInteractionCard } from '../src/features/workitem/components/CommentInteractionCard';
import { InteractionStopControl } from '../src/features/workitem/components/InteractionStopControl';
import type { InteractionStopAction } from '../src/features/workitem/components/InteractionStopControl';
import type { AgentDeliveryProgress, Artifact, DeliveryProgress as DeliveryProgressModel, DeliveryStep, HandoffFailureDetail, TimelineItem, DispatchAttempt, DispatchControlCapabilities, ExecutionControlDetail, DeliveryControlDetail, CommentInteraction } from '../src/shared/types/workitem';
import type { ExecutionActionKind } from '../src/features/workitem/hooks';

// 工单执行控制面板浏览器 fixture：真实 Chrome 验证统一执行操作栏按控制能力渲染
// 主操作/溢出/禁用操作及原因、结束/继续超时/强制结束确认弹窗、控制时间线按派发
// 过滤与加载更早、交付进度执行卡片长状态不挤压执行名称、产物行布局与交互、中英文文案。
// 工单 60670：右轨交付卡固定块顺序（执行身份→阶梯→提示条/实时活动→动作）与状态切换零位移。
// 无后端/DB：mock 控制能力、时间线事件与产物，onAction 回调记录到页面日志。
// Run: node e2e-tests/workitem-execution-control-panel/run.cjs

function caps(overrides: Partial<DispatchControlCapabilities>): DispatchControlCapabilities {
  const off = { allowed: false };
  return { pause: off, end: off, forceEnd: off, resume: off, ...overrides } as DispatchControlCapabilities;
}

function attempt(id: number, status: string | null, overrides: Partial<DispatchAttempt> = {}): DispatchAttempt {
  return {
    dispatchId: id,
    agentId: 20000,
    agentName: '数字员工甲',
    executorId: null,
    executorName: null,
    status,
    startedAt: null,
    endedAt: null,
    durationMs: 60000,
    waitingReason: null,
    error: null,
    resumeMode: null,
    ...overrides,
  };
}

const ACTION_ATTEMPTS: Array<{ id: string; attempt: DispatchAttempt }> = [
  {
    id: 'action-row-101',
    attempt: attempt(101, 'RUNNING', { control: caps({ pause: { allowed: true }, end: { allowed: true } }) }),
  },
  {
    id: 'action-row-102',
    attempt: attempt(102, 'PAUSE_FAILED', {
      control: caps({ pause: { allowed: false, reasonKey: 'recovery.waitingPause' }, resume: { allowed: true, targetDispatchId: 103, mode: 'RESUME' } }),
    }),
  },
  {
    id: 'action-row-103',
    attempt: attempt(103, 'TIMEOUT', {
      control: caps({ resume: { allowed: true, targetDispatchId: 104, mode: 'RESUME', targetStatus: 'TIMEOUT', targetStopPending: true } }),
    }),
  },
  {
    id: 'action-row-104',
    attempt: attempt(104, 'FAILED', { control: caps({ end: { allowed: true } }) }),
  },
  {
    id: 'action-row-105',
    attempt: attempt(105, 'RUNNING', { control: caps({ end: { allowed: true }, forceEnd: { allowed: true } }) }),
  },
  {
    id: 'action-row-106',
    attempt: attempt(106, 'CANCELED', { control: caps({ resume: { allowed: false, reasonKey: 'recovery.agentNotPublished' } }) }),
  },
  {
    id: 'action-row-107',
    attempt: attempt(107, 'PAUSED', { canContinue: true }),
  },
  {
    id: 'action-row-108',
    attempt: attempt(108, 'RUNNING', { canPause: true }),
  },
];

function ActionBarShowcase() {
  const [log, setLog] = useState<string[]>([]);
  const onAction = (rowAttempt: DispatchAttempt, action: ExecutionActionKind) => {
    setLog((current) => [...current, `${action}:${rowAttempt.dispatchId}`]);
  };
  return (
    <div data-testid="execution-control-fixture" style={{ maxWidth: 960 }}>
      <output data-testid="action-log">{log.join(',')}</output>
      {ACTION_ATTEMPTS.map(({ id, attempt: rowAttempt }) => (
        <div key={id} data-testid={id} style={{ padding: '6px 0', borderBottom: '1px dashed #ddd' }}>
          <span style={{ display: 'inline-block', width: 90, color: '#888' }}>#{rowAttempt.dispatchId}</span>
          <ExecutionActionBar attempt={rowAttempt} pending={null} onAction={(action) => onAction(rowAttempt, action)} />
        </div>
      ))}
    </div>
  );
}

function sysItem(id: number, executionControl: ExecutionControlDetail): TimelineItem {
  return {
    id,
    type: 'system',
    eventType: 'EXECUTION_CONTROL',
    executionControl,
    deliveryControl: null,
    authorId: null,
    authorName: executionControl.requestedByName ?? null,
    authorType: 'HUMAN',
    isAgent: false,
    content: '',
    gmtCreate: new Date(Date.UTC(2026, 9, 20, 8, 0, 0) - id * 1000).toISOString(),
  };
}

function deliverySysItem(id: number, deliveryControl: DeliveryControlDetail): TimelineItem {
  return {
    id,
    type: 'system',
    eventType: 'DELIVERY_CONTROL',
    executionControl: null,
    deliveryControl,
    authorId: null,
    authorName: deliveryControl.requestedByName ?? null,
    authorType: 'HUMAN',
    isAgent: false,
    content: '',
    gmtCreate: new Date(Date.UTC(2026, 9, 20, 8, 0, 0) - id * 1000).toISOString(),
  };
}

// 最新在前；dispatch 101 共 15 条（含重开记录但重开不归属任何派发），dispatch 103 仅 1 条恢复记录。
function makeControlItems(): TimelineItem[] {
  const items: TimelineItem[] = [
    sysItem(9000, { action: 'START', phase: 'CONFIRMED', origin: 'ASSIGNMENT', dispatchId: 100, requestedByName: '首次指派人' }),
    sysItem(9001, { action: 'PAUSE', phase: 'CONFIRMED', dispatchId: 101, requestedByName: '张三' }),
    sysItem(9002, { action: 'PAUSE', phase: 'REQUESTED', dispatchId: 101, requestedByName: '张三' }),
    sysItem(9003, { action: 'RESUME', phase: 'CONFIRMED', dispatchId: 101, sourceDispatchId: 101, targetDispatchId: 103, requestedByName: '张三' }),
    deliverySysItem(9004, { action: 'CLOSE', requestedByName: '李四', reason: '需求已验收', affectedDispatches: [{ dispatchId: 101, fromStatus: 'RUNNING', toStatus: 'CANCELED' }] }),
    deliverySysItem(9005, { action: 'REOPEN', requestedByName: '李四', affectedDispatches: [] }),
  ];
  for (let seq = 1; seq <= 11; seq += 1) {
    items.push(sysItem(9010 + seq, { action: 'CANCEL', phase: 'REQUESTED', dispatchId: 101, requestedByName: '王五' }));
  }
  return items;
}

function ControlTimelineShowcase() {
  const [items] = useState<TimelineItem[]>(() => makeControlItems());
  return (
    <div data-testid="control-timeline-fixture" style={{ maxWidth: 960, marginTop: 24 }}>
      <div data-testid="timeline-full-100">
        <ExecutionControlTimeline dispatchId={100} items={items} />
      </div>
      <div data-testid="timeline-full-101">
        <ExecutionControlTimeline dispatchId={101} items={items} />
      </div>
      <div data-testid="timeline-full-103">
        <ExecutionControlTimeline dispatchId={103} items={items} />
      </div>
      <div data-testid="timeline-compact-101">
        <ExecutionControlTimeline dispatchId={101} items={items} compact />
      </div>
    </div>
  );
}

const LONG_STATUS = 'WAITING_FOR_EXECUTOR_RECONNECT_AND_PENDING_OPERATOR_CONFIRMATION';

const LONG_ARTIFACT_NAME = `artifacts/output/handoff/${'release-notes-and-a-very-long-artifact-file-name-for-layout-verification-'.repeat(2)}final.md`;

// 产物行断言数据：覆盖 B/KB/MB、size=0、size 缺失、未知类型回退、验证证据分类与超长文件名。
const ARTIFACTS: Artifact[] = [
  { id: 501, workitemId: 100, dispatchId: 101, name: 'artifacts/output/handoff/summary.md', type: 'HANDOFF', size: 12595, gmtCreate: '2026-10-20T08:00:00Z' },
  { id: 502, workitemId: 100, dispatchId: 101, name: 'artifacts/output/handoff/empty.txt', type: 'HANDOFF', size: 0, gmtCreate: '2026-10-20T08:00:01Z' },
  { id: 503, workitemId: 100, dispatchId: 101, name: 'artifacts/output/handoff/bundle.bin', type: 'HANDOFF', size: 2097152, gmtCreate: '2026-10-20T08:00:02Z' },
  { id: 504, workitemId: 100, dispatchId: 101, name: 'artifacts/output/handoff/no-size.md', type: 'HANDOFF', size: null, gmtCreate: '2026-10-20T08:00:03Z' },
  { id: 505, workitemId: 100, dispatchId: 101, name: LONG_ARTIFACT_NAME, type: 'HANDOFF', size: 5120, gmtCreate: '2026-10-20T08:00:04Z' },
  { id: 506, workitemId: 100, dispatchId: 101, name: 'artifacts/output/evidence/probe-result.json', type: 'EVIDENCE', size: 20500, gmtCreate: '2026-10-20T08:00:05Z' },
  { id: 507, workitemId: 100, dispatchId: 101, name: 'artifacts/output/other/custom.bin', type: 'CUSTOM_TYPE', size: 100, gmtCreate: '2026-10-20T08:00:06Z' },
];

function WorkbenchShowcase() {
  const [items] = useState<TimelineItem[]>(() => makeControlItems());
  const [log, setLog] = useState<string[]>([]);
  const activeAttempt = attempt(101, 'RUNNING', {
    control: caps({ pause: { allowed: true }, end: { allowed: true } }),
  });
  const longStatusAttempt = attempt(102, LONG_STATUS, { agentId: 20002, agentName: '数字员工乙' });
  return (
    <div data-testid="delivery-progress-fixture" style={{ maxWidth: 960, marginTop: 24 }}>
      <output data-testid="workbench-action-log">{log.join(',')}</output>
      <DeliveryProgress
        showWorkflowPlan={false}
        progress={{
          executions: [activeAttempt, longStatusAttempt],
          steps: [],
          agents: [
            {
              agentId: 20000,
              agentName: '数字员工甲',
              status: 'active',
              durationMs: 60000,
              executionStatus: 'RUNNING',
              steps: [
                {
                  stepId: 1,
                  name: 'SDLC 步骤',
                  status: 'done',
                  planStatus: null,
                  sourceAttempt: null,
                  agentName: '数字员工甲',
                  executorId: null,
                  executorName: null,
                  error: null,
                  subSteps: null,
                  durationMs: 60000,
                  attempts: [activeAttempt],
                },
              ],
            },
            {
              agentId: 20002,
              agentName: '数字员工乙',
              status: 'finished',
              durationMs: 30000,
              executionStatus: LONG_STATUS,
              steps: [],
            },
          ],
          totalDurationMs: null,
          closed: false,
        }}
        artifacts={ARTIFACTS}
        renderControlTimeline={(dispatchId, compact) => (
          <ExecutionControlTimeline dispatchId={dispatchId} items={items} compact={compact} />
        )}
        onExecutionAction={(rowAttempt, action) => {
          setLog((current) => [...current, `${action}:${rowAttempt.dispatchId}`]);
        }}
      />
    </div>
  );
}

// 评论交互卡片停止控件：真实 CommentInteractionCard + InteractionStopControl，控制能力/运行事件由
// 本 fixture 传入。覆盖图标无障碍名称、精简确认框（无评论编号/数字人行）、取消零请求、按 dispatch
// 隔离的 loading 与错误、取消中/停止未确认状态、只读不传渲染位。
function commentInteraction(dispatchId: number, overrides: Partial<CommentInteraction> = {}): CommentInteraction {
  return {
    guidanceId: dispatchId,
    dispatchId,
    executionStatus: 'RUNNING',
    targetAgentId: 20000,
    targetAgentName: '数字员工甲',
    status: 'DELIVERED',
    error: null,
    replyCommentId: null,
    replyContent: null,
    repliedAt: null,
    controlEligible: true,
    cancelRequested: false,
    stopPending: false,
    control: { end: { allowed: true }, forceEnd: { allowed: false } },
    ...overrides,
  };
}

const COMMENT_CARDS: Array<{ testId: string; interaction: CommentInteraction; withActions: boolean; failOnConfirm?: boolean }> = [
  { testId: 'comment-card-201', interaction: commentInteraction(201), withActions: true },
  {
    testId: 'comment-card-202',
    interaction: commentInteraction(202, {
      status: 'CANCELED',
      executionStatus: 'PAUSING',
      cancelRequested: true,
      stopPending: true,
      control: {
        end: { allowed: false, reasonKey: 'delivery.controlReason.cancelling' },
        forceEnd: { allowed: true },
      },
    }),
    withActions: true,
  },
  {
    testId: 'comment-card-203',
    interaction: commentInteraction(203, {
      status: 'CANCELED',
      executionStatus: 'CANCELED',
      cancelRequested: true,
      stopPending: true,
      control: {
        end: { allowed: false, reasonKey: 'delivery.controlReason.terminal' },
        forceEnd: { allowed: false, reasonKey: 'delivery.controlReason.terminal' },
      },
    }),
    withActions: true,
  },
  {
    testId: 'comment-card-204',
    interaction: commentInteraction(204, {
      status: 'APPLIED',
      executionStatus: 'SUCCEEDED',
      replyCommentId: 300,
      replyContent: '已完成分析。',
      repliedAt: '2026-10-20T08:05:00Z',
      control: {
        end: { allowed: false, reasonKey: 'delivery.controlReason.terminal' },
        forceEnd: { allowed: false, reasonKey: 'delivery.controlReason.terminal' },
      },
    }),
    withActions: true,
  },
  // 只读成员/无渲染位：同一交互但不传 actions，必须没有任何停止控件。
  { testId: 'comment-card-205', interaction: commentInteraction(205), withActions: false },
  { testId: 'comment-card-206', interaction: commentInteraction(206), withActions: true, failOnConfirm: true },
];

function CommentStopShowcase() {
  const [log, setLog] = useState<string[]>([]);
  const [refreshes, setRefreshes] = useState(0);
  const [pending, setPending] = useState<{ dispatchId: number; action: InteractionStopAction } | null>(null);
  const runAction = (dispatchId: number, action: InteractionStopAction, fail: boolean) => async () => {
    setPending({ dispatchId, action });
    try {
      await new Promise((resolve) => setTimeout(resolve, 400));
      if (fail) throw new Error('fixture rejects the end request');
      setLog((current) => [...current, `${action}:${dispatchId}`]);
    } finally {
      setPending(null);
    }
  };
  const renderActions = (dispatchId: number, fail: boolean) => (interaction: CommentInteraction) => (
    <InteractionStopControl
      interaction={interaction}
      pending={pending?.dispatchId === dispatchId ? pending.action : null}
      onAction={(action) => runAction(dispatchId, action, fail)()}
      onRefresh={() => setRefreshes((value) => value + 1)}
    />
  );
  return (
    <div data-testid="comment-stop-fixture" style={{ maxWidth: 960, marginTop: 24 }}>
      <output data-testid="comment-action-log">{log.join(',')}</output>
      <output data-testid="comment-refresh-log">{refreshes}</output>
      {COMMENT_CARDS.map(({ testId, interaction, withActions, failOnConfirm }) => (
        <div key={testId} data-testid={testId} style={{ padding: '6px 0', borderBottom: '1px dashed #ddd' }}>
          <CommentInteractionCard
            interaction={interaction}
            createdAt="2026-10-20T08:00:00Z"
            actions={withActions ? renderActions(interaction.dispatchId!, Boolean(failOnConfirm))(interaction) : undefined}
          />
        </div>
      ))}
    </div>
  );
}

// A06-A08 approved UI acceptance: synthetic Dispatch snapshots, not real dispatch or business PASS.
// Historical 301 shares stage IDs with current 304, deliberately with different status/plan/substeps.
// This catches accidental reuse of the agent's latest stage list for a pinned historical Dispatch.
const LONG_STAGE = 'Synthetic requirements analysis with an exceptionally long entry-stage name for truncation';
const REPAIR_EXECUTIONS = [
  attempt(301, 'PAUSED', { agentId: 21000, agentName: 'Synthetic analyst', durationMs: 120000,
    startedAt: '2026-10-20T08:00:00Z', endedAt: '2026-10-20T08:02:00Z',
    stepTimings: [{ stepId: 11, name: LONG_STAGE, status: 'done', durationMs: 80000 }, { stepId: 12, name: 'Historical review', status: 'paused', durationMs: 40000 }],
    control: caps({ resume: { allowed: true } }) }),
  attempt(302, 'SUCCEEDED', { agentId: 21001, agentName: 'Synthetic builder with a deliberately long lane name', durationMs: 60000,
    startedAt: '2026-10-20T08:02:00Z', endedAt: '2026-10-20T08:03:00Z',
    stepTimings: [{ stepId: 21, name: 'Synthetic implementation', status: 'done', durationMs: 60000 }] }),
  attempt(303, 'SUCCEEDED', { agentId: 21001, agentName: 'Synthetic builder with a deliberately long lane name', durationMs: 30000,
    startedAt: '2026-10-20T08:03:00Z', endedAt: '2026-10-20T08:03:30Z',
    stepTimings: [{ stepId: 22, name: 'Synthetic verification', status: 'done', durationMs: 30000 }] }),
  attempt(304, 'RUNNING', { agentId: 21000, agentName: 'Synthetic analyst', durationMs: 180000,
    startedAt: '2026-10-20T08:04:00Z',
    stepTimings: [{ stepId: 11, name: 'Latest analysis', status: 'reused', durationMs: 0 }, { stepId: 12, name: 'Latest review', status: 'done', durationMs: 60000 }, { stepId: 13, name: 'Latest delivery', status: 'active', durationMs: 120000 }],
    control: caps({ pause: { allowed: true }, end: { allowed: true } }) }),
];

function RepairWorkbenchShowcase() {
  return <section data-testid="repair-workbench-fixture" style={{ maxWidth: 960, marginTop: 24 }}>
    <DeliveryProgress showWorkflowPlan={false} progress={{
      executions: REPAIR_EXECUTIONS,
      steps: [],
      agents: [
        { agentId: 21000, agentName: 'Synthetic analyst', status: 'active', durationMs: 300000,
          steps: [11, 12, 13].map((stepId, index) => ({
            stepId, name: ['Latest analysis', 'Latest review', 'Latest delivery'][index],
            status: index === 2 ? 'active' as const : 'done' as const,
            currentDispatchId: 304, planStatus: 'REUSED', sourceAttempt: 7,
            agentName: 'Synthetic analyst', executorId: null, executorName: null, error: null,
            subSteps: [{ name: 'LATEST_ONLY_SUBSTEP', status: 'done' as const }], durationMs: 60000,
            attempts: [REPAIR_EXECUTIONS[0], REPAIR_EXECUTIONS[3]],
          })) },
        { agentId: 21001, agentName: 'Synthetic builder with a deliberately long lane name', status: 'finished', durationMs: 90000, steps: [] },
      ],
      processGraph: {
        nodes: REPAIR_EXECUTIONS.map((execution, index) => ({
          key: `dispatch-${execution.dispatchId}`, dispatchId: execution.dispatchId, agentId: execution.agentId,
          agentName: execution.agentName!, stepId: execution.stepTimings![0].stepId,
          stepName: index === 0 ? LONG_STAGE : execution.stepTimings![0].name,
          status: execution.status, startedAt: execution.startedAt, durationMs: execution.durationMs,
        })),
        edges: [
          { sourceKey: 'dispatch-301', targetKey: 'dispatch-302', type: 'HANDOFF', sourceDispatchId: 301, targetDispatchId: 302, label: 'Synthetic handoff' },
          { sourceKey: 'dispatch-302', targetKey: 'dispatch-303', type: 'CONTINUE', sourceDispatchId: 302, targetDispatchId: 303, label: 'Synthetic continuation' },
          { sourceKey: 'dispatch-303', targetKey: 'dispatch-304', type: 'COMMENT_REWORK', sourceDispatchId: 303, targetDispatchId: 304, commentId: 800, label: 'Synthetic rework' },
        ],
      },
      totalDurationMs: 390000, closed: false,
    }} artifacts={[]} renderControlTimeline={(dispatchId, compact) => <ExecutionControlTimeline dispatchId={dispatchId} compact={compact} items={[
      sysItem(9500 + dispatchId, { action: 'PAUSE', phase: 'CONFIRMED', dispatchId, requestedByName: 'Synthetic operator' }),
    ]} />} />
  </section>;
}

// 工单 60647：右轨执行阶段步进 + 执行详情阶段筛选的合成数据。6 阶段长流程挂在 346px
// 轨道列宽里；历史 Dispatch 8800 只保留它自己的 3 阶段快照（阶段名与当前轮不同），
// 用于验证筛选按阶段 ID 迁移、历史条不泄漏当前轮独有阶段。
const STAGE_NAMES = [
  '需求澄清',
  '方案设计',
  '代码实现与自测',
  '代码评审与合并（含主干校验与回归修复闭环确认）',
  '构建与部署验证',
  '端到端回归与上线观察',
];
const STAGE_STATUS: DeliveryStep['status'][] = ['done', 'done', 'done', 'active', 'pending', 'pending'];
const STAGE_DURATIONS: Array<number | null> = [102000, 65000, 480000, 95000, null, null];
const STAGE_TIMINGS = STAGE_NAMES.map((name, index) => ({
  stepId: index + 1, name, status: STAGE_STATUS[index], durationMs: STAGE_DURATIONS[index],
}));
const STAGE_LATEST = attempt(9001, 'RUNNING', {
  agentId: 30001, agentName: '交付工程师 · RD', executorName: 'runner-stage-1',
  startedAt: '2026-11-28T01:00:00Z', endedAt: null, durationMs: 372000, stepTimings: STAGE_TIMINGS,
});
const STAGE_HISTORY = attempt(8800, 'SUCCEEDED', {
  agentId: 30001, agentName: '交付工程师 · RD', executorName: 'runner-stage-1',
  startedAt: '2026-11-27T23:00:00Z', endedAt: '2026-11-27T23:04:00Z', durationMs: 240000,
  stepTimings: [
    { stepId: 1, name: '需求分析', status: 'done', durationMs: 60000 },
    { stepId: 2, name: '方案设计', status: 'done', durationMs: 80000 },
    { stepId: 3, name: '代码实现', status: 'done', durationMs: 100000 },
  ],
});
const STAGE_AGENT: AgentDeliveryProgress = {
  agentId: 30001, agentName: '交付工程师 · RD', status: 'active', durationMs: 372000,
  currentDispatchId: 9001, executionStatus: 'RUNNING', waitingReason: null,
  steps: STAGE_NAMES.map((name, index) => ({
    stepId: index + 1, name, status: STAGE_STATUS[index], planStatus: null, sourceAttempt: null,
    agentName: '交付工程师 · RD', executorId: null, executorName: 'runner-stage-1', error: null,
    subSteps: null, durationMs: STAGE_DURATIONS[index],
    attempts: STAGE_STATUS[index] === 'pending' ? null : [STAGE_LATEST],
    currentDispatchId: STAGE_STATUS[index] === 'pending' ? null : 9001, executionStatus: null,
  })),
};
const STAGE_PROGRESS: DeliveryProgressModel = {
  agents: [STAGE_AGENT], executions: [STAGE_HISTORY, STAGE_LATEST], steps: [], totalUsage: null, closed: false,
};

function StageProgressShowcase() {
  return <div data-testid="stage-progress-fixture" style={{ width: 346, marginTop: 24 }}>
    <DeliveryProgress showWorkflowPlan={false} progress={STAGE_PROGRESS} artifacts={[]} />
  </div>;
}

// 工单 60670：右轨交付卡固定块顺序「执行身份 → 执行阶段步进 → 提示条/实时活动 → 动作」。
// 四态各一张 346px 轨道卡用于顺序断言；另一张可切换状态的卡用于验证 RUNNING→PAUSED/FAILED/DONE
// 切换时阶梯不上下位移（旧顺序下提示条/实时活动会在阶梯之前插入，导致位移）。
type RailCardState = 'FAILED' | 'SUCCEEDED' | 'RUNNING' | 'PAUSED';
const RAIL_CARD_STAGES = ['获取上下文与评论', '代码评审', '完成汇报与交接'];
const RAIL_CARD_SPEC: Record<RailCardState, { name: string; status: AgentDeliveryProgress['status']; steps: Array<DeliveryStep['status']> }> = {
  FAILED: { name: 'AW代码评审工程师', status: 'failed', steps: ['done', 'failed', 'pending'] },
  SUCCEEDED: { name: '合并发布与部署数字人', status: 'finished', steps: ['done', 'done', 'done'] },
  RUNNING: { name: '页面13布局验收数字人', status: 'active', steps: ['done', 'active', 'pending'] },
  PAUSED: { name: '交付工程师 · QA', status: 'paused', steps: ['done', 'paused', 'pending'] },
};
const RAIL_CARD_FAILURE = 'execute dispatch: finalize step 401610 attempt 1: decode upload receipt: invalid character';
const RAIL_CARD_WAITING = '执行器连接状态暂不可确认，等待恢复';

function railCardProgress(state: RailCardState, agentId: number, dispatchId: number): DeliveryProgressModel {
  const spec = RAIL_CARD_SPEC[state];
  const control = state === 'FAILED' ? caps({ resume: { allowed: true, mode: 'RETRY' } })
    : state === 'RUNNING' ? caps({ pause: { allowed: true } })
    : state === 'PAUSED' ? caps({ resume: { allowed: true, mode: 'RESUME' } })
    : caps({});
  const execution = attempt(dispatchId, state, {
    agentId, agentName: spec.name, executorName: state === 'FAILED' ? 'rev' : 'runner-order',
    durationMs: 372000, startedAt: '2026-11-28T01:00:00Z',
    error: state === 'FAILED' ? RAIL_CARD_FAILURE : null,
    control,
  });
  const durations = RAIL_CARD_STAGES.map((name, index) => ({ name, durationMs: spec.steps[index] === 'pending' ? null : 60000 * (index + 1) }));
  const agent: AgentDeliveryProgress = {
    agentId, agentName: spec.name, status: spec.status, durationMs: 372000,
    currentDispatchId: dispatchId, executionStatus: state, waitingReason: null,
    currentActivity: state === 'PAUSED' ? RAIL_CARD_WAITING : null,
    steps: durations.map(({ name, durationMs }, index) => ({
      stepId: index + 1, name, status: spec.steps[index], planStatus: null, sourceAttempt: null,
      agentName: spec.name, executorId: null, executorName: state === 'FAILED' ? 'rev' : 'runner-order',
      error: null, subSteps: null, durationMs,
      attempts: spec.steps[index] === 'pending' ? null : [execution],
      currentDispatchId: spec.steps[index] === 'pending' ? null : dispatchId, executionStatus: null,
    })),
  };
  return { agents: [agent], executions: [execution], steps: [], totalUsage: null, closed: false };
}

const RAIL_CARD_IDS: Record<RailCardState, { agentId: number; dispatchId: number }> = {
  FAILED: { agentId: 31001, dispatchId: 8101 },
  SUCCEEDED: { agentId: 31002, dispatchId: 8102 },
  RUNNING: { agentId: 31003, dispatchId: 8103 },
  PAUSED: { agentId: 31004, dispatchId: 8104 },
};
const RAIL_CARD_ORDER: RailCardState[] = ['FAILED', 'SUCCEEDED', 'RUNNING', 'PAUSED'];
const RAIL_CARD_SWITCH: RailCardState[] = ['RUNNING', 'PAUSED', 'FAILED', 'SUCCEEDED'];

function StageOrderShowcase() {
  const [switchIndex, setSwitchIndex] = useState(0);
  const switchState = RAIL_CARD_SWITCH[switchIndex];
  return (
    <section data-testid="stage-order-fixture" style={{ marginTop: 24 }}>
      <output data-testid="stage-order-switch-state">{switchState}</output>
      <button type="button" data-testid="stage-order-switch" style={{ marginLeft: 12 }}
        onClick={() => setSwitchIndex((value) => (value + 1) % RAIL_CARD_SWITCH.length)}>切换状态</button>
      <div style={{ display: 'flex', flexWrap: 'wrap', gap: 12, marginTop: 12 }}>
        {RAIL_CARD_ORDER.map((state) => (
          <div key={state} data-testid={`stage-order-${state.toLowerCase()}`} style={{ width: 346 }}>
            <DeliveryProgress showWorkflowPlan={false} artifacts={[]}
              progress={railCardProgress(state, RAIL_CARD_IDS[state].agentId, RAIL_CARD_IDS[state].dispatchId)} />
          </div>
        ))}
        <div data-testid="stage-order-switch-card" style={{ width: 346 }}>
          <DeliveryProgress showWorkflowPlan={false} artifacts={[]} progress={railCardProgress(switchState, 31009, 8109)} />
        </div>
      </div>
    </section>
  );
}

// 工单 60672：入口收敛与产物粒度。当前 Dispatch 412（RUNNING）2 个产物、历史 411 1 个产物；
// 卡头/查看执行/实时活动/执行器行分别落终端/近期动作/产物，且产物 Tab 只列选中 Dispatch。
const SCOPE_EXECUTOR = 'runner-scope-a-very-long-executor-name-for-truncation-check';
const SCOPE_CURRENT = attempt(412, 'RUNNING', {
  agentId: 32001, agentName: 'Scope developer', executorName: SCOPE_EXECUTOR,
  startedAt: '2026-11-28T02:00:00Z', endedAt: null, durationMs: 120000, canPause: true,
  stepTimings: [{ stepId: 1, name: 'Scope implementation', status: 'active', durationMs: 120000 }],
});
const SCOPE_HISTORY = attempt(411, 'SUCCEEDED', {
  agentId: 32001, agentName: 'Scope developer', executorName: SCOPE_EXECUTOR,
  startedAt: '2026-11-28T01:00:00Z', endedAt: '2026-11-28T01:01:00Z', durationMs: 60000,
  stepTimings: [{ stepId: 1, name: 'Scope analysis', status: 'done', durationMs: 60000 }],
});
const SCOPE_ARTIFACTS: Artifact[] = [
  { id: 701, workitemId: 100, dispatchId: 411, name: 'artifacts/output/evidence/scope-old-report.md', type: 'EVIDENCE', size: 10, gmtCreate: '' },
  { id: 702, workitemId: 100, dispatchId: 412, name: 'artifacts/output/handoff/scope-summary.md', type: 'HANDOFF', size: 20, gmtCreate: '' },
  { id: 703, workitemId: 100, dispatchId: 412, name: 'artifacts/output/evidence/scope-probe.json', type: 'EVIDENCE', size: 30, gmtCreate: '' },
];

function ArtifactScopeShowcase() {
  return <section data-testid="artifact-scope-fixture" style={{ width: 346, marginTop: 24 }}>
    <DeliveryProgress showWorkflowPlan={false} artifacts={SCOPE_ARTIFACTS} progress={{
      steps: [], executions: [SCOPE_HISTORY, SCOPE_CURRENT],
      agents: [{
        agentId: 32001, agentName: 'Scope developer', status: 'active', durationMs: 180000,
        currentDispatchId: 412, executionStatus: 'RUNNING', waitingReason: null,
        steps: [{
          stepId: 1, name: 'Scope implementation', status: 'active', planStatus: null, sourceAttempt: null,
          agentName: 'Scope developer', executorId: null, executorName: SCOPE_EXECUTOR, error: null,
          subSteps: null, durationMs: 120000, attempts: [SCOPE_HISTORY, SCOPE_CURRENT],
          currentDispatchId: 412, executionStatus: 'RUNNING',
        }],
      }],
      totalDurationMs: null, closed: false,
    }} />
  </section>;
}

const EMPTY_ARTIFACT_EXECUTION = attempt(421, 'RUNNING', {
  agentId: 32101, agentName: 'Scope reviewer', executorName: null,
  startedAt: '2026-11-28T03:00:00Z', endedAt: null, durationMs: 30000,
  stepTimings: [{ stepId: 2, name: 'Scope review', status: 'active', durationMs: 30000 }],
});

function EmptyArtifactShowcase() {
  return <section data-testid="artifact-empty-fixture" style={{ maxWidth: 960, marginTop: 24 }}>
    <DeliveryProgress showWorkflowPlan={false} artifacts={[]} progress={{
      steps: [], executions: [EMPTY_ARTIFACT_EXECUTION],
      agents: [{
        agentId: 32101, agentName: 'Scope reviewer', status: 'active', durationMs: 30000,
        currentDispatchId: 421, executionStatus: 'RUNNING', waitingReason: null,
        steps: [{
          stepId: 2, name: 'Scope review', status: 'active', planStatus: null, sourceAttempt: null,
          agentName: 'Scope reviewer', executorId: null, executorName: null, error: null,
          subSteps: null, durationMs: 30000, attempts: [EMPTY_ARTIFACT_EXECUTION],
          currentDispatchId: 421, executionStatus: 'RUNNING',
        }],
      }],
      totalDurationMs: null, closed: false,
    }} />
  </section>;
}

// 工单 60755：历史交付关联的数字员工已删除或查不到名称时接口 agentName 为 null；空串与纯空白
// 同样按缺失处理。数据里保留一个正常中文名数字人和一个仅出现在 executions 的数字人，验证
// 侧栏头像 ·、名称 — 兜底与原名/首字展示互不影响。
function nullNameStep(agentId: number, dispatchId: number, agentName: string | null): DeliveryStep {
  return {
    stepId: 700 + agentId, name: '开发实现', status: 'active', planStatus: null, sourceAttempt: null,
    agentName, executorId: null, executorName: null, error: null, subSteps: null, durationMs: 60000,
    attempts: [attempt(dispatchId, 'RUNNING', { agentId, agentName })],
  };
}

const NULL_NAME_PROGRESS: DeliveryProgressModel = {
  steps: [],
  agents: [
    { agentId: 41001, agentName: null, status: 'active', durationMs: 60000, steps: [nullNameStep(41001, 7401, null)] },
    { agentId: 41002, agentName: '', status: 'failed', durationMs: 30000, steps: [nullNameStep(41002, 7402, '')] },
    { agentId: 41003, agentName: '   ', status: 'paused', durationMs: 20000, steps: [nullNameStep(41003, 7403, '   ')] },
    { agentId: 41004, agentName: '开发 Dev', status: 'active', durationMs: 90000, steps: [nullNameStep(41004, 7404, '开发 Dev')] },
  ],
  executions: [attempt(7409, 'SUCCEEDED', { agentId: 41009, agentName: null, durationMs: null })],
  totalDurationMs: null, closed: false,
};

function NullNameShowcase() {
  return <section data-testid="null-name-fixture" style={{ maxWidth: 960, marginTop: 24 }}>
    <DeliveryProgress showWorkflowPlan={false} progress={NULL_NAME_PROGRESS} artifacts={[]} />
  </section>;
}

const HANDOFF_FAILURE_ZH: HandoffFailureDetail = {
  reasonCode: 'TARGET_AGENT_HAS_NO_SDLC',
  targetType: 'AGENT',
  targetRef: 51002,
  targetName: 'FS开发数字人',
  targetRoleCode: 'FS_DEV',
  missingItems: ['AGENT_SDLC_BINDING'],
  suggestionKey: 'handoff.suggestion.bind_agent_sdlc',
  candidateCount: 1,
  message: '移交失败：目标数字员工“FS开发数字人（FS_DEV）”的当前生效版本未绑定 SDLC。请为该员工绑定 SDLC 并提交审核上线后重试。',
  suggestion: '为该数字员工绑定 SDLC，提交审核并上线后再重试。',
};

const HANDOFF_FAILURE_EN: HandoffFailureDetail = {
  reasonCode: 'TARGET_AGENT_HAS_NO_SDLC',
  targetType: 'AGENT',
  targetRef: 51002,
  targetName: 'FS开发数字人',
  targetRoleCode: 'FS_DEV',
  missingItems: ['AGENT_SDLC_BINDING'],
  suggestionKey: 'handoff.suggestion.bind_agent_sdlc',
  candidateCount: 1,
  message: 'Handoff failed: the current version of target digital employee "FS开发数字人 (FS_DEV)" has no SDLC bound. Bind an SDLC to this employee, submit it for review, publish it, then retry.',
  suggestion: 'Bind an SDLC to this digital employee, submit it for review, publish it, then retry.',
};

function handoffFailureProgress(detail: HandoffFailureDetail | null, dispatchId: number, agentId: number, stepId: number, rawError: string): DeliveryProgressModel {
  const execution = attempt(dispatchId, 'FAILED', {
    agentId, agentName: '代码评审员', executorName: 'review-runner', durationMs: 60000,
    error: rawError, failureDetail: detail,
    stepTimings: [{ stepId, name: '代码评审', status: 'failed', durationMs: 60000 }],
    control: caps({ resume: { allowed: true, mode: 'RETRY' } }),
  });
  const step: DeliveryStep = {
    stepId, name: '代码评审', status: 'failed', planStatus: null, sourceAttempt: null,
    agentName: '代码评审员', executorId: null, executorName: 'review-runner', error: rawError,
    failureDetail: detail,
    subSteps: detail?.message ? [{ name: detail.message, status: 'failed' }] : null,
    durationMs: 60000, attempts: [execution], currentDispatchId: dispatchId, executionStatus: 'FAILED',
  };
  return {
    steps: [],
    executions: [execution],
    agents: [{
      agentId, agentName: '代码评审员', status: 'failed', durationMs: 60000,
      currentDispatchId: dispatchId, executionStatus: 'FAILED', waitingReason: null,
      steps: [step],
    }],
    processGraph: {
      nodes: [{
        key: `dispatch-${dispatchId}`, dispatchId, agentId, agentName: '代码评审员',
        stepId, stepName: '代码评审', status: 'FAILED',
        startedAt: '2026-12-14T08:00:00Z', durationMs: 60000, error: rawError,
        failureMessage: detail?.message ?? null,
      }],
      edges: [],
    },
    totalDurationMs: 60000, closed: false,
  };
}

function HandoffFailureShowcase() {
  return <section data-testid="handoff-failure-fixture" style={{ marginTop: 24 }}>
    <div data-testid="handoff-failure-zh" style={{ maxWidth: 960 }}>
      <DeliveryProgress showWorkflowPlan={false} artifacts={[]}
        progress={handoffFailureProgress(HANDOFF_FAILURE_ZH, 81001, 50001, 51001, 'HANDOFF_TARGET_AGENT_HAS_NO_SDLC')} />
    </div>
    <div data-testid="handoff-failure-en" style={{ maxWidth: 960 }}>
      <DeliveryProgress showWorkflowPlan={false} artifacts={[]}
        progress={handoffFailureProgress(HANDOFF_FAILURE_EN, 81002, 50002, 51002, 'HANDOFF_TARGET_AGENT_HAS_NO_SDLC')} />
    </div>
    <div data-testid="handoff-failure-fallback" style={{ maxWidth: 960 }}>
      <DeliveryProgress showWorkflowPlan={false} artifacts={[]}
        progress={handoffFailureProgress(null, 81003, 50003, 51003, 'HANDOFF_SOURCE_SUPERSEDED')} />
    </div>
  </section>;
}

const client = new QueryClient({ defaultOptions: { queries: { retry: false, refetchOnWindowFocus: false }, mutations: { retry: false } } });
createRoot(document.getElementById('root')!).render(
  <LocaleProvider>
    <AppearanceProvider accent="#2563eb">
      <QueryClientProvider client={client}>
        <MemoryRouter initialEntries={['/']}>
          <div style={{ padding: 24 }}>
            <ActionBarShowcase />
            <ControlTimelineShowcase />
            <WorkbenchShowcase />
            <RepairWorkbenchShowcase />
            <StageProgressShowcase />
            <StageOrderShowcase />
            <ArtifactScopeShowcase />
            <EmptyArtifactShowcase />
            <NullNameShowcase />
            <HandoffFailureShowcase />
            <CommentStopShowcase />
          </div>
        </MemoryRouter>
      </QueryClientProvider>
    </AppearanceProvider>
  </LocaleProvider>,
);
