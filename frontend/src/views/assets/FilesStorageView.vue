<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { RefreshCw, Trash2, Upload } from 'lucide-vue-next';
import {
  discardFile,
  fetchFileTasks,
  fetchStorageSummary,
  type UploadStatus,
  type UploadTask,
} from '@/api/assets';
import { useUploadQueue } from '@/composables/useUploadQueue';
import { fileLimits, SOURCE_ACCEPT } from '@/utils/upload';
import { useUnsavedGuard } from '@/composables/useUnsavedGuard';
import EmptyState from '@/components/common/EmptyState.vue';
import ErrorBanner from '@/components/common/ErrorBanner.vue';
import MetricCard from '@/components/common/MetricCard.vue';
import PageHeader from '@/components/common/PageHeader.vue';
import PaginationBar from '@/components/common/PaginationBar.vue';
import StatusBadge from '@/components/common/StatusBadge.vue';
import { useAsyncState } from '@/composables/useAsyncState';
import { requestConfirm } from '@/composables/useConfirm';
import { pushToast } from '@/composables/useToast';
import { hasAnyPermission, useAuth } from '@/stores/auth';
import type { PageResponse } from '@/types/api';
import type { BadgeTone, StorageSummary } from '@/types/domain';
import { formatErrorMessage } from '@/utils/errors';
import { formatDateTime, formatFileSize } from '@/utils/format';

const { user } = useAuth();
const page = ref(1);
const canUpload = computed(() => hasAnyPermission(['upload', 'author', 'translate']));
const status = ref<UploadStatus | 'ALL'>('ALL');
const query = ref('');
const size = ref(20);
const input = ref<HTMLInputElement>();
const filesState = useAsyncState<PageResponse<UploadTask>>((r) => r.items.length === 0);
const storageState = useAsyncState<StorageSummary>();
const taskLabels: Record<UploadStatus, [string, BadgeTone]> = {
  READY: ['可绑定', 'success'],
  BOUND: ['已绑定', 'info'],
  PROCESSING: ['处理中', 'warning'],
  FAILED: ['校验失败', 'danger'],
  CANCELLED: ['已取消', 'neutral'],
};
const queueLabels = {
  QUEUED: '排队中',
  SENDING: '上传与校验中',
  READY: '通过校验',
  ERROR: '未完成',
  CANCELLED: '已取消',
};
const { queue, pending, failed, busy, add, cancel, stopTransfer, retry, clear } = useUploadQueue(
  loadAll,
  () => storageState.data.value,
);
useUnsavedGuard(
  busy,
  '上传队列未完成。离开会取消排队文件，正在处理的文件可稍后在这里核对。确定离开吗？',
);

async function loadAll(): Promise<void> {
  await Promise.all([
    filesState.execute((signal) =>
      fetchFileTasks(
        { page: page.value, size: size.value, status: status.value, q: query.value.trim() },
        signal,
      ),
    ),
    storageState.execute((signal) => fetchStorageSummary(signal)),
  ]);
}
function search() {
  page.value = 1;
  void loadAll();
}
function start(files?: FileList | null) {
  if (!canUpload.value || !files?.length) return;
  page.value = 1;
  query.value = '';
  status.value = 'ALL';
  add(files);
  if (input.value) input.value.value = '';
}
async function handleDiscard(file: UploadTask): Promise<void> {
  if (file.status !== 'READY') return;
  const c = await requestConfirm({
    title: `清理未绑定暂存文件 ${file.name}`,
    description: '仅清理未被引用的暂存文件，已被资产或回执引用的文件会被系统保护拒绝清理。',
    danger: true,
    confirmText: '确认清理',
  });
  if (!c.confirmed) return;
  try {
    await discardFile(file.id);
    queue.value = queue.value.filter((r) => r.uploadId !== file.id);
    pushToast({ tone: 'success', title: '暂存文件已清理' });
    await loadAll();
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({ tone: 'danger', title: '清理失败', description: f.message, traceId: f.traceId });
  }
}

onMounted(() => {
  void loadAll();
});
</script>

<template>
  <div>
    <PageHeader
      title="文件与存储用量"
      subtitle="已校验的文件可在修订和翻译时选用。未绑定文件保留 24 小时。"
      code="A05"
    >
      <template #actions>
        <button type="button" class="btn btn-secondary" @click="loadAll">
          <RefreshCw :size="15" />
          <span>刷新</span>
        </button>
        <button v-if="canUpload" type="button" class="btn btn-primary" @click="input?.click()">
          <Upload :size="15" />
          <span>选择文件</span>
        </button>
        <input
          v-if="canUpload"
          ref="input"
          type="file"
          multiple
          hidden
          :accept="SOURCE_ACCEPT"
          @change="start(input?.files)"
        />
      </template>
    </PageHeader>

    <section v-if="storageState.data.value" class="metrics-row">
      <MetricCard label="企业配额上限" :value="formatFileSize(storageState.data.value.capacity)" />
      <MetricCard
        label="剩余可用"
        :value="
          formatFileSize(
            Math.max(
              0,
              storageState.data.value.capacity -
                storageState.data.value.used -
                storageState.data.value.reserved,
            ),
          )
        "
      />
      <MetricCard
        label="已绑定占用"
        :value="formatFileSize(storageState.data.value.used - storageState.data.value.temporary)"
        tone="info"
      />
      <MetricCard
        label="上传预留中"
        :value="formatFileSize(storageState.data.value.reserved)"
        tone="warning"
      />
      <MetricCard label="未绑定暂存" :value="formatFileSize(storageState.data.value.temporary)" />
    </section>

    <ErrorBanner
      v-if="storageState.error.value"
      :message="storageState.error.value.message"
      :code="storageState.error.value.code"
      @retry="loadAll"
    />
    <div
      v-if="canUpload"
      class="drop"
      @dragover.prevent
      @drop.prevent="start($event.dataTransfer?.files)"
    >
      <button class="upload-link" type="button" @click="input?.click()">
        点击选择或拖入多个文件
      </button>
      <span>支持 PDF、PNG、JPEG、MP4 和 Office 工作源稿。{{ fileLimits }}。</span>
    </div>
    <section v-if="queue.length" class="surface-card queue">
      <div class="queue-head">
        <strong role="status"
          >本次选择 {{ queue.length }} 份 · 待处理 {{ pending }} 份 · 失败 {{ failed }} 份</strong
        >
        <button type="button" class="btn btn-ghost btn-sm" @click="clear">清除已结束记录</button>
      </div>
      <progress
        v-if="busy"
        :max="queue.length"
        :value="queue.length - pending"
        aria-label="队列已处理文件数"
      />
      <ul>
        <li v-for="item in queue" :key="item.requestId" class="queue-line">
          <div>
            <strong>{{ item.name }}</strong>
            <div class="muted">{{ formatFileSize(item.size) }}</div>
          </div>
          <div>
            <template v-if="item.status === 'SENDING'">
              <span>{{
                item.percent === 100 ? '传输完成，正在校验文件' : '正在上传 ' + item.percent + '%'
              }}</span>
              <progress :value="item.percent" max="100" :aria-label="item.name + ' 上传进度'" />
            </template>
            <span v-else :class="{ 'queue-error': item.status === 'ERROR' }">{{
              queueLabels[item.status]
            }}</span>
            <div class="muted">{{ item.note }}</div>
          </div>
          <button
            type="button"
            v-if="item.status === 'QUEUED'"
            class="btn btn-ghost btn-sm"
            @click="cancel(item)"
          >
            取消排队
          </button>
          <button
            type="button"
            v-else-if="item.status === 'SENDING' && item.percent < 100"
            class="btn btn-ghost btn-sm"
            @click="stopTransfer(item)"
          >
            停止上传
          </button>
          <button
            type="button"
            v-else-if="item.status === 'ERROR' && item.file"
            class="btn btn-secondary btn-sm"
            @click="retry(item)"
          >
            重试上传
          </button>
          <button
            type="button"
            v-else-if="item.status === 'ERROR'"
            class="btn btn-ghost btn-sm"
            @click="input?.click()"
          >
            重新选择
          </button>
          <span v-else-if="item.uploadId" class="mono muted">#{{ item.uploadId }}</span>
        </li>
      </ul>
    </section>
    <section class="surface-card table-card">
      <form class="tasks-filter" @submit.prevent="search">
        <strong>我的上传记录</strong>
        <select v-model="status" aria-label="文件处理状态" class="field-select" @change="search">
          <option value="ALL">全部状态</option>
          <option v-for="(meta, code) in taskLabels" :key="code" :value="code">
            {{ meta[0] }}
          </option>
        </select>
        <input
          type="search"
          v-model="query"
          class="field-input"
          aria-label="文件名"
          placeholder="查找文件名"
        />
        <button class="btn btn-secondary btn-sm" type="submit">查找</button>
        <span v-if="storageState.data.value?.failedCount != null" class="muted"
          >全企业累计失败 {{ storageState.data.value.failedCount }} 次</span
        >
      </form>
      <div v-if="filesState.phase.value === 'loading'" class="loading" role="status">
        正在读取文件记录…
      </div>
      <ErrorBanner
        v-else-if="filesState.phase.value === 'error' && filesState.error.value"
        :message="filesState.error.value.message"
        :code="filesState.error.value.code"
        :trace-id="filesState.error.value.traceId"
        @retry="loadAll"
      />
      <EmptyState
        v-else-if="!filesState.data.value || filesState.data.value.items.length === 0"
        title="暂无匹配的文件记录"
        description="上传后的 PDF、图片、视频或工作源稿会先进入受控存储校验。"
      />
      <template v-else>
        <div class="table-scroll">
          <table class="data-table">
            <thead>
              <tr>
                <th>文件名与校验值</th>
                <th>处理状态</th>
                <th>大小</th>
                <th>可在线预览</th>
                <th>上传时间</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="f in filesState.data.value.items" :key="f.id">
                <td>
                  <strong>{{ f.name }}</strong>
                  <div class="mono muted">
                    #{{ f.id }}<template v-if="f.sha256"> · {{ f.sha256.slice(0, 16) }}…</template>
                  </div>
                </td>
                <td>
                  <StatusBadge :label="taskLabels[f.status][0]" :tone="taskLabels[f.status][1]" />
                  <div v-if="f.failureHint" class="muted">{{ f.failureHint }}</div>
                </td>
                <td class="mono">{{ f.size == null ? '—' : formatFileSize(f.size) }}</td>
                <td>{{ f.previewable == null ? '—' : f.previewable ? '可预览' : '仅工作源稿' }}</td>
                <td class="mono muted">{{ formatDateTime(f.createdAt, user?.timezone) }}</td>
                <td>
                  <button
                    v-if="f.status === 'READY'"
                    type="button"
                    class="btn btn-ghost btn-sm"
                    @click="handleDiscard(f)"
                  >
                    <Trash2 :size="14" />
                    <span>清理</span>
                  </button>
                  <button
                    v-else-if="f.status === 'FAILED' && canUpload"
                    type="button"
                    class="btn btn-ghost btn-sm"
                    @click="input?.click()"
                  >
                    重选文件
                  </button>
                  <span v-else class="muted">{{ f.status === 'BOUND' ? '已受保护' : '—' }}</span>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
        <PaginationBar
          :page="filesState.data.value.page"
          :size="filesState.data.value.size"
          :total="filesState.data.value.total"
          @update:page="
            page = $event;
            loadAll();
          "
          @update:size="
            size = $event;
            search();
          "
        />
      </template>
    </section>
  </div>
</template>

<style scoped>
.drop,
.tasks-filter,
.queue-head {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.drop {
  border: 1px dashed var(--accent-border);
  padding: 16px;
  background: var(--accent-softer);
  border-radius: var(--radius-sm);
  margin-bottom: 16px;
  color: var(--ink-secondary);
  font-size: 13px;
}
.upload-link {
  background: none;
  border: 0;
  color: var(--accent);
  font-weight: 600;
}
.tasks-filter,
.queue,
.loading {
  padding: 16px;
}
.tasks-filter input {
  flex: 1;
  min-width: 140px;
  max-width: 310px;
}
.tasks-filter select {
  width: 135px;
}
.queue {
  margin-bottom: 16px;
}
.queue-head {
  justify-content: space-between;
}
.queue ul {
  list-style: none;
  margin: 8px 0 0;
  padding: 0;
  max-height: 280px;
  overflow: auto;
}
.queue-line {
  display: grid;
  grid-template-columns: minmax(0, 2fr) minmax(0, 3fr) minmax(74px, auto);
  gap: 14px;
  align-items: center;
  padding: 9px 0;
  border-top: 1px solid var(--border-subtle);
  overflow-wrap: anywhere;
  font-size: 13px;
}
.queue-error {
  color: var(--tone-danger-fg);
}
progress {
  width: 100%;
  height: 5px;
  accent-color: var(--accent);
}
.data-table td:first-child {
  overflow-wrap: anywhere;
  max-width: 330px;
}
.metrics-row {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(190px, 1fr));
  gap: 12px;
  margin-bottom: 16px;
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
  min-width: 720px;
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
}

.muted {
  font-size: 12px;
  color: var(--ink-muted);
}
</style>
