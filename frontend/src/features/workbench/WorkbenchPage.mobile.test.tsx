import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { message } from 'antd';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter } from 'react-router-dom';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { useAuthStore } from '@/shared/auth/store';
import { DisplayModeProvider } from '@/shared/layout/DisplayModeProvider';
import { WorkbenchPage } from './WorkbenchPage';

const ok = (data: unknown) => HttpResponse.json({ success: true, code: '0', data });
const modified = '2026-11-12T01:00:00.000Z';

type MobileNotification = {
  id: number;
  title: string;
  status: 'UNREAD' | 'READ';
  gmtCreate: string;
  refType?: string;
  refId?: number;
};

function renderMobile(access: 'READ_ONLY' | 'READ_WRITE' = 'READ_WRITE', empty = false, options: {
  notification?: MobileNotification;
  failReadAll?: boolean;
  failRead?: boolean;
  onRead?: (id: number) => void;
} = {}) {
  let unread = 1;
  const reviewRequest = vi.fn();
  const failedResponse = () => HttpResponse.json(
    { success: false, code: '10500', message: 'boom', traceId: null, data: null },
    { status: 500 },
  );
  server.use(
    http.get('/api/workitems', ({ request }) => {
      const params = new URL(request.url).searchParams;
      const following = params.has('mineScopes') || params.has('mineScope');
      const decision = params.get('statusCategories') === 'PENDING_DECISION';
      const list = empty || following ? [] : [{
        id: decision ? 1 : 2,
        title: decision ? '确认发布计划' : '补充验收材料',
        workType: 'REQ',
        gmtModified: modified,
      }];
      return ok({ list, total: list.length, pageNum: 1, pageSize: 5 });
    }),
    http.get('/api/agents', ({ request }) => {
      if (new URL(request.url).searchParams.get('status') !== 'PENDING_REVIEW') return ok([]);
      reviewRequest('list');
      return ok([{ id: 3, name: '测试助手', latestVersionNo: 2, gmtCreate: modified }]);
    }),
    http.get('/api/agents/reviews/count', () => {
      reviewRequest('count');
      return ok(1);
    }),
    http.get('/api/scheduled-tasks/summary', () => ok({ attention: 0 })),
    http.get('/api/workspaces/current/members', () => ok([])),
    http.get('/api/dashboard/running', () => ok([
      { workitemId: 4, title: '生成回归报告', agentName: '交付助手', runningMinutes: 10 },
    ])),
    http.get('/api/notifications/unread-count', () => ok(unread)),
    http.post('/api/notifications/read-all', () => {
      if (options.failReadAll) return failedResponse();
      unread = 0;
      return ok(null);
    }),
    http.post('/api/notifications/:id/read', ({ params }) => {
      options.onRead?.(Number(params.id));
      if (options.failRead) return failedResponse();
      return ok(null);
    }),
    http.get('/api/notifications', () => ok({
      items: [options.notification ?? { id: 5, title: '收到新评论', status: unread ? 'UNREAD' : 'READ', gmtCreate: modified }],
      total: 1,
    })),
  );
  useAuthStore.getState().setUser({ id: 7, username: 'me', nickname: '我', email: 'me@example.com' });
  useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'W', description: '' }, access);
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const { container } = render(
    <DisplayModeProvider>
      <QueryClientProvider client={client}>
        <MemoryRouter initialEntries={['/workbench']}><WorkbenchPage /></MemoryRouter>
      </QueryClientProvider>
    </DisplayModeProvider>,
  );
  return { container, reviewRequest };
}

function tab(name: RegExp) {
  return within(screen.getByRole('tablist')).getByRole('tab', { name });
}

function panel() {
  return within(screen.getByRole('tabpanel'));
}

describe('mobile workbench', () => {
  beforeEach(() => {
    vi.spyOn(navigator, 'userAgent', 'get').mockReturnValue('Mozilla/5.0 (iPhone) Mobile');
    useAuthStore.getState().clear();
    localStorage.clear();
    sessionStorage.clear();
  });

  afterEach(() => {
    cleanup();
    message.destroy();
    useAuthStore.getState().clear();
    delete document.documentElement.dataset.uiLayout;
    vi.restoreAllMocks();
  });

  it('opens the queue with one set of header actions and no overview KPIs', async () => {
    const { container } = renderMobile();
    expect(screen.getAllByRole('tab')).toEqual([tab(/^待处理/), tab(/^我在跟进/), tab(/^交付中/), tab(/^动态/)]);
    expect(tab(/^待处理/)).toHaveAttribute('aria-selected', 'true');
    expect(await panel().findByText(/测试助手/)).toBeVisible();
    expect(screen.getByRole('button', { name: '刷新' })).toBeVisible();
    expect(screen.getByRole('button', { name: '新建工单' })).toBeEnabled();
    expect(container.querySelector('.aw-wb-kpis')).toBeNull();
  });

  it('shows one module at a time and keeps the queue filter, following scope and draft search', async () => {
    renderMobile();
    expect(await panel().findByText('补充验收材料')).toBeVisible();
    fireEvent.click(panel().getByRole('button', { name: /^决策/ }));
    expect(panel().queryByText('补充验收材料')).toBeNull();

    fireEvent.click(tab(/^我在跟进/));
    fireEvent.mouseDown(panel().getByRole('combobox', { name: /范围/ }));
    fireEvent.click(await screen.findByText(/创建/, { selector: '.ant-select-item-option-content' }));
    const placeholder = '搜索标题、工单号或外部 ID';
    fireEvent.change(panel().getByPlaceholderText(placeholder), { target: { value: '未提交的关键字' } });
    fireEvent.click(tab(/^交付中/));
    expect(await panel().findByText('生成回归报告')).toBeVisible();
    fireEvent.click(tab(/^动态/));
    expect(await panel().findByText('收到新评论')).toBeVisible();

    fireEvent.click(tab(/^我在跟进/));
    expect(panel().getByText(/创建/, { selector: '.ant-select-selection-item' })).toBeVisible();
    expect(panel().getByPlaceholderText(placeholder)).toHaveValue('未提交的关键字');
    fireEvent.click(tab(/^待处理/));
    expect(panel().getByRole('button', { name: /^决策/ })).toHaveAttribute('aria-pressed', 'true');
    expect(panel().getByText('确认发布计划')).toBeVisible();
    expect(panel().queryByText('补充验收材料')).toBeNull();
  });

  it('wraps keyboard focus and selection across the first and last tabs', async () => {
    renderMobile();
    await panel().findByText('确认发布计划');
    const first = tab(/^待处理/);
    const last = tab(/^动态/);
    first.focus();
    fireEvent.keyDown(first, { key: 'ArrowLeft' });
    expect(last).toHaveFocus();
    expect(last).toHaveAttribute('aria-selected', 'true');
    expect(await panel().findByText('收到新评论')).toBeVisible();
    fireEvent.keyDown(last, { key: 'ArrowRight' });
    expect(first).toHaveFocus();
    expect(first).toHaveAttribute('aria-selected', 'true');
  });

  it('switches from an empty queue to following and focuses its tab', async () => {
    renderMobile('READ_ONLY', true);
    fireEvent.click(await panel().findByRole('button', { name: '查看我在跟进' }));
    expect(tab(/^我在跟进/)).toHaveFocus();
    expect(tab(/^我在跟进/)).toHaveAttribute('aria-selected', 'true');
    expect(panel().getByRole('combobox', { name: /范围/ })).toBeEnabled();
    expect(panel().getByPlaceholderText('搜索标题、工单号或外部 ID')).toBeVisible();
  });

  it('uses the notification detail fallback and refreshes the unread badge after marking all read', async () => {
    renderMobile();
    fireEvent.click(tab(/^动态/));
    expect(await panel().findByRole('link', { name: '收到新评论' })).toHaveAttribute('href', '/notifications?notificationId=5');
    const markAll = panel().getByRole('button', { name: '全部已读' });
    await waitFor(() => expect(markAll).toBeEnabled());
    expect(tab(/^动态/)).toHaveTextContent('1');
    fireEvent.click(markAll);
    expect(await panel().findByText('已读')).toBeVisible();
    await waitFor(() => expect(tab(/^动态/)).toHaveTextContent('0'));
    expect(markAll).toBeDisabled();
  });

  it('omits the review filter and both review requests for read-only members', async () => {
    const { reviewRequest } = renderMobile('READ_ONLY');
    expect(await panel().findByText('确认发布计划')).toBeVisible();
    expect(panel().queryByRole('button', { name: /审核/ })).toBeNull();
    expect(reviewRequest).not.toHaveBeenCalled();
  });

  it('shows an error and keeps the unread badge when marking all notifications read fails', async () => {
    renderMobile('READ_WRITE', false, { failReadAll: true });
    fireEvent.click(tab(/^动态/));
    const markAll = panel().getByRole('button', { name: '全部已读' });
    await waitFor(() => expect(markAll).toBeEnabled());

    fireEvent.click(markAll);

    expect(await screen.findByText('全部已读失败')).toBeInTheDocument();
    expect(markAll).toBeEnabled();
    expect(tab(/^动态/)).toHaveTextContent('1');
    expect(panel().getByText('未读')).toBeVisible();
  });

  it('invokes onOpen for an unread notification linked to a work item and marks it read', async () => {
    const onRead = vi.fn();
    renderMobile('READ_WRITE', false, {
      notification: { id: 5, title: '收到新评论', status: 'UNREAD', gmtCreate: modified, refType: 'WORKITEM', refId: 42 },
      onRead,
    });
    fireEvent.click(tab(/^动态/));
    const link = await panel().findByRole('link', { name: '收到新评论' });
    expect(link).toHaveAttribute('href', '/workitems/42');

    fireEvent.click(link);

    await waitFor(() => expect(onRead).toHaveBeenCalledWith(5));
  });

  it('shows an error when marking an opened activity notification read fails', async () => {
    const onRead = vi.fn();
    renderMobile('READ_WRITE', false, {
      notification: { id: 5, title: '收到新评论', status: 'UNREAD', gmtCreate: modified, refType: 'WORKITEM', refId: 42 },
      failRead: true,
      onRead,
    });
    fireEvent.click(tab(/^动态/));
    const link = await panel().findByRole('link', { name: '收到新评论' });
    expect(link).toHaveAttribute('href', '/workitems/42');

    fireEvent.click(link);

    await waitFor(() => expect(onRead).toHaveBeenCalledWith(5));
    expect(await screen.findByText('标记已读失败')).toBeInTheDocument();
  });
});
