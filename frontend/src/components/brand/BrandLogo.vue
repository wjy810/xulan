<script setup lang="ts">
withDefaults(
  defineProps<{
    compact?: boolean;
    showSubtitle?: boolean;
    size?: 'sm' | 'md' | 'lg';
  }>(),
  {
    compact: false,
    showSubtitle: false,
    size: 'md',
  },
);
</script>

<template>
  <div class="brand-logo" :class="[`size-${size}`, { 'is-compact': compact }]">
    <span class="brand-mark" aria-hidden="true">
      <svg viewBox="0 0 36 36" fill="none" xmlns="http://www.w3.org/2000/svg">
        <defs>
          <linearGradient
            id="xulan-bg"
            x1="3"
            y1="2"
            x2="33"
            y2="34"
            gradientUnits="userSpaceOnUse"
          >
            <stop offset="0%" stop-color="#1E2B4A" />
            <stop offset="100%" stop-color="#28357A" />
          </linearGradient>
          <linearGradient
            id="xulan-wave-a"
            x1="7"
            y1="12"
            x2="29"
            y2="16"
            gradientUnits="userSpaceOnUse"
          >
            <stop offset="0%" stop-color="#A5B4FC" />
            <stop offset="100%" stop-color="#6366F1" />
          </linearGradient>
          <linearGradient
            id="xulan-wave-b"
            x1="7"
            y1="20"
            x2="29"
            y2="24"
            gradientUnits="userSpaceOnUse"
          >
            <stop offset="0%" stop-color="#EEF2FF" />
            <stop offset="100%" stop-color="#C7D2FE" />
          </linearGradient>
        </defs>
        <rect x="1" y="1" width="34" height="34" rx="9" fill="url(#xulan-bg)" />
        <rect
          x="1.5"
          y="1.5"
          width="33"
          height="33"
          rx="8.5"
          stroke="rgba(255,255,255,0.14)"
          stroke-width="1"
        />
        <!-- 序：有序层级刻度 -->
        <path
          d="M8.5 13.5C12.2 10.4 16.4 10.4 20.1 13.5C22.4 15.4 24.8 15.7 27.5 14.1"
          stroke="url(#xulan-wave-a)"
          stroke-width="2.4"
          stroke-linecap="round"
        />
        <!-- 澜：清晰流转波纹 -->
        <path
          d="M8.5 20.4C12.3 17.2 16.7 17.2 20.5 20.4C22.7 22.3 25 22.5 27.5 21.1"
          stroke="url(#xulan-wave-b)"
          stroke-width="2.4"
          stroke-linecap="round"
        />
        <path
          d="M11 26.1H21.2"
          stroke="rgba(199,210,254,0.52)"
          stroke-width="1.8"
          stroke-linecap="round"
        />
        <!-- 精准投递锚点 -->
        <circle cx="26.2" cy="10.8" r="2.2" fill="#818CF8" />
        <circle cx="26.2" cy="10.8" r="1" fill="#FFFFFF" />
      </svg>
    </span>
    <span v-if="!compact" class="brand-text">
      <span class="brand-title">序澜</span>
      <span v-if="showSubtitle" class="brand-subtitle">资产管理与分发平台</span>
    </span>
  </div>
</template>

<style scoped>
.brand-logo {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  user-select: none;
}

.brand-mark {
  display: inline-flex;
  flex-shrink: 0;
}

.brand-mark svg {
  width: 32px;
  height: 32px;
  display: block;
}

.size-sm .brand-mark svg {
  width: 28px;
  height: 28px;
}

.size-lg .brand-mark svg {
  width: 38px;
  height: 38px;
}

.brand-text {
  display: flex;
  flex-direction: column;
  line-height: 1.15;
}

.brand-title {
  font-size: 16px;
  font-weight: 700;
  letter-spacing: 0.04em;
  color: var(--ink-primary);
}

.size-lg .brand-title {
  font-size: 20px;
}

.brand-subtitle {
  margin-top: 2px;
  font-size: 11.5px;
  color: var(--ink-muted);
  letter-spacing: 0.01em;
}
</style>
