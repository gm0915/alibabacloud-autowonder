import { useDisplayMode } from '@/shared/layout/DisplayModeProvider';
import { DetailDock, DetailTopAction } from '@/shared/ui/MobileDetail';
import { AwStrokeIcon } from '@/shared/ui/AwStrokeIcon';
import { useRef, useState } from 'react';
import { Alert, Button, Card, Descriptions, Drawer, Dropdown, Popconfirm, Space, Typography } from 'antd';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useNavigate, useParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { useAccessCommand } from '@/shared/auth/useAccessCommand';
import { useAuthStore } from '@/shared/auth/store';
import { Table } from '@/shared/theme/ThemedTable';
import { PageBackButton } from '@/shared/ui/PageBackButton';
import { PageHead } from '@/shared/ui/PageHead';
import { TableCard } from '@/shared/ui/TableCard';
import { deleteExecutor } from '@/features/executor/api';
import { deleteRuntime, getInstallationContract, getRuntime, requestRuntimeOperation, runtimeAwaitingConnection, runtimeInstallationIncomplete, qcaProviderLabel } from './api';
import { RuntimeReinstallation } from './RuntimeReinstallation';
import { RuntimeOnboarding } from './RuntimeOnboarding';
import { RuntimeConnectionInfo } from './RuntimeConnectionInfo';
import { RuntimeClientMaintenance } from './RuntimeClientMaintenance';
import { RuntimeExecutionAgentForm } from './RuntimeExecutionAgentForm';
import { RuntimeBindingConfig, supportsBindingConfig } from './RuntimeBindingConfig';
import { RuntimeStatus } from './RuntimeStatus';
import { runtimeReady } from './api';
import { useRuntimeRefresh } from './useRuntimeRefresh';
import './RuntimeListPage.css';
import './RuntimeDetailPage.css';
export function RuntimeDetailPage() {
  const workspace = useAuthStore(s => s.currentWorkspace?.id);
  const { id } = useParams();
  return <RuntimeDetailPageContent key={`${workspace}:${id}`} />;
}
function RuntimeDetailPageContent() {
  const { t } = useTranslation('runtime');
  const { isMobile } = useDisplayMode();
  const bindingHead = useRef<HTMLDivElement>(null);
  const { id = '' } = useParams();
  const workspace = useAuthStore(s => s.currentWorkspace?.id);
  const admin = useAuthStore(s => s.accessLevel) === 'ADMIN';
  const client = useQueryClient();
  const accessCommand = useAccessCommand();
  const navigate = useNavigate();
  const refreshDeleted = () => {
    for (const queryKey of [['runtime', workspace, id], ['runtimes', workspace], ['executors'], ['agents'], ['agent-runtime-bindings', workspace]]) {
      void client.invalidateQueries({ queryKey });
    }
  };
  const deleteInstance = useMutation({ mutationFn: () => deleteRuntime(id), onSuccess: () => { refreshDeleted(); navigate('/runtimes'); } });
  const deleteBinding = useMutation({ mutationFn: (executorId: string) => deleteExecutor(Number(executorId)), onSuccess: refreshDeleted });
  const [bindingCursors, setBindingCursors] = useState(['0']);
  const [operationCursors, setOperationCursors] = useState(['0']);
  const [panel, setPanel] = useState<'history' | 'info' | null>(null);
  const queryKey = ['runtime', workspace, id, bindingCursors.at(-1)];
  const polling = useRuntimeRefresh(admin);
  const detail = useQuery({ queryKey, queryFn: () => getRuntime(id, bindingCursors.at(-1), '0'), enabled: admin && /^\d+$/.test(id),
    refetchInterval: query => polling(!!query.state.data && runtimeReady(query.state.data.instance)) });
  const contract = useQuery({ queryKey: ['runtime-installation', workspace], queryFn: getInstallationContract, enabled: admin && !!detail.data && runtimeAwaitingConnection(detail.data.instance) });
  const history = useQuery({ queryKey: ['runtime-history', workspace, id, operationCursors.at(-1)], queryFn: () => getRuntime(id, '0', operationCursors.at(-1)), enabled: admin && panel === 'history' && /^\d+$/.test(id), refetchInterval: panel === 'history' ? 5000 : false });
  const request = useRef<{ scope: string; type: 'STOP' | 'UPGRADE'; id: string } | null>(null);
  const mutation = useMutation({ mutationFn: (type: 'STOP' | 'UPGRADE') => {
    const scope = `${workspace}:${id}`;
    if (!request.current || request.current.scope !== scope || request.current.type !== type) request.current = { scope, type, id: crypto.randomUUID() };
    return requestRuntimeOperation(id, { requestId: request.current.id, operationType: type });
  }, onSuccess: () => { request.current = null; void client.invalidateQueries({ queryKey: ['runtime', workspace, id] }); } });
  if (!admin) return <Alert type="info" message={t('adminOnly')} />;
  const data = detail.data;
  const activeOperation = data?.activeOperation !== undefined ? data.activeOperation : data?.operations.find(op => !['COMMITTED', 'FAILED', 'ROLLED_BACK', 'CANCELED', 'CANCELLED', 'COMPLETED', 'SUCCEEDED'].includes(op.phase));
  const phaseLabel = (phase: string) => {
    const labels: Record<string, string> = {
      REQUESTED: t('maintenance.requested'), STAGING: t('maintenance.staging'),
      WAITING_FOR_IDLE: t('maintenance.waitingIdle'), DRAINING: t('maintenance.draining'),
      SWITCHING: t('maintenance.switching'), VERIFYING: t('maintenance.verifying'),
      WAITING_RESOURCE: t('maintenance.waitingResource'), COMMITTED: t('maintenance.completed'),
      FAILED: t('maintenance.failed'), ROLLED_BACK: t('maintenance.rolledBack'),
    };
    return labels[phase] ?? phase;
  };
  const operationLabel = (type: string) => type === 'UPGRADE' ? t('maintenance.upgrade') : type === 'STOP' ? t('maintenance.stop') : type;
  const onlyBinding = data?.bindings.length === 1 && bindingCursors.length === 1 && !data.nextBindingCursor
    ? data.bindings[0] : null;
  const dangerActions = data && <>
    <Popconfirm title={t('maintenance.stopConfirm')} onConfirm={() => accessCommand('ADMIN', t('maintenance.stop'), () => mutation.mutate('STOP'))} okText={t('maintenance.stop')} cancelText={t('cancel')}>
      <Button danger loading={mutation.isPending} disabled={!data.instance.managerOnline}>{t('maintenance.stop')}</Button>
    </Popconfirm>
    <Popconfirm title={t('deletion.instanceConfirm', { name: data.instance.displayName })} description={t('deletion.instanceEffect')}
      onConfirm={() => accessCommand('ADMIN', t('deletion.instance'), () => deleteInstance.mutate())} okText={t('deletion.confirm')} cancelText={t('cancel')}>
      <Button danger disabled={deleteInstance.isPending} loading={deleteInstance.isPending}>{t('deletion.instance')}</Button>
    </Popconfirm>
  </>;
  return <Card className="aw-content-card aw-runtime-detail" loading={detail.isLoading}>
    <div className="aw-runtime-detail-head">
      <PageHead title={<span className="aw-runtime-detail-title">
        <PageBackButton to="/runtimes" label={t('back')} />
        <span className="aw-runtime-detail-name">{data?.instance.displayName ?? t('title')}</span>
        {data && <Typography.Text type="secondary" copyable={{ text: id }}>{t('identity.runtime', { id })}</Typography.Text>}
        {data && <RuntimeStatus instance={data.instance} />}
      </span>} description={isMobile && data ? (
        <dl className="aw-runtime-summary">
          <dt>{t('fields.machine')}</dt>
          <dd>{data.instance.hostname || data.instance.os || t('notReported')}</dd>
          <dt>{t('fields.observedRelease')}</dt>
          <dd>{data.instance.observedRelease ?? t('notReported')}</dd>
          <dt>{t('fields.progress')}</dt>
          <dd>{t('revisionPair', { current: data.instance.observedRevision ?? t('notReported'), target: data.instance.desiredRevision ?? t('notReported') })}</dd>
        </dl>
      ) : undefined} actions={data && <Space wrap>
        <RuntimeConnectionInfo instance={data.instance} />
        {runtimeAwaitingConnection(data.instance) && <RuntimeOnboarding instance={data.instance} capability={contract.data?.bootstrap} />}
        {runtimeInstallationIncomplete(data.instance) && <RuntimeReinstallation id={id} buttonType="default" />}
        {!runtimeAwaitingConnection(data.instance) && !runtimeInstallationIncomplete(data.instance) && <RuntimeClientMaintenance instance={data.instance} />}
        {!isMobile && dangerActions}
        <DetailTopAction>
          <Dropdown trigger={['click']} menu={{ items: [{ key: 'history', label: t('maintenance.history') }, { key: 'info', label: t('maintenance.info') }], onClick: ({ key }) => { setOperationCursors(['0']); setPanel(key as 'history' | 'info'); } }}>
            <Button type={isMobile ? 'text' : 'default'} aria-label={t('maintenance.more')}
              icon={isMobile ? <AwStrokeIcon name="more" /> : undefined}>{!isMobile && t('maintenance.more')}</Button>
          </Dropdown>
        </DetailTopAction>
      </Space>} />
      {mutation.isPending && <Typography.Text type="secondary" role="status" className="aw-runtime-maintenance-progress">{t('maintenance.submitting')}</Typography.Text>}
      {activeOperation && <Typography.Text type="secondary" role="status" className="aw-runtime-maintenance-progress">{t('maintenance.currentProgress', { operation: operationLabel(activeOperation.operationType), phase: phaseLabel(activeOperation.phase) })}</Typography.Text>}
    </div>
    {detail.error && <Alert type="error" message={t('loadError')} action={<Button onClick={() => void detail.refetch()}>{t('refresh')}</Button>} />}
    {contract.error && <Alert type="error" message={t('loadError')} action={<Button onClick={() => void contract.refetch()}>{t('refresh')}</Button>} />}
    {data && <>
      {runtimeInstallationIncomplete(data.instance) && <Alert type="warning" showIcon message={t('reinstallation.incomplete')} />}
      {(data.previewOnly || data.instance.previewOnly) && <Alert type="info" showIcon message={t('preview.title')} description={t('preview.description')} style={{ marginBottom: 16 }} />}
      {isMobile && <DetailDock>
        {onlyBinding && supportsBindingConfig(onlyBinding) && <RuntimeBindingConfig key={onlyBinding.executorId} dock binding={onlyBinding} runtimeId={id} />}
        <Button type="primary" onClick={() => bindingHead.current?.scrollIntoView({ block: 'start' })}>{t('bindings.view')}</Button>
      </DetailDock>}
      <div ref={bindingHead} className="aw-runtime-binding-head">
        <h2 className="aw-runtime-binding-title">{t('execution.title')}</h2>
        <RuntimeExecutionAgentForm instance={data.instance} />
      </div>
      <TableCard flush>
      <Table rowKey="executorId" dataSource={data.bindings} pagination={false} scroll={{ x: 'max-content' }} columns={[
        { title: t('fields.name'), dataIndex: 'name' },
        { title: t('execution.person'), className: 'aw-mobile-meta', render: (_, row) => row.agentName ?? row.agentId },
        { title: t('execution.model'), className: 'aw-mobile-meta', render: (_, row) => row.providerId === 'qca' && row.model === 'auto' ? t('execution.cloudAutoModel') : row.model ?? t('notReported') },
        { title: t('execution.concurrency'), render: (_, row) => row.maxConcurrentDispatches ?? t('notReported') },
        { title: t('fields.provider'), className: 'aw-mobile-meta', render: (_, row) => row.providerId === 'qca' ? qcaProviderLabel(row.providerRegion, row.providerEndpointHost) : row.providerId },
        { title: t('fields.status'), key: 'status', render: (_, row) => {
          if (row.desiredState === 'NO_NEW_ASSIGNMENTS') return t('status.continuationOnly');
          if (!row.online) return t('status.offline');
          if (row.observedConfigVersion !== row.configVersion) return t('status.recovering');
          return t('status.configurationApplied');
        } },
        { title: t('fields.workerVersion'), width: 232, render: (_, row) => <Typography.Text className="aw-runtime-worker-version" ellipsis={{ tooltip: row.workerVersion }}>{row.workerVersion ?? t('notReported')}</Typography.Text> },
        { title: t('fields.progress'), render: (_, row) => `${row.observedConfigVersion ?? t('notReported')} / ${row.configVersion}` },
        { title: t('fields.actions'), className: 'aw-mobile-actions', render: (_, row) => <Space><RuntimeBindingConfig binding={row} runtimeId={id} /><Popconfirm title={t('deletion.bindingConfirm', { name: row.name })} description={t('deletion.bindingEffect')}
          onConfirm={() => accessCommand('ADMIN', t('deletion.binding'), () => deleteBinding.mutate(row.executorId))} okText={t('deletion.confirm')} cancelText={t('cancel')}>
          <Button type="link" danger disabled={deleteBinding.isPending && deleteBinding.variables === row.executorId} loading={deleteBinding.isPending && deleteBinding.variables === row.executorId}>{t('deletion.binding')}</Button>
        </Popconfirm></Space> },
      ]} />
      <div className="aw-runtime-pagination aw-runtime-detail-pagination"><Button size="small" disabled={bindingCursors.length === 1} onClick={() => setBindingCursors(v => v.slice(0, -1))}>{t('previous')}</Button><Button size="small" disabled={!data.nextBindingCursor} onClick={() => setBindingCursors(v => [...v, data.nextBindingCursor!])}>{t('next')}</Button></div>
      </TableCard>
      {isMobile && <div className="aw-runtime-danger">{dangerActions}</div>}
      {mutation.error && <Alert type="error" message={mutation.error.message || t('actionError')} />}
      {(deleteInstance.error || deleteBinding.error) && <Alert type="error" message={(deleteInstance.error || deleteBinding.error)?.message || t('actionError')} />}

      <Drawer title={t('maintenance.history')} open={panel === 'history'} onClose={() => setPanel(null)} width={640}>
        {history.error && <Alert type="error" message={t('loadError')} action={<Button onClick={() => void history.refetch()}>{t('refresh')}</Button>} />}
        <Table rowKey="requestId" loading={history.isLoading} dataSource={history.data?.operations ?? []} pagination={false} columns={[
          { title: t('fields.operation'), render: (_, row) => operationLabel(row.operationType) },
          { title: t('fields.status'), key: 'status', render: (_, row) => phaseLabel(row.phase) },
          { title: t('fields.desiredRelease'), className: 'aw-mobile-meta', dataIndex: 'targetRelease' },
        ]} />
        <div className="aw-runtime-pagination aw-runtime-detail-pagination"><Button size="small" disabled={operationCursors.length === 1} onClick={() => setOperationCursors(v => v.slice(0, -1))}>{t('previous')}</Button><Button size="small" disabled={!history.data?.nextOperationCursor} onClick={() => setOperationCursors(v => [...v, history.data!.nextOperationCursor!])}>{t('next')}</Button></div>
      </Drawer>
      <Drawer title={t('maintenance.info')} open={panel === 'info'} onClose={() => setPanel(null)} width={640}>
        <Descriptions column={isMobile ? 1 : undefined} style={{ marginTop: 16, overflowWrap: 'anywhere' }} items={[
          { key: 'installation', label: t('fields.installation'), children: data.instance.installationId },
          { key: 'observed', label: t('fields.observedRelease'), children: data.instance.observedRelease ?? t('notReported') },
          { key: 'desired', label: t('fields.desiredRelease'), children: data.instance.desiredRelease ?? t('notReported') },
          { key: 'revision', label: t('fields.progress'), children: `${data.instance.observedRevision} / ${data.instance.desiredRevision}` },
        ]} />
      </Drawer>

    </>}
  </Card>;
}
