import { useRef } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { useAuthStore } from '@/shared/auth/store';
import { useRealtime } from '@/shared/realtime/useRealtime';

export function runtimePollInterval(ready: boolean, elapsed: number): number {
  return !ready && elapsed >= 0 && elapsed < 120_000 ? 1000 : 5000;
}

/** Push invalidates server observations; it never manufactures a ready state. */
export function useRuntimeRefresh(enabled = true) {
  const workspace = useAuthStore(s => s.currentWorkspace?.id);
  const client = useQueryClient();
  const opened = useRef(Date.now());
  const refresh = () => {
    void client.invalidateQueries({ queryKey: ['runtimes', workspace] });
    void client.invalidateQueries({ queryKey: ['runtime', workspace] });
    void client.invalidateQueries({ queryKey: ['runtime-onboarding-status', workspace] });
  };
  useRealtime(workspace ? `runtimes:${workspace}` : null, {
    enabled, onEvent: event => { if (event.type === 'runtime.status.changed') refresh(); }, onReconnect: refresh,
  });
  return (ready: boolean) => runtimePollInterval(ready, Date.now() - opened.current);
}
