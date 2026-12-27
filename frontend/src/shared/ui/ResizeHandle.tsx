import { useTranslation } from 'react-i18next';
import { useCallback, useEffect, useRef, useState } from 'react';
import type { KeyboardEvent as ReactKeyboardEvent, PointerEvent as ReactPointerEvent } from 'react';

export type ResizeDirection = 'horizontal' | 'vertical';
export type ResizeAnchor = 'start' | 'end';

export interface ResizeHandleProps {
  /** horizontal = 左/右边缘拖宽度；vertical = 上/下边缘拖高度 */
  direction: ResizeDirection;
  /** start = 左缘/上缘（默认）；end = 右缘/下缘（向右/向下拖增大） */
  anchor?: ResizeAnchor;
  /** 当前尺寸（px） */
  value: number;
  /** 可选：实时测量当前尺寸，优先于可能滞后的 value */
  measureValue?: () => number;
  /** 可选：实时测量上限，优先于可能滞后的 max */
  measureMax?: () => number;
  min: number;
  max: number;
  onChange: (value: number) => void;
  /** 可选：双击手柄回调（如恢复自动模式）；不传则与现状一致 */
  onDoubleClick?: () => void;
  showIndicator?: boolean;
  'aria-label'?: string;
}

const clamp = (value: number, min: number, max: number) =>
  Math.min(Math.max(value, min), max);

export function ResizeHandle({
  direction,
  anchor = 'start',
  value,
  measureValue,
  measureMax,
  min,
  max,
  onChange,
  onDoubleClick,
  showIndicator = true,
  ...rest
}: ResizeHandleProps) {
  const { t } = useTranslation('shared');
  const [hovered, setHovered] = useState(false);
  const [dragging, setDragging] = useState(false);
  const [, setMeasureTick] = useState(0);
  const startRef = useRef<{ pointer: number; size: number; max: number } | null>(null);

  const horizontal = direction === 'horizontal';
  const anchorEnd = anchor === 'end';

  const refreshMeasurements = useCallback(() => setMeasureTick((tick) => tick + 1), []);

  useEffect(() => {
    let frame: number | null = null;
    if (typeof window !== 'undefined' && typeof window.requestAnimationFrame === 'function') {
      frame = window.requestAnimationFrame(refreshMeasurements);
    }
    window.addEventListener('resize', refreshMeasurements);
    return () => {
      if (frame != null) window.cancelAnimationFrame(frame);
      window.removeEventListener('resize', refreshMeasurements);
    };
  }, [refreshMeasurements]);

  const measuredValue = () => {
    const current = measureValue ? measureValue() : value;
    return Number.isFinite(current) && current > 0 ? current : value;
  };

  const measuredMax = () => {
    const current = measureMax ? measureMax() : max;
    return Number.isFinite(current) && current > 0 ? current : max;
  };

  const handlePointerDown = (event: ReactPointerEvent<HTMLDivElement>) => {
    event.preventDefault();
    startRef.current = {
      pointer: horizontal ? event.clientX : event.clientY,
      size: measuredValue(),
      max: measuredMax(),
    };
    event.currentTarget.setPointerCapture?.(event.pointerId);
    setDragging(true);
    document.body.style.userSelect = 'none';
  };

  const handlePointerMove = (event: ReactPointerEvent<HTMLDivElement>) => {
    const start = startRef.current;
    if (!start) return;
    const current = horizontal ? event.clientX : event.clientY;
    const delta = current - start.pointer;
    const next = anchorEnd ? start.size + delta : start.size - delta;
    onChange(clamp(Math.round(next), min, start.max));
  };

  const endDrag = () => {
    if (!startRef.current) return;
    startRef.current = null;
    setDragging(false);
    document.body.style.userSelect = '';
  };

  const handleKeyDown = (event: ReactKeyboardEvent<HTMLDivElement>) => {
    let increase = false;
    let decrease = false;
    if (horizontal) {
      if (anchorEnd) {
        increase = event.key === 'ArrowRight';
        decrease = event.key === 'ArrowLeft';
      } else {
        increase = event.key === 'ArrowLeft';
        decrease = event.key === 'ArrowRight';
      }
    } else if (anchorEnd) {
      increase = event.key === 'ArrowDown';
      decrease = event.key === 'ArrowUp';
    } else {
      increase = event.key === 'ArrowUp';
      decrease = event.key === 'ArrowDown';
    }
    if (!increase && !decrease) return;
    event.preventDefault();
    const base = Math.round(measuredValue());
    const limit = measuredMax();
    onChange(clamp(Math.round(base + (increase ? 10 : -10)), min, limit));
  };

  const ariaValueNow = Math.round(measuredValue());
  const ariaValueMax = Math.round(measuredMax());

  return (
    <div
      role="separator"
      tabIndex={0}
      aria-label={rest['aria-label'] ?? (horizontal ? t('resize.width') : t('resize.height'))}
      aria-orientation={horizontal ? 'vertical' : 'horizontal'}
      aria-valuemin={min}
      aria-valuemax={ariaValueMax}
      aria-valuenow={ariaValueNow}
      data-testid={horizontal ? 'resize-handle-horizontal' : 'resize-handle-vertical'}
      data-anchor={anchor}
      onFocus={refreshMeasurements}
      onKeyDown={handleKeyDown}
      onPointerDown={handlePointerDown}
      onPointerMove={handlePointerMove}
      onPointerUp={endDrag}
      onPointerCancel={endDrag}
      onDoubleClick={onDoubleClick}
      onPointerEnter={() => setHovered(true)}
      onPointerLeave={() => setHovered(false)}
      style={{
        position: 'absolute',
        ...(horizontal
          ? {
            top: 0,
            bottom: 0,
            width: 8,
            cursor: 'col-resize',
            ...(anchorEnd ? { right: 0 } : { left: 0 }),
          }
          : {
            left: 0,
            right: 0,
            height: 8,
            cursor: 'row-resize',
            ...(anchorEnd ? { bottom: 0 } : { top: 0 }),
          }),
        touchAction: 'none',
        zIndex: 10,
      }}
    >
      {showIndicator && (
        <div
          data-testid={horizontal ? 'resize-indicator-horizontal' : 'resize-indicator-vertical'}
          data-state={dragging ? 'dragging' : hovered ? 'hover' : 'default'}
          aria-hidden="true"
          style={{
            position: 'absolute',
            left: '50%',
            top: '50%',
            transform: 'translate(-50%, -50%)',
            width: horizontal ? 4 : 28,
            height: horizontal ? 28 : 4,
            borderRadius: 2,
            background: dragging ? 'var(--aw-accent-text)' : 'var(--aw-text-3)',
            opacity: dragging ? 0.95 : hovered ? 0.6 : 0,
            transition: 'opacity .15s ease, background-color .15s ease',
            pointerEvents: 'none',
          }}
        />
      )}
    </div>
  );
}
