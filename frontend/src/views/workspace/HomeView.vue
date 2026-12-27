<script setup lang="ts">
import { computed, onMounted } from 'vue';
import {
  ArrowRight,
  Bell,
  BookOpen,
  CalendarClock,
  CheckCheck,
  ChevronRight,
  CircleAlert,
  ClipboardCheck,
  Clock3,
  FileText,
  Files,
  Languages,
  ListChecks,
  Plus,
  RefreshCw,
  UserRoundCheck,
  Users,
} from 'lucide-vue-next';
import { fetchHomeDashboard } from '@/api/home';
import ErrorBanner from '@/components/common/ErrorBanner.vue';
import PageHeader from '@/components/common/PageHeader.vue';
import StatusBadge from '@/components/common/StatusBadge.vue';
import { useAsyncState } from '@/composables/useAsyncState';
import { hasPermission as can, hasAnyPermission, useAuth } from '@/stores/auth';
import type { HomeDashboard, BatchItem } from '@/types/domain';
import {
  formatDateTime,
  formatLanguageLabel,
  formatServerPercent,
  formatStatusBadge,
  formatTaskType,
} from '@/utils/format';

const { user } = useAuth();
const { data, phase, error, execute } = useAsyncState<HomeDashboard>();
const library = computed(() => hasAnyPermission(['assets', 'author', 'review', 'distribute']));
const batches = computed(() => hasAnyPermission(['distribute', 'track']));
const primary = computed(() => {
  if (can('distribute')) return { to: '/distribution/batches/new', label: '新建批次', icon: Plus };
  if (hasAnyPermission(['review', 'approve', 'proofread']))
    return { to: '/approvals', label: '处理审批', icon: ClipboardCheck };
  if (can('org')) return { to: '/org/members', label: '管理成员', icon: Users };
  if (can('translate')) return { to: '/translations', label: '查看翻译任务', icon: Languages };
  if (library.value) return { to: '/assets', label: '进入资产库', icon: Files };
  return { to: '/inbox', label: '进入收件箱', icon: ArrowRight };
});
const metrics = computed(() => {
  const s = data.value?.stats;
  if (!s) return [];
  return [
    { label: '在岗成员', value: s.memberCount, icon: Users, to: '/org/members', show: can('org') },
    {
      label: '待激活账号',
      value: s.pendingCount,
      icon: UserRoundCheck,
      to: '/org/members?status=PENDING',
      show: can('org'),
    },
    {
      label: '变动待复核',
      value: s.changeCount,
      icon: ListChecks,
      to: '/distribution/changes',
      show: can('org'),
    },
    {
      label: '待我审批',
      value: s.approvalCount,
      icon: ClipboardCheck,
      to: '/approvals',
      show: hasAnyPermission(['review', 'approve', 'proofread']),
    },
    {
      label: '在管资产',
      value: s.assetCount,
      icon: Files,
      to: '/assets',
      show: library.value && (s.assetCount > 0 || can('author')),
    },
    {
      label: '翻译与校对',
      value: s.translationCount,
      icon: Languages,
      to: '/translations',
      show: hasAnyPermission(['translate', 'proofread', 'author']),
    },
    {
      label: '待处理异常',
      value: s.issueCount,
      icon: CircleAlert,
      to: '/distribution/issues',
      show: hasAnyPermission(['track', 'author']),
    },
    {
      label: '可读资料',
      value: s.materialCount,
      icon: BookOpen,
      to: '/my/assets',
      show: (!can('org') && !library.value) || Boolean(s.materialCount),
    },
    {
      label: '待我签收',
      value: s.signCount,
      icon: CheckCheck,
      to: '/inbox?tab=pending',
      show: true,
    },
    { label: '未读消息', value: s.unreadCount, icon: Bell, to: '/tasks?tab=messages', show: true },
  ].filter((item) => item.show && item.value !== undefined);
});
const showWork = computed(() => Boolean(library.value && data.value?.recent.length));
const showPersonal = computed(
  () =>
    Boolean(data.value?.materials?.length || data.value?.gaps?.length) ||
    (!showWork.value && !batches.value && !can('org') && !can('translate')),
);
const hasSide = computed(() => showWork.value || showPersonal.value);
const employee = computed(
  () => !library.value && !batches.value && !can('org') && !can('translate'),
);
function plan(batch: BatchItem) {
  return ['DRAFT', 'REVIEW', 'RESCHEDULE', 'SCHEDULED'].includes(batch.status);
}
function batchBadge(batch: BatchItem) {
  return formatStatusBadge(batch.followup === 'OPEN' ? batch.status : batch.followup);
}
function time(iso?: string | null) {
  return formatDateTime(iso, user.value?.timezone).slice(5);
}
function load() {
  return execute((signal) => fetchHomeDashboard(signal));
}
onMounted(load);
</script>

<template>
  <div class="home-page">
    <PageHeader
      :title="'你好，' + (user?.name || '同事')"
      :subtitle="[user?.tenantName, user?.department].filter(Boolean).join(' · ')"
      code="A01-03"
    >
      <template #actions>
        <button
          class="btn btn-secondary"
          title="刷新工作台"
          aria-label="刷新工作台"
          :disabled="phase === 'loading'"
          @click="load"
        >
          <RefreshCw :size="15" />
        </button>
        <RouterLink :to="primary.to" class="btn btn-primary"
          ><component :is="primary.icon" :size="16" />{{ primary.label }}</RouterLink
        >
      </template>
    </PageHeader>

    <ErrorBanner v-if="phase === 'error' && error" v-bind="error" @retry="load" />
    <div v-else-if="!data" role="status" aria-label="正在加载工作台" class="loader">
      <div class="skeleton-bar" style="height: 86px" />
      <div class="skeleton-bar" style="height: 230px" />
    </div>
    <div v-else class="workspace" :aria-busy="phase === 'loading'">
      <nav
        class="surface-card totals"
        aria-label="工作概览"
        :style="{ '--columns': metrics.length }"
      >
        <RouterLink v-for="m in metrics" :key="m.to" :to="m.to" class="total">
          <span><component :is="m.icon" :size="16" aria-hidden="true" />{{ m.label }}</span>
          <strong class="tabular-nums">{{ m.value }}</strong>
        </RouterLink>
      </nav>
      <div class="desk" :class="{ 'has-side': hasSide }">
        <section class="surface-card panel tasks" v-if="data.tasks.length || !employee">
          <div class="panel-head">
            <h2>
              我的待办 <span class="total-count">{{ data.taskCount ?? data.tasks.length }}</span>
            </h2>
            <RouterLink to="/tasks">全部待办<ChevronRight :size="14" /></RouterLink>
          </div>
          <RouterLink
            v-for="task in data.tasks.slice(0, 4)"
            :key="task.id"
            :to="task.path || '/tasks'"
            class="entry"
          >
            <StatusBadge
              :label="formatTaskType(task.type)"
              :tone="['ISSUE', 'COMMENT'].includes(task.type) ? 'warning' : 'info'"
              :show-icon="false"
            />
            <div class="content">
              <strong>{{ task.title }}</strong>
              <small>{{ task.detail }}</small>
              <small v-if="task.dueAt" class="time"
                ><Clock3 :size="13" /> 截止 {{ formatDateTime(task.dueAt, user?.timezone) }}</small
              >
            </div>
            <ChevronRight class="arrow" :size="16" />
          </RouterLink>
          <p class="quiet" v-if="!data.tasks.length">
            <CheckCheck :size="19" />当前没有待处理的工作
          </p>
        </section>
        <section class="surface-card panel" v-if="showWork">
          <div class="panel-head">
            <h2>近期资产</h2>
            <RouterLink to="/assets">资产库<ChevronRight :size="14" /></RouterLink>
          </div>
          <RouterLink
            v-for="asset in data.recent.slice(0, 4)"
            :key="asset.id"
            :to="'/assets/' + asset.id"
            class="entry compact"
          >
            <FileText :size="17" class="paper" />
            <span class="mono">{{ asset.code }}</span>
            <strong class="content">{{ asset.title }}</strong>
            <StatusBadge
              v-if="asset.revisionStatus"
              :label="
                (asset.revisionNo ? 'V' + asset.revisionNo + ' ' : '') +
                formatStatusBadge(asset.revisionStatus).label
              "
              :tone="formatStatusBadge(asset.revisionStatus).tone"
              :show-icon="false"
            />
          </RouterLink>
        </section>
        <section
          v-if="showPersonal"
          class="surface-card panel"
          :class="{ wide: showWork || (!data.tasks.length && employee) }"
        >
          <div class="panel-head">
            <h2>我的资料</h2>
            <RouterLink to="/my/assets">全部资料<ChevronRight :size="14" /></RouterLink>
          </div>
          <div class="gap entry" v-for="gap in data.gaps" :key="gap.id">
            <CalendarClock :size="18" />
            <div class="content">
              <strong>{{ gap.title }} · {{ formatLanguageLabel(gap.language) }}版暂缺</strong>
              <small>{{ gap.device }} · {{ gap.reason }} · 联系人 {{ gap.contact }}</small>
            </div>
          </div>
          <RouterLink
            class="entry"
            v-for="item in data.materials"
            :key="item.id"
            :to="'/inbox/' + item.id + '/read'"
          >
            <BookOpen :size="20" class="paper" />
            <div class="content">
              <strong>{{ item.title }}</strong>
              <small
                >{{ item.device }} · V{{ item.revisionNo }} ·
                {{ formatLanguageLabel(item.language) }}</small
              >
            </div>
            <StatusBadge
              v-if="item.required"
              :label="item.signedAt ? '已签收' : '待签收'"
              :tone="item.signedAt ? 'success' : 'warning'"
              :show-icon="false"
            />
            <ChevronRight class="arrow" :size="16" />
          </RouterLink>
          <p v-if="!data.materials?.length && !data.gaps?.length" class="quiet">
            收到资料后，可在这里打开阅读。
          </p>
        </section>
      </div>

      <section class="surface-card panel" v-if="batches">
        <div class="panel-head">
          <h2>分发进展</h2>
          <RouterLink to="/distribution/batches">全部批次<ChevronRight :size="14" /></RouterLink>
        </div>
        <RouterLink
          v-for="b in data.batches"
          :key="b.id"
          :to="'/distribution/batches/' + b.id"
          class="entry batch"
        >
          <div class="content">
            <strong
              ><span class="mono">{{ b.code }}</span> {{ b.title }}</strong
            >
            <small>{{ b.assetTitle }} · V{{ b.revisionNo }}</small>
          </div>
          <StatusBadge :label="batchBadge(b).label" :tone="batchBadge(b).tone" :show-icon="false" />
          <div class="progress tabular-nums">
            <template v-if="plan(b)">
              <span v-if="!b.stats.candidates">待生成预览</span>
              <template v-else>
                <span>应发 {{ b.stats.original }} 项</span>
                <strong>可发 {{ b.stats.ready }}</strong>
                <span class="hold" v-if="b.stats.held">暂缓 {{ b.stats.held }}</span>
                <span class="hold" v-if="b.stats.blocked">待核查 {{ b.stats.blocked }}</span>
              </template>
            </template>
            <template v-else>
              <span>已发 {{ b.stats.delivered }} / {{ b.stats.current }} 项</span>
              <span v-if="b.required">已签 {{ b.stats.signed }}</span>
              <span class="rate" v-if="b.stats.coverage != null">
                <progress max="100" :value="b.stats.coverage" aria-label="发放覆盖率" />{{
                  formatServerPercent(b.stats.coverage)
                }}
              </span>
            </template>
          </div>
          <ChevronRight :size="16" class="arrow" />
        </RouterLink>
        <p class="quiet" v-if="!data.batches.length">暂无分发批次</p>
      </section>
      <section v-if="data.activity.length" class="surface-card panel activity">
        <div class="panel-head">
          <h2>我的操作记录</h2>
          <RouterLink v-if="can('audit')" to="/admin/audit"
            >审计日志<ChevronRight :size="14"
          /></RouterLink>
        </div>
        <div v-for="ev in data.activity.slice(0, 5)" :key="ev.id" class="entry compact">
          <time :datetime="ev.createdAt">{{ time(ev.createdAt) }}</time>
          <strong>{{ ev.action }}</strong>
          <span class="content">{{ ev.detail }}</span>
        </div>
      </section>
    </div>
  </div>
</template>

<style scoped>
.workspace,
.loader,
.desk {
  display: grid;
  gap: 16px;
  grid-template-columns: minmax(0, 1fr);
}
.desk.has-side {
  grid-template-columns: repeat(2, minmax(0, 1fr));
}
.desk:empty {
  display: none;
}
.wide {
  grid-column: 1/-1;
}
.totals {
  display: grid;
  grid-template-columns: repeat(var(--columns), minmax(0, 1fr));
  overflow: hidden;
}
.total {
  position: relative;
  display: grid;
  gap: 4px;
  align-content: center;
  color: var(--ink-primary);
  padding: 14px 20px;
}
.total + .total::before {
  content: '';
  position: absolute;
  inset: 18px auto 18px 0;
  width: 1px;
  background: var(--border-subtle);
}
.total span,
.panel-head a,
.time,
.quiet,
.rate,
.progress {
  display: flex;
  align-items: center;
  gap: 8px;
}
.total span {
  font-size: 13px;
  color: var(--ink-secondary);
}
.total svg,
.paper,
.progress strong {
  color: var(--accent);
}
.total strong {
  font-size: 26px;
  line-height: 1.2;
  font-weight: 650;
}
.total:hover,
.entry[href]:hover {
  background: var(--accent-softer);
}
.panel {
  min-width: 0;
  overflow: hidden;
}
.panel-head,
.entry {
  display: flex;
  gap: 12px;
  align-items: center;
  padding: 13px 18px;
}
.panel-head {
  justify-content: space-between;
  min-height: 50px;
}
.panel-head a {
  font-size: 13px;
  gap: 2px;
}
h2 {
  margin: 0;
  font-size: 16px;
  line-height: 1.45;
  font-weight: 650;
}
.total-count {
  color: var(--ink-muted);
  font-weight: 500;
  font-size: 14px;
  margin-left: 3px;
}
.entry {
  color: var(--ink-primary);
  border-top: 1px solid var(--border-subtle);
  font-size: 14px;
}
.entry strong {
  font-weight: 600;
  overflow-wrap: anywhere;
}
.entry > :not(.content) {
  flex-shrink: 0;
}
.entry.compact {
  padding-block: 11px;
  gap: 9px;
}
.content {
  min-width: 0;
  flex: auto;
  overflow-wrap: anywhere;
}
.content small {
  display: block;
  color: var(--ink-muted);
  font-size: 12.5px;
  margin-top: 3px;
}
.content .time {
  display: flex;
  color: var(--tone-warning-fg);
}
.arrow,
.mono,
time,
.activity span {
  color: var(--ink-muted);
}
.mono,
time,
.activity .entry {
  font-size: 12.5px;
}
.mono {
  margin-right: 3px;
}
.quiet {
  justify-content: center;
  padding: 28px 12px;
  margin: 0;
  color: var(--ink-muted);
  font-size: 14px;
  border-top: 1px solid var(--border-subtle);
}
.gap {
  background: var(--tone-warning-bg);
}
.hold,
.gap svg {
  color: var(--tone-warning-fg);
}
.batch {
  gap: 20px;
}
.progress {
  font-size: 13px;
  color: var(--ink-secondary);
  flex-wrap: wrap;
  gap: 16px;
  width: clamp(300px, 36%, 430px);
}
progress {
  height: 6px;
  width: 74px;
  accent-color: var(--tone-success-fg);
  border: 0;
  border-radius: 6px;
  overflow: hidden;
}
progress::-webkit-progress-bar {
  background: var(--border-subtle);
}
progress::-webkit-progress-value {
  background: var(--tone-success-fg);
}
@media (max-width: 1100px) {
  .total {
    padding-inline: 12px;
  }
  .totals {
    grid-template-columns: repeat(auto-fit, minmax(126px, 1fr));
  }
  .desk.has-side {
    grid-template-columns: minmax(0, 1fr);
  }
}
@media (max-width: 760px) {
  .workspace,
  .desk {
    gap: 12px;
  }
  .panel-head,
  .entry {
    padding: 13px;
  }
  .totals {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .totals:has(> :last-child:nth-child(3)) {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
  .total {
    padding: 12px;
    gap: 5px;
  }
  .total span {
    gap: 4px;
  }
  .total strong {
    font-size: 23px;
  }
  .entry {
    gap: 9px;
  }
  .entry.compact {
    flex-wrap: wrap;
  }
  .compact .mono {
    display: none;
  }
  .batch {
    flex-wrap: wrap;
  }
  .progress {
    width: 100%;
    gap: 10px;
  }
  .batch .arrow {
    display: none;
  }
  .activity .content {
    flex-basis: 100%;
  }
  .activity time {
    order: 2;
    margin-left: auto;
  }
  .activity span {
    order: 3;
  }
  .home-page :deep(.page-header) {
    gap: 10px;
    align-items: center;
  }
  .home-page :deep(.page-actions) {
    gap: 6px;
  }
  .home-page :deep(.page-title) {
    font-size: 21px;
  }
  .home-page :deep(.page-subtitle) {
    font-size: 12px;
  }
  .home-page :deep(.btn) {
    min-height: 38px;
    padding-inline: 10px;
  }
}
</style>
