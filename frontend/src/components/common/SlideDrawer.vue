<script setup lang="ts">
import { useModalFocus } from '@/composables/useModalFocus';
import { X } from 'lucide-vue-next';

const props = withDefaults(
  defineProps<{
    open: boolean;
    title: string;
    subtitle?: string;
    width?: string;
  }>(),
  {
    width: '540px',
  },
);

const emit = defineEmits<{
  close: [];
}>();

useModalFocus(
  () => props.open,
  () => emit('close'),
  '[autofocus], .drawer-body input:not(:disabled):not([type="hidden"]), .drawer-body textarea:not(:disabled), .drawer-body select:not(:disabled)',
);
</script>

<template>
  <Teleport to="body">
    <div
      v-if="open"
      ref="modal"
      tabindex="-1"
      class="drawer-backdrop"
      role="dialog"
      aria-modal="true"
      :aria-label="title"
      @click.self="emit('close')"
    >
      <aside class="drawer-panel" :style="{ maxWidth: width }">
        <header class="drawer-header">
          <div class="drawer-titles">
            <h2 class="drawer-title">{{ title }}</h2>
            <p v-if="subtitle" class="drawer-subtitle">{{ subtitle }}</p>
          </div>
          <button
            type="button"
            class="btn btn-ghost btn-sm icon-close"
            aria-label="关闭抽屉"
            @click="emit('close')"
          >
            <X :size="18" />
          </button>
        </header>
        <div class="drawer-body">
          <slot />
        </div>
        <footer v-if="$slots.footer" class="drawer-footer">
          <slot name="footer" />
        </footer>
      </aside>
    </div>
  </Teleport>
</template>

<style scoped>
.drawer-backdrop {
  position: fixed;
  inset: 0;
  z-index: 60;
  background: rgba(15, 23, 42, 0.34);
  display: flex;
  justify-content: flex-end;
}

.drawer-panel {
  width: 100%;
  height: 100%;
  background: var(--bg-surface);
  border-left: 1px solid var(--border-subtle);
  box-shadow: var(--shadow-lg);
  display: flex;
  flex-direction: column;
}

.drawer-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  padding: 18px 20px;
  border-bottom: 1px solid var(--border-subtle);
}

.drawer-title {
  margin: 0;
  font-size: 16px;
  font-weight: 600;
  color: var(--ink-primary);
}

.drawer-subtitle {
  margin: 3px 0 0;
  font-size: 12.5px;
  color: var(--ink-secondary);
}

.icon-close {
  padding: 0 6px;
}

.drawer-body {
  flex: 1 1 auto;
  overflow-y: auto;
  padding: 20px;
}

.drawer-footer {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: flex-end;
  gap: 10px;
  padding: 14px 20px;
  border-top: 1px solid var(--border-subtle);
  background: var(--bg-sidebar);
}
</style>
