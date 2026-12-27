import { apiClient } from '@/shared/api/client';
import { i18n } from '@/shared/i18n';
import type { CreateExecutorRequest } from '@/features/executor/api';
export type QcaRegion = 'international' | 'china' | 'custom';
export interface QcaEndpointConfig { providerRegion: QcaRegion; providerEndpoint?: string; }
export interface QcaModelCatalog { models: { id: string; name: string }[]; }
export interface QcaEnvironmentCatalog { environments: { id: string; name: string }[]; }
export interface QcaBindingOptions extends QcaEndpointConfig { providerEnvironmentId?: string; providerTunnelId?: string; }
export async function fetchQcaEnvironments(id: string, providerPat: string, endpoint: QcaEndpointConfig, signal?: AbortSignal): Promise<QcaEnvironmentCatalog> {
  try {
    return (await apiClient.post<QcaEnvironmentCatalog>(`/api/runtime-instances/${id}/qca-environments`, {
      providerPat, providerRegion: endpoint.providerRegion,
      ...(endpoint.providerRegion === 'custom' ? { providerEndpoint: endpoint.providerEndpoint } : {}),
    }, { signal })).data;
  } catch {
    throw new Error(i18n.t('runtime:execution.cloudEnvironmentCatalogError'));
  }
}
export async function fetchQcaModels(id: string, providerPat: string, endpoint: QcaEndpointConfig, signal?: AbortSignal): Promise<QcaModelCatalog> {
  try {
    return (await apiClient.post<QcaModelCatalog>(`/api/runtime-instances/${id}/qca-models`, {
      providerPat, providerRegion: endpoint.providerRegion,
      ...(endpoint.providerRegion === 'custom' ? { providerEndpoint: endpoint.providerEndpoint } : {}),
    }, { signal })).data;
  } catch {
    // Never retain credential-bearing diagnostics, including aborted-request errors.
    throw new Error(i18n.t('runtime:execution.cloudModelCatalogError'));
  }
}
/** Called from locale-subscribed components; display fields are non-secret and never require PAT access. */
export function qcaProviderLabel(region?: string | null, host?: string | null): string {
  if (region === 'china') return i18n.t('runtime:providers.qcaChina');
  if (region === 'custom') return host ? i18n.t('runtime:providers.qcaCustomHost', { host }) : i18n.t('runtime:providers.qcaCustom');
  return i18n.t('runtime:providers.qcaInternational'); // pre-region bindings were international-only
}
/** Matches the backend's custom-host rules; the backend remains the authoritative SSRF guard. */
export function isValidQcaEndpoint(value: unknown): value is string {
  if (typeof value !== 'string' || !value || value.length > 2048 || /[^\x21-\x7e]|[\\%@?#]/.test(value)) return false;
  try {
    const url = new URL(value);
    if (url.protocol !== 'https:' || !url.hostname || url.username || url.password || url.search || url.hash || url.port === '0') return false;
    const authority = value.match(/^https:\/\/([^/]+)(.*)$/i);
    if (!authority || authority[1].endsWith(':')) return false;
    const path = authority[2].replace(/\/+$/, '');
    if (path && (!/^\/[A-Za-z0-9._~/-]*$/.test(path) || path.includes('//') || path.split('/').some(part => part === '.' || part === '..'))) return false;
    if ((url.origin + path + (path.endsWith('/api/v1/cloud') ? '' : '/api/v1/cloud')).length > 2048) return false;
    const host = url.hostname.toLowerCase().replace(/\.$/, '');
    if (host === 'localhost' || host.endsWith('.localhost') || host === 'metadata' || host === 'metadata.google.internal') return false;
    if (/^\d+\.\d+\.\d+\.\d+$/.test(host)) {
      const [a, b, c, d] = host.split('.').map(Number);
      return a !== 0 && a !== 127 && a < 224 && !(a === 169 && b === 254) && !(a === 100 && b === 100 && c === 100 && d === 200);
    }
    if (host.startsWith('[')) {
      const ip = host.slice(1, -1);
      if (ip === '::' || ip === '::1' || /^fe[89ab]/.test(ip) || /^ff/.test(ip) || ip.startsWith('fd00:ec2:')) return false;
      // IPv4-compatible and mapped forms must not bypass IPv4 restrictions.
      const mapped = ip.match(/^::(?:ffff:)?([0-9a-f]{1,4}):([0-9a-f]{1,4})$/);
      if (mapped) {
        const upper = parseInt(mapped[1], 16), lower = parseInt(mapped[2], 16);
        return isValidQcaEndpoint(`https://${upper >> 8}.${upper & 255}.${lower >> 8}.${lower & 255}`);
      }
    }
    return true;
  } catch { return false; }
}
export interface Qualification { enabled: boolean; reason: string; }
export interface OnboardingProducer { available: boolean; producerVersion: string; executable: string; supportedOs: string[]; requestSchema: string; credentialMode: string; trustMode: string; }
export interface InstallationContract { onboarding?: OnboardingProducer; bootstrap?: RuntimeBootstrapCapability; newManagedInstall: Qualification; legacyMigration: Qualification; neutralProviderPath: Qualification; }
export interface RuntimeSummary { runtimeInstanceId: string; installationId: string; displayName: string; lifecycleState: string; admissionState: string; managerOnline: boolean; desiredRelease: string | null; observedRelease: string | null; desiredRevision: string; observedRevision: string; lastSeen: string | null; reasonCode?: string | null; reasonStage?: string | null; os?: RuntimeOs; hostname?: string; bindingCount?: number; registrationExchanged?: boolean | null; previewOnly?: boolean; }
/** agentName/model/maxConcurrentDispatches are reported by the binding read model (null when not configured). */
export interface RuntimeBinding { providerRegion?: QcaRegion | null; providerEndpointHost?: string | null; agentName?: string | null; model?: string | null; maxConcurrentDispatches?: number | null; maxConcurrentDispatchesCeiling?: number | null; executorId: string; agentId: string; name: string; providerId: string; desiredState: string; configVersion: string; observedConfigVersion: string | null; online: boolean; workerVersion?: string | null; }
export interface RuntimeOperation { requestId: string; operationType: string; phase: string; targetRelease: string | null; updatedAt: string | null; }
export interface RuntimeDetail { activeOperation?: RuntimeOperation | null; instance: RuntimeSummary; bindings: RuntimeBinding[]; nextBindingCursor: string | null; operations: RuntimeOperation[]; nextOperationCursor: string | null; qualification: InstallationContract; previewOnly?: boolean; }
export async function listRuntimes(afterId = '0'): Promise<RuntimeSummary[]> { return (await apiClient.get<RuntimeSummary[]>('/api/runtime-instances', { params: { afterId } })).data; }
export async function deleteRuntime(id: string): Promise<void> { await apiClient.delete(`/api/runtime-instances/${id}`); }
export async function getRuntime(id: string, afterBinding = '0', afterOperation = '0'): Promise<RuntimeDetail> { return (await apiClient.get<RuntimeDetail>(`/api/runtime-instances/${id}`, { params: { afterBinding, afterOperation } })).data; }
export async function getInstallationContract(): Promise<InstallationContract> { return (await apiClient.get<InstallationContract>('/api/runtime-instances/installation-contract')).data; }
export async function registerRuntime(installationId: string, displayName: string): Promise<{ runtimeInstanceId: string }> { return (await apiClient.post<{ runtimeInstanceId: string }>('/api/runtime-instances', { installationId, displayName })).data; }
export async function requestRuntimeOperation(id: string, body: { requestId: string; operationType: 'UPGRADE' | 'STOP' }): Promise<RuntimeOperation> { return (await apiClient.post<RuntimeOperation>(`/api/runtime-instances/${id}/operations`, body)).data; }
export interface RuntimeClientMaintenancePlan {
  runtimeInstanceId: string; installationId: string; endpoint: string; os: string; installationDirectory?: string | null;
  currentVersion: string | null; recommendedVersion: string | null;
  targetVersion: string | null; targetDigest: string | null;
  action: 'UPGRADE' | 'RECONNECT'; reason: string | null; managerOnline: boolean;
  managerEpoch: string; lifecycleState: string;
  activeOperation: (RuntimeOperation & { targetDigest: string | null }) | null; command: string | null;
}
export async function getRuntimeClientMaintenance(id: string): Promise<RuntimeClientMaintenancePlan> {
  return (await apiClient.get<RuntimeClientMaintenancePlan>(`/api/runtime-instances/${id}/client-maintenance`)).data;
}
export async function upgradeRuntimeClient(id: string, body: { requestId: string; targetRelease: string; targetDigest: string }): Promise<RuntimeOperation> {
  return (await apiClient.post<RuntimeOperation>(`/api/runtime-instances/${id}/operations`, { ...body, operationType: 'UPGRADE' })).data;
}
export async function createRuntimeBinding(id: string, requestId: string, agentId: number, executor: CreateExecutorRequest, providerPat?: string, options?: QcaBindingOptions): Promise<{ executorId: string }> {
  const { providerRegion, providerEndpoint, providerEnvironmentId, providerTunnelId } = options ?? {};
  try {
    return (await apiClient.post<{ executorId: string }>(`/api/runtime-instances/${id}/bindings`, {
      requestId, agentId, executor, ...(providerPat !== undefined ? { providerPat } : {}),
      ...(providerRegion !== undefined ? { providerRegion } : {}),
      ...(providerEndpoint !== undefined ? { providerEndpoint } : {}),
      ...(providerEnvironmentId ? { providerEnvironmentId } : {}),
      ...(providerTunnelId ? { providerTunnelId } : {}),
    })).data;
  } catch (error) {
    // Credential-bearing diagnostics must not reach UI errors or mutation caches.
    if (providerPat !== undefined) throw new Error(i18n.t('runtime:execution.cloudCreateError'));
    throw error;
  }
}

export interface OnboardingInstall { user: string; stateRoot: string; publicKey: string; keyId: string; nodePath: string; qoderPath: string; qoderProvider: 'qoder' | 'qodercn'; helperRoot: string; caPath: string; }
export interface OnboardingInput { displayName: string; privateDirectory: string; install: OnboardingInstall; }
export interface OnboardingRequest extends OnboardingInput { requestId: string; endpoint: string; }
export interface OnboardingBundle { registration: { runtimeInstanceId: string; installationId: string; registrationCredential: string }; credentialFilename: string; requestFilename: string; request: Record<string, unknown>; commandArguments: string[]; qualification: InstallationContract; previewOnly?: boolean; }
export async function createRuntimeOnboarding(body: OnboardingRequest): Promise<OnboardingBundle> { return (await apiClient.post<OnboardingBundle>('/api/runtime-instances/onboarding', body)).data; }

export type RuntimeOs = 'macos' | 'linux' | 'windows';
export interface RuntimeBootstrapCapability { available: boolean; supportedOs: RuntimeOs[]; previewOnly?: boolean; }
export interface RuntimeBootstrapCommand { runtimeInstanceId: string; displayName: string; os: RuntimeOs; command: string | null; executable: boolean; previewOnly?: boolean; expiresAt?: string; recommendedVersion?: string | null; installationDirectory?: string | null; }
export async function createRuntimeBootstrap(body: { requestId: string; displayName: string; os: RuntimeOs }): Promise<RuntimeBootstrapCommand> {
  return (await apiClient.post<RuntimeBootstrapCommand>('/api/runtime-instances/bootstrap', body)).data;
}
export async function getRuntimeBootstrapCommand(id: string, body: { requestId: string; os: RuntimeOs }): Promise<RuntimeBootstrapCommand> {
  return (await apiClient.post<RuntimeBootstrapCommand>(`/api/runtime-instances/${id}/bootstrap-command`, body)).data;
}
export async function getRuntimeReinstallationCommand(id: string, body: { requestId: string; os: RuntimeOs; useOriginalDirectory?: boolean }): Promise<RuntimeBootstrapCommand> {
  return (await apiClient.post<RuntimeBootstrapCommand>(`/api/runtime-instances/${id}/reinstallation-command`, body)).data;
}
export function runtimeReady(instance: RuntimeSummary): boolean { return instance.managerOnline && instance.lifecycleState === 'READY' && instance.admissionState === 'OPEN'; }
export function runtimeAwaitingConnection(instance: RuntimeSummary): boolean { return !instance.managerOnline && instance.registrationExchanged !== true && ['REGISTERED', 'WAITING_CONNECTION'].includes(instance.lifecycleState); }

export function runtimeInstallationIncomplete(instance: RuntimeSummary): boolean { return instance.registrationExchanged === true && !instance.managerOnline && ['REGISTERED', 'WAITING_CONNECTION'].includes(instance.lifecycleState); }
