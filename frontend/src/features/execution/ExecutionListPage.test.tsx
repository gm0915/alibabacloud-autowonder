import { describe, it, expect, beforeEach, vi } from 'vitest';
import { render, screen, fireEvent, waitFor, act, within } from '@testing-library/react';
import { MemoryRouter, createMemoryRouter, RouterProvider } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
// Load the real route graph during collection, outside the interaction test's timeout.
import { createAppRoutes } from '@/app/router';
import { ExecutionListPage } from './ExecutionListPage';
import { ExecutionDetailDrawer } from './components/ExecutionDetailDrawer';
import { statusMeta } from './statusMeta';
import { i18n } from '@/shared/i18n';
import { DisplayModeProvider } from '@/shared/layout/DisplayModeProvider';
import userEvent from '@testing-library/user-event';

const ROW = {
  id: 312,
  workitemId: 312,
  sdlcStepId: 1,
  agentId: 20,
  agentVersionId: 30,
  executorId: 40,
  status: 'SUCCEEDED',
  attempt: 1,
  resultSummary: '构建通过, PR 已创建',
  error: null,
  packageOssRef: null,
  gmtCreate: '2026-07-11T14:22:00',
  gmtModified: '2026-07-11T14:22:40',
  workitemTitle: '登录页重构',
  agentName: '前端开发',
  agentVersionNo: 7,
  executorName: 'dev-01',
  artifacts: null,
};

const LONG_MARKDOWN = [
  '### 执行结果',
  '',
  '- 构建通过',
  '- 已创建 PR',
  '',
  '```text',
  'very long output',
  '```',
].join('\n');

function renderPage() {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter>
        <ExecutionListPage />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

function renderMobilePage(initialEntry = '/executions') {
  const userAgent = vi.spyOn(navigator, 'userAgent', 'get').mockReturnValue('Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) Mobile');
  for (let index = window.localStorage.length - 1; index >= 0; index -= 1) {
    const key = window.localStorage.key(index);
    if (key?.startsWith('autowonder.ui.layout.')) window.localStorage.removeItem(key);
  }
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  const router = createMemoryRouter([
    { path: '/executions', element: <ExecutionListPage /> },
    { path: '/workitems/:id', element: <ExecutionListPage /> },
  ], { initialEntries: [initialEntry] });
  render(
    <QueryClientProvider client={queryClient}>
      <DisplayModeProvider>
        <RouterProvider router={router} />
      </DisplayModeProvider>
    </QueryClientProvider>,
  );
  return {
    router,
    restore: () => {
      userAgent.mockRestore();
      for (let index = window.localStorage.length - 1; index >= 0; index -= 1) {
        const key = window.localStorage.key(index);
        if (key?.startsWith('autowonder.ui.layout.')) window.localStorage.removeItem(key);
      }
    },
  };
}

beforeEach(async () => {
  await i18n.changeLanguage('zh-CN');
  window.localStorage.removeItem('autowonder.executions.pageSize');
});

it('keeps the loaded table interactive while refreshing its data', async () => {
  let finishRefresh!: () => void;
  const pendingRefresh = new Promise<void>(resolve => { finishRefresh = resolve; });
  let requestCount = 0;
  server.use(http.get('/api/dispatches', async () => {
    if (++requestCount > 1) await pendingRefresh;
    return HttpResponse.json({ success: true, data: { list: [ROW], total: 1, page: 1, pageSize: 10 } });
  }));
  const { container } = renderPage();
  const title = await screen.findByText(ROW.workitemTitle);
  const cells = within(title.closest('tr')!).getAllByRole('cell');
  for (const cell of cells) {
    fireEvent.mouseEnter(cell);
    expect(cell).not.toHaveClass('ant-table-cell-row-hover');
    fireEvent.mouseLeave(cell);
  }
  try {
    fireEvent.click(screen.getByRole('button', { name: '刷新' }));
    await waitFor(() => expect(requestCount).toBe(2));
    expect(screen.getByText(ROW.workitemTitle)).toBe(title);
    expect(container.querySelector('.ant-spin-spinning')).toBeNull();
  } finally {
    await act(async () => { finishRefresh(); });
  }
});

// Catch missing route subscriptions, translated query values, and locale-driven state resets.
it('updates the actual cached executions route while retaining filters, page and open detail', async () => {
  const requests: URL[] = [];
  let supportingRequests = 0;
  const raw = { ...ROW, workitemTitle: '<b>自定义工单</b>', agentName: '<i>自定义 Agent</i>', executorName: '<em>原始执行器</em>' };
  server.use(
    http.get('/api/dispatches', ({ request }) => {
      requests.push(new URL(request.url));
      return HttpResponse.json({ success: true, data: { list: [raw], total: 21, page: 1, pageSize: 10 } });
    }),
    http.get('/api/agents', () => {
      supportingRequests += 1;
      return HttpResponse.json({ success: true, data: [{ id: 20, name: '筛选 Agent', avatarUrl: null, status: 'ONLINE', onlineVersionId: 30, editingVersionId: null, latestVersionNo: 7, version: 1, gmtCreate: ROW.gmtCreate }] });
    }),
    http.get('/api/dispatches/312', () => {
      supportingRequests += 1;
      return HttpResponse.json({ success: true, data: { ...raw, resultSummary: LONG_MARKDOWN, artifacts: [] } });
    }),
  );
  const route = createAppRoutes().flatMap(r => r.children ?? []).find(r => r.path === '/executions');
  expect(route).toBeDefined();
  const router = createMemoryRouter([route!], { initialEntries: ['/executions'] });
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  render(<QueryClientProvider client={client}><RouterProvider router={router} /></QueryClientProvider>);
  const user = userEvent.setup();
  const heading = await screen.findByRole('heading', { name: '执行记录' });
  const input = screen.getByPlaceholderText('工单 ID');
  await act(async () => { await user.type(input, '312'); });
  await waitFor(() => expect(requests[requests.length - 1]?.searchParams.get('workitem_id')).toBe('312'));
  await act(async () => { await user.click(screen.getByText('近 7 天')); });
  await act(async () => { await user.click(screen.getAllByRole('combobox')[0]); });
  const agentOption = await screen.findByText('筛选 Agent');
  await act(async () => { await user.click(agentOption); });
  await screen.findByTitle('2');
  await act(async () => { await user.click(screen.getByTitle('2')); });
  await waitFor(() => {
    expect(requests[requests.length - 1]?.searchParams.get('page')).toBe('2');
    expect(requests[requests.length - 1]?.searchParams.get('agent_id')).toBe('20');
    expect(requests[requests.length - 1]?.searchParams.get('time_range')).toBe('7d');
  });
  await act(async () => { await user.click(screen.getByText('详情')); });
  const dialog = await screen.findByRole('dialog');
  await within(dialog).findByText('执行详情 · #312');
  const markdown = within(dialog).getByRole('heading', { name: '执行结果' });
  await waitFor(() => expect(client.isFetching()).toBe(0));
  const cachedQueries = client.getQueryCache().getAll().map(query => [query, query.state.data] as const);
  const requestCount = requests.length;
  const supportingRequestCount = supportingRequests;
  await act(async () => { await i18n.changeLanguage('en-US'); });
  expect(screen.getByRole('heading', { name: 'Executions' })).toBe(heading);
  expect(screen.getByPlaceholderText('Work item ID')).toBe(input);
  expect(input).toHaveValue('312');
  expect(screen.getByTitle('2')).toHaveClass('ant-pagination-item-active');
  expect(screen.getByText('Last 7 days').closest('label')).toHaveClass('ant-segmented-item-selected');
  expect(screen.getByText('21 executions')).toBeInTheDocument();
  expect(requests).toHaveLength(requestCount);
  expect(supportingRequests).toBe(supportingRequestCount);
  for (const [query, data] of cachedQueries) expect(query.state.data).toBe(data);
  expect(screen.getByRole('dialog')).toBe(dialog);
  expect(within(dialog).getByText('Execution details · #312')).toBeInTheDocument();
  expect(within(dialog).getByRole('heading', { name: '执行结果' })).toBe(markdown);
  expect(within(dialog).getByText('No artifacts')).toBeInTheDocument();
  expect(within(dialog).getByRole('button', { name: 'View Agent' })).toBeEnabled();
  // 抽屉头部状态标签 + 时间线步骤 + 键值区状态行共三处
  expect(within(dialog).getAllByText('Succeeded')).toHaveLength(3);
  expect(screen.getAllByText('<b>自定义工单</b>')[0].querySelector('b')).toBeNull();
  expect(within(dialog).getByText('#312 <b>自定义工单</b>').querySelector('b')).toBeNull();
  expect(within(dialog).getByText('<i>自定义 Agent</i>').querySelector('i')).toBeNull();
  // 执行器名以身份组件渲染（表格与抽屉各一处），时间列拆为日期/时间两行
  const cell = screen.getAllByText('<em>原始执行器</em>')[0].closest('tr')!;
  expect(within(cell).getByText('7/11/2026')).toBeInTheDocument();
  expect(within(cell).getByText('14:22:00')).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Refresh' })).toBeInTheDocument();
  await act(async () => { await user.click(screen.getAllByRole('combobox')[1]); });
  const statusOption = await screen.findByText('Succeeded', { selector: '.ant-select-item-option-content' });
  await act(async () => { await user.click(statusOption); });
  await waitFor(() => expect(requests[requests.length - 1]?.searchParams.get('status')).toBe('SUCCEEDED'));
  await screen.findByTitle('2');
  await act(async () => { await user.click(screen.getByTitle('2')); });
  await waitFor(() => expect(requests[requests.length - 1]?.searchParams.get('page')).toBe('2'));
  const filteredRequestCount = requests.length;
  await act(async () => { await i18n.changeLanguage('zh-CN'); });
  expect(screen.getByRole('heading', { name: '执行记录' })).toBe(heading);
  expect(screen.getByText('共 21 条')).toBeInTheDocument();
  expect(screen.getByText('成功', { selector: '.ant-select-selection-item' })).toBeInTheDocument();
  expect(screen.getByTitle('2')).toHaveClass('ant-pagination-item-active');
  expect(requests).toHaveLength(filteredRequestCount);
  expect(supportingRequests).toBe(supportingRequestCount);
  expect(input).toHaveValue('312');
});

// Catch a drawer that only updates via a parent rerender or rewrites server/user content.
it('updates an independently mounted failed drawer and keeps raw errors and artifacts safe', async () => {
  server.use(http.get('/api/dispatches/312', () => HttpResponse.json({ success: true, data: {
    ...ROW, status: 'FAILED', error: '<b>服务器原始错误</b>', resultSummary: LONG_MARKDOWN,
    artifacts: [{ id: 9, workitemId: 312, dispatchId: 312, name: '<i>产物原名</i>', type: '<b>自定义类型</b>', size: 15, gmtCreate: ROW.gmtCreate }],
  } })));
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  render(<QueryClientProvider client={client}><MemoryRouter><ExecutionDetailDrawer dispatchId={312} open onClose={() => {}} /></MemoryRouter></QueryClientProvider>);
  const dialog = await screen.findByRole('dialog');
  await within(dialog).findByText('错误');
  // The alert now carries an intentional copy affordance; raw error safety is asserted below
  // by rendering the literal markup as text (no nested <b> element).
  expect(within(dialog).getByRole('alert').querySelector('.anticon-copy')).not.toBeNull();
  const rawError = within(dialog).getByText('<b>服务器原始错误</b>');
  await act(async () => { await i18n.changeLanguage('en-US'); });
  expect(within(dialog).getByText('Error')).toBeInTheDocument();
  expect(within(dialog).getAllByText('Failed')).toHaveLength(3);
  expect(within(dialog).getByText('Pending')).toBeInTheDocument();
  expect(within(dialog).getByText('Acknowledged')).toBeInTheDocument();
  expect(within(dialog).getByText('1 artifact')).toBeInTheDocument();
  expect(within(dialog).getByText('<b>服务器原始错误</b>')).toBe(rawError);
  expect(rawError.querySelector('b')).toBeNull();
  expect(within(dialog).getByText('<i>产物原名</i>').querySelector('i')).toBeNull();
  expect(within(dialog).getByText('<b>自定义类型</b>').querySelector('b')).toBeNull();
  expect(within(dialog).getByRole('button', { name: 'Close' })).toBeInTheDocument();
  await act(async () => { await i18n.changeLanguage('zh-CN'); });
  expect(within(dialog).getByText('错误')).toBeInTheDocument();
  expect(within(dialog).getByText('产物 (1)')).toBeInTheDocument();
  expect(within(dialog).getAllByText('失败')).toHaveLength(3);
});

// Catch stale module-load translations and inherited-object lookup as a known status.
it('resolves finite status metadata in the current language with safe raw unknown fallback', async () => {
  const known = [
    ['PENDING', '待处理', 'Pending', 'gray'], ['PACKAGING', '打包中', 'Packaging', 'blue'],
    ['DISPATCHED', '已派发', 'Dispatched', 'blue'], ['ACKED', '已确认', 'Acknowledged', 'blue'],
    ['RUNNING', '运行中', 'Running', 'blue'], ['SUCCEEDED', '成功', 'Succeeded', 'green'],
    ['FAILED', '失败', 'Failed', 'red'], ['TIMEOUT', '已超时', 'Timed out', 'amber'], ['CANCELED', '已取消', 'Canceled', 'gray'],
  ];
  for (const [locale, labelIndex] of [['zh-CN', 1], ['en-US', 2]] as const) {
    await i18n.changeLanguage(locale);
    for (const row of known) expect(statusMeta(row[0])).toEqual({ label: row[labelIndex], color: row[3] });
    for (const status of ['FUTURE_STATUS', 'constructor', '__proto__', 'toString', '<b>未知状态</b>']) {
      expect(statusMeta(status)).toEqual({ label: status, color: 'gray' });
    }
  }
});

it.each(['constructor', '__proto__', 'toString'])('keeps inherited code %s as raw fallback', status => {
  expect(statusMeta(status)).toEqual({ label: status, color: 'gray' });
});

describe('ExecutionListPage', () => {
  it('renders a dispatch row from the API', async () => {
    server.use(
      http.get('/api/dispatches', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null,
        data: { list: [ROW], total: 1, page: 1, pageSize: 50 },
      })),
      http.get('/api/agents', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null,
        data: [],
      })),
    );
    renderPage();
    expect(await screen.findByText('执行记录')).toBeInTheDocument();
    expect(await screen.findByText('前端开发')).toBeInTheDocument();
    expect(screen.getByText('成功')).toBeInTheDocument();
  });

  it('opens the detail drawer on row action click', async () => {
    server.use(
      http.get('/api/dispatches', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null,
        data: { list: [ROW], total: 1, page: 1, pageSize: 50 },
      })),
      http.get('/api/agents', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null,
        data: [],
      })),
      http.get('/api/dispatches/312', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null,
        data: { ...ROW, resultSummary: LONG_MARKDOWN, artifacts: [] },
      })),
    );
    renderPage();
    const detail = await screen.findByText('详情');
    fireEvent.click(detail);
    await waitFor(() =>
      expect(screen.getByText('执行详情 · #312')).toBeInTheDocument(),
    );
    expect(screen.getByText('结果摘要')).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: '执行结果' })).toBeInTheDocument();
  });

  it('sends time_range=7d when segment changed', async () => {
    let lastUrl = '';
    server.use(
      http.get('/api/dispatches', ({ request }) => {
        lastUrl = request.url;
        return HttpResponse.json({
          success: true, code: '0', message: '', traceId: null,
          data: { list: [], total: 0, page: 1, pageSize: 50 },
        });
      }),
      http.get('/api/agents', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null,
        data: [],
      })),
    );
    renderPage();
    await screen.findByText('执行记录');
    fireEvent.click(screen.getByText('近 7 天'));
    await waitFor(() => expect(lastUrl).toContain('time_range=7d'));
  });

  it('follows the mobile workitem link without opening the row detail', async () => {
    server.use(
      http.get('/api/dispatches', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null,
        data: { list: [ROW], total: 1, page: 1, pageSize: 10 },
      })),
      http.get('/api/agents', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null,
        data: [],
      })),
    );
    const { router, restore } = renderMobilePage('/workitems/312');
    try {
      const link = await screen.findByRole('link', { name: ROW.workitemTitle });
      expect(link).toHaveAttribute('href', '/workitems/312');
      const initialKey = router.state.location.key;
      fireEvent.click(link);
      await waitFor(() => expect(router.state.location.key).not.toBe(initialKey));
      expect(router.state.location.pathname).toBe('/workitems/312');
      expect(screen.getByText(ROW.workitemTitle)).toBeInTheDocument();
      expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    } finally {
      restore();
    }
  });

  it('opens the execution detail from the mobile details button', async () => {
    server.use(
      http.get('/api/dispatches', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null,
        data: { list: [ROW], total: 1, page: 1, pageSize: 10 },
      })),
      http.get('/api/agents', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null,
        data: [],
      })),
      http.get('/api/dispatches/312', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null,
        data: { ...ROW, resultSummary: LONG_MARKDOWN, artifacts: [] },
      })),
    );
    const { restore } = renderMobilePage();
    try {
      const details = await screen.findByRole('button', { name: /详\s*情/ });
      fireEvent.click(details);
      const dialog = await screen.findByRole('dialog');
      expect(await within(dialog).findByText('执行详情 · #312')).toBeInTheDocument();
    } finally {
      restore();
    }
  });
});
