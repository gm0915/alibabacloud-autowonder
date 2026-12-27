import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { i18n } from '@/shared/i18n';
import { HubPageShell } from '@/shared/ui/HubPage';
import { Select } from '@/shared/ui/AdaptiveSelect';
import { MobileSettingsPage } from './MobileSettingsPage';

vi.mock('@/shared/layout/DisplayModeProvider', () => ({ useDisplayMode: () => ({ isMobile: true }) }));
afterEach(cleanup);
function Path() {
  return <output>{useLocation().search}</output>;
}
describe('settings v002', () => {
  it('finds leaf destinations, clears search and exposes system settings directly', () => {
    const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    render(
      <MemoryRouter>
        <QueryClientProvider client={client}>
          <MobileSettingsPage />
        </QueryClientProvider>
      </MemoryRouter>,
    );
    const field = screen.getByRole('searchbox');
    fireEvent.change(field, { target: { value: i18n.t('settings:rolesTab') } });
    expect(screen.getByRole('link', { name: i18n.t('settings:rolesTab') })).toHaveAttribute(
      'href',
      '/settings/members?tab=roles',
    );
    fireEvent.change(field, { target: { value: 'MCP' } });
    expect(screen.getByRole('link', { name: i18n.t('profile:tabs.mcp') })).toHaveAttribute(
      'href',
      '/profile/settings?tab=mcp',
    );
    fireEvent.change(field, { target: { value: '' } });
    expect(document.querySelector('a[href="/settings?section=system"]')).toBeVisible();
    expect(document.querySelector('details')).toBeNull();
  });
  it('keeps unrelated query parameters when entering a hub and returning', () => {
    render(
      <MemoryRouter initialEntries={['/repos?workspaceId=42']}>
        <Path />
        <HubPageShell
          title="Repositories"
          description={null}
          activeTab="list"
          onTabChange={vi.fn()}
          items={[{ key: 'list', label: 'List', children: <div>Rows</div> }]}
        />
      </MemoryRouter>,
    );
    fireEvent.click(screen.getByRole('button', { name: 'List' }));
    expect(screen.getByText('Rows')).toBeVisible();
    expect(screen.getByRole('status')).toHaveTextContent('?workspaceId=42&tab=list');
    fireEvent.click(screen.getByRole('button', { name: i18n.t('mobile:details.back') }));
    expect(screen.getByRole('status')).toHaveTextContent(/^\?workspaceId=42$/);
  });
  it('opens the mobile option panel and emits the original numeric value', async () => {
    const onChange = vi.fn();
    render(
      <Select
        aria-label="Role"
        value={1}
        onChange={onChange}
        options={[
          { label: 'Reader', value: 1 },
          { label: 'Editor', value: 2 },
        ]}
      />,
    );
    fireEvent.mouseDown(document.querySelector('.ant-select-selector')!);
    await waitFor(() => expect(screen.getByText('Role')).toBeVisible());
    fireEvent.click(screen.getByText('Editor'));
    await waitFor(() => expect(onChange).toHaveBeenCalledWith(2, expect.objectContaining({ value: 2 })));
  });
});
