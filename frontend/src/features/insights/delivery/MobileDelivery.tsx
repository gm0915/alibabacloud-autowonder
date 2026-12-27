import { useRef, useState } from 'react';
import { Drawer } from 'antd';
import { useTranslation } from 'react-i18next';
import { formatCredits } from '@/shared/lib/tokenFormat';
import { AwStrokeIcon } from '@/shared/ui/AwStrokeIcon';
import { useAppearance } from '@/shared/theme/AppearanceProvider';
import { axisRange, tooltipRange } from './range';
import { smoothTrend } from './trend';
import { metricValue, type DeliveryMetrics, type DeliveryReport, type Metric } from './types';
import './mobileDelivery.css';

type MobileMetric = Metric | 'versions';
const groups: MobileMetric[][] = [
  ['delivered', 'resolution', 'credits', 'creditsPerTask', 'human', 'autonomous', 'duration'],
  ['offtime', 'workhours', 'skill', 'versions'],
];
const readValue = (data: DeliveryMetrics, key: MobileMetric) =>
  key === 'versions' ? data.versions : metricValue(data, key);
const isCredits = (key: MobileMetric) => key === 'credits' || key === 'creditsPerTask';

export function MobileDelivery({ report }: { report?: DeliveryReport | null }) {
  const { t, i18n } = useTranslation('deliveryInsights');
  const { scale } = useAppearance();
  const chart = useRef<HTMLElement>(null);
  const [metric, setMetric] = useState<MobileMetric>('delivered');
  const [selected, setSelected] = useState<string>();
  const [details, setDetails] = useState(false);
  if (!report) return null;
  const { weeks, summary } = report;
  const point = weeks.findIndex((week) => week.start === selected);
  const week = weeks[point];
  const metrics = week?.metrics ?? summary;
  const number = new Intl.NumberFormat(i18n.language, { maximumFractionDigits: 1 });
  const format = (n: number | null, key = metric) => {
    if (n == null) return t('mobile.missing');
    return isCredits(key) ? formatCredits(n) : number.format(n);
  };
  const unit = (key: MobileMetric) => {
    if (isCredits(key)) return t('mobile.unitCredits');
    if (key === 'resolution') return t('mobile.unitPercent');
    if (key === 'workhours' || key === 'duration') return t('mobile.unitHours');
    if (key === 'human' || key === 'autonomous' || key === 'versions') return t('mobile.unitTimes');
    return t('mobile.unitCount');
  };
  const labels = {
    delivered: t('mobile.shortDelivered'),
    offtime: t('mobile.shortOfftime'),
    skill: t('mobile.shortSkill'),
    versions: t('mobile.shortVersions'),
  };
  const name =
    metric === 'delivered' ? t(metric) : metric in labels ? labels[metric as keyof typeof labels] : t(metric);
  const caption =
    metric === 'delivered'
      ? t('mobile.totalCompleted')
      : metric === 'resolution'
        ? t('mobile.periodRate')
        : metric === 'duration' || metric === 'human' || metric === 'creditsPerTask'
          ? t('mobile.periodMean')
          : t('mobile.periodTotal');
  const value = readValue(metrics, metric);
  const isResolution = metric === 'resolution';
  const isHuman = metric === 'human';
  const isAutonomous = metric === 'autonomous';
  const isHours = metric === 'workhours';
  const isVersions = metric === 'versions';
  const note =
    metric === 'versions'
      ? t('versionNote')
      : isAutonomous
        ? t('autonomousUnique', { value: format(metrics.autonomousRequirements) })
        : isHuman ? t('humanCaliber') : t(`mobile.${metric}`);
  const pair = (label: string, value: string) => t('mobile.pair', { label, value });
  const values = weeks.map((w) => readValue(w.metrics, metric));
  const weekLabels = weeks.map((w, i) => ({
    date: axisRange(w).split('\n')[0],
    text: t('mobile.weekLabel', {
      date: tooltipRange(w),
      value: format(values[i]),
      unit: values[i] == null ? '' : unit(metric),
      partial: w.partial ? t('mobile.partial') : '',
    }),
  }));
  const interval = Math.max(1, Math.ceil(weeks.length / (scale === 'standard' ? 5 : 4)));
  const maximum = Math.max(...values.map((x) => x ?? 0), 0);
  const step = maximum > 0 && maximum < 1 ? 0.25 : Math.max(1, Math.ceil(maximum / 4));
  const trend =
    details && week && metric !== 'workhours' && !isHuman
      ? smoothTrend(
          values,
          weeks.map((w) => w.partial),
        )[point]
      : null;
  function formatTotal(key: MobileMetric) {
    const total = readValue(summary, key);
    const formatted = format(total, key);
    if (total == null) return formatted;
    if (key === 'resolution') return formatted + unit(key);
    return t('mobile.measure', { value: formatted, unit: unit(key) });
  }
  function select(next: MobileMetric) {
    setMetric(next);
    setSelected(undefined);
    chart.current?.scrollIntoView?.({ block: 'nearest' });
  }
  return (
    <>
      <section className="dm-chart" ref={chart}>
        <div className="dm-heading">
          <h3>{name}</h3>
          <button
            type="button"
            aria-label={t('mobile.details')}
            aria-haspopup="dialog"
            onClick={() => setDetails(true)}
          >
            <AwStrokeIcon name="info" size={17} />
          </button>
        </div>
        <div className="dm-value" aria-live="polite">
          <span>{week ? tooltipRange(week) : caption}</span>
          <strong>{format(value)}</strong>
          {value != null && <span>{unit(metric)}</span>}
        </div>
        {isHuman && <div className="delivery-sample">{t('humanSample', {
          actions: format(metrics.humanTotal), deliveries: format(metrics.humanStartedDeliveries),
        })}</div>}
        {!weeks.length ? (
          <p>{t('mobile.empty')}</p>
        ) : (
          <>
            <div className="dm-plot">
              <div className="dm-scale" aria-hidden="true">
                {[4, 3, 2, 1, 0].map((i) => (
                  <span key={i}>{format(i * step)}</span>
                ))}
              </div>
              <div className="dm-bars" role="group" aria-label={name}>
                {weeks.map((w, i) => {
                  const n = values[i];
                  const { date, text } = weekLabels[i];
                  const showDate = i === weeks.length - 1 || (i % interval === 0 && weeks.length - i > interval);
                  return (
                    <button
                      key={w.start}
                      type="button"
                      aria-pressed={i === point}
                      aria-label={text}
                      onClick={() => setSelected(i === point ? undefined : w.start)}
                    >
                      {n == null ? (
                        <span className="dm-missing">{format(null)}</span>
                      ) : (
                        <span
                          className="dm-bar"
                          data-partial={w.partial}
                          style={{ height: n === 0 ? 2 : (n / (4 * step)) * 100 + '%' }}
                        />
                      )}
                      {showDate && <span className="dm-date">{date}</span>}
                    </button>
                  );
                })}
              </div>
            </div>
            <div className="dm-legend">
              <span>{t('mobile.complete')}</span>
              <span>{t('mobile.partial')}</span>
            </div>
          </>
        )}
      </section>
      {groups.map((keys, g) => (
        <section key={g} className="dm-group">
          <div className="dm-heading">
            <h3>{g ? t('platform') : t('mobile.metrics')}</h3>
            <small>{t('mobile.switch')}</small>
          </div>
          <div className="dm-metrics">
            {keys.map((key) => {
              return (
                <button type="button" key={key} aria-pressed={metric === key} onClick={() => select(key)}>
                  <span>{key in labels ? labels[key as keyof typeof labels] : t(key)}</span>
                  <b>{formatTotal(key)}</b>
                  <AwStrokeIcon name="chev-r" size={14} />
                </button>
              );
            })}
          </div>
        </section>
      ))}
      <Drawer
        rootClassName="dm-info"
        title={t('mobile.details')}
        open={details}
        placement="bottom"
        height="auto"
        onClose={() => setDetails(false)}
      >
        <h3>{t(metric)}</h3>
        <p>{note}</p>
        {isAutonomous && <p>{t('autonomousCaliber')}</p>}
        {isResolution && metrics.resolutionObserving > 0 && (
          <p>{t('tooltipObserving', { value: format(metrics.resolutionObserving) })}</p>
        )}
        {isHours && (
          <>
            <p>{pair(t('regular'), t('hours', { value: format(metrics.regularhours) }))}</p>
            <p>{pair(t('offhours'), t('hours', { value: format(metrics.offhours) }))}</p>
          </>
        )}
        {isVersions && (
          <>
            <h4>{t('mobile.versionTypes')}</h4>
            {Object.entries(metrics.versionTypes ?? {}).map(([type, count]) => (
              <p key={type}>{pair(type, format(count))}</p>
            ))}
          </>
        )}
        {week && (
          <p>
            <span style={{ marginInlineEnd: 4 }}>{tooltipRange(week)}</span>
            {week.partial && t(point === weeks.length - 1 ? 'tooltipPartialEnd' : 'tooltipPartialStart')}
          </p>
        )}
        {trend != null && (
          <p>
            {pair(t('trend'), format(trend))} {unit(metric)}
          </p>
        )}
        <p>{t('mobile.tap')}</p>
      </Drawer>
    </>
  );
}
