import { useState, type ReactNode } from 'react';
import { Button, Drawer } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { AwStrokeIcon } from '@/shared/ui/AwStrokeIcon';

const dateFormat = 'YYYY-MM-DD';
type Dates = [Dayjs, Dayjs];

export function MobileRange({
  value,
  end,
  onChange,
  title,
  maxDays = 181,
  earliest = dayjs().subtract(180, 'day'),
}: {
  value: Dates;
  end: Dayjs;
  onChange: (dates: Dates) => void;
  title: string;
  maxDays?: number;
  earliest?: Dayjs | null;
}) {
  const { t } = useTranslation('insights');
  const [draft, setDraft] = useState<string[]>();
  const anchor = end.isAfter(dayjs(), 'day') ? dayjs() : end;
  const min = earliest?.format(dateFormat);
  const max = dayjs().format(dateFormat);
  const valid =
    draft &&
    draft[0] &&
    (!min || draft[0] >= min) &&
    draft[0] <= draft[1] &&
    draft[1] <= max &&
    dayjs(draft[1]).diff(dayjs(draft[0]), 'day') < maxDays;
  const presets = [7, 30, 90];
  const active = presets.find(
    (days) => value[1].isSame(anchor, 'day') && value[0].isSame(anchor.subtract(days - 1, 'day'), 'day'),
  );
  return (
    <>
      <div className="mi-period">
        <h2>{title}</h2>
        <div className="mi-presets" role="group" aria-label={t('participation.range')}>
          {presets.map((days) => (
            <button
              type="button"
              key={days}
              aria-pressed={active === days}
              onClick={() => onChange([anchor.subtract(days - 1, 'day'), anchor])}
            >
              {t('mobile.days', { count: days })}
            </button>
          ))}
        </div>
      </div>
      <button
        type="button"
        className="mi-dates"
        aria-haspopup="dialog"
        onClick={() => setDraft(value.map((d) => d.format(dateFormat)))}
      >
        <AwStrokeIcon name="cal" />
        {t('mobile.period', { start: value[0].format(dateFormat), end: value[1].format(dateFormat) })}
      </button>
      <Drawer
        rootClassName="mi-sheet"
        placement="bottom"
        height="auto"
        title={t('participation.range')}
        open={!!draft}
        onClose={() => setDraft(undefined)}
      >
        {draft && (
          <div className="mi-date-form">
            {draft.map((date, index) => (
              <label key={index}>
                {t(index ? 'mobile.end' : 'mobile.start')}
                <input
                  type="date"
                  value={date}
                  min={min}
                  max={max}
                  onChange={(event) => setDraft(draft.map((d, i) => (index === i ? event.target.value : d)))}
                />
              </label>
            ))}
            {!valid && <span role="alert">{t('mobile.dateError', { days: maxDays })}</span>}
            <Button
              type="primary"
              aria-label={t('mobile.apply')}
              disabled={!valid}
              onClick={() => {
                onChange([dayjs(draft[0]), dayjs(draft[1])]);
                setDraft(undefined);
              }}
            >
              {t('mobile.apply')}
            </Button>
          </div>
        )}
      </Drawer>
    </>
  );
}

export function MobileNote({ title, children }: { title: string; children: ReactNode }) {
  const [open, setOpen] = useState(false);
  return (
    <>
      <button
        className="mi-info"
        type="button"
        aria-label={title}
        aria-haspopup="dialog"
        onClick={() => setOpen(true)}
      >
        <AwStrokeIcon name="info" size={18} />
      </button>
      <Drawer
        rootClassName="mi-sheet"
        title={title}
        placement="bottom"
        height="auto"
        open={open}
        onClose={() => setOpen(false)}
      >
        <div className="mi-note">{children}</div>
      </Drawer>
    </>
  );
}

export function MobileStats({ items }: { items: [string, ReactNode][] }) {
  return (
    <dl className="mi-stats">
      {items.map(([label, value]) => (
        <div key={label}>
          <dt>{label}</dt>
          <dd>{value}</dd>
        </div>
      ))}
    </dl>
  );
}
