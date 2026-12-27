import { beforeEach, describe, expect, it } from 'vitest';
import { act, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { useAuthStore } from '@/shared/auth/store';
import { i18n } from '@/shared/i18n';
import { formatDateTime } from '@/shared/i18n/format';
import { DEFAULT_BRANDING } from '@/features/platform/brandingApi';
import type { RuntimeSummary } from './api';
import { RuntimeConnectionInfo } from './RuntimeConnectionInfo';

const instance: RuntimeSummary = {
  runtimeInstanceId: '91', installationId: 'synthetic-installation-91', displayName: 'Original installation',
  lifecycleState: 'OFFLINE', admissionState: 'CLOSED', managerOnline: false, desiredRelease: '0.4.3',
  observedRelease: '0.4.1', desiredRevision: '2', observedRevision: '1', lastSeen: '2026-11-30T08:30:00Z',
};
const ok = (data: unknown) => HttpResponse.json({ success: true, data });
let posts: string[];
function show(row = instance) {
  render(<QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}><RuntimeConnectionInfo instance={row} /></QueryClientProvider>);
}
async function open() {
  const user = userEvent.setup();
  await user.click(screen.getByRole('button', { name: '连接信息' }));
  return user;
}

describe('RuntimeConnectionInfo', () => {
  beforeEach(() => {
    posts = [];
    useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'Space', description: '' }, 'ADMIN');
    server.use(
      http.get('/api/platform/branding/public', () => ok({ ...DEFAULT_BRANDING, domain: null, mcpBaseUrl: '' })),
      http.post('*', ({ request }) => { posts.push(request.url); return new HttpResponse(null, { status: 418 }); }),
    );
  });
  it('shows the existing identity and reported data without inventing machine details or issuing commands', async () => {
    show();
    await open();
    expect(await screen.findByText('平台尚未提供配置地址。')).toBeInTheDocument();
    expect(screen.getByText(instance.installationId, { selector: 'code' })).toBeInTheDocument();
    expect(screen.getByText('91')).toBeInTheDocument();
    expect(screen.getByText('Original installation')).toBeInTheDocument();
    expect(screen.getByText('0.4.1')).toBeInTheDocument();
    expect(screen.getByText(window.location.origin)).toBeInTheDocument();
    expect(screen.queryByText('Linux')).not.toBeInTheDocument();
    expect(screen.queryByText('macOS')).not.toBeInTheDocument();
    expect(screen.queryByText(window.location.hostname, { exact: true })).not.toBeInTheDocument();
    expect(screen.getAllByText('尚未上报').length).toBeGreaterThanOrEqual(2);
    expect(screen.getByText('刷新本页不会修改原安装的连接地址。')).toBeInTheDocument();
    expect(screen.getByText('已运行的任务继续执行；管理恢复前不能派发新任务。')).toBeInTheDocument();
    expect(screen.queryByText('平台配置地址与当前访问地址一致。')).not.toBeInTheDocument();
    expect(posts).toEqual([]);
  });
  it('displays a configured cross-origin deployment as sanitized plain text while preserving its path', async () => {
    server.use(http.get('/api/platform/branding/public', () => ok({ ...DEFAULT_BRANDING,
      domain: 'https://synthetic-user:synthetic-password@public.example.test:8443/deployment///?token=synthetic-query-token#synthetic-fragment',
    })));
    show({ ...instance, os: 'linux', hostname: 'reported-runtime-host' });
    await open();
    const address = await screen.findByText('https://public.example.test:8443/deployment');
    expect(address.closest('a')).toBeNull();
    expect(screen.getByText('平台配置地址与当前访问地址不同，请结合部署配置和本机 Manager 的实际配置核对。')).toBeInTheDocument();
    expect(screen.getByText('reported-runtime-host')).toBeInTheDocument();
    expect(screen.getByText('Linux')).toBeInTheDocument();
    for (const secret of ['synthetic-user', 'synthetic-password', 'synthetic-query-token', 'synthetic-fragment']) expect(document.body.textContent).not.toContain(secret);
    expect(posts).toEqual([]);
  });
  it.each([
    { domain: 'javascript:alert(1)', mcpBaseUrl: DEFAULT_BRANDING.mcpBaseUrl },
    { domain: 'file:///synthetic', mcpBaseUrl: DEFAULT_BRANDING.mcpBaseUrl },
    { domain: null, mcpBaseUrl: 'https://public.example.test/unexpected-path' },
  ])('does not turn an invalid branding address into a confirmed fallback: %j', async fields => {
    server.use(http.get('/api/platform/branding/public', () => ok({ ...DEFAULT_BRANDING, ...fields })));
    show();
    await open();
    expect(await screen.findByText('平台提供的配置地址不可用，请联系管理员核对部署配置。')).toBeInTheDocument();
    expect(screen.queryByText('平台配置地址与当前访问地址一致。')).not.toBeInTheDocument();
    // Community has no fallback domain. Invalid inputs must leave only the actual browser address.
    expect(DEFAULT_BRANDING.domain).toBeNull();
    expect(screen.queryByText('平台配置地址', { exact: true })).not.toBeInTheDocument();
    expect(screen.queryByText(fields.domain ?? fields.mcpBaseUrl, { exact: true })).not.toBeInTheDocument();
    expect(screen.getAllByText(window.location.origin)).toHaveLength(1);
    expect(posts).toEqual([]);
  });
  it('confirms a real matching configuration once without duplicating the address', async () => {
    server.use(http.get('/api/platform/branding/public', () => ok({ ...DEFAULT_BRANDING, domain: window.location.origin })));
    show();
    await open();
    expect(await screen.findByText('平台配置地址与当前访问地址一致。')).toBeInTheDocument();
    expect(screen.getAllByText(window.location.origin)).toHaveLength(1);
    expect(screen.queryByText('平台配置地址', { exact: true })).not.toBeInTheDocument();
  });
  it('keeps identity available while branding loads and reports a failed address lookup honestly', async () => {
    let finish!: (response: Response) => void;
    server.use(http.get('/api/platform/branding/public', () => new Promise<Response>(resolve => { finish = resolve; })));
    show();
    await open();
    expect(await screen.findByText('正在读取平台配置地址…')).toBeInTheDocument();
    expect(screen.getByText(instance.installationId, { selector: 'code' })).toBeInTheDocument();
    await act(async () => { finish(HttpResponse.json({ success: false, code: '10000', message: 'synthetic branding unavailable' }, { status: 503 })); });
    expect(await screen.findByText('暂时无法读取平台配置地址，仍可核对实例标识和已上报信息。')).toBeInTheDocument();
    expect(screen.queryByText('平台配置地址与当前访问地址一致。')).not.toBeInTheDocument();
    expect(posts).toEqual([]);
  });
  it('respects an intentionally stopped instance without offering restart or promising running tasks continue', async () => {
    show({ ...instance, lifecycleState: 'STOPPED' });
    await open();
    expect(await screen.findByText('此实例已停止。这里仅用于核对连接信息，请先确认停止原因。')).toBeInTheDocument();
    expect(screen.queryByText('已运行的任务继续执行；管理恢复前不能派发新任务。')).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /重启|恢复|启动命令/ })).not.toBeInTheDocument();
    expect(posts).toEqual([]);
  });
  it('updates the drawer labels and reported timestamp when the locale changes', async () => {
    show();
    await open();
    expect(screen.getByText(formatDateTime(instance.lastSeen!))).toBeInTheDocument();
    try {
      await act(async () => { await i18n.changeLanguage('en-US'); });
      await waitFor(() => expect(screen.getByRole('dialog', { name: 'Connection information' })).toBeInTheDocument());
      expect(screen.getByText(formatDateTime(instance.lastSeen!))).toBeInTheDocument();
      expect(screen.getByText('Refreshing this page does not change the existing installation\'s connection address.')).toBeInTheDocument();
    } finally { await act(async () => { await i18n.changeLanguage('zh-CN'); }); }
  });
});
