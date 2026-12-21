import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  Alert,
  Button,
  Collapse,
  Descriptions,
  Input,
  Popconfirm,
  Space,
} from 'antd';
import { useQuery } from '@tanstack/react-query';
import { Table } from '@/shared/theme/ThemedTable';
import { apiClient } from '@/shared/api/client';
import { formatDateTime } from '@/shared/i18n/format';
import {
  getDirectoryConfiguration,
  listDirectoryRuns,
  startDirectoryRun,
} from './enterpriseDirectoryApi';
interface AuditRow {
  id: number;
  source_id: number;
  user_id: number | null;
  run_id: number | null;
  config_version: number;
  event_type: string;
  target: string | null;
  old_value: string | null;
  new_value: string | null;
  category: string | null;
  created_at: string;
}
interface DirectoryEvent {
  id: number;
  credential_version: number;
  event_id: string;
  event_type: string;
  external_id: string | null;
  status: string;
  attempts: number;
  next_attempt_at: string | null;
}
const retryableEvent = (event: DirectoryEvent) =>
  event.status === 'DLQ' || event.status === 'RETRY';
interface Conflict {
  source_member_id?: string;
  reference_id?: string;
  source_id: number;
  user_id: number;
  target: string;
  category: string;
  status: string;
  gmt_modified: string;
}
const pendingProposal = (proposal: Proposal) =>
  proposal.status === 'PENDING_REVIEW' ||
  proposal.status === 'PENDING' ||
  proposal.status === 'AWAITING_APPROVAL';
function stat(raw: string | null, key: string): number | null {
  try {
    const data = JSON.parse(raw ?? '{}');
    return typeof data[key] === 'number' ? data[key] : null;
  } catch {
    return null;
  }
}
interface Proposal {
  id: number;
  sourceId: number;
  version: number;
  status: string;
  createdAt: string;
}
export function DirectoryOperationsPanel({
  sourceId,
  onChanged,
}: {
  sourceId: number;
  onChanged: () => void;
}) {
  const { t } = useTranslation('identity');
  const dateValue = (value?: string | null) =>
    value ? formatDateTime(value) : t('empty');
  const [opened, setOpened] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [auditUser, setAuditUser] = useState('');
  const root = `/api/platform/directory/sources/${sourceId}`;
  const query = useQuery({
    queryKey: ['directory-runs', sourceId],
    queryFn: () => listDirectoryRuns(sourceId),
    enabled: opened,
    retry: false,
  });
  const proposals = useQuery({
    queryKey: ['directory-proposals', sourceId],
    queryFn: async () =>
      (await apiClient.get<{ items: Proposal[] }>(`${root}/proposals`)).data
        .items,
    enabled: opened,
    retry: false,
  });
  const conflicts = useQuery({
    queryKey: ['directory-conflicts', sourceId],
    queryFn: async () =>
      (await apiClient.get<{ items: Conflict[] }>(`${root}/conflicts`)).data
        .items,
    enabled: opened,
    retry: false,
  });
  const audit = useQuery({
    queryKey: ['directory-audit', sourceId],
    queryFn: async () =>
      (await apiClient.get<{ items: AuditRow[] }>(`${root}/audit`)).data.items,
    enabled: opened,
    retry: false,
  });
  const operationConfig = useQuery({
    queryKey: ['directory-operation-config', sourceId],
    queryFn: () => getDirectoryConfiguration(sourceId),
    enabled: opened,
    retry: false,
  });
  const events = useQuery({
    queryKey: ['directory-events', sourceId],
    queryFn: async () =>
      (await apiClient.get<{ items: DirectoryEvent[] }>(`${root}/events`)).data
        .items,
    enabled: opened,
    retry: false,
  });
  const execute = async (action: () => Promise<unknown>) => {
    setBusy(true);
    setError(null);
    try {
      await action();
      await Promise.all([
        query.refetch(),
        proposals.refetch(),
        conflicts.refetch(),
        audit.refetch(),
        events.refetch(),
        operationConfig.refetch(),
      ]);
      onChanged();
    } catch (e) {
      setError(
        e instanceof Error
          ? e.message
          : conflicts.error instanceof Error
            ? conflicts.error.message
            : t('error'),
      );
    } finally {
      setBusy(false);
    }
  };
  return (
    <Collapse
      onChange={(keys) => setOpened(keys.length > 0)}
      items={[
        {
          key: 'runs',
          label: t('directory.runs'),
          children: (
            <>
              {operationConfig.data?.schedule && (
                <Descriptions
                  size="small"
                  column={2}
                  items={[
                    {
                      key: 'last',
                      label: t('directory.lastAttempt'),
                      children: dateValue(
                        operationConfig.data.schedule.last_attempt_at,
                      ),
                    },
                    {
                      key: 'next',
                      label: t('directory.nextAttempt'),
                      children: dateValue(
                        operationConfig.data.schedule.next_attempt_at,
                      ),
                    },
                    {
                      key: 'failures',
                      label: t('directory.failureCount'),
                      children:
                        operationConfig.data.schedule.consecutive_failures ??
                        t('empty'),
                    },
                    {
                      key: 'status',
                      label: t('directory.status'),
                      children:
                        operationConfig.data.schedule.last_status ?? t('empty'),
                    },
                  ]}
                />
              )}
              <Space wrap style={{ marginBottom: 12 }}>
                <Button
                  loading={busy}
                  onClick={() =>
                    void execute(() => startDirectoryRun(sourceId, true))
                  }
                >
                  {t('directory.preview')}
                </Button>
                <Button
                  type="primary"
                  loading={busy}
                  onClick={() =>
                    void execute(() => startDirectoryRun(sourceId, false))
                  }
                >
                  {t('directory.run')}
                </Button>
                <Button
                  onClick={() => {
                    void query.refetch();
                    void proposals.refetch();
                    void conflicts.refetch();
                    void audit.refetch();
                    void events.refetch();
                    void operationConfig.refetch();
                  }}
                >
                  {t('directory.refresh')}
                </Button>
              </Space>
              {(error ||
                query.isError ||
                proposals.isError ||
                conflicts.isError) && (
                <Alert
                  type="error"
                  showIcon
                  message={
                    error ??
                    (query.error instanceof Error
                      ? query.error.message
                      : proposals.error instanceof Error
                        ? proposals.error.message
                        : conflicts.error instanceof Error
                          ? conflicts.error.message
                          : audit.error instanceof Error
                            ? audit.error.message
                            : t('error'))
                  }
                />
              )}
              <Table
                rowKey="id"
                loading={query.isLoading}
                pagination={false}
                dataSource={query.isError ? [] : (query.data ?? [])}
                columns={[
                  { title: t('directory.runId'), dataIndex: 'id' },
                  { title: t('directory.mode'), dataIndex: 'mode' },
                  { title: t('directory.status'), dataIndex: 'status' },
                  {
                    title: t('directory.userCount'),
                    render: (_, row) =>
                      stat(row.statsJson, 'users') ?? t('empty'),
                  },
                  {
                    title: t('directory.inactiveCount'),
                    render: (_, row) =>
                      stat(row.statsJson, 'inactive') ?? t('empty'),
                  },
                ]}
                locale={{
                  emptyText: query.isError ? t('error') : t('directory.noRuns'),
                }}
              />
              <h4>{t('directory.proposals')}</h4>
              <Table
                rowKey="id"
                loading={proposals.isLoading}
                pagination={false}
                dataSource={proposals.isError ? [] : (proposals.data ?? [])}
                columns={[
                  { title: t('directory.runId'), dataIndex: 'id' },
                  { title: t('directory.status'), dataIndex: 'status' },
                  {
                    title: t('directory.action'),
                    render: (_, row) => (
                      <Space>
                        <Popconfirm
                          title={t('directory.approveConfirm')}
                          okText={t('directory.approve')}
                          onConfirm={() =>
                            void execute(() =>
                              apiClient.post(
                                `${root}/proposals/${row.id}/approve`,
                              ),
                            )
                          }
                        >
                          <Button disabled={busy || !pendingProposal(row)}>
                            {t('directory.approve')}
                          </Button>
                        </Popconfirm>
                        <Button
                          danger
                          disabled={busy || !pendingProposal(row)}
                          onClick={() =>
                            void execute(() =>
                              apiClient.post(
                                `${root}/proposals/${row.id}/reject`,
                              ),
                            )
                          }
                        >
                          {t('directory.reject')}
                        </Button>
                      </Space>
                    ),
                  },
                ]}
                locale={{
                  emptyText: proposals.isError
                    ? t('error')
                    : t('directory.noProposals'),
                }}
              />
              <h4>{t('directory.conflicts')}</h4>
              <Table
                rowKey={(row) =>
                  `${row.source_id}:${row.user_id ?? row.source_member_id ?? ''}:${row.reference_id ?? ''}:${row.target}:${row.category}`
                }
                loading={conflicts.isLoading}
                pagination={false}
                dataSource={conflicts.isError ? [] : (conflicts.data ?? [])}
                columns={[
                  { title: t('directory.userId'), dataIndex: 'user_id' },
                  {
                    title: t('directory.sourceMember'),
                    dataIndex: 'source_member_id',
                  },
                  {
                    title: t('directory.reference'),
                    dataIndex: 'reference_id',
                  },
                  {
                    title: t('mapping.target'),
                    dataIndex: 'target',
                    render: (value) =>
                      t(`mapping.${value}` as 'mapping.externalId', {
                        defaultValue: value,
                      }),
                  },
                  {
                    title: t('directory.category'),
                    dataIndex: 'category',
                    render: (value) =>
                      t(
                        `conflictNames.${value}` as 'conflictNames.MANUAL_OWNERSHIP',
                        { defaultValue: value },
                      ),
                  },
                  { title: t('directory.status'), dataIndex: 'status' },
                ]}
                locale={{
                  emptyText: conflicts.isError
                    ? t('error')
                    : t('directory.noConflicts'),
                }}
              />
              <h4>{t('directory.events')}</h4>
              {(events.isError || operationConfig.isError) && (
                <Alert
                  type="error"
                  message={
                    events.error instanceof Error
                      ? events.error.message
                      : operationConfig.error instanceof Error
                        ? operationConfig.error.message
                        : t('error')
                  }
                />
              )}
              <Table
                rowKey="id"
                loading={events.isLoading}
                pagination={{ pageSize: 10 }}
                dataSource={events.isError ? [] : (events.data ?? [])}
                columns={[
                  { title: t('directory.eventId'), dataIndex: 'event_id' },
                  { title: t('directory.eventType'), dataIndex: 'event_type' },
                  { title: t('directory.status'), dataIndex: 'status' },
                  { title: t('directory.attempts'), dataIndex: 'attempts' },
                  {
                    title: t('directory.action'),
                    render: (_, event) => (
                      <Button
                        disabled={
                          busy ||
                          !retryableEvent(event) ||
                          operationConfig.isError
                        }
                        onClick={() =>
                          void execute(async () => {
                            const current =
                              await getDirectoryConfiguration(sourceId);
                            await apiClient.post(
                              `${root}/events/${event.id}/retry`,
                              { expectedVersion: current.version },
                            );
                          })
                        }
                      >
                        {t('directory.retryEvent')}
                      </Button>
                    ),
                  },
                ]}
                locale={{
                  emptyText: events.isError
                    ? t('error')
                    : t('directory.noEvents'),
                }}
              />
              <h4>{t('directory.audit')}</h4>
              <Input.Search
                aria-label={t('directory.auditUser')}
                placeholder={t('directory.auditUser')}
                allowClear
                value={auditUser}
                onChange={(event) => setAuditUser(event.target.value)}
                style={{ maxWidth: 320, marginBottom: 12 }}
              />
              <Table
                rowKey="id"
                loading={audit.isLoading}
                pagination={{ pageSize: 20 }}
                scroll={{ x: 950 }}
                dataSource={
                  audit.isError
                    ? []
                    : (audit.data ?? []).filter(
                        (row) =>
                          !auditUser ||
                          String(row.user_id ?? '').includes(auditUser),
                      )
                }
                columns={[
                  {
                    title: t('directory.userId'),
                    dataIndex: 'user_id',
                    width: 100,
                  },
                  {
                    title: t('directory.runId'),
                    dataIndex: 'run_id',
                    width: 100,
                  },
                  {
                    title: t('directory.eventType'),
                    dataIndex: 'event_type',
                    width: 140,
                  },
                  {
                    title: t('mapping.target'),
                    dataIndex: 'target',
                    width: 140,
                    render: (value) =>
                      value
                        ? t(`mapping.${value}` as 'mapping.externalId', {
                            defaultValue: value,
                          })
                        : t('empty'),
                  },
                  {
                    title: t('directory.oldValue'),
                    dataIndex: 'old_value',
                    width: 180,
                    render: (value) => (
                      <span
                        style={{ whiteSpace: 'normal', wordBreak: 'break-all' }}
                      >
                        {value ?? t('empty')}
                      </span>
                    ),
                  },
                  {
                    title: t('directory.newValue'),
                    dataIndex: 'new_value',
                    width: 180,
                    render: (value) => (
                      <span
                        style={{ whiteSpace: 'normal', wordBreak: 'break-all' }}
                      >
                        {value ?? t('empty')}
                      </span>
                    ),
                  },
                  { title: t('directory.category'), dataIndex: 'category' },
                ]}
                locale={{
                  emptyText: audit.isError
                    ? t('error')
                    : t('directory.noAudit'),
                }}
              />
            </>
          ),
        },
      ]}
    />
  );
}
