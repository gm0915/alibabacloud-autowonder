import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { createMemoryRouter, RouterProvider } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { message, Modal } from 'antd';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { useAuthStore } from '@/shared/auth/store';
import { SettingsPage } from './SettingsPage';

vi.mock('@/shared/layout/DisplayModeProvider', () => ({ useDisplayMode: () => ({ isMobile: true }) }));

type NotifySavePayload = { items: Array<{ key: string; valueJson: string; secret: boolean }> };

function apiOk<T>(data: T) {
  return { success: true, code: '0', message: '', traceId: null, data };
}

let notifySaveBody: NotifySavePayload | undefined;

beforeEach(() => {
  notifySaveBody = undefined;
  useAuthStore.getState().clear();
  useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'O', description: '' }, 'ADMIN');
  server.use(
    http.get('/api/platform/im-channels', () => HttpResponse.json(apiOk([{ provider: 'DINGTALK', selected: true }]))),
    http.get('/api/notifications/prefs', () => HttpResponse.json(apiOk([
      { type: 'WORKITEM_ASSIGNED', inApp: true, dingtalk: false },
    ]))),
    http.get('/api/settings/NOTIFY', () => HttpResponse.json(apiOk([
      { key: 'dingtalk_enabled', valueJson: 'true', secret: false },
    ]))),
    http.put('/api/notifications/prefs', () => HttpResponse.json(apiOk(null))),
    http.put('/api/settings/NOTIFY', async ({ request }) => {
      notifySaveBody = await request.json() as NotifySavePayload;
      return HttpResponse.json(apiOk(null));
    }),
  );
});

afterEach(() => {
  vi.restoreAllMocks();
  Modal.destroyAll();
  message.destroy();
});

function renderPage(initialEntry = '/settings?tab=NOTIFY') {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  });
  const router = createMemoryRouter(
    [{ path: '/settings', element: <SettingsPage /> }],
    { initialEntries: [initialEntry] },
  );
  render(
    <QueryClientProvider client={queryClient}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  );
  return router;
}

describe('SettingsPage mobile editor', () => {
  it('renders the notify switch from form values and saves its toggled boolean', async () => {
    const success = vi.spyOn(message, 'success');
    const user = userEvent.setup();
    const router = renderPage();

    const toggle = await screen.findByRole('switch', { name: '启用钉钉通知' });
    await waitFor(() => expect(toggle).toHaveAttribute('aria-checked', 'true'));

    await user.click(toggle);
    await waitFor(() => expect(toggle).toHaveAttribute('aria-checked', 'false'));
    await user.click(screen.getByRole('button', { name: /保存通知配置/ }));

    await waitFor(() => expect(success).toHaveBeenCalledWith('通知配置已保存'));
    expect(notifySaveBody?.items).toEqual([
      expect.objectContaining({ key: 'dingtalk_enabled', valueJson: 'false', secret: false }),
    ]);

    // A successful save clears the dirty flag, so cancel leaves without a discard prompt.
    await user.click(screen.getByRole('button', { name: /取\s*消/ }));
    await waitFor(() => expect(router.state.location.search).toBe(''));
    expect(screen.queryByText('放弃未保存的修改？')).not.toBeInTheDocument();
  });

  it('tracks mobile form changes and asks before cancelling a dirty form', async () => {
    const user = userEvent.setup();
    const router = renderPage();

    const toggle = await screen.findByRole('switch', { name: '启用钉钉通知' });
    await user.click(toggle);
    await user.click(screen.getByRole('button', { name: /取\s*消/ }));

    expect((await screen.findAllByText('放弃未保存的修改？')).length).toBeGreaterThan(0);
    expect(router.state.location.search).toBe('?tab=NOTIFY');
  });

  it('no longer shows the working hours entry in the mobile settings menu', async () => {
    renderPage('/settings');
    expect(await screen.findByText('AI 配置')).toBeInTheDocument();
    expect(screen.queryByText('工作时段与全量重算')).not.toBeInTheDocument();
  });
});
