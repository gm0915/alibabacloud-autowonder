import { useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Button, Form, Input, InputNumber, Modal, Radio, Space, Spin, Tag } from 'antd';
import { CheckCircleOutlined, CloseCircleOutlined, PlusOutlined, SearchOutlined } from '@ant-design/icons';
import { listWorkitems } from '@/features/workitem/api';
import {
  evaluateScopeMatch,
  parsePureWorkitemIds,
  parseScopeStrings,
  parseWorkitemIds,
  type ScopeCandidate,
} from './scopeUtils';
import type { ScopeConfig, ScopeMode, WorkitemEntryVO } from './types';

interface ScopeConfigModalProps {
  open: boolean;
  scope: ScopeConfig;
  workitems?: WorkitemEntryVO[];
  saving: boolean;
  onCancel: () => void;
  onSave: (scope: ScopeConfig) => void;
}

const DEFAULT_VISIBLE_CHIPS = 40;
const SEARCH_DEBOUNCE_MS = 250;

function formatChipTitle(title: string | null | undefined): string {
  if (!title) return '';
  const trimmed = title.trim();
  return trimmed.length > 22 ? `${trimmed.slice(0, 22)}…` : trimmed;
}

export function ScopeConfigModal({
  open,
  scope,
  workitems = [],
  saving,
  onCancel,
  onSave,
}: ScopeConfigModalProps) {
  const { t } = useTranslation('autopilot');
  const [mode, setMode] = useState<ScopeMode>(scope.mode);
  const [idsText, setIdsText] = useState('');
  const [tagsText, setTagsText] = useState('');
  const [workTypesText, setWorkTypesText] = useState('');
  const [maxPriority, setMaxPriority] = useState<number | null>(scope.maxPriority);
  const [keywordsText, setKeywordsText] = useState('');

  const [lookupQuery, setLookupQuery] = useState('');
  const [whitelistFilter, setWhitelistFilter] = useState('');
  const [showAllChips, setShowAllChips] = useState(false);
  const [remoteResults, setRemoteResults] = useState<ScopeCandidate[]>([]);
  const [searchingRemote, setSearchingRemote] = useState(false);
  const [knownCache, setKnownCache] = useState<Map<number, ScopeCandidate>>(() => new Map());
  const searchSeqRef = useRef(0);

  useEffect(() => {
    if (!open) return;
    setMode(scope.mode);
    setIdsText(scope.workitemIds.join(', '));
    setTagsText(scope.tags.join(', '));
    setWorkTypesText(scope.workTypes.join(', '));
    setMaxPriority(scope.maxPriority);
    setKeywordsText(scope.titleKeywords.join(', '));
    setLookupQuery('');
    setWhitelistFilter('');
    setShowAllChips(false);
    setRemoteResults([]);
    setSearchingRemote(false);
  }, [open, scope]);

  const knownById = useMemo(() => {
    const map = new Map<number, ScopeCandidate>(knownCache);
    for (const item of workitems) {
      map.set(item.id, {
        id: item.id,
        title: item.title,
        workType: item.workType,
        priority: item.priority,
        statusName: item.statusName,
        statusCategory: item.statusCategory,
        tags: item.tags,
      });
    }
    return map;
  }, [workitems, knownCache]);

  const draftScope = useMemo<ScopeConfig>(() => ({
    mode,
    workitemIds: parseWorkitemIds(idsText),
    tags: parseScopeStrings(tagsText),
    workTypes: parseScopeStrings(workTypesText).map((s) => s.toUpperCase()),
    maxPriority,
    titleKeywords: parseScopeStrings(keywordsText),
  }), [mode, idsText, tagsText, workTypesText, maxPriority, keywordsText]);

  const selectedIds = draftScope.workitemIds;
  const selectedIdSet = useMemo(() => new Set(selectedIds), [selectedIds]);
  const pureInputIds = useMemo(() => parsePureWorkitemIds(lookupQuery), [lookupQuery]);
  const addablePureIds = useMemo(
    () => pureInputIds.filter((id) => !selectedIdSet.has(id)),
    [pureInputIds, selectedIdSet],
  );

  const addIds = (idsToAdd: number[]) => {
    if (idsToAdd.length === 0) return;
    const next = [...selectedIds];
    const seen = new Set(next);
    let changed = false;
    for (const id of idsToAdd) {
      if (Number.isInteger(id) && id > 0 && !seen.has(id)) {
        seen.add(id);
        next.push(id);
        changed = true;
      }
    }
    if (changed) {
      setIdsText(next.join(', '));
    }
  };

  const removeId = (targetId: number) => {
    const next = selectedIds.filter((id) => id !== targetId);
    setIdsText(next.join(', '));
  };

  const handleQuickAddPureIds = () => {
    if (addablePureIds.length === 0) return;
    addIds(addablePureIds);
    setLookupQuery('');
    setRemoteResults([]);
  };

  useEffect(() => {
    if (!open || mode === 'ALL') {
      setRemoteResults([]);
      setSearchingRemote(false);
      return;
    }
    const trimmed = lookupQuery.trim();
    if (!trimmed) {
      setRemoteResults([]);
      setSearchingRemote(false);
      return;
    }
    // Multi-ID paste (e.g. "44064, 44065"): show direct check/add rows immediately without
    // sending an invalid composite keyword to the list endpoint.
    if (pureInputIds.length > 1) {
      setRemoteResults([]);
      setSearchingRemote(false);
      return;
    }
    const normalizedKeyword = pureInputIds.length === 1 ? String(pureInputIds[0]) : trimmed;
    const seq = ++searchSeqRef.current;
    setSearchingRemote(true);
    const timer = window.setTimeout(() => {
      void listWorkitems({ page: 1, size: 15, keyword: normalizedKeyword })
        .then((res) => {
          if (searchSeqRef.current !== seq) return;
          const items: ScopeCandidate[] = (res?.list ?? []).map((item) => ({
            id: Number(item.id),
            title: item.title,
            workType: item.workType,
            priority: item.priority ?? null,
            statusName: item.statusName ?? null,
            statusCategory: item.statusCategory ?? null,
            tags: item.tags ?? [],
          })).filter((item) => Number.isInteger(item.id) && item.id > 0);
          setRemoteResults(items);
          if (items.length > 0) {
            setKnownCache((prev) => {
              const next = new Map(prev);
              for (const item of items) {
                next.set(item.id, item);
              }
              return next;
            });
          }
        })
        .catch(() => {
          if (searchSeqRef.current !== seq) return;
          setRemoteResults([]);
        })
        .finally(() => {
          if (searchSeqRef.current === seq) {
            setSearchingRemote(false);
          }
        });
    }, SEARCH_DEBOUNCE_MS);
    return () => window.clearTimeout(timer);
  }, [open, mode, lookupQuery, pureInputIds]);

  const lookupRows = useMemo<ScopeCandidate[]>(() => {
    const trimmed = lookupQuery.trim();
    if (!trimmed) return [];
    const merged = new Map<number, ScopeCandidate>();

    // 1. Explicitly typed numeric IDs come first so scope check is always immediate.
    for (const id of pureInputIds) {
      merged.set(id, knownById.get(id) ?? { id });
    }

    // 2. Local matches from already-loaded autopilot snapshot + session cache.
    const cleanQuery = trimmed.replace(/^#/, '').toLowerCase();
    for (const candidate of knownById.values()) {
      if (merged.has(candidate.id)) continue;
      if (
        String(candidate.id).includes(cleanQuery)
        || (candidate.title ?? '').toLowerCase().includes(cleanQuery)
      ) {
        merged.set(candidate.id, candidate);
      }
      if (merged.size >= 20) break;
    }

    // 3. Remote workspace search results (covers workitems outside the autopilot snapshot).
    for (const remote of remoteResults) {
      merged.set(remote.id, remote);
    }

    return Array.from(merged.values()).slice(0, 20);
  }, [lookupQuery, pureInputIds, knownById, remoteResults]);

  const filteredSelectedIds = useMemo(() => {
    const q = whitelistFilter.trim().replace(/^#/, '').toLowerCase();
    if (!q) return selectedIds;
    return selectedIds.filter((id) => {
      if (String(id).includes(q)) return true;
      const meta = knownById.get(id);
      return Boolean(meta?.title && meta.title.toLowerCase().includes(q));
    });
  }, [selectedIds, whitelistFilter, knownById]);

  const visibleSelectedIds = showAllChips || whitelistFilter.trim().length > 0
    ? filteredSelectedIds
    : filteredSelectedIds.slice(0, DEFAULT_VISIBLE_CHIPS);
  const hiddenChipCount = Math.max(0, filteredSelectedIds.length - visibleSelectedIds.length);

  const handleSubmit = () => {
    onSave(draftScope);
  };

  const handleResetAll = () => {
    onSave({
      mode: 'ALL',
      workitemIds: [],
      tags: [],
      workTypes: [],
      maxPriority: null,
      titleKeywords: [],
    });
  };

  const showScopeRuleFields = mode !== 'ALL';

  const renderScopeStatusTag = (candidate: ScopeCandidate) => {
    const match = evaluateScopeMatch(candidate, draftScope);
    if (match.reason === 'whitelist') {
      return (
        <Tag color="green" icon={<CheckCircleOutlined />}>
          {t('scopeModal.statusInWhitelist')}
        </Tag>
      );
    }
    if (match.inScope) {
      return (
        <Tag color="blue" icon={<CheckCircleOutlined />}>
          {t('scopeModal.statusMatchedRules')}
        </Tag>
      );
    }
    return (
      <Tag color="default" icon={<CloseCircleOutlined />}>
        {t('scopeModal.statusOutOfScope')}
      </Tag>
    );
  };

  return (
    <Modal
      open={open}
      title={t('scopeModal.title')}
      onCancel={onCancel}
      footer={
        <Space>
          <Button onClick={handleResetAll} disabled={saving}>
            {t('scopeModal.clear')}
          </Button>
          <Button type="primary" loading={saving} onClick={handleSubmit}>
            {t('scopeModal.save')}
          </Button>
        </Space>
      }
      width={720}
      destroyOnClose
    >
      <Form layout="vertical">
        <Form.Item label={t('scopeModal.modeLabel')}>
          <Radio.Group value={mode} onChange={(e) => setMode(e.target.value as ScopeMode)}>
            <Space direction="vertical">
              <Radio value="ALL">{t('scopeModal.modeAll')}</Radio>
              <Radio value="STRICT">{t('scopeModal.modeStrict')}</Radio>
              <Radio value="PRIORITY_FIRST">{t('scopeModal.modePriority')}</Radio>
            </Space>
          </Radio.Group>
        </Form.Item>

        {showScopeRuleFields && (
          <>
            <div className="aw-scope-lookup-box">
              <div className="aw-scope-section-label">{t('scopeModal.lookupLabel')}</div>
              <div className="aw-scope-lookup-bar">
                <Input
                  prefix={<SearchOutlined />}
                  value={lookupQuery}
                  onChange={(e) => setLookupQuery(e.target.value)}
                  onPressEnter={(e) => {
                    if (addablePureIds.length > 0) {
                      e.preventDefault();
                      handleQuickAddPureIds();
                    }
                  }}
                  placeholder={t('scopeModal.lookupPlaceholder')}
                  allowClear
                />
                {addablePureIds.length > 0 && (
                  <Button
                    type="primary"
                    icon={<PlusOutlined />}
                    onClick={handleQuickAddPureIds}
                  >
                    {addablePureIds.length === 1
                      ? t('scopeModal.quickAddOne', { id: addablePureIds[0] })
                      : t('scopeModal.quickAddMany', { count: addablePureIds.length })}
                  </Button>
                )}
              </div>

              {lookupQuery.trim().length > 0 && (
                <div className="aw-scope-lookup-results" role="region" aria-label={t('scopeModal.lookupResultsAria')}>
                  {lookupRows.length > 0 ? (
                    lookupRows.map((row) => {
                      const inWhitelist = selectedIdSet.has(row.id);
                      return (
                        <div key={row.id} className="aw-scope-lookup-row">
                          <div className="aw-scope-lookup-meta">
                            <span className="aw-scope-lookup-id">{t('queue.workitemKey', { id: row.id })}</span>
                            <span className="aw-scope-lookup-title" title={row.title ?? undefined}>
                              {row.title || t('scopeModal.unloadedTitle')}
                            </span>
                            {row.statusName && <Tag>{row.statusName}</Tag>}
                            {renderScopeStatusTag(row)}
                          </div>
                          {inWhitelist ? (
                            <Button
                              size="small"
                              danger
                              type="text"
                              onClick={() => removeId(row.id)}
                            >
                              {t('scopeModal.removeFromWhitelist')}
                            </Button>
                          ) : (
                            <Button
                              size="small"
                              type="link"
                              icon={<PlusOutlined />}
                              onClick={() => addIds([row.id])}
                            >
                              {t('scopeModal.addToWhitelist')}
                            </Button>
                          )}
                        </div>
                      );
                    })
                  ) : !searchingRemote ? (
                    <div className="aw-scope-lookup-empty">{t('scopeModal.lookupEmpty')}</div>
                  ) : null}
                  {searchingRemote && (
                    <div className="aw-scope-lookup-loading">
                      <Spin size="small" />
                      <span>{t('scopeModal.lookupSearching')}</span>
                    </div>
                  )}
                </div>
              )}
            </div>

            <Form.Item
              label={
                <div className="aw-scope-whitelist-head">
                  <span>{t('scopeModal.idsLabelWithCount', { count: selectedIds.length })}</span>
                  {selectedIds.length > 0 && (
                    <Button
                      size="small"
                      type="link"
                      danger
                      onClick={() => {
                        setIdsText('');
                        setWhitelistFilter('');
                      }}
                    >
                      {t('scopeModal.clearIds')}
                    </Button>
                  )}
                </div>
              }
            >
              {selectedIds.length > 0 && (
                <div className="aw-scope-whitelist-panel">
                  <Input
                    size="small"
                    prefix={<SearchOutlined />}
                    value={whitelistFilter}
                    onChange={(e) => setWhitelistFilter(e.target.value)}
                    placeholder={t('scopeModal.whitelistFilterPlaceholder')}
                    allowClear
                  />
                  {visibleSelectedIds.length > 0 ? (
                    <div className="aw-scope-chip-list">
                      {visibleSelectedIds.map((id) => {
                        const meta = knownById.get(id);
                        const shortTitle = formatChipTitle(meta?.title);
                        const chipLabel = shortTitle
                          ? t('scopeModal.chipWithTitle', { id, title: shortTitle })
                          : t('queue.workitemKey', { id });
                        const chipTooltip = meta?.title
                          ? t('scopeModal.chipWithTitle', { id, title: meta.title })
                          : t('queue.workitemKey', { id });
                        return (
                          <Tag
                            key={id}
                            closable
                            className="aw-scope-chip"
                            title={chipTooltip}
                            onClose={(e) => {
                              e.preventDefault();
                              removeId(id);
                            }}
                          >
                            {chipLabel}
                          </Tag>
                        );
                      })}
                      {hiddenChipCount > 0 && (
                        <Button
                          size="small"
                          type="link"
                          onClick={() => setShowAllChips(true)}
                        >
                          {t('scopeModal.showAllChips', { count: filteredSelectedIds.length })}
                        </Button>
                      )}
                    </div>
                  ) : (
                    <div className="aw-scope-lookup-empty">
                      {t('scopeModal.whitelistFilterEmpty')}
                    </div>
                  )}
                </div>
              )}

              <Input.TextArea
                rows={2}
                value={idsText}
                onChange={(e) => setIdsText(e.target.value)}
                placeholder={t('scopeModal.idsPlaceholder')}
              />
            </Form.Item>

            <div className="aw-scope-rules-grid">
              <Form.Item label={t('scopeModal.tagsLabel')}>
                <Input
                  value={tagsText}
                  onChange={(e) => setTagsText(e.target.value)}
                  placeholder={t('scopeModal.tagsPlaceholder')}
                />
              </Form.Item>
              <Form.Item label={t('scopeModal.workTypesLabel')}>
                <Input
                  value={workTypesText}
                  onChange={(e) => setWorkTypesText(e.target.value)}
                />
              </Form.Item>
              <Form.Item label={t('scopeModal.maxPriorityLabel')}>
                <InputNumber
                  min={0}
                  max={4}
                  value={maxPriority}
                  onChange={(val) => setMaxPriority(typeof val === 'number' ? val : null)}
                  style={{ width: '100%' }}
                />
              </Form.Item>
              <Form.Item label={t('scopeModal.keywordsLabel')}>
                <Input
                  value={keywordsText}
                  onChange={(e) => setKeywordsText(e.target.value)}
                  placeholder={t('scopeModal.keywordsPlaceholder')}
                />
              </Form.Item>
            </div>
          </>
        )}
      </Form>
    </Modal>
  );
}
