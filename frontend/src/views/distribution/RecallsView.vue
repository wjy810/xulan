<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import {
  AlertTriangle,
  ArrowLeft,
  CheckCircle2,
  Eye,
  RefreshCw,
  RotateCcw,
  X,
} from 'lucide-vue-next';
import { resolveIssue } from '@/api/distribution';
import {
  fetchRecallDetail,
  fetchRecalls,
  retryRecallLineNotice,
  type RecallDetail,
  type RecallLine,
  type RecallLineIssue,
  type RecallSummary,
  type RecallType,
} from '@/api/lifecycle';
import EmptyState from '@/components/common/EmptyState.vue';
import ErrorBanner from '@/components/common/ErrorBanner.vue';
import PaginationBar from '@/components/common/PaginationBar.vue';
import StatusBadge from '@/components/common/StatusBadge.vue';
import { useAsyncState } from '@/composables/useAsyncState';
import { requestConfirm } from '@/composables/useConfirm';
import { pushToast } from '@/composables/useToast';
import { useAuth } from '@/stores/auth';
import type { PageResponse } from '@/types/api';
import type { BadgeTone } from '@/types/domain';
import { formatErrorMessage } from '@/utils/errors';
import { formatDateTime, formatLanguageLabel, formatStatusBadge } from '@/utils/format';

const route = useRoute();
const router = useRouter();
const { user } = useAuth();

const recallId = computed<number | null>(() => {
  const raw = route.params.id;
  if (!raw) return null;
  const n = Number(raw);
  return Number.isFinite(n) && n > 0 ? n : null;
});

const batchIdFilter = computed<string>(() => {
  const raw = route.query.batchId;
  return typeof raw === 'string' && raw.trim() ? raw.trim() : '';
});

// 列表态
const searchQuery = ref('');
const listPage = ref(1);
const listSize = ref(20);
const listState = useAsyncState<PageResponse<RecallSummary>>((r) => r.items.length === 0);

// 详情态
const linePage = ref(1);
const lineSize = ref(20);
const detailState = useAsyncState<RecallDetail>();
const retryingDeliveryId = ref<number | null>(null);
const resolvingIssueId = ref<number | null>(null);

function formatRecallType(type: RecallType): { label: string; tone: BadgeTone } {
  if (type === 'BAD_FILE') return { label: '错误文件停用', tone: 'danger' };
  if (type === 'RETIRE') return { label: '版本退役', tone: 'info' };
  return { label: '误发撤回', tone: 'warning' };
}

function formatDisposalStatus(item: RecallSummary): { label: string; tone: BadgeTone } {
  if (item.openIssues === 0 && item.noticeFailed === 0) {
    return { label: '已闭环', tone: 'success' };
  }
  return { label: '待处置', tone: 'warning' };
}

function formatIssueLabel(type: string): string {
  const map: Record<string, string> = {
    LOCAL_COPY: '本地副本核查',
    DOWNLOADED_COPY: '已下载副本处置',
    COPY_DISPOSAL: '本地副本处置',
    NOTICE_FAILED: '通知失败跟进',
    RECALL: '撤回处置',
    DEVICE: '设备不符',
    LANGUAGE: '语种不符',
    ERROR: '内容错误',
  };
  return map[type] ?? type;
}

function isLineClosed(line: RecallLine): boolean {
  const hasOpenIssue = line.issues.some((i) => i.status === 'OPEN' || i.status === 'PROCESSING');
  return !hasOpenIssue && line.notice !== 'FAILED';
}

async function loadList(): Promise<void> {
  await listState.execute((signal) =>
    fetchRecalls(
      {
        q: searchQuery.value.trim() || undefined,
        batchId: batchIdFilter.value || undefined,
        page: listPage.value,
        size: listSize.value,
      },
      signal,
    ),
  );
}

async function loadDetail(): Promise<void> {
  if (!recallId.value) return;
  await detailState.execute((signal) =>
    fetchRecallDetail(recallId.value!, { page: linePage.value, size: lineSize.value }, signal),
  );
}

function openDetail(id: number): void {
  const query = batchIdFilter.value ? { batchId: batchIdFilter.value } : undefined;
  void router.push({ path: `/distribution/recalls/${id}`, query });
}

function backToList(): void {
  const query = batchIdFilter.value ? { batchId: batchIdFilter.value } : undefined;
  void router.push({ path: '/distribution/recalls', query });
}

function clearBatchFilter(): void {
  const rest = { ...route.query };
  delete rest.batchId;
  listPage.value = 1;
  void router.replace({ path: route.path, query: rest });
}

async function handleRetryNotice(line: RecallLine): Promise<void> {
  if (!recallId.value || !line.canRetry || retryingDeliveryId.value !== null) return;
  const c = await requestConfirm({
    title: `重试撤回通知：${line.name}`,
    description: '仅重发停用或撤回通知，不会恢复该员工的失效访问权或历史入口。',
    scopeSummary: `${line.batchCode} · ${line.device} · V${line.revisionNo} (${formatLanguageLabel(line.language)})`,
    confirmText: '确认重试通知',
  });
  if (!c.confirmed) return;

  retryingDeliveryId.value = line.id;
  try {
    await retryRecallLineNotice(recallId.value, line.id);
    pushToast({ tone: 'success', title: '通知重试已提交' });
    await loadDetail();
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({
      tone: 'danger',
      title: '通知重试失败',
      description: f.message,
      traceId: f.traceId,
    });
  } finally {
    retryingDeliveryId.value = null;
  }
}

async function handleResolveIssue(line: RecallLine, issue: RecallLineIssue): Promise<void> {
  if (!issue.canResolve || resolvingIssueId.value !== null) return;
  const c = await requestConfirm({
    title: `记录处置结果：${line.name}`,
    description: '请说明本地副本核查、停用确认或无法收回原因；关闭处置工单不会恢复历史访问权。',
    scopeSummary: `${formatIssueLabel(issue.type)} · ${line.fileName || `V${line.revisionNo}`}`,
    requireReason: true,
    reasonLabel: '处置情况与说明',
    confirmText: '确认已处置',
  });
  if (!c.confirmed) return;

  resolvingIssueId.value = issue.id;
  try {
    await resolveIssue(issue.id, issue.version, c.reason);
    pushToast({ tone: 'success', title: '处置记录已更新' });
    await loadDetail();
  } catch (err) {
    const f = formatErrorMessage(err);
    if (['STALE_SNAPSHOT', 'ACCESS_DENIED', 'NOT_FOUND'].includes(f.code)) await loadDetail();
    pushToast({
      tone: 'danger',
      title: '更新处置结果失败',
      description: f.message,
      traceId: f.traceId,
    });
  } finally {
    resolvingIssueId.value = null;
  }
}

watch(
  () => [recallId.value, batchIdFilter.value],
  () => {
    if (recallId.value) {
      linePage.value = 1;
      void loadDetail();
    } else {
      listPage.value = 1;
      void loadList();
    }
  },
);

onMounted(() => {
  if (recallId.value) {
    void loadDetail();
  } else {
    void loadList();
  }
});
</script>

<template>
  <div class="recalls-page">
    <!-- ==================== 详情视图 ==================== -->
    <template v-if="recallId !== null">
      <div class="back-row">
        <button type="button" class="btn btn-ghost btn-sm" @click="backToList">
          <ArrowLeft :size="15" />
          <span>返回撤回与处置记录</span>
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

      <div
        v-else-if="detailState.phase.value === 'loading' && !detailState.data.value"
        class="surface-card pad-20 muted"
      >
        正在加载处置明细…
      </div>

      <template v-else-if="detailState.data.value">
        <header class="compact-header">
          <div class="header-main">
            <div class="title-line">
              <h1 class="page-title">{{ detailState.data.value.assetTitle }}</h1>
              <StatusBadge
                :label="formatRecallType(detailState.data.value.type).label"
                :tone="formatRecallType(detailState.data.value.type).tone"
              />
              <StatusBadge
                :label="formatDisposalStatus(detailState.data.value).label"
                :tone="formatDisposalStatus(detailState.data.value).tone"
              />
              <StatusBadge
                v-if="detailState.data.value.scoped"
                label="按辖区范围"
                tone="info"
                :show-icon="false"
              />
            </div>
            <p class="header-sub">
              执行人 {{ detailState.data.value.actor }} ·
              {{ formatDateTime(detailState.data.value.executedAt, user?.timezone) }} · 原因：{{
                detailState.data.value.reason
              }}
            </p>
          </div>
          <div class="header-actions">
            <button type="button" class="btn btn-secondary btn-sm" @click="loadDetail">
              <RefreshCw :size="14" />
              <span>刷新</span>
            </button>
          </div>
        </header>

        <section class="summary-grid" aria-label="处置汇总指标">
          <div class="metric-tile">
            <span class="tile-label">受影响明细</span>
            <strong class="tile-val tabular-nums">{{ detailState.data.value.count }}</strong>
          </div>
          <div
            class="metric-tile"
            :class="{ 'tone-warning': detailState.data.value.downloaded > 0 }"
          >
            <span class="tile-label">曾下载本地副本</span>
            <strong class="tile-val tabular-nums">{{ detailState.data.value.downloaded }}</strong>
          </div>
          <div
            class="metric-tile"
            :class="{ 'tone-danger': detailState.data.value.noticeFailed > 0 }"
          >
            <span class="tile-label">通知失败</span>
            <strong class="tile-val tabular-nums">{{ detailState.data.value.noticeFailed }}</strong>
          </div>
          <div
            class="metric-tile"
            :class="{ 'tone-warning': detailState.data.value.openIssues > 0 }"
          >
            <span class="tile-label">未结处置工单</span>
            <strong class="tile-val tabular-nums">{{ detailState.data.value.openIssues }}</strong>
          </div>
        </section>

        <div class="boundary-banner" role="note">
          <AlertTriangle :size="15" class="banner-icon" />
          <span>
            在线入口已失效且不自动恢复旧版，历史签收回执保持可查；已下载的本地副本需线下核查停用，系统无法远程删除个人设备上的文件。通知失败可单独重试，不会重新开权。
          </span>
        </div>

        <section class="surface-card table-card">
          <EmptyState
            v-if="detailState.data.value.lines.items.length === 0"
            title="当前范围下暂无处置明细"
            description="若按辖区过滤后无对应人员，此处为空。"
          />
          <template v-else>
            <div class="table-scroll">
              <table class="data-table">
                <thead>
                  <tr>
                    <th>人员</th>
                    <th>来源批次与文件</th>
                    <th>访问与通知</th>
                    <th>下载副本与处置工单</th>
                    <th>责任人</th>
                    <th>操作</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="line in detailState.data.value.lines.items" :key="line.id">
                    <td>
                      <div class="cell-primary">
                        <strong>{{ line.name }}</strong>
                        <span class="mono muted">{{ line.employeeNo }}</span>
                      </div>
                      <div v-if="line.signedAt" class="cell-sub mono">
                        曾签收 {{ formatDateTime(line.signedAt, user?.timezone) }}
                      </div>
                    </td>
                    <td>
                      <div class="cell-primary">
                        <RouterLink
                          v-if="line.canViewBatch"
                          :to="`/distribution/batches/${line.batchId}`"
                          class="link-strong mono"
                        >
                          {{ line.batchCode }}
                        </RouterLink>
                        <span v-else class="mono">{{ line.batchCode }}</span>
                        <span>{{ line.device }}</span>
                        <span class="mono muted">V{{ line.revisionNo }}</span>
                        <span class="muted">{{ formatLanguageLabel(line.language) }}</span>
                      </div>
                      <div v-if="line.fileName" class="cell-sub mono">{{ line.fileName }}</div>
                    </td>
                    <td>
                      <div class="badge-row">
                        <StatusBadge
                          :label="`权:${formatStatusBadge(line.access).label}`"
                          :tone="formatStatusBadge(line.access).tone"
                          :show-icon="false"
                        />
                        <StatusBadge
                          :label="`通:${formatStatusBadge(line.notice).label}`"
                          :tone="formatStatusBadge(line.notice).tone"
                          :show-icon="false"
                        />
                      </div>
                    </td>
                    <td class="issues-col">
                      <div v-if="line.downloaded" class="copy-flag">曾下载本地副本</div>
                      <div v-if="line.issues.length === 0" class="muted">
                        {{ isLineClosed(line) ? '无需额外处置' : '等待通知送达' }}
                      </div>
                      <ul v-else class="issue-list">
                        <li v-for="iss in line.issues" :key="iss.id" class="issue-item">
                          <div class="issue-top">
                            <span>{{ formatIssueLabel(iss.type) }}</span>
                            <StatusBadge
                              :label="
                                iss.status === 'CLOSED'
                                  ? '已关闭'
                                  : formatStatusBadge(iss.status).label
                              "
                              :tone="formatStatusBadge(iss.status).tone"
                              :show-icon="false"
                            />
                            <button
                              v-if="iss.canResolve"
                              type="button"
                              class="btn btn-secondary btn-xs"
                              :disabled="resolvingIssueId === iss.id"
                              @click="handleResolveIssue(line, iss)"
                            >
                              <CheckCircle2 :size="12" />
                              <span>填写处置</span>
                            </button>
                          </div>
                          <div v-if="iss.resolution" class="issue-res">
                            处置说明：{{ iss.resolution }}
                          </div>
                        </li>
                      </ul>
                    </td>
                    <td>{{ line.responsible || '—' }}</td>
                    <td class="ops">
                      <button
                        v-if="line.canRetry"
                        type="button"
                        class="btn btn-secondary btn-sm"
                        :disabled="retryingDeliveryId === line.id"
                        @click="handleRetryNotice(line)"
                      >
                        <RotateCcw :size="13" />
                        <span>重试通知</span>
                      </button>
                      <span v-else-if="isLineClosed(line)" class="done-tag">已完成</span>
                      <span v-else class="muted">—</span>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
            <PaginationBar
              :page="detailState.data.value.lines.page"
              :size="detailState.data.value.lines.size"
              :total="detailState.data.value.lines.total"
              @update:page="
                linePage = $event;
                loadDetail();
              "
              @update:size="
                lineSize = $event;
                linePage = 1;
                loadDetail();
              "
            />
          </template>
        </section>
      </template>
    </template>

    <!-- ==================== 列表视图 ==================== -->
    <template v-else>
      <header class="compact-header">
        <div class="header-main">
          <h1 class="page-title">撤回与处置记录</h1>
          <p class="header-sub">
            按事件追踪误发撤回、错误文件停用与版本退役的受影响范围、通知送达与本地副本处置闭环
          </p>
        </div>
        <div class="header-actions">
          <button type="button" class="btn btn-secondary btn-sm" @click="loadList">
            <RefreshCw :size="14" />
            <span>刷新</span>
          </button>
        </div>
      </header>

      <section class="surface-card table-card">
        <form
          class="filter-toolbar"
          @submit.prevent="
            listPage = 1;
            loadList();
          "
        >
          <input
            v-model="searchQuery"
            type="search"
            class="field-input search-input"
            placeholder="搜索资产名称、执行人或原因…"
            aria-label="搜索撤回记录"
          />
          <button type="submit" class="btn btn-secondary btn-sm">查询</button>
          <span v-if="batchIdFilter" class="batch-chip">
            <span>已按批次 #{{ batchIdFilter }} 筛选</span>
            <button
              type="button"
              class="chip-close"
              aria-label="清除批次筛选"
              @click="clearBatchFilter"
            >
              <X :size="12" />
            </button>
          </span>
        </form>

        <ErrorBanner
          v-if="listState.phase.value === 'error' && listState.error.value"
          :title="listState.error.value.title"
          :code="listState.error.value.code"
          :message="listState.error.value.message"
          :trace-id="listState.error.value.traceId"
          @retry="loadList"
        />

        <EmptyState
          v-else-if="listState.phase.value === 'empty'"
          :title="batchIdFilter || searchQuery ? '当前条件下无撤回处置记录' : '暂无撤回与停用记录'"
          description="当发生误发撤回、错误文件停用或修订退役时，处置清单将自动汇总在此。"
        />

        <div
          v-else-if="listState.phase.value === 'loading' && !listState.data.value"
          class="pad-20 muted"
        >
          正在加载撤回记录…
        </div>

        <template v-else-if="listState.data.value">
          <div class="table-scroll">
            <table class="data-table">
              <thead>
                <tr>
                  <th>处置类型与资产</th>
                  <th>闭环状态</th>
                  <th>受影响 / 已下载</th>
                  <th>通知失败 / 未结工单</th>
                  <th>原因说明</th>
                  <th>执行人与时间</th>
                  <th>操作</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="item in listState.data.value.items" :key="item.id">
                  <td>
                    <div class="cell-primary">
                      <StatusBadge
                        :label="formatRecallType(item.type).label"
                        :tone="formatRecallType(item.type).tone"
                        :show-icon="false"
                      />
                      <strong>{{ item.assetTitle }}</strong>
                      <StatusBadge v-if="item.scoped" label="辖区" tone="info" :show-icon="false" />
                    </div>
                  </td>
                  <td>
                    <StatusBadge
                      :label="formatDisposalStatus(item).label"
                      :tone="formatDisposalStatus(item).tone"
                    />
                  </td>
                  <td class="tabular-nums">
                    <span>影响 {{ item.count }}</span>
                    <span class="muted"> · 下载 {{ item.downloaded }}</span>
                  </td>
                  <td class="tabular-nums">
                    <span :class="{ 'danger-txt': item.noticeFailed > 0 }">
                      通知失 {{ item.noticeFailed }}
                    </span>
                    <span class="muted"> · </span>
                    <span :class="{ 'warn-txt': item.openIssues > 0 }">
                      未结 {{ item.openIssues }}
                    </span>
                  </td>
                  <td class="reason-col">{{ item.reason }}</td>
                  <td>
                    <div>{{ item.actor }}</div>
                    <div class="cell-sub mono">
                      {{ formatDateTime(item.executedAt, user?.timezone) }}
                    </div>
                  </td>
                  <td>
                    <button
                      type="button"
                      class="btn btn-secondary btn-sm"
                      @click="openDetail(item.id)"
                    >
                      <Eye :size="13" />
                      <span>查看处置</span>
                    </button>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
          <PaginationBar
            :page="listState.data.value.page"
            :size="listState.data.value.size"
            :total="listState.data.value.total"
            @update:page="
              listPage = $event;
              loadList();
            "
            @update:size="
              listSize = $event;
              listPage = 1;
              loadList();
            "
          />
        </template>
      </section>
    </template>
  </div>
</template>

<style scoped>
.recalls-page {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.back-row {
  margin-bottom: -4px;
}

.compact-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.header-main {
  min-width: 0;
  flex: 1 1 360px;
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
  color: var(--ink-primary);
}

.header-sub {
  margin: 4px 0 0;
  font-size: 13px;
  color: var(--ink-secondary);
}

.header-actions {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}

.summary-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px;
}

.metric-tile {
  padding: 12px 14px;
  border-radius: var(--radius-md);
  background: var(--bg-surface);
  border: 1px solid var(--border-subtle);
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.tile-label {
  font-size: 12px;
  color: var(--ink-secondary);
}

.tile-val {
  font-size: 22px;
  font-weight: 700;
  color: var(--ink-primary);
}

.metric-tile.tone-warning {
  background: var(--tone-warning-bg);
  border-color: var(--tone-warning-border);
}

.metric-tile.tone-warning .tile-val {
  color: var(--tone-warning-fg);
}

.metric-tile.tone-danger {
  background: var(--tone-danger-bg);
  border-color: var(--tone-danger-border);
}

.metric-tile.tone-danger .tile-val {
  color: var(--tone-danger-fg);
}

.boundary-banner {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 10px 14px;
  border-radius: var(--radius-md);
  background: var(--tone-warning-bg);
  border: 1px solid var(--tone-warning-border);
  color: var(--tone-warning-fg);
  font-size: 12.5px;
  line-height: 1.5;
}

.banner-icon {
  flex-shrink: 0;
  margin-top: 2px;
}

.table-card {
  overflow: hidden;
}

.filter-toolbar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  padding: 12px 16px;
  border-bottom: 1px solid var(--border-subtle);
}

.search-input {
  width: 260px;
  max-width: 100%;
}

.batch-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 10px;
  border-radius: var(--radius-pill);
  background: var(--accent-soft);
  border: 1px solid var(--accent-border);
  color: var(--accent);
  font-size: 12px;
  font-weight: 500;
}

.chip-close {
  border: none;
  background: transparent;
  color: inherit;
  display: inline-flex;
  padding: 0;
}

.table-scroll {
  overflow-x: auto;
}

.data-table {
  width: 100%;
  border-collapse: collapse;
  min-width: 860px;
  font-size: 13px;
}

.data-table th {
  text-align: left;
  padding: 10px 12px;
  font-size: 12px;
  font-weight: 600;
  color: var(--ink-muted);
  background: var(--bg-subtle);
  border-bottom: 1px solid var(--border-subtle);
  white-space: nowrap;
}

.data-table td {
  padding: 11px 12px;
  border-bottom: 1px solid var(--border-subtle);
  vertical-align: top;
}

.cell-primary {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.cell-sub {
  margin-top: 3px;
  font-size: 12px;
  color: var(--ink-muted);
}

.link-strong {
  color: var(--accent);
  font-weight: 600;
}

.badge-row {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}

.issues-col {
  min-width: 230px;
}

.copy-flag {
  display: inline-block;
  margin-bottom: 5px;
  padding: 2px 7px;
  border-radius: var(--radius-xs);
  background: var(--tone-warning-bg);
  color: var(--tone-warning-fg);
  font-size: 11.5px;
  font-weight: 600;
}

.issue-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.issue-item {
  padding: 6px 8px;
  border-radius: var(--radius-xs);
  background: var(--bg-subtle);
  font-size: 12px;
}

.issue-top {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.issue-res {
  margin-top: 4px;
  color: var(--ink-secondary);
}

.btn-xs {
  padding: 2px 7px;
  font-size: 11.5px;
  height: auto;
}

.reason-col {
  max-width: 240px;
  color: var(--ink-secondary);
}

.done-tag {
  font-size: 12px;
  color: var(--tone-success-fg);
  font-weight: 500;
}

.danger-txt {
  color: var(--tone-danger-fg);
  font-weight: 600;
}

.warn-txt {
  color: var(--tone-warning-fg);
  font-weight: 600;
}

.pad-20 {
  padding: 20px;
}

.muted {
  color: var(--ink-muted);
  font-size: 12.5px;
}

.ops {
  white-space: nowrap;
}

@media (max-width: 900px) {
  .summary-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
