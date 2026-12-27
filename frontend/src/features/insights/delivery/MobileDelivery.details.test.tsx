import { afterEach, expect, it } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { i18n } from '@/shared/i18n';
import { MobileDelivery } from './MobileDelivery';
import type { DeliveryMetrics, DeliveryReport } from './types';

const metrics: DeliveryMetrics = {
  delivered: 19, human: 3, humanTotal: 57, humanStartedDeliveries: 19,
  autonomous: 4, autonomousRequirements: 3, duration: 35.4, durationSamples: 12, durationMissing: 1,
  resolution: 87.5, resolutionEligible: 8, resolutionSolved: 7, resolutionObserving: 0,
  night: 3, holiday: 1, workhours: 12.5, offhours: 3, regularhours: 9.5,
  skill: 6, versions: 8, versionTypes: { SKILL: 5, MCP: 2, HOOK: 1 },
  credits: null, creditsWorkitems: null, creditsPerTask: null,
};

const report: DeliveryReport = {
  days: 30, start: '2026-12-01', end: '2026-12-31', summary: metrics, unclosedSessions: 0, unclassifiedEvents: 0,
  weeks: [
    { start: '2026-12-01', end: '2026-12-07', partial: true, metrics: { ...metrics, delivered: 4, resolution: null } },
    { start: '2026-12-08', end: '2026-12-14', partial: false, metrics: { ...metrics, delivered: 15 } },
  ],
};

afterEach(cleanup);

it('opens the details drawer and closes it through its close control', async () => {
  render(<MobileDelivery report={report} />);
  fireEvent.click(screen.getByRole('button', { name: i18n.t('deliveryInsights:mobile.details') }));

  const drawer = await waitFor(() => {
    const element = document.querySelector<HTMLElement>('.ant-drawer-open');
    expect(element).not.toBeNull();
    return element!;
  });
  expect(within(drawer).getByRole('heading', { name: i18n.t('deliveryInsights:delivered') })).toBeInTheDocument();
  const close = drawer.querySelector<HTMLElement>('.ant-drawer-close');
  expect(close).not.toBeNull();
  fireEvent.click(close!);
  await waitFor(() => expect(document.querySelector('.ant-drawer-open')).toBeNull());
});

it('shows the same autonomy rules as desktop alongside the unique requirement count', async () => {
  render(<MobileDelivery report={report} />);
  fireEvent.click(screen.getByText(i18n.t('deliveryInsights:autonomous')));
  fireEvent.click(screen.getByRole('button', { name: i18n.t('deliveryInsights:mobile.details') }));
  expect(await screen.findByText(i18n.t('deliveryInsights:autonomousCaliber'))).toBeInTheDocument();
  expect(screen.getByText(i18n.t('deliveryInsights:autonomousUnique', { value: '3' }))).toBeInTheDocument();
});
