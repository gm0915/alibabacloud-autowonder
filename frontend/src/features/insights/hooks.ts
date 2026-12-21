import { useQuery, useMutation, useQueryClient } from '@tanstack/react-query';
import { getInsightMetrics, getInsightAudit, getInsightWorkers, getHumanAgentParticipation, getHumanAgentSlowTail, forceRefreshParticipation, getInsightsWorkHours } from './api';
import { updateSettings } from '@/features/settings/api';
import type { TimeRange } from './types';

export function useInsightMetrics(workerId: number | undefined, timeRange: TimeRange, enabled = true) {
  return useQuery({
    enabled,
    queryKey: ['insight-metrics', workerId, timeRange],
    queryFn: () => getInsightMetrics({ workerId, timeRange }),
    staleTime: 5 * 60 * 1000,
  });
}

export function useInsightAudit(
  page: number,
  pageSize: number,
  riskLevel: string,
  workerId: number | undefined,
  workerName: string,
  timeRange: TimeRange,
  enabled = true,
) {
  return useQuery({
    enabled,
    queryKey: ['insight-audit', page, pageSize, riskLevel, workerId, workerName, timeRange],
    queryFn: () => getInsightAudit({ page, pageSize, riskLevel: riskLevel || undefined, workerId, workerName, timeRange }),
    staleTime: 60 * 1000,
  });
}

export function useInsightWorkers(enabled = true) {
  return useQuery({
    enabled,
    queryKey: ['insight-workers'],
    queryFn: getInsightWorkers,
    staleTime: 10 * 60 * 1000,
  });
}

export function useHumanAgentParticipation(startDate: string, endDate: string, workType = 'ALL') {
  return useQuery({
    queryKey: ['human-agent-participation', startDate, endDate, workType],
    queryFn: () => getHumanAgentParticipation({ startDate, endDate, workType }),
    staleTime: 10 * 60 * 1000,
  });
}

export function useHumanAgentSlowTail(startDate: string, endDate: string, workType = 'ALL') {
  return useQuery({
    queryKey: ['human-agent-slow-tail', startDate, endDate, workType],
    queryFn: () => getHumanAgentSlowTail({ startDate, endDate, workType }),
    staleTime: 10 * 60 * 1000,
  });
}

export function useInsightsWorkHours() {
  return useQuery({
    queryKey: ['insights', 'work-hours'],
    queryFn: getInsightsWorkHours,
    staleTime: 5 * 60 * 1000,
  });
}

export function useUpdateWorkHours() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (values: { workStart: string; workEnd: string; timezone?: string }) => {
      const items = [
        { key: 'work_start', valueJson: values.workStart, secret: false },
        { key: 'work_end', valueJson: values.workEnd, secret: false },
      ];
      if (values.timezone) {
        items.push({ key: 'work_timezone', valueJson: values.timezone, secret: false });
      }
      return updateSettings('INSIGHTS_WORK_HOURS', items);
    },
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: ['insights', 'work-hours'] });
      queryClient.invalidateQueries({ queryKey: ['human-agent-participation'] });
      queryClient.invalidateQueries({ queryKey: ['human-agent-slow-tail'] });
      queryClient.invalidateQueries({ queryKey: ['dashboard-pipeline-health'] });
    },
  });
}

export function useForceRefreshParticipation() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: forceRefreshParticipation,
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: ['human-agent-participation'] });
      queryClient.invalidateQueries({ queryKey: ['human-agent-slow-tail'] });
    },
  });
}
