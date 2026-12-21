import { useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { Alert, Button, Empty, Popconfirm, Space, message } from 'antd';
import { Table } from '@/shared/theme/ThemedTable';
import type { ColumnsType } from 'antd/es/table';
import { TableFooter } from '@/shared/ui/TableCard';
import { StatusTag } from '@/shared/ui/StatusTag';
import type { StatusColorKey } from '@/shared/ui/StatusTag';
import { EllipsisText } from '@/shared/ui/EllipsisText';
import { formatDateTime } from '@/shared/i18n/format';
import { useAccessCommand } from '@/shared/auth/useAccessCommand';
import { exportSdlc, listSdlcVersions, rollbackSdlc } from '../api';
import type { SdlcVersionChangeType, SdlcVersionSummary } from '../api';
import { SdlcVersionDetailDrawer, statusLabelKey } from './SdlcVersionDetailDrawer';
import { SdlcVersionDiffDrawer } from './SdlcVersionDiffDrawer';

const CHANGE_TYPE: Record<SdlcVersionChangeType, { key:
  | 'version.changeType.CREATE' | 'version.changeType.BASELINE' | 'version.changeType.UPDATE_INFO'
  | 'version.changeType.ADD_STEP' | 'version.changeType.UPDATE_STEP' | 'version.changeType.DELETE_STEP'
  | 'version.changeType.REORDER_STEPS' | 'version.changeType.ROLLBACK'
  | 'version.changeType.ENABLE' | 'version.changeType.DISABLE'; colorKey: StatusColorKey }> = {
  CREATE: { key: 'version.changeType.CREATE', colorKey: 'gray' },
  BASELINE: { key: 'version.changeType.BASELINE', colorKey: 'outline' },
  UPDATE_INFO: { key: 'version.changeType.UPDATE_INFO', colorKey: 'blue' },
  ADD_STEP: { key: 'version.changeType.ADD_STEP', colorKey: 'green' },
  UPDATE_STEP: { key: 'version.changeType.UPDATE_STEP', colorKey: 'amber' },
  DELETE_STEP: { key: 'version.changeType.DELETE_STEP', colorKey: 'red' },
  REORDER_STEPS: { key: 'version.changeType.REORDER_STEPS', colorKey: 'violet' },
  ROLLBACK: { key: 'version.changeType.ROLLBACK', colorKey: 'gray' },
  ENABLE: { key: 'version.changeType.ENABLE', colorKey: 'green' },
  DISABLE: { key: 'version.changeType.DISABLE', colorKey: 'amber' },
};

const MISSING = '-';

interface Props {
  sdlcId: string;
  sdlcName: string;
  statusNow: string;
  canWrite: boolean;
  onRolledBack?: (versionNo: number) => void;
}

export function SdlcVersionTable({ sdlcId, sdlcName, statusNow, canWrite, onRolledBack }: Props) {
  const { t } = useTranslation('sdlc');
  const queryClient = useQueryClient();
  const accessCommand = useAccessCommand();
  const [page, setPage] = useState(1);
  const [size, setSize] = useState(10);
  const [detailVersionNo, setDetailVersionNo] = useState<number | null>(null);
  const [diffBaseVersionNo, setDiffBaseVersionNo] = useState<number | null>(null);
  const [confirmingVersionNo, setConfirmingVersionNo] = useState<number | null>(null);
  const rollbackInFlight = useRef(false);

  const query = useQuery({
    queryKey: ['sdlc-versions', sdlcId, page, size],
    queryFn: () => listSdlcVersions(sdlcId, { page, size }),
    enabled: Boolean(sdlcId),
  });

  const rollbackMutation = useMutation({
    mutationFn: (versionNo: number) => rollbackSdlc(sdlcId, versionNo),
    onSuccess: (_data, versionNo) => {
      message.success(t('messages.rolledBack', { version: versionNo }));
      queryClient.invalidateQueries({ queryKey: ['sdlc-versions', sdlcId] });
      queryClient.invalidateQueries({ queryKey: ['sdlc', sdlcId] });
      queryClient.invalidateQueries({ queryKey: ['sdlcs'] });
      setDetailVersionNo(null);
      onRolledBack?.(versionNo);
    },
    onError: (error) => {
      message.error(error instanceof Error ? error.message : t('messages.rollbackFailed'));
    },
  });

  const exportMutation = useMutation({
    mutationFn: () => exportSdlc(sdlcId),
    onSuccess: (payload) => {
      const json = JSON.stringify(payload, null, 2);
      if (typeof URL.createObjectURL === 'function') {
        const url = URL.createObjectURL(new Blob([json], { type: 'application/json' }));
        const anchor = document.createElement('a');
        anchor.href = url;
        anchor.download = `${sdlcName || 'sdlc'}.json`;
        anchor.click();
        URL.revokeObjectURL(url);
      }
      message.success(t('messages.exported'));
    },
    onError: () => message.error(t('messages.exportFailed')),
  });

  const rollback = (versionNo: number) => accessCommand(
    'READ_WRITE',
    t('commands.rollback'),
    () => rollbackMutation.mutateAsync(versionNo),
    'SDLC',
  );

  const confirmRollback = (versionNo: number) => {
    const pending = rollback(versionNo);
    if (!pending) {
      setConfirmingVersionNo(null);
      return;
    }
    rollbackInFlight.current = true;
    void pending.then(
      () => {
        rollbackInFlight.current = false;
        setConfirmingVersionNo(null);
      },
      () => {
        // 失败提示由 mutation 的 onError 统一展示，确认框保留以便重试。
        rollbackInFlight.current = false;
      },
    );
  };

  const data = query.data;
  const total = data?.total ?? 0;

  const columns: ColumnsType<SdlcVersionSummary> = [
    {
      title: t('fields.versionNo'), dataIndex: 'versionNo', width: 110,
      render: (versionNo: number, record) => (
        <Space size={6}>
          <span style={{ fontWeight: 600 }}>{t('fields.versionValue', { version: versionNo })}</span>
          {record.current && <StatusTag size="sm" label={t('version.current')} colorKey="blue" />}
        </Space>
      ),
    },
    {
      title: t('fields.changeType'), key: 'mobileStatus', dataIndex: 'changeType', width: 120,
      render: (changeType: SdlcVersionChangeType) => {
        const meta = CHANGE_TYPE[changeType];
        return meta
          ? <StatusTag size="sm" label={t(meta.key)} colorKey={meta.colorKey} />
          : <StatusTag size="sm" label={changeType} colorKey="gray" />;
      },
    },
    {
      title: t('fields.changeSource'), dataIndex: 'changeSource', width: 110,
      render: (source: SdlcVersionSummary['changeSource']) => (
        source === 'AI_GEN'
          ? <StatusTag size="sm" label={t('version.source.AI_GEN')} colorKey="violet" />
          : <span style={{ color: 'var(--aw-text-3)' }}>{t('version.source.MANUAL')}</span>
      ),
    },
    {
      title: t('fields.changeSummary'), dataIndex: 'changeSummary',
      render: (summary: string | null) => summary
        ? <EllipsisText tooltip={summary}>{summary}</EllipsisText>
        : MISSING,
    },
    {
      title: t('fields.operator'), className: 'aw-mobile-meta', dataIndex: 'creatorName', width: 130,
      render: (name: string | null) => name || MISSING,
    },
    {
      title: t('fields.createdAt'), className: 'aw-mobile-meta', dataIndex: 'gmtCreate', width: 170,
      render: (value: string) => formatDateTime(value),
    },
    {
      title: t('fields.actions'), className: 'aw-mobile-actions', align: 'center', width: 190,
      render: (_, record) => {
        const statusKey = statusLabelKey(record.statusAtCapture);
        const capturedStatus = statusKey ? t(statusKey) : record.statusAtCapture;
        const statusHint = record.statusAtCapture !== statusNow
          ? t('confirm.rollbackStatusHint', { status: capturedStatus })
          : null;
        return (
          <Space size={8}>
            <Button type="link" size="small" onClick={() => setDetailVersionNo(record.versionNo)}>
              {t('actions.viewVersion')}
            </Button>
            {(data?.total ?? 0) > 1 && (
              <Button type="link" size="small" onClick={() => setDiffBaseVersionNo(record.versionNo)}>
                {t('actions.compare')}
              </Button>
            )}
            {canWrite && !record.current && (
              <Popconfirm
                open={confirmingVersionNo === record.versionNo}
                onOpenChange={(next) => {
                  if (next) setConfirmingVersionNo(record.versionNo);
                  else if (!rollbackInFlight.current) setConfirmingVersionNo(null);
                }}
                title={t('confirm.rollbackTitle', { version: record.versionNo })}
                description={(
                  <div style={{ display: 'grid', gap: 4, maxWidth: 320 }}>
                    <span>{t('confirm.rollbackContent')}</span>
                    {statusHint && <span>{statusHint}</span>}
                    <span>{t('confirm.rollbackRunningHint')}</span>
                  </div>
                )}
                onConfirm={() => confirmRollback(record.versionNo)}
                okButtonProps={{ loading: rollbackMutation.isPending }}
              >
                <Button type="link" size="small" danger>{t('actions.rollback')}</Button>
              </Popconfirm>
            )}
          </Space>
        );
      },
    },
  ];

  if (query.isError) {
    return (
      <Alert
        type="error"
        showIcon
        message={t('messages.versionsLoadFailed')}
        action={<Button size="small" onClick={() => { void query.refetch(); }}>{t('messages.retry')}</Button>}
      />
    );
  }

  return (
    <div data-testid="sdlc-version-table" aria-label={sdlcName}>
      <div style={{ display: 'flex', alignItems: 'flex-start', justifyContent: 'space-between', gap: 12, marginBottom: 12 }}>
        <span style={{ color: 'var(--aw-text-3)', fontSize: 'var(--aw-fs-table)' }}>
          {t('messages.versionsHint')}
        </span>
        <Button size="small" loading={exportMutation.isPending} onClick={() => exportMutation.mutate()}>
          {t('version.export')}
        </Button>
      </div>
      <Table
        rowKey="id"
        mobileOpen={record => setDetailVersionNo(record.versionNo)}
        columns={columns}
        dataSource={data?.list ?? []}
        loading={query.isLoading}
        pagination={false}
        locale={{
          emptyText: (
            <Empty
              image={Empty.PRESENTED_IMAGE_SIMPLE}
              description={t('messages.versionEmpty')}
            />
          ),
        }}
      />
      {total > 0 && (
        <TableFooter
          total={total}
          page={page}
          pageSize={size}
          totalText={t('version.total', { count: total })}
          onPageChange={(p, ps) => { setPage(ps !== size ? 1 : p); setSize(ps); }}
          onPageSizeChange={setSize}
        />
      )}
      <SdlcVersionDetailDrawer
        open={detailVersionNo != null}
        sdlcId={sdlcId}
        versionNo={detailVersionNo}
        canWrite={canWrite}
        onClose={() => setDetailVersionNo(null)}
        onRollback={rollback}
      />
      <SdlcVersionDiffDrawer
        open={diffBaseVersionNo != null}
        sdlcId={sdlcId}
        sdlcName={sdlcName}
        baseVersionNo={diffBaseVersionNo}
        onClose={() => setDiffBaseVersionNo(null)}
      />
    </div>
  );
}