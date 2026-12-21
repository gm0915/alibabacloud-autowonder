import { describe, it, expect, vi } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { ReposHubPage } from './ReposHubPage';
import { RepoListPage } from './RepoListPage';
import { useAuthStore } from '@/shared/auth/store';
import { DisplayModeProvider } from '@/shared/layout/DisplayModeProvider';
import { formatDateTime } from '@/shared/i18n/format';
import { message } from 'antd';

const repoPage = (list: unknown[], total = list.length, pageNum = 1, pageSize = 20) => HttpResponse.json({
  success: true, code: '0', message: '', traceId: null, data: { list, total, pageNum, pageSize },
});

function renderPage(accessLevel: 'READ_ONLY' | 'READ_WRITE' = 'READ_WRITE') {
  window.localStorage.clear();
  useAuthStore.setState({ accessLevel });
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter><ReposHubPage /></MemoryRouter>
    </QueryClientProvider>,
  );
}

function clearDisplayModePreference() {
  for (let index = window.localStorage.length - 1; index >= 0; index -= 1) {
    const key = window.localStorage.key(index);
    if (key?.startsWith('autowonder.ui.layout.')) window.localStorage.removeItem(key);
  }
}

function renderMobileRepoList() {
  useAuthStore.setState({ accessLevel: 'READ_WRITE' });
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={queryClient}>
      <DisplayModeProvider>
        <MemoryRouter initialEntries={['/repos']}>
          <Routes>
            <Route path="/repos" element={<RepoListPage />} />
            <Route path="/repos/:id" element={<div>repo detail route</div>} />
          </Routes>
        </MemoryRouter>
      </DisplayModeProvider>
    </QueryClientProvider>,
  );
}

function mockMobileUserAgent() {
  clearDisplayModePreference();
  return vi.spyOn(navigator, 'userAgent', 'get')
    .mockReturnValue('Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) Mobile');
}

describe('RepoListPage', () => {
  it('renders repo table rows with links to detail', async () => {
    server.use(
      http.get('/api/repos', () => repoPage([
        { id: 1, name: 'auto-wonder', url: 'https://github.com/auto-wonder', defaultBranch: 'main', description: '主仓库', scanStatus: 'DONE', version: 1, gmtCreate: '2026-07-01' },
      ])),
    );
    renderPage();
    const nameLink = await screen.findByRole('link', { name: 'auto-wonder' });
    expect(nameLink).toHaveAttribute('href', '/repos/1');
    expect(screen.getByRole('button', { name: '配置访问令牌' })).toBeInTheDocument();
  });

  it('requests each page from the server and shows the server total', async () => {
    const user = userEvent.setup();
    const requests: URLSearchParams[] = [];
    server.use(
      http.get('/api/repos', ({ request }) => {
        const params = new URL(request.url).searchParams;
        requests.push(params);
        const page = Number(params.get('page'));
        return repoPage([{ id: page, name: `repo-page-${page}`, url: 'https://example.com/r.git', gmtCreate: '2026-07-01' }], 45, page, 20);
      }),
    );

    renderPage();
    expect(await screen.findByRole('link', { name: 'repo-page-1' })).toBeInTheDocument();
    expect(requests.at(-1)?.get('page')).toBe('1');
    expect(requests.at(-1)?.get('size')).toBe('20');
    expect(screen.getByText('共 45 条')).toBeInTheDocument();

    await user.click(screen.getByTitle('2'));
    expect(await screen.findByRole('link', { name: 'repo-page-2' })).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'repo-page-1' })).not.toBeInTheDocument();
    expect(requests.at(-1)?.get('page')).toBe('2');
    expect(requests.at(-1)?.get('size')).toBe('20');
  });

  it('requests the first page again when the page size changes', async () => {
    const user = userEvent.setup();
    const requests: URLSearchParams[] = [];
    server.use(
      http.get('/api/repos', ({ request }) => {
        const params = new URL(request.url).searchParams;
        requests.push(params);
        const page = Number(params.get('page'));
        return repoPage([{ id: page, name: `repo-page-${page}`, url: 'https://example.com/r.git', gmtCreate: '2026-07-01' }], 45, page, 20);
      }),
    );

    renderPage();
    expect(await screen.findByRole('link', { name: 'repo-page-1' })).toBeInTheDocument();

    await user.click(screen.getByTitle('2'));
    await waitFor(() => expect(requests.at(-1)?.get('page')).toBe('2'));
    await userEvent.click(document.querySelector('.ant-pagination-options .ant-select-selector') as HTMLElement);
    await user.click(await screen.findByText(/^\s*50\s*(\/ page|条\/页)\s*$/));

    await waitFor(() => expect(requests.at(-1)?.get('size')).toBe('50'));
    expect(requests.at(-1)?.get('page')).toBe('1');
  });

  it('keeps the direct token action guarded for read-only members', async () => {
    let writes = 0;
    server.use(
      http.get('/api/repos', () => repoPage([{ id: 1, name: 'readonly-repo',
        url: 'https://example.test/readonly.git', hasAccessToken: true }])),
      http.put('/api/repos/1', () => { writes += 1; return HttpResponse.json({ success: true, data: null }); }),
    );
    renderPage('READ_ONLY');
    await userEvent.click(await screen.findByRole('button', { name: '管理访问令牌' }));
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    expect(writes).toBe(0);
  });

  it('creates repo from add repo modal', async () => {
    const user = userEvent.setup();
    let createdPayload: Record<string, unknown> | null = null;
    const sshRepoUrl = 'git@gitlab.example.com:community/auto-wonder.git';
    server.use(
      http.get('/api/repos', () => {
        return repoPage([]);
      }),
      http.post('/api/repos', async ({ request }) => {
        createdPayload = await request.json() as Record<string, unknown>;
        return HttpResponse.json({
          success: true, code: '0', message: '', traceId: null,
          data: {
            id: 2,
            name: 'new-repo',
            url: sshRepoUrl,
            defaultBranch: 'main',
            description: '新仓库',
            scanStatus: 'UNSCANNED',
            version: 0,
            gmtCreate: '2026-07-11',
          },
        });
      }),
    );

    renderPage();

    await user.click(screen.getByRole('button', { name: /新建仓库/ }));
    await user.type(screen.getByLabelText('仓库名称'), 'new-repo');
    await user.type(screen.getByLabelText('仓库地址'), sshRepoUrl);
    await user.type(screen.getByLabelText('默认分支'), 'main');
    await user.click(screen.getByRole('button', { name: '创 建' }));

    await waitFor(() => expect(createdPayload).toEqual({
      name: 'new-repo',
      url: sshRepoUrl,
      defaultBranch: 'main',
    }));
  });

  it('omits credential guidance and auth inputs from add repo modal', async () => {
    const user = userEvent.setup();
    server.use(
      http.get('/api/repos', () => repoPage([])),
    );

    renderPage();

    await user.click(screen.getByRole('button', { name: /新建仓库/ }));
    expect(screen.queryByText(/推荐使用仓库级 SSH Deploy Key/)).not.toBeInTheDocument();
    expect(screen.queryByText(/Write access/)).not.toBeInTheDocument();
    expect(screen.queryByLabelText('认证方式')).not.toBeInTheDocument();
    expect(screen.queryByLabelText('SSH Private Key')).not.toBeInTheDocument();
    expect(screen.queryByLabelText('HTTPS Token')).not.toBeInTheDocument();
    expect(screen.queryByRole('checkbox')).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /测试连接/ })).not.toBeInTheDocument();
  });

  it('keeps add repo visible but denies opening it for read-only members', async () => {
    const errorSpy = vi.spyOn(message, 'error').mockImplementation(() => undefined as never);
    let createRequests = 0;
    server.use(
      http.get('/api/repos', () => repoPage([])),
      http.post('/api/repos', () => {
        createRequests += 1;
        return HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: null });
      }),
    );

    renderPage('READ_ONLY');
    const addButton = await screen.findByRole('button', { name: /新建仓库/ });
    await userEvent.click(addButton);

    expect(errorSpy).toHaveBeenCalledWith('当前为只读权限，新建仓库需要读写权限');
    expect(screen.queryByRole('dialog', { name: /新建仓库/ })).not.toBeInTheDocument();
    expect(createRequests).toBe(0);
    errorSpy.mockRestore();
  });

  it('blocks creating a repo whose name contains a path separator', async () => {
    const user = userEvent.setup();
    let createRequests = 0;
    server.use(
      http.get('/api/repos', () => repoPage([])),
      http.post('/api/repos', () => {
        createRequests += 1;
        return HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: null });
      }),
    );

    renderPage();

    await user.click(screen.getByRole('button', { name: /新建仓库/ }));
    await user.type(screen.getByLabelText('仓库名称'), 'api-tool-agent/terraform-provider-alicloud');
    await user.type(screen.getByLabelText('仓库地址'), 'https://github.com/api-tool-agent/terraform-provider-alicloud.git');
    await user.click(screen.getByRole('button', { name: '创 建' }));

    expect(await screen.findByText(/仓库名称必须为单级目录名/)).toBeInTheDocument();
    expect(screen.getByText(/namespace\/repo-name/)).toBeInTheDocument();
    await waitFor(() => expect(createRequests).toBe(0));
  });

  it('still creates a repo when the name is a legal single segment', async () => {
    const user = userEvent.setup();
    let createRequests = 0;
    server.use(
      http.get('/api/repos', () => repoPage([])),
      http.post('/api/repos', () => {
        createRequests += 1;
        return HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: null });
      }),
    );

    renderPage();

    await user.click(screen.getByRole('button', { name: /新建仓库/ }));
    await user.type(screen.getByLabelText('仓库名称'), 'terraform-provider-alicloud');
    await user.type(screen.getByLabelText('仓库地址'), 'https://github.com/api-tool-agent/terraform-provider-alicloud.git');
    await user.click(screen.getByRole('button', { name: '创 建' }));

    await waitFor(() => expect(createRequests).toBe(1));
    expect(screen.queryByText(/仓库名称必须为单级目录名/)).not.toBeInTheDocument();
  });

  it('deletes repo via operations column with confirmation', async () => {
    const user = userEvent.setup();
    let deletedId: number | null = null;
    const successSpy = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    server.use(
      http.get('/api/repos', () => repoPage([
        { id: 42, name: 'to-delete', url: 'https://example.com/r.git', defaultBranch: 'main', description: null, scanStatus: null, version: 1, gmtCreate: '2026-07-01' },
      ])),
      http.delete('/api/repos/42', () => {
        deletedId = 42;
        return HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: null });
      }),
    );

    renderPage();
    const nameLink = await screen.findByRole('link', { name: 'to-delete' });
    expect(nameLink).toHaveAttribute('href', '/repos/42');
    const deleteBtn = screen.getByRole('button', { name: '删除仓库 to-delete' });
    await user.click(deleteBtn);

    expect(await screen.findByText(/确认删除仓库/)).toBeInTheDocument();
    const confirmBtn = document.querySelector('.ant-popconfirm .ant-popconfirm-buttons button:last-child') as HTMLButtonElement;
    expect(confirmBtn).toBeTruthy();
    await user.click(confirmBtn);

    await waitFor(() => expect(deletedId).toBe(42));
    expect(successSpy).toHaveBeenCalledWith('仓库已删除');
    successSpy.mockRestore();
  });

  it('renders mobile name, created and description columns for short, long and blank descriptions', async () => {
    const userAgent = mockMobileUserAgent();
    try {
      const repos = [
        { id: 1, name: 'alpha-repo', url: 'https://example.test/alpha.git', defaultBranch: 'main', description: '短描述', scanStatus: 'DONE', version: 1, gmtCreate: '2026-07-01T08:30:00' },
        { id: 2, name: 'beta-repo', url: 'https://example.test/beta.git', defaultBranch: 'main', description: '长'.repeat(49), scanStatus: 'DONE', version: 1, gmtCreate: '2026-07-02T09:45:00' },
        { id: 3, name: 'gamma-repo', url: 'https://example.test/gamma.git', defaultBranch: 'main', description: '   ', scanStatus: 'DONE', version: 1, gmtCreate: '2026-07-03T10:15:00' },
        { id: 4, name: 'delta-repo', url: 'https://example.test/delta.git', defaultBranch: 'main', description: '第一行\n第二行', scanStatus: 'DONE', version: 1, gmtCreate: '2026-07-04T11:00:00' },
      ];
      server.use(http.get('/api/repos', () => repoPage(repos)));

      renderMobileRepoList();

      const alphaLink = await screen.findByRole('link', { name: 'alpha-repo' });
      expect(alphaLink).toHaveAttribute('href', '/repos/1');
      expect(screen.getByRole('link', { name: 'beta-repo' })).toHaveAttribute('href', '/repos/2');
      expect(screen.getByText('#1 · 短描述')).toBeInTheDocument();
      expect(screen.getByText('#2')).toBeInTheDocument();
      expect(screen.getByText('#3')).toBeInTheDocument();
      expect(screen.getByText('#4')).toBeInTheDocument();
      expect(screen.queryByText('长'.repeat(49))).not.toBeInTheDocument();
      expect(screen.queryByText(/第一行/)).not.toBeInTheDocument();

      const createdLabel = formatDateTime('2026-07-01T08:30:00', { month: '2-digit', day: '2-digit' });
      const created = screen.getByText(createdLabel);
      expect(created).toHaveAttribute('title', formatDateTime('2026-07-01T08:30:00'));
    } finally {
      userAgent.mockRestore();
      clearDisplayModePreference();
    }
  });

  it('opens a repository from a mobile table row', async () => {
    const userAgent = mockMobileUserAgent();
    try {
      server.use(http.get('/api/repos', () => repoPage([
        { id: 7, name: 'row-repo', url: 'https://example.test/row.git', defaultBranch: 'main', description: '行摘要', scanStatus: 'DONE', version: 1, gmtCreate: '2026-07-01T08:30:00' },
      ])));
      const user = userEvent.setup();

      renderMobileRepoList();
      const summary = await screen.findByText('#7 · 行摘要');
      await user.click(summary);

      expect(await screen.findByText('repo detail route')).toBeInTheDocument();
    } finally {
      userAgent.mockRestore();
      clearDisplayModePreference();
    }
  });

  it('steps back to the previous page after deleting the last row of the last page', async () => {
    const user = userEvent.setup();
    vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    const requests: URLSearchParams[] = [];
    let deleted = false;
    const pageRows = (page: number) => (page === 2 && !deleted ? [{ id: 42, name: 'last-row', url: 'https://example.com/r.git', gmtCreate: '2026-07-01' }] : []);
    server.use(
      http.get('/api/repos', ({ request }) => {
        const params = new URL(request.url).searchParams;
        requests.push(params);
        const page = Number(params.get('page'));
        return repoPage(pageRows(page), deleted ? 20 : 21, page, 20);
      }),
      http.delete('/api/repos/42', () => {
        deleted = true;
        return HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data: null });
      }),
    );

    renderPage();
    await user.click(await screen.findByTitle('2'));
    expect(await screen.findByRole('link', { name: 'last-row' })).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: '删除仓库 last-row' }));
    await user.click(document.querySelector('.ant-popconfirm .ant-popconfirm-buttons button:last-child') as HTMLButtonElement);

    await waitFor(() => expect(requests.at(-1)?.get('page')).toBe('1'));
    expect(screen.queryByRole('link', { name: 'last-row' })).not.toBeInTheDocument();
    expect(screen.getByText('共 20 条')).toBeInTheDocument();
  });
});
