<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, shallowRef, watch } from 'vue';
import PdfReading from './PdfReading.vue';
import { protectedContent } from '@/api/client';
import { AlertCircle, FileText, RefreshCw, RotateCcw, ZoomIn, ZoomOut } from 'lucide-vue-next';

const props = withDefaults(
  defineProps<{
    src: string;
    mime?: string | null;
    fileName?: string | null;
    previewable?: boolean;
    active?: boolean;
  }>(),
  {
    active: true,
    previewable: true,
  },
);

const emit = defineEmits<{
  loaded: [];
  error: [message: string];
  denied: [];
}>();

const status = ref<'loading' | 'ready' | 'error' | 'unsupported' | 'cleared'>('loading');
const blobUrl = ref<string | null>(null);
const videoUrl = ref('');
const player = ref<HTMLVideoElement>();
const pdfBytes = shallowRef<Uint8Array>();
const textContent = ref<string | null>(null);
const errorText = ref('');
const retrySeed = ref(0);
const zoom = ref(100);
const renderedNotified = ref(false);

let controller: AbortController | null = null;

const resolvedKind = computed<'pdf' | 'image' | 'video' | 'text' | 'unsupported'>(() => {
  if (props.previewable === false) return 'unsupported';
  const m = (props.mime ?? '').toLowerCase();
  const n = (props.fileName ?? '').toLowerCase();
  if (m.includes('pdf') || n.endsWith('.pdf')) return 'pdf';
  if (m.startsWith('image/') || /\.(png|jpe?g|webp|gif|svg)$/.test(n)) return 'image';
  if (m.startsWith('video/') || n.endsWith('.mp4')) return 'video';
  if (m.startsWith('text/') || /\.(txt|md|csv|json)$/.test(n)) return 'text';
  return 'unsupported';
});

function cleanup(): void {
  if (controller) {
    controller.abort();
    controller = null;
  }
  if (blobUrl.value) {
    URL.revokeObjectURL(blobUrl.value);
    blobUrl.value = null;
  }
  if (player.value) {
    player.value.pause();
    player.value.removeAttribute('src');
    player.value.load();
  }
  videoUrl.value = '';
  pdfBytes.value = undefined;
  textContent.value = null;
  renderedNotified.value = false;
}

function notifyRendered(): void {
  if (status.value !== 'ready' || renderedNotified.value || !props.active) return;
  renderedNotified.value = true;
  emit('loaded');
}

function handleRenderError(): void {
  cleanup();
  status.value = 'error';
  errorText.value = '文件渲染失败，请确认文件完整或稍后重试。';
  emit('error', errorText.value);
}

async function verifyPlayback(event: Event) {
  const request = controller;
  if (event.type === 'loadstart' && !renderedNotified.value) return;
  if (!request || request.signal.aborted || event.target !== player.value) return;
  // The media element hides HTTP status. A HEAD request rechecks the same grant
  // without recording a download or pretending any body was displayed.
  try {
    const response = await protectedContent(props.src, request.signal, 'HEAD');
    if (request.signal.aborted) return;
    if (response.ok && event.type !== 'error') return;
    if ([401, 403, 404, 409, 410].includes(response.status)) emit('denied');
  } catch {
    if (request.signal.aborted) return;
  }
  if (!request.signal.aborted) handleRenderError();
}

function adjustZoom(delta: number): void {
  zoom.value = Math.min(200, Math.max(50, zoom.value + delta));
}

async function loadContent(): Promise<void> {
  cleanup();
  zoom.value = 100;

  if (!props.active) {
    status.value = 'cleared';
    return;
  }
  if (!props.src) {
    status.value = 'error';
    errorText.value = '未找到有效的文件预览地址。';
    emit('error', errorText.value);
    return;
  }
  if (resolvedKind.value === 'unsupported') {
    status.value = 'unsupported';
    return;
  }

  status.value = 'loading';
  errorText.value = '';
  const request = new AbortController();
  controller = request;

  try {
    if (resolvedKind.value === 'video') {
      const url = new URL(props.src, window.location.href);
      if (url.origin !== window.location.origin || !url.pathname.startsWith('/api/'))
        throw new Error('受控地址无效');
      videoUrl.value = url.pathname + url.search;
      status.value = 'ready';
      return;
    }
    const res = await protectedContent(props.src, request.signal);
    if (request.signal.aborted) return;
    if (!res.ok) {
      let denied = [401, 403, 404, 410].includes(res.status);
      let msg = `文件加载失败（HTTP ${res.status}）`;
      try {
        const errJson = (await res.json()) as { message?: string; code?: string };
        if (request.signal.aborted) return;
        denied ||= errJson.code === 'GRANT_EXPIRED';
        if (errJson.message) msg = errJson.message;
      } catch {
        // 非 JSON 错误体按状态码提示
      }
      if (request.signal.aborted) return;
      if (denied) emit('denied');
      status.value = 'error';
      errorText.value = msg;
      emit('error', msg);
      return;
    }

    if (resolvedKind.value === 'text') {
      const text = await res.text();
      if (request.signal.aborted) return;
      textContent.value = text;
      status.value = 'ready';
      await nextTick();
      if (!request.signal.aborted) notifyRendered();
      return;
    }

    if (resolvedKind.value === 'pdf') {
      const content = new Uint8Array(await res.arrayBuffer());
      if (request.signal.aborted) return;
      pdfBytes.value = content;
      status.value = 'ready';
      return;
    }
    const blob = await res.blob();
    if (request.signal.aborted) return;
    blobUrl.value = URL.createObjectURL(blob);
    status.value = 'ready';
    // A response alone is not evidence of rendering.
  } catch (err) {
    if (request.signal.aborted || (err instanceof DOMException && err.name === 'AbortError')) {
      return;
    }
    status.value = 'error';
    errorText.value = '预览内容获取失败，请检查权限或网络连接后重试。';
    emit('error', errorText.value);
  }
}

watch(
  () => [props.src, props.mime, props.previewable, props.active, retrySeed.value],
  () => {
    void loadContent();
  },
  { immediate: true },
);

onBeforeUnmount(() => {
  cleanup();
});
</script>

<template>
  <div class="preview-pane">
    <div v-if="status === 'ready' && resolvedKind !== 'video'" class="preview-toolbar">
      <span class="toolbar-name">{{ fileName || '受控阅读件' }}</span>
      <div class="zoom-controls" aria-label="缩放控制">
        <button
          type="button"
          class="btn btn-ghost btn-sm"
          :disabled="zoom <= 50"
          aria-label="缩小"
          @click="adjustZoom(-25)"
        >
          <ZoomOut :size="15" />
        </button>
        <span class="zoom-label mono">{{ zoom }}%</span>
        <button
          type="button"
          class="btn btn-ghost btn-sm"
          :disabled="zoom >= 200"
          aria-label="放大"
          @click="adjustZoom(25)"
        >
          <ZoomIn :size="15" />
        </button>
        <button
          v-if="zoom !== 100"
          type="button"
          class="btn btn-ghost btn-sm"
          aria-label="重置缩放"
          @click="zoom = 100"
        >
          <RotateCcw :size="14" />
        </button>
      </div>
    </div>

    <div v-if="status === 'cleared'" class="preview-placeholder">
      <FileText :size="24" class="muted-icon" />
      <p class="placeholder-title">受控正文已清除</p>
      <p class="placeholder-hint">当前访问授权已失效或页面已关闭，正文内容已从本地内存中卸载。</p>
    </div>

    <div v-else-if="status === 'loading'" class="preview-placeholder">
      <div class="skeleton-bar" style="width: 180px; height: 14px" />
      <div class="skeleton-bar" style="width: 78%; height: 220px; margin-top: 14px" />
      <p class="placeholder-hint">正在按当前授权校验并加载受控文件…</p>
    </div>

    <div v-else-if="status === 'error'" class="preview-placeholder is-error" role="alert">
      <AlertCircle :size="26" class="err-icon" />
      <p class="placeholder-title">文件预览失败</p>
      <p class="placeholder-hint">{{ errorText }}</p>
      <button type="button" class="btn btn-secondary btn-sm" @click="retrySeed++">
        <RefreshCw :size="14" />
        <span>重新加载</span>
      </button>
    </div>

    <div v-else-if="status === 'unsupported'" class="preview-placeholder">
      <FileText :size="26" class="muted-icon" />
      <p class="placeholder-title">当前格式暂不支持浏览器内直接预览</p>
      <p class="placeholder-hint">
        系统不会自动回退至源稿或强制下载。如需正式签收，请由资料负责人补充 PDF / 图片 / MP4 阅读件。
      </p>
    </div>

    <div v-else class="preview-stage">
      <PdfReading
        v-if="resolvedKind === 'pdf' && pdfBytes"
        :key="src"
        :source="pdfBytes"
        :title="fileName || 'PDF 文件预览'"
        :zoom="zoom"
        @loaded="notifyRendered"
        @error="handleRenderError"
      />

      <div
        v-else-if="resolvedKind === 'image' && blobUrl"
        class="preview-image-wrap zoom-scroll-area"
      >
        <img
          :src="blobUrl"
          :alt="fileName || '图片预览'"
          class="preview-image"
          :style="{ width: `${zoom}%`, maxWidth: zoom > 100 ? 'none' : '100%' }"
          @load="notifyRendered"
          @error="handleRenderError"
        />
      </div>

      <video
        v-else-if="resolvedKind === 'video' && videoUrl"
        ref="player"
        :key="videoUrl"
        class="preview-video"
        :src="videoUrl"
        preload="auto"
        playsinline
        controls
        controlsList="nodownload"
        @loadeddata="notifyRendered"
        @loadstart="verifyPlayback"
        @seeking="verifyPlayback"
        @play="verifyPlayback"
        @error="verifyPlayback"
      />

      <div v-else-if="resolvedKind === 'text'" class="zoom-scroll-area">
        <pre class="preview-text" :style="{ fontSize: `${Math.round((13 * zoom) / 100)}px` }">{{
          textContent
        }}</pre>
      </div>
    </div>
  </div>
</template>

<style scoped>
.preview-pane {
  width: 100%;
  min-height: 440px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: #f4f6fa;
  overflow: hidden;
  display: flex;
  flex-direction: column;
}

.preview-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 8px 12px;
  background: var(--bg-surface);
  border-bottom: 1px solid var(--border-subtle);
}

.toolbar-name {
  font-size: 12.5px;
  font-weight: 500;
  color: var(--ink-secondary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.zoom-controls {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  flex-shrink: 0;
}

.zoom-label {
  min-width: 44px;
  text-align: center;
  font-size: 12px;
  color: var(--ink-primary);
}

.preview-placeholder {
  flex: 1 1 auto;
  min-height: 400px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  padding: 28px 20px;
  text-align: center;
}

.err-icon {
  color: var(--tone-danger-fg);
}

.muted-icon {
  color: var(--ink-muted);
}

.placeholder-title {
  margin: 10px 0 4px;
  font-weight: 600;
  color: var(--ink-primary);
}

.placeholder-hint {
  margin: 4px 0 14px;
  font-size: 13px;
  color: var(--ink-secondary);
  max-width: 420px;
}

.preview-stage {
  flex: 1 1 auto;
  display: flex;
  flex-direction: column;
  min-height: 400px;
}

.zoom-scroll-area {
  width: 100%;
  overflow: auto;
  -webkit-overflow-scrolling: touch;
}

.preview-image-wrap {
  padding: 16px;
  display: flex;
  align-items: flex-start;
  justify-content: safe center;
  background: #f1f4f9;
  min-height: 400px;
}

.preview-image {
  flex-shrink: 0;
  margin-inline: auto;
  height: auto;
  border-radius: 6px;
  box-shadow: var(--shadow-sm);
}

.preview-video {
  width: 100%;
  max-height: 540px;
  background: #0f172a;
}

.preview-text {
  margin: 0;
  padding: 18px 20px;
  background: #ffffff;
  color: var(--ink-primary);
  font-family: var(--font-mono);
  line-height: 1.65;
  white-space: pre-wrap;
  word-break: break-word;
  min-height: 400px;
  max-height: 620px;
}

@media (max-width: 640px) {
  .preview-pane,
  .preview-placeholder,
  .preview-stage {
    min-height: 360px;
  }
}
</style>
