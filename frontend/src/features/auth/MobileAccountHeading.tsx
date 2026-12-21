import type { ReactNode } from 'react';
import { useNavigate } from 'react-router-dom';
import { useAuthStore } from '@/shared/auth/store';
import { useDisplayMode } from '@/shared/layout/DisplayModeProvider';
import { MobileSettingsBack } from '@/shared/ui/MobileSettingsMenu';

// Several account routes can also be opened before a workspace has been selected.
export function MobileAccountHeading({ title, fallback, children }: {
  title: string;
  fallback: ReactNode;
  children?: ReactNode;
}) {
  const { isMobile } = useDisplayMode();
  const hasWorkspace = useAuthStore(s => Boolean(s.currentWorkspace && s.accessToken));
  if (!isMobile || !hasWorkspace) return <>{fallback}</>;
  return <><WorkspaceBack title={title} />{children}</>;
}

function WorkspaceBack({ title }: { title: string }) {
  const navigate = useNavigate();
  return <MobileSettingsBack title={title} onBack={() => navigate('/settings')} />;
}
