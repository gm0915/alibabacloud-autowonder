import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { message } from 'antd';
import { MemoryRouter } from 'react-router-dom';
import { useAuthStore } from '@/shared/auth/store';
import * as displayMode from '@/shared/layout/DisplayModeProvider';
import { i18n } from '@/shared/i18n';
import { ApiError } from '@/shared/types/common';
import { UserManagementPanel } from './UserManagementPanel';
import * as userAdminApi from './userAdminApi';
import type { UserAdminList, UserAdminUser } from './userAdminApi';

function user(overrides: Partial<UserAdminUser> = {}): UserAdminUser {
  return {
    id: 8,
    username: 'bob',
    nickname: '鲍勃',
    email: 'bob@example.com',
    phone: '13800000000',
    status: 'NORMAL',
    isAdmin: false,
    createdAt: '2026-09-01T10:00:00',
    lastLoginAt: null,
    deletedAt: null,
    deletedById: null,
    deletedByName: null,
    editable: true,
    restorable: null,
    ...overrides,
  };
}

function payload(list: UserAdminUser[], overrides: Partial<UserAdminList> = {}): UserAdminList {
  return {
    totalAll: 9,
    total: list.length,
    pageNum: 1,
    pageSize: 20,
    list,
    ...overrides,
  };
}

const ROSTER: UserAdminUser[] = [
  user(),
  user({
    id: 9,
    username: '#deleted-9',
    nickname: '卡罗',
    status: 'DELETED',
    editable: false,
    restorable: true,
    deletedAt: '2026-10-01T09:00:00',
    deletedByName: 'alice',
  }),
  user({
    id: 7,
    username: 'dave',
    nickname: '戴夫',
    status: 'DEACTIVATED',
    isAdmin: true,
    editable: false,
    restorable: false,
  }),
];

function renderPanel(initialEntries: string[] = ['/']) {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  });
  const utils = render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter initialEntries={initialEntries}>
        <UserManagementPanel />
      </MemoryRouter>
    </QueryClientProvider>,
  );
  return { queryClient, ...utils };
}

function stubRelatedReads() {
  vi.spyOn(userAdminApi, 'getUserAdminDetail').mockResolvedValue(user());
  vi.spyOn(userAdminApi, 'listUserAdminWorkspaces').mockResolvedValue([]);
  vi.spyOn(userAdminApi, 'listUserAdminImIdentities').mockResolvedValue([]);
}

describe('UserManagementPanel', () => {
  beforeEach(async () => {
    document.body.innerHTML = '';
    vi.restoreAllMocks();
    // antd 静态 message 会挂独立 root；本文件逐条重建 body，覆盖仪表化下 rc-motion 的
    // 移除与清理存在竞态。统一替换为无副作用桩，断言仍通过同一个 spy 观察调用。
    const messageStub = () => ({} as unknown as ReturnType<typeof message.success>);
    vi.spyOn(message, 'success').mockImplementation(messageStub);
    vi.spyOn(message, 'error').mockImplementation(messageStub);
    vi.spyOn(message, 'warning').mockImplementation(messageStub);
    vi.spyOn(message, 'info').mockImplementation(messageStub);
    await i18n.changeLanguage('zh-CN');
    useAuthStore.getState().clear();
    useAuthStore.getState().setTokens('test-access', 'test-refresh');
    useAuthStore.getState().setUser({ id: 1, username: 'alice', nickname: '爱丽丝', email: 'alice@example.com', isAdmin: true });
  });
  afterEach(async () => {
    message.destroy();
    await i18n.changeLanguage('zh-CN');
  });

  it('uses enterprise identity display fields in all users while retaining the platform id for detail actions', async () => {
    const enterprise = { ...user(), username: 'dir_uuid', nickname: '陶飞', email: null,
      displayUsername: 'taofei', displayEmail: 'taofei@example.test', enterpriseIdentity: true };
    vi.spyOn(userAdminApi, 'getUserAdminList').mockResolvedValue(payload([enterprise]));
    stubRelatedReads();
    const detail = vi.mocked(userAdminApi.getUserAdminDetail).mockResolvedValue(enterprise);
    renderPanel();
    const row = (await screen.findByText('陶飞')).closest('tr')!;
    expect(within(row).getByText('taofei')).toBeInTheDocument();
    expect(within(row).getByText('taofei@example.test')).toBeInTheDocument();
    expect(within(row).queryByText('dir_uuid')).not.toBeInTheDocument();
    await userEvent.click(within(row).getByRole('button', { name: '详情' }));
    await waitFor(() => expect(detail).toHaveBeenCalledWith(8));
  });

  it('keeps an explicit enterprise identity display email empty and falls back only for the username', async () => {
    const enterprise = { ...user(), username: 'dir_uuid', nickname: '陶飞', email: 'recovery@example.test',
      displayUsername: null, displayEmail: null, enterpriseIdentity: true };
    vi.spyOn(userAdminApi, 'getUserAdminList').mockResolvedValue(payload([enterprise]));
    renderPanel();
    const row = (await screen.findByText('陶飞')).closest('tr')!;
    expect(within(row).getByText('dir_uuid')).toBeInTheDocument();
    expect(within(row).queryByText('recovery@example.test')).not.toBeInTheDocument();
    const emailColumn = Array.from(screen.getAllByRole('columnheader')).findIndex((cell) => cell.textContent === '邮箱');
    expect(row.children[emailColumn]).toHaveTextContent('—');
  });

  it('sends an enterprise identity display email search unchanged to the management API', async () => {
    const enterprise = { ...user(), username: 'dir_uuid', nickname: '陶飞', email: null,
      displayUsername: 'taofei', displayEmail: 'taofei@example.test', enterpriseIdentity: true };
    const list = vi.spyOn(userAdminApi, 'getUserAdminList').mockResolvedValue(payload([enterprise]));
    renderPanel();
    await screen.findByText('taofei');
    await userEvent.type(screen.getByLabelText('搜索'), 'taofei@example.test{enter}');
    await waitFor(() => expect(list.mock.calls.at(-1)![0]).toMatchObject({ keyword: 'taofei@example.test', page: 1 }));
  });

  it('uses enterprise identity display username for review titles while reviewing by platform id', async () => {
    const target = { ...user(), username: 'dir_uuid', nickname: '陶飞', status: 'PENDING_REVIEW' as const,
      editable: false, displayUsername: 'taofei', displayEmail: null };
    vi.spyOn(userAdminApi, 'getUserAdminList').mockResolvedValue(payload([target]));
    const review = vi.spyOn(userAdminApi, 'reviewUserRegistration').mockResolvedValue(user());
    renderPanel();
    const row = (await screen.findByText('陶飞')).closest('tr')!;
    await userEvent.click(within(row).getByRole('button', { name: '审核' }));
    const dialog = await screen.findByRole('dialog', { name: '审核 taofei' });
    expect(within(dialog).queryByText(/dir_uuid/)).not.toBeInTheDocument();
    await userEvent.click(within(dialog).getByRole('button', { name: /通\s*过/ }));
    await waitFor(() => expect(review).toHaveBeenCalledWith(8, 'APPROVE'));
  });

  it('lists every user with its status, type and only the actions its state allows', async () => {
    const list = vi.spyOn(userAdminApi, 'getUserAdminList').mockResolvedValue(payload(ROSTER));
    renderPanel();

    expect(await screen.findByText('鲍勃')).toBeInTheDocument();
    expect(list.mock.calls[0][0]).toEqual({ keyword: '', status: 'ALL', type: 'ALL', permission: 'ALL', page: 1, size: 20 });
    expect(screen.queryByText(/^全部用户 \d+ 人$/)).not.toBeInTheDocument();
    expect(screen.getByText('筛选结果 3 条')).toBeInTheDocument();

    const normalRow = screen.getByText('鲍勃').closest('tr')!;
    expect(within(normalRow).getByText('正常')).toBeInTheDocument();
    expect(within(normalRow).getByText('普通用户')).toBeInTheDocument();
    expect(within(normalRow).getByRole('button', { name: '删除' })).toBeEnabled();
    expect(within(normalRow).queryByRole('button', { name: '恢复' })).not.toBeInTheDocument();

    // A deleted row keeps its pre-deletion nickname, offers only restore, and never delete.
    const deletedRow = screen.getByText('卡罗').closest('tr')!;
    expect(within(deletedRow).getByText('已删除')).toBeInTheDocument();
    expect(within(deletedRow).getByRole('button', { name: '恢复' })).toBeEnabled();
    expect(within(deletedRow).queryByRole('button', { name: '删除' })).not.toBeInTheDocument();

    const deactivatedRow = screen.getByText('戴夫').closest('tr')!;
    expect(within(deactivatedRow).getByText('已注销')).toBeInTheDocument();
    expect(within(deactivatedRow).getByText('平台管理员')).toBeInTheDocument();
    expect(within(deactivatedRow).queryByRole('button', { name: '删除' })).not.toBeInTheDocument();
    expect(within(deactivatedRow).queryByRole('button', { name: '恢复' })).not.toBeInTheDocument();
  });

  it('drives the list query from the search box, both filters and the reset button', async () => {
    const list = vi.spyOn(userAdminApi, 'getUserAdminList').mockResolvedValue(payload(ROSTER));
    renderPanel();
    await screen.findByText('鲍勃');
    expect(screen.getByText('全部状态')).toBeVisible();
    expect(screen.getByText('全部用户类型')).toBeVisible();

    const search = screen.getByLabelText('搜索');
    await userEvent.type(search, '  car  {enter}');
    await waitFor(() => expect(list.mock.calls.at(-1)![0]).toMatchObject({ keyword: 'car', page: 1 }));

    await userEvent.click(screen.getByRole('combobox', { name: '状态' }));
    await userEvent.click(await screen.findByText('已删除', { selector: '.ant-select-item-option-content' }));
    await waitFor(() => expect(list.mock.calls.at(-1)![0]).toMatchObject({ keyword: 'car', status: 'DELETED', page: 1 }));

    await userEvent.click(screen.getByRole('combobox', { name: '类型' }));
    await userEvent.click(await screen.findByText('平台管理员', { selector: '.ant-select-item-option-content' }));
    await waitFor(() => expect(list.mock.calls.at(-1)![0]).toMatchObject({ status: 'DELETED', type: 'ADMIN', page: 1 }));

    await userEvent.click(screen.getByRole('button', { name: /重置筛选/ }));
    await waitFor(() => expect(list.mock.calls.at(-1)![0]).toEqual({ keyword: '', status: 'ALL', type: 'ALL', permission: 'ALL', page: 1, size: 20 }));
    expect(search).toHaveValue('');
  });

  it('opens the read-only detail drawer from the row action', async () => {
    vi.spyOn(userAdminApi, 'getUserAdminList').mockResolvedValue(payload(ROSTER));
    const detail = vi.spyOn(userAdminApi, 'getUserAdminDetail').mockResolvedValue(user({ id: 9, username: '#deleted-9', nickname: '卡罗', status: 'DELETED', editable: false, restorable: true }));
    const workspaces = vi.spyOn(userAdminApi, 'listUserAdminWorkspaces');
    renderPanel();

    const deletedRow = (await screen.findByText('卡罗')).closest('tr')!;
    await userEvent.click(within(deletedRow).getByRole('button', { name: '详情' }));

    expect(await screen.findByText('用户详情')).toBeInTheDocument();
    await waitFor(() => expect(detail).toHaveBeenCalledWith(9));

    const drawerBody = await waitFor(() => {
      const body = document.querySelector('.ant-drawer-body');
      expect(body).not.toBeNull();
      return body as HTMLElement;
    });
    // The drawer is the only place that renders the read-only hint and the deleted-state
    // placeholder sections, so they scope the assertions away from the list's own buttons.
    expect(await within(drawerBody).findByText('已删除或已注销用户只读，不可编辑、删除或重置密码')).toBeInTheDocument();
    expect(within(drawerBody).getByText('用户已删除，恢复后需重新配置空间权限')).toBeInTheDocument();
    expect(within(drawerBody).getByRole('button', { name: /恢\s*复/ })).toBeEnabled();
    expect(within(drawerBody).getByRole('button', { name: /删\s*除/ })).toBeDisabled();
    // Deleted accounts have no readable membership, so the drawer must not fetch the workspace list.
    expect(workspaces).not.toHaveBeenCalled();
  });

  it('opens the delete confirmation straight from the row action for an editable user', async () => {
    vi.spyOn(userAdminApi, 'getUserAdminList').mockResolvedValue(payload(ROSTER));
    stubRelatedReads();
    renderPanel();

    const normalRow = (await screen.findByText('鲍勃')).closest('tr')!;
    await userEvent.click(within(normalRow).getByRole('button', { name: '删除' }));

    expect(await screen.findByText('删除用户')).toBeInTheDocument();
    const confirm = screen.getByRole('button', { name: '确认删除' });
    expect(confirm).toBeDisabled();
    await userEvent.type(screen.getByRole('textbox', { name: '用户名' }), 'bob');
    expect(confirm).toBeEnabled();
  });

  it('shows the failure alert with the server reason and recovers on retry', async () => {
    const list = vi.spyOn(userAdminApi, 'getUserAdminList')
      .mockRejectedValueOnce(new ApiError('10500', '服务器开小差了', 'trace-1'))
      .mockResolvedValue(payload(ROSTER));
    renderPanel();

    expect(await screen.findByText('用户列表加载失败')).toBeInTheDocument();
    expect(screen.getByText('服务器开小差了')).toBeInTheDocument();

    await userEvent.click(screen.getByRole('button', { name: /重\s*试/ }));

    expect(await screen.findByText('鲍勃')).toBeInTheDocument();
    expect(list).toHaveBeenCalledTimes(2);
  });

  it('reviews a pending registration through the dialog and refreshes the list', async () => {
    const pending = user({
      id: 11,
      username: 'pending1',
      nickname: '待审用户',
      status: 'PENDING_REVIEW',
      editable: false,
    });
    const list = vi.spyOn(userAdminApi, 'getUserAdminList')
      .mockResolvedValue(payload([pending]));
    const review = vi.spyOn(userAdminApi, 'reviewUserRegistration')
      .mockResolvedValue({ ...pending, status: 'NORMAL' });
    const success = vi.spyOn(message, 'success');
    stubRelatedReads();
    renderPanel();

    const row = (await screen.findByText('待审用户')).closest('tr')!;
    expect(within(row).getByText('待审核')).toBeInTheDocument();
    await userEvent.click(within(row).getByRole('button', { name: '审核' }));

    expect(await screen.findByText(/拒绝将删除此账号/)).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: /通\s*过/ }));

    await waitFor(() => expect(review).toHaveBeenCalledWith(11, 'APPROVE'));
    await waitFor(() => expect(list).toHaveBeenCalledTimes(2));
    expect(success).toHaveBeenCalledWith('审核已通过');
  });

  it('reports a rejection with its own message', async () => {
    const pending = user({
      id: 12,
      username: 'pending2',
      nickname: '待拒用户',
      status: 'PENDING_REVIEW',
      editable: false,
    });
    vi.spyOn(userAdminApi, 'getUserAdminList').mockResolvedValue(payload([pending]));
    const review = vi.spyOn(userAdminApi, 'reviewUserRegistration')
      .mockResolvedValue({ ...pending, status: 'DELETED' });
    const success = vi.spyOn(message, 'success');
    stubRelatedReads();
    renderPanel();

    const row = (await screen.findByText('待拒用户')).closest('tr')!;
    await userEvent.click(within(row).getByRole('button', { name: '审核' }));
    await userEvent.click(await screen.findByRole('button', { name: /拒\s*绝/ }));

    await waitFor(() => expect(review).toHaveBeenCalledWith(12, 'REJECT'));
    expect(success).toHaveBeenCalledWith('已拒绝，用户可重新注册');
  });

  it('locks the permission switch and explains the global override', async () => {
    vi.spyOn(userAdminApi, 'getUserAdminList').mockResolvedValue(payload([
      user({
        id: 13,
        nickname: '全局用户',
        canCreateWorkspace: true,
        workspaceCreationEditable: false,
        workspaceCreationGlobalDefaultAllowed: true,
      }),
    ]));
    stubRelatedReads();
    renderPanel();

    const row = (await screen.findByText('全局用户')).closest('tr')!;
    const toggle = within(row).getByRole('switch', { name: '允许创建空间' });
    expect(toggle).toBeDisabled();
    expect(screen.queryByText(/默认允许用户创建空间/)).not.toBeInTheDocument();
    await userEvent.hover(toggle.parentElement!);
    expect(await screen.findByRole('tooltip')).toHaveTextContent(/默认允许用户创建空间/);
  });

  it('applies the pending-review deep link filter and clears the old keyword', async () => {
    const list = vi.spyOn(userAdminApi, 'getUserAdminList').mockResolvedValue(payload([]));
    renderPanel(['/?status=PENDING_REVIEW']);

    await waitFor(() => expect(list).toHaveBeenCalledWith(
      { keyword: '', status: 'PENDING_REVIEW', type: 'ALL', permission: 'ALL', page: 1, size: 20 },
    ));
  });

  it('opens the applicant detail from a userId deep link', async () => {
    vi.spyOn(userAdminApi, 'getUserAdminList').mockResolvedValue(payload([user()]));
    vi.spyOn(userAdminApi, 'listUserAdminWorkspaces').mockResolvedValue([]);
    vi.spyOn(userAdminApi, 'listUserAdminImIdentities').mockResolvedValue([]);
    const detail = vi.spyOn(userAdminApi, 'getUserAdminDetail').mockResolvedValue(user());
    renderPanel(['/?tab=user-management&userId=8']);

    await waitFor(() => expect(detail).toHaveBeenCalledWith(8));
  });

  it('reports a failed review and refreshes the list', async () => {
    const pending = user({ id: 15, nickname: '待审失败', status: 'PENDING_REVIEW', editable: false });
    vi.spyOn(userAdminApi, 'getUserAdminList').mockResolvedValue(payload([pending]));
    vi.spyOn(userAdminApi, 'reviewUserRegistration').mockRejectedValue(new Error('审核失败'));
    const error = vi.spyOn(message, 'error');
    stubRelatedReads();
    renderPanel();

    const row = (await screen.findByText('待审失败')).closest('tr')!;
    await userEvent.click(within(row).getByRole('button', { name: '审核' }));
    await userEvent.click(await screen.findByRole('button', { name: /通\s*过/ }));

    await waitFor(() => expect(error).toHaveBeenCalledWith('审核失败'));
  });

  it('drives the permission filter and explains the administrator lock', async () => {
    const list = vi.spyOn(userAdminApi, 'getUserAdminList').mockResolvedValue(payload([
      user({ id: 16, nickname: '管理员甲', isAdmin: true, workspaceCreationAdminLocked: true }),
    ]));
    stubRelatedReads();
    renderPanel();

    const row = (await screen.findByText('管理员甲')).closest('tr')!;
    const toggle = within(row).getByRole('switch', { name: '允许创建空间' });
    expect(screen.queryByText('平台管理员始终可以创建空间，无需单独设置。')).not.toBeInTheDocument();
    await userEvent.hover(toggle.parentElement!);
    expect(await screen.findByRole('tooltip')).toHaveTextContent('平台管理员始终可以创建空间，无需单独设置。');
    await userEvent.unhover(toggle.parentElement!);

    await userEvent.click(screen.getByRole('combobox', { name: '空间创建权限' }));
    await userEvent.click(await screen.findByText('有权限'));
    await waitFor(() => expect(list).toHaveBeenLastCalledWith(
      { keyword: '', status: 'ALL', type: 'ALL', permission: 'ALLOWED', page: 1, size: 20 },
    ));
  });

  it('renders the dedicated empty copy when no user matches the filters', async () => {
    vi.spyOn(userAdminApi, 'getUserAdminList').mockResolvedValue(payload([], { total: 0 }));
    const { queryClient } = renderPanel();

    await waitFor(() => expect(queryClient.isFetching()).toBe(0));
    expect(screen.getByText('暂无用户')).toBeInTheDocument();
  });

  it('defaults to the all-users view and shows the three-way segmented control', async () => {
    const list = vi.spyOn(userAdminApi, 'getUserAdminList').mockResolvedValue(payload(ROSTER));
    renderPanel();

    expect(await screen.findByText('鲍勃')).toBeInTheDocument();
    const segments = screen.getByRole('radiogroup', { name: '用户视图' });
    expect(within(segments).getByText('全部用户')).toBeInTheDocument();
    expect(within(segments).getByText('IdP 同步用户')).toBeInTheDocument();
    expect(within(segments).getByText('平台注册用户')).toBeInTheDocument();
    expect(list).toHaveBeenCalledTimes(1);
  });

  it('switches to the IdP view and resets the all-users filters when coming back', async () => {
    const list = vi.spyOn(userAdminApi, 'getUserAdminList').mockResolvedValue(payload(ROSTER));
    const sources = vi.spyOn(userAdminApi, 'fetchDirectorySources').mockResolvedValue([]);
    renderPanel();

    await screen.findByText('鲍勃');
    await userEvent.type(screen.getByLabelText('搜索'), 'bob{enter}');
    await waitFor(() => expect(list.mock.calls.at(-1)![0]).toMatchObject({ keyword: 'bob' }));

    await userEvent.click(screen.getByText('IdP 同步用户', { selector: '.ant-segmented-item-label' }));
    expect(await screen.findByText('暂无可用的同步来源')).toBeInTheDocument();
    expect(sources).toHaveBeenCalledTimes(1);

    await userEvent.click(screen.getByText('全部用户', { selector: '.ant-segmented-item-label' }));
    expect(await screen.findByText('鲍勃')).toBeInTheDocument();
    // A fresh all-users view starts from the defaults instead of the previous keyword.
    await waitFor(() => expect(list.mock.calls.at(-1)![0]).toEqual(
      { keyword: '', status: 'ALL', type: 'ALL', permission: 'ALL', page: 1, size: 20 },
    ));
  });

  it('switches to the registered view without refetching the all-users list', async () => {
    const list = vi.spyOn(userAdminApi, 'getUserAdminList').mockResolvedValue(payload(ROSTER));
    const registered = vi.spyOn(userAdminApi, 'getRegisteredUsers').mockResolvedValue({
      pageNum: 1,
      pageSize: 20,
      total: 0,
      list: [],
    });
    renderPanel();

    await screen.findByText('鲍勃');
    await userEvent.click(screen.getByText('平台注册用户', { selector: '.ant-segmented-item-label' }));

    expect(await screen.findByText('暂无平台注册用户')).toBeInTheDocument();
    expect(registered).toHaveBeenCalledTimes(1);
    expect(registered.mock.calls[0][0]).toEqual({ keyword: '', status: 'ALL', page: 1, size: 20 });
    expect(list).toHaveBeenCalledTimes(1);
  });

  it('opens the detail drawer when a mobile row is tapped outside its action buttons', async () => {
    vi.spyOn(userAdminApi, 'getUserAdminList').mockResolvedValue(payload([user()]));
    vi.spyOn(userAdminApi, 'listUserAdminWorkspaces').mockResolvedValue([]);
    vi.spyOn(userAdminApi, 'listUserAdminImIdentities').mockResolvedValue([]);
    const detail = vi.spyOn(userAdminApi, 'getUserAdminDetail').mockResolvedValue(user());
    vi.spyOn(displayMode, 'useDisplayMode').mockReturnValue({
      mode: 'mobile', isMobile: true, isMobileBrowser: true, setMode: vi.fn(),
    });
    const { container } = renderPanel();

    expect(await screen.findByText('鲍勃')).toBeInTheDocument();
    expect(container.querySelector('.aw-mobile-table')).not.toBeNull();
    const row = screen.getByText('鲍勃').closest('tr')!;
    expect(row).toHaveAttribute('data-mobile-open', 'true');

    await userEvent.click(screen.getByText('鲍勃'));

    expect(await screen.findByText('用户详情')).toBeInTheDocument();
    await waitFor(() => expect(detail).toHaveBeenCalledWith(8));
  });
});
