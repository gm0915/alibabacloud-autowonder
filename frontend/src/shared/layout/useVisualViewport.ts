import { useLayoutEffect } from 'react';

function hasEditableFocus(): boolean {
  const element = document.activeElement;
  if (element instanceof HTMLTextAreaElement) return !element.readOnly && !element.matches(':disabled');
  if (element instanceof HTMLInputElement) {
    return /^(text|search|url|tel|email|password|number)$/.test(element.type)
      && !element.readOnly && !element.matches(':disabled');
  }
  const editable = element?.closest('[contenteditable]');
  return editable != null && editable.getAttribute('contenteditable') !== 'false';
}

/** Constrain the mobile shell to visible browser space without treating pinch zoom as layout. */
export function useVisualViewport(mobile: boolean): void {
  useLayoutEffect(() => {
    const root = document.documentElement;
    const reset = () => {
      root.style.removeProperty('--aw-mobile-viewport-height');
      delete root.dataset.uiKeyboard;
    };
    if (!mobile) { reset(); return; }
    const viewport = window.visualViewport;
    let active = true;
    const sync = () => {
      if (!active) return;
      const normalScale = viewport && Math.abs(viewport.scale - 1) < 0.05;
      const visibleHeight = viewport ? Math.min(window.innerHeight, viewport.height + viewport.offsetTop) : 0;
      if (!normalScale || !Number.isFinite(visibleHeight) || visibleHeight <= 0) {
        root.style.removeProperty('--aw-mobile-viewport-height');
        root.dataset.uiKeyboard = 'closed';
        return;
      }
      root.style.setProperty('--aw-mobile-viewport-height', `${visibleHeight}px`);
      root.dataset.uiKeyboard = hasEditableFocus() && window.innerHeight - viewport.height > 120 ? 'open' : 'closed';
    };
    // activeElement changes after focusout; defer until the next focus target is established.
    const afterBlur = () => { queueMicrotask(sync); };
    sync();
    viewport?.addEventListener('resize', sync);
    viewport?.addEventListener('scroll', sync);
    window.addEventListener('resize', sync);
    document.addEventListener('focusin', sync);
    document.addEventListener('focusout', afterBlur);
    return () => {
      active = false;
      viewport?.removeEventListener('resize', sync);
      viewport?.removeEventListener('scroll', sync);
      window.removeEventListener('resize', sync);
      document.removeEventListener('focusin', sync);
      document.removeEventListener('focusout', afterBlur);
      reset();
    };
  }, [mobile]);
}
