<script setup lang="ts">
import { computed } from 'vue';
import { ChevronLeft, ChevronRight } from 'lucide-vue-next';

const props = withDefaults(
  defineProps<{
    page: number;
    size: number;
    total: number;
  }>(),
  {},
);

const emit = defineEmits<{
  'update:page': [page: number];
  'update:size': [size: number];
}>();

const totalPages = computed(() => Math.max(1, Math.ceil(props.total / Math.max(1, props.size))));

function go(target: number): void {
  const clamped = Math.min(Math.max(1, target), totalPages.value);
  if (clamped !== props.page) {
    emit('update:page', clamped);
  }
}

function handleSizeChange(event: Event): void {
  const val = Number((event.target as HTMLSelectElement).value);
  if (Number.isFinite(val) && val > 0) {
    emit('update:size', val);
    emit('update:page', 1);
  }
}
</script>

<template>
  <div class="pagination-bar">
    <div class="pagination-info tabular-nums">
      共 <strong>{{ total }}</strong> 条 · 第 {{ page }} / {{ totalPages }} 页
    </div>
    <div class="pagination-controls">
      <label class="size-label">
        <span>每页</span>
        <select class="field-select size-select" :value="size" @change="handleSizeChange">
          <option :value="20">20</option>
          <option :value="50">50</option>
          <option :value="100">100</option>
        </select>
      </label>
      <button
        type="button"
        class="btn btn-secondary btn-sm"
        :disabled="page <= 1"
        aria-label="上一页"
        @click="go(page - 1)"
      >
        <ChevronLeft :size="15" />
        <span>上一页</span>
      </button>
      <button
        type="button"
        class="btn btn-secondary btn-sm"
        :disabled="page >= totalPages"
        aria-label="下一页"
        @click="go(page + 1)"
      >
        <span>下一页</span>
        <ChevronRight :size="15" />
      </button>
    </div>
  </div>
</template>

<style scoped>
.pagination-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 12px 16px;
  border-top: 1px solid var(--border-subtle);
  flex-wrap: wrap;
}

.pagination-info {
  font-size: 12.5px;
  color: var(--ink-secondary);
}

.pagination-controls {
  display: flex;
  align-items: center;
  gap: 8px;
}

.size-label {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12.5px;
  color: var(--ink-secondary);
}

.size-select {
  width: 68px;
  height: 30px;
  padding: 0 8px;
  font-size: 12.5px;
}
</style>
