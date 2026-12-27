import { apiClient } from '@/shared/api/client';
import type {
  AutopilotSnapshotVO,
  UpdateAutopilotConfigRequest,
} from './types';

export async function getAutopilotSnapshot(background = false): Promise<AutopilotSnapshotVO> {
  const resp = await apiClient.get<AutopilotSnapshotVO>('/api/autopilot/snapshot', {
    backgroundActivity: background,
  });
  return resp.data;
}

export async function updateAutopilotConfig(
  payload: UpdateAutopilotConfigRequest,
): Promise<AutopilotSnapshotVO> {
  const resp = await apiClient.put<AutopilotSnapshotVO>('/api/autopilot/config', payload);
  return resp.data;
}

export async function applyAutopilotOption(
  workitemId: number,
  payload: {
    decisionId: number;
    revision: number;
    action: string;
    optionIndex?: number | null;
    text?: string | null;
    agentId?: number | null;
  },
): Promise<AutopilotSnapshotVO> {
  const resp = await apiClient.post<AutopilotSnapshotVO>(
    `/api/autopilot/workitems/${workitemId}/apply`,
    payload,
  );
  return resp.data;
}

export async function markAutopilotHumanResolved(
  workitemId: number,
  payload: {
    decisionId: number;
    revision: number;
    optionIndex?: number | null;
  },
): Promise<AutopilotSnapshotVO> {
  const resp = await apiClient.post<AutopilotSnapshotVO>(
    `/api/autopilot/workitems/${workitemId}/human-resolved`,
    payload,
  );
  return resp.data;
}

export async function sendAutopilotCustomInstruct(
  workitemId: number,
  payload: {
    agentId: number;
    text: string;
    decisionId?: number | null;
    revision?: number | null;
    cardKind?: string | null;
    viaCommentOnly?: boolean;
  },
): Promise<AutopilotSnapshotVO> {
  const resp = await apiClient.post<AutopilotSnapshotVO>(
    `/api/autopilot/workitems/${workitemId}/custom-instruct`,
    payload,
  );
  return resp.data;
}

export async function startAutopilotWorkitem(
  workitemId: number,
  payload?: { agentId?: number | null; squadId?: number | null },
): Promise<AutopilotSnapshotVO> {
  const resp = await apiClient.post<AutopilotSnapshotVO>(
    `/api/autopilot/workitems/${workitemId}/start`,
    payload ?? {},
  );
  return resp.data;
}

export async function prepareAutopilotCard(
  workitemId: number,
  refresh = false,
): Promise<AutopilotSnapshotVO> {
  const resp = await apiClient.post<AutopilotSnapshotVO>(
    `/api/autopilot/workitems/${workitemId}/prepare`,
    null,
    { params: { refresh } },
  );
  return resp.data;
}

export async function recheckAutopilotDecisions(limit = 30): Promise<AutopilotSnapshotVO> {
  const resp = await apiClient.post<AutopilotSnapshotVO>(
    '/api/autopilot/recheck-decisions',
    null,
    { params: { limit } },
  );
  return resp.data;
}

export async function setAutopilotMute(
  workitemId: number,
  muted: boolean,
  reason?: string | null,
): Promise<AutopilotSnapshotVO> {
  const resp = await apiClient.put<AutopilotSnapshotVO>(
    `/api/autopilot/workitems/${workitemId}/mute`,
    { muted, reason: reason ?? null },
  );
  return resp.data;
}

export async function resetAutopilotGuard(workitemId: number): Promise<AutopilotSnapshotVO> {
  const resp = await apiClient.post<AutopilotSnapshotVO>(
    `/api/autopilot/workitems/${workitemId}/reset-guard`,
  );
  return resp.data;
}

export async function pinAutopilotWorkitem(
  workitemId: number,
  pinned: boolean,
): Promise<AutopilotSnapshotVO> {
  const resp = await apiClient.post<AutopilotSnapshotVO>(
    `/api/autopilot/workitems/${workitemId}/pin`,
    { pinned },
  );
  return resp.data;
}
