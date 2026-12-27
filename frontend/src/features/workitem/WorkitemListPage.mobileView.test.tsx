import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { useAuthStore } from '@/shared/auth/store';
import { DisplayModeProvider, useDisplayMode } from '@/shared/layout/DisplayModeProvider';
import { displayModeStorageKey } from '@/shared/layout/displayMode';
import { WorkitemListPage } from './WorkitemListPage';

function ModeControls() {
  const { setMode } = useDisplayMode();
  return <><button onClick={() => setMode('desktop')}>Desktop</button><button onClick={() => setMode('mobile')}>Phone</button></>;
}
function expectView(view: 'table' | 'kanban', mode: 'mobile' | 'desktop') {
  if (mode === 'mobile') {
    const toggle = view === 'table' ? '切换为看板' : '切换为列表';
    expect(screen.getByRole('button', { name: toggle })).toBeVisible();
    return;
  }
  const label = screen.getByLabelText(view === 'table' ? '表格视图' : '看板视图');
  expect(within(label.closest('label')!).getByRole('radio')).toBeChecked();
}
function renderPage(mode: 'mobile' | 'desktop') {
  localStorage.setItem(displayModeStorageKey(null), mode);
  return render(<DisplayModeProvider><QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
    <MemoryRouter><ModeControls /><WorkitemListPage /></MemoryRouter>
  </QueryClientProvider></DisplayModeProvider>);
}

describe('WorkitemList mobile first-visit view', () => {
  afterEach(() => { vi.restoreAllMocks(); });
  beforeEach(() => {
    vi.spyOn(navigator, 'userAgent', 'get').mockReturnValue('Mozilla/5.0 (iPhone) Mobile');
    useAuthStore.getState().clear();
    localStorage.clear();
    server.use(http.get('/api/workitems', () => HttpResponse.json({ success: true, code: '0', data: { list: [], total: 0, pageNum: 1, pageSize: 10 } })));
  });
  it.each(['mobile', 'desktop'] as const)('uses the %s first-visit view without persisting an implicit choice', mode => {
    renderPage(mode);
    expectView(mode === 'mobile' ? 'table' : 'kanban', mode);
    expect(localStorage.getItem('autowonder.workitems.view')).toBeNull();
  });
  it.each(['kanban', 'table'] as const)('keeps the explicit %s preference on mobile', preference => {
    localStorage.setItem('autowonder.workitems.view', preference);
    renderPage('mobile');
    expectView(preference, 'mobile');
  });
  it('retains the current view and unsubmitted search while switching display modes', () => {
    renderPage('mobile');
    expectView('table', 'mobile');
    const input = screen.getByPlaceholderText('搜索标题、工单号或外部 ID');
    expect(input).toHaveAccessibleName('搜索工单ID、外部工单ID或标题');
    expect(input).toHaveAttribute('enterKeyHint', 'search');
    fireEvent.change(input, { target: { value: 'Unsubmitted draft' } });
    fireEvent.click(screen.getByRole('button', { name: 'Desktop' }));
    expectView('table', 'desktop');
    expect(screen.getByPlaceholderText('搜索工单ID、外部工单ID或标题')).toBe(input);
    expect(input).toHaveValue('Unsubmitted draft');
    fireEvent.click(screen.getByLabelText('看板视图'));
    fireEvent.click(screen.getByRole('button', { name: 'Phone' }));
    expectView('kanban', 'mobile');
    expect(screen.getByPlaceholderText('搜索标题、工单号或外部 ID')).toBe(input);
    expect(input).toHaveValue('Unsubmitted draft');
  });
});
