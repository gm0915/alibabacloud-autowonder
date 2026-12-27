import { useLocalizedValidation } from '@/shared/i18n/useLocalizedValidation';
import { useTranslation } from 'react-i18next';
import { useEffect, useRef, useState } from 'react';
import { Alert, Button, Card, Form, Input, Modal, Space, Spin, Typography } from 'antd';
import { CloseCircleFilled, EyeOutlined, EyeInvisibleOutlined, LoadingOutlined } from '@ant-design/icons';
import { AwStrokeIcon } from '@/shared/ui/AwStrokeIcon';
import { Link, useLocation, useNavigate } from 'react-router-dom';
import { useQuery } from '@tanstack/react-query';
import { login } from './api';
import {
  SSO_LOGIN_CONFIG_QUERY_KEY,
  SSO_PROVIDERS_QUERY_KEY,
  beginSsoLogin,
  fetchSsoLoginConfig,
  fetchSsoProviders,
  ssoProviderStartUrl,
  isDirectoryCredentialProvider,
  type SsoProvider,
} from './ssoApi';
import { useAuthStore } from '@/shared/auth/store';
import { applyLoginResponse } from './applyLoginResponse';
import { currentReturnTarget } from '@/shared/auth/returnPath';
import { resolvePostLoginNavigation } from './postLoginNavigation';
import { ApiError, ErrorCodes } from '@/shared/types/common';
import { readAdministratorContacts, type AdministratorContact } from '@/shared/types/administrator';
import { AdministratorContactList } from '@/shared/ui/AdministratorContactList';
import { AuthEntryShell } from './AuthEntryShell';
import { fetchEmailVerificationPolicy, type EmailVerificationPolicy } from './emailVerificationApi';
import { PasswordResetDialog } from './PasswordResetDialog';
import { isNativeSsoEnvironment, nativeSsoLogin } from './nativeSso';
import { EnterpriseDirectoryLoginDialog } from './EnterpriseDirectoryLoginDialog';

const { Title } = Typography;

export function LoginPage() {
  const { t } = useTranslation(['auth','common']);
  const [form] = Form.useForm();
  const [directoryProvider,setDirectoryProvider] = useState<SsoProvider|null>(null);
  useLocalizedValidation(form);
  const [error, setError] = useState<{ message: string } | { key: 'login.failed' } | null>(null);
  const [pendingContacts, setPendingContacts] = useState<AdministratorContact[] | null>(null);
  const [loading, setLoading] = useState(false);
  const [forgotPolicy, setForgotPolicy] = useState<EmailVerificationPolicy | null>(null);
  const [forgotOpen, setForgotOpen] = useState(false);
  const [forgotLoading, setForgotLoading] = useState(false);
  const [forgotError, setForgotError] = useState(false);
  const forgotButtonRef = useRef<HTMLButtonElement>(null);
  const navigate = useNavigate();
  const location = useLocation();
  const accessToken = useAuthStore((s) => s.accessToken);
  // 未启用任何连接的部署保持原样：只展示本地账号登录；配置读取失败按不可用处理，不回落为宽松默认。
  const providersQuery = useQuery({
    queryKey: SSO_PROVIDERS_QUERY_KEY,
    queryFn: fetchSsoProviders,
    retry: false,
  });
  const configQuery = useQuery({
    queryKey: SSO_LOGIN_CONFIG_QUERY_KEY,
    queryFn: fetchSsoLoginConfig,
    retry: false,
  });
  const providers = providersQuery.data ?? [];
  const config = configQuery.data;
  // 配置读取失败时既不能回落为「允许密码登录」，也不能自动跳转：只展示重试入口。
  const configFailed = configQuery.isError;
  // 加载中同样不渲染本地凭据控件：只有配置成功读取后才按策略决定表单。
  const configLoaded = configQuery.isSuccess;
  const passwordLoginAllowed = configLoaded && config?.allowPasswordLogin !== false;
  const registrationEnabled = configLoaded && (config?.registrationEnabled ?? true);
  const defaultProviderId = config?.defaultProviderId ?? null;
  const returnTarget = currentReturnTarget((location.state as { from?: unknown } | null)?.from);
  // 仅 local=1 明确要求本地登录；local=0 或空值仍按默认连接自动发起。
  const localRequested = new URLSearchParams(location.search).get('local') === '1';
  const defaultProvider = defaultProviderId == null
    ? null
    : providers.find((provider) => provider.providerId === defaultProviderId) ?? null;
  // 自动跳转必须由平台配置显式开启；未开启或配置未读到时不得跳转。
  const autoStartUrl = !localRequested && !accessToken && !configFailed
    && config?.autoRedirectEnabled === true && providersQuery.isFetched && defaultProvider && !isDirectoryCredentialProvider(defaultProvider)
    && !isNativeSsoEnvironment(defaultProvider.protocol) ? ssoProviderStartUrl(defaultProvider, returnTarget)
    : null;
  const autoStartedRef = useRef(false);

  useEffect(() => {
    if (!autoStartUrl || autoStartedRef.current) return;
    autoStartedRef.current = true;
    beginSsoLogin(autoStartUrl);
  }, [autoStartUrl]);

  useEffect(()=>{
    if(localRequested||accessToken||!config?.autoRedirectEnabled||!defaultProvider||!isNativeSsoEnvironment(defaultProvider.protocol)||autoStartedRef.current)return;
    autoStartedRef.current=true;
    void nativeSsoLogin(defaultProvider,returnTarget).then(beginSsoLogin).catch(e=>setError({message:e instanceof Error?e.message:t('sso.error.generic')}));
  },[localRequested,accessToken,config?.autoRedirectEnabled,defaultProvider,returnTarget,t]);

  // 重试同时重取连接与公开配置：任一失败都保持密码表单隐藏。
  const retryLoginConfig = () => {
    void providersQuery.refetch();
    void configQuery.refetch();
  };

  const onFinish = async (values: { username: string; password: string }) => {
    setError(null);
    setLoading(true);
    try {
      const resp = await login(values);
      if (applyLoginResponse(resp)) {
        navigate('/email-verification', { replace: true });
        return;
      }
      // 只恢复站内安全路径；原空间不可用时退回空间选择页。
      navigate(await resolvePostLoginNavigation((location.state as { from?: unknown } | null)?.from), {
        replace: true,
      });
    } catch (e) {
      // 正确凭据但账号待审：弹窗展示审核提示与管理员联系方式；错误凭据保持原错误提示。
      if (e instanceof ApiError && e.code === ErrorCodes.USER_REGISTRATION_PENDING_REVIEW) {
        setPendingContacts(readAdministratorContacts(e.data));
      } else if (e instanceof ApiError) {
        setError({ message: e.message });
      } else {
        setError({ key: 'login.failed' });
      }
    } finally {
      setLoading(false);
    }
  };

  const errorText = error && ('key' in error ? t(error.key) : error.message);

  const openForgot = async () => {
    // 普通密码登录关闭时找回入口一并失效：旧页面残留按钮或深链也不能进入找回流程。
    if (!passwordLoginAllowed) return;
    setForgotError(false);
    setForgotLoading(true);
    try {
      // 点击时实时读取总开关，决定进入邮箱重置还是管理员联系分支。
      const policy = await fetchEmailVerificationPolicy();
      setForgotPolicy(policy);
      setForgotOpen(true);
    } catch {
      setForgotError(true);
    } finally {
      setForgotLoading(false);
    }
  };

  const closeForgot = () => {
    setForgotOpen(false);
    window.setTimeout(() => forgotButtonRef.current?.focus(), 0);
  };

  useEffect(() => {
    // 策略刷新为关闭或配置读取失败后，已打开的找回弹窗必须立即收起。
    if (!passwordLoginAllowed && forgotOpen) {
      setForgotOpen(false);
    }
  }, [passwordLoginAllowed, forgotOpen]);
  return (
    <AuthEntryShell>
      <Card className="auth-entry-card" variant="outlined">
        <Title level={3} className="auth-entry-title">{t('login.title')}</Title>
        {(location.state as {enterpriseLogoutIncomplete?:boolean}|null)?.enterpriseLogoutIncomplete===true && <Alert type="warning" showIcon message={t('common:account.enterpriseLogoutIncomplete')} style={{marginBottom:16}}/>}
        {configFailed && (
          <Alert
            type="warning"
            showIcon
            message={t('loginPolicy.configLoadFailed')}
            action={<Button size="small" onClick={retryLoginConfig}>{t('loginPolicy.retry')}</Button>}
            style={{ marginBottom: 16 }}
          />
        )}
        {providersQuery.isError && <Alert type="error" showIcon message={t('sso.providersUnavailable')} action={<Button size="small" onClick={retryLoginConfig}>{t('loginPolicy.retry')}</Button>} style={{marginBottom:16}}/>}
        {configQuery.isPending && (
          <Space size={8} data-testid="login-config-loading" style={{ marginBottom: 16 }}>
            <Spin size="small" />
            <span>{t('loginPolicy.configLoading')}</span>
          </Space>
        )}
        {autoStartUrl && (
          <Alert
            type="info"
            showIcon
            message={t('sso.redirecting')}
            action={passwordLoginAllowed ? <Link to="/login?local=1">{t('sso.useLocalLogin')}</Link> : undefined}
            style={{ marginBottom: 16 }}
          />
        )}
        {providers.length > 0 && (
          <div className="auth-sso-section">
            <p className="auth-entry-hint">{t('sso.heading')}</p>
            <Space direction="vertical" size={8} style={{ width: '100%', marginTop: 12 }}>
              {providers.map((provider) => (
                <Button
                  key={provider.providerId}
                  block
                  className="auth-sso-btn"
                  href={isDirectoryCredentialProvider(provider) ? undefined : ssoProviderStartUrl(provider, returnTarget)}
                  onClick={async event => {
                    if (isDirectoryCredentialProvider(provider)) { event.preventDefault();setDirectoryProvider(provider);return; }
                    if (isNativeSsoEnvironment(provider.protocol)) { event.preventDefault();setError(null);setLoading(true);try {beginSsoLogin(await nativeSsoLogin(provider,returnTarget));} catch(e) {setError({message:e instanceof Error?e.message:t('sso.error.generic')});} finally {setLoading(false);} }
                  }}
                  data-testid={`sso-provider-${provider.providerId}`}
                >
                  {t('sso.loginWith', { name: provider.name })}
                </Button>
              ))}
            </Space>
            {passwordLoginAllowed && <div className="auth-divider-or">{t('sso.or')}</div>}
          </div>
        )}
        {providers.length > 0 && passwordLoginAllowed && (
          <p className="auth-entry-hint auth-local-hint">{t('sso.localHeading')}</p>
        )}
        {configLoaded && !passwordLoginAllowed && (
          <Alert
            type="info"
            showIcon
            message={t('loginPolicy.passwordDisabledNotice')}
            style={{ marginTop: 16 }}
          />
        )}
        {error && <Alert message={errorText} type="error" showIcon icon={<CloseCircleFilled aria-hidden="true" />} style={{ marginTop: 20 }} />}
{passwordLoginAllowed ? (
          <Form className="auth-login-form" form={form} onFinish={onFinish} layout="vertical" noValidate
            requiredMark={(label, { required }) => <>{label}{required && <span className="auth-login-required" aria-hidden="true">{t('fields.requiredMark')}</span>}</>}>
            <Form.Item label={t('fields.username')} name="username" rules={[{ required: true, message: t('fields.usernameRequired') }]}>
              <Input autoComplete="username" prefix={<AwStrokeIcon name="user" />} placeholder={t('fields.username')} />
            </Form.Item>
            <Form.Item label={t('fields.password')} name="password" rules={[{ required: true, message: t('fields.passwordRequired') }]}>
              <Input.Password iconRender={visible => <Button type="text" htmlType="button" aria-label={t(visible ? 'fields.hidePassword' : 'fields.showPassword')}
                icon={visible ? <EyeOutlined aria-hidden="true" /> : <EyeInvisibleOutlined aria-hidden="true" />} style={{ padding: 0, width: 16, height: 16 }} />}
                autoComplete="current-password" prefix={<AwStrokeIcon name="lock" />} placeholder={t('fields.password')} />
            </Form.Item>
            <Form.Item className="auth-login-submit">
              <Button type="primary" htmlType="submit" aria-label={t('login.title')} loading={loading ? { icon: <LoadingOutlined aria-hidden="true" /> } : false} block>{t('login.title')}</Button>
            </Form.Item>
            {forgotError && (
              <Alert
                type="error"
                showIcon
                style={{ marginBottom: 16 }}
                message={t('passwordReset.policyUnavailable')}
                action={(
                  <Button size="small" onClick={openForgot} loading={forgotLoading}>
                    {t('passwordReset.retry')}
                  </Button>
                )}
              />
            )}
            <div className="auth-entry-link auth-login-actions">
              {registrationEnabled && (
                <span className="auth-login-register">
                  {t('login.registerPrompt')}<Link to="/register">{t('login.registerLink')}</Link>
                </span>
              )}
              <button
                ref={forgotButtonRef}
                type="button"
                className="auth-login-forgot"
                onClick={openForgot}
                disabled={forgotLoading}
              >
                {t('login.forgotPassword')}
              </button>
            </div>
          </Form>
        ) : registrationEnabled ? (
          <div className="auth-entry-link">
            {t('login.registerPrompt')}<Link to="/register">{t('login.registerLink')}</Link>
          </div>
        ) : null}
      </Card>
      <EnterpriseDirectoryLoginDialog provider={directoryProvider} next={returnTarget} onClose={()=>setDirectoryProvider(null)}/>
      {passwordLoginAllowed && forgotPolicy && (
        <PasswordResetDialog
          open={forgotOpen}
          verificationEnabled={forgotPolicy.verificationEnabled}
          resendIntervalSeconds={forgotPolicy.resendIntervalSeconds ?? 60}
          onClose={closeForgot}
          onPolicyDisabled={() => {
            setForgotPolicy((prev) => (prev ? { ...prev, verificationEnabled: false } : prev));
            // 找回策略被服务端拒绝时同步刷新登录策略，入口与密码表单随最新开关收起。
            void configQuery.refetch();
          }}
          onPasswordReset={() => form.setFieldValue('password', '')}
        />
      )}
      <Modal
        open={pendingContacts !== null}
        title={t('login.pendingTitle')}
        closable={false}
        maskClosable={false}
        onOk={() => setPendingContacts(null)}
        okText={t('login.pendingOk')}
        cancelButtonProps={{ style: { display: 'none' } }}
      >
        <p>{t('login.pendingHint')}</p>
        <AdministratorContactList
          contacts={pendingContacts ?? []}
          title={t('contacts.title')}
          emptyText={t('contacts.empty')}
        />
      </Modal>
    </AuthEntryShell>
  );
}
