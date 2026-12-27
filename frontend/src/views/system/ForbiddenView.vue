<script setup lang="ts">
import { ShieldAlert } from 'lucide-vue-next';
</script>

<template>
  <div class="sys-wrap surface-card">
    <ShieldAlert :size="34" class="sys-icon" />
    <h1>当前账号无权访问该页面</h1>
    <p>系统按企业、角色与数据范围核验权限，受限内容已自动隐藏。如有业务需要，请联系企业管理员。</p>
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
  color: var(--tone-warning-fg);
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
