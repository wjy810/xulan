<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue';
import { fetchAssetDetail, reassignTranslation } from '@/api/assets';
import SlideDrawer from '@/components/common/SlideDrawer.vue';
import { pushToast } from '@/composables/useToast';
import { useAuth } from '@/stores/auth';
import type { Assignee, TranslationItem } from '@/types/domain';
import { formatErrorMessage } from '@/utils/errors';
import { formatLanguageLabel } from '@/utils/format';
import {
  formatDateTimeInputInZone,
  parseDateTimeInZone,
  resolveTenantTimezone,
} from '@/utils/timezone';

const props = defineProps<{ task: TranslationItem }>();
const emit = defineEmits<{ close: []; refresh: [] }>();
const { user } = useAuth();
const zone = resolveTenantTimezone(user.value?.tenantTimezone);
const translators = ref<Assignee[]>([]);
const proofreaders = ref<Assignee[]>([]);
const loading = ref(true);
const busy = ref(false);
const error = ref('');
const stale = ref(false);
const cancel = new AbortController();
const form = reactive({
  translatorId: 0,
  proofreaderId: 0,
  due: formatDateTimeInputInZone(props.task.dueAt, zone),
  reason: '',
});
const unchanged = computed(
  () =>
    form.translatorId === props.task.translatorId &&
    form.proofreaderId === props.task.proofreaderId,
);

async function loadPeople() {
  error.value = '';
  loading.value = true;
  try {
    const { assignees } = await fetchAssetDetail(props.task.assetId, cancel.signal);
    if (!assignees) {
      error.value = '你已无权改派此任务，请刷新任务列表。';
      return;
    }
    translators.value = assignees.translate;
    proofreaders.value = assignees.proofread;
    form.translatorId = translators.value.find((p) => p.id === props.task.translatorId)?.id ?? 0;
    form.proofreaderId = proofreaders.value.find((p) => p.id === props.task.proofreaderId)?.id ?? 0;
  } catch (e) {
    if (!cancel.signal.aborted) error.value = formatErrorMessage(e).message;
  } finally {
    loading.value = false;
  }
}
function close() {
  if (!busy.value) emit('close');
}
async function submit() {
  if (loading.value || busy.value || stale.value || !props.task.canReassign) return;
  const { translatorId, proofreaderId } = form;
  const dueAt =
    form.due === formatDateTimeInputInZone(props.task.dueAt, zone)
      ? props.task.dueAt
      : parseDateTimeInZone(form.due, zone);
  if (!translatorId || !proofreaderId || translatorId === proofreaderId || unchanged.value) {
    error.value = '请指定接替人，译员与校对人须为不同人员。';
    return;
  }
  if (!dueAt || !form.reason.trim()) {
    error.value = '请填写截止时间和改派原因。';
    return;
  }
  busy.value = true;
  error.value = '';
  try {
    await reassignTranslation(props.task.id, {
      version: props.task.version,
      translatorId,
      proofreaderId,
      dueAt,
      reason: form.reason.trim(),
    });
    emit('refresh');
    emit('close');
    pushToast({ tone: 'success', title: '任务已改派，接替人可继续使用原草稿' });
  } catch (e) {
    const failure = formatErrorMessage(e);
    stale.value = ['STALE_SNAPSHOT', 'VERSION_CONFLICT', 'STALE_VERSION'].includes(failure.code);
    error.value = failure.message;
    if (stale.value) emit('refresh');
  } finally {
    busy.value = false;
  }
}
onMounted(loadPeople);
onBeforeUnmount(() => cancel.abort());
</script>
<template>
  <SlideDrawer
    :open="true"
    title="改派翻译任务"
    :subtitle="`${task.title} · V${task.revisionNo} · ${formatLanguageLabel(task.language)}`"
    @close="close"
  >
    <p>
      当前译员 {{ task.translator }}，校对人
      {{ task.proofreader }}。改派会保留草稿和退回意见，原处理人将失去对应任务权限。
    </p>
    <p v-if="loading" role="status">正在核对人员资格…</p>
    <p v-if="error" role="alert">{{ error }}</p>
    <button
      v-if="!loading && error && !translators.length"
      class="btn btn-secondary"
      type="button"
      @click="loadPeople"
    >
      重试
    </button>
    <form v-if="!loading" id="handover-form" @submit.prevent="submit">
      <label for="next-translator">译员</label>
      <select id="next-translator" v-model.number="form.translatorId" class="field-select" required>
        <option disabled :value="0">请选择在岗译员</option>
        <option v-for="p in translators" :key="p.id" :value="p.id">
          {{ p.name }} · {{ p.employeeNo }} {{ p.department }}
        </option>
      </select>
      <label for="next-proofreader">校对人</label>
      <select
        id="next-proofreader"
        v-model.number="form.proofreaderId"
        class="field-select"
        required
      >
        <option disabled :value="0">请选择在岗校对人</option>
        <option
          v-for="p in proofreaders"
          :key="p.id"
          :value="p.id"
          :disabled="p.id === form.translatorId"
        >
          {{ p.name }} · {{ p.employeeNo }} {{ p.department }}
        </option>
      </select>
      <label for="handover-due">新截止时间（企业时区 {{ zone }}）</label>
      <input
        id="handover-due"
        v-model="form.due"
        class="field-input"
        type="datetime-local"
        required
      />
      <label for="handover-reason">改派原因</label>
      <textarea
        id="handover-reason"
        v-model="form.reason"
        class="field-textarea"
        maxlength="500"
        rows="3"
        required
      ></textarea>
      <p v-if="stale" role="status">任务已变更。请关闭并重新打开，核对最新处理人与稿件。</p>
      <p v-else-if="!translators.length || !proofreaders.length" role="status">
        没有足够的合格人员，请先核对在岗状态和角色范围。
      </p>
    </form>
    <template #footer>
      <button type="button" class="btn btn-secondary" :disabled="busy" @click="close">取消</button>
      <button
        type="submit"
        form="handover-form"
        class="btn btn-primary"
        :disabled="
          loading ||
          busy ||
          stale ||
          !form.translatorId ||
          !form.proofreaderId ||
          unchanged ||
          form.translatorId === form.proofreaderId
        "
      >
        确认改派
      </button>
    </template>
  </SlideDrawer>
</template>
<style scoped>
form {
  display: grid;
  gap: 10px;
  margin-top: 16px;
}
[role='alert'] {
  color: var(--danger);
}
</style>
