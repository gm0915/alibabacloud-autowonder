import { useRef, useState } from 'react';
import { Alert, Button, Descriptions, Modal, Space, Typography, message } from 'antd';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { useAccessCommand } from '@/shared/auth/useAccessCommand';
import { useAuthStore } from '@/shared/auth/store';
import { copyTextToClipboard } from '@/shared/lib/clipboard';
import { getRuntimeClientMaintenance, upgradeRuntimeClient, type RuntimeSummary } from './api';
import './RuntimeOnboarding.css';
import { RuntimeReinstallation } from './RuntimeReinstallation';

export function RuntimeClientMaintenance({ instance, buttonType = 'default', open: controlledOpen, onOpenChange, showReinstallation = true }: {
  instance: RuntimeSummary; buttonType?: 'default' | 'link'; open?: boolean; onOpenChange?: (open: boolean) => void; showReinstallation?: boolean;
}) {
  const { t } = useTranslation('runtime');
  const workspace = useAuthStore(s => s.currentWorkspace?.id);
  const access = useAccessCommand();
  const client = useQueryClient();
  const [localOpen, setLocalOpen] = useState(false);
  const open = controlledOpen ?? localOpen;
  const setOpen = (value: boolean) => { setLocalOpen(value); onOpenChange?.(value); };
  const id = instance.runtimeInstanceId;
  const scope = `${workspace}:${id}`;
  const request = useRef<{ scope: string; digest: string; id: string } | null>(null);
  const plan = useQuery({ queryKey: ['runtime-client-maintenance', workspace, id],
    queryFn: () => getRuntimeClientMaintenance(id), enabled: open, staleTime: 0,
    refetchInterval: query => query.state.data?.activeOperation ? 5000 : false });
  const upgrade = useMutation({ mutationFn: async () => {
    const value = plan.data;
    if (!value?.targetVersion || !value.targetDigest) throw new Error(t('clientMaintenance.noTarget'));
    if (!request.current || request.current.scope !== scope || request.current.digest !== value.targetDigest) {
      request.current = { scope, digest: value.targetDigest, id: crypto.randomUUID() };
    }
    return upgradeRuntimeClient(id, { requestId: request.current.id, targetRelease: value.targetVersion, targetDigest: value.targetDigest });
  }, onSuccess: () => {
    request.current = null;
    void client.invalidateQueries({ queryKey: ['runtime', workspace, id] });
    void client.invalidateQueries({ queryKey: ['runtimes', workspace] });
    void plan.refetch();
    void message.success(t('clientMaintenance.submitted'));
  } });
  const copyCommand = async () => {
    if (!plan.data?.command) return;
    try {
      if (await copyTextToClipboard(plan.data.command)) void message.success(t('connect.commandCopied'));
      else void message.error(t('onboarding.copyFailed'));
    }
    catch { void message.error(t('onboarding.copyFailed')); }
  };
  const value = plan.data;
  const canUpgrade = value?.action === 'UPGRADE' && !!value.targetVersion && !!value.targetDigest;
  const notices: Record<string, string> = {
    NO_NEWER_RELEASE: t('clientMaintenance.noNewer'), VERSION_UNKNOWN: t('clientMaintenance.versionUnknown'),
    RELEASE_UNAVAILABLE: t('clientMaintenance.releaseUnavailable'), OPERATION_ACTIVE: t('clientMaintenance.operationActive'),
    OS_UNSUPPORTED: t('clientMaintenance.manualUnsupported'),
  };
  const phases: Record<string, string> = { REQUESTED: t('maintenance.requested'), STAGING: t('maintenance.staging'), WAITING_FOR_IDLE: t('maintenance.waitingIdle'), DRAINING: t('maintenance.draining'), SWITCHING: t('maintenance.switching'), VERIFYING: t('maintenance.verifying'), WAITING_RESOURCE: t('maintenance.waitingResource'), COMMITTED: t('maintenance.completed'), FAILED: t('maintenance.failed'), ROLLED_BACK: t('maintenance.rolledBack') };
  const active = value?.activeOperation;
  const activeType = active?.operationType === 'UPGRADE' ? t('maintenance.upgrade') : active?.operationType === 'STOP' ? t('maintenance.stop') : active?.operationType;
  return <>
    {controlledOpen === undefined && <Button type={buttonType} onClick={() => access('ADMIN', t('clientMaintenance.open'), () => setOpen(true))}>{t('clientMaintenance.open')}</Button>}
    {showReinstallation && <RuntimeReinstallation key={scope} id={id} buttonType={buttonType} />}
    <Modal title={t('clientMaintenance.open')} open={open} onCancel={() => setOpen(false)} width={760} footer={<Button onClick={() => setOpen(false)}>{t('connect.close')}</Button>}>
      <Typography.Paragraph>{t('clientMaintenance.identityHint')}</Typography.Paragraph>
      <Typography.Paragraph>{t(value?.installationDirectory ? 'clientMaintenance.reportedDirectoryHint' : 'clientMaintenance.reconnectHint')}</Typography.Paragraph>
      {plan.isPending && <Typography.Paragraph role="status">{t('clientMaintenance.loading')}</Typography.Paragraph>}
      {plan.error && <Alert type="error" showIcon message={t('loadError')} action={<Button onClick={() => void plan.refetch()}>{t('refresh')}</Button>} />}
      {value && <>
        <Descriptions size="small" column={1} items={[
          { key: 'instance', label: t('connectionInfo.runtimeId'), children: value.runtimeInstanceId },
          { key: 'endpoint', label: t('clientMaintenance.endpoint'), children: <Typography.Text copyable={{ text: value.endpoint, tooltips: [t('clientMaintenance.copyAddress'), t('connect.commandCopied')] }}>{value.endpoint}</Typography.Text> },
          { key: 'directory', label: t('clientMaintenance.installationDirectory'), children: value.installationDirectory ? <Typography.Text style={{ overflowWrap: 'anywhere' }} copyable={{ text: value.installationDirectory, tooltips: [t('clientMaintenance.copyDirectory'), t('connect.commandCopied')] }}>{value.installationDirectory}</Typography.Text> : t('notReported') },
          { key: 'current', label: t('fields.observedRelease'), children: value.currentVersion ?? t('notReported') },
          { key: 'recommended', label: t('clientMaintenance.recommended'), children: value.recommendedVersion ?? t('notReported') },
          ...(value.targetVersion ? [{ key: 'target', label: t('fields.desiredRelease'), children: value.targetVersion }] : []),
        ]} />
        {value.reason && notices[value.reason] && <Typography.Paragraph type="secondary">{notices[value.reason]}</Typography.Paragraph>}
        {value.activeOperation && <Typography.Paragraph role="status">{t('clientMaintenance.activeOperation', { type: activeType, phase: phases[value.activeOperation.phase] ?? value.activeOperation.phase })}</Typography.Paragraph>}
        <Typography.Title level={5}>{t('clientMaintenance.commandTitle')}</Typography.Title>
        {value.command ? <>
          <Typography.Paragraph type="secondary">{t('clientMaintenance.commandHint')}</Typography.Paragraph>
          <pre className="aw-runtime-command" tabIndex={0}>{value.command}</pre>
          <Space wrap><Button type="primary" onClick={() => void copyCommand()}>{t('clientMaintenance.copyCommand')}</Button><Button loading={plan.isFetching} onClick={() => void plan.refetch()}>{t('refresh')}</Button></Space>
        </> : <Typography.Paragraph>{t('clientMaintenance.manualUnsupported')}</Typography.Paragraph>}
        {canUpgrade && <>
          <Typography.Title level={5}>{t('clientMaintenance.onlineTitle')}</Typography.Title>
          <Typography.Paragraph type="secondary">{value.managerOnline ? t('maintenance.upgradeConfirmDescription') : t('clientMaintenance.offlineHint')}</Typography.Paragraph>
          <Button disabled={!value.managerOnline || !!value.activeOperation || plan.isFetching} loading={upgrade.isPending}
            onClick={() => access('ADMIN', t('maintenance.upgrade'), () => upgrade.mutate())}>{t('maintenance.upgrade')}</Button>
        </>}
        {upgrade.error && <Alert type="error" message={upgrade.error.message || t('actionError')} />}
      </>}
    </Modal>
  </>;
}
