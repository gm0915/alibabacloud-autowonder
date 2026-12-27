import { describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MobileTagEditor, MobileWorkitemTags } from './MobileWorkitemTags';

const button = (name: string | RegExp) => screen.getByRole('button', { name });

describe('MobileWorkitemTags', () => {
  it('offers one edit action, or an add action when the work item has no tags', async () => {
    const user = userEvent.setup();
    const onEdit = vi.fn();
    const { rerender } = render(<MobileWorkitemTags tags={['Demo', '支付对账']} onEdit={onEdit} />);
    expect(screen.getByText('支付对账')).toBeVisible();
    await user.click(button('编辑标签'));
    rerender(<MobileWorkitemTags tags={[]} onEdit={onEdit} />);
    expect(screen.queryByRole('button', { name: '编辑标签' })).toBeNull();
    await user.click(button('添加标签'));
    expect(onEdit).toHaveBeenCalledTimes(2);
  });

  it('lets read-only members expand past six tags without exposing an edit action', async () => {
    const user = userEvent.setup();
    const tags = Array.from({ length: 8 }, (_, i) => `标签${i + 1}`);
    const { rerender, container } = render(<MobileWorkitemTags tags={tags} />);
    expect(screen.queryByRole('button', { name: '编辑标签' })).toBeNull();
    expect(screen.getByText('标签6')).toBeVisible();
    expect(screen.queryByText('标签7')).toBeNull();
    await user.click(button(/展开.*2/));
    expect(screen.getByText('标签8')).toBeVisible();
    await user.click(button(/收起/));
    expect(screen.queryByText('标签8')).toBeNull();
    rerender(<MobileWorkitemTags tags={[]} />);
    expect(container).toBeEmptyDOMElement();
  });
});

function renderEditor(initialTags: string[] = []) {
  const onSave = vi.fn().mockResolvedValue(undefined);
  const onCancel = vi.fn();
  render(<MobileTagEditor initialTags={initialTags} options={['支付', '回归测试']} saving={false}
    onSave={onSave} onCancel={onCancel} />);
  const input = screen.getByLabelText('标签输入框');
  const enter = (value: string) => fireEvent.change(input, { target: { value } });
  return { user: userEvent.setup(), onSave, onCancel, input, enter };
}

describe('MobileTagEditor', () => {
  it('combines suggestions, comma-separated tags and uncommitted input in first-seen order', async () => {
    const { user, enter, input, onSave } = renderEditor(['支付']);
    await user.click(button(/回归测试/));
    enter('对账， 支付, 对账 , 审核');
    fireEvent.keyDown(input, { key: 'Enter' });
    await user.click(button(/移除.*支付/));
    enter(' 新标签 ');
    await act(async () => { fireEvent.click(button('保存')); });
    expect(onSave).toHaveBeenCalledWith(['回归测试', '对账', '审核', '新标签']);
  });

  it('does not commit a partial IME value or add a duplicate', async () => {
    const { input, enter, user, onSave } = renderEditor(['支付']);
    enter('zhi');
    fireEvent.keyDown(input, { key: 'Enter', isComposing: true });
    expect(input).toHaveValue('zhi');
    enter(' 支付 ');
    await user.click(button('添加'));
    expect(screen.getByRole('alert')).toHaveTextContent('该标签已添加');
    expect(onSave).not.toHaveBeenCalled();
  });

  it('cancels the draft without persisting changes', async () => {
    const { user, enter, onCancel, onSave } = renderEditor();
    enter('草稿');
    await user.click(button('添加'));
    await user.click(button('取消'));
    expect(onCancel).toHaveBeenCalledOnce();
    expect(onSave).not.toHaveBeenCalled();
  });

  it.each([
    ['64', 'x'.repeat(65)],
    ['50', Array.from({ length: 51 }, (_, i) => `t${i}`).join(',')],
  ])('rejects a draft beyond the %s input boundary', async (limit, draft) => {
    const { user, enter, onSave } = renderEditor();
    enter(draft);
    await user.click(button('添加'));
    expect(screen.getByRole('alert')).toHaveTextContent(limit);
    await act(async () => { fireEvent.click(button('保存')); });
    expect(onSave).not.toHaveBeenCalled();
  });

  it('retains the edited tags on failure and retries the same payload', async () => {
    const { user, onSave } = renderEditor(['支付']);
    onSave.mockRejectedValueOnce(new Error('网络中断'));
    await user.click(button(/回归测试/));
    await act(async () => { fireEvent.click(button('保存')); });
    expect(await screen.findByRole('alert')).toBeVisible();
    expect(button(/移除.*回归测试/)).toBeEnabled();
    await act(async () => { fireEvent.click(button('保存')); });
    expect(onSave.mock.calls).toEqual([[['支付', '回归测试']], [['支付', '回归测试']]]);
  });
});
