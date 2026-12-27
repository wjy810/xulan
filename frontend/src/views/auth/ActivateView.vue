<script setup lang="ts">
import { reactive, ref } from 'vue';
import { useRouter } from 'vue-router';
import { ArrowLeft, CheckCircle2, Eye, EyeOff } from 'lucide-vue-next';
import BrandLogo from '@/components/brand/BrandLogo.vue';
import ErrorBanner from '@/components/common/ErrorBanner.vue';
import { activateAccountRequest } from '@/api/auth';
import { formatErrorMessage } from '@/utils/errors';

const router = useRouter();
const form = reactive({
  tenantCode: '',
  employeeNo: '',
  token: '',
  password: '',
  confirmPassword: '',
});

const showPassword = ref(false);
const submitting = ref(false);
const done = ref(false);
const errInfo = ref<{ code: string; message: string; traceId?: string } | null>(null);
const localErr = ref('');

async function handleSubmit(): Promise<void> {
  errInfo.value = null;
  localErr.value = '';
  if (!form.tenantCode.trim() || !form.employeeNo.trim() || !form.token.trim()) {
    localErr.value = '请完整填写企业代码、工号与一次性激活凭据。';
    return;
  }
  if (form.password.length < 10 || !/[A-Za-z]/.test(form.password) || !/\d/.test(form.password)) {
    localErr.value = '新密码至少 10 位，且需同时包含字母与数字。';
    return;
  }
  if (form.password !== form.confirmPassword) {
    localErr.value = '两次输入的密码不一致。';
    return;
  }
  submitting.value = true;
  try {
    await activateAccountRequest({
      tenantCode: form.tenantCode.trim(),
      employeeNo: form.employeeNo.trim(),
      token: form.token.trim(),
      password: form.password,
    });
    done.value = true;
  } catch (err) {
    const f = formatErrorMessage(err);
    errInfo.value = { code: f.code, message: f.message, traceId: f.traceId };
  } finally {
    submitting.value = false;
  }
}
</script>

<template>
  <div class="activate-page">
    <div class="activate-card surface-card">
      <div class="card-top">
        <BrandLogo show-subtitle size="sm" />
        <RouterLink to="/login" class="btn btn-ghost btn-sm">
          <ArrowLeft :size="14" />
          <span>返回登录</span>
        </RouterLink>
      </div>

      <template v-if="done">
        <div class="done-box">
          <CheckCircle2 :size="36" class="done-icon" />
          <h2>账号已激活并设置密码</h2>
          <p>原激活凭据已失效，历史会话已清空。请使用新密码重新登录。</p>
          <button type="button" class="btn btn-primary" @click="router.replace('/login')">
            前往登录
          </button>
        </div>
      </template>

      <template v-else>
        <h1 class="title">首次激活与设置密码</h1>
        <p class="subtitle">输入管理员发放的一次性激活凭据，完成账号启用。</p>

        <ErrorBanner
          v-if="errInfo"
          class="mb-14"
          title="激活未能完成"
          :code="errInfo.code"
          :message="errInfo.message"
          :trace-id="errInfo.traceId"
          :retryable="false"
        />

        <div v-if="localErr" class="field-error mb-14">{{ localErr }}</div>

        <form class="form-stack" @submit.prevent="handleSubmit">
          <div>
            <label class="field-label" for="act-tenant"
              >企业代码 <span class="field-required">*</span></label
            >
            <input
              id="act-tenant"
              v-model="form.tenantCode"
              class="field-input mono"
              placeholder="例如 HAILAN"
            />
          </div>
          <div>
            <label class="field-label" for="act-emp"
              >员工工号 <span class="field-required">*</span></label
            >
            <input
              id="act-emp"
              v-model="form.employeeNo"
              class="field-input mono"
              placeholder="保留前导零"
            />
          </div>
          <div>
            <label class="field-label" for="act-token"
              >一次性激活凭据 <span class="field-required">*</span></label
            >
            <input
              id="act-token"
              v-model="form.token"
              class="field-input mono"
              placeholder="输入管理员提供的激活码"
            />
          </div>
          <div>
            <label class="field-label" for="act-pwd"
              >新密码 <span class="field-required">*</span></label
            >
            <div class="pwd-box">
              <input
                id="act-pwd"
                v-model="form.password"
                :type="showPassword ? 'text' : 'password'"
                class="field-input"
                placeholder="至少 8 位"
              />
              <button type="button" class="pwd-btn" @click="showPassword = !showPassword">
                <EyeOff v-if="showPassword" :size="15" />
                <Eye v-else :size="15" />
              </button>
            </div>
          </div>
          <div>
            <label class="field-label" for="act-pwd2"
              >确认新密码 <span class="field-required">*</span></label
            >
            <input
              id="act-pwd2"
              v-model="form.confirmPassword"
              :type="showPassword ? 'text' : 'password'"
              class="field-input"
              placeholder="再次输入新密码"
            />
          </div>
          <button type="submit" class="btn btn-primary btn-lg" :disabled="submitting">
            {{ submitting ? '正在提交…' : '确认激活账号' }}
          </button>
        </form>
      </template>
    </div>
  </div>
</template>

<style scoped>
.activate-page {
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 24px 16px;
  background: var(--bg-canvas);
}

.activate-card {
  width: 100%;
  max-width: 440px;
  padding: 26px 28px;
}

.card-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 22px;
}

.title {
  margin: 0;
  font-size: 20px;
  font-weight: 700;
}

.subtitle {
  margin: 6px 0 18px;
  font-size: 13px;
  color: var(--ink-secondary);
}

.mb-14 {
  margin-bottom: 14px;
}

.form-stack {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.pwd-box {
  position: relative;
}

.pwd-btn {
  position: absolute;
  top: 50%;
  right: 6px;
  transform: translateY(-50%);
  border: none;
  background: transparent;
  color: var(--ink-muted);
  padding: 4px;
}

.done-box {
  text-align: center;
  padding: 24px 8px;
}

.done-icon {
  color: var(--tone-success-fg);
}

.done-box h2 {
  margin: 12px 0 6px;
  font-size: 18px;
}

.done-box p {
  margin: 0 0 18px;
  font-size: 13.5px;
  color: var(--ink-secondary);
}
</style>
