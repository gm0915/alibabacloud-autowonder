import { afterEach, expect, it } from 'vitest';
import { cleanup, render, screen } from '@testing-library/react';
import { act } from 'react-dom/test-utils';
import { i18n } from '@/shared/i18n';
import { RuntimeStatus } from './RuntimeStatus';
import type { RuntimeSummary } from './api';
const blocked: RuntimeSummary = { runtimeInstanceId: '9', installationId: 'install', displayName: 'Runtime', managerOnline: true, lifecycleState: 'DEGRADED', admissionState: 'CLOSED', desiredRelease: '1', observedRelease: '1', desiredRevision: '1', observedRevision: '1', lastSeen: null, reasonCode: 'RESOURCE_INDEX_UNAVAILABLE', reasonStage: 'WORKER_ATTACH' };
afterEach(async () => { cleanup(); await act(async () => { await i18n.changeLanguage('zh-CN'); }); });
it('shows the recovery failure without hovering, switches language, and clears it after recovery', async () => {
  const view = render(<RuntimeStatus instance={blocked} />);
  expect(screen.getByText('已连接，暂不可接任务')).toBeVisible();
  expect(screen.getByText('管理进程无法重新连接执行器，正在重试。')).toBeVisible();
  await act(async () => { await i18n.changeLanguage('en-US'); });
  expect(screen.getByText('Manager could not reconnect to the worker. Retrying.')).toBeVisible();
  view.rerender(<RuntimeStatus instance={{ ...blocked, lifecycleState: 'READY', admissionState: 'OPEN' }} />);
  expect(screen.queryByText('Manager could not reconnect to the worker. Retrying.')).not.toBeInTheDocument();
});
it('falls back to a safe public reason for an old runtime or unknown stage', () => {
  render(<RuntimeStatus instance={{ ...blocked, reasonStage: 'untrusted-private-error' }} />);
  expect(screen.getByText('资源恢复校验失败，正在重试。')).toBeVisible();
  expect(screen.queryByText('untrusted-private-error')).not.toBeInTheDocument();
});
it('shows a missing local proxy readiness proof and clears the diagnosis after recovery', async () => {
  const view = render(<RuntimeStatus instance={{ ...blocked, reasonCode: 'INVENTORY_UNAVAILABLE', reasonStage: 'READINESS_PROXY' }} />);
  expect(screen.getByText('本机通信代理未就绪，正在重试。')).toBeVisible();
  expect(screen.queryByText('客户端已连接，正在确认是否可以接收任务。')).not.toBeInTheDocument();
  await act(async () => { await i18n.changeLanguage('en-US'); });
  expect(screen.getByText('The local communication proxy is not ready. Retrying.')).toBeVisible();
  view.rerender(<RuntimeStatus instance={{ ...blocked, lifecycleState: 'READY', admissionState: 'OPEN', reasonStage: 'READINESS_PROXY' }} />);
  expect(screen.queryByText('The local communication proxy is not ready. Retrying.')).not.toBeInTheDocument();
});

it('shows an actionable proxy restoration error in both languages', async () => {
 const view=render(<RuntimeStatus instance={{...blocked,reasonStage:'PROXY_RESTORE'}} />);
 expect(screen.getByText("本机代理服务恢复失败。请先用 Ctrl+C 停止当前前台进程，保留原安装目录，再执行启动／重新连接命令。")).toBeVisible();
 expect(screen.queryByText('资源目录恢复失败，正在重试。')).not.toBeInTheDocument();
 await act(async()=>{await i18n.changeLanguage('en-US');});
 expect(screen.getByText("The local proxy service could not be restored. Press Ctrl+C to stop the foreground process, keep the original installation directory, then run the start/reconnect command again.")).toBeVisible();
 view.rerender(<RuntimeStatus instance={{...blocked,reasonStage:'PROXY_RESTORE',lifecycleState:'READY',admissionState:'OPEN'}} />);
 expect(screen.queryByText("The local proxy service could not be restored. Press Ctrl+C to stop the foreground process, keep the original installation directory, then run the start/reconnect command again.")).not.toBeInTheDocument();
});
