import { apiClient } from '@/shared/api/client';

/**
 * 平台登录与注册策略：与公开登录配置同名同义，但这里走管理面端点。
 * 保存在同一行平台配置里，因此四个字段总是一起读写。
 */
export interface LoginPolicyConfig {
  version?: number;
  registrationEnabled: boolean;
  allowPasswordLogin: boolean;
  autoRedirectEnabled: boolean;
  defaultProviderId: number | null;
}

/** 保存时四个字段一并提交；未选择默认连接时用 clearDefaultProvider 显式清空。 */
export interface UpdateLoginPolicyParams {
  expectedVersion?: number;
  registrationEnabled: boolean;
  allowPasswordLogin: boolean;
  autoRedirectEnabled: boolean;
  defaultProviderId?: number;
  clearDefaultProvider?: boolean;
}

export const LOGIN_POLICY_QUERY_KEY = ['auth', 'login-policy'] as const;

const LOGIN_POLICY_PATH = '/api/platform/federation/auth-config';

export async function fetchLoginPolicyConfig(): Promise<LoginPolicyConfig> {
  const resp = await apiClient.get<LoginPolicyConfig>(LOGIN_POLICY_PATH);
  return resp.data;
}

export async function updateLoginPolicyConfig(params: UpdateLoginPolicyParams): Promise<LoginPolicyConfig> {
  const resp = await apiClient.put<LoginPolicyConfig>(LOGIN_POLICY_PATH, params);
  return resp.data;
}