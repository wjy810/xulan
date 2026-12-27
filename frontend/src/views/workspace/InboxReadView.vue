<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import {
  AlertTriangle,
  ArrowLeft,
  CheckCircle2,
  Clock,
  Download,
  Flag,
  RefreshCw,
} from 'lucide-vue-next';
import {
  fetchInboxDetail,
  getInboxContentUrl,
  markInboxOpened,
  reportInboxIssue,
  signInboxItem,
} from '@/api/distribution';
import ErrorBanner from '@/components/common/ErrorBanner.vue';
import { downloadProtected } from '@/api/client';
import { ApiError } from '@/types/api';
import FilePreviewPane from '@/components/common/FilePreviewPane.vue';
import SlideDrawer from '@/components/common/SlideDrawer.vue';
import StatusBadge from '@/components/common/StatusBadge.vue';
import { useAsyncState } from '@/composables/useAsyncState';
import { requestConfirm } from '@/composables/useConfirm';
import { pushToast } from '@/composables/useToast';
import { useAuth } from '@/stores/auth';
import type { InboxItem } from '@/types/domain';
import { formatErrorMessage } from '@/utils/errors';
import { formatDateTime, formatLanguageLabel, formatStatusBadge } from '@/utils/format';
import { issueStatuses, issueTypes } from '@/utils/issues';

const route = useRoute();
const router = useRouter();
const { user } = useAuth();

const inboxId = computed(() => Number(route.params.id));
const detailState = useAsyncState<InboxItem>();

const previewSucceeded = ref(false);
const openRecorded = ref(false);
const signing = ref(false);
const contentRevoked = ref(false);
let revision = 0;
const openedScope = ref<string>();

const issueDrawerOpen = ref(false);
const issueSubmitting = ref(false);
const issueForm = reactive<{
  type: 'DEVICE' | 'LANGUAGE' | 'ERROR' | 'UNREADABLE' | 'OTHER';
  detail: string;
}>({
  type: 'DEVICE',
  detail: '',
});

const contentUrl = computed(() => getInboxContentUrl(inboxId.value, false));
const downloadUrl = computed(() => getInboxContentUrl(inboxId.value, true));
const downloading = ref(false);
let downloadRequest: AbortController | undefined;
function cancelDownload() {
  downloadRequest?.abort();
  downloading.value = false;
}
async function handleDownload() {
  const item = detailState.data.value;
  if (!previewActive.value || !item?.reading || !item.allowDownload || downloading.value) return;
  const request = new AbortController();
  downloadRequest = request;
  downloading.value = true;
  try {
    await downloadProtected(downloadUrl.value, item.reading, request.signal);
  } catch (e) {
    if (request.signal.aborted || (e instanceof DOMException && e.name === 'AbortError')) return;
    const f = formatErrorMessage(e);
    if (
      (e instanceof ApiError && [401, 403, 404, 410].includes(e.status)) ||
      ['GRANT_EXPIRED', 'STALE_SNAPSHOT'].includes(f.code)
    ) {
      await clearDeniedContent();
    }
    pushToast({
      tone: 'warning',
      title: '无法下载阅读件',
      description: f.message,
      traceId: f.traceId,
    });
  } finally {
    if (downloadRequest === request) downloading.value = false;
  }
}

const previewActive = computed(
  () => detailState.data.value?.access === 'ACTIVE' && !contentRevoked.value,
);

const canActivelySign = computed(() => {
  const item = detailState.data.value;
  if (!item || contentRevoked.value) return false;
  return (
    item.required &&
    item.access === 'ACTIVE' &&
    !item.signedAt &&
    previewSucceeded.value &&
    openRecorded.value
  );
});

async function loadDetail(): Promise<void> {
  cancelDownload();
  revision++;
  detailState.reset();
  openedScope.value = undefined;
  previewSucceeded.value = false;
  openRecorded.value = false;
  contentRevoked.value = false;
  await detailState.execute((signal) => fetchInboxDetail(inboxId.value, signal));
}

// Do not remount a denied document even if metadata still says ACTIVE. A user can explicitly
// refresh after resolving a scope change or a transient access problem.
async function clearDeniedContent(): Promise<void> {
  if (contentRevoked.value) return;
  cancelDownload();
  revision++;
  contentRevoked.value = true;
  previewSucceeded.value = false;
  openedScope.value = undefined;
  openRecorded.value = false;
  detailState.reset();
  await detailState.execute((signal) => fetchInboxDetail(inboxId.value, signal));
}

async function handlePreviewLoaded(): Promise<void> {
  const item = detailState.data.value;
  if (!item || item.access !== 'ACTIVE' || contentRevoked.value) return;
  const request = revision;
  if (openRecorded.value) return;
  openRecorded.value = true;
  try {
    const viewed = await markInboxOpened(item.id);
    if (request !== revision || item.id !== inboxId.value) return;
    openedScope.value = viewed.scope;
    if (!item.openedAt || item.scopeChanged) {
      const fresh = await fetchInboxDetail(item.id);
      if (request !== revision || item.id !== inboxId.value) return;
      detailState.data.value = fresh;
      if (fresh.access !== 'ACTIVE' || fresh.scopeChanged) {
        contentRevoked.value = true;
        return;
      }
    }
    previewSucceeded.value = true;
  } catch (err) {
    if (request !== revision) return;
    previewSucceeded.value = false;
    openRecorded.value = false;
    const f = formatErrorMessage(err);
    if (['GRANT_EXPIRED', 'ACCESS_DENIED', 'STALE_SNAPSHOT'].includes(f.code)) {
      await clearDeniedContent();
    }
    pushToast({
      tone: 'warning',
      title: '记录首次打开状态失败',
      description: f.message,
      traceId: f.traceId,
    });
  }
}

function handlePreviewError(): void {
  previewSucceeded.value = false;
  openRecorded.value = false;
  openedScope.value = undefined;
  revision++;
}

async function handleSign(): Promise<void> {
  const item = detailState.data.value;
  if (!item || signing.value || !canActivelySign.value) return;
  const c = await requestConfirm({
    title: '确认收到并签署个人回执',
    description: '确认操作将由本人账号生成正式签收时间与回执，不可代签，旧版回执不会迁移至新版。',
    scopeSummary: `${item.code} ${item.title} · 设备 ${item.device} · ${formatLanguageLabel(item.language)} · V${item.revisionNo ?? '?'}${item.translationNo ? ` 译#${item.translationNo}` : ''}`,
    confirmText: '本人确认收到',
  });
  if (!c.confirmed || item.id !== inboxId.value || !canActivelySign.value) return;

  signing.value = true;
  try {
    await signInboxItem(item.id, openedScope.value);
    pushToast({ tone: 'success', title: '签收成功', description: '已保存正式签收回执。' });
    await loadDetail();
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({
      tone: 'danger',
      title: '签收未能完成',
      description: f.message,
      traceId: f.traceId,
    });
    if (['GRANT_EXPIRED', 'ACCESS_DENIED', 'STALE_SNAPSHOT'].includes(f.code)) {
      await clearDeniedContent();
    }
  } finally {
    signing.value = false;
  }
}

async function handleSubmitIssue(): Promise<void> {
  const item = detailState.data.value;
  if (!item || issueSubmitting.value) return;
  if (!issueForm.detail.trim()) {
    pushToast({ tone: 'warning', title: '请填写异议说明' });
    return;
  }
  issueSubmitting.value = true;
  const current = revision;
  try {
    const ticket = await reportInboxIssue(item.id, {
      type: issueForm.type,
      detail: issueForm.detail.trim(),
    });
    if (current !== revision) return;
    issueDrawerOpen.value = false;
    issueForm.detail = '';
    pushToast({
      tone: 'success',
      title: '异议 #' + ticket.id + ' 已提交给资料负责人',
      description: '反馈异议不会替您确认签收，也不会自动延长截止时间。',
    });
    try {
      const fresh = await fetchInboxDetail(item.id);
      if (current !== revision || !detailState.data.value) return;
      if (
        fresh.access !== 'ACTIVE' ||
        fresh.scopeChanged ||
        fresh.reading?.sha256 !== item.reading?.sha256
      ) {
        await clearDeniedContent();
      } else detailState.data.value.issues = fresh.issues;
    } catch (error) {
      if (current !== revision) return;
      const f = formatErrorMessage(error);
      if (['GRANT_EXPIRED', 'ACCESS_DENIED', 'STALE_SNAPSHOT', 'NOT_FOUND'].includes(f.code))
        await clearDeniedContent();
      pushToast({
        tone: 'warning',
        title: '反馈已提交，暂时无法刷新工单状态',
        description: f.message,
        traceId: f.traceId,
      });
    }
  } catch (err) {
    if (current !== revision) return;
    const f = formatErrorMessage(err);
    pushToast({
      tone: 'danger',
      title: '提交异议失败',
      description: f.message,
      traceId: f.traceId,
    });
  } finally {
    issueSubmitting.value = false;
  }
}

function handleBack(): void {
  contentRevoked.value = true;
  router.back();
}

watch(inboxId, () => {
  issueDrawerOpen.value = false;
  issueForm.detail = '';
  issueForm.type = 'DEVICE';
  void loadDetail();
});

let refreshTimer: number | undefined;
let refreshing = false;
async function checkAccess() {
  if (document.hidden || refreshing || !previewActive.value) return;
  refreshing = true;
  const current = revision;
  try {
    const detail = await fetchInboxDetail(inboxId.value);
    if (current !== revision) return;
    if (
      detail.access !== 'ACTIVE' ||
      detail.scopeChanged ||
      detail.reading?.sha256 !== detailState.data.value?.reading?.sha256
    ) {
      await clearDeniedContent();
    } else detailState.data.value = detail;
  } catch {
    if (current === revision) await clearDeniedContent();
  } finally {
    refreshing = false;
  }
}
onMounted(() => {
  void loadDetail();
  document.addEventListener('visibilitychange', checkAccess);
  window.addEventListener('focus', checkAccess);
  refreshTimer = window.setInterval(checkAccess, 30000);
});

onBeforeUnmount(() => {
  document.removeEventListener('visibilitychange', checkAccess);
  window.removeEventListener('focus', checkAccess);
  window.clearInterval(refreshTimer);
  cancelDownload();
  revision++;
  contentRevoked.value = true;
});
</script>

<template>
  <div class="read-page">
    <div class="top-nav-row">
      <button type="button" class="btn btn-ghost btn-sm" @click="handleBack">
        <ArrowLeft :size="15" />
        <span>返回</span>
      </button>
      <button type="button" class="btn btn-ghost btn-sm" @click="loadDetail">
        <RefreshCw :size="14" />
        <span>刷新授权状态</span>
      </button>
    </div>

    <ErrorBanner
      v-if="detailState.phase.value === 'error' && detailState.error.value"
      :title="detailState.error.value.title"
      :code="detailState.error.value.code"
      :message="detailState.error.value.message"
      :action-hint="detailState.error.value.actionHint"
      :trace-id="detailState.error.value.traceId"
      @retry="loadDetail"
    />

    <template v-else-if="detailState.data.value">
      <!-- 固定展示设备、语种、修订号、变更摘要与截止时间（适配 390px 手机端） -->
      <section class="surface-card sticky-meta">
        <div class="meta-top">
          <div class="title-block">
            <div class="code-line">
              <span class="mono muted">{{ detailState.data.value.code }}</span>
              <StatusBadge
                :label="formatStatusBadge(detailState.data.value.access).label"
                :tone="formatStatusBadge(detailState.data.value.access).tone"
              />
              <StatusBadge
                v-if="detailState.data.value.signedAt"
                label="已确认签收"
                tone="success"
              />
            </div>
            <h1 class="doc-title">{{ detailState.data.value.title }}</h1>
          </div>

          <div class="action-cluster">
            <!-- 操作随正文授权失效同步收起 -->
            <!-- 下载独立走受控接口 ?download=true，不触发 /open 也不代替签收 -->
            <button
              v-if="previewActive && detailState.data.value.allowDownload"
              type="button"
              :disabled="downloading"
              class="btn btn-secondary btn-sm"
              @click="handleDownload"
            >
              <Download :size="14" />
              <span>{{ downloading ? '正在下载…' : '下载阅读件' }}</span>
            </button>
            <button type="button" class="btn btn-secondary btn-sm" @click="issueDrawerOpen = true">
              <Flag :size="14" />
              <span>资料有误 / 异议</span>
            </button>
            <button
              v-if="
                previewActive && detailState.data.value.required && !detailState.data.value.signedAt
              "
              type="button"
              class="btn btn-primary btn-sm"
              :disabled="!canActivelySign || signing"
              :title="
                !previewSucceeded
                  ? '请等待受控正文展示成功后再确认签收'
                  : detailState.data.value.access !== 'ACTIVE'
                    ? '当前授权已失效，无法签收旧版'
                    : ''
              "
              @click="handleSign"
            >
              <CheckCircle2 :size="15" />
              <span>{{ signing ? '提交签收中…' : '确认收到' }}</span>
            </button>
          </div>
        </div>

        <div class="meta-grid">
          <div class="meta-item">
            <span class="meta-label">适用设备</span>
            <strong>{{ detailState.data.value.device }}</strong>
          </div>
          <div class="meta-item">
            <span class="meta-label">语种与修订</span>
            <strong class="mono">
              {{ formatLanguageLabel(detailState.data.value.language) }} · V{{
                detailState.data.value.revisionNo ?? '?'
              }}
              <template v-if="detailState.data.value.translationNo">
                （译#{{ detailState.data.value.translationNo }}）
              </template>
            </strong>
          </div>
          <div class="meta-item">
            <span class="meta-label">签收截止</span>
            <strong class="due-strong">
              <Clock :size="13" />
              {{ formatDateTime(detailState.data.value.dueAt, user?.timezone) }}
            </strong>
          </div>
          <div class="meta-item">
            <span class="meta-label">回执状态</span>
            <strong>
              {{
                detailState.data.value.signedAt
                  ? `已于 ${formatDateTime(detailState.data.value.signedAt, user?.timezone)} 签收`
                  : !detailState.data.value.required
                    ? '普通通知，无需签收'
                    : detailState.data.value.access === 'EXPIRED'
                      ? '到期未签'
                      : !previewActive
                        ? '授权已结束，未签收'
                        : detailState.data.value.openedAt
                          ? `首次打开 ${formatDateTime(detailState.data.value.openedAt, user?.timezone)}`
                          : '待正文展示后确认'
              }}
            </strong>
          </div>
        </div>

        <div v-for="issue in detailState.data.value.issues" :key="issue.id" class="change-strip">
          <strong
            >异议 #{{ issue.id }} · {{ issueTypes[issue.type] ?? issue.type }} ·
            {{ issueStatuses[issue.status] }}</strong
          >
          <div>
            负责人 · {{ issue.assignee || '待分配' }}
            <span v-if="issue.dueAt && issue.status === 'PROCESSING'">
              · 处理期限 {{ formatDateTime(issue.dueAt, user?.timezone) }}</span
            >
          </div>
          <div v-if="issue.resolution">处理结果 · {{ issue.resolution }}</div>
        </div>
        <div v-if="detailState.data.value.changeNote" class="change-strip">
          <strong>变更摘要：</strong>{{ detailState.data.value.changeNote }}
        </div>
        <div
          v-if="detailState.data.value.receiptFile"
          class="change-strip"
          style="overflow-wrap: anywhere"
        >
          <strong>签收回执 #{{ detailState.data.value.receiptId }}</strong>
          {{ detailState.data.value.receiptFile.name }} · SHA-256
          {{ detailState.data.value.receiptFile.sha256 }}
        </div>
      </section>

      <div v-if="!previewActive" class="expired-banner" role="alert">
        <AlertTriangle :size="18" />
        <div v-if="detailState.data.value.access === 'ACTIVE'">
          <strong>需要重新核实阅读权限</strong>
          <p>正文已清除，请刷新授权状态并核对适用设备后再试。</p>
        </div>
        <div v-else>
          <strong
            >当前入口已失效（{{ formatStatusBadge(detailState.data.value.access).label }}）</strong
          >
          <p>该版本可能已被撤回、到期或替换为新版本。受控正文已清除，历史回执记录继续保留。</p>
        </div>
      </div>

      <FilePreviewPane
        @denied="clearDeniedContent"
        v-else
        :key="detailState.data.value.id"
        :src="contentUrl"
        :mime="detailState.data.value.reading?.mime"
        :file-name="detailState.data.value.reading?.name"
        :previewable="detailState.data.value.reading?.previewable ?? true"
        :active="previewActive"
        @loaded="handlePreviewLoaded"
        @error="handlePreviewError"
      />
    </template>

    <SlideDrawer
      :open="issueDrawerOpen"
      title="提交资料异议单"
      subtitle="系统已自动带入当前设备、语种、修订号与批次编号，提交后由资料负责人核实"
      width="440px"
      @close="issueDrawerOpen = false"
    >
      <div class="form-stack">
        <div>
          <label class="field-label" for="iss-type">
            异议类型 <span class="field-required">*</span>
          </label>
          <select id="iss-type" v-model="issueForm.type" class="field-select">
            <option value="DEVICE">设备型号不符</option>
            <option value="LANGUAGE">工作语言不符</option>
            <option value="ERROR">资料内容存在错误</option>
            <option value="UNREADABLE">文件无法打开或显示异常</option>
            <option value="OTHER">其他问题</option>
          </select>
        </div>
        <div>
          <label class="field-label" for="iss-detail">
            具体说明 <span class="field-required">*</span>
          </label>
          <textarea
            id="iss-detail"
            maxlength="1500"
            v-model="issueForm.detail"
            class="field-textarea"
            rows="4"
            placeholder="请描述具体页码、设备型号差异或错误内容…"
          />
          <p class="field-hint">
            同类未解决的异议会追加到原工单。提交异议不会代您签收或延长签收期限。
          </p>
        </div>
      </div>
      <template #footer>
        <button type="button" class="btn btn-secondary" @click="issueDrawerOpen = false">
          取消
        </button>
        <button
          type="button"
          class="btn btn-primary"
          :disabled="issueSubmitting"
          @click="handleSubmitIssue"
        >
          {{ issueSubmitting ? '提交中…' : '提交异议' }}
        </button>
      </template>
    </SlideDrawer>
  </div>
</template>

<style scoped>
.top-nav-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
}

.sticky-meta {
  padding: 16px 18px;
  margin-bottom: 16px;
}

.meta-top {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 14px;
  flex-wrap: wrap;
}

.code-line {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.muted {
  color: var(--ink-muted);
  font-size: 12px;
}

.doc-title {
  margin: 6px 0 0;
  font-size: 18px;
  font-weight: 700;
  color: var(--ink-primary);
}

.action-cluster {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.meta-grid {
  margin-top: 14px;
  padding-top: 12px;
  border-top: 1px solid var(--border-subtle);
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(150px, 1fr));
  gap: 10px;
}

.meta-item {
  display: flex;
  flex-direction: column;
  gap: 3px;
  font-size: 13px;
}

.meta-label {
  font-size: 11.5px;
  color: var(--ink-muted);
}

.due-strong {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.change-strip {
  margin-top: 12px;
  padding: 9px 12px;
  background: var(--accent-softer);
  border: 1px solid var(--accent-border);
  border-radius: var(--radius-sm);
  font-size: 13px;
  color: var(--ink-primary);
}

.expired-banner {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  padding: 18px 20px;
  background: var(--tone-danger-bg);
  border: 1px solid var(--tone-danger-border);
  border-radius: var(--radius-md);
  color: var(--tone-danger-fg);
}

.expired-banner p {
  margin: 4px 0 0;
  font-size: 13px;
  color: var(--ink-primary);
}

.form-stack {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

@media (max-width: 640px) {
  .sticky-meta {
    padding: 12px;
  }

  .doc-title {
    font-size: 16px;
  }

  .meta-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .action-cluster {
    width: 100%;
  }

  .action-cluster > * {
    flex: 1 1 auto;
  }
}
</style>
