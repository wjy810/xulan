import { http } from '@/api/client';
import type { IdResult, PageQuery, PageResponse } from '@/types/api';

export type RecallType = 'WRONG_TARGET' | 'BAD_FILE' | 'RETIRE';

export interface RecallSummary {
  id: number;
  type: RecallType;
  assetId: number;
  assetTitle: string;
  actor: string;
  reason: string;
  executedAt: string;
  count: number;
  downloaded: number;
  noticeFailed: number;
  openIssues: number;
  scoped: boolean;
}

export interface RecallLineIssue {
  id: number;
  version: number;
  type: string;
  status: string;
  resolution: string | null;
  canResolve: boolean;
}

export interface RecallLine {
  id: number;
  batchId: number;
  batchCode: string;
  employeeNo: string;
  name: string;
  device: string;
  revisionNo: number;
  language: string;
  fileName: string | null;
  access: string;
  notice: string;
  downloaded: boolean;
  signedAt: string | null;
  responsible: string;
  canRetry: boolean;
  canViewBatch: boolean;
  issues: RecallLineIssue[];
}

export interface RecallDetail extends RecallSummary {
  lines: PageResponse<RecallLine>;
}

export type ExpiringStatus = 'UPCOMING' | 'EXPIRED';

export interface ExpiringItem {
  id: number;
  batchCode: string;
  batchId: number;
  assetId: number;
  assetTitle: string;
  revisionNo: number;
  revisionId: number;
  device: string;
  language: string;
  endsAt: string;
  revisionEndsAt: string | null;
  people: number;
  unsigned: number;
  successorNo: number | null;
  canManage: boolean;
  canViewAsset: boolean;
  canViewBatch: boolean;
}

export function fetchRecalls(
  query?: PageQuery & { batchId?: number | string },
  signal?: AbortSignal,
): Promise<PageResponse<RecallSummary>> {
  return http.get<PageResponse<RecallSummary>>('/api/recalls', {
    query: {
      q: query?.q,
      batchId: query?.batchId,
      page: query?.page ?? 1,
      size: query?.size ?? 20,
    },
    signal,
  });
}

export function fetchRecallDetail(
  id: number,
  query?: { page?: number; size?: number },
  signal?: AbortSignal,
): Promise<RecallDetail> {
  return http.get<RecallDetail>(`/api/recalls/${id}`, {
    query: {
      page: query?.page ?? 1,
      size: query?.size ?? 20,
    },
    signal,
  });
}

export function retryRecallLineNotice(recallId: number, deliveryId: number): Promise<IdResult> {
  return http.post<IdResult>(`/api/recalls/${recallId}/lines/${deliveryId}/retry`, {});
}

export function fetchExpiring(
  query?: PageQuery & { status?: ExpiringStatus; days?: number },
  signal?: AbortSignal,
): Promise<PageResponse<ExpiringItem>> {
  return http.get<PageResponse<ExpiringItem>>('/api/expiring', {
    query: {
      q: query?.q,
      status: query?.status ?? 'UPCOMING',
      days: query?.status === 'EXPIRED' ? undefined : (query?.days ?? 30),
      page: query?.page ?? 1,
      size: query?.size ?? 20,
    },
    signal,
  });
}
