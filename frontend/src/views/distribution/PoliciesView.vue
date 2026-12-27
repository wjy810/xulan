<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { ArrowUpRight, Ban, Copy, Edit3, GitCompare, Plus, RefreshCw } from 'lucide-vue-next';
import {
  disablePolicy,
  fetchPolicies,
  savePolicy,
  validatePolicy,
  fetchPolicyUsage,
  type PolicyUsage,
  type PolicySavePayload,
} from '@/api/distribution';
import EmptyState from '@/components/common/EmptyState.vue';
import ErrorBanner from '@/components/common/ErrorBanner.vue';
import PageHeader from '@/components/common/PageHeader.vue';
import SlideDrawer from '@/components/common/SlideDrawer.vue';
import StatusBadge from '@/components/common/StatusBadge.vue';
import { useAsyncState } from '@/composables/useAsyncState';
import { requestConfirm } from '@/composables/useConfirm';
import { pushToast } from '@/composables/useToast';
import { useAuth } from '@/stores/auth';
import { ensureGlobalOptions, useGlobalOptions } from '@/stores/options';
import type { PolicyAudience, PolicyItem } from '@/types/domain';
import { audienceOf } from '@/utils/policy';
import PolicyAudienceFields from './PolicyAudienceFields.vue';
import { formatErrorMessage } from '@/utils/errors';
import { formatDateTime, formatStatusBadge } from '@/utils/format';

const { user } = useAuth();
const { options } = useGlobalOptions();
const listState = useAsyncState<PolicyItem[]>((l) => l.length === 0);

const statusTab = ref<'all' | 'active' | 'disabled' | 'draft'>('all');
const usage = useAsyncState<PolicyUsage>();
const linked = ref<PolicyItem | null>(null);
const editingVersion = ref<number | undefined>();
const keyword = ref('');

const drawerOpen = ref(false);
const drawerMode = ref<'create' | 'upgrade' | 'copy'>('create');
const editingId = ref<number | undefined>();
const saving = ref(false);

// 版本对比抽屉
const compareOpen = ref(false);
const compareLeftId = ref<number>(0);
const compareRightId = ref<number>(0);

const form = reactive({
  name: '',
  required: true,
  allowDownload: false,
  partial: true,
  hours: 48,
  departmentId: null as number | null,
  audience: audienceOf(),
  description: '',
});

const deptMap = computed(() => {
  const m = new Map<number, string>();
  for (const d of options.value?.departments ?? []) m.set(d.id, d.name);
  return m;
});

const choiceNames = computed(() => {
  const names = new Map<number, string>();
  for (const item of [
    ...(options.value?.departments ?? []),
    ...(options.value?.jobs ?? []),
    ...(options.value?.regions ?? []),
    ...(options.value?.devices ?? []),
  ])
    names.set(item.id, item.name);
  return names;
});
const memberNames = computed(
  () =>
    new Map(
      options.value?.people.map((person) => [
        person.id,
        person.name + ' (' + person.employeeNo + ')',
      ]) ?? [],
    ),
);

function deptName(id: number | null | undefined): string {
  if (!id) return '由批次限定';
  return deptMap.value.get(id) ?? `部门 #${id}`;
}

function describe(a: PolicyAudience) {
  const names = (ids: number[], empty: string, members = false) =>
    ids.map((id) => (members ? memberNames : choiceNames).value.get(id) ?? '#' + id).join('、') ||
    empty;
  return {
    候选部门: names(
      a.departmentIds,
      !a.memberIds.length && a.regionIds.length ? '管理部门内按地区匹配' : '未选部门',
    ),
    包含下级: a.includeChildren ? '包含' : '不包含',
    指定人员: names(a.memberIds, '无', true),
    强制排除: names(a.excludeIds, '无', true),
    限定岗位: names(a.jobIds, '不限岗位'),
    限定地区: names(a.regionIds, '不限地区'),
    限定设备: names(a.deviceIds, '不限设备'),
  };
}
function summary(a: PolicyAudience) {
  const labels = describe(a);
  return [
    labels.候选部门,
    labels.包含下级 + '下级',
    labels.限定岗位,
    labels.限定地区,
    labels.限定设备,
    '指定 ' + a.memberIds.length + ' 人',
    '强制排除 ' + a.excludeIds.length + ' 人',
  ].join(' · ');
}
const audienceSummary = computed(() => summary(form.audience));
function comparison(left: PolicyItem, right: PolicyItem) {
  const a = describe(audienceOf(left));
  const b = describe(audienceOf(right));
  return (Object.keys(a) as (keyof typeof a)[]).map((label) => ({
    label,
    left: a[label],
    right: b[label],
  }));
}

const filteredPolicies = computed<PolicyItem[]>(() => {
  const all = listState.data.value ?? [];
  const q = keyword.value.trim().toLowerCase();
  return all.filter((p) => {
    if (statusTab.value === 'active' && !p.active) return false;
    if (statusTab.value === 'draft' && p.status !== 'DRAFT') return false;
    if (statusTab.value === 'disabled' && (p.active || p.status === 'DRAFT')) return false;
    if (q) {
      const hay =
        `${p.name} ${p.description ?? ''} ${deptName(p.departmentId)} ${summary(audienceOf(p))}`.toLowerCase();
      if (!hay.includes(q)) return false;
    }
    return true;
  });
});

const compareLeft = computed<PolicyItem | null>(
  () => (listState.data.value ?? []).find((p) => p.id === compareLeftId.value) ?? null,
);
const compareRight = computed<PolicyItem | null>(
  () => (listState.data.value ?? []).find((p) => p.id === compareRightId.value) ?? null,
);

const compareRows = computed(() => {
  const l = compareLeft.value;
  const r = compareRight.value;
  if (!l || !r) return [];
  const rows = [
    { label: '策略名称', left: l.name, right: r.name },
    { label: '版本号', left: `v${l.version}`, right: `v${r.version}` },
    {
      label: '启用状态',
      left: l.status === 'DRAFT' ? '草稿' : l.active ? '启用中' : '已停用',
      right: r.status === 'DRAFT' ? '草稿' : r.active ? '启用中' : '已停用',
    },
    { label: '管理部门', left: deptName(l.departmentId), right: deptName(r.departmentId) },
    ...comparison(l, r),
    {
      label: '必读与签收',
      left: l.required ? `必读签收（${l.hours} 小时）` : '普通通知',
      right: r.required ? `必读签收（${r.hours} 小时）` : '普通通知',
    },
    {
      label: '下载阅读件上限',
      left: l.allowDownload ? '允许下载' : '禁止下载',
      right: r.allowDownload ? '允许下载' : '禁止下载',
    },
    {
      label: '缺译处理上限',
      left: l.partial ? '允许部分先发' : '要求整批就绪',
      right: r.partial ? '允许部分先发' : '要求整批就绪',
    },
    { label: '策略说明', left: l.description || '—', right: r.description || '—' },
  ];
  return rows.map((row) => ({ ...row, diff: row.left !== row.right }));
});

function siblingVersions(item: PolicyItem): PolicyItem[] {
  if (!item.family) return [];
  return (listState.data.value ?? []).filter((p) => p.family === item.family);
}

async function loadPolicies(): Promise<void> {
  await listState.execute((signal) => fetchPolicies(signal));
}

function openCreate(): void {
  drawerMode.value = 'create';
  editingId.value = undefined;
  form.name = '';
  form.required = true;
  form.allowDownload = false;
  form.partial = true;
  form.hours = 48;
  form.departmentId = null;
  form.audience = audienceOf();
  form.description = '';
  drawerOpen.value = true;
}

function openUpgrade(item: PolicyItem): void {
  drawerMode.value = 'upgrade';
  editingId.value = item.id;
  editingVersion.value = item.rowVersion;
  form.name = item.name;
  form.required = item.required;
  form.allowDownload = item.allowDownload;
  form.partial = item.partial;
  form.hours = item.required ? item.hours || 48 : 48;
  form.departmentId = item.departmentId;
  form.audience = audienceOf(item);
  form.description = item.description ?? '';
  drawerOpen.value = true;
}

function openCopy(item: PolicyItem): void {
  drawerMode.value = 'copy';
  editingId.value = undefined;
  form.name = `${item.name}（副本）`;
  form.required = item.required;
  form.allowDownload = item.allowDownload;
  form.partial = item.partial;
  form.hours = item.required ? item.hours || 48 : 48;
  form.departmentId = item.departmentId;
  form.audience = audienceOf(item);
  form.description = item.description ?? '';
  drawerOpen.value = true;
}

function openCompare(target?: PolicyItem): void {
  const all = listState.data.value ?? [];
  if (all.length < 2) {
    pushToast({ tone: 'info', title: '至少需要两个策略版本才可进行差异对比' });
    return;
  }
  if (target) {
    const siblings = siblingVersions(target).sort((a, b) => b.version - a.version);
    const other =
      siblings.find((p) => p.id !== target.id) ?? all.find((p) => p.id !== target.id) ?? all[0];
    compareRightId.value = target.id;
    compareLeftId.value = other ? other.id : target.id;
  } else {
    compareRightId.value = all[0]!.id;
    compareLeftId.value = all[1]!.id;
  }
  compareOpen.value = true;
}

async function handleSave(mode: 'draft' | 'activate' | 'validate'): Promise<void> {
  if (saving.value) return;
  if (mode !== 'draft' && !form.departmentId) {
    pushToast({ tone: 'warning', title: '启用前请选择管理部门' });
    document.getElementById('pol-dept')?.focus();
    return;
  }
  const scope = form.audience;
  if (
    mode !== 'draft' &&
    !scope.departmentIds.length &&
    !scope.regionIds.length &&
    !scope.memberIds.length
  ) {
    pushToast({ tone: 'warning', title: '请选择候选部门、地区或指定人员' });
    return;
  }
  if (!form.name.trim()) {
    pushToast({ tone: 'warning', title: '请输入策略名称' });
    return;
  }
  if (form.required && (!Number.isFinite(form.hours) || form.hours < 1 || form.hours > 8760)) {
    pushToast({ tone: 'warning', title: '签收期限应在 1 至 8760 小时之间' });
    return;
  }
  saving.value = true;
  try {
    const data: PolicySavePayload = {
      draft: mode === 'draft',
      rowVersion: editingId.value ? editingVersion.value : undefined,
      name: form.name.trim(),
      required: form.required,
      allowDownload: form.allowDownload,
      partial: form.partial,
      hours: form.required ? form.hours : 0,
      departmentId: form.departmentId,
      jobId: null,
      audience: audienceOf({
        departmentId: form.departmentId,
        jobId: null,
        audience: form.audience,
      }),
      description: form.description.trim() || null,
    };
    if (mode === 'validate') {
      const result = await validatePolicy(data, editingId.value);
      pushToast({
        tone: 'success',
        title: `第 ${result.version} 版校验通过`,
        description: '尚未保存或启用。',
      });
      return;
    }
    if (mode === 'activate') {
      const before = (listState.data.value ?? []).find((p) => p.id === editingId.value);
      const checks = [
        before && !before.allowDownload && data.allowDownload ? '新增阅读件下载权' : '',
        before && before.departmentId !== data.departmentId ? '管理部门变化' : '',
        before && JSON.stringify(audienceOf(before)) !== JSON.stringify(data.audience)
          ? '候选范围或资格条件已调整，请复核可能新增的接收人'
          : '',
        before && before.required && !data.required ? '取消必读要求' : '',
      ].filter(Boolean);
      const confirm = await requestConfirm({
        title: '启用分发策略',
        description: `${data.name} · ${deptName(data.departmentId)} · ${audienceSummary.value}`,
        scopeSummary: `${data.required ? '本人签收，期限 ' + data.hours + ' 小时' : '普通通知'}，${data.allowDownload ? '允许下载阅读件' : '仅在线查看'}，${data.partial ? '允许部分发放' : '等待整批就绪'}。`,
        impactNote: [...checks, '生效后可供新批次选择，员工授权只在获批发放后产生。'].join('。'),
        danger: checks.length > 0,
        confirmText: '确认启用',
      });
      if (!confirm.confirmed || !drawerOpen.value) return;
    }
    await savePolicy(data, editingId.value);
    drawerOpen.value = false;
    pushToast({
      tone: 'success',
      title:
        mode === 'draft'
          ? '策略草稿已保存'
          : drawerMode.value === 'upgrade'
            ? '已启用新策略版本'
            : drawerMode.value === 'copy'
              ? '已复制并启用新策略模板'
              : '策略模板已创建并启用',
      description: '变更策略模板不会改写已批准的历史批次快照。',
    });
    await loadPolicies();
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({ tone: 'danger', title: '保存失败', description: f.message, traceId: f.traceId });
  } finally {
    saving.value = false;
  }
}

async function showUsage(item: PolicyItem) {
  linked.value = item;
  usage.reset();
  await usage.execute((signal) => fetchPolicyUsage(item.id, signal));
}

async function handleDisable(item: PolicyItem): Promise<void> {
  if (saving.value) return;
  saving.value = true;
  try {
    const result = await fetchPolicyUsage(item.id);
    const draft = item.status === 'DRAFT';
    const c = await requestConfirm({
      title: `${draft ? '作废草稿' : '停用策略'}“${item.name}” (v${item.version})`,
      description: draft
        ? '作废后可复制为新的模板，其他已启用版本继续有效。'
        : '停用后不允许用于新批次。已提交或已批准的计划需逐批决定是否终止。',
      scopeSummary: result.pending.length
        ? `需复核 ${result.pending.length} 个批次，${result.pending.map((b) => b.code + ' ' + formatStatusBadge(b.status).label).join('、')}`
        : '当前范围没有待处理的关联批次。',
      danger: true,
      requireReason: true,
      confirmText: draft ? '确认作废' : '确认停用',
    });
    if (!c.confirmed) return;
    await disablePolicy(item.id, c.reason, result.impactHash);
    pushToast({ tone: 'success', title: draft ? '草稿已作废' : '策略已停用' });
    await loadPolicies();
    if (result.pending.length) await showUsage(item);
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({ tone: 'danger', title: '停用失败', description: f.message, traceId: f.traceId });
  } finally {
    saving.value = false;
  }
}

onMounted(() => {
  void ensureGlobalOptions().catch((err) => {
    const f = formatErrorMessage(err);
    pushToast({
      tone: 'warning',
      title: '基础选项加载失败',
      description: f.message,
      traceId: f.traceId,
    });
  });
  void loadPolicies();
});
</script>

<template>
  <div>
    <PageHeader
      title="分发策略模板"
      subtitle="固化可复用的接收条件、签收时限与权限上限；支持版本升级、差异对比、复制复用与一键发起批次"
      code="B03"
    >
      <template #actions>
        <button
          v-if="(listState.data.value?.length ?? 0) >= 2"
          type="button"
          class="btn btn-secondary"
          @click="openCompare()"
        >
          <GitCompare :size="15" />
          <span>版本对比</span>
        </button>
        <button type="button" class="btn btn-secondary" @click="loadPolicies">
          <RefreshCw :size="15" />
          <span>刷新</span>
        </button>
        <button type="button" class="btn btn-primary" @click="openCreate">
          <Plus :size="15" />
          <span>新建策略</span>
        </button>
      </template>
    </PageHeader>

    <div class="surface-card toolbar">
      <div class="tab-group" role="tablist">
        <button
          v-for="t in [
            { k: 'all', label: '全部版本' },
            { k: 'draft', label: '草稿' },
            { k: 'active', label: '启用中' },
            { k: 'disabled', label: '历史 / 已停用' },
          ]"
          :key="t.k"
          type="button"
          class="tab-pill"
          :class="{ 'is-active': statusTab === t.k }"
          @click="statusTab = t.k as typeof statusTab"
        >
          {{ t.label }}
        </button>
      </div>
      <input
        v-model="keyword"
        type="search"
        class="field-input search-w"
        placeholder="搜索策略名、部门、岗位或说明…"
        aria-label="搜索策略"
      />
    </div>

    <section class="surface-card table-card">
      <p v-if="listState.phase.value === 'loading'" role="status">正在加载可见策略…</p>
      <ErrorBanner
        v-else-if="listState.phase.value === 'error' && listState.error.value"
        :message="listState.error.value.message"
        :code="listState.error.value.code"
        :trace-id="listState.error.value.traceId"
        @retry="loadPolicies"
      />
      <EmptyState
        v-else-if="listState.phase.value === 'empty'"
        title="暂无分发策略模板"
        description="可创建“必读手册”或“普通资料”模板供批次向导复用。"
        action-label="新建策略"
        @action="openCreate"
      />
      <EmptyState
        v-else-if="filteredPolicies.length === 0"
        title="当前筛选下无匹配策略"
        description="可切换“全部版本”或清空搜索关键词。"
      />
      <div v-else class="table-scroll">
        <table class="data-table">
          <thead>
            <tr>
              <th>策略名称与版本</th>
              <th>状态</th>
              <th>管理部门与接收范围</th>
              <th>交付与签收</th>
              <th>下载 / 缺口上限</th>
              <th>最近使用</th>
              <th>操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="p in filteredPolicies" :key="p.id">
              <td>
                <div class="name-line">
                  <strong>{{ p.name }}</strong>
                  <span class="mono muted">v{{ p.version }}</span>
                </div>
                <div v-if="p.description" class="sub-line">{{ p.description }}</div>
              </td>
              <td>
                <StatusBadge
                  :label="p.status === 'DRAFT' ? '草稿' : p.active ? '启用中' : '已停用'"
                  :tone="p.active ? 'success' : 'neutral'"
                />
              </td>
              <td>
                <div>
                  {{
                    p.status === 'DRAFT' && !p.departmentId
                      ? '待选管理部门'
                      : deptName(p.departmentId)
                  }}
                </div>
                <div class="sub-line">{{ summary(audienceOf(p)) }}</div>
              </td>
              <td>{{ p.required ? `必读（${p.hours} 小时内签收）` : '普通通知' }}</td>
              <td>
                <div>{{ p.allowDownload ? '允许下载' : '禁止下载' }}</div>
                <div class="sub-line">{{ p.partial ? '允许部分先发' : '要求整批就绪' }}</div>
              </td>
              <td class="mono muted">
                <div>
                  {{ p.lastUsedAt ? formatDateTime(p.lastUsedAt, user?.timezone) : '尚未使用' }}
                </div>
                <div v-if="p.owner" class="sub-line">维护人 {{ p.owner }}</div>
                <button
                  v-if="p.batchCount"
                  class="btn btn-ghost btn-sm"
                  type="button"
                  @click="showUsage(p)"
                >
                  关联批次 {{ p.batchCount }}
                </button>
              </td>
              <td class="ops">
                <RouterLink
                  v-if="p.active"
                  :to="`/distribution/batches/new?policyId=${p.id}`"
                  class="btn btn-primary btn-sm"
                >
                  <span>建批次</span>
                  <ArrowUpRight :size="13" />
                </RouterLink>
                <button
                  v-if="(p.active || p.status === 'DRAFT') && p.canManage"
                  type="button"
                  class="btn btn-secondary btn-sm"
                  @click="openUpgrade(p)"
                >
                  <Edit3 :size="13" />
                  <span>{{ p.status === 'DRAFT' ? '编辑草稿' : '升新版' }}</span>
                </button>
                <button type="button" class="btn btn-ghost btn-sm" @click="openCopy(p)">
                  <Copy :size="13" />
                  <span>复制</span>
                </button>
                <button
                  v-if="(listState.data.value?.length ?? 0) >= 2"
                  type="button"
                  class="btn btn-ghost btn-sm"
                  @click="openCompare(p)"
                >
                  <GitCompare :size="13" />
                  <span>对比</span>
                </button>
                <button
                  v-if="(p.active || p.status === 'DRAFT') && p.canManage"
                  type="button"
                  class="btn btn-ghost btn-sm"
                  @click="handleDisable(p)"
                >
                  <Ban :size="13" />
                  <span>{{ p.status === 'DRAFT' ? '作废' : '停用' }}</span>
                </button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>

    <!-- 新建 / 升级版本 / 复制策略抽屉 -->
    <SlideDrawer
      :open="drawerOpen"
      :title="
        drawerMode === 'upgrade'
          ? '编辑策略版本'
          : drawerMode === 'copy'
            ? '复制策略为新模板'
            : '新建分发策略模板'
      "
      width="480px"
      @close="drawerOpen = false"
    >
      <div class="form-stack">
        <div>
          <label class="field-label" for="pol-name"
            >策略名称 <span class="field-required">*</span></label
          >
          <input
            id="pol-name"
            v-model="form.name"
            class="field-input"
            maxlength="100"
            placeholder="例如：必读技术手册（售后工程师）"
          />
        </div>
        <template v-if="options">
          <div>
            <label class="field-label" for="pol-dept">管理部门</label>
            <select id="pol-dept" v-model="form.departmentId" class="field-select">
              <option :value="null">请先选择部门，草稿可稍后补齐</option>
              <option
                v-for="d in options.departments.filter((x) => x.active)"
                :key="d.id"
                :value="d.id"
              >
                {{ d.name }}
              </option>
            </select>
          </div>
          <PolicyAudienceFields
            v-model="form.audience"
            :options="options"
            :management="form.departmentId"
          />
        </template>
        <p v-else class="field-error">正在加载部门和人员。加载失败时请刷新后重试。</p>
        <label class="inline-check">
          <input v-model="form.required" type="checkbox" />
          <span>必读并要求主动签收（勾选后批次不可降级为普通通知）</span>
        </label>
        <div v-if="form.required">
          <label class="field-label" for="pol-hours">默认签收期限（1–8760 小时）</label>
          <input
            id="pol-hours"
            v-model.number="form.hours"
            type="number"
            min="1"
            max="8760"
            class="field-input"
          />
        </div>
        <label class="inline-check">
          <input v-model="form.allowDownload" type="checkbox" />
          <span>允许下载阅读件（不勾选则批次不可放开下载）</span>
        </label>
        <label class="inline-check">
          <input v-model="form.partial" type="checkbox" />
          <span>允许缺译时部分先发（不勾选则批次必须整批就绪）</span>
        </label>
        <div>
          <label class="field-label" for="pol-desc">策略说明</label>
          <textarea
            id="pol-desc"
            v-model="form.description"
            class="field-textarea"
            maxlength="500"
          />
        </div>
        <p class="sub-line">
          {{ form.departmentId ? deptName(form.departmentId) : '待选管理部门' }} ·
          {{ audienceSummary }} · {{ form.required ? form.hours + ' 小时内签收' : '无需签收' }} ·
          {{ form.allowDownload ? '允许下载阅读件' : '仅限在线查看' }}
        </p>
      </div>
      <template #footer>
        <button type="button" class="btn btn-secondary" @click="drawerOpen = false">取消</button>
        <button
          type="button"
          class="btn btn-secondary"
          :disabled="saving"
          @click="handleSave('draft')"
        >
          保存草稿
        </button>
        <button
          type="button"
          class="btn btn-secondary"
          :disabled="saving"
          @click="handleSave('validate')"
        >
          校验
        </button>
        <button
          type="button"
          class="btn btn-primary"
          :disabled="saving"
          @click="handleSave('activate')"
        >
          保存并启用
        </button>
      </template>
    </SlideDrawer>

    <SlideDrawer
      :open="!!linked"
      :title="(linked?.name ?? '') + ' · 关联批次'"
      @close="
        linked = null;
        usage.reset();
      "
    >
      <p v-if="usage.phase.value === 'loading'">正在查询关联批次…</p>
      <p v-else-if="usage.error.value" role="alert">{{ usage.error.value.message }}</p>
      <template v-else-if="usage.data.value">
        <p>
          当前可见 {{ usage.data.value.total }} 个批次，其中
          {{ usage.data.value.pending.length }} 个待处理或执行中。
        </p>
        <div v-for="batch in usage.data.value.items" :key="batch.id" class="pad-12">
          <RouterLink :to="'/distribution/batches/' + batch.id"
            >{{ batch.code }} · {{ batch.title }}</RouterLink
          >
          <span class="sub-line">
            {{ formatStatusBadge(batch.status).label }}
            {{ batch.startsAt ? formatDateTime(batch.startsAt, user?.timezone) : '' }}</span
          >
        </div>
      </template>
    </SlideDrawer>

    <!-- 策略版本差异对比抽屉 -->
    <SlideDrawer
      :open="compareOpen"
      title="策略版本差异对比"
      subtitle="选择任意两个策略版本对比范围、签收要求与权限上限，差异项自动高亮"
      width="680px"
      @close="compareOpen = false"
    >
      <div class="compare-stack">
        <div class="two-cols">
          <div>
            <label class="field-label" for="cmp-left">基准版本（左）</label>
            <select id="cmp-left" v-model.number="compareLeftId" class="field-select">
              <option v-for="p in listState.data.value ?? []" :key="p.id" :value="p.id">
                {{ p.name }} v{{ p.version }}（{{ p.active ? '启用中' : '已停用' }}）
              </option>
            </select>
          </div>
          <div>
            <label class="field-label" for="cmp-right">对比版本（右）</label>
            <select id="cmp-right" v-model.number="compareRightId" class="field-select">
              <option v-for="p in listState.data.value ?? []" :key="p.id" :value="p.id">
                {{ p.name }} v{{ p.version }}（{{ p.active ? '启用中' : '已停用' }}）
              </option>
            </select>
          </div>
        </div>

        <table v-if="compareRows.length > 0" class="compare-table">
          <thead>
            <tr>
              <th>约束项</th>
              <th>基准版本</th>
              <th>对比版本</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in compareRows" :key="row.label" :class="{ 'is-diff': row.diff }">
              <th>{{ row.label }}</th>
              <td>{{ row.left }}</td>
              <td>{{ row.right }}</td>
            </tr>
          </tbody>
        </table>
      </div>
    </SlideDrawer>
  </div>
</template>

<style scoped>
.toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  padding: 12px 16px;
  margin-bottom: 14px;
}

.tab-group {
  display: flex;
  gap: 6px;
}

.tab-pill {
  padding: 5px 12px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--border-subtle);
  background: var(--bg-surface);
  color: var(--ink-secondary);
  font-size: 12.5px;
}

.tab-pill.is-active {
  background: var(--accent-soft);
  border-color: var(--accent-border);
  color: var(--accent);
  font-weight: 600;
}

.search-w {
  width: 240px;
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
  min-width: 920px;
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

.name-line {
  display: flex;
  align-items: baseline;
  gap: 6px;
}

.sub-line {
  font-size: 12px;
  color: var(--ink-muted);
  margin-top: 2px;
}

.muted {
  color: var(--ink-muted);
}

.ops {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
}

.form-stack,
.compare-stack {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.two-cols {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.inline-check {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  font-size: 13px;
}

.compare-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 13px;
}

.compare-table th,
.compare-table td {
  padding: 9px 12px;
  border: 1px solid var(--border-subtle);
  text-align: left;
}

.compare-table thead th {
  background: var(--bg-subtle);
  color: var(--ink-muted);
  font-size: 12px;
}

.compare-table tbody th {
  width: 130px;
  color: var(--ink-secondary);
  background: var(--bg-sidebar);
}

.compare-table tr.is-diff td {
  background: var(--tone-warning-bg);
  color: var(--ink-primary);
  font-weight: 500;
}
</style>
