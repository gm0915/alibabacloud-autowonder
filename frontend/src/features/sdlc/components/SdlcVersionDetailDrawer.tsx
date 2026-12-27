import { useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Alert, Button, Drawer, Empty, Popconfirm, Spin } from 'antd';
import { useQuery } from '@tanstack/react-query';
import { formatDateTime, formatNumber } from '@/shared/i18n/format';
import { StatusTag } from '@/shared/ui/StatusTag';
import type { StatusColorKey } from '@/shared/ui/StatusTag';
import { getSdlcVersion } from '../api';
import type { SdlcStepSnapshot, SdlcVersionChangeType } from '../api';

const CHANGE_TYPE: Record<SdlcVersionChangeType, { key:
  | 'version.changeType.CREATE' | 'version.changeType.BASELINE' | 'version.changeType.UPDATE_INFO'
  | 'version.changeType.ADD_STEP' | 'version.changeType.UPDATE_STEP' | 'version.changeType.DELETE_STEP'
  | 'version.changeType.REORDER_STEPS' | 'version.changeType.ROLLBACK'
  | 'version.changeType.ENABLE' | 'version.changeType.DISABLE'; colorKey: StatusColorKey }> = {
  CREATE: { key: 'version.changeType.CREATE', colorKey: 'gray' },
  BASELINE: { key: 'version.changeType.BASELINE', colorKey: 'outline' },
  UPDATE_INFO: { key: 'version.changeType.UPDATE_INFO', colorKey: 'blue' },
  ADD_STEP: { key: 'version.changeType.ADD_STEP', colorKey: 'green' },
  UPDATE_STEP: { key: 'version.changeType.UPDATE_STEP', colorKey: 'amber' },
  DELETE_STEP: { key: 'version.changeType.DELETE_STEP', colorKey: 'red' },
  REORDER_STEPS: { key: 'version.changeType.REORDER_STEPS', colorKey: 'violet' },
  ROLLBACK: { key: 'version.changeType.ROLLBACK', colorKey: 'gray' },
  ENABLE: { key: 'version.changeType.ENABLE', colorKey: 'green' },
  DISABLE: { key: 'version.changeType.DISABLE', colorKey: 'amber' },
};

const STATUS_LABEL: Record<string, 'status.draft' | 'status.enabled' | 'status.disabled'> = {
  DRAFT: 'status.draft',
  ENABLED: 'status.enabled',
  DISABLED: 'status.disabled',
};

const STATUS_COLOR: Record<string, StatusColorKey> = {
  DRAFT: 'gray',
  ENABLED: 'green',
  DISABLED: 'amber',
};

const MISSING = '-';
const SOURCE_AI_GEN = 'AI_GEN';

export function statusLabelKey(status: string | null | undefined) {
  if (!status) return null;
  return STATUS_LABEL[status] ?? null;
}

interface Props {
  open: boolean;
  sdlcId: string;
  versionNo: number | null;
  canWrite: boolean;
  onClose: () => void;
  onRollback?: (versionNo: number) => Promise<unknown> | undefined;
}

export function SdlcVersionDetailDrawer({ open, sdlcId, versionNo, canWrite, onClose, onRollback }: Props) {
  const { t } = useTranslation('sdlc');
  const [confirmingVersion, setConfirmingVersion] = useState<number | null>(null);
  const rollbackInFlight = useRef(false);
  const handleClose = () => {
    setConfirmingVersion(null);
    onClose();
  };
  const query = useQuery({
    queryKey: ['sdlc-version', sdlcId, versionNo],
    queryFn: () => getSdlcVersion(sdlcId, versionNo as number),
    enabled: open && versionNo != null,
  });
  const detail = query.data;
  const changeMeta = detail ? CHANGE_TYPE[detail.changeType] : undefined;
  const steps: SdlcStepSnapshot[] = detail?.configuration.steps ?? [];
  const capturedStatusKey = detail ? statusLabelKey(detail.statusAtCapture) : null;

  return (
    <Drawer
      open={open}
      onClose={handleClose}
      width={640}
      destroyOnClose
      title={versionNo != null ? t('version.detailTitle', { version: versionNo }) : t('version.configuration')}
      footer={(
        <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 8 }}>
          <Button onClick={handleClose}>{t('actions.cancel')}</Button>
          {canWrite && versionNo != null && onRollback != null && detail != null && !detail.current && (
            <Popconfirm
              open={confirmingVersion === versionNo}
              onOpenChange={(next) => {
                if (next) setConfirmingVersion(versionNo);
                else if (!rollbackInFlight.current) setConfirmingVersion(null);
              }}
              title={t('confirm.rollbackTitle', { version: versionNo })}
              description={t('confirm.rollbackContent')}
              onConfirm={() => {
                const pending = onRollback(versionNo);
                if (!pending) {
                  setConfirmingVersion(null);
                  return;
                }
                rollbackInFlight.current = true;
                void pending.then(
                  () => {
                    rollbackInFlight.current = false;
                    setConfirmingVersion(null);
                  },
                  () => {
                    // 失败提示由调用方展示，确认框保留以便重试。
                    rollbackInFlight.current = false;
                  },
                );
              }}
            >
              <Button type="primary" danger>{t('version.rollbackToThisVersion')}</Button>
            </Popconfirm>
          )}
        </div>
      )}
    >
      <p style={{ marginTop: 0, color: 'var(--aw-text-3)' }}>{t('version.detailSubtitle')}</p>
      {query.isLoading ? (
        <div style={{ padding: 24, textAlign: 'center' }}><Spin /></div>
      ) : query.isError ? (
        <Alert
          type="error"
          showIcon
          message={t('messages.versionsLoadFailed')}
          action={<Button size="small" onClick={() => { void query.refetch(); }}>{t('messages.retry')}</Button>}
        />
      ) : detail ? (
        <>
          <div style={{ display: 'grid', gridTemplateColumns: 'repeat(2, minmax(0, 1fr))', gap: 12, marginBottom: 16 }}>
            <div>
              <div className="aw-dk">{t('fields.changeType')}</div>
              <div className="aw-dv">
                {changeMeta ? <StatusTag size="sm" label={t(changeMeta.key)} colorKey={changeMeta.colorKey} /> : detail.changeType}
              </div>
            </div>
            <div>
              <div className="aw-dk">{t('fields.createdAt')}</div>
              <div className="aw-dv">{formatDateTime(detail.gmtCreate)}</div>
            </div>
            <div>
              <div className="aw-dk">{t('fields.operator')}</div>
              <div className="aw-dv">{detail.creatorName || MISSING}</div>
            </div>
            <div>
              <div className="aw-dk">{t('fields.status')}</div>
              <div className="aw-dv">
                <StatusTag
                  dot
                  size="sm"
                  label={capturedStatusKey ? t(capturedStatusKey) : detail.statusAtCapture}
                  colorKey={STATUS_COLOR[detail.statusAtCapture] ?? 'gray'}
                />
              </div>
            </div>
            <div>
              <div className="aw-dk">{t('fields.changeSource')}</div>
              <div className="aw-dv">
                {detail.changeSource === SOURCE_AI_GEN ? t('version.source.AI_GEN') : t('version.source.MANUAL')}
              </div>
            </div>
            {detail.parentSdlcId != null && (
              <div>
                <div className="aw-dk">{t('fields.parentVersion')}</div>
                <div className="aw-dv">
                  {detail.parentVersionNo != null
                    ? t('version.parentVersionValue', {
                        sdlcId: detail.parentSdlcId,
                        version: detail.parentVersionNo,
                      })
                    : t('version.parentVersionUnknownValue', { sdlcId: detail.parentSdlcId })}
                </div>
              </div>
            )}
            <div style={{ gridColumn: '1 / -1' }}>
              <div className="aw-dk">{t('fields.changeSummary')}</div>
              <div className="aw-dv">{detail.changeSummary || MISSING}</div>
            </div>
          </div>

          <div style={{ display: 'grid', gridTemplateColumns: 'repeat(2, minmax(0, 1fr))', gap: 12, paddingBottom: 16, borderBottom: '1px dashed var(--aw-border)', marginBottom: 16 }}>
            <div>
              <div className="aw-dk">{t('fields.name')}</div>
              <div className="aw-dv">{detail.configuration.name}</div>
            </div>
            <div>
              <div className="aw-dk">{t('fields.workType')}</div>
              <div className="aw-dv">{detail.configuration.workType || t('workType.general')}</div>
            </div>
            <div>
              <div className="aw-dk">{t('fields.stageTiming')}</div>
              <div className="aw-dv">{detail.configuration.stageTimingEnabled ? t('messages.yes') : t('messages.no')}</div>
            </div>
            <div style={{ gridColumn: '1 / -1' }}>
              <div className="aw-dk">{t('fields.description')}</div>
              <div className="aw-dv">{detail.configuration.description || MISSING}</div>
            </div>
          </div>

          <div style={{ display: 'flex', alignItems: 'center', gap: 8, marginBottom: 8 }}>
            <strong>{t('overview.title')}</strong>
            <span style={{ color: 'var(--aw-text-3)', fontSize: 'var(--aw-fs-micro)' }}>
              {t('version.stepsCount', { count: steps.length })}
            </span>
          </div>
          {steps.length === 0 ? (
            <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('version.stepsEmpty')} />
          ) : (
            <div style={{ display: 'grid', gap: 10 }}>
              {steps.map((step, index) => (
                <div key={`${step.stepOrder}-${index}`} style={{ border: '1px solid var(--aw-border)', borderRadius: 8, padding: '10px 12px' }}>
                  <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
                    <span style={{ fontWeight: 600 }}>{t('version.stepIndex', { index: index + 1, name: step.name })}</span>
                    {step.kind && <StatusTag size="sm" label={step.kind} colorKey="blue" />}
                    <StatusTag
                      size="sm"
                      label={step.required === false ? t('messages.no') : t('messages.yes')}
                      colorKey="outline"
                    />
                    {step.timeoutSeconds != null && (
                      <span style={{ color: 'var(--aw-text-3)', fontSize: 'var(--aw-fs-micro)' }}>
                        {t('overview.timeout', { timeout: formatNumber(step.timeoutSeconds) })}
                      </span>
                    )}
                    {step.retryBudget != null && (
                      <span style={{ color: 'var(--aw-text-3)', fontSize: 'var(--aw-fs-micro)' }}>
                        {t('overview.retry', { retry: formatNumber(step.retryBudget) })}
                      </span>
                    )}
                  </div>
                  {step.instructionMd && (
                    <div style={{ marginTop: 6, whiteSpace: 'pre-wrap', color: 'var(--aw-text-2)', fontSize: 'var(--aw-fs-table)' }}>
                      {step.instructionMd}
                    </div>
                  )}
                  {step.checklistJson && (
                    <pre style={{ margin: '6px 0 0', whiteSpace: 'pre-wrap', wordBreak: 'break-word', color: 'var(--aw-text-3)' }}>{step.checklistJson}</pre>
                  )}
                  {step.gatePolicyJson && (
                    <pre style={{ margin: '6px 0 0', whiteSpace: 'pre-wrap', wordBreak: 'break-word', color: 'var(--aw-text-3)' }}>{step.gatePolicyJson}</pre>
                  )}
                </div>
              ))}
            </div>
          )}
        </>
      ) : null}
    </Drawer>
  );
}