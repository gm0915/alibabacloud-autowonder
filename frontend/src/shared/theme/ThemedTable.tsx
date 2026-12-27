import { Table as AntTable, type TableProps } from 'antd';
import { isValidElement, useState, type ReactNode } from 'react';
import type { ColumnsType, ColumnType } from 'antd/es/table';
import { useDisplayMode } from '@/shared/layout/DisplayModeProvider';
import { useTranslation } from 'react-i18next';
import { Pagination } from '@/shared/ui/Pagination';
import './mobileTable.css';

// Prefer stable field identities over translated headers or a fixed column order.
function mobileSummary<T extends object>(columns: ColumnsType<T>) {
  const fields = mobileSummaryLeaves(columns);
  if (!fields.length) return;
  const byKey = new Map(fields.map(column => [String(column.key ?? column.dataIndex), column]));
  const find = (names: string[]) => byKey.get(names.find(key => byKey.has(key)) ?? '');
  const primary = find(['title', 'workitem', 'workitemTitle', 'name', 'repoName', 'skillName', 'memberName',
    'username', 'user', 'requester', 'group', 'externalProjectName', 'eventTitle', 'candidatePatchJson', 'assetType', 'displayName', 'scene', 'label']) ?? fields[0];
  const status = find(['mobileStatus', 'status', 'statusName', 'enabled', 'restorable', 'verdict', 'mountStatus', 'outcome']);
  return { primary, status };
}

const metaFields = new Set(['mobileMeta', 'id', 'priority', 'assignee', 'assigneeName', 'role', 'actor',
  'valueType', 'os', 'type', 'workType', 'permLevel', 'provider', 'triggerType', 'changeType', 'sizeBytes',
  'agentName', 'category', 'reason']);
const actionFields = new Set(['action', 'actions', 'operation']);

function mobileSummaryLeaves<T extends object>(columns: ColumnsType<T>): ColumnType<T>[] {
  return columns.filter(column => !column.hidden).flatMap(column => 'children' in column ? mobileSummaryLeaves(column.children) : [column]);
}

function responsiveColumns<T extends object>(columns: ColumnsType<T>, mobile: boolean,
  layout = mobile ? mobileSummary(columns) : undefined): ColumnsType<T> {
  return columns.map(column => {
    if ('children' in column) return { ...column, children: responsiveColumns(column.children, mobile, layout) };
    const primary = layout?.primary === column;
    const key = String(column.key ?? column.dataIndex ?? '');
    const classes = column.className?.split(/\s+/);
    const field = primary ? 'primary' : layout?.status === column ? 'status'
      : actionFields.has(key) || classes?.includes('aw-mobile-actions') ? 'actions'
      : metaFields.has(key) || classes?.includes('aw-mobile-meta') ? 'meta' : 'detail';
    const render = column.render;
    return {
      ...column,
      ...(mobile ? { fixed: undefined, width: undefined, responsive: undefined } : {}),
      onCell: (record, index) => {
        const attrs = column.onCell?.(record, index) ?? {};
        // Repeat merged group values so each mobile row is self-contained.
        return mobile ? { ...attrs, rowSpan: undefined, colSpan: undefined,
          'data-mobile-key': key, 'data-mobile-field': field } : attrs;
      },
      onHeaderCell: (current) => {
        const attrs = column.onHeaderCell?.(current) ?? {};
        return { ...attrs, 'data-mobile-control': !!(column.sorter || column.filters || column.filterDropdown || attrs.onClick || attrs.onKeyDown) };
      },
      render: (value, record, index) => {
        const rendered = render ? render(value, record, index) : value;
        const title = typeof column.title === 'function' ? column.title({}) : column.title;
        const wrap = (content: ReactNode) => <div className="aw-mobile-cell">
          {title != null && <span className="aw-mobile-cell-label" aria-hidden="true">{title}</span>}
          <div className="aw-mobile-cell-value">{content}</div>
        </div>;
        // Preserve legacy renderers' cell props (rowSpan, colSpan, event handlers).
        if (rendered && typeof rendered === 'object' && !isValidElement(rendered) && !Array.isArray(rendered) && 'children' in rendered) {
          return { ...rendered, props: mobile ? { ...rendered.props, rowSpan: undefined, colSpan: undefined } : rendered.props, children: wrap(rendered.children) };
        }
        return wrap(rendered);
      },
    };
  });
}

/** 表头与正文默认居中，长内容列可通过 align 左对齐。 */
export function Table<T extends object>({ mobileOpen, ...props }: TableProps<T> & {
  /** Open the same destination as the primary link from otherwise inert row space. */
  mobileOpen?: (record: T) => void;
}) {
  const { isMobile } = useDisplayMode();
  const { t } = useTranslation('shared');
  const rowSelection = props.rowSelection && isMobile && props.rowSelection.type !== 'radio' && !props.rowSelection.hideSelectAll
    ? { ...props.rowSelection, columnTitle: props.rowSelection.columnTitle ?? ((checkbox: ReactNode) => <span className="aw-mobile-selection-all">{checkbox}<span>{t('table.selectAll')}</span></span>) }
    : props.rowSelection;
  // Keep Ant's sorting, filtering and slicing. Only replace the pagination controls on phones.
  const config = props.pagination;
  const [localPage, setLocalPage] = useState(() => ({
    current: config ? config.defaultCurrent ?? 1 : 1,
    pageSize: config ? config.defaultPageSize ?? 10 : 10,
  }));
  const pager = config !== false && {
    ...config,
    current: config?.current ?? localPage.current,
    pageSize: config?.pageSize ?? localPage.pageSize,
    onChange: (current: number, pageSize: number) => {
      setLocalPage({ current, pageSize });
      config?.onChange?.(current, pageSize);
    },
  };
  const total = pager ? pager.total ?? props.dataSource?.length ?? 0 : 0;
  return <>
    <AntTable<T> {...props}
      className={[isMobile ? 'aw-mobile-table' : '', props.className].filter(Boolean).join(' ')}
      columns={props.columns ? responsiveColumns(props.columns, isMobile) : undefined}
      pagination={pager && (isMobile ? { ...pager, position: ['none'] } : pager)}
      onRow={!isMobile || !mobileOpen ? props.onRow : (record, index) => {
        const attrs = props.onRow?.(record, index);
        return {
          ...attrs,
          'data-mobile-open': true,
          onClick: event => {
            const target = event.target;
            if (!(target instanceof Element) || !event.currentTarget.contains(target)) return;
            attrs?.onClick?.(event);
            if (event.defaultPrevented || event.isPropagationStopped() ||
              target.closest('a,button,input,textarea,select,label,[role=button],[role=switch],[role=combobox],[contenteditable=true],.ant-select,.ant-picker,.ant-input-affix-wrapper,.ant-table-selection-column,[data-mobile-field=actions]')) return;
            mobileOpen(record);
          },
        };
      }}
      rowSelection={rowSelection}
      scroll={isMobile && props.scroll ? { ...props.scroll, x: undefined } : props.scroll}
      tableLayout={isMobile ? 'auto' : props.tableLayout}
    />
    {isMobile && pager && total > 0 && <Pagination {...pager} total={total} />}
  </>;
}
