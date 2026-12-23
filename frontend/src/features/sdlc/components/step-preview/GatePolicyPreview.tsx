import { useMemo } from 'react';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { listMembers } from '@/features/settings/api';
import { PreviewCard } from './PreviewCard';
import { buildPolicyPreview, formatApproverNames, type PolicyRuleVM } from './stepPreviewModel';

const META_SEPARATOR = ' · ';
const KEY_COLON = ':';

export interface GatePolicyPreviewProps {
  policyRaw: string;
}

export function GatePolicyPreview({ policyRaw }: GatePolicyPreviewProps) {
  const { t } = useTranslation('sdlc');
  const vm = buildPolicyPreview(policyRaw);
  const needsMembers = !vm.invalid
    && vm.rules.some(rule => rule.key === 'approval' && rule.approval.userIds.length > 0);
  const { data: members = [] } = useQuery({
    queryKey: ['workspace-members'],
    queryFn: listMembers,
    enabled: needsMembers,
  });
  const memberNameById = useMemo(() => {
    const map = new Map<number, string>();
    for (const member of members) map.set(member.userId, member.nickname || member.username);
    return map;
  }, [members]);

  if (vm.invalid) {
    return (
      <PreviewCard title={t('fields.policy')} sum={t('list.unparsableSum')}>
        <pre className="aw-sp-raw">{policyRaw}</pre>
        <div className="aw-sp-fallback">{t('list.unparsableHint')}</div>
      </PreviewCard>
    );
  }

  if (vm.count === 0) {
    return (
      <PreviewCard title={t('fields.policy')}>
        <div className="aw-sp-empty">{t('list.noRuleEnabled')}</div>
      </PreviewCard>
    );
  }

  const renderRule = (rule: PolicyRuleVM) => {
    if (rule.key === 'artifacts') {
      return (
        <div className="aw-sp-rule" key="artifacts">
          <div className="aw-sp-rule-title">{t('stepEditor.rules.artifacts.title')}</div>
          {rule.artifacts.length > 0 && (
            <div className="aw-sp-pol-v">
              {rule.artifacts.map((path, index) => (
                <span className="aw-sp-path" key={`${index}-${path}`} title={path}>{path}</span>
              ))}
            </div>
          )}
        </div>
      );
    }
    if (rule.key === 'commands') {
      return (
        <div className="aw-sp-rule" key="commands">
          <div className="aw-sp-rule-title">{t('stepEditor.rules.commands.title')}</div>
          {rule.commands.map((command, index) => {
            const meta: string[] = [];
            if (command.timeoutSeconds !== undefined) {
              meta.push(t('list.cmdTimeout', { seconds: command.timeoutSeconds }));
            }
            if (command.whenChecklistItem !== undefined) {
              meta.push(t('list.cmdSkipWhen', { id: command.whenChecklistItem }));
            }
            return (
              <div className="aw-sp-pol-v" key={index}>
                <span className="aw-sp-cmd">{command.command}</span>
                {meta.length > 0 && <span className="aw-sp-meta">{meta.join(META_SEPARATOR)}</span>}
              </div>
            );
          })}
        </div>
      );
    }
    if (rule.key === 'git') {
      const parts: string[] = [];
      if (rule.git.scope === 'CHANGED') parts.push(t('stepEditor.rules.git.scopeChanged'));
      else parts.push(t('list.gitReposCount', { count: rule.git.repoCount }));
      parts.push(t(`stepEditor.rules.git.branch.${rule.git.branch}`));
      if (rule.git.branchPattern) parts.push(t('list.gitBranchPattern', { pattern: rule.git.branchPattern }));
      if (rule.git.requireRemoteHead) parts.push(t('list.gitRemoteRequired'));
      return (
        <div className="aw-sp-rule" key="git">
          <div className="aw-sp-rule-title">{t('stepEditor.rules.git.title')}</div>
          <div className="aw-sp-pol-v">{parts.join(META_SEPARATOR)}</div>
        </div>
      );
    }
    if (rule.key === 'approval') {
      return (
        <div className="aw-sp-rule" key="approval">
          <div className="aw-sp-rule-title">{t('stepEditor.rules.approval.title')}</div>
          <div className="aw-sp-pol-v">
            {t('list.approverList', { names: formatApproverNames(rule.approval, memberNameById, t) })}
          </div>
        </div>
      );
    }
    return (
      <div className="aw-sp-rule" key="ask">
        <div className="aw-sp-rule-title">{t('stepEditor.rules.ask.title')}</div>
      </div>
    );
  };

  return (
    <PreviewCard title={t('fields.policy')} sum={t('list.policyCount', { count: vm.count })}>
      {vm.rules.map(renderRule)}
      {vm.extra.length > 0 && (
        <div className={vm.rules.length > 0 ? 'aw-sp-keep-lines aw-sp-keep-lines--sep' : 'aw-sp-keep-lines'}>
          {vm.extra.map(entry => (
            <div className="aw-sp-keep-line" key={entry.key}>
              <span className="aw-sp-keep-k">{entry.key + KEY_COLON}</span>
              <span className="aw-sp-keep-v">{entry.value}</span>
            </div>
          ))}
        </div>
      )}
    </PreviewCard>
  );
}
