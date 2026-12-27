<script setup lang="ts">
import { onMounted, onBeforeUnmount, ref, watch } from 'vue';
import {
  fetchMemberRoles,
  previewMemberRoles,
  updateMemberRoles,
  type MemberListItem,
  type RoleGrant,
  type RoleImpact,
} from '@/api/org';
import SlideDrawer from '@/components/common/SlideDrawer.vue';
import { requestConfirm } from '@/composables/useConfirm';
import { pushToast } from '@/composables/useToast';
import { useAuth } from '@/stores/auth';
import { useGlobalOptions } from '@/stores/options';
import { formatErrorMessage } from '@/utils/errors';
import {
  parseDateTimeInZone,
  formatDateTimeInputInZone,
  resolveTenantTimezone,
} from '@/utils/timezone';

const props = defineProps<{ member: MemberListItem }>();
const emit = defineEmits<{ close: []; saved: [] }>();
const { options } = useGlobalOptions();
const { user } = useAuth();
const zone = resolveTenantTimezone(user.value?.tenantTimezone);
const busy = ref(false);
const error = ref('');
const baseline = ref('');
const reason = ref('');
const rows = ref<(RoleGrant & { local: string; key: number })[]>([]);
const review = ref<RoleImpact | null>(null);
let key = 0;
const initial = ref('');
const abort = new AbortController();

function describe(g: RoleGrant) {
  const role = options.value?.roles.find((r) => r.code === g.code)?.name || g.code;
  const dept =
    g.scopeId === 0
      ? '全企业'
      : options.value?.departments.find((d) => d.id === g.scopeId)?.name || '原部门已停用';
  const end = formatDateTimeInputInZone(g.expiresAt, zone);
  return [role, dept, end ? end.replace('T', ' ') : '长期有效'].join(' · ');
}
function add(g?: RoleGrant) {
  rows.value.push({
    ...(g ?? { code: '', scopeId: props.member.departmentId, expiresAt: null }),
    key: ++key,
    local: formatDateTimeInputInZone(g?.expiresAt, zone),
  });
}
function dirty() {
  return baseline.value && (JSON.stringify(rows.value) !== initial.value || !!reason.value);
}
async function discard() {
  if (!dirty()) return true;
  return (
    await requestConfirm({
      title: '放弃未保存的角色变更？',
      description: '已生效的授权将保持不变。',
      confirmText: '放弃变更',
    })
  ).confirmed;
}
async function close() {
  if (!busy.value && (await discard())) emit('close');
}
async function load() {
  if (busy.value || !(await discard())) return;
  busy.value = true;
  error.value = '';
  try {
    const current = await fetchMemberRoles(props.member.id, abort.signal);
    rows.value = [];
    current.grants.forEach(add);
    baseline.value = current.baseline;
    initial.value = JSON.stringify(rows.value);
    reason.value = '';
    review.value = null;
  } catch (e) {
    error.value = formatErrorMessage(e).message;
  } finally {
    busy.value = false;
  }
}
watch(
  rows,
  () => {
    review.value = null;
  },
  { deep: true, flush: 'sync' },
);
async function submit() {
  if (busy.value || !baseline.value) return;
  busy.value = true;
  error.value = '';
  try {
    const grants = rows.value.map(({ code, scopeId, local, expiresAt }) => {
      const original = formatDateTimeInputInZone(expiresAt, zone);
      const end = local === original ? expiresAt : parseDateTimeInZone(local, zone);
      if (local && (!end || formatDateTimeInputInZone(end, zone) !== local))
        throw new Error('请按企业时区填写有效的到期时间');
      return { code, scopeId, expiresAt: end };
    });
    const data = { grants, baseline: baseline.value };
    if (!review.value) {
      review.value = await previewMemberRoles(props.member.id, data);
      return;
    }
    if (!reason.value.trim()) return;
    await updateMemberRoles(props.member.id, {
      ...data,
      impactHash: review.value.impactHash,
      reason: reason.value.trim(),
    });
    pushToast({ tone: 'success', title: '业务角色已更新' });
    emit('saved');
  } catch (e) {
    review.value = null;
    error.value = formatErrorMessage(e).message;
  } finally {
    busy.value = false;
  }
}
onMounted(load);
onBeforeUnmount(() => abort.abort());
</script>

<template>
  <SlideDrawer
    open
    :title="'分配业务角色 · ' + member.name"
    :subtitle="'部门范围包含下级。期限按 ' + zone + ' 录入，留空长期有效。'"
    width="640px"
    @close="close"
  >
    <div class="form-stack">
      <div v-if="error" role="alert">
        {{ error }}
        <button class="btn btn-secondary btn-sm" :disabled="busy" @click="load">重新加载</button>
      </div>
      <p v-if="!baseline && busy" role="status">正在加载授权…</p>
      <template v-if="baseline">
        <fieldset v-for="(g, index) in rows" :key="g.key" class="grant-row" :disabled="busy">
          <legend>授权 {{ index + 1 }}</legend>
          <label
            >角色
            <select
              v-model="g.code"
              class="field-select"
              @change="g.code === 'ADMIN' && (g.scopeId = 0)"
            >
              <option disabled value="">请选择</option>
              <option v-for="r in options?.roles" :key="r.code" :value="r.code">
                {{ r.name }}
              </option>
            </select>
          </label>
          <label
            >部门范围
            <select v-model="g.scopeId" class="field-select scope" :disabled="g.code === 'ADMIN'">
              <option :value="0">全企业</option>
              <option
                v-for="d in options?.departments.filter((x) => x.active)"
                :key="d.id"
                :value="d.id"
              >
                {{ d.name }}
              </option>
            </select>
          </label>
          <label
            >有效期至
            <input v-model="g.local" type="datetime-local" class="field-input" />
          </label>
          <button class="btn btn-ghost btn-sm" @click="rows.splice(index, 1)">移除</button>
        </fieldset>
        <button class="btn btn-secondary btn-sm" :disabled="busy" @click="add()">
          添加一条授权
        </button>
        <label class="field-label" for="role-reason">变更原因</label>
        <textarea
          id="role-reason"
          v-model="reason"
          :disabled="busy"
          maxlength="500"
          class="field-textarea"
        />
        <section v-if="review" aria-live="polite">
          <strong
            >新增权限涉及 {{ review.addedMembers }} 人，减少权限涉及
            {{ review.removedMembers }} 人</strong
          >
          <p v-if="review.duplicates">将合并 {{ review.duplicates }} 条重复授权</p>
          <p v-if="!review.added.length && !review.removed.length">授权未发生变化。</p>
          <p v-for="g in review.removed" :key="'old' + g.code + g.scopeId">
            取消 {{ describe(g) }}
          </p>
          <p v-for="g in review.added" :key="'new' + g.code + g.scopeId">授予 {{ describe(g) }}</p>
          <details v-if="review.departments.length">
            <summary>涉及 {{ review.departments.length }} 个部门</summary>
            <p v-for="d in review.departments" :key="d.id">
              {{ d.name }} · {{ d.people }} 人
              <span v-if="d.added.length">增加 {{ d.added.join('、') }}</span>
              <span v-if="d.removed.length">移除 {{ d.removed.join('、') }}</span>
            </p>
          </details>
        </section>
      </template>
    </div>
    <template #footer>
      <button class="btn btn-secondary" :disabled="busy" @click="close">取消</button>
      <button
        class="btn btn-primary"
        :disabled="
          busy ||
          !baseline ||
          rows.some((r) => !r.code) ||
          (!!review && (!reason.trim() || (!review.added.length && !review.removed.length)))
        "
        @click="submit"
      >
        {{ busy ? '处理中…' : review ? '确认授权' : '预览影响' }}
      </button>
    </template>
  </SlideDrawer>
</template>

<style scoped>
.grant-row {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr) minmax(0, 1.6fr) auto;
  align-items: end;
  gap: 8px;
  border: 1px solid var(--border);
  border-radius: var(--radius-md);
  font-size: 13px;
  margin: 0;
  min-width: 0;
}
.grant-row label {
  min-width: 0;
}
@media (max-width: 620px) {
  .grant-row {
    grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  }
}
</style>
