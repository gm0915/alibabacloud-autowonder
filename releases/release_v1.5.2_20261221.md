# AutoWonder Community 1.5.2

Prepared December 21, 2026. This patch combines security fixes and upgrade
checks with changes from `ed86296ffdce0b913c3e4a57560ed50419644569` through
`2b81722e1fce8161a4204b697c64d5c5ddf3388e`.

## Runtime and workflow changes

- Managed Runtime now recommends 0.4.20. Removing one execution agent leaves
  sibling bindings available. Local Qoder clients link to the selected agent's
  credential settings in the correct workspace. QCA remains available.
- Preview checklists and gate policies in the SDLC step list. The step editor
  clarifies the JSON controls and improves small-screen layout.
- The Community navigation menu omits Autopilot in 1.5.2. Direct links and
  API access still follow existing permissions. The menu change does not
  restrict access.
- Verification and test emails use localized HTML and plain text. An empty
  onboarding draft list now returns an empty collection. MCP describes
  nullable SDLC step types.

## Fixes and Community adaptations

- Keep Community secret encryption for mail settings and require a secure
  browser context for QCA credentials. Existing local clients remain available.
- Restrict YAML parsing to plain data. Avoid excessive processing of long
  input in text and URL handling.
- Validate identity destinations and the addresses used for outbound
  connections. Disable redirects and transparent retries of credential-bearing
  requests. Keep the existing enterprise and local authentication policies.
- Check login compatibility from the target JAR before upgrading. The Community
  Compose and local S3 scripts run the check before migration. The cloud upgrade
  Skill checks each node before installing configuration.

## Upgrade And Data Impact

[Run the login preflight](../docs/community/README.md#login-compatibility-before-an-upgrade)
while the old instance is available. The site can continue to use HTTP.
Existing OIDC token and JWKS endpoints must use HTTPS. Confirm DNS and certificate
trust. For verified private or proxied destinations, configure exact target hosts
in `AUTOWONDER_FEDERATION_ALLOWED_ENDPOINT_HOSTS`. Never disable TLS validation.
Review LDAP and AD directory settings separately. Repackage YAML with Java
object tags as plain data before re-upload.

Keep the original database and master key. Test a local administrator password
in another session and verify the original SSO account and permissions before
switching traffic. The preflight checks configuration and credential structure.
It cannot verify a person's password or availability of the identity provider.
See [login recovery](../docs/enterprise-identity-operations.md) for the
audited procedure when ordinary password login has been disabled.

## DDL/DML/Migration Impact

No DDL/DML change from 1.5.1. No password, role, identity binding or login
policy is rewritten by preflight. When upgrading from 1.4.1, first review the
[1.5.0 migration list](release_v1.5.0_20261220.md#ddldmlmigration-impact).
Apply V131 through V170 once, in order. Do not re-import the full schema.

## Configuration and deployment

Set `AUTOWONDER_VERSION=1.5.2` in deployments with an explicit version override.
The Legacy recommendation remains 0.3.63. Check any explicit
`AUTOWONDER_NEW_RUNTIME_RECOMMENDED_VERSION` override before rollout.
Use the new image and upgrade scripts together. Preflight requires an accessible
MySQL service. Both the JVM and the migration client must reach the same
database. For independent containers or JAR deployments, run the standalone
check explicitly. No new dependencies or feature flags are required.

## Risks and rollback

An incompatible endpoint or missing recovery administrator blocks the upgrade.
Resolve it on the old deployment first. Retain backups of application data,
keys, configuration and the previous image. If an upgrade fails, stop writes
and restore a consistent set. Rolling back to 1.5.1 also removes this patch's
security protections.

## Verification and publication

The release checks cover the upgrade from 1.4.1, administrator recovery,
runtime task delivery, mail and workflow behavior. Check the
[release pull requests](https://github.com/aliyun/alibabacloud-autowonder/pulls?q=is%3Apr+%221.5.2%22)
for acceptance results and environment limitations before rollout.
