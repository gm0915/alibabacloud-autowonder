import { useTranslation } from 'react-i18next';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { Button, Modal, Tooltip } from 'antd';
import { AwStrokeIcon } from '@/shared/ui/AwStrokeIcon';
import { FilePreview } from '@/shared/ui/FilePreview';
import type { Artifact } from '@/shared/types/workitem';
import { getArtifactDownloadUrl, getArtifactPreviewBlob } from '../api';
import './ArtifactPreviewModal.css';

interface ArtifactPreviewModalProps {
  open: boolean;
  artifact: Artifact | null;
  /** Ordered images of the current group; omit to preview a single artifact. */
  artifacts?: Artifact[];
  onClose: () => void;
}

export function ArtifactPreviewModal({ open, artifact, artifacts, onClose }: ArtifactPreviewModalProps) {
  const { t } = useTranslation('workitem');
  const [downloadUrl, setDownloadUrl] = useState<string | null>(null);
  const [fullscreen, setFullscreen] = useState(false);
  const [index, setIndex] = useState(0);
  const pagingArtifacts = useMemo(
    () => (artifacts && artifacts.length > 0 ? artifacts : artifact ? [artifact] : []),
    [artifacts, artifact],
  );
  const canPage = pagingArtifacts.length > 1;
  const current = pagingArtifacts[index] ?? artifact;
  useEffect(() => { if (!open) setFullscreen(false); }, [open]);
  useEffect(() => {
    if (!open) return;
    setIndex(Math.max(0, pagingArtifacts.findIndex(item => item.id === artifact?.id)));
  }, [open, artifact, pagingArtifacts]);
  useEffect(() => {
    if (!open || !canPage) return;
    const paginate = (event: KeyboardEvent) => {
      if (event.key === 'ArrowLeft') setIndex(value => Math.max(0, value - 1));
      else if (event.key === 'ArrowRight') setIndex(value => Math.min(pagingArtifacts.length - 1, value + 1));
    };
    document.addEventListener('keydown', paginate);
    return () => document.removeEventListener('keydown', paginate);
  }, [open, canPage, pagingArtifacts.length]);
  useEffect(() => {
    if (!open || !fullscreen) return;
    const restore = (event: KeyboardEvent) => {
      if (event.key === 'Escape') setFullscreen(false);
    };
    document.addEventListener('keydown', restore);
    return () => document.removeEventListener('keydown', restore);
  }, [open, fullscreen]);
  const id = current?.id;
  const loadBlob = useCallback(() => getArtifactPreviewBlob(id!), [id]);
  useEffect(() => {
    let cancelled = false;
    setDownloadUrl(null);
    if (open && id != null) {
      getArtifactDownloadUrl(id).then(url => { if (!cancelled) setDownloadUrl(url); }).catch(() => undefined);
    }
    return () => { cancelled = true; };
  }, [id, open]);

  const fullscreenLabel = t(fullscreen ? 'detail.exitFullscreen' : 'detail.fullscreen');
  const filename = current?.name ?? t('artifacts.preview');
  return <Modal title={<div className="aw-artifact-preview-title">
    <AwStrokeIcon name="file" size={14} />
    <span className="aw-artifact-preview-name" title={filename}>{filename}</span>
    {canPage && <span className="aw-artifact-preview-position" data-testid="artifact-preview-position">
      {t('artifacts.position', { index: index + 1, total: pagingArtifacts.length })}
    </span>}
    {canPage && <Tooltip title={t('artifacts.previous')}>
      <Button size="middle" aria-label={t('artifacts.previous')} disabled={index === 0}
        icon={<AwStrokeIcon name="chev-l" />}
        onClick={() => setIndex(value => Math.max(0, value - 1))} />
    </Tooltip>}
    {canPage && <Tooltip title={t('artifacts.next')}>
      <Button size="middle" aria-label={t('artifacts.next')} disabled={index >= pagingArtifacts.length - 1}
        icon={<AwStrokeIcon name="chev-r" />}
        onClick={() => setIndex(value => Math.min(pagingArtifacts.length - 1, value + 1))} />
    </Tooltip>}
    {downloadUrl && <Tooltip title={t('artifacts.download')}>
      <Button size="middle" aria-label={t('artifacts.download')} icon={<AwStrokeIcon name="dl" />}
        href={downloadUrl} target="_blank" rel="noreferrer" />
    </Tooltip>}
    <Tooltip title={fullscreenLabel}>
      <Button size="middle"
        aria-label={fullscreenLabel} aria-pressed={fullscreen}
        icon={<AwStrokeIcon name="fullscreen" />}
        onClick={() => setFullscreen(value => !value)} />
    </Tooltip>
  </div>} className={`aw-artifact-preview-modal${fullscreen ? ' is-fullscreen' : ''}`}
    open={open} onCancel={onClose} keyboard={!fullscreen} width={fullscreen ? '100vw' : 880} forceRender
    footer={null}>
    {open && current && <FilePreview name={current.name} size={current.size} loadBlob={loadBlob} />}
  </Modal>;
}