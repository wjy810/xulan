<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { AlertTriangle, Columns2, FileText, Rows2 } from 'lucide-vue-next';
import { getFileContentUrl } from '@/api/assets';
import FilePreviewPane from '@/components/common/FilePreviewPane.vue';
import MetricCard from '@/components/common/MetricCard.vue';
import StatusBadge from '@/components/common/StatusBadge.vue';
import { useAuth } from '@/stores/auth';
import { useGlobalOptions } from '@/stores/options';
import type {
  ApprovalItem,
  BatchApprovalSnapshot,
  BatchRow,
  PreviewResult,
  SourceApprovalSnapshot,
  TranslationApprovalSnapshot,
} from '@/types/domain';
import {
  formatBatchImpact,
  formatDateTime,
  formatFileSize,
  formatLanguageLabel,
  formatStatusBadge,
} from '@/utils/format';

const props = defineProps<{
  approval: ApprovalItem;
}>();

const { user } = useAuth();
const { options } = useGlobalOptions();

const sourcePreviewTab = ref<'reading' | 'source' | number>('reading');
watch(
  () => props.approval.id,
  () => {
    sourcePreviewTab.value = 'reading';
  },
);
const compareLayout = ref<'side' | 'stack'>('side');
const batchRowFilter = ref<'ALL' | PreviewResult>('ALL');

const sourceSnap = computed<SourceApprovalSnapshot | null>(() =>
  props.approval.type === 'SOURCE' && props.approval.snapshot
    ? (props.approval.snapshot as unknown as SourceApprovalSnapshot)
    : null,
);

const attachment = computed(() =>
  sourceSnap.value?.attachments?.find((file) => file.id === sourcePreviewTab.value),
);
const translationSnap = computed<TranslationApprovalSnapshot | null>(() =>
  props.approval.type === 'TRANSLATION' && props.approval.snapshot
    ? (props.approval.snapshot as unknown as TranslationApprovalSnapshot)
    : null,
);

const batchSnap = computed<BatchApprovalSnapshot | null>(() =>
  (props.approval.type === 'BATCH' || props.approval.type === 'SUPPLEMENT') &&
  props.approval.snapshot
    ? (props.approval.snapshot as unknown as BatchApprovalSnapshot)
    : null,
);

const sourceDeviceLabels = computed<string[]>(() => {
  const snap = sourceSnap.value;
  if (!snap) return [];
  if (snap.general) return ['通用资料（不限设备）'];
  const ids = snap.deviceIds ?? [];
  if (ids.length === 0) return ['未指定设备'];
  const map = new Map((options.value?.devices ?? []).map((d) => [d.id, `${d.name} (${d.code})`]));
  return ids.map((id) => map.get(id) ?? `设备 #${id}`);
});

const filteredBatchRows = computed<BatchRow[]>(() => {
  const rows = batchSnap.value?.rows ?? [];
  if (batchRowFilter.value === 'ALL') return rows;
  return rows.filter((r) => r.result === batchRowFilter.value);
});
</script>

<template>
  <div class="snap-root">
    <!-- 1. SOURCE 源稿技术审核 -->
    <template v-if="sourceSnap">
      <section class="summary-card">
        <div class="summary-head">
          <div class="head-left">
            <FileText :size="16" class="accent-icon" />
            <span v-if="sourceSnap.asset?.code" class="mono muted">{{
              sourceSnap.asset.code
            }}</span>
            <strong>{{ sourceSnap.asset?.title || approval.title }}</strong>
            <StatusBadge
              :label="sourceSnap.number ? `V${sourceSnap.number}` : '送审修订'"
              tone="info"
              :show-icon="false"
            />
          </div>
          <span class="muted">源语种：{{ formatLanguageLabel(sourceSnap.language) }}</span>
        </div>

        <div class="kv-grid">
          <div class="kv-item">
            <span class="kv-k">适用范围</span>
            <span class="kv-v">{{ sourceDeviceLabels.join('、') }}</span>
          </div>
          <div class="kv-item">
            <span class="kv-k">替代关系</span>
            <span class="kv-v">
              {{
                sourceSnap.parentId
                  ? `基于修订 #${sourceSnap.parentId} 演进替代`
                  : '首个版本 / 独立演进'
              }}
            </span>
          </div>
          <div class="kv-item">
            <span class="kv-k">拟生效窗口</span>
            <span class="kv-v mono">
              {{ formatDateTime(sourceSnap.startsAt, user?.timezone) }} 至
              {{ formatDateTime(sourceSnap.endsAt, user?.timezone) }}
            </span>
          </div>
          <div class="kv-item full">
            <span class="kv-k">变更摘要</span>
            <span class="kv-v">{{ sourceSnap.changeNote || '未填写变更摘要' }}</span>
          </div>
        </div>
      </section>

      <section class="preview-block">
        <div class="preview-bar">
          <div class="tab-pills">
            <button
              type="button"
              class="pill-btn"
              :class="{ 'is-active': sourcePreviewTab === 'reading' }"
              @click="sourcePreviewTab = 'reading'"
            >
              主阅读件
              <span v-if="sourceSnap.reading" class="muted">
                · {{ sourceSnap.reading.name }} ({{ formatFileSize(sourceSnap.reading.size) }})
              </span>
            </button>
            <button
              v-if="sourceSnap.source"
              type="button"
              class="pill-btn"
              :class="{ 'is-active': sourcePreviewTab === 'source' }"
              @click="sourcePreviewTab = 'source'"
            >
              工作源稿 · {{ sourceSnap.source.name }} ({{ formatFileSize(sourceSnap.source.size) }})
            </button>
            <button
              v-for="file in sourceSnap.attachments"
              :key="file.id"
              type="button"
              class="pill-btn"
              :class="{ 'is-active': sourcePreviewTab === file.id }"
              @click="sourcePreviewTab = file.id"
            >
              工作附件 · {{ file.name }} ({{ formatFileSize(file.size) }})
            </button>
          </div>
        </div>

        <FilePreviewPane
          v-if="sourcePreviewTab === 'reading' && sourceSnap.reading"
          :src="
            getFileContentUrl(sourceSnap.reading.id, {
              revisionId: approval.revisionId ?? undefined,
              purpose: 'READ',
            })
          "
          :mime="sourceSnap.reading.mime"
          :file-name="sourceSnap.reading.name"
          :previewable="sourceSnap.reading.previewable"
        />
        <FilePreviewPane
          v-else-if="sourcePreviewTab === 'source' && sourceSnap.source"
          :src="
            getFileContentUrl(sourceSnap.source.id, {
              revisionId: approval.revisionId ?? undefined,
              purpose: 'SOURCE',
            })
          "
          :mime="sourceSnap.source.mime"
          :file-name="sourceSnap.source.name"
          :previewable="sourceSnap.source.previewable"
        />
        <FilePreviewPane
          v-else-if="attachment"
          :src="
            getFileContentUrl(attachment.id, {
              revisionId: approval.revisionId ?? undefined,
              purpose: 'ATTACHMENT',
            })
          "
          :mime="attachment.mime"
          :file-name="attachment.name"
          :previewable="attachment.previewable"
        />
        <div v-else class="empty-hint">当前送审快照未包含可预览文件。</div>
      </section>
    </template>

    <!-- 2. TRANSLATION 语种译本校对（两栏比对） -->
    <template v-else-if="translationSnap">
      <section class="summary-card">
        <div class="summary-head">
          <div class="head-left">
            <strong>{{ approval.title }}</strong>
            <StatusBadge
              :label="`源版 V${translationSnap.revisionNo ?? '?'}`"
              tone="neutral"
              :show-icon="false"
            />
            <StatusBadge
              :label="`${formatLanguageLabel(translationSnap.language)} · 译本 #${translationSnap.number ?? 1}`"
              tone="info"
              :show-icon="false"
            />
          </div>
          <div class="layout-switch">
            <button
              type="button"
              class="btn btn-ghost btn-sm"
              :class="{ 'is-selected': compareLayout === 'side' }"
              @click="compareLayout = 'side'"
            >
              <Columns2 :size="14" />
              <span>并排对照</span>
            </button>
            <button
              type="button"
              class="btn btn-ghost btn-sm"
              :class="{ 'is-selected': compareLayout === 'stack' }"
              @click="compareLayout = 'stack'"
            >
              <Rows2 :size="14" />
              <span>上下对照</span>
            </button>
          </div>
        </div>
        <div v-if="translationSnap.referenceRevisionNo" class="note-strip">
          参考了 V{{ translationSnap.referenceRevisionNo }} 第
          {{ translationSnap.referenceNumber }} 稿。请独立核对 V{{ translationSnap.revisionNo }}
          的内容。
        </div>
        <div v-if="translationSnap.note" class="note-strip">
          <strong>译者提交说明：</strong>{{ translationSnap.note }}
        </div>
      </section>

      <section class="compare-grid" :class="`layout-${compareLayout}`">
        <div class="compare-col">
          <div class="col-head">
            <strong>已审源稿（V{{ translationSnap.revisionNo ?? '?' }}）</strong>
            <span v-if="translationSnap.source" class="muted mono">
              {{ translationSnap.source.name }} · {{ formatFileSize(translationSnap.source.size) }}
            </span>
          </div>
          <FilePreviewPane
            v-if="translationSnap.source"
            :src="
              getFileContentUrl(translationSnap.source.id, {
                revisionId: approval.revisionId ?? undefined,
                purpose: 'READ',
              })
            "
            :mime="translationSnap.source.mime"
            :file-name="translationSnap.source.name"
            :previewable="translationSnap.source.previewable"
          />
          <div v-else class="empty-hint">源稿文件不可用。</div>
        </div>

        <div class="compare-col">
          <div class="col-head">
            <strong>
              待校译本（{{ formatLanguageLabel(translationSnap.language) }} #{{
                translationSnap.number ?? 1
              }}）
            </strong>
            <span v-if="translationSnap.reading" class="muted mono">
              {{ translationSnap.reading.name }} ·
              {{ formatFileSize(translationSnap.reading.size) }}
            </span>
          </div>
          <FilePreviewPane
            v-if="translationSnap.reading"
            :src="
              getFileContentUrl(translationSnap.reading.id, {
                revisionId: approval.revisionId ?? undefined,
                purpose: 'TRANSLATION',
              })
            "
            :mime="translationSnap.reading.mime"
            :file-name="translationSnap.reading.name"
            :previewable="translationSnap.reading.previewable"
          />
          <div v-else class="empty-hint">待校译本文件不可用。</div>
        </div>
      </section>
    </template>

    <!-- 3. BATCH / SUPPLEMENT 分发与增量补发审批 -->
    <template v-else-if="batchSnap">
      <section class="summary-card">
        <div class="summary-head">
          <div class="head-left">
            <strong>{{ batchSnap.assetTitle || approval.title }}</strong>
            <StatusBadge
              v-if="batchSnap.revisionNo"
              :label="`源版 V${batchSnap.revisionNo}`"
              tone="info"
              :show-icon="false"
            />
            <span v-if="batchSnap.previewId" class="mono muted"
              >预览快照 #{{ batchSnap.previewId }}</span
            >
          </div>
        </div>

        <div v-if="batchSnap.rules" class="kv-grid">
          <div class="kv-item">
            <span class="kv-k">交付方式</span>
            <span class="kv-v">
              {{
                batchSnap.rules.required
                  ? `必读签收（获发后 ${batchSnap.rules.hours} 小时）`
                  : '普通通知（无需签收）'
              }}
            </span>
          </div>
          <div class="kv-item">
            <span class="kv-k">下载权限</span>
            <span class="kv-v">{{
              batchSnap.rules.allowDownload ? '允许下载阅读件' : '仅在线受控查看'
            }}</span>
          </div>
          <div class="kv-item">
            <span class="kv-k">缺口策略</span>
            <span class="kv-v">{{
              batchSnap.rules.partial ? '允许缺译时部分先发' : '整批等待（缺译不启动）'
            }}</span>
          </div>
          <div class="kv-item">
            <span class="kv-k">生效计划</span>
            <span class="kv-v mono">
              {{
                batchSnap.rules.startsAt
                  ? formatDateTime(batchSnap.rules.startsAt, user?.timezone)
                  : '批准后立即执行'
              }}
            </span>
          </div>
          <div v-if="batchSnap.rules.repeat" class="kv-item full repeat-highlight">
            <span class="kv-k">重复签收</span>
            <span class="kv-v">
              已启用“对持有相同有效文件者重新要求签收” · 理由：{{
                batchSnap.rules.repeatReason || '未填'
              }}
            </span>
          </div>
        </div>
      </section>

      <section v-if="batchSnap.stats" class="stats-strip">
        <MetricCard label="候选人数" :value="batchSnap.stats.candidates" />
        <MetricCard label="原始应发项数" :value="batchSnap.stats.original" tone="info" />
        <MetricCard label="本次可发项数" :value="batchSnap.stats.ready" tone="success" />
        <MetricCard
          label="缺译暂缓项数"
          :value="batchSnap.stats.held"
          :tone="batchSnap.stats.held > 0 ? 'warning' : 'neutral'"
        />
        <MetricCard label="保留旧版项数" :value="batchSnap.stats.kept" />
        <MetricCard label="排除项数" :value="batchSnap.stats.excluded" />
      </section>
      <div v-if="batchSnap.personStats" class="muted">
        本次可发
        {{ formatBatchImpact(batchSnap, 'ready') }}。人数按主状态归类，同一人的不同机型分项记录。
      </div>

      <div v-if="batchSnap.stats && batchSnap.stats.held > 0" class="gap-alert" role="status">
        <AlertTriangle :size="16" />
        <span>
          缺译暂缓 <strong>{{ formatBatchImpact(batchSnap, 'held') }}</strong>，计入原始应发。
          系统不会自动改用其他语言或延长旧版，请在批准前确认影响。
        </span>
      </div>

      <section v-if="batchSnap.rows && batchSnap.rows.length > 0" class="rows-block">
        <div class="rows-bar">
          <strong class="rows-title"
            >冻结人员影响明细（{{ filteredBatchRows.length }} /
            {{ batchSnap.rows.length }}）</strong
          >
          <div class="chip-row">
            <button
              v-for="f in [
                { k: 'ALL', l: '全部' },
                { k: 'READY', l: '可发' },
                { k: 'HELD', l: '缺译暂缓' },
                { k: 'KEEP', l: '保留旧版' },
                { k: 'EXCLUDE', l: '排除' },
                { k: 'BLOCK', l: '阻塞' },
              ]"
              :key="f.k"
              type="button"
              class="chip-btn"
              :class="{ 'is-active': batchRowFilter === f.k }"
              @click="batchRowFilter = f.k as 'ALL' | PreviewResult"
            >
              {{ f.l }}
            </button>
          </div>
        </div>

        <div class="table-scroll">
          <table class="mini-table">
            <thead>
              <tr>
                <th>员工与部门岗位</th>
                <th>设备与语种</th>
                <th>现版 → 目标</th>
                <th>结论</th>
                <th>命中来源与原因</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="r in filteredBatchRows" :key="`${r.memberId}-${r.device}-${r.id}`">
                <td>
                  <strong>{{ r.name }}</strong>
                  <span class="mono muted" style="margin-left: 5px">{{ r.employeeNo }}</span>
                  <div class="sub-line">{{ r.department }} · {{ r.job }}</div>
                </td>
                <td>
                  <div>{{ r.device || '通用' }}</div>
                  <div class="sub-line">{{ formatLanguageLabel(r.language) }}</div>
                </td>
                <td>
                  <div class="sub-line">现：{{ r.previous || '无' }}</div>
                  <div>目：{{ r.target || '—' }}</div>
                </td>
                <td>
                  <StatusBadge
                    :label="formatStatusBadge(r.result).label"
                    :tone="formatStatusBadge(r.result).tone"
                  />
                </td>
                <td>
                  <div>{{ r.reason }}</div>
                  <div class="sub-line">{{ r.source }}</div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>
    </template>

    <div v-else class="empty-hint">该审批轮次未包含可展示的快照明细。</div>
  </div>
</template>

<style scoped>
.snap-root {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.summary-card {
  padding: 14px 16px;
  background: var(--bg-sidebar);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
}

.summary-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.head-left {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.accent-icon {
  color: var(--accent);
}

.kv-grid {
  margin-top: 12px;
  padding-top: 10px;
  border-top: 1px solid var(--border-subtle);
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
  font-size: 13px;
}

.kv-item {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.kv-item.full {
  grid-column: 1 / -1;
}

.kv-k {
  font-size: 11.5px;
  color: var(--ink-muted);
}

.kv-v {
  color: var(--ink-primary);
}

.repeat-highlight {
  padding: 8px 10px;
  border-radius: var(--radius-sm);
  background: var(--tone-warning-bg);
  border: 1px solid var(--tone-warning-border);
}

.note-strip {
  margin-top: 10px;
  padding: 8px 10px;
  border-radius: var(--radius-sm);
  background: var(--bg-surface);
  border: 1px solid var(--border-subtle);
  font-size: 13px;
}

.preview-bar {
  margin-bottom: 10px;
}

.tab-pills {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}

.pill-btn {
  padding: 6px 12px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--border-default);
  background: var(--bg-surface);
  font-size: 12.5px;
  font-weight: 500;
}

.pill-btn.is-active {
  background: var(--accent-soft);
  border-color: var(--accent-border);
  color: var(--accent);
  font-weight: 600;
}

.layout-switch {
  display: flex;
  gap: 4px;
}

.is-selected {
  background: var(--accent-soft);
  color: var(--accent);
}

.compare-grid {
  display: grid;
  gap: 14px;
}

.compare-grid.layout-side {
  grid-template-columns: repeat(2, minmax(0, 1fr));
}

.compare-grid.layout-stack {
  grid-template-columns: 1fr;
}

.compare-col {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.col-head {
  display: flex;
  flex-direction: column;
  gap: 2px;
  font-size: 13px;
}

.stats-strip {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(120px, 1fr));
  gap: 10px;
}

.gap-alert {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 10px 12px;
  border-radius: var(--radius-sm);
  background: var(--tone-warning-bg);
  border: 1px solid var(--tone-warning-border);
  color: var(--tone-warning-fg);
  font-size: 13px;
}

.rows-block {
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  overflow: hidden;
  background: var(--bg-surface);
}

.rows-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 10px 14px;
  background: var(--bg-subtle);
  border-bottom: 1px solid var(--border-subtle);
  flex-wrap: wrap;
}

.rows-title {
  font-size: 13px;
}

.chip-row {
  display: flex;
  gap: 5px;
  flex-wrap: wrap;
}

.chip-btn {
  padding: 3px 9px;
  border-radius: var(--radius-pill);
  border: 1px solid var(--border-default);
  background: var(--bg-surface);
  font-size: 12px;
  color: var(--ink-secondary);
}

.chip-btn.is-active {
  background: var(--accent-soft);
  border-color: var(--accent-border);
  color: var(--accent);
  font-weight: 600;
}

.table-scroll {
  overflow-x: auto;
}

.mini-table {
  width: 100%;
  border-collapse: collapse;
  min-width: 680px;
  font-size: 12.5px;
}

.mini-table th {
  text-align: left;
  padding: 8px 12px;
  font-size: 11.5px;
  color: var(--ink-muted);
  background: var(--bg-sidebar);
  border-bottom: 1px solid var(--border-subtle);
}

.mini-table td {
  padding: 9px 12px;
  border-bottom: 1px solid var(--border-subtle);
  vertical-align: top;
}

.muted,
.sub-line {
  font-size: 12px;
  color: var(--ink-muted);
}

.empty-hint {
  padding: 18px;
  text-align: center;
  font-size: 13px;
  color: var(--ink-muted);
  border: 1px dashed var(--border-default);
  border-radius: var(--radius-sm);
}

@media (max-width: 900px) {
  .compare-grid.layout-side,
  .kv-grid {
    grid-template-columns: 1fr;
  }
}
</style>
