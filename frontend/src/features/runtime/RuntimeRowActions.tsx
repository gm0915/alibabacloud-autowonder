import { useState } from 'react';
import { Button, Dropdown, Popconfirm, Space } from 'antd';
import { useTranslation } from 'react-i18next';
import { useAccessCommand } from '@/shared/auth/useAccessCommand';
import { runtimeAwaitingConnection, runtimeInstallationIncomplete, runtimeReady, type RuntimeSummary, type RuntimeBootstrapCapability } from './api';
import { RuntimeOnboarding } from './RuntimeOnboarding';
import { RuntimeClientMaintenance } from './RuntimeClientMaintenance';
import { RuntimeConnectionInfo } from './RuntimeConnectionInfo';
import { RuntimeReinstallation } from './RuntimeReinstallation';

export function RuntimeRowActions({ instance, capability, onDelete, deleting }: {
  instance: RuntimeSummary; capability?: RuntimeBootstrapCapability; onDelete: () => void; deleting: boolean;
}) {
  const { t } = useTranslation('runtime');
  const access = useAccessCommand();
  const [panel, setPanel] = useState<string | null>(null);
  const [confirmDelete, setConfirmDelete] = useState(false);
  const awaiting = runtimeAwaitingConnection(instance) && !instance.observedRelease && (!instance.observedRevision || /^0+$/.test(instance.observedRevision));
  const online = runtimeReady(instance);
  const incomplete = runtimeInstallationIncomplete(instance);
  const select = (key: string) => access('ADMIN', t('fields.actions'), () => {
    if (key === 'delete') setConfirmDelete(true); else setPanel(key);
  });
  const items = [
    ...(!online ? [{ key: 'info', label: t('connectionInfo.open') }] : []),
    ...(online ? [{ key: 'maintenance', label: t('clientMaintenance.open') }] : []),
    ...(!awaiting ? [{ key: 'reinstall', label: t('reinstallation.open') }] : []),
    { key: 'delete', label: t('deletion.instance'), danger: true, disabled: deleting },
  ];
  return <>
    <Space size="small" className="aw-runtime-actions">
      {awaiting ? <RuntimeOnboarding instance={instance} capability={capability} buttonType="link" /> :
        <Button type="link" onClick={() => select(incomplete ? 'reinstall' : online ? 'info' : 'maintenance')}>{t(incomplete ? 'reinstallation.open' : online ? 'connectionInfo.open' : 'clientMaintenance.open')}</Button>}
      <Popconfirm open={confirmDelete} onOpenChange={value => { if (!value) setConfirmDelete(false); }}
        title={t('deletion.instanceConfirm', { name: instance.displayName })} description={t('deletion.instanceEffect')}
        onConfirm={() => { setConfirmDelete(false); onDelete(); }} okText={t('deletion.confirm')} cancelText={t('cancel')}>
        <Dropdown trigger={['click']} menu={{ items, onClick: ({ key }) => select(key) }}>
          <Button type="link" loading={deleting} aria-label={t('maintenance.more')}>{t('maintenance.more')}</Button>
        </Dropdown>
      </Popconfirm>
    </Space>
    <RuntimeConnectionInfo instance={instance} open={panel === 'info'} onOpenChange={value => { if (!value) setPanel(null); }} />
    <RuntimeClientMaintenance instance={instance} open={panel === 'maintenance'} onOpenChange={value => { if (!value) setPanel(null); }} showReinstallation={false} />
    <RuntimeReinstallation id={instance.runtimeInstanceId} buttonType="link" open={panel === 'reinstall'} onOpenChange={value => { if (!value) setPanel(null); }} />
  </>;
}
