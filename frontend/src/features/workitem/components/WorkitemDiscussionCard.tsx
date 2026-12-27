import { useCallback, useEffect, useRef, useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { Button, Card, Tag } from 'antd';
import '@/shared/i18n';
import { useAuthStore } from '@/shared/auth/store';
import { discussionPath } from '@/features/discussion/discussionLinks';
import { approvalApi, discussionApi, type ApprovalOverview } from '@/features/discussion/api';
import { approvalStatusLabel, hasCurrentApprovalGrant } from '@/features/discussion/discussionLabels';
import { useForegroundRefresh } from '@/features/discussion/useForegroundRefresh';

interface Props {
  workitemId: string;
  statusCategory?: string | null;
}

export function WorkitemDiscussionCard({ workitemId, statusCategory }: Props) {
  const { t } = useTranslation('discussion');
  const navigate = useNavigate();
  const workspaceId = useAuthStore((state) => state.currentWorkspace?.id);
  const [overview, setOverview] = useState<ApprovalOverview | null>(null);
  const [busy, setBusy] = useState(false);
  const [loadFailed, setLoadFailed] = useState(false);
  const terminal = statusCategory === 'DONE' || statusCategory === 'CANCELED';
  const activeGrant = hasCurrentApprovalGrant(overview, !terminal);
  const currentWorkitem = useRef(workitemId);
  currentWorkitem.current = workitemId;
  const refresh = useCallback(async () => {
    const numericId = Number(workitemId);
    if (!Number.isSafeInteger(numericId) || numericId <= 0) return;
    try {
      const value = await approvalApi.overview(numericId);
      if (currentWorkitem.current === workitemId) { setOverview(value); setLoadFailed(false); }
    } catch {
      if (currentWorkitem.current === workitemId) { setOverview(null); setLoadFailed(true); }
    }
  }, [workitemId]);
  useForegroundRefresh(refresh);

  useEffect(() => {
    let alive = true;
    const numericId = Number(workitemId);
    if (!Number.isFinite(numericId) || numericId <= 0) {
      return;
    }
    approvalApi
      .overview(numericId)
      .then((value) => {
        if (alive) {
          setOverview(value);
          setLoadFailed(false);
        }
      })
      .catch(() => {
        if (alive) {
          setOverview(null);
          setLoadFailed(true);
        }
      });
    return () => {
      alive = false;
    };
  }, [workitemId]);

  const startDiscussion = async () => {
    setBusy(true);
    try {
      const discussion = await discussionApi.ensure(Number(workitemId));
      navigate(discussionPath(discussion.discussionKey, discussion.tenantId));
    } finally {
      setBusy(false);
    }
  };

  if (!workspaceId || (terminal && !overview?.discussionKey)) {
    return null;
  }

  return (
    <Card size="small" className="workitem-discussion-card" title={overview?.policy ? t('detailEntry.title') : t('title')}>
      <div className="workitem-discussion-summary">
        {!overview ? (
          <Tag color={loadFailed ? 'orange' : undefined}>{loadFailed ? t('executionApproval.unavailable', { ns: 'workitem' }) : t('executionApproval.loading', { ns: 'workitem' })}</Tag>
        ) : overview.policy ? (
          <Tag color="blue">{t('approval.policyVersion', { version: overview.policy.version })}</Tag>
        ) : (
          <Tag>{t('detailEntry.policyDisabled')}</Tag>
        )}
        {overview?.grant ? (
          <Tag color={activeGrant ? 'green' : 'orange'}>
            {activeGrant
              ? t('approval.grantActive', { status: approvalStatusLabel(overview.grant.status, t) })
              : t('approval.grantNeedsReview')}
          </Tag>
        ) : overview?.policy ? (
          <Tag>{t('approval.grantMissing')}</Tag>
        ) : null}
        {overview?.policy && !overview.chief.ready ? (
          <Tag color="orange">{t('chiefNotReady')}</Tag>
        ) : null}
        {overview?.round ? (
          <Tag color={overview.round.status === 'PENDING' ? 'gold' : 'default'}>
            {t('approval.round', { no: overview.round.roundNo, status: approvalStatusLabel(overview.round.status, t) })}
          </Tag>
        ) : null}
      </div>
      <div className="workitem-discussion-actions">
        {overview?.discussionKey ? (
          <Link to={discussionPath(overview.discussionKey, workspaceId)}>
            <Button type="primary" size="small">
              {t('detailEntry.enter')}
            </Button>
          </Link>
        ) : (
          <Button type="primary" size="small" loading={busy} onClick={() => void startDiscussion()}>
            {t('detailEntry.start')}
          </Button>
        )}
      </div>
    </Card>
  );
}
