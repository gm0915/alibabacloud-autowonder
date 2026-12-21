import { readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest';
import { act, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { i18n } from '@/shared/i18n';
import { LoginPage } from './LoginPage';

function ok<T>(data: T) {
  return { success: true, code: '0', message: '', traceId: null, data };
}

function policy(verificationEnabled: boolean, resendIntervalSeconds = 60) {
  return {
    verificationEnabled,
    suffixRestrictionEnabled: false,
    allowedSuffixes: [],
    codeLength: 6,
    codeTtlSeconds: 600,
    resendIntervalSeconds,
    maxAttempts: 5,
  };
}

function renderLogin() {
  return render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <MemoryRouter>
        <LoginPage />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

const lookupPath = '/api/auth/password-reset/account-lookup';
const codesPath = '/api/auth/password-reset/codes';
const verifyPath = '/api/auth/password-reset/verify';
const confirmPath = '/api/auth/password-reset/confirm';
const contactsPath = '/api/auth/password-reset/administrator-contacts';

async function openForgot() {
  const user = userEvent.setup();
  // 登录策略加载完成后才渲染密码表单与找回入口。
  await user.click(await screen.findByRole('button', { name: '忘记密码？' }));
  return user;
}

describe('LoginPage password reset', () => {
  beforeEach(async () => {
    await i18n.changeLanguage('zh-CN');
  });

  afterEach(async () => {
    vi.restoreAllMocks();
    await act(async () => { await i18n.changeLanguage('zh-CN'); });
  });

  it('keeps sign-up and forgot-password on one 12px row, with forgot still usable when registration is closed', async () => {
    server.use(http.get('/api/auth/sso/config', () => HttpResponse.json(ok({
      registrationEnabled: false, defaultProviderId: null,
    }))));
    renderLogin();

    const forgot = await screen.findByRole('button', { name: '忘记密码？' });
    await waitFor(() => expect(screen.queryByRole('link', { name: '去注册' })).not.toBeInTheDocument());
    const row = forgot.closest('.auth-login-actions')!;
    expect(row).toHaveClass('auth-entry-link');

    const css = readFileSync(resolve(dirname(fileURLToPath(import.meta.url)), 'AuthEntryShell.css'), 'utf8');
    expect(css).toContain('.auth-login-actions { display: flex; align-items: baseline; justify-content: space-between;');
    expect(css).toContain('.auth-login-forgot {\n  margin-left: auto;');
    expect(css).toMatch(/\.auth-login-forgot \{[^}]*font-size: var\(--aw-fs-table\);/);
    expect(css).toContain('.auth-login-form .auth-entry-link { color: var(--aw-text-3); font-size: var(--aw-fs-table); line-height: var(--aw-lh-body); }');
  });

  it('shows a retry prompt when the policy cannot be read, then opens the administrator dialog on retry', async () => {
    let fail = true;
    server.use(
      http.get('/api/auth/email-verification/policy', () => (fail
        ? HttpResponse.json({ success: false, code: '10000', message: 'boom', traceId: null, data: null }, { status: 500 })
        : HttpResponse.json(ok(policy(false))))),
      http.get(contactsPath, () => HttpResponse.json(ok({ administratorContacts: [] }))),
    );
    renderLogin();
    const user = userEvent.setup();
    await user.click(await screen.findByRole('button', { name: '忘记密码？' }));

    expect(await screen.findByText('无法读取找回密码设置，请重试。')).toBeInTheDocument();
    expect(screen.getByLabelText(/^用户名\*?$/)).toBeInTheDocument();

    fail = false;
    await user.click(screen.getByRole('button', { name: /重\s*试/ }));
    expect(await screen.findByText('联系管理员重置密码')).toBeInTheDocument();
    expect(screen.getByText('请联系平台管理员重置你的密码。')).toBeInTheDocument();
    expect(screen.queryByTestId('administrator-contact-list')).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: /确\s*定/ })).toBeInTheDocument();
  });

  it('lists administrator contacts when verification is off and hides the list when there are none', async () => {
    server.use(
      http.get('/api/auth/email-verification/policy', () => HttpResponse.json(ok(policy(false)))),
      http.get(contactsPath, () => HttpResponse.json(ok({
        administratorContacts: [
          { nickname: '周宁', email: 'zhou@example.com' },
          { nickname: null, email: 'ops@example.com' },
        ],
      }))),
    );
    renderLogin();
    const user = await openForgot();

    expect(await screen.findByText('联系管理员重置密码')).toBeInTheDocument();
    expect(await screen.findByText('zhou@example.com')).toBeInTheDocument();
    expect(screen.getByText('ops@example.com')).toBeInTheDocument();
    const list = screen.getByTestId('administrator-contact-list');
    expect(within(list).getAllByRole('listitem')).toHaveLength(2);

    await user.click(screen.getByRole('button', { name: /确\s*定/ }));
    await waitFor(() => expect(screen.queryByText('联系管理员重置密码')).not.toBeInTheDocument());
    await waitFor(() => expect(screen.getByRole('button', { name: '忘记密码？' })).toHaveFocus());
  });

  it('treats a failed contacts request as no contacts', async () => {
    server.use(
      http.get('/api/auth/email-verification/policy', () => HttpResponse.json(ok(policy(false)))),
      http.get(contactsPath, () => HttpResponse.json({ success: false, code: '10000', message: 'boom', data: null }, { status: 500 })),
    );
    renderLogin();
    await openForgot();

    expect(await screen.findByText('联系管理员重置密码')).toBeInTheDocument();
    expect(screen.queryByTestId('administrator-contact-list')).not.toBeInTheDocument();
  });

  it('cancels the reset dialog, clears the lookup state and returns focus to the entry', async () => {
    server.use(
      http.get('/api/auth/email-verification/policy', () => HttpResponse.json(ok(policy(true)))),
      http.post(lookupPath, () => HttpResponse.json(ok({ found: true, username: 'demo-user', canReset: true }))),
    );
    renderLogin();
    const user = await openForgot();
    await user.type(await screen.findByLabelText('邮箱'), 'demo@example.com');
    await user.click(screen.getByRole('button', { name: '查询账号' }));
    expect(await screen.findByLabelText('登录用户名')).toHaveValue('demo-user');

    await user.click(screen.getByRole('button', { name: /取\s*消/ }));
    await waitFor(() => expect(screen.queryByText('重置密码')).not.toBeInTheDocument());
    await waitFor(() => expect(screen.getByRole('button', { name: '忘记密码？' })).toHaveFocus());

    await user.click(screen.getByRole('button', { name: '忘记密码？' }));
    const reopened = await screen.findByLabelText('邮箱');
    expect(reopened).toHaveValue('');
    expect(screen.queryByLabelText('登录用户名')).not.toBeInTheDocument();
  });

  it('closes the reset dialog and hides the entry when the server reports password login disabled', async () => {
    let passwordLoginAllowed = true;
    server.use(
      http.get('/api/auth/email-verification/policy', () => HttpResponse.json(ok(policy(true)))),
      http.get('/api/auth/sso/config', () => HttpResponse.json(ok({
        registrationEnabled: true,
        allowPasswordLogin: passwordLoginAllowed,
        autoRedirectEnabled: false,
        defaultProviderId: null,
      }))),
      http.post(lookupPath, () => {
        passwordLoginAllowed = false;
        return HttpResponse.json({
          success: false,
          code: '36019',
          message: '平台已关闭普通用户密码登录，请使用企业身份登录',
          traceId: null,
          data: null,
        });
      }),
    );
    renderLogin();
    const user = await openForgot();
    await user.type(await screen.findByLabelText('邮箱'), 'demo@example.com');
    await user.click(screen.getByRole('button', { name: '查询账号' }));

    await waitFor(() => expect(screen.queryByText('重置密码')).not.toBeInTheDocument());
    expect(await screen.findByText('平台已关闭密码登录，请使用企业身份登录。')).toBeInTheDocument();
    await waitFor(() => expect(screen.queryByRole('button', { name: '忘记密码？' })).not.toBeInTheDocument());
  });

  it('keeps the server message when sending the code fails', async () => {
    server.use(
      http.get('/api/auth/email-verification/policy', () => HttpResponse.json(ok(policy(true)))),
      http.post(lookupPath, () => HttpResponse.json(ok({ found: true, username: 'demo-user', canReset: true }))),
      http.post(codesPath, () => HttpResponse.json({
        success: false, code: '51004', message: '验证码请求过于频繁，请稍后再试', traceId: null, data: null,
      })),
    );
    renderLogin();
    const user = await openForgot();
    await user.type(await screen.findByLabelText('邮箱'), 'demo@example.com');
    await user.click(screen.getByRole('button', { name: '查询账号' }));
    await user.click(await screen.findByRole('button', { name: '发送验证码' }));
    expect(await screen.findByText('验证码请求过于频繁，请稍后再试')).toBeInTheDocument();
  });

  it('rejects an invalid code without revealing the new password fields', async () => {
    server.use(
      http.get('/api/auth/email-verification/policy', () => HttpResponse.json(ok(policy(true)))),
      http.post(lookupPath, () => HttpResponse.json(ok({ found: true, username: 'demo-user', canReset: true }))),
      http.post(codesPath, () => HttpResponse.json(ok({ challengeId: 'challenge-1', resendAt: '', expiresAt: '' }))),
      http.post(verifyPath, () => HttpResponse.json({
        success: false, code: '51003', message: '验证码无效或已过期', traceId: null, data: null,
      })),
    );
    renderLogin();
    const user = await openForgot();
    await user.type(await screen.findByLabelText('邮箱'), 'demo@example.com');
    await user.click(screen.getByRole('button', { name: '查询账号' }));
    await user.click(await screen.findByRole('button', { name: '发送验证码' }));
    await user.type(screen.getByLabelText('邮箱验证码'), '111111');
    await user.click(screen.getByRole('button', { name: '验证并继续' }));
    expect(await screen.findByText('验证码无效或已过期')).toBeInTheDocument();
    expect(screen.queryByLabelText('新密码')).not.toBeInTheDocument();
  });

  it('looks up an account, shows a read-only username between email and code, and sends a code with a countdown', async () => {
    let lookupBody: unknown = null;
    let sentBody: unknown = null;
    server.use(
      http.get('/api/auth/email-verification/policy', () => HttpResponse.json(ok(policy(true)))),
      http.post(lookupPath, async ({ request }) => {
        lookupBody = await request.json();
        return HttpResponse.json(ok({ found: true, username: 'demo-user', canReset: true }));
      }),
      http.post(codesPath, async ({ request }) => {
        sentBody = await request.json();
        return HttpResponse.json(ok({ challengeId: 'challenge-1', resendAt: '', expiresAt: '' }));
      }),
    );
    renderLogin();
    const user = await openForgot();

    expect(await screen.findByText('重置密码')).toBeInTheDocument();
    expect(screen.queryByLabelText('登录用户名')).not.toBeInTheDocument();
    expect(screen.queryByLabelText('邮箱验证码')).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '验证并继续' })).not.toBeInTheDocument();

    await user.type(screen.getByLabelText('邮箱'), 'demo@example.com');
    await user.click(screen.getByRole('button', { name: '查询账号' }));

    const username = await screen.findByLabelText('登录用户名');
    expect(username).toHaveValue('demo-user');
    expect(username).toHaveAttribute('readonly');
    expect(lookupBody).toEqual({ email: 'demo@example.com' });
    expect(screen.getByLabelText('邮箱验证码')).toBeInTheDocument();

    const emailField = screen.getByLabelText('邮箱').closest('.password-reset-field')!;
    const usernameField = username.closest('.password-reset-field')!;
    const codeField = screen.getByLabelText('邮箱验证码').closest('.password-reset-field')!;
    expect(emailField.compareDocumentPosition(usernameField) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(usernameField.compareDocumentPosition(codeField) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();

    await user.click(screen.getByRole('button', { name: '发送验证码' }));
    expect(await screen.findByText('验证码已发送，10 分钟内有效。')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /秒后重发/ })).toBeDisabled();
    expect(sentBody).toEqual({ email: 'demo@example.com' });
  });

  it('offers a resend once the configured cooldown has already elapsed', async () => {
    server.use(
      http.get('/api/auth/email-verification/policy', () => HttpResponse.json(ok(policy(true, 0)))),
      http.post(lookupPath, () => HttpResponse.json(ok({ found: true, username: 'demo-user', canReset: true }))),
      http.post(codesPath, () => HttpResponse.json(ok({ challengeId: 'challenge-1', resendAt: '', expiresAt: '' }))),
    );
    renderLogin();
    const user = await openForgot();
    await user.type(await screen.findByLabelText('邮箱'), 'demo@example.com');
    await user.click(screen.getByRole('button', { name: '查询账号' }));
    await user.click(await screen.findByRole('button', { name: '发送验证码' }));

    expect(await screen.findByRole('button', { name: '重新发送' })).toBeEnabled();
  });

  it('reports a missing account without showing the username or code fields', async () => {
    server.use(
      http.get('/api/auth/email-verification/policy', () => HttpResponse.json(ok(policy(true)))),
      http.post(lookupPath, () => HttpResponse.json(ok({ found: false, username: null, canReset: false }))),
    );
    renderLogin();
    const user = await openForgot();
    await user.type(await screen.findByLabelText('邮箱'), 'missing@example.com');
    await user.click(screen.getByRole('button', { name: '查询账号' }));

    expect(await screen.findByText('未找到使用此邮箱的账号，请检查后重试。')).toBeInTheDocument();
    expect(screen.queryByLabelText('登录用户名')).not.toBeInTheDocument();
    expect(screen.queryByLabelText('邮箱验证码')).not.toBeInTheDocument();
  });

  it('shows the username but blocks self-service reset for an ineligible account', async () => {
    server.use(
      http.get('/api/auth/email-verification/policy', () => HttpResponse.json(ok(policy(true)))),
      http.post(lookupPath, () => HttpResponse.json(ok({ found: true, username: 'sso-user', canReset: false }))),
    );
    renderLogin();
    const user = await openForgot();
    await user.type(await screen.findByLabelText('邮箱'), 'sso@example.com');
    await user.click(screen.getByRole('button', { name: '查询账号' }));

    expect(await screen.findByText('此账号无法通过邮箱重置密码，请联系平台管理员。')).toBeInTheDocument();
    expect(screen.getByLabelText('登录用户名')).toHaveValue('sso-user');
    expect(screen.queryByLabelText('邮箱验证码')).not.toBeInTheDocument();
  });

  it('validates the email locally and reports lookup failures with a retryable message', async () => {
    server.use(
      http.get('/api/auth/email-verification/policy', () => HttpResponse.json(ok(policy(true)))),
      http.post(lookupPath, () => HttpResponse.json({
        success: false, code: '10000', message: '服务暂时不可用', traceId: null, data: null,
      }, { status: 500 })),
    );
    renderLogin();
    const user = await openForgot();

    await user.click(await screen.findByRole('button', { name: '查询账号' }));
    expect(await screen.findByText('请输入有效邮箱。')).toBeInTheDocument();

    await user.type(screen.getByLabelText('邮箱'), 'user@example.com');
    await user.click(screen.getByRole('button', { name: '查询账号' }));
    expect(await screen.findByText('服务暂时不可用')).toBeInTheDocument();
  });

  it('requires a sent code before verifying', async () => {
    server.use(
      http.get('/api/auth/email-verification/policy', () => HttpResponse.json(ok(policy(true)))),
      http.post(lookupPath, () => HttpResponse.json(ok({ found: true, username: 'demo-user', canReset: true }))),
    );
    renderLogin();
    const user = await openForgot();
    await user.type(await screen.findByLabelText('邮箱'), 'demo@example.com');
    await user.click(screen.getByRole('button', { name: '查询账号' }));
    await user.click(await screen.findByRole('button', { name: '验证并继续' }));

    expect(await screen.findByText('请先发送验证码并填写')).toBeInTheDocument();
  });

  it('rejects verification when the code field is blank after a code was sent', async () => {
    server.use(
      http.get('/api/auth/email-verification/policy', () => HttpResponse.json(ok(policy(true)))),
      http.post(lookupPath, () => HttpResponse.json(ok({ found: true, username: 'demo-user', canReset: true }))),
      http.post(codesPath, () => HttpResponse.json(ok({ challengeId: 'challenge-1', resendAt: '', expiresAt: '' }))),
    );
    renderLogin();
    const user = await openForgot();
    await user.type(await screen.findByLabelText('邮箱'), 'demo@example.com');
    await user.click(screen.getByRole('button', { name: '查询账号' }));
    await user.click(await screen.findByRole('button', { name: '发送验证码' }));
    await user.click(screen.getByRole('button', { name: '验证并继续' }));

    expect(await screen.findByText('请先发送验证码并填写')).toBeInTheDocument();
    expect(screen.queryByLabelText('新密码')).not.toBeInTheDocument();
  });

  it('rejects a short password and mismatched confirmation before calling the confirm API', async () => {
    let confirmCalls = 0;
    server.use(
      http.get('/api/auth/email-verification/policy', () => HttpResponse.json(ok(policy(true)))),
      http.post(lookupPath, () => HttpResponse.json(ok({ found: true, username: 'demo-user', canReset: true }))),
      http.post(codesPath, () => HttpResponse.json(ok({ challengeId: 'challenge-1', resendAt: '', expiresAt: '' }))),
      http.post(verifyPath, () => HttpResponse.json(ok({ resetProof: 'awevp_reset' }))),
      http.post(confirmPath, () => {
        confirmCalls += 1;
        return HttpResponse.json(ok({ username: 'demo-user' }));
      }),
    );
    renderLogin();
    const user = await openForgot();
    await user.type(await screen.findByLabelText('邮箱'), 'demo@example.com');
    await user.click(screen.getByRole('button', { name: '查询账号' }));
    await user.click(await screen.findByRole('button', { name: '发送验证码' }));
    await user.type(screen.getByLabelText('邮箱验证码'), '123456');
    await user.click(screen.getByRole('button', { name: '验证并继续' }));

    const newPassword = await screen.findByLabelText('新密码');
    const confirmation = screen.getByLabelText('确认新密码');
    await user.type(newPassword, '12345');
    await user.type(confirmation, '12345');
    await user.click(screen.getByRole('button', { name: '重置密码' }));
    expect(await screen.findByText('密码至少6位')).toBeInTheDocument();

    await user.clear(newPassword);
    await user.type(newPassword, 'newpass1');
    await user.clear(confirmation);
    await user.type(confirmation, 'different1');
    await user.click(screen.getByRole('button', { name: '重置密码' }));
    expect(await screen.findByText('两次输入的密码不一致。')).toBeInTheDocument();

    expect(confirmCalls).toBe(0);
    expect(screen.queryByText('密码重置成功')).not.toBeInTheDocument();
  });

  it('verifies the code, enforces the password rules, resets and copies the exact username', async () => {
    let confirmBody: unknown = null;
    server.use(
      http.get('/api/auth/email-verification/policy', () => HttpResponse.json(ok(policy(true)))),
      http.post(lookupPath, () => HttpResponse.json(ok({ found: true, username: 'demo-user', canReset: true }))),
      http.post(codesPath, () => HttpResponse.json(ok({ challengeId: 'challenge-1', resendAt: '', expiresAt: '' }))),
      http.post(verifyPath, () => HttpResponse.json(ok({ resetProof: 'awevp_reset' }))),
      http.post(confirmPath, async ({ request }) => {
        confirmBody = await request.json();
        return HttpResponse.json(ok({ username: 'demo-user' }));
      }),
    );
    renderLogin();
    const loginPassword = await screen.findByLabelText(/^密码\*?$/);
    const user = userEvent.setup();
    await user.type(loginPassword, 'old-secret');
    await user.click(await screen.findByRole('button', { name: '忘记密码？' }));
    await user.type(await screen.findByLabelText('邮箱'), 'demo@example.com');
    await user.click(screen.getByRole('button', { name: '查询账号' }));
    await user.click(await screen.findByRole('button', { name: '发送验证码' }));
    await user.type(screen.getByLabelText('邮箱验证码'), '123456');
    await user.click(screen.getByRole('button', { name: '验证并继续' }));

    expect(await screen.findByLabelText('新密码')).toBeInTheDocument();
    expect(screen.getByLabelText('登录用户名')).toHaveValue('demo-user');
    expect(screen.queryByLabelText('邮箱验证码')).not.toBeInTheDocument();

    await user.type(screen.getByLabelText('新密码'), 'newpass1');
    await user.type(screen.getByLabelText('确认新密码'), 'newpass1');
    await user.click(screen.getByRole('button', { name: '重置密码' }));

    expect(await screen.findByText('密码重置成功')).toBeInTheDocument();
    expect(screen.getByText('请使用新密码登录。')).toBeInTheDocument();
    expect(confirmBody).toEqual({
      email: 'demo@example.com', resetProof: 'awevp_reset', newPassword: 'newpass1',
    });
    expect(loginPassword).toHaveValue('');
    const loginForm = document.querySelector('.auth-login-form') as HTMLElement;
    expect(within(loginForm).queryByText('密码重置成功')).not.toBeInTheDocument();

    const successDialog = screen.getByText('密码重置成功').closest('.ant-modal') as HTMLElement;
    const successUsername = within(successDialog).getByLabelText('登录用户名');
    expect(successUsername).toHaveValue('demo-user');
    const original = Object.getOwnPropertyDescriptor(navigator, 'clipboard');
    const writeText = vi.fn().mockResolvedValue(undefined);
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: { writeText } });
    try {
      await user.click(within(successDialog).getByRole('button', { name: '复制用户名' }));
      expect(await screen.findByText('用户名已复制。')).toBeInTheDocument();
      expect(writeText).toHaveBeenCalledWith('demo-user');
    } finally {
      if (original) Object.defineProperty(navigator, 'clipboard', original);
      else Reflect.deleteProperty(navigator, 'clipboard');
    }

    await user.click(within(successDialog).getByRole('button', { name: /确\s*定/ }));
    await waitFor(() => expect(screen.queryByText('密码重置成功')).not.toBeInTheDocument());
    await waitFor(() => expect(screen.getByRole('button', { name: '忘记密码？' })).toHaveFocus());
  });

  it('keeps the success dialog usable when the clipboard is unavailable', async () => {
    server.use(
      http.get('/api/auth/email-verification/policy', () => HttpResponse.json(ok(policy(true)))),
      http.post(lookupPath, () => HttpResponse.json(ok({ found: true, username: 'demo-user', canReset: true }))),
      http.post(codesPath, () => HttpResponse.json(ok({ challengeId: 'challenge-1', resendAt: '', expiresAt: '' }))),
      http.post(verifyPath, () => HttpResponse.json(ok({ resetProof: 'awevp_reset' }))),
      http.post(confirmPath, () => HttpResponse.json(ok({ username: 'demo-user' }))),
    );
    renderLogin();
    const user = await openForgot();
    await user.type(await screen.findByLabelText('邮箱'), 'demo@example.com');
    await user.click(screen.getByRole('button', { name: '查询账号' }));
    await user.click(await screen.findByRole('button', { name: '发送验证码' }));
    await user.type(screen.getByLabelText('邮箱验证码'), '123456');
    await user.click(screen.getByRole('button', { name: '验证并继续' }));
    await user.type(await screen.findByLabelText('新密码'), 'newpass1');
    await user.type(screen.getByLabelText('确认新密码'), 'newpass1');
    await user.click(screen.getByRole('button', { name: '重置密码' }));

    // user-event 会在 setup 时注入剪贴板桩，不支持的场景在打开成功弹窗后再移除。
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: undefined });
    await user.click(await screen.findByRole('button', { name: '复制用户名' }));
    expect(await screen.findByText('复制失败，请选中用户名手动复制。')).toBeInTheDocument();
  });

  it('discards a late lookup response after the email is edited', async () => {
    let resolveLookup!: (response: Response) => void;
    server.use(
      http.get('/api/auth/email-verification/policy', () => HttpResponse.json(ok(policy(true)))),
      http.post(lookupPath, () => new Promise<Response>((resolve) => { resolveLookup = resolve; })),
    );
    renderLogin();
    const user = await openForgot();
    const email = await screen.findByLabelText('邮箱');
    await user.type(email, 'first@example.com');
    await user.click(screen.getByRole('button', { name: '查询账号' }));
    await waitFor(() => expect(resolveLookup).toBeDefined());

    await user.clear(email);
    await user.type(email, 'second@example.com');
    await act(async () => {
      resolveLookup(HttpResponse.json(ok({ found: true, username: 'late-user', canReset: true })));
    });

    expect(screen.queryByDisplayValue('late-user')).not.toBeInTheDocument();
    expect(screen.queryByLabelText('邮箱验证码')).not.toBeInTheDocument();
  });

  it('discards a late verify response after the email is edited', async () => {
    let resolveVerify!: (response: Response) => void;
    server.use(
      http.get('/api/auth/email-verification/policy', () => HttpResponse.json(ok(policy(true)))),
      http.post(lookupPath, () => HttpResponse.json(ok({ found: true, username: 'demo-user', canReset: true }))),
      http.post(codesPath, () => HttpResponse.json(ok({ challengeId: 'challenge-1', resendAt: '', expiresAt: '' }))),
      http.post(verifyPath, () => new Promise<Response>((resolve) => { resolveVerify = resolve; })),
    );
    renderLogin();
    const user = await openForgot();
    const email = await screen.findByLabelText('邮箱');
    await user.type(email, 'first@example.com');
    await user.click(screen.getByRole('button', { name: '查询账号' }));
    await user.click(await screen.findByRole('button', { name: '发送验证码' }));
    await user.type(screen.getByLabelText('邮箱验证码'), '123456');
    await user.click(screen.getByRole('button', { name: '验证并继续' }));
    await waitFor(() => expect(resolveVerify).toBeDefined());

    await user.clear(email);
    await user.type(email, 'second@example.com');
    await act(async () => {
      resolveVerify(HttpResponse.json(ok({ resetProof: 'awevp_late' })));
    });

    expect(screen.queryByLabelText('新密码')).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '重置密码' })).not.toBeInTheDocument();
  });

  it('switches to the administrator branch when the server reports the switch was turned off', async () => {
    server.use(
      http.get('/api/auth/email-verification/policy', () => HttpResponse.json(ok(policy(true)))),
      http.post(lookupPath, () => HttpResponse.json(ok({ found: true, username: 'demo-user', canReset: true }))),
      http.post(codesPath, () => HttpResponse.json(ok({ challengeId: 'challenge-1', resendAt: '', expiresAt: '' }))),
      http.post(verifyPath, () => HttpResponse.json({
        success: false, code: '51018', message: '平台未开启邮箱验证，无法通过邮箱重置密码', traceId: null, data: null,
      })),
      http.get(contactsPath, () => HttpResponse.json(ok({ administratorContacts: [] }))),
    );
    renderLogin();
    const user = await openForgot();
    await user.type(await screen.findByLabelText('邮箱'), 'demo@example.com');
    await user.click(screen.getByRole('button', { name: '查询账号' }));
    await user.click(await screen.findByRole('button', { name: '发送验证码' }));
    await user.type(screen.getByLabelText('邮箱验证码'), '123456');
    await user.click(screen.getByRole('button', { name: '验证并继续' }));

    expect(await screen.findByText('联系管理员重置密码')).toBeInTheDocument();
    expect(screen.queryByLabelText('邮箱验证码')).not.toBeInTheDocument();
  });

  it.each(['zh-CN', 'en-US'])('renders the forgot entry and the administrator dialog in %s', async (locale) => {
    await act(async () => { await i18n.changeLanguage(locale); });
    server.use(
      http.get('/api/auth/email-verification/policy', () => HttpResponse.json(ok(policy(false)))),
      http.get(contactsPath, () => HttpResponse.json(ok({ administratorContacts: [] }))),
    );
    renderLogin();
    const chinese = locale === 'zh-CN';
    const user = userEvent.setup();
    await user.click(await screen.findByRole('button', { name: chinese ? '忘记密码？' : 'Forgot password?' }));
    expect(await screen.findByText(chinese ? '联系管理员重置密码' : 'Contact an administrator to reset your password')).toBeInTheDocument();
    expect(screen.getByText(chinese ? '请联系平台管理员重置你的密码。' : 'Please contact a platform administrator to reset your password.')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: chinese ? /确\s*定/ : 'OK' })).toBeInTheDocument();
  });
});
