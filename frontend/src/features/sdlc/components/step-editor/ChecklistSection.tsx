import { useLayoutEffect, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import type { Dispatch, FocusEvent, KeyboardEvent, SetStateAction } from 'react';
import {
  checklistGateWarnings, nextChecklistId, parseBatchLines,
  type ChecklistDraftItem, type ChecklistEditState, type StepEditorState, type ValidationIssue,
} from './stepEditorModel';

const EXPAND_ICON = '⤢';
const COLLAPSE_ICON = '⤡';
const REMOVE_ICON = '×';

type ChecklistField = 'text' | 'id' | 'cond';

const FIELD_TEXT = 'text' as const;
const FIELD_ID = 'id' as const;
const FIELD_COND = 'cond' as const;

function itemFieldKey(field: ChecklistField, index: number): string {
  return `${field}-${index}`;
}

export interface ChecklistSectionProps {
  state: StepEditorState;
  setState: Dispatch<SetStateAction<StepEditorState>>;
  readOnly: boolean;
  jsonLocked: boolean;
  showErrors: boolean;
  errors: ValidationIssue[];
  editing: ChecklistEditState | null;
  setEditing: (editing: ChecklistEditState | null) => void;
  batchOpen: boolean;
  setBatchOpen: (open: boolean) => void;
  batchText: string;
  setBatchText: (text: string) => void;
  batchHint: boolean;
  setBatchHint: (hint: boolean) => void;
}

function fieldValue(item: ChecklistDraftItem, field: ChecklistField): string {
  if (field === 'text') return item.text;
  if (field === 'id') return item.id;
  return item.notApplicableWhen;
}

function patchForField(field: ChecklistField, value: string): Partial<ChecklistDraftItem> {
  if (field === 'text') return { text: value };
  if (field === 'id') return { id: value };
  return { notApplicableWhen: value };
}

function resizeTextarea(el: HTMLTextAreaElement | null) {
  if (!el) return;
  el.style.height = 'auto';
  const full = Math.max(el.scrollHeight + 2, 30);
  const cap = 240;
  el.style.height = `${Math.min(full, cap)}px`;
  el.style.overflowY = full > cap ? 'auto' : 'hidden';
}

function deferFocus(id: string) {
  const focus = () => {
    const el = document.getElementById(id) as HTMLElement | null;
    if (el) el.focus();
  };
  if (typeof window !== 'undefined' && typeof window.requestAnimationFrame === 'function') {
    window.requestAnimationFrame(focus);
  } else {
    setTimeout(focus, 0);
  }
}

export function ChecklistSection({
  state,
  setState,
  readOnly,
  jsonLocked,
  showErrors,
  errors,
  editing,
  setEditing,
  batchOpen,
  setBatchOpen,
  batchText,
  setBatchText,
  batchHint,
  setBatchHint,
}: ChecklistSectionProps) {
  const { t } = useTranslation('sdlc');
  const locked = readOnly || jsonLocked;
  const gateWarnings = checklistGateWarnings(state);
  const batchLines = parseBatchLines(batchText);
  const expandedTextRef = useRef<HTMLTextAreaElement | null>(null);

  useLayoutEffect(() => {
    if (editing && editing.field === FIELD_TEXT && editing.expanded) {
      resizeTextarea(expandedTextRef.current);
    }
  }, [editing, state.checklist]);

  const patchItem = (index: number, patch: Partial<ChecklistDraftItem>) => {
    setState(prev => ({
      ...prev,
      checklist: prev.checklist.map((item, i) => (i === index ? { ...item, ...patch } : item)),
    }));
  };

  const startEdit = (index: number, field: ChecklistField, expanded = false) => {
    if (locked) return;
    const item = state.checklist[index];
    if (!item) return;
    setEditing({ index, field, expanded, original: fieldValue(item, field) });
  };

  const cancelEditing = () => {
    if (!editing) return;
    const { index, field, original } = editing;
    patchItem(index, patchForField(field, original));
    setEditing(null);
  };

  const commitEditing = () => {
    if (editing) setEditing(null);
  };

  const toggleExpanded = () => {
    if (!editing) return;
    setEditing({ ...editing, expanded: !editing.expanded });
    deferFocus(`se-${itemFieldKey(editing.field, editing.index)}`);
  };

  const handleEditorKeyDown = (event: KeyboardEvent<HTMLInputElement | HTMLTextAreaElement>, multiline: boolean) => {
    if (event.nativeEvent.isComposing) return;
    if (event.key === 'Escape') {
      event.preventDefault();
      event.stopPropagation();
      cancelEditing();
      return;
    }
    if (event.key === 'Enter') {
      if (multiline && !(event.metaKey || event.ctrlKey)) return;
      event.preventDefault();
      event.stopPropagation();
      commitEditing();
    }
  };

  const handleEditorBlur = (event: FocusEvent<HTMLInputElement | HTMLTextAreaElement>, editKey: string) => {
    const next = event.relatedTarget as HTMLElement | null;
    if (next && next.dataset && (next.dataset.expand === editKey || next.dataset.editKey === editKey)) return;
    commitEditing();
  };

  const addItem = () => {
    if (locked) return;
    const index = state.checklist.length;
    setState(prev => ({
      ...prev,
      checklist: [
        ...prev.checklist,
        { id: nextChecklistId(prev.checklist), text: '', allowNotApplicable: false, notApplicableWhen: '', extra: {} },
      ],
    }));
    setEditing({ index, field: 'text', expanded: false, original: '' });
    deferFocus(`se-text-${index}`);
  };

  const removeItem = (index: number) => {
    if (locked) return;
    if (editing && editing.index === index) setEditing(null);
    else if (editing && editing.index > index) setEditing({ ...editing, index: editing.index - 1 });
    const remaining = state.checklist.length - 1;
    setState(prev => ({ ...prev, checklist: prev.checklist.filter((_, i) => i !== index) }));
    if (remaining > 0) deferFocus(`se-display-text-${Math.min(index, remaining - 1)}`);
    else deferFocus('se-add-item');
  };

  const addException = (index: number) => {
    if (locked) return;
    patchItem(index, { allowNotApplicable: true, notApplicableWhen: '' });
    setEditing({ index, field: 'cond', expanded: false, original: '' });
  };

  const removeException = (index: number) => {
    if (locked) return;
    patchItem(index, { allowNotApplicable: false, notApplicableWhen: '' });
    if (editing && editing.index === index && editing.field === 'cond') setEditing(null);
  };

  const importBatch = () => {
    if (locked || batchLines.length === 0) return;
    setState(prev => {
      const checklist = [...prev.checklist];
      for (const text of batchLines) {
        checklist.push({
          id: nextChecklistId(checklist),
          text,
          allowNotApplicable: false,
          notApplicableWhen: '',
          extra: {},
        });
      }
      return { ...prev, checklist };
    });
    setBatchText('');
    setBatchOpen(false);
    setBatchHint(false);
  };

  const cancelBatch = () => {
    setBatchText('');
    setBatchOpen(false);
    setBatchHint(false);
  };

  const renderFieldEditor = (index: number, field: ChecklistField, position: number, expanded: boolean, editKey: string) => {
    const item = state.checklist[index];
    const value = fieldValue(item, field);
    const issue = showErrors
      ? errors.find(error => error.section === 'checklist' && error.target === editKey)
      : undefined;
    const errorId = `se-error-${editKey}`;
    let placeholder: string;
    let ariaLabel: string;
    if (field === 'text') {
      placeholder = t('stepEditor.checklist.textPlaceholder');
      ariaLabel = t('stepEditor.checklist.textEditAria', { index: position });
    } else if (field === 'id') {
      placeholder = t('stepEditor.checklist.idPlaceholder');
      ariaLabel = t('stepEditor.checklist.idEditAria', { index: position, id: value });
    } else {
      placeholder = t('stepEditor.checklist.condInputPlaceholder');
      ariaLabel = t('stepEditor.checklist.condEditAria', { index: position });
    }
    const common = {
      id: `se-${editKey}`,
      value,
      disabled: readOnly,
      className: `se-inline-input${field === 'id' ? ' se-id-input' : ''}${issue ? ' se-invalid' : ''}`,
      placeholder,
      'aria-label': ariaLabel,
      'aria-invalid': issue ? true : undefined,
      'aria-describedby': issue ? errorId : undefined,
      onBlur: (event: FocusEvent<HTMLInputElement | HTMLTextAreaElement>) => handleEditorBlur(event, editKey),
      onKeyDown: (event: KeyboardEvent<HTMLInputElement | HTMLTextAreaElement>) => handleEditorKeyDown(event, expanded),
    };
    if (field === 'text' && expanded) {
      return (
        <textarea
          {...common}
          ref={el => {
            expandedTextRef.current = el;
            resizeTextarea(el);
          }}
          rows={1}
          spellCheck={false}
          onChange={event => {
            patchItem(index, { text: event.target.value });
            resizeTextarea(event.currentTarget);
          }}
        />
      );
    }
    return (
      <input
        {...common}
        type="text"
        spellCheck={false}
        onChange={event => patchItem(index, patchForField(field, event.target.value))}
      />
    );
  };

  return (
    <section className="se-section" id="se-section-checklist" data-section="checklist">
      <div className="se-section-head">
        <h2>{t('stepEditor.checklist.title')}</h2>
        <span className="se-muted">{t('stepEditor.checklist.itemCount', { count: state.checklist.length })}</span>
        <button
          type="button"
          className="se-link se-spacer"
          aria-expanded={batchOpen}
          disabled={locked}
          onClick={() => setBatchOpen(!batchOpen)}
        >
          {t('stepEditor.checklist.batchToggle')}
        </button>
      </div>
      <div className="se-gate">
        <div>
          <div className="se-gate-title">{t('stepEditor.checklist.gateTitle')}</div>
          <p className="se-hint">{t('stepEditor.checklist.gateHint')}</p>
        </div>
        <button
          type="button"
          role="switch"
          className="se-toggle"
          aria-label={t('stepEditor.checklist.gateTitle')}
          aria-checked={state.policy.checklistRequired}
          disabled={locked}
          onClick={() => setState(prev => ({ ...prev, policy: { ...prev.policy, checklistRequired: !prev.policy.checklistRequired } }))}
        />
      </div>
      {gateWarnings.map(warning => (
        <div key={warning.code} className="se-gate-warning">
          {t(`stepEditor.warnings.${warning.code}`, warning.params)}
        </div>
      ))}
      {batchOpen && (
        <div className="se-batch" id="se-batch-panel">
          <div className="se-section-head se-batch-head">
            <h3>{t('stepEditor.checklist.batchTitle')}</h3>
            <button
              type="button"
              className="se-icon-btn se-spacer"
              aria-label={t('stepEditor.checklist.batchClose')}
              title={t('stepEditor.checklist.batchClose')}
              disabled={locked}
              onClick={() => setBatchOpen(false)}
            >
              {REMOVE_ICON}
            </button>
          </div>
          <p className="se-hint">{t('stepEditor.checklist.batchHint')}</p>
          <textarea
            id="se-batch-text"
            className="se-textarea se-batch-input"
            rows={6}
            aria-label={t('stepEditor.checklist.batchTitle')}
            placeholder={t('stepEditor.checklist.batchPlaceholder')}
            value={batchText}
            disabled={locked}
            onChange={event => {
              setBatchText(event.target.value);
              setBatchHint(false);
            }}
          />
          <ol className="se-batch-preview" id="se-batch-preview">
            {batchLines.map((line, index) => <li key={index}>{line}</li>)}
          </ol>
          <div className="se-batch-footer">
            <span className="se-muted">
              {batchHint
                ? t('stepEditor.checklist.batchPendingHint')
                : t('stepEditor.checklist.batchCount', { count: batchLines.length })}
            </span>
            <button type="button" className="se-btn se-btn--small se-spacer" disabled={locked} onClick={cancelBatch}>
              {t('actions.cancel')}
            </button>
            <button
              type="button"
              className="se-btn se-btn--small se-btn--primary"
              disabled={locked || batchLines.length === 0}
              onClick={importBatch}
            >
              {t('stepEditor.checklist.batchImport')}
            </button>
          </div>
        </div>
      )}
      <div className="se-items">
        {state.checklist.length === 0 ? (
          <div className="se-empty">{t('stepEditor.checklist.empty')}</div>
        ) : state.checklist.map((item, index) => {
          const position = index + 1;
          const textKey = itemFieldKey(FIELD_TEXT, index);
          const idKey = itemFieldKey(FIELD_ID, index);
          const condKey = itemFieldKey(FIELD_COND, index);
          const textIssue = showErrors ? errors.find(error => error.target === textKey) : undefined;
          const idIssue = showErrors ? errors.find(error => error.target === idKey) : undefined;
          const condIssue = showErrors ? errors.find(error => error.target === condKey) : undefined;
          const editingText = editing && editing.index === index && editing.field === FIELD_TEXT ? editing : null;
          const editingId = editing && editing.index === index && editing.field === FIELD_ID ? editing : null;
          const editingCond = editing && editing.index === index && editing.field === FIELD_COND ? editing : null;
          return (
            <article key={index} className="se-item">
              <span className="se-item-index">{position}</span>
              <div className="se-item-content">
                <div className="se-item-main">
                  {editingText ? (
                    <>
                      {renderFieldEditor(index, FIELD_TEXT, position, editingText.expanded, textKey)}
                      <button
                        type="button"
                        className="se-expand-toggle"
                        data-expand={textKey}
                        title={t(editingText.expanded ? 'stepEditor.checklist.collapse' : 'stepEditor.checklist.expand')}
                        aria-label={t(editingText.expanded ? 'stepEditor.checklist.collapse' : 'stepEditor.checklist.expand')}
                        onMouseDown={event => event.preventDefault()}
                        onClick={toggleExpanded}
                      >
                        {editingText.expanded ? COLLAPSE_ICON : EXPAND_ICON}
                      </button>
                    </>
                  ) : (
                    <button
                      type="button"
                      id={`se-display-text-${index}`}
                      className={`se-item-text${textIssue ? ' se-invalid' : ''}${readOnly ? ' se-static' : ''}`}
                      title={item.text}
                      aria-label={t('stepEditor.checklist.textEditAria', { index: position })}
                      aria-disabled={readOnly || undefined}
                      disabled={jsonLocked}
                      onClick={() => startEdit(index, 'text')}
                    >
                      {item.text || <span className="se-placeholder">{t('stepEditor.checklist.textPlaceholder')}</span>}
                    </button>
                  )}
                  {editingId ? renderFieldEditor(index, FIELD_ID, position, false, idKey) : (
                    <button
                      type="button"
                      className={`se-item-id${idIssue ? ' se-invalid' : ''}${readOnly ? ' se-static' : ''}`}
                      title={item.id}
                      aria-label={t('stepEditor.checklist.idEditAria', { index: position, id: item.id })}
                      aria-disabled={readOnly || undefined}
                      disabled={jsonLocked}
                      onClick={() => startEdit(index, 'id')}
                    >
                      {item.id}
                    </button>
                  )}
                  <div className="se-item-actions">
                    {item.allowNotApplicable ? (
                      <span className="se-item-action se-item-action--ghost" aria-hidden="true">
                        {t('stepEditor.checklist.addException')}
                      </span>
                    ) : (
                      <button
                        type="button"
                        className="se-item-action"
                        title={t('stepEditor.checklist.addException')}
                        disabled={locked}
                        onClick={() => addException(index)}
                      >
                        {t('stepEditor.checklist.addException')}
                      </button>
                    )}
                    <button
                      type="button"
                      className="se-icon-btn se-icon-btn--danger"
                      title={t('stepEditor.checklist.removeItemTitle', { index: position })}
                      aria-label={t('stepEditor.checklist.removeItemTitle', { index: position })}
                      disabled={locked}
                      onClick={() => removeItem(index)}
                    >
                      {REMOVE_ICON}
                    </button>
                  </div>
                </div>
                {textIssue && (
                  <div id={`se-error-${textKey}`} className="se-error" role="alert">
                    {t(`stepEditor.errors.${textIssue.code}`, textIssue.params)}
                  </div>
                )}
                {idIssue && (
                  <div id={`se-error-${idKey}`} className="se-error" role="alert">
                    {t(`stepEditor.errors.${idIssue.code}`, idIssue.params)}
                  </div>
                )}
                {item.allowNotApplicable && (
                  <div className="se-item-cond">
                    <span className="se-cond-label">{t('stepEditor.checklist.condLabel')}</span>
                    {editingCond ? renderFieldEditor(index, FIELD_COND, position, false, condKey) : (
                      <button
                        type="button"
                        className={`se-cond-text${condIssue ? ' se-invalid' : ''}${readOnly ? ' se-static' : ''}`}
                        title={item.notApplicableWhen || t('stepEditor.checklist.condPlaceholder')}
                        aria-label={t('stepEditor.checklist.condEditAria', { index: position })}
                        aria-disabled={readOnly || undefined}
                        disabled={jsonLocked}
                        onClick={() => startEdit(index, 'cond')}
                      >
                        {item.notApplicableWhen || (
                          <span className="se-placeholder">{t('stepEditor.checklist.condPlaceholder')}</span>
                        )}
                      </button>
                    )}
                    <button
                      type="button"
                      className="se-link se-cond-remove"
                      title={t('stepEditor.checklist.removeExceptionTitle')}
                      disabled={locked}
                      onClick={() => removeException(index)}
                    >
                      {t('stepEditor.checklist.removeException')}
                    </button>
                  </div>
                )}
                {condIssue && (
                  <div id={`se-error-${condKey}`} className="se-error" role="alert">
                    {t(`stepEditor.errors.${condIssue.code}`, condIssue.params)}
                  </div>
                )}
              </div>
            </article>
          );
        })}
      </div>
      <div className="se-add-item">
        <button type="button" id="se-add-item" className="se-btn se-btn--small se-btn--link" disabled={locked} onClick={addItem}>
          {t('stepEditor.checklist.addItem')}
        </button>
        <span className="se-hint">{t('stepEditor.checklist.itemHint')}</span>
      </div>
    </section>
  );
}
