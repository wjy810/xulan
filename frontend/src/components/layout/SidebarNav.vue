<script setup lang="ts">
import { computed, type Component } from 'vue';
import { useRoute } from 'vue-router';
import {
  Activity,
  AlertTriangle,
  Archive,
  BarChart3,
  BookOpen,
  Building2,
  CheckSquare,
  FolderKanban,
  HardDrive,
  Inbox,
  Languages,
  LayoutDashboard,
  ListTodo,
  Send,
  Settings,
  ShieldCheck,
  SlidersHorizontal,
  Stamp,
  Users,
} from 'lucide-vue-next';
import BrandLogo from '@/components/brand/BrandLogo.vue';
import { NAV_GROUPS, type NavItemConfig } from '@/router/navConfig';
import { hasAnyPermission, useAuth } from '@/stores/auth';

const emit = defineEmits<{
  navigate: [];
}>();

const route = useRoute();
const { user } = useAuth();

const ICON_MAP: Record<NavItemConfig['icon'], Component> = {
  home: LayoutDashboard,
  tasks: ListTodo,
  inbox: Inbox,
  book: BookOpen,
  check: CheckSquare,
  folder: FolderKanban,
  files: HardDrive,
  archive: Archive,
  languages: Languages,
  stamp: Stamp,
  sliders: SlidersHorizontal,
  send: Send,
  chart: BarChart3,
  alert: AlertTriangle,
  users: Users,
  building: Building2,
  shield: ShieldCheck,
  activity: Activity,
  settings: Settings,
};

const visibleGroups = computed(() =>
  NAV_GROUPS.map((group) => ({
    ...group,
    items: group.items.filter((item) => hasAnyPermission(item.permissions)),
  })).filter((group) => group.items.length > 0),
);

function isActive(item: NavItemConfig): boolean {
  if (item.to === '/assets') {
    return (
      route.path === '/assets' ||
      (route.path.startsWith('/assets/') && !route.path.startsWith('/assets/archive'))
    );
  }
  if (item.matchPrefix) {
    return route.path === item.to || route.path.startsWith(`${item.matchPrefix}/`);
  }
  return route.path === item.to;
}
</script>

<template>
  <div class="sidebar-inner">
    <div class="sidebar-brand">
      <RouterLink to="/home" class="brand-link" @click="emit('navigate')">
        <BrandLogo show-subtitle size="sm" />
      </RouterLink>
    </div>

    <div v-if="user" class="tenant-pill">
      <span class="tenant-dot" aria-hidden="true" />
      <span class="tenant-name">{{ user.tenantName }}</span>
      <span class="tenant-code mono">{{ user.tenantCode }}</span>
    </div>

    <nav class="sidebar-nav" aria-label="主业务导航">
      <div v-for="group in visibleGroups" :key="group.id" class="nav-group">
        <div class="nav-group-title">{{ group.title }}</div>
        <ul class="nav-list">
          <li v-for="item in group.items" :key="item.id">
            <RouterLink
              :to="item.to"
              class="nav-item"
              :class="{ 'is-active': isActive(item) }"
              @click="emit('navigate')"
            >
              <component :is="ICON_MAP[item.icon]" :size="16" class="nav-icon" aria-hidden="true" />
              <span class="nav-label">{{ item.label }}</span>
            </RouterLink>
          </li>
        </ul>
      </div>
    </nav>
  </div>
</template>

<style scoped>
.sidebar-inner {
  display: flex;
  flex-direction: column;
  height: 100%;
  padding: 14px 12px 20px;
}

.sidebar-brand {
  padding: 2px 6px 12px;
}

.brand-link {
  display: inline-flex;
  color: inherit;
}

.tenant-pill {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 10px;
  margin-bottom: 14px;
  border-radius: var(--radius-sm);
  background: var(--bg-subtle);
  border: 1px solid var(--border-subtle);
}

.tenant-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--accent);
  flex-shrink: 0;
}

.tenant-name {
  flex: 1 1 auto;
  min-width: 0;
  font-size: 12.5px;
  font-weight: 600;
  color: var(--ink-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.tenant-code {
  font-size: 11px;
  color: var(--ink-muted);
}

.sidebar-nav {
  flex: 1 1 auto;
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.nav-group-title {
  padding: 0 10px 5px;
  font-size: 11.5px;
  font-weight: 600;
  letter-spacing: 0.03em;
  color: var(--ink-muted);
}

.nav-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.nav-item {
  display: flex;
  align-items: center;
  gap: 9px;
  padding: 8px 10px;
  border-radius: var(--radius-sm);
  color: var(--ink-secondary);
  font-size: 13.5px;
  font-weight: 500;
  transition:
    background-color 0.12s ease,
    color 0.12s ease;
}

.nav-item:hover {
  background: var(--bg-hover);
  color: var(--ink-primary);
}

.nav-item.is-active {
  background: var(--accent-soft);
  color: var(--accent);
  font-weight: 600;
}

.nav-icon {
  flex-shrink: 0;
  opacity: 0.85;
}

.nav-item.is-active .nav-icon {
  opacity: 1;
}
</style>
