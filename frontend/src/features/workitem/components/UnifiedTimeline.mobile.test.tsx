import { act, render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { TimelineItem } from '@/shared/types/workitem';
import { UnifiedTimeline } from './UnifiedTimeline';

const event: TimelineItem = {
  id: 12, type: 'system', authorType: 'SYSTEM', authorId: null, authorName: null, isAgent: false,
  eventType: 'STATUS_CHANGE', fromValDisplay: '等待分配', toValDisplay: '处理中',
  operatorDisplayName: '陈越', note: '已复现，核对优惠分摊规则。', content: '', gmtCreate: '2026-02-03T14:20:00Z',
};
const comment: TimelineItem = {
  id: 12, type: 'comment', authorType: 'HUMAN', authorId: 8, authorName: '林晓', isAgent: false,
  content: '一起核对退款场景', gmtCreate: '2026-02-03T14:32:00Z',
};

afterEach(() => { vi.unstubAllGlobals(); });

describe('mobile activity feed', () => {
  it('counts and filters comments and system events with overlapping ids and retains comment controls', async () => {
    const user = userEvent.setup();
    render(<UnifiedTimeline mobile items={[comment, event]} />);
    expect(screen.getByRole('button', { name: '全部 2' })).toHaveAttribute('aria-pressed', 'true');
    await user.click(screen.getByRole('button', { name: '评论 1' }));
    expect(screen.getByText(comment.content)).toBeVisible();
    expect(screen.getByRole('button', { name: '复制评论' })).toBeVisible();
    expect(screen.queryByText('处理中')).toBeNull();
    await user.click(screen.getByRole('button', { name: '收起评论' }));
    expect(screen.queryByText(comment.content)).toBeNull();
    await user.click(screen.getByRole('button', { name: '事件 1' }));
    expect(screen.getByText('处理中')).toBeVisible();
    expect(screen.queryByText(comment.content)).toBeNull();
  });

  it('opens full transition values and note, and closes without changing the filter', async () => {
    const user = userEvent.setup();
    const to = '等待业务与财务团队联合确认对账结果';
    render(<UnifiedTimeline mobile items={[{ ...event, toValDisplay: to }]} />);
    const filter = screen.getByRole('button', { name: '事件 1' });
    await user.click(filter);
    expect(screen.queryByText(event.note!)).toBeNull();
    await user.click(screen.getByRole('button', { name: /等待分配.*联合确认.*陈越/ }));
    const details = within(await screen.findByRole('dialog'));
    for (const value of ['等待分配', to, '陈越', event.note!]) {
      expect(details.getByText(value)).toBeVisible();
    }
    await user.click(details.getByRole('button'));
    expect(screen.queryByText(event.note!)).toBeNull();
    expect(filter).toHaveAttribute('aria-pressed', 'true');
  });

  it('leaves unstructured event content intact and renders a contextual empty state', async () => {
    const user = userEvent.setup();
    const raw = '上游自定义事件 → 原文';
    render(<UnifiedTimeline mobile items={[{ ...event, eventType: 'CUSTOM', content: raw }]} />);
    expect(screen.getByText(raw)).toBeVisible();
    expect(screen.queryByText(event.note!)).toBeNull();
    await user.click(screen.getByRole('button', { name: '评论 0' }));
    expect(screen.getByText('暂无评论')).toBeVisible();
  });

  it('uses the normal localized event fallback when neither state is supplied', () => {
    render(<UnifiedTimeline mobile items={[{ ...event, fromValDisplay: null, toValDisplay: null, operatorDisplayName: null }]} />);
    expect(screen.getByText('工单状态已变更')).toBeVisible();
    expect(screen.getByText('备注：已复现，核对优惠分摊规则。')).toBeVisible();
    expect(screen.queryByText('未知')).toBeNull();
  });

  it('observes the real mobile scroller only after the tab opens and loads the next window once', () => {
    const load = vi.fn();
    const observe = vi.fn();
    let root: Element | Document | null | undefined;
    let reachEnd: () => void = () => {};
    vi.stubGlobal('IntersectionObserver', class {
      constructor(callback: IntersectionObserverCallback, options: IntersectionObserverInit) {
        root = options.root;
        reachEnd = () => callback([{ isIntersecting: true } as IntersectionObserverEntry], this as unknown as IntersectionObserver);
      }
      observe = observe;
      disconnect() {}
    });
    const feed = (hidden: boolean) => (
      <div className="aw-content" style={{ overflowY: 'auto' }}>
        <div style={{ overflowY: 'visible' }}>
          <UnifiedTimeline mobile hidden={hidden} hasMore onLoadMore={load} items={[event]} />
        </div>
      </div>
    );
    const { container, rerender } = render(feed(true));
    expect(observe).not.toHaveBeenCalled();
    rerender(feed(false));
    expect(root).toBe(container.firstElementChild);
    expect(observe).toHaveBeenCalledWith(screen.getByTestId('timeline-load-more'));
    act(() => { reachEnd(); reachEnd(); });
    expect(load).toHaveBeenCalledTimes(1);
  });
});
