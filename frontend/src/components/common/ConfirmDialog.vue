<script setup lang="ts">
import { ref, watch } from 'vue';
import { useModalFocus } from '@/composables/useModalFocus';
import { AlertTriangle, X } from 'lucide-vue-next';
import { resolveConfirm, useConfirmDialogState } from '@/composables/useConfirm';

const state = useConfirmDialogState();
const reason = ref('');
const reasonError = ref('');

const modal = useModalFocus(
  () => state.open,
  handleCancel,
  '#confirm-reason-input, .confirm-foot .btn-secondary',
);

function handleCancel(): void {
  reason.value = '';
  reasonError.value = '';
  resolveConfirm({ confirmed: false, reason: '' });
}

function handleConfirm(): void {
  const trimmed = reason.value.trim();
  if (state.options.requireReason && !trimmed) {
    reasonError.value = '请填写操作原因后再继续。';
    modal.value?.querySelector<HTMLElement>('#confirm-reason-input')?.focus();
    return;
  }
  reason.value = '';
  reasonError.value = '';
  resolveConfirm({ confirmed: true, reason: trimmed });
}

watch(
  () => state.options,
  () => {
    reason.value = '';
    reasonError.value = '';
  },
);
</script>

<template>
  <Teleport to="body">
    <div
      v-if="state.open"
      class="confirm-backdrop"
      ref="modal"
      tabindex="-1"
      role="dialog"
      aria-modal="true"
      :aria-label="state.options.title"
      @click.self="handleCancel"
    >
      <div class="confirm-dialog">
        <div class="confirm-head">
          <div class="confirm-title-wrap">
            <span v-if="state.options.danger" class="confirm-warn-icon" aria-hidden="true">
              <AlertTriangle :size="18" />
            </span>
            <h2 class="confirm-title">{{ state.options.title }}</h2>
          </div>
          <button
            type="button"
            class="btn btn-ghost btn-sm"
            aria-label="关闭对话框"
            @click="handleCancel"
          >
            <X :size="16" />
          </button>
        </div>

        <div class="confirm-body">
          <p class="confirm-desc">{{ state.options.description }}</p>

          <div
            v-if="
              state.options.scopeSummary ||
              state.options.affectedCount !== undefined ||
              state.options.impactNote
            "
            class="confirm-scope-box"
          >
            <div v-if="state.options.scopeSummary" class="scope-row">
              <span class="scope-label">作用范围</span>
              <span class="scope-val">{{ state.options.scopeSummary }}</span>
            </div>
            <div v-if="state.options.affectedCount !== undefined" class="scope-row">
              <span class="scope-label">影响数量</span>
              <span class="scope-val tabular-nums">{{ state.options.affectedCount }} 项</span>
            </div>
            <div v-if="state.options.impactNote" class="scope-row">
              <span class="scope-label">影响说明</span>
              <span class="scope-val">{{ state.options.impactNote }}</span>
            </div>
          </div>

          <div v-if="state.options.requireReason" class="reason-block">
            <label class="field-label" for="confirm-reason-input">
              <span>{{ state.options.reasonLabel || '操作原因' }}</span>
              <span class="field-required">*</span>
            </label>
            <textarea
              id="confirm-reason-input"
              :aria-invalid="Boolean(reasonError)"
              :aria-describedby="reasonError ? 'confirm-reason-error' : undefined"
              maxlength="500"
              v-model="reason"
              class="field-textarea"
              :class="{ 'is-error': Boolean(reasonError) }"
              :placeholder="state.options.reasonPlaceholder"
              rows="3"
              @input="reasonError = ''"
            />
            <div v-if="reasonError" id="confirm-reason-error" role="alert" class="field-error">
              {{ reasonError }}
            </div>
          </div>
        </div>

        <div class="confirm-foot">
          <button type="button" class="btn btn-secondary" @click="handleCancel">
            {{ state.options.cancelText || '取消' }}
          </button>
          <button
            type="button"
            class="btn"
            :class="state.options.danger ? 'btn-danger' : 'btn-primary'"
            @click="handleConfirm"
          >
            {{ state.options.confirmText || '确认执行' }}
          </button>
        </div>
      </div>
    </div>
  </Teleport>
</template>

<style scoped>
.confirm-backdrop {
  position: fixed;
  inset: 0;
  z-index: 80;
  background: rgba(15, 23, 42, 0.42);
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 16px;
}

.confirm-dialog {
  width: 100%;
  max-width: 480px;
  max-height: calc(100dvh - 32px);
  background: var(--bg-surface);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-lg);
  box-shadow: var(--shadow-lg);
  overflow: auto;
}

.confirm-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 16px 20px;
  border-bottom: 1px solid var(--border-subtle);
}

.confirm-title-wrap {
  display: flex;
  align-items: center;
  gap: 8px;
}

.confirm-warn-icon {
  color: var(--tone-danger-fg);
  display: inline-flex;
}

.confirm-title {
  margin: 0;
  font-size: 16px;
  font-weight: 600;
  color: var(--ink-primary);
}

.confirm-body {
  padding: 18px 20px;
}

.confirm-desc {
  margin: 0;
  font-size: 13.5px;
  color: var(--ink-secondary);
}

.confirm-scope-box {
  margin-top: 14px;
  padding: 12px 14px;
  background: var(--bg-subtle);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.scope-row {
  display: flex;
  gap: 10px;
  font-size: 12.5px;
}

.scope-label {
  width: 64px;
  flex-shrink: 0;
  color: var(--ink-muted);
}

.scope-val {
  min-width: 0;
  overflow-wrap: anywhere;
  color: var(--ink-primary);
  font-weight: 500;
}

.reason-block {
  margin-top: 14px;
}

.confirm-foot {
  display: flex;
  justify-content: flex-end;
  gap: 10px;
  padding: 14px 20px;
  background: var(--bg-sidebar);
  border-top: 1px solid var(--border-subtle);
}
</style>
