<script setup lang="ts">
import { AlertCircle, RefreshCw } from 'lucide-vue-next';

withDefaults(
  defineProps<{
    title?: string;
    message: string;
    code?: string;
    actionHint?: string;
    traceId?: string;
    retryable?: boolean;
  }>(),
  {
    title: '加载失败',
    retryable: true,
  },
);

defineEmits<{
  retry: [];
}>();
</script>

<template>
  <div class="error-banner" role="alert">
    <div class="error-icon-wrap" aria-hidden="true">
      <AlertCircle :size="18" />
    </div>
    <div class="error-body">
      <div class="error-head">
        <strong class="error-title">{{ title }}</strong>
        <span v-if="code" class="error-code mono">{{ code }}</span>
      </div>
      <p class="error-message">{{ message }}</p>
      <p v-if="actionHint" class="error-hint">{{ actionHint }}</p>
      <div v-if="traceId" class="error-meta mono">追踪编号：{{ traceId }}</div>
    </div>
    <div v-if="retryable" class="error-actions">
      <button type="button" class="btn btn-secondary btn-sm" @click="$emit('retry')">
        <RefreshCw :size="14" />
        <span>重试</span>
      </button>
    </div>
  </div>
</template>

<style scoped>
.error-banner {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  padding: 14px 16px;
  background: var(--tone-danger-bg);
  border: 1px solid var(--tone-danger-border);
  border-radius: var(--radius-md);
  color: var(--ink-primary);
}

.error-icon-wrap {
  color: var(--tone-danger-fg);
  padding-top: 2px;
  flex-shrink: 0;
}

.error-body {
  flex: 1 1 auto;
  min-width: 0;
}

.error-head {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.error-title {
  font-size: 13.5px;
  color: var(--tone-danger-fg);
}

.error-code {
  font-size: 11px;
  color: var(--tone-danger-fg);
  background: rgba(190, 18, 60, 0.08);
  padding: 1px 6px;
  border-radius: 4px;
}

.error-message {
  margin: 4px 0 0;
  font-size: 13px;
  color: var(--ink-primary);
}

.error-hint {
  margin: 4px 0 0;
  font-size: 12.5px;
  color: var(--ink-secondary);
}

.error-meta {
  margin-top: 6px;
  font-size: 11.5px;
  color: var(--ink-muted);
}

.error-actions {
  flex-shrink: 0;
}
</style>
