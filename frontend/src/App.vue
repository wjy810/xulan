<script setup lang="ts">
import { onBeforeUnmount, ref } from 'vue';
import { useRouter } from 'vue-router';
import ConfirmDialog from '@/components/common/ConfirmDialog.vue';
import ToastHost from '@/components/common/ToastHost.vue';

const router = useRouter();
const failed = ref(false);
const removeError = router.onError(() => {
  failed.value = true;
});
const removeAfter = router.afterEach((_to, _from, error) => {
  if (!error) failed.value = false;
});
onBeforeUnmount(() => {
  removeError();
  removeAfter();
});
</script>

<template>
  <div v-if="failed" class="route-error" role="alert">
    页面加载中断，请检查网络后<a href="">重新加载</a>。
  </div>
  <RouterView v-slot="{ Component }">
    <component :is="Component" v-if="Component" />
    <main v-else-if="!failed" class="route-loading" role="status">
      <strong>序澜</strong>
      <span>正在核对登录状态并打开页面…</span>
      <a href="">重新加载</a>
    </main>
  </RouterView>
  <ConfirmDialog />
  <ToastHost />
</template>

<style scoped>
.route-loading {
  display: flex;
  flex-wrap: wrap;
  gap: 14px;
  justify-content: center;
  align-items: center;
  min-height: 60vh;
  color: var(--ink-secondary);
}
.route-loading strong {
  color: var(--accent);
  font-size: 21px;
}
.route-error {
  padding: 14px;
  background: var(--tone-warning-bg);
  color: var(--tone-warning-fg);
  text-align: center;
}
</style>
