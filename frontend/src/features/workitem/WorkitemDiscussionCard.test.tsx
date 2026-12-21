import { describe, it, expect, beforeEach, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';

vi.mock('@/features/discussion/api', () => ({
  approvalApi: { overview: vi.fn() },
  discussionApi: { ensure: vi.fn() },
}));

import { WorkitemDiscussionCard } from './components/WorkitemDiscussionCard';
import { approvalApi, discussionApi } from '@/features/discussion/api';

vi.mock('@/shared/auth/store', () => ({
  useAuthStore: (selector: (state: unknown) => unknown) => selector({ currentWorkspace: { id: 42 } }),
}));

function Destination() {
  const location = useLocation();
  return <div>{location.pathname + location.search}</div>;
}

const overview = {
  policy: null,
  round: null,
  classification: null,
  spec: null,
  grant: null,
  chief: { ready: true, agentId: 3, executorId: 4, reason: null },
  discussionKey: null as string | null,
};

function renderCard(statusCategory = 'IN_PROGRESS') {
  return render(
    <MemoryRouter initialEntries={['/workitems/100']}>
      <Routes>
        <Route path="/workitems/100" element={<WorkitemDiscussionCard workitemId="100" statusCategory={statusCategory} />} />
        <Route path="/discussions/:key" element={<Destination />} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('WorkitemDiscussionCard', () => {
  beforeEach(() => {
    vi.mocked(approvalApi.overview).mockReset().mockResolvedValue(overview);
    vi.mocked(discussionApi.ensure).mockReset();
  });

  it('links to the existing discussion and shows approval summary', async () => {
    vi.mocked(approvalApi.overview).mockResolvedValue({
      ...overview,
      policy: {
        version: 3,
        reason: 'init',
        modules: [],
        groups: [],
        chief: overview.chief,
      },
      discussionKey: 'key-a',
    });

    renderCard();

    expect(await screen.findByText('讨论与执行审批')).toBeInTheDocument();
    expect(screen.getByText('当前规则 V3')).toBeInTheDocument();
    expect(screen.getByRole('link')).toHaveAttribute('href', '/discussions/key-a?workspaceId=42');
    expect(screen.getByRole('button', { name: '进入讨论' })).toBeEnabled();
    expect(screen.queryByRole('button', { name: '邀请本地助手' })).not.toBeInTheDocument();
  });

  it('starts a discussion and navigates to its fixed link', async () => {
    vi.mocked(approvalApi.overview).mockResolvedValue({ ...overview,
      chief: { ready: false, agentId: null, executorId: null, reason: 'CONFIGURATION_REQUIRED' } });
    vi.mocked(discussionApi.ensure).mockResolvedValue({
      id: 10,
      tenantId: 1,
      workitemId: 100,
      discussionKey: 'key-b',
      lifecycle: 'OPEN' as const,
      lifecycleVersion: 1,
      closedReason: null,
      closedAt: null,
      createdBy: 7,
      createdAt: 1,
    });

    renderCard();
    expect(await screen.findByText('空间未启用执行审批')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '邀请本地助手' })).not.toBeInTheDocument();
    expect(screen.queryByText('暂无有效批准')).not.toBeInTheDocument();
    fireEvent.click(await screen.findByRole('button', { name: '发起讨论' }));

    await waitFor(() => expect(discussionApi.ensure).toHaveBeenCalledWith(100));
    expect(await screen.findByText('/discussions/key-b?workspaceId=1')).toBeInTheDocument();
  });

  it('hides the entry for terminal workitems without a discussion', async () => {
    const { container } = renderCard('DONE');
    await waitFor(() => expect(approvalApi.overview).toHaveBeenCalled());
    expect(container).toBeEmptyDOMElement();
  });

  it('refreshes the authoritative current scope after regaining focus', async () => {
    const value = { ...overview, discussionKey: 'key-a',
      grant: { id: 1, status: 'ACTIVE', policyVersion: 1, specDigest: 'digest', expiresAt: Date.now() + 100000 },
      executionPreflight: { enabled: true, allowed: true, reason: null as string | null, discussionKey: 'key-a' },
    };
    vi.mocked(approvalApi.overview).mockResolvedValue(value);
    renderCard();
    expect(await screen.findByText(/^批准有效：/)).toBeInTheDocument();
    vi.mocked(approvalApi.overview).mockResolvedValue({ ...value,
      executionPreflight: { ...value.executionPreflight, allowed: false, reason: 'SPEC_CHANGED' },
    });
    fireEvent.focus(window);
    expect(await screen.findByText('旧批准已失效，执行前需重新审批')).toBeInTheDocument();
  });


  it('does not label an unavailable overview as disabled approval', async () => {
    vi.mocked(approvalApi.overview).mockRejectedValue(new Error('offline'));
    renderCard();
    expect(await screen.findByText('无法确认当前执行审批状态，请重试')).toBeInTheDocument();
    expect(screen.queryByText('空间未启用执行审批')).not.toBeInTheDocument();
  });

});
