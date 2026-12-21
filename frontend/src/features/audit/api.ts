import { apiClient } from '@/shared/api/client';

export interface AuditLog {
  id: number;
  module: string;
  action: string;
  riskLevel?: 'high' | 'medium' | 'low' | null;
  actorId: number;
  actorType?: string | null;
  actorName?: string | null;
  targetType: string | null;
  targetId: number | null;
  detail?: string | null;
  detailJson?: string | null;
  gmtCreate: string;
}

export interface AuditLogFilters {
  page?: number;
  size: number;
  cursor?: string;
  module?: string;
  action?: string;
  riskLevel?: string;
  actorId?: number;
  actorType?: string;
  targetType?: string;
  targetId?: number;
  startTime?: string;
  endTime?: string;
  keyword?: string;
}

export interface AuditLogPage {
  rows: AuditLog[];
  hasMore: boolean;
  nextCursor: string | null;
}

export const EMPTY_AUDIT_PAGE: AuditLogPage = { rows: [], hasMore: false, nextCursor: null };

type AuditLogListResponse = AuditLog[] | {
  data?: AuditLog[];
  list?: AuditLog[];
  hasMore?: boolean;
  nextCursor?: string | null;
};

function normalizeRows(value: AuditLogListResponse): AuditLog[] {
  if (Array.isArray(value)) {
    return value;
  }
  if (Array.isArray(value.list)) {
    return value.list;
  }
  if (Array.isArray(value.data)) {
    return value.data;
  }
  return [];
}

function normalizeAuditLogPage(value: AuditLogListResponse): AuditLogPage {
  if (Array.isArray(value)) {
    return { rows: value, hasMore: false, nextCursor: null };
  }
  return {
    rows: normalizeRows(value),
    hasMore: value.hasMore === true,
    nextCursor: typeof value.nextCursor === 'string' ? value.nextCursor : null,
  };
}

export async function listAuditLogs(params: AuditLogFilters): Promise<AuditLogPage> {
  const resp = await apiClient.get<AuditLogListResponse>('/api/audit-logs', { params });
  return normalizeAuditLogPage(resp.data);
}

export async function countAuditLogs(params: Omit<AuditLogFilters, 'page' | 'size' | 'cursor'>): Promise<number> {
  const resp = await apiClient.get<number>('/api/audit-logs/count', { params });
  return resp.data;
}
