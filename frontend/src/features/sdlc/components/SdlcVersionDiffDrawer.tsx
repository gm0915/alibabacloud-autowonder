import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Alert, Button, Drawer, Empty, Select, Spin } from 'antd';
import { useQuery } from '@tanstack/react-query';
import { StatusTag } from '@/shared/ui/StatusTag';
import type { StatusColorKey } from '@/shared/ui/StatusTag';
import { diffSdlcVersions, listAllSdlcVersions } from '../api';
import type { SdlcDiffFieldChange, SdlcStepDiffStatus } from '../api';

const STEP_STATUS_COLOR: Record<SdlcStepDiffStatus, StatusColorKey> = {
  ADDED: 'green',
  REMOVED: 'red',
  CHANGED: 'amber',
  UNCHANGED: 'outline',
};

const STEP_STATUS_KEY: Record<SdlcStepDiffStatus,
  'version.stepStatus.ADDED' | 'version.stepStatus.REMOVED'
  | 'version.stepStatus.CHANGED' | 'version.stepStatus.UNCHANGED'> = {
  ADDED: 'version.stepStatus.ADDED',
  REMOVED: 'version.stepStatus.REMOVED',
  CHANGED: 'version.stepStatus.CHANGED',
  UNCHANGED: 'version.stepStatus.UNCHANGED',
};

type DiffFieldKey =
  | 'version.diffField.name' | 'version.diffField.description' | 'version.diffField.workType'
  | 'version.diffField.stageTimingEnabled' | 'version.diffField.status' | 'version.diffField.kind'
  | 'version.diffField.instructionMd' | 'version.diffField.checklistJson'
  | 'version.diffField.gatePolicyJson' | 'version.diffField.required'
  | 'version.diffField.timeoutSeconds' | 'version.diffField.retryBudget'
  | 'version.diffField.code' | 'version.diffField.handlerType' | 'version.diffField.handlerRoleRef'
  | 'version.diffField.statusOnEnterCode' | 'version.diffField.onSuccess' | 'version.diffField.onFail';

const DIFF_FIELD_KEY = new Map<string, DiffFieldKey>([
  ['name', 'version.diffField.name'],
  ['description', 'version.diffField.description'],
  ['workType', 'version.diffField.workType'],
  ['stageTimingEnabled', 'version.diffField.stageTimingEnabled'],
  ['status', 'version.diffField.status'],
  ['kind', 'version.diffField.kind'],
  ['instructionMd', 'version.diffField.instructionMd'],
  ['checklistJson', 'version.diffField.checklistJson'],
  ['gatePolicyJson', 'version.diffField.gatePolicyJson'],
  ['required', 'version.diffField.required'],
  ['timeoutSeconds', 'version.diffField.timeoutSeconds'],
  ['retryBudget', 'version.diffField.retryBudget'],
  ['code', 'version.diffField.code'],
  ['handlerType', 'version.diffField.handlerType'],
  ['handlerRoleRef', 'version.diffField.handlerRoleRef'],
  ['statusOnEnterCode', 'version.diffField.statusOnEnterCode'],
  ['onSuccess', 'version.diffField.onSuccess'],
  ['onFail', 'version.diffField.onFail'],
]);

const MISSING = '-';

interface Props {
  open: boolean;
  sdlcId: string;
  sdlcName: string;
  baseVersionNo: number | null;
  targetVersionNo?: number | null;
  onClose: () => void;
}

function ValuePair({ change, label, arrow }: { change: SdlcDiffFieldChange; label: string; arrow: string }) {
  return (
    <div style={{ display: 'grid', gridTemplateColumns: '140px minmax(0, 1fr)', gap: 8, padding: '4px 0' }}>
      <span style={{ color: 'var(--aw-text-3)' }}>{label}</span>
      <span style={{ wordBreak: 'break-word' }}>
        <span style={{ color: 'var(--aw-text-3)', textDecoration: 'line-through' }}>{change.baseValue ?? MISSING}</span>
        <span style={{ margin: '0 8px', color: 'var(--aw-text-3)' }}>{arrow}</span>
        <span>{change.targetValue ?? MISSING}</span>
      </span>
    </div>
  );
}

export function SdlcVersionDiffDrawer({
  open, sdlcId, sdlcName, baseVersionNo, targetVersionNo = null, onClose,
}: Props) {
  const { t } = useTranslation('sdlc');
  const [base, setBase] = useState<number | null>(baseVersionNo);
  const [target, setTarget] = useState<number | null>(targetVersionNo);

  useEffect(() => {
    if (open) {
      setBase(baseVersionNo);
      setTarget(targetVersionNo);
    }
  }, [open, baseVersionNo, targetVersionNo]);

  const versionsQuery = useQuery({
    queryKey: ['sdlc-versions', sdlcId, 'diff-options'],
    queryFn: () => listAllSdlcVersions(sdlcId),
    enabled: open && Boolean(sdlcId),
  });

  const options = (versionsQuery.data ?? []).map(row => ({
    value: row.versionNo,
    label: t('fields.versionValue', { version: row.versionNo }),
  }));
  const latestVersionNo = versionsQuery.data?.[0]?.versionNo ?? null;

  // 未显式指定目标版本时默认对比最新版本，打开即可看到基准版本相对当前的变化。
  useEffect(() => {
    if (open && base != null && target == null && latestVersionNo != null && latestVersionNo !== base) {
      setTarget(latestVersionNo);
    }
  }, [open, base, target, latestVersionNo]);

  const ready = base != null && target != null;
  const diffQuery = useQuery({
    queryKey: ['sdlc-version-diff', sdlcId, base, target],
    queryFn: () => diffSdlcVersions(sdlcId, base as number, target as number),
    enabled: open && ready,
  });

  const diff = diffQuery.data;
  const fieldLabel = (field: string) => {
    const key = DIFF_FIELD_KEY.get(field);
    return key ? t(key) : field;
  };

  return (
    <Drawer
      open={open}
      onClose={onClose}
      width={760}
      destroyOnClose
      title={t('version.compareTitle', { name: sdlcName })}
      footer={<div style={{ display: 'flex', justifyContent: 'flex-end' }}><Button onClick={onClose}>{t('actions.cancel')}</Button></div>}
    >
      <p style={{ marginTop: 0, color: 'var(--aw-text-3)' }}>{t('version.compareSubtitle')}</p>
      <div style={{ display: 'grid', gridTemplateColumns: 'repeat(2, minmax(0, 1fr))', gap: 12, marginBottom: 16 }}>
        <label style={{ display: 'grid', gap: 4 }}>
          <span className="aw-dk">{t('version.baseVersion')}</span>
          <Select
            aria-label={t('version.baseVersion')}
            value={base ?? undefined}
            options={options}
            onChange={setBase}
            placeholder={t('version.baseVersion')}
          />
        </label>
        <label style={{ display: 'grid', gap: 4 }}>
          <span className="aw-dk">{t('version.targetVersion')}</span>
          <Select
            aria-label={t('version.targetVersion')}
            value={target ?? undefined}
            options={options}
            onChange={setTarget}
            placeholder={t('version.targetVersion')}
          />
        </label>
      </div>

      {!ready ? null : diffQuery.isLoading ? (
        <div style={{ padding: 24, textAlign: 'center' }}><Spin /></div>
      ) : diffQuery.isError ? (
        <Alert
          type="error"
          showIcon
          message={t('messages.diffLoadFailed')}
          action={<Button size="small" onClick={() => { void diffQuery.refetch(); }}>{t('messages.retry')}</Button>}
        />
      ) : diff ? (
        <>
          <div style={{ marginBottom: 12, color: 'var(--aw-text-3)' }}>
            {t('version.diffSummary', {
              added: diff.addedCount,
              removed: diff.removedCount,
              changed: diff.changedCount,
              unchanged: diff.unchangedCount,
            })}
          </div>
          {diff.identical ? (
            <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('version.identical')} />
          ) : (
            <>
              {diff.metaChanges.length > 0 && (
                <section style={{ marginBottom: 16 }}>
                  <strong>{t('version.metaChanges')}</strong>
                  <div style={{ marginTop: 6 }}>
                    {diff.metaChanges.map(change => (
                      <ValuePair key={change.field} change={change} label={fieldLabel(change.field)} arrow={t('version.arrow')} />
                    ))}
                  </div>
                </section>
              )}
              <section>
                <div style={{ display: 'flex', alignItems: 'center', gap: 8, marginBottom: 8 }}>
                  <strong>{t('version.stepChanges')}</strong>
                  <span style={{ color: 'var(--aw-text-3)', fontSize: 'var(--aw-fs-micro)' }}>
                    {t('version.stepsCount', { count: diff.steps.length })}
                  </span>
                </div>
                <div style={{ display: 'grid', gap: 10 }}>
                  {diff.steps.map((step, index) => (
                    <div
                      key={`${step.status}-${step.targetStepOrder ?? 'x'}-${step.baseStepOrder ?? 'x'}-${index}`}
                      style={{ border: '1px solid var(--aw-border)', borderRadius: 8, padding: '10px 12px' }}
                    >
                      <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
                        <StatusTag size="sm" label={t(STEP_STATUS_KEY[step.status])} colorKey={STEP_STATUS_COLOR[step.status]} />
                        <span style={{ fontWeight: 600 }}>{step.name ?? MISSING}</span>
                        {step.orderChanged && (
                          <StatusTag size="sm" label={t('version.orderChanged')} colorKey="violet" />
                        )}
                        {step.baseStepOrder != null && (
                          <span style={{ color: 'var(--aw-text-3)', fontSize: 'var(--aw-fs-micro)' }}>
                            {t('version.stepOrderValue', { order: step.baseStepOrder })}
                          </span>
                        )}
                        {step.orderChanged && step.targetStepOrder != null && (
                          <span style={{ color: 'var(--aw-text-3)', fontSize: 'var(--aw-fs-micro)' }}>
                            {t('version.arrow')} {t('version.stepOrderValue', { order: step.targetStepOrder })}
                          </span>
                        )}
                      </div>
                      {step.changes.map(change => (
                        <ValuePair key={`${change.field}`} change={change} label={fieldLabel(change.field)} arrow={t('version.arrow')} />
                      ))}
                    </div>
                  ))}
                </div>
              </section>
            </>
          )}
        </>
      ) : null}
    </Drawer>
  );
}
