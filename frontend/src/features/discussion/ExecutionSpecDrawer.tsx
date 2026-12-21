import { Alert, Drawer } from 'antd';
import type { ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import type { TFunction } from 'i18next';
import { formatDateTime, formatNumber } from '@/shared/i18n/format';
import {
  decodeFrozenJson, frozenRecord, frozenText, safeFrozenConfiguration,
  type FrozenRecord, type RoundSpecInspection,
} from './executionSpec';
import { discussionAttachmentIds } from './discussionAttachments';
import './ExecutionSpecDrawer.css';

function FrozenText({ value }: { value: unknown }) {
  const { t } = useTranslation('discussion');
  return <pre className="execution-spec-text">{frozenText(value) ?? t('spec.notRecorded')}</pre>;
}

function ReadableConfiguration({ value }: { value: unknown }) {
  const { t } = useTranslation('discussion');
  const labels: Record<string, string> = {
    required: t('spec.required'), enabled: t('spec.enabled'), mode: t('spec.mode'), threshold: t('spec.threshold'),
    minVotes: t('spec.minVotes'), action: t('spec.action'), condition: t('spec.condition'),
    targetStepId: t('spec.targetStep'), nextStepId: t('spec.targetStep'), stepId: t('spec.stepId'),
    type: t('spec.type'), name: t('spec.name'), description: t('spec.description'),
  };
  if (Array.isArray(value)) return value.length ? <ul>{value.map((item, index) => <li key={index}>
    <ReadableConfiguration value={item} />
  </li>)}</ul> : <p>{t('spec.empty')}</p>;
  const record = frozenRecord(value);
  if (record) return <dl className="execution-spec-fields">{Object.entries(record).map(([key, item]) =>
    <div key={key}><dt>{labels[key] ?? key}</dt><dd><ReadableConfiguration value={item} /></dd></div>)}</dl>;
  return <FrozenText value={typeof value === 'boolean' ? (value ? t('spec.yes') : t('spec.no')) : value} />;
}

function FrozenSection({ title, children }: { title: string; children: ReactNode }) {
  return <section className="execution-spec-section"><h3>{title}</h3>{children}</section>;
}

function parsedRows(value: unknown): FrozenRecord[] | null {
  const array = decodeFrozenJson(value);
  if (!Array.isArray(array) || array.some((item) => !frozenRecord(item))) return null;
  return array as FrozenRecord[];
}

function attachmentRows(value: unknown): { messageId: number; attachmentIds: number[] }[] | null {
  const array = decodeFrozenJson(value);
  if (!Array.isArray(array)) return null;
  const rows = [];
  for (const entry of array) {
    if (typeof entry !== 'string') return null;
    const match = /^(\d+):(.*)$/.exec(entry);
    const ids = match ? discussionAttachmentIds(decodeFrozenJson(match[2])) : null;
    if (!match || ids === null) return null;
    rows.push({ messageId: Number(match[1]), attachmentIds: ids });
  }
  return rows;
}

function FrozenRepositories({ value }: { value: unknown }) {
  const { t } = useTranslation('discussion');
  const rows = parsedRows(value);
  const fields = [
    ['repoId', t('spec.repositoryId')], ['url', t('spec.repositoryUrl')], ['version', t('spec.repositoryVersion')],
    ['permLevel', t('spec.permission')], ['default_branch', t('spec.defaultBranch')], ['design_base_branch', t('spec.designBranch')],
    ['allowedBranchPatterns', t('spec.allowedBranches')],
  ] as const;
  return <FrozenSection title={t('spec.repositories')}>
    {rows?.length ? rows.map((repo, index) => <article key={index}>
      <h4>{frozenText(repo.name) ?? t('spec.repositoryRef', { id: frozenText(repo.repoId ?? repo.id) ?? index + 1 })}</h4>
      <dl className="execution-spec-fields">
        {fields.map(([field, label]) => repo[field] != null ? <div key={field}>
          <dt>{label}</dt><dd><ReadableConfiguration value={repo[field]} /></dd>
        </div> : null)}
      </dl>
      {repo.description ? <FrozenText value={repo.description} /> : null}
    </article>) : <p>{t('spec.empty')}</p>}
  </FrozenSection>;
}

function targetLabel(config: FrozenRecord, t: TFunction<'discussion'>) {
  const type = config.assigneeType;
  const label = type === 'AGENT' ? t('spec.agentTarget') : type === 'SQUAD' ? t('spec.squadTarget')
    : type === 'HUMAN' ? t('spec.humanTarget') : frozenText(type) ?? t('spec.notRecorded');
  const name = type === 'AGENT' ? config.agentName : config.squadName;
  return t('spec.targetValue', { type: label, name: frozenText(name) ?? frozenText(config.assigneeRef) ?? t('spec.notRecorded') });
}

function SnapshotContents({ inspection, roundNo }: { inspection: Extract<RoundSpecInspection, { status: 'available' }>; roundNo: number }) {
  const { t } = useTranslation('discussion');
  const { spec, payload } = inspection;
  const comments = parsedRows(payload.commentsJson);
  const documents = parsedRows(payload.requirementDocumentsJson);
  const attachments = attachmentRows(payload.attachmentsJson);
  const config = safeFrozenConfiguration(payload.executionConfig);
  const workflow = frozenRecord(config?.workflow);
  const agents = parsedRows(config?.agents);
  const steps = parsedRows(workflow?.steps ?? config?.steps);
  const budgets = parsedRows(config?.stepBudgets);
  const visibleSteps = steps ?? budgets;
  const frozenAt = typeof payload.frozenAt === 'number' ? payload.frozenAt : spec.createdAt;
  const frozenAtLabel = frozenAt != null ? formatDateTime(frozenAt) : t('spec.notRecorded');
  const legacyComments = typeof payload.commentsMd === 'string' ? payload.commentsMd : null;
  const fileSizeLabel = (size: unknown) => typeof size === 'number'
    ? t('spec.fileSize', { size: formatNumber(size) }) : null;
  const stepFields = [
    ['stepId', t('spec.stepId')], ['order', t('spec.order')], ['kind', t('spec.kind')],
    ['code', t('spec.code')], ['handlerType', t('spec.handlerType')], ['handlerRoleRef', t('spec.handlerRole')],
    ['required', t('spec.required')], ['retryBudget', t('spec.retryBudget')], ['timeoutSeconds', t('spec.timeout')],
    ['statusOnEnterCode', t('spec.entryStatus')],
  ] as const;
  const stepSections = [
    ['checklistJson', t('spec.checklist')], ['gatePolicyJson', t('spec.gatePolicy')],
    ['onSuccess', t('spec.onSuccess')], ['onFail', t('spec.onFail')],
  ] as const;
  const authorLabel = (value: unknown) => value === 'USER' || value === 'HUMAN' ? t('spec.humanTarget')
    : value === 'AGENT' ? t('spec.agentTarget') : value === 'CHIEF' ? t('chiefSender') : frozenText(value) ?? t('spec.notRecorded');
  const audit = { id: spec.id, specNo: spec.specNo, contentDigest: spec.contentDigest,
    workitemId: frozenText(payload.workitemId), title: payload.title, contentMd: payload.contentMd, clarificationMd: frozenText(payload.clarificationMd),
    comments: comments?.map((row) => ({ id: frozenText(row.id), authorType: frozenText(row.authorType), authorRef: frozenText(row.authorRef), contentMd: frozenText(row.contentMd) })),
    documents: documents?.map((row) => ({ id: frozenText(row.id), name: frozenText(row.name), size: frozenText(row.size) })), attachments,
    policyVersion: frozenText(payload.policyVersion), frozenAt: frozenText(payload.frozenAt), executionConfig: config };
  return <>
    <Alert type="info" showIcon message={t('spec.snapshotNotice')} />
    <dl className="execution-spec-fields">
      <div><dt>{t('spec.round')}</dt><dd>{roundNo}</dd></div>
      <div><dt>{t('spec.version')}</dt><dd>{spec.specNo}</dd></div>
      <div><dt>{t('spec.digest')}</dt><dd className="execution-spec-digest">{spec.contentDigest}</dd></div>
      <div><dt>{t('spec.policyVersion')}</dt><dd>{frozenText(payload.policyVersion) ?? t('spec.notRecorded')}</dd></div>
      <div><dt>{t('spec.frozenAt')}</dt><dd>{frozenAtLabel}</dd></div>
    </dl>
    <FrozenSection title={t('spec.frozenTitle')}><FrozenText value={payload.title} /></FrozenSection>
    <FrozenSection title={t('spec.body')}><FrozenText value={payload.contentMd} /></FrozenSection>
    <FrozenSection title={t('spec.clarification')}><FrozenText value={payload.clarificationMd} /></FrozenSection>
    <FrozenSection title={t('spec.comments')}>
      {comments ? (comments.length ? comments.map((row, index) => <article key={index}>
        <h4>{t('spec.commentRef', { id: frozenText(row.id) ?? index + 1 })}</h4>
        <p>{t('spec.authorRef', { type: authorLabel(row.authorType), id: frozenText(row.authorRef) ?? t('spec.notRecorded') })}</p>
        <FrozenText value={row.contentMd} />
      </article>) : <p>{t('spec.empty')}</p>)
        : payload.commentsJson == null && legacyComments != null ? <FrozenText value={legacyComments} />
          : <Alert type="warning" message={payload.commentsJson === undefined ? t('spec.notRecorded') : t('spec.sectionInvalid')} />}
    </FrozenSection>
    <FrozenSection title={t('spec.documents')}>
      {documents ? (documents.length ? <ul>{documents.map((row, index) => <li key={index}>
        <span>{frozenText(row.name) ?? t('spec.documentRef', { id: frozenText(row.id) ?? index + 1 })}</span>
        <span>{t('spec.documentRef', { id: frozenText(row.id) ?? index + 1 })}</span>
        {fileSizeLabel(row.size) ? <span>{fileSizeLabel(row.size)}</span> : null}
      </li>)}</ul> : <p>{t('spec.empty')}</p>)
        : <Alert type="warning" message={payload.requirementDocumentsJson === undefined ? t('spec.notRecorded') : t('spec.sectionInvalid')} />}
    </FrozenSection>
    <FrozenSection title={t('spec.attachments')}>
      {attachments ? (attachments.length ? <ul>{attachments.map((row) => <li key={row.messageId}>
        {t('spec.attachmentRefs', { message: row.messageId, ids: row.attachmentIds.join(', ') })}
      </li>)}</ul> : <p>{t('spec.empty')}</p>)
        : <Alert type="warning" message={payload.attachmentsJson === undefined ? t('spec.notRecorded') : t('spec.sectionInvalid')} />}
      <p className="execution-spec-note">{t('spec.fileSnapshotNotice')}</p>
    </FrozenSection>
    <FrozenSection title={t('spec.execution')}>
      {config ? <>
        <p>{targetLabel(config, t)}</p>
        <dl className="execution-spec-fields">
          <div><dt>{t('spec.agentVersion')}</dt><dd><FrozenText value={config.agentVersionId} /></dd></div>
          <div><dt>{t('spec.workflow')}</dt><dd>{frozenText(workflow?.name) ?? t('spec.workflowRef', { id: frozenText(config.sdlcId) ?? t('spec.notRecorded') })}</dd></div>
          <div><dt>{t('spec.workflowVersion')}</dt><dd><FrozenText value={workflow?.version ?? config.sdlcVersion} /></dd></div>
          {workflow?.entryStepId != null ? <div><dt>{t('spec.entryStep')}</dt><dd><FrozenText value={workflow.entryStepId} /></dd></div> : null}
          {workflow?.workType != null ? <div><dt>{t('spec.workType')}</dt><dd><FrozenText value={workflow.workType} /></dd></div> : null}
        </dl>
        {workflow?.description ? <FrozenText value={workflow.description} /> : null}
        {agents?.length ? <FrozenSection title={t('spec.agentProfiles')}>
          {agents.map((agent, index) => { const profile = frozenRecord(agent.profile) ?? {}; const skills = parsedRows(agent.skills);
            const memory = frozenRecord(agent.memory); return <article key={index}>
            <h4>{frozenText(profile.name ?? profile.role_name) ?? t('spec.agentRef', { id: frozenText(agent.agentId) ?? index + 1 })}</h4>
            <p>{t('spec.memberVersion', { id: frozenText(agent.agentId) ?? t('spec.notRecorded'), version: frozenText(agent.agentVersionId) ?? t('spec.notRecorded') })}</p>
            <dl className="execution-spec-fields">
              <div><dt>{t('spec.agentRole')}</dt><dd><FrozenText value={profile.roleCode ?? profile.role_code} /></dd></div>
              <div><dt>{t('spec.businessBackground')}</dt><dd><FrozenText value={profile.businessBackground ?? profile.business_background} /></dd></div>
              <div><dt>{t('spec.responsibilities')}</dt><dd><FrozenText value={profile.responsibilities} /></dd></div>
            </dl>
            <FrozenRepositories value={agent.repos} />
            <FrozenSection title={t('spec.skills')}>
              {skills?.length ? skills.map((skill, position) => <article key={position}>
                <h4>{frozenText(skill.name) ?? t('spec.skillRef', { id: frozenText(skill.id) ?? position + 1 })}</h4>
                <p>{t('spec.skillVersion', { version: frozenText(skill.version) ?? t('spec.notRecorded') })}</p>
                <FrozenText value={skill.description} />
                <p>{t('spec.skillPackageDigest', { digest: frozenText(skill.package_md5) ?? t('spec.notRecorded') })}</p>
              </article>) : <p>{t('spec.empty')}</p>}
            </FrozenSection>
            <FrozenSection title={t('spec.memories')}>
              <p className="execution-spec-note">{t('spec.memoryNotice')}</p>
              {memory ? (Object.keys(memory).length ? Object.entries(memory).map(([key, content]) => <article key={key}>
                <h4>{t('spec.memoryRef', { id: key.slice(7) })}</h4><FrozenText value={content} />
              </article>) : <p>{t('spec.empty')}</p>) : <p>{t('spec.notRecorded')}</p>}
            </FrozenSection>
          </article>; })}
        </FrozenSection> : null}
        {!agents?.length && Array.isArray(config.repos) ? <FrozenRepositories value={config.repos} /> : null}
        {!agents?.length && Array.isArray(config.squadAgents) && config.squadAgents.length ? <FrozenSection title={t('spec.squadMembers')}>
          {config.squadAgents.map((item, index) => { const row = frozenRecord(item)!; return <article key={index}>
            <p>{t('spec.memberVersion', { id: row.agentId, version: row.agentVersionId })}</p>
            {Array.isArray(row.repos) ? <ul>{row.repos.map((repo, position) => { const ref = frozenRecord(repo)!; return <li key={position}>
              {t('spec.repositoryPermission', { id: ref.repoId, permission: ref.permLevel })}
            </li>; })}</ul> : null}
          </article>; })}
        </FrozenSection> : null}
        <FrozenSection title={t('spec.steps')}>
          {!steps ? <Alert type="warning" message={t('spec.legacySteps')} /> : null}
          {visibleSteps?.length ? <ol>{visibleSteps.map((step, index) => <li key={index}>
            <h4>{frozenText(step.name ?? step.stepName) ?? t('spec.stepRef', { id: frozenText(step.stepId ?? step.id) ?? index + 1 })}</h4>
            <dl className="execution-spec-fields">
              {stepFields.map(([field, label]) => step[field] !== undefined ? <div key={field}>
                <dt>{label}</dt><dd><ReadableConfiguration value={step[field]} /></dd>
              </div> : null)}
            </dl>
            {step.description ? <FrozenText value={step.description} /> : null}
            <FrozenSection title={t('spec.instructions')}><FrozenText value={step.instructionMd ?? step.prompt ?? step.goal} /></FrozenSection>
            {stepSections.map(([field, label]) => step[field] !== undefined ? <FrozenSection key={field} title={label}>
              <ReadableConfiguration value={step[field]} />
            </FrozenSection> : null)}
          </li>)}</ol> : <p>{t('spec.notRecorded')}</p>}
        </FrozenSection>
        <FrozenSection title={t('spec.environment')}><ReadableConfiguration value={config.executorFingerprints} /></FrozenSection>
      </> : <Alert type="warning" message={t('spec.configUnavailable')} />}
    </FrozenSection>
    <details className="execution-spec-audit"><summary>{t('spec.audit')}</summary>
      <p>{t('spec.auditNotice')}</p><pre className="execution-spec-text">{JSON.stringify(audit, null, 2)}</pre>
    </details>
  </>;
}

export function ExecutionSpecDrawer({ inspection, roundNo, onClose }: {
  inspection: RoundSpecInspection; roundNo: number; onClose: () => void;
}) {
  const { t } = useTranslation('discussion');
  const unavailableMessage = inspection.status === 'missing' ? t('spec.unavailable') : t('spec.invalid');
  const content = inspection.status === 'available' ? <SnapshotContents inspection={inspection} roundNo={roundNo} />
    : <Alert type="warning" showIcon message={unavailableMessage} description={t('spec.noSubstitute')} />;
  return <Drawer open title={t('spec.drawerTitle', { round: roundNo })} onClose={onClose} width="min(960px, 100vw)" destroyOnClose>
    <div className="execution-spec-view">
      {content}
    </div>
  </Drawer>;
}
