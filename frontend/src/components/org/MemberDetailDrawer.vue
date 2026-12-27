<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import {
  fetchMemberDetail,
  fetchMemberHistory,
  fetchMemberImpact,
  type MemberImpactDetail,
  type MemberEvent,
} from '@/api/org';
import type { MemberItem } from '@/types/domain';
import type { PageResponse } from '@/types/api';
import SlideDrawer from '@/components/common/SlideDrawer.vue';
import PaginationBar from '@/components/common/PaginationBar.vue';
import ErrorBanner from '@/components/common/ErrorBanner.vue';
import AccessInspector from './AccessInspector.vue';
import { useAsyncState } from '@/composables/useAsyncState';
import { hasPermission } from '@/stores/auth';
import {
  formatDateTime,
  formatLanguageLabel,
  formatRoleLabel,
  formatStatusBadge,
} from '@/utils/format';

const props = defineProps<{ id: number }>();
const emit = defineEmits<{ close: [] }>();
const profile = useAsyncState<{ member: MemberItem; impact: MemberImpactDetail }>();
const events = useAsyncState<PageResponse<MemberEvent>>();
const info = computed(() => profile.data.value?.member);
const impact = computed(() => profile.data.value?.impact);
const history = computed(() => events.data.value);
const size = ref(20);
const page = ref(1);
const inspect = ref(false);
function clearRestricted() {
  profile.reset();
  events.reset();
  inspect.value = false;
  emit('close');
}
async function loadEvents(next = 1) {
  page.value = next;
  await events.execute((signal) => fetchMemberHistory(props.id, next, size.value, signal));
  if (
    events.error.value &&
    ['ACCESS_DENIED', 'NOT_FOUND', 'LOGIN_REQUIRED'].includes(events.error.value.code)
  )
    clearRestricted();
}
async function load() {
  inspect.value = false;
  events.reset();
  const result = await profile.execute(async (signal) => {
    const [member, impact] = await Promise.all([
      fetchMemberDetail(props.id, signal),
      fetchMemberImpact(props.id, signal),
    ]);
    return { member, impact };
  });
  if (result) await loadEvents();
}
onMounted(load);
</script>

<template>
  <SlideDrawer
    open
    :title="info ? info.name + ' · ' + info.employeeNo : '成员详情'"
    width="720px"
    @close="emit('close')"
  >
    <ErrorBanner
      v-if="profile.error.value"
      :message="profile.error.value.message"
      :code="profile.error.value.code"
      :trace-id="profile.error.value.traceId"
      @retry="load"
    />
    <p v-else-if="profile.phase.value === 'loading'" role="status">正在加载成员详情…</p>
    <div v-else-if="info && impact" class="details">
      <section>
        <h3>基本资料</h3>
        <p>
          {{ info.department }} · {{ info.job }} ·
          {{ info.employed ? formatStatusBadge(info.status).label : '已离职' }}
        </p>
        <p>
          {{ info.region || '地区待补充' }} · {{ formatLanguageLabel(info.language) }} · 主管
          {{ info.manager || '未指定' }}
        </p>
        <p>服务设备 · {{ info.devices.join('、') || '未登记' }}</p>
        <p>业务角色 · {{ info.roles.map(formatRoleLabel).join('、') || '无' }}</p>
      </section>
      <section>
        <h3>负责资产与待办</h3>
        <p>
          在管资产 {{ impact.assets }} 项 · 待审核 {{ impact.approvals }} 项 · 译校任务
          {{ impact.translations }} 项 · 未结批次 {{ impact.batches }} 项
        </p>
        <ul v-if="impact.assetList?.length">
          <li v-for="asset in impact.assetList" :key="asset.id">
            {{ asset.code }} · {{ asset.title }} · {{ asset.department }}
          </li>
        </ul>
        <p v-if="impact.restrictedAssets">
          另有 {{ impact.restrictedAssets }} 项超出管理范围，仅显示数量。
        </p>
      </section>
      <section>
        <h3>直接授权</h3>
        <p>工作区共享 {{ impact.shares }} 项 · 正式授权 {{ impact.grants }} 项</p>
        <button
          v-if="hasPermission('admin')"
          class="btn btn-secondary btn-sm"
          :aria-expanded="inspect"
          @click="inspect = !inspect"
        >
          {{ inspect ? '收起权限解释' : '查看权限解释' }}
        </button>
        <AccessInspector v-if="inspect" :member-id="id" @denied="clearRestricted" />
      </section>
      <section>
        <h3>变更历史</h3>
        <ErrorBanner
          v-if="events.error.value"
          :message="events.error.value.message"
          :code="events.error.value.code"
          :trace-id="events.error.value.traceId"
          @retry="loadEvents(page)"
        />
        <p v-else-if="events.phase.value === 'loading'" role="status">正在加载变更记录…</p>
        <template v-else-if="history?.items.length">
          <article v-for="event in history.items" :key="event.id">
            <strong>{{ event.action }}</strong> · {{ formatDateTime(event.createdAt) }}
            <span v-if="event.actor">· {{ event.actor }}</span>
            <p v-if="event.detail">{{ event.detail }}</p>
            <p v-if="event.reason">原因 · {{ event.reason }}</p>
          </article>
          <PaginationBar
            :page="history.page"
            :size="size"
            :total="history.total"
            @update:size="size = $event"
            @update:page="loadEvents"
          />
        </template>
        <p v-else>暂无变更记录</p>
      </section>
    </div>
  </SlideDrawer>
</template>

<style scoped>
.details {
  font-size: 14px;
  line-height: 1.6;
  overflow-wrap: anywhere;
}
.details h3 {
  font-size: 15px;
  margin: 0 0 8px;
}
.details p {
  margin: 4px 0;
}
.details section + section {
  border-top: 1px solid var(--border-subtle);
  padding-top: 16px;
  margin-top: 16px;
}
.details article {
  padding: 8px 0;
}
</style>
