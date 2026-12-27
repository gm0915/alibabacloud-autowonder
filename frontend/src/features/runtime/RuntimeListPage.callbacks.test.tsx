import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { useAuthStore } from '@/shared/auth/store';
import * as refresh from './useRuntimeRefresh';
import { RuntimeListPage } from './RuntimeListPage';

const display = vi.hoisted(() => ({ isMobile: false }));
vi.mock('@/shared/layout/DisplayModeProvider', () => ({ useDisplayMode: () => display }));

const ok = (data: unknown) => HttpResponse.json({ success: true, code: '0', message: '', data });
const instance = {
  runtimeInstanceId: '1',
  installationId: 'inst-1',
  displayName: 'Alpha',
  lifecycleState: 'READY',
  admissionState: 'OPEN',
  managerOnline: true,
  observedRelease: '1.0.0',
  desiredRelease: '1.0.0',
  desiredRevision: '1',
  observedRevision: '1',
  lastSeen: null,
  hostname: 'host-1',
};

function LocationProbe() {
  const location = useLocation();
  return <output data-testid="location">{location.pathname}</output>;
}

function renderList() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={['/runtimes']}>
        <Routes>
          <Route path="/runtimes" element={<RuntimeListPage />} />
          <Route path="/runtimes/:id" element={<div>runtime-detail</div>} />
        </Routes>
        <LocationProbe />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

describe('RuntimeListPage callbacks', () => {
  beforeEach(() => {
    display.isMobile = false;
    vi.spyOn(refresh, 'useRuntimeRefresh').mockReturnValue(() => Infinity);
    useAuthStore.getState().clear();
    useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'Space', description: '' }, 'ADMIN');
    server.use(http.get('/api/runtime-instances/installation-contract', () => ok({
      newManagedInstall: { enabled: false, reason: 'INSTALLER_NOT_AVAILABLE' },
    })));
  });

  afterEach(() => {
    vi.restoreAllMocks();
    display.isMobile = false;
  });

  it('navigates to the runtime detail when an inert mobile row area is opened', async () => {
    display.isMobile = true;
    server.use(http.get('/api/runtime-instances', () => ok([{
      ...instance,
      runtimeInstanceId: '9',
      installationId: 'inst-9',
      displayName: 'Alpha',
      hostname: 'host-9',
    }])));
    renderList();
    fireEvent.click(await screen.findByText('host-9'));
    expect(await screen.findByText('runtime-detail')).toBeInTheDocument();
    expect(screen.getByTestId('location')).toHaveTextContent('/runtimes/9');
  });

  it('pages the list forward using the 100th runtime cursor and back to the first page', async () => {
    const reads: string[] = [];
    const firstPage = Array.from({ length: 100 }, (_, index) => ({
      ...instance,
      runtimeInstanceId: String(index + 1),
      installationId: `inst-${index + 1}`,
      displayName: `Runtime ${index + 1}`,
      hostname: `host-${index + 1}`,
    }));
    const secondPage = [{
      ...instance,
      runtimeInstanceId: '101',
      installationId: 'inst-101',
      displayName: 'Runtime 101',
      hostname: 'host-101',
    }];
    server.use(http.get('/api/runtime-instances', ({ request }) => {
      const afterId = new URL(request.url).searchParams.get('afterId') ?? '0';
      reads.push(afterId);
      return ok(afterId === '100' ? secondPage : firstPage);
    }));
    renderList();
    const user = userEvent.setup();
    expect(await screen.findByText('Runtime 1')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '上一页' })).toBeDisabled();
    expect(screen.getByRole('button', { name: '下一页' })).toBeEnabled();

    await user.click(screen.getByRole('button', { name: '下一页' }));
    expect(await screen.findByText('Runtime 101')).toBeInTheDocument();
    expect(reads).toContain('100');
    expect(screen.getByRole('button', { name: '上一页' })).toBeEnabled();
    expect(screen.getByRole('button', { name: '下一页' })).toBeDisabled();

    await user.click(screen.getByRole('button', { name: '上一页' }));
    expect(await screen.findByText('Runtime 1')).toBeInTheDocument();
    expect(screen.queryByText('Runtime 101')).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: '上一页' })).toBeDisabled();
  }, 20_000);
});
