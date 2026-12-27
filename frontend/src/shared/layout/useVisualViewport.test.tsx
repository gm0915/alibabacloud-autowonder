import { useEffect, useState } from 'react';
import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { DisplayModeProvider, useDisplayMode } from './DisplayModeProvider';
import { useAuthStore } from '@/shared/auth/store';

let viewport: EventTarget & { height: number; offsetTop: number; scale: number };
const mounted = vi.fn();
function Draft() {
  const { setMode } = useDisplayMode();
  const [draft, setDraft] = useState('');
  useEffect(() => { mounted(); }, []);
  return <><textarea aria-label="draft" value={draft} onChange={event => setDraft(event.target.value)} />
    <button onClick={() => setMode('desktop')}>desktop</button><button onClick={() => setMode('mobile')}>mobile</button></>;
}
function updateViewport(next: Partial<typeof viewport>, event = 'resize') {
  Object.assign(viewport, next);
  act(() => viewport.dispatchEvent(new Event(event)));
}
const root = () => document.documentElement;
const height = () => root().style.getPropertyValue('--aw-mobile-viewport-height');

beforeEach(() => {
  vi.spyOn(navigator, 'userAgent', 'get').mockReturnValue('Mozilla/5.0 (iPhone) Mobile');
  localStorage.clear();
  useAuthStore.getState().clear();
  mounted.mockClear();
  viewport = Object.assign(new EventTarget(), { height: 844, offsetTop: 0, scale: 1 });
  vi.stubGlobal('visualViewport', viewport);
  vi.stubGlobal('innerHeight', 844);
  const original = window.matchMedia;
  vi.spyOn(window, 'matchMedia').mockImplementation(query => ({ ...original(query), matches: query === '(max-width: 767px)' }));
});
afterEach(() => { cleanup(); vi.restoreAllMocks(); vi.unstubAllGlobals(); });

describe('mobile visual viewport', () => {
  it('uses keyboard height while retaining the same mounted composer and draft, then restores on blur', async () => {
    render(<DisplayModeProvider><Draft /></DisplayModeProvider>);
    const input = screen.getByRole('textbox');
    fireEvent.change(input, { target: { value: 'unsent keyboard draft' } });
    expect(height()).toBe('844px');
    act(() => input.focus());
    updateViewport({ height: 420 });
    expect(height()).toBe('420px');
    expect(root()).toHaveAttribute('data-ui-keyboard', 'open');
    expect(screen.getByRole('textbox')).toBe(input);
    expect(input).toHaveValue('unsent keyboard draft');
    expect(mounted).toHaveBeenCalledTimes(1);
    act(() => input.blur());
    updateViewport({ height: 844 });
    await waitFor(() => expect(root()).toHaveAttribute('data-ui-keyboard', 'closed'));
    expect(height()).toBe('844px');
    expect(input).toHaveValue('unsent keyboard draft');
  });
  it('does not interpret pinch zoom as a keyboard or shrink the layout for zoom', () => {
    render(<DisplayModeProvider><Draft /></DisplayModeProvider>);
    act(() => screen.getByRole('textbox').focus());
    updateViewport({ height: 420, scale: 2 });
    expect(root()).toHaveAttribute('data-ui-keyboard', 'closed');
    expect(height()).toBe('');
  });
  it('tracks offset scroll but only detects a keyboard when an editable control owns focus', async () => {
    render(<DisplayModeProvider><Draft /></DisplayModeProvider>);
    updateViewport({ height: 420, offsetTop: 30 }, 'scroll');
    expect(height()).toBe('450px');
    expect(root()).toHaveAttribute('data-ui-keyboard', 'closed');
    act(() => screen.getByRole('textbox').focus());
    expect(root()).toHaveAttribute('data-ui-keyboard', 'open');
    act(() => screen.getByRole('button', { name: 'mobile' }).focus());
    await waitFor(() => expect(root()).toHaveAttribute('data-ui-keyboard', 'closed'));
    updateViewport({ height: 820, offsetTop: 80 });
    expect(height()).toBe('844px');
  });
  it('falls back to CSS dynamic viewport height without the visualViewport API', () => {
    vi.stubGlobal('visualViewport', undefined);
    render(<DisplayModeProvider><Draft /></DisplayModeProvider>);
    expect(root()).toHaveAttribute('data-ui-keyboard', 'closed');
    expect(height()).toBe('');
  });
  it('clears mobile root state and ignores old viewport events after switching to desktop or unmounting', () => {
    const view = render(<DisplayModeProvider><Draft /></DisplayModeProvider>);
    act(() => screen.getByRole('textbox').focus());
    updateViewport({ height: 420 });
    expect(root()).toHaveAttribute('data-ui-keyboard', 'open');
    fireEvent.click(screen.getByRole('button', { name: 'desktop' }));
    expect(root()).not.toHaveAttribute('data-ui-keyboard');
    expect(height()).toBe('');
    updateViewport({ height: 400 });
    expect(height()).toBe('');
    fireEvent.click(screen.getByRole('button', { name: 'mobile' }));
    expect(height()).toBe('400px');
    view.unmount();
    updateViewport({ height: 300 }, 'scroll');
    expect(root()).not.toHaveAttribute('data-ui-keyboard');
    expect(height()).toBe('');
  });
});
