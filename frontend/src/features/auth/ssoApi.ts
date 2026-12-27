import { apiClient } from '@/shared/api/client';
import type { LoginResponse } from '@/shared/types/common';
import { isAuthEntryPath, sanitizeReturnPath } from '@/shared/auth/returnPath';

/** 登录页可见的一条已启用连接；登录页只按该列表渲染入口，不识别具体厂商。 */
export interface SsoProvider {
  providerId: number;
  name: string;
  protocol: string;
  idpName: string;
}

/** 登录页公开配置：注册开关、密码登录开关、自动跳转开关与平台唯一默认连接；不含端点、证书等管理面信息。 */
export interface SsoLoginConfig {
  registrationEnabled: boolean;
  allowPasswordLogin: boolean;
  autoRedirectEnabled: boolean;
  defaultProviderId: number | null;
}

export interface SsoBindParams {
  ticket: string;
  username: string;
  password: string;
}

export const SSO_PROVIDERS_QUERY_KEY = ['auth', 'sso', 'providers'] as const;
export const SSO_LOGIN_CONFIG_QUERY_KEY = ['auth', 'sso', 'config'] as const;

export async function fetchSsoProviders(): Promise<SsoProvider[]> {
  const resp = await apiClient.get<SsoProvider[]>('/api/auth/sso/providers');
  return resp.data;
}

export async function fetchSsoLoginConfig(): Promise<SsoLoginConfig> {
  const resp = await apiClient.get<SsoLoginConfig>('/api/auth/sso/config');
  return resp.data;
}

/** 发起登录的站内地址；回跳目标只在通过站内路径校验后才带入。 */
export function ssoStartUrl(providerId: number, next?: string | null): string {
  const base = `/api/auth/sso/${providerId}/start`;
  const safe = sanitizeReturnPath(next);
  // 登录、注册与 SSO 完成页不作为回跳目标，与服务端校验保持一致。
  return safe && !isAuthEntryPath(safe) ? `${base}?next=${encodeURIComponent(safe)}` : base;
}

/** 企业微信工作台沿用同一连接，使用服务端授权的免二维码入口。 */
export function ssoProviderStartUrl(provider:SsoProvider,next?:string|null):string {
  const standard=ssoStartUrl(provider.providerId,next);
  return provider.protocol==='WECOM' && /MicroMessenger/i.test(navigator.userAgent) && /wxwork/i.test(navigator.userAgent) ? standard.replace('/start','/start/workbench') : standard;
}

/** 浏览器整页跳转到 IdP；单独成函数便于测试替换，不改变任何鉴权语义。 */
export function beginSsoLogin(url: string): void {
  window.location.assign(url);
}

/** 一次性票据换 AW 会话；票据短时有效且只能消费一次。 */
export async function exchangeSsoTicket(ticket: string): Promise<LoginResponse> {
  const resp = await apiClient.post<LoginResponse>('/api/auth/sso/session', { ticket });
  return resp.data;
}

/** 首次登录绑定：用已有 AW 账号的用户名密码认领已验证的企业身份，成功后直接建立会话。 */
export async function bindSsoIdentity(params: SsoBindParams): Promise<LoginResponse> {
  const resp = await apiClient.post<LoginResponse>('/api/auth/sso/bind', params);
  return resp.data;
}

/** 企业目录凭据不经过本地密码登录接口；保留服务端校验后的完成页。 */
export async function loginWithDirectoryCredentials(providerId: number, params: { username: string; password: string; next?: string | null }): Promise<{ redirectUrl: string }> {
  const safe = sanitizeReturnPath(params.next);
  const resp = await apiClient.post<{ redirectUrl: string }>(`/api/auth/sso/${providerId}/credentials`, { username: params.username, password: params.password, ...(safe && !isAuthEntryPath(safe) ? {next: safe} : {}) });
  const destination = sanitizeReturnPath(resp.data.redirectUrl);
  if (!destination?.startsWith('/sso/complete')) throw new Error('Invalid SSO completion URL');
  return { redirectUrl: destination };
}
export function isDirectoryCredentialProvider(provider: SsoProvider): boolean { return provider.protocol === 'LDAP' || provider.protocol === 'AD'; }

export interface FederatedLogoutResult {redirectUrl:string;remoteLogoutStatus?:'requested'|'local_only'|'unavailable';remoteLogoutMessage?:string}
/** 服务端依据当前会话的认证来源执行联动登出。 */
export async function logoutFederatedSession(): Promise<FederatedLogoutResult> {
  const resp = await apiClient.post<FederatedLogoutResult>('/api/auth/sso/logout');
  const raw = resp.data.redirectUrl;
  const local = sanitizeReturnPath(raw);
  if (local) return {...resp.data,redirectUrl:local};
  const url = new URL(raw);
  if (url.protocol !== 'https:' || url.username || url.password) throw new Error('Invalid federated logout URL');
  return {...resp.data,redirectUrl:url.href};
}
