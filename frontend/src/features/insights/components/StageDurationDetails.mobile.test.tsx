import { afterEach, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { i18n } from '@/shared/i18n';
import { StageDurationDetails } from './StageDurationDetails';
import type { StageDurationSample } from '../types';

vi.mock('@/shared/layout/DisplayModeProvider', () => ({ useDisplayMode: () => ({ isMobile: true }) }));

const sample: StageDurationSample = {
  dispatchId: 42,
  workitemId: 100,
  title: '用户编写的需求',
  agentName: '用户的员工',
  agentId: 7,
  agentVersionId: 102,
  agentVersionNo: 2,
  currentAgentVersion: true,
  createdAt: '2026-01-01T00:00:00Z',
  status: 'done',
  durationMs: 120_000,
};

afterEach(cleanup);

it('opens the mobile sample drawer and closes it through its close control', async () => {
  const { container } = render(<StageDurationDetails samples={[sample]} />);
  expect(container.querySelector('.stage-mobile-sample')).not.toBeNull();

  fireEvent.click(container.querySelector('.stage-mobile-sample')!);
  const drawer = await waitFor(() => {
    const element = document.querySelector<HTMLElement>('.ant-drawer-open');
    expect(element).not.toBeNull();
    return element!;
  });
  expect(within(drawer).getByText(i18n.t('insights:comparison.details'))).toBeInTheDocument();
  expect(within(drawer).getByRole('link', { name: /#100/ })).toHaveAttribute('href', '/workitems/100');

  const close = drawer.querySelector<HTMLElement>('.ant-drawer-close');
  expect(close).not.toBeNull();
  fireEvent.click(close!);
  await waitFor(() => expect(document.querySelector('.ant-drawer-open')).toBeNull());
  expect(screen.queryByRole('link', { name: /#100/ })).toBeNull();
});
