import { Modal } from 'antd';
import { createContext, useCallback, useContext, useLayoutEffect, useRef, useState, type ReactNode } from 'react';
import { createPortal } from 'react-dom';
import { useTranslation } from 'react-i18next';
import { useLocation, useNavigate } from 'react-router-dom';

type HeaderOverride = { title: string; backLabel: string; onBack: () => void };

export interface DetailSlots {
  top: HTMLDivElement | null;
  dock: HTMLDivElement | null;
  setHeader: (header: HeaderOverride | null) => void;
  setFallback: (to: string | null) => void;
  back: (fallback: string) => void;
  dirty: Set<symbol>;
}
export const MobileDetailContext = createContext<DetailSlots | null>(null);

// Actions stay in their feature's React tree, with the same permissions and handlers.
export function DetailDock({ children }: { children: ReactNode }) {
  const slots = useContext(MobileDetailContext);
  return slots?.dock ? createPortal(children, slots.dock) : <>{children}</>;
}

export function DetailTopAction({ children }: { children: ReactNode }) {
  const slots = useContext(MobileDetailContext);
  return slots?.top ? createPortal(children, slots.top) : <>{children}</>;
}

export function DetailHeaderOverride({ title, onBack, backLabel }: HeaderOverride) {
  const setHeader = useContext(MobileDetailContext)?.setHeader;
  const latest = useRef(onBack);
  useLayoutEffect(() => { latest.current = onBack; });
  useLayoutEffect(() => {
    if (!setHeader) return;
    setHeader({ title, backLabel, onBack: () => latest.current() });
    return () => setHeader(null);
  }, [setHeader, title, backLabel]);
  return null;
}

export function useDetailBack(fallback: string) {
  const back = useContext(MobileDetailContext)?.back;
  const navigate = useNavigate();
  return useCallback(() => {
    if (back) back(fallback);
    else navigate(fallback);
  }, [back, fallback, navigate]);
}

/** Only release this editor's guard after a successful save, immediately before navigating. */
export function useMobileEditGuard(dirty: boolean) {
  const guards = useContext(MobileDetailContext)?.dirty;
  const key = useRef(Symbol());
  useLayoutEffect(() => {
    if (!guards || !dirty) return;
    const id = key.current;
    guards.add(id);
    return () => { guards.delete(id); };
  }, [dirty, guards]);
  return useCallback(() => { guards?.delete(key.current); }, [guards]);
}

export function useDiscardLabels() {
  const { t } = useTranslation('mobile');
  return {
    title: t('details.discardTitle'), content: t('details.discardHint'),
    okText: t('details.discard'), cancelText: t('details.continueEditing'),
    okButtonProps: { danger: true }, centered: true,
  };
}

export function useConfirmDiscard() {
  const labels = useDiscardLabels();
  const initialFocus = 'cancel';
  return (onDiscard: () => void) => {
    Modal.confirm({ ...labels, onOk: onDiscard, autoFocusButton: initialFocus });
  };
}

// Give inline editors a history entry without exposing form contents in the URL or history.
// A stale Forward entry must never re-open a discarded form or bypass access checks.
export function useDetailEditor() {
  const mobile = !!useContext(MobileDetailContext);
  const location = useLocation();
  const navigate = useNavigate();
  const [source, setSource] = useState<string | null>(null);
  const inEditor = source !== null && source === location.state?.editorSource;
  const inline = source === '';
  const committedKey = useRef(location.key);
  useLayoutEffect(() => {
    // The router can commit the history push after setSource renders. Only a new
    // location can end this edit session, including Back to its original source.
    if (committedKey.current === location.key) return;
    committedKey.current = location.key;
    if (source && !inEditor) setSource(null);
  }, [location.key, source, inEditor]);
  const setEditing = (open: boolean) => {
    if (open && mobile) {
      setSource(location.key);
      navigate({ pathname: location.pathname, search: location.search, hash: location.hash },
        { state: { ...location.state, editorSource: location.key } });
    } else {
      setSource(open ? '' : null);
      if (!open && inEditor) navigate(-1);
    }
  };
  return [inline || inEditor, setEditing] as const;
}
