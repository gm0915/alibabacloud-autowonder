import { useTranslation } from 'react-i18next';
import { useLocalizedValidation } from '@/shared/i18n/useLocalizedValidation';
import { SkillReferencesModal } from './SkillReferencesModal';
import { ApiError, ErrorCodes } from '@/shared/types/common';
import { formatDateTime as formatSharedDateTime, formatNumber } from '@/shared/i18n/format';
import { i18n } from '@/shared/i18n';
import { PageHead } from '@/shared/ui/PageHead';
import { Toolbar } from '@/shared/ui/Toolbar';
import { EmptyState } from '@/shared/ui/EmptyState';
import { usePageSizePreference } from '@/shared/lib/usePageSizePreference';
import { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import type { AriaAttributes, Key, ReactNode } from 'react';
import { Select } from '@/shared/ui/AdaptiveSelect';
import {
  Collapse, Tag, Button, Space, Segmented, Modal, Form, Input, Popconfirm, message,
  Radio, Alert, Typography, Descriptions, Divider, InputNumber, Checkbox, Tooltip, Tree, TreeSelect, Spin } from 'antd';
import { Table } from '@/shared/theme/ThemedTable';
import { useDisplayMode } from '@/shared/layout/DisplayModeProvider';
import { FolderOpenOutlined, CloseCircleFilled, MinusCircleOutlined, FullscreenOutlined, FullscreenExitOutlined } from '@ant-design/icons';
import { AwStrokeIcon } from '@/shared/ui/AwStrokeIcon';
import { useQuery, useMutation, useQueryClient } from '@tanstack/react-query';
import {
  listSkills, createSkill, updateSkill, deleteSkill, createSkillFromPackage, updateSkillPackage, updateSkillDisplay,
  testSkillConnection, getSkillPackageFiles, getSkillPackageFile, downloadSkillPackage, inspectSkillPackage,
  listCategories, createCategory, updateCategory, deleteCategory, setSkillCategory,
  batchSetSkillCategory, listAllSkills,
} from './api';
import type {
  Skill, SkillConnectionTestResult, SkillPackageFile, SkillPackageFileContent,
  Category, BatchSkillCategoryResult,
} from './api';
import type { ColumnsType } from 'antd/es/table';
import type { CheckboxProps } from 'antd';
import type { DataNode } from 'antd/es/tree';
import { buildDirectoryZip, buildPackageTree, formatBytes } from './skillPackage';
import { MarkdownView } from '@/shared/ui/MarkdownView';
import { EllipsisText } from '@/shared/ui/EllipsisText';
import { useAccessCommand } from '@/shared/auth/useAccessCommand';
import { useAuthStore } from '@/shared/auth/store';
import { listExecutors } from '@/features/executor/api';
import type { ExecutorVO } from '@/features/executor/api';
import {
  buildCategoryTree, buildCategorySkillGroups, categoryMoveExclusions,
} from './categoryTree';
import type { CategoryNode, CategorySkillGroup } from './categoryTree';
import {
  isCategoryGroupingEnabled, setCategoryGroupingEnabled,
} from './categoryDisplayPreference';
import './SkillListPage.css';

function skillTypeLabel(type: string): string {
  switch (type) {
    case 'MCP': return i18n.t('skill:types.mcp');
    case 'SKILL': return i18n.t('skill:types.skill');
    case 'PLUGIN': return i18n.t('skill:types.plugin');
    case 'HOOK': return i18n.t('skill:types.hook');
    default: return type;
  }
}

const typeColor: Record<string, string> = {
  MCP: 'blue', SKILL: 'green', PLUGIN: 'orange', HOOK: 'purple',
};

const MAX_SKILL_PACKAGE_BYTES = 100 * 1024 * 1024;
const AUTHORIZATION_MASK = '********';

// antd Select 对 null/undefined 值会按空值处理，分类下拉用字符串哨兵表示「未分类」，
// 提交时再换算回显式 null（取消打标）。
const UNCATEGORIZED = 'none';
const UNCATEGORIZED_GROUP_KEY = 'uncategorized';

/** 列表、详情与编辑默认值：展示字段缺失时回退到技术名称/包解析描述（兼容旧响应）。 */
function skillDisplayName(skill: Skill): string {
  return skill.displayName ?? skill.name;
}

function skillDisplayDescription(skill: Skill): string {
  return skill.displayDescription ?? skill.description ?? '';
}

function categoryTarget(value: unknown): number | null {
  return value == null || value === UNCATEGORIZED ? null : Number(value);
}

const DISPLAY_NAME_MAX_LENGTH = 128;
const DISPLAY_DESCRIPTION_MAX_LENGTH = 2048;

/** 与后端 SkillDisplaySupport 一致，按 Unicode code point 计长度（emoji 算 1 个字符）。 */
function displayCodePointLength(value: string): number {
  return Array.from(value).length;
}

function isValidDisplayDraft(displayName: string, displayDescription: string): boolean {
  const trimmedName = displayName.trim();
  return displayCodePointLength(trimmedName) >= 1
    && displayCodePointLength(trimmedName) <= DISPLAY_NAME_MAX_LENGTH
    && displayCodePointLength(displayDescription) <= DISPLAY_DESCRIPTION_MAX_LENGTH;
}

// useQuery 未决/失败时的兜底必须是稳定引用：若每次渲染都新建 []，
// 依赖 categories 的 useEffect 会每轮都触发 setState，形成无限重渲染。
const NO_CATEGORIES: Category[] = [];

function accessLabel(record: Skill) {
  if (record.sourceType === 'OSS_ZIP') {
    if (record.type === 'HOOK') return i18n.t('skill:access.hook');
    return i18n.t('skill:access.package');
  }
  if (record.type === 'SKILL') {
    return i18n.t('skill:access.builtin');
  }
  return i18n.t('skill:access.command');
}

/** 与后端 packageRef 的前置校验保持一致：只有存在 packageOssRef 的 OSS_ZIP 才有包可看。 */
function isPackageSkill(skill: Skill | null): skill is Skill {
  return !!skill && skill.sourceType === 'OSS_ZIP' && !!skill.packageOssRef;
}

function isMarkdown(path: string): boolean {
  return /\.(md|markdown)$/i.test(path);
}

function errorMessage(error: unknown): string {
  return error instanceof Error && error.message ? error.message : i18n.t('skill:errors.operation');
}

export function SkillListPage() {
  const { isMobile } = useDisplayMode();
  const { t } = useTranslation('skill');
  const filterTypeOptions = [
    { value: '', label: t('all') },
    { value: 'SKILL', label: t('types.skill') },
    { value: 'MCP', label: t('types.mcp') },
    { value: 'HOOK', label: t('types.hook') },
  ];

  const creatableTypeOptions = [
    { value: 'SKILL', label: t('types.skill') },
    { value: 'MCP', label: t('types.mcp') },
    { value: 'HOOK', label: t('types.hook') },
  ];

  const queryClient = useQueryClient();
  const runWithAccess = useAccessCommand();
  const [page, setPage] = useState(1);
  const [size, setSize] = usePageSizePreference('autowonder.skills.pageSize', [10, 20, 50, 100], 10);
  const [typeFilter, setTypeFilter] = useState('');

  const [formOpen, setFormOpen] = useState(false);
  const [editingSkill, setEditingSkill] = useState<Skill | null>(null);
  const [detailSkill, setDetailSkill] = useState<Skill | null>(null);
  const [pendingDeleteId, setPendingDeleteId] = useState<number | null>(null);
  const [referenceTarget, setReferenceTarget] = useState<{
    skill: { id: number; name: string };
    workspaceId: number | null;
    returnFocus: HTMLElement | null;
  } | null>(null);
  const [connectionResults, setConnectionResults] = useState<Record<number, SkillConnectionTestResult>>({});
  const [toolListResult, setToolListResult] = useState<SkillConnectionTestResult | null>(null);
  const [testingSkillId, setTestingSkillId] = useState<number | null>(null);
  const [testTargetSkill, setTestTargetSkill] = useState<Skill | null>(null);
  const [testExecutorId, setTestExecutorId] = useState<number | undefined>();
  const [accessMode, setAccessMode] = useState<'manual' | 'package'>('manual');
  const [packageReading, setPackageReading] = useState(false);
  const [packageStatus, setPackageStatus] = useState<'none' | 'reading' | 'ready' | 'failed'>('none');
  const [packageError, setPackageError] = useState<string | null>(null);
  const [inspectedMeta, setInspectedMeta] = useState<{ name: string; description: string } | null>(null);
  const [selectionSnapshot, setSelectionSnapshot] = useState<{
    displayName: string;
    displayDescription: string;
  } | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const submittingRef = useRef(false);
  const savedSignatureRef = useRef<string | null>(null);
  const pendingSuccessRef = useRef<string | null>(null);
  const followingDisplayRef = useRef({ name: true, description: true });
  const displayDefaultsRef = useRef({ name: '', description: '' });
  const packageSelectionSeq = useRef(0);
  const [zipFile, setZipFile] = useState<File | null>(null);
  const fileInputRef = useRef<HTMLInputElement | null>(null);
  const zipInputRef = useRef<HTMLInputElement | null>(null);
  const [form] = Form.useForm();
  useLocalizedValidation(form);
  const selectedType = Form.useWatch('type', form);
  const isRuntimeHook = selectedType === 'HOOK';
  const editingPackageSkill = Boolean(
    editingSkill && editingSkill.type === 'SKILL' && editingSkill.sourceType === 'OSS_ZIP',
  );
  const skillPackageForm = selectedType === 'SKILL' && accessMode === 'package';
  const skillTypeSelected = selectedType === 'SKILL';
  const packageStateReady = packageStatus === 'ready';
  const packageStateFailed = packageStatus === 'failed';
  const packageTechnicalName = packageStateReady && inspectedMeta
    ? inspectedMeta.name
    : editingPackageSkill && editingSkill
      ? editingSkill.name
      : inspectedMeta?.name ?? '';

  const [packageFiles, setPackageFiles] = useState<SkillPackageFile[]>([]);
  const [packageFilesLoading, setPackageFilesLoading] = useState(false);
  const [packageFilesError, setPackageFilesError] = useState<{ message?: string } | null>(null);
  const [selectedPackagePath, setSelectedPackagePath] = useState<string | null>(null);
  const [packageFileContent, setPackageFileContent] = useState<SkillPackageFileContent | null>(null);
  const [packageFileLoading, setPackageFileLoading] = useState(false);
  const [downloadingPackage, setDownloadingPackage] = useState(false);
  const [packageFullscreen, setPackageFullscreen] = useState(false);
  const detailTreeRef = useRef<HTMLDivElement | null>(null);
  const detailPreviewRef = useRef<HTMLDivElement | null>(null);
  const fullscreenTriggerRef = useRef<HTMLButtonElement | null>(null);
  const fullscreenExitRef = useRef<HTMLButtonElement | null>(null);
  const detailScrollMemory = useRef({ tree: 0, preview: 0 });
  // 单文件内容请求的自增序号：用于作废在途响应，避免跨技能同名文件（如 SKILL.md）乱序返回时渲染错内容
  const packageFileRequestSeq = useRef(0);

  const workspaceId = useAuthStore((s) => s.currentWorkspace?.id ?? null);
  const currentUserId = useAuthStore((s) => s.user?.id ?? null);
  // 「按分类展示」按用户 + 项目维度持久化；默认关闭，保持原有平铺表格
  const [groupByCategory, setGroupByCategory] = useState(
    () => isCategoryGroupingEnabled(workspaceId, currentUserId),
  );
  const [categoryManageOpen, setCategoryManageOpen] = useState(false);
  const [editingCategoryId, setEditingCategoryId] = useState<number | null>(null);
  const [pendingDeleteCategoryId, setPendingDeleteCategoryId] = useState<number | null>(null);
  const [categoryExpandedKeys, setCategoryExpandedKeys] = useState<Key[]>([]);
  const [collapsedGroupKeys, setCollapsedGroupKeys] = useState<ReadonlySet<string>>(() => new Set());
  const [categoryForm] = Form.useForm();
  useLocalizedValidation(categoryForm);
  const [selectedRowKeys, setSelectedRowKeys] = useState<Key[]>([]);
  const [batchCategoryOpen, setBatchCategoryOpen] = useState(false);
  const [batchCategoryValue, setBatchCategoryValue] = useState<string>(UNCATEGORIZED);
  const [batchApplying, setBatchApplying] = useState(false);
  const [savingCategoryIds, setSavingCategoryIds] = useState<number[]>([]);
  const [activeCategorySkillId, setActiveCategorySkillId] = useState<number | null>(null);
  useEffect(() => {
    setActiveCategorySkillId(null);
  }, [workspaceId, currentUserId, page, typeFilter, groupByCategory]);

  // 切换项目 / 账号后重新读取各自的展示偏好
  useEffect(() => {
    setGroupByCategory(isCategoryGroupingEnabled(workspaceId, currentUserId));
  }, [workspaceId, currentUserId]);

  const { data, isLoading } = useQuery({
    queryKey: ['skills', page, size, typeFilter],
    queryFn: () => listSkills({ page, size, type: typeFilter || undefined }),
    enabled: !groupByCategory,
  });
  const skills = data?.list ?? [];
  const total = data?.total ?? 0;
  const { data: executors = [] } = useQuery<ExecutorVO[]>({ queryKey: ['executors'], queryFn: () => listExecutors() });

  // 分类数据供打标下拉、管理弹窗与分组视图共用；页面挂载即拉取（只读接口）
  const { data: categories = NO_CATEGORIES } = useQuery<Category[]>({ queryKey: ['categories'], queryFn: () => listCategories() });
  // 分组视图按完整筛选结果分组，单独翻页取全量；平铺视图仍走分页查询
  const { data: groupedSkills = [], isLoading: groupedSkillsLoading } = useQuery({
    queryKey: ['skills', 'all', typeFilter],
    queryFn: () => listAllSkills(typeFilter || undefined),
    enabled: groupByCategory,
  });

  const invalidate = () => queryClient.invalidateQueries({ queryKey: ['skills'] });
  useEffect(() => {
    if (referenceTarget && workspaceId !== referenceTarget.workspaceId) {
      setReferenceTarget(null);
    }
  }, [workspaceId, referenceTarget]);
  const invalidateCategories = () => queryClient.invalidateQueries({ queryKey: ['categories'] });

  const categoryTreeData = useMemo(() => buildCategoryTree(categories), [categories]);
  const categoryGrouping = useMemo(
    () => buildCategorySkillGroups(categoryTreeData, groupedSkills),
    [categoryTreeData, groupedSkills],
  );
  const categorySelectOptions = useMemo(() => [
    { value: UNCATEGORIZED, label: i18n.t('skill:uncategorized') },
    ...categories.map((category) => ({
      value: String(category.id),
      label: category.path || category.name,
    })),
  ], [categories, t]);

  const categorySelectTree = useMemo(() => {
    interface SelectTreeNode {
      value: string;
      title: string;
      path: string;
      children?: SelectTreeNode[];
    }
    const toSelectTree = (nodes: CategoryNode[]): SelectTreeNode[] => nodes.map((node) => ({
      value: String(node.id),
      title: node.name,
      path: node.path || node.name,
      children: node.children.length ? toSelectTree(node.children) : undefined,
    }));
    return toSelectTree(categoryTreeData);
  }, [categoryTreeData]);

  const startCreateCategory = (parentId?: number | null) => {
    setEditingCategoryId(null);
    setPendingDeleteCategoryId(null);
    categoryForm.resetFields();
    categoryForm.setFieldsValue({
      parentId: parentId == null ? UNCATEGORIZED : String(parentId),
    });
  };

  const editCategory = (id: number) => {
    const category = categories.find((item) => item.id === id);
    if (!category) return;
    setEditingCategoryId(id);
    setPendingDeleteCategoryId(null);
    categoryForm.setFieldsValue({
      name: category.name,
      parentId: category.parentId == null ? UNCATEGORIZED : String(category.parentId),
      description: category.description || '',
    });
  };

  // 修改分类时上级选项要排除自身及其后代，防止移动到自己的子树下形成环
  const parentCategoryOptions = useMemo(() => {
    const blocked = editingCategoryId != null
      ? categoryMoveExclusions(categories, editingCategoryId)
      : new Set<number>();
    const filterNodes = (nodes: typeof categorySelectTree): typeof categorySelectTree => nodes
      .filter((node) => !blocked.has(Number(node.value)))
      .map((node) => ({
        ...node,
        children: node.children ? filterNodes(node.children) : undefined,
      }));
    return [
      { value: UNCATEGORIZED, title: i18n.t('skill:category.top'), path: i18n.t('skill:category.top') },
      ...filterNodes(categorySelectTree),
    ];
  }, [categories, categorySelectTree, editingCategoryId, t]);

  // 分类树变更（新增/删除/移动）后默认全部展开，方便继续维护
  useEffect(() => {
    setCategoryExpandedKeys(categories.map((category) => category.id));
  }, [categories]);

  // 分类目录保留纯数据，选中行通过 titleRender 展示删除入口。
  const manageTreeData = useMemo(() => {
    const toTreeData = (nodes: CategoryNode[]): DataNode[] => nodes.map((node) => ({
      key: node.id,
      title: node.name,
      children: node.children.length > 0 ? toTreeData(node.children) : undefined,
    }));
    return toTreeData(categoryTreeData);
  }, [categoryTreeData]);

  const handleToggleGroupByCategory = (checked: boolean) => {
    setGroupByCategory(checked);
    setCategoryGroupingEnabled(workspaceId, currentUserId, checked);
    setSelectedRowKeys([]);
  };

  const openCategoryManage = () => {
    runWithAccess('ADMIN', i18n.t('skill:category.manage'), () => {
      startCreateCategory(null);
      setCategoryManageOpen(true);
    });
  };

  const toggleGroup = (key: string) => setCollapsedGroupKeys((previous) => {
    const next = new Set(previous);
    if (next.has(key)) next.delete(key);
    else next.add(key);
    return next;
  });

  // 分组卡沿用数字员工列表：一组一个外框，组头白底无分割线，组间 20px。
  const groupSection = (key: string, name: string, count: number, body: ReactNode, depth = 0): ReactNode => {
    const expanded = isMobile || !collapsedGroupKeys.has(key);
    return (
      <section
        key={key}
        className={`aw-skill-group${depth > 0 ? ' is-nested' : ''}${expanded ? '' : ' is-collapsed'}`}
      >
        <header className="aw-skill-group-header" onClick={isMobile ? undefined : () => toggleGroup(key)}>
          {!isMobile && <button
            type="button"
            className="aw-skill-group-caret"
            aria-expanded={expanded}
            aria-label={t('category.toggleGroup', { name })}
            onClick={(event) => { event.stopPropagation(); toggleGroup(key); }}
          >
            <AwStrokeIcon name={expanded ? 'chev-d' : 'chev-r'} size={14} />
          </button>}
          <strong>{name}</strong>
          <span className="aw-skill-group-count">{t('items', { count })}</span>
        </header>
        {expanded && <div className="aw-skill-group-body">{body}</div>}
      </section>
    );
  };

  const renderCategorySection = (group: CategorySkillGroup, depth = 0): ReactNode => groupSection(
    `category-${group.category.id}`,
    group.category.name,
    group.totalCount,
    <>
      {group.direct.length > 0 && (
        <Table
          rowKey="id"
          mobileOpen={record => setDetailSkill(record)}
          columns={columns}
          dataSource={group.direct}
          pagination={false}
          scroll={{ x: 1000 }}
        />
      )}
      {group.children.length > 0 && (
        <div className="aw-skill-subgroups">
          {group.children.map((child) => renderCategorySection(child, depth + 1))}
        </div>
      )}
    </>,
    depth,
  );

  const renderGroupedView = (): ReactNode => {
    // 首次加载时由外层 Spin 呈现加载态，避免闪现「暂无能力」空态
    if (groupedSkillsLoading && groupedSkills.length === 0) return null;
    if (categoryGrouping.groups.length === 0 && categoryGrouping.uncategorized.length === 0) {
      return <EmptyState icon={<AwStrokeIcon name="bulb" size={20} />} title={t('empty')} />;
    }
    return (
      <>
        <div className="aw-skill-groups">
          {categoryGrouping.groups.map((group) => renderCategorySection(group))}
          {categoryGrouping.uncategorized.length > 0 && groupSection(
            UNCATEGORIZED_GROUP_KEY,
            i18n.t('skill:uncategorized'),
            categoryGrouping.uncategorized.length,
            <Table
              rowKey="id"
              mobileOpen={record => setDetailSkill(record)}
              columns={columns}
              dataSource={categoryGrouping.uncategorized}
              pagination={false}
              scroll={{ x: 1000 }}
            />,
          )}
        </div>
        <Typography.Text type="secondary" className="aw-skill-group-summary">
          {t('grouped', { count: groupedSkills.length })}
        </Typography.Text>
      </>
    );
  };

  const closeDetail = () => {
    setDetailSkill(null);
    setPackageFiles([]);
    setPackageFilesError(null);
    setSelectedPackagePath(null);
    setPackageFileContent(null);
  };

  // 打开详情时才拉目录树。cancelled 标志防止快速切换技能时旧响应覆盖新技能的包内容。
  useEffect(() => {
    // 同时作废上一个技能仍在途的单文件内容请求，否则它返回后会写进新技能的预览面板
    packageFileRequestSeq.current += 1;
    setPackageFullscreen(false);
    setPackageFiles([]);
    setPackageFilesError(null);
    setSelectedPackagePath(null);
    setPackageFileContent(null);
    setPackageFileLoading(false);
    if (!isPackageSkill(detailSkill)) {
      setPackageFilesLoading(false);
      return;
    }
    let cancelled = false;
    setPackageFilesLoading(true);
    getSkillPackageFiles(detailSkill.id)
      .then((result) => {
        if (!cancelled) setPackageFiles(result.files ?? []);
      })
      .catch((error) => {
        if (!cancelled) setPackageFilesError(error instanceof Error && error.message ? { message: error.message } : {});
      })
      .finally(() => {
        if (!cancelled) setPackageFilesLoading(false);
      });
    return () => { cancelled = true; };
  }, [detailSkill]);

  const packageEntryMap = useMemo(
    () => new Map(packageFiles.map((file) => [file.path, file])),
    [packageFiles],
  );
  const packageTree = useMemo(() => buildPackageTree(packageFiles), [packageFiles, t]);
  const selectedPackageEntry = selectedPackagePath ? packageEntryMap.get(selectedPackagePath) ?? null : null;

  const handlePackageSelect = async (keys: Key[]) => {
    const path = keys.length > 0 ? String(keys[0]) : null;
    // 取号即作废此前所有在途请求：先发出但后返回的响应不得覆盖当前选中项
    const seq = ++packageFileRequestSeq.current;
    const stale = () => seq !== packageFileRequestSeq.current;
    setSelectedPackagePath(path);
    setPackageFileContent(null);
    setPackageFileLoading(false);
    if (!path || !detailSkill) return;
    const entry = packageEntryMap.get(path);
    // 目录只展开层级；图片与二进制只展示元信息，不请求内容
    if (!entry || entry.dir || entry.kind !== 'TEXT') return;
    setPackageFileLoading(true);
    try {
      const content = await getSkillPackageFile(detailSkill.id, path);
      if (!stale()) setPackageFileContent(content);
    } catch (error) {
      if (!stale()) message.error(errorMessage(error));
    } finally {
      if (!stale()) setPackageFileLoading(false);
    }
  };

  const handleDownloadPackage = async () => {
    if (!detailSkill) return;
    setDownloadingPackage(true);
    try {
      await downloadSkillPackage(detailSkill.id, detailSkill.packageFileName);
    } catch (error) {
      message.error(errorMessage(error));
    } finally {
      setDownloadingPackage(false);
    }
  };

  const renderPackagePreview = () => {
    if (!selectedPackagePath || !selectedPackageEntry) {
      return <Typography.Text type="secondary">{i18n.t('skill:package.selectPreview')}</Typography.Text>;
    }
    if (selectedPackageEntry.dir) {
      const prefix = `${selectedPackagePath}/`;
      const childCount = packageFiles.filter((file) => file.path.startsWith(prefix)
        && !file.path.substring(prefix.length).includes('/')).length;
      return (
        <Space direction="vertical" size={4}>
          <Typography.Text strong>{selectedPackagePath}</Typography.Text>
          <Typography.Text type="secondary">{t('package.directoryCount', { count: childCount })}</Typography.Text>
        </Space>
      );
    }
    if (selectedPackageEntry.kind !== 'TEXT') {
      return (
        <Space direction="vertical" size={4}>
          <Typography.Text strong>{selectedPackageEntry.name}</Typography.Text>
          <Typography.Text type="secondary">
            {t('package.noPreview', { kind: selectedPackageEntry.kind === 'IMAGE' ? t('package.image') : t('package.binary'), size: formatBytes(selectedPackageEntry.size) })}
          </Typography.Text>
        </Space>
      );
    }
    if (packageFileLoading) {
      return <Spin />;
    }
    if (!packageFileContent) {
      return <Typography.Text type="secondary">{i18n.t('skill:package.loadFailed')}</Typography.Text>;
    }
    return isMarkdown(packageFileContent.path) ? (
      <MarkdownView content={packageFileContent.content} />
    ) : (
      // pre 的 UA 默认 white-space:pre 会关闭折行，超长行会撑破弹窗，这里强制折行
      <pre style={{
        margin: 0,
        whiteSpace: 'pre-wrap',
        wordBreak: 'break-word',
        fontFamily: 'ui-monospace, SFMono-Regular, Menlo, Consolas, monospace',
        fontSize: 'var(--aw-fs-table)',
      }}>
        {packageFileContent.content}
      </pre>
    );
  };

  const openPackageFullscreen = () => {
    detailScrollMemory.current = {
      tree: detailTreeRef.current?.scrollTop ?? 0,
      preview: detailPreviewRef.current?.scrollTop ?? 0,
    };
    setPackageFullscreen(true);
  };

  const closePackageFullscreen = () => setPackageFullscreen(false);

  // 全屏打开期间详情内的包内容被卸载（避免双份 DOM 与重复 testid），关闭后重新挂载，
  // 并在布局阶段恢复树与内容的滚动位置，避免首帧闪回顶部。
  useLayoutEffect(() => {
    if (packageFullscreen) return;
    const memory = detailScrollMemory.current;
    if (detailTreeRef.current) detailTreeRef.current.scrollTop = memory.tree;
    if (detailPreviewRef.current) detailPreviewRef.current.scrollTop = memory.preview;
  }, [packageFullscreen]);

  const renderPackageTreePanel = (isFullscreen: boolean) => (
    <div
      ref={isFullscreen ? undefined : detailTreeRef}
      data-testid={isFullscreen ? 'skill-package-fullscreen-tree' : 'skill-package-tree'}
      className={`aw-skill-package-tree${isFullscreen ? ' is-fullscreen' : ''}`}
    >
      {packageTree.length > 0 ? (
        <Tree
          treeData={packageTree}
          selectedKeys={selectedPackagePath ? [selectedPackagePath] : []}
          onSelect={handlePackageSelect}
          showLine
          blockNode
          defaultExpandAll
        />
      ) : packageFilesLoading || packageFilesError ? null : (
        // 清单拉取失败时上方已有错误 Alert，再显示空态会被误读为包本身没内容
        <Typography.Text type="secondary">{t('package.empty')}</Typography.Text>
      )}
    </div>
  );

  const renderPackagePreviewPanel = (isFullscreen: boolean) => (
    <div
      ref={isFullscreen ? undefined : detailPreviewRef}
      data-testid={isFullscreen ? 'skill-package-fullscreen-preview' : 'skill-package-preview'}
      className={`aw-skill-package-preview${isFullscreen ? ' is-fullscreen' : ''}`}
    >
      {renderPackagePreview()}
    </div>
  );

  const fullscreenPackageName = detailSkill
    ? detailSkill.packageFileName
      || detailSkill.packageOssRef?.split('/').filter(Boolean).pop()
      || detailSkill.name
    : '';
  const fullscreenTitle = `${t('package.contents')} · ${fullscreenPackageName}`;

  // 成功后的收尾（关表单、提示、刷新）统一放在 handleSubmit：保存能力后还要链式设置分类，
  // 若在各 mutation 的 onSuccess 里各自处理，无法保证两条请求的先后与失败提示；
  // 列表刷新必须无条件执行——分类未变时 applyCategoryTag 不会刷新，再次编辑会读到旧行。
  const createMut = useMutation({ mutationFn: createSkill });

  const updateMut = useMutation({
    mutationFn: ({ id, data: d }: { id: number; data: Parameters<typeof updateSkill>[1] }) => updateSkill(id, d),
  });

  const createPackageMut = useMutation({
    mutationFn: ({ file, metadata }: { file: File; metadata: Parameters<typeof createSkillFromPackage>[1] }) => createSkillFromPackage(file, metadata),
  });

  const updatePackageMut = useMutation({
    mutationFn: ({ id, file, metadata }: { id: number; file: File; metadata: Parameters<typeof updateSkillPackage>[2] }) => updateSkillPackage(id, file, metadata),
  });

  const updateDisplayMut = useMutation({
    mutationFn: ({ id, data }: { id: number; data: Parameters<typeof updateSkillDisplay>[1] }) => updateSkillDisplay(id, data),
  });

  const createCategoryMut = useMutation({
    mutationFn: createCategory,
    onError: (error) => message.error(errorMessage(error)),
  });

  const updateCategoryMut = useMutation({
    mutationFn: ({ id, data }: {
      id: number;
      data: Parameters<typeof updateCategory>[1];
    }) => updateCategory(id, data),
    onError: (error) => message.error(errorMessage(error)),
  });

  const deleteCategoryMut = useMutation({
    mutationFn: deleteCategory,
    onSuccess: () => {
      // 分类增删改会改变能力列表里的分类路径回显，技能查询要一并失效
      invalidateCategories();
      invalidate();
      message.success(i18n.t('skill:category.deleted'));
    },
    onError: (error) => message.error(errorMessage(error)),
  });

  const deleteMut = useMutation({
    mutationFn: ({ skill }: { skill: Skill; workspaceId: number | null }) => deleteSkill(skill.id),
    onSuccess: (_data, variables) => {
      invalidate();
      setPendingDeleteId((current) => (current === variables.skill.id ? null : current));
      message.success(i18n.t('skill:deleted'));
    },
    onError: (error, variables) => {
      setPendingDeleteId((current) => (current === variables.skill.id ? null : current));
      if (error instanceof ApiError && error.code === ErrorCodes.SKILL_DELETE_IN_USE) {
        const currentWorkspaceId = useAuthStore.getState().currentWorkspace?.id ?? null;
        if (currentWorkspaceId !== variables.workspaceId) return;
        const trigger = document.querySelector<HTMLElement>(
          `[data-skill-delete-id="${variables.skill.id}"]`,
        );
        setReferenceTarget({
          skill: { id: variables.skill.id, name: variables.skill.name },
          workspaceId: variables.workspaceId,
          returnFocus: trigger,
        });
        return;
      }
      const serverMessage = error instanceof Error && error.message.trim() ? error.message.trim() : '';
      message.error(serverMessage || i18n.t('skill:references.deleteFailed'));
    },
  });

  const testConnectionMut = useMutation({
    mutationFn: ({ skillId, executorId }: { skillId: number; executorId?: number }) => testSkillConnection(skillId, executorId),
    onSuccess: (result, variables) => {
      setConnectionResults((prev) => ({ ...prev, [variables.skillId]: result }));
      if (result.success) {
        message.success(formatConnectionResult(result));
      } else {
        message.error(formatConnectionResult(result));
      }
    },
    onError: (error, variables) => {
      const result: SkillConnectionTestResult = error instanceof Error && error.message
        ? { success: false, message: error.message }
        : { success: false, message: '', ownedFailureCode: 'CONNECTION_FAILED' };
      setConnectionResults((prev) => ({ ...prev, [variables.skillId]: result }));
      message.error(formatConnectionResult(result));
    },
    onSettled: () => setTestingSkillId(null),
  });

  const resetPackageSelection = () => {
    packageSelectionSeq.current += 1;
    setPackageReading(false);
    setPackageStatus('none');
    setPackageError(null);
    setZipFile(null);
    setInspectedMeta(null);
    setSelectionSnapshot(null);
  };

  const openCreate = () => {
    runWithAccess('READ_WRITE', i18n.t('skill:create'), () => {
      setEditingSkill(null);
      setAccessMode('manual');
      resetPackageSelection();
      displayDefaultsRef.current = { name: '', description: '' };
      followingDisplayRef.current = { name: true, description: true };
      savedSignatureRef.current = null;
      pendingSuccessRef.current = null;
      submittingRef.current = false;
      setSubmitting(false);
      form.resetFields();
      form.setFieldsValue({ type: 'SKILL', displayName: '', displayDescription: '', categoryId: UNCATEGORIZED });
      setFormOpen(true);
    });
  };

  const openEdit = (skill: Skill) => {
    runWithAccess('READ_WRITE', i18n.t('skill:edit'), () => {
      setEditingSkill(skill);
      setAccessMode(skill.sourceType === 'OSS_ZIP' ? 'package' : 'manual');
      resetPackageSelection();
      displayDefaultsRef.current = { name: skill.name, description: skill.description ?? '' };
      followingDisplayRef.current = {
        name: skillDisplayName(skill).trim() === skill.name.trim(),
        description: skillDisplayDescription(skill) === (skill.description ?? ''),
      };
      savedSignatureRef.current = null;
      pendingSuccessRef.current = null;
      submittingRef.current = false;
      setSubmitting(false);
      let mcpConfig: Record<string, unknown> = {};
      if (skill.type === 'MCP') {
        try {
          mcpConfig = JSON.parse(skill.installSpec || '{}') as Record<string, unknown>;
        } catch {
          mcpConfig = {};
        }
      }
      form.setFieldsValue({
        type: skill.type,
        name: skill.name,
        displayName: skillDisplayName(skill),
        displayDescription: skillDisplayDescription(skill),
        installSpec: skill.installSpec,
        description: skill.description ?? '',
        categoryId: skill.categoryId == null ? UNCATEGORIZED : String(skill.categoryId),
        mcpTransport: mcpConfig.transport || 'http',
        mcpUrl: mcpConfig.url,
        mcpCommand: mcpConfig.command,
        mcpArgs: Array.isArray(mcpConfig.args)
          ? mcpConfig.args.map((value) => ({ value: String(value) }))
          : [],
        mcpHeaders: mcpValues(mcpConfig.headers),
        mcpEnv: mcpValues(mcpConfig.env),
        mcpTimeoutSeconds: mcpConfig.timeoutSeconds || 60,
        providers: skill.type === 'PLUGIN' ? pluginProviders(skill.installSpec) : undefined,
      });
      setFormOpen(true);
    });
  };

  const closeForm = () => {
    setFormOpen(false);
    setEditingSkill(null);
    resetPackageSelection();
    savedSignatureRef.current = null;
    pendingSuccessRef.current = null;
    submittingRef.current = false;
    setSubmitting(false);
    form.resetFields();
  };

  const handleKeepCurrentPackage = () => {
    const snapshot = selectionSnapshot;
    resetPackageSelection();
    const defaults = editingPackageSkill && editingSkill
      ? { name: editingSkill.name, description: editingSkill.description ?? '' }
      : { name: '', description: '' };
    displayDefaultsRef.current = defaults;
    followingDisplayRef.current = snapshot
      ? {
        name: snapshot.displayName.trim() === defaults.name.trim(),
        description: snapshot.displayDescription === defaults.description,
      }
      : { name: true, description: true };
    if (snapshot) {
      // 只恢复选包前的展示草稿，保留选包后用户修改的分类选择（规格规则 5）
      form.setFieldsValue({
        displayName: snapshot.displayName,
        displayDescription: snapshot.displayDescription,
      });
    }
  };

  // 主保存与分类分离：分类只走独立接口；主保存成功后分类失败保留弹窗并更新基线，重试只补分类。
  const completeCategory = async (
    skill: Skill,
    targetCategory: number | null,
    previousCategory: number | null,
    isNew: boolean,
    successMessage: string,
    afterMainSave: boolean,
  ): Promise<boolean> => {
    const needsTag = isNew ? targetCategory !== null : targetCategory !== previousCategory;
    if (!needsTag) {
      await invalidate();
      if (afterMainSave) {
        message.success(successMessage);
      }
      return true;
    }
    try {
      await setSkillCategory(skill.id, targetCategory);
    } catch {
      pendingSuccessRef.current = afterMainSave ? successMessage : null;
      message.error(afterMainSave ? i18n.t('skill:category.tagFailed') : i18n.t('skill:category.retry'));
      await invalidate();
      return false;
    }
    await invalidate();
    if (afterMainSave) {
      message.success(successMessage);
    } else {
      message.success(pendingSuccessRef.current ?? i18n.t('skill:category.saved'));
      pendingSuccessRef.current = null;
    }
    return true;
  };

  const submitManual = async () => {
    const values = await form.validateFields().catch(() => null);
    if (!values) return;
    if (values.type === 'MCP') {
      const headers = serializeMcpValues(values.mcpHeaders);
      const env = serializeMcpValues(values.mcpEnv);
      values.installSpec = JSON.stringify(values.mcpTransport === 'stdio'
        ? {
          transport: 'stdio',
          command: values.mcpCommand,
          args: (values.mcpArgs || []).map((item: { value?: string }) => item.value?.trim()).filter(Boolean),
          env,
        }
        : {
          transport: values.mcpTransport || 'http',
          url: values.mcpUrl,
          headers,
          timeoutSeconds: values.mcpTimeoutSeconds || 60,
        });
    }
    const signature = JSON.stringify({
      type: values.type,
      name: values.name ?? '',
      description: values.description ?? '',
      installSpec: values.installSpec ?? '',
    });
    const skipMain = Boolean(editingSkill) && savedSignatureRef.current === signature;
    let savedSkill: Skill = editingSkill as Skill;
    let created = false;
    if (!skipMain) {
      try {
        savedSkill = editingSkill
          ? await updateMut.mutateAsync({
            id: editingSkill.id,
            data: {
              name: values.name,
              installSpec: values.installSpec,
              description: values.description,
            },
          })
          : await createMut.mutateAsync(values);
        created = !editingSkill;
      } catch (error) {
        message.error(errorMessage(error));
        return;
      }
      savedSignatureRef.current = signature;
      setEditingSkill(savedSkill);
    }
    const ok = await completeCategory(
      savedSkill,
      categoryTarget(values.categoryId),
      editingSkill?.categoryId ?? null,
      created,
      created ? i18n.t('skill:created') : i18n.t('skill:saved'),
      !skipMain,
    );
    if (ok) {
      pendingSuccessRef.current = null;
      closeForm();
    }
  };

  const submitSkillPackage = async () => {
    if (packageReading || packageStatus === 'reading') return;
    if (editingPackageSkill) {
      if (packageStatus === 'failed') {
        message.error(i18n.t('skill:package.failed'));
        return;
      }
    } else if (packageStatus !== 'ready' || !zipFile) {
      message.error(i18n.t('skill:package.selectFirst'));
      return;
    }
    // 规格规则 2：已有包仅改分类不依赖展示输入校验；展示草稿无效但仅改分类时只走独立分类接口。
    if (editingPackageSkill && editingSkill && !(packageStatus === 'ready' && zipFile)) {
      const raw = form.getFieldsValue(['displayName', 'displayDescription', 'categoryId']) as {
        displayName?: string;
        displayDescription?: string;
        categoryId?: unknown;
      };
      const rawName = String(raw.displayName ?? '').trim();
      const rawDescription = String(raw.displayDescription ?? '');
      const originalName = skillDisplayName(editingSkill);
      const originalDescription = skillDisplayDescription(editingSkill);
      const originalCategory = editingSkill.categoryId ?? null;
      const displayChanged = rawName !== originalName || rawDescription !== originalDescription;
      const targetCategory = categoryTarget(raw.categoryId);
      const categoryChanged = targetCategory !== originalCategory;
      if (!displayChanged && !categoryChanged) {
        closeForm();
        return;
      }
      if (categoryChanged && (!displayChanged || !isValidDisplayDraft(rawName, rawDescription))) {
        const ok = await completeCategory(
          editingSkill,
          targetCategory,
          originalCategory,
          false,
          i18n.t('skill:saved'),
          false,
        );
        if (ok) {
          pendingSuccessRef.current = null;
          closeForm();
        }
        return;
      }
    }
    const values = await form.validateFields().catch(() => null);
    if (!values) return;
    const displayName = String(values.displayName ?? '').trim();
    const displayDescription = String(values.displayDescription ?? '');
    const targetCategory = categoryTarget(values.categoryId);
    if (editingSkill) {
      const originalName = skillDisplayName(editingSkill);
      const originalDesc = skillDisplayDescription(editingSkill);
      const originalCategory = editingSkill.categoryId ?? null;
      const replacing = packageStatus === 'ready' && !!zipFile;
      const displayChanged = displayName !== originalName || displayDescription !== originalDesc;
      const categoryChanged = targetCategory !== originalCategory;
      const signature = JSON.stringify({
        displayName,
        displayDescription,
        file: replacing && zipFile ? `${zipFile.name}:${zipFile.size}:${zipFile.lastModified}` : '',
      });
      const skipMain = savedSignatureRef.current === signature;
      if (!replacing && !displayChanged && !categoryChanged) {
        closeForm();
        return;
      }
      let savedSkill = editingSkill;
      let mainAction: 'none' | 'display' | 'package' = 'none';
      if (!skipMain) {
        try {
          if (replacing && zipFile) {
            savedSkill = await updatePackageMut.mutateAsync({
              id: editingSkill.id,
              file: zipFile,
              metadata: {
                type: 'SKILL',
                displayName,
                displayDescription,
                version: editingSkill.version,
                displayVersion: editingSkill.displayVersion ?? 0,
              },
            });
            mainAction = 'package';
          } else if (displayChanged) {
            savedSkill = await updateDisplayMut.mutateAsync({
              id: editingSkill.id,
              data: {
                version: editingSkill.version,
                displayVersion: editingSkill.displayVersion ?? 0,
                displayName,
                displayDescription,
              },
            });
            mainAction = 'display';
          }
        } catch (error) {
          message.error(errorMessage(error));
          return;
        }
        if (mainAction !== 'none') {
          savedSignatureRef.current = JSON.stringify({
            displayName: skillDisplayName(savedSkill),
            displayDescription: skillDisplayDescription(savedSkill),
            file: '',
          });
          setEditingSkill(savedSkill);
          resetPackageSelection();
          form.setFieldsValue({
            displayName: skillDisplayName(savedSkill),
            displayDescription: skillDisplayDescription(savedSkill),
          });
        }
      }
      const ok = await completeCategory(
        savedSkill,
        targetCategory,
        originalCategory,
        false,
        mainAction === 'package' ? i18n.t('skill:package.replaced') : i18n.t('skill:saved'),
        mainAction !== 'none',
      );
      if (ok) {
        pendingSuccessRef.current = null;
        closeForm();
      }
      return;
    }
    const signature = JSON.stringify({
      displayName,
      displayDescription,
      file: `${zipFile!.name}:${zipFile!.size}:${zipFile!.lastModified}`,
    });
    let savedSkill: Skill;
    try {
      savedSkill = await createPackageMut.mutateAsync({
        file: zipFile!,
        metadata: { type: 'SKILL', displayName, displayDescription },
      });
    } catch (error) {
      message.error(errorMessage(error));
      return;
    }
    savedSignatureRef.current = signature;
    setEditingSkill(savedSkill);
    setAccessMode('package');
    resetPackageSelection();
    form.setFieldsValue({
      displayName: skillDisplayName(savedSkill),
      displayDescription: skillDisplayDescription(savedSkill),
    });
    const ok = await completeCategory(
      savedSkill,
      targetCategory,
      savedSkill.categoryId ?? null,
      true,
      i18n.t('skill:package.uploaded'),
      true,
    );
    if (ok) {
      pendingSuccessRef.current = null;
      closeForm();
    }
  };

  const submitOtherPackage = async () => {
    if (packageReading || packageStatus === 'reading') return;
    if (!zipFile) {
      if (savedSignatureRef.current && editingSkill) {
        const values = await form.validateFields().catch(() => null);
        if (!values) return;
        const ok = await completeCategory(
          editingSkill,
          categoryTarget(values.categoryId),
          editingSkill.categoryId ?? null,
          false,
          i18n.t('skill:saved'),
          false,
        );
        if (ok) {
          pendingSuccessRef.current = null;
          closeForm();
        }
        return;
      }
      message.error(i18n.t('skill:package.selectFirst'));
      return;
    }
    const values = await form.validateFields().catch(() => null);
    if (!values) return;
    const metadata = { type: values.type, name: values.name, description: values.description, providers: values.providers };
    const previousCategory = editingSkill ? editingSkill.categoryId ?? null : null;
    const created = !editingSkill;
    let savedSkill: Skill;
    try {
      savedSkill = editingSkill
        ? await updatePackageMut.mutateAsync({ id: editingSkill.id, file: zipFile, metadata })
        : await createPackageMut.mutateAsync({ file: zipFile, metadata });
    } catch (error) {
      message.error(errorMessage(error));
      return;
    }
    savedSignatureRef.current = JSON.stringify({
      name: values.name ?? '',
      description: values.description ?? '',
      providers: values.providers ?? null,
    });
    setEditingSkill(savedSkill);
    resetPackageSelection();
    const ok = await completeCategory(
      savedSkill,
      categoryTarget(values.categoryId),
      previousCategory,
      created,
      created ? i18n.t('skill:package.uploaded') : i18n.t('skill:package.replaced'),
      true,
    );
    if (ok) {
      pendingSuccessRef.current = null;
      closeForm();
    }
  };

  const handleSubmit = async () => {
    if (submittingRef.current) return;
    await runWithAccess('READ_WRITE', editingSkill ? i18n.t('skill:edit') : i18n.t('skill:create'), async () => {
      if (submittingRef.current) return;
      submittingRef.current = true;
      setSubmitting(true);
      try {
        if (skillPackageForm) {
          await submitSkillPackage();
        } else if (accessMode === 'package') {
          await submitOtherPackage();
        } else {
          await submitManual();
        }
      } finally {
        submittingRef.current = false;
        setSubmitting(false);
      }
    });
  };

  const handlePackageSelectFiles = async (files: FileList | null, directory: boolean) => {
    if (!files?.length) return;
    const seq = ++packageSelectionSeq.current;
    const previous = {
      displayName: String(form.getFieldValue('displayName') ?? ''),
      displayDescription: String(form.getFieldValue('displayDescription') ?? ''),
    };
    const followName = followingDisplayRef.current.name;
    const followDescription = followingDisplayRef.current.description;
    setSelectionSnapshot((existing) => existing ?? previous);
    setZipFile(null);
    setInspectedMeta(null);
    setPackageError(null);
    setPackageReading(true);
    setPackageStatus('reading');
    try {
      const file = directory ? await buildDirectoryZip(files) : files[0];
      if (!file.name.toLowerCase().endsWith('.zip')) throw new Error(i18n.t('skill:package.zipRequired'));
      if (file.size > MAX_SKILL_PACKAGE_BYTES) throw new Error(i18n.t('skill:package.archiveLimit'));
      const metadata = selectedType === 'SKILL' ? await inspectSkillPackage(file) : null;
      if (seq !== packageSelectionSeq.current) return;
      setZipFile(file);
      setInspectedMeta(metadata);
      setPackageStatus('ready');
      if (metadata && selectedType === 'SKILL') {
        const nextDefaults = { name: metadata.name, description: metadata.description ?? '' };
        const nextName = followName ? metadata.name : previous.displayName;
        const nextDescription = followDescription ? nextDefaults.description : previous.displayDescription;
        displayDefaultsRef.current = nextDefaults;
        followingDisplayRef.current = {
          name: nextName.trim() === nextDefaults.name.trim(),
          description: nextDescription === nextDefaults.description,
        };
        form.setFieldsValue({
          displayName: nextName,
          displayDescription: nextDescription,
        });
      }
    } catch (e) {
      if (seq === packageSelectionSeq.current) {
        setZipFile(null);
        setInspectedMeta(null);
        setPackageError(errorMessage(e));
        setPackageStatus('failed');
      }
    } finally {
      if (seq === packageSelectionSeq.current) setPackageReading(false);
      if (fileInputRef.current) fileInputRef.current.value = '';
      if (zipInputRef.current) zipInputRef.current.value = '';
    }
  };

  const handleTestConnection = (skill: Skill) => {
    runWithAccess('READ_WRITE', i18n.t('skill:connection.testAction'), () => {
      setTestTargetSkill(skill);
      setTestExecutorId(executors.find((executor) => executor.status === 'ONLINE')?.id);
    });
  };

  const startConnectionTest = (skill: Skill, executorId?: number) => {
    setTestingSkillId(skill.id);
    setConnectionResults((prev) => {
      const next = { ...prev };
      delete next[skill.id];
      return next;
    });
    testConnectionMut.mutate({ skillId: skill.id, executorId });
  };

  const handleCategorySubmit = async () => {
    await runWithAccess('ADMIN', editingCategoryId ? i18n.t('skill:category.update') : i18n.t('skill:category.create'), async () => {
      // 校验失败由 antd 在字段上内联提示，静默返回即可，不能让拒绝逃逸成 unhandled rejection
      const values = await categoryForm.validateFields().catch(() => null);
      if (!values) return;
      const data = {
        name: values.name as string,
        parentId: values.parentId === UNCATEGORIZED || values.parentId == null
          ? null
          : Number(values.parentId),
        description: ((values.description as string | undefined) || '').trim() || null,
      };
      try {
        const saved = editingCategoryId
          ? await updateCategoryMut.mutateAsync({ id: editingCategoryId, data })
          : await createCategoryMut.mutateAsync(data);
        // 分类变更会让能力列表的分类路径回显失效
        invalidateCategories();
        invalidate();
        message.success(editingCategoryId ? i18n.t('skill:category.saved') : i18n.t('skill:category.created'));
        // 保存后停在编辑态，直接用响应回填表单（列表刷新前 categories 里可能还没有新节点）
        setEditingCategoryId(saved.id);
        categoryForm.setFieldsValue({
          name: saved.name,
          parentId: saved.parentId == null ? UNCATEGORIZED : String(saved.parentId),
          description: saved.description || '',
        });
      } catch {
        // onError 已提示
      }
    });
  };

  const handleDeleteCategory = async (id: number) => {
    try {
      await deleteCategoryMut.mutateAsync(id);
      if (editingCategoryId === id) {
        startCreateCategory(null);
      }
    } catch {
      // onError 已提示（非空删除等服务端拒绝场景）
    }
  };

  const handleBatchApply = async () => {
    if (selectedRowKeys.length === 0) return;
    await runWithAccess('READ_WRITE', i18n.t('skill:category.batchAction'), async () => {
      const categoryId = batchCategoryValue === UNCATEGORIZED ? null : Number(batchCategoryValue);
      setBatchApplying(true);
      try {
        const results: BatchSkillCategoryResult[] = await batchSetSkillCategory(
          selectedRowKeys.map(Number),
          categoryId,
        );
        const failed = results.filter((item) => !item.success);
        if (failed.length === 0) {
          message.success(i18n.t('skill:category.batchSaved', { count: results.length }));
        } else {
          message.warning(
            i18n.t('skill:category.batchFailed', { succeeded: formatNumber(results.length - failed.length), failed: formatNumber(failed.length), reasons: failed.map((item) => `#${item.skillId} ${item.message ?? ''}`.trim()).join(i18n.t('skill:category.failureSeparator')) }),
          );
        }
        setBatchCategoryOpen(false);
        setSelectedRowKeys([]);
        invalidate();
      } catch (error) {
        message.error(errorMessage(error));
      } finally {
        setBatchApplying(false);
      }
    });
  };

  const columns: ColumnsType<Skill> = [
    { title: t('id'), align: 'center', dataIndex: 'id', width: 70 },
    {
      title: t('name'), dataIndex: 'name', align: 'center', width: 200,
      render: (_v: string, record) => {
        const displayName = skillDisplayName(record);
        const nameNode = (
          <span className="aw-skill-name-text">
            <EllipsisText tooltip={displayName}>{displayName}</EllipsisText>
            {displayName !== record.name && (
              <span className="aw-skill-real-name" title={record.name}>{record.name}</span>
            )}
          </span>
        );
        const connectionResult = connectionResults[record.id];
        if (record.type !== 'MCP' || !connectionResult) {
          return nameNode;
        }
        const toolCount = connectionResult.tools?.length ?? 0;
        const connectionTitle = `${formatConnectionResult(connectionResult)} · ${t('connection.viewTools', { count: toolCount })}`;
        return (
          <span className="aw-skill-name-line">
            {nameNode}
            {connectionResult.success ? (
              <button
                type="button"
                className="aw-skill-conn"
                title={connectionTitle}
                onClick={() => setToolListResult(connectionResult)}
              >
                {t('connection.toolsShort', { count: toolCount })}
              </button>
            ) : (
              <span className="aw-skill-conn is-err" title={formatConnectionResult(connectionResult)}>
                {t('connection.failed')}
              </span>
            )}
          </span>
        );
      },
    },
    {
      // 描述内容普遍很长，悬停提示意义不大：纯省略，不加 tooltip
      title: t('description'), hidden: isMobile, key: 'description', align: 'left', ellipsis: true,
      render: (_v: string, record) => skillDisplayDescription(record) || '—',
    },
    {
      title: t('type'), key: 'mobileStatus', align: 'center', dataIndex: 'type', width: 120,
      render: (type: Skill['type']) => <Tag color={Object.prototype.hasOwnProperty.call(typeColor, type) ? typeColor[type] : undefined}>{skillTypeLabel(type)}</Tag>,
    },
    {
      title: t('category.label'), key: 'category', width: 160,
      render: (_, record) => activeCategorySkillId === record.id ? (
        <TreeSelect
          autoFocus
          open
          onDropdownVisibleChange={(open) => { if (!open) setActiveCategorySkillId(null); }}
          onBlur={() => setActiveCategorySkillId(null)}
          onKeyDown={(event) => { if (event.key === 'Escape') setActiveCategorySkillId(null); }}
          aria-label={t('category.rowLabel', { name: record.name })}
          style={{ width: 130 }}
          dropdownMatchSelectWidth={260}
          showSearch
          treeDefaultExpandAll
          treeLine
          treeNodeFilterProp="path"
          treeNodeLabelProp="path"
          placeholder={t('category.select')}
          allowClear={{ clearIcon: <CloseCircleFilled role="button" aria-label={t('clearCategory')} /> }}
          value={record.categoryId == null ? undefined : String(record.categoryId)}
          treeData={categorySelectTree}
          loading={savingCategoryIds.includes(record.id)}
          disabled={savingCategoryIds.includes(record.id)}
          onChange={(value) => runWithAccess('READ_WRITE', t('category.set'), async () => {
            setActiveCategorySkillId(null);
            setSavingCategoryIds((ids) => [...ids, record.id]);
            try {
              await setSkillCategory(record.id, value == null ? null : Number(value));
              await invalidate();
              message.success(i18n.t('skill:category.saved'));
            } catch (error) {
              message.error(errorMessage(error));
            } finally {
              setSavingCategoryIds((ids) => ids.filter((id) => id !== record.id));
            }
          })}
        />
      ) : (
        <button
          type="button"
          aria-label={t('category.rowEdit', { name: record.name })}
          title={record.categoryPath || t('category.select')}
          disabled={savingCategoryIds.includes(record.id)}
          onClick={() => runWithAccess('READ_WRITE', t('category.set'), () => setActiveCategorySkillId(record.id))}
          className={record.categoryId == null ? 'aw-skill-cat-btn aw-skill-cat-btn--empty' : 'aw-skill-cat-btn'}
        >
          {savingCategoryIds.includes(record.id) ? t('saving') : (record.categoryPath || '—')}
        </button>
      ),
    },
    {
      title: t('actions'), className: 'aw-mobile-actions', align: 'center', width: 200,
      render: (_, record) => {
        const connectionResult = connectionResults[record.id];
        return (
          <div className="aw-skill-ops">
            <Button type="link" size="small" className="aw-skill-op" onClick={() => setDetailSkill(record)}>{t('detail')}</Button>
            {record.type === 'MCP' && !connectionResult && (
              <Button
                type="link"
                size="small"
                className="aw-skill-op"
                loading={testingSkillId === record.id}
                onClick={() => handleTestConnection(record)}
              >
                {t('connection.test')}</Button>
            )}
            {record.type === 'MCP' && connectionResult && (
              <Button type="link" size="small" className="aw-skill-op" onClick={() => handleTestConnection(record)}>
                {t('connection.retest')}</Button>
            )}
            <Button type="link" size="small" className="aw-skill-op" onClick={() => openEdit(record)}>{t('editButton')}</Button>
            <Popconfirm
              title={t('deleteConfirm')}
              open={pendingDeleteId === record.id}
              onOpenChange={(open) => {
                if (!open) setPendingDeleteId(null);
              }}
              okButtonProps={{ loading: deleteMut.isPending && pendingDeleteId === record.id }}
              onConfirm={() => {
                if (deleteMut.isPending) return;
                runWithAccess(
                  'READ_WRITE',
                  t('deleteAction'),
                  () => deleteMut.mutate({ skill: record, workspaceId }),
                );
              }}
            >
              <Button
                type="link"
                size="small"
                danger
                data-skill-delete-id={record.id}
                className="aw-skill-op"
                onClick={() => runWithAccess(
                  'READ_WRITE',
                  t('deleteAction'),
                  () => setPendingDeleteId(record.id),
                )}
              >
                {t('delete')}</Button>
            </Popconfirm>
          </div>
        );
      },
    },
  ];

  return (
    <>
    <div className="aw-skill-page">
      <PageHead
        title={t('title')}
        description={t('pageDescription')}
      />
      <Toolbar
        left={(
          <div className="aw-skill-toolbar-filters">
            {/* 与数字员工页一致：视图切换在最左，类型筛选紧随其后。 */}
            <Segmented
              value={groupByCategory ? 'group' : 'list'}
              onChange={(v) => handleToggleGroupByCategory(v === 'group')}
              options={[
                { value: 'group', label: t('view.grouped') },
                { value: 'list', label: t('view.list') },
              ]}
              aria-label={t('view.switch')}
            />
            <Segmented
              options={filterTypeOptions}
              value={typeFilter}
              onChange={(v) => { setTypeFilter(v as string); setPage(1); }}
            />
          </div>
        )}
        right={(
          <div className="aw-skill-toolbar-actions">
            <Button icon={<AwStrokeIcon name="apartment" />} onClick={openCategoryManage}>{t('category.manage')}</Button>
            <Button type="primary" icon={<AwStrokeIcon name="plus" />} onClick={openCreate}>{t('create')}</Button>
          </div>
        )}
      />
      {groupByCategory ? (
        <Spin spinning={groupedSkillsLoading}>
          {renderGroupedView()}
        </Spin>
      ) : (
        <>
          {selectedRowKeys.length > 0 && (
            <div className="aw-skill-batch-bar">
              <Typography.Text type="secondary">{t('selected', { count: selectedRowKeys.length })}</Typography.Text>
              <Button
                size="small"
                type="text"
                onClick={() => runWithAccess('READ_WRITE', t('category.batchAction'), () => setBatchCategoryOpen(true))}
              >
                {t('category.batch')}</Button>
              <span className="aw-skill-batch-gap" />
              <Button size="small" type="text" onClick={() => setSelectedRowKeys([])}>{t('clearSelection')}</Button>
            </div>
          )}
          <Table
            rowKey="id"
            mobileOpen={record => setDetailSkill(record)}
            columns={columns}
            dataSource={skills}
            loading={isLoading}
            locale={{ emptyText: <EmptyState icon={<AwStrokeIcon name="bulb" size={20} />} title={t('empty')} /> }}
            rowSelection={{
              getCheckboxProps: (record): CheckboxProps & Pick<AriaAttributes, 'aria-label'> => ({ 'aria-label': t('selection.row', { name: skillDisplayName(record) }) }),
              getTitleCheckboxProps: () => ({ 'aria-label': t('selection.all') }),
              selectedRowKeys,
              onChange: (keys) => setSelectedRowKeys(keys),
            }}
            pagination={{
              current: page, pageSize: size, total,
              onChange: (p, ps) => { setPage(p); setSize(ps); },
              showSizeChanger: true,
              showTotal: (count) => t('count', { count }),
            }}
            scroll={{ x: 1000 }}
          />
        </>
      )}
      </div>

      {referenceTarget && (
        <SkillReferencesModal
          open
          skill={referenceTarget.skill}
          onClose={() => setReferenceTarget(null)}
          returnFocus={referenceTarget.returnFocus}
        />
      )}

      <Modal
        closable={{ 'aria-label': t('close') }}
        title={t('connection.runtimeTitle')}
        open={!!testTargetSkill}
        onCancel={() => setTestTargetSkill(null)}
        onOk={() => {
          if (!testTargetSkill || !testExecutorId) return;
          const skill = testTargetSkill;
          setTestTargetSkill(null);
          startConnectionTest(skill, testExecutorId);
        }}
        okButtonProps={{ disabled: !testExecutorId }}
      >
        <Alert type="info" showIcon message={t('connection.runtimeHint')} style={{ marginBottom: 16 }} />
        <Select
          style={{ width: '100%' }}
          value={testExecutorId}
          onChange={setTestExecutorId}
          placeholder={t('connection.runtimeSelect')}
          options={executors.filter((executor) => executor.status === 'ONLINE').map((executor) => ({
            value: executor.id,
            label: t('connection.runtimeOption', { name: executor.name, agent: executor.agentName || t('connection.unnamedAgent'), id: executor.id }),
          }))}
          notFoundContent={t('connection.noRuntime')}
        />
      </Modal>
      <Modal
        closable={{ 'aria-label': t('close') }}
        title={t('detailTitle')}
        open={!!detailSkill}
        onCancel={closeDetail}
        footer={<Button onClick={closeDetail}>{t('close')}</Button>}
        className="aw-skill-detail-modal"
        keyboard={!packageFullscreen}
        width={isPackageSkill(detailSkill) ? 1040 : 720}
      >
        {detailSkill && (
          <Space direction="vertical" size={16} style={{ width: '100%' }}>
            <Descriptions column={2} size="small" bordered>
              <Descriptions.Item label={t('name')} span={2}>
                {skillDisplayName(detailSkill)}
                {skillDisplayName(detailSkill) !== detailSkill.name && (
                  <div className="aw-skill-real-name">{t('package.key', { name: detailSkill.name })}</div>
                )}
              </Descriptions.Item>
              <Descriptions.Item label={t('type')}>
                <Tag color={Object.prototype.hasOwnProperty.call(typeColor, detailSkill.type) ? typeColor[detailSkill.type] : undefined}>{skillTypeLabel(detailSkill.type)}</Tag>
              </Descriptions.Item>
              <Descriptions.Item label={t('access.label')}>{accessLabel(detailSkill)}</Descriptions.Item>
              <Descriptions.Item label={t('category.label')}>{detailSkill.categoryPath || t('uncategorized')}</Descriptions.Item>
              <Descriptions.Item label={t('version')}>{detailSkill.version}</Descriptions.Item>
              <Descriptions.Item label={t('modifier')}>
                {modifierName(detailSkill)}
              </Descriptions.Item>
              <Descriptions.Item label={t('modifiedAt')}>{formatDateTime(detailSkill.gmtModified)}</Descriptions.Item>
            </Descriptions>
            <div>
              <Typography.Text strong>{t('description')}</Typography.Text>
              <div style={{
                marginTop: 8,
                padding: 12,
                background: 'var(--aw-raised)',
                border: '1px solid var(--aw-border)',
                borderRadius: 8,
                whiteSpace: 'pre-wrap',
              }}>
                {skillDisplayDescription(detailSkill) || t('noDescription')}
              </div>
            </div>
            <div>
              <Typography.Text strong>{detailSkill.sourceType === 'OSS_ZIP' ? t('package.info') : t('access.installCommand')}</Typography.Text>
              <pre style={{
                marginTop: 8,
                padding: 12,
                background: 'var(--aw-raised)',
                color: 'var(--aw-text)',
                borderRadius: 8,
                overflowX: 'auto',
                whiteSpace: 'pre-wrap',
              }}>
                {detailAccessText(detailSkill)}
              </pre>
            </div>
            {detailSkill.packageOssRef && (
              <>
                <Divider style={{ margin: 0 }} />
                <Typography.Text type="secondary">
                  {t('package.ossRef', { ref: detailSkill.packageOssRef })}
                </Typography.Text>
              </>
            )}
            {isPackageSkill(detailSkill) && (
              <>
                <Divider style={{ margin: 0 }} />
                <div>
                  <div className="aw-skill-package-head">
                    <Typography.Text strong>{t('package.contents')}</Typography.Text>
                    <Space size={8}>
                      <Button
                        ref={fullscreenTriggerRef}
                        size="small"
                        icon={<FullscreenOutlined aria-hidden="true" />}
                        title={t('package.fullscreen')}
                        aria-label={t('package.fullscreen')}
                        onClick={openPackageFullscreen}
                      >
                        {t('package.fullscreenLabel')}
                      </Button>
                      <Button
                        size="small"
                        icon={<AwStrokeIcon name="dl" />}
                        loading={downloadingPackage}
                        onClick={handleDownloadPackage}
                      >
                        {t('package.download')}</Button>
                    </Space>
                  </div>
                  {packageFilesError && (
                    <Alert type="error" showIcon style={{ marginTop: 8 }} message={packageFilesError.message || t('errors.operation')} />
                  )}
                  <Spin spinning={packageFilesLoading}>
                    {!packageFullscreen && (
                      <div className="aw-skill-package-viewer">
                        {renderPackageTreePanel(false)}
                        {renderPackagePreviewPanel(false)}
                      </div>
                    )}
                  </Spin>
                </div>
              </>
            )}
          </Space>
        )}
      </Modal>

      {isPackageSkill(detailSkill) && (
        <Modal
          open={packageFullscreen}
          title={fullscreenTitle}
          footer={null}
          closable={false}
          maskClosable={false}
          width="100vw"
          onCancel={closePackageFullscreen}
          rootClassName="aw-skill-package-fullscreen-modal"
          destroyOnHidden
          afterOpenChange={(open) => {
            if (open) fullscreenExitRef.current?.focus();
            else fullscreenTriggerRef.current?.focus();
          }}
          style={{ top: 0, maxWidth: '100vw', margin: 0, paddingBottom: 0 }}
        >
          <div className="aw-skill-package-fullscreen">
            <header className="aw-skill-package-fullscreen-head">
              <div className="aw-skill-package-fullscreen-head-main">
                <span className="aw-skill-package-fullscreen-title">{fullscreenTitle}</span>
                {selectedPackagePath && (
                  <span className="aw-skill-package-fullscreen-path">{selectedPackagePath}</span>
                )}
              </div>
              <Space size={8}>
                <Button
                  size="small"
                  icon={<AwStrokeIcon name="dl" />}
                  loading={downloadingPackage}
                  onClick={handleDownloadPackage}
                >
                  {t('package.download')}
                </Button>
                <Button
                  ref={fullscreenExitRef}
                  size="small"
                  icon={<FullscreenExitOutlined aria-hidden="true" />}
                  onClick={closePackageFullscreen}
                >
                  {t('package.exitFullscreen')}
                </Button>
              </Space>
            </header>
            {packageFilesError && (
              <Alert type="error" showIcon style={{ margin: '12px 12px 0' }} message={packageFilesError.message || t('errors.operation')} />
            )}
            <div className="aw-skill-package-fullscreen-body">
              {renderPackageTreePanel(true)}
              {renderPackagePreviewPanel(true)}
            </div>
          </div>
        </Modal>
      )}

      <Modal
        closable={{ 'aria-label': t('close') }}
        title={editingSkill ? t('edit') : t('create')}
        open={formOpen}
        width={680}
        forceRender
        onOk={handleSubmit}
        onCancel={closeForm}
        confirmLoading={submitting || packageReading || createMut.isPending || updateMut.isPending || updateDisplayMut.isPending || createPackageMut.isPending || updatePackageMut.isPending}
      >
        <Form name="skillEditor" form={form} layout="vertical">
          <Form.Item name="type" label={t('type')} rules={[{ required: true }]}>
			<Select disabled={!!editingSkill} onChange={(value) => {
              resetPackageSelection();
              savedSignatureRef.current = null;
              pendingSuccessRef.current = null;
              setAccessMode(value === 'PLUGIN' || value === 'HOOK' ? 'package' : 'manual');
              if (value === 'SKILL') {
                form.setFieldsValue({ name: '', description: '', displayName: '', displayDescription: '' });
              }
            }}
              options={creatableTypeOptions} />
          </Form.Item>
          {isRuntimeHook && (
            <Alert
              type="info"
              showIcon
              style={{ marginBottom: 16 }}
              message={t('hookGuide.title')}
              description={
                <Space direction="vertical" size={4}>
                  <span>{t('hookGuide.setup')}</span>
                  <span>{t('hookGuide.examples')}</span>
                  <a href="/help?chapter=runtime-hooks" target="_blank" rel="noopener noreferrer">{t('hookGuide.templates')}</a>
                  <span>{t('hookGuide.qoderHint')}</span>
                  <a href="https://docs.qoder.com/cli/hooks" target="_blank" rel="noopener noreferrer">{t('hookGuide.qoderDocs')}</a>
                </Space>
              }
            />
          )}
          {(selectedType === 'SKILL' || selectedType === 'PLUGIN' || selectedType === 'HOOK') && (
            <Form.Item label={t('access.label')}>
              <Radio.Group
                value={accessMode}
                onChange={(e) => {
                  const nextMode = e.target.value as 'manual' | 'package';
                  setAccessMode(nextMode);
                  resetPackageSelection();
                  savedSignatureRef.current = null;
                  pendingSuccessRef.current = null;
                  if (selectedType === 'SKILL' && editingSkill) {
                    if (nextMode === 'package') {
                      form.setFieldsValue({
                        displayName: skillDisplayName(editingSkill),
                        displayDescription: skillDisplayDescription(editingSkill),
                      });
                    } else {
                      form.setFieldsValue({
                        name: editingSkill.name,
                        description: editingSkill.description ?? '',
                      });
                    }
                  }
                }}
                options={selectedType === 'PLUGIN' || selectedType === 'HOOK'
                  ? [{ value: 'package', label: selectedType === 'HOOK' ? t('package.uploadHook') : t('package.uploadPlugin') }]
                  : [{ value: 'manual', label: t('access.manual') }, { value: 'package', label: t('package.uploadFolder') }]}
              />
            </Form.Item>
          )}
          {accessMode === 'package' && selectedType !== 'MCP' && (
            <Form.Item label={t('package.label')} required={!editingPackageSkill}>
              <Space direction="vertical" style={{ width: '100%' }}>
                <Alert type="info" showIcon message={t('package.limitsTitle')} description={t('package.limit')} />
                {editingPackageSkill && editingSkill && (
                  <Typography.Text type="secondary" className="aw-skill-package-current">
                    {t('package.current', {
                      name: editingSkill.packageFileName || editingSkill.packageOssRef || t('package.alreadyUploaded'),
                    })}
                  </Typography.Text>
                )}
                <Space>
                  <Button icon={<FolderOpenOutlined aria-hidden="true" />} onClick={() => fileInputRef.current?.click()}>
                    {t('package.chooseFolder')}</Button>
                  <Button icon={<AwStrokeIcon name="file" />} onClick={() => zipInputRef.current?.click()}>
                    {t('package.chooseZip')}</Button>
                </Space>
                <input
                  ref={(node) => {
                    fileInputRef.current = node;
                    node?.setAttribute('webkitdirectory', '');
                    node?.setAttribute('directory', '');
                  }}
                  aria-label={t('package.folderInput')}
                  type="file"
                  multiple
                  style={{ display: 'none' }}
                  onChange={(e) => handlePackageSelectFiles(e.target.files, true)}
                />
                <input
                  ref={zipInputRef}
                  aria-label={t('package.zipInput')}
                  type="file"
                  accept=".zip,application/zip"
                  style={{ display: 'none' }}
                  onChange={(e) => handlePackageSelectFiles(e.target.files, false)}
                />
                {packageReading ? (
                  <Alert type="info" showIcon message={<Space size={8}><Spin size="small" />{t('package.busy')}</Space>} />
                ) : packageStateReady && zipFile ? (
                  <Space direction="vertical" size={8} style={{ width: '100%' }}>
                    <Alert type="success" showIcon message={t('package.selected', { name: zipFile.name })} description={formatBytes(zipFile.size)} />
                    <Button onClick={handleKeepCurrentPackage}>
                      {editingPackageSkill ? t('package.useOld') : t('package.undo')}
                    </Button>
                  </Space>
                ) : packageStateFailed ? (
                  <Alert
                    type="error"
                    showIcon
                    message={packageError || t('errors.operation')}
                    description={selectedType === 'SKILL' ? t('package.failed') : undefined}
                    action={editingPackageSkill ? (
                      <Button size="small" onClick={handleKeepCurrentPackage}>{t('package.useOld')}</Button>
                    ) : undefined}
                  />
                ) : editingPackageSkill ? (
                  <Alert type="info" showIcon message={t('package.keep')} />
                ) : (
                  <Alert
                    type="info"
                    showIcon
                    message={selectedType === 'SKILL' ? t('package.skillRequired')
                      : selectedType === 'HOOK' ? t('package.hookRequired') : t('package.pluginRequired')}
                    description={selectedType === 'SKILL' ? t('package.newHint') : undefined}
                  />
                )}
              </Space>
            </Form.Item>
          )}
          {selectedType === 'PLUGIN' && (
            <Form.Item name="providers" label={t('providers')} rules={[{ required: true, message: t('validation.provider') }]}>
              <Select mode="multiple" options={[{ value: 'claude' }, { value: 'qoder' }]} />
            </Form.Item>
          )}
          {skillPackageForm ? (
            <>
              <Form.Item
                name="displayName"
                label={t('package.displayNameLabel')}
                rules={[
                  { required: true, whitespace: true, message: t('package.required') },
                  {
                    validator: (_, value) => (
                      displayCodePointLength(String(value ?? '').trim()) > DISPLAY_NAME_MAX_LENGTH
                        ? Promise.reject(new Error(t('package.displayNameMax')))
                        : Promise.resolve()
                    ),
                  },
                ]}
                extra={t('package.info')}
              >
                <Input
                  placeholder={t('placeholder.name')}
                  onChange={(event) => {
                    followingDisplayRef.current.name = event.target.value.trim() === displayDefaultsRef.current.name.trim();
                  }}
                />
              </Form.Item>
              {packageTechnicalName && (
                <Typography.Text type="secondary" className="aw-skill-package-key" data-testid="skill-identifier">
                  {t('package.key', { name: packageTechnicalName })}
                </Typography.Text>
              )}
            </>
          ) : (
            <Form.Item name="name" label={t('name')}
              rules={selectedType === 'HOOK' ? [] : [{ required: true, message: t('validation.name') }]}>
              <Input placeholder={t('placeholder.name')} />
            </Form.Item>
          )}
          <Form.Item
            name="categoryId"
            label={t('category.optional')}
            initialValue={UNCATEGORIZED}
            extra={t('category.tagHint')}
          >
            <Select options={categorySelectOptions} placeholder={t('uncategorized')} />
          </Form.Item>
          {selectedType === 'MCP' && (
            <>
              <Form.Item name="mcpTransport" label={t('mcp.serverType')} initialValue="http">
                <Select options={[
                  { value: 'http', label: t('mcp.http') },
                  { value: 'sse', label: t('mcp.sse') },
                  { value: 'stdio', label: t('mcp.stdio') },
                ]} />
              </Form.Item>
              <Form.Item noStyle shouldUpdate={(prev, next) => prev.mcpTransport !== next.mcpTransport}>
                {({ getFieldValue }) => getFieldValue('mcpTransport') === 'stdio' ? (
                  <>
                    <Alert type="info" showIcon message={t('mcp.qcaStdioHint')} style={{ marginBottom: 16 }} />
                    <Form.Item name="mcpCommand" label={t('mcp.executable')} rules={[{ required: true }]}><Input placeholder={t('placeholder.command')} /></Form.Item>
                    <Form.List name="mcpArgs">
                      {(fields, { add, remove }) => <Form.Item label={t('mcp.args')}>
                        {fields.map((field) => <div key={field.key} style={{ display: 'flex', width: '100%', gap: 8, alignItems: 'center', marginBottom: 8 }}>
                          <Form.Item {...field} name={[field.name, 'value']} rules={[{ required: true, message: t('validation.argument') }]} style={{ flex: 1, minWidth: 0, marginBottom: 0 }}>
                            <Input aria-label={t('mcp.argument')} placeholder={t('placeholder.argument')} />
                          </Form.Item>
                          <Button type="text" aria-label={t('mcp.removeArgument')} onClick={() => remove(field.name)} icon={<MinusCircleOutlined aria-hidden="true" />} />
                        </div>)}
                        <Button block type="dashed" onClick={() => add()} icon={<AwStrokeIcon name="plus" />}>{t('mcp.addArgument')}</Button>
                      </Form.Item>}
                    </Form.List>
                    <Form.List name="mcpEnv">
                      {(fields, { add, remove }) => <Form.Item label={t('mcp.env')}>
                        {fields.map((field) => <div key={field.key} style={{ display: 'flex', width: '100%', gap: 8, alignItems: 'center', marginBottom: 8 }}>
                          <Form.Item {...field} name={[field.name, 'name']} rules={[{ required: true, message: t('validation.envName') }]} style={{ flex: '0 1 240px', minWidth: 0, marginBottom: 0 }}>
                            <Input aria-label={t('placeholder.envName')} placeholder={t('placeholder.envName')} />
                          </Form.Item>
                          <Form.Item {...field} name={[field.name, 'value']} rules={[{ required: true, message: t('validation.envValue') }]} style={{ flex: 1, minWidth: 0, marginBottom: 0 }}>
                            <Input aria-label={t('placeholder.envValue')} placeholder={t('placeholder.envValue')} autoComplete="new-password" onFocus={(event) => { if (form.getFieldValue(['mcpEnv', field.name, 'secret']) && event.currentTarget.value === AUTHORIZATION_MASK) form.setFieldValue(['mcpEnv', field.name, 'value'], ''); }} />
                          </Form.Item>
                          <Form.Item {...field} name={[field.name, 'secret']} valuePropName="checked" style={{ flex: 'none', marginBottom: 0 }}>
                            <SecretCheckbox label={t('mcp.private')} hint={t('mcp.secretHint')} />
                          </Form.Item>
                          <Button type="text" aria-label={t('mcp.removeEnv')} onClick={() => remove(field.name)} icon={<MinusCircleOutlined aria-hidden="true" />} />
                        </div>)}
                        <Button block type="dashed" onClick={() => add()} icon={<AwStrokeIcon name="plus" />}>{t('mcp.addEnv')}</Button>
                      </Form.Item>}
                    </Form.List>
                  </>
                ) : (
                  <>
                    <Form.Item name="mcpUrl" label={t('mcp.url')} rules={[{ required: true, type: 'url' }]}><Input placeholder="https://example.com/mcp" /></Form.Item>
                    <Form.List name="mcpHeaders">
                      {(fields, { add, remove }) => (
                        <Form.Item label={t('mcp.headers')}>
                          {fields.map((field) => (
                            <div key={field.key} style={{ display: 'flex', width: '100%', gap: 8, alignItems: 'center', marginBottom: 8 }}>
                              <Form.Item {...field} name={[field.name, 'name']} rules={[{ required: true, message: t('validation.headerName') }]} style={{ flex: '0 1 180px', minWidth: 0, marginBottom: 0 }}>
                                <Input aria-label={t('mcp.headerName')} placeholder="Authorization" />
                              </Form.Item>
                              <Form.Item {...field} name={[field.name, 'value']} rules={[{ required: true, message: t('validation.headerValue') }]} style={{ flex: 1, minWidth: 0, marginBottom: 0 }}>
                                <Input
                                  aria-label={t('mcp.headerValue')}
                                  placeholder="Bearer your-token"
                                  autoComplete="new-password"
                                  onFocus={(event) => {
                                    if (form.getFieldValue(['mcpHeaders', field.name, 'secret']) && event.currentTarget.value === AUTHORIZATION_MASK) {
                                      form.setFieldValue(['mcpHeaders', field.name, 'value'], '');
                                    }
                                  }}
                                />
                              </Form.Item>
                              <Form.Item {...field} name={[field.name, 'secret']} valuePropName="checked" style={{ flex: 'none', marginBottom: 0 }}>
                                <SecretCheckbox label={t('mcp.private')} hint={t('mcp.secretHint')} />
                              </Form.Item>
                              <Button type="text" aria-label={t('mcp.removeHeader')} onClick={() => remove(field.name)} icon={<MinusCircleOutlined aria-hidden="true" />} />
                            </div>
                          ))}
                          <Button block type="dashed" onClick={() => add()} icon={<AwStrokeIcon name="plus" />}>{t('mcp.addHeader')}</Button>
                        </Form.Item>
                      )}
                    </Form.List>
                    <Form.Item name="mcpTimeoutSeconds" label={t('mcp.timeout')} initialValue={60}
                      rules={[{ required: true, message: t('validation.timeout') }]} extra={t('mcp.timeoutHint')}>
                      <InputNumber min={1} max={600} precision={0} style={{ width: '100%' }} />
                    </Form.Item>
                  </>
                )}
              </Form.Item>
            </>
          )}
          {accessMode === 'manual' && skillTypeSelected && (
            <Form.Item name="installSpec" label={t('access.install')} rules={[{ required: true, message: t('validation.install') }]}
              tooltip={t('placeholder.installHint')}>
              <Input.TextArea rows={2} placeholder={t('placeholder.install')} />
            </Form.Item>
          )}
          {skillPackageForm ? (
            <Form.Item
              name="displayDescription"
              label={t('description')}
              rules={[{
                validator: (_, value) => (
                  displayCodePointLength(String(value ?? '')) > DISPLAY_DESCRIPTION_MAX_LENGTH
                    ? Promise.reject(new Error(t('package.descriptionMax')))
                    : Promise.resolve()
                ),
              }]}
            >
              <Input.TextArea
                rows={3}
                placeholder={t('placeholder.description')}
                onChange={(event) => {
                  followingDisplayRef.current.description = event.target.value === displayDefaultsRef.current.description;
                }}
              />
            </Form.Item>
          ) : (
            <Form.Item name="description" label={t('description')}>
              <Input.TextArea rows={2} placeholder={t('placeholder.description')} />
            </Form.Item>
          )}
        </Form>
      </Modal>
      <Modal closable={{ 'aria-label': t('close') }} title={t('connection.tools', { count: toolListResult?.tools?.length || 0 })} open={toolListResult !== null}
        footer={null} onCancel={() => setToolListResult(null)} width={680} className="aw-tool-list-modal"
        styles={{ body: { maxHeight: '60vh', overflowY: 'auto' } }}>
        {(toolListResult?.tools || []).length > 0 && <Collapse
          expandIconPosition="start"
          items={(toolListResult?.tools || []).map((tool, index) => ({
            key: `${tool.name || 'tool'}-${index}`,
            collapsible: 'icon',
            label: <Typography.Text strong style={{ display: 'block', maxWidth: '100%' }} ellipsis={{ tooltip: tool.name }}>{tool.name || '-'}</Typography.Text>,
            children: <>
              {tool.description && <Typography.Paragraph>{tool.description}</Typography.Paragraph>}
              {tool.inputSchema !== undefined && <Typography.Paragraph code style={{ whiteSpace: 'pre-wrap', marginBottom: 0 }}>
                {JSON.stringify(tool.inputSchema, null, 2)}
              </Typography.Paragraph>}
            </>,
          }))}
        />}
        {toolListResult?.tools?.length === 0 && <Typography.Text type="secondary">{t('connection.emptyTools')}</Typography.Text>}
      </Modal>

      <Modal
        closable={{ 'aria-label': t('close') }}
        title={t('category.manage')}
        open={categoryManageOpen}
        onCancel={() => setCategoryManageOpen(false)}
        footer={null}
        width={820}
        forceRender
      >
        <div className="aw-category-manage">
          <aside className="aw-category-pane">
            <div className="aw-category-pane-head">
              <strong>{t('category.directory')}</strong>
              <span className="aw-category-pane-count">{t('items', { count: categories.length })}</span>
              <Button
                size="small"
                type="text"
                icon={<AwStrokeIcon name="plus" />}
                onClick={() => runWithAccess('ADMIN', t('category.create'), () => startCreateCategory(editingCategoryId))}
              >
                {t('category.add')}</Button>
            </div>
            <div className="aw-category-tree" data-testid="category-manage-tree">
              {categories.length === 0 ? (
                <div className="aw-category-tree-empty">
                  <Typography.Text type="secondary">{t('category.empty')}</Typography.Text>
                </div>
              ) : (
                <Tree
                  treeData={manageTreeData}
                  titleRender={(node) => (
                    <span style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8 }}>
                      <span style={{ minWidth: 0, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                        {node.title as ReactNode}
                      </span>
                      {editingCategoryId === node.key && (
                        <span onClick={(event) => event.stopPropagation()} onKeyDown={(event) => event.stopPropagation()}>
                          <Popconfirm
                            title={t('category.deleteConfirm', { name: node.title as string })}
                            description={t('category.deleteHint')}
                            open={pendingDeleteCategoryId === node.key}
                            onOpenChange={(open) => { if (!open) setPendingDeleteCategoryId(null); }}
                            onConfirm={() => runWithAccess('ADMIN', t('category.delete'),
                              () => handleDeleteCategory(Number(node.key)))}
                            okText={t('delete')}
                            cancelText={t('cancel')}
                            okButtonProps={{ danger: true, loading: deleteCategoryMut.isPending }}
                          >
                            <Button type="text" size="small" danger icon={<AwStrokeIcon name="trash" />}
                              aria-label={t('category.deleteLabel', { name: node.title as string })}
                              title={t('category.delete')}
                              loading={deleteCategoryMut.isPending}
                              onClick={() => runWithAccess('ADMIN', t('category.delete'),
                                () => setPendingDeleteCategoryId(Number(node.key)))}
                            />
                          </Popconfirm>
                        </span>
                      )}
                    </span>
                  )}
                  selectedKeys={editingCategoryId != null ? [editingCategoryId] : []}
                  expandedKeys={categoryExpandedKeys}
                  onExpand={(keys) => setCategoryExpandedKeys(keys)}
                  onSelect={(keys) => {
                    // 取消选中不重置表单，避免误触丢失正在编辑的内容
                    if (keys.length === 0) return;
                    editCategory(Number(keys[0]));
                  }}
                  blockNode
                />
              )}
            </div>
            <p className="aw-category-pane-foot">{t('category.systemView')}</p>
          </aside>
          <div className="aw-category-editor">
            <div className="aw-category-editor-head">
              <div>
                <strong>{editingCategoryId != null ? t('category.editTitle') : t('category.createTitle')}</strong>
                <div className="aw-category-editor-sub">
                  {editingCategoryId != null
                    ? t('category.current', { path: categories.find((item) => item.id === editingCategoryId)?.path ?? '' })
                    : t('category.pickHint')}
                </div>
              </div>
            </div>
            <Form name="skillCategory" form={categoryForm} layout="vertical" className="aw-category-form">
              <Form.Item
                name="name"
                label={t('category.name')}
                rules={[
                  { required: true, message: t('validation.categoryName') },
                  { max: 50, message: t('validation.categoryNameMax') },
                ]}
              >
                <Input maxLength={50} placeholder={t('placeholder.categoryName')} showCount />
              </Form.Item>
              <Form.Item
                name="parentId"
                label={t('category.parent')}
                initialValue={UNCATEGORIZED}
                extra={t('category.parentHint')}
              >
                <TreeSelect
                  treeData={parentCategoryOptions}
                  treeDefaultExpandAll
                  treeLine
                  showSearch
                  treeNodeFilterProp="path"
                  treeNodeLabelProp="path"
                />
              </Form.Item>
              <Form.Item
                name="description"
                label={t('category.description')}
                extra={t('category.descriptionHint')}
              >
                <Input.TextArea rows={3} maxLength={1000} placeholder={t('placeholder.categoryDescription')} />
              </Form.Item>
            </Form>
            <div className="aw-category-editor-foot">
              <span className="aw-category-editor-hint">{t('category.editHint')}</span>
              <Button onClick={() => startCreateCategory(null)}>{t('category.cancelEdit')}</Button>
              <Button
                type="primary"
                loading={createCategoryMut.isPending || updateCategoryMut.isPending}
                onClick={handleCategorySubmit}
              >
                {t('category.save')}</Button>
            </div>
          </div>
        </div>
      </Modal>

      <Modal
        closable={{ 'aria-label': t('close') }}
        title={t('category.batch')}
        open={batchCategoryOpen}
        onCancel={() => setBatchCategoryOpen(false)}
        onOk={handleBatchApply}
        confirmLoading={batchApplying}
        okText={t('apply')}
        width={520}
      >
        <Typography.Paragraph type="secondary">
          {t('category.batchHint', { count: selectedRowKeys.length })}
        </Typography.Paragraph>
        <Form layout="vertical">
          <Form.Item label={t('category.target')}>
            <Select
              value={batchCategoryValue}
              onChange={setBatchCategoryValue}
              options={categorySelectOptions}
              aria-label={t('category.target')}
            />
          </Form.Item>
        </Form>
      </Modal>
    </>
  );
}

function modifierName(skill: Skill): string {
  return skill.modifierNameKind === 'USER_ID_FALLBACK' && skill.modifierId != null
    ? i18n.t('skill:modifierFallback', { id: skill.modifierId })
    : skill.modifierName || (skill.modifierId ? i18n.t('skill:modifierFallback', { id: skill.modifierId }) : '-');
}

function formatDateTime(value?: string) {
  if (!value) {
    return '-';
  }
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) {
    return value;
  }
  return formatSharedDateTime(value, { hour12: false });
}

function formatConnectionResult(result: SkillConnectionTestResult) {
  if (result.success) {
    return typeof result.durationMs === 'number'
      ? i18n.t('skill:connection.successDuration', { duration: formatNumber(result.durationMs) })
      : i18n.t('skill:connection.success');
  }
  const code = result.ownedFailureCode;
  const failureKeys = {
    SELECT_RUNTIME: 'connection.failures.SELECT_RUNTIME',
    RUNTIME_UNAVAILABLE: 'connection.failures.RUNTIME_UNAVAILABLE',
    EMPTY_CONFIG: 'connection.failures.EMPTY_CONFIG',
    INVALID_CONFIG_JSON: 'connection.failures.INVALID_CONFIG_JSON',
    SECRET_CRYPTO_UNAVAILABLE: 'connection.failures.SECRET_CRYPTO_UNAVAILABLE',
    CONNECTION_TIMEOUT: 'connection.failures.CONNECTION_TIMEOUT',
    CONNECTION_FAILED: 'connection.failures.CONNECTION_FAILED',
    LEGACY_RESULT_INCOMPATIBLE: 'connection.failures.LEGACY_RESULT_INCOMPATIBLE',
    TEST_INTERRUPTED: 'connection.failures.TEST_INTERRUPTED',
    RUNTIME_WAIT_TIMEOUT: 'connection.failures.RUNTIME_WAIT_TIMEOUT',
    INVALID_RESULT: 'connection.failures.INVALID_RESULT',
    REQUEST_CREATE_FAILED: 'connection.failures.REQUEST_CREATE_FAILED',
    DISPATCH_FAILED: 'connection.failures.DISPATCH_FAILED',
  } as const;
  const reason = code && Object.prototype.hasOwnProperty.call(failureKeys, code)
    && (code !== 'RUNTIME_WAIT_TIMEOUT' || typeof result.ownedFailureArgs?.seconds === 'number' && Number.isFinite(result.ownedFailureArgs.seconds))
    ? i18n.t(`skill:${failureKeys[code]}`, { seconds: formatNumber(result.ownedFailureArgs?.seconds ?? 0) })
    : result.message || i18n.t('skill:connection.unknown');
  return i18n.t('skill:connection.failureReason', { reason });
}

function detailAccessText(skill: Skill) {
  if (skill.sourceType === 'OSS_ZIP') {
    const lines = [
      i18n.t('skill:package.fileName', { name: skill.packageFileName || '-' }),
      i18n.t('skill:package.size', { size: skill.packageSize ? `${formatNumber(Math.ceil(skill.packageSize / 1024))} KB` : '-' }),
      i18n.t('skill:package.md5', { md5: skill.packageMd5 || '-' }),
    ];
    return lines.join('\n');
  }
  if (skill.type !== 'MCP') {
    return skill.installSpec || i18n.t('skill:access.noInstall');
  }
  try {
    const config = JSON.parse(skill.installSpec || '{}') as Record<string, unknown>;
    const headers = config.headers as Record<string, unknown> | undefined;
    if (headers) {
      config.headers = Object.fromEntries(Object.entries(headers).map(([name, value]) => [
        name, typeof value === 'object' && value !== null ? AUTHORIZATION_MASK : value,
      ]));
    }
    const env = config.env as Record<string, unknown> | undefined;
    if (env) config.env = Object.fromEntries(Object.entries(env).map(([name, value]) => [
      name, typeof value === 'object' && value !== null ? AUTHORIZATION_MASK : value,
    ]));
    return JSON.stringify(config, null, 2);
  } catch {
    return skill.installSpec || i18n.t('skill:access.noInstall');
  }
}

/** Tooltip 只透传子元素自身 props，Form.Item 注入的 checked/onChange 必须由组件显式接收再交给 Checkbox。 */
function SecretCheckbox({ checked, onChange, label, hint }: {
  checked?: boolean;
  onChange?: CheckboxProps['onChange'];
  label: string;
  hint: string;
}) {
  return (
    <Tooltip title={hint}>
      <Checkbox checked={checked} onChange={onChange} style={{ whiteSpace: 'nowrap' }}>{label}</Checkbox>
    </Tooltip>
  );
}

function mcpValues(raw: unknown) {
  return Object.entries((raw || {}) as Record<string, unknown>).map(([name, rawValue]) => {
    const secret = typeof rawValue === 'object' && rawValue !== null
      && ((rawValue as Record<string, unknown>).secret === true || (rawValue as Record<string, unknown>).kind === 'secretRef');
    return {
      name,
      secret,
      value: secret ? AUTHORIZATION_MASK : String(rawValue ?? ''),
    };
  });
}

function serializeMcpValues(entries: Array<{ name?: string; value?: string; secret?: boolean | string }> = []) {
  return Object.fromEntries(entries.filter((entry) => entry.name?.trim()).map((entry) => [
    entry.name!.trim(), (entry.secret === true || entry.secret === 'true')
      ? { secret: true, value: entry.value === AUTHORIZATION_MASK ? '' : (entry.value || '') }
      : (entry.value || ''),
  ]));
}

function pluginProviders(installSpec?: string): string[] {
  try {
    const parsed = JSON.parse(installSpec || '{}') as { providers?: string[] };
    return Array.isArray(parsed.providers) ? parsed.providers : [];
  } catch {
    return [];
  }
}
