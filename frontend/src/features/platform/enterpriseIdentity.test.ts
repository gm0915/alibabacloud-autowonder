import { describe, expect, it, vi } from 'vitest';
import {
  downloadIdentityFile,
  identitySteps,
  parseMappingFile,
  parseOidcDiscovery,
  parseSamlMetadata,
  sourceCapabilities,
} from './enterpriseIdentity';

describe('enterprise identity configuration', () => {
  it('keeps three purposes while enforcing source capabilities and conditional synchronization', () => {
    expect(sourceCapabilities('SCIM')).toEqual(['DIRECTORY']);
    expect(sourceCapabilities('AD')).toEqual(['LOGIN', 'DIRECTORY', 'MIXED']);
    expect(identitySteps('LOGIN')).not.toContain('mapping');
    expect(identitySteps('MIXED')).toContain('mapping');
  });
  it('rejects unknown targets and mismatched source without accepting a partial import', () => {
    expect(() =>
      parseMappingFile(
        JSON.stringify({
          sourceType: 'LDAP',
          mappings: [{ target: 'admin', sourcePath: 'uid' }],
        }),
        'LDAP',
        ['externalId'],
      ),
    ).toThrow('admin');
    expect(() =>
      parseMappingFile(
        JSON.stringify({ sourceType: 'AD', mappings: [] }),
        'LDAP',
        ['externalId'],
      ),
    ).toThrow();
  });
  it('checks issuer and secure discovery endpoints before applying public material', () => {
    const data = {
      issuer: 'https://id.example/org',
      authorization_endpoint: 'https://id.example/auth',
      token_endpoint: 'https://id.example/token',
      jwks_uri: 'https://id.example/keys',
    };
    expect(
      parseOidcDiscovery(JSON.stringify(data), data.issuer).oidcTokenUrl,
    ).toBe(data.token_endpoint);
    expect(() =>
      parseOidcDiscovery(JSON.stringify(data), 'https://other.example'),
    ).toThrow();
    expect(() =>
      parseOidcDiscovery(
        JSON.stringify({ ...data, token_endpoint: 'http://id.example/token' }),
        data.issuer,
      ),
    ).toThrow();
  });
  it('accepts IdP metadata with signing certificates and rejects private keys or wrong roles', () => {
    const xml =
      '<EntityDescriptor xmlns="urn:oasis:names:tc:SAML:2.0:metadata" entityID="https://id.example"><IDPSSODescriptor><KeyDescriptor use="signing"><KeyInfo xmlns="http://www.w3.org/2000/09/xmldsig#"><X509Data><X509Certificate>YWJj</X509Certificate></X509Data></KeyInfo></KeyDescriptor><SingleSignOnService Binding="urn:oasis:names:tc:SAML:2.0:bindings:HTTP-Redirect" Location="https://id.example/sso"/></IDPSSODescriptor></EntityDescriptor>';
    expect(parseSamlMetadata(xml).issuer).toBe('https://id.example');
    const before = document.body.innerHTML;
    const withLabel = xml.replace('https://id.example"', 'urn:id:&lt;label&gt;"');
    expect(parseSamlMetadata(withLabel).issuer).toBe('urn:id:<label>');
    expect(document.body.innerHTML).toBe(before);
    expect(() => parseSamlMetadata('<!DOCTYPE EntityDescriptor>' + xml)).toThrow();
    expect(() => parseSamlMetadata(xml.replace('https://id.example/sso', 'http://id.example/sso'))).toThrow();
    const slo = xml.replace(
      '</IDPSSODescriptor>',
      '<SingleLogoutService Binding="urn:oasis:names:tc:SAML:2.0:bindings:HTTP-POST" Location="https://id.example/post-logout"/><SingleLogoutService Binding="urn:oasis:names:tc:SAML:2.0:bindings:HTTP-Redirect" Location="https://id.example/redirect-logout" ResponseLocation="https://id.example/logout-response"/></IDPSSODescriptor>',
    );
    expect(parseSamlMetadata(slo)).toMatchObject({
      samlSloBinding: 'HTTP-Redirect',
      samlSloUrl: 'https://id.example/redirect-logout',
      samlSloResponseUrl: 'https://id.example/logout-response',
    });
    expect(() =>
      parseSamlMetadata(xml.replace('IDPSSODescriptor', 'SPSSODescriptor')),
    ).toThrow();
    expect(() => parseSamlMetadata('-----BEGIN PRIVATE KEY-----')).toThrow();
  });
  it('downloads identity material through a temporary object URL and revokes it', () => {
    const blobs: Array<Blob | MediaSource> = [];
    const createObjectURL = vi.fn((blob: Blob | MediaSource) => {
      blobs.push(blob);
      return 'blob:identity-file';
    });
    const revokeObjectURL = vi.fn();
    const previousCreate = URL.createObjectURL;
    const previousRevoke = URL.revokeObjectURL;
    URL.createObjectURL = createObjectURL;
    URL.revokeObjectURL = revokeObjectURL;
    let clicked: { href: string; download: string } | null = null;
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(
      function (this: HTMLAnchorElement) {
        clicked = { href: this.href, download: this.download };
      },
    );
    try {
      downloadIdentityFile('metadata.xml', '<EntityDescriptor/>', 'application/samlmetadata+xml');
    } finally {
      URL.createObjectURL = previousCreate;
      URL.revokeObjectURL = previousRevoke;
      click.mockRestore();
    }

    expect(createObjectURL).toHaveBeenCalledOnce();
    expect(blobs).toHaveLength(1);
    expect(blobs[0]).toBeInstanceOf(Blob);
    expect((blobs[0] as Blob).type).toBe('application/samlmetadata+xml');
    expect(clicked).toEqual({ href: 'blob:identity-file', download: 'metadata.xml' });
    expect(revokeObjectURL).toHaveBeenCalledWith('blob:identity-file');
  });
});
