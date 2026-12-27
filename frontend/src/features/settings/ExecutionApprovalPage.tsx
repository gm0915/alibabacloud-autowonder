import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Alert, Button, Card, Checkbox, Input, InputNumber, Select, Tag } from 'antd';
import { i18n } from '@/shared/i18n';
import {
  approvalApi,
  type ApprovalPolicy,
  type ApprovalPolicyBody,
  type ApprovalPolicyValidation,
  type WorkspaceMemberOption,
} from '@/features/discussion/api';
import './ExecutionApprovalPage.css';
import { approvalRuleLabel } from '@/features/discussion/discussionLabels';

type ModuleDraft = {
  moduleKey: string;
  name: string;
  scopeText: string;
  includeExamples?: string;
  excludeExamples?: string;
};

type GroupDraft = {
  groupKey: string;
  ruleType: string;
  threshold: number;
  requiredUserId: number | null;
  fallbackGroup: boolean;
  protectedGroup: boolean;
  memberIds: number[];
};

const DEFAULT_GROUPS: GroupDraft[] = [
  {
    groupKey: 'MODULE:auth',
    ruleType: 'ANY',
    threshold: 1,
    requiredUserId: null,
    fallbackGroup: false,
    protectedGroup: false,
    memberIds: [],
  },
  {
    groupKey: 'FALLBACK',
    ruleType: 'ANY',
    threshold: 1,
    requiredUserId: null,
    fallbackGroup: true,
    protectedGroup: false,
    memberIds: [],
  },
];

function memberLabel(member: WorkspaceMemberOption): string {
  return member.nickname || member.username || String(member.userId);
}

export function ExecutionApprovalPage() {
  const { t } = useTranslation('discussion');
  const defaultModules = (): ModuleDraft[] => [{
    moduleKey: 'auth', name: i18n.t('discussion:policyForm.defaultModuleName'), scopeText: i18n.t('discussion:policyForm.defaultModuleScope'),
  }];
  const moduleDraftTouched = useRef(false);
  const [policy, setPolicy] = useState<ApprovalPolicy | null>(null);
  const [modules, setModules] = useState<ModuleDraft[]>(defaultModules);
  const [groups, setGroups] = useState<GroupDraft[]>(DEFAULT_GROUPS);
  const [reason, setReason] = useState('');
  const [members, setMembers] = useState<WorkspaceMemberOption[]>([]);
  const [validation, setValidation] = useState<ApprovalPolicyValidation | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [saved, setSaved] = useState(false);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    if (!policy && !moduleDraftTouched.current) setModules(defaultModules());
  }, [t, policy]);

  const editModules = (next: ModuleDraft[]) => {
    moduleDraftTouched.current = true;
    setModules(next);
  };

  const applyPolicy = (current: ApprovalPolicy | null) => {
    moduleDraftTouched.current = false;
    setPolicy(current);
    setReason(current?.reason ?? '');
    setModules(
      current
        ? current.modules.map((module) => ({
            moduleKey: module.moduleKey,
            name: module.name,
            scopeText: module.scopeText,
            includeExamples: module.includeExamples ?? undefined,
            excludeExamples: module.excludeExamples ?? undefined,
          }))
        : defaultModules(),
    );
    setGroups(
      current
        ? current.groups.map((group) => ({
            groupKey: group.groupKey,
            ruleType: group.ruleType,
            threshold: group.threshold,
            requiredUserId: group.requiredUserId,
            fallbackGroup: group.fallbackGroup,
            protectedGroup: group.protectedGroup,
            memberIds: group.memberIds,
          }))
        : DEFAULT_GROUPS,
    );
  };

  const loadPolicy = async () => {
    try {
      const current = await approvalApi.policy();
      applyPolicy(current);
      setError(null);
    } catch { setError(t('policyForm.loadFailed')); }
  };

  useEffect(() => {
    let alive = true;
    Promise.all([approvalApi.policy(), approvalApi.workspaceMembers()])
      .then(([current, workspaceMembers]) => {
        if (!alive) {
          return;
        }
        applyPolicy(current);
        setMembers(workspaceMembers ?? []);
      })
      .catch(() => {
        if (alive) {
          setError(t('policyForm.loadFailed'));
        }
      });
    return () => {
      alive = false;
    };
  }, []);

  const body = (): ApprovalPolicyBody => ({
    reason,
    modules,
    groups: groups.map((group) => ({ ...group, requiredUserId: group.requiredUserId ?? null })),
  });

  const runValidation = async (): Promise<ApprovalPolicyValidation | null> => {
    try {
      const result = await approvalApi.validatePolicy(body());
      setValidation(result);
      return result;
    } catch {
      setError(t('policyForm.validateFailed'));
      return null;
    }
  };

  const publish = async () => {
    setError(null);
    setSaved(false);
    const check = await runValidation();
    if (!check?.valid) {
      return;
    }
    setBusy(true);
    try {
      const published = await approvalApi.publishPolicy(body());
      applyPolicy(published);
      setValidation(null);
      setSaved(true);
    } catch {
      setError(t('policyForm.publishFailed'));
    } finally {
      setBusy(false);
    }
  };

  const memberOptions = members.map((member) => ({ value: member.userId, label: memberLabel(member) }));
  const diff = t('policyForm.diffSummary', {
    modules: `${policy?.modules.length ?? 0}→${modules.length}`,
    groups: `${policy?.groups.length ?? 0}→${groups.length}`,
  });
  const nameFor = (id: number) => {
    const member = members.find((item) => item.userId === id);
    return member ? memberLabel(member) : t('memberLabel', { id });
  };
  const ruleName = (rule: string) => approvalRuleLabel(rule, t);
  const moduleText = (module: ModuleDraft) => [
    `${t('policyForm.moduleName')}: ${module.name}`,
    `${t('policyForm.scope')}: ${module.scopeText}`,
    `${t('policyForm.includeExamples')}: ${module.includeExamples ?? ''}`,
    `${t('policyForm.excludeExamples')}: ${module.excludeExamples ?? ''}`,
  ].join('\n');
  const groupText = (group: GroupDraft) => [
    `${t('policyForm.ruleType')}: ${ruleName(group.ruleType)}`,
    `${t('policyForm.threshold')}: ${group.threshold}`,
    `${t('policyForm.members')}: ${group.memberIds.map(nameFor).join(', ')}`,
    `${t('policyForm.requiredUser')}: ${group.requiredUserId ? nameFor(group.requiredUserId) : t('policyForm.none')}`,
    `${t('policyForm.fallback')}: ${group.fallbackGroup ? t('policyForm.yes') : t('policyForm.no')}`,
    `${t('policyForm.protected')}: ${group.protectedGroup ? t('policyForm.yes') : t('policyForm.no')}`,
  ].join('\n');
  const changes: { key: string; label: string; before: string; after: string }[] = [];
  for (const key of new Set([...(policy?.modules ?? []).map((item) => item.moduleKey), ...modules.map((item) => item.moduleKey)])) {
    const before = policy?.modules.find((item) => item.moduleKey === key);
    const after = modules.find((item) => item.moduleKey === key);
    const beforeText = before ? moduleText(before as ModuleDraft) : t('policyForm.absent');
    const afterText = after ? moduleText(after) : t('policyForm.absent');
    if (beforeText !== afterText) changes.push({ key: `module:${key}`, label: t('policyForm.moduleChange', { key }), before: beforeText, after: afterText });
  }
  for (const key of new Set([...(policy?.groups ?? []).map((item) => item.groupKey), ...groups.map((item) => item.groupKey)])) {
    const before = policy?.groups.find((item) => item.groupKey === key);
    const after = groups.find((item) => item.groupKey === key);
    const beforeText = before ? groupText(before) : t('policyForm.absent');
    const afterText = after ? groupText(after) : t('policyForm.absent');
    if (beforeText !== afterText) changes.push({ key: `group:${key}`, label: t('policyForm.groupChange', { key }), before: beforeText, after: afterText });
  }
  if ((policy?.reason ?? '') !== reason) changes.push({ key: 'reason', label: t('policyForm.reason'),
    before: policy?.reason || t('policyForm.none'), after: reason || t('policyForm.none') });

  return (
    <div className="execution-approval-page">
      <Card title={t('policyForm.title')}>
        <p className="execution-approval-hint">{t('policyForm.description')}</p>
        <div className="execution-approval-status">
          {policy ? (
            <Tag color="blue">{t('approval.policyVersion', { version: policy.version })}</Tag>
          ) : (
            <Tag>{t('approval.noPolicy')}</Tag>
          )}
          {policy && !policy.chief.ready ? <Tag color="orange">{t('chiefNotReady')}</Tag> : null}
          <Tag>{diff}</Tag>
        </div>
        {error ? <Alert type="error" showIcon message={error} /> : null}
        {saved ? <Alert type="success" showIcon message={t('policyForm.published')} /> : null}

        <label className="execution-approval-field">
          <span>{t('policyForm.reason')}</span>
          <Input value={reason} onChange={(event) => setReason(event.target.value)} />
        </label>

        <h3>{t('policyForm.modules')}</h3>
        {modules.map((module, index) => (
          <div key={index} className="execution-approval-row">
            <Input
              value={module.moduleKey}
              placeholder={t('policyForm.moduleKey')}
              onChange={(event) => editModules(replaceAt(modules, index, { ...module, moduleKey: event.target.value }))}
            />
            <Input
              value={module.name}
              placeholder={t('policyForm.moduleName')}
              onChange={(event) => editModules(replaceAt(modules, index, { ...module, name: event.target.value }))}
            />
            <Input
              value={module.scopeText}
              placeholder={t('policyForm.scope')}
              onChange={(event) => editModules(replaceAt(modules, index, { ...module, scopeText: event.target.value }))}
            />
            <Input
              value={module.includeExamples ?? ''}
              placeholder={t('policyForm.includeExamples')}
              onChange={(event) => editModules(replaceAt(modules, index, { ...module, includeExamples: event.target.value }))}
            />
            <Input
              value={module.excludeExamples ?? ''}
              placeholder={t('policyForm.excludeExamples')}
              onChange={(event) => editModules(replaceAt(modules, index, { ...module, excludeExamples: event.target.value }))}
            />
            <Button danger size="small" onClick={() => editModules(modules.filter((_, i) => i !== index))}>
              {t('policyForm.remove')}
            </Button>
          </div>
        ))}
        <Button
          size="small"
          onClick={() =>
            editModules([
              ...modules,
              { moduleKey: '', name: '', scopeText: '', includeExamples: undefined, excludeExamples: undefined },
            ])
          }
        >
          {t('policyForm.addModule')}
        </Button>

        <h3>{t('policyForm.groups')}</h3>
        {groups.map((group, index) => (
          <div key={index} className="execution-approval-row">
            <Input
              value={group.groupKey}
              placeholder={t('policyForm.groupKey')}
              onChange={(event) => setGroups(replaceAt(groups, index, { ...group, groupKey: event.target.value }))}
            />
            <Select
              value={group.ruleType}
              options={['ANY', 'N_OF_M', 'ALL'].map((value) => ({ value, label: ruleName(value) }))}
              onChange={(value) => setGroups(replaceAt(groups, index, { ...group, ruleType: value }))}
            />
            <InputNumber
              min={1}
              value={group.threshold}
              onChange={(value) => setGroups(replaceAt(groups, index, { ...group, threshold: value ?? 1 }))}
            />
            <Select
              allowClear
              value={group.requiredUserId ?? undefined}
              placeholder={t('policyForm.requiredUser')}
              options={memberOptions}
              onChange={(value) => setGroups(replaceAt(groups, index, { ...group, requiredUserId: value ?? null }))}
            />
            <Select
              mode="multiple"
              value={group.memberIds}
              placeholder={t('policyForm.members')}
              options={memberOptions}
              onChange={(value) => setGroups(replaceAt(groups, index, { ...group, memberIds: value }))}
            />
            <Checkbox
              checked={group.fallbackGroup}
              onChange={(event) => setGroups(replaceAt(groups, index, { ...group, fallbackGroup: event.target.checked }))}
            >
              {t('policyForm.fallback')}
            </Checkbox>
            <Checkbox
              checked={group.protectedGroup}
              onChange={(event) => setGroups(replaceAt(groups, index, { ...group, protectedGroup: event.target.checked }))}
            >
              {t('policyForm.protected')}
            </Checkbox>
            <Button danger size="small" onClick={() => setGroups(groups.filter((_, i) => i !== index))}>
              {t('policyForm.remove')}
            </Button>
          </div>
        ))}
        <Button
          size="small"
          onClick={() =>
            setGroups([
              ...groups,
              {
                groupKey: '',
                ruleType: 'ANY',
                threshold: 1,
                requiredUserId: null,
                fallbackGroup: false,
                protectedGroup: false,
                memberIds: [],
              },
            ])
          }
        >
          {t('policyForm.addGroup')}
        </Button>

        <section className="execution-approval-diff" aria-label={t('policyForm.diffTitle')}>
          <h3>{t('policyForm.diffTitle')}</h3>
          {changes.length ? <table>
            <thead><tr><th>{t('policyForm.changedItem')}</th><th>{t('policyForm.before')}</th><th>{t('policyForm.after')}</th></tr></thead>
            <tbody>{changes.map((change) => <tr key={change.key}>
              <th scope="row">{change.label}</th><td><pre>{change.before}</pre></td><td><pre>{change.after}</pre></td>
            </tr>)}</tbody>
          </table> : <p>{t('policyForm.noChanges')}</p>}
        </section>

        {validation ? (
          <Alert
            type={validation.valid ? 'success' : 'error'}
            showIcon
            message={validation.valid ? t('policyForm.validationPassed') : t('policyForm.validationFailed')}
            description={
              <ul>
                {validation.errors.map((message) => <li key={message}>{message}</li>)}
                {validation.uncoveredModules.length ? (
                  <li>{t('policyForm.uncoveredItems', { items: validation.uncoveredModules.join(',') })}</li>
                ) : null}
                {validation.orphanGroups.length ? (
                  <li>{t('policyForm.orphanItems', { items: validation.orphanGroups.join(',') })}</li>
                ) : null}
                {validation.invalidMemberIds.length ? (
                  <li>{t('policyForm.invalidMemberItems', { items: validation.invalidMemberIds.join(',') })}</li>
                ) : null}
              </ul>
            }
          />
        ) : null}

        <div className="execution-approval-actions">
          <Button onClick={() => void loadPolicy()}>{t('policyForm.reload')}</Button>
          <Button onClick={() => void runValidation()}>{t('policyForm.validate')}</Button>
          <Button type="primary" loading={busy} onClick={() => void publish()}>
            {t('policyForm.publish')}
          </Button>
        </div>
      </Card>
    </div>
  );
}

function replaceAt<T>(items: T[], index: number, value: T): T[] {
  return items.map((item, i) => (i === index ? value : item));
}
