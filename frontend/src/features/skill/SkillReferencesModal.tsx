import { Alert, Button, Modal, Spin, Tag } from 'antd';
import {
  CheckCircleOutlined, ExportOutlined, ReloadOutlined, WarningOutlined,
} from '@ant-design/icons';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { ApiError } from '@/shared/types/common';
import { useAuthStore } from '@/shared/auth/store';
import { i18n } from '@/shared/i18n';
import { listSkillReferences } from './api';
import {
  buildAgentEditLink,
  deriveAgentReferenceState,
  isConsistentSkillReferencesResult,
  normalizeSkillReferences,
  type AgentReferenceViewState,
} from './references';
import './SkillReferencesModal.css';

export interface SkillReferenceTarget {
  id: number;
  name: string;
}

interface SkillReferencesModalProps {
  open: boolean;
  skill: SkillReferenceTarget | null;
  onClose: () => void;
  returnFocus?: HTMLElement | null;
}

export function SkillReferencesModal({ open, skill, onClose, returnFocus }: SkillReferencesModalProps) {
  const { t } = useTranslation('skill');
  const workspaceId = useAuthStore((state) => state.currentWorkspace?.id ?? null);
  const accessLevel = useAuthStore((state) => state.accessLevel);
  const readOnlyDomains = useAuthStore((state) => state.readOnlyDomains);
  const canRead = accessLevel === 'READ_WRITE' || accessLevel === 'ADMIN';
  const agentWritable = canRead && (accessLevel === 'ADMIN' || !readOnlyDomains.includes('AGENT'));
  const skillIdValid = Boolean(skill && Number.isSafeInteger(skill.id) && skill.id > 0);

  const referencesErrorText = (error: unknown): string => {
    const code = error && typeof error === 'object' && 'code' in error
      ? String((error as { code?: unknown }).code ?? '')
      : '';
    const message = error instanceof Error ? error.message.trim() : '';
    if (code === '10403' || code === '11001' || code === '12008') {
      return t('references.loadFailedPermission');
    }
    if (code === '10404' || /\b404\b/.test(message)) {
      return t('references.loadFailedUnsupported');
    }
    if (/timeout|timed out|ECONNABORTED|504/i.test(message)) {
      return t('references.loadFailedTimeout');
    }
    return message || t('references.loadFailedGeneric');
  };

  const query = useQuery({
    queryKey: ['skill', workspaceId, 'references', skill?.id],
    queryFn: async ({ signal }) => {
      if (!skill) {
        throw new ApiError('10000', i18n.t('skill:references.loadFailed'), null);
      }
      const data = await listSkillReferences(skill.id, signal);
      if (!isConsistentSkillReferencesResult(data)) {
        throw new ApiError('10000', i18n.t('skill:references.loadFailed'), null);
      }
      return data;
    },
    enabled: open && Boolean(workspaceId) && skillIdValid && canRead,
    staleTime: 0,
    refetchOnMount: 'always',
    retry: false,
    gcTime: 0,
  });

  const loaded = canRead && workspaceId !== null && skillIdValid && !query.isError && query.data
    ? normalizeSkillReferences(query.data)
    : null;
  const empty = loaded !== null && loaded.length === 0;
  const skillName = skill?.name ?? '';
  const title = empty ? t('references.titleEmpty') : t('references.titleInUse');

  const restoreFocus = () => {
    if (!returnFocus) return;
    setTimeout(() => {
      if (returnFocus.isConnected) returnFocus.focus();
    }, 0);
  };

  const handleClose = () => {
    onClose();
    restoreFocus();
  };

  const handleRefresh = () => {
    if (!canRead || workspaceId === null || !skillIdValid || query.isFetching) return;
    void query.refetch();
  };

  const renderVersionTag = (
    ref: { versionNo?: number | null } | null,
    kind: 'live' | 'pending' | 'draft',
  ) => {
    if (!ref) return null;
    const hasVersion = typeof ref.versionNo === 'number' && Number.isFinite(ref.versionNo);
    let label: string;
    if (kind === 'live') {
      label = hasVersion ? t('references.liveVersion', { version: ref.versionNo }) : t('references.live');
      return <Tag color="green">{label}</Tag>;
    }
    if (kind === 'pending') {
      label = hasVersion ? t('references.pendingVersion', { version: ref.versionNo }) : t('references.pending');
      return <Tag color="orange">{label}</Tag>;
    }
    label = hasVersion ? t('references.draftVersion', { version: ref.versionNo }) : t('references.draft');
    return <Tag>{label}</Tag>;
  };

  const renderAction = (state: AgentReferenceViewState) => {
    if (state.lockedPending) {
      return <span className="ref-wait">{t('references.waitReview')}</span>;
    }
    if (state.unknownState) {
      return <span className="ref-wait">{t('references.unknownState')}</span>;
    }
    if (!agentWritable) {
      return <span className="ref-wait">{t('references.agentReadOnlyAction')}</span>;
    }
    if (!state.action || !skill) return null;
    const link = buildAgentEditLink(state.agentId, workspaceId, skill.id);
    if (!link) {
      return <span className="ref-wait">{t('references.invalidLink')}</span>;
    }
    const displayName = state.agentName?.trim()
      ? state.agentName
      : t('references.unnamedAgent', { id: state.agentId });
    const isReview = state.action === 'reviewDraft';
    return (
      <a
        className="ref-go"
        href={link}
        target="_blank"
        rel="noopener noreferrer"
        aria-label={isReview
          ? t('references.reviewDraftAria', { name: displayName })
          : t('references.configureAria', { name: displayName })}
      >
        {isReview ? t('references.reviewDraft') : t('references.configure')}
        <ExportOutlined aria-hidden="true" />
      </a>
    );
  };

  const renderAgentRow = (state: AgentReferenceViewState) => {
    const displayName = state.agentName?.trim()
      ? state.agentName
      : t('references.unnamedAgent', { id: state.agentId });
    const idSuffix = `#${state.agentId}`;
    const liveTag = renderVersionTag(state.online, 'live');
    const pendingTag = state.unbound ? null : renderVersionTag(state.pending, 'pending');
    const draftTag = state.unbound ? null : renderVersionTag(state.draft, 'draft');
    return (
      <div role="listitem" className="ref-row" key={state.agentId}>
        <div className="ref-name">
          {displayName}
          {state.agentName?.trim() ? <span>{idSuffix}</span> : null}
        </div>
        <div className="ref-tags">
          {liveTag}
          {pendingTag}
          {draftTag}
          {state.unbound && (
            <small>
              {state.lockedPending
                ? t('references.removalInReview')
                : t('references.removedInDraft')}
            </small>
          )}
        </div>
        {renderAction(state)}
      </div>
    );
  };

  const renderContent = () => {
    if (!skillIdValid) {
      return (
        <Alert
          type="error"
          showIcon
          message={t('references.loadFailed')}
          description={t('references.invalidSkillId')}
        />
      );
    }
    if (!canRead) {
      return (
        <Alert
          type="error"
          showIcon
          message={t('references.loadFailed')}
          description={t('references.loadFailedPermission')}
        />
      );
    }
    if (workspaceId === null) {
      return (
        <Alert
          type="error"
          showIcon
          message={t('references.loadFailed')}
          description={t('references.loadFailedGeneric')}
        />
      );
    }
    if (query.isError) {
      return (
        <Alert
          type="error"
          showIcon
          message={t('references.loadFailed')}
          description={referencesErrorText(query.error)}
        />
      );
    }
    if (loaded === null) {
      return (
        <div className="ref-loading">
          <Spin size="small" />
          <span>{t('references.loading')}</span>
        </div>
      );
    }
    if (empty) {
      return (
        <div className="ref-summary">
          {t('references.summaryEmpty', { name: skillName })}
        </div>
      );
    }
    const states = loaded.map(deriveAgentReferenceState);
    return (
      <>
        <div className="ref-summary">
          {t('references.summaryInUse', { name: skillName, count: loaded.length })}
        </div>
        {!agentWritable && (
          <Alert
            className="ref-readonly"
            type="info"
            showIcon
            message={t('references.agentReadOnlyNotice')}
          />
        )}
        <div
          className="ref-table"
          role="list"
          aria-label={t('references.listLabel')}
          tabIndex={0}
        >
          <div className="ref-row ref-head" aria-hidden="true">
            <span>{t('references.columnAgent')}</span>
            <span>{t('references.columnVersions')}</span>
            <span>{t('references.columnAction')}</span>
          </div>
          {states.map((state) => renderAgentRow(state))}
        </div>
        <div className="ref-note">{t('references.note')}</div>
      </>
    );
  };

  return (
    <Modal
      centered
      width={666}
      open={open}
      onCancel={handleClose}
      className="refs-dialog"
      destroyOnHidden
      focusTriggerAfterClose={false}
      afterOpenChange={(visible) => {
        if (!visible) restoreFocus();
      }}
      closable={{ 'aria-label': t('references.close') }}
      title={(
        <span className="ref-title">
          {empty
            ? <CheckCircleOutlined aria-hidden="true" style={{ color: 'var(--aw-success)' }} />
            : <WarningOutlined aria-hidden="true" style={{ color: 'var(--aw-warning)' }} />}
          <span>{title}</span>
        </span>
      )}
      footer={(
        <div className="ref-foot">
          <Button
            icon={<ReloadOutlined aria-hidden="true" />}
            onClick={handleRefresh}
            loading={query.isFetching}
            disabled={!canRead || workspaceId === null || !skillIdValid || query.isFetching}
          >
            {t('references.refresh')}
          </Button>
          <Button type="primary" onClick={handleClose}>
            {empty ? t('references.backToList') : t('references.close')}
          </Button>
        </div>
      )}
    >
      {renderContent()}
    </Modal>
  );
}
