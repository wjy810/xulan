<script setup lang="ts">
import { onMounted, ref } from 'vue';
import { ArrowUpRight, Clock, Copy, Eye, FolderOpen, RefreshCw } from 'lucide-vue-next';
import { fetchExpiring, type ExpiringItem, type ExpiringStatus } from '@/api/lifecycle';
import EmptyState from '@/components/common/EmptyState.vue';
import ErrorBanner from '@/components/common/ErrorBanner.vue';
import PaginationBar from '@/components/common/PaginationBar.vue';
import StatusBadge from '@/components/common/StatusBadge.vue';
import { useAsyncState } from '@/composables/useAsyncState';
import { useAuth } from '@/stores/auth';
import type { PageResponse } from '@/types/api';
import { formatDateTime, formatLanguageLabel } from '@/utils/format';

const { user } = useAuth();

const status = ref<ExpiringStatus>('UPCOMING');
const days = ref<7 | 30 | 90>(30);
const searchQuery = ref('');
const page = ref(1);
const size = ref(20);

const listState = useAsyncState<PageResponse<ExpiringItem>>((r) => r.items.length === 0);

async function loadExpiring(): Promise<void> {
  await listState.execute((signal) =>
    fetchExpiring(
      {
        q: searchQuery.value.trim() || undefined,
        status: status.value,
        days: status.value === 'UPCOMING' ? days.value : undefined,
        page: page.value,
        size: size.value,
      },
      signal,
    ),
  );
}

function selectWindow(nextStatus: ExpiringStatus, nextDays?: 7 | 30 | 90): void {
  status.value = nextStatus;
  if (nextDays) days.value = nextDays;
  page.value = 1;
  void loadExpiring();
}

onMounted(() => {
  void loadExpiring();
});
</script>

<template>
  <div class="expiring-page">
    <header class="compact-header">
      <div class="header-main">
        <h1 class="page-title">到期与换版提醒</h1>
        <p class="header-sub">
          查看即将到期及已过期的正式授权与修订范围，按权限安排换版、归档或新建关联批次
        </p>
      </div>
      <div class="header-actions">
        <button type="button" class="btn btn-secondary btn-sm" @click="loadExpiring">
          <RefreshCw :size="14" />
          <span>刷新</span>
        </button>
      </div>
    </header>

    <div class="rule-banner" role="note">
      <Clock :size="15" class="banner-icon" />
      <span>
        授权到期后访问入口自动关闭，未签记录保留到期未签事实；不能无审批直接延长原授权，如需继续使用请进入资产安排换版或新建关联批次重新审批。
      </span>
    </div>

    <section class="surface-card table-card">
      <div class="toolbar">
        <div class="window-pills" role="tablist" aria-label="到期时间窗口筛选">
          <button
            type="button"
            role="tab"
            :aria-selected="status === 'UPCOMING' && days === 7"
            class="pill-btn"
            :class="{ 'is-active': status === 'UPCOMING' && days === 7 }"
            @click="selectWindow('UPCOMING', 7)"
          >
            7 天内到期
          </button>
          <button
            type="button"
            role="tab"
            :aria-selected="status === 'UPCOMING' && days === 30"
            class="pill-btn"
            :class="{ 'is-active': status === 'UPCOMING' && days === 30 }"
            @click="selectWindow('UPCOMING', 30)"
          >
            30 天内到期
          </button>
          <button
            type="button"
            role="tab"
            :aria-selected="status === 'UPCOMING' && days === 90"
            class="pill-btn"
            :class="{ 'is-active': status === 'UPCOMING' && days === 90 }"
            @click="selectWindow('UPCOMING', 90)"
          >
            90 天内到期
          </button>
          <button
            type="button"
            role="tab"
            :aria-selected="status === 'EXPIRED'"
            class="pill-btn"
            :class="{ 'is-active': status === 'EXPIRED' }"
            @click="selectWindow('EXPIRED')"
          >
            已过期
          </button>
        </div>

        <form
          class="search-bar"
          @submit.prevent="
            page = 1;
            loadExpiring();
          "
        >
          <input
            v-model="searchQuery"
            type="search"
            class="field-input search-input"
            placeholder="搜索资产、批次或设备…"
            aria-label="搜索到期记录"
          />
          <button type="submit" class="btn btn-secondary btn-sm">查询</button>
        </form>
      </div>

      <ErrorBanner
        v-if="listState.phase.value === 'error' && listState.error.value"
        :title="listState.error.value.title"
        :code="listState.error.value.code"
        :message="listState.error.value.message"
        :trace-id="listState.error.value.traceId"
        @retry="loadExpiring"
      />

      <EmptyState
        v-else-if="listState.phase.value === 'empty'"
        :title="status === 'EXPIRED' ? '当前无已过期记录' : `未来 ${days} 天内无即将到期项`"
        description="授权或修订版临近有效期时，将自动汇总至此以便提前换版或归档。"
      />

      <div
        v-else-if="listState.phase.value === 'loading' && !listState.data.value"
        class="pad-20 muted"
      >
        正在加载到期清单…
      </div>

      <template v-else-if="listState.data.value">
        <div class="table-scroll">
          <table class="data-table">
            <thead>
              <tr>
                <th>资产、修订与适用范围</th>
                <th>替代版本</th>
                <th>关联批次</th>
                <th>到期时间</th>
                <th>使用人数 / 未签</th>
                <th>后续处置</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="item in listState.data.value.items" :key="item.id">
                <td>
                  <div class="cell-primary">
                    <strong>{{ item.assetTitle }}</strong>
                    <span class="mono muted">V{{ item.revisionNo }}</span>
                  </div>
                  <div class="cell-sub">
                    {{ item.device }} · {{ formatLanguageLabel(item.language) }}
                  </div>
                </td>
                <td>
                  <StatusBadge
                    v-if="item.successorNo !== null"
                    :label="`已有替代版 V${item.successorNo}`"
                    tone="success"
                    :show-icon="false"
                  />
                  <StatusBadge v-else label="尚无替代版本" tone="warning" :show-icon="false" />
                </td>
                <td class="mono">
                  <RouterLink
                    v-if="item.canViewBatch"
                    :to="`/distribution/batches/${item.batchId}`"
                    class="link-strong"
                  >
                    {{ item.batchCode }}
                  </RouterLink>
                  <span v-else>{{ item.batchCode }}</span>
                </td>
                <td class="mono">
                  <div :class="{ 'danger-txt': status === 'EXPIRED' }">
                    {{ formatDateTime(item.endsAt, user?.timezone) }}
                  </div>
                  <div v-if="item.revisionEndsAt" class="cell-sub">
                    修订止 {{ formatDateTime(item.revisionEndsAt, user?.timezone) }}
                  </div>
                </td>
                <td class="tabular-nums">
                  <span>{{ item.people }} 人</span>
                  <span v-if="item.unsigned > 0" class="warn-txt">
                    · 未签 {{ item.unsigned }}
                  </span>
                </td>
                <td class="ops">
                  <RouterLink
                    v-if="item.canViewBatch"
                    :to="`/distribution/batches/${item.batchId}`"
                    class="btn btn-secondary btn-sm"
                  >
                    <Eye :size="13" />
                    <span>查看影响</span>
                  </RouterLink>
                  <RouterLink
                    v-if="item.canViewAsset"
                    :to="`/assets/${item.assetId}`"
                    class="btn btn-secondary btn-sm"
                  >
                    <FolderOpen :size="13" />
                    <span>换版 / 归档</span>
                  </RouterLink>
                  <RouterLink
                    v-if="item.canManage"
                    :to="`/distribution/batches/new?copyFrom=${item.batchId}`"
                    class="btn btn-primary btn-sm"
                  >
                    <Copy :size="13" />
                    <span>新建关联批次</span>
                    <ArrowUpRight :size="12" />
                  </RouterLink>
                  <span
                    v-if="!item.canViewBatch && !item.canViewAsset && !item.canManage"
                    class="muted"
                  >
                    仅查看
                  </span>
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
            page = $event;
            loadExpiring();
          "
          @update:size="
            size = $event;
            page = 1;
            loadExpiring();
          "
        />
      </template>
    </section>
  </div>
</template>

<style scoped>
.expiring-page {
  display: flex;
  flex-direction: column;
  gap: 12px;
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
}

.rule-banner {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 10px 14px;
  border-radius: var(--radius-md);
  background: var(--accent-softer);
  border: 1px solid var(--accent-border);
  color: var(--ink-secondary);
  font-size: 12.5px;
  line-height: 1.5;
}

.banner-icon {
  flex-shrink: 0;
  margin-top: 2px;
  color: var(--accent);
}

.table-card {
  overflow: hidden;
}

.toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
  padding: 12px 16px;
  border-bottom: 1px solid var(--border-subtle);
}

.window-pills {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
}

.pill-btn {
  padding: 5px 12px;
  border-radius: var(--radius-pill);
  border: 1px solid var(--border-subtle);
  background: var(--bg-surface);
  color: var(--ink-secondary);
  font-size: 12.5px;
}

.pill-btn.is-active {
  background: var(--accent-soft);
  border-color: var(--accent-border);
  color: var(--accent);
  font-weight: 600;
}

.search-bar {
  display: flex;
  gap: 8px;
  align-items: center;
}

.search-input {
  width: 220px;
  max-width: 100%;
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
  align-items: baseline;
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

.danger-txt {
  color: var(--tone-danger-fg);
  font-weight: 600;
}

.warn-txt {
  color: var(--tone-warning-fg);
  font-weight: 500;
}

.ops {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
}

.pad-20 {
  padding: 20px;
}

.muted {
  color: var(--ink-muted);
  font-size: 12.5px;
}
</style>
