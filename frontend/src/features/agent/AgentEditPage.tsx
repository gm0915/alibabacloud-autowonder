import { AgentRuntimePanel } from '@/features/runtime/AgentRuntimePanel';
import { useTranslation } from 'react-i18next';
import { useSystemLabel } from '@/shared/i18n/systemLabels';
import { i18n } from '@/shared/i18n';
import { useLocalizedValidation } from '@/shared/i18n/useLocalizedValidation';
import { PageBackButton } from '@/shared/ui/PageBackButton';
import { useEffect, useMemo, useState } from 'react';
import { type FocusEvent, useRef, type KeyboardEvent } from 'react';
import type { TextAreaRef } from 'antd/es/input/TextArea';
import { Select } from '@/shared/ui/AdaptiveSelect';
import {
  Alert, AutoComplete, Button, Form, Input, Modal, Popconfirm, Radio, Result, Empty, Space, Spin, Typography, message } from 'antd';
import { StatusTag, type StatusColorKey } from '@/shared/ui/StatusTag';
import { Table } from '@/shared/theme/ThemedTable';
import { AwStrokeIcon } from '@/shared/ui/AwStrokeIcon';
import { DetailTopAction, useDetailBack, useMobileEditGuard } from '@/shared/ui/MobileDetail';
import { useDisplayMode } from '@/shared/layout/DisplayModeProvider';
import { useParams, useNavigate, useLocation } from 'react-router-dom';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import {
  useAgent, useAgentVersion, useEditConfig, useSubmitForReview, useUpdateAgent,
  useAddRepoPerm, useRemoveRepoPerm, useAddSkill, useRemoveSkill,
  useAddEnvironmentVariableRef, useRemoveEnvironmentVariableRef, useAgentSdlcOptions,
  useWorkspaceAgentVersionNo,
} from './hooks';
import { listRepos } from '@/features/repo/api';
import { listSkills, listSkillReferences } from '@/features/skill/api';
import { parseDecimalId } from '@/features/skill/references';
import {
  getAgentRoleCodeOptions, getAgentRoleNameOptions, getEvolutionModeOptions, getRoleCodeByName, getRoleNameByCode,
  withCustomRoleOption,
} from './constants';
import type { ColumnsType } from 'antd/es/table';
import type { EvolutionMode, UpdateAgentRequest, UpdateConfigRequest } from './api';
import { useAccessCommand } from '@/shared/auth/useAccessCommand';
import { useAuthStore } from '@/shared/auth/store';
import { environmentVariablesQueryKey, useEnvironmentVariables } from '@/features/environmentVariables/hooks';
import type { AgentEnvironmentVariableRef } from './api';
import {
  diffEnvironmentBindings, hasPublishedEnvironmentBindings, publishedEnvironmentBindingIds,
  type EnvironmentBindingState,
} from './environmentBindings';
import type { WorkspaceAccessLevel } from '@/shared/types/common';
import './AgentForm.css';

const { TextArea } = Input;

const permLevelColorKeys: Record<string, StatusColorKey> = {
  READ: 'gray', WRITE: 'blue', ADMIN: 'violet',
};

interface RepoPermRow {
  repoId: number;
  repoName: string;
  permLevel: string;
  allowedBranchPatterns: string[];
}

interface SkillRow {
  skillId: number;
  skillName: string;
  type: 'SKILL' | 'MCP' | 'PLUGIN' | 'HOOK';
  version?: number;
}

interface EnvironmentBindingRow extends AgentEnvironmentVariableRef {
  bindingState: EnvironmentBindingState;
}

function extractList<T>(value: T[] | { list?: T[] } | undefined): T[] {
  if (!value) return [];
  return Array.isArray(value) ? value : (value.list ?? []);
}

function uniqueBy<T>(items: T[], keyOf: (item: T) => string | number): T[] {
  return [...new Map(items.map(item => [keyOf(item), item])).values()];
}

function errorMessage(e: unknown, fallback: string) {
  return e instanceof Error && e.message ? e.message : fallback;
}

function evolutionModeFromIdentity(identityJson?: string | null): EvolutionMode {
  if (!identityJson) return 'ASSISTED';
  try {
    const parsed = JSON.parse(identityJson) as { evolutionMode?: string };
    if (parsed.evolutionMode === 'MANUAL' || parsed.evolutionMode === 'ASSISTED' || parsed.evolutionMode === 'AUTO_PROPOSAL') {
      return parsed.evolutionMode;
    }
  } catch {
    // Ignore malformed legacy identity JSON and fall back to the safe assisted mode.
  }
  return 'ASSISTED';
}

interface AgentFormValues {
  name?: string;
  avatarUrl?: string;
  roleName?: string;
  roleCode?: string;
  businessBackground?: string;
  responsibilities?: string;
  sdlcId?: number | null;
  evolutionMode?: EvolutionMode;
}

interface EnvironmentBindingOperation {
  context: string;
  generation: number;
  key: string;
  token: number;
}

interface EnvironmentBindingBoundary {
  workspaceId: number | undefined;
  agentId: number;
  accessLevel: WorkspaceAccessLevel | null;
  context: string;
  generation: number;
}

function environmentBindingContext(
  workspaceId: number | undefined,
  agentId: number,
  accessLevel: WorkspaceAccessLevel | null,
) {
  return `${workspaceId ?? 'none'}:${agentId}:${accessLevel ?? 'none'}`;
}

function environmentBindingServerScope(workspaceId: number | undefined, agentId: number) {
  return `${workspaceId ?? 'none'}:${agentId}`;
}

/** name/avatarUrl belong to the agent row and are patched separately, never sent to /config. */
function versionConfig(values: AgentFormValues): UpdateConfigRequest {
  return {
    roleName: values.roleName,
    roleCode: values.roleCode,
    businessBackground: values.businessBackground,
    responsibilities: values.responsibilities,
    sdlcId: values.sdlcId,
    evolutionMode: values.evolutionMode,
  };
}

export function AgentEditPage() {
  const { t } = useTranslation('agent');
  const systemLabel = useSystemLabel();
  const { id } = useParams<{ id: string }>();
  const navigate = useNavigate();
  const location = useLocation();
  const agentId = Number(id);
  const { isMobile, isMobileBrowser } = useDisplayMode();
  const back = useDetailBack(`/agents/${agentId}`);
  const [form] = Form.useForm();
  const businessBackgroundRef = useRef<TextAreaRef>(null);
  const environmentSectionRef = useRef<HTMLDivElement>(null);
  const capabilitySectionRef = useRef<HTMLDivElement | null>(null);
  const deepLinkScrollKeyRef = useRef<string | null>(null);
  const accessCommand = useAccessCommand();
  const queryClient = useQueryClient();
  const workspaceId = useAuthStore((state) => state.currentWorkspace?.id);
  const accessLevel = useAuthStore((state) => state.accessLevel);
  const readOnlyDomains = useAuthStore((state) => state.readOnlyDomains);
  const canManageEnvironmentVariables = useAuthStore((state) => state.hasAccess('READ_WRITE'));

  const searchParams = useMemo(() => new URLSearchParams(location.search), [location.search]);
  const skillIdParam = searchParams.get('skillId');
  const workspaceIdParam = searchParams.get('workspaceId');
  const deepLinkRequested = skillIdParam !== null;
  const deepLinkSkillId = deepLinkRequested ? parseDecimalId(skillIdParam) : null;
  const deepLinkSkillInvalid = deepLinkRequested && deepLinkSkillId === null;
  const deepLinkWorkspaceParamPresent = workspaceIdParam !== null;
  const deepLinkWorkspaceId = deepLinkWorkspaceParamPresent ? parseDecimalId(workspaceIdParam) : null;
  const deepLinkWorkspaceInvalid = deepLinkRequested
    && deepLinkWorkspaceParamPresent
    && deepLinkWorkspaceId === null;
  const accessLevelReady = accessLevel !== null;
  const workspaceReady = workspaceId !== undefined && workspaceId !== null;
  const deepLinkWorkspaceMismatch = deepLinkRequested
    && accessLevelReady
    && workspaceReady
    && !deepLinkWorkspaceInvalid
    && deepLinkWorkspaceParamPresent
    && workspaceId !== deepLinkWorkspaceId;
  const deepLinkEligible = deepLinkRequested
    && deepLinkSkillId !== null
    && !deepLinkWorkspaceInvalid
    && accessLevelReady
    && workspaceReady
    && !deepLinkWorkspaceMismatch;

  const { data: agent, isLoading, isError, error: agentError } = useAgent(agentId);
  useLocalizedValidation(form, Boolean(agentId) && !Number.isNaN(agentId) && !isLoading && !isError && Boolean(agent));
  const latestVersionNo = agent?.latestVersionNo ?? 0;
  const deepLinkVersionId = deepLinkEligible && agent
    ? (agent.editingVersionId ?? agent.onlineVersionId ?? null)
    : null;
  const {
    data: resolvedVersionNo,
    isLoading: isVersionNoLoading,
    isError: isVersionNoError,
    refetch: refetchVersionNo,
  } = useWorkspaceAgentVersionNo(agentId, workspaceId, deepLinkVersionId);
  const deepLinkVersionNo = resolvedVersionNo && resolvedVersionNo > 0 ? resolvedVersionNo : 0;
  const effectiveVersionNo = deepLinkRequested ? deepLinkVersionNo : latestVersionNo;
  const {
    data: versionDetail,
    isLoading: isVersionDetailLoading,
    isFetching: isVersionDetailFetching,
    isError: isVersionDetailError,
    error: versionDetailError,
    refetch: refetchVersionDetail,
  } = useAgentVersion(agentId, effectiveVersionNo);
  const deepLinkVersionMatches = Boolean(
    deepLinkEligible
    && agent
    && versionDetail
    && deepLinkVersionId != null
    && deepLinkVersionNo > 0
    && versionDetail.id === deepLinkVersionId
    && versionDetail.agentId === agentId
    && versionDetail.versionNo === deepLinkVersionNo,
  );
  const deepLinkVersionReady = deepLinkVersionMatches
    && !isVersionDetailLoading
    && !isVersionDetailError;
  const deepLinkTargetPresent = deepLinkVersionReady
    && Boolean(versionDetail?.skills?.some((skillRef) => skillRef.skillId === deepLinkSkillId));
  const deepLinkRefsQuery = useQuery({
    queryKey: ['skill', workspaceId, 'references', deepLinkSkillId],
    queryFn: ({ signal }) => listSkillReferences(deepLinkSkillId as number, signal),
    enabled: deepLinkEligible && Boolean(agent) && deepLinkVersionReady,
    staleTime: 0,
    retry: false,
  });
  const deepLinkAgentEntry = useMemo(() => {
    const agents = deepLinkRefsQuery.data?.agents;
    if (!Array.isArray(agents)) return undefined;
    return agents.find((entry) => String(entry.agentId) === String(agentId));
  }, [deepLinkRefsQuery.data, agentId]);
  useEffect(() => {
    if (!deepLinkVersionReady || !deepLinkTargetPresent) return;
    const key = `${workspaceId}:${agentId}:${deepLinkSkillId}:${deepLinkVersionId}`;
    if (deepLinkScrollKeyRef.current === key) return;
    deepLinkScrollKeyRef.current = key;
    const timer = window.setTimeout(() => {
      const section = capabilitySectionRef.current;
      if (!section) return;
      section.focus({ preventScroll: true });
      section.scrollIntoView?.({ block: 'start' });
    }, 0);
    return () => window.clearTimeout(timer);
  }, [deepLinkVersionReady, deepLinkTargetPresent, workspaceId, agentId, deepLinkSkillId, deepLinkVersionId]);
  const isPlatform = agent?.kind === 'PLATFORM';
  const isPendingReview = agent?.status === 'PENDING_REVIEW';

  const editConfig = useEditConfig();
  const updateAgent = useUpdateAgent();
  const submitForReview = useSubmitForReview();
  const addRepoPerm = useAddRepoPerm();
  const removeRepoPerm = useRemoveRepoPerm();
  const addSkillMut = useAddSkill();
  const removeSkillMut = useRemoveSkill();
  const addEnvironmentVariableRef = useAddEnvironmentVariableRef();
  const removeEnvironmentVariableRef = useRemoveEnvironmentVariableRef();
  const environmentVariableLibrary = useEnvironmentVariables(canManageEnvironmentVariables);

  // Local state for relation tables (bound to agent's current relations)
  const [repoPerms, setRepoPerms] = useState<RepoPermRow[]>([]);
  const [skills, setSkills] = useState<SkillRow[]>([]);
  const [saveFeedback, setSaveFeedback] = useState<boolean | null>(null);
  const [roleNameQuery, setRoleNameQuery] = useState('');
  const [roleCodeQuery, setRoleCodeQuery] = useState('');

  // Selector state
  const [repoModalOpen, setRepoModalOpen] = useState(false);
  const [skillModalOpen, setSkillModalOpen] = useState(false);
  const [selectedRepoIds, setSelectedRepoIds] = useState<number[]>([]);
  const [selectedPermLevel, setSelectedPermLevel] = useState('READ');
  const [selectedBranchPatterns, setSelectedBranchPatterns] = useState<string[]>([]);
  const [editingRepoPerm, setEditingRepoPerm] = useState<RepoPermRow | null>(null);
  const [editingPermLevel, setEditingPermLevel] = useState('READ');
  const [editingBranchPatterns, setEditingBranchPatterns] = useState<string[]>([]);
  const [selectedSkillIds, setSelectedSkillIds] = useState<number[]>([]);
  const [environmentModalOpen, setEnvironmentModalOpen] = useState(false);
  const [submitNoteOpen, setSubmitNoteOpen] = useState(false);
  const [submitNote, setSubmitNote] = useState('');
  const [selectedEnvironmentVariableId, setSelectedEnvironmentVariableId] = useState<number>();
  const [environmentBindingError, setEnvironmentBindingError] = useState<{ error: unknown }>();
  const [environmentMountError, setEnvironmentMountError] = useState<{ error: unknown }>();
  const [pendingEnvironmentOperation, setPendingEnvironmentOperation] = useState<EnvironmentBindingOperation>();
  const environmentOperationTokens = useRef(new Map<string, number>());
  const nextEnvironmentOperationToken = useRef(0);
  const pendingEnvironmentServerOperations = useRef(new Map<string, Map<number, string>>());
  const [, setEnvironmentServerOperationRevision] = useState(0);
  const [, setEnvironmentBoundaryRevision] = useState(0);
  const environmentBoundaryRef = useRef<EnvironmentBindingBoundary>({
    workspaceId,
    agentId,
    accessLevel,
    context: environmentBindingContext(workspaceId, agentId, accessLevel),
    generation: 0,
  });
  if (environmentBoundaryRef.current.agentId !== agentId
      || environmentBoundaryRef.current.workspaceId !== workspaceId
      || environmentBoundaryRef.current.accessLevel !== accessLevel) {
    const previousGeneration = environmentBoundaryRef.current.generation;
    environmentBoundaryRef.current = {
      workspaceId,
      agentId,
      accessLevel,
      context: environmentBindingContext(workspaceId, agentId, accessLevel),
      generation: previousGeneration + 1,
    };
    environmentOperationTokens.current.clear();
  }
  const environmentBoundaryGeneration = environmentBoundaryRef.current.generation;
  const environmentContext = environmentBoundaryRef.current.context;
  const currentEnvironmentServerScope = environmentBindingServerScope(workspaceId, agentId);
  const environmentServerOperationPending = (pendingEnvironmentServerOperations.current
    .get(currentEnvironmentServerScope)?.size ?? 0) > 0;
  const environmentOperationPending = pendingEnvironmentOperation?.context === environmentContext
    && pendingEnvironmentOperation.generation === environmentBoundaryGeneration;
  const environmentVersionReady = Boolean(versionDetail)
    && !isVersionDetailLoading
    && !isVersionDetailError;

  useEffect(() => {
    if (location.hash !== '#environment' || !environmentVersionReady) return;
    environmentSectionRef.current?.focus({ preventScroll: true });
    environmentSectionRef.current?.scrollIntoView?.({ block: 'center' });
  }, [location.hash, environmentVersionReady, agentId]);

  const isEnvironmentOperationCurrent = (operation: EnvironmentBindingOperation) => {
    const boundary = environmentBoundaryRef.current;
    return boundary.context === operation.context
      && boundary.generation === operation.generation
      && environmentOperationTokens.current.get(operation.key) === operation.token;
  };
  const hasPendingEnvironmentServerOperation = () =>
    (pendingEnvironmentServerOperations.current
      .get(environmentBindingServerScope(
        useAuthStore.getState().currentWorkspace?.id,
        agentId,
      ))?.size ?? 0) > 0;

  // Reference data — PageResult envelopes; extractList also tolerates legacy raw arrays
  const { data: reposRaw } = useQuery({ queryKey: ['repos', 1, 100], queryFn: () => listRepos({ page: 1, size: 100 }) });
  const { data: skillsRaw } = useQuery({ queryKey: ['skills', 1, 100], queryFn: () => listSkills({ page: 1, size: 100 }) });
  // 与创建页共用全量流程选项，避免只能看到前 100 条而在编辑时丢失已有绑定。
  const sdlcOptions = useAgentSdlcOptions();
  // Safe extract: handle both PageResult and raw array
  const reposList = useMemo(() => extractList(reposRaw), [reposRaw]);
  const skillsList = useMemo(() => extractList(skillsRaw), [skillsRaw]);
  const mountedEnvironmentVariables = useMemo(
    () => uniqueBy(versionDetail?.environmentVariables ?? [], variable => variable.id),
    [versionDetail],
  );
  const availableEnvironmentVariables = useMemo(() => {
    const mountedIds = new Set(mountedEnvironmentVariables.map(variable => variable.id));
    return (environmentVariableLibrary.data ?? []).filter(variable => !mountedIds.has(variable.id));
  }, [environmentVariableLibrary.data, mountedEnvironmentVariables]);
  // The agent row exposes published bindings only when a published version exists; the version
  // detail above is always the latest version (draft or in-review).
  const publishedEnvironmentVariables = useMemo(
    () => (hasPublishedEnvironmentBindings(agent)
      ? uniqueBy(agent?.environmentVariables ?? [], variable => variable.id)
      : []),
    [agent],
  );
  const publishedEnvironmentVariableIds = useMemo(
    () => publishedEnvironmentBindingIds(publishedEnvironmentVariables),
    [publishedEnvironmentVariables],
  );
  const environmentBindingDiff = useMemo(
    () => diffEnvironmentBindings(publishedEnvironmentVariables, mountedEnvironmentVariables),
    [publishedEnvironmentVariables, mountedEnvironmentVariables],
  );
  const environmentBindingRows = useMemo<EnvironmentBindingRow[]>(
    () => mountedEnvironmentVariables.map(variable => ({
      ...variable,
      bindingState: publishedEnvironmentVariableIds.has(variable.id) ? 'published' : 'pending',
    })),
    [mountedEnvironmentVariables, publishedEnvironmentVariableIds],
  );

  useEffect(() => useAuthStore.subscribe((state, previous) => {
    const nextWorkspaceId = state.currentWorkspace?.id;
    const previousWorkspaceId = previous.currentWorkspace?.id;
    if (nextWorkspaceId === previousWorkspaceId && state.accessLevel === previous.accessLevel) return;
    const current = environmentBoundaryRef.current;
    environmentBoundaryRef.current = {
      workspaceId: nextWorkspaceId,
      agentId: current.agentId,
      accessLevel: state.accessLevel,
      context: environmentBindingContext(nextWorkspaceId, current.agentId, state.accessLevel),
      generation: current.generation + 1,
    };
    environmentOperationTokens.current.clear();
    setEnvironmentModalOpen(false);
    setSelectedEnvironmentVariableId(undefined);
    setEnvironmentBindingError(undefined);
    setEnvironmentMountError(undefined);
    setPendingEnvironmentOperation(undefined);
    setEnvironmentBoundaryRevision(revision => revision + 1);
  }), []);

  useEffect(() => {
    setEnvironmentModalOpen(false);
    setSelectedEnvironmentVariableId(undefined);
    setEnvironmentBindingError(undefined);
    setEnvironmentMountError(undefined);
    setPendingEnvironmentOperation(undefined);
    environmentOperationTokens.current.clear();
  }, [environmentBoundaryGeneration]);

  const initial = useMemo<AgentFormValues>(() => ({
    ...(agent && { name: agent.name, avatarUrl: agent.avatarUrl ?? '' }),
    ...(versionDetail && {
      roleName: versionDetail.roleName,
      roleCode: versionDetail.roleCode,
      businessBackground: versionDetail.businessBackground,
      responsibilities: versionDetail.responsibilities,
      sdlcId: versionDetail.sdlcId,
      evolutionMode: versionDetail.evolutionMode || evolutionModeFromIdentity(versionDetail.identityJson),
    }),
  }), [agent, versionDetail]);
  const previous = useRef<{ scope: string; values: AgentFormValues }>();
  useEffect(() => {
    if (!agent) return;
    // Relation mutations refetch agent/version data. Preserve fields already being edited.
    const baseline = previous.current;
    const next = { ...initial };
    if (isMobileBrowser && baseline?.scope === currentEnvironmentServerScope) {
      for (const key of Object.keys(initial) as (keyof AgentFormValues)[]) {
        if ((form.getFieldValue(key) ?? '') !== (baseline.values[key] ?? '')) delete next[key];
      }
    }
    form.setFieldsValue(next);
    previous.current = { scope: currentEnvironmentServerScope, values: initial };
  }, [agent, form, initial, isMobileBrowser, currentEnvironmentServerScope]);

  const draft: AgentFormValues | undefined = Form.useWatch([], form);
  const changes = draft
    ? (Object.keys(draft) as (keyof AgentFormValues)[]).filter(key => (draft[key] ?? '') !== (initial[key] ?? '')).length
    : 0;
  const saving = editConfig.isPending || updateAgent.isPending || submitForReview.isPending;
  const allowNextNavigation = useMobileEditGuard(changes > 0 || saving || (submitNoteOpen && !!submitNote.trim()));

  useEffect(() => {
    if (!versionDetail) return;

    setRepoPerms(uniqueBy((versionDetail.repoPerms ?? []).map((perm) => {
      const repo = reposList.find((item) => item.id === perm.repoId);
      return {
        repoId: perm.repoId,
        repoName: repo?.name || `#${perm.repoId}`,
        permLevel: perm.permLevel,
        allowedBranchPatterns: perm.allowedBranchPatterns ?? [],
      };
    }), item => item.repoId));

    setSkills(uniqueBy((versionDetail.skills ?? []).map((skillRef) => {
      const skill = skillsList.find((item) => item.id === skillRef.skillId);
      return {
        skillId: skillRef.skillId,
        // 本地技能列表只取第一页，优先用服务端解析出的名称，避免已绑定能力退化成 #id
        skillName: skillRef.skillName || skill?.name || `#${skillRef.skillId}`,
        type: skill?.type || 'SKILL',
        version: skill?.version,
      };
    }), item => item.skillId));

  }, [versionDetail, reposList, skillsList]);

  if (!agentId || isNaN(agentId)) return (
    <Result status="404" title={t('errors.invalidId')} extra={<Button onClick={() => navigate(-1)}>{t('actions.back')}</Button>} />
  );
  if (deepLinkRequested && (!accessLevelReady || !workspaceReady)) {
    return <Spin size="large" style={{ display: 'block', margin: '100px auto' }} />;
  }
  if (deepLinkRequested && (deepLinkSkillInvalid || deepLinkWorkspaceInvalid || deepLinkWorkspaceMismatch)) {
    const reason = deepLinkSkillInvalid
      ? t('skillDeepLink.invalidSkillId')
      : deepLinkWorkspaceInvalid
        ? t('skillDeepLink.invalidWorkspace')
        : t('skillDeepLink.workspaceMismatch');
    return (
      <Result
        status="warning"
        title={reason}
        extra={<Button onClick={() => navigate(-1)}>{t('actions.back')}</Button>}
      />
    );
  }
  if (isLoading) return <Spin size="large" style={{ display: 'block', margin: '100px auto' }} />;
  if (isError || !agent) {
    if (deepLinkRequested) {
      const agentMissing = Boolean(
        agentError && typeof agentError === 'object' && 'code' in agentError
        && (agentError as { code?: unknown }).code === '14001',
      );
      return (
        <Result
          status="error"
          title={t('errors.load')}
          subTitle={t(agentMissing ? 'skillDeepLink.agentDeleted' : 'skillDeepLink.agentLoadFailed')}
          extra={<Button onClick={() => navigate(-1)}>{t('actions.back')}</Button>}
        />
      );
    }
    return (
      <Result status="error" title={t('errors.load')} extra={<Button onClick={() => navigate(-1)}>{t('actions.back')}</Button>} />
    );
  }

  const canWriteAgent = accessLevel === 'READ_WRITE' || accessLevel === 'ADMIN';
  const agentDomainReadOnly = accessLevel !== null
    && accessLevel !== 'ADMIN'
    && readOnlyDomains.includes('AGENT');
  const deepLinkPermissionIssue: 'forbiddenReadOnly' | 'agentDomainReadOnly' | null = !canWriteAgent
    ? 'forbiddenReadOnly'
    : agentDomainReadOnly
      ? 'agentDomainReadOnly'
      : null;
  let deepLinkIssueKey: 'noValidVersion' | 'versionLoadFailed' | 'versionMismatch' | null = null;
  let deepLinkShowLoading = false;
  let deepLinkRetry: (() => void) | null = null;
  if (deepLinkRequested) {
    if (deepLinkVersionId == null) {
      deepLinkIssueKey = 'noValidVersion';
    } else if (isVersionNoLoading || (resolvedVersionNo === undefined && !isVersionNoError)) {
      deepLinkShowLoading = true;
    } else if (isVersionNoError) {
      deepLinkIssueKey = 'versionLoadFailed';
      deepLinkRetry = () => { void refetchVersionNo(); };
    } else if (deepLinkVersionNo === 0) {
      deepLinkIssueKey = 'noValidVersion';
    } else if (isVersionDetailLoading) {
      deepLinkShowLoading = true;
    } else if (isVersionDetailError) {
      deepLinkIssueKey = 'versionLoadFailed';
      deepLinkRetry = () => { void refetchVersionDetail(); };
    } else if (versionDetail && !deepLinkVersionMatches) {
      deepLinkIssueKey = 'versionMismatch';
    }
  }
  const deepLinkVersionUsable = deepLinkRequested
    && !deepLinkIssueKey
    && !deepLinkShowLoading
    && deepLinkVersionMatches;
  const deepLinkPending = deepLinkVersionUsable && versionDetail?.status === 'PENDING_REVIEW';
  const deepLinkWriteBlocked = deepLinkRequested
    && (!deepLinkVersionUsable || Boolean(deepLinkPermissionIssue) || deepLinkPending);
  const deepLinkStatusLabel = deepLinkPending
    ? t('skillDeepLink.statusPending')
    : versionDetail?.id === agent.onlineVersionId
      ? t('skillDeepLink.statusOnline')
      : t('skillDeepLink.statusDraft');
  const deepLinkTargetSkill = versionDetail?.skills?.find((skillRef) => skillRef.skillId === deepLinkSkillId);
  const deepLinkSkillName = deepLinkTargetSkill?.skillName
    || skillsList.find((skill) => skill.id === deepLinkSkillId)?.name
    || `#${deepLinkSkillId}`;
  const deepLinkOnlineOccupied = Boolean(
    deepLinkAgentEntry?.references?.some((ref) => ref.source === 'ONLINE'),
  );
  const deepLinkIssueMessage = deepLinkIssueKey === 'versionLoadFailed'
    ? t('skillDeepLink.versionLoadFailed')
    : deepLinkIssueKey === 'versionMismatch'
      ? t('skillDeepLink.versionMismatch')
      : t('skillDeepLink.noValidVersion');
  const deepLinkBlockedMessage = deepLinkPending
    ? t('skillDeepLink.calloutWaitReview')
    : deepLinkPermissionIssue === 'agentDomainReadOnly'
      ? t('skillDeepLink.agentDomainReadOnly')
      : deepLinkPermissionIssue === 'forbiddenReadOnly'
        ? t('skillDeepLink.forbiddenReadOnly')
        : deepLinkIssueMessage;

  // Only patch when a value actually changed: an unconditional PATCH would bump the agent's
  // optimistic-lock version on every draft save and can trip a spurious version conflict.
  const buildAgentPatch = (values: AgentFormValues): UpdateAgentRequest => {
    const patch: UpdateAgentRequest = {};
    const name = (values.name ?? '').trim();
    if (name && name !== agent.name) {
      patch.name = name;
    }
    const avatarUrl = (values.avatarUrl ?? '').trim();
    if (avatarUrl !== (agent.avatarUrl ?? '')) {
      patch.avatarUrl = avatarUrl === '' ? null : avatarUrl;
    }
    return patch;
  };

  const persistForm = async (values: AgentFormValues): Promise<boolean> => {
    const patch = buildAgentPatch(values);
    const agentPatched = Object.keys(patch).length > 0;
    if (agentPatched) {
      await updateAgent.mutateAsync({ id: agentId, payload: patch });
    }
    await editConfig.mutateAsync({ agentId, config: versionConfig(values) });
    return agentPatched;
  };

  const handleSave = () => {
    if (deepLinkWriteBlocked) {
      message.warning(deepLinkBlockedMessage);
      return;
    }
    if (hasPendingEnvironmentServerOperation()) {
      message.warning(i18n.t('edit.mountPendingSave', { ns: 'agent' }));
      return;
    }
    accessCommand('READ_WRITE', t('actions.saveConfig'), async () => {
      try {
        const values: AgentFormValues = await form.validateFields();
        const agentPatched = await persistForm(values);
        message.success(i18n.t(agentPatched ? 'edit.nameConfigSaved' : 'edit.configSaved', { ns: 'agent' }));
        if (isMobile) {
          allowNextNavigation();
          back();
        } else {
          setSaveFeedback(agentPatched);
        }
      } catch (e: unknown) {
        if (e instanceof Error && e.message) message.error(e.message);
      }
    });
  };

  const handleSubmit = () => {
    if (deepLinkWriteBlocked) {
      message.warning(deepLinkBlockedMessage);
      return;
    }
    if (hasPendingEnvironmentServerOperation()) {
      message.warning(i18n.t('edit.mountPendingSubmit', { ns: 'agent' }));
      return;
    }
    accessCommand('READ_WRITE', t('actions.submitReview'), async () => {
      try {
        await form.validateFields();
        setSubmitNoteOpen(true);
      } catch {
        // antd renders the field-level errors; the note dialog only opens for a valid form.
      }
    });
  };

  const handleConfirmSubmit = async () => {
    if (deepLinkWriteBlocked) {
      message.warning(deepLinkBlockedMessage);
      return;
    }
    try {
      const values: AgentFormValues = await form.validateFields();
      await persistForm(values);
      const note = submitNote.trim();
      await submitForReview.mutateAsync({ agentId, note: note || undefined });
      setSubmitNoteOpen(false);
      setSubmitNote('');
      message.success(i18n.t('edit.submitted', { ns: 'agent' }));
      allowNextNavigation();
      back();
    } catch (e: unknown) {
      const msg = errorMessage(e, i18n.t('errors.submit', { ns: 'agent' }));
      message.error(msg);
    }
  };

  const handleRoleNameSelect = (value: string) => {
    const roleCode = getRoleCodeByName(value);
    if (roleCode) {
      form.setFieldsValue({ roleCode });
    }
  };

  const handleRoleCodeSelect = (value: string) => {
    const roleName = getRoleNameByCode(value);
    if (roleName) {
      form.setFieldsValue({ roleName });
    }
  };

  const handleRoleCodeBlur = (e: FocusEvent<HTMLInputElement>) => {
    const normalized = e.target.value.trim().toUpperCase();
    form.setFieldsValue({ roleCode: normalized });
  };

  const handleRoleCodeKeyDown = (e: KeyboardEvent<HTMLInputElement>) => {
    if (e.key === ' ') {
      e.preventDefault();
      const normalized = e.currentTarget.value.trim().toUpperCase();
      form.setFieldsValue({ roleCode: normalized });
      businessBackgroundRef.current?.focus();
    }
  };

  const handleAddRepo = () => {
    if (selectedRepoIds.length === 0) return;
    accessCommand('READ_WRITE', t('actions.addRepo'), async () => {
      try {
        await Promise.all(selectedRepoIds.map(repoId =>
          addRepoPerm.mutateAsync({ agentId, repoId, permLevel: selectedPermLevel, allowedBranchPatterns: selectedBranchPatterns })));
        const added = selectedRepoIds.map(repoId => {
          const repo = reposList.find(r => r.id === repoId);
          return { repoId, repoName: repo?.name || `#${repoId}`, permLevel: selectedPermLevel, allowedBranchPatterns: selectedBranchPatterns };
        });
        setRepoPerms(prev => uniqueBy([...prev, ...added], item => item.repoId));
        setRepoModalOpen(false);
        setSelectedRepoIds([]);
        setSelectedBranchPatterns([]);
      } catch (e) {
        message.error(errorMessage(e, i18n.t('errors.addRepo', { ns: 'agent' })));
      }
    });
  };

  const openEditRepoPerm = (repo: RepoPermRow) => {
    accessCommand('READ_WRITE', t('actions.editRepo'), () => {
      setEditingRepoPerm(repo);
      setEditingPermLevel(repo.permLevel);
      setEditingBranchPatterns(repo.allowedBranchPatterns);
    });
  };

  const handleEditRepoPerm = () => {
    if (!editingRepoPerm) return;
    accessCommand('READ_WRITE', t('actions.editRepo'), async () => {
      try {
        await addRepoPerm.mutateAsync({
          agentId,
          repoId: editingRepoPerm.repoId,
          permLevel: editingPermLevel,
          allowedBranchPatterns: editingBranchPatterns,
        });
        setRepoPerms(previous => previous.map(repo => repo.repoId === editingRepoPerm.repoId
          ? { ...repo, permLevel: editingPermLevel, allowedBranchPatterns: editingBranchPatterns }
          : repo));
        setEditingRepoPerm(null);
      } catch (e) {
        message.error(errorMessage(e, i18n.t('errors.editRepo', { ns: 'agent' })));
      }
    });
  };

  const handleRemoveRepo = (repoId: number) => {
    accessCommand('READ_WRITE', t('actions.removeRepo'), () => {
      removeRepoPerm.mutate({ agentId, repoId }, {
        onSuccess: () => setRepoPerms(prev => prev.filter(r => r.repoId !== repoId)),
        onError: (e) => message.error(errorMessage(e, i18n.t('errors.removeRepo', { ns: 'agent' }))),
      });
    });
  };

  const handleAddSkill = () => {
    if (selectedSkillIds.length === 0) return;
    accessCommand('READ_WRITE', t('actions.addCapability'), async () => {
      try {
        await Promise.all(selectedSkillIds.map(skillId => addSkillMut.mutateAsync({ agentId, skillId })));
        const added = selectedSkillIds.map(skillId => {
          const skill = skillsList.find(s => s.id === skillId);
          return {
            skillId,
            skillName: skill?.name || `#${skillId}`,
            type: skill?.type || 'SKILL',
            version: skill?.version,
          };
        });
        setSkills(prev => uniqueBy([...prev, ...added], item => item.skillId));
        setSkillModalOpen(false);
        setSelectedSkillIds([]);
      } catch (e) {
        message.error(errorMessage(e, i18n.t('errors.addCapability', { ns: 'agent' })));
      }
    });
  };

  const handleRemoveSkill = (skillId: number) => {
    if (deepLinkWriteBlocked) {
      message.warning(deepLinkBlockedMessage);
      return;
    }
    accessCommand('READ_WRITE', t('actions.removeCapability'), () => {
      removeSkillMut.mutate({ agentId, skillId }, {
        onSuccess: () => {
          setSkills(prev => prev.filter(s => s.skillId !== skillId));
          if (deepLinkRequested && deepLinkSkillId != null) {
            void queryClient.invalidateQueries({
              queryKey: ['skill', workspaceId, 'references', deepLinkSkillId],
            });
          }
        },
        onError: (e) => message.error(errorMessage(e, i18n.t('errors.removeCapability', { ns: 'agent' }))),
      });
    });
  };

  const handleAddEnvironmentVariable = () => {
    if (!environmentVersionReady || !selectedEnvironmentVariableId || environmentOperationPending) return;
    const environmentVariableId = selectedEnvironmentVariableId;
    const operationKey = `mount:${environmentVariableId}`;
    if (environmentOperationTokens.current.has(operationKey)) return;
    accessCommand('READ_WRITE', t('actions.mountVariable'), async () => {
      const auth = useAuthStore.getState();
      const operationWorkspaceId = auth.currentWorkspace?.id;
      const operationAccessLevel = auth.accessLevel;
      const operationContext = environmentBindingContext(operationWorkspaceId, agentId, operationAccessLevel);
      const operationGeneration = environmentBoundaryRef.current.generation;
      if (!operationWorkspaceId || operationContext !== environmentBoundaryRef.current.context) return;
      const operationToken = ++nextEnvironmentOperationToken.current;
      const operation = {
        context: operationContext,
        generation: operationGeneration,
        key: operationKey,
        token: operationToken,
      };
      environmentOperationTokens.current.set(operationKey, operationToken);
      const operationServerScope = environmentBindingServerScope(operationWorkspaceId, agentId);
      const scopeOperations = pendingEnvironmentServerOperations.current.get(operationServerScope)
        ?? new Map<number, string>();
      scopeOperations.set(operationToken, operationKey);
      pendingEnvironmentServerOperations.current.set(operationServerScope, scopeOperations);
      setEnvironmentServerOperationRevision(revision => revision + 1);
      setPendingEnvironmentOperation(operation);
      setEnvironmentMountError(undefined);
      let operationFailed = false;
      try {
        await addEnvironmentVariableRef.mutateAsync({
          agentId,
          environmentVariableId,
        });
        await Promise.all([
          queryClient.invalidateQueries({
            queryKey: ['agent', agentId, 'detail', operationWorkspaceId],
            exact: true,
          }),
          queryClient.invalidateQueries({
            queryKey: ['agent', agentId, 'version', latestVersionNo, operationWorkspaceId],
            exact: true,
          }),
          queryClient.invalidateQueries({
            queryKey: environmentVariablesQueryKey(operationWorkspaceId),
            exact: true,
          }),
        ]);
        if (isEnvironmentOperationCurrent(operation)) {
          environmentOperationTokens.current.delete(`unmount:${environmentVariableId}`);
          setEnvironmentModalOpen(false);
          setSelectedEnvironmentVariableId(undefined);
          setEnvironmentMountError(undefined);
          message.success(i18n.t('environment.savedToDraft', { ns: 'agent' }));
        }
      } catch (e) {
        operationFailed = true;
        if (isEnvironmentOperationCurrent(operation)) {
          setEnvironmentMountError({ error: e });
        }
      } finally {
        if (isEnvironmentOperationCurrent(operation)) {
          setPendingEnvironmentOperation(previous => previous?.token === operationToken
            && previous.context === operationContext
            && previous.generation === operationGeneration ? undefined : previous);
          if (operationFailed) {
            environmentOperationTokens.current.delete(operationKey);
          }
        }
        const pendingScopeOperations = pendingEnvironmentServerOperations.current.get(operationServerScope);
        pendingScopeOperations?.delete(operationToken);
        if (pendingScopeOperations?.size === 0) {
          pendingEnvironmentServerOperations.current.delete(operationServerScope);
        }
        setEnvironmentServerOperationRevision(revision => revision + 1);
      }
    });
  };

  const handleRemoveEnvironmentVariable = (variable: AgentEnvironmentVariableRef) => {
    if (!environmentVersionReady || environmentOperationPending) return;
    const operationKey = `unmount:${variable.id}`;
    if (environmentOperationTokens.current.has(operationKey)) return;
    accessCommand('READ_WRITE', t('actions.unmountVariable'), async () => {
      const auth = useAuthStore.getState();
      const operationWorkspaceId = auth.currentWorkspace?.id;
      const operationAccessLevel = auth.accessLevel;
      const operationContext = environmentBindingContext(operationWorkspaceId, agentId, operationAccessLevel);
      const operationGeneration = environmentBoundaryRef.current.generation;
      if (!operationWorkspaceId || operationContext !== environmentBoundaryRef.current.context) return;
      const operationToken = ++nextEnvironmentOperationToken.current;
      const operation = {
        context: operationContext,
        generation: operationGeneration,
        key: operationKey,
        token: operationToken,
      };
      environmentOperationTokens.current.set(operationKey, operationToken);
      const operationServerScope = environmentBindingServerScope(operationWorkspaceId, agentId);
      const scopeOperations = pendingEnvironmentServerOperations.current.get(operationServerScope)
        ?? new Map<number, string>();
      scopeOperations.set(operationToken, operationKey);
      pendingEnvironmentServerOperations.current.set(operationServerScope, scopeOperations);
      setEnvironmentServerOperationRevision(revision => revision + 1);
      setPendingEnvironmentOperation(operation);
      setEnvironmentBindingError(undefined);
      let operationFailed = false;
      try {
        await removeEnvironmentVariableRef.mutateAsync({
          agentId,
          environmentVariableId: variable.id,
        });
        await Promise.all([
          queryClient.invalidateQueries({
            queryKey: ['agent', agentId, 'detail', operationWorkspaceId],
            exact: true,
          }),
          queryClient.invalidateQueries({
            queryKey: ['agent', agentId, 'version', latestVersionNo, operationWorkspaceId],
            exact: true,
          }),
          queryClient.invalidateQueries({
            queryKey: environmentVariablesQueryKey(operationWorkspaceId),
            exact: true,
          }),
        ]);
        if (isEnvironmentOperationCurrent(operation)) {
          environmentOperationTokens.current.delete(`mount:${variable.id}`);
          message.success(i18n.t('environment.removedToDraft', { ns: 'agent' }));
        }
      } catch (e) {
        operationFailed = true;
        if (isEnvironmentOperationCurrent(operation)) {
          setEnvironmentBindingError({ error: e });
        }
      } finally {
        if (isEnvironmentOperationCurrent(operation)) {
          setPendingEnvironmentOperation(previous => previous?.token === operationToken
            && previous.context === operationContext
            && previous.generation === operationGeneration ? undefined : previous);
          if (operationFailed) {
            environmentOperationTokens.current.delete(operationKey);
          }
        }
        const pendingScopeOperations = pendingEnvironmentServerOperations.current.get(operationServerScope);
        pendingScopeOperations?.delete(operationToken);
        if (pendingScopeOperations?.size === 0) {
          pendingEnvironmentServerOperations.current.delete(operationServerScope);
        }
        setEnvironmentServerOperationRevision(revision => revision + 1);
      }
    });
  };
  const permissionLabels = new Map<string, string>([
    ['READ', t('permissions.READ')], ['WRITE', t('permissions.WRITE')], ['ADMIN', t('permissions.ADMIN')],
  ]);
  const capabilityTypeLabels = new Map<string, string>([
    ['SKILL', t('capabilityTypes.SKILL')], ['MCP', t('capabilityTypes.MCP')],
    ['PLUGIN', t('capabilityTypes.PLUGIN')], ['HOOK', t('capabilityTypes.HOOK')],
  ]);
  const repoColumns: ColumnsType<RepoPermRow> = [
    { title: t('fields.repository'), dataIndex: 'repoName' },
    { title: t('fields.permission'), align: 'center', dataIndex: 'permLevel', width: 100, render: (v: string) => <StatusTag label={permissionLabels.get(v) || v} colorKey={permLevelColorKeys[v] ?? 'gray'} /> },
    ...(isPlatform ? [] : ([
      {
        title: t('fields.commitBranches'), dataIndex: 'allowedBranchPatterns',
        render: (patterns: string[]) => patterns.length === 0
          ? <span style={{ color: 'var(--aw-text-3)' }}>{t('repository.unrestricted')}</span>
          : <span className="aw-agent-branches">{patterns.map(pattern => <StatusTag key={pattern} size="sm" colorKey="gray" className="aw-agent-mono" label={pattern} />)}</span>,
      },
      {
        title: t('fields.actions'), align: 'center', width: 72,
        render: (_: unknown, r: RepoPermRow) => (
          <span className="aw-agent-ops">
            <Button type="text" size="small" className="aw-op-btn" aria-label={t('repository.editBranchesLabel', { name: r.repoName })}
              icon={<AwStrokeIcon name="edit" />} onClick={() => openEditRepoPerm(r)} />
            <Popconfirm title={t('actions.confirmRemove')} onConfirm={() => handleRemoveRepo(r.repoId)}>
              <Button type="text" size="small" danger className="aw-op-btn aw-op-btn--del" aria-label={t('repository.removeLabel', { name: r.repoName })} icon={<AwStrokeIcon name="trash" />} />
            </Popconfirm>
          </span>
        ),
      },
    ] as ColumnsType<RepoPermRow>)),
  ];

  const skillColumns: ColumnsType<SkillRow> = [
    { title: t('fields.capability'), dataIndex: 'skillName' },
    { title: t('fields.type'), align: 'center', dataIndex: 'type', width: 110, render: (value: string) => <StatusTag label={capabilityTypeLabels.get(value) || value} colorKey="gray" /> },
    { title: t('fields.version'), align: 'center', dataIndex: 'version', width: 80, render: (value?: number) => value ?? '-' },
    {
      title: t('fields.actions'), align: 'center', width: 72,
      render: (_: unknown, r: SkillRow) => {
        if (deepLinkWriteBlocked) {
          if (deepLinkRequested && deepLinkPending && r.skillId === deepLinkSkillId) {
            return <span className="aw-agent-skill-wait">{t('skillDeepLink.statusWaitReview')}</span>;
          }
          return null;
        }
        return (
          <Popconfirm title={t('actions.confirmRemove')} onConfirm={() => handleRemoveSkill(r.skillId)}>
            <Button type="text" size="small" danger className="aw-op-btn aw-op-btn--del" aria-label={t('capability.removeLabel', { name: r.skillName })} icon={<AwStrokeIcon name="trash" />} />
          </Popconfirm>
        );
      },
    },
  ];

  const environmentVariableColumns: ColumnsType<EnvironmentBindingRow> = [
    { title: t('fields.variableName'), dataIndex: 'name', align: 'center', width: '32%', render: (name: string) => <span className="aw-agent-mono">{name}</span> },
    {
      title: t('fields.description'),
      dataIndex: 'description', align: 'left',
      render: (description: string | null, variable: EnvironmentBindingRow) => {
        const text = description ? systemLabel(variable.descriptionLabelKey, description) : '';
        return text || <span style={{ color: 'var(--aw-text-3)' }}>{t('environment.noDescription')}</span>;
      },
    },
    {
      title: t('fields.bindingStatus'),
      align: 'center',
      width: 96,
      render: (_: unknown, variable: EnvironmentBindingRow) => (
        variable.bindingState === 'published'
          ? <StatusTag size="sm" colorKey="green" label={t('environment.statusPublished')} />
          : <StatusTag size="sm" colorKey="amber" label={t('environment.statusPending')} />
      ),
    },
    ...(canManageEnvironmentVariables ? ([{
      title: t('fields.actions'),
      align: 'center',
      width: 72,
      render: (_: unknown, variable: EnvironmentBindingRow) => (
        <Popconfirm
          title={t('environment.confirmUnbind', { name: variable.name })}
          okText={t('actions.confirmUnbind')}
          cancelText={t('actions.cancel')}
          onConfirm={() => handleRemoveEnvironmentVariable(variable)}
        >
          <Button
            type="text"
            size="small"
            danger
            className="aw-op-btn aw-op-btn--del"
            aria-label={t('environment.unbindLabel', { name: variable.name })}
            icon={<AwStrokeIcon name="trash" />}
            disabled={environmentOperationPending}
          />
        </Popconfirm>
      ),
    }] as ColumnsType<EnvironmentBindingRow>) : []),
  ];
  const deepLinkSkillRows: SkillRow[] = deepLinkRequested
    ? uniqueBy((versionDetail?.skills ?? []).map((skillRef) => {
        const skill = skillsList.find((item) => item.id === skillRef.skillId);
        return {
          skillId: skillRef.skillId,
          skillName: skillRef.skillName || skill?.name || `#${skillRef.skillId}`,
          type: skill?.type || 'SKILL',
          version: skill?.version,
        };
      }), (item) => item.skillId)
    : skills;
  const displayedSkills = deepLinkSkillRows;

  const retryDeepLinkState = () => {
    if (deepLinkSkillId != null) {
      void queryClient.invalidateQueries({
        queryKey: ['skill', workspaceId, 'references', deepLinkSkillId],
      });
    }
    void refetchVersionDetail();
  };

  const renderDeepLinkTargetCallout = () => {
    const description = deepLinkPending
      ? t('skillDeepLink.calloutWaitReview')
      : versionDetail?.id !== agent.onlineVersionId && deepLinkOnlineOccupied
        ? t('skillDeepLink.calloutDraftWithOnline')
        : t('skillDeepLink.calloutConfirmRemoval');
    return (
      <Alert
        className="target-callout"
        type={deepLinkPending ? 'warning' : 'info'}
        showIcon
        message={(
          <b>
            {t('skillDeepLink.targetTitle', {
              name: agent.name,
              status: deepLinkStatusLabel,
              version: versionDetail?.versionNo ?? deepLinkVersionNo,
              skill: deepLinkSkillName,
            })}
          </b>
        )}
        description={description}
      />
    );
  };

  const renderDeepLinkAbsentNotice = () => {
    if (deepLinkRefsQuery.isFetching) {
      return (
        <div className="aw-agent-rel-loading">
          <Spin size="small" />
          <span>{t('skillDeepLink.loadingVersion')}</span>
        </div>
      );
    }
    if (deepLinkRefsQuery.isError) {
      return (
        <Alert
          className="aw-agent-rel-alert"
          type="error"
          showIcon
          message={t('skillDeepLink.confirmRemovedFailed')}
          action={(
            <Button size="small" onClick={() => { void deepLinkRefsQuery.refetch(); }}>
              {t('skillDeepLink.retry')}
            </Button>
          )}
        />
      );
    }
    const entry = deepLinkAgentEntry;
    const refs = Array.isArray(entry?.references) ? entry!.references : [];
    if (!entry || refs.length === 0) {
      return <Alert className="aw-agent-rel-alert" type="success" showIcon message={t('skillDeepLink.alreadyRemoved')} />;
    }
    const hasOnline = refs.some((ref) => ref.source === 'ONLINE');
    const hasEditing = refs.some((ref) => ref.source === 'DRAFT' || ref.source === 'PENDING_REVIEW');
    if (!hasOnline && hasEditing) {
      return (
        <Alert
          className="aw-agent-rel-alert"
          type="warning"
          showIcon
          message={t('skillDeepLink.stateChanged')}
          action={(
            <Button size="small" onClick={retryDeepLinkState}>
              {t('skillDeepLink.retry')}
            </Button>
          )}
        />
      );
    }
    if (hasOnline) {
      if (entry.editingStatus === 'PENDING_REVIEW') {
        return <Alert className="aw-agent-rel-alert" type="warning" showIcon message={t('skillDeepLink.removalInReview')} />;
      }
      if (entry.editingStatus === 'DRAFT') {
        return <Alert className="aw-agent-rel-alert" type="info" showIcon message={t('skillDeepLink.removedInDraftSubmit')} />;
      }
      return <Alert className="aw-agent-rel-alert" type="warning" showIcon message={t('skillDeepLink.onlineStillReferenced')} />;
    }
    return <Alert className="aw-agent-rel-alert" type="success" showIcon message={t('skillDeepLink.alreadyRemoved')} />;
  };

  const evolutionDescriptions: Record<string, string> = {
    MANUAL: t('evolutionDescription.MANUAL'),
    ASSISTED: t('evolutionDescription.ASSISTED'),
    AUTO_PROPOSAL: t('evolutionDescription.AUTO_PROPOSAL'),
  };
  return (
    <div className="aw-agent-edit">
      {saveFeedback !== null && (
        <Alert
          showIcon
          type="success"
          message={t(saveFeedback ? 'edit.saved' : 'edit.draftSaved')}
          description={t(saveFeedback ? 'edit.savedHint' : 'edit.draftSavedHint')}
          style={{ marginBottom: 16 }}
        />
      )}

      <div className="aw-form-head">
        <PageBackButton to={`/agents/${agentId}`} label={t('actions.backDetail')} />
        {!isMobile && <span className="aw-form-title">{t('edit.title', { name: agent.name })}</span>}
      </div>
      {isMobile && (
        <div className="aw-agent-edit-meta">
          {t('edit.identity', { type: t(isPlatform ? 'display.platform' : 'display.standard'), id: agentId })}
          {changes > 0 && <span>{t('edit.changes', { count: changes })}</span>}
        </div>
      )}
      {!isMobile && <AgentRuntimePanel agentId={agentId} />}
        <Form form={form} className="aw-create-form" layout="vertical" disabled={isMobile && saving}>
          <div className="aw-agent-sec">
            <div className="aw-agent-sec-title">{t('form.sections.basic')}</div>
            <Form.Item
              label={t('fields.agentName')}
              name="name"
              rules={[{ required: true, message: t('validation.agentName') }]}
              extra={isPlatform
                ? t('edit.platformName')
                : t('edit.nameHint')}
            >
              {isMobile
                ? <Input.TextArea autoSize={{ minRows: 1, maxRows: 4 }} placeholder={t('placeholders.agentName')} maxLength={64} disabled={isPlatform || saving} />
                : <Input placeholder={t('placeholders.agentName')} maxLength={64} disabled={isPlatform} />}
            </Form.Item>
            <Form.Item
              label={t('fields.avatar')}
              name="avatarUrl"
              extra={isPlatform
                ? t('edit.platformAvatar')
                : t('edit.avatarHint')}
            >
              <Input placeholder="https://..." allowClear disabled={isPlatform || (isMobile && saving)} />
            </Form.Item>
            <div className="aw-agent-grid">
              <Form.Item label={t('fields.roleName')} name="roleName" rules={[{ required: true, message: t('validation.roleName') }]}>
                <AutoComplete
                  options={withCustomRoleOption(
                    getAgentRoleNameOptions(),
                    roleNameQuery,
                    value => t('roleCustomOption.name', { value }),
                  )}
                  allowClear
                  placeholder={t('placeholders.roleName')}
                  onSearch={setRoleNameQuery}
                  onSelect={handleRoleNameSelect}
                  onDropdownVisibleChange={open => { if (!open) setRoleNameQuery(''); }}
                />
              </Form.Item>
              <Form.Item label={t('fields.roleCode')} name="roleCode" rules={[{ required: true, message: t('validation.roleCode') }]} extra={t('form.roleCodeHelp')}>
                <AutoComplete
                  className="aw-agent-code"
                  options={withCustomRoleOption(
                    getAgentRoleCodeOptions(),
                    roleCodeQuery,
                    value => t('roleCustomOption.code', { value }),
                    value => value.toUpperCase(),
                  )}
                  allowClear
                  placeholder={t('placeholders.roleCode')}
                  onSearch={setRoleCodeQuery}
                  onSelect={handleRoleCodeSelect}
                  onBlur={handleRoleCodeBlur}
                  onKeyDown={handleRoleCodeKeyDown}
                  onDropdownVisibleChange={open => { if (!open) setRoleCodeQuery(''); }}
                />
              </Form.Item>
            </div>
          </div>
          {!isPlatform && (
            <div className="aw-agent-sec">
              <div className="aw-agent-sec-title">{t('form.sections.workflow')}<span className="aw-agent-opt">{t('placeholders.optional')}</span></div>
              <Form.Item label={t('fields.sdlc')} name="sdlcId">
                <Select allowClear showSearch optionFilterProp="label"
                  placeholder={t('placeholders.sdlc')}
                  loading={sdlcOptions.isLoading}
                  options={sdlcOptions.options}
                  aria-label={t('fields.sdlc')}
                />
              </Form.Item>
              {sdlcOptions.isError && (
                <Alert
                  className="aw-agent-warn"
                  type="warning"
                  showIcon
                  message={t('edit.sdlcLoadFailed')}
                  action={
                    <Button size="small" onClick={() => { void sdlcOptions.refetch(); }}>
                      {t('actions.retry')}
                    </Button>
                  }
                />
              )}
            </div>
          )}
          <div className="aw-agent-sec">
            <div className="aw-agent-sec-title">{t('form.sections.role')}</div>
            <Form.Item
              label={t('fields.evolution')}
              name="evolutionMode"
              tooltip={t('evolution.tooltip')}
            >
              <Radio.Group className="aw-agent-evo" aria-label={t('fields.evolution')}>
                {getEvolutionModeOptions().map(option => (
                  <Radio key={option.value} value={option.value} className="aw-agent-evo-opt">
                    <span className="aw-agent-evo-name">{option.label}</span>
                    <span className="aw-agent-evo-desc">{evolutionDescriptions[String(option.value)]}</span>
                  </Radio>
                ))}
              </Radio.Group>
            </Form.Item>
            <Form.Item label="SOUL.md" name={isPlatform ? undefined : "businessBackground"}>
              <TextArea
                readOnly={isPlatform}
                value={isPlatform ? agent?.officialConfiguration?.businessBackground ?? versionDetail?.businessBackground : undefined}
                ref={businessBackgroundRef}
                rows={10}
                placeholder={t('placeholders.background')}
              />
            </Form.Item>
            <Form.Item label="AGENT.md" name={isPlatform ? undefined : "responsibilities"}>
              <TextArea readOnly={isPlatform} value={isPlatform ? agent?.officialConfiguration?.responsibilities ?? versionDetail?.responsibilities : undefined} rows={10} placeholder={t('placeholders.responsibilities')} />
            </Form.Item>
          </div>
        </Form>

        <div className="aw-create-form aw-agent-rel">
          <div className="aw-agent-sec" data-sec="repo">
            <div className="aw-agent-sec-title">
              {t('repository.title')}
              {!isPlatform && (
                <span className="aw-agent-sec-acts">
                  <Button size="small" icon={<AwStrokeIcon name="plus" />}
                    onClick={() => accessCommand('READ_WRITE', t('actions.addRepo'), () => setRepoModalOpen(true))}>
                    {t('repository.add')}
                  </Button>
                </span>
              )}
            </div>
            {isPlatform && (
              <div className="aw-agent-sec-desc"><b>{t('repository.platformTitle')}</b>{t('repository.platformHint')}</div>
            )}
            <div className="aw-agent-rel-table">
              <Table rowKey="repoId" columns={repoColumns} dataSource={repoPerms} pagination={false} size="small" />
            </div>
          </div>

          <div
            className="aw-agent-sec"
            data-sec="capability"
            ref={capabilitySectionRef}
            tabIndex={-1}
          >
            <div className="aw-agent-sec-title">
              {t('capability.title')}
              <span className="aw-agent-sec-acts">
                <Button size="small" icon={<AwStrokeIcon name="plus" />}
                  disabled={deepLinkWriteBlocked}
                  onClick={() => accessCommand('READ_WRITE', t('actions.addCapability'), () => setSkillModalOpen(true))}>
                  {t('capability.add')}
                </Button>
              </span>
            </div>
            <div className="aw-agent-sec-desc"><b>{t('capability.builtIn')}</b>{t('capability.builtInHint')}</div>
            {deepLinkRequested && deepLinkIssueKey && (
              <Alert
                className="aw-agent-rel-alert"
                type="warning"
                showIcon
                message={deepLinkIssueMessage}
                action={deepLinkRetry ? (
                  <Button size="small" onClick={deepLinkRetry}>
                    {t('skillDeepLink.retry')}
                  </Button>
                ) : undefined}
              />
            )}
            {deepLinkRequested && deepLinkShowLoading && (
              <div className="aw-agent-rel-loading">
                <Spin size="small" />
                <span>{t('skillDeepLink.loadingVersion')}</span>
              </div>
            )}
            {deepLinkRequested && deepLinkVersionUsable && (
              <>
                {deepLinkPermissionIssue && (
                  <Alert
                    className="aw-agent-rel-alert"
                    type="error"
                    showIcon
                    message={t(deepLinkPermissionIssue === 'agentDomainReadOnly'
                      ? 'skillDeepLink.agentDomainReadOnly'
                      : 'skillDeepLink.forbiddenReadOnly')}
                  />
                )}
                {deepLinkTargetPresent
                  ? renderDeepLinkTargetCallout()
                  : renderDeepLinkAbsentNotice()}
              </>
            )}
            {(!deepLinkRequested || deepLinkVersionUsable) && (
              <div className="aw-agent-rel-table">
                <Table
                  rowKey="skillId"
                  columns={skillColumns}
                  dataSource={displayedSkills}
                  pagination={false}
                  size="small"
                  rowClassName={(record) => (
                    deepLinkRequested && deepLinkTargetPresent && record.skillId === deepLinkSkillId
                      ? 'focused-skill'
                      : ''
                  )}
                />
              </div>
            )}
          </div>

          {/* Environment variables are metadata-only here; saved values are never returned to the browser. */}
          <div className="aw-agent-sec" data-sec="env" ref={environmentSectionRef} tabIndex={-1}>
            <div className="aw-agent-sec-title">
              {t('environment.title')}
              {canManageEnvironmentVariables && (
                <span className="aw-agent-sec-acts">
                  <Button
                    size="small"
                    icon={<AwStrokeIcon name="plus" />}
                    onClick={() => {
                      environmentOperationTokens.current.clear();
                      setEnvironmentBindingError(undefined);
                      setEnvironmentMountError(undefined);
                      setEnvironmentModalOpen(true);
                    }}
                    disabled={environmentOperationPending || !environmentVersionReady}
                  >
                    {t('environment.mount')}
                  </Button>
                </span>
              )}
            </div>
            <div className="aw-agent-sec-desc"><b>{t('environment.draftHint')}</b>{t('environment.valueHint')}</div>
            {environmentBindingError && (
              <Alert
                className="aw-agent-rel-alert"
                type="error"
                showIcon
                message={errorMessage(environmentBindingError.error, t('errors.unmount'))}
                closable
                onClose={() => setEnvironmentBindingError(undefined)}
              />
            )}
            {environmentBindingDiff.hasChanges && (
              <Alert
                className="aw-agent-rel-alert"
                type="warning"
                showIcon
                message={t('environment.pendingPublishTitle')}
                description={t(isPendingReview
                  ? 'environment.pendingReviewDetail'
                  : 'environment.pendingPublishDetail', {
                  version: agent?.draftVersionNo ?? latestVersionNo,
                  added: environmentBindingDiff.added.length,
                  removed: environmentBindingDiff.removed.length,
                })}
                action={isPendingReview ? undefined : (
                  <Button size="small" onClick={handleSubmit}>
                    {t('environment.submitForPublish')}
                  </Button>
                )}
              />
            )}
            {isVersionDetailLoading ? (
              <div className="aw-agent-rel-loading">
                <Spin size="small" />
                <span>{t('environment.loading')}</span>
              </div>
            ) : isVersionDetailError ? (
              <Alert
                className="aw-agent-rel-alert"
                type="error"
                showIcon
                message={t('errors.bindingsLoad')}
                description={errorMessage(versionDetailError, t('errors.versionLoad'))}
                action={(
                  <Button size="small" loading={isVersionDetailFetching} onClick={() => refetchVersionDetail()}>
                    {t('actions.retry')}
                  </Button>
                )}
              />
            ) : (
              <div className="aw-agent-rel-table">
                <Table
                  rowKey="id"
                  columns={environmentVariableColumns}
                  dataSource={environmentBindingRows}
                  pagination={false}
                  size="small"
                  locale={{ emptyText: t('environment.empty') }}
                />
              </div>
            )}
          </div>
        </div>

        {isMobile && <AgentRuntimePanel agentId={agentId} />}
        <div className="aw-form-foot aw-agent-foot">
          <DetailTopAction>
            <Button type={isMobile ? 'primary' : 'default'} icon={isMobile ? undefined : <AwStrokeIcon name="check" />} onClick={handleSave}
              loading={editConfig.isPending || updateAgent.isPending}
              disabled={environmentServerOperationPending || submitForReview.isPending || deepLinkWriteBlocked}>
              {t('actions.saveDraft')}
            </Button>
          </DetailTopAction>
          {isMobile && <div className="aw-agent-edit-note">{t('edit.reviewHint')}</div>}
          <Button type="primary" icon={<AwStrokeIcon name="send" />} onClick={handleSubmit}
            loading={submitForReview.isPending}
            disabled={environmentServerOperationPending || editConfig.isPending || updateAgent.isPending || deepLinkWriteBlocked}>
            {t('actions.submitButton')}
          </Button>
        </div>

      {/* Add Repo Modal */}
      <Modal title={t('repository.addPermission')} open={repoModalOpen} onOk={handleAddRepo} onCancel={() => setRepoModalOpen(false)}
        okButtonProps={{ disabled: selectedRepoIds.length === 0 }}>
        <div className="aw-agent-modal-field">
          <div className="aw-agent-modal-label">{t('fields.repository')}</div>
          <Select mode="multiple" placeholder={t('placeholders.repositories')} style={{ width: '100%' }} value={selectedRepoIds}
            onChange={setSelectedRepoIds} showSearch optionFilterProp="label"
            options={reposList.filter(r => !repoPerms.some(p => p.repoId === r.id))
              .map(r => ({ value: r.id, label: r.name })) || []}
          />
        </div>
        <div className="aw-agent-modal-field">
          <div className="aw-agent-modal-label">{t('fields.permission')}</div>
          <Select value={selectedPermLevel} onChange={setSelectedPermLevel} style={{ width: '100%' }}
            options={[
              { value: 'READ', label: t('permissions.READ') },
              { value: 'WRITE', label: t('permissions.WRITE') },
              { value: 'ADMIN', label: t('permissions.ADMIN') },
            ]}
          />
        </div>
        <div className="aw-agent-modal-field">
          <div className="aw-agent-modal-label">{t('fields.allowedBranches')}</div>
          <Select mode="tags" aria-label={t('fields.allowedBranches')} value={selectedBranchPatterns}
            onChange={setSelectedBranchPatterns} tokenSeparators={[',']} style={{ width: '100%' }}
            placeholder={t('placeholders.branches')} maxCount={32}
          />
        </div>
      </Modal>

      <Modal title={t('repository.editPermission')} open={editingRepoPerm !== null} onOk={handleEditRepoPerm}
        onCancel={() => setEditingRepoPerm(null)}>
        <div className="aw-agent-modal-field">
          <div className="aw-agent-modal-label">{t('fields.repository')}</div>
          <Input value={editingRepoPerm?.repoName} disabled />
        </div>
        <div className="aw-agent-modal-field">
          <div className="aw-agent-modal-label">{t('fields.permission')}</div>
          <Select value={editingPermLevel} onChange={setEditingPermLevel} style={{ width: '100%' }}
            options={[
              { value: 'READ', label: t('permissions.READ') },
              { value: 'WRITE', label: t('permissions.WRITE') },
              { value: 'ADMIN', label: t('permissions.ADMIN') },
            ]}
          />
        </div>
        <div className="aw-agent-modal-field">
          <div className="aw-agent-modal-label">{t('fields.allowedBranches')}</div>
          <Select mode="tags" aria-label={t('fields.allowedBranches')} value={editingBranchPatterns}
            onChange={setEditingBranchPatterns} tokenSeparators={[',']} style={{ width: '100%' }}
            placeholder={t('placeholders.editBranches')} maxCount={32}
          />
        </div>
      </Modal>

      {/* Add Capability Modal */}
      <Modal title={t('capability.add')} open={skillModalOpen} onOk={handleAddSkill} onCancel={() => setSkillModalOpen(false)}
        okButtonProps={{ disabled: selectedSkillIds.length === 0 }}>
        <Select mode="multiple" placeholder={t('placeholders.capabilities')} style={{ width: '100%' }} value={selectedSkillIds}
          onChange={setSelectedSkillIds} showSearch optionFilterProp="label"
          options={skillsList.filter(s => !skills.some(sk => sk.skillId === s.id))
            .map(s => ({ value: s.id, label: t('namedLabel', { name: s.name, label: capabilityTypeLabels.get(s.type) || s.type }) })) || []}
        />
      </Modal>

      <Modal
        title={t('environment.mount')}
        open={environmentModalOpen && canManageEnvironmentVariables}
        okText={t('actions.mount')}
        cancelText={t('actions.cancel')}
        onOk={handleAddEnvironmentVariable}
        onCancel={() => {
          setEnvironmentModalOpen(false);
          setSelectedEnvironmentVariableId(undefined);
          setEnvironmentMountError(undefined);
        }}
        confirmLoading={environmentOperationPending && pendingEnvironmentOperation?.key.startsWith('mount:')}
        okButtonProps={{
          disabled: selectedEnvironmentVariableId === undefined
            || environmentOperationPending
            || !environmentVersionReady,
        }}
      >
        {environmentMountError && (
          <Alert
            type="error"
            showIcon
            message={errorMessage(environmentMountError.error, t('errors.mount'))}
            style={{ marginBottom: 12 }}
          />
        )}
        {!environmentVersionReady ? (
          <Alert type="warning" showIcon message={t('environment.waitVersion')} />
        ) : environmentVariableLibrary.isError ? (
          <Alert type="error" showIcon message={t('errors.libraryLoad')} />
        ) : availableEnvironmentVariables.length === 0 && !environmentVariableLibrary.isLoading ? (
          <Empty
            image={Empty.PRESENTED_IMAGE_SIMPLE}
            description={(environmentVariableLibrary.data?.length ?? 0) === 0
              ? t('environment.libraryEmpty')
              : t('environment.allMounted')}
          />
        ) : (
          <Select
            aria-label={t('fields.selectVariable')}
            showSearch
            allowClear
            loading={environmentVariableLibrary.isLoading}
            placeholder={t('placeholders.variables')}
            optionFilterProp="label"
            style={{ width: '100%' }}
            value={selectedEnvironmentVariableId}
            onChange={setSelectedEnvironmentVariableId}
            options={availableEnvironmentVariables.map(variable => ({
              value: variable.id,
              label: variable.description
                ? t('environment.variableOption', { name: variable.name, description: systemLabel(variable.descriptionLabelKey, variable.description) })
                : variable.name,
            }))}
          />
        )}
      </Modal>

      <Modal
        title={t('submit.title')}
        open={submitNoteOpen}
        destroyOnClose
        okText={t('submit.confirm')}
        cancelText={t('actions.cancel')}
        confirmLoading={submitForReview.isPending}
        onOk={handleConfirmSubmit}
        onCancel={() => setSubmitNoteOpen(false)}
      >
        <Space direction="vertical" style={{ width: '100%' }}>
          <span>{t('submit.noteLabel')}</span>
          <Input.TextArea
            rows={3}
            maxLength={500}
            showCount
            aria-label={t('submit.noteLabel')}
            placeholder={t('submit.notePlaceholder')}
            value={submitNote}
            onChange={(event) => setSubmitNote(event.target.value)}
          />
          <Typography.Text type="secondary">{t('submit.noteHint')}</Typography.Text>
        </Space>
      </Modal>
    </div>
  );
}
