import { useTranslation } from 'react-i18next';
import { useState } from 'react';
import { Button, message, Popconfirm, Space } from 'antd';
import { Table } from '@/shared/theme/ThemedTable';
import { AwStrokeIcon } from '@/shared/ui/AwStrokeIcon';
import { Link, useNavigate } from 'react-router-dom';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { listRepos, deleteRepo } from './api';
import type { Repo } from './api';
import type { ColumnsType } from 'antd/es/table';
import { useAccessCommand } from '@/shared/auth/useAccessCommand';
import { i18n } from '@/shared/i18n';
import { formatDateTime } from '@/shared/i18n/format';
import { useDisplayMode } from '@/shared/layout/DisplayModeProvider';
import { usePageSizePreference } from '@/shared/lib/usePageSizePreference';
import { StatusTag } from '@/shared/ui/StatusTag';
import { TableCard, TableFooter } from '@/shared/ui/TableCard';
import { EllipsisText } from '@/shared/ui/EllipsisText';
import { TimeCell } from '@/shared/ui/TimeCell';
import { RepoAccessTokenModal } from './RepoAccessTokenModal';

const MISSING = '-';
const MONTH_DAY: Intl.DateTimeFormatOptions = { month: '2-digit', day: '2-digit' };

/** 与分页器默认可选项一致；服务端单页上限为 100。 */
const PAGE_SIZE_OPTIONS = [10, 20, 50, 100];
const DEFAULT_PAGE_SIZE = 20;

const idCellStyle = { fontFamily: 'var(--aw-mono)', fontSize: 'var(--aw-fs-micro)', color: 'var(--aw-text-3)' };
const urlCellStyle = { fontFamily: 'var(--aw-mono)', fontSize: 'var(--aw-fs-table)', color: 'var(--aw-text-2)' };

export function RepoListPage() {
  const { t } = useTranslation('repo');
  const { isMobile } = useDisplayMode();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const runWithAccess = useAccessCommand();
  const [page, setPage] = useState(1);
  const [size, setPageSize] = usePageSizePreference('autowonder.repos.pageSize', PAGE_SIZE_OPTIONS, DEFAULT_PAGE_SIZE);
  const [pendingDeleteId, setPendingDeleteId] = useState<number | null>(null);
  const [tokenRepo, setTokenRepo] = useState<Repo | null>(null);

  const { data, isLoading } = useQuery({
    queryKey: ['repos', page, size],
    queryFn: () => listRepos({ page, size }),
  });
  const repos = data?.list ?? [];
  const total = data?.total ?? 0;

  const deleteMutation = useMutation({
    mutationFn: (id: number) => deleteRepo(id),
    onSuccess: () => {
      message.success(i18n.t('repo:feedback.deleted'));
      setPendingDeleteId(null);
      if (repos.length === 1 && page > 1) setPage(page - 1);
      queryClient.invalidateQueries({ queryKey: ['repos'] });
      queryClient.invalidateQueries({ queryKey: ['repo-relations'] });
    },
    onError: (error: Error) => {
      setPendingDeleteId(null);
      message.error(error.message || i18n.t('repo:errors.deleteRepo'));
    },
  });

  // The repository detail page owns the same token and delete actions.
  const columns: ColumnsType<Repo> = isMobile ? [
    {
      title: t('fields.name'), dataIndex: 'name',
      render: (name: string, record) => <Link to={`/repos/${record.id}`}>{name}</Link>,
    },
    {
      title: t('fields.created'), key: 'mobileStatus', dataIndex: 'gmtCreate',
      render: (value: string) => <StatusTag size="sm" colorKey="gray" title={formatDateTime(value)}
        label={formatDateTime(value, MONTH_DAY)} />,
    },
    {
      title: t('fields.description'), key: 'mobileMeta',
      render: (_, record) => {
        const id = i18n.t('workbench:fields.idWithHash', { id: record.id });
        const summary = record.description?.trim();
        if (!summary || summary.length > 48 || /[\r\n]/.test(summary)) return id;
        return id + i18n.t('workbench:fields.externalSeparator') + summary;
      },
    },
  ] : [
    {
      title: t('fields.id'), align: 'center', dataIndex: 'id', width: 120, ellipsis: { showTitle: false },
      render: (v: number) => <EllipsisText tooltip={String(v)}><span style={idCellStyle}>{v}</span></EllipsisText>,
    },
    {
      title: t('fields.name'), dataIndex: 'name', align: 'center', width: 200, ellipsis: { showTitle: false },
      render: (name: string, record: Repo) => (
        <EllipsisText tooltip={name}><Link to={`/repos/${record.id}`} style={{ fontWeight: 600 }}>{name}</Link></EllipsisText>
      ),
    },
    {
      title: t('fields.url'), dataIndex: 'url', align: 'left', width: 260, ellipsis: { showTitle: false },
      render: (v: string) => <EllipsisText><span style={urlCellStyle}>{v}</span></EllipsisText>,
    },
    {
      title: t('fields.description'), dataIndex: 'description', align: 'left', ellipsis: { showTitle: false },
      render: (v: string | null) => (v ? <EllipsisText>{v}</EllipsisText> : MISSING),
    },
    {
      title: t('fields.created'), align: 'center', dataIndex: 'gmtCreate', width: 150,
      render: (v: string) => <TimeCell value={v} />,
    },
    {
      title: t('fields.actions'), align: 'center', width: 230,
      render: (_: unknown, record: Repo) => (
        <Space size={4}>
        <Button type="link" size="small" onClick={() => runWithAccess(
          'READ_WRITE', t(record.hasAccessToken ? 'token.manageAction' : 'token.configureAction'),
          () => setTokenRepo(record),
        )}>{t(record.hasAccessToken ? 'token.manageAction' : 'token.configureAction')}</Button>
        <Popconfirm
          title={t('confirm.deleteRepo', { name: record.name })}
          description={t('confirm.deleteHint')}
          open={pendingDeleteId === record.id}
          onOpenChange={(open) => {
            if (!open) setPendingDeleteId(null);
          }}
          onConfirm={() => runWithAccess(
            'READ_WRITE',
            t('actions.deleteRepo'),
            () => deleteMutation.mutate(record.id),
          )}
          okText={t('actions.delete')}
          okButtonProps={{ danger: true }}
          cancelText={t('actions.cancel')}
        >
          <Button
            type="text"
            size="small"
            className="aw-op-btn aw-op-btn--del"
            aria-label={t('actions.deleteRepoLabel', { name: record.name })}
            title={t('actions.deleteRepoLabel', { name: record.name })}
            icon={<AwStrokeIcon name="trash" />}
            onClick={() => runWithAccess(
              'READ_WRITE',
              t('actions.deleteRepo'),
              () => setPendingDeleteId(record.id),
            )}
          />
        </Popconfirm>
        </Space>
      ),
    },
  ];

  return (
    <>
      {/* 页面标题、Tab 与新建仓库页头操作由 ReposHubPage 的 HubPageShell 提供。 */}
      <TableCard
        flush
        className="aw-repos"
        footer={
          <TableFooter
            total={total}
            page={page}
            pageSize={size}
            onPageChange={(nextPage) => setPage(nextPage)}
            onPageSizeChange={setPageSize}
            totalText={t('list.total', { count: total })}
          />
        }
      >
        <Table
          mobileOpen={record => navigate(`/repos/${record.id}`)}
          scroll={{ x: 1040 }}
          rowKey="id"
          columns={columns}
          dataSource={repos}
          loading={isLoading}
          pagination={false}
        />
      </TableCard>
      {tokenRepo && <RepoAccessTokenModal repo={tokenRepo} onClose={() => setTokenRepo(null)} />}
    </>
  );
}
