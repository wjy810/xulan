<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import {
  AlertTriangle,
  Columns2,
  RefreshCw,
  RotateCcw,
  Rows2,
  Save,
  Send,
  Users,
} from 'lucide-vue-next';
import {
  fetchTranslations,
  getFileContentUrl,
  saveTranslationDraft,
  submitTranslation,
} from '@/api/assets';
import FilePicker from '@/components/assets/FilePicker.vue';
import TranslationHandover from '@/components/collab/TranslationHandover.vue';
import EmptyState from '@/components/common/EmptyState.vue';
import ErrorBanner from '@/components/common/ErrorBanner.vue';
import FilePreviewPane from '@/components/common/FilePreviewPane.vue';
import PageHeader from '@/components/common/PageHeader.vue';
import PaginationBar from '@/components/common/PaginationBar.vue';
import SlideDrawer from '@/components/common/SlideDrawer.vue';
import StatusBadge from '@/components/common/StatusBadge.vue';
import { useAsyncState } from '@/composables/useAsyncState';
import { pushToast } from '@/composables/useToast';
import { useAuth } from '@/stores/auth';
import type { PageResponse } from '@/types/api';
import type { FileRef, TranslationItem } from '@/types/domain';
import { formatErrorMessage } from '@/utils/errors';
import { formatDateTime, formatLanguageLabel, formatStatusBadge } from '@/utils/format';

const route = useRoute();
const router = useRouter();
const { user } = useAuth();

const page = ref(1);
const size = ref(20);
const searchQuery = ref('');
const statusFilter = ref('');
const listState = useAsyncState<PageResponse<TranslationItem>>((r) => r.items.length === 0);

const activeTask = ref<TranslationItem | null>(null);
const assignment = ref<TranslationItem | null>(null);
const layoutMode = ref<'side' | 'stack'>('side');
const uploading = ref(false);
const savingDraft = ref(false);
const submitting = ref(false);
const newlyUploaded = ref(false);

const form = reactive<{ file: FileRef | null; note: string }>({
  file: null,
  note: '',
});

const hasFilter = computed(() => Boolean(searchQuery.value.trim() || statusFilter.value));

const isCurrentTranslator = computed(() =>
  Boolean(activeTask.value && user.value && activeTask.value.translatorId === user.value.id),
);

const canEditActiveTask = computed(() => {
  const t = activeTask.value;
  if (!t || !isCurrentTranslator.value) return false;
  if (t.assetStatus === 'ARCHIVED') return false;
  return t.status === 'OPEN' || t.status === 'RETURNED';
});

const fileOriginTag = computed(() => {
  if (!form.file || !activeTask.value) return '';
  if (newlyUploaded.value) return '已选暂存文件';
  if (activeTask.value.draft && form.file.id === activeTask.value.draft.id) {
    return '已接续保存的草稿';
  }
  if (activeTask.value.reading && form.file.id === activeTask.value.reading.id) {
    return '上一轮已提交译稿';
  }
  return '已选文件';
});

const previewTranslationUrl = computed(() => {
  if (!activeTask.value || !form.file) return '';
  if (newlyUploaded.value) return getFileContentUrl(form.file.id);
  return getFileContentUrl(form.file.id, {
    revisionId: activeTask.value.revisionId,
    purpose: 'TRANSLATION',
  });
});

async function loadList(): Promise<void> {
  await listState.execute((signal) =>
    fetchTranslations(
      {
        q: searchQuery.value.trim() || undefined,
        status: statusFilter.value || undefined,
        page: page.value,
        size: size.value,
      },
      signal,
    ),
  );
}

function hydrateWorkbench(item: TranslationItem): void {
  activeTask.value = item;
  newlyUploaded.value = false;
  // 优先接续译者已保存的草稿，其次展示上轮提交稿
  if (item.draft) {
    form.file = item.draft;
    form.note = item.draftNote ?? '';
  } else {
    form.file = item.reading;
    form.note = '';
  }
}

function openWorkbench(item: TranslationItem): void {
  hydrateWorkbench(item);
  if (String(route.query.task ?? '') !== String(item.id)) {
    void router.replace({ query: { ...route.query, task: String(item.id) } });
  }
}

function closeWorkbench(): void {
  activeTask.value = null;
  newlyUploaded.value = false;
  if (route.query.task) {
    const rest = { ...route.query };
    delete rest.task;
    void router.replace({ query: rest });
  }
}

async function openTaskById(taskId: number): Promise<void> {
  if (!Number.isFinite(taskId) || taskId <= 0) return;
  const cached = listState.data.value?.items.find((t) => t.id === taskId);
  if (cached) {
    hydrateWorkbench(cached);
    return;
  }
  try {
    const res = await fetchTranslations({ id: taskId, page: 1, size: 1 });
    const found = res.items[0];
    if (found) {
      hydrateWorkbench(found);
    } else {
      pushToast({
        tone: 'warning',
        title: `未找到编号 #${taskId} 的翻译任务或无访问权限`,
      });
    }
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({
      tone: 'danger',
      title: '加载指定翻译任务失败',
      description: f.message,
      traceId: f.traceId,
    });
  }
}

function resetFilters(): void {
  searchQuery.value = '';
  statusFilter.value = '';
  page.value = 1;
  void loadList();
}

async function handleSaveDraft(): Promise<void> {
  if (!activeTask.value || !form.file) {
    pushToast({ tone: 'warning', title: '请先上传可预览的译本草稿文件' });
    return;
  }
  savingDraft.value = true;
  const taskId = activeTask.value.id;
  try {
    await saveTranslationDraft(taskId, {
      version: activeTask.value.version,
      fileId: form.file.id,
      note: form.note.trim() || undefined,
    });
    pushToast({
      tone: 'success',
      title: '翻译草稿已保存',
      description: '下次打开工作台可直接接续本草稿并提交校对。',
    });
    await loadList();
    await openTaskById(taskId);
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({
      tone: 'danger',
      title: '保存草稿失败',
      description: f.message,
      traceId: f.traceId,
    });
  } finally {
    savingDraft.value = false;
  }
}

async function handleSubmit(): Promise<void> {
  if (!activeTask.value || !form.file) {
    pushToast({ tone: 'warning', title: '请先上传或接续可预览的译本阅读件' });
    return;
  }
  submitting.value = true;
  try {
    await submitTranslation(activeTask.value.id, {
      version: activeTask.value.version,
      fileId: form.file.id,
      note: form.note.trim() || undefined,
    });
    closeWorkbench();
    pushToast({
      tone: 'success',
      title: '译稿已提交语言校对',
      description: '校对通过后，分发专员可对原暂缓人员发起增量补发审批。',
    });
    await loadList();
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({
      tone: 'danger',
      title: '提交校对失败',
      description: f.message,
      traceId: f.traceId,
    });
  } finally {
    submitting.value = false;
  }
}

watch(
  () => route.query.task,
  (raw) => {
    const id = Number(raw);
    if (Number.isFinite(id) && id > 0 && activeTask.value?.id !== id) {
      void openTaskById(id);
    }
  },
);

onMounted(async () => {
  await loadList();
  const initialTask = Number(route.query.task);
  if (Number.isFinite(initialTask) && initialTask > 0) {
    await openTaskById(initialTask);
  }
});
</script>

<template>
  <div>
    <PageHeader
      title="翻译与逐语种校对"
      subtitle="源修订通过后按目标语种独立翻译与校对，支持保存草稿、源译对照与退回返修，通过后不自动群发"
      code="B02"
    >
      <template #actions>
        <button type="button" class="btn btn-secondary" @click="loadList">
          <RefreshCw :size="15" />
          <span>刷新</span>
        </button>
      </template>
    </PageHeader>

    <section class="surface-card table-card">
      <form
        class="filter-toolbar"
        @submit.prevent="
          page = 1;
          loadList();
        "
      >
        <input
          v-model="searchQuery"
          type="search"
          class="field-input search-input"
          placeholder="搜索资产标题…"
          aria-label="搜索翻译任务"
        />
        <select
          v-model="statusFilter"
          class="field-select status-select"
          aria-label="按任务状态筛选"
          @change="
            page = 1;
            loadList();
          "
        >
          <option value="">全部状态</option>
          <option value="OPEN">待翻译</option>
          <option value="RETURNED">已退回待改</option>
          <option value="REVIEW">校对中</option>
          <option value="APPROVED">已通过</option>
          <option value="DISABLED">已停用</option>
        </select>
        <button type="submit" class="btn btn-secondary btn-sm">筛选</button>
        <button v-if="hasFilter" type="button" class="btn btn-ghost btn-sm" @click="resetFilters">
          <RotateCcw :size="14" />
          <span>重置</span>
        </button>
      </form>

      <ErrorBanner
        v-if="listState.phase.value === 'error' && listState.error.value"
        :message="listState.error.value.message"
        :code="listState.error.value.code"
        :trace-id="listState.error.value.traceId"
        @retry="loadList"
      />
      <EmptyState
        v-else-if="!listState.data.value || listState.data.value.items.length === 0"
        :title="hasFilter ? '未找到匹配的翻译任务' : '当前暂无翻译任务'"
        description="可在资产详情的已审源修订下新建目标语种翻译任务。"
      >
        <template v-if="hasFilter" #actions>
          <button type="button" class="btn btn-secondary btn-sm" @click="resetFilters">
            清空筛选
          </button>
        </template>
      </EmptyState>
      <template v-else>
        <div class="table-scroll">
          <table class="data-table">
            <thead>
              <tr>
                <th>资产与源修订</th>
                <th>目标语种 / 译次</th>
                <th>译者 → 校对人</th>
                <th>状态与进度提示</th>
                <th>暂缓影响</th>
                <th>截止时间</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="t in listState.data.value.items" :key="t.id">
                <td>
                  <RouterLink :to="`/assets/${t.assetId}`" class="title-link">
                    <strong>{{ t.title }}</strong>
                    <span class="mono muted"> · V{{ t.revisionNo ?? '?' }}</span>
                  </RouterLink>
                  <div v-if="t.assetStatus === 'ARCHIVED'" style="margin-top: 4px">
                    <StatusBadge label="资产已归档" tone="neutral" :show-icon="false" />
                  </div>
                </td>
                <td>
                  {{ formatLanguageLabel(t.language) }}
                  <span class="mono muted">#{{ t.number }}</span>
                </td>
                <td>{{ t.translator }} → {{ t.proofreader }}</td>
                <td>
                  <div class="status-cell">
                    <StatusBadge
                      :label="formatStatusBadge(t.status).label"
                      :tone="formatStatusBadge(t.status).tone"
                    />
                    <StatusBadge v-if="t.draft" label="有已存草稿" tone="info" :show-icon="false" />
                  </div>
                  <div v-if="t.lastOpinion" class="opinion-preview" :title="t.lastOpinion">
                    退回意见：{{ t.lastOpinion }}
                  </div>
                </td>
                <td>
                  <span v-if="(t.affected ?? 0) > 0" class="affected-pill">
                    <Users :size="12" />
                    <span>{{ t.affected }} 名暂缓</span>
                  </span>
                  <span v-else class="muted">—</span>
                </td>
                <td class="mono muted">{{ formatDateTime(t.dueAt, user?.timezone) }}</td>
                <td>
                  <button type="button" class="btn btn-secondary btn-sm" @click="openWorkbench(t)">
                    {{ t.draft && t.translatorId === user?.id ? '接续草稿' : '打开工作台' }}
                  </button>
                  <button
                    v-if="t.canReassign"
                    type="button"
                    class="btn btn-ghost btn-sm"
                    @click="assignment = t"
                  >
                    改派任务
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
            page = $event;
            loadList();
          "
          @update:size="
            size = $event;
            page = 1;
            loadList();
          "
        />
      </template>
    </section>

    <TranslationHandover
      v-if="assignment"
      :key="assignment.id"
      :task="assignment"
      @close="assignment = null"
      @refresh="loadList"
    />
    <SlideDrawer
      :open="activeTask !== null"
      :title="
        activeTask
          ? `${activeTask.title} · V${activeTask.revisionNo ?? '?'} · ${formatLanguageLabel(activeTask.language)}`
          : ''
      "
      :subtitle="
        activeTask
          ? `任务 #${activeTask.id} · 第 ${activeTask.number} 稿 · 译者 ${activeTask.translator} → 校对人 ${activeTask.proofreader}`
          : ''
      "
      width="1080px"
      @close="closeWorkbench"
    >
      <div v-if="activeTask" class="wb-stack">
        <!-- 任务上下文与退回理由/暂缓影响提醒 -->
        <div class="wb-meta-bar">
          <div class="wb-badges">
            <StatusBadge
              :label="formatStatusBadge(activeTask.status).label"
              :tone="formatStatusBadge(activeTask.status).tone"
            />
            <StatusBadge
              v-if="activeTask.assetStatus === 'ARCHIVED'"
              label="资产已归档（只读）"
              tone="neutral"
            />
            <span v-if="(activeTask.affected ?? 0) > 0" class="affected-pill">
              <Users :size="13" />
              <span>当前有 {{ activeTask.affected }} 条分发义务因缺本语种暂缓</span>
            </span>
            <span class="mono muted">
              截止：{{ formatDateTime(activeTask.dueAt, user?.timezone) }}
            </span>
          </div>

          <div class="layout-switch" role="group" aria-label="切换源译对照方式">
            <button
              type="button"
              class="switch-btn"
              :class="{ 'is-active': layoutMode === 'side' }"
              @click="layoutMode = 'side'"
            >
              <Columns2 :size="14" />
              <span>并排对照</span>
            </button>
            <button
              type="button"
              class="switch-btn"
              :class="{ 'is-active': layoutMode === 'stack' }"
              @click="layoutMode = 'stack'"
            >
              <Rows2 :size="14" />
              <span>上下对照</span>
            </button>
          </div>
        </div>

        <div v-if="activeTask.lastOpinion" class="return-alert" role="alert">
          <AlertTriangle :size="16" />
          <div>
            <strong>上一轮校对退回理由：</strong>
            <span>{{ activeTask.lastOpinion }}</span>
          </div>
        </div>

        <div v-if="activeTask.referenceRevisionNo" class="term-box">
          参考来源 · V{{ activeTask.referenceRevisionNo }}
          {{ formatLanguageLabel(activeTask.language) }}第 {{ activeTask.referenceNumber }} 稿。
          <strong v-if="activeTask.referenceBlocked">参考稿已失效，请上传新的译稿。</strong>
          <span v-else
            >请按 V{{ activeTask.revisionNo }} 源稿独立核对，旧稿的批准记录仅适用于原版。</span
          >
        </div>
        <div v-if="activeTask.note" class="term-box">
          <strong>术语与指派说明：</strong>{{ activeTask.note }}
        </div>

        <!-- 源稿与译文对照预览区 -->
        <div class="compare-area" :class="layoutMode === 'stack' ? 'is-stack' : 'is-side'">
          <section class="pane-box">
            <header class="pane-head">
              <h3 class="wb-heading">已审源稿（V{{ activeTask.revisionNo ?? '?' }}）</h3>
              <span v-if="activeTask.source" class="mono muted">{{ activeTask.source.name }}</span>
            </header>
            <FilePreviewPane
              v-if="activeTask.source"
              :src="
                getFileContentUrl(activeTask.source.id, {
                  revisionId: activeTask.revisionId,
                  purpose: 'READ',
                })
              "
              :mime="activeTask.source.mime"
              :file-name="activeTask.source.name"
              :previewable="activeTask.source.previewable"
            />
            <div v-else class="empty-pane muted">暂无可预览源稿</div>
          </section>

          <section class="pane-box">
            <header class="pane-head">
              <h3 class="wb-heading">译文预览（{{ formatLanguageLabel(activeTask.language) }}）</h3>
              <StatusBadge
                v-if="fileOriginTag"
                :label="fileOriginTag"
                tone="info"
                :show-icon="false"
              />
            </header>
            <FilePreviewPane
              v-if="form.file && previewTranslationUrl"
              :src="previewTranslationUrl"
              :mime="form.file.mime"
              :file-name="form.file.name"
              :previewable="form.file.previewable"
            />
            <div v-else class="empty-pane muted">
              尚未上传译文阅读件。上传后将在此按受控 TRANSLATION 用途实时预览。
            </div>
          </section>
        </div>

        <!-- 译者编辑、保存草稿与提交校对区 -->
        <section v-if="canEditActiveTask" class="editor-card">
          <FilePicker
            :key="activeTask.id"
            v-model="form.file"
            :label="form.file ? '更换译本阅读件' : '上传译本阅读件（PDF / 图片 / MP4）'"
            reading
            :disabled="savingDraft || submitting"
            @busy="uploading = $event"
            @chosen="newlyUploaded = true"
          />

          <div>
            <label class="field-label" for="tr-sub-note">译者说明 / 草稿备注</label>
            <textarea
              id="tr-sub-note"
              v-model="form.note"
              class="field-textarea"
              rows="3"
              placeholder="记录本次翻译修改要点、术语处理说明或针对上一轮退回意见的修正说明"
            />
          </div>
        </section>

        <p v-else class="readonly-hint muted">
          <template v-if="activeTask.assetStatus === 'ARCHIVED'">
            当前资产已归档，翻译任务处于只读状态。
          </template>
          <template v-else-if="!isCurrentTranslator">
            当前账号非本任务指定译者（{{ activeTask.translator }}），仅支持查看对照内容。
          </template>
          <template v-else>
            当前状态为“{{
              formatStatusBadge(activeTask.status).label
            }}”，仅“待处理”或“已退回”状态可保存草稿与提交新译稿。
          </template>
        </p>
      </div>

      <template v-if="canEditActiveTask" #footer>
        <button type="button" class="btn btn-secondary" @click="closeWorkbench">取消</button>
        <button
          type="button"
          class="btn btn-secondary"
          :disabled="uploading || savingDraft || submitting || !form.file"
          @click="handleSaveDraft"
        >
          <Save :size="14" />
          <span>{{ savingDraft ? '保存草稿中…' : '保存草稿' }}</span>
        </button>
        <button
          type="button"
          class="btn btn-primary"
          :disabled="uploading || submitting || savingDraft || !form.file"
          @click="handleSubmit"
        >
          <Send :size="14" />
          <span>{{ submitting ? '提交中…' : '提交校对' }}</span>
        </button>
      </template>
    </SlideDrawer>
  </div>
</template>

<style scoped>
.table-card {
  overflow: hidden;
}

.filter-toolbar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  padding: 12px 16px;
  border-bottom: 1px solid var(--border-subtle);
}

.search-input {
  width: 240px;
}

.status-select {
  width: 150px;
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
  vertical-align: top;
}

.title-link {
  color: var(--ink-primary);
}

.title-link:hover strong {
  color: var(--accent);
}

.status-cell {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.opinion-preview {
  margin-top: 4px;
  max-width: 240px;
  font-size: 12px;
  color: var(--tone-danger-fg);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.affected-pill {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--tone-warning-bg);
  color: var(--tone-warning-fg);
  font-size: 12px;
  font-weight: 500;
}

.muted {
  font-size: 12.5px;
  color: var(--ink-muted);
}

.wb-stack {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.wb-meta-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.wb-badges {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.layout-switch {
  display: inline-flex;
  padding: 2px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--border-default);
  background: var(--bg-subtle);
}

.switch-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 4px 10px;
  border: none;
  border-radius: calc(var(--radius-sm) - 2px);
  background: transparent;
  color: var(--ink-secondary);
  font-size: 12.5px;
}

.switch-btn.is-active {
  background: var(--bg-surface);
  color: var(--accent);
  font-weight: 600;
  box-shadow: var(--shadow-xs);
}

.return-alert {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 10px 14px;
  border-radius: var(--radius-sm);
  background: var(--tone-danger-bg);
  border: 1px solid var(--tone-danger-border);
  color: var(--tone-danger-fg);
  font-size: 13px;
}

.term-box {
  padding: 10px 14px;
  border-radius: var(--radius-sm);
  background: var(--bg-subtle);
  border: 1px solid var(--border-subtle);
  font-size: 13px;
  color: var(--ink-secondary);
}

.compare-area.is-side {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 14px;
}

.compare-area.is-stack {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.pane-box {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 12px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--bg-surface);
}

.pane-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}

.wb-heading {
  margin: 0;
  font-size: 13.5px;
  font-weight: 600;
}

.empty-pane {
  min-height: 200px;
  display: flex;
  align-items: center;
  justify-content: center;
  text-align: center;
  padding: 20px;
  border: 1px dashed var(--border-subtle);
  border-radius: var(--radius-sm);
  background: var(--bg-sidebar);
}

.editor-card {
  padding: 14px 16px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--bg-sidebar);
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.readonly-hint {
  margin: 0;
  padding: 10px 14px;
  border-radius: var(--radius-sm);
  background: var(--bg-subtle);
}

@media (max-width: 860px) {
  .compare-area.is-side {
    grid-template-columns: 1fr;
  }
}
</style>
