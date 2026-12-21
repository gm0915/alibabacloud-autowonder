import { useDisplayMode } from '@/shared/layout/DisplayModeProvider';
import { useConfirmDiscard, useMobileEditGuard } from '@/shared/ui/MobileDetail';
import { useRef, useState } from 'react';
import { Button, Form, Input, Modal, Space, Tag, message } from 'antd';
import { useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { useAccessCommand } from '@/shared/auth/useAccessCommand';
import { i18n } from '@/shared/i18n';
import { useLocalizedValidation } from '@/shared/i18n/useLocalizedValidation';
import { isValidRepoAccessToken } from './repoNameValidation';
import { updateRepo, type Repo } from './api';

/** Mounted only while open; credentials never become query or mutation-cache data. */
export function RepoAccessTokenModal({ repo, onClose }: { repo: Repo; onClose: () => void }) {
  const { t } = useTranslation('repo');
  const queryClient = useQueryClient();
  const runWithAccess = useAccessCommand();
  const [form] = Form.useForm<{ accessToken?: string }>();
  const [action, setAction] = useState<'keep' | 'replace' | 'clear'>('keep');
  const replacingToken = action === 'replace';
  const clearingToken = action === 'clear';
  const [saving, setSaving] = useState(false);
  const { isMobile } = useDisplayMode();
  const confirmDiscard = useConfirmDiscard();
  const [hasInput, setHasInput] = useState(false);
  const dirty = isMobile && (hasInput || clearingToken);
  useMobileEditGuard(dirty);
  const inFlight = useRef(false);
  useLocalizedValidation(form, true);
  const actionLabel = t(repo.hasAccessToken ? 'token.manageAction' : 'token.configureAction');

  const close = () => {
    if (inFlight.current) return;
    form.resetFields();
    onClose();
  };

  const save = () => runWithAccess('READ_WRITE', actionLabel, async () => {
    if (inFlight.current) return;
    const values = await form.validateFields().catch(() => null);
    if (!values || inFlight.current) return;
    const accessToken = clearingToken ? null : values.accessToken;
    if (accessToken === undefined || accessToken === '') {
      close();
      return;
    }
    inFlight.current = true;
    setSaving(true);
    let saved = false;
    try {
      await updateRepo(repo.id, { accessToken });
      void queryClient.invalidateQueries({ queryKey: ['repos'] });
      void queryClient.invalidateQueries({ queryKey: ['repo', String(repo.id)] });
      message.success(i18n.t('repo:feedback.repoSaved'));
      saved = true;
    } catch {
      // A backend or network diagnostic may echo request data. Never display it.
      message.error(i18n.t('repo:errors.save'));
    } finally {
      form.resetFields();
      setHasInput(false);
      inFlight.current = false;
      setSaving(false);
    }
    if (saved) onClose();
  });

  return <Modal className="aw-mobile-edit-modal" open title={actionLabel} onCancel={() => dirty ? confirmDiscard(close) : close()} onOk={save}
    okText={t('actions.save')} cancelText={t('actions.cancel')} confirmLoading={saving}
    cancelButtonProps={{ disabled: saving }} closable={!saving} maskClosable={!saving} keyboard={!saving}
    destroyOnHidden>
    <div style={{ marginBottom: 12, overflowWrap: 'anywhere' }}>{repo.name}</div>
    <Form form={form} layout="vertical" preserve={false} onValuesChange={(_, values) => setHasInput(Boolean(values.accessToken))}>
      <Form.Item label={t('token.label')} extra={t('token.help')}>
        {!repo.hasAccessToken || replacingToken ? <>
          <Form.Item name="accessToken" noStyle preserve={false} rules={[{
            validator: (_, value) => isValidRepoAccessToken(value)
              ? Promise.resolve() : Promise.reject(new Error(t('token.invalid'))),
          }, {
            validator: (_, value) => !value || /^https:\/\//i.test(repo.url.trim())
              ? Promise.resolve() : Promise.reject(new Error(t('token.httpsRequired'))),
          }]}>
            <Input.Password autoComplete="new-password" aria-label={t('token.label')} disabled={saving}
              placeholder={t(repo.hasAccessToken ? 'token.replacementPlaceholder' : 'token.placeholder')} />
          </Form.Item>
          {repo.hasAccessToken && <Button type="link" disabled={saving}
            onClick={() => { form.resetFields(); setHasInput(false); setAction('keep'); }}>{t('token.cancelReplacement')}</Button>}
        </> : clearingToken ? <Space wrap>
          <Tag color="warning">{t('token.pendingClear')}</Tag><span>{t('token.clearHelp')}</span>
          <Button type="link" disabled={saving} onClick={() => setAction('keep')}>{t('token.undo')}</Button>
        </Space> : <Space wrap>
          <Tag color="success">{t('token.configured')}</Tag>
          <Button type="link" disabled={saving} onClick={() => setAction('replace')}>{t('token.replace')}</Button>
          <Button type="link" danger disabled={saving} onClick={() => { form.resetFields(); setAction('clear'); }}>{t('token.clear')}</Button>
        </Space>}
      </Form.Item>
    </Form>
  </Modal>;
}
