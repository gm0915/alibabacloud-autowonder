import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { act, render, screen, fireEvent, waitFor, within } from '@testing-library/react';
import { i18n } from '@/shared/i18n';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { useAuthStore } from '@/shared/auth/store';
import { DispatchRequests } from './DispatchRequests';
import type { Artifact } from '@/shared/types/workitem';

const makeArtifact = (overrides: Partial<Artifact> & { id: number; name: string }): Artifact => ({
  workitemId: 1, dispatchId: 10, type: 'DELIVERABLE', size: 100, gmtCreate: '2026-12-14T10:00:00Z', ...overrides,
});

const unmatchedEvidenceSection = (): HTMLElement => {
  const row = screen.getByText('未匹配证据').closest('.ctx-row');
  const section = row?.querySelector('.ctx-v');
  if (!section) throw new Error('unmatched evidence section missing');
  return section as HTMLElement;
};

beforeEach(() => {
  useAuthStore.getState().clear();
  useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'O', description: '' }, 'READ_WRITE');
});

afterEach(async () => { vi.unstubAllGlobals(); await act(async () => { await i18n.changeLanguage('zh-CN'); }); });

it('translates declared fallback labels and history headings while retaining raw names and answers', async () => {
  server.use(http.get('/api/workitems/1/dispatch-requests', () => HttpResponse.json({ success: true, data: [
    { id: '1', kind: 'APPROVAL', status: 'PENDING', canReply: true, body: {
      stepName: '当前任务', stepNameKind: 'CURRENT_TASK', approvers: [
        { userId: 9, name: '用户 9', nameKind: 'USER_ID' },
        { userId: 10, name: '用户 10' }, { userId: 11, name: '用户 11', nameKind: 'unknown' },
      ],
    } },
    { id: '2', kind: 'APPROVAL', status: 'PENDING', canReply: false, body: { stepName: '当前任务' } },
    { id: '3', kind: 'INPUT', status: 'RESOLVED', canReply: false, body: {
      stepName: '原始步骤', message: '需要你的确认', schema: { 'x-autowonder-message-kind': 'CONFIRMATION_REQUIRED' },
    }, answer: { action: 'accept', content: { answer: '用户原文 {0}' } } },
  ] })));
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const view = render(<QueryClientProvider client={queryClient}><DispatchRequests workitemId="1" /></QueryClientProvider>);
  await screen.findByText('审批人：用户 9、用户 10、用户 11。任意一位批准即可继续。');
  await act(async () => { await i18n.changeLanguage('en-US'); });
  expect(screen.getByText('Current task · Awaiting human approval')).toBeInTheDocument();
  expect(screen.getByText('当前任务 · Awaiting human approval')).toBeInTheDocument();
  expect(screen.getByText('Approvers: User 9, 用户 10, 用户 11. Approval from any one of them allows execution to continue.')).toBeInTheDocument();
  expect(screen.getByText('Execution questions and human approval history')).toBeInTheDocument();
  expect(await screen.findByText('原始步骤 · Your confirmation is needed')).toBeInTheDocument();
  expect(screen.getByText(/用户原文 \{0\}/)).toBeInTheDocument();
  view.unmount(); queryClient.clear();
});

it('shows the full step name and disables approval controls for other readers', async () => {
  server.use(http.get('/api/workitems/1/dispatch-requests', () => HttpResponse.json({ success: true, data: [{
    id: '8', kind: 'APPROVAL', status: 'PENDING', canReply: false,
    body: { stepName: '编写验收摘要并等待批准', message: '步骤 10109', approvers: [{ userId: 9, name: '审批人甲' }] },
  }] })));
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const view = render(<QueryClientProvider client={queryClient}><DispatchRequests workitemId="1" /></QueryClientProvider>);
  expect(await screen.findByText('编写验收摘要并等待批准 · 等待人工审批')).toBeInTheDocument();
  expect(screen.queryByText('步骤 10109')).not.toBeInTheDocument();
  expect(screen.getByText(/审批人甲/)).toBeInTheDocument();
  expect(screen.getByRole('button', { name: '批准继续' })).toBeDisabled();
  expect(screen.getByRole('button', { name: '要求修改' })).toBeDisabled();
  expect(screen.getByLabelText('确认意见')).toBeDisabled();
  view.unmount(); queryClient.clear();
});

it('separates the delivery artifact fold from the approval note input', async () => {
  server.use(http.get('/api/workitems/1/dispatch-requests', () => HttpResponse.json({ success: true, data: [{
    id: '60', dispatchId: 10, kind: 'APPROVAL', status: 'PENDING', canReply: true, body: { stepName: '间隔步骤' },
  }] })));
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const view = render(<QueryClientProvider client={queryClient}><DispatchRequests workitemId="1" /></QueryClientProvider>);
  const note = await screen.findByLabelText('确认意见');
  expect(note).toHaveClass('approval-note');
  expect(note.previousElementSibling).toHaveClass('artifact-fold');
  view.unmount(); queryClient.clear();
});

it('requires feedback for revision but allows approval without a note', async () => {
  const answers: unknown[] = [];
  server.use(
    http.get('/api/workitems/1/dispatch-requests', () => HttpResponse.json({ success: true, data: [{
      id: '8', kind: 'APPROVAL', status: 'PENDING', canReply: true, body: { stepName: '验收摘要' },
    }] })),
    http.post('/api/workitems/1/dispatch-requests/8/reply', async ({ request }) => {
      answers.push(await request.json()); return HttpResponse.json({ success: true, data: {} });
    }),
  );
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const view = render(<QueryClientProvider client={queryClient}><DispatchRequests workitemId="1" /></QueryClientProvider>);
  fireEvent.click(await screen.findByRole('button', { name: '要求修改' }));
  expect(await screen.findByText('要求修改时必须填写修改意见')).toBeInTheDocument();
  expect(answers).toEqual([]);
  await act(async () => { await i18n.changeLanguage('en-US'); });
  expect(screen.getByText('验收摘要 · Awaiting human approval')).toBeInTheDocument();
  expect(screen.getByText('Enter a note when requesting changes')).toBeInTheDocument();
  await act(async () => { await i18n.changeLanguage('zh-CN'); });
  fireEvent.click(screen.getByRole('button', { name: '批准继续' }));
  await waitFor(() => expect(answers).toContainEqual({ action: 'approve', content: { note: '' } }));
  await waitFor(() => expect(screen.getByRole('button', { name: '要求修改' })).not.toBeDisabled());
  fireEvent.change(screen.getByLabelText('确认意见'), { target: { value: '  补充测试结果  ' } });
  await act(async () => { await i18n.changeLanguage('en-US'); });
  expect(screen.getByLabelText('Approval note')).toHaveValue('  补充测试结果  ');
  await act(async () => { await i18n.changeLanguage('zh-CN'); });
  fireEvent.click(screen.getByRole('button', { name: '要求修改' }));
  await waitFor(() => expect(answers).toContainEqual({ action: 'reject', content: { note: '补充测试结果' } }));
  view.unmount(); queryClient.clear();
});

it('renders standard multiple choices and submits choices together with a custom answer', async () => {
  let answer: unknown;
  server.use(
    http.get('/api/workitems/1/dispatch-requests', () => HttpResponse.json({ success: true, data: [{
      id: '9', kind: 'INPUT', status: 'PENDING', canReply: true, body: { stepName: '选择验证范围', message: '选择地域', schema: {
        type: 'object', properties: { regions: { type: 'array', items: { type: 'string', enum: ['上海', '北京'] } } }, required: ['regions'],
      } },
    }] })),
    http.post('/api/workitems/1/dispatch-requests/9/reply', async ({ request }) => {
      answer = await request.json(); return HttpResponse.json({ success: true, data: {} });
    }),
  );
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const view = render(<QueryClientProvider client={queryClient}><DispatchRequests workitemId="1" /></QueryClientProvider>);
  fireEvent.click(await screen.findByRole('checkbox', { name: '上海' }));
  fireEvent.click(screen.getByRole('checkbox', { name: '有其他想法' }));
  fireEvent.change(screen.getByTestId('elicitation-other-input-regions'), { target: { value: '深圳' } });
  fireEvent.click(screen.getByTestId('elicitation-submit-9'));
  await waitFor(() => expect(answer).toEqual({ action: 'accept', content: { regions: ['上海', '深圳'] } }));
  view.unmount(); queryClient.clear();
});

it('keeps approval distinct from live choices and submits custom answers', async () => {
  const answers: unknown[] = [];
  server.use(
    http.get('/api/workitems/1/dispatch-requests', () => HttpResponse.json({ success: true, code: '0', data: [
      { id: '1', dispatchId: '10', kind: 'INPUT', status: 'PENDING', canReply: true, body: { message: '选环境', schema: {
        type: 'object', properties: { target: { type: 'string', enum: ['dev', 'test'] } }, required: ['target'],
      } } },
      { id: '2', dispatchId: '10', kind: 'APPROVAL', status: 'PENDING', canReply: true, body: { message: '检查实现', context: { fingerprint: 'version-1' } } },
    ] })),
    http.post('/api/workitems/1/dispatch-requests/:id/reply', async ({ request, params }) => {
      answers.push({ id: params.id, ...await request.json() as object });
      return HttpResponse.json({ success: true, code: '0', data: {} });
    }),
  );
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const invalidate = vi.spyOn(queryClient, 'invalidateQueries');
  const view = render(<QueryClientProvider client={queryClient}><DispatchRequests workitemId="1" /></QueryClientProvider>);
  await screen.findByText('选环境');
  await waitFor(() => expect(invalidate).toHaveBeenCalledWith({ queryKey: ['workitem', '1'] }));
  expect(invalidate).toHaveBeenCalledWith({ queryKey: ['workitems'] });
  expect(screen.getByText('dev')).toBeInTheDocument();
  expect(screen.queryByTestId('elicitation-skip-2')).toBeNull();
  // 工单 56330：收起/展开只由澄清面板开启，派发请求确认这处复用不出现收起入口。
  expect(screen.queryByTestId('elicitation-toggle-1')).toBeNull();
  expect(screen.queryByTestId('elicitation-collapsed-1')).toBeNull();
  fireEvent.click(screen.getByTestId('elicitation-option-target-other'));
  fireEvent.change(screen.getByTestId('elicitation-other-input-target'), { target: { value: 'staging' } });
  fireEvent.click(screen.getByTestId('elicitation-submit-1'));
  await waitFor(() => expect(answers).toContainEqual({ id: '1', action: 'accept', content: { target: 'staging' } }));
  await waitFor(() => expect(screen.getByRole('button', { name: '批准继续' })).not.toHaveClass('ant-btn-loading'));
  fireEvent.change(screen.getByLabelText('确认意见'), { target: { value: 'checked' } });
  fireEvent.click(screen.getByRole('button', { name: '批准继续' }));
  await waitFor(() => expect(answers).toContainEqual({ id: '2', action: 'approve', content: { note: 'checked' } }));
  view.unmount(); queryClient.clear();
});

const historyTitle = '执行问答与人工审批历史';

it.each([{ data: [] }, { data: [{ id: '1', kind: 'INPUT', status: 'PENDING', body: { message: '选环境' } }] }])('only renders sections that have records: %j', async ({ data }) => {
  server.use(http.get('/api/workitems/1/dispatch-requests', () => HttpResponse.json({ success: true, data })));
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const view = render(<QueryClientProvider client={queryClient}><DispatchRequests workitemId="1" /></QueryClientProvider>);
  await waitFor(() => expect(queryClient.getQueryData(['dispatch-requests', '1'])).toEqual(data));
  expect(Boolean(screen.queryByText(historyTitle))).toBe(data.length > 0);
  view.unmount(); queryClient.clear();
});

it('keeps approval controls inside the human history alongside structured answers', async () => {
  const data = [
    { id: '4', kind: 'APPROVAL', status: 'PENDING', canReply: true, body: { stepName: '审批步骤', stepAttempt: 3, context: { evidenceRefs: ['report.md'], fingerprint: 'version-3' } } },
    { id: '3', kind: 'APPROVAL', status: 'RESOLVED', actorId: '10000', actorName: '审批人甲', answeredAt: new Date(2026, 9, 12, 14, 4, 47).getTime(), body: { stepName: '审批步骤', stepAttempt: 2 }, answer: { action: 'reject', content: { note: '补充验收证据' } } },
    { id: '2', kind: 'INPUT', status: 'RESOLVED', actorId: '9', answeredAt: new Date(2026, 9, 12, 13, 3, 21).toISOString(), body: { stepName: '选择范围', message: '需要选哪些地域？', schema: { type: 'object', properties: { regions: { type: 'array', title: '地域' }, confirm: { type: 'boolean', title: '已确认' } } } }, answer: { action: 'accept', content: { regions: ['上海', '北京'], confirm: false } } },
  ];
  server.use(http.get('/api/workitems/1/dispatch-requests', () => HttpResponse.json({ success: true, data })));
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const view = render(<QueryClientProvider client={queryClient}><DispatchRequests workitemId="1" /></QueryClientProvider>);
  const human = await screen.findByRole('region', { name: historyTitle });
  expect(within(human).getByLabelText('确认意见')).toBeVisible();
  expect(within(human).getByRole('button', { name: '批准继续' })).toBeVisible();
  expect(within(human).getByText('审批人：审批人甲')).toBeVisible();
  expect(within(screen.getByTestId('dispatch-request-3')).getByText('审批时间：2026年10月12日 14:04:47')).toBeVisible();
  expect(within(screen.getByTestId('dispatch-request-2')).getByText('回答时间：2026年10月12日 13:03:21')).toBeVisible();
  expect(within(screen.getByTestId('dispatch-request-4')).queryByText(/审批时间/)).not.toBeInTheDocument();
  expect(within(human).getByText('补充验收证据')).toBeVisible();
  expect(within(human).getByText('地域')).toBeVisible();
  expect(within(human).getByText('上海')).toBeVisible();
  expect(within(human).getByText('否')).toBeVisible();
  expect(within(human).getByText('回答人：未知用户')).toBeVisible();
  expect(human.querySelector('pre')).toBeNull();
  expect(within(human).getAllByTestId(/^dispatch-request-/).map(card => card.dataset.testid)).toEqual(['dispatch-request-4', 'dispatch-request-3', 'dispatch-request-2']);
  await act(async () => { await i18n.changeLanguage('en-US'); });
  expect(screen.getByText('Approver: 审批人甲')).toBeVisible();
  expect(screen.getByText('Answered by Unknown user')).toBeVisible();
  expect(screen.getByText('Approval time: Oct 12, 2026, 2:04:47 PM')).toBeVisible();
  expect(screen.getByText('Answered at: Oct 12, 2026, 1:03:21 PM')).toBeVisible();
  expect(screen.getByText('补充验收证据')).toBeVisible();
  expect(screen.getByText('No')).toBeVisible();
  view.unmount(); queryClient.clear();
});

it('sizes the scroll viewport to the first two complete cards', async () => {
  const data = [3, 2, 1].map(id => ({ id: String(id), kind: 'APPROVAL', status: 'RESOLVED', body: { stepName: '审批步骤' }, answer: { action: 'approve', content: { note: `轮次 ${id}` } } }));
  server.use(http.get('/api/workitems/1/dispatch-requests', () => HttpResponse.json({ success: true, data })));
  const bounds = vi.spyOn(Element.prototype, 'getBoundingClientRect').mockImplementation(function (this: Element) {
    return { height: (this as HTMLElement).dataset.testid === 'dispatch-request-3' ? 180 : 220 } as DOMRect;
  });
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const view = render(<QueryClientProvider client={queryClient}><DispatchRequests workitemId="1" /></QueryClientProvider>);
  fireEvent.click(await screen.findByText(historyTitle));
  const region = screen.getByRole('region', { name: historyTitle });
  // 隐式 auto 列会被不换行的向导标题撑宽，把「下一题/提交」挤出可视区；真实几何由
  // e2e-tests/scenarios/cases/dispatch-requests-viewport-frontend-panel 在浏览器里验收。
  await waitFor(() => expect(region).toHaveStyle({ display: 'grid', gridTemplateColumns: 'minmax(0, 1fr)', maxHeight: '418px', overflowY: 'auto' }));
  expect(region.style.gap).toBe('0');
  expect(region).toHaveClass('aw-cl-embedded');
  expect((document.querySelector('.ant-collapse') as HTMLElement).style.marginBottom).toBe('');
  expect(within(region).getAllByTestId(/^dispatch-request-/)).toHaveLength(3);
  view.unmount(); queryClient.clear(); bounds.mockRestore();
});

it('renders history requests as card-less items with headings and keeps approval scope', async () => {
  const data = [
    { id: '70', dispatchId: 10, kind: 'APPROVAL', status: 'PENDING', canReply: true, body: { stepName: '需求方案生成', stepAttempt: 1, context: { fingerprint: 'version-70' } } },
    { id: '71', dispatchId: 10, kind: 'APPROVAL', status: 'RESOLVED', actorId: '10000', actorName: '审批人甲', body: { stepName: '需求澄清', stepAttempt: 1 }, answer: { action: 'approve', content: { note: '同意进入下一步' } } },
    { id: '72', dispatchId: 10, kind: 'INPUT', status: 'PENDING', canReply: true, body: { stepName: '环境确认', stepAttempt: 1, message: '请确认环境', schema: {
      type: 'object', properties: { target: { type: 'string', enum: ['dev', 'test'] } }, required: ['target'],
    } } },
    { id: '73', dispatchId: 10, kind: 'INPUT', status: 'RESOLVED', canReply: false, body: { stepName: '范围确认', stepAttempt: 1, message: '确认范围', schema: {
      type: 'object', properties: { scope: { type: 'string', title: '范围' } },
    } }, answer: { action: 'accept', content: { scope: '仅前端' } } },
  ];
  server.use(http.get('/api/workitems/1/dispatch-requests', () => HttpResponse.json({ success: true, data })));
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const view = render(<QueryClientProvider client={queryClient}><DispatchRequests workitemId="1" /></QueryClientProvider>);
  const history = await screen.findByRole('region', { name: historyTitle });
  expect(history.querySelectorAll('.ant-card')).toHaveLength(0);
  expect(history.querySelectorAll('.ant-card-body')).toHaveLength(0);
  const approval = screen.getByTestId('dispatch-request-70');
  expect(approval.tagName).toBe('ARTICLE');
  expect(approval).toHaveClass('dispatch-request-item', 'approval-card');
  expect(within(approval).getByRole('heading', { level: 3, name: '需求方案生成 · 等待人工审批' })).toHaveClass('dispatch-request-head');
  expect(within(approval).getByLabelText('确认意见')).toBeVisible();
  expect(within(approval).getByRole('button', { name: '批准继续' })).toBeVisible();
  const resolvedApproval = screen.getByTestId('dispatch-request-71');
  expect(resolvedApproval).toHaveClass('dispatch-request-item', 'approval-card');
  expect(within(resolvedApproval).getByRole('heading', { level: 3, name: '需求澄清 · 人工审批' })).toHaveClass('dispatch-request-head');
  expect(within(resolvedApproval).getByText('同意进入下一步')).toBeVisible();
  const pendingInput = screen.getByTestId('dispatch-request-72');
  expect(pendingInput).toHaveClass('dispatch-request-item');
  expect(pendingInput).not.toHaveClass('approval-card');
  expect(within(pendingInput).getByText('dev')).toBeVisible();
  expect(within(pendingInput).getByTestId('elicitation-submit-72')).toBeVisible();
  const resolvedInput = screen.getByTestId('dispatch-request-73');
  expect(resolvedInput).toHaveClass('dispatch-request-item');
  expect(resolvedInput).not.toHaveClass('approval-card');
  expect(within(resolvedInput).getByText('仅前端')).toBeVisible();
  expect(Array.from(history.children).map(item => item.getAttribute('data-testid'))).toEqual([
    'dispatch-request-70', 'dispatch-request-71', 'dispatch-request-72', 'dispatch-request-73',
  ]);
  view.unmount(); queryClient.clear();
});

it('opens approval evidence from its own execution in the authenticated preview and retains the version', async () => {
  const artifact: Artifact = { id: 7, workitemId: 1, dispatchId: 10, name: 'artifacts/output/approval-summary.md', type: 'DELIVERABLE', size: 100, gmtCreate: '2026-10-12T05:35:00Z' };
  const requests = [{ id: '8', dispatchId: 10, kind: 'APPROVAL', status: 'PENDING', canReply: false,
    body: { stepName: '审批步骤', context: { fingerprint: 'version-1', evidenceRefs: ['output/approval-summary.md', 'missing.md'] } } }];
  server.use(
    http.get('/api/workitems/1/dispatch-requests', () => HttpResponse.json({ success: true, data: requests })),
    http.get('/api/artifacts/7/download', () => HttpResponse.json({ success: true, data: 'https://oss.example/approval-summary.md' })),
  );
  useAuthStore.getState().setTokens('preview-token', 'refresh-token');
  vi.stubGlobal('fetch', vi.fn(async () => new Response('# 本次审批摘要\n版本一原文 {0}', { status: 200 })));
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const view = render(<QueryClientProvider client={queryClient}><DispatchRequests workitemId="1" artifacts={[artifact, { ...artifact, id: 99, dispatchId: 11 }]} /></QueryClientProvider>);
  expect(await screen.findByText('本次交付产物')).toBeVisible();
  expect(screen.getByText('1 个文件')).toBeVisible();
  expect(document.querySelector('.artifact-fold')).toHaveAttribute('open');
  expect(screen.getByText('version-1')).toBeVisible();
  const nameButton = screen.getByRole('button', { name: '打开产物 artifacts/output/approval-summary.md' });
  expect(nameButton.closest('.delivery-artifact-row')).toHaveAttribute('title', 'artifacts/output/approval-summary.md');
  expect(screen.getByText('证据').closest('.delivery-artifact-row')).toContainElement(nameButton);
  expect(document.querySelectorAll('.step-artifacts-list .delivery-artifact-row')).toHaveLength(1);
  const missing = screen.getByText('missing.md');
  expect(missing.closest('button, a')).toBeNull();
  expect(missing).toHaveClass('delivery-artifact-name', 'is-static');
  expect(screen.getByText('平台未登记')).toBeVisible();
  expect(screen.getByText('平台未登记该文件，无法预览或下载')).toBeVisible();
  expect(screen.getByRole('button', { name: '预览产物 missing.md' })).toBeDisabled();
  expect(screen.getByRole('button', { name: '下载产物 missing.md' })).toBeDisabled();
  expect(screen.getByRole('button', { name: '下载产物 artifacts/output/approval-summary.md' })).not.toBeDisabled();
  fireEvent.click(nameButton);
  await waitFor(() => expect(screen.getByRole('heading', { name: '本次审批摘要' })).toBeVisible());
  expect(screen.getByText('版本一原文 {0}')).toBeVisible();
  const [url, init] = vi.mocked(fetch).mock.calls[0];
  expect(url).toBe('/api/artifacts/7/preview');
  expect((init?.headers as Headers).get('Authorization')).toBe('Bearer preview-token');
  expect(await screen.findByRole('link', { name: /下载/ })).toHaveAttribute('href', 'https://oss.example/approval-summary.md');
  expect(screen.getByRole('button', { name: '批准继续' })).toBeDisabled();
  await act(async () => { await i18n.changeLanguage('en-US'); });
  expect(screen.getByText('Delivery artifacts')).toBeInTheDocument();
  expect(screen.getByText('1 file')).toBeInTheDocument();
  expect(screen.getByText('Artifact version')).toBeInTheDocument();
  expect(screen.getByText('version-1')).toBeInTheDocument();
  expect(screen.getByText('版本一原文 {0}')).toBeVisible();
  view.unmount(); queryClient.clear();
});

it('does not link missing, ambiguous or unsafe evidence to unrelated artifacts', async () => {
  const artifact: Artifact = { id: 7, workitemId: 1, dispatchId: 10, name: 'output/a/report.md', type: 'DELIVERABLE', size: 100, gmtCreate: '2026-10-12T05:35:00Z' };
  server.use(http.get('/api/workitems/1/dispatch-requests', () => HttpResponse.json({ success: true, data: [{
    id: '8', dispatchId: '10', kind: 'APPROVAL', status: 'PENDING', canReply: true,
    body: { context: { fingerprint: 'version-1', evidenceRefs: ['report.md', 'other-run.md', 'javascript:alert(1)'] } },
  }] })));
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const view = render(<QueryClientProvider client={queryClient}><DispatchRequests workitemId="1" artifacts={[
    artifact, { ...artifact, id: 8, name: 'output/b/report.md' }, { ...artifact, id: 9, dispatchId: 11, name: 'other-run.md' },
  ]} /></QueryClientProvider>);
  expect(await screen.findByText('未匹配证据')).toBeVisible();
  const unmatchedSection = unmatchedEvidenceSection();
  for (const name of ['report.md', 'other-run.md', 'javascript:alert(1)']) {
    const item = within(unmatchedSection).getByText(name);
    expect(item).toBeVisible();
    expect(item.closest('button, a')).toBeNull();
    expect(item).toHaveClass('delivery-artifact-name', 'is-static');
  }
  const mainRows = Array.from(document.querySelectorAll('.step-artifacts-list .delivery-artifact-row'));
  expect(mainRows).toHaveLength(2);
  expect(mainRows.map(row => row.getAttribute('title'))).toEqual(['output/a/report.md', 'output/b/report.md']);
  expect(mainRows.every(row => !row.querySelector('.artifact-evidence-tag'))).toBe(true);
  expect(within(unmatchedSection).getByRole('button', { name: '预览产物 report.md' })).toBeDisabled();
  expect(within(unmatchedSection).getByRole('button', { name: '下载产物 other-run.md' })).toBeDisabled();
  view.unmount(); queryClient.clear();
});

it('lists this dispatch review artifacts without evidenceRefs in reading order and supports preview and download', async () => {
  const artifacts: Artifact[] = [
    makeArtifact({ id: 1, name: 'artifacts/output/other/notes.txt', type: 'CUSTOM', size: 10 }),
    makeArtifact({ id: 2, name: 'artifacts/output/learning/retro.md', type: 'LEARNING', size: 2048 }),
    makeArtifact({ id: 3, name: 'artifacts/output/evidence/report.md', type: 'EVIDENCE', size: 1024 }),
    makeArtifact({ id: 4, name: 'artifacts/output/handoff/summary.md', type: 'HANDOFF', size: 300 }),
    makeArtifact({ id: 5, name: 'artifacts/output/patch/fix.diff', type: 'PATCH', size: 512 }),
    makeArtifact({ id: 6, name: 'artifacts/output/deliverables/a.md', type: 'DELIVERABLE', size: 4096 }),
    makeArtifact({ id: 7, name: 'artifacts/output/deliverables/summary.md', type: 'DELIVERABLE', size: 2048 }),
    makeArtifact({ id: 8, name: 'artifacts/output/runtime/trace.jsonl', type: 'RUNTIME' }),
    makeArtifact({ id: 9, name: 'observability/events.jsonl', type: 'TELEMETRY' }),
    makeArtifact({ id: 10, name: 'artifacts/output/deliverables/runtime-source-revision.json', type: 'DELIVERABLE' }),
    makeArtifact({ id: 11, name: 'artifacts/output/handoff/metadata.json', type: 'HANDOFF' }),
    makeArtifact({ id: 12, dispatchId: 11, name: 'artifacts/output/deliverables/history.md' }),
    makeArtifact({ id: 13, dispatchId: null, name: 'artifacts/output/deliverables/unassigned.md' }),
  ];
  const requests = [{ id: '30', dispatchId: 10, kind: 'APPROVAL', status: 'PENDING', canReply: true,
    body: { stepName: '需求方案生成', context: { fingerprint: 'a'.repeat(64) } } }];
  server.use(
    http.get('/api/workitems/1/dispatch-requests', () => HttpResponse.json({ success: true, data: requests })),
    http.get('/api/artifacts/7/download', () => HttpResponse.json({ success: true, data: 'https://oss.example/summary.md' })),
  );
  useAuthStore.getState().setTokens('preview-token', 'refresh-token');
  vi.stubGlobal('fetch', vi.fn(async () => new Response('# 需求方案摘要', { status: 200 })));
  const anchorClickSpy = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const view = render(<QueryClientProvider client={queryClient}><DispatchRequests workitemId="1" artifacts={artifacts} /></QueryClientProvider>);
  expect(await screen.findByText('本次交付产物')).toBeVisible();
  expect(screen.getByText('7 个文件')).toBeVisible();
  expect(screen.getByText('a'.repeat(64))).toBeVisible();
  expect(screen.queryByText('未匹配证据')).not.toBeInTheDocument();
  const rows = Array.from(document.querySelectorAll('.step-artifacts-list .delivery-artifact-row'));
  expect(rows.map(row => row.getAttribute('title'))).toEqual([
    'artifacts/output/deliverables/summary.md',
    'artifacts/output/deliverables/a.md',
    'artifacts/output/patch/fix.diff',
    'artifacts/output/handoff/summary.md',
    'artifacts/output/evidence/report.md',
    'artifacts/output/learning/retro.md',
    'artifacts/output/other/notes.txt',
  ]);
  for (const hidden of ['trace.jsonl', 'events.jsonl', 'runtime-source-revision.json', 'metadata.json', 'history.md', 'unassigned.md']) {
    expect(screen.queryByText(hidden)).not.toBeInTheDocument();
  }
  fireEvent.click(screen.getByRole('button', { name: '预览产物 artifacts/output/deliverables/summary.md' }));
  await waitFor(() => expect(screen.getByRole('heading', { name: '需求方案摘要' })).toBeVisible());
  expect(vi.mocked(fetch).mock.calls[0][0]).toBe('/api/artifacts/7/preview');
  fireEvent.click(screen.getByRole('button', { name: '下载产物 artifacts/output/deliverables/summary.md' }));
  await waitFor(() => expect(anchorClickSpy).toHaveBeenCalled());
  await act(async () => { await i18n.changeLanguage('en-US'); });
  expect(screen.getByText('Delivery artifacts')).toBeInTheDocument();
  expect(screen.getByText('7 files')).toBeInTheDocument();
  anchorClickSpy.mockRestore();
  view.unmount(); queryClient.clear();
});

it('marks matched main artifacts as evidence and lists only unmatched evidence at the fold bottom', async () => {
  const artifacts: Artifact[] = [
    makeArtifact({ id: 21, dispatchId: 10, name: 'artifacts/output/deliverables/需求方案.md', type: 'DELIVERABLE', size: 20 * 1024 }),
    makeArtifact({ id: 22, dispatchId: 10, name: 'artifacts/output/evidence/兼容性检查.log', type: 'RUNTIME', size: 12 * 1024 }),
    makeArtifact({ id: 23, dispatchId: 11, name: 'artifacts/output/deliverables/历史轮次.md', type: 'DELIVERABLE', size: 1024 }),
  ];
  const requests = [{ id: '40', dispatchId: 10, kind: 'APPROVAL', status: 'PENDING', canReply: true,
    body: { stepName: '方案设计', context: { fingerprint: 'fingerprint-40', evidenceRefs: [
      'deliverables/需求方案.md',
      'artifacts/output/evidence/兼容性检查.log',
      'artifacts/output/evidence/兼容性检查.log',
      'evidence/未登记报告.pdf',
      'evidence/未登记报告.pdf',
      '',
      { note: '复杂证据' },
      123,
      true,
    ] } } }];
  server.use(
    http.get('/api/workitems/1/dispatch-requests', () => HttpResponse.json({ success: true, data: requests })),
    http.get('/api/artifacts/21/download', () => HttpResponse.json({ success: true, data: 'https://oss.example/需求方案.md' })),
    http.get('/api/artifacts/22/download', () => HttpResponse.json({ success: true, data: 'https://oss.example/compat.log' })),
  );
  useAuthStore.getState().setTokens('preview-token', 'refresh-token');
  vi.stubGlobal('fetch', vi.fn(async () => new Response('log line', { status: 200 })));
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const view = render(<QueryClientProvider client={queryClient}><DispatchRequests workitemId="1" artifacts={artifacts} /></QueryClientProvider>);
  expect(await screen.findByText('本次交付产物')).toBeVisible();
  expect(screen.getByText('1 个文件')).toBeVisible();
  const mainRow = screen.getByRole('button', { name: '打开产物 artifacts/output/deliverables/需求方案.md' }).closest('.delivery-artifact-row') as HTMLElement;
  expect(within(mainRow).getByText('证据')).toBeVisible();
  const unmatched = unmatchedEvidenceSection();
  expect(within(unmatched).queryByText('需求方案.md')).not.toBeInTheDocument();
  expect(within(unmatched).queryByText('历史轮次.md')).not.toBeInTheDocument();
  const runtimeRow = within(unmatched).getByRole('button', { name: '打开产物 artifacts/output/evidence/兼容性检查.log' }).closest('.delivery-artifact-row') as HTMLElement;
  expect(runtimeRow).toHaveTextContent('执行记录');
  expect(runtimeRow).toHaveTextContent('12.0 KB');
  expect(within(runtimeRow).queryByText('证据')).not.toBeInTheDocument();
  const unregistered = within(unmatched).getByText('未登记报告.pdf');
  expect(unregistered.closest('button, a')).toBeNull();
  expect(unregistered).toHaveClass('delivery-artifact-name', 'is-static');
  expect(within(unmatched).getByText('平台未登记')).toBeVisible();
  expect(within(unmatched).getByText('平台未登记该文件，无法预览或下载')).toBeVisible();
  expect(within(unmatched).getByRole('button', { name: '预览产物 evidence/未登记报告.pdf' })).toBeDisabled();
  expect(within(unmatched).getByRole('button', { name: '下载产物 evidence/未登记报告.pdf' })).toBeDisabled();
  expect(within(unmatched).getByText('{"note":"复杂证据"}')).toBeVisible();
  expect(within(unmatched).getByText('123')).toBeVisible();
  expect(within(unmatched).getByText('是')).toBeVisible();
  fireEvent.click(within(mainRow).getByRole('button', { name: '预览产物 artifacts/output/deliverables/需求方案.md' }));
  await waitFor(() => expect(vi.mocked(fetch)).toHaveBeenCalled());
  expect(vi.mocked(fetch).mock.calls[0][0]).toBe('/api/artifacts/21/preview');
  expect(screen.getByRole('dialog')).toBeInTheDocument();
  fireEvent.click(within(runtimeRow).getByRole('button', { name: '预览产物 artifacts/output/evidence/兼容性检查.log' }));
  await waitFor(() => expect(screen.getByRole('dialog')).toHaveTextContent('兼容性检查.log'));
  expect(vi.mocked(fetch).mock.calls[1][0]).toBe('/api/artifacts/22/preview');
  fireEvent.click(document.querySelector('.ant-modal-close') as HTMLElement);
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  view.unmount(); queryClient.clear();
});

it('shows the empty state for dispatch artifacts while keeping approval actions usable', async () => {
  const artifacts = [makeArtifact({ id: 31, dispatchId: 10, name: 'artifacts/output/runtime/trace.jsonl', type: 'RUNTIME', size: 1024 })];
  const requests = [{ id: '41', dispatchId: 10, kind: 'APPROVAL', status: 'PENDING', canReply: true,
    body: { stepName: '方案设计', context: { fingerprint: 'version-41', evidenceRefs: 'runtime/trace.jsonl' } } }];
  server.use(http.get('/api/workitems/1/dispatch-requests', () => HttpResponse.json({ success: true, data: requests })));
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const view = render(<QueryClientProvider client={queryClient}><DispatchRequests workitemId="1" artifacts={artifacts} /></QueryClientProvider>);
  expect(await screen.findByText('本次交付未上传产物')).toBeVisible();
  expect(screen.getByText('0 个文件')).toBeVisible();
  expect(screen.getByRole('button', { name: '批准继续' })).not.toBeDisabled();
  expect(screen.getByRole('button', { name: '要求修改' })).not.toBeDisabled();
  const unmatched = unmatchedEvidenceSection();
  expect(within(unmatched).getByRole('button', { name: '打开产物 artifacts/output/runtime/trace.jsonl' })).toBeVisible();
  await act(async () => { await i18n.changeLanguage('en-US'); });
  expect(screen.getByText('0 files')).toBeInTheDocument();
  expect(screen.getByText('No artifacts uploaded for this delivery')).toBeInTheDocument();
  expect(screen.getByText('Unmatched evidence')).toBeInTheDocument();
  view.unmount(); queryClient.clear();
});

it('scrolls the artifact list beyond five rows and keeps the resolved approval fold read-only', async () => {
  const artifacts: Artifact[] = Array.from({ length: 6 }, (_, index) => makeArtifact({
    id: 50 + index, dispatchId: 10,
    name: `artifacts/output/deliverables/2026-12-14-需求方案-含技术方案与接口清单-评审意见汇总-第${index + 1}轮修订.md`,
    type: 'DELIVERABLE', size: 1024,
  }));
  const longName = artifacts[0].name;
  const requests = [
    { id: '50', dispatchId: 10, kind: 'APPROVAL', status: 'RESOLVED', canReply: false, actorId: '10000', actorName: '审批人甲',
      answeredAt: new Date(2026, 11, 14, 10, 42).getTime(),
      body: { stepName: '方案设计', stepAttempt: 1, context: { fingerprint: 'version-50' } }, answer: { action: 'approve', content: { note: '同意进入下一步' } } },
    { id: '51', dispatchId: 10, kind: 'INPUT', status: 'RESOLVED', canReply: false,
      body: { stepName: '澄清', message: '确认范围', schema: { type: 'object', properties: { scope: { type: 'string', title: '范围' } } } },
      answer: { action: 'accept', content: { scope: '仅前端' } } },
  ];
  server.use(http.get('/api/workitems/1/dispatch-requests', () => HttpResponse.json({ success: true, data: requests })));
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const view = render(<QueryClientProvider client={queryClient}><DispatchRequests workitemId="1" artifacts={artifacts} /></QueryClientProvider>);
  fireEvent.click(await screen.findByText(historyTitle));
  expect(await screen.findByText('6 个文件')).toBeVisible();
  const resolvedCard = screen.getByTestId('dispatch-request-50');
  expect(within(resolvedCard).getByText('同意进入下一步')).toBeVisible();
  expect(within(resolvedCard).getByText('本次交付产物')).toBeVisible();
  expect(document.querySelector('.step-artifacts-list.is-scroll')).not.toBeNull();
  const nameButton = within(resolvedCard).getByRole('button', { name: `打开产物 ${longName}` });
  expect(nameButton).toHaveTextContent('2026-12-14-需求方案-含技术方案与接口清单-评审意见汇总-第1轮修订.md');
  expect(nameButton).toHaveAttribute('title', longName);
  expect(within(resolvedCard).getByText('version-50')).toBeVisible();
  expect(within(resolvedCard).queryByLabelText('确认意见')).not.toBeInTheDocument();
  expect(within(resolvedCard).queryByRole('button', { name: '批准继续' })).not.toBeInTheDocument();
  const inputCard = screen.getByTestId('dispatch-request-51');
  expect(within(inputCard).getByText('仅前端')).toBeVisible();
  expect(within(inputCard).getByText('范围')).toBeVisible();
  expect(within(inputCard).queryByText('本次交付产物')).not.toBeInTheDocument();
  view.unmount(); queryClient.clear();
});
