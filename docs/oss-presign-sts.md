# Optional STS credentials for OSS presigned URLs

Community keeps STS presigning **off** by default. To enable it, configure the role below and set `OSS_PRESIGN_STS_ENABLED=true` in the protected deployment environment. To revert to direct OSS signing, set the flag to `false` and restart. S3/MinIO and local storage are unaffected.

```yaml
oss:
  enabled: true
  access-key-id: ${OSS_ACCESS_KEY_ID}
  access-key-secret: ${OSS_ACCESS_KEY_SECRET}
  endpoint: oss-cn-beijing-internal.aliyuncs.com
  public-endpoint: oss-cn-beijing.aliyuncs.com
  presign:
    sts:
      enabled: true
      role-arn: acs:ram::<account-id>:role/<presign-role>
      role-session-name: autowonder-presign
      duration-seconds: 7200
      endpoint: sts.aliyuncs.com
```

The environment overrides are `OSS_PRESIGN_STS_ENABLED`, `OSS_PRESIGN_STS_ROLE_ARN`, `OSS_PRESIGN_STS_ROLE_SESSION_NAME` (default `autowonder-presign`), `OSS_PRESIGN_STS_DURATION_SECONDS` (default `7200`) and `OSS_PRESIGN_STS_ENDPOINT` (default **global** `sts.aliyuncs.com`). The deployment must supply the source credentials in the example.

The server uses its configured `oss.access-key-id` and `oss.access-key-secret` to call AssumeRole. Permit that identity to assume the chosen role, and configure the role trust policy accordingly. Set the role's maximum session duration to at least **7200 seconds** when using the default duration. Grant the role `oss:GetObject` only for the bucket prefixes used by task packages, artifacts, skills, backups and other required downloads, and `oss:PutObject` for the debug upload prefixes in the configured artifact bucket (`debug/` and `managed-debug/stage/v1/`). Include any other directly presigned upload prefixes used by your deployment. Do not grant bucket-wide write access solely for debug uploads.

STS affects only URLs given to clients. Server-side put/get/exists/list/delete, including task-package uploads, continue using the configured source AK/SK and service endpoint. Existing URL lifetimes (600, 1200 and 3600 seconds) and HTTP response fields are preserved. Debug PUT signatures bind `Content-Type: application/gzip`, which both runtimes already send. Other PUT callers retain their existing Content-Type behavior.

Temporary credentials are cached and refreshed before they can no longer cover the entire requested URL lifetime plus a 60-second clock margin. Signing and credential rotation share a lock; only one refresh runs at a time. STS uses HTTPS, a 3-second connect timeout and 5-second read timeout, without automatic retries; failures are coalesced for 5 seconds. No per-URL STS call occurs while cached credentials suffice.

On shutdown, the storage bean closes its OSS clients and invokes the STS client's shutdown method. Core SDK 4.6.4 shares its Apache HTTP transport and connection pool across clients in the JVM; that pool remains alive for the JVM lifetime. It is not allocated on each credential refresh and must not be closed directly by this component, because other SDK clients may still use it.

If AssumeRole fails, returns malformed credentials, or grants too short a session, URL issuance fails. It never falls back to source-AK signing and never silently shortens the requested lifetime. Check the safe error code/request ID, role permissions, session duration and endpoint connectivity. Set `OSS_PRESIGN_STS_ENABLED=false` and **restart the service** to roll back; previously issued temporary URLs remain bounded by their original credential/URL expiration.

Do not log or paste signed URLs, security tokens or credentials into tickets. Local signing tests do not establish that a corporate proxy or network access policy has been bypassed; validate connectivity from the actual runtime environment separately.
