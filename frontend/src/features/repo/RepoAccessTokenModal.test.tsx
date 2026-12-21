import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { RepoAccessTokenModal } from './RepoAccessTokenModal';
import type { Repo } from './api';
import { useAuthStore } from '@/shared/auth/store';
import { i18n } from '@/shared/i18n';

const repo: Repo = {
  id: 1,
  name: 'sample-repo',
  url: 'https://github.com/example/sample-repo.git',
  defaultBranch: 'main',
  description: '',
  scanStatus: 'DONE',
  version: 1,
  gmtCreate: '2026-07-01T00:00:00',
  hasAccessToken: true,
  accessTokenUpdatedAt: '2026-06-01T00:00:00',
};

function renderModal(onClose = vi.fn()) {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter>
        <RepoAccessTokenModal repo={repo} onClose={onClose} />
      </MemoryRouter>
    </QueryClientProvider>,
  );
  return onClose;
}

beforeEach(async () => {
  await i18n.changeLanguage('zh-CN');
  useAuthStore.setState({ accessLevel: 'READ_WRITE' });
});

describe('RepoAccessTokenModal', () => {
  it('cancels replacing an existing token and discards the replacement draft', async () => {
    const user = userEvent.setup();
    let putRequests = 0;
    server.use(http.put('/api/repos/1', () => {
      putRequests += 1;
      return HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: repo });
    }));
    const onClose = renderModal();

    const dialog = await screen.findByRole('dialog', { name: '管理访问令牌' });
    expect(within(dialog).getByText('已配置')).toBeInTheDocument();
    expect(within(dialog).queryByLabelText('访问令牌（可选）')).not.toBeInTheDocument();

    await user.click(within(dialog).getByRole('button', { name: /更换令牌/ }));
    const input = await within(dialog).findByLabelText('访问令牌（可选）');
    expect(input).toHaveAttribute('placeholder', '输入新的访问令牌');
    await user.type(input, 'synthetic-draft-token');
    expect(input).toHaveValue('synthetic-draft-token');

    await user.click(within(dialog).getByRole('button', { name: /取消更换/ }));
    await waitFor(() => expect(within(dialog).queryByLabelText('访问令牌（可选）')).not.toBeInTheDocument());
    expect(within(dialog).getByText('已配置')).toBeInTheDocument();
    expect(within(dialog).getByRole('button', { name: /更换令牌/ })).toBeInTheDocument();

    await user.click(within(dialog).getByRole('button', { name: /更换令牌/ }));
    expect(await within(dialog).findByLabelText('访问令牌（可选）')).toHaveValue('');

    await user.click(within(dialog).getByRole('button', { name: /取消更换/ }));
    await waitFor(() => expect(within(dialog).queryByLabelText('访问令牌（可选）')).not.toBeInTheDocument());
    await user.click(within(dialog).getByRole('button', { name: /^保\s*存$/ }));

    await waitFor(() => expect(onClose).toHaveBeenCalledTimes(1));
    expect(putRequests).toBe(0);
  });
});
