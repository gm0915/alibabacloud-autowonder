import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Alert, Form, Input, Modal, Typography } from 'antd';
import {
  beginSsoLogin,
  loginWithDirectoryCredentials,
  type SsoProvider,
} from './ssoApi';

export function EnterpriseDirectoryLoginDialog({
  provider,
  next,
  onClose,
}: {
  provider: SsoProvider | null;
  next?: string | null;
  onClose: () => void;
}) {
  const { t } = useTranslation(['identity', 'auth']);
  const [form] = Form.useForm<{ username: string; password: string }>();
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => {
    form.resetFields();
    setError(null);
  }, [provider, form]);
  return (
    <Modal
      open={provider != null}
      title={provider?.name ?? t('identity:credentials.title')}
      onCancel={onClose}
      onOk={() => form.submit()}
      confirmLoading={loading}
      okText={t('identity:credentials.submit')}
      cancelText={t('auth:passwordReset.cancel')}
      destroyOnClose
    >
      <Typography.Paragraph>
        {t('identity:credentials.hint')}
      </Typography.Paragraph>
      {error && (
        <Alert
          type="error"
          showIcon
          message={error}
          style={{ marginBottom: 16 }}
        />
      )}
      <Form
        form={form}
        layout="vertical"
        onFinish={async (values) => {
          if (!provider) return;
          setLoading(true);
          setError(null);
          try {
            const result = await loginWithDirectoryCredentials(
              provider.providerId,
              { ...values, next },
            );
            beginSsoLogin(result.redirectUrl);
          } catch (e) {
            setError(
              e instanceof Error ? e.message : t('identity:credentials.failed'),
            );
          } finally {
            form.setFieldValue('password', '');
            setLoading(false);
          }
        }}
      >
        <Form.Item
          name="username"
          label={t('auth:fields.username')}
          rules={[
            { required: true, message: t('auth:fields.usernameRequired') },
          ]}
        >
          <Input autoComplete="username" />
        </Form.Item>
        <Form.Item
          name="password"
          label={t('auth:fields.password')}
          rules={[
            { required: true, message: t('auth:fields.passwordRequired') },
          ]}
        >
          <Input.Password autoComplete="current-password" />
        </Form.Item>
      </Form>
    </Modal>
  );
}
