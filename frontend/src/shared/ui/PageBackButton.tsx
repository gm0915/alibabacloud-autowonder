import { useContext, useLayoutEffect } from 'react';
import { MobileDetailContext } from './MobileDetail';
import { Button, Tooltip } from 'antd';
import { AwStrokeIcon } from '@/shared/ui/AwStrokeIcon';
import { useNavigate } from 'react-router-dom';

/** Icon-only beside navigated page titles; full label on standalone pages. */
export function PageBackButton({ to, label, compact = true, shortLabel }: {
  to: string;
  label: string;
  compact?: boolean;
  shortLabel?: string;
}) {
  const navigate = useNavigate();
  const detail = useContext(MobileDetailContext);
  const setFallback = detail?.setFallback;
  useLayoutEffect(() => {
    if (!setFallback) return;
    setFallback(to);
    return () => setFallback(null);
  }, [setFallback, to]);
  if (detail) return null;
  const button = (
    <Button
      aria-label={label}
      icon={<AwStrokeIcon name="chev-l" size={14} />}
      onClick={() => navigate(to)}
      className={compact ? 'aw-back-btn' : undefined}
      style={{ flexShrink: 0 }}
    >
      {compact ? undefined : shortLabel ?? label}
    </Button>
  );
  return compact || shortLabel ? <Tooltip title={label}>{button}</Tooltip> : button;
}
