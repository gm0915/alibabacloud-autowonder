import { useEffect } from 'react';
import { useQuery, useQueryClient, type QueryClient } from '@tanstack/react-query';
import { useAuthStore } from '@/shared/auth/store';
import type { CreateExecutorRequest } from '@/features/executor/api';

/** Transient replay data for the Agent just created; contains no credentials or business state. */
export interface PendingRuntimeBinding {
  workspaceId: number;
  agentId: number;
  runtimeId: string;
  requestId: string;
  executor: CreateExecutorRequest;
}
export const pendingBindingKey = (workspaceId: number | undefined, agentId: number | undefined) =>
  ['runtime-binding-retry', workspaceId, agentId] as const;
export function rememberPendingBinding(client: QueryClient, pending: PendingRuntimeBinding) {
  client.setQueryData(pendingBindingKey(pending.workspaceId, pending.agentId), { ...pending, executor: { ...pending.executor } });
}
export function clearPendingBinding(client: QueryClient, pending: PendingRuntimeBinding) {
  const key = pendingBindingKey(pending.workspaceId, pending.agentId);
  if (client.getQueryData<PendingRuntimeBinding | null>(key)?.requestId === pending.requestId) client.setQueryData(key, null);
}
export function useBindingRetryScope() {
  const client = useQueryClient();
  useEffect(() => {
    const current = useAuthStore.getState().currentWorkspace?.id;
    client.removeQueries({ queryKey: ['runtime-binding-retry'], predicate: query => query.queryKey[1] !== current });
    return useAuthStore.subscribe((state, previous) => {
      if (state.currentWorkspace?.id !== previous.currentWorkspace?.id) client.removeQueries({ queryKey: ['runtime-binding-retry'] });
    });
  }, [client]);
}
export function usePendingBinding(agentId: number | undefined) {
  const workspaceId = useAuthStore(state => state.currentWorkspace?.id);
  useBindingRetryScope();
  return useQuery<PendingRuntimeBinding | null>({
    queryKey: pendingBindingKey(workspaceId, agentId), queryFn: async () => null,
    enabled: false, initialData: null, staleTime: Infinity,
  });
}
