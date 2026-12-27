import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { AuditLogPageV2 } from './AuditLogPageV2';

vi.mock('@/shared/layout/DisplayModeProvider', () => ({ useDisplayMode: () => ({ isMobile: true }) }));

const ok = (data: unknown) => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data });

function LocationProbe() {
  return <span data-testid="location-path">{useLocation().pathname}</span>;
}

describe('AuditLogPageV2 mobile', () => {
  beforeEach(() => {
    window.localStorage.clear();
    server.use(
      http.get('/api/audit-logs', () => ok([])),
      http.get('/api/audit-logs/count', () => ok(0)),
    );
  });

  it('navigates to settings from the mobile back button', async () => {
    const user = userEvent.setup();
    const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    render(
      <QueryClientProvider client={client}>
        <MemoryRouter initialEntries={['/audit-logs']}>
          <AuditLogPageV2 />
          <LocationProbe />
        </MemoryRouter>
      </QueryClientProvider>,
    );

    expect(await screen.findByRole('heading', { name: '审计日志' })).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: '返回' }));
    await waitFor(() => expect(screen.getByTestId('location-path').textContent).toBe('/settings'));
  });
});
