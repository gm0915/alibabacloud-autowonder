import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { message } from 'antd';
import { Link, MemoryRouter, Route, Routes } from 'react-router-dom';
import { apiClient } from '@/shared/api/client';
import { i18n } from '@/shared/i18n';
import { useAuthStore } from '@/shared/auth/store';
import { ApiError } from '@/shared/types/common';
import { EnterpriseIdentityWizard } from './EnterpriseIdentityWizard';
import * as federation from './ssoApi';
import * as directory from './enterpriseDirectoryApi';
import * as ssoLogin from '@/features/auth/ssoApi';
vi.mock('./DirectoryRoleRulesEditor', () => ({
  DirectoryRoleRulesEditor: () => null,
}));
const props = {
  idps: [{ id: 1, name: 'Enterprise', description: null, enabled: 1 }],
  connections: [],
  directories: [],
  onSaved: vi.fn().mockResolvedValue(undefined),
};
const newIdp = { id: 42, name: 'Internal login', description: null, enabled: 1 };
const loginConnection: federation.FederationConnection = {
  id: 7,
  version: 1,
  idpId: 42,
  idpName: 'Internal login',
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

async function enterLoginConfiguration(name?: string) {
  await userEvent.click(screen.getByRole('radio', { name: '登录' }).closest('label')!);
  await userEvent.click(screen.getByRole('button', { name: '下一步' }));
  if (name) fireEvent.change(screen.getByRole('textbox', { name: '连接名称' }), { target: { value: name } });
  fireEvent.change(screen.getByRole('textbox', { name: '颁发方 / 企业标识' }), { target: { value: 'corp-1' } });
  fireEvent.change(screen.getByRole('textbox', { name: '应用 ID / Client ID' }), { target: { value: 'app-1' } });
}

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
afterEach(() => {
  document.head.querySelector('[data-file-hiding-regression]')?.remove();
});
function overrideFileInputDisplay() {
  const style = document.createElement('style');
  style.dataset.fileHidingRegression = 'true';
  style.textContent = 'input[type="file"] { display:block; }';
  document.head.appendChild(style);
}
describe('EnterpriseIdentityWizard', () => {
  beforeEach(async () => {
    vi.restoreAllMocks();
    useAuthStore.getState().clear();
    await i18n.changeLanguage('zh-CN');
  });
  it('shows supported purpose states and retains all three choices for SCIM', async () => {
    render(<EnterpriseIdentityWizard {...props} />);
    expect(screen.getByRole('radio', { name: '登录与用户同步' })).toBeChecked();
    expect(
      screen.queryByRole('combobox', { name: '编辑已配置连接' }),
    ).not.toBeInTheDocument();
    await choose('接入来源', 'SCIM 2.0 入站预配');
    expect(screen.getByRole('radio', { name: '登录' })).toBeDisabled();
    expect(screen.getByRole('radio', { name: '用户同步' })).toBeChecked();
    expect(
      screen.getByRole('radio', { name: '登录与用户同步' }),
    ).toBeDisabled();
  });

  it.each([{ idps: [] }, { idps: props.idps }])('creates a dedicated identity source for a standalone login with existing sources %j', async ({ idps }) => {
    const createIdp = vi.spyOn(federation, 'createFederationIdp').mockResolvedValue(newIdp);
    const createLogin = vi.spyOn(federation, 'createFederationConnection').mockResolvedValue(loginConnection);
    const success = vi.spyOn(message, 'success');
    stubVerification();
    render(<EnterpriseIdentityWizard {...props} standalone idps={idps} />);
    await enterLoginConfiguration('  Internal login  ');
    await userEvent.click(screen.getByRole('button', { name: '保存配置' }));
    await waitFor(() => expect(success).toHaveBeenCalledWith('配置已保存并回读'));
    expect(createIdp).toHaveBeenCalledOnce();
    expect(createIdp).toHaveBeenCalledWith({ name: 'Internal login' });
    expect(createLogin).toHaveBeenCalledOnce();
    expect(createLogin).toHaveBeenCalledWith(expect.objectContaining({
      idpId: 42, name: 'Internal login', protocol: 'DINGTALK', enabled: 0,
    }));
    expect(createIdp.mock.invocationCallOrder[0]).toBeLessThan(createLogin.mock.invocationCallOrder[0]);
    expect(screen.queryByRole('combobox', { name: '身份提供方' })).not.toBeInTheDocument();
  });

  it('validates login fields before creating an identity source', async () => {
    const createIdp = vi.spyOn(federation, 'createFederationIdp').mockResolvedValue(newIdp);
    const createLogin = vi.spyOn(federation, 'createFederationConnection').mockResolvedValue(loginConnection);
    render(<EnterpriseIdentityWizard {...props} standalone idps={[]} />);
    await enterLoginConfiguration();
    await userEvent.click(screen.getByRole('button', { name: '保存配置' }));
    expect(await screen.findByRole('textbox', { name: '连接名称' })).toHaveAttribute('aria-invalid', 'true');
    expect(createIdp).not.toHaveBeenCalled();
    expect(createLogin).not.toHaveBeenCalled();
  });

  it('reuses the created source and preserves login input on connection and readback retries', async () => {
    const createIdp = vi.spyOn(federation, 'createFederationIdp').mockResolvedValue(newIdp);
    const createLogin = vi.spyOn(federation, 'createFederationConnection')
      .mockRejectedValueOnce(new Error('connection rejected'))
      .mockResolvedValueOnce(loginConnection);
    const updateLogin = vi.spyOn(federation, 'updateFederationConnection').mockResolvedValue({ ...loginConnection, version: 2 });
    const success = vi.spyOn(message, 'success');
    const onSaved = vi.fn()
      .mockRejectedValueOnce(new Error('readback unavailable'))
      .mockResolvedValueOnce(undefined);
    stubVerification();
    render(<EnterpriseIdentityWizard {...props} standalone idps={[]} onSaved={onSaved} />);
    await enterLoginConfiguration('Internal login');
    const save = screen.getByRole('button', { name: '保存配置' });
    await userEvent.click(save);
    expect(await screen.findByText('connection rejected')).toBeInTheDocument();
    expect(onSaved).not.toHaveBeenCalled();
    expect(screen.getByRole('textbox', { name: '连接名称' })).toHaveValue('Internal login');
    expect(screen.getByRole('textbox', { name: '颁发方 / 企业标识' })).toHaveValue('corp-1');
    await userEvent.click(save);
    expect(await screen.findByText('readback unavailable')).toBeInTheDocument();
    expect(screen.getByRole('textbox', { name: '应用 ID / Client ID' })).toHaveValue('app-1');
    expect(success).not.toHaveBeenCalled();
    await userEvent.click(save);
    await waitFor(() => expect(success).toHaveBeenCalledWith('配置已保存并回读'));
    expect(createIdp).toHaveBeenCalledOnce();
    expect(createLogin).toHaveBeenCalledTimes(2);
    expect(createLogin.mock.calls.map(([values]) => values.idpId)).toEqual([42, 42]);
    expect(updateLogin).toHaveBeenCalledWith(7, expect.objectContaining({ expectedVersion: 1, issuer: 'corp-1' }));
  });

  it('shows identity source creation failure and retries without losing the connection inputs', async () => {
    const createIdp = vi.spyOn(federation, 'createFederationIdp')
      .mockRejectedValueOnce(new ApiError('10001', 'identity source rejected', null))
      .mockResolvedValueOnce(newIdp);
    const createLogin = vi.spyOn(federation, 'createFederationConnection').mockResolvedValue(loginConnection);
    const success = vi.spyOn(message, 'success');
    stubVerification();
    render(<EnterpriseIdentityWizard {...props} standalone idps={[]} />);
    await enterLoginConfiguration('Internal login');
    const save = screen.getByRole('button', { name: '保存配置' });
    await userEvent.click(save);
    expect(await screen.findByText('identity source rejected')).toBeInTheDocument();
    expect(createLogin).not.toHaveBeenCalled();
    expect(screen.getByRole('textbox', { name: '连接名称' })).toHaveValue('Internal login');
    await userEvent.click(save);
    await waitFor(() => expect(success).toHaveBeenCalledWith('配置已保存并回读'));
    expect(createIdp).toHaveBeenCalledTimes(2);
    expect(createLogin).toHaveBeenCalledOnce();
    expect(createLogin).toHaveBeenCalledWith(expect.objectContaining({ idpId: 42 }));
  });

  it('keeps the dedicated source when changing protocol after a connection write failure', async () => {
    const createIdp = vi.spyOn(federation, 'createFederationIdp').mockResolvedValue(newIdp);
    const createLogin = vi.spyOn(federation, 'createFederationConnection')
      .mockRejectedValueOnce(new Error('connection rejected'))
      .mockResolvedValueOnce({ ...loginConnection, protocol: 'FEISHU' });
    const success = vi.spyOn(message, 'success');
    stubVerification();
    render(<EnterpriseIdentityWizard {...props} standalone idps={[]} />);
    await enterLoginConfiguration('Internal login');
    await userEvent.click(screen.getByRole('button', { name: '保存配置' }));
    expect(await screen.findByText('connection rejected')).toBeInTheDocument();
    await choose('接入来源', '飞书');
    await enterLoginConfiguration('Internal login');
    await userEvent.click(screen.getByRole('button', { name: '保存配置' }));
    await waitFor(() => expect(success).toHaveBeenCalledWith('配置已保存并回读'));
    expect(createIdp).toHaveBeenCalledOnce();
    expect(createLogin.mock.calls.map(([values]) => [values.idpId, values.protocol])).toEqual([
      [42, 'DINGTALK'], [42, 'FEISHU'],
    ]);
  });

  it('keeps the dedicated source when changing protocol after a connection readback failure', async () => {
    const createIdp = vi.spyOn(federation, 'createFederationIdp').mockResolvedValue(newIdp);
    const createLogin = vi.spyOn(federation, 'createFederationConnection')
      .mockResolvedValueOnce(loginConnection)
      .mockResolvedValueOnce({ ...loginConnection, id: 8, name: 'Alternate login', protocol: 'FEISHU' });
    const onSaved = vi.fn().mockRejectedValueOnce(new Error('readback unavailable')).mockResolvedValueOnce(undefined);
    const success = vi.spyOn(message, 'success');
    stubVerification();
    render(<EnterpriseIdentityWizard {...props} standalone idps={[]} onSaved={onSaved} />);
    await enterLoginConfiguration('Internal login');
    await userEvent.click(screen.getByRole('button', { name: '保存配置' }));
    expect(await screen.findByText('readback unavailable')).toBeInTheDocument();
    await choose('接入来源', '飞书');
    await enterLoginConfiguration('Alternate login');
    await userEvent.click(screen.getByRole('button', { name: '保存配置' }));
    await waitFor(() => expect(success).toHaveBeenCalledWith('配置已保存并回读'));
    expect(createIdp).toHaveBeenCalledOnce();
    expect(createLogin.mock.calls.map(([values]) => [values.idpId, values.protocol])).toEqual([
      [42, 'DINGTALK'], [42, 'FEISHU'],
    ]);
  });

  it.each([
    { label: 'a timeout', error: new ApiError('10000', 'timeout', null) },
    { label: 'an API error without a business code', error: new ApiError('', 'unexpected response', null) },
    { label: 'an error decoding the response', error: new TypeError('invalid response body') },
  ])('directs the administrator to check the list after $label', async ({ error }) => {
    const createIdp = vi.spyOn(federation, 'createFederationIdp')
      .mockRejectedValueOnce(error)
      .mockResolvedValueOnce(newIdp);
    const createLogin = vi.spyOn(federation, 'createFederationConnection').mockResolvedValue(loginConnection);
    render(<EnterpriseIdentityWizard {...props} standalone idps={[]} />);
    await enterLoginConfiguration('Internal login');
    const save = screen.getByRole('button', { name: '保存配置' });
    await userEvent.click(save);
    expect(await screen.findByText(/无法确认身份源是否已创建/)).toBeInTheDocument();
    expect(screen.getByRole('textbox', { name: '连接名称' })).toHaveValue('Internal login');
    await userEvent.click(save);
    expect(await screen.findByText(/无法确认身份源是否已创建/)).toBeInTheDocument();
    expect(createIdp).toHaveBeenCalledOnce();
    expect(createLogin).not.toHaveBeenCalled();
  });

  it.each([
    { label: 'null', response: null },
    { label: 'missing data', response: undefined },
    { label: 'missing ID', response: {} },
    { label: 'zero ID', response: { id: 0 } },
    { label: 'negative ID', response: { id: -1 } },
    { label: 'fractional ID', response: { id: 1.5 } },
    { label: 'unsafe ID', response: { id: 9_007_199_254_740_992 } },
    { label: 'string ID', response: { id: '42' } },
  ])('blocks retry and connection creation when an identity source write returns $label', async ({ response }) => {
    const post = vi.spyOn(apiClient, 'post').mockResolvedValue({ data: response });
    const createLogin = vi.spyOn(federation, 'createFederationConnection').mockResolvedValue(loginConnection);
    stubVerification();
    render(<EnterpriseIdentityWizard {...props} standalone idps={[]} />);
    await enterLoginConfiguration('Internal login');
    const save = screen.getByRole('button', { name: '保存配置' });
    await userEvent.click(save);
    expect(await screen.findByText(/无法确认身份源是否已创建/)).toBeInTheDocument();
    await userEvent.click(save);
    expect(await screen.findByText(/无法确认身份源是否已创建/)).toBeInTheDocument();
    expect(post).toHaveBeenCalledOnce();
    expect(post).toHaveBeenCalledWith('/api/platform/federation/idps', { name: 'Internal login' });
    expect(createLogin).not.toHaveBeenCalled();
  });

  it('prefills and reuses a disabled historical identity source after changing protocols', async () => {
    const createIdp = vi.spyOn(federation, 'createFederationIdp').mockResolvedValue(newIdp);
    const updateIdp = vi.spyOn(federation, 'updateFederationIdp');
    const createLogin = vi.spyOn(federation, 'createFederationConnection').mockResolvedValue({ ...loginConnection, protocol: 'FEISHU' });
    const success = vi.spyOn(message, 'success');
    stubVerification();
    render(<EnterpriseIdentityWizard {...props} standalone initialIdpId={42}
      idps={[{ ...newIdp, name: 'Historical source', enabled: 0 }, ...props.idps]} />);
    expect(screen.getByText('配置企业身份接入：Historical source')).toBeInTheDocument();
    await enterLoginConfiguration();
    expect(screen.getByRole('textbox', { name: '连接名称' })).toHaveValue('Historical source');
    await choose('接入来源', '飞书');
    await enterLoginConfiguration();
    expect(screen.getByRole('textbox', { name: '连接名称' })).toHaveValue('Historical source');
    await userEvent.click(screen.getByRole('button', { name: '保存配置' }));
    await waitFor(() => expect(success).toHaveBeenCalledWith('配置已保存并回读'));
    expect(createLogin).toHaveBeenCalledOnce();
    expect(createLogin).toHaveBeenCalledWith(expect.objectContaining({
      idpId: 42, enabled: 0, name: 'Historical source', protocol: 'FEISHU',
    }));
    expect(createIdp).not.toHaveBeenCalled();
    expect(updateIdp).not.toHaveBeenCalled();
  });

  it('keeps the shared source title but leaves a conflicting connection name empty', async () => {
    render(<EnterpriseIdentityWizard {...props} standalone initialIdpId={42}
      idps={[newIdp]} connections={[loginConnection]} />);
    expect(screen.getByText('配置企业身份接入：Internal login')).toBeInTheDocument();
    await enterLoginConfiguration();
    expect(screen.getByRole('textbox', { name: '连接名称' })).toHaveValue('');
  });

  it.each(['login', 'SAML reservation'])('marks a reused source stale when the %s response is lost', async (operation) => {
    const onIdpWriteAttempt = vi.fn();
    const onSaved = vi.fn();
    const lost = new Error('response lost');
    vi.spyOn(federation, 'createFederationConnection').mockRejectedValue(lost);
    vi.spyOn(directory, 'reserveFederationConnection').mockRejectedValue(lost);
    render(<EnterpriseIdentityWizard {...props} standalone initialIdpId={42} idps={[newIdp]}
      onIdpWriteAttempt={onIdpWriteAttempt} onSaved={onSaved} />);
    if (operation === 'login') {
      await enterLoginConfiguration();
      await userEvent.click(screen.getByRole('button', { name: '保存配置' }));
    } else {
      await choose('接入来源', '通用 SAML 2.0');
      await userEvent.click(screen.getByRole('button', { name: '下一步' }));
      await userEvent.click(screen.getByRole('button', { name: '先生成此连接的 ACS' }));
    }
    await screen.findByText('response lost');
    expect(onIdpWriteAttempt).toHaveBeenCalledOnce();
    expect(onSaved).not.toHaveBeenCalled();
  });

  it('opens an explicitly selected source instead of restoring another connection from the legacy wizard', async () => {
    stubVerification();
    render(
      <MemoryRouter initialEntries={['/legacy']}>
        <Routes>
          <Route path="/legacy" element={<EnterpriseIdentityWizard {...props}
            connections={[loginConnection]} request={{ sequence: 1, action: 'login', id: 7 }} />} />
          <Route path="/workspaces/branding/login-config" element={<Link to="/continue">配置指定来源</Link>} />
          <Route path="/continue" element={<EnterpriseIdentityWizard {...props}
            standalone initialIdpId={5}
            idps={[{ id: 5, name: 'Selected source', description: null, enabled: 0 }]} />} />
        </Routes>
      </MemoryRouter>,
    );
    expect(await screen.findByRole('textbox', { name: '连接名称' })).toHaveValue('Internal login');
    await userEvent.click(screen.getByRole('link', { name: '登录配置' }));
    await userEvent.click(await screen.findByRole('link', { name: '配置指定来源' }));
    await screen.findByText('配置企业身份接入：Selected source');
    expect(screen.getByRole('radio', { name: '登录' })).toBeEnabled();
    await enterLoginConfiguration();
    expect(screen.getByRole('textbox', { name: '连接名称' })).toHaveValue('Selected source');
  });

  it('reuses the dedicated source when retrying standalone SAML reservation before receiving IdP material', async () => {
    const createIdp = vi.spyOn(federation, 'createFederationIdp').mockResolvedValue({ ...newIdp, name: 'SAML login' });
    const reserve = vi.spyOn(directory, 'reserveFederationConnection')
      .mockRejectedValueOnce(new Error('reservation rejected'))
      .mockResolvedValueOnce({ ...loginConnection, name: 'SAML login', protocol: 'SAML2' });
    const createLogin = vi.spyOn(federation, 'createFederationConnection').mockResolvedValue(loginConnection);
    const updateLogin = vi.spyOn(federation, 'updateFederationConnection').mockResolvedValue({
      ...loginConnection, name: 'SAML login', protocol: 'SAML2', version: 2,
    });
    const success = vi.spyOn(message, 'success');
    const metadata = vi.spyOn(directory, 'getFederationSpMetadata').mockResolvedValue({
      entityId: 'https://sso.example/sp', acsUrl: 'https://sso.example/acs', metadataXml: '<EntityDescriptor />',
    });
    stubVerification();
    render(<EnterpriseIdentityWizard {...props} standalone idps={[]} />);
    await choose('接入来源', '通用 SAML 2.0');
    await userEvent.click(screen.getByRole('button', { name: '下一步' }));
    fireEvent.change(screen.getByRole('textbox', { name: '连接名称' }), { target: { value: 'SAML login' } });
    const reserveButton = screen.getByRole('button', { name: '先生成此连接的 ACS' });
    await userEvent.click(reserveButton);
    expect(await screen.findByText('reservation rejected')).toBeInTheDocument();
    await userEvent.click(reserveButton);
    await waitFor(() => expect(metadata).toHaveBeenCalledWith(7));
    await screen.findByRole('button', { name: '下载 SP 元数据 XML' });
    await userEvent.click(screen.getByRole('button', { name: '上一步' }));
    fireEvent.change(screen.getByRole('textbox', { name: '颁发方 / 企业标识' }), { target: { value: 'https://sso.example/idp' } });
    fireEvent.change(screen.getByRole('textbox', { name: 'IdP 单点登录地址' }), { target: { value: 'https://sso.example/login' } });
    fireEvent.change(screen.getByRole('textbox', { name: 'IdP 签名公有证书' }), { target: { value: 'YWJj' } });
    await userEvent.click(screen.getByRole('button', { name: '保存配置' }));
    await waitFor(() => expect(success).toHaveBeenCalledWith('配置已保存并回读'));
    expect(createIdp).toHaveBeenCalledOnce();
    expect(createIdp).toHaveBeenCalledWith({ name: 'SAML login' });
    expect(reserve.mock.calls).toEqual([
      [{ idpId: 42, name: 'SAML login', protocol: 'SAML2' }],
      [{ idpId: 42, name: 'SAML login', protocol: 'SAML2' }],
    ]);
    expect(updateLogin).toHaveBeenCalledWith(7, expect.objectContaining({
      expectedVersion: 1, issuer: 'https://sso.example/idp', samlCert: 'YWJj', enabled: 0,
    }));
    expect(updateLogin.mock.calls[0][1]).not.toHaveProperty('idpId');
    expect(createLogin).not.toHaveBeenCalled();
  });

  it('keeps the dedicated source when changing protocol after a SAML reservation readback failure', async () => {
    const createIdp = vi.spyOn(federation, 'createFederationIdp').mockResolvedValue({ ...newIdp, name: 'Reserved login' });
    const reserve = vi.spyOn(directory, 'reserveFederationConnection')
      .mockResolvedValue({ ...loginConnection, name: 'Reserved login', protocol: 'SAML2' });
    const createLogin = vi.spyOn(federation, 'createFederationConnection')
      .mockResolvedValue({ ...loginConnection, id: 8, name: 'Alternate login', protocol: 'FEISHU' });
    vi.spyOn(directory, 'getFederationSpMetadata').mockResolvedValue({
      entityId: 'https://sso.example/sp', acsUrl: 'https://sso.example/acs', metadataXml: '<EntityDescriptor />',
    });
    const onSaved = vi.fn().mockRejectedValueOnce(new Error('readback unavailable')).mockResolvedValueOnce(undefined);
    const success = vi.spyOn(message, 'success');
    stubVerification();
    render(<EnterpriseIdentityWizard {...props} standalone idps={[]} onSaved={onSaved} />);
    await choose('接入来源', '通用 SAML 2.0');
    await userEvent.click(screen.getByRole('button', { name: '下一步' }));
    fireEvent.change(screen.getByRole('textbox', { name: '连接名称' }), { target: { value: 'Reserved login' } });
    await userEvent.click(screen.getByRole('button', { name: '先生成此连接的 ACS' }));
    expect(await screen.findByText('readback unavailable')).toBeInTheDocument();
    await choose('接入来源', '飞书');
    await enterLoginConfiguration('Alternate login');
    await userEvent.click(screen.getByRole('button', { name: '保存配置' }));
    await waitFor(() => expect(success).toHaveBeenCalledWith('配置已保存并回读'));
    expect(createIdp).toHaveBeenCalledOnce();
    expect(reserve).toHaveBeenCalledWith({ idpId: 42, name: 'Reserved login', protocol: 'SAML2' });
    expect(createLogin).toHaveBeenCalledWith(expect.objectContaining({ idpId: 42, protocol: 'FEISHU' }));
  });

  it.each(['edit', 'verified'] as const)('retains the stored login connection when opened through %s', async (entry) => {
    const createIdp = vi.spyOn(federation, 'createFederationIdp').mockResolvedValue(newIdp);
    const createLogin = vi.spyOn(federation, 'createFederationConnection').mockResolvedValue(loginConnection);
    const stored = { ...loginConnection, enabled: 1, protocol: 'WECOM' };
    const updateLogin = vi.spyOn(federation, 'updateFederationConnection')
      .mockResolvedValue({ ...stored, version: 2, name: 'Renamed login' });
    const success = vi.spyOn(message, 'success');
    const verification = stubVerification();
    render(<EnterpriseIdentityWizard {...props} standalone connections={[stored]}
      {...(entry === 'edit'
        ? { request: { sequence: 1, action: 'login', id: 7 } }
        : { verificationReturnId: 7 })} />);
    if (entry === 'verified') {
      await screen.findByRole('button', { name: '回读认证测试结果' });
      await userEvent.click(screen.getByRole('button', { name: '上一步' }));
      await userEvent.click(screen.getByRole('button', { name: '上一步' }));
    } else {
      await screen.findByText('编辑企业身份接入：Internal login');
    }
    expect(verification).toHaveBeenCalledWith(7);
    expect(screen.queryByRole('combobox', { name: '身份提供方' })).not.toBeInTheDocument();
    const name = await screen.findByRole('textbox', { name: '连接名称' });
    fireEvent.change(name, { target: { value: 'Renamed login' } });
    await userEvent.click(screen.getByRole('button', { name: '保存配置' }));
    await waitFor(() => expect(success).toHaveBeenCalledWith('配置已保存并回读'));
    expect(updateLogin).toHaveBeenCalledOnce();
    expect(updateLogin).toHaveBeenCalledWith(7, expect.objectContaining({
      expectedVersion: 1,
      name: 'Renamed login',
      enabled: 1,
      issuer: 'corp-1',
      subjectClaim: 'employeeId',
      protocolConfig: { agentId: 'existing-agent' },
      clientSecret: undefined,
    }));
    expect(updateLogin.mock.calls[0][1]).not.toHaveProperty('idpId');
    expect(updateLogin.mock.calls[0][1]).not.toHaveProperty('protocol');
    expect(updateLogin.mock.calls[0][1]).not.toHaveProperty('clearClientSecret');
    expect(createIdp).not.toHaveBeenCalled();
    expect(createLogin).not.toHaveBeenCalled();
  });

  it('keeps connection input when returning between steps and shows actual save failure', async () => {
    const save = vi
      .spyOn(federation, 'createFederationConnection')
      .mockRejectedValue(new Error('source rejected'));
    render(<EnterpriseIdentityWizard {...props} />);
    await userEvent.click(
      screen.getByRole('radio', { name: '登录' }).closest('label')!,
    );
    await userEvent.click(screen.getByRole('button', { name: '下一步' }));
    await userEvent.type(
      screen.getByRole('textbox', { name: '连接名称' }),
      'Internal login',
    );
    await userEvent.type(
      screen.getByRole('textbox', { name: '颁发方 / 企业标识' }),
      'corp-1',
    );
    await userEvent.type(
      screen.getByRole('textbox', { name: '应用 ID / Client ID' }),
      'app-1',
    );
    await userEvent.click(screen.getByRole('button', { name: '上一步' }));
    await userEvent.click(screen.getByRole('button', { name: '下一步' }));
    expect(screen.getByRole('textbox', { name: '连接名称' })).toHaveValue(
      'Internal login',
    );
    await userEvent.click(screen.getByRole('button', { name: '保存配置' }));
    expect(await screen.findByText('source rejected')).toBeInTheDocument();
    expect(save).toHaveBeenCalledWith(
      expect.objectContaining({
        protocol: 'DINGTALK',
        name: 'Internal login',
        issuer: 'corp-1',
      }),
    );
  });
  it('loads writable mapping targets from the saved source and keeps mapping in the synchronization step', async () => {
    const createIdp = vi.spyOn(federation, 'createFederationIdp').mockResolvedValue(newIdp);
    vi.spyOn(directory, 'createDirectorySource').mockResolvedValue({
      id: 9,
      name: 'Contact source',
      sourceType: 'DINGTALK',
      tenantScope: 'corp-1',
    } as federation.DirectorySource);
    const configuration = {
      sourceId: 9,
      version: 1,
      config: {},
      mappings: [
        {
          target: 'externalId',
          sourcePath: 'userid',
          transform: 'NONE',
          emptyPolicy: 'REJECT',
        },
      ],
      credentialConfigured: false,
      checkedVersion: null,
    };
    vi.spyOn(directory, 'getDirectoryConfiguration').mockResolvedValue(
      configuration,
    );
    vi.spyOn(directory, 'saveDirectoryConfiguration').mockResolvedValue({
      ...configuration,
      version: 2,
    });
    vi.spyOn(directory, 'getDirectoryMappingTargets').mockResolvedValue([
      'externalId',
      'nickname',
    ]);
    vi.spyOn(directory, 'checkDirectorySource').mockResolvedValue({
      version: 2,
      status: 'SUCCEEDED',
      objects: 1,
      users: 1,
      organizations: 0,
    });
    const schema = vi
      .spyOn(directory, 'getDirectorySourceSchema')
      .mockResolvedValue({
        sourceId: 9,
        version: 2,
        checkedAt: '2026-12-09T00:00:00Z',
        schema: {
          sourceType: 'DINGTALK',
          fields: [
            {
              sourcePath: 'userid',
              type: 'STRING',
              readable: true,
              evidence: 'AUTHORIZED_RESPONSE',
            },
            {
              sourcePath: 'customAttributes.employeeNo',
              type: 'STRING',
              multiValued: false,
              readable: true,
              evidence: 'AUTHORIZED_RESPONSE',
            },
            {
              sourcePath: 'access_token',
              type: 'STRING',
              readable: false,
              evidence: 'AUTHORIZED_RESPONSE',
            },
          ],
          extensionPolicy: 'DECLARED',
        },
      });
    overrideFileInputDisplay();
    const { container } = render(<EnterpriseIdentityWizard {...props} standalone idps={[]} />);
    expect(container.querySelector('table')).toBeNull();
    await userEvent.click(
      screen.getByRole('radio', { name: '用户同步' }).closest('label')!,
    );
    await userEvent.click(screen.getByRole('button', { name: '下一步' }));
    await userEvent.type(
      screen.getByRole('textbox', { name: '连接名称' }),
      'Contact source',
    );
    await userEvent.type(
      screen.getByRole('textbox', { name: '企业 / 目录范围标识' }),
      'corp-1',
    );
    await userEvent.type(
      screen.getByRole('spinbutton', { name: '单次停用数量上限' }),
      '5',
    );
    await userEvent.click(
      screen.getByRole('switch', { name: '此来源允许权威停用账号' }),
    );
    await userEvent.click(screen.getByRole('button', { name: '保存配置' }));
    await waitFor(() =>
      expect(directory.saveDirectoryConfiguration).toHaveBeenCalledWith(
        9,
        expect.objectContaining({
          config: expect.objectContaining({
            authoritative: true,
            batchDisableLimit: 5,
          }),
        }),
      ),
    );
    await waitFor(() =>
      expect(directory.getDirectoryMappingTargets).toHaveBeenCalledWith(9),
    );
    expect(createIdp).not.toHaveBeenCalled();
    await userEvent.click(screen.getByRole('button', { name: '下一步' }));
    await userEvent.click(screen.getByRole('button', { name: '下一步' }));
    expect(
      screen.getByRole('columnheader', { name: '系统目标字段' }),
    ).toBeInTheDocument();
    expect(
      screen.getByRole('combobox', { name: '系统目标字段' }),
    ).toBeInTheDocument();
    expect(
      within(screen.getByRole('table')).getAllByRole('columnheader')[0],
    ).toHaveTextContent('系统目标字段');
    expect(
      getComputedStyle(
        container.querySelector(
          'input[type="file"][accept=".json"]',
        ) as HTMLInputElement,
      ).display,
    ).toBe('none');
    await userEvent.click(
      screen.getByRole('button', { name: '检测来源并读取可用字段' }),
    );
    await waitFor(() => expect(schema).toHaveBeenCalledWith(9));
    await userEvent.click(screen.getByRole('combobox', { name: '来源路径' }));
    await userEvent.click(
      await screen.findByText('customAttributes.employeeNo · STRING · 单值', {
        selector: '.ant-select-item-option-content',
      }),
    );
    expect(screen.getByRole('combobox', { name: '来源路径' })).toHaveValue(
      'customAttributes.employeeNo',
    );
    expect(
      screen.queryByText('access_token · STRING · 单值'),
    ).not.toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: '下一步' }));
    expect(screen.getByRole('button', { name: '启用同步来源' })).toBeDisabled();
  });
  it('requires a real server verification result before enabling a newly saved login connection', async () => {
    const connection = {
      id: 7,
      version: 1,
      authenticationVersion: 1,
      testedVersion: null,
      verificationRequired: 1,
      idpId: 1,
      name: 'Internal login',
      protocol: 'DINGTALK',
      enabled: 0,
      issuer: 'corp-1',
      clientId: 'app-1',
      autoProvision: false,
      bindExistingByUsername: false,
      defaultLogin: false,
      clientSecretConfigured: true,
    } as federation.FederationConnection;
    const created = vi
      .spyOn(federation, 'createFederationConnection')
      .mockResolvedValue(connection);
    const updated = vi
      .spyOn(federation, 'updateFederationConnection')
      .mockResolvedValue({
        ...connection,
        enabled: 1,
        version: 2,
        testedVersion: 1,
      });
    const verification = vi
      .spyOn(directory, 'getFederationVerification')
      .mockResolvedValue({
        authenticationVersion: 1,
        testedVersion: null,
        verified: false,
      });
    const start = vi.spyOn(directory, 'startFederationTest').mockResolvedValue({
      redirectUrl: 'https://identity.example/authenticate',
    });
    const navigate = vi
      .spyOn(ssoLogin, 'beginSsoLogin')
      .mockImplementation(() => {});
    render(<EnterpriseIdentityWizard {...props} />);
    await userEvent.click(
      screen.getByRole('radio', { name: '登录' }).closest('label')!,
    );
    await userEvent.click(screen.getByRole('button', { name: '下一步' }));
    await userEvent.type(
      screen.getByRole('textbox', { name: '连接名称' }),
      'Internal login',
    );
    await userEvent.type(
      screen.getByRole('textbox', { name: '颁发方 / 企业标识' }),
      'corp-1',
    );
    await userEvent.type(
      screen.getByRole('textbox', { name: '应用 ID / Client ID' }),
      'app-1',
    );
    await userEvent.click(screen.getByRole('button', { name: '保存配置' }));
    await waitFor(() =>
      expect(created).toHaveBeenCalledWith(
        expect.objectContaining({ enabled: 0 }),
      ),
    );
    await userEvent.click(screen.getByRole('button', { name: '下一步' }));
    await userEvent.click(screen.getByRole('button', { name: '下一步' }));
    expect(
      screen.getByRole('button', { name: '启用已验证连接' }),
    ).toBeDisabled();
    expect(updated).not.toHaveBeenCalled();
    await userEvent.click(
      screen.getByRole('button', { name: '执行真实企业认证测试' }),
    );
    await waitFor(() => expect(start).toHaveBeenCalledWith(7));
    expect(navigate).toHaveBeenCalledWith(
      'https://identity.example/authenticate',
    );
    verification.mockResolvedValue({
      authenticationVersion: 1,
      testedVersion: 1,
      verified: true,
    });
    await userEvent.click(
      screen.getByRole('button', { name: '回读认证测试结果' }),
    );
    await waitFor(() =>
      expect(
        screen.getByRole('button', { name: '启用已验证连接' }),
      ).toBeEnabled(),
    );
    await userEvent.click(
      screen.getByRole('button', { name: '启用已验证连接' }),
    );
    await waitFor(() =>
      expect(updated).toHaveBeenCalledWith(7, {
        enabled: 1,
        expectedVersion: 1,
      }),
    );
    await userEvent.click(screen.getByRole('button', { name: '上一步' }));
    await userEvent.click(screen.getByRole('button', { name: '上一步' }));
    const issuer = screen.getByRole('textbox', { name: '颁发方 / 企业标识' });
    await userEvent.clear(issuer);
    await userEvent.type(issuer, 'unsaved-tenant');
    await userEvent.click(screen.getByRole('button', { name: '下一步' }));
    await userEvent.click(screen.getByRole('button', { name: '下一步' }));
    expect(
      screen.getByRole('button', { name: '启用已验证连接' }),
    ).toBeDisabled();
    expect(
      screen.getByRole('button', { name: '执行真实企业认证测试' }),
    ).toBeDisabled();
    vi.spyOn(federation, 'fetchFederationConnections').mockResolvedValue([
      {
        ...connection,
        version: 3,
        issuer: 'server-tenant',
        enabled: 1,
        testedVersion: 1,
      },
    ]);
    await userEvent.click(
      screen.getByRole('button', { name: '重新读取已保存配置' }),
    );
    await userEvent.click(
      within(await screen.findByRole('tooltip')).getByRole('button', {
        name: '重新读取已保存配置',
      }),
    );
    await waitFor(() =>
      expect(federation.fetchFederationConnections).toHaveBeenCalledOnce(),
    );
    await userEvent.click(screen.getByRole('button', { name: '上一步' }));
    await userEvent.click(screen.getByRole('button', { name: '上一步' }));
    expect(
      screen.getByRole('textbox', { name: '颁发方 / 企业标识' }),
    ).toHaveValue('server-tenant');
  });
  it('edits an SCIM source linked to OIDC as a directory source with an explicit stable-subject mapping', async () => {
    const connection = {
      id: 7,
      idpId: 1,
      name: 'Enterprise OIDC',
      protocol: 'OIDC',
      issuer: 'https://identity.example',
      enabled: 1,
    } as federation.FederationConnection;
    const source = {
      id: 9,
      name: 'SCIM provisioning',
      sourceType: 'SCIM',
      connectionId: 7,
      tenantScope: 'organization',
      enabled: 0,
    } as federation.DirectorySource;
    vi.spyOn(directory, 'getDirectoryConfiguration').mockResolvedValue({
      sourceId: 9,
      version: 2,
      config: {
        loginIssuer: 'https://identity.example',
        loginSubjectPath: 'externalId',
        loginSubjectEncoding: 'NONE',
      },
      mappings: [],
      credentialConfigured: false,
      checkedVersion: null,
    });
    vi.spyOn(directory, 'getDirectoryMappingTargets').mockResolvedValue([
      'externalId',
      'nickname',
    ]);
    render(
      <EnterpriseIdentityWizard
        {...props}
        connections={[connection]}
        directories={[source]}
      />,
    );
    await choose('接入来源', 'SCIM 2.0 入站预配');
    await choose('目录连接', 'SCIM provisioning #9');
    await waitFor(() =>
      expect(directory.getDirectoryConfiguration).toHaveBeenCalledWith(9),
    );
    expect(screen.getByRole('radio', { name: '用户同步' })).toBeChecked();
    expect(screen.getByRole('radio', { name: '登录' })).toBeDisabled();
    await userEvent.click(screen.getByRole('button', { name: '下一步' }));
    expect(
      screen.getByRole('textbox', { name: '关联登录连接的精确 issuer' }),
    ).toHaveValue('https://identity.example');
    expect(
      screen.getByRole('combobox', { name: '关联的企业登录连接（可选）' }),
    ).toBeInTheDocument();
    expect(
      screen.getByRole('combobox', { name: '目录中的稳定登录主体路径' }),
    ).toBeInTheDocument();
  });
  it('displays server-derived public certificate fingerprints and dates without treating inspection as authentication proof', async () => {
    const xml =
      '<EntityDescriptor xmlns="urn:oasis:names:tc:SAML:2.0:metadata" entityID="https://id.example"><IDPSSODescriptor><KeyDescriptor use="signing"><KeyInfo xmlns="http://www.w3.org/2000/09/xmldsig#"><X509Data><X509Certificate>YWJj</X509Certificate></X509Data></KeyInfo></KeyDescriptor><SingleSignOnService Binding="urn:oasis:names:tc:SAML:2.0:bindings:HTTP-Redirect" Location="https://id.example/sso"/></IDPSSODescriptor></EntityDescriptor>';
    const inspect = vi
      .spyOn(directory, 'inspectSamlPublicMetadata')
      .mockResolvedValue({
        issuer: 'https://id.example',
        samlSsoUrl: 'https://id.example/sso',
        samlCert: 'YWJj',
        protocolConfig: {
          samlSloBinding: 'HTTP-Redirect',
          samlSloUrl: 'https://id.example/logout',
        },
        signingCertificates: [
          {
            role: 'primary',
            sha256Fingerprint: 'AA:BB:CC:DD',
            notBefore: '2026-01-01T00:00:00Z',
            notAfter: '2027-01-01T00:00:00Z',
          },
        ],
      });
    const verification = vi.spyOn(directory, 'getFederationVerification');
    overrideFileInputDisplay();
    const { container } = render(<EnterpriseIdentityWizard {...props} />);
    await choose('接入来源', '通用 SAML 2.0');
    const file = new File([xml], 'public-metadata.xml', {
      type: 'application/xml',
    });
    Object.defineProperty(file, 'text', { value: async () => xml });
    expect(
      getComputedStyle(
        container.querySelector(
          'input[type="file"][accept=".xml"]',
        ) as HTMLInputElement,
      ).display,
    ).toBe('none');
    await userEvent.upload(
      container.querySelector(
        'input[type="file"][accept=".xml"]',
      ) as HTMLInputElement,
      file,
    );
    expect(await screen.findByText('AA:BB:CC:DD')).toBeInTheDocument();
    expect(
      screen.getByRole('columnheader', { name: '有效期开始' }),
    ).toBeInTheDocument();
    expect(
      screen.getByRole('columnheader', { name: '有效期结束' }),
    ).toBeInTheDocument();
    expect(inspect).toHaveBeenCalledWith(xml);
    expect(verification).not.toHaveBeenCalled();
    expect(
      screen.queryByText('此版本已通过服务端记录的真实企业认证'),
    ).not.toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: '确认应用材料' }));
    expect(
      screen.getByRole('textbox', { name: 'IdP 单点登录地址' }),
    ).toHaveValue('https://id.example/sso');
    expect(
      screen.getByRole('textbox', { name: 'IdP SAML 登出地址' }),
    ).toHaveValue('https://id.example/logout');
  });

  it('ignores an old directory response after another source is selected', async () => {
    const sources = [
      {
        id: 9,
        name: 'Source A',
        sourceType: 'SCIM',
        connectionId: null,
        tenantScope: 'a',
      },
      {
        id: 10,
        name: 'Source B',
        sourceType: 'SCIM',
        connectionId: null,
        tenantScope: 'b',
      },
    ] as federation.DirectorySource[];
    let finishFirst!: (value: directory.DirectoryConfiguration) => void;
    const first = new Promise<directory.DirectoryConfiguration>((resolve) => {
      finishFirst = resolve;
    });
    vi.spyOn(directory, 'getDirectoryConfiguration').mockImplementation((id) =>
      id === 9
        ? first
        : Promise.resolve({
            sourceId: 10,
            version: 2,
            config: {},
            mappings: [],
            credentialConfigured: false,
            checkedVersion: null,
          }),
    );
    vi.spyOn(directory, 'getDirectoryMappingTargets').mockResolvedValue([
      'externalId',
    ]);
    const rendered = render(
      <EnterpriseIdentityWizard
        {...props}
        directories={sources}
        request={{ sequence: 1, action: 'directory', id: 9 }}
      />,
    );
    await waitFor(() =>
      expect(directory.getDirectoryConfiguration).toHaveBeenCalledWith(9),
    );
    rendered.rerender(
      <EnterpriseIdentityWizard
        {...props}
        directories={sources}
        request={{ sequence: 2, action: 'directory', id: 10 }}
      />,
    );
    await waitFor(() =>
      expect(screen.getByRole('textbox', { name: '连接名称' })).toHaveValue(
        'Source B',
      ),
    );
    finishFirst({
      sourceId: 9,
      version: 1,
      config: {},
      mappings: [],
      credentialConfigured: false,
      checkedVersion: null,
    });
    await waitFor(() =>
      expect(screen.getByRole('textbox', { name: '连接名称' })).toHaveValue(
        'Source B',
      ),
    );
    expect(
      screen.getByRole('textbox', { name: '企业 / 目录范围标识' }),
    ).toHaveValue('b');
  });
  it('blocks invalid dictionary edits, saves valid visible edits, and clears editor state on a source switch', async () => {
    const sources = [
      {
        id: 9,
        name: 'Dictionary A',
        sourceType: 'SCIM',
        connectionId: null,
        tenantScope: 'a',
      },
      {
        id: 10,
        name: 'Dictionary B',
        sourceType: 'SCIM',
        connectionId: null,
        tenantScope: 'b',
      },
    ] as federation.DirectorySource[];
    let stored: directory.DirectoryConfiguration = {
      sourceId: 9,
      version: 1,
      config: {},
      mappings: [
        {
          target: 'nickname',
          sourcePath: 'displayName',
          transform: 'DICTIONARY',
          emptyPolicy: 'KEEP',
          dictionary: { A: 'initial' },
        },
      ],
      credentialConfigured: false,
      checkedVersion: null,
    };
    vi.spyOn(directory, 'getDirectoryConfiguration').mockImplementation(
      async (id) =>
        id === 9
          ? stored
          : {
              ...stored,
              sourceId: 10,
              version: 1,
              mappings: [
                {
                  target: 'nickname',
                  sourcePath: 'displayName',
                  transform: 'DICTIONARY',
                  emptyPolicy: 'KEEP',
                  dictionary: { B: 'source-b' },
                },
              ],
            },
    );
    vi.spyOn(directory, 'getDirectoryMappingTargets').mockResolvedValue([
      'nickname',
    ]);
    const save = vi
      .spyOn(directory, 'saveDirectoryConfiguration')
      .mockImplementation(async (_id, params) => {
        stored = {
          ...stored,
          version: stored.version + 1,
          mappings: params.mappings,
        };
        return stored;
      });
    const rendered = render(
      <EnterpriseIdentityWizard
        {...props}
        directories={sources}
        request={{ sequence: 1, action: 'directory', id: 9 }}
      />,
    );
    await screen.findByRole('textbox', { name: '连接名称' });
    await userEvent.click(screen.getByRole('button', { name: '下一步' }));
    await userEvent.click(screen.getByRole('button', { name: '下一步' }));
    const dictionary = screen.getByRole('textbox', {
      name: '值字典（JSON 对象）',
    });
    fireEvent.change(dictionary, { target: { value: '{invalid' } });
    fireEvent.blur(dictionary);
    expect(screen.getByRole('button', { name: '保存配置' })).toBeDisabled();
    expect(save).not.toHaveBeenCalled();
    fireEvent.change(dictionary, { target: { value: '{"A":"updated"}' } });
    fireEvent.blur(dictionary);
    expect(screen.getByRole('button', { name: '保存配置' })).toBeEnabled();
    await userEvent.click(screen.getByRole('button', { name: '保存配置' }));
    await waitFor(() =>
      expect(save).toHaveBeenCalledWith(
        9,
        expect.objectContaining({
          mappings: [expect.objectContaining({ dictionary: { A: 'updated' } })],
        }),
      ),
    );
    fireEvent.change(dictionary, { target: { value: '{invalid-again' } });
    fireEvent.blur(dictionary);
    rendered.rerender(
      <EnterpriseIdentityWizard
        {...props}
        directories={sources}
        request={{ sequence: 2, action: 'directory', id: 10 }}
      />,
    );
    await waitFor(() =>
      expect(screen.getByRole('textbox', { name: '连接名称' })).toHaveValue(
        'Dictionary B',
      ),
    );
    await userEvent.click(screen.getByRole('button', { name: '下一步' }));
    await userEvent.click(screen.getByRole('button', { name: '下一步' }));
    expect(
      screen.getByRole('textbox', { name: '值字典（JSON 对象）' }),
    ).toHaveValue('{"B":"source-b"}');
    expect(
      screen.queryByText('值字典必须是键和值均为字符串的 JSON 对象。'),
    ).not.toBeInTheDocument();
  });
});
