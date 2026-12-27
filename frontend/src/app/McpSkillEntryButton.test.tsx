import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { createMemoryRouter, MemoryRouter, Route, RouterProvider, Routes, useLocation } from 'react-router-dom';
import { i18n } from '@/shared/i18n';
import { useAuthStore } from '@/shared/auth/store';
import { DisplayModeProvider } from '@/shared/layout/DisplayModeProvider';
import {
  MCP_SKILL_HINT_KEY,
  MCP_SKILL_SETTINGS_PATH,
  McpSkillEntryButton,
  readMcpSkillHintSeen,
} from './McpSkillEntryButton';

const TOOLTIP_ZH = '可通过平台MCP + SKILL快捷可靠稳定地配置和操作平台';

function LocationProbe() {
  const location = useLocation();
  return <div data-testid="location-probe">{location.pathname}{location.search}</div>;
}

function renderEntry({ mobile = false }: { mobile?: boolean } = {}) {
  if (mobile) {
    vi.spyOn(navigator, 'userAgent', 'get').mockReturnValue('Mozilla/5.0 (iPhone) Mobile');
    localStorage.setItem('autowonder.ui.layout.user.anonymous', 'mobile');
  }
  return render(
    <DisplayModeProvider>
      <MemoryRouter initialEntries={['/workbench']}>
        <Routes>
          <Route path="*" element={<><McpSkillEntryButton /><LocationProbe /></>} />
        </Routes>
      </MemoryRouter>
    </DisplayModeProvider>,
  );
}

describe('McpSkillEntryButton', () => {
  beforeEach(() => {
    useAuthStore.getState().clear();
    vi.clearAllMocks();
    localStorage.removeItem(MCP_SKILL_HINT_KEY);
    localStorage.removeItem('autowonder.ui.layout.user.anonymous');
  });

  afterEach(async () => {
    await act(async () => { await i18n.changeLanguage('zh-CN'); });
    localStorage.removeItem(MCP_SKILL_HINT_KEY);
    localStorage.removeItem('autowonder.ui.layout.user.anonymous');
    vi.restoreAllMocks();
  });

  it('renders the entry and opens the first-visit hint without stacking the hover tooltip', async () => {
    renderEntry();

    const button = screen.getByRole('button', { name: 'MCP+SKILL 配置入口' });
    expect(button).toHaveTextContent('MCP+SKILL');
    expect(button.querySelector('svg')).not.toBeNull();
    expect(await screen.findByRole('status')).toHaveTextContent(TOOLTIP_ZH);
    expect(screen.getByRole('button', { name: '关闭提示' })).toBeInTheDocument();

    await userEvent.hover(button);
    await act(async () => { await new Promise((resolve) => setTimeout(resolve, 300)); });
    expect(document.querySelector('.ant-tooltip')).toBeNull();
  });

  it('closes the hint manually, persists the marker and skips the hint on remount', async () => {
    const view = renderEntry();
    await screen.findByRole('status');

    await userEvent.click(screen.getByRole('button', { name: '关闭提示' }));

    await waitFor(() => expect(screen.queryByRole('status')).not.toBeInTheDocument());
    expect(localStorage.getItem(MCP_SKILL_HINT_KEY)).toBe('1');
    expect(readMcpSkillHintSeen()).toBe(true);

    view.unmount();
    renderEntry();
    expect(screen.queryByRole('status')).not.toBeInTheDocument();
  });

  it('closes the hint on Escape and writes the marker', async () => {
    renderEntry();
    await screen.findByRole('status');

    fireEvent.keyDown(window, { key: 'Enter' });
    expect(screen.queryByRole('status')).toBeInTheDocument();
    fireEvent.keyDown(window, { key: 'Escape' });

    await waitFor(() => expect(screen.queryByRole('status')).not.toBeInTheDocument());
    expect(localStorage.getItem(MCP_SKILL_HINT_KEY)).toBe('1');
  });

  it('navigates to the MCP guide view on click and closes the hint', async () => {
    renderEntry();
    await screen.findByRole('status');

    await userEvent.click(screen.getByRole('button', { name: 'MCP+SKILL 配置入口' }));

    expect(await screen.findByTestId('location-probe')).toHaveTextContent(MCP_SKILL_SETTINGS_PATH);
    expect(localStorage.getItem(MCP_SKILL_HINT_KEY)).toBe('1');
    await waitFor(() => expect(screen.queryByRole('status')).not.toBeInTheDocument());
  });

  it('shows the hover tooltip once the first-visit hint has been dismissed', async () => {
    localStorage.setItem(MCP_SKILL_HINT_KEY, '1');
    renderEntry();

    const button = screen.getByRole('button', { name: 'MCP+SKILL 配置入口' });
    expect(screen.queryByRole('status')).not.toBeInTheDocument();

    await userEvent.hover(button);

    await waitFor(() => {
      expect(document.querySelector('.ant-tooltip')?.textContent).toContain(TOOLTIP_ZH);
    });
  });

  it('keeps working and navigates when localStorage is inaccessible', async () => {
    const originalStorage = Object.getOwnPropertyDescriptor(globalThis, 'localStorage');
    Object.defineProperty(globalThis, 'localStorage', {
      configurable: true,
      value: {
        getItem: () => { throw new Error('denied'); },
        setItem: () => { throw new Error('denied'); },
      },
    });
    try {
      renderEntry();
      expect(await screen.findByRole('status')).toHaveTextContent(TOOLTIP_ZH);

      await userEvent.click(screen.getByRole('button', { name: '关闭提示' }));
      await waitFor(() => expect(screen.queryByRole('status')).not.toBeInTheDocument());

      await userEvent.click(screen.getByRole('button', { name: 'MCP+SKILL 配置入口' }));
      expect(await screen.findByTestId('location-probe')).toHaveTextContent(MCP_SKILL_SETTINGS_PATH);
    } finally {
      if (originalStorage) Object.defineProperty(globalThis, 'localStorage', originalStorage);
      else delete (globalThis as unknown as Record<string, unknown>).localStorage;
    }
  });

  it('switches the hint and close labels to English', async () => {
    renderEntry();
    expect(await screen.findByRole('status')).toBeInTheDocument();

    await act(async () => { await i18n.changeLanguage('en-US'); });

    expect(screen.getByRole('button', { name: 'Open MCP and SKILL configuration' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Close hint' })).toBeInTheDocument();
    expect(screen.getByRole('status')).toHaveTextContent('Quickly, reliably and stably configure and operate the platform through platform MCP + SKILL');
  });

  it('uses the compact pill in mobile display mode', () => {
    renderEntry({ mobile: true });

    const button = screen.getByRole('button', { name: 'MCP+SKILL 配置入口' });
    expect(button).toHaveClass('aw-mcp-entry-compact');
    expect(button).toHaveTextContent('MCP+SKILL');
  });

  it('replaces history when clicked while already on profile settings', async () => {
    const router = createMemoryRouter(
      [{ path: '*', element: <><McpSkillEntryButton /><LocationProbe /></> }],
      { initialEntries: ['/workbench', '/profile/settings?tab=mcp'], initialIndex: 1 },
    );
    render(
      <DisplayModeProvider>
        <RouterProvider router={router} />
      </DisplayModeProvider>,
    );
    await screen.findByRole('status');

    await userEvent.click(screen.getByRole('button', { name: 'MCP+SKILL 配置入口' }));

    await waitFor(() => expect(router.state.location.search).toBe('?tab=mcp&view=guide'));
    expect(router.state.location.pathname).toBe('/profile/settings');
    expect(router.state.historyAction).toBe('REPLACE');
  });
});
