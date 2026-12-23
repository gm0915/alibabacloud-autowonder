import type { TFunction } from 'i18next';
import {
  parseChecklistJsonForEditor,
  parsePolicyJsonForEditor,
  type ApproversDraft,
  type ChecklistDraftItem,
  type GitBranch,
} from '../step-editor/stepEditorModel';

export type PreviewBadge = { kind: 'count'; count: number } | { kind: 'configured' };

export interface ChecklistPreviewVM {
  invalid: boolean;
  legacy: boolean;
  items: ChecklistDraftItem[];
  count: number;
  gateOn: boolean;
  badge: PreviewBadge;
}

export interface PreviewCommand {
  command: string;
  timeoutSeconds?: number;
  whenChecklistItem?: string;
}

export interface PreviewGit {
  scope: 'repositories' | 'CHANGED';
  repoCount: number;
  branch: GitBranch;
  branchPattern: string;
  requireRemoteHead: boolean;
}

export interface PreviewApproval {
  includeCreator: boolean;
  userIds: number[];
  identityTags: string[];
  isEmpty: boolean;
}

export type PolicyRuleVM =
  | { key: 'artifacts'; artifacts: string[] }
  | { key: 'commands'; commands: PreviewCommand[] }
  | { key: 'git'; git: PreviewGit }
  | { key: 'approval'; approval: PreviewApproval }
  | { key: 'ask' };

export interface PolicyExtraEntry {
  key: string;
  value: string;
}

export interface PolicyPreviewVM {
  invalid: boolean;
  rules: PolicyRuleVM[];
  extra: PolicyExtraEntry[];
  count: number;
  badge: PreviewBadge;
}

export function buildChecklistPreview(
  raw: string | null | undefined,
  gatePolicyRaw: string | null | undefined,
): ChecklistPreviewVM {
  const parsed = parseChecklistJsonForEditor(raw);
  const gate = parsePolicyJsonForEditor(gatePolicyRaw);
  const gateOn = !gate.invalid && gate.policy.checklistRequired;
  if (parsed.invalid) {
    return { invalid: true, legacy: false, items: [], count: 0, gateOn, badge: { kind: 'configured' } };
  }
  const legacy = parsed.warnings.some(warning => warning.code === 'legacyChecklist');
  const count = parsed.items.length;
  return {
    invalid: false,
    legacy,
    items: parsed.items,
    count,
    gateOn,
    badge: count > 0 ? { kind: 'count', count } : { kind: 'configured' },
  };
}

function formatExtraValue(value: unknown): string {
  return typeof value === 'string' ? value : JSON.stringify(value) as string;
}

function approvalPreview(approvers: ApproversDraft): PreviewApproval {
  return {
    includeCreator: approvers.includeCreator,
    userIds: approvers.userIds,
    identityTags: approvers.identityTags,
    isEmpty: !approvers.includeCreator && approvers.userIds.length === 0 && approvers.identityTags.length === 0,
  };
}

export function buildPolicyPreview(raw: string | null | undefined): PolicyPreviewVM {
  const parsed = parsePolicyJsonForEditor(raw);
  if (parsed.invalid) {
    return { invalid: true, rules: [], extra: [], count: 0, badge: { kind: 'configured' } };
  }
  const policy = parsed.policy;
  const rules: PolicyRuleVM[] = [];
  if (policy.artifactsEnabled) {
    rules.push({ key: 'artifacts', artifacts: [...policy.requiredArtifacts] });
  }
  if (policy.commandsEnabled) {
    rules.push({
      key: 'commands',
      commands: policy.verificationCommands.map(command => ({
        command: command.command,
        ...(command.timeout === '' ? {} : { timeoutSeconds: Number(command.timeout) }),
        ...(command.when ? { whenChecklistItem: command.when } : {}),
      })),
    });
  }
  if (policy.gitDeliveryEnabled) {
    rules.push({
      key: 'git',
      git: {
        scope: policy.git.scope,
        repoCount: policy.git.repositories.length,
        branch: policy.git.branch,
        branchPattern: policy.git.branchPattern,
        requireRemoteHead: policy.git.requireRemoteHead,
      },
    });
  }
  if (policy.humanApprovalRequired) {
    rules.push({ key: 'approval', approval: approvalPreview(policy.humanApprovers) });
  }
  if (policy.askWhenUnclear) {
    rules.push({ key: 'ask' });
  }
  const extra = Object.entries(policy.extra).map(([key, value]) => ({ key, value: formatExtraValue(value) }));
  const count = rules.length + extra.length;
  return {
    invalid: false,
    rules,
    extra,
    count,
    badge: count > 0 ? { kind: 'count', count } : { kind: 'configured' },
  };
}

export function formatApproverNames(
  approval: PreviewApproval,
  memberNameById: Map<number, string>,
  t: TFunction<'sdlc'>,
): string {
  if (approval.isEmpty) return t('list.approverDefaultCreator');
  const names = [
    ...approval.identityTags.map(tag => t('list.approverTag', { tag })),
    ...approval.userIds.map(userId => memberNameById.get(userId) ?? t('list.approverUser', { id: userId })),
    ...(approval.includeCreator ? [t('list.approverCreator')] : []),
  ];
  return names.join(' · ');
}
