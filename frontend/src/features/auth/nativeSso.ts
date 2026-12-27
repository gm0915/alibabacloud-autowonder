import { apiClient } from '@/shared/api/client';
import { sanitizeReturnPath } from '@/shared/auth/returnPath';
import { i18n } from '@/shared/i18n';
import type { SsoProvider } from './ssoApi';
type CodeResult = { code?: string; authorizationCode?: string };
type RequestCode = (params: {
  corpId?: string;
  appID?: string;
  appId?: string;
  scopeList?: string[];
  redirectUrl?: string;
  success: (value: CodeResult) => void;
  fail: (reason: unknown) => void;
  onSuccess?: (value: CodeResult) => void;
  onFail?: (reason: unknown) => void;
}) => void;
interface ReadySdk {
  ready?: (callback: () => void) => void;
  error?: (callback: () => void) => void;
}
interface NativeWindow {
  dd?: ReadySdk & {
    runtime?: { permission?: { requestAuthCode?: RequestCode } };
  };
  tt?: { requestAuthCode?: RequestCode; requestAccess?: RequestCode };
  h5sdk?: ReadySdk;
}
const sdkUrls: Record<string, string> = {
  DINGTALK:
    'https://g.alicdn.com/dingding/dingtalk-jsapi/3.1.0/dingtalk.open.js',
  FEISHU: 'https://lf-scm-cn.feishucdn.com/lark/op/h5-js-sdk-1.5.44.js',
};
const loading = new Map<string, Promise<void>>();
function nativeRequest(protocol: string): RequestCode | undefined {
  const host = window as unknown as NativeWindow;
  if (protocol === 'DINGTALK') {
    const permission = host.dd?.runtime?.permission;
    return permission?.requestAuthCode?.bind(permission);
  }
  return protocol === 'FEISHU'
    ? (host.tt?.requestAuthCode ?? host.tt?.requestAccess)?.bind(host.tt)
    : undefined;
}
export function hasNativeSsoSdk(protocol: string): boolean {
  return typeof nativeRequest(protocol) === 'function';
}
export function isNativeSsoEnvironment(protocol: string): boolean {
  return (
    hasNativeSsoSdk(protocol) ||
    (protocol === 'DINGTALK' && /DingTalk/i.test(navigator.userAgent)) ||
    (protocol === 'FEISHU' && /Lark|Feishu/i.test(navigator.userAgent))
  );
}
async function ensureSdk(protocol: string): Promise<void> {
  const preloaded = hasNativeSsoSdk(protocol);
  if (!preloaded) {
    if (!isNativeSsoEnvironment(protocol) || !sdkUrls[protocol])
      throw new Error(i18n.t('identity:native.unavailable'));
    let pending = loading.get(protocol);
    if (!pending) {
      pending = new Promise<void>((resolve, reject) => {
        const script = document.createElement('script');
        script.src = sdkUrls[protocol];
        script.async = true;
        const timeout = window.setTimeout(() => {
          script.remove();
          reject(new Error(i18n.t('identity:native.timeout')));
        }, 15000);
        script.onload = () => {
          window.clearTimeout(timeout);
          resolve();
        };
        script.onerror = () => {
          window.clearTimeout(timeout);
          script.remove();
          reject(new Error(i18n.t('identity:native.loadFailed')));
        };
        document.head.appendChild(script);
      });
      loading.set(protocol, pending);
    }
    try {
      await pending;
    } catch (error) {
      loading.delete(protocol);
      throw error;
    }
  }
  const host = window as unknown as NativeWindow;
  const sdk = protocol === 'DINGTALK' ? host.dd : host.h5sdk;
  if (sdk?.ready)
    await new Promise<void>((resolve, reject) => {
      const timeout = window.setTimeout(
        () => reject(new Error(i18n.t('identity:native.timeout'))),
        15000,
      );
      sdk.ready!(() => {
        window.clearTimeout(timeout);
        resolve();
      });
      sdk.error?.(() => {
        window.clearTimeout(timeout);
        reject(new Error(i18n.t('identity:native.loadFailed')));
      });
    });
  else if (!preloaded) throw new Error(i18n.t('identity:native.unavailable'));
  if (!nativeRequest(protocol))
    throw new Error(i18n.t('identity:native.unavailable'));
}
export async function nativeSsoLogin(
  provider: SsoProvider,
  next?: string | null,
): Promise<string> {
  await ensureSdk(provider.protocol);
  const start = (
    await apiClient.post<{
      state: string;
      clientId: string;
      tenantId: string;
      callbackUrl: string;
      scopes: string;
    }>(`/api/auth/sso/${provider.providerId}/native/start`, {
      next: sanitizeReturnPath(next),
    })
  ).data;
  const request = nativeRequest(provider.protocol)!;
  const host = window as unknown as NativeWindow;
  const useRequestAccess =
    provider.protocol === 'FEISHU' &&
    !host.tt?.requestAuthCode &&
    Boolean(host.tt?.requestAccess);
  const code = await new Promise<string>((resolve, reject) => {
    const success = (result: CodeResult) => {
      const value = result.code ?? result.authorizationCode;
      if (value) resolve(value);
      else reject(new Error(i18n.t('identity:native.noCode')));
    };
    const fail = () =>
      reject(new Error(i18n.t('identity:native.authorizationFailed')));
    request({
      ...(provider.protocol === 'DINGTALK'
        ? { corpId: start.tenantId }
        : useRequestAccess
          ? {
              appID: start.clientId,
              scopeList: start.scopes?.split(/[\s,]+/).filter(Boolean) ?? [],
              redirectUrl: start.callbackUrl,
            }
          : { appId: start.clientId }),
      success,
      fail,
      onSuccess: success,
      onFail: fail,
    });
  });
  const result = (
    await apiClient.post<{ redirectUrl: string }>(
      `/api/auth/sso/${provider.providerId}/native/callback`,
      { state: start.state, code },
    )
  ).data;
  const url = sanitizeReturnPath(result.redirectUrl);
  if (!url?.startsWith('/sso/complete'))
    throw new Error(i18n.t('identity:native.invalidCompletion'));
  return url;
}
