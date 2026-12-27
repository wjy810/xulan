<script setup lang="ts">
import { useToast } from '@/composables/useToast';
import { AlertCircle, AlertTriangle, CheckCircle2, Info, X } from 'lucide-vue-next';

const { toasts, dismissToast } = useToast();
</script>

<template>
  <Teleport to="body">
    <div class="toast-host" aria-live="polite">
      <div v-for="item in toasts" :key="item.id" class="toast-card" :class="`tone-${item.tone}`">
        <span class="toast-icon" aria-hidden="true">
          <CheckCircle2 v-if="item.tone === 'success'" :size="16" />
          <AlertTriangle v-else-if="item.tone === 'warning'" :size="16" />
          <AlertCircle v-else-if="item.tone === 'danger'" :size="16" />
          <Info v-else :size="16" />
        </span>
        <div class="toast-body">
          <div class="toast-title">{{ item.title }}</div>
          <div v-if="item.description" class="toast-desc">{{ item.description }}</div>
          <div v-if="item.traceId" class="toast-trace mono">追踪编号：{{ item.traceId }}</div>
        </div>
        <button
          type="button"
          class="toast-close"
          aria-label="关闭通知"
          @click="dismissToast(item.id)"
        >
          <X :size="14" />
        </button>
      </div>
    </div>
  </Teleport>
</template>

<style scoped>
.toast-host {
  position: fixed;
  top: 18px;
  right: 18px;
  z-index: 90;
  display: flex;
  flex-direction: column;
  gap: 10px;
  max-width: 380px;
  width: calc(100vw - 36px);
  pointer-events: none;
}

.toast-card {
  pointer-events: auto;
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 12px 14px;
  background: var(--bg-surface);
  border: 1px solid var(--border-default);
  border-radius: var(--radius-md);
  box-shadow: var(--shadow-md);
}

.toast-icon {
  margin-top: 2px;
  flex-shrink: 0;
}

.tone-success .toast-icon {
  color: var(--tone-success-fg);
}

.tone-warning .toast-icon {
  color: var(--tone-warning-fg);
}

.tone-danger .toast-icon {
  color: var(--tone-danger-fg);
}

.tone-info .toast-icon,
.tone-neutral .toast-icon {
  color: var(--accent);
}

.toast-body {
  flex: 1 1 auto;
  min-width: 0;
}

.toast-title {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--ink-primary);
}

.toast-desc {
  margin-top: 2px;
  font-size: 12.5px;
  color: var(--ink-secondary);
}

.toast-trace {
  margin-top: 4px;
  font-size: 11px;
  color: var(--ink-muted);
}

.toast-close {
  border: none;
  background: transparent;
  color: var(--ink-muted);
  padding: 2px;
  border-radius: 4px;
}

.toast-close:hover {
  background: var(--bg-hover);
  color: var(--ink-primary);
}
</style>
