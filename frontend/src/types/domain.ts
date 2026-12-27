export type BadgeTone = 'neutral' | 'info' | 'success' | 'warning' | 'danger';
export type AsyncPhase = 'idle' | 'loading' | 'ready' | 'empty' | 'error';

export type DictKind =
  'departments' | 'jobs' | 'regions' | 'products' | 'devices' | 'languages' | 'categories';

export interface DirectoryEntry extends OptionItem {
  people: number;
  children: number;
  leaderId: number | null;
  leader: string | null;
  leaderRestricted: boolean;
  leaderUnavailable: boolean;
  assets: number | null;
  revisions: number | null;
}

export interface DirectoryOverview {
  items: DirectoryEntry[];
  global: boolean;
  canCreate: boolean;
  version: number;
}

export interface DirectoryEdit {
  name: string;
  code: string;
  active: boolean;
  parentId?: number | null;
  leaderId?: number;
  version?: number;
  reason?: string;
  impactHash?: string;
}

export interface DirectoryImpact {
  fromPath: string;
  toPath: string;
  members: number;
  children: number;
  leader: string | null;
  grantsLost: number;
  grantsGained: number;
  affectedBatches: number;
  affectedDeliveries: number;
  assets: number | null;
  revisions: number | null;
  blockers: string[];
  impactHash: string;
}

export interface OptionItem {
  id: number;
  code: string;
  name: string;
  parentId?: number | null;
  active: boolean;
}

export interface PersonSummary {
  id: number;
  departmentId?: number;
  canDistributeTo?: boolean;
  canShareWith?: boolean;
  employeeNo: string;
  name: string;
  department: string;
  roles: string[];
}

export type Assignee = Pick<PersonSummary, 'id' | 'name' | 'employeeNo' | 'department'>;

export interface GlobalOptions {
  departments: OptionItem[];
  jobs: OptionItem[];
  regions: OptionItem[];
  languages: OptionItem[];
  devices: OptionItem[];
  categories: OptionItem[];
  roles: OptionItem[];
  people: PersonSummary[];
}

export interface AuditEvent {
  id: number;
  actor: string;
  action: string;
  objectType: string;
  objectId: number | string;
  detail: string;
  reason?: string | null;
  requestId?: string | null;
  createdAt: string;
}

export interface TaskItem {
  id: number;
  type: string;
  title: string;
  detail: string;
  path: string;
  dueAt: string | null;
  createdAt: string;
}

export interface MessageItem {
  id: number;
  title: string;
  body: string;
  path: string | null;
  readAt: string | null;
  createdAt: string;
}

export interface HomeStats {
  materialCount?: number;
  memberCount?: number;
  pendingCount?: number;
  activeCount?: number;
  changeCount?: number;
  assetCount: number;
  draftCount: number;
  frozenCount: number;
  approvalCount: number;
  translationCount: number;
  signCount: number;
  issueCount: number;
  unreadCount: number;
}

export interface HomeDashboard {
  asOf?: string;
  taskCount?: number;
  materials?: InboxItem[];
  gaps?: InboxGap[];
  stats: HomeStats;
  tasks: TaskItem[];
  recent: AssetItem[];
  batches: BatchItem[];
  activity: AuditEvent[];
}

export type MemberStatus = 'ACTIVE' | 'PENDING' | 'DISABLED';

export interface MemberItem {
  id: number;
  employeeNo: string;
  name: string;
  departmentId: number;
  department: string;
  jobId: number;
  job: string;
  regionId: number | null;
  region: string | null;
  language: string | null;
  managerId: number | null;
  manager: string | null;
  deviceIds: number[];
  devices: string[];
  roles: string[];
  status: MemberStatus;
  employed: boolean;
  version: number;
}

export interface MemberImpact {
  assets: number;
  tasks: number;
  grants: number;
  shares: number;
}

export interface ImportRow {
  line: number;
  employeeNo: string;
  name: string;
  result: 'NEW' | 'UPDATE' | 'SAME' | 'ERROR';
  message: string;
  changes: string[];
}

export type ImportKey =
  | 'employeeNo'
  | 'name'
  | 'departmentCode'
  | 'jobCode'
  | 'regionCode'
  | 'language'
  | 'managerNo'
  | 'deviceCodes';
export interface ImportColumns {
  headers: string[];
  mapping: Partial<Record<ImportKey, number>>;
  sourceHash: string;
}
export interface ImportPreview {
  id: number;
  rows: ImportRow[];
  valid: boolean;
  sourceHash: string;
  updateFields: ImportKey[];
}

export interface RoleItem {
  id: number;
  code: string;
  name: string;
  permissions: string[];
  builtin: boolean;
  version: number;
  memberCount: number | null;
}

export interface FileRef {
  id: number;
  duplicate?: boolean;
  differentContent?: boolean;
  status?: 'READY' | 'BOUND';
  name: string;
  size: number;
  mime: string;
  sha256: string;
  previewable: boolean;
  createdAt: string;
}

export interface StorageSummary {
  documentLimit?: number;
  videoLimit?: number;
  failedCount?: number;
  capacity: number;
  used: number;
  reserved: number;
  temporary: number;
}

export type AssetType = 'MANUAL' | 'POLICY' | 'IMAGE' | 'VIDEO' | 'OTHER';
export type AssetLevel = 'RESTRICTED' | 'INTERNAL';
export type AssetStatus = 'ACTIVE' | 'ARCHIVED';
export type RevisionStatus = 'DRAFT' | 'FROZEN' | 'REVIEW' | 'APPROVED' | 'RETURNED' | 'ARCHIVED';
export type TranslationStatus = 'OPEN' | 'REVIEW' | 'RETURNED' | 'APPROVED' | 'DISABLED';

export interface AssetItem {
  matchedRevision?: number | null;
  thumbnailRevisionId?: number;
  canRestore?: boolean;
  id: number;
  code: string;
  title: string;
  type: AssetType;
  categoryId: number | null;
  category: string | null;
  ownerId: number;
  owner: string;
  departmentId: number;
  department: string;
  level: AssetLevel;
  tags: string[];
  summary: string | null;
  status: AssetStatus;
  version: number;
  updatedAt: string;
  revisionNo: number | null;
  revisionStatus: RevisionStatus | null;
  devices: string[];
  canEdit: boolean;
}

export interface TranslationItem {
  referenceRevisionNo?: number;
  referenceNumber?: number;
  referenceBlocked?: boolean;
  version: number;
  canReassign?: boolean;
  id: number;
  assetId: number;
  title: string;
  revisionId: number;
  revisionNo: number | null;
  language: string;
  status: TranslationStatus;
  translatorId: number;
  translator: string;
  proofreaderId: number;
  proofreader: string;
  dueAt: string | null;
  reading: FileRef | null;
  source: FileRef | null;
  note: string | null;
  number: number;
  departmentId?: number;
  lastOpinion?: string | null;
  affected?: number;
  draft?: FileRef | null;
  draftNote?: string | null;
  assetStatus?: AssetStatus;
}

export interface RevisionItem {
  archivedFrom?: RevisionStatus | null;
  restoredFromId?: number | null;
  attachments?: FileRef[];
  id: number;
  assetId: number;
  number: number | null;
  status: RevisionStatus;
  language: string;
  deviceIds: number[];
  devices: string[];
  general: boolean;
  changeNote: string | null;
  parentId: number | null;
  startsAt: string | null;
  endsAt: string | null;
  source: FileRef | null;
  reading: FileRef | null;
  translations: TranslationItem[];
  version: number;
  createdAt: string;
}

export interface CommentItem {
  id: number;
  revisionId: number;
  body: string;
  required: boolean;
  resolved: boolean;
  location: string | null;
  author: string;
  createdAt: string;
}

export interface ShareItem {
  id: number;
  memberId: number;
  name: string;
  comment: boolean;
  edit: boolean;
  download: boolean;
  expiresAt: string | null;
}

export interface FolderItem {
  id: number;
  name: string;
  parentId: number;
}

export interface AssetDetail extends AssetItem {
  canFile?: boolean;
  revisions: RevisionItem[];
  comments: CommentItem[];
  shares: ShareItem[];
  events: AuditEvent[];
  canManage?: boolean;
  canComment?: boolean;
  canDownload?: boolean;
  canShare: boolean;
  canSubmit: boolean;
  canDistribute: boolean;
}

export type ApprovalType = 'SOURCE' | 'TRANSLATION' | 'BATCH' | 'SUPPLEMENT';
export type ApprovalStatus = 'PENDING' | 'APPROVED' | 'RETURNED' | 'CANCELLED' | 'STALE';

export interface SourceApprovalSnapshot {
  attachments?: FileRef[];
  asset?: { id: number; code: string; title: string };
  number?: number | null;
  deviceIds?: number[];
  general?: boolean;
  language?: string;
  parentId?: number | null;
  changeNote?: string | null;
  startsAt?: string | null;
  endsAt?: string | null;
  reading?: FileRef | null;
  source?: FileRef | null;
}

export interface TranslationApprovalSnapshot {
  referenceRevisionNo?: number;
  referenceNumber?: number;
  source?: FileRef | null;
  reading?: FileRef | null;
  language?: string;
  number?: number | null;
  revisionNo?: number | null;
  note?: string | null;
}

export interface BatchApprovalSnapshot {
  rows?: BatchRow[];
  stats?: BatchStats;
  personStats?: BatchStats;
  rules?: BatchRules;
  previewId?: string | number | null;
  revisionNo?: number | null;
  assetTitle?: string;
}

export interface ApprovalHistoryItem {
  id: number;
  round: number;
  status: ApprovalStatus;
  opinion: string | null;
  decidedAt: string | null;
  createdAt: string;
  reviewer: string;
}

export interface ApprovalItem {
  assignmentOnly?: boolean;
  replacements?: Assignee[];
  id: number;
  type: ApprovalType;
  title: string;
  targetId?: number;
  assetId?: number | null;
  revisionId?: number | null;
  applicantId: number;
  applicant: string;
  reviewerId: number;
  reviewer: string;
  status: ApprovalStatus;
  round: number;
  note?: string | null;
  opinion?: string | null;
  createdAt: string;
  decidedAt?: string | null;
  snapshot?: Record<string, unknown> | null;
  history?: ApprovalHistoryItem[];
  events?: AuditEvent[];
}

export type PolicyAudience = Pick<
  BatchRules,
  | 'departmentIds'
  | 'includeChildren'
  | 'memberIds'
  | 'excludeIds'
  | 'jobIds'
  | 'regionIds'
  | 'deviceIds'
>;

export interface PolicyItem {
  audience?: PolicyAudience | null;
  status?: 'ACTIVE' | 'DRAFT' | 'DISABLED';
  rowVersion?: number;
  canManage?: boolean;
  batchCount?: number;
  id: number;
  name: string;
  version: number;
  active: boolean;
  required: boolean;
  allowDownload: boolean;
  partial: boolean;
  hours: number;
  departmentId: number | null;
  jobId: number | null;
  description: string | null;
  ownerId?: number;
  owner?: string;
  createdAt?: string;
  family?: string;
  lastUsedAt?: string | null;
}

export type BatchStatus =
  | 'DRAFT'
  | 'REVIEW'
  | 'SCHEDULED'
  | 'RUNNING'
  | 'PARTIAL'
  | 'DELIVERED'
  | 'STOPPED'
  | 'RESCHEDULE'
  | 'DISCARDED';

export type BatchFollowup = 'OPEN' | 'CLOSED' | 'EXCEPTION' | 'DISCARDED';

export interface BatchRules {
  title: string;
  policyId: number | null;
  revisionId: number;
  deviceIds: number[];
  departmentIds: number[];
  includeChildren: boolean;
  memberIds: number[];
  excludeIds: number[];
  jobIds: number[];
  regionIds: number[];
  required: boolean;
  allowDownload: boolean;
  partial: boolean;
  hours: number;
  startsAt?: string | null;
  endsAt?: string | null;
  responsibleId: number;
  relatedId?: number | null;
  repeat?: boolean;
  repeatReason?: string | null;
  version?: number;
}

export interface BatchStats {
  unit?: 'people' | 'obligations';
  candidates: number;
  original: number;
  current: number;
  ready: number;
  held: number;
  kept: number;
  excluded: number;
  blocked: number;
  delivered: number;
  failed: number;
  cancelled: number;
  signed: number;
  opened: number;
  overdue: number;
  recalled: number;
  toRemind: number;
  coverage: number | null;
  signRate: number | null;
  completion: number | null;
  requiredSent?: number;
  requiredCurrent?: number;
  active?: number;
  pending?: number;
  unsigned?: number;
  expired?: number;
  replaced?: number;
  noticeFailed?: number;
  openedUnsigned?: number;
  expiredUnsigned?: number;
  readyReplacing?: number;
  remindNow?: number;
  late?: number;
  downloaded?: number;
  gaps?: number;
  retiredLinks?: number;
}
export type BatchMetric = Exclude<
  keyof BatchStats,
  'unit' | 'coverage' | 'signRate' | 'completion' | 'candidates'
>;

export interface BatchItem extends BatchRules {
  id: number;
  code: string;
  assetId: number;
  assetTitle: string;
  revisionNo: number | null;
  creatorId: number;
  creator: string;
  status: BatchStatus;
  followup: BatchFollowup;
  createdAt: string;
  updatedAt: string;
  stats: BatchStats;
  version: number;
}

export type PreviewResult = 'READY' | 'HELD' | 'KEEP' | 'EXCLUDE' | 'BLOCK';
export type DeliveryStatus = 'PENDING' | 'HELD' | 'DELIVERED' | 'FAILED' | 'CANCELLED' | 'NONE';
export type NoticeStatus = 'PENDING' | 'SENT' | 'FAILED' | 'NONE';
export type AccessStatus = 'ACTIVE' | 'REVOKED' | 'EXPIRED' | 'REPLACED' | 'NONE';

export type BatchReceipt =
  'NOT_SENT' | 'NOT_REQUIRED' | 'UNOPENED' | 'OPENED_UNSIGNED' | 'SIGNED' | 'NONE';
export type BatchException =
  | 'UNRESOLVED'
  | 'BLOCKED'
  | 'HELD'
  | 'DELIVERY_FAILED'
  | 'REVIEW'
  | 'NOTICE_FAILED'
  | 'OVERDUE'
  | 'EXPIRED_UNSIGNED'
  | 'REVOKED'
  | 'DEVICE'
  | 'LANGUAGE'
  | 'ERROR'
  | 'UNREADABLE'
  | 'OTHER'
  | 'COPY'
  | 'CORRECTION';
export type RemindSkip =
  'NOT_SENT' | 'NOT_REQUIRED' | 'SIGNED' | 'INACTIVE' | 'RECENT' | 'OUT_OF_SCOPE' | 'CLOSED';

export interface BatchFilterOptions {
  departments: Pick<OptionItem, 'id' | 'name'>[];
  jobs: Pick<OptionItem, 'id' | 'name'>[];
  regions: Pick<OptionItem, 'id' | 'name'>[];
  devices: Pick<OptionItem, 'id' | 'name'>[];
  languages: string[];
}

export interface BatchRow {
  obligationMetrics?: BatchMetric[];
  personMetrics?: BatchMetric[];
  id: number;
  memberId: number;
  employeeNo: string;
  name: string;
  department: string;
  departmentId?: number;
  job: string;
  jobId?: number | null;
  regionId?: number | null;
  region?: string | null;
  device: string;
  deviceId?: number;
  language: string | null;
  result: PreviewResult;
  reason: string;
  source: string;
  previous: string | null;
  target: string | null;
  delivery: DeliveryStatus;
  notice: NoticeStatus;
  receipt?: BatchReceipt;
  exceptions?: BatchException[];
  openIssues?: number;
  sentAt?: string | null;
  readAt?: string | null;
  inboxId?: number | null;
  remindSkip?: RemindSkip | null;
  access: AccessStatus;
  accessReason?: string | null;
  fileName?: string | null;
  sha256?: string | null;
  translationNo?: number | null;
  required?: boolean;
  allowDownload?: boolean;
  attempts?: number;
  lastAttemptAt?: string | null;
  lastReminder?: string | null;
  deliveredAt: string | null;
  dueAt: string | null;
  openedAt: string | null;
  signedAt: string | null;
  downloadedAt: string | null;
  originalApprovalId?: number | null;
  deliveryApprovalId?: number | null;
  receiptId?: number | null;
  translationId?: number | null;
  canRetry?: boolean;
  canRemind: boolean;
  canSupplement: boolean;
  canRecall: boolean;
}

export interface PreviewJob {
  id: number;
  batchId: number;
  status: 'QUEUED' | 'RUNNING' | 'READY' | 'FAILED' | 'STALE';
  previewId?: number | null;
  candidates?: number | null;
  hint?: string | null;
  errorCode?: string | null;
}
export interface BatchDetail extends BatchItem {
  batchTotals?: { stats: BatchStats; personStats: BatchStats; openIssues: number };
  filterOptions?: BatchFilterOptions;
  previewJob?: PreviewJob | null;
  progressToken?: string;
  asOf?: string;
  obligationStats?: BatchStats;
  approvers?: Assignee[];
  supplementApprovers?: (Assignee & { rowIds: number[] | null })[];
  previewId: string | number | null;
  previewCreatedAt?: string | null;
  previewVersion?: number | null;
  rows: BatchRow[];
  previousRows?: BatchRow[];
  personStats?: BatchStats;
  canSubmit: boolean;
  canManage?: boolean;
  canDisable?: boolean;
  canRemind?: boolean;
  scoped?: boolean;
  closedAt?: string | null;
  closeReason?: string | null;
  postCloseRecalls?: number;
  openIssues?: number;
  blockers: string[];
  approvalId?: number | null;
  canViewApproval?: boolean;
  events: AuditEvent[];
}

export interface RecallPreviewResult {
  active?: number;
  historical?: number;
  id: number | string;
  count: number;
  pending?: number;
  opened: number;
  downloaded: number;
  signed: number;
  retained: number;
  files?: string[];
  batches?: string[];
}

export interface PersonalIssue {
  id: number;
  type: string;
  status: 'OPEN' | 'PROCESSING' | 'RESOLVED' | 'CLOSED';
  assignee: string | null;
  dueAt: string | null;
  createdAt: string;
  resolution?: string | null;
  resolvedAt?: string | null;
}

export interface IssueItem extends PersonalIssue {
  title: string;
  detail: string;
  version: number;
  assigneeId: number | null;
  assignedAt: string | null;
  region: string | null;
  overdue: boolean;
  canResolve: boolean;
  batchCode: string;
  closeReason: string | null;
  closedBy: string | null;
  closedAt: string | null;
  resolvedBy?: string | null;
  batchId: number | null;
  member: string;
  department?: string | null;
}

export interface IssueHandling {
  id: number;
  version: number;
  status: PersonalIssue['status'];
  canTransfer: boolean;
  candidates: Pick<PersonSummary, 'id' | 'name' | 'employeeNo'>[];
  events: AuditEvent[];
}

export interface ChangeItem {
  id: number;
  name: string;
  employeeNo: string;
  department?: string | null;
  departmentId?: number | null;
  reason: string;
  resolution?: string | null;
  resolvedAt?: string | null;
  createdAt: string;
  status: string;
}

export interface InboxGap {
  id: number;
  batchId: number;
  code: string;
  title: string;
  device: string;
  language: string;
  revisionNo: number | null;
  contact: string;
  reason: string;
}

export interface InboxItem {
  issues?: PersonalIssue[];
  receiptFile?: Pick<FileRef, 'name' | 'sha256'>;
  receiptId?: number | null;
  scopeChanged?: boolean;
  id: number;
  batchId: number;
  batchCode: string;
  assetId: number;
  code: string;
  title: string;
  device: string;
  language: string;
  revisionNo: number | null;
  translationNo: number | null;
  changeNote: string | null;
  required: boolean;
  allowDownload: boolean;
  access: AccessStatus;
  deliveredAt: string | null;
  dueAt: string | null;
  openedAt: string | null;
  signedAt: string | null;
  reading: FileRef | null;
}
