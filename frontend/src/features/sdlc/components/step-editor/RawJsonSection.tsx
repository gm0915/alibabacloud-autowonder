import { useTranslation } from 'react-i18next';
import {
  rawJsonTexts, serializeGatePolicy,
  type RawJsonIssue, type StepEditorState,
} from './stepEditorModel';

const CHECKLIST_LABEL = 'checklistJson';
const POLICY_LABEL = 'gatePolicyJson';
const ARRAY_TYPE = 'array';
const OBJECT_TYPE = 'object';

export interface RawJsonSectionProps {
  state: StepEditorState;
  open: boolean;
  setOpen: (open: boolean) => void;
  editing: boolean;
  drafts: { checklist: string; policy: string };
  setDrafts: (drafts: { checklist: string; policy: string }) => void;
  error: RawJsonIssue | null;
  readOnly: boolean;
  fixRequired: boolean;
  onStartEdit: () => void;
  onApply: () => void;
  onCancel: () => void;
}

export function RawJsonSection({
  state,
  open,
  setOpen,
  editing,
  drafts,
  setDrafts,
  error,
  readOnly,
  fixRequired,
  onStartEdit,
  onApply,
  onCancel,
}: RawJsonSectionProps) {
  const { t } = useTranslation('sdlc');
  const preview = rawJsonTexts(state);
  const serializedPolicy = serializeGatePolicy(state.policy);
  const extraCount = Object.keys(serializedPolicy).filter(key => ![
    'checklistRequired', 'requiredArtifacts', 'verificationCommands', 'gitDelivery',
    'humanApprovalRequired', 'humanApprovers', 'askWhenUnclear',
  ].includes(key)).length;

  return (
    <details
      className="se-json"
      id="se-json-details"
      open={open}
      onToggle={event => setOpen(event.currentTarget.open)}
    >
      <summary>
        {t('stepEditor.advanced.rawJson.summary')}
        {extraCount > 0 && (
          <span className="se-muted">
            {t('stepEditor.advanced.rawJson.extraCount', { count: extraCount })}
          </span>
        )}
      </summary>
      <p className="se-hint">
        {editing
          ? t('stepEditor.advanced.rawJson.editingHint')
          : t('stepEditor.advanced.rawJson.hint')}
      </p>
      {!editing && (
        <div id="se-json-preview">
          <div className="se-json-block">
            <div className="se-json-label">
              {CHECKLIST_LABEL} <span>{ARRAY_TYPE}</span>
            </div>
            <pre id="se-checklist-preview">{preview.checklist}</pre>
          </div>
          <div className="se-json-block">
            <div className="se-json-label">
              {POLICY_LABEL} <span>{OBJECT_TYPE}</span>
            </div>
            <pre id="se-policy-preview">{preview.policy}</pre>
          </div>
        </div>
      )}
      {editing && (
        <div id="se-json-edit">
          <div className="se-json-block">
            <label className="se-json-label" htmlFor="se-edit-checklist">
              {CHECKLIST_LABEL} <span>{ARRAY_TYPE}</span>
            </label>
            <textarea
              id="se-edit-checklist"
              className="se-textarea se-json-input"
              spellCheck={false}
              aria-label={CHECKLIST_LABEL}
              value={drafts.checklist}
              disabled={readOnly}
              onChange={event => setDrafts({ ...drafts, checklist: event.target.value })}
            />
          </div>
          <div className="se-json-block">
            <label className="se-json-label" htmlFor="se-edit-policy">
              {POLICY_LABEL} <span>{OBJECT_TYPE}</span>
            </label>
            <textarea
              id="se-edit-policy"
              className="se-textarea se-json-input"
              spellCheck={false}
              aria-label={POLICY_LABEL}
              value={drafts.policy}
              disabled={readOnly}
              onChange={event => setDrafts({ ...drafts, policy: event.target.value })}
            />
          </div>
        </div>
      )}
      {error && (
        <div id="se-json-error" className="se-error" role="alert">
          {t(`stepEditor.advanced.rawJson.errors.${error.code}`, error.params)}
        </div>
      )}
      <div className="se-json-actions">
        {!editing && (
          <button
            type="button"
            className="se-btn se-btn--small"
            id="se-json-start"
            disabled={readOnly}
            onClick={onStartEdit}
          >
            {t('stepEditor.advanced.rawJson.edit')}
          </button>
        )}
        {editing && (
          <>
            <button
              type="button"
              className="se-btn se-btn--small se-btn--primary"
              id="se-json-apply"
              disabled={readOnly}
              onClick={onApply}
            >
              {t('stepEditor.advanced.rawJson.apply')}
            </button>
            {!fixRequired && (
              <button
                type="button"
                className="se-btn se-btn--small"
                id="se-json-cancel"
                disabled={readOnly}
                onClick={onCancel}
              >
                {t('stepEditor.advanced.rawJson.cancel')}
              </button>
            )}
          </>
        )}
      </div>
    </details>
  );
}
