<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue';
import {
  applyCatalog,
  previewCatalog,
  type CatalogCommand,
  type CatalogResult,
} from '@/api/assets';
import SlideDrawer from '@/components/common/SlideDrawer.vue';
import ErrorBanner from '@/components/common/ErrorBanner.vue';
import StatusBadge from '@/components/common/StatusBadge.vue';
import { useAsyncState } from '@/composables/useAsyncState';
import { useGlobalOptions } from '@/stores/options';
import { formatErrorMessage } from '@/utils/errors';
import type { AssetItem } from '@/types/domain';

const props = defineProps<{ selection: AssetItem[] }>();
const emit = defineEmits<{ close: []; done: [] }>();
const { options } = useGlobalOptions();
const category = ref<number | null>(null);
const add = ref('');
const from = ref('');
const target = ref('');
const state = useAsyncState<CatalogResult>();
const preview = computed(() => state.data.value);
const applied = ref<CatalogResult | null>(null);
const submitting = ref(false);
const error = ref('');
const result = ref<HTMLElement | null>(null);
const busy = computed(() => state.phase.value === 'loading' || submitting.value);
const split = (value: string) => [
  ...new Set(
    value
      .split(/[,，\n]/)
      .map((v) => v.trim())
      .filter(Boolean),
  ),
];
const tags = computed(() => [...new Set(props.selection.flatMap((item) => item.tags))].sort());
const command = computed<CatalogCommand>(() => ({
  items: props.selection.map(({ id, version }) => ({ id, version })),
  categoryId: category.value,
  addTags: split(add.value),
  mergeTags: split(from.value),
  mergeInto: from.value.trim() ? target.value.trim() : '',
}));
const hint = computed(() => {
  const c = command.value;
  if (!c.categoryId && !c.addTags.length && !c.mergeTags.length)
    return '选择分类或填写标签后，可预览逐项变化。';
  if (c.mergeTags.length && !c.mergeInto) return '请填写合并后的标签。';
  if (c.mergeTags.some((t) => c.addTags.includes(t))) return '新增和待合并的标签不能重叠。';
  if ([c.mergeInto, ...c.mergeTags, ...c.addTags].some((t) => t.length > 50))
    return '单个标签最多 50 个字符。';
  if (/[,，]/.test(c.mergeInto)) return '合并后的标签只能填一个。';
  return '';
});
const name = (id?: number | null) =>
  id ? (options.value?.categories.find((item) => item.id === id)?.name ?? '分类 #' + id) : '未分类';
const summary = computed(() => applied.value ?? preview.value);
function close() {
  if (submitting.value) return;
  if (applied.value) emit('done');
  else emit('close');
}
watch(command, () => {
  state.reset();
  error.value = '';
});
async function inspect() {
  if (hint.value || busy.value) return;
  error.value = '';
  await state.execute((signal) => previewCatalog(command.value, signal));
  await nextTick();
  result.value?.focus({ preventScroll: true });
  result.value?.scrollIntoView({ block: 'start' });
}
async function submit() {
  if (busy.value || !preview.value?.changed || applied.value) return;
  submitting.value = true;
  error.value = '';
  const confirmed = new Set(
    preview.value.items.filter((r) => r.result === 'UPDATE').map((r) => r.id),
  );
  try {
    const response = await applyCatalog({
      ...command.value,
      items: command.value.items.filter((i) => confirmed.has(i.id)),
    });
    const latest = new Map(response.items.map((r) => [r.id, r]));
    const items = preview.value.items.map((r) => {
      const actual = latest.get(r.id);
      if (!actual) return r;
      return actual.result === 'UPDATE' ? { ...r, ...actual } : actual;
    });
    applied.value = { changed: response.changed, skipped: items.length - response.changed, items };
    state.reset();
    await nextTick();
    result.value?.focus();
  } catch (err) {
    const info = formatErrorMessage(err);
    error.value = info.message;
    if (['ACCESS_DENIED', 'STALE_SNAPSHOT'].includes(info.code)) state.reset();
  } finally {
    submitting.value = false;
  }
}
</script>

<template>
  <SlideDrawer
    :open="true"
    width="650px"
    title="批量整理资产"
    :subtitle="'仅整理已选的 ' + selection.length + ' 项。冻结内容、责任人和访问权限保持不变。'"
    @close="close"
  >
    <div class="stack">
      <template v-if="!applied">
        <div>
          <label for="catalog-category" class="field-label">移动到分类</label>
          <select id="catalog-category" class="field-select" v-model="category" :disabled="busy">
            <option :value="null">保留各自原分类</option>
            <option
              v-for="item in options?.categories.filter((c) => c.active)"
              :key="item.id"
              :value="item.id"
            >
              {{ item.name }}
            </option>
          </select>
        </div>
        <div>
          <label for="catalog-add" class="field-label">添加标签</label>
          <input
            v-model="add"
            id="catalog-add"
            class="field-input"
            :disabled="busy"
            placeholder="多个标签用逗号分隔"
          />
        </div>
        <div class="merge">
          <div>
            <label for="catalog-from" class="field-label">合并已有标签</label>
            <input
              v-model="from"
              id="catalog-from"
              class="field-input"
              :disabled="busy"
              list="catalog-tags"
              placeholder="要替换的标签，逗号分隔"
            />
            <datalist id="catalog-tags">
              <option v-for="tag in tags" :key="tag" :value="tag" />
            </datalist>
          </div>
          <div>
            <label for="catalog-into" class="field-label">合并为</label>
            <input
              v-model="target"
              id="catalog-into"
              class="field-input"
              maxlength="50"
              :disabled="busy || !from.trim()"
              placeholder="一个统一的标签"
            />
          </div>
        </div>
        <p class="field-hint">只替换资料上已有的标签，其他标签保留。相同标签自动去重。</p>
        <div class="actions">
          <button
            class="btn btn-secondary btn-sm"
            :disabled="busy || !!hint"
            type="button"
            @click="inspect"
          >
            {{ state.phase.value === 'loading' ? '正在核对…' : '预览整理结果' }}
          </button>
          <span class="field-hint" role="status">{{ hint }}</span>
        </div>
        <ErrorBanner
          v-if="state.error.value"
          :message="state.error.value.message"
          title="无法预览整理结果"
          @retry="inspect"
        />
      </template>
      <section v-if="summary" ref="result" tabindex="-1" aria-label="整理结果">
        <h3>
          {{ applied ? '已更新' : '将更新' }} {{ summary.changed }} 项 · 跳过
          {{ summary.skipped }} 项
        </h3>
        <div v-for="(item, i) in summary.items" :key="item.id" class="change">
          <div class="row">
            <strong>{{
              item.code ? item.code + ' · ' + item.title : '第 ' + (i + 1) + ' 项'
            }}</strong>
            <StatusBadge
              :label="item.message"
              :tone="
                item.result === 'UPDATE'
                  ? 'success'
                  : item.result === 'SKIP'
                    ? 'warning'
                    : 'neutral'
              "
            />
          </div>
          <p v-if="item.categoryId !== item.oldCategoryId">
            分类 {{ name(item.oldCategoryId) }} → {{ name(item.categoryId) }}
          </p>
          <p
            v-if="
              item.tags &&
              item.oldTags &&
              JSON.stringify(item.tags) !== JSON.stringify(item.oldTags)
            "
          >
            标签 {{ item.oldTags.join('、') || '无' }} → {{ item.tags.join('、') || '无' }}
          </p>
        </div>
      </section>
      <p v-if="error" role="alert" class="field-error">{{ error }}</p>
    </div>
    <template #footer>
      <button
        class="btn"
        :class="applied ? 'btn-primary' : 'btn-secondary'"
        type="button"
        :disabled="submitting"
        @click="close"
      >
        {{ applied ? '完成' : '取消' }}
      </button>
      <button
        v-if="!applied"
        class="btn btn-primary"
        type="button"
        :disabled="busy || !preview?.changed"
        @click="submit"
      >
        {{
          submitting
            ? '正在保存…'
            : '确认整理' + (preview?.changed ? ' ' + preview.changed + ' 项' : '')
        }}
      </button>
    </template>
  </SlideDrawer>
</template>

<style scoped>
.stack {
  display: grid;
  gap: 16px;
  grid-template-columns: minmax(0, 1fr);
}
.merge {
  display: grid;
  gap: 12px;
  grid-template-columns: 1fr 1fr;
}
.row,
.actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}
.row {
  justify-content: space-between;
}
.row strong {
  font-size: 13px;
  font-weight: 600;
  overflow-wrap: anywhere;
}
.change {
  border-top: 1px solid var(--border-subtle);
  padding: 12px 0;
  overflow-wrap: anywhere;
}
p {
  font-size: 13px;
  color: var(--ink-secondary);
  margin: 5px 0 0;
}
.field-hint {
  margin: 0;
}
h3 {
  font-size: 15px;
  margin: 0 0 14px;
}
@media (max-width: 510px) {
  .merge {
    grid-template-columns: 1fr;
  }
}
</style>
