import { beforeEach, describe, expect, it } from 'vitest';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { i18n } from '@/shared/i18n';
import { useAuthStore } from '@/shared/auth/store';
import { RuntimeBindingConfig } from './RuntimeBindingConfig';
import type { RuntimeBinding } from './api';

const binding: RuntimeBinding = { executorId: '50', agentId: '2', name: 'Chief', providerId: 'qca', model: 'auto',
  maxConcurrentDispatches: 5, configVersion: '1', observedConfigVersion: '1', desiredState: 'RUNNING', online: true };
const config = { model: 'auto', maxConcurrentDispatches: 5, memoryMode: 'none', reasoningEffort: null, contextWindow: null, version: 4 };
function show(providerId = 'qca') {
  render(<QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } })}>
    <RuntimeBindingConfig binding={{ ...binding, providerId }} runtimeId="9" />
  </QueryClientProvider>);
}
const events = () => {
  const user = userEvent.setup();
  return {
    click: async (element: Element) => { await act(async () => { await user.click(element); }); },
    clear: async (element: Element) => { await act(async () => { await user.clear(element); }); },
    type: async (element: HTMLElement, text: string) => { await act(async () => { await user.type(element, text); }); },
  };
};
describe('RuntimeBindingConfig', () => {
  beforeEach(() => useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'Space', description: '' }, 'ADMIN'));
  it('edits a QCA model and concurrency with the stored version, without requesting a PAT or changing other settings', async () => {
    const writes: unknown[] = [];
    server.use(
      http.get('/api/executors/50/launch-config', () => HttpResponse.json({ success: true, data: config })),
      http.get('/api/executors/50/qca-models', () => HttpResponse.json({ success: true, data: [{ id: 'dfmodel', name: 'Cloud model' }] })),
      http.put('/api/executors/50/launch-config', async ({ request }) => { const body = await request.json(); writes.push(body); return HttpResponse.json({ success: true, data: { ...config, version: 5 } }); }),
    );
    show(); const user = events();
    await user.click(screen.getByRole('button', { name: '编辑配置' }));
    const model = await screen.findByLabelText('模型');
    expect(screen.queryByLabelText('个人访问令牌（PAT）')).not.toBeInTheDocument();
    await user.click(model); await user.click(await screen.findByText('Cloud model', { selector: '.ant-select-item-option-content' }));
    const concurrency = screen.getByLabelText('并发度'); await waitFor(() => expect(concurrency).toHaveValue('5'));
    await user.clear(concurrency); await waitFor(() => expect(concurrency).toHaveValue('')); await user.type(concurrency, '7');
    await waitFor(() => expect(concurrency).toHaveValue('7'));
    await user.click(screen.getByRole('button', { name: '保存配置' }));
    await waitFor(() => expect(writes).toEqual([{ version: 4, model: 'dfmodel', maxConcurrentDispatches: 7 }]));
    expect(await screen.findByText('配置已保存，等待运行时应用。')).toBeInTheDocument();
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  });
  it('warns when the saved concurrency exceeds the binding ceiling', async () => {
    server.use(
      http.get('/api/executors/50/launch-config', () => HttpResponse.json({ success: true, data: {
        ...config, maxConcurrentDispatches: 9999, maxConcurrentDispatchesCeiling: 10 } })),
      http.get('/api/executors/50/qca-models', () => HttpResponse.json({ success: true, data: [] })),
    );
    show(); const user = events();
    await user.click(screen.getByRole('button', { name: '编辑配置' }));
    expect(await screen.findByText(/当前执行器版本最多支持 10/)).toBeInTheDocument();
    const concurrency = screen.getByLabelText('并发度');
    await user.clear(concurrency);
    await user.type(concurrency, '5');
    await waitFor(() => expect(screen.queryByText(/当前执行器版本最多支持/)).not.toBeInTheDocument());
  });
  it('preserves local memory, reasoning and context values while changing concurrency', async () => {
    const writes: unknown[] = [];
    server.use(
      http.get('/api/executors/50/launch-config', () => HttpResponse.json({ success: true, data: { ...config, model: 'ultimate', reasoningEffort: 'low', contextWindow: '1000000' } })),
      http.get('/api/executor-model-catalogs/qoder', () => HttpResponse.json({ success: true, data: { models: [{ id: 'ultimate', name: 'Ultimate' }] } })),
      http.put('/api/executors/50/launch-config', async ({ request }) => { writes.push(await request.json()); return HttpResponse.json({ success: true, data: config }); }),
    );
    show('qoder'); const user = events(); await user.click(screen.getByRole('button', { name: '编辑配置' }));
    const concurrency = await screen.findByLabelText('并发度'); await waitFor(() => expect(concurrency).toHaveValue('5'));
    await user.clear(concurrency); await waitFor(() => expect(concurrency).toHaveValue('')); await user.type(concurrency, '3');
    await waitFor(() => expect(concurrency).toHaveValue('3'));
    await user.click(screen.getByRole('button', { name: '保存配置' }));
    await waitFor(() => expect(writes).toEqual([{ version: 4, model: 'ultimate', maxConcurrentDispatches: 3, memoryMode: 'none', reasoningEffort: 'low', contextWindow: '1000000' }]));
  });
  it('keeps a failed draft visible and reloads the current version explicitly after a conflict', async () => {
    let version = 4; const versions: number[] = [];
    server.use(
      http.get('/api/executors/50/launch-config', () => HttpResponse.json({ success: true, data: { ...config, version } })),
      http.get('/api/executors/50/qca-models', () => new HttpResponse(null, { status: 503 })),
      http.put('/api/executors/50/launch-config', async ({ request }) => {
        const body = await request.json() as { version: number }; versions.push(body.version);
        if (body.version === 4) { version = 5; return HttpResponse.json({ success: false, code: '17005', message: 'Configuration conflict' }); }
        return HttpResponse.json({ success: true, data: { ...config, version: 6 } });
      }),
    );
    show(); const user = events(); await user.click(screen.getByRole('button', { name: '编辑配置' }));
    const concurrency = await screen.findByLabelText('并发度'); await waitFor(() => expect(concurrency).toHaveValue('5'));
    await user.clear(concurrency); await waitFor(() => expect(concurrency).toHaveValue('')); await user.type(concurrency, '7');
    await waitFor(() => expect(concurrency).toHaveValue('7'));
    await user.click(screen.getByRole('button', { name: '保存配置' }));
    const dialog = screen.getByRole('dialog'); expect(await within(dialog).findByText('Configuration conflict')).toBeInTheDocument();
    expect(concurrency).toHaveValue('7');
    await user.click(screen.getByRole('button', { name: '重新加载配置' }));
    await waitFor(() => expect(concurrency).toHaveValue('5'));
    await user.click(screen.getByRole('button', { name: '保存配置' }));
    await waitFor(() => expect(versions).toEqual([4, 5]));
  });
  it('cannot save when the configuration cannot be read', async () => {
    server.use(http.get('/api/executors/50/launch-config', () => new HttpResponse(null, { status: 503 })),
      http.get('/api/executors/50/qca-models', () => HttpResponse.json({ success: true, data: [] })));
    show(); const user = events(); await user.click(screen.getByRole('button', { name: '编辑配置' }));
    expect(screen.getByRole('button', { name: '保存配置' })).toBeDisabled();
    await user.click(screen.getByRole('button', { name: /取\s*消/ }));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  });
  it('defaults a missing saved model and concurrency to auto and 10', async () => {
    const writes: unknown[] = [];
    server.use(
      http.get('/api/executors/50/launch-config', () => HttpResponse.json({ success: true, data: {
        model: null, maxConcurrentDispatches: null, memoryMode: 'none', reasoningEffort: null, contextWindow: null, version: 4 } })),
      http.get('/api/executors/50/qca-models', () => HttpResponse.json({ success: true, data: [] })),
      http.put('/api/executors/50/launch-config', async ({ request }) => {
        writes.push(await request.json());
        return HttpResponse.json({ success: true, data: { ...config, version: 5 } });
      }),
    );
    show(); const user = events();
    await user.click(screen.getByRole('button', { name: '编辑配置' }));
    const concurrency = await screen.findByLabelText('并发度');
    await waitFor(() => expect(concurrency).toHaveValue('10'));
    await user.click(screen.getByRole('button', { name: '保存配置' }));
    await waitFor(() => expect(writes).toEqual([{ version: 4, model: 'auto', maxConcurrentDispatches: 10 }]));
  });
  it('clamps concurrency above 9999 before saving', async () => {
    const writes: unknown[] = [];
    server.use(
      http.get('/api/executors/50/launch-config', () => HttpResponse.json({ success: true, data: config })),
      http.get('/api/executors/50/qca-models', () => HttpResponse.json({ success: true, data: [] })),
      http.put('/api/executors/50/launch-config', async ({ request }) => {
        writes.push(await request.json());
        return HttpResponse.json({ success: true, data: { ...config, version: 5 } });
      }),
    );
    show(); const user = events();
    await user.click(screen.getByRole('button', { name: '编辑配置' }));
    const concurrency = await screen.findByLabelText('并发度');
    expect(await screen.findByText('并发任务数即同时执行的任务数量，不预留交互槽位。')).toBeInTheDocument();
    await waitFor(() => expect(concurrency).toHaveValue('5'));
    fireEvent.change(concurrency, { target: { value: '10000' } });
    fireEvent.blur(concurrency);
    await waitFor(() => expect(concurrency).toHaveValue('9999'));
    await user.click(screen.getByRole('button', { name: '保存配置' }));
    await waitFor(() => expect(writes).toEqual([{ version: 4, model: 'auto', maxConcurrentDispatches: 9999 }]));
  });
  it('shows localized validation and help for the concurrency range', async () => {
    server.use(
      http.get('/api/executors/50/launch-config', () => HttpResponse.json({ success: true, data: config })),
      http.get('/api/executors/50/qca-models', () => HttpResponse.json({ success: true, data: [] })),
    );
    show(); const user = events();
    await user.click(screen.getByRole('button', { name: '编辑配置' }));
    const concurrency = await screen.findByLabelText('并发度');
    expect(await screen.findByText('并发任务数即同时执行的任务数量，不预留交互槽位。')).toBeInTheDocument();
    await waitFor(() => expect(concurrency).toHaveValue('5'));
    await user.clear(concurrency);
    await user.click(screen.getByRole('button', { name: '保存配置' }));
    expect(await screen.findByText('并发度必须为 1 到 9999 的整数。')).toBeInTheDocument();
  });
  it('shows English validation and help for the concurrency range', async () => {
    server.use(
      http.get('/api/executors/50/launch-config', () => HttpResponse.json({ success: true, data: config })),
      http.get('/api/executors/50/qca-models', () => HttpResponse.json({ success: true, data: [] })),
    );
    try {
      await act(async () => { await i18n.changeLanguage('en-US'); });
      show(); const user = events();
      await user.click(screen.getByRole('button', { name: 'Edit configuration' }));
      const concurrency = await screen.findByLabelText('Concurrency');
      expect(await screen.findByText('Concurrency is exactly the number of simultaneous tasks, with no slot reserved for interactions.')).toBeInTheDocument();
      await waitFor(() => expect(concurrency).toHaveValue('5'));
      await user.clear(concurrency);
      await user.click(screen.getByRole('button', { name: 'Save configuration' }));
      expect(await screen.findByText('Concurrency must be an integer from 1 to 9999.')).toBeInTheDocument();
    } finally {
      await act(async () => { await i18n.changeLanguage('zh-CN'); });
    }
  });
});
