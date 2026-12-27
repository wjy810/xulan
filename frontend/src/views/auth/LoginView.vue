<script setup lang="ts">
import { computed, reactive, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { AlertCircle, ArrowRight, Eye, EyeOff, HelpCircle, ShieldCheck } from 'lucide-vue-next';
import BrandLogo from '@/components/brand/BrandLogo.vue';
import LoginIllustration from '@/components/brand/LoginIllustration.vue';
import SlideDrawer from '@/components/common/SlideDrawer.vue';
import { useAuth } from '@/stores/auth';
import { ApiError } from '@/types/api';

const route = useRoute();
const router = useRouter();
const { login, sessionExpiredNotice, clearNotice } = useAuth();

const form = reactive({
  tenantCode: '',
  employeeNo: '',
  password: '',
});

const showPassword = ref(false);
const submitting = ref(false);
const errorMessage = ref('');
const errorTraceId = ref<string | undefined>();
const fieldErrors = reactive<Record<string, string>>({});
const helpOpen = ref(false);

const canSubmit = computed(
  () =>
    !submitting.value &&
    form.tenantCode.trim().length > 0 &&
    form.employeeNo.trim().length > 0 &&
    form.password.length > 0,
);

function clearErrors(): void {
  errorMessage.value = '';
  errorTraceId.value = undefined;
  delete fieldErrors.tenantCode;
  delete fieldErrors.employeeNo;
  delete fieldErrors.password;
  clearNotice();
}

function validate(): boolean {
  clearErrors();
  let ok = true;
  if (!form.tenantCode.trim()) {
    fieldErrors.tenantCode = '请输入企业代码';
    ok = false;
  }
  if (!form.employeeNo.trim()) {
    fieldErrors.employeeNo = '请输入工号';
    ok = false;
  }
  if (!form.password) {
    fieldErrors.password = '请输入登录密码';
    ok = false;
  }
  return ok;
}

async function handleSubmit(): Promise<void> {
  if (submitting.value || !validate()) return;
  submitting.value = true;
  try {
    await login({
      tenantCode: form.tenantCode.trim(),
      employeeNo: form.employeeNo.trim(),
      password: form.password,
    });
    const redirect = typeof route.query.redirect === 'string' ? route.query.redirect : '/home';
    const target = redirect.startsWith('/') && !redirect.startsWith('/login') ? redirect : '/home';
    await router.replace(target);
  } catch (err) {
    if (err instanceof ApiError) {
      errorMessage.value =
        err.status === 401
          ? '请核对企业代码、工号和密码，或联系企业管理员。'
          : err.message || '登录失败，请稍后重试。';
      errorTraceId.value = err.traceId;
      if (err.fields) {
        Object.assign(fieldErrors, err.fields);
      }
    } else {
      errorMessage.value = '登录请求未完成，请确认网络或后端服务状态。';
    }
  } finally {
    submitting.value = false;
  }
}
</script>

<template>
  <div class="login-page">
    <section class="login-showcase" aria-label="平台概览">
      <div class="showcase-inner">
        <BrandLogo show-subtitle size="lg" />

        <div class="showcase-copy">
          <p class="eyebrow">企业资料管理与分发</p>
          <h1 class="headline">
            每位同事都能找到<br />
            适合自己机型和语言的手册
          </h1>
          <p class="lead">
            发放前逐人核对版本和语种，发放后跟进签收。换版时，其他机型仍可使用原来的资料。
          </p>
        </div>

        <div class="illustration-frame">
          <LoginIllustration />
        </div>

        <div class="showcase-foot">
          <span class="foot-item"><ShieldCheck :size="14" /> 企业内部使用</span>
          <span class="foot-dot" aria-hidden="true">·</span>
          <span class="foot-item">按权限访问</span>
          <span class="foot-dot" aria-hidden="true">·</span>
          <span class="foot-item">操作留痕</span>
        </div>
      </div>
    </section>

    <section class="login-form-pane">
      <div class="form-card">
        <div class="mobile-brand">
          <BrandLogo show-subtitle size="md" />
        </div>

        <div class="form-header">
          <h2 class="form-title">企业账号登录</h2>
          <p class="form-subtitle">使用企业管理员为你开通的账号登录。</p>
        </div>

        <div v-if="sessionExpiredNotice && !errorMessage" class="notice-bar" role="status">
          <AlertCircle :size="16" />
          <span>{{ sessionExpiredNotice }}</span>
        </div>

        <div v-if="errorMessage" class="alert-bar" role="alert">
          <AlertCircle :size="16" class="alert-icon" />
          <div>
            <div>{{ errorMessage }}</div>
            <div v-if="errorTraceId" class="trace-text mono">追踪编号：{{ errorTraceId }}</div>
          </div>
        </div>

        <form class="login-form" novalidate @submit.prevent="handleSubmit">
          <div class="form-group">
            <label class="field-label" for="login-tenant">
              <span>企业代码</span>
              <span class="field-required">*</span>
            </label>
            <input
              id="login-tenant"
              v-model="form.tenantCode"
              type="text"
              autocomplete="organization"
              class="field-input mono"
              :class="{ 'is-error': Boolean(fieldErrors.tenantCode) }"
              placeholder="例如 HAILAN"
              @input="clearErrors"
            />
            <div v-if="fieldErrors.tenantCode" class="field-error">
              {{ fieldErrors.tenantCode }}
            </div>
          </div>

          <div class="form-group">
            <label class="field-label" for="login-employee">
              <span>员工工号</span>
              <span class="field-required">*</span>
            </label>
            <input
              id="login-employee"
              v-model="form.employeeNo"
              type="text"
              autocomplete="username"
              class="field-input mono"
              :class="{ 'is-error': Boolean(fieldErrors.employeeNo) }"
              placeholder="请输入工号（保留前导零）"
              @input="clearErrors"
            />
            <div v-if="fieldErrors.employeeNo" class="field-error">
              {{ fieldErrors.employeeNo }}
            </div>
          </div>

          <div class="form-group">
            <label class="field-label" for="login-password">
              <span>登录密码</span>
              <span class="field-required">*</span>
            </label>
            <div class="password-wrap">
              <input
                id="login-password"
                v-model="form.password"
                :type="showPassword ? 'text' : 'password'"
                autocomplete="current-password"
                class="field-input password-input"
                :class="{ 'is-error': Boolean(fieldErrors.password) }"
                placeholder="请输入密码"
                @input="clearErrors"
              />
              <button
                type="button"
                class="toggle-pwd"
                :aria-label="showPassword ? '隐藏密码' : '显示密码'"
                @click="showPassword = !showPassword"
              >
                <EyeOff v-if="showPassword" :size="16" />
                <Eye v-else :size="16" />
              </button>
            </div>
            <div v-if="fieldErrors.password" class="field-error">{{ fieldErrors.password }}</div>
          </div>

          <button type="submit" class="btn btn-primary btn-lg submit-btn" :disabled="!canSubmit">
            <span>{{ submitting ? '正在校验身份…' : '登录工作空间' }}</span>
            <ArrowRight v-if="!submitting" :size="16" />
          </button>
        </form>

        <div class="form-footer">
          <RouterLink to="/account/activate" class="footer-link">首次登录激活账号</RouterLink>
          <button type="button" class="footer-link-btn" @click="helpOpen = true">
            <HelpCircle :size="14" />
            <span>联系管理员</span>
          </button>
        </div>
      </div>
    </section>

    <SlideDrawer
      :open="helpOpen"
      title="账号开通与登录协助"
      subtitle="平台关闭自助注册，所有账号均由所属企业统一管理"
      width="420px"
      @close="helpOpen = false"
    >
      <div class="help-content">
        <div class="help-block">
          <h3>首次使用账号</h3>
          <p>
            请向企业管理员或组织管理员获取一次性激活凭据，并在“首次登录激活账号”页设置个人密码。激活凭据仅可使用一次。
          </p>
        </div>
        <div class="help-block">
          <h3>忘记密码或账号被停用</h3>
          <p>请联系本企业管理员核实在岗状态并重发激活凭据。重发后旧凭据与历史会话将立即失效。</p>
        </div>
        <div class="help-block">
          <h3>工号填写提示</h3>
          <p>工号按文本精确匹配，请完整保留前导零（如 <code class="mono">E001</code>）。</p>
        </div>
      </div>
    </SlideDrawer>
  </div>
</template>

<style scoped>
.login-page {
  min-height: 100vh;
  display: grid;
  grid-template-columns: minmax(0, 1.15fr) minmax(380px, 0.85fr);
  background: var(--bg-surface);
}

.login-showcase {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 40px 48px;
  background:
    radial-gradient(circle at 12% 14%, rgba(67, 56, 202, 0.08), transparent 44%),
    radial-gradient(circle at 86% 84%, rgba(30, 43, 74, 0.06), transparent 46%), #f6f8fc;
  border-right: 1px solid var(--border-subtle);
}

.showcase-inner {
  width: 100%;
  max-width: 580px;
  display: flex;
  flex-direction: column;
  gap: 24px;
}

.eyebrow {
  margin: 0 0 8px;
  font-size: 12.5px;
  font-weight: 600;
  letter-spacing: 0.06em;
  color: var(--accent);
}

.headline {
  margin: 0;
  font-size: 28px;
  font-weight: 700;
  line-height: 1.32;
  letter-spacing: -0.02em;
  color: var(--ink-primary);
}

.lead {
  margin: 12px 0 0;
  font-size: 14px;
  line-height: 1.65;
  color: var(--ink-secondary);
  max-width: 480px;
}

.illustration-frame {
  border-radius: 18px;
  overflow: hidden;
  border: 1px solid rgba(203, 213, 225, 0.65);
  background: rgba(255, 255, 255, 0.7);
  box-shadow: var(--shadow-sm);
}

.showcase-foot {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  font-size: 12.5px;
  color: var(--ink-muted);
}

.foot-item {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}

.login-form-pane {
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 36px 28px;
  background: var(--bg-surface);
}

.form-card {
  width: 100%;
  max-width: 390px;
}

.mobile-brand {
  display: none;
  margin-bottom: 24px;
}

.form-header {
  margin-bottom: 24px;
}

.form-title {
  margin: 0;
  font-size: 22px;
  font-weight: 700;
  color: var(--ink-primary);
}

.form-subtitle {
  margin: 6px 0 0;
  font-size: 13.5px;
  color: var(--ink-secondary);
}

.notice-bar,
.alert-bar {
  display: flex;
  align-items: flex-start;
  gap: 9px;
  padding: 11px 13px;
  border-radius: var(--radius-sm);
  font-size: 13px;
  margin-bottom: 18px;
}

.notice-bar {
  background: var(--tone-warning-bg);
  border: 1px solid var(--tone-warning-border);
  color: var(--tone-warning-fg);
}

.alert-bar {
  background: var(--tone-danger-bg);
  border: 1px solid var(--tone-danger-border);
  color: var(--tone-danger-fg);
}

.alert-icon {
  margin-top: 2px;
  flex-shrink: 0;
}

.trace-text {
  margin-top: 4px;
  font-size: 11.5px;
  color: var(--ink-muted);
}

.login-form {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.form-group {
  display: flex;
  flex-direction: column;
}

.password-wrap {
  position: relative;
}

.password-input {
  padding-right: 40px;
}

.toggle-pwd {
  position: absolute;
  top: 50%;
  right: 6px;
  transform: translateY(-50%);
  border: none;
  background: transparent;
  color: var(--ink-muted);
  width: 30px;
  height: 30px;
  border-radius: 5px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.toggle-pwd:hover {
  background: var(--bg-hover);
  color: var(--ink-primary);
}

.submit-btn {
  margin-top: 6px;
  width: 100%;
}

.form-footer {
  margin-top: 22px;
  padding-top: 16px;
  border-top: 1px solid var(--border-subtle);
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 13px;
}

.footer-link {
  color: var(--accent);
  font-weight: 500;
}

.footer-link-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  border: none;
  background: transparent;
  color: var(--ink-secondary);
  padding: 2px 4px;
}

.footer-link-btn:hover {
  color: var(--ink-primary);
}

.help-content {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.help-block h3 {
  margin: 0 0 6px;
  font-size: 14px;
  color: var(--ink-primary);
}

.help-block p {
  margin: 0;
  font-size: 13px;
  color: var(--ink-secondary);
  line-height: 1.65;
}

@media (max-width: 980px) {
  .login-page {
    grid-template-columns: 1fr;
  }

  .login-showcase {
    display: none;
  }

  .mobile-brand {
    display: block;
  }
}
</style>
