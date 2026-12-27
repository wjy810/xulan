import { buildUrl, http } from '@/api/client';
import type { IdResult, PageQuery, PageResponse } from '@/types/api';
import type {
  ApprovalItem,
  Assignee,
  AssetDetail,
  AssetItem,
  AssetLevel,
  AssetType,
  CommentItem,
  FileRef,
  FolderItem,
  RecallPreviewResult,
  RevisionItem,
  StorageSummary,
  TranslationItem,
} from '@/types/domain';

/** 就近补充的资产治理与批注协作扩展类型（不改公共 domain.ts） */
export interface ActiveDeviceRef {
  id: number;
  name: string;
}

export interface ExtendedRevisionItem extends RevisionItem {
  disabled?: boolean;
  canReview?: boolean;
  activeDevices?: ActiveDeviceRef[];
  retiredDevices?: ActiveDeviceRef[];
}

export interface ExtendedCommentItem extends CommentItem {
  parentId?: number | null;
  authorId?: number;
  resolvedAt?: string | null;
  resolvedBy?: string | null;
}

export interface ExtendedAssetDetail extends Omit<AssetDetail, 'revisions' | 'comments'> {
  assignees?: Record<'review' | 'author' | 'translate' | 'proofread', Assignee[]>;
  revisions: ExtendedRevisionItem[];
  comments: ExtendedCommentItem[];
}

export interface RetirePreviewResult {
  id: number;
  devices: string[];
  remaining: string[];
  active: number;
  unsigned: number;
  held: number;
  downloaded: number;
}

export function uploadFile(
  file: File,
  requestId?: string,
  signal?: AbortSignal,
  onUploadProgress?: (percent: number) => void,
): Promise<FileRef> {
  const form = new FormData();
  form.append('file', file);
  return http.post<FileRef>('/api/files', form, { requestId, signal, onUploadProgress });
}

export type UploadStatus = 'READY' | 'PROCESSING' | 'FAILED' | 'CANCELLED' | 'BOUND';
export interface UploadTask {
  id: number;
  name: string;
  status: UploadStatus;
  size: number | null;
  mime: string | null;
  sha256: string | null;
  previewable: boolean | null;
  createdAt: string;
  updatedAt: string;
  failureHint: string | null;
}

export function fetchFileTasks(
  query: PageQuery & { status: UploadStatus | 'ALL' },
  signal?: AbortSignal,
) {
  return http.get<PageResponse<UploadTask>>('/api/files', {
    query: { status: query.status, q: query.q, page: query.page ?? 1, size: query.size ?? 20 },
    signal,
  });
}

export function fetchReadyFiles(
  query: PageQuery & { reading: boolean },
  signal?: AbortSignal,
): Promise<PageResponse<FileRef>> {
  return http.get<PageResponse<FileRef>>('/api/files', {
    query: {
      status: 'READY',
      reading: query.reading ? 'true' : undefined,
      q: query.q,
      page: query.page ?? 1,
      size: query.size ?? 20,
    },
    signal,
  });
}

export function discardFile(id: number): Promise<IdResult> {
  return http.post<IdResult>(`/api/files/${id}/discard`, {});
}

export function fetchStorageSummary(signal?: AbortSignal): Promise<StorageSummary> {
  return http.get<StorageSummary>('/api/storage', { signal });
}

export function getFileContentUrl(
  fileId: number,
  params?: {
    revisionId?: number;
    purpose?: 'READ' | 'SOURCE' | 'TRANSLATION' | 'ATTACHMENT';
    download?: boolean;
  },
): string {
  return buildUrl(`/api/files/${fileId}/content`, {
    revisionId: params?.revisionId,
    purpose: params?.purpose,
    download: params?.download ? 'true' : undefined,
  });
}

export interface AssetListQuery extends PageQuery {
  type?: string;
  deviceId?: number | string;
  categoryId?: number | string;
  status?: string;
  tag?: string;
  ownerId?: number | string;
  departmentId?: number | string;
  revisionStatus?: string;
  updatedFrom?: string | null;
  updatedTo?: string | null;
  thumbnails?: boolean;
  language?: string;
  mine?: boolean;
  folderId?: number | string;
}

export function fetchAssets(
  query?: AssetListQuery,
  signal?: AbortSignal,
): Promise<PageResponse<AssetItem>> {
  return http.get<PageResponse<AssetItem>>('/api/assets', {
    query: {
      q: query?.q,
      page: query?.page ?? 1,
      size: query?.size ?? 20,
      type: query?.type,
      deviceId: query?.deviceId,
      categoryId: query?.categoryId,
      status: query?.status,
      tag: query?.tag,
      ownerId: query?.ownerId,
      departmentId: query?.departmentId,
      revisionStatus: query?.revisionStatus,
      updatedFrom: query?.updatedFrom,
      updatedTo: query?.updatedTo,
      thumbnails: query?.thumbnails ? 'true' : undefined,
      language: query?.language,
      mine: query?.mine ? 'true' : undefined,
      folderId: query?.folderId,
    },
    signal,
  });
}

export interface CatalogCommand {
  items: { id: number; version: number }[];
  categoryId: number | null;
  addTags: string[];
  mergeTags: string[];
  mergeInto: string;
}

export interface CatalogResult {
  changed: number;
  skipped: number;
  items: {
    id: number;
    code?: string;
    title?: string;
    result: 'UPDATE' | 'SAME' | 'SKIP';
    message: string;
    oldCategoryId?: number | null;
    categoryId?: number | null;
    oldTags?: string[];
    tags?: string[];
  }[];
}

export function previewCatalog(command: CatalogCommand, signal?: AbortSignal) {
  return http.post<CatalogResult>('/api/assets/organize-preview', command, { signal });
}

export function applyCatalog(command: CatalogCommand) {
  return http.post<CatalogResult>('/api/assets/organize', command);
}

export function fetchFolders(signal?: AbortSignal): Promise<FolderItem[]> {
  return http.get<FolderItem[]>('/api/folders', { signal });
}

export function saveFolder(
  payload: { name: string; parentId: number },
  id?: number,
): Promise<IdResult> {
  const path = id ? `/api/folders/${id}` : '/api/folders';
  return http.post<IdResult>(path, payload);
}

export function updateFolderItem(
  folderId: number,
  payload: { assetId: number; remove: boolean },
): Promise<IdResult> {
  return http.post<IdResult>(`/api/folders/${folderId}/items`, payload);
}

export function deleteFolder(folderId: number): Promise<IdResult> {
  return http.post<IdResult>(`/api/folders/${folderId}/delete`, {});
}

export function fetchAssetDetail(id: number, signal?: AbortSignal): Promise<ExtendedAssetDetail> {
  return http.get<ExtendedAssetDetail>(`/api/assets/${id}`, { signal });
}

export interface SaveAssetPayload {
  impactHash?: string;
  reason?: string;
  title: string;
  code?: string;
  type: AssetType;
  categoryId?: number | null;
  departmentId?: number | null;
  level: AssetLevel;
  tags: string[];
  summary?: string | null;
  version?: number;
}

export interface AssetWorkload {
  drafts: number;
  pendingApprovals: number;
  openTranslations: number;
  openBatches: number;
  openIssues: number;
  activeShares: number;
  activeDeliveries: number;
  activeScopes: { deviceId: number; device: string; number: number; revisionId: number }[];
  canArchive: boolean;
  blockers: string[];
}

export interface AssetImpact extends AssetWorkload {
  fromDepartment: { id: number; name: string };
  toDepartment: { id: number; name: string };
  fromLevel: AssetLevel;
  toLevel: AssetLevel;
  impactHash: string;
  revokedShares: { memberId?: number; name: string; canDownload?: boolean; canEdit?: boolean }[];
  reassignApprovals: { id: number; type: string }[];
  reassignTranslations: { id: number; language: string }[];
}

export function fetchAssetWorkload(id: number): Promise<AssetWorkload> {
  return http.get<AssetWorkload>(`/api/assets/${id}/workload`);
}

export function previewAssetImpact(id: number, payload: SaveAssetPayload): Promise<AssetImpact> {
  return http.post<AssetImpact>(`/api/assets/${id}/impact`, payload);
}

export function saveAsset(payload: SaveAssetPayload, id?: number): Promise<IdResult> {
  const path = id ? `/api/assets/${id}` : '/api/assets';
  return http.post<IdResult>(path, payload);
}

export function transferAsset(
  id: number,
  payload: { ownerId: number; reason: string },
): Promise<IdResult> {
  return http.post<IdResult>(`/api/assets/${id}/transfer`, payload);
}

export function archiveAsset(id: number, reason: string): Promise<IdResult> {
  return http.post<IdResult>(`/api/assets/${id}/archive`, { reason });
}

export function restoreAsset(id: number, reason: string): Promise<IdResult> {
  return http.post<IdResult>(`/api/assets/${id}/restore`, { reason });
}

export interface SaveRevisionPayload {
  language: string;
  deviceIds: number[];
  general: boolean;
  changeNote: string;
  parentId?: number | null;
  startsAt?: string | null;
  endsAt?: string | null;
  sourceId?: number | null;
  readingId?: number | null;
  attachmentIds?: number[];
  version?: number;
}

export function createRevision(assetId: number, payload: SaveRevisionPayload): Promise<IdResult> {
  return http.post<IdResult>(`/api/assets/${assetId}/revisions`, payload);
}

export function updateRevision(
  revisionId: number,
  payload: SaveRevisionPayload,
): Promise<IdResult> {
  return http.post<IdResult>(`/api/revisions/${revisionId}`, payload);
}

export function freezeRevision(revisionId: number, version: number): Promise<IdResult> {
  return http.post<IdResult>(`/api/revisions/${revisionId}/freeze`, { version });
}

export function submitRevisionForReview(
  revisionId: number,
  payload: { reviewerId: number; note?: string },
): Promise<IdResult> {
  return http.post<IdResult>(`/api/revisions/${revisionId}/submit`, payload);
}

export function addAssetComment(
  assetId: number,
  payload: {
    revisionId: number;
    body: string;
    required: boolean;
    location?: string;
    parentId?: number | null;
  },
): Promise<IdResult> {
  return http.post<IdResult>(`/api/assets/${assetId}/comments`, {
    revisionId: payload.revisionId,
    body: payload.body,
    required: payload.required,
    location: payload.location ?? null,
    parentId: payload.parentId ?? null,
  });
}

export function resolveComment(commentId: number, resolved: boolean): Promise<IdResult> {
  return http.post<IdResult>(`/api/comments/${commentId}/resolve`, { resolved });
}

export function previewDisableAssetFile(
  assetId: number,
  fileId: number,
  payload: { revisionId: number; language: string },
): Promise<RecallPreviewResult> {
  return http.post<RecallPreviewResult>(`/api/assets/${assetId}/files/${fileId}/disable-preview`, {
    revisionId: payload.revisionId,
    language: payload.language,
  });
}

export function disableAssetFile(
  assetId: number,
  fileId: number,
  payload: { revisionId: number; language: string; previewId: number | string; reason: string },
): Promise<IdResult> {
  return http.post<IdResult>(`/api/assets/${assetId}/files/${fileId}/disable`, {
    revisionId: payload.revisionId,
    language: payload.language,
    previewId: payload.previewId,
    reason: payload.reason,
  });
}

export function previewRetireRevision(
  revisionId: number,
  payload: { deviceIds: number[] },
): Promise<RetirePreviewResult> {
  return http.post<RetirePreviewResult>(`/api/revisions/${revisionId}/retire-preview`, {
    deviceIds: payload.deviceIds,
  });
}

export function retireRevision(
  revisionId: number,
  payload: { deviceIds: number[]; previewId: number; reason: string },
): Promise<IdResult> {
  return http.post<IdResult>(`/api/revisions/${revisionId}/retire`, {
    deviceIds: payload.deviceIds,
    previewId: payload.previewId,
    reason: payload.reason,
  });
}

export function addAssetShare(
  assetId: number,
  payload: {
    memberId: number;
    comment: boolean;
    edit: boolean;
    download: boolean;
    expiresAt?: string | null;
  },
): Promise<IdResult> {
  return http.post<IdResult>(`/api/assets/${assetId}/shares`, payload);
}

export function revokeAssetShare(shareId: number, reason: string): Promise<IdResult> {
  return http.post<IdResult>(`/api/shares/${shareId}/revoke`, { reason });
}

export interface TranslationListQuery extends PageQuery {
  status?: string;
  id?: number | string;
}

export function fetchTranslations(
  query?: TranslationListQuery,
  signal?: AbortSignal,
): Promise<PageResponse<TranslationItem>> {
  return http.get<PageResponse<TranslationItem>>('/api/translations', {
    query: {
      q: query?.q,
      status: query?.status,
      id: query?.id,
      page: query?.page ?? 1,
      size: query?.size ?? 20,
    },
    signal,
  });
}

export function createTranslationTask(
  revisionId: number,
  payload: {
    language: string;
    translatorId: number;
    proofreaderId: number;
    referenceTaskId?: number;
    referenceNumber?: number;
    dueAt?: string | null;
    note?: string;
  },
): Promise<IdResult & { existing: boolean }> {
  return http.post<IdResult & { existing: boolean }>(
    `/api/revisions/${revisionId}/translations`,
    payload,
  );
}

export function reassignTranslation(
  id: number,
  payload: {
    version: number;
    translatorId: number;
    proofreaderId: number;
    dueAt: string;
    reason: string;
  },
): Promise<IdResult> {
  return http.post<IdResult>(`/api/translations/${id}/reassign`, payload);
}

export function saveTranslationDraft(
  translationId: number,
  payload: { fileId: number; version: number; note?: string },
): Promise<IdResult> {
  return http.post<IdResult>(`/api/translations/${translationId}/draft`, {
    fileId: payload.fileId,
    version: payload.version,
    note: payload.note ?? null,
  });
}

export function submitTranslation(
  translationId: number,
  payload: { fileId: number; version: number; note?: string },
): Promise<IdResult> {
  return http.post<IdResult>(`/api/translations/${translationId}/submit`, {
    fileId: payload.fileId,
    version: payload.version,
    note: payload.note ?? null,
  });
}

export function fetchApprovals(
  query?: PageQuery & { tab?: 'pending' | 'mine' | 'done' | 'reassign' },
  signal?: AbortSignal,
): Promise<PageResponse<ApprovalItem>> {
  return http.get<PageResponse<ApprovalItem>>('/api/approvals', {
    query: {
      q: query?.q,
      page: query?.page ?? 1,
      size: query?.size ?? 20,
      tab: query?.tab ?? 'pending',
    },
    signal,
  });
}

export function fetchApprovalDetail(id: number, signal?: AbortSignal): Promise<ApprovalItem> {
  return http.get<ApprovalItem>(`/api/approvals/${id}`, { signal });
}

export interface ApprovalDecisionResult {
  id: number;
  status: string;
  targetId?: number;
}

export function decideApproval(
  id: number,
  payload: {
    action: 'APPROVE' | 'RETURN' | 'CANCEL' | 'REASSIGN';
    previousReviewerId?: number;
    reason?: string;
    reviewerId?: number;
    confirmGaps?: boolean;
  },
): Promise<ApprovalDecisionResult> {
  return http.post<ApprovalDecisionResult>(`/api/approvals/${id}/decision`, {
    action: payload.action,
    previousReviewerId: payload.previousReviewerId,
    reason: payload.reason ?? null,
    reviewerId: payload.reviewerId ?? null,
    confirmGaps: Boolean(payload.confirmGaps),
  });
}
