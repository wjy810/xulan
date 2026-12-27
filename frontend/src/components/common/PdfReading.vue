<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue';
import type { PDFDocumentLoadingTask, PDFDocumentProxy, RenderTask } from 'pdfjs-dist';

const props = defineProps<{ source: Uint8Array; title: string; zoom: number }>();
const emit = defineEmits<{ loaded: []; error: [] }>();
const page = ref(1);
const total = ref(0);
const viewport = ref<HTMLDivElement>();
const canvas = ref<HTMLCanvasElement>();
const loading = ref(true);
let task: PDFDocumentLoadingTask | undefined;
let documentRef: PDFDocumentProxy | undefined;
let renderTask: RenderTask | undefined;
let resize: ResizeObserver | undefined;
let width = 0;
let generation = 0;
let destroyed = false;

async function render() {
  if (!documentRef || !canvas.value || !viewport.value || destroyed) return;
  const current = ++generation;
  loading.value = true;
  renderTask?.cancel();
  try {
    const sheet = await documentRef.getPage(page.value);
    if (current !== generation || destroyed || !canvas.value || !viewport.value) return;
    const element = canvas.value;
    const rect = sheet.getViewport({ scale: 1 });
    const cssWidth = (Math.max(1, viewport.value.clientWidth) * props.zoom) / 100;
    const cssHeight = (cssWidth * rect.height) / rect.width;
    // Cap backing pixels, independent of CSS zoom and device DPI.
    const ratio = Math.min(
      window.devicePixelRatio || 1,
      2,
      Math.sqrt(6_000_000 / (cssWidth * cssHeight)),
      8192 / Math.max(cssWidth, cssHeight),
    );
    const scaled = sheet.getViewport({ scale: (cssWidth * ratio) / rect.width });
    element.width = Math.max(1, Math.ceil(scaled.width));
    element.height = Math.max(1, Math.ceil(scaled.height));
    element.style.width = cssWidth + 'px';
    element.style.height = cssHeight + 'px';
    renderTask = sheet.render({ canvas: element, viewport: scaled });
    await renderTask.promise;
    if (current !== generation || destroyed) return;
    loading.value = false;
    emit('loaded');
  } catch {
    if (current === generation && !destroyed) emit('error');
  }
}

onMounted(async () => {
  try {
    const [pdf, worker] = await Promise.all([
      import('pdfjs-dist/legacy/build/pdf.mjs'),
      import('pdfjs-dist/legacy/build/pdf.worker.min.mjs?url'),
    ]);
    if (destroyed) return;
    pdf.GlobalWorkerOptions.workerSrc = worker.default;
    const root = new URL(
      import.meta.env.DEV ? '/node_modules/pdfjs-dist/' : '/pdfjs/',
      window.location.origin,
    ).href;
    task = pdf.getDocument({
      data: props.source,
      cMapUrl: root + 'cmaps/',
      cMapPacked: true,
      standardFontDataUrl: root + 'standard_fonts/',
      iccUrl: root + 'iccs/',
      wasmUrl: root + 'wasm/',
      enableXfa: false,
      stopAtErrors: true,
    });
    documentRef = await task.promise;
    if (destroyed || !viewport.value) return;
    total.value = documentRef.numPages;
    width = viewport.value.clientWidth;
    resize = new ResizeObserver(() => {
      const next = viewport.value?.clientWidth ?? 0;
      if (next > 0 && width !== next) {
        width = next;
        void render();
      }
    });
    resize.observe(viewport.value);
    await render();
  } catch {
    if (!destroyed) emit('error');
  }
});
watch([page, () => props.zoom], () => {
  if (viewport.value) viewport.value.scrollTop = 0;
  void render();
});
onBeforeUnmount(() => {
  destroyed = true;
  generation++;
  resize?.disconnect();
  renderTask?.cancel();
  if (canvas.value) canvas.value.width = canvas.value.height = 0;
  void task?.destroy().catch(() => {});
});
</script>
<template>
  <nav class="pdf-nav" aria-label="PDF 翻页">
    <button
      class="btn btn-secondary btn-sm"
      type="button"
      :disabled="loading || page <= 1"
      @click="page--"
    >
      上一页
    </button>
    <span role="status">{{ loading ? '正在渲染…' : `第 ${page} / ${total} 页` }}</span>
    <button
      class="btn btn-secondary btn-sm"
      type="button"
      :disabled="loading || page >= total"
      @click="page++"
    >
      下一页
    </button>
  </nav>
  <div ref="viewport" class="pdf-scroll" tabindex="0" :aria-label="title" :aria-busy="loading">
    <canvas ref="canvas" :aria-label="`${title} 第 ${page} 页`" role="img"></canvas>
  </div>
</template>
<style scoped>
.pdf-nav {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 12px;
  padding: 8px;
}
.pdf-scroll {
  width: 100%;
  height: clamp(340px, 67vh, 800px);
  overflow: auto;
  scrollbar-gutter: stable;
}
canvas {
  display: block;
  margin-inline: auto;
  background: white;
}
</style>
