import { render, screen, fireEvent } from '@testing-library/react';
import { useState } from 'react';
import { expect, it, vi } from 'vitest';
import { Table } from './ThemedTable';

const display = vi.hoisted(() => ({ isMobile: false }));
vi.mock('@/shared/layout/DisplayModeProvider', () => ({ useDisplayMode: () => display }));

it('preserves column alignment in body cells and forwards header callbacks', () => {
  const click = vi.fn();
  render(<Table pagination={false} rowKey="id" dataSource={[{id: 1, title: 'A long workitem title'}]} columns={[
    {title: 'ID', dataIndex: 'id', align: 'center', onHeaderCell: () => ({onClick: click, style: {whiteSpace: 'nowrap'}})},
    {title: 'Details', children: [{title: 'Title', dataIndex: 'title', align: 'left'}]},
  ]} />);
  expect(screen.getByRole('columnheader', {name: 'ID'})).toHaveStyle({whiteSpace: 'nowrap'});
  expect(screen.getByRole('cell', {name: '1'})).toHaveStyle({textAlign: 'center'});
  expect(screen.getByRole('cell', {name: 'A long workitem title'})).toHaveStyle({textAlign: 'left'});
  fireEvent.click(screen.getByRole('columnheader', {name: 'ID'}));
  expect(click).toHaveBeenCalledOnce();
});

it('keeps an inline editor mounted when switching between desktop and mobile', () => {
  function Editor() { const [value, setValue] = useState(''); return <input aria-label="Tag draft" value={value} onChange={e => setValue(e.target.value)} />; }
  const props = { rowKey: 'id', pagination: false as const, dataSource: [{ id: 1 }], columns: [{ title: 'Tags', key: 'tags', render: () => <Editor /> }] };
  display.isMobile = false;
  const view = render(<Table {...props} />);
  const input = screen.getByRole('textbox', { name: 'Tag draft' });
  fireEvent.change(input, { target: { value: 'Keep this tag' } });
  display.isMobile = true;
  view.rerender(<Table {...props} />);
  expect(screen.getByRole('textbox', { name: 'Tag draft' })).toBe(input);
  expect(input).toHaveValue('Keep this tag');
  display.isMobile = false;
  view.rerender(<Table {...props} />);
  expect(screen.getByRole('textbox', { name: 'Tag draft' })).toBe(input);
});

it('repeats grouped values on independent mobile rows', () => {
  display.isMobile = true;
  render(<Table rowKey="id" pagination={false} dataSource={[{ id: 1, stage: 'Build stage' }, { id: 2, stage: 'Build stage' }]}
    columns={[{ title: 'Stage', dataIndex: 'stage', onCell: (_, index) => ({ rowSpan: index === 0 ? 2 : 0 }) }]} />);
  expect(screen.getAllByText('Build stage')).toHaveLength(2);
  display.isMobile = false;
});

it('presents labelled mobile rows without dropping cell actions, selection or pagination', () => {
  display.isMobile = true;
  const open = vi.fn();
  const select = vi.fn();
  const page = vi.fn();
  const { container } = render(<Table rowKey="id" dataSource={[{ id: 1, title: 'Mobile delivery' }]} columns={[
    { title: 'Title', dataIndex: 'title', width: 900, fixed: 'left', render: value => <button onClick={open}>{value}</button> },
    { title: 'State', key: 'state', render: () => ({ children: 'Ready', props: { className: 'legacy-cell' } }) },
  ]} rowSelection={{ onChange: select }} pagination={{ total: 20, pageSize: 10, onChange: page }} scroll={{ x: 1200 }} />);
  expect(container.querySelector('.aw-mobile-table')).not.toBeNull();
  expect(container.querySelectorAll('.aw-mobile-cell-label')).toHaveLength(2);
  fireEvent.click(screen.getByRole('button', { name: 'Mobile delivery' }));
  expect(open).toHaveBeenCalledOnce();
  expect(screen.getByRole('cell', { name: 'Ready' })).toHaveClass('legacy-cell');
  fireEvent.click(screen.getByRole('checkbox', { name: 'Select all' }));
  expect(select).toHaveBeenCalledOnce();
  fireEvent.click(container.querySelector('.aw-next')!);
  expect(page).toHaveBeenCalledWith(2, 10);
  display.isMobile = false;
});

it('shows title, status and metadata directly and keeps action clicks separate from row navigation', () => {
  display.isMobile = true;
  const open = vi.fn();
  const edit = vi.fn();
  const records = [{ id: 1, title: 'Issue one' }, { id: 2, title: 'Issue two' }];
  const { container } = render(<Table rowKey="id" pagination={false} mobileOpen={open}
    dataSource={records} columns={[
      {title: 'ID', dataIndex: 'id'},
      {title: 'Summary', children: [{title: 'Title', dataIndex: 'title'}, {title: 'Type', dataIndex: 'workType'}]},
      {title: 'Status', dataIndex: 'statusName'},
      {title: 'Priority', dataIndex: 'priority'},
      {title: 'Actions', key: 'actions', render: () => <button onClick={edit}>Edit</button>},
      {title: 'Hidden', dataIndex: 'assignee', hidden: true},
    ]} />);
  expect(container.querySelector('.aw-row-toggle')).toBeNull();
  expect(Array.from(container.querySelectorAll('tbody tr:first-child td'), cell => cell.getAttribute('data-mobile-field')))
    .toEqual(['meta', 'primary', 'meta', 'status', 'meta', 'actions']);
  fireEvent.click(screen.getAllByRole('button', { name: 'Edit' })[0]);
  expect(edit).toHaveBeenCalledOnce();
  expect(open).not.toHaveBeenCalled();
  fireEvent.click(screen.getByText('Issue two'));
  expect(open).toHaveBeenCalledWith(records[1]);
  display.isMobile = false;
});

it('keeps the page while changing between numbered and compact navigation', () => {
  const onChange = vi.fn();
  const table = <Table rowKey="id" columns={[{ dataIndex: 'id' }]} dataSource={[{ id: 51 }]}
    pagination={{ current: 6, total: 108, pageSize: 10, showSizeChanger: true, onChange }} />;
  display.isMobile = true;
  const view = render(table);
  const pager = view.container.querySelector('.aw-mobile-pager')!;
  expect(pager.querySelector('.aw-scrubber')).toHaveAttribute('data-page', '6');
  expect(pager.querySelector('.aw-scrubber')).toHaveTextContent('6 / 11');
  expect(pager.querySelector('.aw-size-picker')).toBeInTheDocument();
  fireEvent.click(pager.querySelector('.aw-next')!);
  expect(onChange).toHaveBeenCalledWith(7, 10);
  display.isMobile = false;
  view.rerender(<Table {...table.props} />);
  expect(view.container.querySelector('.ant-pagination-item-active')).toHaveTextContent('6');
  expect(view.container.querySelector('.aw-scrubber')).toBeNull();
});

it('keeps local slicing and resets to page one when a mobile page size changes', () => {
  display.isMobile = true;
  const dataSource = Array.from({ length: 73 }, (_, id) => ({ id, name: 'Record ' + (id + 1) }));
  const { container } = render(<Table rowKey="id" dataSource={dataSource} columns={[{ dataIndex: 'name' }]}
    pagination={{ defaultPageSize: 5, pageSizeOptions: [5, 10], showSizeChanger: true }} />);
  expect(container.querySelector('.aw-scrubber')).toHaveTextContent('1 / 15');
  fireEvent.click(container.querySelector('.aw-next')!);
  expect(screen.getByText('Record 6')).toBeVisible();
  expect(screen.queryByText('Record 1')).toBeNull();
  fireEvent.click(container.querySelector('.aw-size-picker')!);
  fireEvent.click(document.querySelector('.aw-size-drawer button[value="10"]')!);
  expect(screen.getByText('Record 1')).toBeVisible();
  expect(screen.getByText('Record 10')).toBeVisible();
  expect(container.querySelector('.aw-scrubber')).toHaveTextContent('1 / 8');
  display.isMobile = false;
});
