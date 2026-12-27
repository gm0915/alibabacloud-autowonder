import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { Select } from './AdaptiveSelect';
import { i18n } from '@/shared/i18n';

const display = vi.hoisted(() => ({ isMobile: false }));
vi.mock('@/shared/layout/DisplayModeProvider', () => ({ useDisplayMode: () => display }));

function renderMobileSelect(onOpenChange = vi.fn()) {
  render(
    <Select
      aria-label="Role"
      defaultValue={1}
      onOpenChange={onOpenChange}
      options={[
        { label: 'Reader', value: 1 },
        { label: 'Editor', value: 2 },
      ]}
    />,
  );
  fireEvent.mouseDown(document.querySelector('.ant-select-selector')!);
  return { onOpenChange };
}

beforeEach(() => {
  display.isMobile = true;
});

afterEach(() => {
  cleanup();
  display.isMobile = false;
  vi.restoreAllMocks();
});

describe('AdaptiveSelect mobile sheet', () => {
  it('keeps the heading interaction from blurring the field and closes from the heading button', async () => {
    const { onOpenChange } = renderMobileSelect();
    await waitFor(() => expect(document.querySelector('.aw-choice-heading')).not.toBeNull());
    const heading = document.querySelector('.aw-choice-heading') as HTMLElement;
    expect(heading).toHaveTextContent('Role');

    const mouseDown = new MouseEvent('mousedown', { bubbles: true, cancelable: true });
    fireEvent(heading, mouseDown);
    expect(mouseDown.defaultPrevented).toBe(true);

    fireEvent.click(within(heading).getByRole('button', { name: i18n.t('common:overlay.close') }));
    expect(onOpenChange).toHaveBeenLastCalledWith(false);
    await waitFor(() => expect(screen.getByRole('combobox')).toHaveAttribute('aria-expanded', 'false'));
  });

  it('closes the sheet when the mask is clicked', async () => {
    const { onOpenChange } = renderMobileSelect();
    await waitFor(() => expect(document.querySelector('.aw-choice-mask')).not.toBeNull());
    fireEvent.click(document.querySelector('.aw-choice-mask')!);
    expect(onOpenChange).toHaveBeenLastCalledWith(false);
    await waitFor(() => expect(screen.getByRole('combobox')).toHaveAttribute('aria-expanded', 'false'));
  });
});
