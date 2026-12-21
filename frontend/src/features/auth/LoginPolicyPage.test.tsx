import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest';
import { act, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { message } from 'antd';
import { MemoryRouter } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { i18n } from '@/shared/i18n';
import { useAuthStore } from '@/shared/auth/store';
import { LoginPolicyPage } from './LoginPolicyPage';
import type { LoginPolicyConfig } from './loginPolicyApi';

const AUTH_CONFIG_PATH = '/api/platform/federation/auth-config';

function ok<T>(data: T) {
  return { success: true, code: '0', message: '', traceId: null, data };
}

function fail() {
  return { success: false, code: '10000', message: 'boom', traceId: null, data: null };
}

function configPayload(overrides: Partial<LoginPolicyConfig> = {}): LoginPolicyConfig {
  return {
    registrationEnabled: false,
    allowPasswordLogin: true,
    autoRedirectEnabled: false,
    defaultProviderId: null,
    ...overrides,
  };
}

let configReads = 0;

function serveConfig(readConfig: () => LoginPolicyConfig = () => configPayload()) {
  configReads = 0;
  server.use(
    http.get(AUTH_CONFIG_PATH, () => {
      configReads += 1;
      return HttpResponse.json(ok(readConfig()));
    }),
  );
}

function serveProviders() {
  server.use(
    http.get('/api/auth/sso/providers', () => HttpResponse.json(ok([
      { providerId: 3, name: '统一认证', protocol: 'SAML2', idpName: 'SANY' },
      { providerId: 5, name: '备用认证', protocol: 'SAML2', idpName: 'SANY' },
    ]))),
  );
}

function renderPage() {
  return render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <MemoryRouter initialEntries={['/workspaces/branding/login-config']}>
        <LoginPolicyPage />
      </MemoryRouter>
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

describe('LoginPolicyPage', () => {
  beforeEach(async () => {
    await i18n.changeLanguage('zh-CN');
    vi.restoreAllMocks();
    vi.spyOn(message, 'success').mockImplementation(
      () => undefined as unknown as ReturnType<typeof message.success>,
    );
    vi.spyOn(message, 'error').mockImplementation(
      () => undefined as unknown as ReturnType<typeof message.error>,
    );
    useAuthStore.getState().clear();
    window.localStorage.clear();
    useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'O', description: '' }, 'ADMIN');
    serveProviders();
  });

  afterEach(async () => {
    message.destroy();
    vi.restoreAllMocks();
    await act(async () => { await i18n.changeLanguage('zh-CN'); });
  });

  it('loads the current policy and renders the four controls in the fixed order', async () => {
    serveConfig(() => configPayload({
      registrationEnabled: true,
      allowPasswordLogin: false,
      autoRedirectEnabled: true,
      defaultProviderId: 5,
    }));

    const { container } = renderPage();

    expect(await screen.findByRole('heading', { name: '登录配置' })).toBeInTheDocument();
    expect(screen.getByText('登录与注册')).toBeInTheDocument();
    const back = screen.getByRole('link', { name: '返回企业 SSO' });
    expect(back).toHaveAttribute('href', '/workspaces/branding?tab=enterprise-sso');

    await waitFor(() => expect(screen.getByRole('switch', { name: '允许平台注册' })).toBeChecked());
    expect(screen.getByRole('switch', { name: '允许普通用户使用密码登录' })).not.toBeChecked();
    expect(screen.getByRole('switch', { name: '自动跳转到 IdP' })).toBeChecked();
    expect(await screen.findByText('备用认证')).toBeInTheDocument();

    const fields = container.querySelector('.auth-login-policy-fields')!;
    const rows = Array.from(fields.querySelectorAll('.auth-login-policy-field'));
    expect(rows.map((row) => row.querySelector('.auth-login-policy-label')?.textContent)).toEqual([
      '允许平台注册',
      '允许普通用户使用密码登录',
      '自动跳转到 IdP',
      '自动跳转的登录连接',
    ]);
    expect(rows.map((row) => (row.querySelector('.ant-switch') ? 'switch' : 'select'))).toEqual([
      'switch', 'switch', 'switch', 'select',
    ]);
  });

  it('saves all four fields and reloads the stored policy', async () => {
    serveConfig();
    let payload: unknown = null;
    server.use(
      http.put(AUTH_CONFIG_PATH, async ({ request }) => {
        payload = await request.json();
        return HttpResponse.json(ok(configPayload({ registrationEnabled: true, defaultProviderId: 3 })));
      }),
    );

    renderPage();

    const registration = await screen.findByRole('switch', { name: '允许平台注册' });
    await waitFor(() => expect(registration).not.toBeChecked());
    await userEvent.click(registration);
    await chooseOption('自动跳转的登录连接', '统一认证');
    const readsBeforeSave = configReads;
    await userEvent.click(screen.getByRole('button', { name: /保\s*存/ }));

    await waitFor(() => expect(payload).toEqual({
      registrationEnabled: true,
      allowPasswordLogin: true,
      autoRedirectEnabled: false,
      defaultProviderId: 3,
    }));
    // 保存成功后按服务端回读重新加载，而不是只信任提交的草稿。
    await waitFor(() => expect(configReads).toBeGreaterThan(readsBeforeSave));
    expect(message.success).toHaveBeenCalledWith('登录配置已保存');
  });

  it('clears the redirect connection when none is selected', async () => {
    serveConfig();
    let payload: Record<string, unknown> = {};
    server.use(
      http.put(AUTH_CONFIG_PATH, async ({ request }) => {
        payload = await request.json() as Record<string, unknown>;
        return HttpResponse.json(ok(configPayload()));
      }),
    );

    renderPage();

    await waitFor(() => expect(screen.getByRole('switch', { name: '允许平台注册' })).not.toBeChecked());
    await userEvent.click(screen.getByRole('button', { name: /保\s*存/ }));

    await waitFor(() => expect(payload).toEqual({
      registrationEnabled: false,
      allowPasswordLogin: true,
      autoRedirectEnabled: false,
      clearDefaultProvider: true,
    }));
    expect('defaultProviderId' in payload).toBe(false);
  });

  it('keeps the draft and reports the failure when saving fails', async () => {
    serveConfig();
    server.use(http.put(AUTH_CONFIG_PATH, () => HttpResponse.json(fail(), { status: 500 })));

    renderPage();

    const registration = await screen.findByRole('switch', { name: '允许平台注册' });
    await waitFor(() => expect(registration).not.toBeChecked());
    await userEvent.click(registration);
    expect(registration).toBeChecked();

    await userEvent.click(screen.getByRole('button', { name: /保\s*存/ }));

    await waitFor(() => expect(message.error).toHaveBeenCalledWith('保存失败，请重试'));
    // 失败后不回填服务端旧值，用户本次的修改仍然保留。
    expect(screen.getByRole('switch', { name: '允许平台注册' })).toBeChecked();
    expect(message.success).not.toHaveBeenCalled();
  });

  it('keeps the switches usable when the provider list cannot be loaded', async () => {
    serveConfig();
    server.use(
      http.get('/api/auth/sso/providers', () => HttpResponse.json(fail(), { status: 500 })),
    );

    renderPage();

    expect(await screen.findByText('登录连接加载失败，仍可修改其他开关')).toBeInTheDocument();
    const registration = screen.getByRole('switch', { name: '允许平台注册' });
    expect(registration).toBeEnabled();
    await userEvent.click(registration);
    expect(registration).toBeChecked();
    expect(screen.getByRole('button', { name: /保\s*存/ })).toBeEnabled();
  });

  it('does not render email verification settings', async () => {
    serveConfig();

    const { container } = renderPage();

    await screen.findByRole('switch', { name: '允许平台注册' });
    expect(screen.queryByText(/邮箱验证/)).not.toBeInTheDocument();
    expect(container.textContent).not.toMatch(/邮箱验证|email verification/i);
    expect(screen.queryByRole('switch', { name: /邮箱/ })).not.toBeInTheDocument();
  });

  it('shows a load error with a retry that reloads the policy', async () => {
    let attempts = 0;
    server.use(
      http.get(AUTH_CONFIG_PATH, () => {
        attempts += 1;
        if (attempts === 1) {
          return HttpResponse.json(fail(), { status: 500 });
        }
        return HttpResponse.json(ok(configPayload({ registrationEnabled: true })));
      }),
    );

    renderPage();

    expect(await screen.findByText('登录配置加载失败，请重试')).toBeInTheDocument();
    // 加载失败阶段不渲染任何策略控件。
    expect(screen.queryByRole('switch', { name: '允许平台注册' })).not.toBeInTheDocument();

    await userEvent.click(screen.getByRole('button', { name: /重\s*试/ }));

    expect(await screen.findByRole('switch', { name: '允许平台注册' })).toBeChecked();
    expect(attempts).toBeGreaterThanOrEqual(2);
  });

  it('toggles the password-login and auto-redirect switches independently and submits them', async () => {
    serveConfig(() => configPayload({
      registrationEnabled: true,
      allowPasswordLogin: true,
      autoRedirectEnabled: false,
      defaultProviderId: 3,
    }));
    let payload: Record<string, unknown> = {};
    server.use(
      http.put(AUTH_CONFIG_PATH, async ({ request }) => {
        payload = await request.json() as Record<string, unknown>;
        return HttpResponse.json(ok(configPayload()));
      }),
    );

    renderPage();

    const passwordSwitch = await screen.findByRole('switch', { name: '允许普通用户使用密码登录' });
    await waitFor(() => expect(passwordSwitch).toBeChecked());
    const redirectSwitch = screen.getByRole('switch', { name: '自动跳转到 IdP' });
    expect(redirectSwitch).not.toBeChecked();

    await userEvent.click(passwordSwitch);
    await userEvent.click(redirectSwitch);
    expect(passwordSwitch).not.toBeChecked();
    expect(redirectSwitch).toBeChecked();

    await userEvent.click(screen.getByRole('button', { name: /保\s*存/ }));

    await waitFor(() => expect(payload).toEqual({
      registrationEnabled: true,
      allowPasswordLogin: false,
      autoRedirectEnabled: true,
      defaultProviderId: 3,
    }));
  });
});