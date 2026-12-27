<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import {
  AlertCircle,
  ArrowLeft,
  ArrowRight,
  Check,
  ChevronLeft,
  ChevronRight,
  Copy,
  Eye,
  Lock,
  Save,
  Search,
  X,
} from 'lucide-vue-next';
import { fetchAssetDetail, fetchAssets } from '@/api/assets';
import {
  fetchBatchDetail,
  fetchBatches,
  fetchPolicies,
  previewBatch,
  saveBatch,
} from '@/api/distribution';
import ErrorBanner from '@/components/common/ErrorBanner.vue';
import PageHeader from '@/components/common/PageHeader.vue';
import StatusBadge from '@/components/common/StatusBadge.vue';
import { pushToast } from '@/composables/useToast';
import { useUnsavedGuard } from '@/composables/useUnsavedGuard';
import { useAuth } from '@/stores/auth';
import { ensureGlobalOptions, useGlobalOptions } from '@/stores/options';
import { ApiError } from '@/types/api';
import type { AssetDetail, AssetItem, BatchItem, PolicyItem, RevisionItem } from '@/types/domain';
import { formatErrorMessage } from '@/utils/errors';
import { formatDateTime, formatLanguageLabel, formatStatusBadge } from '@/utils/format';
import {
  formatDateTimeInputInZone,
  parseDateTimeInZone,
  resolveTenantTimezone,
} from '@/utils/timezone';
import {
  acceptsPerson,
  audienceOf,
  initialDepartments,
  permittedDepartments,
  withinLimits,
  departmentTree,
} from '@/utils/policy';
type WizardFieldKey =
  | 'policyId'
  | 'title'
  | 'revisionId'
  | 'deviceIds'
  | 'recipients'
  | 'departmentIds'
  | 'jobIds'
  | 'regionIds'
  | 'required'
  | 'allowDownload'
  | 'partial'
  | 'hours'
  | 'startsAt'
  | 'endsAt'
  | 'responsibleId'
  | 'repeatReason';

const FIELD_META: Record<WizardFieldKey, { step: 1 | 2 | 3; elementId: string }> = {
  policyId: { step: 1, elementId: 'w-policy' },
  title: { step: 1, elementId: 'w-title' },
  revisionId: { step: 1, elementId: 'w-rev' },
  deviceIds: { step: 1, elementId: 'w-devices' },
  recipients: { step: 2, elementId: 'w-recipients' },
  departmentIds: { step: 2, elementId: 'w-departments' },
  jobIds: { step: 2, elementId: 'w-jobs' },
  regionIds: { step: 2, elementId: 'w-regions' },
  required: { step: 3, elementId: 'w-required' },
  allowDownload: { step: 3, elementId: 'w-allow-download' },
  partial: { step: 3, elementId: 'w-partial' },
  hours: { step: 3, elementId: 'w-hours' },
  startsAt: { step: 3, elementId: 'w-start' },
  endsAt: { step: 3, elementId: 'w-end' },
  responsibleId: { step: 3, elementId: 'w-resp' },
  repeatReason: { step: 3, elementId: 'w-repeat-reason' },
};

const route = useRoute();
const router = useRouter();
const { user } = useAuth();
const { options } = useGlobalOptions();

const routeBatchId = computed<number | null>(() => {
  const raw = route.params.id;
  if (!raw) return null;
  const n = Number(raw);
  return Number.isFinite(n) && n > 0 ? n : null;
});

// 本地记录已落库的草稿 id 与 version，避免“草稿保存成功但预览失败”后重试重复新建草稿
const draftBatchId = ref<number | null>(null);
const draftVersion = ref<number | undefined>(undefined);
const previewFailedOnly = ref(false);

const activeBatchId = computed<number | null>(() => draftBatchId.value ?? routeBatchId.value);

const copyFromId = computed<number | null>(() => {
  if (activeBatchId.value) return null;
  const n = Number(route.query.copyFrom);
  return Number.isFinite(n) && n > 0 ? n : null;
});

const tenantTz = computed(() => resolveTenantTimezone(user.value?.tenantTimezone));

const step = ref<1 | 2 | 3 | 4>(1);
const loading = ref(true);
const saving = ref(false);
const previewing = ref(false);
const loadError = ref<{ code: string; message: string; traceId?: string } | null>(null);
const submitError = ref<{
  title: string;
  code: string;
  message: string;
  traceId?: string;
} | null>(null);
const dirty = ref(false);
const initialized = ref(false);
const copiedBanner = ref<string | null>(null);

useUnsavedGuard(dirty, '当前批次配置尚未保存，确定放弃修改并离开向导吗？');

const ASSET_PAGE_SIZE = 20;
const TRACK_BUILTIN_ROLES = new Set(['DISTRIBUTOR', 'APPROVER', 'SUPERVISOR']);
const NON_TRACK_BUILTIN_ROLES = new Set([
  'ADMIN',
  'ORG',
  'OWNER',
  'REVIEWER',
  'TRANSLATOR',
  'PROOFREADER',
  'EMPLOYEE',
]);

function isTrackCandidate(roles: string[]): boolean {
  if (roles.some((r) => TRACK_BUILTIN_ROLES.has(r))) return true;
  // 放行非已知无 track 的自定义角色，最终由服务端复核权限与部门范围
  return roles.some((r) => !NON_TRACK_BUILTIN_ROLES.has(r));
}

const policies = ref<PolicyItem[]>([]);
const assetList = ref<AssetItem[]>([]);
const assetSearchInput = ref('');
const assetQuery = ref('');
const assetPage = ref(1);
const assetTotal = ref(0);
const assetLoading = ref(false);
const assetLoadError = ref<string | null>(null);
const selectedAssetSnapshot = ref<{ id: number; code: string; title: string } | null>(null);
const allBatches = ref<BatchItem[]>([]);
const assetDetail = ref<AssetDetail | null>(null);
const revisionLoading = ref(false);
const revisionLoadError = ref<string | null>(null);
const selectedAssetId = ref<number>(0);
const memberSearch = ref('');
const excludeSearch = ref('');

let assetReqSeq = 0;
let assetAbortController: AbortController | null = null;
let revisionReqSeq = 0;
let revisionAbortController: AbortController | null = null;

const form = reactive({
  title: '',
  policyId: 0,
  revisionId: 0,
  deviceIds: [] as number[],
  departmentIds: [] as number[],
  includeChildren: true,
  memberIds: [] as number[],
  excludeIds: [] as number[],
  jobIds: [] as number[],
  regionIds: [] as number[],
  required: true,
  allowDownload: false,
  partial: true,
  hours: 48,
  startsAt: '',
  endsAt: '',
  responsibleId: 0,
  relatedId: null as number | null,
  repeat: false,
  repeatReason: '',
});

const fieldErrors = reactive<Partial<Record<WizardFieldKey, string>>>({});

function clearErrors(keys?: WizardFieldKey[]): void {
  if (!keys) {
    for (const k of Object.keys(fieldErrors) as WizardFieldKey[]) {
      delete fieldErrors[k];
    }
    return;
  }
  for (const k of keys) {
    delete fieldErrors[k];
  }
}

async function focusField(key: WizardFieldKey): Promise<void> {
  const meta = FIELD_META[key];
  if (step.value !== meta.step) {
    step.value = meta.step;
  }
  await nextTick();
  const el = document.getElementById(meta.elementId);
  if (el) {
    el.focus?.();
    el.scrollIntoView?.({ behavior: 'smooth', block: 'center' });
  }
}

const activePolicies = computed(() => policies.value.filter((p) => p.active));
const selectedPolicy = computed(() => policies.value.find((p) => p.id === form.policyId) ?? null);
const approvedRevisions = computed<RevisionItem[]>(() =>
  (assetDetail.value?.revisions ?? []).filter((r) => r.status === 'APPROVED'),
);
const selectedRevision = computed<RevisionItem | null>(
  () => approvedRevisions.value.find((r) => r.id === form.revisionId) ?? null,
);

const assetTotalPages = computed(() => Math.max(1, Math.ceil(assetTotal.value / ASSET_PAGE_SIZE)));

const assetRangeText = computed(() => {
  if (assetLoading.value) return '正在检索资产…';
  if (assetTotal.value === 0) {
    return assetQuery.value ? `未找到匹配“${assetQuery.value}”的资产` : '共 0 项可用资产';
  }
  const start = (assetPage.value - 1) * ASSET_PAGE_SIZE + 1;
  const end = Math.min(assetTotal.value, start + Math.max(0, assetList.value.length - 1));
  const prefix = assetQuery.value ? `检索“${assetQuery.value}”` : '全部资产';
  return `${prefix}共 ${assetTotal.value} 项 · 当前第 ${start}–${end} 项（第 ${assetPage.value} / ${assetTotalPages.value} 页）`;
});

const assetOptions = computed<Array<{ id: number; label: string }>>(() => {
  const list = assetList.value.map((a) => ({
    id: a.id,
    label: `${a.code} · ${a.title}`,
  }));
  const currentId = selectedAssetId.value;
  if (currentId > 0 && !list.some((item) => item.id === currentId)) {
    const pinned =
      assetDetail.value && assetDetail.value.id === currentId
        ? { id: assetDetail.value.id, code: assetDetail.value.code, title: assetDetail.value.title }
        : selectedAssetSnapshot.value && selectedAssetSnapshot.value.id === currentId
          ? selectedAssetSnapshot.value
          : { id: currentId, code: `#${currentId}`, title: '已选资产' };
    list.unshift({
      id: pinned.id,
      label: `${pinned.code} · ${pinned.title}（当前已选）`,
    });
  }
  return list;
});

const responsibleCandidates = computed(() => {
  const people = options.value?.people ?? [];
  const qualified = people.filter((p) => isTrackCandidate(p.roles));
  const list = qualified.map((p) => ({ person: p, needsRecheck: false }));
  if (form.responsibleId && !list.some((item) => item.person.id === form.responsibleId)) {
    const existing = people.find((p) => p.id === form.responsibleId);
    if (existing) {
      list.unshift({ person: existing, needsRecheck: true });
    }
  }
  return list;
});

// 策略限制派生状态（与后端 PreviewEngine.validate 规则保持一致）
const policyLocksRequired = computed(() => Boolean(selectedPolicy.value?.required));
const policyForbidsDownload = computed(
  () => selectedPolicy.value !== null && !selectedPolicy.value.allowDownload,
);
const policyForbidsPartial = computed(
  () => selectedPolicy.value !== null && !selectedPolicy.value.partial,
);
const policyAudience = computed(() => audienceOf(selectedPolicy.value));
const policyAllowedDeptIds = computed(() =>
  permittedDepartments(selectedPolicy.value, options.value?.departments ?? []),
);
const policyJobIds = computed(() => policyAudience.value.jobIds);
const policyRegionIds = computed(() => policyAudience.value.regionIds);
function deviceAllowed(id: number) {
  const ids = policyAudience.value.deviceIds;
  return !ids.length || ids.includes(id);
}
function allowedDevices(ids: number[]) {
  return ids.filter(deviceAllowed);
}
function lockedChoice(id: number, allowed: number[]) {
  return allowed.length === 1 || (allowed.length > 1 && !allowed.includes(id));
}

// 同一资产下可关联的历史已送审批次
const relatedBatchOptions = computed<BatchItem[]>(() => {
  if (!selectedAssetId.value) return [];
  return allBatches.value.filter(
    (b) =>
      b.assetId === selectedAssetId.value && b.id !== activeBatchId.value && b.status !== 'DRAFT',
  );
});

const availableDevices = computed(() => {
  const all = (options.value?.devices ?? []).filter((d) => d.active && deviceAllowed(d.id));
  const rev = selectedRevision.value;
  if (!rev || rev.general || rev.deviceIds.length === 0) return all;
  const revSet = new Set(rev.deviceIds);
  return all.filter((d) => revSet.has(d.id));
});

const filteredMemberPeople = computed(() => {
  const q = memberSearch.value.trim().toLowerCase();
  const list = (options.value?.people ?? []).filter(
    (p) =>
      form.memberIds.includes(p.id) ||
      acceptsPerson(p, selectedPolicy.value, policyAllowedDeptIds.value),
  );
  if (!q) return list;
  return list.filter(
    (p) =>
      p.name.toLowerCase().includes(q) ||
      p.employeeNo.toLowerCase().includes(q) ||
      p.department.toLowerCase().includes(q),
  );
});

const filteredExcludePeople = computed(() => {
  const q = excludeSearch.value.trim().toLowerCase();
  const list = (options.value?.people ?? []).filter((p) => p.canDistributeTo !== false);
  if (!q) return list;
  return list.filter(
    (p) =>
      p.name.toLowerCase().includes(q) ||
      p.employeeNo.toLowerCase().includes(q) ||
      p.department.toLowerCase().includes(q),
  );
});

function toggleId(list: number[], id: number): void {
  const idx = list.indexOf(id);
  if (idx >= 0) list.splice(idx, 1);
  else list.push(id);
}

function enforcePolicyLimits(applyDefaults: boolean): void {
  const p = selectedPolicy.value;
  if (!p) return;

  if (applyDefaults) {
    form.required = p.required;
    form.allowDownload = p.allowDownload;
    form.partial = p.partial;
    form.hours = p.required ? p.hours || 48 : 48;
  } else {
    if (p.required) form.required = true;
    if (!p.allowDownload) form.allowDownload = false;
    if (!p.partial) form.partial = false;
  }

  const a = policyAudience.value;
  if (applyDefaults) {
    form.departmentIds = initialDepartments(p);
    form.includeChildren = a.includeChildren;
    form.memberIds = [...a.memberIds];
    form.excludeIds = [...a.excludeIds];
    form.jobIds = [...a.jobIds];
    form.regionIds = [...a.regionIds];
    form.deviceIds = allowedDevices(form.deviceIds);
  } else {
    // Copy only configuration. Mandatory exclusions remain in force even on a copy.
    form.excludeIds = [...a.excludeIds];
  }
}

function applyPolicyDefaults(): void {
  clearErrors([
    'policyId',
    'required',
    'allowDownload',
    'partial',
    'departmentIds',
    'jobIds',
    'regionIds',
    'recipients',
    'deviceIds',
  ]);
  enforcePolicyLimits(true);
}

async function loadAssetPage(
  targetPage = assetPage.value,
  keyword = assetQuery.value,
): Promise<void> {
  const seq = ++assetReqSeq;
  assetAbortController?.abort();
  const controller = new AbortController();
  assetAbortController = controller;
  assetLoading.value = true;
  assetLoadError.value = null;

  const trimmed = keyword.trim();
  const safePage = Math.max(1, targetPage);
  try {
    const res = await fetchAssets(
      { q: trimmed || undefined, page: safePage, size: ASSET_PAGE_SIZE },
      controller.signal,
    );
    if (seq !== assetReqSeq) return;
    assetList.value = res.items;
    assetTotal.value = res.total;
    assetPage.value = res.page || safePage;
    assetQuery.value = trimmed;
    const hit = res.items.find((a) => a.id === selectedAssetId.value);
    if (hit) {
      selectedAssetSnapshot.value = { id: hit.id, code: hit.code, title: hit.title };
    }
  } catch (err) {
    if (err instanceof DOMException && err.name === 'AbortError') return;
    if (seq !== assetReqSeq) return;
    const f = formatErrorMessage(err);
    assetLoadError.value = f.message;
    pushToast({
      tone: 'danger',
      title: '检索资产失败',
      description: f.message,
      traceId: f.traceId,
    });
  } finally {
    if (seq === assetReqSeq) {
      assetLoading.value = false;
    }
  }
}

function handleAssetSearch(): void {
  void loadAssetPage(1, assetSearchInput.value);
}

function handleClearAssetSearch(): void {
  assetSearchInput.value = '';
  if (assetQuery.value || assetPage.value !== 1) {
    void loadAssetPage(1, '');
  }
}

function goAssetPage(nextPage: number): void {
  const clamped = Math.min(Math.max(1, nextPage), assetTotalPages.value);
  if (clamped !== assetPage.value && !assetLoading.value) {
    void loadAssetPage(clamped, assetQuery.value);
  }
}

async function loadAssetRevisions(
  assetId: number,
  keepRevisionId?: number,
  keepDeviceIds?: number[],
): Promise<void> {
  const seq = ++revisionReqSeq;
  revisionAbortController?.abort();
  revisionAbortController = null;
  revisionLoadError.value = null;
  // 切换或清空资产时立即清理旧修订与设备，杜绝失败或迟到响应残留错误值
  assetDetail.value = null;
  form.revisionId = 0;
  form.deviceIds = [];
  clearErrors(['revisionId', 'deviceIds', 'startsAt', 'endsAt', 'hours']);

  if (!assetId) {
    selectedAssetSnapshot.value = null;
    form.relatedId = null;
    revisionLoading.value = false;
    return;
  }

  const listed = assetList.value.find((a) => a.id === assetId);
  if (listed) {
    selectedAssetSnapshot.value = { id: listed.id, code: listed.code, title: listed.title };
  }

  const controller = new AbortController();
  revisionAbortController = controller;
  revisionLoading.value = true;
  try {
    const detail = await fetchAssetDetail(assetId, controller.signal);
    if (seq !== revisionReqSeq || selectedAssetId.value !== assetId) return;

    assetDetail.value = detail;
    selectedAssetSnapshot.value = { id: detail.id, code: detail.code, title: detail.title };
    const approved = detail.revisions.filter((r) => r.status === 'APPROVED');
    const kept =
      keepRevisionId !== undefined ? approved.find((r) => r.id === keepRevisionId) : undefined;

    if (kept) {
      form.revisionId = kept.id;
      if (keepDeviceIds) {
        form.deviceIds = kept.general
          ? []
          : keepDeviceIds.filter((id) => kept.deviceIds.includes(id) && deviceAllowed(id));
      } else {
        form.deviceIds = kept.general ? [] : allowedDevices(kept.deviceIds);
      }
    } else if (approved.length === 1) {
      // 仅有一条已通过技术审核的源修订时可直接预选；多条时必须由操作者明确选择
      const sole = approved[0]!;
      form.revisionId = sole.id;
      form.deviceIds = sole.general ? [] : allowedDevices(sole.deviceIds);
    } else {
      form.revisionId = 0;
      form.deviceIds = [];
    }

    if (form.relatedId && !relatedBatchOptions.value.some((b) => b.id === form.relatedId)) {
      form.relatedId = null;
    }
  } catch (err) {
    if (err instanceof DOMException && err.name === 'AbortError') return;
    if (seq !== revisionReqSeq) return;
    assetDetail.value = null;
    form.revisionId = 0;
    form.deviceIds = [];
    const f = formatErrorMessage(err);
    revisionLoadError.value = f.message;
    pushToast({
      tone: 'danger',
      title: '加载资产修订失败',
      description: f.message,
      traceId: f.traceId,
    });
  } finally {
    if (seq === revisionReqSeq) {
      revisionLoading.value = false;
    }
  }
}

function handleAssetSelectChange(): void {
  void loadAssetRevisions(selectedAssetId.value);
}

function resolveDefaultResponsibleId(): number {
  const candidates = (options.value?.people ?? []).filter((p) => isTrackCandidate(p.roles));
  const meId = user.value?.id ?? 0;
  if (meId && candidates.some((p) => p.id === meId)) {
    return meId;
  }
  return candidates[0]?.id ?? meId;
}

function handleRevisionChange(): void {
  clearErrors(['revisionId', 'deviceIds', 'startsAt', 'endsAt', 'hours']);
  const rev = selectedRevision.value;
  if (!rev) {
    form.deviceIds = [];
    return;
  }
  form.deviceIds = rev.general ? [] : allowedDevices(rev.deviceIds);
}

async function initWizard(): Promise<void> {
  loading.value = true;
  loadError.value = null;
  submitError.value = null;
  copiedBanner.value = null;
  previewFailedOnly.value = false;
  assetSearchInput.value = '';
  assetQuery.value = '';
  assetPage.value = 1;
  assetLoadError.value = null;
  revisionLoadError.value = null;
  selectedAssetSnapshot.value = null;
  clearErrors();
  initialized.value = false;
  try {
    const [, pols, assetsRes, batchesRes] = await Promise.all([
      ensureGlobalOptions(),
      fetchPolicies(),
      fetchAssets({ page: 1, size: ASSET_PAGE_SIZE }),
      fetchBatches({ page: 1, size: 100 }).catch(() => ({
        items: [] as BatchItem[],
        total: 0,
        page: 1,
        size: 100,
      })),
    ]);
    policies.value = pols;
    assetList.value = assetsRes.items;
    assetTotal.value = assetsRes.total;
    assetPage.value = assetsRes.page || 1;
    allBatches.value = batchesRes.items;
    form.responsibleId = resolveDefaultResponsibleId();

    if (routeBatchId.value) {
      const existing = await fetchBatchDetail(routeBatchId.value);
      if (existing.status !== 'DRAFT' && existing.status !== 'RESCHEDULE') {
        pushToast({
          tone: 'warning',
          title: '仅草稿和待重新排期批次可以修改，已跳转到批次详情',
        });
        await router.replace(`/distribution/batches/${existing.id}`);
        return;
      }
      draftBatchId.value = existing.id;
      draftVersion.value = existing.version;
      form.title = existing.title;
      form.policyId = existing.policyId ?? 0;
      selectedAssetId.value = existing.assetId;
      selectedAssetSnapshot.value = {
        id: existing.assetId,
        code: `#${existing.assetId}`,
        title: existing.assetTitle,
      };
      await loadAssetRevisions(existing.assetId, existing.revisionId, existing.deviceIds);
      form.departmentIds = [...existing.departmentIds];
      form.includeChildren = existing.includeChildren;
      form.memberIds = [...existing.memberIds];
      form.excludeIds = [...existing.excludeIds];
      form.jobIds = [...existing.jobIds];
      form.regionIds = [...existing.regionIds];
      form.required = existing.required;
      form.allowDownload = existing.allowDownload;
      form.partial = existing.partial;
      form.hours = existing.hours || 48;
      form.startsAt = formatDateTimeInputInZone(existing.startsAt, tenantTz.value);
      form.endsAt = formatDateTimeInputInZone(existing.endsAt, tenantTz.value);
      form.responsibleId = existing.responsibleId || resolveDefaultResponsibleId();
      form.relatedId = existing.relatedId ?? null;
      form.repeat = Boolean(existing.repeat);
      form.repeatReason = existing.repeatReason ?? '';
    } else if (copyFromId.value) {
      draftBatchId.value = null;
      draftVersion.value = undefined;
      const src = await fetchBatchDetail(copyFromId.value);
      form.title = `${src.title}（复制）`;
      const srcPolicyActive = pols.some((p) => p.id === src.policyId && p.active);
      form.policyId = srcPolicyActive && src.policyId ? src.policyId : 0;
      selectedAssetId.value = src.assetId;
      selectedAssetSnapshot.value = {
        id: src.assetId,
        code: `#${src.assetId}`,
        title: src.assetTitle,
      };
      await loadAssetRevisions(src.assetId, src.revisionId, src.deviceIds);
      form.departmentIds = [...src.departmentIds];
      form.includeChildren = src.includeChildren;
      // 严禁继承人员名单、排除名单、审批信息、计划日期与原 ID/version
      form.memberIds = [];
      form.excludeIds = [];
      form.jobIds = [...src.jobIds];
      form.regionIds = [...src.regionIds];
      form.required = src.required;
      form.allowDownload = src.allowDownload;
      form.partial = src.partial;
      form.hours = src.hours || 48;
      form.startsAt = '';
      form.endsAt = '';
      form.responsibleId = src.responsibleId || resolveDefaultResponsibleId();
      form.relatedId = src.approvalId ? src.id : null;
      form.repeat = false;
      form.repeatReason = '';

      if (form.policyId) {
        enforcePolicyLimits(false);
      }
      copiedBanner.value = `已从历史批次 ${src.code} 复制规则骨架（未继承点选/排除人员名单、审批状态与计划日期）${
        !srcPolicyActive ? '；原策略已停用，请改选启用中的策略模板' : ''
      }。`;
    } else {
      draftBatchId.value = null;
      draftVersion.value = undefined;
      const qPolicy = Number(route.query.policyId);
      if (
        Number.isFinite(qPolicy) &&
        qPolicy > 0 &&
        pols.some((p) => p.id === qPolicy && p.active)
      ) {
        form.policyId = qPolicy;
        applyPolicyDefaults();
      }
      const qAsset = Number(route.query.assetId);
      const qRevision = Number(route.query.revisionId);
      const verifiedQueryRev = Number.isFinite(qRevision) && qRevision > 0 ? qRevision : undefined;
      if (Number.isFinite(qAsset) && qAsset > 0) {
        selectedAssetId.value = qAsset;
        await loadAssetRevisions(qAsset, verifiedQueryRev);
      }
    }
    dirty.value = false;
    initialized.value = true;
  } catch (err) {
    const f = formatErrorMessage(err);
    loadError.value = { code: f.code, message: f.message, traceId: f.traceId };
  } finally {
    loading.value = false;
  }
}

function validateStepFields(targetStep: 1 | 2 | 3): WizardFieldKey | null {
  const p = selectedPolicy.value;
  let firstError: WizardFieldKey | null = null;
  const setErr = (key: WizardFieldKey, msg: string) => {
    fieldErrors[key] = msg;
    if (!firstError) firstError = key;
  };

  if (targetStep === 1) {
    clearErrors(['policyId', 'title', 'revisionId', 'deviceIds']);
    if (!form.policyId || !p) {
      setErr('policyId', '请先选择一条启用中的分发策略模板');
    } else if (!p.active) {
      setErr('policyId', '所选策略已停用，请改选启用版本');
    }
    if (!form.title.trim()) {
      setErr('title', '请输入批次标题');
    }
    if (!form.revisionId || !selectedRevision.value) {
      setErr('revisionId', '请选择已通过技术审核的源修订版');
    } else if (selectedRevision.value.general && policyAudience.value.deviceIds.length) {
      setErr('revisionId', '策略限定了服务设备，通用资料请使用未限定设备的策略');
    } else if (!withinLimits(form.deviceIds, policyAudience.value.deviceIds)) {
      setErr('deviceIds', '请选择策略和已审修订共同允许的设备');
    } else if (!selectedRevision.value.general && form.deviceIds.length === 0) {
      setErr('deviceIds', '设备资料必须至少选择一项适用设备范围');
    }
    return firstError;
  }

  if (targetStep === 2) {
    clearErrors(['recipients', 'departmentIds', 'jobIds', 'regionIds']);
    if (form.departmentIds.length === 0 && form.memberIds.length === 0) {
      setErr('recipients', '请至少选择一个目标部门或点选指定个人；空接收范围不会触发全员分发');
    }
    if (policyAllowedDeptIds.value) {
      const expanded = departmentTree(
        form.departmentIds,
        form.includeChildren,
        options.value?.departments ?? [],
      );
      const outOfScope = [...expanded].some((id) => !policyAllowedDeptIds.value!.has(id));
      if (outOfScope) {
        setErr('departmentIds', '目标部门超出所选策略限定的部门范围');
      }
    }
    if (!withinLimits(form.jobIds, policyJobIds.value))
      setErr('jobIds', '岗位条件不得超出所选策略范围');
    if (!withinLimits(form.regionIds, policyRegionIds.value))
      setErr('regionIds', '地区条件不得超出所选策略范围');
    if (!policyAudience.value.excludeIds.every((id) => form.excludeIds.includes(id)))
      setErr('recipients', '不得移除策略要求排除的人员');
    if (selectedPolicy.value?.audience) {
      const candidates = new Map(options.value?.people.map((person) => [person.id, person]));
      for (const id of form.memberIds) {
        const person = candidates.get(id);
        if (person && !acceptsPerson(person, selectedPolicy.value, policyAllowedDeptIds.value)) {
          setErr('recipients', '所选人员已超出策略允许范围，请重新选择');
          break;
        }
      }
    }
    return firstError;
  }

  if (targetStep === 3) {
    clearErrors([
      'required',
      'allowDownload',
      'partial',
      'hours',
      'startsAt',
      'endsAt',
      'responsibleId',
      'repeatReason',
    ]);
    if (p?.required && !form.required) {
      setErr('required', '该策略要求必须由本人签收，不可关闭必读签收');
    }
    if (p && !p.allowDownload && form.allowDownload) {
      setErr('allowDownload', '下载权限超出所选策略上限');
    }
    if (p && !p.partial && form.partial) {
      setErr('partial', '当前策略要求整批就绪，不可开启部分先发');
    }
    if (form.required && (!Number.isFinite(form.hours) || form.hours < 1 || form.hours > 8760)) {
      setErr('hours', '签收期限需在 1 至 8760 小时之间');
    }

    const nowMs = Date.now();
    const startsIso = parseDateTimeInZone(form.startsAt, tenantTz.value);
    const endsIso = parseDateTimeInZone(form.endsAt, tenantTz.value);
    const revStartsMs = selectedRevision.value?.startsAt
      ? Date.parse(selectedRevision.value.startsAt)
      : null;
    const revEndsMs = selectedRevision.value?.endsAt
      ? Date.parse(selectedRevision.value.endsAt)
      : null;

    if (startsIso) {
      const startMs = Date.parse(startsIso);
      if (startMs <= nowMs) {
        setErr('startsAt', '计划生效时刻已过，请选择将来时刻或留空立即执行');
      } else if (revStartsMs !== null && Number.isFinite(revStartsMs) && startMs < revStartsMs) {
        setErr('startsAt', '计划生效时刻不能早于源稿生效时间');
      }
    }

    if (endsIso && revEndsMs !== null && Number.isFinite(revEndsMs)) {
      if (Date.parse(endsIso) > revEndsMs) {
        setErr('endsAt', '授权截止时刻不能晚于源稿有效期');
      }
    }

    const effectiveStartMs = startsIso ? Date.parse(startsIso) : nowMs;
    const effectiveEndMs = endsIso
      ? Date.parse(endsIso)
      : revEndsMs !== null && Number.isFinite(revEndsMs)
        ? revEndsMs
        : null;

    if (effectiveEndMs !== null && effectiveEndMs <= effectiveStartMs) {
      setErr(
        'endsAt',
        startsIso ? '授权截止时刻必须晚于计划生效时刻' : '授权截止时刻必须晚于当前生效时刻',
      );
    } else if (
      form.required &&
      Number.isFinite(form.hours) &&
      form.hours >= 1 &&
      effectiveEndMs !== null &&
      effectiveStartMs + form.hours * 3600_000 > effectiveEndMs
    ) {
      const remainHours = Math.max(0, Math.floor((effectiveEndMs - effectiveStartMs) / 3600_000));
      const msg = `剩余有效期（约 ${remainHours} 小时）不足完整签收期限（${form.hours} 小时），请缩短签收期限或调整截止时刻`;
      setErr('hours', msg);
      if (endsIso) {
        fieldErrors.endsAt = msg;
      }
    }

    if (form.repeat && !form.required) {
      setErr('repeatReason', '普通通知无需重新要求签收');
    } else if (form.repeat && !form.repeatReason.trim()) {
      setErr('repeatReason', '启用重新要求签收时必须填写审批理由');
    }

    if (!form.responsibleId) {
      setErr('responsibleId', '请指定批次异常责任人');
    }
    return firstError;
  }

  return null;
}

async function validateAndFocusSteps(stepsToCheck: Array<1 | 2 | 3>): Promise<boolean> {
  let firstInvalid: WizardFieldKey | null = null;
  for (const s of stepsToCheck) {
    const errKey = validateStepFields(s);
    if (errKey && !firstInvalid) {
      firstInvalid = errKey;
    }
  }
  if (firstInvalid) {
    await focusField(firstInvalid);
    return false;
  }
  return true;
}

async function goStep(next: 1 | 2 | 3 | 4): Promise<void> {
  if (next < step.value) {
    step.value = next;
    return;
  }
  const toCheck: Array<1 | 2 | 3> = [];
  for (let s = step.value; s < next; s++) {
    toCheck.push(s as 1 | 2 | 3);
  }
  if (!(await validateAndFocusSteps(toCheck))) return;
  step.value = next;
}

function buildPayload() {
  const startsIso = parseDateTimeInZone(form.startsAt, tenantTz.value);
  const endsIso = parseDateTimeInZone(form.endsAt, tenantTz.value);
  const responsibleId = form.responsibleId || user.value?.id || 0;
  return {
    title: form.title.trim(),
    policyId: form.policyId,
    revisionId: form.revisionId,
    deviceIds: selectedRevision.value?.general ? [] : [...form.deviceIds],
    departmentIds: [...form.departmentIds],
    includeChildren: form.includeChildren,
    memberIds: [...form.memberIds],
    excludeIds: [...form.excludeIds],
    jobIds: [...form.jobIds],
    regionIds: [...form.regionIds],
    required: form.required,
    allowDownload: form.allowDownload,
    partial: form.partial,
    hours: form.required ? form.hours : 0,
    startsAt: startsIso,
    endsAt: endsIso,
    responsibleId,
    relatedId: form.relatedId ?? null,
    repeat: form.repeat,
    repeatReason: form.repeat ? form.repeatReason.trim() : null,
    version: activeBatchId.value ? draftVersion.value : undefined,
  };
}

function applyServerFieldErrors(fields?: Record<string, string>): void {
  if (!fields) return;
  let firstKey: WizardFieldKey | null = null;
  for (const [k, msg] of Object.entries(fields)) {
    const mapped =
      k === 'departmentIds' || k === 'memberIds'
        ? 'recipients'
        : ((k in FIELD_META ? k : null) as WizardFieldKey | null);
    if (mapped && msg) {
      fieldErrors[mapped] = msg;
      if (!firstKey) firstKey = mapped;
    }
  }
  if (firstKey) {
    void focusField(firstKey);
  }
}

async function runPreviewForDraft(batchId: number): Promise<void> {
  saving.value = true;
  previewing.value = true;
  submitError.value = null;
  try {
    if (!draftVersion.value) throw new Error('请刷新草稿后重新预览');
    const result = await previewBatch(batchId, draftVersion.value);
    if (batchId !== activeBatchId.value) return;
    previewFailedOnly.value = false;
    pushToast({
      tone: 'success',
      title: `已提交预览任务 #${result.jobId}`,
      description: '可以离开页面，稍后从同一批次查看结果。预览不会产生授权。',
    });
    await router.push(`/distribution/batches/${batchId}/preview`);
  } catch (err) {
    previewFailedOnly.value = true;
    const f = formatErrorMessage(err);
    submitError.value = {
      title: `草稿 #${batchId} 已保存，但生成影响预览失败`,
      code: f.code,
      message: `${f.message}（重试将复用草稿 #${batchId}，不会重复新建草稿）`,
      traceId: f.traceId,
    };
  } finally {
    previewing.value = false;
    saving.value = false;
  }
}

async function handleSave(runPreview: boolean): Promise<void> {
  if (saving.value) return;
  submitError.value = null;

  // 若草稿已保存且未再修改表单、仅上次预览失败，直接复用原草稿 id 重试预览
  if (runPreview && previewFailedOnly.value && !dirty.value && activeBatchId.value) {
    await runPreviewForDraft(activeBatchId.value);
    return;
  }

  if (!(await validateAndFocusSteps([1, 2, 3]))) return;

  saving.value = true;
  let savedId: number;
  try {
    const targetId = activeBatchId.value ?? undefined;
    const saved = await saveBatch(buildPayload(), targetId);
    savedId = saved.id;
    draftBatchId.value = savedId;

    const returnedVersion = (saved as { version?: unknown }).version;
    if (typeof returnedVersion === 'number' && Number.isFinite(returnedVersion)) {
      draftVersion.value = returnedVersion;
    } else if (targetId && typeof draftVersion.value === 'number') {
      draftVersion.value += 1;
    } else if (!targetId) {
      draftVersion.value = 1;
    } else {
      const fresh = await fetchBatchDetail(savedId);
      draftVersion.value = fresh.version;
    }

    dirty.value = false;
    previewFailedOnly.value = false;

    if (!routeBatchId.value || routeBatchId.value !== savedId) {
      await router.replace(`/distribution/batches/${savedId}/edit`);
    }
  } catch (err) {
    const f = formatErrorMessage(err);
    submitError.value = {
      title: '保存批次草稿失败',
      code: f.code,
      message: f.message,
      traceId: f.traceId,
    };
    applyServerFieldErrors(err instanceof ApiError ? err.fields : undefined);
    saving.value = false;
    return;
  }

  if (!runPreview) {
    saving.value = false;
    pushToast({ tone: 'success', title: '批次草稿已保存' });
    return;
  }

  // 草稿已落库并记下 id/version，独立执行预览；失败时保留草稿上下文供复用重试
  await runPreviewForDraft(savedId);
}

async function handleRetrySubmitError(): Promise<void> {
  if (previewFailedOnly.value && !dirty.value && activeBatchId.value) {
    await runPreviewForDraft(activeBatchId.value);
  } else {
    await handleSave(previewFailedOnly.value);
  }
}

watch(
  () => ({
    ...form,
    deviceIds: [...form.deviceIds],
    departmentIds: [...form.departmentIds],
    memberIds: [...form.memberIds],
    excludeIds: [...form.excludeIds],
    jobIds: [...form.jobIds],
    regionIds: [...form.regionIds],
  }),
  () => {
    if (initialized.value) {
      dirty.value = true;
      previewFailedOnly.value = false;
    }
  },
  { deep: true },
);

// 修改具体字段时即时清理对应错误提示
watch(
  () => form.title,
  () => clearErrors(['title']),
);
watch(
  () => [form.departmentIds.length, form.memberIds.length],
  () => {
    if (form.departmentIds.length > 0 || form.memberIds.length > 0) {
      clearErrors(['recipients', 'departmentIds']);
    }
  },
);
watch(
  () => [form.deviceIds.length],
  () => {
    if (form.deviceIds.length > 0) clearErrors(['deviceIds']);
  },
);
watch(
  () => [form.hours, form.startsAt, form.endsAt, form.required],
  () => clearErrors(['hours', 'startsAt', 'endsAt', 'required']),
);
watch(
  () => [form.repeat, form.repeatReason],
  () => clearErrors(['repeatReason']),
);

watch(selectedAssetId, () => {
  if (initialized.value) {
    dirty.value = true;
    previewFailedOnly.value = false;
  }
});

onMounted(() => {
  void initWizard();
});

onBeforeUnmount(() => {
  assetAbortController?.abort();
  revisionAbortController?.abort();
});
</script>

<template>
  <div>
    <div class="back-row">
      <button
        type="button"
        class="btn btn-ghost btn-sm"
        @click="router.push('/distribution/batches')"
      >
        <ArrowLeft :size="15" />
        <span>返回批次列表</span>
      </button>
    </div>

    <PageHeader
      :title="activeBatchId ? `编辑批次草稿 #${activeBatchId}` : '新建分发批次向导'"
      subtitle="按四步完成策略选择、对象圈定、交付约束与影响预览，保存草稿不产生授权或通知"
      code="B04"
    >
      <template #actions>
        <button
          type="button"
          class="btn btn-secondary"
          :disabled="saving || loading"
          @click="handleSave(false)"
        >
          <Save :size="15" />
          <span>保存草稿</span>
        </button>
        <button
          type="button"
          class="btn btn-primary"
          :disabled="saving || loading"
          @click="handleSave(true)"
        >
          <Eye :size="15" />
          <span>
            {{
              saving
                ? '处理中…'
                : previewFailedOnly && !dirty
                  ? '重试生成影响预览'
                  : '保存并生成影响预览'
            }}
          </span>
        </button>
      </template>
    </PageHeader>

    <div v-if="copiedBanner" class="copy-banner">
      <Copy :size="15" />
      <span>{{ copiedBanner }}</span>
    </div>

    <ErrorBanner
      v-if="loadError"
      :code="loadError.code"
      :message="loadError.message"
      :trace-id="loadError.traceId"
      @retry="initWizard"
    />

    <template v-else>
      <ErrorBanner
        v-if="submitError"
        style="margin-bottom: 14px"
        :title="submitError.title"
        :code="submitError.code"
        :message="submitError.message"
        :trace-id="submitError.traceId"
        @retry="handleRetrySubmitError"
      />

      <div v-if="previewing && draftBatchId" class="surface-card preview-progress" role="status">
        <strong>批次 #{{ draftBatchId }}</strong>
        <span>正在核对名单、机型和语种。离开后可以从批次列表继续查看。</span>
      </div>
      <!-- 步骤导航条 -->
      <nav class="stepper surface-card" aria-label="批次向导步骤">
        <button
          v-for="s in [
            { n: 1, title: '1. 策略与资料' },
            { n: 2, title: '2. 接收对象' },
            { n: 3, title: '3. 交付与排期' },
            { n: 4, title: '4. 核对并预览' },
          ]"
          :key="s.n"
          type="button"
          class="step-btn"
          :class="{ 'is-active': step === s.n, 'is-done': step > s.n }"
          @click="goStep(s.n as 1 | 2 | 3 | 4)"
        >
          <span class="step-dot">
            <Check v-if="step > s.n" :size="13" />
            <template v-else>{{ s.n }}</template>
          </span>
          <span>{{ s.title }}</span>
        </button>
      </nav>

      <div v-if="loading" class="surface-card pad-20">
        <div class="skeleton-bar" style="width: 45%; height: 18px" />
        <div class="skeleton-bar" style="width: 100%; height: 180px; margin-top: 16px" />
      </div>

      <!-- 第 1 步：策略模板、资产、已审源修订与关联批次 -->
      <section v-else-if="step === 1" class="surface-card pad-22 form-stack">
        <h2 class="sec-title">第一步：选择分发策略模板与已审源修订</h2>

        <div class="two-cols">
          <div>
            <label class="field-label" for="w-policy">
              分发策略模板（必选）<span class="field-required">*</span>
            </label>
            <select
              id="w-policy"
              v-model.number="form.policyId"
              class="field-select"
              :class="{ 'is-invalid': Boolean(fieldErrors.policyId) }"
              :aria-invalid="Boolean(fieldErrors.policyId)"
              :aria-describedby="fieldErrors.policyId ? 'err-policyId' : undefined"
              @change="applyPolicyDefaults"
            >
              <option :value="0" disabled>请先选择启用中的策略模板</option>
              <option v-for="p in activePolicies" :key="p.id" :value="p.id">
                {{ p.name }} (v{{ p.version }}) ·
                {{ p.required ? `必读 ${p.hours}h` : '普通通知' }}
              </option>
            </select>
            <p v-if="fieldErrors.policyId" id="err-policyId" class="field-error" role="alert">
              <AlertCircle :size="13" />
              <span>{{ fieldErrors.policyId }}</span>
            </p>
            <div v-else-if="selectedPolicy" class="field-hint">
              策略上限：{{ selectedPolicy.required ? '必读不可降级' : '可选必读' }} ·
              {{ selectedPolicy.allowDownload ? '允许下载' : '禁止下载' }} ·
              {{ selectedPolicy.partial ? '允许部分先发' : '要求整批就绪' }}
              <span v-if="selectedPolicy.audience">
                · 候选部门 {{ policyAudience.departmentIds.length }} 个 · 指定
                {{ policyAudience.memberIds.length }} 人 · 强制排除
                {{ policyAudience.excludeIds.length }} 人 · 限定设备
                {{ policyAudience.deviceIds.length || '不限' }}</span
              >
              <template v-if="selectedPolicy.description">
                — {{ selectedPolicy.description }}
              </template>
            </div>
          </div>

          <div>
            <label class="field-label" for="w-title">
              批次标题 <span class="field-required">*</span>
            </label>
            <input
              id="w-title"
              v-model="form.title"
              class="field-input"
              :class="{ 'is-invalid': Boolean(fieldErrors.title) }"
              :aria-invalid="Boolean(fieldErrors.title)"
              :aria-describedby="fieldErrors.title ? 'err-title' : undefined"
              maxlength="140"
              placeholder="例如：C200 B型 V3 调试手册换版发放"
            />
            <p v-if="fieldErrors.title" id="err-title" class="field-error" role="alert">
              <AlertCircle :size="13" />
              <span>{{ fieldErrors.title }}</span>
            </p>
          </div>
        </div>

        <div class="two-cols">
          <div>
            <label class="field-label" for="w-asset">
              选择资产 <span class="field-required">*</span>
            </label>
            <form class="asset-search-bar" @submit.prevent="handleAssetSearch">
              <input
                id="w-asset-search"
                v-model="assetSearchInput"
                type="search"
                class="field-input asset-search-input"
                placeholder="按编号、名称或标签检索，回车提交"
                aria-label="按编号、名称或标签检索资产"
              />
              <button type="submit" class="btn btn-secondary btn-sm" :disabled="assetLoading">
                <Search :size="13" />
                <span>检索</span>
              </button>
              <button
                v-if="assetSearchInput || assetQuery"
                type="button"
                class="btn btn-ghost btn-sm"
                :disabled="assetLoading"
                @click="handleClearAssetSearch"
              >
                <X :size="13" />
                <span>清空</span>
              </button>
            </form>
            <select
              id="w-asset"
              v-model.number="selectedAssetId"
              class="field-select"
              @change="handleAssetSelectChange"
            >
              <option :value="0">请选择资产（清空将重置修订与设备）</option>
              <option v-for="a in assetOptions" :key="a.id" :value="a.id">
                {{ a.label }}
              </option>
            </select>
            <div class="asset-pager">
              <span v-if="assetLoadError" class="asset-pager-err" role="alert">
                {{ assetLoadError }}
                <button
                  type="button"
                  class="link-retry"
                  @click="loadAssetPage(assetPage, assetQuery)"
                >
                  重试
                </button>
              </span>
              <span v-else class="field-hint asset-range">{{ assetRangeText }}</span>
              <div v-if="assetTotalPages > 1" class="asset-pager-btns">
                <button
                  type="button"
                  class="btn btn-ghost btn-sm"
                  aria-label="资产上一页"
                  :disabled="assetLoading || assetPage <= 1"
                  @click="goAssetPage(assetPage - 1)"
                >
                  <ChevronLeft :size="14" />
                  <span>上一页</span>
                </button>
                <button
                  type="button"
                  class="btn btn-ghost btn-sm"
                  aria-label="资产下一页"
                  :disabled="assetLoading || assetPage >= assetTotalPages"
                  @click="goAssetPage(assetPage + 1)"
                >
                  <span>下一页</span>
                  <ChevronRight :size="14" />
                </button>
              </div>
            </div>
          </div>

          <div>
            <label class="field-label" for="w-rev">
              已通过技术审核的源修订 <span class="field-required">*</span>
            </label>
            <select
              id="w-rev"
              v-model.number="form.revisionId"
              class="field-select"
              :class="{ 'is-invalid': Boolean(fieldErrors.revisionId) }"
              :aria-invalid="Boolean(fieldErrors.revisionId)"
              :aria-describedby="fieldErrors.revisionId ? 'err-revisionId' : undefined"
              :disabled="revisionLoading || approvedRevisions.length === 0"
              @change="handleRevisionChange"
            >
              <option :value="0" disabled>
                {{
                  revisionLoading
                    ? '正在加载资产修订…'
                    : !selectedAssetId
                      ? '请先选择资产'
                      : revisionLoadError
                        ? '修订加载失败，请重试'
                        : approvedRevisions.length > 1
                          ? `共 ${approvedRevisions.length} 个已审修订，请明确选择目标修订`
                          : approvedRevisions.length === 1
                            ? '请选择已审源修订'
                            : '该资产尚无已审核通过的源修订版'
                }}
              </option>
              <option v-for="r in approvedRevisions" :key="r.id" :value="r.id">
                V{{ r.number }} · {{ r.general ? '通用资料' : r.devices.join('、') }} ·
                {{ formatLanguageLabel(r.language) }}
              </option>
            </select>
            <p v-if="fieldErrors.revisionId" id="err-revisionId" class="field-error" role="alert">
              <AlertCircle :size="13" />
              <span>{{ fieldErrors.revisionId }}</span>
            </p>
            <p v-else-if="revisionLoadError" class="field-error" role="alert">
              <AlertCircle :size="13" />
              <span>
                修订加载失败：{{ revisionLoadError }}
                <button
                  type="button"
                  class="link-retry"
                  @click="loadAssetRevisions(selectedAssetId)"
                >
                  重试
                </button>
              </span>
            </p>
            <div v-else-if="approvedRevisions.length > 1 && !form.revisionId" class="field-hint">
              该资产有
              {{ approvedRevisions.length }}
              个已审核通过的修订版，请手动选择目标修订（不自动默认最新版）。
            </div>
          </div>
        </div>

        <div v-if="selectedRevision" class="rev-preview-box">
          <div class="rev-meta-row">
            <strong>所选源修订 V{{ selectedRevision.number }} 语种就绪情况：</strong>
            <StatusBadge
              :label="`源语种 ${formatLanguageLabel(selectedRevision.language)}：已通过`"
              tone="success"
            />
            <StatusBadge
              v-for="t in selectedRevision.translations"
              :key="t.id"
              :label="`${formatLanguageLabel(t.language)}：${formatStatusBadge(t.status).label}`"
              :tone="formatStatusBadge(t.status).tone"
            />
          </div>
          <div v-if="selectedRevision.changeNote" class="muted" style="margin-top: 6px">
            变更摘要：{{ selectedRevision.changeNote }}
          </div>
        </div>

        <div
          v-if="selectedRevision && !selectedRevision.general"
          id="w-devices"
          tabindex="-1"
          class="field-group"
          :class="{ 'group-invalid': Boolean(fieldErrors.deviceIds) }"
        >
          <span class="field-label">
            本次替换/发放的适用设备（按所选已审修订加载）<span class="field-required">*</span>
          </span>
          <div class="pill-picks">
            <label v-for="d in availableDevices" :key="d.id" class="pick-pill">
              <input
                type="checkbox"
                :checked="form.deviceIds.includes(d.id)"
                @change="toggleId(form.deviceIds, d.id)"
              />
              <span>{{ d.name }} ({{ d.code }})</span>
            </label>
          </div>
          <p v-if="fieldErrors.deviceIds" class="field-error" role="alert">
            <AlertCircle :size="13" />
            <span>{{ fieldErrors.deviceIds }}</span>
          </p>
        </div>

        <div v-if="selectedAssetId">
          <label class="field-label" for="w-related"
            >关联历史批次（可选，仅同资产已送审批次）</label
          >
          <select id="w-related" v-model="form.relatedId" class="field-select">
            <option :value="null">不关联历史批次</option>
            <option v-for="b in relatedBatchOptions" :key="b.id" :value="b.id">
              {{ b.code }} · {{ b.title }}（{{ formatStatusBadge(b.status).label }}）
            </option>
          </select>
          <div class="field-hint">
            适用于新入职/调岗补发或纠错重发场景，便于追溯关联原批次记录。
          </div>
        </div>
      </section>

      <!-- 第 2 步：接收对象（部门+下级、点选个人、排除、岗位、地区） -->
      <section v-else-if="step === 2" class="surface-card pad-22 form-stack">
        <h2 class="sec-title">第二步：配置接收对象与排除范围</h2>
        <p class="muted" style="margin: -6px 0 0">
          候选范围取部门与指定个人的并集并按稳定成员 ID
          去重；跨条件组同时满足，明确排除优先。空接收范围禁止提交，绝不触发全员分发。
        </p>

        <div
          id="w-recipients"
          tabindex="-1"
          class="recipients-guard"
          :class="{ 'group-invalid': Boolean(fieldErrors.recipients) }"
        >
          <p v-if="fieldErrors.recipients" id="err-recipients" class="field-error" role="alert">
            <AlertCircle :size="13" />
            <span>{{ fieldErrors.recipients }}</span>
          </p>

          <div v-if="options" id="w-departments" tabindex="-1">
            <div class="label-row">
              <span class="field-label">
                目标部门
                <span v-if="policyAllowedDeptIds" class="lock-hint">
                  <Lock :size="12" /> 受策略部门上限约束
                </span>
              </span>
              <label class="inline-check">
                <input
                  v-model="form.includeChildren"
                  type="checkbox"
                  :disabled="selectedPolicy?.audience?.includeChildren === false"
                />
                <span>包含所选部门的下级子部门</span>
              </label>
            </div>
            <div class="pill-picks">
              <label
                v-for="d in options.departments.filter((x) => x.active)"
                :key="d.id"
                class="pick-pill"
                :class="{ 'is-disabled': policyAllowedDeptIds && !policyAllowedDeptIds.has(d.id) }"
              >
                <input
                  type="checkbox"
                  :checked="form.departmentIds.includes(d.id)"
                  :disabled="Boolean(policyAllowedDeptIds && !policyAllowedDeptIds.has(d.id))"
                  @change="toggleId(form.departmentIds, d.id)"
                />
                <span>{{ d.name }}</span>
              </label>
            </div>
            <p v-if="fieldErrors.departmentIds" class="field-error" role="alert">
              <AlertCircle :size="13" />
              <span>{{ fieldErrors.departmentIds }}</span>
            </p>
          </div>
        </div>

        <div v-if="options" class="two-cols">
          <div id="w-jobs" tabindex="-1">
            <span class="field-label">
              限定岗位（可选，多选取任一）
              <span v-if="policyJobIds.length" class="lock-hint">
                <Lock :size="12" />
                {{ policyJobIds.length === 1 ? '已由策略锁定岗位' : '可在策略范围内收紧' }}
              </span>
            </span>
            <div class="pill-picks">
              <label
                v-for="j in options.jobs.filter((x) => x.active)"
                :key="j.id"
                class="pick-pill"
                :class="{
                  'is-disabled': policyJobIds.length > 0 && !policyJobIds.includes(j.id),
                }"
              >
                <input
                  type="checkbox"
                  :checked="form.jobIds.includes(j.id)"
                  :disabled="lockedChoice(j.id, policyJobIds)"
                  @change="toggleId(form.jobIds, j.id)"
                />
                <span>{{ j.name }}</span>
              </label>
            </div>
            <p v-if="fieldErrors.jobIds" class="field-error" role="alert">
              <AlertCircle :size="13" />
              <span>{{ fieldErrors.jobIds }}</span>
            </p>
          </div>

          <div id="w-regions" tabindex="-1">
            <span class="field-label">{{
              policyRegionIds.length ? '限定地区（仅可收紧）' : '限定地区（可选，多选取任一）'
            }}</span>
            <div class="pill-picks">
              <label
                v-for="r in options.regions.filter((x) => x.active)"
                :key="r.id"
                class="pick-pill"
              >
                <input
                  type="checkbox"
                  :checked="form.regionIds.includes(r.id)"
                  :disabled="lockedChoice(r.id, policyRegionIds)"
                  @change="toggleId(form.regionIds, r.id)"
                />
                <span>{{ r.name }}</span>
              </label>
            </div>
            <p v-if="fieldErrors.regionIds" class="field-error" role="alert">
              {{ fieldErrors.regionIds }}
            </p>
          </div>
        </div>

        <div v-if="options" class="two-cols">
          <div class="picker-panel">
            <div class="picker-head">
              <strong>点选指定个人（已选 {{ form.memberIds.length }}）</strong>
              <input
                v-model="memberSearch"
                type="search"
                class="field-input mini-search"
                placeholder="搜工号/姓名…"
              />
            </div>
            <div class="picker-list">
              <label v-for="p in filteredMemberPeople" :key="p.id" class="picker-row">
                <input
                  type="checkbox"
                  :checked="form.memberIds.includes(p.id)"
                  @change="toggleId(form.memberIds, p.id)"
                />
                <span>
                  {{ p.name }} <span class="mono muted">({{ p.employeeNo }})</span>
                  <span class="muted"> · {{ p.department }}</span>
                </span>
              </label>
            </div>
          </div>

          <div class="picker-panel">
            <div class="picker-head">
              <strong>明确排除人员（已排除 {{ form.excludeIds.length }}）</strong>
              <input
                v-model="excludeSearch"
                type="search"
                class="field-input mini-search"
                placeholder="搜工号/姓名…"
              />
            </div>
            <div class="picker-list">
              <label v-for="p in filteredExcludePeople" :key="p.id" class="picker-row">
                <input
                  type="checkbox"
                  :checked="form.excludeIds.includes(p.id)"
                  :disabled="policyAudience.excludeIds.includes(p.id)"
                  @change="toggleId(form.excludeIds, p.id)"
                />
                <span>
                  {{ p.name }} <span class="mono muted">({{ p.employeeNo }})</span>
                  <span v-if="policyAudience.excludeIds.includes(p.id)"> · 策略强制排除</span>
                  <span class="muted"> · {{ p.department }}</span>
                </span>
              </label>
            </div>
          </div>
        </div>
      </section>

      <!-- 第 3 步：交付要求、企业时区排期与单独批准重新签收 -->
      <section v-else-if="step === 3" class="surface-card pad-22 form-stack">
        <h2 class="sec-title">第三步：交付权限、生效计划与重新签收要求</h2>

        <div class="two-cols">
          <div>
            <label class="option-card" :class="{ 'is-disabled': policyLocksRequired }">
              <input
                id="w-required"
                v-model="form.required"
                type="checkbox"
                :disabled="policyLocksRequired"
              />
              <div>
                <strong>必读并要求主动签收</strong>
                <div class="muted">
                  {{
                    policyLocksRequired
                      ? '当前策略已锁定必读签收，不可降级为普通通知。'
                      : '生成个人签收待办与逾期升级提醒；关闭则为普通站内通知。'
                  }}
                </div>
              </div>
            </label>
            <p v-if="fieldErrors.required" class="field-error" role="alert">
              <AlertCircle :size="13" />
              <span>{{ fieldErrors.required }}</span>
            </p>
          </div>
          <div>
            <label class="option-card" :class="{ 'is-disabled': policyForbidsDownload }">
              <input
                id="w-allow-download"
                v-model="form.allowDownload"
                type="checkbox"
                :disabled="policyForbidsDownload"
              />
              <div>
                <strong>允许下载阅读件</strong>
                <div class="muted">
                  {{
                    policyForbidsDownload
                      ? '当前策略禁止下载阅读件，批次不可放开下载权限。'
                      : '仅限已审阅读件，严禁通过分发下发源稿或授予转授权。'
                  }}
                </div>
              </div>
            </label>
            <p v-if="fieldErrors.allowDownload" class="field-error" role="alert">
              <AlertCircle :size="13" />
              <span>{{ fieldErrors.allowDownload }}</span>
            </p>
          </div>
          <div>
            <label class="option-card" :class="{ 'is-disabled': policyForbidsPartial }">
              <input
                id="w-partial"
                v-model="form.partial"
                type="checkbox"
                :disabled="policyForbidsPartial"
              />
              <div>
                <strong>允许缺译时部分先发</strong>
                <div class="muted">
                  {{
                    policyForbidsPartial
                      ? '当前策略要求整批就绪，不可开启部分先发。'
                      : '勾选后已审语种先发、缺译暂缓；取消勾选则整批等待。'
                  }}
                </div>
              </div>
            </label>
            <p v-if="fieldErrors.partial" class="field-error" role="alert">
              <AlertCircle :size="13" />
              <span>{{ fieldErrors.partial }}</span>
            </p>
          </div>
          <div v-if="form.required">
            <label class="field-label" for="w-hours">
              签收期限（获发后 1–8760 小时）<span class="field-required">*</span>
            </label>
            <input
              id="w-hours"
              v-model.number="form.hours"
              type="number"
              min="1"
              max="8760"
              class="field-input"
              :class="{ 'is-invalid': Boolean(fieldErrors.hours) }"
              :aria-invalid="Boolean(fieldErrors.hours)"
              :aria-describedby="fieldErrors.hours ? 'err-hours' : undefined"
            />
            <p v-if="fieldErrors.hours" id="err-hours" class="field-error" role="alert">
              <AlertCircle :size="13" />
              <span>{{ fieldErrors.hours }}</span>
            </p>
          </div>
        </div>

        <div class="tz-callout">
          <strong>排期录入时区：{{ tenantTz }}</strong>
          <span class="muted">
            （按企业默认时区解释并转为确定时刻存储；展示时按您个人时区
            {{ user?.timezone || tenantTz }} 呈现。计划生效时刻留空表示批准后立即执行。）
          </span>
        </div>

        <div class="two-cols">
          <div>
            <label class="field-label" for="w-start">
              计划生效时刻（{{ tenantTz }}，留空 = 立即执行）
            </label>
            <input
              id="w-start"
              v-model="form.startsAt"
              type="datetime-local"
              class="field-input"
              :class="{ 'is-invalid': Boolean(fieldErrors.startsAt) }"
              :aria-invalid="Boolean(fieldErrors.startsAt)"
              :aria-describedby="fieldErrors.startsAt ? 'err-startsAt' : undefined"
            />
            <p v-if="fieldErrors.startsAt" id="err-startsAt" class="field-error" role="alert">
              <AlertCircle :size="13" />
              <span>{{ fieldErrors.startsAt }}</span>
            </p>
            <div v-else-if="form.startsAt" class="field-hint mono">
              将按 {{ tenantTz }} 解释为：{{
                formatDateTime(parseDateTimeInZone(form.startsAt, tenantTz), user?.timezone)
              }}（您的展示时区）
            </div>
          </div>
          <div>
            <label class="field-label" for="w-end">
              授权截止时刻（{{ tenantTz }}，可选，不得超出资料有效期）
            </label>
            <input
              id="w-end"
              v-model="form.endsAt"
              type="datetime-local"
              class="field-input"
              :class="{ 'is-invalid': Boolean(fieldErrors.endsAt) }"
              :aria-invalid="Boolean(fieldErrors.endsAt)"
              :aria-describedby="fieldErrors.endsAt ? 'err-endsAt' : undefined"
            />
            <p v-if="fieldErrors.endsAt" id="err-endsAt" class="field-error" role="alert">
              <AlertCircle :size="13" />
              <span>{{ fieldErrors.endsAt }}</span>
            </p>
          </div>
        </div>

        <div v-if="options">
          <label class="field-label" for="w-resp">
            批次异常责任人 <span class="field-required">*</span>
          </label>
          <select
            id="w-resp"
            v-model.number="form.responsibleId"
            class="field-select"
            :class="{ 'is-invalid': Boolean(fieldErrors.responsibleId) }"
            :aria-invalid="Boolean(fieldErrors.responsibleId)"
          >
            <option :value="0" disabled>请选择具备分发跟踪权限的异常责任人</option>
            <option
              v-for="item in responsibleCandidates"
              :key="item.person.id"
              :value="item.person.id"
            >
              {{ item.person.name }}（{{ item.person.employeeNo }} · {{ item.person.department
              }}{{ item.needsRecheck ? ' · 历史已选，需复核跟踪权限' : '' }}）
            </option>
          </select>
          <p v-if="fieldErrors.responsibleId" class="field-error" role="alert">
            <AlertCircle :size="13" />
            <span>{{ fieldErrors.responsibleId }}</span>
          </p>
          <div v-else class="field-hint">
            已筛选具备分发跟踪（track）资格的候选人（如分发专员、审批人、主管），提交时由服务端复核部门管理范围。
          </div>
        </div>

        <div class="repeat-box">
          <label class="inline-check">
            <input v-model="form.repeat" type="checkbox" :disabled="!form.required" />
            <strong>对已持有同一文件有效授权的人员重新要求签收（需审批人单独批准）</strong>
          </label>
          <div v-if="form.repeat" style="margin-top: 10px">
            <label class="field-label" for="w-repeat-reason">
              重新要求签收理由 <span class="field-required">*</span>
            </label>
            <textarea
              id="w-repeat-reason"
              v-model="form.repeatReason"
              class="field-textarea"
              :class="{ 'is-invalid': Boolean(fieldErrors.repeatReason) }"
              :aria-invalid="Boolean(fieldErrors.repeatReason)"
              rows="2"
              placeholder="例如：年度合规复训，需历史已签人员再次确认本版本"
            />
            <p v-if="fieldErrors.repeatReason" class="field-error" role="alert">
              <AlertCircle :size="13" />
              <span>{{ fieldErrors.repeatReason }}</span>
            </p>
          </div>
        </div>
      </section>

      <!-- 第 4 步：核对摘要并进入影响预览 -->
      <section v-else class="surface-card pad-22 form-stack">
        <h2 class="sec-title">第四步：核对规则摘要并生成逐人影响预览</h2>
        <div class="review-grid">
          <div>
            <span>批次标题</span><strong>{{ form.title }}</strong>
          </div>
          <div>
            <span>策略模板</span
            ><strong>{{ selectedPolicy?.name }} (v{{ selectedPolicy?.version }})</strong>
          </div>
          <div>
            <span>资产与修订</span
            ><strong
              >{{ assetDetail?.code }} {{ assetDetail?.title }} · V{{
                selectedRevision?.number
              }}</strong
            >
          </div>
          <div>
            <span>适用设备</span>
            <strong>
              {{
                selectedRevision?.general
                  ? '通用资料'
                  : availableDevices
                      .filter((d) => form.deviceIds.includes(d.id))
                      .map((d) => d.name)
                      .join('、')
              }}
            </strong>
          </div>
          <div>
            <span>候选范围</span>
            <strong>
              部门 {{ form.departmentIds.length }} 个（{{
                form.includeChildren ? '含子部门' : '仅直属'
              }}）· 点选个人 {{ form.memberIds.length }} 人 · 排除 {{ form.excludeIds.length }} 人
            </strong>
          </div>
          <div>
            <span>交付与缺口</span>
            <strong>
              {{ form.required ? `必读 ${form.hours}h` : '普通通知' }} ·
              {{ form.allowDownload ? '允许下载' : '禁止下载' }} ·
              {{ form.partial ? '部分先发' : '整批等待' }}
            </strong>
          </div>
          <div>
            <span>计划生效时刻（按 {{ tenantTz }} 解释）</span>
            <strong class="mono">
              {{
                form.startsAt
                  ? formatDateTime(parseDateTimeInZone(form.startsAt, tenantTz), user?.timezone)
                  : '批准后立即执行'
              }}
            </strong>
          </div>
          <div>
            <span>关联历史批次</span>
            <strong>
              {{
                form.relatedId
                  ? (relatedBatchOptions.find((b) => b.id === form.relatedId)?.code ??
                    `批次 #${form.relatedId}`)
                  : '无'
              }}
            </strong>
          </div>
          <div>
            <span>重新要求签收</span>
            <strong>{{
              form.repeat ? `是（${form.repeatReason}）` : '否（默认跳过已有相同义务）'
            }}</strong>
          </div>
        </div>
      </section>

      <!-- 底部步骤切换栏 -->
      <div class="wizard-foot">
        <button
          type="button"
          class="btn btn-secondary"
          :disabled="step === 1"
          @click="goStep((step - 1) as 1 | 2 | 3)"
        >
          <ArrowLeft :size="15" />
          <span>上一步</span>
        </button>

        <div class="foot-right">
          <button
            type="button"
            class="btn btn-secondary"
            :disabled="saving || loading"
            @click="handleSave(false)"
          >
            <Save :size="15" />
            <span>暂存草稿</span>
          </button>
          <button
            v-if="step < 4"
            type="button"
            class="btn btn-primary"
            @click="goStep((step + 1) as 2 | 3 | 4)"
          >
            <span>下一步</span>
            <ArrowRight :size="15" />
          </button>
          <button
            v-else
            type="button"
            class="btn btn-primary"
            :disabled="saving"
            @click="handleSave(true)"
          >
            <Eye :size="15" />
            <span>
              {{
                saving
                  ? '正在生成预览…'
                  : previewFailedOnly && !dirty
                    ? '重试进入影响预览'
                    : '保存并进入影响预览'
              }}
            </span>
          </button>
        </div>
      </div>
    </template>
  </div>
</template>

<style scoped>
.preview-progress {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  padding: 12px 16px;
  margin-bottom: 14px;
  color: var(--ink-secondary);
}
.preview-progress strong {
  color: var(--ink);
}

.back-row {
  margin-bottom: 10px;
}

.copy-banner {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 10px 14px;
  margin-bottom: 14px;
  border-radius: var(--radius-sm);
  background: var(--accent-soft);
  border: 1px solid var(--accent-border);
  color: var(--accent);
  font-size: 13px;
}

.stepper {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 8px;
  padding: 10px;
  margin-bottom: 16px;
}

.step-btn {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 9px 12px;
  border-radius: var(--radius-sm);
  border: 1px solid transparent;
  background: transparent;
  color: var(--ink-secondary);
  font-size: 13px;
  font-weight: 500;
  text-align: left;
}

.step-btn.is-active {
  background: var(--accent-soft);
  border-color: var(--accent-border);
  color: var(--accent);
  font-weight: 600;
}

.step-btn.is-done {
  color: var(--tone-success-fg);
}

.step-dot {
  width: 22px;
  height: 22px;
  border-radius: 50%;
  background: var(--bg-subtle);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  font-size: 12px;
  font-weight: 600;
  flex-shrink: 0;
}

.step-btn.is-active .step-dot {
  background: var(--accent);
  color: #ffffff;
}

.step-btn.is-done .step-dot {
  background: var(--tone-success-bg);
  color: var(--tone-success-fg);
}

.pad-20 {
  padding: 20px;
}

.pad-22 {
  padding: 22px;
}

.sec-title {
  margin: 0;
  font-size: 16px;
  font-weight: 600;
}

.form-stack {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.two-cols {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 14px;
}

.label-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.lock-hint {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  margin-left: 6px;
  font-size: 11.5px;
  color: var(--accent);
  font-weight: 500;
}

.inline-check {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  font-size: 13px;
}

.is-invalid {
  border-color: var(--tone-danger-fg) !important;
  box-shadow: 0 0 0 2px rgba(220, 38, 38, 0.12);
}

.group-invalid {
  padding: 10px 12px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--tone-danger-border);
  background: var(--tone-danger-bg);
}

.field-error {
  margin: 5px 0 0;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 12px;
  color: var(--tone-danger-fg);
  font-weight: 500;
}

.rev-preview-box {
  padding: 12px 14px;
  border-radius: var(--radius-sm);
  background: var(--bg-subtle);
  border: 1px solid var(--border-subtle);
}

.rev-meta-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  font-size: 13px;
}

.pill-picks {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 6px;
}

.pick-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 5px 11px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--border-default);
  background: var(--bg-surface);
  font-size: 12.5px;
  cursor: pointer;
}

.pick-pill.is-disabled,
.option-card.is-disabled {
  opacity: 0.62;
  cursor: not-allowed;
  background: var(--bg-subtle);
}

.picker-panel {
  border: 1px solid var(--border-default);
  border-radius: var(--radius-md);
  overflow: hidden;
}

.picker-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 10px 12px;
  background: var(--bg-subtle);
  border-bottom: 1px solid var(--border-subtle);
  font-size: 13px;
}

.mini-search {
  width: 150px;
  height: 30px;
  font-size: 12.5px;
}

.picker-list {
  max-height: 220px;
  overflow-y: auto;
  padding: 6px 10px;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.picker-row {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 5px 4px;
  font-size: 13px;
  cursor: pointer;
}

.option-card {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 12px 14px;
  border: 1px solid var(--border-default);
  border-radius: var(--radius-sm);
  cursor: pointer;
}

.tz-callout {
  padding: 10px 14px;
  border-radius: var(--radius-sm);
  background: var(--bg-subtle);
  border: 1px solid var(--border-subtle);
  font-size: 12.5px;
}

.repeat-box {
  padding: 14px 16px;
  border-radius: var(--radius-sm);
  background: var(--tone-warning-bg);
  border: 1px solid var(--tone-warning-border);
}

.review-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
  font-size: 13.5px;
}

.review-grid > div {
  padding: 12px 14px;
  border-radius: var(--radius-sm);
  background: var(--bg-subtle);
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.review-grid span {
  font-size: 12px;
  color: var(--ink-muted);
}

.wizard-foot {
  margin-top: 16px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.foot-right {
  display: flex;
  gap: 10px;
}

.muted {
  font-size: 12.5px;
  color: var(--ink-muted);
}

.asset-search-bar {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-bottom: 6px;
}

.asset-search-input {
  flex: 1 1 auto;
  min-width: 0;
  height: 32px;
  font-size: 12.5px;
}

.asset-pager {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
  margin-top: 6px;
}

.asset-range {
  margin-top: 0;
}

.asset-pager-btns {
  display: flex;
  align-items: center;
  gap: 4px;
}

.asset-pager-err {
  font-size: 12px;
  color: var(--tone-danger-fg);
}

.link-retry {
  margin-left: 6px;
  padding: 0;
  border: none;
  background: transparent;
  color: var(--accent);
  font-size: 12px;
  font-weight: 600;
  text-decoration: underline;
  cursor: pointer;
}

@media (max-width: 820px) {
  .stepper,
  .two-cols,
  .review-grid {
    grid-template-columns: 1fr;
  }
}
</style>
