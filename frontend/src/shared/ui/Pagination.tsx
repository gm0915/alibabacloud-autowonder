import { Drawer, Input, Modal, Pagination as AntPagination, type InputRef, type PaginationProps } from 'antd';
import { AwStrokeIcon } from './AwStrokeIcon';
import { LeftOutlined, RightOutlined } from '@ant-design/icons';
import { useRef, useState, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { useDisplayMode } from '@/shared/layout/DisplayModeProvider';

type PagerProps = PaginationProps & { summary?: ReactNode; unknownTotal?: boolean };

function PageScrubber({ current, pages, disabled, change }: {
  current: number;
  pages: number;
  disabled: boolean;
  change: (page: number) => void;
}) {
  const { t } = useTranslation('shared');
  const drag = useRef<{ id: number; start: number; target?: number } | null>(null);
  const input = useRef<InputRef>(null);
  const suppressClick = useRef(false);
  const [preview, setPreview] = useState<number>();
  const [draft, setDraft] = useState<string>();
  const shown = preview ?? current;
  const valid = draft !== undefined && /^\d+$/.test(draft) && Number(draft) >= 1 && Number(draft) <= pages;
  const submit = () => {
    if (!valid) return;
    setDraft(undefined);
    change(Number(draft));
  };
  const cancel = () => {
    drag.current = null;
    setPreview(undefined);
  };
  return <>
    <button type="button" className="aw-scrubber" data-page={current} data-pages={pages}
      aria-label={t('table.jumpLabel', { current: shown, pages })} disabled={disabled || pages <= 1}
      onPointerDown={event => {
        if (!event.isPrimary || event.button !== 0) return;
        suppressClick.current = false;
        event.currentTarget.setPointerCapture(event.pointerId);
        drag.current = { id: event.pointerId, start: event.clientX };
      }}
      onPointerMove={event => {
        const active = drag.current;
        if (!active || event.pointerId !== active.id) return;
        if (!active.target && Math.abs(event.clientX - active.start) < 4) return;
        const { left, width } = event.currentTarget.getBoundingClientRect();
        const fraction = Math.max(0, Math.min(1, (event.clientX - left) / width));
        active.target = 1 + Math.round(fraction * (pages - 1));
        setPreview(active.target);
      }}
      onPointerCancel={cancel} onLostPointerCapture={cancel}
      onPointerUp={event => {
        if (event.pointerId !== drag.current?.id) return;
        const { target } = drag.current;
        cancel();
        if (target) {
          suppressClick.current = true;
          change(target);
        }
      }}
      onClick={event => {
        if (event.detail && suppressClick.current) return;
        setDraft(String(current));
      }}>
      <span style={{ background: `linear-gradient(to right,var(--aw-primary-weak) ${100 * shown / pages}%,var(--aw-primary-faint) 0)` }}>
        <b>{shown}</b>{t('table.pageSuffix', { pages })}
      </span>
    </button>
    <Modal open={draft !== undefined} title={t('table.jumpTitle', { pages })} width={320}
      okText={t('table.jump')} okButtonProps={{ disabled: !valid }} onOk={submit} onCancel={() => setDraft(undefined)}
      destroyOnHidden afterOpenChange={open => { if (open) input.current?.select(); }}>
      <Input ref={input} id="aw-page-number" aria-label={t('table.jumpTitle', { pages })}
        inputMode="numeric" value={draft ?? ''} aria-invalid={!valid}
        onChange={e => setDraft(e.target.value)} onPressEnter={event => {
          // Closing the dialog restores button focus before the native Enter click.
          event.preventDefault();
          submit();
        }} />
    </Modal>
  </>;
}

export function Pagination({ summary, unknownTotal, ...props }: PagerProps) {
  const { isMobile } = useDisplayMode();
  const { t } = useTranslation('shared');
  const [choosingSize, setChoosingSize] = useState(false);
  if (!isMobile) return <>{summary}<AntPagination {...props} /></>;
  const { total = 0, pageSize = 10, disabled = false, showSizeChanger = total > 50 } = props;
  const pages = Math.max(1, Math.ceil(total / pageSize));
  const current = unknownTotal ? props.current ?? 1 : Math.min(pages, Math.max(1, props.current ?? 1));
  if (!total && !unknownTotal) return <>{summary}</>;
  if (props.hideOnSinglePage && pages === 1) return null;
  const change = (page: number) => {
    if (!disabled && page !== current && page >= 1 && page <= pages) props.onChange?.(page, pageSize);
  };
  const sizes = [...new Set([...(props.pageSizeOptions ?? [10, 20, 50, 100]).map(Number), pageSize])].sort((a,b) => a - b);
  const prev = disabled || current === 1;
  const next = disabled || current >= pages;
  return <div role="group" aria-label={t('table.pagination')} className="aw-mobile-pager">
    {!unknownTotal && <span className="aw-count">{summary ?? props.showTotal?.(total, [(current-1)*pageSize+1, Math.min(current*pageSize,total)]) ?? t('table.total', { count: total })}</span>}
    {showSizeChanger && <>
      <button type="button" className="aw-size aw-size-picker" aria-label={t('table.sizeLabel')} value={pageSize}
        aria-haspopup="dialog" aria-expanded={choosingSize} disabled={disabled} onClick={() => setChoosingSize(true)}>
        {t('table.perPage', {size: pageSize})}<AwStrokeIcon name="chev-d" size={14}/>
      </button>
      <Drawer rootClassName="aw-size-drawer" title={t('table.sizeLabel')} placement="bottom" height="auto"
        open={choosingSize} onClose={() => setChoosingSize(false)}>
        {sizes.map(size => <button type="button" key={size} value={size} aria-pressed={size===pageSize}
          onClick={() => {
            setChoosingSize(false);
            if (size===pageSize || disabled) return;
            props.onShowSizeChange?.(1,size);
            props.onChange?.(1,size);
          }}>
          {t('table.perPage',{size})}{size===pageSize && <AwStrokeIcon name="check" size={18}/>}
        </button>)}
      </Drawer>
    </>}
    <button type="button" className="aw-prev" aria-label={t('table.previous')} disabled={prev} aria-disabled={prev} onClick={() => change(current-1)}><LeftOutlined /></button>
    {unknownTotal ? <span className="aw-page-index" aria-live="polite">{current}</span> :
      <PageScrubber current={current} pages={pages} disabled={disabled} change={change} />}
    <button type="button" className="aw-next" aria-label={t('table.next')} disabled={next} aria-disabled={next} onClick={() => change(current+1)}><RightOutlined /></button>
  </div>;
}
