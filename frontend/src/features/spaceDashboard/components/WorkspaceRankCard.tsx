import { Card, Tooltip } from 'antd';
import { useTranslation } from 'react-i18next';
import { AwStrokeIcon } from '@/shared/ui/AwStrokeIcon';

/** 排行卡最多展示的空间条数；后端已截断，这里保留防御性上限。 */
export const RANK_DISPLAY_LIMIT = 10;

export interface RankEntry {
  id: number;
  name: string;
  /** 已按指标口径格式化好的数值文本。 */
  value: string;
  /** 未格式化数值，驱动条形长度；缺省按 0 处理。 */
  num?: number;
}

/**
 * 最多/最少空间排行卡：后端按指标排序并截断，前端展示 1–10 序号、等比条形与数值，
 * 底部固定展示参与排序的空间总数；点击行触发下钻（切换空间并跳到该空间的洞察页）。
 */
export function WorkspaceRankCard({ testId, title, entries, footer, emptyText, hint, tooltip, tone = 'high', onSelect }: {
  testId: string;
  title: string;
  entries: RankEntry[];
  /** 底部总数文案，由调用方按卡片口径生成。 */
  footer: string;
  emptyText: string;
  hint?: string;
  tooltip?: string;
  /** high=榜首卡（主色条），low=垫底卡（中性条）。 */
  tone?: 'high' | 'low';
  onSelect: (workspaceId: number) => void;
}) {
  const { t } = useTranslation('spaceDashboard');
  const shown = entries.slice(0, RANK_DISPLAY_LIMIT);
  const max = shown.reduce((acc, entry) => Math.max(acc, entry.num ?? 0), 0);
  const barWidth = (num: number) => (max > 0 && num > 0 ? `${Math.max((num / max) * 100, 4)}%` : '0%');

  return (
    <Card className={`space-dashboard-stat space-dashboard-rank space-dashboard-rank--${tone}`} data-testid={testId}
      styles={{ body: { padding: '14px 16px' } }}>
      <div className="space-dashboard-stat-label">
        <span>{title}</span>
        {tooltip != null && (
          <Tooltip title={tooltip}>
            <span role="img" aria-label={tooltip} className="space-dashboard-stat-info"><AwStrokeIcon name="info" size={12} /></span>
          </Tooltip>
        )}
      </div>
      <div className="space-dashboard-rank-list">
        {shown.length === 0 ? (
          <span className="space-dashboard-rank-empty">{emptyText}</span>
        ) : shown.map((entry, index) => (
          <Tooltip key={entry.id} title={t('rank.drilldownWithValue', { name: entry.name, value: entry.value })}>
            <button
              type="button"
              className="space-dashboard-rank-row"
              data-testid={`${testId}-item-${entry.id}`}
              onClick={() => onSelect(entry.id)}
            >
              <span className="space-dashboard-rank-index" aria-hidden="true">{index + 1}</span>
              <span className="space-dashboard-rank-name" title={entry.name}>{entry.name}</span>
              <span className="space-dashboard-rank-track" aria-hidden="true">
                <span className="space-dashboard-rank-fill" style={{ width: barWidth(entry.num ?? 0) }} />
              </span>
              <span className="space-dashboard-rank-value" title={entry.value}>{entry.value}</span>
            </button>
          </Tooltip>
        ))}
        <span className="space-dashboard-rank-total" data-testid={`${testId}-total`}>{footer}</span>
      </div>
      {hint != null && <div className="space-dashboard-stat-hint">{hint}</div>}
    </Card>
  );
}
