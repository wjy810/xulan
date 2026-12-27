<script setup lang="ts">
defineProps<{
  title: string;
  subtitle?: string;
  code?: string;
}>();
</script>

<template>
  <header class="page-header" :data-page-code="code">
    <div class="page-header-main">
      <div class="page-title-row">
        <h1 class="page-title">{{ title }}</h1>
        <span v-if="code && !/^[AB]\d{2}(?:\D|$)/.test(code)" class="page-code mono">{{
          code
        }}</span>
      </div>
      <p v-if="subtitle" class="page-subtitle">{{ subtitle }}</p>
    </div>
    <div v-if="$slots.actions" class="page-actions">
      <slot name="actions" />
    </div>
  </header>
</template>

<style scoped>
.page-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 18px;
  flex-wrap: wrap;
}

.page-header-main {
  min-width: 0;
}

.page-title-row {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.page-title {
  margin: 0;
  font-size: 23px;
  font-weight: 700;
  letter-spacing: -0.01em;
  color: var(--ink-primary);
  line-height: 1.3;
}

.page-code {
  font-size: 11.5px;
  font-weight: 600;
  color: var(--accent);
  background: var(--accent-soft);
  border: 1px solid var(--accent-border);
  border-radius: var(--radius-pill);
  padding: 1px 8px;
}

.page-subtitle {
  margin: 5px 0 0;
  font-size: 13.5px;
  color: var(--ink-muted);
}

.page-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
</style>
