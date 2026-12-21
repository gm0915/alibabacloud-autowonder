import dayjs from 'dayjs';
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { i18n } from '@/shared/i18n';
import { MobileRange, MobileStats } from './MobileInsightControls';

afterEach(cleanup);

it('anchors inclusive quick ranges to the supplied data cutoff and keeps a custom range unselected', () => {
  const end = dayjs().subtract(2, 'day');
  const onChange = vi.fn();
  render(<MobileRange title="Period" end={end} value={[end.subtract(10, 'day'), end]} onChange={onChange} />);
  for (const count of [7, 30, 90]) {
    const item = screen.getByRole('button', { name: i18n.t('insights:mobile.days', { count }) });
    expect(item).toHaveAttribute('aria-pressed', 'false');
    fireEvent.click(item);
    expect(onChange).toHaveBeenLastCalledWith([end.subtract(count - 1, 'day'), end]);
  }
});

it('allows historical stage spans up to 366 days, rejects reversed dates and only applies on confirmation', () => {
  const end = dayjs('2020-12-31');
  const onChange = vi.fn();
  const { container } = render(
    <MobileRange
      title="Period"
      end={end}
      earliest={null}
      maxDays={366}
      value={[end.subtract(29, 'day'), end]}
      onChange={onChange}
    />,
  );
  fireEvent.click(container.querySelector('.mi-dates')!);
  const start = screen.getByLabelText(i18n.t('insights:mobile.start'));
  const apply = screen.getByRole('button', { name: i18n.t('insights:mobile.apply') });
  for (const value of ['2019-12-31', '2021-01-01', '']) {
    fireEvent.change(start, { target: { value } });
    expect(apply).toBeDisabled();
  }
  fireEvent.change(start, { target: { value: '2020-01-01' } });
  expect(onChange).not.toHaveBeenCalled();
  fireEvent.click(apply);
  expect(onChange).toHaveBeenCalledWith([dayjs('2020-01-01'), end]);
});

it('preserves zero as a reported value distinct from unavailable data', () => {
  render(
    <MobileStats
      items={[
        ['Known', 0],
        ['Unknown', '—'],
      ]}
    />,
  );
  expect(screen.getAllByRole('definition').map((el) => el.textContent)).toEqual(['0', '—']);
});
