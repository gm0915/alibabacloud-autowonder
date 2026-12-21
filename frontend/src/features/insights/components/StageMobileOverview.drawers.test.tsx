import { afterEach, describe, expect, it, vi } from 'vitest';
import { cleanup, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { i18n } from '@/shared/i18n';
import { StageMobileOverview } from './StageMobileOverview';
import type { StageDurationReport, StageDurationStage } from '../types';

vi.mock('@/shared/layout/DisplayModeProvider', () => ({ useDisplayMode: () => ({ isMobile: true }) }));

function row(id: number): StageDurationStage {
  return {
    key: String(id),
    name: `Stage ${id}`,
    stepId: id,
    stepOrder: id,
    sdlcId: 1,
    sdlcName: 'Deployment',
    agentId: 1,
    agentName: 'Reviewer',
    agentVersionNo: 1,
    agentVersionId: 1,
    currentAgentVersion: true,
    sampleCount: 1,
    completedCount: 1,
    activeCount: 0,
    incompleteCount: 0,
    reusedCount: 0,
    skippedCount: 0,
    missingDurationCount: 0,
    totalDurationMs: id * 1000,
    averageDurationMs: id * 1000,
    medianDurationMs: id * 1000,
    p90DurationMs: id * 1000,
    slowest: [{
      workitemId: 42,
      title: 'Delivery report',
      dispatchId: id,
      createdAt: '2026-12-14T09:00:00Z',
      agentId: 1,
      agentName: 'Reviewer',
      agentVersionId: 1,
      agentVersionNo: 1,
      status: 'done',
      durationMs: id * 1000,
      currentAgentVersion: true,
      timing: {
        externalWaitMs: 150,
        otherWaitMs: 0,
        unknownMs: 850,
        processingMs: 0,
        unobservedTailMs: 0,
        afterKnownWaitMs: 850,
        instrumented: true,
        observationDelayMs: 0,
        operations: [{ kind: 'external_call', operation: 'Verify', target: 'CI', durationMs: 150, count: 1 }],
      },
    }],
  };
}

const report: StageDurationReport = {
  startDate: '2026-12-01',
  endDate: '2026-12-14',
  timezone: 'Asia/Shanghai',
  calculatedAt: '2026-12-14T10:00:00Z',
  executionCount: 2,
  workitemCount: 1,
  measuredExecutionCount: 2,
  missingDurationCount: 0,
  totalDurationMs: 3000,
  stages: [row(1), row(2)],
};

async function findOpenDrawer() {
  return waitFor(() => {
    const drawer = document.querySelector<HTMLElement>('.ant-drawer-open');
    expect(drawer).not.toBeNull();
    return drawer!;
  });
}

afterEach(cleanup);

describe('StageMobileOverview drawers', () => {
  it('opens and closes the method drawer from the method button', async () => {
    const user = userEvent.setup();
    render(<StageMobileOverview data={report} loading={false} failed={false} emptyText="No samples" />);

    await user.click(screen.getByRole('button', { name: i18n.t('insights:timeline.method') }));
    const drawer = await findOpenDrawer();
    expect(within(drawer).getByText(i18n.t('insights:stages.scope'))).toBeInTheDocument();
    const close = drawer.querySelector<HTMLElement>('.ant-drawer-close');
    expect(close).not.toBeNull();
    await user.click(close!);
    await waitFor(() => expect(document.querySelector('.ant-drawer-open')).toBeNull());
  });

  it('opens a stage detail drawer and closes it through its close control', async () => {
    const user = userEvent.setup();
    const { container } = render(<StageMobileOverview data={report} loading={false} failed={false} emptyText="No samples" />);

    await user.click(container.querySelector('.stage-mobile-rank')!);
    const drawer = await findOpenDrawer();
    expect(drawer).toHaveTextContent('Stage 2');
    expect(drawer.querySelector('.stage-mobile-facts')).not.toBeNull();
    const close = drawer.querySelector<HTMLElement>('.ant-drawer-close');
    expect(close).not.toBeNull();
    await user.click(close!);
    await waitFor(() => expect(document.querySelector('.ant-drawer-open')).toBeNull());
    expect(document.querySelector('.stage-mobile-facts')).toBeNull();
  });
});
