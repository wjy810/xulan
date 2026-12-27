<script setup lang="ts">
import { computed, reactive, ref } from 'vue';
import { Check, CornerDownRight, Eye, MapPin, MessageSquarePlus, X } from 'lucide-vue-next';
import {
  addAssetComment,
  resolveComment,
  type ExtendedCommentItem,
  type ExtendedRevisionItem,
} from '@/api/assets';
import EmptyState from '@/components/common/EmptyState.vue';
import StatusBadge from '@/components/common/StatusBadge.vue';
import { pushToast } from '@/composables/useToast';
import { formatErrorMessage } from '@/utils/errors';
import { formatDateTime } from '@/utils/format';

const props = defineProps<{
  assetId: number;
  revisions: ExtendedRevisionItem[];
  selectedRevision: ExtendedRevisionItem | null;
  comments: ExtendedCommentItem[];
  canManage: boolean;
  canComment: boolean;
  currentUserId: number;
  timezone?: string;
}>();

const emit = defineEmits<{
  changed: [];
  'preview-revision': [revisionId: number];
}>();

const scopeFilter = ref<'selected' | 'all'>('selected');
const statusFilter = ref<'all' | 'open' | 'required' | 'resolved'>('all');
const submitting = ref(false);
const togglingId = ref<number | null>(null);
const replyTarget = ref<ExtendedCommentItem | null>(null);

const form = reactive({
  body: '',
  location: '',
  required: false,
});

const revisionMap = computed(() => {
  const m = new Map<number, ExtendedRevisionItem>();
  for (const r of props.revisions) m.set(r.id, r);
  return m;
});

// 发布/回复的目标修订：回复时严格绑定父批注所属修订，否则绑定当前选中修订
const composeRevision = computed<ExtendedRevisionItem | null>(() => {
  if (replyTarget.value) {
    return revisionMap.value.get(replyTarget.value.revisionId) ?? props.selectedRevision;
  }
  return props.selectedRevision;
});

const canCompose = computed(() => {
  const rev = composeRevision.value;
  if (!rev) return false;
  return props.canComment || props.canManage || Boolean(rev.canReview);
});

// 仅资产负责人（canManage）或本修订审核人（revision.canReview）可标必改，且仅 DRAFT/REVIEW 允许
const hasRequiredRole = computed(
  () => props.canManage || Boolean(composeRevision.value?.canReview),
);

const canMarkRequired = computed(() => {
  const rev = composeRevision.value;
  if (!rev || !hasRequiredRole.value) return false;
  return rev.status === 'DRAFT' || rev.status === 'REVIEW';
});

function revisionLabel(revisionId: number): string {
  const rev = revisionMap.value.get(revisionId);
  if (!rev) return `修订 #${revisionId}`;
  return rev.number ? `V${rev.number}` : `草稿 #${rev.id}`;
}

function canToggleResolve(c: ExtendedCommentItem): boolean {
  const isOwnerOrAuthor =
    props.canManage ||
    (props.canComment && c.authorId !== undefined && c.authorId === props.currentUserId);
  if (!isOwnerOrAuthor) return false;
  // 已解决的必改意见，若所属修订已非 DRAFT/REVIEW，按后端规则不可重开
  if (c.resolved && c.required) {
    const rev = revisionMap.value.get(c.revisionId);
    if (rev && rev.status !== 'DRAFT' && rev.status !== 'REVIEW') return false;
  }
  return true;
}

const filteredComments = computed<ExtendedCommentItem[]>(() => {
  return props.comments.filter((c) => {
    if (
      scopeFilter.value === 'selected' &&
      props.selectedRevision &&
      c.revisionId !== props.selectedRevision.id
    ) {
      return false;
    }
    if (statusFilter.value === 'open' && c.resolved) return false;
    if (statusFilter.value === 'required' && (!c.required || c.resolved)) return false;
    if (statusFilter.value === 'resolved' && !c.resolved) return false;
    return true;
  });
});

interface CommentThread {
  root: ExtendedCommentItem;
  replies: ExtendedCommentItem[];
}

const commentThreads = computed<CommentThread[]>(() => {
  const visible = filteredComments.value;
  const byId = new Map<number, ExtendedCommentItem>();
  for (const c of visible) byId.set(c.id, c);

  const repliesByRoot = new Map<number, ExtendedCommentItem[]>();
  const roots: ExtendedCommentItem[] = [];

  for (const c of visible) {
    if (c.parentId && byId.has(c.parentId)) {
      // 向上追溯到可见根批注，保证两层清晰展示
      let cursor = byId.get(c.parentId)!;
      const visited = new Set<number>([c.id]);
      while (cursor.parentId && byId.has(cursor.parentId) && !visited.has(cursor.id)) {
        visited.add(cursor.id);
        cursor = byId.get(cursor.parentId)!;
      }
      const list = repliesByRoot.get(cursor.id) ?? [];
      list.push(c);
      repliesByRoot.set(cursor.id, list);
    } else {
      roots.push(c);
    }
  }

  return roots.map((root) => ({
    root,
    replies: (repliesByRoot.get(root.id) ?? []).sort((a, b) => a.id - b.id),
  }));
});

function startReply(item: ExtendedCommentItem): void {
  replyTarget.value = item;
  if (!form.location && item.location) {
    form.location = item.location;
  }
  if (!canMarkRequired.value) {
    form.required = false;
  }
}

function cancelReply(): void {
  replyTarget.value = null;
}

async function handleSubmit(): Promise<void> {
  const rev = composeRevision.value;
  if (!rev || submitting.value) return;
  if (!form.body.trim()) {
    pushToast({ tone: 'warning', title: '请输入批注或回复内容' });
    return;
  }
  const requiredFlag = canMarkRequired.value ? form.required : false;
  submitting.value = true;
  try {
    await addAssetComment(props.assetId, {
      revisionId: rev.id,
      body: form.body.trim(),
      required: requiredFlag,
      location: form.location.trim() || undefined,
      parentId: replyTarget.value?.id ?? null,
    });
    form.body = '';
    form.location = '';
    form.required = false;
    replyTarget.value = null;
    pushToast({ tone: 'success', title: '批注已发布' });
    emit('changed');
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({
      tone: 'danger',
      title: '发布批注失败',
      description: f.message,
      traceId: f.traceId,
    });
  } finally {
    submitting.value = false;
  }
}

async function handleToggleResolve(c: ExtendedCommentItem): Promise<void> {
  if (togglingId.value !== null) return;
  togglingId.value = c.id;
  try {
    await resolveComment(c.id, !c.resolved);
    pushToast({ tone: 'success', title: c.resolved ? '批注已重新打开' : '批注已标记解决' });
    emit('changed');
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({
      tone: 'danger',
      title: '更新批注状态失败',
      description: f.message,
      traceId: f.traceId,
    });
  } finally {
    togglingId.value = null;
  }
}
</script>

<template>
  <section class="surface-card comments-panel">
    <!-- 筛选栏 -->
    <div class="filter-bar">
      <div class="chip-group" role="group" aria-label="批注修订范围">
        <button
          type="button"
          class="chip-btn"
          :class="{ 'is-active': scopeFilter === 'selected' }"
          @click="scopeFilter = 'selected'"
        >
          当前修订（{{ selectedRevision ? revisionLabel(selectedRevision.id) : '无' }}）
        </button>
        <button
          type="button"
          class="chip-btn"
          :class="{ 'is-active': scopeFilter === 'all' }"
          @click="scopeFilter = 'all'"
        >
          全部修订（{{ comments.length }}）
        </button>
      </div>

      <div class="chip-group" role="group" aria-label="批注状态筛选">
        <button
          v-for="s in [
            { k: 'all', label: '全部' },
            { k: 'open', label: '待处理' },
            { k: 'required', label: '未决必改' },
            { k: 'resolved', label: '已解决' },
          ]"
          :key="s.k"
          type="button"
          class="chip-btn"
          :class="{ 'is-active': statusFilter === s.k }"
          @click="statusFilter = s.k as typeof statusFilter"
        >
          {{ s.label }}
        </button>
      </div>
    </div>

    <!-- 发表 / 回复表单 -->
    <div v-if="canCompose && composeRevision" class="composer-box">
      <div class="composer-head">
        <span class="muted">
          批注对象：<strong>{{ revisionLabel(composeRevision.id) }}</strong>
        </span>
        <div v-if="replyTarget" class="reply-banner">
          <CornerDownRight :size="13" />
          <span
            >回复 <strong>{{ replyTarget.author }}</strong>：{{
              replyTarget.body.slice(0, 36)
            }}</span
          >
          <button type="button" class="icon-x" aria-label="取消回复" @click="cancelReply">
            <X :size="13" />
          </button>
        </div>
      </div>

      <textarea
        v-model="form.body"
        class="field-textarea"
        rows="2"
        :placeholder="
          replyTarget
            ? `回复 ${replyTarget.author} 的意见…`
            : '输入协作批注、页码定位修改建议或审核意见…'
        "
      />

      <div class="composer-foot">
        <input
          v-model="form.location"
          class="field-input loc-input"
          maxlength="100"
          placeholder="定位标记（如 P12 / 第3节 / 01:25）"
          aria-label="批注定位标记"
        />

        <label
          v-if="hasRequiredRole"
          class="inline-check"
          :class="{ 'is-disabled': !canMarkRequired }"
          :title="canMarkRequired ? '' : '当前修订已锁定，请在新草稿中提出必改意见'"
        >
          <input v-model="form.required" type="checkbox" :disabled="!canMarkRequired" />
          <span>
            标为必改意见{{ canMarkRequired ? '（未解决前阻止冻结）' : '（当前修订已锁定）' }}
          </span>
        </label>
        <span v-else class="muted">协作者可发表普通批注与回复</span>

        <button
          type="button"
          class="btn btn-primary btn-sm submit-btn"
          :disabled="submitting"
          @click="handleSubmit"
        >
          <MessageSquarePlus :size="14" />
          <span>{{ submitting ? '发布中…' : replyTarget ? '发表回复' : '发布批注' }}</span>
        </button>
      </div>
    </div>

    <!-- 批注楼层列表 -->
    <EmptyState
      v-if="commentThreads.length === 0"
      title="当前筛选下暂无协作批注"
      description="具备批注权限的协作者、资产负责人与审核人可在此记录页码级修改建议与回复。"
    />
    <ul v-else class="thread-list">
      <li v-for="thread in commentThreads" :key="thread.root.id" class="thread-item">
        <article class="comment-card">
          <div class="comment-top">
            <strong>{{ thread.root.author }}</strong>
            <span class="rev-tag mono">{{ revisionLabel(thread.root.revisionId) }}</span>
            <button
              v-if="thread.root.location"
              type="button"
              class="loc-badge mono"
              title="查看对应修订阅读件"
              @click="emit('preview-revision', thread.root.revisionId)"
            >
              <MapPin :size="11" />
              <span>{{ thread.root.location }}</span>
              <Eye :size="11" />
            </button>
            <StatusBadge
              v-if="thread.root.required"
              label="必改"
              tone="danger"
              :show-icon="false"
            />
            <StatusBadge
              :label="thread.root.resolved ? '已解决' : '待处理'"
              :tone="thread.root.resolved ? 'success' : 'warning'"
              :show-icon="false"
            />
            <span class="mono muted">{{ formatDateTime(thread.root.createdAt, timezone) }}</span>

            <div class="row-ops">
              <button
                v-if="canCompose"
                type="button"
                class="btn btn-ghost btn-sm"
                @click="startReply(thread.root)"
              >
                <CornerDownRight :size="13" />
                <span>回复</span>
              </button>
              <button
                v-if="canToggleResolve(thread.root)"
                type="button"
                class="btn btn-ghost btn-sm"
                :disabled="togglingId === thread.root.id"
                @click="handleToggleResolve(thread.root)"
              >
                <Check :size="13" />
                <span>{{ thread.root.resolved ? '重新打开' : '标为已解决' }}</span>
              </button>
            </div>
          </div>

          <p class="comment-body">{{ thread.root.body }}</p>

          <div v-if="thread.root.resolved" class="resolved-meta mono">
            已解决
            <template v-if="thread.root.resolvedBy">
              · 处理人 {{ thread.root.resolvedBy }}</template
            >
            <template v-if="thread.root.resolvedAt">
              · 解决于 {{ formatDateTime(thread.root.resolvedAt, timezone) }}
            </template>
          </div>
        </article>

        <!-- 嵌套回复 -->
        <ul v-if="thread.replies.length > 0" class="reply-list">
          <li v-for="rep in thread.replies" :key="rep.id" class="reply-card">
            <div class="comment-top">
              <CornerDownRight :size="13" class="muted" />
              <strong>{{ rep.author }}</strong>
              <span v-if="rep.location" class="mono muted">@ {{ rep.location }}</span>
              <StatusBadge v-if="rep.required" label="必改" tone="danger" :show-icon="false" />
              <StatusBadge v-if="rep.resolved" label="已解决" tone="success" :show-icon="false" />
              <span class="mono muted">{{ formatDateTime(rep.createdAt, timezone) }}</span>

              <div class="row-ops">
                <button
                  v-if="canToggleResolve(rep)"
                  type="button"
                  class="btn btn-ghost btn-sm"
                  :disabled="togglingId === rep.id"
                  @click="handleToggleResolve(rep)"
                >
                  <Check :size="13" />
                  <span>{{ rep.resolved ? '重新打开' : '解决' }}</span>
                </button>
              </div>
            </div>
            <p class="comment-body">{{ rep.body }}</p>
            <div v-if="rep.resolved" class="resolved-meta mono">
              已解决
              <template v-if="rep.resolvedBy"> · {{ rep.resolvedBy }}</template>
              <template v-if="rep.resolvedAt">
                · 解决于 {{ formatDateTime(rep.resolvedAt, timezone) }}
              </template>
            </div>
          </li>
        </ul>
      </li>
    </ul>
  </section>
</template>

<style scoped>
.comments-panel {
  padding: 18px;
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.filter-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.chip-group {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
}

.chip-btn {
  padding: 5px 11px;
  border-radius: 999px;
  border: 1px solid var(--border-subtle);
  background: var(--bg-surface);
  color: var(--ink-secondary);
  font-size: 12px;
}

.chip-btn.is-active {
  background: var(--accent-soft);
  border-color: var(--accent-border);
  color: var(--accent);
  font-weight: 600;
}

.composer-box {
  padding: 12px 14px;
  border-radius: var(--radius-md);
  background: var(--bg-sidebar);
  border: 1px solid var(--border-subtle);
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.composer-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
  font-size: 12.5px;
}

.reply-banner {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 3px 9px;
  border-radius: 999px;
  background: var(--accent-soft);
  color: var(--accent);
  font-size: 12px;
}

.icon-x {
  border: none;
  background: transparent;
  color: inherit;
  display: inline-flex;
  padding: 0;
}

.composer-foot {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.loc-input {
  width: 210px;
}

.submit-btn {
  margin-left: auto;
}

.inline-check {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12.5px;
}

.inline-check.is-disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

.thread-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.thread-item {
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--bg-surface);
  overflow: hidden;
}

.comment-card {
  padding: 12px 14px;
}

.comment-top {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  font-size: 13px;
}

.rev-tag {
  padding: 1px 6px;
  border-radius: var(--radius-xs);
  background: var(--bg-subtle);
  color: var(--ink-secondary);
  font-size: 11.5px;
}

.loc-badge {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 7px;
  border-radius: 999px;
  border: 1px solid var(--accent-border);
  background: var(--accent-softer);
  color: var(--accent);
  font-size: 11.5px;
  cursor: pointer;
}

.row-ops {
  margin-left: auto;
  display: flex;
  gap: 4px;
}

.comment-body {
  margin: 7px 0 0;
  font-size: 13.5px;
  color: var(--ink-primary);
  white-space: pre-wrap;
}

.resolved-meta {
  margin-top: 6px;
  font-size: 11.5px;
  color: var(--tone-success-fg);
}

.reply-list {
  list-style: none;
  margin: 0;
  padding: 0 14px 12px 26px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.reply-card {
  padding: 9px 12px;
  border-radius: var(--radius-sm);
  background: var(--bg-subtle);
  border-left: 2px solid var(--accent-border);
}

.muted {
  font-size: 12.5px;
  color: var(--ink-muted);
}

@media (max-width: 720px) {
  .loc-input {
    width: 100%;
  }
  .submit-btn {
    margin-left: 0;
  }
}
</style>
