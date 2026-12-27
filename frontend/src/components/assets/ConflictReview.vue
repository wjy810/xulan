<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { Copy, RefreshCw } from 'lucide-vue-next';

export interface ComparedField {
  label: string;
  local: string;
  latest: string;
}

const props = defineProps<{
  fields: ComparedField[];
  before: number;
  after: number;
  locked?: boolean;
}>();
const emit = defineEmits<{ reload: [] }>();
const heading = ref<HTMLElement>();
const copied = ref('');
const differences = computed(() => props.fields.filter((field) => field.local !== field.latest));
async function copyInput() {
  const text = props.fields.map((field) => field.label + '　' + field.local).join('\n');
  try {
    await navigator.clipboard.writeText(text);
    copied.value = '已复制当前表单的文字内容';
  } catch {
    copied.value = '无法访问剪贴板，请在下方表单中手动选择并复制。';
  }
}
onMounted(() => {
  heading.value?.focus();
  heading.value?.scrollIntoView?.({ block: 'nearest' });
});
</script>

<template>
  <section class="conflicts" aria-label="并发修改">
    <h3 ref="heading" tabindex="-1">内容已变化，本次修改还没有保存</h3>
    <p v-if="locked">这份草稿已冻结或不可编辑。可复制输入内容，再返回版本记录。</p>
    <p v-else>
      编辑时为第 {{ before }} 版记录，当前为第
      {{ after }} 版。可先复制输入，再加载最新内容重新编辑。
    </p>
    <dl v-if="differences.length">
      <div v-for="field in differences" :key="field.label">
        <dt>{{ field.label }}</dt>
        <dd>
          <span>最新内容</span><strong>{{ field.latest || '未填写' }}</strong>
        </dd>
        <dd>
          <span>我的输入</span><strong>{{ field.local || '未填写' }}</strong>
        </dd>
      </div>
    </dl>
    <p v-else>对比的可见字段相同，其他关联记录发生了变化。</p>
    <div class="actions">
      <button class="btn btn-secondary btn-sm" type="button" @click="copyInput">
        <Copy :size="14" />复制我的输入
      </button>
      <button class="btn btn-secondary btn-sm" type="button" @click="emit('reload')">
        <RefreshCw :size="14" />{{ locked ? '返回版本记录' : '放弃输入并加载最新内容' }}
      </button>
    </div>
    <p v-if="copied" role="status">{{ copied }}</p>
  </section>
</template>

<style scoped>
.conflicts {
  padding: 14px 16px;
  background: var(--tone-warning-bg);
  border-left: 3px solid var(--tone-warning-fg);
  color: var(--ink-secondary);
  font-size: 13px;
}
h3 {
  font-size: 15px;
  color: var(--ink-primary);
  margin: 0;
}
p {
  margin: 6px 0 0;
}
dl {
  margin: 12px 0;
  max-height: 230px;
  overflow: auto;
}
dl div {
  border-top: 1px solid var(--tone-warning-border);
  padding: 7px 0;
}
dt {
  color: var(--tone-warning-fg);
  font-weight: 600;
}
dd {
  display: grid;
  grid-template-columns: 5em minmax(0, 1fr);
  gap: 4px;
  margin: 3px 0;
}
strong {
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  color: var(--ink-primary);
  font-weight: 500;
}
.actions {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
  margin-top: 12px;
}
</style>
