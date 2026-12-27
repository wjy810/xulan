<script setup lang="ts">
import type { BadgeTone } from '@/types/domain';
import { ArrowUpRight } from 'lucide-vue-next';

const props = withDefaults(
  defineProps<{
    label: string;
    value: string | number;
    caption?: string;
    tone?: BadgeTone;
    clickable?: boolean;
    active?: boolean;
  }>(),
  {
    tone: 'neutral',
    clickable: false,
    active: false,
  },
);

const emit = defineEmits<{
  click: [];
}>();

function handleClick(): void {
  if (props.clickable) {
    emit('click');
  }
}
</script>

<template>
  <component
    :is="clickable ? 'button' : 'div'"
    :type="clickable ? 'button' : undefined"
    class="metric-card"
    :class="[`tone-${tone}`, { 'is-clickable': clickable, 'is-active': active }]"
    @click="handleClick"
  >
    <div class="metric-top">
      <span class="metric-label">{{ label }}</span>
      <ArrowUpRight v-if="clickable" :size="15" class="metric-arrow" aria-hidden="true" />
    </div>
    <div class="metric-value tabular-nums">{{ value }}</div>
    <div v-if="caption" class="metric-caption">{{ caption }}</div>
  </component>
</template>

<style scoped>
.metric-card {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  text-align: left;
  width: 100%;
  padding: 15px 16px;
  background: var(--bg-surface);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  box-shadow: var(--shadow-xs);
  transition:
    border-color 0.14s ease,
    box-shadow 0.14s ease,
    transform 0.14s ease;
}

.metric-card.is-clickable:hover {
  border-color: var(--accent-border);
  box-shadow: var(--shadow-sm);
  transform: translateY(-1px);
}

.metric-card.is-active {
  border-color: var(--accent);
  background: var(--accent-softer);
}

.metric-top {
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.metric-label {
  font-size: 12.5px;
  font-weight: 500;
  color: var(--ink-secondary);
}

.metric-arrow {
  color: var(--ink-muted);
}

.metric-value {
  margin-top: 8px;
  font-size: 25px;
  font-weight: 700;
  line-height: 1.15;
  color: var(--ink-primary);
}

.tone-info .metric-value {
  color: var(--accent);
}

.tone-success .metric-value {
  color: var(--tone-success-fg);
}

.tone-warning .metric-value {
  color: var(--tone-warning-fg);
}

.tone-danger .metric-value {
  color: var(--tone-danger-fg);
}

.metric-caption {
  margin-top: 6px;
  font-size: 12px;
  color: var(--ink-muted);
}
</style>
