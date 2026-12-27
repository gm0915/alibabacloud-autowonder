import type { ReactNode } from 'react';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { MobileSettingsBack, MobileSettingsMenu } from '@/shared/ui/MobileSettingsMenu';
import './MobileSettingsSections.css';

export function SettingsRootBack({ title }: { title: string }) {
  const navigate = useNavigate();
  return <MobileSettingsBack title={title} onBack={() => navigate('/settings')} />;
}

export function MobileSettingsSections({ title, items, onBack }: {
  onBack?: () => void;
  title: string;
  items: Array<{ key: string; label: string; icon: string; description: string; count?: number; children: ReactNode | ((back: () => void) => ReactNode) }>;
}) {
  const navigate = useNavigate();
  const [params, setParams] = useSearchParams();
  const active = items.find(item => item.key === params.get('tab'));
  const select = (key?: string) => {
    const next = new URLSearchParams(params);
    if (key) next.set('tab', key);
    else next.delete('tab');
    setParams(next, { replace: !key });
  };
  if (!active) return <MobileSettingsMenu title={title} items={items} onSelect={select} onBack={() => navigate('/settings')} />;
  if (typeof active.children === 'function') return active.children(() => select());
  return <div className="aw-settings-section">
    <MobileSettingsBack title={active.label} onBack={onBack ?? (() => select())} />
    {active.children}
  </div>;
}
