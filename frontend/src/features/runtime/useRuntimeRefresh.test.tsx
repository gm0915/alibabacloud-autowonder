import { act, renderHook } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { describe, expect, it, vi } from 'vitest';
import type { PropsWithChildren } from 'react';
import { useAuthStore } from '@/shared/auth/store';
import { runtimePollInterval, useRuntimeRefresh } from './useRuntimeRefresh';

const callbacks = vi.hoisted(() => ({ current: null as null | { onEvent: (event: { type: string }) => void; onReconnect: () => void } }));
vi.mock('@/shared/realtime/useRealtime', () => ({ useRealtime: (_channel: unknown, options: typeof callbacks.current) => { callbacks.current = options; } }));

describe('runtime status refresh', () => {
  it('bounds fast polling to waiting startup and returns to the normal interval', () => {
    expect(runtimePollInterval(false, 0)).toBe(1000);
    expect(runtimePollInterval(false, 119999)).toBe(1000);
    expect(runtimePollInterval(true, 100)).toBe(5000);
    expect(runtimePollInterval(false, 120000)).toBe(5000);
    expect(runtimePollInterval(false, -1)).toBe(5000);
  });
  it('push and reconnect refetch authoritative data instead of changing cached admission', () => {
    useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'test', description: '' }, 'ADMIN');
    const client = new QueryClient();
    client.setQueryData(['runtime', 1, '9'], { instance: { admissionState: 'CLOSED' } });
    const invalidate = vi.spyOn(client, 'invalidateQueries');
    const wrapper = ({ children }: PropsWithChildren) => <QueryClientProvider client={client}>{children}</QueryClientProvider>;
    const result = renderHook(() => useRuntimeRefresh(), { wrapper });
    act(() => callbacks.current?.onEvent({ type: 'runtime.status.changed' }));
    expect(invalidate).toHaveBeenCalledWith({ queryKey: ['runtime', 1] });
    expect(invalidate).toHaveBeenCalledWith({ queryKey: ['runtimes', 1] });
    expect(client.getQueryData(['runtime', 1, '9'])).toEqual({ instance: { admissionState: 'CLOSED' } });
    act(() => callbacks.current?.onReconnect());expect(invalidate).toHaveBeenCalledTimes(6);
    result.unmount();client.clear();
  });
});
