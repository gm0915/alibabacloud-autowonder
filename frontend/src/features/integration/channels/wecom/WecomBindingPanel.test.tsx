import { beforeEach, afterEach, describe, it, expect } from 'vitest';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter } from 'react-router-dom';
import { message } from 'antd';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { useAuthStore } from '@/shared/auth/store';
import { WecomBindingPanel } from './WecomBindingPanel';
import type { WecomBinding } from './wecomApi';

const binding: WecomBinding = {
  id: 1, platformConfigId: 9, groupId: 'wrGroup1', routeVersion: 0, agentId: 7,
  status: 'ENABLED', version: 0, transport: 'WebSocket', lastSuccessAt: null, lastError: null,
};
const ok = (data: unknown) => ({ success: true, code: '0', message: '', data });

function renderPanel(platformReady = true) {
  return render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <MemoryRouter><WecomBindingPanel platformReady={platformReady} /></MemoryRouter>
    </QueryClientProvider>,
  );
}

beforeEach(() => {
  useAuthStore.getState().clear();
  useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'O', description: '' }, 'ADMIN');
  server.use(http.get('/api/agents', () => HttpResponse.json(ok([{ id: 7, name: 'Alpha' }]))));
});
afterEach(() => message.destroy());

describe('WecomBindingPanel', () => {
  it('shows the callback transport in binding details for an HTTP bot', async () => {
    server.use(http.get('/api/integrations/wecom/bindings', () => HttpResponse.json(ok([{ ...binding, transport: 'HTTP' }]))));
    renderPanel();
    await userEvent.click(await screen.findByRole('button', { name: /详\s*情/ }));
    const dialog = await screen.findByRole('dialog', { name: '绑定详情' });
    expect(within(dialog).getByText('URL 回调')).toBeInTheDocument();
  });

  it('lists group bindings and creates one through the wecom endpoint', async () => {
    const user = userEvent.setup();
    let payload: Record<string, unknown> | undefined;
    server.use(
      http.get('/api/integrations/wecom/bindings', () => HttpResponse.json(ok([binding]))),
      http.post('/api/integrations/wecom/bindings', async ({ request }) => {
        payload = await request.json() as Record<string, unknown>;
        return HttpResponse.json(ok({ ...binding, id: 2, groupId: 'wrGroup2' }));
      }),
    );
    renderPanel();
    expect(await screen.findByText('wrGroup1')).toBeInTheDocument();
    expect(screen.getByText('WebSocket')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: '新建企业微信绑定' }));
    expect(await screen.findByText('先获取群 ID')).toBeInTheDocument();
    expect(screen.getByText(/chatid（区分大小写）/)).toBeInTheDocument();
    await user.type(await screen.findByLabelText('群 ID'), 'wrGroup2');
    await user.click(screen.getByLabelText('关联数字员工'));
    await user.click(await screen.findByText('Alpha', { selector: '.ant-select-item-option-content' }));
    await user.click(screen.getByRole('button', { name: '保存' }));

    await waitFor(() => expect(payload).toMatchObject({
      groupId: 'wrGroup2', agentId: 7, status: 'ENABLED',
    }));
    expect(payload).not.toHaveProperty('appSecret');
  });

  it('disables creation until the platform bot is ready', async () => {
    server.use(http.get('/api/integrations/wecom/bindings', () => HttpResponse.json(ok([]))));
    renderPanel(false);
    expect(await screen.findByRole('button', { name: '新建企业微信绑定' })).toBeDisabled();
  });

  it('deletes a binding after confirmation', async () => {
    const user = userEvent.setup();
    let gone = false;
    server.use(
      http.get('/api/integrations/wecom/bindings', () => HttpResponse.json(ok(gone ? [] : [binding]))),
      http.delete('/api/integrations/wecom/bindings/1', () => {
        gone = true;
        return HttpResponse.json(ok(null));
      }),
    );
    renderPanel();
    const row = (await screen.findByText('wrGroup1')).closest('tr') as HTMLElement;
    await user.click(within(row).getByRole('button', { name: /删\s*除/ }));
    const popup = within(await screen.findByRole('tooltip'));
    await user.click(popup.getByRole('button', { name: '删除绑定' }));
    await waitFor(() => expect(screen.queryByText('wrGroup1')).not.toBeInTheDocument());
  });

  it('edits a binding and sends its optimistic version', async () => {
    const user = userEvent.setup();
    let payload: Record<string, unknown> | undefined;
    server.use(
      http.get('/api/integrations/wecom/bindings', () => HttpResponse.json(ok([binding]))),
      http.put('/api/integrations/wecom/bindings/1', async ({ request }) => {
        payload = await request.json() as Record<string, unknown>;
        return HttpResponse.json(ok({ ...binding, status: 'DISABLED', version: 1 }));
      }),
    );
    renderPanel();
    await user.click(await screen.findByRole('button', { name: /编\s*辑/ }));
    expect(await screen.findByLabelText('群 ID')).toHaveValue('wrGroup1');
    await user.click(screen.getByLabelText('绑定状态'));
    await user.click(await screen.findByText('停用', { selector: '.ant-select-item-option-content' }));
    await user.click(screen.getByRole('button', { name: '保存' }));

    await waitFor(() => expect(payload).toMatchObject({
      groupId: 'wrGroup1', agentId: 7, status: 'DISABLED', version: 0,
    }));
  });

  it('opens the existing binding when a create response is lost', async () => {
    const user = userEvent.setup();
    server.use(
      http.get('/api/integrations/wecom/bindings', () => HttpResponse.json(ok([binding]))),
      http.post('/api/integrations/wecom/bindings', () => HttpResponse.json({
        success: false, code: '10000', message: 'network lost',
      })),
    );
    renderPanel();
    await user.click(screen.getByRole('button', { name: '新建企业微信绑定' }));
    await user.type(await screen.findByLabelText('群 ID'), 'wrGroup1');
    await user.click(screen.getByLabelText('关联数字员工'));
    await user.click(await screen.findByText('Alpha', { selector: '.ant-select-item-option-content' }));
    await user.click(screen.getByRole('button', { name: '保存' }));

    expect(await screen.findByRole('dialog', { name: '绑定详情' })).toBeInTheDocument();
  });
});
