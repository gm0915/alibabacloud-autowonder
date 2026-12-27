import { describe, expect, it, vi } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { WorkspaceRankCard, RANK_DISPLAY_LIMIT, type RankEntry } from './WorkspaceRankCard';

const entries: RankEntry[] = Array.from({ length: 12 }, (_, index) => ({
  id: index + 1,
  name: `空间${index + 1}`,
  value: String(12 - index),
  num: 12 - index,
}));

function renderCard(props: Partial<Parameters<typeof WorkspaceRankCard>[0]> = {}) {
  const onSelect = vi.fn();
  const view = render(
    <WorkspaceRankCard
      testId="rank"
      title="已完成工单最多的空间"
      entries={entries}
      footer="共 12 个空间有已完成工单"
      emptyText="暂无数据"
      onSelect={onSelect}
      {...props}
    />,
  );
  return { onSelect, ...view };
}

describe('WorkspaceRankCard', () => {
  it('shows the first ten ranked workspaces with per-card 1-based indexes', () => {
    renderCard();

    const rows = screen.getAllByTestId(/^rank-item-/);
    expect(rows).toHaveLength(RANK_DISPLAY_LIMIT);
    expect(screen.queryByTestId('rank-item-11')).toBeNull();
    rows.forEach((row, index) => {
      expect(row.querySelector('.space-dashboard-rank-index')).toHaveTextContent(String(index + 1));
    });
  });

  it('always renders the footer independently of the rendered row count', () => {
    renderCard({ entries: entries.slice(0, 2), footer: '共 7 个空间纳入统计（含 0 单）' });

    expect(screen.getAllByTestId(/^rank-item-/)).toHaveLength(2);
    expect(screen.getByTestId('rank-total')).toHaveTextContent('共 7 个空间纳入统计（含 0 单）');
    expect(screen.queryByTestId('rank-more')).toBeNull();
    expect(document.querySelector('.space-dashboard-rank-more')).toBeNull();
  });

  it('renders the numbered row as four cells for layout grids', () => {
    renderCard();

    const row = screen.getByTestId('rank-item-1');
    expect(Array.from(row.children).map(child => child.className)).toEqual([
      'space-dashboard-rank-index',
      'space-dashboard-rank-name',
      'space-dashboard-rank-track',
      'space-dashboard-rank-value',
    ]);
  });

  it('drills into the workspace on click', async () => {
    const { onSelect } = renderCard();

    await userEvent.click(screen.getByTestId('rank-item-3'));

    expect(onSelect).toHaveBeenCalledWith(3);
  });

  it('renders the caller-supplied empty text together with the footer', () => {
    renderCard({ entries: [], footer: '共 0 个空间有已完成工单' });

    expect(screen.getByText('暂无数据')).toBeInTheDocument();
    expect(screen.getByTestId('rank-total')).toHaveTextContent('共 0 个空间有已完成工单');
    expect(screen.queryByTestId(/^rank-item-/)).toBeNull();
  });

  it('formats each row as name plus value', () => {
    renderCard({ entries: [{ id: 9, name: '数据中台', value: '1,234' }], footer: '共 1 个空间有已完成工单' });

    const row = screen.getByTestId('rank-item-9');
    expect(within(row).getByText('数据中台')).toBeInTheDocument();
    expect(within(row).getByText('1,234')).toBeInTheDocument();
  });

  it('exposes the complete long raw name and numeric value in titles and the tooltip', async () => {
    const name = 'Long workspace <script>original</script> 名称'.repeat(4);
    const value = '123,456,789,012,345.67';
    renderCard({ entries: [{ id: 9, name, value }], footer: '共 1 个空间有已完成工单' });
    const row = screen.getByTestId('rank-item-9');
    expect(within(row).getByText(name)).toHaveAttribute('title', name);
    expect(within(row).getByText(value)).toHaveAttribute('title', value);
    expect(row.querySelector('script')).toBeNull();
    await userEvent.hover(row);
    const tooltip = await screen.findByRole('tooltip');
    expect(tooltip).toHaveTextContent(name);
    expect(tooltip).toHaveTextContent(value);
  });

  it('renders the optional caliber tooltip trigger and hint when provided', () => {
    renderCard({ tooltip: '统计窗口内最近一次进入完成节点的工单数', hint: '按窗口内已完成工单数降序' });

    expect(screen.getByRole('img', { name: '统计窗口内最近一次进入完成节点的工单数' })).toBeInTheDocument();
    expect(screen.getByText('按窗口内已完成工单数降序')).toBeInTheDocument();
  });

  it('scales bar widths against the largest value in the card', () => {
    renderCard({
      entries: [
        { id: 1, name: '空间一', value: '100', num: 100 },
        { id: 2, name: '空间二', value: '25', num: 25 },
        { id: 3, name: '空间三', value: '0', num: 0 },
      ],
      footer: '共 3 个空间纳入统计（含 0 单）',
    });

    const widths = screen.getAllByTestId(/^rank-item-/).map(
      row => row.querySelector<HTMLElement>('.space-dashboard-rank-fill')?.style.width,
    );
    expect(widths[0]).toBe('100%');
    expect(widths[1]).toBe('25%');
    expect(widths[2]).toBe('0%');
  });

  it('keeps every bar at zero width when all values are zero or missing', () => {
    renderCard({ entries: [{ id: 1, name: '空间一', value: '0' }, { id: 2, name: '空间二', value: '0', num: 0 }], footer: '共 2 个空间纳入统计（含 0 单）' });

    for (const row of screen.getAllByTestId(/^rank-item-/)) {
      expect(row.querySelector<HTMLElement>('.space-dashboard-rank-fill')?.style.width).toBe('0%');
    }
  });

  it('marks the bottom-rank card with the low tone for the neutral bar colour', () => {
    renderCard({ entries: [{ id: 9, name: '数据中台', value: '1,234', num: 1234 }], footer: '共 1 个空间纳入统计（含 0 单）', tone: 'low' });

    expect(screen.getByTestId('rank').closest('.space-dashboard-rank--low')).not.toBeNull();
  });
});
