import { Alert, Button, Card } from 'antd';
import { useQuery, useMutation, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { useAccessCommand } from '@/shared/auth/useAccessCommand';
import { useAuthStore } from '@/shared/auth/store';
import { listExecutors } from '@/features/executor/api';
import { usePendingBinding, clearPendingBinding } from './pendingBinding';
import { createRuntimeBinding } from './api';
interface AgentRuntimePanelProps { agentId: number; }
export function AgentRuntimePanel(props: AgentRuntimePanelProps) {
  const workspace = useAuthStore(s => s.currentWorkspace?.id);
  return <AgentRuntimePanelBody key={`${workspace}:${props.agentId ?? 'new'}`} {...props} />;
}
function AgentRuntimePanelBody({ agentId }: AgentRuntimePanelProps) {
  const { t } = useTranslation('runtime');
  const navigate = useNavigate();
  const accessCommand = useAccessCommand();
  const workspace = useAuthStore(s => s.currentWorkspace?.id);
  const admin = useAuthStore(s => s.accessLevel) === 'ADMIN';
  const client = useQueryClient();
  const pendingQuery = usePendingBinding(agentId);
  const pending = pendingQuery.data;
  const bindings = useQuery({ queryKey: ['agent-runtime-bindings', workspace, agentId], queryFn: () => listExecutors(agentId), enabled: admin && !!agentId });
  const retry = useMutation({ mutationFn: () => createRuntimeBinding(pending!.runtimeId, pending!.requestId, pending!.agentId, pending!.executor),
    onSuccess: () => { if (pending) clearPendingBinding(client, pending); void client.invalidateQueries({ queryKey: ['agent-runtime-bindings', workspace, agentId] }); } });
  const managedBindings = bindings.data?.filter(row => row.managementMode === 'managed');
  return <Card size="small" title={t('execution.title')} style={{ marginBottom: 16 }}>
    <p>{t('execution.personOverview')}</p>
    {admin && <>
      {managedBindings?.map(row => <div key={row.id}><Button type="link" onClick={() => navigate(`/runtimes/${row.runtimeInstanceId}`)}>{row.name}</Button> {t('bindings.bindingSummary', { provider: row.providerId === 'qca' ? t('providers.qca') : row.providerId, state: row.desiredState === 'NO_NEW_ASSIGNMENTS' ? t('status.continuationOnly') : row.status === 'ONLINE' ? t('status.online') : t('status.offline') })}</div>)}
      {pending && <Alert type="warning" showIcon message={t('bindings.retryPending')}
        description={t('bindings.retryDescription', { name: pending.executor.name, runtime: pending.runtimeId })}
        action={<Button loading={retry.isPending} onClick={() => accessCommand('ADMIN', t('bindings.retryOriginal'), () => retry.mutate())}>{t('bindings.retryOriginal')}</Button>} />}
      <Button onClick={() => navigate('/runtimes')}>{t('execution.manageRuntimes')}</Button>
      {(bindings.error || retry.error) && <Alert type="error" message={t('actionError')} />}
    </>}
  </Card>;
}
