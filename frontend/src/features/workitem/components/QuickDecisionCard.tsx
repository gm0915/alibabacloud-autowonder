import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { Alert, Button, Input, Modal, Select, Spin, Tag, message } from 'antd';
import { ArrowRightOutlined, LoadingOutlined } from '@ant-design/icons';
import { useAuthStore } from '@/shared/auth/store';
import { apiClient } from '@/shared/api/client';
import { listAllAgents } from '@/features/agent/api';
import { ElicitationWizard } from '../clarification/cards/ElicitationWizard';
import './QuickDecisionCard.css';

interface Option {
  label: string;
  instruction: string;
  tradeoff: string;
  answer?: Record<string, unknown>;
  targetAgentId?: number;
  targetAgentName?: string;
  actor?: 'AGENT' | 'HUMAN';
}
interface Decision {
  id: number; revision: number; kind: 'INPUT' | 'HANDOFF' | 'APPROVAL' | 'PROGRESS'; state: string;
  question?: string; canAct: boolean; options: Option[]; receiver?: {id: number; name: string};
  schema?: {properties?: Record<string, {type?: string}>}; approvalContext?: {fingerprint?: string; evidenceRefs?: string[]};
}
interface Action { action: string; text?: string; option?: number; answer?: unknown; agentId?: number; humanOnly?: boolean }

const SUMMARY_PREFIX = /^(进展|卡点|决策|当前状态|异常信息|最近交付摘要|最新评论(?:（[^）]+）)?|Progress|Blocker|Decision)\s*[：:]\s*(.+)$/;
const TRADEOFF_PREFIX = /^(依据|取舍|Basis|Trade-?off)\s*[：:]\s*(.+)$/i;
const BLOCKER_KEY = /^(卡点|异常|Blocker)/;
const DECISION_KEY = /^(决策|Decision)/;

function parseSummaryLines(text: string): { label: string; body: string; toneClass: string }[] | null {
  const lines = text.split('\n').map(l => l.trim()).filter(Boolean);
  const parsed: { label: string; body: string; toneClass: string }[] = [];
  for (const line of lines) {
    const m = SUMMARY_PREFIX.exec(line);
    if (!m) return null;
    const toneClass = BLOCKER_KEY.test(m[1])
      ? 'aw-decision-summary-key aw-decision-summary-key-blocker'
      : DECISION_KEY.test(m[1])
        ? 'aw-decision-summary-key aw-decision-summary-key-decision'
        : 'aw-decision-summary-key aw-decision-summary-key-progress';
    parsed.push({ label: m[1], body: m[2], toneClass });
  }
  return parsed.length >= 2 ? parsed : null;
}

function parseTradeoffLines(text: string): { label: string; body: string }[] | null {
  const lines = text.split('\n').map(l => l.trim()).filter(Boolean);
  const parsed: { label: string; body: string }[] = [];
  for (const line of lines) {
    const m = TRADEOFF_PREFIX.exec(line);
    if (!m) return null;
    parsed.push({ label: m[1], body: m[2] });
  }
  return parsed.length >= 1 ? parsed : null;
}

function renderStructuredSummary(text: string) {
  const parsed = parseSummaryLines(text);
  if (parsed) {
    return <div className="aw-decision-summary">
      {parsed.map((item, idx) => <div key={idx} className="aw-decision-summary-row">
        <span className={item.toneClass}>{item.label}</span>
        <span className="aw-decision-summary-val">{item.body}</span>
      </div>)}
    </div>;
  }
  return <p className="aw-decision-question">{text}</p>;
}

function renderTradeoff(text: string) {
  const parsed = parseTradeoffLines(text);
  if (parsed) {
    return <div className="aw-decision-tradeoff-list">
      {parsed.map((item, idx) => <div key={idx} className="aw-decision-tradeoff-row">
        <strong className="aw-decision-tradeoff-key">{item.label}</strong>
        <span>{item.body}</span>
      </div>)}
    </div>;
  }
  return <p className="aw-decision-tradeoff">{text}</p>;
}

type TriggerPhase = 'ready' | 'preparing' | 'idle' | 'unavailable';

function resolveTriggerPhase(state: string | undefined, progress: boolean): TriggerPhase {
  if (state === 'READY') return 'ready';
  if (state === 'QUEUED' || state === 'GENERATING') return 'preparing';
  if (state === 'UNAVAILABLE') return 'unavailable';
  if (state === 'IDLE' || progress) return 'idle';
  return 'preparing';
}

function triggerClassName(phase: TriggerPhase): string {
  return `aw-decision-trigger aw-decision-trigger-${phase}`;
}

export function QuickDecisionCard({ id, title, progress = false }: { id: number | string; title: string; progress?: boolean }) {
  const { t, i18n } = useTranslation('workitem');
  const root = useRef<HTMLDivElement>(null);
  const [visible, setVisible] = useState(false);
  const [open, setOpen] = useState(false);
  useEffect(() => {
    if (!root.current || typeof IntersectionObserver === 'undefined') { setVisible(true); return; }
    const observer = new IntersectionObserver(([entry]) => setVisible(entry.isIntersecting), { rootMargin: '180px' });
    observer.observe(root.current);
    return () => observer.disconnect();
  }, []);
  const workspace = useAuthStore(s => s.currentWorkspace?.id);
  const user = useAuthStore(s => s.user?.id);
  const key = ['quick-decision', workspace, user, String(id), progress, i18n.resolvedLanguage] as const;
  const query = useQuery({
    queryKey: key, enabled: open || visible, retry: false,
    queryFn: async () => (await apiClient.post<Decision | null>(`/api/workitems/${id}/quick-decision/prepare`, undefined, {
      backgroundActivity: true,
      params: progress ? { progress: true } : undefined,
    })).data,
    refetchInterval: q => {
      const st = q.state.data?.state ?? '';
      if (!['QUEUED', 'GENERATING'].includes(st)) return false;
      if (open) return 2000;
      return visible ? 5000 : false;
    },
    staleTime: 5000,
  });

  const readOnly = query.data?.canAct === false;
  const phase = resolveTriggerPhase(query.data?.state, progress);
  const isReady = phase === 'ready';
  const isPreparing = phase === 'preparing';
  const primary = !readOnly && isReady;
  const triggerLabelKey = readOnly
    ? (isPreparing ? 'quickDecision.preparing' : progress ? 'quickDecision.viewProgress' : 'quickDecision.view')
    : isPreparing ? 'quickDecision.preparing'
      : progress ? 'quickDecision.progress' : 'quickDecision.open';
  const triggerTipKey = isReady
    ? (progress ? 'quickDecision.tipReadyProgress' : 'quickDecision.tipReadyDecision')
    : isPreparing ? 'quickDecision.tipPreparing'
      : phase === 'idle' ? 'quickDecision.tipIdleProgress' : 'quickDecision.tipUnavailable';
  const triggerIcon = isPreparing
    ? <LoadingOutlined spin aria-hidden="true" />
    : !readOnly && phase !== 'unavailable' ? <ArrowRightOutlined aria-hidden="true" /> : undefined;

  const modalReady = query.data && !(progress && query.data.state === 'IDLE');
  const optionCount = query.data?.options?.length ?? 0;
  const statusHint = isReady
    ? t(optionCount > 0 ? 'quickDecision.readyHintWithOptions' : 'quickDecision.readyHint', { count: optionCount })
    : isPreparing && query.data
      ? t('quickDecision.preparingHint')
      : null;

  return <div ref={root} className="aw-quick-decision" onClick={e => e.stopPropagation()}>
    {(progress || query.data !== null || open) && <div className="aw-decision-bar">
      <Button
        type={primary ? 'primary' : 'default'}
        size={readOnly ? 'small' : 'middle'}
        className={triggerClassName(phase)}
        data-decision-state={phase}
        title={t(triggerTipKey)}
        aria-haspopup="dialog"
        iconPosition={isPreparing ? 'start' : 'end'}
        icon={triggerIcon}
        onClick={() => {
          setOpen(true);
          if (query.isStale || query.data?.state === 'IDLE') void query.refetch();
        }}>
        {isReady && <span className="aw-decision-ready-dot" aria-hidden="true" />}
        {t(triggerLabelKey)}
      </Button>
      {statusHint && <span className={`aw-decision-status-hint aw-decision-status-hint-${phase}`}>
        {statusHint}
      </span>}
    </div>}
    <Modal open={open} onCancel={() => setOpen(false)} footer={null} width={620} centered
      className="aw-decision-modal" title={t(progress ? 'quickDecision.progressTitle' : 'quickDecision.dialogTitle', {id})}>
      {open && <>
        <h3 className="aw-decision-title">{title}</h3>
        {query.isError ? <Button onClick={() => void query.refetch()}>{t('quickDecision.reload')}</Button>
          : modalReady ? <DecisionActions key={`${workspace}-${user}-${query.data!.id}-${query.data!.revision}`}
            id={id} card={query.data!} onApplied={() => setOpen(false)} />
          : <div role="status">{t(query.data === null ? (progress ? 'quickDecision.noProgress' : 'quickDecision.noPending') : 'quickDecision.loading')}</div>}
      </>}
    </Modal>
  </div>;
}

function DecisionActions({ id, card, onApplied }: {id: number | string; card: Decision; onApplied: () => void}) {
  const { t } = useTranslation('workitem');
  const cache = useQueryClient();
  const workspace = useAuthStore(s => s.currentWorkspace?.id);
  const user = useAuthStore(s => s.user?.id);
  const [mode, setMode] = useState<'custom' | 'clarify' | null>(null);
  const [text, setText] = useState('');
  const [agentId, setAgentId] = useState<number>();
  const [ack, setAck] = useState(false);
  const progress = card.kind === 'PROGRESS';
  const needsReceiver = (card.kind === 'HANDOFF' || progress) && !card.receiver;
  const agents = useQuery({ queryKey: ['quick-decision-agents', workspace], enabled: needsReceiver && card.canAct,
    queryFn: () => listAllAgents({ status: 'ONLINE' }) });
  const submit = useMutation({
    mutationFn: ({ humanOnly: _, ...payload }: Action) => apiClient.post(`/api/workitems/${id}/quick-decision/act`, {
      id: card.id, revision: card.revision, agentId, ...payload,
    }),
    onSuccess: (_, a) => {
      if (a.action !== 'clarify') {
        setAck(true);
        void message.success(t(a.humanOnly ? 'quickDecision.humanRecorded' : progress ? 'quickDecision.progressSent' : 'quickDecision.sent', { id }));
        onApplied();
      }
      setMode(null);
      void cache.invalidateQueries({ queryKey: ['quick-decision', workspace, user, String(id)] });
      void cache.invalidateQueries({ queryKey: ['workitem', String(id)] });
      void cache.invalidateQueries({ queryKey: ['dispatch-requests', String(id)] });
      void cache.invalidateQueries({ queryKey: ['workitems'] });
    },
    onError: () => {
      void cache.invalidateQueries({ queryKey: ['quick-decision', workspace, user, String(id)] });
      if (progress) void cache.invalidateQueries({ queryKey: ['workitems'] });
    },
  });
  const busy = submit.isPending || ack || card.state === 'APPLIED';
  const disabled = !card.canAct || busy || (needsReceiver && !agentId);
  const toggle = (value: typeof mode) => { setMode(mode === value ? null : value); setText(''); };
  const fields = Object.values(card.schema?.properties ?? {});
  const structured = card.kind === 'INPUT' && (fields.length !== 1 || fields[0].type !== 'string');
  const approval = card.kind === 'APPROVAL';
  const waiting = card.state === 'QUEUED' || card.state === 'GENERATING';
  const unavailable = card.state === 'UNAVAILABLE';
  const ready = card.state === 'READY';
  const fallbackProgress = progress && !ready && card.options.length > 0;
  const allHumanReady = ready && card.options.length > 0 && card.options.every(o => o.actor === 'HUMAN');
  const question = card.question || t(progress ? 'quickDecision.progressQuestion' : approval ? 'quickDecision.approval' : 'quickDecision.heading');
  const separator = unavailable ? question.indexOf('\n') : -1;
  const customForm = mode === 'custom' && structured;
  const rank = [t('quickDecision.best'), t('quickDecision.second'), t('quickDecision.third')];

  const renderOption = (option: Option, i: number, isStandard: boolean) => {
    const isHuman = !isStandard && option.actor === 'HUMAN';
    const switchedAgent = !isStandard && !isHuman && option.targetAgentName && option.targetAgentName !== card.receiver?.name;
    const defaultAgent = !isStandard && !isHuman && !switchedAgent && card.receiver?.name;
    const optionDisabled = !card.canAct || busy || (!isHuman && needsReceiver && !agentId && !option.targetAgentId);
    const cardClass = `aw-decision-option${isStandard ? ' aw-decision-option-standard' : ''}${isHuman ? ' aw-decision-option-human' : ''}`;
    return <div key={`${i}-${option.label}`} className={cardClass}>
      <div className="aw-decision-option-head">
        <Button type={!isStandard && !isHuman && i === 0 ? 'primary' : 'default'} ghost={!isStandard && !isHuman && i === 0}
          disabled={optionDisabled}
          onClick={() => submit.mutate({action: isStandard ? 'standard' : 'option', option: i, humanOnly: isHuman})}>
          {t('quickDecision.option', {rank: rank[i], label: option.label})}
        </Button>
        {isHuman && <Tag color="orange" className="aw-decision-actor">{t('quickDecision.humanActionTag')}</Tag>}
        {switchedAgent && <Tag color="purple" className="aw-decision-actor">{t('quickDecision.routeTo', {name: option.targetAgentName})}</Tag>}
        {defaultAgent && <Tag color="blue" className="aw-decision-actor">{t('quickDecision.agentActionTag', {name: card.receiver!.name})}</Tag>}
      </div>
      {!isStandard && option.tradeoff && renderTradeoff(option.tradeoff)}
      <details>
        <summary>{t(isStandard ? 'quickDecision.why' : isHuman ? 'quickDecision.viewHumanNote' : 'quickDecision.viewInstruction')}</summary>
        <div className="aw-decision-detail-body">
          <div className="aw-decision-instruction">{option.instruction}</div>
          {isStandard && option.tradeoff && <div className="aw-decision-tradeoff">{option.tradeoff}</div>}
        </div>
      </details>
    </div>;
  };

  return <section className="aw-decision-content" aria-label={t('quickDecision.heading')} aria-busy={submit.isPending}>
    {separator >= 0
      ? <>
          <p className="aw-decision-question">{question.slice(0, separator)}</p>
          <details><summary>{t('quickDecision.context')}</summary>
            {renderStructuredSummary(question.slice(separator + 1))}
          </details>
        </>
      : renderStructuredSummary(question)}
    {card.receiver && !allHumanReady && <small>{t('quickDecision.receiver', {name: card.receiver.name})}</small>}
    {approval && card.approvalContext?.fingerprint && <details><summary>{t('quickDecision.approvalVersion')}</summary>
      <code>{card.approvalContext.fingerprint}</code>{card.approvalContext.evidenceRefs?.map(ref => <div key={ref}>{ref}</div>)}</details>}
    {needsReceiver && card.canAct && <Select aria-label={t('quickDecision.chooseAgent')} placeholder={t('quickDecision.chooseAgent')}
      value={agentId} onChange={setAgentId} showSearch optionFilterProp="label"
      options={(agents.data ?? []).map(a => ({ value: a.id, label: a.name }))} />}
    {busy && !submit.isPending ? <small role="status">{t('quickDecision.received')}</small> : <>
      {waiting && <div className="aw-decision-generating" role="status">
        <Spin size="small" />
        <span>{t(progress ? 'quickDecision.progressGenerating' : 'quickDecision.generating')}</span>
      </div>}
      {unavailable && !progress && separator < 0 && <small>{t('quickDecision.unavailable')}</small>}
      {!approval && !fallbackProgress && card.options.map((option, i) => renderOption(option, i, false))}
      {!approval && fallbackProgress && <details className="aw-decision-fallback" open={unavailable}>
        <summary>{t(unavailable ? 'quickDecision.standardAvailable' : 'quickDecision.fallbackToggle')}</summary>
        <div className="aw-decision-fallback-list">
          {card.options.map((option, i) => renderOption(option, i, true))}
        </div>
      </details>}
      {approval && <Button disabled={disabled} onClick={() => submit.mutate({action:'approve'})}>{t('quickDecision.approve')}</Button>}
      {card.canAct ? <>
        <div className="aw-decision-actions">
          <Button size="small" type="link" disabled={busy} onClick={() => submit.mutate({action:'clarify'})}>{t('quickDecision.clarify')}</Button>
          <Button size="small" type="link" disabled={busy} onClick={() => toggle('clarify')}>{t('quickDecision.followup')}</Button>
          <Button size="small" type="link" disabled={busy} onClick={() => toggle('custom')}>{t(approval ? 'quickDecision.requestChanges' : 'quickDecision.custom')}</Button>
        </div>
        {mode && <div className="aw-decision-input">
          <Input.TextArea autoSize={{minRows:1,maxRows:5}} aria-label={t(mode === 'clarify' ? 'quickDecision.ask' : 'quickDecision.instruction')}
            placeholder={t(mode === 'clarify' ? 'quickDecision.ask' : 'quickDecision.instruction')} maxLength={mode === 'clarify' ? 2000 : 4000}
            value={text} onChange={e => setText(e.target.value)} />
          {customForm ? <ElicitationWizard requestId={String(card.id)} schema={card.schema} submitting={disabled}
            onReply={answer => { if (answer.action === 'accept') submit.mutate({action:'custom',text: text || undefined,answer:answer.content}); else setMode(null); }} />
            : <Button size="small" loading={submit.isPending}
              disabled={mode === 'clarify' ? busy : disabled || !text.trim()}
              onClick={() => submit.mutate({action: mode === 'clarify' ? 'clarify' : approval ? 'reject' : 'custom', text})}>
              {t(mode === 'clarify' ? 'quickDecision.sendAsk' : approval ? 'quickDecision.reject' : 'quickDecision.sendCustom')}
            </Button>}
        </div>}
      </> : <small>{t('quickDecision.readOnly')}</small>}
      {submit.isError && <Alert type="error" message={submit.error.message || t('quickDecision.failed')} />}
    </>}
  </section>;
}
