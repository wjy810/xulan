<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import {
  ArrowRightLeft,
  Edit3,
  KeyRound,
  LogOut,
  Plus,
  RefreshCw,
  Shield,
  Upload,
  UserX,
} from 'lucide-vue-next';
import {
  fetchMemberImpact,
  fetchMembers,
  previewMemberChange,
  handoverMemberAssets,
  saveMember,
  updateMemberStatus,
  type MemberImpactDetail,
  type MemberListItem,
  type SaveMemberPayload,
} from '@/api/org';
import EmptyState from '@/components/common/EmptyState.vue';
import ErrorBanner from '@/components/common/ErrorBanner.vue';
import PageHeader from '@/components/common/PageHeader.vue';
import PaginationBar from '@/components/common/PaginationBar.vue';
import SlideDrawer from '@/components/common/SlideDrawer.vue';
import StatusBadge from '@/components/common/StatusBadge.vue';
import { useAsyncState } from '@/composables/useAsyncState';
import { requestConfirm } from '@/composables/useConfirm';
import { pushToast } from '@/composables/useToast';
import { hasPermission, hydrateSession, useAuth } from '@/stores/auth';
import { ensureGlobalOptions, useGlobalOptions } from '@/stores/options';
import type { PageResponse } from '@/types/api';
import MemberImportDrawer from '@/components/org/MemberImportDrawer.vue';
import { formatErrorMessage } from '@/utils/errors';
import { formatLanguageLabel, formatRoleLabel, formatStatusBadge } from '@/utils/format';
import RoleGrantDrawer from '@/components/org/RoleGrantDrawer.vue';
import MemberDetailDrawer from '@/components/org/MemberDetailDrawer.vue';

const route = useRoute();
const router = useRouter();
const { user } = useAuth();
const { options } = useGlobalOptions();
const canAssignRoles = computed(() => hasPermission('admin'));
const detailId = computed(() => Number(route?.params?.memberId || 0));

function normalizeStatusParam(raw: unknown): string {
  if (typeof raw !== 'string') return '';
  const up = raw.trim().toUpperCase();
  return up === 'ACTIVE' || up === 'PENDING' || up === 'DISABLED' ? up : '';
}

const routeParam = (key: string) => {
  const value = route?.query?.[key];
  return typeof value === 'string' ? value : '';
};
const routeId = (key: string) => (/^\d+$/.test(routeParam(key)) ? routeParam(key) : '');
const query = reactive({
  q: routeParam('q'),
  departmentId: routeId('departmentId'),
  jobId: routeId('jobId'),
  regionId: routeId('regionId'),
  deviceId: routeId('deviceId'),
  language: routeParam('language'),
  status: normalizeStatusParam(route?.query?.status),
  includeChildren: routeParam('includeChildren') === 'true',
  page: 1,
  size: 20,
});

const listState = useAsyncState<PageResponse<MemberListItem>>((r) => r.items.length === 0);

// 新增/编辑成员抽屉
const memberDrawerOpen = ref(false);
const editingMember = ref<MemberListItem | null>(null);
const savingMember = ref(false);
const issuedToken = ref<{ employeeNo: string; token: string } | null>(null);

const memberForm = reactive({
  employeeNo: '',
  name: '',
  departmentId: 0,
  jobId: 0,
  regionId: null as number | null,
  managerId: null as number | null,
  language: 'zh',
  deviceIds: [] as number[],
});

// 分配角色抽屉（仅 admin 可操作）
const roleTarget = ref<MemberListItem | null>(null);

// 离职与移交抽屉
const leaveDrawerOpen = ref(false);
const leaveTarget = ref<MemberListItem | null>(null);
const leaveImpact = ref<MemberImpactDetail | null>(null);
const leaveSubmitting = ref(false);
const leaveForm = reactive({
  successorId: null as number | null,
  reason: '',
});

// 已离职成员后续资产移交抽屉
const handoverDrawerOpen = ref(false);
const handoverTarget = ref<MemberListItem | null>(null);
const handoverImpact = ref<MemberImpactDetail | null>(null);
const handoverSubmitting = ref(false);
const handoverForm = reactive({
  successorId: null as number | null,
  reason: '',
});

// 具有资料负责人（OWNER）角色的在岗候选人，用于离职/后续资产移交
const authorSuccessorCandidates = computed(() =>
  (options.value?.people ?? []).filter((p) => p.roles.includes('OWNER')),
);

// 非企业管理员不可对企业管理员账号执行重发激活码/停用/离职
function canMutateMemberStatus(m: MemberListItem): boolean {
  if (canAssignRoles.value) return true;
  return !m.roles.includes('ADMIN');
}

// 局部组织管理员编辑成员时，若原主管不在局部选项列表中，仍保留原主管显示防止误清空
const preserveOriginalManager = computed(() => {
  const m = editingMember.value;
  if (!m || !m.managerId || !m.manager) return false;
  return !(options.value?.people ?? []).some((p) => p.id === m.managerId);
});

// 批量导入抽屉
const importOpen = ref(false);
watch(
  () => route?.query?.import,
  (open) => {
    if (open !== '1') return;
    importOpen.value = true;
    const next = { ...route.query };
    delete next.import;
    void router.replace({ query: next });
  },
  { immediate: true },
);

async function loadMembers(): Promise<void> {
  await listState.execute((signal) =>
    fetchMembers(
      {
        q: query.q || undefined,
        departmentId: query.departmentId || undefined,
        jobId: query.jobId || undefined,
        regionId: query.regionId || undefined,
        deviceId: query.deviceId || undefined,
        language: query.language || undefined,
        status: query.status || undefined,
        includeChildren: query.includeChildren,
        page: query.page,
        size: query.size,
      },
      signal,
    ),
  );
}

function openMemberDrawer(item?: MemberListItem): void {
  editingMember.value = item ?? null;
  memberForm.employeeNo = item?.employeeNo ?? '';
  memberForm.name = item?.name ?? '';
  memberForm.departmentId = item?.departmentId ?? options.value?.departments[0]?.id ?? 0;
  memberForm.jobId = item?.jobId ?? options.value?.jobs[0]?.id ?? 0;
  memberForm.regionId = item?.regionId ?? null;
  memberForm.managerId = item?.managerId ?? null;
  memberForm.language = item?.language ?? '';
  memberForm.deviceIds = item ? [...item.deviceIds] : [];
  memberDrawerOpen.value = true;
}

function toggleDevice(id: number): void {
  const idx = memberForm.deviceIds.indexOf(id);
  if (idx >= 0) memberForm.deviceIds.splice(idx, 1);
  else memberForm.deviceIds.push(id);
}

async function handleSaveMember(): Promise<void> {
  if (
    !memberForm.employeeNo.trim() ||
    !memberForm.name.trim() ||
    !memberForm.departmentId ||
    !memberForm.jobId
  ) {
    pushToast({ tone: 'warning', title: '请填写工号、姓名、部门与岗位' });
    return;
  }
  savingMember.value = true;
  try {
    const target = editingMember.value;
    const payload: SaveMemberPayload = {
      employeeNo: memberForm.employeeNo.trim(),
      name: memberForm.name.trim(),
      departmentId: memberForm.departmentId,
      jobId: memberForm.jobId,
      regionId: memberForm.regionId,
      managerId: memberForm.managerId,
      language: memberForm.language || null,
      deviceIds: [...memberForm.deviceIds],
      version: target?.version,
    };
    if (target) {
      const review = await previewMemberChange(target.id, payload);
      if (!review.changes.length) {
        pushToast({ tone: 'info', title: '成员资料未发生变化' });
        return;
      }
      const reasons = Object.entries(review.reasons)
        .map(([why, n]) => why + ' ' + n + ' 项')
        .join('、');
      const result = await requestConfirm({
        title: '核对成员变更 · ' + target.name,
        description: review.changes.join('，'),
        scopeSummary: `独立角色 ${review.roles.map(formatRoleLabel).join('、') || '无'}，保留直接共享 ${review.shares} 项，有 ${review.approvals} 项待审批。`,
        impactNote: `当前有 ${review.grants} 项正式授权，${review.unsigned} 项未签。将撤回 ${review.revoked} 项，另有 ${review.pendingChanges} 项未发义务受影响。${reasons}`,
        danger:
          review.revoked > 0 ||
          review.pendingChanges > 0 ||
          (!!target.deviceIds.length && !payload.deviceIds.length),
        requireReason: review.transfer,
        confirmText: '确认变更',
      });
      if (!result.confirmed) return;
      payload.impactHash = review.impactHash;
      payload.reason = result.reason;
    }
    const res = await saveMember(payload, target?.id);
    memberDrawerOpen.value = false;
    if (res.token) {
      issuedToken.value = { employeeNo: memberForm.employeeNo.trim(), token: res.token };
    }
    pushToast({ tone: 'success', title: editingMember.value ? '成员信息已更新' : '成员已创建' });
    await Promise.all([loadMembers(), ensureGlobalOptions(true).catch(() => undefined)]);
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({ tone: 'danger', title: '保存失败', description: f.message, traceId: f.traceId });
  } finally {
    savingMember.value = false;
  }
}

async function openLeaveDrawer(item: MemberListItem): Promise<void> {
  leaveTarget.value = item;
  leaveImpact.value = null;
  leaveForm.successorId = null;
  leaveForm.reason = '';
  leaveDrawerOpen.value = true;
  try {
    leaveImpact.value = await fetchMemberImpact(item.id);
  } catch (err) {
    leaveImpact.value = null;
    const f = formatErrorMessage(err);
    pushToast({
      tone: 'warning',
      title: '加载离职影响统计失败',
      description: f.message,
      traceId: f.traceId,
    });
  }
}

async function handleSubmitLeave(): Promise<void> {
  if (!leaveTarget.value || !leaveForm.reason.trim()) {
    pushToast({ tone: 'warning', title: '请填写离职原因' });
    return;
  }
  leaveSubmitting.value = true;
  try {
    await updateMemberStatus(leaveTarget.value.id, {
      action: 'LEAVE',
      reason: leaveForm.reason.trim(),
      successorId: leaveForm.successorId,
    });
    leaveDrawerOpen.value = false;
    pushToast({
      tone: 'success',
      title: `${leaveTarget.value.name} 已办理离职`,
      description: '会话、协作与分发授权已即时复核收回，历史署名保持不变。',
    });
    await Promise.all([loadMembers(), ensureGlobalOptions(true).catch(() => undefined)]);
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({
      tone: 'danger',
      title: '办理离职失败',
      description: f.message,
      traceId: f.traceId,
    });
  } finally {
    leaveSubmitting.value = false;
  }
}

async function openHandoverDrawer(item: MemberListItem): Promise<void> {
  handoverTarget.value = item;
  handoverImpact.value = null;
  handoverForm.successorId = null;
  handoverForm.reason = '';
  handoverDrawerOpen.value = true;
  try {
    handoverImpact.value = await fetchMemberImpact(item.id);
  } catch (err) {
    handoverImpact.value = null;
    const f = formatErrorMessage(err);
    pushToast({
      tone: 'warning',
      title: '加载待移交资产清单失败',
      description: f.message,
      traceId: f.traceId,
    });
  }
}

async function handleSubmitHandover(): Promise<void> {
  if (!handoverTarget.value || !handoverForm.successorId) {
    pushToast({ tone: 'warning', title: '请选择具备资料负责权限的在岗接替人' });
    return;
  }
  if (!handoverForm.reason.trim()) {
    pushToast({ tone: 'warning', title: '请填写资产移交原因' });
    return;
  }
  handoverSubmitting.value = true;
  try {
    const res = await handoverMemberAssets(handoverTarget.value.id, {
      successorId: handoverForm.successorId,
      reason: handoverForm.reason.trim(),
    });
    handoverDrawerOpen.value = false;
    pushToast({
      tone: 'success',
      title: `已移交 ${res.count ?? handoverImpact.value?.assets ?? 0} 项活跃资产`,
      description: '已逐项写入资产审计事件，历史作者与审批署名保持不变。',
    });
    await loadMembers();
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({
      tone: 'danger',
      title: '资产移交失败',
      description: f.message,
      traceId: f.traceId,
    });
  } finally {
    handoverSubmitting.value = false;
  }
}

async function handleMemberAction(
  item: MemberListItem,
  action: 'DISABLE' | 'ENABLE' | 'REISSUE',
): Promise<void> {
  let impactDesc = '';
  if (action === 'ENABLE') {
    impactDesc =
      '账号激活后将按各自范围和期限恢复角色 ' +
      (item.roles.map(formatRoleLabel).join('、') || '无') +
      '。';
  }
  if (action === 'DISABLE') {
    try {
      const imp = await fetchMemberImpact(item.id);
      impactDesc = `当前关联：负责资产 ${imp.assets} 项、待办 ${imp.tasks} 项、有效授权 ${imp.grants} 项、工作区共享 ${imp.shares} 项。`;
    } catch (err) {
      const f = formatErrorMessage(err);
      pushToast({
        tone: 'warning',
        title: '查询成员关联影响失败',
        description: f.message,
        traceId: f.traceId,
      });
      return;
    }
  }
  const titles = {
    DISABLE: `停用账号：${item.name}（${item.employeeNo}）`,
    ENABLE: `恢复账号：${item.name}（${item.employeeNo}）`,
    REISSUE: `重发一次性激活凭据：${item.name}（${item.employeeNo}）`,
  };
  const c = await requestConfirm({
    title: titles[action],
    description:
      action === 'REISSUE'
        ? '重发后原激活凭据与历史会话立即作废，新凭据仅本次展示一次。'
        : action === 'ENABLE'
          ? '仅允许恢复仍在岗人员，不会自动恢复已撤销的正式分发授权。'
          : '停用将立即使该账号所有活跃会话与工作区共享失效，禁止继续访问受控资料。',
    impactNote: impactDesc || undefined,
    danger: action === 'DISABLE',
    requireReason: true,
    confirmText: '确认执行',
  });
  if (!c.confirmed) return;

  try {
    const res = await updateMemberStatus(item.id, { action, reason: c.reason });
    if (res.token) {
      issuedToken.value = { employeeNo: item.employeeNo, token: res.token };
    }
    pushToast({ tone: 'success', title: '成员状态操作已生效' });
    await loadMembers();
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({ tone: 'danger', title: '操作失败', description: f.message, traceId: f.traceId });
  }
}

async function afterRoles() {
  const self = roleTarget.value?.id === user.value?.id;
  roleTarget.value = null;
  if (self) await hydrateSession(true);
  if (!hasPermission('org')) {
    await router.replace('/home');
    return;
  }
  await Promise.all([loadMembers(), ensureGlobalOptions(true).catch(() => undefined)]);
}

async function afterImport(): Promise<void> {
  importOpen.value = false;
  await Promise.all([loadMembers(), ensureGlobalOptions(true).catch(() => undefined)]);
}

function handleStatusFilterChange(): void {
  query.page = 1;
  if (router && route) {
    const nextQuery = { ...route.query };
    if (query.status) nextQuery.status = query.status;
    else delete nextQuery.status;
    void router.replace({ query: nextQuery });
  }
  void loadMembers();
}

watch(
  () => route?.query?.status,
  (raw) => {
    const normalized = normalizeStatusParam(raw);
    if (normalized !== query.status) {
      query.status = normalized;
      query.page = 1;
      void loadMembers();
    }
  },
);

onMounted(() => {
  void ensureGlobalOptions().catch((err) => {
    const f = formatErrorMessage(err);
    pushToast({
      tone: 'warning',
      title: '组织选项加载失败',
      description: f.message,
      traceId: f.traceId,
    });
  });
  void loadMembers();
});
</script>

<template>
  <div>
    <PageHeader
      title="成员与批量导入"
      subtitle="工号按文本保留前导零且同企业不复用；停用/离职即时阻断会话与受控访问"
      code="A03"
    >
      <template #actions>
        <button type="button" class="btn btn-secondary" @click="loadMembers">
          <RefreshCw :size="15" />
          <span>刷新</span>
        </button>
        <button type="button" class="btn btn-secondary" @click="importOpen = true">
          <Upload :size="15" />
          <span>批量导入</span>
        </button>
        <button type="button" class="btn btn-primary" @click="openMemberDrawer()">
          <Plus :size="15" />
          <span>新增成员</span>
        </button>
      </template>
    </PageHeader>

    <div v-if="issuedToken" class="token-banner" role="status">
      <div>
        <strong>一次性激活凭据（仅展示一次，请安全交付本人）：</strong>
        <span class="mono">工号 {{ issuedToken.employeeNo }} · 激活码 {{ issuedToken.token }}</span>
      </div>
      <button type="button" class="btn btn-ghost btn-sm" @click="issuedToken = null">关闭</button>
    </div>

    <div class="surface-card toolbar">
      <input
        v-model="query.q"
        type="search"
        class="field-input search-w"
        placeholder="搜工号或姓名…"
        @keyup.enter="
          query.page = 1;
          loadMembers();
        "
      />
      <select
        v-if="options"
        v-model="query.departmentId"
        id="member-department"
        aria-label="按部门筛选"
        class="field-select sel-w"
        @change="
          query.page = 1;
          loadMembers();
        "
      >
        <option value="">全部部门</option>
        <option v-for="d in options.departments" :key="d.id" :value="String(d.id)">
          {{ d.name }}
        </option>
      </select>
      <label class="inline-check">
        <input
          v-model="query.includeChildren"
          type="checkbox"
          @change="
            query.page = 1;
            loadMembers();
          "
        />
        <span>含子部门</span>
      </label>
      <select
        v-if="options"
        v-model="query.jobId"
        class="field-select sel-w"
        aria-label="按岗位筛选"
        @change="
          query.page = 1;
          loadMembers();
        "
      >
        <option value="">全部岗位</option>
        <option v-for="job in options.jobs" :key="job.id" :value="String(job.id)">
          {{ job.name }}
        </option>
      </select>
      <select
        v-if="options"
        v-model="query.language"
        class="field-select sel-w"
        aria-label="按工作语言筛选"
        @change="
          query.page = 1;
          loadMembers();
        "
      >
        <option value="">全部语言</option>
        <option v-for="lang in options.languages" :key="lang.id" :value="lang.code">
          {{ lang.name }}
        </option>
      </select>
      <select
        v-if="options"
        v-model="query.regionId"
        aria-label="按地区筛选"
        class="field-select sel-w"
        @change="
          query.page = 1;
          loadMembers();
        "
      >
        <option value="">全部地区</option>
        <option v-for="r in options.regions" :key="r.id" :value="String(r.id)">{{ r.name }}</option>
      </select>
      <select
        v-if="options"
        v-model="query.deviceId"
        aria-label="按设备筛选"
        class="field-select sel-w"
        @change="
          query.page = 1;
          loadMembers();
        "
      >
        <option value="">全部设备</option>
        <option v-for="d in options.devices" :key="d.id" :value="String(d.id)">{{ d.name }}</option>
      </select>
      <select
        v-model="query.status"
        class="field-select sel-w"
        aria-label="按账号状态筛选"
        @change="handleStatusFilterChange"
      >
        <option value="">全部状态</option>
        <option value="ACTIVE">有效</option>
        <option value="PENDING">待激活</option>
        <option value="DISABLED">已停用</option>
      </select>
      <button
        type="button"
        class="btn btn-secondary btn-sm"
        @click="
          query.page = 1;
          loadMembers();
        "
      >
        查询
      </button>
    </div>

    <section class="surface-card table-card">
      <ErrorBanner
        v-if="listState.phase.value === 'error' && listState.error.value"
        :message="listState.error.value.message"
        :code="listState.error.value.code"
        :trace-id="listState.error.value.traceId"
        @retry="loadMembers"
      />
      <EmptyState
        v-else-if="!listState.data.value || listState.data.value.items.length === 0"
        title="暂无成员记录"
        action-label="新增成员"
        @action="openMemberDrawer()"
      />
      <template v-else>
        <div class="table-scroll">
          <table class="data-table">
            <thead>
              <tr>
                <th>工号与姓名</th>
                <th>部门与岗位</th>
                <th>地区 / 语言 / 主管</th>
                <th>服务设备</th>
                <th>业务角色</th>
                <th>状态</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="m in listState.data.value.items" :key="m.id">
                <td>
                  <button
                    class="btn btn-ghost btn-sm"
                    :aria-label="'成员详情 · ' + m.name"
                    @click="router.push({ path: '/org/members/' + m.id, query: route.query })"
                  >
                    <strong>{{ m.name }}</strong>
                  </button>
                  <div class="mono muted">{{ m.employeeNo }}</div>
                </td>
                <td>
                  <div>{{ m.department }}</div>
                  <div class="muted">{{ m.job }}</div>
                </td>
                <td>
                  <div>{{ m.region || '—' }} · {{ formatLanguageLabel(m.language) }}</div>
                  <div class="muted">主管：{{ m.manager || '未指定' }}</div>
                </td>
                <td>{{ m.devices.join('、') || '未登记' }}</td>
                <td>
                  <div class="role-tags">
                    <StatusBadge
                      v-for="r in m.roles"
                      :key="r"
                      :label="formatRoleLabel(r)"
                      tone="info"
                      :show-icon="false"
                    />
                  </div>
                </td>
                <td>
                  <StatusBadge
                    :label="`${formatStatusBadge(m.status).label} · ${m.employed ? '在岗' : '离职'}`"
                    :tone="
                      !m.employed || m.status === 'DISABLED'
                        ? 'danger'
                        : formatStatusBadge(m.status).tone
                    "
                  />
                  <div v-if="!m.employed && (m.ownedAssets ?? 0) > 0" class="pending-handover-tag">
                    待移交资产 {{ m.ownedAssets }} 项
                  </div>
                </td>
                <td class="ops">
                  <button
                    v-if="m.employed"
                    type="button"
                    class="btn btn-ghost btn-sm"
                    @click="openMemberDrawer(m)"
                  >
                    <Edit3 :size="14" />
                    <span>编辑</span>
                  </button>
                  <button
                    v-if="canAssignRoles && m.employed"
                    type="button"
                    class="btn btn-ghost btn-sm"
                    @click="roleTarget = m"
                  >
                    <Shield :size="14" />
                    <span>角色</span>
                  </button>
                  <button
                    v-if="m.employed && canMutateMemberStatus(m)"
                    type="button"
                    class="btn btn-ghost btn-sm"
                    @click="handleMemberAction(m, 'REISSUE')"
                  >
                    <KeyRound :size="14" />
                    <span>激活码</span>
                  </button>
                  <button
                    v-if="m.employed && m.status !== 'DISABLED' && canMutateMemberStatus(m)"
                    type="button"
                    class="btn btn-ghost btn-sm"
                    @click="handleMemberAction(m, 'DISABLE')"
                  >
                    <UserX :size="14" />
                    <span>停用</span>
                  </button>
                  <button
                    v-else-if="m.employed && canMutateMemberStatus(m)"
                    type="button"
                    class="btn btn-ghost btn-sm"
                    @click="handleMemberAction(m, 'ENABLE')"
                  >
                    恢复
                  </button>
                  <button
                    v-if="m.employed && canMutateMemberStatus(m)"
                    type="button"
                    class="btn btn-ghost btn-sm"
                    @click="openLeaveDrawer(m)"
                  >
                    <LogOut :size="14" />
                    <span>离职</span>
                  </button>
                  <button
                    v-if="!m.employed && (m.ownedAssets ?? 0) > 0"
                    type="button"
                    class="btn btn-secondary btn-sm"
                    @click="openHandoverDrawer(m)"
                  >
                    <ArrowRightLeft :size="14" />
                    <span>移交资产</span>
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
            query.page = $event;
            loadMembers();
          "
          @update:size="
            query.size = $event;
            loadMembers();
          "
        />
      </template>
    </section>

    <!-- 新增/编辑成员抽屉 -->
    <SlideDrawer
      :open="memberDrawerOpen"
      :title="editingMember ? `编辑成员 · ${editingMember.name}` : '新增成员'"
      width="520px"
      @close="!savingMember && (memberDrawerOpen = false)"
    >
      <fieldset class="form-stack member-fields" :disabled="savingMember">
        <div class="two-cols">
          <div>
            <label class="field-label" for="m-emp">
              工号 <span class="field-required">*</span>
            </label>
            <input
              id="m-emp"
              v-model="memberForm.employeeNo"
              class="field-input mono"
              :disabled="Boolean(editingMember)"
              placeholder="例如 E013"
            />
          </div>
          <div>
            <label class="field-label" for="m-name">
              姓名 <span class="field-required">*</span>
            </label>
            <input id="m-name" v-model="memberForm.name" class="field-input" />
          </div>
        </div>
        <div v-if="options" class="two-cols">
          <div>
            <label class="field-label" for="m-dept">
              主部门 <span class="field-required">*</span>
            </label>
            <select id="m-dept" v-model.number="memberForm.departmentId" class="field-select">
              <option
                v-for="d in options.departments.filter((x) => x.active)"
                :key="d.id"
                :value="d.id"
              >
                {{ d.name }}
              </option>
            </select>
          </div>
          <div>
            <label class="field-label" for="m-job">
              主岗位 <span class="field-required">*</span>
            </label>
            <select id="m-job" v-model.number="memberForm.jobId" class="field-select">
              <option v-for="j in options.jobs.filter((x) => x.active)" :key="j.id" :value="j.id">
                {{ j.name }}
              </option>
            </select>
          </div>
        </div>
        <div v-if="options" class="two-cols">
          <div>
            <label class="field-label" for="m-reg">地区</label>
            <select id="m-reg" v-model="memberForm.regionId" class="field-select">
              <option :value="null">未设置</option>
              <option
                v-for="r in options.regions.filter((x) => x.active)"
                :key="r.id"
                :value="r.id"
              >
                {{ r.name }}
              </option>
            </select>
          </div>
          <div>
            <label class="field-label" for="m-lang">工作语言</label>
            <select id="m-lang" v-model="memberForm.language" class="field-select">
              <option value="">待完善</option>
              <option
                v-for="l in options.languages.filter((x) => x.active)"
                :key="l.code"
                :value="l.code"
              >
                {{ l.name }} ({{ l.code }})
              </option>
            </select>
          </div>
        </div>
        <div v-if="options">
          <label class="field-label" for="m-mgr">直属主管（不可指向本人或形成环）</label>
          <select id="m-mgr" v-model="memberForm.managerId" class="field-select">
            <option :value="null">暂不指定</option>
            <option
              v-if="preserveOriginalManager && editingMember?.managerId"
              :value="editingMember.managerId"
            >
              {{ editingMember.manager }}（保留原主管）
            </option>
            <option
              v-for="p in options.people.filter((x) => x.id !== editingMember?.id)"
              :key="p.id"
              :value="p.id"
            >
              {{ p.name }}（{{ p.employeeNo }} · {{ p.department }}）
            </option>
          </select>
        </div>
        <div v-if="options">
          <span class="field-label">服务设备范围（可多选）</span>
          <div class="pill-picks">
            <label
              v-for="d in options.devices.filter((x) => x.active)"
              :key="d.id"
              class="pick-pill"
            >
              <input
                type="checkbox"
                :checked="memberForm.deviceIds.includes(d.id)"
                @change="toggleDevice(d.id)"
              />
              <span>{{ d.name }}</span>
            </label>
          </div>
        </div>
      </fieldset>
      <template #footer>
        <button
          type="button"
          class="btn btn-secondary"
          :disabled="savingMember"
          @click="memberDrawerOpen = false"
        >
          取消
        </button>
        <button
          type="button"
          class="btn btn-primary"
          :disabled="savingMember"
          @click="handleSaveMember"
        >
          {{ savingMember ? '保存中…' : '保存成员' }}
        </button>
      </template>
    </SlideDrawer>

    <!-- 离职与责任移交抽屉 -->
    <SlideDrawer
      :open="leaveDrawerOpen"
      :title="leaveTarget ? `办理离职 · ${leaveTarget.name}（${leaveTarget.employeeNo}）` : ''"
      subtitle="离职立即注销会话与协作权限，并复核全部有效分发授权；未指定接替人将转待移交"
      width="460px"
      @close="leaveDrawerOpen = false"
    >
      <div class="form-stack">
        <div v-if="leaveImpact" class="impact-box">
          <div>
            <span>名下活跃资产</span><strong>{{ leaveImpact.assets }} 项</strong>
          </div>
          <div>
            <span>未结审批/任务</span><strong>{{ leaveImpact.tasks }} 项</strong>
          </div>
          <div>
            <span>当前有效分发授权</span><strong>{{ leaveImpact.grants }} 项</strong>
          </div>
          <div>
            <span>工作区协作共享</span><strong>{{ leaveImpact.shares }} 项</strong>
          </div>
        </div>
        <div
          v-if="leaveImpact?.assetList && leaveImpact.assetList.length > 0"
          class="asset-meta-box"
        >
          <div class="meta-box-title">名下待移交活跃资产（仅元数据，不含正文）</div>
          <ul class="asset-meta-list">
            <li v-for="a in leaveImpact.assetList" :key="a.id">
              <span class="mono">{{ a.code }}</span> · <strong>{{ a.title }}</strong>
              <span class="muted">（{{ a.department }}）</span>
            </li>
          </ul>
        </div>
        <div v-if="options">
          <label class="field-label" for="lv-succ">
            资产接替人（可选，须具备资料负责权限且覆盖资产所属部门）
          </label>
          <select id="lv-succ" v-model="leaveForm.successorId" class="field-select">
            <option :value="null">暂不移交（先立即停用账号，后续在成员列表办理移交）</option>
            <option
              v-for="p in authorSuccessorCandidates.filter((x) => x.id !== leaveTarget?.id)"
              :key="p.id"
              :value="p.id"
            >
              {{ p.name }}（{{ p.employeeNo }} · {{ p.department }}）
            </option>
          </select>
        </div>
        <div>
          <label class="field-label" for="lv-reason">
            离职原因 <span class="field-required">*</span>
          </label>
          <textarea
            id="lv-reason"
            v-model="leaveForm.reason"
            class="field-textarea"
            placeholder="请说明离职原因，将写入审计日志"
          />
        </div>
      </div>
      <template #footer>
        <button type="button" class="btn btn-secondary" @click="leaveDrawerOpen = false">
          取消
        </button>
        <button
          type="button"
          class="btn btn-danger"
          :disabled="leaveSubmitting"
          @click="handleSubmitLeave"
        >
          {{ leaveSubmitting ? '处理中…' : '确认办理离职' }}
        </button>
      </template>
    </SlideDrawer>

    <!-- 已离职成员后续资产移交抽屉 -->
    <SlideDrawer
      :open="handoverDrawerOpen"
      :title="
        handoverTarget
          ? `离职资产后续移交 · ${handoverTarget.name}（${handoverTarget.employeeNo}）`
          : ''
      "
      subtitle="仅移交活跃资产当前责任人，历史作者与审批署名保持不变；每项资产独立写入审计日志"
      width="500px"
      @close="handoverDrawerOpen = false"
    >
      <div class="form-stack">
        <div v-if="handoverImpact" class="impact-box">
          <div>
            <span>待移交活跃资产</span><strong>{{ handoverImpact.assets }} 项</strong>
          </div>
          <div>
            <span>未结审批/任务</span><strong>{{ handoverImpact.tasks }} 项</strong>
          </div>
        </div>
        <div
          v-if="handoverImpact?.assetList && handoverImpact.assetList.length > 0"
          class="asset-meta-box"
        >
          <div class="meta-box-title">待移交资产清单（仅元数据，管理员不读取正文）</div>
          <ul class="asset-meta-list">
            <li v-for="a in handoverImpact.assetList" :key="a.id">
              <span class="mono">{{ a.code }}</span> · <strong>{{ a.title }}</strong>
              <span class="muted">（{{ a.department }}）</span>
            </li>
          </ul>
        </div>
        <div v-if="options">
          <label class="field-label" for="ho-succ">
            接替责任人（在岗且具备资产部门资料负责权限）<span class="field-required">*</span>
          </label>
          <select id="ho-succ" v-model="handoverForm.successorId" class="field-select">
            <option :value="null" disabled>请选择具备资料负责（OWNER）权限的在岗成员</option>
            <option
              v-for="p in authorSuccessorCandidates.filter((x) => x.id !== handoverTarget?.id)"
              :key="p.id"
              :value="p.id"
            >
              {{ p.name }}（{{ p.employeeNo }} · {{ p.department }}）
            </option>
          </select>
        </div>
        <div>
          <label class="field-label" for="ho-reason">
            移交原因 <span class="field-required">*</span>
          </label>
          <textarea
            id="ho-reason"
            v-model="handoverForm.reason"
            class="field-textarea"
            placeholder="请填写离职后资产责任交接说明"
          />
        </div>
      </div>
      <template #footer>
        <button type="button" class="btn btn-secondary" @click="handoverDrawerOpen = false">
          取消
        </button>
        <button
          type="button"
          class="btn btn-primary"
          :disabled="handoverSubmitting"
          @click="handleSubmitHandover"
        >
          {{ handoverSubmitting ? '移交中…' : '确认移交全部活跃资产' }}
        </button>
      </template>
    </SlideDrawer>

    <MemberDetailDrawer
      v-if="detailId"
      :key="detailId"
      :id="detailId"
      @close="router.replace({ path: '/org/members', query: route.query })"
    />
    <RoleGrantDrawer
      v-if="roleTarget && canAssignRoles"
      :key="roleTarget.id"
      :member="roleTarget"
      @close="roleTarget = null"
      @saved="afterRoles"
    />

    <MemberImportDrawer v-if="importOpen" @close="importOpen = false" @committed="afterImport" />
  </div>
</template>

<style scoped>
.member-fields {
  margin: 0;
  padding: 0;
  min-width: 0;
  border: 0;
}
.token-banner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 12px 16px;
  margin-bottom: 14px;
  background: var(--tone-success-bg);
  border: 1px solid var(--tone-success-border);
  border-radius: var(--radius-md);
  color: var(--tone-success-fg);
  font-size: 13px;
}

.toolbar {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 12px 16px;
  margin-bottom: 14px;
  flex-wrap: wrap;
}

.search-w {
  width: 200px;
}

.sel-w {
  width: 132px;
}

.inline-check {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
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
  padding: 11px 14px;
  border-bottom: 1px solid var(--border-subtle);
  vertical-align: middle;
}

.muted {
  font-size: 12px;
  color: var(--ink-muted);
}

.role-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}

.ops {
  display: flex;
  gap: 4px;
  flex-wrap: wrap;
}

.form-stack {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.two-cols {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.pill-picks {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.pick-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 10px;
  border: 1px solid var(--border-default);
  border-radius: var(--radius-sm);
  font-size: 12.5px;
}

.impact-box {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
}

.impact-box > div {
  padding: 10px 12px;
  background: var(--bg-subtle);
  border-radius: var(--radius-sm);
  display: flex;
  justify-content: space-between;
  font-size: 13px;
}

.pending-handover-tag {
  margin-top: 4px;
  font-size: 11.5px;
  font-weight: 600;
  color: var(--tone-warning-fg);
}

.asset-meta-box {
  padding: 10px 12px;
  border-radius: var(--radius-sm);
  background: var(--bg-sidebar);
  border: 1px solid var(--border-subtle);
  font-size: 12.5px;
}

.meta-box-title {
  font-weight: 600;
  color: var(--ink-secondary);
  margin-bottom: 6px;
}

.asset-meta-list {
  margin: 0;
  padding-left: 16px;
  display: flex;
  flex-direction: column;
  gap: 4px;
}
</style>
