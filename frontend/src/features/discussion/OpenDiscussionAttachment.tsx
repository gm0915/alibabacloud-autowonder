import { useEffect, useState } from 'react';
import { Button, Image } from 'antd';
import { useTranslation } from 'react-i18next';
import { getArtifactPreviewBlob } from '@/features/workitem/api';
import { discussionApi } from './api';

interface Props {
  discussionKey: string;
  artifactId: number;
}

export function OpenDiscussionAttachment({ discussionKey, artifactId }: Props) {
  const { t } = useTranslation('discussion');
  const [loading, setLoading] = useState(false);
  const [failed, setFailed] = useState(false);
  const [imageUrl, setImageUrl] = useState<string>();

  useEffect(() => {
    if (!loading) return;
    let cancelled = false;
    async function open() {
      // Bind the ID to this discussion first. Historical message metadata is untrusted.
      const url = await discussionApi.attachmentLink(discussionKey, artifactId);
      if (cancelled) return;
      const path = new URL(url, window.location.href).pathname;
      // OSS preserves the file extension. Opaque storage links need a content type check.
      const isImage = /\.(png|jpe?g|gif|webp)$/i.test(path);
      if (isImage || !/\.[^./]+$/.test(path)) {
        const blob = await getArtifactPreviewBlob(artifactId);
        if (cancelled) return;
        if (/^image\/(png|jpeg|gif|webp)$/i.test(blob.type)) {
          setImageUrl(URL.createObjectURL(blob));
          return;
        }
        if (isImage) throw new Error('Unexpected image response');
      }
      window.open(url, '_blank', 'noopener,noreferrer');
    }
    void open().catch(() => { if (!cancelled) setFailed(true); })
      .finally(() => { if (!cancelled) setLoading(false); });
    return () => { cancelled = true; };
  }, [artifactId, discussionKey, loading]);

  useEffect(() => () => {
    if (imageUrl) URL.revokeObjectURL(imageUrl);
  }, [imageUrl]);

  return <>
    <Button size="small" type="link" loading={loading} title={t('openAttachmentHint')}
      onClick={() => { setFailed(false); setLoading(true); }}>
      {t('openAttachment')}
    </Button>
    {failed && <span role="alert">{t('previewFailed')}</span>}
    {imageUrl && <Image
      wrapperStyle={{ display: 'none' }}
      src={imageUrl}
      alt={t('attachmentLabel', { id: artifactId })}
      onError={() => { setImageUrl(undefined); setFailed(true); }}
      preview={{ visible: true, onVisibleChange: (visible) => { if (!visible) setImageUrl(undefined); } }}
    />}
  </>;
}
