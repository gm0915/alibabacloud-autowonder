# AutoWonder Community 1.5.0

Prepared December 20, 2026. This minor release adds managed execution, enterprise
identity, collaboration and delivery controls to 1.4.1. The previous synchronized
source was `40f5879c5c0bebf2762859ff3b287a86a7121603`. Candidate source
`ed86296ffdce0b913c3e4a57560ed50419644569` is frozen for this review.

## Features and fixes

- Manage runtime instances, installation, upgrades and recovery separately from
  Legacy executors. Track delivery attempts, execution ownership and approvals.
- Inspect SDLC versions, reuse earlier definitions, prepare initial squad plans
  and use quick decisions and execution alerts on work items.
- Configure enterprise login and directory synchronization, Feishu long
  connections, WeCom bots and shared channel subscriptions.
- Review and publish design work, preview documents, use the work item MCP
  endpoint and download the configuration guide.
- Improve board navigation, mobile layouts and task history. The blue default
  theme applies to new installations and untouched seed settings.

## Community adaptations

Public dependencies and inline encrypted credentials replace internal services.
The Community executor creation UI stays limited to Qoder CLI variants.
The optional existing Aone integration remains disabled by default. New bindings
encrypt credentials before storage. For installations that enabled the integration,
review [legacy credential rotation](../docs/community/runtime-configuration.md)
before re-enabling it. No internal login or private configuration is required.
Existing Community documentation, distribution layout and test harness are retained.

## Upgrade And Data Impact

For a fresh installation use [the complete schema](../docs/autowonder-schema.sql)
and the [Community guide](../docs/community/README.md). For an existing server,
drain workers and take a consistent backup of MySQL, deployment configuration,
keys and object references before upgrading. Keep the current encryption master
key. Apply the ordered migrations below before restarting. Do not import the fresh
schema over a live database. Check available space and schedule table and index
changes in a maintenance window.

Existing environment variables stay secret. Plain storage is an explicit choice
and allows value readback. Do not use it for credentials. Review identity
connections and bot subscriptions after upgrade. Changing a bot identity may
require confirming group bindings again. Approval grants without group provenance
become stale and require a new round.

## DDL/DML/Migration Impact

Upgrade from 1.4.1 in numeric order. Each file must run in a single database
session. Preserve migration history and check completed DDL before retrying.
Changes include expanded credential columns, runtime and identity records,
execution fences, SDLC history, approval rounds and new indexes. Data operations
include channel mode initialization, directory names, untouched theme defaults
and invalidation of untraceable approvals. Never overwrite custom brand settings.

- [V131__environment_variable_storage_type.sql](../docs/migration/V131__environment_variable_storage_type.sql)
- [V132__feishu_group_subscription_mode.sql](../docs/migration/V132__feishu_group_subscription_mode.sql)
- [V133__workitem_execution_alert.sql](../docs/migration/V133__workitem_execution_alert.sql)
- [V134__qca_binding_credentials.sql](../docs/migration/V134__qca_binding_credentials.sql)
- [V135__runtime_instance_foundation.sql](../docs/migration/V135__runtime_instance_foundation.sql)
- [V136__wecom_im_channel.sql](../docs/migration/V136__wecom_im_channel.sql)
- [V137__repo_cloud_access_token.sql](../docs/migration/V137__repo_cloud_access_token.sql)
- [V138__runtime_instance_control.sql](../docs/migration/V138__runtime_instance_control.sql)
- [V139__wecom_outbound_queue.sql](../docs/migration/V139__wecom_outbound_queue.sql)
- [V140__execution_authority.sql](../docs/migration/V140__execution_authority.sql)
- [V141__managed_external_operation_owner.sql](../docs/migration/V141__managed_external_operation_owner.sql)
- [V142__enterprise_sso_login_policy_and_directory.sql](../docs/migration/V142__enterprise_sso_login_policy_and_directory.sql)
- [V143__managed_memory_continuations.sql](../docs/migration/V143__managed_memory_continuations.sql)
- [V144__prd_design_publication.sql](../docs/migration/V144__prd_design_publication.sql)
- [V145__enterprise_email_projection.sql](../docs/migration/V145__enterprise_email_projection.sql)
- [V146__managed_result_origin.sql](../docs/migration/V146__managed_result_origin.sql)
- [V147__prd_comment_publication.sql](../docs/migration/V147__prd_comment_publication.sql)
- [V148__workitem_quick_decision.sql](../docs/migration/V148__workitem_quick_decision.sql)
- [V149__im_channel_robot_settings.sql](../docs/migration/V149__im_channel_robot_settings.sql)
- [V150__managed_requirement_reference_index.sql](../docs/migration/V150__managed_requirement_reference_index.sql)
- [V151__sdlc_version_history.sql](../docs/migration/V151__sdlc_version_history.sql)
- [V152__im_channel_explicit_saved_and_rebind.sql](../docs/migration/V152__im_channel_explicit_saved_and_rebind.sql)
- [V153__managed_debug_storage.sql](../docs/migration/V153__managed_debug_storage.sql)
- [V154__enterprise_identity_protocol_and_reset_generation.sql](../docs/migration/V154__enterprise_identity_protocol_and_reset_generation.sql)
- [V155__managed_conversation_receipt.sql](../docs/migration/V155__managed_conversation_receipt.sql)
- [V156__workspace_autopilot.sql](../docs/migration/V156__workspace_autopilot.sql)
- [V157__enterprise_directory_runtime.sql](../docs/migration/V157__enterprise_directory_runtime.sql)
- [V158__provider_binding_identity.sql](../docs/migration/V158__provider_binding_identity.sql)
- [V159__enterprise_identity_display_username.sql](../docs/migration/V159__enterprise_identity_display_username.sql)
- [V160__runtime_repair_release_lookup.sql](../docs/migration/V160__runtime_repair_release_lookup.sql)
- [V161__runtime_binding_request_identity.sql](../docs/migration/V161__runtime_binding_request_identity.sql)
- [V162__sdlc_version_source_parent.sql](../docs/migration/V162__sdlc_version_source_parent.sql)
- [V163__ai_session_biz_ref_version.sql](../docs/migration/V163__ai_session_biz_ref_version.sql)
- [V164__platform_branding_default_theme.sql](../docs/migration/V164__platform_branding_default_theme.sql)
- [V165__workitem_execution_approval_discussion.sql](../docs/migration/V165__workitem_execution_approval_discussion.sql)
- [V166__approval_round_and_chief_provenance.sql](../docs/migration/V166__approval_round_and_chief_provenance.sql)
- [V167__squad_initial_plan.sql](../docs/migration/V167__squad_initial_plan.sql)
- [V168__audit_log_query_indexes.sql](../docs/migration/V168__audit_log_query_indexes.sql)
- [V169__skill_display.sql](../docs/migration/V169__skill_display.sql)
- [V170__workitem_activity_launch.sql](../docs/migration/V170__workitem_activity_launch.sql)

## Configuration and deployment

Set the application version to `1.5.0`. Check the effective Legacy recommendation
(`0.3.63`) and Managed recommendation (`0.4.15`) separately. Review protected
environment overrides, registry access and update settings before restarting.
See [configuration](../docs/community/runtime-configuration.md),
[identity](../docs/enterprise-identity-operations.md) and
[optional STS signing](../docs/oss-presign-sts.md). Production storage continues
to require OSS. The supported server deployment target is Linux x86_64.

## Risks and rollback

A failed upgrade may leave partially applied MySQL DDL. Stop writes and inspect
schema history before resuming. To roll back, restore the pre-upgrade database,
matching 1.4.1 application, protected configuration and keys together. Reconcile
in-flight jobs and object writes before re-enabling workers. Confirm sign-in,
credential access, artifact downloads and delivery after recovery.

## Verification and publication

Candidate verification and independent reviews are PENDING at source freeze.
Consult evidence bound to the tested commit and tree for results. The isolated
MinIO path and local SLS protocol cannot certify live cloud credentials.
Internal MR and public PR are NOT_CREATED at freeze.
