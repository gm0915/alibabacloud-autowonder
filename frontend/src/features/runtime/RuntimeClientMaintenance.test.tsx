import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { useAuthStore } from '@/shared/auth/store';
import { copyTextToClipboard } from '@/shared/lib/clipboard';
import { RuntimeClientMaintenance } from './RuntimeClientMaintenance';
import type { RuntimeClientMaintenancePlan, RuntimeSummary } from './api';

vi.mock('@/shared/lib/clipboard', () => ({ copyTextToClipboard: vi.fn() }));
const instance: RuntimeSummary = { runtimeInstanceId: '9', installationId: 'existing', displayName: 'Alpha', lifecycleState: 'READY', admissionState: 'OPEN', managerOnline: true, desiredRelease: '0.4.1', observedRelease: '0.4.1', desiredRevision: '1', observedRevision: '1', lastSeen: null };
const target: RuntimeClientMaintenancePlan = { runtimeInstanceId: '9', installationId: 'existing', endpoint: 'https://runtime.example', os: 'darwin', currentVersion: '0.4.1', recommendedVersion: '0.4.2', targetVersion: '0.4.2', targetDigest: 'b'.repeat(64), action: 'UPGRADE', reason: null, managerOnline: true, managerEpoch: '3', lifecycleState: 'READY', activeOperation: null, command: 'existing-instance-maintenance-command' };
function show(plan: RuntimeClientMaintenancePlan = target) {
  server.use(http.get('/api/runtime-instances/9/client-maintenance', () => HttpResponse.json({ success: true, data: plan })));
  return render(<QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}><RuntimeClientMaintenance instance={instance} /></QueryClientProvider>);
}
describe('Runtime client maintenance', () => {
  beforeEach(() => {
    useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'Space', description: '' }, 'ADMIN');
    vi.mocked(copyTextToClipboard).mockResolvedValue(true);
  });
  it('keeps the command accessible offline without registering or upgrading', async () => {
    const posts: string[] = [];
    server.use(http.post('*', ({ request }) => { posts.push(request.url); return new HttpResponse(null, { status: 418 }); }));
    show({ ...target, managerOnline: false });
    const user = userEvent.setup();
    await user.click(screen.getByRole('button', { name: '启动／重新连接' }));
    const dialog = await screen.findByRole('dialog');
    await waitFor(() => expect(within(dialog).getByText('existing-instance-maintenance-command')).toBeVisible());
    expect(within(dialog).getByText('https://runtime.example')).toBeVisible();
    expect(within(dialog).getByText(/命令会自动查找此运行时的安装目录/)).toBeVisible();
    expect(within(dialog).getByRole('button', { name: '排空并升级实例' })).toBeDisabled();
    await user.click(within(dialog).getByRole('button', { name: '复制升级／重连命令' }));
    expect(copyTextToClipboard).toHaveBeenCalledWith(target.command);
    expect(posts).toEqual([]);
  });
  it('shows the reported installation directory and copies the matching command offline', async () => {
    const installationDirectory = "/Users/test/workspace/runtime ' alpha";
    const command = "export AUTOWONDER_MANAGED_ROOT='/Users/test/workspace/runtime'; runtime maintain";
    show({ ...target, managerOnline: false, installationDirectory, command });
    const user = userEvent.setup();
    await user.click(screen.getByRole('button', { name: '启动／重新连接' }));
    const dialog = await screen.findByRole('dialog');
    await waitFor(() => expect(within(dialog).getByText(installationDirectory)).toBeVisible());
    expect(within(dialog).getByText('最近上报的安装目录')).toBeVisible();
    expect(within(dialog).getByText(/命令已使用当前安装最近上报/)).toBeVisible();
    await user.click(within(dialog).getByRole('button', { name: '复制升级／重连命令' }));
    expect(copyTextToClipboard).toHaveBeenCalledWith(command);
  });
  it('only submits after confirmation and includes the exact displayed target', async () => {
    const posts: unknown[] = [];
    server.use(http.post('/api/runtime-instances/9/operations', async ({ request }) => { posts.push(await request.json()); return HttpResponse.json({ success: true, data: { requestId: 'queued' } }); }));
    show();const user = userEvent.setup();
    await user.click(screen.getByRole('button', { name: '启动／重新连接' }));
    await screen.findByText(target.command!);expect(posts).toEqual([]);
    await user.click(screen.getByRole('button', { name: '排空并升级实例' }));
    await waitFor(() => expect(posts).toHaveLength(1));
    expect(posts[0]).toMatchObject({ requestId: expect.any(String), operationType: 'UPGRADE', targetRelease: '0.4.2', targetDigest: target.targetDigest });
  });
  it('does not offer a downgrade but still copies a reconnect command', async () => {
    show({ ...target, currentVersion: '0.4.3', targetVersion: null, targetDigest: null, action: 'RECONNECT', reason: 'NO_NEWER_RELEASE' });
    await userEvent.setup().click(screen.getByRole('button', { name: '启动／重新连接' }));
    await waitFor(() => expect(screen.getByText(/不会降级/)).toBeVisible());
    expect(screen.queryByRole('button', { name: '排空并升级实例' })).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: '复制升级／重连命令' })).toBeEnabled();
  });
  it('retains an active stop and does not allow a competing upgrade', async () => {
    show({ ...target, reason: 'OPERATION_ACTIVE', activeOperation: { requestId: 'stop', operationType: 'STOP', phase: 'WAITING_FOR_IDLE', targetRelease: '0.4.1', targetDigest: 'a'.repeat(64), updatedAt: null } });
    await userEvent.setup().click(screen.getByRole('button', { name: '启动／重新连接' }));
    await waitFor(() => expect(screen.getByText(/不会取消停止请求/)).toBeVisible());
    expect(screen.getByRole('button', { name: '排空并升级实例' })).toBeDisabled();
    expect(screen.getByRole('status')).toHaveTextContent('等待当前任务结束');
  });
  it('reports clipboard failure instead of announcing success', async () => {
    vi.mocked(copyTextToClipboard).mockResolvedValue(false);show();const user = userEvent.setup();
    await user.click(screen.getByRole('button', { name: '启动／重新连接' }));
    await user.click(await screen.findByRole('button', { name: '复制升级／重连命令' }));
    expect(await screen.findByText('复制失败，请手动复制命令。')).toBeVisible();
  });
  it('does not retain a previous instance command when switching instance', async () => {
    const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    server.use(http.get('/api/runtime-instances/9/client-maintenance', () => HttpResponse.json({ success: true, data: target })),
      http.get('/api/runtime-instances/10/client-maintenance', () => HttpResponse.json({ success: true, data: { ...target, runtimeInstanceId: '10', command: 'other-instance-command' } })));
    const view = render(<QueryClientProvider client={client}><RuntimeClientMaintenance instance={instance} /></QueryClientProvider>);
    await userEvent.setup().click(screen.getByRole('button', { name: '启动／重新连接' }));await screen.findByText(target.command!);
    view.rerender(<QueryClientProvider client={client}><RuntimeClientMaintenance instance={{ ...instance, runtimeInstanceId: '10' }} /></QueryClientProvider>);
    await screen.findByText('other-instance-command');expect(screen.queryByText(target.command!)).not.toBeInTheDocument();
  });
});
