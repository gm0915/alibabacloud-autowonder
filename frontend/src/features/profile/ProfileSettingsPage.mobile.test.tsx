import { beforeEach, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { createMemoryRouter, RouterProvider } from 'react-router-dom';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { useAuthStore } from '@/shared/auth/store';
import { ProfileSettingsPage } from './ProfileSettingsPage';

vi.mock('@/shared/layout/DisplayModeProvider', () => ({ useDisplayMode: () => ({ isMobile: true }) }));

beforeEach(() => {
  server.use(
    http.get('/api/users/me/im-identities', () => HttpResponse.json({ success: true, data: [] })),
    http.get('/api/users/me/profile', () => HttpResponse.json({
      success: true,
      data: { id: 1, username: 'demo', nickname: 'Example', email: 'demo@example.test' },
    })),
  );
});

it('opens basic via an explicit tab, preserves drafts and returns to the six-section directory', async () => {
  const router = createMemoryRouter([{ path: '/profile/settings', element: <ProfileSettingsPage /> }], {
    initialEntries: ['/profile/settings?source=test'],
  });
  render(<QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
    <RouterProvider router={router} />
  </QueryClientProvider>);
  expect(screen.getByRole('heading', { name: '个人设置' })).toBeVisible();
  expect(document.querySelectorAll('.ms-list > button')).toHaveLength(6);
  expect(screen.queryByRole('textbox', { name: '昵称' })).toBeNull();
  await userEvent.click(screen.getByRole('button', { name: /基本信息/ }));
  expect(router.state.location.search).toBe('?source=test&tab=basic');
  await waitFor(() => expect(screen.getByLabelText('昵称')).toHaveValue('Example'));
  fireEvent.change(screen.getByLabelText('昵称'), { target: { value: 'Example draft' } });
  await userEvent.click(screen.getByRole('button', { name: '返回' }));
  expect(router.state.location.search).toBe('?source=test');
  await userEvent.click(screen.getByRole('button', { name: /基本信息/ }));
  expect(screen.getByLabelText('昵称')).toHaveValue('Example draft');
});

it('navigates from the mobile menu back to the account settings page', async () => {
  useAuthStore.getState().setTokens('test-access', 'test-refresh');
  useAuthStore.getState().setCurrentWorkspace({ id: 1, name: '星云工坊', description: '' }, 'ADMIN');
  try {
    const router = createMemoryRouter([
      { path: '/profile/settings', element: <ProfileSettingsPage /> },
      { path: '/settings', element: <span>settings landing</span> },
    ], { initialEntries: ['/profile/settings'] });
    render(<QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <RouterProvider router={router} />
    </QueryClientProvider>);
    expect(await screen.findByRole('heading', { name: '个人设置' })).toBeVisible();
    expect(document.querySelector('.ms-menu')).not.toBeNull();
    await userEvent.click(screen.getByRole('button', { name: '返回' }));
    await waitFor(() => expect(router.state.location.pathname).toBe('/settings'));
    expect(await screen.findByText('settings landing')).toBeVisible();
  } finally {
    useAuthStore.getState().clear();
  }
});

it('opens the MCP guide subview directly from the URL on mobile and returns to the settings directory', async () => {
  server.use(
    http.get('/api/mcp/tokens', () => HttpResponse.json({ success: true, data: [] })),
    http.get('/api/mcp/tokens/tools', () => HttpResponse.json({ success: true, data: [] })),
  );
  const router = createMemoryRouter([{ path: '/profile/settings', element: <ProfileSettingsPage /> }], {
    initialEntries: ['/profile/settings?tab=mcp&view=guide'],
  });
  render(<QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
    <RouterProvider router={router} />
  </QueryClientProvider>);

  expect(await screen.findByRole('link', { name: '下载 SKILL' })).toBeInTheDocument();
  expect(screen.getByRole('heading', { name: 'MCP 令牌' })).toBeVisible();
  await userEvent.click(screen.getByRole('button', { name: '返回' }));
  expect(await screen.findByRole('heading', { name: '个人设置' })).toBeVisible();
});
