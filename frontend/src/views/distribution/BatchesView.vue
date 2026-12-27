<script setup lang="ts">
import { computed, onMounted, reactive } from 'vue';
import { Copy, Edit3, Eye, Plus, RefreshCw } from 'lucide-vue-next';
import { fetchBatches } from '@/api/distribution';
import EmptyState from '@/components/common/EmptyState.vue';
import ErrorBanner from '@/components/common/ErrorBanner.vue';
import PageHeader from '@/components/common/PageHeader.vue';
import PaginationBar from '@/components/common/PaginationBar.vue';
import StatusBadge from '@/components/common/StatusBadge.vue';
import { useAsyncState } from '@/composables/useAsyncState';
import { hasAnyPermission, useAuth } from '@/stores/auth';
import type { PageResponse } from '@/types/api';
import type { BatchItem } from '@/types/domain';
import { formatDateTime, formatServerPercent, formatStatusBadge } from '@/utils/format';

const { user } = useAuth();
const canCreate = computed(() => hasAnyPermission(['distribute']));
const query = reactive({ q: '', status: '', page: 1, size: 20 });
const listState = useAsyncState<PageResponse<BatchItem>>((r) => r.items.length === 0);

async function loadBatches(): Promise<void> {
  await listState.execute((signal) =>
    fetchBatches(
      {
        q: query.q || undefined,
        status: query.status || undefined,
        page: query.page,
        size: query.size,
      },
      signal,
    ),
  );
}

onMounted(() => {
  void loadBatches();
});
</script>

<template>
  <div>
    <PageHeader
      title="分发批次与影响预览"
      subtitle="按策略模板、已审源修订与候选范围生成逐人影响预览，确认无阻塞后提交审批执行"
      code="B04 / B05"
    >
      <template #actions>
        <button type="button" class="btn btn-secondary" @click="loadBatches">
          <RefreshCw :size="15" />
          <span>刷新</span>
        </button>
        <RouterLink v-if="canCreate" to="/distribution/batches/new" class="btn btn-primary">
          <Plus :size="15" />
          <span>新建分发批次</span>
        </RouterLink>
      </template>
    </PageHeader>

    <div class="surface-card toolbar">
      <input
        v-model="query.q"
        type="search"
        class="field-input search-w"
        placeholder="搜索批次编号、标题或资产…"
        @keyup.enter="
          query.page = 1;
          loadBatches();
        "
      />
      <select
        v-model="query.status"
        class="field-select select-w"
        @change="
          query.page = 1;
          loadBatches();
        "
      >
        <option value="">全部状态</option>
        <option value="DRAFT">草稿</option>
        <option value="REVIEW">待审批</option>
        <option value="SCHEDULED">待生效</option>
        <option value="RUNNING">执行中</option>
        <option value="PARTIAL">部分完成</option>
        <option value="DELIVERED">发放完成</option>
        <option value="RESCHEDULE">待重新排期</option>
        <option value="STOPPED">已终止</option>
        <option value="DISCARDED">已作废</option>
      </select>
      <button
        type="button"
        class="btn btn-secondary btn-sm"
        @click="
          query.page = 1;
          loadBatches();
        "
      >
        查询
      </button>
    </div>

    <section class="surface-card table-card">
      <ErrorBanner
        v-if="listState.phase.value === 'error' && listState.error.value"
        :title="listState.error.value.title"
        :code="listState.error.value.code"
        :message="listState.error.value.message"
        :trace-id="listState.error.value.traceId"
        @retry="loadBatches"
      />
      <div v-else-if="listState.phase.value === 'loading'" class="pad-18">
        <div
          v-for="i in 5"
          :key="i"
          class="skeleton-bar"
          style="height: 44px; margin-bottom: 10px"
        />
      </div>
      <EmptyState
        v-else-if="!listState.data.value || listState.data.value.items.length === 0"
        title="暂无分发批次"
        description="点击“新建分发批次”，从已审核通过的源修订版开始逐人预览与受控发放。"
      >
        <template v-if="canCreate" #action>
          <RouterLink to="/distribution/batches/new" class="btn btn-primary btn-sm">
            新建分发批次
          </RouterLink>
        </template>
      </EmptyState>
      <template v-else>
        <div class="table-scroll">
          <table class="data-table">
            <thead>
              <tr>
                <th>批次编号与标题</th>
                <th>分发资产与版本</th>
                <th>批次状态</th>
                <th>应发（原/现）</th>
                <th>覆盖率</th>
                <th>已发签收率</th>
                <th>全体完成率</th>
                <th>发起人与更新</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="b in listState.data.value.items" :key="b.id">
                <td>
                  <RouterLink :to="`/distribution/batches/${b.id}`" class="title-link">
                    <span class="mono muted">{{ b.code }}</span>
                    <strong>{{ b.title }}</strong>
                  </RouterLink>
                </td>
                <td>
                  {{ b.assetTitle }}
                  <span v-if="b.revisionNo" class="mono muted"> V{{ b.revisionNo }}</span>
                </td>
                <td>
                  <StatusBadge
                    :label="formatStatusBadge(b.status).label"
                    :tone="formatStatusBadge(b.status).tone"
                  />
                </td>
                <td class="tabular-nums">
                  {{ b.stats.original }} / {{ b.stats.current }}
                  <div class="sub-line">可发 {{ b.stats.ready }} · 暂缓 {{ b.stats.held }}</div>
                </td>
                <td class="tabular-nums">{{ formatServerPercent(b.stats.coverage) }}</td>
                <td class="tabular-nums">{{ formatServerPercent(b.stats.signRate) }}</td>
                <td class="tabular-nums">{{ formatServerPercent(b.stats.completion) }}</td>
                <td>
                  <div>{{ b.creator }}</div>
                  <div class="sub-line mono">
                    {{ formatDateTime(b.updatedAt, user?.timezone) }}
                  </div>
                </td>
                <td class="ops">
                  <RouterLink
                    v-if="canCreate && (b.status === 'DRAFT' || b.status === 'RESCHEDULE')"
                    :to="`/distribution/batches/${b.id}/edit`"
                    class="btn btn-ghost btn-sm"
                  >
                    <Edit3 :size="14" />
                    <span>{{ b.status === 'RESCHEDULE' ? '重排期' : '编辑' }}</span>
                  </RouterLink>
                  <RouterLink
                    v-if="canCreate"
                    :to="`/distribution/batches/new?copyFrom=${b.id}`"
                    class="btn btn-ghost btn-sm"
                    title="复制规则骨架为新草稿（不继承人员名单、审批与计划日期）"
                  >
                    <Copy :size="14" />
                    <span>复制</span>
                  </RouterLink>
                  <RouterLink
                    :to="`/distribution/batches/${b.id}`"
                    class="btn btn-secondary btn-sm"
                  >
                    <Eye :size="14" />
                    <span>{{ b.status === 'DRAFT' ? '预览与提交' : '跟踪详情' }}</span>
                  </RouterLink>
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
            query.page = $event;
            loadBatches();
          "
          @update:size="
            query.size = $event;
            loadBatches();
          "
        />
      </template>
    </section>
  </div>
</template>

<style scoped>
.toolbar {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 12px 16px;
  margin-bottom: 14px;
  flex-wrap: wrap;
}

.search-w {
  width: 260px;
}

.select-w {
  width: 150px;
}

.table-card {
  overflow: hidden;
}

.pad-18 {
  padding: 18px;
}

.table-scroll {
  overflow-x: auto;
}

.data-table {
  width: 100%;
  border-collapse: collapse;
  min-width: 900px;
  font-size: 13px;
}

.data-table th {
  text-align: left;
  padding: 10px 14px;
  font-size: 12px;
  font-weight: 600;
  color: var(--ink-muted);
  background: var(--bg-subtle);
  border-bottom: 1px solid var(--border-subtle);
}

.data-table td {
  padding: 12px 14px;
  border-bottom: 1px solid var(--border-subtle);
  vertical-align: middle;
}

.title-link {
  display: flex;
  flex-direction: column;
  gap: 2px;
  color: var(--ink-primary);
}

.title-link:hover strong {
  color: var(--accent);
}

.muted {
  color: var(--ink-muted);
  font-size: 12px;
}

.sub-line {
  font-size: 12px;
  color: var(--ink-muted);
  margin-top: 2px;
}

.ops {
  display: flex;
  gap: 6px;
  white-space: nowrap;
}
</style>
