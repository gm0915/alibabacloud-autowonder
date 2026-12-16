# Install and configure trace probes

## Control-plane JVM

Download [ArmsAgent.zip for `5.3.0-autowonder`](https://arms-apm-cn-beijing.oss-cn-beijing.aliyuncs.com/5.3.0-autowonder/ArmsAgent.zip).
Extract the full agent outside the application release tree. Keep the
`ArmsAgent/aliyun-java-agent.jar` symlink and its target readable by the service.
This build includes the AutoWonder module.

### Managed ECS

On **each** control-plane node, install the agent under `/opt/ArmsAgent`.
The deployment and upgrade skills replace and hash-check the main files
`/etc/autowonder/autowonder.env` and `/etc/systemd/system/autowonder.service`.
Do not edit either file. If a previous install patched them, migrate its
probe settings below and restore the approved originals before rollout.
Never adjust a checkpoint to match a manual edit.

1. Write `/etc/autowonder/observability.env` as `root:root`, mode `0600`.
   Substitute the [CMS settings](endpoints.md), using the same application
   name across replicas and `INTRANET` or `PUBLIC` for the reachable route.
   Deliver the file privately. Never put the key in command content or JVM flags.

   ```ini
   ARMS_APP_NAME=autowonder-control
   ARMS_REGION_ID=<CMS_REGION>
   ARMS_LICENSE_KEY=<JAVA_LICENSE_KEY>
   JAVA_TOOL_OPTIONS="-javaagent:/opt/ArmsAgent/aliyun-java-agent.jar -Dotel.instrumentation.autowonder.enabled=true -Darms.workspace=<WORKSPACE> -Dprofiler.network.strategy=<INTRANET_OR_PUBLIC> -Dapsara.apm.collector.secure_transport_enabled=true -Dapsara.apm.collector.force_use_one_endpoint=true"
   ```

   The example assumes empty `JAVA_TOOL_OPTIONS`. If the service already sets
   it, preserve its existing options and append the probe options once. Write
   the complete merged value here. systemd replaces earlier assignments and
   does not expand `$JAVA_TOOL_OPTIONS` inside an environment file. On reinstall,
   upgrade or rollback, rebuild from the target service settings excluding this
   drop-in. Keep a single ARMS agent and leave other JVM options intact.

2. Create `/etc/systemd/system/autowonder.service.d/90-observability.conf`
   (root-owned, mode `0644`), leaving other drop-ins intact.

   ```ini
   [Service]
   EnvironmentFile=/etc/autowonder/observability.env
   ```

3. Run `systemctl daemon-reload` and `systemctl restart autowonder.service`
   one node at a time. Wait for the node to pass the deployment health check
   before continuing. If startup fails, revert only this change, reload and
   restart before resuming.

Upgrades and rollbacks on the same host retain these files. They are outside
the release backup. Reapply them and the agent to new or replaced nodes
before serving traffic. To detach the probe, remove its drop-in first, reload
and restart before removing the protected file and agent.

### Other launchers

Persist the same variables in the workload's deployment configuration and
secret store. Mount the agent at the configured path on every replacement.

Task names and relation types are opt-in. Use
`-Dotel.instrumentation.autowonder.task-name-fallback=true` only when a name
cannot be resolved by ID. Use `-Dotel.instrumentation.autowonder.reference-types=true`
for explicit relationships.

## Qoder CLI

Use the [local LoongSuite Pilot guide](loongsuite-pilot.md) for installation,
CMS settings, Qoder hooks and trace checks on the executor.
