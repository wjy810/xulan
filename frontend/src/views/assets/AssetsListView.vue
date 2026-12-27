<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue';
import { onBeforeRouteLeave, useRoute, useRouter } from 'vue-router';
import { useUnsavedGuard } from '@/composables/useUnsavedGuard';
import {
  ArchiveRestore,
  FileText,
  Plus,
  RefreshCw,
  LayoutGrid,
  List,
  SlidersHorizontal,
  Tags,
} from 'lucide-vue-next';
import AssetThumbnail from '@/components/assets/AssetThumbnail.vue';
import CatalogDrawer from '@/components/assets/CatalogDrawer.vue';
import { parseDateTimeInZone, resolveTenantTimezone } from '@/utils/timezone';
import { fetchAssets, restoreAsset, saveAsset } from '@/api/assets';
import EmptyState from '@/components/common/EmptyState.vue';
import ErrorBanner from '@/components/common/ErrorBanner.vue';
import PageHeader from '@/components/common/PageHeader.vue';
import PaginationBar from '@/components/common/PaginationBar.vue';
import SlideDrawer from '@/components/common/SlideDrawer.vue';
import StatusBadge from '@/components/common/StatusBadge.vue';
import { useAsyncState } from '@/composables/useAsyncState';
import { requestConfirm } from '@/composables/useConfirm';
import { pushToast } from '@/composables/useToast';
import { hasAnyPermission, useAuth } from '@/stores/auth';
import { ensureGlobalOptions, useGlobalOptions } from '@/stores/options';
import type { PageResponse } from '@/types/api';
import type { AssetItem, AssetLevel, AssetType } from '@/types/domain';
import { formatErrorMessage } from '@/utils/errors';
import {
  formatAssetLevel,
  formatAssetType,
  formatDateTime,
  formatStatusBadge,
} from '@/utils/format';

const props = withDefaults(
  defineProps<{
    archiveMode?: boolean;
  }>(),
  { archiveMode: false },
);

const router = useRouter();
const route = useRoute();
const { user } = useAuth();
const { options } = useGlobalOptions();

const canAuthor = computed(() => hasAnyPermission(['author']));
const defaults = () => ({
  q: '',
  type: '',
  deviceId: '',
  categoryId: '',
  mine: false,
  tag: '',
  ownerId: '',
  departmentId: '',
  language: '',
  revisionStatus: '',
  updatedFrom: '',
  updatedTo: '',
  page: 1,
  size: 20,
});
const query = reactive(defaults());
const tenantZone = computed(() => resolveTenantTimezone(user.value?.tenantTimezone));
const gallery = ref(false);
const advanced = ref(false);
const organizing = ref(false);
const timeIssue = ref('');
const selection = ref<AssetItem[]>([]);
const allowSelect = computed(() => !props.archiveMode && canAuthor.value);
const selected = (id: number) => selection.value.some((item) => item.id === id);
const editable = computed(() => listState.data.value?.items.filter((item) => item.canEdit) ?? []);
const pageChecked = computed(
  () => editable.value.length > 0 && editable.value.every((item) => selected(item.id)),
);
const someChecked = computed(
  () => !pageChecked.value && editable.value.some((item) => selected(item.id)),
);
const extras = computed(
  () =>
    [
      query.tag,
      query.ownerId,
      query.departmentId,
      query.language,
      query.revisionStatus,
      query.updatedFrom,
      query.updatedTo,
    ].filter(Boolean).length,
);
const filtered = computed(() =>
  Boolean(
    extras.value || query.q || query.type || query.categoryId || query.deviceId || query.mine,
  ),
);
function choose(items: AssetItem[], checked: boolean) {
  const ids = new Set(items.map((item) => item.id));
  const rest = selection.value.filter((item) => !ids.has(item.id));
  const next = checked ? [...rest, ...items] : rest;
  if (next.length > 100) {
    pushToast({ tone: 'warning', title: '每次最多整理 100 项，请先清除部分选择。' });
    return;
  }
  selection.value = next;
}
function clearFilters() {
  Object.assign(query, defaults());
  timeIssue.value = '';
  selection.value = [];
  void loadAssets();
}
function organized() {
  organizing.value = false;
  selection.value = [];
  query.page = 1;
  void loadAssets();
}
function toggleView() {
  gallery.value = !gallery.value;
  void loadAssets();
}
function galleryVisibility() {
  if (!gallery.value) return;
  if (document.hidden) listState.reset();
  else void loadAssets();
}
onBeforeUnmount(() => document.removeEventListener('visibilitychange', galleryVisibility));

const previousKey = () =>
  ['asset-list', user.value?.id, route.path, history.state?.position].join(':');
function rememberList() {
  const active = document.activeElement;
  const id =
    active instanceof HTMLElement
      ? active.closest<HTMLElement>('[data-asset]')?.dataset.asset
      : null;
  try {
    sessionStorage.setItem(
      previousKey(),
      JSON.stringify({
        query,
        id,
        gallery: gallery.value,
        advanced: advanced.value,
        top: window.scrollY,
      }),
    );
  } catch {
    /* The list remains usable with browser storage disabled. */
  }
}
onBeforeRouteLeave((to) => {
  if (to.name === 'asset-detail' || /^\/assets\/\d+$/.test(to.path)) rememberList();
});

async function restoreList() {
  let top = 0;
  let id = '';
  try {
    const previous = sessionStorage.getItem(previousKey());
    if (previous) {
      const entry = JSON.parse(previous);
      Object.assign(query, entry.query);
      gallery.value = entry.gallery === true && !props.archiveMode;
      advanced.value = entry.advanced === true;
      top = Math.max(Number(entry.top) || 0, 0);
      id = String(entry.id ?? '');
    } else {
      query.q = typeof route.query.q === 'string' ? route.query.q : '';
      query.mine = route.query.mine === 'true';
      if (typeof route.query.deviceId === 'string' && /^\d+$/.test(route.query.deviceId))
        query.deviceId = route.query.deviceId;
    }
  } catch {
    /* Keep safe defaults if preferences cannot be read. */
  }
  await loadAssets();
  await nextTick();
  if (!listState.data.value) return;
  if (/^\d+$/.test(id))
    document
      .querySelector<HTMLElement>('[data-asset="' + id + '"] a')
      ?.focus({ preventScroll: true });
  if (top) window.scrollTo({ top, behavior: 'instant' });
}

const listState = useAsyncState<PageResponse<AssetItem>>((r) => r.items.length === 0);
watch(
  () => query.mine,
  (mine) => {
    if (mine) query.ownerId = '';
  },
  { flush: 'sync' },
);
watch(
  () => [
    query.q,
    query.deviceId,
    query.categoryId,
    query.type,
    query.mine,
    query.ownerId,
    query.language,
    query.departmentId,
    query.tag,
    query.revisionStatus,
    query.updatedFrom,
    query.updatedTo,
  ],
  () => {
    selection.value = [];
    timeIssue.value = '';
  },
  { flush: 'sync' },
);

const createOpen = ref(false);
const saving = ref(false);
const form = reactive<{
  title: string;
  code: string;
  type: AssetType;
  categoryId: number | null;
  departmentId: number | null;
  level: AssetLevel;
  tagsText: string;
  summary: string;
}>({
  title: '',
  code: '',
  type: 'MANUAL',
  categoryId: null,
  departmentId: null,
  level: 'RESTRICTED',
  tagsText: '',
  summary: '',
});

const createError = ref('');
const codeError = ref('');
const dirty = computed(
  () =>
    createOpen.value &&
    Boolean(
      form.title ||
      form.code ||
      form.tagsText ||
      form.summary ||
      form.categoryId ||
      form.departmentId,
    ),
);
useUnsavedGuard(dirty);
function closeCreate() {
  if (saving.value) return;
  createOpen.value = false;
}
async function loadAssets(): Promise<void> {
  const updatedFrom = parseDateTimeInZone(query.updatedFrom, tenantZone.value);
  const updatedTo = parseDateTimeInZone(query.updatedTo, tenantZone.value);
  if (updatedFrom && updatedTo && updatedFrom >= updatedTo) {
    timeIssue.value = '更新结束时间需晚于开始时间。';
    advanced.value = true;
    return;
  }
  timeIssue.value = '';
  await listState.execute((signal) =>
    fetchAssets(
      {
        q: query.q || undefined,
        type: query.type || undefined,
        deviceId: query.deviceId || undefined,
        categoryId: query.categoryId || undefined,
        status: props.archiveMode ? 'ARCHIVED' : undefined,
        mine: query.mine || undefined,
        thumbnails: gallery.value,
        departmentId: query.departmentId || undefined,
        ownerId: query.mine ? undefined : query.ownerId || undefined,
        language: query.language || undefined,
        revisionStatus: query.revisionStatus || undefined,
        tag: query.tag.trim() || undefined,
        updatedFrom,
        updatedTo,
        page: query.page,
        size: query.size,
      },
      signal,
    ),
  );
}

async function handleCreate(): Promise<void> {
  if (saving.value) return;
  codeError.value = '';
  createError.value = '';
  if (!form.title.trim()) {
    createError.value = '请输入资产标题';
    document.getElementById('a-title')?.focus();
    return;
  }
  saving.value = true;
  try {
    const tags = form.tagsText
      .split(/[,，\s]+/)
      .map((s) => s.trim())
      .filter(Boolean);
    const created = await saveAsset({
      title: form.title.trim(),
      code: form.code.trim() || undefined,
      type: form.type,
      categoryId: form.categoryId,
      departmentId: form.departmentId,
      level: form.level,
      tags,
      summary: form.summary.trim() || null,
    });
    createOpen.value = false;
    form.title = '';
    form.code = '';
    form.tagsText = '';
    form.summary = '';
    pushToast({ tone: 'success', title: '资产已创建，请继续新增首个修订版' });
    await router.push(`/assets/${created.id}`);
  } catch (err) {
    const f = formatErrorMessage(err);
    if (f.code === 'DUPLICATE' || f.message.includes('编号')) {
      codeError.value = f.code === 'DUPLICATE' ? '这个编号已被使用，请换一个编号。' : f.message;
      document.getElementById('a-code')?.focus();
      return;
    }
    pushToast({
      tone: 'danger',
      title: '创建资产失败',
      description: f.message,
      traceId: f.traceId,
    });
  } finally {
    saving.value = false;
  }
}

async function handleRestore(item: AssetItem): Promise<void> {
  const c = await requestConfirm({
    title: `恢复归档资产 ${item.code}`,
    description: '恢复后转为可编辑草稿状态，不会自动复活历史分发授权。',
    requireReason: true,
    confirmText: '确认恢复',
  });
  if (!c.confirmed) return;
  try {
    await restoreAsset(item.id, c.reason);
    pushToast({ tone: 'success', title: '资产已恢复' });
    await loadAssets();
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({ tone: 'danger', title: '恢复失败', description: f.message, traceId: f.traceId });
  }
}

watch(
  () => props.archiveMode,
  () => {
    gallery.value = false;
    advanced.value = false;
    clearFilters();
  },
);

onMounted(() => {
  document.addEventListener('visibilitychange', galleryVisibility);
  void ensureGlobalOptions().catch((err) => {
    const f = formatErrorMessage(err);
    pushToast({
      tone: 'warning',
      title: '筛选选项加载失败',
      description: f.message,
      traceId: f.traceId,
    });
  });
  void restoreList();
});
</script>

<template>
  <div>
    <PageHeader
      :title="archiveMode ? '资产归档库' : '统一资产库'"
      :subtitle="
        archiveMode
          ? '已归档资产不参与普通检索，仅保留审计追溯，恢复后不复活旧授权'
          : '按设备、语言或修订状态查找资料。勾选自己负责的资产可批量整理分类与标签。'
      "
      :code="archiveMode ? 'A08-05' : 'A06-01'"
    >
      <template #actions>
        <button v-if="!archiveMode" type="button" class="btn btn-secondary" @click="toggleView">
          <List v-if="gallery" :size="15" /><LayoutGrid v-else :size="15" />
          {{ gallery ? '列表视图' : '缩略视图' }}
        </button>
        <button type="button" class="btn btn-secondary" @click="loadAssets">
          <RefreshCw :size="15" />
          <span>刷新</span>
        </button>
        <button
          v-if="!archiveMode && canAuthor"
          type="button"
          class="btn btn-primary"
          @click="createOpen = true"
        >
          <Plus :size="15" />
          <span>新建资产</span>
        </button>
      </template>
    </PageHeader>

    <div class="surface-card toolbar">
      <input
        v-model="query.q"
        type="search"
        class="field-input search-w"
        placeholder="搜编号、标题或标签…"
        aria-label="搜索资产"
        @keyup.enter="
          query.page = 1;
          loadAssets();
        "
      />
      <select
        v-model="query.type"
        aria-label="资料类型"
        class="field-select sel-w"
        @change="
          query.page = 1;
          loadAssets();
        "
      >
        <option value="">全部类型</option>
        <option value="MANUAL">技术手册</option>
        <option value="POLICY">规范制度</option>
        <option value="IMAGE">图片素材</option>
        <option value="VIDEO">培训视频</option>
        <option value="OTHER">其他资料</option>
      </select>
      <select
        v-if="options"
        v-model="query.deviceId"
        aria-label="适用设备"
        class="field-select sel-w"
        @change="
          query.page = 1;
          loadAssets();
        "
      >
        <option value="">全部适用设备</option>
        <option v-for="d in options.devices" :key="d.id" :value="String(d.id)">{{ d.name }}</option>
      </select>
      <select
        v-if="options"
        v-model="query.categoryId"
        aria-label="资产分类"
        class="field-select sel-w"
        @change="
          query.page = 1;
          loadAssets();
        "
      >
        <option value="">全部分类</option>
        <option v-for="c in options.categories" :key="c.id" :value="String(c.id)">
          {{ c.name }}
        </option>
      </select>
      <label v-if="!archiveMode" class="mine-check">
        <input
          v-model="query.mine"
          type="checkbox"
          @change="
            query.page = 1;
            loadAssets();
          "
        />
        <span>仅看我负责</span>
      </label>
      <button
        type="button"
        class="btn btn-ghost btn-sm"
        :aria-expanded="advanced"
        @click="advanced = !advanced"
      >
        <SlidersHorizontal :size="14" />更多筛选{{ extras ? ' (' + extras + ')' : '' }}
      </button>
      <button
        type="button"
        class="btn btn-secondary btn-sm"
        @click="
          query.page = 1;
          loadAssets();
        "
      >
        查询
      </button>
      <button v-if="filtered" type="button" class="btn btn-ghost btn-sm" @click="clearFilters">
        重置
      </button>
      <form
        v-if="advanced"
        class="advanced"
        @submit.prevent="
          query.page = 1;
          loadAssets();
        "
      >
        <label
          >标签<input v-model="query.tag" class="field-input" type="search" placeholder="完整标签"
        /></label>
        <label
          >责任人<select v-model="query.ownerId" class="field-select" :disabled="query.mine">
            <option value="">{{ query.mine ? '本人' : '全部责任人' }}</option>
            <option v-for="person in options?.people" :key="person.id" :value="String(person.id)">
              {{ person.name }} · {{ person.employeeNo }}
            </option>
          </select></label
        >
        <label
          >来源部门<select v-model="query.departmentId" class="field-select">
            <option value="">全部部门</option>
            <option v-for="dept in options?.departments" :key="dept.id" :value="String(dept.id)">
              {{ dept.name }}
            </option>
          </select></label
        >
        <label
          >语种<select v-model="query.language" class="field-select">
            <option value="">全部语种</option>
            <option v-for="lang in options?.languages" :key="lang.code" :value="lang.code">
              {{ lang.name }}
            </option>
          </select></label
        >
        <label v-if="!archiveMode"
          >修订状态<select v-model="query.revisionStatus" class="field-select">
            <option value="">全部状态</option>
            <option value="NONE">尚无修订</option>
            <option
              v-for="status in ['DRAFT', 'FROZEN', 'REVIEW', 'APPROVED', 'RETURNED']"
              :key="status"
              :value="status"
            >
              {{ formatStatusBadge(status).label }}
            </option>
          </select></label
        >
        <label
          >更新起始时间<input type="datetime-local" v-model="query.updatedFrom" class="field-input"
        /></label>
        <label
          >更新结束时间（不含）<input
            type="datetime-local"
            v-model="query.updatedTo"
            class="field-input"
            :aria-invalid="Boolean(timeIssue)"
        /></label>
        <div class="apply">
          <span class="field-hint">{{ tenantZone }}</span>
          <button class="btn btn-secondary btn-sm" type="submit">应用筛选</button>
        </div>
        <p class="field-error" role="alert" v-if="timeIssue">{{ timeIssue }}</p>
      </form>
    </div>

    <section class="surface-card table-card">
      <div v-if="allowSelect && selection.length" class="selected-bar">
        <strong>已选 {{ selection.length }} 项</strong>
        <span>含其他页勾选项，切换筛选条件将清空选择</span>
        <button type="button" class="btn btn-ghost btn-sm" @click="selection = []">清空选择</button>
        <button type="button" class="btn btn-primary btn-sm" @click="organizing = true">
          <Tags :size="14" />批量整理
        </button>
      </div>
      <ErrorBanner
        v-if="listState.phase.value === 'error' && listState.error.value"
        :title="listState.error.value.title"
        :code="listState.error.value.code"
        :message="listState.error.value.message"
        :trace-id="listState.error.value.traceId"
        @retry="loadAssets"
      />
      <div v-else-if="listState.phase.value === 'loading'" class="pad-18">
        <div
          v-for="i in 5"
          :key="i"
          class="skeleton-bar"
          style="height: 46px; margin-bottom: 10px"
        />
      </div>
      <EmptyState
        v-else-if="!listState.data.value || listState.data.value.items.length === 0"
        :title="archiveMode ? '归档库暂无记录' : '暂无符合条件的资产'"
        :description="
          filtered
            ? '可修改上方筛选条件，或重置后查看全部可访问的资料。'
            : archiveMode
              ? '所有适用范围退出且无未结任务的资产可移入归档。'
              : canAuthor
                ? '点击“新建资产”登记首份资料并上传阅读件。'
                : '当前还没有与你共享的工作资料。'
        "
        :action-label="filtered ? '重置筛选' : !archiveMode && canAuthor ? '新建资产' : undefined"
        @action="filtered ? clearFilters() : (createOpen = true)"
      />
      <template v-else>
        <div v-if="gallery" class="gallery">
          <article
            v-for="a in listState.data.value.items"
            :key="a.id"
            :data-asset="a.id"
            :class="{ selected: selected(a.id) }"
          >
            <RouterLink :to="'/assets/' + a.id" class="gallery-link">
              <AssetThumbnail :item="a" />
              <div class="gallery-meta">
                <div class="gallery-head">
                  <span class="mono muted">{{ a.code }}</span>
                  <StatusBadge
                    v-if="a.revisionStatus"
                    :show-icon="false"
                    :label="
                      (a.revisionNo ? 'V' + a.revisionNo + ' ' : '') +
                      formatStatusBadge(a.revisionStatus).label
                    "
                    :tone="formatStatusBadge(a.revisionStatus).tone"
                  />
                  <span class="muted" v-else>尚无修订</span>
                </div>
                <strong>{{ a.title }}</strong>
                <span class="muted"
                  >{{ a.devices.join('、') || '通用 / 未指定' }} · {{ a.owner }}</span
                >
              </div>
            </RouterLink>
            <label v-if="allowSelect && a.canEdit" class="gallery-checkbox">
              <input
                type="checkbox"
                :aria-label="'选择 ' + a.code"
                :checked="selected(a.id)"
                @change="choose([a], !selected(a.id))"
              />
            </label>
          </article>
        </div>
        <div v-else class="table-scroll">
          <table class="data-table">
            <thead>
              <tr>
                <th v-if="allowSelect" class="select-col">
                  <input
                    type="checkbox"
                    :checked="pageChecked"
                    :indeterminate="someChecked"
                    :disabled="!editable.length"
                    aria-label="选择本页可整理资产"
                    title="仅勾选本页有权整理的资产"
                    @change="choose(editable, !pageChecked)"
                  />
                </th>
                <th>资产编号与标题</th>
                <th>类型与密级</th>
                <th>适用设备</th>
                <th>{{ query.deviceId ? '匹配修订状态' : '最新修订状态' }}</th>
                <th>责任人与部门</th>
                <th>更新时间</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="a in listState.data.value.items" :key="a.id" :data-asset="a.id">
                <td v-if="allowSelect" class="select-col">
                  <input
                    v-if="a.canEdit"
                    type="checkbox"
                    :aria-label="'选择 ' + a.code"
                    :checked="selected(a.id)"
                    @change="choose([a], !selected(a.id))"
                  />
                </td>
                <td>
                  <RouterLink :to="`/assets/${a.id}`" class="asset-link">
                    <FileText :size="15" class="row-icon" />
                    <div>
                      <div class="mono muted">{{ a.code }}</div>
                      <strong>{{ a.title }}</strong>
                      <div v-if="a.tags.length" class="tagline">{{ a.tags.join(' · ') }}</div>
                    </div>
                  </RouterLink>
                </td>
                <td>
                  <div>{{ formatAssetType(a.type) }}</div>
                  <div v-if="a.category && a.category !== formatAssetType(a.type)" class="muted">
                    {{ a.category }}
                  </div>
                  <div style="margin-top: 3px">
                    <StatusBadge
                      :label="formatAssetLevel(a.level).label"
                      :tone="formatAssetLevel(a.level).tone"
                      :show-icon="false"
                    />
                  </div>
                </td>
                <td>{{ a.devices.length ? a.devices.join('、') : '通用 / 未指定' }}</td>
                <td>
                  <StatusBadge
                    v-if="a.revisionStatus"
                    :label="`${a.revisionNo ? `V${a.revisionNo} ` : ''}${formatStatusBadge(a.revisionStatus).label}`"
                    :tone="formatStatusBadge(a.revisionStatus).tone"
                  />
                  <span v-else class="muted">尚无修订</span>
                </td>
                <td>
                  <div>{{ a.owner }}</div>
                  <div class="muted">{{ a.department }}</div>
                </td>
                <td class="mono muted">{{ formatDateTime(a.updatedAt, user?.timezone) }}</td>
                <td class="ops">
                  <RouterLink :to="`/assets/${a.id}`" class="btn btn-secondary btn-sm"
                    >详情</RouterLink
                  >
                  <button
                    v-if="archiveMode && a.canRestore"
                    type="button"
                    class="btn btn-ghost btn-sm"
                    @click="handleRestore(a)"
                  >
                    <ArchiveRestore :size="14" />
                    <span>恢复</span>
                  </button>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
        <PaginationBar
          :page="listState.data.value.page"
          :size="listState.data.value.size"
          :total="listState.data.value.total"
          @update:page="
            query.page = $event;
            loadAssets();
          "
          @update:size="
            query.size = $event;
            loadAssets();
          "
        />
      </template>
    </section>

    <CatalogDrawer
      v-if="organizing"
      :selection="selection"
      @close="organizing = false"
      @done="organized"
    />
    <SlideDrawer
      :open="createOpen"
      title="新建资产"
      subtitle="资产编号在同企业内唯一且保存后不可修改，创建后立即进入详情添加修订与阅读件"
      width="500px"
      @close="closeCreate"
    >
      <div class="form-stack">
        <div>
          <label class="field-label" for="a-title"
            >资产标题 <span class="field-required">*</span></label
          >
          <input
            id="a-title"
            maxlength="120"
            :aria-invalid="Boolean(createError)"
            :aria-describedby="createError ? 'title-error' : undefined"
            @input="createError = ''"
            v-model="form.title"
            class="field-input"
            placeholder="例如 C200 工业相机调试手册"
          />
          <div id="title-error" v-if="createError" class="field-error" role="alert">
            {{ createError }}
          </div>
        </div>
        <div class="two-cols">
          <div>
            <label class="field-label" for="a-code">可读编号（可选，留空自动生成）</label>
            <input
              id="a-code"
              maxlength="60"
              :aria-invalid="Boolean(codeError)"
              :aria-describedby="codeError ? 'code-error' : undefined"
              @input="codeError = ''"
              v-model="form.code"
              class="field-input mono"
              placeholder="例如 A-017"
            />
            <div id="code-error" v-if="codeError" class="field-error" role="alert">
              {{ codeError }}
            </div>
          </div>
          <div>
            <label class="field-label" for="a-type"
              >资产类型 <span class="field-required">*</span></label
            >
            <select id="a-type" v-model="form.type" class="field-select">
              <option value="MANUAL">技术手册</option>
              <option value="POLICY">规范制度</option>
              <option value="IMAGE">图片素材</option>
              <option value="VIDEO">培训视频</option>
              <option value="OTHER">其他资料</option>
            </select>
          </div>
        </div>
        <div v-if="options" class="two-cols">
          <div>
            <label class="field-label" for="a-cat">主分类（冻结前必选）</label>
            <select id="a-cat" v-model="form.categoryId" class="field-select">
              <option :value="null">暂不指定</option>
              <option
                v-for="c in options.categories.filter((x) => x.active)"
                :key="c.id"
                :value="c.id"
              >
                {{ c.name }}
              </option>
            </select>
          </div>
          <div>
            <label class="field-label" for="a-dept">归属部门</label>
            <select id="a-dept" v-model="form.departmentId" class="field-select">
              <option :value="null">默认本人主部门</option>
              <option
                v-for="d in options.departments.filter((x) => x.active)"
                :key="d.id"
                :value="d.id"
              >
                {{ d.name }}
              </option>
            </select>
          </div>
        </div>
        <div>
          <label class="field-label" for="a-level">密级（默认受限）</label>
          <select id="a-level" v-model="form.level" class="field-select">
            <option value="RESTRICTED">受限（仅明确授权人员可见）</option>
            <option value="INTERNAL">内部（受角色与分发范围约束）</option>
          </select>
        </div>
        <div>
          <label class="field-label" for="a-tags">标签（逗号分隔）</label>
          <input
            id="a-tags"
            v-model="form.tagsText"
            class="field-input"
            placeholder="例如：C200, 售后, 调试"
          />
        </div>
        <div>
          <label class="field-label" for="a-sum">业务说明</label>
          <textarea maxlength="2000" id="a-sum" v-model="form.summary" class="field-textarea" />
        </div>
      </div>
      <template #footer>
        <button type="button" class="btn btn-secondary" @click="createOpen = false">取消</button>
        <button type="button" class="btn btn-primary" :disabled="saving" @click="handleCreate">
          {{ saving ? '创建中…' : '创建并进入详情' }}
        </button>
      </template>
    </SlideDrawer>
  </div>
</template>

<style scoped>
.toolbar {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 12px 16px;
  margin-bottom: 14px;
  flex-wrap: wrap;
}

.search-w {
  width: 192px;
  min-width: 150px;
  flex: 1 1 162px;
}
.advanced {
  width: 100%;
  border-top: 1px solid var(--border-subtle);
  padding-top: 14px;
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(215px, 100%), 1fr));
  gap: 12px;
}
.advanced label {
  display: grid;
  gap: 6px;
  color: var(--ink-secondary);
  font-size: 12.5px;
  min-width: 0;
}
.advanced .field-input,
.advanced .field-select {
  min-width: 0;
}
.apply,
.selected-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 9px;
}
.apply {
  align-self: end;
  justify-content: space-between;
}
.selected-bar {
  padding: 10px 16px;
  background: var(--accent-softer);
  border-bottom: 1px solid var(--accent-border);
  font-size: 13px;
}
.selected-bar span {
  color: var(--ink-muted);
  flex: 1 1 auto;
  font-size: 12px;
}
.select-col {
  width: 34px;
  box-sizing: border-box;
}
.data-table .select-col {
  padding-right: 0;
}
input[type='checkbox'] {
  accent-color: var(--accent);
  width: 15px;
  height: 15px;
  cursor: pointer;
  display: block;
  margin: 0;
}
.tagline {
  color: var(--ink-muted);
  font-size: 12px;
  line-height: 18px;
  max-width: 235px;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
  margin-top: 3px;
}
.gallery {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(min(230px, 100%), 1fr));
  gap: 16px;
  padding: 16px;
}
.gallery article {
  position: relative;
  overflow: hidden;
  min-width: 0;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
}
.gallery article.selected,
.gallery article:focus-within,
.gallery article:hover {
  border-color: var(--accent);
}
.gallery-link {
  color: var(--ink-primary);
  display: block;
  height: 100%;
  overflow-wrap: anywhere;
}
.gallery-link:hover strong {
  color: var(--accent);
}
.gallery-meta {
  display: grid;
  gap: 6px;
  padding: 12px;
  font-size: 14px;
}
.gallery-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}
.gallery-checkbox {
  position: absolute;
  top: 9px;
  left: 9px;
  background: var(--bg-surface);
  padding: 6px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  cursor: pointer;
}

.sel-w {
  width: 132px;
}

.mine-check {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
}

.table-card {
  overflow: hidden;
}

.pad-18 {
  padding: 18px;
}

.table-scroll {
  overflow-x: auto;
}

.data-table {
  width: 100%;
  border-collapse: collapse;
  min-width: 840px;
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
  padding: 12px 14px;
  border-bottom: 1px solid var(--border-subtle);
  vertical-align: middle;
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

.row-icon {
  margin-top: 3px;
  color: var(--accent);
  flex-shrink: 0;
}

.muted {
  font-size: 12px;
  color: var(--ink-muted);
}

.ops {
  display: flex;
  gap: 6px;
}

.form-stack {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.two-cols {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}
</style>
