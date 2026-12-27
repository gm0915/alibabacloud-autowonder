import { createBrowserRouter, Navigate, type RouteObject } from 'react-router-dom';
import { Suspense } from 'react';
import { Spin } from 'antd';
import { lazyWithChunkReload } from '@/shared/lib/chunkLoadRecovery';
import { RouteFailure } from './RouteFailure';
import { AuthLayout } from './AuthLayout';
import { AppLayout } from './AppLayout';
import { RouteGuard } from './RouteGuard';
import { RedirectWithQuery } from './RedirectWithQuery';
import { LoginPage } from '@/features/auth/LoginPage';
import { RegisterPage } from '@/features/auth/RegisterPage';
import { SsoCompletePage } from '@/features/auth/SsoCompletePage';
import { EmailVerificationRequiredPage } from '@/features/auth/EmailVerificationRequiredPage';
import { WorkspaceSelectPage } from '@/features/auth/WorkspaceSelectPage';
import { WorkspaceRecycleBinPage } from '@/features/auth/WorkspaceRecycleBinPage';
import { LoginPolicyPage } from '@/features/auth/LoginPolicyPage';
import { DeliveryOverviewPage } from '@/features/overview/DeliveryOverviewPage';
import { WorkbenchPage } from '@/features/workbench/WorkbenchPage';
import { WorkitemListPage } from '@/features/workitem/WorkitemListPage';
import { WorkitemRecycleBinPage } from '@/features/workitem/WorkitemRecycleBinPage';
import { WorkitemCreatePage } from '@/features/workitem/WorkitemCreatePage';
import { DiscussionListPage } from '@/features/discussion/DiscussionListPage';
import { ExecutionApprovalPage } from '@/features/settings/ExecutionApprovalPage';
import { DiscussionPage } from '@/features/discussion/DiscussionPage';
import { AgentCreatePage } from '@/features/agent/AgentCreatePage';
import { AgentDetailPage } from '@/features/agent/AgentDetailPage';
import { AgentEditPage } from '@/features/agent/AgentEditPage';
import { AgentsHubPage } from '@/features/agent/AgentsHubPage';
import { SquadListPage } from '@/features/squad/SquadListPage';
import { RuntimeListPage } from '@/features/runtime/RuntimeListPage';
import { RuntimeDetailPage } from '@/features/runtime/RuntimeDetailPage';
import { ExecutorListPage } from '@/features/executor/ExecutorListPage';
import { ExecutionListPage } from '@/features/execution/ExecutionListPage';
import { SdlcListPage } from '@/features/sdlc/SdlcListPage';
import { SdlcGeneratePage } from '@/features/sdlc/SdlcGeneratePage';
import { SdlcDetailPage } from '@/features/sdlc/SdlcDetailPage';
import { RepoDetailPage } from '@/features/repo/RepoDetailPage';
import { MemoryListPage } from '@/features/memory/MemoryListPage';
import { NotificationCenterPage } from '@/features/notification/NotificationCenterPage';
import { SkillListPage } from '@/features/skill/SkillListPage';
import { AuditLogPage } from '@/features/audit/AuditLogPage';
import { ProjectBackupsPage } from '@/features/settings/ProjectBackupsPage';
import { AdaptiveSettingsPage } from './mobile/MobileSettingsPage';
import { SettingsShell } from '@/features/settings/SettingsShell';
import { MemberRoleSettingsPage } from '@/features/settings/MemberRoleSettingsPage';
import { StatusTemplatePage } from '@/features/statemachine/StatusTemplatePage';
import { InsightsPage } from '@/features/insights/InsightsPage';
import { IntegrationsHubPage } from '@/features/integration/IntegrationsHubPage';
import { AboutAutoWonderPage } from '@/features/about/AboutAutoWonderPage';
import { EvolutionPage } from '@/features/evolution/EvolutionPage';
import { BrandingConfigPage } from '@/features/platform/BrandingConfigPage';
import { EnterpriseIdentityPage } from '@/features/platform/EnterpriseIdentityPage';
import { ProfileSettingsPage } from '@/features/profile/ProfileSettingsPage';
import { ScheduledTaskListPage } from '@/features/scheduledTask/ScheduledTaskListPage';
import { ScheduledTaskCreatePage } from '@/features/scheduledTask/ScheduledTaskCreatePage';
import { ScheduledTaskDetailPage } from '@/features/scheduledTask/ScheduledTaskDetailPage';
import { ScheduledTaskEditPage } from '@/features/scheduledTask/ScheduledTaskEditPage';
import { ScheduledTaskRunDetailPage } from '@/features/scheduledTask/ScheduledTaskRunDetailPage';
import { ScheduledTaskCapabilityGate } from '@/features/scheduledTask/ScheduledTaskCapabilityGate';
import { EnvironmentVariablesPage } from '@/features/environmentVariables/EnvironmentVariablesPage';
import { HelpCenterPage } from '@/features/help/HelpCenterPage';
import { SharedArtifactPage } from '@/features/workitem/SharedArtifactPage';

const WorkitemDetailPage = lazyWithChunkReload(() => import('@/features/workitem/WorkitemDetailPage')
  .then(module => ({ default: module.WorkitemDetailPage })));
const PrdDesignWorkbench = lazyWithChunkReload(() => import('@/features/prd/PrdDesignWorkbench')
  .then(module => ({ default: module.PrdDesignWorkbench })));
const ReposHubPage = lazyWithChunkReload(() => import('@/features/repo/ReposHubPage')
  .then(module => ({ default: module.ReposHubPage })));
const AutopilotPage = lazyWithChunkReload(() => import('@/features/autopilot/AutopilotPage')
  .then(module => ({ default: module.AutopilotPage })));
const OfficePage = lazyWithChunkReload(() => import('@/features/office/OfficePage')
  .then(module => ({ default: module.OfficePage })));

export function createAppRoutes(): RouteObject[] {
  const routes: RouteObject[] = [
    { path: '/api/share/workitems/:token/:kind/:id', element: <SharedArtifactPage /> },
    {
      element: <AppLayout helpCenter />,
      children: [{ path: '/help', element: <HelpCenterPage /> }],
    },
    {
      element: <AuthLayout />,
      children: [
        { path: '/login', element: <LoginPage /> },
        { path: '/register', element: <RegisterPage /> },
        { path: '/sso/complete', element: <SsoCompletePage /> },
        { path: '/email-verification', element: <EmailVerificationRequiredPage /> },
      ],
    },
    {
      path: '/workspaces',
      element: <RouteGuard requireWorkspace={false}><WorkspaceSelectPage /></RouteGuard>,
    },
    {
      // 空间级看板的深链入口：复用同一页面，由路径决定激活第三个 Tab。
      path: '/workspaces/dashboard',
      element: <RouteGuard requireWorkspace={false}><WorkspaceSelectPage /></RouteGuard>,
    },
    {
      path: '/workspaces/branding',
      element: <RouteGuard requireWorkspace={false}><BrandingConfigPage /></RouteGuard>,
    },
    {
      // 登录与注册策略是平台配置的独立页面，仍沿用平台配置的登录态边界。
      path: '/workspaces/branding/login-config',
      element: <RouteGuard requireWorkspace={false}><LoginPolicyPage /></RouteGuard>,
    },
    {
      path: '/workspaces/branding/identity-config',
      element: <RouteGuard requireWorkspace={false}><EnterpriseIdentityPage /></RouteGuard>,
    },
    {
      // requireWorkspace is false on purpose: the user may have just deleted the workspace their
      // token was bound to, and F5 says restore must not depend on that workspace at all.
      path: '/workspaces/recycle-bin',
      element: <RouteGuard requireWorkspace={false}><WorkspaceRecycleBinPage /></RouteGuard>,
    },
    {
      element: <RouteGuard requireWorkspace={false}><AppLayout /></RouteGuard>,
      children: [
        { path: '/profile/settings', element: <ProfileSettingsPage /> },
        { path: '/notifications', element: <NotificationCenterPage /> },
      ],
    },
    {
      path: '/platform/branding',
      element: <Navigate to="/workspaces" replace />,
    },
    {
      path: '/open-platform',
      element: <Navigate to="/profile/settings?tab=mcp" replace />,
    },
    {
      element: <RouteGuard><AppLayout /></RouteGuard>,
      children: [
        { index: true, element: <Navigate to="/workbench" replace /> },
        { path: '/chief', element: null },
        { path: '/workbench', element: <WorkbenchPage /> },
        { path: '/overview', element: <DeliveryOverviewPage /> },
        { path: '/workitems', element: <WorkitemListPage /> },
        { path: '/autopilot', element: <Suspense fallback={<Spin />}><AutopilotPage /></Suspense> },
        { path: '/workitems/new', element: <WorkitemCreatePage /> },
        { path: '/workitems/recycled', element: <WorkitemRecycleBinPage /> },
        { path: '/workitems/:id', element: <Suspense fallback={<Spin />}><WorkitemDetailPage /></Suspense> },
        { path: '/discussions', element: <DiscussionListPage /> },
        { path: '/discussions/:key', element: <DiscussionPage /> },
        { path: '/workitems/:workitemId/design', element: <Suspense fallback={<Spin />}><PrdDesignWorkbench /></Suspense> },
        { path: '/agents/:id', element: <AgentDetailPage /> },
        { path: '/agents/:id/edit', element: <AgentEditPage /> },
        { path: '/sdlcs/:id', element: <SdlcDetailPage /> },
        { path: '/repos/:id', element: <RepoDetailPage /> },
        { path: '/runtimes/:id', element: <RuntimeDetailPage /> },
        {
          // 空间页共用外层页框：导航在轨道面板，正文渲染各页面；详情页仍走独立页。
          element: <SettingsShell />,
          children: [
            { path: '/settings/overview', element: <Navigate to="/status-templates" replace /> },
            { path: '/agents', element: <AgentsHubPage /> },
            { path: '/agents/reviews', element: <RedirectWithQuery to="/agents" tab="reviews" /> },
            { path: '/agents/new', element: <AgentCreatePage /> },
            { path: '/squads', element: <SquadListPage /> },
            { path: '/sdlcs', element: <SdlcListPage /> },
            { path: '/sdlcs/generate', element: <SdlcGeneratePage /> },
            { path: '/repos', element: <Suspense fallback={<Spin />}><ReposHubPage /></Suspense> },
            { path: '/repos/map', element: <RedirectWithQuery to="/repos" tab="map" /> },
            { path: '/memories', element: <MemoryListPage /> },
            { path: '/skills', element: <SkillListPage /> },
            { path: '/executors', element: <ExecutorListPage /> },
            { path: '/runtimes', element: <RuntimeListPage /> },
            { path: '/status-templates', element: <StatusTemplatePage /> },
            { path: '/settings/execution-approval', element: <ExecutionApprovalPage /> },
            { path: '/integrations', element: <IntegrationsHubPage /> },
            { path: '/integrations/aone', element: <Navigate to="/integrations" replace /> },
            { path: '/integrations/channels', element: <RedirectWithQuery to="/integrations" tab="channels" /> },
            { path: '/audit-logs', element: <AuditLogPage /> },
            { path: '/settings/members', element: <MemberRoleSettingsPage /> },
            { path: '/settings/members-roles', element: <Navigate to="/settings/members" replace /> },
            { path: '/settings/members-roles/:tab', element: <Navigate to="/settings/members" replace /> },
            { path: '/settings/roles', element: <Navigate to="/settings/members" replace /> },
            { path: '/settings/backups', element: <ProjectBackupsPage /> },
            { path: '/settings/environment-variables', element: <EnvironmentVariablesPage /> },
            { path: '/settings', element: <AdaptiveSettingsPage /> },
          ],
        },
        { path: '/scheduled-tasks', element: <ScheduledTaskCapabilityGate><ScheduledTaskListPage /></ScheduledTaskCapabilityGate> },
        { path: '/scheduled-tasks/new', element: <ScheduledTaskCapabilityGate><ScheduledTaskCreatePage /></ScheduledTaskCapabilityGate> },
        { path: '/scheduled-tasks/:id/edit', element: <ScheduledTaskCapabilityGate><ScheduledTaskEditPage /></ScheduledTaskCapabilityGate> },
        { path: '/scheduled-tasks/:id', element: <ScheduledTaskCapabilityGate><ScheduledTaskDetailPage /></ScheduledTaskCapabilityGate> },
        { path: '/scheduled-task-runs/:runId', element: <ScheduledTaskCapabilityGate><ScheduledTaskRunDetailPage /></ScheduledTaskCapabilityGate> },
        { path: '/executions', element: <ExecutionListPage /> },
        { path: '/status-templates', element: <StatusTemplatePage /> },
        { path: '/integrations', element: <IntegrationsHubPage /> },
        { path: '/integrations/aone', element: <Navigate to="/integrations" replace /> },
        { path: '/integrations/channels', element: <RedirectWithQuery to="/integrations" tab="channels" /> },
        { path: '/evolution', element: <EvolutionPage /> },
        { path: '/audit-logs', element: <AuditLogPage /> },
        { path: '/settings/members', element: <MemberRoleSettingsPage /> },
        { path: '/settings/members-roles', element: <Navigate to="/settings/members" replace /> },
        { path: '/settings/members-roles/:tab', element: <Navigate to="/settings/members" replace /> },
        { path: '/settings/roles', element: <Navigate to="/settings/members" replace /> },
        { path: '/settings', element: <AdaptiveSettingsPage /> },
        { path: '/settings/backups', element: <ProjectBackupsPage /> },
        { path: '/settings/environment-variables', element: <EnvironmentVariablesPage /> },
        { path: '/office', element: <Suspense fallback={<Spin />}><OfficePage /></Suspense> },
        { path: '/insights', element: <InsightsPage /> },
        { path: '/about', element: <AboutAutoWonderPage /> },
      ],
    },
    ...(import.meta.env.DEV ? [
      { path: '/office-preview', element: <RouteGuard><div className="awo-preview"><Suspense fallback={<Spin />}><OfficePage /></Suspense></div></RouteGuard> },
      { path: '/office-demo', element: <Suspense fallback={<Spin />}><OfficePage preview /></Suspense> },
    ] : []),
    { path: '*', element: <Navigate to="/login" replace /> },
  ];
  const protect = (route: RouteObject): RouteObject => ({
    ...route,
    errorElement: <RouteFailure />,
    ...(route.children ? { children: route.children.map(protect) } : {}),
  } as RouteObject);
  return routes.map(protect);
}

export const router = createBrowserRouter(createAppRoutes());
