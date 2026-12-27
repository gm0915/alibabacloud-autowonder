import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { server } from '@/test/mocks/server';
import { mockRoles } from '@/test/mocks/workspaceRoles';
import { useAuthStore } from '@/shared/auth/store';
import { WorkspaceRolesPanel } from './WorkspaceRolesPanel';

vi.mock('@/shared/layout/DisplayModeProvider', () => ({ useDisplayMode: () => ({ isMobile: true }) }));

const ok = (data: unknown) => HttpResponse.json({ success: true, code: '0', data });

beforeEach(() => {
  useAuthStore.getState().clear();
  useAuthStore.getState().setCurrentWorkspace({ id: 7, name: 'O', description: '' }, 'ADMIN');
  server.use(http.get('/api/workspaces/current/roles', () => ok(mockRoles)));
});

function mount(isAdmin = true) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } });
  render(<QueryClientProvider client={client}><WorkspaceRolesPanel isAdmin={isAdmin} /></QueryClientProvider>);
}

describe('WorkspaceRolesPanel mobile actions', () => {
  it('opens the role info sheet and closes it from the drawer close control', async () => {
    mount();
    await screen.findByText('读写者');

    fireEvent.click(screen.getByRole('button', { name: '角色说明' }));
    expect(await screen.findByText(/只读只能查看/)).toBeInTheDocument();
    const sheet = document.querySelector('.aw-mobile-role-sheet') as HTMLElement | null;
    expect(sheet).not.toBeNull();

    fireEvent.click(within(sheet!).getByRole('button', { name: '关闭' }));
    await waitFor(() => expect(screen.queryByText(/只读只能查看/)).toBeNull());
  });

  it('refetches roles when the mobile error retry button is clicked', async () => {
    let requests = 0;
    server.use(http.get('/api/workspaces/current/roles', () => {
      requests += 1;
      return requests === 1
        ? HttpResponse.json({ success: false, code: '500', message: 'boom' }, { status: 500 })
        : ok(mockRoles);
    }));
    mount();

    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('角色加载失败');
    fireEvent.click(within(alert).getByRole('button', { name: /重\s*试/ }));

    expect(await screen.findByText('读写者')).toBeInTheDocument();
    expect(requests).toBeGreaterThanOrEqual(2);
  });

  it('opens the delete confirmation sheet from the custom role editor', async () => {
    mount();
    fireEvent.click(await screen.findByText('交付协作 / Delivery'));
    const editor = within(await screen.findByRole('dialog'));

    fireEvent.click(editor.getByRole('button', { name: '删除角色' }));
    expect(await screen.findByText('确定删除角色「交付协作 / Delivery」？')).toBeInTheDocument();
  });
});
