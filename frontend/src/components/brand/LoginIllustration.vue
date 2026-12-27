<script setup lang="ts">
// 原创矢量拓扑构图：表达“单一资产源稿 → 多版本与多语种审校 → 逐人受控分发与回执追溯”
</script>

<template>
  <svg
    class="login-illustration"
    viewBox="0 0 560 400"
    fill="none"
    xmlns="http://www.w3.org/2000/svg"
    role="img"
    aria-label="C200 手册按机型换版和按语种分发示例"
  >
    <defs>
      <linearGradient
        id="panel-glow"
        x1="40"
        y1="20"
        x2="520"
        y2="380"
        gradientUnits="userSpaceOnUse"
      >
        <stop offset="0%" stop-color="#4338CA" stop-opacity="0.14" />
        <stop offset="55%" stop-color="#6366F1" stop-opacity="0.06" />
        <stop offset="100%" stop-color="#1E2B4A" stop-opacity="0.02" />
      </linearGradient>
      <linearGradient
        id="flow-line-main"
        x1="168"
        y1="168"
        x2="365"
        y2="128"
        gradientUnits="userSpaceOnUse"
      >
        <stop offset="0%" stop-color="#4338CA" stop-opacity="0.35" />
        <stop offset="100%" stop-color="#4338CA" stop-opacity="0.92" />
      </linearGradient>
      <linearGradient
        id="flow-line-sub"
        x1="168"
        y1="210"
        x2="365"
        y2="255"
        gradientUnits="userSpaceOnUse"
      >
        <stop offset="0%" stop-color="#64748B" stop-opacity="0.28" />
        <stop offset="100%" stop-color="#047857" stop-opacity="0.72" />
      </linearGradient>
      <filter id="card-shadow" x="-10%" y="-10%" width="120%" height="128%">
        <feDropShadow dx="0" dy="8" stdDeviation="10" flood-color="#162038" flood-opacity="0.08" />
      </filter>
    </defs>

    <!-- 背景精密坐标网格 -->
    <rect x="8" y="8" width="544" height="384" rx="20" fill="url(#panel-glow)" />
    <g stroke="#CBD5E1" stroke-opacity="0.42" stroke-width="1">
      <path
        d="M56 36V364M140 36V364M224 36V364M308 36V364M392 36V364M476 36V364"
        stroke-dasharray="2 6"
      />
      <path d="M36 92H524M36 176H524M36 260H524M36 344H524" stroke-dasharray="2 6" />
    </g>

    <!-- 贝塞尔流转连线：受控路径 -->
    <path
      d="M210 156 C 266 156, 282 108, 342 108"
      stroke="url(#flow-line-main)"
      stroke-width="2"
      stroke-linecap="round"
    />
    <path
      d="M210 186 C 268 186, 282 198, 342 198"
      stroke="url(#flow-line-main)"
      stroke-width="2"
      stroke-linecap="round"
    />
    <path
      d="M210 216 C 266 216, 282 288, 342 288"
      stroke="url(#flow-line-sub)"
      stroke-width="2"
      stroke-dasharray="5 5"
      stroke-linecap="round"
    />

    <!-- 中间规则网关圆环 -->
    <circle
      cx="276"
      cy="186"
      r="24"
      fill="#FFFFFF"
      stroke="#C7D2FE"
      stroke-width="1.5"
      filter="url(#card-shadow)"
    />
    <circle cx="276" cy="186" r="14" fill="#EEF2FF" />
    <path
      d="M270 186L274.2 190.2L282.5 181.8"
      stroke="#4338CA"
      stroke-width="2.2"
      stroke-linecap="round"
      stroke-linejoin="round"
    />

    <!-- 左侧：单一资产源卡片 -->
    <g filter="url(#card-shadow)">
      <rect x="34" y="102" width="176" height="168" rx="14" fill="#FFFFFF" stroke="#DCE2EE" />
      <rect x="48" y="118" width="54" height="20" rx="10" fill="#EEF2FF" />
      <text x="75" y="132" text-anchor="middle" fill="#4338CA" font-size="10.5" font-weight="600">
        技术手册
      </text>
      <text x="48" y="160" fill="#162038" font-size="13.5" font-weight="700">
        C200 相机调试手册
      </text>
      <text x="48" y="179" fill="#52627A" font-size="11">按机型保留适用版本</text>

      <!-- 版本条 -->
      <rect x="48" y="196" width="148" height="26" rx="6" fill="#F8FAFC" stroke="#E2E8F0" />
      <circle cx="61" cy="209" r="3.5" fill="#4338CA" />
      <text x="71" y="213" fill="#1E293B" font-size="11" font-weight="600">V3 · 适用 B 型</text>
      <text x="184" y="213" text-anchor="end" fill="#4338CA" font-size="10">已审</text>

      <rect x="48" y="230" width="148" height="26" rx="6" fill="#F8FAFC" stroke="#E2E8F0" />
      <circle cx="61" cy="243" r="3.5" fill="#52627A" />
      <text x="71" y="247" fill="#334155" font-size="11" font-weight="500">V2 · 保留 A 型</text>
      <text x="184" y="247" text-anchor="end" fill="#52627A" font-size="10">有效</text>
    </g>

    <!-- 右上：中文 / 英文可发 -->
    <g filter="url(#card-shadow)">
      <rect x="342" y="66" width="184" height="82" rx="12" fill="#FFFFFF" stroke="#DCE2EE" />
      <rect x="356" y="80" width="8" height="54" rx="4" fill="#4338CA" />
      <text x="374" y="96" fill="#162038" font-size="12.5" font-weight="600">中文与英文版</text>
      <text x="374" y="114" fill="#52627A" font-size="11">已通过审核，按名单发放</text>
      <rect x="374" y="122" width="46" height="16" rx="8" fill="#ECFDF5" />
      <text x="397" y="133.5" text-anchor="middle" fill="#047857" font-size="10" font-weight="600">
        可签收
      </text>
      <rect x="426" y="122" width="54" height="16" rx="8" fill="#EEF2FF" />
      <text x="453" y="133.5" text-anchor="middle" fill="#4338CA" font-size="10" font-weight="600">
        有回执
      </text>
    </g>

    <!-- 右中：缺译暂缓隔离 -->
    <g filter="url(#card-shadow)">
      <rect x="342" y="160" width="184" height="76" rx="12" fill="#FFFFFF" stroke="#DCE2EE" />
      <rect x="356" y="174" width="8" height="48" rx="4" fill="#D97706" />
      <text x="374" y="191" fill="#162038" font-size="12.5" font-weight="600">日文版待校对</text>
      <text x="374" y="209" fill="#52627A" font-size="11">通过后只补发给暂缓人员</text>
      <rect x="374" y="216" width="60" height="14" rx="7" fill="#FFFBEB" />
      <text x="404" y="226.5" text-anchor="middle" fill="#B45309" font-size="10" font-weight="600">
        暂缓发放
      </text>
    </g>

    <!-- 右下：定向撤回与审计 -->
    <g filter="url(#card-shadow)">
      <rect x="342" y="250" width="184" height="76" rx="12" fill="#FFFFFF" stroke="#DCE2EE" />
      <rect x="356" y="264" width="8" height="48" rx="4" fill="#047857" />
      <text x="374" y="281" fill="#162038" font-size="12.5" font-weight="600">错误文件撤回</text>
      <text x="374" y="299" fill="#52627A" font-size="11">关闭访问，保留原签收记录</text>
      <rect x="374" y="306" width="66" height="14" rx="7" fill="#F1F5F9" />
      <text x="407" y="316.5" text-anchor="middle" fill="#475569" font-size="10" font-weight="600">
        可查回执
      </text>
    </g>

    <!-- 节点端锚点 -->
    <circle cx="210" cy="156" r="4" fill="#4338CA" />
    <circle cx="210" cy="186" r="4" fill="#4338CA" />
    <circle cx="210" cy="216" r="4" fill="#52627A" />
    <circle cx="342" cy="108" r="4" fill="#4338CA" />
    <circle cx="342" cy="198" r="4" fill="#D97706" />
    <circle cx="342" cy="288" r="4" fill="#047857" />
  </svg>
</template>

<style scoped>
.login-illustration {
  width: 100%;
  height: auto;
  display: block;
}
</style>
