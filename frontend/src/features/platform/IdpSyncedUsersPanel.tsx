import { useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { Select } from '@/shared/ui/AdaptiveSelect';
import { Button, Space, Spin, Tree, Typography } from 'antd';
import type { DataNode } from 'antd/es/tree';
import type { ColumnsType } from 'antd/es/table';
import { useQuery } from '@tanstack/react-query';
import { Table } from '@/shared/theme/ThemedTable';
import { NoticeTip } from '@/shared/ui/NoticeTip';
import { formatDateTime } from '@/shared/i18n/format';
import { DirectoryOperationsPanel } from './DirectoryOperationsPanel';
import { ApiError, ErrorCodes } from '@/shared/types/common';
import {
  DIRECTORY_SOURCES_QUERY_KEY,
  directorySnapshotQueryKey,
  fetchDirectorySnapshot,
  fetchDirectorySources,
  type DirectorySnapshotOrganization,
  type DirectorySnapshotRecord,
} from './userAdminApi';

const { Text } = Typography;

/** 按 parentId 组装节点；父节点缺失、跨类型或形成环时按根节点处理，绝不强行挂到部门树下。 */
function buildOrgTree(organizations: DirectorySnapshotOrganization[]): DataNode[] {
  const ids = new Set(organizations.map((org) => org.id));
  const byParent = new Map<string, DirectorySnapshotOrganization[]>();
  const roots: DirectorySnapshotOrganization[] = [];
  for (const org of organizations) {
    if (org.parentId && org.parentId !== org.id && ids.has(org.parentId)) {
      const siblings = byParent.get(org.parentId) ?? [];
      siblings.push(org);
      byParent.set(org.parentId, siblings);
    } else {
      roots.push(org);
    }
  }
  const visited = new Set<string>();
  const toNode = (org: DirectorySnapshotOrganization): DataNode => {
    visited.add(org.id);
    const children = (byParent.get(org.id) ?? [])
      .filter((child) => !visited.has(child.id))
      .map(toNode);
    return { key: org.id, title: org.name, children: children.length ? children : undefined };
  };
  const nodes = roots.map(toNode);
  // 环状父链没有可达根：剩余节点仍要可见，按顶层条目补出。
  for (const org of organizations) {
    if (!visited.has(org.id)) nodes.push(toNode(org));
  }
  return nodes;
}

/**
 * IdP 同步用户视图：左侧只读组织树，右侧所选节点的直属成员。
 * 快照按来源独立缓存，切换来源时清空选中节点，避免上一个来源的组织/成员残留。
 */
export function IdpSyncedUsersPanel() {
  const { t } = useTranslation('userManagement');
  const [sourceId, setSourceId] = useState<number | null>(null);
  const automaticallySelectedSource=useRef<number|null>(null);
  const [selectedId, setSelectedId] = useState<string | null>(null);

  const sourcesQuery = useQuery({
    queryKey: DIRECTORY_SOURCES_QUERY_KEY,
    queryFn: fetchDirectorySources,
    retry: false,
  });

  const snapshotQuery = useQuery({
    queryKey: directorySnapshotQueryKey(sourceId ?? 0),
    queryFn: () => fetchDirectorySnapshot(sourceId as number),
    enabled: sourceId != null,
    retry: false,
  });

  const sources = sourcesQuery.data ?? [];
  const snapshot = sourceId != null ? snapshotQuery.data : undefined;
  const organizations = snapshot?.organizations ?? [];
  const records = snapshot?.records ?? [];

  const treeData = useMemo(() => [
    ...buildOrgTree(organizations.filter((org) => org.kind === 'DEPARTMENT')),
    ...buildOrgTree(organizations.filter((org) => org.kind === 'GROUP')),
  ], [organizations]);

  useEffect(()=>{if(sourceId==null&&sourcesQuery.isSuccess&&sources.length===1)setSourceId(sources[0].id);},[sourceId,sources,sourcesQuery.isSuccess]);
  useEffect(()=>{if(sourceId!=null&&automaticallySelectedSource.current!==sourceId&&treeData.length>0){automaticallySelectedSource.current=sourceId;if(selectedId==null)setSelectedId(String(treeData[0].key));}},[sourceId,selectedId,treeData]);
  const selectedOrg = selectedId != null
    ? organizations.find((org) => org.id === selectedId) ?? null
    : null;

  const members: DirectorySnapshotRecord[] = selectedOrg
    ? records.filter((record) => (selectedOrg.kind === 'GROUP'
      ? (record.groupIds ?? []).includes(selectedOrg.id)
      : record.departmentIds.includes(selectedOrg.id)))
    : [];
  const membersEmptyText = selectedOrg?.kind === 'GROUP' ? t('idpEmptyGroupMembers') : t('idpEmptyMembers');

  const columns: ColumnsType<DirectorySnapshotRecord> = [
    {
      title: t('idpColUserId'),
      dataIndex: 'sourceMemberId',
      align: 'center',
      width: 220,
      render: (value: string) => (
        <span style={{ whiteSpace: 'normal', wordBreak: 'break-all' }}>{value || t('valueEmpty')}</span>
      ),
    },
    {
      title: t('idpColDisplayName'),
      dataIndex: 'displayName',
      align: 'center',
      render: (value: string | null) => (
        <span style={{ whiteSpace: 'normal', wordBreak: 'break-word' }}>{value || t('valueEmpty')}</span>
      ),
    },
  ];

  const noPermission = snapshotQuery.error instanceof ApiError
    && snapshotQuery.error.code === ErrorCodes.NO_PERMISSION;

  const emptyColumns = (content: ReactNode) => <div style={{display:'grid',gridTemplateColumns:'minmax(160px,260px) 1px minmax(240px,1fr)',gap:16,overflowX:'auto'}}><div><Text strong>{t('idpOrgTitle')}</Text></div><div aria-hidden="true" style={{minHeight:240,background:'var(--aw-border)'}}/><div>{content}</div></div>;
  const renderBody = () => {
    if (sourceId == null) {
      return emptyColumns(<NoticeTip kind="info" title={t('idpSelectSource')} />);
    }
    if (snapshotQuery.isLoading) {
      return (
        <Space size={8}>
          <Spin size="small" />
          <Text type="secondary">{t('idpSnapshotLoading')}</Text>
        </Space>
      );
    }
    if (snapshotQuery.isError) {
      return noPermission ? (
        <NoticeTip kind="error" title={t('idpNoPermission')} />
      ) : (
        <NoticeTip
          kind="error"
          title={t('idpSnapshotLoadFailed')}
          detail={snapshotQuery.error instanceof Error ? snapshotQuery.error.message : t('retryLater')}
          action={
            <Button size="small" onClick={() => snapshotQuery.refetch()} loading={snapshotQuery.isFetching}>
              {t('retry')}
            </Button>
          }
        />
      );
    }
    if (!snapshot) return null;
    if (organizations.length === 0) {
      return emptyColumns(<NoticeTip kind="info" title={snapshot.lastSuccessfulSyncAt ? t('idpNoOrganizations') : t('idpNeverSynced')} />);
    }

    return (
      <div
        className="sso-directory-layout"
        style={{
          display: 'grid',
          gridTemplateColumns: 'minmax(160px, 260px) 1px minmax(240px, 1fr)',
          overflowX: 'auto',
          gap: 16,
          alignItems: 'start',
        }}
      >
        <div>
          <Text strong>{t('idpOrgTitle')}</Text>
          {snapshot.lastSuccessfulSyncAt ? (
            <div style={{ marginTop: 4 }}>
              <Text type="secondary" style={{ fontSize: 'var(--aw-fs-micro)' }}>
                {t('idpLastSync', { time: formatDateTime(snapshot.lastSuccessfulSyncAt) })}
              </Text>
            </div>
          ) : null}
          <div style={{ marginTop: 12 }}>
            <Tree
              key={sourceId}
              treeData={treeData}
              selectedKeys={selectedId != null ? [selectedId] : []}
              onSelect={(keys) => setSelectedId(keys.length > 0 ? String(keys[0]) : null)}
              defaultExpandAll
              blockNode
              showLine
            />
          </div>
        </div>

        <div style={{ alignSelf: 'stretch', minHeight: 240, background: 'var(--aw-border)' }} aria-hidden="true" />

        <div style={{ minWidth: 0 }}>
          <Text strong>{selectedOrg ? selectedOrg.name : t('idpSelectDepartment')}</Text>
          {selectedOrg ? (
            <div style={{ marginTop: 12 }}>
              <Table<DirectorySnapshotRecord>
                rowKey={(record, index) => `${record.sourceMemberId}-${index ?? 0}`}
                columns={columns}
                dataSource={members}
                pagination={false}
                locale={{ emptyText: membersEmptyText }}
              />
            </div>
          ) : null}
        </div>
      </div>
    );
  };

  return (
    <div style={{ display: 'grid', gridTemplateColumns: 'minmax(0, 1fr)', gap: 16 }}>
      {sourcesQuery.isError ? (
        <NoticeTip
          kind="error"
          title={t('idpSourcesLoadFailed')}
          detail={sourcesQuery.error instanceof Error ? sourcesQuery.error.message : t('retryLater')}
          action={
            <Button size="small" onClick={() => sourcesQuery.refetch()} loading={sourcesQuery.isFetching}>
              {t('retry')}
            </Button>
          }
        />
      ) : null}

      {!sourcesQuery.isError && !sourcesQuery.isLoading && sources.length === 0 ? (
        <NoticeTip kind="info" title={t('idpNoSources')} />
      ) : null}

      {sources.length > 0 ? (
        <Space wrap className="aw-platform-filter-row">
          <Select<number>
            aria-label={t('idpSourceLabel')}
            placeholder={t('idpSourceSelectPlaceholder')}
            style={{ width: 260 }}
            value={sourceId ?? undefined}
            onChange={(value) => {
              setSourceId(value);
              setSelectedId(null);
            }}
            options={sources.map((source) => ({ value: source.id, label: source.name }))}
          />
        </Space>
      ) : null}

      {sourcesQuery.isError ? null : sources.length > 0 ? renderBody() : null}
      {sourceId != null && <DirectoryOperationsPanel key={sourceId} sourceId={sourceId} onChanged={()=>void snapshotQuery.refetch()}/>}
    </div>
  );
}
