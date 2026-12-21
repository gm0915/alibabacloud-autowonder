import { useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { Alert, Button, Checkbox, Empty, Input, Select, Space, Tag, Typography } from 'antd';
import type { AgentOptionVO, WorkitemEntryVO } from './types';

interface DecisionDrawerProps {
  item: WorkitemEntryVO | null;
  agents: AgentOptionVO[];
  canManage: boolean;
  busy: boolean;
  onApplyOption: (
    workitemId: number,
    payload: {
      decisionId: number;
      revision: number;
      action: string;
      optionIndex?: number | null;
      text?: string | null;
      agentId?: number | null;
    },
  ) => void;
  onHumanResolved: (
    workitemId: number,
    payload: {
      decisionId: number;
      revision: number;
      optionIndex?: number | null;
    },
  ) => void;
  onCustomInstruct: (
    workitemId: number,
    payload: {
      agentId: number;
      text: string;
      decisionId?: number | null;
      revision?: number | null;
      cardKind?: string | null;
      viaCommentOnly?: boolean;
    },
  ) => void;
  onStartNew: (workitemId: number) => void;
  onPrepareCard: (workitemId: number, refresh: boolean) => void;
  onMute: (workitemId: number, muted: boolean) => void;
  onResetGuard: (workitemId: number) => void;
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
    case 'MUTED':
      return 'default';
    default:
      return 'default';
  }
}

function isHumanActor(actor: string | null): boolean {
  return actor === 'HUMAN';
}

export function DecisionDrawer({
  item,
  agents,
  canManage,
  busy,
  onApplyOption,
  onHumanResolved,
  onCustomInstruct,
  onStartNew,
  onPrepareCard,
  onMute,
  onResetGuard,
}: DecisionDrawerProps) {
  const { t } = useTranslation('autopilot');
  const [selectedAgentId, setSelectedAgentId] = useState<number | null>(null);
  const [customText, setCustomText] = useState('');
  const [viaCommentOnly, setViaCommentOnly] = useState(false);

  const defaultAgentId = useMemo(() => {
    if (!item) return null;
    if (item.targetAgentId && agents.some((a) => a.id === item.targetAgentId)) {
      return item.targetAgentId;
    }
    if (item.assigneeType === 'AGENT' && item.assigneeRef && agents.some((a) => a.id === item.assigneeRef)) {
      return item.assigneeRef;
    }
    return agents[0]?.id ?? null;
  }, [item, agents]);

  useEffect(() => {
    setSelectedAgentId(defaultAgentId);
    setCustomText('');
    setViaCommentOnly(false);
  }, [item?.id, defaultAgentId]);

  if (!item) {
    return (
      <div className="aw-autopilot-drawer">
        <Empty description={t('drawer.emptyHint')} />
      </div>
    );
  }

  const card = item.card;
  const options = card?.options ?? [];
  const cardReady = card?.state === 'READY';
  const isApproval = card?.kind === 'APPROVAL' && cardReady;
  const isMutedWithOrigin = item.classification === 'MUTED' && Boolean(item.mutedFrom);
  const isNewUnstarted = item.classification === 'NEW_UNSTARTED';
  const isRunning = item.classification === 'RUNNING';
  const showOptions = Boolean(card && cardReady && options.length > 0);
  const hasHumanOption = showOptions && options.some((opt) => isHumanActor(opt.actor));
  const showStandaloneHumanResolved = Boolean(
    card
    && cardReady
    && !isApproval
    && card.kind !== 'INPUT'
    && item.classification === 'HUMAN_ACTION'
    && !hasHumanOption,
  );
  const showNoCardHint = (!card || !cardReady) && !isNewUnstarted;
  const showPrepareButton = !isNewUnstarted && !isRunning;
  const workitemKey = t('queue.workitemKey', { id: item.id });
  const selectedAgent = agents.find((a) => a.id === selectedAgentId) ?? null;

  const rankLabel = (index: number) => {
    if (index === 0) return t('drawer.optionRank0');
    if (index === 1) return t('drawer.optionRank1');
    if (index === 2) return t('drawer.optionRank2');
    return t('drawer.optionRankOther', { index: index + 1 });
  };

  const handleSendCustom = () => {
    if (!selectedAgentId || !customText.trim()) return;
    onCustomInstruct(item.id, {
      agentId: selectedAgentId,
      text: customText.trim(),
      decisionId: card?.id ?? null,
      revision: card?.revision ?? null,
      cardKind: card?.kind ?? null,
      viaCommentOnly,
    });
    setCustomText('');
  };

  return (
    <div className="aw-autopilot-drawer" data-testid="autopilot-decision-drawer">
      <div className="aw-autopilot-item-head">
        <Space wrap size={6}>
          <span className="aw-autopilot-item-id">{workitemKey}</span>
          <Tag color={classificationTagColor(item.classification)}>
            {t(`classification.${item.classification}`)}
          </Tag>
          {card?.kind && <Tag>{card.kind}</Tag>}
          {card?.state && <Tag>{card.state}</Tag>}
        </Space>
        <Link to={`/workitems/${item.id}`}>
          <Button size="small" type="link">
            {t('drawer.openWorkitem')}
          </Button>
        </Link>
      </div>

      <Typography.Title level={5} style={{ margin: 0 }}>
        {item.title}
      </Typography.Title>

      {isMutedWithOrigin && item.mutedFrom && (
        <Alert
          type="info"
          showIcon
          message={t('drawer.mutedFromHint', { from: t(`classification.${item.mutedFrom}`) })}
        />
      )}

      {item.blockReason && (
        <Alert type="warning" showIcon message={item.blockReason} />
      )}

      {card?.question && (
        <div className="aw-autopilot-question">{card.question}</div>
      )}

      {isApproval && card && (
        <Space wrap>
          <Button
            type="primary"
            disabled={!canManage || !card.canAct}
            loading={busy}
            onClick={() =>
              onApplyOption(item.id, {
                decisionId: card.id,
                revision: card.revision,
                action: 'approve',
              })
            }
          >
            {t('drawer.approvalApprove')}
          </Button>
          <Button
            danger
            disabled={!canManage || !card.canAct}
            loading={busy}
            onClick={() =>
              onApplyOption(item.id, {
                decisionId: card.id,
                revision: card.revision,
                action: 'reject',
              })
            }
          >
            {t('drawer.approvalReject')}
          </Button>
        </Space>
      )}

      {showStandaloneHumanResolved && card && (
        <Space wrap>
          <Button
            type="primary"
            disabled={!canManage || !card.canAct}
            loading={busy}
            onClick={() =>
              onHumanResolved(item.id, {
                decisionId: card.id,
                revision: card.revision,
              })
            }
          >
            {t('drawer.humanResolved')}
          </Button>
        </Space>
      )}

      {showOptions && card && (
        <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
          <Typography.Text strong>
            {t('drawer.optionsTitle', { count: options.length })}
          </Typography.Text>
          {options.map((opt, idx) => {
            const isRec = idx === (item.recommendedOptionIndex ?? 0);
            const isHuman = isHumanActor(opt.actor);
            return (
              <div
                key={`${card.id}-${idx}`}
                className={`aw-autopilot-option-card${isRec ? ' is-recommended' : ''}`}
              >
                <div className="aw-autopilot-option-head">
                  <Space wrap size={6}>
                    <Tag color={isRec ? 'blue' : 'default'}>{rankLabel(idx)}</Tag>
                    <Tag color={isHuman ? 'volcano' : 'green'}>
                      {isHuman ? t('drawer.actorHuman') : t('drawer.actorAgent')}
                    </Tag>
                    {opt.targetAgentName && <Tag>{opt.targetAgentName}</Tag>}
                  </Space>
                  {isHuman ? (
                    <Button
                      size="small"
                      type={isRec ? 'primary' : 'default'}
                      disabled={!canManage || !card.canAct}
                      loading={busy}
                      onClick={() =>
                        onHumanResolved(item.id, {
                          decisionId: card.id,
                          revision: card.revision,
                          optionIndex: idx,
                        })
                      }
                    >
                      {t('drawer.humanResolved')}
                    </Button>
                  ) : (
                    <Button
                      size="small"
                      type={isRec ? 'primary' : 'default'}
                      disabled={!canManage || !card.canAct}
                      loading={busy}
                      onClick={() =>
                        onApplyOption(item.id, {
                          decisionId: card.id,
                          revision: card.revision,
                          action: 'option',
                          optionIndex: idx,
                          agentId: opt.targetAgentId ?? null,
                        })
                      }
                    >
                      {t('drawer.executeOption')}
                    </Button>
                  )}
                </div>
                <div className="aw-autopilot-option-label">{opt.label}</div>
                {opt.tradeoff && (
                  <div className="aw-autopilot-option-tradeoff">{opt.tradeoff}</div>
                )}
                {opt.instruction && (
                  <details>
                    <summary style={{ cursor: 'pointer', fontSize: 12 }}>
                      {t('drawer.expandInstruction')}
                    </summary>
                    <div className="aw-autopilot-option-instruction">{opt.instruction}</div>
                  </details>
                )}
              </div>
            );
          })}
        </div>
      )}

      {showNoCardHint && (
        <Typography.Text type="secondary">{t('drawer.noCardYet')}</Typography.Text>
      )}

      <div className="aw-autopilot-custom-box">
        <Typography.Text strong style={{ fontSize: 13 }}>
          {t('drawer.customTitle')}
        </Typography.Text>
        <Select
          size="small"
          style={{ width: '100%' }}
          value={selectedAgentId ?? undefined}
          placeholder={t('drawer.customAgentPlaceholder')}
          disabled={!canManage || agents.length === 0}
          onChange={(val) => setSelectedAgentId(val)}
          options={agents.map((a) => ({
            value: a.id,
            label: a.name,
          }))}
        />
        <Input.TextArea
          rows={3}
          value={customText}
          disabled={!canManage}
          onChange={(e) => setCustomText(e.target.value)}
          placeholder={t('drawer.customInputPlaceholder')}
        />
        <div className="aw-autopilot-item-head">
          <Checkbox
            checked={viaCommentOnly}
            disabled={!canManage}
            onChange={(e) => setViaCommentOnly(e.target.checked)}
          >
            {t('drawer.customCommentOnly')}
          </Checkbox>
          <Button
            type="primary"
            size="small"
            disabled={!canManage || !selectedAgentId || !customText.trim()}
            loading={busy}
            onClick={handleSendCustom}
          >
            {selectedAgent
              ? t('drawer.customSend', { name: selectedAgent.name })
              : t('drawer.customSendGeneric')}
          </Button>
        </div>
      </div>

      <Space wrap>
        {isNewUnstarted && (
          <Button
            type="primary"
            size="small"
            disabled={!canManage}
            loading={busy}
            onClick={() => onStartNew(item.id)}
          >
            {t('drawer.startNew')}
          </Button>
        )}
        {showPrepareButton && (
          <Button
            size="small"
            disabled={!canManage}
            loading={busy}
            onClick={() => onPrepareCard(item.id, Boolean(card && card.id > 0))}
          >
            {t('drawer.prepareCard')}
          </Button>
        )}
        <Button
          size="small"
          disabled={!canManage}
          loading={busy}
          onClick={() => onMute(item.id, !item.guard.muted)}
        >
          {item.guard.muted ? t('drawer.unmute') : t('drawer.mute')}
        </Button>
        {item.guard.circuitBroken && (
          <Button
            size="small"
            danger
            disabled={!canManage}
            loading={busy}
            onClick={() => onResetGuard(item.id)}
          >
            {t('drawer.resetGuard')}
          </Button>
        )}
      </Space>
    </div>
  );
}
