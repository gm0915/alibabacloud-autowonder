import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { useAuthStore } from '@/shared/auth/store';
import { DisplayModeProvider } from '@/shared/layout/DisplayModeProvider';
import { WorkitemListPage } from './WorkitemListPage';

const ticket = {
  id: 1086, title: '确认退款到账时间的展示规则', workType: 'REQ', priority: 1,
  assigneeType: 'HUMAN', assigneeRef: 8, assigneeDisplayName: '林晨',
  statusName: '待处理', statusCategory: 'NEW', statusNodeId: 20, templateId: 10,
  version: 3, gmtCreate: '2026-12-01', gmtModified: '2026-12-02',
};

function LocationProbe() {
  const location = useLocation();
  return <output data-testid="address">{location.pathname}{location.search}</output>;
}

function renderMobile(entry = '/workitems') {
  const queries: URLSearchParams[] = [];
  server.use(http.get('/api/workitems/tag-options', () => HttpResponse.json({
    success: true, code: '0', data: ['支付', '订单'],
  })));
  server.use(http.get('/api/workitems', ({ request }) => {
    queries.push(new URL(request.url).searchParams);
    return HttpResponse.json({ success: true, code: '0', data: { list: [ticket], total: 1, pageNum: 1, pageSize: 10 } });
  }));
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  render(
    <DisplayModeProvider>
      <QueryClientProvider client={client}>
        <MemoryRouter initialEntries={[entry]}>
          <WorkitemListPage />
          <LocationProbe />
        </MemoryRouter>
      </QueryClientProvider>
    </DisplayModeProvider>,
  );
  return queries;
}

const button = (name: string | RegExp) => screen.getByRole('button', { name });

describe('mobile work item list with scope tabs', () => {
  beforeEach(() => {
    vi.spyOn(navigator, 'userAgent', 'get').mockReturnValue('Mozilla/5.0 (iPhone) Mobile');
    useAuthStore.getState().clear();
    useAuthStore.setState({ accessLevel: 'READ_WRITE' });
    localStorage.clear();
  });

  afterEach(() => {
    cleanup();
    useAuthStore.getState().clear();
    delete document.documentElement.dataset.uiLayout;
    vi.restoreAllMocks();
  });

  it('shows the compact actions, four direct scopes and a single route to item details', async () => {
    renderMobile();
    expect(await screen.findByRole('link', { name: ticket.title })).toHaveAttribute('href', '/workitems/1086');
    expect(button('新建工单')).toBeEnabled();
    expect(button(/看板/)).toBeEnabled();
    expect(button('高级筛选')).toBeEnabled();
    for (const label of ['全部', '待我决策', '我创建的', '指派给我']) {
      expect(button(label)).toHaveAttribute('aria-pressed', String(label === '全部'));
    }
    expect(button(/更多/)).toHaveAttribute('aria-haspopup', 'dialog');
    expect(screen.getByText(/林晨/)).toBeVisible();
  });

  it.each([['我关注的', 'WATCHED'], ['我参与的', 'COMMENTED']])('selects %s from More without losing shared filters', async (label, value) => {
    const queries = renderMobile('/workitems?scope=ALL&keyword=SHOP-286');
    fireEvent.click(button(/更多/));
    fireEvent.click(within(await screen.findByRole('dialog')).getByText(label));
    await waitFor(() => expect(queries.some(q => q.get('mineScope') === value && q.get('keyword') === 'SHOP-286')).toBe(true));
    expect(screen.getByTestId('address')).toHaveTextContent('scope=' + value);
    expect(localStorage.getItem('autowonder.workitems.scope')).toBe(value);
  });

  it('debounces mobile search and clears only the keyword after changing scope', async () => {
    const queries = renderMobile();
    await screen.findByText(ticket.title);
    const search = screen.getByLabelText('搜索工单ID、外部工单ID或标题');
    fireEvent.change(search, { target: { value: 'SH' } });
    fireEvent.change(search, { target: { value: 'SHOP-286' } });
    await waitFor(() => expect(queries.some(q => q.get('keyword') === 'SHOP-286')).toBe(true));
    expect(queries.some(q => q.get('keyword') === 'SH')).toBe(false);
    fireEvent.click(button('指派给我'));
    fireEvent.change(search, { target: { value: '' } });
    await waitFor(() => expect(queries.some(q => q.get('mineScope') === 'ASSIGNED' && !q.has('keyword'))).toBe(true));
    expect(screen.getByTestId('address')).toHaveTextContent('scope=ASSIGNED');
    expect(screen.getByTestId('address')).not.toHaveTextContent('keyword=');
  });

  it('applies quick tags together and discards edits if the sheet is closed', async () => {
    const queries = renderMobile('/workitems?scope=ALL&tag=demo');
    fireEvent.click(button('高级筛选'));
    const sheet = within(await screen.findByRole('dialog'));
    const tags = within(await sheet.findByRole('group', { name: /同时包含/ }));
    fireEvent.click(tags.getByRole('button', { name: '支付' }));
    fireEvent.click(tags.getByRole('button', { name: '订单' }));
    fireEvent.click(sheet.getByRole('button', { name: '应用筛选' }));
    await waitFor(() => expect(queries.at(-1)?.get('tagConditions')).toBe(JSON.stringify([
      { op: 'AND', tags: ['支付', '订单'] },
    ])));
    expect(queries.at(-1)?.get('tag')).toBe('demo');
    fireEvent.click(button('高级筛选'));
    const reopened = within(await screen.findByRole('dialog'));
    fireEvent.click(reopened.getByRole('button', { name: /重\s*置/ }));
    fireEvent.click(reopened.getByRole('button', { name: /close|关闭/i }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(screen.getByTestId('workitem-tag-condition-tag')).toHaveTextContent('支付');
    expect(queries.at(-1)?.get('tag')).toBe('demo');
  });

  it('keeps the assignment scope and search when toggling board and list, with separate mobile page size', async () => {
    localStorage.setItem('autowonder.workitems.pageSize', '20');
    const queries = renderMobile('/workitems?scope=ASSIGNED&keyword=SHOP-286');
    await screen.findByRole('link', { name: ticket.title });
    expect(queries[0].get('size')).toBe('5');
    fireEvent.click(button('切换为看板'));
    await waitFor(() => expect(queries.some(q => q.get('statusCategory') === 'NEW'
      && q.get('mineScope') === 'ASSIGNED' && q.get('keyword') === 'SHOP-286')).toBe(true));
    expect(localStorage.getItem('autowonder.workitems.view')).toBe('kanban');
    fireEvent.click(button('切换为列表'));
    expect(button('指派给我')).toHaveAttribute('aria-pressed', 'true');
    expect(screen.getByLabelText('搜索工单ID、外部工单ID或标题')).toHaveValue('SHOP-286');
    expect(localStorage.getItem('autowonder.workitems.pageSize')).toBe('20');
  });

  it('does not submit a partial IME composition on Enter or a debounce interval', async () => {
    const queries = renderMobile();
    await screen.findByText(ticket.title);
    const field = screen.getByLabelText('搜索工单ID、外部工单ID或标题');
    fireEvent.compositionStart(field);
    fireEvent.change(field, { target: { value: 'tui' } });
    fireEvent.keyDown(field, { key: 'Enter', keyCode: 13, isComposing: true });
    await new Promise(resolve => setTimeout(resolve, 360));
    expect(queries.some(q => q.has('keyword'))).toBe(false);
    fireEvent.change(field, { target: { value: '退款' } });
    fireEvent.compositionEnd(field);
    await waitFor(() => expect(queries.at(-1)?.get('keyword')).toBe('退款'));
  });

  it('opens workflow choices from the status control without navigating to details', async () => {
    server.use(http.get('/api/status-templates/10', () => HttpResponse.json({
      success: true, code: '0', data: {
        id: 10, nodes: [{ id: 20, name: '待处理' }, { id: 21, name: '开发中' }],
        transitions: [{ fromNodeId: 20, toNodeId: 21 }],
      },
    })));
    renderMobile();
    fireEvent.click(await screen.findByRole('button', { name: /待处理/ }));
    expect(await screen.findByRole('button', { name: /开发中/ })).toBeVisible();
    expect(screen.getByTestId('address')).toHaveTextContent(/^\/workitems\?/);
  });

  it('closes the mobile transition drawer from its close control', async () => {
    server.use(http.get('/api/status-templates/10', () => HttpResponse.json({
      success: true, code: '0', data: {
        id: 10, nodes: [{ id: 20, name: '待处理' }, { id: 21, name: '开发中' }],
        transitions: [{ fromNodeId: 20, toNodeId: 21 }],
      },
    })));
    renderMobile();
    fireEvent.click(await screen.findByRole('button', { name: /待处理/ }));
    const drawer = await screen.findByRole('dialog');
    expect(await within(drawer).findByRole('button', { name: /开发中/ })).toBeVisible();

    fireEvent.click(within(drawer).getByRole('button', { name: /close|关闭/i }));

    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(screen.getByTestId('address')).toHaveTextContent(/^\/workitems\?/);
  });

  it('navigates to the workitem detail when tapping an inert mobile row cell', async () => {
    renderMobile();
    expect(await screen.findByRole('link', { name: ticket.title })).toHaveAttribute('href', `/workitems/${ticket.id}`);

    fireEvent.click(screen.getByText(/林晨/));

    await waitFor(() => expect(screen.getByTestId('address')).toHaveTextContent(`/workitems/${ticket.id}`));
  });

  it('retries the mobile list request from the load failure state', async () => {
    let calls = 0;
    server.use(
      http.get('/api/workitems/tag-options', () => HttpResponse.json({
        success: true, code: '0', data: ['支付', '订单'],
      })),
      http.get('/api/workitems', () => {
        calls += 1;
        if (calls === 1) {
          return HttpResponse.json({ success: false, code: '500', message: 'boom', data: null }, { status: 500 });
        }
        return HttpResponse.json({ success: true, code: '0', data: { list: [ticket], total: 1, pageNum: 1, pageSize: 10 } });
      }),
    );
    const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    render(
      <DisplayModeProvider>
        <QueryClientProvider client={client}>
          <MemoryRouter initialEntries={['/workitems']}>
            <WorkitemListPage />
            <LocationProbe />
          </MemoryRouter>
        </QueryClientProvider>
      </DisplayModeProvider>,
    );

    expect(await screen.findByText('工单加载失败')).toBeInTheDocument();
    const callsBeforeRetry = calls;
    fireEvent.click(screen.getByRole('button', { name: '重新加载' }));

    expect(await screen.findByRole('link', { name: ticket.title })).toBeInTheDocument();
    expect(calls).toBe(callsBeforeRetry + 1);
    expect(screen.queryByText('工单加载失败')).toBeNull();
  });
});
