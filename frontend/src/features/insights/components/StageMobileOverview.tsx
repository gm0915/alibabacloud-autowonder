import { useState } from 'react';
import { Drawer, Empty, Spin } from 'antd';
import { useTranslation } from 'react-i18next';
import { formatNumber } from '@/shared/i18n/format';
import { AwStrokeIcon } from '@/shared/ui/AwStrokeIcon';
import { Pagination } from '@/shared/ui/Pagination';
import type { StageDurationPlan, StageDurationReport, StageDurationStage } from '../types';
import {
  formatKnownWait,
  formatStageDateTime,
  formatStageDuration as duration,
  StageDurationDetails,
  waitCategoryColumns,
} from './StageDurationDetails';

export function StageMobileOverview({
  data,
  plan,
  loading,
  failed,
  emptyText,
}: {
  data?: StageDurationReport;
  plan?: StageDurationPlan;
  loading: boolean;
  failed: boolean;
  emptyText: string;
}) {
  const { t } = useTranslation('insights');
  const [selection, setSelection] = useState<string>();
  const [method, setMethod] = useState(false);
  const [ascending, setAscending] = useState(false);
  const [page, setPage] = useState(1);
  const size = 10;
  const stages = [...(data?.stages ?? [])].sort((a, b) =>
    ascending ? a.totalDurationMs - b.totalDurationMs : b.totalDurationMs - a.totalDurationMs,
  );
  const current = Math.min(page, Math.max(1, Math.ceil(stages.length / size)));
  const stage = stages.find((row) => row.key === selection);
  const count = (value?: number) => (value == null ? t('stages.noValue') : formatNumber(value));
  const stageName = (row: StageDurationStage) =>
    row.name || t('stages.stageFallback', { id: row.stepId ?? row.stepOrder ?? t('stages.noValue') });
  const flow = (row: StageDurationStage) => row.sdlcName || t('stages.flowFallback', { id: row.sdlcId });
  const summary = [
    [t('stages.totalDuration'), duration(data?.totalDurationMs)],
    [t('stages.executions'), count(plan?.executionCount ?? data?.executionCount)],
    [t('stages.workitems'), count(plan?.workitemCount ?? data?.workitemCount)],
  ];
  return (
    <>
      <dl className="stage-mobile-stats">
        {summary.map(([label, value]) => (
          <div key={label}>
            <dt>{label}</dt>
            <dd>{value}</dd>
          </div>
        ))}
      </dl>
      <div className="stage-mobile-heading">
        <h3>{t('stages.breakdown')}</h3>
        <button type="button" aria-label={t('timeline.method')} onClick={() => setMethod(true)}>
          <AwStrokeIcon name="info" size={16} />
        </button>
        <button
          className="stage-mobile-sort"
          type="button"
          aria-pressed={ascending}
          onClick={() => {
            setAscending(!ascending);
            setPage(1);
          }}
        >
          {t('stages.totalDuration')}
          <AwStrokeIcon name={ascending ? 'up' : 'down'} />
        </button>
      </div>
      <Spin spinning={loading}>
        {!loading && !failed && !stages.length && <Empty description={emptyText} />}
        <div className="stage-mobile-list">
          {stages.slice((current - 1) * size, current * size).map((row) => {
            const share = data?.totalDurationMs ? row.totalDurationMs / data.totalDurationMs : 0;
            return (
              <button
                type="button"
                className="stage-mobile-rank"
                key={row.key}
                onClick={() => setSelection(row.key)}
              >
                <span>
                  <strong>{stageName(row)}</strong>
                  <b>{duration(row.totalDurationMs)}</b>
                </span>
                <small>
                  <span>{flow(row)}</span>
                  <span>{formatNumber(share, { style: 'percent', maximumFractionDigits: 1 })}</span>
                </small>
                <progress value={share} max={1} aria-label={t('stages.share', { stage: stageName(row) })} />
              </button>
            );
          })}
        </div>
        <Pagination
          hideOnSinglePage
          total={stages.length}
          current={current}
          pageSize={size}
          showSizeChanger={false}
          onChange={setPage}
        />
      </Spin>
      {data && <small>{t('stages.calculatedAt', { time: formatStageDateTime(data.calculatedAt) })}</small>}
      <Drawer
        rootClassName="stage-mobile-sheet"
        placement="bottom"
        height="auto"
        title={t('timeline.method')}
        open={method}
        onClose={() => setMethod(false)}
      >
        <p>{t('stages.scope')}</p>
        {data && (
          <>
            <strong>
              <span style={{ marginInlineEnd: 4 }}>{t('stages.coverage')}</span>
              {t('cohorts.validCount', {
                valid: data.measuredExecutionCount,
                all: data.stageExecutionCount ?? data.executionCount,
              })}
            </strong>
            <p>
              {t('stages.coverageDetail', {
                missing: data.missingDurationCount,
                noStage: data.noStageExecutionCount ?? 0,
                notApplicable: data.notApplicableExecutionCount ?? 0,
              })}
            </p>
          </>
        )}
        <p>{t('stages.method')}</p>
      </Drawer>
      <Drawer
        rootClassName="stage-mobile-sheet"
        placement="bottom"
        height="auto"
        destroyOnHidden
        title={stage && stageName(stage)}
        open={!!stage}
        onClose={() => setSelection(undefined)}
      >
        {stage && (
          <>
            <p>{flow(stage)}</p>
            <dl className="stage-mobile-facts">
              <dt>{t('stages.totalDuration')}</dt>
              <dd>{duration(stage.totalDurationMs)}</dd>
              <dt>{t('stages.average')}</dt>
              <dd>{duration(stage.averageDurationMs)}</dd>
              <dt>{t('stages.median')}</dt>
              <dd>{duration(stage.medianDurationMs)}</dd>
              <dt>{t('stages.p90')}</dt>
              <dd>{duration(stage.p90DurationMs)}</dd>
              <dt>{t('stages.samples')}</dt>
              <dd>{count(stage.sampleCount)}</dd>
              <dt>{t('stages.knownWait')}</dt>
              <dd>{formatKnownWait(stage)}</dd>
              {waitCategoryColumns<StageDurationStage>((row) => row).map((column) => (
                <div key={column.title}>
                  <dt>{column.title}</dt>
                  <dd>{column.render(null, stage)}</dd>
                </div>
              ))}
            </dl>
            {stage.instrumentedSampleCount != null && stage.instrumentedSampleCount < stage.sampleCount && (
              <p>
                {t('stages.knownWaitCoverage', {
                  measured: count(stage.instrumentedSampleCount),
                  total: count(stage.sampleCount),
                })}
              </p>
            )}
            <p>
              {t('stages.progressDetail', {
                completed: stage.completedCount,
                active: stage.activeCount,
                incomplete: stage.incompleteCount,
              })}
            </p>
            <p>
              {t('stages.reuseDetail', {
                reused: stage.reusedCount,
                skipped: stage.skippedCount,
                missing: stage.missingDurationCount,
              })}
            </p>
            {stage.slowest.length > 0 && (
              <>
                <h3>{t('cohorts.sampleDetails')}</h3>
                <StageDurationDetails samples={stage.slowest} />
              </>
            )}
          </>
        )}
      </Drawer>
    </>
  );
}
