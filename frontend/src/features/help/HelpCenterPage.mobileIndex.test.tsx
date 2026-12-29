import { expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { HelpCenterPage } from './HelpCenterPage';

vi.mock('@/shared/layout/DisplayModeProvider', () => ({ useDisplayMode: () => ({ isMobile: true }) }));

it('finds a chapter by its navigation label or original article title', async () => {
  const scroll = vi.spyOn(window, 'scrollTo').mockImplementation(() => {});
  server.use(http.get('/help/content.json', () => HttpResponse.json([
    { id: 'user-guide', title: '新项目接入与交付流水线配置', markdown: '', sections: [] },
  ])));
  try {
    render(<MemoryRouter initialEntries={['/help']}><HelpCenterPage /></MemoryRouter>);
    const search = await screen.findByRole('textbox');
    for (const query of ['项目接入与交付', '新项目接入', '流水线配置']) {
      await userEvent.clear(search);
      await userEvent.type(search, query);
      expect(screen.getByRole('link', { name: '项目接入与交付' })).toHaveAttribute('href', '/help?chapter=user-guide');
    }
  } finally {
    scroll.mockRestore();
  }
});

it('searches section titles, follows the matched anchor and retains the query on return', async () => {
  const scroll = vi.spyOn(window, 'scrollTo').mockImplementation(() => {});
  server.use(http.get('/help/content.json', () => HttpResponse.json([
    { id: 'guide', title: 'Guide', markdown: '## Quick start', sections: [{ id: 'intro', title: 'Quick start' }] },
  ])));
  try {
    render(<MemoryRouter initialEntries={['/help']}><HelpCenterPage /></MemoryRouter>);
    await userEvent.type(await screen.findByRole('textbox', { name: '搜索章节或主题' }), 'quick');
    const link = screen.getByRole('link', { name: /Quick start/ });
    expect(link).toHaveAttribute('href', '/help?chapter=guide#intro');
    await userEvent.click(link);
    expect(await screen.findByRole('heading', { name: 'Quick start' })).toBeVisible();
    await userEvent.click(screen.getByRole('button', { name: '返回' }));
    expect(screen.getByRole('textbox')).toHaveValue('quick');
  } finally {
    scroll.mockRestore();
  }
});
