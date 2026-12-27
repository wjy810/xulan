<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ArrowRight, Bell, Check, Clock, RefreshCw } from 'lucide-vue-next';
import { fetchMessages, fetchTasks, markMessageRead } from '@/api/home';
import EmptyState from '@/components/common/EmptyState.vue';
import ErrorBanner from '@/components/common/ErrorBanner.vue';
import PageHeader from '@/components/common/PageHeader.vue';
import PaginationBar from '@/components/common/PaginationBar.vue';
import StatusBadge from '@/components/common/StatusBadge.vue';
import { useAsyncState } from '@/composables/useAsyncState';
import { pushToast } from '@/composables/useToast';
import { useAuth } from '@/stores/auth';
import type { PageResponse } from '@/types/api';
import type { MessageItem, TaskItem } from '@/types/domain';
import { formatErrorMessage } from '@/utils/errors';
import { formatDateTime, formatTaskType } from '@/utils/format';

const { user } = useAuth();
const route = useRoute();
const router = useRouter();
const activeTab = computed<'tasks' | 'messages'>({
  get: () => (route.query.tab === 'messages' ? 'messages' : 'tasks'),
  set: (tab) => {
    void router.replace({ path: '/tasks', query: tab === 'messages' ? { tab } : {} });
  },
});
const page = ref(1);
const size = ref(20);

const taskPage = ref(1);
const taskSize = ref(20);
const tasksState = useAsyncState<PageResponse<TaskItem>>((list) => list.items.length === 0);
const messagesState = useAsyncState<PageResponse<MessageItem>>((res) => res.items.length === 0);

async function loadTasks(): Promise<void> {
  const result = await tasksState.execute((signal) =>
    fetchTasks({ page: taskPage.value, size: taskSize.value }, signal),
  );
  if (result && result.page > 1 && !result.items.length) {
    taskPage.value = Math.max(1, Math.ceil(result.total / result.size));
    await tasksState.execute((signal) =>
      fetchTasks({ page: taskPage.value, size: taskSize.value }, signal),
    );
  }
}

async function loadMessages(): Promise<void> {
  await messagesState.execute((signal) =>
    fetchMessages({ page: page.value, size: size.value }, signal),
  );
}

async function handleRead(msg: MessageItem): Promise<void> {
  if (msg.readAt) return;
  try {
    await markMessageRead(msg.id);
    pushToast({ tone: 'success', title: '消息已标记为已读' });
    await loadMessages();
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({ tone: 'danger', title: '标记失败', description: f.message, traceId: f.traceId });
  }
}

onMounted(() => {
  void loadTasks();
  void loadMessages();
});
</script>

<template>
  <div>
    <PageHeader
      title="待办与消息"
      subtitle="消息标记已读不会关闭业务待办或代替签收，请进入具体任务完成处理"
      code="B08-03"
    >
      <template #actions>
        <button
          type="button"
          class="btn btn-secondary"
          @click="activeTab === 'tasks' ? loadTasks() : loadMessages()"
        >
          <RefreshCw :size="15" />
          <span>刷新</span>
        </button>
      </template>
    </PageHeader>

    <div class="tab-bar">
      <button
        type="button"
        class="tab-btn"
        :class="{ 'is-active': activeTab === 'tasks' }"
        @click="activeTab = 'tasks'"
      >
        <span>我的待办</span>
        <span v-if="tasksState.data.value" class="tab-count tabular-nums">
          {{ tasksState.data.value.total }}
        </span>
      </button>
      <button
        type="button"
        class="tab-btn"
        :class="{ 'is-active': activeTab === 'messages' }"
        @click="activeTab = 'messages'"
      >
        <span>站内消息</span>
        <span v-if="messagesState.data.value" class="tab-count tabular-nums">
          {{ messagesState.data.value.total }}
        </span>
      </button>
    </div>

    <section v-if="activeTab === 'tasks'" class="surface-card list-card">
      <ErrorBanner
        v-if="tasksState.phase.value === 'error' && tasksState.error.value"
        :title="tasksState.error.value.title"
        :code="tasksState.error.value.code"
        :message="tasksState.error.value.message"
        :trace-id="tasksState.error.value.traceId"
        @retry="loadTasks"
      />
      <div v-else-if="tasksState.phase.value === 'loading'" class="pad-box">
        <div
          v-for="i in 4"
          :key="i"
          class="skeleton-bar"
          style="height: 44px; margin-bottom: 10px"
        />
      </div>
      <EmptyState
        v-else-if="!tasksState.data.value || tasksState.data.value.items.length === 0"
        title="暂无待处理任务"
        description="待审批、待翻译、待签收和异常处理任务将汇总于此。"
      />
      <ul v-else class="clean-list">
        <li v-for="item in tasksState.data.value.items" :key="`${item.type}-${item.id}`">
          <RouterLink :to="item.path || '/home'" class="task-row">
            <div class="row-left">
              <div class="row-top">
                <StatusBadge :label="formatTaskType(item.type)" tone="info" :show-icon="false" />
                <strong>{{ item.title }}</strong>
              </div>
              <div class="row-sub">{{ item.detail }}</div>
            </div>
            <div class="row-right">
              <span v-if="item.dueAt" class="time-text">
                <Clock :size="13" />
                截止 {{ formatDateTime(item.dueAt, user?.timezone) }}
              </span>
              <ArrowRight :size="16" class="arrow-muted" />
            </div>
          </RouterLink>
        </li>
      </ul>
      <PaginationBar
        v-if="tasksState.data.value && tasksState.phase.value === 'ready'"
        :page="tasksState.data.value.page"
        :size="tasksState.data.value.size"
        :total="tasksState.data.value.total"
        @update:page="
          taskPage = $event;
          loadTasks();
        "
        @update:size="
          taskSize = $event;
          taskPage = 1;
          loadTasks();
        "
      />
    </section>

    <section v-else class="surface-card list-card">
      <ErrorBanner
        v-if="messagesState.phase.value === 'error' && messagesState.error.value"
        :title="messagesState.error.value.title"
        :code="messagesState.error.value.code"
        :message="messagesState.error.value.message"
        :trace-id="messagesState.error.value.traceId"
        @retry="loadMessages"
      />
      <div v-else-if="messagesState.phase.value === 'loading'" class="pad-box">
        <div
          v-for="i in 4"
          :key="i"
          class="skeleton-bar"
          style="height: 52px; margin-bottom: 10px"
        />
      </div>
      <EmptyState
        v-else-if="!messagesState.data.value || messagesState.data.value.items.length === 0"
        title="暂无站内消息"
        description="审批、分发、催办及撤回通知会按时间倒序保留于此。"
      >
        <template #icon><Bell :size="22" /></template>
      </EmptyState>
      <template v-else>
        <ul class="clean-list">
          <li
            v-for="msg in messagesState.data.value.items"
            :key="msg.id"
            class="msg-row"
            :class="{ 'is-unread': !msg.readAt }"
          >
            <div class="row-left">
              <div class="row-top">
                <StatusBadge
                  :label="msg.readAt ? '已读' : '未读'"
                  :tone="msg.readAt ? 'neutral' : 'info'"
                  :show-icon="false"
                />
                <strong>{{ msg.title }}</strong>
                <span class="time-text mono">{{
                  formatDateTime(msg.createdAt, user?.timezone)
                }}</span>
              </div>
              <div class="row-sub">{{ msg.body }}</div>
            </div>
            <div class="row-right">
              <RouterLink v-if="msg.path" :to="msg.path" class="btn btn-secondary btn-sm">
                查看详情
              </RouterLink>
              <button
                v-if="!msg.readAt"
                type="button"
                class="btn btn-ghost btn-sm"
                @click="handleRead(msg)"
              >
                <Check :size="14" />
                <span>标为已读</span>
              </button>
            </div>
          </li>
        </ul>
        <PaginationBar
          :page="messagesState.data.value.page"
          :size="messagesState.data.value.size"
          :total="messagesState.data.value.total"
          @update:page="
            page = $event;
            loadMessages();
          "
          @update:size="
            size = $event;
            loadMessages();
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
  margin-bottom: 14px;
}

.tab-btn {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  padding: 7px 14px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--border-subtle);
  background: var(--bg-surface);
  color: var(--ink-secondary);
  font-size: 13.5px;
  font-weight: 500;
}

.tab-btn.is-active {
  background: var(--accent-soft);
  border-color: var(--accent-border);
  color: var(--accent);
  font-weight: 600;
}

.tab-count {
  font-size: 11.5px;
  padding: 0 6px;
  border-radius: 99px;
  background: rgba(67, 56, 202, 0.1);
}

.list-card {
  overflow: hidden;
}

.pad-box {
  padding: 18px;
}

.clean-list {
  list-style: none;
  margin: 0;
  padding: 0;
}

.clean-list li + li {
  border-top: 1px solid var(--border-subtle);
}

.task-row,
.msg-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
  padding: 14px 18px;
  color: inherit;
  flex-wrap: wrap;
}

.task-row:hover {
  background: var(--bg-subtle);
}

.msg-row.is-unread {
  background: #f9faff;
}

.row-left {
  flex: 1 1 320px;
  min-width: 0;
}

.row-top {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  font-size: 13.5px;
}

.row-sub {
  margin-top: 5px;
  font-size: 13px;
  color: var(--ink-secondary);
}

.row-right {
  display: flex;
  align-items: center;
  gap: 10px;
}

.time-text {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  color: var(--ink-muted);
}

.arrow-muted {
  color: var(--ink-muted);
}
</style>
