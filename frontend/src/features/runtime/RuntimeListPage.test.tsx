import { beforeEach, describe, it, expect } from 'vitest';
import { act, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { useAuthStore } from '@/shared/auth/store';
import { RuntimeListPage } from './RuntimeListPage';
const ok = (data: unknown) => HttpResponse.json({ success: true, data });
const instance = { runtimeInstanceId: '1', installationId: 'same-host-a', displayName: 'Alpha', lifecycleState: 'REGISTERED', admissionState: 'CLOSED', managerOnline: false, observedRelease: null, desiredRelease: null, desiredRevision: '0', observedRevision: '0', lastSeen: null };
function show(client = new QueryClient({ defaultOptions: { queries: { retry: false } } })) { render(<QueryClientProvider client={client}><MemoryRouter><RuntimeListPage /></MemoryRouter></QueryClientProvider>); }
async function openMore(rowName = 'Alpha') {
  const row = within((await screen.findByText(rowName)).closest('tr')!);
  await userEvent.setup().click(row.getByRole('button', { name: '更多' }));
}
const cascadeWarning = '删除后，此运行时及其全部执行智能体将立即失效。';
describe('RuntimeListPage', () => {
  beforeEach(() => {
    useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'Space', description: '' }, 'ADMIN');
    server.use(http.get('/api/runtime-instances/installation-contract', () => ok({ newManagedInstall: { enabled: false, reason: 'INSTALLER_NOT_AVAILABLE' } })));
  });
  it('shows independent installations on one host without treating creation as readiness', async () => {
    server.use(http.get('/api/runtime-instances', () => ok([instance, { ...instance, runtimeInstanceId: '2', installationId: 'same-host-b', displayName: 'Beta' }])));
    show();
    expect(await screen.findByText('Alpha')).toBeInTheDocument();
    expect(screen.getByText('Beta')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '创建运行时' })).toBeInTheDocument();
    expect(screen.queryByText('可接收新任务')).not.toBeInTheDocument();
    expect(screen.getAllByText('等待连接').length).toBeGreaterThanOrEqual(2);
  });
  it('shows reported machine metadata and full binding counts including zero on offline records', async () => {
    server.use(http.get('/api/runtime-instances', () => ok([
      { ...instance, os: 'macos', hostname: 'my-mac.local', bindingCount: 0 },
      { ...instance, runtimeInstanceId: '2', displayName: 'Beta', lifecycleState: 'OFFLINE', os: 'linux', hostname: 'build-host', bindingCount: 157 },
    ])));
    show();
    const alpha = within((await screen.findByText('Alpha')).closest('tr')!);
    expect(alpha.getByText('macOS')).toBeInTheDocument();
    expect(alpha.getByText('my-mac.local')).toBeInTheDocument();
    expect(alpha.getByText('0')).toBeInTheDocument();
    const beta = within(screen.getByText('Beta').closest('tr')!);
    expect(beta.getByText('Linux')).toBeInTheDocument();
    expect(beta.getByText('build-host')).toBeInTheDocument();
    expect(beta.getByText('157')).toBeInTheDocument();
  });
  it('constrains long release strings and hides maintenance and destructive actions in More', async () => {
    const release = '0.4.10-local.10001.10078.' + 'a'.repeat(64);
    server.use(http.get('/api/runtime-instances', () => ok([{ ...instance, lifecycleState: 'OFFLINE', observedRelease: release }])));
    show();
    const version = await screen.findByText(release);
    expect(version).toHaveClass('aw-runtime-value');
    expect(screen.getByRole('button', { name: '启动／重新连接' })).toBeInTheDocument();
    expect(screen.queryByText('重新初始化（重新安装）')).not.toBeInTheDocument();
    await openMore();
    expect(screen.getByRole('menuitem', { name: '重新初始化（重新安装）' })).toBeInTheDocument();
    expect(screen.getByRole('menuitem', { name: '删除运行时' })).toBeInTheDocument();
  });
  it('uses retained startup for installed instances even when their lifecycle is registered', async () => {
    server.use(http.get('/api/runtime-instances', () => ok([{ ...instance, observedRelease: '0.4.6', observedRevision: '1' }])));
    show();
    expect(await screen.findByRole('button', { name: '启动／重新连接' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '启动命令' })).not.toBeInTheDocument();
  });
  it('shows management connectivity before the initial readiness check finishes', async () => {
    server.use(http.get('/api/runtime-instances', () => ok([{ ...instance, managerOnline: true }])));
    show();
    expect(await screen.findByText('已连接，暂不可接任务')).toBeInTheDocument();
    expect(screen.queryByText('等待连接')).not.toBeInTheDocument();
    expect(screen.queryByText('可接收新任务')).not.toBeInTheDocument();
  });
  it('keeps a failed check distinct from an offline inventory', async () => {
    server.use(http.get('/api/runtime-instances', () => HttpResponse.json({ success: false, code: '10000', message: 'failed' })));
    show();
    expect(await screen.findByText('运行时状态检查失败，请重试。')).toBeInTheDocument();
    expect(screen.queryByText('管理连接已断开')).not.toBeInTheDocument();
  });
  it('keeps disconnected rows compact and exposes the reason and task guidance on focus', async () => {
    server.use(http.get('/api/runtime-instances', () => ok([{ ...instance, lifecycleState: 'OFFLINE', reasonCode: 'WAITING_RESOURCE' }])));
    show();
    const name = await screen.findByText('Alpha');
    const row = within(name.closest('tr')!);
    const status = row.getByText('管理连接已断开');
    expect(row.queryByRole('alert')).not.toBeInTheDocument();
    expect(status).toHaveAttribute('tabindex', '0');
    expect(screen.queryByRole('tooltip')).not.toBeInTheDocument();
    act(() => { status.focus(); });
    const tooltip = await screen.findByRole('tooltip');
    expect(tooltip).toHaveTextContent('等待可用运行资源。');
    expect(tooltip).toHaveTextContent('已运行的任务继续执行；管理恢复前不能派发新任务。');
  });
  it('does not request administrator APIs for read-only members', () => {
    useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'Space', description: '' }, 'READ_ONLY');
    show();
    expect(screen.getByText('请联系空间管理员管理运行时。')).toBeInTheDocument();
  });
  it.each(['REGISTERED', 'READY', 'OFFLINE', 'WAITING_RESOURCE', 'STOPPED'])('opens read-only information for %s without issuing a registration command', async lifecycleState => {
    const posts: string[] = [];
    server.use(
      http.get('/api/runtime-instances', () => ok([{ ...instance, lifecycleState, managerOnline: ['READY', 'WAITING_RESOURCE'].includes(lifecycleState), admissionState: lifecycleState === 'READY' ? 'OPEN' : 'CLOSED' }])),
      http.post('*', ({ request }) => { posts.push(request.url); return new HttpResponse(null, { status: 418 }); }),
    );
    show();
    await screen.findByText('Alpha');
    if (lifecycleState !== 'READY') await openMore();
    await userEvent.setup().click(screen.getByRole(lifecycleState === 'READY' ? 'button' : 'menuitem', { name: '连接信息' }));
    expect(await screen.findByRole('dialog', { name: '连接信息' })).toHaveTextContent('same-host-a');
    expect(posts).toEqual([]);
  });
  it.each(['READY', 'OFFLINE', 'STOP_REQUESTED', 'STOPPED'])('confirms logical instance deletion in %s and refreshes related inventory', async lifecycleState => {
    let deleted = false;
    const deletes: { path: string; body: string }[] = [];
    const posts: string[] = [];
    const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    const relatedKeys = [['runtime', 1, '1', '0'], ['executors', 2], ['agents', 'inventory'], ['agent-runtime-bindings', 1, 2]];
    relatedKeys.forEach(key => client.setQueryData(key, []));
    server.use(
      http.get('/api/runtime-instances', () => ok(deleted ? [{ ...instance, runtimeInstanceId: '2', displayName: 'Beta' }] : [
        { ...instance, lifecycleState, managerOnline: lifecycleState === 'READY' }, { ...instance, runtimeInstanceId: '2', displayName: 'Beta' },
      ])),
      http.delete('*', async ({ request }) => { deletes.push({ path: new URL(request.url).pathname, body: await request.text() }); deleted = true; return ok(null); }),
      http.post('*', ({ request }) => { posts.push(request.url); return ok(null); }),
    );
    show(client);
    const user = userEvent.setup();
    const row = within((await screen.findByText('Alpha')).closest('tr')!);
    expect(row.queryByRole('button', { name: /删除运行时/ })).not.toBeInTheDocument();
    await openMore();
    await user.click(screen.getByRole('menuitem', { name: /删除运行时/ }));
    expect(await screen.findByText('确认删除运行时「Alpha」？')).toBeInTheDocument();
    expect(screen.getByText(cascadeWarning)).toBeInTheDocument();
    expect(deletes).toEqual([]);
    await user.click(screen.getByRole('button', { name: '确认删除' }));
    await waitFor(() => expect(screen.queryByText('Alpha')).not.toBeInTheDocument());
    expect(screen.getByText('Beta')).toBeInTheDocument();
    expect(deletes).toEqual([{ path: '/api/runtime-instances/1', body: '' }]);
    expect(posts).toEqual([]);
    relatedKeys.forEach(key => expect(client.getQueryState(key)?.isInvalidated).toBe(true));
  });
  it('cancels instance deletion without sending DELETE or refreshing', async () => {
    const deletes: string[] = [];
    let reads = 0;
    server.use(
      http.get('/api/runtime-instances', () => { reads++; return ok([instance]); }),
      http.delete('*', ({ request }) => { deletes.push(request.url); return ok(null); }),
    );
    show();
    const user = userEvent.setup();
    await openMore();
    await user.click(screen.getByRole('menuitem', { name: '删除运行时' }));
    await user.click(screen.getByRole('button', { name: /取\s*消/ }));
    expect(deletes).toEqual([]);
    expect(reads).toBe(1);
    expect(screen.getByText('Alpha')).toBeInTheDocument();
  });
  it('shows the actual DELETE failure and retains the instance row', async () => {
    let reads = 0;
    const deletes: string[] = [];
    server.use(
      http.get('/api/runtime-instances', () => { reads++; return ok([instance]); }),
      http.delete('*', ({ request }) => { deletes.push(new URL(request.url).pathname); return HttpResponse.json({ success: false, code: '10000', message: 'Deletion rejected by inventory' }, { status: 409 }); }),
    );
    show();
    const user = userEvent.setup();
    await openMore();
    await user.click(screen.getByRole('menuitem', { name: '删除运行时' }));
    await user.click(screen.getByRole('button', { name: '确认删除' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Deletion rejected by inventory');
    expect(screen.getByText('Alpha')).toBeInTheDocument();
    expect(screen.getByText('Alpha')).toBeInTheDocument();
    expect(deletes).toEqual(['/api/runtime-instances/1']);
    expect(reads).toBe(1);
  });
  it('disables duplicate deletion only for the pending instance', async () => {
    let finish!: () => void;
    const pending = new Promise<void>(resolve => { finish = resolve; });
    const deletes: string[] = [];
    server.use(
      http.get('/api/runtime-instances', () => ok([instance, { ...instance, runtimeInstanceId: '2', displayName: 'Beta' }])),
      http.delete('*', async ({ request }) => { deletes.push(new URL(request.url).pathname); await pending; return ok(null); }),
    );
    show();
    const user = userEvent.setup();
    await screen.findByText('Alpha');
    await openMore();
    await user.click(screen.getByRole('menuitem', { name: /删除运行时/ }));
    await user.click(screen.getByRole('button', { name: '确认删除' }));
    try {
      await waitFor(() => expect(deletes).toHaveLength(1));
      expect(within(screen.getByText('Alpha').closest('tr')!).getByRole('button', { name: '更多' })).toHaveClass('ant-btn-loading');
      expect(within(screen.getByText('Beta').closest('tr')!).getByRole('button', { name: '更多' })).not.toHaveClass('ant-btn-loading');
      await user.click(within(screen.getByText('Alpha').closest('tr')!).getByRole('button', { name: '更多' }));
      expect(deletes).toEqual(['/api/runtime-instances/1']);
    } finally { await act(async () => { finish(); }); }
    await waitFor(() => expect(within(screen.getByText('Alpha').closest('tr')!).getByRole('button', { name: '更多' })).not.toHaveClass('ant-btn-loading'));
  });
  it('offers startup commands only for instances still waiting for onboarding', async () => {
    server.use(http.get('/api/runtime-instances', () => ok([
      instance,
      { ...instance, runtimeInstanceId: '2', displayName: 'Waiting', lifecycleState: 'WAITING_CONNECTION' },
      { ...instance, runtimeInstanceId: '3', displayName: 'Ready', lifecycleState: 'READY', managerOnline: true, admissionState: 'OPEN' },
      { ...instance, runtimeInstanceId: '4', displayName: 'Offline', lifecycleState: 'OFFLINE' },
    ])));
    show();
    await screen.findByText('Offline');
    expect(screen.getAllByRole('button', { name: '启动命令' })).toHaveLength(2);
    expect(screen.getAllByRole('button', { name: '连接信息' })).toHaveLength(1);
    expect(screen.getAllByRole('button', { name: '更多' })).toHaveLength(4);
  });
  it('recovers exchanged registration without any first heartbeat through a visible reinstall action', async () => {
    const posts: string[]=[];
    server.use(
      http.get('/api/runtime-instances',()=>ok([{...instance,registrationExchanged:true,bindingCount:2}])),
      http.post('/api/runtime-instances/1/reinstallation-command',async({request})=>{
        posts.push(request.url);const body=await request.json() as {useOriginalDirectory:boolean};expect(body.useOriginalDirectory).toBe(true);
        return ok({runtimeInstanceId:'1',displayName:'Alpha',os:'macos',command:'scoped reinstall command',executable:true});
      }),
      http.post('/api/runtime-instances/1/bootstrap-command',()=>{throw new Error('exchanged registration must not renew its first registration');}),
    );
    show();const user=userEvent.setup();
    expect(await screen.findByText('运行时 ID：1')).toBeInTheDocument();
    await user.click(await screen.findByRole('button',{name:'重新初始化（重新安装）'}));
    expect(posts).toEqual([]);expect(screen.queryByRole('button',{name:'启动命令'})).toBeNull();
    await user.click(screen.getByRole('button',{name:'生成初始化命令'}));
    await screen.findByText('scoped reinstall command');expect(posts).toHaveLength(1);
  });

});
