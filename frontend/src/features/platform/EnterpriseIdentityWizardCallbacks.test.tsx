import { beforeEach, describe, expect, it, vi } from 'vitest';
import {
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { Link, MemoryRouter, Route, Routes } from 'react-router-dom';
import { i18n } from '@/shared/i18n';
import { useAuthStore } from '@/shared/auth/store';
import { EnterpriseIdentityWizard } from './EnterpriseIdentityWizard';
import * as federation from './ssoApi';
import * as directory from './enterpriseDirectoryApi';

vi.mock('./DirectoryRoleRulesEditor', () => ({
  DirectoryRoleRulesEditor: () => null,
}));

const makeProps = () => ({
  idps: [{ id: 1, name: 'Enterprise', description: null, enabled: 1 }],
  connections: [] as federation.FederationConnection[],
  directories: [] as federation.DirectorySource[],
  onSaved: vi.fn().mockResolvedValue(undefined),
});

const loginConnection: federation.FederationConnection = {
  id: 7,
  version: 1,
  idpId: 1,
  idpName: 'Enterprise',
  name: 'Internal login',
  protocol: 'DINGTALK',
  enabled: 0,
  issuer: 'corp-1',
  samlSsoUrl: null,
  samlCert: null,
  oidcAuthorizeUrl: null,
  oidcTokenUrl: null,
  oidcJwksUrl: null,
  clientId: 'app-1',
  clientSecretConfigured: true,
  clientSecretMasked: '********',
  scopes: null,
  subjectClaim: 'employeeId',
  nameClaim: null,
  emailClaim: null,
  usernameClaim: null,
  feishuUserIdClaim: null,
  autoProvision: false,
  bindExistingByUsername: false,
  defaultLogin: false,
  allowedTenants: null,
  sortOrder: null,
  protocolConfig: { agentId: 'existing-agent' },
};

const samlConnection: federation.FederationConnection = {
  ...loginConnection,
  id: 11,
  version: 1,
  protocol: 'SAML2',
  issuer: 'https://id.example',
  samlSsoUrl: 'https://id.example/sso',
  samlCert: 'YWJj',
  clientId: null,
  protocolConfig: {},
};

const ldapConnection: federation.FederationConnection = {
  ...loginConnection,
  id: 21,
  version: 1,
  protocol: 'LDAP',
  issuer: 'ldaps://directory.example',
  protocolConfig: {
    url: 'ldaps://directory.example',
    baseDn: 'dc=example',
    bindDn: 'cn=readonly,dc=example',
  },
};

const makeDirectorySource = (
  overrides: Partial<federation.DirectorySource> = {},
): federation.DirectorySource => ({
  id: 9,
  name: 'Contact source',
  sourceType: 'DINGTALK',
  connectionId: null,
  connectionName: null,
  purpose: 'DIRECTORY',
  tenantScope: 'corp-1',
  credentialConfigured: false,
  credentialHint: null,
  enabled: 0,
  lastSuccessfulSyncAt: null,
  gmtModified: null,
  ...overrides,
});

const makeConfiguration = (
  overrides: Partial<directory.DirectoryConfiguration> = {},
): directory.DirectoryConfiguration => ({
  sourceId: 9,
  version: 2,
  config: {},
  mappings: [],
  credentialConfigured: false,
  checkedVersion: null,
  ...overrides,
});

function stubVerification() {
  return vi.spyOn(directory, 'getFederationVerification').mockResolvedValue({
    authenticationVersion: 1,
    testedVersion: null,
    verified: false,
  });
}

async function choose(label: string, option: string) {
  await userEvent.click(screen.getByRole('combobox', { name: label }));
  await userEvent.click(
    await screen.findByText(option, {
      selector: '.ant-select-item-option-content',
    }),
  );
}

async function confirmPopconfirm(title: string) {
  const titleNode = await screen.findByText(title);
  const popup = titleNode.closest('.ant-popconfirm') as HTMLElement;
  expect(popup).not.toBeNull();
  const buttons = popup.querySelectorAll('.ant-popconfirm-buttons button');
  await userEvent.click(buttons[buttons.length - 1] as HTMLButtonElement);
}

beforeEach(async () => {
  vi.restoreAllMocks();
  useAuthStore.getState().clear();
  await i18n.changeLanguage('zh-CN');
  Object.defineProperty(URL, 'createObjectURL', {
    configurable: true,
    writable: true,
    value: vi.fn(() => 'blob:identity-file'),
  });
  Object.defineProperty(URL, 'revokeObjectURL', {
    configurable: true,
    writable: true,
    value: vi.fn(),
  });
});

describe('EnterpriseIdentityWizard callbacks', () => {
  it('restores retained navigation memory when a non-standalone wizard remounts (restore L397)', async () => {
    useAuthStore.getState().setTokens('access-1', 'refresh-1');
    useAuthStore.getState().setUser({
      id: 7,
      username: 'admin',
      nickname: '管理员',
      email: 'admin@example.com',
    });
    render(
      <MemoryRouter initialEntries={['/first']}>
        <Routes>
          <Route
            path="/first"
            element={<EnterpriseIdentityWizard {...makeProps()} />}
          />
          <Route
            path="/workspaces/branding/login-config"
            element={<Link to="/second">打开第二个向导</Link>}
          />
          <Route
            path="/second"
            element={<EnterpriseIdentityWizard {...makeProps()} />}
          />
        </Routes>
      </MemoryRouter>,
    );
    await choose('接入来源', '飞书');
    await userEvent.click(screen.getByRole('link', { name: '登录配置' }));
    await userEvent.click(
      await screen.findByRole('link', { name: '打开第二个向导' }),
    );
    await waitFor(() =>
      expect(
        screen.getByRole('combobox', { name: '接入来源' }).closest('.ant-select'),
      ).toHaveTextContent('飞书'),
    );
  });

  it('selects a saved connection and clears it from the saved connection selector (L1273, L1274)', async () => {
    stubVerification();
    render(
      <EnterpriseIdentityWizard
        {...makeProps()}
        connections={[loginConnection]}
      />,
    );
    await userEvent.click(
      screen.getByRole('combobox', { name: '编辑已配置连接' }),
    );
    await userEvent.click(
      await screen.findByText('Internal login · DINGTALK #7', {
        selector: '.ant-select-item-option-content',
      }),
    );
    await userEvent.click(screen.getByRole('button', { name: '下一步' }));
    await waitFor(() =>
      expect(screen.getByRole('textbox', { name: '连接名称' })).toHaveValue(
        'Internal login',
      ),
    );
    const select = screen
      .getByRole('combobox', { name: '编辑已配置连接' })
      .closest('.ant-select') as HTMLElement;
    const clear = select.querySelector('.ant-select-clear');
    expect(clear).not.toBeNull();
    await userEvent.click(clear as HTMLElement);
    await waitFor(() => {
      const current = screen
        .getByRole('combobox', { name: '编辑已配置连接' })
        .closest('.ant-select');
      expect(current).toHaveTextContent('编辑已配置连接');
    });
  });

  it('resets the wizard through the new connection button (L1258)', async () => {
    render(<EnterpriseIdentityWizard {...makeProps()} />);
    await userEvent.click(screen.getByRole('button', { name: '下一步' }));
    fireEvent.change(screen.getByRole('textbox', { name: '连接名称' }), {
      target: { value: 'Temporary connection' },
    });
    expect(screen.getByRole('textbox', { name: '连接名称' })).toHaveValue(
      'Temporary connection',
    );
    await userEvent.click(screen.getByRole('button', { name: '新建连接' }));
    await userEvent.click(screen.getByRole('button', { name: '下一步' }));
    expect(screen.getByRole('textbox', { name: '连接名称' })).toHaveValue('');
  });

  it('dismisses the error alert through its close button (L1313)', async () => {
    render(
      <EnterpriseIdentityWizard
        {...makeProps()}
        request={{ sequence: 1, action: 'directory', id: 404 }}
      />,
    );
    const text = await screen.findByText(
      '该连接已不可用，请重新选择已配置连接。',
    );
    const alert = text.closest('.ant-alert') as HTMLElement;
    const close = alert.querySelector('.ant-alert-close-icon') as HTMLElement;
    expect(close).not.toBeNull();
    await userEvent.click(close);
    await waitFor(() =>
      expect(
        screen.queryByText('该连接已不可用，请重新选择已配置连接。'),
      ).not.toBeInTheDocument(),
    );
  });

  it('opens the material file picker from the prepare and handoff steps (L1336, L1689)', async () => {
    const inputClick = vi
      .spyOn(HTMLInputElement.prototype, 'click')
      .mockImplementation(() => {});
    render(<EnterpriseIdentityWizard {...makeProps()} />);
    await choose('接入来源', '通用 OIDC');
    const beforePrepare = inputClick.mock.calls.length;
    await userEvent.click(
      screen.getByRole('button', { name: '导入公开配置文件' }),
    );
    expect(inputClick.mock.calls.length).toBe(beforePrepare + 1);
    await userEvent.click(screen.getByRole('button', { name: '下一步' }));
    await userEvent.click(screen.getByRole('button', { name: '下一步' }));
    const beforeHandoff = inputClick.mock.calls.length;
    await userEvent.click(
      screen.getByRole('button', { name: '导入公开配置文件' }),
    );
    expect(inputClick.mock.calls.length).toBe(beforeHandoff + 1);
  });

  it('revokes the saved client secret and completes SAML handoff actions (L1629, L1689, L1786, L1792, L1809)', async () => {
    const verification = stubVerification();
    const metadata = vi
      .spyOn(directory, 'getFederationSpMetadata')
      .mockResolvedValue({
        entityId: 'https://sso.example/sp',
        acsUrl: 'https://sso.example/acs',
        metadataXml: '<EntityDescriptor />',
      });
    const update = vi
      .spyOn(federation, 'updateFederationConnection')
      .mockResolvedValue({
        ...samlConnection,
        clientSecretConfigured: false,
        clientSecretMasked: null,
        version: 2,
      });
    const anchorClick = vi
      .spyOn(HTMLAnchorElement.prototype, 'click')
      .mockImplementation(() => {});
    render(
      <EnterpriseIdentityWizard
        {...makeProps()}
        connections={[samlConnection]}
        request={{ sequence: 1, action: 'login', id: 11 }}
      />,
    );
    await userEvent.click(
      await screen.findByRole('button', { name: '撤销已配置密钥' }),
    );
    await confirmPopconfirm(
      '撤销将停用此登录连接并关闭其默认跳转，确认继续？',
    );
    await waitFor(() =>
      expect(update).toHaveBeenCalledWith(11, {
        clearClientSecret: true,
        expectedVersion: 1,
      }),
    );
    await waitFor(() =>
      expect(
        screen.queryByRole('button', { name: '撤销已配置密钥' }),
      ).not.toBeInTheDocument(),
    );
    expect(await screen.findByText('https://sso.example/sp')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: '下一步' }));
    const inputClick = vi
      .spyOn(HTMLInputElement.prototype, 'click')
      .mockImplementation(() => {});
    await userEvent.click(
      screen.getByRole('button', { name: '导入公开配置文件' }),
    );
    expect(inputClick).toHaveBeenCalled();
    const checkbox = screen.getByRole('checkbox', {
      name: '已核对部署的 SP Entity ID 与公开回调地址',
    });
    await userEvent.click(checkbox);
    expect(checkbox).toBeChecked();
    const downloadSp = screen.getByRole('button', { name: '下载 SP 元数据 XML' });
    await waitFor(() => expect(downloadSp).toBeEnabled());
    await userEvent.click(downloadSp);
    await userEvent.click(
      screen.getByRole('button', { name: '下载平台回填清单' }),
    );
    expect(URL.createObjectURL).toHaveBeenCalledTimes(2);
    expect(anchorClick).toHaveBeenCalledTimes(2);
    expect(metadata).toHaveBeenCalledWith(11);
    expect(verification).toHaveBeenCalledWith(11);
  });

  it('revokes the saved directory pull credential through the configure confirmation (L1579)', async () => {
    const sources = [makeDirectorySource()];
    vi.spyOn(directory, 'getDirectoryConfiguration').mockResolvedValue(
      makeConfiguration({ credentialConfigured: true }),
    );
    vi.spyOn(directory, 'getDirectoryMappingTargets').mockResolvedValue([
      'externalId',
    ]);
    const save = vi
      .spyOn(directory, 'saveDirectoryConfiguration')
      .mockResolvedValue(
        makeConfiguration({ credentialConfigured: false, version: 3 }),
      );
    const onSaved = vi.fn().mockResolvedValue(undefined);
    render(
      <EnterpriseIdentityWizard
        {...makeProps()}
        directories={sources}
        request={{ sequence: 1, action: 'directory', id: 9 }}
        onSaved={onSaved}
      />,
    );
    await userEvent.click(
      await screen.findByRole('button', { name: '撤销目录读取凭据' }),
    );
    await confirmPopconfirm('确认撤销此来源的读取凭据并暂停同步？');
    await waitFor(() =>
      expect(save).toHaveBeenCalledWith(9, {
        expectedVersion: 2,
        config: {},
        mappings: [],
        clearCredential: true,
      }),
    );
    await waitFor(() => expect(onSaved).toHaveBeenCalled());
  });

  it('issues, closes and revokes SCIM credentials from the handoff step (L1822, L1837, L2221, L2222)', async () => {
    const sources = [makeDirectorySource({ sourceType: 'SCIM', name: 'SCIM source' })];
    vi.spyOn(directory, 'getDirectoryConfiguration').mockResolvedValue(
      makeConfiguration(),
    );
    vi.spyOn(directory, 'getDirectoryMappingTargets').mockResolvedValue([
      'externalId',
    ]);
    const issue = vi.spyOn(directory, 'issueScimCredential').mockResolvedValue({
      token: 'scim-token-1',
      baseUrl: 'https://platform.example/scim/9',
      credentialHint: '****',
    });
    const revoke = vi
      .spyOn(directory, 'revokeScimCredential')
      .mockResolvedValue(undefined);
    const onSaved = vi.fn().mockResolvedValue(undefined);
    render(
      <EnterpriseIdentityWizard
        {...makeProps()}
        directories={sources}
        request={{ sequence: 1, action: 'directory', id: 9 }}
        onSaved={onSaved}
      />,
    );
    await screen.findByRole('textbox', { name: '企业 / 目录范围标识' });
    await userEvent.click(screen.getByRole('button', { name: '下一步' }));
    const issueButton = await screen.findByRole('button', {
      name: '生成 / 轮换 SCIM 令牌',
    });
    await userEvent.click(issueButton);
    await waitFor(() => expect(issue).toHaveBeenCalledWith(9));
    let dialog = await screen.findByRole('dialog');
    expect(dialog).toHaveTextContent('scim-token-1');
    expect(dialog).toHaveTextContent('https://platform.example/scim/9');
    await userEvent.click(
      within(dialog).getByRole('button', { name: '已完成安全交接' }),
    );
    await waitFor(() =>
      expect(screen.queryByRole('dialog')).not.toBeInTheDocument(),
    );
    await userEvent.click(issueButton);
    dialog = await screen.findByRole('dialog');
    const closeButton = dialog.querySelector('.ant-modal-close') as HTMLElement;
    expect(closeButton).not.toBeNull();
    await userEvent.click(closeButton);
    await waitFor(() =>
      expect(screen.queryByRole('dialog')).not.toBeInTheDocument(),
    );
    await userEvent.click(
      screen.getByRole('button', { name: '撤销 SCIM 令牌' }),
    );
    await confirmPopconfirm(
      '确认撤销此来源的 SCIM 令牌？上游推送将立即停止可用。',
    );
    await waitFor(() => expect(revoke).toHaveBeenCalledWith(9));
    await waitFor(() => expect(onSaved).toHaveBeenCalled());
  });

  it('refreshes directory configuration after saving event credentials inside the wizard (L1853)', async () => {
    const sources = [makeDirectorySource()];
    const initial = makeConfiguration({
      eventCredentialConfigured: false,
      eventCallbackUrl: 'https://platform.example/api/directory/events/9',
    });
    const updated = makeConfiguration({
      version: 3,
      eventCredentialConfigured: true,
      eventCallbackUrl: 'https://platform.example/api/directory/events/9',
    });
    const getConfig = vi
      .spyOn(directory, 'getDirectoryConfiguration')
      .mockResolvedValueOnce(initial)
      .mockResolvedValueOnce(updated);
    vi.spyOn(directory, 'getDirectoryMappingTargets').mockResolvedValue([
      'externalId',
    ]);
    const saveEvents = vi
      .spyOn(directory, 'saveDirectoryEventCredentials')
      .mockResolvedValue({ configured: true, version: 3 });
    const onSaved = vi.fn().mockResolvedValue(undefined);
    render(
      <EnterpriseIdentityWizard
        {...makeProps()}
        directories={sources}
        request={{ sequence: 1, action: 'directory', id: 9 }}
        onSaved={onSaved}
      />,
    );
    await screen.findByRole('textbox', { name: '企业 / 目录范围标识' });
    await userEvent.click(screen.getByRole('button', { name: '下一步' }));
    const header = await screen.findByText('目录事件回调');
    await userEvent.click(header);
    const panel = header.closest('.ant-collapse') as HTMLElement;
    await userEvent.type(
      within(panel).getByLabelText('事件验证令牌'),
      'event-token',
    );
    await userEvent.type(
      within(panel).getByLabelText('事件加密密钥'),
      'event-key',
    );
    await userEvent.click(
      within(panel).getByRole('button', { name: '保存配置' }),
    );
    await waitFor(() =>
      expect(saveEvents).toHaveBeenCalledWith(9, {
        expectedVersion: 2,
        token: 'event-token',
        encryptKey: 'event-key',
      }),
    );
    await waitFor(() => expect(getConfig).toHaveBeenCalledTimes(2));
    await waitFor(() => expect(onSaved).toHaveBeenCalled());
  });

  async function openMappingStep(mappings: directory.DirectoryConfiguration['mappings']) {
    const sources = [makeDirectorySource()];
    vi.spyOn(directory, 'getDirectoryConfiguration').mockResolvedValue(makeConfiguration({ mappings }));
    vi.spyOn(directory, 'getDirectoryMappingTargets').mockResolvedValue([
      'externalId',
      'nickname',
      'email',
    ]);
    const anchorClick = vi
      .spyOn(HTMLAnchorElement.prototype, 'click')
      .mockImplementation(() => {});
    const { container } = render(
      <EnterpriseIdentityWizard
        {...makeProps()}
        directories={sources}
        request={{ sequence: 1, action: 'directory', id: 9 }}
      />,
    );
    await screen.findByRole('textbox', { name: '企业 / 目录范围标识' });
    await userEvent.click(screen.getByRole('button', { name: '下一步' }));
    await userEvent.click(screen.getByRole('button', { name: '下一步' }));
    const section = (await screen.findByRole('combobox', { name: '系统目标字段' })).closest('section');
    expect(section).toBeVisible();
    return { container, anchorClick, mapping: within(section as HTMLElement) };
  }

  it('edits the mapping target, transform, empty policy and default value', async () => {
    const { mapping } = await openMappingStep([
      { target: 'externalId', sourcePath: 'userid', transform: 'NONE', emptyPolicy: 'KEEP' },
    ]);
    expect(
      (await mapping.findByRole('combobox', { name: '系统目标字段' })).closest(
        '.ant-select',
      ),
    ).toHaveTextContent('用户ID');

    await choose('系统目标字段', '昵称');
    await waitFor(() =>
      expect(
        mapping.getByRole('combobox', { name: '系统目标字段' }).closest('.ant-select'),
      ).toHaveTextContent('昵称'),
    );

    await choose('转换', '转大写');
    await waitFor(() =>
      expect(
        mapping.getByRole('combobox', { name: '转换' }).closest('.ant-select'),
      ).toHaveTextContent('转大写'),
    );

    await choose('空值策略', '使用默认值');
    const defaultValue = await mapping.findByRole('textbox', { name: '默认值' });
    const user = userEvent.setup();
    await user.click(defaultValue);
    await user.paste('fallback');
    expect(defaultValue).toHaveValue('fallback');
  });

  it('adds and exports mapping rows, imports replacement rules, then removes the imported rule', async () => {
    const { container, anchorClick, mapping } = await openMappingStep([
      { target: 'nickname', sourcePath: 'userid', transform: 'UPPERCASE', emptyPolicy: 'DEFAULT', defaultValue: 'fallback' },
    ]);
    expect(mapping.getByRole('textbox', { name: '默认值' })).toHaveValue('fallback');
    await userEvent.click(mapping.getByRole('button', { name: '添加规则' }));
    await waitFor(() =>
      expect(
        mapping.getAllByRole('combobox', { name: '系统目标字段' }),
      ).toHaveLength(2),
    );

    await userEvent.click(mapping.getByRole('button', { name: '导出规则' }));
    expect(URL.createObjectURL).toHaveBeenCalledTimes(1);
    expect(anchorClick).toHaveBeenCalledTimes(1);

    const inputClick = vi
      .spyOn(HTMLInputElement.prototype, 'click')
      .mockImplementation(() => {});
    await userEvent.click(mapping.getByRole('button', { name: '导入规则' }));
    expect(inputClick).toHaveBeenCalled();
    const importContent = JSON.stringify({
      sourceType: 'DINGTALK',
      mappings: [
        {
          target: 'email',
          sourcePath: 'mail',
          transform: 'TRIM',
          emptyPolicy: 'KEEP',
        },
      ],
    });
    const file = new File([importContent], 'rules.json', {
      type: 'application/json',
    });
    Object.defineProperty(file, 'text', {
      value: vi.fn().mockResolvedValue(importContent),
    });
    const fileInput = container.querySelector(
      'input[type="file"][accept=".json"]',
    ) as HTMLInputElement;
    fireEvent.change(fileInput, { target: { files: [file] } });
    await waitFor(() =>
      expect(
        mapping.getAllByRole('combobox', { name: '系统目标字段' }),
      ).toHaveLength(1),
    );
    await waitFor(() =>
      expect(
        mapping.getByRole('combobox', { name: '系统目标字段' }).closest('.ant-select'),
      ).toHaveTextContent('邮箱'),
    );

    await userEvent.click(mapping.getByRole('button', { name: /删\s*除/ }));
    await waitFor(() =>
      expect(
        mapping.queryByRole('combobox', { name: '系统目标字段' }),
      ).not.toBeInTheDocument(),
    );
  });

  it('rolls back to an older directory configuration version from the mapping step (L1961)', async () => {
    const sources = [
      makeDirectorySource({ sourceType: 'SCIM', name: 'SCIM source' }),
    ];
    vi.spyOn(directory, 'getDirectoryConfiguration').mockResolvedValue(
      makeConfiguration({ version: 3, checkedVersion: 2 }),
    );
    vi.spyOn(directory, 'getDirectoryMappingTargets').mockResolvedValue([
      'externalId',
    ]);
    const rollback = vi
      .spyOn(directory, 'rollbackDirectoryConfiguration')
      .mockResolvedValue(makeConfiguration({ version: 4 }));
    render(
      <EnterpriseIdentityWizard
        {...makeProps()}
        directories={sources}
        request={{ sequence: 1, action: 'directory', id: 9 }}
      />,
    );
    await screen.findByRole('textbox', { name: '企业 / 目录范围标识' });
    await userEvent.click(screen.getByRole('button', { name: '下一步' }));
    await userEvent.click(screen.getByRole('button', { name: '下一步' }));
    const rollbackInput = await screen.findByRole('spinbutton', {
      name: '恢复的历史版本号',
    });
    await userEvent.type(rollbackInput, '2');
    const rollbackButton = screen.getByRole('button', { name: '恢复此版本' });
    await waitFor(() => expect(rollbackButton).toBeEnabled());
    await userEvent.click(rollbackButton);
    await confirmPopconfirm('确认恢复此来源的历史配置？已撤销凭据不会恢复。');
    await waitFor(() => expect(rollback).toHaveBeenCalledWith(9, 2, 3));
  });

  it('probes and enables a directory source from the verify step (L2122, L2147)', async () => {
    const source = makeDirectorySource({
      sourceType: 'SCIM',
      name: 'SCIM source',
    });
    vi.spyOn(directory, 'getDirectoryConfiguration').mockResolvedValue(
      makeConfiguration({ version: 2, checkedVersion: 1 }),
    );
    vi.spyOn(directory, 'getDirectoryMappingTargets').mockResolvedValue([
      'externalId',
    ]);
    const probe = vi
      .spyOn(directory, 'checkDirectorySource')
      .mockResolvedValue({
        version: 2,
        status: 'SUCCEEDED',
        objects: 3,
        users: 2,
        organizations: 1,
      });
    const schema = vi
      .spyOn(directory, 'getDirectorySourceSchema')
      .mockResolvedValue({
        sourceId: 9,
        version: 2,
        checkedAt: '2026-12-09T00:00:00Z',
        schema: {
          sourceType: 'SCIM',
          fields: [
            {
              sourcePath: 'externalId',
              type: 'STRING',
              readable: true,
              evidence: 'AUTHORIZED_RESPONSE',
            },
          ],
          extensionPolicy: 'DECLARED',
        },
      });
    const updateSource = vi
      .spyOn(federation, 'updateDirectorySource')
      .mockResolvedValue({ ...source, enabled: 1 });
    const onSaved = vi.fn().mockResolvedValue(undefined);
    render(
      <EnterpriseIdentityWizard
        {...makeProps()}
        directories={[source]}
        request={{ sequence: 1, action: 'directory', id: 9 }}
        onSaved={onSaved}
      />,
    );
    await screen.findByRole('textbox', { name: '企业 / 目录范围标识' });
    await userEvent.click(screen.getByRole('button', { name: '下一步' }));
    await userEvent.click(screen.getByRole('button', { name: '下一步' }));
    await userEvent.click(screen.getByRole('button', { name: '下一步' }));
    await userEvent.click(
      await screen.findByRole('button', { name: '检测连接和读取权限' }),
    );
    await waitFor(() => expect(probe).toHaveBeenCalledWith(9));
    await waitFor(() => expect(schema).toHaveBeenCalledWith(9));
    expect(
      await screen.findByText('检查结果：SUCCEEDED；用户 2；组织 1'),
    ).toBeInTheDocument();
    const enable = screen.getByRole('button', { name: '启用同步来源' });
    await waitFor(() => expect(enable).toBeEnabled());
    await userEvent.click(enable);
    await waitFor(() =>
      expect(updateSource).toHaveBeenCalledWith(9, { enabled: 1 }),
    );
    await waitFor(() => expect(onSaved).toHaveBeenCalled());
  });

  it('submits, validates and cancels directory credential verification (L2179, L2183, L2190)', async () => {
    stubVerification();
    const testCredentials = vi
      .spyOn(directory, 'testFederationCredentials')
      .mockResolvedValue({
        authenticationVersion: 1,
        testedVersion: 1,
        verified: true,
      });
    render(
      <EnterpriseIdentityWizard
        {...makeProps()}
        connections={[ldapConnection]}
        request={{ sequence: 1, action: 'login', id: 21 }}
      />,
    );
    await screen.findByRole('textbox', { name: '目录 LDAPS 地址' });
    await userEvent.click(screen.getByRole('button', { name: '下一步' }));
    await userEvent.click(screen.getByRole('button', { name: '下一步' }));
    await userEvent.click(
      screen.getByRole('button', { name: '执行真实企业认证测试' }),
    );
    let dialog = await screen.findByRole('dialog');
    const submit = () =>
      userEvent.click(
        within(dialog).getByRole('button', { name: '执行真实企业认证测试' }),
      );
    await submit();
    await waitFor(() =>
      expect(
        within(dialog).getByLabelText('企业目录用户名'),
      ).toHaveAttribute('aria-invalid', 'true'),
    );
    expect(testCredentials).not.toHaveBeenCalled();
    await userEvent.type(
      within(dialog).getByLabelText('企业目录用户名'),
      'alice',
    );
    await userEvent.type(
      within(dialog).getByLabelText('企业目录密码'),
      'secret-password',
    );
    await submit();
    await waitFor(() =>
      expect(testCredentials).toHaveBeenCalledWith(21, {
        username: 'alice',
        password: 'secret-password',
      }),
    );
    await waitFor(() =>
      expect(screen.queryByRole('dialog')).not.toBeInTheDocument(),
    );
    expect(
      await screen.findByText('此版本已通过服务端记录的真实企业认证'),
    ).toBeInTheDocument();

    await userEvent.click(
      screen.getByRole('button', { name: '执行真实企业认证测试' }),
    );
    dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByLabelText('企业目录用户名')).toHaveValue('');
    const closeButton = dialog.querySelector('.ant-modal-close') as HTMLElement;
    expect(closeButton).not.toBeNull();
    await userEvent.click(closeButton);
    await waitFor(() =>
      expect(screen.queryByRole('dialog')).not.toBeInTheDocument(),
    );
  });
});
