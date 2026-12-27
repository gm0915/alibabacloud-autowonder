import { useTranslation } from 'react-i18next';
import { Tag } from 'antd';
import { AwStrokeIcon } from '@/shared/ui/AwStrokeIcon';
import type { InsightCard, Severity } from '../types';

const SEVERITY_STYLES: Record<Severity, { bg: string; border: string; color: string }> = {
  critical: { bg: 'color-mix(in srgb, var(--aw-error) 10%, var(--aw-panel))', border: 'color-mix(in srgb, var(--aw-error) 30%, var(--aw-border))', color: 'var(--aw-error-deep)' },
  warning: { bg: 'color-mix(in srgb, var(--aw-warning) 10%, var(--aw-panel))', border: 'color-mix(in srgb, var(--aw-warning) 30%, var(--aw-border))', color: 'var(--aw-warning-deep)' },
  info: { bg: 'color-mix(in srgb, var(--aw-info) 10%, var(--aw-panel))', border: 'color-mix(in srgb, var(--aw-info) 30%, var(--aw-border))', color: 'var(--aw-info)' },
  good: { bg: 'color-mix(in srgb, var(--aw-success) 10%, var(--aw-panel))', border: 'color-mix(in srgb, var(--aw-success) 30%, var(--aw-border))', color: 'var(--aw-success-deep)' },
};

interface KeyInsightsProps {
  cards: InsightCard[];
  workerLabel: string;
}

export function KeyInsights({ cards, workerLabel }: KeyInsightsProps) {
  const { t } = useTranslation('insights');
  return (
    <div style={{ background: 'var(--aw-panel)', border: '1px solid var(--aw-border)', borderRadius: 10, padding: '18px 20px' }}>
      <div style={{ display: 'flex', alignItems: 'center', gap: 8, marginBottom: 14 }}>
        <span style={{ color: 'var(--aw-info)', display: 'inline-flex' }}><AwStrokeIcon name="chart" /></span>
        <span style={{ fontSize: 'var(--aw-fs-card)', fontWeight: 700, color: 'var(--aw-text)' }}>{t('panels.keyInsights')}</span>
        <Tag style={{ marginLeft: 'auto', borderRadius: 4 }}>{workerLabel}</Tag>
      </div>
      <div style={{ display: 'grid', gap: 10 }}>
        {cards.map((card, index) => {
          const style = SEVERITY_STYLES[card.severity];
          return (
            <div key={index} style={{ border: `1px solid ${style.border}`, background: style.bg, borderRadius: 8, padding: '12px 14px' }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: 8, marginBottom: 5 }}>
                <span style={{ fontSize: 'var(--aw-fs-body)', fontWeight: 700, color: 'var(--aw-text)' }}>{card.title}</span>
                <span style={{ marginLeft: 'auto', fontSize: 'var(--aw-fs-body)', fontWeight: 700, color: style.color }}>{card.value}</span>
              </div>
              <div style={{ fontSize: 'var(--aw-fs-table)', lineHeight: 'var(--aw-lh-table)', color: 'var(--aw-muted)' }}>{card.body}</div>
            </div>
          );
        })}
      </div>
    </div>
  );
}
