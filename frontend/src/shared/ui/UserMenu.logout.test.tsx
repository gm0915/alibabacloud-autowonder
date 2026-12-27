import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { i18n } from '@/shared/i18n';
import { useAuthStore } from '@/shared/auth/store';
import * as auth from '@/features/auth/api';
import * as sso from '@/features/auth/ssoApi';
import { UserMenu } from './UserMenu';
function LogoutProbe() {
  const location = useLocation();
  return (
    <div data-testid="logout-location">
      {location.pathname + location.search}
      {location.state?.enterpriseLogoutIncomplete ? ' incomplete' : ''}
    </div>
  );
}
function renderMenu() {
  return render(
    <QueryClientProvider client={new QueryClient()}>
      <MemoryRouter>
        <UserMenu />
        <LogoutProbe />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}
describe('UserMenu federated sign out', () => {
  beforeEach(async () => {
    vi.restoreAllMocks();
    await i18n.changeLanguage('zh-CN');
    useAuthStore.getState().clear();
    useAuthStore.getState().setTokens('access-token', 'refresh-token');
  });
  it('uses the normal menu action to revoke local sessions and redirect to the IdP logout', async () => {
    const federated = vi
      .spyOn(sso, 'logoutFederatedSession')
      .mockResolvedValue({
        redirectUrl: 'https://identity.example/logout',
        remoteLogoutStatus: 'requested',
      });
    const local = vi.spyOn(auth, 'logout').mockResolvedValue(undefined);
    const navigate = vi
      .spyOn(sso, 'beginSsoLogin')
      .mockImplementation(() => {});
    renderMenu();
    await userEvent.click(screen.getByRole('button'));
    await userEvent.click(await screen.findByText('退出登录'));
    await waitFor(() =>
      expect(navigate).toHaveBeenCalledWith('https://identity.example/logout'),
    );
    expect(federated).toHaveBeenCalledOnce();
    expect(local).toHaveBeenCalledWith('refresh-token');
    expect(useAuthStore.getState().accessToken).toBeNull();
  });
  it.each(['network', 'unavailable'])(
    'completes local sign out and carries the remote status to a non-redirecting login page (%s)',
    async (scenario) => {
      const federated = vi.spyOn(sso, 'logoutFederatedSession');
      if (scenario === 'network')
        federated.mockRejectedValue(new Error('identity logout failed'));
      else
        federated.mockResolvedValue({
          redirectUrl: '/login',
          remoteLogoutStatus: 'unavailable',
        });
      const local = vi.spyOn(auth, 'logout').mockResolvedValue(undefined);
      renderMenu();
      await userEvent.click(screen.getByRole('button'));
      await userEvent.click(await screen.findByText('退出登录'));
      await waitFor(() =>
        expect(screen.getByTestId('logout-location')).toHaveTextContent(
          '/login?local=1 incomplete',
        ),
      );
      expect(local).toHaveBeenCalledWith('refresh-token');
      expect(useAuthStore.getState().accessToken).toBeNull();
    },
  );
});
