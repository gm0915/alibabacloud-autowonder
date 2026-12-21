import { afterEach, expect, it } from 'vitest';
import { cleanup, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { StageVersionOverview } from './StageVersionOverview';
import type {
  StageDurationAgentVersion,
  StageDurationFlowSnapshot,
  StageDurationVersionSample,
} from '../types';

afterEach(cleanup);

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

const snapshots = new Map<string, StageDurationFlowSnapshot>([
  ['40', {
    id: 40, sdlcId: 5, contentHash: 'abcdef123', capturedAt: '2026-01-01T00:00:00Z',
    configuration: { steps: [{ id: '10', name: '开发与自查', required: true, instruction: '原始指令' }] },
  }],
  ['41', {
    id: 41, sdlcId: 5, contentHash: 'fedcba321', capturedAt: '2026-01-03T00:00:00Z',
    configuration: { steps: [{ id: '10', name: '开发与自查', required: true, instruction: '新的用户指令' }] },
  }],
]);

const baseline: StageDurationAgentVersion = { agentVersionId: 102, agentVersionNo: 2, currentAgentVersion: false, executionCount: 1 };
const candidate: StageDurationAgentVersion = { agentVersionId: 112, agentVersionNo: 12, currentAgentVersion: true, executionCount: 1 };

const samples = [
  sample(21, 102, 2, 40, '2026-01-01T00:00:00Z', 200_000),
  sample(22, 112, 12, 41, '2026-01-03T00:00:00Z', 60_000),
];

it('opens the details drawer and closes it through its close control', async () => {
  const user = userEvent.setup();
  render(
    <StageVersionOverview
      basis="total"
      samples={samples}
      snapshots={snapshots}
      candidate={candidate}
      baseline={baseline}
      duration={(value) => (value == null ? '—' : `${value}ms`)}
    />,
  );

  const detailButtons = await screen.findAllByRole('button', { name: /查看开发与自查/ });
  expect(detailButtons.length).toBeGreaterThan(0);
  await user.click(detailButtons[0]);

  const drawer = await waitFor(() => {
    const element = document.querySelector<HTMLElement>('.ant-drawer-open');
    expect(element).not.toBeNull();
    return element!;
  });
  expect(within(drawer).getByRole('link', { name: /#100/ })).toHaveAttribute('href', '/workitems/100');
  const close = drawer.querySelector<HTMLElement>('.ant-drawer-close');
  expect(close).not.toBeNull();
  await user.click(close!);
  await waitFor(() => expect(document.querySelector('.ant-drawer-open')).toBeNull());
  expect(screen.queryByRole('link', { name: /#100/ })).toBeNull();
});
