import { act, fireEvent, render, screen, within } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { i18n } from '@/shared/i18n';
import { apiClient } from '@/shared/api/client';
import type { ApprovalOverview, ExecutionSpec } from './api';
import { ExecutionSpecDrawer } from './ExecutionSpecDrawer';
import { inspectRoundExecutionSpec, safeFrozenConfiguration } from './executionSpec';

const frozenBody = '  Frozen English body\nKeep *the approved content* exactly.  ';
function frozenSpec(id = 5, title = 'Frozen English title'): ExecutionSpec {
  return { id, specNo: 1, contentDigest: 'frozen-digest', createdAt: 1700000000000, payloadJson: JSON.stringify({
    workitemId: 100, title, contentMd: frozenBody, clarificationMd: 'Frozen clarification — keep scope', policyVersion: 2,
    commentsJson: JSON.stringify([{ id: 30, authorType: 'USER', authorRef: 7, contentMd: 'approval.round.opened' }]),
    requirementDocumentsJson: JSON.stringify([{ id: 40, name: 'Frozen requirements.pdf', size: 1234, ossRef: 'https://private.invalid/?token=NEVER-DISPLAY' }]),
    attachmentsJson: JSON.stringify(['50:[60,61]']),
    executionConfig: JSON.stringify({ assigneeType: 'AGENT', assigneeRef: 77, agentId: 77, agentVersionId: 8,
      sdlcId: 90, sdlcVersion: 2, accessToken: 'NEVER-DISPLAY', env: { PAT: 'NEVER-DISPLAY' },
      executorFingerprints: ['MANAGED|91|managed-runtime|2', `9|MANAGED|91|managed-runtime|2|${'c'.repeat(64)}`],
      agents: [{ agentId: 77, agentVersionId: 8,
        profile: { role_name: 'Stored profile name', name: 'Frozen endpoint developer', roleCode: 'BACKEND',
          businessBackground: 'Approved service context', responsibilities: 'Only approved server paths.', identity_json: 'NEVER-DISPLAY' },
        repos: [{ repoId: 30, name: 'Frozen service repository', url: 'https://user:NEVER-DISPLAY@repo.invalid/team/server?token=NEVER-DISPLAY#NEVER-DISPLAY',
          default_branch: 'master', design_base_branch: 'feature/design', permLevel: 'WRITE', allowedBranchPatterns: '["feature/*"]', accessTokenRef: 'NEVER-DISPLAY' }],
        skills: [{ id: 31, name: 'Frozen API skill', version: 4, description: 'Use the approved API behavior.', package_md5: 'skill-package-digest', token: 'NEVER-DISPLAY' }],
        memory: { mem_id_44: '  Frozen memory: preserve this approved boundary.\nOriginal Markdown *unchanged*.  ',
          mem_id_45: { token: 'NEVER-DISPLAY' }, accessToken: 'NEVER-DISPLAY' },
      }],
      workflow: { id: 90, name: 'Frozen release workflow', version: 2, description: 'Approved workflow only', steps: [
        { stepId: 1, name: 'Implement the approved endpoint', kind: 'ACTION', instructionMd: 'Only change the approved endpoint.',
          order: 1, retryBudget: 2, required: true, timeoutSeconds: 120,
          checklistJson: JSON.stringify(['Preserve the approved behavior']),
          gatePolicyJson: JSON.stringify({ threshold: 2, secret: 'NEVER-DISPLAY' }),
          onSuccess: { targetStepId: 2, authorization: 'NEVER-DISPLAY' }, onFail: 'STOP' },
      ] } }),
  }) };
}

function roundOverview(bound?: ExecutionSpec | null, current: ExecutionSpec | null = frozenSpec()): ApprovalOverview {
  const chief = { ready: true, agentId: 3, executorId: 4, reason: null };
  return { chief, policy: { version: 2, reason: null, modules: [], groups: [], chief },
    round: { id: 20, roundNo: 3, status: 'PENDING', policyVersion: 2, specId: 5, groups: [], grant: null,
      ...(bound !== undefined ? { executionSpec: bound } : {}) }, spec: current,
    grant: null, classification: null, discussionKey: 'key-a' };
}

describe('round execution basis', () => {
  it('renders the bound snapshot and readable execution semantics without exposing access data', async () => {
    render(<ExecutionSpecDrawer inspection={inspectRoundExecutionSpec(roundOverview(frozenSpec(), frozenSpec(99, 'Current candidate')), 100)}
      roundNo={3} onClose={vi.fn()} />);
    const dialog = within(await screen.findByRole('dialog'));
    expect(dialog.getByText('Frozen English title')).toBeInTheDocument();
    expect(dialog.getByText((_, node) => node?.tagName === 'PRE' && node.textContent === frozenBody)).toBeInTheDocument();
    expect(dialog.queryByText('Current candidate')).not.toBeInTheDocument();
    expect(dialog.getByText('Frozen clarification — keep scope')).toBeInTheDocument();
    expect(dialog.getByText('approval.round.opened')).toBeInTheDocument();
    expect(dialog.getByText('Frozen requirements.pdf')).toBeInTheDocument();
    expect(dialog.getByText('消息 #50 的附件：60, 61')).toBeInTheDocument();
    expect(dialog.getByText('Frozen release workflow')).toBeInTheDocument();
    expect(dialog.getByText('Implement the approved endpoint')).toBeInTheDocument();
    expect(dialog.getByText('Only change the approved endpoint.')).toBeInTheDocument();
    expect(dialog.getByText('Preserve the approved behavior')).toBeInTheDocument();
    expect(dialog.getByText('STOP')).toBeInTheDocument();
    expect(dialog.getByText('Frozen endpoint developer')).toBeInTheDocument();
    expect(dialog.getByText('Only approved server paths.')).toBeInTheDocument();
    expect(dialog.getByText('Frozen service repository')).toBeInTheDocument();
    expect(dialog.getByText('https://repo.invalid/team/server')).toBeInTheDocument();
    expect(dialog.getByText('feature/*')).toBeInTheDocument();
    expect(dialog.getByText('Frozen API skill')).toBeInTheDocument();
    expect(dialog.getByText('Use the approved API behavior.')).toBeInTheDocument();
    expect(dialog.getByText('记忆 #44')).toBeInTheDocument();
    expect(dialog.getByText((_, node) => node?.tagName === 'PRE'
      && node.textContent === '  Frozen memory: preserve this approved boundary.\nOriginal Markdown *unchanged*.  ')).toBeInTheDocument();
    expect(dialog.queryByRole('textbox')).not.toBeInTheDocument();
    fireEvent.click(dialog.getByText('高级：查看脱敏审计数据'));
    expect(screen.getByRole('dialog').textContent).not.toContain('NEVER-DISPLAY');
    expect(screen.getByRole('dialog').textContent).not.toContain('private.invalid');
  });

  it('uses only frozen memory strings, preserves original text and never loads current memories', async () => {
    const get = vi.spyOn(apiClient, 'get');
    const post = vi.spyOn(apiClient, 'post');
    const original = 'approval.round.opened\nKeep the user text about secret rotation unchanged.';
    const config = safeFrozenConfiguration({ agents: [{ agentId: 77, memory: {
      mem_id_1: original, mem_id_2: { content: 'Object payload', password: 'NEVER-DISPLAY' },
      secret: 'NEVER-DISPLAY', arbitrary: 'Not a frozen memory',
    } }] });
    expect(config?.agents).toEqual([expect.objectContaining({ memory: { mem_id_1: original } })]);
    const payload = JSON.parse(frozenSpec().payloadJson!);
    payload.executionConfig = JSON.stringify(config);
    try {
      await act(async () => { await i18n.changeLanguage('en-US'); });
      render(<ExecutionSpecDrawer inspection={inspectRoundExecutionSpec(roundOverview({ ...frozenSpec(), payloadJson: JSON.stringify(payload) }), 100)}
        roundNo={3} onClose={vi.fn()} />);
      expect(await screen.findByText('Frozen adopted memories')).toBeInTheDocument();
      expect(screen.getByText('Memory #1')).toBeInTheDocument();
      expect(screen.getByText((_, node) => node?.tagName === 'PRE' && node.textContent === original)).toBeInTheDocument();
      fireEvent.click(screen.getByText('Advanced: view sanitized audit data'));
      expect(screen.getByRole('dialog').textContent).not.toContain('NEVER-DISPLAY');
      expect(screen.getByRole('dialog').textContent).not.toContain('Not a frozen memory');
      expect(get).not.toHaveBeenCalled();
      expect(post).not.toHaveBeenCalled();
    } finally { get.mockRestore(); post.mockRestore(); await act(async () => { await i18n.changeLanguage('zh-CN'); }); }
  });

  it('renders IDs from legacy frozen upload views without displaying their metadata', () => {
    const payload = JSON.parse(frozenSpec().payloadJson!);
    payload.attachmentsJson = JSON.stringify(['50:[{"id":60,"name":"NEVER-DISPLAY"},{"id":"61"}]']);
    render(<ExecutionSpecDrawer inspection={inspectRoundExecutionSpec(roundOverview({ ...frozenSpec(), payloadJson: JSON.stringify(payload) }), 100)}
      roundNo={3} onClose={vi.fn()} />);
    expect(screen.getByText('消息 #50 的附件：60, 61')).toBeInTheDocument();
    fireEvent.click(screen.getByText('高级：查看脱敏审计数据'));
    expect(screen.getByRole('dialog').textContent).not.toContain('NEVER-DISPLAY');
  });

  it('keeps malformed frozen attachment references visibly invalid', () => {
    const payload = JSON.parse(frozenSpec().payloadJson!);
    payload.attachmentsJson = JSON.stringify(['50:[60,{"id":true}]']);
    render(<ExecutionSpecDrawer inspection={inspectRoundExecutionSpec(roundOverview({ ...frozenSpec(), payloadJson: JSON.stringify(payload) }), 100)}
      roundNo={3} onClose={vi.fn()} />);
    const attachments = screen.getByText('讨论附件信息').closest('section')!;
    expect(within(attachments).getByText('此项冻结数据无法解析，请核实后再决策')).toBeInTheDocument();
    expect(within(attachments).queryByText('消息 #50 的附件：60')).not.toBeInTheDocument();
  });

  it('supports a legacy matching top-level snapshot but refuses another version as a substitute', () => {
    expect(inspectRoundExecutionSpec(roundOverview(undefined, frozenSpec()), 100).status).toBe('available');
    const result = inspectRoundExecutionSpec(roundOverview(undefined, frozenSpec(99, 'Wrong current content')), 100);
    render(<ExecutionSpecDrawer inspection={result} roundNo={3} onClose={vi.fn()} />);
    expect(screen.getByText('本轮绑定的执行依据暂不可查看')).toBeInTheDocument();
    expect(screen.queryByText('Wrong current content')).not.toBeInTheDocument();
  });

  it('rejects corrupt, incomplete or inconsistent bound snapshots instead of showing current content', () => {
    for (const spec of [
      { ...frozenSpec(), payloadJson: 'broken-json' },
      { ...frozenSpec(), payloadJson: JSON.stringify({ title: 'Missing frozen body' }) },
      frozenSpec(99, 'Wrong binding'),
      { ...frozenSpec(), payloadJson: JSON.stringify({ workitemId: 999, title: 'Wrong workitem', contentMd: 'other' }) },
    ]) expect(inspectRoundExecutionSpec(roundOverview(spec), 100).status).toBe('invalid');
    render(<ExecutionSpecDrawer inspection={{ status: 'invalid' }} roundNo={3} onClose={vi.fn()} />);
    expect(screen.getByText('本轮执行依据数据损坏或绑定不一致，无法展示')).toBeInTheDocument();
    expect(screen.queryByText('Frozen English title')).not.toBeInTheDocument();
  });

  it('renders English system labels while retaining the original frozen user content', async () => {
    try {
      await act(async () => { await i18n.changeLanguage('en-US'); });
      render(<ExecutionSpecDrawer inspection={inspectRoundExecutionSpec(roundOverview(frozenSpec()), 100)} roundNo={3} onClose={vi.fn()} />);
      expect(await screen.findByText('Frozen content')).toBeInTheDocument();
      expect(screen.getByText('Frozen English title')).toBeInTheDocument();
      expect(screen.getByText((_, node) => node?.tagName === 'PRE' && node.textContent === frozenBody)).toBeInTheDocument();
      expect(screen.getByText('approval.round.opened')).toBeInTheDocument();
    } finally { await act(async () => { await i18n.changeLanguage('zh-CN'); }); }
  });

  it('identifies legacy step semantics as absent and keeps malformed configuration distinct', () => {
    const payload = JSON.parse(frozenSpec().payloadJson!);
    payload.executionConfig = JSON.stringify({ assigneeType: 'AGENT', assigneeRef: 77, sdlcId: 90,
      stepBudgets: [{ stepId: 1, retryBudget: 2 }] });
    const inspection = inspectRoundExecutionSpec(roundOverview({ ...frozenSpec(), payloadJson: JSON.stringify(payload) }), 100);
    render(<ExecutionSpecDrawer inspection={inspection} roundNo={3} onClose={vi.fn()} />);
    expect(screen.getByText(/此冻结版本未记录步骤语义/)).toBeInTheDocument();
    expect(screen.getByText('步骤 #1')).toBeInTheDocument();
  });

  it('warns on malformed frozen configuration while preserving the readable frozen content', () => {
    const payload = JSON.parse(frozenSpec().payloadJson!);
    payload.executionConfig = 'not-valid-json';
    render(<ExecutionSpecDrawer inspection={inspectRoundExecutionSpec(roundOverview({ ...frozenSpec(), payloadJson: JSON.stringify(payload) }), 100)}
      roundNo={3} onClose={vi.fn()} />);
    expect(screen.getByText('冻结执行配置缺失或无法解析，不能以当前配置代替')).toBeInTheDocument();
    expect(screen.getByText('Frozen English title')).toBeInTheDocument();
    expect(screen.queryByText('Frozen release workflow')).not.toBeInTheDocument();
  });
});
