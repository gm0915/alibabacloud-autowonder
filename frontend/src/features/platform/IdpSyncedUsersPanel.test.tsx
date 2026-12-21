import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { i18n } from '@/shared/i18n';
import { formatDateTime } from '@/shared/i18n/format';
import { ApiError } from '@/shared/types/common';
import { IdpSyncedUsersPanel } from './IdpSyncedUsersPanel';
import * as userAdminApi from './userAdminApi';
import type { DirectorySnapshot, DirectorySnapshotOrganization, DirectorySnapshotRecord } from './userAdminApi';

function org(overrides: Partial<DirectorySnapshotOrganization> = {}): DirectorySnapshotOrganization {
  return { id: 'd1', name: '研发中心', kind: 'DEPARTMENT', parentId: null, ...overrides };
}

function record(overrides: Partial<DirectorySnapshotRecord> = {}): DirectorySnapshotRecord {
  return { sourceMemberId: 'm-1', displayName: '张三', departmentIds: ['d1'], groupIds: [], ...overrides };
}

function snapshot(overrides: Partial<DirectorySnapshot> = {}): DirectorySnapshot {
  return {
    sourceId: 1,
    sourceName: '集团 AD',
    lastSuccessfulSyncAt: '2026-12-01T08:00:00Z',
    organizations: [
      org(),
      org({ id: 'd2', name: '平台组', parentId: 'd1' }),
      org({ id: 'd3', name: '测试组', parentId: 'd1' }),
      org({ id: 'g1', name: '架构组', kind: 'GROUP' }),
    ],
    records: [
      record(),
      record({ sourceMemberId: 'm-2', displayName: '李四', departmentIds: ['d2'] }),
      record({ sourceMemberId: 'm-3', displayName: null, departmentIds: ['d2'], groupIds: ['g1'] }),
    ],
    ...overrides,
  };
}

function renderPanel() {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  });
  return {
    queryClient,
    ...render(
      <QueryClientProvider client={queryClient}>
        <IdpSyncedUsersPanel />
      </QueryClientProvider>,
    ),
  };
}

async function chooseSource(label: string) {
  await userEvent.click(await screen.findByRole('combobox', { name: '同步来源' }));
  await userEvent.click(
    await screen.findByText(label, { selector: '.ant-select-item-option-content' }),
  );
}

async function tree(): Promise<HTMLElement> {
  return waitFor(() => {
    const element = document.querySelector('.ant-tree');
    if (!element) throw new Error('organization tree is not rendered yet');
    return element as HTMLElement;
  });
}

async function clickNode(name: string) {
  await userEvent.click(within(await tree()).getByText(name));
}

describe('IdpSyncedUsersPanel', () => {
  beforeEach(async () => {
    document.body.innerHTML = '';
    vi.restoreAllMocks();
    await i18n.changeLanguage('zh-CN');
  });
  afterEach(async () => {
    await i18n.changeLanguage('zh-CN');
  });

  it('loads sources, renders nested departments and filters the two columns by department', async () => {
    const sources = vi.spyOn(userAdminApi, 'fetchDirectorySources')
      .mockResolvedValue([{ id: 1, name: '集团 AD' }]);
    const fetchSnapshot = vi.spyOn(userAdminApi, 'fetchDirectorySnapshot')
      .mockResolvedValue(snapshot());

    renderPanel();

    await waitFor(()=>expect(fetchSnapshot).toHaveBeenCalledWith(1));
    expect(sources).toHaveBeenCalledTimes(1);

    expect(await screen.findByText('组织结构')).toBeInTheDocument();
    const organizationTree = await tree();
    expect(within(organizationTree).getByText('研发中心')).toBeInTheDocument();
    expect(within(organizationTree).getByText('平台组')).toBeInTheDocument();
    // GROUP 节点保留在顶层，不被强行塞进部门树。
    expect(within(organizationTree).getByText('架构组')).toBeInTheDocument();
    expect(fetchSnapshot).toHaveBeenCalledWith(1);

    expect(await screen.findByText('m-1')).toBeInTheDocument();
    expect(screen.getAllByRole('columnheader')).toHaveLength(2);

    await clickNode('平台组');

    await waitFor(() => expect(screen.getAllByRole('columnheader')).toHaveLength(2));
    expect(screen.getByRole('columnheader', { name: '用户ID' })).toBeInTheDocument();
    expect(screen.getByRole('columnheader', { name: '显示名称' })).toBeInTheDocument();
    expect(screen.getByText('m-2')).toBeInTheDocument();
    expect(screen.getByText('李四')).toBeInTheDocument();
    expect(screen.getByText('m-3')).toBeInTheDocument();
    // 空显示名称使用占位符，而不是空白单元格。
    expect(screen.getByText('—')).toBeInTheDocument();
    expect(screen.queryByText('m-1')).not.toBeInTheDocument();
  });

  it('filters group members through groupIds', async () => {
    vi.spyOn(userAdminApi, 'fetchDirectorySources').mockResolvedValue([{ id: 1, name: '集团 AD' }]);
    vi.spyOn(userAdminApi, 'fetchDirectorySnapshot').mockResolvedValue(snapshot());
    renderPanel();

    await chooseSource('集团 AD');
    await clickNode('架构组');

    expect(await screen.findByText('m-3')).toBeInTheDocument();
    expect(screen.queryByText('m-1')).not.toBeInTheDocument();
    expect(screen.queryByText('m-2')).not.toBeInTheDocument();
  });

  it('shows an explicit empty state when the platform has no sync sources', async () => {
    const fetchSnapshot = vi.spyOn(userAdminApi, 'fetchDirectorySnapshot');
    vi.spyOn(userAdminApi, 'fetchDirectorySources').mockResolvedValue([]);
    renderPanel();

    expect(await screen.findByText('暂无可用的同步来源')).toBeInTheDocument();
    expect(screen.queryByRole('combobox', { name: '同步来源' })).not.toBeInTheDocument();
    expect(fetchSnapshot).not.toHaveBeenCalled();
  });

  it('reports a source list failure and recovers on retry', async () => {
    const sources = vi.spyOn(userAdminApi, 'fetchDirectorySources')
      .mockRejectedValueOnce(new ApiError('10500', '服务器开小差了', 'trace-1'))
      .mockResolvedValue([{ id: 1, name: '集团 AD' }]);
    vi.spyOn(userAdminApi, 'fetchDirectorySnapshot').mockResolvedValue(snapshot());
    renderPanel();

    expect(await screen.findByText('同步来源加载失败')).toBeInTheDocument();
    expect(screen.getByText('服务器开小差了')).toBeInTheDocument();

    await userEvent.click(screen.getByRole('button', { name: /重\s*试/ }));

    expect(await screen.findByRole('combobox', { name: '同步来源' })).toBeInTheDocument();
    expect(sources).toHaveBeenCalledTimes(2);
  });

  it('reports a snapshot failure with a retry that reloads the directory', async () => {
    vi.spyOn(userAdminApi, 'fetchDirectorySources').mockResolvedValue([{ id: 1, name: '集团 AD' }]);
    const fetchSnapshot = vi.spyOn(userAdminApi, 'fetchDirectorySnapshot')
      .mockRejectedValueOnce(new Error('快照服务不可用'))
      .mockResolvedValue(snapshot());
    renderPanel();

    await chooseSource('集团 AD');

    expect(await screen.findByText('目录快照加载失败')).toBeInTheDocument();
    expect(screen.getByText('快照服务不可用')).toBeInTheDocument();

    await userEvent.click(screen.getByRole('button', { name: /重\s*试/ }));

    expect(await within(await tree()).findByText('研发中心')).toBeInTheDocument();
    expect(fetchSnapshot).toHaveBeenCalledTimes(2);
  });

  it('distinguishes a permission failure from an empty department', async () => {
    vi.spyOn(userAdminApi, 'fetchDirectorySources').mockResolvedValue([{ id: 1, name: '集团 AD' }]);
    vi.spyOn(userAdminApi, 'fetchDirectorySnapshot')
      .mockRejectedValue(new ApiError('10403', '无目录访问权限', 'trace-2'));
    renderPanel();

    await chooseSource('集团 AD');

    expect(await screen.findByText('无权查看目录数据，请联系平台管理员')).toBeInTheDocument();
    expect(screen.queryByText('该部门暂无直属成员')).not.toBeInTheDocument();
    expect(screen.queryByText('目录中没有组织结构')).not.toBeInTheDocument();
  });

  it('shows an empty state when the snapshot syncs successfully but has no organizations', async () => {
    vi.spyOn(userAdminApi, 'fetchDirectorySources').mockResolvedValue([{ id: 1, name: '集团 AD' }]);
    vi.spyOn(userAdminApi, 'fetchDirectorySnapshot')
      .mockResolvedValue(snapshot({ organizations: [], records: [] }));
    renderPanel();

    await chooseSource('集团 AD');

    expect(await screen.findByText('目录中没有组织结构')).toBeInTheDocument();
    expect(screen.queryByText('该部门暂无直属成员')).not.toBeInTheDocument();
  });

  it('shows the empty copy for a selected department without direct members', async () => {
    vi.spyOn(userAdminApi, 'fetchDirectorySources').mockResolvedValue([{ id: 1, name: '集团 AD' }]);
    vi.spyOn(userAdminApi, 'fetchDirectorySnapshot').mockResolvedValue(snapshot());
    renderPanel();

    await chooseSource('集团 AD');
    await clickNode('测试组');

    expect(await screen.findByText('该部门暂无直属成员')).toBeInTheDocument();
    expect(screen.queryByText('m-1')).not.toBeInTheDocument();
  });

  it('does not leak rows or the selection when switching sources', async () => {
    vi.spyOn(userAdminApi, 'fetchDirectorySources').mockResolvedValue([
      { id: 1, name: '集团 AD' },
      { id: 2, name: '客户 OIDC' },
    ]);
    const fetchSnapshot = vi.spyOn(userAdminApi, 'fetchDirectorySnapshot').mockImplementation(async (sourceId) =>
      sourceId === 1
        ? snapshot()
        : snapshot({
          sourceId: 2,
          sourceName: '客户 OIDC',
          organizations: [org({ id: 'x1', name: '客户部' })],
          records: [record({ sourceMemberId: 'c-1', displayName: '王五', departmentIds: ['x1'] })],
        }));
    renderPanel();

    await chooseSource('集团 AD');
    await clickNode('平台组');
    expect(await screen.findByText('m-2')).toBeInTheDocument();

    await chooseSource('客户 OIDC');

    // 换来源后选中节点被清空，上一个来源的成员行不再出现在表格里。
    await waitFor(() => expect(screen.queryByText('m-2')).not.toBeInTheDocument());
    expect(await screen.findByText('c-1')).toBeInTheDocument();

    await clickNode('客户部');
    expect(await screen.findByText('请选择部门查看成员')).toBeInTheDocument();
    expect(screen.queryByText('c-1')).not.toBeInTheDocument();
    await clickNode('客户部');
    expect(await screen.findByText('c-1')).toBeInTheDocument();
    expect(screen.queryByText('m-1')).not.toBeInTheDocument();
    expect(fetchSnapshot).toHaveBeenCalledWith(1);
    expect(fetchSnapshot).toHaveBeenCalledWith(2);
  });

  it('shows the last successful sync time above the organization tree', async () => {
    vi.spyOn(userAdminApi, 'fetchDirectorySources').mockResolvedValue([{ id: 1, name: '集团 AD' }]);
    vi.spyOn(userAdminApi, 'fetchDirectorySnapshot').mockResolvedValue(
      snapshot({ lastSuccessfulSyncAt: '2026-12-01T08:00:00Z' }),
    );
    renderPanel();

    await chooseSource('集团 AD');

    expect(await screen.findByText('组织结构')).toBeInTheDocument();
    expect(
      await screen.findByText(`最近成功同步：${formatDateTime('2026-12-01T08:00:00Z')}`),
    ).toBeInTheDocument();
  });

  it('hides the last-sync time when the snapshot has never synced successfully', async () => {
    vi.spyOn(userAdminApi, 'fetchDirectorySources').mockResolvedValue([{ id: 1, name: '集团 AD' }]);
    vi.spyOn(userAdminApi, 'fetchDirectorySnapshot').mockResolvedValue(
      snapshot({ lastSuccessfulSyncAt: null }),
    );
    renderPanel();

    await chooseSource('集团 AD');

    expect(await screen.findByText('组织结构')).toBeInTheDocument();
    expect(screen.queryByText(/最近成功同步/)).not.toBeInTheDocument();
  });
});