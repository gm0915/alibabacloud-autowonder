export type AutopilotMode = 'DRY_RUN' | 'LIVE';
export type ScopeMode = 'ALL' | 'STRICT' | 'PRIORITY_FIRST';

export type AutopilotClassification =
  | 'AUTO_READY'
  | 'NEW_UNSTARTED'
  | 'HUMAN_DECISION'
  | 'HUMAN_ACTION'
  | 'IDLE_NEEDS_GEN'
  | 'GENERATING'
  | 'UNAVAILABLE'
  | 'RUNNING'
  | 'MUTED'
  | 'CIRCUIT_BROKEN';

export interface ScopeConfig {
  mode: ScopeMode;
  workitemIds: number[];
  tags: string[];
  workTypes: string[];
  maxPriority: number | null;
  titleKeywords: string[];
}

export interface AutopilotConfig {
  tenantId: number;
  enabled: boolean;
  mode: AutopilotMode;
  pollIntervalSeconds: number;
  maxDispatchesPerTick: number;
  cooldownSeconds: number;
  circuitBreakerLimit: number;
  autoPrepareIdleCards: boolean;
  maxPreparesPerTick: number;
  monitoredExecutorIds: number[];
  autoStartNewExecutorIds: number[];
  scope: ScopeConfig;
  operatorUserId: number | null;
  updatedBy: number | null;
  lastTickAt: string | null;
  lastTickSummary: Record<string, unknown> | null;
}

export interface AutopilotGuard {
  tenantId: number;
  workitemId: number;
  muted: boolean;
  muteReason: string | null;
  mutedBy: number | null;
  lastAutoDispatchAt: string | null;
  lastAutoVersion: number | null;
  lastDecisionId: number | null;
  consecutiveAutoCount: number;
  circuitBroken: boolean;
  failedRetryCount: number;
}

export interface AutopilotAuditEvent {
  id: number;
  tenantId: number;
  workitemId: number | null;
  workitemTitle: string | null;
  executorId: number | null;
  executorName: string | null;
  agentId: number | null;
  agentName: string | null;
  actorUserId: number | null;
  eventType: string;
  summary: string;
  details: Record<string, unknown> | null;
  createdAt: string;
}

export interface ExecutorSlotVO {
  id: number;
  name: string;
  agentId: number | null;
  agentName: string | null;
  agentKind: string | null;
  status: string;
  clientKind: string | null;
  model: string | null;
  modelName: string | null;
  hostname: string | null;
  squadIds: number[];
  squadNames: string[];
  maxConcurrentDispatches: number;
  activeDispatches: number;
  idleSlots: number;
  runningWorkitemIds: number[];
  monitored: boolean;
  autoStartNew: boolean;
  platformDecisionOnly: boolean;
}

export interface AgentOptionVO {
  id: number;
  name: string;
  kind: string | null;
  online: boolean;
}

export interface QuickDecisionOptionVO {
  label: string;
  instruction: string;
  tradeoff: string | null;
  answer: Record<string, unknown> | null;
  targetAgentId: number | null;
  targetAgentName: string | null;
  actor: 'AGENT' | 'HUMAN' | null;
}

export interface QuickDecisionCardVO {
  id: number;
  revision: number;
  state: string;
  kind: string;
  question: string | null;
  options: QuickDecisionOptionVO[];
  canAct: boolean;
  receiver: { id: number; name: string } | null;
  schema: Record<string, unknown> | null;
  approvalContext: Record<string, unknown> | null;
  nextOwner: 'AUTO_AGENT' | 'HUMAN_DECISION' | 'HUMAN_ACTION' | null;
  autoExecutable: boolean;
  recommendedOptionIndex: number | null;
  autoBlockReason: string | null;
}

export interface WorkitemEntryVO {
  id: number;
  title: string;
  workType: string;
  priority: number | null;
  statusName: string | null;
  statusCategory: string | null;
  assigneeType: string | null;
  assigneeRef: number | null;
  assigneeName: string | null;
  executionStatus: string | null;
  pendingDecision: boolean | null;
  progressAvailable: boolean | null;
  version: number | null;
  tags: string[];
  gmtModified: string | null;
  classification: AutopilotClassification;
  mutedFrom: AutopilotClassification | null;
  inScope: boolean;
  pinned: boolean;
  canAutoDispatch: boolean;
  blockReason: string | null;
  blockReasonCode: string | null;
  targetAgentId: number | null;
  targetAgentName: string | null;
  recommendedOptionIndex: number | null;
  recommendedOptionLabel: string | null;
  card: QuickDecisionCardVO | null;
  guard: AutopilotGuard;
}

export interface ScopeStatsVO {
  mode: ScopeMode;
  active: boolean;
  totalScanned: number;
  inScopeCount: number;
  outOfScopeCount: number;
  pinnedCount: number;
}

export interface StatsVO {
  totalExecutors: number;
  onlineExecutors: number;
  monitoredExecutors: number;
  totalSlots: number;
  usedSlots: number;
  idleSlots: number;
  totalWorkitems: number;
  autoReady: number;
  newUnstarted: number;
  humanDecision: number;
  humanAction: number;
  idleNeedsGen: number;
  generating: number;
  unavailable: number;
  running: number;
  muted: number;
  circuitBroken: number;
  /** RUNNING workitems inside the autopilot scope. */
  runningInScope: number;
  /** Distinct workitems executing anywhere in the workspace. */
  workspaceRunning: number;
  /** Executing workitems outside the autopilot scope or queue. */
  runningOutOfScope: number;
  /** Executing workitems marked for long-term follow-up. */
  runningMuted: number;
}

export interface AutopilotSnapshotVO {
  workspaceId: number;
  syncedAt: string;
  config: AutopilotConfig;
  stats: StatsVO;
  scopeStats: ScopeStatsVO;
  executors: ExecutorSlotVO[];
  agents: AgentOptionVO[];
  workitems: WorkitemEntryVO[];
  auditLogs: AutopilotAuditEvent[];
}

export interface UpdateAutopilotConfigRequest {
  enabled?: boolean;
  mode?: AutopilotMode;
  pollIntervalSeconds?: number;
  maxDispatchesPerTick?: number;
  cooldownSeconds?: number;
  circuitBreakerLimit?: number;
  autoPrepareIdleCards?: boolean;
  maxPreparesPerTick?: number;
  monitoredExecutorIds?: number[];
  autoStartNewExecutorIds?: number[];
  scope?: ScopeConfig;
}

export interface TickSummaryVO {
  trigger: string;
  mode: AutopilotMode;
  executeDispatch: boolean;
  idleSlots: number;
  dispatched: number;
  startedNew: number;
  dryRunMatches: number;
  preparedCards: number;
  skipped: number;
  note: string;
}
