import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { useAuthStore } from '@/shared/auth/store';
import * as refresh from './useRuntimeRefresh';
import { RuntimeDetailPage } from './RuntimeDetailPage';

const display = vi.hoisted(() => ({ isMobile: false }));
vi.mock('@/shared/layout/DisplayModeProvider', () => ({ useDisplayMode: () => display }));

const ok = (data: unknown) => HttpResponse.json({ success: true, code: '0', message: '', data });
const instance = {
  runtimeInstanceId: '9',
  installationId: 'inst-9',
  displayName: 'Alpha',
  lifecycleState: 'READY',
  admissionState: 'OPEN',
  managerOnline: true,
  observedRelease: '1.0.0',
  desiredRelease: '1.0.0',
  observedRevision: '1',
  desiredRevision: '1',
  lastSeen: null,
};
const binding = (executorId: string, name: string) => ({
  executorId,
  agentId: '2',
  name,
  providerId: 'qoder',
  desiredState: 'ACTIVE',
  online: true,
  configVersion: '1',
  observedConfigVersion: '1',
});

function renderDetail() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={['/runtimes/9']}>
        <Routes>
          <Route path="/runtimes/:id" element={<RuntimeDetailPage />} />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

describe('RuntimeDetailPage callbacks', () => {
  beforeEach(() => {
    display.isMobile = false;
    vi.spyOn(refresh, 'useRuntimeRefresh').mockReturnValue(() => Infinity);
    useAuthStore.getState().clear();
    useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'Space', description: '' }, 'ADMIN');
    server.use(http.get('/api/runtime-instances/installation-contract', () => ok({ newManagedInstall: { enabled: false } })));
  });

  afterEach(() => {
    vi.restoreAllMocks();
    display.isMobile = false;
  });

  it.each([false, true])('confirms the danger stop action on mobile=%s and submits a STOP operation', async mobile => {
    display.isMobile = mobile;
    const posts: unknown[] = [];
    server.use(
      http.get('/api/runtime-instances/9', () => ok({
        instance, bindings: [], operations: [], nextBindingCursor: null, nextOperationCursor: null, qualification: {},
      })),
      http.post('/api/runtime-instances/9/operations', async ({ request }) => {
        posts.push(await request.json());
        return ok({ requestId: 'stop-1', operationType: 'STOP', phase: 'REQUESTED', targetRelease: null, updatedAt: null });
      }),
    );
    renderDetail();
    const user = userEvent.setup();
    await user.click(await screen.findByRole('button', { name: '停止整个实例' }));
    const popup = (await screen.findByText('确认停止整个实例及其所有运行中的任务？')).closest('.ant-popconfirm') as HTMLElement;
    expect(popup).not.toBeNull();
    expect(posts).toEqual([]);
    const buttons = popup.querySelectorAll('.ant-popconfirm-buttons button');
    await user.click(buttons[buttons.length - 1] as HTMLButtonElement);
    await waitFor(() => expect(posts).toHaveLength(1));
    expect(posts[0]).toMatchObject({ operationType: 'STOP', requestId: expect.any(String) });
  });

  it('scrolls to the binding section from the mobile dock action', async () => {
    display.isMobile = true;
    const calls: { target: Element; options: unknown }[] = [];
    const original = Object.getOwnPropertyDescriptor(Element.prototype, 'scrollIntoView');
    function scrollIntoView(this: Element, options?: unknown) {
      calls.push({ target: this, options });
    }
    Object.defineProperty(Element.prototype, 'scrollIntoView', { configurable: true, writable: true, value: scrollIntoView });
    try {
      server.use(http.get('/api/runtime-instances/9', () => ok({
        instance, bindings: [], operations: [], nextBindingCursor: null, nextOperationCursor: null, qualification: {},
      })));
      renderDetail();
      const user = userEvent.setup();
      await user.click(await screen.findByRole('button', { name: '查看绑定' }));
      expect(calls).toHaveLength(1);
      expect(calls[0].target).toBe(document.querySelector('.aw-runtime-binding-head'));
      expect(calls[0].options).toEqual({ block: 'start' });
    } finally {
      if (original) Object.defineProperty(Element.prototype, 'scrollIntoView', original);
      else Reflect.deleteProperty(Element.prototype, 'scrollIntoView');
    }
  });

  it('pages bindings forward and back through the binding cursor buttons', async () => {
    const reads: string[] = [];
    server.use(http.get('/api/runtime-instances/9', ({ request }) => {
      const afterBinding = new URL(request.url).searchParams.get('afterBinding') ?? '0';
      reads.push(afterBinding);
      const secondPage = afterBinding === 'binding-2';
      return ok({
        instance,
        bindings: secondPage ? [binding('51', 'Second worker')] : [binding('50', 'First worker')],
        nextBindingCursor: secondPage ? null : 'binding-2',
        operations: [],
        nextOperationCursor: null,
        qualification: {},
      });
    }));
    renderDetail();
    const user = userEvent.setup();
    expect(await screen.findByText('First worker')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '上一页' })).toBeDisabled();
    expect(screen.getByRole('button', { name: '下一页' })).toBeEnabled();

    await user.click(screen.getByRole('button', { name: '下一页' }));
    expect(await screen.findByText('Second worker')).toBeInTheDocument();
    expect(screen.queryByText('First worker')).not.toBeInTheDocument();
    expect(reads).toContain('binding-2');
    expect(screen.getByRole('button', { name: '上一页' })).toBeEnabled();
    expect(screen.getByRole('button', { name: '下一页' })).toBeDisabled();

    await user.click(screen.getByRole('button', { name: '上一页' }));
    expect(await screen.findByText('First worker')).toBeInTheDocument();
    expect(screen.queryByText('Second worker')).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: '上一页' })).toBeDisabled();
  });

  it('pages operation history in the drawer through the operation cursor buttons', async () => {
    const operationReads: string[] = [];
    const operationsFor = (cursor: string) => cursor === 'op-2'
      ? [{ requestId: 'op-2', operationType: 'STOP', phase: 'COMMITTED', targetRelease: 'release-2', updatedAt: null }]
      : [{ requestId: 'op-1', operationType: 'UPGRADE', phase: 'COMMITTED', targetRelease: 'release-1', updatedAt: null }];
    server.use(http.get('/api/runtime-instances/9', ({ request }) => {
      const afterOperation = new URL(request.url).searchParams.get('afterOperation') ?? '0';
      operationReads.push(afterOperation);
      return ok({
        instance,
        bindings: [],
        operations: operationsFor(afterOperation),
        nextBindingCursor: null,
        nextOperationCursor: afterOperation === 'op-2' ? null : 'op-2',
        qualification: {},
      });
    }));
    renderDetail();
    const user = userEvent.setup();
    await user.click(await screen.findByRole('button', { name: '更多' }));
    await user.click(await screen.findByRole('menuitem', { name: '操作记录' }));
    const drawer = await screen.findByRole('dialog', { name: '操作记录' });
    expect(await within(drawer).findByText('release-1')).toBeInTheDocument();
    expect(within(drawer).getByRole('button', { name: '上一页' })).toBeDisabled();
    expect(within(drawer).getByRole('button', { name: '下一页' })).toBeEnabled();

    await user.click(within(drawer).getByRole('button', { name: '下一页' }));
    expect(await within(drawer).findByText('release-2')).toBeInTheDocument();
    expect(within(drawer).queryByText('release-1')).not.toBeInTheDocument();
    expect(operationReads).toContain('op-2');
    expect(within(drawer).getByRole('button', { name: '上一页' })).toBeEnabled();
    expect(within(drawer).getByRole('button', { name: '下一页' })).toBeDisabled();

    await user.click(within(drawer).getByRole('button', { name: '上一页' }));
    expect(await within(drawer).findByText('release-1')).toBeInTheDocument();
    expect(within(drawer).queryByText('release-2')).not.toBeInTheDocument();
  });
});
