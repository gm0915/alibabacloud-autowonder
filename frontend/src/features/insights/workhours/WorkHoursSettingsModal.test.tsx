import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, cleanup, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { Modal, message } from 'antd';
import { server } from '@/test/mocks/server';
import { i18n } from '@/shared/i18n';
import { useAuthStore } from '@/shared/auth/store';
import { WorkHoursSettingsModal } from './WorkHoursSettingsModal';

function apiOk<T>(data: T) {
  return { success: true, code: '0', message: '', traceId: null, data };
}

function summary(overrides: Partial<{ workStart: string; workEnd: string; timezone: string; calendarScope: string }> = {}) {
  return {
    workStart: '09:00',
    workEnd: '18:00',
    timezone: 'Asia/Shanghai',
    calendarScope: 'CALENDAR_2026',
    ...overrides,
  };
}

function renderModal(onClose = vi.fn(), open = true) {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } });
  const view = render(
    <QueryClientProvider client={queryClient}>
      <WorkHoursSettingsModal open={open} onClose={onClose} />
    </QueryClientProvider>,
  );
  const rerenderModal = (nextOpen: boolean) => view.rerender(
    <QueryClientProvider client={queryClient}>
      <WorkHoursSettingsModal open={nextOpen} onClose={onClose} />
    </QueryClientProvider>,
  );
  return { ...view, rerenderModal, onClose, queryClient };
}

describe('WorkHoursSettingsModal', () => {
  beforeEach(async () => {
    await i18n.changeLanguage('zh-CN');
    useAuthStore.getState().clear();
    useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'O', description: '' }, 'ADMIN');
  });

  afterEach(() => {
    act(() => { Modal.destroyAll(); message.destroy(); });
    cleanup();
    vi.restoreAllMocks();
    localStorage.clear();
  });

  it('shows effective values and disabled controls to non-admin members', async () => {
    useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'O', description: '' }, 'READ_WRITE');
    server.use(http.get('/api/insights/work-hours', () => HttpResponse.json(apiOk(summary({
      workStart: '08:30', workEnd: '17:30',
    })))));

    renderModal();

    expect(await screen.findByText('08:30–17:30')).toBeInTheDocument();
    expect(screen.getByText('时区：Asia/Shanghai')).toBeInTheDocument();
    expect(screen.getAllByText('只读 · 仅管理员可修改').length).toBeGreaterThan(0);
    expect(screen.getByLabelText('工作开始时间')).toBeDisabled();
    expect(screen.getByLabelText('工作结束时间')).toBeDisabled();
    expect(screen.getByRole('combobox', { name: '时区' })).toBeDisabled();
    expect(screen.getByRole('button', { name: '恢复默认 09:00–18:00' })).toBeDisabled();
    expect(screen.getByRole('button', { name: '保存工作时间段' })).toBeDisabled();
  });

  it('validates, confirms diff with timezone and saves three settings items', async () => {
    let savedBody: unknown;
    const success = vi.spyOn(message, 'success');
    const onClose = vi.fn();
    server.use(
      http.get('/api/insights/work-hours', () => HttpResponse.json(apiOk(summary()))),
      http.put('/api/settings/INSIGHTS_WORK_HOURS', async ({ request }) => {
        savedBody = await request.json();
        return HttpResponse.json(apiOk(null));
      }),
    );
    const user = userEvent.setup();
    renderModal(onClose);

    const start = await screen.findByLabelText('工作开始时间');
    await waitFor(() => expect(start).toHaveValue('09:00'));
    expect(screen.getByLabelText('工作结束时间')).toHaveValue('18:00');
    await user.clear(start);
    await user.type(start, '08:30');
    const end = screen.getByLabelText('工作结束时间');
    await user.clear(end);
    await user.type(end, '17:30');
    await user.click(screen.getByRole('combobox', { name: '时区' }));
    const option = await waitFor(() => {
      const found = Array.from(document.querySelectorAll('.ant-select-item-option-content'))
        .find(node => node.textContent === 'Asia/Tokyo') as HTMLElement | undefined;
      expect(found).toBeTruthy();
      return found!;
    });
    await user.click(option);

    await user.click(screen.getByRole('button', { name: '保存工作时间段' }));
    const dialog = await waitFor(() => {
      const found = document.querySelector('.ant-modal-confirm') as HTMLElement | null;
      expect(found).not.toBeNull();
      return found!;
    });
    expect(within(dialog).getByText(/当前生效：09:00–18:00（Asia\/Shanghai） → 修改为：08:30–17:30（Asia\/Tokyo）/)).toBeInTheDocument();
    await user.click(within(dialog).getByRole('button', { name: '保存工作时间段' }));

    await waitFor(() => expect(savedBody).toEqual({
      items: [
        { key: 'work_start', valueJson: '08:30', secret: false },
        { key: 'work_end', valueJson: '17:30', secret: false },
        { key: 'work_timezone', valueJson: 'Asia/Tokyo', secret: false },
      ],
    }));
    await waitFor(() => expect(success).toHaveBeenCalledWith('工作时间段已保存，历史数据全量重算已触发'));
    await waitFor(() => expect(onClose).toHaveBeenCalledOnce());
  });

  it('rejects invalid or reversed ranges before opening confirmation or saving', async () => {
    let puts = 0;
    server.use(
      http.get('/api/insights/work-hours', () => HttpResponse.json(apiOk(summary()))),
      http.put('/api/settings/INSIGHTS_WORK_HOURS', () => { puts += 1; return HttpResponse.json(apiOk(null)); }),
    );
    const user = userEvent.setup();
    renderModal();

    const start = await screen.findByLabelText('工作开始时间');
    await waitFor(() => expect(start).toHaveValue('09:00'));
    await user.clear(start);
    await user.type(start, '9:00');
    await user.click(screen.getByRole('button', { name: '保存工作时间段' }));
    expect(await screen.findByText('请输入 HH:mm 格式的时间（00:00–23:59）')).toBeInTheDocument();

    await user.clear(start);
    await user.type(start, '18:00');
    const end = screen.getByLabelText('工作结束时间');
    await user.clear(end);
    await user.type(end, '18:00');
    await user.click(screen.getByRole('button', { name: '保存工作时间段' }));
    expect(await screen.findByText('工作开始时间必须早于结束时间（不支持跨天）')).toBeInTheDocument();
    expect(puts).toBe(0);
    expect(screen.queryByText('确认修改工作时间段？')).not.toBeInTheDocument();
  });

  it('keeps unchanged or reset edits local and reports save failures without closing', async () => {
    const info = vi.spyOn(message, 'info');
    const error = vi.spyOn(message, 'error');
    let puts = 0;
    server.use(
      http.get('/api/insights/work-hours', () => HttpResponse.json(apiOk(summary()))),
      http.put('/api/settings/INSIGHTS_WORK_HOURS', () => {
        puts += 1;
        return HttpResponse.json({ success: false, code: '10000', message: 'raw failure' }, { status: 500 });
      }),
    );
    const user = userEvent.setup();
    const onClose = vi.fn();
    renderModal(onClose);

    const start = await screen.findByLabelText('工作开始时间');
    await waitFor(() => expect(start).toHaveValue('09:00'));
    await user.click(screen.getByRole('button', { name: '保存工作时间段' }));
    expect(info).toHaveBeenCalledWith('工作时间段未变化，无需保存');
    expect(screen.queryByText('确认修改工作时间段？')).not.toBeInTheDocument();

    await user.clear(start);
    await user.type(start, '08:00');
    await user.click(screen.getByRole('button', { name: '保存工作时间段' }));
    const dialog = await waitFor(() => {
      const found = document.querySelector('.ant-modal-confirm') as HTMLElement | null;
      expect(found).not.toBeNull();
      return found!;
    });
    await user.click(within(dialog).getByRole('button', { name: '保存工作时间段' }));
    await waitFor(() => expect(error).toHaveBeenCalledWith('保存失败，请稍后重试'));
    expect(onClose).not.toHaveBeenCalled();
    expect(start).toHaveValue('08:00');
    expect(screen.getByText('09:00–18:00')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: '恢复默认 09:00–18:00' }));
    await waitFor(() => expect(start).toHaveValue('09:00'));
    expect(screen.getByLabelText('工作结束时间')).toHaveValue('18:00');
    expect(puts).toBe(1);
  });

  it('falls back to default values when the summary query fails and honors closed state', async () => {
    server.use(http.get('/api/insights/work-hours', () => HttpResponse.json(
      { success: false, code: '500', message: 'raw' },
      { status: 500 },
    )));
    const { rerenderModal } = renderModal(vi.fn(), false);
    rerenderModal(true);
    expect(await screen.findByText('工作时间段设置')).toBeInTheDocument();
    expect(screen.getByLabelText('工作开始时间')).toHaveValue('09:00');
    expect(screen.getByLabelText('工作结束时间')).toHaveValue('18:00');
    expect(screen.getAllByText('09:00–18:00').length).toBeGreaterThan(0);
    expect(screen.getByText('时区：Asia/Shanghai')).toBeInTheDocument();
  });

  it('displays a non-whitelisted effective timezone and omits unchanged timezone on save', async () => {
    let savedBody: unknown;
    server.use(
      http.get('/api/insights/work-hours', () => HttpResponse.json(apiOk(summary({ timezone: 'Asia/Kolkata' })))),
      http.put('/api/settings/INSIGHTS_WORK_HOURS', async ({ request }) => {
        savedBody = await request.json();
        return HttpResponse.json(apiOk(null));
      }),
    );
    const user = userEvent.setup();
    renderModal();

    const start = await screen.findByLabelText('工作开始时间');
    await waitFor(() => expect(start).toHaveValue('09:00'));
    expect(screen.getByText('时区：Asia/Kolkata')).toBeInTheDocument();
    await user.click(screen.getByRole('combobox', { name: '时区' }));
    const option = await waitFor(() => {
      const found = Array.from(document.querySelectorAll('.ant-select-item-option-content'))
        .find(node => node.textContent === 'Asia/Kolkata') as HTMLElement | undefined;
      expect(found).toBeTruthy();
      return found!;
    });
    await user.click(option);
    await user.clear(start);
    await user.type(start, '08:00');
    await user.click(screen.getByRole('button', { name: '保存工作时间段' }));
    const dialog = await waitFor(() => {
      const found = document.querySelector('.ant-modal-confirm') as HTMLElement | null;
      expect(found).not.toBeNull();
      return found!;
    });
    await user.click(within(dialog).getByRole('button', { name: '保存工作时间段' }));

    await waitFor(() => expect(savedBody).toEqual({
      items: [
        { key: 'work_start', valueJson: '08:00', secret: false },
        { key: 'work_end', valueJson: '18:00', secret: false },
      ],
    }));
  });
});
