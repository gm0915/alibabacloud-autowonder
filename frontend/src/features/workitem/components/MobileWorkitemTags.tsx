import { useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { AwStrokeIcon } from '@/shared/ui/AwStrokeIcon';
import { MAX_WORKITEM_TAG_LENGTH, MAX_WORKITEM_TAGS, normalizeTagDraft } from './WorkitemTagsEditor';
import './mobileWorkitemTags.css';

const VISIBLE_TAGS = 6;
const SUGGESTION_LIMIT = 8;

export function MobileWorkitemTags({ tags, onEdit }: { tags: string[]; onEdit?: () => void }) {
  const { t } = useTranslation('workitem');
  const [expanded, setExpanded] = useState(false);
  if (!tags.length && !onEdit) return null;

  const hidden = tags.length - VISIBLE_TAGS;
  return (
    <section className="aw-wi-tags" aria-label={t('fields.tags')}>
      <div className="aw-wi-tags-heading">
        <span>{t('fields.tags')}</span>
        {onEdit && (
          <button type="button" className="aw-meta-tag-edit" aria-haspopup="dialog"
            aria-label={tags.length ? t('tags.editAria') : t('tags.add')} onClick={onEdit}>
            <AwStrokeIcon name={tags.length ? 'edit' : 'plus'} size={16} />
            <span>{tags.length ? t('tags.shortEdit') : t('tags.add')}</span>
          </button>
        )}
      </div>
      {tags.length > 0 && (
        <div className="aw-wi-tag-list" data-testid="workitem-tags">
          {(expanded ? tags : tags.slice(0, VISIBLE_TAGS)).map(tag => (
            <span key={tag} className="aw-wi-tag" dir="auto">{tag}</span>
          ))}
          {hidden > 0 && (
            <button type="button" className="aw-wi-tag-more" aria-expanded={expanded}
              aria-label={expanded ? t('tags.collapseAria') : t('tags.expandAria', { count: hidden })}
              onClick={() => setExpanded(!expanded)}>
              <span>{expanded ? t('tags.collapse') : t('tags.overflow', { count: hidden })}</span>
            </button>
          )}
        </div>
      )}
    </section>
  );
}

interface MobileTagEditorProps {
  initialTags: string[];
  options: string[];
  saving: boolean;
  onSave: (tags: string[]) => Promise<void>;
  onCancel: () => void;
}

export function MobileTagEditor({ initialTags, options, saving, onSave, onCancel }: MobileTagEditorProps) {
  const { t } = useTranslation('workitem');
  const [draft, setDraft] = useState(initialTags);
  const [input, setInput] = useState('');
  const [error, setError] = useState<'tooLong' | 'tooMany' | 'duplicate' | 'saveFailed'>();
  const [submitting, setSubmitting] = useState(false);
  const field = useRef<HTMLInputElement>(null);
  const body = useRef<HTMLDivElement>(null);
  const busy = saving || submitting;
  const query = input.trim().toLowerCase();
  const matches = [...new Set([...options, ...initialTags])]
    .filter(tag => tag && !draft.includes(tag) && tag.toLowerCase().includes(query))
    .slice(0, SUGGESTION_LIMIT);

  // Saving includes any text the user has not confirmed with Enter.
  const commitInput = (value: string) => {
    if (body.current) body.current.scrollTop = 0;
    const next = normalizeTagDraft([...draft, ...value.split(/[,，]/)]);
    if (next.error) {
      setError(next.error);
      return;
    }
    if (value.trim() && next.tags.length === draft.length) {
      setError('duplicate');
      field.current?.select();
      return;
    }
    setError(undefined);
    setInput('');
    setDraft(next.tags);
    return next.tags;
  };

  const save = async () => {
    if (busy) return;
    const tags = commitInput(input);
    if (!tags) return;
    setSubmitting(true);
    try {
      await onSave(tags);
    } catch {
      setError('saveFailed');
    } finally {
      setSubmitting(false);
    }
  };

  const errors = {
    tooLong: t('tags.tooLong', { max: MAX_WORKITEM_TAG_LENGTH }),
    tooMany: t('tags.tooMany', { max: MAX_WORKITEM_TAGS }),
    duplicate: t('tags.duplicate'),
    saveFailed: t('tags.saveFailed'),
  };

  return (
    <div className="aw-wi-tag-editor" data-testid="workitem-tags-editor" aria-busy={busy}>
      <div className="aw-wi-tag-body" ref={body}>
        <div className="aw-wi-tag-input">
          <input ref={field} value={input} disabled={busy} aria-label={t('tags.selectAria')}
            aria-invalid={!!error && error !== 'saveFailed'} placeholder={t('tags.mobilePlaceholder')} enterKeyHint="done"
            onChange={event => { setInput(event.target.value); setError(undefined); }}
            onKeyDown={event => {
              if (event.key === 'Enter' && !event.nativeEvent.isComposing) {
                event.preventDefault();
                commitInput(input);
              }
            }} />
          <button type="button" disabled={!query || busy} onClick={() => {
            commitInput(input);
            field.current?.focus();
          }}>{t('tags.addAction')}</button>
        </div>
        {error && <div role="alert">{errors[error]}</div>}
        <div className="aw-wi-tag-sub">
          <strong>{t('tags.selected')}</strong>
          <span>{t('tags.count', { count: draft.length, max: MAX_WORKITEM_TAGS })}</span>
        </div>
        <div className="aw-wi-tag-options">
          {draft.map(tag => (
            <button key={tag} type="button" aria-label={t('tags.remove', { tag })} disabled={busy}
              onClick={() => { setDraft(draft.filter(value => value !== tag)); setError(undefined); }}>
              <span><bdi>{tag}</bdi><AwStrokeIcon name="x" size={13} /></span>
            </button>
          ))}
          {!draft.length && <span>{t('tags.empty')}</span>}
        </div>
        {matches.length > 0 && (
          <>
            <div className="aw-wi-tag-sub"><strong>{query ? t('tags.matches') : t('tags.frequent')}</strong></div>
            <div className="aw-wi-tag-options aw-wi-tag-suggestions">
              {matches.map(tag => (
                <button key={tag} type="button" disabled={busy} onClick={() => commitInput(tag)}>
                  <span><AwStrokeIcon name="plus" size={13} /><bdi>{tag}</bdi></span>
                </button>
              ))}
            </div>
          </>
        )}
      </div>
      <div className="aw-wi-tag-actions">
        <button type="button" disabled={busy} onClick={onCancel}>{t('tags.cancel')}</button>
        <button type="button" disabled={busy} onClick={save}>{busy ? t('tags.saving') : t('tags.save')}</button>
      </div>
    </div>
  );
}
