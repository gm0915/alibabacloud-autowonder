import { useState } from 'react';
import { Drawer } from 'antd';
import { Trans, useTranslation } from 'react-i18next';
import { AwStrokeIcon } from '@/shared/ui/AwStrokeIcon';
import { DetailDock, DetailHeaderOverride, DetailTopAction, useDetailBack } from '@/shared/ui/MobileDetail';
import { StatusTag } from '@/shared/ui/StatusTag';
import { useSystemLabel } from '@/shared/i18n/systemLabels';
import { formatDateTime } from '@/shared/i18n/format';
import type { WorkitemDetail } from '@/shared/types/workitem';
import { getPriorityMeta, STATUS_CATEGORY_TAG_COLOR, UNKNOWN_PRIORITY, workTypeMap } from '../constants';
import { externalPrincipalName } from '../runtimeLabels';
import { displayNameWithoutId } from '../nameDisplay';
import { ScheduledExecutionBadge } from './ScheduledExecutionBadge';
import { ShareWorkitemButton } from './ShareWorkitemButton';
import type { WorkitemActionBarProps } from './WorkitemActionBar';

export interface MobileHeaderOptions {
  item: WorkitemDetail;
  activity: boolean;
  readOnly: boolean;
  onEdit?: () => void;
}

type HeaderProps = WorkitemActionBarProps & { mobile: MobileHeaderOptions };

interface MenuAction {
  icon: string;
  label: string;
  run?: () => void;
  disabled?: boolean;
  reason?: string | null;
  danger?: boolean;
}

function ActionDock({ mobile, hasSdlc, watched, watchLoading, onToggleWatch, onTransition, onStartDelivery }: HeaderProps) {
  const { t } = useTranslation('workitem');
  if (mobile.readOnly) return <DetailDock>
    <span className="aw-wi-readonly"><AwStrokeIcon name="lock" />{t('detail.mobileReadOnly')}</span>
  </DetailDock>;
  if (mobile.activity) return null;
  return <DetailDock>
    <div className="aw-wi-dock" data-has-secondary={!hasSdlc} data-testid="workitem-action-bar">
      <button type="button" className="aw-wi-utility" aria-pressed={!!watched} disabled={watchLoading}
        aria-label={watched ? t('actions.unwatchAria') : t('actions.watchAria')}
        data-testid="workitem-watch-toggle" onClick={onToggleWatch}>
        <AwStrokeIcon name="star" size={20}/>{watched ? t('actions.watched') : t('actions.watch')}
      </button>
      {mobile.onEdit && <button type="button" className="aw-wi-utility" onClick={mobile.onEdit}>
        <AwStrokeIcon name="edit" size={20}/>{t('detail.edit')}
      </button>}
      <button type="button" className={hasSdlc ? 'aw-wi-primary' : 'aw-wi-secondary'}
        aria-label={t('detail.transitionTitle')} onClick={onTransition}>
        <AwStrokeIcon name="shuffle" size={16}/>{hasSdlc ? t('detail.transitionTitle') : t('detail.mobileFlow')}
      </button>
      {!hasSdlc && <button type="button" className="aw-wi-primary" aria-label={t('detail.startDelivery')} onClick={onStartDelivery}>
        <AwStrokeIcon name="play" size={16}/>{t('detail.mobileStart')}
      </button>}
    </div>
  </DetailDock>;
}

export function MobileWorkitemHeader(props: HeaderProps) {
  const { mobile: { item, readOnly, activity, onEdit }, hasSdlc, deliveryControl, onStartDelivery, onTransition,
    onAddComment, onAssignHuman, onSyncExternal, onDelete, deleteDisabled, deleteDisabledReason,
    syncExternalLoading, deleteLoading } = props;
  const { t } = useTranslation('workitem');
  const systemLabel = useSystemLabel();
  const back = useDetailBack('/workitems');
  const [sheet, show] = useState<'info' | 'menu'>();
  const status = item.statusName ? systemLabel(item.statusLabelKey, item.statusName) : t('status.unknown');
  const type = workTypeMap[item.workType]?.label ?? item.workType;
  const priority = getPriorityMeta(item.priority);
  const assignee = externalPrincipalName(displayNameWithoutId(item.assigneeDisplayName, item.assigneeName), item.assigneeNameFallback);
  const origin = item.origin?.type === 'SCHEDULED_TASK_RUN' ? item.origin : undefined;
  const viewingInfo = sheet === 'info';
  const showInfo = () => show('info');
  const updated = item.gmtModified;
  const shortTime = formatDateTime(updated, { month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit', hour12: false });
  const workflowActions: MenuAction[] = [];
  const moreActions: MenuAction[] = [];
  if (!readOnly) {
    if (hasSdlc || activity) workflowActions.push({
      icon: hasSdlc ? 'transfer' : 'play', label: hasSdlc ? t('detail.reassign') : t('detail.startDelivery'), run: onStartDelivery,
    });
    if (activity) workflowActions.push({ icon: 'shuffle', label: t('detail.transitionTitle'), run: onTransition });
    moreActions.push(
      { icon: 'msg', label: t('comment.add'), run: onAddComment },
      { icon: 'edit', label: t('detail.mobileEdit'), run: onEdit },
      { icon: 'user-plus', label: t('assignment.title'), run: onAssignHuman },
      { icon: 'shuffle', label: t('detail.reconcile'), run: onSyncExternal, disabled: syncExternalLoading },
    );
    if (deliveryControl) moreActions.push({
      icon: 'power', label: deliveryControl.label, run: deliveryControl.invoke, danger: deliveryControl.danger,
      disabled: deliveryControl.disabled || deliveryControl.pending, reason: deliveryControl.disabledReason,
    });
    moreActions.push({ icon: 'trash', label: t('actions.delete'), run: onDelete,
      disabled: deleteDisabled || deleteLoading, reason: deleteDisabledReason, danger: true });
  }
  workflowActions.push({ icon: 'info', label: t('detail.mobileInfo'), run: showInfo });
  const action = ({ icon, label, run, disabled, reason, danger }: MenuAction) =>
    run && <button key={icon} type="button" disabled={disabled} data-danger={danger}
      onClick={() => { show(undefined); run(); }}>
      <AwStrokeIcon name={icon} size={18}/><span>{label}{reason && <small>{reason}</small>}</span>
    </button>;
  return <>
    <DetailHeaderOverride title={t('detail.mobileTitle', { id: item.id })} backLabel={t('detail.mobileBack')} onBack={back}/>
    <DetailTopAction>
      <button type="button" className="aw-wi-more" aria-label={t('actions.more')} aria-haspopup="dialog" onClick={() => show('menu')}>
        <AwStrokeIcon name="more" size={20}/>
      </button>
    </DetailTopAction>
    <h1 className="aw-wi-summary" aria-label={item.title}>
      <button type="button" aria-haspopup="dialog" onClick={showInfo}>
        <span className="aw-wi-heading">{item.title}</span>
        <span className="aw-wi-attrs" data-testid="workitem-action-tags">
          <StatusTag dot label={<span>{status}</span>} colorKey={STATUS_CATEGORY_TAG_COLOR[item.statusCategory ?? ''] ?? 'gray'}/>
          <span>{type}</span>
          <span data-priority={item.priority}>{priority === UNKNOWN_PRIORITY ? priority.label : t('detail.mobilePriority', { priority: priority.label })}</span>
          <ScheduledExecutionBadge scheduledStartAt={item.scheduledStartAt} scheduledStartTriggeredAt={item.scheduledStartTriggeredAt}
            origin={item.origin} gmtCreate={item.gmtCreate}/>
          {updated && <time dateTime={updated} aria-label={t('detail.updatedAt', { time: formatDateTime(updated) })}>
            {t('detail.mobileUpdated', { time: shortTime })}
          </time>}
        </span>
      </button>
    </h1>
    <ActionDock {...props}/>
    <Drawer placement="bottom" height="auto" rootClassName="aw-wi-menu-sheet" open={!!sheet}
      title={viewingInfo ? t('detail.mobileInfo') : t('detail.mobileMore')} onClose={() => show(undefined)} destroyOnHidden>
      {viewingInfo ? <div className="aw-wi-info">
        <strong>{item.title}</strong>
        <dl>
          <dt>{t('detail.mobileNumber')}</dt><dd>{t('detail.number', { id: item.id })}</dd>
          <dt>{t('fields.type')}</dt><dd>{type}</dd>
          <dt>{t('fields.status')}</dt><dd>{status}</dd>
          <dt>{t('fields.priority')}</dt><dd>{priority.label}</dd>
          <dt>{t('fields.assignee')}</dt><dd>{assignee || t('assignee.unassigned')}</dd>
          {item.creatorDisplayName && <><dt>{t('fields.creator')}</dt><dd>{displayNameWithoutId(item.creatorDisplayName)}</dd></>}
          {updated && <><dt>{t('fields.updated')}</dt><dd>{formatDateTime(updated)}</dd></>}
        </dl>
        {origin?.id ? (
          <a href={`/scheduled-task-runs/${origin.id}`}>
            <Trans ns="workitem" i18nKey="detail.origin" values={{ id: origin.id }}
              components={{ name: <span>{origin.scheduledTaskName || origin.scheduledTaskId || ''}</span> }}/>
          </a>
        ) : null}
      </div> : <div className="aw-wi-menu">
        {workflowActions.map(action)}
        <ShareWorkitemButton workitemId={item.id} title={item.title}/>
        {moreActions.map(action)}
      </div>}
    </Drawer>
  </>;
}
