import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { cleanup, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { http, HttpResponse } from 'msw';
import { afterEach, expect, it, vi } from 'vitest';
import { i18n } from '@/shared/i18n';
import { server } from '@/test/mocks/server';
import OverviewPanel from './OverviewPanel';
import type { OverviewData } from './api';

vi.mock('@/shared/layout/DisplayModeProvider', () => ({ useDisplayMode: () => ({ isMobile: true }) }));

const overview: OverviewData = {
  kpi: {
    todayCreatedWorkitems: 5,
    runningWorkitems: 7,
    todayCompletedTasks: 3,
    weekCompletedTasks: 21,
  },
  inventory: {
    byLifecycle: { init: 1, inProgress: 2, done: 3, canceled: 4 },
    byType: { req: 6, bug: 2, task: 2 },
  },
  generatedAt: '2026-10-13T04:05:06Z',
};

const ok = (value: unknown) => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: value });

function renderPanel() {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={queryClient}>
      <OverviewPanel />
    </QueryClientProvider>,
  );
}

afterEach(cleanup);

it('refetches the overview snapshot from the mobile refresh button', async () => {
  const requests: string[] = [];
  server.use(http.get('/api/dashboard/overview', ({ request }) => {
    requests.push(new URL(request.url).pathname);
    return ok(overview);
  }));
  const user = userEvent.setup();
  renderPanel();
  expect(await screen.findByText('正在运行')).toBeInTheDocument();
  await waitFor(() => expect(requests).toHaveLength(1));

  await user.click(screen.getByRole('button', { name: i18n.t('insights:overview.refresh') }));
  await waitFor(() => expect(requests).toHaveLength(2));
});
