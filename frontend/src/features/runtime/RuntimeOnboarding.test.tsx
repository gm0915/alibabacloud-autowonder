import { afterEach, beforeEach, describe, it, expect, vi } from 'vitest';
import { render, screen, within, cleanup, act } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { message } from 'antd';
import { useAuthStore } from '@/shared/auth/store';
import { ApiError } from '@/shared/types/common';
import { copyTextToClipboard } from '@/shared/lib/clipboard';
import { RuntimeOnboarding } from './RuntimeOnboarding';
import { createRuntimeBootstrap, getRuntimeBootstrapCommand, getRuntimeReinstallationCommand, getRuntime, type RuntimeDetail, type RuntimeBootstrapCapability, type RuntimeBootstrapCommand, type RuntimeSummary } from './api';
vi.mock('./api', async importOriginal => ({ ...await importOriginal<typeof import('./api')>(), createRuntimeBootstrap: vi.fn(), getRuntimeBootstrapCommand: vi.fn(), getRuntimeReinstallationCommand: vi.fn(), getRuntime: vi.fn(() => Promise.resolve({ instance: { managerOnline: false } })) }));
vi.mock('@/shared/lib/clipboard', () => ({ copyTextToClipboard: vi.fn() }));
const capability: RuntimeBootstrapCapability = { available: true, supportedOs: ['macos', 'linux', 'windows'] };
const result: RuntimeBootstrapCommand = { runtimeInstanceId: '9', displayName: 'Development', os: 'linux', command: '# Linux demo', executable: false, previewOnly: true };
const instance: RuntimeSummary = { runtimeInstanceId: '9', installationId: 'existing-installation', displayName: 'Development', lifecycleState: 'REGISTERED', admissionState: 'CLOSED', managerOnline: false, desiredRelease: null, observedRelease: null, desiredRevision: '0', observedRevision: '0', lastSeen: null, os: 'linux' };
beforeEach(() => { vi.resetAllMocks(); useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'Space', description: '' }, 'ADMIN'); });
afterEach(async () => { cleanup(); await act(async () => { message.destroy(); }); });
function mount(value: RuntimeBootstrapCapability | undefined = capability, existing?: RuntimeSummary) { return render(<QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } })}><MemoryRouter><RuntimeOnboarding capability={value} onPrepared={vi.fn()} instance={existing} /></MemoryRouter></QueryClientProvider>); }
describe('RuntimeOnboarding', () => {
  it('shows a command failure and a recovery route instead of claiming the environment is unsupported', async () => {
    vi.mocked(getRuntimeBootstrapCommand).mockRejectedValue(new Error('Initialization is required'));
    const user = userEvent.setup(); mount(capability, instance);
    await user.click(screen.getByRole('button', { name: '启动命令' }));
    expect(await screen.findByText('Initialization is required')).toBeInTheDocument();
    expect(screen.queryByText('此环境尚未提供一键接入能力，暂不能生成可执行命令。')).not.toBeInTheDocument();
    expect(screen.getByRole('link', { name: '查看运行时' })).toHaveAttribute('href', '/runtimes/9');
    expect(screen.getByRole('button', { name: '复制启动命令' })).toBeDisabled();
    expect(createRuntimeBootstrap).not.toHaveBeenCalled();
  });
  it('acknowledges a connected client while task admission is still closed', async () => {
    vi.mocked(getRuntimeBootstrapCommand).mockResolvedValue(result);
    vi.mocked(getRuntime).mockResolvedValue({ instance: { ...instance, managerOnline: true, lifecycleState: 'RECOVERING', admissionState: 'CLOSED' } } as RuntimeDetail);
    const user = userEvent.setup(); mount(capability, instance);
    await user.click(screen.getByRole('button', { name: '启动命令' }));
    expect(await screen.findByText('客户端已连接')).toBeInTheDocument();
    expect(screen.queryByText('等待连接')).not.toBeInTheDocument();
    expect(screen.getByText('平台已收到客户端连接，目前尚不可接收新任务。请在运行时详情查看准备进度或处理提示。')).toBeInTheDocument();
    expect(screen.queryByText('运行时已连接，可以创建执行智能体。')).not.toBeInTheDocument();
  });
  it('creates with only name and target OS, preserving retry identity and never copying a demo command', async () => {
    vi.mocked(createRuntimeBootstrap).mockRejectedValueOnce(new Error('temporary failure')).mockResolvedValueOnce({ ...result, recommendedVersion: "0.4.7" });
    const user = userEvent.setup(); mount();
    await user.click(screen.getByRole('button', { name: '创建运行时' }));
    expect(screen.queryByLabelText('安装文件私有目录')).not.toBeInTheDocument();
    expect(screen.queryByLabelText('专用运行用户')).not.toBeInTheDocument();
    await user.type(screen.getByLabelText('名称'), 'Development');
    await user.click(screen.getByText('Linux'));
    await user.click(screen.getAllByRole('button', { name: '创建运行时' }).at(-1)!);
    await screen.findByText('temporary failure');
    expect(screen.getByLabelText('名称')).toBeDisabled();
    expect(screen.getByRole('radio', { name: 'Windows' })).toBeDisabled();
    const first = vi.mocked(createRuntimeBootstrap).mock.calls[0][0];
    expect(first).toEqual({ requestId: expect.any(String), displayName: 'Development', os: 'linux' });
    await user.click(screen.getAllByRole('button', { name: '创建运行时' }).at(-1)!);
    await screen.findByText('# Linux demo');
    expect(screen.getByText('目标版本 0.4.7')).toBeInTheDocument();
    expect(vi.mocked(createRuntimeBootstrap).mock.calls[1][0]).toEqual(first);
    expect(screen.getByRole('button', { name: '复制启动命令' })).toBeDisabled();
  });
  it('never shows a previous OS command while requesting a different OS', async () => {
    vi.mocked(createRuntimeBootstrap).mockResolvedValue(result);
    let resolve!: (value: RuntimeBootstrapCommand) => void;
    vi.mocked(getRuntimeBootstrapCommand).mockImplementation(() => new Promise<RuntimeBootstrapCommand>(r => { resolve = r; }));
    const user = userEvent.setup(); mount(); await user.click(screen.getByRole('button', { name: '创建运行时' }));
    await user.type(screen.getByLabelText('名称'), 'Development'); await user.click(screen.getByText('Linux'));
    await user.click(screen.getAllByRole('button', { name: '创建运行时' }).at(-1)!); await screen.findByText('# Linux demo');
    await user.click(screen.getByText('Windows'));
    expect(screen.queryByText('# Linux demo')).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: '复制启动命令' })).toBeDisabled();
    expect(getRuntimeBootstrapCommand).toHaveBeenCalledWith('9', { requestId: expect.any(String), os: 'windows' });
    resolve({ ...result, os: 'windows', command: '# PowerShell demo' });
    expect(await screen.findByText('# PowerShell demo')).toBeInTheDocument();
    await user.click(screen.getByText('macOS'));
    expect(getRuntimeBootstrapCommand).toHaveBeenLastCalledWith('9', { requestId: expect.any(String), os: 'macos' });
  });
  it('disables an expired real command and can regenerate it for the selected OS', async () => {
    vi.mocked(createRuntimeBootstrap).mockResolvedValue({ ...result, previewOnly: false, executable: true, expiresAt: '2000-01-01T00:00:00Z' });
    vi.mocked(getRuntimeBootstrapCommand).mockResolvedValue({ ...result, previewOnly: false, executable: true, command: 'issued-command', expiresAt: '2099-01-01T00:00:00Z' });
    const user = userEvent.setup(); mount(); await user.click(screen.getByRole('button', { name: '创建运行时' }));
    await user.type(screen.getByLabelText('名称'), 'Development'); await user.click(screen.getByText('Linux'));
    await user.click(screen.getAllByRole('button', { name: '创建运行时' }).at(-1)!);
    await screen.findByText('此命令已过期，请重新生成后使用。');
    expect(screen.getByRole('button', { name: '复制启动命令' })).toBeDisabled();
    await user.click(screen.getByRole('button', { name: '重新生成命令' }));
    await screen.findByText('issued-command');
    expect(screen.getByRole('button', { name: '复制启动命令' })).not.toBeDisabled();
  });
  it('does not call the legacy installer or create a runtime when bootstrap is unavailable', async () => {
    const user = userEvent.setup(); mount({ available: false, supportedOs: [] });
    await user.click(screen.getByRole('button', { name: '创建运行时' }));
    expect(screen.getAllByRole('button', { name: '创建运行时' }).at(-1)).toBeDisabled();
    expect(screen.getByText('此环境尚未提供一键接入能力，暂不能生成可执行命令。')).toBeInTheDocument();
    expect(createRuntimeBootstrap).not.toHaveBeenCalled();
  });
  it('recovers a fresh command for an existing instance after remounting without creating another runtime', async () => {
    vi.mocked(getRuntimeBootstrapCommand).mockResolvedValue({ ...result, previewOnly: false, executable: true, command: 'first-command' });
    const user = userEvent.setup(); const view = mount(capability, instance);
    expect(getRuntimeBootstrapCommand).not.toHaveBeenCalled();
    await user.click(screen.getByRole('button', { name: '启动命令' }));
    expect(await screen.findByText('first-command')).toBeInTheDocument();
    expect(screen.queryByLabelText('名称')).not.toBeInTheDocument();
    const firstRequest = vi.mocked(getRuntimeBootstrapCommand).mock.calls[0];
    expect(firstRequest).toEqual(['9', { requestId: expect.any(String), os: 'linux' }]);
    view.unmount();
    vi.mocked(getRuntimeBootstrapCommand).mockResolvedValue({ ...result, previewOnly: false, executable: true, command: 'fresh-command' });
    mount(capability, instance);
    expect(screen.queryByText('first-command')).not.toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: '启动命令' }));
    expect(await screen.findByText('fresh-command')).toBeInTheDocument();
    expect(vi.mocked(getRuntimeBootstrapCommand).mock.calls[1][0]).toBe('9');
    expect(vi.mocked(getRuntimeBootstrapCommand).mock.calls[1][1].requestId).not.toBe(firstRequest[1].requestId);
    expect(createRuntimeBootstrap).not.toHaveBeenCalled();
  });
  it.each([true, false])('shows a success message only when the startup command was copied (success=%s)', async success => {
    const command = 'synthetic-startup-command';
    vi.mocked(getRuntimeBootstrapCommand).mockResolvedValue({ ...result, previewOnly: false, executable: true, command });
    vi.mocked(copyTextToClipboard).mockResolvedValue(success);
    const user = userEvent.setup(); mount(capability, instance);
    await user.click(screen.getByRole('button', { name: '启动命令' }));
    await screen.findByText(command);
    await user.click(screen.getByRole('button', { name: '复制启动命令' }));
    expect(copyTextToClipboard).toHaveBeenCalledWith(command);
    if (success) {
      expect(await screen.findByText('启动命令已复制')).toBeInTheDocument();
      expect(screen.queryByText('复制失败，请手动复制命令。')).not.toBeInTheDocument();
    } else {
      expect(await screen.findByText('复制失败，请手动复制命令。')).toBeInTheDocument();
      expect(screen.queryByText('启动命令已复制')).not.toBeInTheDocument();
    }
  });
  it('clears a possibly invalidated command after regeneration fails and permits retry', async () => {
    vi.mocked(getRuntimeBootstrapCommand)
      .mockResolvedValueOnce({ ...result, previewOnly: false, executable: true, command: 'old-command' })
      .mockRejectedValueOnce(new Error('renewal failed'))
      .mockResolvedValueOnce({ ...result, previewOnly: false, executable: true, command: 'new-command' });
    const user = userEvent.setup(); mount(capability, instance);
    await user.click(screen.getByRole('button', { name: '启动命令' }));
    await screen.findByText('old-command');
    await user.click(screen.getByRole('button', { name: '重新生成命令' }));
    await screen.findByText('renewal failed');
    expect(screen.queryByText('old-command')).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: '复制启动命令' })).toBeDisabled();
    await user.click(screen.getByRole('button', { name: '重新生成命令' }));
    await screen.findByText('new-command');
    expect(screen.getByRole('button', { name: '复制启动命令' })).toBeEnabled();
  });
  it('finishes issuing one command before allowing another system to rotate its credential', async () => {
    let resolveWindows!: (value: RuntimeBootstrapCommand) => void;
    vi.mocked(getRuntimeBootstrapCommand)
      .mockResolvedValueOnce(result)
      .mockImplementationOnce(() => new Promise<RuntimeBootstrapCommand>(r => { resolveWindows = r; }))
      .mockResolvedValueOnce({ ...result, os: 'macos', command: '# macOS demo' });
    const user = userEvent.setup(); mount(capability, instance);
    await user.click(screen.getByRole('button', { name: '启动命令' }));
    await screen.findByText('# Linux demo');
    await user.click(screen.getByText('Windows'));
    expect(screen.getByRole('radio', { name: 'macOS' })).toBeDisabled();
    expect(screen.getByRole('button', { name: '复制启动命令' })).toBeDisabled();
    await user.click(screen.getByText('macOS'));
    expect(getRuntimeBootstrapCommand).toHaveBeenCalledTimes(2);
    await act(async () => resolveWindows({ ...result, os: 'windows', command: '# Windows demo' }));
    await screen.findByText('# Windows demo');
    await user.click(screen.getByText('macOS'));
    await screen.findByText('# macOS demo');
    expect(getRuntimeBootstrapCommand).toHaveBeenLastCalledWith('9', { requestId: expect.any(String), os: 'macos' });
    expect(screen.getByText('# macOS demo')).toBeInTheDocument();
  });
  it('opens reinstallation directly and generates a replacement command for a rejected registration', async () => {
    vi.mocked(getRuntimeBootstrapCommand).mockRejectedValueOnce(new ApiError('10001', 'already registered', null, { recoveryAction: 'INITIALIZE_CONNECTION' }));
    vi.mocked(getRuntimeReinstallationCommand).mockResolvedValue({...result,command:'# replacement demo'});
    const user=userEvent.setup();mount(capability,instance);await user.click(screen.getByRole('button',{name:'启动命令'}));
    const recovery=await screen.findByRole('button',{name:'重新初始化（重新安装）'});
    expect(screen.getByRole('button',{name:'复制启动命令'})).toBeDisabled();
    expect(screen.queryByText('等待连接')).not.toBeInTheDocument();
    await user.click(recovery);
    const dialog=await screen.findByRole('dialog',{name:'重新初始化（重新安装）'});
    expect(within(dialog).getByText('运行时 ID：9')).toBeInTheDocument();
    expect(getRuntimeReinstallationCommand).not.toHaveBeenCalled();
    await user.click(within(dialog).getByRole('button',{name:'生成初始化命令'}));
    expect(await within(dialog).findByText('# replacement demo')).toBeInTheDocument();
    expect(getRuntimeReinstallationCommand).toHaveBeenCalledWith('9',{requestId:expect.any(String),os:expect.stringMatching(/linux|macos|windows/),useOriginalDirectory:true});
  });

});
