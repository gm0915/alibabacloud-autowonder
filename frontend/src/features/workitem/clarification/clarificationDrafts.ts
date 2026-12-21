import { useMemo } from 'react';
import { useAuthStore } from '@/shared/auth/store';
import { OTHER_SENTINEL } from './cards/elicitationAnswer';
import type { ElicitationDraft } from './cards/ElicitationWizard';

interface MessageDraft {
  text: string;
  clientMessageId?: string;
}
export interface AnswerDraft extends ElicitationDraft {
  turnId: number;
  requestId: string;
  dispatchAttempt?: number | null;
}

export function draftAnswerText({ values, otherText }: AnswerDraft) {
  return Object.entries(values).map(([field, value]) => {
    const entries = Array.isArray(value) ? value : [value];
    return [field, ...entries.map(item => item === OTHER_SENTINEL ? otherText[field] : item)].join('  ');
  }).join('\n');
}

// Keep only the most recent form and composer in this tab. No file data, schema or server history.
function draftSlot<T>(key: string | null, valid: (value: T) => boolean) {
  let current: T | undefined;
  if (key) {
    try {
      const saved = JSON.parse(sessionStorage.getItem(key) ?? 'null');
      if (saved && valid(saved)) current = saved;
    } catch { /* Storage unavailable or damaged. Keep edits in memory. */ }
  }
  return {
    get value() { return current; },
    set(value?: T) {
      current = value;
      if (!key) return;
      try {
        if (value) sessionStorage.setItem(key, JSON.stringify(value));
        else sessionStorage.removeItem(key);
      } catch { /* The active editor still owns the unsent input. */ }
    },
  };
}

export function useClarificationDrafts(workitemId: number | string, conversationId: number | null) {
  const workspace = useAuthStore(state => state.currentWorkspace?.id);
  const user = useAuthStore(state => state.user?.id);
  return useMemo(() => {
    const scope = workspace && user && conversationId
      ? `aw.clarification:${workspace}:${user}:${workitemId}:${conversationId}` : null;
    return {
      composer: draftSlot<MessageDraft>(scope && `${scope}:message`, value => typeof value.text === 'string'
        && (value.clientMessageId === undefined || typeof value.clientMessageId === 'string')),
      answer: draftSlot<AnswerDraft>(scope && `${scope}:answer`, value => Number.isSafeInteger(value.turnId)
        && typeof value.requestId === 'string' && value.values && typeof value.values === 'object'
        && value.otherText && typeof value.otherText === 'object'),
    };
  }, [workspace, user, workitemId, conversationId]);
}
