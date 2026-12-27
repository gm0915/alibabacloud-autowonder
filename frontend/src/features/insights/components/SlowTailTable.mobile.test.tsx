import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, waitFor, within } from '@testing-library/react';
import { i18n } from '@/shared/i18n';
import { useHumanAgentSlowTail } from '../hooks';
import { SlowTailTable } from './SlowTailTable';

vi.mock('../hooks', () => ({ useHumanAgentSlowTail: vi.fn() }));
vi.mock('@/shared/layout/DisplayModeProvider', () => ({ useDisplayMode: () => ({ isMobile: true }) }));

const items = [
  { workitemId: 9, title: '慢尾工单甲', completedAt: '2026-12-14T09:00:00Z', totalDurationSeconds: 3600, humanDurationSeconds: 1800, agentDurationSeconds: 1800 },
  { workitemId: 10, title: '慢尾工单乙', completedAt: '2026-12-13T09:00:00Z', totalDurationSeconds: 1800, humanDurationSeconds: 600, agentDurationSeconds: 1200 },
];

beforeEach(() => {
  vi.mocked(useHumanAgentSlowTail).mockReturnValue({
    data: { items },
    isLoading: false,
    isError: false,
    refetch: vi.fn(),
  } as unknown as ReturnType<typeof useHumanAgentSlowTail>);
});
afterEach(cleanup);

it('opens the mobile slow-tail breakdown drawer and closes it through its close control', async () => {
  render(<SlowTailTable startDate="2026-12-01" endDate="2026-12-14" workType="ALL" />);
  const ranks = document.querySelectorAll<HTMLButtonElement>('.mi-rank');
  expect(ranks).toHaveLength(2);

  fireEvent.click(ranks[0]);
  const drawer = await waitFor(() => {
    const element = document.querySelector<HTMLElement>('.ant-drawer-open');
    expect(element).not.toBeNull();
    return element!;
  });
  expect(within(drawer).getByText('慢尾工单甲')).toBeInTheDocument();
  expect(within(drawer).getByText(i18n.t('insights:series.human'))).toBeInTheDocument();
  expect(within(drawer).getByRole('link')).toHaveAttribute('href', '/workitems/9');

  const close = drawer.querySelector<HTMLElement>('.ant-drawer-close');
  expect(close).not.toBeNull();
  fireEvent.click(close!);
  await waitFor(() => expect(document.querySelector('.ant-drawer-open')).toBeNull());
  expect(document.querySelector('.mi-facts')).toBeNull();
});
