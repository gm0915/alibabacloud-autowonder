import { useDisplayMode } from '@/shared/layout/DisplayModeProvider';
import { useConfirmDiscard, useMobileEditGuard } from '@/shared/ui/MobileDetail';
import { useEffect, useState } from 'react';
import { Select } from '@/shared/ui/AdaptiveSelect';
import { Alert, Button, Form, InputNumber, Modal, Typography, message } from 'antd';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { getExecutorLaunchConfig, getExecutorModelCatalog, getExecutorQcaModels, updateExecutorLaunchConfig } from '@/features/executor/api';
import { resolveQoderLaunchOptions, resolveQoderModelOptions } from '@/features/executor/qoderOptions';
import { useAccessCommand } from '@/shared/auth/useAccessCommand';
import { useAuthStore } from '@/shared/auth/store';
import type { RuntimeBinding } from './api';

export function supportsBindingConfig(binding: RuntimeBinding) {
  return ['qca', 'qoder', 'qodercn'].includes(binding.providerId);
}

export function RuntimeBindingConfig({ binding, runtimeId, dock }: { binding: RuntimeBinding; runtimeId: string; dock?: boolean }) {
  const { t } = useTranslation('runtime');
  const access = useAccessCommand();
  const [open, setOpen] = useState(false);
  if (!supportsBindingConfig(binding)) return null;
  return <>
    <Button type={dock ? 'default' : 'link'} onClick={() => access('ADMIN', t('execution.edit'), () => setOpen(true))}>{t('execution.edit')}</Button>
    {open && <BindingConfigEditor binding={binding} runtimeId={runtimeId} onClose={() => setOpen(false)} />}
  </>;
}

function BindingConfigEditor({ binding, runtimeId, onClose }: { binding: RuntimeBinding; runtimeId: string; onClose: () => void }) {
  const { t } = useTranslation(['runtime', 'executor']);
  const { isMobile } = useDisplayMode();
  const confirmDiscard = useConfirmDiscard();
  const [changed, setChanged] = useState(false);
  const dirty = isMobile && changed;
  useMobileEditGuard(dirty);
  const workspace = useAuthStore(s => s.currentWorkspace?.id);
  const client = useQueryClient();
  const access = useAccessCommand();
  const [form] = Form.useForm<{ model: string; maxConcurrentDispatches: number }>();
  const id = Number(binding.executorId);
  const cloud = binding.providerId === 'qca';
  const config = useQuery({ queryKey: ['runtime-binding-config', workspace, binding.executorId], queryFn: () => getExecutorLaunchConfig(id),
    gcTime: 0, retry: false, refetchOnWindowFocus: false });
  const models = useQuery({ queryKey: ['runtime-binding-models', workspace, binding.executorId, binding.providerId],
    queryFn: async () => cloud ? getExecutorQcaModels(id) : (await getExecutorModelCatalog(binding.providerId as 'qoder' | 'qodercn')).models,
    gcTime: 0, retry: false, refetchOnWindowFocus: false });
  useEffect(() => {
    if (config.data) form.setFieldsValue({ model: config.data.model ?? 'auto', maxConcurrentDispatches: config.data.maxConcurrentDispatches ?? 10 });
  }, [config.data, form]);
  let options = cloud
    ? [{ value: 'auto', label: t('execution.cloudAutoModel') }, ...(models.data ?? []).filter(m => m.id !== 'auto').map(m => ({ value: m.id, label: m.name }))]
    : resolveQoderModelOptions(models.data);
  // Keep the saved value visible even when a model has left the live catalog. Never silently replace it.
  if (config.data?.model && !options.some(o => o.value === config.data!.model)) options = [...options, { value: config.data.model, label: config.data.model }];
  const concurrency = Form.useWatch('maxConcurrentDispatches', form);
  const ceiling = config.data?.maxConcurrentDispatchesCeiling ?? null;
  const ceilingHint = ceiling != null && typeof concurrency === 'number' && concurrency > ceiling
    ? { ceiling, saved: concurrency } : null;
  const save = useMutation({ mutationFn: async (values: { model: string; maxConcurrentDispatches: number }) => {
    if (!config.data) throw new Error(t('loadError'));
    const previous = config.data;
    return updateExecutorLaunchConfig(id, { ...values, version: previous.version,
      ...(!cloud ? { memoryMode: previous.memoryMode, ...resolveQoderLaunchOptions(values.model, {
        reasoningEffort: previous.reasoningEffort ?? undefined, contextWindow: previous.contextWindow ?? undefined,
      }) } : {}),
    });
  }, onSuccess: () => {
    for (const queryKey of [['runtime', workspace, runtimeId], ['runtimes', workspace], ['executors'], ['agent-runtime-bindings', workspace]]) void client.invalidateQueries({ queryKey });
    void message.success(t('execution.configSaved'));
    onClose();
  } });
  const cancel = () => {
    if (save.isPending) return;
    if (dirty) confirmDiscard(onClose);
    else onClose();
  };
  return <Modal className="aw-mobile-edit-modal" open title={isMobile ? t('execution.edit') : t('execution.editTitle', { name: binding.name })} onCancel={cancel}
    closable={!save.isPending} maskClosable={!save.isPending} keyboard={!save.isPending}
    okText={t('execution.save')} cancelText={t('cancel')} confirmLoading={save.isPending}
    cancelButtonProps={{ disabled: save.isPending }} okButtonProps={{ disabled: !config.data || config.isFetching }}
    onOk={() => form.submit()}>
    {isMobile && <Typography.Paragraph strong style={{ overflowWrap: 'anywhere' }}>{binding.name}</Typography.Paragraph>}
    <Typography.Paragraph type="secondary">{t('execution.configApplyHelp')}</Typography.Paragraph>
    {config.error && <Alert type="error" message={config.error.message || t('loadError')} action={<Button onClick={() => void config.refetch()}>{t('refresh')}</Button>} />}
    {config.data && <Form form={form} layout="vertical" onValuesChange={() => setChanged(true)} disabled={save.isPending} onFinish={values => access('ADMIN', t('execution.save'), () => save.mutate(values))}>
      <Form.Item name="model" label={t('execution.model')} rules={[{ required: true, message: t('executor:required') }]}>
        <Select showSearch optionFilterProp="label" options={options} loading={models.isFetching} />
      </Form.Item>
      {models.error && <Alert type="warning" message={t('execution.editModelsError')} action={<Button onClick={() => void models.refetch()}>{t('refresh')}</Button>} />}
      <Form.Item name="maxConcurrentDispatches" label={t('execution.concurrency')} extra={t('execution.cloudConcurrencyHelp')}
        rules={[{ required: true, type: 'integer', min: 1, max: 9999, message: t('execution.concurrencyRange') }]}>
        <InputNumber min={1} max={9999} precision={0} />
      </Form.Item>
      {ceilingHint && <Alert type="warning" showIcon style={{ marginTop: 8 }} message={t('execution.concurrencyCeilingHint', ceilingHint)} />}
    </Form>}
    {save.error && <Alert type="error" message={save.error.message || t('actionError')} action={<Button disabled={save.isPending} onClick={() => { save.reset(); void config.refetch(); }}>{t('execution.reloadConfig')}</Button>} />}
  </Modal>;
}
