import { useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import {
  Alert,
  Button,
  Empty,
  Input,
  Space,
  Spin,
  Tabs,
  Tag,
  Tooltip,
  message,
} from 'antd';
import { useAuthStore } from '@/shared/auth/store';
import { formatDateTime } from '@/shared/i18n/format';
import { ApiError } from '@/shared/types/common';
import {
  applyAutopilotOption,
  getAutopilotSnapshot,
  markAutopilotHumanResolved,
  pinAutopilotWorkitem,
  prepareAutopilotCard,
  recheckAutopilotDecisions,
  resetAutopilotGuard,
  sendAutopilotCustomInstruct,
  setAutopilotMute,
  startAutopilotWorkitem,
  updateAutopilotConfig,
} from './api';
import { DecisionDrawer } from './DecisionDrawer';
import { ScopeConfigModal } from './ScopeConfigModal';
import { SettingsModal } from './SettingsModal';
import type {
  AutopilotSnapshotVO,
  ExecutorSlotVO,
  ScopeConfig,
  UpdateAutopilotConfigRequest,
  WorkitemEntryVO,
} from './types';
import './AutopilotPage.css';

type QueueTab = 'human' | 'auto' | 'new' | 'pending' | 'muted' | 'all';

function isExecutorOnline(exec: ExecutorSlotVO): boolean {
  return exec.status === 'ONLINE';
}

function isHumanQueue(w: WorkitemEntryVO): boolean {
  return w.classification === 'HUMAN_DECISION'
    || w.classification === 'HUMAN_ACTION'
    || w.classification === 'CIRCUIT_BROKEN';
}

function isPendingQueue(w: WorkitemEntryVO): boolean {
  return w.classification === 'IDLE_NEEDS_GEN'
    || w.classification === 'GENERATING'
    || w.classification === 'UNAVAILABLE';
}

function classificationTagColor(cls: string): string {
  switch (cls) {
    case 'AUTO_READY':
      return 'green';
    case 'NEW_UNSTARTED':
      return 'cyan';
    case 'HUMAN_DECISION':
      return 'gold';
    case 'HUMAN_ACTION':
      return 'volcano';
    case 'RUNNING':
      return 'processing';
    case 'CIRCUIT_BROKEN':
      return 'red';
    default:
      return 'default';
  }
}

export function AutopilotPage() {
  const { t } = useTranslation('autopilot');
  const currentWorkspaceId = useAuthStore((s) => s.currentWorkspace?.id ?? null);
  const accessLevel = useAuthStore((s) => s.accessLevel);
  const readOnlyDomains = useAuthStore((s) => s.readOnlyDomains);
  const canManage = (accessLevel === 'ADMIN' || accessLevel === 'READ_WRITE')
    && !readOnlyDomains.includes('DISPATCH');

  const [snapshot, setSnapshot] = useState<AutopilotSnapshotVO | null>(null);
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState(false);
  const [activeTab, setActiveTab] = useState<QueueTab>('human');
  const [searchText, setSearchText] = useState('');
  const [selectedId, setSelectedId] = useState<number | null>(null);
  const [showOfflineExecutors, setShowOfflineExecutors] = useState(false);
  const [scopeOpen, setScopeOpen] = useState(false);
  const [settingsOpen, setSettingsOpen] = useState(false);

  const loadSnapshot = useCallback(async (background = false) => {
    try {
      const data = await getAutopilotSnapshot(background);
      setSnapshot(data);
    } catch {
      if (!background) {
        message.error(t('messages.loadFailed'));
      }
    } finally {
      setLoading(false);
    }
  }, [t]);

  useEffect(() => {
    setSelectedId(null);
    setLoading(true);
    void loadSnapshot(false);
    const timer = window.setInterval(() => {
      void loadSnapshot(true);
    }, 15000);
    return () => window.clearInterval(timer);
  }, [loadSnapshot, currentWorkspaceId]);

  const runMutation = useCallback(async (action: () => Promise<AutopilotSnapshotVO>, okMsg?: string) => {
    setBusy(true);
    try {
      const next = await action();
      setSnapshot(next);
      if (okMsg) {
        message.success(okMsg);
      }
    } catch (err) {
      const detail = err instanceof ApiError && err.code !== '10000' && err.message.trim()
        ? err.message.trim()
        : '';
      message.error(detail || t('messages.actionFailed'));
    } finally {
      setBusy(false);
    }
  }, [t]);

  const handleConfigPatch = (patch: UpdateAutopilotConfigRequest) => {
    void runMutation(() => updateAutopilotConfig(patch), t('messages.configSaved'));
  };

  const handleToggleExecutorMonitor = (exec: ExecutorSlotVO) => {
    if (!snapshot || exec.platformDecisionOnly) return;
    const set = new Set(snapshot.config.monitoredExecutorIds);
    const startSet = new Set(snapshot.config.autoStartNewExecutorIds);
    if (set.has(exec.id)) {
      set.delete(exec.id);
      startSet.delete(exec.id);
    } else {
      set.add(exec.id);
    }
    handleConfigPatch({
      monitoredExecutorIds: Array.from(set),
      autoStartNewExecutorIds: Array.from(startSet),
    });
  };

  const handleToggleAutoStartNew = (exec: ExecutorSlotVO) => {
    if (!snapshot || exec.platformDecisionOnly) return;
    const monitored = new Set(snapshot.config.monitoredExecutorIds);
    const startSet = new Set(snapshot.config.autoStartNewExecutorIds);
    if (startSet.has(exec.id)) {
      startSet.delete(exec.id);
    } else {
      monitored.add(exec.id);
      startSet.add(exec.id);
    }
    handleConfigPatch({
      monitoredExecutorIds: Array.from(monitored),
      autoStartNewExecutorIds: Array.from(startSet),
    });
  };

  const queues = useMemo(() => {
    const items = snapshot?.workitems ?? [];
    const human = items.filter(isHumanQueue);
    const auto = items.filter((w) => w.classification === 'AUTO_READY');
    const newItems = items.filter((w) => w.classification === 'NEW_UNSTARTED');
    const pending = items.filter(isPendingQueue);
    const muted = items.filter((w) => w.classification === 'MUTED');
    return { human, auto, new: newItems, pending, muted, all: items };
  }, [snapshot]);

  const filteredItems = useMemo(() => {
    const list = queues[activeTab] ?? [];
    const q = searchText.trim().replace(/^#/, '').toLowerCase();
    if (!q) return list;
    return list.filter((w) =>
      String(w.id).includes(q)
      || w.title.toLowerCase().includes(q)
      || (w.assigneeName ?? '').toLowerCase().includes(q)
      || (w.recommendedOptionLabel ?? '').toLowerCase().includes(q)
      || (w.blockReason ?? '').toLowerCase().includes(q),
    );
  }, [queues, activeTab, searchText]);

  const selectedItem = useMemo(() => {
    if (!snapshot || selectedId == null) return null;
    return snapshot.workitems.find((w) => w.id === selectedId) ?? null;
  }, [snapshot, selectedId]);

  if (loading && !snapshot) {
    return (
      <div className="aw-autopilot-page" style={{ alignItems: 'center', paddingTop: 80 }}>
        <Spin size="large" />
      </div>
    );
  }

  if (!snapshot) {
    return (
      <div className="aw-autopilot-page">
        <Empty description={t('messages.loadFailed')} />
      </div>
    );
  }

  const { config, stats, scopeStats } = snapshot;
  const onlineExecutors = snapshot.executors.filter((e) => e.status === 'ONLINE');
  const offlineExecutors = snapshot.executors.filter((e) => e.status !== 'ONLINE');
  const visibleExecutors = showOfflineExecutors ? snapshot.executors : onlineExecutors;

  const scopeButtonLabel = !scopeStats.active
    ? `${t('controls.scopeButton')}: ${t('controls.scopeAll')}`
    : scopeStats.mode === 'STRICT'
      ? t('controls.scopeStrict', { count: scopeStats.inScopeCount })
      : t('controls.scopePriority', { count: scopeStats.inScopeCount });
  const showRecheckDecisions = activeTab === 'human' && canManage && stats.humanDecision > 0;

  return (
    <div className="aw-autopilot-page">
      <div className="aw-autopilot-header">
        <div>
          <h1 className="aw-autopilot-title">{t('page.title')}</h1>
          <p className="aw-autopilot-subtitle">{t('page.subtitle')}</p>
        </div>
        <div className="aw-autopilot-actions">
          <Button
            type={config.enabled ? 'primary' : 'default'}
            disabled={!canManage}
            loading={busy}
            onClick={() => handleConfigPatch({ enabled: !config.enabled })}
          >
            {config.enabled ? t('controls.running') : t('controls.enable')}
          </Button>
          <Button
            disabled={!canManage}
            onClick={() => setScopeOpen(true)}
          >
            {scopeButtonLabel}
          </Button>
          <Button
            loading={busy}
            onClick={() => void loadSnapshot(false)}
          >
            {t('controls.syncNow')}
          </Button>
          <Button
            disabled={!canManage}
            onClick={() => setSettingsOpen(true)}
          >
            {t('controls.settings')}
          </Button>
        </div>
      </div>

      {!canManage && (
        <Alert type="info" showIcon message={t('page.readOnlyHint')} />
      )}

      <div className="aw-autopilot-kpis">
        <div className="aw-autopilot-kpi-card">
          <span className="aw-autopilot-kpi-label">{t('kpi.idleSlots')}</span>
          <span className={`aw-autopilot-kpi-value${stats.idleSlots > 0 ? ' accent-green' : ''}`}>
            {stats.idleSlots}
          </span>
          <span className="aw-autopilot-kpi-sub">
            {t('kpi.slotsDetail', { idle: stats.idleSlots, total: stats.totalSlots, used: stats.usedSlots })}
          </span>
          <span className="aw-autopilot-kpi-sub">
            {t('kpi.lastSync', { time: formatDateTime(snapshot.syncedAt) })}
          </span>
        </div>

        <div className="aw-autopilot-kpi-card">
          <span className="aw-autopilot-kpi-label">{t('kpi.autoQueue')}</span>
          <span className="aw-autopilot-kpi-value accent-green">
            {t('kpi.autoCount', { auto: stats.autoReady, newCount: stats.newUnstarted })}
          </span>
          <span className="aw-autopilot-kpi-sub">{t('kpi.autoQueueSub')}</span>
        </div>

        <div className="aw-autopilot-kpi-card">
          <span className="aw-autopilot-kpi-label">{t('kpi.humanQueue')}</span>
          <span className="aw-autopilot-kpi-value accent-amber">
            {stats.humanDecision + stats.humanAction + stats.circuitBroken}
          </span>
          <span className="aw-autopilot-kpi-sub">
            {t('kpi.humanQueueSub', { decision: stats.humanDecision, action: stats.humanAction })}
          </span>
        </div>

        <div className="aw-autopilot-kpi-card">
          <span className="aw-autopilot-kpi-label">{t('kpi.runtimeQueue')}</span>
          <span className="aw-autopilot-kpi-value">{stats.runningInScope}</span>
          <span className="aw-autopilot-kpi-sub">
            {t('kpi.runtimeQueueSub', {
              running: stats.runningInScope,
              pending: stats.idleNeedsGen + stats.generating + stats.unavailable,
              muted: stats.muted,
            })}
          </span>
          <span className="aw-autopilot-kpi-sub">
            {t('kpi.workspaceRunning', {
              total: stats.workspaceRunning,
              outOfScope: stats.runningOutOfScope,
              muted: stats.runningMuted,
            })}
          </span>
        </div>
      </div>

      <section className="aw-autopilot-section">
        <div className="aw-autopilot-section-head">
          <h2 className="aw-autopilot-section-title">
            <span>{t('executors.title')}</span>
            <Tag>{t('executors.summary', { online: stats.onlineExecutors, monitored: stats.monitoredExecutors })}</Tag>
          </h2>
          {offlineExecutors.length > 0 && (
            <Button
              type="link"
              size="small"
              onClick={() => setShowOfflineExecutors((v) => !v)}
            >
              {showOfflineExecutors
                ? t('executors.hideOffline')
                : t('executors.showOffline', { count: offlineExecutors.length })}
            </Button>
          )}
        </div>

        {visibleExecutors.length === 0 ? (
          <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('executors.empty')} />
        ) : (
          <div className="aw-autopilot-executor-grid">
            {visibleExecutors.map((exec) => {
              const online = isExecutorOnline(exec);
              const full = online && exec.idleSlots === 0;
              return (
                <div
                  key={exec.id}
                  className={`aw-autopilot-exec-card${exec.monitored ? ' is-monitored' : ''}${online ? '' : ' is-offline'}`}
                >
                  <div className="aw-autopilot-exec-top">
                    <div className="aw-autopilot-exec-name">
                      <span className={`aw-autopilot-dot${online ? (full ? ' full' : ' online') : ''}`} />
                      <span>{exec.name}</span>
                    </div>
                    <Space size={4}>
                      {exec.platformDecisionOnly ? (
                        <Tag color="purple">{t('executors.platformOnly')}</Tag>
                      ) : (
                        <>
                          <Button
                            size="small"
                            type={exec.autoStartNew ? 'primary' : 'default'}
                            ghost={exec.autoStartNew}
                            disabled={!canManage || busy}
                            onClick={() => handleToggleAutoStartNew(exec)}
                          >
                            {exec.autoStartNew ? t('executors.autoStartOn') : t('executors.autoStartOff')}
                          </Button>
                          <Button
                            size="small"
                            type={exec.monitored ? 'primary' : 'default'}
                            disabled={!canManage || busy}
                            onClick={() => handleToggleExecutorMonitor(exec)}
                          >
                            {exec.monitored ? t('executors.monitored') : t('executors.unmonitored')}
                          </Button>
                        </>
                      )}
                    </Space>
                  </div>

                  <div className="aw-autopilot-exec-meta">
                    {exec.agentName && <Tag>{exec.agentName}</Tag>}
                    {(exec.modelName || exec.model) && <Tag>{exec.modelName || exec.model}</Tag>}
                    {exec.squadNames.map((sq) => (
                      <Tag key={sq}>{sq}</Tag>
                    ))}
                  </div>

                  <div className="aw-autopilot-slot-bar">
                    <div className="aw-autopilot-item-head" style={{ fontSize: 12 }}>
                      <span>
                        {t('executors.slotUsage', {
                          used: exec.activeDispatches,
                          max: exec.maxConcurrentDispatches,
                        })}
                      </span>
                      <span>
                        {!online
                          ? t('executors.offline')
                          : full
                            ? t('executors.full')
                            : t('executors.idleCount', { count: exec.idleSlots })}
                      </span>
                    </div>
                    <div className="aw-autopilot-slot-cells">
                      {Array.from({ length: Math.max(1, exec.maxConcurrentDispatches) }).map((_, idx) => (
                        <span
                          key={idx}
                          className={`aw-autopilot-slot-cell${
                            !online ? ' offline' : idx < exec.activeDispatches ? ' used' : ''
                          }`}
                        />
                      ))}
                    </div>
                  </div>

                  <div className="aw-autopilot-exec-meta" style={{ justifyContent: 'space-between' }}>
                    <span>{exec.hostname ?? ''}</span>
                    {exec.runningWorkitemIds.length > 0 && (
                      <span>
                        {t('executors.runningItems', {
                          items: exec.runningWorkitemIds.map((id) => `#${id}`).join(', '),
                        })}
                      </span>
                    )}
                  </div>
                </div>
              );
            })}
          </div>
        )}
      </section>

      <div className="aw-autopilot-main-split">
        <section className="aw-autopilot-section">
          <Tabs
            activeKey={activeTab}
            onChange={(key) => setActiveTab(key as QueueTab)}
            items={[
              { key: 'human', label: t('tabs.human', { count: queues.human.length }) },
              { key: 'auto', label: t('tabs.auto', { count: queues.auto.length }) },
              { key: 'new', label: t('tabs.new', { count: queues.new.length }) },
              { key: 'pending', label: t('tabs.pending', { count: queues.pending.length }) },
              { key: 'muted', label: t('tabs.muted', { count: queues.muted.length }) },
              { key: 'all', label: t('tabs.all', { count: queues.all.length }) },
            ]}
          />

          <div style={{ display: 'flex', gap: 8, marginBottom: 12 }}>
            <Input.Search
              allowClear
              value={searchText}
              onChange={(e) => setSearchText(e.target.value)}
              placeholder={t('queue.searchPlaceholder')}
              style={{ flex: 1 }}
            />
            {showRecheckDecisions && (
              <Tooltip title={t('queue.recheckDecisionsTooltip')}>
                <Button
                  loading={busy}
                  onClick={() =>
                    void runMutation(
                      () => recheckAutopilotDecisions(30),
                      t('messages.recheckTriggered'),
                    )
                  }
                >
                  {t('queue.recheckDecisions', { count: stats.humanDecision })}
                </Button>
              </Tooltip>
            )}
          </div>

          {filteredItems.length === 0 ? (
            <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('queue.empty')} />
          ) : (
            <div className="aw-autopilot-queue-list">
              {filteredItems.map((item) => (
                <div
                  key={item.id}
                  role="button"
                  tabIndex={0}
                  className={`aw-autopilot-item${selectedId === item.id ? ' is-selected' : ''}`}
                  onClick={() => setSelectedId(item.id)}
                  onKeyDown={(e) => {
                    if (e.key === 'Enter' || e.key === ' ') {
                      e.preventDefault();
                      setSelectedId(item.id);
                    }
                  }}
                >
                  <div className="aw-autopilot-item-head">
                    <div className="aw-autopilot-item-tags">
                      <span className="aw-autopilot-item-id">{t('queue.workitemKey', { id: item.id })}</span>
                      <Tag color={classificationTagColor(item.classification)}>
                        {t(`classification.${item.classification}`)}
                      </Tag>
                      {item.card?.kind && <Tag>{item.card.kind}</Tag>}
                      {item.pinned && <Tag color="blue">{t('queue.pinned')}</Tag>}
                      {scopeStats.active && item.inScope && <Tag color="green">{t('queue.inScope')}</Tag>}
                      {!item.inScope && <Tag>{t('queue.outOfScope')}</Tag>}
                    </div>
                    <Space size={4} onClick={(e) => e.stopPropagation()}>
                      {canManage && (
                        <Tooltip title={item.pinned ? t('queue.unpinTooltip') : t('queue.pinTooltip')}>
                          <Button
                            size="small"
                            type={item.pinned ? 'primary' : 'text'}
                            onClick={() =>
                              void runMutation(
                                () => pinAutopilotWorkitem(item.id, !item.pinned),
                                t('messages.pinUpdated'),
                              )
                            }
                          >
                            {item.pinned ? t('queue.unpinAction') : t('queue.pinAction')}
                          </Button>
                        </Tooltip>
                      )}
                      {canManage && (
                        <Tooltip title={item.guard.muted ? t('queue.unmuteTooltip') : t('queue.muteTooltip')}>
                          <Button
                            size="small"
                            type="text"
                            onClick={() =>
                              void runMutation(
                                () => setAutopilotMute(item.id, !item.guard.muted),
                                item.guard.muted
                                  ? t('messages.unmuted', { id: item.id })
                                  : t('messages.muted', { id: item.id }),
                              )
                            }
                          >
                            {item.guard.muted ? t('drawer.unmute') : t('drawer.mute')}
                          </Button>
                        </Tooltip>
                      )}
                      <Link to={`/workitems/${item.id}`} aria-label={t('queue.openDetail')}>
                        <Button size="small" type="link">
                          {t('queue.openShort')}
                        </Button>
                      </Link>
                    </Space>
                  </div>

                  <div className="aw-autopilot-item-title">{item.title}</div>

                  {item.recommendedOptionLabel && (
                    <div className="aw-autopilot-item-rec">
                      {t('queue.recommendedLine', { label: item.recommendedOptionLabel })}
                    </div>
                  )}

                  {item.blockReason && (
                    <div className="aw-autopilot-item-reason">
                      {t('queue.reasonLine', { reason: item.blockReason })}
                    </div>
                  )}

                  <div className="aw-autopilot-item-foot">
                    {item.statusName && <span>{t('queue.statusPrefix', { status: item.statusName })}</span>}
                    <span>
                      {t('queue.assigneePrefix', {
                        name: item.assigneeName || t('queue.unassigned'),
                      })}
                    </span>
                    {item.targetAgentName && (
                      <span>{t('queue.targetPrefix', { name: item.targetAgentName })}</span>
                    )}
                  </div>
                </div>
              ))}
            </div>
          )}
        </section>

        <DecisionDrawer
          item={selectedItem}
          agents={snapshot.agents}
          canManage={canManage}
          busy={busy}
          onApplyOption={(workitemId, payload) =>
            void runMutation(() => applyAutopilotOption(workitemId, payload), t('messages.optionApplied'))
          }
          onHumanResolved={(workitemId, payload) =>
            void runMutation(() => markAutopilotHumanResolved(workitemId, payload), t('messages.humanResolved'))
          }
          onCustomInstruct={(workitemId, payload) =>
            void runMutation(() => sendAutopilotCustomInstruct(workitemId, payload), t('messages.customSent'))
          }
          onStartNew={(workitemId) =>
            void runMutation(() => startAutopilotWorkitem(workitemId), t('messages.startedNew'))
          }
          onPrepareCard={(workitemId, refresh) =>
            void runMutation(() => prepareAutopilotCard(workitemId, refresh), t('messages.prepareTriggered'))
          }
          onMute={(workitemId, muted) =>
            void runMutation(
              () => setAutopilotMute(workitemId, muted),
              muted ? t('messages.muted', { id: workitemId }) : t('messages.unmuted', { id: workitemId }),
            )
          }
          onResetGuard={(workitemId) =>
            void runMutation(
              () => resetAutopilotGuard(workitemId),
              t('messages.guardReset', { id: workitemId }),
            )
          }
        />
      </div>

      <section className="aw-autopilot-section">
        <div className="aw-autopilot-section-head">
          <h2 className="aw-autopilot-section-title">
            <span>{t('audit.title')}</span>
            <Tag>{t('audit.count', { count: snapshot.auditLogs.length })}</Tag>
          </h2>
        </div>
        {snapshot.auditLogs.length === 0 ? (
          <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('audit.empty')} />
        ) : (
          <div className="aw-autopilot-audit-list">
            {snapshot.auditLogs.map((ev) => (
              <div key={ev.id} className="aw-autopilot-audit-row">
                <span className="aw-autopilot-audit-time">{formatDateTime(ev.createdAt)}</span>
                <Tag>{ev.eventType}</Tag>
                <span>{ev.summary}</span>
              </div>
            ))}
          </div>
        )}
      </section>

      <ScopeConfigModal
        open={scopeOpen}
        scope={config.scope}
        workitems={snapshot.workitems}
        saving={busy}
        onCancel={() => setScopeOpen(false)}
        onSave={(nextScope: ScopeConfig) => {
          setScopeOpen(false);
          handleConfigPatch({ scope: nextScope });
        }}
      />

      <SettingsModal
        open={settingsOpen}
        config={config}
        saving={busy}
        onCancel={() => setSettingsOpen(false)}
        onSave={(patch) => {
          setSettingsOpen(false);
          handleConfigPatch(patch);
        }}
      />
    </div>
  );
}
