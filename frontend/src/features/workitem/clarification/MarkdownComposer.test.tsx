import { useState } from 'react';
import { describe, it, expect, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MarkdownComposer } from './MarkdownComposer';
import type { ComposerHistoryEntry } from './MarkdownComposer';

describe('MarkdownComposer', () => {
  it('renders placeholder and mirrors value for tests', async () => {
    const onChange = vi.fn();
    render(
      <MarkdownComposer
        value="初始内容"
        onChange={onChange}
        onSendKey={() => {}}
        sendMode="shift-enter"
        placeholder="输入消息..."
        height={null}
      />,
    );
    expect(await screen.findByPlaceholderText('输入消息...')).toBeInTheDocument();
    expect(screen.getByPlaceholderText('输入消息...')).toHaveValue('初始内容');
    expect(document.querySelector('.ProseMirror')).not.toBeNull();
  });

  it('keeps untrusted attribute payloads inert through the public Markdown value boundary', async () => {
    const payload = '<a href="https://example.com" onclick="alert(1)">raw</a>\n\n'
      + '`{"__proto__":{"onmouseover":"alert(1)"}}`\n\n[unsafe](javascript:alert(1))';
    const props = { onChange: () => {}, onSendKey: () => {}, sendMode: 'shift-enter' as const, height: null };
    const { rerender } = render(<MarkdownComposer {...props} value={payload} />);
    const assertInert = () => {
      const content = document.querySelector('.ProseMirror')!;
      expect(content.textContent).toContain('__proto__');
      expect(content.querySelector('script, [onclick], [onmouseover], a[href^="javascript:"]')).toBeNull();
      expect(Object.prototype).not.toHaveProperty('onmouseover');
    };
    assertInert();
    rerender(<MarkdownComposer {...props} value={'Updated\n\n' + payload} />);
    await waitFor(() => expect(document.querySelector('.ProseMirror')).toHaveTextContent('Updated'));
    assertInert();
  });

  it('focuses the editor when clicking empty space inside the input', () => {
    render(<MarkdownComposer value="" onChange={() => {}} onSendKey={() => {}} sendMode="shift-enter" height={180} />);
    fireEvent.click(screen.getByTestId('clarification-composer-input'));
    expect(document.activeElement).toHaveClass('ProseMirror');
  });

  it('markdown shortcuts turn * + space into a list item', () => {
    const onChange = vi.fn();
    render(
      <MarkdownComposer
        value=""
        onChange={onChange}
        onSendKey={() => {}}
        sendMode="shift-enter"
        placeholder="输入消息..."
        height={null}
      />,
    );
    const editorEl = screen.getByTestId('clarification-composer-input') as HTMLElement & {
      __composerEditor?: import('@tiptap/core').Editor;
    };
    const editor = editorEl.__composerEditor;
    expect(editor).toBeTruthy();
    // 模拟逐字输入走 ProseMirror 的 handleTextInput，命中 markdown 输入规则
    const view = editor!.view;
    const type = (text: string) => {
      const { from, to } = view.state.selection;
      view.someProp('handleTextInput', (f) => {
        f(view, from, to, text, () => view.state.tr);
        return false;
      });
      view.dispatch(view.state.tr.insertText(text, from, to));
    };
    '* 项目一'.split('').forEach(type);
    expect(document.querySelector('ul li')).not.toBeNull();
    const last = onChange.mock.calls.at(-1)?.[0] as string;
    expect(last.replace(/\s+/g, '')).toBe('-项目一');
  });

  it('writing markdown renders document structure and reports markdown', () => {
    const onChange = vi.fn();
    render(
      <MarkdownComposer
        value=""
        onChange={onChange}
        onSendKey={() => {}}
        sendMode="shift-enter"
        placeholder="输入消息..."
        height={null}
      />,
    );
    const editorEl = screen.getByTestId('clarification-composer-input') as HTMLElement & {
      __composerEditor?: import('@tiptap/core').Editor;
    };
    const editor = editorEl.__composerEditor;
    expect(editor).toBeTruthy();
    editor!.commands.setContent('# 标题\n\n- 列表项', true);
    expect(onChange).toHaveBeenCalled();
    const last = onChange.mock.calls.at(-1)?.[0] as string;
    expect(last).toContain('标题');
    expect(last).toContain('列表项');
    expect(document.querySelector('h1')).not.toBeNull();
    expect(document.querySelector('ul li')).not.toBeNull();
  });

  it('preserves the Markdown syntax displayed by chat messages', () => {
    render(<MarkdownComposer value="" onChange={() => {}} onSendKey={() => {}} sendMode="shift-enter" height={null} />);
    const root = screen.getByTestId('clarification-composer-input') as HTMLElement & {
      __composerEditor?: import('@tiptap/core').Editor;
    };
    const editor = root.__composerEditor!;
    editor.commands.setContent('[文档](https://example.com) 和 ~~删除~~\n\n- [x] 完成\n- [ ] 待办\n\n| A | B |\n| --- | --- |\n| x | y |', true);
    const markdown = editor.storage.markdown.getMarkdown();
    expect(markdown).toContain('[文档](https://example.com)');
    expect(markdown).toContain('~~删除~~');
    expect(markdown).toContain('[x] 完成');
    expect(markdown).toContain('[ ] 待办');
    expect(markdown).toContain('| A | B |');
  });

  it('keeps a Markdown link typed into the composer', () => {
    render(<MarkdownComposer value="" onChange={() => {}} onSendKey={() => {}} sendMode="shift-enter" height={null} />);
    const root = screen.getByTestId('clarification-composer-input') as HTMLElement & {
      __composerEditor?: import('@tiptap/core').Editor;
    };
    const editor = root.__composerEditor!;
    const view = editor.view;
    for (const text of '[文档](https://example.com)') {
      const { from, to } = view.state.selection;
      const handled = view.someProp('handleTextInput', (handler) =>
        handler(view, from, to, text, () => view.state.tr));
      if (!handled) view.dispatch(view.state.tr.insertText(text, from, to));
    }
    expect(editor.storage.markdown.getMarkdown()).toContain('[文档](https://example.com)');
    editor.commands.clearContent();
    for (const text of '[x] 完成') {
      const { from, to } = view.state.selection;
      const handled = view.someProp('handleTextInput', (handler) =>
        handler(view, from, to, text, () => view.state.tr));
      if (!handled) view.dispatch(view.state.tr.insertText(text, from, to));
    }
    expect(editor.storage.markdown.getMarkdown()).toContain('[x] 完成');
  });

  it('clears the editor when an externally prefilled value is later cleared', async () => {
    const onChange = vi.fn();
    const props = {
      onChange,
      onSendKey: () => {},
      sendMode: 'shift-enter' as const,
      placeholder: '输入消息...',
      height: null,
    };
    const view = render(<MarkdownComposer value="" {...props} />);
    const prompt = '请通过平台 MCP 读取工单 #100，与我进行需求澄清。先整理方案并等我确认，确认后再单独询问是否启动以及何时启动。';

    // 外部预填（未经 onUpdate）→ 编辑器出现提示语
    view.rerender(<MarkdownComposer value={prompt} {...props} />);
    const mirror = await screen.findByTestId('clarification-composer-mirror') as HTMLTextAreaElement;
    await waitFor(() => expect(mirror).toHaveValue(prompt));

    // 发送后外部清空 → 编辑器必须跟着清空，提示语不能残留
    view.rerender(<MarkdownComposer value="" {...props} />);
    await waitFor(() => expect(mirror).toHaveValue(''));
    const editorEl = screen.getByTestId('clarification-composer-input') as HTMLElement & {
      __composerEditor?: import('@tiptap/core').Editor;
    };
    expect(editorEl.__composerEditor!.getText()).toBe('');
  });

  function invokePaste(editor: import('@tiptap/core').Editor, clipboardData: unknown) {
    const view = editor.view;
    let result: boolean | undefined;
    view.someProp('handlePaste', (handler) => {
      result = handler(view, { clipboardData } as unknown as ClipboardEvent, null as never) === true;
      return true;
    });
    return result;
  }

  function invokeDrop(
    editor: import('@tiptap/core').Editor,
    dataTransfer: unknown,
    moved = false,
  ) {
    const view = editor.view;
    let result: boolean | undefined;
    view.someProp('handleDrop', (handler) => {
      result = handler(view, { dataTransfer } as unknown as DragEvent, null as never, moved) === true;
      return true;
    });
    return result;
  }

  function clipboardWith(files: File[], text = '') {
    return {
      files,
      items: files.map((file) => ({ kind: 'file', getAsFile: () => file })),
      getData: () => text,
    };
  }

  it('hands pasted images to the parent and renames them for de-duplication', async () => {
    const onFiles = vi.fn();
    render(<MarkdownComposer value="" onChange={() => {}} onSendKey={() => {}} onFiles={onFiles}
      sendMode="shift-enter" height={null} />);
    const root = screen.getByTestId('clarification-composer-input') as HTMLElement & {
      __composerEditor?: import('@tiptap/core').Editor;
    };
    const editor = root.__composerEditor!;

    const handled = invokePaste(editor, clipboardWith([
      new File(['img'], 'image.png', { type: 'image/png' }),
    ]));

    expect(handled).toBe(true);
    expect(onFiles).toHaveBeenCalledTimes(1);
    const files = onFiles.mock.calls[0][0] as File[];
    expect(files).toHaveLength(1);
    expect(files[0].type).toBe('image/png');
    expect(files[0].name).not.toBe('image.png');
    expect(files[0].name.endsWith('.png')).toBe(true);
  });

  it('keeps pasted text when the clipboard carries both text and files', async () => {
    const onFiles = vi.fn();
    render(<MarkdownComposer value="" onChange={() => {}} onSendKey={() => {}} onFiles={onFiles}
      sendMode="shift-enter" height={null} />);
    const root = screen.getByTestId('clarification-composer-input') as HTMLElement & {
      __composerEditor?: import('@tiptap/core').Editor;
    };

    const handled = invokePaste(root.__composerEditor!, clipboardWith([
      new File(['doc'], 'notes.pdf', { type: 'application/pdf' }),
    ], '同时粘贴的文本'));

    expect(handled).toBe(false);
    expect(onFiles).toHaveBeenCalledTimes(1);
    expect((onFiles.mock.calls[0][0] as File[])[0].name).toBe('notes.pdf');
  });

  it('ignores paste and drop while disabled', async () => {
    const onFiles = vi.fn();
    render(<MarkdownComposer value="" onChange={() => {}} onSendKey={() => {}} onFiles={onFiles}
      sendMode="shift-enter" height={null} disabled />);
    const root = screen.getByTestId('clarification-composer-input') as HTMLElement & {
      __composerEditor?: import('@tiptap/core').Editor;
    };

    expect(invokePaste(root.__composerEditor!, clipboardWith([
      new File(['img'], 'image.png', { type: 'image/png' }),
    ]))).toBe(false);
    expect(invokeDrop(root.__composerEditor!, {
      types: ['Files'], files: [new File(['pdf'], 'a.pdf')],
    })).toBe(false);
    expect(onFiles).not.toHaveBeenCalled();
  });

  it('forwards dropped files and directories, but ignores text drags', async () => {
    const onFiles = vi.fn();
    render(<MarkdownComposer value="" onChange={() => {}} onSendKey={() => {}} onFiles={onFiles}
      sendMode="shift-enter" height={null} />);
    const root = screen.getByTestId('clarification-composer-input') as HTMLElement & {
      __composerEditor?: import('@tiptap/core').Editor;
    };
    const editor = root.__composerEditor!;

    expect(invokeDrop(editor, { types: ['text/plain'], files: [] })).toBe(false);
    expect(onFiles).not.toHaveBeenCalled();

    const dropped = new File(['pdf'], 'dropped.pdf', { type: 'application/pdf' });
    expect(invokeDrop(editor, {
      types: ['Files'],
      files: [dropped],
      items: [{ kind: 'file', getAsFile: () => dropped, webkitGetAsEntry: () => ({ isDirectory: false }) }],
    })).toBe(true);
    expect(onFiles).toHaveBeenLastCalledWith([dropped], { containsDirectory: false });

    expect(invokeDrop(editor, {
      types: ['Files'],
      files: [],
      items: [{ kind: 'file', getAsFile: () => null, webkitGetAsEntry: () => ({ isDirectory: true }) }],
    })).toBe(true);
    expect(onFiles).toHaveBeenLastCalledWith([], { containsDirectory: true });

    expect(invokeDrop(editor, { types: ['Files'], files: [dropped] }, true)).toBe(false);
  });
});

describe('MarkdownComposer 历史召回', () => {
  function HistoryHarness({ history, disabled = false, historyKey = null }: {
    history: ComposerHistoryEntry[]; disabled?: boolean; historyKey?: string | number | null;
  }) {
    const [value, setValue] = useState('');
    return (
      <MarkdownComposer
        value={value}
        onChange={setValue}
        onSendKey={() => {}}
        history={history}
        historyKey={historyKey}
        sendMode="shift-enter"
        height={null}
        placeholder="输入消息..."
        disabled={disabled}
      />
    );
  }

  function editorRoot() {
    return screen.getByTestId('clarification-composer-input') as HTMLElement & {
      __composerEditor?: import('@tiptap/core').Editor;
    };
  }

  async function mount(history: Array<string | ComposerHistoryEntry>, disabled = false, historyKey: string | number | null = null) {
    const entries = history.map((item) => (typeof item === 'string' ? { text: item } : item));
    const view = render(<HistoryHarness history={entries} disabled={disabled} historyKey={historyKey} />);
    await screen.findByPlaceholderText('输入消息...');
    const pm = document.querySelector('.ProseMirror') as HTMLElement;
    const mirror = screen.getByTestId('clarification-composer-mirror') as HTMLTextAreaElement;
    return { view, pm, mirror };
  }

  function write(text: string) {
    act(() => {
      editorRoot().__composerEditor!.commands.setContent(text, true);
    });
  }

  function deferred<T>() {
    let resolve!: (value: T) => void;
    let reject!: (reason?: unknown) => void;
    const promise = new Promise<T>((res, rej) => { resolve = res; reject = rej; });
    return { promise, resolve, reject };
  }

  // 不期望被召回拦截的按键派发到容器根节点：仍会经过 capture 守卫，
  // 但不进入 ProseMirror 的 keymap（jsdom 没有布局，光标命令会抛错）。
  function pressOnRoot(init: KeyboardEventInit) {
    const event = new KeyboardEvent('keydown', { bubbles: true, cancelable: true, ...init });
    act(() => {
      editorRoot().dispatchEvent(event);
    });
    return event;
  }

  it('空输入框连续 ↑ 逐条回溯，↓ 回退到空', async () => {
    const { pm, mirror } = await mount(['第一条', '第二条']);

    fireEvent.keyDown(pm, { key: 'ArrowUp' });
    expect(mirror).toHaveValue('第二条');
    fireEvent.keyDown(pm, { key: 'ArrowUp' });
    expect(mirror).toHaveValue('第一条');
    // 已到最旧一条，继续 ↑ 保持不动
    fireEvent.keyDown(pm, { key: 'ArrowUp' });
    expect(mirror).toHaveValue('第一条');

    fireEvent.keyDown(pm, { key: 'ArrowDown' });
    expect(mirror).toHaveValue('第二条');
    fireEvent.keyDown(pm, { key: 'ArrowDown' });
    expect(mirror).toHaveValue('');
    // 回到空后 ↓ 不再有历史可退
    fireEvent.keyDown(pm, { key: 'ArrowDown' });
    expect(mirror).toHaveValue('');
  });

  it('输入框已有手动内容时 ↑/↓ 不触发召回', async () => {
    const { mirror } = await mount(['历史消息']);
    write('草稿内容');

    pressOnRoot({ key: 'ArrowUp' });
    expect(mirror).toHaveValue('草稿内容');
    pressOnRoot({ key: 'ArrowDown' });
    expect(mirror).toHaveValue('草稿内容');
  });

  it('召回后继续编辑即退出召回态，↑ 不再覆盖手动修改', async () => {
    const { pm, mirror } = await mount(['旧一', '旧二']);

    fireEvent.keyDown(pm, { key: 'ArrowUp' });
    expect(mirror).toHaveValue('旧二');
    write('旧二补充');
    pressOnRoot({ key: 'ArrowUp' });
    expect(mirror).toHaveValue('旧二补充');
  });

  it('历史为空时 ↑ 保持默认光标行为', async () => {
    const { mirror } = await mount([]);

    pressOnRoot({ key: 'ArrowUp' });
    expect(mirror).toHaveValue('');
  });

  it('带修饰键或处于 IME 组合期时 ↑ 不召回', async () => {
    const { mirror } = await mount(['历史消息']);

    pressOnRoot({ key: 'ArrowUp', shiftKey: true });
    expect(mirror).toHaveValue('');

    // jsdom 的 KeyboardEvent 不带 isComposing，构造后手工补上再派发。
    const composing = new KeyboardEvent('keydown', { key: 'ArrowUp', bubbles: true, cancelable: true });
    Object.defineProperty(composing, 'isComposing', { value: true });
    act(() => {
      editorRoot().dispatchEvent(composing);
    });
    expect(mirror).toHaveValue('');
  });

  it('禁用状态下 ↑ 不召回', async () => {
    const { mirror } = await mount(['历史消息'], true);

    pressOnRoot({ key: 'ArrowUp' });
    expect(mirror).toHaveValue('');
  });

  it('召回的文本可继续按发送键正常发送', async () => {
    const onSendKey = vi.fn();
    function SendHarness() {
      const [value, setValue] = useState('');
      return (
        <MarkdownComposer value={value} onChange={setValue} onSendKey={onSendKey}
          history={[{ text: '待发送的历史' }]} sendMode="enter" height={null} placeholder="输入消息..." />
      );
    }
    render(<SendHarness />);
    await screen.findByPlaceholderText('输入消息...');
    const pm = document.querySelector('.ProseMirror') as HTMLElement;

    fireEvent.keyDown(pm, { key: 'ArrowUp' });
    expect(screen.getByTestId('clarification-composer-mirror')).toHaveValue('待发送的历史');
    fireEvent.keyDown(pm, { key: 'Enter' });
    expect(onSendKey).toHaveBeenCalledTimes(1);
  });

  it('长消息召回先清空，取到全文后才写入，截断预览不落盘', async () => {
    const loaded = deferred<string>();
    const load = vi.fn(() => loaded.promise);
    const { pm, mirror } = await mount([{ text: '截断预览', load }]);

    fireEvent.keyDown(pm, { key: 'ArrowUp' });
    expect(mirror).toHaveValue('');
    expect(load).toHaveBeenCalledTimes(1);

    await act(async () => { loaded.resolve('完整的很长消息'); await loaded.promise; });
    await waitFor(() => expect(mirror).toHaveValue('完整的很长消息'));
  });

  it('连续导航时丢弃过期全文，只写入当前目标的全文', async () => {
    const first = deferred<string>();
    const second = deferred<string>();
    const { pm, mirror } = await mount([
      { text: 'A预览', load: () => first.promise },
      { text: 'B预览', load: () => second.promise },
    ]);

    fireEvent.keyDown(pm, { key: 'ArrowUp' });
    fireEvent.keyDown(pm, { key: 'ArrowUp' });
    expect(mirror).toHaveValue('');

    await act(async () => { second.resolve('B全文'); await second.promise; });
    expect(mirror).not.toHaveValue('B全文');

    await act(async () => { first.resolve('A全文'); await first.promise; });
    await waitFor(() => expect(mirror).toHaveValue('A全文'));
  });

  it('过期请求失败不会清掉当前加载中的请求', async () => {
    const first = deferred<string>();
    const second = deferred<string>();
    const { pm, mirror } = await mount([
      { text: 'A预览', load: () => first.promise },
      { text: 'B预览', load: () => second.promise },
    ]);

    fireEvent.keyDown(pm, { key: 'ArrowUp' });
    fireEvent.keyDown(pm, { key: 'ArrowUp' });
    await act(async () => {
      second.reject(new Error('stale failure'));
      await second.promise.catch(() => undefined);
    });
    await act(async () => { first.resolve('A全文'); await first.promise; });
    await waitFor(() => expect(mirror).toHaveValue('A全文'));
  });

  it('全文加载失败时保持空输入，仍可继续向更早回溯', async () => {
    let rejected = false;
    const load = vi.fn(() => Promise.reject(new Error('load failed')).catch((error: unknown) => {
      rejected = true;
      throw error;
    }));
    const { pm, mirror } = await mount([{ text: '较早短文' }, { text: '长消息预览', load }]);

    fireEvent.keyDown(pm, { key: 'ArrowUp' });
    await waitFor(() => expect(rejected).toBe(true));
    expect(mirror).toHaveValue('');

    fireEvent.keyDown(pm, { key: 'ArrowUp' });
    expect(mirror).toHaveValue('较早短文');
  });

  it('全文加载期间编辑输入会丢弃在途结果，不覆盖手动内容', async () => {
    const loaded = deferred<string>();
    const { pm, mirror } = await mount([{ text: '长消息预览', load: () => loaded.promise }]);

    fireEvent.keyDown(pm, { key: 'ArrowUp' });
    write('手动补充');
    await act(async () => { loaded.resolve('旧会话全文'); await loaded.promise; });
    expect(mirror).toHaveValue('手动补充');
  });

  it('切换会话后丢弃上一会话的在途召回', async () => {
    const loaded = deferred<string>();
    function SwitchHarness() {
      const [key, setKey] = useState<string | number>(1);
      const [value, setValue] = useState('');
      return (
        <>
          <button type="button" onClick={() => setKey(2)}>switch</button>
          <MarkdownComposer value={value} onChange={setValue} onSendKey={() => {}}
            history={[{ text: '长消息预览', load: () => loaded.promise }]} historyKey={key}
            sendMode="shift-enter" height={null} placeholder="输入消息..." />
        </>
      );
    }
    render(<SwitchHarness />);
    await screen.findByPlaceholderText('输入消息...');
    const pm = document.querySelector('.ProseMirror') as HTMLElement;
    const mirror = screen.getByTestId('clarification-composer-mirror') as HTMLTextAreaElement;

    fireEvent.keyDown(pm, { key: 'ArrowUp' });
    fireEvent.click(screen.getByText('switch'));
    await act(async () => { loaded.resolve('旧会话全文'); await loaded.promise; });
    expect(mirror).toHaveValue('');
  });
});
