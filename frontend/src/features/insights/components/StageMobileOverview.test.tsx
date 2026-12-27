import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { describe, it, expect, vi } from 'vitest';
import { StageMobileOverview } from './StageMobileOverview';
import type { StageDurationReport, StageDurationStage } from '../types';

vi.mock('@/shared/layout/DisplayModeProvider', () => ({ useDisplayMode: () => ({isMobile: true}) }));

function row(id: number): StageDurationStage {
  return {
    key: String(id), name: 'Stage ' + id, stepId: id, stepOrder: id, sdlcId: 1, sdlcName: 'Deployment',
    agentId: 1, agentName: 'Reviewer', agentVersionNo: 1, agentVersionId: 1, currentAgentVersion: true,
    sampleCount: 1, completedCount: 1, activeCount: 0, incompleteCount: 0, reusedCount: 0, skippedCount: 0,
    missingDurationCount: 0, totalDurationMs: id * 1000, averageDurationMs: id * 1000, medianDurationMs: id * 1000,
    p90DurationMs: id * 1000, slowest: [{ workitemId: 42, title: 'Delivery report', dispatchId: id,
      createdAt: '2026-12-14T09:00:00Z', agentId: 1, agentName: 'Reviewer', agentVersionId: 1, agentVersionNo: 1,
      status: 'done', durationMs: id * 1000, currentAgentVersion: true,
      timing: { externalWaitMs: 150, otherWaitMs: 0, unknownMs: 850, processingMs: 0, unobservedTailMs: 0, afterKnownWaitMs: 850,
        instrumented: true, observationDelayMs: 0, operations: [{ kind: 'external_call', operation: 'Verify', target: 'CI', durationMs: 150, count: 1 }] },
    }],
  };
}
const report: StageDurationReport = {
  startDate: '2026-12-01', endDate: '2026-12-14', timezone: 'Asia/Shanghai', calculatedAt: '2026-12-14T10:00:00Z',
  executionCount: 2, workitemCount: 1, measuredExecutionCount: 2, missingDurationCount: 0, totalDurationMs: 3000,
  stages: [row(1), row(2)],
};
describe('mobile stage overview', () => {
  it('sorts the displayed ranks without mutating the server report and drills into the original samples', async () => {
    const { container } = render(<StageMobileOverview data={report} loading={false} failed={false} emptyText="No samples" />);
    expect(container.querySelector('.stage-mobile-rank')).toHaveTextContent('Stage 2');
    expect(report.stages[0].key).toBe('1');
    fireEvent.click(container.querySelector('.stage-mobile-sort')!);
    expect(container.querySelector('.stage-mobile-rank')).toHaveTextContent('Stage 1');
    fireEvent.click(container.querySelector('.stage-mobile-rank')!);
    fireEvent.click(await screen.findByRole('button', { name: /Delivery report/ }));
    const link = await screen.findByRole('link', {name: /Delivery report/});
    expect(link).toHaveAttribute('href','/workitems/42');
    await waitFor(() => expect(within(link.closest<HTMLElement>('[role="dialog"]')!).getByText('Verify')).toBeInTheDocument());
  });
  it('distinguishes an empty period from a failed shard batch', () => {
    const view = render(<StageMobileOverview loading={false} failed={true} emptyText="No samples" />);
    expect(screen.queryByText('No samples')).toBeNull();
    view.rerender(<StageMobileOverview loading={false} failed={false} emptyText="No samples" />);
    expect(screen.getByText('No samples')).toBeInTheDocument();
  });
});
