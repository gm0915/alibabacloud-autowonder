import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { afterEach, expect, it } from 'vitest';
import { i18n } from '@/shared/i18n';
import { MobileDelivery } from './MobileDelivery';
import type { DeliveryMetrics, DeliveryReport } from './types';

const metrics: DeliveryMetrics = {
  delivered: 19, human: 3, humanTotal: 57, humanStartedDeliveries: 19,
  autonomous: 4, autonomousRequirements: 3, duration: 35.4, durationSamples: 12, durationMissing: 1,
  resolution: 87.5, resolutionEligible: 8, resolutionSolved: 7, resolutionObserving: 0,
  night: 3, holiday: 1, workhours: 12.5, offhours: 3, regularhours: 9.5,
  skill: 6, versions: 8, versionTypes: { SKILL: 5, MCP: 2, HOOK: 1 },
  credits: 820, creditsWorkitems: 18, creditsPerTask: 45.56,
};
const report: DeliveryReport = {
  days:30, start:'2026-12-01', end:'2026-12-31', summary:metrics, unclosedSessions:0, unclassifiedEvents:0,
  weeks:[
    {start:'2026-12-01', end:'2026-12-07', partial:true,metrics:{...metrics,delivered:4,resolution:null,
      credits: null, creditsWorkitems: null, creditsPerTask: null}},
    {start:'2026-12-08', end:'2026-12-14', partial:false,metrics:{...metrics,delivered:15}},
  ],
};
afterEach(cleanup);

it('v003 uses one selectable chart and the server summary, clears the selected week when changing metric', () => {
  const {container} = render(<MobileDelivery report={report}/>);
  expect(container.querySelectorAll('.dm-metrics button')).toHaveLength(11);
  expect(screen.getAllByRole('group')).toHaveLength(1);
  const value = container.querySelector('.dm-value');
  expect(value).toHaveTextContent('19');
  const first = within(screen.getByRole('group')).getAllByRole('button')[0];
  fireEvent.click(first);
  expect(value).toHaveTextContent('2026/12/01');
  expect(value?.querySelector('strong')).toHaveTextContent('4');
  fireEvent.click(screen.getByText(i18n.t('deliveryInsights:resolution')));
  expect(value).toHaveTextContent('87.5%');
  fireEvent.click(first);
  expect(value).toHaveTextContent('—');
});

it('uses the server credits average, distinguishes missing weeks from zero and preserves precision', async () => {
  const { container } = render(<MobileDelivery report={{
    ...report, summary: { ...metrics, credits: 820.04, creditsWorkitems: 19, creditsPerTask: 43.16 },
    weeks: [...report.weeks, {
      start: '2026-12-15', end: '2026-12-21', partial: false,
      metrics: { ...metrics, credits: 0.04, creditsWorkitems: 1, creditsPerTask: 0.04 },
    }],
  }} />);
  const total = screen.getByText(i18n.t('deliveryInsights:credits')).closest('button');
  expect(total).toHaveTextContent(/820\.04\s*Credits/);
  fireEvent.click(screen.getByText(i18n.t('deliveryInsights:creditsPerTask')));
  const value = container.querySelector('.dm-value');
  expect(value).toHaveTextContent(i18n.t('deliveryInsights:mobile.periodMean'));
  expect(value).toHaveTextContent(/43\.16\s*Credits/);
  const [missing, recorded] = within(screen.getByRole('group')).getAllByRole('button');
  expect(recorded).toHaveAccessibleName(/45\.56 Credits/);
  fireEvent.click(recorded);
  expect(value).toHaveTextContent(/45\.56\s*Credits/);
  fireEvent.click(missing);
  expect(value?.querySelector('strong')).toHaveTextContent('—');
  fireEvent.click(screen.getByRole('button', { name: i18n.t('deliveryInsights:mobile.details') }));
  expect(await screen.findByText(i18n.t('deliveryInsights:mobile.creditsPerTask'))).toBeVisible();
});

it('shows a zero credits total without inventing a per-task value for an empty period', () => {
  render(<MobileDelivery report={{
    ...report, weeks: [], summary: { ...metrics, credits: 0, creditsWorkitems: 0, creditsPerTask: null },
  }} />);
  expect(screen.getByText(i18n.t('deliveryInsights:credits')).closest('button')).toHaveTextContent(/0\s*Credits/);
  expect(screen.getByText(i18n.t('deliveryInsights:creditsPerTask')).closest('button')).toHaveTextContent('—');
});

it('v003 retains off-hours and version type breakdown in the details sheet', async () => {
  render(<MobileDelivery report={report}/>);
  fireEvent.click(screen.getByText(i18n.t('deliveryInsights:mobile.shortOfftime')));
  expect(document.querySelector('.dm-value strong')).toHaveTextContent('4');
  fireEvent.click(screen.getByText(i18n.t('deliveryInsights:mobile.shortVersions')));
  fireEvent.click(screen.getByRole('button',{name:i18n.t('deliveryInsights:mobile.details')}));
  expect(await screen.findByText(/SKILL · 5/)).toBeVisible();
});

it('shows only human comments for the period and the selected week', () => {
  const first = report.weeks[0];
  render(<MobileDelivery report={{ ...report, weeks: [
    { ...first, metrics: { ...first.metrics, human: 0, humanTotal: 0, humanStartedDeliveries: 4 } },
    report.weeks[1],
  ] }}/>);
  fireEvent.click(screen.getByText(i18n.t('deliveryInsights:human')));
  expect(screen.getByText(i18n.t('deliveryInsights:humanSample', { actions: 57, deliveries: 19 }))).toBeInTheDocument();
  fireEvent.click(within(screen.getByRole('group')).getAllByRole('button')[0]);
  expect(screen.getByText(i18n.t('deliveryInsights:humanSample', { actions: 0, deliveries: 4 }))).toBeInTheDocument();
  expect(screen.queryByText('其他真人参与')).not.toBeInTheDocument();
});
