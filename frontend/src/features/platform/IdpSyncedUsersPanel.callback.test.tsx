import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { i18n } from '@/shared/i18n';
import { IdpSyncedUsersPanel } from './IdpSyncedUsersPanel';
import * as userAdminApi from './userAdminApi';

vi.mock('./DirectoryOperationsPanel', () => ({
  DirectoryOperationsPanel: ({ sourceId, onChanged }: { sourceId: number; onChanged: () => void }) => (
    <button type="button" onClick={onChanged}>
      notify directory changed {sourceId}
    </button>
  ),
}));

function renderPanel() {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  });
  return render(
    <QueryClientProvider client={queryClient}>
      <IdpSyncedUsersPanel />
    </QueryClientProvider>,
  );
}

describe('IdpSyncedUsersPanel onChanged wiring', () => {
  beforeEach(async () => {
    document.body.innerHTML = '';
    vi.restoreAllMocks();
    await i18n.changeLanguage('zh-CN');
  });

  afterEach(async () => {
    await i18n.changeLanguage('zh-CN');
  });

  it('refetches the directory snapshot when the operations child reports a change', async () => {
    const sources = vi.spyOn(userAdminApi, 'fetchDirectorySources')
      .mockResolvedValue([{ id: 1, name: '集团 AD' }]);
    const fetchSnapshot = vi.spyOn(userAdminApi, 'fetchDirectorySnapshot')
      .mockResolvedValue({
        sourceId: 1,
        sourceName: '集团 AD',
        lastSuccessfulSyncAt: null,
        organizations: [
          { id: 'd1', name: '研发中心', kind: 'DEPARTMENT', parentId: null },
        ],
        records: [
          { sourceMemberId: 'm-1', displayName: '张三', departmentIds: ['d1'], groupIds: [] },
        ],
      });
    renderPanel();

    const changed = await screen.findByRole('button', { name: 'notify directory changed 1' });
    expect(sources).toHaveBeenCalledTimes(1);
    await waitFor(() => expect(fetchSnapshot).toHaveBeenCalledTimes(1));

    await userEvent.click(changed);

    await waitFor(() => expect(fetchSnapshot).toHaveBeenCalledTimes(2));
    expect(fetchSnapshot).toHaveBeenLastCalledWith(1);
  });
});
