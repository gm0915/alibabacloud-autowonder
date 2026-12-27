import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { i18n } from '@/shared/i18n';
import { SsoConfigPanel } from './SsoConfigPanel';
import { DEFAULT_BRANDING } from './brandingApi';

function ok<T>(data: T) {
  return { success: true, code: '0', message: '', traceId: null, data };
}

function LocationProbe() {
  const location = useLocation();
  return <output data-testid="page-location">{location.pathname}{location.search}</output>;
}

function renderPanel() {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const branding = { ...DEFAULT_BRANDING, canManage: true };
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter initialEntries={['/workspaces/branding']}>
        <LocationProbe />
        <Routes>
          <Route path="/workspaces/branding" element={<SsoConfigPanel branding={branding} />} />
          <Route path="/workspaces/branding/login-config" element={<div>login configuration page</div>} />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

describe('SsoConfigPanel login configuration navigation', () => {
  beforeEach(async () => {
    document.body.innerHTML = '';
    vi.restoreAllMocks();
    await i18n.changeLanguage('zh-CN');
    server.use(
      http.get('/api/platform/federation/idps', () => HttpResponse.json(ok([]))),
      http.get('/api/platform/federation/connections', () => HttpResponse.json(ok([]))),
    );
  });

  afterEach(async () => {
    await i18n.changeLanguage('zh-CN');
  });

  it('navigates to the login configuration page from the toolbar shortcut click', async () => {
    renderPanel();

    const loginConfig = await screen.findByRole('link', { name: '登录配置' });
    expect(loginConfig).toHaveAttribute('href', '/workspaces/branding/login-config');

    await userEvent.click(loginConfig);

    await waitFor(() => expect(screen.getByTestId('page-location'))
      .toHaveTextContent('/workspaces/branding/login-config'));
    expect(screen.getByText('login configuration page')).toBeInTheDocument();
  });
});
