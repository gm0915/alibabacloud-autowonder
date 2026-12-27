import { beforeEach, expect, it, vi } from 'vitest';
import { act, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { useAuthStore } from '@/shared/auth/store';
import { copyTextToClipboard } from '@/shared/lib/clipboard';
import { i18n } from '@/shared/i18n';
import { RuntimeReinstallation } from './RuntimeReinstallation';

vi.mock('@/shared/lib/clipboard', () => ({ copyTextToClipboard: vi.fn().mockResolvedValue(true) }));
beforeEach(() => { vi.clearAllMocks(); });
beforeEach(() => useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'Space', description: '' }, 'ADMIN'));
it('only issues an initialization command after an explicit request and clears it on close', async () => {
  const calls: unknown[] = [];
  server.use(http.post('/api/runtime-instances/21/reinstallation-command', async ({ request }) => {
    calls.push(await request.json());
    return HttpResponse.json({ success: true, data: { runtimeInstanceId: '21', os: 'macos', displayName: 'Keep me', command: 'npx -y managed connect --token fixture-ticket', executable: true, expiresAt: new Date(Date.now() + 600000).toISOString(), recommendedVersion: '0.4.3' } });
  }));
  render(<RuntimeReinstallation id="21" buttonType="default" />); const user = userEvent.setup();
  await user.click(screen.getByRole('button', { name: '重新初始化（重新安装）' })); expect(calls).toEqual([]);
  await user.click(screen.getByRole('button', { name: '生成初始化命令' }));
  await screen.findByText('npx -y managed connect --token fixture-ticket'); expect(calls).toHaveLength(1);
  await user.click(screen.getByRole('button', { name: '复制初始化命令' }));
  expect(copyTextToClipboard).toHaveBeenCalledWith('npx -y managed connect --token fixture-ticket');
  await user.click(within(screen.getByRole('dialog')).getByRole('button', { name: '关 闭' }));
  await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  await user.click(screen.getByRole('button', { name: '重新初始化（重新安装）' }));
  expect(screen.queryByText('npx -y managed connect --token fixture-ticket')).toBeNull(); expect(calls).toHaveLength(1);
});
it('keeps a generation failure visible and permits another attempt', async () => {
  server.use(http.post('/api/runtime-instances/21/reinstallation-command', () => new HttpResponse(null, { status: 503 })));
  render(<RuntimeReinstallation id="21" buttonType="default" />); const user = userEvent.setup();
  await user.click(screen.getByRole('button', { name: '重新初始化（重新安装）' })); await user.click(screen.getByRole('button', { name: '生成初始化命令' }));
  await screen.findByText('初始化命令生成失败，请刷新后重试。'); expect(screen.getByRole('button', { name: '生成初始化命令' })).toBeEnabled();
});

it('shows and copies the original directory, then requires a new command after changing installation location', async () => {
  const directory="/Users/test/workspace/runtime ' alpha";
  const calls: { useOriginalDirectory: boolean }[]=[];
  const originalCommand="export AUTOWONDER_MANAGED_ROOT='original-root'\nnpx managed connect";
  server.use(http.post('/api/runtime-instances/21/reinstallation-command', async ({request}) => {
    const body=await request.json() as {useOriginalDirectory: boolean}; calls.push(body);
    return HttpResponse.json({success:true,data:{runtimeInstanceId:'21',os:'macos',displayName:'Client',executable:true,
      command:body.useOriginalDirectory?originalCommand:'npx managed connect on-new-machine',
      installationDirectory:body.useOriginalDirectory?directory:null}});
  }));
  render(<RuntimeReinstallation id="21" buttonType="default" />);const user=userEvent.setup();
  await user.click(screen.getByRole('button',{name:'重新初始化（重新安装）'}));
  const location=screen.getByRole('checkbox',{name:'复用原安装目录（在原机器安装新版本）'});
  expect(location).toBeChecked();await user.click(screen.getByRole('button',{name:'生成初始化命令'}));
  await screen.findByText(directory);expect(calls[0].useOriginalDirectory).toBe(true);
  await user.click(screen.getByRole('button',{name:'复制初始化命令'}));expect(copyTextToClipboard).toHaveBeenLastCalledWith(originalCommand);
  await user.click(location);expect(screen.queryByText(directory)).toBeNull();expect(screen.queryByRole('button',{name:'复制初始化命令'})).toBeNull();
  await user.click(screen.getByRole('button',{name:'生成初始化命令'}));await screen.findByText('npx managed connect on-new-machine');
  expect(calls[1].useOriginalDirectory).toBe(false);expect(screen.queryByText(directory)).toBeNull();
});
it('explains automatic selection when the original directory was not reported', async () => {
  server.use(http.post('/api/runtime-instances/21/reinstallation-command', () => HttpResponse.json({success:true,data:{runtimeInstanceId:'21',os:'macos',displayName:'Client',command:'npx managed connect',executable:true}})));
  render(<RuntimeReinstallation id="21" buttonType="default" />);const user=userEvent.setup();
  await user.click(screen.getByRole('button',{name:'重新初始化（重新安装）'}));await user.click(screen.getByRole('button',{name:'生成初始化命令'}));
  expect(await screen.findByRole('alert')).toHaveTextContent('命令会按运行时 ID 自动选择安装目录');
  await waitFor(() => expect(screen.getByText(/仅执行 start 只会重启已安装的程序/)).toBeVisible());
  try {
    await act(async () => { await i18n.changeLanguage('en-US'); });
    expect(screen.getByRole('alert')).toHaveTextContent('The command automatically selects an installation directory by runtime ID');
    await waitFor(() => expect(screen.getByText(/Running start only restarts the installed program/)).toBeVisible());
  } finally { await act(async () => { await i18n.changeLanguage('zh-CN'); }); }
});
