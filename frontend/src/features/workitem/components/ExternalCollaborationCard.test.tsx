import { afterEach, describe, expect, it } from 'vitest';
import { act, cleanup, render, screen, within } from '@testing-library/react';
import { i18n } from '@/shared/i18n';
import { ExternalCollaborationCard } from './ExternalCollaborationCard';
import type { ExternalCollaboration } from '@/shared/types/workitem';

afterEach(async () => { cleanup(); await act(async () => { await i18n.changeLanguage('zh-CN'); }); });

function collaboration(overrides: Partial<ExternalCollaboration> = {}): ExternalCollaboration {
  return {
    provider: 'AONE',
    externalProjectId: '2087214',
    externalWorkitemId: '86623162',
    externalUrl: 'https://project.aone.example/86623162',
    sourceStatusId: '1807',
    sourceStatusName: '已发布待需求方验收',
    sourceLifecycle: 'ACTIVE',
    reporter: null,
    businessOwner: null,
    principalRelations: [],
    lastSyncAt: '2026-10-12T08:00:00Z',
    syncStatus: 'HEALTHY',
    lastErrorCode: null,
    lastError: null,
    ...overrides,
  };
}

function alertOf(container: HTMLElement) {
  return container.querySelector('.ant-alert') as HTMLElement | null;
}

describe('ExternalCollaborationCard existing sync statuses', () => {
  it('localizes attention status without translating source diagnostics', async () => {
    render(<ExternalCollaborationCard collaboration={collaboration({
      syncStatus: 'ACTION_REQUIRED',
      lastErrorCode: 'SOURCE_UNAVAILABLE',
      lastError: '来源原始诊断',
    })} />);
    expect(screen.getByText('需要处理')).toBeInTheDocument();
    expect(screen.getByText('来源原始诊断')).toBeInTheDocument();
    await act(async () => { await i18n.changeLanguage('en-US'); });
    expect(screen.getByText('Needs attention')).toBeInTheDocument();
    expect(screen.getByText('SOURCE_UNAVAILABLE')).toBeInTheDocument();
    expect(screen.getByText('来源原始诊断')).toBeInTheDocument();
  });

  it('uses collaboration.actionRequired as the action-required alert title in both locales', async () => {
    const view = render(<ExternalCollaborationCard collaboration={collaboration({
      syncStatus: 'ACTION_REQUIRED',
      lastErrorCode: 'MANUAL_ACTION_REQUIRED',
      lastError: '外部工单已流转至需要人工处理的节点',
    })} />);

    const alert = alertOf(view.container);
    expect(alert).not.toBeNull();
    expect(alert).toHaveClass('ant-alert-warning');
    expect(within(alert as HTMLElement).getByText('外部工单同步需要处理')).toBeInTheDocument();
    expect(within(view.container).getByText('需要处理')).toBeInTheDocument();
    expect(within(alert as HTMLElement).getByText('MANUAL_ACTION_REQUIRED')).toHaveClass('aw-notice-tip-code');

    await act(async () => { await i18n.changeLanguage('en-US'); });
    expect(within(alert as HTMLElement).getByText('External work item sync needs attention')).toBeInTheDocument();
  });

  it('omits the diagnostic code hint when lastErrorCode is empty', () => {
    const view = render(<ExternalCollaborationCard collaboration={collaboration({
      syncStatus: 'ACTION_REQUIRED',
      lastErrorCode: null,
      lastError: '外部工单需要人工处理',
    })} />);

    const alert = alertOf(view.container);
    expect(alert).not.toBeNull();
    expect(within(alert as HTMLElement).getByText('外部工单同步需要处理')).toBeInTheDocument();
    expect(within(alert as HTMLElement).getByText('外部工单需要人工处理')).toBeInTheDocument();
    expect(view.container.querySelector('.aw-notice-tip-code')).toBeNull();
  });

  it('never renders an alert when lastError is empty even if a code is present', () => {
    const view = render(<ExternalCollaborationCard collaboration={collaboration({
      syncStatus: 'ACTION_REQUIRED',
      lastErrorCode: 'MANUAL_ACTION_REQUIRED',
      lastError: null,
    })} />);

    expect(view.container.querySelector('.ant-alert')).toBeNull();
  });

  it('falls back to the raw sync status label for unknown statuses without an alert', () => {
    const view = render(<ExternalCollaborationCard collaboration={collaboration({
      syncStatus: 'UNRECOGNIZED' as ExternalCollaboration['syncStatus'],
    })} />);

    expect(within(view.container).getByText('UNRECOGNIZED')).toBeInTheDocument();
    expect(view.container.querySelector('.ant-alert')).toBeNull();
  });

  it('does not render an alert for a healthy sync even when a stale error is still attached', () => {
    const view = render(<ExternalCollaborationCard collaboration={collaboration({
      syncStatus: 'HEALTHY',
      lastErrorCode: null,
      lastError: '本单执行中，上一次同步暂缓',
    })} />);

    expect(screen.getByText('同步正常')).toBeInTheDocument();
    expect(view.container.querySelector('.ant-alert')).toBeNull();
  });
});
