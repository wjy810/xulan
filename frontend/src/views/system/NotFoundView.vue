<script setup lang="ts">
import { Compass } from 'lucide-vue-next';
</script>

<template>
  <div class="sys-wrap surface-card">
    <Compass :size="34" class="sys-icon" />
    <h1>未找到对应页面</h1>
    <p>访问的地址不存在或已被调整，请从工作台或左侧导航进入。</p>
    <RouterLink to="/home" class="btn btn-primary">返回工作台</RouterLink>
  </div>
</template>

<style scoped>
.sys-wrap {
  max-width: 520px;
  margin: 48px auto;
  padding: 36px 28px;
  text-align: center;
}

.sys-icon {
  color: var(--ink-muted);
}

h1 {
  margin: 12px 0 8px;
  font-size: 18px;
}

p {
  margin: 0 0 20px;
  font-size: 13.5px;
  color: var(--ink-secondary);
}
</style>
