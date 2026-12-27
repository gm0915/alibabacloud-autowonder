import { describe, it, expect, beforeEach, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { resetUserSettingStore } from '@/test/mocks/handlers';
import { WorkitemClarificationPanel } from './WorkitemClarificationPanel';
import { LATEST_CLARIFICATION_PATH, latestConversationResponse } from '@/test/mocks/clarificationLatest';
import type { ClarificationConversation, ClarificationTurn } from './types';

type RealtimeCallback = (event: { type: string; payload: unknown }) => void;
const realtime = vi.hoisted(() => ({ callback: null as RealtimeCallback | null }));

vi.mock('@/shared/realtime/useRealtime', () => ({
  useRealtime: (_channel: unknown, opts: { onEvent: RealtimeCallback }) => {
    realtime.callback = opts.onEvent;
  },
}));

function ok(data: unknown) {
  return HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data });
}

function userTurn(id: number, content: string, contentHasMore = false): ClarificationTurn {
  return {
    id, direction: 'IN', content, contentHasMore, status: 'SUCCESS', error: null,
    gmtCreate: '2026-01-01T00:00:00',
  };
}

function agentTurn(id: number, content: string): ClarificationTurn {
  return { id, direction: 'OUT', content, status: 'SUCCESS', error: null, gmtCreate: '2026-01-01T00:00:01' };
}

function conversationWith(turns: ClarificationTurn[]): ClarificationConversation {
  return {
    id: 7,
    agentId: 42,
    agentName: 'Agent-X',
    channelConversationId: 'ch-7',
    status: 'ACTIVE',
    executorOnline: true,
    streamingSupported: true,
    cancelSupported: false,
    cliSessionRef: null,
    processingStatus: null,
    processingTurnId: null,
    lastTurnAt: '2026-01-01T00:00:01',
    gmtCreate: '2026-01-01T00:00:00',
    turns,
  };
}

function mockBackend(latest: ClarificationConversation) {
  server.use(
    http.get('/api/squads', () => ok({
      list: [{ id: 9, name: '交付小队', description: '', memberCount: 1, gmtCreate: '' }],
      total: 1, pageNum: 1, pageSize: 100,
    })),
    http.get('/api/squads/:squadId/members', () =>
      ok([{ agentId: 42, agentName: 'Agent-X', roleCode: 'AW_FS_DEV' }])),
    http.get('/api/workitems/:workitemId/clarification-conversations', () => ok([latest])),
    http.get('/api/workitems/:workitemId/clarification-conversations/:conversationId', () => ok(latest)),
    http.get('/api/workitems/:workitemId/clarification-conversations/:conversationId/events', () => ok([])),
    http.get('/api/workitems/:workitemId/clarification-conversations/:conversationId/turns/:turnId/content', () =>
      ok({ content: '完整长消息正文', segmentIndex: 0, nextCursor: null, hasMore: false })),
  );
  // /latest 必须最后注册：会话详情 handler 也会匹配 latest，后注册者优先。
  server.use(http.get(LATEST_CLARIFICATION_PATH, () => latestConversationResponse(latest)));
}

function renderPanel() {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={queryClient}>
      <WorkitemClarificationPanel workitemId="100" />
    </QueryClientProvider>,
  );
}

describe('WorkitemClarificationPanel 输入框 ↑ 历史召回', () => {
  beforeEach(() => {
    resetUserSettingStore();
    realtime.callback = null;
  });

  it('↑ 只回溯本会话本人已发送消息并跳过 AI 回复，↓ 回到空', async () => {
    mockBackend(conversationWith([
      userTurn(11, '第一条本人消息'),
      agentTurn(12, 'AI 的回复不应被召回'),
      userTurn(13, '第二条本人消息'),
    ]));
    renderPanel();

    await screen.findByPlaceholderText('输入消息...');
    await waitFor(() => expect(screen.getAllByText('第一条本人消息').length).toBeGreaterThan(0));
    const pm = document.querySelector('.ProseMirror') as HTMLElement;
    const mirror = screen.getByTestId('clarification-composer-mirror') as HTMLTextAreaElement;

    fireEvent.keyDown(pm, { key: 'ArrowUp' });
    await waitFor(() => expect(mirror).toHaveValue('第二条本人消息'));
    fireEvent.keyDown(pm, { key: 'ArrowUp' });
    await waitFor(() => expect(mirror).toHaveValue('第一条本人消息'));
    // 已到最旧一条，AI 回复不进入历史
    fireEvent.keyDown(pm, { key: 'ArrowUp' });
    await waitFor(() => expect(mirror).toHaveValue('第一条本人消息'));

    fireEvent.keyDown(pm, { key: 'ArrowDown' });
    await waitFor(() => expect(mirror).toHaveValue('第二条本人消息'));
    fireEvent.keyDown(pm, { key: 'ArrowDown' });
    await waitFor(() => expect(mirror).toHaveValue(''));
  });

  it('长消息召回取内容分段接口的全文，不写入 2048 字节截断预览', async () => {
    mockBackend(conversationWith([
      userTurn(21, '普通消息'),
      userTurn(22, '长消息预览前缀', true),
    ]));
    renderPanel();

    await screen.findByPlaceholderText('输入消息...');
    await waitFor(() => expect(screen.getAllByText('普通消息').length).toBeGreaterThan(0));
    const pm = document.querySelector('.ProseMirror') as HTMLElement;
    const mirror = screen.getByTestId('clarification-composer-mirror') as HTMLTextAreaElement;

    fireEvent.keyDown(pm, { key: 'ArrowUp' });
    // 预览绝不落进输入框，等全文回来再写入
    expect(mirror).toHaveValue('');
    await waitFor(() => expect(mirror).toHaveValue('完整长消息正文'));
    expect(mirror).not.toHaveValue('长消息预览前缀');

    fireEvent.keyDown(pm, { key: 'ArrowUp' });
    await waitFor(() => expect(mirror).toHaveValue('普通消息'));
  });
});
