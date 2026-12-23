import { afterEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { i18n } from '@/shared/i18n';
import { StepEditorModal, type StepEditorModalProps } from './StepEditorModal';
import type { SdlcStep } from '../../api';

function makeStep(overrides: Partial<SdlcStep> = {}): SdlcStep {
  return {
    id: '10', sdlcId: '1', stepOrder: 1, name: '检查步骤', kind: 'analysis',
    instructionMd: '执行检查', checklistJson: null, gatePolicyJson: null,
    required: true, timeoutSeconds: null, retryBudget: null,
    ...overrides,
  };
}

function renderModal(overrides: Partial<StepEditorModalProps> = {}) {
  const mocks = {
    onClose: vi.fn(),
    onSubmit: vi.fn(),
    onDisableFlow: vi.fn(async () => true),
  };
  const props: StepEditorModalProps = {
    open: true,
    mode: 'edit',
    step: makeStep(),
    sdlcStatus: 'DRAFT',
    canWriteSdlc: true,
    saving: false,
    ...mocks,
    ...overrides,
  };
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const view = render(
    <QueryClientProvider client={queryClient}>
      <StepEditorModal {...props} />
    </QueryClientProvider>,
  );
  return { props, mocks, ...view };
}

function dialog() {
  return screen.getByRole('dialog');
}

function batchPanel() {
  return document.getElementById('se-batch-panel') as HTMLElement;
}

afterEach(async () => {
  cleanup();
  await i18n.changeLanguage('zh-CN');
});

describe('StepEditorModal form and checklist', () => {
  it('creates a step with inline checklist editing and []/{} JSON', async () => {
    const { mocks } = renderModal({ mode: 'create', step: null });
    expect(within(dialog()).getByText('新建步骤')).toBeInTheDocument();
    fireEvent.change(within(dialog()).getByLabelText('步骤名称'), { target: { value: ' 新步骤 ' } });
    fireEvent.change(within(dialog()).getByLabelText('执行说明'), { target: { value: '做点什么' } });
    fireEvent.click(within(dialog()).getByRole('button', { name: /添加检查项/ }));
    const input = within(dialog()).getByLabelText('第 1 项检查内容，点击编辑');
    expect(input.tagName).toBe('INPUT');
    fireEvent.change(input, { target: { value: '第一项' } });
    fireEvent.keyDown(input, { key: 'Enter' });
    expect(within(dialog()).getByRole('button', { name: '第 1 项检查内容，点击编辑' })).toHaveTextContent('第一项');
    fireEvent.click(within(dialog()).getByRole('button', { name: '保存步骤' }));
    await waitFor(() => expect(mocks.onSubmit).toHaveBeenCalledTimes(1));
    expect(mocks.onSubmit).toHaveBeenCalledWith({
      name: '新步骤', kind: 'analysis', instructionMd: '做点什么', required: true,
      checklistJson: JSON.stringify([{ id: 'cl_1', text: '第一项' }]), gatePolicyJson: '{}',
    });
  });

  it('commits on blur, reverts on Escape, and expands to a multi-line editor', () => {
    renderModal({ step: makeStep({ checklistJson: JSON.stringify([{ id: 'one', text: '原始内容' }]) }) });
    const textButton = () => screen.getByRole('button', { name: '第 1 项检查内容，点击编辑' });

    fireEvent.click(textButton());
    let input = screen.getByLabelText('第 1 项检查内容，点击编辑');
    fireEvent.change(input, { target: { value: '被修改' } });
    fireEvent.keyDown(input, { key: 'Escape' });
    expect(textButton()).toHaveTextContent('原始内容');

    fireEvent.click(textButton());
    input = screen.getByLabelText('第 1 项检查内容，点击编辑');
    fireEvent.change(input, { target: { value: '失焦提交' } });
    fireEvent.blur(input);
    expect(textButton()).toHaveTextContent('失焦提交');

    fireEvent.click(textButton());
    fireEvent.click(screen.getByRole('button', { name: '展开多行编辑' }));
    const expanded = screen.getByLabelText('第 1 项检查内容，点击编辑');
    expect(expanded.tagName).toBe('TEXTAREA');
    fireEvent.change(expanded, { target: { value: '第一行\n第二行' } });
    fireEvent.keyDown(expanded, { key: 'Enter' });
    expect(screen.getByLabelText('第 1 项检查内容，点击编辑').tagName).toBe('TEXTAREA');
    fireEvent.keyDown(expanded, { key: 'Enter', ctrlKey: true });
    expect(textButton().tagName).toBe('BUTTON');
    expect(textButton()).toHaveTextContent('第一行');

    fireEvent.click(textButton());
    fireEvent.click(screen.getByRole('button', { name: '展开多行编辑' }));
    const collapsed = screen.getByLabelText('第 1 项检查内容，点击编辑');
    expect(collapsed.tagName).toBe('TEXTAREA');
    fireEvent.click(screen.getByRole('button', { name: '收起为单行' }));
    expect(screen.getByLabelText('第 1 项检查内容，点击编辑').tagName).toBe('INPUT');
  });

  it('resizes the expanded textarea with content up to 240px and saves multiline text', async () => {
    const scrollSpy = vi.spyOn(HTMLElement.prototype, 'scrollHeight', 'get').mockImplementation(function (this: HTMLElement) {
      if (!(this instanceof HTMLTextAreaElement)) return 0;
      return Math.max(30, this.value.split('\n').length * 20 + 10);
    });
    try {
      const { mocks } = renderModal({ step: makeStep({ checklistJson: JSON.stringify([{ id: 'one', text: '短文本' }]) }) });
      fireEvent.click(screen.getByRole('button', { name: '第 1 项检查内容，点击编辑' }));
      fireEvent.click(screen.getByRole('button', { name: '展开多行编辑' }));
      const area = screen.getByLabelText('第 1 项检查内容，点击编辑') as HTMLTextAreaElement;
      expect(area.tagName).toBe('TEXTAREA');
      expect(area.style.height).toBe('32px');
      expect(area.style.overflowY).toBe('hidden');

      fireEvent.change(area, { target: { value: '第一行\n第二行' } });
      expect(area.style.height).toBe('52px');
      expect(area.style.overflowY).toBe('hidden');
      fireEvent.change(area, { target: { value: '第一行\n第二行\n第三行\n第四行' } });
      expect(area.style.height).toBe('92px');

      const longText = Array.from({ length: 20 }, (_, index) => `line ${index + 1}`).join('\n');
      fireEvent.change(area, { target: { value: longText } });
      expect(area.style.height).toBe('240px');
      expect(area.style.overflowY).toBe('auto');

      fireEvent.change(area, { target: { value: '只剩一行' } });
      expect(area.style.height).toBe('32px');
      expect(area.style.overflowY).toBe('hidden');

      fireEvent.change(area, { target: { value: '保留\n多行内容' } });
      fireEvent.keyDown(area, { key: 'Enter', ctrlKey: true });
      fireEvent.click(within(dialog()).getByRole('button', { name: '保存步骤' }));
      await waitFor(() => expect(mocks.onSubmit).toHaveBeenCalledTimes(1));
      expect(mocks.onSubmit.mock.calls[0][0]).toMatchObject({
        checklistJson: JSON.stringify([{ id: 'one', text: '保留\n多行内容' }]),
      });
    } finally {
      scrollSpy.mockRestore();
    }
  });

  it('restores focus to the editor after toggling expanded mode', async () => {
    renderModal({ step: makeStep({ checklistJson: JSON.stringify([{ id: 'one', text: '原值' }]) }) });
    fireEvent.click(screen.getByRole('button', { name: '第 1 项检查内容，点击编辑' }));
    fireEvent.mouseDown(screen.getByRole('button', { name: '展开多行编辑' }));
    fireEvent.click(screen.getByRole('button', { name: '展开多行编辑' }));
    const area = screen.getByLabelText('第 1 项检查内容，点击编辑');
    expect(area.tagName).toBe('TEXTAREA');
    await waitFor(() => expect(document.activeElement).toBe(area));

    fireEvent.mouseDown(screen.getByRole('button', { name: '收起为单行' }));
    fireEvent.click(screen.getByRole('button', { name: '收起为单行' }));
    const collapsed = screen.getByLabelText('第 1 项检查内容，点击编辑');
    expect(collapsed.tagName).toBe('INPUT');
    await waitFor(() => expect(document.activeElement).toBe(collapsed));
  });

  it('clears applied legacy warnings after a subsequent clean JSON apply', () => {
    renderModal({ step: makeStep({ checklistJson: JSON.stringify([{ id: 'a', text: 'A' }]) }) });
    expect(screen.queryByText(/旧版纯文本检查项已转为可编辑条目/)).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: '直接编辑' }));
    fireEvent.change(screen.getByLabelText('checklistJson'), { target: { value: '["旧项"]' } });
    fireEvent.click(screen.getByRole('button', { name: '应用到表单' }));
    expect(screen.getByText(/旧版纯文本检查项已转为可编辑条目/)).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: '直接编辑' }));
    fireEvent.change(screen.getByLabelText('checklistJson'), { target: { value: JSON.stringify([{ id: 'a', text: '新项' }]) } });
    fireEvent.click(screen.getByRole('button', { name: '应用到表单' }));
    expect(screen.queryByText(/旧版纯文本检查项已转为可编辑条目/)).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: '第 1 项检查内容，点击编辑' })).toHaveTextContent('新项');
  });

  it('ignores IME composition key events and keeps a single editing position', () => {
    renderModal({
      step: makeStep({ checklistJson: JSON.stringify([{ id: 'one', text: '第一项' }, { id: 'two', text: '第二项' }]) }),
    });
    fireEvent.click(screen.getByRole('button', { name: '第 1 项检查内容，点击编辑' }));
    const composing = screen.getByLabelText('第 1 项检查内容，点击编辑');
    fireEvent.keyDown(composing, { key: 'Enter', isComposing: true });
    expect(screen.getByLabelText('第 1 项检查内容，点击编辑').tagName).toBe('INPUT');

    fireEvent.click(screen.getByRole('button', { name: '第 2 项检查内容，点击编辑' }));
    expect(screen.getByLabelText('第 2 项检查内容，点击编辑').tagName).toBe('INPUT');
    expect(screen.getByRole('button', { name: '第 1 项检查内容，点击编辑' }).tagName).toBe('BUTTON');
  });

  it('edits IDs, validates duplicates, and auto-focuses the invalid field', async () => {
    const { mocks } = renderModal({
      step: makeStep({ checklistJson: JSON.stringify([{ id: 'first', text: 'A' }, { id: 'second', text: 'B' }]) }),
    });
    fireEvent.click(screen.getByRole('button', { name: '第 2 项 ID second，点击编辑' }));
    const secondIdInput = screen.getByLabelText('第 2 项 ID second，点击编辑');
    fireEvent.change(secondIdInput, { target: { value: 'first' } });
    fireEvent.keyDown(secondIdInput, { key: 'Enter' });
    fireEvent.click(within(dialog()).getByRole('button', { name: '保存步骤' }));
    expect(await screen.findByText('第 2 项：ID 重复，请使用唯一 ID')).toBeInTheDocument();
    expect(screen.getByText('第 1 项：ID 重复，请使用唯一 ID')).toBeInTheDocument();
    const firstIdInput = screen.getByLabelText('第 1 项 ID first，点击编辑');
    expect(firstIdInput.tagName).toBe('INPUT');
    await waitFor(() => expect(document.activeElement).toBe(firstIdInput));
    fireEvent.click(screen.getByRole('button', { name: '第 2 项 ID first，点击编辑' }));
    const idInput = screen.getByLabelText('第 2 项 ID first，点击编辑');
    expect(idInput.tagName).toBe('INPUT');
    fireEvent.change(idInput, { target: { value: 'unique' } });
    fireEvent.keyDown(idInput, { key: 'Enter' });
    fireEvent.click(within(dialog()).getByRole('button', { name: '保存步骤' }));
    await waitFor(() => expect(mocks.onSubmit).toHaveBeenCalledTimes(1));
    expect(JSON.parse((mocks.onSubmit.mock.calls[0][0] as { checklistJson: string }).checklistJson)).toEqual([
      { id: 'first', text: 'A' }, { id: 'unique', text: 'B' },
    ]);
  });

  it('adds and removes checklist exceptions and validates the condition', async () => {
    const { mocks } = renderModal({
      step: makeStep({ checklistJson: JSON.stringify([{ id: 'a', text: 'A' }]) }),
    });
    fireEvent.click(screen.getByTitle('＋ 例外'));
    const condInput = screen.getByLabelText('第 1 项例外条件，点击编辑');
    expect(condInput.tagName).toBe('INPUT');
    fireEvent.click(within(dialog()).getByRole('button', { name: '保存步骤' }));
    expect(await screen.findByText('第 1 项：填写例外条件，或移除例外')).toBeInTheDocument();
    await waitFor(() => expect(document.activeElement).toBe(screen.getByLabelText('第 1 项例外条件，点击编辑')));
    fireEvent.change(condInput, { target: { value: '只在返工时' } });
    fireEvent.keyDown(condInput, { key: 'Enter' });
    expect(screen.getByRole('button', { name: '第 1 项例外条件，点击编辑' })).toHaveTextContent('只在返工时');
    fireEvent.click(screen.getByRole('button', { name: '保存步骤' }));
    await waitFor(() => expect(mocks.onSubmit).toHaveBeenCalledTimes(1));
    expect(JSON.parse((mocks.onSubmit.mock.calls[0][0] as { checklistJson: string }).checklistJson)).toEqual([
      { id: 'a', text: 'A', allowNotApplicable: true, notApplicableWhen: '只在返工时' },
    ]);
  });

  it('removes checklist items and clears the exception keys', async () => {
    const { mocks } = renderModal({
      step: makeStep({
        checklistJson: JSON.stringify([
          { id: 'a', text: 'A', allowNotApplicable: true, notApplicableWhen: '条件' },
          { id: 'b', text: 'B' },
        ]),
      }),
    });
    fireEvent.click(screen.getByRole('button', { name: '移除' }));
    expect(screen.queryByLabelText('第 1 项例外条件，点击编辑')).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: '删除第 2 项' }));
    expect(screen.queryByText('B')).not.toBeInTheDocument();
    fireEvent.click(within(dialog()).getByRole('button', { name: '保存步骤' }));
    await waitFor(() => expect(mocks.onSubmit).toHaveBeenCalledTimes(1));
    expect(JSON.parse((mocks.onSubmit.mock.calls[0][0] as { checklistJson: string }).checklistJson)).toEqual([
      { id: 'a', text: 'A' },
    ]);
  });

  it('previews and appends batch-pasted items and blocks saving pending text', async () => {
    const { mocks } = renderModal({ step: makeStep({ checklistJson: JSON.stringify([{ id: 'cl_1', text: '已有' }]) }) });
    fireEvent.click(screen.getByRole('button', { name: '批量粘贴' }));
    const batchText = within(batchPanel()).getByLabelText('粘贴检查清单');
    fireEvent.change(batchText, { target: { value: '- alpha\n1. beta\n\n• gamma' } });
    expect(within(batchPanel()).getAllByRole('listitem')).toHaveLength(3);
    expect(within(batchPanel()).getByText('3 项待添加')).toBeInTheDocument();
    fireEvent.click(within(batchPanel()).getByRole('button', { name: '添加到清单' }));
    expect(screen.queryByLabelText('粘贴检查清单')).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: '第 2 项 ID cl_2，点击编辑' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '第 3 项 ID cl_3，点击编辑' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '第 4 项 ID cl_4，点击编辑' })).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: '批量粘贴' }));
    fireEvent.change(within(batchPanel()).getByLabelText('粘贴检查清单'), { target: { value: 'pending' } });
    fireEvent.click(within(dialog()).getByRole('button', { name: '保存步骤' }));
    expect(within(batchPanel()).getByText('清单尚未添加，请添加或取消后再保存')).toBeInTheDocument();
    expect(mocks.onSubmit).not.toHaveBeenCalled();
    fireEvent.click(within(batchPanel()).getByRole('button', { name: '取消' }));
    fireEvent.click(within(dialog()).getByRole('button', { name: '保存步骤' }));
    await waitFor(() => expect(mocks.onSubmit).toHaveBeenCalledTimes(1));
    expect(JSON.parse((mocks.onSubmit.mock.calls[0][0] as { checklistJson: string }).checklistJson)).toHaveLength(4);
  });

  it('shows checklistRequired gate warnings without blocking saves', async () => {
    const { mocks } = renderModal({ step: makeStep({ gatePolicyJson: '{"checklistRequired":true}' }) });
    expect(screen.getByText('已开启「完成检查项后才可通过」，但清单为空，步骤无法完成。')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /添加检查项/ }));
    const input = screen.getByLabelText('第 1 项检查内容，点击编辑');
    fireEvent.change(input, { target: { value: '完成项' } });
    fireEvent.keyDown(input, { key: 'Enter' });
    expect(screen.queryByText('已开启「完成检查项后才可通过」，但清单为空，步骤无法完成。')).not.toBeInTheDocument();
    fireEvent.click(within(dialog()).getByRole('button', { name: '保存步骤' }));
    await waitFor(() => expect(mocks.onSubmit).toHaveBeenCalledTimes(1));
    expect(JSON.parse((mocks.onSubmit.mock.calls[0][0] as { gatePolicyJson: string }).gatePolicyJson))
      .toEqual({ checklistRequired: true });
  });

  it('edits basic kind/required, toggles checklist gate, closes batch, edits exceptions and navigates sections', async () => {
    const { mocks } = renderModal({
      step: makeStep({ checklistJson: JSON.stringify([{ id: 'a', text: 'A' }]) }),
    });
    const nav = screen.getByTestId('step-editor-section-nav');
    fireEvent.click(within(nav).getByRole('button', { name: /高级设置/ }));
    expect(within(nav).getByRole('button', { name: /高级设置/ })).toHaveAttribute('aria-current', 'location');

    fireEvent.change(screen.getByLabelText('类型'), { target: { value: 'test' } });
    const requiredSwitch = screen.getByRole('switch', { name: '步骤必须执行' });
    expect(requiredSwitch).toHaveAttribute('aria-checked', 'true');
    fireEvent.click(requiredSwitch);
    expect(requiredSwitch).toHaveAttribute('aria-checked', 'false');

    const gateSwitch = screen.getByRole('switch', { name: '完成检查项后才可通过' });
    expect(gateSwitch).toHaveAttribute('aria-checked', 'false');
    fireEvent.click(gateSwitch);
    expect(gateSwitch).toHaveAttribute('aria-checked', 'true');

    fireEvent.click(screen.getByRole('button', { name: '批量粘贴' }));
    expect(within(batchPanel()).getByLabelText('粘贴检查清单')).toBeInTheDocument();
    fireEvent.click(within(batchPanel()).getByRole('button', { name: '关闭批量粘贴' }));
    expect(document.getElementById('se-batch-panel')).toBeNull();

    fireEvent.click(screen.getByTitle('＋ 例外'));
    const condInput = screen.getByLabelText('第 1 项例外条件，点击编辑');
    fireEvent.change(condInput, { target: { value: '条件A' } });
    fireEvent.keyDown(condInput, { key: 'Enter' });
    fireEvent.click(screen.getByRole('button', { name: '第 1 项例外条件，点击编辑' }));
    const condEditing = screen.getByLabelText('第 1 项例外条件，点击编辑');
    expect(condEditing.tagName).toBe('INPUT');
    fireEvent.change(condEditing, { target: { value: '条件B' } });
    fireEvent.keyDown(condEditing, { key: 'Enter' });
    fireEvent.click(within(dialog()).getByRole('button', { name: '保存步骤' }));
    await waitFor(() => expect(mocks.onSubmit).toHaveBeenCalledTimes(1));
    expect(mocks.onSubmit).toHaveBeenCalledWith(expect.objectContaining({
      kind: 'test',
      required: false,
      checklistJson: JSON.stringify([{ id: 'a', text: 'A', allowNotApplicable: true, notApplicableWhen: '条件B' }]),
      gatePolicyJson: JSON.stringify({ checklistRequired: true }),
    }));
  });

  it('cancels an active checklist edit on document Escape and keeps editing through expand mousedown', () => {
    renderModal({ step: makeStep({ checklistJson: JSON.stringify([{ id: 'a', text: '原值' }]) }) });
    fireEvent.click(screen.getByRole('button', { name: '第 1 项检查内容，点击编辑' }));
    const input = screen.getByLabelText('第 1 项检查内容，点击编辑');
    fireEvent.change(input, { target: { value: '改了' } });
    fireEvent.keyDown(document, { key: 'Escape' });
    expect(screen.getByRole('button', { name: '第 1 项检查内容，点击编辑' })).toHaveTextContent('原值');

    fireEvent.click(screen.getByRole('button', { name: '第 1 项检查内容，点击编辑' }));
    const expandButton = screen.getByRole('button', { name: '展开多行编辑' });
    fireEvent.mouseDown(expandButton);
    fireEvent.click(expandButton);
    expect(screen.getByLabelText('第 1 项检查内容，点击编辑').tagName).toBe('TEXTAREA');
  });

  it('shows the checklistDisabled hint when items exist without checklistRequired', () => {
    renderModal({ step: makeStep({ checklistJson: JSON.stringify([{ id: 'a', text: 'A' }]) }) });
    expect(screen.getByText('「完成检查项后才可通过」未开启，这份清单不阻止步骤完成。')).toBeInTheDocument();
  });
});

describe('StepEditorModal rules and raw JSON', () => {
  it('serializes artifacts, commands, askWhenUnclear and preserves unknown keys', async () => {
    const { mocks } = renderModal({
      step: makeStep({
        checklistJson: JSON.stringify([{ id: 'tests', text: '测试通过' }]),
        gatePolicyJson: JSON.stringify({ passCriteria: 'keep', askWhenUnclearGuidance: 'drop' }),
      }),
    });
    fireEvent.click(screen.getByRole('switch', { name: '必须产出指定文件或目录' }));
    const artifactInput = screen.getByLabelText('新增必需产物路径');
    fireEvent.change(artifactInput, { target: { value: 'evidence/' } });
    fireEvent.keyDown(artifactInput, { key: 'Enter' });
    fireEvent.change(artifactInput, { target: { value: 'evidence/' } });
    fireEvent.keyDown(artifactInput, { key: 'Enter' });
    fireEvent.change(artifactInput, { target: { value: 'docs/design.md' } });
    fireEvent.keyDown(artifactInput, { key: 'Enter' });
    expect(screen.getAllByRole('button', { name: /移除产物路径/ })).toHaveLength(2);

    fireEvent.click(screen.getByRole('switch', { name: '完成前自动跑检查命令' }));
    fireEvent.click(screen.getByRole('button', { name: /添加命令/ }));
    fireEvent.change(screen.getByLabelText('第 1 条命令'), { target: { value: 'npm run test:run' } });
    fireEvent.change(screen.getByLabelText('第 1 条命令的工作目录'), { target: { value: ' frontend ' } });
    fireEvent.change(screen.getByLabelText('第 1 条命令的超时秒数'), { target: { value: '900' } });
    fireEvent.change(screen.getByLabelText('第 1 条命令跳过的检查项'), { target: { value: 'tests' } });
    fireEvent.click(screen.getByRole('button', { name: /添加命令/ }));
    fireEvent.change(screen.getByLabelText('第 2 条命令'), { target: { value: 'node --test' } });

    fireEvent.click(screen.getByRole('switch', { name: '允许数字人提问' }));
    fireEvent.change(screen.getByLabelText('超时（秒）'), { target: { value: '120' } });
    fireEvent.change(screen.getByLabelText('重试预算'), { target: { value: '0' } });
    fireEvent.click(within(dialog()).getByRole('button', { name: '保存步骤' }));
    await waitFor(() => expect(mocks.onSubmit).toHaveBeenCalledTimes(1));
    const payload = mocks.onSubmit.mock.calls[0][0] as Record<string, unknown>;
    expect(JSON.parse(payload.gatePolicyJson as string)).toEqual({
      passCriteria: 'keep',
      requiredArtifacts: ['evidence/', 'docs/design.md'],
      verificationCommands: [
        { argv: ['npm', 'run', 'test:run'], cwd: 'frontend', timeoutSeconds: 900, whenChecklistItem: 'tests' },
        { argv: ['node', '--test'] },
      ],
      askWhenUnclear: true,
    });
    expect(payload).toMatchObject({ timeoutSeconds: 120, retryBudget: 0 });
  });

  it('validates command fields and focuses the first issue from the footer summary', async () => {
    renderModal({
      step: makeStep({
        checklistJson: JSON.stringify([{ id: 'tests', text: '测试通过' }]),
        gatePolicyJson: JSON.stringify({ verificationCommands: [{ argv: ['x'] }] }),
      }),
    });
    fireEvent.change(screen.getByLabelText('第 1 条命令'), { target: { value: '' } });
    fireEvent.change(screen.getByLabelText('第 1 条命令的超时秒数'), { target: { value: '-2' } });
    fireEvent.change(screen.getByLabelText('第 1 条命令跳过的检查项'), { target: { value: 'tests' } });
    fireEvent.click(screen.getByRole('button', { name: '删除第 1 项' }));
    fireEvent.click(within(dialog()).getByRole('button', { name: '保存步骤' }));
    expect(await screen.findByText('第 1 条命令：命令不能为空')).toBeInTheDocument();
    expect(screen.getByText('第 1 条命令：超时应为大于 0 的整数')).toBeInTheDocument();
    expect(screen.getByText('第 1 条命令：所选检查项已不存在')).toBeInTheDocument();
    const summary = screen.getByRole('button', { name: /有 \d+ 处需要修改/ });
    fireEvent.click(summary);
    const commandInput = document.getElementById('se-cmd-text-0') as HTMLElement;
    await waitFor(() => expect(document.activeElement).toBe(commandInput));
  });

  it('serializes git delivery, validates repositories, and supports CHANGED scope', async () => {
    server.use(http.get('/api/repos', () => HttpResponse.json({
      success: true,
      data: {
        list: [
          { id: 1, name: 'auto-wonder', url: 'u', defaultBranch: 'master', description: null, scanStatus: null, version: 1, gmtCreate: '' },
          { id: 2, name: 'auto-wonder-client-runtime', url: 'u', defaultBranch: 'master', description: null, scanStatus: null, version: 1, gmtCreate: '' },
        ],
        total: 2,
        pageNum: 1,
        pageSize: 100,
      },
    })));
    const { mocks } = renderModal({ step: makeStep({ checklistJson: JSON.stringify([{ id: 'tests', text: '测试通过' }]) }) });
    fireEvent.click(screen.getByRole('switch', { name: '代码要提交到正确分支' }));
    fireEvent.click(screen.getByRole('button', { name: '保存步骤' }));
    expect(await screen.findByText('指定至少一个仓库，或改为「仅改动仓库」')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: '仅改动仓库' }));
    fireEvent.change(screen.getByLabelText('交付分支要求'), { target: { value: 'SOURCE_DELIVERY_OR_CURRENT' } });
    fireEvent.click(screen.getByRole('switch', { name: '远端分支必须已推送' }));
    fireEvent.click(within(dialog()).getByRole('button', { name: '保存步骤' }));
    await waitFor(() => expect(mocks.onSubmit).toHaveBeenCalledTimes(1));
    expect(JSON.parse((mocks.onSubmit.mock.calls[0][0] as { gatePolicyJson: string }).gatePolicyJson)).toEqual({
      gitDelivery: { scope: 'CHANGED', branch: 'SOURCE_DELIVERY_OR_CURRENT', requireRemoteHead: true },
    });
  });

  it('selects repositories with search, preserves unknown stored repositories, and serializes the branch', async () => {
    server.use(http.get('/api/repos', () => HttpResponse.json({
      success: true,
      data: {
        list: [
          { id: 1, name: 'auto-wonder', url: 'u', defaultBranch: 'master', description: null, scanStatus: null, version: 1, gmtCreate: '' },
          { id: 2, name: 'auto-wonder-client-runtime', url: 'u', defaultBranch: 'master', description: null, scanStatus: null, version: 1, gmtCreate: '' },
        ],
        total: 2,
        pageNum: 1,
        pageSize: 100,
      },
    })));
    const { mocks } = renderModal({
      step: makeStep({ gatePolicyJson: JSON.stringify({ gitDelivery: { repositories: ['legacy-repo'], nestedGit: 'keep' } }) }),
    });
    expect(screen.getByRole('button', { name: '移除仓库 legacy-repo' })).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /选择仓库|继续选择/ }));
    expect(await screen.findByRole('checkbox', { name: 'auto-wonder' })).toBeInTheDocument();
    expect(screen.getAllByText('（不在列表）').length).toBeGreaterThan(0);
    fireEvent.click(screen.getByRole('checkbox', { name: 'auto-wonder' }));
    fireEvent.change(screen.getByLabelText('搜索仓库'), { target: { value: 'runtime' } });
    expect(screen.queryByRole('checkbox', { name: 'auto-wonder' })).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: '移除仓库 auto-wonder' })).toBeInTheDocument();
    fireEvent.change(screen.getByLabelText('搜索仓库'), { target: { value: 'nothing' } });
    expect(screen.getByText('无匹配仓库。')).toBeInTheDocument();
    fireEvent.change(screen.getByLabelText('搜索仓库'), { target: { value: '' } });
    fireEvent.change(screen.getByLabelText('交付分支要求'), { target: { value: 'SOURCE_DELIVERY' } });
    fireEvent.change(screen.getByLabelText('分支名匹配规则'), { target: { value: ' release/* ' } });
    fireEvent.click(screen.getByRole('switch', { name: '远端分支必须已推送' }));
    fireEvent.click(screen.getByRole('button', { name: '移除仓库 legacy-repo' }));

    fireEvent.click(screen.getByRole('switch', { name: '代码要提交到正确分支' }));
    expect(screen.queryByRole('button', { name: '移除仓库 auto-wonder' })).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('switch', { name: '代码要提交到正确分支' }));
    expect(screen.getByRole('button', { name: '移除仓库 auto-wonder' })).toBeInTheDocument();

    fireEvent.click(within(dialog()).getByRole('button', { name: '保存步骤' }));
    await waitFor(() => expect(mocks.onSubmit).toHaveBeenCalledTimes(1));
    expect(JSON.parse((mocks.onSubmit.mock.calls[0][0] as { gatePolicyJson: string }).gatePolicyJson)).toEqual({
      gitDelivery: {
        repositories: ['auto-wonder'], branch: 'SOURCE_DELIVERY', branchPattern: 'release/*', requireRemoteHead: true,
        nestedGit: 'keep',
      },
    });
  });

  it('shows repository load failures with a retry action', async () => {
    let calls = 0;
    server.use(http.get('/api/repos', () => {
      calls += 1;
      if (calls === 1) return HttpResponse.json({ success: false, message: 'boom' }, { status: 500 });
      return HttpResponse.json({
        success: true,
        data: {
          list: [{ id: 1, name: 'auto-wonder', url: 'u', defaultBranch: 'master', description: null, scanStatus: null, version: 1, gmtCreate: '' }],
          total: 1,
          pageNum: 1,
          pageSize: 100,
        },
      });
    }));
    renderModal({ step: makeStep({ gatePolicyJson: JSON.stringify({ gitDelivery: { repositories: ['legacy-repo'] } }) }) });
    fireEvent.click(screen.getByRole('button', { name: /选择仓库|继续选择/ }));
    await waitFor(() => expect(screen.getByText('仓库列表加载失败')).toBeInTheDocument());
    fireEvent.click(screen.getByRole('button', { name: '重试' }));
    expect(await screen.findByRole('checkbox', { name: 'auto-wonder' })).toBeInTheDocument();
    expect(screen.queryByText('仓库列表加载失败')).not.toBeInTheDocument();
  });

  it('removes selected approvers and shows fallback labels for stored unknown approvers', async () => {
    server.use(http.get('/api/workspaces/current/members', () => HttpResponse.json({ success: true, data: [] })));
    const { mocks } = renderModal({
      step: makeStep({
        gatePolicyJson: JSON.stringify({
          humanApprovalRequired: true,
          humanApprovers: { includeCreator: false, userIds: [999], identityTags: ['外部标签'], fallbackApprover: 'owner' },
        }),
      }),
    });
    expect(screen.getByText('999')).toBeInTheDocument();
    expect(screen.getByText('外部标签')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: '移除审批人 999' }));
    expect(screen.queryByText('999')).not.toBeInTheDocument();
    expect(screen.getByText('外部标签')).toBeInTheDocument();
    fireEvent.click(within(dialog()).getByRole('button', { name: '保存步骤' }));
    await waitFor(() => expect(mocks.onSubmit).toHaveBeenCalledTimes(1));
    expect(JSON.parse((mocks.onSubmit.mock.calls[0][0] as { gatePolicyJson: string }).gatePolicyJson)).toEqual({
      humanApprovers: { includeCreator: false, userIds: [], identityTags: ['外部标签'], fallbackApprover: 'owner' },
      humanApprovalRequired: true,
    });
  });

  it('picks approvers across searches, filters read-only members, and serializes per C5', async () => {
    server.use(
      http.get('/api/workspaces/current/members', () => HttpResponse.json({
        success: true,
        data: [
          { userId: 2, nickname: '审批成员甲', username: 'a', email: '', joinedAt: '', owner: false, accessLevel: 'READ_WRITE', identityTags: ['验收'], roleId: 1, roleCode: null, roleName: null, readOnlyDomains: [] },
          { userId: 3, nickname: '只读成员', username: 'b', email: '', joinedAt: '', owner: false, accessLevel: 'READ_ONLY', identityTags: ['只读标签'], roleId: 1, roleCode: null, roleName: null, readOnlyDomains: [] },
        ],
      })),
    );
    const { mocks } = renderModal({
      step: makeStep({ gatePolicyJson: JSON.stringify({ humanApprovalRequired: true }) }),
    });
    expect(screen.queryByText('工单创建人')).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: '＋ 选择成员 / 标签' }));
    expect(await screen.findByRole('checkbox', { name: '审批成员甲' })).toBeInTheDocument();
    expect(screen.queryByRole('checkbox', { name: '只读成员' })).not.toBeInTheDocument();
    expect(screen.getByRole('checkbox', { name: '身份标签 · 只读标签' })).toBeInTheDocument();
    fireEvent.click(screen.getByRole('checkbox', { name: '工单创建人' }));
    fireEvent.click(screen.getByRole('checkbox', { name: '审批成员甲' }));
    fireEvent.click(screen.getByRole('checkbox', { name: '身份标签 · 验收' }));
    fireEvent.change(screen.getByLabelText('搜索审批人'), { target: { value: '审批' } });
    expect(screen.getByRole('button', { name: '移除审批人 工单创建人' })).toBeInTheDocument();
    fireEvent.change(screen.getByLabelText('搜索审批人'), { target: { value: 'zzz' } });
    expect(screen.getByText('无匹配项，请换个关键词。')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('switch', { name: '完成后等人工批准' }));
    expect(screen.queryByText('审批人')).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('switch', { name: '完成后等人工批准' }));
    expect(screen.getByRole('button', { name: '移除审批人 审批成员甲' })).toBeInTheDocument();
    fireEvent.click(within(dialog()).getByRole('button', { name: '保存步骤' }));
    await waitFor(() => expect(mocks.onSubmit).toHaveBeenCalledTimes(1));
    expect(JSON.parse((mocks.onSubmit.mock.calls[0][0] as { gatePolicyJson: string }).gatePolicyJson)).toEqual({
      humanApprovers: { includeCreator: true, userIds: [2], identityTags: ['验收'] },
      humanApprovalRequired: true,
    });
  });

  it('removes artifacts and command rows and switches git scope back to repositories', async () => {
    server.use(http.get('/api/repos', () => HttpResponse.json({
      success: true,
      data: {
        list: [{ id: 1, name: 'auto-wonder', url: 'u', defaultBranch: 'master', description: null, scanStatus: null, version: 1, gmtCreate: '' }],
        total: 1,
        pageNum: 1,
        pageSize: 100,
      },
    })));
    const { mocks } = renderModal({ step: makeStep() });
    fireEvent.click(screen.getByRole('switch', { name: '必须产出指定文件或目录' }));
    const artifactInput = screen.getByLabelText('新增必需产物路径');
    fireEvent.change(artifactInput, { target: { value: 'a/' } });
    fireEvent.keyDown(artifactInput, { key: 'Enter' });
    fireEvent.change(artifactInput, { target: { value: 'b/' } });
    fireEvent.keyDown(artifactInput, { key: 'Enter' });
    fireEvent.click(screen.getByRole('button', { name: '移除产物路径 a/' }));
    expect(screen.queryByRole('button', { name: '移除产物路径 a/' })).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: '移除产物路径 b/' })).toBeInTheDocument();

    fireEvent.click(screen.getByRole('switch', { name: '完成前自动跑检查命令' }));
    fireEvent.click(screen.getByRole('button', { name: /添加命令/ }));
    fireEvent.change(screen.getByLabelText('第 1 条命令'), { target: { value: 'removed' } });
    fireEvent.click(screen.getByRole('button', { name: '删除第 1 条命令' }));
    expect(screen.queryByLabelText('第 1 条命令')).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('switch', { name: '完成前自动跑检查命令' }));

    fireEvent.click(screen.getByRole('switch', { name: '代码要提交到正确分支' }));
    fireEvent.click(screen.getByRole('button', { name: '仅改动仓库' }));
    fireEvent.click(screen.getByRole('button', { name: '指定仓库' }));
    expect(screen.getByRole('button', { name: '指定仓库' })).toHaveAttribute('aria-pressed', 'true');
    fireEvent.click(screen.getByRole('button', { name: '仅改动仓库' }));
    fireEvent.click(within(dialog()).getByRole('button', { name: '保存步骤' }));
    await waitFor(() => expect(mocks.onSubmit).toHaveBeenCalledTimes(1));
    expect(JSON.parse((mocks.onSubmit.mock.calls[0][0] as { gatePolicyJson: string }).gatePolicyJson)).toEqual({
      requiredArtifacts: ['b/'],
      gitDelivery: { scope: 'CHANGED', branch: 'CURRENT' },
    });
  });

  it('omits disabled rule configs and restores drafts when toggled back on', async () => {
    const { mocks } = renderModal({ step: makeStep() });
    fireEvent.click(screen.getByRole('switch', { name: '必须产出指定文件或目录' }));
    const artifactInput = screen.getByLabelText('新增必需产物路径');
    fireEvent.change(artifactInput, { target: { value: 'evidence/' } });
    fireEvent.keyDown(artifactInput, { key: 'Enter' });
    fireEvent.click(screen.getByRole('switch', { name: '必须产出指定文件或目录' }));
    fireEvent.click(screen.getByRole('switch', { name: '必须产出指定文件或目录' }));
    expect(screen.getByRole('button', { name: '移除产物路径 evidence/' })).toBeInTheDocument();
    fireEvent.click(screen.getByRole('switch', { name: '必须产出指定文件或目录' }));
    fireEvent.click(within(dialog()).getByRole('button', { name: '保存步骤' }));
    await waitFor(() => expect(mocks.onSubmit).toHaveBeenCalledTimes(1));
    expect(JSON.parse((mocks.onSubmit.mock.calls[0][0] as { gatePolicyJson: string }).gatePolicyJson)).toEqual({});
  });

  it('shows raw JSON previews, applies edits atomically, and blocks saving while editing', async () => {
    const { mocks } = renderModal({
      step: makeStep({
        checklistJson: JSON.stringify([{ id: 'a', text: 'A', extraRow: 1 }]),
        gatePolicyJson: JSON.stringify({ passCriteria: 'keep' }),
      }),
    });
    expect(document.getElementById('se-checklist-preview')?.textContent).toContain('"extraRow": 1');
    expect(document.getElementById('se-policy-preview')?.textContent).toContain('"passCriteria": "keep"');
    expect(screen.queryByText(/未展示字段保留/)).not.toBeInTheDocument();
    const details = document.getElementById('se-json-details');
    expect(details?.tagName).toBe('DETAILS');
    const summary = details?.querySelector(':scope > summary');
    expect(summary?.textContent?.trim()).toBe('原始 JSON');
    const chev = summary?.querySelector('.se-json-chev');
    expect(chev).not.toBeNull();
    expect(chev).toHaveAttribute('aria-hidden', 'true');
    expect(screen.getByText('与表单实时同步；直接编辑后需先应用。')).toBeInTheDocument();
    expect(screen.queryByText(/未展示的字段原样保留/)).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: '直接编辑' }));
    expect(screen.getByLabelText('步骤名称')).toBeDisabled();
    fireEvent.click(within(dialog()).getByRole('button', { name: '保存步骤' }));
    expect(await screen.findByText('先应用或取消 JSON 编辑，再保存步骤。')).toBeInTheDocument();
    expect(mocks.onSubmit).not.toHaveBeenCalled();

    fireEvent.change(screen.getByLabelText('checklistJson'), { target: { value: 'not json' } });
    fireEvent.click(screen.getByRole('button', { name: '应用到表单' }));
    expect(await screen.findByText('checklistJson 解析失败，请修正语法后重新应用。')).toBeInTheDocument();
    expect(screen.getByLabelText('步骤名称')).toBeDisabled();

    fireEvent.change(screen.getByLabelText('checklistJson'), { target: { value: '["旧项"]' } });
    fireEvent.click(screen.getByRole('button', { name: '应用到表单' }));
    expect(screen.getByLabelText('步骤名称')).not.toBeDisabled();
    expect(screen.getByRole('button', { name: '第 1 项 ID cl_0，点击编辑' })).toBeInTheDocument();
    expect(screen.getByText(/旧版纯文本检查项已转为可编辑条目/)).toBeInTheDocument();
    fireEvent.click(within(dialog()).getByRole('button', { name: '保存步骤' }));
    await waitFor(() => expect(mocks.onSubmit).toHaveBeenCalledTimes(1));
    expect(mocks.onSubmit).toHaveBeenCalledWith(expect.objectContaining({
      checklistJson: JSON.stringify([{ id: 'cl_0', text: '旧项' }]),
      gatePolicyJson: JSON.stringify({ passCriteria: 'keep' }),
    }));
  });

  it('cancels raw JSON edits without touching the form', () => {
    renderModal({ step: makeStep({ checklistJson: JSON.stringify([{ id: 'a', text: 'A' }]) }) });
    fireEvent.click(screen.getByRole('button', { name: '直接编辑' }));
    fireEvent.change(screen.getByLabelText('checklistJson'), { target: { value: '["changed"]' } });
    fireEvent.click(screen.getByRole('button', { name: '取消编辑' }));
    expect(screen.queryByLabelText('checklistJson')).not.toBeInTheDocument();
    expect(screen.getByLabelText('步骤名称')).not.toBeDisabled();
    expect(screen.getByRole('button', { name: '第 1 项检查内容，点击编辑' })).toHaveTextContent('A');
  });

  it('opens legacy invalid JSON in raw edit mode and requires fixing before saving', async () => {
    const { mocks } = renderModal({
      step: makeStep({ checklistJson: '["旧项"]', gatePolicyJson: '{bad json' }),
    });
    expect(screen.getByText(/gatePolicyJson 无法解析或结构不符合要求/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '取消编辑' })).not.toBeInTheDocument();
    const policyTextarea = screen.getByLabelText('gatePolicyJson');
    expect(policyTextarea).toHaveValue('{bad json');
    fireEvent.click(within(dialog()).getByRole('button', { name: '保存步骤' }));
    expect(await screen.findByText('先应用或取消 JSON 编辑，再保存步骤。')).toBeInTheDocument();
    expect(mocks.onSubmit).not.toHaveBeenCalled();
    fireEvent.change(policyTextarea, { target: { value: '{"checklistRequired":true}' } });
    fireEvent.click(screen.getByRole('button', { name: '应用到表单' }));
    expect(screen.queryByText(/gatePolicyJson 无法解析或结构不符合要求/)).not.toBeInTheDocument();
    fireEvent.click(within(dialog()).getByRole('button', { name: '保存步骤' }));
    await waitFor(() => expect(mocks.onSubmit).toHaveBeenCalledTimes(1));
    expect(mocks.onSubmit).toHaveBeenCalledWith(expect.objectContaining({
      checklistJson: JSON.stringify([{ id: 'cl_0', text: '旧项' }]),
      gatePolicyJson: JSON.stringify({ checklistRequired: true }),
    }));
  });

  it('shows section error counts and locates the first issue from the section nav', async () => {
    renderModal({
      step: makeStep({
        name: 'N', instructionMd: 'I',
        checklistJson: JSON.stringify([{ id: 'a', text: 'A' }]),
      }),
    });
    fireEvent.change(screen.getByLabelText('步骤名称'), { target: { value: '' } });
    fireEvent.change(screen.getByLabelText('执行说明'), { target: { value: '' } });
    fireEvent.click(screen.getByRole('button', { name: /添加检查项/ }));
    const addedInput = screen.getByLabelText('第 2 项检查内容，点击编辑');
    await waitFor(() => expect(document.activeElement).toBe(addedInput));
    fireEvent.click(within(dialog()).getByRole('button', { name: '保存步骤' }));
    const nameInput = screen.getByLabelText('步骤名称');
    await waitFor(() => expect(document.activeElement).toBe(nameInput));
    const nav = screen.getByTestId('step-editor-section-nav');
    expect(within(nav).getAllByText(/处/).length).toBeGreaterThan(0);
    fireEvent.scroll(document.getElementById('se-scroll') as HTMLElement);
    fireEvent.click(within(nav).getByRole('button', { name: /检查项/ }));
    const textInput = screen.getByLabelText('第 2 项检查内容，点击编辑');
    expect(textInput.tagName).toBe('INPUT');
    await waitFor(() => expect(document.activeElement).toBe(textInput));
  });

  it('validates advanced timeout and retry formats', async () => {
    renderModal({ step: makeStep() });
    fireEvent.change(screen.getByLabelText('超时（秒）'), { target: { value: '0' } });
    fireEvent.change(screen.getByLabelText('重试预算'), { target: { value: '1.5' } });
    fireEvent.click(within(dialog()).getByRole('button', { name: '保存步骤' }));
    expect(await screen.findByText('超时应为大于 0 的整数')).toBeInTheDocument();
    expect(screen.getByText('重试预算应为不小于 0 的整数')).toBeInTheDocument();
  });
});

describe('StepEditorModal close protection and readonly modes', () => {
  it('reports dirty state changes to the host and resets on unmount', () => {
    const onDirtyChange = vi.fn();
    const { unmount } = renderModal({ step: makeStep(), onDirtyChange });
    expect(onDirtyChange).toHaveBeenLastCalledWith(false);
    fireEvent.change(screen.getByLabelText('步骤名称'), { target: { value: '改了' } });
    expect(onDirtyChange).toHaveBeenLastCalledWith(true);
    fireEvent.change(screen.getByLabelText('步骤名称'), { target: { value: '检查步骤' } });
    expect(onDirtyChange).toHaveBeenLastCalledWith(false);
    fireEvent.change(screen.getByLabelText('步骤名称'), { target: { value: '再改' } });
    unmount();
    expect(onDirtyChange).toHaveBeenLastCalledWith(false);
  });

  it('uses the antd native close button and linear fullscreen icons', () => {
    const { mocks } = renderModal({ step: makeStep() });
    const closeBtn = screen.getByRole('button', { name: '关闭步骤编辑器' });
    expect(closeBtn).toHaveClass('ant-modal-close');
    expect(closeBtn.querySelector('.anticon-close')).not.toBeNull();
    expect(document.getElementById('se-close')).toBeNull();
    const fullscreen = screen.getByRole('button', { name: '放大编辑器' });
    expect(fullscreen.textContent).not.toContain('⛶');
    expect(fullscreen.querySelector('.anticon-fullscreen')).not.toBeNull();
    fireEvent.click(closeBtn);
    expect(mocks.onClose).toHaveBeenCalledTimes(1);
  });

  it('switches between enter and exit fullscreen icons when expanded', () => {
    renderModal({ step: makeStep() });
    fireEvent.click(screen.getByRole('button', { name: '放大编辑器' }));
    const exit = screen.getByRole('button', { name: '还原编辑器' });
    expect(exit.querySelector('.anticon-fullscreen-exit')).not.toBeNull();
    fireEvent.click(exit);
    const enter = screen.getByRole('button', { name: '放大编辑器' });
    expect(enter.querySelector('.anticon-fullscreen')).not.toBeNull();
  });

  it('asks before discarding unsaved changes and supports keep/discard', () => {
    const { mocks } = renderModal({ step: makeStep() });
    fireEvent.change(screen.getByLabelText('步骤名称'), { target: { value: '改了' } });
    expect(screen.getByText('未保存修改')).toBeInTheDocument();
    const closeBtn = screen.getByRole('button', { name: '关闭步骤编辑器' });
    expect(closeBtn).toHaveClass('ant-modal-close');
    expect(document.getElementById('se-close')).toBeNull();
    fireEvent.click(closeBtn);
    expect(screen.getByText('放弃未保存的修改？')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: '继续编辑' }));
    expect(screen.queryByText('放弃未保存的修改？')).not.toBeInTheDocument();
    expect(screen.getByLabelText('步骤名称')).toHaveValue('改了');
    fireEvent.click(within(dialog()).getByRole('button', { name: '取消' }));
    fireEvent.click(screen.getByRole('button', { name: '放弃修改' }));
    expect(mocks.onClose).toHaveBeenCalledTimes(1);
  });

  it('closes cleanly on Escape and only exits expanded mode on Escape when expanded', () => {
    const { mocks } = renderModal({ step: makeStep() });
    fireEvent.click(screen.getByRole('button', { name: '放大编辑器' }));
    expect(screen.getByRole('button', { name: '还原编辑器' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '还原编辑器' }).querySelector('.anticon-fullscreen-exit')).not.toBeNull();
    fireEvent.keyDown(document, { key: 'Escape' });
    expect(screen.getByRole('button', { name: '放大编辑器' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '放大编辑器' }).querySelector('.anticon-fullscreen')).not.toBeNull();
    expect(mocks.onClose).not.toHaveBeenCalled();
    fireEvent.keyDown(document, { key: 'Escape' });
    expect(mocks.onClose).toHaveBeenCalledTimes(1);
  });

  it('opens discard confirmation on Escape with unsaved changes and closes the confirmation first', () => {
    const { mocks } = renderModal({ step: makeStep() });
    fireEvent.change(screen.getByLabelText('步骤名称'), { target: { value: '改了' } });
    fireEvent.keyDown(document, { key: 'Escape' });
    expect(screen.getByText('放弃未保存的修改？')).toBeInTheDocument();
    fireEvent.keyDown(document, { key: 'Escape' });
    expect(screen.queryByText('放弃未保存的修改？')).not.toBeInTheDocument();
    expect(mocks.onClose).not.toHaveBeenCalled();
  });

  it('renders read-only mode for members without write access', () => {
    renderModal({ step: makeStep({ checklistJson: JSON.stringify([{ id: 'a', text: 'A' }]) }), canWriteSdlc: false });
    expect(screen.getByText('只读')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '禁用流程' })).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: '关闭步骤编辑器' })).toHaveClass('ant-modal-close');
    expect(screen.getByLabelText('步骤名称')).toBeDisabled();
    expect(screen.getByRole('button', { name: '保存步骤' })).toBeDisabled();
    expect(screen.getByRole('button', { name: /添加检查项/ })).toBeDisabled();
    fireEvent.click(screen.getByRole('button', { name: '第 1 项检查内容，点击编辑' }));
    expect(screen.getByLabelText('第 1 项检查内容，点击编辑').tagName).toBe('BUTTON');
    fireEvent.click(screen.getByRole('button', { name: '放大编辑器' }));
    expect(screen.getByRole('button', { name: '还原编辑器' })).toBeInTheDocument();
  });

  it('unlocks an enabled flow in place after disabling it', async () => {
    const { mocks } = renderModal({ step: makeStep(), sdlcStatus: 'ENABLED', canWriteSdlc: true });
    expect(screen.getByText('已启用 · 只读')).toBeInTheDocument();
    expect(screen.getByLabelText('步骤名称')).toBeDisabled();
    fireEvent.click(screen.getByRole('button', { name: '禁用流程' }));
    expect(screen.getByText('禁用流程？')).toBeInTheDocument();
    const confirm = screen.getByText('禁用流程？').closest('.se-confirm') as HTMLElement;
    fireEvent.click(within(confirm).getByRole('button', { name: '取消' }));
    expect(mocks.onDisableFlow).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole('button', { name: '禁用流程' }));
    fireEvent.click(screen.getByRole('button', { name: '禁用并继续编辑' }));
    await waitFor(() => expect(mocks.onDisableFlow).toHaveBeenCalledTimes(1));
    await waitFor(() => expect(screen.getByLabelText('步骤名称')).not.toBeDisabled());
    expect(screen.queryByText('已启用 · 只读')).not.toBeInTheDocument();
    expect(screen.getByText(/已就地解锁为可编辑/)).toBeInTheDocument();
    expect(screen.getByLabelText('步骤名称')).toHaveValue('检查步骤');
  });

  it('stays read-only when disabling the flow fails', async () => {
    const onDisableFlow = vi.fn(async () => false);
    renderModal({ step: makeStep(), sdlcStatus: 'ENABLED', canWriteSdlc: true, onDisableFlow });
    fireEvent.click(screen.getByRole('button', { name: '禁用流程' }));
    fireEvent.click(screen.getByRole('button', { name: '禁用并继续编辑' }));
    await waitFor(() => expect(onDisableFlow).toHaveBeenCalledTimes(1));
    expect(screen.getByText('已启用 · 只读')).toBeInTheDocument();
    expect(screen.getByLabelText('步骤名称')).toBeDisabled();
    expect(screen.getByRole('button', { name: '禁用流程' })).toBeInTheDocument();
  });
});
