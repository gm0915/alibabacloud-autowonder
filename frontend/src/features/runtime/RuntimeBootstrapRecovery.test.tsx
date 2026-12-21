import { afterEach, beforeEach, expect, it } from 'vitest';
import { act, cleanup, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter } from 'react-router-dom';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { i18n } from '@/shared/i18n';
import { useAuthStore } from '@/shared/auth/store';
import { RuntimeOnboarding } from './RuntimeOnboarding';
import type { RuntimeSummary } from './api';

const instance: RuntimeSummary = { runtimeInstanceId: '91', installationId: 'registered-installation', displayName: 'Offline registered runtime', lifecycleState: 'REGISTERED', admissionState: 'CLOSED', managerOnline: false, desiredRelease: null, observedRelease: null, desiredRevision: '0', observedRevision: '0', lastSeen: null, os: 'linux' };
const capability = { available: true, supportedOs: ['linux', 'macos', 'windows'] as ('linux' | 'macos' | 'windows')[] };
const clients: QueryClient[] = [];
function mount() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } });
  clients.push(client);
  return render(<QueryClientProvider client={client}><MemoryRouter><RuntimeOnboarding instance={instance} capability={capability} /></MemoryRouter></QueryClientProvider>);
}
function rejectBootstrap(data: unknown) {
  server.use(http.post('/api/runtime-instances/91/bootstrap-command', () => HttpResponse.json({ success: false, code: '10001', message: 'Already exchanged', data }, { status: 409 })));
}
beforeEach(async () => {
  await i18n.changeLanguage('zh-CN');
  useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'Space', description: '' }, 'ADMIN');
});
afterEach(async () => { cleanup(); clients.splice(0).forEach(client => client.clear()); await i18n.changeLanguage('zh-CN'); });

it.each(['zh-CN', 'en-US'])('opens same-instance initialization only after typed HTTP recovery and explicit generation (%s)', async locale => {
  await i18n.changeLanguage(locale);
  const copy = locale === 'zh-CN' ? { startup: '启动命令', open: '重新初始化（重新安装）', generate: '生成初始化命令', close: '关 闭' } : { startup: 'Startup command', open: 'Reinitialize (reinstall)', generate: 'Generate initialization command', close: 'Close' };
  rejectBootstrap({ recoveryAction: 'INITIALIZE_CONNECTION' });
  const calls: unknown[] = [];
  server.use(http.post('/api/runtime-instances/91/reinstallation-command', async ({ request }) => {
    calls.push(await request.json());
    return HttpResponse.json({ success: true, code: '0', data: { runtimeInstanceId: '91', displayName: instance.displayName, os: 'linux', command: 'synthetic-replacement-ticket', executable: true, expiresAt: '2099-01-01T00:00:00Z' } });
  }));
  const user = userEvent.setup(); mount();
  expect(screen.queryByRole('button', { name: copy.open })).not.toBeInTheDocument();
  await user.click(screen.getByRole('button', { name: copy.startup }));
  await screen.findByText('Already exchanged');
  await user.click(await screen.findByRole('button', { name: copy.open }));
  const recovery = await screen.findByRole('dialog', { name: copy.open });
  expect(calls).toEqual([]);
  await user.click(within(recovery).getByText('Linux', { exact: true }));
  await user.click(within(recovery).getByRole('button', { name: copy.generate }));
  await within(recovery).findByText('synthetic-replacement-ticket');
  expect(calls).toEqual([{ requestId: expect.any(String), os: 'linux', useOriginalDirectory: true }]);
  await user.click(within(recovery).getAllByRole('button', { name: copy.close }).at(-1)!);
  await waitFor(() => expect(screen.queryByRole('dialog', { name: copy.open })).not.toBeInTheDocument());
  await user.click(screen.getByRole('button', { name: copy.open }));
  expect(screen.queryByText('synthetic-replacement-ticket')).not.toBeInTheDocument();
  expect(calls).toHaveLength(1);
});

it.each([null, {}, { recoveryAction: 'OTHER' }])('does not infer initialization from generic HTTP 409 (%j)', async data => {
  rejectBootstrap(data);
  const user = userEvent.setup(); mount();
  await user.click(screen.getByRole('button', { name: '启动命令' }));
  await screen.findByText('Already exchanged');
  expect(screen.queryByRole('button', { name: '重新初始化（重新安装）' })).not.toBeInTheDocument();
});

it('rechecks ADMIN before opening typed recovery', async () => {
  rejectBootstrap({ recoveryAction: 'INITIALIZE_CONNECTION' });
  const user = userEvent.setup(); mount();
  await user.click(screen.getByRole('button', { name: '启动命令' }));
  const recovery = await screen.findByRole('button', { name: '重新初始化（重新安装）' });
  act(() => useAuthStore.setState({ accessLevel: 'READ_ONLY' }));
  await user.click(recovery);
  expect(screen.queryByRole('dialog', { name: '重新初始化（重新安装）' })).not.toBeInTheDocument();
});
