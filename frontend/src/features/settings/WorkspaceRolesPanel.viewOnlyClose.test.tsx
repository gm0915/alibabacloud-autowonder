import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, it } from 'vitest';
import { server } from '@/test/mocks/server';
import { mockRoles } from '@/test/mocks/workspaceRoles';
import { useAuthStore } from '@/shared/auth/store';
import { WorkspaceRolesPanel } from './WorkspaceRolesPanel';

const ok = (data: unknown) => HttpResponse.json({ success: true, code: '0', data });

beforeEach(() => {
  useAuthStore.getState().clear();
  useAuthStore.getState().setCurrentWorkspace({ id: 7, name: 'O', description: '' }, 'ADMIN');
  server.use(http.get('/api/workspaces/current/roles', () => ok(mockRoles)));
});

describe('WorkspaceRolesPanel view-only close', () => {
  it('closes the desktop view-only role dialog from its footer close button', async () => {
    const user = userEvent.setup();
    const client = new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } });
    render(<QueryClientProvider client={client}><WorkspaceRolesPanel isAdmin /></QueryClientProvider>);

    const row = (await screen.findByText('只读者')).closest('tr')!;
    await user.click(within(row).getByRole('button', { name: '查看权限' }));
    const dialog = screen.getByRole('dialog');
    // The header close icon and the footer close button share the same label; click the footer action.
    const footerClose = dialog.querySelector<HTMLButtonElement>('.ant-modal-footer button');
    expect(footerClose).not.toBeNull();
    await user.click(footerClose!);

    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  });
});
