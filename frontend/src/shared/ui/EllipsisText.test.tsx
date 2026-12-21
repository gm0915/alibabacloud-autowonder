import { describe, it, expect, afterEach, vi } from 'vitest';
import { act, render, screen, fireEvent, cleanup } from '@testing-library/react';
import { EllipsisText } from './EllipsisText';

function mockMeasurements(overflowing: boolean) {
  Object.defineProperty(HTMLElement.prototype, 'scrollWidth', { configurable: true, get: () => (overflowing ? 200 : 100) });
  Object.defineProperty(HTMLElement.prototype, 'clientWidth', { configurable: true, get: () => 100 });
}

afterEach(() => {
  delete (HTMLElement.prototype as unknown as Record<string, unknown>).scrollWidth;
  delete (HTMLElement.prototype as unknown as Record<string, unknown>).clientWidth;
  cleanup();
});

describe('EllipsisText', () => {
  it('shows the tooltip on hover only when content overflows', async () => {
    mockMeasurements(true);
    render(<EllipsisText tooltip="完整标题">被截断的标题</EllipsisText>);
    fireEvent.mouseEnter(screen.getByText('被截断的标题'));
    expect(await screen.findByRole('tooltip')).toHaveTextContent('完整标题');
  });

  it('shows the tooltip on keyboard focus when content overflows', async () => {
    mockMeasurements(true);
    render(<EllipsisText tooltip="完整标题">被截断的标题</EllipsisText>);
    const text = screen.getByText('被截断的标题');
    expect(text).toHaveAttribute('tabindex', '0');
    fireEvent.focus(text);
    expect(await screen.findByRole('tooltip')).toHaveTextContent('完整标题');
  });

  it('shows no tooltip when content fits', () => {
    mockMeasurements(false);
    render(<EllipsisText tooltip="完整标题">短标题</EllipsisText>);
    fireEvent.mouseEnter(screen.getByText('短标题'));
    expect(screen.queryByRole('tooltip')).toBeNull();
  });

  it('re-measures when the observed element resizes', () => {
    let notify: (() => void) | undefined;
    const observe = vi.fn();
    const disconnect = vi.fn();
    vi.stubGlobal('ResizeObserver', class {
      constructor(callback: ResizeObserverCallback) { notify = () => callback([], this as unknown as ResizeObserver); }
      observe = observe;
      disconnect = disconnect;
    });
    mockMeasurements(false);
    try {
      render(<EllipsisText tooltip="完整标题">被截断的标题</EllipsisText>);
      const text = screen.getByText('被截断的标题');
      expect(text).not.toHaveAttribute('tabindex');
      expect(observe).toHaveBeenCalledTimes(1);
      const observed = observe.mock.calls[0][0] as HTMLElement;
      expect(observed).toBeInstanceOf(HTMLElement);
      expect(observed.textContent).toBe('被截断的标题');

      mockMeasurements(true);
      act(() => { notify?.(); });
      expect(screen.getByText('被截断的标题')).toHaveAttribute('tabindex', '0');

      cleanup();
      expect(disconnect).toHaveBeenCalled();
    } finally {
      vi.unstubAllGlobals();
    }
  });
});