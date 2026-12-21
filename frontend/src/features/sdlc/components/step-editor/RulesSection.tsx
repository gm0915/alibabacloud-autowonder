import { useState } from 'react';
import type { Dispatch, SetStateAction } from 'react';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { listRepos } from '@/features/repo/api';
import { ApproverPicker } from './ApproverPicker';
import type {
  CommandDraft, GatePolicyDraft, GitBranch, GitDeliveryDraft, StepEditorState, ValidationIssue,
} from './stepEditorModel';

const REMOVE_ICON = '×';
const BRANCH_OPTIONS: GitBranch[] = ['CURRENT', 'SOURCE_DELIVERY', 'SOURCE_DELIVERY_OR_CURRENT'];
const TARGET_ARTIFACT_INPUT = 'artifactInput';
const TARGET_COMMAND_FIELDS = 'commandFields';
const TARGET_GIT_REPOS = 'gitRepoTags';
const CMD_TEXT = 'text' as const;
const CMD_TIMEOUT = 'timeout' as const;
const CMD_WHEN = 'when' as const;
const GIT_SCOPE_REPOSITORIES = 'repositories' as const;
const GIT_SCOPE_CHANGED = 'CHANGED' as const;

function commandTarget(kind: typeof CMD_TEXT | typeof CMD_TIMEOUT | typeof CMD_WHEN, index: number): string {
  return `cmd-${kind}-${index}`;
}

export interface RulesSectionProps {
  state: StepEditorState;
  setState: Dispatch<SetStateAction<StepEditorState>>;
  readOnly: boolean;
  jsonLocked: boolean;
  showErrors: boolean;
  errors: ValidationIssue[];
}

interface RuleToggleProps {
  checked: boolean;
  label: string;
  disabled: boolean;
  onToggle: () => void;
}

function RuleToggle({ checked, label, disabled, onToggle }: RuleToggleProps) {
  return (
    <button
      type="button"
      role="switch"
      className="se-toggle"
      aria-label={label}
      aria-checked={checked}
      disabled={disabled}
      onClick={onToggle}
    />
  );
}

export function RulesSection({ state, setState, readOnly, jsonLocked, showErrors, errors }: RulesSectionProps) {
  const { t } = useTranslation('sdlc');
  const locked = readOnly || jsonLocked;
  const policy = state.policy;
  const [artifactInput, setArtifactInput] = useState('');
  const [repoOpen, setRepoOpen] = useState(false);
  const [repoSearch, setRepoSearch] = useState('');

  const reposQuery = useQuery({
    queryKey: ['repos', 1, 100],
    queryFn: () => listRepos({ page: 1, size: 100 }),
    enabled: policy.gitDeliveryEnabled,
  });

  const patchPolicy = (patch: Partial<GatePolicyDraft>) => {
    setState(prev => ({ ...prev, policy: { ...prev.policy, ...patch } }));
  };

  const patchGit = (patch: Partial<GitDeliveryDraft>) => {
    setState(prev => ({ ...prev, policy: { ...prev.policy, git: { ...prev.policy.git, ...patch } } }));
  };

  const togglePolicy = (key: 'artifactsEnabled' | 'commandsEnabled' | 'gitDeliveryEnabled' | 'humanApprovalRequired' | 'askWhenUnclear') => {
    if (locked) return;
    setState(prev => ({ ...prev, policy: { ...prev.policy, [key]: !prev.policy[key] } }));
  };

  const patchCommand = (index: number, patch: Partial<CommandDraft>) => {
    setState(prev => ({
      ...prev,
      policy: {
        ...prev.policy,
        verificationCommands: prev.policy.verificationCommands.map((row, i) => (i === index ? { ...row, ...patch } : row)),
      },
    }));
  };

  const issueFor = (target: string) => (showErrors
    ? errors.find(error => error.section === 'rules' && error.target === target)
    : undefined);

  const renderError = (target: string) => {
    const issue = issueFor(target);
    if (!issue) return null;
    return (
      <div id={`se-error-${target}`} className="se-error" role="alert">
        {t(`stepEditor.errors.${issue.code}`, issue.params)}
      </div>
    );
  };

  const addArtifact = () => {
    if (locked) return;
    const value = artifactInput.trim();
    if (!value) return;
    if (!policy.requiredArtifacts.includes(value)) {
      patchPolicy({ requiredArtifacts: [...policy.requiredArtifacts, value] });
    }
    setArtifactInput('');
  };

  const removeArtifact = (index: number) => {
    if (locked) return;
    patchPolicy({ requiredArtifacts: policy.requiredArtifacts.filter((_, i) => i !== index) });
  };

  const addCommand = () => {
    if (locked) return;
    const nextIndex = policy.verificationCommands.length;
    patchPolicy({
      verificationCommands: [
        ...policy.verificationCommands,
        { command: '', argv: [], cwd: '', timeout: '', when: '', extra: {} },
      ],
    });
    const focus = () => {
      const el = document.getElementById(`se-cmd-text-${nextIndex}`) as HTMLElement | null;
      if (el) el.focus();
    };
    if (typeof window !== 'undefined' && typeof window.requestAnimationFrame === 'function') {
      window.requestAnimationFrame(focus);
    } else {
      setTimeout(focus, 0);
    }
  };

  const removeCommand = (index: number) => {
    if (locked) return;
    patchPolicy({ verificationCommands: policy.verificationCommands.filter((_, i) => i !== index) });
  };

  const checklistIds = state.checklist.map(item => item.id.trim()).filter(Boolean);
  const artifactIssue = issueFor('artifactInput');
  const repoIssue = issueFor('gitRepoTags');

  const repoData = reposQuery.data;
  const repoListNames = (repoData?.list ?? []).map(repo => repo.name);
  const selectedRepos = policy.git.repositories;
  const repoOptions = [...new Set([...repoListNames, ...selectedRepos])];
  const repoKeyword = repoSearch.trim().toLowerCase();
  const visibleRepos = repoKeyword
    ? repoOptions.filter(name => name.toLowerCase().includes(repoKeyword))
    : repoOptions;

  const toggleRepo = (name: string) => {
    if (locked) return;
    const next = selectedRepos.includes(name)
      ? selectedRepos.filter(item => item !== name)
      : [...selectedRepos, name];
    patchGit({ repositories: next });
  };

  const removeRepo = (name: string) => {
    if (locked) return;
    patchGit({ repositories: selectedRepos.filter(item => item !== name) });
  };

  return (
    <section className="se-section" id="se-section-rules" data-section="rules">
      <div className="se-section-head">
        <h2>{t('stepEditor.rules.title')}</h2>
      </div>
      <p className="se-section-note">{t('stepEditor.rules.note')}</p>

      <div className="se-pol-group">{t('stepEditor.rules.groupChecks')}</div>

      <div className="se-policy-row">
        <div className="se-rule-body">
          <div className="se-rule-title">{t('stepEditor.rules.artifacts.title')}</div>
          {policy.artifactsEnabled && (
            <div className="se-dependent">
              <div className="se-tags" id="se-artifactTags">
                {policy.requiredArtifacts.map((path, index) => (
                  <span key={`${path}-${index}`} className="se-chip se-chip--mono">
                    <span className="se-chip-value">{path}</span>
                    <button
                      type="button"
                      className="se-icon-btn"
                      aria-label={t('stepEditor.rules.artifacts.removeAria', { path })}
                      disabled={locked}
                      onClick={() => removeArtifact(index)}
                    >
                      {REMOVE_ICON}
                    </button>
                  </span>
                ))}
                <input
                  id="se-artifactInput"
                  className={`se-tags-input${artifactIssue ? ' se-invalid' : ''}`}
                  type="text"
                  aria-label={t('stepEditor.rules.artifacts.inputAria')}
                  placeholder={t('stepEditor.rules.artifacts.placeholder')}
                  aria-invalid={artifactIssue ? true : undefined}
                  aria-describedby={artifactIssue ? 'se-error-artifactInput' : undefined}
                  value={artifactInput}
                  disabled={locked}
                  onChange={event => setArtifactInput(event.target.value)}
                  onKeyDown={event => {
                    if (event.key !== 'Enter') return;
                    event.preventDefault();
                    addArtifact();
                  }}
                />
              </div>
              {renderError(TARGET_ARTIFACT_INPUT)}
              <p className="se-hint">{t('stepEditor.rules.artifacts.hint')}</p>
            </div>
          )}
        </div>
        <RuleToggle
          checked={policy.artifactsEnabled}
          label={t('stepEditor.rules.artifacts.title')}
          disabled={locked}
          onToggle={() => togglePolicy('artifactsEnabled')}
        />
      </div>

      <div className="se-policy-row">
        <div className="se-rule-body">
          <div className="se-rule-title">{t('stepEditor.rules.commands.title')}</div>
          <p className="se-hint">{t('stepEditor.rules.commands.hint')}</p>
          {policy.commandsEnabled && (
            <div className="se-dependent" id="se-commandFields" tabIndex={-1}>
              {policy.verificationCommands.map((row, index) => {
                const position = index + 1;
                const textIssue = issueFor(commandTarget(CMD_TEXT, index));
                const timeoutIssue = issueFor(commandTarget(CMD_TIMEOUT, index));
                const whenIssue = issueFor(commandTarget(CMD_WHEN, index));
                return (
                  <div key={index} className="se-command-row-wrap">
                    <div className="se-rule-line">
                      <input
                        id={`se-cmd-text-${index}`}
                        className={`se-input se-grow${textIssue ? ' se-invalid' : ''}`}
                        type="text"
                        aria-label={t('stepEditor.rules.commands.commandAria', { index: position })}
                        placeholder={t('stepEditor.rules.commands.commandPlaceholder')}
                        aria-invalid={textIssue ? true : undefined}
                        aria-describedby={textIssue ? `se-error-cmd-text-${index}` : undefined}
                        value={row.command}
                        disabled={locked}
                        onChange={event => patchCommand(index, { command: event.target.value })}
                      />
                      <input
                        id={`se-cmd-cwd-${index}`}
                        className="se-input se-w-cwd"
                        type="text"
                        aria-label={t('stepEditor.rules.commands.cwdAria', { index: position })}
                        placeholder={t('stepEditor.rules.commands.cwdPlaceholder')}
                        value={row.cwd}
                        disabled={locked}
                        onChange={event => patchCommand(index, { cwd: event.target.value })}
                      />
                      <input
                        id={`se-cmd-timeout-${index}`}
                        className={`se-input se-w-num${timeoutIssue ? ' se-invalid' : ''}`}
                        type="number"
                        min={1}
                        step={1}
                        aria-label={t('stepEditor.rules.commands.timeoutAria', { index: position })}
                        placeholder={t('stepEditor.rules.commands.timeoutPlaceholder')}
                        aria-invalid={timeoutIssue ? true : undefined}
                        aria-describedby={timeoutIssue ? `se-error-cmd-timeout-${index}` : undefined}
                        value={row.timeout}
                        disabled={locked}
                        onChange={event => patchCommand(index, { timeout: event.target.value })}
                      />
                      <select
                        id={`se-cmd-when-${index}`}
                        className={`se-select se-w-states${whenIssue ? ' se-invalid' : ''}`}
                        aria-label={t('stepEditor.rules.commands.whenAria', { index: position })}
                        aria-invalid={whenIssue ? true : undefined}
                        aria-describedby={whenIssue ? `se-error-cmd-when-${index}` : undefined}
                        value={row.when}
                        disabled={locked}
                        onChange={event => patchCommand(index, { when: event.target.value })}
                      >
                        <option value="">{t('stepEditor.rules.commands.whenAll')}</option>
                        {checklistIds.map(id => <option key={id} value={id}>{id}</option>)}
                        {row.when && !checklistIds.includes(row.when) && (
                          <option value={row.when}>{t('stepEditor.rules.commands.whenMissing', { id: row.when })}</option>
                        )}
                      </select>
                      <button
                        type="button"
                        className="se-icon-btn se-icon-btn--danger"
                        title={t('stepEditor.rules.commands.removeTitle')}
                        aria-label={t('stepEditor.rules.commands.removeAria', { index: position })}
                        disabled={locked}
                        onClick={() => removeCommand(index)}
                      >
                        {REMOVE_ICON}
                      </button>
                    </div>
                    {renderError(commandTarget(CMD_TEXT, index))}
                    {renderError(commandTarget(CMD_TIMEOUT, index))}
                    {renderError(commandTarget(CMD_WHEN, index))}
                  </div>
                );
              })}
              <button type="button" className="se-btn se-btn--small se-rule-add" disabled={locked} onClick={addCommand}>
                {t('stepEditor.rules.commands.add')}
              </button>
              {renderError(TARGET_COMMAND_FIELDS)}
              <p className="se-hint">{t('stepEditor.rules.commands.detailHint')}</p>
            </div>
          )}
        </div>
        <RuleToggle
          checked={policy.commandsEnabled}
          label={t('stepEditor.rules.commands.title')}
          disabled={locked}
          onToggle={() => togglePolicy('commandsEnabled')}
        />
      </div>

      <div className="se-policy-row">
        <div className="se-rule-body">
          <div className="se-rule-title">{t('stepEditor.rules.git.title')}</div>
          <p className="se-hint">{t('stepEditor.rules.git.hint')}</p>
          {policy.gitDeliveryEnabled && (
            <div className="se-dependent">
              <div className="se-rule-line">
                <span className="se-cond-label">{t('stepEditor.rules.git.scopeLabel')}</span>
                <div className="se-seg" role="group" aria-label={t('stepEditor.rules.git.scopeAria')}>
                  <button
                    type="button"
                    className={policy.git.scope === GIT_SCOPE_REPOSITORIES ? 'se-active' : ''}
                    aria-pressed={policy.git.scope === GIT_SCOPE_REPOSITORIES}
                    disabled={locked}
                    onClick={() => patchGit({ scope: GIT_SCOPE_REPOSITORIES })}
                  >
                    {t('stepEditor.rules.git.scopeRepositories')}
                  </button>
                  <button
                    type="button"
                    className={policy.git.scope === GIT_SCOPE_CHANGED ? 'se-active' : ''}
                    aria-pressed={policy.git.scope === GIT_SCOPE_CHANGED}
                    disabled={locked}
                    onClick={() => patchGit({ scope: GIT_SCOPE_CHANGED })}
                  >
                    {t('stepEditor.rules.git.scopeChanged')}
                  </button>
                </div>
              </div>
              <p className="se-hint">{t('stepEditor.rules.git.scopeHint')}</p>
              {policy.git.scope === GIT_SCOPE_REPOSITORIES && (
                <div className="se-dependent" id="se-gitRepoTags" tabIndex={-1}>
                  <div className={`se-tags${repoIssue ? ' se-invalid' : ''}`}>
                    {selectedRepos.map(name => (
                      <span key={name} className="se-chip">
                        <span className="se-chip-value">{name}</span>
                        {repoData && !repoListNames.includes(name) && (
                          <span className="se-chip-note">{t('stepEditor.rules.git.repoNotInList')}</span>
                        )}
                        <button
                          type="button"
                          className="se-icon-btn"
                          aria-label={t('stepEditor.rules.git.removeRepoAria', { name })}
                          disabled={locked}
                          onClick={() => removeRepo(name)}
                        >
                          {REMOVE_ICON}
                        </button>
                      </span>
                    ))}
                    <button
                      type="button"
                      className="se-link"
                      aria-expanded={repoOpen}
                      disabled={locked}
                      onClick={() => setRepoOpen(prev => !prev)}
                    >
                      {repoOpen
                        ? t('stepEditor.rules.git.collapseRepos')
                        : selectedRepos.length > 0
                          ? t('stepEditor.rules.git.continueChooseRepos')
                          : t('stepEditor.rules.git.chooseRepos')}
                    </button>
                  </div>
                  {renderError(TARGET_GIT_REPOS)}
                  <p className="se-hint">{t('stepEditor.rules.git.repoHint')}</p>
                  {repoOpen && (
                    <div className="se-check-panel" id="se-repoOptions">
                      <input
                        className="se-input se-search"
                        type="search"
                        aria-label={t('stepEditor.rules.git.repoSearchAria')}
                        placeholder={t('stepEditor.rules.git.repoPlaceholder')}
                        value={repoSearch}
                        disabled={locked}
                        onChange={event => setRepoSearch(event.target.value)}
                      />
                      <div className="se-muted">{t('stepEditor.rules.git.repoOptionsHint')}</div>
                      {reposQuery.isLoading && (
                        <span className="se-muted">{t('stepEditor.rules.git.repoLoading')}</span>
                      )}
                      {reposQuery.isError && (
                        <div className="se-inline-notice">
                          <span>{t('stepEditor.rules.git.repoLoadFailed')}</span>
                          <button
                            type="button"
                            className="se-link"
                            disabled={locked}
                            onClick={() => { void reposQuery.refetch(); }}
                          >
                            {t('stepEditor.rules.git.retry')}
                          </button>
                        </div>
                      )}
                      {!reposQuery.isLoading && !reposQuery.isError && (
                        <>
                          <div className="se-check-grid">
                            {visibleRepos.map(name => (
                              <label key={name} className="se-check-option">
                                <input
                                  type="checkbox"
                                  value={name}
                                  checked={selectedRepos.includes(name)}
                                  disabled={locked}
                                  onChange={() => toggleRepo(name)}
                                />
                                <span>{name}</span>
                                {repoData && !repoListNames.includes(name) && (
                                  <span className="se-chip-note">{t('stepEditor.rules.git.repoNotInList')}</span>
                                )}
                              </label>
                            ))}
                          </div>
                          {visibleRepos.length === 0 && (
                            <span className="se-muted">{t('stepEditor.rules.git.repoEmpty')}</span>
                          )}
                        </>
                      )}
                    </div>
                  )}
                </div>
              )}
              <div className="se-rule-line">
                <span className="se-cond-label">{t('stepEditor.rules.git.branchLabel')}</span>
                <select
                  className="se-select se-w-branch"
                  aria-label={t('stepEditor.rules.git.branchAria')}
                  value={policy.git.branch}
                  disabled={locked}
                  onChange={event => patchGit({ branch: event.target.value as GitBranch })}
                >
                  {BRANCH_OPTIONS.map(branch => (
                    <option key={branch} value={branch}>{t(`stepEditor.rules.git.branch.${branch}`)}</option>
                  ))}
                </select>
                <input
                  className="se-input se-grow"
                  type="text"
                  aria-label={t('stepEditor.rules.git.branchPatternAria')}
                  placeholder={t('stepEditor.rules.git.branchPatternPlaceholder')}
                  value={policy.git.branchPattern}
                  disabled={locked}
                  onChange={event => patchGit({ branchPattern: event.target.value })}
                />
              </div>
              <p className="se-hint">{t('stepEditor.rules.git.branchHint')}</p>
              <div className="se-rule-line">
                <RuleToggle
                  checked={policy.git.requireRemoteHead}
                  label={t('stepEditor.rules.git.requireRemoteHead')}
                  disabled={locked}
                  onToggle={() => patchGit({ requireRemoteHead: !policy.git.requireRemoteHead })}
                />
                <span className="se-cond-label se-cond-label--strong">
                  {t('stepEditor.rules.git.requireRemoteHead')}
                </span>
              </div>
            </div>
          )}
        </div>
        <RuleToggle
          checked={policy.gitDeliveryEnabled}
          label={t('stepEditor.rules.git.title')}
          disabled={locked}
          onToggle={() => togglePolicy('gitDeliveryEnabled')}
        />
      </div>

      <div className="se-pol-group">{t('stepEditor.rules.groupApproval')}</div>

      <div className="se-policy-row">
        <div className="se-rule-body">
          <div className="se-rule-title">{t('stepEditor.rules.approval.title')}</div>
          <p className="se-hint">{t('stepEditor.rules.approval.hint')}</p>
          {policy.humanApprovalRequired && (
            <div className="se-dependent">
              <div className="se-field-label">{t('stepEditor.rules.approval.approversLabel')}</div>
              <ApproverPicker
                approvers={policy.humanApprovers}
                onChange={approvers => patchPolicy({ humanApprovers: approvers })}
                readOnly={readOnly}
                jsonLocked={jsonLocked}
              />
              <p className="se-hint">{t('stepEditor.rules.approval.hintEmpty')}</p>
            </div>
          )}
        </div>
        <RuleToggle
          checked={policy.humanApprovalRequired}
          label={t('stepEditor.rules.approval.title')}
          disabled={locked}
          onToggle={() => togglePolicy('humanApprovalRequired')}
        />
      </div>

      <div className="se-policy-row">
        <div className="se-rule-body">
          <div className="se-rule-title">{t('stepEditor.rules.ask.title')}</div>
          <p className="se-hint">{t('stepEditor.rules.ask.hint')}</p>
        </div>
        <RuleToggle
          checked={policy.askWhenUnclear}
          label={t('stepEditor.rules.ask.title')}
          disabled={locked}
          onToggle={() => togglePolicy('askWhenUnclear')}
        />
      </div>
    </section>
  );
}
