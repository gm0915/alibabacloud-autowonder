import { useDisplayMode } from '@/shared/layout/DisplayModeProvider';
import { MobileSettingsBack } from '@/shared/ui/MobileSettingsMenu';
import { useEffect, useMemo, useState } from 'react';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Alert, Descriptions, Drawer } from 'antd';
import { CloseCircleOutlined } from '@ant-design/icons';
import { AwStrokeIcon } from '@/shared/ui/AwStrokeIcon';
import { PageHead } from '@/shared/ui/PageHead';
import { useDebouncedValue } from '@/shared/hooks/useDebouncedValue';
import { usePageSizePreference } from '@/shared/lib/usePageSizePreference';
import { listAllAgents } from '@/features/agent/api';
import { listAuditLogs } from './api';
import type { AuditLog } from './api';
import { EMPTY_AUDIT_FILTERS, readInitialFilters, toQueryFilters } from './auditFilters';
import type { AuditFilterState } from './auditFilters';
import { parseDetail, triggerText } from './auditDetail';
import { AuditLogFilterBar } from './AuditLogFilterBar';
import { AuditLogTable } from './AuditLogTable';
import { AuditJsonBlock } from './AuditJsonBlock';
import './AuditLogPageV2.css';

const KEYWORD_DEBOUNCE_MS = 300;

export function AuditLogPageV2() {
  const { t } = useTranslation('audit');
  const { isMobile } = useDisplayMode();
  const navigate = useNavigate();
  const [searchParams] = useSearchParams();
  const initialFilters = useMemo(() => readInitialFilters(searchParams), [searchParams]);
  const [filters, setFilters] = useState<AuditFilterState>(initialFilters);
  const [keywordInput, setKeywordInput] = useState(initialFilters.keyword);
  // 游标栈：第 N 页使用栈内第 N 个游标；回到前面页不需要重新按 offset 扫描。
  const [cursorStack, setCursorStack] = useState<Array<string | undefined>>([undefined]);
  const [size, setSize] = usePageSizePreference('autowonder.auditLogs.pageSize', [10, 20, 50, 100, 200], 10);
  const [selected, setSelected] = useState<AuditLog | null>(null);
  const keyword = useDebouncedValue(keywordInput, KEYWORD_DEBOUNCE_MS);

  const resetPaging = () => setCursorStack([undefined]);

  useEffect(() => {
    resetPaging();
  }, [keyword]);

  const page = cursorStack.length;
  const cursor = cursorStack[cursorStack.length - 1];
  const countFilters = useMemo(() => toQueryFilters(filters, keyword), [filters, keyword]);
  const queryFilters = useMemo(
    () => ({ size, ...countFilters, ...(cursor ? { cursor } : {}) }),
    [countFilters, cursor, size],
  );

  const { data, isFetching, isError } = useQuery({
    queryKey: ['audit-logs', queryFilters],
    queryFn: () => listAuditLogs(queryFilters),
    placeholderData: keepPreviousData,
  });

  const rows = data?.rows ?? [];
  const hasMore = data?.hasMore === true;
  const nextCursor = data?.nextCursor ?? null;
  // antd 分页只暴露已知跨度：有下一页时按当前页再放 1 条占位，向前翻页仍走游标栈。
  const total = page * size + (hasMore && nextCursor ? 1 : 0);

  const { data: agents = [] } = useQuery({
    queryKey: ['audit-log-agents'],
    queryFn: () => listAllAgents({}),
    enabled: filters.actorType === 'AGENT',
  });

  const updateFilters = (next: AuditFilterState) => {
    setFilters(next);
    resetPaging();
  };

  const resetFilters = () => {
    setFilters({ ...EMPTY_AUDIT_FILTERS });
    setKeywordInput('');
    resetPaging();
  };

  const detail = selected ? parseDetail(selected) : null;

  return (
    <div className="audit-page">
      {isMobile ? <MobileSettingsBack title={t('title')} onBack={() => navigate('/settings')} /> : <PageHead
        title={t('title')}
        description={t('headDescription', { subtitle: t('subtitle'), description: t('description') })}
      />}
      {/* 筛选卡独立成块：首行关键词/时间范围/条数/重置，次行维度筛选等宽换行。 */}
      <div className="audit-filter-card">
        <AuditLogFilterBar
          value={filters}
          keywordInput={keywordInput}
          agents={agents}
          loadedCount={rows.length}
          onChange={updateFilters}
          onKeywordChange={setKeywordInput}
          onReset={resetFilters}
        />
      </div>
      {isError && (
        <Alert
          type="error"
          showIcon
          icon={<CloseCircleOutlined aria-hidden="true" />}
          message={t('loadFailed')}
          className="audit-error"
        />
      )}
      <div className="audit-table-card">
        <AuditLogTable
          rows={rows}
          total={total}
          loading={isFetching}
          page={page}
          size={size}
          onPageChange={(nextPage, nextSize) => {
            if (isFetching) {
              return;
            }
            if (nextSize !== size) {
              setSize(nextSize);
              resetPaging();
              return;
            }
            if (nextPage === page + 1 && nextCursor) {
              setCursorStack((stack) => [...stack, nextCursor]);
              return;
            }
            if (nextPage < page) {
              setCursorStack((stack) => stack.slice(0, nextPage));
            }
          }}
          onSelect={setSelected}
        />
      </div>
      <Drawer
        closable={{ closeIcon: <AwStrokeIcon name="x" />, 'aria-label': t('close') }}
        title={t('detailTitle')}
        placement={isMobile ? 'bottom' : 'right'}
        height={isMobile ? '83dvh' : undefined}
        width="min(760px, 95vw)"
        open={selected !== null}
        onClose={() => setSelected(null)}
      >
        {selected && (
          <>
            <Descriptions column={1} bordered size="small" items={[
              { key: 'id', label: t('logId'), children: <span className="audit-mono">{selected.id}</span> },
              { key: 'action', label: t('rawAction'), children: <span className="audit-mono">{selected.action}</span> },
              { key: 'trigger', label: t('trigger'), children: triggerText(selected) },
              { key: 'event', label: t('eventType'), children: <span className="audit-mono">{detail?.eventType ? String(detail.eventType) : t('emptyValue')}</span> },
            ]} />
            <AuditJsonBlock titleKey="fullRecord" value={selected} />
            <AuditJsonBlock titleKey="eventDetail" value={detail ?? {}} />
          </>
        )}
      </Drawer>
    </div>
  );
}
