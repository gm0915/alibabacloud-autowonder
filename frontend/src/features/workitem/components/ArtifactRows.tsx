import { useTranslation } from 'react-i18next';
import { Button, Spin, Tooltip, Typography } from 'antd';
import { AwStrokeIcon } from '@/shared/ui/AwStrokeIcon';
import { formatNumber } from '@/shared/i18n/format';
import { basename } from '@/shared/lib/artifactLinking';
import type { Artifact } from '@/shared/types/workitem';
import { getArtifactDownloadUrl } from '../api';
import { artifactTypeLabel } from '../runtimeLabels';

const { Text } = Typography;

export async function downloadArtifact(artifact: Artifact) {
  const url = await getArtifactDownloadUrl(artifact.id);
  const link = document.createElement('a');
  link.href = url;
  link.download = basename(artifact.name);
  link.rel = 'noreferrer';
  link.style.display = 'none';
  document.body.appendChild(link);
  link.click();
  link.remove();
}

export function formatFileSize(size: number): string {
  if (size < 1024) return `${formatNumber(size)} B`;
  if (size < 1024 * 1024) return `${formatNumber(size / 1024, { minimumFractionDigits: 1, maximumFractionDigits: 1 })} KB`;
  return `${formatNumber(size / 1024 / 1024, { minimumFractionDigits: 1, maximumFractionDigits: 1 })} MB`;
}

type ArtifactEvidence = boolean | ReadonlySet<string>;

function isEvidenceRow(evidence: ArtifactEvidence | undefined, artifact: Artifact): boolean {
  return evidence === true || (typeof evidence === 'object' && evidence.has(String(artifact.id)));
}

export function ArtifactRow({
  artifact,
  name,
  evidence = false,
  disabledReason,
  nameLayout = 'default',
  onPreview,
  group,
}: {
  artifact?: Artifact;
  name?: string;
  evidence?: boolean;
  disabledReason?: string;
  nameLayout?: 'default' | 'fill';
  onPreview?: (artifact: Artifact, group: Artifact[]) => void;
  group?: Artifact[];
}) {
  const { t } = useTranslation('workitem');
  const displayName = artifact ? artifact.name : name ?? '';
  const disabled = Boolean(disabledReason) || !artifact;
  const fullPathTitle = nameLayout === 'fill' ? displayName : undefined;
  const meta = artifact
    ? (artifact.size != null
        ? t('artifacts.meta', { size: formatFileSize(artifact.size), type: artifactTypeLabel(artifact.type) })
        : artifactTypeLabel(artifact.type))
    : t('dispatchRequests.evidenceUnregistered');
  const row = (
    <div className="delivery-artifact-row" title={fullPathTitle}>
      <AwStrokeIcon name="file" size={14} className="delivery-artifact-icon" />
      {disabled ? (
        <span className="delivery-artifact-name is-static" title={fullPathTitle}>{basename(displayName)}</span>
      ) : (
        <button
          type="button"
          className="delivery-artifact-name"
          title={fullPathTitle}
          aria-label={t('artifacts.openName', { name: displayName })}
          onClick={() => artifact && onPreview?.(artifact, group ?? [artifact])}
        >
          {basename(displayName)}
        </button>
      )}
      <span className="delivery-artifact-meta">
        {artifact ? meta : <span className="artifact-unregistered-tag">{meta}</span>}
        {evidence && artifact && <span className="artifact-evidence-tag">{t('dispatchRequests.artifactEvidenceTag')}</span>}
      </span>
      <Button
        type="text"
        size="small"
        disabled={disabled}
        title={disabledReason || undefined}
        aria-label={t('artifacts.previewName', { name: displayName })}
        icon={<AwStrokeIcon name="eye" />}
        onClick={disabled ? undefined : () => artifact && onPreview?.(artifact, group ?? [artifact])}
      />
      <Button
        type="text"
        size="small"
        disabled={disabled}
        title={disabledReason || undefined}
        aria-label={t('artifacts.downloadName', { name: displayName })}
        icon={<AwStrokeIcon name="dl" />}
        onClick={disabled || !artifact ? undefined : () => void downloadArtifact(artifact)}
      />
    </div>
  );
  if (disabled) {
    return <>
      <Tooltip title={displayName}>{row}</Tooltip>
      {disabledReason && <div className="delivery-artifact-note">{disabledReason}</div>}
    </>;
  }
  return <Tooltip title={displayName}>{row}</Tooltip>;
}

export function ArtifactRows({
  artifacts,
  loading,
  onPreview,
  evidence,
  nameLayout = 'default',
}: {
  artifacts: Artifact[];
  loading?: boolean;
  onPreview: (artifact: Artifact, group: Artifact[]) => void;
  evidence?: ArtifactEvidence;
  nameLayout?: 'default' | 'fill';
}) {
  const { t } = useTranslation('workitem');
  if (loading) {
    return <Spin size="small" />;
  }
  if (artifacts.length === 0) {
    return <Text type="secondary" style={{ fontSize: 'var(--aw-fs-table)' }}>{t('artifacts.none')}</Text>;
  }
  return (
    <div className="delivery-artifact-list">
      {artifacts.map((artifact) => (
        <ArtifactRow
          key={String(artifact.id)}
          artifact={artifact}
          evidence={isEvidenceRow(evidence, artifact)}
          nameLayout={nameLayout}
          onPreview={onPreview}
          group={artifacts}
        />
      ))}
    </div>
  );
}
