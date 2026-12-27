<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import {
  Edit3,
  FilePlus2,
  FileText,
  Folder,
  FolderOpen,
  FolderPlus,
  RefreshCw,
  Trash2,
  Unlink,
} from 'lucide-vue-next';
import {
  deleteFolder,
  fetchAssets,
  fetchFolders,
  saveFolder,
  updateFolderItem,
} from '@/api/assets';
import EmptyState from '@/components/common/EmptyState.vue';
import ErrorBanner from '@/components/common/ErrorBanner.vue';
import PageHeader from '@/components/common/PageHeader.vue';
import PaginationBar from '@/components/common/PaginationBar.vue';
import SlideDrawer from '@/components/common/SlideDrawer.vue';
import StatusBadge from '@/components/common/StatusBadge.vue';
import { useAsyncState } from '@/composables/useAsyncState';
import { requestConfirm } from '@/composables/useConfirm';
import { pushToast } from '@/composables/useToast';
import { useAuth } from '@/stores/auth';
import type { PageResponse } from '@/types/api';
import type { AssetItem, FolderItem } from '@/types/domain';
import { formatErrorMessage } from '@/utils/errors';
import { formatAssetType, formatDateTime, formatStatusBadge } from '@/utils/format';

interface FolderNode extends FolderItem {
  depth: number;
}

const { user } = useAuth();
const foldersState = useAsyncState<FolderItem[]>();
const assetsState = useAsyncState<PageResponse<AssetItem>>((r) => r.items.length === 0);

// null 表示“我负责的资产”，-1 表示“全部可访问工作文件”，>0 表示具体个人文件夹 ID
const selectedScope = ref<number | null>(null);
const searchQuery = ref('');
const page = ref(1);
const size = ref(20);

// 文件夹新建/重命名/移动抽屉
const folderDrawerOpen = ref(false);
const editingFolder = ref<FolderItem | null>(null);
const folderSaving = ref(false);
const folderForm = reactive({
  name: '',
  parentId: 0,
});

// 添加资产引用到当前文件夹抽屉
const addItemOpen = ref(false);
const addItemLoading = ref(false);
const addCandidates = ref<AssetItem[]>([]);
const addSearch = ref('');

const flatTree = computed<FolderNode[]>(() => {
  const list = foldersState.data.value ?? [];
  const byParent = new Map<number, FolderItem[]>();
  for (const item of list) {
    const p = item.parentId || 0;
    const arr = byParent.get(p) ?? [];
    arr.push(item);
    byParent.set(p, arr);
  }
  const result: FolderNode[] = [];
  const visited = new Set<number>();

  function walk(parentId: number, depth: number): void {
    const children = byParent.get(parentId) ?? [];
    for (const child of children) {
      if (visited.has(child.id)) continue;
      visited.add(child.id);
      result.push({ ...child, depth });
      walk(child.id, depth + 1);
    }
  }
  walk(0, 0);
  // 兜底任何游离节点
  for (const item of list) {
    if (!visited.has(item.id)) {
      result.push({ ...item, depth: 0 });
    }
  }
  return result;
});

const activeFolder = computed<FolderItem | null>(() => {
  if (selectedScope.value === null || selectedScope.value <= 0) return null;
  return (foldersState.data.value ?? []).find((f) => f.id === selectedScope.value) ?? null;
});

const breadcrumbPath = computed<string>(() => {
  if (selectedScope.value === null) return '我负责的资产';
  if (selectedScope.value === -1) return '全部工作可见资产';
  const map = new Map((foldersState.data.value ?? []).map((f) => [f.id, f]));
  const names: string[] = [];
  let cur = activeFolder.value;
  const seen = new Set<number>();
  while (cur && !seen.has(cur.id)) {
    seen.add(cur.id);
    names.unshift(cur.name);
    cur = cur.parentId ? (map.get(cur.parentId) ?? null) : null;
  }
  return names.join(' / ') || '个人文件夹';
});

function descendantIdsOf(rootId: number): Set<number> {
  const list = foldersState.data.value ?? [];
  const res = new Set<number>([rootId]);
  let changed = true;
  while (changed) {
    changed = false;
    for (const f of list) {
      if (res.has(f.parentId) && !res.has(f.id)) {
        res.add(f.id);
        changed = true;
      }
    }
  }
  return res;
}

const movableParentOptions = computed(() => {
  const blocked = editingFolder.value ? descendantIdsOf(editingFolder.value.id) : new Set<number>();
  return flatTree.value.filter((n) => !blocked.has(n.id));
});

const filteredAddCandidates = computed(() => {
  const q = addSearch.value.trim().toLowerCase();
  if (!q) return addCandidates.value;
  return addCandidates.value.filter(
    (a) => a.code.toLowerCase().includes(q) || a.title.toLowerCase().includes(q),
  );
});

async function loadFolders(): Promise<void> {
  await foldersState.execute((signal) => fetchFolders(signal));
}

async function loadAssets(): Promise<void> {
  await assetsState.execute((signal) =>
    fetchAssets(
      {
        q: searchQuery.value.trim() || undefined,
        mine: selectedScope.value === null ? true : undefined,
        folderId:
          selectedScope.value !== null && selectedScope.value > 0 ? selectedScope.value : undefined,
        page: page.value,
        size: size.value,
      },
      signal,
    ),
  );
}

function selectScope(scope: number | null): void {
  selectedScope.value = scope;
  page.value = 1;
  void loadAssets();
}

function openFolderDrawer(target?: FolderItem, defaultParentId?: number): void {
  editingFolder.value = target ?? null;
  folderForm.name = target?.name ?? '';
  folderForm.parentId = target ? target.parentId : (defaultParentId ?? 0);
  folderDrawerOpen.value = true;
}

async function handleSaveFolder(): Promise<void> {
  const name = folderForm.name.trim();
  if (!name) {
    pushToast({ tone: 'warning', title: '请输入文件夹名称' });
    return;
  }
  folderSaving.value = true;
  try {
    await saveFolder({ name, parentId: folderForm.parentId }, editingFolder.value?.id);
    folderDrawerOpen.value = false;
    pushToast({ tone: 'success', title: editingFolder.value ? '文件夹已更新' : '文件夹已创建' });
    await loadFolders();
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({
      tone: 'danger',
      title: '保存文件夹失败',
      description: f.message,
      traceId: f.traceId,
    });
  } finally {
    folderSaving.value = false;
  }
}

async function handleDeleteFolder(folder: FolderItem): Promise<void> {
  const c = await requestConfirm({
    title: `删除个人文件夹“${folder.name}”`,
    description: '删除文件夹前请先移走其中的条目与子文件夹；删除不会影响原资产、分类或他人权限。',
    danger: true,
    confirmText: '确认删除',
  });
  if (!c.confirmed) return;
  try {
    await deleteFolder(folder.id);
    if (selectedScope.value === folder.id) {
      selectedScope.value = null;
      await loadAssets();
    }
    pushToast({ tone: 'success', title: '文件夹已删除' });
    await loadFolders();
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({ tone: 'danger', title: '删除失败', description: f.message, traceId: f.traceId });
  }
}

async function openAddAssetDrawer(): Promise<void> {
  if (!activeFolder.value) return;
  addItemOpen.value = true;
  addItemLoading.value = true;
  addSearch.value = '';
  try {
    const res = await fetchAssets({ page: 1, size: 100 });
    addCandidates.value = res.items;
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({
      tone: 'danger',
      title: '加载可选资产失败',
      description: f.message,
      traceId: f.traceId,
    });
  } finally {
    addItemLoading.value = false;
  }
}

async function handleAddAssetRef(asset: AssetItem): Promise<void> {
  if (!activeFolder.value) return;
  try {
    await updateFolderItem(activeFolder.value.id, { assetId: asset.id, remove: false });
    pushToast({
      tone: 'success',
      title: `已将 ${asset.code} 加入“${activeFolder.value.name}”`,
      description: '仅保存个人整理引用，不改变资产共享或权限范围。',
    });
    await loadAssets();
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({
      tone: 'danger',
      title: '添加引用失败',
      description: f.message,
      traceId: f.traceId,
    });
  }
}

async function handleRemoveAssetRef(asset: AssetItem): Promise<void> {
  if (!activeFolder.value) return;
  const c = await requestConfirm({
    title: `从“${activeFolder.value.name}”移出 ${asset.code}`,
    description: '仅从此个人文件夹移除引用，不会更改原资产、分类、共享范围或其他文件夹中的引用。',
    confirmText: '仅从此文件夹移除',
  });
  if (!c.confirmed) return;
  try {
    await updateFolderItem(activeFolder.value.id, { assetId: asset.id, remove: true });
    pushToast({ tone: 'success', title: '已从当前文件夹移除' });
    await loadAssets();
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({ tone: 'danger', title: '移除失败', description: f.message, traceId: f.traceId });
  }
}

onMounted(() => {
  void loadFolders();
  void loadAssets();
});
</script>

<template>
  <div>
    <PageHeader
      title="我的工作文件"
      subtitle="按个人文件夹自由整理有权访问的工作资产，文件夹仅记录个人整理关系，不改变原资产或权限"
      code="A09-01 / A09-04"
    >
      <template #actions>
        <button
          type="button"
          class="btn btn-secondary"
          @click="
            loadFolders();
            loadAssets();
          "
        >
          <RefreshCw :size="15" />
          <span>刷新</span>
        </button>
        <button
          type="button"
          class="btn btn-primary"
          @click="openFolderDrawer(undefined, activeFolder?.id ?? 0)"
        >
          <FolderPlus :size="15" />
          <span>新建文件夹</span>
        </button>
      </template>
    </PageHeader>

    <div class="work-layout">
      <!-- 左侧个人目录树 -->
      <aside class="surface-card tree-pane" aria-label="个人文件夹目录树">
        <div class="tree-head">
          <strong>目录导航</strong>
        </div>

        <ul class="tree-list">
          <li>
            <button
              type="button"
              class="tree-row"
              :class="{ 'is-active': selectedScope === null }"
              @click="selectScope(null)"
            >
              <FolderOpen :size="15" />
              <span>我负责的资产</span>
            </button>
          </li>
          <li>
            <button
              type="button"
              class="tree-row"
              :class="{ 'is-active': selectedScope === -1 }"
              @click="selectScope(-1)"
            >
              <Folder :size="15" />
              <span>全部工作可见</span>
            </button>
          </li>
        </ul>

        <div class="tree-divider">个人文件夹</div>

        <ErrorBanner
          v-if="foldersState.phase.value === 'error' && foldersState.error.value"
          style="margin: 8px"
          :message="foldersState.error.value.message"
          :code="foldersState.error.value.code"
          @retry="loadFolders"
        />

        <div v-else-if="flatTree.length === 0" class="tree-empty">
          尚未创建个人文件夹，可点击右上角“新建文件夹”。
        </div>

        <ul v-else class="tree-list">
          <li v-for="node in flatTree" :key="node.id" class="folder-item-wrap">
            <button
              type="button"
              class="tree-row"
              :class="{ 'is-active': selectedScope === node.id }"
              :style="{ paddingLeft: `${12 + node.depth * 16}px` }"
              @click="selectScope(node.id)"
            >
              <FolderOpen v-if="selectedScope === node.id" :size="15" class="folder-accent" />
              <Folder v-else :size="15" class="folder-muted" />
              <span class="folder-name">{{ node.name }}</span>
            </button>
            <div class="folder-ops">
              <button
                type="button"
                class="icon-mini"
                title="重命名或移动"
                @click="openFolderDrawer(node)"
              >
                <Edit3 :size="13" />
              </button>
              <button
                type="button"
                class="icon-mini is-danger"
                title="删除文件夹"
                @click="handleDeleteFolder(node)"
              >
                <Trash2 :size="13" />
              </button>
            </div>
          </li>
        </ul>
      </aside>

      <!-- 右侧工作文件主列表 -->
      <section class="surface-card content-pane">
        <div class="content-head">
          <div>
            <strong class="path-title">{{ breadcrumbPath }}</strong>
            <span v-if="assetsState.data.value" class="muted" style="margin-left: 8px">
              共 {{ assetsState.data.value.total }} 项
            </span>
          </div>
          <div class="content-actions">
            <input
              v-model="searchQuery"
              type="search"
              class="field-input mini-search"
              placeholder="搜编号或标题…"
              @keyup.enter="
                page = 1;
                loadAssets();
              "
            />
            <button
              v-if="activeFolder"
              type="button"
              class="btn btn-primary btn-sm"
              @click="openAddAssetDrawer"
            >
              <FilePlus2 :size="14" />
              <span>添加资产到此文件夹</span>
            </button>
          </div>
        </div>

        <ErrorBanner
          v-if="assetsState.phase.value === 'error' && assetsState.error.value"
          style="margin: 16px"
          :title="assetsState.error.value.title"
          :code="assetsState.error.value.code"
          :message="assetsState.error.value.message"
          :trace-id="assetsState.error.value.traceId"
          @retry="loadAssets"
        />

        <div v-else-if="assetsState.phase.value === 'loading'" class="pad-16">
          <div
            v-for="i in 4"
            :key="i"
            class="skeleton-bar"
            style="height: 46px; margin-bottom: 10px"
          />
        </div>

        <EmptyState
          v-else-if="!assetsState.data.value || assetsState.data.value.items.length === 0"
          :title="activeFolder ? `“${activeFolder.name}”中暂无资产引用` : '当前视图暂无资产'"
          :description="
            activeFolder
              ? '点击“添加资产到此文件夹”归集您有权访问的资料，原权限收回后系统将自动隐藏无权条目。'
              : '创建资产或被邀请协作后，相关工作文件会出现在这里。'
          "
          :action-label="activeFolder ? '添加资产引用' : undefined"
          @action="openAddAssetDrawer"
        />

        <template v-else>
          <div class="table-scroll">
            <table class="data-table">
              <thead>
                <tr>
                  <th>资产编号与标题</th>
                  <th>类型</th>
                  <th>修订状态</th>
                  <th>责任人</th>
                  <th>更新时间</th>
                  <th>操作</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="a in assetsState.data.value.items" :key="a.id">
                  <td>
                    <RouterLink :to="`/assets/${a.id}`" class="asset-link">
                      <FileText :size="15" class="folder-accent" />
                      <div>
                        <div class="mono muted">{{ a.code }}</div>
                        <strong>{{ a.title }}</strong>
                      </div>
                    </RouterLink>
                  </td>
                  <td>{{ formatAssetType(a.type) }}</td>
                  <td>
                    <StatusBadge
                      v-if="a.revisionStatus"
                      :label="`${a.revisionNo ? `V${a.revisionNo} ` : ''}${formatStatusBadge(a.revisionStatus).label}`"
                      :tone="formatStatusBadge(a.revisionStatus).tone"
                    />
                    <span v-else class="muted">尚无修订</span>
                  </td>
                  <td>{{ a.owner }}</td>
                  <td class="mono muted">{{ formatDateTime(a.updatedAt, user?.timezone) }}</td>
                  <td class="ops">
                    <RouterLink :to="`/assets/${a.id}`" class="btn btn-secondary btn-sm">
                      打开
                    </RouterLink>
                    <button
                      v-if="activeFolder"
                      type="button"
                      class="btn btn-ghost btn-sm"
                      @click="handleRemoveAssetRef(a)"
                    >
                      <Unlink :size="14" />
                      <span>移出</span>
                    </button>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
          <PaginationBar
            :page="assetsState.data.value.page"
            :size="assetsState.data.value.size"
            :total="assetsState.data.value.total"
            @update:page="
              page = $event;
              loadAssets();
            "
            @update:size="
              size = $event;
              loadAssets();
            "
          />
        </template>
      </section>
    </div>

    <!-- 新建/重命名/移动文件夹抽屉 -->
    <SlideDrawer
      :open="folderDrawerOpen"
      :title="editingFolder ? `编辑或移动文件夹 · ${editingFolder.name}` : '新建个人文件夹'"
      subtitle="同级目录不可重名，不能移动到自身或下级子目录"
      width="420px"
      @close="folderDrawerOpen = false"
    >
      <div class="form-stack">
        <div>
          <label class="field-label" for="f-name">
            文件夹名称 <span class="field-required">*</span>
          </label>
          <input
            id="f-name"
            v-model="folderForm.name"
            class="field-input"
            placeholder="例如：C200 换版待审"
          />
        </div>
        <div>
          <label class="field-label" for="f-parent">上级目录</label>
          <select id="f-parent" v-model.number="folderForm.parentId" class="field-select">
            <option :value="0">根目录</option>
            <option v-for="n in movableParentOptions" :key="n.id" :value="n.id">
              {{ '　'.repeat(n.depth) }}{{ n.name }}
            </option>
          </select>
        </div>
      </div>
      <template #footer>
        <button type="button" class="btn btn-secondary" @click="folderDrawerOpen = false">
          取消
        </button>
        <button
          type="button"
          class="btn btn-primary"
          :disabled="folderSaving"
          @click="handleSaveFolder"
        >
          {{ folderSaving ? '保存中…' : '保存' }}
        </button>
      </template>
    </SlideDrawer>

    <!-- 添加资产引用抽屉 -->
    <SlideDrawer
      :open="addItemOpen"
      :title="activeFolder ? `添加资产到“${activeFolder.name}”` : '添加资产引用'"
      subtitle="仅显示您当前有权访问的资产，添加引用不会扩大任何人权限"
      width="500px"
      @close="addItemOpen = false"
    >
      <div class="form-stack">
        <input
          v-model="addSearch"
          type="search"
          class="field-input"
          placeholder="输入资产编号或标题筛选…"
        />
        <div v-if="addItemLoading" class="muted">正在加载可选资产…</div>
        <EmptyState v-else-if="filteredAddCandidates.length === 0" title="没有可选的资产" />
        <ul v-else class="cand-list">
          <li v-for="a in filteredAddCandidates" :key="a.id" class="cand-row">
            <div>
              <div class="mono muted">{{ a.code }}</div>
              <strong>{{ a.title }}</strong>
            </div>
            <button type="button" class="btn btn-secondary btn-sm" @click="handleAddAssetRef(a)">
              加入
            </button>
          </li>
        </ul>
      </div>
    </SlideDrawer>
  </div>
</template>

<style scoped>
.work-layout {
  display: grid;
  grid-template-columns: 270px minmax(0, 1fr);
  gap: 16px;
  align-items: start;
}

.tree-pane {
  overflow: hidden;
  padding-bottom: 10px;
}

.tree-head {
  padding: 12px 14px;
  font-size: 13px;
  background: var(--bg-subtle);
  border-bottom: 1px solid var(--border-subtle);
}

.tree-divider {
  padding: 10px 14px 4px;
  font-size: 11.5px;
  font-weight: 600;
  color: var(--ink-muted);
  border-top: 1px solid var(--border-subtle);
  margin-top: 6px;
}

.tree-list {
  list-style: none;
  margin: 0;
  padding: 6px;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.folder-item-wrap {
  display: flex;
  align-items: center;
  gap: 4px;
}

.tree-row {
  flex: 1 1 auto;
  min-width: 0;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 7px 10px;
  border-radius: var(--radius-sm);
  border: none;
  background: transparent;
  color: var(--ink-secondary);
  font-size: 13px;
  text-align: left;
}

.tree-row:hover {
  background: var(--bg-hover);
  color: var(--ink-primary);
}

.tree-row.is-active {
  background: var(--accent-soft);
  color: var(--accent);
  font-weight: 600;
}

.folder-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.folder-ops {
  display: flex;
  gap: 2px;
  flex-shrink: 0;
}

.icon-mini {
  border: none;
  background: transparent;
  color: var(--ink-muted);
  padding: 4px;
  border-radius: 4px;
}

.icon-mini:hover {
  background: var(--bg-hover);
  color: var(--ink-primary);
}

.icon-mini.is-danger:hover {
  color: var(--tone-danger-fg);
}

.folder-accent {
  color: var(--accent);
  flex-shrink: 0;
}

.folder-muted {
  color: var(--ink-muted);
  flex-shrink: 0;
}

.tree-empty {
  padding: 14px;
  font-size: 12.5px;
  color: var(--ink-muted);
}

.content-pane {
  overflow: hidden;
}

.content-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 12px 16px;
  border-bottom: 1px solid var(--border-subtle);
  flex-wrap: wrap;
}

.path-title {
  font-size: 14.5px;
}

.content-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.mini-search {
  width: 200px;
  height: 32px;
}

.pad-16 {
  padding: 16px;
}

.table-scroll {
  overflow-x: auto;
}

.data-table {
  width: 100%;
  border-collapse: collapse;
  min-width: 680px;
  font-size: 13px;
}

.data-table th {
  text-align: left;
  padding: 10px 14px;
  font-size: 12px;
  color: var(--ink-muted);
  background: var(--bg-subtle);
  border-bottom: 1px solid var(--border-subtle);
}

.data-table td {
  padding: 11px 14px;
  border-bottom: 1px solid var(--border-subtle);
}

.asset-link {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  color: var(--ink-primary);
}

.asset-link:hover strong {
  color: var(--accent);
}

.ops {
  display: flex;
  gap: 6px;
}

.muted {
  font-size: 12px;
  color: var(--ink-muted);
}

.form-stack {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.cand-list {
  list-style: none;
  margin: 0;
  padding: 0;
}

.cand-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 10px 0;
  border-top: 1px solid var(--border-subtle);
}

@media (max-width: 860px) {
  .work-layout {
    grid-template-columns: 1fr;
  }
}
</style>
