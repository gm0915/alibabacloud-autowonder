import { formatNumber } from '@/shared/i18n/format';
import { useTranslation } from 'react-i18next';
import { useInsightPreference } from '../useInsightPreference';
import { Alert, Button, Card, Input, Space, Tooltip, type TableProps } from 'antd';
import { CloseCircleFilled } from '@ant-design/icons';
import { AwStrokeIcon } from '@/shared/ui/AwStrokeIcon';
import { Table } from '@/shared/theme/ThemedTable';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { useAuthStore } from '@/shared/auth/store';
import { EllipsisText } from '@/shared/ui/EllipsisText';
import { getSquadDelivery } from '../api';
import type { SquadDeliverySquad } from '../types';

type Squad = SquadDeliverySquad;
const SORTABLE_KEYS = ['completed', 'inProgress', 'notStarted', 'pendingDecision', 'total', 'requirements'] as const;
const COLUMN_WIDTH: Record<typeof SORTABLE_KEYS[number], number> = { completed: 230, inProgress: 90, notStarted: 90, pendingDecision: 110, total: 100, requirements: 100 };

export function squadDeliveryQueryKey(workspaceId: number | undefined, start: string, end: string) {
  return ['squad-delivery', workspaceId, start, end] as const;
}

export function SquadDeliveryTable({ start, end }: { start: string; end: string }) {
  const { t } = useTranslation('insights');
  const labels: Record<typeof SORTABLE_KEYS[number], string> = {
    completed: t('members.completed'), inProgress: t('members.inProgress'), notStarted: t('members.notStarted'),
    pendingDecision: t('members.pendingDecision'), total: t('members.total'), requirements: t('members.requirements'),
  };
  const workspaceId = useAuthStore(s => s.currentWorkspace?.id);
  const [search, setSearch] = useInsightPreference('squads.search', '', v => typeof v === 'string');
  const [pageSize, setPageSize] = useInsightPreference('squads.pageSize', 20, v => typeof v === 'number' && [10, 20, 50, 100].includes(v));
  const query = useQuery({ queryKey: squadDeliveryQueryKey(workspaceId, start, end), queryFn: () => getSquadDelivery({ startDate: start, endDate: end }), refetchInterval: 60_000, placeholderData: keepPreviousData });
  const data = query.data;
  const squadName = (squad: Squad) => squad.squadId == null ? t('squads.unassignedSquad')
    : squad.squadNameKind === 'HISTORICAL_SQUAD_FALLBACK' ? t('squads.historicalSquadFallback', { id: String(squad.squadId) })
    : squad.squadName;
  const rows = (data?.squads ?? []).filter(s => squadName(s).includes(search));
  const maxCompleted = Math.max(0, ...rows.map(s => s.completed));
  const columns: TableProps<Squad>['columns'] = [
    { title: t('squads.squad'), dataIndex: 'squadName', align: 'center', ellipsis: { showTitle: false }, width: 170, render: (_: string, squad: Squad) => <EllipsisText style={{ fontWeight: 500 }}>{squadName(squad)}</EllipsisText> },
    { title: t('members.metricTasks', { metric: labels.completed }), align: 'center', width: COLUMN_WIDTH.completed, defaultSortOrder: 'descend', sorter: (a: Squad, b: Squad) => a.completed - b.completed,
      render: (_: unknown, squad: Squad) => <div className="insight-member-bar"><strong>{formatNumber(squad.completed)}</strong><span role="img" aria-label={t('squads.barAria', { metric: labels.completed, value: t('squads.taskCount', { count: squad.completed, value: formatNumber(squad.completed) }), max: t('squads.taskCount', { count: maxCompleted, value: formatNumber(maxCompleted) }) })}><i style={{ width: `${squad.completed / Math.max(maxCompleted, 1) * 100}%` }} /></span></div> },
    ...SORTABLE_KEYS.filter(key => key !== 'completed').map(key => ({
      title: labels[key], align: 'center' as const, dataIndex: key, width: COLUMN_WIDTH[key], className: 'insight-member-num', sorter: (a: Squad, b: Squad) => a[key] - b[key],
    })),
  ];
  return <Card
    className="insight-member-table insight-squad-table"
    title={<Space size={6}>{t('squads.title')}<Tooltip title={t('squads.method')} trigger={['hover', 'focus']} styles={{ root: { maxWidth: 420 } }}><Button type="text" size="small" aria-label={t('squads.methodAria')} icon={<AwStrokeIcon name="info" />} style={{ color: 'var(--aw-muted)' }} /></Tooltip></Space>}
    extra={<Input aria-label={t('squads.search')} placeholder={t('squads.search')} prefix={<AwStrokeIcon name="search" />} allowClear={{ clearIcon: <CloseCircleFilled aria-label={t('squads.clearSearch')} /> }} value={search} onChange={e => setSearch(e.target.value)} style={{ width: 200, maxWidth: '100%' }} />}
  >
    {query.isError && <Alert type="error" icon={<CloseCircleFilled aria-hidden="true" />} showIcon message={t('squads.loadFailure')} action={<Button size="small" onClick={() => { void query.refetch(); }}>{t('squads.retry')}</Button>} />}
    <p className="insight-caption">{t('squads.caption')}</p>
    <Table<Squad> key={`${start}-${end}-${search}`} rowKey={squad => String(squad.squadId ?? 'unassigned')} dataSource={rows} loading={query.isLoading} pagination={{ pageSize, showSizeChanger: true, onShowSizeChange: (_, size) => setPageSize(size), showTotal: total => t('squads.count', { count: total }) }}
      locale={{ emptyText: query.isLoading ? t('squads.loading') : query.isError ? t('squads.unavailable') : search ? t('squads.noMatch') : t('squads.empty') }} scroll={{ x: 890 }} columns={columns} />
  </Card>;
}
