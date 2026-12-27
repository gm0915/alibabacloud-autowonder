import { afterEach, describe, expect, it } from 'vitest';
import { cleanup, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { i18n } from '@/shared/i18n';
import { StageDurationComparison } from './StageDurationComparison';
import type {
  StageDurationAgentVersion,
  StageDurationFlowSnapshot,
  StageDurationReport,
  StageDurationVersionSample,
} from '../types';

afterEach(cleanup);

const snapshots: StageDurationFlowSnapshot[] = [
  {
    id: 40, sdlcId: 5, contentHash: 'abcdef123', capturedAt: '2026-01-01T00:00:00Z',
    configuration: { steps: [{ id: '10', name: '开发与自查', required: true, instruction: '原始指令' }] },
  },
  {
    id: 41, sdlcId: 5, contentHash: 'fedcba321', capturedAt: '2026-01-03T00:00:00Z',
    configuration: { steps: [{ id: '10', name: '开发与自查', required: true, instruction: '新的用户指令' }] },
  },
];

function sample(
  dispatchId: number,
  agentVersionId: number,
  agentVersionNo: number,
  snapshotId: number,
  createdAt: string,
  durationMs: number,
): StageDurationVersionSample {
  return {
    dispatchId,
    workitemId: 100,
    title: '用户编写的需求',
    agentName: '用户的员工',
    agentId: 7,
    agentVersionId,
    agentVersionNo,
    currentAgentVersion: agentVersionNo === 12,
    status: 'SUCCEEDED',
    createdAt,
    durationMs,
    complete: true,
    sdlcId: 5,
    sdlcName: '用户的工作流',
    snapshotId,
    snapshotSource: 'CAPTURED',
    stages: [{ key: '5:id:10', stepId: 10, stepOrder: 1, name: '开发与自查', status: 'done', durationMs }],
  };
}

const baseline: StageDurationAgentVersion = { agentVersionId: 102, agentVersionNo: 2, currentAgentVersion: false, executionCount: 1 };
const candidate: StageDurationAgentVersion = { agentVersionId: 112, agentVersionNo: 12, currentAgentVersion: true, executionCount: 1 };

const report: StageDurationReport = {
  startDate: '2026-01-01',
  endDate: '2026-01-07',
  timezone: 'Asia/Shanghai',
  calculatedAt: '2026-01-07T08:00:00Z',
  executionCount: 2,
  workitemCount: 1,
  measuredExecutionCount: 2,
  missingDurationCount: 0,
  totalDurationMs: 260_000,
  stages: [],
  versionSamples: [
    sample(21, 102, 2, 40, '2026-01-01T00:00:00Z', 200_000),
    sample(22, 112, 12, 41, '2026-01-03T00:00:00Z', 60_000),
  ],
  flowSnapshots: snapshots,
};

async function findOpenDrawer() {
  return waitFor(() => {
    const drawer = document.querySelector<HTMLElement>('.ant-drawer-open');
    expect(drawer).not.toBeNull();
    return drawer!;
  });
}

describe('StageDurationComparison drawers', () => {
  it('closes the configuration changes drawer from its close control', async () => {
    const user = userEvent.setup();
    render(<StageDurationComparison data={report} loading={false} view="versions" candidate={candidate} baseline={baseline} />);

    await user.click(screen.getByRole('button', { name: i18n.t('insights:timeline.configurationChanges') }));
    const drawer = await findOpenDrawer();
    expect(within(drawer).getByText(i18n.t('insights:comparison.mixedConfigurations'))).toBeInTheDocument();
    const close = drawer.querySelector<HTMLElement>('.ant-drawer-close');
    expect(close).not.toBeNull();
    await user.click(close!);
    await waitFor(() => expect(screen.queryByText(i18n.t('insights:comparison.mixedConfigurations'))).toBeNull());
    await waitFor(() => expect(document.querySelector('.ant-drawer-open')).toBeNull());
  });

  it('closes the configuration change pair drawer from its close control', async () => {
    const user = userEvent.setup();
    render(<StageDurationComparison data={report} loading={false} view="daily" candidate={candidate} baseline={baseline} />);

    await user.click(await screen.findByRole('button', { name: i18n.t('insights:cohorts.viewConfigurationChanges') }));
    const drawer = await findOpenDrawer();
    expect(within(drawer).getByText('新的用户指令')).toBeInTheDocument();
    expect(within(drawer).getByText('原始指令')).toBeInTheDocument();
    const close = drawer.querySelector<HTMLElement>('.ant-drawer-close');
    expect(close).not.toBeNull();
    await user.click(close!);
    await waitFor(() => expect(screen.queryByText('新的用户指令')).toBeNull());
    await waitFor(() => expect(document.querySelector('.ant-drawer-open')).toBeNull());
  });

  it('closes the stage sample details drawer from its close control', async () => {
    const user = userEvent.setup();
    render(<StageDurationComparison data={report} loading={false} view="daily" candidate={candidate} baseline={baseline} />);

    const detailButtons = await screen.findAllByRole('button', {
      name: i18n.t('insights:stages.showSamples', { stage: '开发与自查' }),
    });
    expect(detailButtons.length).toBeGreaterThan(0);
    await user.click(detailButtons[0]);
    const drawer = await findOpenDrawer();
    expect(within(drawer).getByRole('link', { name: /#100/ })).toHaveAttribute('href', '/workitems/100');
    const close = drawer.querySelector<HTMLElement>('.ant-drawer-close');
    expect(close).not.toBeNull();
    await user.click(close!);
    await waitFor(() => expect(screen.queryByRole('link', { name: /#100/ })).toBeNull());
    await waitFor(() => expect(document.querySelector('.ant-drawer-open')).toBeNull());
  });
});
