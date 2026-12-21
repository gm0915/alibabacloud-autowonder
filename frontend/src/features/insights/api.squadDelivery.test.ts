import { beforeEach, expect, it, vi } from 'vitest';
import { apiClient } from '@/shared/api/client';
import { getSquadDelivery } from './api';

vi.mock('@/shared/api/client', () => ({ apiClient: { get: vi.fn(), post: vi.fn() } }));

beforeEach(() => {
  vi.mocked(apiClient.get).mockReset();
  vi.mocked(apiClient.get).mockResolvedValue({ data: {} } as never);
});

it('requests squad delivery with the period only and never sends work_type', async () => {
  await getSquadDelivery({ startDate: '2026-09-01', endDate: '2026-09-25' });
  expect(apiClient.get).toHaveBeenLastCalledWith('/api/insights/squad-delivery', {
    params: { start_date: '2026-09-01', end_date: '2026-09-25' },
  });
  const call = vi.mocked(apiClient.get).mock.calls.at(-1)!;
  expect(Object.keys((call[1] as { params: Record<string, string> }).params)).toEqual(['start_date', 'end_date']);
});
