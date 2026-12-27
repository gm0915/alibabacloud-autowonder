import { useState, type ReactNode } from 'react';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { i18n } from '@/shared/i18n';
import * as brandingApi from './brandingApi';
import * as ssoApi from './ssoApi';
import { EnterpriseIdentityPage } from './EnterpriseIdentityPage';
import type { IdentityWizardRequest } from './EnterpriseIdentityWizard';

interface WizardProps {
  request?: IdentityWizardRequest;
  standalone?: boolean;
  initialIdpId?: number;
  verificationReturnId?: number;
  idps: ssoApi.FederationIdp[];
  connections: ssoApi.FederationConnection[];
  directories: ssoApi.DirectorySource[];
  branding?: brandingApi.PlatformBranding | null;
  headerExtra?: ReactNode;
  onIdpWriteAttempt?: () => void;
  onSaved: () => Promise<void>;
}
const { wizard } = vi.hoisted(() => ({ wizard: vi.fn() }));
vi.mock('./EnterpriseIdentityWizard', () => ({
  EnterpriseIdentityWizard: (props: WizardProps) => {
    wizard(props);
    const [saveResult, setSaveResult] = useState('');
    return <section aria-label="identity wizard">
      {props.headerExtra}
      <button onClick={props.onIdpWriteAttempt}>mark identity source write</button>
      <button onClick={() => {
        void props.onSaved().then(() => setSaveResult('readback succeeded')).catch((error: Error) => setSaveResult(error.message));
      }}>read back saved configuration</button>
      <output>{saveResult}</output>
    </section>;
  },
}));
vi.mock('@/shared/ui/PlatformShell', () => ({ PlatformShell: ({ children }: { children: ReactNode }) => <main>{children}</main> }));
vi.mock('@/app/WorkspacePageHeader', () => ({ WorkspacePageHeader: () => null }));

const adminBranding = { ...brandingApi.DEFAULT_BRANDING, canManage: true };
const idps = [{ id: 1, name: 'IdP', description: null, enabled: 1 }] as ssoApi.FederationIdp[];
const connections = [{ id: 11, name: 'Employee SSO', protocol: 'SAML2', enabled: 1 }] as ssoApi.FederationConnection[];
const directories = [{ id: 202, name: 'Directory', sourceType: 'SCIM', connectionId: null, tenantScope: 'corp', enabled: 1 }] as ssoApi.DirectorySource[];

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((finish) => { resolve = finish; });
  return { promise, resolve };
}
function LocationProbe() {
  const location = useLocation();
  return <output data-testid="page-location">{location.pathname}{location.search}</output>;
}
function mount(search = '') {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const rendered = render(<QueryClientProvider client={queryClient}>
    <MemoryRouter initialEntries={[`/workspaces/branding/identity-config${search}`]}>
      <LocationProbe />
      <EnterpriseIdentityPage />
    </MemoryRouter>
  </QueryClientProvider>);
  return { ...rendered, queryClient };
}
function latestProps(): WizardProps {
  return wizard.mock.calls[wizard.mock.calls.length - 1][0];
}

beforeEach(() => {
  vi.restoreAllMocks();
  wizard.mockClear();
  vi.spyOn(brandingApi, 'getAdminBranding').mockResolvedValue(adminBranding);
  vi.spyOn(ssoApi, 'fetchFederationIdps').mockResolvedValue(idps);
  vi.spyOn(ssoApi, 'fetchFederationConnections').mockResolvedValue(connections);
  vi.spyOn(ssoApi, 'fetchDirectorySources').mockResolvedValue(directories);
});

describe('EnterpriseIdentityPage', () => {
  it('waits for administrator authorization before reading management lists', async () => {
    const authorization = deferred<brandingApi.PlatformBranding>();
    vi.mocked(brandingApi.getAdminBranding).mockReturnValue(authorization.promise);
    mount();
    expect(ssoApi.fetchFederationIdps).not.toHaveBeenCalled();
    expect(ssoApi.fetchFederationConnections).not.toHaveBeenCalled();
    expect(ssoApi.fetchDirectorySources).not.toHaveBeenCalled();
    expect(wizard).not.toHaveBeenCalled();
    authorization.resolve(adminBranding);
    expect(await screen.findByRole('region', { name: 'identity wizard' })).toBeInTheDocument();
    expect(latestProps()).toMatchObject({ idps, connections, directories, branding: adminBranding, standalone: true });
  });

  it('does not consume an edit request before every management list has loaded', async () => {
    const pendingIdps = deferred<ssoApi.FederationIdp[]>();
    const pendingConnections = deferred<ssoApi.FederationConnection[]>();
    const pendingDirectories = deferred<ssoApi.DirectorySource[]>();
    vi.mocked(ssoApi.fetchFederationIdps).mockReturnValue(pendingIdps.promise);
    vi.mocked(ssoApi.fetchFederationConnections).mockReturnValue(pendingConnections.promise);
    vi.mocked(ssoApi.fetchDirectorySources).mockReturnValue(pendingDirectories.promise);
    mount('?kind=login&id=11');
    await waitFor(() => expect(ssoApi.fetchDirectorySources).toHaveBeenCalledOnce());
    expect(ssoApi.fetchFederationIdps).toHaveBeenCalledOnce();
    expect(ssoApi.fetchFederationConnections).toHaveBeenCalledOnce();
    expect(wizard).not.toHaveBeenCalled();
    pendingConnections.resolve(connections);
    pendingIdps.resolve(idps);
    await waitFor(() => expect(wizard).not.toHaveBeenCalled());
    pendingDirectories.resolve(directories);
    await screen.findByRole('region', { name: 'identity wizard' });
    expect(wizard.mock.calls[0][0].request).toMatchObject({ action: 'login', id: 11 });
  });

  it('blocks non-administrators without reading management lists', async () => {
    vi.mocked(brandingApi.getAdminBranding).mockResolvedValue({ ...adminBranding, canManage: false });
    mount();
    expect(await screen.findByText(i18n.t('shared:error.forbidden'))).toBeInTheDocument();
    expect(wizard).not.toHaveBeenCalled();
    expect(ssoApi.fetchFederationIdps).not.toHaveBeenCalled();
    expect(ssoApi.fetchFederationConnections).not.toHaveBeenCalled();
    expect(ssoApi.fetchDirectorySources).not.toHaveBeenCalled();
  });

  it('waits for management data before passing a disabled identity source to the wizard', async () => {
    const pendingConnections = deferred<ssoApi.FederationConnection[]>();
    vi.mocked(ssoApi.fetchFederationIdps).mockResolvedValue([
      { id: 123, name: 'Pending IdP', description: null, enabled: 0 },
    ]);
    vi.mocked(ssoApi.fetchFederationConnections).mockReturnValue(pendingConnections.promise);
    mount('?idpId=123');
    await waitFor(() => expect(ssoApi.fetchDirectorySources).toHaveBeenCalledOnce());
    expect(wizard).not.toHaveBeenCalled();
    pendingConnections.resolve(connections);
    await screen.findByRole('region', { name: 'identity wizard' });
    expect(latestProps().initialIdpId).toBe(123);
    expect(latestProps().request).toBeUndefined();
  });

  it('opens an explicit shared source even when it already has a login connection', async () => {
    vi.mocked(ssoApi.fetchFederationConnections).mockResolvedValue([{ ...connections[0], idpId: 1 }]);
    mount('?idpId=1');
    await screen.findByRole('region', { name: 'identity wizard' });
    expect(latestProps().initialIdpId).toBe(1);
    expect(latestProps().request).toBeUndefined();
  });

  it('retries an authorization lookup failure before starting management reads', async () => {
    vi.mocked(brandingApi.getAdminBranding).mockRejectedValueOnce(new Error('branding unavailable'));
    mount();
    const retry = await screen.findByRole('button', { name: /重\s*试/ });
    expect(wizard).not.toHaveBeenCalled();
    expect(ssoApi.fetchFederationConnections).not.toHaveBeenCalled();
    await userEvent.click(retry);
    await screen.findByRole('region', { name: 'identity wizard' });
    expect(brandingApi.getAdminBranding).toHaveBeenCalledTimes(2);
  });

  it.each(['fetchFederationIdps', 'fetchFederationConnections', 'fetchDirectorySources'] as const)('keeps the wizard unmounted after %s fails and allows retry', async (method) => {
    vi.mocked(ssoApi[method]).mockRejectedValueOnce(new Error('management list unavailable'));
    mount('?kind=login&id=11');
    const retry = await screen.findByRole('button', { name: /重\s*试/ });
    expect(wizard).not.toHaveBeenCalled();
    await userEvent.click(retry);
    await screen.findByRole('region', { name: 'identity wizard' });
    expect(latestProps().request).toMatchObject({ action: 'login', id: 11 });
  });

  it.each([
    ['?kind=login&id=11', 'login', 11],
    ['?kind=directory&id=202', 'directory', 202],
  ] as const)('loads a refreshable edit deep link %s', async (search, action, id) => {
    mount(search);
    await screen.findByRole('region', { name: 'identity wizard' });
    expect(latestProps().request).toMatchObject({ action, id });
    expect(latestProps().request?.sequence).toEqual(expect.any(Number));
  });

  it.each([
    '?kind=unknown&id=11', '?kind=login', '?id=11', '?kind=login&id=0',
    '?kind=directory&id=-1', '?kind=login&id=11x', '?kind=login&id=999', '?kind=directory&id=999',
    '?verified=999', '?verified=invalid',
    '?idpId=', '?idpId=-1', '?idpId=1.5', '?idpId=1e0', '?idpId=%201',
    '?idpId=9007199254740992', '?idpId=999', '?idpId=1&idpId=1', '?idpId=1&kind=login&id=11',
  ])('shows 404 rather than a new wizard for invalid edit target %s', async (search) => {
    mount(search);
    expect(await screen.findByText(i18n.t('shared:error.notFound'))).toBeInTheDocument();
    expect(wizard).not.toHaveBeenCalled();
  });

  it('passes a verification return to the wizard without treating it as a new request', async () => {
    mount('?verified=11');
    await screen.findByRole('region', { name: 'identity wizard' });
    expect(latestProps().verificationReturnId).toBe(11);
    expect(latestProps().request).toBeUndefined();
  });

  it('offers a return link to enterprise SSO in the standalone wizard header', async () => {
    mount();
    await screen.findByRole('region', { name: 'identity wizard' });
    const back = screen.getByRole('link', { name: /返回.*企业.*SSO/ });
    expect(back).toHaveAttribute('href', '/workspaces/branding?tab=enterprise-sso');
    expect(screen.queryByRole('link', { name: '登录配置' })).not.toBeInTheDocument();
  });

  it('marks identity source and connection data stale for the list without disrupting the wizard after a source write attempt', async () => {
    const { queryClient } = mount();
    await screen.findByRole('region', { name: 'identity wizard' });
    await userEvent.click(screen.getByRole('button', { name: 'mark identity source write' }));
    expect(queryClient.getQueryState(ssoApi.FEDERATION_IDPS_QUERY_KEY)?.isInvalidated).toBe(true);
    expect(queryClient.getQueryState(ssoApi.FEDERATION_CONNECTIONS_QUERY_KEY)?.isInvalidated).toBe(true);
    expect(ssoApi.fetchFederationIdps).toHaveBeenCalledOnce();
    expect(screen.getByRole('region', { name: 'identity wizard' })).toBeInTheDocument();
  });

  it('refreshes all management caches after a successful save', async () => {
    const { queryClient } = mount();
    await screen.findByRole('region', { name: 'identity wizard' });
    const updatedConnections = [{ ...connections[0], name: 'Updated SSO' }];
    vi.mocked(ssoApi.fetchFederationConnections).mockResolvedValue(updatedConnections);
    await userEvent.click(screen.getByRole('button', { name: 'read back saved configuration' }));
    await screen.findByText('readback succeeded');
    expect(ssoApi.fetchFederationIdps).toHaveBeenCalledTimes(2);
    expect(ssoApi.fetchFederationConnections).toHaveBeenCalledTimes(2);
    expect(ssoApi.fetchDirectorySources).toHaveBeenCalledTimes(2);
    expect(queryClient.getQueryData(ssoApi.FEDERATION_CONNECTIONS_QUERY_KEY)).toEqual(updatedConnections);
    expect(queryClient.getQueryData(ssoApi.FEDERATION_IDPS_QUERY_KEY)).toEqual(idps);
    expect(queryClient.getQueryData(ssoApi.DIRECTORY_SOURCES_QUERY_KEY)).toEqual(directories);
  });

  it('rejects save completion when a management list cannot be read back', async () => {
    const { queryClient } = mount();
    await screen.findByRole('region', { name: 'identity wizard' });
    vi.mocked(ssoApi.fetchFederationConnections).mockRejectedValue(new Error('readback unavailable'));
    await userEvent.click(screen.getByRole('button', { name: 'read back saved configuration' }));
    expect(await screen.findByText('readback unavailable')).toBeInTheDocument();
    expect(screen.queryByText('readback succeeded')).not.toBeInTheDocument();
    expect(queryClient.getQueryData(ssoApi.FEDERATION_CONNECTIONS_QUERY_KEY)).toEqual(connections);
  });
});
