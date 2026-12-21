import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { i18n } from '@/shared/i18n';
import { ApiError } from '@/shared/types/common';
import { RegisteredUsersPanel } from './RegisteredUsersPanel';
import * as userAdminApi from './userAdminApi';
import type { RegisteredUser, RegisteredUserList } from './userAdminApi';

function registeredUser(overrides: Partial<RegisteredUser> = {}): RegisteredUser {
  return {
    id: 21,
    username: 'self-a',
    nickname: '小王',
    creationOrigin: 'SELF_REGISTRATION',
    managedSources: ['集团 AD'],
    ...overrides,
  };
}

function payload(list: RegisteredUser[], overrides: Partial<RegisteredUserList> = {}): RegisteredUserList {
  return { pageNum: 1, pageSize: 20, total: list.length, list, ...overrides };
}

function renderPanel() {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  });
  return {
    queryClient,
    ...render(
      <QueryClientProvider client={queryClient}>
        <RegisteredUsersPanel />
      </QueryClientProvider>,
    ),
  };
}

describe('RegisteredUsersPanel', () => {
  beforeEach(async () => {
    document.body.innerHTML = '';
    vi.restoreAllMocks();
    await i18n.changeLanguage('zh-CN');
  });
  afterEach(async () => {
    await i18n.changeLanguage('zh-CN');
  });

  it('renders the read-only rows and tells missing, empty and joined sync sources apart', async () => {
    const list = vi.spyOn(userAdminApi, 'getRegisteredUsers').mockResolvedValue(payload([
      registeredUser({ id: 21, username: 'self-a', nickname: null, managedSources: ['集团 AD', '客户 OIDC'] }),
      registeredUser({ id: 22, username: 'self-b', nickname: '小李', managedSources: [] }),
      registeredUser({ id: 23, username: 'self-c', nickname: '小陈', managedSources: undefined }),
    ]));
    renderPanel();

    expect(await screen.findByText('self-a')).toBeInTheDocument();
    expect(list.mock.calls[0][0]).toEqual({ keyword: '', status: 'ALL', page: 1, size: 20 });
    expect(screen.getByText('集团 AD、客户 OIDC')).toBeInTheDocument();
    expect(screen.getByText('无当前同步来源')).toBeInTheDocument();
    // 昵称缺失与来源字段缺失都显示「未提供」，共两处。
    expect(screen.getAllByText('未提供')).toHaveLength(2);
    expect(screen.getByRole('columnheader', { name: '当前同步来源' })).toBeInTheDocument();

    // 注册用户视图只读：没有编辑、删除或恢复入口。
    expect(screen.queryByRole('button', { name: '删除' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '恢复' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '审核' })).not.toBeInTheDocument();
    expect(screen.getAllByRole('button', { name: '详情' })).toHaveLength(3);
  });

  it('opens a read-only detail drawer with the registration fields', async () => {
    vi.spyOn(userAdminApi, 'getRegisteredUsers').mockResolvedValue(payload([
      registeredUser({ id: 21, username: 'self-a', nickname: null, managedSources: ['集团 AD', '客户 OIDC'] }),
    ]));
    renderPanel();

    await userEvent.click(await screen.findByRole('button', { name: '详情' }));

    expect(await screen.findByText('注册用户详情')).toBeInTheDocument();
    const drawerBody = await waitFor(() => {
      const body = document.querySelector('.ant-drawer-body');
      expect(body).not.toBeNull();
      return body as HTMLElement;
    });
    expect(within(drawerBody).getByText('self-a')).toBeInTheDocument();
    expect(within(drawerBody).getByText('自助注册')).toBeInTheDocument();
    expect(within(drawerBody).getByText('集团 AD、客户 OIDC')).toBeInTheDocument();
    expect(within(drawerBody).getAllByText('未提供')).toHaveLength(3);
    expect(within(drawerBody).getByText('邮箱')).toBeInTheDocument();
    expect(within(drawerBody).getByText('状态')).toBeInTheDocument();
  });

  it('drives the query from the keyword and the status filter', async () => {
    const list = vi.spyOn(userAdminApi, 'getRegisteredUsers').mockResolvedValue(payload([registeredUser()]));
    renderPanel();
    await screen.findByText('self-a');

    await userEvent.type(screen.getByLabelText('搜索'), '  self  {enter}');
    await waitFor(() => expect(list.mock.calls.at(-1)![0]).toMatchObject({ keyword: 'self', page: 1 }));

    await userEvent.click(screen.getByRole('combobox', { name: '状态' }));
    await userEvent.click(await screen.findByText('正常', { selector: '.ant-select-item-option-content' }));
    await waitFor(() => expect(list.mock.calls.at(-1)![0]).toEqual({
      keyword: 'self',
      status: 'NORMAL',
      page: 1,
      size: 20,
    }));

    await userEvent.click(screen.getByRole('button', { name: /重置筛选/ }));
    await waitFor(() => expect(list.mock.calls.at(-1)![0]).toEqual({
      keyword: '',
      status: 'ALL',
      page: 1,
      size: 20,
    }));
  });

  it('shows the dedicated empty state when no registered user matches', async () => {
    vi.spyOn(userAdminApi, 'getRegisteredUsers').mockResolvedValue(payload([], { total: 0 }));
    const { queryClient } = renderPanel();

    await waitFor(() => expect(queryClient.isFetching()).toBe(0));
    expect(screen.getByText('暂无平台注册用户')).toBeInTheDocument();
  });

  it('shows the failure alert with the server reason and recovers on retry', async () => {
    const list = vi.spyOn(userAdminApi, 'getRegisteredUsers')
      .mockRejectedValueOnce(new ApiError('10500', '服务器开小差了', 'trace-1'))
      .mockResolvedValue(payload([registeredUser()]));
    renderPanel();

    expect(await screen.findByText('平台注册用户加载失败')).toBeInTheDocument();
    expect(screen.getByText('服务器开小差了')).toBeInTheDocument();

    await userEvent.click(screen.getByRole('button', { name: /重\s*试/ }));

    expect(await screen.findByText('self-a')).toBeInTheDocument();
    expect(list).toHaveBeenCalledTimes(2);
  });

  it('closes the detail drawer and clears the selected registration', async () => {
    vi.spyOn(userAdminApi, 'getRegisteredUsers').mockResolvedValue(payload([
      registeredUser({ id: 21, username: 'self-a' }),
    ]));
    renderPanel();

    await userEvent.click(await screen.findByRole('button', { name: '详情' }));
    expect(await screen.findByText('注册用户详情')).toBeInTheDocument();

    // 关闭抽屉触发 onClose 清空选中详情，抽屉退出打开态。
    await userEvent.click(screen.getByRole('button', { name: '关闭' }));

    await waitFor(() => expect(document.querySelector('.ant-drawer-open')).toBeNull());
  });
});