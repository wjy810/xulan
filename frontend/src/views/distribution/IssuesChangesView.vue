<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import { useRouter } from 'vue-router';
import { ArrowUpRight, CheckCircle2, MapPin, RefreshCw, RotateCcw } from 'lucide-vue-next';
import { fetchChanges, fetchIssues, resolveChange } from '@/api/distribution';
import { issueTypes, issueStatuses } from '@/utils/issues';
import IssueHandlingDrawer from './IssueHandlingDrawer.vue';
import EmptyState from '@/components/common/EmptyState.vue';
import ErrorBanner from '@/components/common/ErrorBanner.vue';
import PageHeader from '@/components/common/PageHeader.vue';
import PaginationBar from '@/components/common/PaginationBar.vue';
import StatusBadge from '@/components/common/StatusBadge.vue';
import { useAsyncState } from '@/composables/useAsyncState';
import { requestConfirm } from '@/composables/useConfirm';
import { pushToast } from '@/composables/useToast';
import { hasAnyPermission, useAuth } from '@/stores/auth';
import { ensureGlobalOptions, useGlobalOptions } from '@/stores/options';
import type { PageResponse } from '@/types/api';
import type { ChangeItem, IssueItem } from '@/types/domain';
import { formatErrorMessage } from '@/utils/errors';
import { formatDateTime, formatStatusBadge } from '@/utils/format';

const props = withDefaults(
  defineProps<{
    defaultTab?: 'issues' | 'changes';
  }>(),
  {
    defaultTab: 'issues',
  },
);

const router = useRouter();
const { user } = useAuth();
const { options } = useGlobalOptions();

const canIssues = computed(() => hasAnyPermission(['author', 'track']));
const canChanges = computed(() => hasAnyPermission(['org', 'track']));
function availableTab(tab: 'issues' | 'changes') {
  if (!canIssues.value) return 'changes';
  if (!canChanges.value) return 'issues';
  return tab;
}
const activeTab = ref<'issues' | 'changes'>(availableTab(props.defaultTab));

// 异议与异常筛选
const issuePage = ref(1);
const issueSize = ref(20);
const issueQuery = ref('');
const issueStatus = ref('');
const issueType = ref('');
const issueRegion = ref('');
const issueAssignee = ref('');
const overdueOnly = ref(false);
const handlingItem = ref<IssueItem | null>(null);
const routeTicket = computed(() => {
  const raw = router.currentRoute.value.query.issue;
  if (raw === undefined) return undefined;
  return typeof raw === 'string' && /^\d+$/.test(raw) && Number.isSafeInteger(Number(raw))
    ? Number(raw)
    : 0;
});

// 人员变动复核筛选（支持按部门/区域处理）
const changePage = ref(1);
const changeSize = ref(20);
const changeQuery = ref('');
const changeDepartmentId = ref('');
const changeStatus = ref('');
const selectedChangeIds = ref<number[]>([]);
const batchResolving = ref(false);

const issuesState = useAsyncState<PageResponse<IssueItem>>((r) => r.items.length === 0);
const changesState = useAsyncState<PageResponse<ChangeItem>>((r) => r.items.length === 0);

const departments = computed(() => options.value?.departments ?? []);

const selectedDeptName = computed(() => {
  if (!changeDepartmentId.value) return '';
  return departments.value.find((d) => String(d.id) === changeDepartmentId.value)?.name ?? '';
});

const unresolvedVisibleChanges = computed<ChangeItem[]>(() =>
  (changesState.data.value?.items ?? []).filter((c) => c.status !== 'RESOLVED'),
);

const allVisibleUnresolvedSelected = computed(
  () =>
    unresolvedVisibleChanges.value.length > 0 &&
    unresolvedVisibleChanges.value.every((c) => selectedChangeIds.value.includes(c.id)),
);

const hasIssueFilter = computed(() =>
  Boolean(
    issueQuery.value.trim() ||
    issueStatus.value ||
    issueRegion.value ||
    issueType.value ||
    issueAssignee.value ||
    overdueOnly.value ||
    routeTicket.value !== undefined,
  ),
);
const hasChangeFilter = computed(() =>
  Boolean(changeQuery.value.trim() || changeDepartmentId.value || changeStatus.value),
);

function issueUpdated() {
  handlingItem.value = null;
  void loadIssues();
}

async function loadIssues(): Promise<void> {
  await issuesState.execute((signal) =>
    fetchIssues(
      {
        q: issueQuery.value.trim() || undefined,
        status: issueStatus.value || undefined,
        issueId: routeTicket.value,
        regionId: issueRegion.value ? Number(issueRegion.value) : undefined,
        type: issueType.value || undefined,
        assigneeId: issueAssignee.value ? Number(issueAssignee.value) : undefined,
        overdue: overdueOnly.value || undefined,
        page: issuePage.value,
        size: issueSize.value,
      },
      signal,
    ),
  );
}

async function loadChanges(): Promise<void> {
  selectedChangeIds.value = [];
  await changesState.execute((signal) =>
    fetchChanges(
      {
        q: changeQuery.value.trim() || undefined,
        departmentId: changeDepartmentId.value ? Number(changeDepartmentId.value) : undefined,
        status: changeStatus.value || undefined,
        page: changePage.value,
        size: changeSize.value,
      },
      signal,
    ),
  );
}

function switchTab(tab: 'issues' | 'changes'): void {
  activeTab.value = availableTab(tab);
  const targetPath = tab === 'changes' ? '/distribution/changes' : '/distribution/issues';
  if (router.currentRoute.value.path !== targetPath) {
    void router.replace(targetPath);
  }
}

function resetIssueFilters(): void {
  issueQuery.value = '';
  issueStatus.value = '';
  issueType.value = '';
  issueRegion.value = '';
  issueAssignee.value = '';
  overdueOnly.value = false;
  issuePage.value = 1;
  if (routeTicket.value !== undefined)
    void router.replace({ query: { ...router.currentRoute.value.query, issue: undefined } });
  else void loadIssues();
}
watch(routeTicket, () => {
  handlingItem.value = null;
  issuePage.value = 1;
  if (canIssues.value) void loadIssues();
});

function resetChangeFilters(): void {
  changeQuery.value = '';
  changeDepartmentId.value = '';
  changeStatus.value = '';
  changePage.value = 1;
  void loadChanges();
}

function selectDepartmentQuick(deptId: string): void {
  changeDepartmentId.value = deptId;
  changePage.value = 1;
  void loadChanges();
}

function toggleChangeSelect(id: number): void {
  if (selectedChangeIds.value.includes(id)) {
    selectedChangeIds.value = selectedChangeIds.value.filter((item) => item !== id);
  } else {
    selectedChangeIds.value = [...selectedChangeIds.value, id];
  }
}

function toggleSelectAllUnresolved(): void {
  if (allVisibleUnresolvedSelected.value) {
    selectedChangeIds.value = [];
  } else {
    selectedChangeIds.value = unresolvedVisibleChanges.value.map((c) => c.id);
  }
}

async function handleResolveChange(item: ChangeItem): Promise<void> {
  const c = await requestConfirm({
    title: `完成人员变动复核：${item.name}`,
    description: `${item.department ? `所属部门：${item.department}。` : ''}请确认已完成对应岗位/机型授权核对，若需向新员工发放资料请另建关联批次。`,
    requireReason: true,
    reasonLabel: '复核结论',
    confirmText: '确认已复核',
  });
  if (!c.confirmed) return;
  try {
    await resolveChange(item.id, c.reason);
    pushToast({ tone: 'success', title: '变动复核已完成' });
    await loadChanges();
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({ tone: 'danger', title: '复核失败', description: f.message, traceId: f.traceId });
  }
}

async function handleBatchResolveChanges(): Promise<void> {
  const targets = unresolvedVisibleChanges.value.filter((c) =>
    selectedChangeIds.value.includes(c.id),
  );
  if (targets.length === 0) return;

  const scopeDesc = selectedDeptName.value ? `（当前区/部门：${selectedDeptName.value}）` : '';
  const c = await requestConfirm({
    title: `批量完成 ${targets.length} 条人员变动复核${scopeDesc}`,
    description:
      '系统将逐条提交复核结论；此操作仅记录授权核对完成，不会自动向新入职或调岗人员发放资料。',
    requireReason: true,
    reasonLabel: '统一复核结论',
    confirmText: `确认复核（${targets.length} 条）`,
  });
  if (!c.confirmed) return;

  batchResolving.value = true;
  let succeeded = 0;
  let failed = 0;
  let lastError = '';
  try {
    for (const item of targets) {
      try {
        await resolveChange(item.id, c.reason);
        succeeded++;
      } catch (err) {
        failed++;
        lastError = formatErrorMessage(err).message;
      }
    }
    if (failed === 0) {
      pushToast({ tone: 'success', title: `已完成 ${succeeded} 条人员变动复核` });
    } else {
      pushToast({
        tone: 'warning',
        title: `成功 ${succeeded} 条，失败 ${failed} 条`,
        description: lastError,
      });
    }
    await loadChanges();
  } finally {
    batchResolving.value = false;
  }
}

watch(
  () => props.defaultTab,
  (tab) => {
    handlingItem.value = null;
    activeTab.value = availableTab(tab);
  },
);

onMounted(() => {
  void ensureGlobalOptions().catch(() => {
    /* 部门选项失败不阻断列表 */
  });
  if (canIssues.value) void loadIssues();
  if (canChanges.value) void loadChanges();
});
</script>

<template>
  <div class="queue-page">
    <PageHeader
      :title="activeTab === 'changes' ? '人员变动复核' : '异议与异常'"
      :subtitle="
        activeTab === 'changes'
          ? '核对人员变动对现有授权和后续发放的影响'
          : '核实员工反馈，记录纠错与副本处置结果'
      "
      code="B08 / B11"
    >
      <template #actions>
        <RouterLink to="/distribution/recalls" class="btn btn-secondary">
          <span>撤回与处置记录</span>
        </RouterLink>
        <RouterLink to="/distribution/expiring" class="btn btn-secondary">
          <span>到期提醒</span>
        </RouterLink>
        <button
          type="button"
          class="btn btn-secondary"
          @click="activeTab === 'issues' ? loadIssues() : loadChanges()"
        >
          <RefreshCw :size="15" />
          <span>刷新</span>
        </button>
      </template>
    </PageHeader>

    <div v-if="canIssues && canChanges" class="tab-bar" role="tablist" aria-label="队列切换">
      <button
        type="button"
        role="tab"
        :aria-selected="activeTab === 'issues'"
        class="tab-btn"
        :class="{ 'is-active': activeTab === 'issues' }"
        @click="switchTab('issues')"
      >
        异议与异常队列（{{ issuesState.data.value?.total ?? 0 }}）
      </button>
      <button
        type="button"
        role="tab"
        :aria-selected="activeTab === 'changes'"
        class="tab-btn"
        :class="{ 'is-active': activeTab === 'changes' }"
        @click="switchTab('changes')"
      >
        人员变动复核（{{ changesState.data.value?.total ?? 0 }}）
      </button>
    </div>

    <!-- 异议与异常队列 (B08) -->
    <section v-if="activeTab === 'issues'" class="surface-card table-card">
      <form
        class="filter-toolbar"
        @submit.prevent="
          issuePage = 1;
          loadIssues();
        "
      >
        <strong v-if="routeTicket !== undefined">工单 #{{ routeTicket || '无效编号' }}</strong>
        <input
          v-model="issueQuery"
          type="search"
          class="filter-input"
          placeholder="搜索标题、说明、人员或处置原因…"
          aria-label="搜索异常"
        />
        <select
          v-model="issueStatus"
          class="filter-select"
          aria-label="按异常状态筛选"
          @change="
            issuePage = 1;
            loadIssues();
          "
        >
          <option value="">全部状态</option>
          <option value="UNRESOLVED">未解决</option>
          <option v-for="(label, key) in issueStatuses" :key="key" :value="key">{{ label }}</option>
        </select>
        <select v-model="issueType" class="filter-select" aria-label="按异常类型筛选">
          <option value="">全部类型</option>
          <option v-for="(label, key) in issueTypes" :key="key" :value="key">{{ label }}</option>
        </select>
        <select v-model="issueRegion" class="filter-select" aria-label="按区域筛选">
          <option value="">全部区域</option>
          <option v-for="region in options?.regions" :key="region.id" :value="String(region.id)">
            {{ region.name }}
          </option>
        </select>
        <select v-model="issueAssignee" class="filter-select" aria-label="按处理人筛选">
          <option value="">全部处理人</option>
          <option v-if="user" :value="String(user.id)">由我处理</option>
          <option
            v-for="person in options?.people.filter((p) => p.id !== user?.id)"
            :key="person.id"
            :value="String(person.id)"
          >
            {{ person.name }} · {{ person.employeeNo }}
          </option>
        </select>
        <label
          ><input v-model="overdueOnly" type="checkbox" aria-label="仅看处理逾期" />
          仅看处理逾期</label
        >
        <button type="submit" class="btn btn-secondary btn-sm">筛选</button>
        <button
          v-if="hasIssueFilter"
          type="button"
          class="btn btn-ghost btn-sm"
          @click="resetIssueFilters"
        >
          <RotateCcw :size="14" />
          <span>重置</span>
        </button>
      </form>

      <p v-if="issuesState.phase.value === 'loading'" role="status" class="filter-toolbar">
        正在核对可见工单…
      </p>
      <ErrorBanner
        v-else-if="issuesState.phase.value === 'error' && issuesState.error.value"
        :title="issuesState.error.value.title"
        :message="issuesState.error.value.message"
        :code="issuesState.error.value.code"
        :trace-id="issuesState.error.value.traceId"
        @retry="loadIssues"
      />
      <EmptyState
        v-else-if="!issuesState.data.value || issuesState.data.value.items.length === 0"
        :title="hasIssueFilter ? '未找到匹配的异常记录' : '当前无待处理异常'"
        description="员工提交的设备不符、语种不符或内容纠错异议及其处置原因将汇集于此。"
      >
        <template v-if="hasIssueFilter" #actions>
          <button type="button" class="btn btn-secondary btn-sm" @click="resetIssueFilters">
            清空筛选
          </button>
        </template>
      </EmptyState>
      <template v-else>
        <div class="table-scroll">
          <table class="data-table">
            <thead>
              <tr>
                <th>类型与标题</th>
                <th>反馈说明</th>
                <th>提交人与部门</th>
                <th>状态</th>
                <th>处置情况与解决原因</th>
                <th>提交时间</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="item in issuesState.data.value.items" :key="item.id">
                <td>
                  <div class="title-cell">
                    <StatusBadge
                      :label="issueTypes[item.type] ?? item.type"
                      tone="warning"
                      :show-icon="false"
                    />
                    <strong>#{{ item.id }} · {{ item.title }}</strong>
                  </div>
                </td>
                <td class="detail-cell">{{ item.detail }}</td>
                <td>
                  <div>{{ item.member }}</div>
                  <div class="muted sub-line">
                    {{ [item.department, item.region].filter(Boolean).join(' · ') }}
                  </div>
                </td>
                <td>
                  <StatusBadge
                    :label="issueStatuses[item.status]"
                    :tone="formatStatusBadge(item.status).tone"
                  />
                </td>
                <td class="resolution-cell">
                  <template v-if="item.status === 'RESOLVED' || item.status === 'CLOSED'">
                    <div class="resolution-text">
                      {{ item.resolution || '已标记解决（无附加说明）' }}
                    </div>
                    <div class="muted sub-line mono">
                      <span v-if="item.resolvedBy">处理人：{{ item.resolvedBy }}</span>
                      <span v-if="item.resolvedBy && item.resolvedAt"> · </span>
                      <span v-if="item.resolvedAt">{{
                        formatDateTime(item.resolvedAt, user?.timezone)
                      }}</span>
                    </div>
                    <div v-if="item.closeReason" class="muted sub-line">
                      关闭备注 · {{ item.closedBy }} · {{ item.closeReason }}
                    </div>
                  </template>
                  <template v-else>
                    <span>{{ item.assignee || '等待受理' }}</span>
                    <div v-if="item.dueAt" :class="item.overdue ? 'field-error' : 'field-hint'">
                      {{ item.overdue ? '处理已逾期' : '处理期限' }} ·
                      {{ formatDateTime(item.dueAt, user?.timezone) }}
                    </div>
                  </template>
                </td>
                <td class="mono muted">{{ formatDateTime(item.createdAt, user?.timezone) }}</td>
                <td class="ops">
                  <RouterLink
                    v-if="item.batchId && hasAnyPermission(['track', 'distribute'])"
                    :to="`/distribution/batches/${item.batchId}`"
                    class="btn btn-ghost btn-sm"
                  >
                    看批次
                  </RouterLink>
                  <button
                    type="button"
                    class="btn btn-secondary btn-sm"
                    :aria-label="'查看和处理工单 ' + item.id"
                    @click="handlingItem = item"
                  >
                    {{
                      item.status === 'CLOSED'
                        ? '处理记录'
                        : item.status === 'RESOLVED'
                          ? '复核关闭'
                          : '查看与处理'
                    }}
                  </button>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
        <PaginationBar
          :page="issuesState.data.value.page"
          :size="issuesState.data.value.size"
          :total="issuesState.data.value.total"
          @update:page="
            issuePage = $event;
            loadIssues();
          "
          @update:size="
            issueSize = $event;
            issuePage = 1;
            loadIssues();
          "
        />
      </template>
    </section>

    <!-- 人员变动复核 (B11：按区/部门筛选与批量/逐条处置) -->
    <section v-else class="surface-card table-card">
      <div v-if="departments.length > 0" class="region-strip" aria-label="按区/部门快速切换">
        <span class="region-label">
          <MapPin :size="14" />
          <span>按区处理：</span>
        </span>
        <button
          type="button"
          class="region-chip"
          :class="{ 'is-active': changeDepartmentId === '' }"
          @click="selectDepartmentQuick('')"
        >
          全部区域
        </button>
        <button
          v-for="dept in departments"
          :key="dept.id"
          type="button"
          class="region-chip"
          :class="{ 'is-active': changeDepartmentId === String(dept.id) }"
          @click="selectDepartmentQuick(String(dept.id))"
        >
          {{ dept.name }}
        </button>
      </div>

      <form
        class="filter-toolbar"
        @submit.prevent="
          changePage = 1;
          loadChanges();
        "
      >
        <input
          v-model="changeQuery"
          type="search"
          class="filter-input"
          placeholder="搜索员工姓名、工号或变动原因…"
          aria-label="搜索人员变动"
        />
        <select
          v-model="changeDepartmentId"
          class="filter-select"
          aria-label="按部门筛选人员变动"
          @change="
            changePage = 1;
            loadChanges();
          "
        >
          <option value="">全部部门/区域</option>
          <option v-for="dept in departments" :key="dept.id" :value="String(dept.id)">
            {{ dept.name }}
          </option>
        </select>
        <select
          v-model="changeStatus"
          class="filter-select"
          aria-label="按复核状态筛选"
          @change="
            changePage = 1;
            loadChanges();
          "
        >
          <option value="">全部状态</option>
          <option value="OPEN">待复核</option>
          <option value="RESOLVED">已复核</option>
        </select>
        <button type="submit" class="btn btn-secondary btn-sm">筛选</button>
        <button
          v-if="hasChangeFilter"
          type="button"
          class="btn btn-ghost btn-sm"
          @click="resetChangeFilters"
        >
          <RotateCcw :size="14" />
          <span>重置</span>
        </button>

        <div class="toolbar-spacer" />

        <button
          v-if="selectedChangeIds.length > 0"
          type="button"
          class="btn btn-primary btn-sm"
          :disabled="batchResolving"
          @click="handleBatchResolveChanges"
        >
          <CheckCircle2 :size="14" />
          <span>
            {{ batchResolving ? '正在提交…' : `批量复核（已选 ${selectedChangeIds.length} 条）` }}
          </span>
        </button>
      </form>

      <ErrorBanner
        v-if="changesState.phase.value === 'error' && changesState.error.value"
        :title="changesState.error.value.title"
        :message="changesState.error.value.message"
        :code="changesState.error.value.code"
        :trace-id="changesState.error.value.traceId"
        @retry="loadChanges"
      />
      <EmptyState
        v-else-if="!changesState.data.value || changesState.data.value.items.length === 0"
        :title="hasChangeFilter ? '当前区域/筛选条件下无人员变动记录' : '当前无待复核人员变动'"
        description="新员工入职、调岗、语言或设备范围变化将在此生成复核清单，支持按部门/区域集中复核。"
      >
        <template v-if="hasChangeFilter" #actions>
          <button type="button" class="btn btn-secondary btn-sm" @click="resetChangeFilters">
            查看全部区域
          </button>
        </template>
      </EmptyState>
      <template v-else>
        <div class="table-scroll">
          <table class="data-table">
            <thead>
              <tr>
                <th class="check-col">
                  <input
                    type="checkbox"
                    aria-label="全选当前页待复核变动"
                    :checked="allVisibleUnresolvedSelected"
                    :disabled="unresolvedVisibleChanges.length === 0"
                    @change="toggleSelectAllUnresolved"
                  />
                </th>
                <th>员工与工号</th>
                <th>所属部门 / 区域</th>
                <th>变动原因</th>
                <th>状态</th>
                <th>复核结论</th>
                <th>发生时间</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="c in changesState.data.value.items" :key="c.id">
                <td class="check-col">
                  <input
                    type="checkbox"
                    :aria-label="`选择 ${c.name}`"
                    :checked="selectedChangeIds.includes(c.id)"
                    :disabled="c.status === 'RESOLVED'"
                    @change="toggleChangeSelect(c.id)"
                  />
                </td>
                <td>
                  <strong>{{ c.name }}</strong>
                  <span class="mono muted" style="margin-left: 6px">{{ c.employeeNo }}</span>
                </td>
                <td>{{ c.department || '—' }}</td>
                <td class="detail-cell">{{ c.reason }}</td>
                <td>
                  <StatusBadge
                    :label="formatStatusBadge(c.status).label"
                    :tone="formatStatusBadge(c.status).tone"
                  />
                </td>
                <td class="resolution-cell">
                  <template v-if="c.status === 'RESOLVED'">
                    <div class="resolution-text">{{ c.resolution || '已完成复核' }}</div>
                    <div v-if="c.resolvedAt" class="muted sub-line mono">
                      {{ formatDateTime(c.resolvedAt, user?.timezone) }}
                    </div>
                  </template>
                  <span v-else class="muted">待复核</span>
                </td>
                <td class="mono muted">{{ formatDateTime(c.createdAt, user?.timezone) }}</td>
                <td class="ops">
                  <RouterLink
                    v-if="c.status !== 'RESOLVED' && hasAnyPermission(['distribute'])"
                    to="/distribution/batches/new"
                    class="btn btn-ghost btn-sm"
                    title="如需向新入职或调岗人员发放资料，可另建关联批次"
                  >
                    <span>另建批次</span>
                    <ArrowUpRight :size="13" />
                  </RouterLink>
                  <button
                    v-if="c.status !== 'RESOLVED'"
                    type="button"
                    class="btn btn-secondary btn-sm"
                    @click="handleResolveChange(c)"
                  >
                    <CheckCircle2 :size="14" />
                    <span>完成复核</span>
                  </button>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
        <PaginationBar
          :page="changesState.data.value.page"
          :size="changesState.data.value.size"
          :total="changesState.data.value.total"
          @update:page="
            changePage = $event;
            loadChanges();
          "
          @update:size="
            changeSize = $event;
            changePage = 1;
            loadChanges();
          "
        />
      </template>
    </section>
    <IssueHandlingDrawer
      v-if="handlingItem"
      :key="handlingItem.id"
      :item="handlingItem"
      @close="handlingItem = null"
      @refresh="issueUpdated"
    />
  </div>
</template>

<style scoped>
.queue-page {
  display: flex;
  flex-direction: column;
}

.tab-bar {
  display: flex;
  gap: 8px;
  margin-bottom: 14px;
  flex-wrap: wrap;
}

.tab-btn {
  padding: 7px 14px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--border-subtle);
  background: var(--bg-surface);
  color: var(--ink-secondary);
  font-size: 13.5px;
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

.region-strip {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
  padding: 12px 16px 0;
}

.region-label {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12.5px;
  font-weight: 500;
  color: var(--ink-secondary);
  margin-right: 4px;
}

.region-chip {
  padding: 4px 10px;
  border-radius: 999px;
  border: 1px solid var(--border-subtle);
  background: var(--bg-surface);
  color: var(--ink-secondary);
  font-size: 12px;
}

.region-chip.is-active {
  background: var(--accent-soft);
  border-color: var(--accent-border);
  color: var(--accent);
  font-weight: 600;
}

.filter-toolbar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  padding: 12px 16px;
  border-bottom: 1px solid var(--border-subtle);
}

.filter-input {
  width: 240px;
  max-width: 100%;
  height: 34px;
  padding: 0 10px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--border-default);
  background: var(--bg-surface);
  color: var(--ink-primary);
  font-size: 13px;
}

.filter-select {
  height: 34px;
  padding: 0 10px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--border-default);
  background: var(--bg-surface);
  color: var(--ink-primary);
  font-size: 13px;
}

.toolbar-spacer {
  flex: 1 1 auto;
}

.table-scroll {
  overflow-x: auto;
}

.data-table {
  width: 100%;
  border-collapse: collapse;
  min-width: 820px;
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

.check-col {
  width: 36px;
  text-align: center;
}

.title-cell {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.detail-cell {
  max-width: 260px;
  color: var(--ink-secondary);
}

.resolution-cell {
  max-width: 240px;
}

.resolution-text {
  color: var(--ink-primary);
}

.sub-line {
  font-size: 12px;
  margin-top: 3px;
}

.muted {
  color: var(--ink-muted);
}

.ops {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
}
</style>
