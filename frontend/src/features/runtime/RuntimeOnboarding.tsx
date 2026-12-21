import { useEffect, useRef, useState } from 'react';
import { Alert, Button, Form, Input, Modal, Space, Steps, Typography, message } from 'antd';
import { useMutation, useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { useAccessCommand } from '@/shared/auth/useAccessCommand';
import { useAuthStore } from '@/shared/auth/store';
import { ApiError } from '@/shared/types/common';
import { detectRuntimeOs, RuntimeOsPicker } from './RuntimeOsPicker';
import { copyTextToClipboard } from '@/shared/lib/clipboard';
import { createRuntimeBootstrap, getRuntimeBootstrapCommand, getRuntime, runtimeReady, type RuntimeBootstrapCapability, type RuntimeBootstrapCommand, type RuntimeOs, type RuntimeSummary } from './api';
import './RuntimeOnboarding.css';
import { useRuntimeRefresh } from './useRuntimeRefresh';
import { RuntimeReinstallation } from './RuntimeReinstallation';

export function RuntimeOnboarding({ capability, onPrepared, instance, buttonType }: {
  capability?: RuntimeBootstrapCapability;
  onPrepared?: () => void;
  instance?: RuntimeSummary;
  buttonType?: 'primary' | 'default' | 'link';
}) {
  const { t } = useTranslation('runtime');
  const access = useAccessCommand();
  const workspace = useAuthStore(s => s.currentWorkspace?.id);
  const [now, setNow] = useState(Date.now);
  const [open, setOpen] = useState(false);
  useEffect(() => { if (!open) return; const timer = setInterval(() => setNow(Date.now()), 1000); return () => clearInterval(timer); }, [open]);
  const [form] = Form.useForm<{ displayName: string }>();
  const [os, setOs] = useState<RuntimeOs>(detectRuntimeOs);
  const [bundle, setBundle] = useState<RuntimeBootstrapCommand | null>(null);
  const [copyError, setCopyError] = useState(false);
  const pending = useRef<{ payload: string; id: string }>();
  const commandSequence = useRef(0);
  const available = capability?.available && capability.supportedOs.includes(os);
  const mutation = useMutation({ mutationFn: async ({ name, targetOs }: { name: string; targetOs: RuntimeOs }) => {
    const payload = JSON.stringify([name, targetOs]);
    if (pending.current?.payload !== payload) pending.current = { payload, id: crypto.randomUUID() };
    return createRuntimeBootstrap({ requestId: pending.current.id, displayName: name, os: targetOs });
  }, onSuccess: result => { setBundle(result); onPrepared?.(); } });
  const changeCommand = useMutation({ mutationFn: async ({ targetOs, sequence }: { targetOs: RuntimeOs; sequence: number }) => ({
    result: await getRuntimeBootstrapCommand(instance?.runtimeInstanceId ?? bundle!.runtimeInstanceId, { requestId: crypto.randomUUID(), os: targetOs }), sequence,
  }), onSuccess: ({ result, sequence }) => { if (sequence === commandSequence.current) setBundle(result); } });
  const selectOs = (value: RuntimeOs) => {
    if (changeCommand.isPending) return;
    setOs(value); setCopyError(false);
    if ((bundle || instance) && capability?.available && capability.supportedOs.includes(value)) changeCommand.mutate({ targetOs: value, sequence: ++commandSequence.current });
  };
  const close = () => { setOpen(false); setBundle(null); pending.current = undefined; commandSequence.current++; mutation.reset(); changeCommand.reset(); form.resetFields(); setCopyError(false); };
  const openDialog = () => {
    setNow(Date.now()); setOpen(true);
    if (instance) {
      const targetOs = instance.os ?? os;
      setOs(targetOs);
      if (capability?.available && capability.supportedOs.includes(targetOs)) changeCommand.mutate({ targetOs, sequence: ++commandSequence.current });
    }
  };
  const polling = useRuntimeRefresh(open && !!bundle);
  const status = useQuery({ queryKey: ['runtime-onboarding-status', workspace, bundle?.runtimeInstanceId], queryFn: () => getRuntime(bundle!.runtimeInstanceId), enabled: open && !!bundle,
    refetchInterval: query => polling(!!query.state.data && runtimeReady(query.state.data.instance)) });
  const online = !!status.data && runtimeReady(status.data.instance);
  const connected = !!status.data?.instance.managerOnline;
  const visible = !changeCommand.isError && bundle?.os === os ? bundle : null;
  const expired = !!visible?.expiresAt && Date.parse(visible.expiresAt) <= now;
  const canCopy = !expired && visible?.executable && !visible.previewOnly && !!visible.command && !changeCommand.isPending;
  const busy = mutation.isPending || changeCommand.isPending;
  const recovery = changeCommand.error instanceof ApiError ? changeCommand.error.data : null;
  const initializeConnection = !!recovery && typeof recovery === 'object'
    && 'recoveryAction' in recovery && recovery.recoveryAction === 'INITIALIZE_CONNECTION';
  return <>
    <Button type={buttonType ?? (instance ? 'default' : 'primary')} disabled={!!instance && !capability} onClick={() => access('ADMIN', instance ? t('connect.startupCommand') : t('connect.create'), openDialog)}>{instance ? t('connect.startupCommand') : t('connect.create')}</Button>
    <Modal title={instance ? t('connect.startupCommand') : t('connect.create')} open={open} onCancel={close} maskClosable={false} width={680}
      closable={!busy} keyboard={!busy}
      footer={<Button disabled={busy} onClick={close}>{t('connect.close')}</Button>}>
      <Steps size="small" current={instance ? (online ? 1 : 0) : online ? 2 : bundle ? 1 : 0} style={{ marginBottom: 24 }} items={[...(!instance ? [{ title: t('connect.stepCreate') }] : []), { title: t('connect.stepCommand') }, { title: t('connect.stepOnline') }]} />
      {capability?.previewOnly && <Alert showIcon type="info" message={t('preview.title')} description={t('preview.description')} style={{ marginBottom: 16 }} />}
      {!bundle && !instance && <Form form={form} layout="vertical" onFinish={({ displayName }) => access('ADMIN', t('connect.create'), () => mutation.mutate({ name: displayName.trim(), targetOs: os }))}>
        <Form.Item name="displayName" label={t('fields.name')} rules={[{ required: true, whitespace: true, message: t('onboarding.required') }]}><Input disabled={mutation.isPending || mutation.isError} maxLength={128} placeholder={t('connect.namePlaceholder')} /></Form.Item>
        <Form.Item label={t('connect.os')}><RuntimeOsPicker value={os} onChange={selectOs} disabled={mutation.isPending || mutation.isError} /></Form.Item>
        <Typography.Paragraph type="secondary">{t('connect.description')}</Typography.Paragraph>
        {mutation.isError && <Alert type="info" message={t('connect.retryOriginal')} style={{ marginBottom: 16 }} />}
        {!available && <Alert type="info" showIcon message={t('connect.unavailable')} style={{ marginBottom: 16 }} />}
        <Button type="primary" htmlType="submit" disabled={!available} loading={mutation.isPending}>{t('connect.create')}</Button>
      </Form>}
      {(bundle || instance) && <>
        <Typography.Title level={5}>{instance?.displayName ?? bundle!.displayName}</Typography.Title>
        <Typography.Paragraph><Typography.Text copyable={{ text: instance?.runtimeInstanceId ?? bundle!.runtimeInstanceId }}>{t('identity.runtime', { id: instance?.runtimeInstanceId ?? bundle!.runtimeInstanceId })}</Typography.Text></Typography.Paragraph>
        {instance && <Typography.Paragraph type="secondary">{t('connect.existingHint')}</Typography.Paragraph>}
        <Typography.Paragraph>{t('connect.runHint')}</Typography.Paragraph>
        <RuntimeOsPicker value={os} onChange={selectOs} disabled={changeCommand.isPending} />
        {visible?.recommendedVersion && <Typography.Paragraph>{t('fields.desiredRelease')} {visible.recommendedVersion}</Typography.Paragraph>}
        <pre className="aw-runtime-command">{changeCommand.isPending ? t('connect.loadingCommand') : changeCommand.isError ? t('connect.commandFailed') : visible?.command ?? t('connect.unavailable')}</pre>
        <Space wrap><Button disabled={!canCopy} type="primary" onClick={() => { if (canCopy) void copyTextToClipboard(visible!.command!).then(ok => { setCopyError(!ok); if (ok) message.success(t('connect.commandCopied')); }); }}>{t('connect.copy')}</Button>
          <Button disabled={changeCommand.isPending || !available} onClick={() => changeCommand.mutate({ targetOs: os, sequence: ++commandSequence.current })}>{t('connect.regenerate')}</Button>
          {!instance && <Link to={`/runtimes/${bundle!.runtimeInstanceId}`} onClick={close}>{t('connect.viewRuntime')}</Link>}</Space>
        {open && instance && changeCommand.isError && <Typography.Paragraph style={{ marginTop: 12 }}>
          {initializeConnection ? <RuntimeReinstallation id={instance.runtimeInstanceId} buttonType="link" />
            : <Link to={`/runtimes/${instance.runtimeInstanceId}`} onClick={close}>{t('connect.viewRuntime')}</Link>}
        </Typography.Paragraph>}
        {expired && <Alert type="warning" message={t('connect.expired')} />}
        {status.error && <Alert type="error" message={t('loadError')} />}
        {visible?.previewOnly && <Typography.Paragraph type="secondary" style={{ marginTop: 12 }}>{t('preview.command')}</Typography.Paragraph>}
        {!changeCommand.isError && <Alert style={{ marginTop: 16 }} type="info" showIcon message={online ? t('connect.online') : connected ? t('connect.connected') : t('connect.waiting')} description={online ? t('connect.onlineHelp') : connected ? t('connect.connectedHelp') : t('connect.waitingHelp')} />}
      </>}
      {(mutation.error || changeCommand.error) && <Alert style={{ marginTop: 16 }} type="error" message={(mutation.error ?? changeCommand.error)?.message || t('actionError')} />}
      {copyError && <Alert type="error" message={t('onboarding.copyFailed')} />}
    </Modal>
  </>;
}
