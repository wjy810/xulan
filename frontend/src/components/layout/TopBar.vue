<script setup lang="ts">
import { computed, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { Bell, ChevronDown, LogOut, Menu, Settings } from 'lucide-vue-next';
import { useAuth } from '@/stores/auth';
import { clearGlobalOptions } from '@/stores/options';
import { formatRoleLabel } from '@/utils/format';

defineEmits<{
  openMobileNav: [];
}>();

const route = useRoute();
const router = useRouter();
const { user, logout } = useAuth();
const menuOpen = ref(false);
const loggingOut = ref(false);

const pageTitle = computed(() => (route.meta.title as string) || '工作台');
const groupTitle = computed(() => (route.meta.group as string) || '序澜平台');

const userInitial = computed(() => {
  const name = user.value?.name?.trim();
  return name ? name.slice(0, 1) : '用';
});

const roleText = computed(() => {
  const roles = user.value?.roles ?? [];
  if (roles.length === 0) return '员工';
  return (
    roles.slice(0, 2).map(formatRoleLabel).join(' · ') +
    (roles.length > 2 ? ` +${roles.length - 2}` : '')
  );
});

async function handleLogout(): Promise<void> {
  if (loggingOut.value) return;
  loggingOut.value = true;
  menuOpen.value = false;
  try {
    await logout();
    clearGlobalOptions();
    await router.replace({ path: '/login' });
  } finally {
    loggingOut.value = false;
  }
}
</script>

<template>
  <header class="app-topbar">
    <div class="topbar-left">
      <button
        type="button"
        class="btn btn-ghost btn-sm mobile-menu-btn"
        aria-label="打开导航菜单"
        @click="$emit('openMobileNav')"
      >
        <Menu :size="18" />
      </button>
      <div class="breadcrumb">
        <span class="crumb-group">{{ groupTitle }}</span>
        <span class="crumb-sep" aria-hidden="true">/</span>
        <span class="crumb-current">{{ pageTitle }}</span>
      </div>
    </div>

    <div class="topbar-right">
      <RouterLink
        to="/tasks?tab=messages"
        class="btn btn-ghost btn-sm icon-link"
        title="待办与消息"
      >
        <Bell :size="16" />
        <span class="hide-xs">消息</span>
      </RouterLink>

      <div v-if="user" class="user-menu-wrap">
        <button
          type="button"
          class="user-trigger"
          :aria-expanded="menuOpen"
          @click="menuOpen = !menuOpen"
        >
          <span class="user-avatar" aria-hidden="true">{{ userInitial }}</span>
          <span class="user-meta hide-xs">
            <span class="user-name">{{ user.name }}</span>
            <span class="user-role">{{ user.department }} · {{ roleText }}</span>
          </span>
          <ChevronDown :size="14" class="chevron" />
        </button>

        <div v-if="menuOpen" class="user-dropdown" role="menu">
          <div class="dropdown-head">
            <div class="dd-name">{{ user.name }}</div>
            <div class="dd-sub mono">{{ user.tenantName }} · {{ user.employeeNo }}</div>
            <div class="dd-roles">
              <span v-for="r in user.roles" :key="r" class="dd-role-chip">
                {{ formatRoleLabel(r) }}
              </span>
            </div>
          </div>
          <div class="dropdown-actions">
            <RouterLink
              to="/settings/profile"
              class="dd-item"
              role="menuitem"
              @click="menuOpen = false"
            >
              <Settings :size="15" />
              <span>账户与时区设置</span>
            </RouterLink>
            <button
              type="button"
              class="dd-item is-danger"
              role="menuitem"
              :disabled="loggingOut"
              @click="handleLogout"
            >
              <LogOut :size="15" />
              <span>{{ loggingOut ? '正在退出…' : '退出登录' }}</span>
            </button>
          </div>
        </div>
      </div>
    </div>
  </header>
</template>

<style scoped>
.topbar-left {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
}

.mobile-menu-btn {
  display: none;
  padding: 0 7px;
}

.breadcrumb {
  display: flex;
  align-items: center;
  gap: 7px;
  font-size: 13.5px;
  min-width: 0;
}

.crumb-group {
  color: var(--ink-muted);
  white-space: nowrap;
}

.crumb-sep {
  color: var(--border-strong);
}

.crumb-current {
  color: var(--ink-primary);
  font-weight: 600;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.topbar-right {
  display: flex;
  align-items: center;
  gap: 10px;
}

.icon-link {
  color: var(--ink-secondary);
}

.user-menu-wrap {
  position: relative;
}

.user-trigger {
  display: inline-flex;
  align-items: center;
  gap: 9px;
  padding: 4px 8px 4px 5px;
  border-radius: var(--radius-sm);
  border: 1px solid transparent;
  background: transparent;
  text-align: left;
  transition:
    background-color 0.14s ease,
    border-color 0.14s ease;
}

.user-trigger:hover {
  background: var(--bg-subtle);
  border-color: var(--border-subtle);
}

.user-avatar {
  width: 30px;
  height: 30px;
  border-radius: 8px;
  background: linear-gradient(135deg, #1e2b4a, #4338ca);
  color: #ffffff;
  font-size: 13px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.user-meta {
  display: flex;
  flex-direction: column;
  line-height: 1.2;
}

.user-name {
  font-size: 13px;
  font-weight: 600;
  color: var(--ink-primary);
}

.user-role {
  font-size: 11px;
  color: var(--ink-muted);
}

.chevron {
  color: var(--ink-muted);
}

.user-dropdown {
  position: absolute;
  top: calc(100% + 6px);
  right: 0;
  width: 260px;
  background: var(--bg-surface);
  border: 1px solid var(--border-default);
  border-radius: var(--radius-md);
  box-shadow: var(--shadow-md);
  overflow: hidden;
  z-index: 30;
}

.dropdown-head {
  padding: 12px 14px;
  background: var(--bg-sidebar);
  border-bottom: 1px solid var(--border-subtle);
}

.dd-name {
  font-size: 14px;
  font-weight: 600;
  color: var(--ink-primary);
}

.dd-sub {
  margin-top: 2px;
  font-size: 11.5px;
  color: var(--ink-muted);
}

.dd-roles {
  margin-top: 8px;
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}

.dd-role-chip {
  font-size: 11px;
  padding: 1px 7px;
  border-radius: var(--radius-pill);
  background: var(--accent-soft);
  color: var(--accent);
  font-weight: 500;
}

.dropdown-actions {
  padding: 6px;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.dd-item {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 10px;
  border: none;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--ink-primary);
  font-size: 13px;
  text-align: left;
}

.dd-item:hover {
  background: var(--bg-hover);
}

.dd-item.is-danger {
  color: var(--tone-danger-fg);
}

@media (max-width: 960px) {
  .mobile-menu-btn {
    display: inline-flex;
  }
}

@media (max-width: 600px) {
  .hide-xs {
    display: none;
  }

  .crumb-group,
  .crumb-sep {
    display: none;
  }
}
</style>
