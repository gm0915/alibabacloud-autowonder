import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { HelpCenterPage } from './HelpCenterPage';

vi.mock('@/shared/layout/DisplayModeProvider', () => ({ useDisplayMode: () => ({ isMobile: true }) }));

describe('HelpCenter mobile document scrolling', () => {
  let scrollY = 0;
  const windowScroll = vi.fn((_x: number, y: number) => { scrollY = y; });
  beforeEach(() => {
    scrollY = 0;
    windowScroll.mockClear();
    vi.spyOn(window, 'scrollY', 'get').mockImplementation(() => scrollY);
    vi.spyOn(window, 'scrollTo').mockImplementation(windowScroll);
    vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockImplementation(function (this: HTMLElement) {
      const positions: Record<string, number> = { one: 500, subsection: 700, two: 900 };
      const absoluteTop = positions[this.id] ?? (this.tagName === 'ARTICLE' ? 300 : 0);
      return { top: absoluteTop - scrollY, bottom: absoluteTop - scrollY + 50, left: 0, right: 390, width: 390, height: 50, x: 0, y: absoluteTop - scrollY, toJSON: () => ({}) };
    });
    server.use(http.get('/help/content.json', () => HttpResponse.json([
      { id: 'guide', title: 'Guide', markdown: '## One\n\nFirst section\n\n### Subsection\n\n#### Two\n\nSecond section', sections: [
        { id: 'one', title: 'One' }, { id: 'subsection', title: 'Subsection', level: 3 }, { id: 'two', title: 'Two', level: 4 },
      ] },
      { id: 'next', title: 'Next guide', markdown: '## Next section', sections: [{ id: 'next-section', title: 'Next section' }] },
    ])));
  });
  afterEach(() => { vi.restoreAllMocks(); });

  it('positions outline and next-chapter navigation in the window and follows window scroll for the active outline', async () => {
    render(<MemoryRouter initialEntries={['/help?chapter=guide']}><HelpCenterPage /></MemoryRouter>);
    await screen.findByRole('heading', { level: 1, name: 'Guide' });
    expect(windowScroll).toHaveBeenLastCalledWith(0, 276);
    const outline = screen.getByRole('navigation', { name: '本页目录' });
    Object.defineProperty(document.querySelector('.ms-back')!, 'clientHeight', { value: 93 });
    fireEvent.click(within(outline).getByRole('link', { name: 'Two' }));
    await waitFor(() => expect(windowScroll).toHaveBeenLastCalledWith(0, 783));
    expect(within(outline).getByRole('link', { name: 'Two' })).toHaveAttribute('aria-current', 'location');
    scrollY = 600;
    fireEvent.scroll(window);
    expect(within(outline).getByRole('link', { name: 'Subsection' })).toHaveAttribute('aria-current', 'location');
    scrollY = 450;
    fireEvent.scroll(window);
    expect(within(outline).getByRole('link', { name: 'One' })).toHaveAttribute('aria-current', 'location');
    fireEvent.click(screen.getByRole('link', { name: /下一章.*Next guide/ }));
    await screen.findByRole('heading', { level: 1, name: 'Next guide' });
    expect(windowScroll).toHaveBeenLastCalledWith(0, 183);
  });
});
