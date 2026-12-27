import { describe, expect, it } from 'vitest';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { ApiError } from '@/shared/types/common';
import {
  checkDirectorySource,
  getDirectorySourceSchema,
  inspectSamlPublicMetadata,
  issueScimCredential,
  reserveFederationConnection,
  revokeScimCredential,
  rollbackDirectoryConfiguration,
  saveDirectoryEventCredentials,
  startDirectoryRun,
  startFederationTest,
  testFederationCredentials,
} from './enterpriseDirectoryApi';

function ok<T>(data: T) {
  return HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data });
}

function fail(message: string, code = '10500') {
  return { success: false, code, message, traceId: 'trace-fail', data: null };
}

interface Captured {
  method: string;
  path: string;
  body: unknown;
}

async function record(request: Request, into: Captured) {
  const text = await request.text();
  into.method = request.method;
  into.path = new URL(request.url).pathname;
  into.body = text ? (JSON.parse(text) as unknown) : null;
  return into;
}

describe('enterpriseDirectoryApi', () => {
  it('checks a directory source with an empty POST and returns the check summary', async () => {
    const captured: Captured = { method: '', path: '', body: null };
    const check = { version: 3, status: 'OK', objects: 12, users: 10, organizations: 2 };
    server.use(http.post('/api/platform/directory/sources/:id/checks', async ({ request }) => {
      await record(request, captured);
      return ok(check);
    }));

    await expect(checkDirectorySource(9)).resolves.toEqual(check);
    expect(captured).toEqual({
      method: 'POST',
      path: '/api/platform/directory/sources/9/checks',
      body: null,
    });
  });

  it('starts a directory run with the preview flag in the request body', async () => {
    const captured: Captured = { method: '', path: '', body: null };
    const run = {
      id: 31,
      sourceId: 9,
      status: 'RUNNING',
      mode: 'PREVIEW',
      statsJson: null,
      errorCategory: 'NONE',
      gmtCreated: '2026-12-01T08:00:00Z',
    };
    server.use(http.post('/api/platform/directory/sources/:id/runs', async ({ request }) => {
      await record(request, captured);
      return ok(run);
    }));

    await expect(startDirectoryRun(9, true)).resolves.toEqual(run);
    expect(captured).toEqual({
      method: 'POST',
      path: '/api/platform/directory/sources/9/runs',
      body: { preview: true },
    });
  });

  it('starts an incremental directory run with preview=false', async () => {
    const captured: Captured = { method: '', path: '', body: null };
    server.use(http.post('/api/platform/directory/sources/:id/runs', async ({ request }) => {
      await record(request, captured);
      return ok({ id: 32, sourceId: 9, status: 'PENDING', mode: 'INCREMENTAL', statsJson: null });
    }));

    await startDirectoryRun(9, false);
    expect(captured.body).toEqual({ preview: false });
  });

  it('issues a SCIM credential and returns the one-time token payload', async () => {
    const captured: Captured = { method: '', path: '', body: null };
    const credential = { token: 'scim-secret', baseUrl: 'https://platform.example/scim/9', credentialHint: '****cret' };
    server.use(http.post('/api/platform/directory/sources/:id/credentials', async ({ request }) => {
      await record(request, captured);
      return ok(credential);
    }));

    await expect(issueScimCredential(9)).resolves.toEqual(credential);
    expect(captured).toEqual({
      method: 'POST',
      path: '/api/platform/directory/sources/9/credentials',
      body: null,
    });
  });

  it('revokes the SCIM credential with a DELETE against the credentials resource', async () => {
    const captured: Captured = { method: '', path: '', body: null };
    server.use(http.delete('/api/platform/directory/sources/:id/credentials', async ({ request }) => {
      await record(request, captured);
      return ok(null);
    }));

    await expect(revokeScimCredential(9)).resolves.toBeUndefined();
    expect(captured).toEqual({
      method: 'DELETE',
      path: '/api/platform/directory/sources/9/credentials',
      body: null,
    });
  });

  it('reserves a federation connection with the requested IdP, protocol and name', async () => {
    const captured: Captured = { method: '', path: '', body: null };
    const reserved = {
      id: 44,
      idpId: 7,
      idpName: '集团 IdP',
      name: '预留连接',
      protocol: 'SAML2',
      enabled: 0,
    };
    server.use(http.post('/api/platform/federation/connections/reservations', async ({ request }) => {
      await record(request, captured);
      return ok(reserved);
    }));

    await expect(reserveFederationConnection({ idpId: 7, protocol: 'SAML2', name: '预留连接' }))
      .resolves.toEqual(reserved);
    expect(captured).toEqual({
      method: 'POST',
      path: '/api/platform/federation/connections/reservations',
      body: { idpId: 7, protocol: 'SAML2', name: '预留连接' },
    });
  });

  it('rolls back a directory configuration with both target and expected versions', async () => {
    const captured: Captured = { method: '', path: '', body: null };
    const configuration = {
      sourceId: 9,
      version: 5,
      config: { baseUrl: 'ldap://ldap.example' },
      mappings: [],
      credentialConfigured: true,
      checkedVersion: 4,
    };
    server.use(http.post('/api/platform/directory/sources/:id/configuration/rollback', async ({ request }) => {
      await record(request, captured);
      return ok(configuration);
    }));

    await expect(rollbackDirectoryConfiguration(9, 2, 5)).resolves.toEqual(configuration);
    expect(captured).toEqual({
      method: 'POST',
      path: '/api/platform/directory/sources/9/configuration/rollback',
      body: { version: 2, expectedVersion: 5 },
    });
  });

  it('reads the directory source schema', async () => {
    const captured: Captured = { method: '', path: '', body: null };
    const schema = {
      sourceId: 9,
      version: 2,
      checkedAt: '2026-12-01T08:00:00Z',
      schema: {
        sourceType: 'LDAP',
        fields: [{ sourcePath: 'uid', type: 'STRING', readable: true, evidence: 'probe' }],
        extensionPolicy: { enabled: false },
        incrementalCapabilities: { modes: ['FULL'], deletionDetection: 'NONE' },
      },
    };
    server.use(http.get('/api/platform/directory/sources/:id/schema', async ({ request }) => {
      await record(request, captured);
      return ok(schema);
    }));

    await expect(getDirectorySourceSchema(9)).resolves.toEqual(schema);
    expect(captured).toEqual({
      method: 'GET',
      path: '/api/platform/directory/sources/9/schema',
      body: null,
    });
  });

  it('saves directory event credentials with a PUT and returns the configured version', async () => {
    const captured: Captured = { method: '', path: '', body: null };
    const saved = { configured: true, version: 4 };
    server.use(http.put('/api/platform/directory/sources/:id/events/credentials', async ({ request }) => {
      await record(request, captured);
      return ok(saved);
    }));

    const params = { expectedVersion: 3, token: 'event-token', encryptKey: 'event-key' };
    await expect(saveDirectoryEventCredentials(9, params)).resolves.toEqual(saved);
    expect(captured).toEqual({
      method: 'PUT',
      path: '/api/platform/directory/sources/9/events/credentials',
      body: params,
    });
  });

  it('supports clearing directory event credentials with clear=true', async () => {
    const captured: Captured = { method: '', path: '', body: null };
    server.use(http.put('/api/platform/directory/sources/:id/events/credentials', async ({ request }) => {
      await record(request, captured);
      return ok({ configured: false, version: 5 });
    }));

    await expect(saveDirectoryEventCredentials(9, { expectedVersion: 4, clear: true }))
      .resolves.toEqual({ configured: false, version: 5 });
    expect(captured.body).toEqual({ expectedVersion: 4, clear: true });
  });

  it('starts a federation test login and returns the redirect URL', async () => {
    const captured: Captured = { method: '', path: '', body: null };
    server.use(http.post('/api/platform/federation/connections/:id/test-login', async ({ request }) => {
      await record(request, captured);
      return ok({ redirectUrl: 'https://idp.example/login?state=test' });
    }));

    await expect(startFederationTest(11)).resolves.toEqual({
      redirectUrl: 'https://idp.example/login?state=test',
    });
    expect(captured).toEqual({
      method: 'POST',
      path: '/api/platform/federation/connections/11/test-login',
      body: null,
    });
  });

  it('tests federation credentials with the username and password payload', async () => {
    const captured: Captured = { method: '', path: '', body: null };
    const verification = { authenticationVersion: 3, testedVersion: 3, verified: true };
    server.use(http.post('/api/platform/federation/connections/:id/test-credentials', async ({ request }) => {
      await record(request, captured);
      return ok(verification);
    }));

    const params = { username: 'alice', password: 'secret' };
    await expect(testFederationCredentials(11, params)).resolves.toEqual(verification);
    expect(captured).toEqual({
      method: 'POST',
      path: '/api/platform/federation/connections/11/test-credentials',
      body: params,
    });
  });

  it('inspects SAML public metadata by posting the XML import body', async () => {
    const captured: Captured = { method: '', path: '', body: null };
    const material = {
      issuer: 'https://idp.example',
      samlSsoUrl: 'https://idp.example/sso',
      samlCert: 'CERT',
      protocolConfig: { samlSloUrl: 'https://idp.example/logout' },
      signingCertificates: [
        {
          role: 'primary',
          sha256Fingerprint: 'AB:CD',
          notBefore: '2026-01-01T00:00:00Z',
          notAfter: '2027-01-01T00:00:00Z',
        },
      ],
    };
    const metadataXml = '<EntityDescriptor entityID="https://idp.example"/>';
    server.use(http.post('/api/platform/federation/saml/metadata/import', async ({ request }) => {
      await record(request, captured);
      return ok(material);
    }));

    await expect(inspectSamlPublicMetadata(metadataXml)).resolves.toEqual(material);
    expect(captured).toEqual({
      method: 'POST',
      path: '/api/platform/federation/saml/metadata/import',
      body: { metadataXml },
    });
  });

  it('propagates API failures from directory writes as ApiError', async () => {
    server.use(http.post('/api/platform/directory/sources/:id/checks', () =>
      HttpResponse.json(fail('目录检测失败'), { status: 400 })));

    const error = await checkDirectorySource(9).catch((reason: unknown) => reason);
    expect(error).toBeInstanceOf(ApiError);
    expect((error as ApiError).code).toBe('10500');
    expect((error as ApiError).message).toBe('目录检测失败');
  });

  it('propagates API failures from configuration rollback as ApiError', async () => {
    server.use(http.post('/api/platform/directory/sources/:id/configuration/rollback', () =>
      HttpResponse.json(fail('版本冲突', '10509'), { status: 409 })));

    const error = await rollbackDirectoryConfiguration(9, 2, 5).catch((reason: unknown) => reason);
    expect(error).toBeInstanceOf(ApiError);
    expect((error as ApiError).code).toBe('10509');
    expect((error as ApiError).message).toBe('版本冲突');
  });
});
