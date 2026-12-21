import { describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { NotificationDetailModal } from './NotificationDetailModal';
import { TYPE_TAG_COLOR } from './notificationMeta';
import type { Notification } from '@/shared/types/notification';
import '@/shared/i18n';

function notification(overrides: Partial<Notification> = {}): Notification {
  return {
    id: 1,
    type: 'WORKITEM_EXECUTION_ABNORMAL',
    title: '工单执行异常 · 更新执行器配置（#42）',
    content: '异常步骤：上传执行结果\n异常原因：上传回执解析失败',
    link: '/workitems/42?workspaceId=7',
    refType: 'WORKITEM',
    refId: 42,
    status: 'UNREAD',
    gmtCreate: '2026-11-27T10:00:00.000Z',
    relatedLinks: null,
    ...overrides,
  };
}

describe('NotificationDetailModal execution abnormal', () => {
  it('renders the red type label, both body lines and the work item action', () => {
    render(
      <MemoryRouter>
        <NotificationDetailModal notification={notification()} open onClose={vi.fn()} />
      </MemoryRouter>,
    );

    expect(screen.getByText('工单执行异常')).toBeInTheDocument();
    expect(screen.getByText(/异常步骤：上传执行结果/)).toBeInTheDocument();
    expect(screen.getByText(/异常原因：上传回执解析失败/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '查看工单' })).toBeInTheDocument();
    expect(TYPE_TAG_COLOR.WORKITEM_EXECUTION_ABNORMAL).toBe('red');
  });

  it('keeps the existing generic action label for other notification types', () => {
    render(
      <MemoryRouter>
        <NotificationDetailModal
          notification={notification({ type: 'WATCHED_STATUS_CHANGED', title: '状态更新', content: '状态变更为进行中' })}
          open
          onClose={vi.fn()}
        />
      </MemoryRouter>,
    );

    expect(screen.getByRole('button', { name: '前往处理' })).toBeInTheDocument();
  });
});