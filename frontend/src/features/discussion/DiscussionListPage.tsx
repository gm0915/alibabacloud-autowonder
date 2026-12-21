import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { Alert, Badge, Button, Empty, Input, Segmented, Spin, Tag } from 'antd';
import '@/shared/i18n';
import { formatDateTime } from '@/shared/i18n/format';
import { useAuthStore } from '@/shared/auth/store';
import { AiIdentity } from '@/shared/ui/AiIdentity';
import {
  discussionApi,
  isOpenLifecycle,
  isAiMessage,
  isChiefMessage,
  type CrossDiscussionHit,
  type DiscussionSummary,
  type DiscussionSearchFilters,
} from './api';
import { discussionPath } from './discussionLinks';
import { useForegroundRefresh } from './useForegroundRefresh';
import { discussionMessageLabel, localAgentLabel } from './discussionLabels';
import './DiscussionListPage.css';

type FilterKey = 'all' | 'open' | 'readonly';

export function DiscussionListPage() {
  const { t } = useTranslation('discussion');
  const navigate = useNavigate();
  const workspaceId = useAuthStore((state) => state.currentWorkspace?.id);
  const [items, setItems] = useState<DiscussionSummary[]>([]);
  const [loading, setLoading] = useState(true);
  const [filter, setFilter] = useState<FilterKey>('all');
  const [keyword, setKeyword] = useState('');
  const [hits, setHits] = useState<CrossDiscussionHit[] | null>(null);
  const [cursor, setCursor] = useState<number | null>(null);
  const [sender, setSender] = useState('');
  const [from, setFrom] = useState('');
  const [to, setTo] = useState('');
  const [searching, setSearching] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [readFailureKey, setReadFailureKey] = useState<'loadFailed' | 'refreshFailed' | null>(null);
  const loadedRef = useRef(false);
  const pendingReadRef = useRef<{ workspaceId: number | undefined } | null>(null);
  const queryRef = useRef<{ keyword: string; filters: DiscussionSearchFilters }>({ keyword: '', filters: {} });
  const workspaceRef = useRef(workspaceId);
  workspaceRef.current = workspaceId;

  const runSearch = async (nextCursor?: number) => {
    if (!nextCursor && !keyword.trim()) {
      setHits(null);
      setCursor(null);
      return;
    }
    if (!nextCursor) {
      const fromTime = from ? new Date(from).getTime() : undefined;
      const toTime = to ? new Date(to).getTime() : undefined;
      if (fromTime != null && toTime != null && fromTime > toTime) { setError(t('invalidTimeRange')); return; }
      queryRef.current = { keyword: keyword.trim(), filters: {
        senderId: Number(sender) > 0 ? Number(sender) : undefined,
        from: fromTime, to: toTime,
      } };
    }
    setSearching(true);
    try {
      const query = queryRef.current;
      const result = await discussionApi.searchAll(query.keyword, { ...query.filters,
        ...(nextCursor ? { cursor: nextCursor } : {}),
      });
      if (workspaceRef.current !== workspaceId) return;
      setHits((previous) => nextCursor ? [...new Map([...(previous ?? []), ...result.messages]
        .map((hit) => [`${hit.discussionKey}:${hit.messageId}`, hit])).values()] : result.messages);
      setCursor(result.nextCursor ?? null);
    } catch { setError(t('searchFailed')); }
    finally { setSearching(false); }
  };

  const refresh = useCallback(async () => {
    if (pendingReadRef.current?.workspaceId === workspaceId && pendingReadRef.current !== null) return;
    const request = { workspaceId };
    pendingReadRef.current = request;
    try {
      const rows = await discussionApi.listMine();
      if (workspaceRef.current !== workspaceId || pendingReadRef.current !== request) return;
      setItems(rows);
      setReadFailureKey(null);
      loadedRef.current = true;
    } catch (failure) {
      if (workspaceRef.current === workspaceId && pendingReadRef.current === request) {
        setReadFailureKey(loadedRef.current ? 'refreshFailed' : 'loadFailed');
      }
      throw failure;
    } finally {
      if (pendingReadRef.current === request) pendingReadRef.current = null;
    }
  }, [workspaceId]);
  useForegroundRefresh(async () => { await refresh().catch(() => undefined); });

  useEffect(() => {
    let alive = true;
    setItems([]);
    setHits(null);
    setCursor(null);
    setLoading(true);
    loadedRef.current = false;
    setError(null);
    setReadFailureKey(null);
    refresh()
      .catch(() => undefined)
      .finally(() => {
        if (alive) {
          setLoading(false);
        }
      });
    return () => {
      alive = false;
      if (pendingReadRef.current?.workspaceId === workspaceId) pendingReadRef.current = null;
    };
  }, [refresh, workspaceId]);

  const visible = useMemo(
    () =>
      items.filter((item) => {
        if (filter === 'open') {
          return item.discussion.lifecycle === 'OPEN';
        }
        if (filter === 'readonly') {
          return item.discussion.lifecycle === 'READ_ONLY';
        }
        return true;
      }),
    [items, filter],
  );

  return (
    <div className="discussion-list-page">
      <header className="discussion-list-header">
        <h1>{t('title')}</h1>
        <Segmented<FilterKey>
          value={filter}
          onChange={setFilter}
          options={[
            { value: 'all', label: t('filter.all') },
            { value: 'open', label: t('filter.open') },
            { value: 'readonly', label: t('filter.readonly') },
          ]}
        />
      </header>
      <Input.Search
        allowClear
        value={keyword}
        placeholder={t('crossSearchPlaceholder')}
        onChange={(event) => setKeyword(event.target.value)}
        onSearch={() => void runSearch()}
        className="discussion-cross-search"
        loading={searching}
      />
      <div className="discussion-list-search-filters">
        <Input value={sender} placeholder={t('searchSender')} aria-label={t('searchSender')}
          onChange={(event) => setSender(event.target.value)} />
        <Input type="datetime-local" value={from} placeholder={t('searchFrom')} aria-label={t('searchFrom')}
          onChange={(event) => setFrom(event.target.value)} />
        <Input type="datetime-local" value={to} placeholder={t('searchTo')} aria-label={t('searchTo')}
          onChange={(event) => setTo(event.target.value)} />
        <Button onClick={() => void runSearch()}>{t('applySearch')}</Button>
      </div>
      {error ? <Alert type="error" message={error} closable onClose={() => setError(null)} /> : null}
      {readFailureKey ? <Alert type="error" message={t(readFailureKey)} closable
        onClose={() => setReadFailureKey(null)} /> : null}
      {hits !== null ? (
        <section className="discussion-cross-hits">
          <h3>{t('crossSearchResults')}</h3>
          {hits.length === 0 ? <p>{t('crossSearchEmpty')}</p> : (
            <ul>
              {hits.map((hit) => (
                <li key={`${hit.discussionKey}-${hit.messageId}`}>
                  <button
                    type="button"
                    className="discussion-list-item"
                    onClick={() => navigate(discussionPath(hit.discussionKey,
                      hit.workspaceId ?? workspaceId ?? items.find((item) => item.discussion.discussionKey === hit.discussionKey)?.discussion.tenantId ?? 0,
                      hit.messageId))}
                  >
                    <span>{hit.workitemTitle ?? t('workitemLabel', { id: hit.workitemId })}</span>
                    <span>{discussionMessageLabel(hit, t)}</span>
                    {isAiMessage(hit)
                      ? <AiIdentity name={isChiefMessage(hit) ? t('chiefSender') : localAgentLabel(hit.senderType, hit.senderId, t) ?? t('agentSender', { id: hit.senderId })} aiBadge title={t('aiReply')} />
                      : <span>{t('memberLabel', { id: hit.senderId })}</span>}
                    {hit.createdAt ? <span>{formatDateTime(hit.createdAt)}</span> : null}
                  </button>
                </li>
              ))}
            </ul>
          )}
          {cursor ? <Button loading={searching} onClick={() => void runSearch(cursor)}>{t('searchMore')}</Button> : null}
          <Button onClick={() => { setHits(null); setKeyword(''); setCursor(null); }}>{t('clearSearch')}</Button>
        </section>
      ) : null}
      {loading ? (
        <div className="discussion-list-loading">
          <Spin />
        </div>
      ) : visible.length === 0 ? (
        <Empty description={t('empty')} />
      ) : (
        <ul className="discussion-list">
          {visible.map((item) => {
            const core = item.discussion;
            const lastMessage = { senderType: item.lastSenderType ?? '', content: item.lastMessage };
            return (
              <li key={core.id}>
                <button
                  type="button"
                  className="discussion-list-item"
                  onClick={() => navigate(discussionPath(core.discussionKey, core.tenantId))}
                >
                  <div className="discussion-list-title">
                    <span>{item.workitemTitle ?? t('workitemLabel', { id: core.workitemId })}</span>
                    <Tag color={isOpenLifecycle(core.lifecycle) ? 'blue' : 'default'}>
                      {isOpenLifecycle(core.lifecycle) ? t('status.open') : t('status.readonly')}
                    </Tag>
                  </div>
                  <div className="discussion-list-preview">
                    {item.lastMessage != null && (isAiMessage(lastMessage)) && (
                      <AiIdentity name={isChiefMessage(lastMessage) ? t('chiefSender') : localAgentLabel(lastMessage.senderType, item.lastSenderId ?? '', t) ?? t('agentSender', { id: item.lastSenderId ?? '' })} aiBadge title={t('aiReply')} />
                    )}
                    <span className="discussion-list-preview-text">
                      {item.lastMessage == null ? t('noMessages') : discussionMessageLabel(lastMessage, t)}
                    </span>
                    {item.unreadCount > 0 ? <Badge count={item.unreadCount} /> : null}
                  </div>
                  <div className="discussion-list-meta">
                    <span>{t('workitemLabel', { id: core.workitemId })}</span>
                    {item.lastMessageAt ? <span>{formatDateTime(item.lastMessageAt)}</span> : null}
                  </div>
                </button>
              </li>
            );
          })}
        </ul>
      )}
    </div>
  );
}
