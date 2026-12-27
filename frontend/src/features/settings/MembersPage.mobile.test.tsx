import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter } from 'react-router-dom';
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { mockRoles } from '@/test/mocks/workspaceRoles';
import { server } from '@/test/mocks/server';
import { useAuthStore } from '@/shared/auth/store';
import { MembersPage } from './MembersPage';

vi.mock('@/shared/layout/DisplayModeProvider', () => ({ useDisplayMode: () => ({ isMobile: true }) }));

const mockMembers = [
  {
    userId: 1,
    username: 'admin',
    email: 'admin@co.com',
    nickname: '管理员',
    accessLevel: 'ADMIN',
    roleId: 13, roleCode: 'ADMIN', roleName: null, readOnlyDomains: [],
    identityTags: ['需求管理员'],
    joinedAt: '2026-07-01',
    owner: true,
  },
  {
    userId: 2,
    username: 'dev1',
    email: 'dev1@co.com',
    nickname: '开发者',
    accessLevel: 'READ_WRITE',
    roleId: 12, roleCode: 'READ_WRITE', roleName: null, readOnlyDomains: [],
    identityTags: ['澄清员', '开发'],
    joinedAt: '2026-07-05',
    owner: false,
  },
];

beforeEach(() => {
  useAuthStore.getState().clear();
  useAuthStore.getState().setUser({
    id: 1,
    username: 'admin',
    email: 'admin@co.com',
    nickname: '管理员',
  });
  // Membership starts read-only so the test can observe the membership query switching it to ADMIN.
  useAuthStore.getState().setCurrentWorkspace(
    { id: 7, name: '测试工作空间', description: '' },
    'READ_ONLY',
  );
  server.use(
    http.get('/api/workspaces/current/roles', () => HttpResponse.json({ success: true, code: '0', data: mockRoles })),
    http.get('/api/workspaces/current/members', () => HttpResponse.json({
      success: true, code: '0', message: '', data: mockMembers, traceId: null,
    })),
    http.get('/api/workspaces/current/membership', () => HttpResponse.json({
      success: true,
      code: '0',
      message: '',
      data: mockMembers[0],
      traceId: null,
    })),
    http.get('/api/workspaces/current/access-requests', () => HttpResponse.json({
      success: true, code: '0', message: '', data: [], traceId: null,
    })),
  );
});

function renderPage(initialEntry = '/settings/members?tab=members') {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  });
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter initialEntries={[initialEntry]}>
        <MembersPage />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

async function waitForAdminMembership() {
  await waitFor(() => expect(useAuthStore.getState().accessLevel).toBe('ADMIN'));
}

describe('MembersPage mobile', () => {
  it('opens member details from the mobile name button and closes the drawer', async () => {
    const user = userEvent.setup();
    renderPage();
    const nameButton = await screen.findByRole('button', { name: '开发者' });
    await waitForAdminMembership();

    await user.click(nameButton);
    const drawer = await screen.findByRole('dialog');
    expect(within(drawer).getByText('dev1@co.com')).toBeInTheDocument();

    await user.click(within(drawer).getByRole('button', { name: '关闭' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  });

  it('opens member details when an inert mobile table row is clicked', async () => {
    renderPage();
    await waitForAdminMembership();
    const roleCellText = await screen.findByText('读写者');

    fireEvent.click(roleCellText);

    const drawer = await screen.findByRole('dialog');
    expect(within(drawer).getByText('dev1@co.com')).toBeInTheDocument();
  });

  it('opens the functional roles tab entry and returns to the mobile directory', async () => {
    renderPage('/settings/members');
    await waitForAdminMembership();
    fireEvent.click(screen.getByRole('button', { name: /^角色/ }));

    expect(await screen.findByText('读写者')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: '返回' }));

    expect(await screen.findByText('内置角色与自定义权限')).toBeInTheDocument();
  });

  it('starts owner transfer from the owner details drawer for admins', async () => {
    const user = userEvent.setup();
    renderPage();
    const ownerButton = await screen.findByRole('button', { name: '管理员' });
    await waitForAdminMembership();

    await user.click(ownerButton);
    const drawer = await screen.findByRole('dialog');
    await user.click(within(drawer).getByRole('button', { name: /移交 Owner/ }));

    expect(await screen.findByRole('dialog', { name: '移交工作空间 Owner' })).toBeInTheDocument();
    await waitFor(() => expect(screen.queryByText('admin@co.com')).not.toBeInTheDocument());
  });
});
