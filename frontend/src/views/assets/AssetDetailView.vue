<script setup lang="ts">
import { computed, nextTick, onMounted, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import {
  Archive,
  ArchiveRestore,
  ArrowLeft,
  Ban,
  Columns2,
  Copy,
  Download,
  Edit3,
  Eye,
  FolderPlus,
  GitBranch,
  Languages,
  Lock,
  MessageSquare,
  Plus,
  PowerOff,
  Send,
  Share2,
  Trash2,
  UserCheck,
} from 'lucide-vue-next';
import {
  addAssetShare,
  archiveAsset,
  createRevision,
  createTranslationTask,
  fetchAssetDetail,
  fetchAssetWorkload,
  previewAssetImpact,
  type AssetWorkload,
  type SaveAssetPayload,
  fetchFolders,
  freezeRevision,
  getFileContentUrl,
  restoreAsset,
  revokeAssetShare,
  saveAsset,
  submitRevisionForReview,
  transferAsset,
  updateFolderItem,
  updateRevision,
  type ExtendedAssetDetail,
  type ExtendedRevisionItem,
} from '@/api/assets';
import FilePicker from '@/components/assets/FilePicker.vue';
import AssetCommentsPanel from '@/components/assets/AssetCommentsPanel.vue';
import ConflictReview, { type ComparedField } from '@/components/assets/ConflictReview.vue';
import AssetGovernanceDrawers, {
  type DisableFileTarget,
} from '@/components/assets/AssetGovernanceDrawers.vue';
import EmptyState from '@/components/common/EmptyState.vue';
import ErrorBanner from '@/components/common/ErrorBanner.vue';
import FilePreviewPane from '@/components/common/FilePreviewPane.vue';
import PageHeader from '@/components/common/PageHeader.vue';
import SlideDrawer from '@/components/common/SlideDrawer.vue';
import StatusBadge from '@/components/common/StatusBadge.vue';
import { useAsyncState } from '@/composables/useAsyncState';
import { requestConfirm } from '@/composables/useConfirm';
import { pushToast } from '@/composables/useToast';
import { useUnsavedGuard } from '@/composables/useUnsavedGuard';
import { useAuth } from '@/stores/auth';
import { ensureGlobalOptions, useGlobalOptions } from '@/stores/options';
import type {
  AssetLevel,
  AssetType,
  BadgeTone,
  FileRef,
  FolderItem,
  TranslationItem,
} from '@/types/domain';
import { formatErrorMessage } from '@/utils/errors';
import {
  formatAssetLevel,
  formatAssetType,
  formatDateTime,
  formatFileSize,
  formatLanguageLabel,
  formatStatusBadge,
} from '@/utils/format';
import {
  formatDateTimeInputInZone,
  parseDateTimeInZone,
  resolveTenantTimezone,
} from '@/utils/timezone';

const route = useRoute();
const router = useRouter();
function backToLibrary() {
  const back = window.history.state?.back;
  if (typeof back === 'string' && /^\/assets(?:\/archive)?(?:\?|$)/.test(back)) router.back();
  else void router.push('/assets');
}
const { user } = useAuth();
const { options } = useGlobalOptions();

const assetId = computed(() => Number(route.params.id));
const detailState = useAsyncState<ExtendedAssetDetail>();
const activeTab = ref<'revisions' | 'compare' | 'comments' | 'shares' | 'events'>('revisions');
const selectedRevisionId = ref<number>(0);

// 错误文件停用 & 机型退役两步确认目标
const disableTarget = ref<DisableFileTarget | null>(null);
const retireTarget = ref<ExtendedRevisionItem | null>(null);

// 权限严格采用服务端返回结果
const canManage = computed(() => Boolean(detailState.data.value?.canManage));
const canEdit = computed(() => Boolean(detailState.data.value?.canEdit));
const canComment = computed(() => Boolean(detailState.data.value?.canComment));
const canDownload = computed(() => Boolean(detailState.data.value?.canDownload));

const selectedRevision = computed<ExtendedRevisionItem | null>(() => {
  const revs = detailState.data.value?.revisions ?? [];
  return revs.find((r) => r.id === selectedRevisionId.value) ?? revs[0] ?? null;
});

function getScopeStatus(
  rev: ExtendedRevisionItem,
): { label: string; tone: BadgeTone; activeNames: string[]; retiredNames: string[] } | null {
  if (!Array.isArray(rev.activeDevices)) return null;
  const activeNames = rev.activeDevices.map((d) => d.name);
  const allNames = rev.general ? ['通用资料'] : rev.devices;
  const retiredNames = (rev.retiredDevices ?? []).map((d) => d.name);
  const isRetired = retiredNames.length > 0 && retiredNames.length === allNames.length;

  if (activeNames.length === 0) {
    return rev.status === 'APPROVED'
      ? { label: isRetired ? '已退役' : '当前未生效', tone: 'neutral', activeNames, retiredNames }
      : null;
  }
  if (!rev.general && activeNames.length < allNames.length) {
    return {
      label: `${retiredNames.length ? '部分退役' : '部分生效'}（${activeNames.length}/${allNames.length} 生效）`,
      tone: 'warning',
      activeNames,
      retiredNames,
    };
  }
  return {
    label: rev.general ? '通用生效中' : `${activeNames.length} 机型生效中`,
    tone: 'success',
    activeNames,
    retiredNames,
  };
}

function openDisableMainReading(rev: ExtendedRevisionItem): void {
  if (!rev.reading) return;
  disableTarget.value = {
    revisionId: rev.id,
    revisionNo: rev.number,
    fileId: rev.reading.id,
    fileName: rev.reading.name,
    language: rev.language,
    isTranslation: false,
  };
}

function openDisableTranslation(rev: ExtendedRevisionItem, tr: TranslationItem): void {
  if (!tr.reading) return;
  disableTarget.value = {
    revisionId: rev.id,
    revisionNo: rev.number,
    fileId: tr.reading.id,
    fileName: tr.reading.name,
    language: tr.language,
    isTranslation: true,
  };
}

function openRetireRevision(rev: ExtendedRevisionItem): void {
  retireTarget.value = rev;
}

function previewRevisionById(revId: number): void {
  const rev = (detailState.data.value?.revisions ?? []).find((r) => r.id === revId);
  if (!rev?.reading) {
    pushToast({ tone: 'info', title: '该修订尚未绑定可预览阅读件' });
    return;
  }
  previewFile.value = {
    file: rev.reading,
    src: getFileContentUrl(rev.reading.id, {
      revisionId: rev.id,
      purpose: 'READ',
    }),
  };
}

const unresolvedRequiredComments = computed(() => {
  const rev = selectedRevision.value;
  if (!rev) return 0;
  return (detailState.data.value?.comments ?? []).filter(
    (c) => c.revisionId === rev.id && c.required && !c.resolved,
  ).length;
});

// A08-03 双版本并排比较
const compareLeftId = ref<number>(0);
const compareRightId = ref<number>(0);
const showComparePreview = ref(false);

const compareLeft = computed<ExtendedRevisionItem | null>(
  () => (detailState.data.value?.revisions ?? []).find((r) => r.id === compareLeftId.value) ?? null,
);
const compareRight = computed<ExtendedRevisionItem | null>(
  () =>
    (detailState.data.value?.revisions ?? []).find((r) => r.id === compareRightId.value) ?? null,
);

// 受控文件预览抽屉
const previewFile = ref<{ src: string; file: FileRef } | null>(null);

// 编辑资产基本信息抽屉
const editAssetOpen = ref(false);
const editAssetSaving = ref(false);
const conflict = ref<'asset' | 'revision' | null>(null);
const assetForm = reactive<{
  title: string;
  type: AssetType;
  categoryId: number | null;
  departmentId: number | null;
  level: AssetLevel;
  tagsText: string;
  summary: string;
  version: number;
}>({
  title: '',
  type: 'MANUAL',
  categoryId: null,
  departmentId: null,
  level: 'RESTRICTED',
  tagsText: '',
  summary: '',
  version: 1,
});

// 新建/编辑修订抽屉
const revDrawerOpen = ref(false);
const editingRevision = ref<ExtendedRevisionItem | null>(null);
const revSaving = ref(false);
const uploadingReading = ref(false);
const uploadingSource = ref(false);
const uploadingAttachment = ref(false);
const attachmentChoice = ref<FileRef | null>(null);
const revForm = reactive({
  language: 'zh',
  general: false,
  deviceIds: [] as number[],
  changeNote: '',
  parentId: null as number | null,
  startsAt: '',
  endsAt: '',
  readingFile: null as FileRef | null,
  sourceFile: null as FileRef | null,
  attachments: [] as FileRef[],
});
function attachFile(file: FileRef) {
  attachmentChoice.value = null;
  if (revForm.attachments.some((item) => item.id === file.id)) {
    pushToast({ tone: 'warning', title: '这个暂存文件已加入附件清单。' });
    return;
  }
  if (revForm.attachments.length < 20) revForm.attachments.push(file);
}
function attachmentList(files?: FileRef[]) {
  return (files ?? []).map(fileLabel).join('、');
}

const anyDrawerDirty = computed(() => revDrawerOpen.value || editAssetOpen.value);
useUnsavedGuard(anyDrawerDirty, '当前编辑抽屉尚未保存，确定放弃修改并离开吗？');

// 送审抽屉
const submitRevOpen = ref(false);
const submitRevForm = reactive({ reviewerId: 0, note: '' });

// 创建翻译任务抽屉
const transOpen = ref(false);
const assigningTranslation = ref(false);
const transForm = reactive({
  referenceTaskId: 0,
  language: 'en',
  translatorId: 0,
  proofreaderId: 0,
  dueAt: '',
  note: '',
});

const translationLanguages = computed(() =>
  (options.value?.languages ?? []).filter(
    (l) => l.active && l.code !== selectedRevision.value?.language,
  ),
);
const priorTranslations = computed(() =>
  (detailState.data.value?.revisions ?? [])
    .filter(
      (r) =>
        r.status === 'APPROVED' &&
        r.number != null &&
        r.number < (selectedRevision.value?.number ?? 0),
    )
    .flatMap((r) =>
      r.translations.filter(
        (t) => t.language === transForm.language && t.status === 'APPROVED' && t.reading,
      ),
    ),
);
watch(
  () => transForm.language,
  () => {
    transForm.referenceTaskId = 0;
  },
);

// 共享表单
const shareForm = reactive({
  memberId: 0,
  comment: false,
  edit: false,
  download: false,
  expiresAt: '',
});
// 移交负责人抽屉
const transferOpen = ref(false);
const transferForm = reactive({ ownerId: 0, reason: '' });

// 加入个人文件夹抽屉
const folderOpen = ref(false);
const personalFolders = ref<FolderItem[]>([]);
const targetFolderId = ref<number>(0);

const people = computed(() => options.value?.people ?? []);
const assignees = computed(() => detailState.data.value?.assignees);
const reviewerCandidates = computed(() => assignees.value?.review ?? []);
const shareCandidates = computed(() =>
  people.value.filter((p) => p.canShareWith && p.id !== user.value?.id),
);
const nextOwners = computed(() => assignees.value?.author ?? []);
const translators = computed(() => assignees.value?.translate ?? []);
const proofreaders = computed(() =>
  (assignees.value?.proofread ?? []).filter((p) => p.id !== transForm.translatorId),
);
watch(
  () => transForm.translatorId,
  (id) => {
    if (id === transForm.proofreaderId) transForm.proofreaderId = proofreaders.value[0]?.id ?? 0;
  },
);

const tenantTz = computed(() => resolveTenantTimezone(user.value?.tenantTimezone));

function compareField(label: string, local: string | null, latest: string | null): ComparedField {
  return { label, local: local ?? '', latest: latest ?? '' };
}
function dictionaryName(kind: 'departments' | 'categories' | 'devices', id: number | null) {
  return id ? (options.value?.[kind].find((item) => item.id === id)?.name ?? '#' + id) : '';
}
function fileLabel(file: FileRef | null) {
  return file ? [file.name, formatFileSize(file.size), file.sha256.slice(0, 12)].join(' · ') : '';
}
function tags() {
  return [
    ...new Set(
      assetForm.tagsText
        .split(/[,，\s]+/)
        .map((s) => s.trim())
        .filter(Boolean),
    ),
  ];
}
const assetChanges = computed(() => {
  const a = detailState.data.value;
  if (!a) return [];
  return [
    compareField('标题', assetForm.title, a.title),
    compareField('资产类型', formatAssetType(assetForm.type), formatAssetType(a.type)),
    compareField('密级', formatAssetLevel(assetForm.level).label, formatAssetLevel(a.level).label),
    compareField('分类', dictionaryName('categories', assetForm.categoryId), a.category),
    compareField('归属部门', dictionaryName('departments', assetForm.departmentId), a.department),
    compareField('标签', tags().join('、'), a.tags.join('、')),
    compareField('业务说明', assetForm.summary, a.summary),
  ];
});
const latestDraft = computed(() =>
  detailState.data.value?.revisions.find((r) => r.id === editingRevision.value?.id),
);
const revisionChanges = computed(() => {
  const r = latestDraft.value;
  if (!r) return [];
  const deviceNames = (ids: number[]) =>
    ids
      .map((id) => dictionaryName('devices', id))
      .sort()
      .join('、');
  return [
    compareField('变更摘要', revForm.changeNote, r.changeNote),
    compareField('源语种', formatLanguageLabel(revForm.language), formatLanguageLabel(r.language)),
    compareField(
      '适用范围',
      revForm.general ? '通用资料' : deviceNames(revForm.deviceIds),
      r.general ? '通用资料' : deviceNames(r.deviceIds),
    ),
    compareField('拟生效时间', revForm.startsAt, toLocalDatetime(r.startsAt)),
    compareField('拟失效时间', revForm.endsAt, toLocalDatetime(r.endsAt)),
    compareField('主阅读件', fileLabel(revForm.readingFile), fileLabel(r.reading)),
    compareField('工作源稿', fileLabel(revForm.sourceFile), fileLabel(r.source)),
    compareField('工作附件', attachmentList(revForm.attachments), attachmentList(r.attachments)),
  ];
});
async function resolveConflict(): Promise<void> {
  const draft = latestDraft.value;
  if (conflict.value === 'asset') {
    if (canManage.value) openEditAsset();
    else editAssetOpen.value = false;
  } else if (draft?.status === 'DRAFT' && canEdit.value) {
    openEditDraftRevision(draft);
  } else {
    revDrawerOpen.value = false;
  }
  conflict.value = null;
  await nextTick();
  document.querySelector<HTMLElement>('#ea-title, #r-note')?.focus();
}

// 计算版本 × 语种就绪矩阵列（合并启用语种字典、所有修订源语种与已有译本语种）
const matrixLanguages = computed<string[]>(() => {
  const set = new Set<string>();
  for (const l of options.value?.languages ?? []) {
    if (l.active) set.add(l.code);
  }
  for (const rev of detailState.data.value?.revisions ?? []) {
    if (rev.language) set.add(rev.language);
    for (const tr of rev.translations) {
      if (tr.language) set.add(tr.language);
    }
  }
  return Array.from(set);
});

function toLocalDatetime(iso: string | null | undefined): string {
  return formatDateTimeInputInZone(iso, tenantTz.value);
}

async function loadDetail(): Promise<void> {
  const res = await detailState.execute((signal) => fetchAssetDetail(assetId.value, signal));
  if (!res && !detailState.data.value) {
    editAssetOpen.value = false;
    revDrawerOpen.value = false;
    editingRevision.value = null;
    previewFile.value = null;
    conflict.value = null;
    return;
  }
  if (res && res.revisions.length > 0) {
    if (!res.revisions.some((r) => r.id === selectedRevisionId.value)) {
      selectedRevisionId.value = res.revisions[0]!.id;
    }
    if (!compareLeftId.value || !res.revisions.some((r) => r.id === compareLeftId.value)) {
      compareLeftId.value = res.revisions[Math.min(1, res.revisions.length - 1)]!.id;
    }
    if (!compareRightId.value || !res.revisions.some((r) => r.id === compareRightId.value)) {
      compareRightId.value = res.revisions[0]!.id;
    }
  }
}

function openEditAsset(): void {
  const a = detailState.data.value;
  if (!a) return;
  conflict.value = null;
  assetForm.title = a.title;
  assetForm.type = a.type;
  assetForm.categoryId = a.categoryId;
  assetForm.departmentId = a.departmentId;
  assetForm.level = a.level;
  assetForm.tagsText = a.tags.join(', ');
  assetForm.summary = a.summary ?? '';
  assetForm.version = a.version;
  editAssetOpen.value = true;
}

async function handleSaveAssetMeta(): Promise<void> {
  if (conflict.value || editAssetSaving.value) return;
  if (!assetForm.title.trim()) {
    pushToast({ tone: 'warning', title: '请输入资产标题' });
    return;
  }
  editAssetSaving.value = true;
  try {
    const id = assetId.value;
    const existing = detailState.data.value;
    if (!existing) return;
    const payload: SaveAssetPayload = {
      title: assetForm.title.trim(),
      type: assetForm.type,
      categoryId: assetForm.categoryId,
      departmentId: assetForm.departmentId,
      level: assetForm.level,
      tags: tags(),
      summary: assetForm.summary.trim() || null,
      version: assetForm.version,
    };
    if (
      existing.departmentId !== payload.departmentId ||
      (existing.level !== payload.level && payload.level === 'RESTRICTED')
    ) {
      const impact = await previewAssetImpact(id, payload);
      if (id !== assetId.value || !editAssetOpen.value) return;
      const shares = impact.revokedShares.map(
        (s) => s.name + (s.canDownload ? '（可下载）' : s.canEdit ? '（可编辑）' : ''),
      );
      const c = await requestConfirm({
        title: '确认归属和密级变更',
        description: `${impact.fromDepartment.name} → ${impact.toDepartment.name}，${formatAssetLevel(impact.fromLevel).label} → ${formatAssetLevel(impact.toLevel).label}。当前有效的 ${impact.activeDeliveries} 项正式授权仍需单独撤回。`,
        scopeSummary: shares.length
          ? `将收回 ${shares.length} 项工作区共享，涉及 ${shares.join('、')}`
          : '没有需要收回的工作区共享。',
        impactNote: `待改派审批 ${impact.reassignApprovals.length} 项，翻译任务 ${impact.reassignTranslations.length} 项。${workloadSummary(impact)}`,
        requireReason: true,
        danger: true,
        confirmText: '确认变更',
      });
      if (!c.confirmed || id !== assetId.value || !editAssetOpen.value) return;
      payload.impactHash = impact.impactHash;
      payload.reason = c.reason;
    }
    await saveAsset(payload, id);
    if (assetId.value !== id) return;
    editAssetOpen.value = false;
    pushToast({ tone: 'success', title: '资产资料已更新' });
    await loadDetail();
  } catch (err) {
    const f = formatErrorMessage(err);
    if (f.code === 'STALE_SNAPSHOT') {
      await loadDetail();
      if (editAssetOpen.value && detailState.phase.value === 'ready') conflict.value = 'asset';
      return;
    }
    if (['ACCESS_DENIED', 'NOT_FOUND'].includes(f.code)) {
      editAssetOpen.value = false;
      await loadDetail();
    }
    pushToast({
      tone: 'danger',
      title: '更新资料失败',
      description: f.message,
      traceId: f.traceId,
    });
  } finally {
    editAssetSaving.value = false;
  }
}

function openNewRevision(copyFrom?: ExtendedRevisionItem): void {
  conflict.value = null;
  editingRevision.value = null;
  const base = copyFrom ?? selectedRevision.value;
  revForm.language = base?.language ?? 'zh';
  revForm.general = base?.general ?? false;
  revForm.deviceIds = base ? [...base.deviceIds] : [];
  revForm.changeNote = '';
  revForm.parentId = base?.number ? base.id : (base?.parentId ?? null);
  revForm.startsAt = formatDateTimeInputInZone(new Date().toISOString(), tenantTz.value);
  revForm.endsAt = '';
  revForm.readingFile = copyFrom && !copyFrom.disabled ? copyFrom.reading : null;
  revForm.sourceFile = copyFrom && !copyFrom.disabled && canDownload.value ? copyFrom.source : null;
  revForm.attachments = copyFrom && canDownload.value ? [...(copyFrom.attachments ?? [])] : [];
  attachmentChoice.value = null;
  revDrawerOpen.value = true;
}

function openEditDraftRevision(rev: ExtendedRevisionItem): void {
  if (rev.status !== 'DRAFT') return;
  conflict.value = null;
  editingRevision.value = rev;
  revForm.language = rev.language;
  revForm.general = rev.general;
  revForm.deviceIds = [...rev.deviceIds];
  revForm.changeNote = rev.changeNote ?? '';
  revForm.parentId = rev.parentId;
  revForm.startsAt = toLocalDatetime(rev.startsAt);
  revForm.endsAt = toLocalDatetime(rev.endsAt);
  revForm.readingFile = rev.reading;
  revForm.sourceFile = rev.source;
  revForm.attachments = [...(rev.attachments ?? [])];
  attachmentChoice.value = null;
  revDrawerOpen.value = true;
}

function toggleDevice(id: number): void {
  const idx = revForm.deviceIds.indexOf(id);
  if (idx >= 0) revForm.deviceIds.splice(idx, 1);
  else revForm.deviceIds.push(id);
}

async function handleSaveRevision(): Promise<void> {
  if (conflict.value) return;
  if (!revForm.general && revForm.deviceIds.length === 0) {
    pushToast({ tone: 'warning', title: '设备资料必须至少选择一个适用设备变型' });
    return;
  }
  if (
    revSaving.value ||
    uploadingReading.value ||
    uploadingSource.value ||
    uploadingAttachment.value
  )
    return;
  const base = editingRevision.value;
  const preserveInstant = (value: string, original: string | null | undefined) =>
    original && value === toLocalDatetime(original)
      ? original
      : parseDateTimeInZone(value, tenantTz.value);
  const startsIso = preserveInstant(revForm.startsAt, base?.startsAt);
  const endsIso = preserveInstant(revForm.endsAt, base?.endsAt);
  if (startsIso && endsIso && Date.parse(endsIso) <= Date.parse(startsIso)) {
    pushToast({ tone: 'warning', title: '失效时间必须晚于拟生效时间' });
    return;
  }
  revSaving.value = true;
  try {
    const payload = {
      language: revForm.language,
      deviceIds: revForm.general ? [] : revForm.deviceIds,
      general: revForm.general,
      changeNote: revForm.changeNote.trim(),
      parentId: revForm.parentId,
      startsAt: startsIso,
      endsAt: endsIso,
      readingId: revForm.readingFile?.id ?? null,
      sourceId: revForm.sourceFile?.id ?? null,
      attachmentIds: canDownload.value ? revForm.attachments.map((file) => file.id) : undefined,
      version: editingRevision.value?.version,
    };
    const res = editingRevision.value
      ? await updateRevision(editingRevision.value.id, payload)
      : await createRevision(assetId.value, payload);
    revDrawerOpen.value = false;
    selectedRevisionId.value = res.id;
    pushToast({
      tone: 'success',
      title: editingRevision.value ? '修订草稿已更新' : '已创建新修订草稿',
    });
    await loadDetail();
  } catch (err) {
    const f = formatErrorMessage(err);
    if (f.code === 'STALE_SNAPSHOT' || f.code === 'FROZEN_REVISION') {
      await loadDetail();
      if (revDrawerOpen.value && latestDraft.value && detailState.phase.value === 'ready')
        conflict.value = 'revision';
      else if (!latestDraft.value) revDrawerOpen.value = false;
      return;
    }
    if (['ACCESS_DENIED', 'NOT_FOUND'].includes(f.code)) {
      revDrawerOpen.value = false;
      await loadDetail();
    }
    pushToast({
      tone: 'danger',
      title: '保存修订失败',
      description: f.message,
      traceId: f.traceId,
    });
  } finally {
    revSaving.value = false;
  }
}

async function handleFreeze(rev: ExtendedRevisionItem): Promise<void> {
  const c = await requestConfirm({
    title: '冻结当前草稿为正式修订版',
    description: '冻结后将分配正式修订号并锁定内容。冻结本身不会向员工发放资料。',
    scopeSummary: [
      detailState.data.value?.owner,
      rev.general ? '通用资料' : rev.devices.join('、'),
      formatLanguageLabel(rev.language),
      rev.parentId ? '来源修订 #' + rev.parentId : '首版或独立修订',
      '阅读件 ' + (rev.reading?.name ?? '未选择'),
      '源稿 ' + (rev.source?.name ?? '未附'),
      '附件 ' + (rev.attachments?.map((f) => f.name).join('、') || '无'),
    ].join(' · '),
    confirmText: '确认冻结',
  });
  if (!c.confirmed) return;
  try {
    await freezeRevision(rev.id, rev.version);
    pushToast({ tone: 'success', title: '已冻结为只读送审稿' });
    await loadDetail();
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({ tone: 'danger', title: '冻结被阻止', description: f.message, traceId: f.traceId });
  }
}

function openSubmitRev(rev: ExtendedRevisionItem): void {
  selectedRevisionId.value = rev.id;
  submitRevForm.reviewerId = reviewerCandidates.value[0]?.id ?? 0;
  submitRevForm.note = '';
  submitRevOpen.value = true;
}

async function handleSubmitRev(): Promise<void> {
  const rev = selectedRevision.value;
  if (!rev || !submitRevForm.reviewerId) {
    pushToast({ tone: 'warning', title: '请选择非本人的技术审核人' });
    return;
  }
  try {
    await submitRevisionForReview(rev.id, {
      reviewerId: submitRevForm.reviewerId,
      note: submitRevForm.note.trim() || undefined,
    });
    submitRevOpen.value = false;
    pushToast({ tone: 'success', title: '已提交技术审核' });
    await loadDetail();
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({ tone: 'danger', title: '送审失败', description: f.message, traceId: f.traceId });
  }
}

function openCreateTranslation(rev: ExtendedRevisionItem): void {
  selectedRevisionId.value = rev.id;
  transForm.referenceTaskId = 0;
  transForm.language =
    translationLanguages.value.find((l) => l.code === 'en')?.code ??
    translationLanguages.value[0]?.code ??
    '';
  const proofreaderIds = new Set(assignees.value?.proofread.map((p) => p.id));
  transForm.translatorId =
    translators.value.find((p) => !proofreaderIds.has(p.id))?.id ?? translators.value[0]?.id ?? 0;
  transForm.proofreaderId = proofreaders.value[0]?.id ?? 0;
  transForm.dueAt = '';
  transForm.note = '';
  transOpen.value = true;
}

async function handleCreateTranslation(): Promise<void> {
  if (assigningTranslation.value) return;
  const rev = selectedRevision.value;
  if (!rev || !transForm.language || !transForm.translatorId || !transForm.proofreaderId) {
    pushToast({ tone: 'warning', title: '请完整选择目标语种、翻译人员与校对人' });
    return;
  }
  try {
    const dueIso = parseDateTimeInZone(transForm.dueAt, tenantTz.value);
    if (!dueIso) {
      pushToast({ tone: 'warning', title: '请填写翻译任务的截止时间（按企业时区）' });
      return;
    }
    assigningTranslation.value = true;
    const origin = priorTranslations.value.find((t) => t.id === transForm.referenceTaskId);
    if (transForm.referenceTaskId && !origin) throw new Error('所选参考已变化，请重新选择');
    const result = await createTranslationTask(rev.id, {
      referenceTaskId: origin?.id,
      referenceNumber: origin?.number,
      language: transForm.language,
      translatorId: transForm.translatorId,
      proofreaderId: transForm.proofreaderId,
      dueAt: dueIso,
      note: transForm.note.trim() || undefined,
    });
    transOpen.value = false;
    pushToast({
      tone: 'success',
      title: result.existing ? '已存在该语种任务，保留原指派和稿件' : '已创建翻译与校对任务',
    });
    if (result.existing) {
      await router.push({ path: '/translations', query: { task: result.id } });
      return;
    }
    await loadDetail();
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({
      tone: 'danger',
      title: '创建翻译任务失败',
      description: f.message,
      traceId: f.traceId,
    });
  } finally {
    assigningTranslation.value = false;
  }
}

async function handleAddShare(): Promise<void> {
  if (!shareForm.memberId) {
    pushToast({ tone: 'warning', title: '请选择协作成员' });
    return;
  }
  try {
    await addAssetShare(assetId.value, {
      memberId: shareForm.memberId,
      comment: shareForm.comment,
      edit: shareForm.edit,
      download: shareForm.download,
      expiresAt: parseDateTimeInZone(shareForm.expiresAt, tenantTz.value),
    });
    shareForm.memberId = 0;
    shareForm.comment = false;
    shareForm.edit = false;
    shareForm.download = false;
    shareForm.expiresAt = '';
    pushToast({
      tone: 'success',
      title: '已添加工作区共享',
      description: '工作区共享不会生成正式签收任务。',
    });
    await loadDetail();
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({ tone: 'danger', title: '共享失败', description: f.message, traceId: f.traceId });
  }
}

async function handleRevokeShare(shareId: number): Promise<void> {
  const c = await requestConfirm({
    title: '撤销该成员的工作区共享',
    description: '撤销仅影响工作区协作权限，不影响其通过正式分发批次获得的独立阅读授权。',
    danger: true,
    requireReason: true,
    confirmText: '确认撤销',
  });
  if (!c.confirmed) return;
  try {
    await revokeAssetShare(shareId, c.reason);
    pushToast({ tone: 'success', title: '已撤销工作区共享' });
    await loadDetail();
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({ tone: 'danger', title: '撤销失败', description: f.message, traceId: f.traceId });
  }
}

function workloadSummary(work: AssetWorkload): string {
  return `草稿 ${work.drafts} 份，待审批 ${work.pendingApprovals} 项，未结翻译 ${work.openTranslations} 项，未结批次 ${work.openBatches} 个，未结异议 ${work.openIssues} 项。`;
}

const transitionBusy = ref(false);
async function handleTransfer(): Promise<void> {
  if (transitionBusy.value) return;
  if (!transferForm.ownerId || !transferForm.reason.trim()) {
    pushToast({ tone: 'warning', title: '请选择新责任人并填写移交原因' });
    return;
  }
  transitionBusy.value = true;
  const id = assetId.value;
  const payload = { ownerId: transferForm.ownerId, reason: transferForm.reason.trim() };
  try {
    const work = await fetchAssetWorkload(id);
    if (id !== assetId.value || !transferOpen.value) return;
    const c = await requestConfirm({
      title: '核对移交事项',
      description: workloadSummary(work),
      scopeSummary: `当前有效共享 ${work.activeShares} 项，生效范围 ${work.activeScopes.length} 个。`,
      impactNote: '接手人负责继续处理未结事项。已有审批和签收保留原署名。',
      confirmText: '确认移交',
    });
    if (!c.confirmed || id !== assetId.value || !transferOpen.value) return;
    await transferAsset(id, payload);
    if (id !== assetId.value) return;
    transferOpen.value = false;
    transferForm.reason = '';
    pushToast({
      tone: 'success',
      title: '责任人已移交',
      description: '历史提交人与审批署名保持不变。',
    });
    await loadDetail();
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({ tone: 'danger', title: '移交失败', description: f.message, traceId: f.traceId });
  } finally {
    transitionBusy.value = false;
  }
}

async function handleArchive(): Promise<void> {
  if (transitionBusy.value) return;
  transitionBusy.value = true;
  const id = assetId.value;
  try {
    const work = await fetchAssetWorkload(id);
    if (assetId.value !== id) return;
    if (!work.canArchive) {
      const scopes = work.activeScopes.map((s) => s.device + ' V' + s.number).join('、');
      await requestConfirm({
        title: '暂时无法归档',
        description: work.blockers.join('。'),
        scopeSummary: scopes ? '仍在生效的范围包括 ' + scopes : undefined,
        impactNote: workloadSummary(work),
        confirmText: '知道了',
      });
      return;
    }
    const c = await requestConfirm({
      title: '归档当前资产',
      description: workloadSummary(work),
      scopeSummary: `将收回 ${work.activeShares} 项工作区共享。归档后保留历史文件和审计记录。`,
      danger: true,
      requireReason: true,
      confirmText: '确认归档',
    });
    if (!c.confirmed || assetId.value !== id) return;
    await archiveAsset(id, c.reason);
    if (assetId.value !== id) return;
    pushToast({ tone: 'success', title: '资产已归档' });
    await loadDetail();
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({ tone: 'danger', title: '归档被阻止', description: f.message, traceId: f.traceId });
  } finally {
    transitionBusy.value = false;
  }
}

async function handleRestore(): Promise<void> {
  const c = await requestConfirm({
    title: '恢复已归档资产',
    description: '恢复后转为可编辑状态，不会自动复活历史分发授权。',
    requireReason: true,
    confirmText: '确认恢复',
  });
  if (!c.confirmed) return;
  try {
    await restoreAsset(assetId.value, c.reason);
    pushToast({ tone: 'success', title: '资产已恢复' });
    await loadDetail();
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({ tone: 'danger', title: '恢复失败', description: f.message, traceId: f.traceId });
  }
}

async function openAddToFolder(): Promise<void> {
  folderOpen.value = true;
  try {
    personalFolders.value = await fetchFolders();
    targetFolderId.value = personalFolders.value[0]?.id ?? 0;
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({
      tone: 'danger',
      title: '加载个人文件夹失败',
      description: f.message,
      traceId: f.traceId,
    });
  }
}

async function handleAddToFolder(): Promise<void> {
  if (!targetFolderId.value) {
    pushToast({ tone: 'warning', title: '请选择目标个人文件夹' });
    return;
  }
  try {
    await updateFolderItem(targetFolderId.value, { assetId: assetId.value, remove: false });
    folderOpen.value = false;
    pushToast({ tone: 'success', title: '已加入个人文件夹' });
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({
      tone: 'danger',
      title: '加入文件夹失败',
      description: f.message,
      traceId: f.traceId,
    });
  }
}

watch(assetId, () => {
  void loadDetail();
});

onMounted(() => {
  void ensureGlobalOptions().catch((err) => {
    const f = formatErrorMessage(err);
    pushToast({ tone: 'warning', title: '基础选项加载失败', description: f.message });
  });
  void loadDetail();
});
</script>

<template>
  <div>
    <div class="back-row">
      <button type="button" class="btn btn-ghost btn-sm" @click="backToLibrary">
        <ArrowLeft :size="15" />
        <span>返回资产库</span>
      </button>
    </div>

    <ErrorBanner
      v-if="detailState.phase.value === 'error' && detailState.error.value"
      :title="detailState.error.value.title"
      :code="detailState.error.value.code"
      :message="detailState.error.value.message"
      :trace-id="detailState.error.value.traceId"
      @retry="loadDetail"
    />

    <template v-else-if="detailState.data.value">
      <PageHeader
        :title="detailState.data.value.title"
        :subtitle="`${formatAssetType(detailState.data.value.type)} · 归属 ${detailState.data.value.department} · 责任人 ${detailState.data.value.owner}${detailState.data.value.category ? ` · 分类 ${detailState.data.value.category}` : ''}`"
        :code="detailState.data.value.code"
      >
        <template #actions>
          <StatusBadge
            :label="formatAssetLevel(detailState.data.value.level).label"
            :tone="formatAssetLevel(detailState.data.value.level).tone"
          />
          <StatusBadge
            :label="formatStatusBadge(detailState.data.value.status).label"
            :tone="formatStatusBadge(detailState.data.value.status).tone"
          />
          <button
            v-if="detailState.data.value.canFile"
            type="button"
            class="btn btn-secondary btn-sm"
            @click="openAddToFolder"
          >
            <FolderPlus :size="14" />
            <span>加入文件夹</span>
          </button>
          <button
            v-if="canManage && detailState.data.value.status === 'ACTIVE'"
            type="button"
            class="btn btn-secondary btn-sm"
            @click="openEditAsset"
          >
            <Edit3 :size="14" />
            <span>编辑资料</span>
          </button>
          <button
            v-if="canManage && detailState.data.value.status === 'ACTIVE'"
            type="button"
            class="btn btn-secondary btn-sm"
            @click="transferOpen = true"
          >
            <UserCheck :size="14" />
            <span>移交责任人</span>
          </button>
          <button
            v-if="canManage && detailState.data.value.status === 'ACTIVE'"
            type="button"
            class="btn btn-secondary btn-sm"
            @click="handleArchive"
          >
            <Archive :size="14" />
            <span>归档</span>
          </button>
          <button
            v-if="detailState.data.value.canRestore"
            type="button"
            class="btn btn-secondary btn-sm"
            @click="handleRestore"
          >
            <ArchiveRestore :size="14" />
            <span>恢复</span>
          </button>
          <RouterLink
            v-if="detailState.data.value.canDistribute"
            :to="`/distribution/batches/new?assetId=${detailState.data.value.id}`"
            class="btn btn-secondary btn-sm"
          >
            <Send :size="14" />
            <span>发起分发</span>
          </RouterLink>
          <button
            v-if="canEdit && detailState.data.value.status === 'ACTIVE'"
            type="button"
            class="btn btn-primary btn-sm"
            @click="openNewRevision()"
          >
            <Plus :size="14" />
            <span>新增修订版</span>
          </button>
        </template>
      </PageHeader>

      <div
        v-if="detailState.data.value.summary || detailState.data.value.tags.length"
        class="surface-card meta-summary"
      >
        <div v-if="detailState.data.value.summary">{{ detailState.data.value.summary }}</div>
        <div v-if="detailState.data.value.tags.length" class="tag-row">
          <span v-for="t in detailState.data.value.tags" :key="t" class="tag-chip"># {{ t }}</span>
        </div>
      </div>

      <div class="tab-bar">
        <button
          type="button"
          class="tab-btn"
          :class="{ 'is-active': activeTab === 'revisions' }"
          @click="activeTab = 'revisions'"
        >
          <GitBranch :size="14" />
          <span>版本与语种 ({{ detailState.data.value.revisions.length }})</span>
        </button>
        <button
          type="button"
          class="tab-btn"
          :class="{ 'is-active': activeTab === 'compare' }"
          @click="activeTab = 'compare'"
        >
          <Columns2 :size="14" />
          <span>版本并排比较</span>
        </button>
        <button
          type="button"
          class="tab-btn"
          :class="{ 'is-active': activeTab === 'comments' }"
          @click="activeTab = 'comments'"
        >
          <MessageSquare :size="14" />
          <span>协作批注 ({{ detailState.data.value.comments.length }})</span>
        </button>
        <button
          type="button"
          class="tab-btn"
          :class="{ 'is-active': activeTab === 'shares' }"
          @click="activeTab = 'shares'"
        >
          <Share2 :size="14" />
          <span>工作区共享 ({{ detailState.data.value.shares.length }})</span>
        </button>
        <button
          type="button"
          class="tab-btn"
          :class="{ 'is-active': activeTab === 'events' }"
          @click="activeTab = 'events'"
        >
          <span>操作动态 ({{ detailState.data.value.events.length }})</span>
        </button>
      </div>

      <!-- 1. 版本与语种 Tab -->
      <section v-if="activeTab === 'revisions'" class="rev-layout">
        <EmptyState
          v-if="detailState.data.value.revisions.length === 0"
          class="surface-card full-span"
          title="尚未创建修订版"
          description="点击“新增修订版”上传源稿与阅读件，指定适用设备后即可冻结送审。"
          :action-label="canEdit ? '新增修订版' : undefined"
          @action="openNewRevision()"
        />

        <template v-else>
          <!-- 各版本 × 语种就绪矩阵与待办快捷入口 -->
          <div class="surface-card matrix-card full-span">
            <div class="matrix-head">
              <div>
                <h3 class="matrix-title">版本 × 语种就绪矩阵</h3>
                <p class="muted" style="margin: 2px 0 0">
                  按修订版与启用语种直观查看源稿审核与各语种校对进度，点击译本可直达翻译工作台。
                </p>
              </div>
              <div class="matrix-links">
                <RouterLink to="/approvals" class="btn btn-secondary btn-sm">审批待办</RouterLink>
                <RouterLink to="/translations" class="btn btn-secondary btn-sm"
                  >翻译工作台</RouterLink
                >
              </div>
            </div>
            <div class="matrix-scroll">
              <table class="matrix-table">
                <thead>
                  <tr>
                    <th>修订版</th>
                    <th>适用与生效范围</th>
                    <th>源稿状态</th>
                    <th v-for="lang in matrixLanguages" :key="lang">
                      {{ formatLanguageLabel(lang) }} ({{ lang }})
                    </th>
                  </tr>
                </thead>
                <tbody>
                  <tr
                    v-for="rev in detailState.data.value.revisions"
                    :key="rev.id"
                    :class="{ 'is-selected': selectedRevision?.id === rev.id }"
                    @click="selectedRevisionId = rev.id"
                  >
                    <td class="mono">
                      <strong>{{ rev.number ? `V${rev.number}` : `草稿 #${rev.id}` }}</strong>
                    </td>
                    <td>
                      <div>{{ rev.general ? '通用' : rev.devices.join('、') || '—' }}</div>
                      <StatusBadge
                        v-if="getScopeStatus(rev)"
                        :label="getScopeStatus(rev)!.label"
                        :tone="getScopeStatus(rev)!.tone"
                        :show-icon="false"
                      />
                    </td>
                    <td>
                      <div class="badge-stack">
                        <StatusBadge
                          :label="formatStatusBadge(rev.status).label"
                          :tone="formatStatusBadge(rev.status).tone"
                          :show-icon="false"
                        />
                        <StatusBadge
                          v-if="rev.disabled"
                          label="文件已停用"
                          tone="danger"
                          :show-icon="false"
                        />
                      </div>
                    </td>
                    <td v-for="lang in matrixLanguages" :key="lang">
                      <template v-if="rev.language === lang">
                        <StatusBadge
                          :label="`源稿 · ${formatStatusBadge(rev.status).label}`"
                          :tone="formatStatusBadge(rev.status).tone"
                          :show-icon="false"
                        />
                      </template>
                      <template v-else-if="rev.translations.find((tr) => tr.language === lang)">
                        <RouterLink
                          :to="`/translations?task=${rev.translations.find((tr) => tr.language === lang)!.id}`"
                          class="matrix-cell-link"
                          @click.stop
                        >
                          <StatusBadge
                            :label="`${formatStatusBadge(rev.translations.find((tr) => tr.language === lang)!.status).label} #${rev.translations.find((tr) => tr.language === lang)!.number}`"
                            :tone="
                              formatStatusBadge(
                                rev.translations.find((tr) => tr.language === lang)!.status,
                              ).tone
                            "
                            :show-icon="false"
                          />
                        </RouterLink>
                      </template>
                      <span v-else class="muted">未分派</span>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
          </div>

          <aside class="surface-card rev-list-pane">
            <div class="pane-head">修订版本历史</div>
            <ul class="rev-list">
              <li v-for="rev in detailState.data.value.revisions" :key="rev.id">
                <button
                  type="button"
                  class="rev-item"
                  :class="{ 'is-active': selectedRevision?.id === rev.id }"
                  @click="selectedRevisionId = rev.id"
                >
                  <div class="rev-top">
                    <strong class="mono">{{
                      rev.number ? `V${rev.number}` : `草稿 #${rev.id}`
                    }}</strong>
                    <StatusBadge
                      :label="formatStatusBadge(rev.status).label"
                      :tone="formatStatusBadge(rev.status).tone"
                      :show-icon="false"
                    />
                  </div>
                  <div class="rev-sub">
                    {{ rev.general ? '通用资料' : rev.devices.join('、') || '未选设备' }} ·
                    {{ formatLanguageLabel(rev.language) }}
                  </div>
                  <div v-if="rev.disabled || getScopeStatus(rev)" class="rev-badges">
                    <StatusBadge
                      v-if="rev.disabled"
                      label="已停用"
                      tone="danger"
                      :show-icon="false"
                    />
                    <StatusBadge
                      v-if="getScopeStatus(rev)"
                      :label="getScopeStatus(rev)!.label"
                      :tone="getScopeStatus(rev)!.tone"
                      :show-icon="false"
                    />
                  </div>
                </button>
              </li>
            </ul>
          </aside>

          <div v-if="selectedRevision" class="surface-card rev-detail-pane">
            <div class="detail-head">
              <div>
                <h2 class="rev-heading">
                  {{
                    selectedRevision.number
                      ? `修订版 V${selectedRevision.number}`
                      : `修订草稿 #${selectedRevision.id}`
                  }}
                  <StatusBadge
                    :label="formatStatusBadge(selectedRevision.status).label"
                    :tone="formatStatusBadge(selectedRevision.status).tone"
                  />
                  <StatusBadge
                    v-if="selectedRevision.disabled"
                    label="阅读件已停用"
                    tone="danger"
                  />
                  <StatusBadge
                    v-if="getScopeStatus(selectedRevision)"
                    :label="getScopeStatus(selectedRevision)!.label"
                    :tone="getScopeStatus(selectedRevision)!.tone"
                    :show-icon="false"
                  />
                </h2>
                <p class="muted">
                  适用范围：{{
                    selectedRevision.general ? '通用' : selectedRevision.devices.join('、')
                  }}
                  · 源语种：{{ formatLanguageLabel(selectedRevision.language) }}
                  <template v-if="selectedRevision.parentId">
                    · 源于修订 #{{ selectedRevision.parentId }}</template
                  >
                  · 创建于 {{ formatDateTime(selectedRevision.createdAt, user?.timezone) }}
                </p>
              </div>
              <div class="detail-ops">
                <button
                  v-if="selectedRevision.status === 'DRAFT' && canEdit"
                  type="button"
                  class="btn btn-secondary btn-sm"
                  @click="openEditDraftRevision(selectedRevision)"
                >
                  <Edit3 :size="14" />
                  <span>编辑草稿 / 换文件</span>
                </button>
                <button
                  v-if="
                    canEdit && selectedRevision.number && detailState.data.value.status === 'ACTIVE'
                  "
                  type="button"
                  class="btn btn-secondary btn-sm"
                  @click="openNewRevision(selectedRevision)"
                >
                  <Copy :size="14" />
                  <span>复制为新草稿</span>
                </button>
                <button
                  v-if="selectedRevision.status === 'DRAFT' && canManage"
                  type="button"
                  class="btn btn-primary btn-sm"
                  :disabled="unresolvedRequiredComments > 0"
                  :title="
                    unresolvedRequiredComments > 0
                      ? `尚有 ${unresolvedRequiredComments} 条必改意见未解决，请先处理`
                      : ''
                  "
                  @click="handleFreeze(selectedRevision)"
                >
                  <Lock :size="14" />
                  <span>冻结送审稿</span>
                </button>
                <button
                  v-if="selectedRevision.status === 'FROZEN' && detailState.data.value.canSubmit"
                  type="button"
                  class="btn btn-primary btn-sm"
                  @click="openSubmitRev(selectedRevision)"
                >
                  <Send :size="14" />
                  <span>提交技术审核</span>
                </button>
                <button
                  v-if="selectedRevision.status === 'APPROVED' && canManage"
                  type="button"
                  class="btn btn-secondary btn-sm"
                  @click="openCreateTranslation(selectedRevision)"
                >
                  <Languages :size="14" />
                  <span>新建语种翻译任务</span>
                </button>
                <button
                  v-if="
                    canManage &&
                    selectedRevision.status === 'APPROVED' &&
                    (selectedRevision.activeDevices?.length ?? 0) > 0
                  "
                  type="button"
                  class="btn btn-secondary btn-sm"
                  @click="openRetireRevision(selectedRevision)"
                >
                  <PowerOff :size="14" />
                  <span>办理退役</span>
                </button>
              </div>
            </div>

            <div v-if="selectedRevision.disabled" class="danger-strip" role="alert">
              当前源修订阅读件已停用，所有既有正式访问入口均已失效；如需恢复分发请基于本版复制为新草稿上传修正后的文件重新送审。
            </div>

            <div v-if="getScopeStatus(selectedRevision)" class="scope-strip">
              <div>
                <strong>当前生效范围：</strong>
                <span>{{
                  getScopeStatus(selectedRevision)!.activeNames.join('、') || '暂无'
                }}</span>
              </div>
              <div
                v-if="getScopeStatus(selectedRevision)!.retiredNames.length > 0"
                class="muted"
                style="margin-top: 4px"
              >
                已退役范围：{{ getScopeStatus(selectedRevision)!.retiredNames.join('、') }}
              </div>
            </div>

            <div
              v-if="selectedRevision.status === 'DRAFT' && unresolvedRequiredComments > 0"
              class="warn-strip"
            >
              当前草稿存在
              <strong>{{ unresolvedRequiredComments }}</strong>
              条未解决的“必改”批注，解决前无法冻结。
            </div>
            <div v-if="selectedRevision.status === 'RETURNED'" class="warn-strip">
              该修订版已退回，冻结内容不可原位覆盖。请点击“复制为新草稿”修改后重新冻结送审，或前往
              <RouterLink to="/approvals" class="accent-txt">统一审批中心</RouterLink>
              查看历史退回意见。
            </div>

            <div class="note-box">
              <div>
                <strong>变更摘要：</strong>{{ selectedRevision.changeNote || '未填写变更摘要' }}
              </div>
              <div
                v-if="selectedRevision.startsAt || selectedRevision.endsAt"
                class="muted mono"
                style="margin-top: 4px"
              >
                生效窗口：{{ formatDateTime(selectedRevision.startsAt, user?.timezone) }} 至
                {{ formatDateTime(selectedRevision.endsAt, user?.timezone) }}
              </div>
            </div>

            <div class="files-grid">
              <div class="file-card">
                <div class="file-role">主阅读件（受控在线阅读与正式签收）</div>
                <div v-if="selectedRevision.reading" class="file-row">
                  <div>
                    <strong>{{ selectedRevision.reading.name }}</strong>
                    <div class="muted mono">
                      {{ formatFileSize(selectedRevision.reading.size) }}
                    </div>
                  </div>
                  <div class="file-btns">
                    <button
                      type="button"
                      class="btn btn-secondary btn-sm"
                      @click="
                        previewFile = {
                          file: selectedRevision.reading,
                          src: getFileContentUrl(selectedRevision.reading.id, {
                            revisionId: selectedRevision.id,
                            purpose: 'READ',
                          }),
                        }
                      "
                    >
                      <Eye :size="14" />
                      <span>预览</span>
                    </button>
                    <a
                      v-if="canDownload"
                      :href="
                        getFileContentUrl(selectedRevision.reading.id, {
                          revisionId: selectedRevision.id,
                          purpose: 'READ',
                          download: true,
                        })
                      "
                      class="btn btn-ghost btn-sm"
                      download
                    >
                      <Download :size="14" />
                    </a>
                    <button
                      v-if="
                        canManage &&
                        selectedRevision.status === 'APPROVED' &&
                        !selectedRevision.disabled
                      "
                      type="button"
                      class="btn btn-ghost btn-sm danger-btn"
                      @click="openDisableMainReading(selectedRevision)"
                    >
                      <Ban :size="13" />
                      <span>停用错误文件</span>
                    </button>
                  </div>
                </div>
                <div v-else class="muted">尚未绑定阅读件</div>
              </div>

              <div class="file-card">
                <div class="file-role">工作源稿（仅授权工作区人员访问）</div>
                <div v-if="selectedRevision.source" class="file-row">
                  <div>
                    <strong>{{ selectedRevision.source.name }}</strong>
                    <div class="muted mono">{{ formatFileSize(selectedRevision.source.size) }}</div>
                  </div>
                  <div class="file-btns">
                    <a
                      v-if="canDownload"
                      :href="
                        getFileContentUrl(selectedRevision.source.id, {
                          revisionId: selectedRevision.id,
                          purpose: 'SOURCE',
                          download: true,
                        })
                      "
                      class="btn btn-secondary btn-sm"
                      download
                    >
                      <Download :size="14" />
                      <span>下载源稿</span>
                    </a>
                    <span v-else class="muted">当前账号禁止下载源稿</span>
                  </div>
                </div>
                <div v-else class="muted">
                  {{ canDownload ? '未单独上传源稿' : '没有可查看的工作源稿' }}
                </div>
              </div>
              <section
                v-if="selectedRevision.attachments?.length"
                class="file-card attachments"
                aria-label="工作附件"
              >
                <div class="file-role">
                  工作附件 · {{ selectedRevision.attachments.length }} 份，仅供工作区使用
                </div>
                <div v-for="file in selectedRevision.attachments" :key="file.id" class="file-row">
                  <div>
                    <strong>{{ file.name }}</strong>
                    <div class="muted mono">
                      {{ formatFileSize(file.size) }} · {{ file.sha256.slice(0, 12) }}
                    </div>
                  </div>
                  <div class="file-btns">
                    <button
                      v-if="file.previewable"
                      class="btn btn-secondary btn-sm"
                      type="button"
                      @click="
                        previewFile = {
                          file,
                          src: getFileContentUrl(file.id, {
                            revisionId: selectedRevision.id,
                            purpose: 'ATTACHMENT',
                          }),
                        }
                      "
                    >
                      <Eye :size="14" />预览
                    </button>
                    <a
                      v-if="canDownload"
                      class="btn btn-secondary btn-sm"
                      download
                      :href="
                        getFileContentUrl(file.id, {
                          revisionId: selectedRevision.id,
                          purpose: 'ATTACHMENT',
                          download: true,
                        })
                      "
                    >
                      <Download :size="14" />下载附件
                    </a>
                    <span class="muted" v-if="!file.previewable && !canDownload"
                      >仅可核对文件信息</span
                    >
                  </div>
                </div>
              </section>
            </div>

            <h3 class="sub-sec-title">本源修订下的多语种译本</h3>
            <div v-if="selectedRevision.translations.length === 0" class="muted">
              当前源版暂无翻译任务。源稿通过技术审核后，可按需分派英文、日文等翻译与校对任务。
            </div>
            <div v-else class="trans-grid">
              <div v-for="t in selectedRevision.translations" :key="t.id" class="trans-card">
                <div class="trans-top">
                  <strong>{{ formatLanguageLabel(t.language) }} · 第 {{ t.number }} 稿</strong>
                  <StatusBadge
                    :label="formatStatusBadge(t.status).label"
                    :tone="formatStatusBadge(t.status).tone"
                  />
                </div>
                <div class="muted">译者：{{ t.translator }} · 校对：{{ t.proofreader }}</div>
                <div v-if="t.dueAt" class="muted mono">
                  截止：{{ formatDateTime(t.dueAt, user?.timezone) }}
                </div>
                <div class="trans-file">
                  <span class="muted">{{ t.reading ? t.reading.name : '尚未提交译本阅读件' }}</span>
                  <div class="file-btns">
                    <RouterLink :to="`/translations?task=${t.id}`" class="btn btn-ghost btn-sm">
                      工作台
                    </RouterLink>
                    <button
                      v-if="t.reading"
                      type="button"
                      class="btn btn-ghost btn-sm"
                      @click="
                        previewFile = {
                          file: t.reading,
                          src: getFileContentUrl(t.reading.id, {
                            revisionId: selectedRevision.id,
                            purpose: 'TRANSLATION',
                          }),
                        }
                      "
                    >
                      预览
                    </button>
                    <button
                      v-if="canManage && t.status === 'APPROVED' && t.reading"
                      type="button"
                      class="btn btn-ghost btn-sm danger-btn"
                      @click="openDisableTranslation(selectedRevision, t)"
                    >
                      <Ban :size="13" />
                      <span>停用</span>
                    </button>
                  </div>
                </div>
              </div>
            </div>
          </div>
        </template>
      </section>

      <!-- 2. A08-03 两个版本并排比较 Tab -->
      <section v-else-if="activeTab === 'compare'" class="surface-card pad-20">
        <EmptyState
          v-if="detailState.data.value.revisions.length < 2"
          title="需要至少两个修订版才可并排比较"
          description="请先基于现有版本复制或新建第二个修订版，再在此对照属性、文件与在线正文。"
          :action-label="canEdit ? '基于当前版新建修订' : undefined"
          @action="openNewRevision()"
        />

        <div v-else class="compare-stack">
          <div class="compare-picker">
            <div>
              <label class="field-label" for="cmp-left">基准版本（左）</label>
              <select id="cmp-left" v-model.number="compareLeftId" class="field-select">
                <option v-for="r in detailState.data.value.revisions" :key="r.id" :value="r.id">
                  {{ r.number ? `V${r.number}` : `草稿 #${r.id}` }} ·
                  {{ formatStatusBadge(r.status).label }} · {{ formatLanguageLabel(r.language) }}
                </option>
              </select>
            </div>
            <div>
              <label class="field-label" for="cmp-right">对照版本（右）</label>
              <select id="cmp-right" v-model.number="compareRightId" class="field-select">
                <option v-for="r in detailState.data.value.revisions" :key="r.id" :value="r.id">
                  {{ r.number ? `V${r.number}` : `草稿 #${r.id}` }} ·
                  {{ formatStatusBadge(r.status).label }} · {{ formatLanguageLabel(r.language) }}
                </option>
              </select>
            </div>
            <div style="display: flex; align-items: flex-end">
              <button
                type="button"
                class="btn btn-secondary"
                @click="showComparePreview = !showComparePreview"
              >
                <Eye :size="15" />
                <span>{{ showComparePreview ? '收起并排正文预览' : '展开并排正文预览' }}</span>
              </button>
            </div>
          </div>

          <div v-if="compareLeft && compareRight" class="table-scroll">
            <table class="diff-table">
              <thead>
                <tr>
                  <th style="width: 130px">对比维度</th>
                  <th>
                    左：{{
                      compareLeft.number ? `V${compareLeft.number}` : `草稿 #${compareLeft.id}`
                    }}
                  </th>
                  <th>
                    右：{{
                      compareRight.number ? `V${compareRight.number}` : `草稿 #${compareRight.id}`
                    }}
                  </th>
                </tr>
              </thead>
              <tbody>
                <tr :class="{ 'is-diff': compareLeft.status !== compareRight.status }">
                  <td class="diff-k">修订状态</td>
                  <td>
                    <StatusBadge
                      :label="formatStatusBadge(compareLeft.status).label"
                      :tone="formatStatusBadge(compareLeft.status).tone"
                    />
                  </td>
                  <td>
                    <StatusBadge
                      :label="formatStatusBadge(compareRight.status).label"
                      :tone="formatStatusBadge(compareRight.status).tone"
                    />
                  </td>
                </tr>
                <tr :class="{ 'is-diff': compareLeft.language !== compareRight.language }">
                  <td class="diff-k">源语种</td>
                  <td>{{ formatLanguageLabel(compareLeft.language) }}</td>
                  <td>{{ formatLanguageLabel(compareRight.language) }}</td>
                </tr>
                <tr
                  :class="{
                    'is-diff':
                      compareLeft.devices.join(',') !== compareRight.devices.join(',') ||
                      compareLeft.general !== compareRight.general,
                  }"
                >
                  <td class="diff-k">适用范围</td>
                  <td>
                    {{
                      compareLeft.general ? '通用资料' : compareLeft.devices.join('、') || '未指定'
                    }}
                  </td>
                  <td>
                    {{
                      compareRight.general
                        ? '通用资料'
                        : compareRight.devices.join('、') || '未指定'
                    }}
                  </td>
                </tr>
                <tr
                  :class="{
                    'is-diff': (compareLeft.changeNote || '') !== (compareRight.changeNote || ''),
                  }"
                >
                  <td class="diff-k">变更摘要</td>
                  <td>{{ compareLeft.changeNote || '—' }}</td>
                  <td>{{ compareRight.changeNote || '—' }}</td>
                </tr>
                <tr
                  :class="{
                    'is-diff':
                      compareLeft.startsAt !== compareRight.startsAt ||
                      compareLeft.endsAt !== compareRight.endsAt,
                  }"
                >
                  <td class="diff-k">生效窗口</td>
                  <td class="mono">
                    {{ formatDateTime(compareLeft.startsAt, user?.timezone) }} ~
                    {{ formatDateTime(compareLeft.endsAt, user?.timezone) }}
                  </td>
                  <td class="mono">
                    {{ formatDateTime(compareRight.startsAt, user?.timezone) }} ~
                    {{ formatDateTime(compareRight.endsAt, user?.timezone) }}
                  </td>
                </tr>
                <tr
                  :class="{
                    'is-diff': compareLeft.reading?.sha256 !== compareRight.reading?.sha256,
                  }"
                >
                  <td class="diff-k">主阅读件</td>
                  <td>
                    <template v-if="compareLeft.reading">
                      <strong>{{ compareLeft.reading.name }}</strong>
                      <div class="muted mono">{{ formatFileSize(compareLeft.reading.size) }}</div>
                    </template>
                    <span v-else class="muted">无</span>
                  </td>
                  <td>
                    <template v-if="compareRight.reading">
                      <strong>{{ compareRight.reading.name }}</strong>
                      <div class="muted mono">{{ formatFileSize(compareRight.reading.size) }}</div>
                    </template>
                    <span v-else class="muted">无</span>
                  </td>
                </tr>
                <tr
                  :class="{ 'is-diff': compareLeft.source?.sha256 !== compareRight.source?.sha256 }"
                >
                  <td class="diff-k">工作源稿</td>
                  <td>
                    <template v-if="compareLeft.source">
                      {{ compareLeft.source.name }} ({{ formatFileSize(compareLeft.source.size) }})
                    </template>
                    <span v-else class="muted">无</span>
                  </td>
                  <td>
                    <template v-if="compareRight.source">
                      {{ compareRight.source.name }} ({{
                        formatFileSize(compareRight.source.size)
                      }})
                    </template>
                    <span v-else class="muted">无</span>
                  </td>
                </tr>
                <tr
                  v-if="compareLeft.attachments?.length || compareRight.attachments?.length"
                  :class="{
                    'is-diff':
                      attachmentList(compareLeft.attachments) !==
                      attachmentList(compareRight.attachments),
                  }"
                >
                  <td class="diff-k">工作附件</td>
                  <td>{{ attachmentList(compareLeft.attachments) || '无' }}</td>
                  <td>{{ attachmentList(compareRight.attachments) || '无' }}</td>
                </tr>
                <tr
                  :class="{
                    'is-diff': compareLeft.translations.length !== compareRight.translations.length,
                  }"
                >
                  <td class="diff-k">关联译本数</td>
                  <td>{{ compareLeft.translations.length }} 个语种任务</td>
                  <td>{{ compareRight.translations.length }} 个语种任务</td>
                </tr>
              </tbody>
            </table>
          </div>

          <div v-if="showComparePreview && compareLeft && compareRight" class="side-preview-grid">
            <div class="preview-col">
              <div class="muted" style="margin-bottom: 6px">
                左侧预览：{{
                  compareLeft.number ? `V${compareLeft.number}` : `草稿 #${compareLeft.id}`
                }}
                {{ compareLeft.reading ? `· ${compareLeft.reading.name}` : '' }}
              </div>
              <FilePreviewPane
                v-if="compareLeft.reading"
                :src="
                  getFileContentUrl(compareLeft.reading.id, {
                    revisionId: compareLeft.id,
                    purpose: 'READ',
                  })
                "
                :mime="compareLeft.reading.mime"
                :file-name="compareLeft.reading.name"
                :previewable="compareLeft.reading.previewable"
              />
              <div v-else class="muted">该版本未绑定可预览阅读件</div>
            </div>
            <div class="preview-col">
              <div class="muted" style="margin-bottom: 6px">
                右侧预览：{{
                  compareRight.number ? `V${compareRight.number}` : `草稿 #${compareRight.id}`
                }}
                {{ compareRight.reading ? `· ${compareRight.reading.name}` : '' }}
              </div>
              <FilePreviewPane
                v-if="compareRight.reading"
                :src="
                  getFileContentUrl(compareRight.reading.id, {
                    revisionId: compareRight.id,
                    purpose: 'READ',
                  })
                "
                :mime="compareRight.reading.mime"
                :file-name="compareRight.reading.name"
                :previewable="compareRight.reading.previewable"
              />
              <div v-else class="muted">该版本未绑定可预览阅读件</div>
            </div>
          </div>
        </div>
      </section>

      <!-- 3. 协作批注 Tab（支持回复、定位联动预览、必改权限与解决时间） -->
      <AssetCommentsPanel
        v-else-if="activeTab === 'comments'"
        :asset-id="assetId"
        :revisions="detailState.data.value.revisions"
        :selected-revision="selectedRevision"
        :comments="detailState.data.value.comments"
        :can-manage="canManage"
        :can-comment="canComment"
        :current-user-id="user?.id ?? 0"
        :timezone="user?.timezone"
        @changed="loadDetail"
        @preview-revision="previewRevisionById"
      />

      <!-- 4. 工作区共享 Tab -->
      <section v-else-if="activeTab === 'shares'" class="surface-card pad-20">
        <div v-if="detailState.data.value.canShare && options" class="share-bar">
          <select v-model.number="shareForm.memberId" class="field-select" style="width: 220px">
            <option :value="0" disabled>选择范围内协作成员</option>
            <option v-for="p in shareCandidates" :key="p.id" :value="p.id">
              {{ p.name }}（{{ p.employeeNo }}）
            </option>
          </select>
          <label class="inline-check"
            ><input v-model="shareForm.comment" type="checkbox" />批注</label
          >
          <label class="inline-check"
            ><input v-model="shareForm.edit" type="checkbox" />提草稿</label
          >
          <label class="inline-check"
            ><input v-model="shareForm.download" type="checkbox" />下载源稿</label
          >
          <input
            v-model="shareForm.expiresAt"
            type="datetime-local"
            class="field-input"
            style="width: 190px"
            aria-label="共享截止时间"
          />
          <button type="button" class="btn btn-primary btn-sm" @click="handleAddShare">
            添加工作区共享
          </button>
        </div>
        <p class="muted" style="margin: 0 0 14px">
          工作区共享与正式分发严格独立：共享仅用于协同编辑与批注，不会生成员工签收待办。
        </p>

        <EmptyState
          v-if="detailState.data.value.shares.length === 0"
          title="暂无工作区协作者"
          description="仅责任人可见或按角色范围访问。"
        />
        <ul v-else class="share-list">
          <li v-for="s in detailState.data.value.shares" :key="s.id" class="share-row">
            <div>
              <strong>{{ s.name }}</strong>
              <span class="muted" style="margin-left: 10px">
                查看工作件
                <template v-if="s.comment"> · 批注</template>
                <template v-if="s.edit"> · 提草稿</template>
                <template v-if="s.download"> · 下载源稿</template>
                <template v-if="s.expiresAt">
                  · 截止 {{ formatDateTime(s.expiresAt, user?.timezone) }}
                </template>
              </span>
            </div>
            <button
              v-if="detailState.data.value.canShare"
              type="button"
              class="btn btn-ghost btn-sm"
              @click="handleRevokeShare(s.id)"
            >
              <Trash2 :size="14" />
              <span>撤销</span>
            </button>
          </li>
        </ul>
      </section>

      <!-- 5. 操作动态 Tab -->
      <section v-else class="surface-card pad-20">
        <EmptyState v-if="detailState.data.value.events.length === 0" title="暂无操作动态" />
        <ul v-else class="share-list">
          <li v-for="ev in detailState.data.value.events" :key="ev.id" class="share-row">
            <div>
              <strong>{{ ev.actor }}</strong> · <span class="accent-txt">{{ ev.action }}</span> ·
              <span>{{ ev.detail }}</span>
              <span v-if="ev.reason" class="muted">（原因：{{ ev.reason }}）</span>
            </div>
            <span class="mono muted">{{ formatDateTime(ev.createdAt, user?.timezone) }}</span>
          </li>
        </ul>
      </section>
    </template>

    <!-- 受控文件预览抽屉 -->
    <SlideDrawer
      :open="previewFile !== null"
      :title="previewFile?.file.name || '文件预览'"
      subtitle="按当前修订版与业务用途实时鉴权"
      width="760px"
      @close="previewFile = null"
    >
      <FilePreviewPane
        v-if="previewFile"
        :src="previewFile.src"
        :mime="previewFile.file.mime"
        :file-name="previewFile.file.name"
        :previewable="previewFile.file.previewable"
      />
    </SlideDrawer>

    <!-- 编辑资产资料抽屉 -->
    <SlideDrawer
      :open="editAssetOpen"
      title="编辑资产基本资料"
      subtitle="资产编号保存后不可修改；变更文件、适用范围或语种请走修订流程"
      width="500px"
      @close="editAssetOpen = false"
    >
      <div class="form-stack">
        <ConflictReview
          v-if="conflict === 'asset' && detailState.data.value"
          :fields="assetChanges"
          :before="assetForm.version"
          :after="detailState.data.value.version"
          :locked="!canManage"
          @reload="resolveConflict"
        />
        <div>
          <label class="field-label" for="ea-title">
            资产标题 <span class="field-required">*</span>
          </label>
          <input id="ea-title" v-model="assetForm.title" class="field-input" />
        </div>
        <div class="two-cols">
          <div>
            <label class="field-label" for="ea-type">资产类型</label>
            <select id="ea-type" v-model="assetForm.type" class="field-select">
              <option value="MANUAL">技术手册</option>
              <option value="POLICY">规范制度</option>
              <option value="IMAGE">图片素材</option>
              <option value="VIDEO">培训视频</option>
              <option value="OTHER">其他资料</option>
            </select>
          </div>
          <div>
            <label class="field-label" for="ea-level">密级</label>
            <select id="ea-level" v-model="assetForm.level" class="field-select">
              <option value="RESTRICTED">受限</option>
              <option value="INTERNAL">内部</option>
            </select>
          </div>
        </div>
        <div v-if="options" class="two-cols">
          <div>
            <label class="field-label" for="ea-cat">主分类</label>
            <select id="ea-cat" v-model="assetForm.categoryId" class="field-select">
              <option :value="null">未指定</option>
              <option
                v-for="c in options.categories.filter((x) => x.active)"
                :key="c.id"
                :value="c.id"
              >
                {{ c.name }}
              </option>
            </select>
          </div>
          <div>
            <label class="field-label" for="ea-dept">归属部门</label>
            <select id="ea-dept" v-model="assetForm.departmentId" class="field-select">
              <option
                v-for="d in options.departments.filter((x) => x.active)"
                :key="d.id"
                :value="d.id"
              >
                {{ d.name }}
              </option>
            </select>
          </div>
        </div>
        <div>
          <label class="field-label" for="ea-tags">标签（逗号分隔）</label>
          <input id="ea-tags" v-model="assetForm.tagsText" class="field-input" />
        </div>
        <div>
          <label class="field-label" for="ea-sum">业务说明</label>
          <textarea id="ea-sum" v-model="assetForm.summary" class="field-textarea" />
        </div>
      </div>
      <template #footer>
        <button type="button" class="btn btn-secondary" @click="editAssetOpen = false">取消</button>
        <button
          type="button"
          class="btn btn-primary"
          :disabled="editAssetSaving || conflict === 'asset'"
          @click="handleSaveAssetMeta"
        >
          {{ editAssetSaving ? '保存中…' : '保存修改' }}
        </button>
      </template>
    </SlideDrawer>

    <!-- 新增/编辑修订抽屉 -->
    <SlideDrawer
      :open="revDrawerOpen"
      :title="editingRevision ? `编辑修订草稿 #${editingRevision.id}` : '新增修订版'"
      subtitle="员工只收到获批的主阅读件。源稿和附件保留在工作区。"
      width="560px"
      @close="revDrawerOpen = false"
    >
      <div class="form-stack">
        <ConflictReview
          v-if="conflict === 'revision' && editingRevision && latestDraft"
          :fields="revisionChanges"
          :before="editingRevision.version"
          :after="latestDraft.version"
          :locked="latestDraft.status !== 'DRAFT' || !canEdit"
          @reload="resolveConflict"
        />
        <div class="two-cols">
          <div>
            <label class="field-label" for="r-lang">源语种</label>
            <select id="r-lang" v-model="revForm.language" class="field-select">
              <option value="zh">简体中文 (zh)</option>
              <option value="en">英语 (en)</option>
              <option value="ja">日语 (ja)</option>
            </select>
          </div>
          <div style="display: flex; align-items: flex-end; padding-bottom: 6px">
            <label class="inline-check">
              <input v-model="revForm.general" type="checkbox" />
              <span>通用资料（不绑定设备）</span>
            </label>
          </div>
        </div>

        <div v-if="!revForm.general && options">
          <span class="field-label">适用设备变型 <span class="field-required">*</span></span>
          <div class="pill-picks">
            <label
              v-for="d in options.devices.filter((x) => x.active)"
              :key="d.id"
              class="pick-pill"
            >
              <input
                type="checkbox"
                :checked="revForm.deviceIds.includes(d.id)"
                @change="toggleDevice(d.id)"
              />
              <span>{{ d.name }}</span>
            </label>
          </div>
        </div>

        <div class="two-cols">
          <div>
            <label class="field-label" for="r-start">拟生效时间（冻结前必填）</label>
            <input
              id="r-start"
              v-model="revForm.startsAt"
              type="datetime-local"
              class="field-input"
            />
          </div>
          <div>
            <label class="field-label" for="r-end">拟失效时间（可选）</label>
            <input id="r-end" v-model="revForm.endsAt" type="datetime-local" class="field-input" />
          </div>
        </div>

        <div>
          <label class="field-label" for="r-note">
            变更摘要 <span class="field-required">*</span>
          </label>
          <textarea
            id="r-note"
            v-model="revForm.changeNote"
            class="field-textarea"
            placeholder="说明本修订相较旧版改动要点及替代范围"
          />
        </div>

        <div class="upload-box">
          <span class="field-label">主阅读件（PDF / PNG / JPEG / MP4）</span>
          <FilePicker
            v-model="revForm.readingFile"
            label="选择并上传阅读件"
            reading
            :disabled="revSaving"
            @busy="uploadingReading = $event"
          />
        </div>

        <div class="upload-box">
          <span class="field-label">工作源稿（可选，如 DOCX/XLSX/PPTX 或原稿 PDF）</span>
          <FilePicker
            v-model="revForm.sourceFile"
            label="选择并上传源稿"
            :reading="false"
            :disabled="revSaving"
            @busy="uploadingSource = $event"
          />
          <p v-if="!canDownload && editingRevision" class="field-hint">
            你无权下载源稿。留空会保留已有源稿。
          </p>
        </div>
        <section v-if="canDownload" class="upload-box attachments" aria-label="编辑工作附件">
          <span class="field-label">工作附件（可选，{{ revForm.attachments.length }} / 20）</span>
          <div class="file-row" v-for="(file, index) in revForm.attachments" :key="file.id">
            <div>
              {{ file.name }} <small class="muted">{{ formatFileSize(file.size) }}</small>
            </div>
            <button
              class="btn btn-ghost btn-sm"
              type="button"
              :disabled="revSaving"
              :aria-label="'移除附件 ' + file.name"
              @click="revForm.attachments.splice(index, 1)"
            >
              移除
            </button>
          </div>
          <FilePicker
            v-if="revForm.attachments.length < 20"
            v-model="attachmentChoice"
            label="添加工作附件"
            :reading="false"
            :disabled="revSaving"
            @chosen="attachFile"
            @busy="uploadingAttachment = $event"
          />
        </section>
      </div>
      <template #footer>
        <button type="button" class="btn btn-secondary" @click="revDrawerOpen = false">取消</button>
        <button
          type="button"
          class="btn btn-primary"
          :disabled="
            revSaving ||
            uploadingReading ||
            uploadingSource ||
            uploadingAttachment ||
            conflict === 'revision'
          "
          @click="handleSaveRevision"
        >
          {{ revSaving ? '保存中…' : editingRevision ? '保存草稿变更' : '创建修订草稿' }}
        </button>
      </template>
    </SlideDrawer>

    <!-- 提交技术审核抽屉 -->
    <SlideDrawer
      :open="submitRevOpen"
      title="提交源稿技术审核"
      width="420px"
      @close="submitRevOpen = false"
    >
      <div class="form-stack">
        <div>
          <label class="field-label" for="sr-rev">
            技术审核人 <span class="field-required">*</span>
          </label>
          <select id="sr-rev" v-model.number="submitRevForm.reviewerId" class="field-select">
            <option :value="0" disabled>请选择非本人的技术审核人</option>
            <option v-for="p in reviewerCandidates" :key="p.id" :value="p.id">
              {{ p.name }}（{{ p.employeeNo }}）
            </option>
          </select>
          <p v-if="!reviewerCandidates.length" class="field-hint" role="status">
            当前没有可审核该部门资料的其他人员。请联系企业管理员分配技术审核权限。
          </p>
        </div>
        <div>
          <label class="field-label" for="sr-note">送审说明</label>
          <textarea id="sr-note" v-model="submitRevForm.note" class="field-textarea" />
        </div>
      </div>
      <template #footer>
        <button type="button" class="btn btn-secondary" @click="submitRevOpen = false">取消</button>
        <button
          type="button"
          class="btn btn-primary"
          :disabled="!submitRevForm.reviewerId"
          @click="handleSubmitRev"
        >
          确认送审
        </button>
      </template>
    </SlideDrawer>

    <!-- 创建翻译任务抽屉 -->
    <SlideDrawer
      :open="transOpen"
      title="新建多语种翻译任务"
      width="440px"
      @close="transOpen = false"
    >
      <div class="form-stack">
        <div>
          <label class="field-label" for="tr-lang">
            目标语种 <span class="field-required">*</span>
          </label>
          <select id="tr-lang" v-model="transForm.language" class="field-select">
            <option v-for="lang in translationLanguages" :key="lang.id" :value="lang.code">
              {{ lang.name }} ({{ lang.code }})
            </option>
          </select>
          <p v-if="!translationLanguages.length">
            没有其他启用的目标语种，请联系管理员维护语种字典。
          </p>
        </div>
        <div v-if="priorTranslations.length">
          <label for="tr-ref" class="field-label">复制已校对译稿作为参考草稿</label>
          <select id="tr-ref" v-model.number="transForm.referenceTaskId" class="field-select">
            <option :value="0">不复制，使用空白任务</option>
            <option v-for="t in priorTranslations" :key="t.id" :value="t.id">
              V{{ t.revisionNo }} · 第 {{ t.number }} 稿 · {{ t.reading?.name }}
            </option>
          </select>
          <p class="muted">仅为当前译员建立参考草稿。新源版需要独立送校，审批和收件均不继承。</p>
        </div>
        <div v-if="options">
          <label class="field-label" for="tr-t">
            翻译人员 <span class="field-required">*</span>
          </label>
          <select id="tr-t" v-model.number="transForm.translatorId" class="field-select">
            <option :value="0" disabled>请选择译员</option>
            <option v-for="p in translators" :key="p.id" :value="p.id">
              {{ p.name }}（{{ p.employeeNo }}）
            </option>
          </select>
        </div>
        <div v-if="options">
          <label class="field-label" for="tr-p">
            语言校对人 <span class="field-required">*</span>
          </label>
          <select id="tr-p" v-model.number="transForm.proofreaderId" class="field-select">
            <option :value="0" disabled>请选择其他校对人</option>
            <option v-for="p in proofreaders" :key="p.id" :value="p.id">
              {{ p.name }}（{{ p.employeeNo }}）
            </option>
          </select>
        </div>
        <div>
          <label class="field-label" for="tr-due">校对截止时间（{{ tenantTz }}，必填）</label>
          <input id="tr-due" v-model="transForm.dueAt" type="datetime-local" class="field-input" />
        </div>
        <div>
          <label class="field-label" for="tr-note">术语与翻译说明</label>
          <textarea id="tr-note" v-model="transForm.note" class="field-textarea" />
        </div>
      </div>
      <template #footer>
        <button type="button" class="btn btn-secondary" @click="transOpen = false">取消</button>
        <button
          type="button"
          class="btn btn-primary"
          :disabled="assigningTranslation || !transForm.language"
          @click="handleCreateTranslation"
        >
          创建任务
        </button>
      </template>
    </SlideDrawer>

    <!-- 移交责任人抽屉 -->
    <SlideDrawer
      :open="transferOpen"
      title="移交资产责任人"
      width="420px"
      @close="transferOpen = false"
    >
      <div class="form-stack">
        <div v-if="options">
          <label class="field-label" for="tf-owner">
            接替责任人 <span class="field-required">*</span>
          </label>
          <select id="tf-owner" v-model.number="transferForm.ownerId" class="field-select">
            <option :value="0" disabled>请选择新责任人</option>
            <option v-for="p in nextOwners" :key="p.id" :value="p.id">
              {{ p.name }}（{{ p.employeeNo }} · {{ p.department }}）
            </option>
          </select>
        </div>
        <div>
          <label class="field-label" for="tf-reason">
            移交原因 <span class="field-required">*</span>
          </label>
          <textarea id="tf-reason" v-model="transferForm.reason" class="field-textarea" />
        </div>
      </div>
      <template #footer>
        <button type="button" class="btn btn-secondary" @click="transferOpen = false">取消</button>
        <button type="button" class="btn btn-primary" @click="handleTransfer">确认移交</button>
      </template>
    </SlideDrawer>

    <!-- 加入个人文件夹抽屉 -->
    <SlideDrawer
      :open="folderOpen"
      title="加入个人文件夹"
      subtitle="仅创建个人目录整理引用，不改变资产共享范围"
      width="400px"
      @close="folderOpen = false"
    >
      <div class="form-stack">
        <div v-if="personalFolders.length === 0" class="muted">
          尚未创建个人文件夹，请先前往“我的工作文件”新建目录。
        </div>
        <div v-else>
          <label class="field-label" for="add-folder-sel">选择个人文件夹</label>
          <select id="add-folder-sel" v-model.number="targetFolderId" class="field-select">
            <option v-for="f in personalFolders" :key="f.id" :value="f.id">{{ f.name }}</option>
          </select>
        </div>
      </div>
      <template #footer>
        <button type="button" class="btn btn-secondary" @click="folderOpen = false">取消</button>
        <button
          type="button"
          class="btn btn-primary"
          :disabled="personalFolders.length === 0"
          @click="handleAddToFolder"
        >
          确认加入
        </button>
      </template>
    </SlideDrawer>

    <!-- 错误文件停用 & 机型退役两步确认抽屉 -->
    <AssetGovernanceDrawers
      :asset-id="assetId"
      :disable-target="disableTarget"
      :retire-target="retireTarget"
      @close-disable="disableTarget = null"
      @close-retire="retireTarget = null"
      @done="loadDetail"
    />
  </div>
</template>

<style scoped>
.back-row {
  margin-bottom: 10px;
}

.meta-summary {
  padding: 12px 16px;
  margin-bottom: 14px;
  font-size: 13.5px;
  color: var(--ink-secondary);
}

.tag-row {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
  margin-top: 8px;
}

.tag-chip {
  font-size: 11.5px;
  padding: 2px 8px;
  border-radius: var(--radius-pill);
  background: var(--bg-subtle);
  color: var(--ink-secondary);
}

.tab-bar {
  display: flex;
  gap: 8px;
  margin-bottom: 14px;
  flex-wrap: wrap;
}

.tab-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 7px 13px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--border-subtle);
  background: var(--bg-surface);
  color: var(--ink-secondary);
  font-size: 13px;
  font-weight: 500;
}

.tab-btn.is-active {
  background: var(--accent-soft);
  border-color: var(--accent-border);
  color: var(--accent);
  font-weight: 600;
}

.rev-layout {
  display: grid;
  grid-template-columns: 260px minmax(0, 1fr);
  gap: 16px;
  align-items: start;
}

.full-span {
  grid-column: 1 / -1;
}

.rev-list-pane {
  overflow: hidden;
}

.pane-head {
  padding: 12px 14px;
  font-size: 13px;
  font-weight: 600;
  border-bottom: 1px solid var(--border-subtle);
  background: var(--bg-subtle);
}

.rev-list {
  list-style: none;
  margin: 0;
  padding: 6px;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.rev-item {
  width: 100%;
  text-align: left;
  padding: 10px 10px;
  border: 1px solid transparent;
  border-radius: var(--radius-sm);
  background: transparent;
}

.rev-item:hover {
  background: var(--bg-subtle);
}

.rev-item.is-active {
  background: var(--accent-softer);
  border-color: var(--accent-border);
}

.rev-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}

.rev-sub {
  margin-top: 4px;
  font-size: 12px;
  color: var(--ink-muted);
}

.rev-detail-pane {
  padding: 20px;
}

.detail-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.rev-heading {
  margin: 0 0 4px;
  font-size: 17px;
  display: flex;
  align-items: center;
  gap: 8px;
}

.detail-ops {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}

.warn-strip {
  margin: 12px 0 0;
  padding: 10px 13px;
  border-radius: var(--radius-sm);
  background: var(--tone-warning-bg);
  border: 1px solid var(--tone-warning-border);
  color: var(--tone-warning-fg);
  font-size: 13px;
}

.note-box {
  margin: 14px 0;
  padding: 11px 14px;
  background: var(--bg-subtle);
  border-radius: var(--radius-sm);
  font-size: 13.5px;
}

.files-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.file-card {
  padding: 14px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
}

.file-role {
  font-size: 12px;
  color: var(--ink-muted);
  margin-bottom: 8px;
}

.file-row {
  overflow-wrap: anywhere;
  flex-wrap: wrap;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.file-btns {
  flex-wrap: wrap;
  display: flex;
  align-items: center;
  gap: 6px;
}

.attachments {
  grid-column: 1/-1;
}
.attachments .file-row {
  font-size: 13px;
  margin: 6px 0;
  padding-bottom: 6px;
  border-bottom: 1px solid var(--border-subtle);
}
.attachments .file-row:last-child {
  padding-bottom: 0;
  border: 0;
  margin-bottom: 0;
}
.sub-sec-title {
  margin: 20px 0 10px;
  font-size: 14.5px;
  font-weight: 600;
}

.trans-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(230px, 1fr));
  gap: 10px;
}

.trans-card {
  padding: 12px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.trans-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.trans-file {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12.5px;
  padding-top: 6px;
  border-top: 1px solid var(--border-subtle);
}

.compare-stack {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.compare-picker {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr)) auto;
  gap: 12px;
}

.table-scroll {
  overflow-x: auto;
}

.diff-table {
  width: 100%;
  border-collapse: collapse;
  min-width: 640px;
  font-size: 13px;
}

.diff-table th {
  text-align: left;
  padding: 10px 12px;
  background: var(--bg-subtle);
  border-bottom: 1px solid var(--border-subtle);
  font-size: 12.5px;
}

.diff-table td {
  padding: 10px 12px;
  border-bottom: 1px solid var(--border-subtle);
  vertical-align: top;
}

.diff-table tr.is-diff td {
  background: #fffdf2;
}

.diff-k {
  font-weight: 600;
  color: var(--ink-secondary);
}

.side-preview-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 14px;
}

.preview-col {
  min-width: 0;
}

.pad-20 {
  padding: 20px;
}

.comment-composer {
  display: flex;
  flex-direction: column;
  gap: 10px;
  margin-bottom: 18px;
}

.composer-bar {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}

.loc-input {
  width: 220px;
  height: 32px;
}

.comment-list,
.share-list {
  list-style: none;
  margin: 0;
  padding: 0;
}

.comment-item,
.share-row {
  padding: 12px 0;
  border-top: 1px solid var(--border-subtle);
}

.comment-top {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  font-size: 13px;
}

.comment-body {
  margin: 6px 0 0;
  font-size: 13.5px;
}

.share-bar {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}

.share-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  font-size: 13.5px;
}

.accent-txt {
  color: var(--accent);
  font-weight: 500;
}

.muted {
  font-size: 12.5px;
  color: var(--ink-muted);
}

.form-stack {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.two-cols {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.pill-picks {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 4px;
}

.pick-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 10px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--border-default);
  font-size: 12.5px;
}

.inline-check {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
}

.upload-box {
  padding: 12px;
  border: 1px dashed var(--border-strong);
  border-radius: var(--radius-sm);
  background: var(--bg-sidebar);
}

.matrix-card {
  padding: 14px 16px;
}

.matrix-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 10px;
}

.matrix-title {
  margin: 0;
  font-size: 14px;
  font-weight: 600;
}

.matrix-links {
  display: flex;
  gap: 8px;
}

.matrix-scroll {
  overflow-x: auto;
}

.matrix-table {
  width: 100%;
  border-collapse: collapse;
  min-width: 620px;
  font-size: 12.5px;
}

.matrix-table th {
  text-align: left;
  padding: 8px 10px;
  font-size: 12px;
  color: var(--ink-muted);
  background: var(--bg-subtle);
  border-bottom: 1px solid var(--border-subtle);
}

.matrix-table td {
  padding: 8px 10px;
  border-bottom: 1px solid var(--border-subtle);
}

.matrix-table tbody tr {
  cursor: pointer;
}

.matrix-table tbody tr:hover {
  background: var(--bg-subtle);
}

.matrix-table tbody tr.is-selected {
  background: var(--accent-softer);
}

.matrix-cell-link {
  display: inline-block;
}

.badge-stack,
.rev-badges {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
  margin-top: 4px;
}

.danger-strip {
  margin-top: 12px;
  padding: 10px 14px;
  border-radius: var(--radius-sm);
  background: var(--tone-danger-bg);
  border: 1px solid var(--tone-danger-border);
  color: var(--tone-danger-fg);
  font-size: 13px;
}

.scope-strip {
  margin-top: 12px;
  padding: 10px 14px;
  border-radius: var(--radius-sm);
  background: var(--bg-subtle);
  border: 1px solid var(--border-subtle);
  font-size: 13px;
}

.danger-btn {
  color: var(--tone-danger-fg);
}

@media (max-width: 1400px) {
  .rev-layout {
    grid-template-columns: 230px minmax(0, 1fr);
    gap: 14px;
  }
  .rev-detail-pane {
    padding: 16px;
  }
}

@media (max-width: 900px) {
  .rev-layout,
  .files-grid,
  .compare-picker,
  .side-preview-grid {
    grid-template-columns: 1fr;
  }
  .rev-heading {
    flex-wrap: wrap;
  }
}
</style>
