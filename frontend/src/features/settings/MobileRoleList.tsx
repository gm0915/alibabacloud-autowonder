import { useTranslation } from 'react-i18next';
import { formatNumber } from '@/shared/i18n/format';
import { MobileSettingsBack } from '@/shared/ui/MobileSettingsMenu';
import { AwStrokeIcon } from '@/shared/ui/AwStrokeIcon';
import type { WorkspaceRoleVO } from './api';
import { workspaceRoleLabel } from './roles';

export function MobileRoleList({
  roles,
  isAdmin,
  onBack,
  onInfo,
  onOpen,
  summary,
}: {
  roles: WorkspaceRoleVO[];
  isAdmin: boolean;
  onBack?: () => void;
  onInfo: () => void;
  onOpen: (role: WorkspaceRoleVO | null) => void;
  summary: (role: WorkspaceRoleVO) => string;
}) {
  const { t } = useTranslation('settings');
  return (
    <div className="aw-mobile-roles">
      <div className="aw-mobile-role-head">
        {onBack ? <MobileSettingsBack title={t('rolesTab')} onBack={onBack} /> : <h1>{t('rolesTab')}</h1>}
        <button type="button" aria-label={t('mobileRole.info')} onClick={onInfo}>
          <AwStrokeIcon name="info" size={18} />
        </button>
        {isAdmin && (
          <button type="button" className="aw-mobile-role-primary" onClick={() => onOpen(null)}>
            <AwStrokeIcon name="plus" />
            {t('createRole')}
          </button>
        )}
      </div>
      {[true, false].map((builtIn) => {
        const items = roles.filter((role) => role.builtIn === builtIn);
        return (
          <section key={String(builtIn)}>
            <h2>
              {builtIn ? t('mobileRole.builtInGroup') : t('mobileRole.customGroup')}
              <small>{formatNumber(items.length)}</small>
            </h2>
            <div className="aw-mobile-role-group">
              {!items.length && <p>{t('mobileRole.empty')}</p>}
              {items.map((role) => (
                <button type="button" key={role.id} className="aw-mobile-role-row" onClick={() => onOpen(role)}>
                  <span
                    className={
                      role.administrator
                        ? 'aw-role-mark is-admin'
                        : builtIn
                          ? 'aw-role-mark'
                          : 'aw-role-mark is-custom'
                    }
                  >
                    <AwStrokeIcon name={role.administrator ? 'crown' : builtIn ? 'shield' : 'user'} size={18} />
                  </span>
                  <span className="aw-role-text">
                    <strong>{workspaceRoleLabel(role)}</strong>
                    <small>
                      {t('roleFooterMembers', {
                        count: role.memberCount,
                        formatted: formatNumber(role.memberCount),
                      })}
                    </small>
                  </span>
                  <span
                    className="aw-mobile-role-badge"
                    data-kind={role.administrator ? 'admin' : builtIn ? 'built-in' : 'custom'}
                  >
                    {summary(role)}
                  </span>
                  <AwStrokeIcon name="chev-r" size={15} />
                </button>
              ))}
            </div>
          </section>
        );
      })}
    </div>
  );
}
