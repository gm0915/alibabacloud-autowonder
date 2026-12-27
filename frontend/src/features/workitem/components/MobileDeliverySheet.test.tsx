import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { message } from 'antd';
import dayjs from 'dayjs';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { useAuthStore } from '@/shared/auth/store';
import { clearClarificationPrefill, readClarificationPrefill, writeClarificationPrefill } from '../clarification/prefill';
import { StartDeliveryModal } from './StartDeliveryModal';

const { assign, listSquads, getSquadMembers } = vi.hoisted(() => ({
  assign: vi.fn(),
  listSquads: vi.fn(),
  getSquadMembers: vi.fn(),
}));
vi.mock('../hooks', () => ({ useAssignWorkitem: () => ({ mutateAsync: assign, isPending: false }) }));
vi.mock('@/features/squad/api', () => ({ listSquads, getSquadMembers }));

function show(reassign = false) {
  const close = vi.fn();
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  render(<QueryClientProvider client={client}>
    <StartDeliveryModal mobile open workitemId={123} hasSdlc={reassign} onClose={close} />
  </QueryClientProvider>);
  const button = screen.getByRole('button', { name: reassign ? '重新指派' : '启动交付' });
  return { close, button, team: screen.getByLabelText('交付小队'), agent: screen.getByLabelText('首步执行 Agent') };
}

describe('Mobile delivery actions', () => {
  beforeEach(() => {
    useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'Alpha', description: '' }, 'READ_WRITE');
    clearClarificationPrefill(123);
    assign.mockReset();
    listSquads.mockReset();
    getSquadMembers.mockReset();
    listSquads.mockImplementation(async () => ({ list: [{ id: 1, name: 'Alpha' }, { id: 2, name: 'Beta' }] }));
    getSquadMembers.mockImplementation(async (id: number) => [
      { agentId: 101, agentKind: 'PLATFORM', agentName: 'Hidden' },
      ...(id === 1 ? [{ agentId: 12, agentName: 'Case', roleCode: 'DEV' }] : []),
    ]);
    vi.spyOn(message, 'success').mockImplementation(() => undefined as unknown as ReturnType<typeof message.success>);
    return () => { vi.restoreAllMocks(); clearClarificationPrefill(123); };
  });

  it('clears a changed squad’s target, excludes platform agents and cancels without writing', async () => {
    const { button, team, agent, close } = show();
    expect(button).toBeDisabled();
    expect(agent).toBeDisabled();
    await screen.findByText('Alpha');
    fireEvent.change(team, { target: { value: '1' } });
    await screen.findByText('Case (DEV)');
    expect(screen.queryByText('Hidden')).toBeNull();
    fireEvent.change(agent, { target: { value: '12' } });
    expect(button).toBeEnabled();
    fireEvent.change(team, { target: { value: '2' } });
    expect(await screen.findByRole('alert')).toHaveTextContent('没有可用的数字员工');
    expect(agent).toHaveValue('');
    expect(button).toBeDisabled();
    fireEvent.click(screen.getByRole('button', { name: /取\s*消/ }));
    expect(close).toHaveBeenCalledOnce();
    expect(assign).not.toHaveBeenCalled();
  });

  it('retains valid prefill when an immediate assignment fails and retries with the same restart token', async () => {
    writeClarificationPrefill(123, { squadId: 1, agentId: 12 });
    assign.mockRejectedValueOnce(new Error('offline')).mockResolvedValueOnce({});
    const { button, close } = show();
    await waitFor(() => expect(button).toBeEnabled());
    fireEvent.click(button);
    fireEvent.click(button);
    expect(await screen.findByRole('alert')).toHaveTextContent('启动交付失败');
    expect(assign).toHaveBeenCalledOnce();
    expect(close).not.toHaveBeenCalled();
    expect(readClarificationPrefill(123)).not.toBeNull();
    fireEvent.click(button);
    await waitFor(() => expect(close).toHaveBeenCalledOnce());
    expect(assign.mock.calls[0][0]).toEqual({ id: 123, squadId: 1, assigneeRef: 12, scheduledStartAt: undefined, restartToken: expect.any(String) });
    expect(assign.mock.calls[1]).toEqual(assign.mock.calls[0]);
    expect(readClarificationPrefill(123)).toBeNull();
  });

  it('uses the mobile calendar for explicit reassignment and converts the selected local minute to UTC', async () => {
    writeClarificationPrefill(123, { squadId: 1, agentId: 12 });
    const { team, agent, button, close } = show(true);
    await screen.findByText('Alpha');
    expect(team).toHaveValue('');
    fireEvent.change(team, { target: { value: '1' } });
    await screen.findByText('Case (DEV)');
    fireEvent.change(agent, { target: { value: '12' } });
    fireEvent.click(screen.getByRole('button', { name: '定时执行' }));
    const time = screen.getByLabelText('计划执行');
    expect(time).toHaveAttribute('readonly');
    expect(button).toBeDisabled();
    fireEvent.click(time);
    const picker = await waitFor(() => {
      const root = document.querySelector('.aw-delivery-calendar');
      expect(root).toBeInTheDocument();
      return root!;
    });
    fireEvent.click(picker.querySelector('.ant-picker-header-next-btn')!);
    const target = dayjs().add(1, 'month').startOf('month').hour(23).minute(59);
    fireEvent.click(picker.querySelector(`td[title="${target.format('YYYY-MM-DD')}"]`)!);
    fireEvent.click(picker.querySelector('[data-type="hour"] [data-value="23"]')!);
    fireEvent.click(picker.querySelector('[data-type="minute"] [data-value="59"]')!);
    expect(button).toBeDisabled();
    fireEvent.click(picker.querySelector('.ant-picker-ok button')!);
    await waitFor(() => expect(button).toBeEnabled());
    expect(time).toHaveValue(target.format('YYYY-MM-DD HH:mm'));
    fireEvent.click(button);
    await waitFor(() => expect(close).toHaveBeenCalledOnce());
    expect(assign).toHaveBeenCalledWith(expect.objectContaining({ scheduledStartAt: target.toISOString() }));
  });

  it('releases the submit guard when switching to immediate execution with the mobile calendar open', async () => {
    writeClarificationPrefill(123, { squadId: 1, agentId: 12 });
    const { button } = show();
    await waitFor(() => expect(button).toBeEnabled());
    fireEvent.click(screen.getByRole('button', { name: '定时执行' }));
    fireEvent.click(screen.getByLabelText('计划执行'));
    await waitFor(() => expect(document.querySelector('.aw-delivery-calendar')).toBeVisible());
    fireEvent.click(screen.getByRole('button', { name: '立即执行' }));
    expect(button).toBeEnabled();
    expect(screen.queryByLabelText('计划执行')).toBeNull();
    expect(assign).not.toHaveBeenCalled();
  });

  it('prevents past dates and elapsed times in the mobile calendar without blocking immediate delivery', async () => {
    writeClarificationPrefill(123, { squadId: 1, agentId: 12 });
    const { button } = show();
    await waitFor(() => expect(button).toBeEnabled());
    fireEvent.click(screen.getByRole('button', { name: '定时执行' }));
    fireEvent.click(screen.getByLabelText('计划执行'));
    const yesterday = dayjs().subtract(1, 'day').format('YYYY-MM-DD');
    const root = document.querySelector('.aw-delivery-calendar')!;
    expect(root.querySelector(`td[title="${yesterday}"]`)).toHaveClass('ant-picker-cell-disabled');
    fireEvent.click(root.querySelector('.ant-picker-cell-today')!);
    fireEvent.click(root.querySelector('[data-type="hour"] [data-value="0"]')!);
    fireEvent.click(root.querySelector('[data-type="minute"] [data-value="0"]')!);
    fireEvent.click(root.querySelector('.ant-picker-ok button')!);
    expect(await screen.findByRole('alert')).toHaveTextContent('计划执行时间必须是将来的时间点');
    expect(button).toBeDisabled();
    fireEvent.click(screen.getByRole('button', { name: '立即执行' }));
    expect(button).toBeEnabled();
    expect(assign).not.toHaveBeenCalled();
  });

  it('retries the squad lookup from the load failure alert', async () => {
    listSquads.mockRejectedValueOnce(new Error('offline'));
    const { close } = show();
    const retry = await screen.findByRole('button', { name: '重试' });

    expect(screen.getByRole('alert')).toHaveTextContent('交付小队列表加载失败');
    expect(listSquads).toHaveBeenCalledTimes(1);

    fireEvent.click(retry);

    await screen.findByText('Alpha');
    expect(listSquads).toHaveBeenCalledTimes(2);
    expect(screen.queryByText('交付小队列表加载失败')).toBeNull();
    expect(close).not.toHaveBeenCalled();
  });
});
