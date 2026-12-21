export type DisplayMode = 'mobile' | 'desktop';

type BrowserIdentity = {
  userAgent: string;
  maxTouchPoints?: number;
  userAgentData?: { mobile?: boolean };
};

/** Viewport width cannot distinguish a phone in landscape from a resized PC. */
export function isMobileBrowser(browser: BrowserIdentity | undefined = typeof navigator === 'undefined' ? undefined : navigator): boolean {
  if (!browser) return false;
  return browser.userAgentData?.mobile === true
    || /Android|iPhone|iPad|iPod|Mobile/i.test(browser.userAgent)
    || (/Macintosh/i.test(browser.userAgent) && (browser.maxTouchPoints ?? 0) > 1);
}

export function displayModeStorageKey(userId: number | null): string {
  return `autowonder.ui.layout.user.${userId ?? 'anonymous'}`;
}

export function normalizeDisplayMode(value: unknown, fallback: DisplayMode): DisplayMode {
  return value === 'mobile' || value === 'desktop' ? value : fallback;
}

export function readDisplayMode(key: string, fallback: DisplayMode): DisplayMode {
  try { return normalizeDisplayMode(localStorage.getItem(key), fallback); }
  catch { return fallback; }
}

export function writeDisplayMode(key: string, mode: DisplayMode): void {
  try { localStorage.setItem(key, mode); }
  catch { /* A denied preference store must not disable switching in this tab. */ }
}
