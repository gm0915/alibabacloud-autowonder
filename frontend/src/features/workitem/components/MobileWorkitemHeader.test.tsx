import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import { describe, it, expect, vi } from 'vitest';
import type { WorkitemDetail } from '@/shared/types/workitem';
import { WorkitemActionBar } from './WorkitemActionBar';

vi.mock('./ShareWorkitemButton', () => ({ ShareWorkitemButton: () => <button>分享</button> }));

function setup({ bound = false, readOnly = false, activity = false, external = false } = {}) {
  const item = {
    id: 2073, workType: 'BUG', title: '退款金额校验', priority: 1,
    statusName: '进行中', statusCategory: 'IN_PROGRESS', sdlcId: bound ? 8 : null,
    assigneeName: '林晓', gmtModified: '2026-12-01T06:32:00Z',
  } as WorkitemDetail;
  const actions = { onStartDelivery: vi.fn(), onTransition: vi.fn(), onToggleWatch: vi.fn(), onAddComment: vi.fn() };
  const onEdit = vi.fn();
  render(<MemoryRouter><WorkitemActionBar {...actions} workType={item.workType} priority={item.priority} statusName={item.statusName} hasSdlc={item.sdlcId != null}
    mobile={{ item, readOnly, activity, onEdit: external ? undefined : onEdit }}/>
  </MemoryRouter>);
  return { user: userEvent.setup(), onEdit, ...actions };
}

const button = (name: string) => screen.getByRole('button', { name });

describe('mobile work item action placement', () => {
  it('keeps transition and launch independently reachable even for an in-progress unbound item', async () => {
    const { user, onEdit, onTransition, onStartDelivery, onToggleWatch } = setup();
    const dock = screen.getByTestId('workitem-action-bar');
    expect(dock).toHaveAttribute('data-has-secondary', 'true');
    expect(within(dock).getAllByRole('button').map(el => el.textContent)).toEqual(['关注','编辑','流转状态','启动交付']);
    await user.click(button('流转状态'));
    expect(onTransition).toHaveBeenCalledOnce();
    expect(onStartDelivery).not.toHaveBeenCalled();
    await user.click(button('启动交付'));
    await user.click(button('编辑'));
    await user.click(button('关注工单'));
    expect(onStartDelivery).toHaveBeenCalledOnce();
    expect(onEdit).toHaveBeenCalledOnce();
    expect(onToggleWatch).toHaveBeenCalledOnce();
  });
  it('keeps transition after binding and exposes reassignment in more', async () => {
    const { user, onStartDelivery } = setup({ bound: true });
    expect(screen.getByTestId('workitem-action-bar')).toHaveAttribute('data-has-secondary', 'false');
    expect(button('流转状态')).toBeVisible();
    expect(screen.queryByText('启动交付')).toBeNull();
    await user.click(button('更多工单操作'));
    await user.click(await screen.findByRole('button', { name: '重新指派' }));
    expect(onStartDelivery).toHaveBeenCalledOnce();
  });
  it('reserves the dock for the composer on activity and makes launch available in more', async () => {
    const { user, onStartDelivery } = setup({ activity: true });
    expect(screen.queryByTestId('workitem-action-bar')).toBeNull();
    await user.click(button('更多工单操作'));
    await user.click(await screen.findByRole('button', { name: '启动交付' }));
    expect(onStartDelivery).toHaveBeenCalledOnce();
  });
  it('shows full metadata but no write actions for read-only members', async () => {
    const { user } = setup({ readOnly: true });
    expect(screen.getByText('仅可查看')).toBeVisible();
    await user.click(button('更多工单操作'));
    expect(screen.queryByText('启动交付')).toBeNull();
    expect(screen.queryByText('编辑工单')).toBeNull();
    await user.click(await screen.findByRole('button', { name: '工单信息' }));
    expect(await screen.findByText('林晓')).toBeVisible();
    expect(screen.getByText('#2073')).toBeVisible();
  });
  it('omits editing on external items while leaving workflow actions intact', () => {
    setup({ external: true });
    expect(screen.queryByText('编辑')).toBeNull();
    expect(button('流转状态')).toBeVisible();
    expect(button('启动交付')).toBeVisible();
  });
  it('keeps the mobile heading accessible name aligned with the desktop title', () => {
    setup();
    expect(screen.getByRole('heading', { name: '退款金额校验' })).toBeVisible();
    expect(screen.getByTestId('workitem-action-tags')).toBeVisible();
  });
  it('closes the mobile action sheet from its close control', async () => {
    const { user } = setup();
    await user.click(button('更多工单操作'));
    const dialog = await screen.findByRole('dialog');
    await user.click(within(dialog).getByRole('button', { name: /close|关闭/i }));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  });
});
