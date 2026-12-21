import { afterEach, describe, expect, it, vi } from 'vitest';
import { cleanup, render } from '@testing-library/react';
import { DetailHeaderOverride, MobileDetailContext, type DetailSlots } from './MobileDetail';

afterEach(cleanup);

function slots(setHeader: DetailSlots['setHeader']): DetailSlots {
  return { top: null, dock: null, setHeader, setFallback: vi.fn(), back: vi.fn(), dirty: new Set<symbol>() };
}

describe('DetailHeaderOverride', () => {
  it('publishes an onBack callback that invokes the latest onBack prop', () => {
    const setHeader = vi.fn();
    const first = vi.fn();
    const latest = vi.fn();
    const view = render(
      <MobileDetailContext.Provider value={slots(setHeader)}>
        <DetailHeaderOverride title="数字人" backLabel="返回数字人" onBack={first} />
      </MobileDetailContext.Provider>,
    );
    expect(setHeader).toHaveBeenCalledWith(expect.objectContaining({ title: '数字人', backLabel: '返回数字人' }));
    const header = setHeader.mock.calls[0][0] as { title: string; backLabel: string; onBack: () => void };

    header.onBack();
    expect(first).toHaveBeenCalledTimes(1);

    view.rerender(
      <MobileDetailContext.Provider value={slots(setHeader)}>
        <DetailHeaderOverride title="数字人" backLabel="返回数字人" onBack={latest} />
      </MobileDetailContext.Provider>,
    );
    header.onBack();
    expect(latest).toHaveBeenCalledTimes(1);
    expect(first).toHaveBeenCalledTimes(1);

    view.unmount();
    expect(setHeader).toHaveBeenLastCalledWith(null);
  });
});
