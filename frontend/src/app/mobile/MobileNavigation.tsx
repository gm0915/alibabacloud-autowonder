import { Button } from 'antd';
import { Link, useLocation } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { AwStrokeIcon } from '@/shared/ui/AwStrokeIcon';
import { useDisplayMode } from '@/shared/layout/DisplayModeProvider';
import { DesktopOutlined, MobileOutlined } from '@ant-design/icons';
import { isChiefRoute } from '@/shared/layout/chiefRoute';

/** Lives outside the clipped shell so an explicit desktop override always has an exit. */
export function StandaloneDisplayModeControl() {
  const { isMobile, isMobileBrowser } = useDisplayMode();
  if (!isMobileBrowser) return null;
  return <aside className="aw-standalone-display-mode" data-compact-recovery={!isMobile ? 'true' : undefined}><DisplayModeSwitch /></aside>;
}

export function DisplayModeSwitch() {
  const { isMobile, isMobileBrowser, setMode } = useDisplayMode();
  const { t } = useTranslation('mobile');
  if (!isMobileBrowser) return null;
  return <div className="aw-display-mode-switch">
    <Button type="text" onClick={() => setMode(isMobile ? 'desktop' : 'mobile')}
      title={isMobile ? t('mode.switchDesktop') : t('mode.switchMobile')}
      aria-label={isMobile ? t('mode.switchDesktop') : t('mode.switchMobile')}
      icon={isMobile ? <DesktopOutlined aria-hidden="true" /> : <MobileOutlined aria-hidden="true" />} />
  </div>;
}

export function MobileNavigation() {
  const { t } = useTranslation('mobile');
  const { pathname } = useLocation();
  const selected = isChiefRoute(pathname) ? '/chief'
    : pathname === '/workbench' ? '/workbench'
      : pathname === '/workitems' || pathname.startsWith('/workitems/') ? '/workitems' : '/settings';
  const items = [
    { path: '/workbench', label: t('navigation.workbench'), icon: 'dash' },
    { path: '/chief', label: t('navigation.chief'), icon: 'robot' },
    { path: '/workitems', label: t('navigation.workitems'), icon: 'file' },
    { path: '/settings', label: t('navigation.settings'), icon: 'gear' },
  ];
  return <nav className="aw-mobile-navigation" aria-label={t('navigation.label')}>
    {items.map(item => <Link key={item.path} to={item.path} aria-current={selected === item.path ? 'page' : undefined}>
      <AwStrokeIcon name={item.icon} size={22} /><span>{item.label}</span>
    </Link>)}
  </nav>;
}
