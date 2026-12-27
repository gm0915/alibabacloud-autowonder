import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Alert, Button, Checkbox, InputNumber, Select, Space } from 'antd';
import { Table } from '@/shared/theme/ThemedTable';
import { apiClient } from '@/shared/api/client';
import {
  fetchDirectorySnapshot,
  type DirectorySnapshotOrganization,
} from './userAdminApi';
interface RoleRule {
  id?: number;
  nodeType: string;
  nodeExternalId: string;
  includeDescendants: boolean;
  workspaceId: number | null;
  roleId: number | null;
  priority: number;
}
interface Target {
  workspaceId: number;
  workspaceName: string;
  roles: { id: number; name: string; code: string }[];
}
function nodeOptionValue(row: RoleRule) {
  return row.nodeExternalId
    ? `${row.nodeType === 'GROUP' ? 'GROUP' : 'DEPARTMENT'}:${row.nodeExternalId}`
    : undefined;
}
export function DirectoryRoleRulesEditor({ sourceId }: { sourceId: number }) {
  const { t } = useTranslation('identity');
  const [rules, setRules] = useState<RoleRule[]>([]);
  const [nodes, setNodes] = useState<DirectorySnapshotOrganization[]>([]);
  const [targets, setTargets] = useState<Target[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [loaded, setLoaded] = useState(false);
  const root = `/api/platform/directory/sources/${sourceId}`;
  const load = async () => {
    setBusy(true);
    setError(null);
    try {
      const [stored, snapshot, available] = await Promise.all([
        apiClient.get<{ items: RoleRule[] }>(`${root}/role-rules`),
        fetchDirectorySnapshot(sourceId),
        apiClient.get<{ items: Target[] }>(`${root}/role-targets`),
      ]);
      setRules(stored.data.items);
      setNodes(snapshot.organizations);
      setTargets(available.data.items);
      setLoaded(true);
    } catch (e) {
      setError(e instanceof Error ? e.message : t('error'));
    } finally {
      setBusy(false);
    }
  };
  useEffect(() => {
    void load();
  }, [sourceId]);
  const change = (index: number, values: Partial<RoleRule>) =>
    setRules((rows) =>
      rows.map((row, i) => (i === index ? { ...row, ...values } : row)),
    );
  return (
    <div style={{ marginTop: 20 }}>
      <TypographyTitle />
      {error && (
        <Alert
          type="error"
          message={error}
          action={
            <Button onClick={() => void load()}>
              {t('directory.refresh')}
            </Button>
          }
        />
      )}
      {loaded && (
        <>
          <Table
            rowKey={(_, index) => String(index)}
            pagination={false}
            scroll={{ x: 800 }}
            dataSource={rules}
            columns={[
              {
                title: t('roles.node'),
                width: 240,
                render: (_, row, index) => (
                  <Select
                    aria-label={t('roles.node')}
                    style={{ width: '100%' }}
                    value={nodeOptionValue(row)}
                    options={nodes.map((node) => ({
                      value: `${node.kind}:${node.id}`,
                      label: node.name,
                    }))}
                    onChange={(value) => {
                      const node = nodes.find(
                        (n) => `${n.kind}:${n.id}` === value,
                      );
                      if (node)
                        change(index, {
                          nodeExternalId: node.id,
                          nodeType: node.kind === 'GROUP' ? 'GROUP' : 'ORG',
                        });
                    }}
                  />
                ),
              },
              {
                title: t('roles.workspace'),
                width: 230,
                render: (_, row, index) => (
                  <Select
                    aria-label={t('roles.workspace')}
                    style={{ width: '100%' }}
                    value={row.workspaceId ?? undefined}
                    options={targets.map((target) => ({
                      value: target.workspaceId,
                      label: target.workspaceName,
                    }))}
                    onChange={(workspaceId) =>
                      change(index, { workspaceId, roleId: null })
                    }
                  />
                ),
              },
              {
                title: t('roles.role'),
                width: 210,
                render: (_, row, index) => (
                  <Select
                    aria-label={t('roles.role')}
                    style={{ width: '100%' }}
                    value={row.roleId ?? undefined}
                    options={(
                      targets.find(
                        (target) => target.workspaceId === row.workspaceId,
                      )?.roles ?? []
                    ).map((role) => ({ value: role.id, label: role.name }))}
                    onChange={(roleId) => change(index, { roleId })}
                  />
                ),
              },
              {
                title: t('roles.descendants'),
                width: 120,
                render: (_, row, index) => (
                  <Checkbox
                    aria-label={t('roles.descendants')}
                    checked={row.includeDescendants}
                    onChange={(event) =>
                      change(index, {
                        includeDescendants: event.target.checked,
                      })
                    }
                  />
                ),
              },
              {
                title: t('roles.priority'),
                width: 100,
                render: (_, row, index) => (
                  <InputNumber
                    aria-label={t('roles.priority')}
                    value={row.priority}
                    onChange={(value) =>
                      change(index, { priority: value ?? 0 })
                    }
                  />
                ),
              },
              {
                title: t('mapping.remove'),
                width: 80,
                render: (_, __, index) => (
                  <Button
                    type="link"
                    danger
                    onClick={() =>
                      setRules((rows) => rows.filter((_, i) => i !== index))
                    }
                  >
                    {t('mapping.remove')}
                  </Button>
                ),
              },
            ]}
          />
          <Space style={{ marginTop: 12 }}>
            <Button
              onClick={() =>
                setRules((rows) => [
                  ...rows,
                  {
                    nodeType: 'ORG',
                    nodeExternalId: '',
                    includeDescendants: false,
                    workspaceId: null,
                    roleId: null,
                    priority: 0,
                  },
                ])
              }
            >
              {t('mapping.add')}
            </Button>
            <Button
              type="primary"
              loading={busy}
              onClick={async () => {
                setBusy(true);
                setError(null);
                try {
                  await apiClient.put(`${root}/role-rules`, { items: rules });
                  await load();
                } catch (e) {
                  setError(e instanceof Error ? e.message : t('error'));
                } finally {
                  setBusy(false);
                }
              }}
            >
              {t('save')}
            </Button>
          </Space>
        </>
      )}
    </div>
  );
}
function TypographyTitle() {
  const { t } = useTranslation('identity');
  return <h4>{t('roles.title')}</h4>;
}
