import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { message, Modal } from 'antd';
import { server } from '@/test/mocks/server';
import { useAuthStore } from '@/shared/auth/store';
import { EnvironmentVariablesPage } from './EnvironmentVariablesPage';

vi.mock('@/shared/layout/DisplayModeProvider', () => ({ useDisplayMode: () => ({ isMobile: true }) }));

const ok = (data: unknown) => HttpResponse.json({ success: true, code: '0', message: '', data });
const variables = [
  {
    id: 11, name: 'API_TOKEN', value: '**', description: '部署令牌',
    gmtCreate: '2026-09-16T10:00:00Z', gmtModified: '2026-09-17T10:00:00Z',
    version: 0, onlineMountCount: 0, draftMountCount: 0,
  },
  {
    id: 12, name: 'OTHER_KEY', value: 'https://example.test', valueType: 'PLAIN', description: '其他说明',
    gmtCreate: '2026-09-16T10:00:00Z', gmtModified: '2026-09-17T11:00:00Z',
    version: 1, onlineMountCount: 1, draftMountCount: 0,
  },
];

function LocationProbe() {
  const location = useLocation();
  return <output data-testid="location">{location.pathname}</output>;
}

function renderPage() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={['/settings/environment-variables']}>
        <Routes>
          <Route path="/settings/environment-variables" element={<EnvironmentVariablesPage />} />
          <Route path="/settings" element={<div>settings-route</div>} />
          <Route path="/agents" element={<div>agents-route</div>} />
        </Routes>
        <LocationProbe />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

describe('EnvironmentVariablesPage mobile callbacks', () => {
  beforeEach(() => {
    useAuthStore.getState().clear();
    useAuthStore.getState().setCurrentWorkspace({ id: 1, name: 'project', description: '' }, 'ADMIN');
    server.use(http.get('/api/environment-variables', () => ok(variables)));
  });

  afterEach(() => {
    message.destroy();
    Modal.destroyAll();
  });

  it('returns to settings from the mobile header back button', async () => {
    renderPage();
    expect(await screen.findByRole('heading', { name: '环境变量' })).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: '返回' }));
    expect(await screen.findByText('settings-route')).toBeInTheDocument();
    expect(screen.getByTestId('location')).toHaveTextContent('/settings');
  });

  it('filters the mobile list through the search input', async () => {
    renderPage();
    expect(await screen.findByText('API_TOKEN')).toBeInTheDocument();
    expect(screen.getByText('OTHER_KEY')).toBeInTheDocument();
    await userEvent.type(screen.getByLabelText('搜索环境变量'), 'other');
    await waitFor(() => expect(screen.queryByText('API_TOKEN')).not.toBeInTheDocument());
    expect(screen.getByText('OTHER_KEY')).toBeInTheDocument();
  });

  it('opens details from an inert mobile row cell and closes the drawer with its close button', async () => {
    renderPage();
    const row = await screen.findByRole('row', { name: /API_TOKEN/ });
    await userEvent.click(within(row).getByText('私密'));
    const drawer = await screen.findByRole('dialog', { name: '变量详情' });
    expect(within(drawer).getByText('API_TOKEN')).toBeInTheDocument();
    expect(within(drawer).getByText('部署令牌')).toBeInTheDocument();
    await userEvent.click(within(drawer).getByRole('button', { name: '关闭' }));
    await waitFor(() => expect(screen.queryByRole('dialog', { name: '变量详情' })).not.toBeInTheDocument());
  });

  it('opens details from the mobile name button and mounts from the drawer', async () => {
    renderPage();
    const row = await screen.findByRole('row', { name: /API_TOKEN/ });
    await userEvent.click(within(row).getByRole('button', { name: 'API_TOKEN' }));
    const drawer = await screen.findByRole('dialog', { name: '变量详情' });
    expect(within(drawer).getByText('部署令牌')).toBeInTheDocument();
    await userEvent.click(within(drawer).getByRole('button', { name: '挂载到数字员工' }));
    expect(await screen.findByText('agents-route')).toBeInTheDocument();
    expect(screen.getByTestId('location')).toHaveTextContent('/agents');
  });
});
