<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import {
  AlertTriangle,
  CheckCircle2,
  Clock,
  History,
  RefreshCw,
  Undo2,
  UserCog,
  XCircle,
} from 'lucide-vue-next';
import { decideApproval, fetchApprovalDetail, fetchApprovals } from '@/api/assets';
import ApprovalSnapshotView from '@/components/collab/ApprovalSnapshotView.vue';
import EmptyState from '@/components/common/EmptyState.vue';
import ErrorBanner from '@/components/common/ErrorBanner.vue';
import PageHeader from '@/components/common/PageHeader.vue';
import PaginationBar from '@/components/common/PaginationBar.vue';
import SlideDrawer from '@/components/common/SlideDrawer.vue';
import StatusBadge from '@/components/common/StatusBadge.vue';
import { useAsyncState } from '@/composables/useAsyncState';
import { requestConfirm } from '@/composables/useConfirm';
import { pushToast } from '@/composables/useToast';
import { hasPermission, useAuth } from '@/stores/auth';
import type { PageResponse } from '@/types/api';
import type { ApprovalItem, BatchApprovalSnapshot } from '@/types/domain';
import { formatErrorMessage } from '@/utils/errors';
import {
  formatApprovalType,
  formatBatchImpact,
  formatDateTime,
  formatStatusBadge,
} from '@/utils/format';

const route = useRoute();
const router = useRouter();
const { user } = useAuth();

type ApprovalTab = 'pending' | 'mine' | 'done' | 'reassign';
const tabs = computed(() => {
  const items: { k: ApprovalTab; label: string }[] = [
    { k: 'pending', label: '待我审批' },
    { k: 'mine', label: '我发起的' },
    { k: 'done', label: '已处理' },
  ];
  if (hasPermission('admin')) items.push({ k: 'reassign', label: '待改派' });
  return items;
});
const tab = ref<ApprovalTab>(
  hasPermission('admin') && !['review', 'approve', 'proofread'].some((p) => hasPermission(p))
    ? 'reassign'
    : 'pending',
);
const searchQuery = ref('');
const page = ref(1);
const listState = useAsyncState<PageResponse<ApprovalItem>>((r) => r.items.length === 0);
const activeApproval = ref<ApprovalItem | null>(null);
const detailError = ref<{ code: string; message: string; traceId?: string } | null>(null);
const staleBanner = ref(false);
const deciding = ref(false);
const confirmGaps = ref(false);

// 改派面板
const reassignMode = ref(false);
const reassignForm = reactive({
  reviewerId: 0,
  reason: '',
});

const canReassign = computed(() => {
  const item = activeApproval.value;
  if (!item || item.status !== 'PENDING' || !item.replacements) return false;
  return item.assignmentOnly ? hasPermission('admin') : item.applicantId === user.value?.id;
});

const reassignCandidates = computed(() => activeApproval.value?.replacements ?? []);

const batchSnapshot = computed<BatchApprovalSnapshot | null>(() => {
  const item = activeApproval.value;
  if (!item || (item.type !== 'BATCH' && item.type !== 'SUPPLEMENT') || !item.snapshot) return null;
  return item.snapshot as BatchApprovalSnapshot;
});
const heldGapCount = computed(() => batchSnapshot.value?.stats?.held ?? 0);
const heldImpact = computed(() => formatBatchImpact(batchSnapshot.value, 'held'));

async function loadList(): Promise<void> {
  await listState.execute((signal) =>
    fetchApprovals(
      {
        tab: tab.value,
        q: searchQuery.value.trim() || undefined,
        page: page.value,
        size: 20,
      },
      signal,
    ),
  );
}

let detailRequest = 0;
async function openDetail(id: number, preserveStale = false): Promise<void> {
  const current = ++detailRequest;
  if (activeApproval.value?.id !== id) activeApproval.value = null;
  detailError.value = null;
  reassignMode.value = false;
  if (!preserveStale) staleBanner.value = false;
  try {
    const res = await fetchApprovalDetail(id);
    if (current !== detailRequest) return;
    activeApproval.value = res;
    if (res.status === 'STALE') {
      staleBanner.value = true;
    }
    confirmGaps.value = heldGapCount.value === 0;
  } catch (err) {
    if (current !== detailRequest) return;
    activeApproval.value = null;
    const f = formatErrorMessage(err);
    detailError.value = { code: f.code, message: f.message, traceId: f.traceId };
    pushToast({
      tone: 'danger',
      title: '加载审批详情失败',
      description: f.message,
      traceId: f.traceId,
    });
  }
}

function closeDrawer(): void {
  detailRequest++;
  activeApproval.value = null;
  reassignMode.value = false;
  staleBanner.value = false;
  if (route.params.id) {
    void router.replace('/approvals');
  }
}

async function handleDecision(action: 'APPROVE' | 'RETURN' | 'CANCEL'): Promise<void> {
  const item = activeApproval.value;
  if (!item || item.assignmentOnly || deciding.value) return;

  if (action === 'APPROVE' && heldGapCount.value > 0 && !confirmGaps.value) {
    pushToast({
      tone: 'warning',
      title: '请先勾选确认缺译暂缓影响',
      description: `缺译暂缓范围为 ${heldImpact.value}，请先核对影响再批准。`,
    });
    return;
  }

  const labels = {
    APPROVE: {
      title: '批准本次审批单',
      desc: '批准后将按冻结快照推进下一阶段，提交人不得自审，后续修改不影响本轮快照。',
      danger: false,
      req: false,
    },
    RETURN: {
      title: '退回本次审批单',
      desc: '退回后保留本轮快照与审批意见，发起人修改并重新提交后开启下一审批轮次。',
      danger: true,
      req: true,
    },
    CANCEL: {
      title: '撤回审批申请',
      desc: '撤回仅适用于尚未处理的审批轮次；若已完成发放请前往分发批次执行定向撤回。',
      danger: true,
      req: true,
    },
  }[action];

  const c = await requestConfirm({
    title: labels.title,
    description: labels.desc,
    scopeSummary: `${formatApprovalType(item.type)} · ${item.title}（第 ${item.round} 轮）`,
    affectedCount: heldGapCount.value > 0 ? heldGapCount.value : undefined,
    impactNote:
      action === 'APPROVE' && heldGapCount.value > 0
        ? `缺译暂缓 ${heldImpact.value}，批准后仅发放已就绪的阅读件`
        : undefined,
    danger: labels.danger,
    requireReason: labels.req,
    reasonLabel: action === 'RETURN' ? '退回意见与待改项' : '撤回原因',
    confirmText: action === 'APPROVE' ? '确认批准' : action === 'RETURN' ? '确认退回' : '确认撤回',
  });
  if (!c.confirmed) return;

  deciding.value = true;
  try {
    const res = await decideApproval(item.id, {
      action,
      reason: c.reason || undefined,
      confirmGaps: action === 'APPROVE' ? confirmGaps.value : false,
    });
    if (res.status === 'STALE') {
      staleBanner.value = true;
      pushToast({
        tone: 'warning',
        title: '快照已变化或排期已错过，需重新送审',
        description: '本次审批未能生效，系统已将本轮标记为快照失效，请通知发起人核对并重新提交。',
      });
      await Promise.all([openDetail(item.id, true), loadList()]);
      return;
    }
    const successTitle =
      res.status === 'APPROVED'
        ? '审批已批准通过'
        : res.status === 'RETURNED'
          ? '审批已退回修改'
          : res.status === 'CANCELLED'
            ? '审批申请已撤回'
            : '审批处理已完成';
    pushToast({ tone: 'success', title: successTitle });
    closeDrawer();
    await loadList();
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({
      tone: 'danger',
      title: '审批处理失败',
      description: f.message,
      traceId: f.traceId,
    });
    if (f.code === 'STALE_SNAPSHOT' || f.code === 'DECIDED') {
      await openDetail(item.id);
    }
  } finally {
    deciding.value = false;
  }
}

async function handleReassign(): Promise<void> {
  const item = activeApproval.value;
  if (!item || !canReassign.value || deciding.value) return;
  if (!reassignForm.reviewerId || !reassignForm.reason.trim()) {
    pushToast({ tone: 'warning', title: '请选择合格的接替复核人并填写改派原因' });
    return;
  }
  deciding.value = true;
  try {
    await decideApproval(item.id, {
      action: 'REASSIGN',
      previousReviewerId: item.reviewerId,
      reviewerId: reassignForm.reviewerId,
      reason: reassignForm.reason.trim(),
    });
    pushToast({
      tone: 'success',
      title: '审批已改派',
      description: '原处理人不可再审批，改派轨迹与历史意见完整保留。',
    });
    reassignMode.value = false;
    closeDrawer();
    await loadList();
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({ tone: 'danger', title: '改派失败', description: f.message, traceId: f.traceId });
  } finally {
    deciding.value = false;
  }
}

watch(
  () => route.params.id,
  (id) => {
    if (id) {
      void openDetail(Number(id));
    } else closeDrawer();
  },
  { immediate: true },
);

onMounted(() => {
  void loadList();
});
</script>

<template>
  <div>
    <PageHeader
      title="统一审批中心"
      subtitle="源稿技术审核、逐语种译本校对、初发批次与缺译补发分别按轮次锁定快照，提交人不得自审"
      code="B01"
    >
      <template #actions>
        <button type="button" class="btn btn-secondary" @click="loadList">
          <RefreshCw :size="15" />
          <span>刷新</span>
        </button>
      </template>
    </PageHeader>

    <div class="top-toolbar">
      <div class="tab-bar" role="tablist">
        <button
          v-for="t in tabs"
          :key="t.k"
          type="button"
          role="tab"
          :aria-selected="tab === t.k"
          class="tab-btn"
          :class="{ 'is-active': tab === t.k }"
          @click="
            tab = t.k;
            searchQuery = '';
            page = 1;
            loadList();
          "
        >
          {{ t.label }}
        </button>
      </div>
      <form
        class="search-bar"
        @submit.prevent="
          page = 1;
          loadList();
        "
      >
        <input
          v-model="searchQuery"
          type="search"
          class="field-input search-input"
          :placeholder="tab === 'reassign' ? '搜索审批单号、发起人或原审批人' : '搜索审批标题…'"
          aria-label="搜索审批单"
        />
        <button type="submit" class="btn btn-secondary btn-sm">搜索</button>
      </form>
    </div>

    <ErrorBanner
      v-if="detailError"
      style="margin-bottom: 14px"
      title="审批单读取失败"
      :code="detailError.code"
      :message="detailError.message"
      :trace-id="detailError.traceId"
      :retryable="false"
    />

    <section class="surface-card table-card">
      <ErrorBanner
        v-if="listState.phase.value === 'error' && listState.error.value"
        :message="listState.error.value.message"
        :code="listState.error.value.code"
        :trace-id="listState.error.value.traceId"
        @retry="loadList"
      />
      <EmptyState
        v-else-if="!listState.data.value || listState.data.value.items.length === 0"
        title="当前分类下暂无审批单"
        description="源稿送审、译本提交校对或批次提交后将在此呈现。"
      />
      <template v-else>
        <div class="table-scroll">
          <table class="data-table">
            <thead>
              <tr>
                <th>审批类型与标题</th>
                <th>轮次</th>
                <th>发起人 → 审批人</th>
                <th>状态</th>
                <th>提交时间</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="item in listState.data.value.items" :key="item.id">
                <td>
                  <StatusBadge
                    :label="formatApprovalType(item.type)"
                    tone="info"
                    :show-icon="false"
                  />
                  <strong style="margin-left: 8px">{{ item.title }}</strong>
                </td>
                <td class="mono">第 {{ item.round }} 轮</td>
                <td>{{ item.applicant }} → {{ item.reviewer }}</td>
                <td>
                  <StatusBadge
                    :label="formatStatusBadge(item.status).label"
                    :tone="formatStatusBadge(item.status).tone"
                  />
                </td>
                <td class="mono muted">{{ formatDateTime(item.createdAt, user?.timezone) }}</td>
                <td>
                  <button
                    type="button"
                    class="btn btn-secondary btn-sm"
                    @click="openDetail(item.id)"
                  >
                    {{
                      item.assignmentOnly
                        ? '核对并改派'
                        : item.status === 'PENDING'
                          ? '审阅并处理'
                          : '查看快照'
                    }}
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
          @update:size="loadList()"
        />
      </template>
    </section>

    <SlideDrawer
      :open="activeApproval !== null"
      :title="activeApproval ? activeApproval.title : ''"
      :subtitle="
        activeApproval
          ? `${formatApprovalType(activeApproval.type)} · 第 ${activeApproval.round} 轮 · 发起人 ${activeApproval.applicant} → 处理人 ${activeApproval.reviewer}`
          : ''
      "
      width="940px"
      @close="closeDrawer"
    >
      <div v-if="activeApproval" class="drawer-stack">
        <!-- STALE 失效警示横幅 -->
        <div
          v-if="staleBanner || activeApproval.status === 'STALE'"
          class="stale-banner"
          role="alert"
        >
          <AlertTriangle :size="18" />
          <div>
            <strong>快照已变化或排期已错过，需重新送审</strong>
            <div class="stale-sub">
              本轮审批已失效，未授予任何新访问权或批准生效。请核对原文件/名单/计划排期后发起新一轮审批。
            </div>
          </div>
        </div>

        <!-- 审批轮次与处理意见条 -->
        <div class="meta-strip">
          <StatusBadge
            :label="formatStatusBadge(activeApproval.status).label"
            :tone="formatStatusBadge(activeApproval.status).tone"
          />
          <span class="mono muted">第 {{ activeApproval.round }} 轮</span>
          <span class="mono muted">
            提交于 {{ formatDateTime(activeApproval.createdAt, user?.timezone) }}
          </span>
          <span v-if="activeApproval.decidedAt" class="mono muted">
            · 处理于 {{ formatDateTime(activeApproval.decidedAt, user?.timezone) }}
          </span>

          <div v-if="!activeApproval.assignmentOnly" class="jump-links">
            <RouterLink
              v-if="activeApproval.type === 'BATCH' || activeApproval.type === 'SUPPLEMENT'"
              :to="`/distribution/batches/${activeApproval.targetId}`"
              class="btn btn-secondary btn-sm"
              @click="activeApproval = null"
            >
              打开分发批次页
            </RouterLink>
            <RouterLink
              v-else-if="activeApproval.type === 'TRANSLATION'"
              :to="`/translations?task=${activeApproval.targetId}`"
              class="btn btn-secondary btn-sm"
              @click="activeApproval = null"
            >
              打开翻译任务
            </RouterLink>
            <RouterLink
              v-if="
                activeApproval.assetId &&
                activeApproval.type !== 'BATCH' &&
                activeApproval.type !== 'SUPPLEMENT'
              "
              :to="`/assets/${activeApproval.assetId}`"
              class="btn btn-secondary btn-sm"
              @click="activeApproval = null"
            >
              打开资产详情页
            </RouterLink>
          </div>
        </div>

        <div v-if="activeApproval.assignmentOnly" class="opinion-box">
          原审批人已离岗或失去所需权限。你可指定接替人，正文和审批意见仅向获授权的处理人展示。
        </div>
        <template v-else>
          <div v-if="activeApproval.note || activeApproval.opinion" class="opinion-box">
            <div v-if="activeApproval.note">
              <span class="op-label">送审说明：</span>{{ activeApproval.note }}
            </div>
            <div v-if="activeApproval.opinion">
              <span class="op-label">处理意见：</span>{{ activeApproval.opinion }}
            </div>
          </div>

          <!-- 结构化中文摘要、双栏预览与人员影响表 -->
          <ApprovalSnapshotView :approval="activeApproval" />

          <!-- 历史审批轮次记录 -->
          <section
            v-if="activeApproval.history && activeApproval.history.length > 0"
            class="history-panel"
          >
            <h3 class="panel-heading">
              <History :size="15" />
              <span>审批轮次历史（共 {{ activeApproval.history.length }} 轮）</span>
            </h3>
            <ul class="history-list">
              <li
                v-for="h in activeApproval.history"
                :key="h.id"
                class="history-item"
                :class="{ 'is-current': h.id === activeApproval.id }"
              >
                <div class="history-top">
                  <div class="history-left">
                    <strong class="mono">第 {{ h.round }} 轮</strong>
                    <StatusBadge
                      :label="formatStatusBadge(h.status).label"
                      :tone="formatStatusBadge(h.status).tone"
                      :show-icon="false"
                    />
                    <span class="muted">审批人：{{ h.reviewer }}</span>
                  </div>
                  <div class="history-right">
                    <span class="mono muted">
                      {{
                        h.decidedAt
                          ? `处理于 ${formatDateTime(h.decidedAt, user?.timezone)}`
                          : `提交于 ${formatDateTime(h.createdAt, user?.timezone)}`
                      }}
                    </span>
                    <button
                      v-if="h.id !== activeApproval.id"
                      type="button"
                      class="btn btn-ghost btn-sm"
                      @click="openDetail(h.id)"
                    >
                      查看该轮快照
                    </button>
                    <span v-else class="current-tag">当前查看</span>
                  </div>
                </div>
                <div v-if="h.opinion" class="history-opinion">意见：{{ h.opinion }}</div>
              </li>
            </ul>
          </section>

          <!-- 审计事件时间线 -->
          <section
            v-if="activeApproval.events && activeApproval.events.length > 0"
            class="history-panel"
          >
            <h3 class="panel-heading">
              <Clock :size="15" />
              <span>本轮审批轨迹</span>
            </h3>
            <ul class="events-list">
              <li v-for="ev in activeApproval.events" :key="ev.id" class="event-row">
                <span class="mono muted">{{ formatDateTime(ev.createdAt, user?.timezone) }}</span>
                <strong>{{ ev.actor }}</strong>
                <span>{{ ev.action }}</span>
                <span class="muted">{{ ev.detail }}</span>
                <span v-if="ev.reason" class="muted">（{{ ev.reason }}）</span>
              </li>
            </ul>
          </section>

          <!-- 缺口确认勾选（批次/补发待本人审批且有缺译时） -->
          <label
            v-if="
              activeApproval.status === 'PENDING' &&
              (activeApproval.type === 'BATCH' || activeApproval.type === 'SUPPLEMENT') &&
              activeApproval.reviewerId === user?.id &&
              activeApproval.applicantId !== user?.id &&
              heldGapCount > 0
            "
            class="gap-check"
          >
            <input v-model="confirmGaps" type="checkbox" />
            <span>
              我已核对本次预览名单、缺译暂缓范围（<strong>{{ heldImpact }}</strong
              >）和旧版替代范围，确认批准部分先发。
            </span>
          </label>

          <!-- 改派审批人折叠表单 -->
        </template>
        <section v-if="canReassign && reassignMode" class="reassign-panel">
          <h3 class="reassign-title">改派审批人</h3>
          <div class="reassign-grid">
            <div>
              <label class="field-label" for="re-rev">
                接替复核人 <span class="field-required">*</span>
              </label>
              <select id="re-rev" v-model.number="reassignForm.reviewerId" class="field-select">
                <option :value="0" disabled>请选择非申请人、非原审批人的合格人员</option>
                <option v-for="p in reassignCandidates" :key="p.id" :value="p.id">
                  {{ p.name }}（{{ p.employeeNo }} · {{ p.department }}）
                </option>
              </select>
              <p v-if="!reassignCandidates.length" class="field-hint" role="status">
                暂无其他人员具备本次审批所需权限，请联系企业管理员。
              </p>
            </div>
            <div>
              <label class="field-label" for="re-reason">
                改派原因 <span class="field-required">*</span>
              </label>
              <input
                id="re-reason"
                v-model="reassignForm.reason"
                class="field-input"
                placeholder="例如：原审批人休假，由同权限主管接替"
              />
            </div>
          </div>
          <div class="reassign-actions">
            <button type="button" class="btn btn-secondary btn-sm" @click="reassignMode = false">
              取消改派
            </button>
            <button
              type="button"
              class="btn btn-primary btn-sm"
              :disabled="deciding"
              @click="handleReassign"
            >
              确认改派
            </button>
          </div>
        </section>
      </div>

      <template v-if="activeApproval && activeApproval.status === 'PENDING'" #footer>
        <button
          v-if="!activeApproval.assignmentOnly && activeApproval.applicantId === user?.id"
          type="button"
          class="btn btn-ghost"
          :disabled="deciding"
          @click="handleDecision('CANCEL')"
        >
          <Undo2 :size="15" />
          <span>撤回申请</span>
        </button>

        <button
          v-if="canReassign"
          type="button"
          class="btn btn-secondary"
          :disabled="deciding"
          @click="
            reassignForm.reviewerId = reassignCandidates[0]?.id ?? 0;
            reassignForm.reason = '';
            reassignMode = !reassignMode;
          "
        >
          <UserCog :size="15" />
          <span>改派审批人</span>
        </button>

        <template
          v-if="
            !activeApproval.assignmentOnly &&
            activeApproval.reviewerId === user?.id &&
            activeApproval.applicantId !== user?.id
          "
        >
          <button
            type="button"
            class="btn btn-danger"
            :disabled="deciding"
            @click="handleDecision('RETURN')"
          >
            <XCircle :size="15" />
            <span>退回修改</span>
          </button>
          <button
            type="button"
            class="btn btn-primary"
            :disabled="deciding || (heldGapCount > 0 && !confirmGaps)"
            :title="heldGapCount > 0 && !confirmGaps ? '请先勾选确认缺译暂缓影响' : ''"
            @click="handleDecision('APPROVE')"
          >
            <CheckCircle2 :size="15" />
            <span>批准通过</span>
          </button>
        </template>
      </template>
    </SlideDrawer>
  </div>
</template>

<style scoped>
.top-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 14px;
}

.tab-bar {
  display: flex;
  gap: 8px;
}

.search-bar {
  display: flex;
  gap: 8px;
  align-items: center;
}

.search-input {
  width: 220px;
}

.tab-btn {
  padding: 7px 14px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--border-subtle);
  background: var(--bg-surface);
  color: var(--ink-secondary);
  font-size: 13px;
  font-weight: 500;
}

.tab-btn.is-active {
  background: var(--accent-soft);
  border-color: var(--accent-border);
  color: var(--accent);
  font-weight: 600;
}

.table-card {
  overflow: hidden;
}

.table-scroll {
  overflow-x: auto;
}

.data-table {
  width: 100%;
  border-collapse: collapse;
  min-width: 760px;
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
}

.muted {
  font-size: 12px;
  color: var(--ink-muted);
}

.drawer-stack {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.stale-banner {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 12px 14px;
  border-radius: var(--radius-sm);
  background: var(--tone-warning-bg);
  border: 1px solid var(--tone-warning-border);
  color: var(--tone-warning-fg);
  font-size: 13px;
}

.stale-sub {
  margin-top: 3px;
  font-size: 12.5px;
  opacity: 0.92;
}

.meta-strip {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.jump-links {
  margin-left: auto;
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}

.opinion-box {
  padding: 10px 14px;
  border-radius: var(--radius-sm);
  background: var(--bg-subtle);
  border: 1px solid var(--border-subtle);
  font-size: 13px;
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.op-label {
  font-weight: 600;
  color: var(--ink-primary);
}

.history-panel {
  padding: 14px 16px;
  border-radius: var(--radius-md);
  border: 1px solid var(--border-subtle);
  background: var(--bg-subtle);
}

.panel-heading {
  margin: 0 0 10px;
  font-size: 13.5px;
  font-weight: 600;
  color: var(--ink-primary);
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.history-list,
.events-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.history-item {
  padding: 10px 12px;
  border-radius: var(--radius-sm);
  background: var(--bg-surface);
  border: 1px solid var(--border-subtle);
  font-size: 13px;
}

.history-item.is-current {
  border-color: var(--accent-border);
  background: var(--accent-softer);
}

.history-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.history-left,
.history-right {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.current-tag {
  font-size: 11.5px;
  padding: 2px 7px;
  border-radius: 999px;
  background: var(--accent-soft);
  color: var(--accent);
  font-weight: 600;
}

.history-opinion {
  margin-top: 6px;
  padding-top: 6px;
  border-top: 1px dashed var(--border-subtle);
  color: var(--ink-secondary);
  font-size: 12.5px;
}

.event-row {
  display: flex;
  align-items: baseline;
  gap: 8px;
  flex-wrap: wrap;
  font-size: 12.5px;
  padding-bottom: 6px;
  border-bottom: 1px dashed var(--border-subtle);
}

.event-row:last-child {
  border-bottom: none;
  padding-bottom: 0;
}

.gap-check {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 11px 13px;
  background: var(--tone-warning-bg);
  border: 1px solid var(--tone-warning-border);
  border-radius: var(--radius-sm);
  font-size: 13px;
}

.reassign-panel {
  padding: 14px 16px;
  border-radius: var(--radius-md);
  background: var(--accent-softer);
  border: 1px solid var(--accent-border);
}

.reassign-title {
  margin: 0 0 10px;
  font-size: 14px;
  font-weight: 600;
}

.reassign-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.reassign-actions {
  margin-top: 12px;
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}

@media (max-width: 720px) {
  .reassign-grid {
    grid-template-columns: 1fr;
  }
}
</style>
