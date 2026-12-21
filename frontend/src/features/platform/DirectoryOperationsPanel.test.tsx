import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { i18n } from '@/shared/i18n';
import { DirectoryOperationsPanel } from './DirectoryOperationsPanel';
const root = '/api/platform/directory/sources/9';
const ok = (data: unknown) =>
  HttpResponse.json({ success: true, code: '0', message: '', data });
beforeEach(async () => {
  await i18n.changeLanguage('zh-CN');
});
describe('directory operations', () => {
  it('shows actual counts and source conflicts and approves the server pending-review status', async () => {
    const approved = vi.fn();
    let retryBody: unknown = null;
    const changed = vi.fn();
    server.use(
      http.get(`${root}/configuration`, () =>
        ok({
          sourceId: 9,
          version: 3,
          config: {},
          mappings: [],
          credentialConfigured: true,
          checkedVersion: 3,
          schedule: { consecutive_failures: 1 },
        }),
      ),
      http.get(`${root}/events`, () =>
        ok({
          items: [
            {
              id: 5,
              event_id: 'event-digest',
              event_type: 'CONTACT_CHANGED',
              status: 'DLQ',
              attempts: 3,
            },
          ],
        }),
      ),
      http.post(`${root}/events/5/retry`, async ({ request }) => {
        retryBody = await request.json();
        return ok({});
      }),
      http.get(`${root}/runs`, () =>
        ok({
          items: [
            {
              id: 11,
              sourceId: 9,
              status: 'SUCCEEDED',
              mode: 'FULL',
              statsJson: '{"users":3,"inactive":0}',
            },
          ],
        }),
      ),
      http.get(`${root}/proposals`, () =>
        ok({
          items: [{ id: 2, sourceId: 9, version: 1, status: 'PENDING_REVIEW' }],
        }),
      ),
      http.get(`${root}/audit`, () => ok({ items: [] })),
      http.get(`${root}/conflicts`, () =>
        ok({
          items: [
            {
              source_id: 9,
              user_id: 42,
              target: 'nickname',
              category: 'MANUAL_OWNERSHIP',
              status: 'OPEN',
            },
          ],
        }),
      ),
      http.post(`${root}/proposals/2/approve`, () => {
        approved();
        return ok({});
      }),
    );
    render(
      <QueryClientProvider
        client={
          new QueryClient({ defaultOptions: { queries: { retry: false } } })
        }
      >
        <DirectoryOperationsPanel sourceId={9} onChanged={changed} />
      </QueryClientProvider>,
    );
    await userEvent.click(screen.getByText('最近同步运行'));
    const approve = await screen.findByRole('button', { name: '批准并发布' });
    expect(approve).toBeEnabled();
    expect(await screen.findByText('已存在人工维护值')).toBeInTheDocument();
    expect(screen.getByText('42')).toBeInTheDocument();
    await userEvent.click(approve);
    await userEvent.click(
      within(await screen.findByRole('tooltip')).getByRole('button', {
        name: '批准并发布',
      }),
    );
    await waitFor(() => expect(approved).toHaveBeenCalledOnce());
    await waitFor(() => expect(changed).toHaveBeenCalledOnce());
    await userEvent.click(
      screen.getByRole('button', { name: '重试当前凭据版本的事件' }),
    );
    await waitFor(() => expect(retryBody).toEqual({ expectedVersion: 3 }));
  });

  it('runs preview and sync, refreshes, rejects a pending proposal and filters audit rows', async () => {
    const bodies: Array<{ preview: boolean }> = [];
    let rejected = false;
    let runsReads = 0;
    const changed = vi.fn();
    server.use(
      http.get(`${root}/configuration`, () =>
        ok({
          sourceId: 9,
          version: 3,
          config: {},
          mappings: [],
          credentialConfigured: true,
          checkedVersion: 3,
          schedule: { consecutive_failures: 0 },
        }),
      ),
      http.get(`${root}/runs`, () => {
        runsReads += 1;
        return ok({ items: [] });
      }),
      http.get(`${root}/proposals`, () =>
        ok({
          items: [
            { id: 2, sourceId: 9, version: 1, status: 'PENDING_REVIEW' },
          ],
        }),
      ),
      http.get(`${root}/audit`, () =>
        ok({
          items: [
            {
              id: 1,
              source_id: 9,
              user_id: 42,
              run_id: 11,
              config_version: 1,
              event_type: 'CONTACT_CHANGED',
              target: 'nickname',
              old_value: 'old-nickname',
              new_value: 'new-nickname',
              category: 'MANUAL_OWNERSHIP',
              created_at: '2026-12-09T00:00:00Z',
            },
          ],
        }),
      ),
      http.get(`${root}/conflicts`, () => ok({ items: [] })),
      http.get(`${root}/events`, () => ok({ items: [] })),
      http.post(`${root}/runs`, async ({ request }) => {
        bodies.push((await request.json()) as { preview: boolean });
        return ok({ id: 1 });
      }),
      http.post(`${root}/proposals/2/reject`, () => {
        rejected = true;
        return ok({});
      }),
    );
    render(
      <QueryClientProvider
        client={
          new QueryClient({ defaultOptions: { queries: { retry: false } } })
        }
      >
        <DirectoryOperationsPanel sourceId={9} onChanged={changed} />
      </QueryClientProvider>,
    );
    await userEvent.click(screen.getByText('最近同步运行'));
    expect(await screen.findByText('昵称')).toBeInTheDocument();
    expect(screen.getByText('old-nickname')).toBeInTheDocument();
    expect(screen.getByText('new-nickname')).toBeInTheDocument();

    const preview = screen.getByRole('button', { name: '检查同步差异' });
    await userEvent.click(preview);
    await waitFor(() => expect(bodies).toEqual([{ preview: true }]));
    await waitFor(() => expect(preview).not.toHaveClass('ant-btn-loading'));
    await waitFor(() => expect(changed).toHaveBeenCalledTimes(1));

    await userEvent.click(screen.getByRole('button', { name: '运行同步' }));
    await waitFor(() =>
      expect(bodies).toEqual([{ preview: true }, { preview: false }]),
    );
    await waitFor(() => expect(changed).toHaveBeenCalledTimes(2));
    await waitFor(() =>
      expect(screen.getByRole('button', { name: /拒\s*绝/ })).toBeEnabled(),
    );

    const readsBefore = runsReads;
    await userEvent.click(
      screen.getByRole('button', { name: '刷新运行结果' }),
    );
    await waitFor(() => expect(runsReads).toBeGreaterThan(readsBefore));

    await userEvent.click(screen.getByRole('button', { name: /拒\s*绝/ }));
    await waitFor(() => expect(rejected).toBe(true));
    await waitFor(() => expect(changed).toHaveBeenCalledTimes(3));

    const auditInput = screen.getByLabelText('按当前审计的用户ID筛选');
    await userEvent.type(auditInput, '99');
    await waitFor(() =>
      expect(screen.queryByText('old-nickname')).not.toBeInTheDocument(),
    );
    await userEvent.clear(auditInput);
    await userEvent.type(auditInput, '42');
    expect(await screen.findByText('old-nickname')).toBeInTheDocument();
  });
});
