import { describe, it, expect } from 'vitest';
import { act, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Routes, Route } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { useAuthStore } from '@/shared/auth/store';
import { ReposHubPage } from './ReposHubPage';
import { RepoDetailPage } from './RepoDetailPage';
import { i18n } from '@/shared/i18n';

const repo = { id: 1, name: 'sample', url: 'https://github.com/example/sample.git', defaultBranch: 'main', description: '', hasAccessToken: true, accessTokenUpdatedAt: '2026-11-19T03:00:00Z' };
const response = (data: unknown) => HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data });

function setup(detail = false, overrides: Record<string, unknown> = {}) {
  useAuthStore.setState({ accessLevel: 'READ_WRITE' });
  let currentRepo = { ...repo, ...overrides };
  let payload: Record<string, unknown> | undefined;
  const requests: { method: string; body: Record<string, unknown> }[] = [];
  server.use(
    http.get('/api/repos', () => response({ list: [currentRepo], total: 1, pageNum: 1, pageSize: 20 })),
    http.get('/api/repos/1', () => response(currentRepo)),
    http.get('/api/repos/1/conclusion', () => response(null)),
    http.get('/api/repos/relations', () => response([])),
    http.post('/api/repos', async ({ request }) => {
      payload = await request.json() as Record<string, unknown>;
      requests.push({ method: 'POST', body: payload });
      return response(currentRepo);
    }),
    http.put('/api/repos/1', async ({ request }) => {
      payload = await request.json() as Record<string, unknown>;
      requests.push({ method: 'PUT', body: payload });
      currentRepo = { ...currentRepo, hasAccessToken: payload.accessToken === null ? false
        : typeof payload.accessToken === 'string' ? true : currentRepo.hasAccessToken };
      return response(currentRepo);
    }),
  );
  render(<QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
    <MemoryRouter initialEntries={[detail ? '/repos/1' : '/repos']}>
      <Routes><Route path="/repos" element={<ReposHubPage />} /><Route path="/repos/:id" element={<RepoDetailPage />} /></Routes>
    </MemoryRouter>
  </QueryClientProvider>);
  return Object.assign(() => payload, { requests });
}

describe('repository cloud access token', () => {
  it('configures an already-added repository from the list with a token-only PUT and no repository creation', async () => {
    const user = userEvent.setup();
    const sent = setup(false, { hasAccessToken: false, accessTokenUpdatedAt: null });
    await user.click(await screen.findByRole('button', { name: '配置访问令牌' }));
    const dialog = screen.getByRole('dialog', { name: '配置访问令牌' });
    expect(within(dialog).getByText(repo.name)).toBeInTheDocument();
    const token = within(dialog).getByLabelText('访问令牌（可选）');
    expect(token).toHaveAttribute('type', 'password');
    expect(token).toHaveValue('');
    await user.type(token, 'synthetic-existing-token');
    await user.click(within(dialog).getByRole('button', { name: /^保\s*存$/ }));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    expect(sent.requests).toEqual([{ method: 'PUT', body: { accessToken: 'synthetic-existing-token' } }]);
    await user.click(await screen.findByRole('button', { name: '管理访问令牌' }));
    expect(within(screen.getByRole('dialog')).queryByRole('textbox')).not.toBeInTheDocument();
    expect(screen.queryByDisplayValue('synthetic-existing-token')).not.toBeInTheDocument();
  });

  it.each(['keep', 'replace', 'clear', 'undo'] as const)('applies explicit %s intent in the shared token-only modal', async mode => {
    const user = userEvent.setup(); const sent = setup();
    await user.click(await screen.findByRole('button', { name: '管理访问令牌' }));
    const dialog = screen.getByRole('dialog', { name: '管理访问令牌' });
    if (mode === 'replace') {
      await user.click(within(dialog).getByRole('button', { name: '更换令牌' }));
      const input = within(dialog).getByLabelText('访问令牌（可选）');
      expect(input).toHaveValue('');
      await user.type(input, 'synthetic-replacement');
    } else if (mode === 'clear' || mode === 'undo') {
      await user.click(within(dialog).getByRole('button', { name: '清除令牌' }));
      expect(within(dialog).getByText('保存后清除')).toBeInTheDocument();
      if (mode === 'undo') await user.click(within(dialog).getByRole('button', { name: '撤销' }));
    }
    await user.click(within(dialog).getByRole('button', { name: /^保\s*存$/ }));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    expect(sent.requests).toEqual(mode === 'replace' ? [{ method: 'PUT', body: { accessToken: 'synthetic-replacement' } }]
      : mode === 'clear' ? [{ method: 'PUT', body: { accessToken: null } }] : []);
  });

  it.each(['cancel', 'close'] as const)('discards a token draft when the modal is dismissed by %s', async dismissal => {
    const user = userEvent.setup(); const sent = setup(false, { hasAccessToken: false });
    await user.click(await screen.findByRole('button', { name: '配置访问令牌' }));
    await user.type(screen.getByLabelText('访问令牌（可选）'), 'synthetic-discarded');
    if (dismissal === 'cancel') await user.click(screen.getByRole('button', { name: /^取\s*消$/ }));
    else await user.click(screen.getByRole('button', { name: 'Close' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    await user.click(screen.getByRole('button', { name: '配置访问令牌' }));
    expect(screen.getByLabelText('访问令牌（可选）')).toHaveValue('');
    await user.click(screen.getByRole('button', { name: /^保\s*存$/ }));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    expect(sent.requests).toEqual([]);
  });

  it('clears a failed draft without displaying a backend diagnostic that echoes the token', async () => {
    const user = userEvent.setup(); setup(false, { hasAccessToken: false });
    server.use(http.put('/api/repos/1', () => HttpResponse.json({ success: false, code: '10001',
      message: 'failed request contained synthetic-secret-must-not-echo', traceId: null, data: null })));
    await user.click(await screen.findByRole('button', { name: '配置访问令牌' }));
    await user.type(screen.getByLabelText('访问令牌（可选）'), 'synthetic-secret-must-not-echo');
    await user.click(screen.getByRole('button', { name: /^保\s*存$/ }));
    expect(await screen.findByText('保存失败')).toBeInTheDocument();
    expect(screen.getByLabelText('访问令牌（可选）')).toHaveValue('');
    expect(document.body.textContent).not.toContain('synthetic-secret-must-not-echo');
  });

  it.each([
    ['git@github.com:example/sample.git', 'synthetic-token', 'SSH 地址无法使用令牌'],
    [repo.url, ' synthetic-token ', '令牌不得包含首尾空白'],
  ])('rejects unsafe token configuration for %s before sending', async (url, token, error) => {
    const user = userEvent.setup(); const sent = setup(false, { hasAccessToken: false, url });
    await user.click(await screen.findByRole('button', { name: '配置访问令牌' }));
    await user.type(screen.getByLabelText('访问令牌（可选）'), token);
    await user.click(screen.getByRole('button', { name: /^保\s*存$/ }));
    expect(await screen.findByText(new RegExp(error))).toBeInTheDocument();
    expect(sent.requests).toEqual([]);
  });

  it('checks write permission again when saving an open modal', async () => {
    const user = userEvent.setup(); const sent = setup(false, { hasAccessToken: false });
    await user.click(await screen.findByRole('button', { name: '配置访问令牌' }));
    await user.type(screen.getByLabelText('访问令牌（可选）'), 'synthetic-no-permission');
    act(() => useAuthStore.setState({ accessLevel: 'READ_ONLY' }));
    await user.click(screen.getByRole('button', { name: /^保\s*存$/ }));
    expect(sent.requests).toEqual([]);
    expect(screen.getByRole('dialog')).toBeInTheDocument();
  });

  it('updates the open modal language while preserving the password draft', async () => {
    const user = userEvent.setup(); setup(false, { hasAccessToken: false });
    await user.click(await screen.findByRole('button', { name: '配置访问令牌' }));
    await user.type(screen.getByLabelText('访问令牌（可选）'), 'synthetic-locale-draft');
    try {
      await act(async () => { await i18n.changeLanguage('en-US'); });
      const dialog = screen.getByRole('dialog', { name: 'Configure access token' });
      expect(within(dialog).getByLabelText('Access token (optional)')).toHaveValue('synthetic-locale-draft');
      expect(within(dialog).getByRole('button', { name: 'Save' })).toBeInTheDocument();
      expect(within(dialog).getByText(repo.name)).toBeInTheDocument();
    } finally {
      await act(async () => { await i18n.changeLanguage('zh-CN'); });
    }
    expect(screen.getByRole('dialog', { name: '配置访问令牌' })).toBeInTheDocument();
  });

  it('sends a newly entered token without masking the request', async () => {
    const user = userEvent.setup(); const sent = setup();
    await user.click(await screen.findByRole('button', { name: /新建仓库/ }));
    await user.type(screen.getByLabelText('仓库名称'), 'sample');
    await user.type(screen.getByLabelText('仓库地址'), repo.url);
    const token = screen.getByLabelText(/访问令牌/);
    expect(token).toHaveAttribute('type', 'password');
    await user.type(token, 'synthetic-token');
    await user.click(screen.getByRole('button', { name: /^创\s*建$/ }));
    await waitFor(() => expect(sent()?.accessToken).toBe('synthetic-token'));
  });

  it('refuses token authentication with an SSH URL before sending', async () => {
    const user = userEvent.setup(); const sent = setup();
    await user.click(await screen.findByRole('button', { name: /新建仓库/ }));
    await user.type(screen.getByLabelText('仓库名称'), 'sample');
    await user.type(screen.getByLabelText('仓库地址'), 'git@github.com:example/sample.git');
    await user.type(screen.getByLabelText(/访问令牌/), 'synthetic-token');
    await user.click(screen.getByRole('button', { name: /^创\s*建$/ }));
    expect(await screen.findByText(/SSH 地址无法使用令牌/)).toBeInTheDocument();
    expect(sent()).toBeUndefined();
  });

  it('omits an empty token and clears the secret when the hub create draft is canceled', async () => {
    const user = userEvent.setup(); const sent = setup();
    await user.click(await screen.findByRole('button', { name: /新建仓库/ }));
    await user.type(screen.getByLabelText(/访问令牌/), 'canceled-token');
    await user.click(screen.getByRole('button', { name: /^取\s*消$/ }));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    await user.click(screen.getByRole('button', { name: /新建仓库/ }));
    expect(screen.getByLabelText(/访问令牌/)).toHaveValue('');
    await user.type(screen.getByLabelText('仓库名称'), 'sample');
    await user.type(screen.getByLabelText('仓库地址'), 'git@github.com:example/sample.git');
    await user.click(screen.getByRole('button', { name: /^创\s*建$/ }));
    await waitFor(() => expect(sent()).toBeDefined());
    expect(sent()).not.toHaveProperty('accessToken');
  });

  it('rejects token whitespace instead of silently trimming credentials', async () => {
    const user = userEvent.setup(); const sent = setup();
    await user.click(await screen.findByRole('button', { name: /新建仓库/ }));
    await user.type(screen.getByLabelText('仓库名称'), 'sample');
    await user.type(screen.getByLabelText('仓库地址'), repo.url);
    await user.type(screen.getByLabelText(/访问令牌/), ' synthetic-token ');
    await user.click(screen.getByRole('button', { name: /^创\s*建$/ }));
    expect(await screen.findByText(/令牌不得包含首尾空白/)).toBeInTheDocument();
    expect(sent()).toBeUndefined();
  });

  it('shows only token metadata in the upstream repo meta layout', async () => {
    setup(true, { accessToken: 'must-not-be-displayed' });
    const label = await screen.findByText('云端访问令牌');
    expect(label.closest('.aw-repo-meta-item')).not.toBeNull();
    expect(screen.getByText(/更新于/)).toBeInTheDocument();
    expect(screen.queryByDisplayValue(/token|must-not-be-displayed/)).not.toBeInTheDocument();
    expect(screen.queryByText('must-not-be-displayed')).not.toBeInTheDocument();
  });

  it.each(['keep', 'clear'] as const)('requires HTTPS unless the existing token is explicitly cleared (%s)', async (mode) => {
    const user = userEvent.setup(); const sent = setup(true);
    await user.click(await screen.findByRole('button', { name: /编辑/ }));
    await user.clear(screen.getByLabelText('URL'));
    await user.type(screen.getByLabelText('URL'), 'git@github.com:example/sample.git');
    if (mode === 'clear') await user.click(screen.getByRole('button', { name: /清除令牌/ }));
    await user.click(screen.getByRole('button', { name: /保存/ }));
    if (mode === 'keep') {
      expect(await screen.findByText(/SSH 地址无法使用令牌/)).toBeInTheDocument();
      expect(sent()).toBeUndefined();
    } else {
      await waitFor(() => expect(sent()?.accessToken).toBeNull());
    }
  });

  it.each(['keep', 'replace', 'clear', 'undo'] as const)('preserves explicit %s edit intent', async (mode) => {
    const user = userEvent.setup(); const sent = setup(true);
    expect(await screen.findByText('已配置')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /编辑/ }));
    expect(screen.queryByPlaceholderText('Git PAT / Access Token')).not.toBeInTheDocument();
    if (mode === 'replace') {
      await user.click(screen.getByRole('button', { name: /更换令牌/ }));
      const token = await screen.findByPlaceholderText('输入新的访问令牌');
      expect(token).toHaveValue('');
      await user.type(token, 'replacement-token');
    } else if (mode === 'clear' || mode === 'undo') {
      await user.click(screen.getByRole('button', { name: /清除令牌/ }));
      expect(await screen.findByText('保存后清除')).toBeInTheDocument();
      if (mode === 'undo') await user.click(screen.getByRole('button', { name: /撤销/ }));
    }
    await user.click(screen.getByRole('button', { name: /保存/ }));
    await waitFor(() => expect(sent()).toBeDefined());
    if (mode === 'replace') expect(sent()?.accessToken).toBe('replacement-token');
    else if (mode === 'clear') expect(sent()?.accessToken).toBeNull();
    else expect(sent()).not.toHaveProperty('accessToken');
  });
});
