import { useMemo, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { listMembers } from '@/features/settings/api';
import { approverDraftFromTokens, approverTokensFromDraft, type ApproversDraft } from './stepEditorModel';

const REMOVE_ICON = '×';

interface ApproverOption {
  value: string;
  label: string;
  search: string;
}

export interface ApproverPickerProps {
  approvers: ApproversDraft;
  onChange: (approvers: ApproversDraft) => void;
  readOnly: boolean;
  jsonLocked: boolean;
}

export function ApproverPicker({ approvers, onChange, readOnly, jsonLocked }: ApproverPickerProps) {
  const { t } = useTranslation('sdlc');
  const locked = readOnly || jsonLocked;
  const [open, setOpen] = useState(false);
  const [search, setSearch] = useState('');
  const { data: members = [] } = useQuery({ queryKey: ['workspace-members'], queryFn: listMembers });

  const options = useMemo<ApproverOption[]>(() => {
    const creatorLabel = t('stepEditor.rules.approval.creator');
    const list: ApproverOption[] = [{ value: 'creator', label: creatorLabel, search: creatorLabel.toLowerCase() }];
    members
      .filter(member => member.accessLevel !== 'READ_ONLY')
      .forEach(member => {
        const name = member.nickname || member.username;
        list.push({ value: `user:${member.userId}`, label: name, search: name.toLowerCase() });
      });
    const tags = [...new Set(members.flatMap(member => member.identityTags || []))];
    tags.forEach(tag => {
      const label = t('stepEditor.rules.approval.identityTag', { tag });
      list.push({ value: `tag:${tag}`, label, search: label.toLowerCase() });
    });
    return list;
  }, [members, t]);

  const tokens = approverTokensFromDraft(approvers);
  const keyword = search.trim().toLowerCase();
  const visibleOptions = keyword
    ? options.filter(option => option.search.includes(keyword))
    : options;

  const labelFor = (token: string) => {
    const found = options.find(option => option.value === token);
    if (found) return found.label;
    if (token === 'creator') return t('stepEditor.rules.approval.creator');
    if (token.startsWith('user:')) return token.slice(5);
    if (token.startsWith('tag:')) return token.slice(4);
    return token;
  };

  const toggleValue = (value: string) => {
    if (locked) return;
    const next = new Set(tokens);
    if (next.has(value)) next.delete(value);
    else next.add(value);
    onChange(approverDraftFromTokens([...next], approvers.extra));
  };

  const removeToken = (token: string) => {
    if (locked) return;
    onChange(approverDraftFromTokens(tokens.filter(item => item !== token), approvers.extra));
  };

  return (
    <div className="se-tags-field">
      <div className="se-tags" id="se-approverTags">
        {tokens.map(token => {
          const label = labelFor(token);
          return (
            <span key={token} className="se-chip">
              <span className="se-chip-value">{label}</span>
              <button
                type="button"
                className="se-icon-btn"
                aria-label={t('stepEditor.rules.approval.removeAria', { name: label })}
                disabled={locked}
                onClick={() => removeToken(token)}
              >
                {REMOVE_ICON}
              </button>
            </span>
          );
        })}
        <button
          type="button"
          className="se-link"
          aria-expanded={open}
          disabled={locked}
          onClick={() => setOpen(prev => !prev)}
        >
          {open
            ? t('stepEditor.rules.approval.collapse')
            : tokens.length > 0
              ? t('stepEditor.rules.approval.continueChoose')
              : t('stepEditor.rules.approval.choose')}
        </button>
      </div>
      {open && (
        <div className="se-check-panel" id="se-approverOptions">
          <input
            className="se-input se-search"
            type="search"
            aria-label={t('stepEditor.rules.approval.searchAria')}
            placeholder={t('stepEditor.rules.approval.searchPlaceholder')}
            value={search}
            disabled={locked}
            onChange={event => setSearch(event.target.value)}
          />
          <div className="se-muted">{t('stepEditor.rules.approval.optionsHint')}</div>
          <div className="se-check-grid">
            {visibleOptions.map(option => (
              <label key={option.value} className="se-check-option">
                <input
                  type="checkbox"
                  value={option.value}
                  checked={tokens.includes(option.value)}
                  disabled={locked}
                  onChange={() => toggleValue(option.value)}
                />
                <span>{option.label}</span>
              </label>
            ))}
          </div>
          {visibleOptions.length === 0 && (
            <span className="se-muted">{t('stepEditor.rules.approval.empty')}</span>
          )}
        </div>
      )}
    </div>
  );
}
