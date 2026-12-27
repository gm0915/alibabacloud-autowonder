import dayjs from 'dayjs';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { i18n } from '@/shared/i18n';
import { MobileNote, MobileRange } from './MobileInsightControls';

afterEach(cleanup);

function openDrawer() {
  const drawer = document.querySelector<HTMLElement>('.ant-drawer-open');
  expect(drawer).not.toBeNull();
  return drawer!;
}

it('closes the custom range drawer through its close control', async () => {
  const end = dayjs();
  const onChange = vi.fn();
  const { container } = render(
    <MobileRange title="Period" end={end} value={[end.subtract(6, 'day'), end]} onChange={onChange} />,
  );
  fireEvent.click(container.querySelector('.mi-dates')!);
  expect(screen.getByLabelText(i18n.t('insights:mobile.start'))).toBeInTheDocument();
  const close = openDrawer().querySelector<HTMLElement>('.ant-drawer-close');
  expect(close).not.toBeNull();
  fireEvent.click(close!);
  await waitFor(() => expect(screen.queryByLabelText(i18n.t('insights:mobile.start'))).toBeNull());
  await waitFor(() => expect(document.querySelector('.ant-drawer-open')).toBeNull());
  expect(onChange).not.toHaveBeenCalled();
});

it('renders a MobileNote drawer, opens it and closes it through its close control', async () => {
  render(
    <MobileNote title="Note title">
      <p>Note body</p>
    </MobileNote>,
  );
  expect(document.querySelector('.ant-drawer-open')).toBeNull();
  expect(screen.queryByText('Note body')).toBeNull();

  fireEvent.click(screen.getByRole('button', { name: 'Note title' }));
  expect(await screen.findByText('Note body')).toBeInTheDocument();
  const close = openDrawer().querySelector<HTMLElement>('.ant-drawer-close');
  expect(close).not.toBeNull();
  fireEvent.click(close!);
  await waitFor(() => expect(document.querySelector('.ant-drawer-open')).toBeNull());
});
