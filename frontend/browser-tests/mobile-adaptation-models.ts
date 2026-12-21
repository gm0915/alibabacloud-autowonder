import { CONFIGURABLE_DOMAINS } from '../src/features/settings/ReadOnlyFeatures';
// Explicit synthetic DTO contracts. Unknown endpoints are rejected by the fixture boundary.
const stamp = '2026-12-01T08:30:00Z';
export const long = '移动适配验收：跨团队交付与复杂长标题 / Mobile delivery collaboration '.repeat(3);
export const fixtureIdentity = { user: { id: 910001, username: 'mobile-fixture', nickname: 'Mobile fixture administrator', email: 'mobile@example.invalid', isAdmin: true }, currentWorkspace: { id: 910100, name: 'Isolated mobile workspace', description: long }, accessLevel: 'ADMIN' as const, readOnlyDomains: [] };
const ok = (data: unknown) => Response.json({ success: true, code: '0', message: '', data, traceId: 'isolated-mobile' });
const page = (list: unknown[]) => ({ list, total: list.length, pageNum: 1, pageSize: 20 });
const user = fixtureIdentity.user;
const agent = { id: 1, name: long, description: long, kind: 'STANDARD', status: 'ONLINE', version: 1, currentVersionNo: 1, configMd: '# Synthetic agent\n'+long, tags: ['mobile', '验收'], gmtCreate: stamp, gmtModified: stamp, executorOnline: true, repoPerms: [], skills: [], memories: [], environmentVariables: [], squadIds: [1], squadNames: ['Mobile squad'] };
const repo = { id: 1, name: 'Mobile repository '+long, url: 'https://example.invalid/isolated/mobile-repository', defaultBranch: 'main', description: long, scanStatus: 'COMPLETED', version: 1, gmtCreate: stamp, hasAccessToken: false };
const steps = [{ id: 1, sdlcId: 1, stepOrder: 1, name: '需求分析 / Analyze', kind: 'AGENT', instructionMd: long, checklistJson: '[]', gatePolicyJson: null, required: true, timeoutSeconds: 600, retryBudget: 1 }, { id: 2, sdlcId: 1, stepOrder: 2, name: '验证 / Verify', kind: 'HUMAN', instructionMd: long, checklistJson: '[]', gatePolicyJson: null, required: true, timeoutSeconds: 600, retryBudget: 1 }];
const sdlc = { id: 1, name: 'Mobile workflow '+long, description: long, workType: 'REQUIREMENT', status: 'ENABLED', isDefault: 1, entryStepId: 1, version: 1, contentVersionNo: 1, gmtCreate: stamp, steps, stepCount: 2, squadIds: [1], squadNames: ['Mobile squad'] };
const squad = { id: 1, name: 'Mobile squad '+long, description: long, status: 'ENABLED', version: 1, memberCount: 1, members: [{ id: 1, agentId: 1, agentName: agent.name, role: 'LEADER', agentStatus: 'ONLINE' }], sdlcId: 1, sdlcName: sdlc.name, gmtCreate: stamp };
const workitem = { id: 1, workType: 'REQUIREMENT', title: long, contentMd: '# 移动端长内容验收\n\n'+long+'\n\n- 保留全部操作\n- 表单错误可见\n\n```typescript\nconst localScroll = "isolated-code-region";\n```', templateId: 1, statusNodeId: 1, statusName: '待处理', statusCategory: 'NEW', sdlcId: 1, sdlcName: sdlc.name, assigneeType: 'HUMAN', assigneeRef: user.id, assigneeName: user.nickname, creatorId: user.id, creatorName: user.nickname, priority: 1, version: 1, gmtCreate: stamp, gmtModified: stamp, tags: ['mobile','long-content'], watched: true, deletable: true, participants: [], artifacts: [], comments: [], timeline: [], dispatches: [] };
const nodes = [{ id: 1, templateId: 1, name: '待处理', category: 'NEW', sortOrder: 1, isInitial: true, isTerminal: false, version: 1 },{ id: 2, templateId: 1, name: '已完成', category: 'DONE', sortOrder: 2, isInitial: false, isTerminal: true, version: 1 }];
const template = { id: 1, name: 'Mobile status', workType: 'REQUIREMENT', isDefault: 1, version: 1, nodes, transitions: [{ id: 1, fromNodeId: 1, toNodeId: 2, name: '完成' }] };
const conversation = { id: 1, agentId: 1, agentName: 'Chief of Staff', title: long, status: 'ACTIVE', executorOnline: true, streamingSupported: true, cancelSupported: true, processingStatus: 'IDLE', processingTurnId: null, archivedAt: null, lastTurnAt: stamp, gmtCreate: stamp, turns: [{ id: 1, direction: 'IN', content: long, status: 'SUCCESS', error: null, gmtCreate: stamp }, { id: 2, direction: 'OUT', content: '## 验收计划\n'+long, status: 'SUCCESS', error: null, gmtCreate: stamp }], pendingElicitations: [] };
const scheduled = { id: 1, name: long, description: long, workType: 'REQUIREMENT', titleTemplate: long, contentTemplate: long, contentMd: long, status: 'ENABLED', cronExpression: '0 0 9 * * ?', timezone: 'Asia/Shanghai', scheduleType: 'CRON', scheduleJson: '{"cronExpression":"0 0 9 * * ?","timezone":"Asia/Shanghai"}', runPolicyJson: '{}', squadId: 1, squadName: squad.name, sdlcId: 1, sdlcName: sdlc.name, creatorId: user.id, creatorName: user.nickname, version: 1, nextFireAt: '2027-01-01T01:00:00Z', gmtCreate: stamp, gmtModified: stamp };
const run = { id: 1, scheduledTaskId: 1, scheduledTaskName: scheduled.name, workspaceId: 910100, triggerType: 'MANUAL', triggerKey: 'mobile-fixture-run', status: 'SUCCESS', scheduledAt: stamp, startedAt: stamp, finishedAt: stamp, gmtCreate: stamp, gmtModified: stamp, version: 1, attempt: 1, contextJson: '{}', resultSummary: long };
const runtime = { id: '1', runtimeInstanceId: '1', installationId: 'mobile-install', displayName: long, status: 'ONLINE', online: true, version: '1.0.0', runtimeVersion: '1.0.0', desiredRelease: '1.0.0', observedRelease: '1.0.0', os: 'macos', arch: 'arm64', hostName: 'isolated-host', lastHeartbeatAt: stamp, bindingsCount: 1, bindingCount: 1 };
const qualification = { newManagedInstall: { enabled: true, reason: '' }, existingManagedReconnect: { enabled: true, reason: '' }, legacyConnect: { enabled: true, reason: '' }, bootstrap: { available: true, supportedOs: ['macos','linux','windows'] } };
Object.assign(qualification, { legacyMigration: { enabled: true, reason: '' }, neutralProviderPath: { enabled: true, reason: '' }, onboarding: { available: true, producerVersion: '1.0.0', executable: 'synthetic-installer', supportedOs: ['macos','linux','windows'], requestSchema: 'v1', credentialMode: 'FILE', trustMode: 'SYSTEM' } });
Object.assign(runtime, { lifecycleState: 'ACTIVE', admissionState: 'ACCEPTED', managerOnline: true, desiredRevision: '1', observedRevision: '1', lastSeen: stamp, hostname: 'isolated-host' });
Object.assign(scheduled, { status: 'ACTIVE', instructionMd: long, initialAgentId: 1, runAt: null, sessionMode: 'ISOLATED', overlapPolicy: 'SKIP', misfirePolicy: 'FIRE_LATEST', startDeadlineSeconds: 600, affinityTimeoutSeconds: 600, modifierId: user.id });
Object.assign(run, { status: 'SUCCEEDED', currentAgentId: 1, currentStepId: 1, failureReason: null, squadId: 1, initialAgentId: 1, sessionMode: 'ISOLATED', ownerId: user.id, executorId: 1, snapshot: { task: { name: long, instructionMd: long }, agents: [{ agentId: 1, identity: { name: agent.name }, sdlc: { id: 1, steps } }], requirementDocuments: [] } });
const prdVersion = { id: 1, version: 1, designId: 1, versionNo: 1, status: 'DRAFT', sourceVersionId: null, designSha256: 'd'.repeat(64), htmlOssRef: 'synthetic-preview', htmlSha256: 'h'.repeat(64), htmlSize: 200, rendererVersion: 'prd-html-renderer-v1', summary: long, changeSummary: long, requirementCount: 1, openQuestionCount: 1, blockingQuestionCount: 0, aiSessionId: 1, confirmedBy: null, confirmedAt: null, confirmedSha256: null, gmtCreate: stamp, designJson: JSON.stringify({ title: long, requirements: [{ key: 'REQ-MOBILE-1', title: long, priority: 'P0', acceptanceCriteria: ['Content and actions remain reachable'] }], pages: [{ name: 'Mobile page', mockHtml: '<main><h1>Isolated mobile prototype</h1><button>Continue</button></main>' }], openQuestions: [{ key: 'Q1', question: long, blocking: false }] }) };
const prd = { id: 1, workitemId: 1, targetRepoId: 1, targetProfileId: null, targetProjectNotes: long, targetAppRoot: 'frontend', targetCommitSha: 'c'.repeat(40), confirmedVersionId: null, confirmedVersionNo: null, confirmedSha256: null, deliveryMode: 'LEGACY', latestVersionNo: 1, contentLanguage: 'zh-CN', version: 1, gmtModified: stamp, versions: [prdVersion] };
const notification = { id: 1, title: long, content: long, contentMd: long, type: 'WORKITEM', read: false, isRead: false, status: 'UNREAD', gmtCreate: stamp, workitemId: 1, link: '/workitems/1' };
const skill = { id: 1, type: 'SKILL', name: 'Mobile review '+long, installSpec: 'synthetic://mobile-review', description: long, categoryId: 1, categoryPath: 'Mobile', sourceType: 'INSTALL_SPEC', version: 1, gmtCreate: stamp };
const metrics = { delivered: 12, human: 3, humanTotal: 4, humanStartedDeliveries: 3, autonomous: 9, autonomousRequirements: 8, duration: 120, durationSamples: 12, durationMissing: 0, resolution: 90, resolutionEligible: 10, resolutionSolved: 9, resolutionObserving: 1, night: 2, holiday: 1, workhours: 8, offhours: 3, regularhours: 9, skill: 2, versions: 3, versionTypes: { AGENT: 3 } };
const pendingRow = { id: 1, title: long, statusName: '待处理', statusCategory: 'NEW', priority: 1, reason: 'AWAITING_HANDLING', gmtModified: stamp, createdAt: stamp };
const progress = { executions: [], steps: steps.map(step => ({ ...step, stepId: step.id, stepName: step.name, status: 'pending', agentId: 1, agentName: agent.name, durationMs: null })), agents: [], totalDurationMs: 0 };
const inventory = { byLifecycle: { init: 1, inProgress: 2, done: 3, canceled: 0 }, byType: { req: 3, task: 2, bug: 1 } };
const realtime = { kpi: { runningDispatches: 1, todayCompletedTasks: 3, weekCompletedTasks: 5, avgTaskDurationMinutes: 12, inProgressWorkitems: 2, queuedDispatches: 1, activeSquads: 1, onlineAgents: 1, avgLoad: 0.5 }, inventory, squads: [{ squadId: 1, name: long, members: 1, online: 1, busy: 1, runningTasks: 1, inProgressWorkitems: 1, load: 0.5 }], workstations: [{ agentId: 1, name: agent.name, avatarUrl: null, runningTasks: 1, busy: true }], health: { successRate: 0.9, failedOrTimeout: 1, retries: 1, avgDurationMinutes: 12 }, runningFeed: [{ dispatchId: 1, agentId: 1, agentName: agent.name, workitemId: 1, workitemTitle: long, stepName: 'Analyze', runningMinutes: 2 }], recentFeed: [{ dispatchId: 2, agentName: agent.name, workitemTitle: long, status: 'SUCCEEDED', durationMinutes: 12, finishedAt: stamp }], generatedAt: stamp };
const memberCounts = { created: 12, total: 12, completed: 10, inProgress: 1, notStarted: 1, pendingDecision: 0, requirements: 12 };
const dispatch = {
  id: 1, workitemId: 1, workitemTitle: long, sdlcStepId: null,
  agentId: 1, agentName: agent.name, agentVersionId: 1, agentVersionNo: 1,
  executorId: 1, executorName: 'Demo Runner', status: 'SUCCEEDED', attempt: 1,
  resultSummary: '执行成功', artifacts: [], error: null, packageOssRef: null,
  gmtCreate: stamp, gmtModified: stamp,
};
const stageSamples = [1, 2].map(id => {
  const durationMs = id === 1 ? 14000 : 10000;
  const timing = {
    externalWaitMs: 1500, otherWaitMs: 500, humanApprovalWaitMs: 500, pauseResumeWaitMs: 0,
    unknownMs: durationMs - 2000, processingMs: null, unobservedTailMs: 0, afterKnownWaitMs: durationMs - 2000,
    observationDelayMs: 0, instrumented: true,
    operations: [{ target: 'demo', operation: 'validate', kind: 'external_call', count: 1, durationMs: 1500 }],
  };
  return {
    dispatchId: id, workitemId: 1, title: workitem.title, agentName: agent.name, agentId: 1,
    agentVersionId: id, agentVersionNo: id, currentAgentVersion: id === 2, durationMs, timing, status: 'SUCCEEDED',
    createdAt: id === 1 ? stamp : '2026-12-02T08:30:00Z', complete: true, sdlcId: 1, sdlcName: sdlc.name,
    snapshotId: id, snapshotSource: 'CAPTURED',
    stages: [{ key: '1:id:1', stepId: 1, stepOrder: 1, name: steps[0].name, status: 'done', durationMs, timing }],
  };
});
const stageReport = {
  startDate: '2026-12-01', endDate: '2026-12-11', timezone: 'Asia/Shanghai', calculatedAt: '2026-12-11T08:30:00Z',
  executionCount: 2, workitemCount: 1, measuredExecutionCount: 2, missingDurationCount: 0, totalDurationMs: 24000,
  stages: [{ key: '1:id:1', agentId: 1, agentName: agent.name, agentVersionId: null, agentVersionNo: null, currentAgentVersion: null,
    sdlcId: 1, sdlcName: sdlc.name, stepId: 1, stepOrder: 1, name: steps[0].name, sampleCount: 2, completedCount: 2,
    activeCount: 0, incompleteCount: 0, reusedCount: 0, skippedCount: 0, missingDurationCount: 0,
    totalDurationMs: 24000, averageDurationMs: 12000, medianDurationMs: 12000, p90DurationMs: 14000, slowest: stageSamples }],
  versionSamples: stageSamples,
  flowSnapshots: stageSamples.map(({snapshotId: id, createdAt}) => ({
    id, sdlcId: 1, capturedAt: createdAt, contentHash: 'demo-v' + id,
    configuration: { steps: [{id: '1', name: steps[0].name, required: true, timeoutSeconds: id * 30}] },
  })),
};
const exact: Record<string, unknown> = {
  '/api/platform/branding': { platformName: 'Synthetic AutoWonder', logoUrl: '/logo.svg', themeKey: 'alicloud-blue', primaryColor: '#0064C8', domain: 'https://example.invalid', mcpBaseUrl: 'https://example.invalid/api/mcp', recommendedRuntimeVersion: '1.0.0', deploymentVersion: 'synthetic', communityEdition: false, canManage: true },
  '/api/platform/branding/capability': { canManage: true },
  '/api/platform/admins': { admins: [{ userId: user.id, username: user.username, nickname: user.nickname, email: user.email, active: true, self: true, removable: false, removeDisabledReason: 'Self protection' }], canManage: true },
  '/api/platform/admins/candidates': [{ userId: 910002, username: 'synthetic-candidate', nickname: long, email: 'candidate@example.invalid' }],
  '/api/platform/im-channels/DINGTALK/group-chat': { provider: 'DINGTALK', configured: true, ready: true, desiredEnabled: true, selected: true, appKey: 'synthetic-app', robotCode: 'synthetic-robot', baseUrl: null, subscriptionMode: 'HTTP', connectionStatus: 'NOT_APPLICABLE', secretConfigured: true, verificationTokenConfigured: true, encryptKeyConfigured: false, version: 1, routeVersion: 1, selectionGeneration: 1, status: 'ACTIVE', drainingCount: 0, failedCount: 0, unknownCount: 0 },
  '/api/platform/federation/idps': [{ id: 1, name: 'Synthetic enterprise '+long, description: long, enabled: 1 }],
  '/api/platform/federation/connections': [{ id: 1, idpId: 1, idpName: 'Synthetic enterprise', name: long, protocol: 'OIDC', enabled: 1, issuer: 'https://example.invalid', samlSsoUrl: null, samlCert: null, oidcAuthorizeUrl: 'https://example.invalid/authorize', oidcTokenUrl: 'https://example.invalid/token', oidcJwksUrl: 'https://example.invalid/jwks', clientId: 'synthetic', clientSecretMasked: '********', clientSecretConfigured: true, scopes: 'openid profile email', subjectClaim: 'sub', nameClaim: 'name', emailClaim: 'email', usernameClaim: null, feishuUserIdClaim: null, autoProvision: false, bindExistingByUsername: false, defaultLogin: false, allowedTenants: null, sortOrder: 1 }],
  '/api/platform/users': { ...page([{ id: user.id, username: user.username, nickname: long, email: user.email, phone: null, status: 'NORMAL', isAdmin: true, createdAt: stamp, lastLoginAt: stamp, deletedAt: null, deletedById: null, deletedByName: null, editable: false, restorable: false, canCreateWorkspace: true, workspaceCreationEditable: false, workspaceCreationGlobalDefaultAllowed: true, workspaceCreationAdminLocked: true }]), totalAll: 1 },
  '/api/mcp/tokens': [], '/api/mcp/tokens/tools': [{ name: 'autowonder.get_workitem', description: long, inputSchema: { type: 'object', properties: { workitemId: { type: 'integer', description: long } }, required: ['workitemId'] } }],
  '/api/sdlcs/1/versions/1': { versionNo: 1, changeType: 'CREATE', changeSummary: long, gmtCreate: stamp, configuration: { name: sdlc.name, description: long, workType: 'REQUIREMENT', stageTimingEnabled: false, status: 'ENABLED', steps } },
  '/api/memory-stores/1/acls': [{ id: 1, storeId: 1, subjectType: 'USER', subjectRef: String(user.id), permission: 'ADMIN' }],
  '/api/runtime-instances/1/client-maintenance': { runtimeInstanceId: '1', installationId: 'mobile-install', endpoint: 'http://example.invalid', os: 'macos', currentVersion: '1.0.0', recommendedVersion: '1.0.1', targetVersion: '1.0.1', targetDigest: 'synthetic-digest', action: 'UPGRADE', reason: null, managerOnline: true, managerEpoch: '1', lifecycleState: 'ACTIVE', activeOperation: null, command: 'echo synthetic-maintenance-command' },
  '/api/platform/im-channels': [{ provider: 'DINGTALK', selected: true, enabled: true, appKey: 'synthetic-app', robotCode: 'synthetic-robot', secretConfigured: true, ready: true }],
  '/api/integrations/channels/group-config': { enabled: false, canManage: true, provider: 'DINGTALK', configured: false, ready: false, version: 1 },
  '/api/integrations/dingtalk/bindings': [],
  '/api/notifications/prefs': [{ type: 'WORKITEM_ASSIGNED', inApp: true, dingtalk: false, feishu: false }], '/api/settings/NOTIFY': [], '/api/settings/SYSTEM': [],
  '/api/workspaces/current/access-requests': [], '/api/workspaces/current/member-candidates': [],
  '/api/dashboard/overview': { kpi: { todayCreatedWorkitems: 3, runningWorkitems: 1, todayCompletedTasks: 2, weekCompletedTasks: 5 }, inventory, generatedAt: stamp },
  '/api/dashboard/pipeline-health': { range: '30d', successRate: 0.9, successSub: { succeeded: 9, total: 10 }, failedOrTimeout: 1, rework: { rate: 0.1, reworkedWorkitems: 1, executedWorkitems: 10, retryCount: 1 }, avgWorkitemDurationMinutes: 12, generatedAt: stamp },
  '/api/dashboard/realtime': realtime,
  '/api/insights/workers': [{ id: 1, name: agent.name }], '/api/insights/stage-duration/workers': [{ id: 1, name: agent.name }],
  '/api/insights/human-agent-participation': { available: true, generatedAt: stamp, dataThrough: stamp, refreshTriggered: false, sampleSize: 4, agentWorkitemCount: 3, medianTotalSeconds: 480, average: { totalDurationSeconds: 600, humanDurationSeconds: 200, agentDurationSeconds: 400 }, p90: { workitemId: 1, title: long, completedAt: stamp, totalDurationSeconds: 600, humanDurationSeconds: 200, agentDurationSeconds: 400 }, trend: [{ label: '2026-12-01', averageTotalSeconds: 600, averageHumanSeconds: 200, averageAgentSeconds: 400 }] },
  '/api/insights/human-agent-participation/slowest': { items: [{ workitemId: 1, title: long, completedAt: stamp, totalDurationSeconds: 600, humanDurationSeconds: 200, agentDurationSeconds: 400 }] },
  '/api/insights/member-delivery': { startDate: '2026-12-01', endDate: '2026-12-11', timezone: 'Asia/Shanghai', summary: memberCounts, members: [{ ...memberCounts, memberId: user.id, memberName: long }] },
  '/api/insights/stage-duration': stageReport,
  '/api/insights/stage-duration/plan': {
    mode: 'single', executionCount: 2, workitemCount: 1, snapshot: { maxDispatchId: 2, calculatedAt: stamp },
    notApplicableExecutionCount: 0, recoverableSnapshotCount: 2, firstExecutionDate: '2026-12-01', lastExecutionDate: '2026-12-02', shards: [],
  },
  '/api/insights/stage-duration/versions': stageSamples.map(({agentVersionId, agentVersionNo, currentAgentVersion}) =>
    ({agentVersionId, agentVersionNo, currentAgentVersion, executionCount: 1})).reverse(),
  '/api/insights/stage-duration/version-samples': stageReport,
  '/api/office/activity': { generatedAt: Date.parse(stamp), events: [], agents: [{ agentId: '1', online: true, state: 'WORKING', runningTasks: 1, workitemIds: ['1'], conversationRunning: false, workitemConversationRunning: false, scheduledTaskRunning: false, runtimeUnconfirmed: false }], decisionItems: [{ workitemId: 1, title: long, agentId: 1 }] },
  '/api/executors': [{ id: 1, agentId: 1, agentName: agent.name, name: 'Mobile executor', status: 'ONLINE', clientKind: 'QODER_CLI', token: 'SYNTHETIC_EXECUTOR_NON_CREDENTIAL', maxConcurrentDispatches: 2, runningDispatchCount: 1, lastConnectIp: '127.0.0.1', lastConnectHostname: 'synthetic-host', lastHeartbeat: stamp, version: '1.0.0', gmtCreate: stamp, restartSupported: true, updateRestartSupported: true, launchCommandSupported: true, restartPolicySupported: true, upgradeSupported: true, upgradeAvailable: false, versionComparable: true, targetVersion: '1.0.0', squadIds: [1], squadNames: ['Mobile squad'] }],
  '/api/dashboard/agents/1/running': realtime.runningFeed,
  '/api/dashboard/created/today': [{ workitemId: 1, title: long }],
  '/api/dashboard/completed/today': [{ workitemId: 1, title: long }],
  '/api/dashboard/completed/week': [{ workitemId: 1, title: long }],
  '/api/dashboard/running': [{ workitemId: 1, title: long, agentName: agent.name, stepName: 'Analyze', runningMinutes: 5, runningDispatchCount: 1 }],
  '/api/space-dashboard/overview': { platformAdmin: true, workspaceCount: 1, workspaces: [{ workspaceId: 910100, workspaceName: long }], agents: { workspaceCount: 1, agentCount: 3, humanCount: 2, squadCount: 1 }, delivery: { window: { start: stamp, end: stamp, workTypes: ['REQUIREMENT'] }, workitemCount: 12, completedCount: 10, inProgressCount: 2, topCompleted: [{ workspaceId: 910100, workspaceName: long, value: 10 }], topCompletedTotal: 1, bottomCompleted: [], bottomCompletedTotal: 0 }, cost: { window: { start: stamp, end: stamp }, totalCredits: 1234, dailyAverage: 123, completedWorkitemCount: 10, perCompletedWorkitem: 123, topCredits: [{ workspaceId: 910100, workspaceName: long, value: 1234 }], topCreditsTotal: 1, bottomCredits: [], bottomCreditsTotal: 0 } },
  '/api/workspaces/recycle-bin': [{ ...fixtureIdentity.currentWorkspace, deletedAt: stamp, deletedBy: user.id, memberCount: 1 }],
  '/api/users/me/im-identities': [],
  '/api/insights/delivery-overview': { startDate: '2026-12-01', endDate: '2026-12-11', timezone: 'Asia/Shanghai', dataThrough: stamp, daysInRange: 11, created: { count: 12, daily: [{ date: '2026-12-01', count: 12 }] }, delivered: { count: 10, daily: [{ date: '2026-12-01', count: 10 }], dailyAverage: 1, previous: { startDate: '2026-11-01', endDate: '2026-11-11', count: 5 }, changePercent: 100 } },
  '/api/insights/delivery-overview/pending': { list: [pendingRow], total: 1, pageNum: 1, pageSize: 20 },
  '/api/insights/delivery-overview/created': { list: [pendingRow], total: 1, pageNum: 1, pageSize: 20 },
  '/api/insights/delivery-analysis': { status: 'READY', report: { days: 30, start: '2026-11-11', end: '2026-12-11', summary: metrics, weeks: [1, 3, 2, 5, 1].map((delivered, i) => ({
    start: ['2026-11-12','2026-11-16','2026-11-23','2026-11-30','2026-12-07'][i],
    end: ['2026-11-15','2026-11-22','2026-11-29','2026-12-06','2026-12-11'][i],
    partial: i===0 || i===4, metrics: {...metrics,delivered},
  })), unclosedSessions: 0, unclassifiedEvents: 0 }, errorCode: null },
  '/api/agents/1/versions': { list: [{ id: 1, agentId: 1, versionNo: 1, status: 'ONLINE', roleName: 'Developer', roleCode: 'dev', responsibilities: long, businessBackground: long, gmtCreate: stamp }], total: 1, pageNum: 1, pageSize: 10 }, '/api/agents/1/memories': [],
  '/api/skills': page([skill]), '/api/skills/1': skill,
  '/api/environment-variables': [{ id: 1, name: 'MOBILE_SYNTHETIC_VALUE', value: 'synthetic-value', valueType: 'PLAIN', description: long, gmtCreate: stamp, gmtModified: stamp, version: 1, onlineMountCount: 0, draftMountCount: 0 }],
  '/api/integrations/aone/bindings': [],
  '/api/audit-logs': [{ id: 1, module: 'WORKITEM', action: 'CREATE', actorId: user.id, actorName: user.nickname, targetType: 'WORKITEM', targetId: 1, detailJson: JSON.stringify({ note: long }), gmtCreate: stamp }], '/api/audit-logs/count': 1,
  '/api/workspaces/current/roles': [
    { id: 2, code: 'READ_ONLY', name: 'Reader', administrator: false, builtIn: true, readOnlyDomains: [...CONFIGURABLE_DOMAINS], version: 1, memberCount: 0 },
    { id: 3, code: 'READ_WRITE', name: 'Editor', administrator: false, builtIn: true, readOnlyDomains: [], version: 1, memberCount: 0 },
    { id: 1, code: 'ADMIN', name: 'Workspace administrator', administrator: true, builtIn: true, readOnlyDomains: [], version: 1, memberCount: 1 },
    { id: 4, code: 'CUSTOM_4', name: '需求评审', administrator: false, builtIn: false, readOnlyDomains: ['WORKITEM','AGENT'], version: 1, memberCount: 3 },
    { id: 5, code: 'CUSTOM_5', name: '外部协作成员', administrator: false, builtIn: false, readOnlyDomains: ['AUDIT'], version: 1, memberCount: 0 },
  ],
  '/api/workspaces/current/backups': [{ id: '1', status: 'SUCCEEDED', ossRef: 'synthetic-backup', sizeBytes: 123456, sha256: 'synthetic', createdAt: stamp, finishedAt: stamp }],
  '/api/ai-usage/quota': { periodType: 'MONTH', maxCalls: 100, maxTokens: 100000, concurrencyLimit: 2 },
  '/api/ai-usage': [{ period: '2026-12', scene: 'MOBILE_FIXTURE', callCount: 2, inputTokens: 1234, outputTokens: 567 }], '/api/settings/AI': [],
  '/api/dispatches': page([dispatch]),
  '/api/dispatches/1': dispatch,
  '/api/evolution/admin/overview': { proposals: [{ id: 1, assetType: 'SKILL', assetId: 1, triggerType: 'MANUAL', status: 'PROPOSED', candidatePatchJson: JSON.stringify({ title: long, summary: long }), gmtCreate: stamp }], evidence: [{ id: 1, assetType: 'SKILL', assetId: 1, sourceType: 'WORKITEM', sourceRef: '1', outcome: 'SUCCESS', posteriorMean: 0.8, effectiveSampleSize: 4, gmtCreate: stamp }] },
  '/api/evolution/admin/asset-manifest': { contextKey: 'synthetic', limit: 20, cards: [{ assetType: 'SKILL', assetId: 1, name: long, category: 'Mobile', version: 1, posteriorMean: 0.8, effectiveSampleSize: 4 }] },
  '/api/workitems/1/unified-timeline/window': [{ id: 1, type: 'COMMENT', source: 'COMMENT', contentMd: long, content: long, authorType: 'HUMAN', authorRef: user.id, authorName: user.nickname, gmtCreate: stamp, createdAt: stamp }],
  '/api/workitems/1/participants': [{ id: 1, participantType: 'HUMAN', participantRef: user.id, name: user.nickname, role: 'OWNER' }],
  '/api/workitems/1/delivery-progress': progress,
  '/api/workitems/1/clarification': { id: 1, workitemId: 1, contentMd: long, gmtCreate: stamp, gmtModified: stamp },
  '/api/workitems/1/artifacts': [{ id: 1, workitemId: 1, dispatchId: null, name: 'Mobile long specification.md', type: 'MARKDOWN', size: 1234, gmtCreate: stamp }],
  '/api/workitems/1/requirement-documents': [], '/api/workitems/1/dispatch-requests': [], '/api/workitems/1/mention-candidates': [{ type: 'HUMAN', ref: user.id, name: user.nickname }],
  '/api/workitems/1/prd': prd, '/api/workitems/1/prd/summary': prd, '/api/workitems/1/prd/versions': [prdVersion], '/api/workitems/1/prd/versions/1': prdVersion,
  '/api/workitems/1/prd/conversation/selection': { selectedConversationId: 1, conversationId: 1, conversations: [conversation] },
  '/api/workitems/1/prd/conversation/1': conversation,
  '/api/memory-stores/1/history': [{ id: 1, storeId: 1, storeRevision: 1, operation: 'CREATE', path: 'project/mobile.md', documentVersion: 1, actorType: 'USER', actorRef: String(user.id), gmtCreate: stamp }],
  '/api/scheduled-task-runs/1/delivery-progress': progress,
  '/api/workspaces/current/membership': { userId: user.id, username: user.username, nickname: user.nickname, email: user.email, joinedAt: stamp, owner: true, accessLevel: 'ADMIN', identityTags: [], roleId: 1, roleCode: 'ADMIN', roleName: 'Administrator', readOnlyDomains: [] },
  '/api/users/me/profile': user,
  '/api/workspaces/current/members': [{ userId: user.id, username: user.username, nickname: user.nickname, email: user.email, joinedAt: stamp, owner: true, accessLevel: 'ADMIN', identityTags: [], roleId: 1, roleCode: 'ADMIN', roleName: 'Administrator', readOnlyDomains: [] }],
  '/api/workspaces/mine': [fixtureIdentity.currentWorkspace], '/api/workspaces/all': page([fixtureIdentity.currentWorkspace]),
  '/api/workitems': page([workitem]), '/api/workitems/1': workitem,
  '/api/workitems/recycled': page([{ ...workitem, deletedAt: stamp }]),
  '/api/agents': [agent], '/api/agents/1': agent, '/api/agents/tag-options': ['mobile'],
  '/api/squads': [squad], '/api/squads/1': squad, '/api/squads/1/members': squad.members,
  '/api/sdlcs': [sdlc], '/api/sdlcs/page': page([sdlc]), '/api/sdlcs/1': sdlc,
  '/api/sdlcs/1/versions': page([{ versionNo: 1, description: long, gmtCreate: stamp }]),
  '/api/repos': page([repo]), '/api/repos/1': repo, '/api/repos/relations': [{ id: 1, fromRepoId: 1, toRepoId: 1, relationType: 'DEPENDS_ON', description: long, gmtCreate: stamp }],
  '/api/repos/1/conclusion': { id: 1, repoId: 1, purpose: long, keyBusiness: long, upstreams: null, downstreams: null, summaryMd: long, aiSessionId: null, version: 1, gmtCreate: stamp },
  '/api/status-templates': [template], '/api/status-templates/1': template, '/api/status-templates/1/nodes': nodes, '/api/status-templates/1/transitions': template.transitions,
  '/api/platform-agent/status': { agentId: 1, agentName: 'Chief of Staff', executorId: 1, executorOnline: true, executorConfigured: true, ready: true },
  '/api/platform-agent/setup': { agentId: 1, executorId: 1, agentConfigured: true, skillsConfigured: true, executorConfigured: true, launchConfigured: true, ready: true, missingSkills: [] },
  '/api/platform/conversations': [conversation], '/api/platform/conversations/1': conversation,
  '/api/platform/conversations/1/events': [], '/api/platform/conversations/1/action-plans': [{ id: '1', turnId: 1, actionsJson: '[{"tool":"autowonder.bind_repositories","arguments":{"repoIds":[1]}}]', payloadHash: 'synthetic', status: 'PENDING', resultJson: null, expiresAt: '2099-01-01T00:00:00Z' }],
  '/api/scheduled-tasks': [scheduled], '/api/scheduled-tasks/1': scheduled,
  '/api/scheduled-tasks/summary': { running: 1, today: 2, success30d: 5, completed30d: 6, attention: 1 },
  '/api/scheduled-tasks/1/health': { completed30d: 6, success30d: 5 }, '/api/scheduled-tasks/1/documents': [], '/api/scheduled-tasks/1/runs': [run],
  '/api/scheduled-task-runs/1': run, '/api/scheduled-task-runs/1/comments': [], '/api/scheduled-task-runs/1/events': [], '/api/scheduled-task-runs/1/artifacts': [], '/api/scheduled-task-runs/1/derived-workitems': [workitem], '/api/scheduled-task-runs/1/participants': [],
  '/api/runtime-instances': [runtime], '/api/runtime-instances/installation-contract': qualification,
  '/api/runtime-instances/1': { instance: runtime, bindings: [{ executorId: '1', agentId: '1', name: agent.name, agentName: agent.name, providerId: 'qoder', desiredState: 'RUNNING', configVersion: '1', observedConfigVersion: '1', online: true, workerVersion: '1.0.0' }], nextBindingCursor: null, operations: [], nextOperationCursor: null, qualification },
  '/api/notifications': { items: [notification], total: 1 }, '/api/notifications/1': notification, '/api/notifications/unread-count': 1,
  '/api/auth/sso/config': { registrationEnabled: true, allowPasswordLogin: true, defaultConnectionId: null },
  '/api/auth/email-verification/policy': { verificationEnabled: false, suffixRestrictionEnabled: false, allowedSuffixes: [], codeLength: 6, codeTtlSeconds: 300, resendIntervalSeconds: 60, maxAttempts: 5 },
  '/api/memory-stores/directory': { owners: [{ scope: 'ORG', ownerRef: 910100, name: long, squadNames: [], storeId: 1, permission: 'ADMIN', currentRevision: 1, canCreate: true }] },
  '/api/memory-stores': [{ id: 1, scope: 'ORG', ownerRef: 910100, name: long, currentRevision: 1, status: 'ACTIVE', version: 1, permission: 'ADMIN' }],
  '/api/memory-stores/1/documents': [{ id: 1, storeId: 1, path: 'project/mobile.md', contentMd: long, contentSha256: 'synthetic', byteSize: 200, modifiedAt: stamp, version: 1, title: long, memoryType: 'project', description: long, body: long }],
};
export async function mobileModels(request: Request, params: URLSearchParams): Promise<Response | null> {
  const url = new URL(request.url); const path = url.pathname; const method = request.method;
  if (method === 'GET' && path === '/api/workitems' && params.get('state') === 'pagination') {
    const total = 108;
    const pageNum = Number(url.searchParams.get('page') ?? 1);
    const pageSize = Number(url.searchParams.get('size') ?? 10);
    const offset = (pageNum - 1) * pageSize;
    const list = Array.from({ length: Math.min(pageSize, total - offset) }, (_, index) => ({
      ...workitem, id: offset + index + 1, title: `${long} #${offset + index + 1}`,
    }));
    return ok({ list, total, pageNum, pageSize });
  }
  if (method === 'GET' && path === '/api/sdlcs/1' && params.get('state') === 'draft') return ok({ ...sdlc, status: 'DRAFT' });
  if (method === 'GET' && path === '/api/sdlcs/1/export') return ok({ format: 'autowonder.sdlc.export', formatVersion: 1, configuration: { name: sdlc.name, description: sdlc.description ?? null, workType: sdlc.workType ?? 'REQ', stageTimingEnabled: sdlc.stageTimingEnabled ?? false, status: sdlc.status, steps: [] } });
  if (method === 'GET' && path === '/api/workitems/1' && params.get('state') === 'no-tags') return ok({ ...workitem, tags: [] });
  if (method === 'GET' && path === '/api/workspaces/current/membership' && params.get('state') === 'readonly') return ok({ ...(exact[path] as object), accessLevel: 'READ_ONLY' });
  if (method === 'GET' && path === '/api/platform/users/910001') return ok((exact['/api/platform/users'] as { list: object[] }).list[0]);
  if (method === 'GET' && path === '/api/platform/users/910001/workspaces') return ok([{ workspaceId: 910100, name: 'Isolated mobile workspace', accessLevel: 'ADMIN', isOwner: true, joinedAt: stamp }]);
  if (method === 'GET' && path === '/api/platform/users/910001/im-identity') return ok([{ provider: 'DINGTALK', externalUserId: null, configured: false, platformReady: true, testAvailable: false }]);
  if (method === 'GET' && path === '/api/share/workitems/awshare_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa/artifacts/1') {
    if(url.searchParams.has('metadata')) return Response.json({ status: 'SHARED', name: 'Mobile shared long specification.md', size: 300 });
    return new Response('# Mobile shared specification\n\n'+long, { headers: { 'Content-Type': 'text/markdown' } });
  }
  if (method === 'GET' && params.get('state') === 'unconfigured' && path === '/api/platform-agent/setup') return ok({ agentId: null, executorId: null, agentConfigured: false, skillsConfigured: false, executorConfigured: false, launchConfigured: false, ready: false, missingSkills: ['Synthetic required capability'] });
  if (method === 'GET' && params.get('state') === 'unavailable' && path === '/api/capabilities/scheduled-task') return ok({ available: false, mode: 'LEGACY', clusterReady: false, reason: 'DATABASE_UPGRADE_REQUIRED' });
  if (method === 'GET' && path === '/api/workitems/1/prd/versions/1/html') return new Response('<!doctype html><html><body><main><h1>Isolated mobile prototype</h1><p>'+long+'</p><button>Continue</button></main></body></html>', { headers: { 'Content-Type': 'text/html' } });
  if (method === 'GET' && path in exact) return ok(structuredClone(exact[path]));
  if (method === 'GET' && path === '/api/users/me/settings/ui.locale') return ok({ key: 'ui.locale', valueJson: JSON.stringify(params.get('locale') || 'zh-CN') });
  if (method === 'POST' && path === '/api/notifications/1/read') return ok(null);
  if (method === 'POST' && path === '/api/notifications/read-all') return ok(null);
  if ((method === 'POST' || method === 'DELETE') && path === '/api/workitems/1/watch') return ok({ workitemId: 1, watched: method === 'POST', watcherCount: method === 'POST' ? 1 : 0 });
  // Deliberately enumerated mock mutations; there is no wildcard write fallback.
  const writable: Record<string, object> = {
    '/api/repos/1': repo, '/api/sdlcs/1': sdlc, '/api/agents/1': agent,
    '/api/squads/1': squad, '/api/skills/1': skill,
    '/api/environment-variables/1': (exact['/api/environment-variables'] as object[])[0],
    '/api/status-templates/1/transitions/1': template.transitions[0],
    '/api/workitems/1': workitem, '/api/scheduled-tasks/1': scheduled,
    '/api/runtime-instances/1/bindings/1': { executorId: '1', agentId: '1', name: agent.name, providerId: 'qoder', desiredState: 'RUNNING', configVersion: '2', observedConfigVersion: '1', online: true },
  };
  if (['PUT', 'PATCH'].includes(method) && path in writable) {
    const body = await request.json(); Object.assign(writable[path], body); return ok(writable[path]);
  }
  if (method === 'DELETE' && path === '/api/squads/1') { exact['/api/squads'] = []; return ok(null); }
  if (method === 'DELETE' && path === '/api/executors/1') { exact['/api/executors'] = []; return ok(null); }
  if (method === 'DELETE' && ['/api/repos/1', '/api/repos/relations/1', '/api/sdlcs/1', '/api/agents/1', '/api/skills/1', '/api/workitems/1', '/api/runtime-instances/1', '/api/runtime-instances/1/bindings/1', '/api/environment-variables/1', '/api/memory-stores/1/acls/1', '/api/scheduled-tasks/1'].includes(path)) return ok(null);
  if (method === 'PUT' && path === '/api/settings/SYSTEM') return ok(null);
  if (method === 'PUT' && path === '/api/workitems/1/content') {
    const { title, contentMd } = await request.json();
    if (typeof title !== 'string' || typeof contentMd !== 'string') return null;
    Object.assign(workitem, { title, contentMd });
    return ok(workitem);
  }
  if (method === 'PUT' && path === '/api/workitems/1/tags') { workitem.tags = (await request.json()).tags; return ok(workitem); }
  if (method === 'POST' && path === '/api/runtime-instances/1/operations') { const body = await request.json(); return ok({ requestId: body.requestId, operationType: body.operationType, phase: 'PENDING', targetRelease: body.targetRelease || null, updatedAt: stamp }); }
  if (method === 'POST' && ['/api/runtime-instances/1/bootstrap-command', '/api/runtime-instances/1/reinstallation-command'].includes(path)) return ok({ runtimeInstanceId: '1', displayName: runtime.displayName, os: 'macos', command: 'echo synthetic-runtime-command', executable: true, recommendedVersion: '1.0.0' });
  if (method === 'POST' && path === '/api/workspaces/910100/restore') return ok(fixtureIdentity.currentWorkspace);
  if (method === 'POST' && ['/api/scheduled-tasks/1/pause', '/api/scheduled-tasks/1/enable', '/api/scheduled-tasks/1/archive'].includes(path)) {
    if(Number(url.searchParams.get('version'))!==scheduled.version) return Response.json({ success: false, code: '10409', message: 'Synthetic version conflict', data: null });
    Object.assign(scheduled, { version: scheduled.version + 1, status: path.endsWith('/pause') ? 'PAUSED' : path.endsWith('/archive') ? 'ARCHIVED' : 'ACTIVE' });
    return ok(scheduled);
  }
  if (method === 'POST' && path === '/api/scheduled-tasks/1/run-now') {
    const body=await request.json();
    if(body.version!==scheduled.version||typeof body.requestId!=='string'||!body.requestId) return Response.json({ success: false, code: '10409', message: 'Synthetic invalid run request version/id', data: null });
    Object.assign(run, { status: 'QUEUED', triggerType: 'MANUAL', triggerKey: body.requestId, startedAt: null, finishedAt: null, version: run.version + 1 });
    return ok(run);
  }
  if (method === 'POST' && path === '/api/platform/conversations/1/action-plans/1/resolve') { const body = await request.json(); return ok({ id: '1', turnId: 1, actionsJson: '[]', payloadHash: 'synthetic', status: body.confirm ? 'COMPLETED' : 'CANCELED', resultJson: '[]', expiresAt: '2099-01-01T00:00:00Z' }); }
  if (method === 'POST' && path === '/api/workitems/1/prd/confirm') { Object.assign(prdVersion, { status: 'CONFIRMED', confirmedBy: user.id, confirmedAt: stamp, confirmedSha256: prdVersion.designSha256 }); Object.assign(prd, { confirmedVersionId: 1, confirmedVersionNo: 1, confirmedSha256: prdVersion.designSha256 }); return ok(prdVersion); }
  if (method === 'POST' && path === '/api/evolution/orchestrate') return ok({ action: 'CREATED', evidenceId: 1, proposalId: 1, proposalStatus: 'PROPOSED' });
  if (method === 'POST' && path === '/api/mcp/tokens') return ok({ id: 1, name: 'MCP Token', tokenPrefix: 'awmcp_synthetic', token: 'awmcp_synthetic_token' });
  return null;
}
