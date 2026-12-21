import { useAuthStore } from '@/shared/auth/store';
import type { ConversationImage } from './api';

export type PendingDraftMessage = { content: string; id: string; path: string | null; imageIds: string[] };
export interface DraftSnapshot {
  draft: string;
  images: ConversationImage[];
  pendingMessage: PendingDraftMessage | null;
  reservedClientMessageId: string | null;
  reservedConversationId: number | null;
  contextPath: string;
  context: boolean;
}

// A route change may unmount Chief. Keep only transient draft metadata, never browser storage.
let ownerId = useAuthStore.getState().user?.id ?? null;
let drafts = new Map<number, DraftSnapshot>();
function changeOwner(userId: number | null) {
  if (ownerId === userId) return;
  ownerId = userId;
  // Detach the old map: late callbacks from an unmounted user cannot refill the new session.
  drafts = new Map();
}
useAuthStore.subscribe(state => { changeOwner(state.user?.id ?? null); });

export function chiefDraftCache(userId: number): Map<number, DraftSnapshot> {
  changeOwner(userId);
  return drafts;
}
