import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { i18n } from '@/shared/i18n';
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

function payload(list: RegisteredUser[]): RegisteredUserList {
  return { pageNum: 1, pageSize: 20, total: list.length, list };
}

function renderPanel() {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  });
  return render(
    <QueryClientProvider client={queryClient}>
      <RegisteredUsersPanel />
    </QueryClientProvider>,
  );
}

async function chooseOption(label: string, optionText: string) {
  await userEvent.click(screen.getByRole('combobox', { name: label }));
  const dropdown = await waitFor(() => {
    const open = Array.from(document.querySelectorAll('.ant-select-dropdown')).filter(
      (node) => !node.classList.contains('ant-select-dropdown-hidden'),
    );
    if (open.length === 0) throw new Error('select dropdown is not open');
    return open[open.length - 1] as HTMLElement;
  });
  await userEvent.click(
    await within(dropdown).findByText(optionText, { selector: '.ant-select-item-option-content' }),
  );
}

describe('RegisteredUsersPanel type and permission filters', () => {
  beforeEach(async () => {
    document.body.innerHTML = '';
    vi.restoreAllMocks();
    await i18n.changeLanguage('zh-CN');
  });

  afterEach(async () => {
    await i18n.changeLanguage('zh-CN');
  });

  it('drives the type and workspace creation permission query params from both select callbacks', async () => {
    const list = vi.spyOn(userAdminApi, 'getRegisteredUsers').mockResolvedValue(payload([registeredUser()]));
    renderPanel();
    await screen.findByText('self-a');

    await chooseOption('类型', '平台管理员');
    await waitFor(() => expect(list.mock.calls.at(-1)![0]).toEqual({
      keyword: '',
      status: 'ALL',
      type: 'ADMIN',
      page: 1,
      size: 20,
    }));

    await chooseOption('空间创建权限', '无权限');
    await waitFor(() => expect(list.mock.calls.at(-1)![0]).toEqual({
      keyword: '',
      status: 'ALL',
      type: 'ADMIN',
      canCreateWorkspace: false,
      page: 1,
      size: 20,
    }));

    await chooseOption('空间创建权限', '有权限');
    await waitFor(() => expect(list.mock.calls.at(-1)![0]).toEqual({
      keyword: '',
      status: 'ALL',
      type: 'ADMIN',
      canCreateWorkspace: true,
      page: 1,
      size: 20,
    }));
  });

  it('resets both select filters independently from the reset button state', async () => {
    const list = vi.spyOn(userAdminApi, 'getRegisteredUsers').mockResolvedValue(payload([registeredUser()]));
    renderPanel();
    await screen.findByText('self-a');

    await chooseOption('类型', '普通用户');
    await chooseOption('空间创建权限', '有权限');
    await waitFor(() => expect(list.mock.calls.at(-1)![0]).toMatchObject({
      type: 'USER',
      canCreateWorkspace: true,
    }));

    await userEvent.click(screen.getByRole('button', { name: /重置筛选/ }));
    await waitFor(() => expect(list.mock.calls.at(-1)![0]).toEqual({
      keyword: '',
      status: 'ALL',
      page: 1,
      size: 20,
    }));
  });
});
