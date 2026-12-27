import { Segmented } from 'antd';
import { useTranslation } from 'react-i18next';
import type { RuntimeOs } from './api';

export function detectRuntimeOs(): RuntimeOs {
  const hint = `${navigator.platform ?? ''} ${navigator.userAgent ?? ''}`.toLowerCase();
  return /win(dows|32|64)/.test(hint) ? 'windows' : /mac|darwin/.test(hint) ? 'macos' : 'linux';
}
export function RuntimeOsPicker({ value, onChange, disabled = false }: { value: RuntimeOs; onChange: (os: RuntimeOs) => void; disabled?: boolean }) {
  const { t } = useTranslation('runtime');
  return <Segmented disabled={disabled} aria-label={t('connect.os')} value={value} onChange={v => onChange(v as RuntimeOs)} options={[
    { value: 'macos', label: t('connect.macos') }, { value: 'linux', label: t('connect.linux') }, { value: 'windows', label: t('connect.windows') },
  ]} />;
}
