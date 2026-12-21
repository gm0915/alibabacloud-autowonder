import { useEffect, useState } from 'react';
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { DisplayModeProvider, useDisplayMode } from './DisplayModeProvider';
import { useAuthStore } from '@/shared/auth/store';

let width = 390;
const listeners = new Set<() => void>();
function resize(next: number) { width = next; act(() => { listeners.forEach(listener => listener()); }); }
function Probe() {
  const { mode, isMobile, isMobileBrowser, setMode } = useDisplayMode();
  return <><output>{`${mode}:${isMobile ? 'mobile' : 'desktop'}:${isMobileBrowser ? 'mobile-browser' : 'desktop-browser'}`}</output>
    {(['mobile', 'desktop'] as const).map(value => <button key={value} onClick={() => setMode(value)}>{value}</button>)}
  </>;
}
function setUser(id: number) {
  act(() => useAuthStore.getState().setUser({ id, username: `user-${id}`, nickname: '', email: '' }));
}
beforeEach(() => {
  localStorage.clear();
  useAuthStore.setState({ user: null });
  width = 390;
  vi.spyOn(navigator, 'userAgent', 'get').mockReturnValue('Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) Mobile');
  vi.stubGlobal('matchMedia', (query: string) => ({
    get matches() { return query === '(max-width: 767px)' && width <= 767; },
    addEventListener: (_: string, listener: () => void) => listeners.add(listener),
    removeEventListener: (_: string, listener: () => void) => listeners.delete(listener),
  }));
});
afterEach(() => { cleanup(); vi.restoreAllMocks(); vi.unstubAllGlobals(); listeners.clear(); });

describe('display preference behavior', () => {
  it('defaults a mobile browser to mobile across portrait, landscape and desktop-width windows', () => {
    render(<DisplayModeProvider><Probe /></DisplayModeProvider>);
    expect(screen.getByRole('status')).toHaveTextContent('mobile:mobile:mobile-browser');
    expect(document.documentElement).toHaveAttribute('data-ui-layout', 'mobile');
    resize(767);
    resize(768);
    resize(1280);
    expect(screen.getByRole('status')).toHaveTextContent('mobile:mobile:mobile-browser');
    expect(document.documentElement).toHaveAttribute('data-ui-layout', 'mobile');
  });
  it('keeps a mobile browser selection across orientation changes and a later visit', () => {
    const first = render(<DisplayModeProvider><Probe /></DisplayModeProvider>);
    fireEvent.click(screen.getByRole('button', { name: 'desktop' }));
    resize(320);
    expect(screen.getByRole('status')).toHaveTextContent('desktop:desktop:mobile-browser');
    first.unmount();
    render(<DisplayModeProvider><Probe /></DisplayModeProvider>);
    expect(screen.getByRole('status')).toHaveTextContent('desktop:desktop:mobile-browser');
    fireEvent.click(screen.getByRole('button', { name: 'mobile' }));
    resize(1280);
    expect(screen.getByRole('status')).toHaveTextContent('mobile:mobile:mobile-browser');
  });
  it.each(['mobile', 'auto', 'desktop'])('keeps a narrow desktop browser in desktop despite a saved %s preference', saved => {
    vi.stubGlobal('navigator', { userAgent: 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/143.0.0.0', maxTouchPoints: 10 });
    localStorage.setItem('autowonder.ui.layout.user.anonymous', saved);
    render(<DisplayModeProvider><Probe /></DisplayModeProvider>);
    expect(screen.getByRole('status')).toHaveTextContent('desktop:desktop:desktop-browser');
    fireEvent.click(screen.getByRole('button', { name: 'mobile' }));
    resize(320);
    expect(document.documentElement).toHaveAttribute('data-ui-layout', 'desktop');
  });
  it.each([
    ['Mozilla/5.0 (Linux; Android 15) Chrome/143.0', 0],
    ['Mozilla/5.0 (iPad; CPU OS 18_0 like Mac OS X)', 5],
    ['Mozilla/5.0 (iPod; CPU iPhone OS 18_0 like Mac OS X)', 1],
    ['Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15) Version/18.0 Safari/605.1', 5],
  ])('recognizes mobile-browser fallback %s with %i touch points', (userAgent, maxTouchPoints) => {
    vi.stubGlobal('navigator', { userAgent, maxTouchPoints });
    resize(1280);
    render(<DisplayModeProvider><Probe /></DisplayModeProvider>);
    expect(screen.getByRole('status')).toHaveTextContent('mobile:mobile:mobile-browser');
  });
  it('uses mobile client hints even when the user agent has no mobile token', () => {
    vi.stubGlobal('navigator', { userAgent: 'Reduced user agent', maxTouchPoints: 0, userAgentData: { mobile: true } });
    render(<DisplayModeProvider><Probe /></DisplayModeProvider>);
    expect(screen.getByRole('status')).toHaveTextContent('mobile:mobile:mobile-browser');
  });
  it('keeps a non-touch Mac in desktop view at a narrow width', () => {
    vi.stubGlobal('navigator', { userAgent: 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15) Safari/605.1', maxTouchPoints: 0 });
    render(<DisplayModeProvider><Probe /></DisplayModeProvider>);
    expect(screen.getByRole('status')).toHaveTextContent('desktop:desktop:desktop-browser');
  });
  it.each(['auto', '{broken'])('falls back to the device default for the old or malformed preference %s', saved => {
    localStorage.setItem('autowonder.ui.layout.user.anonymous', saved);
    render(<DisplayModeProvider><Probe /></DisplayModeProvider>);
    expect(screen.getByRole('status')).toHaveTextContent('mobile:mobile:mobile-browser');
  });
  it('isolates users and restores their saved choice on a later visit', () => {
    setUser(7);
    const first = render(<DisplayModeProvider><Probe /></DisplayModeProvider>);
    fireEvent.click(screen.getByRole('button', { name: 'desktop' }));
    setUser(8);
    expect(screen.getByRole('status')).toHaveTextContent('mobile:mobile:mobile-browser');
    fireEvent.click(screen.getByRole('button', { name: 'mobile' }));
    setUser(7);
    expect(screen.getByRole('status')).toHaveTextContent('desktop:desktop:mobile-browser');
    first.unmount();
    render(<DisplayModeProvider><Probe /></DisplayModeProvider>);
    expect(screen.getByRole('status')).toHaveTextContent('desktop:desktop:mobile-browser');
  });
  it('ignores malformed saved values and storage removal restores the mobile-browser default', () => {
    setUser(7);
    localStorage.setItem('autowonder.ui.layout.user.7', '{broken');
    render(<DisplayModeProvider><Probe /></DisplayModeProvider>);
    expect(screen.getByRole('status')).toHaveTextContent('mobile:mobile:mobile-browser');
    fireEvent.click(screen.getByRole('button', { name: 'desktop' }));
    localStorage.removeItem('autowonder.ui.layout.user.7');
    act(() => window.dispatchEvent(new StorageEvent('storage', { key: 'autowonder.ui.layout.user.7', newValue: null })));
    expect(screen.getByRole('status')).toHaveTextContent('mobile:mobile:mobile-browser');
  });
  it('still switches when browser policy denies reading and writing storage', () => {
    const storage = localStorage;
    const owner: Storage = Object.prototype.hasOwnProperty.call(storage, 'getItem') ? storage : Object.getPrototypeOf(storage);
    const getItem = storage.getItem.bind(storage);
    const setItem = storage.setItem.bind(storage);
    vi.spyOn(owner, 'getItem').mockImplementation((key: string) => {
      if (key.startsWith('autowonder.ui.layout.')) throw new Error('denied');
      return getItem(key);
    });
    vi.spyOn(owner, 'setItem').mockImplementation((key: string, value: string) => {
      if (key.startsWith('autowonder.ui.layout.')) throw new Error('denied');
      return setItem(key, value);
    });
    render(<DisplayModeProvider><Probe /></DisplayModeProvider>);
    expect(screen.getByRole('status')).toHaveTextContent('mobile:mobile:mobile-browser');
    fireEvent.click(screen.getByRole('button', { name: 'desktop' }));
    expect(screen.getByRole('status')).toHaveTextContent('desktop:desktop:mobile-browser');
    setUser(8);
    expect(screen.getByRole('status')).toHaveTextContent('mobile:mobile:mobile-browser');
  });
  it('preserves mounted state and effects while changing modes or users', () => {
    const mounted = vi.fn();
    const unmounted = vi.fn();
    function Draft() {
      const [draft, setDraft] = useState('');
      useEffect(() => { mounted(); return unmounted; }, []);
      return <input aria-label="draft" value={draft} onChange={event => setDraft(event.target.value)} />;
    }
    render(<DisplayModeProvider><Probe /><Draft /></DisplayModeProvider>);
    fireEvent.change(screen.getByRole('textbox'), { target: { value: 'unsent draft' } });
    fireEvent.click(screen.getByRole('button', { name: 'desktop' }));
    resize(1024);
    setUser(7);
    expect(screen.getByRole('textbox')).toHaveValue('unsent draft');
    expect(mounted).toHaveBeenCalledTimes(1);
    expect(unmounted).not.toHaveBeenCalled();
  });
  it('continues to work when localStorage is unavailable', () => {
    vi.stubGlobal('localStorage', undefined);
    render(<DisplayModeProvider><Probe /></DisplayModeProvider>);
    expect(screen.getByRole('status')).toHaveTextContent('mobile:mobile:mobile-browser');
    fireEvent.click(screen.getByRole('button', { name: 'desktop' }));
    expect(screen.getByRole('status')).toHaveTextContent('desktop:desktop:mobile-browser');
  });
  it('exposes a no-op setMode when used outside the provider', () => {
    function Bare() {
      const { mode, isMobile, isMobileBrowser, setMode } = useDisplayMode();
      return <>
        <output>{`${mode}:${isMobile ? 'mobile' : 'desktop'}:${isMobileBrowser ? 'mobile-browser' : 'desktop-browser'}`}</output>
        <button onClick={() => setMode('mobile')}>bare-mobile</button>
        <button onClick={() => setMode('desktop')}>bare-desktop</button>
      </>;
    }
    render(<Bare />);
    expect(screen.getByRole('status')).toHaveTextContent('desktop:desktop:desktop-browser');
    fireEvent.click(screen.getByRole('button', { name: 'bare-mobile' }));
    fireEvent.click(screen.getByRole('button', { name: 'bare-desktop' }));
    expect(screen.getByRole('status')).toHaveTextContent('desktop:desktop:desktop-browser');
  });
});
