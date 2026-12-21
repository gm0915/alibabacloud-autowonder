import { useEffect, useRef, useState } from 'react';
import type { CSSProperties } from 'react';
import { Modal } from 'antd';
import { useTranslation } from 'react-i18next';
import type { SdlcStep, SdlcTemplate } from '../../api';
import { StepEditorForm } from './StepEditorForm';
import {
  applyRawJson, buildInitialState, buildStepPayload, rawJsonTexts, serializeStateSnapshot, validateStepEditor,
  type ChecklistEditState, type IssueWarning, type RawJsonIssue, type StepEditorPayload, type StepEditorSection,
  type StepEditorState, type ValidationIssue,
} from './stepEditorModel';
import './step-editor.css';

const CLOSE_ICON = '×';
const EXPAND_ICON = '⛶';
const SECTION_CHECKLIST = 'checklist';
const OVERFLOW_HIDDEN = 'hidden';
const READ_ONLY_ENABLED = 'enabled';
const MODAL_STYLES = { content: { padding: 0, overflow: OVERFLOW_HIDDEN }, body: { padding: 0 } };

const SECTION_DEFS: Array<{ id: StepEditorSection; labelKey: 'stepEditor.nav.basic' | 'stepEditor.nav.checklist' | 'stepEditor.nav.rules' | 'stepEditor.nav.advanced' }> = [
  { id: 'basic', labelKey: 'stepEditor.nav.basic' },
  { id: 'checklist', labelKey: 'stepEditor.nav.checklist' },
  { id: 'rules', labelKey: 'stepEditor.nav.rules' },
  { id: 'advanced', labelKey: 'stepEditor.nav.advanced' },
];

export interface StepEditorModalProps {
  open: boolean;
  mode: 'create' | 'edit';
  step: SdlcStep | null;
  sdlcStatus: SdlcTemplate['status'];
  canWriteSdlc: boolean;
  saving: boolean;
  onClose: () => void;
  onDirtyChange?: (dirty: boolean) => void;
  onSubmit: (payload: StepEditorPayload) => void;
  onDisableFlow: () => Promise<boolean>;
}

interface BannerNotice {
  key: string;
  tone: 'warn' | 'error' | 'ok';
  text: string;
}

function defer(task: () => void) {
  if (typeof window !== 'undefined' && typeof window.requestAnimationFrame === 'function') {
    window.requestAnimationFrame(task);
  } else {
    setTimeout(task, 0);
  }
}

function focusElement(id: string) {
  const el = document.getElementById(id) as HTMLElement | null;
  if (!el) return;
  if (typeof el.scrollIntoView === 'function') el.scrollIntoView({ block: 'center' });
  el.focus({ preventScroll: true });
}

function StepEditorModalInner(props: StepEditorModalProps) {
  const { t } = useTranslation('sdlc');
  const [initial] = useState(() => buildInitialState(props.step));
  const [state, setState] = useState<StepEditorState>(initial.state);
  const [initialSnapshot] = useState(() => serializeStateSnapshot(initial.state));
  const [unlockedInSession, setUnlockedInSession] = useState(false);
  const [unlockedNotice, setUnlockedNotice] = useState(false);
  const [expanded, setExpanded] = useState(false);
  const [activeSection, setActiveSection] = useState<StepEditorSection>('basic');
  const [showErrors, setShowErrors] = useState(false);
  const initialInvalidChecklist = initial.warnings.some(warning => warning.code === 'invalidChecklistJson');
  const initialInvalidPolicy = initial.warnings.some(warning => warning.code === 'invalidPolicyJson');
  const initialLegacy = initial.warnings.some(warning => warning.code === 'legacyChecklist');
  const [rawFixRequired, setRawFixRequired] = useState(initial.rawFixRequired);
  const [rawJsonEditing, setRawJsonEditing] = useState(initial.rawFixRequired);
  const [rawOpen, setRawOpen] = useState(initial.rawFixRequired);
  const [rawDrafts, setRawDraftsState] = useState(() => {
    const texts = rawJsonTexts(initial.state);
    return {
      checklist: initialInvalidChecklist ? initial.rawOverride.checklist : texts.checklist,
      policy: initialInvalidPolicy ? initial.rawOverride.policy : texts.policy,
    };
  });
  const [rawError, setRawError] = useState<RawJsonIssue | null>(null);
  const [appliedWarnings, setAppliedWarnings] = useState<IssueWarning[]>([]);
  const [batchOpen, setBatchOpen] = useState(false);
  const [batchText, setBatchText] = useState('');
  const [batchHint, setBatchHint] = useState(false);
  const [editing, setEditing] = useState<ChecklistEditState | null>(null);
  const [discardOpen, setDiscardOpen] = useState(false);
  const [disableOpen, setDisableOpen] = useState(false);
  const [disabling, setDisabling] = useState(false);
  const scrollRef = useRef<HTMLDivElement>(null);
  const lastFocusRef = useRef<HTMLElement | null>(null);

  const readOnlyReason: 'enabled' | 'member' | null = !props.canWriteSdlc
    ? 'member'
    : props.sdlcStatus === 'ENABLED' && !unlockedInSession
      ? 'enabled'
      : null;
  const readOnly = readOnlyReason !== null;
  const jsonLocked = rawJsonEditing;
  const stateDirty = serializeStateSnapshot(state) !== initialSnapshot;
  const hasUnsaved = stateDirty || rawJsonEditing || batchText.trim().length > 0;
  const onDirtyChangeRef = useRef(props.onDirtyChange);
  useEffect(() => { onDirtyChangeRef.current = props.onDirtyChange; });
  useEffect(() => { onDirtyChangeRef.current?.(hasUnsaved); }, [hasUnsaved]);
  useEffect(() => () => { onDirtyChangeRef.current?.(false); }, []);
  const dirtyLabel = rawJsonEditing
    ? t('stepEditor.dirty.jsonPending')
    : stateDirty
      ? t('stepEditor.dirty.unsaved')
      : batchText.trim().length > 0
        ? t('stepEditor.dirty.batchPending')
        : '';
  const errors = validateStepEditor(state);

  const bannerNotices: BannerNotice[] = [];
  if (unlockedNotice) {
    bannerNotices.push({ key: 'unlocked', tone: 'ok', text: t('stepEditor.notices.unlocked') });
  }
  if (readOnlyReason === 'enabled') {
    bannerNotices.push({ key: 'enabled-readonly', tone: 'warn', text: t('stepEditor.notices.enabledReadOnly') });
  }
  if (readOnlyReason === 'member') {
    bannerNotices.push({ key: 'member-readonly', tone: 'warn', text: t('stepEditor.notices.memberReadOnly') });
  }
  if (initialLegacy || appliedWarnings.some(warning => warning.code === 'legacyChecklist')) {
    bannerNotices.push({ key: 'legacy', tone: 'warn', text: t('stepEditor.warnings.legacyChecklist') });
  }
  if (rawFixRequired && initialInvalidChecklist) {
    bannerNotices.push({ key: 'invalid-checklist', tone: 'error', text: t('stepEditor.warnings.invalidChecklistJson') });
  }
  if (rawFixRequired && initialInvalidPolicy) {
    bannerNotices.push({ key: 'invalid-policy', tone: 'error', text: t('stepEditor.warnings.invalidPolicyJson') });
  }

  const cancelActiveEdit = () => {
    if (!editing) return;
    const { index, field, original } = editing;
    setState(prev => ({
      ...prev,
      checklist: prev.checklist.map((item, i) => {
        if (i !== index) return item;
        if (field === 'text') return { ...item, text: original };
        if (field === 'id') return { ...item, id: original };
        return { ...item, notApplicableWhen: original };
      }),
    }));
    setEditing(null);
  };

  const restoreFocus = () => {
    const target = lastFocusRef.current;
    if (target && typeof target.focus === 'function') target.focus();
  };

  const requestClose = () => {
    if (hasUnsaved) {
      lastFocusRef.current = document.activeElement as HTMLElement | null;
      setDiscardOpen(true);
      return;
    }
    props.onClose();
  };

  useEffect(() => {
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key !== 'Escape') return;
      if (discardOpen) {
        setDiscardOpen(false);
        restoreFocus();
        return;
      }
      if (disableOpen) {
        setDisableOpen(false);
        return;
      }
      if (editing) {
        cancelActiveEdit();
        return;
      }
      if (expanded) {
        setExpanded(false);
        return;
      }
      if (hasUnsaved) {
        lastFocusRef.current = document.activeElement as HTMLElement | null;
        setDiscardOpen(true);
        return;
      }
      props.onClose();
    };
    document.addEventListener('keydown', onKeyDown);
    return () => document.removeEventListener('keydown', onKeyDown);
  }, [discardOpen, disableOpen, editing, expanded, hasUnsaved, props]);

  const goToSection = (section: StepEditorSection) => {
    setActiveSection(section);
    defer(() => {
      const el = document.getElementById(`se-section-${section}`);
      if (el && typeof el.scrollIntoView === 'function') el.scrollIntoView({ block: 'start' });
    });
  };

  const locateIssue = (issue: ValidationIssue) => {
    setActiveSection(issue.section);
    if (issue.editKey) {
      const match = /^(text|id|cond)-(\d+)$/.exec(issue.editKey);
      if (match) {
        const field = match[1] as 'text' | 'id' | 'cond';
        const index = Number(match[2]);
        const item = state.checklist[index];
        if (item) {
          const original = field === 'text'
            ? item.text
            : field === 'id' ? item.id : item.notApplicableWhen;
          setEditing({ index, field, expanded: false, original });
        }
        defer(() => focusElement(`se-${issue.editKey}`));
        return;
      }
    }
    defer(() => focusElement(`se-${issue.target}`));
  };

  const handleNavClick = (section: StepEditorSection) => {
    if (showErrors) {
      const first = errors.find(error => error.section === section);
      if (first) {
        locateIssue(first);
        return;
      }
    }
    goToSection(section);
  };

  const handleScroll = () => {
    const box = scrollRef.current;
    if (!box) return;
    const boxTop = box.getBoundingClientRect().top;
    let selected: StepEditorSection = 'basic';
    SECTION_DEFS.forEach(({ id }) => {
      const el = document.getElementById(`se-section-${id}`);
      if (el && el.getBoundingClientRect().top <= boxTop + 90) selected = id;
    });
    if (box.scrollTop + box.clientHeight >= box.scrollHeight - 3) selected = 'advanced';
    setActiveSection(prev => (prev === selected ? prev : selected));
  };

  const toggleExpanded = (next: boolean) => {
    const top = scrollRef.current?.scrollTop ?? 0;
    setExpanded(next);
    defer(() => {
      if (scrollRef.current) scrollRef.current.scrollTop = top;
    });
  };

  const setRawDrafts = (drafts: { checklist: string; policy: string }) => {
    setRawDraftsState(drafts);
    setRawError(null);
  };

  const startRawEdit = () => {
    if (readOnly || rawFixRequired) return;
    const texts = rawJsonTexts(state);
    setRawDraftsState(texts);
    setRawError(null);
    setEditing(null);
    setRawJsonEditing(true);
  };

  const applyRawEdit = () => {
    if (readOnly) return;
    const result = applyRawJson(rawDrafts.checklist, rawDrafts.policy);
    if (!result.ok) {
      setRawError(result.issue);
      return;
    }
    setState(prev => ({ ...prev, checklist: result.checklist, policy: result.policy }));
    setEditing(null);
    setRawJsonEditing(false);
    setRawFixRequired(false);
    setRawError(null);
    setAppliedWarnings(result.warnings);
  };

  const cancelRawEdit = () => {
    if (readOnly || rawFixRequired) return;
    setRawJsonEditing(false);
    setRawError(null);
  };

  const handleSave = () => {
    if (readOnly || props.saving) return;
    if (rawJsonEditing || rawFixRequired) {
      setRawOpen(true);
      setRawError({ block: 'policy', code: 'applyBeforeSave' });
      setActiveSection('advanced');
      defer(() => focusElement('se-json-apply'));
      return;
    }
    if (batchText.trim()) {
      setBatchOpen(true);
      setBatchHint(true);
      setActiveSection('checklist');
      defer(() => focusElement('se-batch-text'));
      return;
    }
    setShowErrors(true);
    const nextErrors = validateStepEditor(state);
    if (nextErrors.length > 0) {
      locateIssue(nextErrors[0]);
      return;
    }
    props.onSubmit(buildStepPayload(state, props.mode));
  };

  const confirmDisableFlow = async () => {
    if (disabling) return;
    setDisabling(true);
    try {
      const ok = await props.onDisableFlow();
      setDisableOpen(false);
      if (ok) {
        setUnlockedInSession(true);
        setUnlockedNotice(true);
      }
    } catch {
      setDisableOpen(false);
    } finally {
      setDisabling(false);
    }
  };

  const renderNav = () => SECTION_DEFS.map(({ id, labelKey }) => {
    const errorCount = showErrors ? errors.filter(error => error.section === id).length : 0;
    return (
      <button
        key={id}
        type="button"
        data-nav={id}
        className={`se-nav-btn${activeSection === id ? ' se-active' : ''}`}
        aria-current={activeSection === id ? 'location' : undefined}
        onClick={() => handleNavClick(id)}
      >
        <span>{t(labelKey)}</span>
        {errorCount > 0 ? (
          <span className="se-nav-count se-nav-count--err">
            {t('stepEditor.nav.errorCount', { count: errorCount })}
          </span>
        ) : id === SECTION_CHECKLIST ? (
          <span className="se-nav-count">
            {t('stepEditor.checklist.itemCount', { count: state.checklist.length })}
          </span>
        ) : null}
      </button>
    );
  });

  const modalStyle: CSSProperties = { top: expanded ? 12 : 24, maxWidth: expanded ? 'none' : 'calc(100vw - 16px)' };
  const title = t(props.mode === 'edit' ? 'stepEditor.title.edit' : 'stepEditor.title.create');
  const banner = (
    <div id="se-banner" role="status" aria-live="polite">
      {bannerNotices.map(notice => (
        <div key={notice.key} className={`se-notice se-notice--${notice.tone}`}>
          {notice.text}
        </div>
      ))}
    </div>
  );

  return (
    <Modal
      open={props.open}
      footer={null}
      closable={false}
      maskClosable={false}
      keyboard={false}
      width={expanded ? 'calc(100vw - 24px)' : 960}
      style={modalStyle}
      styles={MODAL_STYLES}
      rootClassName="se-modal-root"
      destroyOnClose
    >
      <section className={`se-editor${expanded ? ' se-editor--expanded' : ''}`} aria-label={title}>
        <header className="se-editor-head">
          <strong>{title}</strong>
          <span className="se-muted" id="se-dirty-state">{dirtyLabel}</span>
          {readOnly && (
            <span className="se-badge" id="se-readonly-tag">
              {t(readOnlyReason === READ_ONLY_ENABLED ? 'stepEditor.readOnlyTag.enabled' : 'stepEditor.readOnlyTag.member')}
            </span>
          )}
          {readOnlyReason === READ_ONLY_ENABLED && (
            <button
              type="button"
              className="se-btn se-btn--small"
              id="se-disable-flow"
              disabled={disabling}
              onClick={() => setDisableOpen(true)}
            >
              {t('stepEditor.disableFlow.button')}
            </button>
          )}
          <div className="se-head-ops se-spacer">
            <button
              type="button"
              className="se-icon-btn"
              id="se-fullscreen"
              title={t(expanded ? 'stepEditor.expandEditor.exit' : 'stepEditor.expandEditor.enter')}
              aria-label={t(expanded ? 'stepEditor.expandEditor.exit' : 'stepEditor.expandEditor.enter')}
              onClick={() => toggleExpanded(!expanded)}
            >
              {EXPAND_ICON}
            </button>
            <button
              type="button"
              className="se-icon-btn"
              id="se-close"
              title={t('stepEditor.close')}
              aria-label={t('stepEditor.close')}
              onClick={requestClose}
            >
              {CLOSE_ICON}
            </button>
          </div>
        </header>
        <nav className="se-tab-nav" data-testid="step-editor-tab-nav" aria-label={t('stepEditor.nav.tabsLabel')}>
          {renderNav()}
        </nav>
        <div className="se-editor-work">
          <nav className="se-section-nav" data-testid="step-editor-section-nav" aria-label={t('stepEditor.nav.label')}>
            {renderNav()}
          </nav>
          <StepEditorForm
            state={state}
            setState={setState}
            readOnly={readOnly}
            jsonLocked={jsonLocked}
            showErrors={showErrors}
            errors={errors}
            editing={editing}
            setEditing={setEditing}
            batch={{
              open: batchOpen,
              setOpen: (open: boolean) => {
                setBatchOpen(open);
                if (!open) setBatchHint(false);
              },
              text: batchText,
              setText: setBatchText,
              hint: batchHint,
              setHint: setBatchHint,
            }}
            raw={{
              open: rawOpen,
              setOpen: setRawOpen,
              editing: rawJsonEditing,
              drafts: rawDrafts,
              setDrafts: setRawDrafts,
              error: rawError,
              fixRequired: rawFixRequired,
              onStartEdit: startRawEdit,
              onApply: applyRawEdit,
              onCancel: cancelRawEdit,
            }}
            scrollRef={scrollRef}
            onScroll={handleScroll}
            banner={banner}
          />
        </div>
        <footer className="se-editor-footer">
          {showErrors && errors.length > 0 ? (
            <button
              type="button"
              className="se-link se-footer-state se-footer-state--error"
              onClick={() => locateIssue(errors[0])}
            >
              {t('stepEditor.footer.errorSummary', { count: errors.length })}
            </button>
          ) : (
            <span className="se-footer-state">
              {readOnly ? t('stepEditor.footer.readOnly') : t('stepEditor.footer.ready')}
            </span>
          )}
          <button type="button" className="se-btn" disabled={props.saving} onClick={requestClose}>
            {t('actions.cancel')}
          </button>
          <button
            type="button"
            className="se-btn se-btn--primary"
            id="se-save"
            disabled={readOnly || props.saving}
            onClick={handleSave}
          >
            {t('stepEditor.footer.save')}
          </button>
        </footer>
      </section>
      {discardOpen && (
        <div className="se-dialog-mask">
          <section className="se-confirm" role="dialog" aria-modal="true" aria-labelledby="se-discard-title">
            <h2 id="se-discard-title">{t('stepEditor.discard.title')}</h2>
            <p>{t('stepEditor.discard.content')}</p>
            <div className="se-confirm-actions">
              <button
                type="button"
                className="se-btn"
                autoFocus
                onClick={() => {
                  setDiscardOpen(false);
                  restoreFocus();
                }}
              >
                {t('stepEditor.discard.keepEditing')}
              </button>
              <button
                type="button"
                className="se-btn"
                onClick={() => {
                  setDiscardOpen(false);
                  props.onClose();
                }}
              >
                {t('stepEditor.discard.discardChanges')}
              </button>
            </div>
          </section>
        </div>
      )}
      {disableOpen && (
        <div className="se-dialog-mask">
          <section className="se-confirm" role="dialog" aria-modal="true" aria-labelledby="se-disable-title">
            <h2 id="se-disable-title">{t('stepEditor.disableFlow.confirmTitle')}</h2>
            <p>{t('stepEditor.disableFlow.confirmContent')}</p>
            <div className="se-confirm-actions">
              <button type="button" className="se-btn" disabled={disabling} onClick={() => setDisableOpen(false)}>
                {t('stepEditor.disableFlow.confirmCancel')}
              </button>
              <button
                type="button"
                className="se-btn se-btn--primary"
                disabled={disabling}
                onClick={() => { void confirmDisableFlow(); }}
              >
                {t('stepEditor.disableFlow.confirmOk')}
              </button>
            </div>
          </section>
        </div>
      )}
    </Modal>
  );
}

export function StepEditorModal(props: StepEditorModalProps) {
  if (!props.open) return null;
  return <StepEditorModalInner key={props.step?.id ?? 'create'} {...props} />;
}
