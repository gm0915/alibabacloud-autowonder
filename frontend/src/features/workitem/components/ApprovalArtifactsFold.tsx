import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { formatNumber } from '@/shared/i18n/format';
import { findArtifactForPath } from '@/shared/lib/artifactLinking';
import type { Artifact } from '@/shared/types/workitem';
import { artifactCategories, artifactsForReadingCategory } from '../artifactGrouping';
import { ArtifactPreviewModal } from './ArtifactPreviewModal';
import { ArtifactRow, ArtifactRows } from './ArtifactRows';

type UnmatchedEvidence =
  | { key: string; artifact: Artifact }
  | { key: string; text: string }
  | { key: string; plain: string };

function readApprovalContext(context: unknown): { fingerprint: string; evidenceRefs: unknown[] } {
  if (context == null || typeof context !== 'object' || Array.isArray(context)) {
    return { fingerprint: '', evidenceRefs: [] };
  }
  const record = context as Record<string, unknown>;
  const rawRefs = record.evidenceRefs;
  const evidenceRefs = rawRefs == null || rawRefs === '' ? [] : Array.isArray(rawRefs) ? rawRefs : [rawRefs];
  return { fingerprint: typeof record.fingerprint === 'string' ? record.fingerprint : '', evidenceRefs };
}

export function ApprovalArtifactsFold({ dispatchId, context, artifacts = [] }: {
  dispatchId?: string | number | null;
  context?: unknown;
  artifacts?: Artifact[];
}) {
  const { t } = useTranslation('workitem');
  const [previewArtifact, setPreviewArtifact] = useState<Artifact | null>(null);
  const { fingerprint, evidenceRefs } = readApprovalContext(context);
  const dispatchArtifacts = dispatchId == null
    ? []
    : artifacts.filter(artifact => artifact.dispatchId != null && String(artifact.dispatchId) === String(dispatchId));
  const mainArtifacts = artifactCategories
    .filter(category => category.key !== 'runtime')
    .flatMap(category => artifactsForReadingCategory(dispatchArtifacts, category.key));
  const mainIds = new Set(mainArtifacts.map(artifact => String(artifact.id)));
  const evidenceIds = new Set<string>();
  const unmatched: UnmatchedEvidence[] = [];
  const seen = new Set<string>();
  const describePlain = (value: unknown): string => {
    if (typeof value === 'boolean') return value ? t('dispatchRequests.yes') : t('dispatchRequests.no');
    if (typeof value === 'number') return formatNumber(value);
    if (typeof value === 'string') return value;
    return JSON.stringify(value) ?? String(value);
  };
  evidenceRefs.forEach((ref, index) => {
    if (typeof ref !== 'string') {
      if (ref != null) unmatched.push({ key: `plain:${index}`, plain: describePlain(ref) });
      return;
    }
    if (!ref.trim()) return;
    const matched = findArtifactForPath(ref, dispatchArtifacts);
    if (matched) {
      const id = String(matched.id);
      if (mainIds.has(id)) {
        evidenceIds.add(id);
        return;
      }
      const key = `artifact:${id}`;
      if (seen.has(key)) return;
      seen.add(key);
      unmatched.push({ key, artifact: matched });
      return;
    }
    const key = `missing:${ref}`;
    if (seen.has(key)) return;
    seen.add(key);
    unmatched.push({ key, text: ref });
  });
  const hasFingerprint = fingerprint.trim() !== '';
  const unmatchedRows = unmatched.map(entry => {
    if ('artifact' in entry) {
      return (
        <ArtifactRow
          key={entry.key}
          artifact={entry.artifact}
          nameLayout="fill"
          onPreview={artifact => setPreviewArtifact(artifact)}
        />
      );
    }
    if ('text' in entry) {
      return (
        <ArtifactRow
          key={entry.key}
          name={entry.text}
          disabledReason={t('dispatchRequests.evidenceUnavailable')}
          nameLayout="fill"
        />
      );
    }
    return <div key={entry.key} className="artifact-evidence-plain">{entry.plain}</div>;
  });
  return <>
    <details className="artifact-fold" open>
      <summary>
        <span className="step-artifacts-title">{t('dispatchRequests.deliveryArtifacts')}</span>
        <span className="step-artifacts-count">{t('dispatchRequests.deliveryArtifactsCount', { count: mainArtifacts.length })}</span>
      </summary>
      <div className="artifact-fold-body">
        {mainArtifacts.length > 0 ? (
          <div className={`step-artifacts-list${mainArtifacts.length > 5 ? ' is-scroll' : ''}`}>
            <ArtifactRows
              artifacts={mainArtifacts}
              evidence={evidenceIds}
              nameLayout="fill"
              onPreview={artifact => setPreviewArtifact(artifact)}
            />
          </div>
        ) : (
          <div className="step-artifacts-empty">{t('dispatchRequests.deliveryArtifactsEmpty')}</div>
        )}
        {(hasFingerprint || unmatched.length > 0) && (
          <div className="artifact-fold-meta">
            {hasFingerprint && (
              <div className="ctx-row">
                <div className="ctx-k">{t('dispatchRequests.version')}</div>
                <div className="ctx-v mono">{fingerprint}</div>
              </div>
            )}
            {unmatched.length > 0 && (
              <div className="ctx-row">
                <div className="ctx-k">{t('dispatchRequests.unmatchedEvidence')}</div>
                <div className="ctx-v">
                  <div className="delivery-artifact-list">
                    {unmatchedRows}
                  </div>
                </div>
              </div>
            )}
          </div>
        )}
      </div>
    </details>
    {previewArtifact && <ArtifactPreviewModal open artifact={previewArtifact} onClose={() => setPreviewArtifact(null)} />}
  </>;
}
