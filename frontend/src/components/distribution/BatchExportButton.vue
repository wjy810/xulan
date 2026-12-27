<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue';
import { Download } from 'lucide-vue-next';
import { protectedContent } from '@/api/client';
import {
  describeBatchExport,
  prepareBatchExport,
  recentBatchExports,
  type ExportDetails,
  type ExportSelection,
  type ExportTicket,
} from '@/api/distribution';
import ErrorBanner from '@/components/common/ErrorBanner.vue';
import SlideDrawer from '@/components/common/SlideDrawer.vue';
import { useAsyncState } from '@/composables/useAsyncState';
import { useAuth } from '@/stores/auth';
import { useGlobalOptions } from '@/stores/options';
import { formatDateTime } from '@/utils/format';
import { filterSummary } from './batchTracking';
import { metricLabels } from '@/utils/batchMetrics';
import { formatErrorMessage } from '@/utils/errors';

const props = defineProps<{
  batchId: number;
  selection: ExportSelection;
  label: string;
  disabled?: boolean;
  primary?: boolean;
}>();
const { user } = useAuth();
const { options } = useGlobalOptions();
const open = ref(false);
const detail = useAsyncState<ExportDetails>();
const recent = useAsyncState<ExportTicket[]>();
const prepared = computed(() => detail.data.value);
const current = ref(0);
const downloading = ref(false);
const problem = ref('');
let downloadController: AbortController | null = null;

const scope = computed(() => {
  const item = prepared.value;
  if (!item) return [];
  const selection = item.selection;
  const filters = selection.filters;
  const lines = [item.scope, filters.unit === 'people' ? '按去重人数筛选' : '按义务筛选'];
  lines.push(...filterSummary(filters, item.filterOptions, options.value));
  if (filters.deliveredFrom)
    lines.push('获发自 ' + formatDateTime(filters.deliveredFrom, user.value?.timezone));
  if (filters.deliveredTo)
    lines.push('获发早于 ' + formatDateTime(filters.deliveredTo, user.value?.timezone));
  if (selection.metric) lines.push(metricLabels[selection.metric]);
  if (selection.keyword) lines.push('检索“' + selection.keyword + '”');
  return lines;
});

function close() {
  open.value = false;
  detail.reset();
  recent.reset();
  downloadController?.abort();
  downloadController = null;
  downloading.value = false;
  problem.value = '';
  current.value = 0;
}
watch(() => props.batchId, close);
onBeforeUnmount(close);

async function inspect(id = 0) {
  if (downloading.value) return;
  open.value = true;
  problem.value = '';
  detail.reset();
  current.value = id;
  const batchId = props.batchId;
  const selection = props.selection;
  await detail.execute(async (signal) => {
    const key = id || (await prepareBatchExport(batchId, selection, signal)).id;
    if (signal.aborted) throw new DOMException('已离开', 'AbortError');
    current.value = key;
    return describeBatchExport(key, signal);
  });
  if (open.value && batchId === props.batchId)
    void recent.execute((signal) => recentBatchExports(batchId, signal));
}

async function download() {
  const entry = prepared.value;
  if (!entry || downloading.value) return;
  const controller = new AbortController();
  downloadController = controller;
  downloading.value = true;
  problem.value = '';
  try {
    const response = await protectedContent(
      '/api/exports/' + entry.id + '/download',
      controller.signal,
    );
    if (!response.ok) {
      const data = await response.json().catch(() => null);
      throw new Error(data?.message || '领取失败，请核对账号权限并重试。');
    }
    if (!response.headers.get('content-type')?.startsWith('text/csv'))
      throw new Error('返回格式异常，未下载文件。');
    const blob = await response.blob();
    if (controller.signal.aborted) return;
    const link = document.createElement('a');
    const url = URL.createObjectURL(blob);
    link.href = url;
    link.download = entry.code + '-report.csv';
    link.click();
    window.setTimeout(() => URL.revokeObjectURL(url), 1000);
    close();
  } catch (error) {
    if (!controller.signal.aborted) problem.value = formatErrorMessage(error).message;
  } finally {
    if (downloadController === controller) downloading.value = false;
  }
}
</script>

<template>
  <button
    type="button"
    class="btn export-trigger"
    :class="primary ? 'btn-primary' : 'btn-secondary btn-sm'"
    :disabled="disabled || !selection.previewId"
    :title="!selection.previewId ? '请先生成影响预览' : undefined"
    @click="inspect()"
  >
    <Download :size="15" />{{ label }}
  </button>
  <SlideDrawer
    :open="open"
    title="核对导出清单"
    subtitle="领取时将再次核对权限和清单内容。记录变化后需重新生成。"
    width="520px"
    @close="close"
  >
    <div class="export-body">
      <div v-if="detail.phase.value === 'loading'" role="status">正在核对清单范围…</div>
      <ErrorBanner
        v-else-if="detail.error.value"
        :title="detail.error.value.title"
        :message="detail.error.value.message"
        :trace-id="detail.error.value.traceId"
        @retry="inspect()"
      />
      <template v-else-if="prepared">
        <section class="export-summary">
          <div class="mono">{{ prepared.code }} · 清单 #{{ prepared.id }}</div>
          <strong>{{ prepared.people }} 人 · {{ prepared.rowCount }} 条明细</strong>
          <p>{{ scope.join(' · ') }}</p>
          <p>
            请于 {{ formatDateTime(prepared.expiresAt, user?.timezone) }}（{{
              user?.timezone
            }}）前领取。
          </p>
        </section>
        <section>
          <h3>导出字段（{{ prepared.fields.length }}）</h3>
          <p class="field-summary">{{ prepared.fields.join('、') }}</p>
          <p class="field-hint">
            每条明细单独一行，时间按 UTC 记录。使用 Excel 导入时，请将工号列设为文本以保留前导零。
          </p>
        </section>
      </template>
      <label v-if="recent.data.value && recent.data.value.length > 1" class="field-label">
        本人最近生成的清单
        <select
          class="field-select"
          aria-label="最近生成的清单"
          :value="current"
          :disabled="downloading || detail.phase.value === 'loading'"
          @change="inspect(Number(($event.target as HTMLSelectElement).value))"
        >
          <option v-for="row in recent.data.value" :key="row.id" :value="row.id">
            #{{ row.id }} · {{ formatDateTime(row.createdAt, user?.timezone) }}
          </option>
        </select>
      </label>
      <p v-if="problem" role="alert" class="failure">{{ problem }}</p>
    </div>
    <template #footer>
      <button type="button" class="btn btn-secondary" @click="close">关闭</button>
      <button v-if="problem" type="button" class="btn btn-secondary" @click="inspect()">
        重新生成
      </button>
      <button
        type="button"
        class="btn btn-primary"
        :disabled="!prepared || downloading || !!problem"
        @click="download"
      >
        {{ downloading ? '正在领取…' : '领取 CSV' }}
      </button>
    </template>
  </SlideDrawer>
</template>

<style scoped>
.export-body {
  display: grid;
  gap: 20px;
  color: var(--ink-secondary);
  font-size: 13px;
  line-height: 1.7;
}
.export-body h3 {
  margin: 0;
  color: var(--ink-primary);
  font-size: 14px;
}
.export-body p {
  margin: 6px 0 0;
  overflow-wrap: anywhere;
}
.export-summary {
  padding: 16px;
  background: var(--bg-subtle);
  border-radius: var(--radius-md);
}
.export-summary strong {
  display: block;
  font-size: 21px;
  margin-top: 4px;
  color: var(--ink-primary);
}
.field-summary {
  line-height: 1.85;
}
.failure {
  color: var(--tone-danger-fg);
}
</style>
