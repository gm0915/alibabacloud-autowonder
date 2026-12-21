import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { i18n } from '@/shared/i18n';
import { useAuthStore } from '@/shared/auth/store';
import { LoginPage } from './LoginPage';

function ok<T>(data: T) {
  return { success: true, code: '0', message: '', traceId: null, data };
}

function serveDirectoryProviders() {
  server.use(
    http.get('/api/auth/sso/providers', () => HttpResponse.json(ok([
      { providerId: 7, name: '企业 LDAP', protocol: 'LDAP', idpName: 'corp' },
      { providerId: 8, name: '企业 AD', protocol: 'AD', idpName: 'corp' },
    ]))),
    http.get('/api/auth/sso/config', () => HttpResponse.json(ok({
      registrationEnabled: true,
      allowPasswordLogin: true,
      autoRedirectEnabled: false,
      defaultProviderId: null,
    }))),
  );
}

function renderLogin() {
  return render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <MemoryRouter initialEntries={['/login']}>
        <LoginPage />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

describe('LoginPage enterprise directory callbacks', () => {
  beforeEach(async () => {
    useAuthStore.getState().clear();
    window.sessionStorage.clear();
    await i18n.changeLanguage('zh-CN');
  });

  afterEach(async () => {
    vi.restoreAllMocks();
    await act(async () => { await i18n.changeLanguage('zh-CN'); });
  });

  it('opens the directory credential dialog from an LDAP provider click and closes it through onClose', async () => {
    serveDirectoryProviders();
    renderLogin();

    const ldapEntry = await screen.findByRole('button', { name: '使用企业 LDAP登录' });
    expect(ldapEntry).not.toHaveAttribute('href');
    await userEvent.click(ldapEntry);

    expect(await screen.findByRole('dialog', { name: '企业 LDAP' })).toBeInTheDocument();
    expect(screen.getByText('凭据仅用于此企业目录认证，不修改平台普通密码。')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '企业登录' })).toBeInTheDocument();

    // 取消按钮触发 LoginPage 传入的 onClose，清空当前企业目录连接并关闭弹窗。
    await userEvent.click(screen.getByRole('button', { name: /^取\s*消$/ }));

    await waitFor(() => expect(screen.queryByRole('dialog', { name: '企业 LDAP' })).not.toBeInTheDocument());
    expect(screen.queryByText('凭据仅用于此企业目录认证，不修改平台普通密码。')).not.toBeInTheDocument();
  });

  it('reuses the same provider click handler for AD entries after a previous dialog close', async () => {
    serveDirectoryProviders();
    renderLogin();

    await userEvent.click(await screen.findByRole('button', { name: '使用企业 AD登录' }));
    expect(await screen.findByRole('dialog', { name: '企业 AD' })).toBeInTheDocument();

    await userEvent.click(screen.getByRole('button', { name: /^取\s*消$/ }));
    await waitFor(() => expect(screen.queryByRole('dialog', { name: '企业 AD' })).not.toBeInTheDocument());

    await userEvent.click(screen.getByRole('button', { name: '使用企业 LDAP登录' }));
    expect(await screen.findByRole('dialog', { name: '企业 LDAP' })).toBeInTheDocument();
  });
});
