import React from 'react';
import { createRoot } from 'react-dom/client';
import axios from 'axios';
import { apiClient } from '../src/shared/api/client';
import { useAuthStore } from '../src/shared/auth/store';
import { LocaleProvider } from '../src/shared/i18n/LocaleProvider';
import { i18n } from '../src/shared/i18n';
import { handlers } from '../src/test/mocks/handlers';
import { mobileModels, fixtureIdentity } from './mobile-adaptation-models';

if (!import.meta.env.DEV) throw new Error('Mobile fixture is development-only');
const params = new URLSearchParams(location.search);
// Synthetic browser identity belongs to this isolated fixture, never the production app.
const device = params.get('device') ?? (innerWidth < 768 ? 'mobile' : 'desktop');
Object.defineProperty(navigator, 'userAgentData', { configurable: true, value: { mobile: device === 'mobile' } });
Object.defineProperty(navigator, 'userAgent', { configurable: true, value: device === 'mobile' ? 'Mozilla/5.0 (iPhone) Mobile' : 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/143.0' });
const requestedPath = params.get('path') || '/workbench';
const locale = params.get('locale') === 'en-US' ? 'en-US' : 'zh-CN';
const records: Array<{ method: string; path: string; source: string; status: number }> = [];
const unmatched: string[] = [];
const errors: string[] = [];
const consoleErrors: string[] = [];
const staticFetch = window.fetch.bind(window);
const authTransitions: unknown[] = [];
useAuthStore.subscribe(state => authTransitions.push({ authenticated: state.accessToken !== null, workspace: state.currentWorkspace?.id, stack: new Error().stack?.split('\n').slice(1, 9) }));
const originalError = console.error.bind(console);
console.error = (...args) => { consoleErrors.push(args.map(String).join(' ').slice(0, 2000)); originalError(...args); };
window.addEventListener('error', event => errors.push(event.message));
const validationRejections: Array<{ fields: string[] }> = [];
window.addEventListener('unhandledrejection', event => {
  const reason = event.reason as { errorFields?: Array<{ name: Array<string | number>; errors: string[] }> } | null;
  if (reason && typeof reason === 'object' && Array.isArray(reason.errorFields)) {
    validationRejections.push({ fields: reason.errorFields.map(field => field.name.join('.')) });
    return;
  }
  errors.push(String(event.reason));
});

async function resolve(request: Request): Promise<Response> {
  const url = new URL(request.url);
  if (url.origin === location.origin && request.method === 'GET' && ['/help/content.json', '/help/content.en-US.json'].includes(url.pathname)) return staticFetch(new Request(url, { credentials: 'omit' }));
  if (url.origin === location.origin && request.method === 'GET' && url.pathname === '/logo.svg') return new Response('<svg xmlns="http://www.w3.org/2000/svg" width="32" height="32"><rect width="32" height="32" fill="#1677ff"/></svg>', { headers: { 'Content-Type': 'image/svg+xml' } });
  if (url.origin !== location.origin || !url.pathname.startsWith('/api/')) {
    unmatched.push(`${request.method} ${url.origin}${url.pathname}`);
    throw new Error(`Fixture blocked external/non-API request: ${request.method} ${url.pathname}`);
  }
  const own = await mobileModels(request, params);
  if (own) { records.push({ method: request.method, path: url.pathname, source: 'mobile-model', status: own.status }); return own; }
  for (const handler of handlers) {
    const result = await handler.run({ request: request.clone(), requestId: `mobile-${records.length}`, resolutionContext: { baseUrl: location.origin } });
    if (result?.response) {
      records.push({ method: request.method, path: url.pathname, source: 'baseline-handler', status: result.response.status });
      return result.response;
    }
  }
  const key = `${request.method} ${url.pathname}`;
  unmatched.push(key);
  records.push({ method: request.method, path: url.pathname, source: 'UNMATCHED', status: 599 });
  throw new Error(`Unmatched isolated mobile contract: ${key}`);
}
const adapter = async (config: any) => {
  const url = new URL(config.url, location.origin);
  Object.entries(config.params || {}).forEach(([key, value]) => { if (value != null) url.searchParams.set(key, String(value)); });
  const method = (config.method || 'GET').toUpperCase();
  const response = await resolve(new Request(url, { method, body: ['GET', 'HEAD'].includes(method) ? undefined : config.data, headers: { 'Content-Type': 'application/json' } }));
  return { data: await response.json(), status: response.status, statusText: response.statusText, headers: {}, config };
};
axios.defaults.adapter = adapter;
apiClient.defaults.adapter = adapter;
window.fetch = ((input: RequestInfo | URL, init?: RequestInit) => resolve(input instanceof Request ? new Request(input, init) : new Request(new URL(String(input), location.origin), init))) as typeof fetch;
class IsolatedSocket extends EventTarget {
  static CONNECTING = 0; static OPEN = 1; static CLOSING = 2; static CLOSED = 3;
  readyState = 1; bufferedAmount = 0; protocol = ''; extensions = ''; binaryType = 'blob';
  onopen: ((e: Event) => void) | null = null; onclose: ((e: Event) => void) | null = null; onmessage = null; onerror = null;
  constructor(public url: string) { super(); setTimeout(() => { const e = new Event('open'); this.dispatchEvent(e); this.onopen?.(e); }, 0); }
  send(_data: unknown) { /* Closed in-memory real-time boundary; never forwards tokens. */ }
  close() { this.readyState = 3; const e = new Event('close'); this.dispatchEvent(e); this.onclose?.(e); }
}
window.WebSocket = IsolatedSocket as unknown as typeof WebSocket;
window.EventSource = class extends IsolatedSocket { static CONNECTING = 0; static OPEN = 1; static CLOSED = 2; } as unknown as typeof EventSource;
navigator.sendBeacon = () => false;
// Discard any state in this independent synthetic browser profile before importing the real router.
localStorage.clear(); sessionStorage.clear();
// Keep the one-time MCP entry hint out of unrelated page layout probes.
localStorage.setItem('autowonder.mcpSkillEntry.hintSeen', '1');
localStorage.setItem(`aw.locale.user.${fixtureIdentity.user.id}`, locale);
localStorage.setItem('aw.locale', locale);
localStorage.setItem('autowonder.appearance', params.get('dark') === '1' ? 'dark' : 'light');
const authEntry = ['/login', '/register', '/sso/complete'].some(path => requestedPath.startsWith(path));
const isolatedToken = `ISOLATED.${btoa(JSON.stringify({ exp: 4070908800, sub: 'synthetic-mobile' }))}.NOT_A_SIGNATURE`;
useAuthStore.setState({ ...fixtureIdentity, accessToken: authEntry ? null : isolatedToken, refreshToken: null });
if (params.get('state') === 'readonly') useAuthStore.setState({ accessLevel: 'READ_ONLY' });
if (requestedPath.startsWith('/email-verification')) useAuthStore.setState({ accessToken: null, restrictedToken: 'ISOLATED_EMAIL_RESTRICTION' });
history.replaceState({}, '', requestedPath);
await i18n.changeLanguage(locale);
const fixture = {
  requestedPath, locale, device,
  snapshot: () => ({ requestedPath, device, actualPath: location.pathname + location.search, records, unmatched, errors, validationRejections, consoleErrors, authTransitions, text: document.body.innerText, layout: document.documentElement.dataset.uiLayout, width: innerWidth, height: innerHeight }),
  language: (value: string) => i18n.changeLanguage(value),
};
(window as any).__mobileFixture = fixture;
const { App } = await import('../src/app/App');
createRoot(document.getElementById('root')!).render(<LocaleProvider guestLocale={locale}><App /></LocaleProvider>);
