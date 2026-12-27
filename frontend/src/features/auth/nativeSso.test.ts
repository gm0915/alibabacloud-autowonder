import { afterEach, describe, expect, it, vi } from 'vitest';
import { fireEvent } from '@testing-library/react';
import { apiClient } from '@/shared/api/client';
import { i18n } from '@/shared/i18n';
import { hasNativeSsoSdk, nativeSsoLogin } from './nativeSso';
import {
  loginWithDirectoryCredentials,
  logoutFederatedSession,
  ssoProviderStartUrl,
} from './ssoApi';
afterEach(() => {
  vi.restoreAllMocks();
  delete (window as unknown as { dd?: unknown }).dd;
  delete (window as unknown as { tt?: unknown }).tt;
  delete (window as unknown as { h5sdk?: unknown }).h5sdk;
});
describe('native identity boundaries', () => {
  it('uses the same WeCom connection for desktop QR and enterprise workbench entry', () => {
    const provider = {
      providerId: 8,
      protocol: 'WECOM',
      name: 'Enterprise',
      idpName: 'Organization',
    };
    vi.spyOn(navigator, 'userAgent', 'get').mockReturnValue(
      'MicroMessenger wxwork',
    );
    expect(ssoProviderStartUrl(provider, '/workspaces')).toBe(
      '/api/auth/sso/8/start/workbench?next=%2Fworkspaces',
    );
  });
  it('uses a server challenge, requests a host code, and exchanges it without trusting host identity', async () => {
    const request = vi.fn(
      ({ success }: { success: (value: { code: string }) => void }) =>
        success({ code: 'temporary-code' }),
    );
    (window as unknown as { dd: unknown }).dd = {
      runtime: { permission: { requestAuthCode: request } },
    };
    const post = vi
      .spyOn(apiClient, 'post')
      .mockResolvedValueOnce({
        data: {
          state: 'server-state',
          clientId: 'application',
          tenantId: 'organization',
        },
      })
      .mockResolvedValueOnce({
        data: { redirectUrl: '/sso/complete?ticket=one-time' },
      });
    expect(hasNativeSsoSdk('DINGTALK')).toBe(true);
    expect(
      await nativeSsoLogin(
        {
          providerId: 3,
          name: 'Organization login',
          protocol: 'DINGTALK',
          idpName: 'Enterprise',
        },
        '/workspaces',
      ),
    ).toBe('/sso/complete?ticket=one-time');
    expect(post).toHaveBeenNthCalledWith(2, '/api/auth/sso/3/native/callback', {
      state: 'server-state',
      code: 'temporary-code',
    });
    expect(request).toHaveBeenCalledWith(
      expect.objectContaining({ corpId: 'organization' }),
    );
  });
  it('loads only the fixed official DingTalk SDK in its workbench and reports a loading failure', async () => {
    vi.spyOn(navigator, 'userAgent', 'get').mockReturnValue('DingTalk');
    const pending = nativeSsoLogin({
      providerId: 3,
      protocol: 'DINGTALK',
      name: 'Enterprise',
      idpName: 'Organization',
    });
    const script = document.querySelector(
      'script[src="https://g.alicdn.com/dingding/dingtalk-jsapi/3.1.0/dingtalk.open.js"]',
    );
    expect(script).not.toBeNull();
    fireEvent.error(script!);
    await expect(pending).rejects.toThrow();
  });
  it('resolves the injected DingTalk SDK and completes login once the script loads', async () => {
    vi.spyOn(navigator, 'userAgent', 'get').mockReturnValue('DingTalk');
    const request = vi.fn(
      ({ success }: { success: (value: { code: string }) => void }) =>
        success({ code: 'loaded-code' }),
    );
    const post = vi
      .spyOn(apiClient, 'post')
      .mockResolvedValueOnce({
        data: {
          state: 'loaded-state',
          clientId: 'application',
          tenantId: 'organization',
        },
      })
      .mockResolvedValueOnce({
        data: { redirectUrl: '/sso/complete?ticket=loaded' },
      });
    const pending = nativeSsoLogin({
      providerId: 3,
      protocol: 'DINGTALK',
      name: 'Enterprise',
      idpName: 'Organization',
    });
    const script = document.querySelector(
      'script[src="https://g.alicdn.com/dingding/dingtalk-jsapi/3.1.0/dingtalk.open.js"]',
    );
    expect(script).not.toBeNull();
    (window as unknown as { dd: unknown }).dd = {
      ready: (callback: () => void) => callback(),
      runtime: { permission: { requestAuthCode: request } },
    };
    fireEvent.load(script!);

    await expect(pending).resolves.toBe('/sso/complete?ticket=loaded');
    expect(post).toHaveBeenNthCalledWith(2, '/api/auth/sso/3/native/callback', {
      state: 'loaded-state',
      code: 'loaded-code',
    });
  });
  it('rejects with the authorization failure message when the host SDK reports fail', async () => {
    const request = vi.fn(
      ({ onFail }: { onFail?: (reason: unknown) => void }) =>
        onFail?.(new Error('denied')),
    );
    (window as unknown as { dd: unknown }).dd = {
      runtime: { permission: { requestAuthCode: request } },
    };
    vi.spyOn(apiClient, 'post').mockResolvedValueOnce({
      data: {
        state: 'server-state',
        clientId: 'application',
        tenantId: 'organization',
      },
    });

    await expect(
      nativeSsoLogin({
        providerId: 3,
        protocol: 'DINGTALK',
        name: 'Enterprise',
        idpName: 'Organization',
      }),
    ).rejects.toThrow(i18n.t('identity:native.authorizationFailed'));
    expect(request).toHaveBeenCalledWith(
      expect.objectContaining({
        fail: expect.any(Function),
        onFail: expect.any(Function),
      }),
    );
  });
  it('waits for the Feishu SDK and sends the real application and callback parameters to requestAccess', async () => {
    const request = vi.fn(
      ({ success }: { success: (value: { code: string }) => void }) =>
        success({ code: 'temporary-feishu-code' }),
    );
    const ready = vi.fn((callback: () => void) => callback());
    (window as unknown as { tt: unknown; h5sdk: unknown }).tt = {
      requestAccess: request,
    };
    (window as unknown as { tt: unknown; h5sdk: unknown }).h5sdk = { ready };
    vi.spyOn(apiClient, 'post')
      .mockResolvedValueOnce({
        data: {
          state: 'feishu-state',
          clientId: 'application',
          tenantId: 'tenant',
          callbackUrl: 'https://platform.example/callback',
          scopes: 'contact:user.base:readonly',
        },
      })
      .mockResolvedValueOnce({
        data: { redirectUrl: '/sso/complete?ticket=one-time' },
      });
    await nativeSsoLogin({
      providerId: 4,
      protocol: 'FEISHU',
      name: 'Enterprise',
      idpName: 'Organization',
    });
    expect(ready).toHaveBeenCalledOnce();
    expect(request).toHaveBeenCalledWith(
      expect.objectContaining({
        appID: 'application',
        redirectUrl: 'https://platform.example/callback',
        scopeList: ['contact:user.base:readonly'],
      }),
    );
  });
  it('rejects an external completion URL returned to directory credentials', async () => {
    vi.spyOn(apiClient, 'post').mockResolvedValue({
      data: { redirectUrl: 'https://other.example/complete' },
    });
    await expect(
      loginWithDirectoryCredentials(5, {
        username: 'enterprise.user',
        password: 'temporary',
        next: 'https://other.example/',
      }),
    ).rejects.toThrow('Invalid SSO completion URL');
  });
  it('permits HTTPS IdP logout and rejects unsafe logout URLs', async () => {
    const post = vi
      .spyOn(apiClient, 'post')
      .mockResolvedValueOnce({
        data: { redirectUrl: 'https://id.example/logout' },
      })
      .mockResolvedValueOnce({ data: { redirectUrl: 'javascript:alert(1)' } });
    expect((await logoutFederatedSession()).redirectUrl).toBe('https://id.example/logout');
    expect(post).toHaveBeenCalledWith('/api/auth/sso/logout');
    await expect(logoutFederatedSession()).rejects.toThrow();
  });
});
