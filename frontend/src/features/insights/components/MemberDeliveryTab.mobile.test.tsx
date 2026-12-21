import { beforeEach, afterEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import dayjs from 'dayjs';
import { server } from '@/test/mocks/server';
import { i18n } from '@/shared/i18n';
import { MemberDeliveryTab } from './MemberDeliveryTab';

vi.mock('@/shared/layout/DisplayModeProvider', () => ({ useDisplayMode: () => ({ isMobile: true }) }));

type User = ReturnType<typeof userEvent.setup>;

const members = Array.from({ length: 21 }, (_, index) => {
  const id = index + 1;
  return {
    memberId: id,
    memberName: `成员${String(id).padStart(2, '0')}`,
    created: id,
    total: id,
    completed: id,
    inProgress: 0,
    notStarted: 0,
    pendingDecision: 0,
    requirements: 100 - id,
  };
});

const report = {
  summary: { created: 21, total: 231, completed: 231, inProgress: 0, notStarted: 0, pendingDecision: 0, requirements: 79 },
  members,
};

function renderTab() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(<QueryClientProvider client={client}><MemberDeliveryTab /></QueryClientProvider>);
}

function shanghaiToday() {
  return dayjs(new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit' }).format(new Date()));
}

async function chooseOption(user: User, label: string, option: string) {
  await user.click(screen.getByRole('combobox', { name: label }));
  const choices = await screen.findAllByText(option, { selector: '.ant-select-item-option-content' });
  await user.click(choices.find((row) => !row.closest('.ant-select-dropdown-hidden'))!);
}

async function findOpenDrawer() {
  return waitFor(() => {
    const drawer = document.querySelector<HTMLElement>('.ant-drawer-open');
    expect(drawer).not.toBeNull();
    return drawer!;
  });
}

beforeEach(() => {
  localStorage.clear();
});
afterEach(cleanup);

describe('MemberDeliveryTab on mobile', () => {
  it('applies the mobile range preset, work-type filter and refresh button', async () => {
    const requests: URL[] = [];
    server.use(http.get('/api/insights/member-delivery', ({ request }) => {
      const url = new URL(request.url);
      requests.push(url);
      return HttpResponse.json({ success: true, data: report });
    }));
    const user = userEvent.setup();
    const { container } = renderTab();
    expect(await screen.findByText('成员21')).toBeInTheDocument();
    expect(requests).toHaveLength(1);

    fireEvent.click(screen.getByRole('button', { name: i18n.t('insights:mobile.days', { count: 7 }) }));
    await waitFor(() => expect(requests).toHaveLength(2), { timeout: 5000 });
    expect(requests[1].searchParams.get('start_date')).toBe(shanghaiToday().subtract(6, 'day').format('YYYY-MM-DD'));

    await chooseOption(user, i18n.t('insights:members.workTypeFilter'), i18n.t('insights:members.workTypeBug'));
    await waitFor(() => expect(requests).toHaveLength(3), { timeout: 5000 });
    expect(requests[2].searchParams.get('work_type')).toBe('BUG');

    await waitFor(() => expect(screen.getByRole('button', { name: i18n.t('insights:members.refresh') }))
      .not.toHaveClass('ant-btn-loading'), { timeout: 5000 });
    fireEvent.click(screen.getByRole('button', { name: i18n.t('insights:members.refresh') }));
    await waitFor(() => expect(requests).toHaveLength(4), { timeout: 5000 });
    expect(container.querySelectorAll('.mi-rank')).toHaveLength(20);
  });

  it('filters members by search and changes the mobile sort metric and direction', async () => {
    server.use(http.get('/api/insights/member-delivery', () => HttpResponse.json({ success: true, data: report })));
    const user = userEvent.setup();
    const { container } = renderTab();
    expect(await screen.findByText('成员21')).toBeInTheDocument();

    fireEvent.change(screen.getByLabelText(i18n.t('insights:members.search')), { target: { value: '成员0' } });
    await waitFor(() => expect(container.querySelectorAll('.mi-rank')).toHaveLength(9));
    expect(container.querySelector('.mi-rank')).toHaveTextContent('成员09');
    expect(screen.queryByText('成员10')).toBeNull();

    fireEvent.change(screen.getByLabelText(i18n.t('insights:members.search')), { target: { value: '' } });
    await waitFor(() => expect(container.querySelectorAll('.mi-rank')).toHaveLength(20));

    await chooseOption(user, i18n.t('insights:mobile.sort'), i18n.t('insights:members.requirements'));
    await waitFor(() => expect(container.querySelector('.mi-rank')).toHaveTextContent('成员01'));

    fireEvent.click(screen.getByRole('button', { name: /降\s*序/ }));
    await waitFor(() => expect(container.querySelector('.mi-rank')).toHaveTextContent('成员21'));
    expect(screen.getByRole('button', { name: /升\s*序/ })).toBeInTheDocument();
  });

  it('paginates the mobile ranking and changes page size', async () => {
    server.use(http.get('/api/insights/member-delivery', () => HttpResponse.json({ success: true, data: report })));
    const { container } = renderTab();
    expect(await screen.findByText('成员21')).toBeInTheDocument();
    expect(container.querySelectorAll('.mi-rank')).toHaveLength(20);

    fireEvent.click(document.querySelector('.aw-next')!);
    await waitFor(() => expect(container.querySelector('.mi-rank')).toHaveTextContent('成员01'));
    expect(container.querySelectorAll('.mi-rank')).toHaveLength(1);

    fireEvent.click(document.querySelector('.aw-size-picker')!);
    const tenPerPage = await waitFor(() => {
      const button = document.querySelector<HTMLButtonElement>('.aw-size-drawer button[value="10"]');
      expect(button).not.toBeNull();
      return button!;
    });
    fireEvent.click(tenPerPage);
    await waitFor(() => expect(container.querySelectorAll('.mi-rank')).toHaveLength(10));
    expect(container.querySelector('.mi-rank')).toHaveTextContent('成员21');
  });

  it('retries the member query from the mobile error alert', async () => {
    let calls = 0;
    server.use(http.get('/api/insights/member-delivery', () => {
      calls += 1;
      return calls === 1
        ? HttpResponse.json({ success: false, code: '50000', message: '成员统计失败', data: null, traceId: null }, { status: 500 })
        : HttpResponse.json({ success: true, data: report });
    }));
    renderTab();
    expect(await screen.findByText(i18n.t('insights:members.loadFailure'))).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));
    expect(await screen.findByText('成员21')).toBeInTheDocument();
    expect(calls).toBe(2);
  });

  it('opens the member detail drawer and closes it through its close control', async () => {
    server.use(http.get('/api/insights/member-delivery', () => HttpResponse.json({ success: true, data: report })));
    const { container } = renderTab();
    expect(await screen.findByText('成员21')).toBeInTheDocument();
    fireEvent.click(container.querySelector('.mi-rank')!);
    const drawer = await findOpenDrawer();
    expect(within(drawer).getByText('成员21')).toBeInTheDocument();
    expect(drawer.querySelector('.mi-facts')).not.toBeNull();
    const close = drawer.querySelector<HTMLElement>('.ant-drawer-close');
    expect(close).not.toBeNull();
    fireEvent.click(close!);
    await waitFor(() => expect(document.querySelector('.ant-drawer-open')).toBeNull());
    expect(document.querySelector('.mi-facts')).toBeNull();
  });
});
