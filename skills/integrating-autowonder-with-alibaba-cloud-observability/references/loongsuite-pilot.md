# LoongSuite Pilot for AutoWonder Qoder CLI

Use this guide directly on the executor. The online manuals are optional.
The installer still needs its release packages, and trace export needs a
reachable CMS endpoint.

## Reporting settings

Use the **AI Coding Agent** integration in the target CloudMonitor 2.0
workspace under **接入中心**. Reuse its provisioned settings if available.
Choose the network reachable from the executor. The generated command contains
three values for the [Pilot configuration](#pilot-configuration).

| CMS value | Linux or macOS | Windows | JSON field |
| --- | --- | --- | --- |
| Trace Endpoint (full URL) | `--cms-endpoint` | `-CmsEndpoint` | `cms.endpoint` |
| Trace Workspace | `--cms-workspace` | `-CmsWorkspace` | `cms.workspace` |
| Trace LicenseKey | `--cms-license-key` | `-CmsLicenseKey` | `cms.licenseKey` |

Keep the URL intact, including its path. Use the control plane's CMS workspace
for linked traces. Transfer the key directly into protected configuration.
Never paste the generated command or key into chat, logs, Git or shell history.

## Install on a host

Use the account, home directory and any `QODER_CONFIG_DIR` used to run Qoder CLI.
Make sure Qoder is installed and its settings directory is writable. If Pilot
already serves other agents, keep their hooks and reporting settings. Check
the Qoder hook before installing anything.

These examples install only the Qoder integration on a fresh, trace-only
executor. They leave the LicenseKey out of the command line. Configure the
destination below before running tasks.

**Linux or macOS** (Bash)

```bash
(
  set -eu
  dir=$(mktemp -d "${TMPDIR:-/tmp}/pilot.XXXXXXXX")
  trap 'rm -f "$dir/installer.sh" && rmdir "$dir"' EXIT
  base=https://aliyun-observability-release-cn-shanghai.oss-cn-shanghai.aliyuncs.com/loongsuite-pilot
  curl -fsSL "$base/installer.sh" -o "$dir/installer.sh"
  bash "$dir/installer.sh" install --agents qoder --collect-log false --collect-trace true
)
```

**Windows** (PowerShell 5.1 or later)

```powershell
$base = 'https://aliyun-observability-release-cn-shanghai.oss-cn-shanghai.aliyuncs.com/loongsuite-pilot'
$scriptPath = Join-Path $env:TEMP ("pilot-" + [guid]::NewGuid() + ".ps1")
try {
    Invoke-WebRequest -UseBasicParsing -Uri "$base/installer.ps1" -OutFile $scriptPath -ErrorAction Stop
    & $scriptPath install -Agents qoder -CollectLog false -CollectTrace true
} finally {
    Remove-Item -LiteralPath $scriptPath -ErrorAction SilentlyContinue
}
```

The host installer starts Pilot. Reopen the terminal if the command is missing
from `PATH`. If the managed Node.js runtime is unavailable, supply npm and a
Node.js runtime able to load `node:sqlite`.

## Pilot configuration

Merge this example into the running user's `~/.loongsuite-pilot/config.json`
(Windows `%USERPROFILE%\.loongsuite-pilot\config.json`). Substitute the three
CMS values, keep the file private and use a service prefix distinct from the
control plane. The log switch and service prefix apply to the whole collector.
Preserve existing shared settings and resolve conflicting destinations before
changing them.

```json
{
  "collectLog": false,
  "collectTrace": true,
  "cms": {
    "endpoint": "<TRACE_ENDPOINT>",
    "workspace": "<WORKSPACE>",
    "licenseKey": "<TRACE_LICENSE_KEY>"
  },
  "serviceNamePrefix": "autowonder-executor",
  "upstreamLink": { "enabled": true },
  "agents": { "qoder": { "captureMessageContent": false } },
  "otlpTrace": { "captureMessageContent": false, "debug": false }
}
```

Apply host changes with `loongsuite-pilot restart`. Start a new Qoder CLI
process so it loads the hooks.

## Containers and Kubernetes

For an executor image, install Qoder first. Use the Linux installer above
with `install --mode container --agents qoder --version "$PILOT_VERSION"`
in place of the host arguments. Set `PILOT_VERSION` to the chosen release.
Mount the configuration read-only at runtime, for example from a Kubernetes
Secret, and set `AGENT_DATA_COLLECTION_CONFIG=/etc/loongsuite-pilot/config.json`
to the mounted path. Keep credentials out of image layers.

Use the absolute path to the installed `~/.loongsuite-pilot/entrypoint.sh` as
the entrypoint and pass the original executor command as its arguments.
If Qoder settings are generated at startup, run
`loongsuite-pilot hook install --agents qoder` after rendering them and before
launching Qoder.

## Check the integration

- Check host service state with `loongsuite-pilot status` and registration
  with `loongsuite-pilot hook status --agents qoder --json`. If the hook is
  missing, check the Qoder user and config directory, then install the hook
  with `loongsuite-pilot hook install --agents qoder`.
- If asked to verify ingestion, look for a new trace from normal task traffic
  in the selected workspace. Hook registration alone cannot confirm delivery.
- If traces appear separately, check `upstreamLink.enabled` and per-dispatch
  `TRACEPARENT`. AutoWonder Runtime forwards it with
  `LOONGSUITE_PILOT_SPAN_ATTRIBUTES` via `AGENT_ENVIRONMENT_VARIABLES_V1`.
  Never set either globally. JSON task attributes require support in both
  the collector and its Qoder hooks.

## Upstream references

Checked 2026-12-15 against the [CloudMonitor guide](https://help.aliyun.com/zh/cms/cloudmonitor-2-0/ai-application-access-ai-coding-agent/)
and [Pilot installer documentation](https://github.com/alibaba/loongsuite-pilot/blob/main/docs/zh-CN/installation.md).
[Upstream change #771](https://github.com/alibaba/loongsuite-pilot/pull/771)
describes JSON task attributes. Check support in the installed release.
