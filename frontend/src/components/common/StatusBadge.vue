<script setup lang="ts">
import type { BadgeTone } from '@/types/domain';
import { AlertCircle, AlertTriangle, CheckCircle2, Circle, Info } from 'lucide-vue-next';

withDefaults(
  defineProps<{
    tone?: BadgeTone;
    label: string;
    showIcon?: boolean;
  }>(),
  {
    tone: 'neutral',
    showIcon: true,
  },
);
</script>

<template>
  <span class="status-badge" :class="`tone-${tone}`">
    <template v-if="showIcon">
      <CheckCircle2 v-if="tone === 'success'" class="badge-icon" :size="13" aria-hidden="true" />
      <AlertTriangle
        v-else-if="tone === 'warning'"
        class="badge-icon"
        :size="13"
        aria-hidden="true"
      />
      <AlertCircle v-else-if="tone === 'danger'" class="badge-icon" :size="13" aria-hidden="true" />
      <Info v-else-if="tone === 'info'" class="badge-icon" :size="13" aria-hidden="true" />
      <Circle v-else class="badge-icon" :size="10" aria-hidden="true" />
    </template>
    <span>{{ label }}</span>
  </span>
</template>

<style scoped>
.status-badge {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 2px 9px;
  border-radius: var(--radius-pill);
  border: 1px solid transparent;
  font-size: 12px;
  font-weight: 500;
  line-height: 1.5;
  white-space: nowrap;
}

.badge-icon {
  flex-shrink: 0;
}

.tone-neutral {
  color: var(--tone-neutral-fg);
  background: var(--tone-neutral-bg);
  border-color: var(--tone-neutral-border);
}

.tone-info {
  color: var(--tone-info-fg);
  background: var(--tone-info-bg);
  border-color: var(--tone-info-border);
}

.tone-success {
  color: var(--tone-success-fg);
  background: var(--tone-success-bg);
  border-color: var(--tone-success-border);
}

.tone-warning {
  color: var(--tone-warning-fg);
  background: var(--tone-warning-bg);
  border-color: var(--tone-warning-border);
}

.tone-danger {
  color: var(--tone-danger-fg);
  background: var(--tone-danger-bg);
  border-color: var(--tone-danger-border);
}
</style>
