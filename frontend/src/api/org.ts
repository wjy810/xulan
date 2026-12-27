import { http } from '@/api/client';
import type { IdResult, PageQuery, PageResponse } from '@/types/api';
import type {
  DictKind,
  DirectoryEdit,
  DirectoryImpact,
  DirectoryOverview,
  ImportColumns,
  ImportKey,
  ImportPreview,
  MemberImpact,
  MemberItem,
  OptionItem,
  RoleItem,
} from '@/types/domain';

export interface HandoverAssetMeta {
  id: number;
  code: string;
  title: string;
  departmentId: number;
  department: string;
}

export interface MemberListItem extends MemberItem {
  ownedAssets?: number;
}

export interface MemberImpactDetail extends MemberImpact {
  assetList?: HandoverAssetMeta[];
  restrictedAssets?: number;
  approvals: number;
  translations: number;
  batches: number;
}

export interface MemberListQuery extends PageQuery {
  departmentId?: number | string;
  jobId?: number | string;
  deviceId?: number | string;
  regionId?: number | string;
  language?: string;
  status?: string;
  includeChildren?: boolean;
}

export function fetchMembers(
  query?: MemberListQuery,
  signal?: AbortSignal,
): Promise<PageResponse<MemberListItem>> {
  return http.get<PageResponse<MemberListItem>>('/api/members', {
    query: {
      q: query?.q,
      page: query?.page ?? 1,
      size: query?.size ?? 20,
      departmentId: query?.departmentId,
      jobId: query?.jobId,
      deviceId: query?.deviceId,
      regionId: query?.regionId,
      language: query?.language,
      status: query?.status,
      includeChildren: query?.includeChildren ?? true,
    },
    signal,
  });
}

export function fetchMemberDetail(id: number, signal?: AbortSignal): Promise<MemberItem> {
  return http.get<MemberItem>(`/api/members/${id}`, { signal });
}

export interface MemberEvent {
  id: number;
  action: string;
  actor?: string;
  detail?: string;
  reason?: string | null;
  createdAt: string;
}
export interface EvidenceRevision {
  id: number;
  code: string;
  number: number | null;
  status: string;
  language: string;
}
export type EvidenceAction =
  'WORK_READ' | 'COMMENT' | 'EDIT' | 'SOURCE_DOWNLOAD' | 'FORMAL_READ' | 'FORMAL_DOWNLOAD';
export interface AccessEvidence {
  checkedAt: string;
  active: boolean;
  code: string;
  allowed: boolean;
  action: EvidenceAction;
  reason: string;
  owner?: boolean;
  reviewer?: boolean;
  languageTask?: boolean;
  roles: {
    id: number;
    code: string;
    name: string;
    permissions: string[];
    scopeId: number;
    scope: string;
    expiresAt: string | null;
    expired: boolean;
    coversAsset: boolean;
    effective: boolean;
  }[];
  share: {
    status: string;
    canComment: boolean;
    canEdit: boolean;
    canDownload: boolean;
    expiresAt: string | null;
    revokedAt: string | null;
  } | null;
  formal: {
    batchId: number;
    batchCode: string;
    device: string;
    language: string;
    access: string;
    endsAt: string | null;
    allowDownload: boolean;
    canVisit: boolean;
  }[];
}

export function fetchMemberHistory(id: number, page: number, size: number, signal?: AbortSignal) {
  return http.get<PageResponse<MemberEvent>>(`/api/members/${id}/history`, {
    query: { page, size },
    signal,
  });
}
export function fetchEvidenceRevisions(
  id: number,
  q: string,
  page: number,
  size: number,
  signal?: AbortSignal,
) {
  return http.get<PageResponse<EvidenceRevision>>(`/api/members/${id}/access/revisions`, {
    query: { q, page, size },
    signal,
  });
}
export function fetchAccessEvidence(
  id: number,
  revisionId: number,
  action: EvidenceAction,
  signal?: AbortSignal,
) {
  return http.get<AccessEvidence>(`/api/members/${id}/access`, {
    query: { revisionId, action },
    signal,
  });
}

export interface SaveMemberPayload {
  employeeNo: string;
  name: string;
  departmentId: number;
  jobId: number;
  regionId?: number | null;
  managerId?: number | null;
  language?: string | null;
  deviceIds: number[];
  version?: number;
  impactHash?: string;
  reason?: string;
}

export interface MemberChange {
  changes: string[];
  roles: string[];
  shares: number;
  approvals: number;
  grants: number;
  revoked: number;
  unsigned: number;
  pendingChanges: number;
  reasons: Record<string, number>;
  transfer: boolean;
  impactHash: string;
}
export function previewMemberChange(id: number, payload: SaveMemberPayload) {
  return http.post<MemberChange>(`/api/members/${id}/impact`, payload);
}

export function saveMember(
  payload: SaveMemberPayload,
  id?: number,
  requestId?: string,
): Promise<IdResult> {
  const path = id ? `/api/members/${id}` : '/api/members';
  return http.post<IdResult>(path, payload, { requestId });
}

export function updateMemberStatus(
  id: number,
  payload: {
    action: 'DISABLE' | 'ENABLE' | 'LEAVE' | 'REISSUE';
    reason: string;
    successorId?: number | null;
  },
): Promise<IdResult> {
  return http.post<IdResult>(`/api/members/${id}/status`, {
    action: payload.action,
    reason: payload.reason,
    successorId: payload.successorId ?? null,
  });
}

export function handoverMemberAssets(
  id: number,
  payload: {
    successorId: number;
    reason: string;
  },
): Promise<IdResult & { count?: number; successorId?: number }> {
  return http.post<IdResult & { count?: number; successorId?: number }>(
    `/api/members/${id}/handover`,
    {
      successorId: payload.successorId,
      reason: payload.reason,
    },
  );
}

export interface RoleGrant {
  code: string;
  scopeId: number;
  expiresAt: string | null;
}
export interface RoleAssignments {
  grants: RoleGrant[];
  baseline: string;
}
export interface RoleImpact {
  impactHash: string;
  duplicates: number;
  addedMembers: number;
  removedMembers: number;
  added: RoleGrant[];
  removed: RoleGrant[];
  departments: { id: number; name: string; people: number; added: string[]; removed: string[] }[];
}
export function fetchMemberRoles(id: number, signal?: AbortSignal) {
  return http.get<RoleAssignments>(`/api/members/${id}/roles`, { signal });
}
export function previewMemberRoles(id: number, payload: RoleAssignments) {
  return http.post<RoleImpact>(`/api/members/${id}/roles/preview`, payload);
}
export function updateMemberRoles(
  id: number,
  payload: RoleAssignments & { impactHash: string; reason: string },
) {
  return http.post<IdResult>(`/api/members/${id}/roles`, payload);
}

export function fetchMemberImpact(id: number, signal?: AbortSignal): Promise<MemberImpactDetail> {
  return http.get<MemberImpactDetail>(`/api/members/${id}/impact`, { signal });
}

export function inspectMemberColumns(file: File, signal: AbortSignal): Promise<ImportColumns> {
  const form = new FormData();
  form.append('file', file);
  return http.post<ImportColumns>('/api/imports/columns', form, { signal });
}
export function previewMembersImport(
  file: File,
  mode: 'CREATE' | 'UPDATE',
  columns: ImportColumns,
  updateFields: ImportKey[],
  signal: AbortSignal,
): Promise<ImportPreview> {
  const form = new FormData();
  form.append('file', file);
  form.append('mode', mode);
  form.append('sourceHash', columns.sourceHash);
  form.append('mapping', JSON.stringify(columns.mapping));
  if (mode === 'UPDATE') form.append('updateFields', updateFields.join(','));
  return http.post<ImportPreview>('/api/imports', form, { signal });
}

export function commitMembersImport(id: number) {
  return http.post<IdResult & { created: number; updated: number; same: number }>(
    `/api/imports/${id}/commit`,
    {},
  );
}

export function getImportTemplateUrl(format: 'csv' | 'xlsx' = 'csv'): string {
  return format === 'csv' ? '/api/imports/template' : '/api/imports/template?format=xlsx';
}

export function fetchDict(kind: DictKind, signal?: AbortSignal): Promise<OptionItem[]> {
  return http.get<OptionItem[]>(`/api/dict/${kind}`, { signal });
}

export function fetchDirectory(kind: DictKind, signal?: AbortSignal): Promise<DirectoryOverview> {
  return http.get<DirectoryOverview>(`/api/dict/${kind}/overview`, { signal });
}

export function previewDirectory(
  kind: DictKind,
  id: number,
  body: DirectoryEdit,
  signal?: AbortSignal,
): Promise<DirectoryImpact> {
  return http.post<DirectoryImpact>(`/api/dict/${kind}/${id}/impact`, body, { signal });
}

export function saveDictItem(
  kind: DictKind,
  payload: DirectoryEdit,
  id?: number,
): Promise<IdResult> {
  const path = id ? `/api/dict/${kind}/${id}` : `/api/dict/${kind}`;
  return http.post<IdResult>(path, payload);
}

export function fetchRoles(signal?: AbortSignal): Promise<RoleItem[]> {
  return http.get<RoleItem[]>('/api/roles', { signal });
}

export function createRole(payload: {
  name: string;
  code: string;
  permissions: string[];
}): Promise<IdResult> {
  return http.post<IdResult>('/api/roles', payload);
}

export interface RoleHolder {
  id: number;
  employeeNo: string;
  name: string;
  department: string;
  status: string;
  scopes: { scopeId: number; scope: string; expiresAt: string | null }[];
}

export interface RoleEdit {
  code: string;
  name: string;
  permissions: string[];
  version: number;
}

export interface DefinitionImpact {
  affectedMembers: number;
  departments: { id: number; name: string; people: number }[];
  added: string[];
  removed: string[];
  impactHash: string;
}

export function fetchRoleMembers(id: number, page: number, size: number, signal?: AbortSignal) {
  return http.get<PageResponse<RoleHolder>>(`/api/roles/${id}/members`, {
    query: { page, size },
    signal,
  });
}

export function previewRole(id: number, payload: RoleEdit, signal?: AbortSignal) {
  return http.post<DefinitionImpact>(`/api/roles/${id}/impact`, payload, { signal });
}

export function updateRole(id: number, payload: RoleEdit & { reason: string; impactHash: string }) {
  return http.post<IdResult & { version: number }>(`/api/roles/${id}`, payload);
}
