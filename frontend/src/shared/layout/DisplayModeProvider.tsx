import { createContext, useCallback, useContext, useEffect, useLayoutEffect, useState, type ReactNode } from 'react';
import { useAuthStore } from '@/shared/auth/store';
import { displayModeStorageKey, isMobileBrowser as detectMobileBrowser, normalizeDisplayMode, readDisplayMode, writeDisplayMode, type DisplayMode } from './displayMode';
import { useVisualViewport } from './useVisualViewport';

const DisplayModeContext = createContext({ mode: 'desktop' as DisplayMode, isMobile: false, isMobileBrowser: false, setMode: (_mode: DisplayMode) => {} });
export const useDisplayMode = () => useContext(DisplayModeContext);

export function DisplayModeProvider({ children }: { children: ReactNode }) {
  const [isMobileBrowser] = useState(detectMobileBrowser);
  const defaultMode = isMobileBrowser ? 'mobile' : 'desktop';
  const userId = useAuthStore(state => state.user?.id ?? null);
  const key = displayModeStorageKey(userId);
  const [preference, setPreference] = useState(() => ({ key, mode: readDisplayMode(key, defaultMode) }));
  // Derive the next user's preference immediately: never render the previous user's override.
  // A PC has no switch, so a legacy saved mobile choice must never lock it there.
  const mode = isMobileBrowser ? (preference.key === key ? preference.mode : readDisplayMode(key, defaultMode)) : 'desktop';
  const isMobile = mode === 'mobile';
  useVisualViewport(isMobile);
  useLayoutEffect(() => {
    if (preference.key !== key) setPreference({ key, mode: readDisplayMode(key, defaultMode) });
  }, [key, preference.key, defaultMode]);
  useLayoutEffect(() => {
    document.documentElement.dataset.uiLayout = isMobile ? 'mobile' : 'desktop';
  }, [isMobile]);
  useEffect(() => {
    const sync = (event: StorageEvent) => {
      if (event.key === key || event.key === null) setPreference({ key, mode: readDisplayMode(key, defaultMode) });
    };
    window.addEventListener('storage', sync);
    return () => window.removeEventListener('storage', sync);
  }, [key, defaultMode]);
  const setMode = useCallback((next: DisplayMode) => {
    if (!isMobileBrowser) return;
    const normalized = normalizeDisplayMode(next, defaultMode);
    setPreference({ key, mode: normalized });
    writeDisplayMode(key, normalized);
  }, [key, isMobileBrowser, defaultMode]);
  return <DisplayModeContext.Provider value={{ mode, isMobile, isMobileBrowser, setMode }}>{children}</DisplayModeContext.Provider>;
}
