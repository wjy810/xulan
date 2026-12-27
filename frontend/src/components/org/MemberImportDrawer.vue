<script setup lang="ts">
import { computed, nextTick, ref } from 'vue';
import { Download, Upload } from 'lucide-vue-next';
import {
  inspectMemberColumns,
  previewMembersImport,
  commitMembersImport,
  getImportTemplateUrl,
} from '@/api/org';
import ErrorBanner from '@/components/common/ErrorBanner.vue';
import PaginationBar from '@/components/common/PaginationBar.vue';
import SlideDrawer from '@/components/common/SlideDrawer.vue';
import StatusBadge from '@/components/common/StatusBadge.vue';
import { useAsyncState } from '@/composables/useAsyncState';
import { pushToast } from '@/composables/useToast';
import { formatErrorMessage } from '@/utils/errors';
import type { ImportColumns, ImportKey, ImportPreview, ImportRow } from '@/types/domain';

const emit = defineEmits<{ close: []; committed: [] }>();
const labels: Record<ImportKey, string> = {
  employeeNo: '工号',
  name: '姓名',
  departmentCode: '部门编码',
  jobCode: '岗位编码',
  regionCode: '地区编码',
  language: '工作语言',
  managerNo: '主管工号',
  deviceCodes: '服务机型',
};
const keys = Object.keys(labels) as ImportKey[];
const required = new Set<ImportKey>(['employeeNo', 'name', 'departmentCode', 'jobCode']);
const statusLabels = { NEW: '新增', UPDATE: '更新', SAME: '无变化', ERROR: '错误' } as const;
type Result = ImportRow['result'];
const mode = ref<'CREATE' | 'UPDATE'>('CREATE');
const fileInput = ref<HTMLInputElement | null>(null);
const file = ref<File | null>(null);
const columns = useAsyncState<ImportColumns>();
const preview = useAsyncState<ImportPreview>();
const result = computed(() => preview.data.value);
const selected = ref<ImportKey[]>([]);
const mapping = ref<Partial<Record<ImportKey, number>>>({});
const tab = ref<Result | ''>('');
const page = ref(1);
const size = ref(20);
const committing = ref(false);
const busy = computed(
  () => committing.value || columns.phase.value === 'loading' || preview.phase.value === 'loading',
);
const problem = ref('');
const resultHeading = ref<HTMLElement | null>(null);
const statusCounts = computed(() => {
  const totals = { NEW: 0, UPDATE: 0, SAME: 0, ERROR: 0 };
  for (const line of result.value?.rows ?? []) totals[line.result]++;
  return totals;
});
const shown = computed(() =>
  (result.value?.rows ?? []).filter((r) => !tab.value || r.result === tab.value),
);
const pageRows = computed(() =>
  shown.value.slice((page.value - 1) * size.value, page.value * size.value),
);
const needed = (key: ImportKey) =>
  key === 'employeeNo' ||
  (mode.value === 'CREATE' ? required.has(key) : selected.value.includes(key));
const updateLabels = computed(() => selected.value.map((k) => labels[k]).join('、'));
const mappingError = computed(() => {
  if (!columns.data.value) return '';
  const indices = new Set<number>();
  for (const key of keys) {
    const column = mapping.value[key];
    if (column == null) {
      if (needed(key)) return '请为“' + labels[key] + '”选择来源列。';
    } else if (indices.has(column)) return '同一列不能对应两个字段，请检查“' + labels[key] + '”。';
    else indices.add(column);
  }
  return mode.value === 'UPDATE' && !selected.value.length ? '请勾选至少一项需要更新的字段。' : '';
});
function invalidate() {
  preview.reset();
  page.value = 1;
  tab.value = '';
  problem.value = '';
}
function selectMode() {
  invalidate();
  selected.value = [];
}
function changeColumn(key: ImportKey, event: Event) {
  const value = (event.target as HTMLSelectElement).value;
  if (value === '') delete mapping.value[key];
  else mapping.value[key] = Number(value);
  invalidate();
}
async function choose(event: Event) {
  const input = event.target as HTMLInputElement;
  const picked = input.files?.[0];
  input.value = '';
  if (!picked) return;
  file.value = picked;
  await inspect();
}
async function inspect() {
  const picked = file.value;
  if (!picked) return;
  selectMode();
  columns.reset();
  mapping.value = {};
  const data = await columns.execute((signal) => inspectMemberColumns(picked, signal));
  if (data) mapping.value = { ...data.mapping };
}
async function run() {
  const picked = file.value;
  const source = columns.data.value;
  if (!picked || !source || mappingError.value || busy.value) return;
  invalidate();
  const data = await preview.execute((signal) =>
    previewMembersImport(
      picked,
      mode.value,
      { ...source, mapping: { ...mapping.value } },
      selected.value,
      signal,
    ),
  );
  if (!data) return;
  if (!data.valid) tab.value = 'ERROR';
  await nextTick();
  resultHeading.value?.focus({ preventScroll: true });
  resultHeading.value?.closest('section')?.scrollIntoView({ block: 'start' });
}
async function commit() {
  const job = result.value;
  if (
    !job?.valid ||
    busy.value ||
    !columns.data.value ||
    columns.data.value.sourceHash !== job.sourceHash
  )
    return;
  committing.value = true;
  problem.value = '';
  try {
    const totals = await commitMembersImport(job.id);
    pushToast({
      tone: 'success',
      title: '成员导入完成',
      description: `新增 ${totals.created} 人，更新 ${totals.updated} 人，${totals.same} 人无变化。`,
    });
    emit('committed');
  } catch (error) {
    const failure = formatErrorMessage(error);
    problem.value = failure.message;
    if (['STALE_SNAPSHOT', 'ACCESS_DENIED', 'ALREADY_COMMITTED'].includes(failure.code))
      preview.reset();
  } finally {
    committing.value = false;
  }
}
function close() {
  if (!committing.value) emit('close');
}
function filter(next: Result | '') {
  page.value = 1;
  tab.value = next;
}
</script>

<template>
  <SlideDrawer
    :open="true"
    title="批量导入成员"
    subtitle="支持 UTF-8 CSV 和 XLSX 的首个工作表，每次最多 1,000 行。预检不会改动成员。"
    width="760px"
    @close="close"
  >
    <div class="stack">
      <div class="tools">
        <label class="field-label" for="import-mode">导入模式</label>
        <select
          id="import-mode"
          v-model="mode"
          aria-label="导入模式"
          class="field-select mode"
          :disabled="busy"
          @change="selectMode"
        >
          <option value="CREATE">仅新增成员</option>
          <option value="UPDATE">仅更新已有成员</option>
        </select>
        <a class="btn btn-ghost btn-sm" :href="getImportTemplateUrl('xlsx')" download
          ><Download :size="14" />下载 Excel 模板</a
        >
        <a class="btn btn-ghost btn-sm" :href="getImportTemplateUrl()" download
          ><Download :size="14" />下载 CSV 模板</a
        >
      </div>
      <div class="source">
        <div class="tools">
          <button
            class="btn btn-secondary"
            type="button"
            :disabled="busy"
            @click="fileInput?.click()"
          >
            <Upload :size="15" />{{ file ? '重新选表' : '选择表格' }}
          </button>
          <span v-if="file" class="filename">{{ file.name }}</span>
          <span v-if="columns.phase.value === 'loading'" role="status">正在读取表头…</span>
        </div>
        <p class="field-hint">请替换模板中的三行示例。工号列请保留文本格式，避免丢失前导零。</p>
        <input ref="fileInput" type="file" accept=".csv,.xlsx" hidden @change="choose" />
      </div>
      <ErrorBanner
        v-if="columns.error.value"
        title="表格读取失败"
        :message="columns.error.value.message"
        @retry="inspect"
      />
      <div v-if="columns.data.value" class="stack">
        <div>
          <h3>核对列映射</h3>
          <p class="field-hint" v-if="mode === 'UPDATE'">
            用工号匹配已有成员。只更新勾选且有值的列。清空机型请到成员详情确认。
          </p>
          <p class="field-hint" v-else>
            带 * 的字段需要填写。未映射的列将忽略，账号初始状态为待激活。
          </p>
        </div>
        <div class="columns">
          <div v-for="key in keys" :key="key" class="mapping-item">
            <div class="mapping-head">
              <label class="field-label" :for="'column-' + key"
                >{{ labels[key] }}<span v-if="needed(key)" class="field-required"> *</span></label
              >
              <label v-if="mode === 'UPDATE' && key !== 'employeeNo'" class="check">
                <input
                  v-model="selected"
                  :disabled="busy"
                  type="checkbox"
                  :value="key"
                  :aria-label="'更新' + labels[key]"
                  @change="invalidate"
                />更新
              </label>
            </div>
            <select
              class="field-select"
              :id="'column-' + key"
              :value="mapping[key] ?? ''"
              :disabled="busy"
              :aria-label="labels[key] + '来源列'"
              @change="changeColumn(key, $event)"
            >
              <option value="">不导入此列</option>
              <option
                v-for="(label, i) in columns.data.value.headers"
                :value="i"
                :key="i"
                :disabled="!label"
              >
                {{ i + 1 }} · {{ label || '空表头' }}
              </option>
            </select>
          </div>
        </div>
        <div class="tools">
          <button
            class="btn btn-primary btn-sm"
            type="button"
            :disabled="busy || !!mappingError"
            @click="run"
          >
            {{ preview.phase.value === 'loading' ? '正在预检…' : '开始预检' }}
          </button>
          <span role="status" class="hint">{{
            mappingError ||
            (mode === 'UPDATE' ? '仅更新 ' + updateLabels : '确认映射后可预检全部行')
          }}</span>
        </div>
        <ErrorBanner
          v-if="preview.error.value"
          title="导入预检失败"
          :message="preview.error.value.message"
          :trace-id="preview.error.value.traceId"
          @retry="run"
        />
      </div>
      <section v-if="result" aria-label="预检结果" class="stack result">
        <div class="tools">
          <h3 ref="resultHeading" tabindex="-1">
            {{ result.valid ? '预检通过' : '预检发现错误，整表尚未写入' }}
          </h3>
          <span class="hint">预检 #{{ result.id }} · {{ result.rows.length }} 行</span>
          <a
            v-if="!result.valid"
            :href="'/api/imports/' + result.id + '/errors'"
            download
            class="btn btn-secondary btn-sm"
            ><Download :size="14" />下载错误行</a
          >
        </div>
        <div class="tools" aria-label="按预检结论筛选">
          <button
            type="button"
            class="btn btn-sm"
            :class="!tab ? 'btn-primary' : 'btn-secondary'"
            @click="filter('')"
          >
            全部 {{ result.rows.length }}
          </button>
          <button
            v-for="(label, key) in statusLabels"
            type="button"
            class="btn btn-sm"
            :class="tab === key ? 'btn-primary' : 'btn-secondary'"
            :key="key"
            @click="filter(key)"
          >
            {{ label }} {{ statusCounts[key] }}
          </button>
        </div>
        <div class="table-scroll">
          <table class="data-table">
            <thead>
              <tr>
                <th>行号</th>
                <th>工号 / 姓名</th>
                <th>结论</th>
                <th>说明与变化</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="row in pageRows" :key="row.line">
                <td class="mono">{{ row.line }}</td>
                <td>
                  <span class="mono">{{ row.employeeNo || '—' }}</span><br />{{ row.name }}
                </td>
                <td>
                  <StatusBadge
                    :label="statusLabels[row.result]"
                    :tone="
                      row.result === 'ERROR'
                        ? 'danger'
                        : row.result === 'SAME'
                          ? 'neutral'
                          : 'success'
                    "
                  />
                </td>
                <td class="note">
                  <template v-if="row.changes?.length"
                    ><div v-for="change in row.changes" :key="change">{{ change }}</div></template
                  >
                  <template v-else>{{ row.message }}</template>
                </td>
              </tr>
              <tr v-if="!pageRows.length">
                <td colspan="4">此组没有记录</td>
              </tr>
            </tbody>
          </table>
        </div>
        <PaginationBar
          v-if="shown.length > 20"
          v-model:page="page"
          v-model:size="size"
          :total="shown.length"
        />
      </section>
      <p v-if="problem" role="alert" class="failure">{{ problem }}</p>
    </div>
    <template #footer>
      <span v-if="result?.valid" class="hint"
        >{{ statusCounts.NEW }} 人新增 · {{ statusCounts.UPDATE }} 人更新 ·
        {{ statusCounts.SAME }} 人无变化</span
      >
      <button class="btn btn-secondary" type="button" :disabled="committing" @click="close">
        关闭
      </button>
      <button
        class="btn btn-primary"
        type="button"
        :disabled="busy || !result?.valid"
        @click="commit"
      >
        {{ committing ? '正在写入…' : '确认导入整表' }}
      </button>
    </template>
  </SlideDrawer>
</template>

<style scoped>
.stack {
  display: grid;
  gap: 16px;
  min-width: 0;
  grid-template-columns: minmax(0, 1fr);
}
.tools,
.mapping-head,
.check {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}
.tools label,
.mapping-head label {
  margin: 0;
}
.source,
.result {
  padding-top: 16px;
  border-top: 1px solid var(--border-subtle);
}
.source .field-hint,
.stack .field-hint {
  margin: 6px 0 0;
}
.filename,
.note {
  overflow-wrap: anywhere;
  white-space: normal;
}
.mode {
  width: auto;
}
h3 {
  font-size: 15px;
  font-weight: 650;
  margin: 0;
}
.columns {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px 18px;
}
.mapping-head {
  min-height: 23px;
  justify-content: space-between;
  margin-bottom: 5px;
}
.hint,
.check,
.filename {
  font-size: 12.5px;
  color: var(--ink-secondary);
}
.check {
  gap: 4px;
  cursor: pointer;
}
.check input {
  accent-color: var(--accent);
}
.note {
  min-width: 210px;
}
.failure {
  color: var(--tone-danger-fg);
  font-size: 13px;
}
@media (max-width: 550px) {
  .columns {
    grid-template-columns: 1fr;
  }
}
</style>
