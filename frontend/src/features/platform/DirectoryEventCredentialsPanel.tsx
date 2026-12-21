import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  Alert,
  Button,
  Collapse,
  Form,
  Input,
  Popconfirm,
  Space,
  Tag,
  Typography,
} from 'antd';
import { saveDirectoryEventCredentials } from './enterpriseDirectoryApi';
export function DirectoryEventCredentialsPanel({
  sourceId,
  version,
  callbackUrl,
  configured,
  onChanged,
}: {
  sourceId: number;
  version: number;
  callbackUrl?: string;
  configured?: boolean;
  onChanged: () => Promise<void>;
}) {
  const { t } = useTranslation('identity');
  const [form] = Form.useForm<{ token: string; encryptKey: string }>();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const save = async (clear = false) => {
    setBusy(true);
    setError(null);
    try {
      const values = clear ? {} : await form.validateFields();
      await saveDirectoryEventCredentials(sourceId, {
        expectedVersion: version,
        ...values,
        ...(clear ? { clear: true } : {}),
      });
      form.resetFields();
      await onChanged();
    } catch (e) {
      setError(e instanceof Error ? e.message : t('error'));
    } finally {
      setBusy(false);
    }
  };
  return (
    <Collapse
      style={{ marginTop: 16 }}
      items={[
        {
          key: 'events',
          label: t('events.title'),
          children: (
            <>
              {callbackUrl && (
                <Typography.Paragraph copyable>
                  {callbackUrl}
                </Typography.Paragraph>
              )}
              <Typography.Paragraph>{t('events.hint')}</Typography.Paragraph>
              <Tag>
                {configured ? t('events.configured') : t('events.unconfigured')}
              </Tag>
              {error && <Alert type="error" message={error} />}
              <Form component={false} disabled={busy} form={form} layout="vertical">
                <Form.Item
                  name="token"
                  label={t('events.token')}
                  rules={[{ required: true, message: t('required') }]}
                >
                  <Input.Password autoComplete="new-password" />
                </Form.Item>
                <Form.Item
                  name="encryptKey"
                  label={t('events.encryptKey')}
                  rules={[{ required: true, message: t('required') }]}
                >
                  <Input.Password autoComplete="new-password" />
                </Form.Item>
              </Form>
              <Space wrap>
                <Button
                  loading={busy}
                  type="primary"
                  onClick={() => void save()}
                >
                  {t('save')}
                </Button>
                <Popconfirm
                  title={t('events.revokeConfirm')}
                  onConfirm={() => void save(true)}
                >
                  <Button danger disabled={!configured || busy}>
                    {t('events.revoke')}
                  </Button>
                </Popconfirm>
              </Space>
            </>
          ),
        },
      ]}
    />
  );
}
