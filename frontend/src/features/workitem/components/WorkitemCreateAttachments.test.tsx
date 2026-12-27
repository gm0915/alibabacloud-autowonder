import { describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { WorkitemCreateAttachments, appendCreateAttachments } from './WorkitemCreateAttachments';

function file(name: string, size = 4): File {
  return new File([new Uint8Array(size)], name, { type: 'text/plain' });
}

describe('appendCreateAttachments', () => {
  it('appends new files without mutating the current selection', () => {
    const current = [file('a.txt')];
    const result = appendCreateAttachments(current, [file('b.txt')]);

    expect(result.error).toBeUndefined();
    expect(result.files.map((item) => item.name)).toEqual(['a.txt', 'b.txt']);
    expect(current.map((item) => item.name)).toEqual(['a.txt']);
  });

  it('ignores an empty selection', () => {
    const current = [file('a.txt')];
    expect(appendCreateAttachments(current, [])).toEqual({ files: current });
  });

  it('rejects a duplicate file name and keeps the selection unchanged', () => {
    const current = [file('a.txt')];
    const result = appendCreateAttachments(current, [file('A.TXT')]);

    expect(result.error).toBe('附件已存在：A.TXT');
    expect(result.files).toBe(current);
  });

  it('accepts more than ten files instead of enforcing a count limit', () => {
    const current = Array.from({ length: 10 }, (_, index) => file(`file-${index}.txt`));
    const result = appendCreateAttachments(current, [file('extra.txt')]);

    expect(result.error).toBeUndefined();
    expect(result.files).toHaveLength(11);
    expect(result.files.at(-1)?.name).toBe('extra.txt');
  });

  it('rejects a file above the 100 MB platform limit', () => {
    const current = [file('a.txt')];
    const huge = new File(['x'], 'huge.bin', { type: 'application/octet-stream' });
    Object.defineProperty(huge, 'size', { value: 100 * 1024 * 1024 + 1 });
    const result = appendCreateAttachments(current, [huge]);

    expect(result.error).toBe('单个附件不能超过平台限制 100 MB');
    expect(result.files).toBe(current);
  });
});

describe('WorkitemCreateAttachments', () => {
  const hintCopy = '支持粘贴截图或选择文件；数量不限，单文件受平台限制 100 MB，超出请分批上传。';

  it('renders the picker hint and forwards the picked files', () => {
    const onAdd = vi.fn();
    const onRemove = vi.fn();
    render(<WorkitemCreateAttachments files={[]} onAdd={onAdd} onRemove={onRemove} />);

    expect(screen.getByText(hintCopy)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '移除附件 note.txt' })).not.toBeInTheDocument();

    fireEvent.change(screen.getByTestId('workitem-create-file-input'), {
      target: { files: [file('note.txt')] },
    });

    expect(onAdd).toHaveBeenCalledTimes(1);
    expect((onAdd.mock.calls[0][0] as File[]).map((item) => item.name)).toEqual(['note.txt']);
  });

  it('keeps the native file input hidden so the button is the only attach control', () => {
    render(<WorkitemCreateAttachments files={[]} onAdd={vi.fn()} onRemove={vi.fn()} />);

    // antd Form 的 `.ant-form input[type="file"] { display: block }` 会覆盖 hidden，必须用内联样式兜底。
    expect(screen.getByTestId('workitem-create-file-input')).toHaveStyle({ display: 'none' });
    // 按钮可访问名含图标（paper-clip 添加文件或图片），按文本片段匹配。
    expect(screen.getAllByRole('button', { name: /添加文件或图片/ })).toHaveLength(1);
  });

  it('does not report an empty file selection', () => {
    const onAdd = vi.fn();
    render(<WorkitemCreateAttachments files={[]} onAdd={onAdd} onRemove={vi.fn()} />);

    fireEvent.change(screen.getByTestId('workitem-create-file-input'), { target: { files: [] } });

    expect(onAdd).not.toHaveBeenCalled();
  });

  it('opens the file picker from the button and removes a selected file', async () => {
    const onRemove = vi.fn();
    const clickSpy = vi.spyOn(HTMLInputElement.prototype, 'click').mockImplementation(() => undefined);
    render(<WorkitemCreateAttachments files={[file('note.txt')]} onAdd={vi.fn()} onRemove={onRemove} />);

    expect(screen.getByText('note.txt')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: /添加文件或图片/ }));
    expect(clickSpy).toHaveBeenCalled();

    await userEvent.click(screen.getByRole('button', { name: '移除附件 note.txt' }));
    expect(onRemove).toHaveBeenCalledWith(0);

    clickSpy.mockRestore();
  });

  it('shows compact chips with size, full-name title and the selection count', () => {
    const { container } = render(
      <WorkitemCreateAttachments
        files={[file('note.txt', 2048), file('b.txt')]}
        onAdd={vi.fn()}
        onRemove={vi.fn()}
      />,
    );

    expect(screen.getByText('已选 2 个')).toBeInTheDocument();
    expect(screen.queryByText('已选 2 / 10')).not.toBeInTheDocument();
    const chips = container.querySelectorAll('.aw-file-chip');
    expect(chips).toHaveLength(2);
    const name = screen.getByText('note.txt');
    expect(name).toHaveAttribute('title', 'note.txt');
    expect(screen.getByText('2.0 KB')).toBeInTheDocument();
    expect(screen.getByText('4 B')).toBeInTheDocument();
  });

  it('shows an unlimited count for more than ten selected files', () => {
    const files = Array.from({ length: 12 }, (_, index) => file(`file-${index}.txt`));
    render(<WorkitemCreateAttachments files={files} onAdd={vi.fn()} onRemove={vi.fn()} />);

    expect(screen.getByText('已选 12 个')).toBeInTheDocument();
    expect(screen.queryByText(/\/\s*10/)).not.toBeInTheDocument();
  });

  it('hides the count when nothing is selected', () => {
    render(<WorkitemCreateAttachments files={[]} onAdd={vi.fn()} onRemove={vi.fn()} />);
    expect(screen.queryByText(/已选/)).not.toBeInTheDocument();
  });

  it('replaces the quota hint with an inline alert when validation fails', () => {
    render(
      <WorkitemCreateAttachments
        files={[file('a.txt')]}
        error="附件已存在：A.TXT"
        onAdd={vi.fn()}
        onRemove={vi.fn()}
      />,
    );

    expect(screen.getByRole('alert')).toHaveTextContent('附件已存在：A.TXT');
    expect(screen.queryByText(hintCopy)).not.toBeInTheDocument();
    expect(screen.getByText('a.txt')).toBeInTheDocument();
  });
});
