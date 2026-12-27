<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import {
  AlertTriangle,
  ArrowLeft,
  BellRing,
  CheckCircle2,
  Eye,
  GitCompare,
  RefreshCw,
  RotateCcw,
  Send,
  ShieldOff,
  StopCircle,
  X,
} from 'lucide-vue-next';
import {
  closeBatch,
  discardBatch,
  executeBatchRecall,
  fetchBatchDetail,
  fetchBatchProgress,
  fetchPreviewJob,
  previewBatch,
  previewBatchRecall,
  remindBatchRows,
  retryBatchRows,
  stopBatch,
  submitBatch,
  supplementBatchRows,
} from '@/api/distribution';
import BatchExportButton from '@/components/distribution/BatchExportButton.vue';
import { matchesMetric, matchesReportKeyword } from '@/utils/batchMetrics';
import {
  exceptionText,
  reminderSummary,
  trackingFields,
  updateTracking,
  type TrackingField,
  type TrackingQuery,
} from '@/components/distribution/batchTracking';
import BatchMetricsStrip, {
  type BatchMetricFilter,
} from '@/components/distribution/BatchMetricsStrip.vue';
import EmptyState from '@/components/common/EmptyState.vue';
import ErrorBanner from '@/components/common/ErrorBanner.vue';
import PaginationBar from '@/components/common/PaginationBar.vue';
import SlideDrawer from '@/components/common/SlideDrawer.vue';
import StatusBadge from '@/components/common/StatusBadge.vue';
import { useAsyncState } from '@/composables/useAsyncState';
import { requestConfirm } from '@/composables/useConfirm';
import { pushToast } from '@/composables/useToast';
import { useAuth } from '@/stores/auth';
import type {
  BatchDetail,
  BatchMetric,
  BatchRow,
  BatchStats,
  RecallPreviewResult,
} from '@/types/domain';
import { formatErrorMessage } from '@/utils/errors';
import {
  formatBatchImpact,
  formatDateTime,
  formatLanguageLabel,
  formatServerPercent,
  formatStatusBadge,
} from '@/utils/format';

type BatchDetailModel = BatchDetail & {
  canViewApproval?: boolean;
};

const route = useRoute();
const router = useRouter();
const { user } = useAuth();

const batchId = computed(() => Number(route.params.id));
const detailState = useAsyncState<BatchDetailModel>();

// 严格按服务端权限位判定，绝不把仅查看/审批/催办身份当作管理编辑者
const canManage = computed(() => Boolean(detailState.data.value?.canManage));
const canDisable = computed(() => Boolean(detailState.data.value?.canDisable));
const canRemind = computed(() => Boolean(detailState.data.value?.canRemind));
const canRecallAny = computed(() => canManage.value || canDisable.value);
const canViewApproval = computed(() =>
  Boolean(detailState.data.value?.canViewApproval && detailState.data.value?.approvalId),
);
const canEditDraft = computed(
  () => canManage.value && ['DRAFT', 'RESCHEDULE'].includes(detailState.data.value?.status ?? ''),
);
const isPreExecution = computed(() =>
  ['DRAFT', 'RESCHEDULE', 'REVIEW', 'SCHEDULED', 'DISCARDED'].includes(
    detailState.data.value?.status ?? '',
  ),
);

const statUnit = ref<'obligations' | 'people'>('obligations');
const wholeBatch = computed(() => detailState.data.value?.batchTotals ?? detailState.data.value);
const activeStats = computed<BatchStats | null>(() => {
  const d = detailState.data.value;
  if (!d) return null;
  if (statUnit.value === 'people' && d.personStats) return d.personStats;
  return d.obligationStats ?? d.stats;
});

type FilterKey =
  BatchMetricFilter | 'NOTICE_FAILED' | 'NOW' | 'ORIGINAL' | 'CURRENT' | 'OVERDUE' | 'CANCELLED';
const filterMetric: Record<FilterKey, BatchMetric | ''> = {
  ALL: '',
  ORIGINAL: 'original',
  CURRENT: 'current',
  OVERDUE: 'overdue',
  CANCELLED: 'cancelled',
  READY: 'ready',
  HELD: 'held',
  KEEP: 'kept',
  EXCLUDE: 'excluded',
  BLOCK: 'blocked',
  FAILED: 'failed',
  NOTICE_FAILED: 'noticeFailed',
  REMIND: 'toRemind',
  NOW: 'remindNow',
  UNSIGNED: 'unsigned',
  SIGNED: 'signed',
  DELIVERED: 'delivered',
  RECALLED: 'recalled',
};

const rowFilter = ref<FilterKey>('ALL');
const filters = ref<TrackingQuery>({});
const query = computed(() => ({ ...filters.value, unit: statUnit.value }));
const fields = computed(() => trackingFields(detailState.data.value?.filterOptions));
const searchQuery = ref('');
const showPrevDiff = ref(false);
const page = ref(1);
const pageSize = ref(20);
const tableScrollRef = ref<HTMLElement | null>(null);
const selectedIds = ref<number[]>([]);
const activeRow = ref<BatchRow | null>(null);
const actionBusy = ref(false);

// 提交审批抽屉
const submitDrawerOpen = ref(false);
const submitForm = reactive({
  reviewerId: 0,
  confirmGaps: false,
  note: '',
});

// 缺译补发抽屉
const supplementDrawerOpen = ref(false);
const supplementOverrideIds = ref<number[] | null>(null);
const supplementScope = ref('');
const supplementForm = reactive({
  reviewerId: 0,
  note: '',
});

// 定向撤回抽屉
const recallDrawerOpen = ref(false);
const recallOverrideIds = ref<number[] | null>(null);
const recallForm = reactive<{
  type: 'WRONG_TARGET' | 'BAD_FILE';
  reason: string;
  preview: RecallPreviewResult | null;
}>({
  type: 'WRONG_TARGET',
  reason: '',
  preview: null,
});

const approverCandidates = computed(() => detailState.data.value?.approvers ?? []);

const previousRowMap = computed<Map<string, BatchRow>>(() => {
  const map = new Map<string, BatchRow>();
  for (const r of detailState.data.value?.previousRows ?? []) {
    map.set(`${r.memberId}-${r.deviceId ?? r.device}-${r.language ?? ''}`, r);
  }
  return map;
});

function rowDiffLabel(row: BatchRow): string | null {
  if (!showPrevDiff.value || previousRowMap.value.size === 0) return null;
  const key = `${row.memberId}-${row.deviceId ?? row.device}-${row.language ?? ''}`;
  const prev = previousRowMap.value.get(key);
  if (!prev) return '相对上次新增';
  if (prev.result !== row.result) {
    return `${formatStatusBadge(prev.result).label} → ${formatStatusBadge(row.result).label}`;
  }
  if ((prev.target ?? '') !== (row.target ?? '')) {
    return `文件变更：${prev.target || '无'} → ${row.target || '无'}`;
  }
  return null;
}

const filterTabs = computed<Array<{ k: FilterKey; label: string }>>(() => {
  const b = detailState.data.value;
  const stats = activeStats.value;
  if (!b || !stats) return [];
  const base: Array<{ k: FilterKey; label: string }> = [
    { k: 'ALL', label: `全部 (${statUnit.value === 'people' ? stats.candidates : b.rows.length})` },
    { k: 'READY', label: `${isPreExecution.value ? '可发' : '首批可发'} (${stats.ready})` },
    { k: 'HELD', label: `缺译暂缓 (${stats.held})` },
    { k: 'KEEP', label: `保留 (${stats.kept})` },
    { k: 'EXCLUDE', label: `排除 (${stats.excluded})` },
  ];
  if (stats.blocked > 0 || isPreExecution.value) {
    base.push({ k: 'BLOCK', label: `阻塞 (${stats.blocked})` });
  }
  if (!isPreExecution.value) {
    base.push(
      { k: 'ORIGINAL', label: `原始应发 (${stats.original})` },
      { k: 'CURRENT', label: `当前应发 (${stats.current})` },
      { k: 'DELIVERED', label: `已发 (${stats.delivered})` },
      { k: 'SIGNED', label: `已签 (${stats.signed})` },
      { k: 'UNSIGNED', label: `已发未签 (${stats.unsigned ?? 0})` },
      { k: 'OVERDUE', label: `逾期未签 (${stats.overdue})` },
      { k: 'REMIND', label: `应催签 (${stats.toRemind})` },
      { k: 'NOW', label: `可催签 (${stats.remindNow ?? 0})` },
      { k: 'RECALLED', label: `已撤回 (${stats.recalled})` },
      { k: 'CANCELLED', label: `已取消 (${stats.cancelled})` },
      { k: 'FAILED', label: `发放失败 (${stats.failed})` },
      { k: 'NOTICE_FAILED', label: `通知失败 (${stats.noticeFailed ?? 0})` },
    );
  }
  return base;
});

async function changeView(apply: () => void): Promise<void> {
  if (selectedIds.value.length) {
    const generation = detailGeneration;
    const answer = await requestConfirm({
      title: '更改筛选并清空勾选',
      description: '更改筛选后将清空跨页勾选，避免跟进范围包含已隐藏的员工。',
      scopeSummary: describeSelectionScope(),
      confirmText: '清空勾选并继续',
      cancelText: '保留当前筛选',
    });
    if (!answer.confirmed || generation !== detailGeneration) return;
    clearSelection();
  }
  apply();
}

function handleMetricSelect(filter: FilterKey): void {
  if (filter !== rowFilter.value)
    void changeView(() => {
      rowFilter.value = filter;
    });
}

function changeUnit(unit: typeof statUnit.value): void {
  if (unit !== statUnit.value)
    void changeView(() => {
      statUnit.value = unit;
      if (filters.value.receipt) void loadDetail();
    });
}

function changeField(field: TrackingField, event: Event): void {
  const next = updateTracking(filters.value, field, event);
  void changeView(() => {
    filters.value = next;
    void loadDetail();
  });
}

function changeSearch(event: Event): void {
  if (!(event.target instanceof HTMLInputElement)) return;
  const value = event.target.value;
  if (selectedIds.value.length) event.target.value = searchQuery.value;
  void changeView(() => {
    searchQuery.value = value;
  });
}

const hasServerFilter = computed(() => Object.values(filters.value).some((value) => value != null));
const hasActiveFilter = computed(() =>
  Boolean(rowFilter.value !== 'ALL' || hasServerFilter.value || searchQuery.value.trim()),
);

const filteredRows = computed<BatchRow[]>(() => {
  const rows = detailState.data.value?.rows ?? [];
  return rows.filter(
    (r) =>
      matchesMetric(r, filterMetric[rowFilter.value], statUnit.value) &&
      matchesReportKeyword(r, searchQuery.value),
  );
});

const totalPages = computed(() =>
  Math.max(1, Math.ceil(filteredRows.value.length / Math.max(1, pageSize.value))),
);

const pagedRows = computed<BatchRow[]>(() => {
  const safePage = Math.min(Math.max(1, page.value), totalPages.value);
  const start = (safePage - 1) * pageSize.value;
  return filteredRows.value.slice(start, start + pageSize.value);
});

const selectedIdSet = computed<Set<number>>(() => new Set(selectedIds.value));

const selectedRows = computed<BatchRow[]>(() =>
  filteredRows.value.filter((r) => selectedIdSet.value.has(r.id)),
);
const actionRows = computed(() =>
  selectedIds.value.length ? selectedRows.value : filteredRows.value,
);

function countUniqueMembers(rows: BatchRow[]): number {
  const set = new Set<number>();
  for (const r of rows) {
    set.add(r.memberId);
  }
  return set.size;
}

function formatPeopleSample(rows: BatchRow[], max = 6): string {
  const seen = new Set<number>();
  const labels: string[] = [];
  for (const r of rows) {
    if (seen.has(r.memberId)) continue;
    seen.add(r.memberId);
    if (labels.length < max) {
      labels.push(`${r.name}(${r.employeeNo})`);
    }
  }
  if (seen.size <= max) return labels.join('、');
  return `${labels.join('、')} 等 ${seen.size} 人`;
}

const selectedPeopleCount = computed(() => countUniqueMembers(selectedRows.value));

const currentPageSelectedCount = computed(
  () => pagedRows.value.filter((r) => selectedIdSet.value.has(r.id)).length,
);

const allCurrentPageSelected = computed(
  () => pagedRows.value.length > 0 && currentPageSelectedCount.value === pagedRows.value.length,
);

const someCurrentPageSelected = computed(
  () => currentPageSelectedCount.value > 0 && !allCurrentPageSelected.value,
);

const allFilteredSelected = computed(
  () => filteredRows.value.length > 0 && selectedRows.value.length === filteredRows.value.length,
);

const isOnlyCurrentPageSelected = computed(
  () => allCurrentPageSelected.value && selectedRows.value.length === pagedRows.value.length,
);

const remindableCount = computed(() =>
  selectedIds.value.length || hasActiveFilter.value
    ? actionRows.value.filter((r) => r.canRemind).length
    : (detailState.data.value?.stats.remindNow ?? 0),
);

const selectedRecallableCount = computed(
  () => selectedRows.value.filter((r) => r.canRecall).length,
);

const retryDeliveryCount = computed(
  () => actionRows.value.filter((r) => r.delivery === 'FAILED' && r.canRetry).length,
);

const retryNoticeCount = computed(
  () => actionRows.value.filter((r) => r.notice === 'FAILED' && r.canRetry).length,
);

const supplementableCount = computed(() => actionRows.value.filter((r) => r.canSupplement).length);

function describeSelectionScope(): string {
  if (allFilteredSelected.value && totalPages.value > 1) {
    return `已勾选的全部筛选匹配（${selectedRows.value.length} 条明细，跨越 ${totalPages.value} 页）`;
  }
  if (isOnlyCurrentPageSelected.value && totalPages.value > 1) {
    return `已勾选的本页明细（第 ${page.value} 页，${pagedRows.value.length} 条）`;
  }
  return `已勾选的 ${selectedRows.value.length} 条明细`;
}

function describeActionScope(): string {
  if (selectedIds.value.length) return describeSelectionScope();
  return `未勾选明细，按当前筛选全部 ${filteredRows.value.length} 条明细（共 ${totalPages.value} 页）`;
}

let pollTimer: number | null = null;
let pollRequest: AbortController | null = null;
let detailGeneration = 0;

function stopPolling(): void {
  if (pollTimer !== null) window.clearTimeout(pollTimer);
  pollTimer = null;
  pollRequest?.abort();
  pollRequest = null;
}

function clearRestrictedData(): void {
  detailState.data.value = null;
  selectedIds.value = [];
  activeRow.value = null;
  recallDrawerOpen.value = supplementDrawerOpen.value = submitDrawerOpen.value = false;
  recallForm.preview = null;
  recallOverrideIds.value = supplementOverrideIds.value = null;
  showPrevDiff.value = false;
}

const previewJob = computed(() => detailState.data.value?.previewJob);
const previewBusy = computed(() => ['QUEUED', 'RUNNING'].includes(previewJob.value?.status ?? ''));

function syncPolling(batch: BatchDetail | null): void {
  stopPolling();
  if (!batch) return;
  const job = batch.previewJob;
  const computing = job && ['QUEUED', 'RUNNING'].includes(job.status);
  if (!computing && !['RUNNING', 'SCHEDULED'].includes(batch.status)) return;
  pollTimer = window.setTimeout(
    async () => {
      pollTimer = null;
      const id = batch.id;
      const controller = new AbortController();
      pollRequest = controller;
      const current = () =>
        !controller.signal.aborted && batchId.value === id && pollRequest === controller;
      try {
        if (computing) {
          const update = await fetchPreviewJob(id, job.id, controller.signal);
          if (!current()) return;
          if (['QUEUED', 'RUNNING'].includes(update.status) && detailState.data.value) {
            detailState.data.value.previewJob = update;
            syncPolling(detailState.data.value);
            return;
          }
        } else {
          const result = await fetchBatchProgress(id, controller.signal);
          if (!current()) return;
          if (
            result.id === id &&
            result.status === batch.status &&
            result.token === batch.progressToken
          ) {
            syncPolling(batch);
            return;
          }
        }
        const fresh = await fetchBatchDetail(id, query.value, controller.signal);
        if (!current()) return;
        detailState.data.value = fresh;
        const validIds = new Set(filteredRows.value.map((r) => r.id));
        selectedIds.value = selectedIds.value.filter((id) => validIds.has(id));
        if (activeRow.value)
          activeRow.value = fresh.rows.find((r) => r.id === activeRow.value?.id) ?? null;
        if (!fresh.canManage) {
          submitDrawerOpen.value = supplementDrawerOpen.value = false;
          supplementOverrideIds.value = null;
        }
        recallForm.preview = null;
        if (!fresh.canManage && !fresh.canDisable) {
          recallDrawerOpen.value = false;
          recallOverrideIds.value = null;
        }
        clampPage();
        syncPolling(fresh);
      } catch (err) {
        if (!current()) return;
        stopPolling();
        if (
          err instanceof Error &&
          'status' in err &&
          [401, 403, 404, 410].includes(Number(err.status))
        ) {
          clearRestrictedData();
          await detailState.execute(async () => {
            throw err;
          });
          return;
        }
        const f = formatErrorMessage(err);
        pushToast({
          tone: 'warning',
          title: '自动刷新批次进度失败，已暂停轮询',
          description: f.message,
          traceId: f.traceId,
        });
      }
    },
    computing ? 750 : 5000,
  );
}

function clampPage(): void {
  const tp = totalPages.value;
  if (page.value > tp) {
    page.value = tp;
  } else if (page.value < 1) {
    page.value = 1;
  }
}

async function loadDetail(): Promise<void> {
  stopPolling();
  const id = batchId.value;
  const generation = ++detailGeneration;
  if (!Number.isFinite(id) || id <= 0) {
    clearRestrictedData();
    return;
  }
  const res = await detailState.execute((signal) => fetchBatchDetail(id, query.value, signal));
  if (generation !== detailGeneration || id !== batchId.value) return;
  selectedIds.value = [];
  if (!detailState.data.value) clearRestrictedData();
  if (activeRow.value && res)
    activeRow.value = res.rows.find((r) => r.id === activeRow.value?.id) ?? null;
  clampPage();
  syncPolling(res);
}

function resetRowFilters(): void {
  void changeView(() => {
    rowFilter.value = 'ALL';
    searchQuery.value = '';
    page.value = 1;
    if (hasServerFilter.value) {
      filters.value = {};
      void loadDetail();
    }
  });
}

function toggleSelectCurrentPage(): void {
  const pageIds = pagedRows.value.map((r) => r.id);
  if (allCurrentPageSelected.value) {
    const removeSet = new Set(pageIds);
    selectedIds.value = selectedIds.value.filter((id) => !removeSet.has(id));
  } else {
    const merged = new Set([...selectedIds.value, ...pageIds]);
    selectedIds.value = Array.from(merged);
  }
}

function selectAllFiltered(): void {
  const merged = new Set([...selectedIds.value, ...filteredRows.value.map((r) => r.id)]);
  selectedIds.value = Array.from(merged);
}

function keepOnlyCurrentPageSelected(): void {
  selectedIds.value = pagedRows.value.map((r) => r.id);
}

function clearSelection(): void {
  selectedIds.value = [];
}

function toggleRowSelect(id: number): void {
  if (selectedIdSet.value.has(id)) {
    selectedIds.value = selectedIds.value.filter((x) => x !== id);
  } else {
    selectedIds.value = [...selectedIds.value, id];
  }
}

async function handleRunPreview(): Promise<void> {
  const batch = detailState.data.value;
  if (actionBusy.value || previewBusy.value || !batch) return;
  actionBusy.value = true;
  try {
    const result = await previewBatch(batch.id, batch.version);
    if (batchId.value !== batch.id) return;
    pushToast({
      tone: 'success',
      title: `已提交预览任务 #${result.jobId}`,
      description: '预览仅保存计算结果，不产生授权或通知。',
    });
    await loadDetail();
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({
      tone: 'danger',
      title: '预览计算失败',
      description: f.message,
      traceId: f.traceId,
    });
  } finally {
    actionBusy.value = false;
  }
}

function openSubmitDrawer(): void {
  const b = detailState.data.value;
  if (!b) return;
  submitForm.reviewerId = approverCandidates.value[0]?.id ?? 0;
  submitForm.confirmGaps = (b.batchTotals ?? b).stats.held === 0;
  submitForm.note = '';
  submitDrawerOpen.value = true;
}

async function handleSubmitBatch(): Promise<void> {
  const b = detailState.data.value;
  if (!b || !b.previewId || actionBusy.value) return;
  if (!submitForm.reviewerId) {
    pushToast({ tone: 'warning', title: '请选择审批人' });
    return;
  }
  if ((b.batchTotals ?? b).stats.held > 0 && !submitForm.confirmGaps) {
    pushToast({ tone: 'warning', title: '请先勾选确认缺译暂缓影响' });
    return;
  }
  actionBusy.value = true;
  try {
    await submitBatch(b.id, {
      previewId: b.previewId,
      reviewerId: submitForm.reviewerId,
      confirmGaps: submitForm.confirmGaps,
      note: submitForm.note.trim() || undefined,
    });
    submitDrawerOpen.value = false;
    pushToast({ tone: 'success', title: '批次已提交审批' });
    await loadDetail();
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({
      tone: 'danger',
      title: '提交审批失败',
      description: f.message,
      traceId: f.traceId,
    });
    if (f.code === 'STALE_SNAPSHOT') {
      await loadDetail();
    }
  } finally {
    actionBusy.value = false;
  }
}

async function handleRemind(singleRow?: BatchRow): Promise<void> {
  const id = batchId.value;
  const hasSelection = !singleRow && selectedRows.value.length > 0;
  const baseRows = singleRow ? [singleRow] : actionRows.value;
  const targets = baseRows.filter((r) => r.canRemind);
  const excluded = reminderSummary(baseRows);
  if (targets.length === 0) {
    pushToast({
      tone: 'warning',
      title: hasSelection
        ? `当前已勾选的 ${selectedRows.value.length} 条明细中没有可催签记录`
        : '没有符合催签条件的明细',
      description: excluded || '仅对已发放、有效且应签未签的人员催办。',
    });
    return;
  }
  const peopleCount = countUniqueMembers(targets);
  const c = await requestConfirm({
    title: singleRow
      ? '发起单人签收催办'
      : hasSelection
        ? '发起签收催办（已选范围）'
        : '按当前筛选发起签收催办',
    description:
      '系统将只向已获发、授权仍有效且应签未签的员工发送催办提醒，自动跳过已签、缺译与近期已催人员。',
    scopeSummary: singleRow
      ? `${singleRow.name}（${singleRow.employeeNo} · ${singleRow.device || '通用'}）`
      : `${describeActionScope()}，命中可催签 ${targets.length} 条明细（涉及 ${peopleCount} 人）`,
    affectedCount: targets.length,
    impactNote: [`涉及人员：${formatPeopleSample(targets)}`, excluded && `排除：${excluded}`]
      .filter(Boolean)
      .join('。'),
    confirmText: `催办 ${peopleCount} 人（${targets.length} 条）`,
  });
  if (!c.confirmed || id !== batchId.value) return;
  actionBusy.value = true;
  try {
    const res = await remindBatchRows(
      id,
      targets.map((r) => r.id),
    );
    if (id !== batchId.value) return;
    pushToast({
      tone: 'success',
      title: `已提醒 ${res.count} 个待办`,
      description: `筛选范围内预先排除 ${baseRows.length - targets.length} 条，提交时复核跳过 ${res.skipped} 条。`,
    });
    await loadDetail();
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({ tone: 'danger', title: '催办失败', description: f.message, traceId: f.traceId });
  } finally {
    actionBusy.value = false;
  }
}

async function handleRetry(type: 'DELIVERY' | 'NOTICE', singleRow?: BatchRow): Promise<void> {
  const id = batchId.value;
  const hasSelection = !singleRow && selectedRows.value.length > 0;
  const rows = singleRow ? [singleRow] : actionRows.value;
  const targets = rows.filter((r) =>
    type === 'DELIVERY'
      ? r.delivery === 'FAILED' && r.canRetry
      : r.notice === 'FAILED' && r.canRetry,
  );
  if (targets.length === 0) {
    pushToast({
      tone: 'warning',
      title: hasSelection
        ? `已勾选的 ${selectedRows.value.length} 条明细中暂无${type === 'DELIVERY' ? '发放失败' : '通知失败'}记录`
        : type === 'DELIVERY'
          ? '暂无可重试的发放失败明细'
          : '暂无通知失败明细',
    });
    return;
  }
  const peopleCount = countUniqueMembers(targets);
  const c = await requestConfirm({
    title: type === 'DELIVERY' ? '重试失败发放明细' : '仅重试失败通知',
    description:
      type === 'DELIVERY'
        ? '沿用原义务编号重试授权与收件写入，首次真正成功时才启动个人签收期限。'
        : '原有效授权与签收任务保持不变，仅重发失败的站内通知。',
    scopeSummary: singleRow
      ? `${singleRow.name}（${singleRow.employeeNo} · ${singleRow.device || '通用'}）`
      : `${describeActionScope()}，命中失败明细 ${targets.length} 条（涉及 ${peopleCount} 人）`,
    affectedCount: targets.length,
    impactNote: `涉及人员：${formatPeopleSample(targets)}`,
    confirmText: `确认重试（${peopleCount} 人 / ${targets.length} 条）`,
  });
  if (!c.confirmed || id !== batchId.value) return;
  actionBusy.value = true;
  try {
    const result = await retryBatchRows(id, {
      rowIds: targets.map((r) => r.id),
      type,
    });
    if (id !== batchId.value) return;
    pushToast({
      tone: 'success',
      title: type === 'DELIVERY' ? '发放重试已提交' : '通知重试已提交',
      description: `重试 ${result.count} 项，跳过 ${result.skipped} 条明细。`,
    });
    await loadDetail();
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({ tone: 'danger', title: '重试失败', description: f.message, traceId: f.traceId });
  } finally {
    actionBusy.value = false;
  }
}

const supplementTargets = computed(() => {
  const set = new Set(supplementOverrideIds.value);
  return filteredRows.value.filter((r) => set.has(r.id) && r.canSupplement);
});

const supplementScopeSummary = computed(() => {
  const targets = supplementTargets.value;
  const peopleCount = countUniqueMembers(targets);
  return `${supplementScope.value}，命中可补发 ${targets.length} 条明细（涉及 ${peopleCount} 人）`;
});

const supplementCandidates = computed(() =>
  (detailState.data.value?.supplementApprovers ?? []).filter((candidate) => {
    if (!candidate.rowIds) return true;
    const allowed = new Set(candidate.rowIds);
    return supplementTargets.value.every((row) => allowed.has(row.id));
  }),
);

function openSupplementDrawer(singleRow?: BatchRow): void {
  supplementScope.value = singleRow
    ? `单条明细：${singleRow.name}（${singleRow.employeeNo} · ${singleRow.device || '通用'}）`
    : describeActionScope();
  supplementOverrideIds.value = (singleRow ? [singleRow] : actionRows.value)
    .filter((r) => r.canSupplement)
    .map((r) => r.id);
  if (supplementTargets.value.length === 0) {
    pushToast({
      tone: 'warning',
      title:
        !singleRow && selectedRows.value.length > 0
          ? `已勾选的 ${selectedRows.value.length} 条明细中没有可补发记录`
          : '当前无可补发明细',
      description: '缺译语种需先完成校对并通过审核，才可对原暂缓人员发起补发审批。',
    });
    return;
  }
  supplementForm.reviewerId = supplementCandidates.value[0]?.id ?? 0;
  supplementForm.note = '';
  supplementDrawerOpen.value = true;
}

async function handleSubmitSupplement(): Promise<void> {
  if (!supplementForm.reviewerId || supplementTargets.value.length === 0) return;
  const rowIds = supplementTargets.value.map((r) => r.id);
  actionBusy.value = true;
  try {
    await supplementBatchRows(batchId.value, {
      rowIds,
      reviewerId: supplementForm.reviewerId,
      note: supplementForm.note.trim() || undefined,
    });
    supplementDrawerOpen.value = false;
    supplementOverrideIds.value = null;
    pushToast({
      tone: 'success',
      title: `已发起 ${rowIds.length} 条缺译补发审批`,
      description: '补发沿用原明细，不会重复通知首批已发人员。',
    });
    await loadDetail();
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({
      tone: 'danger',
      title: '发起补发失败',
      description: f.message,
      traceId: f.traceId,
    });
  } finally {
    actionBusy.value = false;
  }
}

// 批量定向撤回属于不可逆断权操作：未勾选任何明细时绝不默认撤回整批
const recallTargets = computed(() => {
  const all = detailState.data.value?.rows ?? [];
  if (recallOverrideIds.value) {
    const set = new Set(recallOverrideIds.value);
    return all.filter((r) => set.has(r.id) && r.canRecall);
  }
  return selectedRows.value.filter((r) => r.canRecall);
});

const recallPeopleCount = computed(() => countUniqueMembers(recallTargets.value));

const recallScopeSummary = computed(() => {
  const targets = recallTargets.value;
  if (recallOverrideIds.value) {
    const row = targets[0];
    return row
      ? `单条明细：${row.name}（${row.employeeNo} · ${row.device || '通用'}）`
      : '单条明细';
  }
  return `${describeSelectionScope()}，其中可撤回 ${targets.length} 条明细（涉及 ${recallPeopleCount.value} 人）`;
});

function openRecallDrawer(singleRow?: BatchRow): void {
  if (!singleRow && selectedRows.value.length === 0) {
    pushToast({
      tone: 'warning',
      title: '请先勾选要撤回的明细',
      description: '为防止误处置整批，批量定向撤回必须先明确勾选记录，或点击单人时间线发起。',
    });
    return;
  }
  recallOverrideIds.value = singleRow ? [singleRow.id] : null;
  if (recallTargets.value.length === 0) {
    pushToast({
      tone: 'warning',
      title: singleRow
        ? '该明细当前不支持撤回'
        : `已勾选的 ${selectedRows.value.length} 条明细中无可撤回记录`,
    });
    return;
  }
  recallForm.type = canManage.value ? 'WRONG_TARGET' : 'BAD_FILE';
  recallForm.reason = '';
  recallForm.preview = null;
  recallDrawerOpen.value = true;
}

async function handlePreviewRecall(): Promise<void> {
  if (recallTargets.value.length === 0) return;
  actionBusy.value = true;
  try {
    recallForm.preview = await previewBatchRecall(batchId.value, {
      rowIds: recallTargets.value.map((r) => r.id),
      type: recallForm.type,
    });
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({
      tone: 'danger',
      title: '撤回影响计算失败',
      description: f.message,
      traceId: f.traceId,
    });
  } finally {
    actionBusy.value = false;
  }
}

async function handleExecuteRecall(): Promise<void> {
  if (!recallForm.preview) {
    pushToast({ tone: 'warning', title: '请先点击“预览撤回影响”核对影响范围' });
    return;
  }
  if (!recallForm.reason.trim()) {
    pushToast({ tone: 'warning', title: '请填写撤回原因' });
    return;
  }
  actionBusy.value = true;
  try {
    await executeBatchRecall(batchId.value, {
      rowIds: recallTargets.value.map((r) => r.id),
      type: recallForm.type,
      reason: recallForm.reason.trim(),
      previewId: recallForm.preview.id,
    });
    recallDrawerOpen.value = false;
    recallOverrideIds.value = null;
    pushToast({
      tone: 'success',
      title: '定向撤回已生效',
      description: '受影响在线入口已即时停用，历史回执与处置记录完整保留。',
    });
    await loadDetail();
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({
      tone: 'danger',
      title: '撤回执行失败',
      description: f.message,
      traceId: f.traceId,
    });
  } finally {
    actionBusy.value = false;
  }
}

async function handleDiscardBatch(): Promise<void> {
  const batch = detailState.data.value;
  if (!batch || !canEditDraft.value || actionBusy.value) return;
  const confirm = await requestConfirm({
    title: '作废分发草稿',
    scopeSummary: `${batch.code} · ${batch.title} · 整批已发 ${(batch.batchTotals ?? batch).stats.delivered} 项`,
    description: '作废后不能继续送审或发放。已有预览和审批历史将保留，资产归档时会跳过该草稿。',
    danger: true,
    requireReason: true,
    confirmText: '确认作废',
  });
  if (!confirm.confirmed || !confirm.reason.trim() || batch.id !== batchId.value) return;
  actionBusy.value = true;
  try {
    await discardBatch(batch.id, batch.version, confirm.reason.trim());
    pushToast({ tone: 'success', title: '草稿已作废' });
    await loadDetail();
  } catch (e) {
    const failure = formatErrorMessage(e);
    pushToast({
      tone: 'danger',
      title: '草稿作废失败',
      description: failure.message,
      traceId: failure.traceId,
    });
    if (failure.code === 'STALE_SNAPSHOT' || failure.code === 'VERSION_CONFLICT')
      await loadDetail();
  } finally {
    actionBusy.value = false;
  }
}

async function handleStopBatch(): Promise<void> {
  const b = detailState.data.value;
  if (!b) return;
  const { stats } = b.batchTotals ?? b;
  const c = await requestConfirm({
    title: '终止本批次剩余执行',
    description: '终止会停止尚未执行的任务。已发出的有效授权需另行撤回。',
    scopeSummary: `${b.code} · 整批未发 ${stats.current - stats.delivered} 项 · 累计获发 ${stats.delivered} 项 · 当前有效 ${stats.active ?? '—'} 项`,
    danger: true,
    requireReason: true,
    confirmText: '确认终止剩余工作',
  });
  if (!c.confirmed) return;
  actionBusy.value = true;
  try {
    await stopBatch(b.id, c.reason);
    pushToast({ tone: 'success', title: '批次已终止剩余执行' });
    await loadDetail();
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({ tone: 'danger', title: '终止失败', description: f.message, traceId: f.traceId });
  } finally {
    actionBusy.value = false;
  }
}

async function handleCloseBatch(exception: boolean): Promise<void> {
  const b = detailState.data.value;
  if (!b) return;
  const { stats, openIssues } = b.batchTotals ?? b;
  const c = await requestConfirm({
    title: exception ? '终止并记录例外结案' : '正常结案本批次',
    description: exception
      ? '存在未结问题时提前结束，将保留原始分母、未结数量与例外原因，不会记为全员成功。'
      : '请确认所有有效义务均已完成签收且无未结异常与待处置副本。',
    scopeSummary: `${b.code} · 整批应发 ${stats.current} 项 · 未发 ${stats.current - stats.delivered} 项 · 缺译 ${stats.held} 项 · 发放失败 ${stats.failed} 项 · 通知失败 ${stats.noticeFailed ?? 0} 项 · 已发未签 ${stats.unsigned ?? 0} 项 · 逾期 ${stats.overdue} 项 · 已撤回 ${stats.recalled} 项 · 已取消 ${stats.cancelled} 项 · 未结工单 ${openIssues ?? 0} 条`,
    impactNote: `整批覆盖率 ${formatServerPercent(stats.coverage)} · 完成率 ${formatServerPercent(stats.completion)}`,
    danger: exception,
    requireReason: exception,
    confirmText: exception ? '确认例外结案' : '确认正常结案',
  });
  if (!c.confirmed) return;
  actionBusy.value = true;
  try {
    await closeBatch(b.id, { reason: c.reason || undefined, exception });
    pushToast({ tone: 'success', title: exception ? '已记录例外结案' : '批次已正常结案' });
    await loadDetail();
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({ tone: 'danger', title: '结案失败', description: f.message, traceId: f.traceId });
  } finally {
    actionBusy.value = false;
  }
}

watch([rowFilter, filters, searchQuery, statUnit], () => {
  page.value = 1;
  activeRow.value = null;
  recallForm.preview = null;
});

watch(totalPages, () => {
  clampPage();
});

watch(page, () => {
  tableScrollRef.value?.scrollTo({ top: 0 });
});

watch(batchId, () => {
  clearRestrictedData();
  detailState.reset();
  filters.value = {};
  resetRowFilters();
  void loadDetail();
});

onMounted(() => {
  void loadDetail();
});

onBeforeUnmount(() => {
  detailGeneration++;
  stopPolling();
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

    <ErrorBanner
      v-if="detailState.phase.value === 'error' && detailState.error.value"
      :title="detailState.error.value.title"
      :code="detailState.error.value.code"
      :message="detailState.error.value.message"
      :action-hint="detailState.error.value.actionHint"
      :trace-id="detailState.error.value.traceId"
      @retry="loadDetail"
    />

    <div
      v-else-if="detailState.phase.value === 'loading' && !detailState.data.value"
      class="surface-card pad-20"
    >
      <div class="skeleton-bar" style="width: 32%; height: 22px" />
      <div class="skeleton-bar" style="width: 100%; height: 110px; margin-top: 16px" />
      <div class="skeleton-bar" style="width: 100%; height: 260px; margin-top: 14px" />
    </div>

    <template v-else-if="detailState.data.value && activeStats && wholeBatch">
      <!-- 紧凑页头：标题与核心主操作清晰分层，避免 1366 按钮溢出 -->
      <header class="compact-header">
        <div class="header-main">
          <div class="title-line">
            <h1 class="page-title">{{ detailState.data.value.title }}</h1>
            <span class="code-badge mono">{{ detailState.data.value.code }}</span>
            <StatusBadge
              :label="formatStatusBadge(detailState.data.value.status).label"
              :tone="formatStatusBadge(detailState.data.value.status).tone"
            />
            <StatusBadge
              v-if="!isPreExecution"
              :label="`跟进：${formatStatusBadge(detailState.data.value.followup).label}`"
              :tone="formatStatusBadge(detailState.data.value.followup).tone"
              :show-icon="false"
            />
            <StatusBadge
              v-if="detailState.data.value.scoped"
              label="按辖区范围"
              tone="info"
              :show-icon="false"
            />
          </div>
          <p class="header-sub">
            {{ detailState.data.value.assetTitle
            }}{{
              detailState.data.value.revisionNo ? ` V${detailState.data.value.revisionNo}` : ''
            }}
            · {{ detailState.data.value.creator }} ·
            <template v-if="isPreExecution && detailState.data.value.previewId">
              预览 #{{ detailState.data.value.previewId }} ·
              {{
                formatDateTime(
                  detailState.data.value.previewCreatedAt ?? detailState.data.value.updatedAt,
                  user?.timezone,
                )
              }}
            </template>
            <template v-else>{{
              formatDateTime(detailState.data.value.updatedAt, user?.timezone)
            }}</template>
          </p>
        </div>

        <div class="header-actions">
          <button type="button" class="btn btn-ghost btn-sm" title="刷新" @click="loadDetail()">
            <RefreshCw :size="14" />
            <span>刷新</span>
          </button>
          <BatchExportButton
            :batch-id="detailState.data.value.id"
            :disabled="detailState.phase.value !== 'ready' || !filteredRows.length"
            :selection="{
              previewId: detailState.data.value.previewId ?? 0,
              filters: query,
              metric: filterMetric[rowFilter],
              keyword: searchQuery.trim(),
            }"
            :label="hasActiveFilter ? '按当前筛选导出 CSV' : '导出批次 CSV'"
          />
          <RouterLink
            :to="`/distribution/reports?batchId=${detailState.data.value.id}`"
            class="btn btn-secondary btn-sm"
          >
            报表
          </RouterLink>
          <RouterLink
            v-if="
              wholeBatch.stats.recalled > 0 || (detailState.data.value.postCloseRecalls ?? 0) > 0
            "
            :to="`/distribution/recalls?batchId=${detailState.data.value.id}`"
            class="btn btn-secondary btn-sm"
          >
            处置记录
          </RouterLink>
          <RouterLink
            v-if="canViewApproval"
            :to="`/approvals/${detailState.data.value.approvalId}`"
            class="btn btn-secondary btn-sm"
          >
            审批单
          </RouterLink>
          <RouterLink
            v-if="canEditDraft"
            :to="`/distribution/batches/${detailState.data.value.id}/edit`"
            class="btn btn-secondary btn-sm"
          >
            {{ detailState.data.value.status === 'RESCHEDULE' ? '重排期' : '编辑规则' }}
          </RouterLink>
          <button
            v-if="canEditDraft"
            type="button"
            class="btn btn-ghost btn-sm"
            :disabled="actionBusy"
            @click="handleDiscardBatch"
          >
            作废草稿
          </button>
          <button
            v-if="canManage && detailState.data.value.status === 'DRAFT'"
            type="button"
            class="btn btn-secondary btn-sm"
            :disabled="actionBusy || previewBusy"
            @click="handleRunPreview"
          >
            <Eye :size="14" />
            <span>{{
              previewBusy ? '计算中…' : detailState.data.value.previewId ? '重算预览' : '生成预览'
            }}</span>
          </button>
          <button
            v-if="canManage && detailState.data.value.status === 'DRAFT'"
            type="button"
            class="btn btn-primary btn-sm"
            :disabled="
              actionBusy || !detailState.data.value.canSubmit || !detailState.data.value.previewId
            "
            :title="!detailState.data.value.canSubmit ? '存在阻塞项或无可发对象，请先处理' : ''"
            @click="openSubmitDrawer"
          >
            <Send :size="14" />
            <span>提交审批（{{ wholeBatch.stats.ready }} 项）</span>
          </button>
        </div>
      </header>

      <div
        v-if="previewJob && previewJob.status !== 'READY'"
        class="surface-card pad-20"
        role="status"
      >
        <strong>预览任务 #{{ previewJob.id }}</strong>
        <template v-if="previewBusy">
          ·
          {{
            previewJob.status === 'QUEUED' ? '等待计算' : '正在核对人员、文件和已有授权'
          }}。可以稍后从本批次查看结果。
          <span v-if="detailState.data.value.previewId">下方为上次计算结果，暂不能送审。</span>
        </template>
        <template v-else> · {{ previewJob.hint || '计算未完成，请重新预览。' }}</template>
      </div>

      <!-- 阻塞 / 结案 / 异议紧凑提示区 -->
      <div
        v-if="detailState.data.value.blockers.length > 0 || activeStats.blocked > 0"
        class="blocker-box"
        role="alert"
      >
        <AlertTriangle :size="16" class="blocker-icon" />
        <div class="blocker-body">
          <strong>
            {{
              activeStats.blocked > 0
                ? `存在 ${activeStats.blocked} 条阻塞待核查项，须修正后才可提交审批：`
                : '当前存在阻塞提交项，请修正后重新预览：'
            }}
          </strong>
          <ul v-if="detailState.data.value.blockers.length > 0" class="blocker-list">
            <li v-for="(blk, idx) in detailState.data.value.blockers" :key="idx">{{ blk }}</li>
          </ul>
        </div>
        <button
          v-if="activeStats.blocked > 0"
          type="button"
          class="btn btn-secondary btn-sm"
          @click="handleMetricSelect('BLOCK')"
        >
          仅看阻塞项
        </button>
      </div>

      <div
        v-if="
          detailState.data.value.closedAt ||
          (detailState.data.value.postCloseRecalls ?? 0) > 0 ||
          (detailState.data.value.openIssues ?? 0) > 0
        "
        class="notice-strip"
      >
        <span v-if="detailState.data.value.closedAt">
          <strong>已结案</strong>
          ({{ formatDateTime(detailState.data.value.closedAt, user?.timezone)
          }}{{
            detailState.data.value.closeReason ? ` · ${detailState.data.value.closeReason}` : ''
          }})
        </span>
        <span v-if="(detailState.data.value.postCloseRecalls ?? 0) > 0" class="danger-txt">
          结案后追加撤回 <strong>{{ detailState.data.value.postCloseRecalls }}</strong> 次
        </span>
        <span v-if="(detailState.data.value.openIssues ?? 0) > 0">
          未结工单 <strong>{{ detailState.data.value.openIssues }}</strong> 条 ·
          <RouterLink to="/distribution/issues">前往处理</RouterLink>
        </span>
      </div>

      <!-- 分阶段 6/3/2 列紧凑指标带（草稿看预览分布，已发看三率进度） -->
      <BatchMetricsStrip
        :status="detailState.data.value.status"
        :stats="activeStats"
        :partial="detailState.data.value.partial"
        :active-filter="rowFilter"
        @select="handleMetricSelect"
      />

      <!-- 规则摘要 + 口径切换 + 运维操作（精简单条，优先让逐人表进首屏） -->
      <section class="surface-card ops-bar">
        <div class="ops-meta">
          <span v-if="detailState.data.value.status === 'DISCARDED'">已作废，仅保留历史预览</span>
          <span v-else-if="!isPreExecution && activeStats.cancelled > 0">
            当前已发 {{ activeStats.delivered }} / 应发 {{ activeStats.current }} · 原始应发
            {{ activeStats.original }} · 已取消 {{ activeStats.cancelled }}
          </span>
          <span>
            {{
              detailState.data.value.required
                ? `必读签收 ${detailState.data.value.hours}h`
                : '普通通知'
            }}
          </span>
          <span class="meta-dot">·</span>
          <span>{{ detailState.data.value.allowDownload ? '允许下载' : '禁止下载' }}</span>
          <span class="meta-dot">·</span>
          <span>{{ detailState.data.value.partial ? '允许部分先发' : '整批等待' }}</span>
          <span class="meta-dot">·</span>
          <span>
            {{
              detailState.data.value.startsAt
                ? `计划 ${formatDateTime(detailState.data.value.startsAt, user?.timezone)}`
                : '批准后立即生效'
            }}
          </span>
        </div>

        <div class="ops-right">
          <div
            v-if="detailState.data.value.personStats"
            class="unit-pills"
            role="group"
            aria-label="切换统计口径"
          >
            <button
              type="button"
              class="unit-btn"
              :class="{ 'is-active': statUnit === 'obligations' }"
              @click="changeUnit('obligations')"
            >
              按义务
            </button>
            <button
              type="button"
              class="unit-btn"
              :class="{ 'is-active': statUnit === 'people' }"
              @click="changeUnit('people')"
            >
              按人数
            </button>
          </div>

          <div
            v-if="!isPreExecution"
            class="ops-actions"
            :inert="detailState.phase.value !== 'ready'"
          >
            <button
              v-if="canRemind"
              type="button"
              class="btn btn-secondary btn-sm"
              :disabled="actionBusy"
              @click="handleRemind()"
            >
              <BellRing :size="14" />
              <span>
                {{
                  selectedRows.length > 0
                    ? `催签已选 (${remindableCount})`
                    : `催签 (${remindableCount})`
                }}
              </span>
            </button>
            <button
              v-if="
                canManage &&
                detailState.data.value.status !== 'STOPPED' &&
                detailState.data.value.stats.failed > 0
              "
              type="button"
              class="btn btn-secondary btn-sm"
              :disabled="actionBusy"
              @click="handleRetry('DELIVERY')"
            >
              <RotateCcw :size="14" />
              <span>
                {{ `重试发放 (${retryDeliveryCount})` }}
              </span>
            </button>
            <button
              v-if="canManage && (detailState.data.value.stats.noticeFailed ?? 0) > 0"
              type="button"
              class="btn btn-secondary btn-sm"
              :disabled="actionBusy"
              @click="handleRetry('NOTICE')"
            >
              <RotateCcw :size="14" />
              <span>
                {{ `重试通知 (${retryNoticeCount})` }}
              </span>
            </button>
            <button
              v-if="
                canManage &&
                detailState.data.value.status !== 'STOPPED' &&
                detailState.data.value.stats.held > 0
              "
              type="button"
              class="btn btn-secondary btn-sm"
              :disabled="actionBusy"
              @click="openSupplementDrawer()"
            >
              <Send :size="14" />
              <span>
                {{ `缺译补发 (${supplementableCount})` }}
              </span>
            </button>
            <button
              v-if="canRecallAny"
              type="button"
              class="btn btn-danger btn-sm"
              :disabled="actionBusy || selectedRecallableCount === 0"
              :title="
                selectedRows.length === 0
                  ? '请先在下方明细表勾选目标记录，未勾选时不会撤回整批'
                  : selectedRecallableCount === 0
                    ? '当前已勾选的明细中没有可撤回记录'
                    : `定向撤回已选中的 ${selectedRecallableCount} 条可撤回明细`
              "
              @click="openRecallDrawer()"
            >
              <ShieldOff :size="14" />
              <span>
                {{
                  selectedRecallableCount > 0 ? `定向撤回 (${selectedRecallableCount})` : '定向撤回'
                }}
              </span>
            </button>
            <button
              v-if="
                canManage &&
                ['SCHEDULED', 'RUNNING', 'PARTIAL'].includes(detailState.data.value.status)
              "
              type="button"
              class="btn btn-ghost btn-sm"
              :disabled="actionBusy"
              @click="handleStopBatch"
            >
              <StopCircle :size="14" />
              <span>终止未执行</span>
            </button>
            <button
              v-if="
                canManage &&
                detailState.data.value.followup === 'OPEN' &&
                detailState.data.value.status !== 'STOPPED'
              "
              type="button"
              class="btn btn-secondary btn-sm"
              :disabled="actionBusy"
              @click="handleCloseBatch(false)"
            >
              <CheckCircle2 :size="14" />
              <span>正常结案</span>
            </button>
            <button
              v-if="canManage && detailState.data.value.followup === 'OPEN'"
              type="button"
              class="btn btn-ghost btn-sm"
              :disabled="actionBusy"
              @click="handleCloseBatch(true)"
            >
              <span>例外结案</span>
            </button>
          </div>
          <div
            v-else-if="canManage && detailState.data.value.status === 'SCHEDULED'"
            class="ops-actions"
          >
            <button
              type="button"
              class="btn btn-ghost btn-sm"
              :disabled="actionBusy"
              @click="handleStopBatch"
            >
              <StopCircle :size="14" />
              <span>终止计划</span>
            </button>
          </div>
        </div>
      </section>

      <!-- 逐人明细筛选与表格（表内可滚动，首屏直观展示换版影响与逐人依据） -->
      <section class="surface-card table-card">
        <div class="filter-head">
          <div class="chip-row" role="tablist" aria-label="按匹配结果筛选">
            <button
              v-for="tab in filterTabs"
              :key="tab.k"
              type="button"
              class="filter-chip"
              :class="{ 'is-active': rowFilter === tab.k }"
              @click="handleMetricSelect(tab.k)"
            >
              {{ tab.label }}
            </button>
          </div>

          <div class="extra-filters">
            <select
              v-for="field in fields"
              :key="field.key"
              class="field-select mini-sel"
              :aria-label="`按${field.label}筛选`"
              :value="filters[field.key] ?? ''"
              @change="changeField(field, $event)"
            >
              <option value="">全部{{ field.label }}</option>
              <option
                v-if="
                  filters[field.key] != null &&
                  !field.options.some((item) => item.value === filters[field.key])
                "
                :value="filters[field.key]"
              >
                无此{{ field.label }}
              </option>
              <option v-for="item in field.options" :key="item.value" :value="item.value">
                {{ item.name }}
              </option>
            </select>
            <input
              :value="searchQuery"
              @input="changeSearch"
              maxlength="160"
              aria-label="搜索明细"
              type="search"
              class="field-input search-input"
              placeholder="搜工号、姓名、文件名或原因…"
            />
            <button
              v-if="previousRowMap.size > 0"
              type="button"
              class="btn btn-secondary btn-sm"
              :class="{ 'is-diff-on': showPrevDiff }"
              @click="showPrevDiff = !showPrevDiff"
            >
              <GitCompare :size="14" />
              <span>{{ showPrevDiff ? '隐藏上次差异' : '对照上次预览' }}</span>
            </button>
            <button
              v-if="hasActiveFilter"
              type="button"
              class="btn btn-ghost btn-sm"
              @click="resetRowFilters"
            >
              <X :size="14" />
              <span>清空</span>
            </button>
          </div>
        </div>

        <div v-if="!isPreExecution && selectedRows.length > 0" class="selection-bar" role="status">
          <div class="selection-summary">
            <template v-if="allFilteredSelected && totalPages > 1">
              已勾选<strong>全部筛选匹配</strong>：共
              <strong>{{ selectedRows.length }}</strong> 条明细（<strong>{{
                selectedPeopleCount
              }}</strong>
              人，跨越 {{ totalPages }} 页）
            </template>
            <template v-else-if="isOnlyCurrentPageSelected && totalPages > 1">
              已勾选<strong>本页</strong>：<strong>{{ pagedRows.length }}</strong>
              条明细（<strong>{{ selectedPeopleCount }}</strong> 人），当前筛选共
              <strong>{{ filteredRows.length }}</strong> 条
            </template>
            <template v-else>
              已勾选 <strong>{{ selectedRows.length }}</strong> 条明细（<strong>{{
                selectedPeopleCount
              }}</strong>
              人；本页 {{ currentPageSelectedCount }}/{{ pagedRows.length }} 条，当前筛选共
              {{ filteredRows.length }} 条）
            </template>
          </div>
          <div class="selection-actions">
            <button
              v-if="!allFilteredSelected && filteredRows.length > pagedRows.length"
              type="button"
              class="btn btn-secondary btn-sm"
              @click="selectAllFiltered"
            >
              选中全部筛选匹配（{{ filteredRows.length }} 条）
            </button>
            <button
              v-if="allFilteredSelected && totalPages > 1"
              type="button"
              class="btn btn-ghost btn-sm"
              @click="keepOnlyCurrentPageSelected"
            >
              仅选本页（{{ pagedRows.length }} 条）
            </button>
            <button type="button" class="btn btn-ghost btn-sm" @click="clearSelection">
              清空勾选
            </button>
          </div>
        </div>

        <p class="field-hint" role="status" v-if="detailState.phase.value === 'loading'">
          正在更新筛选结果…
        </p>
        <EmptyState
          v-else-if="filteredRows.length === 0"
          title="没有符合当前筛选条件的人员明细"
          description="可清空筛选查看全部候选人，或点击“生成影响预览”计算最新匹配结果。"
          action-label="重置筛选"
          @action="resetRowFilters"
        />

        <template v-else>
          <div ref="tableScrollRef" class="table-scroll">
            <table class="data-table" :class="{ 'is-preview-table': isPreExecution }">
              <thead>
                <tr>
                  <th v-if="!isPreExecution" class="col-check">
                    <input
                      type="checkbox"
                      aria-label="全选本页明细"
                      :title="`全选或取消本页 ${pagedRows.length} 条明细`"
                      :checked="allCurrentPageSelected"
                      :indeterminate="someCurrentPageSelected"
                      @change="toggleSelectCurrentPage"
                    />
                  </th>
                  <th>员工与岗位</th>
                  <th>设备与语种</th>
                  <th>预览结果</th>
                  <th>版本与换版影响</th>
                  <th v-if="!isPreExecution">发放 / 通知 / 访问权</th>
                  <th v-if="!isPreExecution">签收进度</th>
                  <th>原因与依据</th>
                  <th class="col-op">详情</th>
                </tr>
              </thead>
              <tbody>
                <tr
                  v-for="row in pagedRows"
                  :key="row.id"
                  :class="{
                    'row-diff-hl': Boolean(rowDiffLabel(row)),
                    'row-block-hl': row.result === 'BLOCK',
                  }"
                >
                  <td v-if="!isPreExecution" class="col-check">
                    <input
                      type="checkbox"
                      :aria-label="`选择 ${row.name}`"
                      :checked="selectedIdSet.has(row.id)"
                      @change="toggleRowSelect(row.id)"
                    />
                  </td>
                  <td>
                    <div class="cell-primary">
                      <strong>{{ row.name }}</strong>
                      <span class="mono muted">{{ row.employeeNo }}</span>
                    </div>
                    <div class="cell-sub">
                      {{ row.department }} · {{ row.region ?? '未登记地区' }} · {{ row.job }}
                    </div>
                  </td>
                  <td>
                    <div>{{ row.device || '通用' }}</div>
                    <div class="cell-sub">{{ formatLanguageLabel(row.language) }}</div>
                  </td>
                  <td>
                    <StatusBadge
                      :label="formatStatusBadge(row.result).label"
                      :tone="formatStatusBadge(row.result).tone"
                    />
                    <div v-if="rowDiffLabel(row)" class="diff-tag">{{ rowDiffLabel(row) }}</div>
                  </td>
                  <td>
                    <div class="cell-primary">
                      <span>{{ row.previous || '无旧版' }}</span>
                      <span class="muted">→</span>
                      <strong>{{ row.target || '待校对 / 无' }}</strong>
                      <span v-if="row.translationNo" class="mono muted">
                        译#{{ row.translationNo }}
                      </span>
                    </div>
                    <div v-if="row.fileName" class="cell-sub mono">{{ row.fileName }}</div>
                    <div
                      v-if="
                        row.result === 'READY' &&
                        detailState.data.value.required &&
                        row.required === false &&
                        row.allowDownload
                      "
                      class="cell-sub"
                    >
                      仅新增下载权限，无需重复签收
                    </div>
                  </td>
                  <td v-if="!isPreExecution">
                    <div class="multi-badges">
                      <StatusBadge
                        v-if="row.delivery !== 'NONE'"
                        :label="`发:${formatStatusBadge(row.delivery).label}`"
                        :tone="formatStatusBadge(row.delivery).tone"
                        :show-icon="false"
                      />
                      <StatusBadge
                        v-if="row.notice !== 'NONE'"
                        :label="`通:${formatStatusBadge(row.notice).label}`"
                        :tone="formatStatusBadge(row.notice).tone"
                        :show-icon="false"
                      />
                      <StatusBadge
                        v-if="row.access !== 'NONE'"
                        :label="`权:${formatStatusBadge(row.access).label}`"
                        :tone="formatStatusBadge(row.access).tone"
                        :show-icon="false"
                      />
                    </div>
                    <div v-if="row.accessReason" class="cell-sub">{{ row.accessReason }}</div>
                  </td>
                  <td v-if="!isPreExecution">
                    <div v-if="row.required === false && row.deliveredAt" class="cell-sub">
                      {{ row.openedAt ? '已打开' : '未打开' }} · 无需签收
                    </div>
                    <div v-else-if="row.signedAt" class="signed-ok">
                      已签 · {{ formatDateTime(row.signedAt, user?.timezone) }}
                    </div>
                    <div v-else-if="row.openedAt" class="cell-sub">
                      已打开未签 · 截止 {{ formatDateTime(row.dueAt, user?.timezone) }}
                    </div>
                    <div v-else-if="row.deliveredAt" class="cell-sub">
                      未打开 · 截止 {{ formatDateTime(row.dueAt, user?.timezone) }}
                    </div>
                    <div v-else class="cell-sub">—</div>
                  </td>
                  <td class="col-reason">
                    <div class="reason-text">{{ row.reason }}</div>
                    <div class="cell-sub">来源：{{ row.source }}</div>
                    <div v-if="row.exceptions?.length" class="cell-sub">
                      {{ exceptionText(row) }}
                    </div>
                  </td>
                  <td class="col-op">
                    <button type="button" class="btn btn-ghost btn-sm" @click="activeRow = row">
                      时间线
                    </button>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
          <PaginationBar v-model:page="page" v-model:size="pageSize" :total="filteredRows.length" />
        </template>
      </section>

      <!-- 批次审计事件 -->
      <section v-if="detailState.data.value.events.length > 0" class="surface-card events-card">
        <h3 class="sub-heading">批次操作与执行事件</h3>
        <ul class="ev-list">
          <li v-for="ev in detailState.data.value.events" :key="ev.id" class="ev-row">
            <span class="mono muted">{{ formatDateTime(ev.createdAt, user?.timezone) }}</span>
            <strong>{{ ev.actor }}</strong>
            <span class="ev-action">{{ ev.action }}</span>
            <span class="ev-detail">{{ ev.detail }}</span>
            <span v-if="ev.reason" class="muted">（原因：{{ ev.reason }}）</span>
          </li>
        </ul>
      </section>
    </template>

    <!-- 右侧单人决策与时间线抽屉（支持单条精确运维操作） -->
    <SlideDrawer
      :open="activeRow !== null"
      :title="activeRow ? `${activeRow.name}（${activeRow.employeeNo}）` : ''"
      subtitle="单人逐项匹配依据、文件绑定校验与完整事件时间线"
      width="560px"
      @close="activeRow = null"
    >
      <div v-if="activeRow" class="drawer-stack">
        <div class="drawer-kv">
          <div>
            <span class="kv-k">部门与岗位</span>
            <span
              >{{ activeRow.department }} · {{ activeRow.region ?? '未登记地区' }} ·
              {{ activeRow.job }}</span
            >
          </div>
          <div v-if="activeRow.exceptions?.length">
            <span class="kv-k">异常类型</span>
            <span>{{ exceptionText(activeRow) }}</span>
          </div>
          <div>
            <span class="kv-k">适用设备</span>
            <span>{{ activeRow.device || '通用' }}</span>
          </div>
          <div>
            <span class="kv-k">工作语言</span>
            <span>{{ formatLanguageLabel(activeRow.language) }}</span>
          </div>
          <div>
            <span class="kv-k">命中来源</span>
            <span>{{ activeRow.source }}</span>
          </div>
          <div>
            <span class="kv-k">预览结论</span>
            <StatusBadge
              :label="formatStatusBadge(activeRow.result).label"
              :tone="formatStatusBadge(activeRow.result).tone"
            />
          </div>
          <div>
            <span class="kv-k">判断依据</span>
            <span>{{ activeRow.reason }}</span>
          </div>
          <div>
            <span class="kv-k">原有版本</span>
            <span>{{ activeRow.previous || '无' }}</span>
          </div>
          <div>
            <span class="kv-k">目标与文件</span>
            <span>
              {{ activeRow.target || '待校对 / 无' }}
              <template v-if="activeRow.fileName"> · {{ activeRow.fileName }}</template>
            </span>
          </div>
          <div v-if="activeRow.sha256">
            <span class="kv-k">文件校验值</span>
            <span class="mono muted">{{ activeRow.sha256 }}</span>
          </div>
          <div>
            <span class="kv-k">交付与权限</span>
            <span>
              {{ activeRow.required === false ? '普通通知' : '必读签收' }} ·
              {{ activeRow.allowDownload ? '允许下载阅读件' : '仅在线查看' }}
            </span>
          </div>
          <div v-if="activeRow.accessReason">
            <span class="kv-k">授权状态说明</span>
            <span>{{ activeRow.accessReason }}</span>
          </div>
        </div>

        <h3 class="drawer-sub">执行与回执时间线</h3>
        <div class="drawer-kv">
          <div>
            <span class="kv-k">发放尝试</span>
            <span class="mono">
              {{ activeRow.attempts ?? 0 }} 次
              <template v-if="activeRow.lastAttemptAt">
                （最近 {{ formatDateTime(activeRow.lastAttemptAt, user?.timezone) }}）
              </template>
            </span>
          </div>
          <div>
            <span class="kv-k">获发时刻</span>
            <span class="mono">{{ formatDateTime(activeRow.deliveredAt, user?.timezone) }}</span>
          </div>
          <div>
            <span class="kv-k">发放通知</span>
            <span
              >{{ formatStatusBadge(activeRow.notice).label }}
              {{ formatDateTime(activeRow.sentAt, user?.timezone) }}</span
            >
          </div>
          <div v-if="activeRow.readAt">
            <span class="kv-k">通知已读</span>
            <span class="mono">{{ formatDateTime(activeRow.readAt, user?.timezone) }}</span>
          </div>
          <div>
            <span class="kv-k">最近催办</span>
            <span class="mono">{{ formatDateTime(activeRow.lastReminder, user?.timezone) }}</span>
          </div>
          <div>
            <span class="kv-k">签收截止</span>
            <span class="mono">{{ formatDateTime(activeRow.dueAt, user?.timezone) }}</span>
          </div>
          <div>
            <span class="kv-k">首次打开</span>
            <span class="mono">{{ formatDateTime(activeRow.openedAt, user?.timezone) }}</span>
          </div>
          <div>
            <span class="kv-k">最近下载</span>
            <span class="mono">{{ formatDateTime(activeRow.downloadedAt, user?.timezone) }}</span>
          </div>
          <div>
            <span class="kv-k">确认签收</span>
            <span class="mono">{{ formatDateTime(activeRow.signedAt, user?.timezone) }}</span>
          </div>
        </div>

        <RouterLink
          v-if="activeRow.translationId"
          :to="`/translations?task=${activeRow.translationId}`"
          class="btn btn-secondary btn-sm"
          @click="activeRow = null"
        >
          前往翻译工作台跟进
        </RouterLink>
      </div>

      <template v-if="activeRow && detailState.data.value?.status !== 'DRAFT'" #footer>
        <button
          v-if="canRemind && activeRow.canRemind"
          type="button"
          class="btn btn-secondary btn-sm"
          :disabled="actionBusy"
          @click="handleRemind(activeRow)"
        >
          催办此人
        </button>
        <button
          v-if="canManage && activeRow.delivery === 'FAILED' && activeRow.canRetry"
          type="button"
          class="btn btn-secondary btn-sm"
          :disabled="actionBusy"
          @click="handleRetry('DELIVERY', activeRow)"
        >
          重试发放
        </button>
        <button
          v-if="canManage && activeRow.notice === 'FAILED' && activeRow.canRetry"
          type="button"
          class="btn btn-secondary btn-sm"
          :disabled="actionBusy"
          @click="handleRetry('NOTICE', activeRow)"
        >
          仅重试通知
        </button>
        <button
          v-if="canManage && activeRow.canSupplement"
          type="button"
          class="btn btn-secondary btn-sm"
          :disabled="actionBusy"
          @click="openSupplementDrawer(activeRow)"
        >
          发起补发
        </button>
        <button
          v-if="canRecallAny && activeRow.canRecall"
          type="button"
          class="btn btn-danger btn-sm"
          :disabled="actionBusy"
          @click="openRecallDrawer(activeRow)"
        >
          定向撤回
        </button>
      </template>
    </SlideDrawer>

    <!-- 提交批次审批抽屉 -->
    <SlideDrawer
      :open="submitDrawerOpen"
      title="提交分发批次审批"
      subtitle="提交后将冻结本次预览快照（策略、名单、确切文件与缺口），发起人不可自审"
      width="460px"
      @close="submitDrawerOpen = false"
    >
      <div v-if="wholeBatch" class="drawer-stack">
        <div class="summary-banner">
          <div v-if="hasActiveFilter">提交审批覆盖整批，以下为全部预览结果。</div>
          <div>
            本次可发　<strong>{{ formatBatchImpact(wholeBatch, 'ready') }}</strong>
          </div>
          <div>
            缺译暂缓　<strong>{{ formatBatchImpact(wholeBatch, 'held') }}</strong>
          </div>
          <div>
            保留旧版　<strong>{{ formatBatchImpact(wholeBatch, 'kept') }}</strong>
          </div>
          <div>
            排除对象　<strong>{{ formatBatchImpact(wholeBatch, 'excluded') }}</strong>
          </div>
          <p class="field-hint">同一人涉及多个机型时，人数按主状态归类，项数按机型分别计算。</p>
        </div>

        <div>
          <label class="field-label" for="sub-rev">
            审批人（售后负责人）<span class="field-required">*</span>
          </label>
          <select id="sub-rev" v-model.number="submitForm.reviewerId" class="field-select">
            <option :value="0" disabled>请选择非本人的合格审批人</option>
            <option v-for="p in approverCandidates" :key="p.id" :value="p.id">
              {{ p.name }}（{{ p.employeeNo }} · {{ p.department }}）
            </option>
          </select>
          <p v-if="!approverCandidates.length" class="field-hint" role="status">
            暂无审批人可以处理本批次所有部门，请联系企业管理员核对审批权限和范围。
          </p>
        </div>

        <label v-if="wholeBatch.stats.held > 0" class="confirm-check">
          <input v-model="submitForm.confirmGaps" type="checkbox" />
          <span>
            我已核对缺译暂缓范围（{{
              formatBatchImpact(wholeBatch, 'held')
            }}）和旧版影响，确认提交部分先发审批。
          </span>
        </label>

        <div>
          <label class="field-label" for="sub-note">审批说明</label>
          <textarea
            id="sub-note"
            v-model="submitForm.note"
            class="field-textarea"
            placeholder="说明换版范围、旧版替代安排或特殊说明"
          />
        </div>
      </div>
      <template #footer>
        <button type="button" class="btn btn-secondary" @click="submitDrawerOpen = false">
          取消
        </button>
        <button
          type="button"
          class="btn btn-primary"
          :disabled="actionBusy || !submitForm.reviewerId"
          @click="handleSubmitBatch"
        >
          {{ actionBusy ? '提交中…' : `提交审批（可发 ${wholeBatch?.stats.ready ?? 0} 项）` }}
        </button>
      </template>
    </SlideDrawer>

    <!-- 缺译补发审批抽屉 -->
    <SlideDrawer
      :open="supplementDrawerOpen"
      title="发起缺译增量补发审批"
      subtitle="仅针对原暂缓且目标语种已通过校对的人员，沿用原明细不重复通知首批收件人"
      width="460px"
      @close="supplementDrawerOpen = false"
    >
      <div class="drawer-stack">
        <div class="summary-banner">
          <div>{{ supplementScopeSummary }}</div>
          <div class="cell-sub" style="margin-top: 4px">
            涉及人员：{{ formatPeopleSample(supplementTargets, 8) }}
          </div>
        </div>
        <div>
          <label class="field-label" for="sup-rev">
            补发审批人 <span class="field-required">*</span>
          </label>
          <select id="sup-rev" v-model.number="supplementForm.reviewerId" class="field-select">
            <option :value="0" disabled>请选择审批人</option>
            <option v-for="p in supplementCandidates" :key="p.id" :value="p.id">
              {{ p.name }}（{{ p.employeeNo }}）
            </option>
          </select>
          <p v-if="!supplementCandidates.length" class="field-hint" role="status">
            暂无审批人可以处理全部选中明细，请联系企业管理员核对审批范围。
          </p>
        </div>
        <div>
          <label class="field-label" for="sup-note">补发说明</label>
          <textarea
            id="sup-note"
            v-model="supplementForm.note"
            class="field-textarea"
            placeholder="说明已完成校对的目标语种与本次补发范围"
          />
        </div>
      </div>
      <template #footer>
        <button type="button" class="btn btn-secondary" @click="supplementDrawerOpen = false">
          取消
        </button>
        <button
          type="button"
          class="btn btn-primary"
          :disabled="actionBusy || !supplementForm.reviewerId || !supplementTargets.length"
          @click="handleSubmitSupplement"
        >
          提交补发审批（{{ supplementTargets.length }} 条）
        </button>
      </template>
    </SlideDrawer>

    <!-- B10 定向撤回与影响预览抽屉 -->
    <SlideDrawer
      :open="recallDrawerOpen"
      title="定向撤回与错误文件处置"
      subtitle="先区分错误类型并预览影响范围，再确认执行；撤回即时失效在线入口并保留历史回执"
      width="540px"
      @close="recallDrawerOpen = false"
    >
      <div class="drawer-stack">
        <div>
          <span class="field-label">错误类型 <span class="field-required">*</span></span>
          <div class="radio-stack">
            <label class="radio-card" :class="{ 'is-disabled': !canManage }">
              <input
                v-model="recallForm.type"
                type="radio"
                value="WRONG_TARGET"
                :disabled="!canManage"
                @change="recallForm.preview = null"
              />
              <div>
                <strong>发错对象（WRONG_TARGET）</strong>
                <div class="cell-sub">
                  仅撤销本批次来源的授权，保留员工其他独立合法授权。
                  <template v-if="!canManage">（当前账号无批次管理权限）</template>
                </div>
              </div>
            </label>
            <label class="radio-card" :class="{ 'is-disabled': !canDisable }">
              <input
                v-model="recallForm.type"
                type="radio"
                value="BAD_FILE"
                :disabled="!canDisable"
                @change="recallForm.preview = null"
              />
              <div>
                <strong>文件本身错误 · 全局停用（BAD_FILE）</strong>
                <div class="cell-sub">
                  停用该错误业务阅读件的全部正式授权来源，不误伤底层字节相同的独立资产。
                  <template v-if="!canDisable"
                    >（当前账号无全局停用文件权限，请联系资料负责人）</template
                  >
                </div>
              </div>
            </label>
          </div>
        </div>

        <div class="summary-banner">
          <div>
            拟撤回目标范围：<strong>{{ recallScopeSummary }}</strong>
          </div>
          <div v-if="recallTargets.length > 0" class="cell-sub" style="margin-top: 4px">
            涉及人员：{{ formatPeopleSample(recallTargets, 8) }}
          </div>
          <div style="margin-top: 8px">
            <button
              type="button"
              class="btn btn-secondary btn-sm"
              :disabled="actionBusy"
              @click="handlePreviewRecall"
            >
              预览撤回影响
            </button>
          </div>
        </div>

        <template v-if="recallForm.preview">
          <div class="impact-grid">
            <div class="impact-cell">
              <span>受影响总数</span><strong>{{ recallForm.preview.count }}</strong>
            </div>
            <div class="impact-cell">
              <span>当前待撤权</span><strong>{{ recallForm.preview.active ?? '—' }}</strong>
            </div>
            <div class="impact-cell">
              <span>历史已失效</span><strong>{{ recallForm.preview.historical ?? '—' }}</strong>
            </div>
            <div class="impact-cell">
              <span>未发 / 待执行</span><strong>{{ recallForm.preview.pending ?? 0 }}</strong>
            </div>
            <div class="impact-cell">
              <span>已打开</span><strong>{{ recallForm.preview.opened }}</strong>
            </div>
            <div class="impact-cell is-warn">
              <span>已下载（进处置清单）</span><strong>{{ recallForm.preview.downloaded }}</strong>
            </div>
            <div class="impact-cell">
              <span>已签收（保留回执）</span><strong>{{ recallForm.preview.signed }}</strong>
            </div>
            <div class="impact-cell">
              <span>其他来源仍有效</span><strong>{{ recallForm.preview.retained }}</strong>
            </div>
          </div>

          <div
            v-if="
              (recallForm.preview.files && recallForm.preview.files.length > 0) ||
              (recallForm.preview.batches && recallForm.preview.batches.length > 0)
            "
            class="scope-detail-box"
          >
            <div v-if="recallForm.preview.files?.length">
              <strong>受影响文件：</strong>{{ recallForm.preview.files.join('、') }}
            </div>
            <div v-if="recallForm.preview.batches?.length">
              <strong>受影响批次：</strong>{{ recallForm.preview.batches.join('、') }}
            </div>
          </div>

          <div class="local-copy-warn" role="note">
            <AlertTriangle :size="16" class="blocker-icon" />
            <div>
              <strong>已下载本地副本处置提示：</strong>
              平台可立即关闭所有在线阅读与历史下载链接，但<strong>无法承诺远程删除已下载到个人设备的本地文件</strong>。
              <template v-if="recallForm.preview.downloaded > 0">
                当前有
                <strong>{{ recallForm.preview.downloaded }}</strong>
                条记录曾下载本地副本，撤回后将自动进入处置清单并向本人发送停用核查通知。
              </template>
              <template v-else> 当前尚无已下载记录；撤回后不会自动恢复已过期的旧版本。 </template>
            </div>
          </div>
        </template>

        <div>
          <label class="field-label" for="recall-reason">
            撤回原因 <span class="field-required">*</span>
          </label>
          <textarea
            id="recall-reason"
            v-model="recallForm.reason"
            class="field-textarea"
            placeholder="填写撤回或停用原因，写入审计并通知受影响人员"
          />
        </div>
      </div>
      <template #footer>
        <button type="button" class="btn btn-secondary" @click="recallDrawerOpen = false">
          取消
        </button>
        <button
          type="button"
          class="btn btn-danger"
          :disabled="actionBusy || !recallForm.preview || !recallForm.reason.trim()"
          @click="handleExecuteRecall"
        >
          确认执行撤回
        </button>
      </template>
    </SlideDrawer>
  </div>
</template>

<style scoped>
.back-row {
  margin-bottom: 6px;
}

.compact-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}

.header-main {
  min-width: 0;
  flex: 1 1 340px;
}

.title-line {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.page-title {
  margin: 0;
  font-size: 20px;
  font-weight: 700;
  line-height: 1.25;
  color: var(--ink-primary);
}

.code-badge {
  padding: 2px 8px;
  border-radius: var(--radius-pill);
  background: var(--accent-soft);
  color: var(--accent);
  font-size: 12px;
  font-weight: 600;
}

.header-sub {
  margin: 4px 0 0;
  font-size: 12.5px;
  color: var(--ink-secondary);
}

.header-actions {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
  justify-content: flex-end;
}

.pad-20 {
  padding: 20px;
}

.notice-strip {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 14px;
  padding: 9px 14px;
  margin-bottom: 12px;
  border-radius: var(--radius-md);
  background: var(--accent-softer);
  border: 1px solid var(--accent-border);
  font-size: 12.5px;
}

.danger-txt {
  color: var(--tone-danger-fg);
}

.blocker-box {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
  padding: 10px 14px;
  margin-bottom: 12px;
  background: var(--tone-danger-bg);
  border: 1px solid var(--tone-danger-border);
  border-radius: var(--radius-md);
  color: var(--tone-danger-fg);
  font-size: 13px;
}

.blocker-body {
  flex: 1 1 300px;
}

.blocker-icon {
  flex-shrink: 0;
  margin-top: 2px;
}

.blocker-list {
  margin: 4px 0 0;
  padding-left: 18px;
}

.unit-pills {
  display: inline-flex;
  padding: 2px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--border-default);
  background: var(--bg-subtle);
}

.unit-btn {
  padding: 3px 10px;
  border-radius: calc(var(--radius-sm) - 2px);
  border: none;
  background: transparent;
  font-size: 12px;
  color: var(--ink-secondary);
  white-space: nowrap;
}

.unit-btn.is-active {
  background: var(--bg-surface);
  color: var(--accent);
  font-weight: 600;
  box-shadow: var(--shadow-xs);
}

.ops-bar {
  padding: 9px 14px;
  margin-bottom: 12px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.ops-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  font-size: 12.5px;
  color: var(--ink-secondary);
}

.meta-dot {
  color: var(--ink-muted);
}

.ops-right {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.ops-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.table-card {
  overflow: hidden;
}

.filter-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
  padding: 10px 14px;
  border-bottom: 1px solid var(--border-subtle);
}

.chip-row {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.filter-chip {
  padding: 4px 10px;
  border-radius: var(--radius-pill);
  border: 1px solid var(--border-subtle);
  background: var(--bg-surface);
  font-size: 12px;
  color: var(--ink-secondary);
}

.filter-chip.is-active {
  background: var(--accent-soft);
  border-color: var(--accent-border);
  color: var(--accent);
  font-weight: 600;
}

.extra-filters {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.mini-sel {
  width: 120px;
  height: 30px;
  font-size: 12px;
}

.search-input {
  width: 190px;
  height: 30px;
  font-size: 12.5px;
}

.is-diff-on {
  border-color: var(--accent);
  color: var(--accent);
  background: var(--accent-soft);
}

.selection-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px 12px;
  padding: 7px 14px;
  background: var(--accent-softer);
  border-bottom: 1px solid var(--accent-border);
  font-size: 12.5px;
}

.selection-summary {
  color: var(--ink-primary);
  line-height: 1.45;
}

.selection-actions {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.table-scroll {
  overflow: auto;
  max-height: min(58vh, 560px);
}

.data-table {
  width: 100%;
  border-collapse: collapse;
  min-width: 960px;
  font-size: 13px;
}

.data-table.is-preview-table {
  min-width: 760px;
}

.data-table th {
  position: sticky;
  top: 0;
  z-index: 2;
  text-align: left;
  padding: 9px 12px;
  font-size: 12px;
  font-weight: 600;
  color: var(--ink-muted);
  background: var(--bg-subtle);
  border-bottom: 1px solid var(--border-subtle);
  white-space: nowrap;
}

.data-table td {
  padding: 10px 12px;
  border-bottom: 1px solid var(--border-subtle);
  vertical-align: top;
}

.data-table tbody tr:hover {
  background: #fafbfe;
}

.row-diff-hl td {
  background: #fffdf0;
}

.row-block-hl td {
  background: var(--tone-danger-bg);
}

.diff-tag {
  margin-top: 4px;
  font-size: 11px;
  color: var(--tone-warning-fg);
  font-weight: 500;
}

.col-check {
  width: 38px;
  text-align: center;
}

.col-op {
  width: 78px;
}

.col-reason {
  max-width: 240px;
}

.cell-primary {
  display: flex;
  align-items: baseline;
  gap: 6px;
  color: var(--ink-primary);
  flex-wrap: wrap;
}

.cell-sub {
  margin-top: 2px;
  font-size: 12px;
  color: var(--ink-muted);
}

.muted {
  color: var(--ink-muted);
}

.multi-badges {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}

.signed-ok {
  color: var(--tone-success-fg);
  font-size: 12.5px;
  font-weight: 500;
}

.reason-text {
  color: var(--ink-primary);
  line-height: 1.45;
}

.events-card {
  margin-top: 16px;
  padding: 16px 18px;
}

.sub-heading {
  margin: 0 0 12px;
  font-size: 14.5px;
  font-weight: 600;
}

.ev-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
  font-size: 13px;
}

.ev-row {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.ev-action {
  color: var(--accent);
  font-weight: 500;
}

.drawer-stack {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.drawer-kv {
  display: flex;
  flex-direction: column;
  gap: 10px;
  font-size: 13px;
}

.drawer-kv > div {
  display: flex;
  align-items: baseline;
  gap: 12px;
  padding-bottom: 8px;
  border-bottom: 1px solid var(--border-subtle);
}

.kv-k {
  width: 90px;
  flex-shrink: 0;
  color: var(--ink-muted);
}

.drawer-sub {
  margin: 6px 0 0;
  font-size: 14px;
  font-weight: 600;
}

.summary-banner {
  padding: 12px 14px;
  background: var(--bg-subtle);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  font-size: 13px;
  line-height: 1.65;
}

.confirm-check {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  font-size: 13px;
  padding: 10px 12px;
  background: var(--tone-warning-bg);
  border: 1px solid var(--tone-warning-border);
  border-radius: var(--radius-sm);
}

.radio-stack {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.radio-card {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 10px 12px;
  border: 1px solid var(--border-default);
  border-radius: var(--radius-sm);
  cursor: pointer;
}

.radio-card.is-disabled {
  opacity: 0.56;
  cursor: not-allowed;
  background: var(--bg-subtle);
}

.impact-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
}

.impact-cell {
  padding: 10px 12px;
  border-radius: var(--radius-sm);
  background: var(--bg-subtle);
  display: flex;
  justify-content: space-between;
  font-size: 13px;
}

.impact-cell.is-warn {
  background: var(--tone-warning-bg);
  color: var(--tone-warning-fg);
}

.scope-detail-box {
  padding: 10px 12px;
  border-radius: var(--radius-sm);
  background: var(--bg-sidebar);
  border: 1px solid var(--border-subtle);
  font-size: 12.5px;
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.local-copy-warn {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 11px 13px;
  border-radius: var(--radius-sm);
  background: var(--tone-warning-bg);
  border: 1px solid var(--tone-warning-border);
  color: var(--tone-warning-fg);
  font-size: 12.5px;
  line-height: 1.55;
}
</style>
