<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue';
import { RefreshCw } from 'lucide-vue-next';
import { fetchAuditLogs } from '@/api/home';
import EmptyState from '@/components/common/EmptyState.vue';
import ErrorBanner from '@/components/common/ErrorBanner.vue';
import PageHeader from '@/components/common/PageHeader.vue';
import PaginationBar from '@/components/common/PaginationBar.vue';
import SlideDrawer from '@/components/common/SlideDrawer.vue';
import { useAsyncState } from '@/composables/useAsyncState';
import { useAuth } from '@/stores/auth';
import type { PageResponse } from '@/types/api';
import type { AuditEvent } from '@/types/domain';
import { formatDateTime } from '@/utils/format';
import { parseDateTimeInZone } from '@/utils/timezone';

const { user } = useAuth();
const query = reactive({
  q: '',
  action: '',
  objectType: '',
  from: '',
  to: '',
  page: 1,
  size: 20,
});

const listState = useAsyncState<PageResponse<AuditEvent>>((r) => r.items.length === 0);
const activeEvent = ref<AuditEvent | null>(null);

async function loadAudit(): Promise<void> {
  await listState.execute((signal) =>
    fetchAuditLogs(
      {
        q: query.q || undefined,
        action: query.action || undefined,
        objectType: query.objectType || undefined,
        from:
          parseDateTimeInZone(query.from, user.value?.timezone || user.value?.tenantTimezone) ??
          undefined,
        to:
          parseDateTimeInZone(query.to, user.value?.timezone || user.value?.tenantTimezone) ??
          undefined,
        page: query.page,
        size: query.size,
      },
      signal,
    ),
  );
}

onMounted(() => {
  void loadAudit();
});
</script>

<template>
  <div>
    <PageHeader
      title="操作审计日志"
      subtitle="关键写操作按企业隔离记录，仅追加不可改写，不包含文件正文或敏感凭据"
      code="A09-02"
    >
      <template #actions>
        <button type="button" class="btn btn-secondary" @click="loadAudit">
          <RefreshCw :size="15" />
          <span>刷新</span>
        </button>
      </template>
    </PageHeader>

    <div class="surface-card toolbar">
      <input
        v-model="query.q"
        type="search"
        class="field-input search-w"
        placeholder="搜操作人、详情或请求编号…"
        @keyup.enter="
          query.page = 1;
          loadAudit();
        "
      />
      <input
        v-model="query.action"
        class="field-input sel-w"
        placeholder="动作（如 RECALL）"
        @keyup.enter="
          query.page = 1;
          loadAudit();
        "
      />
      <input
        v-model="query.objectType"
        class="field-input sel-w"
        placeholder="对象类型（如 MEMBER）"
        @keyup.enter="
          query.page = 1;
          loadAudit();
        "
      />
      <input
        v-model="query.from"
        type="datetime-local"
        class="field-input sel-w"
        aria-label="开始时间"
      />
      <input
        v-model="query.to"
        type="datetime-local"
        class="field-input sel-w"
        aria-label="结束时间"
      />
      <button
        type="button"
        class="btn btn-secondary btn-sm"
        @click="
          query.page = 1;
          loadAudit();
        "
      >
        筛选
      </button>
    </div>

    <section class="surface-card table-card">
      <ErrorBanner
        v-if="listState.phase.value === 'error' && listState.error.value"
        :message="listState.error.value.message"
        :code="listState.error.value.code"
        :trace-id="listState.error.value.traceId"
        @retry="loadAudit"
      />
      <EmptyState
        v-else-if="!listState.data.value || listState.data.value.items.length === 0"
        title="暂无匹配的审计事件"
      />
      <template v-else>
        <div class="table-scroll">
          <table class="data-table">
            <thead>
              <tr>
                <th>发生时间</th>
                <th>操作人</th>
                <th>动作</th>
                <th>对象</th>
                <th>详情摘要</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="ev in listState.data.value.items" :key="ev.id">
                <td class="mono muted">{{ formatDateTime(ev.createdAt, user?.timezone) }}</td>
                <td>
                  <strong>{{ ev.actor }}</strong>
                </td>
                <td class="mono accent-txt">{{ ev.action }}</td>
                <td class="mono muted">{{ ev.objectType }} #{{ ev.objectId }}</td>
                <td>{{ ev.detail }}</td>
                <td>
                  <button type="button" class="btn btn-ghost btn-sm" @click="activeEvent = ev">
                    详情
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
            query.page = $event;
            loadAudit();
          "
          @update:size="
            query.size = $event;
            loadAudit();
          "
        />
      </template>
    </section>

    <SlideDrawer
      :open="activeEvent !== null"
      title="审计事件只读详情"
      width="480px"
      @close="activeEvent = null"
    >
      <div v-if="activeEvent" class="kv-list">
        <div>
          <span class="k">事件 ID</span><span class="mono">#{{ activeEvent.id }}</span>
        </div>
        <div>
          <span class="k">发生时刻</span
          ><span class="mono">{{ formatDateTime(activeEvent.createdAt, user?.timezone) }}</span>
        </div>
        <div>
          <span class="k">操作人</span><span>{{ activeEvent.actor }}</span>
        </div>
        <div>
          <span class="k">动作</span><span class="mono">{{ activeEvent.action }}</span>
        </div>
        <div>
          <span class="k">对象</span
          ><span class="mono">{{ activeEvent.objectType }} #{{ activeEvent.objectId }}</span>
        </div>
        <div>
          <span class="k">详情</span><span>{{ activeEvent.detail }}</span>
        </div>
        <div>
          <span class="k">操作原因</span><span>{{ activeEvent.reason || '—' }}</span>
        </div>
        <div>
          <span class="k">请求编号</span
          ><span class="mono">{{ activeEvent.requestId || '—' }}</span>
        </div>
      </div>
    </SlideDrawer>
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
  width: 240px;
}

.sel-w {
  width: 170px;
}

.table-card {
  overflow: hidden;
}

.table-scroll {
  overflow-x: auto;
}

.data-table {
  width: 100%;
  border-collapse: collapse;
  min-width: 780px;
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
  padding: 11px 14px;
  border-bottom: 1px solid var(--border-subtle);
}

.muted {
  font-size: 12px;
  color: var(--ink-muted);
}

.accent-txt {
  color: var(--accent);
  font-weight: 600;
}

.kv-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
  font-size: 13px;
}

.kv-list > div {
  display: flex;
  align-items: baseline;
  gap: 12px;
  padding-bottom: 8px;
  border-bottom: 1px solid var(--border-subtle);
}

.k {
  width: 80px;
  flex-shrink: 0;
  color: var(--ink-muted);
}
</style>
