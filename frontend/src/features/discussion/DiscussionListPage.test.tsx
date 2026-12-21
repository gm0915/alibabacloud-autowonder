import { describe, it, expect, beforeEach, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';

const { navigateMock, authState } = vi.hoisted(() => ({
  navigateMock: vi.fn(), authState: { currentWorkspace: { id: 1 } },
}));

vi.mock('@/shared/auth/store', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/shared/auth/store')>();
  return { ...actual, useAuthStore: Object.assign(
    (selector: (state: typeof authState) => unknown) => selector(authState), actual.useAuthStore,
  ) };
});

vi.mock('react-router-dom', async (importOriginal) => {
  const actual = await importOriginal<typeof import('react-router-dom')>();
  return { ...actual, useNavigate: () => navigateMock };
});

vi.mock('./api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api')>();
  return { ...actual, discussionApi: { listMine: vi.fn(), searchAll: vi.fn() }, approvalApi: {} };
});

import { DiscussionListPage } from './DiscussionListPage';
import { discussionApi } from './api';

const rows = [
  {
    discussion: {
      id: 10,
      tenantId: 1,
      workitemId: 100,
      discussionKey: 'key-a',
      lifecycle: 'OPEN' as const,
      lifecycleVersion: 1,
      closedReason: null,
      closedAt: null,
      createdBy: 7,
      createdAt: 1,
    },
    workitemTitle: '工单甲',
    statusCategory: 'IN_PROGRESS',
    lastMessage: '最新消息',
    lastSenderId: 8,
    lastMessageAt: 1_700_000_000_000,
    unreadCount: 2,
  },
  {
    discussion: {
      id: 11,
      tenantId: 1,
      workitemId: 101,
      discussionKey: 'key-b',
      lifecycle: 'READ_ONLY' as const,
      lifecycleVersion: 2,
      closedReason: 'WORKITEM_DELIVERED',
      closedAt: 1_700_000_000_000,
      createdBy: 7,
      createdAt: 1,
    },
    workitemTitle: '工单乙',
    statusCategory: 'DONE',
    lastMessage: null,
    lastSenderId: null,
    lastMessageAt: null,
    unreadCount: 0,
  },
];

function renderPage() {
  return render(
    <MemoryRouter>
      <DiscussionListPage />
    </MemoryRouter>,
  );
}

describe('DiscussionListPage', () => {
  beforeEach(() => {
    authState.currentWorkspace = { id: 1 };
    navigateMock.mockReset();
    vi.mocked(discussionApi.listMine).mockReset();
    vi.mocked(discussionApi.listMine).mockResolvedValue(rows);
    vi.mocked(discussionApi.searchAll).mockReset();
  });

  it('identifies an AI reply next to the last message without changing its text', async () => {
    vi.mocked(discussionApi.listMine).mockResolvedValue([
      { ...rows[0], lastSenderType: 'CHIEF' },
      { ...rows[1], lastSenderType: 'HUMAN', lastMessage: '@Chief' },
    ]);
    renderPage();
    const badge = await screen.findByText('AI');
    expect(badge.closest('.discussion-list-preview')).toContainElement(screen.getByText('最新消息'));
    expect(screen.getByText('@Chief')).toBeVisible();
  });

  it('removes a refresh failure after a later successful read', async () => {
    renderPage();
    await screen.findByText('工单甲');
    vi.mocked(discussionApi.listMine).mockRejectedValueOnce(new Error('temporary read failure'));
    fireEvent(window, new Event('focus'));
    await screen.findByText('刷新失败，将自动重试；当前内容仍可查看');
    expect(screen.getByText('工单甲')).toBeInTheDocument();
    fireEvent(window, new Event('focus'));
    await waitFor(() => expect(screen.queryByText('刷新失败，将自动重试；当前内容仍可查看')).not.toBeInTheDocument());
    expect(screen.getByText('工单甲')).toBeInTheDocument();
  });

  it('does not overlap the initial read with a foreground refresh', async () => {
    let resolveRead!: (value: typeof rows) => void;
    vi.mocked(discussionApi.listMine).mockReturnValueOnce(new Promise((resolve) => { resolveRead = resolve; }));
    renderPage();
    fireEvent(window, new Event('focus'));
    await act(async () => { await Promise.resolve(); });
    expect(discussionApi.listMine).toHaveBeenCalledTimes(1);
    await act(async () => { resolveRead(rows); });
    expect(await screen.findByText('工单甲')).toBeInTheDocument();
  });

  it('does not show a previous workspace read failure after the current workspace loads', async () => {
    let rejectOld!: (reason: Error) => void;
    vi.mocked(discussionApi.listMine).mockReturnValueOnce(new Promise((_, reject) => { rejectOld = reject; }));
    const page = renderPage();
    authState.currentWorkspace = { id: 2 };
    page.rerender(<MemoryRouter><DiscussionListPage /></MemoryRouter>);
    await screen.findByText('工单甲');
    await act(async () => { rejectOld(new Error('old workspace')); });
    expect(screen.queryByText('讨论加载失败')).not.toBeInTheDocument();
    expect(screen.queryByText('刷新失败，将自动重试；当前内容仍可查看')).not.toBeInTheDocument();
  });

  it('handles empty and unmatched cross-discussion searches', async () => {
    renderPage();
    const search = await screen.findByPlaceholderText('跨讨论搜索消息');

    await userEvent.type(search, '{Enter}');
    expect(discussionApi.searchAll).not.toHaveBeenCalled();

    vi.mocked(discussionApi.searchAll).mockResolvedValue({ messages: [], keyword: 'none', nextCursor: null });
    await userEvent.type(search, 'none{Enter}');
    expect(await screen.findByText('没有匹配的消息')).toBeInTheDocument();

    vi.mocked(discussionApi.searchAll).mockResolvedValue({ messages: [{
      discussionKey: 'key-b',
      workitemId: 101,
      workitemTitle: null,
      messageId: 9,
      senderId: 8,
      senderType: 'HUMAN',
      content: '无标题命中',
      attachmentRefs: null,
      createdAt: null,
    }], keyword: 'hit', nextCursor: null });
    await userEvent.clear(search);
    await userEvent.type(search, 'hit{Enter}');
    expect((await screen.findAllByText('工单 #101')).length).toBeGreaterThan(0);
  });

  it('searches across my discussions and locates the hit', async () => {
    vi.mocked(discussionApi.searchAll).mockResolvedValue({ messages: [{
      discussionKey: 'key-b',
      workitemId: 101,
      workitemTitle: '工单乙',
      messageId: 9,
      senderId: 8,
      senderType: 'HUMAN',
      content: '命中消息',
      attachmentRefs: null,
      createdAt: 1,
    }], keyword: '命中', nextCursor: null });
    renderPage();
    const search = await screen.findByPlaceholderText('跨讨论搜索消息');

    fireEvent.change(search, { target: { value: '命中' } });
    fireEvent.keyDown(search, { key: 'Enter', code: 'Enter' });

    expect(await screen.findByText('命中消息')).toBeInTheDocument();
    await userEvent.click(screen.getByText('命中消息'));
    expect(navigateMock).toHaveBeenCalledWith('/discussions/key-b?workspaceId=1&message=9');
  });

  it('lists my discussions with title, preview and lifecycle', async () => {
    renderPage();

    expect(await screen.findByText('工单甲')).toBeInTheDocument();
    expect(screen.getByText('工单乙')).toBeInTheDocument();
    expect(screen.getByText('最新消息')).toBeInTheDocument();
    expect(screen.getAllByText('只读').length).toBeGreaterThan(0);
  });

  it('filters read-only discussions', async () => {
    const { container } = renderPage();
    await screen.findByText('工单甲');

    const segments = container.querySelectorAll('.ant-segmented-item');
    await userEvent.click(segments[2] as Element);

    await waitFor(() => expect(screen.queryByText('工单甲')).not.toBeInTheDocument());
    expect(screen.getByText('工单乙')).toBeInTheDocument();
  });

  it('navigates to the unique discussion link', async () => {
    renderPage();
    await userEvent.click(await screen.findByText('工单甲'));

    expect(navigateMock).toHaveBeenCalledWith('/discussions/key-a?workspaceId=1');
  });

  it('shows the empty state when there are no discussions', async () => {
    vi.mocked(discussionApi.listMine).mockResolvedValue([]);
    renderPage();

    expect(await screen.findByText('还没有讨论，请从工单详情发起')).toBeInTheDocument();
  });

  it('uses a stable sender/time query when loading the next search page', async () => {
    const hit = { workspaceId: 1, discussionKey: 'key-b', workitemId: 101, workitemTitle: '工单乙',
      messageId: 20, senderId: 8, senderType: 'HUMAN', content: '第一条结果', attachmentRefs: null, createdAt: 1 };
    vi.mocked(discussionApi.searchAll).mockResolvedValueOnce({ messages: [hit], keyword: 'hello', nextCursor: 20 })
      .mockResolvedValueOnce({ messages: [{ ...hit, messageId: 10, content: '第二条结果' }], keyword: 'hello', nextCursor: null });
    renderPage();
    await screen.findByText('工单甲');
    fireEvent.change(screen.getByPlaceholderText('跨讨论搜索消息'), { target: { value: 'hello' } });
    fireEvent.change(screen.getByPlaceholderText('发送人 ID'), { target: { value: '8' } });
    fireEvent.change(screen.getByPlaceholderText('开始时间'), { target: { value: '2026-12-10T10:00' } });
    fireEvent.change(screen.getByPlaceholderText('结束时间'), { target: { value: '2026-12-10T11:00' } });
    fireEvent.click(screen.getByRole('button', { name: /筛\s*选/ }));
    fireEvent.click(await screen.findByRole('button', { name: '加载更多搜索结果' }));
    expect(await screen.findByText('第二条结果')).toBeInTheDocument();
    expect(screen.getByText('第一条结果')).toBeInTheDocument();
    expect(discussionApi.searchAll).toHaveBeenLastCalledWith('hello', {
      senderId: 8, from: new Date('2026-12-10T10:00').getTime(), to: new Date('2026-12-10T11:00').getTime(), cursor: 20,
    });
  });

  it('refreshes the my-discussions list on focus', async () => {
    renderPage();
    await screen.findByText('最新消息');
    vi.mocked(discussionApi.listMine).mockResolvedValue([{ ...rows[0], lastMessage: '协作者的新消息', unreadCount: 3 }]);
    fireEvent(window, new Event('focus'));
    expect(await screen.findByText('协作者的新消息')).toBeInTheDocument();
  });

  it('localizes an explicitly typed system preview while preserving human, unknown and legacy previews', async () => {
    vi.mocked(discussionApi.listMine).mockResolvedValue([
      { ...rows[0], lastMessage: 'discussion.created', lastSenderType: 'SYSTEM' },
      { ...rows[1], lastMessage: 'discussion.created', lastSenderType: 'HUMAN' },
      { ...rows[0], discussion: { ...rows[0].discussion, id: 12, discussionKey: 'key-c' },
        workitemTitle: '未知系统事件', lastMessage: 'discussion.future-event', lastSenderType: 'SYSTEM' },
      { ...rows[1], discussion: { ...rows[1].discussion, id: 13, discussionKey: 'key-d' },
        workitemTitle: '无来源旧摘要', lastMessage: 'discussion.created' },
    ]);
    renderPage();
    const systemPreview = await screen.findByText('讨论已创建');
    expect(systemPreview.closest('button')).toHaveTextContent('工单甲');
    const preserved = screen.getAllByText('discussion.created');
    expect(preserved).toHaveLength(2);
    expect(preserved.some((item) => item.closest('button')?.textContent?.includes('工单乙'))).toBe(true);
    expect(preserved.some((item) => item.closest('button')?.textContent?.includes('无来源旧摘要'))).toBe(true);
    expect(screen.getByText('discussion.future-event')).toBeInTheDocument();
  });
});
