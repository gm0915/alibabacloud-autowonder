import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { I18nextProvider } from 'react-i18next';
import { http, HttpResponse } from 'msw';
import { server } from '@/test/mocks/server';
import { i18n } from '@/shared/i18n';
import { ScopeConfigModal } from './ScopeConfigModal';
import type { ScopeConfig, WorkitemEntryVO } from './types';

const baseScope: ScopeConfig = {
  mode: 'ALL',
  workitemIds: [],
  tags: [],
  workTypes: [],
  maxPriority: null,
  titleKeywords: [],
};

function makeWorkitemEntry(overrides: Partial<WorkitemEntryVO> & { id: number; title: string }): WorkitemEntryVO {
  return {
    workType: 'REQ',
    priority: 1,
    statusName: '开发中',
    statusCategory: 'IN_PROGRESS',
    assigneeType: 'AGENT',
    assigneeRef: 1,
    assigneeName: 'RD',
    executionStatus: null,
    pendingDecision: false,
    progressAvailable: true,
    version: 1,
    tags: [],
    gmtModified: null,
    classification: 'AUTO_READY',
    mutedFrom: null,
    inScope: true,
    pinned: false,
    canAutoDispatch: true,
    blockReason: null,
    blockReasonCode: null,
    targetAgentId: null,
    targetAgentName: null,
    recommendedOptionIndex: null,
    recommendedOptionLabel: null,
    card: null,
    guard: {
      tenantId: 1,
      workitemId: overrides.id,
      muted: false,
      muteReason: null,
      mutedBy: null,
      lastAutoDispatchAt: null,
      lastAutoVersion: null,
      lastDecisionId: null,
      consecutiveAutoCount: 0,
      circuitBroken: false,
      failedRetryCount: 0,
    },
    ...overrides,
  };
}

function renderModal(
  overrides?: Partial<ScopeConfig>,
  onSave = vi.fn(),
  onCancel = vi.fn(),
  saving = false,
  workitems: WorkitemEntryVO[] = [],
) {
  const scope = { ...baseScope, ...overrides };
  render(
    <I18nextProvider i18n={i18n}>
      <ScopeConfigModal
        open
        scope={scope}
        workitems={workitems}
        saving={saving}
        onCancel={onCancel}
        onSave={onSave}
      />
    </I18nextProvider>,
  );
  return { onSave, onCancel };
}

describe('ScopeConfigModal', () => {
  beforeEach(async () => {
    await i18n.changeLanguage('zh-CN');
  });

  it('parses strict scope edits into deduplicated normalized values', () => {
    const { onSave } = renderModal({
      mode: 'STRICT',
      workitemIds: [1],
      tags: ['pricing'],
      workTypes: ['req'],
      maxPriority: 1,
      titleKeywords: ['vpc'],
    });

    fireEvent.click(screen.getByLabelText('优先范围（命中工单优先，余槽处理其他）'));
    fireEvent.change(screen.getByPlaceholderText('例如：40535, 40540, 40541'), {
      target: { value: ' #2, 3，2;bad;4 ' },
    });
    fireEvent.change(screen.getByPlaceholderText('例如：pricing, p0'), {
      target: { value: 'pricing, p0' },
    });
    const workTypesItem = screen.getByText('工单类型（逗号分隔，如 REQ, BUG, TASK）').closest('.ant-form-item')!;
    fireEvent.change(within(workTypesItem as HTMLElement).getByRole('textbox'), {
      target: { value: 'req, bug' },
    });
    fireEvent.change(screen.getByPlaceholderText('例如：CloudFirewall, ECS'), {
      target: { value: 'vpc, ECS' },
    });
    const numberInput = screen.getAllByRole('spinbutton')[0];
    fireEvent.change(numberInput, { target: { value: '2' } });
    fireEvent.click(screen.getByRole('button', { name: '保存范围' }));

    expect(onSave).toHaveBeenCalledWith({
      mode: 'PRIORITY_FIRST',
      workitemIds: [2, 3, 4],
      tags: ['pricing', 'p0'],
      workTypes: ['REQ', 'BUG'],
      maxPriority: 2,
      titleKeywords: ['vpc', 'ECS'],
    });
  });

  it('supports clearing inputs, resetting to all, cancelling and saving state', () => {
    const { onSave, onCancel } = renderModal({
      mode: 'STRICT',
      workitemIds: [10],
      maxPriority: 2,
    });

    const numberInput = screen.getAllByRole('spinbutton')[0];
    fireEvent.change(numberInput, { target: { value: '' } });
    fireEvent.click(screen.getByRole('button', { name: '保存范围' }));
    expect(onSave).toHaveBeenLastCalledWith(expect.objectContaining({
      mode: 'STRICT',
      workitemIds: [10],
      maxPriority: null,
    }));

    fireEvent.click(screen.getByRole('button', { name: '清空为全部' }));
    expect(onSave).toHaveBeenLastCalledWith({
      mode: 'ALL',
      workitemIds: [],
      tags: [],
      workTypes: [],
      maxPriority: null,
      titleKeywords: [],
    });

    const close = screen.queryByRole('button', { name: 'Close' });
    if (close) {
      fireEvent.click(close);
      expect(onCancel).toHaveBeenCalled();
    }

    fireEvent.click(screen.getByLabelText('全部工单（不限制范围）'));
    expect(screen.queryByPlaceholderText('例如：40535, 40540, 40541')).not.toBeInTheDocument();
  });

  it('checks whether a workitem is in scope and supports quick 1-2 ID addition', () => {
    const { onSave } = renderModal(
      { mode: 'STRICT', workitemIds: [40520] },
      vi.fn(),
      vi.fn(),
      false,
      [
        makeWorkitemEntry({ id: 40520, title: 'ECS 询价映射' }),
        makeWorkitemEntry({ id: 44064, title: 'RDS 资源化支持', inScope: false }),
      ],
    );

    const lookupInput = screen.getByPlaceholderText(/输入工单 ID、外部单号或标题关键词/);

    // Check an item already in whitelist.
    fireEvent.change(lookupInput, { target: { value: '#40520' } });
    const resultsRegion = screen.getByRole('region', { name: '工单范围查询与搜索结果' });
    expect(within(resultsRegion).getByText('在范围内 · 白名单')).toBeInTheDocument();
    expect(within(resultsRegion).getByText('ECS 询价映射')).toBeInTheDocument();

    // Check an item outside scope and quick-add it with one click.
    fireEvent.change(lookupInput, { target: { value: '44064' } });
    expect(within(resultsRegion).getByText('不在范围内')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /加入 #44064/ }));

    // Add 2 more IDs in one shot via quick batch add.
    fireEvent.change(lookupInput, { target: { value: '44065, 44066' } });
    fireEvent.click(screen.getByRole('button', { name: /批量加入 2 张/ }));

    fireEvent.click(screen.getByRole('button', { name: '保存范围' }));
    expect(onSave).toHaveBeenCalledWith(expect.objectContaining({
      mode: 'STRICT',
      workitemIds: [40520, 44064, 44065, 44066],
    }));
  });

  it('searches same-workspace workitems remotely, shows rule matches, and adds/removes in one click', async () => {
    server.use(
      http.get('/api/workitems', ({ request }) => {
        const keyword = new URL(request.url).searchParams.get('keyword');
        if (keyword === 'CloudFirewall') {
          return HttpResponse.json({
            success: true,
            code: '0',
            message: '',
            data: {
              list: [
                {
                  id: 50101,
                  title: 'CloudFirewall 规则同步',
                  workType: 'REQ',
                  priority: 1,
                  statusName: '待处理',
                  statusCategory: 'NEW',
                  tags: ['firewall'],
                },
                {
                  id: 50102,
                  title: 'CloudFirewall 计费映射',
                  workType: 'REQ',
                  priority: 1,
                  statusName: '开发中',
                  statusCategory: 'IN_PROGRESS',
                  tags: ['pricing'],
                },
              ],
              total: 2,
              page: 1,
              size: 15,
            },
          });
        }
        return HttpResponse.json({ success: true, code: '0', message: '', data: { list: [], total: 0, page: 1, size: 15 } });
      }),
    );

    const { onSave } = renderModal({
      mode: 'STRICT',
      workitemIds: [40520],
      tags: ['pricing'],
    });

    const lookupInput = screen.getByPlaceholderText(/输入工单 ID、外部单号或标题关键词/);
    fireEvent.change(lookupInput, { target: { value: 'CloudFirewall' } });

    const resultsRegion = screen.getByRole('region', { name: '工单范围查询与搜索结果' });
    expect(await within(resultsRegion).findByText('CloudFirewall 规则同步')).toBeInTheDocument();
    expect(within(resultsRegion).getByText('CloudFirewall 计费映射')).toBeInTheDocument();
    // 50102 matches tag=pricing -> rule match; 50101 does not -> out of scope.
    expect(within(resultsRegion).getByText('在范围内 · 命中规则')).toBeInTheDocument();
    expect(within(resultsRegion).getByText('不在范围内')).toBeInTheDocument();

    const addButtons = within(resultsRegion).getAllByRole('button', { name: /加入范围/ });
    fireEvent.click(addButtons[0]);

    await waitFor(() => {
      expect(within(resultsRegion).getByText('在范围内 · 白名单')).toBeInTheDocument();
    });

    fireEvent.click(screen.getByRole('button', { name: '保存范围' }));
    expect(onSave).toHaveBeenCalledWith(expect.objectContaining({
      mode: 'STRICT',
      workitemIds: [40520, 50101],
      tags: ['pricing'],
    }));
  });

  it('filters a large whitelist and allows removing chips or expanding all', () => {
    const manyIds = Array.from({ length: 45 }, (_, idx) => 1000 + idx);
    const { onSave } = renderModal({
      mode: 'STRICT',
      workitemIds: manyIds,
    });

    expect(screen.getByRole('button', { name: '展开全部 45 张' })).toBeInTheDocument();

    const filterInput = screen.getByPlaceholderText('在已选白名单中按 ID 或标题筛选...');
    fireEvent.change(filterInput, { target: { value: '1044' } });
    expect(screen.getByText('#1044')).toBeInTheDocument();
    expect(screen.queryByText('#1000')).not.toBeInTheDocument();

    // Remove #1044 via chip close button.
    const chip = screen.getByText('#1044').closest('.ant-tag')!;
    const closeIcon = chip.querySelector('.ant-tag-close-icon')!;
    fireEvent.click(closeIcon);

    fireEvent.click(screen.getByRole('button', { name: '保存范围' }));
    expect(onSave).toHaveBeenCalledWith(expect.objectContaining({
      workitemIds: manyIds.filter((id) => id !== 1044),
    }));
  });
});
