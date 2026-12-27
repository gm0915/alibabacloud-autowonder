import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { createElement } from 'react';
import { act, render, waitFor, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { notification } from 'antd';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { useAuthStore } from '@/shared/auth/store';
import { apiClient, leaveDeletedWorkspace, recoverWorkspaceSession } from './client';
import { AppearanceProvider } from '@/shared/theme/AppearanceProvider';
import { LocaleProvider } from '@/shared/i18n/LocaleProvider';
import { ExecutionApprovalRequired, showExecutionApprovalRequired } from '@/features/workitem/executionApproval';

const failure = (code = '11005', status = 403) => HttpResponse.json({ success: false, code, message: code }, { status });
const ok = (accessToken = 'unbound-access') => HttpResponse.json({ success: true, code: '0', data: { accessToken } });
function bind(id = 7, token = 'bound-access') {
  useAuthStore.getState().setTokens(token, 'refresh-session');
  // 真实会话必然带 user；缺少 user 的半登录快照会被同步逻辑判定为不一致会话。
  useAuthStore.getState().setUser({ id: 21, username: 'bound-user', nickname: 'Bound', email: 'bound@example.com' });
  useAuthStore.getState().setWorkspaceSession(token, { id, name: 'workspace', description: '' }, 'ADMIN');
}
function deferred() {
  let resolve!: () => void;
  const promise = new Promise<void>(done => { resolve = done; });
  return { promise, resolve };
}
beforeEach(() => {
  useAuthStore.getState().clear();
  window.history.replaceState({}, '', '/workspaces/branding');
});
afterEach(() => { notification.destroy(); useAuthStore.getState().clear(); window.history.replaceState({}, '', '/'); });

describe('workspace session recovery', () => {
  it('renders an execution refusal after auth initializes before the appearance provider', async () => {
    await act(async () => {
      useAuthStore.getState().setUser({ id: 21, username: 'bound-user', nickname: 'Bound', email: 'bound@example.com' });
      useAuthStore.getState().setCurrentWorkspace({ id: 7, name: 'workspace', description: '' }, 'ADMIN');
    });
    const blocked = new ExecutionApprovalRequired(100, {
      policy: null, round: null, classification: null, spec: null, grant: null,
      chief: { ready: true, agentId: 77, executorId: 78, reason: null },
      discussionKey: 'cold-start-review',
      executionPreflight: { enabled: true, allowed: false, reason: 'SPEC_CHANGED', discussionKey: 'cold-start-review' },
    });
    render(createElement(LocaleProvider, { guestLocale: 'zh-CN',
      children: createElement(AppearanceProvider, { accent: '#1677ff',
        children: createElement('button', { onClick: () => showExecutionApprovalRequired(blocked) }, 'Continue approved delivery') }) }));
    await userEvent.click(screen.getByRole('button', { name: 'Continue approved delivery' }));
    expect(await screen.findByText('当前执行范围尚未获批，未启动执行')).toBeVisible();
    expect(screen.getByText(/执行材料已变更，需要重新审批/)).toBeVisible();
    expect(screen.getByRole('button', { name: '前往讨论审批' })).toBeVisible();
  });

  it('leaves a deleted current workspace using a background unbound refresh without signing out', async () => {
    bind();
    let payload: unknown;
    let calls = 0;
    server.use(http.post('/api/auth/refresh', async ({ request }) => { calls++; payload = await request.json(); return ok(); }));
    await leaveDeletedWorkspace(8);
    expect(calls).toBe(0);
    expect(useAuthStore.getState().currentWorkspace?.id).toBe(7);
    await leaveDeletedWorkspace(7);
    expect(payload).toEqual({ refreshToken: 'refresh-session', workspaceId: null, userActivity: false });
    expect(useAuthStore.getState().accessToken).toBe('unbound-access');
    expect(useAuthStore.getState().refreshToken).toBe('refresh-session');
    expect(useAuthStore.getState().currentWorkspace).toBeNull();
    expect(window.location.pathname).toBe('/workspaces/branding');
  });

  it.each([200, 403])('recovers concurrent %s failures once and never replays the failed write', async status => {
    bind();
    let refreshes = 0;
    let writes = 0;
    server.use(http.get('/api/recovery-read', () => failure('11005', status)),
      http.delete('/api/recovery-write', () => { writes++; return failure('11005', status); }),
      http.post('/api/auth/refresh', () => { refreshes++; return ok(); }));
    const results = await Promise.allSettled([apiClient.get('/api/recovery-read'), apiClient.delete('/api/recovery-write')]);
    expect(results.every(result => result.status === 'rejected')).toBe(true);
    expect(refreshes).toBe(1);
    expect(writes).toBe(1);
    expect(useAuthStore.getState().accessToken).toBe('unbound-access');
  });

  it('recovers a legacy null local workspace when the JWT still belongs to a deleted workspace', async () => {
    bind(); useAuthStore.getState().clearCurrentWorkspace();
    let refreshes = 0;
    server.use(http.get('/api/recovery-read', () => failure()), http.post('/api/auth/refresh', () => { refreshes++; return ok(); }));
    await expect(apiClient.get('/api/recovery-read')).rejects.toMatchObject({ code: '11005' });
    expect(refreshes).toBe(1);
    expect(useAuthStore.getState().accessToken).toBe('unbound-access');
  });

  it('does not let a late 11005 overwrite another tab before its storage event arrives', async () => {
    bind(); const arrived = deferred(); const release = deferred(); let refreshes = 0;
    server.use(http.get('/api/recovery-read', async () => { arrived.resolve(); await release.promise; return failure(); }),
      http.post('/api/auth/refresh', () => { refreshes++; return ok(); }));
    const request = apiClient.get('/api/recovery-read').catch(error => error);
    await arrived.promise;
    const stored = JSON.parse(localStorage.getItem('aw-auth')!);
    stored.state.accessToken = 'new-space-access'; stored.state.currentWorkspace.id = 8;
    localStorage.setItem('aw-auth', JSON.stringify(stored));
    release.resolve(); await request;
    expect(refreshes).toBe(0);
    expect(useAuthStore.getState().currentWorkspace?.id).toBe(8);
    expect(useAuthStore.getState().accessToken).toBe('new-space-access');
    expect(JSON.parse(localStorage.getItem('aw-auth')!).state.currentWorkspace.id).toBe(8);
  });

  it('does not apply an old recovery token after another tab switches workspace', async () => {
    bind(); const arrived = deferred(); const release = deferred();
    server.use(http.post('/api/auth/refresh', async () => { arrived.resolve(); await release.promise; return ok(); }));
    const recovery = recoverWorkspaceSession(); await arrived.promise;
    const stored = JSON.parse(localStorage.getItem('aw-auth')!);
    stored.state.accessToken = 'space-b-token'; stored.state.currentWorkspace = { id: 8, name: 'B' };
    localStorage.setItem('aw-auth', JSON.stringify(stored));
    release.resolve(); await recovery;
    expect(useAuthStore.getState().currentWorkspace?.id).toBe(8);
    expect(useAuthStore.getState().accessToken).toBe('space-b-token');
  });

  it('keeps the session on a transient refresh failure and offers an explicit retry', async () => {
    bind(); let calls = 0;
    server.use(http.post('/api/auth/refresh', () => ++calls === 1 ? HttpResponse.json({}, { status: 503 }) : ok()));
    await recoverWorkspaceSession();
    expect(useAuthStore.getState().accessToken).toBe('bound-access');
    expect(useAuthStore.getState().refreshToken).toBe('refresh-session');
    await userEvent.click(await screen.findByRole('button', { name: '重试恢复会话' }));
    await waitFor(() => expect(useAuthStore.getState().accessToken).toBe('unbound-access'));
    await waitFor(() => expect(screen.queryByRole('button', { name: '重试恢复会话' })).not.toBeInTheDocument());
    expect(calls).toBe(2);
  });

  it('handles an expired token whose first refresh reports a deleted workspace without replaying its write', async () => {
    bind(); let writes = 0; const payloads: unknown[] = [];
    server.use(http.delete('/api/recovery-write', () => { writes++; return failure('10401', 401); }),
      http.post('/api/auth/refresh', async ({ request }) => { payloads.push(await request.json()); return payloads.length === 1 ? failure() : ok(); }));
    await expect(apiClient.delete('/api/recovery-write')).rejects.toBeDefined();
    expect(payloads).toHaveLength(2);
    expect(payloads[1]).toEqual({ refreshToken: 'refresh-session', workspaceId: null, userActivity: false });
    expect(writes).toBe(1);
    expect(useAuthStore.getState().currentWorkspace).toBeNull();
    expect(useAuthStore.getState().accessToken).toBe('unbound-access');
  });

  it('synchronizes a different tab from the latest storage instead of the event payload', () => {
    bind(); const stored = JSON.parse(localStorage.getItem('aw-auth')!);
    stored.state.accessToken = 'new-tab-token'; stored.state.currentWorkspace = { id: 9, name: 'C' };
    localStorage.setItem('aw-auth', JSON.stringify(stored));
    window.dispatchEvent(new StorageEvent('storage', { key: 'aw-auth', newValue: 'stale-event' }));
    expect(useAuthStore.getState().accessToken).toBe('new-tab-token');
    expect(useAuthStore.getState().currentWorkspace?.id).toBe(9);
  });

  it('only signs out when the refresh endpoint confirms the session is invalid', async () => {
    bind();
    server.use(http.post('/api/auth/refresh', () => failure('10401', 401)));
    await recoverWorkspaceSession();
    expect(useAuthStore.getState().accessToken).toBeNull();
    expect(useAuthStore.getState().refreshToken).toBeNull();
    expect(useAuthStore.getState().currentWorkspace).toBeNull();
  });

  const emailVerification = (status: number) => HttpResponse.json(
    status === 200
      ? { success: false, code: '51001', message: '需要完成邮箱验证', traceId: 'trace-51001' }
      : { success: false, code: '51001' },
    { status },
  );

  it.each([200, 403])('signs out once and never replays when refresh reports 51001 over HTTP %s', async status => {
    bind();
    let refreshes = 0;
    let reads = 0;
    server.use(
      http.get('/api/verification-gated', () => {
        reads += 1;
        return HttpResponse.json({ success: false, code: '10401', message: 'expired' }, { status: 401 });
      }),
      http.post('/api/auth/refresh', () => { refreshes += 1; return emailVerification(status); }),
    );

    await expect(apiClient.get('/api/verification-gated')).rejects.toMatchObject({ code: '51001' });

    expect(refreshes).toBe(1);
    expect(reads).toBe(1);
    expect(useAuthStore.getState().accessToken).toBeNull();
    expect(useAuthStore.getState().refreshToken).toBeNull();
    expect(useAuthStore.getState().user).toBeNull();
  });

  it('completes one refresh and one sign-out for concurrent 401s that report 51001', async () => {
    bind();
    let refreshes = 0;
    const reads: Record<string, number> = {};
    let release!: () => void;
    let started!: () => void;
    const gate = new Promise<void>(done => { release = done; });
    const refreshStarted = new Promise<void>(done => { started = done; });
    server.use(
      http.get('/api/gate-a', () => { reads.a = (reads.a ?? 0) + 1; return failure('10401', 401); }),
      http.get('/api/gate-b', () => { reads.b = (reads.b ?? 0) + 1; return failure('10401', 401); }),
      http.post('/api/auth/refresh', async () => { refreshes += 1; started(); await gate; return emailVerification(200); }),
    );

    const results = Promise.allSettled([apiClient.get('/api/gate-a'), apiClient.get('/api/gate-b')]);
    await refreshStarted;
    await waitFor(() => expect(reads).toEqual({ a: 1, b: 1 }));
    release();
    const settled = await results;

    expect(settled.every(result => result.status === 'rejected'
      && (result.reason as { code?: string }).code === '51001')).toBe(true);
    expect(refreshes).toBe(1);
    expect(reads).toEqual({ a: 1, b: 1 });
    expect(useAuthStore.getState().accessToken).toBeNull();
    expect(useAuthStore.getState().refreshToken).toBeNull();
  });

  it('leaves a replacement session untouched when a stale refresh reports 51001', async () => {
    bind();
    const arrived = deferred();
    const release = deferred();
    let refreshes = 0;
    let reads = 0;
    server.use(
      http.get('/api/stale-gated', () => {
        reads += 1;
        return HttpResponse.json({ success: false, code: '10401' }, { status: 401 });
      }),
      http.post('/api/auth/refresh', async () => {
        refreshes += 1;
        arrived.resolve();
        await release.promise;
        return emailVerification(200);
      }),
    );

    const request = apiClient.get('/api/stale-gated').catch(error => error);
    await arrived.promise;
    const stored = JSON.parse(localStorage.getItem('aw-auth')!);
    stored.state.accessToken = 'replacement-access';
    stored.state.refreshToken = 'replacement-refresh';
    stored.state.currentWorkspace = { id: 8, name: 'B' };
    localStorage.setItem('aw-auth', JSON.stringify(stored));
    window.dispatchEvent(new StorageEvent('storage', { key: 'aw-auth', newValue: 'replaced' }));
    release.resolve();

    const error = await request;
    expect((error as { code?: string }).code).toBe('10401');
    expect(refreshes).toBe(1);
    expect(reads).toBe(1);
    expect(useAuthStore.getState().accessToken).toBe('replacement-access');
    expect(useAuthStore.getState().refreshToken).toBe('replacement-refresh');
    expect(useAuthStore.getState().currentWorkspace?.id).toBe(8);
  });

  it('redirects for email verification only once when several responses report 51001', async () => {
    bind();
    let calls = 0;
    server.use(http.get('/api/verification-envelope', () => {
      calls += 1;
      return HttpResponse.json({ success: false, code: '51001', message: '需要完成邮箱验证' });
    }));

    const results = await Promise.allSettled([
      apiClient.get('/api/verification-envelope'),
      apiClient.get('/api/verification-envelope'),
    ]);

    expect(results.every(result => result.status === 'rejected'
      && (result.reason as { code?: string }).code === '51001')).toBe(true);
    expect(calls).toBe(2);
    expect(useAuthStore.getState().accessToken).toBeNull();
  });
});
