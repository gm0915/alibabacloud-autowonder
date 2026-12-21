import { Button, Typography } from 'antd';
import { useTranslation } from 'react-i18next';

interface TraceWindowControlsProps {
  beforeId?: number;
  nextBeforeId?: number;
  hasOmittedPayload: boolean;
  loading: boolean;
  onPage: (cursor?: number) => void;
}

export function TraceWindowControls({ beforeId, nextBeforeId, hasOmittedPayload, loading, onPage }: TraceWindowControlsProps) {
  const { t } = useTranslation('workitem');
  if (beforeId === undefined && nextBeforeId === undefined && !hasOmittedPayload) return null;
  return <div style={{ display: 'flex', flexWrap: 'wrap', gap: 6, alignItems: 'center', flexShrink: 0 }}>
    {nextBeforeId !== undefined && <Button size="small" disabled={loading} onClick={() => onPage(nextBeforeId)}>{t('runtimeLog.earlierWindow')}</Button>}
    {beforeId !== undefined && <Button size="small" onClick={() => onPage()}>{t('runtimeLog.latestWindow')}</Button>}
    {hasOmittedPayload && <Typography.Text type="secondary">{t('runtimeLog.oversizedEvent')}</Typography.Text>}
  </div>;
}
