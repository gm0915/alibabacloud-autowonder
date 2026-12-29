import { useTranslation } from 'react-i18next';
import { ChiefOfStaff } from '@/features/chiefOfStaff/ChiefOfStaff';
import { LanguageSwitch } from '@/shared/i18n/LanguageSwitch';
import { PlatformBrand } from '@/shared/ui/PlatformBrand';
import { useCallback, useEffect, useRef, useState, useSyncExternalStore } from 'react';
import { Dropdown, Typography, Button, message } from 'antd';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { CheckOutlined, LoadingOutlined } from '@ant-design/icons';
import { AwStrokeIcon } from '@/shared/ui/AwStrokeIcon';
import { matchPath, Outlet, useNavigate, useLocation } from 'react-router-dom';
import { AppearanceSwitch } from '@/shared/theme/AppearanceProvider';
import { EllipsisText } from '@/shared/ui/EllipsisText';
import { resolveSelectedSpaceKey, Sidebar, SETTINGS_SPACE, NAV_SPACES } from './Sidebar';
import { NotificationBell } from '@/shared/ui/NotificationBell';
import { NotificationReminderHost } from '@/features/notification/NotificationReminderHost';
import { PageHeader } from '@/shared/ui/PageHeader';
import { UserMenu } from '@/shared/ui/UserMenu';
import { HelpCenterLink } from '@/shared/ui/HelpCenterLink';
import { ChiefEntryButton } from './ChiefEntryButton';
import { McpSkillEntryButton } from './McpSkillEntryButton';
import { WorkspaceGuideHost } from '@/features/workspaceGuide/WorkspaceGuideHost';
import { useAuthStore } from '@/shared/auth/store';
import { refreshCurrentMembership } from '@/shared/auth/refreshCurrentMembership';
import { myWorkspacesQueryKey } from '@/features/auth/api';
import { apiClient } from '@/shared/api/client';
import type { WorkspaceInfo, SwitchWorkspaceResponse } from '@/shared/types/common';
import { ApiError } from '@/shared/types/common';
import { refreshTenantScopedQueries } from '@/features/workitem/queryCache';
import { useDisplayMode } from '@/shared/layout/DisplayModeProvider';
import { isChiefRoute } from '@/shared/layout/chiefRoute';
import { DisplayModeSwitch, MobileNavigation } from './mobile/MobileNavigation';
import './mobile/mobile.css';
import { detailScreen, MobileDetailFrame } from './mobile/MobileDetailFrame';

const { Text } = Typography;

const SIDEBAR_COLLAPSED_KEY = 'autowonder.sidebar.collapsed';

/** ≤1080 轨道强制收起为图标轨道（56）；设置面板仍在设置时内联，更窄再由 Sidebar 切浮层。 */
const COMPACT_NAV_QUERY = '(max-width: 1080px)';

function subscribeCompactNav(callback: () => void) {
  if (typeof window.matchMedia !== 'function') {
    return () => {};
  }
  const query = window.matchMedia(COMPACT_NAV_QUERY);
  query.addEventListener('change', callback);
  return () => query.removeEventListener('change', callback);
}

function getCompactNavSnapshot() {
  return typeof window.matchMedia === 'function' && window.matchMedia(COMPACT_NAV_QUERY).matches;
}

function useCompactNav() {
  return useSyncExternalStore(subscribeCompactNav, getCompactNavSnapshot, () => false);
}

const DESIGN_ROUTE = /^\/workitems\/[1-9]\d*\/design\/?$/;
// 原型 05 工单详情 / 12 定时任务运行详情 / 43 个人工作台 / 14 SDLC 详情自带整页画布（内部按块分块）；
// 数据洞察由多个自带边框的 panel 组成，外层不再套全局页框（2026-11-21 用户要求去掉最外层框）。
const FRAMELESS_ROUTES = [
  /^\/workitems\/[1-9]\d*\/?$/, DESIGN_ROUTE, /^\/scheduled-task-runs\/[1-9]\d*\/?$/, /^\/scheduled-tasks\/[1-9]\d*\/?$/,
  /^\/workbench\/?$/, /^\/sdlcs\/[1-9]\d*\/?$/, /^\/insights\/?$/, /^\/profile\/settings\/?$/,
  // 设置中心自带二级导航与画布，外层不再套 .aw-content-frame。
  /^\/settings(?:\/|$)/,
  /^\/agents\/?$/, /^\/agents\/new\/?$/, /^\/agents\/reviews\/?$/,
  /^\/executors\/?$/, /^\/squads\/?$/, /^\/repos\/?$/, /^\/memories\/?$/, /^\/skills\/?$/,
  /^\/sdlcs\/?$/, /^\/sdlcs\/generate\/?$/,
  /^\/status-templates\/?$/, /^\/integrations\/?$/, /^\/audit-logs\/?$/,
];

function readCollapsedPref(): boolean {
  try {
    // 34j：默认展开轨道；仅显式收起过（'1'）才保持收起。
    return localStorage.getItem(SIDEBAR_COLLAPSED_KEY) === '1';
  } catch {
    return false;
  }
}

function writeCollapsedPref(collapsed: boolean) {
  try {
    localStorage.setItem(SIDEBAR_COLLAPSED_KEY, collapsed ? '1' : '0');
  } catch {
    /* ignore */
  }
}

export function getWorkspaceDeepLinkId(search: string): number | null {
  const value = new URLSearchParams(search).get('workspaceId');
  if (!value || !/^\d+$/.test(value)) {
    return null;
  }
  const id = Number(value);
  return Number.isSafeInteger(id) && id > 0 ? id : null;
}

export function AppLayout({ helpCenter = false }: { helpCenter?: boolean }) {
  const { t } = useTranslation(['common','mobile']);
  const { isMobile } = useDisplayMode();
  const navigate = useNavigate();
  const location = useLocation();
  const flatSettingsPage = isMobile && [
    ...SETTINGS_SPACE.items, ...NAV_SPACES.flatMap(space => space.items),
  ].some(item => item.key === location.pathname)
    && !['/workitems','/workbench','/agents','/repos','/integrations','/audit-logs'].includes(location.pathname)
    && !location.pathname.startsWith('/settings/');
  const queryClient = useQueryClient();
  const user = useAuthStore((s) => s.user);
  const currentWorkspace = useAuthStore((s) => s.currentWorkspace);
  const setWorkspaceSession = useAuthStore((s) => s.setWorkspaceSession);
  const contentRef = useRef<HTMLElement>(null);
  const detail = isMobile && !helpCenter ? detailScreen(location.pathname) : undefined;
  const showMobileNavigation = isMobile && !detail && (!helpCenter || Boolean(user && currentWorkspace));

  const designWorkbench = DESIGN_ROUTE.test(location.pathname);
  const [navigationCollapsed, setCollapsed] = useState<boolean>(readCollapsedPref);
  const [designNavigationCollapsed, setDesignNavigationCollapsed] = useState(true);
  const collapsed = designWorkbench ? designNavigationCollapsed : navigationCollapsed;
  // 设置空间访次内的人工临时展开；不持久化，离开设置即重置，避免「看过一次设置」变成偏好。
  const [settingsRailExpanded, setSettingsRailExpanded] = useState(false);
  const compactNav = useCompactNav();
  const settingsActive = resolveSelectedSpaceKey(location.pathname) === 'settings';
  const effectiveCollapsed = compactNav || (settingsActive ? !settingsRailExpanded : collapsed);
  // 品牌行不跟随设置场景的自动收起：面板打开时导航仍有 256 / 384 宽，只有纯图标 56 才折叠。
  const brandCollapsed = compactNav || (effectiveCollapsed && !settingsActive);

  useEffect(() => { if (designWorkbench) setDesignNavigationCollapsed(true); }, [designWorkbench]);

  // 离开设置空间时清除本次访次的临时展开；只重置 T，不用 effect 回写 collapsed，首帧即为派生值。
  useEffect(() => {
    if (!settingsActive) {
      setSettingsRailExpanded(false);
    }
  }, [settingsActive]);

  useEffect(() => {
    if (helpCenter) return;
    const refresh = () => {
      void refreshCurrentMembership();
    };
    refresh();
    window.addEventListener('focus', refresh);
    return () => window.removeEventListener('focus', refresh);
  }, [helpCenter]);

  const { data: workspaces } = useQuery({
    queryKey: myWorkspacesQueryKey(user?.id ?? null),
    enabled: !helpCenter,
    queryFn: async () => {
      const resp = await apiClient.get<WorkspaceInfo[]>('/api/workspaces/mine');
      return resp.data;
    },
  });
  const [switchingWorkspaceId, setSwitchingWorkspaceId] = useState<number | null>(null);
  const switchingRef = useRef<number | null>(null);

  const handleWorkspaceSwitch = useCallback(async (workspace: WorkspaceInfo) => {
    if (workspace.id === currentWorkspace?.id || switchingRef.current === workspace.id) return;
    switchingRef.current = workspace.id;
    setSwitchingWorkspaceId(workspace.id);
    try {
      const resp = await apiClient.post<SwitchWorkspaceResponse>(`/api/workspaces/${workspace.id}/switch`);
      // Unmount the old instance poller before refreshing queries with the new workspace token.
      if (matchPath('/runtimes/:id', location.pathname)) {
        navigate('/runtimes', { replace: true, flushSync: true });
      }
      setWorkspaceSession(resp.data.accessToken, workspace, resp.data.accessLevel);
      await refreshTenantScopedQueries(queryClient);
      message.success(t('workspace.switched', { name: workspace.name }));
    } catch (e) {
      message.error(e instanceof ApiError ? e.message : t('workspace.switchFailed'));
    } finally {
      switchingRef.current = null;
      setSwitchingWorkspaceId(null);
    }
  }, [currentWorkspace?.id, location.pathname, navigate, setWorkspaceSession, queryClient, t]);

  useEffect(() => {
    if (helpCenter) return;
    const targetWorkspaceId = getWorkspaceDeepLinkId(location.search);
    if (!targetWorkspaceId) {
      return;
    }
    // workspaceId 声明页面归属的空间，留在地址栏里供复制分享；只随地址变化处理一次，
    // 不订阅当前空间：用户随后手动切到别的空间时，不应被链接拉回。
    if (useAuthStore.getState().currentWorkspace?.id === targetWorkspaceId) {
      return;
    }
    let cancelled = false;
    async function switchToLinkedWorkspace() {
      try {
        const workspacesResp = await apiClient.get<WorkspaceInfo[]>('/api/workspaces/mine');
        if (cancelled) {
          return;
        }
        const targetWorkspace = workspacesResp.data.find((workspace) => workspace.id === targetWorkspaceId);
        if (!targetWorkspace) {
          message.error(t('workspace.notMember'));
          return;
        }
        const switchResp = await apiClient.post<SwitchWorkspaceResponse>(`/api/workspaces/${targetWorkspaceId}/switch`);
        if (cancelled) {
          return;
        }
        setWorkspaceSession(switchResp.data.accessToken, targetWorkspace, switchResp.data.accessLevel);
        await refreshTenantScopedQueries(queryClient);
      } catch {
        if (!cancelled) {
          message.error(t('workspace.linkedSwitchFailed'));
        }
      }
    }
    void switchToLinkedWorkspace();
    return () => {
      cancelled = true;
    };
  }, [
    t,
    helpCenter,
    location.pathname,
    location.search,
    queryClient,
    setWorkspaceSession,
  ]);

  const toggleCollapsed = () => {
    if (designWorkbench) {
      setDesignNavigationCollapsed((previous) => !previous);
      return;
    }
    setCollapsed((prev) => {
      const next = !prev;
      writeCollapsedPref(next);
      return next;
    });
  };

  // 设置内的收起 / 展开键是人工动作：翻转访次展开，同时写入人工偏好，离开设置不会被收回。
  const toggleSettingsRail = () => {
    const nextExpanded = !settingsRailExpanded;
    setSettingsRailExpanded(nextExpanded);
    setCollapsed(!nextExpanded);
    writeCollapsedPref(!nextExpanded);
  };

  const siderClassName = ['aw-sider', effectiveCollapsed ? 'collapsed' : ''].filter(Boolean).join(' ');

  const workspaceMenuItems = [
    ...(workspaces || []).map((workspace) => ({
      key: `workspace-${workspace.id}`,
      label: (
        <EllipsisText tooltip={workspace.name}>
          {workspace.name}
        </EllipsisText>
      ),
      icon: workspace.id === currentWorkspace?.id
        ? (workspace.id === switchingWorkspaceId ? <LoadingOutlined /> : <CheckOutlined style={{ color: 'var(--aw-accent-text)' }} />)
        : (workspace.id === switchingWorkspaceId ? <LoadingOutlined /> : undefined),
      disabled: workspace.id === switchingWorkspaceId,
      onClick: () => { void handleWorkspaceSwitch(workspace); },
    })),
    { type: 'divider' as const },
    { key: 'manage-workspaces', label: t('workspace.manage'), onClick: () => navigate('/workspaces') },
  ];

  const workspaceName = currentWorkspace?.name || t('workspace.unselected');
  const frameless = helpCenter || isChiefRoute(location.pathname) || FRAMELESS_ROUTES.some((pattern) => pattern.test(location.pathname));

  return (
    <div className={`${helpCenter ? 'aw-shell help-layout' : 'aw-shell'}${showMobileNavigation ? ' aw-shell-has-mobile-nav' : ''}`}>
      {!helpCenter && !isMobile && (
        <aside className={siderClassName}>
          <div className="aw-brand">
            <PlatformBrand to="/workbench" collapsed={brandCollapsed} />
          </div>

          <Sidebar
            collapsed={effectiveCollapsed}
            onToggleCollapsed={settingsActive ? toggleSettingsRail : toggleCollapsed}
            workspaceSwitcher={(
              <Dropdown menu={{ items: workspaceMenuItems }} trigger={['click']} placement="bottomLeft"
                overlayClassName="aw-workspace-menu" overlayStyle={{ width: 196, minWidth: 196, maxWidth: 196 }}>
                <button type="button" className="aw-ws-switch" title={effectiveCollapsed ? workspaceName : undefined}>
                  <span className="aw-initial-mark" aria-hidden="true">{workspaceName[0]}</span>
                  <span className="aw-ws-name">
                    <EllipsisText tooltip={workspaceName} style={{ fontSize: 'var(--aw-fs-table)', color: 'var(--aw-text-2)' }}>
                      {workspaceName}
                    </EllipsisText>
                  </span>
                  <AwStrokeIcon name="chev-d" size={12} className="aw-ws-caret" />
                </button>
              </Dropdown>
            )}
          />
        </aside>
      )}

      <div className={detail ? 'aw-main aw-detail-screen' : 'aw-main'}>
        <MobileDetailFrame screen={detail} workspace={currentWorkspace?.id} scrollRef={contentRef} header={
          <PageHeader actions={isMobile ? <>
              {user && <McpSkillEntryButton />}
              {(!helpCenter || user) && <NotificationBell fetchUnread={!helpCenter} />}
              {helpCenter && !user && <Button href="/login">{t('account.login')}</Button>}
              <DisplayModeSwitch />
            </> : <>
              {user && (helpCenter || currentWorkspace) && <ChiefEntryButton standalone={helpCenter} />}
              {user && <McpSkillEntryButton />}
              {!helpCenter && <HelpCenterLink />}
              <LanguageSwitch />
              <AppearanceSwitch />
              {(!helpCenter || user) && <NotificationBell fetchUnread={!helpCenter} />}
              {helpCenter && !user ? <Button href="/login">{t('account.login')}</Button> : <UserMenu />}
            </>}>
            {flatSettingsPage && <button type="button" className="ms-home-back" aria-label={t('mobile:navigation.settings')} onClick={() => navigate('/settings')}>
              <AwStrokeIcon name="chev-l" size={20}/>
            </button>}
            {!helpCenter && isMobile && (
              <Dropdown menu={{ items: workspaceMenuItems }} trigger={['click']} placement="bottomLeft" overlayClassName="aw-workspace-menu">
                <button type="button" className="aw-mobile-workspace" aria-label={workspaceName}>
                  <span className="aw-initial-mark" aria-hidden="true">{workspaceName[0]}</span>
                  <span className="aw-mobile-workspace-name">{workspaceName}</span>
                  <AwStrokeIcon name="chev-d" size={12} />
                </button>
              </Dropdown>
            )}
            {helpCenter && (
              <div style={{ display: 'flex', alignItems: 'center', gap: 8, minWidth: 0, flex: 1, overflow: 'hidden' }}>
                <PlatformBrand to="/workitems" />
                <Text className="help-header-label" type="secondary" style={{ marginLeft: 12 }}>{t('navigation.help')}</Text>
              </div>
            )}
          </PageHeader>}>
          {user && <ChiefOfStaff hideLauncher={helpCenter} />}
          {!helpCenter && user && currentWorkspace && <WorkspaceGuideHost />}
          <main
            ref={contentRef}
            hidden={isChiefRoute(location.pathname)}
            className={helpCenter ? 'aw-content help-content' : designWorkbench ? 'aw-content aw-design-content' : 'aw-content'}
            style={helpCenter ? { padding: 0, overflow: isMobile ? 'visible' : 'hidden' } : undefined}
          >
            <section
              className={frameless ? 'aw-content-unframed' : 'aw-content-frame'}
              aria-label={frameless ? undefined : t('navigation.content')}
            ><Outlet /></section>
          </main>
        </MobileDetailFrame>
      </div>
      {showMobileNavigation && <MobileNavigation />}
      {/* 已登录且有当前空间时挂唯一提醒宿主；身份变化由宿主自行重建隔离状态。 */}
      {!helpCenter && user && currentWorkspace && <NotificationReminderHost />}
    </div>
  );
}
