import { formatDateTime } from '@/shared/i18n/format';
import { useLocalizedValidation } from '@/shared/i18n/useLocalizedValidation';
import { i18n } from '@/shared/i18n';
import { useTranslation } from 'react-i18next';
import { AwStrokeIcon } from '@/shared/ui/AwStrokeIcon';
import { useState } from 'react';
import { Select } from '@/shared/ui/AdaptiveSelect';
import { Alert, Button, Drawer, Form, Input, Popconfirm, Space, Tag, Tooltip, Typography, message } from 'antd';
import { Table } from '@/shared/theme/ThemedTable';
import { SectionCard } from '@/shared/ui/SectionCard';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { listAgents } from '@/features/agent/api';
import { useAccessCommand } from '@/shared/auth/useAccessCommand';
import { useAuthStore } from '@/shared/auth/store';
import { EllipsisText } from '@/shared/ui/EllipsisText';
import { GroupIdGuide } from '../GroupIdGuide';
import { GroupBindingDetailDrawer, type GroupBindingDetailModel } from '../GroupBindingDetailDrawer';
import {
  deleteWecomBinding,
  listWecomBindings,
  saveWecomBinding,
  type WecomBinding,
  type WecomBindingRequest,
} from './wecomApi';

const statusLabelKeys = new Map([['ENABLED', 'statusEnabled'], ['DISABLED', 'statusDisabled']] as const);

export function WecomBindingPanel({ platformReady = true }: { platformReady?: boolean }) {
  const { t } = useTranslation('integration');
  const runWithAccess = useAccessCommand();
  const isPlatformAdmin = useAuthStore((s) => s.user?.isAdmin === true);
  const client = useQueryClient();
  const [open, setOpen] = useState(false);
  const [record, setRecord] = useState<WecomBinding>();
  const [detail, setDetail] = useState<WecomBinding | null>(null);
  const [form] = Form.useForm<WecomBindingRequest>();
  useLocalizedValidation(form, open);
  const bindings = useQuery({ queryKey: ['wecom-bindings'], queryFn: listWecomBindings, refetchInterval: 15000 });
  const agents = useQuery({ queryKey: ['agents-for-binding'], queryFn: () => listAgents({ page: 1, size: 200 }) });
  const refresh = () => client.invalidateQueries({ queryKey: ['wecom-bindings'] });

  function showRecord(value: WecomBinding) {
    setRecord(value);
    form.resetFields();
    form.setFieldsValue({ groupId: value.groupId, agentId: value.agentId, status: value.status });
    setOpen(true);
  }
  const save = useMutation({
    mutationFn: (values: WecomBindingRequest) => saveWecomBinding(record?.id, {
      groupId: values.groupId,
      agentId: values.agentId,
      status: values.status,
      version: record?.version,
    }),
    onSuccess: () => {
      refresh();
      message.success(i18n.t('integration:wecomSaved'));
      setOpen(false);
      setDetail(null);
    },
    onError: async (error: Error, values: WecomBindingRequest) => {
      const submittedGroup = values.groupId?.trim();
      if (!record?.id && submittedGroup) {
        try {
          const rows = await listWecomBindings();
          const existing = rows.find((row) => row.groupId === submittedGroup);
          if (existing) {
            message.warning(i18n.t('integration:existingBindingOpened'));
            setOpen(false);
            setDetail(existing);
            return;
          }
        } catch {
          // The lookup failed too; keep the form and the original error visible.
        }
      }
      message.error(error.message || i18n.t('integration:saveFailed'));
    },
  });
  const remove = useMutation({
    mutationFn: deleteWecomBinding,
    onSuccess: () => {
      setDetail(null);
      refresh();
      message.success(i18n.t('integration:bindingDeleted'));
    },
    onError: (error: Error) => message.error(error.message || i18n.t('integration:deleteFailed')),
  });
  function edit(value?: WecomBinding) {
    runWithAccess('ADMIN', value ? t('editWecom') : t('newWecom'), () => {
      setDetail(null);
      if (value) {
        showRecord(value);
        return;
      }
      setRecord(undefined);
      form.resetFields();
      form.setFieldsValue({ status: 'ENABLED' });
      setOpen(true);
    });
  }
  function submit() {
    runWithAccess('ADMIN', t('saveWecom'), async () => {
      try {
        const values = await form.validateFields();
        save.mutate(values);
      } catch {
        // Form shows validation errors.
      }
    });
  }
  function agentLabel(id: number) {
    const agent = agents.data?.find((item) => item.id === id);
    return agent ? agent.name : `#${id}`;
  }
  function toDetailModel(value: WecomBinding): GroupBindingDetailModel {
    return {
      bindingMode: 'SHARED',
      groupId: value.groupId,
      agentLabel: agentLabel(value.agentId),
      robotIdentity: t('wecomBotManagedByPlatform'),
      transportLabel: value.transport === 'HTTP' ? t('wecomTransportHttp') : t('wecomTransportWebSocket'),
      enabled: value.status === 'ENABLED',
      diagnostics: [
        { label: t('lastProcessed'), value: value.lastSuccessAt ? formatDateTime(value.lastSuccessAt, { dateStyle: 'medium', timeStyle: 'medium' }) : t('noHistory') },
        { label: t('lastError'), value: value.lastError || t('notAvailable') },
      ],
    };
  }
  const newButton = (
    <Button type="primary" icon={<AwStrokeIcon name="plus" />} aria-label={t('newWecom')}
      disabled={!platformReady} onClick={() => edit()}>{t('newWecom')}</Button>
  );
  return <SectionCard className="integration-panel" title={t('wecomTitle')} extra={
    platformReady ? newButton
      : <Tooltip title={isPlatformAdmin ? t('platformNotReadyHint') : t('platformNotReadyContactAdmin')}><span>{newButton}</span></Tooltip>
  }>
    <Space direction="vertical" size={16} style={{ width: '100%' }}>
      <Alert type="info" showIcon message={t('wecomBot')} description={t('wecomDescription')} />
      {bindings.isError && <Alert type="error" message={t('wecomFailed')} description={(bindings.error as Error).message} action={<Button onClick={() => bindings.refetch()}>{t('retry')}</Button>} />}
      <Table<WecomBinding> rowKey="id" dataSource={bindings.data ?? []} loading={bindings.isLoading}
        locale={{ emptyText: t('wecomEmpty') }} scroll={{ x: 900 }} columns={[
          { title: t('groupIdOrMode'), key: 'group', width: 260, render: (_, row) => (
            <Space direction="vertical" size={2} style={{ minWidth: 0, maxWidth: '100%' }}>
              <EllipsisText tooltip={row.groupId} style={{ maxWidth: 250 }}>
                <Typography.Text code>{row.groupId}</Typography.Text>
              </EllipsisText>
              <Tag color="blue" style={{ marginInlineEnd: 0 }}>{t('sharedMode')}</Tag>
            </Space>
          ) },
          { title: t('agent'), dataIndex: 'agentId', width: 220, render: (id: number) => {
            const label = agentLabel(id);
            return <EllipsisText tooltip={label}>{label}</EllipsisText>;
          } },
          { title: t('status'), align: 'center', dataIndex: 'status', width: 100, render: (status: WecomBinding['status']) => {
            const key = statusLabelKeys.get(status);
            return <Tag color={status === 'ENABLED' ? 'green' : 'default'}>{key ? t(key) : status}</Tag>;
          } },
          { title: t('transport'), align: 'center', dataIndex: 'transport', width: 120,
            render: (value: string) => value === 'HTTP' ? t('wecomTransportHttp') : value },
          { title: t('actions'), align: 'center', key: 'actions', width: 180, fixed: 'right', render: (_, row) => <Space size={4}>
            <Button type="link" size="small" onClick={() => setDetail(row)}>{t('detail')}</Button>
            <Button type="link" size="small" onClick={() => edit(row)}>{t('edit')}</Button>
            <Popconfirm
              title={t('confirmDeleteBinding')}
              description={t('deleteHelp')}
              okText={t('deleteBinding')}
              cancelText={t('cancel')}
              okButtonProps={{ danger: true }}
              onConfirm={() => runWithAccess('ADMIN', t('deleteBinding'), () => remove.mutate(row.id))}
            >
              <Button type="link" size="small" danger>{t('delete')}</Button>
            </Popconfirm>
          </Space> },
        ]} />
      <Drawer closable={{ 'aria-label': t('close') }} title={record ? t('editWecom') : t('newWecom')} open={open} onClose={() => setOpen(false)} width={560}
        extra={<Button type="primary" aria-label={t('save')} loading={save.isPending} onClick={submit}>{t('save')}</Button>}>
        <Form form={form} layout="vertical">
          <Alert type="info" showIcon style={{ marginBottom: 16 }} message={t('wecomSharedBindingHint')} />
          <GroupIdGuide provider="WECOM" />
          <Form.Item name="groupId" label={t('groupChatGroupId')} rules={[{ required: true, whitespace: true, message: t('requiredGroupId') }]}>
            <Input placeholder={t('wecomGroupIdPlaceholder')} maxLength={256} />
          </Form.Item>
          <Form.Item name="agentId" label={t('linkedAgent')} rules={[{ required: true, message: t('selectAgent') }]}>
            <Select showSearch optionFilterProp="label" loading={agents.isLoading} options={(agents.data ?? []).map((a) => ({ label: a.name, value: a.id }))} />
          </Form.Item>
          <Form.Item name="status" label={t('bindingStatus')}><Select options={[{ label: t('enabled'), value: 'ENABLED' }, { label: t('disabled'), value: 'DISABLED' }]} /></Form.Item>
          {agents.isError && <Alert type="error" message={t('agentsFailed')} />}
        </Form>
        <Typography.Paragraph style={{ marginTop: 16 }}>{t('wecomSetup')}</Typography.Paragraph>
      </Drawer>
      <GroupBindingDetailDrawer
        open={detail !== null}
        model={detail ? toDetailModel(detail) : null}
        onClose={() => setDetail(null)}
        onEdit={() => { if (detail) edit(detail); }}
        onDelete={() => { if (detail) remove.mutate(detail.id); }}
        deleteLoading={remove.isPending}
      />
    </Space>
  </SectionCard>;
}
