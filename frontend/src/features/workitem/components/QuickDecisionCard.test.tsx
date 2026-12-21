import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { message } from 'antd';
import { http, HttpResponse } from 'msw';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { server } from '@/test/mocks/server';
import { i18n } from '@/shared/i18n';
import { QuickDecisionCard } from './QuickDecisionCard';

beforeEach(async () => { await i18n.changeLanguage('zh-CN'); });
afterEach(() => { delete document.documentElement.dataset.uiLayout; });

function setup(kind = 'HANDOFF', canAct = true) {
  const writes: unknown[] = [];
  const parentClick = vi.fn();
  let revision = 1;
  let applied = false;
  const card = {id:9, kind, state:'READY', question:'Should we test a replica?', canAct,
    receiver:{id:6,name:'RD'}, options:[{label:'Test a replica',instruction:'run a comparison',tradeoff:'Needs a test instance'}]};
  server.use(
    http.post('/api/workitems/31/quick-decision/prepare', () => HttpResponse.json({success:true,data:applied ? null : {...card,revision}})),
    http.post('/api/workitems/31/quick-decision/act', async ({request}) => {
      const arg = await request.json() as {action:string}; writes.push(arg);
      if (arg.action === 'clarify') revision++; else applied = true;
      return HttpResponse.json({success:true,data:true});
    }));
  render(<QueryClientProvider client={new QueryClient({defaultOptions:{queries:{retry:false}}})}>
    <div onClick={parentClick}><QuickDecisionCard id={31} title="Replica verification"/></div></QueryClientProvider>);
  return {writes,parentClick};
}

it('submits one versioned option from the board without opening the work item', async () => {
  const {writes,parentClick} = setup();
  expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  expect(screen.queryByText('Should we test a replica?')).not.toBeInTheDocument();
  const trigger = await screen.findByRole('button', {name:'快速决策'});
  expect(trigger).toHaveAttribute('data-decision-state', 'ready');
  fireEvent.click(trigger);
  await waitFor(() => expect(screen.getByRole('dialog', {name:/工单决策.*31/})).toBeVisible());
  expect(screen.getByText('Replica verification')).toBeVisible();
  fireEvent.click(await screen.findByRole('button',{name:/上策.*Test a replica/}));
  await waitFor(() => expect(writes).toEqual([{id:9,revision:1,action:'option',option:0}]));
  expect(parentClick).not.toHaveBeenCalled();
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
});

it('requests clarification without applying a decision, then sends the human instruction verbatim', async () => {
  const {writes} = setup();
  fireEvent.click(await screen.findByRole('button', {name:'快速决策'}));
  fireEvent.click(await screen.findByText('让 Agent 说清楚'));
  await waitFor(() => expect(writes).toHaveLength(1));
  await waitFor(() => expect(screen.getByText('我有其他指示').closest('button')).not.toBeDisabled());
  fireEvent.click(screen.getByText('我有其他指示'));
  fireEvent.change(screen.getByRole('textbox'),{target:{value:'verify only the staging version'}});
  fireEvent.click(screen.getByText('按我的指示推进'));
  await waitFor(() => expect(writes).toEqual([{id:9,revision:1,action:'clarify'},
    {id:9,revision:2,action:'custom',text:'verify only the staging version'}]));
});

it('renders explicit approval actions and keeps a read-only viewer from replying', async () => {
  const {writes} = setup('APPROVAL',false);
  fireEvent.click(await screen.findByRole('button', {name:'查看决策'}));
  expect(await screen.findByRole('button', {name: '批准本次交付'})).toBeDisabled();
  expect(screen.queryByText('我有其他指示')).toBeNull();
  expect(screen.queryByText(/上策/)).toBeNull();
  expect(writes).toEqual([]);
});

it('shows visible tradeoff and target role tag on ready options, and folds generic fallback while progress advice generates', async () => {
  const writes: unknown[] = [];
  server.use(
    http.post('/api/workitems/42/quick-decision/prepare', () => HttpResponse.json({
      success: true,
      data: {
        id: 15, revision: 1, kind: 'PROGRESS', state: 'READY', canAct: true,
        question: '进展：MR #88 远程 CI 已通过。\n卡点：待确定是否直接交 QA 验收。\n决策：先交 QA 还是先由人工核对？',
        receiver: { id: 6, name: 'Terraform RD 数字员工' },
        options: [
          {
            label: '交 Terraform QA 独立验收 MR #88',
            actor: 'AGENT',
            instruction: '请按最新评论复核 MR #88 的 ACC 与 CI 证据。',
            tradeoff: '依据：最新评论已附远程 CI 通过链接。\n取舍：直接推进至验收阶段。',
            targetAgentId: 9,
            targetAgentName: 'Terraform QA 数字员工',
          },
          {
            label: '先由人工协调测试账号配额',
            actor: 'HUMAN',
            instruction: '我先去协调共享测试账号配额，恢复后再唤醒 RD。',
            tradeoff: '依据：共享账号配额不足。\n取舍：不让数字员工空跑。',
          },
        ],
      },
    })),
    http.post('/api/workitems/43/quick-decision/prepare', () => HttpResponse.json({
      success: true,
      data: {
        id: 16, revision: 1, kind: 'PROGRESS', state: 'QUEUED', canAct: true,
        question: '当前状态：开发中 · 最近执行：已完成',
        receiver: { id: 6, name: 'Terraform RD 数字员工' },
        options: [
          { label: '从上次进度继续', instruction: '继续', tradeoff: '通用' },
          { label: '先做最小验证', instruction: '验证', tradeoff: '通用' },
          { label: '先补齐缺失条件', instruction: '补齐', tradeoff: '通用' },
        ],
      },
    })),
    http.post('/api/workitems/43/quick-decision/act', async ({ request }) => {
      writes.push(await request.json());
      return HttpResponse.json({ success: true, data: true });
    }),
  );

  render(<QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
    <QuickDecisionCard id={42} title="ADB 资源化率" progress />
    <QuickDecisionCard id={43} title="等待生成具体建议" progress />
  </QueryClientProvider>);

  const readyTrigger = await screen.findByRole('button', { name: '快速推进' });
  expect(readyTrigger).toHaveAttribute('data-decision-state', 'ready');
  const preparingTrigger = await screen.findByRole('button', { name: '建议准备中' });
  expect(preparingTrigger).toHaveAttribute('data-decision-state', 'preparing');

  fireEvent.click(readyTrigger);
  await waitFor(() => expect(screen.getByText('最新评论已附远程 CI 通过链接。')).toBeVisible());
  expect(screen.getByText('进展')).toBeVisible();
  expect(screen.getByText('卡点')).toBeVisible();
  expect(screen.getByText('改派 Terraform QA 数字员工')).toBeVisible();
  expect(screen.getByText('人工处理 · 不唤醒数字员工')).toBeVisible();
  expect(screen.getByText('查看将记录的人工处理说明')).toBeVisible();
  fireEvent.click(screen.getByRole('button', { name: 'Close' }));

  fireEvent.click(preparingTrigger);
  await waitFor(() => expect(screen.getByText(/Agent 正在结合工单最新状态、历史评论、交付产物与工作流生成具体推进建议/)).toBeVisible());
  const fallbackSummary = screen.getByText('不等具体建议，先用通用方式推进');
  expect(fallbackSummary.closest('details')).not.toHaveAttribute('open');
  fireEvent.click(fallbackSummary);
  fireEvent.click(screen.getByRole('button', { name: /中策.*先做最小验证/ }));
  await waitFor(() => expect(writes).toEqual([{ id: 16, revision: 1, action: 'standard', option: 1 }]));
});

it('prepares progress cards automatically on mount without waiting for click, and shows auto-analyzed hints', async () => {
  const calls: string[] = [];
  server.use(
    http.post('/api/workitems/44/quick-decision/prepare', ({ request }) => {
      const url = new URL(request.url);
      const isPeek = url.searchParams.get('peek') === 'true';
      calls.push(isPeek ? 'peek' : 'prepare');
      return HttpResponse.json({
        success: true,
        data: {
          id: 17, revision: 1, kind: 'PROGRESS', state: 'QUEUED', canAct: true,
          question: '当前状态：开发中 · 最近执行：已完成',
          options: [{ label: '从上次进度继续', instruction: '继续', tradeoff: '通用' }],
        },
      });
    }),
    http.post('/api/workitems/45/quick-decision/prepare', () => HttpResponse.json({
      success: true,
      data: {
        id: 18, revision: 1, kind: 'HANDOFF', state: 'READY', canAct: true,
        question: '进展：已发布 beta。',
        options: [
          { label: '合并 MR', instruction: '合并', tradeoff: '快', actor: 'HUMAN' },
          { label: '继续观察', instruction: '观察', tradeoff: '稳', actor: 'HUMAN' },
        ],
      },
    })),
  );

  render(<QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
    <QuickDecisionCard id={44} title="自动触发推进建议" progress />
    <QuickDecisionCard id={45} title="就绪态显性提示" />
  </QueryClientProvider>);

  await waitFor(() => expect(calls).toEqual(['prepare']));
  expect(await screen.findByText('后台自动分析中，就绪后自动更新')).toBeVisible();
  const preparingTrigger = await screen.findByRole('button', { name: '建议准备中' });
  expect(preparingTrigger).toHaveAttribute('data-decision-state', 'preparing');

  const readyTrigger = await screen.findByRole('button', { name: '快速决策' });
  expect(readyTrigger).toHaveAttribute('data-decision-state', 'ready');
  expect(await screen.findByText('已自动分析就绪 · 2 个建议方案，点击直接查看')).toBeVisible();
});

it('shows an error alert and keeps the dialog open when decision submission fails', async () => {
  server.use(
    http.post('/api/workitems/46/quick-decision/prepare', () => HttpResponse.json({
      success: true,
      data: {
        id: 21, revision: 1, kind: 'HANDOFF', state: 'READY', canAct: true,
        question: 'Proceed?', receiver: { id: 6, name: 'RD' },
        options: [{ label: 'Go', instruction: 'run', tradeoff: 'none' }],
      },
    })),
    http.post('/api/workitems/46/quick-decision/act', () => HttpResponse.json({
      success: false, code: '10000', message: 'server exploded',
    })),
  );

  render(<QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
    <QuickDecisionCard id={46} title="Failure case" />
  </QueryClientProvider>);

  fireEvent.click(await screen.findByRole('button', { name: '快速决策' }));
  fireEvent.click(await screen.findByRole('button', { name: /上策.*Go/ }));
  expect(await screen.findByRole('alert')).toBeInTheDocument();
  expect(screen.getByRole('dialog')).toBeInTheDocument();
});

it('allows reloading after a prepare failure', async () => {
  let attempts = 0;
  server.use(
    http.post('/api/workitems/50/quick-decision/prepare', () => {
      attempts += 1;
      if (attempts <= 2) return HttpResponse.error();
      return HttpResponse.json({
        success: true,
        data: {
          id: 25, revision: 1, kind: 'HANDOFF', state: 'READY', canAct: true,
          question: 'Retry worked?', receiver: { id: 6, name: 'RD' },
          options: [{ label: 'Proceed', instruction: 'run', tradeoff: 'none' }],
        },
      });
    }),
  );

  render(<QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
    <QuickDecisionCard id={50} title="Reload case" />
  </QueryClientProvider>);

  fireEvent.click(await screen.findByRole('button', { name: '建议准备中' }));
  fireEvent.click(await screen.findByRole('button', { name: '重新读取决策' }));
  expect(await screen.findByText('Retry worked?')).toBeInTheDocument();
});

it('routes structured INPUT cards through the elicitation wizard and sends answer or cancels', async () => {
  const writes: unknown[] = [];
  const prepared = {
    id: 22, revision: 1, kind: 'INPUT', state: 'READY', canAct: true,
    question: 'Provide details', receiver: { id: 6, name: 'RD' },
    schema: {
      type: 'object',
      properties: {
        a: { type: 'string', title: 'Field A' },
        b: { type: 'string', title: 'Field B' },
      },
      required: ['a', 'b'],
    },
    options: [],
  };
  server.use(
    http.post('/api/workitems/47/quick-decision/prepare', () => HttpResponse.json({ success: true, data: prepared })),
    http.post('/api/workitems/47/quick-decision/act', async ({ request }) => {
      writes.push(await request.json());
      return HttpResponse.json({ success: true, data: true });
    }),
  );

  render(<QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
    <QuickDecisionCard id={47} title="Structured input" />
  </QueryClientProvider>);

  fireEvent.click(await screen.findByRole('button', { name: '快速决策' }));
  fireEvent.click(await screen.findByText('我有其他指示'));
  const wizard = await screen.findByTestId('elicitation-wizard-22');
  fireEvent.click(within(wizard).getByTestId('elicitation-skip-22'));
  await waitFor(() => expect(screen.queryByTestId('elicitation-wizard-22')).not.toBeInTheDocument());

  fireEvent.click(screen.getByText('我有其他指示'));
  const wizard2 = await screen.findByTestId('elicitation-wizard-22');
  const firstInput = within(wizard2).getByRole('textbox');
  fireEvent.change(firstInput, { target: { value: 'alpha' } });
  fireEvent.click(within(wizard2).getByTestId('elicitation-next-22'));
  const secondInput = await waitFor(() => within(wizard2).getByRole('textbox'));
  fireEvent.change(secondInput, { target: { value: 'beta' } });
  const submit = within(wizard2).getByTestId('elicitation-submit-22');
  await waitFor(() => expect(submit).not.toBeDisabled(), { timeout: 2500 });
  fireEvent.click(submit);
  await waitFor(() => expect(writes).toHaveLength(1));
  expect(writes[0]).toMatchObject({ id: 22, revision: 1, action: 'custom', answer: { a: 'alpha', b: 'beta' } });
});

it('approves and rejects approval cards with versioned payloads', async () => {
  const writes: unknown[] = [];
  const approval = {
    id: 26, revision: 3, kind: 'APPROVAL', state: 'READY', canAct: true,
    question: 'Approve release?', receiver: { id: 6, name: 'RD' }, options: [],
    approvalContext: { fingerprint: 'sha256-abc', evidenceRefs: ['artifact-1', 'artifact-2'] },
  };
  server.use(
    http.post('/api/workitems/48/quick-decision/prepare', () => HttpResponse.json({ success: true, data: approval })),
    http.post('/api/workitems/48/quick-decision/act', async ({ request }) => {
      writes.push(await request.json());
      return HttpResponse.json({ success: true, data: true });
    }),
    http.post('/api/workitems/49/quick-decision/prepare', () => HttpResponse.json({ success: true, data: { ...approval, id: 27 } })),
    http.post('/api/workitems/49/quick-decision/act', async ({ request }) => {
      writes.push(await request.json());
      return HttpResponse.json({ success: true, data: true });
    }),
  );

  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const first = render(<QueryClientProvider client={client}>
    <QuickDecisionCard id={48} title="Approval card" />
  </QueryClientProvider>);
  fireEvent.click(await screen.findByRole('button', { name: '快速决策' }));
  expect(await screen.findByText('sha256-abc')).toBeInTheDocument();
  expect(screen.getByText('artifact-1')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: '批准本次交付' }));
  await waitFor(() => expect(writes).toEqual([{ id: 26, revision: 3, action: 'approve' }]));
  first.unmount();

  const second = render(<QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
    <QuickDecisionCard id={49} title="Approval reject card" />
  </QueryClientProvider>);
  fireEvent.click(await screen.findByRole('button', { name: '快速决策' }));
  fireEvent.click(await screen.findByText('要求修改'));
  fireEvent.change(screen.getByRole('textbox'), { target: { value: 'Please add rollback plan' } });
  fireEvent.click(screen.getByRole('button', { name: '驳回并提交修改意见' }));
  await waitFor(() => expect(writes).toEqual([
    { id: 26, revision: 3, action: 'approve' },
    { id: 27, revision: 3, action: 'reject', text: 'Please add rollback plan' },
  ]));
  second.unmount();
});

it('opens followup clarification input and submits the question', async () => {
  const { writes } = setup();
  fireEvent.click(await screen.findByRole('button', { name: '快速决策' }));
  fireEvent.click(await screen.findByText('补充问题'));
  fireEvent.change(screen.getByPlaceholderText('希望 Agent 解释什么？可直接发送。'), {
    target: { value: 'Why staging?' },
  });
  fireEvent.click(screen.getByRole('button', { name: '请 Agent 重新说明' }));
  await waitFor(() => expect(writes).toEqual([{ id: 9, revision: 1, action: 'clarify', text: 'Why staging?' }]));
});

it('observes visibility through IntersectionObserver when available', async () => {
  let callback: ((entries: Array<{ isIntersecting: boolean }>) => void) | null = null;
  const observe = vi.fn();
  const disconnect = vi.fn();
  const original = (globalThis as { IntersectionObserver?: unknown }).IntersectionObserver;
  class MockIntersectionObserver {
    constructor(cb: (entries: Array<{ isIntersecting: boolean }>) => void) {
      callback = cb;
    }
    observe = observe;
    disconnect = disconnect;
  }
  (globalThis as { IntersectionObserver?: unknown }).IntersectionObserver = MockIntersectionObserver;
  server.use(
    http.post('/api/workitems/51/quick-decision/prepare', () => HttpResponse.json({ success: true, data: null })),
  );
  const view = render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <QuickDecisionCard id={51} title="IO case" />
    </QueryClientProvider>,
  );
  await waitFor(() => expect(observe).toHaveBeenCalled());
  act(() => callback?.([{ isIntersecting: true }]));
  view.unmount();
  expect(disconnect).toHaveBeenCalled();
  if (original === undefined) delete (globalThis as { IntersectionObserver?: unknown }).IntersectionObserver;
  else (globalThis as { IntersectionObserver?: unknown }).IntersectionObserver = original;
});

it('prepares a decision only after the card becomes visible and keeps it idle after leaving the viewport', async () => {
  let callback: ((entries: Array<{ isIntersecting: boolean }>) => void) | null = null;
  const observe = vi.fn();
  const disconnect = vi.fn();
  const original = (globalThis as { IntersectionObserver?: unknown }).IntersectionObserver;
  class MockIntersectionObserver {
    constructor(cb: (entries: Array<{ isIntersecting: boolean }>) => void) { callback = cb; }
    observe = observe;
    disconnect = disconnect;
  }
  (globalThis as { IntersectionObserver?: unknown }).IntersectionObserver = MockIntersectionObserver;
  let prepares = 0;
  server.use(
    http.post('/api/workitems/52/quick-decision/prepare', () => {
      prepares += 1;
      return HttpResponse.json({
        success: true,
        data: {
          id: 32, revision: 1, kind: 'HANDOFF', state: 'READY', canAct: true,
          question: 'Visible now?', receiver: { id: 6, name: 'RD' },
          options: [{ label: 'Go', instruction: 'run', tradeoff: 'none' }],
        },
      });
    }),
  );
  const view = render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <QuickDecisionCard id={52} title="Visibility case" />
    </QueryClientProvider>,
  );
  await waitFor(() => expect(observe).toHaveBeenCalled());
  expect(prepares).toBe(0);
  expect(screen.queryByRole('button', { name: '快速决策' })).not.toBeInTheDocument();
  act(() => callback?.([{ isIntersecting: true }]));
  expect(await screen.findByRole('button', { name: '快速决策' })).toBeVisible();
  await waitFor(() => expect(prepares).toBe(1));
  act(() => callback?.([{ isIntersecting: false }]));
  expect(prepares).toBe(1);
  view.unmount();
  expect(disconnect).toHaveBeenCalled();
  if (original === undefined) delete (globalThis as { IntersectionObserver?: unknown }).IntersectionObserver;
  else (globalThis as { IntersectionObserver?: unknown }).IntersectionObserver = original;
});

it('keeps mobile read-only permissions and submits a writable mobile decision once with success feedback', async () => {
  document.documentElement.dataset.uiLayout = 'mobile';
  const successSpy = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
  server.use(
    http.post('/api/workitems/53/quick-decision/prepare', () => HttpResponse.json({
      success: true,
      data: {
        id: 33, revision: 1, kind: 'HANDOFF', state: 'READY', canAct: false,
        question: 'Read only?', receiver: { id: 6, name: 'RD' },
        options: [{ label: 'Go', instruction: 'run', tradeoff: 'none' }],
      },
    })),
  );
  const readonlyView = render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <QuickDecisionCard id={53} title="Mobile readonly" />
    </QueryClientProvider>,
  );
  fireEvent.click(await screen.findByRole('button', { name: '查看决策' }));
  expect(await screen.findByRole('button', { name: /上策.*Go/ })).toBeDisabled();
  expect(screen.queryByText('让 Agent 说清楚')).not.toBeInTheDocument();
  expect(screen.queryByText('我有其他指示')).not.toBeInTheDocument();
  readonlyView.unmount();

  const writes: unknown[] = [];
  let release!: () => void;
  const pending = new Promise<void>((resolve) => { release = resolve; });
  server.use(
    http.post('/api/workitems/54/quick-decision/prepare', () => HttpResponse.json({
      success: true,
      data: {
        id: 34, revision: 2, kind: 'HANDOFF', state: 'READY', canAct: true,
        question: 'Proceed?', receiver: { id: 6, name: 'RD' },
        options: [{ label: 'Go', instruction: 'run', tradeoff: 'none' }],
      },
    })),
    http.post('/api/workitems/54/quick-decision/act', async ({ request }) => {
      writes.push(await request.json());
      await pending;
      return HttpResponse.json({ success: true, data: true });
    }),
  );
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <QuickDecisionCard id={54} title="Mobile writable" />
    </QueryClientProvider>,
  );
  fireEvent.click(await screen.findByRole('button', { name: '快速决策' }));
  const option = await screen.findByRole('button', { name: /上策.*Go/ });
  expect(option).not.toBeDisabled();
  fireEvent.click(option);
  await waitFor(() => expect(writes).toHaveLength(1));
  expect(writes[0]).toEqual({ id: 34, revision: 2, action: 'option', option: 0 });
  expect(option).toBeDisabled();
  fireEvent.click(option);
  expect(writes).toHaveLength(1);
  release();
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  expect(successSpy).toHaveBeenCalledWith('工单 54 已收到你的决策');
  successSpy.mockRestore();
});

it('shows failure feedback on mobile and keeps the decision retryable', async () => {
  document.documentElement.dataset.uiLayout = 'mobile';
  let attempts = 0;
  server.use(
    http.post('/api/workitems/56/quick-decision/prepare', () => HttpResponse.json({
      success: true,
      data: {
        id: 35, revision: 1, kind: 'HANDOFF', state: 'READY', canAct: true,
        question: 'Fail?', receiver: { id: 6, name: 'RD' },
        options: [{ label: 'Go', instruction: 'run', tradeoff: 'none' }],
      },
    })),
    http.post('/api/workitems/56/quick-decision/act', () => {
      attempts += 1;
      if (attempts === 1) {
        return HttpResponse.json({ success: false, code: '10000', message: 'server exploded' });
      }
      return HttpResponse.json({ success: true, data: true });
    }),
  );
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <QuickDecisionCard id={56} title="Mobile failure" />
    </QueryClientProvider>,
  );
  fireEvent.click(await screen.findByRole('button', { name: '快速决策' }));
  fireEvent.click(await screen.findByRole('button', { name: /上策.*Go/ }));
  expect(await screen.findByRole('alert')).toBeInTheDocument();
  expect(screen.getByRole('dialog')).toBeInTheDocument();
  const retry = await waitFor(() => {
    const button = screen.getByRole('button', { name: /上策.*Go/ });
    expect(button).not.toBeDisabled();
    return button;
  });
  fireEvent.click(retry);
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  expect(attempts).toBe(2);
});
