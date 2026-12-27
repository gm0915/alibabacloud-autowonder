import { createContext, useContext, useEffect, useLayoutEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { Button, ConfigProvider, Popover, Segmented, message } from 'antd';
import { CloseOutlined, DesktopOutlined, MoonOutlined, SkinOutlined } from '@ant-design/icons';
import { AwStrokeIcon } from '@/shared/ui/AwStrokeIcon';
import zhCN from 'antd/locale/zh_CN';
import enUS from 'antd/locale/en_US';
import dayjs from 'dayjs';
import 'dayjs/locale/zh-cn';
import { useTranslation } from 'react-i18next';
import { useLocale } from '@/shared/i18n/LocaleProvider';
import { APPEARANCE_KEY, DEFAULT_APPEARANCE, createAppearanceTheme, getAppearanceVariables, normalizeAppearance, resolveAppearance, type AppearanceMode, type ResolvedAppearance } from './appearance';
import { DEFAULT_FONT_SCALE, FONT_SCALE_KEY, getFontScaleVariables, normalizeFontScale, readFontScale, type FontScale } from './fontScale';
import './crystal.css';
import './mobileControls.css';

interface AppearanceContextValue {
  mode: AppearanceMode;
  resolved: ResolvedAppearance;
  scale: FontScale;
  setMode: (mode: AppearanceMode) => void;
  setScale: (scale: FontScale) => void;
}
const AppearanceContext = createContext<AppearanceContextValue>({ mode: DEFAULT_APPEARANCE, resolved: DEFAULT_APPEARANCE, scale: DEFAULT_FONT_SCALE, setMode: () => {}, setScale: () => {} });
const WAVE_DISABLED = { disabled: true };
export const useAppearance = () => useContext(AppearanceContext);
function readMode() { try { return normalizeAppearance(localStorage.getItem(APPEARANCE_KEY)); } catch { return DEFAULT_APPEARANCE; } }
export function AppearanceProvider({ accent, children }: { accent: string; children: ReactNode }) {
  const { locale } = useLocale();
  const antLocale = locale === 'en-US' ? enUS : zhCN;
  const { t } = useTranslation('common');
  const closeLabel = t('overlay.close');
  const overlay = useMemo(() => ({ closable: { 'aria-label': closeLabel }, closeIcon: <CloseOutlined aria-hidden="true" /> }), [closeLabel]);
  useLayoutEffect(() => { dayjs.locale(locale === 'en-US' ? 'en' : 'zh-cn'); }, [locale]);
  const [mode, updateMode] = useState<AppearanceMode>(readMode);
  const [scale, updateScale] = useState<FontScale>(readFontScale);
  const [systemDark, setSystemDark] = useState(() => window.matchMedia?.('(prefers-color-scheme: dark)').matches ?? false);
  const resolved = resolveAppearance(mode, systemDark);
  const variables = useMemo(() => getAppearanceVariables(resolved, accent), [resolved, accent]);
  const scaleVariables = useMemo(() => getFontScaleVariables(scale), [scale]);
  const config = useMemo(() => createAppearanceTheme(resolved, accent, scale), [resolved, accent, scale]);
  useEffect(() => {
    const media = window.matchMedia?.('(prefers-color-scheme: dark)');
    const syncSystem = () => setSystemDark(media?.matches ?? false);
    const syncStorage = (event: StorageEvent) => {
      if (event.key === APPEARANCE_KEY || event.key === null) updateMode(normalizeAppearance(event.newValue));
      if (event.key === FONT_SCALE_KEY || event.key === null) updateScale(normalizeFontScale(event.newValue));
    };
    media?.addEventListener('change', syncSystem);
    window.addEventListener('storage', syncStorage);
    syncSystem();
    return () => { media?.removeEventListener('change', syncSystem); window.removeEventListener('storage', syncStorage); };
  }, []);
  useLayoutEffect(() => {
    document.documentElement.dataset.appearance = resolved;
    document.documentElement.dataset.fontScale = scale;
    Object.entries(variables).forEach(([key, value]) => document.documentElement.style.setProperty(key, value));
    Object.entries(scaleVariables).forEach(([key, value]) => document.documentElement.style.setProperty(key, value));
  }, [resolved, variables, scale, scaleVariables]);
  useLayoutEffect(() => {
    ConfigProvider.config({ holderRender: holder => <ConfigProvider locale={antLocale} theme={config} modal={overlay} drawer={overlay} wave={WAVE_DISABLED}>{holder}</ConfigProvider> });
  }, [config, antLocale, overlay]);
  function setMode(next: AppearanceMode) {
    updateMode(next);
    try { localStorage.setItem(APPEARANCE_KEY, next); } catch { /* Browser policy may deny persistence; current-tab switching still works. */ }
  }
  function setScale(next: FontScale) {
    updateScale(next);
    try { localStorage.setItem(FONT_SCALE_KEY, next); } catch { /* Browser policy may deny persistence; current-tab switching still works. */ }
  }
  return <AppearanceContext.Provider value={{ mode, resolved, scale, setMode, setScale }}><ConfigProvider locale={antLocale} theme={config} modal={overlay} drawer={overlay} wave={WAVE_DISABLED}>{children}</ConfigProvider></AppearanceContext.Provider>;
}
export function AppearanceSwitch() {
  const { mode, scale, setMode, setScale } = useAppearance();
  const { t } = useTranslation('common');
  const [open, setOpen] = useState(false);
  const trigger = useRef<HTMLButtonElement | HTMLAnchorElement>(null);
  const panelRef = useRef<HTMLDivElement>(null);
  const colorOptions = [
    { value: 'dark', label: t('appearance.dark'), icon: <MoonOutlined aria-hidden="true" /> },
    { value: 'light', label: t('appearance.light'), icon: <AwStrokeIcon name="sun" size={16} /> },
    { value: 'system', label: t('appearance.system'), icon: <DesktopOutlined aria-hidden="true" /> },
  ];
  const fontOptions = [
    { value: 'standard', label: t('appearance.fontStandard') },
    { value: 'large', label: t('appearance.fontLarge') },
    { value: 'xlarge', label: t('appearance.fontXLarge') },
  ];
  const colorLabel = colorOptions.find(item => item.value === mode)?.label ?? t('appearance.light');
  const fontLabel = fontOptions.find(item => item.value === scale)?.label ?? t('appearance.fontStandard');
  useEffect(() => {
    if (!open) return;
    const close = () => setOpen(false);
    const onKey = (event: KeyboardEvent) => {
      if (event.key !== 'Escape') return;
      setOpen(false);
      trigger.current?.focus();
    };
    // Controlled Popover does not report trigger clicks in jsdom, so open/close and outside
    // dismissal are owned here instead of by rc-trigger's click action.
    const onPointerDown = (event: MouseEvent) => {
      const target = event.target as Node;
      if (trigger.current?.contains(target) || panelRef.current?.contains(target)) return;
      close();
    };
    document.addEventListener('keydown', onKey);
    document.addEventListener('mousedown', onPointerDown);
    return () => { document.removeEventListener('keydown', onKey); document.removeEventListener('mousedown', onPointerDown); };
  }, [open]);
  // The panel mounts in a portal at the end of the body, so move focus into it on open;
  // otherwise keyboard users would have to tab through the whole page.
  useEffect(() => {
    if (!open) return;
    // The panel mounts in a portal at the end of the body, so move focus into it on open;
    // otherwise keyboard users would have to tab through the whole page.
    const id = window.setTimeout(() => panelRef.current?.focus(), 0);
    return () => window.clearTimeout(id);
  }, [open]);
  const announceScope = () => message.info({ key: 'appearance-scope', content: t('appearance.scope') });
  const panel = (
    <div className="appearance-menu" ref={panelRef} tabIndex={-1}>
      <div className="appearance-menu-label">{t('appearance.color')}</div>
      <Segmented block aria-label={t('appearance.color')} value={mode} options={colorOptions}
        onChange={value => { setMode(normalizeAppearance(value)); announceScope(); }} />
      <div className="appearance-menu-label">{t('appearance.fontSize')}</div>
      <Segmented block aria-label={t('appearance.fontSize')} value={scale} options={fontOptions}
        onChange={value => { setScale(normalizeFontScale(value)); announceScope(); }} />
    </div>
  );
  return (
    <Popover content={panel} trigger={[]} placement="bottomRight" arrow={false} open={open} onOpenChange={setOpen} overlayClassName="appearance-popover" destroyOnHidden>
      <Button ref={trigger} type="text" className="appearance-switch" aria-label={t('appearance.switch')} title={t('appearance.current', { mode: colorLabel, font: fontLabel })} icon={<SkinOutlined aria-hidden="true" />} onClick={() => setOpen(value => !value)} />
    </Popover>
  );
}
