import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest';
import { act, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { i18n } from '@/shared/i18n';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { LoginPage } from './LoginPage';
import { beginSsoLogin } from './ssoApi';
import { useAuthStore } from '@/shared/auth/store';

const { beginSsoLoginMock } = vi.hoisted(() => ({ beginSsoLoginMock: vi.fn() }));

vi.mock('./ssoApi', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./ssoApi')>();
  return { ...actual, beginSsoLogin: beginSsoLoginMock };
});

function ok<T>(data: T) {
  return { success: true, code: '0', message: '', traceId: null, data };
}

function LocationProbe() {
  const location = useLocation();
  return <span data-testid="login-target">{location.pathname}{location.search}</span>;
}

function renderLogin(initialEntry: string | { pathname: string; state?: unknown } = '/login') {
  return render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <MemoryRouter initialEntries={[initialEntry]}>
        <LoginPage />
        <LocationProbe />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

const PROVIDERS = [
  { providerId: 3, name: '统一认证', protocol: 'SAML2', idpName: 'SANY' },
  { providerId: 5, name: '备用认证', protocol: 'SAML2', idpName: 'SANY' },
];

interface LoginConfigOverrides {
  registrationEnabled?: boolean;
  allowPasswordLogin?: boolean;
  autoRedirectEnabled?: boolean;
}

function serveSso(defaultProviderId: number | null, overrides: LoginConfigOverrides = {}) {
  const {
    registrationEnabled = true,
    allowPasswordLogin = true,
    autoRedirectEnabled = true,
  } = overrides;
  server.use(
    http.get('/api/auth/sso/providers', () => HttpResponse.json(ok(PROVIDERS))),
    http.get('/api/auth/sso/config', () => HttpResponse.json(ok({
      registrationEnabled,
      allowPasswordLogin,
      autoRedirectEnabled,
      defaultProviderId,
    }))),
  );
}

describe('LoginPage SSO auto start', () => {
  beforeEach(() => {
    useAuthStore.getState().clear();
    window.sessionStorage.clear();
    beginSsoLoginMock.mockClear();
  });

  afterEach(async () => {
    vi.restoreAllMocks();
    await act(async () => { await i18n.changeLanguage('zh-CN'); });
  });

  it('starts the configured default connection with the remembered return target', async () => {
    serveSso(3);

    renderLogin({
      pathname: '/login',
      state: { from: { pathname: '/workitems/42', search: '?tab=discussion', hash: '' } },
    });

    await waitFor(() => expect(beginSsoLoginMock).toHaveBeenCalledWith(
      '/api/auth/sso/3/start?next=%2Fworkitems%2F42%3Ftab%3Ddiscussion',
    ));
    expect(await screen.findByText(/正在跳转到企业登录/)).toBeInTheDocument();
    expect(beginSsoLogin).toBe(beginSsoLoginMock);
  });

  it('does not auto start when the platform disabled automatic redirect', async () => {
    serveSso(3, { autoRedirectEnabled: false });

    renderLogin();

    expect(await screen.findByRole('link', { name: '使用统一认证登录' })).toBeInTheDocument();
    await act(async () => { await Promise.resolve(); });
    expect(beginSsoLoginMock).not.toHaveBeenCalled();
    expect(screen.queryByText(/正在跳转到企业登录/)).not.toBeInTheDocument();
    // 未自动跳转时本地账号入口仍然可用。
    expect(await screen.findByLabelText(/用户名/)).toBeInTheDocument();
  });

  it('does not auto start when the default connection is not in the enabled list', async () => {
    serveSso(99);

    renderLogin();

    await screen.findByRole('link', { name: '使用统一认证登录' });
    await act(async () => { await Promise.resolve(); });
    expect(beginSsoLoginMock).not.toHaveBeenCalled();
  });

  it('leaves the local entry available and skips auto start when local=1 is requested', async () => {
    serveSso(3);

    renderLogin('/login?local=1');

    expect(await screen.findByLabelText(/用户名/)).toBeInTheDocument();
    await waitFor(() => expect(screen.getByRole('link', { name: '使用统一认证登录' })).toBeInTheDocument());
    expect(beginSsoLoginMock).not.toHaveBeenCalled();
  });

  it('still auto starts when the local marker is not exactly 1', async () => {
    serveSso(3);

    renderLogin('/login?local=0');

    await waitFor(() => expect(beginSsoLoginMock).toHaveBeenCalledWith('/api/auth/sso/3/start'));
  });

  it('auto starts without offering the local login entry when password login is disabled', async () => {
    serveSso(3, { allowPasswordLogin: false });

    renderLogin();

    await waitFor(() => expect(beginSsoLoginMock).toHaveBeenCalledWith('/api/auth/sso/3/start'));
    expect(await screen.findByText(/正在跳转到企业登录/)).toBeInTheDocument();
    // 关闭密码登录后不再提供「使用 AutoWonder 账号登录」的切换入口。
    expect(screen.queryByRole('link', { name: /使用 AutoWonder 账号登录/ })).not.toBeInTheDocument();
    expect(screen.queryByText('使用 AutoWonder 账号登录')).not.toBeInTheDocument();
    expect(screen.getByText('平台已关闭密码登录，请使用企业身份登录。')).toBeInTheDocument();
  });

  it('hides the password form even when local=1 asks for it while password login is disabled', async () => {
    serveSso(3, { allowPasswordLogin: false });

    renderLogin('/login?local=1');

    expect(await screen.findByRole('link', { name: '使用统一认证登录' })).toBeInTheDocument();
    expect(await screen.findByText('平台已关闭密码登录，请使用企业身份登录。')).toBeInTheDocument();
    expect(screen.queryByLabelText(/用户名/)).not.toBeInTheDocument();
    expect(screen.queryByLabelText(/密码/)).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '登录' })).not.toBeInTheDocument();
    // 普通密码关闭时「忘记密码」入口一并隐藏。
    expect(screen.queryByRole('button', { name: '忘记密码？' })).not.toBeInTheDocument();
    expect(screen.queryByText('或')).not.toBeInTheDocument();
    // 注册入口仍只由注册开关决定。
    expect(screen.getByRole('link', { name: '去注册' })).toBeInTheDocument();
    await act(async () => { await Promise.resolve(); });
    expect(beginSsoLoginMock).not.toHaveBeenCalled();
  });

  it('hides the registration entry when the platform closed self-registration', async () => {
    serveSso(null, { registrationEnabled: false });

    renderLogin();

    await screen.findByRole('link', { name: '使用统一认证登录' });
    // 先等配置读取完成，确保「无注册入口」来自注册开关而非加载态。
    expect(await screen.findByLabelText(/用户名/)).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: '去注册' })).not.toBeInTheDocument();
  });

  it.each(['/login', '/login?local=1'])(
    'renders no local credential controls while the platform config is still loading (%s)',
    async entry => {
      let releaseConfig!: () => void;
      const configGate = new Promise<void>(resolve => { releaseConfig = resolve; });
      server.use(
        http.get('/api/auth/sso/providers', () => HttpResponse.json(ok(PROVIDERS))),
        http.get('/api/auth/sso/config', async () => {
          await configGate;
          return HttpResponse.json(ok({
            registrationEnabled: true,
            allowPasswordLogin: true,
            autoRedirectEnabled: false,
            defaultProviderId: null,
          }));
        }),
      );

      renderLogin(entry);

      expect(await screen.findByTestId('login-config-loading')).toBeInTheDocument();
      expect(screen.queryByLabelText(/用户名/)).not.toBeInTheDocument();
      expect(screen.queryByLabelText(/密码/)).not.toBeInTheDocument();
      expect(screen.queryByRole('button', { name: '登录' })).not.toBeInTheDocument();
      expect(screen.queryByRole('button', { name: '忘记密码？' })).not.toBeInTheDocument();
      expect(screen.queryByRole('link', { name: '去注册' })).not.toBeInTheDocument();

      await act(async () => { releaseConfig(); });
      expect(await screen.findByLabelText(/用户名/)).toBeInTheDocument();
      expect(screen.getByRole('link', { name: '去注册' })).toBeInTheDocument();
    },
  );

  it('replaces the password form with a retry entry when the platform config cannot be loaded', async () => {
    server.use(
      http.get('/api/auth/sso/providers', () => HttpResponse.json(ok(PROVIDERS))),
      http.get('/api/auth/sso/config', () => HttpResponse.json(
        { success: false, code: '10000', message: 'boom', data: null, traceId: null },
        { status: 500 },
      )),
    );

    renderLogin();

    expect(await screen.findByText(/登录配置加载失败/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /重\s*试/ })).toBeInTheDocument();
    // 配置未读到时不回落到「允许本地登录」的宽松默认。
    expect(screen.queryByLabelText(/用户名/)).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '登录' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '忘记密码？' })).not.toBeInTheDocument();
    expect(screen.queryByRole('link', { name: '去注册' })).not.toBeInTheDocument();
    expect(beginSsoLoginMock).not.toHaveBeenCalled();
  });

  it('refetches providers and config when the retry entry is used', async () => {
    let configCalls = 0;
    let providerCalls = 0;
    server.use(
      http.get('/api/auth/sso/providers', () => {
        providerCalls += 1;
        return HttpResponse.json(ok(PROVIDERS));
      }),
      http.get('/api/auth/sso/config', () => {
        configCalls += 1;
        return configCalls === 1
          ? HttpResponse.json(
            { success: false, code: '10000', message: 'boom', data: null, traceId: null },
            { status: 500 },
          )
          : HttpResponse.json(ok({
            registrationEnabled: true,
            allowPasswordLogin: true,
            autoRedirectEnabled: false,
            defaultProviderId: null,
          }));
      }),
    );

    renderLogin();

    expect(await screen.findByText(/登录配置加载失败/)).toBeInTheDocument();
    expect(screen.queryByLabelText(/用户名/)).not.toBeInTheDocument();

    await userEvent.click(screen.getByRole('button', { name: /重\s*试/ }));

    expect(await screen.findByLabelText(/用户名/)).toBeInTheDocument();
    expect(configCalls).toBeGreaterThan(1);
    expect(providerCalls).toBeGreaterThan(1);
    expect(screen.queryByText(/登录配置加载失败/)).not.toBeInTheDocument();
  });
});