<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue';
import { AlertTriangle, Ban, PowerOff, RefreshCw, ShieldAlert } from 'lucide-vue-next';
import {
  disableAssetFile,
  previewDisableAssetFile,
  previewRetireRevision,
  retireRevision,
  type ExtendedRevisionItem,
  type RetirePreviewResult,
} from '@/api/assets';
import ErrorBanner from '@/components/common/ErrorBanner.vue';
import SlideDrawer from '@/components/common/SlideDrawer.vue';
import { pushToast } from '@/composables/useToast';
import type { RecallPreviewResult } from '@/types/domain';
import { formatErrorMessage } from '@/utils/errors';
import { formatLanguageLabel } from '@/utils/format';

export interface DisableFileTarget {
  revisionId: number;
  revisionNo: number | null;
  fileId: number;
  fileName: string;
  language: string;
  isTranslation: boolean;
}

const props = defineProps<{
  assetId: number;
  disableTarget: DisableFileTarget | null;
  retireTarget: ExtendedRevisionItem | null;
}>();

const emit = defineEmits<{
  'close-disable': [];
  'close-retire': [];
  done: [];
}>();

// ---- 错误文件停用两步确认 ----
const disableBusy = ref(false);
const disablePreviewLoading = ref(false);
const disablePreview = ref<RecallPreviewResult | null>(null);
const disablePreviewError = ref<{ code: string; message: string; traceId?: string } | null>(null);
const disableReason = ref('');

async function loadDisablePreview(): Promise<void> {
  const target = props.disableTarget;
  if (!target) return;
  disablePreviewLoading.value = true;
  disablePreviewError.value = null;
  try {
    disablePreview.value = await previewDisableAssetFile(props.assetId, target.fileId, {
      revisionId: target.revisionId,
      language: target.language,
    });
  } catch (err) {
    const f = formatErrorMessage(err);
    disablePreviewError.value = { code: f.code, message: f.message, traceId: f.traceId };
    disablePreview.value = null;
  } finally {
    disablePreviewLoading.value = false;
  }
}

async function confirmDisable(): Promise<void> {
  const target = props.disableTarget;
  if (!target || !disablePreview.value || disableBusy.value) return;
  if (!disableReason.value.trim()) {
    pushToast({ tone: 'warning', title: '请填写停用该错误文件的明确原因' });
    return;
  }
  disableBusy.value = true;
  try {
    await disableAssetFile(props.assetId, target.fileId, {
      revisionId: target.revisionId,
      language: target.language,
      previewId: disablePreview.value.id,
      reason: disableReason.value.trim(),
    });
    pushToast({
      tone: 'success',
      title: '错误文件已停用',
      description: '既有正式阅读入口已全部停用；已下载本地副本需按处置清单线下核销。',
    });
    emit('close-disable');
    emit('done');
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({
      tone: 'danger',
      title: '停用文件失败',
      description: f.message,
      traceId: f.traceId,
    });
    if (f.code === 'STALE_SNAPSHOT') {
      await loadDisablePreview();
    }
  } finally {
    disableBusy.value = false;
  }
}

watch(
  () => props.disableTarget,
  (target) => {
    disablePreview.value = null;
    disablePreviewError.value = null;
    disableReason.value = '';
    if (target) {
      void loadDisablePreview();
    }
  },
  { immediate: true },
);

// ---- 修订机型退役两步确认 ----
const retireForm = reactive({
  deviceIds: [] as number[],
  reason: '',
});
const retirePreviewLoading = ref(false);
const retireBusy = ref(false);
const retirePreview = ref<RetirePreviewResult | null>(null);
const retirePreviewError = ref<{ code: string; message: string; traceId?: string } | null>(null);

const retireActiveDevices = computed(() => props.retireTarget?.activeDevices ?? []);

function toggleRetireDevice(id: number): void {
  const idx = retireForm.deviceIds.indexOf(id);
  if (idx >= 0) retireForm.deviceIds.splice(idx, 1);
  else retireForm.deviceIds.push(id);
  retirePreview.value = null;
  retirePreviewError.value = null;
}

function selectAllRetireDevices(): void {
  retireForm.deviceIds = retireActiveDevices.value.map((d) => d.id);
  retirePreview.value = null;
  retirePreviewError.value = null;
}

async function loadRetirePreview(): Promise<void> {
  const rev = props.retireTarget;
  if (!rev) return;
  if (retireForm.deviceIds.length === 0) {
    pushToast({ tone: 'warning', title: '请至少选择一项当前生效的机型或范围' });
    return;
  }
  retirePreviewLoading.value = true;
  retirePreviewError.value = null;
  try {
    retirePreview.value = await previewRetireRevision(rev.id, {
      deviceIds: [...retireForm.deviceIds],
    });
  } catch (err) {
    const f = formatErrorMessage(err);
    retirePreviewError.value = { code: f.code, message: f.message, traceId: f.traceId };
    retirePreview.value = null;
  } finally {
    retirePreviewLoading.value = false;
  }
}

async function confirmRetire(): Promise<void> {
  const rev = props.retireTarget;
  if (!rev || !retirePreview.value || retireBusy.value) return;
  if (!retireForm.reason.trim()) {
    pushToast({ tone: 'warning', title: '请填写办理退役的原因说明' });
    return;
  }
  retireBusy.value = true;
  try {
    await retireRevision(rev.id, {
      deviceIds: [...retireForm.deviceIds],
      previewId: retirePreview.value.id,
      reason: retireForm.reason.trim(),
    });
    pushToast({
      tone: 'success',
      title: '所选范围已办理退役',
      description: '对应范围将退出生效清单，历史签收回执永久保留。',
    });
    emit('close-retire');
    emit('done');
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({
      tone: 'danger',
      title: '办理退役失败',
      description: f.message,
      traceId: f.traceId,
    });
    if (f.code === 'STALE_SNAPSHOT') {
      await loadRetirePreview();
    }
  } finally {
    retireBusy.value = false;
  }
}

watch(
  () => props.retireTarget,
  (rev) => {
    retirePreview.value = null;
    retirePreviewError.value = null;
    retireForm.reason = '';
    if (rev) {
      retireForm.deviceIds = (rev.activeDevices ?? []).map((d) => d.id);
    } else {
      retireForm.deviceIds = [];
    }
  },
  { immediate: true },
);
</script>

<template>
  <!-- 1. 错误文件停用两步确认抽屉 -->
  <SlideDrawer
    :open="disableTarget !== null"
    title="停用错误文件（两步确认）"
    subtitle="停用同一源版同一语种的全部正式入口，不误伤底层字节相同的独立资产"
    width="540px"
    @close="emit('close-disable')"
  >
    <div v-if="disableTarget" class="drawer-stack">
      <div class="target-summary">
        <div class="target-line">
          <strong>{{ disableTarget.fileName }}</strong>
          <span class="mono muted">
            V{{ disableTarget.revisionNo ?? '?' }} ·
            {{ formatLanguageLabel(disableTarget.language) }}（{{
              disableTarget.isTranslation ? '语种译本' : '主阅读件'
            }}）
          </span>
        </div>
        <button
          type="button"
          class="btn btn-secondary btn-sm"
          :disabled="disablePreviewLoading"
          @click="loadDisablePreview"
        >
          <RefreshCw :size="13" />
          <span>{{ disablePreviewLoading ? '正在预览…' : '重新计算影响' }}</span>
        </button>
      </div>

      <ErrorBanner
        v-if="disablePreviewError"
        title="停用影响预览失败"
        :code="disablePreviewError.code"
        :message="disablePreviewError.message"
        :trace-id="disablePreviewError.traceId"
        @retry="loadDisablePreview"
      />

      <div v-else-if="disablePreviewLoading && !disablePreview" class="loading-box muted">
        正在核对关联批次、在用授权与本地下载记录…
      </div>

      <template v-else-if="disablePreview">
        <div class="impact-grid">
          <div class="impact-cell">
            <span>受影响明细总数</span>
            <strong>{{ disablePreview.count }}</strong>
          </div>
          <div class="impact-cell">
            <span>当前待撤权</span><strong>{{ disablePreview.active ?? '—' }}</strong>
          </div>
          <div class="impact-cell">
            <span>历史已失效</span><strong>{{ disablePreview.historical ?? '—' }}</strong>
          </div>
          <div class="impact-cell">
            <span>待执行 / 未发</span>
            <strong>{{ disablePreview.pending ?? 0 }}</strong>
          </div>
          <div class="impact-cell">
            <span>已打开</span>
            <strong>{{ disablePreview.opened }}</strong>
          </div>
          <div class="impact-cell is-warn">
            <span>已下载（进处置清单）</span>
            <strong>{{ disablePreview.downloaded }}</strong>
          </div>
          <div class="impact-cell">
            <span>已签收（保留回执）</span>
            <strong>{{ disablePreview.signed }}</strong>
          </div>
          <div class="impact-cell">
            <span>保留其他独立授权</span>
            <strong>{{ disablePreview.retained }}</strong>
          </div>
        </div>

        <div
          v-if="
            (disablePreview.files?.length ?? 0) > 0 || (disablePreview.batches?.length ?? 0) > 0
          "
          class="scope-box"
        >
          <div v-if="disablePreview.files?.length">
            <span class="muted">涉及文件：</span>
            <strong class="mono">{{ disablePreview.files.join('、') }}</strong>
          </div>
          <div v-if="disablePreview.batches?.length" style="margin-top: 4px">
            <span class="muted">关联批次：</span>
            <strong class="mono">{{ disablePreview.batches.join('、') }}</strong>
          </div>
        </div>

        <div v-if="disablePreview.count === 0" class="info-banner">
          <ShieldAlert :size="16" />
          <span>
            当前尚无已生效的正式分发记录；确认停用后将标记该错误文件不可用，阻止后续批次与翻译引用。
          </span>
        </div>

        <div class="dispose-alert" role="alert">
          <AlertTriangle :size="16" />
          <div>
            <strong>正式入口全停与本地副本处置提示：</strong>
            <div>
              确认停用后，该错误文件在全部既有批次的正式在线入口将立即失效且不自动恢复旧版，历史签收回执永久保留。
              <template v-if="disablePreview.downloaded > 0">
                本次有
                <strong>{{ disablePreview.downloaded }}</strong>
                条已下载记录将进入副本处置清单，需在线下核查回收，系统不承诺远程删除员工本地文件。
              </template>
              <template v-else>
                若后续核查发现存在离线副本，请按企业处置清单线下跟进，系统不承诺远程删除本地副本。
              </template>
            </div>
          </div>
        </div>

        <div>
          <label class="field-label" for="asset-disable-reason">
            停用原因 <span class="field-required">*</span>
          </label>
          <textarea
            id="asset-disable-reason"
            v-model="disableReason"
            class="field-textarea"
            rows="3"
            placeholder="例如：第 12 页电气接线图有误，需全局停用当前阅读件并重发修订版"
          />
        </div>
      </template>
    </div>

    <template #footer>
      <button type="button" class="btn btn-secondary" @click="emit('close-disable')">取消</button>
      <button
        type="button"
        class="btn btn-danger"
        :disabled="!disablePreview || disableBusy || disablePreviewLoading"
        @click="confirmDisable"
      >
        <Ban :size="14" />
        <span>{{ disableBusy ? '正在停用…' : '确认停用错误文件' }}</span>
      </button>
    </template>
  </SlideDrawer>

  <!-- 2. 修订机型退役两步确认抽屉 -->
  <SlideDrawer
    :open="retireTarget !== null"
    :title="
      retireTarget ? `办理修订退役 · V${retireTarget.number ?? retireTarget.id}` : '办理修订退役'
    "
    subtitle="按机型或通用范围选择退役对象，先预览受影响授权与副本，再确认执行"
    width="540px"
    @close="emit('close-retire')"
  >
    <div v-if="retireTarget" class="drawer-stack">
      <div>
        <div class="label-row">
          <span class="field-label">
            选择本次退役的当前生效范围 <span class="field-required">*</span>
          </span>
          <button
            v-if="retireActiveDevices.length > 1"
            type="button"
            class="btn btn-ghost btn-sm"
            @click="selectAllRetireDevices"
          >
            全选生效机型
          </button>
        </div>

        <div class="pill-picks">
          <label v-for="d in retireActiveDevices" :key="d.id" class="pick-pill">
            <input
              type="checkbox"
              :checked="retireForm.deviceIds.includes(d.id)"
              @change="toggleRetireDevice(d.id)"
            />
            <span>{{ d.name }}</span>
          </label>
        </div>

        <div style="margin-top: 10px">
          <button
            type="button"
            class="btn btn-secondary btn-sm"
            :disabled="retirePreviewLoading || retireForm.deviceIds.length === 0"
            @click="loadRetirePreview"
          >
            <RefreshCw :size="13" />
            <span>{{ retirePreviewLoading ? '正在预览退役影响…' : '第一步：预览退役影响' }}</span>
          </button>
        </div>
      </div>

      <ErrorBanner
        v-if="retirePreviewError"
        title="退役影响预览失败"
        :code="retirePreviewError.code"
        :message="retirePreviewError.message"
        :trace-id="retirePreviewError.traceId"
        @retry="loadRetirePreview"
      />

      <template v-if="retirePreview">
        <div class="scope-box">
          <div>
            <span class="muted">本次退役范围：</span>
            <strong>{{ retirePreview.devices.join('、') || '—' }}</strong>
          </div>
          <div style="margin-top: 4px">
            <span class="muted">退役后仍生效范围：</span>
            <strong>
              {{
                retirePreview.remaining.length > 0
                  ? retirePreview.remaining.join('、')
                  : '无（该修订将全部退出生效）'
              }}
            </strong>
          </div>
        </div>

        <div class="impact-grid">
          <div class="impact-cell">
            <span>当前有效授权</span>
            <strong>{{ retirePreview.active }}</strong>
          </div>
          <div class="impact-cell">
            <span>应签未签</span>
            <strong>{{ retirePreview.unsigned }}</strong>
          </div>
          <div class="impact-cell">
            <span>暂缓待发</span>
            <strong>{{ retirePreview.held }}</strong>
          </div>
          <div class="impact-cell is-warn">
            <span>已下载副本</span>
            <strong>{{ retirePreview.downloaded }}</strong>
          </div>
        </div>

        <div class="dispose-alert" role="alert">
          <AlertTriangle :size="16" />
          <div>
            <strong>退役影响与副本处置说明：</strong>
            <div>
              所选范围的生效状态将被终止，不会自动恢复更早历史版本；既有历史签收回执保持可查。
              <template v-if="retirePreview.downloaded > 0">
                有
                <strong>{{ retirePreview.downloaded }}</strong>
                份已下载本地副本需进入线下复核处置，系统不承诺远程删除。
              </template>
            </div>
          </div>
        </div>

        <div>
          <label class="field-label" for="asset-retire-reason">
            退役原因 <span class="field-required">*</span>
          </label>
          <textarea
            id="asset-retire-reason"
            v-model="retireForm.reason"
            class="field-textarea"
            rows="3"
            placeholder="例如：该机型已停产下线，不再对外提供现场服务手册"
          />
        </div>
      </template>
    </div>

    <template #footer>
      <button type="button" class="btn btn-secondary" @click="emit('close-retire')">取消</button>
      <button
        type="button"
        class="btn btn-danger"
        :disabled="!retirePreview || retireBusy || retirePreviewLoading"
        @click="confirmRetire"
      >
        <PowerOff :size="14" />
        <span>{{ retireBusy ? '正在办理退役…' : '第二步：确认办理退役' }}</span>
      </button>
    </template>
  </SlideDrawer>
</template>

<style scoped>
.drawer-stack {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.target-summary {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
  padding: 12px 14px;
  border-radius: var(--radius-sm);
  background: var(--bg-subtle);
  border: 1px solid var(--border-subtle);
}

.target-line {
  display: flex;
  flex-direction: column;
  gap: 3px;
  font-size: 13px;
}

.loading-box {
  padding: 20px;
  text-align: center;
  border-radius: var(--radius-sm);
  background: var(--bg-subtle);
}

.impact-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
}

.impact-cell {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 10px 12px;
  border-radius: var(--radius-sm);
  background: var(--bg-subtle);
  border: 1px solid var(--border-subtle);
  font-size: 12.5px;
}

.impact-cell strong {
  font-size: 20px;
  color: var(--ink-primary);
}

.impact-cell.is-warn {
  background: var(--tone-warning-bg);
  border-color: var(--tone-warning-border);
}

.impact-cell.is-warn strong {
  color: var(--tone-warning-fg);
}

.scope-box {
  padding: 10px 14px;
  border-radius: var(--radius-sm);
  background: var(--bg-sidebar);
  border: 1px solid var(--border-subtle);
  font-size: 13px;
}

.info-banner {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 10px 12px;
  border-radius: var(--radius-sm);
  background: var(--accent-soft);
  border: 1px solid var(--accent-border);
  color: var(--accent);
  font-size: 12.5px;
}

.dispose-alert {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 11px 13px;
  border-radius: var(--radius-sm);
  background: var(--tone-danger-bg);
  border: 1px solid var(--tone-danger-border);
  color: var(--tone-danger-fg);
  font-size: 12.5px;
  line-height: 1.5;
}

.label-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.pill-picks {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 6px;
}

.pick-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 5px 11px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--border-default);
  background: var(--bg-surface);
  font-size: 12.5px;
  cursor: pointer;
}

.muted {
  color: var(--ink-muted);
  font-size: 12.5px;
}
</style>
