import { useEffect, useRef, useState, type RefObject } from 'react';
import { Alert, Button, Modal, Slider } from 'antd';
import { AimOutlined } from '@ant-design/icons';
import Cropper, { type Area } from 'react-easy-crop';
import { useTranslation } from 'react-i18next';
import './BrandingLogoCropDialog.css';

interface BrandingLogoCropDialogProps {
  file: File;
  onCancel: () => void;
  onUpload: (file: File) => Promise<void>;
}

async function croppedLogo(image: HTMLImageElement, area: Area, name: string): Promise<File> {
  const canvas = document.createElement('canvas');
  canvas.width = canvas.height = 256;
  const context = canvas.getContext('2d');
  if (!context) throw new Error('Canvas 2D unavailable');
  context.imageSmoothingQuality = 'high';
  context.drawImage(image, area.x, area.y, area.width, area.height, 0, 0, canvas.width, canvas.height);
  const blob = await new Promise<Blob | null>((resolve) => canvas.toBlob(resolve, 'image/png'));
  if (!blob || blob.size > 512 * 1024) throw new Error('PNG encoding failed');
  return new File([blob], name.replace(/\.[^.]*$/, '') + '.png', { type: 'image/png' });
}

export function BrandingLogoCropDialog({ file, onCancel, onUpload }: BrandingLogoCropDialogProps) {
  const { t } = useTranslation(['platform', 'common']);
  const [source, setSource] = useState('');
  const [attempt, setAttempt] = useState(0);
  const [crop, setCrop] = useState({ x: 0, y: 0 });
  const [zoom, setZoom] = useState(1);
  const [area, setArea] = useState<Area | null>(null);
  const [failed, setFailed] = useState(false);
  const [uploading, setUploading] = useState<'original' | 'crop' | null>(null);
  const locked = useRef(false);
  const image = useRef<RefObject<HTMLImageElement> | null>(null);

  useEffect(() => {
    setArea(null);
    setCrop({ x: 0, y: 0 });
    setZoom(1);
    setFailed(false);
    try {
      const url = URL.createObjectURL(file);
      setSource(url);
      return () => URL.revokeObjectURL(url);
    } catch {
      setSource('');
      setFailed(true);
    }
  }, [file, attempt]);

  async function submit(mode: 'original' | 'crop') {
    if (locked.current) return;
    locked.current = true;
    setUploading(mode);
    try {
      let upload = file;
      if (mode === 'crop') {
        const currentImage = image.current?.current;
        if (!currentImage || !area) return;
        try {
          upload = await croppedLogo(currentImage, area, file.name);
        } catch {
          setFailed(true);
          return;
        }
      }
      await onUpload(upload);
    } catch {
      // The upload mutation displays the server error; keep the dialog available for retry.
    } finally {
      locked.current = false;
      setUploading(null);
    }
  }

  const busy = uploading !== null;
  return (
    <Modal open title={t('cropLogoTitle')} width={440} onCancel={() => { if (!locked.current) onCancel(); }}
      closable={!busy} keyboard={!busy} maskClosable={!busy}
      footer={[
        <Button key="cancel" disabled={busy} onClick={onCancel}>{t('cancel')}</Button>,
        <Button key="original" disabled={busy} loading={uploading === 'original'}
          onClick={() => void submit('original')}>{t('cropLogoOriginal')}</Button>,
        <Button key="crop" type="primary" disabled={busy || !area || failed} loading={uploading === 'crop'}
          onClick={() => void submit('crop')}>{t('cropLogoConfirm')}</Button>,
      ]}>
      <p className="aw-logo-crop-hint">{t('cropLogoHint')}</p>
      {failed ? (
        <Alert type="error" showIcon message={t('cropLogoError')} action={
          <Button size="small" disabled={busy} onClick={() => setAttempt((n) => n + 1)}>
            {t('failure.retry', { ns: 'common' })}
          </Button>
        } />
      ) : (
        <>
          <div className="aw-logo-crop-preview">
            {source && <Cropper image={source} crop={crop} zoom={zoom} aspect={1}
              minZoom={1} maxZoom={3} objectFit="cover" onCropChange={setCrop} onZoomChange={setZoom}
              classes={{ containerClassName: 'aw-logo-crop-viewport', cropAreaClassName: 'aw-logo-crop-frame' }}
              onCropAreaChange={(_, pixels) => setArea(pixels)} setImageRef={(ref) => { image.current = ref; }}
              cropperProps={{ 'aria-label': t('cropLogoHint') }}
              mediaProps={{ alt: '', onError: () => setFailed(true) }} />}
            {area && <span className="aw-logo-crop-center" aria-hidden="true" />}
          </div>
          <div className="aw-logo-crop-zoom">
            <span>{t('cropLogoZoom')}</span>
            <Slider min={1} max={3} step={0.01} value={zoom} disabled={busy || !area}
              ariaLabelForHandle={t('cropLogoZoom')} onChange={setZoom} />
            <Button icon={<AimOutlined aria-hidden="true" />} disabled={busy || !area}
              onClick={() => setCrop({ x: 0, y: 0 })}>{t('cropLogoRecenter')}</Button>
          </div>
        </>
      )}
    </Modal>
  );
}
