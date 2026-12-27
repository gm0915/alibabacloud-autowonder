import { apiClient } from '@/shared/api/client';
import type { DirectorySource } from './ssoApi';
import type { DirectoryMapping } from './enterpriseIdentity';
export interface DirectoryConfiguration {
  sourceId: number;
  version: number;
  config: Record<string, unknown>;
  mappings: DirectoryMapping[];
  credentialConfigured: boolean;
  eventCredentialConfigured?: boolean;
  eventCallbackUrl?: string;
  loginSubjectMappingConfigured?: boolean;
  loginSubjectMappingRequired?: boolean;
  schedule?: {
    last_attempt_at?: string;
    next_attempt_at?: string;
    consecutive_failures?: number;
    last_status?: string;
  };
  checkedVersion: number | null;
}
export interface DirectoryCheck {
  version: number;
  status: string;
  objects: number;
  users: number;
  organizations: number;
}
export interface DirectoryRun {
  id: number;
  sourceId: number;
  status: string;
  mode: string;
  statsJson: string | null;
  errorCategory?: string;
  gmtCreated?: string;
}
const root = '/api/platform/directory/sources';
export async function createDirectorySource(params: {
  name: string;
  sourceType: string;
  tenantScope: string;
  connectionId?: number;
}) {
  return (await apiClient.post<DirectorySource>(root, params)).data;
}
export async function getDirectoryConfiguration(id: number) {
  return (
    await apiClient.get<DirectoryConfiguration>(`${root}/${id}/configuration`)
  ).data;
}
export async function saveDirectoryConfiguration(
  id: number,
  params: {
    expectedVersion: number;
    config: Record<string, unknown>;
    mappings: DirectoryMapping[];
    credential?: string;
    clearCredential?: boolean;
  },
) {
  return (
    await apiClient.put<DirectoryConfiguration>(
      `${root}/${id}/configuration`,
      params,
    )
  ).data;
}
export async function getDirectoryMappingTargets(id: number) {
  return (
    await apiClient.get<{ items: string[] }>(`${root}/${id}/mapping-targets`)
  ).data.items;
}
export async function checkDirectorySource(id: number) {
  return (await apiClient.post<DirectoryCheck>(`${root}/${id}/checks`)).data;
}
export async function startDirectoryRun(id: number, preview: boolean) {
  return (await apiClient.post<DirectoryRun>(`${root}/${id}/runs`, { preview }))
    .data;
}
export async function listDirectoryRuns(id: number) {
  return (await apiClient.get<{ items: DirectoryRun[] }>(`${root}/${id}/runs`))
    .data.items;
}
export async function issueScimCredential(id: number) {
  return (
    await apiClient.post<{
      token: string;
      baseUrl: string;
      credentialHint: string;
    }>(`${root}/${id}/credentials`)
  ).data;
}
export async function revokeScimCredential(id: number) {
  await apiClient.delete(`${root}/${id}/credentials`);
}

export async function reserveFederationConnection(params: {
  idpId: number;
  protocol: string;
  name: string;
}) {
  return (
    await apiClient.post<import('./ssoApi').FederationConnection>(
      '/api/platform/federation/connections/reservations',
      params,
    )
  ).data;
}
export async function getFederationSpMetadata(providerId: number) {
  return (
    await apiClient.get<{
      entityId: string;
      acsUrl: string;
      metadataXml: string;
    }>('/api/platform/federation/sp-metadata', { params: { providerId } })
  ).data;
}

export async function rollbackDirectoryConfiguration(
  id: number,
  version: number,
  expectedVersion: number,
) {
  return (
    await apiClient.post<DirectoryConfiguration>(
      `${root}/${id}/configuration/rollback`,
      { version, expectedVersion },
    )
  ).data;
}
export interface DirectorySourceSchema {
  sourceId: number;
  version: number;
  checkedAt: string;
  schema: {
    sourceType: string;
    fields: {
      sourcePath: string;
      type: string;
      multiValued?: boolean;
      readable?: boolean;
      evidence: string;
    }[];
    extensionPolicy: unknown;
    incrementalCapabilities?: { modes: string[]; deletionDetection: string };
  };
}
export async function getDirectorySourceSchema(id: number) {
  return (await apiClient.get<DirectorySourceSchema>(`${root}/${id}/schema`))
    .data;
}
export async function saveDirectoryEventCredentials(
  id: number,
  params: {
    expectedVersion: number;
    token?: string;
    encryptKey?: string;
    clear?: boolean;
  },
) {
  return (
    await apiClient.put<{ configured: boolean; version: number }>(
      `${root}/${id}/events/credentials`,
      params,
    )
  ).data;
}
export interface FederationVerification {
  authenticationVersion: number;
  testedVersion: number | null;
  verified: boolean;
}
export async function getFederationVerification(id: number) {
  return (
    await apiClient.get<FederationVerification>(
      `/api/platform/federation/connections/${id}/verification`,
    )
  ).data;
}
export async function startFederationTest(id: number) {
  return (
    await apiClient.post<{ redirectUrl: string }>(
      `/api/platform/federation/connections/${id}/test-login`,
    )
  ).data;
}
export async function testFederationCredentials(
  id: number,
  params: { username: string; password: string },
) {
  return (
    await apiClient.post<FederationVerification>(
      `/api/platform/federation/connections/${id}/test-credentials`,
      params,
    )
  ).data;
}
export interface SamlSigningCertificate {
  role: 'primary' | 'secondary';
  sha256Fingerprint: string;
  notBefore: string;
  notAfter: string;
}
export interface SamlPublicMaterial {
  issuer: string;
  samlSsoUrl: string;
  samlCert: string;
  protocolConfig: Record<string, string>;
  signingCertificates: SamlSigningCertificate[];
}
export async function inspectSamlPublicMetadata(metadataXml: string) {
  return (
    await apiClient.post<SamlPublicMaterial>(
      '/api/platform/federation/saml/metadata/import',
      { metadataXml },
    )
  ).data;
}
