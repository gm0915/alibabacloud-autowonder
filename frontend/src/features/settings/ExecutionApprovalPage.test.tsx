import { describe, it, expect, beforeEach, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { i18n } from '@/shared/i18n';

vi.mock('@/features/discussion/api', () => ({
  approvalApi: {
    policy: vi.fn(),
    publishPolicy: vi.fn(),
    validatePolicy: vi.fn(),
    workspaceMembers: vi.fn(),
  },
}));

import { ExecutionApprovalPage } from './ExecutionApprovalPage';
import { approvalApi } from '@/features/discussion/api';

const policy = {
  version: 2,
  reason: 'init',
  modules: [{ moduleKey: 'auth', name: '账号', scopeText: '范围' }],
  groups: [
    {
      groupKey: 'MODULE:auth',
      ruleType: 'ANY',
      threshold: 1,
      requiredUserId: null,
      fallbackGroup: false,
      protectedGroup: false,
      memberIds: [7],
    },
    {
      groupKey: 'FALLBACK',
      ruleType: 'ANY',
      threshold: 1,
      requiredUserId: null,
      fallbackGroup: true,
      protectedGroup: false,
      memberIds: [8],
    },
  ],
  chief: { ready: true, agentId: 3, executorId: 4, reason: null },
};

const members = [
  { userId: 7, nickname: 'Alice' },
  { userId: 8, username: 'bob' },
  { userId: 9 },
];

describe('ExecutionApprovalPage', () => {
  beforeEach(() => {
    vi.mocked(approvalApi.policy).mockReset().mockResolvedValue(policy);
    vi.mocked(approvalApi.workspaceMembers).mockReset().mockResolvedValue(members);
    vi.mocked(approvalApi.validatePolicy).mockReset().mockResolvedValue({
      valid: true,
      errors: [],
      uncoveredModules: [],
      orphanGroups: [],
      invalidMemberIds: [],
    });
    vi.mocked(approvalApi.publishPolicy).mockReset().mockResolvedValue({ ...policy, version: 3 });
  });

  it('loads the current policy, validates and publishes a new version', async () => {
    render(<ExecutionApprovalPage />);

    expect(await screen.findByText('当前规则 V2')).toBeInTheDocument();
    expect(screen.getByDisplayValue('auth')).toBeInTheDocument();
    expect(screen.getByText(/模块 1→1/)).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: '发布规则' }));

    await waitFor(() => expect(approvalApi.validatePolicy).toHaveBeenCalled());
    await waitFor(() => expect(approvalApi.publishPolicy).toHaveBeenCalled());
    expect(await screen.findByText('规则已发布')).toBeInTheDocument();
    expect(screen.getByText('当前规则 V3')).toBeInTheDocument();
  });

  it('edits module and group fields and sends them to validation', async () => {
    render(<ExecutionApprovalPage />);
    await screen.findByText('当前规则 V2');

    fireEvent.change(screen.getByDisplayValue('auth'), { target: { value: 'billing' } });
    fireEvent.change(screen.getByDisplayValue('账号'), { target: { value: '结算' } });
    fireEvent.change(screen.getByDisplayValue('MODULE:auth'), { target: { value: 'MODULE:billing' } });
    fireEvent.click(screen.getByRole('button', { name: /预\s*检/ }));

    await waitFor(() => expect(approvalApi.validatePolicy).toHaveBeenCalled());
    const body = vi.mocked(approvalApi.validatePolicy).mock.calls[0][0];
    expect(body.modules[0].moduleKey).toBe('billing');
    expect(body.modules[0].name).toBe('结算');
    expect(body.groups[0].groupKey).toBe('MODULE:billing');
  });

  it('adds and removes module and group rows', async () => {
    render(<ExecutionApprovalPage />);
    await screen.findByText('当前规则 V2');

    fireEvent.click(screen.getByRole('button', { name: '新增模块' }));
    fireEvent.click(screen.getByRole('button', { name: '新增审批组' }));
    fireEvent.click(screen.getByRole('button', { name: /预\s*检/ }));
    await waitFor(() => expect(approvalApi.validatePolicy).toHaveBeenCalled());
    const added = vi.mocked(approvalApi.validatePolicy).mock.calls[0][0];
    expect(added.modules).toHaveLength(2);
    expect(added.groups).toHaveLength(3);

    fireEvent.click(screen.getAllByRole('button', { name: /移\s*除/ })[1]);
    const groupRemoves = screen.getAllByRole('button', { name: /移\s*除/ });
    fireEvent.click(groupRemoves[groupRemoves.length - 1]);
    fireEvent.click(screen.getByRole('button', { name: /预\s*检/ }));
    await waitFor(() => expect(approvalApi.validatePolicy).toHaveBeenCalledTimes(2));
    const removed = vi.mocked(approvalApi.validatePolicy).mock.calls[1][0];
    expect(removed.modules).toHaveLength(1);
    expect(removed.groups).toHaveLength(2);
  });

  it('exercises every rule form callback', async () => {
    render(<ExecutionApprovalPage />);
    await screen.findByText('当前规则 V2');

    fireEvent.change(screen.getByLabelText('变更原因'), { target: { value: 'tuning' } });
    fireEvent.change(screen.getByPlaceholderText('自然语言范围'), { target: { value: '新的范围' } });
    fireEvent.change(screen.getByPlaceholderText('包含示例'), { target: { value: '包含 A' } });
    fireEvent.change(screen.getByPlaceholderText('排除示例'), { target: { value: '排除 B' } });

    fireEvent.mouseDown(screen.getAllByRole('combobox')[0]);
    const ruleOptions = await screen.findAllByText('至少指定票数通过');
    fireEvent.click(ruleOptions[ruleOptions.length - 1]);
    fireEvent.change(screen.getAllByRole('spinbutton')[0], { target: { value: '2' } });

    fireEvent.mouseDown(screen.getAllByRole('combobox')[1]);
    const requiredOptions = await screen.findAllByText('Alice');
    fireEvent.click(requiredOptions[requiredOptions.length - 1]);
    fireEvent.mouseDown(screen.getAllByRole('combobox')[2]);
    const memberOptions = await screen.findAllByText('bob');
    fireEvent.click(memberOptions[memberOptions.length - 1]);

    fireEvent.click(screen.getAllByLabelText('兜底组')[0]);
    fireEvent.click(screen.getAllByLabelText('固定保护组')[0]);

    fireEvent.click(screen.getByRole('button', { name: /预\s*检/ }));
    await waitFor(() => expect(approvalApi.validatePolicy).toHaveBeenCalled());
    const body = vi.mocked(approvalApi.validatePolicy).mock.calls[0][0];
    expect(body.reason).toBe('tuning');
    expect(body.modules[0].scopeText).toBe('新的范围');
    expect(body.groups[0].ruleType).toBe('N_OF_M');
    expect(body.groups[0].threshold).toBe(2);
    expect(body.groups[0].requiredUserId).toBe(7);
    expect(body.groups[0].fallbackGroup).toBe(true);
    expect(body.groups[0].protectedGroup).toBe(true);

    fireEvent.click(screen.getByRole('button', { name: '重新加载' }));
    await waitFor(() => expect(approvalApi.policy).toHaveBeenCalledTimes(2));
  });

  it('renders defaults when no policy or members are available', async () => {
    vi.mocked(approvalApi.policy).mockResolvedValue(null);
    vi.mocked(approvalApi.workspaceMembers).mockResolvedValue(undefined as never);
    render(<ExecutionApprovalPage />);

    expect(await screen.findByText('空间尚未启用执行审批')).toBeInTheDocument();
    expect(screen.getByDisplayValue('auth')).toBeInTheDocument();
    expect(screen.getByText(/模块 0→1/)).toBeInTheDocument();
  });

  it('reports validation request failures', async () => {
    vi.mocked(approvalApi.validatePolicy).mockRejectedValue(new Error('boom'));
    render(<ExecutionApprovalPage />);
    await screen.findByText('当前规则 V2');

    fireEvent.click(screen.getByRole('button', { name: /预\s*检/ }));

    expect(await screen.findByText('预检失败')).toBeInTheDocument();
    expect(approvalApi.publishPolicy).not.toHaveBeenCalled();
  });

  it('publish stops when validation is not valid', async () => {
    vi.mocked(approvalApi.validatePolicy).mockResolvedValue({
      valid: false,
      errors: ['threshold is unreachable'],
      uncoveredModules: [],
      orphanGroups: [],
      invalidMemberIds: [],
    });
    render(<ExecutionApprovalPage />);
    await screen.findByText('当前规则 V2');

    fireEvent.click(screen.getByRole('button', { name: '发布规则' }));

    expect(await screen.findByText('预检未通过')).toBeInTheDocument();
    expect(approvalApi.publishPolicy).not.toHaveBeenCalled();
  });

  it('shows validation problems and does not publish', async () => {
    vi.mocked(approvalApi.validatePolicy).mockResolvedValue({
      valid: false,
      errors: ['fallback group is required'],
      uncoveredModules: ['auth'],
      orphanGroups: ['billing'],
      invalidMemberIds: [99],
    });
    render(<ExecutionApprovalPage />);
    await screen.findByText('当前规则 V2');

    fireEvent.click(screen.getByRole('button', { name: /预\s*检/ }));

    expect(await screen.findByText('预检未通过')).toBeInTheDocument();
    expect(screen.getByText(/fallback group is required/)).toBeInTheDocument();
    expect(screen.getByText(/未覆盖模块.*auth/)).toBeInTheDocument();
    expect(approvalApi.publishPolicy).not.toHaveBeenCalled();
  });

  it('shows the actual scope and vote threshold diff even when row counts do not change', async () => {
    render(<ExecutionApprovalPage />);
    await screen.findByText('当前规则 V2');
    fireEvent.change(screen.getByPlaceholderText('自然语言范围'), { target: { value: '新的授权范围' } });
    fireEvent.change(screen.getAllByRole('spinbutton')[0], { target: { value: '2' } });

    const preview = screen.getByRole('region', { name: '发布变更预览' });
    expect(preview.textContent).toContain('自然语言范围: 范围');
    expect(preview.textContent).toContain('自然语言范围: 新的授权范围');
    expect(preview.textContent).toContain('门槛: 1');
    expect(preview.textContent).toContain('门槛: 2');
    expect(preview.textContent).toContain('审核成员: Alice');
    expect(screen.getByText(/模块 1→1/)).toBeInTheDocument();
  });

  it('uses localized system defaults for a workspace with no policy', async () => {
    vi.mocked(approvalApi.policy).mockResolvedValue(null);
    render(<ExecutionApprovalPage />);
    expect(await screen.findByDisplayValue('账号与权限')).toBeInTheDocument();
    expect(screen.getByDisplayValue('登录、账号生命周期、角色与访问控制。')).toBeInTheDocument();
  });

  it('updates untouched system defaults after locale initialization but retains an edited draft', async () => {
    vi.mocked(approvalApi.policy).mockResolvedValue(null);
    render(<ExecutionApprovalPage />);
    await screen.findByDisplayValue('账号与权限');
    try {
      await act(async () => { await i18n.changeLanguage('en-US'); });
      expect(await screen.findByDisplayValue('Account and permissions')).toBeInTheDocument();
      fireEvent.change(screen.getByPlaceholderText('Natural-language scope'), { target: { value: 'User authored scope' } });
      await act(async () => { await i18n.changeLanguage('zh-CN'); });
      expect(screen.getByDisplayValue('User authored scope')).toBeInTheDocument();
    } finally {
      await act(async () => { await i18n.changeLanguage('zh-CN'); });
    }
  });
});
