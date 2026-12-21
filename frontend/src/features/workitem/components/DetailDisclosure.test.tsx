import { useEffect, useState } from 'react';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { DetailDisclosure } from './DetailDisclosure';

describe('DetailDisclosure', () => {
  it('reveals and locates an explicit intent without remounting the current draft', async () => {
    const view = render(<DetailDisclosure mobile title="Task information" revealRequest={0}><input aria-label="Draft" defaultValue="Keep this draft" /></DetailDisclosure>);
    const section = screen.getByText('Task information').closest('details')!;
    const input = screen.getByRole('textbox');
    const scroll = vi.fn();
    section.scrollIntoView = scroll;
    fireEvent.click(screen.getByText('Task information'));
    expect(section.open).toBe(false);
    view.rerender(<DetailDisclosure mobile title="Task information" revealRequest={1}><input aria-label="Draft" defaultValue="Keep this draft" /></DetailDisclosure>);
    await waitFor(() => expect(section.open).toBe(true));
    await waitFor(() => expect(scroll).toHaveBeenCalled());
    expect(screen.getByRole('textbox')).toBe(input);
    expect(input).toHaveValue('Keep this draft');
    fireEvent.click(screen.getByText('Task information'));
    view.rerender(<DetailDisclosure mobile title="Task information" revealRequest={1}><input aria-label="Draft" defaultValue="Keep this draft" /></DetailDisclosure>);
    expect(section.open).toBe(false);
  });
  it('keeps a draft mounted while folding and switching back to desktop', () => {
    const mounted = vi.fn();
    const unmounted = vi.fn();
    function Draft() {
      const [value, setValue] = useState('');
      useEffect(() => { mounted(); return unmounted; }, []);
      return <input aria-label="Draft" value={value} onChange={event => setValue(event.target.value)} />;
    }
    const view = render(<DetailDisclosure mobile title="Task information"><Draft /></DetailDisclosure>);
    const input = screen.getByRole('textbox', { name: 'Draft' });
    fireEvent.change(input, { target: { value: 'Keep this draft' } });
    const section = screen.getByText('Task information').closest('details')!;
    expect(section.open).toBe(true);
    fireEvent.click(screen.getByText('Task information'));
    expect(section.open).toBe(false);
    expect(input).toHaveValue('Keep this draft');
    expect(unmounted).not.toHaveBeenCalled();
    view.rerender(<DetailDisclosure mobile={false} title="Task information"><Draft /></DetailDisclosure>);
    expect(section.open).toBe(true);
    expect(screen.getByRole('textbox', { name: 'Draft' })).toBe(input);
    expect(mounted).toHaveBeenCalledTimes(1);
    expect(unmounted).not.toHaveBeenCalled();
    view.rerender(<DetailDisclosure mobile title="Task information"><Draft /></DetailDisclosure>);
    expect(section.open).toBe(false);
    fireEvent.click(screen.getByText('Task information'));
    expect(section.open).toBe(true);
    expect(input).toHaveValue('Keep this draft');
  });
});
