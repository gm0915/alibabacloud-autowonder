import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { MemoryRouter } from 'react-router-dom';
import { DisplayModeSwitch, MobileNavigation, StandaloneDisplayModeControl } from './MobileNavigation';
import { MobileSettingsPage } from './MobileSettingsPage';
import { i18n } from '@/shared/i18n';
import { http, HttpResponse } from 'msw';
import { DisplayModeProvider } from '@/shared/layout/DisplayModeProvider';
import { useAuthStore } from '@/shared/auth/store';
import { server } from '@/test/mocks/server';

beforeEach(() => {
  localStorage.clear();
  useAuthStore.getState().clear();
  vi.spyOn(navigator, 'userAgent', 'get').mockReturnValue('Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) Mobile');
});
afterEach(() => { cleanup(); vi.restoreAllMocks(); });

it('offers one icon-only control that directly switches both directions on a mobile browser', () => {
  localStorage.setItem('autowonder.ui.layout.user.anonymous', 'mobile');
  render(<DisplayModeProvider><DisplayModeSwitch /></DisplayModeProvider>);
  const desktop = screen.getByRole('button', { name: i18n.t('mobile:mode.switchDesktop') });
  expect(screen.getAllByRole('button')).toHaveLength(1);
  expect(desktop.textContent).toBe('');
  expect(desktop).toHaveAttribute('title', i18n.t('mobile:mode.switchDesktop'));
  expect(desktop).not.toHaveAttribute('aria-haspopup');
  fireEvent.click(desktop);
  const mobile = screen.getByRole('button', { name: i18n.t('mobile:mode.switchMobile') });
  expect(screen.getAllByRole('button')).toHaveLength(1);
  expect(mobile.textContent).toBe('');
  fireEvent.click(mobile);
  expect(document.documentElement).toHaveAttribute('data-ui-layout', 'mobile');
});

it.each(['mobile', 'auto'])('hides both entry points on a desktop browser with a stale %s selection', saved => {
  vi.spyOn(navigator, 'userAgent', 'get').mockReturnValue('Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/143.0');
  localStorage.setItem('autowonder.ui.layout.user.anonymous', saved);
  render(<DisplayModeProvider><DisplayModeSwitch /><StandaloneDisplayModeControl /></DisplayModeProvider>);
  expect(screen.queryByRole('button')).not.toBeInTheDocument();
  expect(document.querySelector('.aw-standalone-display-mode')).toBeNull();
  expect(document.documentElement).toHaveAttribute('data-ui-layout', 'desktop');
});

it('keeps the fixed desktop recovery control available on a mobile browser in landscape', () => {
  vi.spyOn(window, 'matchMedia').mockImplementation(query => ({ media: query, matches: false, addEventListener: vi.fn(), removeEventListener: vi.fn() }) as unknown as MediaQueryList);
  localStorage.setItem('autowonder.ui.layout.user.anonymous', 'desktop');
  render(<DisplayModeProvider><StandaloneDisplayModeControl /></DisplayModeProvider>);
  expect(document.querySelector('.aw-standalone-display-mode')).toHaveAttribute('data-compact-recovery', 'true');
  fireEvent.click(screen.getByRole('button', { name: i18n.t('mobile:mode.switchMobile') }));
  expect(document.documentElement).toHaveAttribute('data-ui-layout', 'mobile');
});

it.each(['/chief', '/chief/'])('links the four primary destinations in the approved order and identifies %s as active', path => {
  render(<MemoryRouter initialEntries={[path]}><MobileNavigation /></MemoryRouter>);
  const links = within(screen.getByRole('navigation')).getAllByRole('link');
  expect(links.map(link => link.getAttribute('href'))).toEqual(['/workbench', '/chief', '/workitems', '/settings']);
  expect(links[1]).toHaveAttribute('aria-current', 'page');
});

it('keeps every workspace destination and account function reachable from the mobile index', async () => {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  render(<QueryClientProvider client={client}><MemoryRouter><MobileSettingsPage /></MemoryRouter></QueryClientProvider>);
  await screen.findByRole('link', { name: i18n.t('shell:nav.scheduledTasks') });
  const hrefs = screen.getAllByRole('link').map(link => link.getAttribute('href'));
  expect(hrefs).toEqual(expect.arrayContaining([
    '/workbench', '/workitems', '/scheduled-tasks', '/executions', '/workitems/recycled', '/insights', '/office',
    '/agents', '/squads', '/sdlcs', '/runtimes', '/executors', '/repos', '/memories', '/skills',
    '/status-templates', '/settings/environment-variables', '/integrations', '/settings/members', '/settings/backups', '/audit-logs',
    '/profile/settings', '/notifications', '/help', '/about', '/workspaces', '/workspaces/branding',
  ]));
});

it('uses the existing capability gate to hide unavailable scheduled tasks', async () => {
  server.use(http.get('/api/capabilities/scheduled-task', () => HttpResponse.json({
    success: true, data: { available: false, mode: 'V037_NOT_READY', clusterReady: false, reason: 'NOT_READY' },
  })));
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  render(<QueryClientProvider client={client}><MemoryRouter><MobileSettingsPage /></MemoryRouter></QueryClientProvider>);
  await client.fetchQuery({ queryKey: ['capabilities', 'scheduled-task'] });
  expect(screen.queryByRole('link', { name: i18n.t('shell:nav.scheduledTasks') })).not.toBeInTheDocument();
  expect(screen.getByRole('link', { name: i18n.t('shell:nav.executions') })).toHaveAttribute('href', '/executions');
});
