import { useEffect, useRef, useState } from 'react';
import { Alert, Button, Checkbox, Modal, Space, Typography, message } from 'antd';
import { useTranslation } from 'react-i18next';
import { useAccessCommand } from '@/shared/auth/useAccessCommand';
import { copyTextToClipboard } from '@/shared/lib/clipboard';
import { detectRuntimeOs, RuntimeOsPicker } from './RuntimeOsPicker';
import { getRuntimeReinstallationCommand, type RuntimeBootstrapCommand, type RuntimeOs } from './api';
import './RuntimeOnboarding.css';

export function RuntimeReinstallation({ id, buttonType, open: controlledOpen, onOpenChange }: { id: string; buttonType: 'default' | 'link'; open?: boolean; onOpenChange?: (open: boolean) => void }) {
  const { t } = useTranslation('runtime');
  const access = useAccessCommand();
  const [localOpen, setLocalOpen] = useState(false);
  const open = controlledOpen ?? localOpen;
  const setOpen = (value: boolean) => { setLocalOpen(value); onOpenChange?.(value); };
  const [os, setOs] = useState<RuntimeOs>(detectRuntimeOs);
  const [useOriginalDirectory, setUseOriginalDirectory] = useState(true);
  const [command, setCommand] = useState<RuntimeBootstrapCommand | null>(null);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState(false);
  const [now, setNow] = useState(Date.now);
  const sequence = useRef(0);
  useEffect(() => { if (!open) return; const timer = setInterval(() => setNow(Date.now()), 1000); return () => clearInterval(timer); }, [open]);
  useEffect(() => () => { sequence.current++; }, []);
  const close = () => { sequence.current++; setOpen(false); setCommand(null); setError(false); setPending(false); };
  const generate = async () => {
    const current = ++sequence.current;
    setPending(true); setError(false); setCommand(null);
    try {
      const value = await getRuntimeReinstallationCommand(id, { requestId: crypto.randomUUID(), os, useOriginalDirectory });
      if (current === sequence.current) setCommand(value);
    } catch { if (current === sequence.current) setError(true); }
    finally { if (current === sequence.current) setPending(false); }
  };
  const expired = !!command?.expiresAt && Date.parse(command.expiresAt) <= now;
  const copy = async () => {
    if (!command?.command || expired) return;
    try { if (await copyTextToClipboard(command.command)) void message.success(t('connect.commandCopied')); else void message.error(t('onboarding.copyFailed')); }
    catch { void message.error(t('onboarding.copyFailed')); }
  };
  return <>
    {controlledOpen === undefined && <Button type={buttonType} onClick={() => access('ADMIN', t('reinstallation.open'), () => setOpen(true))}>{t('reinstallation.open')}</Button>}
    <Modal open={open} title={t('reinstallation.open')} onCancel={close} maskClosable={false} width={760}
      footer={<Button onClick={close}>{t('connect.close')}</Button>}>
      <Typography.Paragraph><Typography.Text copyable={{ text: id }}>{t('identity.runtime', { id })}</Typography.Text></Typography.Paragraph>
      <Typography.Paragraph>{t('reinstallation.description')}</Typography.Paragraph>
      <Typography.Paragraph type="secondary">{t('reinstallation.takeover')}</Typography.Paragraph>
      <Typography.Paragraph>{t('reinstallation.versionHint')}</Typography.Paragraph>
      <Checkbox checked={useOriginalDirectory} disabled={pending} onChange={event => {
        sequence.current++; setUseOriginalDirectory(event.target.checked); setCommand(null); setError(false);
      }}>{t('reinstallation.reuseDirectory')}</Checkbox>
      {!useOriginalDirectory && <Typography.Paragraph type="secondary">{t('reinstallation.newMachineHint')}</Typography.Paragraph>}
      <RuntimeOsPicker value={os} onChange={value => { sequence.current++; setOs(value); setCommand(null); setPending(false); }} disabled={pending} />
      {command?.installationDirectory && <Typography.Paragraph>
        {t('clientMaintenance.installationDirectory')}<br /><Typography.Text copyable={{ text: command.installationDirectory, tooltips: [t('clientMaintenance.copyDirectory'), t('connect.commandCopied')] }} style={{ overflowWrap: 'anywhere' }}>{command.installationDirectory}</Typography.Text>
      </Typography.Paragraph>}
      {command && useOriginalDirectory && <Alert type={command.installationDirectory ? 'info' : 'warning'} showIcon
        message={t(command.installationDirectory ? 'reinstallation.reportedDirectoryHint' : 'reinstallation.missingDirectoryHint')} />}
      {command?.recommendedVersion && <Typography.Paragraph>{t('fields.desiredRelease')} {command.recommendedVersion}</Typography.Paragraph>}
      {command?.command && <pre className="aw-runtime-command" tabIndex={0}>{command.command}</pre>}
      <Space wrap>
        <Button type="primary" loading={pending} onClick={() => void generate()}>{t(command ? 'connect.regenerate' : 'reinstallation.generate')}</Button>
        {command && <Button disabled={expired || !command.executable} onClick={() => void copy()}>{t('reinstallation.copy')}</Button>}
      </Space>
      {command && <Typography.Paragraph type="secondary">{t('reinstallation.expiry')}</Typography.Paragraph>}
      {expired && <Alert type="warning" message={t('connect.expired')} />}
      {error && <Alert type="error" message={t('reinstallation.failed')} />}
    </Modal>
  </>;
}
