<script setup lang="ts">
import { computed } from 'vue';
import type { BadgeTone, BatchStats, BatchStatus } from '@/types/domain';
import { formatServerPercent } from '@/utils/format';

export type BatchMetricFilter =
  | 'ALL'
  | 'READY'
  | 'HELD'
  | 'KEEP'
  | 'EXCLUDE'
  | 'BLOCK'
  | 'REMIND'
  | 'UNSIGNED'
  | 'FAILED'
  | 'RECALLED'
  | 'SIGNED'
  | 'DELIVERED';

interface MetricTile {
  key: string;
  label: string;
  value: string | number;
  sub: string;
  tone: BadgeTone;
  filter?: BatchMetricFilter;
}

const props = defineProps<{
  status: BatchStatus;
  stats: BatchStats;
  partial: boolean;
  activeFilter: string;
}>();

const emit = defineEmits<{
  select: [filter: BatchMetricFilter];
}>();

const isPreExecution = computed(() =>
  ['DRAFT', 'RESCHEDULE', 'REVIEW', 'SCHEDULED', 'DISCARDED'].includes(props.status),
);

const tiles = computed<MetricTile[]>(() => {
  const s = props.stats;

  // 草稿 / 待审批 / 待生效：聚焦候选、可发、缺译、保留、排除与阻塞，不展示无意义的 0% 进度
  if (isPreExecution.value) {
    return [
      {
        key: 'candidates',
        label: '候选 / 应发',
        value: `${s.candidates} / ${s.original}`,
        sub:
          s.current !== s.original
            ? `当前应发 ${s.current}`
            : s.unit === 'people'
              ? '按成员去重'
              : '候选人数 / 应发项数',
        tone: 'neutral',
        filter: 'ALL',
      },
      {
        key: 'ready',
        label: '本次可发',
        value: s.ready,
        sub: s.readyReplacing ? `含换版替换 ${s.readyReplacing}` : '语种文件已就绪',
        tone: s.ready > 0 ? 'success' : 'neutral',
        filter: 'READY',
      },
      {
        key: 'held',
        label: '缺译暂缓',
        value: s.held,
        sub: s.held > 0 ? (props.partial ? '先发其余，待补发' : '整批等待缺口') : '无缺译缺口',
        tone: s.held > 0 ? 'warning' : 'neutral',
        filter: 'HELD',
      },
      {
        key: 'kept',
        label: '保留旧版',
        value: s.kept,
        sub: '不在本次替换范围',
        tone: 'neutral',
        filter: 'KEEP',
      },
      {
        key: 'excluded',
        label: '规则排除',
        value: s.excluded,
        sub: '排除/离职/条件不符',
        tone: 'neutral',
        filter: 'EXCLUDE',
      },
      {
        key: 'blocked',
        label: '阻塞待核查',
        value: s.blocked,
        sub: s.blocked > 0 ? '需处理后方可送审' : '无阻塞项',
        tone: s.blocked > 0 ? 'danger' : 'neutral',
        filter: 'BLOCK',
      },
    ];
  }

  // 执行中 / 部分完成 / 发放完成 / 已终止：准确保留三率与进度
  const reqSent = s.requiredSent ?? s.delivered;
  const reqCur = s.requiredCurrent ?? s.current;
  const unsigned = s.unsigned ?? s.toRemind;
  const noticeFailed = s.noticeFailed ?? 0;
  const inactiveOther = (s.expired ?? 0) + (s.replaced ?? 0);

  return [
    {
      key: 'delivered',
      label: '已发 / 当前应发',
      value: `${s.delivered} / ${s.current}`,
      sub: `原始 ${s.original} · 暂缓 ${s.held}${s.cancelled > 0 ? ` · 取消 ${s.cancelled}` : ''}`,
      tone: 'neutral',
      filter: 'ALL',
    },
    {
      key: 'coverage',
      label: '发放覆盖率',
      value: formatServerPercent(s.coverage),
      sub: `有效 ${s.active ?? s.delivered} · 待发 ${s.pending ?? 0}`,
      tone: 'info',
      filter: 'DELIVERED',
    },
    {
      key: 'signRate',
      label: '已发签收率',
      value: formatServerPercent(s.signRate),
      sub: `已签 ${s.signed} / 应签 ${reqSent}`,
      tone: 'success',
      filter: 'SIGNED',
    },
    {
      key: 'completion',
      label: '全体应签完成率',
      value: formatServerPercent(s.completion),
      sub: `已发未签 ${unsigned} · 全体应签 ${reqCur}`,
      tone: 'info',
      filter: 'UNSIGNED',
    },
    {
      key: 'remind',
      label: '应催签 / 逾期',
      value: `${s.toRemind} / ${s.overdue}`,
      sub: `打开未签 ${s.openedUnsigned ?? '—'} · 可催 ${s.remindNow ?? '—'}`,
      tone: s.overdue > 0 ? 'warning' : 'neutral',
      filter: 'REMIND',
    },
    {
      key: 'issues',
      label: '失败 / 已撤回',
      value: `${s.failed} / ${s.recalled}`,
      sub: `通知失败 ${noticeFailed} · 到期或替代 ${inactiveOther}`,
      tone: s.failed > 0 || noticeFailed > 0 ? 'danger' : 'neutral',
      filter: s.failed ? 'FAILED' : 'RECALLED',
    },
  ];
});

function handleTileClick(tile: MetricTile): void {
  if (!tile.filter) return;
  if (tile.filter === 'ALL') {
    emit('select', 'ALL');
    return;
  }
  emit('select', props.activeFilter === tile.filter ? 'ALL' : tile.filter);
}
</script>

<template>
  <section class="metrics-strip" aria-label="批次核心指标">
    <button
      v-for="tile in tiles"
      :key="tile.key"
      type="button"
      class="tile-card"
      :class="[`tone-${tile.tone}`, { 'is-active': tile.filter && activeFilter === tile.filter }]"
      @click="handleTileClick(tile)"
    >
      <div class="tile-label">{{ tile.label }}</div>
      <div class="tile-value tabular-nums">{{ tile.value }}</div>
      <div class="tile-sub tabular-nums">{{ tile.sub }}</div>
    </button>
  </section>
</template>

<style scoped>
.metrics-strip {
  display: grid;
  grid-template-columns: repeat(6, minmax(0, 1fr));
  gap: 10px;
  margin-bottom: 12px;
}

.tile-card {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  text-align: left;
  min-width: 0;
  padding: 11px 13px;
  background: var(--bg-surface);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  box-shadow: var(--shadow-xs);
  transition:
    border-color 0.14s ease,
    box-shadow 0.14s ease,
    background-color 0.14s ease;
}

.tile-card:hover {
  border-color: var(--accent-border);
  box-shadow: var(--shadow-sm);
}

.tile-card.is-active {
  border-color: var(--accent);
  background: var(--accent-softer);
}

.tile-label {
  font-size: 12px;
  font-weight: 500;
  color: var(--ink-secondary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  max-width: 100%;
}

.tile-value {
  margin-top: 4px;
  font-size: 21px;
  font-weight: 700;
  line-height: 1.15;
  color: var(--ink-primary);
}

.tone-info .tile-value {
  color: var(--accent);
}

.tone-success .tile-value {
  color: var(--tone-success-fg);
}

.tone-warning .tile-value {
  color: var(--tone-warning-fg);
}

.tone-danger .tile-value {
  color: var(--tone-danger-fg);
}

.tone-danger {
  border-color: var(--tone-danger-border);
  background: var(--tone-danger-bg);
}

.tile-sub {
  margin-top: 4px;
  font-size: 11.5px;
  color: var(--ink-muted);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  max-width: 100%;
}

@media (max-width: 1179px) {
  .metrics-strip {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}

@media (max-width: 680px) {
  .metrics-strip {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
