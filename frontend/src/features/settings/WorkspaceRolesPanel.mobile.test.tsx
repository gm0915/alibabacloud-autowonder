import { Fragment, StrictMode } from 'react';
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
describe('mobile role management v003', () => {
  it('groups roles and keeps read-only viewers out of write actions', async () => {
    mount(false);
    fireEvent.click(await screen.findByText('交付协作 / Delivery'));
    expect(screen.getByText('28 项读写')).toBeInTheDocument();
    expect(screen.getByText('内置角色')).toBeInTheDocument();
    expect(screen.getByText('自定义角色')).toBeInTheDocument();
    expect(screen.queryByText('新建角色')).toBeNull();
    const editor = within(await screen.findByRole('dialog'));
    expect(editor.getByRole('combobox')).not.toBeDisabled();
    expect(editor.queryByText('保存')).toBeNull();
    expect(editor.queryByText('删除角色')).toBeNull();
  });
  it('requires confirmation before updating a bound built-in role and sends its version', async () => {
    const saved = vi.fn();
    server.use(http.put('/api/workspaces/current/roles/12', async ({ request }) => {
      saved(await request.json());
      return ok(mockRoles[1]);
    }));
    mount();
    fireEvent.click(await screen.findByText('读写者'));
    const editor = within(await screen.findByRole('dialog'));
    fireEvent.click(editor.getByText('全组只读'));
    expect(editor.getByText('8 项只读 · 21 项读写')).toBeInTheDocument();
    fireEvent.click(editor.getByText('保存'));
    expect(await screen.findByText(/修改将对已绑定的 1 名成员生效/)).toBeInTheDocument();
    expect(saved).not.toHaveBeenCalled();
    fireEvent.click(document.querySelector('.aw-mobile-role-confirm .ant-btn-primary')!);
    await waitFor(() => expect(saved).toHaveBeenCalledWith({ version: 0, readOnlyDomains: expect.arrayContaining(['WORKITEM', 'PRD']) }));
  });
  it('validates duplicate names on creation and keeps drafts on cancelled discard', async () => {
    mount();
    await screen.findByText('读写者');
    fireEvent.click(screen.getByText('新建角色'));
    const editor = within(await screen.findByRole('dialog'));
    fireEvent.change(editor.getByRole('textbox'), { target: { value: '读写者' } });
    fireEvent.click(editor.getByText('保存'));
    expect(await screen.findByText('该角色名称已存在')).toBeInTheDocument();
    fireEvent.click(editor.getByRole('button', { name: '返回' }));
    const cancel = await screen.findByText(/放弃未保存的修改/);
    fireEvent.click(within(cancel.closest<HTMLElement>('[role=dialog]')!).getByRole('button', { name: /取\s*消/ }));
    expect(editor.getByRole('textbox')).toHaveValue('读写者');
  });
  it('clears the previous custom role when opening a new editor', async () => {
    mount();
    fireEvent.click(await screen.findByText('交付协作 / Delivery'));
    const editor = within(await screen.findByRole('dialog'));
    expect(editor.getByRole('textbox')).toHaveValue('交付协作 / Delivery');
    fireEvent.click(editor.getByRole('button', { name: '返回' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    fireEvent.click(screen.getByText('新建角色'));
    expect(within(await screen.findByRole('dialog')).getByRole('textbox')).toHaveValue('');
  });
  it.each([true, false])('prefills custom names across edits and leaves creation empty (strict=%s)', async (strict) => {
    const Wrapper = strict ? StrictMode : Fragment;
    const second = { ...mockRoles[3], id: 15, name: '需求评审', memberCount: 2 };
    server.use(http.get('/api/workspaces/current/roles', () => ok([...mockRoles, second])));
    const client = new QueryClient();
    render(
      <Wrapper>
        <QueryClientProvider client={client}><WorkspaceRolesPanel isAdmin /></QueryClientProvider>
      </Wrapper>,
    );
    for (const name of ['需求评审', '交付协作 / Delivery', '新建角色', '需求评审']) {
      fireEvent.click(await screen.findByText(name));
      const editor = within(await screen.findByRole('dialog'));
      expect(editor.getByRole('textbox')).toHaveValue(name === '新建角色' ? '' : name);
      fireEvent.click(editor.getByRole('button', { name: '返回' }));
      await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    }
  });
});
