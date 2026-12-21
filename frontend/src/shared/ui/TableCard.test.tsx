import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { TableCard, TableFooter } from './TableCard';

const display = vi.hoisted(() => ({ isMobile: false }));
vi.mock('@/shared/layout/DisplayModeProvider', () => ({ useDisplayMode: () => display }));

beforeEach(() => {
  display.isMobile = true;
});

afterEach(() => {
  cleanup();
  display.isMobile = false;
  vi.restoreAllMocks();
});

describe('TableCard', () => {
  it('renders the bordered card body with its footer slot or a flush body', () => {
    const { container, rerender } = render(<TableCard footer={<div>Footer slot</div>}><div>Body</div></TableCard>);
    expect(container.querySelector('.aw-card.aw-table-card')).not.toBeNull();
    expect(container.querySelector('.aw-card-body-flush')).toHaveTextContent('Body');
    expect(screen.getByText('Footer slot')).toBeInTheDocument();

    rerender(<TableCard flush><div>Flush body</div></TableCard>);
    expect(container.querySelector('.aw-table-card--flush')).not.toBeNull();
    expect(screen.queryByText('Footer slot')).toBeNull();
    expect(screen.getByText('Flush body')).toBeInTheDocument();
  });
});

describe('TableFooter', () => {
  it('forwards a mobile page-size change from the footer drawer to onPageSizeChange', () => {
    const onPageChange = vi.fn();
    const onPageSizeChange = vi.fn();
    render(
      <TableFooter
        total={100}
        page={2}
        pageSize={10}
        onPageChange={onPageChange}
        onPageSizeChange={onPageSizeChange}
        totalText="Total 100"
      />,
    );
    expect(screen.getByText('Total 100')).toBeInTheDocument();
    fireEvent.click(document.querySelector('.aw-size-picker')!);
    fireEvent.click(document.querySelector('.aw-size-drawer button[value="20"]')!);
    expect(onPageSizeChange).toHaveBeenCalledWith(20);
    expect(onPageChange).toHaveBeenCalledWith(1, 20);
  });
});
