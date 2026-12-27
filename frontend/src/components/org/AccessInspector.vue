<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import {
  type AccessEvidence,
  type EvidenceAction,
  type EvidenceRevision,
  fetchAccessEvidence,
  fetchEvidenceRevisions,
} from '@/api/org';
import type { PageResponse } from '@/types/api';
import { formatDateTime, formatLanguageLabel, formatStatusBadge } from '@/utils/format';
import { useAsyncState } from '@/composables/useAsyncState';
import PaginationBar from '@/components/common/PaginationBar.vue';
import ErrorBanner from '@/components/common/ErrorBanner.vue';

const props = defineProps<{ memberId: number }>();
const emit = defineEmits<{ denied: [] }>();
const choices: Record<EvidenceAction, string> = {
  WORK_READ: '查看工作阅读件',
  COMMENT: '添加普通批注',
  EDIT: '编辑这份草稿',
  SOURCE_DOWNLOAD: '下载工作源稿',
  FORMAL_READ: '阅读正式收件',
  FORMAL_DOWNLOAD: '下载正式阅读件',
};
const states: Record<string, string> = {
  ACTIVE: '有效',
  EXPIRED: '已到期',
  REVOKED: '已撤销',
  ARCHIVED: '已归档',
  UNAVAILABLE: '文件不可用',
  REPLACED: '已换版',
  DISABLED: '已停用',
};
const revisions = useAsyncState<PageResponse<EvidenceRevision>>();
const decision = useAsyncState<AccessEvidence>();
const results = computed(() => revisions.data.value);
const evidence = computed(() => decision.data.value);
const query = ref('');
const revision = ref<number | null>(null);
const action = ref<EvidenceAction>('WORK_READ');
const size = ref(20),
  page = ref(1);
watch([revision, action], () => decision.reset(), { flush: 'sync' });
watch(
  query,
  () => {
    revisions.reset();
    revision.value = null;
    decision.reset();
  },
  { flush: 'sync' },
);
function denied(code?: string) {
  if (code === 'ACCESS_DENIED' || code === 'LOGIN_REQUIRED') emit('denied');
}
async function search(n = 1) {
  page.value = n;
  revision.value = null;
  decision.reset();
  await revisions.execute((sig) =>
    fetchEvidenceRevisions(props.memberId, query.value, n, size.value, sig),
  );
  denied(revisions.error.value?.code);
}
async function explain() {
  const chosen = revision.value;
  if (!chosen) return;
  decision.reset();
  await decision.execute((sig) => fetchAccessEvidence(props.memberId, chosen, action.value, sig));
  denied(decision.error.value?.code);
}
function end(value: string | null) {
  return value ? formatDateTime(value) + ' 到期' : '未设置到期日';
}
onMounted(() => search());
</script>

<template>
  <div class="inspect">
    <form @submit.prevent="search()">
      <label
        >资产编号<input
          v-model="query"
          class="field-input"
          placeholder="按资产编号查找修订"
          maxlength="80"
      /></label>
      <button class="btn btn-secondary btn-sm" :disabled="revisions.phase.value === 'loading'">
        查找修订
      </button>
    </form>
    <ErrorBanner
      v-if="revisions.error.value"
      :code="revisions.error.value.code"
      :message="revisions.error.value.message"
      @retry="search(page)"
    />
    <span v-else-if="revisions.phase.value === 'loading'" role="status">正在查找修订…</span>
    <template v-else-if="results?.items.length">
      <label
        >资产与修订
        <select v-model="revision" class="field-select">
          <option :value="null" disabled>请选择具体修订</option>
          <option v-for="r in results.items" :key="r.id" :value="r.id">
            {{ r.code }} · {{ r.number != null ? 'V' + r.number : '草稿 #' + r.id }} ·
            {{ formatLanguageLabel(r.language) }} · {{ formatStatusBadge(r.status).label }}
          </option>
        </select>
      </label>
      <PaginationBar
        v-if="results.total > size || page > 1"
        :page="page"
        :size="size"
        :total="results.total"
        @update:size="size = $event"
        @update:page="search"
      />
      <form @submit.prevent="explain">
        <label
          >核对动作
          <select v-model="action" class="field-select">
            <option v-for="(label, key) in choices" :key="key" :value="key">{{ label }}</option>
          </select>
        </label>
        <button
          class="btn btn-primary btn-sm"
          :disabled="!revision || decision.phase.value === 'loading'"
        >
          核对权限
        </button>
      </form>
    </template>
    <span v-else-if="results">没有匹配的修订</span>
    <ErrorBanner
      v-if="decision.error.value"
      :code="decision.error.value.code"
      :message="decision.error.value.message"
      @retry="explain"
    />
    <span v-else-if="decision.phase.value === 'loading'" role="status">正在核对授权…</span>
    <section v-else-if="evidence" aria-live="polite">
      <strong>{{ evidence.allowed ? '允许' : '不允许' }} · {{ choices[evidence.action] }}</strong>
      <p>{{ evidence.reason }}</p>
      <small
        >核对时间
        {{
          formatDateTime(evidence.checkedAt)
        }}。仅说明访问依据，本次查询不产生阅读或签收记录。</small
      >
      <h4>角色和任务</h4>
      <p v-if="!evidence.active">成员账号当前不可用，以下来源均不能用于访问。</p>
      <p v-if="evidence.owner">当前资料责任人</p>
      <p v-if="evidence.reviewer">已指派本修订的技术审核</p>
      <p v-if="evidence.languageTask">有本修订的译校任务</p>
      <div v-for="role in evidence.roles" :key="role.id + '-' + role.scopeId">
        <RouterLink :to="{ name: 'roles', query: { role: role.id } }">{{ role.name }}</RouterLink> ·
        {{ role.scope }} · {{ end(role.expiresAt) }} ·
        {{ role.expired ? '已到期' : role.coversAsset ? '覆盖资产归属部门' : '不覆盖资产归属部门' }}
        <p>动作 · {{ role.permissions.join('、') || '仅员工入口' }}</p>
      </div>
      <p v-if="!evidence.roles.length">没有角色授权</p>
      <h4>工作区共享</h4>
      <template v-if="evidence.share">
        <p>
          {{ states[evidence.share.status] || evidence.share.status }} ·
          {{ end(evidence.share.expiresAt) }}
        </p>
        <p>
          查看工作阅读件 <span v-if="evidence.share.canEdit">· 编辑草稿 </span
          ><span v-if="evidence.share.canComment">· 批注 </span
          ><span v-if="evidence.share.canDownload">· 下载源稿</span>
        </p>
      </template>
      <p v-else>没有直接共享</p>
      <h4>正式分发来源</h4>
      <p v-if="!evidence.formal.length">这次修订没有正式收件记录</p>
      <div v-for="(line, i) in evidence.formal" :key="i">
        <RouterLink v-if="line.canVisit" :to="'/distribution/batches/' + line.batchId">{{
          line.batchCode
        }}</RouterLink>
        <span v-else>{{ line.batchCode }}</span>
        · {{ line.device }} · {{ formatLanguageLabel(line.language) }} ·
        {{ states[line.access] || line.access }} · {{ end(line.endsAt) }} ·
        {{ line.allowDownload ? '允许下载' : '禁止下载' }}
      </div>
    </section>
  </div>
</template>

<style scoped>
.inspect {
  display: grid;
  gap: 12px;
  margin-top: 12px;
  padding: 14px;
  background: var(--bg-subtle);
  border-radius: 8px;
}
form {
  display: flex;
  align-items: end;
  flex-wrap: wrap;
  gap: 8px;
}
label {
  flex: 1;
  min-width: 0;
}
h4 {
  margin: 12px 0 5px;
}
p {
  margin: 2px 0;
}
small {
  color: var(--ink-muted);
}
</style>
