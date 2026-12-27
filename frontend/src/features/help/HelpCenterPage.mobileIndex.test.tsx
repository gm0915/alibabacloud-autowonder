import { expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { HelpCenterPage } from './HelpCenterPage';

vi.mock('@/shared/layout/DisplayModeProvider', () => ({ useDisplayMode: () => ({ isMobile: true }) }));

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
