<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from 'vue';
import { FolderOpen, Upload, X } from 'lucide-vue-next';
import { fetchReadyFiles, uploadFile } from '@/api/assets';
import { generateRequestId } from '@/api/client';
import type { PageResponse } from '@/types/api';
import type { FileRef } from '@/types/domain';
import { useAsyncState } from '@/composables/useAsyncState';
import { formatDateTime, formatFileSize } from '@/utils/format';
import { formatErrorMessage } from '@/utils/errors';
import { useAuth } from '@/stores/auth';
import { fileIssue, fileLimits, READING_ACCEPT, SOURCE_ACCEPT, uploadResult } from '@/utils/upload';

const props = defineProps<{ label: string; reading: boolean; disabled?: boolean }>();
const model = defineModel<FileRef | null>({ required: true });
const emit = defineEmits<{ busy: [boolean]; chosen: [file: FileRef] }>();
const { user } = useAuth();
const chooser = ref<HTMLInputElement>();
const open = ref(false);
const busy = ref(false);
const percent = ref(0);
const error = ref('');
const query = ref('');
const page = ref(1);
const ready = useAsyncState<PageResponse<FileRef>>();
const pageCount = computed(() => Math.ceil((ready.data.value?.total ?? 0) / 6));
let active: AbortController | undefined;
let lastFile: File | undefined;
let requestId: string | undefined;

function select(file: FileRef) {
  model.value = file;
  error.value = '';
  lastFile = undefined;
  open.value = false;
  ready.reset();
  emit('chosen', file);
}
async function find(pageNo = 1) {
  open.value = true;
  page.value = pageNo;
  await ready.execute((signal) =>
    fetchReadyFiles(
      { reading: props.reading, page: pageNo, size: 6, q: query.value.trim() },
      signal,
    ),
  );
}
function onSelected(event: Event) {
  const target = event.target as HTMLInputElement;
  const file = target.files?.[0];
  target.value = '';
  if (file) void send(file);
}
async function send(file: File, retry = false) {
  if (busy.value || props.disabled) return;
  error.value = fileIssue(file, props.reading);
  lastFile = undefined;
  if (error.value) return;
  busy.value = true;
  percent.value = 0;
  emit('busy', true);
  if (!retry) requestId = generateRequestId();
  active = new AbortController();
  const signal = active.signal;
  try {
    const result = await uploadFile(file, requestId, signal, (v) => {
      if (!signal.aborted) percent.value = v;
    });
    if (!signal.aborted) select(result);
  } catch (e) {
    if (!signal.aborted) {
      const reason = formatErrorMessage(e);
      error.value = reason.message;
      if (reason.guidance.retryable || reason.code === 'NETWORK_ERROR') lastFile = file;
    }
  } finally {
    busy.value = false;
    emit('busy', false);
    active = undefined;
  }
}
function cancel() {
  if (!active || percent.value === 100) return;
  active.abort();
  error.value = '已停止上传，未更改当前选择。若文件已送达，可在上传记录中清理暂存。';
}
function drop(event: DragEvent) {
  const files = event.dataTransfer?.files;
  if (!files?.length || busy.value || props.disabled) return;
  if (files.length > 1) {
    lastFile = undefined;
    error.value = '请为此用途选择一份文件。批量上传请前往文件与存储页。';
    return;
  }
  if (files[0]) void send(files[0]);
}
onBeforeUnmount(() => {
  active?.abort();
  emit('busy', false);
  lastFile = undefined;
});
</script>

<template>
  <section class="picker" :aria-label="label" @dragover.prevent @drop.prevent="drop">
    <div class="picker-controls">
      <button
        type="button"
        class="btn btn-secondary btn-sm"
        :disabled="busy || disabled"
        @click="chooser?.click()"
      >
        <Upload :size="14" />{{
          busy ? (percent === 100 ? '正在校验文件…' : '上传中 ' + percent + '%') : label
        }}
      </button>
      <input
        ref="chooser"
        type="file"
        hidden
        :accept="reading ? READING_ACCEPT : SOURCE_ACCEPT"
        @change="onSelected"
      />
      <button
        v-if="busy && percent < 100"
        type="button"
        class="btn btn-ghost btn-sm"
        @click="cancel"
      >
        停止上传
      </button>
      <button
        type="button"
        class="btn btn-ghost btn-sm"
        :disabled="busy || disabled"
        :aria-expanded="open"
        @click="open ? (open = false) : find()"
      >
        <FolderOpen :size="14" />{{ open ? '收起暂存区' : '从暂存区选择' }}
      </button>
    </div>
    <progress v-if="busy" max="100" :value="percent" :aria-label="label + '进度'" />
    <p class="picker-hint">可拖入一份文件。{{ fileLimits }}。</p>
    <div v-if="error" class="picker-error" role="alert">
      {{ error }}{{ model ? ' 当前选择仍保留。' : '' }}
      <button
        v-if="lastFile"
        type="button"
        class="btn btn-secondary btn-sm"
        @click="send(lastFile, true)"
      >
        重试上传
      </button>
    </div>
    <div v-if="model" class="selection" role="status">
      <div>
        <strong>{{ model.name }}</strong>
        <small
          >{{ formatFileSize(model.size) }} ·
          <span class="mono">{{ model.sha256.slice(0, 12) }}</span></small
        >
        <small v-if="model.duplicate || model.differentContent">{{ uploadResult(model) }}</small>
      </div>
      <button
        v-if="model.status === 'READY'"
        class="btn btn-ghost btn-sm"
        type="button"
        :aria-label="'取消选择 ' + model.name"
        :disabled="busy || disabled"
        @click="model = null"
      >
        <X :size="15" />
      </button>
    </div>
    <section v-if="open" class="temp-list" aria-label="我的可用暂存文件">
      <form class="picker-controls" @submit.prevent="find()">
        <input
          v-model="query"
          type="search"
          class="field-input"
          placeholder="搜索我的暂存文件"
          aria-label="搜索我的暂存文件"
        />
        <button class="btn btn-secondary btn-sm" type="submit">查找</button>
      </form>
      <p v-if="ready.phase.value === 'loading'" role="status">正在查询…</p>
      <p v-else-if="ready.error.value" role="alert">
        {{ ready.error.value.message }}
        <button class="btn btn-secondary btn-sm" type="button" @click="find(page)">重试</button>
      </p>
      <template v-else-if="ready.data.value?.items.length">
        <button
          v-for="file in ready.data.value.items"
          :key="file.id"
          type="button"
          class="file-choice"
          :disabled="busy || disabled"
          @click="select(file)"
        >
          <strong>{{ file.name }}</strong>
          <small
            >{{ formatFileSize(file.size) }} ·
            {{ formatDateTime(file.createdAt, user?.timezone) }} ·
            <span class="mono">{{ file.sha256.slice(0, 12) }}</span></small
          >
        </button>
        <div v-if="pageCount > 1" class="picker-controls">
          <button
            class="btn btn-ghost btn-sm"
            type="button"
            :disabled="page === 1"
            @click="find(page - 1)"
          >
            上一页
          </button>
          <span>{{ page }} / {{ pageCount }}</span>
          <button
            class="btn btn-ghost btn-sm"
            type="button"
            :disabled="page >= pageCount"
            @click="find(page + 1)"
          >
            下一页
          </button>
        </div>
      </template>
      <p v-else role="status">没有符合要求的暂存文件。文件通过校验后可在 24 小时内选用。</p>
    </section>
  </section>
</template>

<style scoped>
.picker {
  font-size: 13px;
  min-width: 0;
}
progress {
  width: 100%;
  height: 6px;
  accent-color: var(--accent);
}
.picker-controls {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.picker-controls input {
  flex: 1;
  min-width: 115px;
}
.picker-hint,
small,
.temp-list p {
  display: block;
  color: var(--ink-muted);
  font-size: 12px;
  margin: 6px 0 0;
}
.picker-error {
  color: var(--tone-danger-fg);
  margin-top: 6px;
}
.selection {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  margin-top: 9px;
  overflow-wrap: anywhere;
}
.temp-list {
  margin-top: 10px;
  padding: 10px;
  background: var(--bg-surface);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
}
.file-choice {
  display: block;
  width: 100%;
  padding: 10px 6px;
  border: 0;
  border-bottom: 1px solid var(--border-subtle);
  text-align: left;
  background: none;
  overflow-wrap: anywhere;
}
.file-choice:hover,
.file-choice:focus-visible {
  background: var(--accent-softer);
  color: var(--accent);
}
</style>
