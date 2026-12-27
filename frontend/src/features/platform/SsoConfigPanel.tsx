import { useTranslation } from 'react-i18next';
import { i18n } from '@/shared/i18n';
import { formatDateTime } from '@/shared/i18n/format';
import { useEffect, useId, useState, type ReactNode } from 'react';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { Select } from '@/shared/ui/AdaptiveSelect';
import {
  Button,
  Card,
  Descriptions,
  Form,
  Input,
  Modal,
  Popconfirm,
  Switch,
  Tag,
  Tooltip,
  Typography,
  message,
 } from 'antd';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Table } from '@/shared/theme/ThemedTable';
import { NoticeTip } from '@/shared/ui/NoticeTip';
import { LOGIN_POLICY_QUERY_KEY } from '@/features/auth/loginPolicyApi';
import { SSO_PROVIDERS_QUERY_KEY } from '@/features/auth/ssoApi';
import type { ColumnsType } from 'antd/es/table';
import type { PlatformBranding } from './brandingApi';
import { resolvePlatformBaseUrl } from './platformBaseUrl';
import {
  DIRECTORY_SOURCES_QUERY_KEY,
  FEDERATION_CONNECTIONS_QUERY_KEY,
  FEDERATION_AUTH_CONFIG_QUERY_KEY,
  FEDERATION_IDPS_QUERY_KEY,
  PLATFORM_IM_SELECTION_QUERY_KEY,
  createFederationConnection,
  deleteFederationConnection,
  deleteFederationIdp,
  federationCallbackUrl,
  fetchDirectorySource,
  fetchDirectorySources,
  fetchFederationConnections,
  fetchFederationIdps,
  fetchPlatformImSelection,
  updateDirectorySource,
  updateFederationConnection,
  updateFederationIdp,
  type CreateConnectionParams,
  type DirectorySource,
  type FederationConnection,
  type FederationIdp,
  type FederationProtocol,
  type UpdateConnectionParams,
  type UpdateDirectorySourceParams,
} from './ssoApi';
import './ssoConfig.css';

interface ConnectionFormValues {
  idpId: number;
  protocol: FederationProtocol | string;
  name: string;
  enabled: boolean;
  issuer: string;
  samlSsoUrl?: string;
  samlCert?: string;
  oidcAuthorizeUrl?: string;
  oidcTokenUrl?: string;
  oidcJwksUrl?: string;
  clientId?: string;
  clientSecret?: string;
  scopes?: string;
  subjectClaim?: string;
  nameClaim?: string;
  emailClaim?: string;
  usernameClaim?: string;
  feishuUserIdClaim?: string;
  autoProvision: boolean;
  bindExistingByUsername: boolean;
  defaultLogin: boolean;
  allowedTenants?: string;
}

interface IdpFormValues {
  name: string;
  description?: string;
}

interface DirectoryFormValues {
  name: string;
  enabled: boolean;
  connectionId?: number | null;
}

type ConfiguredPurpose = 'login' | 'directory' | 'mixed';

type IdentityRow =
  | {
    key: string;
    kind: 'login';
    purpose: 'login' | 'mixed';
    connection: FederationConnection;
    linkedSource: DirectorySource | null;
  }
  | {
    key: string;
    kind: 'directory';
    purpose: 'directory' | 'mixed';
    source: DirectorySource;
  }
  | {
    key: string;
    kind: 'idp';
    idp: FederationIdp;
  };

type SourceTypeKey =
  | 'ssoSourceDingtalk'
  | 'ssoSourceFeishu'
  | 'ssoSourceWecom'
  | 'ssoSourceScim'
  | 'ssoSourceLdap'
  | 'ssoSourceAd';

const SOURCE_TYPE_KEYS: Record<string, SourceTypeKey> = {
  DINGTALK: 'ssoSourceDingtalk',
  FEISHU: 'ssoSourceFeishu',
  WECOM: 'ssoSourceWecom',
  SCIM: 'ssoSourceScim',
  LDAP: 'ssoSourceLdap',
  AD: 'ssoSourceAd',
};

function trimmed(value: string | null | undefined): string | null {
  const next = (value ?? '').trim();
  return next ? next : null;
}

function text(value: string | null | undefined): string {
  return (value ?? '').trim();
}

/** 仅 OIDC 与 SAML2 有可回填的编辑表单；其他类型保留原值，只允许查看。 */
function isSupportedProtocol(protocol: string | null | undefined): boolean {
  return protocol === 'OIDC' || protocol === 'SAML2';
}

function toCreateParams(values: ConnectionFormValues): CreateConnectionParams {
  // 新建只提供受支持协议，这里不做未知值回退。
  const protocol: FederationProtocol = values.protocol === 'OIDC' ? 'OIDC' : 'SAML2';
  const common = {
    idpId: values.idpId,
    protocol,
    name: values.name.trim(),
    enabled: values.enabled ? 1 : 0,
    issuer: text(values.issuer),
    // 可选字段发送裁剪后的字符串：编辑时清空即发送空串，后端按“清空”处理。
    subjectClaim: text(values.subjectClaim),
    nameClaim: text(values.nameClaim),
    emailClaim: text(values.emailClaim),
    usernameClaim: text(values.usernameClaim),
    feishuUserIdClaim: text(values.feishuUserIdClaim),
    autoProvision: values.autoProvision ? 1 : 0,
    bindExistingByUsername: values.bindExistingByUsername ? 1 : 0,
    defaultLogin: values.defaultLogin,
  };
  if (values.protocol === 'SAML2') {
    return {
      ...common,
      samlSsoUrl: text(values.samlSsoUrl),
      samlCert: text(values.samlCert),
    };
  }
  return {
    ...common,
    oidcAuthorizeUrl: text(values.oidcAuthorizeUrl),
    oidcTokenUrl: text(values.oidcTokenUrl),
    oidcJwksUrl: text(values.oidcJwksUrl),
    clientId: text(values.clientId),
    // 编辑时留空表示沿用已存密钥；undefined 让字段不出现在请求体里。
    clientSecret: trimmed(values.clientSecret) ?? undefined,
    scopes: text(values.scopes),
    allowedTenants: text(values.allowedTenants),
  };
}

/**
 * 编辑既有连接时只提交管理员实际改动过的字段：未触碰的默认、声明、租户、
 * JIT 与证书保持服务端原值；密钥留空不进入请求体，显式输入才替换。
 */
function buildConnectionUpdate(
  values: ConnectionFormValues,
  touched: string[],
): UpdateConnectionParams {
  const params: UpdateConnectionParams = {};
  for (const key of touched) {
    switch (key) {
      case 'name':
        params.name = values.name.trim();
        break;
      case 'enabled':
        params.enabled = values.enabled ? 1 : 0;
        break;
      case 'issuer':
        params.issuer = text(values.issuer);
        break;
      case 'samlSsoUrl':
        params.samlSsoUrl = text(values.samlSsoUrl);
        break;
      case 'samlCert':
        params.samlCert = text(values.samlCert);
        break;
      case 'oidcAuthorizeUrl':
        params.oidcAuthorizeUrl = text(values.oidcAuthorizeUrl);
        break;
      case 'oidcTokenUrl':
        params.oidcTokenUrl = text(values.oidcTokenUrl);
        break;
      case 'oidcJwksUrl':
        params.oidcJwksUrl = text(values.oidcJwksUrl);
        break;
      case 'clientId':
        params.clientId = text(values.clientId);
        break;
      case 'clientSecret': {
        const secret = trimmed(values.clientSecret);
        if (secret) params.clientSecret = secret;
        break;
      }
      case 'scopes':
        params.scopes = text(values.scopes);
        break;
      case 'subjectClaim':
        params.subjectClaim = text(values.subjectClaim);
        break;
      case 'nameClaim':
        params.nameClaim = text(values.nameClaim);
        break;
      case 'emailClaim':
        params.emailClaim = text(values.emailClaim);
        break;
      case 'usernameClaim':
        params.usernameClaim = text(values.usernameClaim);
        break;
      case 'feishuUserIdClaim':
        params.feishuUserIdClaim = text(values.feishuUserIdClaim);
        break;
      case 'autoProvision':
        params.autoProvision = values.autoProvision ? 1 : 0;
        break;
      case 'bindExistingByUsername':
        params.bindExistingByUsername = values.bindExistingByUsername ? 1 : 0;
        break;
      case 'defaultLogin':
        params.defaultLogin = Boolean(values.defaultLogin);
        break;
      case 'allowedTenants':
        params.allowedTenants = text(values.allowedTenants);
        break;
      default:
        break;
    }
  }
  return params;
}

function errorText(error: unknown, fallback: string): string {
  return error instanceof Error && error.message ? error.message : fallback;
}

const deleteBusyKey = (connectionId: number) => `delete-${connectionId}`;
const idpSetupPath = (idpId: number) => `/workspaces/branding/identity-config?idpId=${idpId}`;

function isLoginRow(row: IdentityRow): row is Extract<IdentityRow, { kind: 'login' }> {
  return row.kind === 'login';
}

function SectionTitle({ children }: { children: ReactNode }) {
  return <div className="sso-section-title">{children}</div>;
}

export function SsoConfigPanel({ branding, section }: {
  branding?: PlatformBranding | null;
  /** Desktop shows both sources and connections in a single table. */
  section?: 'idps' | 'connections' | 'directories';
}) {
  const { t } = useTranslation('platform');
  const navigate = useNavigate();
  const [searchParams] = useSearchParams();
  const queryClient = useQueryClient();
  // 后端以 effectivePublicBaseUrl 生成 ACS/Redirect URI，这里必须用同一基准。
  const platformBaseUrl = resolvePlatformBaseUrl(branding);
  const idpsQuery = useQuery({
    queryKey: FEDERATION_IDPS_QUERY_KEY,
    queryFn: fetchFederationIdps,
    retry: false,
  });
  const connectionsQuery = useQuery({
    queryKey: FEDERATION_CONNECTIONS_QUERY_KEY,
    queryFn: fetchFederationConnections,
    retry: false,
  });
  const directoriesQuery = useQuery({
    queryKey: DIRECTORY_SOURCES_QUERY_KEY,
    queryFn: fetchDirectorySources,
    retry: false,
  });
  const channelQuery = useQuery({
    queryKey: PLATFORM_IM_SELECTION_QUERY_KEY,
    queryFn: fetchPlatformImSelection,
    retry: false,
  });
  const showIdpsOnly = section === 'idps';
  const idps = idpsQuery.data ?? [];
  const connections = connectionsQuery.data ?? [];
  const directories = directoriesQuery.data ?? [];
  const channelProvider = channelQuery.data?.provider ?? null;

  const openWizard = (kind: 'login' | 'directory', id: number) => {
    navigate(`/workspaces/branding/identity-config?kind=${kind}&id=${id}`);
  };
  const verified = searchParams.get('verified');
  useEffect(() => {
    // 兼容已有服务端管理员登录验证回跳地址。
    if (verified) navigate(`/workspaces/branding/identity-config?verified=${encodeURIComponent(verified)}`, { replace: true });
  }, [verified, navigate]);
  const [connectionEditor, setConnectionEditor] = useState<FederationConnection | 'new' | null>(null);
  const [connectionTouched, setConnectionTouched] = useState<string[]>([]);
  const [idpEditor, setIdpEditor] = useState<FederationIdp | null>(null);
  const [directoryEditor, setDirectoryEditor] = useState<DirectorySource | null>(null);
  const [detailRow, setDetailRow] = useState<IdentityRow | null>(null);
  const [savingConnection, setSavingConnection] = useState(false);
  const [savingIdp, setSavingIdp] = useState(false);
  const [savingDirectory, setSavingDirectory] = useState(false);
  const [busyKey, setBusyKey] = useState<string | null>(null);

  // 保存成功必须以服务端回读为准：写后重新拉取全部管理列表，任一失败都不提示成功。
  const readback = async () => {
    const [nextIdps, nextConnections, nextDirectories] = await Promise.all([
      fetchFederationIdps(),
      fetchFederationConnections(),
      fetchDirectorySources(),
    ]);
    queryClient.setQueryData(FEDERATION_IDPS_QUERY_KEY, nextIdps);
    queryClient.setQueryData(FEDERATION_CONNECTIONS_QUERY_KEY, nextConnections);
    queryClient.setQueryData(DIRECTORY_SOURCES_QUERY_KEY, nextDirectories);
  };

  const toggleDefaultLogin = async (connection: FederationConnection) => {
    setBusyKey(`default-${connection.id}`);
    try {
      await updateFederationConnection(connection.id, { defaultLogin: !connection.defaultLogin, expectedVersion: connection.version });
      await readback();
      message.success(i18n.t(connection.defaultLogin
        ? 'platform:ssoDefaultLoginCleared'
        : 'platform:ssoDefaultLoginSet'));
    } catch (error) {
      message.error(errorText(error, i18n.t('platform:ssoDefaultLoginUpdateFailed')));
    } finally {
      setBusyKey(null);
    }
  };

  const requestDeleteIdp = (idp: FederationIdp) => {
    const deleteKey = `idp-${idp.id}`;
    let pending = false;
    let deleted = false;
    const confirmation = Modal.confirm({
      title: i18n.t('platform:ssoDeleteIdpTitle', { name: idp.name }),
      content: i18n.t('platform:ssoDeleteIdpConfirm'),
      okText: i18n.t('platform:ssoDeleteConnectionConfirmOk'),
      cancelText: i18n.t('platform:cancel'),
      okButtonProps: { danger: true },
      onOk: (close) => {
        if (pending) return;
        pending = true;
        setBusyKey(deleteKey);
        confirmation.update({ okButtonProps: { danger: true, loading: true }, cancelButtonProps: { disabled: true } });
        void (async () => {
          try {
            if (!deleted) {
              await deleteFederationIdp(idp.id);
              deleted = true;
            }
            await readback();
            message.success(i18n.t('platform:ssoIdpDeleted'));
            close();
          } catch (error) {
            message.error(errorText(error, i18n.t('platform:ssoIdpDeleteFailed')));
          } finally {
            pending = false;
            setBusyKey(null);
            confirmation.update({ okButtonProps: { danger: true, loading: false }, cancelButtonProps: { disabled: false } });
          }
        })();
      },
    });
  };

  const requestDeleteConnection = (connection: FederationConnection) => {
    const deleteKey = deleteBusyKey(connection.id);
    const confirmation = Modal.confirm({
      title: i18n.t('platform:ssoDeleteConnectionTitle', { name: connection.name }),
      content: (
        <div>
          <p>{i18n.t('platform:ssoDeleteConnectionConfirm')}</p>
          {connection.defaultLogin && (
            <p>{i18n.t('platform:ssoDeleteConnectionDefaultImpact')}</p>
          )}
        </div>
      ),
      okText: i18n.t('platform:ssoDeleteConnectionConfirmOk'),
      cancelText: i18n.t('platform:cancel'),
      okButtonProps: { danger: true },
      // 显式关闭弹窗：失败时保留确认内容，且不向静态 Modal 抛出未处理拒绝。
      onOk: (close) => {
        setBusyKey(deleteKey);
        confirmation.update({ okButtonProps: { danger: true, loading: true }, cancelButtonProps: { disabled: true } });
        void (async () => {
          try {
            await deleteFederationConnection(connection.id);
            await readback();
            await queryClient.invalidateQueries({ queryKey: FEDERATION_AUTH_CONFIG_QUERY_KEY });
            setDetailRow((current) => (current && isLoginRow(current)
              && current.connection.id === connection.id ? null : current));
            message.success(i18n.t('platform:ssoConnectionDeleted'));
            close();
          } catch (error) {
            message.error(errorText(error, i18n.t('platform:ssoConnectionDeleteFailed')));
          } finally {
            setBusyKey(null);
            confirmation.update({ okButtonProps: { danger: true, loading: false }, cancelButtonProps: { disabled: false } });
          }
        })();
      },
    });
  };

  const handleConnectionSubmit = async (values: ConnectionFormValues) => {
    const editing = connectionEditor !== 'new' ? connectionEditor : null;
    setSavingConnection(true);
    try {
      if (editing) {
        const payload = buildConnectionUpdate(values, connectionTouched);
        if (Object.keys(payload).length === 0) {
          setConnectionEditor(null);
          return;
        }
        await updateFederationConnection(editing.id, { ...payload, expectedVersion: editing.version });
      } else {
        await createFederationConnection(toCreateParams(values));
      }
      await readback();
      message.success(i18n.t(editing ? 'platform:ssoConnectionUpdated' : 'platform:ssoConnectionCreated'));
      setConnectionEditor(null);
      setConnectionTouched([]);
    } catch (error) {
      message.error(errorText(error, i18n.t('platform:ssoConnectionSaveFailed')));
    } finally {
      setSavingConnection(false);
    }
  };

  const handleIdpSubmit = async (values: IdpFormValues) => {
    if (!idpEditor) return;
    setSavingIdp(true);
    try {
      await updateFederationIdp(idpEditor.id, {
        name: values.name.trim(),
        description: trimmed(values.description),
      });
      await readback();
      message.success(i18n.t('platform:ssoIdpUpdated'));
      setIdpEditor(null);
    } catch (error) {
      message.error(errorText(error, i18n.t('platform:ssoIdpSaveFailed')));
    } finally {
      setSavingIdp(false);
    }
  };

  const handleDirectorySubmit = async (values: DirectoryFormValues) => {
    const editing = directoryEditor;
    if (!editing) return;
    const payload: UpdateDirectorySourceParams = {};
    const nextName = values.name.trim();
    if (nextName !== editing.name) payload.name = nextName;
    const nextEnabled = values.enabled ? 1 : 0;
    if (nextEnabled !== editing.enabled) payload.enabled = nextEnabled;
    const nextConnection = values.connectionId ?? null;
    if (nextConnection !== editing.connectionId) {
      if (nextConnection == null) payload.clearConnection = true;
      else payload.connectionId = nextConnection;
    }
    if (Object.keys(payload).length === 0) {
      setDirectoryEditor(null);
      return;
    }
    setSavingDirectory(true);
    try {
      await updateDirectorySource(editing.id, payload);
      await readback();
      message.success(i18n.t('platform:ssoDirectoryUpdated'));
      setDirectoryEditor(null);
    } catch (error) {
      message.error(errorText(error, i18n.t('platform:ssoDirectoryUpdateFailed')));
    } finally {
      setSavingDirectory(false);
    }
  };

  const toggleConnection = async (connection: FederationConnection) => {
    setBusyKey(`connection-${connection.id}`);
    try {
      await updateFederationConnection(connection.id, {
        expectedVersion: connection.version,
        enabled: connection.enabled === 1 ? 0 : 1,
      });
      await readback();
      message.success(i18n.t('platform:ssoStatusUpdated'));
    } catch (error) {
      message.error(errorText(error, i18n.t('platform:ssoStatusUpdateFailed')));
    } finally {
      setBusyKey(null);
    }
  };

  const toggleDirectory = async (source: DirectorySource) => {
    setBusyKey(`directory-${source.id}`);
    try {
      await updateDirectorySource(source.id, { enabled: source.enabled === 1 ? 0 : 1 });
      await readback();
      message.success(i18n.t('platform:ssoStatusUpdated'));
    } catch (error) {
      message.error(errorText(error, i18n.t('platform:ssoStatusUpdateFailed')));
    } finally {
      setBusyKey(null);
    }
  };

  const toggleIdp = async (idp: FederationIdp) => {
    setBusyKey(`idp-${idp.id}`);
    try {
      await updateFederationIdp(idp.id, { enabled: idp.enabled === 1 ? 0 : 1 });
      void queryClient.invalidateQueries({ queryKey: LOGIN_POLICY_QUERY_KEY, refetchType: 'none' });
      void queryClient.invalidateQueries({ queryKey: SSO_PROVIDERS_QUERY_KEY, refetchType: 'none' });
      await readback();
      message.success(i18n.t('platform:ssoStatusUpdated'));
    } catch (error) {
      message.error(errorText(error, i18n.t('platform:ssoStatusUpdateFailed')));
    } finally {
      setBusyKey(null);
    }
  };

  const loadError = idpsQuery.error || connectionsQuery.error
    || directoriesQuery.error;
  if (loadError) {
    return (
      <div className="aw-sso-panel">
        <NoticeTip
          kind="error"
          title={t('ssoLoadFailed')}
          detail={loadError instanceof Error ? loadError.message : t('retryLater')}
          action={
            <Button size="small" onClick={() => {
              void idpsQuery.refetch();
              void connectionsQuery.refetch();
              void directoriesQuery.refetch();
            }}>
              {t('ssoRetry')}
            </Button>
          }
        />
      </div>
    );
  }

  const connectionCountBySource = new Map<number, number>();
  for (const connection of connections) {
    connectionCountBySource.set(connection.idpId, (connectionCountBySource.get(connection.idpId) ?? 0) + 1);
  }
  const idpById = new Map(idps.map((idp) => [idp.id, idp]));

  const linkedSourceByConnection = new Map<number, DirectorySource>();
  for (const source of directories) {
    if (source.connectionId != null) linkedSourceByConnection.set(source.connectionId, source);
  }
  const connectionById = new Map(connections.map((connection) => [connection.id, connection]));

  // 只为没有引用的身份源生成待完善行。各类资源使用各自的 ID。
  const referencesReady = connectionsQuery.isSuccess && connectionsQuery.fetchStatus === 'idle';
  const rows: IdentityRow[] = [
    ...connections.map((connection): IdentityRow => {
      const linked = linkedSourceByConnection.get(connection.id) ?? null;
      return {
        key: `login-${connection.id}`,
        kind: 'login',
        purpose: linked ? 'mixed' : 'login',
        connection,
        linkedSource: linked,
      };
    }),
    ...directories.map((source): IdentityRow => ({
      key: `directory-${source.id}`,
      kind: 'directory',
      purpose: source.connectionId != null ? 'mixed' : 'directory',
      source,
    })),
    ...idps.filter((idp) => referencesReady && !connectionCountBySource.has(idp.id))
      .map((idp): IdentityRow => ({ key: `idp-${idp.id}`, kind: 'idp', idp })),
  ];

  const directoryOnly = section === 'directories';
  const idpRows: IdentityRow[] = idps.map((idp): IdentityRow => ({
    key: `idp-${idp.id}`,
    kind: 'idp',
    idp,
  }));
  const visibleRows = !section
    ? rows
    : showIdpsOnly
      ? idpRows
      : rows.filter(row => row.kind === (directoryOnly ? 'directory' : 'login'));
  const purposeLabel = (purpose: ConfiguredPurpose): string => {
    if (purpose === 'mixed') return t('ssoPurposeMixed');
    return purpose === 'login' ? t('ssoPurposeLogin') : t('ssoPurposeDirectory');
  };

  const sourceTypeLabel = (sourceType: string | null | undefined): string => {
    const key = sourceType ? SOURCE_TYPE_KEYS[sourceType.toUpperCase()] : undefined;
    return key ? t(key) : (sourceType || t('ssoTypeUnknown'));
  };

  const openConnectionEditor = (connection: FederationConnection | 'new') => {
    setConnectionTouched([]);
    setConnectionEditor(connection);
  };

  const loginStatusLabel = (connection: FederationConnection): string => {
    const idp = idpById.get(connection.idpId);
    if (idp && idp.enabled !== 1) return t('ssoIdpDisabledStatus');
    if (connection.enabled !== 1) return t('ssoStatusDisabled');
    if (!idp) return t('ssoIdpStatusUnknown');
    return t('ssoStatusEnabled');
  };

  const identityColumns: ColumnsType<IdentityRow> = [
    {
      title: t('ssoIdentityName'),
      key: 'name',
      align: 'center',
      ellipsis: true,
      render: (_, row) => {
        if (row.kind === 'login') {
          return (
            <div className="sso-stacked">
              <span className="sso-strong">{row.connection.name}</span>
              <span className="sso-dim">
                {t('ssoOriginConnection', {
                  origin: idpById.get(row.connection.idpId)?.name || row.connection.idpName || t('ssoValueMissing'),
                  id: row.connection.id,
                })}
              </span>
            </div>
          );
        }
        const name = row.kind === 'idp' ? row.idp.name : row.source.name;
        const origin = row.kind === 'idp'
          ? t('ssoOriginIdp', { id: row.idp.id })
          : t('ssoOriginDirectory', { id: row.source.id });
        return (
          <div className="sso-stacked">
            <span className="sso-strong">{name}</span>
            <span className="sso-dim">{origin}</span>
          </div>
        );
      },
    },
    {
      title: t('ssoPurpose'),
      key: 'purpose',
      align: 'center',
      width: 138,
      render: (_, row) => row.kind === 'idp'
        ? <span className="sso-dim">{t('ssoValueMissing')}</span>
        : <Tag color={row.purpose === 'mixed' ? 'gold' : undefined}>{purposeLabel(row.purpose)}</Tag>,
    },
    {
      title: t('ssoType'),
      key: 'type',
      align: 'center',
      width: 112,
      render: (_, row) => {
        if (row.kind === 'idp') return <span className="sso-dim">{t('ssoValueMissing')}</span>;
        if (row.kind === 'login') {
          const protocol = row.connection.protocol;
          const label = protocol === 'SAML2'
            ? t('ssoProtocolSaml')
            : protocol === 'OIDC'
              ? t('ssoProtocolOidc')
              : (protocol || t('ssoTypeUnknown'));
          return <Tag color={protocol === 'OIDC' ? 'blue' : undefined}>{label}</Tag>;
        }
        return <Tag>{sourceTypeLabel(row.source.sourceType)}</Tag>;
      },
    },
    {
      title: t('ssoStatus'),
      key: 'status',
      align: 'center',
      className: 'sso-status-column',
      width: 180,
      render: (_, row) => {
        if (row.kind === 'idp') return <Tag color="gold">{t('ssoIdentityPending')}</Tag>;
        if (row.kind === 'login') {
          const connection = row.connection;
          const switchingOff = connection.enabled === 1;
          const parentEnabled = idpById.get(connection.idpId)?.enabled === 1;
          const needsVerification = connection.verificationRequired === 1
            && connection.testedVersion !== connection.authenticationVersion;
          const requiresConfirm = switchingOff && (connection.defaultLogin || row.linkedSource != null);
          const switchControl = (
            <Switch
              size="small"
              aria-label={t('ssoToggleConnectionAria', { name: connection.name })}
              checked={switchingOff}
              disabled={busyKey === `connection-${connection.id}` || (!switchingOff && needsVerification)}
              onChange={() => {
                if (!requiresConfirm) void toggleConnection(connection);
              }}
            />
          );
          return (
            <span className="sso-cell">
              {requiresConfirm ? (
                <Popconfirm
                  title={t('ssoDisableConnectionConfirm', { name: connection.name })}
                  description={connection.defaultLogin
                    ? t('ssoDisableConnectionDefaultImpact')
                    : t('ssoDisableConnectionSyncImpact')}
                  okText={t('ssoConfirmDisable')}
                  cancelText={t('cancel')}
                  onConfirm={() => { void toggleConnection(connection); }}
                >
                  {switchControl}
                </Popconfirm>
              ) : switchControl}
              <Tag color={switchingOff && parentEnabled ? 'green' : undefined} className={switchingOff && parentEnabled ? undefined : 'aw-tag-gray'}>
                {loginStatusLabel(connection)}
              </Tag>
            </span>
          );
        }
        const source = row.source;
        const switchingOff = source.enabled === 1;
        const switchControl = (
          <Switch
            size="small"
            aria-label={t('ssoToggleDirectoryAria', { name: source.name })}
            checked={switchingOff}
            disabled={busyKey === `directory-${source.id}`}
            onChange={() => {
              if (!switchingOff) void toggleDirectory(source);
            }}
          />
        );
        return (
          <span className="sso-cell">
            {switchingOff ? (
              <Popconfirm
                title={t('ssoDisableDirectoryConfirm', { name: source.name })}
                description={t('ssoDisableDirectoryImpact')}
                okText={t('ssoConfirmPause')}
                cancelText={t('cancel')}
                onConfirm={() => { void toggleDirectory(source); }}
              >
                {switchControl}
              </Popconfirm>
            ) : switchControl}
            <Tag color={switchingOff ? 'green' : undefined} className={switchingOff ? undefined : 'aw-tag-gray'}>
              {switchingOff ? t('ssoStatusEnabled') : t('ssoStatusDisabled')}
            </Tag>
          </span>
        );
      },
    },
    {
      title: t('ssoDefaultLogin'),
      key: 'defaultLogin',
      hidden: directoryOnly,
      align: 'center',
      width: 128,
      render: (_, row) => {
        if (row.kind !== 'login') return <span className="sso-dim">{t('ssoValueMissing')}</span>;
        const connection = row.connection;
        const usable = connection.enabled === 1 && idpById.get(connection.idpId)?.enabled === 1;
        return (
          <span className="sso-cell">
            <Switch
              size="small"
              aria-label={t('ssoDefaultLoginAria', { name: connection.name })}
              checked={connection.defaultLogin}
              disabled={!usable || connection.protocol === 'LDAP' || connection.protocol === 'AD' || busyKey === `default-${connection.id}`}
              onChange={() => void toggleDefaultLogin(connection)}
            />
            {connection.defaultLogin && <Tag color="blue">{t('ssoDefaultLogin')}</Tag>}
          </span>
        );
      },
    },
    {
      title: t('actions'),
      align: 'center',
      key: 'actions',
      width: 242,
      render: (_, row) => {
        if (row.kind === 'idp') {
          const { idp } = row;
          const busy = busyKey === `idp-${idp.id}`;
          const path = idpSetupPath(idp.id);
          return (
            <span className="sso-actions">
              <Button type="link" size="small" href={path} disabled={busy} onClick={(event) => {
                event.preventDefault();
                navigate(path);
              }}>
                {t('ssoContinueIdentity')}
              </Button>
              <Button type="link" size="small" disabled={busy} onClick={() => setIdpEditor(idp)}>
                {t('ssoSourceSettings')}
              </Button>
              <Button type="link" size="small" danger disabled={busy} onClick={() => requestDeleteIdp(idp)}>
                {t('ssoDeleteIdp')}
              </Button>
            </span>
          );
        }
        const editable = row.kind === 'directory'
          || ['OIDC', 'SAML2', 'DINGTALK', 'FEISHU', 'WECOM', 'OAUTH2', 'CAS', 'LDAP', 'AD'].includes(row.connection.protocol);
        const legacyConnection = row.kind === 'login' && isSupportedProtocol(row.connection.protocol) ? row.connection : null;
        const idp = row.kind === 'login' ? idpById.get(row.connection.idpId) : undefined;
        const deleting = isLoginRow(row) && busyKey === deleteBusyKey(row.connection.id);
        return (
          <span className="sso-actions">
            <Button type="link" size="small" onClick={() => setDetailRow(row)}>
              {t('ssoView')}
            </Button>
            {editable && (
              <Button
                type="link"
                size="small"
                onClick={() => {
                  if (row.kind === 'login') openWizard('login', row.connection.id);
                  else openWizard('directory', row.source.id);
                }}
              >
                {t('ssoConfigure')}
              </Button>
            )}
            {legacyConnection && <Button type="link" size="small" onClick={() => openConnectionEditor(legacyConnection)}>{t('ssoLegacyEdit')}</Button>}
            {idp && (
              <Button type="link" size="small" disabled={busyKey === `idp-${idp.id}`} onClick={() => setIdpEditor(idp)}>
                {t('ssoSourceSettings')}
              </Button>
            )}
            {isLoginRow(row) && (
              <Tooltip
                title={row.linkedSource
                  ? t('ssoDeleteConnectionLinkedHint', { name: row.linkedSource.name })
                  : undefined}
              >
                {/* 禁用按钮不派发鼠标事件，由外层 span 承载 tooltip */}
                <span>
                  <Button
                    type="link"
                    size="small"
                    danger
                    disabled={row.linkedSource != null || deleting}
                    onClick={() => requestDeleteConnection(row.connection)}
                  >
                    {t('ssoDeleteConnection')}
                  </Button>
                </span>
              </Tooltip>
            )}
          </span>
        );
      },
    },
  ];

  const connectionEditorValue = connectionEditor === 'new' ? null : connectionEditor;
  const currentIdp = idpEditor ? idpById.get(idpEditor.id) : undefined;

  return (
    <div className="aw-sso-panel">
      <div className="sso-toolbar">
        <Button href="/workspaces/branding/login-config" onClick={(event) => { event.preventDefault(); navigate('/workspaces/branding/login-config'); }}>
          {t('ssoLoginConfiguration')}
        </Button>
        <Button type="primary" href="/workspaces/branding/identity-config" onClick={(event) => { event.preventDefault(); navigate('/workspaces/branding/identity-config'); }}>
          {t('ssoCreateIdentity')}
        </Button>
      </div>
      <Card
        className="aw-platform-message-card"
        title={(
          <div className="aw-config-card-title">
            <span>{showIdpsOnly ? t('ssoIdpSection') : directoryOnly ? t('mobile.directories') : section ? t('mobile.connections') : t('ssoConfiguredSection')}</span>
            <div className="aw-config-tags">
              <Tag className="aw-tag-gray">{t('ssoCountTag', { count: visibleRows.length })}</Tag>
            </div>
          </div>
        )}
      >
        <div className="sso-table-scroll">
          <Table<IdentityRow>
            className="sso-table"
            rowKey="key"
            size="small"
            columns={identityColumns}
            dataSource={visibleRows}
            loading={idpsQuery.isLoading || !referencesReady || directoriesQuery.isLoading}
            pagination={false}
            locale={{
              emptyText: showIdpsOnly ? (
                <div className="sso-empty">
                  <b>{t('ssoEmptyIdps')}</b>
                  <p>{t('ssoEmptyConfiguredHint')}</p>
                </div>
              ) : directoryOnly ? (
                <div className="sso-empty">
                  <b>{t('mobile.noDirectories')}</b>
                  <p>{t('mobile.setupDirectory')}</p>
                </div>
              ) : (
                <div className="sso-empty">
                  <b>{section ? t('ssoEmptyConnectionsTitle') : t('ssoEmptyConfiguredTitle')}</b>
                  <p>{t('ssoEmptyConfiguredHint')}</p>
                </div>
              ),
            }}
          />
        </div>
        {!directoryOnly && <p className="sso-hint">{t('ssoConnectionDisableHint')}</p>}
      </Card>

      {idpEditor && currentIdp && (
        <SsoIdpModal
          key={idpEditor.id}
          initialIdp={idpEditor}
          idp={currentIdp}
          connectionCount={connectionCountBySource.get(currentIdp.id) ?? 0}
          saving={savingIdp}
          toggling={!referencesReady || busyKey === `idp-${currentIdp.id}`}
          onToggle={() => void toggleIdp(currentIdp)}
          onCreateConnection={() => navigate(idpSetupPath(currentIdp.id))}
          onCancel={() => setIdpEditor(null)}
          onSubmit={(values) => void handleIdpSubmit(values)}
        />
      )}

      <SsoConnectionModal
        open={connectionEditor !== null}
        connection={connectionEditorValue}
        idps={idps}
        channelProvider={channelProvider}
        saving={savingConnection}
        onValuesChange={(keys) => setConnectionTouched((prev) => Array.from(new Set([...prev, ...keys])))}
        onCancel={() => {
          setConnectionEditor(null);
          setConnectionTouched([]);
        }}
        onSubmit={(values) => void handleConnectionSubmit(values)}
      />

      <SsoDirectoryModal
        open={directoryEditor !== null}
        source={directoryEditor}
        connections={connections}
        saving={savingDirectory}
        onCancel={() => setDirectoryEditor(null)}
        onSubmit={(values) => void handleDirectorySubmit(values)}
      />

      <ConnectionDetailModal
        row={detailRow && detailRow.kind === 'login' ? detailRow : null}
        purposeLabel={purposeLabel}
        statusLabel={loginStatusLabel}
        platformBaseUrl={platformBaseUrl}
        onClose={() => setDetailRow(null)}
      />

      <DirectoryDetailModal
        source={detailRow && detailRow.kind === 'directory' ? detailRow.source : null}
        connection={detailRow && detailRow.kind === 'directory' && detailRow.source.connectionId != null
          ? (connectionById.get(detailRow.source.connectionId) ?? null)
          : null}
        onClose={() => setDetailRow(null)}
      />
    </div>
  );
}

interface SsoIdpModalProps {
  initialIdp: FederationIdp;
  idp: FederationIdp;
  connectionCount: number;
  saving: boolean;
  toggling: boolean;
  onToggle: () => void;
  onCreateConnection: () => void;
  onCancel: () => void;
  onSubmit: (values: IdpFormValues) => void;
}

function SsoIdpModal({
  initialIdp,
  idp,
  connectionCount,
  saving,
  toggling,
  onToggle,
  onCreateConnection,
  onCancel,
  onSubmit,
}: SsoIdpModalProps) {
  const { t } = useTranslation('platform');
  const [form] = Form.useForm<IdpFormValues>();
  const statusHintId = useId();
  const enabled = idp.enabled === 1;
  const confirmDisable = enabled && connectionCount > 0;
  const switchControl = (
    <Switch
      size="small"
      aria-label={t('ssoToggleIdpAria', { name: idp.name })}
      aria-describedby={statusHintId}
      checked={enabled}
      disabled={saving || toggling}
      onChange={() => {
        if (!confirmDisable) onToggle();
      }}
    />
  );

  return (
    <Modal
      open
      title={t('ssoSourceSettings')}
      okText={t('ssoSaveIdp')}
      cancelText={t('cancel')}
      confirmLoading={saving}
      okButtonProps={{ disabled: toggling }}
      onOk={() => form.submit()}
      onCancel={onCancel}
      width={520}
      className="sso-modal"
    >
      <Form
        form={form}
        layout="vertical"
        initialValues={{ name: initialIdp.name, description: initialIdp.description ?? '' }}
        onFinish={onSubmit}
      >
        <Form.Item
          label={t('ssoIdpName')}
          name="name"
          rules={[{ required: true, whitespace: true, message: t('ssoIdpNameRequired') }]}
        >
          <Input maxLength={64} placeholder={t('ssoIdpNamePlaceholder')} />
        </Form.Item>
        <Form.Item label={t('ssoIdpDescription')} name="description">
          <Input.TextArea rows={3} maxLength={512} placeholder={t('ssoIdpDescriptionPlaceholder')} />
        </Form.Item>
      </Form>
      <div className="sso-switch-row">
        <div className="sso-switch-copy">
          <b>{t('ssoSourceEnabled')}</b>
          <p id={statusHintId}>{t('ssoSourceStatusImmediate')}</p>
          {connectionCount > 0 && <p>{t('ssoSourceSettingsImpact', { count: connectionCount })}</p>}
        </div>
        {confirmDisable ? (
          <Popconfirm
            title={t('ssoDisableIdpConfirm', { name: idp.name })}
            description={(
              <>
                <div>{t('ssoDisableIdpImpact', { connections: connectionCount })}</div>
                <div>{t('ssoSourceDefaultLoginImpact')}</div>
              </>
            )}
            okText={t('ssoConfirmDisable')}
            cancelText={t('cancel')}
            onConfirm={onToggle}
          >
            {switchControl}
          </Popconfirm>
        ) : switchControl}
      </div>
      {connectionCount > 0 && (
        <Button type="link" size="small" href={idpSetupPath(idp.id)} disabled={saving || toggling} onClick={(event) => {
          event.preventDefault();
          onCreateConnection();
        }}>
          {t('ssoCreateLinkedIdentity')}
        </Button>
      )}
    </Modal>
  );
}

interface SsoDirectoryModalProps {
  open: boolean;
  source: DirectorySource | null;
  connections: FederationConnection[];
  saving: boolean;
  onCancel: () => void;
  onSubmit: (values: DirectoryFormValues) => void;
}

function SsoDirectoryModal({ open, source, connections, saving, onCancel, onSubmit }: SsoDirectoryModalProps) {
  const { t } = useTranslation('platform');
  const [form] = Form.useForm<DirectoryFormValues>();

  useEffect(() => {
    if (!open) return;
    form.resetFields();
    form.setFieldsValue({
      name: source?.name ?? '',
      enabled: source?.enabled === 1,
      connectionId: source?.connectionId ?? null,
    });
  }, [open, source, form]);

  const connectionOptions = connections.map((connection) => ({
    value: connection.id,
    label: t('ssoConnectionOption', { id: connection.id, name: connection.name }),
  }));

  return (
    <Modal
      open={open}
      title={t('ssoEditDirectoryTitle')}
      okText={t('ssoSaveDirectory')}
      cancelText={t('cancel')}
      confirmLoading={saving}
      onOk={() => form.submit()}
      onCancel={onCancel}
      width={560}
      className="sso-modal"
      destroyOnClose
    >
      <Form form={form} layout="vertical" preserve={false} onFinish={onSubmit}>
        <Form.Item
          label={t('ssoDirectoryName')}
          name="name"
          rules={[{ required: true, whitespace: true, message: t('ssoDirectoryNameRequired') }]}
        >
          <Input maxLength={128} placeholder={t('ssoDirectoryNamePlaceholder')} />
        </Form.Item>
        <div className="sso-switch-row">
          <div className="sso-switch-copy">
            <b>{t('ssoDirectoryEnabled')}</b>
            <p>{t('ssoDirectoryEnabledHint')}</p>
          </div>
          <Form.Item name="enabled" valuePropName="checked" noStyle>
            <Switch size="small" aria-label={t('ssoDirectoryEnabled')} />
          </Form.Item>
        </div>
        <Form.Item
          label={t('ssoLinkedConnection')}
          name="connectionId"
          extra={t('ssoLinkedConnectionHint')}
        >
          <Select allowClear options={connectionOptions} placeholder={t('ssoNotLinked')} />
        </Form.Item>
        <p className="sso-hint">{t('ssoDirectorySecretLockedHint')}</p>
      </Form>
    </Modal>
  );
}

interface SsoConnectionModalProps {
  open: boolean;
  connection: FederationConnection | null;
  idps: FederationIdp[];
  channelProvider: string | null;
  saving: boolean;
  onValuesChange: (keys: string[]) => void;
  onCancel: () => void;
  onSubmit: (values: ConnectionFormValues) => void;
}

function SsoConnectionModal({
  open,
  connection,
  idps,
  channelProvider,
  saving,
  onValuesChange,
  onCancel,
  onSubmit,
}: SsoConnectionModalProps) {
  const { t } = useTranslation('platform');
  const [form] = Form.useForm<ConnectionFormValues>();
  const [protocol, setProtocol] = useState<FederationProtocol>('SAML2');
  const editing = Boolean(connection);
  const defaultIdpId = idps[0]?.id;
  const isSaml = protocol === 'SAML2';

  useEffect(() => {
    if (!open) return;
    form.resetFields();
    if (connection) {
      // 未知协议不会进入编辑态（列表只对 OIDC/SAML2 提供编辑），这里仍保留原值展示语义。
      const nextProtocol: FederationProtocol = connection.protocol === 'OIDC' ? 'OIDC' : 'SAML2';
      setProtocol(nextProtocol);
      form.setFieldsValue({
        idpId: connection.idpId,
        protocol: nextProtocol,
        name: connection.name,
        enabled: connection.enabled === 1,
        issuer: connection.issuer ?? '',
        samlSsoUrl: connection.samlSsoUrl ?? '',
        samlCert: connection.samlCert ?? '',
        oidcAuthorizeUrl: connection.oidcAuthorizeUrl ?? '',
        oidcTokenUrl: connection.oidcTokenUrl ?? '',
        oidcJwksUrl: connection.oidcJwksUrl ?? '',
        clientId: connection.clientId ?? '',
        // 永不回显明文密钥：编辑态只看到“已配置”提示。
        clientSecret: '',
        scopes: connection.scopes ?? '',
        subjectClaim: connection.subjectClaim ?? '',
        nameClaim: connection.nameClaim ?? '',
        emailClaim: connection.emailClaim ?? '',
        usernameClaim: connection.usernameClaim ?? '',
        feishuUserIdClaim: connection.feishuUserIdClaim ?? '',
        autoProvision: connection.autoProvision,
        bindExistingByUsername: connection.bindExistingByUsername,
        defaultLogin: connection.defaultLogin,
        allowedTenants: connection.allowedTenants ?? '',
      });
      return;
    }
    setProtocol('SAML2');
    form.setFieldsValue({
      idpId: defaultIdpId,
      protocol: 'SAML2',
      name: '',
      enabled: false,
      issuer: '',
      samlSsoUrl: '',
      samlCert: '',
      oidcAuthorizeUrl: '',
      oidcTokenUrl: '',
      oidcJwksUrl: '',
      clientId: '',
      clientSecret: '',
      scopes: '',
      subjectClaim: '',
      nameClaim: '',
      emailClaim: '',
      usernameClaim: '',
      feishuUserIdClaim: '',
      autoProvision: false,
      bindExistingByUsername: false,
      defaultLogin: false,
      allowedTenants: '',
    });
  }, [open, connection, defaultIdpId, form]);

  const idpOptions = idps.map((idp) => ({ value: idp.id, label: idp.name }));
  const channelIsFeishu = channelProvider === 'FEISHU';
  const channelIsDingtalk = channelProvider === 'DINGTALK';

  return (
    <Modal
      open={open}
      title={editing ? t('ssoEditConnection') : t('ssoAddConnection')}
      okText={t('ssoSaveConnection')}
      cancelText={t('cancel')}
      confirmLoading={saving}
      onOk={() => form.submit()}
      onCancel={onCancel}
      width={760}
      className="sso-modal"
      destroyOnClose
    >
      <Form
        form={form}
        layout="vertical"
        preserve={false}
        onValuesChange={(changed) => onValuesChange(Object.keys(changed))}
        onFinish={onSubmit}
      >
        <SectionTitle>{t('ssoBasicInfo')}</SectionTitle>
        <div className="sso-form-grid">
          <Form.Item
            label={t('ssoIdp')}
            name="idpId"
            rules={[{ required: true, message: t('ssoIdpRequired') }]}
          >
            <Select
              disabled={editing}
              options={idpOptions}
              placeholder={t('ssoIdpPlaceholder')}
            />
          </Form.Item>
          <Form.Item
            label={t('ssoProtocol')}
            name="protocol"
            rules={[{ required: true, message: t('ssoProtocolRequired') }]}
          >
            <Select
              disabled={editing}
              onChange={(value: FederationProtocol) => setProtocol(value)}
              options={[
                { value: 'SAML2', label: t('ssoProtocolSaml') },
                { value: 'OIDC', label: t('ssoProtocolOidc') },
              ]}
            />
          </Form.Item>
        </div>
        <Form.Item
          label={t('ssoConnectionName')}
          name="name"
          extra={t('ssoConnectionNameHint')}
          rules={[{ required: true, whitespace: true, message: t('ssoConnectionNameRequired') }]}
        >
          <Input maxLength={64} placeholder={t('ssoConnectionNamePlaceholder')} />
        </Form.Item>

        <SectionTitle>{t('ssoProtocolConfig')}</SectionTitle>
        <Form.Item
          label={t('ssoIssuer')}
          name="issuer"
          rules={[{ required: true, whitespace: true, message: t('ssoIssuerRequired') }]}
        >
          <Input
            placeholder={isSaml ? t('ssoIssuerSamlPlaceholder') : t('ssoIssuerOidcPlaceholder')}
          />
        </Form.Item>

        {isSaml ? (
          <>
            <Form.Item
              label={t('ssoSamlSsoUrl')}
              name="samlSsoUrl"
              rules={[{ required: true, whitespace: true, message: t('ssoSamlSsoUrlRequired') }]}
            >
              <Input placeholder={t('ssoSamlSsoUrlPlaceholder')} />
            </Form.Item>
            <Form.Item
              label={t('ssoSamlCert')}
              name="samlCert"
              extra={t('ssoSamlCertHint')}
              rules={[{ required: true, whitespace: true, message: t('ssoSamlCertRequired') }]}
            >
              <Input.TextArea rows={4} placeholder={t('ssoSamlCertPlaceholder')} />
            </Form.Item>
          </>
        ) : (
          <>
            <div className="sso-form-grid">
              <Form.Item
                label={t('ssoOidcAuthorizeUrl')}
                name="oidcAuthorizeUrl"
                rules={[{ required: true, whitespace: true, message: t('ssoOidcAuthorizeUrlRequired') }]}
              >
                <Input placeholder={t('ssoOidcAuthorizeUrlPlaceholder')} />
              </Form.Item>
              <Form.Item
                label={t('ssoOidcTokenUrl')}
                name="oidcTokenUrl"
                rules={[{ required: true, whitespace: true, message: t('ssoOidcTokenUrlRequired') }]}
              >
                <Input placeholder={t('ssoOidcTokenUrlPlaceholder')} />
              </Form.Item>
              <Form.Item
                label={t('ssoOidcJwksUrl')}
                name="oidcJwksUrl"
                rules={[{ required: true, whitespace: true, message: t('ssoOidcJwksUrlRequired') }]}
              >
                <Input placeholder={t('ssoOidcJwksUrlPlaceholder')} />
              </Form.Item>
              <Form.Item
                label={t('ssoClientId')}
                name="clientId"
                rules={[{ required: true, whitespace: true, message: t('ssoClientIdRequired') }]}
              >
                <Input placeholder={t('ssoClientIdPlaceholder')} />
              </Form.Item>
              <Form.Item
                label={t('ssoClientSecret')}
                name="clientSecret"
                extra={editing && connection?.clientSecretConfigured ? t('ssoClientSecretKeepHint') : undefined}
                rules={editing ? [] : [{ required: true, whitespace: true, message: t('ssoClientSecretRequired') }]}
              >
                <Input.Password
                  autoComplete="new-password"
                  placeholder={editing ? t('ssoClientSecretPlaceholder') : t('ssoClientSecretCreatePlaceholder')}
                />
              </Form.Item>
              <Form.Item label={t('ssoScopes')} name="scopes">
                <Input placeholder={t('ssoScopesPlaceholder')} />
              </Form.Item>
            </div>
            <Form.Item
              label={t('ssoAllowedTenants')}
              name="allowedTenants"
              extra={t('ssoAllowedTenantsHint')}
            >
              <Input placeholder={t('ssoAllowedTenantsPlaceholder')} />
            </Form.Item>
          </>
        )}

        <SectionTitle>{t('ssoAttributeMapping')}</SectionTitle>
        <p className="sso-hint sso-hint-tight">{t('ssoAttributeHint')}</p>
        <div className="sso-form-grid">
          <Form.Item label={t('ssoSubjectClaim')} name="subjectClaim">
            <Input placeholder={t('ssoSubjectClaimPlaceholder')} />
          </Form.Item>
          <Form.Item label={t('ssoNameClaim')} name="nameClaim">
            <Input placeholder={t('ssoNameClaimPlaceholder')} />
          </Form.Item>
          <Form.Item label={t('ssoEmailClaim')} name="emailClaim">
            <Input placeholder={t('ssoEmailClaimPlaceholder')} />
          </Form.Item>
          <Form.Item
            label={t('ssoUsernameClaim')}
            name="usernameClaim"
            extra={t('ssoUsernameClaimHint')}
          >
            <Input placeholder={t('ssoUsernameClaimPlaceholder')} maxLength={128} />
          </Form.Item>
          <Form.Item
            label={t('ssoFeishuUserIdClaim')}
            name="feishuUserIdClaim"
            extra={channelIsFeishu
              ? t('ssoFeishuClaimHintActive')
              : t('ssoFeishuClaimHintInactive', {
                channel: channelIsDingtalk ? t('ssoChannelDingtalk') : t('ssoChannelUnknown'),
              })}
          >
            <Input placeholder={t('ssoFeishuUserIdClaimPlaceholder')} maxLength={128} />
          </Form.Item>
        </div>

        <SectionTitle>{t('ssoConnectionStatus')}</SectionTitle>
        <div className="sso-switch-row">
          <div className="sso-switch-copy">
            <b>{t('ssoEnableConnection')}</b>
            <p>{t('ssoEnableConnectionHint')}</p>
          </div>
          <Form.Item name="enabled" valuePropName="checked" noStyle>
            <Switch size="small" aria-label={t('ssoEnableConnection')} />
          </Form.Item>
        </div>
        <Form.Item noStyle shouldUpdate={(prev, next) => prev.enabled !== next.enabled}>
          {({ getFieldValue }) => (
            <div className="sso-switch-row">
              <div className="sso-switch-copy">
                <b>{t('ssoDefaultLoginLabel')}</b>
                <p>{t('ssoDefaultLoginHint')}</p>
              </div>
              <Form.Item name="defaultLogin" valuePropName="checked" noStyle>
                <Switch size="small" aria-label={t('ssoDefaultLoginLabel')} disabled={!getFieldValue('enabled')} />
              </Form.Item>
            </div>
          )}
        </Form.Item>
        <div className="sso-switch-row">
          <div className="sso-switch-copy">
            <b>{t('ssoAutoProvisionLabel')}</b>
            <p>{t('ssoAutoProvisionHint')}</p>
          </div>
          <Form.Item name="autoProvision" valuePropName="checked" noStyle>
            <Switch size="small" aria-label={t('ssoAutoProvisionLabel')} />
          </Form.Item>
        </div>
        <Form.Item noStyle shouldUpdate={(prev, next) => prev.usernameClaim !== next.usernameClaim}>
          {({ getFieldValue }) => (
            <div className="sso-switch-row">
              <div className="sso-switch-copy">
                <b>{t('ssoBindExistingLabel')}</b>
                <p>{t('ssoBindExistingHint')}</p>
              </div>
              <Form.Item name="bindExistingByUsername" valuePropName="checked" noStyle>
                <Switch
                  size="small"
                  aria-label={t('ssoBindExistingLabel')}
                  // 新建连接默认跟随用户标识声明，未手填也可启用；既有连接没有声明时必须先显式配置。
                  disabled={editing && !text(getFieldValue('usernameClaim'))}
                />
              </Form.Item>
            </div>
          )}
        </Form.Item>
        {!editing && <p className="sso-hint">{t('ssoNewConnectionDisabledHint')}</p>}
        {editing && <p className="sso-hint">{t('ssoEditLockedHint')}</p>}
      </Form>
    </Modal>
  );
}

interface ConnectionDetailModalProps {
  row: Extract<IdentityRow, { kind: 'login' }> | null;
  purposeLabel: (purpose: ConfiguredPurpose) => string;
  statusLabel: (connection: FederationConnection) => string;
  platformBaseUrl: string;
  onClose: () => void;
}

function ConnectionDetailModal({ row, purposeLabel, statusLabel, platformBaseUrl, onClose }: ConnectionDetailModalProps) {
  const { t } = useTranslation('platform');
  const connection = row?.connection ?? null;
  const callbackUrl = connection
    ? federationCallbackUrl(connection.id, connection.protocol, platformBaseUrl)
    : '';
  const callbackHint = connection
    ? (connection.protocol === 'SAML2' ? t('ssoSamlCallbackHint') : t('ssoOidcCallbackHint'))
    : '';

  const items = connection ? [
    { key: 'name', label: t('ssoConnectionName'), children: connection.name },
    { key: 'id', label: t('ssoConnectionIdLabel'), children: `#${connection.id}` },
    { key: 'purpose', label: t('ssoPurpose'), children: purposeLabel(row?.purpose ?? 'login') },
    {
      key: 'protocol',
      label: t('ssoProtocol'),
      children: connection.protocol === 'SAML2'
        ? t('ssoProtocolSaml')
        : connection.protocol === 'OIDC'
          ? t('ssoProtocolOidc')
          : connection.protocol,
    },
    { key: 'status', label: t('ssoStatus'), children: statusLabel(connection) },
    { key: 'idp', label: t('ssoIdp'), children: connection.idpName || t('ssoValueMissing') },
    { key: 'issuer', label: t('ssoIssuer'), children: connection.issuer || t('ssoValueMissing') },
    ...(connection.protocol === 'OIDC' ? [
      { key: 'authorize', label: t('ssoOidcAuthorizeUrl'), children: connection.oidcAuthorizeUrl || t('ssoValueMissing') },
      { key: 'token', label: t('ssoOidcTokenUrl'), children: connection.oidcTokenUrl || t('ssoValueMissing') },
      { key: 'jwks', label: t('ssoOidcJwksUrl'), children: connection.oidcJwksUrl || t('ssoValueMissing') },
      { key: 'clientId', label: t('ssoClientId'), children: connection.clientId || t('ssoValueMissing') },
      {
        key: 'clientSecret',
        label: t('ssoClientSecret'),
        children: connection.clientSecretConfigured
          ? t('ssoDirectoryCredentialConfigured', { hint: '' })
          : t('ssoDirectoryCredentialMissing'),
      },
      { key: 'scopes', label: t('ssoScopes'), children: connection.scopes || t('ssoValueMissing') },
      { key: 'tenants', label: t('ssoAllowedTenants'), children: connection.allowedTenants || t('ssoValueMissing') },
    ] : [
      { key: 'samlUrl', label: t('ssoSamlSsoUrl'), children: connection.samlSsoUrl || t('ssoValueMissing') },
      { key: 'samlCert', label: t('ssoSamlCert'), children: connection.samlCert || t('ssoValueMissing') },
    ]),
    {
      key: 'callback',
      label: t('ssoCallbackTitle'),
      children: (
        <span className="sso-code-line">
          <code>{callbackUrl}</code>
          <Typography.Text copyable={{ text: callbackUrl }} aria-label={t('ssoCopyCallback')} />
        </span>
      ),
    },
    { key: 'subject', label: t('ssoSubjectClaim'), children: connection.subjectClaim || t('ssoValueMissing') },
    { key: 'nameClaim', label: t('ssoNameClaim'), children: connection.nameClaim || t('ssoValueMissing') },
    { key: 'email', label: t('ssoEmailClaim'), children: connection.emailClaim || t('ssoValueMissing') },
    { key: 'username', label: t('ssoUsernameClaim'), children: connection.usernameClaim || t('ssoValueMissing') },
    { key: 'feishu', label: t('ssoFeishuUserIdClaim'), children: connection.feishuUserIdClaim || t('ssoValueMissing') },
    { key: 'autoProvision', label: t('ssoAutoProvisionLabel'), children: connection.autoProvision ? t('ssoYes') : t('ssoNo') },
    { key: 'bind', label: t('ssoBindExistingLabel'), children: connection.bindExistingByUsername ? t('ssoYes') : t('ssoNo') },
    { key: 'default', label: t('ssoDefaultLogin'), children: connection.defaultLogin ? t('ssoYes') : t('ssoNo') },
  ] : [];

  return (
    <Modal
      open={connection != null}
      title={t('ssoConnectionDetailTitle')}
      width={680}
      className="sso-modal"
      footer={<Button onClick={onClose}>{t('ssoDetailClose')}</Button>}
      onCancel={onClose}
    >
      {connection && (
        <>
          <Descriptions column={1} size="small" bordered items={items} />
          <p className="sso-hint">{callbackHint}</p>
          <p className="sso-hint">{t('ssoCallbackDeployHint')}</p>
        </>
      )}
    </Modal>
  );
}

interface DirectoryDetailModalProps {
  source: DirectorySource | null;
  connection: FederationConnection | null;
  onClose: () => void;
}

function DirectoryDetailModal({ source, connection, onClose }: DirectoryDetailModalProps) {
  const { t } = useTranslation('platform');
  const query = useQuery({
    queryKey: ['platform', 'directory', 'source', source?.id],
    queryFn: () => fetchDirectorySource(source!.id),
    enabled: source != null,
    retry: false,
  });
  const detail = query.data ?? source;

  const sourceTypeLabel = (sourceType: string | null | undefined): string => {
    const key = sourceType ? SOURCE_TYPE_KEYS[sourceType.toUpperCase()] : undefined;
    return key ? t(key) : (sourceType || t('ssoTypeUnknown'));
  };

  const items = detail ? [
    { key: 'name', label: t('ssoDirectoryName'), children: detail.name },
    { key: 'id', label: t('ssoDirectoryIdLabel'), children: `#${detail.id}` },
    {
      key: 'purpose',
      label: t('ssoPurpose'),
      children: detail.connectionId != null ? t('ssoPurposeMixed') : t('ssoPurposeDirectory'),
    },
    { key: 'type', label: t('ssoType'), children: sourceTypeLabel(detail.sourceType) },
    {
      key: 'status',
      label: t('ssoStatus'),
      children: detail.enabled === 1 ? t('ssoStatusEnabled') : t('ssoStatusDisabled'),
    },
    {
      key: 'linked',
      label: t('ssoLinkedConnection'),
      children: detail.connectionId == null
        ? t('ssoNotLinked')
        : `#${detail.connectionId} ${detail.connectionName || connection?.name || t('ssoValueMissing')}`,
    },
    { key: 'tenant', label: t('ssoDirectoryTenantScope'), children: detail.tenantScope || t('ssoValueMissing') },
    {
      key: 'credential',
      label: t('ssoDirectoryCredential'),
      children: detail.credentialConfigured
        ? t('ssoDirectoryCredentialConfigured', { hint: detail.credentialHint ?? '' })
        : t('ssoDirectoryCredentialMissing'),
    },
    {
      key: 'lastSync',
      label: t('ssoDirectoryLastSync'),
      children: detail.lastSuccessfulSyncAt
        ? formatDateTime(detail.lastSuccessfulSyncAt)
        : t('ssoDirectoryNeverSynced'),
    },
  ] : [];

  return (
    <Modal
      open={source != null}
      title={t('ssoDirectoryDetailTitle')}
      width={680}
      className="sso-modal"
      footer={<Button onClick={onClose}>{t('ssoDetailClose')}</Button>}
      onCancel={onClose}
    >
      {query.error ? (
        <NoticeTip
          kind="error"
          title={t('ssoDirectoryDetailLoadFailed')}
          detail={query.error instanceof Error ? query.error.message : t('retryLater')}
          action={<Button size="small" onClick={() => { void query.refetch(); }}>{t('ssoRetry')}</Button>}
        />
      ) : (
        <Descriptions
          column={1}
          size="small"
          bordered
          items={items}
        />
      )}
    </Modal>
  );
}
