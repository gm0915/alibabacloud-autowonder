import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { createMemoryRouter, Link, matchRoutes, Outlet, RouterProvider, useLocation, useParams } from 'react-router-dom';
import { describe, expect, it, vi } from 'vitest';
import { createAppRoutes } from './router';

const loaded = vi.hoisted(() => ({ detail: vi.fn(), repos: vi.fn(), autopilot: vi.fn() }));

vi.mock('@/features/workitem/WorkitemListPage', () => ({
  WorkitemListPage: () => <Link to="/workitems/42">open workitem</Link>,
}));
vi.mock('@/features/workitem/WorkitemDetailPage', () => {
  loaded.detail();
  return {
    WorkitemDetailPage: () => <div>workitem {useParams().id}<Link to="/repos?tab=map">open repo map</Link></div>,
  };
});
vi.mock('@/features/repo/ReposHubPage', () => {
  loaded.repos();
  return { ReposHubPage: () => <div>repositories {useLocation().search}</div> };
});
vi.mock('@/features/autopilot/AutopilotPage', () => {
  loaded.autopilot();
  return { AutopilotPage: () => <div>autopilot workspace page</div> };
});

describe('workitem entry route loading', () => {
  it('places the runtime list in the settings shell and keeps runtime details independent', () => {
    const routes = createAppRoutes();
    const settingsParent = matchRoutes(routes, '/executors')!.at(-2)!.route;
    expect(matchRoutes(routes, '/runtimes')!.at(-2)!.route).toBe(settingsParent);
    const detail = matchRoutes(routes, '/runtimes/9')!;
    expect(detail.at(-1)!.params.id).toBe('9');
    expect(detail.at(-2)!.route).toBe(matchRoutes(routes, '/agents/9')!.at(-2)!.route);
    expect(detail.some(match => match.route === settingsParent)).toBe(false);
  });

  it('loads the editor and repository map only when navigating to their pages', async () => {
    // 仓库页现在挂在空间页框（SettingsShell）下，需递归收集路由才能找到。
    const flatten = (routes: ReturnType<typeof createAppRoutes>): ReturnType<typeof createAppRoutes> => routes
      .flatMap((route) => [route, ...(route.children ? flatten(route.children) : [])]);
    const routes = flatten(createAppRoutes())
      .filter(route => ['/workitems', '/workitems/:id', '/repos'].includes(route.path ?? ''));
    const router = createMemoryRouter(routes, { initialEntries: ['/workitems'] });
    render(<RouterProvider router={router} />);

    expect(screen.getByRole('link', { name: 'open workitem' })).toBeInTheDocument();
    expect(loaded.detail).not.toHaveBeenCalled();
    expect(loaded.repos).not.toHaveBeenCalled();

    await userEvent.click(screen.getByRole('link', { name: 'open workitem' }));
    expect(await screen.findByText('workitem 42')).toBeInTheDocument();
    expect(loaded.detail).toHaveBeenCalledOnce();
    expect(loaded.repos).not.toHaveBeenCalled();

    await userEvent.click(screen.getByRole('link', { name: 'open repo map' }));
    expect(await screen.findByText('repositories ?tab=map')).toBeInTheDocument();
    expect(loaded.repos).toHaveBeenCalledOnce();
    router.dispose();
  });
});

 it('isolates route render failures while preserving the parent shell and navigation', async () => {
  vi.spyOn(console, 'error').mockImplementation(() => {});
  function Broken() { throw new Error('private technical stack'); return null; }
  const route = createAppRoutes().flatMap(r => r.children ?? []).find(r => r.path === '/workitems/:id')!;
  const router = createMemoryRouter([{ element: <><Link to="/healthy">healthy navigation</Link><Outlet /></>, children: [
    { ...route, element: <Broken /> }, { path: '/healthy', element: <div>healthy page</div> },
  ] }], { initialEntries: ['/workitems/42'] });
  render(<RouterProvider router={router} />);
  expect(await screen.findByRole('link', { name: 'healthy navigation' })).toBeVisible();
  expect(screen.queryByText('Unexpected Application Error!')).not.toBeInTheDocument();
  expect(screen.queryByText('private technical stack')).not.toBeInTheDocument();
  await userEvent.click(screen.getByRole('link', { name: 'healthy navigation' }));
  expect(await screen.findByText('healthy page')).toBeVisible();
  router.dispose();
  vi.restoreAllMocks();
 });

  it('loads the autopilot page lazily only when navigating to its route', async () => {
    const flatten = (routes: ReturnType<typeof createAppRoutes>): ReturnType<typeof createAppRoutes> => routes
      .flatMap((route) => [route, ...(route.children ? flatten(route.children) : [])]);
    const routes = flatten(createAppRoutes())
      .filter(route => route.path === '/autopilot');
    const router = createMemoryRouter(routes, { initialEntries: ['/autopilot'] });
    render(<RouterProvider router={router} />);

    expect(await screen.findByText('autopilot workspace page')).toBeInTheDocument();
    expect(loaded.autopilot).toHaveBeenCalledOnce();
    router.dispose();
  });

describe('login config route registration', () => {
  it('registers the standalone login policy page under the platform branding path', () => {
    const flatten = (routes: ReturnType<typeof createAppRoutes>): ReturnType<typeof createAppRoutes> => routes
      .flatMap((route) => [route, ...(route.children ? flatten(route.children) : [])]);
    const route = flatten(createAppRoutes())
      .find((candidate) => candidate.path === '/workspaces/branding/login-config');

    expect(route).toBeDefined();
    expect(route?.element).toBeTruthy();
  });
});


describe('enterprise identity route registration', () => {
  it('registers the standalone identity configuration page without requiring a workspace', () => {
    const flatten = (routes: ReturnType<typeof createAppRoutes>): ReturnType<typeof createAppRoutes> => routes
      .flatMap((route) => [route, ...(route.children ? flatten(route.children) : [])]);
    const route = flatten(createAppRoutes())
      .find((candidate) => candidate.path === '/workspaces/branding/identity-config');

    expect(route).toBeDefined();
    expect(route?.element).toBeTruthy();
    expect((route?.element as React.ReactElement<{ requireWorkspace: boolean }>).props.requireWorkspace).toBe(false);
  });
});
