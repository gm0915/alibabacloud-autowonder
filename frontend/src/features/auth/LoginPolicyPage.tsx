import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Select } from '@/shared/ui/AdaptiveSelect';
import { Alert, Button, Card, Switch, Typography, message } from 'antd';
import { ArrowLeftOutlined } from '@ant-design/icons';
import { useMutation, useQuery } from '@tanstack/react-query';
import { Link } from 'react-router-dom';
import { PlatformShell } from '@/shared/ui/PlatformShell';
import { WorkspacePageHeader } from '@/app/WorkspacePageHeader';
import { SSO_PROVIDERS_QUERY_KEY, fetchSsoProviders } from './ssoApi';
import {
  LOGIN_POLICY_QUERY_KEY,
  fetchLoginPolicyConfig,
  updateLoginPolicyConfig,
  type LoginPolicyConfig,
} from './loginPolicyApi';
import './loginPolicy.css';

const { Text, Title } = Typography;

interface LoginPolicyDraft {
  registrationEnabled: boolean;
  version?: number;
  allowPasswordLogin: boolean;
  autoRedirectEnabled: boolean;
  defaultProviderId: number | null;
}

function toDraft(config: LoginPolicyConfig): LoginPolicyDraft {
  return {
    version: config.version,
    registrationEnabled: config.registrationEnabled === true,
    allowPasswordLogin: config.allowPasswordLogin === true,
    autoRedirectEnabled: config.autoRedirectEnabled === true,
    defaultProviderId: config.defaultProviderId ?? null,
  };
}

/** 登录与注册策略：四字段固定顺序，保存成功以服务端回读为准，失败保留草稿。 */
export function LoginPolicyPage() {
  const { t } = useTranslation('auth');
  const [draft, setDraft] = useState<LoginPolicyDraft | null>(null);
  const configQuery = useQuery({
    queryKey: LOGIN_POLICY_QUERY_KEY,
    queryFn: fetchLoginPolicyConfig,
    retry: false,
  });
  const providersQuery = useQuery({
    queryKey: SSO_PROVIDERS_QUERY_KEY,
    queryFn: fetchSsoProviders,
    retry: false,
  });
  const providers = providersQuery.data ?? [];
  const providerOptions = providers.filter(provider => provider.protocol !== 'LDAP' && provider.protocol !== 'AD').map((provider) => ({
    value: provider.providerId,
    label: providers.filter(item=>item.name===provider.name).length>1 ? t('loginPolicy.connectionOption',{name:provider.name,protocol:provider.protocol,id:provider.providerId}) : provider.name,
  }));

  useEffect(() => {
    if (configQuery.data) setDraft(toDraft(configQuery.data));
  }, [configQuery.data]);

  const saveMutation = useMutation({
    mutationFn: (current: LoginPolicyDraft) => updateLoginPolicyConfig({
      expectedVersion: current.version,
      registrationEnabled: current.registrationEnabled,
      allowPasswordLogin: current.allowPasswordLogin,
      autoRedirectEnabled: current.autoRedirectEnabled,
      // 未选择连接时显式清空，避免把旧默认连接留在后端。
      ...(current.defaultProviderId == null
        ? { clearDefaultProvider: true }
        : { defaultProviderId: current.defaultProviderId }),
    }),
    onSuccess: async () => {
      const result = await configQuery.refetch();
      if (result.isError) message.error(t('loginPolicy.saveFailed'));
      else message.success(t('loginPolicy.saveSuccess'));
    },
    onError: () => {
      // 保存失败不改写 draft：用户本次的修改仍然保留在界面上。
      message.error(t('loginPolicy.saveFailed'));
    },
  });

  return (
    <PlatformShell topbar={<WorkspacePageHeader />}>
      <div className="auth-login-policy">
        <Card variant="outlined">
          <Title level={3} className="auth-login-policy-title">{t('loginPolicy.title')}</Title>
          <div className="auth-login-policy-section-head"><Text type="secondary">{t('loginPolicy.section')}</Text>
            <Link className="auth-login-policy-back" to="/workspaces/branding?tab=enterprise-sso"><ArrowLeftOutlined aria-hidden="true"/>{t('loginPolicy.back')}</Link>
          </div>
          {configQuery.isError && (
            <Alert
              type="error"
              showIcon
              message={t('loginPolicy.loadFailed')}
              action={<Button size="small" onClick={() => void configQuery.refetch()}>{t('loginPolicy.retry')}</Button>}
              style={{ marginTop: 16 }}
            />
          )}
          {providersQuery.isError && (
            <Alert
              type="warning"
              showIcon
              message={t('loginPolicy.connectionsLoadFailed')}
              style={{ marginTop: 16 }}
            />
          )}
          {draft && (
            <div className="auth-login-policy-fields">
              <div className="auth-login-policy-field">
                <span className="auth-login-policy-label">{t('loginPolicy.allowRegistration')}</span>
                <Switch
                  aria-label={t('loginPolicy.allowRegistration')}
                  checked={draft.registrationEnabled}
                  disabled={saveMutation.isPending}
                  onChange={(checked) => setDraft({ ...draft, registrationEnabled: checked })}
                />
              </div>
              <div className="auth-login-policy-field">
                <span className="auth-login-policy-label">{t('loginPolicy.allowPasswordLogin')}</span>
                <Switch
                  aria-label={t('loginPolicy.allowPasswordLogin')}
                  checked={draft.allowPasswordLogin}
                  disabled={saveMutation.isPending}
                  onChange={(checked) => setDraft({ ...draft, allowPasswordLogin: checked })}
                />
              </div>
              <div className="auth-login-policy-field">
                <span className="auth-login-policy-label">{t('loginPolicy.autoRedirect')}</span>
                <Switch
                  aria-label={t('loginPolicy.autoRedirect')}
                  checked={draft.autoRedirectEnabled}
                  disabled={saveMutation.isPending}
                  onChange={(checked) => setDraft({ ...draft, autoRedirectEnabled: checked })}
                />
              </div>
              <div className="auth-login-policy-field auth-login-policy-field-connection">
                <span className="auth-login-policy-label">{t('loginPolicy.defaultConnection')}</span>
                <Select
                  aria-label={t('loginPolicy.defaultConnection')}
                  className="auth-login-policy-select"
                  value={draft.defaultProviderId ?? undefined}
                  placeholder={t('loginPolicy.defaultConnectionPlaceholder')}
                  options={providerOptions}
                  allowClear
                  disabled={saveMutation.isPending}
                  onChange={(value?: number) => setDraft({ ...draft, defaultProviderId: value ?? null })}
                />
              </div>
            </div>
          )}
          <div className="auth-login-policy-save">
            <Button
              type="primary"
              disabled={!draft}
              loading={saveMutation.isPending}
              onClick={() => { if (draft) saveMutation.mutate(draft); }}
            >
              {t('loginPolicy.save')}
            </Button>
          </div>
        </Card>
      </div>
    </PlatformShell>
  );
}
