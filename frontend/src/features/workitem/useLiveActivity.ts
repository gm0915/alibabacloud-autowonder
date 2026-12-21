import { useCallback, useEffect, useRef, useState } from 'react';
import { useRealtime } from '@/shared/realtime/useRealtime';
import type { RealtimeEvent } from '@/shared/realtime/types';
import { getDispatchLiveActivity } from './api';
import type { DispatchLiveActivity, LiveActivityAction, LiveActivityDelivery, LiveActivityFailure } from '@/shared/types/workitem';

const MAX_WINDOW = 100;
const HEALTH_POLL_MS = 30_000;

export interface UseLiveActivityResult {
  runtimeState?: DispatchLiveActivity['runtimeState'];
  actions: LiveActivityAction[];
  currentAction: LiveActivityAction | null;
  lastUpdatedAt: string | null;
  lastSeq: number | null;
  truncated: boolean;
  awaitingRuntime: boolean;
  loading: boolean;
  error: string | null;
  delivery?: LiveActivityDelivery | null;
  failure?: LiveActivityFailure | null;
}

function keyOf(action: LiveActivityAction): string {
  return action.eventId ?? `seq:${action.seq}`;
}

// Pure merge: dedup by eventId/seq against prev, keep seq-ascending order, clip to the
// most recent MAX_WINDOW. Returns whether the client dropped older actions so the caller
// can raise the truncation flag outside of any state updater.
function reduceMerge(
  prev: LiveActivityAction[],
  incoming: LiveActivityAction[],
): { next: LiveActivityAction[]; clientDropped: boolean } {
  const seen = new Set(prev.map(keyOf));
  const merged = [...prev];
  for (const action of incoming) {
    const key = keyOf(action);
    if (seen.has(key)) continue;
    seen.add(key);
    merged.push(action);
  }
  merged.sort((a, b) => (a.seq ?? 0) - (b.seq ?? 0));
  if (merged.length > MAX_WINDOW) {
    return { next: merged.slice(merged.length - MAX_WINDOW), clientDropped: true };
  }
  return { next: merged, clientDropped: false };
}

export function useLiveActivity(dispatchId: number | null | undefined, enabled = true): UseLiveActivityResult {
  const [runtimeState, setRuntimeState] = useState<DispatchLiveActivity['runtimeState']>(null);
  const generationRef = useRef(0);
  const [actions, setActions] = useState<LiveActivityAction[]>([]);
  const [currentAction, setCurrentAction] = useState<LiveActivityAction | null>(null);
  const [lastUpdatedAt, setLastUpdatedAt] = useState<string | null>(null);
  const [lastSeq, setLastSeq] = useState<number | null>(null);
  const [truncated, setTruncated] = useState(false);
  const [awaitingRuntime, setAwaitingRuntime] = useState(false);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [delivery, setDelivery] = useState<LiveActivityDelivery | null>(null);
  const [failure, setFailure] = useState<LiveActivityFailure | null>(null);
  // The delivery diagnostic belongs to one dispatch attempt; a new attempt must
  // not inherit a previous attempt's stopped-delivery banner.
  const attemptRef = useRef<number | null>(null);
  const seqRef = useRef<number | null>(null);
  // Mirror of committed actions so merges stay pure (no ref mutation inside a setState updater).
  const actionsRef = useRef<LiveActivityAction[]>([]);
  // Client-side window overflow is sticky and merged with the server-side truncated flag.
  const clientTruncatedRef = useRef(false);
  // A first page served from a bounded window reports truncated when older history exists. Older
  // rows never disappear, so that flag must stay true for the dispatch; an incremental delta only
  // covers rows after its cursor and reports truncated:false, so keep the first-page signal sticky
  // instead of letting a delta response clear it.
  const serverTruncatedRef = useRef(false);

  const mergeActions = useCallback((incoming: LiveActivityAction[], replace: boolean) => {
    const base = replace ? [] : actionsRef.current;
    const { next, clientDropped } = reduceMerge(base, incoming);
    actionsRef.current = next;
    setActions(next);
    if (clientDropped) {
      clientTruncatedRef.current = true;
      setTruncated(true);
    }
  }, []);

  const applyResponse = useCallback((data: DispatchLiveActivity, isInitial: boolean) => {
    setRuntimeState(data.runtimeState);
    // The failure diagnosis is dispatch level: an unchanged delta still refreshes it, so a
    // terminal model/credential failure can replace a stale running action on the next poll.
    if (data.failure) setFailure(data.failure);
    if (!data.changed && !isInitial) return;
    const attemptChanged = attemptRef.current != null && data.attempt != null && attemptRef.current !== data.attempt;
    if (data.attempt != null) {
      attemptRef.current = data.attempt;
    }
    const incoming = [...data.actions].reverse();
    if (isInitial) {
      clientTruncatedRef.current = false;
      serverTruncatedRef.current = data.truncated;
      // A full read is authoritative: clear a diagnostic that no longer applies.
      setDelivery(data.delivery ?? null);
      setFailure(data.failure ?? null);
    } else if (attemptChanged) {
      setDelivery(null);
      setFailure(null);
    } else {
      if (data.delivery) setDelivery(data.delivery);
      if (data.failure) setFailure(data.failure);
    }
    mergeActions(incoming, isInitial);
    setCurrentAction(data.currentAction);
    setLastUpdatedAt(data.lastUpdatedAt);
    setLastSeq(data.lastSeq);
    setTruncated(data.truncated || serverTruncatedRef.current || clientTruncatedRef.current);
    setAwaitingRuntime(data.awaitingRuntime);
    seqRef.current = data.lastSeq;
  }, [mergeActions]);

  const fetchActivity = useCallback(async (afterSeq: number | null | undefined, background: boolean) => {
    if (!dispatchId) return;
    const generation = generationRef.current;
    try {
      const data = await getDispatchLiveActivity(dispatchId, afterSeq, MAX_WINDOW, { background });
      if (generation !== generationRef.current) return;
      applyResponse(data, afterSeq == null);
      setError(null);
    } catch (e: unknown) {
      if (generation !== generationRef.current) return;
      setRuntimeState('UNKNOWN');
      setError(e instanceof Error ? e.message : 'fetch failed');
    }
  }, [dispatchId, applyResponse]);

  // History is read whenever a dispatch is selected, independent of `enabled`: a finished
  // dispatch (enabled=false) must still show its persisted actions instead of an empty state.
  useEffect(() => {
    if (!dispatchId) {
      return;
    }
    let cancelled = false;
    generationRef.current += 1;
    setRuntimeState(null);
    actionsRef.current = [];
    clientTruncatedRef.current = false;
    serverTruncatedRef.current = false;
    setActions([]);
    setCurrentAction(null);
    setLastUpdatedAt(null);
    setLastSeq(null);
    setTruncated(false);
    setAwaitingRuntime(false);
    setError(null);
    setDelivery(null);
    setFailure(null);
    attemptRef.current = null;
    seqRef.current = null;
    setLoading(true);

    getDispatchLiveActivity(dispatchId, null, MAX_WINDOW)
      .then((data) => {
        if (cancelled) return;
        applyResponse(data, true);
        setError(null);
      })
      .catch((e: unknown) => {
        if (cancelled) return;
        setRuntimeState('UNKNOWN');
        setError(e instanceof Error ? e.message : 'fetch failed');
      })
      .finally(() => {
        if (!cancelled) setLoading(false);
      });

    return () => { cancelled = true; generationRef.current += 1; };
  }, [dispatchId, applyResponse]);

  // Heartbeat health can change without a runtime event or a browser reconnect.
  useEffect(() => {
    if (!dispatchId || !enabled || loading) return;
    // 心跳轮询属于后台流量：允许换发访问令牌，但不得顺延会话。
    const timer = setInterval(() => { void fetchActivity(seqRef.current, true); }, HEALTH_POLL_MS);
    return () => clearInterval(timer);
  }, [dispatchId, enabled, loading, fetchActivity]);

  const handleEvent = useCallback((event: RealtimeEvent) => {
    if (event.type !== 'live-activity' || !event.payload) return;
    const payload = event.payload as Record<string, unknown>;
    const action = payload.action as LiveActivityAction | undefined;
    const payloadSeq = payload.lastSeq as number | undefined;
    if (action) {
      mergeActions([action], false);
      setCurrentAction(action.status === 'RUNNING' ? action : null);
      setLastUpdatedAt(action.eventTime ?? null);
      setAwaitingRuntime(false);
      const attemptChanged = action.attempt != null && attemptRef.current != null && action.attempt !== attemptRef.current;
      if (action.attempt != null) {
        attemptRef.current = action.attempt;
      }
      if (attemptChanged) {
        setDelivery(null);
        setFailure(null);
      } else if (action.eventType === 'upload.delivery_failed') {
        // The replayed diagnostic carries attempts and the controlled reason.
        void fetchActivity(seqRef.current, true);
      } else if (action.eventType === 'dispatch.failed') {
        // The failure diagnosis (category, stage, full catalog suffix) is dispatch level.
        void fetchActivity(seqRef.current, true);
      } else if (action.eventType === 'upload.completed' || action.eventType === 'dispatch.completed') {
        setDelivery(null);
      }
    }
    if (payloadSeq != null) {
      setLastSeq(payloadSeq);
      seqRef.current = payloadSeq;
    }
  }, [mergeActions, fetchActivity]);

  const handleReconnect = useCallback(() => {
    if (loading) return;
    // 自动重连后的补偿拉取同样是后台流量。
    fetchActivity(seqRef.current, true);
  }, [fetchActivity, loading]);

  const channel = dispatchId && enabled ? `dispatch:${dispatchId}` : null;
  useRealtime(channel, { onEvent: handleEvent, enabled, onReconnect: handleReconnect });

  return { runtimeState, actions, currentAction, lastUpdatedAt, lastSeq, truncated, awaitingRuntime, loading, error, delivery, failure };
}
