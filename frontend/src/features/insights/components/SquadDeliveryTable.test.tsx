import { beforeEach, describe, it, expect } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { SquadDeliveryTable } from './SquadDeliveryTable';

const report = {
  startDate: '2026-12-01',
  endDate: '2026-12-15',
  timezone: 'Asia/Shanghai',
  squads: [
    { squadId: 2, squadName: '数据洞察小队', created: 1, total: 20, completed: 12, inProgress: 3, notStarted: 2, pendingDecision: 1, requirements: 5 },
    { squadId: 1, squadName: '前端缺陷交付小队', created: 2, total: 10, completed: 30, inProgress: 1, notStarted: 0, pendingDecision: 0, requirements: 8 },
    { squadId: null, squadName: 'backend-name', created: 0, total: 5, completed: 5, inProgress: 0, notStarted: 1, pendingDecision: 2, requirements: 1 },
  ],
};

function renderTable(start = '2026-12-01', end = '2026-12-15') {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const view = render(
    <QueryClientProvider client={client}>
      <SquadDeliveryTable start={start} end={end} />
    </QueryClientProvider>,
  );
  return { ...view, client };
}

function names(container: HTMLElement) {
  return [...container.querySelectorAll('.insight-squad-table tbody tr.ant-table-row')]
    .map(row => row.querySelector('td .aw-mobile-cell-value')?.textContent);
}

beforeEach(() => { localStorage.clear(); });

describe('SquadDeliveryTable', () => {
  it('renders squad rows with default completed descending order and normalized bars', async () => {
    server.use(http.get('/api/insights/squad-delivery', () => HttpResponse.json({ success: true, data: report })));
    const { container } = renderTable();
    await screen.findByText('前端缺陷交付小队');
    expect(names(container)).toEqual(['前端缺陷交付小队', '数据洞察小队', '未归属小队']);
    const widths = [...container.querySelectorAll('.insight-squad-table tbody .insight-member-bar')]
      .map(bar => parseFloat((bar.querySelector('i') as HTMLElement).style.width));
    expect(widths[0]).toBeCloseTo(100, 5);
    expect(widths[1]).toBeCloseTo(40, 5);
    expect(widths[2]).toBeCloseTo(16.67, 1);
    expect(screen.getByRole('img', { name: '已完成 30 项，当前最高 30 项' })).toBeInTheDocument();
    expect([...container.querySelectorAll('.insight-squad-table thead th')].map(th => th.textContent))
      .toEqual(['小队', '已完成（项）', '进行中', '未开始', '待决策/待验收', '任务总数', '需求交付']);
  });

  it('uses the fixed unassigned label for rows without a squad id', async () => {
    server.use(http.get('/api/insights/squad-delivery', () => HttpResponse.json({ success: true, data: report })));
    const { container } = renderTable();
    await screen.findByText('前端缺陷交付小队');
    const unassignedRow = [...container.querySelectorAll('.insight-squad-table tbody tr.ant-table-row')]
      .find(row => row.textContent?.includes('未归属小队'));
    expect(unassignedRow).toBeTruthy();
    expect(unassignedRow?.textContent).not.toContain('backend-name');
  });

  it('renders the localized label for historical squad fallback rows', async () => {
    const fallbackReport = {
      ...report,
      squads: [
        ...report.squads,
        { squadId: 77, squadName: 'raw-77', squadNameKind: 'HISTORICAL_SQUAD_FALLBACK', created: 0, total: 1, completed: 1, inProgress: 0, notStarted: 0, pendingDecision: 0, requirements: 0 },
      ],
    };
    server.use(http.get('/api/insights/squad-delivery', () => HttpResponse.json({ success: true, data: fallbackReport })));
    renderTable();
    expect(await screen.findByText('历史小队 #77')).toBeInTheDocument();
    expect(screen.queryByText('raw-77')).not.toBeInTheDocument();
  });

  it('filters rows by search and shows no-match state', async () => {
    server.use(http.get('/api/insights/squad-delivery', () => HttpResponse.json({ success: true, data: report })));
    const { container } = renderTable();
    await screen.findByText('前端缺陷交付小队');
    const input = screen.getByPlaceholderText('搜索小队');
    await userEvent.type(input, '数据洞察');
    expect(names(container)).toEqual(['数据洞察小队']);
    await userEvent.clear(input);
    await userEvent.type(input, 'zzz');
    expect(names(container)).toEqual([]);
    expect(screen.getByText('没有匹配的小队，请调整搜索条件')).toBeInTheDocument();
  });

  it('drives the query from the period props without sending work_type', async () => {
    const requests: URL[] = [];
    server.use(http.get('/api/insights/squad-delivery', ({ request }) => {
      requests.push(new URL(request.url));
      return HttpResponse.json({ success: true, data: report });
    }));
    const { client, rerender } = renderTable('2026-12-01', '2026-12-15');
    await screen.findByText('前端缺陷交付小队');
    expect(requests[0].searchParams.get('start_date')).toBe('2026-12-01');
    expect(requests[0].searchParams.get('end_date')).toBe('2026-12-15');
    expect(requests[0].searchParams.has('work_type')).toBe(false);
    rerender(
      <QueryClientProvider client={client}>
        <SquadDeliveryTable start="2026-12-09" end="2026-12-15" />
      </QueryClientProvider>,
    );
    await waitFor(() => expect(requests).toHaveLength(2));
    expect(requests[1].searchParams.get('start_date')).toBe('2026-12-09');
    expect(requests[1].searchParams.get('end_date')).toBe('2026-12-15');
  });

  it('shows an isolated error alert and recovers after retry', async () => {
    let calls = 0;
    server.use(http.get('/api/insights/squad-delivery', () => {
      calls++;
      if (calls === 1) return HttpResponse.json({ success: false, message: 'raw' }, { status: 500 });
      return HttpResponse.json({ success: true, data: report });
    }));
    renderTable();
    expect(await screen.findByText('小队数据加载失败，请重试；统计周期最长 180 天。')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: /^重\s*试$/ }));
    expect(await screen.findByText('前端缺陷交付小队')).toBeInTheDocument();
    expect(calls).toBe(2);
    expect(screen.queryByText('小队数据加载失败，请重试；统计周期最长 180 天。')).not.toBeInTheDocument();
  });

  it('persists a page size choice through the size changer and ignores invalid stored sizes', async () => {
    server.use(http.get('/api/insights/squad-delivery', () => HttpResponse.json({ success: true, data: report })));
    localStorage.setItem('aw:insights:v1:anonymous:none:squads.pageSize', JSON.stringify(7));
    const { container } = renderTable();
    await screen.findByText('前端缺陷交付小队');
    fireEvent.mouseDown(container.querySelector('.ant-pagination .ant-select-selector') as HTMLElement);
    const options = await waitFor(() => {
      const found = document.querySelectorAll('.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option');
      expect(found.length).toBe(4);
      return found;
    });
    fireEvent.click(options[0]);
    await waitFor(() => expect(localStorage.getItem('aw:insights:v1:anonymous:none:squads.pageSize')).toBe('10'));
  });

  it('toggles numeric column sorters mirroring the member table', async () => {
    server.use(http.get('/api/insights/squad-delivery', () => HttpResponse.json({ success: true, data: report })));
    const { container } = renderTable();
    await screen.findByText('前端缺陷交付小队');
    const header = screen.getByRole('columnheader', { name: /任务总数/ });
    await userEvent.click(header);
    expect(names(container)).toEqual(['未归属小队', '前端缺陷交付小队', '数据洞察小队']);
    await userEvent.click(header);
    expect(names(container)).toEqual(['数据洞察小队', '前端缺陷交付小队', '未归属小队']);
  });
});
