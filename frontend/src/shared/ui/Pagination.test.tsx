import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { Pagination } from './Pagination';

const display = vi.hoisted(() => ({ isMobile: false }));
vi.mock('@/shared/layout/DisplayModeProvider', () => ({ useDisplayMode: () => display }));

class TestPointerEvent extends MouseEvent {
  readonly pointerId: number;
  readonly isPrimary: boolean;
  constructor(type: string, init: PointerEventInit) {
    super(type, init);
    this.pointerId = init.pointerId ?? 0;
    this.isPrimary = init.isPrimary ?? false;
  }
}

function pointerEvent(type: string, pointerId: number, clientX: number, init: { isPrimary?: boolean; button?: number } = {}) {
  return new TestPointerEvent(type, {
    bubbles: true, cancelable: true, pointerId, clientX, clientY: 0,
    button: init.button ?? 0, isPrimary: init.isPrimary ?? true,
  });
}

function renderMobile() {
  const onChange = vi.fn();
  const view = render(<Pagination total={100} pageSize={10} current={3} onChange={onChange} />);
  const scrubber = view.container.querySelector('.aw-scrubber') as HTMLButtonElement;
  scrubber.getBoundingClientRect = () => ({
    left: 0, top: 0, right: 100, bottom: 32, width: 100, height: 32, x: 0, y: 0, toJSON: () => ({}),
  }) as DOMRect;
  return { ...view, onChange, scrubber };
}

beforeEach(() => {
  display.isMobile = true;
  Element.prototype.setPointerCapture = vi.fn();
  Element.prototype.releasePointerCapture = vi.fn();
});

afterEach(() => {
  cleanup();
  display.isMobile = false;
  vi.restoreAllMocks();
});

describe('Pagination', () => {
  it('renders the antd pager with summary on desktop', () => {
    display.isMobile = false;
    render(<Pagination total={100} pageSize={10} current={1} summary={<span>Total 100</span>} onChange={vi.fn()} />);
    expect(screen.getByText('Total 100')).toBeInTheDocument();
    expect(document.querySelector('.ant-pagination')).not.toBeNull();
    expect(document.querySelector('.aw-scrubber')).toBeNull();
  });

  it('opens the jump dialog from the scrubber, selects the input on open and submits on OK', async () => {
    const select = vi.spyOn(HTMLInputElement.prototype, 'select').mockImplementation(() => {});
    const { onChange, scrubber } = renderMobile();
    fireEvent.click(scrubber);
    const dialog = await screen.findByRole('dialog');
    const input = within(dialog).getByRole('textbox') as HTMLInputElement;
    expect(input).toHaveValue('3');
    await waitFor(() => expect(select).toHaveBeenCalled());
    fireEvent.change(input, { target: { value: '7' } });
    expect(input).toHaveValue('7');
    fireEvent.click(within(dialog).getByRole('button', { name: /^跳\s*转$/ }));
    expect(onChange).toHaveBeenCalledWith(7, 10);
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  });

  it('submits a valid jump on Enter and closes the dialog without change on cancel', async () => {
    const { onChange, scrubber } = renderMobile();
    fireEvent.click(scrubber);
    const dialog = await screen.findByRole('dialog');
    const input = within(dialog).getByRole('textbox');
    fireEvent.change(input, { target: { value: '5' } });
    fireEvent.keyDown(input, { key: 'Enter', code: 'Enter', keyCode: 13 });
    expect(onChange).toHaveBeenCalledWith(5, 10);
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());

    fireEvent.click(scrubber);
    const reopened = await screen.findByRole('dialog');
    fireEvent.click(within(reopened).getByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    expect(onChange).toHaveBeenCalledTimes(1);
  });

  it('drags the scrubber to preview a page and commits it on pointer up', () => {
    const { onChange, scrubber } = renderMobile();
    fireEvent(scrubber, pointerEvent('pointerdown', 1, 100, { isPrimary: false }));
    fireEvent(scrubber, pointerEvent('pointerup', 1, 100));
    expect(Element.prototype.setPointerCapture).not.toHaveBeenCalled();

    fireEvent(scrubber, pointerEvent('pointerdown', 1, 100));
    expect(Element.prototype.setPointerCapture).toHaveBeenCalledWith(1);
    fireEvent(scrubber, pointerEvent('pointermove', 1, 102));
    expect(scrubber).toHaveTextContent('3 / 10');
    fireEvent(scrubber, pointerEvent('pointermove', 1, 70));
    expect(scrubber).toHaveTextContent('7 / 10');
    fireEvent(scrubber, pointerEvent('pointerup', 1, 70));
    expect(onChange).toHaveBeenCalledWith(7, 10);
    expect(scrubber).toHaveTextContent('3 / 10');
  });

  it('cancels an active drag when the pointer is cancelled', () => {
    const { onChange, scrubber } = renderMobile();
    fireEvent(scrubber, pointerEvent('pointerdown', 2, 50));
    fireEvent(scrubber, pointerEvent('pointermove', 2, 10));
    expect(scrubber).toHaveTextContent('2 / 10');
    fireEvent(scrubber, pointerEvent('pointercancel', 2, 10));
    expect(scrubber).toHaveTextContent('3 / 10');
    fireEvent(scrubber, pointerEvent('pointerup', 2, 10));
    expect(onChange).not.toHaveBeenCalled();
  });

  it('closes the page-size drawer from its close button and moves to the previous page', async () => {
    const { onChange } = renderMobile();
    const picker = document.querySelector('.aw-size-picker') as HTMLButtonElement;
    expect(picker).toHaveAttribute('aria-expanded', 'false');
    fireEvent.click(picker);
    expect(picker).toHaveAttribute('aria-expanded', 'true');
    await waitFor(() => expect(document.querySelector('.aw-size-drawer .ant-drawer-close')).not.toBeNull());
    fireEvent.click(document.querySelector('.aw-size-drawer .ant-drawer-close')!);
    await waitFor(() => expect(picker).toHaveAttribute('aria-expanded', 'false'));

    const prev = document.querySelector('.aw-prev') as HTMLButtonElement;
    expect(prev).toBeEnabled();
    fireEvent.click(prev);
    expect(onChange).toHaveBeenCalledWith(2, 10);
  });
});
