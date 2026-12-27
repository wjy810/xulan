<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import {
  ArrowUpRight,
  Building2,
  ChevronRight,
  CircleDot,
  Edit3,
  Layers3,
  Plus,
  RefreshCw,
  Search,
} from 'lucide-vue-next';
import {
  fetchDirectory,
  fetchDict,
  fetchMembers,
  type MemberListItem,
  type MemberListQuery,
} from '@/api/org';
import type { DictKind, DirectoryEntry, DirectoryOverview, OptionItem } from '@/types/domain';
import type { PageResponse } from '@/types/api';
import { useAsyncState } from '@/composables/useAsyncState';
import { ensureGlobalOptions } from '@/stores/options';
import { hasPermission } from '@/stores/auth';
import EmptyState from '@/components/common/EmptyState.vue';
import ErrorBanner from '@/components/common/ErrorBanner.vue';
import PageHeader from '@/components/common/PageHeader.vue';
import StatusBadge from '@/components/common/StatusBadge.vue';
import DirectoryDrawer from '@/components/org/DirectoryDrawer.vue';

type DirectoryTab = { kind: DictKind; label: string; single: string };
const defaultTab: DirectoryTab = { kind: 'departments', label: '组织部门', single: '部门' };
const tabs: DirectoryTab[] = [
  defaultTab,
  { kind: 'jobs', label: '岗位字典', single: '岗位' },
  { kind: 'products', label: '产品系列', single: '产品系列' },
  { kind: 'devices', label: '设备变型', single: '设备变型' },
  { kind: 'regions', label: '地区字典', single: '地区' },
  { kind: 'languages', label: '工作语言', single: '工作语言' },
  { kind: 'categories', label: '资产分类', single: '分类' },
];
const route = useRoute();
const router = useRouter();
const active = computed(() => tabs.find((t) => t.kind === route.query.kind) ?? defaultTab);
const kind = computed(() => active.value.kind);
const hierarchical = computed(() => kind.value === 'departments' || kind.value === 'categories');
const state = useAsyncState<DirectoryOverview & { products: OptionItem[] }>();
const memberState = useAsyncState<PageResponse<MemberListItem>>((r) => !r.items.length);
const data = computed(() => state.data.value);
const keyword = ref('');
const family = ref('');
const focusId = ref(0);
const detailTitle = ref<HTMLElement | null>(null);
const edit = ref<{ entry: DirectoryEntry | null; parent: number | null } | null>(null);
const items = computed(() => data.value?.items ?? []);
const byId = computed(() => new Map(items.value.map((i) => [i.id, i])));
const headings = computed(() =>
  kind.value === 'devices' ? new Map(data.value?.products.map((i) => [i.id, i])) : byId.value,
);
function parents(node: OptionItem) {
  const list: OptionItem[] = [];
  const seen = new Set([node.id]);
  let cur = node.parentId;
  while (cur && !seen.has(cur)) {
    const item = headings.value.get(cur);
    if (!item) break;
    seen.add(item.id);
    list.unshift(item);
    cur = item.parentId;
  }
  return list;
}
const flat = computed(() => {
  const grouped = new Map<number, DirectoryEntry[]>();
  for (const node of items.value) {
    const pid =
      hierarchical.value && node.parentId && byId.value.has(node.parentId) ? node.parentId : 0;
    const prev = grouped.get(pid) ?? [];
    prev.push(node);
    grouped.set(pid, prev);
  }
  const result: DirectoryEntry[] = [];
  const visit = (id: number) => {
    for (const item of grouped.get(id) ?? []) {
      result.push(item);
      visit(item.id);
    }
  };
  visit(0);
  return result;
});
const shown = computed(() => {
  const q = keyword.value.trim().toLowerCase();
  return flat.value.filter(
    (n) =>
      (kind.value !== 'devices' || !family.value || String(n.parentId ?? 0) === family.value) &&
      (!q || [n.name, n.code, n.leader ?? ''].some((v) => v.toLowerCase().includes(q))),
  );
});
const selected = computed(
  () => shown.value.find((x) => x.id === focusId.value) ?? shown.value[0] ?? null,
);
const children = computed(() =>
  hierarchical.value ? items.value.filter((i) => i.parentId === selected.value?.id) : [],
);
const filter = computed((): Record<string, string> | null => {
  const n = selected.value;
  if (!n) return null;
  switch (kind.value) {
    case 'departments':
      return { departmentId: String(n.id), includeChildren: 'false' };
    case 'jobs':
      return { jobId: String(n.id) };
    case 'regions':
      return { regionId: String(n.id) };
    case 'languages':
      return { language: n.code };
    case 'devices':
      return { deviceId: String(n.id) };
    default:
      return null;
  }
});
const teamLabel = computed(() => (kind.value === 'departments' ? '直属成员' : '关联成员'));
async function loadMembers() {
  memberState.reset();
  const q = filter.value;
  if (!q) return;
  const input: MemberListQuery = { ...q, includeChildren: false, page: 1, size: 5 };
  await memberState.execute((signal) => fetchMembers(input, signal));
}
watch(filter, loadMembers, { immediate: true });
async function load() {
  if (edit.value) return;
  state.reset();
  const source = kind.value;
  await state.execute(async (signal) => {
    const [detail, products] = await Promise.all([
      fetchDirectory(source, signal),
      source === 'devices' ? fetchDict('products', signal) : Promise.resolve([]),
    ]);
    return { ...detail, products };
  });
}
watch(
  () => [route.query.kind, route.query.family, route.query.entry],
  () => {
    edit.value = null;
    keyword.value = '';
    family.value = typeof route.query.family === 'string' ? route.query.family : '';
    focusId.value = Number(route.query.entry) || 0;
    void load();
  },
  { immediate: true },
);
function activate(tab: DictKind, group?: number) {
  if (tab === kind.value && !group) return;
  void router.replace({
    name: 'org-dict',
    query: { kind: tab, family: group ? String(group) : undefined },
  });
}
function locate(id: number) {
  if (!shown.value.some((x) => x.id === id)) keyword.value = '';
  focusId.value = id;
  nextTick(() => document.getElementById('dict-node-' + id)?.scrollIntoView({ block: 'nearest' }));
}
function create(child = false) {
  let parent: number | null = null;
  if (kind.value === 'departments')
    parent = child
      ? (selected.value?.id ?? null)
      : (items.value.find((i) => !i.parentId && i.active)?.id ??
        items.value.find((i) => i.active)?.id ??
        null);
  if (kind.value === 'categories' && child) parent = selected.value?.id ?? null;
  if (kind.value === 'devices' && family.value) parent = Number(family.value) || null;
  edit.value = { entry: null, parent };
}
async function saved(id: number) {
  edit.value = null;
  focusId.value = id;
  keyword.value = '';
  family.value = '';
  await Promise.all([load(), ensureGlobalOptions(true).catch(() => undefined)]);
  await nextTick();
  detailTitle.value?.focus({ preventScroll: true });
  locate(id);
}
watch(edit, (value) => {
  if (value) void ensureGlobalOptions().catch(() => undefined);
});
</script>

<template>
  <div class="directory">
    <PageHeader
      title="组织、设备与字典"
      subtitle="维护用于人员匹配和分发的稳定编码。移动或停用前，可以逐项核对实际影响。"
      code="A02"
    >
      <template #actions>
        <button type="button" class="btn btn-secondary" @click="load">
          <RefreshCw :size="15" />刷新
        </button>
        <button v-if="data?.canCreate" type="button" class="btn btn-primary" @click="create()">
          <Plus :size="15" />新建{{ active.single }}
        </button>
      </template>
    </PageHeader>
    <div class="directory-tabs" role="group" aria-label="字典类型">
      <button
        v-for="t in tabs"
        :key="t.kind"
        type="button"
        :aria-pressed="kind === t.kind"
        @click="activate(t.kind)"
      >
        {{ t.label }}
      </button>
    </div>
    <ErrorBanner
      v-if="state.phase.value === 'error' && state.error.value"
      :message="state.error.value.message"
      :code="state.error.value.code"
      :trace-id="state.error.value.traceId"
      @retry="load"
    />
    <div v-else-if="!data" class="surface-card feedback" role="status">正在读取目录…</div>
    <section v-else class="directory-split surface-card">
      <aside class="index" :aria-label="active.label">
        <div class="index-tools">
          <div class="search">
            <Search :size="16" aria-hidden="true" />
            <input
              v-model="keyword"
              type="search"
              class="field-input"
              aria-label="搜索目录"
              :placeholder="kind === 'departments' ? '搜索名称、编码或负责人' : '搜索名称或编码'"
            />
          </div>
          <select
            v-if="kind === 'devices'"
            v-model="family"
            class="field-select"
            aria-label="按产品系列筛选"
          >
            <option value="">全部产品系列</option>
            <option v-for="p in data.products" :key="p.id" :value="String(p.id)">
              {{ p.name }}
            </option>
            <option value="0">尚未归入系列</option>
          </select>
          <div class="index-summary">
            <span>{{ data.global ? '全企业' : '管辖范围内' }}</span><span
              >{{ shown.length }} / {{ items.length }} 项</span
            >
          </div>
        </div>
        <div class="index-scroll">
          <button
            v-for="item in shown"
            :id="'dict-node-' + item.id"
            :key="item.id"
            type="button"
            class="node"
            :aria-label="item.name"
            :aria-pressed="item.id === selected?.id"
            :style="{
              paddingLeft:
                (hierarchical && !keyword ? Math.min(5, parents(item).length) * 16 : 0) + 10 + 'px',
            }"
            @click="locate(item.id)"
          >
            <Building2 v-if="kind === 'departments'" :size="15" /><Layers3
              v-else-if="kind === 'products'"
              :size="15"
            /><CircleDot v-else :size="13" />
            <span>{{ item.name }}</span>
            <small v-if="!item.active">已停用</small>
            <small v-else-if="kind === 'departments'">{{ item.people }}</small>
            <small v-else-if="kind === 'products'">{{ item.children }}</small>
          </button>
        </div>
      </aside>
      <div v-if="selected" class="detail">
        <div v-if="parents(selected).length" class="breadcrumb">
          <template v-for="part in parents(selected)" :key="part.id">
            <button
              type="button"
              class="path-item"
              @click="
                kind === 'devices'
                  ? router.replace({
                      name: 'org-dict',
                      query: { kind: 'products', entry: String(part.id) },
                    })
                  : locate(part.id)
              "
            >
              {{ part.name }}
            </button>
            <ChevronRight :size="13" />
          </template>
          <span>{{ selected.name }}</span>
        </div>
        <div class="directory-heading">
          <div>
            <div class="name-line">
              <h2 ref="detailTitle" tabindex="-1">{{ selected.name }}</h2>
              <StatusBadge
                :label="selected.active ? '启用' : '已停用'"
                :tone="selected.active ? 'success' : 'neutral'"
              />
            </div>
            <div class="code-line mono">{{ selected.code }}</div>
          </div>
          <div class="edit-tools" v-if="data.canCreate">
            <button
              v-if="hierarchical && selected.active"
              type="button"
              class="btn btn-secondary btn-sm"
              @click="create(true)"
            >
              <Plus :size="14" />新增子{{ active.single }}
            </button>
            <button
              type="button"
              class="btn btn-secondary btn-sm"
              @click="edit = { entry: selected, parent: null }"
            >
              <Edit3 :size="14" />编辑条目
            </button>
          </div>
        </div>
        <dl class="figures">
          <div v-if="kind === 'departments'">
            <dt>部门负责人</dt>
            <dd>
              {{ selected.leaderRestricted ? '范围外' : selected.leader || '暂未指定'
              }}<small v-if="selected.leaderUnavailable">需重新指派</small>
            </dd>
          </div>
          <div v-if="kind !== 'categories'">
            <dt>{{ kind === 'departments' ? '直属在岗' : '关联在岗' }}</dt>
            <dd>{{ selected.people }} 人</dd>
          </div>
          <div v-if="hierarchical || kind === 'products'">
            <dt>{{ kind === 'products' ? '启用的机型' : '启用的下级' }}</dt>
            <dd>{{ selected.children }} 项</dd>
          </div>
          <div v-if="kind === 'devices'">
            <dt>产品系列</dt>
            <dd>
              {{ selected.parentId ? headings.get(selected.parentId)?.name : '尚未归入系列' }}
            </dd>
          </div>
          <div v-if="kind === 'devices' && selected.revisions != null">
            <dt>关联修订</dt>
            <dd>{{ selected.revisions }} 个</dd>
          </div>
          <div v-if="hierarchical && selected.assets != null">
            <dt>在管资产</dt>
            <dd>{{ selected.assets }} 项</dd>
          </div>
        </dl>
        <div class="detail-block" v-if="kind === 'products'">
          <button type="button" class="btn btn-secondary" @click="activate('devices', selected.id)">
            查看本系列机型<ArrowUpRight :size="14" />
          </button>
        </div>
        <div class="detail-block" v-if="children.length">
          <h3>直属下级</h3>
          <div class="children">
            <button
              v-for="part in children"
              :key="part.id"
              type="button"
              class="child"
              @click="locate(part.id)"
            >
              {{ part.name }}{{ part.active ? '' : '（已停用）' }}<ChevronRight :size="13" />
            </button>
          </div>
        </div>
        <div class="detail-block" v-if="filter">
          <div class="block-title">
            <h3>
              {{ teamLabel
              }}<span v-if="memberState.data.value"> · {{ memberState.data.value.total }}</span>
            </h3>
            <RouterLink :to="{ name: 'members', query: filter }" class="view-all"
              >查看{{ teamLabel }}<ArrowUpRight :size="14"
            /></RouterLink>
          </div>
          <ErrorBanner
            v-if="memberState.error.value"
            :message="memberState.error.value.message"
            @retry="loadMembers"
          />
          <div v-else-if="memberState.phase.value === 'loading'" class="hint" role="status">
            正在读取成员…
          </div>
          <div v-else-if="memberState.data.value?.items.length" class="team">
            <div v-for="person in memberState.data.value.items" :key="person.id" class="person">
              <strong>{{ person.name }}</strong><span class="mono">{{ person.employeeNo }}</span>
              <span>{{ kind === 'departments' ? person.job : person.department }}</span>
              <span :class="!person.employed ? 'off' : ''">{{
                !person.employed
                  ? '已离职'
                  : person.status === 'DISABLED'
                    ? '已停用'
                    : person.status === 'PENDING'
                      ? '待激活'
                      : '在岗'
              }}</span>
            </div>
            <p class="hint" v-if="memberState.data.value.total > 5">
              仅列出前 5 人，完整名单包含离职和停用记录。
            </p>
          </div>
          <p v-else class="hint">当前范围没有关联成员。</p>
        </div>
        <p v-if="!data.canCreate" class="hint">
          该字典由企业统一维护，你可在管辖范围内核对关联人员。
        </p>
        <p v-if="kind === 'categories'" class="hint">
          调整分类只改变资料归属，不会改变阅读和下载权限。
        </p>
        <RouterLink
          v-if="kind === 'devices' && hasPermission('assets')"
          :to="{ name: 'assets', query: { deviceId: selected.id } }"
          class="view-all"
          >查找有权查看的相关资产<ArrowUpRight :size="14"
        /></RouterLink>
      </div>
      <EmptyState
        v-else
        :title="items.length ? '没有符合条件的条目' : '尚未创建' + active.single"
        :description="
          items.length
            ? '请更换关键词或筛选范围。'
            : data.canCreate
              ? '可从右上方新建条目。'
              : '请联系企业管理员。'
        "
      />
    </section>
    <DirectoryDrawer
      v-if="edit && data"
      :kind="kind"
      :label="active.single"
      :entry="edit.entry"
      :overview="data"
      :products="data.products"
      :parent="edit.parent"
      @close="edit = null"
      @done="saved"
    />
  </div>
</template>
<style scoped>
.directory,
.index,
.detail {
  min-width: 0;
}
.directory-tabs,
.edit-tools,
.children,
.name-line,
.breadcrumb,
.view-all,
.child,
.block-title,
.directory-heading,
.index-summary,
.node {
  display: flex;
  align-items: center;
  gap: 8px;
}
.directory-tabs,
.children,
.name-line,
.directory-heading,
.breadcrumb,
.block-title,
.edit-tools {
  flex-wrap: wrap;
}
.directory-heading,
.index-summary,
.block-title {
  justify-content: space-between;
}
.directory-tabs {
  margin-bottom: 16px;
  border-bottom: 1px solid var(--border-default);
  gap: 0 18px;
}
.directory-tabs button,
.node,
.path-item,
.child {
  background: none;
  border: 0;
  color: var(--ink-secondary);
  cursor: pointer;
  font: inherit;
}
.directory-tabs button {
  padding: 8px 2px 10px;
  border-bottom: 2px solid transparent;
  white-space: nowrap;
  font-size: 14px;
}
.directory-tabs button[aria-pressed='true'] {
  color: var(--accent);
  border-bottom-color: currentColor;
  font-weight: 600;
}
.directory-split {
  display: grid;
  grid-template-columns: minmax(232px, 28%) minmax(0, 1fr);
  min-height: 470px;
  overflow: hidden;
}
.index {
  border-right: 1px solid var(--border-subtle);
}
.index-tools {
  padding: 16px 16px 8px;
  display: grid;
  gap: 10px;
}
.search {
  position: relative;
}
.search svg {
  position: absolute;
  left: 11px;
  top: 50%;
  transform: translateY(-50%);
  color: var(--ink-muted);
}
.search input {
  padding-left: 34px;
}
.index-summary,
.hint,
.breadcrumb,
.code-line,
.person span {
  font-size: 13px;
  color: var(--ink-muted);
  line-height: 1.55;
}
.index-summary {
  font-size: 12px;
}
.index-scroll {
  overflow: auto;
  max-height: max(310px, calc(100vh - 345px));
  padding: 0 10px 14px;
}
.node {
  width: 100%;
  padding: 10px;
  border-radius: var(--radius-sm);
  text-align: left;
  font-size: 14px;
  color: var(--ink-primary);
}
.node span {
  overflow-wrap: anywhere;
}
.node svg,
.node small {
  flex: none;
  color: var(--ink-muted);
}
.node small {
  margin-left: auto;
  font-size: 12px;
}
.node:hover,
.child:hover {
  background: var(--bg-canvas);
}
.node[aria-pressed='true'] {
  color: var(--accent-active);
  background: var(--accent-soft);
  font-weight: 600;
}
.node[aria-pressed='true'] svg,
.node[aria-pressed='true'] small {
  color: var(--accent);
}
.feedback,
.detail {
  padding: 24px;
}
.breadcrumb {
  font-size: 12px;
  gap: 4px;
  margin-bottom: 14px;
}
.path-item {
  padding: 0;
  color: var(--ink-muted);
}
.path-item:hover,
.directory-tabs button:hover,
.view-all {
  color: var(--accent);
}
.view-all {
  font-weight: 500;
  font-size: 13px;
  gap: 5px;
  width: fit-content;
}
.directory-heading > div,
.detail * {
  min-width: 0;
  overflow-wrap: anywhere;
}
h2,
h3,
dd,
dt {
  margin: 0;
}
h2 {
  font-size: 20px;
  line-height: 1.4;
  outline: none;
}
h3 {
  font-size: 15px;
}
.code-line {
  margin-top: 4px;
}
.figures {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(115px, 1fr));
  gap: 14px;
  padding: 17px 16px;
  margin: 20px 0 0;
  border-radius: var(--radius-sm);
  background: var(--bg-canvas);
}
dt {
  font-size: 13px;
  color: var(--ink-muted);
}
dd {
  font-size: 16px;
  font-weight: 600;
  margin-top: 6px;
}
dd small {
  display: block;
  font-size: 12px;
  color: var(--tone-warning-fg);
}
.detail-block {
  margin-top: 24px;
}
.children,
.team {
  margin-top: 12px;
}
.child {
  padding: 6px 10px;
  gap: 5px;
  font-size: 13px;
  border: 1px solid var(--border-default);
  border-radius: var(--radius-sm);
}
.person {
  display: grid;
  align-items: center;
  grid-template-columns: 1.1fr 1fr 1.4fr auto;
  gap: 8px;
  border-top: 1px solid var(--border-subtle);
  padding: 12px 2px;
  font-size: 13px;
}
.person strong {
  font-weight: 500;
}
.person .off {
  color: var(--tone-warning-fg);
}
.hint {
  margin: 14px 0 0;
}
@media (max-width: 990px) {
  .directory-split {
    grid-template-columns: minmax(0, 1fr);
  }
  .index-scroll {
    max-height: 210px;
  }
  .index {
    border-right: none;
    border-bottom: 1px solid var(--border-subtle);
  }
  .detail {
    padding: 16px;
  }
}
@media (max-width: 540px) {
  .directory-tabs {
    gap: 0 12px;
  }
  .person {
    grid-template-columns: 1fr 1fr;
  }
  .person span:nth-child(even) {
    text-align: right;
  }
}
</style>
