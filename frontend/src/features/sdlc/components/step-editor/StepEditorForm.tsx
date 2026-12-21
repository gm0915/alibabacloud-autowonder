import type { Dispatch, ReactNode, RefObject, SetStateAction } from 'react';
import { useTranslation } from 'react-i18next';
import { ChecklistSection } from './ChecklistSection';
import { RulesSection } from './RulesSection';
import { RawJsonSection } from './RawJsonSection';
import {
  KIND_VALUES,
  type ChecklistEditState, type RawJsonIssue, type StepEditorState, type ValidationIssue,
} from './stepEditorModel';

const TARGET_NAME = 'name';
const TARGET_INSTRUCTION = 'instruction';
const TARGET_TIMEOUT = 'timeout';
const TARGET_RETRY = 'retry';

export interface BatchPanelProps {
  open: boolean;
  setOpen: (open: boolean) => void;
  text: string;
  setText: (text: string) => void;
  hint: boolean;
  setHint: (hint: boolean) => void;
}

export interface RawPanelProps {
  open: boolean;
  setOpen: (open: boolean) => void;
  editing: boolean;
  drafts: { checklist: string; policy: string };
  setDrafts: (drafts: { checklist: string; policy: string }) => void;
  error: RawJsonIssue | null;
  fixRequired: boolean;
  onStartEdit: () => void;
  onApply: () => void;
  onCancel: () => void;
}

export interface StepEditorFormProps {
  state: StepEditorState;
  setState: Dispatch<SetStateAction<StepEditorState>>;
  readOnly: boolean;
  jsonLocked: boolean;
  showErrors: boolean;
  errors: ValidationIssue[];
  editing: ChecklistEditState | null;
  setEditing: (editing: ChecklistEditState | null) => void;
  batch: BatchPanelProps;
  raw: RawPanelProps;
  scrollRef: RefObject<HTMLDivElement>;
  onScroll: () => void;
  banner?: ReactNode;
}

export function StepEditorForm({
  state,
  setState,
  readOnly,
  jsonLocked,
  showErrors,
  errors,
  editing,
  setEditing,
  batch,
  raw,
  scrollRef,
  onScroll,
  banner,
}: StepEditorFormProps) {
  const { t } = useTranslation('sdlc');
  const locked = readOnly || jsonLocked;
  const issueFor = (target: string) => (showErrors ? errors.find(error => error.target === target) : undefined);

  const renderError = (target: string) => {
    const issue = issueFor(target);
    if (!issue) return null;
    return (
      <div id={`se-error-${target}`} className="se-error" role="alert">
        {t(`stepEditor.errors.${issue.code}`, issue.params)}
      </div>
    );
  };

  const nameIssue = issueFor(TARGET_NAME);
  const instructionIssue = issueFor(TARGET_INSTRUCTION);
  const timeoutIssue = issueFor(TARGET_TIMEOUT);
  const retryIssue = issueFor(TARGET_RETRY);

  return (
    <div className="se-scroll" ref={scrollRef} onScroll={onScroll} id="se-scroll">
      <div className="se-content" id="se-content">
        {banner}
        <section className="se-section" id="se-section-basic" data-section="basic">
          <div className="se-section-head">
            <h2>{t('stepEditor.nav.basic')}</h2>
          </div>
            <div className="se-row">
              <div className="se-field">
                <label className="se-field-label" htmlFor="se-name">
                  <span>{t('stepEditor.basic.nameLabel')}</span>
                  <span className="se-req" aria-hidden="true" />
                </label>
                <input
                  id="se-name"
                  className={`se-input${nameIssue ? ' se-invalid' : ''}`}
                  type="text"
                  aria-label={t('stepEditor.basic.nameLabel')}
                  placeholder={t('stepEditor.basic.namePlaceholder')}
                  aria-invalid={nameIssue ? true : undefined}
                  aria-describedby={nameIssue ? 'se-error-name' : undefined}
                  value={state.name}
                  disabled={locked}
                  onChange={event => setState(prev => ({ ...prev, name: event.target.value }))}
                />
                {renderError(TARGET_NAME)}
              </div>
              <div className="se-field se-type-field">
                <label className="se-field-label" htmlFor="se-kind">
                  <span>{t('stepEditor.basic.kindLabel')}</span>
                </label>
                <select
                  id="se-kind"
                  className="se-select"
                  aria-label={t('stepEditor.basic.kindLabel')}
                  value={state.kind}
                  disabled={locked}
                  onChange={event => setState(prev => ({ ...prev, kind: event.target.value }))}
                >
                  <option value="">{t('stepEditor.basic.kindUnspecified')}</option>
                  {KIND_VALUES.map(value => (
                    <option key={value} value={value}>{t(`kind.${value}`)}</option>
                  ))}
                </select>
              </div>
            </div>
            <div className="se-required-line">
              <button
                type="button"
                role="switch"
                className="se-toggle"
                aria-label={t('stepEditor.basic.requiredLabel')}
                aria-checked={state.required}
                disabled={locked}
                onClick={() => setState(prev => ({ ...prev, required: !prev.required }))}
              />
              <span>{t('stepEditor.basic.requiredLabel')}</span>
              <span className="se-hint">{t('stepEditor.basic.requiredHint')}</span>
            </div>
            <div className="se-field">
              <label className="se-field-label" htmlFor="se-instruction">
                <span>{t('stepEditor.basic.instructionLabel')}</span>
                <span className="se-req" aria-hidden="true" />
              </label>
              <textarea
                id="se-instruction"
                className={`se-textarea${instructionIssue ? ' se-invalid' : ''}`}
                rows={5}
                aria-label={t('stepEditor.basic.instructionLabel')}
                placeholder={t('stepEditor.basic.instructionPlaceholder')}
                aria-invalid={instructionIssue ? true : undefined}
                aria-describedby={instructionIssue ? 'se-error-instruction' : undefined}
                value={state.instructionMd}
                disabled={locked}
                onChange={event => setState(prev => ({ ...prev, instructionMd: event.target.value }))}
              />
              {renderError(TARGET_INSTRUCTION)}
            </div>
          </section>

          <ChecklistSection
            state={state}
            setState={setState}
            readOnly={readOnly}
            jsonLocked={jsonLocked}
            showErrors={showErrors}
            errors={errors}
            editing={editing}
            setEditing={setEditing}
            batchOpen={batch.open}
            setBatchOpen={batch.setOpen}
            batchText={batch.text}
            setBatchText={batch.setText}
            batchHint={batch.hint}
            setBatchHint={batch.setHint}
          />

          <RulesSection
            state={state}
            setState={setState}
            readOnly={readOnly}
            jsonLocked={jsonLocked}
            showErrors={showErrors}
            errors={errors}
          />

          <section className="se-section" id="se-section-advanced" data-section="advanced">
            <div className="se-section-head">
              <h2>{t('stepEditor.advanced.title')}</h2>
            </div>
            <div className="se-row se-row--narrow">
              <div className="se-field">
                <label className="se-field-label" htmlFor="se-timeout">
                  <span>{t('stepEditor.advanced.timeoutLabel')}</span>
                </label>
                <input
                  id="se-timeout"
                  className={`se-input${timeoutIssue ? ' se-invalid' : ''}`}
                  type="number"
                  min={1}
                  step={1}
                  aria-label={t('stepEditor.advanced.timeoutLabel')}
                  placeholder={t('stepEditor.advanced.unconfigured')}
                  aria-invalid={timeoutIssue ? true : undefined}
                  aria-describedby={timeoutIssue ? 'se-error-timeout' : undefined}
                  value={state.timeout}
                  disabled={locked}
                  onChange={event => setState(prev => ({ ...prev, timeout: event.target.value }))}
                />
                {renderError(TARGET_TIMEOUT)}
              </div>
              <div className="se-field">
                <label className="se-field-label" htmlFor="se-retry">
                  <span>{t('stepEditor.advanced.retryLabel')}</span>
                </label>
                <input
                  id="se-retry"
                  className={`se-input${retryIssue ? ' se-invalid' : ''}`}
                  type="number"
                  min={0}
                  step={1}
                  aria-label={t('stepEditor.advanced.retryLabel')}
                  placeholder={t('stepEditor.advanced.unconfigured')}
                  aria-invalid={retryIssue ? true : undefined}
                  aria-describedby={retryIssue ? 'se-error-retry' : undefined}
                  value={state.retry}
                  disabled={locked}
                  onChange={event => setState(prev => ({ ...prev, retry: event.target.value }))}
                />
                {renderError(TARGET_RETRY)}
              </div>
            </div>
            <RawJsonSection
              state={state}
              open={raw.open}
              setOpen={raw.setOpen}
              editing={raw.editing}
              drafts={raw.drafts}
              setDrafts={raw.setDrafts}
              error={raw.error}
              readOnly={readOnly}
              fixRequired={raw.fixRequired}
              onStartEdit={raw.onStartEdit}
              onApply={raw.onApply}
              onCancel={raw.onCancel}
            />
          </section>
      </div>
    </div>
  );
}
