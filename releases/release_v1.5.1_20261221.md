# AutoWonder Community 1.5.1

Prepared December 21, 2026. This update makes Managed Runtime's QCA support
available directly in the Community web interface. The previous and current
upstream baseline is `ed86296ffdce0b913c3e4a57560ed50419644569`.

## Create Qoder Cloud Agents from a runtime instance

Community 1.5.0 introduced Managed Runtime and support for Qoder Cloud Agents
(QCA) through the runtime API. **1.5.1 brings QCA creation to the Community
web interface.** Open an online runtime instance, choose **Create execution
agent** and select **Qoder Cloud Agent (QCA)**. Configure the service, token,
model, optional environment and concurrency limit, then track the binding's
status on the instance.

To enter a QCA token, open AutoWonder over HTTPS or on localhost in a browser
with Web Crypto support. This requirement only applies to QCA creation in the
web interface. It does not change how users sign in.

Managed Runtime provisions an isolated cloud agent, environment and session
for each task and releases them when the task ends. Execution capacity scales
with demand up to the configured concurrency limit. This reduces local
deployment and maintenance work. See the [setup guide](../docs/community/README.md#managed-runtime-and-qca).

## Fixes and Community adaptations

- Close the runtime configuration dialog and confirm successful saves when
  editing a binding’s model or concurrency limit.
- Keep both local clients available. Traditional executor creation, workspace
  permissions and the requirement for an online runtime are unchanged.

## Upgrade And Data Impact

None — backward-compatible with previous release. Update the application
and refresh the browser. To create a QCA binding, use a workspace administrator
account. On remote HTTP pages the QCA option remains visible, but token entry
and submission are disabled. Existing sign-in settings are unchanged.

## DDL/DML/Migration Impact

No DDL/DML change from 1.5.0. No manual data changes are required. If you
are upgrading from 1.4.1, follow the [1.5.0 migration instructions](release_v1.5.0_20261220.md#ddldmlmigration-impact)
and apply V131 through V170 once, in order.

## Configuration and deployment

Set `AUTOWONDER_VERSION=1.5.1` if you override the version. Keep your
existing encryption key. No new dependencies or configuration keys are
required. Confirm QCA account permissions, available quota and network access
before dispatching tasks.

## Risks and rollback

Cloud tasks can incur charges. Set a concurrency limit appropriate for your
quota. Before rolling back, drain running tasks and back up data, keys and
configuration. Redeploy 1.5.0 with the same database and keys. Existing
bindings persist, but the 1.5.0 web interface lacks the QCA creation option.

## Verification and publication

Targeted browser checks covered client selection, configuration, status
refresh, saving changes and token protection using synthetic responses.
The [1.5.1 pull request](https://github.com/aliyun/alibabacloud-autowonder/pulls?q=is%3Apr+%221.5.1%22)
tracks final Community verification and its limits. Cloud execution depends
on the configured QCA service and account.
