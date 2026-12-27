export type IdentityPurpose = 'LOGIN' | 'DIRECTORY' | 'MIXED';
export const IDENTITY_SOURCES = [
  'DINGTALK',
  'FEISHU',
  'WECOM',
  'OIDC',
  'SAML2',
  'OAUTH2',
  'CAS',
  'LDAP',
  'AD',
  'KERBEROS',
  'WSFED',
  'SCIM',
] as const;
export type IdentitySource = (typeof IDENTITY_SOURCES)[number];
export interface DirectoryMapping {
  target: string;
  sourcePath: string;
  transform: string;
  emptyPolicy: string;
  defaultValue?: string;
  dictionary?: Record<string, string>;
}
export function sourceCapabilities(source: IdentitySource): IdentityPurpose[] {
  if (source === 'SCIM') return ['DIRECTORY'];
  return ['DINGTALK', 'FEISHU', 'WECOM', 'LDAP', 'AD'].includes(source)
    ? ['LOGIN', 'DIRECTORY', 'MIXED']
    : ['LOGIN'];
}
export function identitySteps(
  purpose: IdentityPurpose,
): ('prepare' | 'configure' | 'handoff' | 'mapping' | 'verify')[] {
  return purpose === 'LOGIN'
    ? ['prepare', 'configure', 'handoff', 'verify']
    : ['prepare', 'configure', 'handoff', 'mapping', 'verify'];
}
export function parseDictionaryText(content: string): Record<string, string> {
  let value: unknown;
  try {
    value = JSON.parse(content);
  } catch {
    throw new Error('mapping.invalidDictionary');
  }
  if (
    !value ||
    typeof value !== 'object' ||
    Array.isArray(value) ||
    Object.values(value).some((item) => typeof item !== 'string')
  )
    throw new Error('mapping.invalidDictionary');
  return value as Record<string, string>;
}
export function parseMappingFile(
  content: string,
  source: string,
  targets: string[],
): DirectoryMapping[] {
  const data = JSON.parse(content);
  if (data.sourceType !== source || !Array.isArray(data.mappings))
    throw new Error('mapping.sourceMismatch');
  const used = new Set<string>();
  for (const rule of data.mappings) {
    if (!targets.includes(rule.target))
      throw new Error(`mapping.unknownTarget: ${String(rule.target)}`);
    if (
      used.has(rule.target) ||
      typeof rule.sourcePath !== 'string' ||
      !['NONE', 'TRIM', 'LOWERCASE', 'UPPERCASE', 'DICTIONARY'].includes(
        rule.transform,
      ) ||
      !['KEEP', 'CLEAR', 'DEFAULT', 'REJECT'].includes(rule.emptyPolicy)
    )
      throw new Error('mapping.invalidRule');
    if (rule.transform === 'DICTIONARY')
      parseDictionaryText(JSON.stringify(rule.dictionary ?? {}));
    used.add(rule.target);
  }
  return data.mappings;
}
function secureUrl(value: unknown): string {
  if (typeof value !== 'string' || new URL(value).protocol !== 'https:')
    throw new Error('materials.invalidUrl');
  return value;
}
export function parseOidcDiscovery(content: string, issuer: string) {
  const data = JSON.parse(content);
  if (data.issuer !== issuer) throw new Error('materials.issuerMismatch');
  return {
    issuer: secureUrl(data.issuer),
    oidcAuthorizeUrl: secureUrl(data.authorization_endpoint),
    oidcTokenUrl: secureUrl(data.token_endpoint),
    oidcJwksUrl: secureUrl(data.jwks_uri),
  };
}
export function parseSamlMetadata(content: string) {
  if (/PRIVATE KEY|<!DOCTYPE|<!ENTITY/i.test(content))
    throw new Error('materials.invalidMetadata');
  const doc = new DOMParser().parseFromString(content, 'application/xml');
  const entities = Array.from(
    doc.getElementsByTagNameNS(
      'urn:oasis:names:tc:SAML:2.0:metadata',
      'EntityDescriptor',
    ),
  );
  if (doc.querySelector('parsererror') || entities.length !== 1)
    throw new Error('materials.invalidMetadata');
  const entity = entities[0];
  const roles = entity.getElementsByTagNameNS(
    'urn:oasis:names:tc:SAML:2.0:metadata',
    'IDPSSODescriptor',
  );
  if (roles.length !== 1) throw new Error('materials.invalidMetadata');
  const endpoints = Array.from(
    roles[0].getElementsByTagNameNS(
      'urn:oasis:names:tc:SAML:2.0:metadata',
      'SingleSignOnService',
    ),
  ).filter(
    (node) =>
      node.getAttribute('Binding') ===
      'urn:oasis:names:tc:SAML:2.0:bindings:HTTP-Redirect',
  );
  const keys = Array.from(
    roles[0].getElementsByTagNameNS(
      'urn:oasis:names:tc:SAML:2.0:metadata',
      'KeyDescriptor',
    ),
  ).filter(
    (node) =>
      !node.getAttribute('use') || node.getAttribute('use') === 'signing',
  );
  const certs = keys
    .flatMap((node) =>
      Array.from(
        node.getElementsByTagNameNS(
          'http://www.w3.org/2000/09/xmldsig#',
          'X509Certificate',
        ),
      ).map((cert) => cert.textContent?.replace(/\s/g, '') ?? ''),
    )
    .filter(Boolean);
  const issuer = entity.getAttribute('entityID');
  if (
    !issuer ||
    endpoints.length !== 1 ||
    certs.length === 0 ||
    certs.length > 2
  )
    throw new Error('materials.invalidMetadata');
  const logoutServices = Array.from(
    roles[0].getElementsByTagNameNS(
      'urn:oasis:names:tc:SAML:2.0:metadata',
      'SingleLogoutService',
    ),
  );
  const redirectLogout = logoutServices.filter(
    (node) =>
      node.getAttribute('Binding') ===
      'urn:oasis:names:tc:SAML:2.0:bindings:HTTP-Redirect',
  );
  const postLogout = logoutServices.filter(
    (node) =>
      node.getAttribute('Binding') ===
      'urn:oasis:names:tc:SAML:2.0:bindings:HTTP-POST',
  );
  const usableLogout = redirectLogout.length ? redirectLogout : postLogout;
  if (usableLogout.length > 1) throw new Error('materials.invalidMetadata');
  const logout = usableLogout[0];
  return {
    issuer,
    samlSsoUrl: secureUrl(endpoints[0].getAttribute('Location')),
    samlCert: certs[0],
    samlSecondaryCert: certs[1] ?? '',
    samlSloUrl: logout ? secureUrl(logout.getAttribute('Location')) : '',
    samlSloBinding: redirectLogout.length ? 'HTTP-Redirect' : 'HTTP-POST',
    samlSloResponseUrl: logout?.getAttribute('ResponseLocation')
      ? secureUrl(logout.getAttribute('ResponseLocation'))
      : '',
  };
}
export function downloadIdentityFile(
  name: string,
  content: string,
  type: string,
) {
  const url = URL.createObjectURL(new Blob([content], { type }));
  const link = document.createElement('a');
  link.href = url;
  link.download = name;
  link.click();
  URL.revokeObjectURL(url);
}
