import { useState } from 'react';
import { Button, Descriptions, Drawer, Typography } from 'antd';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { useAccessCommand } from '@/shared/auth/useAccessCommand';
import { formatDateTime } from '@/shared/i18n/format';
import { BRANDING_QUERY_KEY, DEFAULT_BRANDING, getPublicBranding } from '@/features/platform/brandingApi';
import { resolvePlatformBaseUrl } from '@/features/platform/platformBaseUrl';
import type { RuntimeSummary } from './api';
import './RuntimeConnectionInfo.css';

function displayAddress(value: string): string | null {
  try {
    const url = new URL(value);
    if (!['http:', 'https:'].includes(url.protocol) || !url.hostname) return null;
    return `${url.origin}${url.pathname.replace(/\/+$/, '')}`;
  } catch { return null; }
}

export function RuntimeConnectionInfo({ instance, buttonType = 'default', open: controlledOpen, onOpenChange }: {
  instance: RuntimeSummary;
  buttonType?: 'default' | 'link'; open?: boolean; onOpenChange?: (open: boolean) => void;
}) {
  const { t } = useTranslation('runtime');
  const access = useAccessCommand();
  const [localOpen, setLocalOpen] = useState(false);
  const open = controlledOpen ?? localOpen;
  const setOpen = (value: boolean) => { setLocalOpen(value); onOpenChange?.(value); };
  const branding = useQuery({ queryKey: BRANDING_QUERY_KEY, queryFn: getPublicBranding, enabled: open, staleTime: 60_000, retry: false });
  const currentAddress = displayAddress(window.location.origin);
  const domain = branding.data?.domain?.trim();
  const mcpBase = branding.data?.mcpBaseUrl?.trim();
  const hasDomain = !!domain && domain !== DEFAULT_BRANDING.domain;
  const hasConfiguredSource = hasDomain || !!(mcpBase?.endsWith('/api/mcp') && mcpBase.length > '/api/mcp'.length);
  const configuredAddress = hasConfiguredSource && branding.data ? displayAddress(resolvePlatformBaseUrl(branding.data)) : null;
  const addressSettled = !branding.isError && !branding.isPending && !branding.isFetching;
  const addressNotice = branding.isError ? t('connectionInfo.addressFailed')
    : branding.isPending || branding.isFetching ? t('connectionInfo.addressLoading')
    : !hasConfiguredSource ? (hasDomain || mcpBase ? t('connectionInfo.addressInvalid') : t('connectionInfo.addressMissing'))
    : !configuredAddress ? t('connectionInfo.addressInvalid')
    : configuredAddress === currentAddress ? t('connectionInfo.addressSame') : t('connectionInfo.addressDifferent');
  const stopped = instance.lifecycleState === 'STOPPED';
  return <>
    {controlledOpen === undefined && <Button type={buttonType} onClick={() => access('ADMIN', t('connectionInfo.open'), () => setOpen(true))}>{t('connectionInfo.open')}</Button>}
    <Drawer title={t('connectionInfo.open')} open={open} onClose={() => setOpen(false)} width={560}
      footer={<Button onClick={() => setOpen(false)}>{t('connect.close')}</Button>}>
      <div className="aw-runtime-connection-installation">
        <Typography.Text type="secondary">{t('fields.installation')}</Typography.Text>
        <Typography.Text code className="aw-runtime-connection-value">{instance.installationId}</Typography.Text>
      </div>
      <Typography.Paragraph type="secondary">{t('connectionInfo.endpointHint')}</Typography.Paragraph>
      <Descriptions size="small" column={1} items={[
        { key: 'currentAddress', label: t('connectionInfo.currentAddress'), children: <span className="aw-runtime-connection-value">{currentAddress ?? t('notReported')}</span> },
        ...(addressSettled && configuredAddress && configuredAddress !== currentAddress ? [{ key: 'configuredAddress', label: t('connectionInfo.configuredAddress'), children: <span className="aw-runtime-connection-value">{configuredAddress}</span> }] : []),
        { key: 'runtime', label: t('connectionInfo.runtimeId'), children: instance.runtimeInstanceId },
        { key: 'name', label: t('fields.name'), children: instance.displayName },
        { key: 'machine', label: t('fields.machine'), children: instance.hostname ?? t('notReported') },
        { key: 'os', label: t('connect.os'), children: instance.os ? t(`connect.${instance.os}`) : t('notReported') },
        { key: 'release', label: t('fields.observedRelease'), children: instance.observedRelease ?? t('notReported') },
        { key: 'lastSeen', label: t('connectionInfo.lastReported'), children: instance.lastSeen ? formatDateTime(instance.lastSeen) : t('notReported') },
      ]} />
      <Typography.Paragraph type="secondary" className="aw-runtime-connection-address-note">{addressNotice}</Typography.Paragraph>
      <Typography.Title level={5}>{t('connectionInfo.guideTitle')}</Typography.Title>
      {stopped && <Typography.Paragraph>{t('connectionInfo.stoppedHint')}</Typography.Paragraph>}
      <ul className="aw-runtime-connection-guide">
        <li>{t('connectionInfo.checkManager')}</li>
        <li>{t('connectionInfo.refreshHint')}</li>
        <li>{t('connectionInfo.supportHint')}</li>
      </ul>
      {!stopped && !instance.managerOnline && <Typography.Paragraph type="secondary">{t('status.continues')}</Typography.Paragraph>}
    </Drawer>
  </>;
}
