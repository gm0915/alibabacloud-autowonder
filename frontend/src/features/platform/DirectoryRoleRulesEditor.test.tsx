import { beforeEach, describe, expect, it, vi } from 'vitest';
import {
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { apiClient } from '@/shared/api/client';
import { i18n } from '@/shared/i18n';
import type { DirectorySnapshotOrganization } from './userAdminApi';
import { DirectoryRoleRulesEditor } from './DirectoryRoleRulesEditor';

const root = '/api/platform/directory/sources/9';

type RoleRule = {
  id?: number;
  nodeType: string;
  nodeExternalId: string;
  includeDescendants: boolean;
  workspaceId: number | null;
  roleId: number | null;
  priority: number;
};

type Target = {
  workspaceId: number;
  workspaceName: string;
  roles: { id: number; name: string; code: string }[];
};

const defaultOrganizations: DirectorySnapshotOrganization[] = [
  { id: 'dept-1', name: '研发部', kind: 'DEPARTMENT' },
  { id: 'grp-1', name: '管理员组', kind: 'GROUP' },
];

const defaultTargets: Target[] = [
  {
    workspaceId: 3,
    workspaceName: '产品空间',
    roles: [
      { id: 7, name: '成员', code: 'MEMBER' },
      { id: 8, name: '管理员', code: 'ADMIN' },
    ],
  },
  {
    workspaceId: 4,
    workspaceName: '研发空间',
    roles: [{ id: 9, name: '研发负责人', code: 'OWNER' }],
  },
];

const defaultRules: RoleRule[] = [
  {
    id: 1,
    nodeType: 'GROUP',
    nodeExternalId: 'grp-1',
    includeDescendants: true,
    workspaceId: 3,
    roleId: 7,
    priority: 10,
  },
  {
    id: 2,
    nodeType: 'ORG',
    nodeExternalId: 'dept-1',
    includeDescendants: false,
    workspaceId: null,
    roleId: null,
    priority: 1,
  },
  {
    id: 3,
    nodeType: 'ORG',
    nodeExternalId: '',
    includeDescendants: false,
    workspaceId: 3,
    roleId: null,
    priority: 0,
  },
];

function serve(
  options: {
    rules?: RoleRule[];
    organizations?: DirectorySnapshotOrganization[];
    targets?: Target[];
    failLoad?: 'error' | 'other' | null;
  } = {},
) {
  let rules = [...(options.rules ?? defaultRules)];
  const organizations = options.organizations ?? defaultOrganizations;
  const targetList = options.targets ?? defaultTargets;
  let failLoad = options.failLoad ?? null;
  let ruleReads = 0;
  const get = vi.spyOn(apiClient, 'get').mockImplementation(async (url) => {
    if (url === `${root}/role-rules`) {
      ruleReads += 1;
      if (failLoad === 'error') {
        failLoad = null;
        throw new Error('目录规则读取失败');
      }
      if (failLoad === 'other') {
        failLoad = null;
        throw { reason: 'offline' };
      }
      return { data: { items: rules } };
    }
    if (url === `${root}/snapshot`) {
      return {
        data: {
          sourceId: 9,
          sourceName: '总部通讯录',
          lastSuccessfulSyncAt: null,
          organizations,
          records: [],
        },
      };
    }
    if (url === `${root}/role-targets`) {
      return { data: { items: targetList } };
    }
    throw new Error(`unexpected GET ${url}`);
  });
  const put = vi.spyOn(apiClient, 'put').mockImplementation(async (url, body) => {
    if (url !== `${root}/role-rules`) throw new Error(`unexpected PUT ${url}`);
    rules = (body as { items: RoleRule[] }).items;
    return { data: {} };
  });
  return { get, put, ruleReads: () => ruleReads };
}

function dataRows(): HTMLElement[] {
  return Array.from(
    document.querySelectorAll<HTMLElement>('tbody tr.ant-table-row'),
  );
}

function openDropdowns(): HTMLElement[] {
  return Array.from(
    document.querySelectorAll<HTMLElement>('.ant-select-dropdown'),
  ).filter((node) => !node.classList.contains('ant-select-dropdown-hidden'));
}

async function openDropdown(combobox: HTMLElement): Promise<HTMLElement> {
  await userEvent.click(combobox);
  return waitFor(() => {
    const open = openDropdowns();
    if (open.length === 0) throw new Error('select dropdown is not open');
    return open[open.length - 1];
  });
}

async function pickOption(dropdown: HTMLElement, optionText: string) {
  await userEvent.click(
    await within(dropdown).findByText(optionText, {
      selector: '.ant-select-item-option-content',
    }),
  );
  await waitFor(() => expect(openDropdowns()).toHaveLength(0));
}

async function chooseOption(combobox: HTMLElement, optionText: string) {
  const dropdown = await openDropdown(combobox);
  await pickOption(dropdown, optionText);
}

beforeEach(async () => {
  vi.restoreAllMocks();
  document.body.innerHTML = '';
  await i18n.changeLanguage('zh-CN');
});

describe('DirectoryRoleRulesEditor', () => {
  it('loads rules, snapshot nodes and role targets and renders saved values', async () => {
    const { get } = serve();
    render(<DirectoryRoleRulesEditor sourceId={9} />);

    expect(
      await screen.findByText('部门与组的空间角色映射'),
    ).toBeInTheDocument();
    await waitFor(() => expect(dataRows()).toHaveLength(3));

    expect(get).toHaveBeenCalledWith(`${root}/role-rules`);
    expect(get).toHaveBeenCalledWith(`${root}/snapshot`);
    expect(get).toHaveBeenCalledWith(`${root}/role-targets`);
    expect(get).toHaveBeenCalledTimes(3);

    const [groupRow, departmentRow, emptyRow] = dataRows();
    expect(groupRow).toHaveTextContent('管理员组');
    expect(groupRow).toHaveTextContent('产品空间');
    expect(groupRow).toHaveTextContent('成员');
    expect(
      within(groupRow).getByRole('checkbox', { name: '包含下级部门' }),
    ).toBeChecked();
    expect(
      within(groupRow).getByRole('spinbutton', { name: '优先级' }),
    ).toHaveValue('10');

    expect(departmentRow).toHaveTextContent('研发部');
    expect(within(departmentRow).queryByText('产品空间')).not.toBeInTheDocument();
    expect(within(departmentRow).queryByText('成员')).not.toBeInTheDocument();
    expect(
      within(departmentRow).getByRole('checkbox', { name: '包含下级部门' }),
    ).not.toBeChecked();
    expect(
      within(departmentRow).getByRole('spinbutton', { name: '优先级' }),
    ).toHaveValue('1');

    expect(within(emptyRow).queryByText('研发部')).not.toBeInTheDocument();
    expect(within(emptyRow).queryByText('管理员组')).not.toBeInTheDocument();
    expect(emptyRow).toHaveTextContent('产品空间');
    expect(within(emptyRow).queryByText('成员')).not.toBeInTheDocument();
    expect(
      within(emptyRow).getByRole('spinbutton', { name: '优先级' }),
    ).toHaveValue('0');

    const nodeSelect = within(groupRow).getByRole('combobox', {
      name: '来源部门 / 组',
    });
    const nodeDropdown = await openDropdown(nodeSelect);
    expect(
      within(nodeDropdown).getByText('研发部', {
        selector: '.ant-select-item-option-content',
      }),
    ).toBeInTheDocument();
    expect(
      within(nodeDropdown).getByText('管理员组', {
        selector: '.ant-select-item-option-content',
      }),
    ).toBeInTheDocument();
    await pickOption(nodeDropdown, '管理员组');

    const workspaceSelect = within(dataRows()[0]).getByRole('combobox', {
      name: '目标工作空间',
    });
    const workspaceDropdown = await openDropdown(workspaceSelect);
    expect(
      within(workspaceDropdown).getByText('产品空间', {
        selector: '.ant-select-item-option-content',
      }),
    ).toBeInTheDocument();
    expect(
      within(workspaceDropdown).getByText('研发空间', {
        selector: '.ant-select-item-option-content',
      }),
    ).toBeInTheDocument();
    await pickOption(workspaceDropdown, '产品空间');

    const roleSelect = within(dataRows()[0]).getByRole('combobox', {
      name: '普通角色',
    });
    const roleDropdown = await openDropdown(roleSelect);
    expect(
      within(roleDropdown).getByText('成员', {
        selector: '.ant-select-item-option-content',
      }),
    ).toBeInTheDocument();
    expect(
      within(roleDropdown).getByText('管理员', {
        selector: '.ant-select-item-option-content',
      }),
    ).toBeInTheDocument();
    expect(
      within(roleDropdown).queryByText('研发负责人', {
        selector: '.ant-select-item-option-content',
      }),
    ).not.toBeInTheDocument();
    await pickOption(roleDropdown, '成员');
  });

  it('edits node, workspace, dependent role, descendants and priority then saves and reloads', async () => {
    const { put, ruleReads } = serve({
      rules: [
        {
          id: 1,
          nodeType: 'ORG',
          nodeExternalId: 'dept-1',
          includeDescendants: false,
          workspaceId: 3,
          roleId: 7,
          priority: 1,
        },
      ],
    });
    render(<DirectoryRoleRulesEditor sourceId={9} />);
    await waitFor(() => expect(dataRows()).toHaveLength(1));
    expect(dataRows()[0]).toHaveTextContent('研发部');
    expect(dataRows()[0]).toHaveTextContent('产品空间');
    expect(dataRows()[0]).toHaveTextContent('成员');

    let row = dataRows()[0];
    await chooseOption(
      within(row).getByRole('combobox', { name: '来源部门 / 组' }),
      '管理员组',
    );
    await waitFor(() => expect(dataRows()[0]).toHaveTextContent('管理员组'));

    row = dataRows()[0];
    await chooseOption(
      within(row).getByRole('combobox', { name: '来源部门 / 组' }),
      '研发部',
    );
    await waitFor(() => expect(dataRows()[0]).toHaveTextContent('研发部'));

    row = dataRows()[0];
    await chooseOption(
      within(row).getByRole('combobox', { name: '目标工作空间' }),
      '研发空间',
    );
    await waitFor(() => expect(dataRows()[0]).toHaveTextContent('研发空间'));
    expect(within(dataRows()[0]).queryByText('成员')).not.toBeInTheDocument();

    row = dataRows()[0];
    const roleDropdown = await openDropdown(
      within(row).getByRole('combobox', { name: '普通角色' }),
    );
    expect(
      within(roleDropdown).queryByText('成员', {
        selector: '.ant-select-item-option-content',
      }),
    ).not.toBeInTheDocument();
    expect(
      within(roleDropdown).getByText('研发负责人', {
        selector: '.ant-select-item-option-content',
      }),
    ).toBeInTheDocument();
    await pickOption(roleDropdown, '研发负责人');
    await waitFor(() => expect(dataRows()[0]).toHaveTextContent('研发负责人'));

    row = dataRows()[0];
    const descendants = within(row).getByRole('checkbox', {
      name: '包含下级部门',
    });
    expect(descendants).not.toBeChecked();
    await userEvent.click(descendants);
    await waitFor(() =>
      expect(
        within(dataRows()[0]).getByRole('checkbox', { name: '包含下级部门' }),
      ).toBeChecked(),
    );

    row = dataRows()[0];
    fireEvent.change(within(row).getByRole('spinbutton', { name: '优先级' }), {
      target: { value: '5' },
    });

    const save = screen.getByRole('button', { name: '保存配置' });
    await userEvent.click(save);
    await waitFor(() =>
      expect(put).toHaveBeenCalledWith(`${root}/role-rules`, {
        items: [
          {
            id: 1,
            nodeType: 'ORG',
            nodeExternalId: 'dept-1',
            includeDescendants: true,
            workspaceId: 4,
            roleId: 9,
            priority: 5,
          },
        ],
      }),
    );
    await waitFor(() => expect(ruleReads()).toBe(2));
    await waitFor(() => expect(save).not.toHaveClass('ant-btn-loading'));
    expect(dataRows()[0]).toHaveTextContent('研发部');
    expect(dataRows()[0]).toHaveTextContent('研发空间');
    expect(dataRows()[0]).toHaveTextContent('研发负责人');
  });

  it('adds and removes rows, resets the role on workspace change and maps a cleared priority to zero', async () => {
    const { put } = serve({
      rules: [
        {
          id: 1,
          nodeType: 'ORG',
          nodeExternalId: 'dept-1',
          includeDescendants: false,
          workspaceId: 3,
          roleId: 7,
          priority: 3,
        },
      ],
    });
    render(<DirectoryRoleRulesEditor sourceId={9} />);
    await waitFor(() => expect(dataRows()).toHaveLength(1));

    await userEvent.click(screen.getByRole('button', { name: '添加规则' }));
    await waitFor(() => expect(dataRows()).toHaveLength(2));
    const addedRow = dataRows()[1];
    expect(within(addedRow).queryByText('研发部')).not.toBeInTheDocument();
    expect(
      within(addedRow).getByRole('checkbox', { name: '包含下级部门' }),
    ).not.toBeChecked();
    expect(
      within(addedRow).getByRole('spinbutton', { name: '优先级' }),
    ).toHaveValue('0');

    await userEvent.click(
      within(dataRows()[0]).getByRole('button', { name: '删除' }),
    );
    await waitFor(() => expect(dataRows()).toHaveLength(1));
    expect(within(dataRows()[0]).queryByText('研发部')).not.toBeInTheDocument();

    let row = dataRows()[0];
    await chooseOption(
      within(row).getByRole('combobox', { name: '来源部门 / 组' }),
      '管理员组',
    );
    await waitFor(() => expect(dataRows()[0]).toHaveTextContent('管理员组'));

    row = dataRows()[0];
    await chooseOption(
      within(row).getByRole('combobox', { name: '目标工作空间' }),
      '产品空间',
    );
    await waitFor(() => expect(dataRows()[0]).toHaveTextContent('产品空间'));

    row = dataRows()[0];
    const roleDropdown = await openDropdown(
      within(row).getByRole('combobox', { name: '普通角色' }),
    );
    expect(
      within(roleDropdown).getByText('管理员', {
        selector: '.ant-select-item-option-content',
      }),
    ).toBeInTheDocument();
    await pickOption(roleDropdown, '管理员');
    await waitFor(() =>
      expect(within(dataRows()[0]).getByTitle('管理员')).toBeInTheDocument(),
    );

    row = dataRows()[0];
    await chooseOption(
      within(row).getByRole('combobox', { name: '目标工作空间' }),
      '研发空间',
    );
    await waitFor(() => expect(dataRows()[0]).toHaveTextContent('研发空间'));
    await waitFor(() =>
      expect(within(dataRows()[0]).queryByTitle('管理员')).not.toBeInTheDocument(),
    );

    const priority = within(dataRows()[0]).getByRole('spinbutton', {
      name: '优先级',
    });
    fireEvent.change(priority, { target: { value: '7' } });
    fireEvent.change(priority, { target: { value: '' } });
    fireEvent.blur(priority);

    const save = screen.getByRole('button', { name: '保存配置' });
    await userEvent.click(save);
    await waitFor(() =>
      expect(put).toHaveBeenCalledWith(`${root}/role-rules`, {
        items: [
          {
            nodeType: 'GROUP',
            nodeExternalId: 'grp-1',
            includeDescendants: false,
            workspaceId: 4,
            roleId: null,
            priority: 0,
          },
        ],
      }),
    );
    await waitFor(() => expect(save).not.toHaveClass('ant-btn-loading'));
  });

  it('shows an Error message on load failure and reloads from the refresh action', async () => {
    const { get, ruleReads } = serve({ failLoad: 'error' });
    render(<DirectoryRoleRulesEditor sourceId={9} />);

    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('目录规则读取失败');
    expect(
      screen.queryByRole('combobox', { name: '来源部门 / 组' }),
    ).not.toBeInTheDocument();

    await userEvent.click(
      within(alert).getByRole('button', { name: '刷新运行结果' }),
    );
    await waitFor(() => expect(dataRows()).toHaveLength(3));
    await waitFor(() =>
      expect(screen.queryByRole('alert')).not.toBeInTheDocument(),
    );
    expect(ruleReads()).toBe(2);
    expect(
      get.mock.calls.filter(([url]) => url === `${root}/role-rules`),
    ).toHaveLength(2);
  });

  it('falls back to the translated error on a non-Error load failure', async () => {
    const { ruleReads } = serve({ failLoad: 'other' });
    render(<DirectoryRoleRulesEditor sourceId={9} />);

    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('操作失败，请核对配置后重试');
    expect(
      screen.queryByRole('combobox', { name: '来源部门 / 组' }),
    ).not.toBeInTheDocument();

    await userEvent.click(
      within(alert).getByRole('button', { name: '刷新运行结果' }),
    );
    await waitFor(() => expect(dataRows()).toHaveLength(3));
    await waitFor(() =>
      expect(screen.queryByRole('alert')).not.toBeInTheDocument(),
    );
    expect(ruleReads()).toBe(2);
  });

  it('shows an Error save failure and resets the busy state after finishing', async () => {
    const { put, ruleReads } = serve({ rules: [defaultRules[0]] });
    let rejectPut!: (error: unknown) => void;
    put.mockImplementationOnce(
      () =>
        new Promise<never>((_, reject) => {
          rejectPut = reject;
        }),
    );
    render(<DirectoryRoleRulesEditor sourceId={9} />);
    await waitFor(() => expect(dataRows()).toHaveLength(1));

    const save = screen.getByRole('button', { name: '保存配置' });
    await userEvent.click(save);
    await waitFor(() => expect(save).toHaveClass('ant-btn-loading'));
    expect(put).toHaveBeenCalledWith(`${root}/role-rules`, {
      items: [defaultRules[0]],
    });

    rejectPut(new Error('保存规则失败'));
    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('保存规则失败');
    await waitFor(() => expect(save).not.toHaveClass('ant-btn-loading'));
    expect(ruleReads()).toBe(1);
  });

  it('falls back to the translated error on a non-Error save failure', async () => {
    const { put } = serve({ rules: [defaultRules[0]] });
    put.mockRejectedValueOnce({ reason: 'offline' } as never);
    render(<DirectoryRoleRulesEditor sourceId={9} />);
    await waitFor(() => expect(dataRows()).toHaveLength(1));

    const save = screen.getByRole('button', { name: '保存配置' });
    await userEvent.click(save);
    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('操作失败，请核对配置后重试');
    await waitFor(() => expect(save).not.toHaveClass('ant-btn-loading'));
    expect(put).toHaveBeenCalledWith(`${root}/role-rules`, {
      items: [defaultRules[0]],
    });
  });
});
