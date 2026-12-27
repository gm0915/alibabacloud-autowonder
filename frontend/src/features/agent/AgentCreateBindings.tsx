import { useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useQuery } from '@tanstack/react-query';
import { Select } from '@/shared/ui/AdaptiveSelect';
import { Button, Empty, Input, Modal, Popconfirm } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { Table } from '@/shared/theme/ThemedTable';
import { StatusTag, type StatusColorKey } from '@/shared/ui/StatusTag';
import { AwStrokeIcon } from '@/shared/ui/AwStrokeIcon';
import { useSystemLabel } from '@/shared/i18n/systemLabels';
import { listRepos } from '@/features/repo/api';
import { listSkills } from '@/features/skill/api';
import { useEnvironmentVariables } from '@/features/environmentVariables/hooks';

export interface CreateRepoPermRow {
  repoId: number;
  repoName: string;
  permLevel: string;
  allowedBranchPatterns: string[];
}

export interface CreateSkillRow {
  skillId: number;
  skillName: string;
  type: 'SKILL' | 'MCP' | 'PLUGIN' | 'HOOK';
  version?: number;
}

export interface CreateEnvironmentVariableRow {
  id: number;
  name: string;
  description: string | null;
  descriptionLabelKey?: string | null;
}

interface AgentCreateBindingsProps {
  canManage: boolean;
  repoPerms: CreateRepoPermRow[];
  onRepoPermsChange: (rows: CreateRepoPermRow[]) => void;
  skills: CreateSkillRow[];
  onSkillsChange: (rows: CreateSkillRow[]) => void;
  environmentVariables: CreateEnvironmentVariableRow[];
  onEnvironmentVariablesChange: (rows: CreateEnvironmentVariableRow[]) => void;
}

const permLevelColorKeys: Record<string, StatusColorKey> = {
  READ: 'gray', WRITE: 'blue', ADMIN: 'violet',
};

function extractList<T>(value: T[] | { list?: T[] } | undefined): T[] {
  if (!value) return [];
  return Array.isArray(value) ? value : value.list as T[];
}

function uniqueBy<T>(items: T[], keyOf: (item: T) => string | number): T[] {
  return [...new Map(items.map(item => [keyOf(item), item])).values()];
}

/**
 * Create-page bindings stay in local state: the whole selection is submitted with POST /api/agents
 * and written to the initial draft server-side, so nothing is bound until the agent is created.
 */
export function AgentCreateBindings({
  canManage,
  repoPerms,
  onRepoPermsChange,
  skills,
  onSkillsChange,
  environmentVariables,
  onEnvironmentVariablesChange,
}: AgentCreateBindingsProps) {
  const { t } = useTranslation('agent');
  const systemLabel = useSystemLabel();

  const { data: reposRaw } = useQuery({
    queryKey: ['repos', 1, 100],
    queryFn: () => listRepos({ page: 1, size: 100 }),
    enabled: canManage,
  });
  const { data: skillsRaw } = useQuery({
    queryKey: ['skills', 1, 100],
    queryFn: () => listSkills({ page: 1, size: 100 }),
    enabled: canManage,
  });
  const environmentVariableLibrary = useEnvironmentVariables(canManage);

  const reposList = useMemo(() => extractList(reposRaw), [reposRaw]);
  const skillsList = useMemo(() => extractList(skillsRaw), [skillsRaw]);
  const availableEnvironmentVariables = useMemo(() => {
    const mounted = new Set(environmentVariables.map(variable => variable.id));
    return (environmentVariableLibrary.data ?? []).filter(variable => !mounted.has(variable.id));
  }, [environmentVariableLibrary.data, environmentVariables]);

  const [repoModalOpen, setRepoModalOpen] = useState(false);
  const [selectedRepoIds, setSelectedRepoIds] = useState<number[]>([]);
  const [selectedPermLevel, setSelectedPermLevel] = useState('READ');
  const [selectedBranchPatterns, setSelectedBranchPatterns] = useState<string[]>([]);
  const [editingRepoPerm, setEditingRepoPerm] = useState<CreateRepoPermRow | null>(null);
  const [editingPermLevel, setEditingPermLevel] = useState('READ');
  const [editingBranchPatterns, setEditingBranchPatterns] = useState<string[]>([]);
  const [skillModalOpen, setSkillModalOpen] = useState(false);
  const [selectedSkillIds, setSelectedSkillIds] = useState<number[]>([]);
  const [environmentModalOpen, setEnvironmentModalOpen] = useState(false);
  const [selectedEnvironmentVariableIds, setSelectedEnvironmentVariableIds] = useState<number[]>([]);

  if (!canManage) {
    return null;
  }

  const closeRepoModal = () => {
    setRepoModalOpen(false);
    setSelectedRepoIds([]);
    setSelectedBranchPatterns([]);
  };

  const handleAddRepo = () => {
    const added = selectedRepoIds.map(repoId => ({
      repoId,
      repoName: reposList.find(repo => repo.id === repoId)!.name,
      permLevel: selectedPermLevel,
      allowedBranchPatterns: selectedBranchPatterns,
    }));
    onRepoPermsChange(uniqueBy([...repoPerms, ...added], item => item.repoId));
    closeRepoModal();
  };

  const openEditRepoPerm = (repo: CreateRepoPermRow) => {
    setEditingRepoPerm(repo);
    setEditingPermLevel(repo.permLevel);
    setEditingBranchPatterns(repo.allowedBranchPatterns);
  };

  const handleEditRepoPerm = () => {
    const editing = editingRepoPerm as CreateRepoPermRow;
    onRepoPermsChange(repoPerms.map(repo => repo.repoId === editing.repoId
      ? { ...repo, permLevel: editingPermLevel, allowedBranchPatterns: editingBranchPatterns }
      : repo));
    setEditingRepoPerm(null);
  };

  const handleRemoveRepo = (repoId: number) => {
    onRepoPermsChange(repoPerms.filter(repo => repo.repoId !== repoId));
  };

  const handleAddSkill = () => {
    const added = selectedSkillIds.map(skillId => {
      const skill = skillsList.find(item => item.id === skillId)!;
      return {
        skillId,
        skillName: skill.name,
        type: skill.type,
        version: skill.version,
      };
    });
    onSkillsChange(uniqueBy([...skills, ...added], item => item.skillId));
    setSkillModalOpen(false);
    setSelectedSkillIds([]);
  };

  const handleRemoveSkill = (skillId: number) => {
    onSkillsChange(skills.filter(skill => skill.skillId !== skillId));
  };

  const handleMountEnvironmentVariables = () => {
    const added = selectedEnvironmentVariableIds.map(id => {
      const variable = environmentVariableLibrary.data!.find(item => item.id === id)!;
      return {
        id,
        name: variable.name,
        description: variable.description,
        descriptionLabelKey: variable.descriptionLabelKey,
      };
    });
    onEnvironmentVariablesChange(uniqueBy([...environmentVariables, ...added], item => item.id));
    setEnvironmentModalOpen(false);
    setSelectedEnvironmentVariableIds([]);
  };

  const handleRemoveEnvironmentVariable = (id: number) => {
    onEnvironmentVariablesChange(environmentVariables.filter(variable => variable.id !== id));
  };

  const permissionLabels = new Map<string, string>([
    ['READ', t('permissions.READ')], ['WRITE', t('permissions.WRITE')], ['ADMIN', t('permissions.ADMIN')],
  ]);
  const capabilityTypeLabels = new Map<string, string>([
    ['SKILL', t('capabilityTypes.SKILL')], ['MCP', t('capabilityTypes.MCP')],
    ['PLUGIN', t('capabilityTypes.PLUGIN')], ['HOOK', t('capabilityTypes.HOOK')],
  ]);
  const permissionOptions = ['READ', 'WRITE', 'ADMIN'].map(value => ({
    value, label: permissionLabels.get(value) as string,
  }));

  const repoColumns: ColumnsType<CreateRepoPermRow> = [
    { title: t('fields.repository'), dataIndex: 'repoName' },
    {
      title: t('fields.permission'), align: 'center', dataIndex: 'permLevel', width: 100,
      render: (value: string) => <StatusTag label={permissionLabels.get(value) as string} colorKey={permLevelColorKeys[value] as StatusColorKey} />,
    },
    {
      title: t('fields.commitBranches'), dataIndex: 'allowedBranchPatterns',
      render: (patterns: string[]) => patterns.length === 0
        ? <span style={{ color: 'var(--aw-text-3)' }}>{t('repository.unrestricted')}</span>
        : <span className="aw-agent-branches">{patterns.map(pattern => <StatusTag key={pattern} size="sm" colorKey="gray" className="aw-agent-mono" label={pattern} />)}</span>,
    },
    {
      title: t('fields.actions'), align: 'center', width: 72,
      render: (_: unknown, row: CreateRepoPermRow) => (
        <span className="aw-agent-ops">
          <Button type="text" size="small" className="aw-op-btn" aria-label={t('repository.editBranchesLabel', { name: row.repoName })}
            icon={<AwStrokeIcon name="edit" />} onClick={() => openEditRepoPerm(row)} />
          <Popconfirm title={t('actions.confirmRemove')} onConfirm={() => handleRemoveRepo(row.repoId)}>
            <Button type="text" size="small" danger className="aw-op-btn aw-op-btn--del" aria-label={t('repository.removeLabel', { name: row.repoName })} icon={<AwStrokeIcon name="trash" />} />
          </Popconfirm>
        </span>
      ),
    },
  ];

  const skillColumns: ColumnsType<CreateSkillRow> = [
    { title: t('fields.capability'), dataIndex: 'skillName' },
    { title: t('fields.type'), align: 'center', dataIndex: 'type', width: 110, render: (value: string) => <StatusTag label={capabilityTypeLabels.get(value) as string} colorKey="gray" /> },
    { title: t('fields.version'), align: 'center', dataIndex: 'version', width: 80, render: (value?: number) => value ?? '-' },
    {
      title: t('fields.actions'), align: 'center', width: 72,
      render: (_: unknown, row: CreateSkillRow) => (
        <Popconfirm title={t('actions.confirmRemove')} onConfirm={() => handleRemoveSkill(row.skillId)}>
          <Button type="text" size="small" danger className="aw-op-btn aw-op-btn--del" aria-label={t('capability.removeLabel', { name: row.skillName })} icon={<AwStrokeIcon name="trash" />} />
        </Popconfirm>
      ),
    },
  ];

  const environmentVariableColumns: ColumnsType<CreateEnvironmentVariableRow> = [
    { title: t('fields.variableName'), dataIndex: 'name', align: 'center', width: '36%', render: (name: string) => <span className="aw-agent-mono">{name}</span> },
    {
      title: t('fields.description'), dataIndex: 'description', align: 'left',
      render: (description: string | null, variable: CreateEnvironmentVariableRow) => {
        const text = description ? systemLabel(variable.descriptionLabelKey, description) : '';
        return text || <span style={{ color: 'var(--aw-text-3)' }}>{t('environment.noDescription')}</span>;
      },
    },
    {
      title: t('fields.actions'), align: 'center', width: 72,
      render: (_: unknown, variable: CreateEnvironmentVariableRow) => (
        <Popconfirm
          title={t('environment.confirmUnbind', { name: variable.name })}
          okText={t('actions.confirmUnbind')}
          cancelText={t('actions.cancel')}
          onConfirm={() => handleRemoveEnvironmentVariable(variable.id)}
        >
          <Button type="text" size="small" danger className="aw-op-btn aw-op-btn--del" aria-label={t('environment.unbindLabel', { name: variable.name })} icon={<AwStrokeIcon name="trash" />} />
        </Popconfirm>
      ),
    },
  ];

  return (
    <>
      <div className="aw-agent-sec" data-sec="repo">
        <div className="aw-agent-sec-title">
          {t('repository.title')}
          <span className="aw-agent-sec-acts">
            <Button size="small" icon={<AwStrokeIcon name="plus" />} onClick={() => setRepoModalOpen(true)}>
              {t('repository.add')}
            </Button>
          </span>
        </div>
        <div className="aw-agent-rel-table">
          <Table rowKey="repoId" columns={repoColumns} dataSource={repoPerms} pagination={false} size="small" />
        </div>
      </div>

      <div className="aw-agent-sec" data-sec="capability">
        <div className="aw-agent-sec-title">
          {t('capability.title')}
          <span className="aw-agent-sec-acts">
            <Button size="small" icon={<AwStrokeIcon name="plus" />} onClick={() => setSkillModalOpen(true)}>
              {t('capability.add')}
            </Button>
          </span>
        </div>
        <div className="aw-agent-sec-desc"><b>{t('capability.builtIn')}</b>{t('capability.builtInHint')}</div>
        <div className="aw-agent-rel-table">
          <Table rowKey="skillId" columns={skillColumns} dataSource={skills} pagination={false} size="small" />
        </div>
      </div>

      {/* Values are never rendered here: only names and descriptions are selectable. */}
      <div className="aw-agent-sec" data-sec="env">
        <div className="aw-agent-sec-title">
          {t('environment.title')}
          <span className="aw-agent-sec-acts">
            <Button size="small" icon={<AwStrokeIcon name="plus" />} onClick={() => setEnvironmentModalOpen(true)}>
              {t('environment.mount')}
            </Button>
          </span>
        </div>
        <div className="aw-agent-sec-desc"><b>{t('environment.draftHint')}</b>{t('environment.valueHint')}</div>
        <div className="aw-agent-rel-table">
          <Table
            rowKey="id"
            columns={environmentVariableColumns}
            dataSource={environmentVariables}
            pagination={false}
            size="small"
            locale={{ emptyText: t('environment.empty') }}
          />
        </div>
      </div>

      <Modal
        title={t('repository.addPermission')}
        open={repoModalOpen}
        onOk={handleAddRepo}
        onCancel={closeRepoModal}
        okButtonProps={{ disabled: selectedRepoIds.length === 0 }}
      >
        <div className="aw-agent-modal-field">
          <div className="aw-agent-modal-label">{t('fields.repository')}</div>
          <Select
            mode="multiple"
            aria-label={t('fields.repository')}
            placeholder={t('placeholders.repositories')}
            style={{ width: '100%' }}
            value={selectedRepoIds}
            onChange={setSelectedRepoIds}
            showSearch
            optionFilterProp="label"
            options={reposList.filter(repo => !repoPerms.some(perm => perm.repoId === repo.id))
              .map(repo => ({ value: repo.id, label: repo.name }))}
          />
        </div>
        <div className="aw-agent-modal-field">
          <div className="aw-agent-modal-label">{t('fields.permission')}</div>
          <Select
            aria-label={t('fields.permission')}
            value={selectedPermLevel}
            onChange={setSelectedPermLevel}
            style={{ width: '100%' }}
            options={permissionOptions}
          />
        </div>
        <div className="aw-agent-modal-field">
          <div className="aw-agent-modal-label">{t('fields.allowedBranches')}</div>
          <Select
            mode="tags"
            aria-label={t('fields.allowedBranches')}
            value={selectedBranchPatterns}
            onChange={setSelectedBranchPatterns}
            tokenSeparators={[',']}
            style={{ width: '100%' }}
            placeholder={t('placeholders.branches')}
            maxCount={32}
          />
        </div>
      </Modal>

      <Modal
        title={t('repository.editPermission')}
        open={editingRepoPerm !== null}
        onOk={handleEditRepoPerm}
        onCancel={() => setEditingRepoPerm(null)}
      >
        <div className="aw-agent-modal-field">
          <div className="aw-agent-modal-label">{t('fields.repository')}</div>
          <Input value={editingRepoPerm?.repoName} disabled />
        </div>
        <div className="aw-agent-modal-field">
          <div className="aw-agent-modal-label">{t('fields.permission')}</div>
          <Select
            aria-label={t('fields.permission')}
            value={editingPermLevel}
            onChange={setEditingPermLevel}
            style={{ width: '100%' }}
            options={permissionOptions}
          />
        </div>
        <div className="aw-agent-modal-field">
          <div className="aw-agent-modal-label">{t('fields.allowedBranches')}</div>
          <Select
            mode="tags"
            aria-label={t('fields.allowedBranches')}
            value={editingBranchPatterns}
            onChange={setEditingBranchPatterns}
            tokenSeparators={[',']}
            style={{ width: '100%' }}
            placeholder={t('placeholders.editBranches')}
            maxCount={32}
          />
        </div>
      </Modal>

      <Modal
        title={t('capability.add')}
        open={skillModalOpen}
        onOk={handleAddSkill}
        onCancel={() => {
          setSkillModalOpen(false);
          setSelectedSkillIds([]);
        }}
        okButtonProps={{ disabled: selectedSkillIds.length === 0 }}
      >
        <Select
          mode="multiple"
          aria-label={t('fields.capability')}
          placeholder={t('placeholders.capabilities')}
          style={{ width: '100%' }}
          value={selectedSkillIds}
          onChange={setSelectedSkillIds}
          showSearch
          optionFilterProp="label"
          options={skillsList.filter(skill => !skills.some(item => item.skillId === skill.id))
            .map(skill => ({
              value: skill.id,
              label: t('namedLabel', { name: skill.name, label: capabilityTypeLabels.get(skill.type) as string }),
            }))}
        />
      </Modal>

      <Modal
        title={t('environment.mount')}
        open={environmentModalOpen}
        okText={t('actions.mount')}
        cancelText={t('actions.cancel')}
        onOk={handleMountEnvironmentVariables}
        onCancel={() => {
          setEnvironmentModalOpen(false);
          setSelectedEnvironmentVariableIds([]);
        }}
        okButtonProps={{ disabled: selectedEnvironmentVariableIds.length === 0 }}
      >
        {environmentVariableLibrary.isError ? (
          <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('errors.libraryLoad')} />
        ) : availableEnvironmentVariables.length === 0 && !environmentVariableLibrary.isLoading ? (
          <Empty
            image={Empty.PRESENTED_IMAGE_SIMPLE}
            description={(environmentVariableLibrary.data!.length === 0)
              ? t('environment.libraryEmpty')
              : t('environment.allMounted')}
          />
        ) : (
          <Select
            mode="multiple"
            aria-label={t('fields.selectVariable')}
            showSearch
            loading={environmentVariableLibrary.isLoading}
            placeholder={t('placeholders.variables')}
            optionFilterProp="label"
            style={{ width: '100%' }}
            value={selectedEnvironmentVariableIds}
            onChange={setSelectedEnvironmentVariableIds}
            options={availableEnvironmentVariables.map(variable => ({
              value: variable.id,
              label: variable.description
                ? t('environment.variableOption', { name: variable.name, description: systemLabel(variable.descriptionLabelKey, variable.description) })
                : variable.name,
            }))}
          />
        )}
      </Modal>
    </>
  );
}