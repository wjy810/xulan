<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import {
  AlertTriangle,
  ArrowUpRight,
  Eye,
  Filter,
  RefreshCw,
  RotateCcw,
  ShieldAlert,
  Users,
} from 'lucide-vue-next';
import { fetchBatchDetail, fetchBatches, type BatchDetailQuery } from '@/api/distribution';
import BatchExportButton from '@/components/distribution/BatchExportButton.vue';
import {
  exceptionText,
  trackingFields,
  updateTracking,
  type TrackingQuery,
} from '@/components/distribution/batchTracking';
import PaginationBar from '@/components/common/PaginationBar.vue';
import { matchesMetric, matchesReportKeyword, metricLabels } from '@/utils/batchMetrics';
import { parseDateTimeInZone, resolveTenantTimezone } from '@/utils/timezone';
import EmptyState from '@/components/common/EmptyState.vue';
import ErrorBanner from '@/components/common/ErrorBanner.vue';
import MetricCard from '@/components/common/MetricCard.vue';
import PageHeader from '@/components/common/PageHeader.vue';
import SlideDrawer from '@/components/common/SlideDrawer.vue';
import StatusBadge from '@/components/common/StatusBadge.vue';
import { useAsyncState } from '@/composables/useAsyncState';
import { useAuth } from '@/stores/auth';
import { ensureGlobalOptions, useGlobalOptions } from '@/stores/options';
import type { PageResponse } from '@/types/api';
import type { BatchDetail, BatchItem, BatchMetric, BatchRow, BatchStats } from '@/types/domain';
import {
  formatDateTime,
  formatLanguageLabel,
  formatServerPercent,
  formatStatusBadge,
} from '@/utils/format';

const route = useRoute();
const router = useRouter();
const { user } = useAuth();
const { options } = useGlobalOptions();

const batchesState = useAsyncState<PageResponse<BatchItem>>((r) => r.items.length === 0);
const reportState = useAsyncState<BatchDetail>();

const selectedBatchId = ref<number>(0);
const filters = ref<TrackingQuery>({});
const fields = computed(() => trackingFields(reportState.data.value?.filterOptions, options.value));
const unit = ref<'obligations' | 'people'>('obligations');

const drillMetrics = {
  ALL: '',
  ORIGINAL: 'original',
  CURRENT: 'current',
  DELIVERED: 'delivered',
  PENDING: 'pending',
  HELD: 'held',
  FAILED: 'failed',
  UNSIGNED: 'unsigned',
  REMIND: 'toRemind',
  NOW: 'remindNow',
  OVERDUE: 'overdue',
  NOTICE_FAILED: 'noticeFailed',
  ACTIVE: 'active',
  RECALLED: 'recalled',
  EXPIRED: 'expired',
  REPLACED: 'replaced',
  SIGNED: 'signed',
  REQUIRED: 'requiredCurrent',
  SENT_REQUIRED: 'requiredSent',
  CANCELLED: 'cancelled',
  OPENED: 'openedUnsigned',
  LATE: 'late',
  EXPIRED_UNSIGNED: 'expiredUnsigned',
  KEPT: 'kept',
  EXCLUDED: 'excluded',
  DOWNLOADED: 'downloaded',
} as const satisfies Record<string, BatchMetric | ''>;
type DrillKey = keyof typeof drillMetrics;
const drillKey = ref<DrillKey>('ALL');
const selectedMetric = computed(() => drillMetrics[drillKey.value]);
const drillTitle = computed(() =>
  selectedMetric.value ? metricLabels[selectedMetric.value] : '全部明细',
);
const rowKeyword = ref('');
const rowPage = ref(1);
const rowSize = ref(20);
const batchSearch = ref('');
const batchTerm = ref('');
const batchPage = ref(1);
const batchSize = 20;
const deliveredFrom = ref('');
const deliveredTo = ref('');
const tenantZone = computed(() => resolveTenantTimezone(user.value?.tenantTimezone));
const timeError = computed(() => {
  const from = parseDateTimeInZone(deliveredFrom.value, tenantZone.value);
  const to = parseDateTimeInZone(deliveredTo.value, tenantZone.value);
  if ((deliveredFrom.value && !from) || (deliveredTo.value && !to))
    return '时间无效，请检查企业时区下的日期与时间。';
  return from && to && from >= to ? '获发结束时间必须晚于开始时间。' : '';
});
const activeRow = ref<BatchRow | null>(null);

const currentQuery = computed<BatchDetailQuery>(() => ({
  ...filters.value,
  unit: unit.value,
  deliveredFrom: parseDateTimeInZone(deliveredFrom.value, tenantZone.value) ?? undefined,
  deliveredTo: parseDateTimeInZone(deliveredTo.value, tenantZone.value) ?? undefined,
}));

const hasServerFilter = computed(() =>
  Boolean(
    Object.values(filters.value).some((value) => value != null) ||
    deliveredFrom.value ||
    deliveredTo.value,
  ),
);

const displayStats = computed<BatchStats | null>(() => {
  const d = reportState.data.value;
  if (!d) return null;
  if (unit.value === 'people' && d.personStats) {
    return d.personStats;
  }
  return d.stats;
});

const unitLabel = computed(() => (unit.value === 'people' ? '去重人数' : '义务数'));

const filteredRows = computed<BatchRow[]>(() =>
  (reportState.data.value?.rows ?? []).filter(
    (r) =>
      matchesMetric(r, selectedMetric.value, unit.value) &&
      matchesReportKeyword(r, rowKeyword.value),
  ),
);
const visiblePeople = computed(() => new Set(filteredRows.value.map((r) => r.memberId)).size);
const pagedRows = computed(() =>
  filteredRows.value.slice((rowPage.value - 1) * rowSize.value, rowPage.value * rowSize.value),
);
const choices = computed<BatchItem[]>(() => {
  const list = batchesState.data.value?.items ?? [];
  const selected = reportState.data.value;
  return selected &&
    selected.id === selectedBatchId.value &&
    !list.some((item) => item.id === selected.id)
    ? [selected, ...list]
    : list;
});

function toggleDrill(next: DrillKey): void {
  drillKey.value = drillKey.value === next ? 'ALL' : next;
}

async function loadReport(): Promise<void> {
  activeRow.value = null;
  if (!selectedBatchId.value || timeError.value) {
    reportState.reset();
    return;
  }
  const snapshot = { ...currentQuery.value };
  const id = selectedBatchId.value;
  await reportState.execute((signal) => fetchBatchDetail(id, snapshot, signal));
}

async function loadBatchList(): Promise<void> {
  const res = await batchesState.execute((signal) =>
    fetchBatches(
      { q: batchTerm.value || undefined, page: batchPage.value, size: batchSize },
      signal,
    ),
  );
  if (!res || selectedBatchId.value) return;
  const requested = Number(route.query.batchId);
  selectedBatchId.value =
    Number.isSafeInteger(requested) && requested > 0 ? requested : (res.items[0]?.id ?? 0);
  if (selectedBatchId.value) await loadReport();
}
function searchBatches(clear = false) {
  if (clear) batchSearch.value = '';
  batchTerm.value = batchSearch.value.trim();
  batchPage.value = 1;
  void loadBatchList();
}
function changeBatchPage(delta: number) {
  batchPage.value += delta;
  void loadBatchList();
}

function resetFilters(): void {
  filters.value = {};
  deliveredFrom.value = '';
  deliveredTo.value = '';
  drillKey.value = 'ALL';
  rowKeyword.value = '';
}

function handleBatchChange(event: Event): void {
  const val = Number((event.target as HTMLSelectElement).value);
  selectedBatchId.value = Number.isFinite(val) ? val : 0;
  drillKey.value = 'ALL';
  rowKeyword.value = '';
  if (selectedBatchId.value > 0) {
    void router.replace({ query: { ...route.query, batchId: String(selectedBatchId.value) } });
    void loadReport();
  }
}

watch(
  () => route.query.batchId,
  (value) => {
    const target = Number(value);
    if (Number.isSafeInteger(target) && target > 0 && target !== selectedBatchId.value) {
      selectedBatchId.value = target;
      drillKey.value = 'ALL';
      rowKeyword.value = '';
      void loadReport();
    }
  },
);
watch(
  [rowKeyword, drillKey, rowSize, unit, selectedBatchId, filters, deliveredFrom, deliveredTo],
  () => {
    rowPage.value = 1;
  },
);
watch(
  () => filteredRows.value.length,
  (n) => {
    rowPage.value = Math.min(rowPage.value, Math.max(1, Math.ceil(n / rowSize.value)));
  },
);
watch([filters, unit, deliveredFrom, deliveredTo], () => {
  if (selectedBatchId.value > 0) {
    void loadReport();
  }
});

onMounted(() => {
  void ensureGlobalOptions().catch(() => {
    /* 字典失败由主请求独立反馈 */
  });
  void loadBatchList();
});
</script>

<template>
  <div class="reports-page">
    <PageHeader
      title="对账报表与统计下钻"
      subtitle="区分发放进度、跟进签收与当前访问权，按部门、设备与语种实时下钻并导出一致对账单"
      code="B12"
    >
      <template #actions>
        <button type="button" class="btn btn-secondary" @click="loadReport">
          <RefreshCw :size="15" />
          <span>刷新报表</span>
        </button>
        <RouterLink
          v-if="selectedBatchId > 0"
          :to="`/distribution/batches/${selectedBatchId}`"
          class="btn btn-secondary"
        >
          <span>进入批次运维</span>
          <ArrowUpRight :size="15" />
        </RouterLink>
        <BatchExportButton
          v-if="reportState.data.value && selectedBatchId === reportState.data.value.id"
          primary
          :batch-id="selectedBatchId"
          :disabled="reportState.phase.value !== 'ready' || !filteredRows.length || !!timeError"
          :selection="{
            previewId: reportState.data.value.previewId ?? 0,
            filters: currentQuery,
            metric: selectedMetric,
            keyword: rowKeyword.trim(),
          }"
          label="按当前筛选导出 CSV"
        />
      </template>
    </PageHeader>

    <section class="surface-card filter-panel" aria-label="报表筛选条件">
      <form
        class="batch-search"
        role="search"
        aria-label="查找历史批次"
        @submit.prevent="searchBatches()"
      >
        <input
          v-model="batchSearch"
          type="search"
          class="field-input"
          aria-label="搜索历史批次"
          placeholder="按编号、标题、资产或发起人查找批次"
          maxlength="100"
        />
        <button class="btn btn-secondary btn-sm" type="submit">查找批次</button>
        <button
          v-if="batchTerm"
          class="btn btn-ghost btn-sm"
          type="button"
          @click="searchBatches(true)"
        >
          清空
        </button>
        <span v-if="batchesState.data.value" class="muted" role="status">
          {{ batchTerm ? '匹配' : '全部' }} {{ batchesState.data.value.total }} 批
          <template v-if="batchesState.data.value.total > batchSize">
            · 第 {{ batchPage }} 页</template
          >
          <template v-if="choices.length > batchesState.data.value.items.length">
            · 当前批次已置顶</template
          >
        </span>
        <template v-if="(batchesState.data.value?.total ?? 0) > batchSize">
          <button
            type="button"
            class="btn btn-ghost btn-sm"
            :disabled="batchPage === 1 || batchesState.phase.value === 'loading'"
            @click="changeBatchPage(-1)"
          >
            上一组
          </button>
          <button
            type="button"
            class="btn btn-ghost btn-sm"
            :disabled="
              batchPage * batchSize >= (batchesState.data.value?.total ?? 0) ||
              batchesState.phase.value === 'loading'
            "
            @click="changeBatchPage(1)"
          >
            下一组
          </button>
        </template>
      </form>
      <div class="filter-row">
        <label class="filter-field batch-field">
          <span class="field-label">统计批次</span>
          <select
            class="field-select"
            :value="selectedBatchId"
            :disabled="batchesState.phase.value === 'loading'"
            aria-label="选择统计批次"
            @change="handleBatchChange"
          >
            <option v-if="!choices.length" :value="0">暂无可用批次</option>
            <option v-for="b in choices" :key="b.id" :value="b.id">
              {{ b.code }} · {{ b.title }}（{{ formatStatusBadge(b.status).label }}）
            </option>
          </select>
        </label>

        <label v-for="field in fields" :key="field.key" class="filter-field">
          <span class="field-label">{{ field.label }}</span>
          <select
            class="field-select"
            :aria-label="`按${field.label}筛选`"
            :value="filters[field.key] ?? ''"
            @change="filters = updateTracking(filters, field, $event)"
          >
            <option value="">全部{{ field.label }}</option>
            <option
              v-if="
                filters[field.key] != null &&
                !field.options.some((item) => item.value === filters[field.key])
              "
              :value="filters[field.key]"
            >
              当前批次无此{{ field.label }}
            </option>
            <option v-for="item in field.options" :key="item.value" :value="item.value">
              {{ item.name }}
            </option>
          </select>
        </label>

        <div class="filter-field unit-field">
          <span class="field-label">统计口径</span>
          <div class="unit-switch" role="group" aria-label="切换统计单位">
            <button
              type="button"
              class="unit-btn"
              :class="{ 'is-active': unit === 'obligations' }"
              @click="unit = 'obligations'"
            >
              按义务数
            </button>
            <button
              type="button"
              class="unit-btn"
              :class="{ 'is-active': unit === 'people' }"
              @click="unit = 'people'"
            >
              按去重人数
            </button>
          </div>
        </div>

        <div class="filter-actions">
          <button
            v-if="hasServerFilter || drillKey !== 'ALL' || rowKeyword"
            type="button"
            class="btn btn-ghost btn-sm"
            @click="resetFilters"
          >
            <RotateCcw :size="14" />
            <span>清空筛选</span>
          </button>
        </div>
      </div>
      <details class="time-filter">
        <summary>按实际获发时间筛选{{ deliveredFrom || deliveredTo ? '（已启用）' : '' }}</summary>
        <div class="time-inputs">
          <label
            >开始（含）<input
              type="datetime-local"
              class="field-input"
              v-model="deliveredFrom"
              aria-label="获发开始时间"
          /></label>
          <label
            >结束（不含）<input
              type="datetime-local"
              class="field-input"
              v-model="deliveredTo"
              aria-label="获发结束时间"
              :aria-invalid="!!timeError"
          /></label>
          <span class="muted"
            >使用企业时区 {{ tenantZone }}。设置时间范围后仅统计已获发的明细。</span
          >
        </div>
        <p v-if="timeError" role="alert" class="time-error">{{ timeError }}</p>
      </details>
    </section>

    <ErrorBanner
      v-if="batchesState.phase.value === 'error' && batchesState.error.value"
      :title="batchesState.error.value.title"
      :message="batchesState.error.value.message"
      :code="batchesState.error.value.code"
      :trace-id="batchesState.error.value.traceId"
      @retry="loadBatchList"
    />

    <EmptyState
      v-else-if="batchesState.phase.value === 'empty' && !selectedBatchId"
      title="当前还没有可统计的分发批次"
      description="创建并预览或执行分发批次后，可在此按部门、设备、语种下钻对账并导出 CSV。"
    >
      <template #actions>
        <RouterLink to="/distribution/batches" class="btn btn-primary">前往批次管理</RouterLink>
      </template>
    </EmptyState>

    <ErrorBanner
      v-else-if="reportState.phase.value === 'error' && reportState.error.value"
      :title="reportState.error.value.title"
      :message="reportState.error.value.message"
      :code="reportState.error.value.code"
      :trace-id="reportState.error.value.traceId"
      @retry="loadReport"
    />

    <div v-else-if="reportState.phase.value === 'loading'" class="surface-card loading-box">
      正在计算服务端统计与明细数据…
    </div>

    <template v-else-if="reportState.data.value && displayStats">
      <!-- 批次上下文与范围说明 -->
      <section class="surface-card meta-bar">
        <div class="meta-main">
          <div class="meta-title-line">
            <span class="mono code-chip">{{ reportState.data.value.code }}</span>
            <h2 class="meta-title">{{ reportState.data.value.title }}</h2>
            <StatusBadge
              :label="formatStatusBadge(reportState.data.value.status).label"
              :tone="formatStatusBadge(reportState.data.value.status).tone"
            />
            <StatusBadge
              :label="formatStatusBadge(reportState.data.value.followup).label"
              :tone="formatStatusBadge(reportState.data.value.followup).tone"
            />
            <StatusBadge v-if="reportState.data.value.scoped" label="按管辖范围过滤" tone="info" />
          </div>
          <p class="meta-sub">
            资产：<strong>{{ reportState.data.value.assetTitle }}</strong>
            <span class="dot">·</span>
            修订：<strong>{{
              reportState.data.value.revisionNo ? `V${reportState.data.value.revisionNo}` : '未定稿'
            }}</strong>
            <span class="dot">·</span>
            当前统计口径：<strong>{{ unitLabel }}</strong>
            <span class="dot">·</span>
            候选人数 <strong>{{ displayStats.candidates }}</strong>
            <template v-if="reportState.data.value.asOf">
              · 统计于 {{ formatDateTime(reportState.data.value.asOf, user?.timezone) }}（{{
                user?.timezone
              }}）</template
            >
            <template v-if="reportState.data.value.closedAt">
              <span class="dot">·</span>
              结案时间：{{ formatDateTime(reportState.data.value.closedAt, user?.timezone) }}（{{
                reportState.data.value.closeReason || '无备注'
              }}）
            </template>
          </p>
        </div>

        <div
          v-if="
            (reportState.data.value.postCloseRecalls ?? 0) > 0 ||
            (reportState.data.value.openIssues ?? 0) > 0
          "
          class="meta-alerts"
        >
          <span v-if="(reportState.data.value.postCloseRecalls ?? 0) > 0" class="alert-pill warn">
            <ShieldAlert :size="14" />
            整批结案后追加撤回 {{ reportState.data.value.postCloseRecalls }} 条
          </span>
          <span v-if="(reportState.data.value.openIssues ?? 0) > 0" class="alert-pill danger">
            <AlertTriangle :size="14" />
            未结工单 {{ reportState.data.value.openIssues }} 条
          </span>
        </div>
      </section>

      <!-- 三大核心比率（严格展示分子/分母与“不适用”口径） -->
      <section class="rate-grid" aria-label="核心完成率指标">
        <article class="surface-card rate-card">
          <div class="rate-head">
            <span class="rate-title">发放覆盖率</span>
            <span class="rate-tag">{{ unitLabel }}</span>
          </div>
          <div class="rate-value tabular-nums">
            {{ formatServerPercent(displayStats.coverage) }}
          </div>
          <div class="rate-formula tabular-nums">
            分子：已发放 <strong>{{ displayStats.delivered }}</strong> / 分母：当前应发
            <strong>{{ displayStats.current }}</strong>
          </div>
          <p class="rate-note">
            原始应发 {{ displayStats.original }}，补发与失败重试不增加原始应发分母。
          </p>
        </article>

        <article class="surface-card rate-card">
          <div class="rate-head">
            <span class="rate-title">已发签收率</span>
            <span class="rate-tag">{{ unitLabel }}</span>
          </div>
          <div class="rate-value tabular-nums tone-success">
            {{ formatServerPercent(displayStats.signRate) }}
          </div>
          <div class="rate-formula tabular-nums">
            分子：已签收 <strong>{{ displayStats.signed }}</strong> / 分母：已发应签
            <strong>{{ displayStats.requiredSent ?? displayStats.delivered }}</strong>
          </div>
          <p class="rate-note">仅统计要求签收且已发出的义务；分母为 0 时按口径显示“不适用”。</p>
        </article>

        <article class="surface-card rate-card">
          <div class="rate-head">
            <span class="rate-title">全体应签完成率</span>
            <span class="rate-tag">{{ unitLabel }}</span>
          </div>
          <div class="rate-value tabular-nums tone-info">
            {{ formatServerPercent(displayStats.completion) }}
          </div>
          <div class="rate-formula tabular-nums">
            分子：已签收 <strong>{{ displayStats.signed }}</strong> / 分母：全体应签
            <strong>{{ displayStats.requiredCurrent ?? displayStats.current }}</strong>
          </div>
          <p class="rate-note">反映当前全部应签对象（含缺译暂缓与未发）的最终签收达成情况。</p>
        </article>
      </section>

      <!-- 三维度分层统计：发放进度 / 跟进签收 / 当前访问权（支持点击下钻） -->
      <section class="dimension-grid">
        <div class="surface-card dim-card">
          <header class="dim-head">
            <h3>1. 发放进度（{{ unitLabel }}）</h3>
            <span class="muted">点击卡片可下钻明细</span>
          </header>
          <div class="dim-metrics">
            <MetricCard
              label="原始应发"
              clickable
              :active="drillKey === 'ORIGINAL'"
              @click="toggleDrill('ORIGINAL')"
              :value="displayStats.original"
              :caption="`当前应发 ${displayStats.current}`"
            />
            <MetricCard
              label="已发放"
              :value="displayStats.delivered"
              tone="success"
              clickable
              :active="drillKey === 'DELIVERED'"
              @click="toggleDrill('DELIVERED')"
            />
            <MetricCard
              label="待执行"
              :value="displayStats.pending ?? 0"
              tone="info"
              clickable
              :active="drillKey === 'PENDING'"
              @click="toggleDrill('PENDING')"
            />
            <MetricCard
              label="缺译暂缓"
              :value="displayStats.held"
              tone="warning"
              clickable
              :active="drillKey === 'HELD'"
              @click="toggleDrill('HELD')"
            />
            <MetricCard
              label="发放失败"
              :value="displayStats.failed"
              :tone="displayStats.failed > 0 ? 'danger' : 'neutral'"
              clickable
              :active="drillKey === 'FAILED'"
              @click="toggleDrill('FAILED')"
            />
            <MetricCard
              label="已取消"
              clickable
              :active="drillKey === 'CANCELLED'"
              @click="toggleDrill('CANCELLED')"
              :value="displayStats.cancelled"
              :caption="`保留 ${displayStats.kept} · 排除 ${displayStats.excluded}`"
            />
          </div>
        </div>

        <div class="surface-card dim-card">
          <header class="dim-head">
            <h3>2. 跟进与签收（{{ unitLabel }}）</h3>
            <span class="muted">区分已发应签与全体应签</span>
          </header>
          <div class="dim-metrics">
            <MetricCard
              label="已发应签 / 全体应签"
              clickable
              :active="drillKey === 'SENT_REQUIRED'"
              @click="toggleDrill('SENT_REQUIRED')"
              :value="`${displayStats.requiredSent ?? displayStats.delivered} / ${displayStats.requiredCurrent ?? displayStats.current}`"
              caption="签收率与完成率分母"
            />
            <MetricCard
              label="已签收"
              clickable
              :active="drillKey === 'SIGNED'"
              @click="toggleDrill('SIGNED')"
              :value="displayStats.signed"
              tone="success"
              :caption="`打开未签 ${displayStats.openedUnsigned ?? '—'}`"
            />
            <MetricCard
              label="应签未签"
              :value="displayStats.unsigned ?? 0"
              :tone="(displayStats.unsigned ?? 0) > 0 ? 'warning' : 'neutral'"
              clickable
              :active="drillKey === 'UNSIGNED'"
              @click="toggleDrill('UNSIGNED')"
            />
            <MetricCard
              label="应催签"
              :value="displayStats.toRemind"
              :caption="`现在可催 ${displayStats.remindNow ?? 0}`"
              tone="info"
              clickable
              :active="drillKey === 'REMIND'"
              @click="toggleDrill('REMIND')"
            />
            <MetricCard
              label="已逾期"
              :value="displayStats.overdue"
              :tone="displayStats.overdue > 0 ? 'danger' : 'neutral'"
              clickable
              :active="drillKey === 'OVERDUE'"
              @click="toggleDrill('OVERDUE')"
            />
            <MetricCard
              label="通知失败"
              :value="displayStats.noticeFailed ?? 0"
              :tone="(displayStats.noticeFailed ?? 0) > 0 ? 'danger' : 'neutral'"
              clickable
              :active="drillKey === 'NOTICE_FAILED'"
              @click="toggleDrill('NOTICE_FAILED')"
            />
          </div>
        </div>

        <div class="surface-card dim-card dim-access">
          <header class="dim-head">
            <h3>3. 当前访问权状态（{{ unitLabel }}）</h3>
            <span class="muted">独立于历史签收记录</span>
          </header>
          <div class="dim-metrics access-metrics">
            <MetricCard
              label="当前有效"
              :value="displayStats.active ?? 0"
              tone="success"
              clickable
              :active="drillKey === 'ACTIVE'"
              @click="toggleDrill('ACTIVE')"
            />
            <MetricCard
              label="已撤回"
              :value="displayStats.recalled"
              :tone="displayStats.recalled > 0 ? 'danger' : 'neutral'"
              clickable
              :active="drillKey === 'RECALLED'"
              @click="toggleDrill('RECALLED')"
            />
            <MetricCard
              label="已到期"
              :value="displayStats.expired ?? 0"
              clickable
              :active="drillKey === 'EXPIRED'"
              @click="toggleDrill('EXPIRED')"
            />
            <MetricCard
              label="已被新版替代"
              :value="displayStats.replaced ?? 0"
              clickable
              :active="drillKey === 'REPLACED'"
              @click="toggleDrill('REPLACED')"
            />
          </div>
        </div>
      </section>

      <!-- 明细下钻表格 -->
      <section class="surface-card table-card">
        <div class="table-toolbar">
          <div class="toolbar-left">
            <Users :size="16" class="muted" />
            <strong>下钻明细列表</strong>
            <span class="count-pill tabular-nums">
              {{ visiblePeople }} 人 · {{ filteredRows.length }} /
              {{ reportState.data.value.rows.length }} 条明细
            </span>
            <span v-if="drillKey !== 'ALL'" class="drill-pill">
              <Filter :size="12" />
              <span>{{ drillTitle }}</span>
              <button
                type="button"
                class="drill-clear"
                aria-label="取消当前下钻条件"
                @click="drillKey = 'ALL'"
              >
                ×
              </button>
            </span>
          </div>
          <div class="toolbar-right">
            <label class="field-label">
              <select class="field-select" aria-label="下钻统计项" v-model="drillKey">
                <option v-for="(metric, key) in drillMetrics" :key="key" :value="key">
                  {{ metric ? metricLabels[metric] : '全部明细'
                  }}{{ metric ? ' (' + (displayStats[metric] ?? 0) + ')' : '' }}
                </option>
              </select>
            </label>
            <input
              v-model="rowKeyword"
              maxlength="160"
              type="search"
              class="search-input"
              placeholder="在当前筛选结果中搜索姓名、工号、部门、设备…"
              aria-label="搜索明细"
            />
          </div>
        </div>

        <EmptyState
          v-if="filteredRows.length === 0"
          title="当前筛选条件下没有匹配的明细记录"
          description="可调整上方部门、设备、语种或取消指标卡下钻条件。"
        >
          <template #actions>
            <button type="button" class="btn btn-secondary btn-sm" @click="resetFilters">
              清空筛选
            </button>
          </template>
        </EmptyState>

        <div v-else class="table-scroll">
          <table class="data-table">
            <thead>
              <tr>
                <th>员工与工号</th>
                <th>部门 / 地区 / 岗位</th>
                <th>设备与语种</th>
                <th>判定与来源</th>
                <th>发放 / 通知 / 访问权</th>
                <th>目标文件与版本</th>
                <th>打开 / 签收时间</th>
                <th>详情</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="row in pagedRows" :key="row.id">
                <td>
                  <div class="cell-primary">{{ row.name }}</div>
                  <div class="mono muted cell-sub">{{ row.employeeNo }}</div>
                </td>
                <td>
                  <div>{{ row.department }}</div>
                  <div class="muted cell-sub">{{ row.region ?? '未登记地区' }} · {{ row.job }}</div>
                </td>
                <td>
                  <div>{{ row.device }}</div>
                  <div class="muted cell-sub">{{ formatLanguageLabel(row.language) }}</div>
                </td>
                <td>
                  <StatusBadge
                    :label="formatStatusBadge(row.result).label"
                    :tone="formatStatusBadge(row.result).tone"
                  />
                  <div class="muted cell-sub" :title="row.reason">
                    {{ row.source || row.reason }}
                  </div>
                  <div v-if="row.exceptions?.length" class="muted cell-sub">
                    {{ exceptionText(row) }}
                  </div>
                </td>
                <td>
                  <div class="status-stack">
                    <StatusBadge
                      :label="`发:${formatStatusBadge(row.delivery).label}`"
                      :tone="formatStatusBadge(row.delivery).tone"
                      :show-icon="false"
                    />
                    <StatusBadge
                      :label="`通:${formatStatusBadge(row.notice).label}`"
                      :tone="formatStatusBadge(row.notice).tone"
                      :show-icon="false"
                    />
                    <StatusBadge
                      :label="`权:${formatStatusBadge(row.access).label}`"
                      :tone="formatStatusBadge(row.access).tone"
                      :show-icon="false"
                    />
                  </div>
                </td>
                <td>
                  <div>{{ row.target || '—' }}</div>
                  <div v-if="row.fileName" class="muted cell-sub mono">{{ row.fileName }}</div>
                </td>
                <td class="mono cell-sub">
                  <div>开：{{ formatDateTime(row.openedAt, user?.timezone) }}</div>
                  <div>签：{{ formatDateTime(row.signedAt, user?.timezone) }}</div>
                  <div v-if="row.dueAt" class="muted">
                    止：{{ formatDateTime(row.dueAt, user?.timezone) }}
                  </div>
                </td>
                <td>
                  <button type="button" class="btn btn-ghost btn-sm" @click="activeRow = row">
                    <Eye :size="14" />
                    <span>档案</span>
                  </button>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
        <PaginationBar
          v-if="filteredRows.length"
          v-model:page="rowPage"
          v-model:size="rowSize"
          :total="filteredRows.length"
        />
      </section>
    </template>

    <!-- 个人义务完整档案抽屉 -->
    <SlideDrawer
      :open="Boolean(activeRow)"
      :title="activeRow ? `${activeRow.name}（${activeRow.employeeNo}）义务档案` : ''"
      :subtitle="
        activeRow
          ? `${activeRow.department} · ${activeRow.job} · ${activeRow.device} / ${formatLanguageLabel(activeRow.language)}`
          : ''
      "
      width="560px"
      @close="activeRow = null"
    >
      <div v-if="activeRow" class="drawer-detail">
        <div class="kv-grid">
          <div class="kv-item">
            <span class="kv-label">判定结果</span>
            <StatusBadge
              :label="formatStatusBadge(activeRow.result).label"
              :tone="formatStatusBadge(activeRow.result).tone"
            />
          </div>
          <div class="kv-item">
            <span class="kv-label">命中来源</span>
            <span>{{ activeRow.source || '—' }}</span>
          </div>
          <div class="kv-item">
            <span class="kv-label">发放状态</span>
            <StatusBadge
              :label="formatStatusBadge(activeRow.delivery).label"
              :tone="formatStatusBadge(activeRow.delivery).tone"
            />
          </div>
          <div class="kv-item">
            <span class="kv-label">通知状态</span>
            <StatusBadge
              :label="formatStatusBadge(activeRow.notice).label"
              :tone="formatStatusBadge(activeRow.notice).tone"
            />
          </div>
          <div v-if="activeRow.exceptions?.length" class="kv-item">
            <span class="kv-label">异常类型</span><span>{{ exceptionText(activeRow) }}</span>
          </div>
          <div class="kv-item">
            <span class="kv-label">当前访问权</span>
            <StatusBadge
              :label="formatStatusBadge(activeRow.access).label"
              :tone="formatStatusBadge(activeRow.access).tone"
            />
          </div>
          <div class="kv-item">
            <span class="kv-label">签收与下载规则</span>
            <span>
              {{ activeRow.required === false ? '仅阅读通知' : '必须签收' }} ·
              {{ activeRow.allowDownload ? '允许下载' : '仅在线阅读' }}
            </span>
          </div>
          <div class="kv-item full">
            <span class="kv-label">判定与状态说明</span>
            <span>{{ activeRow.reason }}</span>
          </div>
          <div v-if="activeRow.accessReason" class="kv-item full">
            <span class="kv-label">访问权变动原因</span>
            <span>{{ activeRow.accessReason }}</span>
          </div>
          <div class="kv-item" v-if="activeRow.originalApprovalId">
            <span class="kv-label">初发审批编号</span
            ><span>#{{ activeRow.originalApprovalId }}</span>
          </div>
          <div
            class="kv-item"
            v-if="
              activeRow.deliveryApprovalId &&
              activeRow.deliveryApprovalId !== activeRow.originalApprovalId
            "
          >
            <span class="kv-label">补发审批编号</span
            ><span>#{{ activeRow.deliveryApprovalId }}</span>
          </div>
          <div class="kv-item" v-if="activeRow.receiptId">
            <span class="kv-label">签收回执编号</span><span>#{{ activeRow.receiptId }}</span>
          </div>
          <div class="kv-item full">
            <span class="kv-label">目标版本与文件校验</span>
            <div class="mono">
              {{ activeRow.target || '—' }}
              <template v-if="activeRow.translationNo"
                >（译本 T{{ activeRow.translationNo }}）</template
              >
              <div v-if="activeRow.fileName" class="muted">{{ activeRow.fileName }}</div>
              <div v-if="activeRow.sha256" class="muted hash-text">
                SHA-256: {{ activeRow.sha256 }}
              </div>
            </div>
          </div>
        </div>

        <div class="timeline-box">
          <h4>履约时间线</h4>
          <ul class="timeline-list mono">
            <li>
              <span>发放生效</span>
              <span>{{ formatDateTime(activeRow.deliveredAt, user?.timezone) }}</span>
            </li>
            <li v-if="activeRow.sentAt">
              <span>通知发送</span
              ><span>{{ formatDateTime(activeRow.sentAt, user?.timezone) }}</span>
            </li>
            <li v-if="activeRow.readAt">
              <span>通知已读</span
              ><span>{{ formatDateTime(activeRow.readAt, user?.timezone) }}</span>
            </li>
            <li>
              <span>签收截止</span>
              <span>{{ formatDateTime(activeRow.dueAt, user?.timezone) }}</span>
            </li>
            <li>
              <span>首次打开</span>
              <span>{{ formatDateTime(activeRow.openedAt, user?.timezone) }}</span>
            </li>
            <li>
              <span>主动签收</span>
              <span>{{ formatDateTime(activeRow.signedAt, user?.timezone) }}</span>
            </li>
            <li>
              <span>本地下载</span>
              <span>{{ formatDateTime(activeRow.downloadedAt, user?.timezone) }}</span>
            </li>
            <li v-if="activeRow.lastReminder">
              <span>最近催办</span>
              <span>{{ formatDateTime(activeRow.lastReminder, user?.timezone) }}</span>
            </li>
            <li v-if="activeRow.attempts !== undefined">
              <span>尝试次数 / 最近尝试</span>
              <span>
                {{ activeRow.attempts }} 次 ·
                {{ formatDateTime(activeRow.lastAttemptAt, user?.timezone) }}
              </span>
            </li>
          </ul>
        </div>
      </div>
    </SlideDrawer>
  </div>
</template>

<style scoped>
.reports-page {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.filter-panel {
  padding: 16px 18px;
}

.batch-search,
.time-inputs {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  font-size: 13px;
}
.batch-search {
  margin-bottom: 12px;
}
.batch-search .field-input {
  max-width: 360px;
}
.time-filter {
  margin-top: 12px;
  font-size: 13px;
}
.time-filter summary {
  cursor: pointer;
  color: var(--ink-secondary);
}
.time-inputs {
  margin-top: 8px;
}
.time-inputs label {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}
.time-inputs .field-input {
  width: auto;
  max-width: 100%;
}
.time-error {
  color: var(--tone-danger-fg);
}
.filter-field,
.field-select {
  min-width: 0;
  max-width: 100%;
}
.filter-row {
  display: grid;
  grid-template-columns: minmax(220px, 1.8fr) repeat(3, minmax(135px, 1fr)) auto auto;
  gap: 12px;
  align-items: end;
}

.filter-field {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.field-label {
  font-size: 12px;
  font-weight: 500;
  color: var(--ink-secondary);
}

.field-select {
  height: 36px;
  padding: 0 10px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--border-default);
  background: var(--bg-surface);
  color: var(--ink-primary);
  font-size: 13px;
}

.unit-switch {
  display: inline-flex;
  padding: 2px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--border-default);
  background: var(--bg-subtle);
  height: 36px;
}

.unit-btn {
  padding: 0 12px;
  border: none;
  border-radius: calc(var(--radius-sm) - 2px);
  background: transparent;
  color: var(--ink-secondary);
  font-size: 12.5px;
  font-weight: 500;
  white-space: nowrap;
}

.unit-btn.is-active {
  background: var(--bg-surface);
  color: var(--accent);
  font-weight: 600;
  box-shadow: var(--shadow-xs);
}

.filter-actions {
  display: flex;
  align-items: center;
  min-height: 36px;
}

.loading-box {
  padding: 36px;
  text-align: center;
  color: var(--ink-muted);
}

.meta-bar {
  padding: 16px 18px;
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 14px;
  flex-wrap: wrap;
}

.meta-title-line {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.code-chip {
  padding: 2px 8px;
  border-radius: var(--radius-xs);
  background: var(--bg-subtle);
  border: 1px solid var(--border-subtle);
  font-size: 12px;
  font-weight: 600;
  color: var(--ink-primary);
}

.meta-title {
  margin: 0;
  font-size: 16px;
  font-weight: 600;
  color: var(--ink-primary);
}

.meta-sub {
  margin: 6px 0 0;
  font-size: 13px;
  color: var(--ink-secondary);
}

.dot {
  margin: 0 6px;
  color: var(--ink-muted);
}

.meta-alerts {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}

.alert-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 5px 10px;
  border-radius: var(--radius-sm);
  font-size: 12.5px;
  font-weight: 500;
}

.alert-pill.warn {
  background: var(--tone-warning-bg);
  color: var(--tone-warning-fg);
}

.alert-pill.danger {
  background: var(--tone-danger-bg);
  color: var(--tone-danger-fg);
}

.rate-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 14px;
}

.rate-card {
  padding: 18px 20px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.rate-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.rate-title {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--ink-primary);
}

.rate-tag {
  font-size: 11.5px;
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--bg-subtle);
  color: var(--ink-secondary);
}

.rate-value {
  font-size: 32px;
  font-weight: 700;
  line-height: 1.1;
  color: var(--ink-primary);
}

.rate-value.tone-success {
  color: var(--tone-success-fg);
}

.rate-value.tone-info {
  color: var(--accent);
}

.rate-formula {
  font-size: 13px;
  color: var(--ink-secondary);
}

.rate-note {
  margin: 0;
  font-size: 12px;
  color: var(--ink-muted);
}

.dimension-grid {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.dim-card {
  padding: 16px 18px;
}

.dim-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 12px;
}

.dim-head h3 {
  margin: 0;
  font-size: 14px;
  font-weight: 600;
  color: var(--ink-primary);
}

.dim-metrics {
  display: grid;
  grid-template-columns: repeat(6, minmax(0, 1fr));
  gap: 10px;
}

.access-metrics {
  grid-template-columns: repeat(4, minmax(0, 1fr));
}

.table-card {
  overflow: hidden;
}

.table-toolbar {
  padding: 14px 18px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  border-bottom: 1px solid var(--border-subtle);
}

.toolbar-right {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  max-width: 100%;
}
.toolbar-left {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.count-pill {
  font-size: 12px;
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--bg-subtle);
  color: var(--ink-secondary);
}

.drill-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--accent-soft);
  border: 1px solid var(--accent-border);
  color: var(--accent);
  font-size: 12px;
  font-weight: 500;
}

.drill-clear {
  border: none;
  background: transparent;
  color: inherit;
  font-size: 14px;
  line-height: 1;
  padding: 0 2px;
}

.search-input {
  width: 280px;
  max-width: 100%;
  max-width: 100%;
  height: 34px;
  padding: 0 10px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--border-default);
  background: var(--bg-surface);
  color: var(--ink-primary);
  font-size: 13px;
}

.table-scroll {
  overflow-x: auto;
}

.data-table {
  width: 100%;
  border-collapse: collapse;
  min-width: 920px;
  font-size: 13px;
}

.data-table th {
  text-align: left;
  padding: 10px 14px;
  font-size: 12px;
  color: var(--ink-muted);
  background: var(--bg-subtle);
  border-bottom: 1px solid var(--border-subtle);
}

.data-table td {
  padding: 12px 14px;
  border-bottom: 1px solid var(--border-subtle);
  vertical-align: top;
}

.cell-primary {
  font-weight: 600;
  color: var(--ink-primary);
}

.cell-sub {
  font-size: 12px;
  margin-top: 2px;
}

.status-stack {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}

.muted {
  color: var(--ink-muted);
}

.drawer-detail {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.kv-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.kv-item {
  display: flex;
  flex-direction: column;
  gap: 4px;
  font-size: 13px;
}

.kv-item.full {
  grid-column: 1 / -1;
}

.kv-label {
  font-size: 12px;
  color: var(--ink-muted);
}

.hash-text {
  font-size: 11.5px;
  word-break: break-all;
}

.timeline-box {
  padding: 14px 16px;
  border-radius: var(--radius-md);
  background: var(--bg-subtle);
  border: 1px solid var(--border-subtle);
}

.timeline-box h4 {
  margin: 0 0 10px;
  font-size: 13px;
  color: var(--ink-primary);
}

.timeline-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
  font-size: 12.5px;
}

.timeline-list li {
  display: flex;
  justify-content: space-between;
  gap: 12px;
  color: var(--ink-secondary);
}

@media (max-width: 1200px) {
  .filter-row {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .dim-metrics {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}

@media (max-width: 768px) {
  .rate-grid,
  .filter-row,
  .dim-metrics,
  .access-metrics {
    grid-template-columns: 1fr;
  }
}
</style>
