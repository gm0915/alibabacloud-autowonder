import { describe, it, expect, beforeEach, vi } from 'vitest';

vi.mock('@/shared/api/client', () => ({
  apiClient: {
    get: vi.fn(),
    post: vi.fn(),
    delete: vi.fn(),
  },
}));

import {
  approvalApi,
  discussionApi,
  isChiefMessage,
  isHumanMessage,
  isPendingRound,
  isSystemMessage,
} from './api';
import { apiClient } from '@/shared/api/client';

describe('discussion api client', () => {
  beforeEach(() => {
    vi.mocked(apiClient.get).mockReset().mockResolvedValue({ data: null });
    vi.mocked(apiClient.post).mockReset().mockResolvedValue({ data: null });
    vi.mocked(apiClient.delete).mockReset().mockResolvedValue({ data: null });
  });

  it('requests a reply for one selected worker and the posted message', async () => {
    await discussionApi.agentReply('a/b', 51, 8);
    expect(apiClient.post).toHaveBeenCalledWith('/api/discussions/a%2Fb/messages/51/agents/8/reply', {}, { timeout: 135000 });
  });

  it('covers participant, chief and cross-discussion endpoints', async () => {
    await discussionApi.inviteParticipant('key-a', 8);
    expect(apiClient.post).toHaveBeenCalledWith('/api/discussions/key-a/participants', { userId: 8 });
    await discussionApi.removeParticipant('key-a', 8);
    expect(apiClient.delete).toHaveBeenCalledWith('/api/discussions/key-a/participants/8');
    await discussionApi.message('key-a', 9);
    expect(apiClient.get).toHaveBeenCalledWith('/api/discussions/key-a/messages/9');
    await discussionApi.chief('key-a', 'SUMMARY');
    expect(apiClient.post).toHaveBeenCalledWith('/api/discussions/key-a/chief', { action: 'SUMMARY' }, { timeout: 135_000 });
    await discussionApi.chief('key-a', 'REPLY', 9);
    expect(apiClient.post).toHaveBeenLastCalledWith('/api/discussions/key-a/chief',
      { action: 'REPLY', sourceMessageId: 9 }, { timeout: 135_000 });
    await discussionApi.chief('key-a', 'SUMMARY', 10);
    expect(apiClient.post).toHaveBeenLastCalledWith('/api/discussions/key-a/chief',
      { action: 'SUMMARY', sourceMessageId: 10, explicitSummary: true }, { timeout: 135_000 });
    await discussionApi.summaries('key-a');
    expect(apiClient.get).toHaveBeenCalledWith('/api/discussions/key-a/summaries');
    await discussionApi.proposals('key-a');
    expect(apiClient.get).toHaveBeenCalledWith('/api/discussions/key-a/proposals');
    await discussionApi.adoptProposal('key-a', 9);
    expect(apiClient.post).toHaveBeenCalledWith('/api/discussions/key-a/proposals/9/adopt');
    await discussionApi.searchAll('hi', { senderId: 8 });
    expect(apiClient.get).toHaveBeenCalledWith('/api/discussions/search', {
      params: { q: 'hi', senderId: 8, from: undefined, to: undefined, cursor: undefined },
    });
  });

  it('passes sender and time filters to message search', async () => {
    await discussionApi.search('key-a', 'hi', { senderId: 8, from: 10, to: 20 });

    expect(apiClient.get).toHaveBeenCalledWith('/api/discussions/key-a/search', {
      params: { q: 'hi', senderId: 8, from: 10, to: 20, cursor: undefined },
    });
  });

  it('omits empty search filters', async () => {
    await discussionApi.search('key-a', 'hi', { senderId: 0 });

    expect(apiClient.get).toHaveBeenCalledWith('/api/discussions/key-a/search', {
      params: { q: 'hi', senderId: undefined, from: undefined, to: undefined, cursor: undefined },
    });
  });

  it('triggers the server-side classification task without a body', async () => {
    await approvalApi.classify(100);

    expect(apiClient.post).toHaveBeenCalledWith('/api/workitem-approval/classify', null, {
      params: { workitemId: 100 },
      timeout: 135_000,
    });
  });

  it('reads and publishes the execution approval policy', async () => {
    await approvalApi.policy();
    expect(apiClient.get).toHaveBeenCalledWith('/api/workitem-approval/policy');

    const body = { reason: 'init', modules: [], groups: [] };
    await approvalApi.publishPolicy(body);
    expect(apiClient.post).toHaveBeenCalledWith('/api/workitem-approval/policy/publish', body);
  });

  it('uploads discussion attachments as multipart files', async () => {
    const append = vi.spyOn(FormData.prototype, 'append');
    const file = new File(['hello'], 'a.txt', { type: 'text/plain' });

    await discussionApi.uploadAttachments('key-a', [file]);

    expect(append).toHaveBeenCalledWith('files', file);
    expect(apiClient.post).toHaveBeenCalledWith(
      '/api/discussions/key-a/attachments',
      expect.any(FormData),
      { headers: { 'Content-Type': 'multipart/form-data' } },
    );
    append.mockRestore();
  });

  it('covers discussion and approval api wrappers', async () => {
    await discussionApi.listMine();
    expect(apiClient.get).toHaveBeenCalledWith('/api/discussions');
    await discussionApi.get('key-a');
    expect(apiClient.get).toHaveBeenCalledWith('/api/discussions/key-a');
    await discussionApi.join('key-a');
    expect(apiClient.post).toHaveBeenCalledWith('/api/discussions/key-a/join');
    await discussionApi.ensure(100);
    expect(apiClient.post).toHaveBeenCalledWith('/api/discussions/by-workitem/100');
    await discussionApi.messages('key-a', 5);
    expect(apiClient.get).toHaveBeenCalledWith('/api/discussions/key-a/messages', {
      params: { beforeId: 5 },
    });
    const message = { content: 'hi', clientMsgId: 'c1' };
    await discussionApi.post('key-a', message);
    expect(apiClient.post).toHaveBeenCalledWith('/api/discussions/key-a/messages', message);
    await discussionApi.revoke('key-a', 9);
    expect(apiClient.post).toHaveBeenCalledWith('/api/discussions/key-a/messages/9/revoke');
    await approvalApi.freeze(100);
    expect(apiClient.post).toHaveBeenCalledWith('/api/workitem-approval/spec/freeze', null, {
      params: { workitemId: 100 },
    });
    await approvalApi.openRound(100);
    expect(apiClient.post).toHaveBeenCalledWith('/api/workitem-approval/rounds', null, {
      params: { workitemId: 100 },
    });
    const vote = { groupKey: 'MODULE:auth', decision: 'APPROVE' as const };
    await approvalApi.vote(20, vote);
    expect(apiClient.post).toHaveBeenCalledWith('/api/workitem-approval/rounds/20/votes', vote);
    await approvalApi.revokeGrant(5, 'stop');
    expect(apiClient.post).toHaveBeenCalledWith('/api/workitem-approval/grants/5/revoke', { reason: 'stop' });

    expect(isSystemMessage({ senderType: 'SYSTEM' } as never)).toBe(true);
    expect(isHumanMessage({ senderType: 'HUMAN' } as never)).toBe(true);
    expect(isChiefMessage({ senderType: 'CHIEF' } as never)).toBe(true);
    expect(isPendingRound({ status: 'PENDING' })).toBe(true);
  });

  it('resolves attachment links and policy validation endpoints', async () => {
    await discussionApi.attachmentLink('key-a', 77);
    expect(apiClient.get).toHaveBeenCalledWith('/api/discussions/key-a/attachments/77/link');

    const body = { reason: 'init', modules: [], groups: [] };
    await approvalApi.validatePolicy(body);
    expect(apiClient.post).toHaveBeenCalledWith('/api/workitem-approval/policy/validate', body);

    await approvalApi.workspaceMembers();
    expect(apiClient.get).toHaveBeenCalledWith('/api/workspaces/current/members');
  });
});
