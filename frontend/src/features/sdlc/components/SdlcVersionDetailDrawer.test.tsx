import type { ComponentProps } from 'react';
import { afterEach, describe, it, expect, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { SdlcVersionDetailDrawer } from './SdlcVersionDetailDrawer';

const detailPayload = {
  id: 1002,
  versionNo: 2,
  changeType: 'UPDATE_STEP',
  changeSummary: '修改步骤「代码评审」',
  statusAtCapture: 'DISABLED',
  creatorId: 7,
  creatorName: 'yaofang',
  gmtCreate: '2026-12-07T13:20:11.000Z',
  current: false,
  configuration: {
    name: 'E2E流程',
    description: '旧描述',
    workType: 'REQ',
    stageTimingEnabled: true,
    status: 'DISABLED',
    steps: [{
      stepOrder: 1, name: '编码实现', kind: 'implementation', instructionMd: '完成编码',
      checklistJson: '["编译通过"]', gatePolicyJson: '{"evidenceRequired":true}', required: true,
      timeoutSeconds: 3600, retryBudget: 2, code: null, handlerType: 'AGENT',
      handlerRoleRef: 'AW_FS_DEV', statusOnEnterCode: null, onSuccess: null, onFail: null,
    }, {
      stepOrder: 2, name: '最小步骤', kind: null, instructionMd: null, checklistJson: null,
      gatePolicyJson: null, required: null, timeoutSeconds: null, retryBudget: null,
      code: null, handlerType: null, handlerRoleRef: null, statusOnEnterCode: null,
      onSuccess: null, onFail: null,
    }],
  },
};

function renderDrawer(props: Partial<ComponentProps<typeof SdlcVersionDetailDrawer>> = {}) {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={queryClient}>
      <SdlcVersionDetailDrawer
        open
        sdlcId="1"
        versionNo={2}
        canWrite={false}
        onClose={() => {}}
        {...props}
      />
    </QueryClientProvider>,
  );
}

function useDetail() {
  server.use(http.get('/api/sdlcs/:id/versions/:versionNo', () => HttpResponse.json({
    success: true, code: '0', message: '', traceId: null, data: detailPayload,
  })));
}

async function expectPopoverClosed(text: string) {
  await waitFor(() => {
    const node = screen.queryByText(text);
    if (node) expect(node).not.toBeVisible();
  });
}

describe('SdlcVersionDetailDrawer', () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('renders a read-only snapshot with captured status and steps', async () => {
    useDetail();

    renderDrawer();

    expect(await screen.findByText('版本 v2 详情')).toBeInTheDocument();
    expect(screen.getByText('只读快照 · 不可编辑')).toBeInTheDocument();
    expect(await screen.findByText('1. 编码实现', {}, { timeout: 5000 })).toBeInTheDocument();
    expect(screen.getByText('2. 最小步骤')).toBeInTheDocument();
    expect(screen.getAllByText('E2E流程').length).toBeGreaterThan(0);
    expect(screen.getByText('完成编码')).toBeInTheDocument();
    expect(screen.getByText('已禁用')).toBeInTheDocument();
    // 只读成员不渲染回退入口
    expect(screen.queryByRole('button', { name: '回退到此版本' })).not.toBeInTheDocument();
  });

  it('asks for confirmation before rolling back to the shown version', async () => {
    useDetail();
    const onRollback = vi.fn();

    renderDrawer({ canWrite: true, onRollback });

    fireEvent.click(await screen.findByRole('button', { name: '回退到此版本' }));
    fireEvent.click(await screen.findByRole('button', { name: /OK|确\s*定/ }));

    await waitFor(() => expect(onRollback).toHaveBeenCalledWith(2), { timeout: 5000 });
  });

  it('closes the confirmation after a successful rollback', async () => {
    useDetail();
    const onRollback = vi.fn().mockResolvedValue(true);

    renderDrawer({ canWrite: true, onRollback });

    fireEvent.click(await screen.findByRole('button', { name: '回退到此版本' }));
    fireEvent.click(await screen.findByRole('button', { name: /OK|确\s*定/ }));

    await waitFor(() => expect(onRollback).toHaveBeenCalledWith(2));
    await expectPopoverClosed('回退到 v2？');
  });

  it('keeps the confirmation open when the rollback fails', async () => {
    useDetail();
    const onRollback = vi.fn().mockRejectedValue(new Error('boom'));

    renderDrawer({ canWrite: true, onRollback });

    fireEvent.click(await screen.findByRole('button', { name: '回退到此版本' }));
    fireEvent.click(await screen.findByRole('button', { name: /OK|确\s*定/ }));

    await waitFor(() => expect(onRollback).toHaveBeenCalledWith(2));
    await waitFor(() => expect(screen.getByText('回退到 v2？')).toBeVisible());
  });

  it('hides the rollback action for the current version', async () => {
    server.use(http.get('/api/sdlcs/:id/versions/:versionNo', () => HttpResponse.json({
      success: true, code: '0', message: '', traceId: null,
      data: { ...detailPayload, current: true },
    })));
    const onRollback = vi.fn();

    renderDrawer({ canWrite: true, onRollback });

    expect(await screen.findByText('版本 v2 详情')).toBeInTheDocument();
    expect(await screen.findByText('1. 编码实现', {}, { timeout: 5000 })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '回退到此版本' })).not.toBeInTheDocument();
  });

  it('falls back to placeholders when optional snapshot fields are empty', async () => {
    server.use(http.get('/api/sdlcs/:id/versions/:versionNo', () => HttpResponse.json({
      success: true, code: '0', message: '', traceId: null,
      data: {
        ...detailPayload,
        creatorName: null,
        changeSummary: null,
        configuration: {
          name: '空配置', description: null, workType: null, stageTimingEnabled: false,
          status: 'DRAFT', steps: [],
        },
      },
    })));

    renderDrawer();

    expect(await screen.findByText('该版本没有步骤')).toBeInTheDocument();
    expect(screen.getAllByText('-').length).toBeGreaterThanOrEqual(3);
    expect(screen.getByText('通用')).toBeInTheDocument();
  });

  it('shows the AI source and the parent workflow version', async () => {
    server.use(http.get('/api/sdlcs/:id/versions/:versionNo', () => HttpResponse.json({
      success: true, code: '0', message: '', traceId: null,
      data: { ...detailPayload, changeSource: 'AI_GEN', parentSdlcId: 42, parentVersionNo: 3 },
    })));

    renderDrawer();

    expect(await screen.findByText('AI 生成')).toBeInTheDocument();
    expect(screen.getByText('流程 #42 v3')).toBeInTheDocument();
  });

  it('marks the parent workflow when no version was captured', async () => {
    server.use(http.get('/api/sdlcs/:id/versions/:versionNo', () => HttpResponse.json({
      success: true, code: '0', message: '', traceId: null,
      data: { ...detailPayload, changeSource: 'MANUAL', parentSdlcId: 42, parentVersionNo: null },
    })));

    renderDrawer();

    expect(await screen.findByText('流程 #42（版本未知）')).toBeInTheDocument();
  });

  it('shows a load error and retries', async () => {
    let calls = 0;
    server.use(http.get('/api/sdlcs/:id/versions/:versionNo', () => {
      calls += 1;
      if (calls === 1) {
        return HttpResponse.json({ success: false, code: '10000', message: 'boom', traceId: null }, { status: 500 });
      }
      return HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: detailPayload });
    }));

    renderDrawer();

    expect(await screen.findByText('版本记录加载失败')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: '请稍后重试' }));
    expect(await screen.findByText('1. 编码实现', {}, { timeout: 5000 })).toBeInTheDocument();
  });
});