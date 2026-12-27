import { http } from '@/api/client';
import type { IdResult, PageQuery, PageResponse } from '@/types/api';
import type {
  AuditEvent,
  GlobalOptions,
  HomeDashboard,
  MessageItem,
  TaskItem,
} from '@/types/domain';

export function fetchHomeDashboard(signal?: AbortSignal): Promise<HomeDashboard> {
  return http.get<HomeDashboard>('/api/home', { signal });
}

export function fetchTasks(
  query: PageQuery,
  signal?: AbortSignal,
): Promise<PageResponse<TaskItem>> {
  return http.get<PageResponse<TaskItem>>('/api/tasks', {
    query: { page: query.page ?? 1, size: query.size ?? 20 },
    signal,
  });
}

export function fetchMessages(
  query?: PageQuery,
  signal?: AbortSignal,
): Promise<PageResponse<MessageItem>> {
  return http.get<PageResponse<MessageItem>>('/api/messages', {
    query: { q: query?.q, page: query?.page ?? 1, size: query?.size ?? 20 },
    signal,
  });
}

export function markMessageRead(id: number): Promise<IdResult> {
  return http.post<IdResult>(`/api/messages/${id}/read`, {});
}

export function fetchGlobalOptions(signal?: AbortSignal): Promise<GlobalOptions> {
  return http.get<GlobalOptions>('/api/options', { signal });
}

export function fetchAuditLogs(
  query?: PageQuery & {
    action?: string;
    objectType?: string;
    from?: string;
    to?: string;
  },
  signal?: AbortSignal,
): Promise<PageResponse<AuditEvent>> {
  return http.get<PageResponse<AuditEvent>>('/api/audit', {
    query: {
      q: query?.q,
      page: query?.page ?? 1,
      size: query?.size ?? 20,
      action: query?.action,
      objectType: query?.objectType,
      from: query?.from,
      to: query?.to,
    },
    signal,
  });
}
