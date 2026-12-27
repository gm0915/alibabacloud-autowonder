import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { waitFor } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { useAuthStore } from '@/shared/auth/store';
import { AUTH_RETURN_PATH_KEY } from '@/shared/auth/returnPath';
import { restoreMissingUserProfile } from './client';

const alice = { id: 1, username: 'alice', nickname: 'Alice', email: 'alice@example.com' };
const profile = { id: 9, username: 'dong', nickname: '冬', email: 'dong@example.com' };

const profileOk = (data: Record<string, unknown> = profile) =>
  HttpResponse.json({ success: true, code: '0', message: '', data, traceId: null });

function halfSession(token = 'valid-access', refresh = 'refresh-session') {
  useAuthStore.getState().setTokens(token, refresh);
  useAuthStore.getState().setCurrentWorkspace({ id: 3, name: 'self', description: '' }, 'ADMIN');
}

function deferred() {
  let release!: () => void;
  const promise = new Promise<void>((resolve) => { release = resolve; });
  return { promise, release };
}

function storeSnapshot(patch: Record<string, unknown>) {
  const stored = JSON.parse(localStorage.getItem('aw-auth')!);
  Object.assign(stored.state, patch);
  localStorage.setItem('aw-auth', JSON.stringify(stored));
}

function dispatchStorage() {
  window.dispatchEvent(new StorageEvent('storage', { key: 'aw-auth', newValue: 'changed' }));
}

beforeEach(() => {
  window.localStorage.clear();
  window.sessionStorage.clear();
  useAuthStore.getState().clear();
  window.history.replaceState({}, '', '/workitems/42');
});

afterEach(() => {
  window.localStorage.clear();
  window.sessionStorage.clear();
  useAuthStore.getState().clear();
  window.history.replaceState({}, '', '/');
});

describe('restoreMissingUserProfile', () => {
  it('backfills the user from the profile endpoint without a second concurrent request', async () => {
    halfSession();
    let calls = 0;
    server.use(http.get('/api/users/me/profile', () => { calls += 1; return profileOk(); }));

    await Promise.all([restoreMissingUserProfile(), restoreMissingUserProfile()]);

    expect(calls).toBe(1);
    expect(useAuthStore.getState().user).toMatchObject({
      id: 9, username: 'dong', nickname: '冬', email: 'dong@example.com', phone: null,
    });
    expect(useAuthStore.getState().accessToken).toBe('valid-access');
  });

  it('normalizes the nullable profile fields', async () => {
    halfSession();
    server.use(http.get('/api/users/me/profile',
      () => profileOk({ id: 9, username: 'dong', nickname: null, email: null, phone: '13800000000' })));

    await restoreMissingUserProfile();

    expect(useAuthStore.getState().user).toMatchObject({
      nickname: '', email: '', phone: '13800000000',
    });
  });

  it('does nothing for a signed-out visitor or a complete session', async () => {
    let calls = 0;
    server.use(http.get('/api/users/me/profile', () => { calls += 1; return profileOk(); }));

    await restoreMissingUserProfile();
    useAuthStore.getState().setTokens('valid-access', 'refresh-session');
    useAuthStore.getState().setUser(alice);
    await restoreMissingUserProfile();

    expect(calls).toBe(0);
    expect(useAuthStore.getState().user).toEqual(alice);
  });

  it('returns to login with the return path when the stored token is rejected', async () => {
    useAuthStore.getState().setAccessToken('stale-access');
    server.use(http.get('/api/users/me/profile',
      () => HttpResponse.json({ success: false, code: '10401', message: '未登录或登录已失效' }, { status: 401 })));

    await restoreMissingUserProfile();

    expect(useAuthStore.getState().accessToken).toBeNull();
    expect(window.sessionStorage.getItem(AUTH_RETURN_PATH_KEY)).toBe('/workitems/42');
  });

  it('returns to login instead of staying half signed in when the profile call fails', async () => {
    halfSession();
    server.use(http.get('/api/users/me/profile', () => HttpResponse.error()));

    await restoreMissingUserProfile();

    expect(useAuthStore.getState().accessToken).toBeNull();
    expect(useAuthStore.getState().user).toBeNull();
    expect(window.sessionStorage.getItem(AUTH_RETURN_PATH_KEY)).toBe('/workitems/42');
  });

  it('drops the profile when the session was cleared while it loaded', async () => {
    halfSession();
    const arrived = deferred();
    const release = deferred();
    server.use(http.get('/api/users/me/profile', async () => {
      arrived.release();
      await release.promise;
      return profileOk();
    }));

    const pending = restoreMissingUserProfile();
    await arrived.promise;
    useAuthStore.getState().clearSession();
    release.release();
    await pending;

    expect(useAuthStore.getState().user).toBeNull();
  });

  it('drops the profile when a different session replaced it while it loaded', async () => {
    halfSession();
    const arrived = deferred();
    const release = deferred();
    server.use(http.get('/api/users/me/profile', async () => {
      arrived.release();
      await release.promise;
      return profileOk();
    }));

    const pending = restoreMissingUserProfile();
    await arrived.promise;
    useAuthStore.getState().setTokens('other-access', 'other-refresh');
    release.release();
    await pending;

    expect(useAuthStore.getState().user).toBeNull();
    expect(useAuthStore.getState().accessToken).toBe('other-access');
  });

  it('keeps a user that another flow restored before the profile arrived', async () => {
    halfSession();
    const arrived = deferred();
    const release = deferred();
    server.use(http.get('/api/users/me/profile', async () => {
      arrived.release();
      await release.promise;
      return profileOk();
    }));

    const pending = restoreMissingUserProfile();
    await arrived.promise;
    useAuthStore.getState().setUser(alice);
    release.release();
    await pending;

    expect(useAuthStore.getState().user).toEqual(alice);
  });

  it('leaves a replacement session alone when the old backfill fails', async () => {
    halfSession();
    const arrived = deferred();
    const release = deferred();
    server.use(http.get('/api/users/me/profile', async () => {
      arrived.release();
      await release.promise;
      return HttpResponse.error();
    }));

    const pending = restoreMissingUserProfile();
    await arrived.promise;
    useAuthStore.getState().setTokens('other-access', 'other-refresh');
    release.release();
    await pending;

    expect(useAuthStore.getState().accessToken).toBe('other-access');
  });

  it('does not sign out a session that already restored its user when the backfill fails', async () => {
    halfSession();
    const arrived = deferred();
    const release = deferred();
    server.use(http.get('/api/users/me/profile', async () => {
      arrived.release();
      await release.promise;
      return HttpResponse.error();
    }));

    const pending = restoreMissingUserProfile();
    await arrived.promise;
    useAuthStore.getState().setUser(alice);
    release.release();
    await pending;

    expect(useAuthStore.getState().accessToken).toBe('valid-access');
    expect(useAuthStore.getState().user).toEqual(alice);
  });
});

describe('persisted auth synchronization', () => {
  it('keeps the recovered identity when another tab persists a token without a user', () => {
    useAuthStore.getState().setTokens('current-access', 'current-refresh');
    useAuthStore.getState().setUser(alice);
    storeSnapshot({ accessToken: 'new-access', user: null });

    dispatchStorage();

    expect(useAuthStore.getState().accessToken).toBe('new-access');
    expect(useAuthStore.getState().user).toEqual(alice);
  });

  it('backfills when a storage snapshot leaves the tab without a user', async () => {
    useAuthStore.getState().setTokens('current-access', 'current-refresh');
    let calls = 0;
    server.use(http.get('/api/users/me/profile', () => { calls += 1; return profileOk(); }));
    storeSnapshot({ accessToken: 'new-access', user: null });

    dispatchStorage();

    await waitFor(() => expect(useAuthStore.getState().user?.username).toBe('dong'));
    expect(calls).toBe(1);
  });

  it('still adopts a cross-tab sign-out snapshot', () => {
    useAuthStore.getState().setTokens('current-access', 'current-refresh');
    useAuthStore.getState().setUser(alice);
    storeSnapshot({ accessToken: null, refreshToken: null, user: null });

    dispatchStorage();

    expect(useAuthStore.getState().accessToken).toBeNull();
    expect(useAuthStore.getState().user).toBeNull();
  });
});