<script setup lang="ts">
import { ref } from 'vue';
import { useRoute } from 'vue-router';
import { BookOpen, CheckSquare, Inbox, LayoutDashboard } from 'lucide-vue-next';
import SidebarNav from '@/components/layout/SidebarNav.vue';
import TopBar from '@/components/layout/TopBar.vue';

const route = useRoute();
const mobileNavOpen = ref(false);
</script>

<template>
  <div class="app-shell">
    <aside class="app-sidebar-desktop">
      <SidebarNav />
    </aside>

    <div class="app-main-column">
      <TopBar @open-mobile-nav="mobileNavOpen = true" />
      <main class="app-content">
        <RouterView />
      </main>
    </div>

    <div
      v-if="mobileNavOpen"
      class="mobile-drawer-backdrop"
      role="dialog"
      aria-modal="true"
      aria-label="移动导航菜单"
      @click.self="mobileNavOpen = false"
    >
      <aside class="mobile-drawer-panel">
        <SidebarNav @navigate="mobileNavOpen = false" />
      </aside>
    </div>

    <nav class="mobile-bottom-nav" aria-label="移动端快捷入口">
      <RouterLink to="/home" class="mobile-tab" :class="{ 'is-active': route.path === '/home' }">
        <LayoutDashboard :size="18" />
        <span>工作台</span>
      </RouterLink>
      <RouterLink
        to="/inbox"
        class="mobile-tab"
        :class="{ 'is-active': route.path.startsWith('/inbox') }"
      >
        <Inbox :size="18" />
        <span>收件箱</span>
      </RouterLink>
      <RouterLink
        to="/my/assets"
        class="mobile-tab"
        :class="{ 'is-active': route.path === '/my/assets' }"
      >
        <BookOpen :size="18" />
        <span>我的资料</span>
      </RouterLink>
      <RouterLink
        to="/me/receipts"
        class="mobile-tab"
        :class="{ 'is-active': route.path === '/me/receipts' }"
      >
        <CheckSquare :size="18" />
        <span>签收记录</span>
      </RouterLink>
    </nav>
  </div>
</template>

<style scoped>
.mobile-tab {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 3px;
  font-size: 11px;
  color: var(--ink-muted);
}

.mobile-tab.is-active {
  color: var(--accent);
  font-weight: 600;
}
</style>
