import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { i18n } from '@/shared/i18n';
import { EnterpriseDirectoryLoginDialog } from './EnterpriseDirectoryLoginDialog';
import {
  beginSsoLogin,
  loginWithDirectoryCredentials,
} from './ssoApi';
import type { SsoProvider } from './ssoApi';

vi.mock('./ssoApi', () => ({
  beginSsoLogin: vi.fn(),
  loginWithDirectoryCredentials: vi.fn(),
}));

const login = vi.mocked(loginWithDirectoryCredentials);
const begin = vi.mocked(beginSsoLogin);

const provider: SsoProvider = {
  providerId: 5,
  name: '企业 LDAP',
  protocol: 'LDAP',
  idpName: '总部目录',
};

const otherProvider: SsoProvider = {
  providerId: 6,
  name: '企业 AD',
  protocol: 'AD',
  idpName: '总部目录',
};

function renderDialog(
  initialProvider: SsoProvider | null = provider,
  options: { next?: string | null; onClose?: () => void } = {},
) {
  const onClose = options.onClose ?? vi.fn();
  const view = render(
    <EnterpriseDirectoryLoginDialog
      provider={initialProvider}
      next={options.next}
      onClose={onClose}
    />,
  );
  const rerenderWith = (nextProvider: SsoProvider | null) =>
    view.rerender(
      <EnterpriseDirectoryLoginDialog
        provider={nextProvider}
        next={options.next}
        onClose={onClose}
      />,
    );
  return { ...view, rerenderWith, onClose };
}

function usernameInput(): HTMLElement {
  return screen.getByLabelText(/用户名/, { selector: 'input' });
}

function passwordInput(): HTMLElement {
  return screen.getByLabelText(/密码/, { selector: 'input' });
}

async function submitCredentials(username: string, password: string) {
  if (username) await userEvent.type(usernameInput(), username);
  if (password) await userEvent.type(passwordInput(), password);
  await userEvent.click(screen.getByRole('button', { name: '企业登录' }));
}

beforeEach(async () => {
  login.mockReset();
  begin.mockReset();
  document.body.innerHTML = '';
  await i18n.changeLanguage('zh-CN');
});

describe('EnterpriseDirectoryLoginDialog', () => {
  it('stays closed without a provider and opens or closes with provider changes', async () => {
    const { rerenderWith } = renderDialog(null);

    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    expect(
      screen.queryByText('使用企业目录账号登录'),
    ).not.toBeInTheDocument();

    rerenderWith(provider);
    expect(
      await screen.findByRole('dialog', { name: '企业 LDAP' }),
    ).toBeInTheDocument();

    rerenderWith(null);
    await waitFor(() =>
      expect(screen.queryByRole('dialog')).not.toBeInTheDocument(),
    );
  });

  it('renders the provider title, hint and credential fields and calls onClose on cancel', async () => {
    const onClose = vi.fn();
    renderDialog(provider, { next: '/workspaces', onClose });
    const dialog = await screen.findByRole('dialog', { name: '企业 LDAP' });

    expect(
      within(dialog).getByText(
        '凭据仅用于此企业目录认证，不修改平台普通密码。',
      ),
    ).toBeInTheDocument();
    expect(usernameInput()).toBeInTheDocument();
    expect(passwordInput()).toBeInTheDocument();
    expect(
      within(dialog).getByRole('button', { name: '企业登录' }),
    ).toBeInTheDocument();

    await userEvent.click(
      within(dialog).getByRole('button', { name: /取\s*消/ }),
    );
    expect(onClose).toHaveBeenCalledOnce();
    expect(login).not.toHaveBeenCalled();
    expect(begin).not.toHaveBeenCalled();
  });

  it('submits the form through the modal OK button and validates required fields', async () => {
    renderDialog(provider, { next: '/workspaces' });
    await screen.findByRole('dialog', { name: '企业 LDAP' });

    await userEvent.click(screen.getByRole('button', { name: '企业登录' }));

    expect(await screen.findByText('请输入用户名')).toBeInTheDocument();
    expect(await screen.findByText('请输入密码')).toBeInTheDocument();
    expect(login).not.toHaveBeenCalled();
    expect(begin).not.toHaveBeenCalled();
  });

  it('logs in with directory credentials, starts SSO and clears the password', async () => {
    login.mockResolvedValue({ redirectUrl: '/sso/complete?ticket=ticket-1' });
    const onClose = vi.fn();
    renderDialog(provider, {
      next: '/workitems/1?tab=detail',
      onClose,
    });
    await screen.findByRole('dialog', { name: '企业 LDAP' });

    await submitCredentials('alice', 'secret-pass');

    await waitFor(() =>
      expect(login).toHaveBeenCalledWith(5, {
        username: 'alice',
        password: 'secret-pass',
        next: '/workitems/1?tab=detail',
      }),
    );
    await waitFor(() =>
      expect(begin).toHaveBeenCalledWith('/sso/complete?ticket=ticket-1'),
    );
    await waitFor(() => expect(passwordInput()).toHaveValue(''));
    expect(usernameInput()).toHaveValue('alice');
    await waitFor(() =>
      expect(
        screen.getByRole('button', { name: '企业登录' }),
      ).not.toHaveClass('ant-btn-loading'),
    );
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    expect(onClose).not.toHaveBeenCalled();
  });

  it('shows an Error message when directory login fails and resets loading and password', async () => {
    login.mockRejectedValue(new Error('账号或密码错误'));
    renderDialog(provider, { next: '/workspaces' });
    await screen.findByRole('dialog', { name: '企业 LDAP' });

    await submitCredentials('alice', 'secret-pass');

    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('账号或密码错误');
    expect(login).toHaveBeenCalledWith(5, {
      username: 'alice',
      password: 'secret-pass',
      next: '/workspaces',
    });
    expect(begin).not.toHaveBeenCalled();
    await waitFor(() => expect(passwordInput()).toHaveValue(''));
    expect(usernameInput()).toHaveValue('alice');
    await waitFor(() =>
      expect(
        screen.getByRole('button', { name: '企业登录' }),
      ).not.toHaveClass('ant-btn-loading'),
    );
  });

  it('falls back to the translated error when directory login fails with a non-Error value', async () => {
    login.mockRejectedValue({ status: 500, message: 'ignored' } as never);
    renderDialog(provider, { next: '/workspaces' });
    await screen.findByRole('dialog', { name: '企业 LDAP' });

    await submitCredentials('alice', 'secret-pass');

    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent(
      '企业目录认证失败，请核对账号或联系管理员。',
    );
    expect(begin).not.toHaveBeenCalled();
    await waitFor(() => expect(passwordInput()).toHaveValue(''));
    await waitFor(() =>
      expect(
        screen.getByRole('button', { name: '企业登录' }),
      ).not.toHaveClass('ant-btn-loading'),
    );
  });

  it('resets fields and error state when the provider changes and uses the new provider id', async () => {
    login.mockRejectedValueOnce(new Error('第一次失败'));
    const { rerenderWith } = renderDialog(provider, { next: '/workspaces' });
    await screen.findByRole('dialog', { name: '企业 LDAP' });

    await submitCredentials('alice', 'secret-pass');
    expect(await screen.findByRole('alert')).toHaveTextContent('第一次失败');
    await waitFor(() => expect(passwordInput()).toHaveValue(''));
    expect(usernameInput()).toHaveValue('alice');

    rerenderWith(otherProvider);

    await waitFor(() =>
      expect(screen.queryByText('第一次失败')).not.toBeInTheDocument(),
    );
    await waitFor(() =>
      expect(
        screen.getByRole('dialog', { name: '企业 AD' }),
      ).toBeInTheDocument(),
    );
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    await waitFor(() => expect(usernameInput()).toHaveValue(''));
    expect(passwordInput()).toHaveValue('');

    login.mockResolvedValueOnce({ redirectUrl: '/sso/complete?ticket=ticket-2' });
    await submitCredentials('bob', 'next-secret');

    await waitFor(() =>
      expect(login).toHaveBeenLastCalledWith(6, {
        username: 'bob',
        password: 'next-secret',
        next: '/workspaces',
      }),
    );
    await waitFor(() =>
      expect(begin).toHaveBeenCalledWith('/sso/complete?ticket=ticket-2'),
    );
    await waitFor(() => expect(passwordInput()).toHaveValue(''));
  });
});
