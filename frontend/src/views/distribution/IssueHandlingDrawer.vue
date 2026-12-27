<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { fetchIssueHandling, processIssue, type IssueCommand } from '@/api/distribution';
import ErrorBanner from '@/components/common/ErrorBanner.vue';
import SlideDrawer from '@/components/common/SlideDrawer.vue';
import { useAsyncState } from '@/composables/useAsyncState';
import { requestConfirm } from '@/composables/useConfirm';
import { pushToast } from '@/composables/useToast';
import { useAuth } from '@/stores/auth';
import type { IssueHandling, IssueItem } from '@/types/domain';
import { formatErrorMessage } from '@/utils/errors';
import { formatDateTime } from '@/utils/format';
import {
  formatDateTimeInputInZone,
  parseDateTimeInZone,
  resolveTenantTimezone,
} from '@/utils/timezone';

const props = defineProps<{ item: IssueItem }>();
const emit = defineEmits<{ close: []; refresh: [] }>();
const { user } = useAuth();
const zone = computed(() => resolveTenantTimezone(user.value?.tenantTimezone));
const due = ref(formatDateTimeInputInZone(props.item.dueAt, zone.value));
const assignee = ref('');
const handling = useAsyncState<IssueHandling>();
const busy = ref(false);
const candidates = computed(
  () => handling.data.value?.candidates.filter((c) => c.id !== props.item.assigneeId) ?? [],
);
const selected = computed(() => candidates.value.find((c) => c.id === Number(assignee.value)));
const labels = { accept: '受理工单', transfer: '转交工单', resolve: '解决工单', close: '关闭工单' };
async function load() {
  const current = await handling.execute((signal) => fetchIssueHandling(props.item.id, signal));
  if (current && current.version !== props.item.version) {
    pushToast({ tone: 'warning', title: '工单已更新，请核对最新反馈后再处理' });
    emit('refresh');
  } else if (['ACCESS_DENIED', 'NOT_FOUND'].includes(handling.error.value?.code ?? ''))
    emit('refresh');
}
onMounted(load);

async function submit(action: IssueCommand['action']) {
  const item = props.item;
  if (busy.value || handling.data.value?.version !== item.version) return;
  const assignment = action === 'accept' || action === 'transfer';
  const internal = item.type === 'COPY' || item.type === 'CORRECTION';
  const target = selected.value;
  if (action === 'transfer' && !target) return;
  const dueAt = parseDateTimeInZone(due.value, zone.value);
  if (assignment && (!dueAt || formatDateTimeInputInZone(dueAt, zone.value) !== due.value)) {
    pushToast({ tone: 'warning', title: '请按企业时区填写有效的处理期限' });
    return;
  }
  busy.value = true;
  try {
    const result = await requestConfirm({
      title: labels[action] + ' #' + item.id,
      scopeSummary: assignment
        ? (action === 'transfer' ? target?.name : user.value?.name) +
          ' · ' +
          due.value.replace('T', ' ') +
          ' ' +
          zone.value
        : item.member + ' · ' + item.title,
      description: assignment
        ? '接手人仍需有处理权限。处理期限不影响员工的签收期限。'
        : internal
          ? '处置说明仅供内部复核，员工不会收到此备注。'
          : action === 'resolve'
            ? '处理结论将通知员工，授权、发放和签收记录保持不变。'
            : '关闭备注仅供内部复核，员工仍能看到原处理结论。',
      requireReason: true,
      reasonLabel:
        action === 'resolve'
          ? internal
            ? '内部处置结论'
            : '给员工的处理结论'
          : action === 'close'
            ? '内部关闭备注'
            : '处理说明',
      confirmText: labels[action],
    });
    if (!result.confirmed) return;
    const base = { version: item.version, reason: result.reason };
    if (action === 'accept' && dueAt) await processIssue(item.id, { ...base, action, dueAt });
    else if (action === 'transfer' && dueAt && target)
      await processIssue(item.id, { ...base, action, dueAt, assigneeId: target.id });
    else if (action === 'resolve' || action === 'close')
      await processIssue(item.id, { ...base, action });
    else return;
    pushToast({ tone: 'success', title: labels[action] + '成功' });
    emit('refresh');
  } catch (error) {
    const f = formatErrorMessage(error);
    pushToast({
      tone: 'danger',
      title: '工单处理失败',
      description: f.message,
      traceId: f.traceId,
    });
    if (['STALE_SNAPSHOT', 'ACCESS_DENIED', 'NOT_FOUND'].includes(f.code)) emit('refresh');
  } finally {
    busy.value = false;
  }
}
</script>

<template>
  <SlideDrawer
    open
    :title="'工单 #' + item.id + ' · ' + item.member"
    :subtitle="item.title"
    @close="!busy && emit('close')"
  >
    <ErrorBanner v-if="handling.error.value" v-bind="handling.error.value" @retry="load" />
    <p v-else-if="!handling.data.value" role="status">正在核对处理权限…</p>
    <section v-else class="handling">
      <p>{{ item.detail }}</p>
      <p v-if="item.resolution">处理结论 · {{ item.resolution }}</p>
      <p v-if="item.closeReason">关闭备注 · {{ item.closeReason }}</p>
      <template v-if="handling.data.value.canTransfer">
        <label>
          <span class="field-label">处理期限（企业时区 {{ zone }}）</span>
          <input
            v-model="due"
            type="datetime-local"
            class="field-input"
            aria-label="处理期限"
            :disabled="busy"
          />
        </label>
        <button
          v-if="item.status === 'OPEN'"
          class="btn btn-secondary"
          :disabled="busy || !due"
          @click="submit('accept')"
        >
          本人受理
        </button>
        <label v-if="candidates.length">
          <span class="field-label">转交给</span>
          <select v-model="assignee" class="field-select" aria-label="转交给" :disabled="busy">
            <option value="">选择有处理权限的成员</option>
            <option v-for="person in candidates" :key="person.id" :value="String(person.id)">
              {{ person.name }} · {{ person.employeeNo }}
            </option>
          </select>
        </label>
        <button
          v-if="candidates.length"
          class="btn btn-secondary"
          aria-label="确认转交"
          :disabled="busy || !selected || !due"
          @click="submit('transfer')"
        >
          转交工单
        </button>
      </template>
      <button
        v-if="item.canResolve"
        class="btn btn-primary"
        :disabled="busy"
        @click="submit('resolve')"
      >
        填写处理结果
      </button>
      <button
        v-if="item.status === 'RESOLVED'"
        class="btn btn-secondary"
        :disabled="busy"
        @click="submit('close')"
      >
        关闭工单
      </button>
      <strong>处理记录</strong>
      <div v-for="event in handling.data.value.events" :key="event.id">
        <strong>{{ event.action }} · {{ event.actor }}</strong>
        <div class="field-hint">
          {{ formatDateTime(event.createdAt, user?.timezone) }} · {{ event.detail }}
        </div>
        <p v-if="event.reason">{{ event.reason }}</p>
      </div>
      <p v-if="!handling.data.value.events.length" class="field-hint">暂无额外的处理记录</p>
    </section>
  </SlideDrawer>
</template>

<style scoped>
.handling {
  display: grid;
  gap: 14px;
  overflow-wrap: anywhere;
}
.handling p {
  white-space: pre-wrap;
}
</style>
