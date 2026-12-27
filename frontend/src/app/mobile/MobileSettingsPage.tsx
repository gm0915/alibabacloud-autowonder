import { useState } from 'react';
import { Select } from '@/shared/ui/AdaptiveSelect';
import { Input, Button, Empty } from 'antd';
import { Link, useNavigate, useSearchParams } from 'react-router-dom';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { NAV_SPACES, SETTINGS_SPACE, visibleSpaceItems, type NavEntry } from '../Sidebar';
import { useScheduledTaskCapability } from '@/features/scheduledTask/hooks';
import { isScheduledTaskCapabilityQueryReady } from '@/features/scheduledTask/ScheduledTaskCapabilityGate';
import { BRANDING_ADMIN_QUERY_KEY, getAdminBranding } from '@/features/platform/brandingApi';
import { getUnreadNotificationCount } from '@/features/notification/api';
import { AwStrokeIcon } from '@/shared/ui/AwStrokeIcon';
import { useLocale } from '@/shared/i18n/LocaleProvider';
import { useAppearance } from '@/shared/theme/AppearanceProvider';
import { UserMenu } from '@/shared/ui/UserMenu';
import { SettingsPage } from '@/features/settings/SettingsPage';
import { useDisplayMode } from '@/shared/layout/DisplayModeProvider';
import { useAuthStore } from '@/shared/auth/store';
import { MobileSettingsBack, SettingsEntries, type SettingsEntry } from '@/shared/ui/MobileSettingsMenu';

const languages = (['zh-CN', 'en-US'] as const).map((value) => ({
  value,
  label: new Intl.DisplayNames([value], { type: 'language' }).of(new Intl.Locale(value).language),
}));

function Preferences() {
  const { t } = useTranslation(['mobile', 'common', 'settings']);
  const { locale, setLocale } = useLocale();
  const { mode, scale, setMode, setScale } = useAppearance();
  const [language, languageChanged] = useState(locale);
  const [color, colorChanged] = useState(mode);
  const [font, fontChanged] = useState(scale);
  const navigate = useNavigate();
  const back = () => navigate('/settings');
  return (
    <>
      <MobileSettingsBack title={t('settings.preferences')} onBack={back} />
      <div className="ms-prefs">
        <label>
          {t('settings.language')}
          <Select
            aria-label={t('settings.language')}
            value={language}
            onChange={languageChanged}
            options={languages}
          />
        </label>
        <label>
          {t('common:appearance.color')}
          <Select
            aria-label={t('common:appearance.color')}
            value={color}
            onChange={colorChanged}
            options={(['light', 'dark', 'system'] as const).map((value) => ({
              value,
              label: t(`common:appearance.${value}`),
            }))}
          />
        </label>
        <label>
          {t('common:appearance.fontSize')}
          <Select
            aria-label={t('common:appearance.fontSize')}
            value={font}
            onChange={fontChanged}
            options={[
              { value: 'standard', label: t('common:appearance.fontStandard') },
              { value: 'large', label: t('common:appearance.fontLarge') },
              { value: 'xlarge', label: t('common:appearance.fontXLarge') },
            ]}
          />
        </label>
        <small>{t('common:appearance.scope')}</small>
        <div className="ms-pref-actions">
          <Button onClick={back}>{t('settings:cancel')}</Button>
          <Button
            type="primary"
            onClick={() => {
              setMode(color);
              setScale(font);
              if (language !== locale) setLocale(language);
              back();
            }}
          >
            {t('settings:save')}
          </Button>
        </div>
        <div className="ms-pref-actions">
          {t('common:account.menu')}
          <UserMenu />
        </div>
      </div>
    </>
  );
}

export function MobileSettingsPage() {
  const { t } = useTranslation([
    'mobile',
    'shell',
    'settings',
    'profile',
    'platform',
    'integration',
    'repo',
    'agent',
    'settingsCenter',
  ]);
  const ready = isScheduledTaskCapabilityQueryReady(useScheduledTaskCapability());
  const user = useAuthStore((s) => s.user);
  const level = useAuthStore((s) => s.accessLevel);
  const role =
    level === 'ADMIN'
      ? t('settingsCenter:shell.roleAdmin')
      : level === 'READ_WRITE'
        ? t('settingsCenter:shell.roleEditor')
        : level === 'READ_ONLY'
          ? t('settingsCenter:shell.roleViewer')
          : null;
  const workspace = useAuthStore((s) => s.currentWorkspace);
  const { data: unread } = useQuery({
    queryKey: ['notifications', 'unread-count'],
    queryFn: getUnreadNotificationCount,
    enabled: !!user,
  });
  const [search, setSearch] = useState('');
  const q = search.trim().toLocaleLowerCase();
  const { data: branding } = useQuery({
    queryKey: BRANDING_ADMIN_QUERY_KEY,
    queryFn: getAdminBranding,
    enabled: !!user && !!q,
    retry: false,
    staleTime: 60_000,
  });
  const name = user?.nickname || user?.username || t('settings.profile');
  const links = (items: NavEntry[]) =>
    items.map(({ key, labelKey, icon }) => ({ key, icon, label: t(labelKey, { ns: 'shell' }) }));
  const group = (id: NavEntry['groupLabelKey']) =>
    links(SETTINGS_SPACE.items.filter((item) => item.groupLabelKey === id));
  const groups: [string, SettingsEntry[]][] = [
    [
      t('settings.account'),
      [
        { key: '/notifications', label: t('settings.notifications'), icon: 'bell', count: unread },
        { key: '/workspaces', label: t('settings.workspaces'), icon: 'team', description: workspace?.name },
        { key: '/settings?section=preferences', label: t('settings.preferences'), icon: 'palette' },
      ],
    ],
    [t('shell:nav.groupWorkspace'), [...group('nav.groupWorkspace'), ...group('nav.groupCompliance')]],
    [
      t('shell:nav.groupDeliveryConfig'),
      [
        ...group('nav.groupDeliveryConfig'),
        {
          key: '/settings?section=system',
          label: t('shell:nav.settings'),
          icon: 'gear',
          description: t('settings.systemHint'),
        },
      ],
    ],
    [t('shell:nav.agentsGroup'), group('nav.agentsGroup')],
    [t('shell:nav.knowledge'), group('nav.knowledge')],
    [
      t('settings.platform'),
      [
        {
          key: '/workspaces/branding',
          label: t('shell:nav.platformSettings'),
          icon: 'sliders',
          description: t('settings.platformHint'),
        },
      ],
    ],
    [t('settings.delivery'), links(NAV_SPACES.flatMap((space) => visibleSpaceItems(space, ready)))],
    [
      t('settings.support'),
      [
        { key: '/help', label: t('settings.help'), icon: 'help' },
        { key: '/about', label: t('settings.about'), icon: 'compass' },
      ],
    ],
  ];
  // Search the same localized leaf titles that the destination menus expose.
  if (q) {
    const leaves: SettingsEntry[] = [];
    const index = (path: string, icon: string, labels: Record<string, string>) => {
      for (const [tab, label] of Object.entries(labels)) {
        leaves.push({ key: path + (path.includes('?') ? '&' : '?') + 'tab=' + tab, label, icon });
      }
    };
    index('/profile/settings', 'user', {
      basic: t('profile:basic.title'),
      im: t('profile:im.title'),
      federated: t('profile:federated.title'),
      mcp: t('profile:tabs.mcp'),
      password: t('profile:password.submit'),
      deactivate: t('profile:deactivation.title'),
    });
    index('/settings/members', 'team', {
      members: t('settings:membersTab'),
      roles: t('settings:rolesTab'),
      requests: t('settings:accessRequestsTab'),
    });
    index('/settings?section=system', 'gear', {
      AI: t('settings:aiTab'),
      NOTIFY: t('settings:notifyTab'),
      SYSTEM: t('settings:systemTab'),
    });
    index('/integrations', 'api', {
      workitem: t('integration:workitemTab'),
      channels: t('integration:channelsTab'),
    });
    index('/agents', 'robot', { list: t('agent:display.agents'), reviews: t('agent:display.reviews') });
    index('/repos', 'branch', { list: t('repo:hub.tabList'), map: t('repo:hub.tabMap') });
    index('/workspaces/branding', 'sliders', {
      branding: t('platform:brandingTab'),
      'feature-switches': t('platform:featureSwitchTab'),
      'platform-admin': t('platform:adminTab'),
    });
    if (branding?.canManage) {
      index('/workspaces/branding', 'sliders', {
        notification: t('platform:notificationTab'),
        'email-verification': t('platform:emailVerificationTab'),
        'user-management': t('platform:userTab'),
        'enterprise-sso': t('platform:ssoTab'),
      });
      const sso = '/workspaces/branding?tab=enterprise-sso&section=';
      leaves.push(
        { key: sso + 'idps', label: t('platform:ssoIdpSection'), icon: 'shield' },
        { key: sso + 'directories', label: t('platform:mobile.directories'), icon: 'team' },
        { key: sso + 'connections', label: t('platform:mobile.connections'), icon: 'link' },
      );
    }
    groups.push([t('settings.searchResults'), leaves]);
  }
  const matches = (value: string) => value.toLocaleLowerCase().includes(q);
  const sections = groups.map(([heading, items]) => {
    const filtered = items.filter(
      (item) => matches(heading) || matches(item.label) || matches(item.description || ''),
    );
    return filtered.length ? (
      <section key={heading} aria-label={heading}>
        <h2>{heading}</h2>
        <SettingsEntries items={filtered} />
      </section>
    ) : null;
  });
  const account = matches(name) || matches(t('settings.profile'));
  return (
    <div className="ms-menu aw-mobile-settings">
      <h1>{t('navigation.settings')}</h1>
      <Input
        type="search"
        allowClear
        value={search}
        onChange={(e) => setSearch(e.target.value)}
        prefix={<AwStrokeIcon name="search" size={17} />}
        aria-label={t('settings.search')}
        placeholder={t('settings.search')}
      />
      {account && (
        <Link className="ms-account" to="/profile/settings">
          <b>{Array.from(name)[0]}</b>
          <strong>
            {name} <small>{t('settings.profile')}</small>
            <small>
              {workspace?.name}
              {role && <span className="ms-workspace-label">{role}</span>}
            </small>
          </strong>
          <AwStrokeIcon name="chev-r" size={17} />
        </Link>
      )}
      {sections}
      {!account && !sections.some(Boolean) && <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} />}
    </div>
  );
}

export function AdaptiveSettingsPage() {
  const { isMobile } = useDisplayMode();
  const [params] = useSearchParams();
  const section = params.get('section');
  const system = section === 'system';
  const preferences = section === 'preferences';
  return (
    <>
      {isMobile && !system && (preferences ? <Preferences /> : <MobileSettingsPage />)}
      <div hidden={isMobile && !system}>
        <SettingsPage />
      </div>
    </>
  );
}
