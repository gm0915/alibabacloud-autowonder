import type { ComponentProps } from 'react';
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { SdlcVersionDiffDrawer } from './SdlcVersionDiffDrawer';

function versionRow(versionNo: number) {
  return {
    id: 1000 + versionNo, versionNo, changeType: 'UPDATE_STEP', changeSource: 'MANUAL',
    changeSummary: '修改步骤', statusAtCapture: 'DRAFT', creatorId: 7, creatorName: 'yaofang',
    gmtCreate: '2026-12-07T13:20:11.000Z', current: versionNo === 4,
  };
}

function diffPayload(overrides: Record<string, unknown> = {}) {
  return {
    baseVersionNo: 1, targetVersionNo: 4,
    metaChanges: [{ field: 'name', baseValue: '旧流程', targetValue: '新流程' }],
    steps: [
      {
        status: 'CHANGED', name: '编码实现', baseStepOrder: 2, targetStepOrder: 1,
        orderChanged: true, changes: [{ field: 'instructionMd', baseValue: '旧说明', targetValue: '新说明' }],
      },
      { status: 'ADDED', name: '代码评审', baseStepOrder: null, targetStepOrder: 3, orderChanged: false, changes: [] },
      { status: 'REMOVED', name: '旧步骤', baseStepOrder: 3, targetStepOrder: null, orderChanged: false, changes: [] },
    ],
    addedCount: 1, removedCount: 1, changedCount: 1, unchangedCount: 0, identical: false,
    ...overrides,
  };
}

function renderDrawer(props: Partial<ComponentProps<typeof SdlcVersionDiffDrawer>> = {}) {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={queryClient}>
      <SdlcVersionDiffDrawer
        open
        sdlcId="1"
        sdlcName="E2E流程"
        baseVersionNo={1}
        onClose={vi.fn()}
        {...props}
      />
    </QueryClientProvider>,
  );
}

describe('SdlcVersionDiffDrawer', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  it('defaults the target to the latest version and renders meta and step changes', async () => {
    const diffRequests: URL[] = [];
    server.use(
      http.get('/api/sdlcs/:id/versions', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null,
        data: { list: [versionRow(4), versionRow(2), versionRow(1)], total: 3, pageNum: 1, pageSize: 50 },
      })),
      http.get('/api/sdlcs/:id/versions/diff', ({ request }) => {
        diffRequests.push(new URL(request.url));
        return HttpResponse.json({
          success: true, code: '0', message: '', traceId: null, data: diffPayload(),
        });
      }),
    );

    renderDrawer();

    expect(await screen.findByText('新增 1 · 删除 1 · 修改 1 · 未变 0')).toBeInTheDocument();
    expect(screen.getByText('旧流程')).toBeInTheDocument();
    expect(screen.getByText('新流程')).toBeInTheDocument();
    expect(screen.getByText('旧说明')).toBeInTheDocument();
    expect(screen.getByText('新说明')).toBeInTheDocument();
    expect(screen.getByText('顺序变化')).toBeInTheDocument();
    expect(screen.getByText('步骤 2')).toBeInTheDocument();
    expect(screen.getByText('→ 步骤 1')).toBeInTheDocument();
    expect(screen.getByText('代码评审')).toBeInTheDocument();
    expect(screen.getByText('旧步骤')).toBeInTheDocument();

    await waitFor(() => expect(diffRequests.length).toBeGreaterThan(0));
    expect(diffRequests[diffRequests.length - 1].searchParams.get('base')).toBe('1');
    expect(diffRequests[diffRequests.length - 1].searchParams.get('target')).toBe('4');
  });

  it('shows the identical state when the two versions match', async () => {
    server.use(
      http.get('/api/sdlcs/:id/versions', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null,
        data: { list: [versionRow(2), versionRow(1)], total: 2, pageNum: 1, pageSize: 50 },
      })),
      http.get('/api/sdlcs/:id/versions/diff', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null,
        data: diffPayload({
          metaChanges: [], steps: [], addedCount: 0, removedCount: 0,
          changedCount: 0, unchangedCount: 2, identical: true,
        }),
      })),
    );

    renderDrawer();

    expect(await screen.findByText('两个版本配置一致')).toBeInTheDocument();
  });

  it('shows a load error with a retry action', async () => {
    let calls = 0;
    server.use(
      http.get('/api/sdlcs/:id/versions', () => HttpResponse.json({
        success: true, code: '0', message: '', traceId: null,
        data: { list: [versionRow(4), versionRow(1)], total: 2, pageNum: 1, pageSize: 50 },
      })),
      http.get('/api/sdlcs/:id/versions/diff', () => {
        calls += 1;
        if (calls === 1) {
          return HttpResponse.json({ success: false, code: '10000', message: 'boom', traceId: null }, { status: 500 });
        }
        return HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: diffPayload() });
      }),
    );

    renderDrawer();

    expect(await screen.findByText('版本对比加载失败')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: '请稍后重试' }));
    expect(await screen.findByText('新增 1 · 删除 1 · 修改 1 · 未变 0')).toBeInTheDocument();
  });
});
