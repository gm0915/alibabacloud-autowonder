import { useEffect, useRef } from 'react';

/** Refresh foreground collaboration views without moving the reader's scroll position. */
export function useForegroundRefresh(refresh: () => Promise<void>, intervalMs = 5000): void {
  const latest = useRef(refresh);
  latest.current = refresh;
  useEffect(() => {
    let pending = false;
    let disposed = false;
    const run = () => {
      if (disposed || pending || document.visibilityState === 'hidden') return;
      pending = true;
      void latest.current().finally(() => { pending = false; });
    };
    const timer = window.setInterval(run, intervalMs);
    window.addEventListener('focus', run);
    document.addEventListener('visibilitychange', run);
    return () => {
      disposed = true;
      window.clearInterval(timer);
      window.removeEventListener('focus', run);
      document.removeEventListener('visibilitychange', run);
    };
  }, [intervalMs]);
}
