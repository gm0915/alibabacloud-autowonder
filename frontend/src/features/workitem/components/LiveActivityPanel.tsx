import { liveActivityFailureTitle, liveActivitySummary } from '../runtimeLabels';
import { i18n } from '@/shared/i18n';
import { useTranslation } from 'react-i18next';
import { useEffect, useState } from 'react';
import { Typography, Space, Tag, Collapse, Spin, Button, Tooltip } from 'antd';
import { LoadingOutlined } from '@ant-design/icons';
import { AwStrokeIcon } from '@/shared/ui/AwStrokeIcon';
import type { LiveActivityAction } from '@/shared/types/workitem';
import { useLiveActivity } from '../useLiveActivity';
import { formatDateTime } from '@/shared/i18n/format';

import { RuntimeLogDrawer } from './RuntimeLogDrawer';

const RELATIVE_TIME_TICK_MS = 30_000;
const EMDASH = '—';
const FEED_TIME_OPTIONS = { timeStyle: 'medium' } as const;

const { Text } = Typography;

const ACTION_TYPE_LABELS: Record<string, string> = {
  get CONTEXT_PREPARE() { return i18n.t('workitem:live.contextPrepare'); },
  get REPO_PREPARE() { return i18n.t('workitem:live.repoPrepare'); },
  get SDLC_STEP() { return i18n.t('workitem:live.sdlcStep'); },
  get DISPATCH() { return i18n.t('workitem:live.dispatch'); },
  get HANDOFF() { return i18n.t('workitem:live.handoff'); },
  get ARTIFACT() { return i18n.t('workitem:artifacts.title'); },
  get COMMAND() { return i18n.t('workitem:live.command'); },
  get SKILL_LOAD() { return i18n.t('workitem:live.skillLoad'); },
  get PLUGIN_LOAD() { return i18n.t('workitem:live.pluginLoad'); },
  get MCP_LOAD() { return i18n.t('workitem:live.mcpLoad'); },
  get MCP_CALL() { return i18n.t('workitem:live.mcpCall'); },
  get SKILL() { return i18n.t('workitem:live.skillCall'); },
  get SESSION() { return i18n.t('workitem:live.session'); },
  get MODEL_TURN() { return i18n.t('workitem:live.modelTurn'); },
  get SUBAGENT() { return i18n.t('workitem:live.subagent'); },
  get SEARCH_READ() { return i18n.t('workitem:live.searchRead'); },
  get FILE_EDIT() { return i18n.t('workitem:live.fileEdit'); },
  get TOOL() { return i18n.t('workitem:live.tool'); },
  get AGENT() { return i18n.t('workitem:live.agent'); },
};

const STATUS_COLOR: Record<string, string> = {
  RUNNING: 'processing',
  COMPLETED: 'success',
  FAILED: 'error',
  PAUSED: 'warning',
  RESUMED: 'cyan',
  CANCELLED: 'default',
  INFO: 'default',
};

function formatRelativeTime(iso: string | null): string {
  if (!iso) return '';
  const diff = Date.now() - new Date(iso).getTime();
  if (diff < 0) return i18n.t('workitem:live.justNow');
  if (diff < 60_000) return i18n.t('workitem:live.seconds', { count: Math.floor(diff / 1000) });
  if (diff < 3_600_000) return i18n.t('workitem:live.minutes', { count: Math.floor(diff / 60_000) });
  return i18n.t('workitem:live.hours', { count: Math.floor(diff / 3_600_000) });
}

function ActionItem({ action }: { action: LiveActivityAction }) {
  useTranslation('workitem');
  const label = ACTION_TYPE_LABELS[action.actionType] ?? action.actionType;
  return (
    <div style={{ display: 'flex', alignItems: 'flex-start', gap: 6, padding: '3px 0' }}>
      <Tag color={STATUS_COLOR[action.status] ?? 'default'} style={{ margin: 0, fontSize: 'var(--aw-fs-micro)', lineHeight: 'var(--aw-lh-table)' }}>
        {label}
      </Tag>
      <Text style={{ fontSize: 'var(--aw-fs-table)', flex: 1, minWidth: 0 }} ellipsis={{ tooltip: liveActivitySummary(action) }}>
        {liveActivitySummary(action) ?? label}
      </Text>
      {action.eventTime && (
        <Text type="secondary" style={{ fontSize: 'var(--aw-fs-micro)', flexShrink: 0 }}>
          {formatRelativeTime(action.eventTime)}
        </Text>
      )}
    </div>
  );
}

function FeedItem({ action }: { action: LiveActivityAction }) {
  useTranslation('workitem');
  const label = ACTION_TYPE_LABELS[action.actionType] ?? action.actionType;
  const summary = liveActivitySummary(action);
  const text = summary ?? label;
  const [expanded, setExpanded] = useState(false);
  const toggle = () => setExpanded((value) => !value);
  return (
    <Tooltip title={expanded ? undefined : text} trigger={['hover', 'focus']} mouseEnterDelay={0.3}>
      <div
        className={`live-activity-feed-row${expanded ? ' is-expanded' : ''}`}
        role="button"
        tabIndex={0}
        aria-expanded={expanded}
        onClick={toggle}
        onKeyDown={(event) => {
          if (event.key === 'Enter' || event.key === ' ') {
            event.preventDefault();
            toggle();
          }
        }}
      >
        <time className="live-activity-feed-time" dateTime={action.eventTime ?? undefined}>{action.eventTime ? formatDateTime(action.eventTime, FEED_TIME_OPTIONS) : EMDASH}</time>
        <Tag color={STATUS_COLOR[action.status] ?? 'default'}>{label}</Tag>
        <Text className="live-activity-feed-text">{text}</Text>
      </div>
    </Tooltip>
  );
}

export function LiveActivityPanel({ dispatchId, enabled = true, summaryOnly = false, feed = false }: { dispatchId: number | null; enabled?: boolean; summaryOnly?: boolean; feed?: boolean }) {
  const { t } = useTranslation('workitem');
  const [logOpen, setLogOpen] = useState(false);
  const [terminalOpen, setTerminalOpen] = useState(false);
  const [expanded, setExpanded] = useState(false);
  const [expandedStripKey, setExpandedStripKey] = useState<string | null>(null);
  const [, setTick] = useState(0);
  const { actions, currentAction, lastUpdatedAt, loading, truncated, runtimeState, delivery, failure } = useLiveActivity(dispatchId, enabled);
  const spotlight = failure ? null : (currentAction ?? actions[actions.length - 1]);
  const spotlightKey = spotlight ? String(spotlight.eventId ?? spotlight.seq ?? '') : '';
  const healthState = enabled && (runtimeState === 'RECOVERING' || runtimeState === 'UNKNOWN') ? runtimeState : '';
  const deliveryText = delivery?.state === 'FAILED' ? (delivery.message || t('live.deliveryFailed')) : null;
  const failureTitle = failure ? liveActivityFailureTitle(failure) : null;
  const failureText = failure ? [failureTitle, failure.message].filter(Boolean).join(' · ') : null;

  // Collapse an expanded strip when its spotlight or the health state changes, so new text never inherits the old height.
  useEffect(() => { setExpandedStripKey(null); }, [spotlightKey, healthState]);

  // Periodic re-render so "最近更新于" / relative timestamps keep advancing while the panel is open.
  useEffect(() => {
    if (!dispatchId) return;
    const id = setInterval(() => setTick((t) => t + 1), RELATIVE_TIME_TICK_MS);
    return () => clearInterval(id);
  }, [dispatchId]);

  if (!dispatchId) return null;

  const healthMessage = enabled && runtimeState === 'RECOVERING'
    ? t('live.runtimeRecovering')
    : enabled && runtimeState === 'UNKNOWN' ? t('live.runtimeUnknown') : null;
  const healthNotice = healthMessage ? (
    <Text type="warning" role="status" data-testid="live-activity-health" style={{ display: 'block', fontSize: summaryOnly ? 'var(--aw-fs-micro)' : 'var(--aw-fs-table)', marginBottom: 4 }}>
      {healthMessage}
    </Text>
  ) : null;

  if (loading && actions.length === 0) {
    return (
      <span style={{ display: 'block', padding: '6px 0' }}>
        <Spin size="small" indicator={<LoadingOutlined aria-hidden="true" />} />
        <Text type="secondary" style={{ marginLeft: 8, fontSize: 'var(--aw-fs-table)' }}>{t('live.loading')}</Text>
      </span>
    );
  }

  if (actions.length === 0 && !loading) {
    // A live dispatch with no events yet is "waiting"; a finished/inactive dispatch with no
    // persisted events must not be misreported as still waiting.
    const waiting = enabled;
    return (
      <span style={{ display: 'block', padding: '6px 0' }} data-testid={waiting ? 'live-activity-awaiting' : 'live-activity-empty'}>
        {healthNotice}
        {!healthMessage && <Text type="secondary" style={{ fontSize: 'var(--aw-fs-table)' }}>
          <span style={{ display: 'inline-flex', verticalAlign: '-2px', marginRight: 4 }}><AwStrokeIcon name="clock" /></span>
          {waiting ? t('live.awaiting') : t('live.empty')}
        </Text>}
      </span>
    );
  }

  if (summaryOnly) {
    const action = failure ? null : (currentAction ?? actions[actions.length - 1]);
    const failed = action?.status === 'FAILED' || Boolean(failureText);
    const toolAction = action && ['COMMAND', 'MCP_CALL', 'TOOL', 'SEARCH_READ', 'FILE_EDIT', 'SKILL'].includes(action.actionType);
    const headline = deliveryText ?? (toolAction ? [ACTION_TYPE_LABELS[action.actionType], action.summaryTarget].filter(Boolean).join(' · ') : action ? liveActivitySummary(action) : null);
    return <span style={{ display: 'block' }} data-testid="live-activity-panel">
      {healthNotice}
      {failureText && (
        <Text type="danger" role="status" data-testid="live-activity-failure" style={{ display: 'block', fontSize: 'var(--aw-fs-micro)' }} ellipsis={{ tooltip: failureText }} copyable={{ text: failureText }}>{failureText}</Text>
      )}
      {deliveryText && <Text type="danger" role="status" data-testid="live-activity-delivery" style={{ display: 'block', fontSize: 'var(--aw-fs-micro)' }} ellipsis={{ tooltip: deliveryText }}>{deliveryText}</Text>}
      {action && <span style={{ display: 'flex', alignItems: 'center', gap: 6, minWidth: 0 }}>
        {enabled && currentAction && !deliveryText && <LoadingOutlined aria-hidden="true" style={{ color: 'var(--aw-accent-text)', flexShrink: 0 }} />}
        <Text data-testid="live-activity-current" style={{ display: 'block', flex: 1, minWidth: 0, fontSize: 'var(--aw-fs-micro)' }} ellipsis={{ tooltip: liveActivitySummary(action) }}>{headline ?? ACTION_TYPE_LABELS[action.actionType] ?? action.actionType}</Text>
        {(failed || deliveryText) && <Tag color="error">{t('delivery.failed')}</Tag>}
      </span>}
      {lastUpdatedAt && <Text type="secondary" data-testid="live-activity-updated" style={{ display: 'block', fontSize: 'var(--aw-fs-chart)' }}>{t('live.updated', { time: formatRelativeTime(lastUpdatedAt) })}</Text>}
    </span>;
  }

  if (feed) {
    const actionText = spotlight
      ? (liveActivitySummary(spotlight) || ACTION_TYPE_LABELS[spotlight.actionType] || spotlight.actionType)
      : null;
    const stripText = healthMessage || failureText || deliveryText || actionText;
    const running = enabled && !healthMessage && !failureText && !deliveryText && !!currentAction;
    const stripExpanded = expandedStripKey != null && expandedStripKey === spotlightKey;
    const toggleStrip = () => setExpandedStripKey(stripExpanded ? null : spotlightKey);
    return (
      <div data-testid="live-activity-panel" className="live-activity-feed">
        {stripText && (
          <Tooltip title={stripExpanded ? undefined : stripText} trigger={['hover', 'focus']} mouseEnterDelay={0.3}>
            <div
              data-testid={failureText ? 'live-activity-failure' : deliveryText ? 'live-activity-delivery' : 'live-activity-strip'}
              className={`live-activity-feed-current${healthMessage || failureText || deliveryText ? ' is-warn' : running ? '' : ' is-idle'}${stripExpanded ? ' is-expanded' : ''}`}
              role={failureText || deliveryText ? 'status' : 'button'}
              tabIndex={0}
              aria-expanded={stripExpanded}
              onClick={toggleStrip}
              onKeyDown={(event) => {
                if (event.key === 'Enter' || event.key === ' ') {
                  event.preventDefault();
                  toggleStrip();
                }
              }}
            >
              <span className="live-activity-feed-ic" aria-hidden="true">
                {healthMessage || failureText || deliveryText
                  ? <AwStrokeIcon name="alert-t" size={12} />
                  : running
                    ? <LoadingOutlined style={{ fontSize: 12 }} />
                    : <span className="live-activity-feed-dot" />}
              </span>
              <Text
                strong={running}
                type={failureText || deliveryText ? 'danger' : undefined}
                data-testid={healthMessage ? 'live-activity-health' : 'live-activity-current'}
                role={healthMessage ? 'status' : undefined}
              >
                {stripText}
              </Text>
            </div>
          </Tooltip>
        )}
        <div className="live-activity-feed-head">
          <span>{t('live.recentActions', { count: actions.length, trimmed: truncated ? t('live.trimmed') : '' })}</span>
          {lastUpdatedAt && <span data-testid="live-activity-updated">{t('live.updated', { time: formatRelativeTime(lastUpdatedAt) })}</span>}
        </div>
        <div data-testid="live-activity-timeline">
          {[...actions].reverse().map((action, i) => (
            <FeedItem key={action.eventId ?? `${action.seq}-${i}`} action={action} />
          ))}
        </div>
      </div>
    );
  }

  // actions are seq-ascending (oldest first); collapsed shows the most recent 5, newest first.
  const displayActions = expanded ? actions : actions.slice(-5);

  return (
    <div data-testid="live-activity-panel" style={{ padding: '4px 0' }}>
      {healthNotice}
      {failureText && (
        <div data-testid="live-activity-failure" role="status" style={{ marginBottom: 4, padding: '4px 8px', background: 'rgba(255,77,79,.10)', borderRadius: 4 }}>
          <Space size={4} align="start">
            <AwStrokeIcon name="alert-t" size={12} />
            <Text type="danger" strong style={{ fontSize: 'var(--aw-fs-table)' }}>{failureTitle}</Text>
          </Space>
          <Text type="danger" style={{ display: 'block', fontSize: 'var(--aw-fs-table)' }} ellipsis={{ tooltip: failure?.message ?? undefined }} copyable={{ text: failure?.message ?? failureText }}>
            {failure?.message}
          </Text>
          <Text type="secondary" style={{ display: 'block', fontSize: 'var(--aw-fs-micro)' }}>
            {t('live.failure.manualAction')}
          </Text>
        </div>
      )}
      {deliveryText && (
        <div data-testid="live-activity-delivery" role="status" style={{ marginBottom: 4, padding: '4px 8px', background: 'rgba(255,77,79,.10)', borderRadius: 4 }}>
          <Space size={4}>
            <AwStrokeIcon name="alert-t" size={12} />
            <Text type="danger" style={{ fontSize: 'var(--aw-fs-table)' }}>{deliveryText}</Text>
          </Space>
        </div>
      )}
      {enabled && !healthMessage && !failureText && !deliveryText && currentAction && (
        <div style={{ marginBottom: 4, padding: '4px 8px', background: 'rgba(var(--aw-accent-rgb),.10)', borderRadius: 4 }}>
          <Space size={4}>
            <LoadingOutlined aria-hidden="true" style={{ color: 'var(--aw-accent-text)', fontSize: 12 }} />
            <Text strong style={{ fontSize: 'var(--aw-fs-table)' }} data-testid="live-activity-current">
              {liveActivitySummary(currentAction) ?? ACTION_TYPE_LABELS[currentAction.actionType] ?? currentAction.actionType}
            </Text>
          </Space>
        </div>
      )}
      {lastUpdatedAt && (
        <Text type="secondary" style={{ fontSize: 'var(--aw-fs-micro)', display: 'block', marginBottom: 4 }} data-testid="live-activity-updated">
          {t('live.updated', { time: formatRelativeTime(lastUpdatedAt) })}
        </Text>
      )}
      {logOpen && <RuntimeLogDrawer key={dispatchId} dispatchId={dispatchId} onClose={() => setLogOpen(false)} />}
      {terminalOpen && <RuntimeLogDrawer key={`terminal-${dispatchId}`} dispatchId={dispatchId} terminal onClose={() => setTerminalOpen(false)} />}
      <Collapse
        ghost
        size="small"
        activeKey={expanded ? ['timeline'] : []}
        onChange={(keys) => setExpanded(Array.isArray(keys) ? keys.includes('timeline') : keys === 'timeline')}
        items={[{
          key: 'timeline',
          extra: <Space size={0}><Button size="small" type="text" icon={<AwStrokeIcon name="fullscreen" />} onClick={e => { e.stopPropagation(); setLogOpen(true); }}>{t('live.expand')}</Button><Button size="small" type="text" icon={<AwStrokeIcon name="code" />} onClick={e => { e.stopPropagation(); setTerminalOpen(true); }}>{t('runtimeLog.terminal')}</Button></Space>,
          forceRender: true,
          label: (
            <Text style={{ fontSize: 'var(--aw-fs-table)' }}>
              {t('live.recentActions', { count: actions.length, trimmed: truncated ? t('live.trimmed') : '' })}
            </Text>
          ),
          children: (
            <div data-testid="live-activity-timeline">
              {[...displayActions].reverse().map((action, i) => (
                <ActionItem key={action.eventId ?? `${action.seq}-${i}`} action={action} />
              ))}
            </div>
          ),
        }]}
        style={{ borderRadius: 4, background: 'var(--aw-raised)' }}
      />
    </div>
  );
}
