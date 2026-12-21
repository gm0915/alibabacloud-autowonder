import { useEffect, useRef, useState } from 'react';
import { Alert, Button, Input, Modal, Popconfirm, Result, Space, Spin, Steps, Tag, message } from 'antd';
import { ArrowUpOutlined, CloseOutlined, ExportOutlined, PlusOutlined, TeamOutlined } from '@ant-design/icons';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { useAccessCommand } from '@/shared/auth/useAccessCommand';
import { completeInitialPlan, getInitialPlan, getSquad } from './api';
import type { InitialPlan, PlanEdge, PlanReceipt, PlanRole } from './api';
import { assignRoleCodes, buildPlanPreview, HANDOFF_STEP_NAME, handoffLine, handoffTextFor } from './handoff';
import './SquadPlanning.css';

interface Props {
  id: number;
  scope: string;
  onExit: () => void;
}
type Position = { x: number; y: number };
type DraftRole = PlanRole & Position;
type Draft = { roles: DraftRole[]; edges: PlanEdge[] };
type Selection = { type: 'role' | 'edge'; index: number };
const empty = (): Draft => ({ roles: [], edges: [] });
const storageKey = (scope: string) => 'squad-plan:' + scope;

function loadDraft(scope: string): Draft {
  try {
    const stored = JSON.parse(sessionStorage.getItem(storageKey(scope)) || 'null');
    if (stored && Array.isArray(stored.roles) && Array.isArray(stored.edges)
      && stored.roles.every((role: DraftRole) => typeof role.name === 'string' && typeof role.duty === 'string'
        && Array.isArray(role.steps) && role.steps.every(step => typeof step === 'string')
        && Number.isFinite(role.x) && Number.isFinite(role.y))
      && stored.edges.every((edge: PlanEdge) => stored.roles[edge.from] && stored.roles[edge.to]
        && typeof edge.note === 'string')) return stored;
  } catch { /* The editor also works without browser storage. */ }
  return empty();
}

function position(index: number, width: number): Position {
  const columns = Math.max(1, Math.min(3, Math.floor((width + 44) / 262)));
  const start = Math.max(24, (width - columns * 262 + 82) / 2);
  return { x: start + (index % columns) * 262, y: 74 + Math.floor(index / columns) * 222 };
}

function connector(a: Position, b: Position) {
  const x = a.x + 90, y = a.y + 68, u = b.x + 90, v = b.y + 68;
  if (Math.abs(v - y) > Math.abs(u - x) * 0.8) {
    const direction = Math.sign(v - y);
    const mid = (v + y) / 2;
    const start = x + 24 * direction, end = u + 24 * direction;
    return { path: `M${start} ${y + 68 * direction} C${start} ${mid},${end} ${mid},${end} ${v - 68 * direction}`,
      left: (start + end) / 2, top: mid };
  }
  if (u < x || u - x > 400) {
    const bend = u < x ? 1 : -1;
    const start = y + 68 * bend, end = v + 68 * bend;
    return { path: `M${x} ${start} C${x} ${start + 72 * bend},${u} ${end + 72 * bend},${u} ${end}`,
      left: (x + u) / 2, top: (start + end) / 2 + 54 * bend };
  }
  const mid = (x + u) / 2;
  return { path: `M${x + 90} ${y} C${mid} ${y},${mid} ${v},${u - 90} ${v}`,
    left: mid, top: (y + v) / 2 - 17 };
}

function PlanSummary({ plan, squadName, receipt, preview = false }: {
  plan: InitialPlan; squadName: string; receipt?: PlanReceipt; preview?: boolean;
}) {
  const { t } = useTranslation('squad', { keyPrefix: 'plan' });
  const previews = buildPlanPreview(plan, squadName);
  return <>
    {plan.roles.map((role, index) => {
      const created = receipt?.created[index];
      const computed = previews[index];
      const roleCode = created ? (created.roleCode || computed.roleCode) : computed.roleCode;
      const handoffText = created ? (created.handoffText ?? null) : computed.handoffText;
      const handoffStepName = created ? (created.handoffStepName ?? null) : computed.handoffStepName;
      const steps = role.steps.map(step => step.trim()).filter(Boolean);
      const autoStep = created ? Boolean(created.handoffText) && !steps.length : computed.autoHandoffStep;
      return <div className="sp-summary" key={index}>
        <div className="sp-summary-head">
          <strong>{role.name}</strong>
          <Tag className="sp-code-tag">{roleCode}</Tag>
          {preview && <Tag>{t('previewTag')}</Tag>}
        </div>
        <div>{role.duty}</div>
        <p className="steps-line">{steps.length ? steps.join(t('arrow'))
          : handoffText !== null ? t('handoffStepAuto') : t('noSteps')}</p>
        {handoffText !== null
          ? <div className="handoff-card">
              <div className="hc-title">
                <span>{preview ? t('handoffPreview') : t('handoffWritten')}</span>
                <Tag>{autoStep ? t('handoffStepAuto')
                  : t('handoffLastStep', { name: handoffStepName || steps[steps.length - 1] || HANDOFF_STEP_NAME })}</Tag>
              </div>
              <div className="hc-text">{handoffText}</div>
            </div>
          : <div className="handoff-card none"><div className="hc-title"><span>{t('handoffNone')}</span></div></div>}
        {created && <Space wrap>
          <Link to={`/agents/${created.agentId}/edit`}>{t('edit')}</Link>
          {created.sdlcId && <Link to={`/sdlcs/${created.sdlcId}`}>{t('editSteps')}</Link>}
        </Space>}
      </div>;
    })}
    {plan.edges.length > 0 && <>
      <strong>{t('notes')}</strong>
      {plan.edges.map(({ from, to, note }, index) =>
        <div className="sp-note" key={index}>{plan.roles[from].name}{t('arrow')}{plan.roles[to].name}{note && t('separator') + note}</div>)}
      <p className="squad-planning-hint">{t('hint')}</p>
    </>}
  </>;
}

export function SquadPlanning({ id, scope, onExit }: Props) {
  const { t } = useTranslation('squad', { keyPrefix: 'plan' });
  const client = useQueryClient();
  const queryKey = ['initial-plan', scope];
  const query = useQuery({
    queryKey, retry: false, gcTime: 0,
    queryFn: async () => {
      const receipt = await getInitialPlan(id);
      const squad = await getSquad(id);
      return { squad, receipt };
    },
  });
  const save = useMutation({
    mutationFn: (plan: InitialPlan) => completeInitialPlan(id, plan),
    onSuccess: async receipt => {
      await client.cancelQueries({ queryKey });
      try { sessionStorage.removeItem(storageKey(scope)); } catch { /* Optional storage. */ }
      client.setQueryData(queryKey, { squad: query.data!.squad, receipt });
      for (const key of ['squads', 'agents', 'agents-for-squad', 'sdlcs', 'squad-detail', 'squad-members', 'squad-detail-members']) {
        void client.invalidateQueries({ queryKey: [key] });
      }
    },
    onError: () => { void query.refetch(); },
  });
  if (query.isPending) return <Spin />;
  if (query.isError) return <Result status="warning" title={t('closed')} extra={<Space>
    <Button onClick={() => void query.refetch()}>{t('retry')}</Button>
    <Button onClick={onExit}>{t('back')}</Button>
  </Space>} />;
  const { squad, receipt } = query.data;
  const open = receipt.status === 'OPEN';
  const skipped = receipt.status === 'SKIPPED';
  const exportPlan = () => {
    const file = new Blob([JSON.stringify({ squadId: id, squadName: squad.name, description: squad.description, ...receipt }, null, 2)], { type: 'application/json' });
    const link = document.createElement('a');
    link.href = URL.createObjectURL(file);
    link.download = `squad-${id}.json`;
    link.click();
    setTimeout(() => URL.revokeObjectURL(link.href), 1000);
  };
  return <section className="squad-planning">
    {!skipped && <Steps size="small" responsive={false} current={open ? 1 : 3}
      items={[t('created'), t('title'), t('generate')].map(title => ({ title }))} />}
    <div className="sp-head">
      <div><h2>{open ? t('title') : skipped ? t('skipped') : t('finished')}</h2>
        <p>{squad.name}{squad.description && t('separator') + squad.description}</p></div>
      {!open && <Space wrap>
        {!skipped && <Button icon={<ExportOutlined />} onClick={exportPlan}>{t('export')}</Button>}
        <Button onClick={onExit}>{t('back')}</Button>
      </Space>}
    </div>
    {open && <PlanEditor scope={scope} squadName={squad.name} pending={save.isPending} submit={save.mutate} />}
    {!open && !skipped && receipt.plan && <>
      <Alert type="success" message={t('next')} showIcon />
      <PlanSummary plan={receipt.plan} squadName={squad.name} receipt={receipt} />
    </>}
  </section>;
}

function PlanEditor({ scope, squadName, pending, submit }: {
  scope: string; squadName: string; pending: boolean; submit: (payload: InitialPlan) => void;
}) {
  const { t } = useTranslation('squad', { keyPrefix: 'plan' });
  const access = useAccessCommand();
  const [draft, setDraft] = useState(() => loadDraft(scope));
  const [storageFailed, setStorageFailed] = useState(false);
  const [selection, setSelection] = useState<Selection>();
  const [source, setSource] = useState<number>();
  const [confirmation, setConfirmation] = useState<InitialPlan>();
  const viewport = useRef<HTMLDivElement>(null);
  const drag = useRef<{ index: number; offsetX: number; offsetY: number }>();
  const { roles, edges } = draft;
  const codes = assignRoleCodes(squadName, roles.map(item => item.name));
  const steps = roles.reduce((sum, role) => sum + role.steps.length, 0);
  const role = selection?.type === 'role' ? roles[selection.index] : undefined;
  const edge = selection?.type === 'edge' ? edges[selection.index] : undefined;
  const width = () => viewport.current?.clientWidth || 800;
  const name = (i: number) => roles[i].name.trim() || t('unnamed');

  useEffect(() => {
    const timer = setTimeout(persist, 180);
    function persist() {
      try {
        sessionStorage.setItem(storageKey(scope), JSON.stringify(draft));
      } catch { setStorageFailed(true); }
    }
    window.addEventListener('pagehide', persist);
    return () => {
      clearTimeout(timer);
      window.removeEventListener('pagehide', persist);
    };
  }, [scope, draft]);

  function choose(next?: Selection) {
    setSource(undefined);
    setSelection(next);
  }

  function showRole(index: number) {
    choose({ type: 'role', index });
    requestAnimationFrame(() => {
      viewport.current?.querySelectorAll('.sp-role')[index]?.scrollIntoView?.({ block: 'nearest', inline: 'nearest' });
    });
  }

  function updateRole(index: number, patch: Partial<DraftRole>) {
    setDraft(current => ({ ...current, roles: current.roles.map((item, i) => i === index ? { ...item, ...patch } : item) }));
  }

  function addRole() {
    const pos = position(roles.length, width());
    while (roles.some(item => Math.abs(item.x - pos.x) < 186 && Math.abs(item.y - pos.y) < 144)) pos.y += 160;
    setDraft({ roles: [...roles, { name: '', duty: '', steps: [], ...pos }], edges });
    showRole(roles.length);
  }

  function removeRole(index: number) {
    const remap = (i: number) => i > index ? i - 1 : i;
    setDraft({
      roles: roles.filter((_, i) => i !== index),
      edges: edges.filter(e => e.from !== index && e.to !== index)
        .map(e => ({ ...e, from: remap(e.from), to: remap(e.to) })),
    });
    choose();
  }

  function example() {
    setDraft({
      roles: [
        { name: t('pm'), duty: t('pmDuty'), steps: [t('pmOne'), t('pmTwo')], ...position(0, width()) },
        { name: t('dev'), duty: t('devDuty'), steps: [t('devOne'), t('devTwo'), t('devThree')], ...position(1, width()) },
        { name: t('qa'), duty: t('qaDuty'), steps: [t('qaOne'), t('qaTwo')], ...position(2, width()) },
      ],
      edges: [{ from: 0, to: 1, note: t('ready') }, { from: 1, to: 2, note: t('submit') }, { from: 2, to: 1, note: t('return') }],
    });
    showRole(1);
  }

  function connect(to: number) {
    if (source === undefined || source === to) return;
    const duplicate = edges.findIndex(e => e.from === source && e.to === to);
    if (duplicate >= 0) {
      message.info(t('duplicated'));
      choose({ type: 'edge', index: duplicate });
      return;
    }
    if (edges.length >= 200) { message.warning(t('limits')); return; }
    setDraft({ roles, edges: [...edges, { from: source, to, note: '' }] });
    choose({ type: 'edge', index: edges.length });
  }

  function preview() {
    const invalid = roles.findIndex(r => !r.name.trim() || !r.duty.trim() || r.steps.some(s => !s.trim()));
    if (invalid >= 0) {
      showRole(invalid);
      message.warning(t('invalid'));
      return;
    }
    const payload = { skip: false, edges, roles: roles.map(({ name, duty, steps }) => ({ name, duty, steps })) };
    const needsSdlc = steps > 0 || edges.length > 0;
    access('READ_WRITE', t('generate'), () => {
      if (needsSdlc) access('READ_WRITE', t('generate'), () => setConfirmation(payload), 'SDLC');
      else setConfirmation(payload);
    }, 'AGENT');
  }

  function roleHandoffPreview(index: number) {
    const outgoing = edges.filter(item => item.from === index);
    if (!outgoing.length) return <span>{t('handoffNone')}</span>;
    const text = handoffTextFor(index, roles, edges, codes);
    const lastStep = roles[index].steps.map(step => step.trim()).filter(Boolean).slice(-1)[0];
    return <>
      <div className="hc-title">
        <span>{t('handoffPreview')}</span>
        <Tag>{lastStep ? t('handoffLastStep', { name: lastStep }) : t('handoffStepAuto')}</Tag>
      </div>
      <div className="handoff-card"><div className="hc-text">{text}</div></div>
    </>;
  }

  function inspector() {
    if (source !== undefined) return <>
      <h3>{t('selectTarget')}</h3>
      <p>{name(source)}{t('arrow')}</p>
      {roles.map((_, i) => i !== source && <Button key={i} block onClick={() => connect(i)}>{name(i)}</Button>)}
      <Button type="text" block onClick={() => choose()}>{t('cancel')}</Button>
    </>;
    if (selection && role) {
      const index = selection.index;
      const changeSteps = (next: string[]) => updateRole(index, { steps: next });
      return <>
        <label htmlFor="sp-name">{t('name')}</label>
        <Input id="sp-name" autoFocus maxLength={40} value={role.name} onChange={e => updateRole(index, { name: e.target.value })} />
        <label>{t('roleCodePreview')}</label>
        <div className="sp-code-hint">{codes[index]}</div>
        <label htmlFor="sp-duty">{t('duty')}</label>
        <Input.TextArea id="sp-duty" maxLength={300} rows={3} value={role.duty} onChange={e => updateRole(index, { duty: e.target.value })} />
        <h4>{t('steps')}</h4>
        {role.steps.map((step, i) => <div key={i} className="sp-step">
          <Input aria-label={t('stepName', { index: i + 1 })} maxLength={80} value={step}
            onChange={e => changeSteps(role.steps.map((s, at) => at === i ? e.target.value : s))} />
          <Button aria-label={t('up')} icon={<ArrowUpOutlined />} disabled={i === 0} type="text" onClick={() => {
            const next = [...role.steps];
            [next[i - 1], next[i]] = [next[i], next[i - 1]];
            changeSteps(next);
          }} />
          <Button aria-label={t('deleteStep')} icon={<CloseOutlined />} type="text"
            onClick={() => changeSteps(role.steps.filter((_, at) => at !== i))} />
        </div>)}
        <Button type="link" disabled={steps >= 100} onClick={() => changeSteps([...role.steps, ''])}>{t('addStep')}</Button>
        <p>{t('guideSteps')}</p>
        <div className="sp-handoff-hint">{roleHandoffPreview(index)}</div>
        <Button block type="primary" onClick={() => choose()}>{t('done')}</Button>
        <Popconfirm title={t('removeHint')} onConfirm={() => removeRole(index)}>
          <Button block type="text" danger>{t('remove')}</Button>
        </Popconfirm>
      </>;
    }
    if (selection && edge) return <>
      <h3>{name(edge.from)}{t('arrow')}{name(edge.to)}</h3>
      <label htmlFor="sp-note">{t('note')}</label>
      <Input.TextArea id="sp-note" rows={3} maxLength={120} value={edge.note}
        onChange={e => setDraft({ roles, edges: edges.map((item, i) => i === selection.index ? { ...item, note: e.target.value } : item) })} />
      <p>{t('guideLinks')}</p>
      <div className="handoff-card">
        <div className="hc-title"><span>{t('handoffPreview')}</span></div>
        <div className="hc-text">{handoffLine(edge, roles, codes)}</div>
      </div>
      <Button block onClick={() => choose()}>{t('done')}</Button>
      <Button block type="text" danger onClick={() => {
        setDraft({ roles, edges: edges.filter((_, i) => i !== selection.index) });
        choose();
      }}>{t('removeLink')}</Button>
    </>;
    return <>
      <h3>{t('guide')}</h3>
      <h4>{t('name')}{t('separator')}{t('duty')}</h4><p>{t('guideRole')}</p>
      <h4>{t('steps')}</h4><p>{t('guideSteps')}</p>
      <h4>{t('handoff')}</h4><p>{t('guideLinks')}</p>
    </>;
  }

  return <>
    {storageFailed && <Alert type="warning" message={t('unsaved')} />}
    <div className="sp-tools">
      <Space wrap>
        <Button icon={<PlusOutlined />} disabled={roles.length >= 50} onClick={addRole}>{t('add')}</Button>
        <Button disabled={!roles.length} onClick={() => setDraft({
          roles: roles.map((item, i) => ({ ...item, ...position(i, width()) })), edges,
        })}>{t('layout')}</Button>
        <span title={t('limits')}>{t('count', { roles: roles.length, steps, edges: edges.length })}</span>
      </Space>
      <Space>
        <Button type="text" onClick={() => setConfirmation({ skip: true, roles: [], edges: [] })}>{t('skip')}</Button>
        <Button type="primary" disabled={!roles.length} onClick={preview}>{t('preview')}</Button>
      </Space>
    </div>
    <div className="sp-workspace">
      <div className="sp-viewport" ref={viewport}>
        <div className="sp-board" style={{
          width: Math.max(0, ...roles.map(r => r.x + 206)), height: Math.max(0, ...roles.map(r => r.y + 216)),
        }} onClick={event => { if (event.target === event.currentTarget) choose(); }}>
          {!roles.length && <div className="sp-empty">
            <TeamOutlined /><h3>{t('empty')}</h3><p>{t('intro')}</p>
            <Space wrap><Button type="primary" onClick={addRole}>{t('first')}</Button>
              <Button onClick={example}>{t('example')}</Button></Space>
            <p>{t('exampleHint')}</p>
          </div>}
          <svg className="sp-lines" aria-hidden="true">
            <defs><marker id="sp-arrow" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="6" markerHeight="6" orient="auto">
              <path d="M0 0L10 5L0 10Z" fill="currentColor" />
            </marker></defs>
            {edges.map((item, i) => <path key={i} d={connector(roles[item.from], roles[item.to]).path}
              fill="none" stroke="currentColor" strokeWidth="2" markerEnd="url(#sp-arrow)" />)}
          </svg>
          {edges.map((item, i) => {
            const { left, top } = connector(roles[item.from], roles[item.to]);
            return <button key={i} className="sp-edge" style={{ left, top }} title={item.note}
              onClick={() => choose({ type: 'edge', index: i })}>{item.note || t('note')}</button>;
          })}
          {roles.map((item, i) => <div key={i} style={{ left: item.x, top: item.y }}
            className={'sp-role' + (source === i || item === role ? ' selected' : '')}>
            <button className="sp-grip" onClick={() => source === undefined ? showRole(i) : connect(i)}
              onPointerDown={event => {
                if (event.button !== 0 || source !== undefined) return;
                event.currentTarget.setPointerCapture(event.pointerId);
                drag.current = { index: i, offsetX: event.clientX - item.x, offsetY: event.clientY - item.y };
              }}
              onPointerMove={event => {
                if (drag.current?.index !== i) return;
                updateRole(i, { x: Math.max(16, event.clientX - drag.current.offsetX),
                  y: Math.max(16, event.clientY - drag.current.offsetY) });
              }}
              onLostPointerCapture={() => { drag.current = undefined; }}>
              <strong>{name(i)}</strong><code>{codes[i]}</code><span>{item.duty || t('duty')}</span>
            </button>
            <div><Tag>{t('stepCount', { countText: item.steps.length })}</Tag>
              <Button type="link" size="small" onClick={() => {
                if (source === i) choose();
                else if (source !== undefined) connect(i);
                else if (roles.length < 2) message.info(t('targetHint'));
                else { choose(); setSource(i); }
              }}>{source === i ? t('cancel') : t('target')}</Button>
            </div>
          </div>)}
        </div>
      </div>
      <aside key={selection?.type + ':' + selection?.index}>{inspector()}</aside>
    </div>
    <p className="squad-planning-hint">{t('hint')}</p>
    <Modal className="sp-modal" open={!!confirmation} title={confirmation?.skip ? t('skipTitle') : t('review')}
      okText={confirmation?.skip ? t('skip') : t('confirm')} cancelText={t('cancel')}
      confirmLoading={pending} onCancel={() => { if (!pending) setConfirmation(undefined); }}
      onOk={() => { if (confirmation && !pending) submit(confirmation); }}>
      {confirmation?.skip ? t('skipHint') : confirmation && <>
        <p>{t('reviewHint')}</p>
        <PlanSummary plan={confirmation} squadName={squadName} preview />
      </>}
    </Modal>
  </>;
}
