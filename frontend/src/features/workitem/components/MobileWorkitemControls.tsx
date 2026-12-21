import { useLayoutEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Drawer } from 'antd';
import { AwStrokeIcon } from '@/shared/ui/AwStrokeIcon';
import type { WorkitemListScope } from '../listUrlState';

export function MobileWorkitemActions({ kanban, onToggle, onCreate }: {
  kanban: boolean;
  onToggle: () => void;
  onCreate: () => void;
}) {
  const { t } = useTranslation('workitem');
  return (
    <div className="aw-wi-actions">
      <button type="button" aria-label={t(kanban ? 'list.switchList' : 'list.switchBoard')} onClick={onToggle}>
        <AwStrokeIcon name={kanban ? 'table' : 'kanban'} size={18} />
      </button>
      <button type="button" aria-label={t('actions.new')} onClick={onCreate}>
        <span><AwStrokeIcon name="plus" size={16} />{t('list.mobileCreate')}</span>
      </button>
    </div>
  );
}

export function MobileWorkitemScopes({ scope, options, onChange }: {
  scope: WorkitemListScope;
  options: { value: WorkitemListScope; label: string }[];
  onChange: (value: WorkitemListScope) => void;
}) {
  const { t } = useTranslation('workitem');
  const [open, setOpen] = useState(false);
  const strip = useRef<HTMLDivElement>(null);
  const extra = scope === 'WATCHED' || scope === 'COMMENTED';
  const labels = {
    ALL: t('scope.all'),
    PENDING: t('scope.mobilePending'),
    CREATED: t('scope.mobileCreated'),
    ASSIGNED: t('scope.mobileAssigned'),
    WATCHED: t('scope.mobileWatched'),
    COMMENTED: t('scope.mobileCommented'),
  };

  useLayoutEffect(() => {
    strip.current?.querySelector<HTMLElement>('[aria-pressed=true]')?.scrollIntoView?.({ inline: 'nearest', block: 'nearest' });
  }, [scope, t]);

  return (
    <>
      <div ref={strip} role="group" aria-label={t('scope.label')} className="aw-wi-scopes">
        {options.slice(0, 4).map(({ value }) => (
          <button key={value} type="button" aria-pressed={scope === value} onClick={() => onChange(value)}>
            {labels[value]}
          </button>
        ))}
        <button type="button" aria-haspopup="dialog" aria-expanded={open} aria-pressed={extra} onClick={() => setOpen(true)}>
          {extra ? labels[scope] : t('scope.more')}<AwStrokeIcon name="chev-d" size={12} />
        </button>
      </div>
      <Drawer rootClassName="aw-wi-drawer" placement="bottom" title={t('scope.label')} height="auto" open={open} onClose={() => setOpen(false)}
        styles={{ body: { padding: '0 18px max(14px, env(safe-area-inset-bottom))' } }}>
        {options.map(({ value, label }) => (
          <button type="button" key={value} className="aw-wi-scope-option" aria-pressed={scope === value}
            onClick={() => { onChange(value); setOpen(false); }}>
            {label}{scope === value && <AwStrokeIcon name="check" size={18} />}
          </button>
        ))}
      </Drawer>
    </>
  );
}
