import { useTranslation } from 'react-i18next';
import { Drawer } from 'antd';
import type { SdlcTemplate } from './api';
import { SdlcVersionTable } from './components/SdlcVersionTable';

interface Props {
  open: boolean;
  sdlc: SdlcTemplate | null;
  canWrite: boolean;
  onClose: () => void;
}

export function SdlcVersionDrawer({ open, sdlc, canWrite, onClose }: Props) {
  const { t } = useTranslation('sdlc');
  return (
    <Drawer
      open={open}
      onClose={onClose}
      width={720}
      destroyOnClose
      title={sdlc ? t('version.drawerTitle', { name: sdlc.name }) : t('detail.tabVersions')}
    >
      {sdlc && (
        <SdlcVersionTable
          sdlcId={String(sdlc.id)}
          sdlcName={sdlc.name}
          statusNow={sdlc.status}
          canWrite={canWrite}
        />
      )}
    </Drawer>
  );
}