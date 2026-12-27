import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { createMemoryRouter, RouterProvider } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { useAuthStore } from '@/shared/auth/store';
import { MobileAccountHeading } from './MobileAccountHeading';

vi.mock('@/shared/layout/DisplayModeProvider', () => ({ useDisplayMode: () => ({ isMobile: true }) }));

describe('MobileAccountHeading', () => {
  beforeEach(() => {
    useAuthStore.getState().clear();
    useAuthStore.getState().setTokens('access-token', 'refresh-token');
    useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'Workspace', description: '' }, 'ADMIN');
  });

  it('renders the workspace back heading and navigates to settings from back', async () => {
    const user = userEvent.setup();
    const router = createMemoryRouter([
      {
        path: '/account',
        element: (
          <MobileAccountHeading title="账户设置" fallback={<h1>fallback</h1>}>
            <span>account content</span>
          </MobileAccountHeading>
        ),
      },
      { path: '/settings', element: <div>settings page</div> },
    ], { initialEntries: ['/account'] });
    render(<RouterProvider router={router} />);

    expect(screen.getByRole('heading', { name: '账户设置' })).toBeInTheDocument();
    expect(screen.getByText('account content')).toBeInTheDocument();
    expect(screen.queryByRole('heading', { name: 'fallback' })).not.toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: '返回' }));
    await waitFor(() => expect(router.state.location.pathname).toBe('/settings'));
    expect(screen.getByText('settings page')).toBeInTheDocument();
  });
});
