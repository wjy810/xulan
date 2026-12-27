<script setup lang="ts">
import { computed, onMounted, reactive, watch } from 'vue';
import { useRoute } from 'vue-router';
import { AlertTriangle, ArrowRight, Clock, FileText, RefreshCw, X } from 'lucide-vue-next';
import { fetchInbox, type InboxPageResponse } from '@/api/distribution';
import EmptyState from '@/components/common/EmptyState.vue';
import ErrorBanner from '@/components/common/ErrorBanner.vue';
import PageHeader from '@/components/common/PageHeader.vue';
import PaginationBar from '@/components/common/PaginationBar.vue';
import StatusBadge from '@/components/common/StatusBadge.vue';
import { useAsyncState } from '@/composables/useAsyncState';
import { pushToast } from '@/composables/useToast';
import { useAuth } from '@/stores/auth';
import { ensureGlobalOptions, useGlobalOptions } from '@/stores/options';
import type { InboxGap } from '@/types/domain';
import { formatErrorMessage } from '@/utils/errors';
import { formatDateTime, formatLanguageLabel, formatStatusBadge } from '@/utils/format';

const props = defineProps<{
  mode: 'inbox' | 'my-assets' | 'receipts';
}>();

const route = useRoute();
const { user } = useAuth();
const { options } = useGlobalOptions();

const query = reactive<{
  q: string;
  tab: 'all' | 'pending' | 'signed' | 'expired' | 'active';
  deviceId: string;
  language: string;
  page: number;
  size: number;
}>({
  q: '',
  tab: 'all',
  deviceId: '',
  language: '',
  page: 1,
  size: 20,
});

const listState = useAsyncState<InboxPageResponse>(
  (r) => r.items.length === 0 && (r.gaps?.length ?? 0) === 0,
);

const gaps = computed<InboxGap[]>(() =>
  props.mode === 'my-assets' ? (listState.data.value?.gaps ?? []) : [],
);

const hasActiveFilter = computed(() => Boolean(query.q.trim() || query.deviceId || query.language));

const pageMeta = computed(() => {
  if (props.mode === 'my-assets') {
    return {
      title: '我的资料',
      subtitle:
        '仅显示本人当前有效授权下的适用阅读件；若存在缺译暂缓缺口将单独提示联系人，不提供未审稿',
      code: 'B07-02',
    };
  }
  if (props.mode === 'receipts') {
    return {
      title: '我的签收记录',
      subtitle: '永久保留本人历史签收事实；若版本已被撤回或替代，正文入口失效但回执仍可查',
      code: 'B07-04',
    };
  }
  return {
    title: '收件箱',
    subtitle: '按到期紧急程度排序，仅浏览列表不产生打开或签收记录，请进入阅读页确认',
    code: 'B07-01',
  };
});

function syncDefaultTab(): void {
  if (props.mode === 'my-assets') {
    query.tab = 'active';
  } else if (props.mode === 'receipts') {
    query.tab = 'signed';
  } else {
    const qTab = route.query.tab;
    if (qTab === 'pending' || qTab === 'signed' || qTab === 'expired' || qTab === 'all') {
      query.tab = qTab;
    } else {
      query.tab = 'all';
    }
  }
}

async function loadInbox(): Promise<void> {
  await listState.execute((signal) =>
    fetchInbox(
      {
        q: query.q.trim() || undefined,
        tab: query.tab,
        deviceId: query.deviceId || undefined,
        language: query.language || undefined,
        page: query.page,
        size: query.size,
      },
      signal,
    ),
  );
}

function resetFilters(): void {
  query.q = '';
  query.deviceId = '';
  query.language = '';
  query.page = 1;
  void loadInbox();
}

watch(
  () => [props.mode, route.query.tab],
  () => {
    syncDefaultTab();
    query.page = 1;
    void loadInbox();
  },
);

onMounted(() => {
  syncDefaultTab();
  void ensureGlobalOptions().catch((err) => {
    const f = formatErrorMessage(err);
    pushToast({
      tone: 'warning',
      title: '设备与语种筛选选项加载失败',
      description: f.message,
      traceId: f.traceId,
    });
  });
  void loadInbox();
});
</script>

<template>
  <div>
    <PageHeader :title="pageMeta.title" :subtitle="pageMeta.subtitle" :code="pageMeta.code">
      <template #actions>
        <button type="button" class="btn btn-secondary" @click="loadInbox">
          <RefreshCw :size="15" />
          <span>刷新</span>
        </button>
      </template>
    </PageHeader>

    <div v-if="mode === 'inbox'" class="tab-bar" role="tablist" aria-label="收件状态筛选">
      <button
        v-for="t in [
          { k: 'all', label: '全部' },
          { k: 'pending', label: '待签收' },
          { k: 'signed', label: '已签收' },
          { k: 'expired', label: '已失效' },
        ]"
        :key="t.k"
        type="button"
        role="tab"
        :aria-selected="query.tab === t.k"
        class="tab-btn"
        :class="{ 'is-active': query.tab === t.k }"
        @click="
          query.tab = t.k as typeof query.tab;
          query.page = 1;
          loadInbox();
        "
      >
        {{ t.label }}
      </button>
    </div>

    <div class="surface-card filter-bar">
      <input
        v-model="query.q"
        type="search"
        class="field-input search-input"
        placeholder="按标题或资产编号检索…"
        @keyup.enter="
          query.page = 1;
          loadInbox();
        "
      />
      <select
        v-if="options"
        v-model="query.deviceId"
        class="field-select filter-select"
        aria-label="按设备型号筛选"
        @change="
          query.page = 1;
          loadInbox();
        "
      >
        <option value="">全部设备型号</option>
        <option v-for="d in options.devices" :key="d.id" :value="String(d.id)">{{ d.name }}</option>
      </select>
      <select
        v-model="query.language"
        class="field-select filter-select"
        aria-label="按语种筛选"
        @change="
          query.page = 1;
          loadInbox();
        "
      >
        <option value="">全部语种</option>
        <option
          v-for="lang in options?.languages ?? [
            { code: 'zh', name: '简体中文' },
            { code: 'en', name: '英语' },
            { code: 'ja', name: '日语' },
          ]"
          :key="lang.code"
          :value="lang.code"
        >
          {{ lang.name }}
        </option>
      </select>
      <button
        type="button"
        class="btn btn-secondary btn-sm"
        @click="
          query.page = 1;
          loadInbox();
        "
      >
        筛选
      </button>
      <button
        v-if="hasActiveFilter"
        type="button"
        class="btn btn-ghost btn-sm"
        @click="resetFilters"
      >
        <X :size="14" />
        <span>清空筛选</span>
      </button>
    </div>

    <!-- B07-02 我的资料：明确呈现适用语种缺口（例如日文暂缓）与联系人 -->
    <section v-if="gaps.length > 0" class="gaps-panel" aria-label="暂无适用语种版本提示">
      <div class="gaps-head">
        <AlertTriangle :size="17" class="gap-icon" />
        <div>
          <strong>暂无适用语种版本（{{ gaps.length }} 项待校对补发）</strong>
          <div class="gap-sub">
            系统不会自动替换为其他语言或重新开放已过期旧版；目标语种校对通过后将为您单独补发。
          </div>
        </div>
      </div>
      <ul class="gap-list">
        <li v-for="g in gaps" :key="`${g.batchId}-${g.id}`" class="gap-row">
          <div class="gap-main">
            <div class="gap-title">
              <span class="mono muted">{{ g.code }}</span>
              <strong>{{ g.title }}</strong>
              <StatusBadge
                :label="`缺 ${formatLanguageLabel(g.language)}${g.revisionNo ? ` V${g.revisionNo}` : ''}`"
                tone="warning"
              />
            </div>
            <div class="gap-meta">
              <span>适用设备：{{ g.device }}</span>
              <span>原因：{{ g.reason }}</span>
            </div>
          </div>
          <div class="gap-contact">
            <span class="muted">联系人：</span>
            <strong>{{ g.contact }}</strong>
          </div>
        </li>
      </ul>
    </section>

    <section class="surface-card list-panel">
      <ErrorBanner
        v-if="listState.phase.value === 'error' && listState.error.value"
        :title="listState.error.value.title"
        :code="listState.error.value.code"
        :message="listState.error.value.message"
        :trace-id="listState.error.value.traceId"
        @retry="loadInbox"
      />
      <div v-else-if="listState.phase.value === 'loading'" class="pad-16">
        <div
          v-for="i in 4"
          :key="i"
          class="skeleton-bar"
          style="height: 68px; margin-bottom: 10px"
        />
      </div>
      <EmptyState
        v-else-if="!listState.data.value || listState.data.value.items.length === 0"
        :title="hasActiveFilter ? '没有符合筛选条件的资料记录' : '当前没有可展示的资料记录'"
        :description="
          hasActiveFilter
            ? '可清空筛选条件查看全部记录。'
            : '正式分发并生效后的适用阅读件将显示在这里。'
        "
        :action-label="hasActiveFilter ? '清空筛选' : undefined"
        @action="resetFilters"
      />
      <template v-else>
        <ul class="inbox-list">
          <li v-for="item in listState.data.value.items" :key="item.id">
            <RouterLink :to="`/inbox/${item.id}/read`" class="inbox-card">
              <div class="card-main">
                <div class="card-head">
                  <FileText :size="16" class="file-icon" />
                  <span class="mono muted">{{ item.code }}</span>
                  <strong class="card-title">{{ item.title }}</strong>
                </div>

                <div class="meta-chips">
                  <span class="meta-chip">设备：{{ item.device }}</span>
                  <span class="meta-chip">语种：{{ formatLanguageLabel(item.language) }}</span>
                  <span class="meta-chip mono">
                    版本：V{{ item.revisionNo ?? '?' }}
                    <template v-if="item.translationNo">·译{{ item.translationNo }}</template>
                  </span>
                  <span class="meta-chip mono">批次：{{ item.batchCode }}</span>
                </div>

                <p v-if="item.changeNote" class="change-note">{{ item.changeNote }}</p>
              </div>

              <div class="card-right">
                <div class="badges-col">
                  <StatusBadge
                    :label="formatStatusBadge(item.access).label"
                    :tone="formatStatusBadge(item.access).tone"
                  />
                  <StatusBadge v-if="item.signedAt" label="已签收" tone="success" />
                  <StatusBadge
                    v-else-if="item.required && item.access === 'EXPIRED'"
                    label="到期未签"
                    tone="warning"
                  />
                  <StatusBadge
                    v-else-if="item.required && item.access !== 'ACTIVE'"
                    label="未签收"
                    tone="neutral"
                  />
                  <StatusBadge v-else-if="item.required" label="待主动签收" tone="warning" />
                  <StatusBadge v-else label="普通通知" tone="neutral" :show-icon="false" />
                </div>
                <div class="time-col">
                  <span v-if="item.signedAt" class="time-line">
                    签收于 {{ formatDateTime(item.signedAt, user?.timezone) }}
                  </span>
                  <span v-else-if="item.dueAt" class="time-line">
                    <Clock :size="12" />
                    截止 {{ formatDateTime(item.dueAt, user?.timezone) }}
                  </span>
                </div>
                <ArrowRight :size="16" class="arrow-icon" />
              </div>
            </RouterLink>
          </li>
        </ul>

        <PaginationBar
          :page="listState.data.value.page"
          :size="listState.data.value.size"
          :total="listState.data.value.total"
          @update:page="
            query.page = $event;
            loadInbox();
          "
          @update:size="
            query.size = $event;
            loadInbox();
          "
        />
      </template>
    </section>
  </div>
</template>

<style scoped>
.tab-bar {
  display: flex;
  gap: 8px;
  margin-bottom: 12px;
  flex-wrap: wrap;
}

.tab-btn {
  padding: 6px 13px;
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

.filter-bar {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 12px 14px;
  margin-bottom: 14px;
  flex-wrap: wrap;
}

.search-input {
  flex: 1 1 200px;
}

.filter-select {
  width: 145px;
}

.gaps-panel {
  margin-bottom: 14px;
  border-radius: var(--radius-md);
  border: 1px solid var(--tone-warning-border);
  background: var(--tone-warning-bg);
  overflow: hidden;
}

.gaps-head {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 13px 16px;
  color: var(--tone-warning-fg);
  font-size: 13.5px;
}

.gap-icon {
  margin-top: 2px;
  flex-shrink: 0;
}

.gap-sub {
  margin-top: 2px;
  font-size: 12.5px;
  color: var(--ink-secondary);
}

.gap-list {
  list-style: none;
  margin: 0;
  padding: 0;
  background: rgba(255, 255, 255, 0.72);
}

.gap-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 12px 16px;
  border-top: 1px solid var(--tone-warning-border);
  flex-wrap: wrap;
}

.gap-title {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  font-size: 13.5px;
}

.gap-meta {
  margin-top: 4px;
  display: flex;
  gap: 14px;
  flex-wrap: wrap;
  font-size: 12.5px;
  color: var(--ink-secondary);
}

.gap-contact {
  font-size: 13px;
  white-space: nowrap;
}

.list-panel {
  overflow: hidden;
}

.pad-16 {
  padding: 16px;
}

.inbox-list {
  list-style: none;
  margin: 0;
  padding: 0;
}

.inbox-list li + li {
  border-top: 1px solid var(--border-subtle);
}

.inbox-card {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 15px 18px;
  color: inherit;
  transition: background-color 0.12s ease;
}

.inbox-card:hover {
  background: var(--bg-subtle);
}

.card-main {
  flex: 1 1 auto;
  min-width: 0;
}

.card-head {
  display: flex;
  align-items: center;
  gap: 7px;
  flex-wrap: wrap;
}

.file-icon {
  color: var(--accent);
  flex-shrink: 0;
}

.muted {
  color: var(--ink-muted);
  font-size: 12px;
}

.card-title {
  font-size: 14.5px;
  color: var(--ink-primary);
}

.meta-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 8px;
}

.meta-chip {
  font-size: 12px;
  color: var(--ink-secondary);
  background: var(--bg-subtle);
  padding: 2px 8px;
  border-radius: 5px;
}

.change-note {
  margin: 7px 0 0;
  font-size: 12.5px;
  color: var(--ink-secondary);
}

.card-right {
  display: flex;
  align-items: center;
  gap: 14px;
  flex-shrink: 0;
}

.badges-col {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 5px;
}

.time-col {
  font-size: 12px;
  color: var(--ink-muted);
  text-align: right;
}

.time-line {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.arrow-icon {
  color: var(--ink-muted);
}

@media (max-width: 720px) {
  .filter-select {
    flex: 1 1 130px;
    width: auto;
  }

  .inbox-card {
    flex-direction: column;
    align-items: flex-start;
    padding: 14px;
  }

  .card-right {
    width: 100%;
    justify-content: space-between;
  }

  .badges-col {
    flex-direction: row;
    flex-wrap: wrap;
  }
}
</style>
