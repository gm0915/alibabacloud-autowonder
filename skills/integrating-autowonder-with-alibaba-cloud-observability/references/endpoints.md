# CloudMonitor 2.0 reporting settings

Use the target workspace in the [CloudMonitor 2.0 console](https://cmsnext.console.aliyun.com/).
Open **接入中心** and choose the integration for the process that sends traces.

| Integration | Values to use |
| --- | --- |
| [Java 应用监控 → 手动安装](https://help.aliyun.com/zh/cms/cloudmonitor-2-0/manually-install-agent-for-java-applications) | Use the workspace name, its region ID and its Java LicenseKey. The agent resolves the collector from these settings and the JVM's network strategy. |
| [AI Coding Agent](loongsuite-pilot.md#reporting-settings) | Select the executor's OS and network. Use the generated Trace Endpoint, Trace Workspace and Trace LicenseKey together. Copy the complete Trace Endpoint unchanged. |

Choose the private route where reachable and an approved public route otherwise.
The CMS region can differ from the host region. A Java collector domain alone
is insufficient for Pilot. Keep LicenseKeys in protected runtime settings and
out of chat, logs, shell history and Git.

## Optional CLI lookup for Java

On the operator host, set `PROFILE` to the authorized Alibaba Cloud CLI profile.
Use a Bash session with jq, no conflicting credential overrides and CLI debug
output disabled. Skip listing if the workspace and region are known.

```bash
set +x
set -euo pipefail
aliyun --profile "${PROFILE:?}" cms2 workspace list -o json |
  jq -e 'select(.success == true) | .data |
    {workspaces: [.workspaces[] | {workspaceName, regionId}], nextToken}'
```

Follow pagination with `--next-token "$NEXT_TOKEN"` as needed. Set `WORKSPACE`
and `CMS_REGION` from the selected row's `workspaceName` and `regionId`.
With `cms:GetServiceObservability`, query the routing details.

```bash
set +x
set -euo pipefail
aliyun --profile "${PROFILE:?}" cms2 apm configuration get \
  --workspace "${WORKSPACE:?}" --region "${CMS_REGION:?}" -o json |
  jq -e 'select(.success == true) | .data | {workspace, regionId, status,
    endpoints: (.entryPointInfo | {privateDomain, publicDomain})}'
```

Confirm the workspace, region and `Running` status. The unfiltered response
contains a secret. At installation, pass `data.entryPointInfo.authToken`
directly to the protected `ARMS_LICENSE_KEY` setting without displaying it.
