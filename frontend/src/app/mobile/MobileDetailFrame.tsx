import { Modal } from 'antd';
import { useCallback, useContext, useLayoutEffect, useMemo, useRef, useState, type ReactNode, type RefObject } from 'react';
import { UNSAFE_DataRouterContext, useBeforeUnload, useBlocker, useLocation, useNavigate, useNavigationType } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { AwStrokeIcon } from '@/shared/ui/AwStrokeIcon';
import { MobileDetailContext, useDiscardLabels, type DetailSlots } from '@/shared/ui/MobileDetail';
import { useDisplayMode } from '@/shared/layout/DisplayModeProvider';
import { DisplayModeSwitch } from './MobileNavigation';
import './mobileDetail.css';

const screens = [
  { match: /^\/workitems\/\d+$/, titleKey: 'work', parent: 'workList', fallback: '/workitems' },
  { match: /^\/agents\/\d+$/, titleKey: 'agent', parent: 'agentList', fallback: '/agents' },
  { match: /^\/agents\/\d+\/edit$/, titleKey: 'editAgent', parent: 'cancel', fallback: '/agents' },
  { match: /^\/repos\/\d+$/, titleKey: 'repo', parent: 'repoList', fallback: '/repos' },
  { match: /^\/sdlcs\/\d+$/, titleKey: 'flow', parent: 'flowList', fallback: '/sdlcs' },
  { match: /^\/runtimes\/\d+$/, titleKey: 'runtime', parent: 'runtimeList', fallback: '/runtimes' },
  { match: /^\/scheduled-tasks\/\d+$/, titleKey: 'task', parent: 'taskList', fallback: '/scheduled-tasks' },
  { match: /^\/scheduled-tasks\/\d+\/edit$/, titleKey: 'editTask', parent: 'cancel', fallback: '/scheduled-tasks' },
  { match: /^\/scheduled-task-runs\/\d+$/, titleKey: 'run', parent: 'task', fallback: '/scheduled-tasks' },
] as const;

export function detailScreen(pathname: string) {
  return screens.find(item => item.match.test(pathname.replace(/\/$/, '')));
}

function NavigationGuard({ dirty }: Pick<DetailSlots, 'dirty'>) {
  const blocker = useBlocker(useCallback(() => dirty.size > 0, [dirty]));
  const labels = useDiscardLabels();
  useBeforeUnload(useCallback(event => {
    if (!dirty.size) return;
    event.preventDefault();
    event.returnValue = '';
  }, [dirty]));
  if (blocker.state !== 'blocked') return null;
  const { content, ...buttons } = labels;
  return <Modal {...buttons} open onCancel={blocker.reset} onOk={blocker.proceed}>{content}</Modal>;
}

type Visit = { key: string; path: string; from?: string; scroll: number };

/** Only go back to entries observed inside this workspace. A deep link uses the feature's fallback. */
function useSource(workspace: number | undefined) {
  const location = useLocation();
  const action = useNavigationType();
  const history = useMemo(() => new Map<string, Visit>(), [workspace]);
  const previous = useRef<Visit>();
  const last = previous.current && history.get(previous.current.key);
  const from = action === 'PUSH' ? last?.path : action === 'REPLACE' ? last?.from : undefined;
  const visit = history.get(location.key) ?? { key: location.key, path: location.pathname, from, scroll: 0 };
  useLayoutEffect(() => {
    history.set(visit.key, visit);
    if (history.size > 80) history.delete(history.keys().next().value!);
    previous.current = visit;
  }, [history, visit]);
  return visit;
}

// Remember the source scroll position per history entry, including full-page editing.
function useEntryScroll(ref: RefObject<HTMLElement>, visit: Visit) {
  const { isMobile } = useDisplayMode();
  const action = useNavigationType();
  useLayoutEffect(() => {
    const main = ref.current;
    if (!main || !isMobile) return;
    if (action === 'POP') main.scrollTop = visit.scroll;
    else if (action === 'PUSH' && detailScreen(visit.path)) main.scrollTop = 0;
    const remember = () => { visit.scroll = main.scrollTop; };
    main.addEventListener('scroll', remember, { passive: true });
    return () => main.removeEventListener('scroll', remember);
  }, [ref, visit, action, isMobile]);
}

export function MobileDetailFrame({ screen, workspace, header, children, scrollRef }: {
  scrollRef: RefObject<HTMLElement>;
  screen: ReturnType<typeof detailScreen>;
  workspace?: number;
  header: ReactNode;
  children: ReactNode;
}) {
  const { t } = useTranslation('mobile');
  const navigate = useNavigate();
  const dataRouter = useContext(UNSAFE_DataRouterContext);
  const visit = useSource(workspace);
  useEntryScroll(scrollRef, visit);
  const [top, setTop] = useState<HTMLDivElement | null>(null);
  const [dock, setDock] = useState<HTMLDivElement | null>(null);
  const [override, setHeader] = useState<Parameters<DetailSlots['setHeader']>[0]>(null);
  const [fallback, setFallback] = useState<string | null>(null);
  const dirty = useRef(new Set<symbol>()).current;
  const back = useCallback((to: string) => {
    if (visit.from) navigate(-1);
    else navigate(to, { replace: true });
  }, [navigate, visit.from]);
  const slots = useMemo(() => screen ? { top, dock, setHeader, setFallback, back, dirty } : null,
    [screen, top, dock, back, dirty]);
  const parent = screen && visit.from && screen.parent !== 'cancel' && visit.from !== screen.fallback
    ? detailScreen(visit.from)?.titleKey ?? 'back' : screen?.parent;
  const label = override?.backLabel ?? (parent ? t(`details.${parent}`) : '');
  const target = fallback ?? (screen?.parent === 'cancel' ? visit.path.replace(/\/edit\/?$/, '') : screen?.fallback);
  return <MobileDetailContext.Provider value={slots}>
    {screen ? <header className="aw-detail-bar">
      <button className="aw-detail-return" type="button" aria-label={label}
        onClick={override?.onBack ?? (() => back(target!))}>
        <AwStrokeIcon name="chev-l" size={21}/><span>{label}</span>
      </button>
      <div className="aw-detail-bar-title">{override?.title ?? t(`details.${screen.titleKey}`)}</div>
      <div className="aw-detail-bar-actions"><div className="aw-detail-top-slot" ref={setTop} /><DisplayModeSwitch /></div>
    </header> : header}
    {children}
    {screen && <div ref={setDock} role="group" aria-label={t('details.actions')} className="aw-detail-dock" />}
    {screen && dataRouter && <NavigationGuard dirty={dirty} />}
  </MobileDetailContext.Provider>;
}
