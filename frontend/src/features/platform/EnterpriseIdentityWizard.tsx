import { useEffect, useRef, useState, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { useInRouterContext, useNavigate } from 'react-router-dom';
import { useAuthStore } from '@/shared/auth/store';
import { formatDateTime } from '@/shared/i18n/format';
import { ApiError } from '@/shared/types/common';
import {
  Alert,
  AutoComplete,
  Button,
  Card,
  Checkbox,
  Descriptions,
  Form,
  Input,
  InputNumber,
  Modal,
  Popconfirm,
  Radio,
  Select,
  Space,
  Steps,
  Switch,
  Typography,
  message,
} from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { Table } from '@/shared/theme/ThemedTable';
import { resolvePlatformBaseUrl } from './platformBaseUrl';
import type { PlatformBranding } from './brandingApi';
import {
  fetchDirectorySource,
  fetchFederationConnections,
  createFederationIdp,
  createFederationConnection,
  federationCallbackUrl,
  updateDirectorySource,
  updateFederationConnection,
  type FederationConnection,
  type FederationIdp,
  type FederationProtocol,
  type DirectorySource,
  type CreateConnectionParams,
} from './ssoApi';
import {
  inspectSamlPublicMetadata,
  type SamlSigningCertificate,
  getDirectorySourceSchema,
  getFederationVerification,
  startFederationTest,
  testFederationCredentials,
  type DirectorySourceSchema,
  type FederationVerification,
  rollbackDirectoryConfiguration,
  revokeScimCredential,
  reserveFederationConnection,
  getFederationSpMetadata,
  checkDirectorySource,
  createDirectorySource,
  getDirectoryConfiguration,
  getDirectoryMappingTargets,
  issueScimCredential,
  saveDirectoryConfiguration,
  type DirectoryCheck,
  type DirectoryConfiguration,
} from './enterpriseDirectoryApi';
import {
  downloadIdentityFile,
  IDENTITY_SOURCES,
  identitySteps,
  parseDictionaryText,
  parseMappingFile,
  parseOidcDiscovery,
  parseSamlMetadata,
  sourceCapabilities,
  type DirectoryMapping,
  type IdentityPurpose,
  type IdentitySource,
} from './enterpriseIdentity';
import './enterpriseIdentity.css';
import { DirectoryRoleRulesEditor } from './DirectoryRoleRulesEditor';
import { DirectoryEventCredentialsPanel } from './DirectoryEventCredentialsPanel';
import { beginSsoLogin } from '@/features/auth/ssoApi';
import { NamedIdentityGuide } from './NamedIdentityGuide';

export interface IdentityWizardRequest {
  sequence: number;
  action: 'new' | 'login' | 'directory';
  id?: number;
}
interface Props {
  standalone?: boolean;
  initialIdpId?: number;
  headerExtra?: ReactNode;
  verificationReturnId?: number;
  request?: IdentityWizardRequest;
  onBusyChange?: (busy: boolean) => void;
  idps: FederationIdp[];
  connections: FederationConnection[];
  directories: DirectorySource[];
  branding?: PlatformBranding | null;
  onIdpWriteAttempt?: () => void;
  onSaved: () => Promise<void>;
}
const fieldNames = Object.fromEntries(
  [
    'name',
    'issuer',
    'clientId',
    'clientSecret',
    'samlSsoUrl',
    'samlCert',
    'samlSecondaryCert',
    'oidcAuthorizeUrl',
    'oidcTokenUrl',
    'oidcJwksUrl',
    'scopes',
    'subjectClaim',
    'nameClaim',
    'emailClaim',
    'usernameClaim',
    'allowedTenants',
    'tenantScope',
    'directoryCredential',
  ].map((value) => [value, value]),
);
const usesDictionary = (rule: DirectoryMapping) =>
  rule.transform === 'DICTIONARY';
const usesDefault = (rule: DirectoryMapping) => rule.emptyPolicy === 'DEFAULT';
const purposeValues: IdentityPurpose[] = ['LOGIN', 'DIRECTORY', 'MIXED'];
const protocolFields = [
  'agentId',
  'url',
  'baseDn',
  'bindDn',
  'userFilter',
  'subjectAttribute',
  'nameAttribute',
  'mailAttribute',
  'userInfoUrl',
  'clientAuthentication',
  'pkceEnabled',
  'tenantClaim',
  'samlSloUrl',
  'samlSloBinding',
  'samlSloResponseUrl',
  'spSigningCertificate',
  'samlIdpInitiatedEnabled',
  'oidcEndSessionUrl',
  'additionalAudiences',
] as const;
const directoryFields = [
  'appId',
  'rootDepartmentId',
  'url',
  'bindDn',
  'userBaseDn',
  'groupBaseDn',
  'organizationBaseDn',
  'userFilter',
  'groupFilter',
  'organizationFilter',
  'stableIdAttribute',
  'syncIntervalMinutes',
  'batchDisableLimit',
  'batchDisableRatio',
  'attributePriority',
  'eventReceiverId',
] as const;
const officialLinks: Partial<Record<IdentitySource, string>> = {
  DINGTALK: 'https://open.dingtalk.com/document/',
  FEISHU: 'https://open.feishu.cn/document/',
  WECOM: 'https://developer.work.weixin.qq.com/document/',
  OIDC: 'https://openid.net/specs/openid-connect-discovery-1_0.html',
  SAML2: 'https://docs.oasis-open.org/security/saml/v2.0/',
  OAUTH2: 'https://www.rfc-editor.org/rfc/rfc6749',
  CAS: 'https://apereo.github.io/cas/7.2.x/protocol/CAS-Protocol-Specification.html',
  LDAP: 'https://www.openldap.org/doc/admin26/',
  AD: 'https://learn.microsoft.com/en-us/windows-server/identity/ad-ds/',
  SCIM: 'https://www.rfc-editor.org/rfc/rfc7644',
};

type WizardMemory = {
  source: IdentitySource;
  purpose: IdentityPurpose;
  step: number;
  connection: FederationConnection | null;
  directory: DirectorySource | null;
  configuration: DirectoryConfiguration | null;
  targets: string[];
  mappings: DirectoryMapping[];
  sourceSchema: DirectorySourceSchema | null;
  savedForm: string | null;
  values: Record<string, unknown>;
};
let retainedNavigation: {
  userId: number | undefined;
  memory: WizardMemory;
} | null = null;
useAuthStore.subscribe((state, previous) => {
  if (!state.accessToken || state.user?.id !== previous.user?.id)
    retainedNavigation = null;
});
function LoginConfigurationLink({
  onLeave,
  label,
}: {
  onLeave: () => void;
  label: string;
}) {
  return useInRouterContext() ? (
    <RouterLoginConfigurationLink onLeave={onLeave} label={label} />
  ) : (
    <Button href="/workspaces/branding/login-config">{label}</Button>
  );
}
function RouterLoginConfigurationLink({
  onLeave,
  label,
}: {
  onLeave: () => void;
  label: string;
}) {
  const navigate = useNavigate();
  return (
    <Button
      href="/workspaces/branding/login-config"
      onClick={(event) => {
        event.preventDefault();
        onLeave();
        navigate('/workspaces/branding/login-config');
      }}
    >
      {label}
    </Button>
  );
}
export function EnterpriseIdentityWizard({
  standalone = false,
  initialIdpId,
  headerExtra,
  verificationReturnId,
  request,
  onBusyChange,
  idps,
  connections,
  directories,
  branding,
  onIdpWriteAttempt,
  onSaved,
}: Props) {
  const { t } = useTranslation('identity');
  const wizardElement = useRef<HTMLDivElement>(null);
  const handledRequest = useRef<number | null>(null);
  const showSavedSelectors = !standalone;
  const loadSequence = useRef(0);
  const actionSequence = useRef(0);
  const pendingIdpId = useRef<number>();
  const uncertainIdpWrite = useRef(false);
  const [form] = Form.useForm();
  Form.useWatch([], form);
  const [savedForm, setSavedForm] = useState<string | null>(null);
  const [source, setSource] = useState<IdentitySource>('DINGTALK');
  const [purpose, setPurpose] = useState<IdentityPurpose>('MIXED');
  const purposeMemory = useRef<
    Partial<Record<IdentitySource, IdentityPurpose>>
  >({});
  const [sourceSchema, setSourceSchema] =
    useState<DirectorySourceSchema | null>(null);
  const [verification, setVerification] =
    useState<FederationVerification | null>(null);
  const [testCredentialsOpen, setTestCredentialsOpen] = useState(false);
  const [testCredentialForm] = Form.useForm<{
    username: string;
    password: string;
  }>();
  const [step, setStep] = useState(0);
  const [connection, setConnection] = useState<FederationConnection | null>(
    null,
  );
  const [directory, setDirectory] = useState<DirectorySource | null>(null);
  const activeConnection = useRef<{ id?: number; version?: number }>({});
  activeConnection.current = {
    id: connection?.id,
    version: connection?.version,
  };
  const directoryIdRef = useRef<number | null>(null);
  directoryIdRef.current = directory?.id ?? null;
  const [configuration, setConfiguration] =
    useState<DirectoryConfiguration | null>(null);
  const [targets, setTargets] = useState<string[]>([]);
  const [mappings, setMappings] = useState<DirectoryMapping[]>([]);
  const [dictionaryInputs, setDictionaryInputs] = useState<
    Record<string, string>
  >({});
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [rollbackVersion, setRollbackVersion] = useState<number | null>(null);
  const [check, setCheck] = useState<DirectoryCheck | null>(null);
  const [material, setMaterial] = useState<Record<string, string> | null>(null);
  const [materialCertificates, setMaterialCertificates] = useState<
    SamlSigningCertificate[]
  >([]);
  const [materialProtocolConfig, setMaterialProtocolConfig] = useState<
    Record<string, string>
  >({});
  const [spMetadata, setSpMetadata] = useState<{
    entityId: string;
    acsUrl: string;
    metadataXml: string;
  } | null>(null);
  const [spConfirmed, setSpConfirmed] = useState(false);
  const [scimCredential, setScimCredential] = useState<{
    token: string;
    baseUrl: string;
  } | null>(null);
  const fileInput = useRef<HTMLInputElement>(null);
  const mappingInput = useRef<HTMLInputElement>(null);
  const gateway = source === 'KERBEROS' || source === 'WSFED';
  const gatewayProtocol = Form.useWatch('gatewayProtocol', form) ?? 'OIDC';
  const protocol = (gateway ? gatewayProtocol : source) as FederationProtocol;
  const isDirectory = purpose !== 'LOGIN';
  const isLogin = purpose !== 'DIRECTORY';
  const steps = identitySteps(purpose);
  const current = steps[Math.min(step, steps.length - 1)];
  const isMappingStep = current === 'mapping';
  const baseUrl = resolvePlatformBaseUrl(branding);
  const callback = connection
    ? federationCallbackUrl(connection.id, connection.protocol, baseUrl)
    : null;
  const credentialLogin =
    connection?.protocol === 'LDAP' || connection?.protocol === 'AD';
  const hasVerificationReturn = useRef(false);
  const verifiedReturnId = verificationReturnId ?? Number(
    new URLSearchParams(window.location.search).get('verified'),
  );
  const editingExisting = standalone && (request?.action === 'login' || request?.action === 'directory' || verifiedReturnId > 0);
  const editingName = request?.action === 'directory' ? directory?.name : connection?.name ?? directory?.name;
  const initialIdp = idps.find((item) => item.id === initialIdpId);
  const initialName = initialIdp && !connections.some((item) => item.name === initialIdp.name)
    ? initialIdp.name
    : undefined;
  const title = editingExisting && editingName
    ? t('editingTitle', { name: editingName })
    : initialIdp
      ? t('sourceTitle', { name: initialIdp.name })
      : t('title');
  const isSaml = protocol === 'SAML2';
  const isOidc = protocol === 'OIDC';
  const isScim = source === 'SCIM';
  const hasEvents = ['DINGTALK', 'FEISHU', 'WECOM'].includes(source);
  const publicMaterialProtocol = isSaml || isOidc;
  const hasClient = !['CAS', 'LDAP', 'AD'].includes(protocol);
  const hasSecret = protocol !== 'CAS';
  const hasEndpoints = ['OIDC', 'OAUTH2', 'CAS'].includes(protocol);
  const discoveryUrl = form.getFieldValue('issuer')
    ? `${String(form.getFieldValue('issuer')).replace(/\/$/, '')}/.well-known/openid-configuration`
    : '';
  const numericDirectoryFields = new Set([
    'syncIntervalMinutes',
    'batchDisableLimit',
    'batchDisableRatio',
    'attributePriority',
  ]);
  const numberStep = (key: string) => (key === 'batchDisableRatio' ? 0.01 : 1);
  const minimumDirectoryValue = (key: string) =>
    key === 'attributePriority' ? undefined : 0;
  const maximumDirectoryValue = (key: string) =>
    key === 'batchDisableRatio' ? 1 : undefined;
  const sourceDirectories = directories.filter(
    (item) => item.sourceType === source,
  );

  const memories = useRef(new Map<string, WizardMemory>());
  const currentMemory = (): WizardMemory => ({
    source,
    purpose,
    step,
    connection,
    directory,
    configuration,
    targets,
    mappings,
    sourceSchema,
    savedForm,
    values: form.getFieldsValue(true),
  });
  const remember = () =>
    memories.current.set(
      connection
        ? `login:${connection.id}`
        : directory
          ? `directory:${directory.id}`
          : `new:${source}`,
      currentMemory(),
    );
  const restore = (memory: WizardMemory) => {
    setSource(memory.source);
    setPurpose(memory.purpose);
    setStep(memory.step);
    setConnection(memory.connection);
    setDirectory(memory.directory);
    setConfiguration(memory.configuration);
    setTargets(memory.targets);
    setMappings(memory.mappings);
    setDictionaryInputs({});
    setSourceSchema(memory.sourceSchema ?? null);
    setSavedForm(memory.savedForm);
    setError(null);
    setCheck(null);
    setMaterial(null);
    form.resetFields();
    form.setFieldsValue(memory.values);
    if (standalone && !memory.connection) {
      form.setFieldValue('idpId', pendingIdpId.current ?? initialIdpId);
    }
  };
  useEffect(() => {
    const retained = retainedNavigation;
    if (!standalone && retained && retained.userId === useAuthStore.getState().user?.id) {
      retainedNavigation = null;
      restore(retained.memory);
    }
  }, []);
  const showError = (e: unknown) => {
    const raw = e instanceof Error ? e.message : '';
    const [key, detail] = raw.split(': ');
    setError(
      key.startsWith('materials.') || key.startsWith('mapping.')
        ? `${t(key as 'materials.invalidMetadata')}${detail ? `: ${detail}` : ''}`
        : raw || t('error'),
    );
  };
  const reset = (next: IdentitySource, discard = false) => {
    loadSequence.current++;
    remember();
    const remembered = memories.current.get(`new:${next}`);
    if (!discard && remembered && next !== source) {
      restore(remembered);
      return;
    }
    purposeMemory.current[source] = purpose;
    setSource(next);
    setPurpose(
      purposeMemory.current[next] ??
        (sourceCapabilities(next).includes('MIXED')
          ? 'MIXED'
          : sourceCapabilities(next)[0]),
    );
    setSavedForm(null);
    setStep(0);
    setConnection(null);
    setDirectory(null);
    setConfiguration(null);
    setTargets([]);
    setMappings([]);
    setDictionaryInputs({});
    setCheck(null);
    setSourceSchema(null);
    setVerification(null);
    setError(null);
    setMaterial(null);
    setMaterialCertificates([]);
    setMaterialProtocolConfig({});
    setSpMetadata(null);
    setSpConfirmed(false);
    form.resetFields();
    form.setFieldsValue({
      enabled: false,
      gatewayProtocol: 'OIDC',
      idpId: pendingIdpId.current ?? initialIdpId ??
        (!standalone && idps.length === 1 ? idps[0].id : undefined),
    });
  };
  const loadDirectory = async (item: DirectorySource) => {
    const sequence = ++loadSequence.current;
    setDirectory(item);
    setSourceSchema(null);
    setConfiguration(null);
    setTargets([]);
    setMappings([]);
    setDictionaryInputs({});
    setCheck(null);
    const [config, writable] = await Promise.all([
      getDirectoryConfiguration(item.id),
      getDirectoryMappingTargets(item.id),
    ]);
    if (sequence !== loadSequence.current) return;
    setConfiguration(config);
    setMappings(config.mappings);
    setDictionaryInputs({});
    setTargets(writable);
    if (config.checkedVersion === config.version) {
      try {
        setSourceSchema(await getDirectorySourceSchema(item.id));
      } catch (e) {
        showError(e);
      }
    }
    if (sequence !== loadSequence.current) return;
    form.setFieldsValue({
      directoryConfig: config.config,
      directoryCredential: '',
      tenantScope: item.tenantScope ?? '',
      name: item.name,
      associatedConnectionId: item.connectionId ?? undefined,
    });
    setSavedForm(JSON.stringify(form.getFieldsValue(true)));
  };
  const editConnection = async (
    id: number,
    fresh?: FederationConnection,
    replace = false,
  ) => {
    remember();
    const remembered = replace
      ? undefined
      : memories.current.get(`login:${id}`);
    if (remembered) {
      restore(remembered);
      return;
    }
    const item = fresh ?? connections.find((value) => value.id === id);
    if (!item) return;
    const next = (IDENTITY_SOURCES as readonly string[]).includes(item.protocol)
      ? (item.protocol as IdentitySource)
      : 'OIDC';
    reset(next, replace);
    setConnection(item);
    form.setFieldsValue({
      ...item,
      enabled: item.enabled === 1,
      autoProvision: item.autoProvision,
      bindExistingByUsername: item.bindExistingByUsername,
      protocolConfig: item.protocolConfig ?? {},
      samlSecondaryCert: item.protocolConfig?.samlSecondaryCert ?? '',
      clientSecret: '',
    });
    setSavedForm(JSON.stringify(form.getFieldsValue(true)));
    const linked = directories.find(
      (value) =>
        value.connectionId === item.id &&
        value.sourceType === next &&
        sourceCapabilities(next).includes('MIXED'),
    );
    setPurpose(linked ? 'MIXED' : 'LOGIN');
    if (linked) {
      try {
        await loadDirectory(linked);
      } catch (e) {
        showError(e);
      }
    }
  };
  const editDirectory = async (id: number) => {
    const item = directories.find((row) => row.id === id);
    if (!item) throw new Error(t('verification.unavailable'));
    remember();
    const nativeConnection =
      item.connectionId == null
        ? undefined
        : connections.find(
            (connection) =>
              connection.id === item.connectionId &&
              connection.protocol === item.sourceType,
          );
    if (
      nativeConnection &&
      sourceCapabilities(item.sourceType as IdentitySource).includes('MIXED')
    ) {
      await editConnection(nativeConnection.id);
      return;
    }
    const remembered = memories.current.get(`directory:${id}`);
    if (remembered) {
      restore(remembered);
      return;
    }
    const next = (IDENTITY_SOURCES as readonly string[]).includes(
      item.sourceType,
    )
      ? (item.sourceType as IdentitySource)
      : null;
    if (!next) throw new Error(t('verification.unavailable'));
    reset(next, true);
    setConnection(null);
    setPurpose('DIRECTORY');
    await loadDirectory(item);
  };
  const act = async (fn: () => Promise<void>) => {
    const sequence = ++actionSequence.current;
    setBusy(true);
    setError(null);
    try {
      await fn();
    } catch (e) {
      if (sequence === actionSequence.current) showError(e);
    } finally {
      if (sequence === actionSequence.current) setBusy(false);
    }
  };
  const dictionaryText = (rule: DirectoryMapping) =>
    dictionaryInputs[rule.target] ?? JSON.stringify(rule.dictionary ?? {});
  const invalidDictionary = (rule: DirectoryMapping) => {
    if (!usesDictionary(rule)) return false;
    try {
      parseDictionaryText(dictionaryText(rule));
      return false;
    } catch {
      return true;
    }
  };
  const hasInvalidDictionary = mappings.some(invalidDictionary);
  const resolveIdpId = async (name: string, idpId?: number) => {
    const existingId = idpId ?? pendingIdpId.current ?? initialIdpId;
    if (existingId != null) return existingId;
    if (!standalone) throw new Error(t('required'));
    if (uncertainIdpWrite.current) throw new Error(t('idpCreateUnknown'));
    let id: number | undefined;
    try {
      const created = await createFederationIdp({ name });
      id = created?.id;
    } catch (e) {
      // A structured business rejection permits a retry. The client also uses 10000
      // for transport errors where the server may have completed the write.
      if (e instanceof ApiError && typeof e.code === 'string' && /^[1-9]\d{4}$/.test(e.code) && e.code !== '10000') {
        throw e;
      }
    } finally {
      onIdpWriteAttempt?.();
    }
    if (typeof id !== 'number' || !Number.isSafeInteger(id) || id <= 0) {
      uncertainIdpWrite.current = true;
      throw new Error(t('idpCreateUnknown'));
    }
    pendingIdpId.current = id;
    form.setFieldValue('idpId', id);
    return id;
  };
  const save = async () => {
    const values = await form.validateFields();
    const submittedMappings = mappings.map((rule) =>
      usesDictionary(rule)
        ? { ...rule, dictionary: parseDictionaryText(dictionaryText(rule)) }
        : rule,
    );
    if (isDirectory && configuration)
      parseMappingFile(
        JSON.stringify({ sourceType: source, mappings: submittedMappings }),
        source,
        targets,
      );
    let savedConnection = connection;
    if (isLogin) {
      const name = values.name.trim();
      const params: Omit<CreateConnectionParams, 'idpId' | 'protocol'> = {
        name,
        enabled: connection && values.enabled ? 1 : 0,
        issuer: values.issuer?.trim() ?? '',
        clientId: values.clientId?.trim(),
        clientSecret: values.clientSecret?.trim() || undefined,
        oidcAuthorizeUrl: values.oidcAuthorizeUrl?.trim(),
        oidcTokenUrl: values.oidcTokenUrl?.trim(),
        oidcJwksUrl: values.oidcJwksUrl?.trim(),
        samlSsoUrl: values.samlSsoUrl?.trim(),
        samlCert: values.samlCert?.trim(),
        subjectClaim: values.subjectClaim?.trim(),
        nameClaim: values.nameClaim?.trim(),
        emailClaim: values.emailClaim?.trim(),
        usernameClaim: values.usernameClaim?.trim(),
        scopes: values.scopes?.trim(),
        allowedTenants: values.allowedTenants?.trim(),
        autoProvision: values.autoProvision ? 1 : 0,
        bindExistingByUsername: values.bindExistingByUsername ? 1 : 0,
        protocolConfig: {
          ...(values.protocolConfig ?? {}),
          ...(protocol === 'SAML2'
            ? { samlSecondaryCert: values.samlSecondaryCert?.trim() ?? '' }
            : {}),
        },
      };
      if (connection) {
        savedConnection = await updateFederationConnection(connection.id, {
          ...params,
          expectedVersion: connection.version,
        });
      } else {
        savedConnection = await createFederationConnection({
          idpId: await resolveIdpId(name, values.idpId),
          protocol,
          ...params,
        }).finally(onIdpWriteAttempt);
      }
      setConnection(savedConnection);
    }
    if (isDirectory) {
      const item =
        directory ??
        (await createDirectorySource({
          name: values.name.trim(),
          sourceType: source,
          tenantScope: values.tenantScope?.trim() ?? '',
          ...(savedConnection
            ? { connectionId: savedConnection.id }
            : values.associatedConnectionId
              ? { connectionId: values.associatedConnectionId }
              : {}),
        }));
      const sourceUpdate: {
        name?: string;
        connectionId?: number;
        clearConnection?: boolean;
      } = {};
      if (directory && directory.name !== values.name.trim())
        sourceUpdate.name = values.name.trim();
      if (
        directory &&
        !isLogin &&
        (values.associatedConnectionId ?? null) !== directory.connectionId
      ) {
        if (values.associatedConnectionId)
          sourceUpdate.connectionId = values.associatedConnectionId;
        else sourceUpdate.clearConnection = true;
      }
      setDirectory(
        Object.keys(sourceUpdate).length
          ? await updateDirectorySource(item.id, sourceUpdate)
          : item,
      );
      if (!configuration) {
        const initial = await getDirectoryConfiguration(item.id);
        const writable = await getDirectoryMappingTargets(item.id);
        const actual = await saveDirectoryConfiguration(item.id, {
          expectedVersion: initial.version,
          config: values.directoryConfig ?? initial.config,
          mappings: initial.mappings,
          ...(values.directoryCredential
            ? { credential: values.directoryCredential }
            : {}),
        });
        setConfiguration(actual);
        setSourceSchema(null);
        setTargets(writable);
        setMappings(actual.mappings);
        setDictionaryInputs({});
        form.setFieldValue('directoryCredential', '');
      } else {
        const saved = await saveDirectoryConfiguration(item.id, {
          expectedVersion: configuration.version,
          config: values.directoryConfig ?? configuration.config,
          mappings: submittedMappings,
          ...(values.directoryCredential
            ? { credential: values.directoryCredential }
            : {}),
        });
        const actual = await getDirectoryConfiguration(item.id);
        setConfiguration(actual);
        setSourceSchema(null);
        setMappings(actual.mappings);
        setDictionaryInputs({});
        setCheck(null);
        if (saved.version !== actual.version)
          throw new Error(t('directory.readFailed'));
        form.setFieldValue('directoryCredential', '');
      }
    }
    await onSaved();
    if (isLogin && savedConnection?.idpId === pendingIdpId.current)
      pendingIdpId.current = undefined;
    form.setFieldValue('clientSecret', '');
    setSavedForm(JSON.stringify(form.getFieldsValue(true)));
    message.success(t('saved'));
  };
  const probeDirectory = async () => {
    if (!directory) return;
    if (hasUnsavedChanges) throw new Error(t('verification.saveChanges'));
    setCheck(null);
    setSourceSchema(null);
    const result = await checkDirectorySource(directory.id);
    const schema = await getDirectorySourceSchema(directory.id);
    setCheck(result);
    setSourceSchema(schema);
  };
  const hasUnsavedChanges =
    hasInvalidDictionary ||
    savedForm == null ||
    JSON.stringify(form.getFieldsValue(true)) !== savedForm ||
    (configuration != null &&
      JSON.stringify(mappings) !== JSON.stringify(configuration.mappings));
  const reloadSaved = async () => {
    if (connection) {
      const available = await fetchFederationConnections();
      const fresh = available.find((item) => item.id === connection.id);
      if (!fresh) throw new Error(t('verification.unavailable'));
      await editConnection(connection.id, fresh, true);
      setStep(identitySteps(directory ? 'MIXED' : 'LOGIN').length - 1);
      setVerification(await getFederationVerification(connection.id));
    } else if (directory) {
      await loadDirectory(await fetchDirectorySource(directory.id));
    }
    await onSaved();
  };
  const readVerification = async () => {
    if (!connection) return;
    const expected = { id: connection.id, version: connection.version };
    const actual = await getFederationVerification(connection.id);
    if (
      activeConnection.current.id !== expected.id ||
      activeConnection.current.version !== expected.version
    )
      return;
    if (
      connection.authenticationVersion != null &&
      actual.authenticationVersion !== connection.authenticationVersion
    ) {
      setVerification(null);
      throw new Error(t('verification.changed'));
    }
    setVerification(actual);
  };
  const certificateRoleLabel = (role: string) =>
    role === 'primary'
      ? t('materials.certificateOne')
      : t('materials.certificateTwo');
  const importMaterial = async (file?: File) => {
    if (!file) return;
    await act(async () => {
      const content = await file.text();
      if (protocol === 'SAML2') {
        parseSamlMetadata(content);
        const inspected = await inspectSamlPublicMetadata(content);
        if (!Array.isArray(inspected.signingCertificates))
          throw new Error(t('materials.certificateSummaryUnavailable'));
        setMaterial({
          issuer: inspected.issuer,
          samlSsoUrl: inspected.samlSsoUrl,
          samlCert: inspected.samlCert,
          samlSecondaryCert: inspected.protocolConfig.samlSecondaryCert ?? '',
        });
        setMaterialCertificates(inspected.signingCertificates);
        setMaterialProtocolConfig(inspected.protocolConfig);
      } else {
        setMaterial(parseOidcDiscovery(content, form.getFieldValue('issuer')));
        setMaterialCertificates([]);
        setMaterialProtocolConfig({});
      }
      setStep(2);
    });
  };
  const columns: ColumnsType<DirectoryMapping> = [
    {
      title: t('mapping.target'),
      dataIndex: 'target',
      fixed: 'left',
      width: 185,
      render: (value, _row, index) => (
        <Select
          aria-label={t('mapping.target')}
          value={value}
          style={{ width: '100%' }}
          options={targets.map((target) => ({
            value: target,
            disabled: mappings.some(
              (row, position) => position !== index && row.target === target,
            ),
            label: t(`mapping.${target}` as 'mapping.externalId', {
              defaultValue: target,
            }),
          }))}
          onChange={(target) => {
            setDictionaryInputs((inputs) => {
              const next = { ...inputs };
              delete next[value];
              delete next[target];
              return next;
            });
            setMappings((rows) =>
              rows.map((row, i) => (i === index ? { ...row, target } : row)),
            );
          }}
        />
      ),
    },
    {
      title: t('mapping.sourcePath'),
      dataIndex: 'sourcePath',
      width: 210,
      render: (value, _row, index) => (
        <AutoComplete
          aria-label={t('mapping.sourcePath')}
          options={(sourceSchema?.schema.fields ?? [])
            .filter((field) => field.readable !== false)
            .map((field) => ({
              value: field.sourcePath,
              label: t('mapping.sourceOption', {
                path: field.sourcePath,
                type: field.type,
                multiple: field.multiValued
                  ? t('mapping.multiple')
                  : t('mapping.single'),
              }),
            }))}
          style={{ width: '100%' }}
          value={value}
          onChange={(value) =>
            setMappings((rows) =>
              rows.map((row, i) =>
                i === index ? { ...row, sourcePath: value } : row,
              ),
            )
          }
        />
      ),
    },
    {
      title: t('mapping.transform'),
      align: 'center',
      width: 200,
      render: (_, row, index) => (
        <Space direction="vertical" style={{ width: '100%' }}>
          <Select
            aria-label={t('mapping.transform')}
            style={{ width: '100%' }}
            value={row.transform}
            options={[
              'NONE',
              'TRIM',
              'LOWERCASE',
              'UPPERCASE',
              'DICTIONARY',
            ].map((value) => ({
              value,
              label: t(`mapping.${value}` as 'mapping.NONE'),
            }))}
            onChange={(transform) =>
              setMappings((rows) =>
                rows.map((r, i) => (i === index ? { ...r, transform } : r)),
              )
            }
          />
          {usesDictionary(row) && (
            <>
              <Input.TextArea
                aria-label={t('mapping.dictionary')}
                value={dictionaryText(row)}
                status={invalidDictionary(row) ? 'error' : undefined}
                onChange={(event) => {
                  const value = event.target.value;
                  setDictionaryInputs((values) => ({
                    ...values,
                    [row.target]: value,
                  }));
                  try {
                    const dictionary = parseDictionaryText(value);
                    setMappings((rows) =>
                      rows.map((rule, i) =>
                        i === index ? { ...rule, dictionary } : rule,
                      ),
                    );
                  } catch {
                    /* 保留当前非法输入，不覆盖已解析规则。 */
                  }
                }}
              />
              {invalidDictionary(row) && (
                <Typography.Text type="danger">
                  {t('mapping.invalidDictionary')}
                </Typography.Text>
              )}
            </>
          )}
        </Space>
      ),
    },
    {
      title: t('mapping.emptyPolicy'),
      align: 'center',
      width: 180,
      render: (_, row, index) => (
        <Space direction="vertical" style={{ width: '100%' }}>
          <Select
            aria-label={t('mapping.emptyPolicy')}
            style={{ width: '100%' }}
            value={row.emptyPolicy}
            options={['KEEP', 'CLEAR', 'DEFAULT', 'REJECT'].map((value) => ({
              value,
              label: t(`mapping.${value}` as 'mapping.KEEP'),
            }))}
            onChange={(emptyPolicy) =>
              setMappings((rows) =>
                rows.map((r, i) => (i === index ? { ...r, emptyPolicy } : r)),
              )
            }
          />
          {usesDefault(row) && (
            <Input
              aria-label={t('mapping.defaultValue')}
              value={row.defaultValue}
              onChange={(e) =>
                setMappings((rows) =>
                  rows.map((r, i) =>
                    i === index ? { ...r, defaultValue: e.target.value } : r,
                  ),
                )
              }
            />
          )}
        </Space>
      ),
    },
    {
      title: t('mapping.remove'),
      align: 'center',
      width: 80,
      render: (_, __, index) => (
        <Button
          type="link"
          danger
          onClick={() =>
            setMappings((rows) => rows.filter((_, i) => i !== index))
          }
        >
          {t('mapping.remove')}
        </Button>
      ),
    },
  ];
  const input = (
    name: string,
    label: string,
    required = false,
    secret = false,
  ) => (
    <Form.Item
      key={name}
      name={name}
      label={label}
      rules={
        required
          ? [{ required: true, whitespace: true, message: t('required') }]
          : []
      }
    >
      {secret ? (
        <Input.Password
          autoComplete="new-password"
          placeholder={t('secretHint')}
        />
      ) : (
        <Input
          disabled={
            busy || (name === fieldNames.tenantScope && directory != null)
          }
        />
      )}
    </Form.Item>
  );
  const protocolKeys =
    protocol === 'WECOM'
      ? ['agentId']
      : protocol === 'OAUTH2'
        ? ['userInfoUrl', 'clientAuthentication', 'pkceEnabled', 'tenantClaim']
        : protocol === 'OIDC'
          ? ['clientAuthentication', 'oidcEndSessionUrl', 'additionalAudiences']
          : protocol === 'SAML2'
            ? [
                'samlSloUrl',
                'samlSloBinding',
                'samlSloResponseUrl',
                'spSigningCertificate',
                'samlIdpInitiatedEnabled',
              ]
            : ['LDAP', 'AD'].includes(protocol)
              ? [
                  'url',
                  'baseDn',
                  'bindDn',
                  'userFilter',
                  'subjectAttribute',
                  'nameAttribute',
                  'mailAttribute',
                ]
              : [];
  const joinConnections = connections.filter(
    (item) =>
      item.protocol === 'OIDC' ||
      item.protocol === 'SAML2' ||
      item.protocol === source,
  );
  const subjectPaths =
    source === 'SCIM'
      ? [
          'externalId',
          'urn:autowonder:params:scim:schemas:extension:identity:2.0:User:stableSubject',
        ]
      : source === 'LDAP'
        ? ['entryUUID']
        : source === 'AD'
          ? ['objectGUID']
          : source === 'FEISHU'
            ? ['user_id', 'open_id']
            : ['userid'];
  const subjectEncodings =
    source === 'AD'
      ? [
          'NONE',
          'AD_GUID_BASE64URL',
          'AD_GUID_BASE64',
          'AD_GUID_TEXT_UPPERCASE',
        ]
      : ['NONE'];
  const protocolSelectOptions: Record<
    string,
    { value: string; label: string }[]
  > = {
    samlSloBinding: [
      { value: 'HTTP-POST', label: t('fields.postBinding') },
      { value: 'HTTP-Redirect', label: t('fields.redirectBinding') },
    ],
  };
  const directoryKeys =
    source === 'SCIM'
      ? []
      : ['LDAP', 'AD'].includes(source)
        ? directoryFields.filter(
            (key) => !['appId', 'rootDepartmentId'].includes(key),
          )
        : directoryFields.filter((key) =>
            [
              'appId',
              'rootDepartmentId',
              'syncIntervalMinutes',
              'batchDisableLimit',
              'batchDisableRatio',
              'attributePriority',
              'eventReceiverId',
            ].includes(key),
          );

  useEffect(() => {
    if (!request || handledRequest.current === request.sequence) return;
    handledRequest.current = request.sequence;
    void act(async () => {
      if (request.action === 'new') reset(source, true);
      else if (request.action === 'login' && request.id != null) {
        await editConnection(request.id);
        setStep(1);
      } else if (request.action === 'directory' && request.id != null) {
        await editDirectory(request.id);
        setStep(1);
      }
      wizardElement.current?.scrollIntoView?.({
        behavior: 'smooth',
        block: 'start',
      });
      wizardElement.current
        ?.querySelector<HTMLInputElement>('[role="combobox"]')
        ?.focus();
    });
  }, [request, connections, directories]);
  useEffect(() => {
    if (
      !hasVerificationReturn.current &&
      verifiedReturnId > 0 &&
      connections.some((item) => item.id === verifiedReturnId)
    ) {
      hasVerificationReturn.current = true;
      void act(async () => {
        await editConnection(verifiedReturnId);
        setStep(
          identitySteps(
            directories.some((item) => item.connectionId === verifiedReturnId)
              ? 'MIXED'
              : 'LOGIN',
          ).length - 1,
        );
        setVerification(await getFederationVerification(verifiedReturnId));
      });
    }
  }, [connections, directories, verifiedReturnId]);
  useEffect(() => {
    setVerification(null);
    if (connection) void readVerification().catch(showError);
  }, [connection?.id, connection?.version]);
  useEffect(() => {
    setSpMetadata(null);
    setSpConfirmed(false);
    let active = true;
    if (connection?.protocol === 'SAML2')
      void getFederationSpMetadata(connection.id)
        .then((value) => {
          if (active) setSpMetadata(value);
        })
        .catch((error) => {
          if (active) showError(error);
        });
    return () => {
      active = false;
    };
  }, [connection?.id]);
  useEffect(() => {
    onBusyChange?.(busy);
  }, [busy, onBusyChange]);
  useEffect(() => {
    if (!standalone && !connection && initialIdpId == null && idps.length === 1)
      form.setFieldValue('idpId', idps[0].id);
  }, [standalone, idps, connection, form, initialIdpId]);
  return (
    <Card
      ref={wizardElement}
      className="aw-platform-message-card identity-wizard"
      title={title}
      extra={headerExtra ?? (
        <LoginConfigurationLink
          label={t('loginConfig')}
          onLeave={() => {
            if (standalone) return;
            retainedNavigation = {
              userId: useAuthStore.getState().user?.id,
              memory: currentMemory(),
            };
          }}
        />
      )}
    >
      <Space wrap className="identity-source-row">
        {!editingExisting && <>
        <Typography.Text>{t('source')}</Typography.Text>
        <Select
          virtual={false}
          aria-label={t('source')}
          style={{ width: 240 }}
          value={source}
          disabled={busy}
          onChange={(next) => reset(next)}
          options={IDENTITY_SOURCES.map((value) => ({
            value,
            label: t(`sources.${value}`),
          }))}
        />
        </>}
        <Typography.Text>{t('purpose')}</Typography.Text>
        <Radio.Group
          aria-label={t('purpose')}
          value={purpose}
          disabled={busy || connection != null || directory != null}
          onChange={(e) => {
            setPurpose(e.target.value);
            setStep(0);
          }}
          options={purposeValues.map((value) => ({
            value,
            label: t(value),
            disabled: !sourceCapabilities(source).includes(value),
          }))}
          optionType="button"
          buttonStyle="solid"
        />
        {!standalone && <Button disabled={busy} onClick={() => reset(source, true)}>
          {t('new')}
        </Button>}
      </Space>
      {showSavedSelectors && ((isLogin && connections.length > 0) ||
        sourceDirectories.length > 0) && (
        <Space wrap style={{ marginBottom: 20 }}>
          {isLogin && connections.length > 0 && (
            <Select
              aria-label={t('selectConnection')}
              placeholder={t('selectConnection')}
              value={connection?.id}
              disabled={busy}
              allowClear
              style={{ minWidth: 220 }}
              onClear={() => reset(source)}
              onChange={(id) => void act(() => editConnection(id))}
              options={connections.map((item) => ({
                value: item.id,
                label: t('connectionOption', {
                  name: item.name,
                  protocol: item.protocol,
                  id: item.id,
                }),
              }))}
            />
          )}
          {sourceDirectories.length > 0 && (
            <Select
              aria-label={t('directory.title')}
              placeholder={t('directory.title')}
              value={directory?.id}
              disabled={busy}
              style={{ minWidth: 220 }}
              onChange={(id) => void act(() => editDirectory(id))}
              options={sourceDirectories.map((item) => ({
                value: item.id,
                label: t('directoryOption', { name: item.name, id: item.id }),
              }))}
            />
          )}
        </Space>
      )}
      <Steps
        size="small"
        current={step}
        items={steps.map((key) => ({ title: t(`steps.${key}`) }))}
      />
      {error && (
        <Alert
          type="error"
          showIcon
          message={error}
          style={{ marginTop: 16 }}
          closable
          onClose={() => setError(null)}
        />
      )}
      <Form
        name="enterpriseIdentity"
        form={form}
        disabled={busy}
        layout="vertical"
        initialValues={{ enabled: false, gatewayProtocol: 'OIDC', idpId: initialIdpId, name: initialName }}
        preserve
        className="identity-wizard-body"
      >
        {standalone && (
          <Form.Item name="idpId" hidden>
            <Input type="hidden" />
          </Form.Item>
        )}
        <section hidden={current !== 'prepare'}>
          <Typography.Paragraph>{t(`guide.${source}`)}</Typography.Paragraph>
          {gateway && (
            <Typography.Paragraph>{t('gatewayHint')}</Typography.Paragraph>
          )}
          {isLogin && publicMaterialProtocol && (
            <Button onClick={() => fileInput.current?.click()}>
              {t('materials.import')}
            </Button>
          )}

          {publicMaterialProtocol && <NamedIdentityGuide protocol={protocol} />}
          {officialLinks[source] && (
            <a href={officialLinks[source]} target="_blank" rel="noreferrer">
              {t('guide.official')}
            </a>
          )}
        </section>
        <section hidden={current !== 'configure'}>
          <div className="identity-field-grid">
            {input(fieldNames.name, t('name'), true)}
            {isLogin && !standalone && (
              <Form.Item
                name="idpId"
                label={t('idp')}
                rules={[{ required: true, message: t('required') }]}
              >
                <Select
                  disabled={connection != null}
                  options={idps.map((item) => ({
                    value: item.id,
                    label: item.name,
                  }))}
                />
              </Form.Item>
            )}
            {gateway && (
              <Form.Item name="gatewayProtocol" label={t('gatewayProtocol')}>
                <Select
                  disabled={connection != null}
                  options={[
                    { value: 'OIDC', label: t('sources.OIDC') },
                    { value: 'SAML2', label: t('sources.SAML2') },
                  ]}
                />
              </Form.Item>
            )}
            {isLogin && input(fieldNames.issuer, t('issuer'), true)}
            {isLogin &&
              !isSaml &&
              input(fieldNames.clientId, t('clientId'), hasClient)}
            {isLogin &&
              hasSecret &&
              input(
                fieldNames.clientSecret,
                isSaml ? t('spSigningPrivateKey') : t('secret'),
                false,
                true,
              )}
            {isLogin && isSaml && (
              <>
                {input(fieldNames.samlSsoUrl, t('ssoUrl'), true)}
                {input(fieldNames.samlCert, t('certificate'), true)}
                {input(fieldNames.samlSecondaryCert, t('secondaryCertificate'))}
              </>
            )}
            {isLogin && hasEndpoints && (
              <>
                {input(fieldNames.oidcAuthorizeUrl, t('authorizeUrl'), true)}
                {input(fieldNames.oidcTokenUrl, t('tokenUrl'), true)}
                {isOidc && input(fieldNames.oidcJwksUrl, t('jwksUrl'), true)}
                {input(fieldNames.scopes, t('scopes'))}
              </>
            )}
            {isLogin &&
              protocolFields
                .filter((key) => protocolKeys.includes(key))
                .map((key) => (
                  <Form.Item
                    key={key}
                    name={['protocolConfig', key]}
                    label={t(`fields.${key}`)}
                  >
                    {protocolSelectOptions[key] ? (
                      <Select options={protocolSelectOptions[key]} />
                    ) : (
                      <Input />
                    )}
                  </Form.Item>
                ))}
            {isLogin && (
              <>
                {input(fieldNames.subjectClaim, t('subjectClaim'))}
                {input(fieldNames.nameClaim, t('nameClaim'))}
                {input(fieldNames.emailClaim, t('emailClaim'))}
                {input(fieldNames.usernameClaim, t('usernameClaim'))}
                {input(fieldNames.allowedTenants, t('allowedTenants'))}
              </>
            )}
            {isDirectory &&
              input(fieldNames.tenantScope, t('directory.tenant'), true)}
            {isDirectory && (
              <>
                {!isLogin && (
                  <Form.Item
                    name="associatedConnectionId"
                    label={t('join.connection')}
                  >
                    <Select
                      allowClear
                      options={joinConnections.map((item) => ({
                        value: item.id,
                        label: t('connectionOption', {
                          name: item.name,
                          protocol: item.protocol,
                          id: item.id,
                        }),
                      }))}
                      onChange={(id) => {
                        const selected = joinConnections.find(
                          (item) => item.id === id,
                        );
                        form.setFieldValue(
                          ['directoryConfig', 'loginIssuer'],
                          selected?.issuer ?? '',
                        );
                      }}
                    />
                  </Form.Item>
                )}
                <Form.Item
                  name={['directoryConfig', 'loginIssuer']}
                  label={t('join.issuer')}
                >
                  <Input />
                </Form.Item>
                <Form.Item
                  name={['directoryConfig', 'loginSubjectPath']}
                  label={t('join.path')}
                >
                  <Select
                    options={subjectPaths.map((value) => ({
                      value,
                      label: value,
                    }))}
                  />
                </Form.Item>
                <Form.Item
                  name={['directoryConfig', 'loginSubjectEncoding']}
                  label={t('join.encoding')}
                >
                  <Select
                    options={subjectEncodings.map((value) => ({
                      value,
                      label: t(
                        `join.encodings.${value}` as 'join.encodings.NONE',
                      ),
                    }))}
                  />
                </Form.Item>
                <Typography.Paragraph style={{ gridColumn: '1 / -1' }}>
                  {t('join.hint')}
                </Typography.Paragraph>
              </>
            )}
            {isDirectory &&
              directoryKeys.map((key) => (
                <Form.Item
                  key={key}
                  name={['directoryConfig', key]}
                  label={t(`fields.${key}` as 'fields.appId')}
                >
                  {numericDirectoryFields.has(key) ? (
                    <InputNumber
                      style={{ width: '100%' }}
                      min={minimumDirectoryValue(key)}
                      max={maximumDirectoryValue(key)}
                      step={numberStep(key)}
                    />
                  ) : (
                    <Input />
                  )}
                </Form.Item>
              ))}
            {isDirectory &&
              !isScim &&
              input(
                fieldNames.directoryCredential,
                t('directory.credential'),
                false,
                true,
              )}
            {isDirectory && (
              <Form.Item
                name={['directoryConfig', 'authoritative']}
                valuePropName="checked"
                getValueFromEvent={(value) => value}
                getValueProps={(value) => ({
                  checked: value === true || value === 'true',
                })}
                label={t('directory.authoritative')}
              >
                <Switch />
              </Form.Item>
            )}
          </div>
          {isLogin && (
            <Space wrap>
              <Form.Item
                name="autoProvision"
                valuePropName="checked"
                label={t('autoProvision')}
              >
                <Switch />
              </Form.Item>
              <Form.Item
                name="bindExistingByUsername"
                valuePropName="checked"
                label={t('bindExisting')}
              >
                <Switch />
              </Form.Item>
              <Form.Item
                name="enabled"
                valuePropName="checked"
                label={t('enabled')}
              >
                <Switch
                  disabled={
                    !connection ||
                    (connection.enabled !== 1 &&
                      verification?.verified !== true)
                  }
                />
              </Form.Item>
            </Space>
          )}
          <Space wrap>
            <Button
              type="primary"
              loading={busy}
              disabled={!hasUnsavedChanges || hasInvalidDictionary}
              onClick={() => void act(save)}
            >
              {t('save')}
            </Button>
            {directory && configuration?.credentialConfigured && !isScim && (
              <Popconfirm
                title={t('directory.revokePullConfirm')}
                onConfirm={() =>
                  void act(async () => {
                    const actual = await saveDirectoryConfiguration(
                      directory.id,
                      {
                        expectedVersion: configuration.version,
                        config: configuration.config,
                        mappings: configuration.mappings,
                        clearCredential: true,
                      },
                    );
                    setConfiguration(actual);
                    setCheck(null);
                    setSourceSchema(null);
                    form.setFieldValue('directoryCredential', '');
                    await onSaved();
                  })
                }
              >
                <Button danger disabled={busy}>
                  {t('directory.revokePull')}
                </Button>
              </Popconfirm>
            )}
            {isSaml && !connection && (
              <Button
                loading={busy}
                onClick={() =>
                  void act(async () => {
                    const values = await form.validateFields(['name', 'idpId']);
                    const name = values.name.trim();
                    const reserved = await reserveFederationConnection({
                      name,
                      idpId: await resolveIdpId(name, values.idpId),
                      protocol,
                    }).finally(onIdpWriteAttempt);
                    setConnection(reserved);
                    await onSaved();
                    if (reserved.idpId === pendingIdpId.current)
                      pendingIdpId.current = undefined;
                    setStep(2);
                  })
                }
              >
                {t('materials.reserve')}
              </Button>
            )}
            {connection?.clientSecretConfigured && (
              <Popconfirm
                title={t('secretRevokeConfirm')}
                onConfirm={() =>
                  void act(async () => {
                    const actual = await updateFederationConnection(
                      connection.id,
                      {
                        clearClientSecret: true,
                        expectedVersion: connection.version,
                      },
                    );
                    setConnection(actual);
                    form.setFieldValue('clientSecret', '');
                    form.setFieldValue('enabled', actual.enabled === 1);
                    await onSaved();
                  })
                }
              >
                <Button danger>{t('secretRevoke')}</Button>
              </Popconfirm>
            )}
          </Space>
        </section>
        <section hidden={current !== 'handoff'}>
          {callback ? (
            <Descriptions
              column={1}
              bordered
              items={[
                {
                  key: 'callback',
                  label: t('callback'),
                  children: (
                    <Typography.Text copyable>{callback}</Typography.Text>
                  ),
                },
              ]}
            />
          ) : (
            <Alert type="info" message={t('materials.savedFirst')} />
          )}
          <p>{t('copyHint')}</p>
          {publicMaterialProtocol && isLogin && (
            <Space direction="vertical" style={{ width: '100%' }}>
              {isOidc && (
                <Typography.Text>
                  {t('materials.discoveryValue', {
                    url: discoveryUrl || t('empty'),
                  })}
                </Typography.Text>
              )}
              <input
                ref={fileInput}
                hidden
                style={{ display: 'none' }}
                type="file"
                accept={isSaml ? '.xml' : '.json'}
                onChange={(e) => {
                  void importMaterial(e.target.files?.[0]);
                  e.target.value = '';
                }}
              />
              <Button onClick={() => fileInput.current?.click()}>
                {t('materials.import')}
              </Button>
              {material && (
                <Card size="small" title={t('materials.review')}>
                  <Descriptions
                    column={1}
                    items={Object.entries(material).map(([key, value]) => ({
                      key,
                      label: key,
                      children: (
                        <Typography.Text style={{ wordBreak: 'break-all' }}>
                          {value}
                        </Typography.Text>
                      ),
                    }))}
                  />
                  {materialCertificates.length > 0 && (
                    <>
                      <Typography.Paragraph>
                        {t('materials.certificateScope')}
                      </Typography.Paragraph>
                      <Table
                        rowKey="sha256Fingerprint"
                        size="small"
                        pagination={false}
                        scroll={{ x: 700 }}
                        dataSource={materialCertificates}
                        columns={[
                          {
                            title: t('materials.certificate'),
                            dataIndex: 'role',
                            width: 120,
                            render: certificateRoleLabel,
                          },
                          {
                            title: t('materials.fingerprint'),
                            dataIndex: 'sha256Fingerprint',
                            width: 320,
                            render: (value) => (
                              <Typography.Text
                                copyable
                                style={{ wordBreak: 'break-all' }}
                              >
                                {value}
                              </Typography.Text>
                            ),
                          },
                          {
                            title: t('materials.notBefore'),
                            dataIndex: 'notBefore',
                            render: (value) => formatDateTime(value),
                          },
                          {
                            title: t('materials.notAfter'),
                            dataIndex: 'notAfter',
                            render: (value) => formatDateTime(value),
                          },
                        ]}
                      />
                    </>
                  )}
                  <Button
                    onClick={() => {
                      form.setFieldsValue({
                        ...material,
                        ...(isSaml
                          ? {
                              protocolConfig: {
                                ...(form.getFieldValue('protocolConfig') ?? {}),
                                ...materialProtocolConfig,
                              },
                            }
                          : {}),
                      });
                      setMaterial(null);
                      setStep(1);
                    }}
                  >
                    {t('materials.apply')}
                  </Button>
                </Card>
              )}
              {isSaml && (
                <>
                  <Descriptions
                    column={1}
                    items={[
                      {
                        key: 'entity',
                        label: t('materials.spEntityId'),
                        children: spMetadata?.entityId ?? '—',
                      },
                    ]}
                  />
                  <Checkbox
                    checked={spConfirmed}
                    onChange={(e) => setSpConfirmed(e.target.checked)}
                  >
                    {t('materials.confirmSp')}
                  </Checkbox>
                  <Button
                    disabled={!spMetadata || !spConfirmed}
                    onClick={() => {
                      if (spMetadata)
                        downloadIdentityFile(
                          `aw-sp-${connection!.id}.xml`,
                          spMetadata.metadataXml,
                          'application/xml',
                        );
                    }}
                  >
                    {t('materials.downloadSp')}
                  </Button>
                </>
              )}
            </Space>
          )}
          <Button
            style={{ marginTop: 16 }}
            onClick={() =>
              downloadIdentityFile(
                `identity-${source}.txt`,
                `${t(`guide.${source}`)}\n${callback ?? ''}\n${t('copyHint')}`,
                'text/plain;charset=utf-8',
              )
            }
          >
            {t('materials.download')}
          </Button>
          {directory && isScim && (
            <Popconfirm
              title={t('directory.revokeConfirm')}
              onConfirm={() =>
                void act(async () => {
                  await revokeScimCredential(directory.id);
                  setCheck(null);
                  await onSaved();
                })
              }
            >
              <Button danger>{t('directory.revokeToken')}</Button>
            </Popconfirm>
          )}
          {directory && isScim && (
            <Button
              style={{ marginLeft: 8 }}
              loading={busy}
              onClick={() =>
                void act(async () =>
                  setScimCredential(await issueScimCredential(directory.id)),
                )
              }
            >
              {t('directory.issueToken')}
            </Button>
          )}
          {directory && configuration && hasEvents && (
            <DirectoryEventCredentialsPanel
              key={directory.id}
              sourceId={directory.id}
              version={configuration.version}
              callbackUrl={configuration.eventCallbackUrl}
              configured={configuration.eventCredentialConfigured}
              onChanged={async () => {
                const actual = await getDirectoryConfiguration(directory.id);
                if (directoryIdRef.current === directory.id) {
                  setConfiguration(actual);
                  setSourceSchema(null);
                  setCheck(null);
                }
                await onSaved();
              }}
            />
          )}
        </section>
        <section hidden={current !== 'mapping'}>
          {!configuration ? (
            <Alert type="info" message={t('directory.saveFirst')} />
          ) : (
            <>
              <Space wrap style={{ marginBottom: 12 }}>
                <Button
                  loading={busy}
                  onClick={() =>
                    void act(async () => {
                      await probeDirectory();
                    })
                  }
                >
                  {t('mapping.probe')}
                </Button>
                <Typography.Text type="secondary">
                  {sourceSchema
                    ? t('mapping.schemaVersion', {
                        version: sourceSchema.version,
                      })
                    : t('mapping.schemaRequired')}
                </Typography.Text>
              </Space>
              <Space wrap style={{ marginBottom: 12 }}>
                <Button
                  disabled={
                    targets.length === 0 || mappings.length >= targets.length
                  }
                  onClick={() =>
                    setMappings((rows) => [
                      ...rows,
                      {
                        target:
                          targets.find(
                            (target) =>
                              !rows.some((row) => row.target === target),
                          ) ?? targets[0],
                        sourcePath: '',
                        transform: 'NONE',
                        emptyPolicy: 'KEEP',
                      },
                    ])
                  }
                >
                  {t('mapping.add')}
                </Button>
                <Button onClick={() => mappingInput.current?.click()}>
                  {t('mapping.import')}
                </Button>
                <Button
                  onClick={() =>
                    downloadIdentityFile(
                      `directory-${directory!.id}-v${configuration.version}.json`,
                      JSON.stringify({ sourceType: source, mappings }, null, 2),
                      'application/json',
                    )
                  }
                >
                  {t('mapping.export')}
                </Button>
              </Space>
              <input
                ref={mappingInput}
                hidden
                style={{ display: 'none' }}
                type="file"
                accept=".json"
                onChange={(e) => {
                  const file = e.target.files?.[0];
                  if (file)
                    void act(async () => {
                      const imported = parseMappingFile(
                        await file.text(),
                        source,
                        targets,
                      );
                      setMappings(imported);
                      setDictionaryInputs({});
                    });
                  e.target.value = '';
                }}
              />
              <Space wrap style={{ marginBottom: 12 }}>
                <Typography.Text>
                  {t('directory.version', { version: configuration.version })}
                </Typography.Text>
                <InputNumber
                  aria-label={t('directory.rollbackVersion')}
                  min={1}
                  max={configuration.version - 1}
                  value={rollbackVersion}
                  onChange={setRollbackVersion}
                />
                <Popconfirm
                  title={t('directory.rollbackConfirm')}
                  onConfirm={() =>
                    void act(async () => {
                      if (directory && rollbackVersion) {
                        await rollbackDirectoryConfiguration(
                          directory.id,
                          rollbackVersion,
                          configuration.version,
                        );
                        await loadDirectory(directory);
                        setRollbackVersion(null);
                      }
                    })
                  }
                >
                  <Button
                    disabled={
                      !rollbackVersion ||
                      rollbackVersion >= configuration.version
                    }
                  >
                    {t('directory.rollback')}
                  </Button>
                </Popconfirm>
              </Space>
              {sourceSchema?.schema.incrementalCapabilities && (
                <Typography.Paragraph>
                  {t('mapping.incremental', {
                    modes:
                      sourceSchema.schema.incrementalCapabilities.modes.join(
                        ', ',
                      ),
                    deletion:
                      sourceSchema.schema.incrementalCapabilities
                        .deletionDetection,
                  })}
                </Typography.Paragraph>
              )}
              <Table
                rowKey="target"
                columns={columns}
                dataSource={mappings}
                scroll={{ x: 855 }}
                pagination={false}
                size="small"
              />
              <Button
                type="primary"
                style={{ marginTop: 16 }}
                loading={busy}
                disabled={hasInvalidDictionary}
                onClick={() => void act(save)}
              >
                {t('save')}
              </Button>
              {isMappingStep && directory && (
                <DirectoryRoleRulesEditor
                  key={directory.id}
                  sourceId={directory.id}
                />
              )}
            </>
          )}
        </section>
        <section hidden={current !== 'verify'}>
          {(connection || directory) && (
            <Popconfirm
              title={t('verification.reloadConfirm')}
              okText={t('verification.reload')}
              onConfirm={() => void act(reloadSaved)}
            >
              <Button style={{ marginBottom: 12 }} disabled={busy}>
                {t('verification.reload')}
              </Button>
            </Popconfirm>
          )}
          {hasUnsavedChanges && (
            <Alert
              type="info"
              message={t('verification.saveChanges')}
              style={{ marginBottom: 16 }}
            />
          )}
          {connection && (
            <Space direction="vertical" style={{ marginBottom: 16 }}>
              <Alert
                type={verification?.verified ? 'success' : 'info'}
                message={
                  verification?.verified
                    ? t('verification.confirmed')
                    : t('verification.pending')
                }
              />
              <Space wrap>
                <Button
                  loading={busy}
                  disabled={hasUnsavedChanges}
                  onClick={() =>
                    void act(async () => {
                      if (credentialLogin) {
                        setTestCredentialsOpen(true);
                        return;
                      }
                      const result = await startFederationTest(connection.id);
                      retainedNavigation = {
                        userId: useAuthStore.getState().user?.id,
                        memory: currentMemory(),
                      };
                      beginSsoLogin(result.redirectUrl);
                    })
                  }
                >
                  {t('verifyLogin')}
                </Button>
                <Button
                  loading={busy}
                  onClick={() => void act(readVerification)}
                >
                  {t('verification.refresh')}
                </Button>
                <Button
                  type="primary"
                  disabled={
                    (connection.verificationRequired !== 0 &&
                      verification?.verified !== true) ||
                    hasUnsavedChanges ||
                    busy
                  }
                  onClick={() =>
                    void act(async () => {
                      const actual = await updateFederationConnection(
                        connection.id,
                        { enabled: 1, expectedVersion: connection.version },
                      );
                      setConnection(actual);
                      form.setFieldValue('enabled', actual.enabled === 1);
                      setSavedForm(JSON.stringify(form.getFieldsValue(true)));
                      await onSaved();
                    })
                  }
                >
                  {t('verification.enable')}
                </Button>
              </Space>
            </Space>
          )}

          {connection && (
            <Descriptions
              column={1}
              items={[
                {
                  key: 'connection',
                  label: t('name'),
                  children: `${connection.name} #${connection.id}`,
                },
                { key: 'callback', label: t('callback'), children: callback },
              ]}
            />
          )}
          {directory && (
            <Space direction="vertical">
              <Button loading={busy} onClick={() => void act(probeDirectory)}>
                {t('directory.check')}
              </Button>
              {check && (
                <Alert
                  type={
                    check.status === 'SUCCEEDED' ||
                    check.status === 'SUCCESS' ||
                    check.status === 'PASSED'
                      ? 'success'
                      : 'info'
                  }
                  message={t('directory.checkResult', { ...check })}
                />
              )}
              <Button
                loading={busy}
                disabled={
                  hasUnsavedChanges ||
                  check == null ||
                  sourceSchema?.version !== configuration?.version ||
                  sourceSchema?.sourceId !== directory.id ||
                  !['SUCCEEDED', 'SUCCESS', 'PASSED'].includes(check.status) ||
                  check.version !== configuration?.version
                }
                onClick={() =>
                  void act(async () => {
                    await updateDirectorySource(directory.id, { enabled: 1 });
                    await onSaved();
                    message.success(t('saved'));
                  })
                }
              >
                {t('directory.enable')}
              </Button>
            </Space>
          )}
        </section>
      </Form>
      <Space style={{ marginTop: 20 }}>
        <Button
          disabled={step === 0 || busy}
          onClick={() => setStep((n) => n - 1)}
        >
          {t('back')}
        </Button>
        <Button
          type="primary"
          disabled={step === steps.length - 1 || busy}
          onClick={() => setStep((n) => n + 1)}
        >
          {t('next')}
        </Button>
      </Space>
      <Modal
        open={testCredentialsOpen}
        title={t('verification.credentialsTitle')}
        onCancel={() => {
          setTestCredentialsOpen(false);
          testCredentialForm.resetFields();
        }}
        onOk={() => testCredentialForm.submit()}
        confirmLoading={busy}
        okText={t('verifyLogin')}
      >
        <Form
          form={testCredentialForm}
          layout="vertical"
          onFinish={(values) =>
            void act(async () => {
              if (connection) {
                setVerification(
                  await testFederationCredentials(connection.id, values),
                );
                setTestCredentialsOpen(false);
                testCredentialForm.resetFields();
              }
            })
          }
        >
          <Form.Item
            name="username"
            label={t('verification.username')}
            rules={[{ required: true, message: t('required') }]}
          >
            <Input autoComplete="username" />
          </Form.Item>
          <Form.Item
            name="password"
            label={t('verification.password')}
            rules={[{ required: true, message: t('required') }]}
          >
            <Input.Password autoComplete="current-password" />
          </Form.Item>
        </Form>
      </Modal>
      <Modal
        open={scimCredential != null}
        title={t('directory.tokenOnce')}
        onCancel={() => setScimCredential(null)}
        onOk={() => setScimCredential(null)}
        okText={t('directory.done')}
        cancelButtonProps={{ style: { display: 'none' } }}
      >
        <Descriptions
          column={1}
          items={[
            {
              key: 'base',
              label: t('directory.baseUrl'),
              children: scimCredential?.baseUrl,
            },
            {
              key: 'token',
              label: t('directory.token'),
              children: (
                <Typography.Text copyable>
                  {scimCredential?.token}
                </Typography.Text>
              ),
            },
          ]}
        />
      </Modal>
    </Card>
  );
}
