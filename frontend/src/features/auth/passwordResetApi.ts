import { apiClient } from '@/shared/api/client';
import type { AdministratorContact } from '@/shared/types/administrator';
import type { SendCodeResult } from './emailVerificationApi';

export const PASSWORD_RESET_CONTACTS_QUERY_KEY = ['password-reset-administrator-contacts'] as const;

export interface PasswordResetAccountLookup {
  found: boolean;
  username?: string | null;
  canReset: boolean;
}

interface AdministratorContactsResponse {
  administratorContacts?: AdministratorContact[] | null;
}

export async function fetchPasswordResetAdministratorContacts(): Promise<AdministratorContact[]> {
  const resp = await apiClient.get<AdministratorContactsResponse>(
    '/api/auth/password-reset/administrator-contacts');
  return resp.data?.administratorContacts ?? [];
}

export async function lookupPasswordResetAccount(email: string): Promise<PasswordResetAccountLookup> {
  const resp = await apiClient.post<PasswordResetAccountLookup>(
    '/api/auth/password-reset/account-lookup', { email });
  return resp.data;
}

export async function sendPasswordResetCode(email: string): Promise<SendCodeResult> {
  const resp = await apiClient.post<SendCodeResult>('/api/auth/password-reset/codes', { email });
  return resp.data;
}

export async function verifyPasswordResetCode(
  params: { email: string; challengeId: string; code: string },
): Promise<{ resetProof: string }> {
  const resp = await apiClient.post<{ resetProof: string }>('/api/auth/password-reset/verify', params);
  return resp.data;
}

export async function confirmPasswordReset(
  params: { email: string; resetProof: string; newPassword: string },
): Promise<{ username: string }> {
  const resp = await apiClient.post<{ username: string }>('/api/auth/password-reset/confirm', params);
  return resp.data;
}