import { useLayoutEffect, useRef, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { RightOutlined } from '@ant-design/icons';
import './mobileWorkbench.css';

export const modules = ['queue', 'following', 'running', 'activity'] as const;
export type WorkbenchModule = typeof modules[number];

export function WorkbenchTabs({ active, totals, onChange }: {
  active: WorkbenchModule;
  totals: Record<WorkbenchModule, number>;
  onChange: (next: WorkbenchModule) => void;
}) {
  const { t } = useTranslation('workbench');
  const labels = {
    queue: t('mobile.queue'),
    following: t('following.title'),
    running: t('mobile.running'),
    activity: t('mobile.activity'),
  };
  const list = useRef<HTMLDivElement>(null);

  // Bring the selected label into view on narrow screens, without scrolling the page.
  useLayoutEffect(() => {
    const strip = list.current;
    const tab = strip?.querySelector<HTMLElement>('[aria-selected=true]');
    if (!strip || !tab) return;
    const bounds = strip.getBoundingClientRect();
    const rect = tab.getBoundingClientRect();
    if (rect.left < bounds.left) strip.scrollLeft += rect.left - bounds.left;
    if (rect.right > bounds.right) strip.scrollLeft += rect.right - bounds.right;
  }, [active, t]);

  return (
    <div ref={list} className="aw-wb-tabs" role="tablist" aria-label={t('title')}>
      {modules.map((key, index) => (
        <button
          key={key}
          type="button"
          id={`aw-wb-tab-${key}`}
          role="tab"
          aria-selected={active === key}
          aria-controls={`aw-wb-panel-${key}`}
          tabIndex={active === key ? 0 : -1}
          onClick={() => onChange(key)}
          onKeyDown={(event) => {
            const last = modules.length - 1;
            let next: number;
            switch (event.key) {
              case 'ArrowLeft': next = index === 0 ? last : index - 1; break;
              case 'ArrowRight': next = index === last ? 0 : index + 1; break;
              case 'Home': next = 0; break;
              case 'End': next = last; break;
              default: return;
            }
            event.preventDefault();
            onChange(modules[next]);
            list.current?.querySelectorAll('button')[next]?.focus();
          }}
        >
          {labels[key]}
          <small>{totals[key]}</small>
        </button>
      ))}
    </div>
  );
}

export function MobileRow({ title, to, label, meta, time, action, tone, testId, onOpen }: {
  title: string;
  to: string;
  label: ReactNode;
  meta?: string | null;
  time: string;
  action?: string;
  tone?: 'decision' | 'assigned' | 'review' | 'alert' | 'running';
  testId?: string;
  onOpen?: () => void;
}) {
  const { t } = useTranslation('workbench');
  return (
    <li className="aw-wb-row" data-testid={testId}>
      <div className="aw-wb-row-text">
        <Link to={to} onClick={onOpen} aria-label={action ? t('mobile.openAction', { title, action }) : undefined}>
          <span className="aw-wb-row-title">{title}</span>
        </Link>
        <div className="aw-wb-row-meta">
          <div className="aw-wb-row-label" data-tone={tone}>{label}</div>
          {meta && <span className="aw-wb-row-source">{meta}</span>}
          {time && <time>{time}</time>}
        </div>
      </div>
      <span className="aw-wb-row-end" aria-hidden>{action ?? <RightOutlined />}</span>
    </li>
  );
}
