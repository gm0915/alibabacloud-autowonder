import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { DisplayModeProvider } from '@/shared/layout/DisplayModeProvider';
import { WorkitemDetailPage } from './WorkitemDetailPage';
import { useAuthStore } from '@/shared/auth/store';
import { BRANDING_QUERY_KEY } from '@/features/platform/brandingApi';
import { i18n } from '@/shared/i18n';
import { copyTextToClipboard } from '@/shared/lib/clipboard';

/** 为什么单独开一个文件而不是加进 WorkitemDetailPage.test.tsx：
 *  那个文件 57 个用例共用一套 msw handler 与轮询，跑同一提交会随机红 2~21 条
 *  （master 上同样如此），把「右栏白底」这条唯一的守卫放进去等于让它随机失效。
 *  这里只留静态请求、不进 clarify 模式的用例，因此是确定性的。 */

// 拦库函数而不是 stub navigator.clipboard——降级分支已由 shared/lib/clipboard.test.ts 覆盖。
vi.mock('@/shared/lib/clipboard', () => ({
  copyTextToClipboard: vi.fn().mockResolvedValue(true),
}));

const copyMock = vi.mocked(copyTextToClipboard);

const mockWorkitem = {
  id: '1', workType: 'REQ', title: '跨境支付重构', contentMd: '# 背景',
  templateId: null, statusNodeId: null, statusName: '开发中', sdlcId: '10',
  sdlcName: '标准流程', assigneeType: 'AGENT', assigneeRef: '100',
  assigneeName: 'Coder-01', priority: 1, version: 3,
  gmtCreate: '2026-07-01T10:00:00Z', gmtModified: '2026-07-09T12:00:00Z',
};

function ok<T>(data: T) {
  return HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data });
}

/** 只覆盖详情页首屏发起的请求；返回空集合让轮询条件不成立，避免二轮请求带来时序抖动。 */
function surfaceHandlers() {
  return [
    http.get('/api/workitems/1/dispatch-requests', () => ok([])),
    http.get('/api/workitems/1', () => ok(mockWorkitem)),
    http.get('/api/workitems/1/unified-timeline/window', () => ok([])),
    http.get('/api/workitems/1/participants', () => ok([])),
    http.get('/api/workitems/1/mention-candidates', () => ok([])),
    http.get('/api/workitems/1/delivery-progress', () => ok({ steps: [] })),
    http.get('/api/workitems/1/clarification', () => ok(null)),
    http.get('/api/workitems/1/artifacts', () => ok([])),
    http.get('/api/workitems/1/requirement-documents', () => ok([])),
    // 详情页首屏会渲染 RecoveryControls，它拉 /recovery；漏了它 msw 会以 error 策略
    // 抛未处理请求拒绝，vitest 记为 unhandled error 并提示可能造成假阳性。
    http.get('/api/workitems/1/recovery', () => ok({ closed: false, executions: [] })),
  ];
}

/** 私有化部署的品牌配置：分享链接必须落在这个域名上，而不是代码里的内网默认值。 */
function privateDeploymentBrandingHandler() {
  return http.get('/api/platform/branding/public', () => ok({
    platformName: 'AutoWonder',
    logoUrl: '/logo.png',
    themeKey: 'aliyun-orange',
    primaryColor: '#f97316',
    domain: 'https://wonder.example.com',
    mcpBaseUrl: 'https://wonder.example.com/api/mcp',
    recommendedRuntimeVersion: '0.2.152',
    deploymentVersion: 'x.x.x',
    communityEdition: false,
    canManage: false,
  }));
}

function renderPage(mobile = false) {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const view = render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter initialEntries={['/workitems/1']}>
        <Routes>
          <Route path="/workitems/:id" element={mobile ? <DisplayModeProvider><WorkitemDetailPage /></DisplayModeProvider> : <WorkitemDetailPage />} />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
  return { ...view, queryClient };
}

describe('WorkitemDetailPage right panel surface', () => {
  beforeEach(() => {
    copyMock.mockClear();
    useAuthStore.getState().clear();
    useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'O', description: '' }, 'READ_WRITE');
  });

  it('switches mobile sections and saves in the full-page editor without losing the current section', async () => {
    const request = vi.fn();
    server.use(http.put('/api/workitems/1/content', async ({ request: req }) => {
      const values = await req.json() as { title: string; contentMd: string };
      request(values);
      return ok({ ...mockWorkitem, ...values });
    }), ...surfaceHandlers());
    const agent = vi.spyOn(navigator, 'userAgent', 'get').mockReturnValue('iPhone');
    const layout = document.documentElement.dataset.uiLayout;
    try {
      renderPage(true);
      await screen.findByRole('heading', { name: mockWorkitem.title });
      expect(screen.getByRole('button', { name: '概览' })).toHaveAttribute('aria-pressed', 'true');
      fireEvent.click(screen.getByRole('button', { name: '关联' }));
      expect(screen.getByTestId('workitem-right-panel')).toBeVisible();
      fireEvent.click(screen.getByRole('button', { name: '动态' }));
      expect(screen.getByTestId('workitem-sticky-comment')).toBeVisible();
      await userEvent.click(screen.getByRole('button', { name: '更多工单操作' }));
      await userEvent.click(await screen.findByRole('button', { name: '编辑工单' }));
      const title = await screen.findByRole('textbox', { name: '工单标题' });
      expect(title).toHaveValue(mockWorkitem.title);
      fireEvent.change(title, { target: { value: '  ' } });
      expect(screen.getByRole('button', { name: '保存' })).toBeDisabled();
      fireEvent.change(title, { target: { value: mockWorkitem.title } });
      fireEvent.change(screen.getByRole('textbox', { name: '工单正文' }), { target: { value: '修订后的正文' } });
      fireEvent.click(screen.getByRole('button', { name: '保存' }));
      expect(await screen.findByRole('button', { name: '动态' })).toHaveAttribute('aria-pressed', 'true');
      expect(request).toHaveBeenCalledWith({ title: mockWorkitem.title, contentMd: '修订后的正文' });
      fireEvent.click(screen.getByRole('button', { name: '概览' }));
      expect(screen.getByText('修订后的正文')).toBeVisible();
    } finally {
      agent.mockRestore();
      if (layout) document.documentElement.dataset.uiLayout = layout;
      else delete document.documentElement.dataset.uiLayout;
    }
  });

  it('keeps the discussion card between the human intervention alert and dispatch requests', async () => {
    server.use(
      http.get('/api/workitems/1', () => ok({
        ...mockWorkitem, statusCategory: 'PENDING_DECISION', statusName: '待决策',
        assigneeType: 'HUMAN', assigneeRef: '9', assigneeName: 'Alice',
      })),
      http.get('/api/workitems/1/dispatch-requests', () => ok([{
        id: '1', dispatchId: '2', kind: 'APPROVAL', status: 'RESOLVED', canReply: false,
        body: { message: '请确认', stepId: 's1', stepName: '评审', stepAttempt: 1 },
      }])),
      ...surfaceHandlers(),
    );
    const { container } = renderPage();

    await waitFor(() => expect(container.querySelector('.aw-workitem-intervention')).not.toBeNull());
    await waitFor(() => expect(container.querySelector('[data-testid="dispatch-request-1"]')).not.toBeNull());
    const flow = container.querySelector('.aw-wi-flow');
    expect(flow).not.toBeNull();
    const alert = flow!.querySelector('.aw-workitem-intervention')!;
    const discussion = flow!.querySelector('.workitem-discussion-card')!;
    const request = flow!.querySelector('[data-testid="dispatch-request-1"]')!;
    expect(alert).not.toBeNull();
    expect(discussion).not.toBeNull();
    expect(request).not.toBeNull();
    expect(alert.compareDocumentPosition(discussion) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(discussion.compareDocumentPosition(request) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
  });

  it('keeps the configured SDLC label separate from whether delivery has started on mobile', async () => {
    const agent = vi.spyOn(navigator, 'userAgent', 'get').mockReturnValue('iPhone');
    const layout = document.documentElement.dataset.uiLayout;
    try {
      server.use(...surfaceHandlers());
      const first = renderPage(true);
      await screen.findByRole('heading', { name: mockWorkitem.title });
      // sdlcId 已配置：绑定信息按实际配置展示；尚未启动交付时主操作仍是启动交付。
      expect(first.container.querySelector('.aw-wi-facts')).toHaveTextContent('已启动');
      expect(screen.getByRole('button', { name: '启动交付' })).toBeInTheDocument();
      first.unmount();

      server.use(
        http.get('/api/workitems/1', () => ok({ ...mockWorkitem, currentStepId: '5' })),
        ...surfaceHandlers(),
      );
      const second = renderPage(true);
      await screen.findByRole('heading', { name: mockWorkitem.title });
      expect(second.container.querySelector('.aw-wi-facts')).toHaveTextContent('已启动');
      expect(screen.queryByRole('button', { name: '启动交付' })).toBeNull();
      await userEvent.click(screen.getByRole('button', { name: '更多工单操作' }));
      expect(await screen.findByRole('button', { name: '重新指派' })).toBeInTheDocument();
    } finally {
      agent.mockRestore();
      if (layout) document.documentElement.dataset.uiLayout = layout;
      else delete document.documentElement.dataset.uiLayout;
    }
  });

  it('labels a scheduled configured mobile delivery as deferred', async () => {
    const agent = vi.spyOn(navigator, 'userAgent', 'get').mockReturnValue('iPhone');
    const layout = document.documentElement.dataset.uiLayout;
    try {
      server.use(
        http.get('/api/workitems/1', () => ok({ ...mockWorkitem, scheduledStartAt: '2026-12-20T10:00:00Z' })),
        ...surfaceHandlers(),
      );
      const { container } = renderPage(true);
      await screen.findByRole('heading', { name: mockWorkitem.title });
      expect(container.querySelector('.aw-wi-facts')).toHaveTextContent('待执行');
    } finally {
      agent.mockRestore();
      if (layout) document.documentElement.dataset.uiLayout = layout;
      else delete document.documentElement.dataset.uiLayout;
    }
  });

  it('keeps the themed right panel independently scrollable', async () => {
    server.use(...surfaceHandlers());
    renderPage();

    expect(await screen.findByRole('heading', { name: '跨境支付重构' })).toBeInTheDocument();

    // 详情容器使用公共外观令牌，随深浅主题一起切换。
    const panel = screen.getByTestId('workitem-right-panel');
    expect(panel).toHaveStyle({ overflowY: 'auto' });
    expect(panel).toHaveStyle({ flexShrink: 0 });
  });

  it('copies the deployment link of the workitem from the top-right share entry', async () => {
    server.use(...surfaceHandlers(), privateDeploymentBrandingHandler());
    const { queryClient } = renderPage();

    expect(await screen.findByRole('heading', { name: '跨境支付重构' })).toBeInTheDocument();
    // 品牌数据落缓存后再点：早一步点击会走 origin 兜底，断言就成了时序赌博
    await waitFor(() => expect(queryClient.getQueryData(BRANDING_QUERY_KEY))
      .toMatchObject({ domain: 'https://wonder.example.com' }));

    fireEvent.click(screen.getByTestId('workitem-share-button'));

    expect(copyMock).toHaveBeenCalledWith('https://wonder.example.com/workitems/1?workspaceId=1 《跨境支付重构》');
    // 把 ✓ 反馈的状态更新冲掉，免得 act 警告漏到下一个用例
    await act(async () => {});
    expect(screen.getByTestId('workitem-share-button')).toHaveTextContent('已复制');
  });
});

afterEach(async () => { await i18n.changeLanguage('zh-CN'); });

it('projects the backend external assignee marker from the held detail response without another query', async () => {
  useAuthStore.getState().clear();
  useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'O', description: '' }, 'READ_WRITE');
  let calls = 0;
  const raw = 'JIRA 用户（ID: null）';
  const fixture = { ...mockWorkitem, assigneeType: 'EXTERNAL', assigneeName: raw, assigneeDisplayName: raw,
    assigneeNameFallback: { provider: 'JIRA', subjectId: null, displayName: null } };
  server.use(http.get('/api/workitems/1', () => { calls++; return ok(fixture); }), ...surfaceHandlers());
  renderPage();
  await waitFor(() => expect(screen.getByText(raw)).toBeInTheDocument());
  await act(async () => { await i18n.changeLanguage('en-US'); });
  expect(screen.getByText('JIRA user (ID: null)')).toBeInTheDocument();
  await act(async () => { await i18n.changeLanguage('zh-CN'); });
  expect(screen.getByText(raw)).toBeInTheDocument();
  expect(calls).toBe(1);
  expect(fixture.assigneeName).toBe(raw);
});
