import { buildUrl, http } from '@/api/client';
import type { IdResult, PageQuery, PageResponse } from '@/types/api';
import type {
  BatchDetail,
  BatchException,
  BatchFilterOptions,
  BatchItem,
  BatchMetric,
  BatchReceipt,
  BatchRules,
  ChangeItem,
  InboxGap,
  InboxItem,
  IssueHandling,
  IssueItem,
  NoticeStatus,
  PolicyAudience,
  PolicyItem,
  PreviewJob,
  RecallPreviewResult,
} from '@/types/domain';

export interface BatchDetailQuery {
  departmentId?: number | string;
  regionId?: number;
  jobId?: number;
  deviceId?: number | string;
  language?: string;
  receipt?: BatchReceipt | 'UNSIGNED' | 'OVERDUE' | 'LATE';
  notice?: NoticeStatus | 'READ' | 'UNREAD';
  exception?: BatchException | 'ANY' | 'NONE';
  unit?: 'obligations' | 'people';
  deliveredFrom?: string;
  deliveredTo?: string;
}

export interface InboxPageResponse extends PageResponse<InboxItem> {
  gaps?: InboxGap[];
}

export interface PolicySavePayload {
  audience: PolicyAudience;
  draft: boolean;
  rowVersion?: number;
  name: string;
  required: boolean;
  allowDownload: boolean;
  partial: boolean;
  hours: number;
  departmentId: number | null;
  jobId: number | null;
  description: string | null;
}

export function fetchPolicies(signal?: AbortSignal): Promise<PolicyItem[]> {
  return http.get<PolicyItem[]>('/api/policies', { signal });
}

export function savePolicy(payload: PolicySavePayload, id?: number): Promise<IdResult> {
  return http.post<IdResult>(id ? `/api/policies/${id}` : '/api/policies', payload);
}

export function validatePolicy(payload: PolicySavePayload, id?: number) {
  return http.post<{ valid: boolean; version: number }>(
    id ? `/api/policies/${id}/validate` : '/api/policies/validate',
    payload,
  );
}

interface PolicyLink {
  id: number;
  code: string;
  title: string;
  status: string;
  startsAt: string | null;
}

export interface PolicyUsage {
  items: PolicyLink[];
  pending: PolicyLink[];
  total: number;
  impactHash: string;
}

export function fetchPolicyUsage(id: number, signal?: AbortSignal): Promise<PolicyUsage> {
  return http.get<PolicyUsage>(`/api/policies/${id}/usage`, { signal });
}

export function disablePolicy(id: number, reason: string, impactHash: string): Promise<IdResult> {
  return http.post<IdResult>(`/api/policies/${id}/disable`, { reason, impactHash });
}

export function fetchBatches(
  query?: PageQuery & { status?: string },
  signal?: AbortSignal,
): Promise<PageResponse<BatchItem>> {
  return http.get<PageResponse<BatchItem>>('/api/batches', {
    query: {
      q: query?.q,
      page: query?.page ?? 1,
      size: query?.size ?? 20,
      status: query?.status,
    },
    signal,
  });
}

export function saveBatch(payload: BatchRules, id?: number): Promise<IdResult> {
  const path = id ? `/api/batches/${id}` : '/api/batches';
  return http.post<IdResult>(path, {
    title: payload.title,
    policyId: payload.policyId,
    revisionId: payload.revisionId,
    deviceIds: payload.deviceIds,
    departmentIds: payload.departmentIds,
    includeChildren: payload.includeChildren,
    memberIds: payload.memberIds,
    excludeIds: payload.excludeIds,
    jobIds: payload.jobIds,
    regionIds: payload.regionIds,
    required: payload.required,
    allowDownload: payload.allowDownload,
    partial: payload.partial,
    hours: payload.hours,
    startsAt: payload.startsAt ?? null,
    endsAt: payload.endsAt ?? null,
    responsibleId: payload.responsibleId,
    version: payload.version ?? null,
    relatedId: payload.relatedId ?? null,
    repeat: Boolean(payload.repeat),
    repeatReason: payload.repeat ? (payload.repeatReason ?? null) : null,
  });
}

export function previewBatch(id: number, version: number): Promise<IdResult & { jobId: number }> {
  return http.post<IdResult & { jobId: number }>(`/api/batches/${id}/preview`, {
    background: true,
    version,
  });
}

export function fetchPreviewJob(
  id: number,
  jobId: number,
  signal: AbortSignal,
): Promise<PreviewJob> {
  return http.get<PreviewJob>(`/api/batches/${id}/preview-jobs/${jobId}`, { signal });
}

interface BatchProgress {
  id: number;
  status: BatchItem['status'];
  token: string;
}

export function fetchBatchProgress(id: number, signal: AbortSignal): Promise<BatchProgress> {
  return http.get<BatchProgress>(`/api/batches/${id}/progress`, { signal });
}

export function fetchBatchDetail(
  id: number,
  queryOrSignal?: BatchDetailQuery | AbortSignal,
  maybeSignal?: AbortSignal,
): Promise<BatchDetail> {
  const isSignal = queryOrSignal instanceof AbortSignal;
  const query = isSignal ? undefined : queryOrSignal;
  const signal = isSignal ? queryOrSignal : maybeSignal;
  return http.get<BatchDetail>(`/api/batches/${id}`, {
    query: query ? { ...query } : undefined,
    signal,
  });
}

export function submitBatch(
  id: number,
  payload: {
    previewId: string | number;
    reviewerId: number;
    confirmGaps: boolean;
    note?: string;
  },
): Promise<IdResult> {
  return http.post<IdResult>(`/api/batches/${id}/submit`, payload);
}

export function remindBatchRows(
  id: number,
  rowIds: number[],
): Promise<{ id: number; count: number; skipped: number }> {
  return http.post<{ id: number; count: number; skipped: number }>(`/api/batches/${id}/remind`, {
    rowIds,
  });
}

export function retryBatchRows(
  id: number,
  payload: { rowIds: number[]; type: 'NOTICE' | 'DELIVERY' },
): Promise<IdResult & { count: number; skipped: number }> {
  return http.post<IdResult & { count: number; skipped: number }>(
    `/api/batches/${id}/retry`,
    payload,
  );
}

export function supplementBatchRows(
  id: number,
  payload: { rowIds: number[]; reviewerId: number; note?: string },
): Promise<IdResult> {
  return http.post<IdResult>(`/api/batches/${id}/supplement`, payload);
}

export function previewBatchRecall(
  id: number,
  payload: { rowIds: number[]; type: 'WRONG_TARGET' | 'BAD_FILE' },
): Promise<RecallPreviewResult> {
  return http.post<RecallPreviewResult>(`/api/batches/${id}/recall-preview`, payload);
}

export function executeBatchRecall(
  id: number,
  payload: {
    rowIds: number[];
    type: 'WRONG_TARGET' | 'BAD_FILE';
    reason: string;
    previewId: string | number;
  },
): Promise<IdResult> {
  return http.post<IdResult>(`/api/batches/${id}/recall`, payload);
}

export function discardBatch(id: number, version: number, reason: string): Promise<IdResult> {
  return http.post<IdResult>(`/api/batches/${id}/discard`, { version, reason });
}

export function stopBatch(id: number, reason: string): Promise<IdResult> {
  return http.post<IdResult>(`/api/batches/${id}/stop`, { reason });
}

export function closeBatch(
  id: number,
  payload: { reason?: string; exception: boolean },
): Promise<IdResult> {
  return http.post<IdResult>(`/api/batches/${id}/close`, payload);
}

export interface ExportSelection {
  previewId: string | number;
  filters: BatchDetailQuery;
  metric?: BatchMetric | '';
  keyword?: string;
}
export function getBatchExportUrl(id: number, query?: BatchDetailQuery): string {
  return buildUrl(`/api/batches/${id}/export`, { ...query });
}
export interface ExportTicket {
  id: number;
  createdAt: string;
  expiresAt: string;
}
export interface ExportDetails extends ExportTicket {
  filterOptions?: BatchFilterOptions;
  code: string;
  batchId: number;
  rowCount: number;
  people: number;
  selection: ExportSelection;
  scope: string;
  fields: string[];
}
export function prepareBatchExport(id: number, selection: ExportSelection, signal: AbortSignal) {
  return http.post<IdResult>(`/api/batches/${id}/exports`, selection, { signal });
}
export function recentBatchExports(id: number, signal: AbortSignal) {
  return http.get<ExportTicket[]>(`/api/batches/${id}/exports`, { signal });
}
export function describeBatchExport(id: number, signal: AbortSignal) {
  return http.get<ExportDetails>(`/api/exports/${id}`, { signal });
}

export function fetchIssues(
  query?: PageQuery & {
    status?: string;
    type?: string;
    regionId?: number;
    issueId?: number;
    assigneeId?: number;
    overdue?: boolean;
  },
  signal?: AbortSignal,
): Promise<PageResponse<IssueItem>> {
  return http.get<PageResponse<IssueItem>>('/api/issues', {
    query: {
      ...query,
      page: query?.page ?? 1,
      size: query?.size ?? 20,
    },
    signal,
  });
}

export function fetchIssueHandling(id: number, signal: AbortSignal) {
  return http.get<IssueHandling>(`/api/issues/${id}/handling`, { signal });
}
export type IssueCommand = { version: number; reason: string } & (
  | { action: 'accept'; dueAt: string }
  | { action: 'transfer'; dueAt: string; assigneeId: number }
  | { action: 'resolve' | 'close' }
);
export function processIssue(id: number, command: IssueCommand) {
  const { action, ...body } = command;
  return http.post<Pick<IssueItem, 'id' | 'version' | 'status'>>(
    `/api/issues/${id}/${action}`,
    body,
  );
}
export function resolveIssue(id: number, version: number, reason: string) {
  return processIssue(id, { action: 'resolve', version, reason });
}

export function fetchChanges(
  query?: PageQuery & { departmentId?: number | string; status?: string },
  signal?: AbortSignal,
): Promise<PageResponse<ChangeItem>> {
  return http.get<PageResponse<ChangeItem>>('/api/changes', {
    query: {
      q: query?.q,
      departmentId: query?.departmentId,
      status: query?.status,
      page: query?.page ?? 1,
      size: query?.size ?? 20,
    },
    signal,
  });
}

export function resolveChange(id: number, reason: string): Promise<IdResult> {
  return http.post<IdResult>(`/api/changes/${id}/resolve`, { reason });
}

export function fetchInbox(
  query?: PageQuery & {
    tab?: 'all' | 'pending' | 'signed' | 'expired' | 'active';
    deviceId?: number | string;
    language?: string;
  },
  signal?: AbortSignal,
): Promise<InboxPageResponse> {
  return http.get<InboxPageResponse>('/api/inbox', {
    query: {
      q: query?.q,
      page: query?.page ?? 1,
      size: query?.size ?? 20,
      tab: query?.tab ?? 'all',
      deviceId: query?.deviceId,
      language: query?.language,
    },
    signal,
  });
}

export function fetchInboxDetail(id: number, signal?: AbortSignal): Promise<InboxItem> {
  return http.get<InboxItem>(`/api/inbox/${id}`, { signal });
}

export function getInboxContentUrl(id: number, download = false): string {
  return buildUrl(`/api/inbox/${id}/content`, {
    download: download ? 'true' : undefined,
  });
}

export function markInboxOpened(id: number): Promise<IdResult & { scope?: string }> {
  return http.post<IdResult>(`/api/inbox/${id}/open`, {});
}

export function signInboxItem(id: number, scope?: string): Promise<IdResult> {
  return http.post<IdResult>(`/api/inbox/${id}/sign`, { scope });
}

export function reportInboxIssue(
  id: number,
  payload: {
    type: 'DEVICE' | 'LANGUAGE' | 'ERROR' | 'UNREADABLE' | 'OTHER';
    detail: string;
  },
): Promise<IdResult> {
  return http.post<IdResult>(`/api/inbox/${id}/issue`, payload);
}
