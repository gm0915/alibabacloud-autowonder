import type { ComponentProps } from 'react';
import { afterEach, beforeEach, describe, it, expect, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { message } from 'antd';
import { server } from '@/test/mocks/server';
import { useAuthStore } from '@/shared/auth/store';
import { DisplayModeProvider } from '@/shared/layout/DisplayModeProvider';
import { SdlcVersionTable } from './SdlcVersionTable';

function versionRow(versionNo: number, current: boolean, overrides: Record<string, unknown> = {}) {
  return {
    id: 1000 + versionNo,
    versionNo,
    changeType: 'UPDATE_STEP',
    changeSummary: '修改步骤「代码评审」',
    statusAtCapture: 'ENABLED',
    creatorId: 7,
    creatorName: 'yaofang',
    gmtCreate: '2026-12-07T13:20:11.000Z',
    current,
    ...overrides,
  };
}

function pagePayload(rows: unknown[]) {
  return HttpResponse.json({
    success: true, code: '0', message: '', traceId: null,
    data: { list: rows, total: rows.length, pageNum: 1, pageSize: 10 },
  });
}

function useVersions(rows: unknown[]) {
  server.use(http.get('/api/sdlcs/:id/versions', () => pagePayload(rows)));
}

function renderTable(props: Partial<ComponentProps<typeof SdlcVersionTable>> = {}) {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={queryClient}>
      <SdlcVersionTable
        sdlcId="1"
        sdlcName="E2E流程"
        statusNow="ENABLED"
        canWrite
        {...props}
      />
    </QueryClientProvider>,
  );
}

async function expectPopoverClosed(text: string) {
  await waitFor(() => {
    const node = screen.queryByText(text);
    if (node) expect(node).not.toBeVisible();
  });
}

describe('SdlcVersionTable', () => {
  beforeEach(() => {
    useAuthStore.getState().clear();
    useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'O', description: '' }, 'READ_WRITE');
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('renders version rows, marks the current version, and only offers rollback on older ones', async () => {
    useVersions([versionRow(2, true), versionRow(1, false)]);

    renderTable();

    expect(await screen.findByText('v2')).toBeInTheDocument();
    expect(screen.getByText('当前')).toBeInTheDocument();
    expect(screen.getAllByText('修改步骤「代码评审」')).toHaveLength(2);
    expect(screen.getAllByText('yaofang')).toHaveLength(2);
    // 当前版本不展示回退，只有历史版本可回退
    expect(screen.getAllByRole('button', { name: '回退' })).toHaveLength(1);
    expect(screen.getAllByRole('button', { name: '查看版本' })).toHaveLength(2);
  });

  it('hides rollback for read-only members', async () => {
    useVersions([versionRow(2, true), versionRow(1, false)]);

    renderTable({ canWrite: false });

    expect(await screen.findByText('v1')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '回退' })).not.toBeInTheDocument();
    expect(screen.getAllByRole('button', { name: '查看版本' })).toHaveLength(2);
  });

  it('falls back for unknown change types and hints when the captured status differs', async () => {
    useVersions([
      versionRow(2, true),
      versionRow(1, false, {
        changeType: 'MYSTERY', statusAtCapture: 'ACTIVE', changeSummary: null, creatorName: null,
      }),
    ]);

    renderTable();

    expect(await screen.findByText('MYSTERY')).toBeInTheDocument();
    expect(screen.getAllByText('-').length).toBeGreaterThanOrEqual(2);
    fireEvent.click(screen.getByRole('button', { name: '回退' }));
    expect(await screen.findByText(/该版本捕获时流程为「ACTIVE」/)).toBeInTheDocument();
  });

  it('confirms rollback, posts the version number, and refreshes through the callback', async () => {
    useVersions([versionRow(2, true), versionRow(1, false)]);
    let posted: unknown = null;
    server.use(http.post('/api/sdlcs/:id/rollback', async ({ request }) => {
      posted = await request.json();
      return HttpResponse.json({
        success: true, code: '0', message: '', traceId: null,
        data: { id: '1', name: 'E2E流程', status: 'ENABLED', steps: [], contentVersionNo: 3 },
      });
    }));
    const onRolledBack = vi.fn();

    renderTable({ onRolledBack });

    fireEvent.click(await screen.findByRole('button', { name: '回退' }));
    fireEvent.click(await screen.findByRole('button', { name: /OK|确\s*定/ }));

    await waitFor(() => expect(posted).toEqual({ versionNo: 1 }), { timeout: 5000 });
    expect(await screen.findByText('已回退到 v1', {}, { timeout: 5000 })).toBeInTheDocument();
    await waitFor(() => expect(onRolledBack).toHaveBeenCalledWith(1), { timeout: 5000 });
  });

  it('keeps the confirmation open and shows the readable error when rollback fails', async () => {
    useVersions([versionRow(2, true), versionRow(1, false)]);
    server.use(http.post('/api/sdlcs/:id/rollback', () => HttpResponse.json({
      success: false, code: '16017', message: '目标版本没有可用步骤，无法回退到启用中的流程', traceId: null,
    }, { status: 500 })));

    renderTable();

    fireEvent.click(await screen.findByRole('button', { name: '回退' }));
    expect(await screen.findByText('正在运行的工单不受影响。')).toBeInTheDocument();

    fireEvent.click(await screen.findByRole('button', { name: /OK|确\s*定/ }));

    expect(await screen.findByText('目标版本没有可用步骤，无法回退到启用中的流程')).toBeInTheDocument();
    await waitFor(() => expect(screen.getByText('回退到 v1？')).toBeVisible());
  });

  it('closes the confirmation without posting when cancelled', async () => {
    useVersions([versionRow(2, true), versionRow(1, false)]);
    let posts = 0;
    server.use(http.post('/api/sdlcs/:id/rollback', () => {
      posts += 1;
      return HttpResponse.json({ success: true, data: {} });
    }));

    renderTable();

    fireEvent.click(await screen.findByRole('button', { name: '回退' }));
    expect(await screen.findByText('回退到 v1？')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /Cancel|取\s*消/ }));

    await expectPopoverClosed('回退到 v1？');
    expect(posts).toBe(0);
  });

  it('closes the confirmation and reports it when the workspace is read-only', async () => {
    useVersions([versionRow(2, true), versionRow(1, false)]);
    useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'O', description: '' }, 'READ_ONLY');
    const error = vi.spyOn(message, 'error').mockImplementation(() => undefined as never);

    renderTable({ canWrite: true });

    fireEvent.click(await screen.findByRole('button', { name: '回退' }));
    fireEvent.click(await screen.findByRole('button', { name: /OK|确\s*定/ }));

    await waitFor(() => expect(error).toHaveBeenCalled());
    await expectPopoverClosed('回退到 v1？');
    error.mockRestore();
  });

  it('requests the next page when the version list is paginated', async () => {
    const requestedPages: string[] = [];
    server.use(http.get('/api/sdlcs/:id/versions', ({ request }) => {
      const page = new URL(request.url).searchParams.get('page') ?? '1';
      requestedPages.push(page);
      return HttpResponse.json({
        success: true, code: '0', message: '', traceId: null,
        data: {
          list: page === '1' ? [versionRow(12, true)] : [versionRow(2, false)],
          total: 12, pageNum: Number(page), pageSize: 10,
        },
      });
    }));

    renderTable();

    expect(await screen.findByText('v12')).toBeInTheDocument();
    fireEvent.click(screen.getByTitle('2'));

    await waitFor(() => expect(requestedPages).toContain('2'));
    expect(await screen.findByText('v2')).toBeInTheDocument();
  });

  it('closes the read-only detail drawer from its footer', async () => {
    useVersions([versionRow(2, true)]);
    server.use(http.get('/api/sdlcs/:id/versions/:versionNo', ({ params }) => HttpResponse.json({
      success: true, code: '0', message: '', traceId: null,
      data: {
        ...versionRow(Number(params.versionNo), false),
        configuration: {
          name: 'E2E流程', description: '说明', workType: 'REQ', stageTimingEnabled: false,
          status: 'ENABLED', steps: [{ stepOrder: 1, name: '编码实现', required: true }],
        },
      },
    })));

    renderTable();

    fireEvent.click(await screen.findByRole('button', { name: '查看版本' }));
    expect(await screen.findByText('版本 v2 详情')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: /取\s*消/ }));
    await waitFor(() => expect(screen.queryByText('版本 v2 详情')).not.toBeInTheDocument());
  });

  it('shows the empty state when the flow has no versions', async () => {
    useVersions([]);

    renderTable();

    expect(await screen.findByText('暂无历史版本。该流程在启用版本记录后发生的配置修改会自动记录。')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '回退' })).not.toBeInTheDocument();
  });

  it('shows a load error and retries in place', async () => {
    let calls = 0;
    server.use(http.get('/api/sdlcs/:id/versions', () => {
      calls += 1;
      if (calls === 1) {
        return HttpResponse.json({ success: false, code: '10000', message: 'boom', traceId: null }, { status: 500 });
      }
      return pagePayload([versionRow(1, true)]);
    }));

    renderTable();

    expect(await screen.findByText('版本记录加载失败')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: '请稍后重试' }));
    expect(await screen.findByText('v1')).toBeInTheDocument();
  });

  it('marks AI generated versions and opens the diff drawer for any version', async () => {
    useVersions([
      versionRow(2, true),
      versionRow(1, false, { changeSource: 'AI_GEN' }),
    ]);
    const diffRequests: URL[] = [];
    server.use(http.get('/api/sdlcs/:id/versions/diff', ({ request }) => {
      diffRequests.push(new URL(request.url));
      return HttpResponse.json({
        success: true, code: '0', message: '', traceId: null,
        data: {
          baseVersionNo: 1, targetVersionNo: 2,
          metaChanges: [],
          steps: [{
            status: 'CHANGED', name: '编码实现', baseStepOrder: 1, targetStepOrder: 1,
            orderChanged: false, changes: [{ field: 'instructionMd', baseValue: '旧', targetValue: '新' }],
          }],
          addedCount: 0, removedCount: 0, changedCount: 1, unchangedCount: 0, identical: false,
        },
      });
    }));

    renderTable();

    expect(await screen.findByText('AI 生成')).toBeInTheDocument();
    const compareButtons = screen.getAllByRole('button', { name: '对比' });
    expect(compareButtons).toHaveLength(2);
    fireEvent.click(compareButtons[1]);

    expect(await screen.findByText('版本对比 · E2E流程')).toBeInTheDocument();
    expect(await screen.findByText('旧')).toBeInTheDocument();
    expect(screen.getByText('新')).toBeInTheDocument();
    await waitFor(() => expect(diffRequests.length).toBeGreaterThan(0));
    expect(diffRequests[diffRequests.length - 1].searchParams.get('base')).toBe('1');
    expect(diffRequests[diffRequests.length - 1].searchParams.get('target')).toBe('2');
  });

  it('exports the current configuration as a JSON download', async () => {
    useVersions([versionRow(1, true)]);
    server.use(http.get('/api/sdlcs/:id/export', () => HttpResponse.json({
      success: true, code: '0', message: '', traceId: null,
      data: {
        format: 'autowonder.sdlc.export', formatVersion: 1,
        configuration: {
          name: 'E2E流程', description: null, workType: 'REQ', stageTimingEnabled: false,
          status: 'ENABLED', steps: [],
        },
      },
    })));
    const createObjectURL = vi.fn(() => 'blob:mock');
    const revokeObjectURL = vi.fn();
    const originalCreate = URL.createObjectURL;
    const originalRevoke = URL.revokeObjectURL;
    Object.defineProperty(URL, 'createObjectURL', { value: createObjectURL, configurable: true });
    Object.defineProperty(URL, 'revokeObjectURL', { value: revokeObjectURL, configurable: true });
    const anchorClick = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {});

    renderTable();
    fireEvent.click(await screen.findByRole('button', { name: /导\s*出/ }));

    expect(await screen.findByText('已导出 JSON', {}, { timeout: 5000 })).toBeInTheDocument();
    expect(createObjectURL).toHaveBeenCalledTimes(1);
    expect(anchorClick).toHaveBeenCalled();
    expect(revokeObjectURL).toHaveBeenCalledWith('blob:mock');

    Object.defineProperty(URL, 'createObjectURL', { value: originalCreate, configurable: true });
    Object.defineProperty(URL, 'revokeObjectURL', { value: originalRevoke, configurable: true });
  });

  it('opens the read-only version detail drawer', async () => {
    useVersions([versionRow(2, true)]);
    server.use(http.get('/api/sdlcs/:id/versions/:versionNo', ({ params }) => HttpResponse.json({
      success: true, code: '0', message: '', traceId: null,
      data: {
        ...versionRow(Number(params.versionNo), false),
        configuration: {
          name: 'E2E流程', description: '说明', workType: 'REQ', stageTimingEnabled: false,
          status: 'ENABLED', steps: [{ stepOrder: 1, name: '编码实现', required: true }],
        },
      },
    })));

    renderTable();

    fireEvent.click(await screen.findByRole('button', { name: '查看版本' }));

    expect(await screen.findByText('版本 v2 详情')).toBeInTheDocument();
    expect(await screen.findByText('1. 编码实现', {}, { timeout: 5000 })).toBeInTheDocument();
    expect(screen.getByText('只读快照 · 不可编辑')).toBeInTheDocument();
  });
});

describe('SdlcVersionTable mobile rows', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    useAuthStore.getState().clear();
    useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'O', description: '' }, 'READ_WRITE');
    window.localStorage.clear();
    vi.spyOn(navigator, 'userAgent', 'get').mockReturnValue('Mozilla/5.0 (iPhone) Mobile');
  });

  afterEach(() => {
    vi.restoreAllMocks();
    window.localStorage.clear();
  });

  it('opens the version detail drawer when a mobile table row is clicked', async () => {
    useVersions([versionRow(2, true)]);
    server.use(http.get('/api/sdlcs/:id/versions/:versionNo', ({ params }) => HttpResponse.json({
      success: true, code: '0', message: '', traceId: null,
      data: {
        ...versionRow(Number(params.versionNo), false),
        configuration: {
          name: 'E2E流程', description: '说明', workType: 'REQ', stageTimingEnabled: false,
          status: 'ENABLED', steps: [{ stepOrder: 1, name: '编码实现', required: true }],
        },
      },
    })));

    const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    render(
      <DisplayModeProvider>
        <QueryClientProvider client={queryClient}>
          <SdlcVersionTable sdlcId="1" sdlcName="E2E流程" statusNow="ENABLED" canWrite />
        </QueryClientProvider>
      </DisplayModeProvider>,
    );

    await screen.findByText('v2');
    fireEvent.click(screen.getByText('yaofang'));

    expect(await screen.findByText('版本 v2 详情')).toBeInTheDocument();
    expect(await screen.findByText('1. 编码实现', {}, { timeout: 5000 })).toBeInTheDocument();
  });
});