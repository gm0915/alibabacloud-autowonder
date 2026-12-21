import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter } from 'react-router-dom';
import { useAuthStore } from '@/shared/auth/store';
import { WorkspacePageHeader } from './WorkspacePageHeader';
import { MCP_SKILL_HINT_KEY } from './McpSkillEntryButton';

vi.mock('@/features/chiefOfStaff/ChiefOfStaff', () => ({ ChiefOfStaff: () => null }));
vi.mock('@/shared/i18n/LanguageSwitch', () => ({ LanguageSwitch: () => null }));
vi.mock('@/shared/theme/AppearanceProvider', () => ({ AppearanceSwitch: () => null }));
vi.mock('@/shared/ui/HelpCenterLink', () => ({ HelpCenterLink: () => null }));
vi.mock('@/shared/ui/NotificationBell', () => ({ NotificationBell: () => null }));
vi.mock('@/shared/ui/UserMenu', () => ({ UserMenu: () => null }));
vi.mock('./ChiefEntryButton', () => ({ ChiefEntryButton: () => <button type="button">Chief</button> }));

function renderHeader() {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter>
        <WorkspacePageHeader />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

describe('WorkspacePageHeader', () => {
  beforeEach(() => {
    useAuthStore.getState().clear();
    localStorage.removeItem(MCP_SKILL_HINT_KEY);
  });

  afterEach(() => {
    useAuthStore.getState().clear();
    localStorage.removeItem(MCP_SKILL_HINT_KEY);
  });

  it('shows the MCP+SKILL entry right after Chief for signed-in users', () => {
    useAuthStore.getState().setUser({ id: 1, username: 'alice', nickname: '爱丽丝', email: '' });
    renderHeader();

    const entry = screen.getByRole('button', { name: 'MCP+SKILL 配置入口' });
    const chief = screen.getByRole('button', { name: 'Chief' });
    expect(chief.compareDocumentPosition(entry) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
  });

  it('hides the MCP+SKILL entry for anonymous visitors', () => {
    renderHeader();
    expect(screen.queryByRole('button', { name: 'MCP+SKILL 配置入口' })).not.toBeInTheDocument();
  });
});
