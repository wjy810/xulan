<script setup lang="ts">
import { computed, nextTick, ref, reactive, watch } from 'vue';
import { ArrowDown, AlertTriangle } from 'lucide-vue-next';
import { fetchDirectory, previewDirectory, saveDictItem } from '@/api/org';
import SlideDrawer from '@/components/common/SlideDrawer.vue';
import { useAsyncState } from '@/composables/useAsyncState';
import { useUnsavedGuard } from '@/composables/useUnsavedGuard';
import { requestConfirm } from '@/composables/useConfirm';
import { pushToast } from '@/composables/useToast';
import { useGlobalOptions } from '@/stores/options';
import { formatErrorMessage } from '@/utils/errors';
import type {
  DictKind,
  DirectoryEntry,
  DirectoryImpact,
  DirectoryEdit,
  DirectoryOverview,
  OptionItem,
} from '@/types/domain';

const props = defineProps<{
  kind: DictKind;
  label: string;
  entry: DirectoryEntry | null;
  overview: DirectoryOverview;
  products: OptionItem[];
  parent: number | null;
}>();
const emit = defineEmits<{ close: []; done: [id: number] }>();
const { options } = useGlobalOptions();
const existing = ref(props.entry);
const current = ref(props.overview);
const form = reactive({
  code: props.entry?.code ?? '',
  name: props.entry?.name ?? '',
  active: props.entry?.active ?? true,
  parentId: props.entry ? (props.entry.parentId ?? null) : props.parent,
  leaderId: props.entry?.leaderId ?? 0,
  reason: '',
});
const initial = JSON.stringify(form);
const dirty = computed(() => JSON.stringify(form) !== initial);
useUnsavedGuard(dirty);
const impact = useAsyncState<DirectoryImpact>();
const result = computed(() => impact.data.value);
const focusArea = ref<HTMLElement | null>(null);
const failure = ref('');
const conflict = ref(false);
const busy = ref(false);
const invalid = ref('');
const changeNote = ref('');
const department = props.kind === 'departments';
const family = props.kind === 'devices';
const root = computed(() => department && !!existing.value && !existing.value.parentId);
const upper = computed(() => (family ? props.products : current.value.items));
const restrictedParent = computed(
  () =>
    department &&
    !!existing.value?.parentId &&
    !upper.value.some((x) => x.id === existing.value?.parentId),
);
const choices = computed(() => {
  const byId = new Map(upper.value.map((n) => [n.id, n]));
  return upper.value.filter((n) => {
    if (!n.active) return false;
    if (family || !existing.value) return true;
    const seen = new Set<number>();
    let ancestor: OptionItem | undefined = n;
    while (ancestor) {
      if (ancestor.id === existing.value.id || seen.has(ancestor.id)) return false;
      seen.add(ancestor.id);
      ancestor = ancestor.parentId ? byId.get(ancestor.parentId) : undefined;
    }
    return true;
  });
});
const reasonRequired = computed(
  () =>
    !!existing.value &&
    (form.active !== existing.value.active || form.parentId !== (existing.value.parentId ?? null)),
);
const command = computed<DirectoryEdit>(() => ({
  name: form.name.trim(),
  code: form.code.trim(),
  parentId: form.parentId,
  active: form.active,
  leaderId:
    department &&
    !existing.value?.leaderRestricted &&
    form.leaderId !== (existing.value?.leaderId ?? 0)
      ? form.leaderId
      : undefined,
  reason: form.reason.trim() || undefined,
  version: current.value.version,
}));
watch(
  command,
  () => {
    impact.reset();
    invalid.value = '';
    if (!conflict.value) failure.value = '';
  },
  { flush: 'sync' },
);
async function close() {
  if (busy.value) return;
  if (
    dirty.value &&
    !(
      await requestConfirm({
        title: '放弃本次修改？',
        description: '尚未保存的目录变更会丢失。',
        confirmText: '放弃修改',
        cancelText: '继续编辑',
        danger: true,
      })
    ).confirmed
  )
    return;
  emit('close');
}
function reportError(err: unknown) {
  const info = formatErrorMessage(err);
  conflict.value = info.code === 'STALE_SNAPSHOT';
  failure.value = info.message;
  impact.reset();
}
async function updateBase() {
  if (busy.value) return;
  busy.value = true;
  try {
    const fresh = await fetchDirectory(props.kind);
    if (!fresh.canCreate) throw new Error('当前账号已无维护权限，请关闭后刷新。');
    if (existing.value) {
      const row = fresh.items.find((i) => i.id === existing.value?.id);
      if (!row) throw new Error('该条目已不在当前管理范围，请关闭后刷新。');
      existing.value = row;
      changeNote.value =
        '已更新基准。最新名称为「' +
        row.name +
        '」，当前' +
        (row.active ? '启用' : '停用') +
        '。请核对下方输入与重新生成的影响。';
    }
    current.value = fresh;
    conflict.value = false;
    failure.value = '';
    impact.reset();
  } catch (err) {
    failure.value = formatErrorMessage(err).message;
  } finally {
    busy.value = false;
  }
}
function invalidField(field: string, message: string) {
  failure.value = message;
  invalid.value = field;
  document.getElementById('d-' + field)?.focus();
}
async function submit() {
  if (busy.value || conflict.value || impact.phase.value === 'loading') return;
  const input = command.value;
  if (!input.code) return invalidField('code', '请填写稳定编码');
  if (!input.name) return invalidField('name', '请填写显示名称');
  if (department && !root.value && !form.parentId) return invalidField('parent', '请选择上级部门');
  if (reasonRequired.value && !input.reason)
    return invalidField('reason', '移动、启用或停用条目时，请填写变更说明');
  failure.value = '';
  invalid.value = '';
  const id = existing.value?.id;
  if (id && !result.value) {
    const check = await impact.execute((signal) => previewDirectory(props.kind, id, input, signal));
    if (!check && impact.error.value) {
      failure.value = impact.error.value.message;
      conflict.value = impact.error.value.code === 'STALE_SNAPSHOT';
    }
    await nextTick();
    focusArea.value?.focus({ preventScroll: true });
    focusArea.value?.scrollIntoView({ block: 'nearest' });
    return;
  }
  if (result.value?.blockers.length) return;
  busy.value = true;
  try {
    const saved = await saveDictItem(
      props.kind,
      { ...input, impactHash: result.value?.impactHash },
      id,
    );
    pushToast({ tone: 'success', title: id ? '目录变更已保存' : '目录条目已创建' });
    emit('done', saved.id);
  } catch (err) {
    reportError(err);
  } finally {
    busy.value = false;
  }
}
</script>
<template>
  <SlideDrawer
    :open="true"
    :title="existing ? '编辑 · ' + existing.name : '新建' + label"
    width="520px"
    :subtitle="
      existing
        ? '先核对路径、人员与业务引用，再确认本次变更。'
        : '编码用于匹配成员和业务资料，创建后不可更改。'
    "
    @close="close"
  >
    <form id="dict-edit" class="edit-fields" @submit.prevent="submit">
      <p v-if="changeNote" role="status" class="advisory">{{ changeNote }}</p>
      <div class="split">
        <div>
          <label for="d-code" class="field-label">稳定编码</label>
          <input
            id="d-code"
            class="field-input mono"
            v-model="form.code"
            :maxlength="kind === 'languages' ? 16 : 60"
            :disabled="!!existing || busy"
            :aria-invalid="invalid === 'code'"
          />
        </div>
        <div>
          <label for="d-name" class="field-label">显示名称</label>
          <input
            id="d-name"
            class="field-input"
            v-model="form.name"
            maxlength="100"
            :disabled="busy"
            :aria-invalid="invalid === 'name'"
          />
        </div>
      </div>
      <div v-if="(department && !root) || kind === 'categories' || family">
        <label for="d-parent" class="field-label">{{
          family ? '所属产品系列' : department ? '上级部门' : '上级分类'
        }}</label>
        <select
          id="d-parent"
          v-model="form.parentId"
          class="field-select"
          :disabled="busy"
          :aria-invalid="invalid === 'parent'"
        >
          <option :value="null" :disabled="department">
            {{ family ? '尚未归入系列' : department ? '请选择部门' : '顶级分类' }}
          </option>
          <option v-if="restrictedParent" :value="existing?.parentId">
            保留当前上级（管辖范围外）
          </option>
          <option v-for="p in choices" :key="p.id" :value="p.id">
            {{ p.name }} · {{ p.code }}
          </option>
        </select>
      </div>
      <div v-if="department">
        <label for="d-leader" class="field-label">部门负责人</label>
        <select
          id="d-leader"
          v-model="form.leaderId"
          class="field-select"
          :disabled="busy || existing?.leaderRestricted || !options"
        >
          <option :value="0">
            {{ existing?.leaderRestricted ? '保留原负责人（管辖范围外）' : '暂不指定' }}
          </option>
          <option v-if="existing?.leaderUnavailable" :value="existing.leaderId" disabled>
            {{ existing.leader }} · 需重新指派
          </option>
          <option v-for="p in options?.people" :key="p.id" :value="p.id">
            {{ p.name }} · {{ p.employeeNo }} · {{ p.department }}
          </option>
        </select>
      </div>
      <label class="active-line"
        ><input
          id="d-active"
          type="checkbox"
          v-model="form.active"
          :disabled="busy || root"
        />启用该条目<span v-if="root" class="muted">企业根部门始终启用</span></label
      >
      <div>
        <label for="d-reason" class="field-label"
          >变更说明{{ reasonRequired ? '（必填）' : '（选填）' }}</label
        >
        <textarea
          id="d-reason"
          class="field-input"
          v-model="form.reason"
          :disabled="busy"
          :aria-invalid="invalid === 'reason'"
          rows="2"
          maxlength="500"
          placeholder="填写此次调整的原因，便于后续核查"
        ></textarea>
      </div>
      <div v-if="failure" role="alert" class="problem">{{ failure }}</div>
      <section v-if="result" ref="focusArea" aria-label="变更影响" tabindex="-1" class="impact">
        <h3>变更影响</h3>
        <div class="path">
          <s v-if="result.fromPath !== result.toPath">{{ result.fromPath }}</s><ArrowDown
            v-if="result.fromPath !== result.toPath"
            :size="14"
            aria-hidden="true"
          /><strong>{{ result.toPath }}</strong>
        </div>
        <dl>
          <div>
            <dt>状态</dt>
            <dd>{{ form.active ? '启用' : '停用' }}</dd>
          </div>
          <div v-if="department">
            <dt>负责人</dt>
            <dd>
              {{ result.leader || (existing?.leaderRestricted ? '保留原负责人' : '暂未指定') }}
            </dd>
          </div>
          <div v-if="kind !== 'categories'">
            <dt>{{ department ? '含下级在岗' : '在岗关联' }}</dt>
            <dd>{{ result.members }} 人</dd>
          </div>
          <div v-if="department || kind === 'products' || kind === 'categories'">
            <dt>启用的下级</dt>
            <dd>{{ result.children }} 项</dd>
          </div>
          <div v-if="department">
            <dt>新增管理范围</dt>
            <dd>{{ result.grantsGained }} 条授权</dd>
          </div>
          <div v-if="department">
            <dt>失去管理范围</dt>
            <dd>{{ result.grantsLost }} 条授权</dd>
          </div>
          <div v-if="department">
            <dt>相关批准批次</dt>
            <dd>{{ result.affectedBatches }} 个</dd>
          </div>
          <div v-if="department">
            <dt>相关发放明细</dt>
            <dd>{{ result.affectedDeliveries }} 条</dd>
          </div>
          <div v-if="result.assets != null && (department || kind === 'categories')">
            <dt>在管资产</dt>
            <dd>{{ result.assets }} 项</dd>
          </div>
          <div v-if="family && result.revisions != null">
            <dt>关联修订</dt>
            <dd>{{ result.revisions }} 个</dd>
          </div>
        </dl>
        <p v-if="department && form.parentId !== existing?.parentId" class="advisory">
          保存后立即复核原有发放。失去资格会关闭对应入口，新增人员需要另行审批。
        </p>
        <p v-for="reason in result.blockers" :key="reason" class="problem" role="alert">
          <AlertTriangle :size="16" aria-hidden="true" />{{ reason }}
        </p>
      </section>
    </form>
    <template #footer>
      <button type="button" class="btn btn-secondary" :disabled="busy" @click="close">取消</button>
      <button
        v-if="conflict"
        type="button"
        class="btn btn-primary"
        :disabled="busy"
        @click="updateBase"
      >
        核对最新数据
      </button>
      <button
        v-else
        type="submit"
        form="dict-edit"
        class="btn btn-primary"
        :disabled="busy || impact.phase.value === 'loading' || !!result?.blockers.length"
      >
        {{
          busy
            ? '保存中…'
            : impact.phase.value === 'loading'
              ? '正在核对…'
              : !existing
                ? '创建条目'
                : result
                  ? '确认保存'
                  : '预览变更影响'
        }}
      </button>
    </template>
  </SlideDrawer>
</template>
<style scoped>
.edit-fields,
.path {
  display: grid;
  gap: 16px;
}
.split,
dl {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
}
.split > div,
dl > div {
  min-width: 0;
}
.active-line,
.problem {
  display: flex;
  align-items: center;
  gap: 8px;
}
.active-line {
  font-size: 14px;
}
textarea.field-input {
  resize: vertical;
  min-height: 62px;
}
[aria-invalid='true'] {
  border-color: var(--tone-danger-fg);
}
.impact {
  background: var(--bg-canvas);
  border: 1px solid var(--border-default);
  padding: 16px;
  border-radius: var(--radius-md);
  display: grid;
  gap: 12px;
  outline: none;
}
h3,
.problem,
.advisory,
dd,
dl {
  margin: 0;
}
h3 {
  font-size: 15px;
}
.path {
  gap: 5px;
  overflow-wrap: anywhere;
  line-height: 1.65;
}
.path s,
dt {
  color: var(--ink-secondary);
}
.path strong {
  color: var(--accent-hover);
}
dl {
  gap: 0 22px;
}
dl > div {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
  padding: 9px 0;
  border-top: 1px solid var(--border-subtle);
  font-size: 13px;
}
dd {
  font-weight: 600;
  overflow-wrap: anywhere;
}
.problem,
.advisory {
  padding: 10px 12px;
  border-radius: var(--radius-sm);
  font-size: 13px;
  line-height: 1.65;
}
.problem {
  background: var(--tone-danger-bg);
  color: var(--tone-danger-fg);
}
.problem svg {
  flex-shrink: 0;
}
.advisory {
  background: var(--tone-warning-bg);
  color: var(--tone-warning-fg);
}
@media (max-width: 490px) {
  .split,
  dl {
    grid-template-columns: 1fr;
  }
}
</style>
