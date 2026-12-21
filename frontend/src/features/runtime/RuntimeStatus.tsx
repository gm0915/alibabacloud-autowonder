import { Space, Tag, Tooltip, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { runtimeAwaitingConnection, runtimeReady, type RuntimeSummary } from './api';
export function RuntimeStatus({ instance }: { instance: RuntimeSummary }) {
  const { t } = useTranslation('runtime');
  const ready = runtimeReady(instance);
  const waiting = runtimeAwaitingConnection(instance);
  if (waiting) return <Tag color="blue">{t('connect.waiting')}</Tag>;
  const reasonLabels = {
    WAITING_RESOURCE: t('reasons.resource'), CAPACITY_EXHAUSTED: t('reasons.capacity'), CAPABILITY_MISSING: t('reasons.capability'),
    PROVISIONING_ERROR: t('reasons.provisioning'), REPAIR_REQUIRED: t('reasons.repair'), INVENTORY_UNAVAILABLE: t('reasons.inventory'),
    RESOURCE_INDEX_UNAVAILABLE: t('reasons.resourceRecovery'), UNKNOWN_OWNER: t('reasons.repair'), BOOT_RECORD_UNTRUSTED: t('reasons.repair'),
  };
  const reason = instance.reasonCode && Object.prototype.hasOwnProperty.call(reasonLabels, instance.reasonCode)
    ? reasonLabels[instance.reasonCode as keyof typeof reasonLabels] : null;
  const stageLabels = {
    MANAGER_READINESS: t('recoveryStages.readiness'), READINESS_BOOT_RECORD: t('recoveryStages.boot'), READINESS_PROXY: t('recoveryStages.proxy'),
    RESOURCE_CATALOG_REPAIR: t('recoveryStages.catalog'), PROXY_RESTORE: t('recoveryStages.proxyRestore'),
    WORKER_STOP_RECOVERY: t('recoveryStages.stop'), WORKER_START_RECOVERY: t('recoveryStages.start'), WORKER_STOP_VERIFY: t('recoveryStages.stop'),
    WORKER_SNAPSHOT: t('recoveryStages.snapshot'), WORKER_SNAPSHOT_VERIFY: t('recoveryStages.snapshot'),
    WORKER_UNIT_LIST: t('recoveryStages.identity'), WORKER_SNAPSHOT_IDENTITY: t('recoveryStages.identity'), WORKER_UNIT_VERIFY: t('recoveryStages.identity'), WORKER_PROCESS_VERIFY: t('recoveryStages.identity'),
    WORKER_OWNERSHIP: t('recoveryStages.ownership'), WORKER_OCCUPANCY: t('recoveryStages.resources'), RESOURCE_INVENTORY: t('recoveryStages.resources'),
    RECOVERY_PERSIST: t('recoveryStages.persist'), WORKER_ATTACH: t('recoveryStages.attach'),
  };
  const stage = instance.reasonStage && Object.prototype.hasOwnProperty.call(stageLabels, instance.reasonStage)
    ? stageLabels[instance.reasonStage as keyof typeof stageLabels] : null;
  const label = ready ? t('status.ready') : !instance.managerOnline ? t('status.detached') : t('status.connectedUnavailable');
  const hasDetails = !ready && !instance.managerOnline;
  const tag = <Tag color={ready ? 'green' : 'orange'} tabIndex={hasDetails ? 0 : undefined}>{label}</Tag>;
  const status = hasDetails ? <Tooltip trigger={['hover', 'focus']} title={<>
    {reason && <div>{reason}</div>}
    {!instance.managerOnline && <div>{t('status.continues')}</div>}
  </>}>{tag}</Tooltip> : tag;
  return <Space direction="vertical" size={2}>
    {status}
    {!ready && instance.managerOnline && <Typography.Text type="secondary">
      {stage || reason || t('reasons.pending')}
    </Typography.Text>}
  </Space>;
}
