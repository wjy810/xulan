<script setup lang="ts">
import { onMounted, onBeforeUnmount, reactive, ref, watch } from 'vue';
import { useRoute } from 'vue-router';
import { Plus, RefreshCw } from 'lucide-vue-next';
import {
  createRole,
  fetchRoles,
  fetchRoleMembers,
  previewRole,
  updateRole,
  type RoleHolder,
  type DefinitionImpact,
} from '@/api/org';
import PaginationBar from '@/components/common/PaginationBar.vue';
import type { PageResponse } from '@/types/api';
import { formatDateTime, formatStatusBadge } from '@/utils/format';
import { requestConfirm } from '@/composables/useConfirm';
import { hydrateSession, hasPermission } from '@/stores/auth';
import { ensureGlobalOptions } from '@/stores/options';
import EmptyState from '@/components/common/EmptyState.vue';
import ErrorBanner from '@/components/common/ErrorBanner.vue';
import PageHeader from '@/components/common/PageHeader.vue';
import SlideDrawer from '@/components/common/SlideDrawer.vue';
import StatusBadge from '@/components/common/StatusBadge.vue';
import { useAsyncState } from '@/composables/useAsyncState';
import { pushToast } from '@/composables/useToast';
import type { RoleItem } from '@/types/domain';
import { formatErrorMessage } from '@/utils/errors';

const ALL_PERMISSIONS = [
  { code: 'org', label: '组织成员维护 (org)' },
  { code: 'assets', label: '资产库查看管理 (assets)' },
  { code: 'author', label: '资料修订与提交 (author)' },
  { code: 'review', label: '技术审核 (review)' },
  { code: 'translate', label: '翻译任务 (translate)' },
  { code: 'proofread', label: '语言校对 (proofread)' },
  { code: 'distribute', label: '分发配置与执行 (distribute)' },
  { code: 'approve', label: '分发审批 (approve)' },
  { code: 'track', label: '进度跟踪与催办 (track)' },
  { code: 'audit', label: '审计日志查看（仅限全企业授权）' },
];

const listState = useAsyncState<RoleItem[]>((l) => l.length === 0);
const drawerOpen = ref(false);
const saving = ref(false);
const form = reactive({
  code: '',
  name: '',
  permissions: [] as string[],
});

const editing = ref<RoleItem | null>(null);
const source = ref('');
const initial = ref('');
const error = ref('');
const review = ref<DefinitionImpact | null>(null);
const holders = useAsyncState<PageResponse<RoleHolder>>((r) => !r.items.length);
const selected = ref<RoleItem | null>(null);
const route = useRoute();
const page = ref(1),
  size = ref(20);
const abort = new AbortController();
onBeforeUnmount(() => abort.abort());
watch(
  form,
  () => {
    review.value = null;
    error.value = '';
  },
  { flush: 'sync' },
);

async function loadRoles(): Promise<void> {
  await listState.execute((signal) => fetchRoles(signal));
}
async function showMembers(role: RoleItem, pageNo = 1) {
  if (selected.value?.id !== role.id) holders.reset();
  selected.value = role;
  page.value = pageNo;
  await holders.execute((signal) => fetchRoleMembers(role.id, pageNo, size.value, signal));
}
function closeMembers() {
  selected.value = null;
  holders.reset();
}
function open(role?: RoleItem, copy = false) {
  editing.value = role && !copy ? role : null;
  source.value = copy && role ? role.name : '';
  form.code = editing.value?.code ?? '';
  form.name = editing.value?.name ?? '';
  form.permissions = role?.permissions.filter((p) => p !== 'admin') ?? [];
  initial.value = JSON.stringify(form);
  drawerOpen.value = true;
}
async function close() {
  if (saving.value) return;
  if (
    JSON.stringify(form) !== initial.value &&
    !(
      await requestConfirm({
        title: '放弃未保存的角色变更？',
        description: '原角色与已有的成员授权保持不变。',
        confirmText: '放弃变更',
      })
    ).confirmed
  )
    return;
  drawerOpen.value = false;
}
function labels(codes: string[]) {
  return codes.map((c) => ALL_PERMISSIONS.find((p) => p.code === c)?.label ?? c).join('、') || '无';
}
async function save(): Promise<void> {
  if (saving.value) return;
  if (!form.code.trim() || !form.name.trim()) {
    error.value = '请填写角色编码与名称';
    return;
  }
  saving.value = true;
  error.value = '';
  try {
    const payload = {
      code: form.code.trim().toUpperCase(),
      name: form.name.trim(),
      permissions: [...form.permissions],
    };
    const role = editing.value;
    if (role) {
      const edit = { ...payload, version: role.version };
      if (!review.value) {
        review.value = await previewRole(role.id, edit, abort.signal);
        return;
      }
      const impact = review.value;
      const decision = await requestConfirm({
        title: '确认更新角色「' + role.name + '」？',
        description: '新增 ' + labels(impact.added) + '。取消 ' + labels(impact.removed) + '。',
        scopeSummary:
          '当前持有人 ' +
          impact.affectedMembers +
          ' 人，覆盖 ' +
          impact.departments.length +
          ' 个部门。',
        impactNote: '下次请求按新权限判断。个人授权的范围、期限及其他来源保持不变。',
        confirmText: '更新角色',
        requireReason: true,
        danger: true,
      });
      if (!decision.confirmed || abort.signal.aborted || !review.value) return;
      await updateRole(role.id, {
        ...edit,
        reason: decision.reason.trim(),
        impactHash: impact.impactHash,
      });
    } else await createRole(payload);
    drawerOpen.value = false;
    pushToast({ tone: 'success', title: role ? '角色权限已更新' : '自定义角色已创建' });
    await Promise.allSettled([loadRoles(), ensureGlobalOptions(true), hydrateSession(true)]);
  } catch (err) {
    review.value = null;
    const f = formatErrorMessage(err);
    error.value = f.message;
    if (f.code === 'ACCESS_DENIED' || f.code === 'UNAUTHORIZED') {
      drawerOpen.value = false;
      listState.reset();
      await loadRoles();
    }
  } finally {
    saving.value = false;
  }
}

onMounted(() => {
  void loadRoles().then(() => {
    const role = listState.data.value?.find((r) => r.id === Number(route?.query?.role));
    if (role?.memberCount != null) void showMembers(role);
  });
});
</script>

<template>
  <div>
    <PageHeader
      title="角色与权限矩阵"
      subtitle="岗位用于业务分发匹配，角色用于操作授权；企业与组织管理员无默认正文阅读权"
      code="A04"
    >
      <template #actions>
        <button type="button" class="btn btn-secondary" @click="loadRoles">
          <RefreshCw :size="15" />
          <span>刷新</span>
        </button>
        <button v-if="hasPermission('admin')" type="button" class="btn btn-primary" @click="open()">
          <Plus :size="15" />
          <span>新建角色</span>
        </button>
      </template>
    </PageHeader>

    <section class="surface-card table-card">
      <ErrorBanner
        v-if="listState.phase.value === 'error' && listState.error.value"
        :message="listState.error.value.message"
        :code="listState.error.value.code"
        :trace-id="listState.error.value.traceId"
        @retry="loadRoles"
      />
      <p v-else-if="listState.phase.value === 'loading'" role="status">正在加载角色…</p>
      <EmptyState
        v-else-if="!listState.data.value || listState.data.value.length === 0"
        title="暂无角色定义"
      />
      <div v-else class="table-scroll">
        <table class="data-table">
          <thead>
            <tr>
              <th>角色编码与名称</th>
              <th>来源</th>
              <th>授予权限码</th>
              <th>持有人</th>
              <th>操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="r in listState.data.value" :key="r.id">
              <td>
                <strong>{{ r.name }}</strong>
                <div class="mono muted">{{ r.code }}</div>
              </td>
              <td>
                <StatusBadge
                  :label="r.builtin ? '系统内置' : '企业自定义'"
                  :tone="r.builtin ? 'info' : 'neutral'"
                  :show-icon="false"
                />
              </td>
              <td>
                <div class="perm-tags">
                  <span v-for="p in r.permissions" :key="p" class="perm-chip mono">{{ p }}</span>
                  <span v-if="r.permissions.length === 0" class="muted">仅通用员工入口</span>
                </div>
              </td>
              <td>
                <button
                  v-if="r.memberCount != null"
                  class="btn btn-ghost btn-sm"
                  @click="showMembers(r)"
                >
                  {{ r.memberCount }} 人
                </button>
                <span v-else>—</span>
              </td>
              <td>
                <div class="perm-tags" v-if="r.memberCount != null">
                  <button class="btn btn-secondary btn-sm" @click="open(r, true)">复制</button>
                  <button v-if="!r.builtin" class="btn btn-secondary btn-sm" @click="open(r)">
                    编辑
                  </button>
                </div>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>

    <SlideDrawer
      :open="drawerOpen"
      :title="editing ? '编辑自定义角色' : source ? '复制角色' : '新建自定义角色'"
      width="540px"
      @close="close"
    >
      <div class="form-stack">
        <p v-if="source" class="muted">
          从「{{ source }}」复制动作。企业管理员权限和成员不会复制。
        </p>
        <div v-if="error" role="alert">{{ error }}</div>
        <div>
          <label class="field-label" for="r-code"
            >角色编码（大写）<span class="field-required">*</span></label
          >
          <input
            id="r-code"
            v-model="form.code"
            :readonly="!!editing"
            :disabled="saving"
            maxlength="40"
            class="field-input mono"
            placeholder="例如 QA_AUDITOR"
          />
        </div>
        <div>
          <label class="field-label" for="r-name"
            >角色名称 <span class="field-required">*</span></label
          >
          <input
            id="r-name"
            v-model="form.name"
            :disabled="saving"
            maxlength="80"
            class="field-input"
            placeholder="例如 质量合规审计员"
          />
        </div>
        <div>
          <span class="field-label">功能权限</span>
          <div class="perm-checks">
            <label v-for="p in ALL_PERMISSIONS" :key="p.code" class="check-row">
              <input
                type="checkbox"
                v-model="form.permissions"
                :value="p.code"
                :disabled="saving"
              />
              <span>{{ p.label }}</span>
            </label>
          </div>
        </div>
        <section v-if="review" role="status">
          <strong>持有人 {{ review.affectedMembers }} 人</strong>
          <p>新增动作 · {{ labels(review.added) }}</p>
          <p>取消动作 · {{ labels(review.removed) }}</p>
          <p>范围覆盖 {{ review.departments.length }} 个部门</p>
          <ul>
            <li v-for="d in review.departments" :key="d.id">
              {{ d.name }} · 在岗 {{ d.people }} 人
            </li>
          </ul>
          <p class="muted">
            统计未到期的在岗持有人，含停用账号。部门人数仅说明覆盖范围，其他授权来源可能仍允许相同操作。
          </p>
        </section>
      </div>
      <template #footer>
        <button type="button" class="btn btn-secondary" :disabled="saving" @click="close">
          取消
        </button>
        <button type="button" class="btn btn-primary" :disabled="saving" @click="save">
          {{ saving ? '处理中…' : editing ? (review ? '确认变更' : '预览影响') : '确认创建' }}
        </button>
      </template>
    </SlideDrawer>
    <SlideDrawer
      v-if="selected"
      open
      :title="selected.name + ' · 角色持有人'"
      subtitle="列出在岗且授权未到期的成员。停用账号不能登录。"
      width="680px"
      @close="closeMembers"
    >
      <ErrorBanner
        v-if="holders.error.value"
        :message="holders.error.value.message"
        :code="holders.error.value.code"
        :trace-id="holders.error.value.traceId"
        @retry="showMembers(selected, page)"
      />
      <p v-else-if="holders.phase.value === 'loading'" role="status">正在加载持有人…</p>
      <EmptyState v-else-if="!holders.data.value?.items.length" title="暂无角色持有人" />
      <div v-else class="form-stack">
        <section v-for="member in holders.data.value.items" :key="member.id">
          <strong>{{ member.name }} · {{ member.employeeNo }}</strong> · {{ member.department }} ·
          {{ formatStatusBadge(member.status).label }}
          <div v-for="grant in member.scopes" :key="grant.scopeId">
            {{ grant.scope }} ·
            {{ grant.expiresAt ? formatDateTime(grant.expiresAt) + ' 到期' : '长期有效' }}
          </div>
        </section>
        <PaginationBar
          :page="page"
          :size="size"
          :total="holders.data.value.total"
          @update:size="size = $event"
          @update:page="showMembers(selected, $event)"
        />
      </div>
    </SlideDrawer>
  </div>
</template>

<style scoped>
.table-card {
  overflow: hidden;
}

.table-scroll {
  overflow-x: auto;
}

.data-table {
  width: 100%;
  border-collapse: collapse;
  min-width: 640px;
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

.perm-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
}

.perm-chip {
  font-size: 11.5px;
  padding: 2px 7px;
  border-radius: 4px;
  background: var(--bg-subtle);
  border: 1px solid var(--border-subtle);
  color: var(--ink-primary);
}

.form-stack {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.perm-checks {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.check-row {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
}
</style>
