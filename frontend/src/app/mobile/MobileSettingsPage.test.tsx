import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { i18n } from '@/shared/i18n';
import { useAuthStore } from '@/shared/auth/store';
import { AdaptiveSettingsPage } from './MobileSettingsPage';

vi.mock('@/shared/layout/DisplayModeProvider', () => ({ useDisplayMode: () => ({ isMobile: true }) }));

function LocationProbe() {
  return <output data-testid="location-probe">{useLocation().pathname}{useLocation().search}</output>;
}

function renderAdaptive(initialEntry: string) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[initialEntry]}>
        <Routes>
          <Route path="/settings" element={<><AdaptiveSettingsPage /><LocationProbe /></>} />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

beforeEach(() => {
  useAuthStore.getState().clear();
});

afterEach(cleanup);

describe('AdaptiveSettingsPage mobile sections', () => {
  it('renders the mobile settings index by default', async () => {
    renderAdaptive('/settings');

    expect(screen.getByRole('heading', { name: i18n.t('mobile:navigation.settings') })).toBeInTheDocument();
    expect(await screen.findByRole('searchbox', { name: i18n.t('mobile:settings.search') })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: i18n.t('mobile:settings.preferences') }))
      .toHaveAttribute('href', '/settings?section=preferences');
    expect(screen.getByTestId('location-probe')).toHaveTextContent('/settings');
  });

  it('renders preferences and returns to the settings index from the back button', async () => {
    renderAdaptive('/settings?section=preferences');

    expect(screen.getByRole('heading', { name: i18n.t('mobile:settings.preferences') })).toBeInTheDocument();
    expect(screen.getByRole('combobox', { name: i18n.t('mobile:settings.language') })).toBeInTheDocument();
    expect(screen.queryByRole('searchbox', { name: i18n.t('mobile:settings.search') })).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: i18n.t('mobile:details.back') }));

    await waitFor(() => expect(screen.getByTestId('location-probe')).toHaveTextContent(/^\/settings$/));
    expect(await screen.findByRole('searchbox', { name: i18n.t('mobile:settings.search') })).toBeInTheDocument();
    expect(screen.queryByRole('heading', { name: i18n.t('mobile:settings.preferences') })).not.toBeInTheDocument();
  });

  it('saves preferences and returns to the settings index', async () => {
    renderAdaptive('/settings?section=preferences');

    expect(screen.getByRole('heading', { name: i18n.t('mobile:settings.preferences') })).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /^保\s*存$/ }));

    await waitFor(() => expect(screen.getByTestId('location-probe')).toHaveTextContent(/^\/settings$/));
    expect(await screen.findByRole('searchbox', { name: i18n.t('mobile:settings.search') })).toBeInTheDocument();
  });
});
