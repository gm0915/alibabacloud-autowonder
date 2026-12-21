import { useState } from 'react';
import { Alert, Button, Tooltip, Typography } from 'antd';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { LeftOutlined, RightOutlined } from '@ant-design/icons';
import { useDisplayMode } from '@/shared/layout/DisplayModeProvider';
import { Table } from '@/shared/theme/ThemedTable';
import { useAuthStore } from '@/shared/auth/store';
import { PageHead } from '@/shared/ui/PageHead';
import { TableCard } from '@/shared/ui/TableCard';
import { deleteRuntime, getInstallationContract, listRuntimes } from './api';
import { RuntimeOnboarding } from './RuntimeOnboarding';
import { RuntimeRowActions } from './RuntimeRowActions';
import { RuntimeStatus } from './RuntimeStatus';
import { useRuntimeRefresh } from './useRuntimeRefresh';
import { runtimeReady } from './api';
import './RuntimeListPage.css';
export function RuntimeListPage() {
  const workspace = useAuthStore(s => s.currentWorkspace?.id);
  return <RuntimeListPageContent key={workspace} />;
}
function RuntimeListPageContent() {
  const { isMobile } = useDisplayMode();
  const { t } = useTranslation('runtime');
  const navigate = useNavigate();
  const client = useQueryClient();
  const workspace = useAuthStore(s => s.currentWorkspace?.id);
  const admin = useAuthStore(s => s.accessLevel) === 'ADMIN';
  const deletion = useMutation({ mutationFn: deleteRuntime, onSuccess: () => {
    for (const queryKey of [['runtimes', workspace], ['runtime', workspace], ['executors'], ['agents'], ['agent-runtime-bindings', workspace]]) void client.invalidateQueries({ queryKey });
  } });
  const [cursors, setCursors] = useState(['0']);
  const after = cursors[cursors.length - 1];
  const polling = useRuntimeRefresh(admin);
  const rows = useQuery({ queryKey: ['runtimes', workspace, after], queryFn: () => listRuntimes(after), enabled: admin,
    refetchInterval: query => polling(!!query.state.data?.length && query.state.data.every(runtimeReady)) });
  const contract = useQuery({ queryKey: ['runtime-installation', workspace], queryFn: getInstallationContract, enabled: admin });
  if (!admin) return <Alert type="info" message={t('adminOnly')} />;
  return <section>
    <PageHead title={t('title')} description={t('description')} actions={
      !contract.data && (contract.isPending || contract.isError)
        ? <Button type="primary" disabled loading={contract.isPending}>{t('connect.create')}</Button>
        : <RuntimeOnboarding key={workspace} capability={contract.data?.bootstrap} onPrepared={() => { void client.invalidateQueries({ queryKey: ['runtimes', workspace] }); }} />
    } />
    {contract.data?.bootstrap?.previewOnly && <Alert type="info" showIcon message={t('preview.title')} description={t('preview.description')} style={{ marginBottom: 16 }} />}
    {contract.error && <Alert type="error" message={t('loadError')} />}
    {rows.error && <Alert type="error" showIcon message={t('loadError')} action={<Button onClick={() => void rows.refetch()}>{t('refresh')}</Button>} />}
    {deletion.error && <Alert type="error" message={deletion.error.message || t('actionError')} />}
    <TableCard flush>
    <Table mobileOpen={row => navigate(`/runtimes/${row.runtimeInstanceId}`)} rowKey="runtimeInstanceId" loading={rows.isLoading} dataSource={rows.data ?? []} pagination={false} tableLayout="fixed" scroll={{ x: 1280 }} columns={[
      { title: t('fields.name'), width: 260, ellipsis: true, render: (_, row) => <div><Button type="link" onClick={() => navigate(`/runtimes/${row.runtimeInstanceId}`)}>{row.displayName}</Button><div><Typography.Text type="secondary" copyable={{ text: row.runtimeInstanceId }}>{t('identity.runtime', { id: row.runtimeInstanceId })}</Typography.Text></div></div> },
      { title: t('connect.os'), key: 'os', width: 110, render: (_, row) => row.os ? t(`connect.${row.os}`) : t('notReported') },
      { title: t('fields.machine'), className: 'aw-mobile-meta', width: 210, ellipsis: true, render: (_, row) => <Tooltip title={row.hostname}><span className="aw-runtime-value">{row.hostname ?? t('notReported')}</span></Tooltip> },
      { title: t('execution.title'), hidden: isMobile, width: 120, render: (_, row) => row.bindingCount ?? t('notReported') },
      { title: t('fields.status'), key: 'status', width: 180, render: (_, row) => <RuntimeStatus instance={row} /> },
      { title: t('fields.observedRelease'), hidden: isMobile, width: 200, render: (_, row) => <Tooltip title={row.observedRelease}><span className="aw-runtime-value" tabIndex={0}>{row.observedRelease ?? t('notReported')}</span></Tooltip> },
      { title: t('fields.actions'), className: 'aw-mobile-actions', width: 240, fixed: 'right', render: (_, row) => <RuntimeRowActions instance={row} capability={contract.data?.bootstrap}
        onDelete={() => deletion.mutate(row.runtimeInstanceId)} deleting={deletion.isPending && deletion.variables === row.runtimeInstanceId} /> },
    ]} />
    <div className="aw-runtime-pagination">
      <Button size="small" aria-label={t('previous')} disabled={cursors.length === 1 || rows.isFetching} onClick={() => setCursors(value => value.slice(0, -1))}>{isMobile ? <LeftOutlined /> : t('previous')}</Button>
      {isMobile && <span aria-live="polite">{cursors.length}</span>}
      <Button size="small" aria-label={t('next')} disabled={rows.isFetching || rows.data?.length !== 100} onClick={() => setCursors(value => [...value, rows.data![99].runtimeInstanceId])}>{isMobile ? <RightOutlined /> : t('next')}</Button>
    </div>
    </TableCard>
  </section>;
}
