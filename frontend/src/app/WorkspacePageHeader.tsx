import { ChiefOfStaff } from '@/features/chiefOfStaff/ChiefOfStaff';
import { LanguageSwitch } from '@/shared/i18n/LanguageSwitch';
import { AppearanceSwitch } from '@/shared/theme/AppearanceProvider';
import { HelpCenterLink } from '@/shared/ui/HelpCenterLink';
import { NotificationBell } from '@/shared/ui/NotificationBell';
import { PageHeader } from '@/shared/ui/PageHeader';
import { UserMenu } from '@/shared/ui/UserMenu';
import { useAuthStore } from '@/shared/auth/store';
import { ChiefEntryButton } from './ChiefEntryButton';
import { McpSkillEntryButton } from './McpSkillEntryButton';

export function WorkspacePageHeader() {
  const user = useAuthStore((s) => s.user);
  return <>
    <PageHeader brandTo="/workspaces" actions={<>
      <ChiefEntryButton standalone />
      {user && <McpSkillEntryButton />}
      <HelpCenterLink />
      <LanguageSwitch />
      <AppearanceSwitch />
      <NotificationBell />
      <UserMenu />
    </>} />
    <ChiefOfStaff hideLauncher />
  </>;
}
