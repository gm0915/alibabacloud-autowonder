import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { useAuthStore } from '@/shared/auth/store';
import { ProjectBackupsPage } from './ProjectBackupsPage';

vi.mock('@/shared/layout/DisplayModeProvider', () => ({ useDisplayMode: () => ({ isMobile: true }) }));

const ok = (data: unknown) => HttpResponse.json({ success: true, code: '0', data });
const backup = {
  id: 'backup-1',
  status: 'SUCCEEDED',
  createdAt: '2026-09-10 12:00:00',
  ossRef: 'bucket/project-backups/1/backup-1.zip',
  sizeBytes: 1024,
};
const EMPTY_TEXT = '暂无备份记录，点击右上角「立即备份到云端」创建第一份归档';

function renderPage() {
  return render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } })}>
      <MemoryRouter initialEntries={['/settings/backups']}>
        <ProjectBackupsPage />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

describe('ProjectBackupsPage mobile', () => {
  beforeEach(() => {
    useAuthStore.getState().clear();
    useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'project', description: '' }, 'ADMIN');
  });

  it('refetches the backup history from the mobile refresh button', async () => {
    let calls = 0;
    server.use(http.get('/api/workspaces/current/backups', () => {
      calls += 1;
      return ok(calls === 1 ? [] : [backup]);
    }));
    const user = userEvent.setup();
    renderPage();

    expect(await screen.findByText(EMPTY_TEXT)).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: '刷新' }));

    expect(await screen.findByText(backup.ossRef)).toBeInTheDocument();
    expect(calls).toBeGreaterThanOrEqual(2);
  });

  it('cancels and confirms backup creation through the mobile modal buttons', async () => {
    let posts = 0;
    let created = false;
    server.use(
      http.get('/api/workspaces/current/backups', () => ok(created ? [backup] : [])),
      http.post('/api/workspaces/current/backups', () => {
        posts += 1;
        created = true;
        return ok(backup);
      }),
    );
    const user = userEvent.setup();
    renderPage();
    await screen.findByText(EMPTY_TEXT);

    await user.click(screen.getByRole('button', { name: '立即备份到云端' }));
    let dialog = await screen.findByRole('dialog', { name: '创建项目备份' });
    await user.click(within(dialog).getByRole('button', { name: /取\s*消/ }));
    await waitFor(() => expect(screen.queryByRole('dialog', { name: '创建项目备份' })).not.toBeInTheDocument());
    expect(posts).toBe(0);

    await user.click(screen.getByRole('button', { name: '立即备份到云端' }));
    dialog = await screen.findByRole('dialog', { name: '创建项目备份' });
    await user.click(within(dialog).getByRole('button', { name: '立即备份到云端' }));
    await waitFor(() => expect(posts).toBe(1));
    await waitFor(() => expect(screen.queryByRole('dialog', { name: '创建项目备份' })).not.toBeInTheDocument());
    expect(await screen.findByText(backup.ossRef)).toBeInTheDocument();
  });
});
