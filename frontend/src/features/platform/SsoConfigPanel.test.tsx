import { describe, expect, it, beforeEach, afterEach, vi } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { Modal, message } from 'antd';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { i18n } from '@/shared/i18n';
import { LOGIN_POLICY_QUERY_KEY } from '@/features/auth/loginPolicyApi';
import { SSO_PROVIDERS_QUERY_KEY } from '@/features/auth/ssoApi';
import { SsoConfigPanel } from './SsoConfigPanel';
import { EnterpriseIdentityPage } from './EnterpriseIdentityPage';
import { DEFAULT_BRANDING, type PlatformBranding } from './brandingApi';
import { FEDERATION_AUTH_CONFIG_QUERY_KEY, FEDERATION_IDPS_QUERY_KEY, type DirectorySource, type FederationConnection, type FederationIdp } from './ssoApi';

function ok<T>(data: T) {
  return { success: true, code: '0', message: '', traceId: null, data };
}

function fail(messageText: string, code = '10000') {
  return { success: false, code, message: messageText, traceId: null, data: null };
}

function makeIdp(overrides: Partial<FederationIdp> = {}): FederationIdp {
  return { id: 1, name: '集团 AD FS', description: '主 IdP', enabled: 1, ...overrides };
}

function makeConnection(overrides: Partial<FederationConnection> = {}): FederationConnection {
  return {
    id: 11,
    idpId: 1,
    idpName: '集团 AD FS',
    name: '员工 SSO',
    protocol: 'SAML2',
    enabled: 1,
    issuer: 'https://adfs.corp.example.com',
    samlSsoUrl: 'https://adfs.corp.example.com/adfs/ls',
    samlCert: 'CERT',
    oidcAuthorizeUrl: null,
    oidcTokenUrl: null,
    oidcJwksUrl: null,
    clientId: null,
    clientSecretMasked: null,
    clientSecretConfigured: false,
    scopes: null,
    subjectClaim: null,
    nameClaim: null,
    emailClaim: null,
    usernameClaim: null,
    feishuUserIdClaim: null,
    autoProvision: false,
    bindExistingByUsername: false,
    defaultLogin: false,
    allowedTenants: null,
    sortOrder: 0,
    ...overrides,
  };
}

function makeDirectorySource(overrides: Partial<DirectorySource> = {}): DirectorySource {
  return {
    id: 202,
    name: '总部 SCIM 通讯录',
    sourceType: 'SCIM',
    connectionId: null,
    connectionName: null,
    purpose: 'DIRECTORY',
    tenantScope: 'corp-scope',
    credentialConfigured: true,
    credentialHint: '****1234',
    enabled: 1,
    lastSuccessfulSyncAt: '2026-12-01T08:00:00Z',
    gmtModified: '2026-12-01T08:00:00Z',
    ...overrides,
  };
}

function serveLists(
  idps: FederationIdp[],
  connections: FederationConnection[],
  sources: DirectorySource[] = [],
) {
  const savedIdps = [...idps];
  let nextIdpId = Math.max(50, ...idps.map((idp) => idp.id)) + 1;
  server.use(
    http.get('/api/platform/federation/idps', () => HttpResponse.json(ok(savedIdps))),
    http.post('/api/platform/federation/idps', async ({ request }) => {
      const { name, description = null } = await request.json() as Pick<FederationIdp, 'name' | 'description'>;
      const idp = makeIdp({ id: nextIdpId++, name, description });
      savedIdps.push(idp);
      return HttpResponse.json(ok(idp));
    }),
    http.get('/api/platform/federation/connections', () => HttpResponse.json(ok(connections))),
    http.get('/api/platform/directory/sources', () => HttpResponse.json(ok({ items: sources }))),
  );
}

function branding(overrides: Partial<PlatformBranding> = {}): PlatformBranding {
  return { ...DEFAULT_BRANDING, ...overrides };
}

function LocationProbe() {
  const location = useLocation();
  return <output data-testid="page-location">{location.pathname}{location.search}</output>;
}

async function openSourceSettings(rowName: string) {
  const row = (await screen.findByText(rowName, { selector: '.sso-strong' })).closest('tr')!;
  await userEvent.click(within(row).getByRole('button', { name: '源设置' }));
  return screen.findByRole('dialog', { name: '源设置' });
}

function renderPanel(brandingConfig?: PlatformBranding, initialEntry = '/workspaces/branding?tab=enterprise-sso', staleTime = 0) {
  server.use(http.get('/api/platform/branding', () => HttpResponse.json(ok(branding({ canManage: true, ...brandingConfig })))));
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false, staleTime } } });
  return {
    queryClient,
    ...render(
      <QueryClientProvider client={queryClient}>
        <MemoryRouter initialEntries={[initialEntry]}>
          <LocationProbe />
          <Routes>
            <Route path="/workspaces/branding" element={<SsoConfigPanel branding={brandingConfig} />} />
            <Route path="/workspaces/branding/identity-config" element={<EnterpriseIdentityPage />} />
          </Routes>
        </MemoryRouter>
      </QueryClientProvider>,
    ),
  };
}

async function chooseOption(label: string, optionText: string) {
  await userEvent.click(screen.getByRole('combobox', { name: label }));
  const dropdown = await waitFor(() => {
    const open = Array.from(document.querySelectorAll('.ant-select-dropdown')).filter(
      (node) => !node.classList.contains('ant-select-dropdown-hidden'),
    );
    if (open.length === 0) throw new Error('select dropdown is not open');
    return open[open.length - 1] as HTMLElement;
  });
  await userEvent.click(
    await within(dropdown).findByText(optionText, { selector: '.ant-select-item-option-content' }),
  );
}

async function newWizard(protocol='通用 SAML 2.0') {await userEvent.click(await screen.findByRole('link',{name:'新建企业身份接入'}));await screen.findByRole('combobox',{name:'接入来源'});await chooseOption('接入来源',protocol);await userEvent.click(screen.getByRole('button',{name:'下一步'}));}
async function fillSaml(name='SAML source') {for(const[label,value]of[['连接名称',name],['颁发方 / 企业标识','https://id.example'],['IdP 单点登录地址','https://id.example/sso'],['IdP 签名公有证书','CERT']])fireEvent.change(screen.getByRole('textbox',{name:label}),{target:{value}});}
describe('SsoConfigPanel', () => {
  beforeEach(() => {
    document.body.innerHTML = '';
    vi.restoreAllMocks();
    // antd static message portals into body; keep the holder out of the torn-down DOM.
    vi.spyOn(message, 'success').mockImplementation(
      () => undefined as unknown as ReturnType<typeof message.success>,
    );
    vi.spyOn(message, 'error').mockImplementation(
      () => undefined as unknown as ReturnType<typeof message.error>,
    );
    vi.spyOn(message, 'info').mockImplementation(
      () => undefined as unknown as ReturnType<typeof message.info>,
    );
    window.localStorage.clear();
    const versions=new Map<string,number>();
    server.use(http.get('/api/platform/federation/connections/:id/verification',()=>HttpResponse.json(ok({authenticationVersion:1,testedVersion:1,verified:true}))),http.get('/api/platform/federation/sp-metadata',()=>HttpResponse.json(ok({entityId:'platform-sp',acsUrl:'https://platform.example/acs',metadataXml:'<metadata/>'}))),http.get('/api/platform/directory/sources/:id/configuration',({params})=>HttpResponse.json(ok({sourceId:Number(params.id),version:versions.get(String(params.id))??1,config:{},mappings:[],credentialConfigured:false,checkedVersion:null}))),http.put('/api/platform/directory/sources/:id/configuration',({params})=>{const version=(versions.get(String(params.id))??1)+1;versions.set(String(params.id),version);return HttpResponse.json(ok({sourceId:Number(params.id),version,config:{},mappings:[],credentialConfigured:false,checkedVersion:null}));}),http.get('/api/platform/directory/sources/:id/mapping-targets',()=>HttpResponse.json(ok({items:['externalId','nickname']}))));

  });

  afterEach(() => {
    // Modal.confirm 挂在独立 root，RTL cleanup 不卸载它，避免残留弹层串到后续用例。
    Modal.destroyAll();
  });

  it('mobile platform menu separates the three SSO sections even when row IDs match', async () => {
    serveLists([makeIdp()], [makeConnection()], [makeDirectorySource({ id: 11 })]);
    const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    const section = (key: 'directories' | 'connections' | 'idps') => (
      <MemoryRouter>
        <QueryClientProvider client={client}>
          <SsoConfigPanel section={key} />
        </QueryClientProvider>
      </MemoryRouter>
    );
    const { rerender } = render(section('directories'));
    expect(await screen.findByText('总部 SCIM 通讯录')).toBeVisible();
    expect(screen.queryByText('员工 SSO')).toBeNull();
    rerender(section('connections'));
    expect(screen.getByText('员工 SSO')).toBeVisible();
    expect(screen.queryByText('总部 SCIM 通讯录')).toBeNull();
    rerender(section('idps'));
    expect(screen.getByText('集团 AD FS')).toBeVisible();
    expect(screen.queryByText('员工 SSO')).toBeNull();
    client.clear();
  });

  it('lists configured login connections and directory sources by stable id with purpose, type and status', async () => {
    serveLists(
      [makeIdp(), makeIdp({ id: 2, name: '备用 IdP', description: null, enabled: 0 })],
      [
        makeConnection(),
        makeConnection({ id: 12, idpId: 2, idpName: '备用 IdP', name: '备用 SSO' }),
        makeConnection({ id: 13, protocol: 'OIDC', name: '旧 SSO', enabled: 0 }),
        makeConnection({ id: 14, name: '访客 SSO' }),
      ],
      [
        makeDirectorySource({ id: 202, name: '总部 SCIM 通讯录', connectionId: 11, connectionName: '员工 SSO', purpose: 'MIXED' }),
        makeDirectorySource({ id: 11, name: '独立 SCIM 源', sourceType: 'DINGTALK', purpose: 'DIRECTORY' }),
      ],
    );

    renderPanel();

    // 同号连接与目录源按类型分开呈现，不互相覆盖。
    expect(await screen.findByText('集团 AD FS · #11')).toBeInTheDocument();
    expect(screen.getByText('目录源 · #11')).toBeInTheDocument();
    expect(screen.getByText('总部 SCIM 通讯录')).toBeInTheDocument();
    expect(screen.getByText('独立 SCIM 源')).toBeInTheDocument();
    expect(screen.getAllByText('登录与用户同步')).toHaveLength(2);
    expect(screen.getAllByText('企业登录')).toHaveLength(3);
    expect(screen.getByText('目录同步')).toBeInTheDocument();
    expect(screen.getAllByText('SAML 2.0')).toHaveLength(3);
    expect(screen.getByText('OIDC')).toBeInTheDocument();
    expect(screen.getByText('SCIM')).toBeInTheDocument();
    expect(screen.getByText('钉钉通讯录')).toBeInTheDocument();
    expect(screen.getByText('IdP 已停用')).toBeInTheDocument();
    expect(screen.getAllByRole('switch', { name: /切换 .* 的默认登录状态/ })).toHaveLength(4);
    expect(screen.getByRole('switch', { name: '切换 独立 SCIM 源 的同步状态' })).toBeChecked();
  });

  it('shows one enterprise identity table without merging records that share a name or id', async () => {
    const name = '同名接入';
    serveLists(
      [makeIdp(), makeIdp({ id: 11, name })],
      [makeConnection({ name }), makeConnection({ id: 12, name })],
      [makeDirectorySource({ id: 11, name })],
    );
    renderPanel();

    await screen.findByText('身份源 · #11');
    await screen.findByText('目录源 · #11');
    expect(screen.getAllByRole('table')).toHaveLength(1);
    expect(screen.getByText('企业身份接入', { exact: true })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '添加身份提供方' })).not.toBeInTheDocument();
    const rows = screen.getAllByRole('row').slice(1);
    expect(rows).toHaveLength(4);
    for (const row of rows) expect(within(row).getByText(name)).toBeInTheDocument();
    expect(rows.map((row) => row.getAttribute('data-row-key'))).toEqual(['login-11', 'login-12', 'directory-11', 'idp-11']);
  });

  it('opens an unconfigured identity source by its id without presenting it as a usable login', async () => {
    serveLists([makeIdp({ id: 41, enabled: 0 })], []);
    renderPanel();

    const row = (await screen.findByText('集团 AD FS', { selector: '.sso-strong' })).closest('tr')!;
    expect(within(row).getByText('待完善配置')).toBeInTheDocument();
    expect(within(row).queryByText('已启用')).not.toBeInTheDocument();
    expect(within(row).queryByRole('switch')).not.toBeInTheDocument();
    const resume = within(row).getByRole('link', { name: '继续配置' });
    expect(resume).toHaveAttribute('href', '/workspaces/branding/identity-config?idpId=41');
    await userEvent.click(resume);
    expect(screen.getByTestId('page-location')).toHaveTextContent('/workspaces/branding/identity-config?idpId=41');
  });

  it('rechecks cached empty source references after a resumed login succeeds but directory creation fails', async () => {
    const connection = makeConnection({ idpId: 41, protocol: 'DINGTALK', enabled: 0 });
    let reads = 0;
    let finish!: () => void;
    const pending = new Promise<void>((resolve) => { finish = resolve; });
    let created: unknown;
    serveLists([makeIdp({ id: 41 })], []);
    server.use(
      http.get('/api/platform/federation/connections', async () => {
        reads++;
        if (!created) return HttpResponse.json(ok([]));
        await pending;
        return HttpResponse.json(ok([connection]));
      }),
      http.post('/api/platform/federation/connections', async ({ request }) => {
        created = await request.json();
        return HttpResponse.json(ok(connection));
      }),
      http.post('/api/platform/directory/sources', () => HttpResponse.json(fail('directory creation failed'))),
    );
    renderPanel(undefined, undefined, 30_000);
    await userEvent.click(await screen.findByRole('link', { name: '继续配置' }));
    expect(await screen.findByRole('radio', { name: '登录与用户同步' })).toBeChecked();
    await userEvent.click(screen.getByRole('button', { name: '下一步' }));
    for (const [name, value] of [
      ['连接名称', connection.name], ['颁发方 / 企业标识', 'corp-1'],
      ['应用 ID / Client ID', 'app-1'], ['企业 / 目录范围标识', 'corp-1'],
    ]) fireEvent.change(screen.getByRole('textbox', { name }), { target: { value } });
    await userEvent.click(screen.getByRole('button', { name: '保存配置' }));
    await screen.findByText('directory creation failed');
    expect(created).toMatchObject({ idpId: 41, name: connection.name });
    expect(reads).toBe(1);
    await userEvent.click(screen.getByRole('link', { name: '返回企业 SSO' }));
    try {
      await waitFor(() => expect(reads).toBe(2));
      expect(screen.queryByText('待完善配置')).not.toBeInTheDocument();
      expect(screen.queryByRole('button', { name: '删除' })).not.toBeInTheDocument();
      expect(screen.queryByRole('button', { name: '源设置' })).not.toBeInTheDocument();
    } finally {
      finish();
    }
    await screen.findByText(connection.name, { selector: '.sso-strong' });
    expect(screen.queryByRole('link', { name: '继续配置' })).not.toBeInTheDocument();
    expect(screen.queryByText('身份源 · #41')).not.toBeInTheDocument();
  });

  it('keeps a disabled parent source explicit and changes only the selected login connection', async () => {
    const writes: Array<{ path: string; body: unknown }> = [];
    const connections = [makeConnection(), makeConnection({ id: 12, name: '备用 SSO', enabled: 0 })];
    serveLists([makeIdp({ enabled: 0 })], connections);
    server.use(http.put('/api/platform/federation/:resource/:id', async ({ params, request }) => {
      const body = await request.json() as Partial<FederationConnection>;
      writes.push({ path: `${params.resource}/${params.id}`, body });
      const index = connections.findIndex(({ id }) => id === Number(params.id));
      connections[index] = { ...connections[index], ...body };
      return HttpResponse.json(ok(connections[index]));
    }));
    renderPanel();

    const activeRow = (await screen.findByText('员工 SSO', { selector: '.sso-strong' })).closest('tr')!;
    const disabledRow = (await screen.findByText('备用 SSO', { selector: '.sso-strong' })).closest('tr')!;
    expect(within(activeRow).getByText('IdP 已停用')).toBeInTheDocument();
    expect(within(disabledRow).getByText('IdP 已停用')).toBeInTheDocument();
    const disabledSwitch = within(disabledRow).getByRole('switch', { name: '切换 备用 SSO 的启用状态' });
    await userEvent.click(disabledSwitch);
    await waitFor(() => expect(disabledSwitch).toBeChecked());
    expect(within(disabledRow).getByText('IdP 已停用')).toBeInTheDocument();
    expect(within(disabledRow).getByRole('switch', { name: '切换 备用 SSO 的默认登录状态' })).toBeDisabled();
    const activeSwitch = within(activeRow).getByRole('switch', { name: '切换 员工 SSO 的启用状态' });
    await userEvent.click(activeSwitch);
    await waitFor(() => expect(activeSwitch).not.toBeChecked());
    expect(writes).toEqual([
      { path: 'connections/12', body: { enabled: 1 } },
      { path: 'connections/11', body: { enabled: 0 } },
    ]);
  });

  it('keeps unsaved source metadata when explicitly re-enabling the shared source from a login row', async () => {
    let idp = makeIdp({ enabled: 0 });
    const writes: Array<Record<string, unknown>> = [];
    serveLists([idp], [makeConnection(), makeConnection({ id: 12, name: '备用 SSO' })]);
    server.use(
      http.get('/api/platform/federation/idps', () => HttpResponse.json(ok([idp]))),
      http.put('/api/platform/federation/idps/1', async ({ request }) => {
        const body = await request.json() as Partial<FederationIdp>;
        writes.push(body);
        idp = { ...idp, ...body };
        return HttpResponse.json(ok(idp));
      }),
    );
    renderPanel();

    const dialog = await openSourceSettings('员工 SSO');
    expect(within(dialog).getByText('此身份提供方关联 2 个登录连接，启停会同时影响这些登录入口。')).toBeInTheDocument();
    const name = within(dialog).getByLabelText('名称');
    const description = within(dialog).getByLabelText('描述');
    fireEvent.change(name, { target: { value: '集团 AD FS 改名' } });
    fireEvent.change(description, { target: { value: '新的描述' } });

    const toggle = within(dialog).getByRole('switch', { name: '切换 集团 AD FS 的启用状态' });
    await userEvent.click(toggle);
    await waitFor(() => expect(within(dialog).getByRole('switch', { name: '切换 集团 AD FS 的启用状态' })).toBeChecked());
    expect(writes).toEqual([{ enabled: 1 }]);
    expect(name).toHaveValue('集团 AD FS 改名');
    expect(description).toHaveValue('新的描述');

    await userEvent.click(within(dialog).getByRole('button', { name: /^保\s*存$/ }));
    await waitFor(() => expect(writes).toEqual([
      { enabled: 1 },
      { name: '集团 AD FS 改名', description: '新的描述' },
    ]));
    expect(await screen.findByText('集团 AD FS 改名 · #12')).toBeInTheDocument();
  });

  it('explains that source status takes effect immediately and keeps it when metadata editing is canceled', async () => {
    let idp = makeIdp({ enabled: 0 });
    serveLists([idp], []);
    server.use(
      http.get('/api/platform/federation/idps', () => HttpResponse.json(ok([idp]))),
      http.put('/api/platform/federation/idps/1', async ({ request }) => {
        const body = await request.json() as Partial<FederationIdp>;
        idp = { ...idp, ...body };
        return HttpResponse.json(ok(idp));
      }),
    );
    renderPanel();

    const dialog = await openSourceSettings('集团 AD FS');
    const toggle = within(dialog).getByRole('switch', { name: '切换 集团 AD FS 的启用状态' });
    expect(toggle).toHaveAccessibleDescription('启停立即生效。名称和描述需点击保存。');
    fireEvent.change(within(dialog).getByLabelText('名称'), { target: { value: '尚未保存' } });
    await userEvent.click(toggle);
    await waitFor(() => expect(toggle).toBeChecked());

    await userEvent.click(within(dialog).getByRole('button', { name: /取\s*消/ }));
    const reopened = await openSourceSettings('集团 AD FS');
    expect(within(reopened).getByLabelText('名称')).toHaveValue('集团 AD FS');
    expect(within(reopened).getByRole('switch', { name: '切换 集团 AD FS 的启用状态' })).toBeChecked();
  });

  it('opens new linked setup from an existing source without changing that source or its connections', async () => {
    const writes: string[] = [];
    serveLists([makeIdp({ id: 21, enabled: 0 })], [makeConnection({ idpId: 21 })]);
    server.use(http.all('/api/platform/federation/:resource/:id?', ({ request }) => {
      if (request.method === 'GET') return;
      writes.push(request.method);
      return HttpResponse.json(fail('unexpected write'));
    }));
    renderPanel();

    const dialog = await openSourceSettings('员工 SSO');
    const createLinked = within(dialog).getByRole('link', { name: '新建关联接入' });
    expect(createLinked).toHaveAttribute('href', '/workspaces/branding/identity-config?idpId=21');
    await userEvent.click(createLinked);
    expect(screen.getByTestId('page-location')).toHaveTextContent('/workspaces/branding/identity-config?idpId=21');
    expect(writes).toEqual([]);
  });

  it('creates a disabled SAML connection through the complete wizard and waits for readback',async()=>{let body:Record<string,unknown>|null=null;let reads=0;serveLists([makeIdp()],[]);server.use(http.get('/api/platform/federation/connections',()=>{reads++;return HttpResponse.json(ok([]));}),http.post('/api/platform/federation/connections',async({request})=>{body=await request.json() as Record<string,unknown>;return HttpResponse.json(ok(makeConnection({id:23,name:String(body.name),enabled:0})));}));renderPanel();await newWizard();await fillSaml('  New SAML  ');await userEvent.click(screen.getByRole('button',{name:'保存配置'}));await waitFor(()=>expect(body).toMatchObject({protocol:'SAML2',name:'New SAML',enabled:0,issuer:'https://id.example',samlCert:'CERT'}));await waitFor(()=>expect(reads).toBeGreaterThan(1));expect(body).not.toHaveProperty('oidcAuthorizeUrl');expect(screen.queryByRole('dialog')).not.toBeInTheDocument();});

  it('keeps OIDC credential rejection visible in the complete wizard and submits the corrected secret',async()=>{let body:Record<string,unknown>|null=null;serveLists([makeIdp()],[]);server.use(http.post('/api/platform/federation/connections',async({request})=>{body=await request.json() as Record<string,unknown>;return body.clientSecret?HttpResponse.json(ok(makeConnection({id:23,protocol:'OIDC',enabled:0}))):HttpResponse.json(fail('Client secret required'));}));renderPanel();await newWizard('通用 OIDC');for(const[label,value]of[['连接名称','OIDC source'],['颁发方 / 企业标识','https://id.example'],['应用 ID / Client ID','client'],['授权 / CAS 登录地址','https://id.example/auth'],['令牌 / CAS 校验地址','https://id.example/token'],['JWKS 地址','https://id.example/jwks']])fireEvent.change(screen.getByRole('textbox',{name:label}),{target:{value}});await userEvent.click(screen.getByRole('button',{name:'保存配置'}));expect(await screen.findByText('Client secret required')).toBeInTheDocument();expect(message.success).not.toHaveBeenCalled();fireEvent.change(screen.getByLabelText('应用密钥 / 只读搜索密码'),{target:{value:'test-secret'}});await userEvent.click(screen.getByRole('button',{name:'保存配置'}));await waitFor(()=>expect(body).toMatchObject({protocol:'OIDC',clientSecret:'test-secret',enabled:0}));expect(body).not.toHaveProperty('samlCert');});

  it('locks idp and protocol when editing and submits only the touched fields', async () => {
    const connection = makeConnection({
      id: 31,
      name: 'OIDC SSO',
      protocol: 'OIDC',
      oidcAuthorizeUrl: 'https://idp.example.com/authorize',
      oidcTokenUrl: 'https://idp.example.com/token',
      oidcJwksUrl: 'https://idp.example.com/jwks',
      clientId: 'client-1',
      clientSecretMasked: '******',
      clientSecretConfigured: true,
      scopes: 'openid profile',
      allowedTenants: 'tenant-a',
    });
    let updatedBody: Record<string, unknown> | null = null;
    server.use(
      http.get('/api/platform/federation/idps', () => HttpResponse.json(ok([makeIdp()]))),
      http.get('/api/platform/federation/connections', () => HttpResponse.json(ok([connection]))),
      http.put('/api/platform/federation/connections/31', async ({ request }) => {
        updatedBody = await request.json() as Record<string, unknown>;
        return HttpResponse.json(ok(connection));
      }),
    );

    renderPanel();
    await userEvent.click(await screen.findByRole('button', { name: '兼容编辑' }));
    const dialog = await screen.findByRole('dialog');

    expect(within(dialog).getByRole('combobox', { name: '身份提供方' })).toBeDisabled();
    expect(within(dialog).getByRole('combobox', { name: '协议' })).toBeDisabled();
    expect(within(dialog).getByLabelText('Client Secret')).toHaveValue('');
    expect(within(dialog).getByText('仅展示「已配置」标记，不回显已保存密钥。')).toBeInTheDocument();

    const nameInput = within(dialog).getByLabelText('连接名称');
    await userEvent.clear(nameInput);
    await userEvent.type(nameInput, 'OIDC SSO 更新');
    const scopesInput = within(dialog).getByLabelText('Scopes');
    await userEvent.clear(scopesInput);
    await userEvent.clear(within(dialog).getByLabelText('允许的租户'));
    await userEvent.click(within(dialog).getByRole('button', { name: '保存连接' }));

    await waitFor(() => expect(updatedBody).not.toBeNull());
    // 未修改的默认、声明、租户与密钥都不进入请求体，服务端保留原值。
    expect(updatedBody).toEqual({
      name: 'OIDC SSO 更新',
      scopes: '',
      allowedTenants: '',
    });
    await waitFor(() => expect(message.success).toHaveBeenCalledWith('登录连接已更新'));
  });

  it('toggles a connection through a partial update and reports readback refresh', async () => {
    let updatedBody: Record<string, unknown> | null = null;
    server.use(
      http.get('/api/platform/federation/idps', () => HttpResponse.json(ok([makeIdp()]))),
      http.get('/api/platform/federation/connections', () => HttpResponse.json(ok([makeConnection()]))),
      http.put('/api/platform/federation/connections/11', async ({ request }) => {
        updatedBody = await request.json() as Record<string, unknown>;
        return HttpResponse.json(ok(makeConnection({ enabled: 0 })));
      }),
    );

    renderPanel();
    await userEvent.click(await screen.findByRole('switch', { name: '切换 员工 SSO 的启用状态' }));

    await waitFor(() => expect(updatedBody).toEqual({ enabled: 0 }));
    await waitFor(() => expect(message.success).toHaveBeenCalledWith('启用状态已更新'));
  });

  it('keeps the connection switch state and falls back to the localized error when a toggle fails without a message', async () => {
    server.use(
      http.get('/api/platform/federation/idps', () => HttpResponse.json(ok([makeIdp()]))),
      http.get('/api/platform/federation/connections', () => HttpResponse.json(ok([makeConnection()]))),
      http.put('/api/platform/federation/connections/11', () => HttpResponse.json(fail(''))),
    );

    renderPanel();
    const toggle = await screen.findByRole('switch', { name: '切换 员工 SSO 的启用状态' });
    await userEvent.click(toggle);

    await waitFor(() => expect(message.error).toHaveBeenCalledWith('启用状态更新失败'));
    expect(toggle).toBeChecked();
  });

  it('asks for confirmation before disabling an idp that still has connections', async () => {
    const idps = [
      makeIdp(),
      makeIdp({ id: 2, name: '备用 IdP', description: null }),
    ];
    const updated: Array<Record<string, unknown>> = [];
    server.use(
      http.get('/api/platform/federation/idps', () => HttpResponse.json(ok(idps))),
      http.get('/api/platform/federation/connections', () => HttpResponse.json(ok([
        makeConnection(),
        makeConnection({ id: 12, name: '访客 SSO' }),
      ]))),
      http.put('/api/platform/federation/idps/1', async ({ request }) => {
        updated.push(await request.json() as Record<string, unknown>);
        idps[0] = makeIdp({ enabled: 0 });
        return HttpResponse.json(ok(idps[0]));
      }),
      http.put('/api/platform/federation/idps/2', async ({ request }) => {
        updated.push(await request.json() as Record<string, unknown>);
        idps[1] = makeIdp({ id: 2, name: '备用 IdP', enabled: 0 });
        return HttpResponse.json(ok(idps[1]));
      }),
    );

    renderPanel();
    const dialog = await openSourceSettings('员工 SSO');
    await userEvent.click(within(dialog).getByRole('switch', { name: '切换 集团 AD FS 的启用状态' }));

    const title = await screen.findByText('停用「集团 AD FS」？');
    expect(screen.getByText('该身份提供方下 2 个登录连接将同时停止可用，登录页会移除对应入口。'))
      .toBeInTheDocument();
    expect(screen.getByText('若此身份源包含默认登录连接，停用后会保留默认连接并关闭自动跳转。重新启用身份源后，如需恢复自动跳转，请在「登录配置」中开启。'))
      .toBeInTheDocument();
    expect(updated).toEqual([]);
    const popup = title.closest('.ant-popconfirm');
    expect(popup).not.toBeNull();
    const buttons = popup!.querySelectorAll('.ant-popconfirm-buttons button');
    await userEvent.click(buttons[buttons.length - 1] as HTMLButtonElement);

    await waitFor(() => expect(updated).toHaveLength(1));
    expect(updated[0]).toEqual({ enabled: 0 });
    await waitFor(() => expect(message.success).toHaveBeenCalledWith('启用状态已更新'));
    await userEvent.click(within(dialog).getByRole('button', { name: /取\s*消/ }));
    expect(screen.getAllByText('IdP 已停用')).toHaveLength(2);

    const orphanDialog = await openSourceSettings('备用 IdP');
    await userEvent.click(within(orphanDialog).getByRole('switch', { name: '切换 备用 IdP 的启用状态' }));
    await waitFor(() => expect(updated).toHaveLength(2));
    expect(updated[1]).toEqual({ enabled: 0 });
    expect(screen.queryByText('停用「备用 IdP」？')).toBeNull();
    await waitFor(() => expect(message.success).toHaveBeenCalledTimes(2));
  });

  it('invalidates sign-in settings and providers after a source toggle even if management readback fails', async () => {
    serveLists([makeIdp()], [makeConnection({ defaultLogin: true })]);
    const { queryClient } = renderPanel();
    queryClient.setQueryData(LOGIN_POLICY_QUERY_KEY, { autoRedirectEnabled: true, defaultProviderId: 11 });
    queryClient.setQueryData(SSO_PROVIDERS_QUERY_KEY, [{ providerId: 11 }]);
    const dialog = await openSourceSettings('员工 SSO');
    server.use(
      http.put('/api/platform/federation/idps/1', () => HttpResponse.json(ok(makeIdp({ enabled: 0 })))),
      http.get('/api/platform/federation/idps', () => HttpResponse.json(fail('source readback failed'))),
    );
    await userEvent.click(within(dialog).getByRole('switch', { name: '切换 集团 AD FS 的启用状态' }));
    await userEvent.click(await screen.findByRole('button', { name: i18n.t('platform:ssoConfirmDisable') }));
    await waitFor(() => expect(message.error).toHaveBeenCalledWith('source readback failed'));
    expect(queryClient.getQueryState(LOGIN_POLICY_QUERY_KEY)?.isInvalidated).toBe(true);
    expect(queryClient.getQueryState(SSO_PROVIDERS_QUERY_KEY)?.isInvalidated).toBe(true);
  });

  it('surfaces the last-login protection when disabling a source is rejected', async () => {
    const reason = '关闭密码登录后必须保留一个可用的企业登录连接';
    serveLists([makeIdp()], [makeConnection()]);
    server.use(http.put('/api/platform/federation/idps/1', () => HttpResponse.json(fail(reason, '36014'))));
    renderPanel();

    const dialog = await openSourceSettings('员工 SSO');
    const toggle = within(dialog).getByRole('switch', { name: '切换 集团 AD FS 的启用状态' });
    await userEvent.click(toggle);
    await userEvent.click(await screen.findByRole('button', { name: '确认停用' }));

    await waitFor(() => expect(message.error).toHaveBeenCalledWith(reason));
    expect(toggle).toBeChecked();
    expect(dialog).toBeInTheDocument();
    expect(message.success).not.toHaveBeenCalled();
  });

  it('does not report success when the new wizard write cannot be read back',async()=>{let saved=false;serveLists([makeIdp()],[]);server.use(http.get('/api/platform/federation/connections',()=>saved?HttpResponse.json(fail('readback unavailable')):HttpResponse.json(ok([]))),http.post('/api/platform/federation/connections',()=>{saved=true;return HttpResponse.json(ok(makeConnection({id:23,enabled:0})));}));renderPanel();await newWizard();await fillSaml();await userEvent.click(screen.getByRole('button',{name:'保存配置'}));expect(await screen.findByText('readback unavailable')).toBeInTheDocument();expect(message.success).not.toHaveBeenCalled();});

  it('shows load errors, retries the lists and then renders the unconfigured identity source', async () => {
    let idpAttempts = 0;
    server.use(
      http.get('/api/platform/federation/idps', () => {
        idpAttempts += 1;
        return idpAttempts === 1
          ? HttpResponse.json(fail('加载失败'))
          : HttpResponse.json(ok([makeIdp()]));
      }),
      http.get('/api/platform/federation/connections', () => HttpResponse.json(ok([]))),
    );

    renderPanel();

    expect(await screen.findByText('加载企业 SSO 配置失败')).toBeInTheDocument();
    expect(screen.getByText('加载失败')).toBeInTheDocument();

    await userEvent.click(screen.getByRole('button', { name: /重\s*试/ }));

    expect(await screen.findByText('集团 AD FS')).toBeInTheDocument();
    expect(screen.getByText('待完善配置')).toBeInTheDocument();
  });

  it('offers one header creation link without embedding a wizard when all lists are empty', async () => {
    serveLists([], []);
    renderPanel();
    await screen.findByText('还没有企业身份接入');
    const entries = screen.getAllByRole('link', { name: '新建企业身份接入' });
    expect(entries).toHaveLength(1);
    expect(entries[0]).toHaveAttribute('href', '/workspaces/branding/identity-config');
    expect(screen.getByRole('link', { name: '登录配置' })).toHaveAttribute('href', '/workspaces/branding/login-config');
    expect(screen.queryByRole('combobox', { name: '接入来源' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '新建连接' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '添加身份提供方' })).not.toBeInTheDocument();
  });

  it('derives the SAML callback address from the configured deployment domain', async () => {
    serveLists([makeIdp()], [makeConnection()]);

    renderPanel(branding({
      domain: 'https://sso.example.com',
      mcpBaseUrl: 'https://internal.example.com/api/mcp',
    }));
    await userEvent.click(await screen.findByRole('button', { name: '查看' }));

    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByText('https://sso.example.com/api/auth/sso/11/acs')).toBeInTheDocument();
    expect(within(dialog).getByText(
      'SAML 2.0：把该地址填入 IdP 的 ACS / 回复 URL，并确保断言受众与 Issuer 一致。',
    )).toBeInTheDocument();
    expect(within(dialog).getByText(
      '地址以平台部署公网地址为基准，不使用当前浏览器地址；变更域名后需同步更新。',
    )).toBeInTheDocument();
  });

  it('falls back to the current origin for the OIDC callback when no deployment domain is configured', async () => {
    serveLists([makeIdp()], [makeConnection({ id: 12, protocol: 'OIDC', name: 'OIDC SSO' })]);

    renderPanel(branding({ domain: null, mcpBaseUrl: '' }));
    await userEvent.click(await screen.findByRole('button', { name: '查看' }));

    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByText(`${window.location.origin}/api/auth/sso/12/callback`)).toBeInTheDocument();
    expect(within(dialog).getByText(
      'OIDC：把该地址填入应用的 Redirect URI。',
    )).toBeInTheDocument();
  });

  it('keeps an unrecognized protocol raw and view-only instead of falling back to SAML2', async () => {
    serveLists([makeIdp()], [makeConnection({ protocol: 'FUTURE_PROTOCOL', name: 'CAS SSO' })]);

    renderPanel();

    expect(await screen.findByText('FUTURE_PROTOCOL')).toBeInTheDocument();
    const row = screen.getByText('CAS SSO').closest('tr');
    expect(row).not.toBeNull();
    expect(within(row as HTMLElement).queryByRole('button', { name: '兼容编辑' })).toBeNull();
    await userEvent.click(within(row as HTMLElement).getByRole('button', { name: '查看' }));

    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByText('FUTURE_PROTOCOL')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '使用 CAS SSO 登录' })).toBeNull();
  });

  it('renames an unconfigured source and clears its description from the row settings', async () => {
    let updatedBody: Record<string, unknown> | null = null;
    server.use(
      http.get('/api/platform/federation/idps', () => HttpResponse.json(ok([makeIdp()]))),
      http.get('/api/platform/federation/connections', () => HttpResponse.json(ok([]))),
      http.put('/api/platform/federation/idps/1', async ({ request }) => {
        updatedBody = await request.json() as Record<string, unknown>;
        return HttpResponse.json(ok(makeIdp({ name: String(updatedBody.name), description: null })));
      }),
    );

    renderPanel();

    const dialog = await openSourceSettings('集团 AD FS');
    const nameInput = within(dialog).getByLabelText('名称');
    expect(nameInput).toHaveValue('集团 AD FS');
    expect(within(dialog).getByLabelText('描述')).toHaveValue('主 IdP');
    await userEvent.clear(nameInput);
    await userEvent.type(nameInput, '  集团 AD FS 更新  ');
    await userEvent.clear(within(dialog).getByLabelText('描述'));
    await userEvent.click(within(dialog).getByRole('button', { name: /^保\s*存$/ }));

    await waitFor(() => expect(updatedBody).toEqual({ name: '集团 AD FS 更新', description: null }));
    await waitFor(() => expect(message.success).toHaveBeenCalledWith('身份提供方已更新'));
  });

  it('falls back to the localized save error when an idp update returns no message', async () => {
    server.use(
      http.get('/api/platform/federation/idps', () => HttpResponse.json(ok([makeIdp()]))),
      http.get('/api/platform/federation/connections', () => HttpResponse.json(ok([]))),
      http.put('/api/platform/federation/idps/1', () => HttpResponse.json(fail(''))),
    );

    renderPanel();
    const dialog = await openSourceSettings('集团 AD FS');
    const nameInput = within(dialog).getByLabelText('名称');
    await userEvent.clear(nameInput);
    await userEvent.type(nameInput, '改名 IdP');
    await userEvent.click(within(dialog).getByRole('button', { name: /^保\s*存$/ }));

    await waitFor(() => expect(message.error).toHaveBeenCalledWith('身份提供方保存失败'));
    expect(await screen.findByRole('dialog')).toBeInTheDocument();
  });

  it('keeps the complete new-connection wizard input after a backend rejection',async()=>{serveLists([makeIdp()],[]);server.use(http.post('/api/platform/federation/connections',()=>HttpResponse.json(fail('连接名称已存在'))));renderPanel();await newWizard();await fillSaml('Existing name');await userEvent.click(screen.getByRole('button',{name:'保存配置'}));expect(await screen.findByText('连接名称已存在')).toBeInTheDocument();expect(screen.getByRole('textbox',{name:'连接名称'})).toHaveValue('Existing name');expect(message.success).not.toHaveBeenCalled();});

  it('keeps registration policy only on the separate login configuration page', async () => {
    let policyReads=0;let policyWrites=0;
    serveLists([makeIdp()],[makeConnection()]);
    server.use(http.get('/api/platform/federation/auth-config',()=>{policyReads++;return HttpResponse.json(ok({registrationEnabled:true,defaultProviderId:null}));}),http.put('/api/platform/federation/auth-config',()=>{policyWrites++;return HttpResponse.json(ok({}));}));
    renderPanel();await screen.findByText('员工 SSO');
    expect(screen.queryByRole('switch',{name:'允许用户自行注册'})).not.toBeInTheDocument();
    expect(screen.getByRole('link',{name:'登录配置'})).toHaveAttribute('href','/workspaces/branding/login-config');expect(policyReads).toBe(0);expect(policyWrites).toBe(0);
  });

  it('sets a connection as the only default sign-in entry from the table', async () => {
    let savedBody: Record<string, unknown> | null = null;
    server.use(
      http.get('/api/platform/federation/idps', () => HttpResponse.json(ok([makeIdp()]))),
      http.get('/api/platform/federation/connections', () => HttpResponse.json(ok([makeConnection()]))),
      http.put('/api/platform/federation/connections/11', async ({ request }) => {
        savedBody = await request.json() as Record<string, unknown>;
        return HttpResponse.json(ok(makeConnection({ defaultLogin: true })));
      }),
    );

    renderPanel();
    await userEvent.click(
      await screen.findByRole('switch', { name: '切换 员工 SSO 的默认登录状态' }),
    );

    await waitFor(() => expect(savedBody).toEqual({ defaultLogin: true }));
    await waitFor(() => expect(message.success).toHaveBeenCalledWith('已设为唯一默认登录入口'));
  });

  it('saves auto provisioning and the Feishu claim and warns when the channel is not Feishu', async () => {
    let savedBody: Record<string, unknown> | null = null;
    server.use(
      http.get('/api/platform/federation/idps', () => HttpResponse.json(ok([makeIdp()]))),
      http.get('/api/platform/federation/connections', () => HttpResponse.json(ok([makeConnection()]))),
      http.put('/api/platform/federation/connections/11', async ({ request }) => {
        savedBody = await request.json() as Record<string, unknown>;
        return HttpResponse.json(ok(makeConnection({ autoProvision: true, feishuUserIdClaim: 'feishu_user_id' })));
      }),
    );

    renderPanel();
    await userEvent.click(await screen.findByRole('button', { name: '兼容编辑' }));
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByText(/当前消息通道为钉钉/)).toBeInTheDocument();

    await userEvent.click(within(dialog).getByRole('switch', { name: '首次登录自动创建账号' }));
    await userEvent.type(within(dialog).getByLabelText('飞书用户 ID 声明'), 'feishu_user_id');
    await userEvent.click(within(dialog).getByRole('button', { name: '保存连接' }));

    await waitFor(() => expect(savedBody).not.toBeNull());
    expect(savedBody).toEqual({
      autoProvision: 1,
      feishuUserIdClaim: 'feishu_user_id',
    });
    await waitFor(() => expect(message.success).toHaveBeenCalledWith('登录连接已更新'));
  });

  it('saves the username claim and the bind-existing switch once a claim is present', async () => {
    let savedBody: Record<string, unknown> | null = null;
    server.use(
      http.get('/api/platform/federation/idps', () => HttpResponse.json(ok([makeIdp()]))),
      http.get('/api/platform/federation/connections', () => HttpResponse.json(ok([makeConnection()]))),
      http.put('/api/platform/federation/connections/11', async ({ request }) => {
        savedBody = await request.json() as Record<string, unknown>;
        return HttpResponse.json(ok(makeConnection({
          usernameClaim: 'login_name',
          bindExistingByUsername: true,
        })));
      }),
    );

    renderPanel();
    await userEvent.click(await screen.findByRole('button', { name: '兼容编辑' }));
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByRole('switch', { name: '同名账号自动绑定' })).toBeDisabled();

    await userEvent.type(within(dialog).getByLabelText('用户名声明'), ' login_name ');
    const bindSwitch = within(dialog).getByRole('switch', { name: '同名账号自动绑定' });
    expect(bindSwitch).not.toBeDisabled();
    await userEvent.click(bindSwitch);
    await userEvent.click(within(dialog).getByRole('button', { name: '保存连接' }));

    await waitFor(() => expect(savedBody).not.toBeNull());
    expect(savedBody).toEqual({
      usernameClaim: 'login_name',
      bindExistingByUsername: 1,
    });
  });

  it('reloads the username claim and bind switch when editing', async () => {
    const connection = makeConnection({
      usernameClaim: 'login_name',
      bindExistingByUsername: true,
    });
    server.use(
      http.get('/api/platform/federation/idps', () => HttpResponse.json(ok([makeIdp()]))),
      http.get('/api/platform/federation/connections', () => HttpResponse.json(ok([connection]))),
    );

    renderPanel();
    await userEvent.click(await screen.findByRole('button', { name: '兼容编辑' }));
    const dialog = await screen.findByRole('dialog');

    expect(within(dialog).getByLabelText('用户名声明')).toHaveValue('login_name');
    expect(within(dialog).getByRole('switch', { name: '同名账号自动绑定' })).toBeChecked();
  });

  it('submits explicit same-username claiming from the complete new-connection wizard',async()=>{let body:Record<string,unknown>|null=null;serveLists([makeIdp()],[]);server.use(http.post('/api/platform/federation/connections',async({request})=>{body=await request.json() as Record<string,unknown>;return HttpResponse.json(ok(makeConnection({id:23,enabled:0})));}));renderPanel();await newWizard();await fillSaml();fireEvent.change(screen.getByRole('textbox',{name:'登录用户名字段'}),{target:{value:'nameid'}});await userEvent.click(screen.getByRole('switch',{name:'按用户名认领已有账号'}));await userEvent.click(screen.getByRole('button',{name:'保存配置'}));await waitFor(()=>expect(body).toMatchObject({usernameClaim:'nameid',bindExistingByUsername:1,enabled:0}));});

  it('links the sign-in settings entry to the standalone login policy page', async () => {
    serveLists([makeIdp()], [makeConnection()]);
    renderPanel();

    const entry = await screen.findByRole('link', { name: '登录配置' });
    expect(entry).toHaveAttribute('href', '/workspaces/branding/login-config');
  });

  it('opens a directory source detail from the server and shows masked credential and link', async () => {
    const source = makeDirectorySource({ id: 202, connectionId: 11, connectionName: '员工 SSO', purpose: 'MIXED' });
    serveLists([makeIdp()], [makeConnection()], [source]);
    server.use(
      http.get('/api/platform/directory/sources/202', () => HttpResponse.json(ok(makeDirectorySource({
        id: 202,
        name: '总部 SCIM 通讯录（服务端）',
        connectionId: 11,
        connectionName: '员工 SSO',
        purpose: 'MIXED',
      })))),
    );

    renderPanel();
    const row = (await screen.findByText('总部 SCIM 通讯录')).closest('tr') as HTMLElement;
    await userEvent.click(within(row).getByRole('button', { name: '查看' }));

    const dialog = await screen.findByRole('dialog');
    expect(await within(dialog).findByText('总部 SCIM 通讯录（服务端）')).toBeInTheDocument();
    expect(within(dialog).getByText('#11 员工 SSO')).toBeInTheDocument();
    expect(within(dialog).getByText('已配置****1234')).toBeInTheDocument();
    expect(within(dialog).getByText('SCIM')).toBeInTheDocument();
  });

  it('retries a failed directory source detail request', async () => {
    const source = makeDirectorySource({ id: 202 });
    serveLists([], [], [source]);
    let attempts = 0;
    server.use(
      http.get('/api/platform/directory/sources/202', () => {
        attempts += 1;
        return attempts === 1
          ? HttpResponse.json(fail('详情加载失败'))
          : HttpResponse.json(ok(source));
      }),
    );

    renderPanel();
    const row = (await screen.findByText('总部 SCIM 通讯录')).closest('tr') as HTMLElement;
    await userEvent.click(within(row).getByRole('button', { name: '查看' }));

    const dialog = await screen.findByRole('dialog');
    expect(await within(dialog).findByText('目录来源详情加载失败')).toBeInTheDocument();
    expect(within(dialog).getByText('详情加载失败')).toBeInTheDocument();

    await userEvent.click(within(dialog).getByRole('button', { name: /重\s*试/ }));
    expect(await within(dialog).findByText('#202')).toBeInTheDocument();
  });

  it('loads directory configuration from its normal row action and saves metadata changes',async()=>{let body:Record<string,unknown>|null=null;const source=makeDirectorySource({connectionId:null});serveLists([makeIdp()],[makeConnection()],[source]);server.use(http.put('/api/platform/directory/sources/202',async({request})=>{body=await request.json() as Record<string,unknown>;return HttpResponse.json(ok({...source,...body}));}));renderPanel();const row=(await screen.findByText(source.name)).closest('tr')!;await userEvent.click(within(row).getByRole('button',{name:'配置'}));const name=await waitFor(()=>{const input=screen.getByRole('textbox',{name:'连接名称'});expect(input).toHaveValue(source.name);expect(input).toBeEnabled();return input;});expect(screen.getByTestId('page-location')).toHaveTextContent('/workspaces/branding/identity-config?kind=directory&id=202');expect(screen.getByText(`编辑企业身份接入：${source.name}`)).toBeInTheDocument();expect(screen.queryByRole('combobox',{name:'接入来源'})).not.toBeInTheDocument();expect(screen.queryByRole('combobox',{name:'目录连接'})).not.toBeInTheDocument();await userEvent.clear(name);await userEvent.type(name,'Directory 2');await chooseOption('关联的企业登录连接（可选）','员工 SSO · SAML2 #11');await userEvent.click(screen.getByRole('button',{name:'保存配置'}));await waitFor(()=>expect(body).toEqual({name:'Directory 2',connectionId:11}));expect(screen.queryByRole('dialog')).not.toBeInTheDocument();});

  it('clears an explicit directory-to-login association through the complete wizard',async()=>{let body:Record<string,unknown>|null=null;const source=makeDirectorySource({connectionId:11});serveLists([makeIdp()],[makeConnection()],[source]);server.use(http.put('/api/platform/directory/sources/202',async({request})=>{body=await request.json() as Record<string,unknown>;return HttpResponse.json(ok({...source,connectionId:null}));}));renderPanel();const row=(await screen.findByText(source.name)).closest('tr')!;await userEvent.click(within(row).getByRole('button',{name:'配置'}));const combo=await screen.findByRole('combobox',{name:'关联的企业登录连接（可选）'});const clear=combo.closest('.ant-select')?.querySelector('.ant-select-clear');expect(clear).not.toBeNull();await userEvent.click(clear as HTMLElement);await userEvent.click(screen.getByRole('button',{name:'保存配置'}));await waitFor(()=>expect(body).toEqual({clearConnection:true}));});

  it('keeps unchanged directory configuration read-only until an input changes',async()=>{const source=makeDirectorySource();serveLists([makeIdp()],[makeConnection()],[source]);renderPanel();const row=(await screen.findByText(source.name)).closest('tr')!;await userEvent.click(within(row).getByRole('button',{name:'配置'}));await screen.findByRole('textbox',{name:'连接名称'});expect(screen.getByRole('button',{name:'保存配置'})).toBeDisabled();expect(message.success).not.toHaveBeenCalled();});

  it('preserves the complete directory form when a metadata update is rejected',async()=>{const source=makeDirectorySource();serveLists([makeIdp()],[makeConnection()],[source]);server.use(http.put('/api/platform/directory/sources/202',()=>HttpResponse.json(fail('目录名称已存在'))));renderPanel();const row=(await screen.findByText(source.name)).closest('tr')!;await userEvent.click(within(row).getByRole('button',{name:'配置'}));const name=await waitFor(()=>{const input=screen.getByRole('textbox',{name:'连接名称'});expect(input).toHaveValue(source.name);expect(input).toBeEnabled();return input;});await userEvent.clear(name);await userEvent.type(name,'Conflicting directory');await userEvent.click(screen.getByRole('button',{name:'保存配置'}));expect(await screen.findByText('目录名称已存在')).toBeInTheDocument();expect(name).toHaveValue('Conflicting directory');expect(message.success).not.toHaveBeenCalled();});

  it('pauses a directory source from the list after confirmation', async () => {
    const source = makeDirectorySource({ id: 202, enabled: 1 });
    serveLists([makeIdp()], [makeConnection()], [source]);
    let savedBody: Record<string, unknown> | null = null;
    server.use(
      http.put('/api/platform/directory/sources/202', async ({ request }) => {
        savedBody = await request.json() as Record<string, unknown>;
        return HttpResponse.json(ok(makeDirectorySource({ enabled: 0 })));
      }),
    );

    renderPanel();
    await userEvent.click(
      await screen.findByRole('switch', { name: '切换 总部 SCIM 通讯录 的同步状态' }),
    );

    const title = await screen.findByText('暂停「总部 SCIM 通讯录」的目录同步？');
    const popup = title.closest('.ant-popconfirm');
    expect(popup).not.toBeNull();
    const buttons = popup!.querySelectorAll('.ant-popconfirm-buttons button');
    await userEvent.click(buttons[buttons.length - 1] as HTMLButtonElement);

    await waitFor(() => expect(savedBody).toEqual({ enabled: 0 }));
    expect(message.success).toHaveBeenCalledWith('启用状态已更新');
  });

  it('submits every touched field when editing a SAML connection', async () => {
    const connection = makeConnection();
    serveLists([makeIdp()], [connection]);
    let savedBody: Record<string, unknown> | null = null;
    server.use(
      http.put('/api/platform/federation/connections/11', async ({ request }) => {
        savedBody = await request.json() as Record<string, unknown>;
        return HttpResponse.json(ok(connection));
      }),
    );

    renderPanel();
    await userEvent.click(await screen.findByRole('button', { name: '兼容编辑' }));
    const dialog = await screen.findByRole('dialog');

    // 连接原为启用：点两次回到启用并留下 touched 记录，同时解锁默认登录开关。
    const enableSwitch = within(dialog).getByRole('switch', { name: '启用此连接' });
    await userEvent.click(enableSwitch);
    await userEvent.click(enableSwitch);
    const fill = async (label: string, value: string) => {
      const input = within(dialog).getByLabelText(label);
      fireEvent.change(input, { target: { value } });
    };
    await fill('Issuer', 'https://idp2.example.com');
    await fill('SSO 登录地址', 'https://idp2.example.com/sso');
    await fill('签名证书', 'CERT-2');
    await fill('主体标识', 'sub2');
    await fill('显示名称', 'displayName2');
    await fill('邮箱', 'mail2');
    await fill('用户名声明', 'login_name');
    await fill('飞书用户 ID 声明', 'feishu_user_id');
    await userEvent.click(within(dialog).getByRole('switch', { name: '首次登录自动创建账号' }));
    await userEvent.click(within(dialog).getByRole('switch', { name: '同名账号自动绑定' }));
    await userEvent.click(within(dialog).getByRole('switch', { name: '设为默认登录' }));
    await userEvent.click(within(dialog).getByRole('button', { name: '保存连接' }));

    await waitFor(() => expect(savedBody).not.toBeNull());
    expect(savedBody).toMatchObject({
      enabled: 1,
      issuer: 'https://idp2.example.com',
      samlSsoUrl: 'https://idp2.example.com/sso',
      samlCert: 'CERT-2',
      subjectClaim: 'sub2',
      nameClaim: 'displayName2',
      emailClaim: 'mail2',
      usernameClaim: 'login_name',
      feishuUserIdClaim: 'feishu_user_id',
      autoProvision: 1,
      bindExistingByUsername: 1,
      defaultLogin: true,
    });
    expect(savedBody).not.toHaveProperty('clientId');
  });

  it('shows a paused directory source without link, credential or sync history and can resume it', async () => {
    const source = makeDirectorySource({
      id: 203,
      name: '自定义目录',
      sourceType: 'CUSTOM',
      enabled: 0,
      connectionId: null,
      connectionName: null,
      purpose: 'DIRECTORY',
      tenantScope: null,
      credentialConfigured: false,
      credentialHint: null,
      lastSuccessfulSyncAt: null,
    });
    serveLists([], [], [source]);
    let savedBody: Record<string, unknown> | null = null;
    server.use(
      http.get('/api/platform/directory/sources/203', () => HttpResponse.json(ok(source))),
      http.put('/api/platform/directory/sources/203', async ({ request }) => {
        savedBody = await request.json() as Record<string, unknown>;
        return HttpResponse.json(ok(makeDirectorySource({ id: 203, name: '自定义目录', enabled: 1 })));
      }),
    );

    renderPanel();
    expect(await screen.findByText('CUSTOM')).toBeInTheDocument();
    const row = screen.getByText('自定义目录').closest('tr') as HTMLElement;
    await userEvent.click(within(row).getByRole('button', { name: '查看' }));

    const dialog = await screen.findByRole('dialog');
    expect(await within(dialog).findByText('未关联')).toBeInTheDocument();
    expect(within(dialog).getByText('未配置')).toBeInTheDocument();
    expect(within(dialog).getByText('暂无同步记录')).toBeInTheDocument();
    expect(within(dialog).getByText('—')).toBeInTheDocument();
    await userEvent.click(within(dialog).getByRole('button', { name: /关\s*闭/ }));

    await userEvent.click(
      screen.getByRole('switch', { name: '切换 自定义目录 的同步状态' }),
    );

    await waitFor(() => expect(savedBody).toEqual({ enabled: 1 }));
  });

  it('submits the edited OIDC endpoints, client id and an explicitly replaced secret', async () => {
    const connection = makeConnection({
      id: 32,
      name: 'OIDC 登录',
      protocol: 'OIDC',
      issuer: 'https://idp.example.com',
      oidcAuthorizeUrl: 'https://idp.example.com/authorize',
      oidcTokenUrl: 'https://idp.example.com/token',
      oidcJwksUrl: 'https://idp.example.com/jwks',
      clientId: 'client-old',
      clientSecretMasked: '******',
      clientSecretConfigured: true,
    });
    serveLists([makeIdp()], [connection]);
    let savedBody: Record<string, unknown> | null = null;
    server.use(
      http.put('/api/platform/federation/connections/32', async ({ request }) => {
        savedBody = await request.json() as Record<string, unknown>;
        return HttpResponse.json(ok({ ...connection, ...(savedBody as object) }));
      }),
    );

    renderPanel();
    await userEvent.click(await screen.findByRole('button', { name: '兼容编辑' }));
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByLabelText('Client Secret')).toHaveValue('');
    const fill = async (label: string, value: string) => {
      const input = within(dialog).getByLabelText(label);
      fireEvent.change(input, { target: { value } });
    };
    await fill('Authorize URL', 'https://idp2.example.com/authorize');
    await fill('Token URL', 'https://idp2.example.com/token');
    await fill('JWKS URL', 'https://idp2.example.com/jwks');
    await fill('Client ID', 'client-new');
    await fill('Client Secret', 'secret-new');
    await userEvent.click(within(dialog).getByRole('button', { name: '保存连接' }));

    await waitFor(() => expect(savedBody).not.toBeNull());
    expect(savedBody).toEqual({
      oidcAuthorizeUrl: 'https://idp2.example.com/authorize',
      oidcTokenUrl: 'https://idp2.example.com/token',
      oidcJwksUrl: 'https://idp2.example.com/jwks',
      clientId: 'client-new',
      clientSecret: 'secret-new',
    });
    await waitFor(() => expect(message.success).toHaveBeenCalledWith('登录连接已更新'));
  });

  it('keeps compatibility editing and read-only connection details independently cancelable',async()=>{const writes:string[]=[];serveLists([makeIdp()],[makeConnection()]);server.use(http.put('/api/platform/federation/connections/11',()=>{writes.push('connection');return HttpResponse.json(ok(makeConnection()));}));renderPanel();const row=(await screen.findByText('员工 SSO')).closest('tr')!;await userEvent.click(within(row).getByRole('button',{name:'兼容编辑'}));await userEvent.click(within(await screen.findByRole('dialog')).getByRole('button',{name:/取\s*消/}));await waitFor(()=>expect(screen.queryByRole('dialog')).toBeNull());await userEvent.click(within(row).getByRole('button',{name:'查看'}));await userEvent.click(within(await screen.findByRole('dialog')).getByRole('button',{name:/关\s*闭/}));await waitFor(()=>expect(screen.queryByRole('dialog')).toBeNull());expect(writes).toEqual([]);});

  it('confirms disabling the default sign-in connection and explains the auto-start impact', async () => {
    serveLists([makeIdp()], [makeConnection({ defaultLogin: true })]);
    let savedBody: Record<string, unknown> | null = null;
    server.use(
      http.put('/api/platform/federation/connections/11', async ({ request }) => {
        savedBody = await request.json() as Record<string, unknown>;
        return HttpResponse.json(ok(makeConnection({ defaultLogin: true, enabled: 0 })));
      }),
    );

    renderPanel();
    const toggle = await screen.findByRole('switch', { name: '切换 员工 SSO 的启用状态' });
    await userEvent.click(toggle);

    expect(await screen.findByText('停用「员工 SSO」？')).toBeInTheDocument();
    expect(screen.getByText('该连接当前是默认登录，停用后登录页不再自动跳转；请确认仍有其他可用登录方式。'))
      .toBeInTheDocument();
    const popup = screen.getByText('停用「员工 SSO」？').closest('.ant-popconfirm') as HTMLElement;
    await userEvent.click(popup.querySelectorAll('.ant-popconfirm-buttons button')[0] as HTMLButtonElement);
    expect(savedBody).toBeNull();
    expect(toggle).toBeChecked();

    await userEvent.click(toggle);
    await waitFor(() => expect(screen.getByText('停用「员工 SSO」？')).toBeVisible());
    const reopened = screen.getByText('停用「员工 SSO」？').closest('.ant-popconfirm') as HTMLElement;
    const buttons = reopened.querySelectorAll('.ant-popconfirm-buttons button');
    await userEvent.click(buttons[buttons.length - 1] as HTMLButtonElement);

    await waitFor(() => expect(savedBody).toEqual({ enabled: 0 }));
    expect(message.success).toHaveBeenCalledWith('启用状态已更新');
  });

  it('confirms disabling a login connection linked to a directory source with the sync impact', async () => {
    serveLists(
      [makeIdp()],
      [makeConnection()],
      [makeDirectorySource({ id: 202, connectionId: 11, connectionName: '员工 SSO', purpose: 'MIXED' })],
    );
    const writes: string[] = [];
    server.use(
      http.put('/api/platform/federation/connections/11', () => {
        writes.push('connection');
        return HttpResponse.json(ok(makeConnection()));
      }),
    );

    renderPanel();
    await userEvent.click(await screen.findByRole('switch', { name: '切换 员工 SSO 的启用状态' }));

    expect(await screen.findByText('停用「员工 SSO」？')).toBeInTheDocument();
    expect(screen.getByText('该连接关联了目录同步，停用只影响登录入口，已同步的组织与人员数据保留。'))
      .toBeInTheDocument();
    expect(screen.queryByText('该连接当前是默认登录，停用后登录页不再自动跳转；请确认仍有其他可用登录方式。'))
      .toBeNull();
    const popup = screen.getByText('停用「员工 SSO」？').closest('.ant-popconfirm') as HTMLElement;
    await userEvent.click(popup.querySelectorAll('.ant-popconfirm-buttons button')[0] as HTMLButtonElement);

    expect(writes).toEqual([]);
    expect(screen.getByRole('switch', { name: '切换 员工 SSO 的启用状态' })).toBeChecked();
  });

  it('closes the connection editor without writing when nothing changed', async () => {
    serveLists([makeIdp()], [makeConnection()]);
    const writes: string[] = [];
    server.use(
      http.put('/api/platform/federation/connections/11', () => {
        writes.push('connection');
        return HttpResponse.json(ok(makeConnection()));
      }),
    );

    renderPanel();
    await userEvent.click(await screen.findByRole('button', { name: '兼容编辑' }));
    const dialog = await screen.findByRole('dialog');
    await userEvent.click(within(dialog).getByRole('button', { name: '保存连接' }));

    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(writes).toEqual([]);
    expect(message.success).not.toHaveBeenCalled();
  });

  it('navigates from the sole header creation link to the standalone source selector', async () => {
    serveLists([makeIdp()], []);
    renderPanel();
    const pending = await screen.findByText('待完善配置');
    expect(within(pending.closest('tr')!).queryByRole('button', { name: '新建连接' })).not.toBeInTheDocument();
    expect(screen.getAllByRole('link', { name: '新建企业身份接入' })).toHaveLength(1);
    await userEvent.click(screen.getByRole('link', { name: '新建企业身份接入' }));
    expect(await screen.findByRole('combobox', { name: '接入来源' })).toBeInTheDocument();
    expect(screen.getByTestId('page-location')).toHaveTextContent('/workspaces/branding/identity-config');
    expect(screen.getByRole('radio', { name: '登录与用户同步' })).toBeChecked();
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  });

  it('starts standalone setup without a reset button or existing configuration selectors', async () => {
    serveLists([makeIdp()], [makeConnection()], [makeDirectorySource({ sourceType: 'DINGTALK' })]);
    renderPanel();
    await userEvent.click(await screen.findByRole('link', { name: '新建企业身份接入' }));
    expect(await screen.findByRole('combobox', { name: '接入来源' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '新建连接' })).not.toBeInTheDocument();
    expect(screen.queryByRole('combobox', { name: '编辑已配置连接' })).not.toBeInTheDocument();
    expect(screen.queryByRole('combobox', { name: '目录连接' })).not.toBeInTheDocument();
  });

  it('forwards a legacy verification return to the standalone identity page', async () => {
    serveLists([makeIdp()], [makeConnection()]);
    renderPanel(undefined, '/workspaces/branding?tab=enterprise-sso&verified=11');
    await waitFor(() => expect(screen.getByTestId('page-location')).toHaveTextContent('/workspaces/branding/identity-config?verified=11'));
    expect(await screen.findByText('编辑企业身份接入：员工 SSO')).toBeInTheDocument();
    expect(screen.queryByRole('combobox', { name: '接入来源' })).not.toBeInTheDocument();
    expect(screen.queryByRole('combobox', { name: '编辑已配置连接' })).not.toBeInTheDocument();
    expect(screen.queryByRole('combobox', { name: '目录连接' })).not.toBeInTheDocument();
  });

  it('shows the OIDC connection detail with the secret marked configured only', async () => {
    serveLists([makeIdp()], [makeConnection({
      id: 33,
      name: 'OIDC 登录',
      protocol: 'OIDC',
      issuer: 'https://idp.example.com',
      oidcAuthorizeUrl: 'https://idp.example.com/authorize',
      oidcTokenUrl: 'https://idp.example.com/token',
      oidcJwksUrl: 'https://idp.example.com/jwks',
      clientId: 'client-1',
      clientSecretMasked: '******',
      clientSecretConfigured: true,
    })]);

    renderPanel();
    await userEvent.click(await screen.findByRole('button', { name: '查看' }));

    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByText('已配置')).toBeInTheDocument();
    expect(within(dialog).queryByText('未配置')).toBeNull();
  });

  it('keeps the directory switch restored and shows the localized error when pausing fails', async () => {
    serveLists([makeIdp()], [makeConnection()], [makeDirectorySource({ id: 202, enabled: 1 })]);
    server.use(
      http.put('/api/platform/directory/sources/202', () => HttpResponse.json(fail(''))),
    );

    renderPanel();
    await userEvent.click(await screen.findByRole('switch', { name: '切换 总部 SCIM 通讯录 的同步状态' }));

    const title = await screen.findByText('暂停「总部 SCIM 通讯录」的目录同步？');
    const popup = title.closest('.ant-popconfirm') as HTMLElement;
    const buttons = popup.querySelectorAll('.ant-popconfirm-buttons button');
    await userEvent.click(buttons[buttons.length - 1] as HTMLButtonElement);

    await waitFor(() => expect(message.error).toHaveBeenCalledWith('启用状态更新失败'));
    expect(screen.getByRole('switch', { name: '切换 总部 SCIM 通讯录 的同步状态' })).toBeChecked();
  });
  it.each(['DINGTALK','FEISHU','WECOM','OAUTH2','CAS','LDAP','AD','OIDC','SAML2'])('opens the normal configure action in the complete %s wizard',async protocol=>{
    const connection=makeConnection({name:'Configured enterprise connection',protocol,protocolConfig:{agentId:'enterprise-agent',url:'ldaps://directory.example'}});
    serveLists([makeIdp()],[connection]);renderPanel();const row=(await screen.findByText(connection.name)).closest('tr')!;
    await userEvent.click(within(row).getByRole('button',{name:'配置'}));
    expect(await screen.findByRole('textbox',{name:'连接名称'})).toHaveValue(connection.name);
    expect(screen.getByTestId('page-location')).toHaveTextContent('/workspaces/branding/identity-config?kind=login&id=11');
    expect(screen.getByText(`编辑企业身份接入：${connection.name}`)).toBeInTheDocument();
    expect(screen.queryByRole('combobox', { name: '接入来源' })).not.toBeInTheDocument();
    expect(screen.queryByRole('combobox', { name: '编辑已配置连接' })).not.toBeInTheDocument();
    expect(screen.queryByRole('combobox', { name: '目录连接' })).not.toBeInTheDocument();
    expect(screen.getByRole('textbox',{name:'颁发方 / 企业标识'})).toHaveValue(connection.issuer);
    expect(screen.getByRole('radio',{name:'登录'})).toBeChecked();expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    if(protocol==='WECOM')expect(screen.getByRole('textbox',{name:'AgentId'})).toHaveValue('enterprise-agent');
    if(protocol==='LDAP'||protocol==='AD')expect(screen.getByRole('textbox',{name:'目录 LDAPS 地址'})).toHaveValue('ldaps://directory.example');
  });


  it('deletes a login connection after confirmation and re-reads the configured lists', async () => {
    let deletedPath: string | null = null;
    let connectionGets = 0;
    let idpDeletes = 0;
    server.use(
      http.get('/api/platform/federation/idps', () => HttpResponse.json(ok([makeIdp()]))),
      http.get('/api/platform/federation/connections', () => {
        connectionGets += 1;
        return HttpResponse.json(ok(connectionGets === 1 ? [makeConnection()] : []));
      }),
      http.get('/api/platform/directory/sources', () => HttpResponse.json(ok({ items: [] }))),
      http.delete('/api/platform/federation/connections/11', ({ request }) => {
        deletedPath = new URL(request.url).pathname;
        return HttpResponse.json(ok(null));
      }),
      http.delete('/api/platform/federation/idps/1', () => {
        idpDeletes += 1;
        return HttpResponse.json(ok(null));
      }),
    );

    const { queryClient } = renderPanel();
    queryClient.setQueryData(FEDERATION_AUTH_CONFIG_QUERY_KEY, { defaultProviderId: 11, autoRedirectEnabled: true });
    await userEvent.click(within((await screen.findByText('员工 SSO', { selector: '.sso-strong' })).closest('tr')!).getByRole('button', { name: '删除' }));

    await waitFor(() => expect(screen.getAllByText('删除「员工 SSO」？').length).toBeGreaterThan(0));
    expect(screen.getByText('删除后不可恢复，该登录连接会从登录页移除。')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: '确认删除' }));

    await waitFor(() => expect(deletedPath).toBe('/api/platform/federation/connections/11'));
    await waitFor(() => expect(message.success).toHaveBeenCalledWith('登录连接已删除'));
    await waitFor(() => expect(connectionGets).toBeGreaterThanOrEqual(2));
    expect(queryClient.getQueryState(FEDERATION_AUTH_CONFIG_QUERY_KEY)?.isInvalidated).toBe(true);
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    expect(screen.queryByText('员工 SSO')).not.toBeInTheDocument();
    const orphan = (await screen.findByText('身份源 · #1')).closest('tr')!;
    expect(within(orphan).getByText('待完善配置')).toBeInTheDocument();
    expect(idpDeletes).toBe(0);
    expect(message.error).not.toHaveBeenCalled();
  });

  it('warns that deleting the default sign-in connection clears the default setting', async () => {
    serveLists([makeIdp()], [makeConnection({ defaultLogin: true })]);

    renderPanel();
    await userEvent.click(within((await screen.findByText('员工 SSO', { selector: '.sso-strong' })).closest('tr')!).getByRole('button', { name: '删除' }));

    await waitFor(() => expect(screen.getAllByText('删除「员工 SSO」？').length).toBeGreaterThan(0));
    expect(screen.getByText('该连接是当前默认登录，删除后会自动取消默认登录。')).toBeInTheDocument();
  });

  it('disables deletion while a directory source still links the connection and explains why', async () => {
    serveLists(
      [makeIdp()],
      [makeConnection()],
      [makeDirectorySource({ id: 202, name: '总部 SCIM 通讯录', connectionId: 11, connectionName: '员工 SSO', purpose: 'MIXED' })],
    );

    renderPanel();
    const deleteButton = within((await screen.findByText('员工 SSO', { selector: '.sso-strong' })).closest('tr')!).getByRole('button', { name: '删除' });
    expect(deleteButton).toBeDisabled();

    await userEvent.hover(deleteButton.parentElement as HTMLElement);

    const tooltip = await screen.findByRole('tooltip');
    expect(within(tooltip).getByText('该连接被目录来源「总部 SCIM 通讯录」关联，请先在目录来源中解除关联后再删除。'))
      .toBeInTheDocument();
  });

  it('keeps the row and surfaces the backend reason when deletion is rejected', async () => {
    serveLists([makeIdp()], [makeConnection()]);
    server.use(
      http.delete('/api/platform/federation/connections/11', () => HttpResponse.json(
        fail('该登录方式下仍有已绑定的企业身份，无法删除', '36013'),
      )),
    );

    renderPanel();
    await userEvent.click(within((await screen.findByText('员工 SSO', { selector: '.sso-strong' })).closest('tr')!).getByRole('button', { name: '删除' }));
    await waitFor(() => expect(screen.getAllByText('删除「员工 SSO」？').length).toBeGreaterThan(0));
    await userEvent.click(screen.getByRole('button', { name: '确认删除' }));

    await waitFor(() => expect(message.error)
      .toHaveBeenCalledWith('该登录方式下仍有已绑定的企业身份，无法删除'));
    expect(message.success).not.toHaveBeenCalled();
    expect(screen.getByText('员工 SSO')).toBeInTheDocument();
    expect(screen.getByRole('dialog')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '确认删除' })).toBeEnabled();
  });

  it('offers deletion only on login rows, never on directory source rows', async () => {
    serveLists(
      [makeIdp()],
      [makeConnection(), makeConnection({ id: 12, name: '备用 SSO' })],
      [makeDirectorySource({ id: 202, name: '独立 SCIM 源' })],
    );

    renderPanel();
    await screen.findByText('目录源 · #202');

    const configuredTable = screen.getByText('目录源 · #202').closest('table')!;
    expect(within(configuredTable).getAllByRole('button', { name: '删除' })).toHaveLength(2);
    const directoryRow = screen.getByText('目录源 · #202').closest('tr')!;
    expect(within(directoryRow).queryByRole('button', { name: '删除' })).not.toBeInTheDocument();
  });

  it('cancels deletion without making a request', async () => {
    let deletes = 0;
    serveLists([makeIdp()], [makeConnection()]);
    server.use(http.delete('/api/platform/federation/connections/11', () => {
      deletes += 1;
      return HttpResponse.json(ok(null));
    }));
    renderPanel();
    await userEvent.click(within((await screen.findByText('员工 SSO', { selector: '.sso-strong' })).closest('tr')!).getByRole('button', { name: '删除' }));
    const dialog = await screen.findByRole('dialog');
    await userEvent.click(within(dialog).getByRole('button', { name: /取\s*消/ }));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    expect(deletes).toBe(0);
    expect(screen.getByText('员工 SSO')).toBeInTheDocument();
    expect(message.success).not.toHaveBeenCalled();
  });

  it.each([
    ['无权删除企业登录连接', '403', 403],
    ['关闭密码登录后必须保留一个可用的企业登录连接', '36014', 200],
  ])('keeps deletion confirmation open when the server rejects: %s', async (reason, code, status) => {
    serveLists([makeIdp()], [makeConnection()]);
    server.use(http.delete('/api/platform/federation/connections/11', () =>
      HttpResponse.json(fail(reason, code), { status })));
    renderPanel();
    await userEvent.click(within((await screen.findByText('员工 SSO', { selector: '.sso-strong' })).closest('tr')!).getByRole('button', { name: '删除' }));
    const dialog = await screen.findByRole('dialog');
    await userEvent.click(within(dialog).getByRole('button', { name: '确认删除' }));
    await waitFor(() => expect(message.error).toHaveBeenCalledWith(reason));
    expect(screen.getByRole('dialog')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '确认删除' })).toBeEnabled();
    expect(screen.getByText('员工 SSO')).toBeInTheDocument();
    expect(message.success).not.toHaveBeenCalled();
  });

  describe('identity provider deletion', () => {
    async function providerDeleteButton(name = '集团 AD FS') {
      const row = (await screen.findByText(name, { selector: '.sso-strong' })).closest('tr')!;
      return within(row).getByText(i18n.t('platform:ssoDeleteIdp')).closest('button')!;
    }

    it('does not offer deletion of a referenced provider and explains its connection count', async () => {
      serveLists([makeIdp()], [makeConnection(), makeConnection({ id: 12, name: 'Backup SSO' })]);
      renderPanel();
      const dialog = await openSourceSettings('员工 SSO');
      expect(within(dialog).getByText('此身份提供方关联 2 个登录连接，启停会同时影响这些登录入口。')).toBeInTheDocument();
      expect(within(dialog).queryByRole('button', { name: '删除' })).not.toBeInTheDocument();
      expect(screen.queryByText('集团 AD FS', { selector: '.sso-strong' })).not.toBeInTheDocument();
    });

    it('keeps deletion unavailable until connection references are loaded', async () => {
      let finish!: () => void;
      const pending = new Promise<void>((resolve) => { finish = resolve; });
      serveLists([makeIdp()], []);
      server.use(http.get('/api/platform/federation/connections', async () => {
        await pending;
        return HttpResponse.json(ok([]));
      }));
      const { queryClient } = renderPanel();
      await waitFor(() => expect(queryClient.getQueryData(FEDERATION_IDPS_QUERY_KEY)).toEqual([makeIdp()]));
      expect(screen.queryByRole('button', { name: '删除' })).not.toBeInTheDocument();
      finish();
      expect(await providerDeleteButton()).toBeEnabled();
    });

    it('does not expose provider deletion when connection references cannot be read', async () => {
      serveLists([makeIdp()], []);
      server.use(http.get('/api/platform/federation/connections', () => HttpResponse.json(fail('connection list unavailable'))));
      renderPanel();
      await screen.findByText('connection list unavailable');
      expect(screen.queryByRole('button', { name: '删除' })).not.toBeInTheDocument();
    });

    it('issues DELETE for the stable provider id and reads back all lists before reporting success', async () => {
      let deletedPath: string | null = null;
      const reads = { idps: 0, connections: 0, directories: 0 };
      server.use(
        http.get('/api/platform/federation/idps', () => {
          reads.idps += 1;
          return HttpResponse.json(ok(deletedPath ? [] : [makeIdp()]));
        }),
        http.get('/api/platform/federation/connections', () => {
          reads.connections += 1;
          return HttpResponse.json(ok([]));
        }),
        http.get('/api/platform/directory/sources', () => {
          reads.directories += 1;
          return HttpResponse.json(ok({ items: [] }));
        }),
        http.delete('/api/platform/federation/idps/1', ({ request }) => {
          deletedPath = new URL(request.url).pathname;
          return HttpResponse.json(ok(null));
        }),
      );
      renderPanel();
      await waitFor(async () => expect(await providerDeleteButton()).toBeEnabled());
      await userEvent.click(await providerDeleteButton());
      await userEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: '确认删除' }));
      await waitFor(() => expect(message.success).toHaveBeenCalledWith('身份提供方已删除'));
      expect(deletedPath).toBe('/api/platform/federation/idps/1');
      expect(reads).toEqual({ idps: 2, connections: 2, directories: 2 });
      await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
      expect(screen.queryByText('集团 AD FS', { selector: '.sso-strong' })).not.toBeInTheDocument();
      expect(message.error).not.toHaveBeenCalled();
    });

    it('retains confirmation and the row when the backend rejects provider deletion', async () => {
      serveLists([makeIdp()], []);
      server.use(http.delete('/api/platform/federation/idps/1', () => HttpResponse.json(fail('仍有关联登录连接，无法删除', '36010'))));
      renderPanel();
      await waitFor(async () => expect(await providerDeleteButton()).toBeEnabled());
      await userEvent.click(await providerDeleteButton());
      await userEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: '确认删除' }));
      await waitFor(() => expect(message.error).toHaveBeenCalledWith('仍有关联登录连接，无法删除'));
      expect(screen.getByRole('dialog')).toBeInTheDocument();
      expect(screen.getByRole('button', { name: '确认删除' })).toBeEnabled();
      expect(await providerDeleteButton()).toBeEnabled();
      expect(message.success).not.toHaveBeenCalled();
    });

    it('retains confirmation without reporting success when deletion cannot be read back', async () => {
      let deleted = false;
      serveLists([makeIdp()], []);
      server.use(
        http.delete('/api/platform/federation/idps/1', () => {
          deleted = true;
          return HttpResponse.json(ok(null));
        }),
        http.get('/api/platform/federation/idps', () => HttpResponse.json(deleted ? fail('provider readback unavailable') : ok([makeIdp()]))),
      );
      renderPanel();
      await waitFor(async () => expect(await providerDeleteButton()).toBeEnabled());
      await userEvent.click(await providerDeleteButton());
      await userEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: '确认删除' }));
      await waitFor(() => expect(message.error).toHaveBeenCalledWith('provider readback unavailable'));
      expect(screen.getByRole('dialog')).toBeInTheDocument();
      expect(await providerDeleteButton()).toBeEnabled();
      expect(screen.getByRole('button', { name: '确认删除' })).toBeEnabled();
      expect(message.success).not.toHaveBeenCalled();
    });

    it('prevents duplicate deletion and disables cancellation and source actions while pending', async () => {
      let deletes = 0;
      let finish!: () => void;
      const pending = new Promise<void>((resolve) => { finish = resolve; });
      serveLists([makeIdp()], []);
      server.use(http.delete('/api/platform/federation/idps/1', async () => {
        deletes += 1;
        await pending;
        return HttpResponse.json(fail('deletion delayed'));
      }));
      renderPanel();
      await waitFor(async () => expect(await providerDeleteButton()).toBeEnabled());
      await userEvent.click(await providerDeleteButton());
      const dialog = await screen.findByRole('dialog');
      const confirm = within(dialog).getByRole('button', { name: '确认删除' });
      fireEvent.click(confirm);
      fireEvent.click(confirm);
      await waitFor(() => expect(deletes).toBe(1));
      expect(confirm).toHaveClass('ant-btn-loading');
      expect(within(dialog).getByRole('button', { name: /取\s*消/ })).toBeDisabled();
      const pendingDelete = await providerDeleteButton();
      const row = pendingDelete.closest('tr')!;
      expect(pendingDelete).toBeDisabled();
      expect(within(row).getByRole('button', { name: '源设置' })).toBeDisabled();
      expect(within(row).queryByRole('link', { name: '继续配置' })).not.toBeInTheDocument();
      finish();
      await waitFor(() => expect(message.error).toHaveBeenCalledWith('deletion delayed'));
      expect(deletes).toBe(1);
      expect(confirm).not.toHaveClass('ant-btn-loading');
      expect(within(dialog).getByRole('button', { name: /取\s*消/ })).toBeEnabled();
    });

    it('uses a localized fallback when the backend returns an empty message', async () => {
      serveLists([makeIdp()], []);
      server.use(http.delete('/api/platform/federation/idps/1', () => HttpResponse.json(fail(''))));
      renderPanel();
      await waitFor(async () => expect(await providerDeleteButton()).toBeEnabled());
      await userEvent.click(await providerDeleteButton());
      await userEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: '确认删除' }));
      await waitFor(() => expect(message.error).toHaveBeenCalledWith('身份提供方删除失败'));
      expect(screen.getByRole('dialog')).toBeInTheDocument();
      expect(message.success).not.toHaveBeenCalled();
    });

    it('retries only the readback after a successful DELETE when the first readback failed', async () => {
      let deletes = 0;
      let readbacks = 0;
      serveLists([makeIdp()], []);
      server.use(
        http.delete('/api/platform/federation/idps/1', () => {
          deletes += 1;
          return HttpResponse.json(ok(null));
        }),
        http.get('/api/platform/federation/idps', () => {
          if (!deletes) return HttpResponse.json(ok([makeIdp()]));
          readbacks += 1;
          return HttpResponse.json(readbacks === 1 ? fail('readback temporarily unavailable') : ok([]));
        }),
      );
      renderPanel();
      await waitFor(async () => expect(await providerDeleteButton()).toBeEnabled());
      await userEvent.click(await providerDeleteButton());
      await userEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: '确认删除' }));
      await waitFor(() => expect(message.error).toHaveBeenCalledWith('readback temporarily unavailable'));
      await userEvent.click(screen.getByRole('button', { name: '确认删除' }));
      await waitFor(() => expect(message.success).toHaveBeenCalledWith('身份提供方已删除'));
      expect(deletes).toBe(1);
      expect(readbacks).toBe(2);
      await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    });

    it('renders the provider deletion confirmation and empty-message fallback in English', async () => {
      await i18n.changeLanguage('en-US');
      try {
        serveLists([makeIdp()], []);
        server.use(http.delete('/api/platform/federation/idps/1', () => HttpResponse.json(fail(''))));
        renderPanel();
        await waitFor(async () => expect(await providerDeleteButton()).toBeEnabled());
        await userEvent.click(await providerDeleteButton());
        const dialog = await screen.findByRole('dialog');
        expect(dialog).toHaveAccessibleName('Delete “集团 AD FS”?');
        expect(within(dialog).getByText('Deletion cannot be undone. Confirm that this identity provider is no longer needed.')).toBeInTheDocument();
        await userEvent.click(within(dialog).getByRole('button', { name: 'Delete' }));
        await waitFor(() => expect(message.error).toHaveBeenCalledWith('Failed to delete identity provider'));
        expect(screen.getByRole('dialog')).toBeInTheDocument();
        expect(message.success).not.toHaveBeenCalled();
      } finally {
        await i18n.changeLanguage('zh-CN');
      }
    });

    it('cancels without issuing a DELETE request', async () => {
      let deletes = 0;
      serveLists([makeIdp()], []);
      server.use(http.delete('/api/platform/federation/idps/1', () => {
        deletes += 1;
        return HttpResponse.json(ok(null));
      }));
      renderPanel();
      await waitFor(async () => expect(await providerDeleteButton()).toBeEnabled());
      await userEvent.click(await providerDeleteButton());
      const dialog = await screen.findByRole('dialog');
      expect(dialog).toHaveAccessibleName('删除「集团 AD FS」？');
      expect(within(dialog).getByText('删除后不可恢复，请确认该身份提供方已不再使用。')).toBeInTheDocument();
      await userEvent.click(within(dialog).getByRole('button', { name: /取\s*消/ }));
      await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
      expect(deletes).toBe(0);
      expect(screen.getByText('集团 AD FS', { selector: '.sso-strong' })).toBeInTheDocument();
      expect(message.success).not.toHaveBeenCalled();
    });
  });

});
